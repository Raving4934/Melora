import { useWidePlayer } from './useWidePlayer'
import { playBook } from '../lib/play-book'
import {
  createContext,
  useContext,
  useEffect,
  useLayoutEffect,
  useState,
  useRef,
  type ReactNode,
  type RefObject,
} from 'react'
import {
  AlertCircle,
  ChevronDown,
  Check,
  Headphones,
  Disc3,
  Download,
  LoaderCircle,
  Music2,
  Pause,
  Play,
  X,
} from 'lucide-react'
import { Link } from 'react-router'
import { useQueryClient } from '@tanstack/react-query'
import { api, idPath, useAPI, useCatalogWarnings, useCatalogIssues, type CatalogIssueCode } from '../lib/api'
import type { Collection, Provider } from '../lib/types'
import { useUI } from '../stores/ui'
import { formatPlayCount } from '../lib/format'
import { player, usePlayer } from '../stores/player'
import { isAudiobookCollection } from '../lib/history-kind'
import { useSourceNames } from '../lib/source-names'
import { BookCover } from './BookCover'
import { Cover } from './Cover'
import './Modal.css'

export { Cover } from './Cover'

export function IconButton({
  label,
  children,
  className = '',
  ...props
}: React.ButtonHTMLAttributes<HTMLButtonElement> & { label: string }) {
  return (
    <button
      type="button"
      className={`icon-button ${className}`}
      aria-label={label}
      data-tooltip={label}
      {...props}
    >
      {children}
    </button>
  )
}
export function PageHeader({
  title,
  description,
  children,
  className,
  inline = false,
}: {
  eyebrow?: string
  title: string
  description?: string
  children?: ReactNode
  className?: string
  inline?: boolean
}) {
  return (
    <header className={`page-heading ${inline ? 'page-heading-inline' : ''} ${className || ''}`.trim()}>
      <div className="page-heading-copy">
        <h1>{title}</h1>
        {description && <p>{description}</p>}
      </div>
      {children && <div className="heading-actions">{children}</div>}
    </header>
  )
}
export function SectionHeader({
  title,
  subtitle,
  className = '',
  inline = false,
  children,
}: {
  title: string
  subtitle?: ReactNode
  className?: string
  inline?: boolean
  children?: ReactNode
}) {
  return (
    <div className={`section-heading ${inline ? 'section-heading-inline' : ''} ${className}`.trim()}>
      <div className="section-heading-copy">
        <h2>{title}</h2>
        {subtitle && <p>{subtitle}</p>}
      </div>
      {children}
    </div>
  )
}
export function EmptyState({
  title = '还没有内容',
  description,
  icon,
  action,
}: {
  title?: string
  description?: string
  icon?: ReactNode
  action?: ReactNode
}) {
  return (
    <div className="empty-state">
      <div className="empty-icon">{icon || <Music2 size={28} strokeWidth={1.4} />}</div>
      <h3>{title}</h3>
      {description && <p>{description}</p>}
      {action}
    </div>
  )
}
export function LoadingSurface({
  label = '正在加载…',
  className = '',
}: {
  label?: string
  className?: string
}) {
  return (
    <div className={`query-pending ${className}`.trim()} role="status" aria-live="polite">
      <span className="loading-status-copy">{label}</span>
      <span className="loading-rail" aria-hidden="true">
        <span />
      </span>
    </div>
  )
}
// 仅首次没有数据时显示骨架。最短时间从绘制占位开始计算，慢请求一到即显示。
function useSkeleton(pending: boolean) {
  const [holding, setHolding] = useState(pending)
  const started = useRef(0)
  useLayoutEffect(() => {
    if (pending) {
      started.current = performance.now()
      setHolding(true)
      return
    }
    if (!holding) return
    const remaining = 300 - (performance.now() - started.current)
    if (remaining <= 0) {
      setHolding(false)
      return
    }
    const timer = window.setTimeout(() => setHolding(false), remaining)
    return () => window.clearTimeout(timer)
  }, [pending, holding])
  return pending || holding
}

