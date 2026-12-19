import { keepPreviousData, useInfiniteQuery } from '@tanstack/react-query'
import { ChevronDown, ListMusic, RefreshCw } from 'lucide-react'
import { useEffect, useId, useRef, useState } from 'react'
import { useSearchParams } from 'react-router'
import { CatalogHeader } from '../components/CatalogHeader'
import { CollectionGridSkeleton } from '../components/ListSkeleton'
import { SettingsChoice } from '../components/SettingsChoice'
import {
  CatalogWarnings,
  CollectionGrid,
  EmptyState,
  IconButton,
  Modal,
  PageHeader,
  QueryState,
} from '../components/UI'
import {
  api,
  APIError,
  catalogPage,
  catalogHasMore,
  idPath,
  MAX_CATALOG_PAGE,
  refreshContent,
  useAPI,
} from '../lib/api'
import { useSourceNames } from '../lib/source-names'
import type { Collection, Provider } from '../lib/types'
import './Playlists.css'

type Tag = { id: string; name: string; group: string }
const preferenceKey = 'melora.playlists'
const kwSorts = [
  { value: 'hot', label: '最热' },
  { value: 'new', label: '最新' },
] as const
const kgSorts = [
  { value: 'recommend', label: '推荐' },
  ...kwSorts,
  { value: 'hot_collect', label: '热藏' },
] as const

function readPreference() {
  try {
    return new URLSearchParams(localStorage.getItem(preferenceKey) || '')
  } catch {
    return new URLSearchParams()
  }
}

function sortOptions(source: string) {
  if (source === 'kg') return kgSorts
  if (source === 'kw') return kwSorts
  return []
}

function sortPreference(source: string, requested: string | null, saved: URLSearchParams) {
  const options = sortOptions(source)
  const stored = saved.get('sort.' + source) ?? (source === 'kw' ? saved.get('sort') : null)
  return (
    options.find((option) => option.value === requested)?.value ??
    options.find((option) => option.value === stored)?.value ??
    options[0]?.value ??
    null
  )
}

function categoryGroups(tags: Tag[]) {
  const groups = new Map<string, Tag[]>()
  const seen = new Set<string>()
  for (const tag of tags) {
    const group = tag.group || '分类'
    const key = group + '\0' + tag.id
    if (
      !tag.id ||
      !tag.name ||
      tag.id.toLowerCase() === 'all' ||
      tag.id === '全部' ||
      tag.name === '全部' ||
      seen.has(key)
    )
      continue
    seen.add(key)
    if (!groups.has(group)) groups.set(group, [])
    groups.get(group)!.push(tag)
  }
  return groups
}

function PlaylistSheet({
  name,
  category,
  tags,
  onSelect,
  onClose,
}: {
  name: string
  category: string
  tags: ReturnType<typeof useAPI<{ categories: Tag[] }>>
  onSelect: (category: string) => void
  onClose: () => void
}) {
  const pending = tags.isPending || tags.isPlaceholderData
  const groups = categoryGroups(pending ? [] : tags.data?.categories || [])
  const hot = groups.get('热门') || []
  groups.delete('热门')
  function option(tag: Tag) {
    return (
      <button type="button" key={tag.id} aria-pressed={category === tag.id} onClick={() => onSelect(tag.id)}>
        {tag.name}
      </button>
    )
  }
  return (
    <Modal title={name + '歌单分类'} className="playlist-sheet" onClose={onClose}>
      <div className="sheet-tags" aria-busy={pending}>
        <h3>热门推荐</h3>
        <div role="group" aria-label="热门推荐">
          {option({ id: 'all', name: '全部歌单', group: '' })}
          {hot.map(option)}
        </div>
        <QueryState
          pending={pending}
          error={tags.error}
          retry={tags.refetch}
          fallback={
            <div className="tags-loading">
              {Array.from({ length: 16 }, (_, i) => (
                <span key={i} className="skeleton-block" />
              ))}
            </div>
          }
        >
          {!groups.size && !hot.length && (
            <p className="muted" role="status">
              该平台仅提供全部歌单
            </p>
          )}
          {[...groups].map(([group, items]) => (
            <section key={group}>
              <h3>{group}</h3>
              <div role="group" aria-label={group}>
                {items.map(option)}
              </div>
            </section>
          ))}
        </QueryState>
      </div>
    </Modal>
  )
}

