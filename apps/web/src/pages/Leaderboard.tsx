import { trackKey } from '../lib/track-key'
import { useLayoutEffect, useRef, useState } from 'react'
import { ChevronRight, Compass, Flame } from 'lucide-react'
import { Link, useSearchParams } from 'react-router'
import { CatalogHeader } from '../components/CatalogHeader'
import { CollectionPlayButton, Cover, PageHeader, QueryState } from '../components/UI'
import { TrackTitle } from '../components/TrackList'
import { idPath, useAPI } from '../lib/api'
import type { Collection, Provider, Track } from '../lib/types'
import { player, usePlayer } from '../stores/player'
import './Leaderboard.css'

const platformOrder = ['kw', 'kg', 'tx', 'wy', 'mg', 'demo']
const preferenceKey = 'melora.leaderboard.platform'
const featuredCount = 3
const previewCount = 3

function BoardSong({ track, rank }: { track: Track; rank: number }) {
  const current = usePlayer((s) => trackKey(s.track) === trackKey(track))
  const playing = usePlayer((s) => s.playing && trackKey(s.track) === trackKey(track))
  const loading = usePlayer((s) => s.loading && trackKey(s.track) === trackKey(track))
  return (
    <button
      type="button"
      className="board-song"
      aria-label={`${playing ? '暂停' : '播放'} ${track.title}`}
      aria-description={`第 ${rank} 名 · ${track.artist}`}
      aria-current={current || undefined}
      onClick={() => (current ? player.toggle() : void player.play(track))}
    >
      <b aria-hidden="true">{rank}</b>
      <span className="board-song-copy">
        <TrackTitle title={track.title} playing={playing} loading={loading} />
        {track.artist && <small>{track.artist}</small>}
      </span>
    </button>
  )
}

function PreviewSkeleton() {
  return (
    <>
      {Array.from({ length: previewCount }, (_, index) => (
        <span key={index} className="board-song">
          <b />
          <span className="board-song-copy">
            <span className="skeleton-block skeleton-line" />
            <span className="skeleton-block skeleton-line" />
          </span>
        </span>
      ))}
    </>
  )
}

function BoardTile({ board }: { board: Collection }) {
  const path = '/charts/' + idPath(board.id)
  return (
    <div className="board-tile">
      <Link to={path} aria-label={'打开榜单 ' + board.title}>
        <span className="board-cover">
          {board.coverUrl ? (
            <Cover src={board.coverUrl} />
          ) : (
            <b>{Array.from(board.title).slice(0, 2).join('')}</b>
          )}
        </span>
        <strong>{board.title}</strong>
      </Link>
      <CollectionPlayButton item={board} targetLink={path} displayKind="榜单" className="board-play" />
    </div>
  )
}

function FeaturedBoard({ board }: { board: Collection }) {
  const path = '/charts/' + idPath(board.id)
  // 酷我首页只读取预览，进入详情或播放整榜时再按游标加载曲目。
  const detail = useAPI<Collection>(board.providerId === 'kw' ? path + '?preview=1' : path)
  const songs = detail.data?.tracks?.slice(0, previewCount) || []
  const covers = [...new Set(songs.map((song) => song.coverUrl).filter(Boolean))]
  if (!covers.length && !detail.isPending && board.coverUrl) covers.push(board.coverUrl)
  return (
    <article className="board-peak" aria-label={board.title}>
      {board.coverUrl && (
        <span className="board-ambient" aria-hidden="true">
          <Cover src={board.coverUrl} loading="eager" />
        </span>
      )}
      <div className="board-peak-head">
        <Link to={path} aria-label={'打开榜单 ' + board.title}>
          <h3>{board.title}</h3>
          <ChevronRight size={17} aria-hidden="true" />
          <span className="board-artwork" aria-hidden="true">
            {covers.map((src) => (
              <Cover key={src} src={src} loading="eager" />
            ))}
          </span>
        </Link>
        <CollectionPlayButton item={board} targetLink={path} displayKind="榜单" className="board-play" />
      </div>
      <div className="board-preview" aria-busy={detail.isFetching}>
        <QueryState pending={detail.isPending} error={null} fallback={<PreviewSkeleton />}>
          {songs.length ? (
            songs.map((t, i) => <BoardSong key={t.id} track={t} rank={i + 1} />)
          ) : detail.error ? (
            <button type="button" className="board-retry" onClick={() => void detail.refetch()}>
              榜单数据暂不可用，点击重试
            </button>
          ) : (
            <span>
              {board.providerId === 'kw' && detail.data?.trackCount ? '暂无可预览歌曲' : '榜单暂无歌曲'}
            </span>
          )}
        </QueryState>
      </div>
    </article>
  )
}

