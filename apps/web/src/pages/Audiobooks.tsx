import { trackKey } from '../lib/track-key'
import { DrawerHeading } from '../components/DrawerMenu'
import { playBook } from '../lib/play-book'
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import {
  ChevronLeft,
  ChevronRight,
  Headphones,
  BookOpen,
  ChevronDown,
  Pause,
  Play,
  RefreshCw,
  Search,
} from 'lucide-react'
import { Link, useLocation, useParams, useSearchParams } from 'react-router'
import {
  APIError,
  bookAlbumUnavailable,
  catalogPage,
  idPath,
  MAX_CATALOG_PAGE,
  queryClient,
  refreshContent,
  useAPI,
} from '../lib/api'
import { bookHomePath } from '../lib/book-artwork'
import { bookSections, useUnavailableBookIds } from '../lib/book-availability'
import { useSyncedHistory } from '../lib/android-sync-records'
import { useBookResumePoint } from '../lib/android-sync-progress'
import { usePreference } from '../lib/preferences'
import type { BookAlbum, BookHome, BookRankResult, BookRankTag, BookSection, Collection } from '../lib/types'
import {
  CollectionGrid,
  CollectionPlayButton,
  Modal,
  Cover,
  EmptyState,
  IconButton,
  QueryState,
  SectionHeader,
} from '../components/UI'
import { BookDetail } from './BookDetail'
import { CollectionDetailSkeleton } from '../components/CollectionDetail'
import { player, usePlayer } from '../stores/player'
import { formatPlayCount } from '../lib/format'
import { rankIcon } from '../lib/rank-icons'
import { isAudiobookCollection } from '../lib/history-kind'
import { BookCover } from '../components/BookCover'
import { ChromeBackdrop } from '../components/ChromeBackdrop'
import { CollectionGridSkeleton } from '../components/ListSkeleton'
import '../components/CatalogHeader.css'
import './Playlists.css'
import './Browse.css'
import './Audiobooks.css'

// 「换一批」每次把队首整体后移的卡片数；翻页箭头按可视宽度滚动。
const BOOK_BATCH_SIZE = 3

// 上游听书条目没有逐条标签，用栏目名派生统一短角标，避免每张封面都是同一个泛化分类。
const BOOK_BADGE_LABELS: Record<string, string> = {
  小编推荐: '精选',
  新书推荐: '新书',
  男频热门推荐: '男频',
  女频热门推荐: '女频',
}
function shelfBadge(title: string) {
  if (BOOK_BADGE_LABELS[title]) return BOOK_BADGE_LABELS[title]
  const trimmed = title.replace(/(推荐|热门|精选|榜单|专区|频道)+$/gu, '').trim()
  return (trimmed || title).slice(0, 4)
}
function RankGlyph({ name, size = 16 }: { name: string; size?: number }) {
  const Icon = rankIcon(name)
  return <Icon size={size} aria-hidden="true" />
}
function smoothScrollBehavior(): ScrollBehavior {
  return window.matchMedia?.('(prefers-reduced-motion: reduce)')?.matches ? 'auto' : 'smooth'
}

function BookCard({ item, badge }: { item: Collection; badge: string }) {
  const targetLink = '/audiobooks/albums/' + idPath(item.id)
  const state = { book: { id: item.id, title: item.title } }
  return (
    <div className="book-card">
      <div className="book-art">
        <Link to={targetLink} state={state} className="book-art-link" tabIndex={-1} aria-hidden="true">
          <BookCover albumId={item.id} src={item.coverUrl} />
        </Link>
        <span className="book-card-badge">{badge}</span>
        {item.playCount !== undefined && Number.isFinite(item.playCount) && item.playCount > 0 && (
          <span
            className="collection-play-count"
            aria-label={`播放量 ${item.playCount.toLocaleString('zh-CN')} 次`}
          >
            <span aria-hidden="true">▷</span> {formatPlayCount(item.playCount)}
          </span>
        )}
        <div className="collection-actions">
          <CollectionPlayButton item={item} targetLink={targetLink} displayKind="有声专辑" />
        </div>
      </div>
      <Link
        to={targetLink}
        state={state}
        className="book-card-copy"
        aria-label={`打开有声专辑 ${item.title}`}
        aria-description={item.description || item.category}
      >
        <strong className="book-card-title">{item.title}</strong>
        <small className="book-card-note">{item.description || item.category}</small>
      </Link>
    </div>
  )
}

