import { afterEach, expect, it, vi } from 'vitest'
import { mergeAndroidExport } from './android-merge-export'
import { encodeAndroidBackup, exportAndroidBackup, previewAndroidImport } from './android-sync'
import { parseAndroidData, parseAndroidSong, toWebTrack } from './android-sync-format'

import { recordSyncedBookProgress } from './android-sync-progress'
afterEach(() => {
  localStorage.clear()
  vi.unstubAllGlobals()
})
const file = (data: unknown) => {
  const bytes = new TextEncoder().encode(JSON.stringify(data))
  return { size: bytes.length, arrayBuffer: async () => bytes.buffer }
}
const song = { source: 'kw', songmid: '123', name: '标题' }
const extra = { source: 'local', songmid: '456', name: '本地曲目', extra: '手机字段' }
const chapter = { ...song, isBookChapter: true, albumId: '99' }
const pointer = JSON.stringify({ uid: 'kw_123', raw: chapter })
const web = parseAndroidData({
  library: {
    favorites: [song],
    playlists: [{ id: 'local:1', name: '歌单', songs: [song] }],
    recents: [{ ...song, playedAt: 100 }],
  },
  playbackProgress: {
    'book:2:kw:99': pointer,
    'updated:book:2:kw:99': 40,
    'kind:kw_123': 2,
    kw_123: 21000,
    'duration:kw_123': 72000,
  },
})
it('合并导出保留手机字段、同名歌单及原进度，排除音源和无变化的分类', async () => {
  const original = {
    library: {
      favorites: [extra, song],
      favoriteArtists: [{ name: '只在安卓' }],
      historyClearedAt: 50,
      recents: [{ ...extra, playedAt: 80 }],
      playlists: [{ id: 'android', name: '歌单', songs: [extra], sync: 'keep' }],
    },
    playbackProgress: { 'kind:kw_123': 1, kw_123: 3800, 'music:kw_456': 47000 },
    settings: { one: true },
    scripts: [{}],
  }
  const merged = JSON.parse(encodeAndroidBackup(await mergeAndroidExport(file(original), async () => web)))
  expect(merged.settings).toBeUndefined()
  expect(merged.scripts).toBeUndefined()
  expect(merged.library.favoriteArtists).toBeUndefined()
  expect(merged.library.favorites).toEqual([extra, song])
  expect(merged.library.playlists).toHaveLength(1)
  expect(merged.library.playlists[0]).toMatchObject({ id: 'android', sync: 'keep', songs: [extra, song] })
  expect(merged.library.recents.map((row: typeof song) => row.songmid)).toEqual(['123', '456'])
  expect(merged.library.historyClearedAt).toBe(50)
  expect(merged.playbackProgress).toMatchObject({
    'kind:kw_123': 1,
    'chapter:kw_123': 21000,
    kw_123: 3800,
    'music:kw_456': 47000,
  })
})
it('安卓同章进度更新时保留手机进度，已清空的旧历史不回流', async () => {
  const mobile = {
    library: { historyClearedAt: 200 },
    playbackProgress: { ...web.playbackProgress, 'updated:book:2:kw:99': 60, kw_123: 30000 },
  }
  const merged = await mergeAndroidExport(file(mobile), async () => web)
  expect(merged.playbackProgress.kw_123).toBe(30000)
  expect(merged.library.recents).toHaveLength(0)
})
it('不接受无关文件作为合并依据', async () => {
  await expect(mergeAndroidExport(file({ settings: {} }), async () => web)).rejects.toThrow('安卓备份')
})
it('旧版安卓歌单数字编号和平台前缀视为同一收藏', async () => {
  const row = { id: '921', source: 'kw', name: '歌单' }
  const mobile = { library: { favoritePlaylists: [row] } }
  const backup = parseAndroidData({ library: { favoritePlaylists: [{ ...row, id: 'digest-8__921' }] } })
  const merged = await mergeAndroidExport(file(mobile), async () => backup)
  expect(merged.library.favoritePlaylists).toEqual([row])
})

