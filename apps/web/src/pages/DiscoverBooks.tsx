import { useId } from 'react'
import { ChevronRight, RefreshCw } from 'lucide-react'
import { Link } from 'react-router'
import { CollectionPlayButton, IconButton, QueryState } from '../components/UI'
import { idPath, refreshContent, useAPI } from '../lib/api'
import { bookHomePath } from '../lib/book-artwork'
import { useUnavailableBookIds } from '../lib/book-availability'
import { isAudiobookCollection } from '../lib/history-kind'
import type { BookHome, BookRankResult, Collection } from '../lib/types'
import { BookCover } from '../components/BookCover'
import './DiscoverBooks.css'

const bookLimit = 6
const rankPath = '/audiobooks/ranks/13?tagId=27&page=1'
function pickBooks(groups: Array<Collection[] | undefined>, unavailable: ReadonlySet<string>) {
  const books = new Map<string, Collection>()
  for (const items of groups) {
    if (!Array.isArray(items)) continue
    for (const item of items) {
      if (!isAudiobookCollection(item?.id) || typeof item.title !== 'string' || !item.title.trim()) continue
      if (books.has(item.id) || unavailable.has(item.id)) continue
      books.set(item.id, item)
      if (books.size === bookLimit) return [...books.values()]
    }
  }
  return [...books.values()]
}

function BookRow({ book }: { book: Collection }) {
  const target = '/audiobooks/albums/' + idPath(book.id)
  const meta = [book.artist, book.trackCount > 0 && book.trackCount.toLocaleString('zh-CN') + ' 集']
    .filter(Boolean)
    .join(' · ')

  return (
    <li className="discover-book-row">
      <Link
        to={target}
        state={{ book: { id: book.id, title: book.title } }}
        className="discover-book-link"
        aria-label={`打开有声专辑 ${book.title}`}
      >
        <BookCover albumId={book.id} src={book.coverUrl} />
        <span className="discover-book-copy">
          <strong>{book.title}</strong>
          <small>{meta || '有声专辑'}</small>
        </span>
      </Link>
      <CollectionPlayButton
        item={book}
        targetLink={target}
        displayKind="有声专辑"
        className="discover-book-play"
      />
    </li>
  )
}

function BooksSkeleton() {
  return (
    <ul className="discover-book-list" aria-hidden="true">
      {Array.from({ length: bookLimit }, (_, index) => (
        <li className="discover-book-row" key={index}>
          <div className="discover-book-link">
            <span className="cover skeleton-block" />
            <span className="discover-book-copy">
              <span className="discover-book-title-skeleton skeleton-block" />
              <span className="discover-book-meta-skeleton skeleton-block" />
            </span>
          </div>
          <span className="discover-book-play">
            <span className="discover-book-play-skeleton skeleton-block" />
          </span>
        </li>
      ))}
    </ul>
  )
}

export function DiscoverBooks() {
  const headingId = useId()
  const rank = useAPI<BookRankResult>(rankPath)
  const unavailable = useUnavailableBookIds()
  const ranked = pickBooks([rank.data?.items], unavailable)
  const needsHome = !rank.isPending && ranked.length < bookLimit
  const home = useAPI<BookHome>(bookHomePath, needsHome)
  const channels = Array.isArray(home.data?.channels) ? home.data.channels : []
  const sections = channels.flatMap((channel) => channel?.sections ?? [])
  const books = needsHome
    ? pickBooks([ranked, ...sections.map((section) => section?.items)], unavailable)
    : ranked
  const refreshing = rank.isFetching || (needsHome && home.isFetching)
  const loading = !books.length && (rank.isPending || (needsHome && home.isPending))
  const error = rank.error || home.error || rank.backgroundError || home.backgroundError
  const refresh = () => {
    if (needsHome) void refreshContent(home, rank)
    else void refreshContent(rank)
  }

  return (
    <section className="discover-books" aria-labelledby={headingId}>
      <header className="discover-heading">
        <h2 id={headingId}>推荐听书专区</h2>
        <div className="discover-books-actions">
          <IconButton
            label="刷新推荐听书"
            className="discover-books-refresh"
            disabled={refreshing}
            aria-busy={refreshing}
            onClick={refresh}
          >
            <RefreshCw size={16} aria-hidden="true" className={refreshing ? 'spin' : undefined} />
          </IconButton>
          <Link to="/audiobooks">
            听书广场 <ChevronRight size={16} aria-hidden="true" />
          </Link>
        </div>
      </header>
      <QueryState pending={loading} error={null} fallback={<BooksSkeleton />}>
        {books.length ? (
          <ul className="discover-book-list" role="list">
            {books.map((book) => (
              <BookRow key={book.id} book={book} />
            ))}
          </ul>
        ) : (
          <div className="discover-book-message">
            <span role={error ? 'alert' : 'status'}>{error ? '暂未获取听书推荐' : '暂无听书推荐'}</span>
            <button type="button" disabled={refreshing} onClick={refresh}>
              重试
            </button>
          </div>
        )}
      </QueryState>
    </section>
  )
}
