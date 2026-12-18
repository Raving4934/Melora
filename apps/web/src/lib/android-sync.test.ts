import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  encodeAndroidBackup,
  exportAndroidBackup,
  importAndroidBackup,
  previewAndroidImport,
} from './android-sync'
import { mergeRecentEntries, readBackupRecords } from './android-sync-records'
import { readSyncedBookProgress, recordSyncedBookProgress } from './android-sync-progress'
import type { Collection, HistoryEntry, Track, UserPlaylist } from './types'

afterEach(() => {
  localStorage.clear()
  vi.unstubAllGlobals()
})

const chapter = {
  source: 'kw',
  songmid: '220',
  name: '第一回',
  singer: '演播员',
  albumName: '测试故事',
  albumId: '42',
  img: '',
  interval: '05:00',
  isBookChapter: true,
  playedAt: 1_710_000_000_000,
}
const track = {
  id: 'kw:220',
  providerId: 'kw',
  title: '第一回',
  artist: '演播员',
  album: '测试故事',
  bookAlbumId: '42',
  duration: 300,
  coverUrl: '',
  qualities: [],
  canDownload: false,
} satisfies Track
const album: Collection = {
  id: 'kw:book_album_42',
  providerId: 'kw',
  title: '测试故事',
  description: '',
  coverUrl: '',
  trackCount: 1,
  category: '',
}
const original = {
  version: 1,
  library: {
    favorites: [chapter],
    favoritePlaylists: [{ source: 'kw', id: 'book_album_42', name: '测试故事' }],
    favoriteArtists: [{ source: 'kw', name: '演播员' }],
    playlists: [{ id: 'fixture-playlist', name: '周末清单', songs: [chapter] }],
    recents: [chapter],
    recentContainers: [
      { source: 'kw', kind: 'book', id: 'book_album_42', name: '测试故事', updatedAt: 1_710_000_000_000 },
    ],
  },
  playbackProgress: {
    'book:2:kw:42': JSON.stringify({ uid: 'kw_220', raw: chapter }),
    'updated:book:2:kw:42': 1_710_000_000_000,
    'duration:kw_220': 300000,
    kw_220: 37500,
  },
}

function jsonFile(value: unknown) {
  const bytes = new TextEncoder().encode(JSON.stringify(value))
  return { size: bytes.length, arrayBuffer: async () => bytes.buffer }
}

