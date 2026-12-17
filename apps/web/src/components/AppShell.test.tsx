import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClientProvider } from '@tanstack/react-query'
import { Suspense, useState } from 'react'
import { Link, MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { AppShell } from './AppShell'
import { DrawerHeading, DrawerMenu } from './DrawerMenu'
import { SearchBox } from './SearchBox'
import { queryClient } from '../lib/api'
import { startInputModality } from '../lib/input-modality'
import { setPreference } from '../lib/preferences'
import { usePlayer } from '../stores/player'
import { LocalMusicPage } from '../pages/LocalMusic'

function Location() {
  const route = useLocation()
  return <output data-testid="location">{route.pathname + route.search}</output>
}

function StatefulLocation() {
  const [count, setCount] = useState(0)
  const location = useLocation()
  const navigate = useNavigate()
  return (
    <section>
      <output data-testid="stateful-location">{location.pathname}</output>
      <output data-testid="stateful-count">{count}</output>
      <button type="button" onClick={() => setCount((value) => value + 1)}>
        增加页内状态
      </button>
      <button type="button" onClick={() => navigate('/items/b')}>
        切换参数路由
      </button>
    </section>
  )
}

function mount(path = '/', { restoreDrawer = false, localMusicEnabled = true } = {}) {
  const entries = restoreDrawer ? [path, { pathname: path, state: { navigationDrawer: true } }] : [path]
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={entries}>
        <Routes>
          <Route element={<AppShell localMusicEnabled={localMusicEnabled} />}>
            <Route
              path="/search"
              element={
                <>
                  <DrawerMenu />
                  <SearchBox onPlatform={vi.fn()} onRepeat={vi.fn()} />
                  <Location />
                </>
              }
            />
            <Route
              path="/local-music"
              element={
                <>
                  <LocalMusicPage />
                  <Location />
                </>
              }
            />
            <Route
              path="*"
              element={
                <>
                  <DrawerHeading title="当前页面" />
                  <Location />
                </>
              }
            />
          </Route>
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

function mountStatefulRoute() {
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={['/items/a']}>
        <Routes>
          <Route element={<AppShell />}>
            <Route path="items/:id" element={<StatefulLocation />} />
          </Route>
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

beforeEach(() => {
  queryClient.clear()
  Object.defineProperty(HTMLElement.prototype, 'scrollTo', { configurable: true, value: vi.fn() })
  usePlayer.setState(usePlayer.getInitialState())
  queryClient.setQueryData(['/auth/session'], { authenticated: true, required: false })
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => new Response('[]', { headers: { 'Content-Type': 'application/json' } })),
  )
})
afterEach(() => {
  cleanup()
  setPreference('startup', '/')
  queryClient.clear()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})
it('主导航直达下载和设置，不保留重复的更多菜单或标题栏', () => {
  const { container } = mount()
  expect(screen.queryByRole('button', { name: '更多' })).not.toBeInTheDocument()
  expect(container.querySelector('#more-menu,.header-tools,.desk-heading')).toBeNull()
  expect(screen.getByRole('link', { name: '下载任务' })).toHaveAttribute('href', '/downloads')
  expect(screen.getByRole('link', { name: '设置' })).toHaveAttribute('href', '/settings')
})
it('服务器目录未授权时隐藏下载任务导航', () => {
  queryClient.setQueryData(['/auth/session'], {
    authenticated: true,
    required: false,
    downloadMode: 'browser',
  })
  mount()
  expect(screen.queryByRole('link', { name: '下载任务' })).toBeNull()
  expect(screen.getByRole('link', { name: '设置' })).toBeVisible()
})

it('服务器目录已授权时，浏览器方式仍可管理已有下载任务', () => {
  queryClient.setQueryData(['/auth/session'], {
    authenticated: true,
    required: false,
    deployMode: 'cloud',
    downloadMode: 'browser',
    serverDownloads: true,
  })
  mount()
  expect(screen.getByRole('link', { name: '下载任务' })).toHaveAttribute('href', '/downloads')
})

function phone() {
  const media = Object.assign(new EventTarget(), { matches: true })
  vi.stubGlobal('matchMedia', (query: string) =>
    query.includes('800px') ? media : Object.assign(new EventTarget(), { matches: false }),
  )
  return media
}
const openMenu = () => fireEvent.click(screen.getByRole('button', { name: '打开侧栏' }))
const mainNav = () => screen.getByRole('navigation', { name: '主导航' })
const logo = () => screen.getByRole('link', { name: /乐屿 Melora 首页/ })

it('关闭本地音乐后侧栏隐藏本地歌曲，保留我的列表', () => {
  phone()
  mount('/', { localMusicEnabled: false })
  openMenu()
  expect(within(mainNav()).queryByRole('link', { name: '本地歌曲' })).toBeNull()
  expect(within(mainNav()).getByRole('link', { name: '我的列表' })).toBeVisible()
})

it('小屏从侧栏打开我的列表上方的本地歌曲入口', () => {
  phone()
  mount()
  openMenu()
  const local = within(mainNav()).getByRole('link', { name: '本地歌曲' })
  expect(local.nextElementSibling).toHaveAccessibleName('我的列表')
  fireEvent.click(local, { detail: 1 })
  expect(screen.getByTestId('location')).toHaveTextContent('/local-music')
  expect(screen.getByRole('main')).not.toHaveAttribute('inert')
  expect(screen.getByRole('main')).toHaveFocus()
})

it('Logo 随首页设置即时更新，排行榜始终独立可达', () => {
  mount('/settings')
  expect(logo()).toHaveAttribute('href', '/')
  act(() => {
    setPreference('startup', '/discover')
  })
  expect(logo()).toHaveAttribute('href', '/discover')
  expect(logo()).toHaveAccessibleName('乐屿 Melora 首页，发现')
  fireEvent.click(logo())
  expect(screen.getByTestId('location').textContent).toBe('/discover')
  fireEvent.click(within(mainNav()).getByRole('link', { name: '排行榜' }))
  expect(screen.getByTestId('location').textContent).toBe('/')
})

it('小屏在首页点击 Logo 收起抽屉，平滑回顶并保留搜索内容', () => {
  phone()
  setPreference('startup', '/search')
  mount('/search?q=原词&source=kw')
  const input = screen.getByRole('textbox', { name: '搜索关键词' })
  fireEvent.change(input, { target: { value: '保留草稿' } })
  const main = screen.getByRole('main')
  main.scrollTop = 408
  vi.mocked(main.scrollTo).mockClear()
  openMenu()
  fireEvent.click(logo())
  expect(main).not.toHaveAttribute('inert')
  expect(screen.getByTestId('location').textContent).toBe('/search?q=原词&source=kw')
  expect(input).toHaveValue('保留草稿')
  expect(main.scrollTo).toHaveBeenCalledExactlyOnceWith({ top: 0, behavior: 'smooth' })
})

it('首页为我的列表时从最近播放回到总览；减少动态效果时直接回顶', () => {
  setPreference('startup', '/library')
  vi.stubGlobal('matchMedia', (query: string) =>
    Object.assign(new EventTarget(), { matches: query.includes('reduced-motion') }),
  )
  mount('/library?tab=history')
  fireEvent.click(logo())
  expect(screen.getByTestId('location').textContent).toBe('/library')
  fireEvent.click(logo())
  expect(screen.getByRole('main').scrollTo).toHaveBeenLastCalledWith({ top: 0, behavior: 'auto' })
})

it('小屏复用侧栏，切页不重建播放器或滚动容器，发现页保留标题材质', () => {
  phone()
  const { container } = mount('/discover')
  const main = screen.getByRole('main')
  const player = container.querySelector('.mini-player')
  expect(main.querySelector('.drawer-heading .chrome-backdrop')).toHaveAttribute('aria-hidden', 'true')
  expect(screen.queryByRole('navigation', { name: '主导航' })).toBeNull()
  const original = container.querySelector('.main-nav')
  for (const name of ['排行榜', '发现', '搜索']) {
    openMenu()
    expect(mainNav()).toBe(original)
    expect(main).toHaveAttribute('inert')
    expect(mainNav().querySelector('.active')).toHaveFocus()
    fireEvent.click(within(mainNav()).getByRole('link', { name }))
    expect(main).not.toHaveAttribute('inert')
    expect(screen.getByRole('main')).toBe(main)
    expect(container.querySelector('.mini-player')).toBe(player)
    expect(container.querySelector('.app-header')).toHaveAttribute('inert')
  }
})
it('正文右滑打开导航，侧栏左滑收起，关闭后不暴露遮罩按钮', () => {
  phone()
  const { container } = mount('/discover')
  const main = screen.getByRole('main')
  const touch = { pointerType: 'touch', pointerId: 1, isPrimary: true, button: 0, clientY: 80 }
  fireEvent.pointerDown(main, { ...touch, clientX: 48 })
  fireEvent.pointerMove(main, { ...touch, clientX: 155 })
  expect(container.querySelector('.drawer-track')).toHaveStyle('transform: translate3d(107px, 0, 0)')
  fireEvent.pointerUp(main, { ...touch, clientX: 160 })
  const sidebar = mainNav()
  expect(screen.getByRole('button', { name: '关闭侧栏' })).toBeEnabled()
  fireEvent.pointerDown(sidebar, { ...touch, clientX: 170 })
  fireEvent.pointerMove(sidebar, { ...touch, clientX: 40 })
  fireEvent.pointerUp(sidebar, { ...touch, clientX: 30 })
  expect(screen.queryByRole('button', { name: '关闭侧栏' })).toBeNull()
  expect(main).not.toHaveAttribute('inert')
  expect(main).toHaveFocus()
})

it('触摸打开侧栏仍转移焦点，键盘接手后恢复焦点轮廓', () => {
  phone()
  const stop = startInputModality()
  try {
    mount()
    const trigger = screen.getByRole('button', { name: '打开侧栏' })
    fireEvent.pointerDown(trigger, { pointerType: 'touch', button: 0, isPrimary: true })
    fireEvent.click(trigger, { detail: 1 })
    const active = within(mainNav()).getByRole('link', { name: '排行榜' })
    expect(active).toHaveFocus()
    expect(document.documentElement).toHaveAttribute('data-pointer-input')

    fireEvent.keyDown(active, { key: 'Shift', shiftKey: true })
    expect(document.documentElement).toHaveAttribute('data-pointer-input')
    fireEvent.keyDown(active, { key: 'Tab', shiftKey: true })
    expect(document.documentElement).not.toHaveAttribute('data-pointer-input')
    expect(active).toHaveFocus()
  } finally {
    stop()
  }
})

it('本地歌曲列表保留纵向和索引手势，只有正文横滑打开侧栏', () => {
  phone()
  queryClient.setQueryData(['/local-music'], {
    configured: true,
    tracks: [
      {
        id: 'local:' + '1'.repeat(64),
        title: '阿尔法',
        artist: '测试歌手',
        album: '',
        duration: 180,
        providerId: 'local',
        coverUrl: '',
        qualities: [],
        canDownload: true,
        fileName: '阿尔法.flac',
        modifiedAt: 1,
        size: 1024,
      },
    ],
  })
  mount('/local-music')
  const main = screen.getByRole('main')
  const list = screen.getByRole('list', { name: '本地歌曲列表' })
  const row = within(list).getByRole('button', { name: '播放 阿尔法' })
  const index = screen.getByRole('button', { name: '跳到 A 组' })
  const touch = { pointerType: 'touch', pointerId: 1, isPrimary: true, button: 0 }
  list.scrollTop = 72
  fireEvent.pointerDown(row, { ...touch, clientX: 70, clientY: 180 })
  fireEvent.pointerMove(row, { ...touch, clientX: 74, clientY: 90 })
  fireEvent.pointerUp(row, { ...touch, clientX: 74, clientY: 90 })
  fireEvent.pointerDown(index, { ...touch, clientX: 90, clientY: 130 })
  fireEvent.pointerMove(index, { ...touch, clientX: 250, clientY: 130 })
  fireEvent.pointerUp(index, { ...touch, clientX: 250, clientY: 130 })
  expect(screen.queryByRole('navigation', { name: '主导航' })).toBeNull()
  expect(list.scrollTop).toBe(72)

  fireEvent.pointerDown(row, { ...touch, clientX: 70, clientY: 180 })
  fireEvent.pointerMove(row, { ...touch, clientX: 235, clientY: 182 })
  fireEvent.pointerUp(row, { ...touch, clientX: 235, clientY: 182 })
  expect(within(mainNav()).getByRole('link', { name: '本地歌曲' })).toHaveFocus()
  const dismiss = screen.getByRole('button', { name: '关闭侧栏' })
  fireEvent.pointerDown(dismiss, { ...touch, clientX: 330, clientY: 182 })
  fireEvent.pointerUp(dismiss, { ...touch, clientX: 330, clientY: 182 })
  fireEvent.click(dismiss, { detail: 1 })
  expect(main).toHaveFocus()
  expect(list.scrollTop).toBe(72)
  expect(screen.getByTestId('location')).toHaveTextContent('/local-music')

  openMenu()
  fireEvent.keyDown(document, { key: 'Escape' })
  expect(screen.getByRole('button', { name: '打开侧栏' })).toHaveFocus()
})
it('刷新时恢复已展开的侧栏和当前项，不自动聚焦，键盘仍可关闭和再次打开', () => {
  phone()
  mount('/settings', { restoreDrawer: true })
  const settings = within(mainNav()).getByRole('link', { name: '设置' })
  expect(settings).toHaveAttribute('aria-current', 'page')
  expect(settings).toHaveClass('active')
  expect(settings).not.toHaveFocus()

  fireEvent.keyDown(document, { key: 'Escape' })
  expect(screen.getByRole('button', { name: '打开侧栏' })).toHaveFocus()
  openMenu()
  expect(settings).toHaveFocus()
})

it.each(['.main-nav', '.side-column'])('聚焦折叠侧栏只滚动 %s 并保留正文位置', (selector) => {
  phone()
  const { container } = mount('/settings')
  const main = screen.getByRole('main')
  main.scrollTop = 355
  vi.mocked(main.scrollTo).mockClear()
  const scroller = container.querySelector<HTMLElement>(selector)!
  Object.defineProperties(scroller, {
    clientHeight: { value: 95 },
    scrollHeight: { value: 300 },
  })
  const link = scroller.querySelector<HTMLElement>('.active')!
  vi.spyOn(link, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 130, 170, 44))
  vi.spyOn(scroller, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 180, 95))
  const documentScroll = vi.fn()
  link.scrollIntoView = documentScroll

  openMenu()
  expect(link).toHaveFocus()
  expect(scroller.scrollTop).toBe(79)
  expect(documentScroll).not.toHaveBeenCalled()
  fireEvent.click(screen.getByRole('button', { name: '关闭侧栏' }))
  expect(screen.getByRole('button', { name: '打开侧栏' })).toHaveFocus()
  expect(main.scrollTop).toBe(355)
  expect(main.scrollTo).not.toHaveBeenCalled()
})

