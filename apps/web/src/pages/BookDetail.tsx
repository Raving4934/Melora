import { trackKey } from '../lib/track-key'
import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import {
  ArrowDownWideNarrow,
  ArrowUpNarrowWide,
  ChevronDown,
  ChevronLeft,
  ChevronRight,
  Heart,
  LocateFixed,
  ListRestart,
} from 'lucide-react'
import { useSearchParams } from 'react-router'
import { catalogPage, useAPI, MAX_CATALOG_PAGE } from '../lib/api'
import { findBookChapter } from '../lib/book-episodes'
import { playBook } from '../lib/play-book'
import { bookCheckpointCompleted, useBookResumePoint } from '../lib/android-sync-progress'
import { usePreference } from '../lib/preferences'
import { setFavorite } from '../lib/favorites'
import { errorMessage, formatTime } from '../lib/format'
import { usePlayer } from '../stores/player'
import { notify } from '../stores/ui'
import { DetailHeader, DetailList, focusRow } from '../components/CollectionDetail'
import { EpisodePicker } from '../components/EpisodePicker'
import { IconButton } from '../components/UI'
import type { BookAlbum, Collection } from '../lib/types'

export function BookDetail({
  album,
  refresh,
  refreshing,
  failedPage,
}: {
  album: BookAlbum
  refresh: () => unknown
  refreshing: boolean
  failedPage?: number
}) {
  const [params, setParams] = useSearchParams()
  const requestedPage = catalogPage(params.get('page'))
  const desc = params.get('sort') === 'desc'
  const availablePages = album.pageSize > 0 ? Math.max(1, Math.ceil(album.total / album.pageSize)) : 1
  const pages = Math.min(MAX_CATALOG_PAGE, availablePages)
  const page = Math.min(album.page, pages)
  const tracks = album.tracks || []
  const visible = desc ? [...tracks].reverse() : tracks
  const root = useRef<HTMLDivElement>(null)
  const [picker, setPicker] = useState(false)
  const [target, setTarget] = useState<{ page: number; id?: string }>()
  const [locating, setLocating] = useState(false)
  const request = useRef<AbortController>(null)
  const checkpoint = useBookResumePoint(album.id)
  const remember = usePreference('rememberProgress')
  const current = usePlayer((s) =>
    s.track &&
    ((s.collectionId === album.id && s.trackIds.includes(trackKey(s.track))) ||
      (s.track.bookAlbumId && 'kw:book_album_' + s.track.bookAlbumId === album.id))
      ? s.track
      : null,
  )
  const saved = remember ? checkpoint : null
  const last = current || saved?.track
  const elapsed = saved?.position || 0
  const progress = last
    ? {
        id: last.id,
        label: current
          ? '当前章节'
          : saved && bookCheckpointCompleted(saved)
            ? '已听完'
            : elapsed
              ? '已听 ' + formatTime(elapsed)
              : '当前章节',
      }
    : undefined
  const favorites = useAPI<Collection[]>('/library/favorites/playlists')
  const liked = favorites.data?.some((item) => item.id === album.id)
  const [saving, setSaving] = useState(false)
  async function favorite() {
    if (saving) return
    setSaving(true)
    try {
      if (await setFavorite('playlists', album, !liked))
        notify(liked ? '已取消收藏听书专辑' : '已收藏听书专辑', 'success')
    } catch (e) {
      notify(errorMessage(e), 'error')
    } finally {
      setSaving(false)
    }
  }
  useEffect(() => () => request.current?.abort(), [])
  useEffect(() => {
    if (album.page > pages)
      setParams({ ...(desc ? { sort: 'desc' } : {}), page: String(pages) }, { replace: true })
  }, [album.page, pages, desc, setParams])
  function go(next: number, id?: string, reverse = desc) {
    request.current?.abort()
    setLocating(false)
    setPicker(false)
    setTarget({ page: next, id })
    if (next !== requestedPage || reverse !== desc)
      setParams({ ...(next > 1 ? { page: String(next) } : {}), ...(reverse ? { sort: 'desc' } : {}) })
    else if (failedPage === next) void refresh()
  }
  useLayoutEffect(() => {
    if (!target || target.page !== album.page) return
    if (target.id) focusRow(root.current, trackKey(album.tracks?.find((t) => t.id === target.id)))
    else root.current?.querySelector('.detail-list')?.scrollIntoView?.({ block: 'start' })
    setTarget(undefined)
  }, [album, target])
  async function locate() {
    if (!last) return
    if (tracks.some((t) => t.id === last.id)) return go(page, last.id)
    request.current?.abort()
    const controller = new AbortController()
    request.current = controller
    const { signal } = controller
    setLocating(true)
    try {
      const found = await findBookChapter(album.id, last.id, signal, album)
      if (!signal.aborted) {
        if (found) go(found.page, last.id)
        else notify('目录中未找到当前章节', 'info')
      }
    } catch (e) {
      if (!signal.aborted) notify(errorMessage(e), 'error')
    } finally {
      if (!signal.aborted) setLocating(false)
    }
  }
  const shown = desc ? pages - page + 1 : page
  const count =
    album.total > 0 ? `共 ${album.total} 集 · 第 ${shown} / ${pages} 页` : `本页 ${tracks.length} 集`
  const failedLabel =
    failedPage === undefined ? undefined : `第 ${desc ? Math.max(1, pages - failedPage + 1) : failedPage} 页`
  const step = desc ? -1 : 1
  const loading = usePlayer((s) => s.pendingCollectionId === album.id)
  return (
    <div className="detail-page" ref={root}>
      <DetailHeader
        item={album}
        kind="听书"
        back="/audiobooks"
        label="返回听书"
        count={failedLabel ? failedLabel + '加载失败' : count}
        refresh={refresh}
        refreshLabel={failedLabel ? '重新加载' + failedLabel : undefined}
        refreshing={refreshing}
        disabled={!tracks.length}
        canResume={!!last}
        play={(resume) =>
          void playBook(
            album.id,
            album.title,
            resume ? last?.id : undefined,
            resume ? 'resume' : 'restart',
            album,
          )
        }
        actions={
          <>
            {last && (
              <IconButton
                label="播放全部"
                disabled={loading}
                onClick={() => void playBook(album.id, album.title, undefined, 'restart', album)}
              >
                <ListRestart size={18} />
              </IconButton>
            )}
            <button
              aria-label={liked ? '已收藏' : '收藏专辑'}
              className={`button secondary ${liked ? 'liked' : ''}`}
              disabled={saving || favorites.isPending}
              onClick={() => void favorite()}
            >
              <Heart size={15} fill={liked ? 'currentColor' : 'none'} />
              <span>{liked ? '已收藏' : '收藏专辑'}</span>
            </button>
          </>
        }
      />
      <DetailList
        kind="听书"
        id={album.id}
        tracks={visible}
        ordinal={(_, i) => (page - 1) * album.pageSize + (desc ? tracks.length - i : i + 1)}
        onPlay={(track) => void playBook(album.id, album.title, track.id, undefined, album)}
        progress={progress}
      >
        <strong className="chapter-title">
          章节目录
          <span>共 {album.total} 章</span>
        </strong>
        <button
          className="detail-tool episode-picker"
          aria-expanded={picker}
          aria-haspopup="dialog"
          disabled={refreshing}
          onClick={() => setPicker(true)}
        >
          选集
          <ChevronDown size={15} />
        </button>
        <button
          className="detail-tool"
          aria-label={desc ? '切换为正序' : '切换为倒序'}
          disabled={refreshing || !album.total || availablePages > MAX_CATALOG_PAGE}
          onClick={() => go(desc ? 1 : pages, undefined, !desc)}
        >
          {desc ? <ArrowDownWideNarrow size={17} /> : <ArrowUpNarrowWide size={17} />}
          {desc ? '倒序' : '正序'}
        </button>
        {last && (
          <IconButton
            label="定位当前章节"
            disabled={locating || refreshing}
            aria-busy={locating}
            onClick={() => void locate()}
          >
            <LocateFixed size={17} />
          </IconButton>
        )}
      </DetailList>
      {availablePages > pages && <span className="episode-heading">当前接口仅提供前 {pages} 页章节</span>}
      {pages > 1 && (
        <nav className="browse-pagination" aria-label="章节分页">
          <button
            className="button secondary small"
            disabled={shown <= 1 || refreshing}
            onClick={() => go(page - step)}
          >
            <ChevronLeft size={15} />
            上一页
          </button>
          <span aria-live="polite">
            {failedLabel && (
              <span className="sr-only">
                {failedLabel}加载失败，仍显示第 {shown} 页。
              </span>
            )}
            <span aria-hidden={!!failedLabel}>
              第 {shown} / {pages} 页
            </span>
          </span>
          <button
            className="button secondary small"
            disabled={shown >= pages || refreshing}
            onClick={() => go(page + step)}
          >
            下一页
            <ChevronRight size={15} />
          </button>
        </nav>
      )}
      {picker && (
        <EpisodePicker
          album={album}
          pages={pages}
          descending={desc}
          close={() => setPicker(false)}
          choose={go}
        />
      )}
    </div>
  )
}
