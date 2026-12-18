import { useIsMutating, useMutation } from '@tanstack/react-query'
import { useId, useState } from 'react'
import { DirectoryBrowser } from '../components/DownloadDirectory'
import { SectionHeader } from '../components/UI'
import { queryClient, send, useAPI } from '../lib/api'
import { currentDataSignal } from '../lib/data-identity'
import { errorMessage } from '../lib/format'
import { resetLocalMatches } from '../lib/local-playback'
import type { Session } from '../lib/types'

export type LocalMusicConfig = {
  autoComplete: boolean
  preferLocal: boolean
  enabled: boolean
  root: string
  excludeShort: boolean
  excludeSmall: boolean
  configured: boolean
  fnos: boolean
}

type LocalMusicPatch = Partial<
  Pick<
    LocalMusicConfig,
    'enabled' | 'root' | 'excludeShort' | 'excludeSmall' | 'autoComplete' | 'preferLocal'
  >
>
const path = '/local-music/settings'
const directoriesPath = '/local-music/directories'
const settingsQuery = { queryKey: [path], exact: true }
const sessionQuery = { queryKey: ['/auth/session'], exact: true }
const settingsMutation = { mutationKey: [path], exact: true }

export function LocalMusicSettings() {
  const settings = useAPI<LocalMusicConfig>(path)
  const config = settings.data
  const [directory, setDirectory] = useState<string | null>(null)
  const save = useMutation({
    ...settingsMutation,
    networkMode: 'always',
    mutationFn: async ({ patch, owner }: { patch: LocalMusicPatch; owner: AbortSignal }) => {
      const result = await send<LocalMusicConfig>(path, 'PATCH', patch, owner)
      await Promise.all([queryClient.cancelQueries(settingsQuery), queryClient.cancelQueries(sessionQuery)])
      owner.throwIfAborted()
      queryClient.setQueryData(settingsQuery.queryKey, result)
      queryClient.setQueryData<Session>(
        sessionQuery.queryKey,
        (session) =>
          session && {
            ...session,
            localMusicEnabled: result.enabled,
            localPlaybackEnabled: result.enabled && result.configured && result.preferLocal,
          },
      )
      const libraryChanged =
        patch.root !== undefined ||
        patch.enabled !== undefined ||
        patch.excludeShort !== undefined ||
        patch.excludeSmall !== undefined
      if (libraryChanged)
        void queryClient.resetQueries({
          predicate: ({ queryKey: [key] }) =>
            typeof key === 'string' && (key === '/local-music' || key.startsWith('/local-music?')),
        })
      if (libraryChanged || patch.preferLocal !== undefined) resetLocalMatches()
      return result
    },
  })
  const saving = useIsMutating(settingsMutation) > 0
  const issue = save.error ?? settings.error
  const locked = !config || saving
  const directoryHint = config?.fnos
    ? '请先在飞牛应用设置的「可访问文件」中授权音乐目录。'
    : '请先挂载可读取的音乐目录，并设置 MELORA_MUSIC_ROOT。'

  function commit(patch: LocalMusicPatch) {
    if (!config || queryClient.isMutating(settingsMutation)) return
    save.mutate({ patch, owner: currentDataSignal() })
  }

  return (
    <section id="local-music-settings" className="settings-section" tabIndex={-1} aria-busy={saving}>
      <SectionHeader title="本地音乐" />
      <div className="settings-card-body">
        <MusicSwitch
          label="启用本地音乐"
          description="启用后在导航栏显示「本地歌曲」"
          checked={config?.enabled ?? false}
          disabled={locked}
          onChange={(enabled) => commit({ enabled })}
        />
        <div className="settings-item local-music-directory">
          <div className="local-music-directory-details">
            <strong>音乐目录</strong>
            <p title={config?.root}>
              <bdi dir="ltr">{config?.root || '未选择目录'}</bdi>
            </p>
          </div>
          <div className="local-music-directory-actions">
            <button
              type="button"
              className="button secondary small"
              aria-haspopup="dialog"
              disabled={!config}
              aria-disabled={saving || undefined}
              onClick={() => {
                if (!locked) setDirectory('')
              }}
            >
              选择目录
            </button>
            <button
              type="button"
              className="button secondary small"
              disabled={!config?.root}
              aria-disabled={saving || undefined}
              onClick={() => commit({ root: '' })}
            >
              取消选择
            </button>
          </div>
          {config && (!config.root || (config.enabled && !config.configured)) && (
            <p className="local-music-directory-hint">
              {config.root
                ? '无法读取已选目录，请检查目录的访问权限或重新选择。'
                : config.fnos
                  ? '从飞牛「可访问文件」已授权的目录中选择。'
                  : directoryHint}
            </p>
          )}
        </div>
        <MusicSwitch
          label="优先播放本地歌曲"
          description="搜索和歌单中的歌曲有本地版本时，优先使用音乐目录里的文件。"
          checked={config?.preferLocal ?? true}
          disabled={locked}
          onChange={(preferLocal) => commit({ preferLocal })}
        />
        <MusicSwitch
          label="排除短音频"
          description="跳过已知时长小于 60 秒的音频"
          checked={config?.excludeShort ?? true}
          disabled={locked}
          onChange={(excludeShort) => commit({ excludeShort })}
        />
        <MusicSwitch
          label="排除小音频"
          description="跳过小于 1 MiB 的音频文件"
          checked={config?.excludeSmall ?? true}
          disabled={locked}
          onChange={(excludeSmall) => commit({ excludeSmall })}
        />
        <MusicSwitch
          label="播放时补全歌曲信息"
          description="联网补全缺失的歌手、专辑、年份和封面，仅用于播放展示。歌词单独自动匹配，不修改原文件。"
          checked={config?.autoComplete ?? false}
          disabled={locked}
          onChange={(autoComplete) => commit({ autoComplete })}
        />
        <div className="local-music-settings-feedback" data-error={!!issue}>
          <span role="status">
            {saving
              ? '保存中…'
              : issue
                ? errorMessage(issue)
                : settings.isPending
                  ? '正在读取设置…'
                  : save.isSuccess
                    ? '已保存'
                    : ''}
          </span>
          {issue && (
            <button
              type="button"
              className="text-button"
              disabled={saving}
              onClick={() => {
                if (save.error && save.variables) commit(save.variables.patch)
                else void settings.refetch()
              }}
            >
              重试
            </button>
          )}
        </div>
      </div>
      {directory !== null && (
        <DirectoryBrowser
          title="选择音乐目录"
          endpoint={directoriesPath}
          path={directory}
          onBrowse={setDirectory}
          onSelect={(root) => commit({ root })}
          onClose={() => setDirectory(null)}
          emptyRootMessage={directoryHint}
          fnos={config?.fnos}
          mobileSheet
        />
      )}
    </section>
  )
}

function MusicSwitch({
  label,
  description,
  checked,
  disabled,
  onChange,
}: {
  label: string
  description: string
  checked: boolean
  disabled: boolean
  onChange: (checked: boolean) => void
}) {
  const id = useId()
  return (
    <div className="settings-item">
      <div className="settings-item-control">
        <strong id={id}>{label}</strong>
        <p id={id + '-detail'}>{description}</p>
        <button
          type="button"
          className="switch"
          role="switch"
          aria-labelledby={id}
          aria-describedby={id + '-detail'}
          aria-checked={checked}
          aria-disabled={disabled}
          onClick={() => {
            if (!disabled) onChange(!checked)
          }}
        >
          <span />
        </button>
      </div>
    </div>
  )
}
