import { trackKey } from '../lib/track-key'
import { DrawerHeading } from '../components/DrawerMenu'
import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import {
  Flame,
  ChartNoAxesColumn,
  Music2,
  ListMusic,
  ChevronLeft,
  ChevronRight,
  FileInput,
  Heart,
  Pause,
  Play,
  RefreshCw,
} from 'lucide-react'
import { Link, useLocation, useParams } from 'react-router'
import { refreshContent, useAPI } from '../lib/api'
import { useCollectionDetail } from '../lib/collection-tracks'
import { useSourceNames } from '../lib/source-names'
import { setFavorite } from '../lib/favorites'
import type { Collection, DiscoveryFeed, Track } from '../lib/types'
import { CollectionGrid, Cover, IconButton, QueryState } from '../components/UI'
import { CollectionGridSkeleton } from '../components/ListSkeleton'
import { DetailHeader, DetailList, CollectionDetailSkeleton } from '../components/CollectionDetail'
import { PlaylistImportDialog } from '../components/PlaylistImportDialog'
import { userPlaylistPath, usePlaylistNavigation } from '../components/UserPlaylists'
import { canImportPlaylist } from '../lib/playlist-import'
import { player, usePlayer } from '../stores/player'
import { notify } from '../stores/ui'
import { errorMessage } from '../lib/format'

import { discoveryQueues, recommendations, type RecommendationKind } from '../lib/discovery'
import { DiscoverBooks } from './DiscoverBooks'
import './Browse.css'
import './Discover.css'

