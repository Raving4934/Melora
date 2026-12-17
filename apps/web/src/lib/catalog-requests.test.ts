import { QueryClientProvider, useInfiniteQuery } from '@tanstack/react-query'
import { act, cleanup, renderHook, waitFor } from '@testing-library/react'
import { createElement, type ReactNode } from 'react'
import { afterEach, expect, it, vi } from 'vitest'
import { api, queryClient, useAPI } from './api'

const albumPath = '/audiobooks/albums/kw%3Abook_album_42?page=1'
const libraryPath = '/audiobooks/library?classifyId=0&sortId=tsScore&page=1'

function withQueryClient({ children }: { children: ReactNode }) {
  return createElement(QueryClientProvider, { client: queryClient }, children)
}

function jsonError(status: number, code: string, message: string, headers?: HeadersInit) {
  return Response.json({ error: { code, message } }, { status, headers })
}

afterEach(() => {
  cleanup()
  queryClient.clear()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

it.each([
  [albumPath, 502, 'catalog_unavailable', '目录请求频率受限，请稍后重试'],
  [libraryPath, 429, 'catalog_rate_limited', '书库请求频率受限，请稍后重试'],
] as const)('目录被限流时只发送一次请求（%s）', async (path, status, code, message) => {
  const fetcher = vi.fn(async () => jsonError(status, code, message))
  vi.stubGlobal('fetch', fetcher)

  await expect(
    queryClient.fetchQuery({
      queryKey: [path],
      queryFn: ({ signal }) => api(path, { signal }),
      retryDelay: 0,
    }),
  ).rejects.toMatchObject({ code, status, message })
  expect(fetcher).toHaveBeenCalledTimes(1)
})

it('目录临时故障仍可自动恢复一次', async () => {
  const updated = { tracks: [] }
  const fetcher = vi.fn(async () => Response.json(updated))
  fetcher.mockResolvedValueOnce(jsonError(502, 'catalog_unavailable', '目录暂时不可用'))
  vi.stubGlobal('fetch', fetcher)

  await expect(
    queryClient.fetchQuery({
      queryKey: [albumPath],
      queryFn: ({ signal }) => api(albumPath, { signal }),
      retryDelay: 0,
    }),
  ).resolves.toEqual(updated)
  expect(fetcher).toHaveBeenCalledTimes(2)
})

it('冷却期间回访不会自动重复请求，允许用户重试', async () => {
  const fetcher = vi.fn(async () => Response.json({ tracks: [] }))
  fetcher.mockResolvedValueOnce(jsonError(502, 'catalog_unavailable', '目录请求频率受限，请稍后重试'))
  vi.stubGlobal('fetch', fetcher)
  const first = renderHook(() => useAPI(albumPath), { wrapper: withQueryClient })
  await waitFor(() => expect(first.result.current.isError).toBe(true))
  first.unmount()

  const revisit = renderHook(() => useAPI(albumPath), { wrapper: withQueryClient })
  await act(async () => {})
  expect(revisit.result.current.isError).toBe(true)
  expect(revisit.result.current.isFetching).toBe(false)
  expect(fetcher).toHaveBeenCalledTimes(1)

  await act(async () => {
    await revisit.result.current.refetch()
  })
  await waitFor(() => expect(revisit.result.current.data).toEqual({ tracks: [] }))
  expect(fetcher).toHaveBeenCalledTimes(2)
})

it('短于默认冷却的 Retry-After 到期后允许回访自动加载', async () => {
  let now = Date.now()
  vi.spyOn(Date, 'now').mockImplementation(() => now)
  const fetcher = vi.fn(async () => Response.json({ items: [] }))
  fetcher.mockResolvedValueOnce(
    jsonError(429, 'catalog_rate_limited', '书库正在冷却', {
      'Retry-After': '5',
    }),
  )
  vi.stubGlobal('fetch', fetcher)
  const first = renderHook(() => useAPI(libraryPath), { wrapper: withQueryClient })
  await waitFor(() => expect(first.result.current.isError).toBe(true))
  first.unmount()

  now += 4_999
  const stillCooling = renderHook(() => useAPI(libraryPath), { wrapper: withQueryClient })
  await act(async () => {})
  expect(stillCooling.result.current.isError).toBe(true)
  expect(fetcher).toHaveBeenCalledTimes(1)
  stillCooling.unmount()

  now += 1
  const recovered = renderHook(() => useAPI(libraryPath), { wrapper: withQueryClient })
  await waitFor(() => expect(recovered.result.current.data).toEqual({ items: [] }))
  expect(fetcher).toHaveBeenCalledTimes(2)
})

it('开发版 Strict Mode 首载只有一次实际网络请求', async () => {
  const fetcher = vi.fn(async () => Response.json({ tracks: [] }))
  vi.stubGlobal('fetch', fetcher)
  const view = renderHook(() => useAPI(albumPath), {
    wrapper: withQueryClient,
    reactStrictMode: true,
  })
  await waitFor(() => expect(view.result.current.data).toEqual({ tracks: [] }))
  expect(fetcher).toHaveBeenCalledTimes(1)
})

it('开发版 Strict Mode 的分页目录同样只发出一次首屏请求', async () => {
  const fetcher = vi.fn(async () => Response.json([]))
  vi.stubGlobal('fetch', fetcher)
  const view = renderHook(
    () =>
      useInfiniteQuery({
        queryKey: ['/playlists', 'catalog', 'kw', 'all'],
        initialPageParam: 1,
        queryFn: ({ signal, pageParam }) => api('/playlists?source=kw&page=' + pageParam, { signal }),
        getNextPageParam: () => undefined,
      }),
    { wrapper: withQueryClient, reactStrictMode: true },
  )
  await waitFor(() => expect(view.result.current.isSuccess).toBe(true))
  expect(fetcher).toHaveBeenCalledTimes(1)
})

it('回访目录和直接点播复用刚加载的章节，主动刷新仍然取新数据', async () => {
  const cached = { tracks: [{ title: '旧章节' }] }
  const updated = { tracks: [{ title: '新章节' }] }
  queryClient.setQueryData([albumPath], cached, { updatedAt: Date.now() - 14 * 60_000 })
  const fetcher = vi.fn(async () => Response.json(updated))
  vi.stubGlobal('fetch', fetcher)

  const view = renderHook(() => useAPI(albumPath), { wrapper: withQueryClient })
  expect(view.result.current.data).toEqual(cached)
  await expect(
    queryClient.fetchQuery({
      queryKey: [albumPath],
      queryFn: ({ signal }) => api(albumPath, { signal }),
    }),
  ).resolves.toEqual(cached)
  expect(fetcher).not.toHaveBeenCalled()

  await act(async () => {
    await view.result.current.refetch()
  })
  await waitFor(() => expect(view.result.current.data).toEqual(updated))
  expect(fetcher).toHaveBeenCalledTimes(1)
})
