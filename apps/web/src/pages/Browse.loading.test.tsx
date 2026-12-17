import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { Link, MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, expect, it, vi } from 'vitest'
import type { Collection } from '../lib/types'
import { DiscoverPage } from './Browse'
import { PlaylistsPage } from './Playlists'
import { ChartsPage } from './Leaderboard'

const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: 30_000 } } })

afterEach(() => {
  cleanup()
  client.clear()
  vi.unstubAllGlobals()
})

function pendingResponse() {
  let resolve!: (response: Response) => void
  const promise = new Promise<Response>((finish) => {
    resolve = finish
  })
  return { promise, resolve }
}

const collection = (id: string, title: string): Collection => ({
  id: `wy:${id}`,
  providerId: 'wy',
  title,
  category: '榜单',
  coverUrl: '',
  description: '',
  trackCount: 3,
})

function renderBrowse(path = '/') {
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <nav aria-label="测试导航">
          <Link to="/">打开排行榜页</Link>
          <Link to="/discover">打开发现页</Link>
          <Link to="/playlists">打开歌单页</Link>
        </nav>
        <Routes>
          <Route path="/" element={<ChartsPage />} />
          <Route path="/discover" element={<DiscoverPage />} />
          <Route path="/playlists" element={<PlaylistsPage />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

it('三个目录首载沿用真实网格，切回已有缓存的发现页直接显示内容', async () => {
  const charts = pendingResponse()
  const discover = pendingResponse()
  const playlists = pendingResponse()
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) => {
      const path = new URL(url, 'http://localhost').pathname
      if (path === '/api/v1/providers')
        return Promise.resolve(Response.json([{ id: 'wy', name: '网抑云', enabled: true }]))
      if (path === '/api/v1/charts') return charts.promise
      if (path === '/api/v1/recommendations/daily') return discover.promise
      if (path === '/api/v1/playlists') return playlists.promise
      if (path === '/api/v1/playlist-categories') return Promise.resolve(Response.json({ categories: [] }))
      return Promise.resolve(Response.json([]))
    }),
  )

  const { container } = renderBrowse()
  expect(container.querySelectorAll('.board-peak')).toHaveLength(3)
  expect(container.querySelectorAll('.board-peak .board-song')).toHaveLength(9)
  expect(container.querySelector('.query-skeleton .board-tile')).toBeInTheDocument()
  expect(container.querySelector('.query-skeleton :is(button,a)')).toBeNull()
  const chart = collection('chart', '测试综合榜')
  await act(async () => {
    charts.resolve(Response.json([chart]))
  })
  await screen.findByRole('link', { name: '打开榜单 ' + chart.title })

  fireEvent.click(screen.getByRole('link', { name: '打开发现页' }))
  expect(screen.getByRole('link', { name: '歌单广场' })).toBeVisible()
  const shelf = screen.getByRole('region', { name: '推荐精选歌单' })
  expect(shelf.querySelectorAll('.collection-skeleton.collection-grid .collection-art')).toHaveLength(6)
  const refresh = within(shelf).getByRole('button', { name: '刷新发现推荐' })
  expect(within(shelf).getAllByRole('button')).toEqual([refresh])
  expect(within(shelf).getByRole('link', { name: '查看更多' })).toHaveAttribute('href', '/playlists')
  await act(async () =>
    discover.resolve(
      Response.json({
        tracks: [],
        playlists: [collection('daily', '每日歌单')],
        unavailableSources: ['kw'],
        personalized: false,
        reason: '',
      }),
    ),
  )
  await within(shelf).findByRole('link', { name: '打开歌单 每日歌单' })
  expect(refresh).toBeEnabled()
  expect(within(shelf).queryByRole('button', { name: /推荐说明|推荐状态/ })).toBeNull()

  fireEvent.click(screen.getByRole('link', { name: '打开歌单页' }))
  expect(screen.getByRole('button', { name: '选择歌单分类' })).toBeVisible()
  expect(container.querySelector('.playlists-page .catalog-header .chrome-backdrop')).toHaveAttribute(
    'aria-hidden',
    'true',
  )
  expect(container.querySelectorAll('.playlist-section .collection-skeleton .collection-item')).toHaveLength(
    24,
  )
  expect(screen.queryByRole('navigation', { name: '歌单分页' })).toBeNull()
  expect(
    container.querySelector('.playlist-section .collection-skeleton .collection-art-link'),
  ).toBeInTheDocument()
  await act(async () => playlists.resolve(Response.json([collection('directory', '歌单目录样本')])))
  await screen.findByRole('link', { name: '打开歌单 歌单目录样本' })
  expect(container.querySelector('.query-skeleton')).not.toBeInTheDocument()

  fireEvent.click(screen.getByRole('link', { name: '打开发现页' }))
  expect(screen.getByRole('link', { name: '打开歌单 每日歌单' })).toBeVisible()
  expect(container.querySelector('.query-skeleton')).not.toBeInTheDocument()
})

