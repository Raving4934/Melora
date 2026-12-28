import { trackKey } from '../lib/track-key'
import { useId, useLayoutEffect, useRef, useState, type FormEvent, type RefObject } from 'react'
import { useLocation, useNavigate } from 'react-router'
import { Check, ListMusic, LoaderCircle, Plus } from 'lucide-react'
import { api, idPath, invalidate, queryClient, send, useAPI } from '../lib/api'
import { currentDataSignal } from '../lib/data-identity'
import { errorMessage } from '../lib/format'
import { playlistWriteTimeout } from '../lib/playlist-import'
import type { Track, UserPlaylist } from '../lib/types'
import { notify, useUI } from '../stores/ui'
import { Cover, EmptyState, Modal, QueryState } from './UI'

export const userPlaylistsPath = '/library/playlists'
export const userPlaylistPath = (id: string) => `${userPlaylistsPath}/${idPath(id)}`

// 服务端写入成功后照常更新缓存。只有发起操作的页面仍在前台时才自动跳转。
export function usePlaylistNavigation() {
  const navigate = useNavigate()
  const location = useLocation()
  const current = useRef<typeof location | null>(null)
  useLayoutEffect(() => {
    current.current = location
    return () => {
      current.current = null
    }
  }, [location])
  return (to: string, options?: { replace: boolean }) => {
    if (current.current === location) navigate(to, options)
  }
}

export async function cacheUserPlaylist(playlist: UserPlaylist, signal = currentDataSignal()) {
  signal.throwIfAborted()
  const key = [userPlaylistPath(playlist.id)]
  const detailQuery = { queryKey: key, exact: true }
  const query = queryClient.getQueryState(key)
  const interruptedRead = query && query.fetchStatus !== 'idle'
  if (interruptedRead) {
    await queryClient.cancelQueries(detailQuery)
    signal.throwIfAborted()
  }
  const detail = queryClient.getQueryData<UserPlaylist>(key)
  const listed = queryClient
    .getQueryData<UserPlaylist[]>([userPlaylistsPath])
    ?.find((p) => p.id === playlist.id)
  // 服务端统一返回 UTC 纳秒时间。排序和添加的回执可能乱序，不能用毫秒精度比较。
  const newerSummary = listed && listed.updatedAt > playlist.updatedAt
  if (!newerSummary && (!detail || detail.updatedAt <= playlist.updatedAt)) {
    queryClient.setQueryData(key, playlist)
    const {
      tracks: _tracks,
      lastSyncedIDs: _synced,
      excludedImportedIDs: _excluded,
      locallyAddedIDs: _added,
      ...summary
    } = playlist
    queryClient.setQueryData<UserPlaylist[]>([userPlaylistsPath], (current) => {
      if (!current) return [summary]
      return current.some((item) => item.id === playlist.id)
        ? current.map((item) => (item.id === playlist.id ? summary : item))
        : [summary, ...current]
    })
    void queryClient.invalidateQueries({ queryKey: [userPlaylistsPath], exact: true })
    void invalidate('/library/summary')
  }
  // 取消的读取也可能带回另一台设备的后续改动，发布回执后补读活动详情。
  if (interruptedRead || newerSummary) void queryClient.invalidateQueries(detailQuery)
}

export function usePlaylistSheetViewport(content: RefObject<HTMLElement | null>) {
  useLayoutEffect(() => {
    const dialog = content.current?.closest('dialog')
    const viewport = window.visualViewport
    if (!dialog || !viewport) return
    const reset = () => {
      dialog.style.removeProperty('--sheet-viewport-height')
      dialog.style.removeProperty('--sheet-viewport-bottom')
    }
    const fit = () => {
      // 手机键盘可能只缩小可见视口，布局视口和 dvh 仍保持原尺寸。
      if (viewport.scale !== 1 || viewport.height >= window.innerHeight) {
        reset()
        return
      }
      dialog.style.setProperty('--sheet-viewport-height', `${viewport.height}px`)
      const bottom = Math.max(0, window.innerHeight - viewport.height - viewport.offsetTop)
      dialog.style.setProperty('--sheet-viewport-bottom', `${bottom}px`)
    }
    fit()
    viewport.addEventListener('resize', fit)
    viewport.addEventListener('scroll', fit)
    return () => {
      viewport.removeEventListener('resize', fit)
      viewport.removeEventListener('scroll', fit)
      reset()
    }
  }, [content])
}

