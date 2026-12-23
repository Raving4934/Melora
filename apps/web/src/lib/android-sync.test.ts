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
      if (path === '/library/favorites/tracks/kw%3A220%4042') {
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
    locallyAddedIDs: ['kw:220@42'],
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

it('同号歌曲和不同父书章节导入时各自独立，原始编号不变', async () => {
  const songs = [
    { ...chapter, name: '普通歌', isBookChapter: false, albumId: '9' },
    { ...chapter, songmid: 'MUSIC_220' },
    { ...chapter, albumId: '99' },
  ]
  const preview = await previewAndroidImport(
    jsonFile({
      ...original,
      library: {
        ...original.library,
        favorites: songs,
        recents: songs,
        playlists: [{ ...original.library.playlists[0]!, songs }],
      },
    }),
  )
  const ids = ['kw:220', 'kw:220@42', 'kw:220@99']
  expect(preview.tracks.map((t) => t.trackId)).toEqual(ids)
  expect(preview.own[0]?.trackIds).toEqual(ids)
  const rows = mergeRecentEntries([], preview.recents)
  expect(rows.map((e) => e.track.id)).toEqual(['kw:220', 'kw:220', 'kw:220'])
  expect(rows.map((e) => e.track.bookAlbumId)).toEqual([undefined, '42', '99'])
})

it('Web 备份给同号收藏、历史和歌单保留独立安卓编号', async () => {
  const song: Track = { ...track, title: '同号歌曲', bookAlbumId: undefined }
  const mixed = [track, song]
  const history: HistoryEntry[] = mixed.map((entry, index) => ({
    track: entry,
    kind: index === 0 ? 'audiobook' : 'track',
    contextId: index === 0 ? album.id : undefined,
    playedAt: (chapter.playedAt - index * 1000) * 1_000_000,
    playCount: 1,
    completedCount: 0,
    skipCount: 0,
    listenedMs: 0,
  }))
  const bound: UserPlaylist = {
    id: 'local:mixed',
    title: '同号混合',
    providerId: 'local',
    trackCount: 2,
    coverUrl: '',
    description: '',
    tracks: mixed,
    createdAt: '',
    updatedAt: '',
    importSource: { source: 'kw', value: 'https://www.kuwo.cn/playlist_detail/99', id: 'kw:playlist_99' },
    lastSyncedIDs: ['kw:220'],
    locallyAddedIDs: ['kw:220@42'],
  }
  const excluded: UserPlaylist = {
    ...bound,
    id: 'local:excluded',
    trackCount: 1,
    tracks: [track],
    excludedImportedIDs: ['kw:220'],
  }
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) =>
      Response.json(
        url.endsWith('/favorites/tracks')
          ? mixed
          : url.endsWith('/history/entries')
            ? history
            : url.endsWith('/playlists/local%3Amixed')
              ? bound
              : url.endsWith('/playlists/local%3Aexcluded')
                ? excluded
                : url.endsWith('/library/playlists')
                  ? [bound, excluded]
                  : [],
      ),
    ),
  )
  recordSyncedBookProgress(track, album.id, 66, 300)
  const exported = await exportAndroidBackup()
  for (const songs of [exported.library.favorites, exported.library.recents])
    expect(songs.map(({ songmid }) => songmid).sort()).toEqual(['220', 'MUSIC_220'])
  const imported = await previewAndroidImport(jsonFile(exported))
  expect(imported.tracks.map(({ trackId }) => trackId)).toEqual(['kw:220@42', 'kw:220'])
  expect(imported.own[0]).toMatchObject({
    trackIds: ['kw:220@42', 'kw:220'],
    lastSyncedUids: ['kw_220'],
    locallyAddedUids: ['kw_MUSIC_220'],
  })
  expect(imported.own[1]).toMatchObject({
    trackIds: ['kw:220@42'],
    lastSyncedUids: ['kw_220'],
    excludedImportedUids: ['kw_220'],
    locallyAddedUids: ['kw_MUSIC_220'],
  })
  expect(imported.checkpoints).toEqual([
    expect.objectContaining({
      track: expect.objectContaining({ id: 'kw:220', bookAlbumId: '42' }),
      position: 66,
    }),
  ])
  const book = JSON.parse(String(exported.playbackProgress['book:2:kw:42']))
  expect(book.uid).toBe('kw_MUSIC_220')
  expect(imported.skipped).toBe(0)
})

it('不同专辑的同号章节在安卓断点备份中分别恢复', async () => {
  const other = { ...track, bookAlbumId: '99' }
  recordSyncedBookProgress(track, album.id, 61, 300)
  recordSyncedBookProgress(other, 'kw:book_album_99', 74, 300)
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => Response.json([])),
  )
  const exported = await exportAndroidBackup()
  const first = JSON.parse(String(exported.playbackProgress['book:2:kw:42']))
  const second = JSON.parse(String(exported.playbackProgress['book:2:kw:99']))
  expect(first.uid).not.toBe(second.uid)
  const imported = await previewAndroidImport(jsonFile(exported))
  expect(imported.checkpoints).toEqual(
    expect.arrayContaining([
      expect.objectContaining({ contextId: album.id, position: 61 }),
      expect.objectContaining({ contextId: 'kw:book_album_99', position: 74 }),
    ]),
  )
})

it('三条同号记录无法写入两个旧安卓编号时，导出给出明确错误', async () => {
  const song = { ...track, title: '同号歌曲', bookAlbumId: undefined }
  const other = { ...track, title: '其它书的同号章', bookAlbumId: '43' }
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) =>
      Response.json(url.endsWith('/favorites/tracks') ? [song, track, other] : []),
    ),
  )
  await expect(exportAndroidBackup()).rejects.toThrow('安卓备份无法同时保存这些同号曲目')
})
