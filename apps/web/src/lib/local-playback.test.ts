import { QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, renderHook, waitFor } from '@testing-library/react'
import { createElement, type ReactNode } from 'react'
import { afterEach, expect, it, vi } from 'vitest'
import { queryClient } from './api'
import { findLocalPlayback, forgetLocalPlayback, resetLocalMatches, useLocalMatches } from './local-playback'
import type { Track } from './types'

afterEach(() => {
  cleanup()
  queryClient.clear()
  vi.unstubAllGlobals()
})

const song: Track = {
  id: 'wy:1',
  providerId: 'wy',
  title: '星河',
  artist: '测试歌手',
  album: '专辑',
  duration: 120,
  coverUrl: '/covers/example.jpg',
  qualities: ['128k'],
  canDownload: true,
}
const localId = 'local:' + 'a'.repeat(64)
const wrapper = ({ children }: { children: ReactNode }) =>
  createElement(QueryClientProvider, { client: queryClient }, children)

it('长歌单按批次匹配，只传必要元数据，起播复用命中和未命中，失效后撤下徽标', async () => {
  queryClient.setQueryData(['/auth/session'], { localPlaybackEnabled: true })
  const requests: Track[][] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (_url: string, init: RequestInit) => {
      const { tracks } = JSON.parse(String(init.body))
      requests.push(tracks)
      return Response.json({ matches: { 'wy:1': { id: localId }, 'wy:201': { id: localId } } })
    }),
  )
  const tracks = Array.from({ length: 201 }, (_, i) => ({ ...song, id: 'wy:' + (i + 1) }))
  tracks.push(
    { ...song, id: 'kw:123', providerId: 'kw', bookAlbumId: '42' },
    { ...song, id: localId, providerId: 'local' },
  )
  const { result } = renderHook(() => useLocalMatches(tracks), { wrapper })
  await waitFor(() => expect(result.current.size).toBe(2))
  const signal = new AbortController().signal
  expect((await findLocalPlayback(song, signal))?.id).toBe(localId)
  expect(await findLocalPlayback(tracks[1]!, signal)).toBeUndefined()
  expect(requests.map((chunk) => chunk.length)).toEqual([100, 100, 1])
  expect(requests[0]![0]).not.toHaveProperty('coverUrl')
  act(() => forgetLocalPlayback(localId))
  await waitFor(() => expect(result.current.size).toBe(0))
  expect(await findLocalPlayback(song, signal)).toBeUndefined()
  expect(requests).toHaveLength(3)
})

it('关闭本地播放不查库，超长元数据不影响同批其他歌曲的请求上限', async () => {
  const tracks = [
    { ...song, id: 'wy:2', title: '歌'.repeat(22000) },
    ...Array.from({ length: 60 }, (_, i) => ({ ...song, id: 'wy:' + (100 + i), album: '唱片'.repeat(230) })),
    song,
  ]
  const sizes: number[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (_url: string, init: RequestInit) => {
      sizes.push(new TextEncoder().encode(String(init.body)).length)
      return Response.json({ matches: { [song.id]: { id: localId } } })
    }),
  )
  queryClient.setQueryData(['/auth/session'], { localPlaybackEnabled: false })
  const { result } = renderHook(() => useLocalMatches(tracks), { wrapper })
  expect(sizes).toEqual([])
  act(() => {
    queryClient.setQueryData(['/auth/session'], { localPlaybackEnabled: true })
  })
  await waitFor(() => expect(result.current.get(song.id)?.id).toBe(localId))
  expect(sizes.length).toBeGreaterThan(1)
  expect(Math.max(...sizes)).toBeLessThan(64 * 1024)
})

it('首次扫描超过原有六次查询窗口，索引就绪后仍自动显示本地版本', async () => {
  vi.useFakeTimers()
  try {
    queryClient.setQueryData(['/auth/session'], { localPlaybackEnabled: true })
    let ready = false
    const read = vi.fn(async () =>
      Response.json(ready ? { matches: { [song.id]: { id: localId } } } : { scanning: true, matches: {} }),
    )
    vi.stubGlobal('fetch', read)
    const { result, unmount } = renderHook(() => useLocalMatches([song]), { wrapper })
    await act(() => vi.advanceTimersByTimeAsync(60_000))
    expect(read.mock.calls.length).toBeLessThan(12)
    ready = true
    await act(() => vi.advanceTimersByTimeAsync(16_000))
    expect(result.current.get(song.id)?.id).toBe(localId)
    const count = read.mock.calls.length
    await act(() => vi.advanceTimersByTimeAsync(20_000))
    expect(read).toHaveBeenCalledTimes(count)
    unmount()
  } finally {
    vi.useRealTimers()
  }
})

it('直接恢复队列后本地文件解码失败，重试同一首不再命中坏文件，刷新曲库可再次匹配', async () => {
  queryClient.setQueryData(['/auth/session'], { localPlaybackEnabled: true })
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => Response.json({ matches: { [song.id]: { id: localId } } })),
  )
  const signal = new AbortController().signal
  expect((await findLocalPlayback(song, signal))?.id).toBe(localId)
  forgetLocalPlayback(localId)
  expect(await findLocalPlayback(song, signal)).toBeUndefined()
  expect(fetch).toHaveBeenCalledTimes(1)
  resetLocalMatches()
  expect((await findLocalPlayback(song, signal))?.id).toBe(localId)
  expect(fetch).toHaveBeenCalledTimes(2)
})

it('切换音乐目录后，前一目录迟到的单曲匹配不得起播或写回缓存', async () => {
  queryClient.setQueryData(['/auth/session'], { localPlaybackEnabled: true })
  const signal = new AbortController().signal
  vi.stubGlobal(
    'fetch',
    vi
      .fn()
      .mockResolvedValueOnce(Response.json({ matches: { [song.id]: { id: localId } } }))
      .mockResolvedValueOnce(Response.json({ matches: {} })),
  )
  const old = findLocalPlayback(song, signal)
  resetLocalMatches()
  expect(await old).toBeUndefined()
  expect(await findLocalPlayback(song, signal)).toBeUndefined()
  expect(fetch).toHaveBeenCalledTimes(2)
})

it('歌单逐页追加时只请求新增和元数据有变化的歌曲，原有命中和未命中都保留', async () => {
  queryClient.setQueryData(['/auth/session'], { localPlaybackEnabled: true })
  const requests: string[][] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (_url: string, init: RequestInit) => {
      const tracks: Track[] = JSON.parse(String(init.body)).tracks
      requests.push(tracks.map((t) => t.id))
      const matches = Object.fromEntries(
        tracks.filter((t) => t.title === song.title && t.id !== 'wy:3').map((t) => [t.id, { id: localId }]),
      )
      return Response.json({ matches })
    }),
  )
  const first = Array.from({ length: 100 }, (_, i) => ({ ...song, id: 'wy:' + (i + 1) }))
  const { result, rerender } = renderHook((tracks: Track[]) => useLocalMatches(tracks), {
    wrapper,
    initialProps: first,
  })
  await waitFor(() => expect(result.current.size).toBe(99))
  rerender([{ ...song, title: '另一版本' }, ...first.slice(1), { ...song, id: 'wy:101' }])
  await waitFor(() => expect(result.current.has('wy:101')).toBe(true))
  expect(result.current.size).toBe(99)
  expect(result.current.has(song.id)).toBe(false)
  expect(requests.slice(1)).toEqual([['wy:1', 'wy:101']])
})