export function PlaylistFields({
  title,
  description,
  disabled,
  titleRef,
  onTitle,
  onDescription,
}: {
  title: string
  description: string
  disabled: boolean
  titleRef?: RefObject<HTMLInputElement | null>
  onTitle: (value: string) => void
  onDescription: (value: string) => void
}) {
  const id = useId()
  return (
    <div className="playlist-fields">
      <label htmlFor={`${id}-title`}>歌单名称</label>
      <input
        ref={titleRef}
        id={`${id}-title`}
        value={title}
        maxLength={80}
        required
        autoFocus={!titleRef}
        autoComplete="off"
        placeholder="输入歌单名称"
        disabled={disabled}
        onChange={(event) => onTitle(event.target.value)}
      />
      <div className="playlist-field-label">
        <label htmlFor={`${id}-description`}>
          歌单简介 <span>选填</span>
        </label>
        <span>{description.length}/300</span>
      </div>
      <textarea
        id={`${id}-description`}
        value={description}
        maxLength={300}
        rows={3}
        placeholder="输入歌单简介"
        disabled={disabled}
        onChange={(event) => onDescription(event.target.value)}
      />
    </div>
  )
}

export function PlaylistEditor({
  playlist,
  onClose,
  onSaved,
}: {
  playlist?: UserPlaylist
  onClose: () => void
  onSaved: (playlist: UserPlaylist) => void
}) {
  const [title, setTitle] = useState(playlist?.title || '')
  const [description, setDescription] = useState(playlist?.description || '')
  const [pending, setPending] = useState(false)
  const [error, setError] = useState('')
  const nameField = useRef<HTMLInputElement>(null)
  const form = useRef<HTMLFormElement>(null)
  usePlaylistSheetViewport(form)
  const save = async (event: FormEvent) => {
    event.preventDefault()
    if (pending || !title.trim()) return
    const signal = currentDataSignal()
    setPending(true)
    setError('')
    try {
      const result = await send<UserPlaylist>(
        playlist ? userPlaylistPath(playlist.id) : userPlaylistsPath,
        playlist ? 'PUT' : 'POST',
        { title: title.trim(), description: description.trim() },
        signal,
      )
      await cacheUserPlaylist(result, signal)
      signal.throwIfAborted()
      notify(playlist ? '歌单已更新' : '新歌单已创建', 'success')
      onSaved(result)
    } catch (cause) {
      if (!signal.aborted) setError(errorMessage(cause))
    } finally {
      if (!signal.aborted) setPending(false)
    }
  }
  return (
    <Modal
      title={playlist ? '编辑歌单' : '新建歌单'}
      className="playlist-editor"
      mobileSheet={!playlist}
      initialFocus={playlist ? undefined : nameField}
      onClose={() => !pending && onClose()}
    >
      <form
        ref={form}
        className="playlist-form"
        onSubmit={(event) => {
          void save(event)
        }}
      >
        <PlaylistFields
          title={title}
          description={description}
          disabled={pending}
          titleRef={playlist ? undefined : nameField}
          onTitle={setTitle}
          onDescription={setDescription}
        />
        <p className="form-feedback" role={error ? 'alert' : undefined}>
          {error || '\u00a0'}
        </p>
        <div className="modal-actions">
          <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
            取消
          </button>
          <button type="submit" className="button primary fixed-action" disabled={pending || !title.trim()}>
            {pending ? <LoaderCircle size={15} className="spin" /> : <Check size={15} />}
            {playlist ? '保存修改' : '创建歌单'}
          </button>
        </div>
      </form>
    </Modal>
  )
}

