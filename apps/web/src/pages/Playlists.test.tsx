import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router'
import { afterEach, expect, it, vi } from 'vitest'
import { queryClient } from '../lib/api'
import { useUI } from '../stores/ui'
import { PlaylistsPage } from './Playlists'

afterEach(() => {
  cleanup()
  queryClient.clear()
  useUI.setState({ toast: null })
  localStorage.removeItem('melora.playlists')
  vi.unstubAllGlobals()
})

function show(
  path: string,
  read: (url: URL) => Response,
  readCategories = (source: string) => {
    const tag = { id: source + ':category_12', name: '经典', group: '主题' }
    return Response.json({ categories: source === 'kg' ? [{ ...tag, group: '热门' }, tag] : [tag] })
  },
) {
  HTMLDialogElement.prototype.showModal = function () {
    this.setAttribute('open', '')
  }
  HTMLDialogElement.prototype.close = function () {
    this.removeAttribute('open')
  }
  queryClient.setDefaultOptions({ queries: { retry: false, staleTime: 30_000 } })
  queryClient.setQueryData(
    ['/providers'],
    ['wy', 'kg', 'kw', 'mg', 'tx'].map((id) => ({ id, name: id, enabled: true })),
  )
  const requests: URLSearchParams[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (value: string) => {
      const url = new URL(value, 'http://localhost')
      if (url.pathname === '/api/v1/playlist-categories') {
        return readCategories(url.searchParams.get('source') || '')
      }
      requests.push(url.searchParams)
      return read(url)
    }),
  )
  render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[path]}>
        <PlaylistsPage />
      </MemoryRouter>
    </QueryClientProvider>,
  )
  return requests
}
const card = (title: string) => ({
  artist: '测试作者',
  playCountLabel: '429496.7万',
  id: 'kw:playlist_' + title,
  providerId: 'kw',
  title,
  coverUrl: '',
  trackCount: 0,
})
const button = (name: string) => screen.getByRole('button', { name })
const click = (name: string) => fireEvent.click(button(name))

it('旧聚合地址仅访问默认平台。切分类与平台保留排序偏好，只向支持的目录发送排序', async () => {
  const requests = show('/playlists?source=all&category=all&page=1', (url) =>
    Response.json([card(url.search)]),
  )
  const expectLast = async (source: string, category: string, sort: string | null) => {
    await waitFor(() =>
      expect(Object.fromEntries(requests.at(-1) ?? [])).toEqual({
        source,
        category,
        page: '1',
        ...(sort ? { sort } : {}),
      }),
    )
  }
  await expectLast('kw', 'all', 'hot')
  expect(button('最热')).toHaveAttribute('aria-pressed', 'true')
  click('最新')
  await expectLast('kw', 'all', 'new')
  click('选择歌单分类')
  const sheet = screen.getByRole('dialog', { name: '酷我音乐歌单分类' })
  expect(within(sheet).queryByRole('button', { name: '酷狗音乐' })).toBeNull()
  click('经典')
  await expectLast('kw', 'kw:category_12', null)
  expect(screen.queryByRole('group', { name: '歌单排序' })).toBeNull()
  click('切换平台，当前酷我音乐')
  expect(screen.queryByRole('button', { name: '聚合' })).toBeNull()
  click('酷狗音乐')
  await expectLast('kg', 'all', 'recommend')
  const kgSort = screen.getByRole('combobox', { name: '歌单排序' })
  expect(kgSort).toHaveTextContent('推荐')
  fireEvent.keyDown(kgSort, { key: 'ArrowDown' })
  expect(screen.getAllByRole('option').map((option) => option.textContent)).toEqual([
    '推荐',
    '最热',
    '最新',
    '热藏',
  ])
  fireEvent.keyDown(kgSort, { key: 'End' })
  fireEvent.keyDown(kgSort, { key: 'Enter' })
  await expectLast('kg', 'all', 'hot_collect')
  click('选择歌单分类')
  const hot = await screen.findByRole('group', { name: '热门推荐' })
  expect(within(hot).getByRole('button', { name: '经典' })).toBeVisible()
  fireEvent.click(
    within(await screen.findByRole('group', { name: '主题' })).getByRole('button', { name: '经典' }),
  )
  await expectLast('kg', 'kg:category_12', 'hot_collect')
  click('切换平台，当前酷狗音乐')
  click('咪咕音乐')
  await expectLast('mg', 'all', null)
  expect(screen.queryByRole('button', { name: '最新' })).toBeNull()
  click('切换平台，当前咪咕音乐')
  click('酷我音乐')
  expect(button('最新')).toHaveAttribute('aria-pressed', 'true')
  click('最热')
  expect(button('最热')).toHaveAttribute('aria-pressed', 'true')
  click('切换平台，当前酷我音乐')
  click('酷狗音乐')
  expect(screen.getByRole('combobox', { name: '歌单排序' })).toHaveTextContent('热藏')
  expect(button('选择歌单分类')).toHaveTextContent('经典')
  expect(requests.every((q) => q.get('source') !== 'all')).toBe(true)
})