it('空白处、Esc 和返回关闭侧栏，保留查询、草稿与阅读位置', () => {
  phone()
  const { container } = mount('/search?q=原词&source=kw')
  const input = screen.getByRole('textbox', { name: '搜索关键词' })
  fireEvent.change(input, { target: { value: '未提交的词' } })
  const main = screen.getByRole('main')
  main.scrollTop = 355
  vi.mocked(main.scrollTo).mockClear()
  for (const close of [
    () => fireEvent.click(screen.getByRole('button', { name: '关闭侧栏' })),
    () => fireEvent.keyDown(document, { key: 'Escape' }),
    () => fireEvent.click(within(mainNav()).getByRole('link', { name: '搜索' })),
  ]) {
    openMenu()
    expect(container.querySelector('.app-shell')).toHaveAttribute('data-drawer-open', 'true')
    close()
    expect(screen.getByTestId('location')).toHaveTextContent('/search?q=原词&source=kw')
    expect(container.querySelector('.app-shell')).toHaveAttribute('data-drawer-open', 'false')
    expect(input).toHaveValue('未提交的词')
    expect(main.scrollTo).not.toHaveBeenCalled()
    expect(main.scrollTop).toBe(355)
  }
  expect(input).toHaveFocus()
})
it('系统返回先收起导航，通过抽屉跳转后返回不会重新打开', () => {
  phone()
  function Back() {
    const nav = useNavigate()
    return <button onClick={() => nav(-1)}>系统返回</button>
  }
  render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={['/playlists', '/discover']}>
        <Back />
        <Routes>
          <Route element={<AppShell />}>
            <Route
              path="*"
              element={
                <>
                  <DrawerHeading title="当前页面" />
                  <Location />
                </>
              }
            />
          </Route>
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  )
  const back = () => fireEvent.click(screen.getByRole('button', { name: '系统返回' }))
  openMenu()
  back()
  expect(screen.getByTestId('location')).toHaveTextContent('/discover')
  openMenu()
  fireEvent.click(within(mainNav()).getByRole('link', { name: '听书' }))
  expect(screen.getByTestId('location')).toHaveTextContent('/audiobooks')
  back()
  expect(screen.queryByRole('navigation', { name: '主导航' })).toBeNull()
  expect(screen.getByTestId('location')).toHaveTextContent('/discover')
  back()
  expect(screen.getByTestId('location')).toHaveTextContent('/playlists')
})
it('侧栏展开时跨过宽屏断点，切回手机仍是关闭态', () => {
  const media = phone()
  mount('/discover')
  openMenu()
  function change(matches: boolean) {
    act(() => {
      media.matches = matches
      media.dispatchEvent(new Event('change'))
    })
  }
  change(false)
  expect(mainNav()).toBeVisible()
  expect(screen.getByRole('main')).not.toHaveAttribute('inert')
  expect(screen.queryByRole('button', { name: '打开侧栏' })).toBeNull()
  change(true)
  expect(screen.getByRole('button', { name: '打开侧栏' })).toHaveAttribute('aria-expanded', 'false')
})
it('Ctrl+K 进入搜索页，保留键盘搜索和清空后的焦点', async () => {
  mount()
  fireEvent.keyDown(document, { key: 'k', ctrlKey: true })
  const input = await screen.findByRole('textbox', { name: '搜索关键词' })
  await waitFor(() => expect(input).toHaveFocus())
  expect(input).toHaveAttribute('enterkeyhint', 'search')
  fireEvent.change(input, { target: { value: '海风' } })
  fireEvent.click(screen.getByRole('button', { name: '清除关键词' }))
  expect(input).toHaveValue('')
  expect(input).toHaveFocus()
})
it('搜索提交保留来源与类型、去掉旧分页', async () => {
  mount('/search?q=海风&source=kw&type=album&page=3')
  const input = screen.getByRole('textbox', { name: '搜索关键词' })
  expect(input).toHaveValue('海风')
  fireEvent.change(input, { target: { value: '  夜航  ' } })
  fireEvent.submit(screen.getByRole('search'))
  const destination = new URL(screen.getByTestId('location').textContent!, 'https://fixture.invalid')
  expect(Object.fromEntries(destination.searchParams)).toEqual({ q: '夜航', source: 'kw', type: 'album' })
})

