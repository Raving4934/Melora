import { useInfiniteQuery } from '@tanstack/react-query'
import { ChevronLeft } from 'lucide-react'
import { Link } from 'react-router'
import { CollectionGrid, QueryState } from '../components/UI'
import { CollectionGridSkeleton } from '../components/ListSkeleton'
import { api, catalogHasMore } from '../lib/api'
import type { Collection } from '../lib/types'

import './MillionPlaylists.css'

const minimumPlays = 1_000_000
const lastCatalogPage = 6
type PlaylistCursor = { page: number; seenIds: string[] }
const start: PlaylistCursor = { page: 1, seenIds: [] }

async function loadMillionPlaylists(cursor: PlaylistCursor, signal: AbortSignal) {
  const seen = new Set(cursor.seenIds)
  let page = cursor.page

  // 聚合目录可能有整页播放量未知或与上一页重叠。继续取下一页直到新增数据或到达末页。
  for (;;) {
    const path = `/playlists?category=all&source=all&page=${page}`
    const catalog = await api<Collection[]>(path, { signal })
    const items = catalog.filter(({ id, playCount }) => {
      if (!id || seen.has(id) || !Number.isFinite(playCount) || (playCount ?? 0) < minimumPlays) return false
      seen.add(id)
      return true
    })
    const hasMore = catalogHasMore(path)
    const nextPage = page < lastCatalogPage && (hasMore ?? catalog.length > 0) ? page + 1 : undefined
    if (items.length || !nextPage) return { items, nextPage }
    page = nextPage
  }
}

export function MillionPlaylistsPage() {
  const result = useInfiniteQuery({
    queryKey: ['/playlists', 'million'],
    initialPageParam: start,
    queryFn: ({ pageParam, signal }) => loadMillionPlaylists(pageParam, signal),
    getNextPageParam: (page, pages) =>
      page.nextPage === undefined
        ? undefined
        : { page: page.nextPage, seenIds: pages.flatMap((item) => item.items.map(({ id }) => id)) },
  })
  const items = result.data?.pages.flatMap((page) => page.items) ?? []

  return (
    <div className="discover-playlists million-playlists">
      <header className="million-heading">
        <Link className="million-back" to="/discover" aria-label="返回发现">
          <ChevronLeft size={20} aria-hidden="true" />
        </Link>
        <h1>百万热播</h1>
      </header>
      <QueryState
        pending={result.isPending}
        fallback={<CollectionGridSkeleton count={12} />}
        error={result.data ? null : result.error}
        retry={result.refetch}
        empty={items.length === 0}
        emptyTitle="暂时没有百万热播歌单"
        emptyDescription="这里展示播放量达到 100 万的歌单。"
      >
        <CollectionGrid items={items} />
        {result.hasNextPage && (
          <div className="million-more">
            {result.isFetchNextPageError && <p role="alert">加载下一页失败，已保留当前歌单。</p>}
            <button
              type="button"
              className="button secondary"
              disabled={result.isFetching}
              onClick={() => void result.fetchNextPage({ cancelRefetch: false })}
            >
              {result.isFetchingNextPage
                ? '正在加载…'
                : result.isFetchNextPageError
                  ? '重试加载更多'
                  : '加载更多'}
            </button>
          </div>
        )}
      </QueryState>
    </div>
  )
}