function BookShelf({ section }: { section: BookSection }) {
  const rowRef = useRef<HTMLDivElement>(null)
  const [items, setItems] = useState(section.items)
  const changingBatch = useRef(false)
  const [atStart, setAtStart] = useState(true)
  const [atEnd, setAtEnd] = useState(true)
  const syncEdges = useCallback(() => {
    const row = rowRef.current
    if (!row) return
    setAtStart(row.scrollLeft <= 4)
    setAtEnd(row.scrollLeft + row.clientWidth >= row.scrollWidth - 4)
  }, [])
  useEffect(() => {
    setItems(section.items)
  }, [section])
  useLayoutEffect(() => {
    // 等列表重排后再回到首本，避免浏览器将旧的吸附目标滚回视口。
    if (changingBatch.current && rowRef.current) {
      rowRef.current.scrollLeft = 0
      changingBatch.current = false
    }
    syncEdges()
  }, [items, syncEdges])
  useEffect(() => {
    const row = rowRef.current
    if (!row) return
    row.addEventListener('scroll', syncEdges, { passive: true })
    window.addEventListener('resize', syncEdges)
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(syncEdges)
    observer?.observe(row)
    return () => {
      row.removeEventListener('scroll', syncEdges)
      window.removeEventListener('resize', syncEdges)
      observer?.disconnect()
    }
  }, [syncEdges])
  const scrollBatch = (direction: 1 | -1) => {
    const row = rowRef.current
    if (!row || typeof row.scrollBy !== 'function') return
    const amount = Math.max(Math.round(row.clientWidth * 0.85), 200)
    row.scrollBy({ left: direction * amount, behavior: smoothScrollBehavior() })
  }
  const nextBatch = () => {
    if (items.length < 2) return
    const shift = Math.min(BOOK_BATCH_SIZE, items.length - 1)
    changingBatch.current = true
    setItems((previous) => [...previous.slice(shift), ...previous.slice(0, shift)])
  }
  const badge = shelfBadge(section.title)
  return (
    <section className="book-shelf" aria-label={section.title}>
      <SectionHeader title={section.title} subtitle={`${items.length} 部`} inline>
        <div className="book-shelf-actions" role="group" aria-label={`${section.title}翻页`}>
          <button
            type="button"
            className="book-shelf-action"
            disabled={atStart}
            onClick={() => scrollBatch(-1)}
            aria-label="向前翻一批"
            data-tooltip="向前翻一批"
          >
            <ChevronLeft size={18} strokeWidth={2} aria-hidden="true" />
          </button>
          <button
            type="button"
            className="book-shelf-action"
            disabled={atEnd}
            onClick={() => scrollBatch(1)}
            aria-label="向后翻一批"
            data-tooltip="向后翻一批"
          >
            <ChevronRight size={18} strokeWidth={2} aria-hidden="true" />
          </button>
          <button
            type="button"
            className="book-shelf-action"
            disabled={items.length < 2}
            onClick={nextBatch}
            aria-label="换一批"
            data-tooltip="换一批"
          >
            <RefreshCw size={15} strokeWidth={2} aria-hidden="true" />
          </button>
        </div>
      </SectionHeader>
      <div className="book-row" ref={rowRef}>
        {items.map((item) => (
          <BookCard key={item.id} item={item} badge={badge} />
        ))}
      </div>
    </section>
  )
}

const bookHistoryPath = '/library/history/entries?kind=audiobook'