// 详情切换时沿用结果区高度，直到新的标题、封面和曲目可一起显示。
function ResultRegion({ pending, children }: { pending: boolean; children: ReactNode }) {
  const region = useRef<HTMLDivElement>(null)
  const height = useRef(300)
  const pendingRef = useRef(pending)

  useLayoutEffect(() => {
    pendingRef.current = pending
    if (!pending && region.current) {
      height.current = Math.max(300, Math.ceil(region.current.getBoundingClientRect().height))
    }
  }, [pending])

  useLayoutEffect(() => {
    const element = region.current
    if (!element) return
    const measure = () => {
      if (!pendingRef.current) {
        height.current = Math.max(300, Math.ceil(element.getBoundingClientRect().height))
      }
    }
    measure()
    if (typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(measure)
    observer.observe(element)
    return () => observer.disconnect()
  }, [])
  return (
    <div className="browse-results" ref={region} style={{ minHeight: pending ? height.current : 300 }}>
      {children}
    </div>
  )
}

export function ChartDetailPage() {
  return <CatalogDetail kind="榜单" />
}

const recommendationPath = '/recommendations/daily'

function DailyDate() {
  const [date, setDate] = useState(() => new Date())
  useEffect(() => {
    const tomorrow = new Date(date)
    tomorrow.setHours(24, 0, 0, 0)
    const timer = window.setTimeout(() => setDate(new Date()), Math.max(0, tomorrow.getTime() - Date.now()))
    return () => window.clearTimeout(timer)
  }, [date])
  return (
    <time aria-label={date.toLocaleDateString('zh-CN')}>
      <b>{String(date.getDate()).padStart(2, '0')}</b>
      {date.toLocaleDateString('en-US', { month: 'short' })}
    </time>
  )
}

function FeatureCard({
  kind,
  tracks,
  pending,
}: {
  kind: RecommendationKind
  tracks: Track[]
  pending: boolean
}) {
  const { id, title } = recommendations[kind]
  const current = usePlayer((s) =>
    s.collectionId === id && s.track && s.trackIds.includes(trackKey(s.track)) ? s.track : null,
  )
  const song = current ?? tracks[0]
  const playing = usePlayer((s) => s.playing) && !!current
  function play() {
    if (playing) player.pause()
    else if (current) void player.resume()
    else if (song) void player.playCollection(id, tracks)
  }
  return (
    <article className="discover-feature" aria-label={title} aria-busy={pending}>
      <Link to={'/discover/' + kind} aria-label={'查看' + title + '完整清单 ' + tracks.length + ' 首'}>
        {song?.coverUrl && <Cover src={song.coverUrl} loading="eager" fetchPriority="high" />}
        {kind === 'daily' && <DailyDate />}
        <span className="discover-feature-copy">
          <strong>{title}</strong>
          <small>
            {song ? [song.title, song.artist].filter(Boolean).join(' · ') : pending ? '' : '查看清单'}
          </small>
        </span>
      </Link>
      <IconButton
        label={song ? (playing ? '暂停 ' : '播放 ') + song.title : '播放' + title}
        disabled={!song}
        onClick={play}
      >
        {playing ? <Pause size={21} fill="currentColor" /> : <Play size={21} fill="currentColor" />}
      </IconButton>
    </article>
  )
}

function DiscoverRow({ label, children }: { label: string; children: ReactNode }) {
  const row = useRef<HTMLDivElement>(null)
  const [edges, setEdges] = useState({ left: false, right: false })
  useLayoutEffect(() => {
    const el = row.current!
    function update() {
      const left = el.scrollLeft > 1
      const right = el.scrollLeft + el.clientWidth < el.scrollWidth - 1
      setEdges((prev) => (prev.left === left && prev.right === right ? prev : { left, right }))
    }
    update()
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(update)
    observer?.observe(el)
    if (el.firstElementChild) observer?.observe(el.firstElementChild)
    el.addEventListener('scroll', update, { passive: true })
    return () => {
      observer?.disconnect()
      el.removeEventListener('scroll', update)
    }
  }, [])
  function move(direction: number) {
    const el = row.current!
    // 不足两屏时一次到底，长歌单保留部分重叠以便定位。
    const step = el.scrollWidth <= el.clientWidth * 2 ? el.clientWidth : el.clientWidth * 0.84
    el.scrollBy({ left: direction * step })
  }
  return (
    <div className="discover-row">
      <div className="discover-scroll" ref={row}>
        {children}
      </div>
      <button
        type="button"
        className="discover-prev"
        disabled={!edges.left}
        aria-label={label + '向左翻页'}
        onClick={() => move(-1)}
      >
        <ChevronLeft size={18} />
      </button>
      <button
        type="button"
        className="discover-next"
        disabled={!edges.right}
        aria-label={label + '向右翻页'}
        onClick={() => move(1)}
      >
        <ChevronRight size={18} />
      </button>
    </div>
  )
}

export function DiscoverPage() {
  const result = useAPI<DiscoveryFeed>(recommendationPath)
  const { daily, guess } = discoveryQueues(result.data)
  const playlists = (result.data?.playlists || []).slice(0, 6)
  const playbackError = usePlayer((s) =>
    s.collectionId === recommendations.daily.id || s.collectionId === recommendations.guess.id
      ? s.error
      : null,
  )
  const loading = usePlayer((s) => s.loading)
  return (
    <div className="discover-page">
      <DrawerHeading title="发现" />
      <DiscoverRow label="发现推荐">
        <div className="discover-top">
          <FeatureCard kind="daily" tracks={daily} pending={result.isPending} />
          <FeatureCard kind="guess" tracks={guess} pending={result.isPending} />
          <nav className="discover-links" aria-label="发现快捷入口">
            <Link to="/discover/million">
              百万热播
              <Flame aria-hidden="true" />
            </Link>
            <Link to="/discover/new-tracks">
              新歌推荐
              <Music2 aria-hidden="true" />
            </Link>
            <Link to="/playlists">
              歌单广场
              <ListMusic aria-hidden="true" />
            </Link>
            <Link to="/">
              官方榜单
              <ChartNoAxesColumn aria-hidden="true" />
            </Link>
          </nav>
        </div>
      </DiscoverRow>
      {playbackError && (
        <div className="discovery-inline-error" role="alert">
          <span>{playbackError}</span>
          <button
            type="button"
            className="text-button"
            disabled={loading}
            onClick={() => void player.retry()}
          >
            重试播放
          </button>
        </div>
      )}
      <section
        className="discover-playlists"
        aria-labelledby="featured-playlists"
        aria-busy={result.isFetching}
      >
        <header className="discover-heading">
          <h2 id="featured-playlists">推荐精选歌单</h2>
          <div className="discover-tools">
            <IconButton
              label="刷新发现推荐"
              disabled={result.isFetching}
              onClick={() => void refreshContent(result)}
            >
              <RefreshCw size={15} className={result.isFetching ? 'spin' : ''} />
            </IconButton>
            <Link to="/playlists">
              查看更多
              <ChevronRight size={16} />
            </Link>
          </div>
        </header>
        <QueryState pending={result.isPending} fallback={<CollectionGridSkeleton count={6} />} error={null}>
          {playlists.length ? (
            <DiscoverRow label="精选歌单">
              <CollectionGrid items={playlists} />
            </DiscoverRow>
          ) : (
            <div className="discovery-inline-error" role="alert">
              <span>{result.error?.message || '暂未获取精选歌单'}</span>
              <button
                type="button"
                className="text-button"
                disabled={result.isFetching}
                onClick={() => void refreshContent(result)}
              >
                重试
              </button>
            </div>
          )}
        </QueryState>
      </section>
      <DiscoverBooks />
    </div>
  )
}

export function RecommendationPage({ kind }: { kind: RecommendationKind }) {
  const [batch, setBatch] = useState(0)
  const base = useAPI<DiscoveryFeed>(recommendationPath)
  const more = useAPI<DiscoveryFeed>(recommendationPath + '?batch=' + batch, batch > 0)
  const result = batch > 0 ? more : base
  const tracks = discoveryQueues(base.data, more.data, more.isPlaceholderData ? batch - 1 : batch)[kind]
  const { id, title } = recommendations[kind]
  const sourceName = useSourceNames()
  const issues = result.data?.issues
  const sources = issues?.length ? issues.map((issue) => issue.sourceId) : result.data?.unavailableSources
  const failed = [...new Set(sources)].map((source) => sourceName(source)).join('、')
  const warning = failed
    ? '部分推荐未更新（' + failed + '）'
    : (result.backgroundError || result.error)?.message
  return (
    <CollectionDetail
      collection={{
        id,
        title,
        providerId: '发现',
        category: '推荐',
        description: '',
        coverUrl: tracks[0]?.coverUrl || '',
        trackCount: tracks.length,
      }}
      tracks={tracks}
      pending={base.isPending}
      error={tracks.length ? null : base.error || result.error}
      refreshing={result.isFetching}
      refresh={() => refreshContent(result)}
      refreshLabel={warning ? '刷新歌单 · ' + warning : undefined}
      kind="歌单"
      backToDiscover
      actions={
        kind === 'guess' && (
          <button
            type="button"
            className="button secondary"
            disabled={base.isPending || result.isFetching}
            onClick={() => setBatch((n) => n + 1)}
          >
            <RefreshCw size={15} className={result.isFetching ? 'spin' : ''} />
            换一批
          </button>
        )
      }
    />
  )
}

export function NewTracksPage() {
  const [area, setArea] = useState('all')
  const result = useAPI<{
    tracks: Track[]
    areas: { id: string; name: string }[]
  }>(`/discovery/new-tracks?area=${encodeURIComponent(area)}`)
  const tracks = result.data?.tracks || []
  const featuredTrack = tracks[0]

  return (
    <div className="new-tracks-page">
      <CollectionDetail
        backToDiscover
        collection={{
          id: `new-tracks-${area}`,
          providerId: '新歌首发',
          title: '新歌推荐',
          category: '新歌',
          description: '',
          coverUrl: featuredTrack?.coverUrl || '',
          trackCount: tracks.length,
        }}
        tracks={tracks}
        pending={result.isPending}
        error={result.error}
        refreshing={result.isFetching}
        refresh={() => refreshContent(result)}
        kind="歌单"
        emptyTitle="该地区暂无新歌"
        filters={
          <div className="new-track-areas" role="group" aria-label="新歌地区" aria-busy={result.isFetching}>
            <span className="sr-only" role="status">
              {result.isPlaceholderData ? '正在切换地区，暂时保留上次歌曲…' : `${tracks.length} 首新歌`}
            </span>
            {(result.data?.areas || [{ id: 'all', name: '全部' }]).map((item) => (
              <button
                key={item.id}
                type="button"
                className={item.id === area ? 'selected' : ''}
                aria-pressed={item.id === area}
                onClick={() => setArea(item.id)}
              >
                {item.name}
              </button>
            ))}
          </div>
        }
      />
    </div>
  )
}

function CollectionDetail({
  collection,
  tracks,
  pending,
  error,
  refreshing,
  refresh,
  refreshLabel,
  kind,
  actions,
  filters,
  emptyTitle,
  onPlay,
  backToDiscover = false,
}: {
  collection: Collection
  tracks?: Track[]
  pending: boolean
  error: Error | null
  refreshing: boolean
  refresh: () => unknown
  refreshLabel?: string
  kind: '榜单' | '歌单'
  actions?: ReactNode
  filters?: ReactNode
  emptyTitle?: string
  onPlay?: (track?: Track) => void
  backToDiscover?: boolean
}) {
  const { search } = useLocation()
  return (
    <div className="detail-page">
      <DetailHeader
        item={collection}
        kind={kind}
        back={backToDiscover ? '/discover' : kind === '歌单' ? '/playlists' + search : '/'}
        label={backToDiscover ? '返回发现' : `回到${kind}目录`}
        count={
          tracks && tracks.length < collection.trackCount
            ? `${collection.nextOffset ? '已加载' : '可用'} ${tracks.length} 首，共 ${collection.trackCount} 首`
            : `${tracks?.length ?? collection.trackCount} 首歌曲`
        }
        actions={actions}
        refresh={refresh}
        refreshLabel={refreshLabel}
        refreshing={refreshing}
        disabled={pending || !tracks?.length}
        play={onPlay ? () => onPlay() : () => void player.playCollection(collection.id, tracks || [])}
      />
      {filters}
      <ResultRegion pending={pending}>
        <DetailList
          id={collection.id}
          kind={kind}
          onPlay={onPlay}
          tracks={tracks || []}
          pending={pending || (refreshing && !!collection.nextOffset && !tracks?.length)}
          error={error}
          retry={refresh}
          emptyTitle={emptyTitle}
        />
      </ResultRegion>
    </div>
  )
}

export function PlaylistDetailPage() {
  return <CatalogDetail kind="歌单" />
}

function CatalogDetail({ kind }: { kind: '歌单' | '榜单' }) {
  const { id = '' } = useParams()
  const [importing, setImporting] = useState('')
  const navigate = usePlaylistNavigation()
  const result = useCollectionDetail(kind, id)
  const current = result.data
  return (
    <ResultRegion pending={result.isPending}>
      <QueryState
        pending={result.isPending}
        fallback={<CollectionDetailSkeleton />}
        error={result.error}
        retry={result.refetch}
      >
        {current && (
          <CollectionDetail
            collection={current}
            tracks={current.tracks ?? []}
            onPlay={result.play}
            pending={false}
            error={null}
            refreshing={result.isFetching}
            refresh={() => refreshContent(result)}
            kind={kind}
            filters={
              result.incomplete && (
                <div className="discovery-inline-error" role="alert">
                  <span>
                    {result.changed ? '曲目列表已变化，请重新加载' : '后续歌曲加载失败，已保留前面的歌曲'}
                  </span>
                  <button
                    className="text-button"
                    type="button"
                    disabled={result.isFetching}
                    onClick={() => void result.refetch()}
                  >
                    {result.changed ? '重新加载' : '继续加载'}
                  </button>
                </div>
              )
            }
            actions={
              kind === '歌单' && (
                <>
                  <PlaylistFavorite current={current} />
                  {canImportPlaylist(current.providerId) && (
                    <IconButton
                      className="playlist-import-trigger"
                      label="导入为自建歌单"
                      aria-haspopup="dialog"
                      onClick={() => setImporting(id)}
                    >
                      <FileInput size={17} />
                    </IconButton>
                  )}
                </>
              )
            }
          />
        )}
        {current && importing && importing === id && (
          <PlaylistImportDialog
            key={id}
            initial={{ source: id }}
            heading={current}
            onClose={() => setImporting('')}
            onSaved={(playlist) => {
              setImporting('')
              navigate(userPlaylistPath(playlist.id))
            }}
          />
        )}
      </QueryState>
    </ResultRegion>
  )
}

function PlaylistFavorite({ current }: { current: Collection }) {
  const favorites = useAPI<Collection[]>('/library/favorites/playlists')
  const [saving, setSaving] = useState(false)
  const liked = favorites.data?.some((item) => item.id === current.id)
  async function toggleFavorite() {
    if (saving) return
    setSaving(true)
    try {
      if (await setFavorite('playlists', current, !liked)) {
        notify(liked ? '已取消收藏歌单' : '已收藏歌单', 'success')
      }
    } catch (error) {
      notify(errorMessage(error), 'error')
    } finally {
      setSaving(false)
    }
  }
  return (
    <button
      type="button"
      aria-label={liked ? '已收藏' : '收藏歌单'}
      className={`button secondary ${liked ? 'liked' : ''}`}
      disabled={saving || favorites.isPending}
      onClick={toggleFavorite}
    >
      <Heart size={15} fill={liked ? 'currentColor' : 'none'} />
      <span>{liked ? '已收藏' : '收藏歌单'}</span>
    </button>
  )
}