describe('备份导入与导出', () => {
  it('目录限流后暂停批量写入并保留本地已合并资料', async () => {
    const request = vi.fn(async (_url: string, init: RequestInit) =>
      init.method === 'POST'
        ? Response.json(
            { error: { code: 'catalog_rate_limited', message: '目录请求频率受限' } },
            {
              status: 429,
              headers: { 'Retry-After': '60' },
            },
          )
        : Response.json([]),
    )
    vi.stubGlobal('fetch', request)
    const preview = await previewAndroidImport(jsonFile(original))
    const report = await importAndroidBackup(preview)
    expect(report.stopped).toBe(true)
    expect(report.errors).toHaveLength(1)
    expect(request.mock.calls.filter(([, init]) => init.method === 'POST')).toHaveLength(1)
    expect(readBackupRecords().recents).toHaveLength(1)
    expect(readSyncedBookProgress(track.id, album.id)).toBe(37.5)
  })

  it('合并收藏、自建歌单、最近播放和断点，重复导入不重写已有条目', async () => {
    let favorites: Track[] = []
    let collections: Collection[] = []
    let playlist: UserPlaylist | undefined
    const request = vi.fn(async (url: string, init: RequestInit) => {
      const path = url.slice(url.indexOf('/library/'))
      if (path === '/library/favorites/tracks') return Response.json(favorites)
      if (path === '/library/favorites/playlists') return Response.json(collections)
      if (path === '/library/history/entries') return Response.json([])
      if (path === '/library/favorites/tracks/kw%3A220') {
        favorites = [track]
        return Response.json({ ok: true })
      }
      if (path === '/library/favorites/playlists/kw%3Abook_album_42') {
        collections = [album]
        return Response.json({ ok: true })
      }
      if (path === '/library/playlists' && init.method === 'POST') {
        playlist = {
          id: 'local:fixture',
          providerId: 'local',
          title: '周末清单',
          coverUrl: '',
          description: '',
          trackCount: 0,
          tracks: [],
          createdAt: '',
          updatedAt: '',
        }
        return Response.json(playlist)
      }
      if (path === '/library/playlists') return Response.json(playlist ? [playlist] : [])
      if (path === '/library/playlists/local%3Afixture') return Response.json(playlist)
      if (path === '/library/playlists/local%3Afixture/tracks' && playlist) {
        playlist = { ...playlist, tracks: [track], trackCount: 1 }
        return Response.json(playlist)
      }
      throw new Error('unexpected ' + path)
    })
    vi.stubGlobal('fetch', request)
    const preview = await previewAndroidImport(jsonFile(original))
    expect(request).not.toHaveBeenCalled()
    expect(preview.skipped).toBe(0)
    expect(await importAndroidBackup(preview)).toEqual({ added: 8, errors: [], stopped: false })
    expect(readSyncedBookProgress(track.id, album.id)).toBe(37.5)
    expect(readBackupRecords().recents[0]?.playedAt).toBe(chapter.playedAt)
    request.mockClear()
    expect(await importAndroidBackup(preview)).toEqual({ added: 0, errors: [], stopped: false })
    expect(request.mock.calls.every(([, init]) => !init.method || init.method === 'GET')).toBe(true)
    const exported = JSON.parse(encodeAndroidBackup(await exportAndroidBackup()))
    expect(exported.library.favorites[0]).toMatchObject({ isBookChapter: true, albumId: '42' })
    expect(exported.library.playlists[0]).toMatchObject({ id: 'fixture-playlist', name: '周末清单' })
    expect(exported.library.favoriteAlbums).toBeUndefined()
    expect(exported.playbackProgress.kw_220).toBe(37500)
    expect(exported.library.recents[0].playedAt).toBe(chapter.playedAt)
  })

  it('保留较新的历史时间与同条服务端统计，断点按专辑隔离', async () => {
    const old: HistoryEntry = {
      track,
      playedAt: (chapter.playedAt - 9000) * 1_000_000,
      kind: 'audiobook',
      contextId: album.id,
      playCount: 4,
      completedCount: 1,
      skipCount: 0,
      listenedMs: 2000,
    }
    expect(mergeRecentEntries([old], [chapter, { ...chapter, playedAt: 1 }])).toEqual([
      { ...old, playedAt: chapter.playedAt },
    ])
    recordSyncedBookProgress(track, album.id, 160, 300)
    recordSyncedBookProgress(track, 'kw:book_album_99', 15, 300)
    expect(readSyncedBookProgress(track.id, album.id)).toBe(160)
    expect(readSyncedBookProgress(track.id, 'kw:book_album_99')).toBe(15)
    recordSyncedBookProgress(track, album.id, 300, 300, true)
    expect(readSyncedBookProgress(track.id, album.id)).toBe(0)
  })
})

it('在线歌单备份往返保留来源及已移除的歌曲，恢复时整单入库', async () => {
  const binding = {
    importSource: { source: 'wy', value: 'https://music.163.com/playlist?id=999' },
    lastSyncedUids: ['wy_1', 'wy_2'],
    excludedImportedUids: ['wy_2'],
    locallyAddedUids: ['kw_220'],
  }
  const input = {
    id: 'android-playlist',
    name: '云端歌单',
    description: '我的说明',
    ...binding,
    songs: [
      { source: 'wy', songmid: '1', name: '原歌单曲目' },
      { ...chapter, playedAt: undefined },
    ],
  }
  const preview = await previewAndroidImport(jsonFile({ version: 1, library: { playlists: [input] } }))
  const saved: UserPlaylist = {
    id: 'local:list',
    title: input.name,
    providerId: 'local',
    trackCount: 2,
    coverUrl: '',
    description: input.description,
    tracks: [{ ...track, id: 'wy:1', providerId: 'wy', title: '原歌单曲目', bookAlbumId: undefined }, track],
    createdAt: '',
    updatedAt: '',
    importSource: { ...binding.importSource, id: 'wy:999' },
    lastSyncedIDs: ['wy:1', 'wy:2'],
    excludedImportedIDs: ['wy:2'],
    locallyAddedIDs: ['kw:220'],
  }
  const writes: unknown[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init: RequestInit) => {
      const path = url.slice(url.indexOf('/library/'))
      if (path === '/library/playlist-import/restore') {
        writes.push(JSON.parse(String(init.body)))
        return Response.json(saved)
      }
      if (init.method === 'POST') throw new Error('unexpected mutation')
      if (path === '/library/playlists' && writes.length) return Response.json([saved])
      if (path === '/library/playlists/local%3Alist') return Response.json(saved)
      return Response.json([])
    }),
  )
  const result = await importAndroidBackup(preview)
  expect(result.errors).toEqual([])
  expect(writes).toEqual([expect.objectContaining(binding)])
  const exported = await exportAndroidBackup()
  expect(exported.library.playlists[0]).toMatchObject({ ...binding, id: input.id })
  expect(exported.library.playlists[0]!.importSource).not.toHaveProperty('id')
})
