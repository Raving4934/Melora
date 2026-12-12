import assert from 'node:assert/strict'
import test from 'node:test'
import { sdkWithFixture } from './helpers/shipped-sdk.mjs'

const playlistRequest = url => JSON.parse(url.searchParams.get('data')).playlist

const qqList = url => {
  // The upstream falls back to its default list when order is a string.
  const selected = playlistRequest(url).param.order === 2 ? 2 : 5
  return { code: 0, playlist: { code: 0, data: { total: 72, v_playlist: [{
    tid: selected, title: `playlist-${selected}`, creator_info: { nick: 'fixture' },
    access_num: 1, cover_url_medium: 'https://example.test/cover.jpg', desc: '', song_ids: [],
  }] } } }
}

for (const [sort, order] of [['hot', 5], ['new', 2]]) {
  test(`QQ ${sort} and native sort IDs reach the upstream as JSON numbers`, async () => {
    for (const sortId of [sort, String(order), order]) {
      const { requests, data } = await sdkWithFixture({
        action: 'playlists', source: 'tx', params: { sortId, tagId: '', page: 2 },
      }, qqList)
      assert.equal(requests.length, 1)
      const url = new URL(requests[0].url)
      assert.equal(url.hostname, 'u.y.qq.com')
      const request = playlistRequest(url)
      assert.equal(request.module, 'playlist.PlayListPlazaServer')
      assert.equal(request.method, 'get_playlist_by_tag')
      assert.deepEqual(request.param, { id: 10000000, sin: 36, size: 36, order, cur_page: 2 })
      assert.equal(data.list[0].id, String(order))
      assert.equal(data.page, 2)
      assert.equal(data.total, 72)
    }
  })
}

test('QQ category playlists retain their pagination without sending a global sort', async () => {
  for (const sortId of ['hot', 'new']) {
    const { requests, data } = await sdkWithFixture({
      action: 'playlists', source: 'tx', params: { sortId, tagId: '71', page: 2 },
    }, () => ({ code: 0, playlist: { code: 0, data: { content: { total_cnt: 72, v_item: [{ basic: {
      tid: 71, title: 'category-playlist', creator: { nick: 'fixture' }, play_cnt: 1,
      cover: { medium_url: 'https://example.test/cover.jpg' }, desc: '',
    } }] } } } }))
    assert.equal(requests.length, 1)
    const request = playlistRequest(new URL(requests[0].url))
    assert.equal(request.module, 'playlist.PlayListCategoryServer')
    assert.equal(request.method, 'get_category_content')
    assert.deepEqual(request.param, { titleid: 71, caller: '0', category_id: 71, size: 36, page: 1, use_page: 1 })
    assert.equal(data.list[0].id, '71')
    assert.equal(data.page, 2)
    assert.equal(data.total, 72)
  }
})

test('unknown playlist sort values retain the provider request behavior', async () => {
  const { requests } = await sdkWithFixture({
    action: 'playlists', source: 'tx', params: { sortId: 'provider-defined-sort', page: 1 },
  }, qqList)
  assert.equal(playlistRequest(new URL(requests[0].url)).param.order, 'provider-defined-sort')
})

for (const [sortId, expected] of [['hot', '6'], ['new', '7']]) {
  test(`Kugou ${sortId} uses its declared sort ID in the playlist URL`, async () => {
    const { requests, data } = await sdkWithFixture({
      action: 'playlists', source: 'kg', params: { sortId, tagId: '4', page: 1 },
    }, url => url.searchParams.has('is_ajax')
      ? { status: 1, special_db: [{
        specialid: url.searchParams.get('t'), specialname: 'fixture', nickname: 'fixture', play_count: 1,
      }] }
      : { status: 1, data: { params: { pagesize: 20, p: 1, total: 40 } } })
    assert.equal(requests.length, 2)
    const url = requests.map(request => new URL(request.url)).find(url => url.searchParams.has('is_ajax'))
    assert.equal(url.hostname, 'www2.kugou.kugou.com')
    assert.equal(url.searchParams.get('t'), expected)
    assert.equal(url.searchParams.get('c'), '4')
    assert.equal(url.searchParams.get('p'), '1')
    assert.equal(data.list[0].id, `id_${expected}`)
  })
}

