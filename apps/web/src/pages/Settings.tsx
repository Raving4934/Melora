import { DrawerMenu } from '../components/DrawerMenu'
import { playbackQualityGroup } from '../lib/play-quality'
import { DavSettings } from '../components/DavSettings'
import { PlaylistAutoUpdateSetting } from '../components/PlaylistAutoUpdateSetting'
import { SyncBackup } from '../components/SyncBackup'
import { useEffect, useLayoutEffect, useState, useSyncExternalStore, type ReactNode } from 'react'
import { Check, LogOut } from 'lucide-react'
import { BasicSettings, PreferenceSwitch } from './BasicSettings'
import { ChromeBackdrop } from '../components/ChromeBackdrop'
import { Link, useLocation } from 'react-router'
import { SettingsChoice } from '../components/SettingsChoice'
import {
  audioTransportOptions,
  getAudioTransport,
  setAudioTransport,
  subscribeAudioTransport,
} from '../lib/audio-transport'
import { QualityBadge } from '../components/QualityBadge'
import { catalogQualityBadge } from '../lib/quality-badge'
import { setPreference, usePreference } from '../lib/preferences'
import { AboutSettings } from './AboutSettings'
import { LocalMusicSettings } from './LocalMusicSettings'
import {
  useAPI,
  api,
  queryClient,
  invalidate,
  useDownloadMode,
  useServerDownloads,
  sessionDownloadMode,
  send,
} from '../lib/api'
import type { DownloadMode, Session, Settings } from '../lib/types'
import { errorMessage, qualityName } from '../lib/format'
import { QueryState, SectionHeader } from '../components/UI'
import { DownloadDirectory } from '../components/DownloadDirectory'
import { SourcesPanel } from '../components/SourcesPanel'
import { notify } from '../stores/ui'
import { player } from '../stores/player'
import './Settings.css'

const fieldLabels = {
  downloadMode: '下载方式',
  downloadRoot: '下载保存目录',
  fileNameFormat: '文件命名格式',
  concurrency: '同时下载任务数',
  writeLyrics: '歌词文件',
  writeCover: '封面文件',
  embedTags: '内嵌元数据与封面',
  defaultQuality: '在线播放音质',
  autoSwitchSource: '自动换源',
}
type SettingField = keyof typeof fieldLabels
type Feedback = { state: 'dirty' | 'saving' | 'saved' | 'error'; message?: string }
type Snapshot = { values: Settings; feedback: Partial<Record<SettingField, Feedback>> }
const fields: SettingField[] = [
  'downloadMode',
  'downloadRoot',
  'fileNameFormat',
  'concurrency',
  'writeLyrics',
  'writeCover',
  'embedTags',
  'defaultQuality',
  'autoSwitchSource',
]
const normalize = (value: Settings): Settings => ({
  ...value,
  fileNameFormat: value.fileNameFormat ?? 'title-artist',
  embedTags: value.embedTags ?? true,
  autoSwitchSource: value.autoSwitchSource ?? true,
})

