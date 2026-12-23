import { trackKey } from '../lib/track-key'
import { fetchAttachment, saveAttachment } from '../lib/browser-download'
import { SettingsChoice } from './SettingsChoice'
import { useEffect, useRef, useState } from 'react'
import { Download, FolderOpen, HardDrive, LoaderCircle } from 'lucide-react'
import { Link } from 'react-router'
import { useUI, notify } from '../stores/ui'
import { api, APIError, useAPI, send, invalidate, idPath, useDownloadMode } from '../lib/api'
import type { Settings, Track } from '../lib/types'
import { currentDataSignal } from '../lib/data-identity'
import { errorMessage, isHighResolutionQuality, qualityName } from '../lib/format'
import {
  SOURCE_REQUIRED_MESSAGE,
  guardOnlineOperation,
  handleSourceRequiredError,
  isSourceRequiredError,
} from '../lib/source-state'
import { Cover, Modal, QueryState } from './UI'
import './DownloadDialog.css'

const unsupportedDownload = '当前音源不支持下载此曲目，请先选择可用的 LX 音源。'

export function DownloadDialog({ playerTheme = false }: { playerTheme?: boolean }) {
  const tracks = useUI((state) => state.downloadTracks)
  const mode = useDownloadMode()
  return tracks && mode !== 'disabled' ? (
    <DownloadForm
      key={mode + JSON.stringify(tracks.map(({ id }) => id))}
      browser={mode === 'browser'}
      tracks={tracks}
      playerTheme={playerTheme}
    />
  ) : null
}
function downloadQuality(qualities: string[], preferred: string) {
  const highResolution = isHighResolutionQuality(preferred)
    ? qualities.find(isHighResolutionQuality)
    : undefined
  return qualities.includes(preferred) ? preferred : (highResolution ?? qualities[0] ?? 'standard')
}

