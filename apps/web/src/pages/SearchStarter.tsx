import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { ArrowUpRight, ChevronRight, Flame, Headphones, Search, Sparkles, RefreshCw } from 'lucide-react'
import type { LucideIcon } from 'lucide-react'
import { Link } from 'react-router'
import { CollectionGridSkeleton, TrackListSkeleton } from '../components/ListSkeleton'
import { TrackList } from '../components/TrackList'
import { CollectionGrid, Cover, QueryState, SourceName } from '../components/UI'
import { api, idPath, useAPI } from '../lib/api'
import { bookHomePath } from '../lib/book-artwork'
import { bookSections, useUnavailableBookIds } from '../lib/book-availability'
import { formatPlayCount } from '../lib/format'
import { useSourceNames } from '../lib/source-names'
import type { BookHome, Collection, DiscoveryFeed, Provider } from '../lib/types'
import type { SearchType } from './Search'
import './SearchStarter.css'

const recommendationLimit = 6

function StarterHeading({ icon: Icon, title, count }: { icon: LucideIcon; title: string; count?: string }) {
  return (
    <h2 className="starter-heading">
      <Icon size={16} aria-hidden="true" />
      {title}
      {count && <span>{count}</span>}
    </h2>
  )
}

const slots = Array.from({ length: recommendationLimit }, (_, i) => i)

function SuggestionSkeleton({ artist }: { artist?: boolean }) {
  return (
    <div className="suggestion-grid">
      {slots.map((i) => (
        <div className="suggestion" key={i}>
          <span className={`skeleton-block ${artist ? 'name-initial' : 'cover'}`} />
          <span className="skeleton-copy">
            <span className="skeleton-block skeleton-line" />
            <span className="skeleton-block skeleton-line" />
          </span>
        </div>
      ))}
    </div>
  )
}

function ExploreSkeleton() {
  return (
    <div className="explore-grid">
      {slots.map((i) => (
        <div className="explore-item" key={i}>
          <div className="explore-art skeleton-block" />
          <strong>
            <span className="skeleton-block skeleton-line" />
          </strong>
          <small>
            <span className="skeleton-block skeleton-line" />
          </small>
        </div>
      ))}
    </div>
  )
}

function StarterEmpty({ message, label, to }: { message: string; label: string; to: string }) {
  return (
    <div className="starter-empty">
      <p>{message}</p>
      <Link className="text-button" to={to}>
        {label}
        <ChevronRight size={14} aria-hidden="true" />
      </Link>
    </div>
  )
}

function BookStarter() {
  const home = useAPI<BookHome>(bookHomePath)
  const unavailable = useUnavailableBookIds()
  const ranks = home.data?.ranks || []
  const category = ranks.find((item) => item.name.includes('有声小说'))
  const tags = category?.tags.filter((tag) => tag.name && tag.name !== '总榜') || []
  const links =
    tags.length && category
      ? tags.slice(0, recommendationLimit).map((tag) => ({
          label: tag.name,
          path: `/audiobooks/ranks/${idPath(category.id)}?tagId=${idPath(tag.id)}`,
        }))
      : ranks.slice(0, recommendationLimit).map((rank) => ({
          label: rank.name,
          path: `/audiobooks/ranks/${idPath(rank.id)}`,
        }))
  const books = [
    ...new Map(
      bookSections(home.data, unavailable).flatMap((section) =>
        section.items.map((item) => [item.id, item] as const),
      ),
    ).values(),
  ].slice(0, recommendationLimit)

  return (
    <>
      <section aria-label="听书分类导航" aria-busy={home.isFetching}>
        <StarterHeading icon={Headphones} title="听书分类导航" />
        <div className="starter-panel starter-tall-panel">
          <QueryState
            pending={home.isPending}
            error={home.error}
            retry={home.refetch}
            fallback={
              <div className="starter-words">
                {slots.map((i) => (
                  <span key={i} className="skeleton-block skeleton-line" />
                ))}
              </div>
            }
          >
            {links.length ? (
              <ul className="starter-words">
                {links.map(({ label, path }) => (
                  <li key={path}>
                    <Link to={path}>
                      <span className="starter-word">{label}</span>
                    </Link>
                  </li>
                ))}
              </ul>
            ) : (
              <StarterEmpty message="暂时没有可浏览的分类。" label="前往听书" to="/audiobooks" />
            )}
          </QueryState>
        </div>
      </section>
      <QueryState
        pending={home.isPending}
        error={null}
        fallback={
          <section>
            <StarterHeading icon={Sparkles} title="推荐有声书" />
            <CollectionGridSkeleton />
          </section>
        }
      >
        {books.length > 0 && (
          <section aria-label="推荐有声书">
            <StarterHeading icon={Sparkles} title="推荐有声书" />
            <CollectionGrid
              items={books}
              linkFor={(item) => `/audiobooks/albums/${idPath(item.id)}`}
              kind="有声专辑"
              unit="集"
            />
          </section>
        )}
      </QueryState>
    </>
  )
}