// 每个缓存实例一条串行队列，切页不丢已确认的写入；仅当前字段的同版本响应可更新草稿。
export function createSettingsAutosave(
  initial: Settings,
  request: (patch: Partial<Settings>) => Promise<Settings>,
  saved: (settings: Settings, field: SettingField) => void = () => {},
) {
  let confirmed = normalize(initial)
  let snapshot: Snapshot = { values: { ...confirmed }, feedback: {} }
  const listeners = new Set<() => void>()
  const versions = new Map<SettingField, number>()
  const queue = new Map<SettingField, { value: Settings[SettingField]; version: number }>()
  let active: { field: SettingField; version: number } | undefined
  let running = false
  const uncertain = new Set<SettingField>()
  const publish = (values = snapshot.values, feedback = snapshot.feedback) => {
    snapshot = { values, feedback }
    listeners.forEach((listener) => listener())
  }
  const status = (field: SettingField, feedback: Feedback) =>
    publish(snapshot.values, { ...snapshot.feedback, [field]: feedback })
  const showSaved = (field: SettingField, values = snapshot.values) => {
    const receipt: Feedback = { state: 'saved' }
    publish(values, { ...snapshot.feedback, [field]: receipt })
    // 切回设置页时不重复提示，旧计时器也不能清除新一次保存或报错。
    setTimeout(() => {
      if (snapshot.feedback[field] !== receipt) return
      const feedback = { ...snapshot.feedback }
      delete feedback[field]
      publish(snapshot.values, feedback)
    }, 2400)
  }
  const drain = async () => {
    if (running) return
    running = true
    try {
      while (queue.size) {
        const [field, entry] = queue.entries().next().value!
        queue.delete(field)
        if (versions.get(field) !== entry.version) continue
        if (confirmed[field] === entry.value && !uncertain.has(field)) {
          status(field, { state: 'saved' })
          continue
        }
        active = { field, version: entry.version }
        const patch: Partial<Settings> = { [field]: entry.value }
        try {
          const result = await request(patch)
          if (
            !result ||
            typeof result[field] !== typeof entry.value ||
            (field !== 'downloadRoot' && result[field] !== entry.value) ||
            (field === 'downloadRoot' && entry.value !== '' && result.downloadRoot === '')
          ) {
            throw new Error('服务未确认这项变更，请重试')
          }
          confirmed = normalize(result)
          uncertain.delete(field)
          if (versions.get(field) === entry.version) {
            showSaved(field, { ...snapshot.values, [field]: confirmed[field] })
          }
          saved(result, field)
        } catch (error) {
          uncertain.add(field)
          if (versions.get(field) === entry.version)
            status(field, { state: 'error', message: errorMessage(error) })
        } finally {
          active = undefined
        }
      }
    } finally {
      running = false
    }
  }
  const commit = (field: SettingField) => {
    const version = versions.get(field) ?? 0
    versions.set(field, version)
    if ((active?.field === field && active.version === version) || queue.get(field)?.version === version)
      return
    if (
      snapshot.values[field] === confirmed[field] &&
      active?.field !== field &&
      !uncertain.has(field) &&
      snapshot.feedback[field]?.state !== 'error'
    ) {
      queue.delete(field)
      if (snapshot.feedback[field] && snapshot.feedback[field].state !== 'saved') showSaved(field)
      return
    }
    queue.set(field, { value: snapshot.values[field], version })
    status(field, { state: 'saving' })
    void drain()
  }
  return {
    getSnapshot: () => snapshot,
    subscribe: (listener: () => void) => {
      listeners.add(listener)
      return () => {
        listeners.delete(listener)
      }
    },
    edit<K extends SettingField>(field: K, value: Settings[K], immediate = true) {
      if (snapshot.values[field] !== value) {
        versions.set(field, (versions.get(field) ?? 0) + 1)
        queue.delete(field)
        publish({ ...snapshot.values, [field]: value }, { ...snapshot.feedback, [field]: { state: 'dirty' } })
      }
      if (immediate) commit(field)
    },
    commit,
    accept(result: Settings) {
      if (running) return
      const incoming = normalize(result)
      confirmed = incoming
      const values = { ...snapshot.values }
      let changed = false
      for (const field of fields) {
        const state = snapshot.feedback[field]?.state
        if (state && state !== 'saved') continue
        if (values[field] !== incoming[field]) {
          Object.assign(values, { [field]: incoming[field] })
          changed = true
        }
      }
      if (changed) publish(values)
    },
  }
}