it('小屏发现横排在不足两屏时一次翻到底，不触发链接并能翻回起始处', () => {
  client.setQueryData(['/recommendations/daily'], { tracks: [], playlists: [] })
  client.setQueryData(['/audiobooks/ranks/13?tagId=27&page=1'], { items: [] })
  client.setQueryData(['/audiobooks/home'], { channels: [] })
  const { container } = renderBrowse('/discover')
  const row = container.querySelector<HTMLElement>('.discover-scroll')!
  const scrollBy = vi.fn()
  Object.defineProperties(row, {
    clientWidth: { value: 320 },
    scrollWidth: { value: 535 },
    scrollBy: { value: scrollBy },
  })
  fireEvent.scroll(row)
  const left = screen.getByRole('button', { name: '发现推荐向左翻页' })
  const right = screen.getByRole('button', { name: '发现推荐向右翻页' })
  expect(left).toBeDisabled()
  fireEvent.click(right)
  expect(scrollBy).toHaveBeenCalledWith({ left: 320 })
  row.scrollLeft = 215
  fireEvent.scroll(row)
  expect(right).toBeDisabled()
  fireEvent.click(left)
  expect(scrollBy).toHaveBeenLastCalledWith({ left: -320 })
  expect(screen.getByRole('link', { name: '百万热播' })).toBeVisible()
})

it('发现请求失败时保留导航卡片和推荐区，在原位置显示重试', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => Response.json({ error: { message: '推荐暂时无法读取' } }, { status: 500 })),
  )
  renderBrowse('/discover')
  const shortcut = screen.getByRole('link', { name: '歌单广场' })
  const shelf = screen.getByRole('region', { name: '推荐精选歌单' })
  expect(await within(shelf).findByRole('alert')).toHaveTextContent('推荐暂时无法读取')
  expect(within(shelf).getByRole('button', { name: '重试' })).toBeVisible()
  expect(screen.getByRole('link', { name: '歌单广场' })).toBe(shortcut)
  expect(shelf.querySelector('.query-skeleton')).not.toBeInTheDocument()
})

it('排行榜在同一顶栏切换平台，Esc 退出后焦点回到入口', () => {
  client.setQueryData(['/providers'], [{ id: 'kw', name: '酷沃', enabled: true }])
  client.setQueryData(['/charts?source=kw'], [])
  const { container } = renderBrowse('/?source=kw')
  const bar = container.querySelector('.catalog-header')
  const backdrop = bar?.querySelector('.chrome-backdrop')
  expect(backdrop).toHaveAttribute('aria-hidden', 'true')
  const title = screen.getByRole('heading', { name: /官方榜/ })
  expect(bar).toHaveClass('chrome-strip')
  const trigger = () => screen.getByRole('button', { name: '切换平台，当前酷我音乐' })
  fireEvent.click(trigger())
  const active = screen.getByRole('button', { name: '酷我音乐', pressed: true })
  expect(screen.queryByRole('button', { name: '取消切换平台' })).toBeNull()
  expect(active).toHaveFocus()
  expect(bar).toContainElement(title)
  expect(bar?.querySelector('.chrome-backdrop')).toBe(backdrop)
  fireEvent.keyDown(active, { key: 'Escape' })
  expect(trigger()).toHaveFocus()
  expect(screen.queryByRole('group', { name: '选择榜单平台' })).toBeNull()
  fireEvent.click(trigger())
  fireEvent.blur(screen.getByRole('button', { name: '酷我音乐', pressed: true }), {
    relatedTarget: document.body,
  })
  expect(trigger()).toBeVisible()
  expect(screen.queryByRole('group', { name: '选择榜单平台' })).toBeNull()
})

it('主榜单独重试，不影响同屏其他榜单，快速换平台不会被迟到的旧目录覆盖', async () => {
  client.setQueryData(
    ['/providers'],
    ['wy', 'kw', 'kg'].map((id) => ({ id, name: id, enabled: true })),
  )
  const old = pendingResponse()
  const first = collection('one', '主榜一')
  const second = collection('two', '主榜二')
  let attempts = 0
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string) => {
      const url = new URL(input, 'http://localhost')
      if (url.pathname === '/api/v1/charts') {
        const source = url.searchParams.get('source')
        if (source === 'kg') return old.promise
        return Response.json(source === 'wy' ? [collection('wy-new', '新平台主榜')] : [first, second])
      }
      if (url.pathname.endsWith('%3Aone') && ++attempts === 1) return Response.json({}, { status: 503 })
      return Response.json({ tracks: [] })
    }),
  )
  renderBrowse('/?source=kw')
  const retry = await screen.findByRole('button', { name: /榜单数据暂不可用/ }, { timeout: 2500 })
  const stable = screen.getByRole('link', { name: '打开榜单 主榜二' })
  fireEvent.click(retry)
  await waitFor(() => expect(screen.getAllByText('榜单暂无歌曲')).toHaveLength(2))
  expect(screen.getByRole('link', { name: '打开榜单 主榜二' })).toBe(stable)
  expect(attempts).toBe(2)
  const choose = (name: string) => {
    fireEvent.click(screen.getByRole('button', { name: /切换平台，当前/ }))
    fireEvent.click(screen.getByRole('button', { name }))
  }
  try {
    choose('酷狗音乐')
    expect(screen.queryByText('主榜二')).toBeNull()
    choose('网易云音乐')
    await screen.findByRole('link', { name: '打开榜单 新平台主榜' })
    await act(async () => old.resolve(Response.json([collection('old', '上一平台主榜')])))
    expect(screen.queryByText('上一平台主榜')).toBeNull()
    expect(screen.getByRole('link', { name: '打开榜单 新平台主榜' })).toBeVisible()
  } finally {
    localStorage.removeItem('melora.leaderboard.platform')
  }
})
