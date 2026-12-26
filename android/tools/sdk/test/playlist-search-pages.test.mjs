import assert from 'node:assert/strict'
import test from 'node:test'
import { sdkWithFixture } from './helpers/shipped-sdk.mjs'

const providers = {
  kw: {
    row: (id, name) => ({ playlistid: id, name }),
    body: (rows, total) => ({ abslist: rows, TOTAL: String(total) }),
    query: { page: 'pn', limit: 'rn', firstPage: 0 },
    malformedMetadata: { nickname: 7, intro: {} },
  },
  kg: {
    row: (id, name) => ({ specialid: id, specialname: name }),
    body: (rows, total) => ({ errcode: 0, data: { info: rows, total } }),
    query: { page: 'page', limit: 'pagesize', firstPage: 1 },
    id: value => `id_${value}`,
  },
  tx: {
    row: (id, name) => ({ dissid: id, dissname: name }),
    body: (rows, total) => ({ code: 0, data: { list: rows, sum: total } }),
    query: { page: 'page_no', limit: 'num_per_page', firstPage: 0 },
    malformedMetadata: { creator: { name: 7 }, introduction: {} },
  },
  wy: {
    row: (id, name) => ({ id, name }),
    body: (rows, total) => ({ code: 200, result: { playlists: rows, playlistCount: total } }),
  },
  mg: {
    row: (id, name) => ({ id, name }),
    body: (rows, total) => ({ code: '000000', songListResultData: { result: rows, totalCount: String(total) } }),
    query: { page: 'pageNo', limit: 'pageSize', firstPage: 1 },
  },
}

for (const [source, { row, body, query, id = String, malformedMetadata }] of Object.entries(providers)) {
  test(`${source} playlist search preserves page counts across discarded entries and the last page`, async () => {
    const limit = 4
    const total = 9
    const pages = [
      {
        rows: [null, row(undefined, '缺少编号'), row(' ', '空白编号'), row(4, { invalid: '非文本标题' })],
        ids: [],
      },
      {
        rows: [row(5, '有标题的歌单'), row(6, ' '), row(7), { ...row(8, '同页后面的歌单'), ...malformedMetadata }],
        ids: [5, 8],
      },
      { rows: [row(9, '最后一份歌单')], ids: [9] },
      { rows: [], ids: [] },
    ]

    for (const [index, expected] of pages.entries()) {
      const page = index + 1
      const reportedTotal = source === 'wy' && page > 1 ? undefined : total
      const { requests, data } = await sdkWithFixture(
        { action: 'songlistSearch', source, params: { text: '歌单分页夹具', page, limit } },
        url => {
          if (query != null) {
            assert.equal(url.searchParams.get(query.page), String(index + query.firstPage))
            assert.equal(url.searchParams.get(query.limit), String(limit))
          }
          return body(expected.rows, reportedTotal)
        },
      )
      assert.equal(requests.length, 1)
      assert.equal(data.page, page)
      assert.equal(data.limit, limit)
      assert.equal(data.total, reportedTotal ?? 0)
      assert.equal(data.rawCount, expected.rows.length)
      assert.deepEqual(data.list.map(playlist => playlist.id), expected.ids.map(id))
    }
  })
}

test('Kuwo also accepts the legacy single-quoted search response', async () => {
  const { data } = await sdkWithFixture(
    { action: 'songlistSearch', source: 'kw', params: { text: '歌单分页夹具', page: 2, limit: 3 } },
    () => "{'abslist':[null,{'playlistid':4,'name':'歌单'}],'TOTAL':'4'}",
  )
  assert.equal(data.total, 4)
  assert.equal(data.rawCount, 2)
  assert.deepEqual(data.list.map(playlist => playlist.id), ['4'])
})
