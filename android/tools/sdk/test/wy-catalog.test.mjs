import assert from 'node:assert/strict'
import test from 'node:test'
import { sdkWithFixture } from './helpers/shipped-sdk.mjs'

const artistId = '12429072'
const albumId = '75019098'
const cover = 'https://p1.music.126.net/fixture.jpg'
const song = (id, name, extra = {}) => ({
  id,
  name,
  ar: [{ id: Number(artistId), name: '隔壁老樊' }],
  al: { id: Number(albumId), name: '我曾', picUrl: cover },
  dt: 285995,
  privilege: { maxbr: 999000, maxBrLevel: 'lossless' },
  ...extra,
})

function collection(kind, id, page, fixture, options) {
  return sdkWithFixture({ action: 'collectionSongs', source: 'wy', params: { kind, id, page, limit: 2 } },
    fixture, options)
}

test('NetEase album songs use the verified album ID, in release order', async () => {
  const tracks = [song(1336856777, '我曾'), song(1325484613, '姬和不如'), null, song(1334327077, '世本常态'),
    song(1365225156, '四块五（伴奏）', { privilege: undefined })]

  for (const [page, expected] of [[1, tracks.slice(0, 2)], [2, tracks.slice(2, 4)], [3, tracks.slice(4)], [4, []]]) {
    const { requests, data } = await collection('album', albumId, page, (url, request) => {
      assert.equal(request.method, 'GET')
      assert.equal(url.origin, 'https://music.163.com')
      assert.equal(url.pathname, `/api/v1/album/${albumId}`)
      return { code: 200, album: { id: Number(albumId) }, songs: tracks }
    })
    assert.equal(requests.length, 1)
    assert.equal(data.page, page)
    assert.equal(data.limit, 2)
    assert.equal(data.total, 5)
    assert.equal(data.allPage, 3)
    assert.equal(data.rawCount, expected.length)
    assert.deepEqual(data.list.map(row => row.name), expected.filter(Boolean).map(row => row.name))
    if (page === 1) {
      assert.deepEqual(data.list.map(row => row.songmid), ['1336856777', '1325484613'])
      assert.equal(data.list[0].source, 'wy')
      assert.equal(data.list[0].albumId, Number(albumId))
      assert.equal(data.list[0].img, cover)
      assert.equal(data.list[0].interval, '04:45')
      assert.deepEqual(data.list[0].types.map(row => row.type), ['flac', '320k', '128k'])
    }
    if (page === 3) assert.deepEqual(data.list[0].types, [])
  }
})

test('NetEase artist songs preserve the offset and continue after an unusable page', async () => {
  const pages = [
    [song(1331997081, '山海'), song(1309130038, '幻听')],
    [null, song(12345, '')],
    [song(3374296842, '锈 (伴奏)')],
    [],
  ]
  for (const [i, rows] of pages.entries()) {
    const page = i + 1
    const { requests, data } = await collection('artist', artistId, page, url => {
      assert.equal(url.origin, 'https://music.163.com')
      assert.equal(url.pathname, '/api/v1/artist/songs')
      assert.equal(url.searchParams.get('id'), artistId)
      assert.equal(url.searchParams.get('private_cloud'), 'true')
      assert.equal(url.searchParams.get('order'), 'hot')
      assert.equal(url.searchParams.get('offset'), String(i * 2))
      assert.equal(url.searchParams.get('limit'), '2')
      return { code: 200, total: 5, more: page < 3, songs: rows }
    })
    assert.equal(requests.length, 1)
    assert.equal(data.page, page)
    assert.equal(data.rawCount, rows.length)
    assert.equal(data.total, 5)
    assert.equal(data.allPage, 3)
    assert.equal(data.hasMore, page < 3)
    assert.deepEqual(data.list.map(row => row.name), rows.filter(row => row?.name).map(row => row.name))
  }
})

test('NetEase collection errors and wrong album IDs do not become empty successes', async () => {
  const failures = [
    ['album', albumId, { code: 200, album: { id: 12345 }, songs: [] }],
    ['album', albumId, { code: -462, message: '请绑定手机后再试哦' }],
    ['artist', artistId, { code: 200, total: 5, more: true, songs: [] }],
    ['artist', artistId, { code: 400, message: '搜索结果空，请稍后重试' }],
  ]
  for (const [kind, id, response] of failures) {
    const { requests, error } = await collection(kind, id, 1, () => response, { expectError: true })
    assert.equal(requests.length, 1)
    assert.match(error, /网易云(?:歌手|专辑)曲目加载失败/)
  }
  const invalid = await collection('album', '../../other', 1, () => ({}), { expectError: true })
  assert.equal(invalid.requests.length, 0)
})

test('NetEase song search preserves covers, qualities, and the requested offset', async () => {
  const keyword = '我曾 & 隔壁老樊'
  for (const [page, rows] of [[1, [song(1, '甲'), null]], [2, [song(3, '丙')]], [3, []]]) {
    const { requests, data } = await sdkWithFixture(
      { action: 'search', source: 'wy', params: { text: keyword, page, limit: 2 } },
      (url, request) => {
        assert.equal(request.method, 'GET')
        assert.equal(url.origin, 'https://music.163.com')
        assert.equal(url.pathname, '/api/cloudsearch/pc')
        assert.equal(url.searchParams.get('s'), keyword)
        assert.equal(url.searchParams.get('type'), '1')
        assert.equal(url.searchParams.get('offset'), String((page - 1) * 2))
        assert.equal(url.searchParams.get('limit'), '2')
        // 某些关键词翻过末页会再次返回首页，声明的总数仍是原值。
        return { code: 200, result: { songCount: 3, songs: page === 3 ? [song(1, '甲')] : rows } }
      },
    )
    assert.equal(requests.length, 1)
    assert.equal(data.total, 3)
    assert.equal(data.rawCount, rows.length)
    assert.equal(data.allPage, 2)
    assert.deepEqual(data.list.map(row => row.name), rows.filter(Boolean).map(row => row.name))
    if (data.list.length) {
      assert.equal(data.list[0].img, cover)
      assert.deepEqual(data.list[0].types.map(row => row.type), ['flac', '320k', '128k'])
    }
  }

  const call = { action: 'search', source: 'wy', params: { text: keyword } }
  const empty = await sdkWithFixture(call, () => ({ code: 200, result: { songCount: 0 } }))
  assert.deepEqual(empty.data.list, [])
  assert.equal(empty.data.allPage, 0)
  const unavailable = await sdkWithFixture(call, () => ({ code: 400 }), { expectError: true })
  assert.equal(unavailable.requests.length, 1)
  assert.match(unavailable.error, /网易云搜索暂时无法加载/)
})
