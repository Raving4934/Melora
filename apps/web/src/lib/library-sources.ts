import { trackKey } from './track-key'
import { queryClient } from './api'
import { CLIENT_DATA_KEYS, currentDataSignal, readClientData, writeClientData } from './data-identity'
import { isAudiobookCollection } from './history-kind'
import type { Collection, HistoryEntry, Track } from './types'

type CollectionSource = { title: string; coverUrl?: string; chart?: boolean }
type LibrarySources = { collections: Map<string, CollectionSource>; chapters: Map<string, string> }

const storageKey = CLIENT_DATA_KEYS.librarySources
const savedLimit = 256 * 1024
const collectionLimit = 180
const chapterLimit = 512
const bookPath = '/audiobooks/albums/'
const historyPath = '/library/history/entries'
const favoriteTracksPath = '/library/favorites/tracks'
const collectionCache =
  /^\/(?:charts|playlists|library\/playlists|library\/favorites\/playlists)(?:\/[^/?]+)?(?:\?|$)/
let historyVersion = 0

function nonEmptyText(value: unknown, max: number) {
  if (typeof value !== 'string') return undefined
  const text = value.trim()
  return text && text.length <= max ? text : undefined
}

function storedSources(): LibrarySources {
  const collections = new Map<string, CollectionSource>()
  const chapters = new Map<string, string>()
  try {
    const raw = readClientData(storageKey)
    if (!raw || raw.length > savedLimit) return { collections, chapters }
    const saved = JSON.parse(raw)
    if (Array.isArray(saved?.collections)) {
      for (const row of saved.collections.slice(-collectionLimit)) {
        if (!Array.isArray(row)) continue
        const id = nonEmptyText(row[0], 200)
        const title = nonEmptyText(row[1]?.title, 400)
        if (id && title)
          collections.set(id, {
            title,
            coverUrl: nonEmptyText(row[1].coverUrl, 1400),
            chart: row[1].chart === true || undefined,
          })
      }
    }
    if (Array.isArray(saved?.chapters)) {
      for (const row of saved.chapters.slice(-chapterLimit)) {
        if (!Array.isArray(row)) continue
        const id = nonEmptyText(row[0], 200)
        const albumId = nonEmptyText(row[1], 200)
        if (id && albumId && isAudiobookCollection(albumId)) chapters.set(id, albumId)
      }
    }
  } catch {
    // 浏览器禁用存储时，仍可从本次查询和播放记录判断归属。
  }
  // 旧收藏只按 RID 保存归属。服务端返回已核实的章节后，把旧关联转给对应章节，
  // 以免同号歌曲也被归入听书。下次写入（含取消收藏）会一并持久化。
  const favorites = queryClient.getQueryData<Track[]>([favoriteTracksPath])
  if (chapters.size && Array.isArray(favorites)) {
    for (const track of favorites) {
      if (!track?.bookAlbumId) continue
      const albumId = chapters.get(track.id)
      const key = trackKey(track)
      if (albumId && key !== track.id && trackKey({ id: track.id, bookAlbumId: albumId }) === key) {
        chapters.delete(track.id)
        chapters.set(key, albumId)
      }
    }
  }
  return { collections, chapters }
}

function storeSources(sources: LibrarySources) {
  const collections = [...sources.collections].slice(-collectionLimit)
  const chapters = [...sources.chapters].slice(-chapterLimit)
  let snapshot = JSON.stringify({ collections, chapters })
  // 优先保留收藏的章节归属，再保留最近的集合摘要。
  while (snapshot.length > savedLimit) {
    if (collections.length) collections.shift()
    else chapters.shift()
    snapshot = JSON.stringify({ collections, chapters })
  }
  writeClientData(storageKey, snapshot)
}

