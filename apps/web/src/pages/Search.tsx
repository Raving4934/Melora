import { DrawerMenu } from '../components/DrawerMenu'
import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { Heart, LoaderCircle, SearchX } from 'lucide-react'
import { Link, useLocation, useSearchParams } from 'react-router'
import { ChromeBackdrop } from '../components/ChromeBackdrop'
import { catalogPage, MAX_CATALOG_PAGE, refreshContent, useAPI } from '../lib/api'
import { useUnavailableBookIds } from '../lib/book-availability'
import {
  isSavedMusic,
  savedMusicPath,
  toggleSavedMusic,
  useSavedMusic,
  type SavedMusic,
} from '../lib/saved-music'
import type { SearchResult } from '../lib/types'
import {
  aggregateSourceLabel,
  CatalogWarnings,
  CollectionGrid,
  Cover,
  EmptyState,
  IconButton,
  PageHeader,
  QueryState,
  SourceName,
} from '../components/UI'
import { CollectionGridSkeleton, TrackListSkeleton } from '../components/ListSkeleton'
import { rememberSearchPlatform, useSearchPlatform } from '../lib/search-platform'
import { TrackList } from '../components/TrackList'
import { SearchBox, SearchHistory, recordSearch } from '../components/SearchBox'
import { SearchStarter } from './SearchStarter'
import './Browse.css'
import './Search.css'

const searchTypes = [
  ['track', '歌曲'],
  ['playlist', '歌单'],
  ['artist', '歌手'],
  ['album', '专辑'],
  ['book', '有声书'],
] as const
export type SearchType = (typeof searchTypes)[number][0]