type AutoSave = ReturnType<typeof createSettingsAutosave>
const editors = new WeakMap<object, AutoSave>()
function getEditor(initial: Settings) {
  const queries = queryClient.getQueryCache()
  const filter = { queryKey: ['/settings'], exact: true }
  const cache = queries.find(filter)!
  const existing = editors.get(cache)
  if (existing) return existing
  // 切页保留自动保存。只有设置缓存被移除（例如切库）才废弃这条队列。
  const owner = new AbortController()
  const unsubscribe = queries.subscribe((event) => {
    if (event.type === 'removed' && event.query === cache) {
      owner.abort()
      unsubscribe()
    }
  })
  const editor = createSettingsAutosave(
    initial,
    async (patch) => {
      // 不让先前启动的GET在PATCH成功后用旧快照覆盖缓存。
      owner.signal.throwIfAborted()
      await queryClient.cancelQueries(filter)
      owner.signal.throwIfAborted()
      if (
        !patch.downloadMode &&
        sessionDownloadMode(queryClient.getQueryData<Session>(['/auth/session'])) === 'server'
      ) {
        const previous = queryClient.getQueryData<Settings>(['/settings'])
        if (previous?.writeMetadata) patch.writeMetadata = false
        if (previous?.showDirect) patch.showDirect = false
      }
      const result = await api<Settings>('/settings', {
        method: 'PATCH',
        body: JSON.stringify(patch),
        signal: owner.signal,
      })
      // 保存期间也可能由切源等操作触发GET；完成时再次取消旧读，避免迟到回滚。
      owner.signal.throwIfAborted()
      await queryClient.cancelQueries(filter)
      if (patch.downloadMode) await queryClient.cancelQueries({ queryKey: ['/auth/session'], exact: true })
      owner.signal.throwIfAborted()
      return result
    },
    (result, field) => {
      if (owner.signal.aborted) return
      const prior = queryClient.getQueryData<Settings>(['/settings'])
      queryClient.setQueryData(['/settings'], result)
      if (field === 'downloadMode') {
        queryClient.setQueryData<Session>(['/auth/session'], (session) =>
          session ? { ...session, downloadMode: result.downloadMode } : session,
        )
      }
      if (prior?.autoSwitchSource !== result.autoSwitchSource) {
        for (const prefix of [
          '/tracks/',
          '/charts',
          '/playlists',
          '/search',
          '/recommendations',
          '/library',
        ]) {
          void invalidate(prefix)
        }
      }
      void invalidate('/providers')
      if (sessionDownloadMode(queryClient.getQueryData<Session>(['/auth/session'])) === 'server')
        void invalidate('/storage/status')
    },
  )
  editors.set(cache, editor)
  return editor
}

const settingsGroups = [
  ['basic-settings', '基本设置', '基本'],
  ['lx-source-settings', '自定义源', '音源'],
  ['playback-settings', '播放设置', '播放'],
  ['download-settings', '下载设置', '下载'],
  ['local-music-settings', '本地音乐', '本地'],
  ['sync-settings', '同步与备份', '同步'],
  ['about-settings', '关于', '关于'],
] as const

type SettingsGroup = (typeof settingsGroups)[number][0]
function SettingsNav({ downloadsEnabled, active }: { downloadsEnabled: boolean; active: SettingsGroup }) {
  return (
    <nav className="settings-nav chrome-strip" aria-label="设置分类">
      <DrawerMenu />
      <h1 className="settings-page-title sr-only">设置</h1>
      <ChromeBackdrop />
      <div className="settings-groups">
        {settingsGroups
          .filter(([id]) => downloadsEnabled || id !== 'download-settings')
          .map(([id, title, short]) => (
            <Link
              to={'/settings#' + id}
              key={id}
              aria-label={title}
              aria-current={active === id ? 'page' : undefined}
            >
              <span>{title}</span>
              <span>{short}</span>
            </Link>
          ))}
      </div>
    </nav>
  )
}

