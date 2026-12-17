import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router'
import { afterEach, expect, it, vi } from 'vitest'
import { queryClient, SessionProvider } from '../lib/api'
import type { Collection } from '../lib/types'
import { MillionPlaylistsPage } from './MillionPlaylists'

const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })

afterEach(() => {
  cleanup()
  client.clear()
  queryClient.clear()
  vi.unstubAllGlobals()
})

const playlist = (id: string, title: string, playCount?: number): Collection => ({
  id: `wy:${id}`,
  providerId: 'wy',
  title,
  playCount,
  coverUrl: '',
  category: '',
  description: '',
  trackCount: 1,
})

function catalogPage(items: Collection[], hasMore: boolean) {
  return Response.json(items, { headers: { 'X-Melora-Has-More': String(hasMore) } })
}

function renderPage(load: (page: number) => Response) {
  const requested: number[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      const path = new URL(url, 'http://localhost')
      if (path.pathname === '/api/v1/providers') return Response.json([])
      expect(path.pathname).toBe('/api/v1/playlists')
      expect(path.searchParams.get('category')).toBe('all')
      expect(path.searchParams.get('source')).toBe('all')
      const page = Number(path.searchParams.get('page'))
      requested.push(page)
      return load(page)
    }),
  )
  render(
    <QueryClientProvider client={client}>
      <SessionProvider>
        <MemoryRouter initialEntries={['/discover/million']}>
          <MillionPlaylistsPage />
        </MemoryRouter>
      </SessionProvider>
    </QueryClientProvider>,
  )
  return requested
}

it('只显示百万播放歌单并跳过重复页，下一页失败可在原地重试', async () => {
  const first = playlist('1', '刚好一百万', 1_000_000)
  const next = playlist('2', '下一张热播歌单', 2_000_001)
  const unknown = playlist('3', '播放量未知')
  const low = playlist('4', '还没到一百万', 999_999)
  let attempts = 0
  const requested = renderPage((page) => {
    if (page === 1) return catalogPage([first, unknown, low, first], true)
    if (page === 2) return catalogPage([first, unknown], true)
    if (++attempts === 1) return Response.json({ error: { message: '目录暂不可用' } }, { status: 503 })
    return catalogPage([next, first], false)
  })

  expect(screen.getByRole('link', { name: '返回发现' })).toHaveAttribute('href', '/discover')
  const existing = await screen.findByRole('link', { name: '打开歌单 刚好一百万' })
  expect(existing).toHaveAttribute('href', '/playlists/wy%3A1')
  expect(screen.getAllByRole('link', { name: '打开歌单 刚好一百万' })).toHaveLength(1)
  expect(screen.queryByText('播放量未知')).toBeNull()
  expect(screen.queryByText('还没到一百万')).toBeNull()
  expect(requested).toEqual([1])

  fireEvent.click(screen.getByRole('button', { name: '加载更多' }))
  expect(await screen.findByRole('alert')).toHaveTextContent('加载下一页失败')
  expect(screen.getByRole('link', { name: '打开歌单 刚好一百万' })).toBe(existing)
  fireEvent.click(screen.getByRole('button', { name: '重试加载更多' }))
  await screen.findByRole('link', { name: '打开歌单 下一张热播歌单' })
  expect(screen.getByRole('link', { name: '打开歌单 刚好一百万' })).toBe(existing)
  expect(screen.queryByRole('button', { name: '加载更多' })).toBeNull()
  expect(requested).toEqual([1, 2, 3, 2, 3])
})

it('首屏跳过播放量不达标的页，最多查询六页', async () => {
  const requested = renderPage((page) =>
    catalogPage(
      page === 6 ? [playlist('6', '第六页找到的歌单', 1_000_001)] : [playlist(String(page), '播放量未知')],
      true,
    ),
  )
  await screen.findByRole('link', { name: '打开歌单 第六页找到的歌单' })
  expect(requested).toEqual([1, 2, 3, 4, 5, 6])
  expect(screen.queryByRole('button', { name: '加载更多' })).toBeNull()
})