function RecentBookCard() {
  const history = useSyncedHistory(bookHistoryPath, true, 'audiobook')
  const recent = history.data?.[0]
  const contextId = recent?.contextId
  const recentAlbumId = contextId && isAudiobookCollection(contextId) ? contextId : undefined
  const remember = usePreference('rememberProgress')
  const checkpoint = useBookResumePoint(recentAlbumId, remember && !recent)
  const track = remember && checkpoint && !checkpoint.completed ? checkpoint.track : recent?.track
  const albumId = recentAlbumId ?? (track ? checkpoint?.contextId : undefined)
  const active = usePlayer((state) => !!track && trackKey(state.track) === trackKey(track))
  const playing = usePlayer((state) => state.playing)
  const target = albumId ? `/audiobooks/albums/${idPath(albumId)}` : '/library?tab=history&kind=audiobook'
  const title =
    track?.album ||
    track?.title ||
    (history.isPending ? '正在读取记录…' : history.error ? '暂时无法读取记录' : '暂无收听记录')

  const subtitle = (track?.album ? track.title : track?.artist) || '查看播放记录'

  return (
    <article className="book-recent" aria-label="最近收听" aria-busy={history.isFetching}>
      <Link
        className="book-recent-link"
        to={target}
        state={albumId ? { book: { id: albumId, title } } : undefined}
      >
        <Headphones className="book-recent-glyph" size={92} aria-hidden="true" />
        {track?.coverUrl && <Cover src={track.coverUrl} loading="eager" />}
        <span className="book-recent-label">最近收听</span>
        <span className="book-recent-copy">
          <strong>{title}</strong>
          <small>{subtitle}</small>
        </span>
      </Link>
      {track && (
        <IconButton
          className="book-recent-play"
          label={active && playing ? '暂停最近收听' : '播放最近收听'}
          onClick={() => {
            if (active) {
              if (playing) player.pause()
              else void player.resume()
            } else if (albumId) {
              void playBook(albumId, track.album || track.title, track.id, 'resume')
            } else {
              void player.play(track)
            }
          }}
        >
          {active && playing ? (
            <Pause size={19} fill="currentColor" />
          ) : (
            <Play size={19} fill="currentColor" />
          )}
        </IconButton>
      )}
    </article>
  )
}

function BookHomeSkeleton() {
  return (
    <div className="book-home-skeleton">
      {Array.from({ length: 4 }, (_, index) => (
        <div className="book-shelf" key={index}>
          <div className="section-heading section-heading-inline">
            <div className="section-heading-copy">
              <span className="skeleton-block book-skeleton-shelf-title" />
              <span className="skeleton-block book-skeleton-shelf-count" />
            </div>
            <div className="book-shelf-actions">
              {Array.from({ length: 3 }, (_, control) => (
                <span key={control} className="skeleton-block book-skeleton-control" />
              ))}
            </div>
          </div>
          <div className="book-row">
            {Array.from({ length: 10 }, (_, item) => (
              <div className="book-card" key={item}>
                <div className="book-art">
                  <span className="skeleton-block book-skeleton-fill" />
                </div>
                <div className="book-card-copy">
                  <div className="book-card-title">
                    <span className="skeleton-block book-skeleton-title" />
                  </div>
                  <div className="book-card-note">
                    <span className="skeleton-block book-skeleton-note" />
                  </div>
                </div>
              </div>
            ))}
          </div>
        </div>
      ))}
    </div>
  )
}

// 和 Android 的首屏顺序一致。推荐数据或榜单元数据暂不可用时，入口仍然可用。
const bookRanks = [
  { id: '13', name: '热播榜', tag: '27' },
  { id: '20', name: 'VIP会员榜', tag: '128' },
  { id: '1', name: '有声小说榜', tag: '30' },
  { id: '14', name: '口碑榜', tag: '28' },
  { id: '15', name: '畅销榜', tag: '29' },
]