export function SettingsPage({ canLogout = false }: { canLogout?: boolean } = {}) {
  const [leaving, setLeaving] = useState(false)
  async function logout() {
    setLeaving(true)
    try {
      await send('/auth/session', 'DELETE')
      player.clearSession()
      queryClient.clear()
      window.location.reload()
    } catch (error) {
      setLeaving(false)
      notify(errorMessage(error), 'error')
    }
  }
  const downloadMode = useDownloadMode()
  const downloadsEnabled = downloadMode !== 'disabled'
  const { hash } = useLocation()
  const group =
    settingsGroups.find(
      ([id]) => '#' + id === hash && (downloadsEnabled || id !== 'download-settings'),
    )?.[0] ?? 'basic-settings'
  const remote =
    group === 'lx-source-settings' || group === 'playback-settings' || group === 'download-settings'
  const settings = useAPI<Settings>('/settings', remote)
  useLayoutEffect(() => {
    const main = document.getElementById('main-content')
    if (main) main.scrollTop = 0
  }, [group])
  const controls = remote && (
    <QueryState
      pending={settings.isPending}
      error={settings.data ? null : settings.error}
      retry={settings.refetch}
      fallback={
        group === 'lx-source-settings' ? (
          <PreferenceSkeleton kinds={['switch']} />
        ) : group === 'playback-settings' ? (
          <PreferenceSkeleton kinds={['select', 'switch', 'switch', 'switch', 'switch']} />
        ) : (
          <SettingsCard download>
            <PreferenceSkeleton
              kinds={
                downloadMode === 'server'
                  ? ['select', 'directory', 'select', 'select', 'switch']
                  : ['select', 'select']
              }
            />
          </SettingsCard>
        )
      }
    >
      {settings.data && <SettingsEditor initial={settings.data} group={group} />}
    </QueryState>
  )
  return (
    <div className="settings-v5">
      <SettingsNav downloadsEnabled={downloadsEnabled} active={group} />
      <div className="settings-content">
        {group === 'basic-settings' ? (
          <BasicSettings />
        ) : group === 'about-settings' ? (
          <AboutSettings />
        ) : group === 'lx-source-settings' ? (
          <SourcesPanel>{controls}</SourcesPanel>
        ) : group === 'playback-settings' ? (
          <SettingsCard download={false}>
            <AudioTransportSetting />
            {controls}
          </SettingsCard>
        ) : group === 'local-music-settings' ? (
          <LocalMusicSettings />
        ) : group === 'sync-settings' ? (
          <>
            <PlaylistAutoUpdateSetting />
            <DavSettings />
            <section className="settings-section" id="sync-settings" tabIndex={-1}>
              <SectionHeader title="本地备份" />
              <SyncBackup />
            </section>
          </>
        ) : (
          controls
        )}
        {canLogout && (
          <footer className="settings-footer">
            <button type="button" className="settings-logout" disabled={leaving} onClick={logout}>
              <LogOut size={16} />
              退出登录
            </button>
          </footer>
        )}
      </div>
    </div>
  )
}

function SettingsCard({ download, children }: { download: boolean; children: ReactNode }) {
  return (
    <section id={download ? 'download-settings' : 'playback-settings'} className="settings-section">
      <SectionHeader title={download ? '下载设置' : '播放设置'} />
      <div className="settings-card-body">{children}</div>
    </section>
  )
}

function AudioTransportSetting() {
  const mode = useSyncExternalStore(subscribeAudioTransport, getAudioTransport)
  return (
    <div className="settings-item">
      <div className="settings-item-control">
        <label htmlFor="audio-transport">音频传输方式</label>
        <p id="audio-transport-description">
          自动模式优先直连，失败时尝试中转。当前浏览器下次加载在线歌曲或听书时生效。
        </p>
        <SettingsChoice
          id="audio-transport"
          label="音频传输方式"
          feedback="audio-transport-description"
          options={audioTransportOptions}
          value={mode}
          onChange={(value) => {
            if (!setAudioTransport(value)) notify('无法保存音频传输方式，当前标签页仍会使用此选择', 'error')
          }}
        />
      </div>
    </div>
  )
}

function PreferenceSkeleton({ kinds }: { kinds: readonly ('select' | 'switch' | 'directory')[] }) {
  return kinds.map((kind, index) =>
    kind === 'directory' ? (
      <div className="download-directory preference-skeleton" key={index}>
        <div className="preference-skeleton-label">
          <span className="skeleton-block" />
        </div>
        <p className="download-directory-description">
          <span className="skeleton-block" />
        </p>
        <div className="download-directory-inputs">
          <span className="skeleton-block" />
          <span className="skeleton-block" />
        </div>
      </div>
    ) : (
      <div className="settings-item preference-skeleton" key={index}>
        <div className="settings-item-control">
          <strong>
            <span className="skeleton-block" />
          </strong>
          <p>
            <span className="skeleton-block" />
          </p>
          {kind === 'select' ? (
            <span className="settings-select-skeleton skeleton-block" />
          ) : (
            <span className="settings-switch-skeleton">
              <span className="skeleton-block" />
            </span>
          )}
        </div>
      </div>
    ),
  )
}

