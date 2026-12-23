import { trackKey } from './track-key'
import { idPath } from './api'
import { historyMillis } from './android-sync-records'
import { recommendations } from './discovery'
import { isAudiobookCollection } from './history-kind'
import type { librarySources } from './library-sources'
import type { Collection, HistoryEntry, Track } from './types'

type Sources = ReturnType<typeof librarySources>

export interface RecentCollection {
  id: string
  title: string
  subtitle: string
  coverUrl: string
  to: string
  book: boolean
}

export function needsChartIndex(id?: string) {
  return !!id && (/^\w+:chart[_:]/.test(id) || /^wy:\d+$/.test(id))
}

function recentCollection(id: string, track: Track, sources: Sources, provider: string): RecentCollection {
  const key = idPath(id)
  const cached = sources.collections.get(id)
  const book = isAudiobookCollection(id)
  const chart = cached?.chart || /^\w+:chart[_:]/.test(id)
  const local = id.startsWith('local:')
  let label = book ? '听书' : chart ? '榜单' : local ? '自建歌单' : '歌单'
  let title = cached?.title || (book ? track.album : '')
  let to =
    (book ? '/audiobooks/albums/' : chart ? '/charts/' : local ? '/library/playlists/' : '/playlists/') + key
  if (id === recommendations.daily.id || id === recommendations.guess.id) {
    const kind = id === recommendations.daily.id ? 'daily' : 'guess'
    title = recommendations[kind].title
    label = '推荐'
    to = '/discover/' + kind
  } else if (id.startsWith('new-tracks-')) {
    title = '新歌推荐'
    label = '推荐'
    to = '/discover/new-tracks'
  } else if (id.startsWith('album:') || id.startsWith('artist:')) {
    const album = id.startsWith('album:')
    title ||= album ? track.album : track.artist
    label = album ? '专辑' : '歌手'
    to = '/search?' + new URLSearchParams({ q: title, type: 'track', source: track.providerId })
  }
  // 早期记录只有来源 ID 和曲目。不要拿曲名冒充歌单名，也不要逐个拉取详情。
  return {
    id,
    to,
    book,
    title: title || provider + label,
    subtitle: title
      ? local || label === '推荐'
        ? label
        : label + ' · ' + provider
      : '上次播放 · ' + track.title,
    coverUrl: (chart ? track.coverUrl : cached?.coverUrl) || track.coverUrl || cached?.coverUrl || '',
  }
}

export function groupHistory(
  entries: HistoryEntry[],
  sources: Sources,
  names: Map<string, string>,
  imported: (RecentCollection & { playedAt: number })[] = [],
) {
  const collections: RecentCollection[] = []
  const times = new Map<string, number>()
  const songs: Track[] = []
  const programs: Track[] = []
  const seen = new Set<string>()
  const seenChapters = new Set<string>()
  const chapters = new Map(sources.chapters)
  for (const { track, contextId, kind, playedAt } of entries) {
    const key = trackKey(track)
    const bookId = isAudiobookCollection(contextId)
      ? contextId
      : track.bookAlbumId
        ? 'kw:book_album_' + track.bookAlbumId
        : chapters.get(key)
    if (bookId || kind === 'audiobook') {
      if (bookId) chapters.set(key, bookId)
      if (!seenChapters.has(key)) programs.push(track)
      seenChapters.add(key)
    } else songs.push(track)

    const id = contextId || bookId
    if (!id || seen.has(id)) continue
    seen.add(id)
    times.set(id, historyMillis(playedAt))
    const provider = id.replace(/^(album|artist):/, '').split(':')[0]!
    collections.push(recentCollection(id, track, sources, names.get(provider) || provider.toUpperCase()))
  }
  if (imported.length) {
    const merged = new Map(collections.map((item) => [item.id, item]))
    for (const item of imported) {
      if (!merged.has(item.id) || item.playedAt > (times.get(item.id) ?? 0)) {
        merged.set(item.id, item)
        times.set(item.id, item.playedAt)
      }
    }
    collections.splice(
      0,
      collections.length,
      ...[...merged.values()].sort((a, b) => times.get(b.id)! - times.get(a.id)!),
    )
  }
  const books = collections.filter((item) => item.book)
  const music = collections.filter((item) => !item.book)
  const total = collections.length + songs.length + programs.length
  return { collections, books, music, songs, programs, chapters, total }
}

export type RecentGroups = ReturnType<typeof groupHistory>

export function groupFavorites(tracks: Track[], saved: Collection[], chapters: Map<string, string>) {
  const isChapter = (track: Track) => !!track.bookAlbumId || chapters.has(trackKey(track))
  return {
    songs: tracks.filter((track) => !isChapter(track)),
    programs: tracks.filter(isChapter),
    playlists: saved.filter((item) => !isAudiobookCollection(item.id)),
    books: saved.filter((item) => isAudiobookCollection(item.id)),
  }
}
