import { act, cleanup, createEvent, fireEvent, render, screen, within } from '@testing-library/react'
import { QueryClientProvider } from '@tanstack/react-query'
import { BrowserRouter, Link, Route, Routes } from 'react-router'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { queryClient, idPath } from '../lib/api'
import { activateDataIdentity } from '../lib/data-identity'
import { qualityName } from '../lib/format'
import { getPreferences, setPreference } from '../lib/preferences'
import type { Lyrics, Track } from '../lib/types'
import { player, usePlayer } from '../stores/player'
import { useUI } from '../stores/ui'
import { NowPlaying } from './Player'
import { Toast } from './UI'

const track: Track = {
  id: 'kw:231',
  providerId: 'kw',
  title: '海边的信',
  artist: '测试歌手',
  album: '潮声',
  duration: 124,
  coverUrl: '/covers/coast.svg',
  qualities: ['128k', '320k', 'flac'],
  canDownload: true,
}
const nextTrack = { ...track, id: 'kw:232', title: '岸上的灯' }
const lyrics: Lyrics = {
  source: '酷沃',
  lines: [
    { time: 0, text: '第一行歌词' },
    { time: 12, text: '第二行歌词' },
    { time: 30, text: '第三行歌词' },
  ],
}
const originalHome = getPreferences().startup

function viewport(width: number, height: number) {
  vi.stubGlobal('innerWidth', width)
  vi.stubGlobal('innerHeight', height)
  const split = Object.assign(new EventTarget(), {
    matches: width >= 840 || (width >= 540 && width > height && height <= 479),
  })
  vi.stubGlobal('matchMedia', (query: string) =>
    /min-width:\s*840px/.test(query) ? split : Object.assign(new EventTarget(), { matches: false }),
  )
  return split
}

function mount(path = '/now-playing') {
  window.history.replaceState(null, '', path)
  return render(
    <QueryClientProvider client={queryClient}>
      <BrowserRouter>
        <Routes>
          <Route path="/now-playing" element={<NowPlaying />} />
          <Route path="/library" element={<h1>我的列表</h1>} />
          <Route path="/" element={<h1>排行榜</h1>} />
          <Route
            path="/discover"
            element={
              <>
                <h1>发现</h1>
                <Link to="/now-playing">打开播放页</Link>
              </>
            }
          />
        </Routes>
      </BrowserRouter>
    </QueryClientProvider>,
  )
}

function tab(name: string) {
  return within(screen.getByRole('navigation', { name: '播放器页面' })).getByRole('button', { name })
}

function coverImage() {
  return screen.getByRole('img', { name: '潮声 封面' })
}

function swipe(target: HTMLElement, dx: number, dy: number, cancel = false) {
  const touch = { pointerType: 'touch', isPrimary: true, button: 0, pointerId: 1 }
  fireEvent.pointerDown(target, { ...touch, clientX: 155, clientY: 155 })
  const moved = { ...touch, clientX: 155 + dx, clientY: 155 + dy }
  fireEvent.pointerMove(target, moved)
  if (cancel) fireEvent.pointerCancel(target, moved)
  fireEvent.pointerUp(target, moved)
}

beforeEach(() => {
  Object.assign(HTMLDialogElement.prototype, {
    showModal(this: HTMLDialogElement) {
      this.open = true
    },
    close(this: HTMLDialogElement) {
      this.open = false
    },
  })
  viewport(390, 720)
  queryClient.clear()
  queryClient.setQueryData([`/tracks/${idPath(track.id)}/lyrics`], lyrics)
  usePlayer.setState({
    ...usePlayer.getInitialState(),
    track,
    queue: [track, nextTrack],
    duration: track.duration,
    position: 18,
  })
  useUI.setState({ playlistTracks: null, toast: null })
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => Response.json([])),
  )
})

