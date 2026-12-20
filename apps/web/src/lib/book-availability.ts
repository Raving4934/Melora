import { useQueryClient } from '@tanstack/react-query'
import { useCallback, useMemo, useSyncExternalStore } from 'react'
import { bookAlbumUnavailable } from './api'
import type { BookHome } from './types'

function bookQueryId(path: unknown) {
  if (typeof path !== 'string') return
  const match = /^\/audiobooks\/albums\/kw%3A(book_album_[1-9]\d*)\?page=[1-9]\d*$/.exec(path)
  if (match) return 'kw:' + match[1]
}

// 详情与点播共用目录缓存。推荐页只读取已经取得的结果，不按卡片发请求。
export function useUnavailableBookIds() {
  const cache = useQueryClient().getQueryCache()
  const subscribe = useCallback(
    (onChange: () => void) =>
      cache.subscribe(({ query, type }) => {
        if ((type === 'updated' || type === 'removed') && bookQueryId(query.queryKey[0])) onChange()
      }),
    [cache],
  )
  const snapshot = useCallback(() => {
    const latest = new Map<string, { at: number; unavailable: boolean }>()
    for (const { queryKey, state } of cache.findAll({
      predicate: ({ queryKey }) => !!bookQueryId(queryKey[0]),
    })) {
      const id = bookQueryId(queryKey[0])!
      const unavailable = !!bookAlbumUnavailable(state.error)
      const at = unavailable ? state.errorUpdatedAt : state.dataUpdatedAt
      if (at && at > (latest.get(id)?.at ?? 0)) latest.set(id, { at, unavailable })
    }
    return [...latest]
      .filter(([, state]) => state.unavailable)
      .map(([id]) => id)
      .sort()
      .join(',')
  }, [cache])
  const ids = useSyncExternalStore(subscribe, snapshot)
  return useMemo(() => new Set(ids ? ids.split(',') : []), [ids])
}

export function bookSections(home: BookHome | undefined, unavailable: ReadonlySet<string>) {
  return (home?.channels ?? []).flatMap((channel) =>
    channel.sections.flatMap((section) => {
      const items = section.items.filter((item) => !unavailable.has(item.id))
      return items.length === 0
        ? []
        : items.length === section.items.length
          ? [section]
          : [{ ...section, items }]
    }),
  )
}