it('酷狗分类加载失败时可回到全部歌单，详情链接保留当前排序与分类', async () => {
  localStorage.setItem('melora.playlists', 'source=kg&category=kg%3Acategory_12&sort.kg=hot_collect')
  const requests = show(
    '/playlists',
    (url) => Response.json([card(url.searchParams.get('category') === 'all' ? '全部' : '已选')]),
    () => Response.json({}, { status: 503 }),
  )
  const selected = await screen.findByRole('link', { name: '打开歌单 已选' })
  expect(selected.getAttribute('href')).toContain('?source=kg&category=kg%3Acategory_12&sort=hot_collect')
  click('选择歌单分类')
  const sheet = within(screen.getByRole('dialog', { name: '酷狗音乐歌单分类' }))
  await sheet.findByRole('button', { name: '重新加载' })
  fireEvent.click(sheet.getByRole('button', { name: '全部歌单' }))
  await screen.findByRole('link', { name: '打开歌单 全部' })
  expect(screen.getByRole('combobox', { name: '歌单排序' })).toHaveTextContent('推荐')
  expect(Object.fromEntries(requests.at(-1) ?? [])).toEqual({
    source: 'kg',
    category: 'all',
    page: '1',
    sort: 'recommend',
  })
})

it('手动刷新遇到弱网只提示一次，原有歌单保持可用', async () => {
  let offline = false
  show('/playlists?source=kw', () => {
    if (offline) throw new TypeError('Failed to fetch')
    return Response.json([card('首张')])
  })
  const first = await screen.findByRole('link', { name: '打开歌单 首张' })
  const notices: string[] = []
  const unsubscribe = useUI.subscribe(({ toast }) => {
    if (toast) notices.push(toast.message)
  })
  try {
    offline = true
    click('刷新歌单列表')
    await waitFor(() => expect(notices).toEqual(['暂时无法连接，已保留当前内容']))
    expect(screen.getByRole('link', { name: '打开歌单 首张' })).toBe(first)
  } finally {
    unsubscribe()
  }
})

it('按响应头加载短页，下一页失败可局部重试，追加时保留原卡片并去重', async () => {
  let attempts = 0
  const requests = show('/playlists?source=kw&sort=new', (url) => {
    if (url.searchParams.get('page') === '1')
      return Response.json([card('首张')], { headers: { 'X-Melora-Has-More': 'true' } })
    if (++attempts === 1) return Response.json({}, { status: 503 })
    return Response.json([card('首张'), card('新歌单')], { headers: { 'X-Melora-Has-More': 'false' } })
  })
  const first = await screen.findByRole('link', { name: '打开歌单 首张' })
  expect(first).toHaveTextContent('测试作者')
  expect(screen.getByLabelText('播放量 429496.7万 次')).toHaveTextContent('42.9亿')
  expect(first.getAttribute('href')).toContain('?source=kw&sort=new')
  click('加载更多')
  const retry = await screen.findByRole('button', { name: '加载失败，点击重试' })
  expect(useUI.getState().toast).toBeNull()
  fireEvent.click(retry)
  await screen.findByRole('link', { name: '打开歌单 新歌单' })
  expect(screen.getByRole('link', { name: '打开歌单 首张' })).toBe(first)
  expect(requests.map((q) => [q.get('page'), q.get('sort')])).toEqual([
    ['1', 'new'],
    ['2', 'new'],
    ['2', 'new'],
  ])
  expect(screen.queryByRole('button', { name: '加载更多' })).toBeNull()
})
