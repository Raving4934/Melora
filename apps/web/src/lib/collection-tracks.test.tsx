import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, renderHook, waitFor } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import type { ReactNode } from 'react'
import { useCollectionDetail } from './collection-tracks'
import type { Collection, Track } from './types'

const id = 'wy:6789'
const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: 30_000 } } })
const playlist: Collection = {
  id,
  providerId: 'wy',
  title: '途中编辑的歌单',
  description: '',
  coverUrl: '',
  trackCount: 3,
  category: '',
}

function track(index: number): Track {
  return {
    id: 'wy:' + index,
    providerId: 'wy',
    title: '歌曲 ' + index,
    artist: '歌手',
    album: '',
    duration: 120,
    coverUrl: '',
    qualities: [],
    canDownload: false,
  }
}

function renderCollection(responses: Response[]) {
  const offsets: string[] = []
  vi.stubGlobal('fetch', async (input: RequestInfo | URL) => {
    const url = new URL(String(input), window.location.origin)
    offsets.push(url.searchParams.get('offset') ?? '0')
    return responses.shift()!
  })
  function Wrapper({ children }: { children: ReactNode }) {
    return <QueryClientProvider client={client}>{children}</QueryClientProvider>
  }
  return { ...renderHook(() => useCollectionDetail('歌单', id), { wrapper: Wrapper }), offsets }
}

afterEach(() => {
  cleanup()
  client.clear()
  vi.unstubAllGlobals()
})

it('歌单缩短使已缓存游标失效时，保留旧列表并从第一页重试', async () => {
  const first = { ...playlist, tracks: [track(1), track(2)], nextOffset: 2 }
  const replacement = { ...playlist, trackCount: 1, tracks: [track(2)] }
  const { result, offsets } = renderCollection([
    Response.json(first),
    Response.json({ error: { code: 'invalid_catalog_request', message: '请求参数无效' } }, { status: 400 }),
    Response.json({ error: { code: 'catalog_unavailable', message: '暂时不可用' } }, { status: 502 }),
    Response.json(replacement),
  ])

  await waitFor(() => expect(result.current.incomplete).toBe(true))
  expect(result.current.changed).toBe(true)
  expect(result.current.data?.tracks).toEqual(first.tracks)
  await act(async () => {
    await result.current.refetch()
  })
  expect(result.current.changed).toBe(true)
  expect(result.current.data?.tracks).toEqual(first.tracks)
  await act(async () => {
    await result.current.refetch()
  })

  await waitFor(() => expect(result.current.data).toEqual(replacement))
  expect(result.current.incomplete).toBe(false)
  expect(offsets).toEqual(['0', '2', '0', '0'])
})

it('第二批临时失败时从原始游标继续，保留首批、去重并读到末批', async () => {
  const tracks = [track(1), track(3), track(5)]
  const { result, offsets } = renderCollection([
    Response.json({ ...playlist, trackCount: 5, tracks: [tracks[0]], nextOffset: 2 }),
    Response.json({ error: { code: 'catalog_unavailable', message: '暂时不可用' } }, { status: 502 }),
    Response.json({ ...playlist, trackCount: 5, tracks: tracks.slice(0, 2), nextOffset: 4 }),
    Response.json({ ...playlist, trackCount: 5, tracks: [tracks[2]] }),
  ])

  await waitFor(() => expect(result.current.incomplete).toBe(true))
  expect(result.current.changed).toBe(false)
  expect(result.current.data?.tracks).toEqual(tracks.slice(0, 1))
  await act(async () => {
    await result.current.refetch()
  })
  await waitFor(() => expect(result.current.data?.tracks).toEqual(tracks))
  expect(result.current.data?.nextOffset).toBeUndefined()
  expect(offsets).toEqual(['0', '2', '2', '4'])
})