function DownloadForm({
  tracks,
  playerTheme,
  browser,
}: {
  tracks: Track[]
  playerTheme: boolean
  browser: boolean
}) {
  const transfer = useRef<AbortController | null>(null)
  useEffect(() => () => transfer.current?.abort(), [tracks])
  const [first] = tracks
  const batch = tracks.length > 1
  const [quality, setQuality] = useState<string | null>(null)
  const [embedTags, setEmbedTags] = useState<boolean | null>(null)
  const [pending, setPending] = useState(false)
  const [error, setError] = useState('')
  const queued = useRef(new Set<string>())
  const settings = useAPI<Settings>('/settings')
  // 当前播放器/队列可能来自旧LX源，弹窗必须重新读取当前可用能力。
  const details = useAPI<Track>(`/tracks/${idPath(trackKey(first))}`, !batch)
  const defaultQuality = settings.data?.defaultQuality ?? 'standard'
  const qualities = batch
    ? [...new Set([defaultQuality, 'standard', ...tracks.flatMap((track) => track.qualities ?? [])])]
    : (details.data?.qualities ?? [])
  const capabilityFailed = !batch && !!details.backgroundError
  const preferredQuality = quality ?? defaultQuality
  const selectedQuality = downloadQuality(qualities, preferredQuality)
  const selectedEmbedTags = embedTags ?? settings.data?.embedTags ?? true
  const readingCapability = !batch && details.isFetching
  const unsupported = !batch && (!details.data?.canDownload || !qualities.length)
  const close = () => {
    if (pending && !browser) return
    transfer.current?.abort()
    useUI.getState().openDownload(null)
  }
  const start = async () => {
    if (pending || readingCapability || !settings.data || (!browser && !settings.data.downloadRoot)) return
    if (!batch && !guardOnlineOperation(first, 'download')) {
      setError(SOURCE_REQUIRED_MESSAGE)
      return
    }
    if (capabilityFailed || unsupported) return
    const owner = currentDataSignal()
    const active = () => !owner.aborted && useUI.getState().downloadTracks === tracks
    setPending(true)
    setError('')
    if (browser) {
      const controller = new AbortController()
      transfer.current = controller
      const cancel = () => controller.abort()
      owner.addEventListener('abort', cancel, { once: true })
      try {
        if (!active()) return
        const attachment = await fetchAttachment(tracks.map(trackKey), selectedQuality, controller.signal)
        if (!active() || controller.signal.aborted) return
        saveAttachment(attachment)
        useUI.getState().openDownload(null)
        notify(batch ? '已将 ZIP 文件交给浏览器保存' : '已交给浏览器保存', 'success')
      } catch (cause) {
        if (active() && !controller.signal.aborted)
          setError(
            handleSourceRequiredError(cause, 'download') ? SOURCE_REQUIRED_MESSAGE : errorMessage(cause),
          )
      } finally {
        owner.removeEventListener('abort', cancel)
        if (transfer.current === controller) transfer.current = null
        if (active()) setPending(false)
      }
      return
    }
    const initialCount = queued.current.size
    let failure = ''
    try {
      for (const track of tracks) {
        if (queued.current.has(trackKey(track))) continue
        try {
          // 只读取将要提交的曲目，避免打开批量弹窗时同时向目录发送大量请求。
          const current = batch
            ? await api<Track>(`/tracks/${idPath(trackKey(track))}`, { signal: owner })
            : details.data
          if (!active()) return
          if (!current?.canDownload || !current.qualities?.length) {
            failure ||= `${track.title}：${unsupportedDownload}`
            continue
          }
          await send(
            '/downloads',
            'POST',
            {
              trackId: trackKey(track),
              quality: downloadQuality(current.qualities, selectedQuality),
              // 保存方式由弹窗统一设置，独立歌词和封面文件关闭。
              writeLyrics: false,
              writeCover: false,
              embedTags: selectedEmbedTags,
            },
            owner,
          )
          if (!active()) return
          queued.current.add(trackKey(track))
        } catch (cause) {
          if (!active()) return
          if (!batch) {
            failure = handleSourceRequiredError(cause, 'download')
              ? SOURCE_REQUIRED_MESSAGE
              : errorMessage(cause)
            break
          }
          const message = isSourceRequiredError(cause) ? SOURCE_REQUIRED_MESSAGE : errorMessage(cause)
          if (
            cause instanceof APIError &&
            ([0, 401, 429].includes(cause.status) ||
              (cause.status === 403 && cause.code !== 'download_not_allowed') ||
              [
                'data_identity_changed',
                'downloads_disabled',
                'downloads_unavailable',
                'invalid_download_root',
              ].includes(cause.code))
          ) {
            failure = message
            break
          }
          failure ||= `${track.title}：${message}`
        }
      }
      if (queued.current.size > initialCount) void invalidate('/downloads')
      if (failure) {
        setError(
          batch
            ? `已将 ${queued.current.size}/${tracks.length} 项加入下载队列。${failure} 可重试其余项目。`
            : failure,
        )
        return
      }
      useUI.getState().openDownload(null)
      notify(batch ? `已将 ${tracks.length} 项加入下载队列` : '已加入下载队列', 'success')
    } finally {
      if (!owner.aborted) setPending(false)
    }
  }
  return (
    <Modal
      className="download-dialog"
      mobileSheet
      playerTheme={playerTheme}
      title={batch ? '批量下载' : '下载'}
      onClose={close}
    >
      <div className="download-song">
        <Cover src={first.coverUrl} />
        <div>
          <strong>{batch ? `已选 ${tracks.length} 项` : first.title}</strong>
          <span>{batch ? '将按各曲目当前可用的音质下载。' : `${first.artist} · ${first.album}`}</span>
        </div>
      </div>
      <QueryState
        pending={settings.isPending || (!batch && details.isPending)}
        error={settings.error || (batch ? null : details.error)}
        retry={() => {
          void settings.refetch()
          if (!batch) void details.refetch()
        }}
      >
        {!browser && !settings.data?.downloadRoot ? (
          <div className="download-unconfigured">
            <FolderOpen size={25} />
            <h3>先选择一个音乐保存位置</h3>
            <p>请先在设置中选择下载目录。</p>
            <Link to="/settings#download-settings" className="button primary" onClick={close}>
              前往下载设置
            </Link>
          </div>
        ) : (
          <>
            <label className="field-label" htmlFor="download-quality">
              {batch ? '优先音质' : '下载音质'}
            </label>
            {playerTheme ? (
              <SettingsChoice
                inline
                id="download-quality"
                label={batch ? '优先音质' : '下载音质'}
                value={selectedQuality}
                options={qualities.map((value) => ({ value, label: qualityName(value) }))}
                fallback="暂无可用音质"
                disabled={pending || readingCapability}
                onChange={setQuality}
              />
            ) : (
              <select
                id="download-quality"
                value={selectedQuality}
                disabled={pending || readingCapability || !qualities.length}
                onChange={(event) => setQuality(event.target.value)}
              >
                {qualities.length === 0 && <option value="standard">暂无可用音质</option>}
                {qualities.map((value) => (
                  <option key={value} value={value}>
                    {qualityName(value)}
                  </option>
                ))}
              </select>
            )}
            {browser ? (
              <p className="browser-download-note" role="status">
                {pending
                  ? batch
                    ? '正在打包，完成后由浏览器保存…'
                    : '正在接收音频，完成后由浏览器保存…'
                  : batch
                    ? '将原始音频打包为 ZIP，由浏览器选择保存位置。无法获取的曲目会列在包内。'
                    : '原始音频由浏览器保存，不会加入服务器下载任务。'}
              </p>
            ) : (
              <>
                <div className="save-location">
                  <HardDrive size={17} />
                  <div>
                    <span>保存位置</span>
                    <code>{settings.data?.downloadRoot}</code>
                  </div>
                </div>
                <fieldset className="download-attachments download-save-mode" disabled={pending}>
                  <legend>保存方式</legend>
                  <label className="download-embed-option">
                    <input
                      type="checkbox"
                      checked={selectedEmbedTags}
                      onChange={(event) => setEmbedTags(event.target.checked)}
                    />
                    内嵌歌曲信息、歌词与封面
                  </label>
                  <p className="download-mode-note">开启后将可用内容写入音频，不另存歌词或封面文件。</p>
                </fieldset>
              </>
            )}
            <div role="alert" className={batch ? 'form-feedback' : 'inline-error'}>
              {error ||
                (capabilityFailed
                  ? `无法刷新当前音质：${errorMessage(details.backgroundError)}`
                  : unsupported
                    ? unsupportedDownload
                    : '')}
            </div>
            {capabilityFailed && (
              <button
                className="text-button"
                disabled={readingCapability}
                onClick={() => {
                  void details.refetch()
                }}
              >
                重新读取音质
              </button>
            )}
            <div className="modal-actions">
              <button className="button secondary" onClick={close} disabled={pending && !browser}>
                取消
              </button>
              <button
                className="button primary"
                disabled={pending || readingCapability || capabilityFailed || unsupported}
                onClick={() => {
                  void start()
                }}
              >
                {pending ? <LoaderCircle size={16} className="spin" /> : <Download size={16} />}
                {browser ? (batch ? '下载 ZIP' : '下载到本机') : '确认下载'}
              </button>
            </div>
          </>
        )}
      </QueryState>
    </Modal>
  )
}
