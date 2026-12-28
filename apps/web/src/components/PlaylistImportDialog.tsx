import { Check, FileInput, LoaderCircle, RefreshCw } from 'lucide-react'
import { useCallback, useEffect, useId, useRef, useState } from 'react'
import { APIError } from '../lib/api'
import {
  commitPlaylistImport,
  previewPlaylistImport,
  type PlaylistImportPreview,
  type PlaylistImportTarget,
} from '../lib/playlist-import'
import { currentDataSignal } from '../lib/data-identity'
import { errorMessage } from '../lib/format'
import { useSourceNames } from '../lib/source-names'
import type { Track, UserPlaylist } from '../lib/types'
import { notify } from '../stores/ui'
import { Cover, Modal } from './UI'
import { cacheUserPlaylist, usePlaylistSheetViewport } from './UserPlaylists'
import './PlaylistImportDialog.css'

type Review = { target: PlaylistImportTarget; preview: PlaylistImportPreview }
type Busy = 'reading' | 'saving'

function PreviewTracks({ tracks, remaining = 0 }: { tracks: Track[]; remaining?: number }) {
  return (
    <ul className="playlist-import-tracks">
      {tracks.map((track) => (
        <li key={track.id}>
          <span>{track.title}</span>
          {track.artist && <small>{track.artist}</small>}
        </li>
      ))}
      {remaining > 0 && <li className="muted">还有 {remaining} 首</li>}
    </ul>
  )
}

function PreviewDiff({ preview }: { preview: PlaylistImportPreview }) {
  return (
    <div className="playlist-import-diff">
      <details>
        <summary>新增 {preview.addedCount} 首</summary>
        {preview.addedCount ? (
          <PreviewTracks tracks={preview.added} remaining={preview.addedCount - preview.added.length} />
        ) : (
          <p className="muted">没有新增歌曲</p>
        )}
      </details>
      <details>
        <summary>移除 {preview.removedCount} 首</summary>
        {preview.removedCount ? (
          <PreviewTracks tracks={preview.removed} remaining={preview.removedCount - preview.removed.length} />
        ) : (
          <p className="muted">{preview.partial ? '已保留现有歌曲' : '没有待移除歌曲'}</p>
        )}
      </details>
    </div>
  )
}

