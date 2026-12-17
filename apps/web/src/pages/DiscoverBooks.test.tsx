import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router'
import { afterEach, expect, it, vi } from 'vitest'
import type { Collection } from '../lib/types'
import { player } from '../stores/player'
import { DiscoverBooks } from './DiscoverBooks'

const rankAPI = '/api/v1/audiobooks/ranks/13?tagId=27&page=1'
const homeAPI = '/api/v1/audiobooks/home'
const client = new QueryClient({ defaultOptions: { queries: { staleTime: 30_000, retry: false } } })

afterEach(() => {
  cleanup()
  client.clear()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

function book(id: number, meta: Partial<Collection> = {}): Collection {
  return {
    id: `kw:book_album_${id}`,
    title: `有声书 ${id}`,
    providerId: 'kw',
    coverUrl: 'https://img1.kuwo.cn/star/albumcover/180/' + id + '.jpg',
    description: '',
    category: '有声专辑',
    trackCount: 32,
    ...meta,
  }
}

function renderBooks() {
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <DiscoverBooks />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

function deferredResponse() {
  let resolve!: (response: Response) => void
  const promise = new Promise<Response>((settle) => {
    resolve = settle
  })
  return { promise, resolve }
}

it('首载保持六行骨架，完整热播榜提供真实专辑入口与直接播放', async () => {
  const pending = deferredResponse()
  const albumAPI = '/api/v1/audiobooks/albums/kw%3Abook_album_1?page=1'
  const fetchMock = vi.fn((path: string) => {
    if (path === rankAPI) return pending.promise
    if (path === albumAPI)
      return Promise.resolve(Response.json({ ...book(1), page: 1, pageSize: 100, total: 0, tracks: [] }))
    throw new Error('意外请求 ' + path)
  })
  const playDirectory = vi.spyOn(player, 'playDirectory').mockImplementation(async (_id, _title, load) => {
    await load(new AbortController().signal)
  })
  vi.stubGlobal('fetch', fetchMock)

  const { container } = renderBooks()
  const section = screen.getByRole('region', { name: '推荐听书专区' })
  expect(within(section).getByRole('link', { name: '听书广场' })).toHaveAttribute('href', '/audiobooks')
  expect(container.querySelectorAll('.query-skeleton .discover-book-row')).toHaveLength(6)
  const items = [
    book(1, { artist: '主播', trackCount: 1200 }),
    ...Array.from({ length: 7 }, (_, i) => book(i + 2)),
  ]
  await act(async () => pending.resolve(Response.json({ items })))

  const detail = await within(section).findByRole('link', { name: '打开有声专辑 有声书 1' })
  expect(detail).toHaveAttribute('href', '/audiobooks/albums/kw%3Abook_album_1')
  expect(detail).toHaveTextContent('主播 · 1,200 集')
  expect(within(section).getAllByRole('listitem')).toHaveLength(6)
  expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([rankAPI])

  fireEvent.click(within(section).getByRole('button', { name: '播放 有声书 1' }))
  await waitFor(() => expect(fetchMock).toHaveBeenCalledWith(albumAPI, expect.anything()))
  expect(playDirectory.mock.calls[0]?.slice(0, 2)).toEqual(['kw:book_album_1', '有声书 1'])
})

it('热播榜不足时按原顺序去重，再用真实专区补位', async () => {
  const fetchMock = vi.fn(async (path: string) => {
    if (path === rankAPI)
      return Response.json({ items: [book(1), book(1), book(2), null, book(8, { id: 'kw:playlist_8' })] })
    if (path === homeAPI)
      return Response.json({
        channels: [
          { sections: [{ items: [book(2), book(3, { trackCount: 0 }), book(4), book(5), book(6)] }] },
        ],
      })
    throw new Error('意外请求 ' + path)
  })
  vi.stubGlobal('fetch', fetchMock)

  renderBooks()

  await screen.findByRole('link', { name: '打开有声专辑 有声书 6' })
  const links = screen.getAllByRole('link', { name: /打开有声专辑/ })
  expect(links.map((link) => link.getAttribute('aria-label'))).toEqual(
    [1, 2, 3, 4, 5, 6].map((id) => `打开有声专辑 有声书 ${id}`),
  )
  expect(links[2]).toHaveTextContent('有声专辑')
  expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([rankAPI, homeAPI])
})

it('空专区和榜单失败时保留听书入口，局部重试后恢复书目', async () => {
  let failed = true
  const fetchMock = vi.fn(async (path: string) => {
    if (path === rankAPI)
      return failed ? Response.json({}, { status: 502 }) : Response.json({ items: [book(1)] })
    if (path === homeAPI) return Response.json({ channels: null })
    throw new Error('意外请求 ' + path)
  })
  vi.stubGlobal('fetch', fetchMock)

  renderBooks()
  const directory = screen.getByRole('link', { name: '听书广场' })
  expect(await screen.findByRole('alert')).toHaveTextContent('暂未获取听书推荐')
  failed = false
  fireEvent.click(screen.getByRole('button', { name: '重试' }))
  await screen.findByRole('link', { name: '打开有声专辑 有声书 1' })
  expect(screen.queryByRole('alert')).toBeNull()
  expect(screen.getByRole('link', { name: '听书广场' })).toBe(directory)
})

it('刷新保留已有书目与原本的控件，待新榜单返回才更新列表', async () => {
  const pending = deferredResponse()
  const items = Array.from({ length: 6 }, (_, i) => book(i + 1))
  const fetchMock = vi
    .fn((path: string) => {
      if (path === rankAPI) return pending.promise
      throw new Error('意外请求 ' + path)
    })
    .mockResolvedValueOnce(Response.json({ items }))
  vi.stubGlobal('fetch', fetchMock)

  const { container } = renderBooks()
  const trigger = screen.getByRole('button', { name: '刷新推荐听书' })
  const first = await screen.findByRole('link', { name: '打开有声专辑 有声书 1' })
  fireEvent.click(trigger)
  await waitFor(() => expect(trigger).toBeDisabled())
  expect(screen.getByRole('link', { name: '打开有声专辑 有声书 1' })).toBe(first)
  expect(container.querySelector('.query-skeleton')).toBeNull()

  await act(async () => pending.resolve(Response.json({ items: [book(7), ...items.slice(1)] })))
  await screen.findByRole('link', { name: '打开有声专辑 有声书 7' })
  expect(screen.queryByRole('link', { name: '打开有声专辑 有声书 1' })).toBeNull()
  expect(trigger).toBeEnabled()
})