afterEach(() => {
  cleanup()
  setPreference('simulateWordLyrics', false)
  usePlayer.setState(usePlayer.getInitialState())
  useUI.setState({ playlistTracks: null })
  setPreference('startup', originalHome)
  queryClient.clear()
  window.history.replaceState(null, '', '/')
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

it('信息页使用真实播放源及音质，专辑和歌手可打开，不显示添加到歌单', () => {
  const resolvedTrack = { ...track, id: 'tx:231', providerId: 'tx' }
  usePlayer.setState({
    resolvedTrack,
    sourceId: 'demo-lx',
    requestedQuality: 'master',
    resolvedQuality: '320k',
  })
  queryClient.setQueryData(['/sources'], {
    items: [{ id: 'demo-lx', name: '测试播放源' }],
  })
  queryClient.setQueryData([`/tracks/${idPath(resolvedTrack.id)}/lyrics`], lyrics)
  mount('/now-playing?view=info')
  const info = within(screen.getByRole('region', { name: '歌曲信息' }))
  expect(document.querySelector('.player-immersive')).toHaveAttribute('data-view', 'info')
  expect(info.getByText('歌曲来源').nextElementSibling).toHaveTextContent('酷我音乐')
  expect(info.getByText('播放音质').nextElementSibling).toHaveTextContent(qualityName('320k'))
  expect(info.getByText('播放源').nextElementSibling).toHaveTextContent('测试播放源 · QQ音乐')
  expect(info.getByText('歌词来源').nextElementSibling).toHaveTextContent('酷我音乐')
  act(() => setPreference('sourceAliases', true))
  expect(info.getByText('歌词来源').nextElementSibling).toHaveTextContent('盒子音乐')
  expect(info.getByText('播放源').nextElementSibling).toHaveTextContent('企鹅音乐')
  act(() => setPreference('sourceAliases', false))
  for (const [name, type, q] of [
    ['潮声', 'album', '潮声'],
    ['测试歌手', 'artist', '测试歌手'],
  ]) {
    const href = info.getByRole('link', { name: new RegExp(name) }).getAttribute('href')
    const url = new URL(href!, location.origin)
    expect(url.pathname).toBe('/search')
    expect(Object.fromEntries(url.searchParams)).toEqual({ type, q, source: track.providerId })
  }
  expect(info.queryByRole('button', { name: '添加到歌单' })).toBeNull()
  act(() => usePlayer.setState({ resolvedQuality: null }))
  expect(info.getByText('播放音质').nextElementSibling).toHaveTextContent('暂未识别音质')
})

it('单栏左右滑在信息、封面和歌词之间切换，拖动释放不会误触封面或歌词', () => {
  const seek = vi.spyOn(player, 'seek').mockImplementation(() => {})
  mount('/now-playing?origin=discover')
  const cover = coverImage()
  const slider = screen.getByRole('slider', { name: '播放进度' })
  swipe(cover, 98, 5)
  fireEvent.click(cover, { detail: 1 })
  expect(document.querySelector('.player-immersive')).toHaveAttribute('data-view', 'info')
  expect(window.location.search).toBe('?origin=discover&view=info')
  swipe(screen.getByRole('region', { name: '歌曲信息' }), -98, 5)
  expect(document.querySelector('.player-immersive')).toHaveAttribute('data-view', 'cover')
  expect(coverImage()).toBe(cover)
  swipe(cover, -98, -5)
  expect(document.querySelector('.player-immersive')).toHaveAttribute('data-view', 'lyrics')
  const lyric = within(screen.getByRole('region', { name: '歌词' })).getByRole('button', {
    name: '第二行歌词',
  })
  swipe(lyric, 98, -7)
  fireEvent.click(lyric, { detail: 1 })
  expect(document.querySelector('.player-immersive')).toHaveAttribute('data-view', 'cover')
  expect(coverImage()).toBe(cover)
  expect(screen.getByRole('slider', { name: '播放进度' })).toBe(slider)
  expect(seek).not.toHaveBeenCalled()
  expect(usePlayer.getState().position).toBe(18)
})

it('相同距离慢拖回弹，快甩翻页，末页继续外拉有阻力且取消后归位', () => {
  const { container } = mount()
  const rail = container.querySelector<HTMLElement>('.player-strip')!
  const root = container.querySelector('.player-immersive')!
  const cover = coverImage()
  const send = (
    target: Element,
    type: 'pointerDown' | 'pointerMove' | 'pointerUp' | 'pointerCancel',
    x: number,
    time: number,
  ) => {
    const event = createEvent[type](target, {
      isPrimary: true,
      pointerId: 5,
      pointerType: 'touch',
      button: 0,
      clientX: x,
      clientY: 120,
    })
    Object.defineProperty(event, 'timeStamp', { value: time })
    fireEvent(target, event)
  }
  vi.spyOn(rail, 'getBoundingClientRect').mockReturnValue(new DOMRect(-390, 0, 390, 600))
  send(cover, 'pointerDown', 160, 0)
  send(cover, 'pointerMove', 128, 300)
  expect(rail.style.translate).toBe('-422px')
  send(cover, 'pointerUp', 128, 310)
  expect(root).toHaveAttribute('data-view', 'cover')
  expect(rail.style.translate).toBe('')
  send(cover, 'pointerDown', 160, 500)
  send(cover, 'pointerMove', 128, 535)
  send(cover, 'pointerUp', 128, 540)
  expect(root).toHaveAttribute('data-view', 'lyrics')
  expect(rail.style.translate).toBe('')
  vi.mocked(rail.getBoundingClientRect).mockReturnValue(new DOMRect(-780, 0, 390, 600))
  const panel = screen.getByRole('region', { name: '歌词' })
  send(panel, 'pointerDown', 160, 900)
  send(panel, 'pointerMove', 60, 970)
  expect(parseFloat(rail.style.translate)).toBeLessThan(-780)
  expect(parseFloat(rail.style.translate)).toBeGreaterThan(-820)
  send(panel, 'pointerCancel', 60, 980)
  expect(root).toHaveAttribute('data-view', 'lyrics')
  expect(rail.style.translate).toBe('')
  expect(rail).not.toHaveAttribute('data-drag')
})

it('宽屏左侧不参与翻页，右侧横滑带少量纵向偏移不会中断歌词跟随', () => {
  viewport(1024, 720)
  mount()
  swipe(coverImage(), -130, 4)
  expect(tab('歌词')).toHaveAttribute('aria-pressed', 'true')
  const scroll = screen.getByLabelText('完整歌词，可点击跳转播放进度')
  fireEvent.touchStart(scroll, { touches: [{ clientX: 160, clientY: 100 }] })
  fireEvent.touchMove(scroll, { touches: [{ clientX: 115, clientY: 88 }] })
  fireEvent.touchEnd(scroll)
  expect(scroll).toHaveAttribute('data-following', 'true')
})

it.each([false, true])('手机信息页左滑返回封面，纵向滚动及取消不翻页，沉浸=%s', (immersive) => {
  const view = mount()
  if (immersive) {
    fireEvent.contextMenu(coverImage())
    fireEvent.click(screen.getByRole('button', { name: '进入沉浸模式' }))
  }
  const page = view.container.querySelector('.now-playing-page')!
  swipe(coverImage(), 96, -3)
  expect(page).toHaveAttribute('data-page', '0')
  const panel = screen.getByRole('region', { name: '歌曲信息' })
  const link = within(panel).getAllByRole('link')[0]!
  swipe(link, 5, -108)
  swipe(link, -88, 4, true)
  expect(page).toHaveAttribute('data-page', '0')
  const touch = { pointerType: 'touch', isPrimary: true, button: 0, pointerId: 3 }
  fireEvent.pointerDown(link, { ...touch, clientX: 200, clientY: 220 })
  fireEvent.pointerMove(link, { ...touch, clientX: 196, clientY: 171 })
  fireEvent.pointerUp(link, { ...touch, clientX: 79, clientY: 165 })
  expect(page).toHaveAttribute('data-page', '0')
  swipe(link, -70, -11)
  expect(page).toHaveAttribute('data-page', '1')
  expect(page).toHaveAttribute('data-immersed', String(immersive))
  expect(window.location.pathname).toBe('/now-playing')
  expect(usePlayer.getState().position).toBe(18)
})

it('换源与失败提示复用时间栏，不重复报错、不隐藏其他通知，重试保留原按钮位置', () => {
  const retry = vi.spyOn(player, 'retry').mockResolvedValue(undefined)
  const view = mount()
  render(<Toast />)
  const slider = screen.getByRole('slider', { name: '播放进度' })
  const heading = screen.getByText('测试歌手 · 潮声')
  act(() => usePlayer.setState({ loading: true, recovering: true }))
  expect(view.container.querySelector('.player-seek-times')).toHaveTextContent('正在换源')
  const error = '已尝试可用音源，仍无法播放。请重试或检查音源设置。'
  act(() => {
    usePlayer.setState({ loading: false, recovering: false, error })
    useUI.setState({ toast: { id: 1, kind: 'error', message: error } })
  })
  expect(screen.getAllByRole('alert')).toHaveLength(1)
  expect(screen.getByRole('alert')).toHaveTextContent('音源不可用')
  expect(screen.getByRole('button', { name: '重试' })).toHaveAccessibleDescription(error)
  expect(screen.getByText('测试歌手 · 潮声')).toBe(heading)
  expect(screen.getByRole('slider', { name: '播放进度' })).toBe(slider)
  fireEvent.click(screen.getByRole('button', { name: '重试' }))
  expect(retry).toHaveBeenCalledOnce()
  act(() => useUI.setState({ toast: { id: 2, kind: 'error', message: '下载失败' } }))
  expect(screen.getByText('下载失败')).toBeVisible()
  act(() => usePlayer.setState({ error: null }))
  expect(view.container.querySelector('.player-feedback')).toBeNull()
})

it('沉浸播放没有常驻时间栏时保留通知，退出后显示尝试次数', () => {
  mount()
  render(<Toast />)
  fireEvent.contextMenu(coverImage())
  fireEvent.click(screen.getByRole('button', { name: '进入沉浸模式' }))
  const error = '自动换源已开启，已尝试 3 个音源：没有可用地址'
  act(() => {
    usePlayer.setState({ error })
    useUI.setState({ toast: { id: 3, kind: 'error', message: error } })
  })
  expect(screen.getByRole('alert')).toHaveTextContent(error)
  expect(useUI.getState().toast?.message).toBe(error)
  fireEvent.keyDown(document, { key: 'Escape' })
  expect(screen.getAllByRole('alert')).toHaveLength(1)
  expect(screen.getByText('已尝试 3 个音源')).toBeVisible()
  expect(useUI.getState().toast).toBeNull()
})

it('小屏封面上滑打开队列，滚动列表不会关闭，从顶部下滑恢复封面', () => {
  mount()
  swipe(coverImage(), 2, -110)
  const queue = screen.getByRole('region', { name: '播放队列' })
  expect(queue).toHaveTextContent('1 / 2')
  expect(within(queue).getByRole('button', { name: /海边的信.*当前/ })).toBeInTheDocument()
  const item = within(queue).getByRole('button', { name: /岸上的灯.*测试歌手/ })
  const play = vi.spyOn(player, 'play').mockResolvedValue(undefined)
  swipe(item, 3, 120)
  fireEvent.click(item, { detail: 1 })
  expect(queue).toBeInTheDocument()
  expect(play).not.toHaveBeenCalled()
  swipe(within(queue).getByRole('button', { name: '收起播放队列' }), 4, 118)
  expect(screen.queryByRole('region', { name: '播放队列' })).toBeNull()
  expect(document.querySelector('.player-immersive')).toHaveAttribute('data-view', 'cover')
  expect(usePlayer.getState().queue).toEqual([track, nextTrack])
})

it('窄短窗口里的进度控制、歌词滚动和取消手势不会误切页或打开队列', () => {
  viewport(300, 220)
  mount('/now-playing?view=lyrics')
  const slider = screen.getByRole('slider', { name: '播放进度' })
  const scroll = screen.getByLabelText('完整歌词，可点击跳转播放进度')
  swipe(slider, 129, 1)
  fireEvent.keyDown(slider, { key: 'ArrowLeft' })
  swipe(scroll, 1, -119)
  swipe(scroll, 118, 1, true)
  fireEvent.keyDown(scroll, { key: 'PageDown' })
  expect(document.querySelector('.player-immersive')).toHaveAttribute('data-view', 'lyrics')
  expect(screen.queryByRole('region', { name: '播放队列' })).not.toBeInTheDocument()
  expect(slider).toBeEnabled()
  expect(screen.getByRole('button', { name: '收起播放器' })).toBeEnabled()
})

it('沉浸控件闲置后隐藏，移动唤醒仍可切换歌词，Esc 退出沉浸', () => {
  vi.useFakeTimers()
  const view = mount()
  fireEvent.pointerDown(coverImage(), { pointerType: 'touch', isPrimary: true, button: 0, pointerId: 1 })
  act(() => vi.advanceTimersByTime(530))
  fireEvent.click(screen.getByRole('button', { name: '进入沉浸模式' }))
  const page = view.container.querySelector('.now-playing-page')!
  expect(page).toHaveAttribute('data-immersed', 'true')
  expect(page).toHaveAttribute('data-controls', 'false')
  fireEvent.pointerMove(coverImage(), { pointerType: 'mouse' })
  expect(page).toHaveAttribute('data-controls', 'false')
  fireEvent.click(coverImage())
  expect(page).toHaveAttribute('data-controls', 'true')
  expect(page.querySelector('.cover-progress path[pathLength]')).toHaveAttribute(
    'stroke-dasharray',
    18 / 124 + ' 1',
  )
  expect(page).toHaveAttribute('data-controls', 'true')
  act(() => vi.advanceTimersByTime(4000))
  expect(page).toHaveAttribute('data-controls', 'false')
  fireEvent.pointerMove(coverImage(), { pointerType: 'mouse' })
  expect(page.querySelector('.player-page-tabs,.player-leave-immersive')).toBeNull()
  swipe(coverImage(), -90, 0)
  expect(document.querySelector('.player-immersive')).toHaveAttribute('data-view', 'lyrics')
  expect(window.location.search).toBe('?view=lyrics')
  fireEvent.keyDown(document, { key: 'Escape' })
  expect(page).toHaveAttribute('data-immersed', 'false')
  expect(document.querySelector('.player-immersive')).toHaveAttribute('data-view', 'lyrics')
})

it('宽屏默认歌词选中且封面保持原节点，封面入口进入舞台歌词', () => {
  viewport(1024, 720)
  const view = mount()
  expect(tab('歌词')).toHaveAttribute('aria-pressed', 'true')
  const cover = coverImage()
  fireEvent.click(tab('信息'))
  expect(screen.getByRole('region', { name: '歌曲信息' })).toBeInTheDocument()
  expect(coverImage()).toBe(cover)
  fireEvent.click(tab('歌词'))
  expect(coverImage()).toBe(cover)
  const footer = screen.getByRole('contentinfo', { name: '播放辅助工具' })
  expect(within(footer).queryByRole('button', { name: /完整歌词|沉浸歌词/ })).toBeNull()
  fireEvent.click(cover)
  fireEvent.click(screen.getByRole('button', { name: '进入沉浸模式' }))
  fireEvent.keyDown(document, { key: 'ArrowRight' })
  const stage = screen.getByRole('region', { name: '舞台歌词' })
  expect(stage).toHaveTextContent('第二行歌词')
  const dots = stage.querySelectorAll<HTMLElement>('.stage-progress i')
  expect(dots).toHaveLength(15)
  expect(Number(dots[4].style.opacity)).toBeGreaterThan(Number(dots[14].style.opacity))
  act(() => usePlayer.setState({ position: 29.8 }))
  expect(Number(dots[4].style.opacity)).toBeLessThan(Number(dots[14].style.opacity))
  expect(view.container.querySelector('.now-playing-page')).toHaveAttribute('data-immersed', 'true')
  expect(document.querySelector('.player-immersive')).toHaveAttribute('data-view', 'lyrics')
})

it.each([false, true])('舞台略过片头和尾奏署名，保留原始光点边界与完整歌词，模拟=%s', (simulate) => {
  viewport(1024, 720)
  setPreference('simulateWordLyrics', simulate)
  queryClient.setQueryData([`/tracks/${idPath(track.id)}/lyrics`], {
    ...lyrics,
    lines: [
      { time: 0, text: '海边的信 - 测试歌手' },
      { time: 0.3, text: '词 Lyrics：甲' },
      { time: 2, text: 'Music never stops' },
      { time: 12, text: '末句' },
      { time: 16, text: '音乐监制Music Director：乙' },
      { time: 20, text: 'OP：丙' },
    ],
  })
  mount()
  fireEvent.click(coverImage())
  fireEvent.click(screen.getByRole('button', { name: '进入沉浸模式' }))
  fireEvent.keyDown(document, { key: 'ArrowRight' })
  const stage = screen.getByRole('region', { name: '舞台歌词' })
  expect(stage).not.toHaveTextContent(/音乐监制|OP|词 Lyrics/)
  expect(within(stage).getByRole('button', { name: '末句' })).toBeInTheDocument()
  const dots = stage.querySelectorAll<HTMLElement>('.stage-progress i')
  expect(Number(dots[14].style.opacity)).toBeGreaterThan(Number(dots[0].style.opacity))
  act(() => usePlayer.setState({ position: 0.4 }))
  expect(within(stage).getByRole('button', { name: 'Music never stops' })).toBeInTheDocument()
  expect(stage).not.toHaveTextContent(/词 Lyrics/)
  fireEvent.keyDown(document, { key: 'Escape' })
  expect(screen.getByRole('button', { name: 'OP：丙' })).toBeInTheDocument()
})

it('舞台不把听书字幕中的职务或人名当作歌曲署名', () => {
  viewport(1024, 720)
  usePlayer.setState({ track: { ...track, bookAlbumId: '123' } })
  queryClient.setQueryData([`/tracks/${idPath(track.id + '@123')}/lyrics`], {
    ...lyrics,
    lines: [lyrics.lines[0], { time: 12, text: '制作人：请进' }],
  })
  mount()
  fireEvent.click(coverImage())
  fireEvent.click(screen.getByRole('button', { name: '进入沉浸模式' }))
  fireEvent.keyDown(document, { key: 'ArrowRight' })
  const stage = screen.getByRole('region', { name: '舞台歌词' })
  expect(within(stage).getByRole('button', { name: '制作人：请进' })).toBeInTheDocument()
})

it('混合歌词仅在真实词段微浮起，进入舞台模式仍可模拟高亮', () => {
  viewport(1024, 720)
  setPreference('simulateWordLyrics', true)
  queryClient.setQueryData([`/tracks/${idPath(track.id)}/lyrics`], {
    ...lyrics,
    lines: [{ time: 0, text: '真的', words: [{ time: 0, end: 3, text: '真的' }] }, ...lyrics.lines.slice(1)],
  })
  usePlayer.setState({ position: 1.5 })
  const { container } = mount()
  fireEvent.click(screen.getByRole('button', { name: '展开歌词设置' }))
  const button = screen.getByRole('button', { name: '逐字微浮起' })
  expect(button).toBeEnabled()
  expect(container.querySelector('.timed-lyric-word')).toHaveAttribute('data-singing')
  act(() => usePlayer.setState({ position: 12.1 }))
  expect(button).toBeEnabled()
  expect(container.querySelectorAll('.timed-lyric-word')).toHaveLength(5)
  expect(container.querySelector('[data-singing]')).toBeNull()
  fireEvent.click(coverImage())
  fireEvent.click(screen.getByRole('button', { name: '进入沉浸模式' }))
  fireEvent.keyDown(document, { key: 'ArrowRight' })
  const stage = screen.getByRole('region', { name: '舞台歌词' })
  expect(stage.querySelectorAll('.timed-lyric-word')).toHaveLength(5)
  expect(stage.querySelector('[data-singing]')).toBeNull()
})

it('横屏双栏缩回单栏时恢复封面选中，播放进度和手势保持可用', () => {
  const media = viewport(640, 360)
  mount()
  expect(tab('歌词')).toHaveAttribute('aria-pressed', 'true')
  const cover = coverImage()
  const slider = screen.getByRole('slider', { name: '播放进度' })
  act(() => {
    media.matches = false
    media.dispatchEvent(new Event('change'))
  })
  expect(document.querySelector('.player-immersive')).toHaveAttribute('data-view', 'cover')
  expect(coverImage()).toBe(cover)
  swipe(cover, -97, 1)
  expect(document.querySelector('.player-immersive')).toHaveAttribute('data-view', 'lyrics')
  expect(screen.getByRole('slider', { name: '播放进度' })).toBe(slider)
  expect(slider).toHaveValue('18')
})

it('切换播放器页面后收起回到原浏览地址，保留查询和锚点', async () => {
  mount('/discover?source=kw#recommended')
  fireEvent.click(screen.getByRole('link', { name: '打开播放页' }))
  fireEvent.keyDown(document, { key: 'ArrowLeft' })
  fireEvent.keyDown(document, { key: 'ArrowRight' })
  fireEvent.click(screen.getByRole('button', { name: '收起播放器' }))
  expect(await screen.findByRole('heading', { name: '发现' })).toBeInTheDocument()
  expect(window.location.pathname + window.location.search + window.location.hash).toBe(
    '/discover?source=kw#recommended',
  )
})

it('直接打开播放器没有页内返回记录时收起到配置首页', () => {
  setPreference('startup', '/library')
  mount('/now-playing?view=lyrics')
  fireEvent.click(screen.getByRole('button', { name: '收起播放器' }))
  expect(screen.getByRole('heading', { name: '我的列表' })).toBeInTheDocument()
})

it('歌词工具原位切换，不重挂歌词或更改播放进度', () => {
  queryClient.setQueryData([`/tracks/${idPath(track.id)}/lyrics`], {
    ...lyrics,
    lines: [{ time: 12, text: '第二行歌词', words: [{ time: 12, end: 22, text: '第二行歌词' }] }],
  })
  const view = mount('/now-playing?view=lyrics')
  const root = view.container.querySelector('.player-immersive')
  const line = screen.getByRole('button', { name: '第二行歌词' })
  fireEvent.click(screen.getByRole('button', { name: '展开歌词设置' }))
  for (const [name, attribute] of [
    ['居中对齐', 'data-centered'],
    ['虚化非当前歌词', 'data-blur'],
    ['加粗歌词', 'data-bold'],
    ['逐字微浮起', 'data-lift'],
  ]) {
    const button = screen.getByRole('button', { name })
    const before = button.getAttribute('aria-pressed')
    fireEvent.click(button)
    expect(root).toHaveAttribute(attribute, String(before !== 'true'))
    fireEvent.click(button)
  }
  fireEvent.click(screen.getByRole('button', { name: '收起歌词设置' }))
  expect(screen.getByRole('button', { name: '第二行歌词' })).toBe(line)
  expect(usePlayer.getState().position).toBe(18)
})
it('定时停止支持取消，退出播放页后仍按时暂停', () => {
  vi.useFakeTimers()
  const pause = vi.spyOn(player, 'pause').mockImplementation(() => {})
  const view = mount()
  const timer = screen.getByRole('button', { name: '定时停止' })
  for (const name of ['15 分钟', '取消定时', '30 分钟']) {
    fireEvent.click(timer)
    fireEvent.click(screen.getByRole('menuitem', { name }))
  }
  view.unmount()
  act(() => vi.advanceTimersByTime(15 * 60000))
  expect(pause).not.toHaveBeenCalled()
  act(() => vi.advanceTimersByTime(15 * 60000))
  expect(pause).toHaveBeenCalledTimes(1)
})
it('宽屏队列占用阅读栏，收起时恢复原信息页和控制台', () => {
  viewport(1225, 869)
  const view = mount('/now-playing?view=info')
  const deck = screen.getByRole('region', { name: '播放控制台' })
  const cover = coverImage()
  const button = screen.getByRole('button', { name: '播放队列' })
  fireEvent.click(button)
  expect(screen.getByRole('region', { name: '播放队列' })).toHaveAttribute('data-beside-transport', 'true')
  expect(coverImage()).toBe(cover)
  expect(screen.getByRole('region', { name: '播放控制台' })).toBe(deck)
  expect(view.container.querySelector('.player-page-tabs')).toBeNull()
  fireEvent.click(button)
  expect(tab('信息')).toHaveAttribute('aria-pressed', 'true')
})

it('从宽屏队列的封面进入沉浸时，收起队列并定位封面歌词', () => {
  viewport(1225, 869)
  const view = mount('/now-playing?view=info&queue=1')
  fireEvent.click(coverImage())
  fireEvent.click(screen.getByRole('button', { name: '进入沉浸模式' }))
  expect(screen.queryByRole('region', { name: '播放队列' })).toBeNull()
  expect(view.container.querySelector('.now-playing-page')).toHaveAttribute('data-immersed', 'true')
  expect(window.location.search).toBe('')
})

it('倍速菜单转入窄屏后关闭并还焦音频选项，键盘翻页不平移', () => {
  const media = viewport(1024, 720)
  const view = mount()
  fireEvent.click(screen.getByRole('button', { name: /播放倍速/ }))
  expect(screen.getByRole('menu', { name: '播放倍速' })).toBeInTheDocument()
  act(() => {
    media.matches = false
    media.dispatchEvent(new Event('change'))
  })
  expect(screen.queryByRole('menu')).toBeNull()
  expect(screen.getByRole('button', { name: '音频选项' })).toHaveFocus()
  fireEvent.keyDown(document, { key: 'ArrowRight' })
  expect(window.location.search).toBe('?view=lyrics')
  expect(view.container.querySelector('[data-paging]')).toBeNull()
  act(() => {
    media.matches = true
    media.dispatchEvent(new Event('change'))
  })
  expect(screen.queryByRole('menu')).toBeNull()
})

it('定时菜单优先处理键盘，避免后台翻页', () => {
  mount()
  const timer = screen.getByRole('button', { name: '定时停止' })
  fireEvent.click(timer)
  const first = screen.getByRole('menuitem', { name: '15 分钟' })
  expect(first).toHaveFocus()
  fireEvent.keyDown(first, { key: 'ArrowRight' })
  expect(window.location.search).toBe('')
  fireEvent.keyDown(first, { key: 'ArrowDown' })
  expect(screen.getByRole('menuitem', { name: '30 分钟' })).toHaveFocus()
  fireEvent.keyDown(document, { key: 'Escape' })
  expect(timer).toHaveFocus()
})

it('定时在退出播放页后仍归属原资料库，切库时不能暂停新播放', () => {
  vi.useFakeTimers()
  const pause = vi.spyOn(player, 'pause').mockImplementation(() => {})
  const view = mount()
  fireEvent.click(screen.getByRole('button', { name: '定时停止' }))
  fireEvent.click(screen.getByRole('menuitem', { name: '15 分钟' }))
  view.unmount()
  activateDataIdentity({ generation: 'a'.repeat(32), resetLegacy: true })
  act(() => vi.advanceTimersByTime(15 * 60000))
  expect(pause).not.toHaveBeenCalled()
})