function BookShortcuts() {
  return (
    <section className="book-ranks" aria-label="听书排行榜">
      <RecentBookCard />
      <div className="book-rank-row">
        {bookRanks.map((tab) => (
          <Link className="book-rank-card" data-rank={tab.id} key={tab.id} to={'/audiobooks/ranks/' + tab.id}>
            <span className="book-rank-emblem" aria-hidden="true">
              <RankGlyph name={tab.name} size={68} />
            </span>
            <strong>{tab.name}</strong>
          </Link>
        ))}
        <div className="book-shortcuts">
          <Link className="book-rank-card" data-rank="library" to="/audiobooks/library" aria-label="分类书库">
            <BookOpen size={20} aria-hidden="true" />
            <strong>
              分类<span>书库</span>
            </strong>
          </Link>
          <Link className="book-rank-card" data-rank="search" to="/search?type=book" aria-label="搜索有声书">
            <Search size={20} aria-hidden="true" />
            <strong>搜索</strong>
          </Link>
        </div>
      </div>
    </section>
  )
}

export function AudioBooksPage() {
  const home = useAPI<BookHome>(bookHomePath)
  const unavailable = useUnavailableBookIds()
  const sections = useMemo(() => bookSections(home.data, unavailable), [home.data, unavailable])
  return (
    <div className="audiobooks-page audiobooks-home" aria-busy={home.isFetching}>
      <DrawerHeading title="听书" />
      <BookShortcuts />
      <QueryState
        pending={home.isPending}
        error={home.error}
        retry={home.refetch}
        fallback={<BookHomeSkeleton />}
      >
        {sections.length > 0 ? (
          sections.map((section) => <BookShelf key={section.id} section={section} />)
        ) : (
          <EmptyState
            title="暂时没有听书内容"
            description="上游目录暂不可用，请稍后刷新重试。"
            icon={<Headphones size={28} />}
            action={
              <button className="button secondary" onClick={() => void home.refetch()}>
                重新加载
              </button>
            }
          />
        )}
      </QueryState>
    </div>
  )
}

type BookOptions = { items: BookRankTag[] }
type BookPage = Pick<BookRankResult, 'items' | 'page' | 'pageSize' | 'total'> & { hasMore?: boolean }