export function SearchPage() {
  const [params, setParams] = useSearchParams()
  const q = params.get('q') || ''
  const requestedType = params.get('type') || 'track'
  const type = searchTypes.find(([value]) => value === requestedType)?.[0] ?? 'track'
  // 有声书当前只使用酷我目录，以免向不支持的其它平台发送查询。
  const source = useSearchPlatform(params)
  const location = useLocation()
  const origin = location.state?.music
  const music =
    type === 'track' && isSavedMusic(origin) && origin.title === q && origin.source === source
      ? origin
      : undefined
  const page = catalogPage(params.get('page'))
  const searchPath = `/search?q=${encodeURIComponent(q)}&type=${encodeURIComponent(type)}&source=${encodeURIComponent(source)}&page=${page}`
  const query = useAPI<SearchResult>(searchPath, !!q.trim())
  const [lastView, setLastView] = useState({ q, type, source, page })
  useEffect(() => {
    if (query.data && !query.isPlaceholderData) setLastView({ q, type, source, page })
  }, [q, type, source, page, query.data, query.isPlaceholderData])
  // 保留上一查询的内容及其标签，不把旧歌曲误当成新类型/新平台的结果。
  const view = query.isPlaceholderData ? lastView : { q, type, source, page }
  const unavailable = useUnavailableBookIds()
  const books =
    view.type === 'book' ? (query.data?.albums ?? []).filter((album) => !unavailable.has(album.id)) : []
  const searchPage = useRef<HTMLDivElement>(null)
  const region = useRef<HTMLDivElement>(null)
  const regionHeight = useRef(420)
  useLayoutEffect(() => {
    if (query.isFetching || !region.current) return
    const element = region.current
    const measure = () => {
      regionHeight.current = Math.max(420, element.getBoundingClientRect().height)
    }
    measure()
    if (typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(measure)
    observer.observe(element)
    return () => observer.disconnect()
  }, [query.data, query.isFetching])

  const update = (key: string, value: string) =>
    setParams(
      (previous) => {
        const next = new URLSearchParams(previous)
        next.set(key, value)
        if (key !== 'page') next.delete('page')
        return next
      },
      key === 'page' && music ? { state: { music } } : undefined,
    )
  const submitTerm = (term: string) => {
    recordSearch(term, type)
    update('q', term)
  }
  useLayoutEffect(() => {
    const main = searchPage.current?.closest('main')
    if (main) main.scrollTop = 0
  }, [q, type, source, page])
  return (
    <div ref={searchPage} className="search-page">
      <PageHeader title="搜索" />
      <div className="search-controls chrome-strip">
        <DrawerMenu />
        <div className="search-type-tabs" role="group" aria-label="搜索类型">
          {searchTypes.map(([value, label]) => (
            <button
              key={value}
              type="button"
              aria-pressed={type === value}
              onClick={() => update('type', value)}
            >
              {label}
            </button>
          ))}
        </div>
        <SearchBox
          source={source}
          onPlatform={(id) => {
            rememberSearchPlatform(id)
            update('source', id)
          }}
          onRepeat={() => void refreshContent(query)}
        />
        {type === 'book' && (
          <span className="sr-only">
            有声书结果来自
            <SourceName id="kw" />
          </span>
        )}
        <ChromeBackdrop />
      </div>
      {!q.trim() ? (
        <>
          <SearchHistory type={type} onSearch={submitTerm} />
          <SearchStarter type={type} source={source} onSearch={submitTerm} />
        </>
      ) : (
        <section className="section search-results">
          <div className="search-summary">
            <span className="result-scope">
              <span className="result-kind">
                {searchTypes.find(([key]) => key === view.type)?.[1]}结果 ·{' '}
              </span>
              {view.source === 'all' ? aggregateSourceLabel : <SourceName id={view.source} />}
              <span className="sr-only"> · “{view.q}” 的搜索结果</span>
            </span>
            <CatalogWarnings path={searchPath} retry={() => refreshContent(query)} busy={query.isFetching} />
            <span className="result-count">
              {query.isFetching && <LoaderCircle className="query-activity" size={14} aria-hidden="true" />}
              {query.data ? `${query.data.total.toLocaleString('zh-CN')} 个结果` : '—'}
            </span>
          </div>
          <div className="sr-only" role="status" aria-atomic="true">
            {query.isPlaceholderData && view.q !== q
              ? `正在查询“${q}”，当前仍为“${view.q}”的结果`
              : query.isFetching
                ? '正在更新搜索结果'
                : query.data
                  ? `“${view.q}”共 ${query.data.total} 个结果`
                  : ''}
          </div>
          <div
            ref={region}
            aria-busy={query.isFetching}
            className="search-result-region"
            style={{ minHeight: query.isFetching ? regionHeight.current : 420 }}
          >
            <QueryState
              key={view.type}
              pending={query.isPending}
              error={query.error}
              retry={query.refetch}
              fallback={<ResultSkeleton type={view.type} />}
            >
              {view.type === 'book' && books.length === 0 && (query.data?.total ?? 0) > 0 ? (
                <EmptyState
                  title="本页暂无可用版本"
                  description={
                    query.data?.hasMore ? '可以继续翻页查找其他版本。' : '可以换个关键词查找其他版本。'
                  }
                  icon={<SearchX size={28} />}
                />
              ) : query.data?.total === 0 ? (
                <EmptyState
                  title="没有找到相关内容"
                  description="换个关键词，或试试其他音源和搜索类型。"
                  icon={<SearchX size={28} />}
                />
              ) : view.type === 'playlist' ? (
                <CollectionGrid items={query.data?.playlists || []} />
              ) : view.type === 'artist' ? (
                <ArtistGrid artists={query.data?.artists ?? []} source={view.source} />
              ) : view.type === 'book' ? (
                <CollectionGrid
                  items={books.map((album) => ({
                    id: album.id,
                    providerId: 'kw',
                    title: album.title,
                    artist: album.artist,
                    description: album.artist,
                    coverUrl: album.coverUrl,
                    trackCount: album.trackCount,
                    category: '有声专辑',
                  }))}
                  linkFor={(item) => `/audiobooks/albums/${encodeURIComponent(item.id)}`}
                  kind="有声专辑"
                  unit="集"
                />
              ) : view.type === 'album' ? (
                <AlbumResults albums={query.data?.albums ?? []} source={view.source} />
              ) : (
                <TrackList
                  showPlatform={view.source === 'all'}
                  single
                  tracks={query.data?.tracks || []}
                  music={query.isPlaceholderData ? undefined : music}
                />
              )}
            </QueryState>
          </div>
          {(view.page > 1 || query.data?.hasMore) && (
            <nav className="search-pagination" aria-label="搜索分页">
              <button
                className="button secondary small"
                disabled={page <= 1 || query.isFetching}
                onClick={() => update('page', String(page - 1))}
              >
                上一页
              </button>
              <span>第 {view.page} 页</span>
              <button
                className="button secondary small"
                disabled={page >= MAX_CATALOG_PAGE || !query.data?.hasMore || query.isFetching}
                onClick={() => update('page', String(page + 1))}
              >
                下一页
              </button>
            </nav>
          )}
        </section>
      )}
    </div>
  )
}

function ResultSkeleton({ type }: { type: SearchType }) {
  if (type === 'track') return <TrackListSkeleton count={10} />
  if (type === 'artist') return <ArtistGrid source="all" />
  if (type === 'album') return <AlbumResults source="all" />
  return <CollectionGridSkeleton count={12} />
}

function SearchFavoriteButton({ item, liked }: { item: SavedMusic; liked: boolean }) {
  const action = liked ? '取消收藏' : '收藏'
  return (
    <IconButton
      className="search-result-favorite"
      label={action + ' ' + item.title}
      data-tooltip={action}
      aria-pressed={liked}
      onClick={() => toggleSavedMusic(item)}
    >
      <Heart size={16} fill={liked ? 'currentColor' : 'none'} aria-hidden="true" />
    </IconButton>
  )
}

function AlbumResults({ albums, source }: { albums?: SearchResult['albums']; source: string }) {
  const saved = useSavedMusic()
  const liked = new Set(saved.filter((item) => item.kind === 'album').map((item) => item.id))
  return (
    <div className="collection-grid">
      {(albums ?? Array.from({ length: 12 }, () => null)).map((album, index) => {
        if (!album)
          return (
            <div key={index} className="collection-item album-item">
              <div className="album-link">
                <span className="cover skeleton-block" />
                <span className="album-copy">
                  <strong>
                    <span className="skeleton-block skeleton-line" />
                  </strong>
                  <span className="collection-meta">
                    <span className="skeleton-block skeleton-line" />
                  </span>
                </span>
              </div>
            </div>
          )
        const item: SavedMusic = { ...album, kind: 'album', source }
        return (
          <div key={item.id} className="collection-item album-item">
            <Link className="album-link" to={savedMusicPath(item)} state={{ music: item }}>
              <Cover src={item.coverUrl} />
              <span className="album-copy">
                <strong>{item.title}</strong>
                <span className="collection-meta">
                  {item.artist} · {item.trackCount} 首作品
                </span>
              </span>
            </Link>
            <SearchFavoriteButton item={item} liked={liked.has(item.id)} />
          </div>
        )
      })}
    </div>
  )
}

function ArtistGrid({ artists, source }: { artists?: SearchResult['artists']; source: string }) {
  const saved = useSavedMusic()
  const liked = new Set(saved.filter((item) => item.kind === 'artist').map((item) => item.id))
  const grid = useRef<HTMLDivElement>(null)
  const [columns, setColumns] = useState(3)
  useLayoutEffect(() => {
    const element = grid.current
    if (!element) return
    const measure = () => {
      const width = element.clientWidth
      setColumns(Math.max(3, Math.round(width / 110)))
    }
    measure()
    if (typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(measure)
    observer.observe(element)
    return () => observer.disconnect()
  }, [])

  // 每两行相差一个头像，首尾不满一行时居中，DOM 顺序仍按搜索相关性排列。
  const cells = artists ?? Array.from({ length: (columns * 2 - 1) * 3 }, () => null)
  const firstRow = cells.length > columns ? columns - 1 : columns
  return (
    <div
      className="artist-grid"
      ref={grid}
      style={{ gridTemplateColumns: `repeat(${columns * 2}, minmax(0, 1fr))` }}
    >
      {cells.map((artist, index) => {
        const cell = index % (firstRow + columns)
        const offset = cell < firstRow ? cell : cell - firstRow
        const capacity = cell < firstRow ? firstRow : columns
        const length = Math.min(capacity, cells.length - index + offset)
        const start = columns - length + offset * 2 + 1
        const edge = Math.abs(start - columns) / columns
        const diameter = 75 - Math.round(21 * edge ** 2)
        const position = { gridColumn: `${start} / span 2` }
        const size = { width: `${diameter}%` }
        if (!artist)
          return (
            <div key={index} className="artist-bubble" style={position}>
              <div className="artist-link">
                <span className="artist-portrait skeleton-block" style={size} />
                <span className="artist-label skeleton-block" />
              </div>
            </div>
          )
        const name = artist.name.trim()
        const item: SavedMusic = {
          id: artist.id,
          kind: 'artist',
          title: artist.name,
          coverUrl: artist.coverUrl,
          trackCount: artist.trackCount,
          source,
        }
        const count = artist.trackCount > 0 ? `${artist.trackCount} 首作品` : ''
        // 同一搜索词常出现在多个名字开头，中文名取末尾两字便于辨认。
        const initial = name.match(/\p{Script=Han}{2}$/u)?.[0] ?? Array.from(name)[0]?.toUpperCase()
        return (
          <div key={item.id} className="artist-bubble" style={position}>
            <Link
              className="artist-link"
              to={savedMusicPath(item)}
              state={{ music: item }}
              aria-label={count ? `${name} ${count}` : name}
            >
              <span className="artist-portrait" style={size} aria-hidden="true">
                <span className="artist-monogram">{initial}</span>
                {artist.coverUrl && <Cover src={artist.coverUrl} />}
              </span>
              <span className="artist-label">{name}</span>
              {count && <span className="artist-count">{count}</span>}
            </Link>
            <SearchFavoriteButton item={item} liked={liked.has(item.id)} />
          </div>
        )
      })}
    </div>
  )
}