export function QueryState({
  pending,
  error,
  retry,
  children,
  empty = false,
  emptyTitle,
  emptyDescription,
  pendingClassName = '',
  fallback,
}: {
  pending: boolean
  error: Error | null
  retry?: () => unknown
  children: ReactNode
  empty?: boolean
  emptyTitle?: string
  emptyDescription?: string
  pendingClassName?: string
  fallback?: ReactNode
}) {
  const skeleton = useSkeleton(pending && !!fallback)
  if (skeleton && fallback)
    return (
      <>
        <span className="sr-only" role="status">
          正在加载…
        </span>
        <div aria-hidden="true" className="query-skeleton">
          {fallback}
        </div>
      </>
    )
  if (pending) return <LoadingSurface className={pendingClassName} />
  if (error)
    return (
      <EmptyState
        title="加载失败"
        description={error.message}
        icon={<AlertCircle size={26} />}
        action={
          retry && (
            <button
              className="button secondary"
              onClick={() => {
                void retry()
              }}
            >
              重新加载
            </button>
          )
        }
      />
    )
  if (empty) return <EmptyState title={emptyTitle} description={emptyDescription} />
  return children
}
export function SourceFilter({ value, onChange }: { value: string; onChange: (value: string) => void }) {
  const { data, error, refetch, isFetching } = useAPI<Provider[]>('/providers')
  const strip = useRef<HTMLDivElement>(null)
  useEffect(() => {
    const element = strip.current
    const selected = element?.querySelector<HTMLButtonElement>('button[aria-pressed="true"]')
    if (!element || !selected || element.scrollWidth <= element.clientWidth) return
    const left =
      selected.getBoundingClientRect().left - element.getBoundingClientRect().left + element.scrollLeft
    if (left < element.scrollLeft || left + selected.offsetWidth > element.scrollLeft + element.clientWidth)
      element.scrollLeft = Math.max(0, left - 8)
  }, [value, data])

  const selectedProvider = data?.find((p) => p.id === value)
  const currentLabel =
    value === 'all' ? '全部平台' : selectedProvider?.isDemo ? '演示音源' : selectedProvider?.name || value

  return (
    <>
      <div ref={strip} className="source-filter source-filter-desktop" aria-label="音乐平台筛选">
        <button
          type="button"
          className={value === 'all' ? 'selected' : ''}
          aria-pressed={value === 'all'}
          onClick={() => onChange('all')}
        >
          全部平台
        </button>
        {data
          ?.filter((provider) => provider.enabled)
          .map((provider) => (
            <button
              type="button"
              key={provider.id}
              className={value === provider.id ? 'selected' : ''}
              aria-pressed={value === provider.id}
              onClick={() => onChange(provider.id)}
            >
              <span className="source-dot" />
              {provider.isDemo ? '演示音源' : provider.name}
            </button>
          ))}
      </div>
      <div className="source-filter-mobile">
        <div className="source-select-trigger" aria-label={`当前平台：${currentLabel}`}>
          <span>{currentLabel}</span>
          <ChevronDown size={14} />
          <select aria-label="选择音乐平台" value={value} onChange={(e) => onChange(e.target.value)}>
            <option value="all">全部平台</option>
            {data
              ?.filter((provider) => provider.enabled)
              .map((provider) => (
                <option key={provider.id} value={provider.id}>
                  {provider.isDemo ? '演示音源' : provider.name}
                </option>
              ))}
          </select>
        </div>
      </div>
      {error && (
        <div className="source-filter-error" role="alert">
          <span>平台加载失败：{error.message}</span>
          <button className="text-button" disabled={isFetching} onClick={() => void refetch()}>
            重试
          </button>
        </div>
      )}
    </>
  )
}
export const aggregateSourceLabel = '聚合'

const ProviderNamesContext = createContext<Provider[] | undefined>(undefined)

export function ProviderNamesProvider({ children }: { children: ReactNode }) {
  const { data } = useAPI<Provider[]>('/providers')
  return <ProviderNamesContext value={data || []}>{children}</ProviderNamesContext>
}

function providerName(
  data: Provider[] | undefined,
  id: string,
  displayName: ReturnType<typeof useSourceNames>,
) {
  const provider = data?.find((item) => item.id === id)
  return displayName(id, provider?.name, provider?.isDemo || id === 'demo')
}

function QueriedSourceName({ id }: { id: string }) {
  const { data } = useAPI<Provider[]>('/providers')
  const displayName = useSourceNames()
  return <>{providerName(data, id, displayName)}</>
}

