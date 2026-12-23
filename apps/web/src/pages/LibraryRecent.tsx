import { trackKey } from '../lib/track-key'
import { playBook } from '../lib/play-book'
import { useCallback, useId, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { ChevronLeft, ChevronRight, Headphones, History, ListMusic, Pause, Play } from 'lucide-react'
import { Link } from 'react-router'
import { Cover } from '../components/Cover'
import { IconButton, QueryState } from '../components/UI'
import { idPath } from '../lib/api'
import type { RecentGroups } from '../lib/library-groups'
import type { HistoryEntry } from '../lib/types'
import { player, usePlayer } from '../stores/player'
import './LibraryRecent.css'

const historyPath = '/library?tab=history'
const previewLimit = 12

function RecentShelf({ children, loading = false }: { children: ReactNode; loading?: boolean }) {
  const viewport = useRef<HTMLDivElement>(null)
  const shelf = useRef<HTMLUListElement>(null)
  const id = useId()
  const [edges, setEdges] = useState({ back: false, forward: false })
  const measure = useCallback(() => {
    const rail = viewport.current
    if (!rail) return
    const back = rail.scrollLeft > 2
    const forward = rail.scrollLeft + rail.clientWidth < rail.scrollWidth - 2
    setEdges((current) =>
      current.back === back && current.forward === forward ? current : { back, forward },
    )
  }, [])
  useLayoutEffect(() => {
    if (loading) return
    measure()
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(measure)
    if (shelf.current) observer?.observe(shelf.current)
    if (viewport.current) observer?.observe(viewport.current)
    window.addEventListener('resize', measure)
    return () => {
      observer?.disconnect()
      window.removeEventListener('resize', measure)
    }
  }, [loading, measure])

  function slide(direction: 1 | -1) {
    const rail = viewport.current
    rail?.scrollBy({
      left: direction * rail.clientWidth,
      behavior: window.matchMedia?.('(prefers-reduced-motion: reduce)')?.matches ? 'auto' : 'smooth',
    })
  }

  return (
    <div className="library-recent">
      <div className="library-recent-viewport" ref={viewport} onScroll={loading ? undefined : measure}>
        <ul ref={shelf} id={id} className="library-recent-row" role="list" aria-label="最近播放预览">
          {children}
        </ul>
      </div>
      <IconButton
        className="library-recent-previous"
        label="向前浏览最近播放"
        aria-controls={id}
        hidden={!edges.back}
        onClick={() => slide(-1)}
      >
        <ChevronLeft size={18} aria-hidden="true" />
      </IconButton>
      <IconButton
        className="library-recent-next"
        label="向后浏览最近播放"
        aria-controls={id}
        hidden={!edges.forward}
        onClick={() => slide(1)}
      >
        <ChevronRight size={18} aria-hidden="true" />
      </IconButton>
    </div>
  )
}

function RecentCard({
  to,
  title,
  subtitle,
  cover,
  placeholder,
  play,
}: {
  to: string
  title: string
  subtitle: string
  cover?: string
  placeholder: ReactNode
  play?: ReactNode
}) {
  return (
    <li className="library-recent-card">
      <Link to={to} className="library-recent-link">
        <span className="library-recent-art" aria-hidden="true">
          {cover ? <Cover src={cover} /> : placeholder}
        </span>
        <span className="library-recent-copy">
          <strong>{title}</strong>
          <small>{subtitle}</small>
        </span>
      </Link>
      {play}
    </li>
  )
}

function RecentProgram({ entry }: { entry: HistoryEntry }) {
  const { track, contextId } = entry
  const active = usePlayer((state) => trackKey(state.track) === trackKey(track))
  const playing = usePlayer((state) => state.playing || state.loading)
  const canPause = active && playing
  return (
    <RecentCard
      to={'/audiobooks/albums/' + idPath(contextId!)}
      title={track.album || track.title}
      subtitle={track.album ? track.title : '节目'}
      cover={track.coverUrl}
      placeholder={<Headphones size={25} />}
      play={
        <IconButton
          className="library-recent-play"
          label={(canPause ? '暂停 ' : '播放 ') + track.title}
          onClick={() =>
            active
              ? player.toggle()
              : void playBook(contextId!, track.album || track.title, track.id, 'resume')
          }
        >
          {canPause ? <Pause size={15} fill="currentColor" /> : <Play size={15} fill="currentColor" />}
        </IconButton>
      }
    />
  )
}

export function LibraryRecent({
  entries,
  recent,
  pending,
}: {
  entries: HistoryEntry[]
  recent: RecentGroups
  pending: boolean
}) {
  const first = entries[0]
  const programs = new Map<string, HistoryEntry>()
  for (const entry of entries) {
    const id = recent.chapters.get(trackKey(entry.track))
    if (id && !programs.has(id)) programs.set(id, { ...entry, contextId: id })
    if (programs.size === 3) break
  }
  return (
    <QueryState
      pending={pending && !first}
      error={null}
      fallback={
        <RecentShelf loading>
          {Array.from({ length: previewLimit + 1 }, (_, index) => (
            <li key={index} className="library-recent-card">
              <span className="library-recent-art skeleton-block" />
              <span className="library-recent-copy">
                <strong>
                  <span className="skeleton-block" />
                </strong>
                <small>
                  <span className="skeleton-block" />
                </small>
              </span>
            </li>
          ))}
        </RecentShelf>
      }
    >
      {(first || recent.collections.length > 0) && (
        <RecentShelf>
          <RecentCard
            to={historyPath}
            title="播放记录"
            subtitle={recent.total + ' 条'}
            placeholder={<History className="library-history-symbol" strokeWidth={1.65} />}
            play={
              first && (
                <IconButton
                  className="library-recent-play"
                  label="播放最近记录"
                  onClick={() =>
                    void player.play(
                      first.track,
                      entries.map((entry) => entry.track),
                    )
                  }
                >
                  <Play size={15} fill="currentColor" />
                </IconButton>
              )
            }
          />
          {recent.collections.slice(0, previewLimit).map((item) => (
            <RecentCard
              key={item.id}
              to={item.to}
              title={item.title}
              subtitle={item.subtitle}
              cover={item.coverUrl}
              placeholder={item.book ? <Headphones size={25} /> : <ListMusic size={25} />}
            />
          ))}
          {Array.from(programs, ([id, entry]) => (
            <RecentProgram key={'program:' + id} entry={entry} />
          ))}
        </RecentShelf>
      )}
    </QueryState>
  )
}