function SaveFeedback({
  field,
  feedback,
  retry,
}: {
  field: SettingField
  feedback?: Feedback
  retry: () => void
}) {
  return (
    <div className="settings-inline-feedback" data-state={feedback?.state || 'idle'}>
      {feedback?.state === 'saved' && <Check size={13} aria-hidden="true" />}
      <span id={`setting-${field}-feedback`} role="status" data-tooltip={feedback?.message}>
        {feedback?.state === 'saving'
          ? '保存中…'
          : feedback?.state === 'saved'
            ? '已保存'
            : feedback?.state === 'error'
              ? feedback.message || '保存失败'
              : feedback?.state === 'dirty'
                ? '未保存'
                : null}
      </span>
      <button
        type="button"
        className="text-button"
        aria-label={`重试保存${fieldLabels[field]}`}
        disabled={feedback?.state !== 'error'}
        aria-hidden={feedback?.state !== 'error'}
        tabIndex={feedback?.state === 'error' ? 0 : -1}
        onClick={retry}
      >
        重试
      </button>
    </div>
  )
}

const qualityOptions = ['standard', '128k', '320k', 'flac', 'flac24bit', 'master'].map((value) => {
  const quality = catalogQualityBadge([value])
  return {
    value,
    label:
      value === 'standard'
        ? '自动优选'
        : value === 'master'
          ? '母带优先'
          : value === 'flac'
            ? '无损'
            : qualityName(value),
    badge: value !== 'standard' && quality ? <QualityBadge quality={quality} mode="compact" /> : undefined,
  }
})

const downloadModes = [
  { value: 'browser', label: '浏览器下载' },
  { value: 'server', label: '服务器下载' },
] as const
const browserOnlyDownloadModes = [downloadModes[0], { ...downloadModes[1], disabled: true }] as const