export function SourceName({ id }: { id: string }) {
  const providers = useContext(ProviderNamesContext)
  const displayName = useSourceNames()
  return providers === undefined ? (
    <QueriedSourceName id={id} />
  ) : (
    <>{providerName(providers, id, displayName)}</>
  )
}
export function CollectionPlayButton({
  item,
  targetLink,
  displayKind,
  className = 'collection-play-btn',
}: {
  item: Collection
  targetLink: string
  displayKind: string
  className?: string
}) {
  const queryClient = useQueryClient()
  const loading = usePlayer((s) => s.pendingCollectionId === item.id)
  const isPlaying = usePlayer((s) => s.playing)
  const currentTrack = usePlayer((s) => s.track)
  const playingCollectionId = usePlayer((s) => s.collectionId)
  const playingTrackIds = usePlayer((s) => s.trackIds)

  const isCurrent =
    playingCollectionId === item.id && currentTrack !== null && playingTrackIds.includes(currentTrack.id)
  const isThisPlaying = isCurrent && isPlaying
  const handlePlay = (e: React.MouseEvent) => {
    e.preventDefault()
    e.stopPropagation()

    if (isThisPlaying) {
      player.pause()
      return
    }
    if (isCurrent && currentTrack) {
      player.resume()
      return
    }

    if (targetLink.startsWith('/audiobooks/albums/')) {
      void playBook(item.id, item.title, undefined, 'resume')
      return
    }
    void player.playDirectory(
      item.id,
      item.title,
      async () => {
        if (item.tracks?.length && !targetLink.startsWith('/charts/')) return item.tracks
        let apiPath = `/playlists/${idPath(item.id)}`
        if (targetLink.startsWith('/charts/')) {
          apiPath = `/charts/${idPath(item.id)}`
        }
        const data = await queryClient.fetchQuery({
          queryKey: [apiPath],
          queryFn: ({ signal }) => api<Collection>(apiPath, { signal }),
        })
        return data?.tracks || []
      },
      { empty: `该${displayKind}暂无可播放内容`, error: `无法加载${displayKind}` },
    )
  }

  return (
    <button
      type="button"
      className={`${className} ${isThisPlaying ? 'is-playing' : ''} ${loading ? 'is-loading' : ''}`}
      aria-label={isThisPlaying ? `暂停 ${item.title}` : `播放 ${item.title}`}
      data-tooltip={isThisPlaying ? '暂停' : '直接播放'}
      disabled={loading}
      aria-busy={loading}
      onClick={handlePlay}
    >
      {loading ? (
        <LoaderCircle size={15} className="spin" />
      ) : isThisPlaying ? (
        <Pause size={15} fill="currentColor" />
      ) : (
        <Play size={15} fill="currentColor" style={{ marginLeft: 2 }} />
      )}
    </button>
  )
}

function CollectionCardItem({
  item,
  selected,
  onSelect,
  linkFor,
  kind,
  unit,
}: {
  item: Collection
  selected?: string
  onSelect?: (item: Collection) => void
  linkFor?: (item: Collection) => string
  kind?: string
  unit: string
}) {
  const displayKind = kind || '歌单'
  const targetLink = linkFor ? linkFor(item) : `/playlists/${idPath(item.id)}`
  const count = item.playCount
  const exact = count !== undefined && Number.isFinite(count) && count >= 0
  const raw = item.playCountLabel
  // 缩写只换算展示单位，保留原始精度用于读屏，不参与播放量筛选。
  const wan = raw?.endsWith('万') ? Number(raw.slice(0, -1)) : 0
  const label = exact ? formatPlayCount(count) : wan >= 10_000 ? formatPlayCount(wan * 10_000) : raw
  const countBadge = label && (
    <span
      className="collection-play-count"
      aria-label={`播放量 ${exact ? count.toLocaleString('zh-CN') : raw} 次`}
    >
      <Headphones size={11} aria-hidden="true" /> {label}
    </span>
  )
  const artwork = isAudiobookCollection(item.id) ? (
    <BookCover albumId={item.id} src={item.coverUrl} />
  ) : (
    <Cover src={item.coverUrl} />
  )
  if (onSelect) {
    return (
      <button
        type="button"
        className={`collection-item ${selected === item.id ? 'active' : ''}`}
        aria-pressed={selected === item.id}
        onClick={() => onSelect(item)}
      >
        <div className="collection-art">
          {artwork}
          {countBadge}
        </div>
        <div className="collection-copy">
          <strong>{item.title}</strong>
          <span className="collection-meta">
            <SourceName id={item.providerId} /> · {item.trackCount} {unit}
          </span>
        </div>
      </button>
    )
  }

  return (
    <div className="collection-item">
      <div className="collection-art">
        <Link to={targetLink} className="collection-art-link" tabIndex={-1} aria-hidden="true">
          {artwork}
        </Link>
        {countBadge}
        <div className="collection-actions">
          <CollectionPlayButton item={item} targetLink={targetLink} displayKind={displayKind} />
        </div>
      </div>
      <Link className="collection-copy" to={targetLink} aria-label={`打开${displayKind} ${item.title}`}>
        <strong>{item.title}</strong>
        <span className="collection-meta">
          {(displayKind === '歌单' && item.artist?.trim()) || <SourceName id={item.providerId} />}
          {item.trackCount > 0 && ` · ${item.trackCount} ${unit}`}
        </span>
      </Link>
    </div>
  )
}

