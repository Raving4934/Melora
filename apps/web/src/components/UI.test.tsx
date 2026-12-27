import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter, Route, Routes, useLocation } from 'react-router'
import { StrictMode, type ReactNode } from 'react'
import type { Collection, Track } from '../lib/types'
import { setPreference } from '../lib/preferences'
import { PlaylistsPage } from '../pages/Playlists'
import { ChartsPage } from '../pages/Leaderboard'
import {
  ChartDetailPage,
  DiscoverPage,
  NewTracksPage,
  PlaylistDetailPage,
  RecommendationPage,
} from '../pages/Browse'
import { player, usePlayer } from '../stores/player'
import { useUI } from '../stores/ui'
import { CollectionGrid, Cover, IconButton, Modal, PageHeader, QueryState, Toast } from './UI'
import { SourceSetupDialog } from './SourceSetupDialog'

const clients: QueryClient[] = []
beforeEach(() => {
  HTMLDialogElement.prototype.showModal = vi.fn(function (this: HTMLDialogElement) {
    this.setAttribute('open', '')
  })
  HTMLDialogElement.prototype.close = vi.fn(function (this: HTMLDialogElement) {
    this.removeAttribute('open')
  })
})
afterEach(() => {
  cleanup()
  for (const client of clients.splice(0)) client.clear()
  usePlayer.setState({ track: null, queue: [], error: null, loading: false, playing: false })
  usePlayer.setState({ collectionId: null, trackIds: [] })
  useUI.setState({ sourceGate: null })
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})
it.each([{}, { mobileSheet: true }, { playerTheme: true }])(
  '关闭弹窗后恢复原入口，尊重新接管的焦点 %j',
  (props) => {
    const layout = (open: boolean) => (
      <StrictMode>
        <button>触发入口</button>
        <button>其他操作</button>
        {open && (
          <Modal title="对话框" onClose={vi.fn()} {...props}>
            <input aria-label="弹窗内容" />
          </Modal>
        )}
      </StrictMode>
    )
    const { rerender } = render(layout(false))
    const opener = screen.getByText('触发入口')
    opener.focus()
    rerender(layout(true))
    screen.getByLabelText('弹窗内容').focus()
    rerender(layout(false))
    expect(opener).toHaveFocus()
    rerender(layout(true))
    screen.getByText('其他操作').focus()
    rerender(layout(false))
    expect(screen.getByText('其他操作')).toHaveFocus()
  },
)