function BookBrowser({
  title,
  categories,
  category,
  sorts,
  sort,
  result,
  metadata,
  onSelect,
}: {
  title: string
  categories: BookRankTag[]
  category: string
  sorts?: BookRankTag[]
  sort?: string
  result: ReturnType<typeof useAPI<BookPage>>
  metadata?: ReturnType<typeof useAPI<BookOptions>>
  onSelect: (category: string, sort?: string) => void
}) {
  const [params, setParams] = useSearchParams()
  const [open, setOpen] = useState(false)
  const trigger = useRef<HTMLButtonElement>(null)
  const data = result.data
  const categoryName = categories.find((item) => item.id === category)?.name || '全部'
  const sortName = sorts?.find((item) => item.id === sort)?.name
  const filterSummary = sortName ? categoryName + ' · ' + sortName : categoryName
  const label = sorts ? '分类与排序' : title + '分类'
  const pageCount =
    data && data.pageSize > 0
      ? Math.min(MAX_CATALOG_PAGE, Math.max(1, Math.ceil(data.total / data.pageSize)))
      : 1
  const viewPage = Math.min(data?.page || 1, pageCount)
  const pending = metadata ? metadata.isFetching : result.isFetching
  const error = metadata?.error || result.error
  const changePage = (page: number, replace = false) => {
    const next = new URLSearchParams(params)
    if (page > 1) next.set('page', String(page))
    else next.delete('page')
    setParams(next, { replace })
  }
  useEffect(() => {
    if (data && !metadata && !result.isPlaceholderData && data.page > pageCount) changePage(pageCount, true)
  }, [data, metadata, result.isPlaceholderData, pageCount, params])
  useLayoutEffect(() => {
    document.getElementById('main-content')?.scrollTo(0, 0)
  }, [params])
  function close() {
    setOpen(false)
    trigger.current?.focus({ preventScroll: true })
  }
  function options(items: BookRankTag[], active: string | undefined, group: string, sorting = false) {
    return (
      <div role="group" aria-label={group}>
        {items.map((item) => (
          <button
            type="button"
            key={item.id}
            aria-pressed={item.id === active}
            onClick={() => {
              close()
              if (item.id !== active) onSelect(sorting ? category : item.id, sorting ? item.id : undefined)
            }}
          >
            {!sorts && <RankGlyph name={item.name} size={14} />}
            {item.name}
          </button>
        ))}
      </div>
    )
  }
  return (
    <div className="audiobooks-page catalog-page book-browser" aria-busy={pending}>
      <h1 className="sr-only">{sorts ? '有声书库' : '听书排行榜'}</h1>
      <header className="catalog-header chrome-strip">
        <Link to="/audiobooks" aria-label="返回听书">
          <ChevronLeft size={22} aria-hidden="true" />
        </Link>
        <h2>{title}</h2>
        <small aria-live="polite">{data && (pending ? '正在更新' : '共 ' + data.total + ' 部')}</small>
        <div className="playlist-tools">
          {(categories.length > 1 || sorts) && (
            <button
              type="button"
              className="catalog-trigger book-filter-trigger"
              aria-label={'选择' + label}
              aria-description={filterSummary}
              aria-haspopup="dialog"
              aria-expanded={open}
              disabled={categories.length < 2 && !sorts?.length}
              ref={trigger}
              onClick={() => setOpen(true)}
            >
              <span>{filterSummary}</span>
              <ChevronDown size={15} aria-hidden="true" />
            </button>
          )}
          <IconButton
            label={sorts ? '刷新书库' : '刷新榜单'}
            disabled={pending}
            onClick={() => void refreshContent(metadata || result)}
          >
            <RefreshCw size={16} className={pending ? 'spin' : ''} />
          </IconButton>
        </div>
        <ChromeBackdrop />
      </header>
      {open && (
        <Modal title={label} className="book-sheet" mobileSheet onClose={close}>
          <div className="sheet-tags">
            {!!sorts?.length && (
              <>
                <h3>排序方式</h3>
                {options(sorts, sort, '排序方式', true)}
              </>
            )}
            {sorts && <h3>小说分类</h3>}
            {options(categories, category, sorts ? '小说分类' : label)}
          </div>
        </Modal>
      )}
      <section className="playlist-section" aria-label={title}>
        <QueryState
          pending={!error && result.isPending}
          error={error}
          retry={metadata?.refetch || result.refetch}
          fallback={<CollectionGridSkeleton count={20} />}
          empty={!data?.items.length}
          emptyTitle={sorts ? '这个分类暂时没有内容' : '这个子榜暂时没有内容'}
          emptyDescription="换个分类，或稍后刷新重试。"
        >
          <CollectionGrid
            items={data?.items || []}
            linkFor={(item) => '/audiobooks/albums/' + idPath(item.id)}
            kind="有声专辑"
            unit="集"
          />
        </QueryState>
        {pageCount > 1 && !error && (
          <nav className="browse-pagination" aria-label={sorts ? '书库分页' : '榜单分页'}>
            <button
              type="button"
              className="button secondary small"
              disabled={viewPage <= 1 || pending}
              onClick={() => changePage(viewPage - 1)}
            >
              <ChevronLeft size={15} />
              上一页
            </button>
            <span aria-live="polite">
              第 {viewPage} / {pageCount} 页
            </span>
            <button
              type="button"
              className="button secondary small"
              disabled={viewPage >= pageCount || pending || data?.hasMore === false}
              onClick={() => changePage(viewPage + 1)}
            >
              下一页
              <ChevronRight size={15} />
            </button>
          </nav>
        )}
      </section>
    </div>
  )
}