test('Kuwo newest playlists retain their native string sort and pagination', async () => {
  const { requests, data } = await sdkWithFixture({
    action: 'playlists', source: 'kw', params: { sortId: 'new', page: 3 },
  }, () => ({ code: 200, data: { total: 100, pn: 3, rn: 36, data: [{
    digest: 8, id: 1, name: 'fixture', uname: 'fixture', listencnt: 1, favorcnt: 0,
  }] } }))
  assert.equal(requests.length, 1)
  const url = new URL(requests[0].url)
  assert.equal(url.hostname, 'wapi.kuwo.cn')
  assert.equal(url.searchParams.get('order'), 'new')
  assert.equal(url.searchParams.get('pn'), '3')
  assert.equal(data.list[0].id, 'digest-8__1')
  assert.equal(data.page, 3)
})

test('Migu recommendation keeps its existing catalog route and pagination', async () => {
  const { requests, data } = await sdkWithFixture({
    action: 'playlists', source: 'mg', params: { sortId: 'recommend', page: 3 },
  }, () => ({ code: '000000', data: { contents: [{ resType: '2021', resId: 'mg-list', txt: 'fixture' }] } }))
  assert.equal(requests.length, 1)
  const url = new URL(requests[0].url)
  assert.equal(url.hostname, 'app.c.nf.migu.cn')
  assert.equal(url.pathname, '/pc/bmw/page-data/playlist-square-recommend/v1.0')
  assert.equal(url.searchParams.get('pageNo'), '3')
  assert.equal(data.list[0].id, 'mg-list')
  assert.equal(data.page, 3)
})

for (const [source, tagId, fixture] of [
  ['tx', '', { code: 0, playlist: { code: 0, data: { total: 80, v_playlist: [
    null, { title: '缺编号' }, { tid: 1, title: '歌单' },
  ] } } }],
  ['tx', '71', { code: 0, playlist: { code: 0, data: { content: { total_cnt: 80, v_item: [
    {}, { basic: { title: '缺编号' } }, { basic: { tid: 1, title: '歌单' } },
  ] } } } }],
  ['wy', '', { code: 200, total: 80, playlists: [null, { name: '缺编号' }, { id: 1, name: '歌单' }] }],
  ['kw', '', { code: 200, data: { total: 80, pn: 2, rn: 36, data: [
    null, { digest: 8, name: '缺编号' }, { digest: 8, id: 1, name: '歌单' },
  ] } }],
]) {
  test(`${source} 歌单广场 ${tagId} 跳过缺身份行，缺作者仍可展示，原始行计数独立`, async () => {
    const { data } = await sdkWithFixture({ action: 'playlists', source, params: { tagId, page: 2 } }, () => fixture)
    assert.deepEqual(data.list.map(row => row.id), [source === 'kw' ? 'digest-8__1' : '1'])
    assert.equal(data.rawCount, 3)
    assert.equal(data.total, 80)
    assert.equal(data.list[0].author, '')
  })
}

test('网易云分类缩短后越界返回的整页推荐不混入原分类', async () => {
  const playlists = Array.from({ length: 30 }, (_, i) => ({ id: 1 + i, name: '歌单' }))
  for (const [page, count] of [[1, 30], [2, 30], [17, 20], [18, 0]]) {
    const { requests, data } = await sdkWithFixture({
      action: 'playlists', source: 'wy', params: { sortId: 'hot', tagId: '非洲', page },
    }, () => ({ code: 200, total: 500, playlists, more: true }))
    assert.equal(requests.length, 1)
    assert.equal(data.list.length, count)
    assert.equal(data.total, 500)
  }
})
