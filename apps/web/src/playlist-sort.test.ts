import type { ServerResponse } from 'node:http'
import type { Connect } from 'vite'
import { afterEach, expect, it, vi } from 'vitest'
import { registerPlaylistSort } from '../playlist-sort'

afterEach(() => vi.unstubAllGlobals())

async function request(url: string, method = 'GET') {
  const use = vi.fn<(handle: Connect.NextHandleFunction) => void>()
  registerPlaylistSort({ middlewares: { use } as unknown as Connect.Server })
  const handler = use.mock.calls[0][0]
  const next = vi.fn()
  const headers = new Map<string, string>()
  let status = 200
  let body: unknown
  const response = {
    writeHead(value: number) {
      status = value
      return this
    },
    setHeader(name: string, value: string) {
      headers.set(name, value)
    },
    end(value: string) {
      body = JSON.parse(value) as unknown
    },
  }
  await handler({ method, url } as Connect.IncomingMessage, response as unknown as ServerResponse, next)
  return { status, body, headers, next }
}

it('把酷沃排序传给上游并保留原有歌单 ID', async () => {
  const fetcher = vi.fn(async (url: URL) => {
    const newSort = url.searchParams.get('order') === 'new'
    return Response.json({
      code: 200,
      data: {
        pn: 1,
        rn: 24,
        total: 32,
        data: [
          { id: newSort ? '42' : 18, name: '歌单', img: 'https://img1.kuwo.cn/cover.png', listencnt: '25' },
        ],
      },
    })
  })
  vi.stubGlobal('fetch', fetcher)
  const hot = await request('/api/v1/playlists?source=kw&sort=hot&page=1')
  const latest = await request('/api/v1/playlists?source=kw&sort=new&page=1')
  expect(hot.body).toEqual([expect.objectContaining({ id: 'kw:playlist_18', playCount: 25 })])
  expect(latest.body).toEqual([expect.objectContaining({ id: 'kw:playlist_42', playCount: 25 })])
  expect(latest.headers.get('X-Melora-Has-More')).toBe('true')
  expect(fetcher.mock.calls.map(([url]) => url.searchParams.get('order'))).toEqual(['hot', 'new'])
})

it('酷购的真实分类 ID 同时用于排序和分页元数据查询', async () => {
  const fetcher = vi.fn(async (url: URL) => {
    if (!url.searchParams.has('t'))
      return Response.json({
        status: 1,
        data: { hotTag: { status: 0 }, tagids: { 主题: { data: [{ id: 12, name: '经典' }] } } },
      })
    expect(url.searchParams.get('t')).toBe('7')
    expect(url.searchParams.get('c')).toBe('12')
    expect(url.searchParams.get('p')).toBe('2')
    return Response.json(
      url.searchParams.has('is_ajax')
        ? { status: 1, special_db: [{ specialid: 9, specialname: '经典', total_play_count: '2万' }] }
        : { status: 1, data: { params: { p: 2, t: 7, c: '12', pagesize: 20, total: 21 } } },
    )
  })
  vi.stubGlobal('fetch', fetcher)
  const tags = await request('/api/v1/playlist-categories?source=kg')
  expect(tags.body).toEqual({ categories: [{ id: 'kg:category_12', name: '经典', group: '主题' }] })
  const sorted = await request('/api/v1/playlists?source=kg&category=kg%3Acategory_12&sort=new&page=2')
  expect(sorted.body).toEqual([
    expect.objectContaining({ id: 'kg:playlist_9', category: 'kg:category_12', playCountLabel: '2万' }),
  ])
  expect(sorted.body).not.toEqual([expect.objectContaining({ playCount: expect.any(Number) })])
  expect(sorted.headers.get('X-Melora-Has-More')).toBe('false')
})

it('到达第 50 页停止续载，并拒绝越界页码', async () => {
  const fetcher = vi.fn(async () =>
    Response.json({ code: 200, data: { pn: 50, rn: 24, total: 4000, data: [{ id: 12, name: '末页' }] } }),
  )
  vi.stubGlobal('fetch', fetcher)
  const last = await request('/api/v1/playlists?source=kw&sort=new&page=50')
  expect(last.headers.get('X-Melora-Has-More')).toBe('false')
  const invalid = await request('/api/v1/playlists?source=kw&sort=new&page=51')
  expect(invalid.status).toBe(400)
  expect(fetcher).toHaveBeenCalledTimes(1)
})

it('上游错误不会显示为空目录且其他请求继续进入 Go 服务', async () => {
  const fetcher = vi.fn(async () => Response.json({ code: -1 }))
  vi.stubGlobal('fetch', fetcher)
  const failed = await request('/api/v1/playlists?source=kw&sort=new')
  expect(failed.status).toBe(503)
  for (const path of [
    '/api/v1/playlists?source=all&page=2',
    '/api/v1/playlists?source=kg&page=2',
    '/api/v1/playlists/kg%3Aplaylist_42?source=kg&sort=new',
  ])
    expect((await request(path)).next).toHaveBeenCalledOnce()
  expect(fetcher).toHaveBeenCalledTimes(1)
})