export function BookRankPage() {
  const { tabId = '' } = useParams()
  const [params, setParams] = useSearchParams()
  const fallback = bookRanks.find((item) => item.id === tabId)
  const home = queryClient.getQueryData<BookHome>(['/audiobooks/home'])
  const cached = home?.ranks?.find((tab) => tab.id === tabId)
  const tagId = params.get('tagId') || cached?.tags[0]?.id || fallback?.tag || ''
  const page = catalogPage(params.get('page'))
  const result = useAPI<BookRankResult>(
    '/audiobooks/ranks/' + idPath(tabId) + '?tagId=' + idPath(tagId) + '&page=' + page,
  )
  const tab = result.data?.tab?.id === tabId ? result.data.tab : cached
  return (
    <BookBrowser
      title={fallback?.name || tab?.name || '听书榜单'}
      categories={tab?.tags || []}
      category={tagId}
      result={result}
      onSelect={(id) => setParams({ tagId: id })}
    />
  )
}

export function BookLibraryPage() {
  const [params, setParams] = useSearchParams()
  const page = catalogPage(params.get('page'))
  const categories = useAPI<BookOptions>('/audiobooks/library/categories')
  const items = categories.data?.items || []
  const category = items.find((item) => item.id === params.get('classifyId'))?.id || '0'
  const sorts = useAPI<BookOptions>(
    '/audiobooks/library/sorts?classifyId=' + idPath(category),
    !!categories.data || !params.get('classifyId'),
  )
  const options = sorts.isPlaceholderData ? [] : sorts.data?.items || []
  const sort = options.find((item) => item.id === params.get('sortId')) || options[0]
  const metadata = !categories.data ? categories : !sort ? sorts : undefined
  const result = useAPI<BookPage>(
    '/audiobooks/library?classifyId=' +
      idPath(category) +
      '&sortId=' +
      idPath(sort?.id || '') +
      '&page=' +
      page,
    !metadata,
  )
  return (
    <BookBrowser
      title="分类书库"
      categories={items}
      category={category}
      sorts={options}
      sort={sort?.id}
      result={result}
      metadata={metadata}
      onSelect={(classifyId, sortId) => setParams({ classifyId, ...(sortId ? { sortId } : {}) })}
    />
  )
}

// 只恢复当前还在看的这一页；服务端给出的冷却时间内不发起重试。
function ChapterCooldown({
  until,
  title = '章节目录暂时受限',
  automatic,
  retry,
}: {
  until: number
  title?: string
  automatic: boolean
  retry: () => void
}) {
  const [now, setNow] = useState(Date.now)
  const seconds = Math.max(0, Math.ceil((until - now) / 1000))
  useEffect(() => {
    let retried = false
    function tick() {
      const t = Date.now()
      setNow(t)
      if (t < until) return
      window.clearInterval(timer)
      if (!retried && automatic && !document.hidden && navigator.onLine) {
        retried = true
        retry()
      }
    }
    const timer = window.setInterval(tick, 1000)
    document.addEventListener('visibilitychange', tick)
    window.addEventListener('online', tick)
    return () => {
      window.clearInterval(timer)
      document.removeEventListener('visibilitychange', tick)
      window.removeEventListener('online', tick)
    }
  }, [until, automatic, retry])
  return (
    <EmptyState
      title={title}
      icon={<Headphones size={28} />}
      description={
        seconds
          ? automatic
            ? '将在 ' + seconds + ' 秒后自动重试'
            : '请在 ' + seconds + ' 秒后重试'
          : '可以重新加载这一页了'
      }
      action={
        <button className="button secondary" disabled={seconds > 0} onClick={retry}>
          重新加载
        </button>
      }
    />
  )
}