function PlaylistStarter({ source }: { source: string }) {
  const directoryPath = `/playlists?category=all&source=${idPath(source)}&page=1`
  const directory = useAPI<Collection[]>(directoryPath)
  const feed = useAPI<DiscoveryFeed>('/recommendations/daily')
  const available = (item: Collection) => source === 'all' || source === item.providerId
  const [start, setStart] = useState(0)
  // 首批探索和推荐各自固定。换批只轮换探索，避免同一张歌单同时出现在两个区域。
  const entries = (directory.data || []).filter(available)
  const firstIDs = new Set(entries.slice(0, recommendationLimit).map((item) => item.id))
  const playlists = (feed.data?.playlists || [])
    .filter((item) => available(item) && !firstIDs.has(item.id))
    .slice(0, recommendationLimit)
  const recommendedIDs = new Set(playlists.map((item) => item.id))
  const catalogue = entries.filter((item) => !recommendedIDs.has(item.id))
  const offset = start < catalogue.length ? start : 0
  const featured = catalogue.slice(offset, offset + recommendationLimit)
  if (offset && featured.length < recommendationLimit)
    featured.push(...catalogue.slice(0, recommendationLimit - featured.length))

  return (
    <>
      <section aria-label="歌单探索" aria-busy={directory.isFetching}>
        <div className="explore-heading">
          <StarterHeading icon={Flame} title="歌单探索" />
          {catalogue.length > recommendationLimit && (
            <button
              type="button"
              onClick={() =>
                setStart(offset + recommendationLimit >= catalogue.length ? 0 : offset + recommendationLimit)
              }
            >
              <RefreshCw size={14} aria-hidden="true" />
              换一批
            </button>
          )}
        </div>
        <div className="explore-region">
          <QueryState
            pending={directory.isPending || directory.isPlaceholderData}
            fallback={<ExploreSkeleton />}
            error={directory.error}
            retry={directory.refetch}
          >
            {featured.length ? (
              <div className="explore-grid">
                {featured.map((item) => (
                  <Link className="explore-item" to={`/playlists/${idPath(item.id)}`} key={item.id}>
                    <div className="explore-art">
                      <Cover src={item.coverUrl} loading="eager" />
                      {item.playCount != null && item.playCount > 0 && (
                        <span className="explore-count">
                          <Headphones size={11} />
                          {formatPlayCount(item.playCount)}
                        </span>
                      )}
                    </div>
                    <strong>{item.title}</strong>
                    <small>
                      <SourceName id={item.providerId} />
                      {item.trackCount > 0 && ` · ${item.trackCount} 首`}
                    </small>
                  </Link>
                ))}
              </div>
            ) : (
              <div className="starter-panel">
                <StarterEmpty message="当前平台暂无可浏览的歌单。" label="歌单广场" to="/playlists" />
              </div>
            )}
          </QueryState>
        </div>
      </section>
      <QueryState
        pending={directory.isPending || feed.isPending}
        error={null}
        fallback={
          <section>
            <StarterHeading icon={Sparkles} title="猜你喜欢" />
            <CollectionGridSkeleton />
          </section>
        }
      >
        {playlists.length > 0 && (
          <section aria-label="猜你喜欢">
            <StarterHeading icon={Sparkles} title="猜你喜欢" count={`${playlists.length} 张`} />
            <CollectionGrid items={playlists} />
          </section>
        )}
      </QueryState>
    </>
  )
}