function BoardGrid({ boards }: { boards?: Collection[] }) {
  const featured = boards?.slice(0, featuredCount)
  const rest = boards?.slice(featuredCount)
  return (
    <>
      <div className="board-peaks">
        {featured
          ? featured.map((board) => <FeaturedBoard key={board.id} board={board} />)
          : Array.from({ length: featuredCount }, (_, index) => (
              <div className="board-peak" key={index}>
                <div className="board-peak-head">
                  <span className="skeleton-block skeleton-line" />
                  <span className="board-play skeleton-block" />
                  <span className="board-artwork">
                    <span className="cover skeleton-block" />
                  </span>
                </div>
                <div className="board-preview">
                  <PreviewSkeleton />
                </div>
              </div>
            ))}
      </div>
      {(!rest || rest.length > 0) && (
        <section className="board-genres" aria-label="更多垂类榜单">
          <h2>
            <Compass size={18} aria-hidden="true" />
            更多垂类榜单
          </h2>
          <div className="board-tiles">
            {rest
              ? rest.map((board) => <BoardTile key={board.id} board={board} />)
              : Array.from({ length: 18 }, (_, i) => <div key={i} className="board-tile skeleton-block" />)}
          </div>
        </section>
      )}
    </>
  )
}

export function ChartsPage() {
  const [params, setParams] = useSearchParams()
  const providers = useAPI<Provider[]>('/providers')
  const platforms = platformOrder.flatMap(
    (id) => providers.data?.filter((p) => p.id === id && p.enabled && p.capabilities?.charts !== false) || [],
  )
  const [saved, setSaved] = useState(() => {
    try {
      return localStorage.getItem(preferenceKey)
    } catch {
      return null
    }
  })
  const requested = params.get('source') || saved
  const source = platforms.find((p) => p.id === requested)?.id || platforms[0]?.id || ''
  const catalog = useAPI<Collection[]>('/charts?source=' + idPath(source), !!source)
  const page = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    const main = page.current?.closest('main')
    if (main) main.scrollTop = 0
  }, [source])
  const select = (id: string) => {
    setSaved(id)
    try {
      localStorage.setItem(preferenceKey, id)
    } catch {
      /* 禁用持久存储时仍保留当前选择。 */
    }
    setParams({ source: id }, { replace: true })
  }
  return (
    <div className="board-page catalog-page" ref={page}>
      <PageHeader title="排行榜" />
      <CatalogHeader
        scope="榜单"
        title={
          <>
            <Flame size={18} aria-hidden="true" />
            官方榜<small>每日更新</small>
          </>
        }
        platforms={platforms}
        source={source}
        onSelect={select}
      />
      <QueryState
        pending={providers.isPending || (!!source && (catalog.isPending || catalog.isPlaceholderData))}
        fallback={<BoardGrid />}
        error={providers.error || catalog.error}
        retry={providers.error ? providers.refetch : catalog.refetch}
        empty={!source || !catalog.data?.length}
        emptyTitle="该平台暂无榜单"
        emptyDescription="请切换音乐平台，或检查音源是否支持排行榜。"
      >
        <BoardGrid boards={catalog.data} />
      </QueryState>
    </div>
  )
}