describe('稳定基础组件', () => {
  it.each([
    ['info', 'status'],
    ['success', 'status'],
    ['error', 'alert'],
  ] as const)('轻提示 %s 保留播报语义，图标不重复朗读', (kind, role) => {
    useUI.setState({ toast: { id: 1, message: '播放提示', kind } })
    try {
      render(<Toast />)
      const notice = screen.getByRole(role)
      expect(notice).toHaveTextContent('播放提示')
      expect(notice.querySelector('svg')).toHaveAttribute('aria-hidden', 'true')
    } finally {
      useUI.setState({ toast: null })
    }
  })
  it('封面预留尺寸并对失效图片回退', () => {
    render(<Cover src="/missing.svg" title="封面" />)
    const image = screen.getByRole('img', { name: '封面' })
    expect(image).toHaveAttribute('width', '400')
    expect(image).toHaveAttribute('height', '400')
    expect(image).toHaveAttribute('loading', 'lazy')
    expect(image).toHaveAttribute('fetchpriority', 'auto')
    expect(image).toHaveAttribute('referrerpolicy', 'no-referrer')
    fireEvent.error(image)
    expect(image).toHaveAttribute('src', '/covers/placeholder.svg')
  })
  it.each([undefined, ''])('没有封面地址（%s）时使用中性占位，更新封面保留尺寸', (src) => {
    const { rerender } = render(<Cover src={src} title="暂无封面" />)
    const image = screen.getByRole('img', { name: '暂无封面' })
    expect(image).toHaveAttribute('src', '/covers/placeholder.svg')
    expect(image).toHaveAttribute('width', '400')
    expect(image).toHaveAttribute('height', '400')
    fireEvent.error(image)
    expect(image).toHaveAttribute('src', '/covers/placeholder.svg')
    rerender(<Cover src="/covers/real-album.jpg" title="暂无封面" />)
    expect(screen.getByRole('img', { name: '暂无封面' })).toBe(image)
    expect(image).toHaveAttribute('src', '/covers/real-album.jpg')
    expect(image).toHaveAttribute('width', '400')
    expect(image).toHaveAttribute('height', '400')
  })
  it('外站封面优先直连，失败后才走同源代理并最终落到占位图', () => {
    const raw = 'https://img1.kuwo.cn/star/albumcover/120/a.jpg'
    render(<Cover src={raw} title="代理封面" />)
    const image = screen.getByRole('img', { name: '代理封面' })
    expect(image).toHaveAttribute('src', raw)
    fireEvent.error(image)
    expect(image).toHaveAttribute('src', `/api/v1/covers?url=${encodeURIComponent(raw)}`)
    fireEvent.error(image)
    expect(image).toHaveAttribute('src', '/covers/placeholder.svg')
  })
  it('协议相对封面提升为 HTTPS，关键封面可显式覆盖懒加载优先级', () => {
    const target = 'https://music.126.net/cover.jpg'
    render(<Cover src="//music.126.net/cover.jpg" title="首屏封面" loading="eager" fetchPriority="high" />)
    const image = screen.getByRole('img', { name: '首屏封面' })
    expect(image).toHaveAttribute('src', target)
    expect(image).toHaveAttribute('loading', 'eager')
    expect(image).toHaveAttribute('fetchpriority', 'high')
    fireEvent.error(image)
    expect(image).toHaveAttribute('src', `/api/v1/covers?url=${encodeURIComponent(target)}`)
  })
  it('页头兼容旧eyebrow参数但不渲染装饰文案，标题说明及操作保留', () => {
    const refresh = vi.fn()
    render(
      <PageHeader eyebrow="YOUR DAILY SOUNDTRACK" title="排行榜" description="由音源返回">
        <button onClick={refresh}>刷新内容</button>
      </PageHeader>,
    )
    expect(screen.getByRole('heading', { name: '排行榜', level: 1 })).toBeVisible()
    expect(screen.getByText('由音源返回')).toBeVisible()
    expect(screen.queryByText('YOUR DAILY SOUNDTRACK')).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '刷新内容' }))
    expect(refresh).toHaveBeenCalledOnce()
  })
  it('图标按钮支持可访问名称和真实点击', () => {
    const click = vi.fn()
    render(
      <IconButton label="下一首" onClick={click}>
        next
      </IconButton>,
    )
    fireEvent.click(screen.getByRole('button', { name: '下一首' }))
    expect(click).toHaveBeenCalledOnce()
  })
  it('冷加载骨架不会一闪而过，慢请求完成后不额外等待，缓存命中直接呈现', () => {
    vi.useFakeTimers()
    try {
      const frame = (pending: boolean) => (
        <QueryState pending={pending} error={null} fallback={<span>占位</span>}>
          已就绪
        </QueryState>
      )
      const view = render(frame(false))
      expect(screen.getByText('已就绪')).toBeInTheDocument()
      view.rerender(frame(true))
      expect(screen.getByRole('status')).toHaveTextContent('正在加载')
      expect(screen.getByText('占位').parentElement).toHaveAttribute('aria-hidden', 'true')
      act(() => vi.advanceTimersByTime(20))
      view.rerender(frame(false))
      act(() => vi.advanceTimersByTime(279))
      expect(screen.getByText('占位')).toBeInTheDocument()
      act(() => vi.advanceTimersByTime(1))
      expect(screen.getByText('已就绪')).toBeInTheDocument()
      view.rerender(frame(true))
      act(() => vi.advanceTimersByTime(500))
      view.rerender(frame(false))
      expect(screen.getByText('已就绪')).toBeInTheDocument()
    } finally {
      vi.useRealTimers()
    }
  })
  it('加载时提供状态，错误态支持重试，不显示伪数据', () => {
    const retry = vi.fn()
    const { rerender } = render(
      <QueryState pending error={null}>
        <div>真实内容</div>
      </QueryState>,
    )
    const status = screen.getByRole('status')
    expect(status).toHaveTextContent('正在加载')
    expect(status.querySelector('.loading-status-copy')).toHaveTextContent('正在加载')
    expect(status.querySelector('.loading-rail')).not.toBeNull()
    expect(status.querySelector('.spin')).toBeNull()
    expect(screen.queryByText('真实内容')).toBeNull()
    rerender(
      <QueryState pending={false} error={new Error('网络不可用')} retry={retry}>
        <div>真实内容</div>
      </QueryState>,
    )
    fireEvent.click(screen.getByRole('button', { name: '重新加载' }))
    expect(retry).toHaveBeenCalledOnce()
    expect(screen.getByText('网络不可用')).toBeInTheDocument()
  })
})

// 仅内存单元夹具；不启动后端，也不将测试歌曲视作真实在线目录。
const song = (id: string, title: string): Track => ({
  id,
  title,
  providerId: 'wy',
  artist: '测试歌手',
  album: '测试专辑',
  duration: 120,
  coverUrl: '',
  qualities: [],
  canDownload: false,
})
const collection = (id: string, title: string): Collection => ({
  id,
  title,
  providerId: 'wy',
  description: '目录返回的说明',
  coverUrl: '',
  trackCount: 1,
  category: '华语',
})
const areas = [
  { id: 'all', name: '全部' },
  { id: 'zh', name: '华语' },
  { id: 'western', name: '欧美' },
  { id: 'jp', name: '日语' },
  { id: 'kr', name: '韩语' },
]
const response = (value: unknown, status = 200) =>
  new Response(JSON.stringify(value), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
function deferredResponse() {
  let resolve!: (value: Response) => void
  const promise = new Promise<Response>((done) => {
    resolve = done
  })
  return { promise, resolve }
}
function browseFetch(read: (url: URL) => Response | Promise<Response>) {
  const fetcher = vi.fn((input: RequestInfo | URL) =>
    Promise.resolve(read(new URL(String(input), 'http://localhost'))),
  )
  vi.stubGlobal('fetch', fetcher)
  return fetcher
}
function LocationSearch() {
  return <output data-testid="location-search">{useLocation().search}</output>
}
function browseUI(children: ReactNode, path = '/', basename = '/') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } })
  clients.push(client)
  client.setQueryData(
    ['/providers'],
    [
      { id: 'wy', name: '测试目录', enabled: true, isDemo: false },
      { id: 'demo', name: 'Demo', enabled: true, isDemo: true },
    ],
  )
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter basename={basename} initialEntries={[path]}>
        {children}
        <SourceSetupDialog />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