export function PlaylistImportDialog({
  initial,
  heading,
  onClose,
  onSaved,
}: {
  initial?: PlaylistImportTarget
  heading?: { title: string; coverUrl: string }
  onClose: () => void
  onSaved: (playlist: UserPlaylist) => void
}) {
  const [input, setInput] = useState('')
  const [review, setReview] = useState<Review>()
  const [lastRequest, setLastRequest] = useState<PlaylistImportTarget>()
  const [duplicateId, setDuplicateId] = useState('')
  const [busy, setBusy] = useState<Busy>()
  const [canSave, setCanSave] = useState(false)
  const [error, setError] = useState('')
  const request = useRef<AbortController | null>(null)
  const importReview = useRef<Review>(undefined)
  const content = useRef<HTMLDivElement>(null)
  const field = useRef<HTMLTextAreaElement>(null)
  const titleId = useId()
  const statusId = useId()
  const sourceName = useSourceNames()
  usePlaylistSheetViewport(content)
  const run = useCallback(
    async <T,>(
      status: Busy,
      action: (signal: AbortSignal) => Promise<T>,
      accept: (response: T, signal: AbortSignal) => void | Promise<void>,
    ) => {
      if (request.current) return
      const owner = currentDataSignal()
      if (owner.aborted) return
      const controller = new AbortController()
      const signal = controller.signal
      const cancel = () => controller.abort(owner.reason)
      owner.addEventListener('abort', cancel, { once: true })
      request.current = controller
      setBusy(status)
      setError('')
      try {
        const response = await action(signal)
        signal.throwIfAborted()
        await accept(response, signal)
      } catch (cause) {
        if (!signal.aborted) {
          if (status === 'saving' && cause instanceof APIError && cause.status === 409) setCanSave(false)
          setError(errorMessage(cause))
        }
      } finally {
        owner.removeEventListener('abort', cancel)
        if (request.current === controller) {
          request.current = null
          if (!signal.aborted) setBusy(undefined)
        }
      }
    },
    [],
  )
  const read = useCallback(
    (target: PlaylistImportTarget) => {
      void run(
        'reading',
        (signal) => {
          setCanSave(false)
          setLastRequest(target)
          return previewPlaylistImport(target, signal)
        },
        (preview) => {
          const result = { target, preview }
          if (target.source) importReview.current = result
          setReview(result)
          setCanSave(true)
          setDuplicateId(preview.duplicates?.[0]?.id ?? '')
        },
      )
    },
    [run],
  )
  const initialSource = initial?.source
  const initialPlaylist = initial?.playlistId
  useEffect(() => {
    let open = true
    // 组件在 Strict Mode 重挂载时，只向服务端发起一次首读。
    queueMicrotask(() => {
      if (!open) return
      if (initialPlaylist) read({ playlistId: initialPlaylist })
      else if (initialSource) read({ source: initialSource })
    })
    return () => {
      open = false
      request.current?.abort()
      request.current = null
    }
  }, [initialPlaylist, initialSource, read])

  const update = !!(lastRequest?.playlistId || initialPlaylist)
  const preview = review?.preview
  const summary = preview ?? heading
  const duplicates = update ? [] : (preview?.duplicates ?? [])
  const ready = !!preview?.token && lastRequest === review?.target
  const close = () => {
    if (busy !== 'saving') onClose()
  }
  function changeInput(value: string) {
    setInput(value)
    importReview.current = undefined
    setReview(undefined)
    setLastRequest(undefined)
    setError('')
  }
  function returnToImport() {
    const previous = importReview.current
    if (!previous) return
    setReview(previous)
    setLastRequest(previous.target)
    setCanSave(true)
    setError('')
  }
  function save() {
    if (!ready || !preview || !canSave) return
    void run(
      'saving',
      (signal) => commitPlaylistImport(preview.token, !!duplicates.length, signal),
      async (playlist, signal) => {
        await cacheUserPlaylist(playlist, signal)
        signal.throwIfAborted()
        notify(
          update
            ? preview.partial
              ? '已保存本次读取的歌单变更'
              : preview.changed
                ? '歌单已更新'
                : '原歌单没有新变化'
            : `已导入「${playlist.title}」`,
          'success',
        )
        onSaved(playlist)
      },
    )
  }
  const previewButton = update ? '确认更新' : duplicates.length ? '另存为副本' : '导入歌单'
  const status =
    busy === 'reading' ? (update ? '正在对比原歌单…' : '正在读取在线歌单…') : busy ? '正在保存歌单…' : ''
  return (
    <Modal
      title={update ? '从原歌单更新' : '导入在线歌单'}
      className="playlist-import-dialog"
      mobileSheet
      initialFocus={initial ? undefined : field}
      onClose={close}
    >
      <div className="playlist-import-content" ref={content}>
        {!initial && (
          <form
            className="playlist-fields playlist-import-form"
            onSubmit={(event) => {
              event.preventDefault()
              const source = input.trim()
              if (!busy && source) read(lastRequest?.source === source ? lastRequest : { source })
            }}
          >
            <label htmlFor={titleId}>歌单分享链接或文本</label>
            <textarea
              ref={field}
              id={titleId}
              aria-describedby={statusId}
              value={input}
              rows={2}
              maxLength={4096}
              spellCheck={false}
              disabled={!!busy}
              placeholder="粘贴平台分享链接或整段分享内容"
              onChange={(event) => changeInput(event.target.value)}
            />
            <div className="playlist-import-form-footer">
              <p id={statusId}>网易云、QQ 音乐、酷我、酷狗、咪咕</p>
              <button className="button secondary" type="submit" disabled={!!busy || !input.trim()}>
                {busy === 'reading' && !update ? (
                  <LoaderCircle size={16} className="spin" aria-hidden="true" />
                ) : (
                  <FileInput size={16} aria-hidden="true" />
                )}
                读取歌单
              </button>
            </div>
          </form>
        )}
        {summary && (
          <div className="playlist-track-preview playlist-import-summary">
            <Cover src={summary.coverUrl} />
            <div>
              <strong title={summary.title}>{summary.title}</strong>
              <span>
                {preview
                  ? [sourceName(preview.source.source), `${update ? '更新后 ' : ''}${preview.total} 首`].join(
                      ' · ',
                    )
                  : update
                    ? '读取原歌单'
                    : '准备导入'}
              </span>
            </div>
          </div>
        )}
        {error ? (
          <p className="playlist-import-status" role="alert" data-error="true">
            {error}
          </p>
        ) : (
          <p className={preview || !status ? 'sr-only' : 'playlist-import-status'} role="status">
            {status}
          </p>
        )}
        {ready && preview && (
          <section
            aria-label={update ? '更新预览' : '歌单预览'}
            aria-busy={!!busy}
            className="playlist-import-review"
          >
            {(preview.partial || preview.warning) && (
              <p className="playlist-import-note">
                {preview.warning ||
                  (update ? '原歌单尚未读全，本次保留现有歌曲。' : '本次可保存已读取的歌曲。')}
              </p>
            )}
            {update ? (
              <>
                {preview.addedCount === 0 && preview.removedCount === 0 && (
                  <p className="playlist-import-note">
                    {preview.changed ? '本次更新可能包含排序或歌曲信息变化。' : '原歌单曲目没有变化。'}
                  </p>
                )}
                <PreviewDiff preview={preview} />
              </>
            ) : (
              preview.tracks?.length > 0 && (
                <div className="playlist-import-song-preview">
                  <PreviewTracks
                    tracks={preview.tracks.slice(0, 4)}
                    remaining={preview.total - Math.min(4, preview.tracks.length)}
                  />
                </div>
              )
            )}
            {duplicates.length > 0 && (
              <div className="playlist-import-duplicates">
                <strong>已导入相同来源</strong>
                {duplicates.length > 1 ? (
                  <select
                    aria-label="选择要更新的歌单"
                    value={duplicateId}
                    disabled={!!busy}
                    onChange={(event) => setDuplicateId(event.target.value)}
                  >
                    {duplicates.map((item) => (
                      <option key={item.id} value={item.id}>
                        {item.title}
                      </option>
                    ))}
                  </select>
                ) : (
                  <span>{duplicates[0]!.title}</span>
                )}
                <button
                  className="button secondary"
                  type="button"
                  disabled={!!busy || !duplicateId}
                  onClick={() => read({ playlistId: duplicateId })}
                >
                  <RefreshCw size={16} aria-hidden="true" />
                  更新已有歌单
                </button>
              </div>
            )}
          </section>
        )}
        <div className="modal-actions playlist-import-actions">
          <button type="button" className="button secondary" disabled={busy === 'saving'} onClick={close}>
            取消
          </button>
          {update && importReview.current && (
            <button className="button secondary" type="button" disabled={!!busy} onClick={returnToImport}>
              返回导入
            </button>
          )}
          {lastRequest && (initial || update || !!error) && (
            <button
              className="button secondary"
              type="button"
              disabled={!!busy}
              onClick={() => read(lastRequest)}
            >
              {busy === 'reading' ? (
                <LoaderCircle size={16} className="spin" aria-hidden="true" />
              ) : (
                <RefreshCw size={16} aria-hidden="true" />
              )}
              重新读取
            </button>
          )}
          <button
            className="button primary"
            type="button"
            disabled={!!busy || !ready || !canSave}
            onClick={save}
          >
            {busy === 'saving' ? (
              <LoaderCircle size={16} className="spin" aria-hidden="true" />
            ) : (
              <Check size={16} aria-hidden="true" />
            )}
            {previewButton}
          </button>
        </div>
      </div>
    </Modal>
  )
}