export function AudiobookAlbumPage() {
  const { id = '' } = useParams()
  const [params] = useSearchParams()
  const openedBook = useLocation().state?.book
  const page = catalogPage(params.get('page'))
  const result = useAPI<BookAlbum>(`/audiobooks/albums/${idPath(id)}?page=${page}`)
  const attempted = useRef(false)
  useEffect(() => {
    attempted.current = false
  }, [id, page])
  const retry = useCallback(() => {
    attempted.current = true
    void result.refetch()
  }, [result.refetch])
  const failure = result.error instanceof APIError ? result.error : undefined
  const limitedUntil = failure?.catalogRetryAt
  // 翻页失败时保留同一专辑已校验的一页，章节多选不会因详情卸载而丢失。
  const staleAlbumPlaceholder = result.isPlaceholderData && result.data?.id !== id
  const currentAlbum = staleAlbumPlaceholder ? undefined : result.data
  const previousAlbum = useRef<BookAlbum>(undefined)
  const retainedAlbum =
    !currentAlbum &&
    result.error &&
    (!failure || failure.status === 0 || failure.status >= 500) &&
    limitedUntil === undefined &&
    previousAlbum.current?.id === id &&
    previousAlbum.current.page !== page
      ? previousAlbum.current
      : undefined
  const album = currentAlbum ?? retainedAlbum
  const unavailable = bookAlbumUnavailable(result.error ?? result.backgroundError)
  const detailContentRef = useRef<HTMLDivElement>(null)
  const reservedDetailHeight = useRef(0)
  useLayoutEffect(() => {
    if (currentAlbum && !result.isPlaceholderData) previousAlbum.current = currentAlbum
  }, [currentAlbum, result.isPlaceholderData])
  useLayoutEffect(() => {
    if (staleAlbumPlaceholder || !album) return
    const element = detailContentRef.current
    if (!element) return
    const measure = () => {
      reservedDetailHeight.current = Math.max(element.scrollHeight, element.getBoundingClientRect().height)
    }
    measure()
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(measure)
    observer?.observe(element)
    return () => observer?.disconnect()
  }, [album, staleAlbumPlaceholder])
  if (limitedUntil !== undefined)
    return (
      <div className="audiobooks-page">
        <ChapterCooldown
          key={limitedUntil}
          until={limitedUntil}
          title={failure?.catalogLimitTitle}
          automatic={!attempted.current}
          retry={retry}
        />
      </div>
    )
  if (unavailable) {
    const previous = previousAlbum.current?.id === id ? previousAlbum.current.title : undefined
    const recommendation = queryClient
      .getQueryData<BookHome>([bookHomePath])
      ?.channels.flatMap((channel) => channel.sections.flatMap((section) => section.items))
      .find((item) => item.id === id)?.title
    const title =
      currentAlbum?.title ||
      (openedBook?.id === id && typeof openedBook.title === 'string' ? openedBook.title.trim() : '') ||
      previous ||
      recommendation
    return (
      <div className="audiobooks-page audiobook-unavailable">
        <EmptyState
          title={title || '有声专辑暂不可用'}
          description={
            unavailable === 'missing' ? '该版本在酷我目录中已不可用。' : '该版本因版权限制暂无法收听。'
          }
          icon={<Headphones size={28} />}
          action={
            <Link
              className="button secondary"
              to={title ? `/search?q=${idPath(title)}&type=book&source=kw` : '/search?type=book&source=kw'}
            >
              {title ? '搜索其他版本' : '搜索有声书'}
            </Link>
          }
        />
      </div>
    )
  }
  return (
    <div className="audiobooks-page" aria-busy={result.isFetching}>
      <div
        ref={detailContentRef}
        className={`audiobook-album-content ${staleAlbumPlaceholder ? 'is-switching' : ''}`}
        style={
          staleAlbumPlaceholder && reservedDetailHeight.current > 0
            ? { minHeight: reservedDetailHeight.current }
            : undefined
        }
      >
        <QueryState
          pending={result.isPending || staleAlbumPlaceholder}
          fallback={<CollectionDetailSkeleton book />}
          error={retainedAlbum ? null : result.error}
          retry={result.refetch}
        >
          {album && (
            <BookDetail
              key={album.id}
              album={album}
              refresh={() => refreshContent(result)}
              refreshing={result.isFetching}
              failedPage={retainedAlbum ? page : undefined}
            />
          )}
        </QueryState>
      </div>
    </div>
  )
}
