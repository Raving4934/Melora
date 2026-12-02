import assert from 'node:assert/strict'
import test from 'node:test'
import { sdkWithFixture } from './helpers/shipped-sdk.mjs'

const albumId = '000HiJZD1F4wUi'
const post = request => JSON.parse(Buffer.from(request.body, 'base64').toString('utf8'))
const board = (params, fixture, options) =>
  sdkWithFixture({ action: 'boardBooks', source: 'tx', params: { bangId: '75', ...params } }, fixture, options)
const chapters = (params, fixture, options) =>
  sdkWithFixture({ action: 'bookChapters', source: 'tx', params: { id: albumId, ...params } }, fixture, options)

test('QQ 有声榜使用专辑排名与实际页偏移', async () => {
  const result = await board({ page: 2, limit: 3 }, (_, request) => {
    assert.equal(request.method, 'POST')
    assert.deepEqual(post(request).toplist.param, { topid: 75, offset: 3, num: 3 })
    return {
      code: 0,
      toplist: { code: 0, data: {
        songInfoList: [],
        data: { topId: 75, totalNum: 6, song: [
          { rank: 4, recType: 2, songId: 0, albumMid: albumId, title: '古井观 &amp; 传奇', singerName: '演播' },
          { rank: 5, recType: 2, songId: 0, albumMid: '', title: '无专辑' },
          { rank: 6, recType: 2, songId: 0, albumMid: albumId, title: '重复记录' },
        ] },
      } },
    }
  })
  const { list, page, hasMore, total } = result.data
  assert.deepEqual(list.map(({ id, rank, name, kind, source, author }) => ({ id, rank, name, kind, source, author })),
    [{ id: albumId, rank: 4, name: '古井观 & 传奇', kind: 'book', source: 'tx', author: '演播' }])
  assert.equal(total, 6)
  assert.equal(page, 2)
  assert.equal(hasMore, false)
  assert.match(list[0].img, /T002R500x500M000/)
})

test('QQ 榜单整页缺少专辑身份时可重试', async () => {
  const { error } = await board({ limit: 1 }, () => ({
    code: 0, toplist: { code: 0, data: { data: { topId: 75, totalNum: 2, song: [{ recType: 2 }] } } },
  }), { expectError: true })
  assert.match(error, /本页作品数据无效/)
})

test('QQ 章节保留音源字段，按原始位置标记章节与页尾', async () => {
  const result = await chapters({ page: 2, limit: 3 }, (_, request) => {
    assert.deepEqual(post(request).album, {
      module: 'music.musichallAlbum.AlbumSongList',
      method: 'GetAlbumSongList',
      param: { albumMid: albumId, begin: 3, num: 3, order: 2 },
    })
    return { code: 0, album: { code: 0, data: {
      albumMid: albumId,
      curBegin: 3,
      totalNum: 7,
      songList: [
        {},
        { songInfo: {
          id: 123, mid: 'track-mid', title: '第 5 集', singer: [{ name: '演播' }],
          album: { mid: albumId, name: '古井观' }, interval: 180,
          file: { media_mid: 'media-mid', size_128mp3: 10_000_000, size_320mp3: 0 },
        } },
        { songInfo: { mid: 'track-mid', title: '重复记录' } },
      ],
    } } }
  })
  const { list, rawCount, page, allPage, hasMore, playlistName } = result.data
  assert.equal(list.length, 1)
  const [chapter] = list
  assert.deepEqual({
    source: chapter.source,
    id: chapter.songId,
    mid: chapter.songmid,
    media: chapter.strMediaMid,
    album: chapter.albumId,
    isBookChapter: chapter.isBookChapter,
    ordinal: chapter.bookOrdinal,
    bookPage: chapter.bookPage,
    bookPageEnd: chapter.bookPageEnd,
    bookTotal: chapter.bookTotal,
    bookHasMore: chapter.bookHasMore,
    interval: chapter.interval,
    qualities: Object.keys(chapter._types),
  }, {
    source: 'tx', id: 123, mid: 'track-mid', media: 'media-mid', album: albumId, isBookChapter: true,
    ordinal: 5, bookPage: 2, bookPageEnd: true, bookTotal: 7, bookHasMore: true, interval: '03:00', qualities: ['128k'],
  })
  assert.equal(rawCount, 3)
  assert.equal(page, 2)
  assert.equal(allPage, 3)
  assert.equal(hasMore, true)
  assert.equal(playlistName, '古井观')
})

test('QQ 章节区分正常末页和错误游标', async () => {
  const fixture = curBegin => ({
    code: 0,
    album: { code: 0, data: {
      albumMid: albumId,
      curBegin,
      totalNum: 101,
      songList: [{ songInfo: { mid: 'last', title: '第 101 集' } }],
    } },
  })
  const { data } = await chapters({ page: 2 }, () => fixture(100))
  assert.equal(data.hasMore, false)
  assert.equal(data.list[0].bookHasMore, false)
  assert.equal(data.list[0].bookOrdinal, 101)
  const { error } = await chapters({ page: 2 }, () => fixture(0), { expectError: true })
  assert.match(error, /章节目录读取失败/)
})