export function AddToPlaylistDialog() {
  const tracks = useUI((state) => state.playlistTracks)
  return tracks ? <AddToPlaylist key={JSON.stringify(tracks.map(trackKey))} tracks={tracks} /> : null
}
function AddToPlaylist({ tracks }: { tracks: Track[] }) {
  const [first] = tracks
  const batch = tracks.length > 1
  const playlists = useAPI<UserPlaylist[]>(userPlaylistsPath)
  const [creating, setCreating] = useState(false)
  const [title, setTitle] = useState('')
  const [description, setDescription] = useState('')
  const [pending, setPending] = useState('')
  const [error, setError] = useState('')
  const preview = useRef<HTMLDivElement>(null)
  const createOption = useRef<HTMLButtonElement>(null)
  const restoreCreateFocus = useRef(false)
  usePlaylistSheetViewport(preview)
  useLayoutEffect(() => {
    if (creating || pending || !restoreCreateFocus.current) return
    restoreCreateFocus.current = false
    const dialog = preview.current?.closest('dialog')
    if (dialog) dialog.scrollTop = 0
    createOption.current?.focus({ preventScroll: true })
  }, [creating, pending])
  const close = () => useUI.getState().openPlaylist(null)
  const add = async (playlist?: UserPlaylist) => {
    if (pending || (!playlist && !title.trim())) return
    const signal = currentDataSignal()
    const active = () => !signal.aborted && useUI.getState().playlistTracks === tracks
    setPending(playlist?.id ?? 'create')
    setError('')
    try {
      const target =
        playlist ??
        (await send<UserPlaylist>(
          userPlaylistsPath,
          'POST',
          { title: title.trim(), description: description.trim() },
          signal,
        ))
      if (!active()) return
      if (!playlist) {
        await cacheUserPlaylist(target, signal)
        if (!active()) return
        // 歌单创建已提交。添加失败时保留歌单，从列表继续重试。
        setCreating(false)
        setPending(target.id)
      }
      try {
        const result = await api<UserPlaylist>(`${userPlaylistPath(target.id)}/tracks`, {
          method: 'POST',
          body: JSON.stringify(batch ? { trackIds: tracks.map(trackKey) } : { trackId: trackKey(first) }),
          signal,
          timeoutMs: batch ? playlistWriteTimeout : undefined,
        })
        if (!active()) return
        await cacheUserPlaylist(result, signal)
      } catch (cause) {
        if (active()) {
          const message = errorMessage(cause)
          setError(playlist ? message : `歌单已创建，但歌曲未加入：${message} 请在列表中重试。`)
        }
        return
      }
      if (!active()) return
      notify(
        playlist
          ? `已加入「${target.title}」${batch ? ` · ${tracks.length} 项` : ''}`
          : `已创建「${target.title}」并加入${batch ? ` ${tracks.length} 项` : '歌曲'}`,
        'success',
      )
      close()
    } catch (cause) {
      if (active()) setError(errorMessage(cause))
    } finally {
      if (!signal.aborted) setPending('')
    }
  }
  return (
    <Modal
      className="playlist-choice"
      title={creating ? '新建歌单' : '添加到自建歌单'}
      mobileSheet
      onClose={() => !pending && close()}
    >
      <div className="playlist-track-preview" ref={preview}>
        <Cover src={first.coverUrl} />
        <div>
          <strong>{batch ? `已选 ${tracks.length} 项` : first.title}</strong>
          <span>{batch ? first.title : first.artist}</span>
        </div>
      </div>
      {creating ? (
        <form
          className="playlist-form"
          onSubmit={(event) => {
            event.preventDefault()
            void add()
          }}
        >
          <PlaylistFields
            title={title}
            description={description}
            disabled={!!pending}
            onTitle={setTitle}
            onDescription={setDescription}
          />
          <p className="form-feedback" role={error ? 'alert' : undefined}>
            {error || '\u00a0'}
          </p>
          <div className="modal-actions">
            <button
              type="button"
              className="button secondary"
              disabled={!!pending}
              onClick={() => {
                setCreating(false)
                setError('')
              }}
            >
              返回歌单列表
            </button>
            <button
              type="submit"
              className="button primary fixed-action"
              disabled={!!pending || !title.trim()}
            >
              {pending ? <LoaderCircle className="spin" size={15} /> : <Plus size={15} />}创建并添加
            </button>
          </div>
        </form>
      ) : (
        <>
          <button
            ref={createOption}
            className="playlist-create-option"
            disabled={!!pending}
            onClick={() => {
              restoreCreateFocus.current = true
              setCreating(true)
              setError('')
            }}
          >
            <Plus size={18} />
            <span>新建一张歌单</span>
          </button>
          <div className="playlist-picker" aria-busy={!!pending}>
            <QueryState pending={playlists.isPending} error={playlists.error} retry={playlists.refetch}>
              {!playlists.data?.length ? (
                <EmptyState
                  title="还没有自建歌单"
                  description={batch ? '新建歌单后添加所选内容。' : '新建歌单后添加这首歌曲。'}
                  icon={<ListMusic size={25} />}
                />
              ) : (
                playlists.data.map((playlist) => (
                  <button
                    className="playlist-picker-item"
                    key={playlist.id}
                    disabled={!!pending}
                    aria-label={`加入歌单 ${playlist.title}`}
                    onClick={() => {
                      void add(playlist)
                    }}
                  >
                    <Cover src={playlist.coverUrl} />
                    <span>
                      <strong>{playlist.title}</strong>
                      <small>{playlist.trackCount} 首歌曲</small>
                    </span>
                    {pending === playlist.id ? (
                      <LoaderCircle className="spin" size={17} />
                    ) : (
                      <Plus size={17} />
                    )}
                  </button>
                ))
              )}
            </QueryState>
          </div>
          {error && (
            <p className="form-feedback" role="alert">
              {error}
            </p>
          )}
        </>
      )}
    </Modal>
  )
}