/** 只读现有数据，首页及各分类不会逐个集合补发详情请求。 */
export function librarySources(): LibrarySources {
  const result = storedSources()
  const history =
    queryClient.getQueryData<HistoryEntry[]>([historyPath]) ??
    queryClient.getQueryData<HistoryEntry[]>([historyPath + '?kind=audiobook'])
  if (Array.isArray(history)) {
    for (const entry of history) {
      if (entry?.kind !== 'audiobook') continue
      const id = nonEmptyText(trackKey(entry.track), 200)
      const albumId = nonEmptyText(entry.contextId, 200)
      if (id && albumId && isAudiobookCollection(albumId) && !result.chapters.has(id))
        result.chapters.set(id, albumId)
    }
  }
  const cached = queryClient.getQueriesData<Collection | Collection[] | { items?: Collection[] }>({
    predicate: ({ queryKey: [path] }) =>
      typeof path === 'string' && (path.startsWith(bookPath) || collectionCache.test(path)),
  })
  for (const [[path], data] of cached) {
    if (!data || typeof data !== 'object' || typeof path !== 'string') continue
    const rows = Array.isArray(data)
      ? data
      : 'items' in data && Array.isArray(data.items)
        ? data.items
        : [data]
    for (const collection of rows) {
      if (!collection || typeof collection !== 'object' || !('id' in collection)) continue
      const id = nonEmptyText(collection.id, 200)
      const title = nonEmptyText(collection.title, 400)
      if (!id || !title) continue
      const previous = result.collections.get(id)
      result.collections.set(id, {
        title,
        coverUrl: nonEmptyText(collection.coverUrl, 1400) || previous?.coverUrl,
        chart: path.startsWith('/charts') || previous?.chart,
      })
      if (path.startsWith(bookPath) && isAudiobookCollection(id) && Array.isArray(collection.tracks)) {
        for (const track of collection.tracks) {
          const trackId = nonEmptyText(trackKey(track), 200)
          if (trackId && !result.chapters.has(trackId)) result.chapters.set(trackId, id)
        }
      }
    }
  }
  return result
}

/** 由正在播放的曲目提供集合信息，等服务端确认该次播放记录后保存。 */
export function prepareRecentSource(
  contextId: string,
  track: Pick<Track, 'album' | 'coverUrl'>,
  directoryTitle?: string,
): (() => void) | undefined {
  const cached = librarySources().collections.get(contextId)
  const title = nonEmptyText(
    directoryTitle || cached?.title || (isAudiobookCollection(contextId) ? track.album : undefined),
    400,
  )
  if (!title) return
  const coverUrl = nonEmptyText(cached?.coverUrl || track.coverUrl, 1400)
  const chart = cached?.chart
  const owner = currentDataSignal()
  const version = historyVersion
  return () => {
    if (owner.aborted || historyVersion !== version) return
    const saved = storedSources()
    const previous = saved.collections.get(contextId)
    if (previous?.title === title && previous.coverUrl === coverUrl && previous.chart === chart) return
    saved.collections.delete(contextId)
    saved.collections.set(contextId, { title, coverUrl, chart })
    storeSources(saved)
  }
}

/** 记录收藏时真实的听书归属，取消收藏即删除这条持久化关联。 */
export function prepareFavoriteChapter(trackId: string, selected: boolean, activeAlbumId?: string) {
  const albumId = selected
    ? ((activeAlbumId && isAudiobookCollection(activeAlbumId) ? activeAlbumId : undefined) ??
      librarySources().chapters.get(trackId))
    : undefined
  if (selected && !albumId) return
  const owner = currentDataSignal()
  return () => {
    if (owner.aborted) return
    const saved = storedSources()
    if (albumId) {
      if (saved.chapters.get(trackId) === albumId) return
      saved.chapters.delete(trackId)
      saved.chapters.set(trackId, albumId)
    } else if (!saved.chapters.delete(trackId)) return
    storeSources(saved)
  }
}

export function clearRecentSources() {
  historyVersion++
  const saved = storedSources()
  const favorites = queryClient.getQueryData<Track[]>([favoriteTracksPath])
  if (Array.isArray(favorites)) {
    const knownChapters = librarySources().chapters
    saved.chapters.clear()
    for (const track of favorites) {
      const id = nonEmptyText(trackKey(track), 200)
      if (!id) continue
      const albumId = knownChapters.get(id)
      if (albumId) saved.chapters.set(id, albumId)
    }
  }
  saved.collections.clear()
  storeSources(saved)
}