it('上一条搜索导航延后提交时保留新草稿，浏览器后退仍同步关键词', async () => {
  let ready = false
  let release!: () => void
  const pending = new Promise<void>((resolve) => {
    release = resolve
  })
  function DelayedShell() {
    const location = useLocation()
    if (new URLSearchParams(location.search).get('q') === '海岸' && !ready) throw pending
    return <AppShell />
  }
  function Result() {
    const nav = useNavigate()
    return (
      <>
        <SearchBox onPlatform={vi.fn()} onRepeat={vi.fn()} />
        <Location />
        <button onClick={() => nav(-1)}>返回上次搜索</button>
      </>
    )
  }
  render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={['/search?q=Joplin&type=playlist']}>
        <Suspense fallback={<p>切换搜索</p>}>
          <Routes>
            <Route element={<DelayedShell />}>
              <Route path="/search" element={<Result />} />
            </Route>
          </Routes>
        </Suspense>
      </MemoryRouter>
    </QueryClientProvider>,
  )
  const form = screen.getByRole('search', { name: '全局搜索' })
  const input = within(form).getByRole('textbox', { name: '搜索关键词' })
  fireEvent.change(input, { target: { value: '海岸' } })
  fireEvent.submit(form)
  expect(screen.getByTestId('location')).toHaveTextContent('/search?q=Joplin&type=playlist')
  fireEvent.change(input, { target: { value: 'NO_MATCH_24680' } })

  await act(async () => {
    ready = true
    release()
  })
  expect(screen.getByTestId('location')).toHaveTextContent('/search?q=%E6%B5%B7%E5%B2%B8&type=playlist')
  expect(input).toHaveValue('NO_MATCH_24680')
  fireEvent.submit(form)
  expect(screen.getByTestId('location')).toHaveTextContent('/search?q=NO_MATCH_24680&type=playlist')
  fireEvent.change(input, { target: { value: '未提交' } })
  fireEvent.click(screen.getByRole('button', { name: '返回上次搜索' }))
  expect(input).toHaveValue('海岸')
})