function exportWithMobile(mobile: unknown, rows: Array<typeof song & { albumId?: string }>) {
  const tracks = rows.map((row) => toWebTrack(parseAndroidSong(row))!)
  const list = { id: 'fixture', title: '离线歌单', tracks }
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      if (url.endsWith('/favorites/tracks')) return Response.json(tracks)
      if (url.endsWith('/history/entries'))
        return Response.json(
          tracks.map((track) => ({
            track,
            kind: track.bookAlbumId ? 'audiobook' : 'track',
            playedAt: 100,
            contextId: track.bookAlbumId ? 'kw:book_album_' + track.bookAlbumId : undefined,
          })),
        )
      if (url.endsWith('/library/playlists')) return Response.json([list])
      if (url.endsWith('/library/playlists/fixture')) return Response.json(list)
      return Response.json([])
    }),
  )
  return mergeAndroidExport(file(mobile), (uidFor) => exportAndroidBackup(undefined, uidFor))
}

it.each([
  ['11', '22'],
  ['22', '11'],
])('手机书 %s 和网页书 %s 的同号章独立导出与恢复', async (first, second) => {
  const a = { ...chapter, songmid: 123, albumId: first, extra: '保留' }
  const b = { ...chapter, albumId: second }
  const incoming = {
    library: {
      favorites: [a],
      recents: [{ ...a, playedAt: 90 }],
      playlists: [{ id: 'fixture', name: '离线歌单', songs: [a] }],
    },
    playbackProgress: {
      ['book:2:kw:' + first]: JSON.stringify({ uid: 'kw_123', raw: a }),
      ['updated:book:2:kw:' + first]: 90,
      'kind:kw_123': 2,
      kw_123: 21000,
      'duration:kw_123': 600000,
    },
  }
  recordSyncedBookProgress(toWebTrack(parseAndroidSong(b))!, 'kw:book_album_' + second, 42, 600)
  const result = JSON.parse(encodeAndroidBackup(await exportWithMobile(incoming, [b])))
  expect(result.library.favorites[0]).toEqual(a)
  expect(result.library.favorites[1].songmid).toBe('MUSIC_123')
  const preview = await previewAndroidImport(file(result))
  const keys = ['kw:123@' + first, 'kw:123@' + second]
  expect(preview.tracks.map((t) => t.trackId)).toEqual(keys)
  expect(preview.own[0].trackIds).toEqual(keys)
  expect(preview.recents.map((t) => t.albumId)).toEqual([second, first])
  expect(Object.fromEntries(preview.checkpoints.map((t) => [t.contextId, t.position]))).toEqual({
    ['kw:book_album_' + first]: 21,
    ['kw:book_album_' + second]: 42,
  })
})

it('跨类别占位保留歌单中已排除的同号歌，支持同歌别名并阻止第三个实体', async () => {
  const binding = {
    id: 'fixture',
    name: '离线歌单',
    songs: [],
    importSource: { source: 'kw', value: '99' },
    lastSyncedUids: ['kw_123'],
    excludedImportedUids: ['kw_123'],
  }
  const phone = { library: { playlists: [binding] } }
  const first = await exportWithMobile(phone, [chapter])
  expect(first.library.favorites[0].songmid).toBe('MUSIC_123')
  expect(first.library.playlists[0]).toMatchObject({
    ...binding,
    songs: [expect.objectContaining({ songmid: 'MUSIC_123' })],
  })
  const mobile = { library: { favorites: [{ ...song, songmid: 'MUSIC_123' }] } }
  expect((await exportWithMobile(mobile, [song])).library.favorites).toHaveLength(1)
  await expect(exportWithMobile(mobile, [chapter, { ...chapter, albumId: '100' }])).rejects.toThrow(
    '同号曲目',
  )
})