function HotSearch({ source, onSearch }: { source: string; onSearch: (term: string) => void }) {
  const providers = useAPI<Provider[]>('/providers')
  const enabled = (providers.data || []).filter((p) => p.enabled && !p.isDemo)
  const aggregate = source === 'all'
  const displayName = useSourceNames()
  const names = new Map(enabled.map((p) => [p.id, displayName(p.id, p.name, p.isDemo)]))
  const title = aggregate ? '多平台实时热搜' : (names.get(source) || '平台') + '实时热搜'
  const sources = aggregate ? [...names.keys()] : names.has(source) ? [source] : []
  const path = `/search/hot?source=${idPath(source)}&enabled=${sources.map(idPath).join(',')}`
  const hot = useQuery({
    queryKey: [path],
    queryFn: ({ signal }) => api<{ words: { term: string; source: string }[] }>(path, { signal }),
    enabled: sources.length > 0,
    staleTime: 5 * 60_000,
    refetchInterval: 5 * 60_000,
    retry: false,
  })
  const words = hot.data?.words || []
  const pending = providers.isPending || (sources.length > 0 && hot.isPending)
  return (
    <section className="hot-search" aria-label={title} aria-busy={pending || hot.isFetching}>
      <StarterHeading icon={Flame} title={title} />
      <QueryState
        pending={pending}
        error={null}
        fallback={
          <div className="suggestion-grid">
            {slots.map((i) => (
              <div className="suggestion" key={i}>
                <span className="skeleton-copy">
                  <span className="skeleton-block skeleton-line" />
                  {aggregate && <span className="skeleton-block skeleton-line" />}
                </span>
              </div>
            ))}
          </div>
        }
      >
        {words.length ? (
          <ul className="suggestion-grid">
            {words.map(({ term, source: provider }) => (
              <li key={term}>
                <button
                  type="button"
                  className="suggestion"
                  aria-label={term}
                  aria-description={aggregate ? names.get(provider) : undefined}

                  onClick={() => onSearch(term)}
                >
                  <span className="suggestion-text">
                    <strong>{term}</strong>
                    {aggregate && <small>{names.get(provider)}</small>}
                  </span>
                  <ArrowUpRight size={15} aria-hidden="true" />
                </button>
              </li>
            ))}
          </ul>
        ) : (
          <div className="starter-empty starter-panel">
            <p>热搜暂时不可用</p>
            <button
              type="button"
              className="text-button"
              onClick={() => void (sources.length ? hot : providers).refetch()}
            >
              重试
            </button>
          </div>
        )}
      </QueryState>
    </section>
  )
}