async function fetchPlaylists(
  source: string,
  category: string,
  sort: string | null,
  page: number,
  signal: AbortSignal,
) {
  const path =
    `/playlists?category=${idPath(category)}&source=${idPath(source)}&page=${page}` +
    (sort ? '&sort=' + sort : '')
  const items = await api<Collection[]>(path, { signal })
  // 有些平台过滤后单页不足 24 项，优先采用服务端游标。
  const more = catalogHasMore(path) ?? items.length >= 24
  return { path, items, next: page < MAX_CATALOG_PAGE && more ? page + 1 : undefined }
}

export function PlaylistsPage() {
  const [params, setParams] = useSearchParams()
  const [saved, setSaved] = useState(readPreference)
  const requested = params.get('source')
  const providers = useAPI<Provider[]>('/providers')
  const displayName = useSourceNames()
  const platforms = (providers.data || []).filter(
    (p) => p.enabled && p.id !== 'all' && p.capabilities?.playlists !== false,
  )
  const selected =
    platforms.find((p) => p.id === requested) ||
    platforms.find((p) => p.id === saved.get('source')) ||
    platforms.find((p) => p.id === 'kw') ||
    platforms[0]
  const source = selected?.id || ''
  const category =
    requested === source
      ? params.get('category') || 'all'
      : !requested && source === saved.get('source')
        ? saved.get('category') || 'all'
        : 'all'
  const preference = sortPreference(
    source,
    !requested || requested === source ? params.get('sort') : null,
    saved,
  )
  const sort = source === 'kw' && category !== 'all' ? null : preference
  const start = requested && requested !== source ? 1 : catalogPage(params.get('page'))
  const detailParams = new URLSearchParams(params)
  if (source === 'kg' && sort) {
    detailParams.set('source', source)
    detailParams.set('category', category)
    detailParams.set('sort', sort)
  }
  const detailSearch = detailParams.size ? '?' + detailParams : ''
  const sortId = useId()
  const [open, setOpen] = useState(false)
  const trigger = useRef<HTMLButtonElement>(null)
  const wasOpen = useRef(false)
  useEffect(() => {
    if (wasOpen.current && !open) trigger.current?.focus({ preventScroll: true })
    wasOpen.current = open
  }, [open])
  const more = useRef<HTMLButtonElement>(null)
  const tags = useAPI<{ categories: Tag[] }>('/playlist-categories?source=' + idPath(source), !!source)
  const unsupported =
    source !== 'kg' && tags.error instanceof APIError && tags.error.code === 'catalog_capability_unsupported'
  useEffect(() => {
    if (source && requested && requested !== source)
      setParams({ source, category: 'all', page: '1' }, { replace: true })
  }, [requested, source, setParams])
  const activeName =
    category === 'all'
      ? '全部歌单'
      : (!tags.isPlaceholderData && tags.data?.categories?.find((t) => t.id === category)?.name) || '已选分类'
  const result = useInfiniteQuery({
    queryKey: ['/playlists', 'catalog', source, category, sort, start],
    enabled: !!source,
    initialPageParam: start,
    queryFn: ({ pageParam, signal }) => fetchPlaylists(source, category, sort, pageParam, signal),
    getNextPageParam: (last) => last.next,
    placeholderData: keepPreviousData,
  })
  const pages = result.data?.pages || []
  const last = pages.at(-1)
  const seen = new Set<string>()
  const items = pages
    .flatMap((page) => page.items)
    .filter((item) => {
      if (!item.id || seen.has(item.id)) return false
      seen.add(item.id)
      return true
    })
  const { hasNextPage, isFetching, isFetchNextPageError, isPlaceholderData, fetchNextPage } = result
  useEffect(() => {
    const target = more.current
    if (
      !target ||
      !hasNextPage ||
      isFetching ||
      isFetchNextPageError ||
      isPlaceholderData ||
      typeof IntersectionObserver === 'undefined'
    )
      return
    const observer = new IntersectionObserver(
      (entries) => {
        if (entries.some((entry) => entry.isIntersecting)) void fetchNextPage({ cancelRefetch: false })
      },
      { root: target.closest('main'), rootMargin: '0px 0px 160px' },
    )
    observer.observe(target)
    return () => observer.disconnect()
  }, [hasNextPage, isFetching, isFetchNextPageError, isPlaceholderData, fetchNextPage, last])

  function close() {
    setOpen(false)
  }
  function select(nextSource: string, nextCategory: string, order?: string) {
    close()
    const nextSort = sortPreference(nextSource, order ?? (nextSource === source ? preference : null), saved)
    const next = new URLSearchParams({
      source: nextSource,
      category: nextCategory,
      page: '1',
    })
    if (nextSort && (nextSource === 'kg' || nextCategory === 'all')) next.set('sort', nextSort)
    const nextSaved = new URLSearchParams(saved)
    nextSaved.set('source', nextSource)
    nextSaved.set('category', nextCategory)
    if (preference) nextSaved.set('sort.' + source, preference)
    if (nextSort) nextSaved.set('sort.' + nextSource, nextSort)
    if (source === 'kg') nextSaved.set('category.kg', category)
    if (nextSource === 'kg') nextSaved.set('category.kg', nextCategory)
    setSaved(nextSaved)
    try {
      localStorage.setItem(preferenceKey, nextSaved.toString())
    } catch {
      /* 禁用持久存储时仍可切换。 */
    }
    setParams(next)
  }
  return (
    <div className="catalog-page playlists-page">
      <PageHeader title="歌单" />
      <CatalogHeader
        scope="歌单"
        title={
          <>
            <ListMusic size={18} aria-hidden="true" />
            歌单广场
          </>
        }
        platforms={platforms}
        source={source}
        onSelect={(id) => {
          if (id !== source) select(id, id === 'kg' ? saved.get('category.kg') || 'all' : 'all')
        }}
        actions={
          <div className="playlist-tools">
            {last && !isPlaceholderData && (
              <CatalogWarnings path={last.path} retry={() => refreshContent(result)} busy={isFetching} />
            )}
            <IconButton
              label="刷新歌单列表"
              disabled={isFetching}
              onClick={() => void refreshContent(result)}
            >
              <RefreshCw size={15} className={isFetching && !result.isFetchingNextPage ? 'spin' : ''} />
            </IconButton>
            {sort && source === 'kg' && (
              <SettingsChoice
                id={sortId}
                label="歌单排序"
                value={sort}
                options={kgSorts}
                onChange={(order) => select(source, category, order)}
              />
            )}
            {sort && source === 'kw' && (
              <div className="playlist-sort" role="group" aria-label="歌单排序">
                {kwSorts.map(({ value, label }) => (
                  <button
                    key={value}
                    type="button"
                    aria-pressed={sort === value}
                    onClick={() => {
                      if (value !== sort) select(source, category, value)
                    }}
                  >
                    {label}
                  </button>
                ))}
              </div>
            )}
            {!unsupported && (
              <button
                type="button"
                ref={trigger}
                disabled={!platforms.length}
                className="catalog-trigger playlist-tags"
                aria-label="选择歌单分类"
                aria-description={activeName}
                aria-haspopup="dialog"
                aria-expanded={open}
                onClick={() => setOpen(true)}
              >
                <span>{activeName}</span>
                <ChevronDown size={15} aria-hidden="true" />
              </button>
            )}
          </div>
        }
      />
      {open && (
        <PlaylistSheet
          name={selected ? displayName(selected.id, selected.name, selected.isDemo) : ''}
          tags={tags}
          category={category}
          onClose={close}
          onSelect={(tag) => {
            const fallback = source === 'kg' && tag === 'all' && tags.error ? 'recommend' : undefined
            select(source, tag, fallback)
          }}
        />
      )}
      {providers.error && (
        <div role="alert">
          平台加载失败{' '}
          <button className="text-button" onClick={() => void providers.refetch()}>
            重试
          </button>
        </div>
      )}
      <section className="playlist-section" aria-label={activeName} aria-busy={isFetching}>
        <span role="status" className="sr-only">
          {isPlaceholderData
            ? '正在更新筛选，暂时保留上一批歌单…'
            : isFetching
              ? '正在读取歌单'
              : '已加载 ' + items.length + ' 张歌单'}
        </span>
        {start > 1 && (
          <button className="playlist-more" type="button" onClick={() => select(source, category)}>
            回到第一页
          </button>
        )}
        <QueryState
          pending={providers.isPending || (!!source && result.isPending)}
          fallback={<CollectionGridSkeleton count={24} />}
          error={result.data ? null : result.error}
          retry={result.refetch}
        >
          {items.length ? (
            <CollectionGrid
              items={items}
              linkFor={(item) => '/playlists/' + idPath(item.id) + detailSearch}
            />
          ) : (
            !hasNextPage && (
              <EmptyState
                title={start > 1 ? '这一页没有更多歌单' : '这个分类暂时没有歌单'}
                description={source ? '试试其他分类或平台。' : '暂时没有可用的歌单平台。'}
              />
            )
          )}
        </QueryState>
        {hasNextPage && (
          <button
            type="button"
            className="playlist-more"
            ref={more}
            disabled={isFetching || isPlaceholderData}
            onClick={() => void fetchNextPage({ cancelRefetch: false })}
          >
            {isFetchNextPageError
              ? '加载失败，点击重试'
              : result.isFetchingNextPage
                ? '正在加载…'
                : '加载更多'}
          </button>
        )}
      </section>
    </div>
  )
}