it.each([
  { progress: { kw_123: 54000 }, position: 54, completed: false },
  { progress: { 'kind:kw_123': 2, 'completed:kw_123': true }, position: 0, completed: true },
  { progress: { 'kind:kw_123': 2 }, position: 0, completed: false },
  { progress: { 'kind:kw_123': 1, kw_123: 9000, 'chapter:kw_123': 21000 }, position: 21, completed: false },
])('新版安卓和旧版无 kind 记录保留较新的整组进度 $progress', async ({ progress, position, completed }) => {
  const mobile = {
    playbackProgress: {
      'book:2:kw:99': pointer,
      'updated:book:2:kw:99': 60,
      'duration:kw_123': 72000,
      ...progress,
    },
  }
  const merged = await mergeAndroidExport(file(mobile), async () => web)
  const result = await previewAndroidImport(file(JSON.parse(encodeAndroidBackup(merged))))
  expect(result.checkpoints[0]).toMatchObject({ position, completed, updatedAt: 60 })
  expect(merged.playbackProgress).toEqual(mobile.playbackProgress)
})

it('网页端更新较新时，重新开始清掉旧完成标记，同号歌曲仍在原位', async () => {
  const mobile = {
    playbackProgress: {
      'book:2:kw:99': pointer,
      'updated:book:2:kw:99': 20,
      'kind:kw_123': 1,
      kw_123: 9000,
      'duration:kw_123': 240000,
      'completed:kw_123': true,
    },
  }
  const updated = await mergeAndroidExport(file(mobile), async () => ({
    ...web,
    playbackProgress: { ...web.playbackProgress, kw_123: 0 },
  }))
  expect(updated.playbackProgress).toMatchObject({
    'kind:kw_123': 1,
    kw_123: 9000,
    'duration:kw_123': 240000,
    'chapter:kw_123': 0,
    'duration:chapter:kw_123': 72000,
  })
  expect(updated.playbackProgress['completed:kw_123']).toBeUndefined()
})

it('跨端换章保留旧进度归属，再合并同号另一书时不覆盖；回到原章清掉旧标记', async () => {
  const phone = {
    playbackProgress: {
      'book:2:kw:99': pointer,
      'updated:book:2:kw:99': 20,
      'kind:kw_123': 1,
      kw_123: 9000,
      'duration:kw_123': 240000,
      'chapter:kw_123': 21000,
      'duration:chapter:kw_123': 600000,
    },
  }
  const next = { ...chapter, songmid: '124' }
  const record = (song: typeof chapter, position: number) =>
    recordSyncedBookProgress(
      toWebTrack(parseAndroidSong(song))!,
      'kw:book_album_' + song.albumId,
      position,
      600,
    )
  record(next, 36)
  const first = await exportWithMobile(phone, [next])
  const owner = 'chapter:owner:kw:99:kw_123'
  expect(first.playbackProgress[owner]).toBe(1)
  const another = { ...chapter, albumId: '11' }
  record(another, 42)
  const second = await exportWithMobile(first, [another])
  expect(second.playbackProgress).toMatchObject({
    [owner]: 1,
    'chapter:kw_123': 21000,
    'kind:kw_123': 1,
    kw_123: 9000,
    'duration:kw_123': 240000,
    kw_MUSIC_123: 42000,
  })
  record(chapter, 54)
  const third = await exportWithMobile(second, [chapter, another])
  expect(third.playbackProgress[owner]).toBeUndefined()
  expect(third.playbackProgress).toMatchObject({
    'chapter:kw_123': 54000,
    'kind:kw_123': 1,
    kw_123: 9000,
    'duration:kw_123': 240000,
    kw_MUSIC_123: 42000,
  })
  const oldUid = JSON.parse(String(first.playbackProgress['book:2:kw:99'])).uid
  expect(third.playbackProgress['chapter:owner:kw:99:' + oldUid]).toBe(1)
})

it('旧章有归属且已完成，错误书号的行不能继承进度，当前指针优先于过期标记', async () => {
  const other = { ...chapter, albumId: '11' }
  const phone = {
    library: { favorites: [other] },
    playbackProgress: { 'kind:kw_123': 2, 'chapter:owner:kw:99:kw_123': 1, 'completed:kw_123': true },
  }
  expect((await previewAndroidImport(file(phone))).checkpoints).toEqual([])
  const current = {
    ...phone,
    playbackProgress: {
      ...phone.playbackProgress,
      'book:2:kw:11': JSON.stringify({ uid: 'kw_123', raw: other }),
    },
  }
  expect((await previewAndroidImport(file(current))).checkpoints).toMatchObject([
    { contextId: 'kw:book_album_11', completed: true },
  ])
})