describe('歌单详情分批加载', () => {
  const item = { ...collection('wy:123', '完整歌单'), trackCount: 5 }
  const first = song('wy:1', '开场')
  const last = song('wy:5', '终曲')
  const start = { ...item, tracks: [first], nextOffset: 2 }
  function mountPlaylist(read: (offset: string | null) => Response | Promise<Response>) {
    browseFetch((url) =>
      url.pathname === '/api/v1/playlists/wy%3A123' ? read(url.searchParams.get('offset')) : response([]),
    )
    return browseUI(
      <Routes>
        <Route path="/playlists/:id" element={<PlaylistDetailPage />} />
      </Routes>,
      '/playlists/wy:123',
    )
  }

  it('保留首批，跳过空批并跨页去重，加载中点播放全部也只提交一次完整队列', async () => {
    const play = vi.spyOn(player, 'playCollection').mockResolvedValue()
    const middle = deferredResponse()
    const reads = vi.fn((offset) => {
      if (!offset) return response(start)
      if (offset === '2') return middle.promise
      return response({ ...item, tracks: [first, last] })
    })
    const view = mountPlaylist(reads)
    await screen.findByText('已加载 1 首，共 5 首')
    const row = view.container.querySelector('.track-row')
    fireEvent.click(screen.getByRole('button', { name: '播放全部' }))
    expect(play).not.toHaveBeenCalled()
    await act(async () => middle.resolve(response({ ...item, tracks: [], nextOffset: 3 })))
    await screen.findByText('可用 2 首，共 5 首')
    expect(view.container.querySelector('.track-row')).toBe(row)
    expect(screen.getByText(last.title)).toBeVisible()
    expect(reads.mock.calls.flat()).toEqual([null, '2', '3'])
    expect(play).toHaveBeenCalledOnce()
    expect(play.mock.calls[0].slice(0, 2)).toEqual([item.id, [first, last]])
  })

  it('没有播放请求时离开详情会停止续读', async () => {
    const tail = deferredResponse()
    const reads = vi.fn((offset) => (offset ? tail.promise : response(start)))
    const view = mountPlaylist(reads)
    await screen.findByText('已加载 1 首，共 5 首')
    view.unmount()
    await act(async () => tail.resolve(response({ ...item, tracks: [], nextOffset: 3 })))
    expect(reads.mock.calls.flat()).toEqual([null, '2'])
  })

  it('点击播放全部后离开详情，已发起的播放仍能读完尾页', async () => {
    const play = vi.spyOn(player, 'playCollection').mockResolvedValue()
    const tail = deferredResponse()
    const view = mountPlaylist((offset) => (offset ? tail.promise : response(start)))
    fireEvent.click(await screen.findByRole('button', { name: '播放全部' }))
    view.unmount()
    await act(async () => tail.resolve(response({ ...item, tracks: [last] })))
    await waitFor(() => expect(play.mock.calls[0]?.slice(0, 2)).toEqual([item.id, [first, last]]))
  })

  it('失败后保留已读曲目，仅重取失败的批次', async () => {
    const reads = vi
      .fn()
      .mockImplementationOnce(() => response(start))
      .mockImplementationOnce(() => response({ error: { code: 'unavailable', message: '暂时不可用' } }, 502))
      .mockImplementationOnce(() => response({ ...item, tracks: [last] }))
    mountPlaylist(reads)
    const retry = await screen.findByRole('button', { name: '继续加载' })
    expect(screen.getByText(first.title)).toBeVisible()
    fireEvent.click(retry)
    await screen.findByText(last.title)
    expect(screen.queryByRole('button', { name: '继续加载' })).toBeNull()
    expect(reads.mock.calls.flat()).toEqual([null, '2', '2'])
  })

  it.each([{ nextOffset: 2 }, { id: 'wy:other' }, { trackCount: 6 }])(
    '遇到失效游标或列表变化时停止，重新加载从头读 %o',
    async (invalid) => {
      const reads = vi
        .fn()
        .mockImplementationOnce(() => response(start))
        .mockImplementationOnce(() => response({ ...item, tracks: [last], ...invalid }))
        .mockImplementationOnce(() => response({ ...item, tracks: [last], trackCount: 1 }))
      mountPlaylist(reads)
      const retry = await screen.findByRole('button', { name: '重新加载' })
      expect(screen.queryByText(last.title)).toBeNull()
      fireEvent.click(retry)
      await screen.findByText(last.title)
      expect(screen.queryByText(first.title)).toBeNull()
      expect(reads.mock.calls.flat()).toEqual([null, '2', null])
    },
  )

  it('直接点击目录卡片也能播放最后一批', async () => {
    const play = vi.spyOn(player, 'playCollection').mockResolvedValue()
    browseFetch((url) =>
      url.searchParams.has('offset') ? response({ ...item, tracks: [last] }) : response(start),
    )
    browseUI(<CollectionGrid items={[item]} />)
    fireEvent.click(screen.getByRole('button', { name: '播放 完整歌单' }))
    await waitFor(() => expect(play.mock.calls[0]?.slice(0, 2)).toEqual([item.id, [first, last]]))
  })
})

