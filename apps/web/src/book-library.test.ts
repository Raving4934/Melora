import type { ServerResponse } from 'node:http'
import type { Connect } from 'vite'
import { afterEach, expect, it, vi } from 'vitest'
import { registerBookLibrary } from '../book-library'

const route = '/api/v1/audiobooks/library'

afterEach(() => vi.unstubAllGlobals())

function createClient() {
  const use = vi.fn<(handle: Connect.NextHandleFunction) => void>()
  registerBookLibrary({ middlewares: { use } as unknown as Connect.Server })
  const [[handler]] = use.mock.calls
  return async (url: string, method = 'GET') => {
    let status = 200
    let body: unknown
    const headers = new Map<string, string>()
    const next = vi.fn()
    const response = {
      writeHead(code: number) {
        status = code
        return this
      },
      setHeader(name: string, value: string) {
        headers.set(name, value)
      },
      end(value: string) {
        body = JSON.parse(value)
      },
    }
    await handler({ url, method } as Connect.IncomingMessage, response as unknown as ServerResponse, next)
    return { status, headers, body, next }
  }
}

function album(albumId: number) {
  return {
    albumId,
    albumName: '悬疑小说',
    artistName: '作者&amp;演播',
    title: '广播剧<br />连载中',
    coverImg: 'http://img4.kwcdn.kuwo.cn/star/albumcover/500/cover.jpg',
    songTotal: 88,
    playCnt: '12000',
  }
}

it('使用官方分类和排序，插入全部并跳过同 ID 条目', async () => {
  const fetcher = vi.fn(async (url: URL) => {
    expect(url.origin).toBe('https://tingshu.kuwo.cn')
    expect(url.searchParams.get('categoryId')).toBe('2')
    expect(url.searchParams.get('loginUid')).toBe('0')
    if (url.pathname.endsWith('/classify'))
      return Response.json({
        code: 200,
        data: [
          { id: 1550, name: '  悬疑推理  ' },
          { id: 1550, name: '重复' },
        ],
      })
    expect(url.pathname).toMatch(/\/list$/)
    expect(url.searchParams.get('classifyId')).toBe('1550')
    return Response.json({
      code: 200,
      data: {
        sortFilter: [
          { name: '综合排序', tag: 'tsScore' },
          { name: '最新上架', tag: 'pubDate' },
        ],
      },
    })
  })
  vi.stubGlobal('fetch', fetcher)
  const request = createClient()
  expect((await request(route + '/categories')).body).toEqual({
    items: [
      { id: '0', name: '全部' },
      { id: '1550', name: '悬疑推理' },
    ],
  })
  expect((await request(route + '/sorts?classifyId=1550')).body).toEqual({
    items: [
      { id: 'tsScore', name: '综合排序' },
      { id: 'pubDate', name: '最新上架' },
    ],
  })
})

it('用请求页和排序读取官方目录并生成可用于详情的专辑 ID', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: URL) => {
      const page = Number(url.searchParams.get('pn'))
      expect(url.searchParams.get('classifyId')).toBe('1550')
      expect(url.searchParams.get('sortType')).toBe('pubDate')
      expect(url.searchParams.get('rn')).toBe('20')
      return Response.json({
        code: 200,
        data: {
          total: 21,
          data:
            page === 1 ? Array.from({ length: 20 }, (_, i) => album(i + 1)) : page === 2 ? [album(21)] : [],
        },
      })
    }),
  )
  const request = createClient()
  const first = await request(route + '?classifyId=1550&sortId=pubDate&page=1')
  expect(first.body).toMatchObject({ page: 1, pageSize: 20, total: 21, hasMore: true })
  expect((first.body as { items: unknown[] }).items).toHaveLength(20)
  expect((await request(route + '?classifyId=1550&sortId=pubDate&page=2')).body).toMatchObject({
    page: 2,
    pageSize: 20,
    total: 21,
    hasMore: false,
    items: [
      {
        id: 'kw:book_album_21',
        providerId: 'kw',
        category: '有声专辑',
        title: '悬疑小说',
        artist: '作者&演播',
        description: '广播剧\n连载中',
        coverUrl: 'https://img4.kuwo.cn/star/albumcover/500/cover.jpg',
        trackCount: 88,
        playCount: 12000,
      },
    ],
  })
  expect((await request(route + '?classifyId=1550&sortId=pubDate&page=3')).body).toMatchObject({
    items: [],
    page: 3,
    total: 21,
    hasMore: false,
  })
})

it('相同目录请求在途合并，成功结果缓存至过期', async () => {
  let now = 1000
  vi.spyOn(Date, 'now').mockImplementation(() => now)
  const fetcher = vi.fn(async () => Response.json({ code: 200, data: { total: 1, data: [album(1)] } }))
  vi.stubGlobal('fetch', fetcher)
  const request = createClient()
  const [one, two] = await Promise.all([
    request(route),
    request(route + '?page=1&sortId=tsScore&classifyId=0'),
  ])
  expect(one.body).toEqual(two.body)
  expect(fetcher).toHaveBeenCalledTimes(1)
  now += 15 * 60_000 - 1
  await request(route)
  expect(fetcher).toHaveBeenCalledTimes(1)
  now += 2
  await request(route)
  expect(fetcher).toHaveBeenCalledTimes(2)
})

it('拒绝越界和写入，返回真实限流与不完整页错误，其他听书请求继续转发', async () => {
  const fetcher = vi.fn(async () => new Response(null, { status: 429 }))
  vi.stubGlobal('fetch', fetcher)
  const request = createClient()
  const invalid = await request(route + '?page=51')
  expect(invalid.status).toBe(400)
  expect(invalid.body).toMatchObject({ error: { code: 'invalid_page' } })
  expect((await request(route + '?classifyId=oops')).status).toBe(400)
  expect((await request(route, 'POST')).headers.get('Allow')).toBe('GET')
  expect((await request('/api/v1/audiobooks/albums/kw%3Abook_album_42')).next).toHaveBeenCalledOnce()
  expect(fetcher).not.toHaveBeenCalled()

  const limited = await request(route)
  expect(limited.status).toBe(429)
  expect(limited.body).toMatchObject({ error: { code: 'catalog_rate_limited' } })
  expect(fetcher).toHaveBeenCalledOnce()
  fetcher.mockResolvedValue(Response.json({ code: 200, data: { total: 100, data: [album(1)] } }))
  const cooling = await request(route)
  expect(cooling.status).toBe(429)
  expect(cooling.headers.get('Retry-After')).toBe('60')
  expect(fetcher).toHaveBeenCalledOnce()
  expect((await createClient()(route)).status).toBe(503)
  expect(fetcher).toHaveBeenCalledTimes(2)
})