it('切换主导航时保留同一导航栏、内容容器和底部播放器', () => {
  const { container } = mount()
  const nav = screen.getByRole('navigation', { name: '主导航' })
  for (const link of within(nav).getAllByRole('link')) {
    expect(link).not.toHaveAttribute('title')
    expect(link).toHaveAttribute('data-tooltip', link.getAttribute('aria-label'))
    const icon = link.querySelector('.nav-symbol')
    expect(icon).toHaveAttribute('aria-hidden', 'true')
    expect(icon).not.toHaveAttribute('style')
    expect(icon?.querySelector('svg')).toHaveAttribute('stroke', 'currentColor')
  }
  const main = screen.getByRole('main')
  const player = container.querySelector('.mini-player')
  expect(player).toBeInTheDocument()
  for (const name of ['我的列表', '下载任务', '设置', '搜索']) {
    const link = within(nav).getByRole('link', { name })
    fireEvent.click(link)
    expect(link).toHaveAttribute('aria-current', 'page')
    expect(screen.getByRole('main')).toBe(main)
    expect(container.querySelector('.mini-player')).toBe(player)
    expect(main).not.toBeEmptyDOMElement()
  }
})

it('参数路由切换时保留页内状态，并在绘制前复位主内容滚动', () => {
  mountStatefulRoute()
  fireEvent.click(screen.getByRole('button', { name: '增加页内状态' }))
  expect(screen.getByTestId('stateful-count')).toHaveTextContent('1')

  fireEvent.click(screen.getByRole('button', { name: '切换参数路由' }))

  expect(screen.getByTestId('stateful-location')).toHaveTextContent('/items/b')
  expect(screen.getByTestId('stateful-count')).toHaveTextContent('1')
  expect(HTMLElement.prototype.scrollTo).toHaveBeenCalledTimes(2)
})

it('从歌单详情返回时保留浏览位置，跳到其他主导航后从首屏开始', () => {
  render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={['/playlists']}>
        <Routes>
          <Route element={<AppShell />}>
            <Route path="*" element={<Link to="/playlists/wy%3A1">歌单条目</Link>} />
          </Route>
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  )
  const main = screen.getByRole('main')
  main.scrollTop = 415
  fireEvent.scroll(main)
  fireEvent.click(screen.getByRole('link', { name: '歌单条目' }))
  expect(HTMLElement.prototype.scrollTo).toHaveBeenLastCalledWith(0, 0)
  fireEvent.click(screen.getByRole('link', { name: '歌单' }))
  expect(HTMLElement.prototype.scrollTo).toHaveBeenLastCalledWith(0, 415)
  fireEvent.click(screen.getByRole('link', { name: '发现' }))
  fireEvent.click(screen.getByRole('link', { name: '歌单' }))
  expect(HTMLElement.prototype.scrollTo).toHaveBeenLastCalledWith(0, 0)
})