function MusicStarter({
  type,
  source,
  onSearch,
}: {
  type: 'track' | 'artist' | 'album'
  source: string
  onSearch: (term: string) => void
}) {
  const feed = useAPI<DiscoveryFeed>('/recommendations/daily')
  const picks = (feed.data?.tracks || []).filter((item) => source === 'all' || item.providerId === source)
  // 单个平台可能没有个性推荐。只补充本平台榜单的真实曲目，不能拿其他平台的歌填充。
  const needCharts = source !== 'all' && !feed.isPending && picks.length < recommendationLimit
  const charts = useAPI<{ items: Collection[] }>(
    `/charts/featured?source=${idPath(source)}&batch=1`,
    needCharts,
  )
  const ranked =
    needCharts && !charts.isPlaceholderData
      ? (charts.data?.items || [])
          .flatMap((chart) => chart.tracks || [])
          .filter((track) => track.providerId === source)
      : []
  const tracks = [...new Map([...picks, ...ranked].map((song) => [song.id, song])).values()]
  const loading = feed.isPending || (needCharts && (charts.isPending || charts.isPlaceholderData))
  const failure = tracks.length ? null : needCharts ? charts.error : feed.error
  const heading = needCharts ? '平台推荐' : '猜你喜欢'
  if (type === 'track') {
    const songs =
      tracks.length >= recommendationLimit * 2
        ? tracks.slice(recommendationLimit, recommendationLimit * 2)
        : tracks.slice(0, recommendationLimit)
    return (
      <>
        <HotSearch source={source} onSearch={onSearch} />
        <QueryState
          pending={loading && !songs.length}
          error={failure}
          retry={needCharts ? charts.refetch : feed.refetch}
          fallback={
            <section>
              <StarterHeading icon={Sparkles} title={heading} />
              <div className="starter-panel starter-track-panel">
                <TrackListSkeleton compact />
              </div>
            </section>
          }
        >
          {songs.length > 0 && (
            <section aria-label={heading}>
              <StarterHeading icon={Sparkles} title={heading} count={`${songs.length} 首`} />
              <div className="starter-panel starter-track-panel">
                <TrackList single tracks={songs} compact />
              </div>
            </section>
          )}
        </QueryState>
      </>
    )
  }
  const title = type === 'artist' ? '推荐歌手' : '推荐专辑'
  const suggestions = new Map<string, (typeof tracks)[number]>()
  for (const track of tracks) {
    const term = (type === 'artist' ? track.artist : track.album)?.trim()
    if (term && term.length <= 200 && !suggestions.has(term)) suggestions.set(term, track)
    if (suggestions.size === recommendationLimit) break
  }
  return (
    <section aria-label={title} aria-busy={loading}>
      <StarterHeading icon={Search} title={title} />
      <QueryState
        pending={loading && !tracks.length}
        error={failure}
        retry={needCharts ? charts.refetch : feed.refetch}
        fallback={<SuggestionSkeleton artist={type === 'artist'} />}
      >
        {suggestions.size ? (
          <ul className="suggestion-grid" role="list">
            {Array.from(suggestions, ([word, track], index) => {
              const subtitle = type === 'artist' ? track.title : track.artist
              return (
                <li key={word}>
                  <button
                    type="button"
                    className="suggestion"
                    aria-label={word}

                    onClick={() => onSearch(word)}
                  >
                    {type === 'artist' ? (
                      <span className="name-initial" data-tone={index % 3} aria-hidden="true">
                        {Array.from(word)[0]}
                      </span>
                    ) : (
                      <Cover src={track.coverUrl} />
                    )}
                    <span className="suggestion-text">
                      <strong>{word}</strong>
                      <small>{subtitle}</small>
                    </span>
                    <ArrowUpRight size={15} aria-hidden="true" />
                  </button>
                </li>
              )
            })}
          </ul>
        ) : (
          <StarterEmpty message="当前平台暂无推荐关键词。" label="浏览发现页" to="/discover" />
        )}
      </QueryState>
    </section>
  )
}

export function SearchStarter({
  type,
  source,
  onSearch,
}: {
  type: SearchType
  source: string
  onSearch: (term: string) => void
}) {
  return (
    <div className="search-starter-content">
      {type === 'book' ? (
        <BookStarter />
      ) : type === 'playlist' ? (
        <PlaylistStarter key={source} source={source} />
      ) : (
        <MusicStarter type={type} source={source} onSearch={onSearch} />
      )}
    </div>
  )
}
