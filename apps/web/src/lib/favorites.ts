import { trackKey } from './track-key'
import { idPath, invalidate, queryClient, send } from './api'
import { currentDataSignal } from './data-identity'
import { prepareFavoriteChapter } from './library-sources'
import type { Collection, LibrarySummary, Track } from './types'
import { usePlayer } from '../stores/player'

/** 写入确认后更新已知列表，后台刷新失败不能把按钮退回旧状态。 */
export async function setFavorite(kind: 'tracks' | 'playlists', item: Track | Collection, selected: boolean) {
  return saveFavorites(kind, [item], selected)
}

export async function saveFavorites(
  kind: 'tracks' | 'playlists',
  items: (Track | Collection)[],
  selected: boolean,
  bookId?: string,
) {
  const path = `/library/favorites/${kind}`
  const filter = { queryKey: [path], exact: true }
  const cache = queryClient.getQueryCache()
  let owner = cache.find(filter)
  const signal = currentDataSignal()
  const isCurrent = () => {
    if (signal.aborted) return false
    // 列表可能在批量写入期间首次打开。认领第一次出现的查询，之后仍拒绝被替换的缓存。
    const current = cache.find(filter)
    owner ??= current
    return current === owner
  }
  const { collectionId, trackIds } = usePlayer.getState()
  const saved: (Track | Collection)[] = []
  let failure: unknown
  for (const item of items) {
    const key = trackKey(item)
    const saveChapter =
      kind === 'tracks'
        ? prepareFavoriteChapter(
            key,
            selected,
            bookId ?? (trackIds.includes(key) ? (collectionId ?? undefined) : undefined),
          )
        : undefined
    try {
      await send(`${path}/${idPath(key)}`, selected ? 'POST' : 'DELETE', undefined, signal)
    } catch (error) {
      if (!isCurrent()) return false
      if (!saved.length) throw error
      failure = error
      break
    }
    if (!isCurrent()) return false
    saveChapter?.()
    saved.push(item)
  }
  await queryClient.cancelQueries(filter)
  if (!isCurrent()) return false
  const ids = new Set(saved.map(trackKey))
  let count: number | undefined
  queryClient.setQueryData<(Track | Collection)[]>([path], (current) => {
    if (!current) return current
    const existing = new Set(current.map(trackKey))
    const additions = saved
      .filter((item) => !existing.has(trackKey(item)))
      .map((item) => (kind === 'playlists' ? { ...item, tracks: undefined, nextOffset: undefined } : item))
    const next = selected
      ? [...additions.reverse(), ...current]
      : current.filter((entry) => !ids.has(trackKey(entry)))
    count = next.length
    return next
  })
  if (count !== undefined) {
    const field = kind === 'tracks' ? 'favoriteTracks' : 'favoritePlaylists'
    queryClient.setQueryData<LibrarySummary>(['/library/summary'], (current) =>
      current ? { ...current, [field]: count } : current,
    )
  }
  await Promise.all([invalidate(path), invalidate('/library/summary')])
  if (failure && isCurrent())
    throw new Error(
      `${selected ? '已收藏' : '已取消收藏'} ${saved.length}/${items.length} 项，${failure instanceof Error ? failure.message : '请重试'}`,
    )
  return isCurrent()
}
