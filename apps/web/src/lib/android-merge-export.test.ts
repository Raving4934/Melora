import { expect, it } from 'vitest'
import { mergeAndroidExport } from './android-merge-export'
import { encodeAndroidBackup } from './android-sync'
import { parseAndroidData } from './android-sync-format'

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
  const merged = JSON.parse(encodeAndroidBackup(await mergeAndroidExport(file(original), web)))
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
  const merged = await mergeAndroidExport(file(mobile), web)
  expect(merged.playbackProgress.kw_123).toBe(30000)
  expect(merged.library.recents).toHaveLength(0)
})
it('不接受无关文件作为合并依据', async () => {
  await expect(mergeAndroidExport(file({ settings: {} }), web)).rejects.toThrow('安卓备份')
})
it('旧版安卓歌单数字编号和平台前缀视为同一收藏', async () => {
  const row = { id: '921', source: 'kw', name: '歌单' }
  const mobile = { library: { favoritePlaylists: [row] } }
  const backup = parseAndroidData({ library: { favoritePlaylists: [{ ...row, id: 'digest-8__921' }] } })
  const merged = await mergeAndroidExport(file(mobile), backup)
  expect(merged.library.favoritePlaylists).toEqual([row])
})