it('同一书各章独立保留，直接导出的旧章才带归属标记', async () => {
  const next = { ...chapter, songmid: '124' }
  const record = (song: typeof chapter, position: number) =>
    recordSyncedBookProgress(toWebTrack(parseAndroidSong(song))!, 'kw:book_album_99', position, 600)
  record(chapter, 21)
  record(next, 36)
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => Response.json([])),
  )
  const { playbackProgress: progress } = await exportAndroidBackup()
  const current = JSON.parse(String(progress['book:2:kw:99'])).uid
  const [old] = Object.keys(progress).filter((key) => key.startsWith('chapter:owner:'))
  expect(old).toMatch(/^chapter:owner:kw:99:kw_(?:MUSIC_)?123$/)
  expect(progress['chapter:owner:kw:99:' + current]).toBeUndefined()
  expect(progress[current]).toBe(36000)
})

it.each([true, false])('手机有普通歌库行和分拆章节时原子迁移章节，当前章 %s', async (current) => {
  const mobile = {
    library: { favorites: [song] },
    playbackProgress: {
      ...(current ? { 'book:2:kw:99': pointer } : { 'chapter:owner:kw:99:kw_123': 1 }),
      'kind:kw_123': 1,
      kw_123: 9000,
      'duration:kw_123': 240000,
      'chapter:kw_123': 21000,
      'duration:chapter:kw_123': 600000,
      'completed:kw_123': true,
    },
  }
  const result = await exportWithMobile(mobile, [song, chapter])
  expect(result.library.favorites.map((row) => row.songmid)).toEqual(['123', 'MUSIC_123'])
  const progress = result.playbackProgress
  expect(progress).toMatchObject({
    'kind:kw_123': 1,
    kw_123: 9000,
    'duration:kw_123': 240000,
    'kind:kw_MUSIC_123': 2,
    kw_MUSIC_123: 21000,
    'duration:kw_MUSIC_123': 600000,
    'completed:kw_MUSIC_123': true,
  })
  for (const key of [
    'completed:kw_123',
    'chapter:kw_123',
    'duration:chapter:kw_123',
    'chapter:owner:kw:99:kw_123',
  ])
    expect(progress[key]).toBeUndefined()
  if (current)
    expect(JSON.parse(String(progress['book:2:kw:99']))).toMatchObject({
      uid: 'kw_MUSIC_123',
      raw: { songmid: 'MUSIC_123' },
    })
  else expect(progress['chapter:owner:kw:99:kw_MUSIC_123']).toBe(1)
})

it('手机同号歌曲仅有明确 kind=1 的位置时，仍可导出同号歌曲与章节', async () => {
  const mobile = { playbackProgress: { 'kind:kw_123': 1, kw_123: 9000, 'duration:kw_123': 240000 } }
  const result = await exportWithMobile(mobile, [chapter, song])
  expect(result.library.favorites.map((row) => row.songmid)).toEqual(['MUSIC_123', '123'])
})

it('手机较新的零位不能被网页上该章的旧断点覆盖，即使网页已换到其他章节', async () => {
  const mobile = {
    playbackProgress: {
      'book:2:kw:99': pointer,
      'updated:book:2:kw:99': Date.now() + 60000,
      'kind:kw_123': 2,
    },
  }
  recordSyncedBookProgress(toWebTrack(parseAndroidSong(chapter))!, 'kw:book_album_99', 12, 600)
  recordSyncedBookProgress(
    toWebTrack(parseAndroidSong({ ...chapter, songmid: '124' }))!,
    'kw:book_album_99',
    24,
    600,
  )
  const result = await exportWithMobile(mobile, [chapter])
  expect(result.playbackProgress.kw_123).toBeUndefined()
  const round = await previewAndroidImport(file(result))
  expect(round.checkpoints.find((c) => c.track.id === 'kw:123')?.position).toBe(0)
})