export function CollectionGrid({
  items,
  selected,
  onSelect,
  linkFor,
  kind,
  unit = '首',
}: {
  items: Collection[]
  selected?: string
  onSelect?: (item: Collection) => void
  linkFor?: (item: Collection) => string
  kind?: string
  unit?: string
}) {
  return (
    <div className="collection-grid">
      {items.map((item) => (
        <CollectionCardItem
          key={item.id}
          item={item}
          selected={selected}
          onSelect={onSelect}
          linkFor={linkFor}
          kind={kind}
          unit={unit}
        />
      ))}
    </div>
  )
}
const compactModalQuery = '(width < 800px)'

export function Modal({
  title,
  children,
  onClose,
  className = '',
  initialFocus,
  playerTheme = false,
  mobileSheet = false,
}: {
  playerTheme?: boolean
  mobileSheet?: boolean
  title: string
  children: ReactNode
  onClose: () => void
  className?: string
  initialFocus?: RefObject<HTMLElement | null>
}) {
  const wide = useWidePlayer(playerTheme)
  const useMobileSheet = mobileSheet && !playerTheme
  const [compact, setCompact] = useState(
    () => useMobileSheet && !!window.matchMedia?.(compactModalQuery).matches,
  )
  useEffect(() => {
    if (!useMobileSheet) return
    const media = window.matchMedia?.(compactModalQuery)
    const update = () => setCompact(!!media?.matches)
    update()
    media?.addEventListener?.('change', update)
    return () => media?.removeEventListener?.('change', update)
  }, [useMobileSheet])
  const sheet = playerTheme ? !wide : useMobileSheet && compact
  const ref = useRef<HTMLDialogElement>(null)
  const onCloseRef = useRef(onClose)
  onCloseRef.current = onClose
  useEffect(() => {
    const dialog = ref.current
    if (!dialog) return
    const opener = document.activeElement
    dialog.showModal()
    // 在原生dialog进入top layer后聚焦；StrictMode重放也不让关闭按钮夺走输入焦点。
    initialFocus?.current?.focus({ preventScroll: true })
    const close = (event: Event) => {
      event.preventDefault()
      onCloseRef.current()
    }
    dialog.addEventListener('cancel', close)
    // 只在抽屉标题区响应下拉，正文、输入框和列表继续原生滚动。
    const inSettings = !!dialog.closest('.settings-v5')
    const handle =
      playerTheme || mobileSheet || inSettings ? dialog.querySelector<HTMLElement>('.modal-heading') : null
    const draggable = () =>
      dialog.hasAttribute('data-sheet') ||
      (inSettings && !playerTheme && !!window.matchMedia?.('(max-width: 640px)').matches)
    let gesture: { id: number; y: number } | undefined
    const startDrag = (event: PointerEvent) => {
      if (
        !handle ||
        gesture ||
        !draggable() ||
        !event.isPrimary ||
        event.button !== 0 ||
        (event.target as Element).closest('button')
      )
        return
      gesture = { id: event.pointerId, y: event.clientY }
      if (event.isTrusted) handle.setPointerCapture?.(event.pointerId)
    }
    const drag = (event: PointerEvent) => {
      if (!gesture || gesture.id !== event.pointerId) return
      dialog.style.translate = draggable() ? '0px ' + Math.max(0, event.clientY - gesture.y) + 'px' : ''
    }
    const finishDrag = (event: PointerEvent) => {
      if (!gesture || gesture.id !== event.pointerId) return
      const dismiss = event.type === 'pointerup' && event.clientY - gesture.y > 64 && draggable()
      gesture = undefined
      dialog.style.removeProperty('translate')
      if (dismiss) onCloseRef.current()
    }
    handle?.addEventListener('pointerdown', startDrag)
    handle?.addEventListener('pointermove', drag)
    handle?.addEventListener('pointerup', finishDrag)
    handle?.addEventListener('pointercancel', finishDrag)
    handle?.addEventListener('lostpointercapture', finishDrag)
    const previous = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    return () => {
      handle?.removeEventListener('pointerdown', startDrag)
      handle?.removeEventListener('pointermove', drag)
      handle?.removeEventListener('pointerup', finishDrag)
      handle?.removeEventListener('pointercancel', finishDrag)
      handle?.removeEventListener('lostpointercapture', finishDrag)
      dialog.removeEventListener('cancel', close)
      dialog.style.removeProperty('translate')
      dialog.close()
      document.body.style.overflow = previous
      if (
        mobileSheet &&
        opener instanceof HTMLElement &&
        opener.isConnected &&
        (document.activeElement === document.body || dialog.contains(document.activeElement))
      )
        opener.focus({ preventScroll: true })
    }
  }, [initialFocus, mobileSheet, playerTheme])
  return (
    <dialog
      ref={ref}
      data-sheet={sheet ? '' : undefined}
      className={`modal ${playerTheme ? 'player-dialog' : ''} ${className}`.trim()}
      aria-label={title}
      onClick={(event) => {
        if (event.target === event.currentTarget) {
          const box = event.currentTarget.getBoundingClientRect()
          if (
            event.clientX < box.left ||
            event.clientX > box.right ||
            event.clientY < box.top ||
            event.clientY > box.bottom
          )
            onClose()
        }
      }}
    >
      <header className="modal-heading">
        <h2>{title}</h2>
        <IconButton label="关闭" onClick={onClose}>
          <X size={19} />
        </IconButton>
      </header>
      {children}
    </dialog>
  )
}
export function Toast() {
  const toast = useUI((state) => state.toast)
  if (!toast) return null
  return (
    <div key={toast.id} className={`toast ${toast.kind}`} role={toast.kind === 'error' ? 'alert' : 'status'}>
      {toast.kind === 'error' ? (
        <AlertCircle size={17} aria-hidden="true" />
      ) : toast.kind === 'success' ? (
        <Check size={17} aria-hidden="true" />
      ) : (
        <Disc3 size={17} aria-hidden="true" />
      )}
      <span>{toast.message}</span>
    </div>
  )
}
export function DownloadHint() {
  return (
    <span className="muted inline">
      <Download size={13} />
      保存到服务器授权目录
    </span>
  )
}