describe('集合卡片播放状态', () => {
  it('只有当前歌曲属于记录的集合时才显示暂停，避免其它入口播放后旧卡片误亮', () => {
    const item = collection('wy:playlist-a', '测试歌单')
    const member = song('wy:member', '集合歌曲')
    const unrelated = song('wy:unrelated', '其它歌曲')
    usePlayer.setState({ collectionId: item.id, trackIds: [member.id] })
    usePlayer.setState({ track: unrelated, queue: [unrelated], playing: true })
    browseUI(<CollectionGrid items={[item]} />)
    expect(screen.getByRole('button', { name: `播放 ${item.title}` })).toBeVisible()
    act(() => usePlayer.setState({ track: member, queue: [member], playing: true }))
    expect(screen.getByRole('button', { name: `暂停 ${item.title}` })).toBeVisible()
  })

  it('排行榜目录播放加载时禁用按钮，并忽略重复播放请求', async () => {
    const chart = collection('wy:chart-reentry', '防重入榜单')
    const track = song('wy:chart-reentry-track', '防重入歌曲')
    const detail = deferredResponse()
    let detailReads = 0
    const fetcher = browseFetch((url) => {
      if (url.pathname === '/api/v1/charts') return response([chart])
      if (url.pathname === '/api/v1/charts/wy%3Achart-reentry') {
        detailReads++
        return detail.promise
      }
      return response([])
    })
    let resolvePlayback!: () => void
    const playback = new Promise<void>((resolve) => {
      resolvePlayback = resolve
    })
    const playCollection = vi.spyOn(player, 'playCollection').mockReturnValue(playback)

    browseUI(<ChartsPage />, '/')
    const button = await screen.findByRole('button', { name: `播放 ${chart.title}` })

    fireEvent.click(button)
    await waitFor(() => expect(button).toBeDisabled())
    expect(button).toHaveAttribute('aria-busy', 'true')

    fireEvent.click(button)
    expect(detailReads).toBe(1)

    await act(async () => detail.resolve(response({ ...chart, tracks: [track] })))
    await waitFor(() => expect(playCollection).toHaveBeenCalledOnce())
    expect(button).toBeDisabled()

    resolvePlayback()
    await waitFor(() => expect(button).toBeEnabled())
    expect(
      fetcher.mock.calls.filter(([url]) => String(url).includes('/charts/wy%3Achart-reentry')),
    ).toHaveLength(1)
  })

  it('较新的榜单播放意图淘汰较慢旧请求', async () => {
    const chartA = collection('wy:chart-slow-a', '慢榜单 A')
    const chartB = collection('wy:chart-fast-b', '快榜单 B')
    const trackA = song('wy:track-a', '歌曲 A')
    const trackB = song('wy:track-b', '歌曲 B')
    const detailA = deferredResponse()
    browseFetch((url) => {
      if (url.pathname === '/api/v1/charts') return response([chartA, chartB])
      if (url.pathname === '/api/v1/charts/wy%3Achart-slow-a') return detailA.promise
      if (url.pathname === '/api/v1/charts/wy%3Achart-fast-b')
        return response({ ...chartB, tracks: [trackB] })
      return response([])
    })
    const playCollection = vi.spyOn(player, 'playCollection').mockResolvedValue()

    browseUI(<ChartsPage />, '/')
    fireEvent.click(await screen.findByRole('button', { name: `播放 ${chartA.title}` }))
    fireEvent.click(screen.getByRole('button', { name: `播放 ${chartB.title}` }))
    await waitFor(() =>
      expect(playCollection.mock.calls.map(([id, tracks]) => [id, tracks])).toEqual([[chartB.id, [trackB]]]),
    )

    await act(async () => detailA.resolve(response({ ...chartA, tracks: [trackA] })))
    await waitFor(() => expect(screen.getByRole('button', { name: `播放 ${chartA.title}` })).toBeEnabled())
    expect(playCollection).toHaveBeenCalledTimes(1)
  })
})

