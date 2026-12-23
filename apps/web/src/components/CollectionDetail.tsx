import { trackKey } from '../lib/track-key'
import { useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { Link } from 'react-router'
import {
  CheckCheck,
  ChevronLeft,
  Download,
  Heart,
  ListChecks,
  ListMusic,
  ListPlus,
  LoaderCircle,
  LocateFixed,
  Pause,
  Play,
  RefreshCw,
  Search,
} from 'lucide-react'
import { queryClient, useDownloadMode } from '../lib/api'
import { saveFavorites } from '../lib/favorites'
import { errorMessage, formatPlayCount } from '../lib/format'
import { downloadLocalMusic, localMusicBatchLimit } from '../lib/local-music'
import { currentDataSignal } from '../lib/data-identity'
import { canMatchLocal } from '../lib/local-playback'
import { guardOnlineOperation } from '../lib/source-state'
import type { Collection, Track } from '../lib/types'
import { player, usePlayer } from '../stores/player'
import { notify, useUI } from '../stores/ui'
import { BookCover } from './BookCover'
import { Cover, IconButton, QueryState, SourceName } from './UI'
import { TrackList, type DetailRows } from './TrackList'
import { PlaylistPager, playlistPageSize } from './PlaylistPager'
import { TrackListSkeleton } from './ListSkeleton'
import './CollectionDetail.css'

type Kind = DetailRows['kind']

export function CollectionDetailSkeleton({ book = false }: { book?: boolean }) {
  return (
    <div className="detail-page" aria-hidden="true">
      <div className="detail-hero">
        <span className="cover skeleton-block" />
        <div className="detail-copy skeleton-copy">
          <span className="skeleton-block skeleton-line" />
          <span className="skeleton-block skeleton-line" />
        </div>
        <span className="detail-buttons skeleton-block" />
      </div>
      <div className="detail-list" data-kind={book ? '听书' : undefined}>
        <div className="detail-tools" />
        <TrackListSkeleton />
      </div>
    </div>
  )
}

export function DetailHeader({
  item,
  kind,
  back,
  label,
  count,
  actions,
  refresh,
  refreshLabel,
  refreshing,
  play,
  canResume,
  disabled,
}: {
  item: Collection
  kind: Exclude<Kind, '收藏'>
  back: string
  label: string
  count: string
  actions?: ReactNode
  refresh: () => unknown
  refreshLabel?: string
  refreshing: boolean
  play: (resume: boolean) => void
  canResume?: boolean
  disabled: boolean
}) {
  const active = usePlayer(
    (s) => s.collectionId === item.id && !!s.track && s.trackIds.includes(trackKey(s.track)),
  )
  const playing = usePlayer((s) => active && s.playing)
  const loading = usePlayer((s) => s.pendingCollectionId === item.id || (active && s.loading))
  const book = kind === '听书'
  const resume = active || canResume
  const plays = item.playCountLabel || (item.playCount && formatPlayCount(item.playCount))
  return (
    <header className="detail-hero">
      {book ? (
        <BookCover albumId={item.id} src={item.coverUrl} loading="eager" />
      ) : (
        <Cover src={item.coverUrl} loading="eager" />
      )}
      <div className="detail-copy">
        <div className="detail-byline">
          <Link to={back} aria-label={label}>
            <ChevronLeft size={17} />
            {kind}
          </Link>
          <span>
            <SourceName id={item.providerId} />
          </span>
          {!!plays && <span>{plays} 次播放</span>}
        </div>
        <h1>{item.title}</h1>
        <div className="detail-meta">
          {item.artist && (
            <span>
              {book ? '演播：' : ''}
              {item.artist}
            </span>
          )}
          <span>{count}</span>
        </div>
        {item.description && <p className="detail-summary">{item.description}</p>}
      </div>
      <div className="detail-buttons">
        <button
          type="button"
          className="button primary"
          disabled={loading || (!resume && disabled)}
          aria-busy={loading}
          onClick={() => (active ? player.toggle() : play(!!canResume))}
        >
          {loading ? (
            <LoaderCircle size={16} className="spin" />
          ) : playing ? (
            <Pause size={15} fill="currentColor" />
          ) : (
            <Play size={15} fill="currentColor" />
          )}
          {playing ? '暂停播放' : resume ? (book ? '继续收听' : '继续播放') : '播放全部'}
        </button>
        {actions}
        <IconButton
          label={refreshLabel ?? (book ? '刷新专辑' : '刷新' + kind)}
          disabled={refreshing}
          onClick={() => void refresh()}
        >
          <RefreshCw size={16} className={refreshing ? 'spin' : ''} />
        </IconButton>
      </div>
    </header>
  )
}

export function focusRow(root: HTMLElement | null, id?: string) {
  const row = Array.from(root?.querySelectorAll<HTMLElement>('[data-track-id]') || []).find(
    (el) => el.dataset.trackId === id,
  )
  if (!row) return
  row.scrollIntoView?.({ block: 'center' })
  row.querySelector('button')?.focus({ preventScroll: true })
  if (!window.matchMedia?.('(prefers-reduced-motion: reduce)').matches)
    row.animate?.(
      [
        { backgroundColor: 'var(--blue-soft)', offset: 0 },
        { backgroundColor: 'var(--blue-soft)', offset: 0.65 },
        { backgroundColor: 'transparent' },
      ],
      1200,
    )
}

export function DetailList({
  kind,
  id,
  tracks,
  children,
  ordinal,
  onPlay,
  progress,
  pending = false,
  error = null,
  retry,
  emptyTitle,
  emptyContent,
  toolbarHost,
  paginate = false,
  rowActions,
  showTitle = true,
}: ({ kind: Exclude<Kind, '收藏'>; id: string } | { kind: '收藏'; id?: never }) & {
  tracks: Track[]
  children?: ReactNode
  ordinal?: DetailRows['ordinal']
  onPlay?: DetailRows['onPlay']
  progress?: DetailRows['progress']
  pending?: boolean
  error?: Error | null
  retry?: () => unknown
  emptyTitle?: string
  emptyContent?: ReactNode
  toolbarHost?: HTMLElement | null
  paginate?: boolean
  rowActions?: (track: Track, index: number) => ReactNode
  showTitle?: boolean
}) {
  const book = kind === '听书'
  const removeFavorites = kind === '收藏'
  const downloadMode = useDownloadMode()
  const downloadsEnabled = downloadMode !== 'disabled'
  const root = useRef<HTMLElement>(null)
  const selectButton = useRef<HTMLButtonElement>(null)
  const selectAll = useRef<HTMLButtonElement>(null)
  const [search, setSearch] = useState('')
  const [page, setPage] = useState(0)
  const locate = useRef<string>(undefined)
  const [selected, setSelected] = useState<Map<string, { track: Track; order: number }> | null>(null)
  useEffect(() => {
    setSearch('')
    setPage(0)
    setSelected(null)
  }, [id])
  const anchor = useRef<string>(undefined)
  const current = usePlayer((s) => trackKey(s.track))
  useEffect(() => {
    if (book) return
    const ids = new Set(tracks.map(trackKey))
    setSelected((previous) => {
      if (!previous || [...previous.keys()].every((key) => ids.has(key))) return previous
      if (!removeFavorites) return null
      const remaining = new Map([...previous].filter(([key]) => ids.has(key)))
      return remaining.size ? remaining : null
    })
  }, [book, removeFavorites, tracks])
  const keyword = search.trim().toLowerCase()
  const visible = useMemo(
    () =>
      keyword
        ? tracks.filter((t) => [t.title, t.artist, t.album].some((s) => s?.toLowerCase().includes(keyword)))
        : tracks,
    [keyword, tracks],
  )
  const numbers = useMemo(() => new Map(tracks.map((t, i) => [trackKey(t), i + 1])), [tracks])
  const pages = paginate ? Math.max(1, Math.ceil(visible.length / playlistPageSize)) : 1
  const currentPage = Math.min(page, pages - 1)
  const offset = currentPage * playlistPageSize
  const rows = useMemo(
    () => (pages > 1 ? visible.slice(offset, offset + playlistPageSize) : visible),
    [visible, pages, offset],
  )
  // 定位目标可能在其他页，等当页 DOM 更新后再滚动和聚焦。
  useLayoutEffect(() => {
    if (locate.current && rows.some((track) => trackKey(track) === locate.current)) {
      focusRow(root.current, locate.current)
      locate.current = undefined
    }
  }, [rows])
  const number = ordinal ?? ((t: Track) => numbers.get(trackKey(t))!)
  const picked =
    selected &&
    (removeFavorites
      ? tracks.filter((track) => selected.has(trackKey(track)))
      : [...selected.values()].sort((a, b) => a.order - b.order).map((v) => v.track))
  const [saving, setSaving] = useState(false)
  const favoriteLabel = removeFavorites ? '取消收藏' : '收藏'
  const localDownloads = picked?.filter((track) => track.providerId === 'local' && track.canDownload) ?? []
  async function favorite() {
    if (!picked?.length || saving) return
    const ids = new Set(queryClient.getQueryData<Track[]>(['/library/favorites/tracks'])?.map(trackKey))
    const fresh = picked.filter((item) => ids.has(trackKey(item)) === removeFavorites)
    if (!fresh.length) {
      notify(removeFavorites ? '所选歌曲已移出收藏' : '所选内容已收藏')
      return
    }
    setSaving(true)
    try {
      if (await saveFavorites('tracks', fresh, !removeFavorites, book ? id : undefined)) {
        notify('已' + favoriteLabel + ' ' + fresh.length + (book ? ' 集' : ' 首'), 'success')
        setSelected((prev) => (prev === selected ? null : prev))
      }
    } catch (error) {
      notify(errorMessage(error), 'error')
    } finally {
      setSaving(false)
    }
  }
  const selecting = !!selected
  const wasSelecting = useRef(false)
  useLayoutEffect(() => {
    if (selecting) selectAll.current?.focus({ preventScroll: true })
    else if (wasSelecting.current && !document.querySelector('dialog[open]'))
      selectButton.current?.focus({ preventScroll: true })
    wasSelecting.current = selecting
  }, [selecting])
  useEffect(() => {
    if (!selecting) return
    function escape(e: KeyboardEvent) {
      if (e.key === 'Escape' && !root.current?.closest('[inert]') && !document.querySelector('dialog[open]'))
        setSelected(null)
    }
    document.addEventListener('keydown', escape)
    return () => document.removeEventListener('keydown', escape)
  }, [selecting])
  function select(from: number, to: number, add: boolean) {
    const next = new Map(selected)
    for (let i = from; i <= to; i++) {
      const track = visible[i]!
      if (add) next.set(trackKey(track), { track, order: number(track, i) })
      else next.delete(trackKey(track))
    }
    setSelected(next)
  }
  function toggle(track: Track, index: number, range: boolean) {
    const start = range ? visible.findIndex((t) => trackKey(t) === anchor.current) : -1
    anchor.current = trackKey(track)
    if (start >= 0) select(Math.min(index, start), Math.max(index, start), true)
    else select(index, index, !selected?.has(trackKey(track)))
  }
  const all = !!visible.length && visible.every((t) => selected?.has(trackKey(t)))
  function apply(action: 'play' | 'queue' | 'download' | 'playlist') {
    if (!picked?.length) return
    if (action === 'play') {
      if (!canMatchLocal(picked[0]!) && !guardOnlineOperation(picked[0]!, 'batch')) return
      if (id) void player.playCollection(id, picked)
      else void player.play(picked[0]!, picked)
    } else if (action === 'queue') {
      const n = player.enqueue(picked)
      notify(n ? '已加入播放队列 · ' + n + (book ? ' 集' : ' 首') : '已在播放队列中', 'success')
    } else if (action === 'playlist') useUI.getState().openPlaylist(picked)
    else {
      if (localDownloads.length > localMusicBatchLimit) {
        notify(`每次最多下载 ${localMusicBatchLimit} 首本地歌曲，请减少选择。`, 'error')
        return
      }
      const online = picked.filter((track) => track.providerId !== 'local')
      if (downloadMode === 'browser' && online.length > 500) {
        notify('浏览器每次最多下载 500 首在线歌曲，请减少选择。', 'error')
        return
      }
      const downloadable = downloadsEnabled && online.find((track) => track.canDownload)
      const canOpenOnline = downloadable && guardOnlineOperation(downloadable, 'download')
      if (!canOpenOnline && !localDownloads.length) return
      if (localDownloads.length) {
        const owner = currentDataSignal()
        void downloadLocalMusic(localDownloads.map((track) => track.id)).catch((error) => {
          if (!owner.aborted) notify(errorMessage(error), 'error')
        })
      }
      if (canOpenOnline) useUI.getState().openDownload(online)
    }
    setSelected(null)
  }
  const count = picked?.length || 0
  const toolbar = (
    <div className="detail-tools">
      {picked ? (
        <>
          <button
            className="detail-tool"
            ref={selectAll}
            onClick={() => select(0, visible.length - 1, !all)}
            disabled={!visible.length}
          >
            <CheckCheck size={17} />
            {all ? '取消全选' : book ? '全选本页' : '全选'}
          </button>
          <span className="detail-count" role="status">
            已选 {count}
          </span>
          <div className="detail-bulk">
            <IconButton
              label={favoriteLabel + '所选'}
              disabled={!count || saving}
              onClick={() => void favorite()}
            >
              {saving ? (
                <LoaderCircle className="spin" size={16} />
              ) : (
                <Heart size={16} fill={removeFavorites ? 'currentColor' : 'none'} />
              )}
              <span aria-hidden="true">{favoriteLabel}</span>
            </IconButton>
            <IconButton label="播放所选" disabled={!count} onClick={() => apply('play')}>
              <Play size={16} />
              <span aria-hidden="true">播放</span>
            </IconButton>
            <IconButton label="加入播放队列" disabled={!count} onClick={() => apply('queue')}>
              <ListMusic size={18} />
              <span aria-hidden="true">入队</span>
            </IconButton>
            <IconButton label="添加到歌单" disabled={!count} onClick={() => apply('playlist')}>
              <ListPlus size={17} />
              <span aria-hidden="true">歌单</span>
            </IconButton>
            {(downloadsEnabled || localDownloads.length > 0) && (
              <IconButton
                label="下载所选"
                disabled={!localDownloads.length && !picked.some((t) => t.canDownload)}
                onClick={() => apply('download')}
              >
                <Download size={16} />
                <span aria-hidden="true">下载</span>
              </IconButton>
            )}
          </div>
          <button className="detail-tool detail-cancel" onClick={() => setSelected(null)}>
            取消
          </button>
        </>
      ) : (
        <>
          {children ?? (
            <>
              {showTitle && <strong>{kind === '榜单' ? '榜单歌曲' : '歌曲列表'}</strong>}
              <label className="detail-search">
                <Search size={16} />
                <input
                  type="search"
                  placeholder="搜索歌曲、歌手"
                  aria-label="筛选歌曲"
                  value={search}
                  onChange={(e) => {
                    setPage(0)
                    setSearch(e.target.value)
                  }}
                />
              </label>
              {current && numbers.has(current) && (
                <IconButton
                  label="定位当前播放"
                  onClick={() => {
                    const targetPage = paginate
                      ? Math.floor((numbers.get(current)! - 1) / playlistPageSize)
                      : 0
                    if (keyword || currentPage !== targetPage) {
                      locate.current = current
                      setSearch('')
                      setPage(targetPage)
                    } else {
                      focusRow(root.current, current)
                    }
                  }}
                >
                  <LocateFixed size={17} />
                </IconButton>
              )}
            </>
          )}
          <button
            className="detail-tool detail-select"
            ref={selectButton}
            onClick={() => {
              anchor.current = undefined
              setSelected(new Map())
            }}
            disabled={!visible.length || pending || !!error}
          >
            <ListChecks size={18} />
            多选
          </button>
        </>
      )}
    </div>
  )
  return (
    <section
      className="detail-list"
      data-kind={kind}
      ref={root}
      aria-label={book ? '章节' : '歌曲列表'}
      data-selecting={selecting}
    >
      {toolbarHost ? createPortal(toolbar, toolbarHost) : toolbar}
      <QueryState
        pending={pending}
        error={error}
        retry={retry}
        fallback={<TrackListSkeleton />}
        empty={!visible.length && !emptyContent}
        emptyTitle={keyword ? '没有匹配的歌曲' : emptyTitle || (book ? '这一页没有章节' : kind + '暂无歌曲')}
      >
        {visible.length || !emptyContent ? (
          <TrackList
            tracks={rows}
            collectionId={id}
            actions={rowActions && ((track) => rowActions(track, numbers.get(trackKey(track))! - 1))}
            detail={{
              kind,
              ordinal: (track, index) => number(track, index + offset),
              selected: selected ? new Set(selected.keys()) : undefined,
              onSelect: (track, index, range) => toggle(track, index + offset, range),
              onPlay:
                onPlay ??
                (id && (keyword || pages > 1)
                  ? (track) => void player.playCollection(id, tracks, track)
                  : undefined),
              progress,
            }}
          />
        ) : (
          emptyContent
        )}
      </QueryState>
      <PlaylistPager
        label="歌曲分页"
        page={currentPage}
        pages={pages}
        onPage={(next) => {
          setPage(next)
          root.current?.scrollIntoView?.({ block: 'start' })
        }}
      />
    </section>
  )
}