export function CatalogWarnings({
  path,
  retry,
  busy,
}: {
  path: string
  retry: () => unknown
  busy?: boolean
}) {
  const failed = useCatalogWarnings(path)
  const issues = useCatalogIssues(path)
  const providers = useAPI<Provider[]>('/providers')
  const displayName = useSourceNames()
  if (!failed.length) return null
  const scope = path.startsWith('/search') ? '搜索' : path.startsWith('/charts') ? '榜单' : '歌单'
  const reasons: Record<CatalogIssueCode, string> = {
    access_restricted: '访问受平台限制',
    rate_limited: '请求过于频繁',
    timeout: '请求超时',
    unsupported: '暂不受支持',
    invalid_response: '响应格式异常',
    upstream_rejected: '被平台拒绝',
    cancelled: '请求已取消',
    upstream_unavailable: '请求未完成',
  }
  const names = failed.map((id) => providerName(providers.data, id, displayName))
  const messages = failed.map((id, i) => `${names[i]}的本次${scope}${reasons[issues[id]!] || '请求未完成'}`)
  const summary = messages.join('；')
  const inline = path.startsWith('/search') || path.startsWith('/playlists')
  return (
    <div
      className={inline ? 'catalog-warning' : 'catalog-warning floating-warning'}
      role="status"
      data-tooltip={inline ? summary : undefined}
    >
      <AlertCircle size={inline ? 14 : 16} aria-hidden="true" />
      {inline && (
        <span className="warning-brief" aria-hidden="true">
          {failed.length === 1 ? names[0] : `${failed.length} 个平台`}未返回
        </span>
      )}
      <span className={inline ? 'sr-only' : undefined}>{summary}。可稍后重试；已显示的结果仍可使用。</span>
      <button type="button" className="text-button" disabled={busy} onClick={() => void retry()}>
        重试
      </button>
    </div>
  )
}
