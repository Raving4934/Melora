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

test('QQ 音乐专辑按目录偏移分页，不附加听书标记', async () => {
  const tracks = [{ songInfo: { mid: 'a', title: '第一首', album: { mid: albumId } } },
    {}, { songInfo: { mid: 'b', title: '第二首', album: { mid: albumId } } }]
  for (const page of [1, 2, 3]) {
    const begin = (page - 1) * 2
    const songList = tracks.slice(begin, begin + 2)
    const { data } = await sdkWithFixture(
      { action: 'collectionSongs', source: 'tx', params: { kind: 'album', id: albumId, page, limit: 2 } },
      (_, request) => {
        assert.deepEqual(post(request).album.param, { albumMid: albumId, begin, num: 2, order: 2 })
        return { code: 0, album: { code: 0, data: { albumMid: albumId, curBegin: begin, totalNum: 3, songList } } }
      },
    )
    assert.equal(data.rawCount, songList.length)
    assert.equal(data.hasMore, page === 1)
    assert.deepEqual(data.list.map(s => s.songmid), songList.flatMap(s => s.songInfo?.mid ?? []))
    for (const song of data.list) {
      assert.equal(song.isBookChapter, undefined)
      assert.equal(song.bookOrdinal, undefined)
    }
  }
})

test('QQ 目录跳过坏标题和空行，缺失歌手和音质时仍保留原始曲序', async () => {
  const songList = [null, { songInfo: { mid: 'b', title: 42 } },
    { songInfo: { mid: 'b', title: '可读', singer: [null, { name: '演播' }] } }]
  const fixture = () => ({ code: 0, album: { code: 0, data: {
    albumMid: albumId, curBegin: 0, totalNum: 4, songList,
  } } })
  for (const action of ['bookChapters', 'collectionSongs']) {
    const { data } = await sdkWithFixture(
      { action, source: 'tx', params: { id: albumId, kind: 'album', limit: 3 } }, fixture)
    assert.equal(data.rawCount, 3)
    assert.equal(data.hasMore, true)
    assert.equal(data.list.length, 1)
    const [row] = data.list
    assert.equal(row.albumMid, albumId)
    assert.equal(row.singer, '演播')
    assert.equal(row.bookOrdinal, action === 'bookChapters' ? 3 : undefined)
    assert.equal(row.interval, '00:00')
    assert.deepEqual(row.types, [])
  }
})

test('QQ 搜索过滤不可用曲目后按原始行数推进，歌单保留独立成员证据', async () => {
  const list = [null, { mid: 'blocked' },
    { mid: 'ok', title: '正常', singer: [null], file: { media_mid: 'media', size_flac: 1000 } }]
  const search = await sdkWithFixture(
    { action: 'search', source: 'tx', params: { text: '正常', page: 2, limit: 3 } },
    () => ({ code: 0, req: { code: 0, data: { meta: { sum: 7 }, body: { song: { list } } } } }))
  const playlist = await sdkWithFixture(
    { action: 'playlistSongs', source: 'tx', params: { id: '42' } },
    () => ({ code: 0, subcode: 0, cdlist: [{ songnum: 3, songlist: list }] }))
  for (const { data } of [search, playlist]) {
    assert.deepEqual(data.list.map(song => song.songmid), ['ok'])
    assert.deepEqual(data.list[0].types.map(t => t.type), ['flac'])
    assert.equal(data.rawCount, 3)
  }
  assert.equal(search.data.allPage, 3)
  assert.deepEqual(playlist.data.memberIds, [null, 'blocked', 'ok'])
})