describe('目录的真实导航与查询切换', () => {
  it('榜单只保留单平台切换，旧链接中的筛选与聚合不再生效', async () => {
    const fetcher = browseFetch((url) => {
      if (url.pathname === '/api/v1/charts') return response([collection('wy:new', '真实榜单')])
      return response({ tracks: [] })
    })
    browseUI(
      <>
        <ChartsPage />
        <LocationSearch />
      </>,
      '/?source=all&kind=official&q=旧词',
    )
    await screen.findByRole('link', { name: '打开榜单 真实榜单' })
    expect(screen.queryByRole('searchbox')).toBeNull()
    expect(screen.queryByText(/官方 \/ 综合|语种榜|风格流派|场景 \/ 特色/)).toBeNull()
    expect(fetcher).toHaveBeenCalledWith('/api/v1/charts?source=wy', expect.anything())
    const trigger = screen.getByRole('button', { name: '切换平台，当前网易云音乐' })
    try {
      act(() => {
        setPreference('sourceAliases', true)
      })
      expect(screen.getByRole('button', { name: '切换平台，当前小云音乐' })).toBe(trigger)
      expect(fetcher.mock.calls.filter(([url]) => String(url).startsWith('/api/v1/charts?'))).toHaveLength(1)
    } finally {
      act(() => {
        setPreference('sourceAliases', false)
      })
    }
    fireEvent.click(trigger)
    expect(screen.queryByText('聚合')).toBeNull()
    const selected = screen.getByRole('button', { name: '网易云音乐' })
    expect(selected).toHaveFocus()
    fireEvent.keyDown(selected, { key: 'Escape' })
    expect(screen.getByRole('button', { name: '切换平台，当前网易云音乐' })).toHaveFocus()
    fireEvent.click(screen.getByRole('button', { name: '切换平台，当前网易云音乐' }))
    fireEvent.click(screen.getByRole('button', { name: '演示音源' }))
    expect(screen.getByTestId('location-search')).toHaveTextContent(/^\?source=demo$/)
    await waitFor(() => expect(fetcher).toHaveBeenCalledWith('/api/v1/charts?source=demo', expect.anything()))
    localStorage.removeItem('melora.leaderboard.platform')
  })

  it('平台目录前三个榜独立预览三首，余下方卡不重复，播放键加载完整榜单', async () => {
    const boards = Array.from({ length: 5 }, (_, i) => collection('wy:' + i, '测试榜' + i))
    const tracks = Array.from({ length: 5 }, (_, i) => ({
      ...song('wy:song' + i, '歌曲' + i),
      coverUrl: i < 2 ? '/shared.jpg' : '/cover-' + i + '.jpg',
    }))
    const fetcher = browseFetch((url) => {
      if (url.pathname === '/api/v1/charts') return response(boards)
      const index = Number(url.pathname.slice(-1))
      return response({ ...boards[index], tracks })
    })
    const play = vi.spyOn(player, 'play').mockResolvedValue()
    const playCollection = vi.spyOn(player, 'playCollection').mockResolvedValue()
    const { container } = browseUI(<ChartsPage />)
    await waitFor(() => expect(container.querySelectorAll('button.board-song')).toHaveLength(9), {
      timeout: 2000,
    })
    expect(container.querySelectorAll('.board-peak')).toHaveLength(3)
    expect(container.querySelectorAll('.board-tile')).toHaveLength(2)
    const art = container.querySelector('.board-peak-head .board-artwork')
    expect(art).toHaveAttribute('aria-hidden', 'true')
    expect(Array.from(art!.querySelectorAll('img'), (img) => img.getAttribute('src'))).toEqual([
      '/shared.jpg',
      '/cover-2.jpg',
    ])
    expect(screen.getAllByRole('link', { name: /打开榜单/ })).toHaveLength(5)
    expect(screen.queryByText('歌曲3')).toBeNull()
    fireEvent.click(screen.getAllByRole('button', { name: '播放 歌曲1' })[0])
    expect(play).toHaveBeenCalledWith(tracks[1])
    fireEvent.click(screen.getByRole('button', { name: '播放 测试榜0' }))
    await waitFor(() => expect(playCollection.mock.calls[0]?.slice(0, 2)).toEqual([boards[0].id, tracks]))
    expect(fetcher).toHaveBeenCalledTimes(4)
  })

  it.each(['', '/app/melora'])('榜内歌曲可直接播放，详情链接保留前缀且刷新留住列表（%s）', async (prefix) => {
    const chart = { ...collection('demo:chart-a', '测试榜单'), trackCount: 68, description: '榜单说明' }
    const track = song('wy:1', '榜单歌曲')
    const refreshing = deferredResponse()
    let reads = 0
    const fetcher = browseFetch((url) => {
      if (url.pathname === '/api/v1/charts') return response([chart])
      if (url.pathname === '/api/v1/charts/demo%3Achart-a') {
        reads++
        return reads === 1 ? response({ ...chart, tracks: [track] }) : refreshing.promise
      }
      return response([])
    })
    const view = browseUI(
      <Routes>
        <Route path="/" element={<ChartsPage />} />
        <Route path="/charts/:id" element={<ChartDetailPage />} />
      </Routes>,
      `${prefix}/`,
      prefix || '/',
    )
    await screen.findByText(track.title)
    const link = view.container.querySelector<HTMLAnchorElement>('.board-peak-head a')!
    expect(link).toHaveAttribute('href', `${prefix}/charts/demo%3Achart-a`)
    expect(screen.getByRole('button', { name: '播放 测试榜单' })).toBeEnabled()
    expect(view.container.querySelector('.board-song')).toHaveTextContent(track.title)
    fireEvent.click(link)
    await screen.findByRole('heading', { name: chart.title, level: 1 })
    expect(screen.getByText('可用 1 首，共 68 首')).toBeVisible()
    expect(screen.getByText('榜单说明')).toBeVisible()
    expect(screen.getByRole('heading', { name: chart.title }).querySelector('button')).toBeNull()
    expect(screen.queryByRole('button', { name: '查看简介' })).toBeNull()
    const row = view.container.querySelector('.track-row')!
    expect(row).toHaveTextContent(track.title)
    expect(screen.getByRole('button', { name: '播放全部' })).toBeEnabled()
    expect(screen.queryByRole('link', { name: '返回排行榜' })).toBeNull()
    expect(fetcher.mock.calls.some(([url]) => String(url).includes('/playlists/'))).toBe(false)
    fireEvent.click(screen.getByRole('button', { name: '刷新榜单' }))
    await waitFor(() => expect(reads).toBe(2))
    expect(view.container.querySelector('.track-row')).toBe(row)
    expect(view.container.querySelector('.query-pending')).toBeNull()
    expect(screen.getByRole('button', { name: '刷新榜单' })).toBeDisabled()
    await act(async () =>
      refreshing.resolve(response({ ...chart, tracks: [{ ...track, title: '已更新的榜单歌曲' }] })),
    )
    await screen.findByText('已更新的榜单歌曲')
    expect(view.container.querySelector('.track-row')).toBe(row)
    expect(screen.queryByRole('link', { name: '返回排行榜' })).toBeNull()
  })

  it('榜单详情失败可重试，不恢复已删除的返回入口或假曲目', async () => {
    const fetcher = browseFetch(() => response({ error: { code: 'not_found', message: '榜单不存在' } }, 404))
    const view = browseUI(
      <Routes>
        <Route path="/charts/:id" element={<ChartDetailPage />} />
      </Routes>,
      '/charts/demo:missing',
    )
    await screen.findByText('榜单不存在')
    expect(screen.queryByRole('link', { name: '返回排行榜' })).toBeNull()
    expect(screen.getByRole('button', { name: '重新加载' })).toBeEnabled()
    expect(view.container.querySelector('.track-row')).toBeNull()
    expect(fetcher.mock.calls.every(([url]) => String(url).includes('/charts/demo%3Amissing'))).toBe(true)
  })

  it('发现首页的两份推荐去重，卡片与完整清单对应，播放到下一首仍能暂停和继续', async () => {
    const daily = song('wy:1', '今日歌曲')
    const guess = song('wy:2', '偏好歌曲')
    const next = song('wy:3', '第二首')
    const fresh = song('wy:4', '新发行')
    const extra = song('wy:5', '额外推荐')
    const feed = {
      tracks: [daily, guess, next],
      newTracks: [fresh, song('kw:2', ' 偏好歌曲 '), daily],
      playlists: Array.from({ length: 9 }, (_, i) => collection('wy:p' + i, '精选' + i)),
    }
    browseFetch((url) => {
      if (url.pathname !== '/api/v1/recommendations/daily') return response([])
      return response(url.searchParams.has('batch') ? { ...feed, tracks: [daily, guess, extra] } : feed)
    })
    const play = vi.spyOn(player, 'playCollection').mockResolvedValue(undefined)
    const pause = vi.spyOn(player, 'pause').mockImplementation(() => {})
    const resume = vi.spyOn(player, 'resume').mockResolvedValue(undefined)
    const view = browseUI(
      <Routes>
        <Route path="/discover" element={<DiscoverPage />} />
        <Route path="/discover/guess" element={<RecommendationPage kind="guess" />} />
      </Routes>,
      '/discover',
    )
    const openGuess = await screen.findByRole('link', { name: '查看猜你喜欢完整清单 2 首' })
    expect(screen.getByRole('link', { name: '查看每日推荐完整清单 2 首' })).toHaveAttribute(
      'href',
      '/discover/daily',
    )
    expect(screen.getByRole('link', { name: '百万热播' })).toHaveAttribute('href', '/discover/million')
    expect(screen.getByRole('link', { name: '官方榜单' })).toHaveAttribute('href', '/')
    expect(view.container.querySelector('time b')).toHaveTextContent(
      String(new Date().getDate()).padStart(2, '0'),
    )
    fireEvent.click(screen.getByRole('button', { name: '播放 今日歌曲' }))
    expect(play).toHaveBeenCalledWith('daily-recommendations', [daily, fresh])
    fireEvent.click(screen.getByRole('button', { name: '播放 偏好歌曲' }))
    expect(play).toHaveBeenCalledWith('guess-recommendations', [guess, next])
    act(() => {
      usePlayer.setState({
        track: next,
        trackIds: [guess.id, next.id],
        collectionId: 'guess-recommendations',
        playing: true,
      })
    })
    fireEvent.click(screen.getByRole('button', { name: '暂停 第二首' }))
    expect(pause).toHaveBeenCalledTimes(1)
    act(() => {
      usePlayer.setState({ playing: false })
    })
    fireEvent.click(screen.getByRole('button', { name: '播放 第二首' }))
    expect(resume).toHaveBeenCalledTimes(1)
    expect(await screen.findAllByRole('link', { name: /打开歌单 精选/ })).toHaveLength(6)
    fireEvent.click(openGuess)
    expect(screen.getByRole('heading', { name: '猜你喜欢' })).toBeVisible()
    expect(screen.queryByRole('button', { name: '推荐说明' })).toBeNull()
    expect(view.container.querySelectorAll('.track-row')).toHaveLength(2)
    fireEvent.click(screen.getByRole('button', { name: '换一批' }))
    await screen.findByText('额外推荐')
    expect(view.container.querySelector('.track-row')).toHaveTextContent('额外推荐')
    expect(screen.queryByText('今日歌曲')).toBeNull()
    fireEvent.click(screen.getByRole('link', { name: '返回发现' }))
    expect(screen.getByRole('region', { name: '推荐精选歌单' })).toBeVisible()
  })

  it('每日推荐不再提供说明弹窗，部分失败时刷新键提示来源，重试成功后复原', async () => {
    let reads = 0
    browseFetch((url) =>
      url.pathname === '/api/v1/recommendations/daily'
        ? response({
            tracks: [song('wy:1', '今日单曲')],
            playlists: [],
            unavailableSources: reads++ ? [] : ['kw'],
          })
        : response([]),
    )
    browseUI(<RecommendationPage kind="daily" />, '/discover/daily')
    await screen.findByText('今日单曲')
    expect(screen.queryByRole('button', { name: '推荐说明' })).toBeNull()
    const button = screen.getByRole('button', { name: /刷新歌单.*酷我音乐/ })
    expect(button.getAttribute('data-tooltip')).toContain('部分推荐未更新')
    fireEvent.click(button)
    expect(await screen.findByRole('button', { name: '刷新歌单' })).toBe(button)
    expect(reads).toBe(2)
  })

  it('次级新歌按需加载，地区切换保留旧节点并明确提示更新', async () => {
    const next = deferredResponse()
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockReturnValue({
      height: 640,
      top: 0,
    } as DOMRect)
    const fetcher = browseFetch((url) => {
      if (url.pathname === '/api/v1/discovery/new-tracks') {
        if (url.searchParams.get('area') === 'zh') return next.promise
        return response({ title: '新歌速递', area: 'all', areas, tracks: [song('wy:old', '全部地区歌曲')] })
      }
      return response([])
    })
    const view = browseUI(
      <Routes>
        <Route path="/discover" element={<DiscoverPage />} />
        <Route path="/discover/new-tracks" element={<NewTracksPage />} />
      </Routes>,
      '/discover',
    )
    expect(screen.getByRole('heading', { name: '发现', level: 1 })).toBeVisible()
    await waitFor(() =>
      expect(fetcher).toHaveBeenCalledWith('/api/v1/recommendations/daily', expect.anything()),
    )
    expect(fetcher.mock.calls.some(([url]) => String(url).includes('/discovery/new-tracks'))).toBe(false)
    fireEvent.click(screen.getByRole('link', { name: '新歌推荐' }))
    await screen.findByText('全部地区歌曲')
    const oldRow = view.container.querySelector('.new-tracks-page .track-row')
    const filter = screen.getByRole('group', { name: '新歌地区' })
    expect(within(filter).getAllByRole('button')).toHaveLength(5)
    fireEvent.click(within(filter).getByRole('button', { name: '华语' }))
    await waitFor(() =>
      expect(fetcher.mock.calls.some(([url]) => String(url).endsWith('/discovery/new-tracks?area=zh'))).toBe(
        true,
      ),
    )
    expect(screen.getByText('全部地区歌曲')).toBeVisible()
    expect(view.container.querySelector('.new-tracks-page .track-row')).toBe(oldRow)
    expect(screen.getByText('正在切换地区，暂时保留上次歌曲…')).toBeVisible()
    await act(async () =>
      next.resolve(
        response({ title: '新歌速递', area: 'zh', areas, tracks: [song('wy:new', '华语地区歌曲')] }),
      ),
    )
    await screen.findByText('华语地区歌曲')
    expect(within(filter).getByRole('button', { name: '华语' })).toHaveAttribute('aria-pressed', 'true')
    expect(view.container.querySelector('.collection-grid')).toBeNull()
  })

  it('发现推荐收到结构化无源错误时打开统一源设置入口', async () => {
    const track = song('wy:play', '待播放的新歌')
    vi.spyOn(HTMLMediaElement.prototype, 'pause').mockImplementation(() => {})
    vi.spyOn(HTMLMediaElement.prototype, 'load').mockImplementation(() => {})
    const fetcher = browseFetch((url) => {
      if (url.pathname === '/api/v1/recommendations/daily')
        return response({ tracks: [track], playlists: [], personalized: false, reason: '公开推荐' })
      if (url.pathname === '/api/v1/settings') return response({ defaultQuality: 'standard' })
      if (url.pathname.endsWith('/play-info'))
        return response({ error: { code: 'lx_source_required', message: '尚未选择可用的 LX 音源' } }, 409)
      return response([])
    })
    browseUI(<DiscoverPage />, '/discover')
    fireEvent.click(await screen.findByRole('button', { name: `播放 ${track.title}` }))
    const dialog = await screen.findByRole('dialog', { name: '需要配置自定义源' })
    expect(dialog).toHaveTextContent('请先在设置中导入并启用一个可用的自定义音源。')
    expect(dialog).toHaveTextContent('播放新的在线曲目需要先取得可用的在线地址。')
    expect(within(dialog).getByRole('link', { name: '打开自定义源设置' })).toHaveAttribute(
      'href',
      '/settings#lx-source-settings',
    )
    expect(
      fetcher.mock.calls.some(([url]) =>
        String(url).includes('/tracks/wy%3Aplay/play-info?quality=standard'),
      ),
    ).toBe(true)
  })

  it('分类去重、滚动追加和切源使用真实参数，换分类时保留已有歌单', async () => {
    const pageTwo = deferredResponse()
    const categoryPage = deferredResponse()
    const firstPage = Array.from({ length: 24 }, (_, i) => collection(`wy:list-${i}`, `第一页歌单 ${i + 1}`))
    const fetcher = browseFetch((url) => {
      if (url.pathname === '/api/v1/playlist-categories')
        return response({
          categories: [
            { id: 'all', name: '全部', group: '分类' },
            { id: '全部', name: '全部', group: '分类' },
            { id: '华语', name: '华语', group: '语种' },
            { id: '华语', name: '华语', group: '语种' },
            { id: '流行', name: '流行', group: '风格' },
          ],
        })
      if (url.pathname === '/api/v1/playlists') {
        if (url.searchParams.get('source') === 'demo')
          return response([collection('demo:new', '切源后的歌单')])
        if (url.searchParams.get('category') === '华语') return categoryPage.promise
        if (url.searchParams.get('page') === '2') return pageTwo.promise
        return response(firstPage)
      }
      return response([])
    })
    const view = browseUI(<PlaylistsPage />, '/playlists')
    await screen.findByRole('link', { name: '打开歌单 第一页歌单 24' })
    const trigger = screen.getByRole('button', { name: '选择歌单分类' })
    fireEvent.click(trigger)
    const filter = screen.getByRole('dialog', { name: '网易云音乐歌单分类' })
    expect(within(filter).queryByRole('group', { name: '分类平台' })).toBeNull()
    await within(filter).findByRole('button', { name: '华语' })
    expect(within(filter).getAllByRole('button', { name: '全部歌单' })).toHaveLength(1)
    expect(within(filter).getAllByRole('button', { name: '华语' })).toHaveLength(1)
    fireEvent.click(within(filter).getByRole('button', { name: '关闭' }))
    expect(trigger).toHaveFocus()
    const first = screen.getByRole('link', { name: '打开歌单 第一页歌单 1' })
    fireEvent.click(screen.getByRole('button', { name: '加载更多' }))
    await waitFor(() => expect(fetcher.mock.calls.some(([url]) => String(url).includes('page=2'))).toBe(true))
    expect(view.container.querySelectorAll('.collection-item')).toHaveLength(24)
    expect(view.container.querySelector('.playlist-more')).toBeDisabled()
    await act(async () => pageTwo.resolve(response([firstPage[0], collection('wy:page2', '第二页歌单')])))
    await screen.findByRole('link', { name: '打开歌单 第二页歌单' })
    expect(screen.getByRole('link', { name: '打开歌单 第一页歌单 1' })).toBe(first)
    expect(view.container.querySelectorAll('.collection-item')).toHaveLength(25)
    expect(screen.queryByRole('button', { name: '加载更多' })).toBeNull()
    fireEvent.click(trigger)
    fireEvent.click(
      within(screen.getByRole('dialog', { name: '网易云音乐歌单分类' })).getByRole('button', {
        name: '华语',
      }),
    )
    await waitFor(() =>
      expect(
        fetcher.mock.calls.some(([url]) => {
          const parsed = new URL(String(url), 'http://localhost')
          return (
            parsed.searchParams.get('source') === 'wy' &&
            parsed.searchParams.get('category') === '华语' &&
            parsed.searchParams.get('page') === '1'
          )
        }),
      ).toBe(true),
    )
    expect(screen.getByRole('link', { name: '打开歌单 第二页歌单' })).toBeVisible()
    expect(screen.queryByRole('dialog', { name: '网易云音乐歌单分类' })).toBeNull()
    await act(async () => categoryPage.resolve(response([collection('wy:zh', '华语分类歌单')])))
    await screen.findByRole('link', { name: '打开歌单 华语分类歌单' })
    expect(trigger).toHaveTextContent('华语')
    expect(screen.queryByRole('link', { name: '打开歌单 第二页歌单' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '切换平台，当前网易云音乐' }))
    fireEvent.click(screen.getByRole('button', { name: '演示音源' }))
    await screen.findByRole('link', { name: '打开歌单 切源后的歌单' })
    expect(fetcher.mock.calls.some(([url]) => String(url).includes('category=all&source=demo&page=1'))).toBe(
      true,
    )
  })
})