function SettingsEditor({ initial, group }: { initial: Settings; group: SettingsGroup }) {
  const mode = useDownloadMode()
  const serverDownloads = mode === 'server'
  const serverDownloadsAllowed = useServerDownloads()
  const [editor] = useState(() => getEditor(initial))
  const { values, feedback } = useSyncExternalStore(editor.subscribe, editor.getSnapshot)
  const preferMaster = usePreference('preferMaster')
  useEffect(() => editor.accept(initial), [editor, initial])
  const stateFor = (field: SettingField) => (
    <SaveFeedback field={field} feedback={feedback[field]} retry={() => editor.commit(field)} />
  )
  const toggle = (field: 'embedTags' | 'autoSwitchSource', label: string, description: string) => (
    <div className="settings-item" key={field}>
      <div className="settings-item-control">
        <div className="settings-item-title">
          <strong id={`setting-${field}-label`}>{label}</strong>
          {stateFor(field)}
        </div>
        <p id={`setting-${field}-description`}>{description}</p>
        <button
          type="button"
          className="switch"
          role="switch"
          aria-labelledby={`setting-${field}-label`}
          aria-describedby={`setting-${field}-description setting-${field}-feedback`}
          aria-checked={!!values[field]}
          onClick={() => editor.edit(field, !values[field])}
        >
          <span />
        </button>
      </div>
    </div>
  )
  if (group === 'lx-source-settings') return toggle('autoSwitchSource', '自动换源', '播放失败时尝试其他音源')
  if (group === 'playback-settings')
    return (
      <>
        <div className="settings-item">
          <div className="settings-item-control">
            <div className="settings-item-title">
              <strong>在线播放音质</strong>
              {!preferMaster && stateFor('defaultQuality')}
            </div>
            <p>首选音质不可用时自动降级</p>
            <SettingsChoice
              id="default-quality"
              label="在线播放音质"
              value={preferMaster ? 'master' : playbackQualityGroup(values.defaultQuality)}
              options={qualityOptions}
              feedback={preferMaster ? undefined : 'setting-defaultQuality-feedback'}
              onChange={(value) => {
                if (value !== 'master') editor.edit('defaultQuality', value)
                if (!setPreference('preferMaster', value === 'master')) notify('母带偏好保存失败', 'error')
              }}
            />
          </div>
        </div>
        <PreferenceSwitch
          field="autoPlay"
          title="启动后自动播放"
          detail="继续上次播放，部分浏览器需手动开始"
        />
        <PreferenceSwitch
          field="rememberProgress"
          title="记住播放进度"
          detail="重新打开时从上次停下的位置继续"
        />
        <PreferenceSwitch
          field="clearPlayed"
          title="自动清空已播放列表"
          detail="自动切到下一首时，从待播队列移除已播歌曲"
        />
        <PreferenceSwitch
          field="simulateWordLyrics"
          title="模拟逐字歌词"
          detail="开启逐字歌词后，估算普通歌词的高亮进度，优先使用真实逐字时间"
        />
      </>
    )
  return (
    <SettingsCard download>
      <div className="settings-item">
        <div className="settings-item-control">
          <div className="settings-item-title">
            <label htmlFor="download-mode">下载方式</label>
            {stateFor('downloadMode')}
          </div>
          <p id="download-mode-description">
            {values.downloadMode === undefined
              ? '当前服务版本未提供方式切换'
              : serverDownloadsAllowed
                ? '可保存到本机或服务器授权目录'
                : '服务器下载需要通过 MELORA_DOWNLOAD_ROOT 授权目录。仍可使用浏览器下载。'}
          </p>
          <SettingsChoice
            id="download-mode"
            label="下载方式"
            value={serverDownloadsAllowed ? (values.downloadMode ?? mode) : 'browser'}
            feedback="download-mode-description setting-downloadMode-feedback"
            disabled={values.downloadMode === undefined}
            options={serverDownloadsAllowed ? downloadModes : browserOnlyDownloadModes}
            onChange={(value) => editor.edit('downloadMode', value as DownloadMode)}
          />
        </div>
      </div>
      {serverDownloads && (
        <DownloadDirectory
          value={values.downloadRoot}
          description="选择服务器授权范围内的保存目录"
          onChange={(path) => editor.edit('downloadRoot', path, false)}
          onCommit={(path) => editor.edit('downloadRoot', path)}
          dirty={feedback.downloadRoot?.state === 'dirty' || feedback.downloadRoot?.state === 'error'}
          feedback={stateFor('downloadRoot')}
        />
      )}
      <div className="settings-item">
        <div className="settings-item-control">
          <div className="settings-item-title">
            <label htmlFor="file-name-format">文件命名格式</label>
            {stateFor('fileNameFormat')}
          </div>
          <p>{serverDownloads ? '下载音轨保存时使用的文件命名规则' : '保存位置由浏览器的下载设置决定'}</p>
          <SettingsChoice
            id="file-name-format"
            label="文件命名格式"
            value={String(values.fileNameFormat)}
            feedback="setting-fileNameFormat-feedback"
            options={[
              { value: 'title-artist', label: '歌名 - 歌手' },
              { value: 'artist-title', label: '歌手 - 歌名' },
              { value: 'title', label: '仅歌名' },
            ]}
            onChange={(value) => editor.edit('fileNameFormat', value as Settings['fileNameFormat'])}
          />
        </div>
      </div>
      {serverDownloads && (
        <>
          <div className="settings-item">
            <div className="settings-item-control">
              <div className="settings-item-title">
                <label htmlFor="concurrency">同时下载任务数</label>
                {stateFor('concurrency')}
              </div>
              <p>多线程并发数，过高可能影响检索稳定性</p>
              <SettingsChoice
                id="concurrency"
                label="同时下载任务数"
                value={String(values.concurrency)}
                feedback="setting-concurrency-feedback"
                options={[1, 2, 3].map((count) => ({
                  value: String(count),
                  label: count + ' 个任务' + (count === 1 ? '（推荐）' : ''),
                }))}
                onChange={(value) => editor.edit('concurrency', Number(value))}
              />
            </div>
          </div>
          {toggle('embedTags', '内嵌元数据（ID3）与封面', '开启后将歌曲信息、专辑封面及歌词直接写入音频文件')}
        </>
      )}
    </SettingsCard>
  )
}
