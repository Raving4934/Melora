import { CLIENT_DATA_KEYS, removeClientData, readClientData } from '../lib/data-identity'
import { setPreference } from '../lib/preferences'
import { act, cleanup, createEvent, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClientProvider, onlineManager } from '@tanstack/react-query'
import { MemoryRouter, Route, Routes } from 'react-router'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { MiniPlayer, NowPlaying } from './Player'
import { availableQualities, player, usePlayer } from '../stores/player'
import { useUI } from '../stores/ui'
import { queryClient } from '../lib/api'
import { qualityName } from '../lib/format'
import * as coverPalette from '../lib/cover-palette'
import { LYRIC_FONT_STORAGE_KEY, resetLyricFont, setLyricFont } from '../lib/lyric-font'
import type { Track } from '../lib/types'

const track: Track = {
  id: 'fixture:player',
  providerId: 'demo',
  title: '播放器测试曲目',
  artist: '测试演奏者',
  album: '测试专辑',
  duration: 120,
  coverUrl: '/covers/coast.svg',
  qualities: ['standard', '128k', '320k'],
  canDownload: true,
}
function mount(path = '/now-playing', { compact = false } = {}) {
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/" element={<MiniPlayer compact={compact} />} />
          <Route path="/now-playing" element={<NowPlaying />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  )
}
beforeEach(() => {
  resetLyricFont()
  queryClient.clear()
  usePlayer.setState({
    ...usePlayer.getInitialState(),
    track,
    queue: [track],
    duration: 120,
    position: 18,
    availableQualities: ['standard', '128k', '320k'],
  })
  useUI.setState({ toast: null })
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL) => {
      const path = String(input)
      const data = path.includes('/lyrics')
        ? {
            source: '测试歌词',
            lines: [
              { time: 0, text: '第一行测试歌词' },
              { time: 10, text: '第二行测试歌词' },
              { time: 20, text: '第三行测试歌词' },
            ],
          }
        : path.includes('/settings')
          ? { defaultQuality: 'standard', autoSwitchSource: true }
          : []
      return new Response(JSON.stringify(data), { headers: { 'Content-Type': 'application/json' } })
    }),
  )
  Object.defineProperty(HTMLDialogElement.prototype, 'showModal', {
    configurable: true,
    value: function (this: HTMLDialogElement) {
      this.open = true
    },
  })
  Object.defineProperty(HTMLDialogElement.prototype, 'close', {
    configurable: true,
    value: function (this: HTMLDialogElement) {
      this.open = false
    },
  })
})
afterEach(() => {
  cleanup()
  removeClientData(CLIENT_DATA_KEYS.localLyricPicks)
  setPreference('localLyricMode', 'words')
  setPreference('wordLyrics', true)
  setPreference('simulateWordLyrics', false)
  queryClient.clear()
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

it('底栏使用共享短时间格式，没有独立大进度行和直连文案', () => {
  queryClient.setQueryData([`/tracks/${encodeURIComponent(track.id)}/lyrics`], { lines: [] })
  const view = mount('/')
  expect(view.container.querySelector('.player-time')).toHaveTextContent('00:18/02:00')
  expect(view.container.querySelector('.player-mini-progress')).toBeTruthy()
  expect(view.container.querySelector('.player-time-divider')).toHaveTextContent('/')
  expect(view.container.querySelector('.player-mini')).toHaveClass('mini-player')
  const openPlayer = screen.getByRole('button', { name: '打开全屏播放器' })
  expect(openPlayer).toHaveClass('mini-track', 'player-mini-track')
  expect(openPlayer).not.toHaveAttribute('data-tooltip')
  expect(openPlayer).toHaveAccessibleDescription(`${track.title} · ${track.artist}`)
  expect(openPlayer).not.toHaveAttribute('title')
  expect(view.container.querySelector('.playback-controls')).toBeNull()
  expect(view.container.querySelector('.mini-center, .mini-seek, .direct-status')).toBeNull()
  expect(screen.queryByText(/直连|音频不经过/)).not.toBeInTheDocument()
  expect(screen.queryByRole('button', { name: '歌词' })).not.toBeInTheDocument()
})

it('小屏底栏保留播放和队列入口，打开全屏播放器后可调整进度', () => {
  mount('/', { compact: true })
  const mini = within(screen.getByRole('contentinfo', { name: '音乐播放器' }))
  expect(mini.queryByRole('slider', { name: '播放进度' })).not.toBeInTheDocument()
  expect(mini.getByRole('button', { name: '播放' })).toBeEnabled()
  expect(mini.getByRole('button', { name: '播放队列' })).toBeEnabled()
  fireEvent.click(mini.getByRole('button', { name: '打开全屏播放器' }))
  expect(screen.getByRole('slider', { name: '播放进度' })).toHaveAttribute('aria-valuetext', '00:18 / 02:00')
})

it('底栏把歌手放在歌名之后，第二行跟随播放与跳转更新歌词', async () => {
  const view = mount('/')
  const title = view.container.querySelector<HTMLElement>('.player-mini-title')!
  const meta = view.container.querySelector('.player-mini-meta')
  const heading = within(title).getByText(track.title)
  expect(heading.nextElementSibling).toHaveTextContent(track.artist)
  await waitFor(() => expect(meta).toHaveTextContent('第二行测试歌词'))
  expect(meta).not.toHaveTextContent(track.artist)
  act(() => usePlayer.setState({ position: 20 }))
  expect(meta).toHaveTextContent('第三行测试歌词')
  act(() => usePlayer.setState({ position: 0 }))
  expect(meta).toHaveTextContent('第一行测试歌词')
  expect(view.container.querySelector('.player-mini-meta')).toBe(meta)
})

it('换曲和换源时不显示上一条歌词，使用实际解析曲目的歌词', async () => {
  const view = mount('/')
  const meta = view.container.querySelector('.player-mini-meta')
  await waitFor(() => expect(meta).toHaveTextContent('第二行测试歌词'))

  const next = { ...track, id: 'fixture:next', title: '下一首测试曲目' }
  const resolvedTrack = { ...next, id: 'fixture:resolved' }
  const resolvedPath = `/tracks/${encodeURIComponent(resolvedTrack.id)}/lyrics`
  const requests = vi.mocked(fetch)
  requests.mockClear()
  requests.mockImplementation(async (input) =>
    Response.json({
      lines: String(input).endsWith(resolvedPath) ? [{ time: 0, text: '实际音源歌词' }] : [],
    }),
  )
  act(() => usePlayer.setState({ track: next, resolvedTrack, position: 0 }))
  expect(meta).toHaveTextContent('00:00/02:00')
  expect(meta).not.toHaveTextContent(/测试歌词/)
  await waitFor(() => expect(meta).toHaveTextContent('实际音源歌词'))
  expect(
    requests.mock.calls.map(([input]) => String(input)).filter((path) => path.endsWith('/lyrics')),
  ).toEqual([expect.stringContaining(resolvedPath)])
})

it('封面真实点击切完整歌词，时间更新不重建封面节点', async () => {
  vi.stubGlobal('matchMedia', (q: string) =>
    Object.assign(new EventTarget(), { matches: q.includes('max-width: 420px') }),
  )
  const view = mount()
  const cover = screen.getByRole('button', { name: '点击封面显示完整歌词' })
  const originalImage = cover.querySelector('img')
  await waitFor(() =>
    expect(view.container.querySelector('.player-lyric-line.current')).toHaveTextContent('第二行测试歌词'),
  )
  act(() => usePlayer.setState({ position: 21 }))
  expect(cover.querySelector('img')).toBe(originalImage)
  expect(view.container.querySelector('.player-lyric-line.current')).toHaveTextContent('第三行测试歌词')
  fireEvent.click(cover)
  expect(view.container.querySelector('.player-immersive')).toHaveAttribute('data-view', 'lyrics')
  fireEvent.keyDown(document, { key: 'ArrowLeft' })
  expect(view.container.querySelector('.player-immersive')).toHaveAttribute('data-view', 'cover')
})

it('移动封面采用安卓海报模式，点击进入歌词并允许跳转', async () => {
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: false }))
  const seek = vi.spyOn(player, 'seek').mockImplementation(() => {})
  const view = mount()
  expect(view.container.querySelector('.player-art-panel h1')).toHaveTextContent(track.title)
  expect(view.container.querySelector('.player-art-panel p')).toHaveTextContent(
    track.artist + ' · ' + track.album,
  )
  expect(
    view.container.querySelector('.player-compact-lyrics,.player-page-tabs,.player-immersive-header h1'),
  ).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: '点击封面显示完整歌词' }))
  await waitFor(() => expect(view.container.querySelector('.player-lyric-line.current')).toBeTruthy())
  const panel = screen.getByRole('region', { name: '歌词' })
  fireEvent.click(within(panel).getByRole('button', { name: '第三行测试歌词' }))
  expect(seek).toHaveBeenCalledWith(20)
})

it('倍速与音质控件复用共享标签并调用引擎，不显示未声明音质', async () => {
  const setRate = vi
    .spyOn(player, 'setRate')
    .mockImplementation((value) => usePlayer.setState({ playbackRate: value }))
  const setQuality = vi.spyOn(player, 'setQuality').mockResolvedValue(undefined)
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: false }))
  mount()
  clickButton('音频选项')
  const dialog = screen.getByRole('dialog', { name: '音频选项' })
  const rate = within(dialog).getByRole('combobox', { name: '播放速度' })
  fireEvent.click(rate)
  fireEvent.click(within(dialog).getByRole('option', { name: '1.5×' }))
  expect(setRate).toHaveBeenCalledWith(1.5)
  expect(rate).toHaveTextContent('1.5×')
  fireEvent.click(within(dialog).getByRole('combobox', { name: '播放音质' }))
  expect(within(dialog).queryByRole('option', { name: /FLAC/ })).not.toBeInTheDocument()
  fireEvent.click(within(dialog).getByRole('option', { name: qualityName('320k') }))
  expect(setQuality).toHaveBeenCalledWith('320k')
})

it('小屏音频选项允许再次选择已降档的母带', () => {
  const setQuality = vi.spyOn(player, 'setQuality').mockResolvedValue(undefined)
  usePlayer.setState({
    requestedQuality: 'master',
    resolvedQuality: '128k',
    availableQualities: ['standard', 'master'],
  })
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: false }))
  mount()
  clickButton('音频选项')
  const dialog = within(screen.getByRole('dialog', { name: '音频选项' }))
  fireEvent.click(dialog.getByRole('combobox', { name: '播放音质' }))
  fireEvent.click(dialog.getByRole('option', { name: qualityName('master'), selected: true }))
  expect(setQuality).toHaveBeenCalledWith('master')
})

it('全屏和音频选项只展示一个无损选项，仍显示实际的 APE 格式', () => {
  const losslessTrack = { ...track, qualities: ['flac', 'ape', 'wav'] }
  usePlayer.setState({
    track: losslessTrack,
    requestedQuality: 'ape',
    resolvedQuality: 'ape',
    availableQualities: availableQualities(losslessTrack),
  })
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: false }))
  mount()
  const button = screen.getByRole('button', { name: /音质切换.*APE/ })
  fireEvent.click(button)
  const menu = screen.getByRole('menu', { name: '播放音质' })
  expect(
    within(menu)
      .getAllByRole('menuitem')
      .map((item) => item.textContent),
  ).toEqual(['自动', '无损'])
  fireEvent.click(button)
  clickButton('音频选项')
  const dialog = screen.getByRole('dialog', { name: '音频选项' })
  const select = within(dialog).getByRole('combobox', { name: '播放音质' })
  expect(select).toHaveTextContent('无损')
  fireEvent.click(select)
  expect(within(dialog).getByRole('option', { selected: true })).toHaveTextContent('无损')
  expect(
    within(dialog)
      .getAllByRole('option')
      .map((item) => item.textContent),
  ).toEqual(['自动', '无损'])
  expect(within(dialog).getByText(/当前播放.*APE/)).toBeInTheDocument()
})

it('下载只有图标，仍打开原下载入口', () => {
  mount()
  const download = screen.getByRole('button', { name: '下载当前歌曲' })
  expect(download).toHaveTextContent('')
  fireEvent.click(download)
  expect(useUI.getState().downloadTracks).toEqual([track])
})

it('命中本地文件后关闭在线音质选择，回退在线时恢复选择', () => {
  const song = { ...track, id: 'tx:321', providerId: 'tx' }
  usePlayer.setState({ track: song, queue: [song] })
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: false }))
  mount()
  const quality = screen.getByRole('button', { name: /音质切换/ })
  fireEvent.click(quality)
  expect(screen.getByRole('menu', { name: '播放音质' })).toBeInTheDocument()

  act(() => usePlayer.setState({ localPlaybackId: 'local:' + '1'.repeat(64), resolvedQuality: 'flac24bit' }))
  expect(quality).toBeDisabled()
  expect(quality).toHaveTextContent('Hi-Res')
  expect(quality).toHaveAttribute('aria-expanded', 'false')
  expect(screen.queryByRole('menu', { name: '播放音质' })).not.toBeInTheDocument()
  clickButton('音频选项')
  const dialog = within(screen.getByRole('dialog', { name: '音频选项' }))
  expect(dialog.getByText('当前播放 ' + qualityName('flac24bit'))).toBeInTheDocument()
  expect(dialog.queryByRole('combobox', { name: '播放音质' })).not.toBeInTheDocument()

  act(() => usePlayer.setState({ localPlaybackId: null, resolvedQuality: '320k' }))
  expect(dialog.getByRole('combobox', { name: '播放音质' })).toBeEnabled()
  expect(quality).toBeEnabled()
  expect(quality).toHaveAttribute('aria-expanded', 'false')
})

it('自动音质显示解析结果，未知时不冒充母带', () => {
  const item = { ...track, qualities: ['128k', 'master'], catalogQualities: ['flac'] }
  usePlayer.setState({ track: item, queue: [item], requestedQuality: 'standard', resolvedQuality: '320k' })
  mount()
  const button = screen.getByRole('button', { name: /音质切换.*当前播放.*320/ })
  expect(button).toHaveTextContent('320K')
  act(() => usePlayer.setState({ requestedQuality: 'master', resolvedQuality: null }))
  expect(button).toHaveTextContent(/^音质$/)
  expect(button).not.toHaveAccessibleName(/当前播放/)
  fireEvent.click(screen.getByRole('button', { name: '播放队列' }))
  const queue = screen.getByRole('region', { name: '播放队列' })
  expect(within(queue).getByRole('button', { current: true })).toHaveTextContent(track.title)
  expect(within(queue).queryByText('MASTER')).toBeNull()
})

it('底栏和全屏共用队列，收起返回底栏所在页', () => {
  mount('/')
  fireEvent.click(screen.getByRole('button', { name: '播放队列' }))
  const queue = screen.getByRole('region', { name: '播放队列' })
  expect(queue).toHaveClass('player-queue-page')
  const current = within(queue).getByRole('button', { current: true })
  expect(current.querySelector('.track-equalizer')).toBeTruthy()
  fireEvent.click(within(queue).getByRole('button', { name: '收起播放队列' }))
  expect(screen.getByRole('contentinfo', { name: '音乐播放器' })).toBeInTheDocument()
})

it('队列保留真实操作且没有直连提示', () => {
  usePlayer.setState({ queue: [track, { ...track, id: 'next' }] })
  mount()
  fireEvent.click(screen.getByRole('button', { name: '播放队列' }))
  const queue = screen.getByRole('region', { name: '播放队列' })
  expect(queue).toHaveTextContent(track.title)
  expect(queue).not.toHaveTextContent(/直连/)
  fireEvent.click(within(queue).getByRole('button', { name: '清空待播' }))
  fireEvent.click(within(queue).getByRole('button', { name: '确认清空待播' }))
  expect(usePlayer.getState().queue).toEqual([track])
})

it('空态、媒体错误和未授权下载均有明确状态', () => {
  usePlayer.setState({ error: '源暂不可用', track: { ...track, canDownload: false } })
  const view = mount()
  expect(screen.getByRole('alert')).toHaveTextContent('源暂不可用')
  expect(screen.getByRole('button', { name: '下载当前歌曲' })).toBeDisabled()
  act(() => usePlayer.setState({ track: null, error: null }))
  expect(view.container.querySelector('.player-empty')).toHaveTextContent('请选择歌曲')
})

it('旧云端会话不显示下载入口', () => {
  queryClient.setQueryData(['/auth/session'], {
    authenticated: true,
    required: false,
    deployMode: 'cloud',
  })
  mount()
  expect(screen.queryByRole('button', { name: '下载当前歌曲' })).not.toBeInTheDocument()
})

it('新云端会话可以在播放页下载当前曲目', () => {
  queryClient.setQueryData(['/auth/session'], {
    authenticated: true,
    required: false,
    deployMode: 'cloud',
    downloadMode: 'browser',
  })
  mount()
  fireEvent.click(screen.getByRole('button', { name: '下载当前歌曲' }))
  expect(useUI.getState().downloadTracks).toEqual([track])
})

it('全屏移除重复的设置入口，倍速和音质是直接选择器，不打开重复弹窗', () => {
  const setRate = vi
    .spyOn(player, 'setRate')
    .mockImplementation((value) => usePlayer.setState({ playbackRate: value }))
  const setQuality = vi.spyOn(player, 'setQuality').mockResolvedValue(undefined)
  mount()
  expect(screen.queryByRole('button', { name: '播放设置' })).toBeNull()
  expect(screen.queryByRole('button', { name: '更多播放选项' })).toBeNull()
  expect(screen.queryByRole('button', { name: /打开设置/ })).not.toBeInTheDocument()
  const speed = screen.getByRole('button', { name: /播放倍速/ })
  fireEvent.click(speed)
  fireEvent.click(screen.getByRole('menuitem', { name: '1.5×' }))
  expect(setRate).toHaveBeenCalledWith(1.5)
  expect(speed).toHaveTextContent('1.5×')
  const quality = screen.getByRole('button', { name: /音质切换/ })
  fireEvent.click(quality)
  expect(screen.queryByRole('menuitem', { name: /FLAC/ })).toBeNull()
  fireEvent.click(screen.getByRole('menuitem', { name: qualityName('320k') }))
  expect(setQuality).toHaveBeenCalledWith('320k')
  expect(screen.queryByRole('dialog', { name: '播放设置' })).not.toBeInTheDocument()
  act(() => usePlayer.setState({ loading: true }))
  expect(quality).toBeDisabled()
  expect(speed).toBeEnabled()
})

it('迷你栏的上一首、下一首、取消加载及暂停保留真实 transport 操作', () => {
  const next = vi.spyOn(player, 'next').mockImplementation(() => {})
  const previous = vi.spyOn(player, 'previous').mockImplementation(() => {})
  const toggle = vi.spyOn(player, 'toggle').mockImplementation(() => {})
  mount('/')
  fireEvent.click(screen.getByRole('button', { name: '下一首' }))
  fireEvent.click(screen.getByRole('button', { name: '上一首' }))
  expect(next).toHaveBeenCalledOnce()
  expect(previous).toHaveBeenCalledOnce()
  act(() => usePlayer.setState({ loading: true }))
  fireEvent.click(screen.getByRole('button', { name: '取消加载' }))
  act(() => usePlayer.setState({ loading: false, playing: true }))
  fireEvent.click(screen.getByRole('button', { name: '暂停' }))
  expect(toggle).toHaveBeenCalledTimes(2)
})

const swipeStart = {
  pointerType: 'touch',
  pointerId: 1,
  isPrimary: true,
  button: 0,
  clientX: 110,
  clientY: 65,
}

it.each(['touch', 'mouse'])('小屏曲目信息左右滑切歌，轻点仍打开全屏（%s）', (pointerType) => {
  vi.stubGlobal(
    'matchMedia',
    vi.fn(() => ({ matches: true })),
  )
  const next = vi.spyOn(player, 'next').mockImplementation(() => {})
  const previous = vi.spyOn(player, 'previous').mockImplementation(() => {})
  mount('/')
  const button = screen.getByRole('button', { name: '打开全屏播放器' })
  const start = { ...swipeStart, pointerType }

  for (const clientX of [30, 190]) {
    fireEvent.pointerDown(button, start)
    fireEvent.pointerMove(button, { ...start, clientX, clientY: 68 })
    fireEvent.pointerUp(button, { ...start, clientX, clientY: 68 })
    fireEvent.click(button, { detail: 1 })
    expect(screen.getByRole('button', { name: '打开全屏播放器' })).toBe(button)
  }
  expect(next).toHaveBeenCalledOnce()
  expect(previous).toHaveBeenCalledOnce()

  fireEvent.pointerDown(button, start)
  fireEvent.pointerUp(button, start)
  fireEvent.click(button, { detail: 1 })
  expect(screen.getByRole('button', { name: '收起播放器' })).toBeInTheDocument()
})

it.each([
  { name: '纵向移动', small: true, current: track, clientX: 50, clientY: 160, cancel: false },
  { name: '微小移动', small: true, current: track, clientX: 95, clientY: 65, cancel: false },
  { name: '取消手势', small: true, current: track, clientX: 30, clientY: 65, cancel: true },
  { name: '空态', small: true, current: null, clientX: 30, clientY: 65, cancel: false },
  { name: '桌面', small: false, current: track, clientX: 30, clientY: 65, cancel: false },
])('迷你栏 $name 不切歌', ({ small, current, clientX, clientY, cancel }) => {
  vi.stubGlobal(
    'matchMedia',
    vi.fn(() => ({ matches: small })),
  )
  const next = vi.spyOn(player, 'next').mockImplementation(() => {})
  const previous = vi.spyOn(player, 'previous').mockImplementation(() => {})
  usePlayer.setState({ track: current })
  mount('/')
  const button = screen.getByRole('button', { name: '打开全屏播放器' })
  const end = { ...swipeStart, clientX, clientY }
  fireEvent.pointerDown(button, swipeStart)
  fireEvent.pointerMove(button, end)
  if (cancel) fireEvent.pointerCancel(button, end)
  fireEvent.pointerUp(button, end)
  expect(next).not.toHaveBeenCalled()
  expect(previous).not.toHaveBeenCalled()
})

it.each([
  [40, 1],
  [180, 0],
])('小屏左滑 40px 耗时 %i 毫秒时按速度判断切歌', (elapsed, count) => {
  vi.stubGlobal(
    'matchMedia',
    vi.fn(() => ({ matches: true })),
  )
  const next = vi.spyOn(player, 'next').mockImplementation(() => {})
  mount('/')
  const button = screen.getByRole('button', { name: '打开全屏播放器' })
  const down = createEvent.pointerDown(button, swipeStart)
  const up = createEvent.pointerUp(button, { ...swipeStart, clientX: 70 })
  Object.defineProperty(down, 'timeStamp', { value: 1000 })
  Object.defineProperty(up, 'timeStamp', { value: 1000 + elapsed })
  fireEvent(button, down)
  fireEvent.pointerMove(button, { ...swipeStart, clientX: 70 })
  fireEvent(button, up)
  expect(next).toHaveBeenCalledTimes(count)
})

it('小屏曲目信息聚焦时，方向键可切歌', () => {
  vi.stubGlobal(
    'matchMedia',
    vi.fn(() => ({ matches: true })),
  )
  const next = vi.spyOn(player, 'next').mockImplementation(() => {})
  const previous = vi.spyOn(player, 'previous').mockImplementation(() => {})
  mount('/')
  const button = screen.getByRole('button', { name: '打开全屏播放器' })
  act(() => button.focus())
  fireEvent.keyDown(button, { key: 'ArrowLeft' })
  expect(previous).toHaveBeenCalledOnce()
  expect(next).not.toHaveBeenCalled()
  fireEvent.keyDown(button, { key: 'ArrowRight' })
  expect(next).toHaveBeenCalledOnce()
  expect(button).toHaveFocus()
})

it('空态、加载和时间更新不卸载底栏、进度输入与主按钮，空态仅禁用跳曲与进度', () => {
  queryClient.setQueryData([`/tracks/${encodeURIComponent(track.id)}/lyrics`], { lines: [] })
  usePlayer.setState({ track: null, duration: 0, position: 0 })
  const view = mount('/')
  const footer = screen.getByRole('contentinfo', { name: '音乐播放器' })
  const seek = screen.getByRole('slider', { name: '播放进度' })
  const main = screen.getByRole('button', { name: '播放' })
  expect(seek).toBeDisabled()
  expect(screen.getByRole('button', { name: '下一首' })).toBeDisabled()
  expect(screen.getByRole('button', { name: '上一首' })).toBeDisabled()
  expect(vi.mocked(fetch).mock.calls.some(([input]) => String(input).endsWith('/lyrics'))).toBe(false)
  act(() => usePlayer.setState({ track, duration: 120, position: 18, loading: true }))
  expect(screen.getByRole('button', { name: '取消加载' })).toBe(main)
  expect(screen.getByRole('slider', { name: '播放进度' })).toBe(seek)
  expect(seek).toBeEnabled()
  act(() => usePlayer.setState({ position: 19, loading: false, playing: true }))
  expect(screen.getByRole('button', { name: '暂停' })).toBe(main)
  expect(screen.getByRole('contentinfo', { name: '音乐播放器' })).toBe(footer)
  expect(view.container.querySelector('.player-time')).toHaveAccessibleName('播放时间 00:19 / 02:00')
})

it.each([
  [0, 30, '0', '0%', true],
  [Number.NaN, 30, '0', '0%', true],
  [Number.POSITIVE_INFINITY, 30, '0', '0%', true],
  [120, -5, '0', '0%', false],
  [120, 180, '120', '100%', false],
  [120, Number.NaN, '0', '0%', false],
  [120, 30, '30', '25%', false],
])('进度防御非法数值：duration=%s position=%s', (duration, position, value, progress, disabled) => {
  usePlayer.setState({ duration, position })
  mount('/')
  const input = screen.getByRole('slider', { name: '播放进度' })
  expect(input).toHaveValue(value)
  expect(input.style.getPropertyValue('--progress')).toBe(progress)
  if (disabled) expect(input).toBeDisabled()
  else expect(input).toBeEnabled()
})

it('拖动迷你进度仅调用 seek，不切歌、不强制播放，也不重置倍速', () => {
  const seek = vi.spyOn(player, 'seek').mockImplementation(() => {})
  const play = vi.spyOn(player, 'play').mockResolvedValue()
  const toggle = vi.spyOn(player, 'toggle').mockImplementation(() => {})
  usePlayer.setState({ playbackRate: 1.5, playing: false })
  mount('/')
  fireEvent.change(screen.getByRole('slider', { name: '播放进度' }), { target: { value: '42' } })
  expect(seek).toHaveBeenCalledWith(42)
  expect(play).not.toHaveBeenCalled()
  expect(toggle).not.toHaveBeenCalled()
  expect(usePlayer.getState()).toMatchObject({ playbackRate: 1.5, playing: false })
})

it.each(['/', '/now-playing'])('拖动进度只预览，松手提交一次，播放中等待缓冲仍可暂停 %s', (path) => {
  const seek = vi.spyOn(player, 'seek').mockImplementation(() => {})
  usePlayer.setState({ playing: true })
  mount(path)
  const slider = screen.getByRole('slider', { name: '播放进度' })
  const pause = screen.getByRole('button', { name: '暂停' })
  fireEvent.pointerDown(slider, swipeStart)
  fireEvent.input(slider, { target: { value: '39' } })
  fireEvent.input(slider, { target: { value: '54.5' } })
  act(() => usePlayer.setState({ position: 19, loading: true }))
  expect(screen.getByRole('button', { name: '暂停' })).toBe(pause)
  expect(slider).toHaveValue('54.5')
  expect(seek).not.toHaveBeenCalled()
  fireEvent.pointerUp(slider, swipeStart)
  fireEvent.lostPointerCapture(slider, swipeStart)
  expect(seek).toHaveBeenCalledExactlyOnceWith(54.5)
})

it('手势取消或中途换曲不把拖动位置带到下一首', () => {
  const seek = vi.spyOn(player, 'seek').mockImplementation(() => {})
  mount('/')
  const slider = screen.getByRole('slider', { name: '播放进度' })
  fireEvent.pointerDown(slider, swipeStart)
  fireEvent.input(slider, { target: { value: '34' } })
  fireEvent.pointerCancel(slider, swipeStart)
  expect(slider).toHaveValue('18')
  fireEvent.pointerDown(slider, swipeStart)
  fireEvent.input(slider, { target: { value: '37' } })
  act(() => usePlayer.setState({ track: { ...track, id: 'kw:another' }, position: 0 }))
  fireEvent.pointerUp(slider, swipeStart)
  expect(slider).toHaveValue('0')
  expect(seek).not.toHaveBeenCalled()
})

it('底栏点击音量按钮展开和收起，外部点击关闭且入口保持原节点', () => {
  mount('/')
  const trigger = screen.getByRole('button', { name: '调节音量' })
  expect(screen.queryByRole('button', { name: '播放设置' })).not.toBeInTheDocument()
  expect(screen.queryByRole('slider', { name: '音量' })).not.toBeInTheDocument()
  expect(trigger).toHaveAttribute('aria-expanded', 'false')

  fireEvent.click(trigger)
  const controls = screen.getByRole('group', { name: '音量控制' })
  expect(trigger).toHaveAttribute('aria-expanded', 'true')
  const slider = within(controls).getByRole('slider', { name: '音量' })
  fireEvent.pointerDown(slider)
  expect(slider).toBeEnabled()
  expect(trigger).toHaveAttribute('aria-expanded', 'true')
  fireEvent.click(trigger)
  expect(screen.queryByRole('group', { name: '音量控制' })).not.toBeInTheDocument()
  fireEvent.click(trigger)
  fireEvent.pointerDown(document.body)
  expect(trigger).toHaveAttribute('aria-expanded', 'false')
  expect(screen.queryByRole('group', { name: '音量控制' })).not.toBeInTheDocument()
  expect(screen.getByRole('button', { name: '调节音量' })).toBe(trigger)
})

it('鼠标可悬停展开和移出收起音量，Escape 关闭并将焦点交还给按钮', () => {
  mount('/')
  const trigger = screen.getByRole('button', { name: '调节音量' })
  fireEvent.pointerEnter(trigger, { pointerType: 'touch' })
  expect(trigger).toHaveAttribute('aria-expanded', 'false')
  fireEvent.pointerEnter(trigger, { pointerType: 'mouse' })
  expect(trigger).toHaveAttribute('aria-expanded', 'true')
  fireEvent.pointerLeave(trigger, { pointerType: 'mouse' })
  expect(trigger).toHaveAttribute('aria-expanded', 'false')

  fireEvent.click(trigger)
  const slider = screen.getByRole('slider', { name: '音量' })
  act(() => slider.focus())
  expect(slider).toHaveFocus()
  fireEvent.keyDown(slider, { key: 'Escape' })
  expect(trigger).toHaveAttribute('aria-expanded', 'false')
  expect(trigger).toHaveFocus()
})

it.each([
  [
    'https://img2.kwcdn.kuwo.cn/star/upload/9/9/1543919747769_.png',
    'https://img2.kuwo.cn/star/upload/9/9/1543919747769_.png',
  ],
  ['https://img4.kwcdn.kuwo.cn/unknown.jpg', 'https://img4.kuwo.cn/unknown.jpg'],
])('旧缓存封面和全屏背景均在发请求前归一化 %s', (raw, expected) => {
  const palette = vi.spyOn(coverPalette, 'loadCoverPalette').mockResolvedValue(null)
  usePlayer.setState({ track: { ...track, coverUrl: raw } })
  const view = mount()
  const images = Array.from(view.container.querySelectorAll('img'))
  expect(images.some((image) => image.src.includes('.kwcdn.kuwo.cn'))).toBe(false)
  expect(view.container.querySelector('.player-atmosphere')).toBeInTheDocument()
  if (expected) expect(palette).toHaveBeenCalledWith(expected, { signal: expect.any(AbortSignal) })
  else expect(palette).not.toHaveBeenCalled()
})

it('歌词工具提供有限四档歌词字号，原节点和音频参数不因调字改变', async () => {
  const seek = vi.spyOn(player, 'seek').mockImplementation(() => {})
  const setRate = vi.spyOn(player, 'setRate').mockImplementation(() => {})
  usePlayer.setState({ playbackRate: 1.5, playing: false })
  const view = mount('/now-playing?view=lyrics')
  await waitFor(() => expect(view.container.querySelector('.player-lyric-line.current')).toBeTruthy())
  const current = view.container.querySelector('.player-lyric-line.current')
  const footer = view.container.querySelector('.player-immersive-footer')
  clickButton('展开歌词设置')
  clickButton('减小字号')
  expect(screen.getByRole('button', { name: '减小字号' })).toBeDisabled()
  clickButton('重置字号')
  clickButton('增大字号')
  clickButton('增大字号')
  expect(screen.getByRole('button', { name: '增大字号' })).toBeDisabled()
  expect(view.container.querySelector('.player-immersive')).toHaveAttribute('data-lyric-font', 'extra-large')
  expect(
    (view.container.querySelector('.player-immersive') as HTMLElement).style.getPropertyValue(
      '--player-lyric-scale',
    ),
  ).toBe('1.4')
  expect(view.container.querySelector('.player-lyric-line.current')).toBe(current)
  expect(view.container.querySelector('.player-immersive-footer')).toBe(footer)
  expect(seek).not.toHaveBeenCalled()
  expect(setRate).not.toHaveBeenCalled()
  expect(usePlayer.getState()).toMatchObject({ position: 18, playbackRate: 1.5, playing: false })
  expect(localStorage.getItem(LYRIC_FONT_STORAGE_KEY)).toBe('extra-large')
})

function clickButton(name: string) {
  fireEvent.click(screen.getByRole('button', { name }))
}
it('关闭重开仍记住字号，恢复默认清除设备缓存', () => {
  mount('/now-playing?view=lyrics')
  clickButton('展开歌词设置')
  clickButton('增大字号')
  clickButton('收起歌词设置')
  clickButton('展开歌词设置')
  expect(screen.getByRole('group', { name: '歌词工具' })).toHaveTextContent('大')
  clickButton('重置字号')
  expect(screen.getByRole('button', { name: '重置字号' })).toBeDisabled()
  expect(localStorage.getItem(LYRIC_FONT_STORAGE_KEY)).toBeNull()
})
it('字号改变恢复跟随当前行，不让手动暂停跟随永久卡住，点击歌词仍seek', async () => {
  const seek = vi.spyOn(player, 'seek').mockImplementation(() => {})
  const view = mount('/now-playing?view=lyrics')
  await waitFor(() => expect(view.container.querySelector('.player-lyrics-scroll')).toBeTruthy())
  fireEvent.wheel(view.container.querySelector('.player-lyrics-scroll')!)
  const lines = view.container.querySelector('.player-lyrics-scroll')
  expect(lines).toHaveAttribute('data-following', 'false')
  clickButton('展开歌词设置')
  clickButton('增大字号')
  expect(lines).toHaveAttribute('data-following', 'true')
  fireEvent.click(screen.getByRole('button', { name: '第三行测试歌词' }))
  expect(seek).toHaveBeenCalledWith(20)
})

it('空态沿用已保存的设备字号', () => {
  setLyricFont('large')
  usePlayer.setState({ track: null, duration: 0, position: 0 })
  const view = mount('/')
  clickButton('打开全屏播放器')
  expect(view.container.querySelector('.player-immersive')).toHaveAttribute('data-lyric-font', 'large')
  expect(view.container.querySelector('.player-empty')).toBeTruthy()
})
it('Storage写入被拒绝时字号仍可调且有本次会话提示', () => {
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
    throw new DOMException('blocked', 'QuotaExceededError')
  })
  const view = mount('/now-playing?view=lyrics')
  clickButton('展开歌词设置')
  clickButton('增大字号')
  expect(screen.getByRole('group', { name: '歌词工具' })).toHaveTextContent('仅本次有效')
  expect(view.container.querySelector('.player-immersive')).toHaveAttribute('data-lyric-font', 'large')
})

it('预先保存的字号不需要effect二次替换；空态音符保留唯一中心容器', () => {
  setLyricFont('large')
  const view = mount()
  expect(view.container.querySelector('.player-immersive')).toHaveAttribute('data-lyric-font', 'large')
  fireEvent.click(screen.getByRole('button', { name: '收起播放器' }))
  act(() => usePlayer.setState({ track: null }))
  expect(view.container.querySelectorAll('.player-mini-placeholder > svg')).toHaveLength(1)
})

// JSDOM 不做布局：这里仅验证对齐算法、观察器生命周期和手动阅读语义；像素几何由专用浏览器验证。
function mockLyricGeometry() {
  let height = 400
  let lineHeight = 60
  const scrollTo = vi.fn(function (this: HTMLElement, options?: ScrollToOptions | number, y?: number) {
    this.scrollTop = typeof options === 'number' ? y || 0 : options?.top || 0
  })
  const observers: { callback: () => void; disconnect: ReturnType<typeof vi.fn> }[] = []
  vi.stubGlobal(
    'ResizeObserver',
    class {
      disconnect = vi.fn()
      observe = vi.fn()
      unobserve = vi.fn()
      constructor(callback: () => void) {
        observers.push({ callback, disconnect: this.disconnect })
      }
    },
  )
  vi.spyOn(HTMLElement.prototype, 'clientHeight', 'get').mockImplementation(function (this: HTMLElement) {
    if (!this.classList.contains('player-lyrics-scroll')) return 0
    this.scrollTo = scrollTo
    return height
  })
  vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(300)
  vi.spyOn(HTMLElement.prototype, 'offsetHeight', 'get').mockImplementation(function (this: HTMLElement) {
    return this.classList.contains('player-lyric-line') ? lineHeight : 0
  })
  vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
    const container = this.closest<HTMLElement>('.player-lyrics-scroll')
    const index = container ? [...container.children].indexOf(this) : -1
    const top = index < 0 ? 50 : 50 + height / 2 + index * lineHeight - container!.scrollTop
    return {
      x: 0,
      y: top,
      top,
      bottom: top + lineHeight,
      left: 0,
      right: 300,
      width: 300,
      height: lineHeight,
      toJSON: () => ({}),
    }
  })
  return {
    scrollTo,
    observers,
    resize(nextHeight: number, nextLineHeight = lineHeight) {
      height = nextHeight
      lineHeight = nextLineHeight
      observers.at(-1)?.callback()
    },
  }
}

it('按歌词窗口高度留半屏空间，首尾行均可居中，resize 不调用媒体 seek', async () => {
  const geometry = mockLyricGeometry()
  const seek = vi.spyOn(player, 'seek').mockImplementation(() => {})
  const view = mount('/now-playing?view=lyrics')
  await waitFor(() => expect(geometry.scrollTo).toHaveBeenCalled())
  expect(geometry.scrollTo).toHaveBeenLastCalledWith({ top: 90, behavior: 'instant' })
  act(() => usePlayer.setState({ position: 0 }))
  expect(geometry.scrollTo).toHaveBeenLastCalledWith({ top: 30, behavior: 'smooth' })
  act(() => usePlayer.setState({ position: 21 }))
  expect(geometry.scrollTo).toHaveBeenLastCalledWith({ top: 150, behavior: 'smooth' })
  act(() => geometry.resize(240, 100))
  expect(geometry.scrollTo).toHaveBeenLastCalledWith({ top: 250, behavior: 'instant' })
  expect(seek).not.toHaveBeenCalled()
  view.unmount()
  expect(geometry.observers.every((observer) => observer.disconnect.mock.calls.length > 0)).toBe(true)
})

it('键盘/触摸暂停跟随，尺寸变化不抢手动滚动，恢复跟随后重新对齐', async () => {
  vi.stubGlobal('matchMedia', (q: string) =>
    Object.assign(new EventTarget(), { matches: q.includes('max-width: 420px') }),
  )
  const geometry = mockLyricGeometry()
  const view = mount('/now-playing?view=lyrics')
  await waitFor(() => expect(geometry.scrollTo).toHaveBeenCalled())
  const container = view.container.querySelector<HTMLElement>('.player-lyrics-scroll')!
  vi.useFakeTimers()
  fireEvent.keyDown(container, { key: 'PageDown' })
  expect(container).toHaveAttribute('data-following', 'false')
  geometry.scrollTo.mockClear()
  act(() => geometry.resize(300))
  act(() => usePlayer.setState({ position: 21 }))
  expect(geometry.scrollTo).not.toHaveBeenCalled()
  act(() => vi.advanceTimersByTime(2100))
  fireEvent.wheel(container)
  act(() => vi.advanceTimersByTime(2999))
  expect(geometry.scrollTo).not.toHaveBeenCalled()
  act(() => vi.advanceTimersByTime(1))
  expect(geometry.scrollTo).toHaveBeenCalled()
  expect(screen.queryByText('回到当前歌词')).toBeNull()
  fireEvent.touchStart(container, { touches: [{ clientY: 80 }] })
  fireEvent.touchMove(container, { touches: [{ clientY: 20 }] })
  act(() => vi.advanceTimersByTime(4000))
  expect(container).toHaveAttribute('data-following', 'false')
  fireEvent.touchEnd(container)
  act(() => vi.advanceTimersByTime(3000))
  expect(container).toHaveAttribute('data-following', 'true')
  vi.useRealTimers()
  geometry.scrollTo.mockClear()
  fireEvent.keyDown(document, { key: 'ArrowLeft' })
  fireEvent.keyDown(document, { key: 'ArrowRight' })
  expect(geometry.scrollTo).toHaveBeenLastCalledWith(expect.objectContaining({ behavior: 'instant' }))
})

it('隐藏或零高歌词不滚动，重新有高度后补齐定位且不重建当前行', async () => {
  const geometry = mockLyricGeometry()
  geometry.resize(0)
  const view = mount('/now-playing?view=lyrics')
  await waitFor(() => expect(view.container.querySelector('.player-lyric-line.current')).toBeTruthy())
  const current = view.container.querySelector('.player-lyric-line.current')
  expect(geometry.scrollTo).not.toHaveBeenCalled()
  act(() => geometry.resize(320))
  expect(geometry.scrollTo).toHaveBeenLastCalledWith({ top: 90, behavior: 'instant' })
  expect(view.container.querySelector('.player-lyric-line.current')).toBe(current)
  const calls = geometry.scrollTo.mock.calls.length
  act(() => geometry.resize(320))
  expect(geometry.scrollTo).toHaveBeenCalledTimes(calls)
})

it('只标记真实 iframe，不将 fnOS 路径或宿主顶栏高度当作播放器 padding', () => {
  const view = mount()
  expect(view.container.querySelector('.player-immersive')).toHaveAttribute('data-embedded', 'false')
  expect(view.container.querySelector('.player-immersive')).not.toHaveAttribute('data-host')
})

it('静音操作委派给 store.toggleMute，不在组件内保存或恢复音量', () => {
  const toggleMute = vi.spyOn(player, 'toggleMute').mockImplementation(() => {})
  const volume = vi.spyOn(player, 'volume').mockImplementation(() => {})
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: false }))
  mount()
  clickButton('音频选项')
  fireEvent.click(
    within(screen.getByRole('dialog', { name: '音频选项' })).getByRole('button', { name: '静音' }),
  )
  expect(toggleMute).toHaveBeenCalledTimes(1)
  expect(volume).not.toHaveBeenCalled()
  act(() => usePlayer.setState({ muted: true, volume: 0, volumeBeforeMute: 0.38 }))
  fireEvent.click(
    within(screen.getByRole('dialog', { name: '音频选项' })).getByRole('button', { name: '取消静音' }),
  )
  expect(toggleMute).toHaveBeenCalledTimes(2)
  expect(volume).not.toHaveBeenCalled()
})

it('从持久化静音状态重开底栏音量时，按钮沿用 store 静音标记及原音量', () => {
  usePlayer.setState({ volume: 0, muted: true, volumeBeforeMute: 0.38 })
  const toggleMute = vi.spyOn(player, 'toggleMute').mockImplementation(() => {
    const { volume, volumeBeforeMute } = usePlayer.getState()
    const next = volume > 0 ? 0 : volumeBeforeMute
    usePlayer.setState({ volume: next, muted: next === 0 })
  })
  const volume = vi
    .spyOn(player, 'volume')
    .mockImplementation((value) => usePlayer.setState({ volume: value }))
  mount('/')
  const trigger = screen.getByRole('button', { name: '调节音量' })
  fireEvent.click(trigger)
  expect(screen.getByRole('button', { name: '取消静音' })).toBeInTheDocument()
  fireEvent.click(trigger)
  fireEvent.click(trigger)
  fireEvent.click(screen.getByRole('button', { name: '取消静音' }))
  expect(toggleMute).toHaveBeenCalledTimes(1)
  expect(usePlayer.getState()).toMatchObject({ volume: 0.38, muted: false, volumeBeforeMute: 0.38 })
  const slider = screen.getByRole('slider', { name: '音量' })
  expect(slider).toHaveValue('0.38')
  fireEvent.change(slider, { target: { value: '0.6' } })
  expect(volume).toHaveBeenCalledWith(0.6)
  expect(slider).toHaveValue('0.6')
  fireEvent.click(screen.getByRole('button', { name: '静音' }))
  expect(toggleMute).toHaveBeenCalledTimes(2)
  expect(screen.getByRole('button', { name: '取消静音' })).toBeInTheDocument()
})

it('小屏耳机按钮使用播放器主题', () => {
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: false }))
  mount()
  clickButton('音频选项')
  const dialog = screen.getByRole('dialog', { name: '音频选项' })
  expect(dialog).toHaveClass('player-dialog')
})

it('双立柱只有一套左侧播放控制，底部只放辅助功能；歌词切换保持进度与控制节点', async () => {
  vi.stubGlobal('matchMedia', (q: string) =>
    Object.assign(new EventTarget(), { matches: q.includes('min-width:840px') }),
  )
  const view = mount()
  const deck = screen.getByRole('region', { name: '播放控制台' })
  const seek = within(deck).getByRole('slider', { name: '播放进度' })
  const controls = deck.querySelector('.player-transport')
  expect(view.container.querySelectorAll('.player-seek')).toHaveLength(1)
  expect(view.container.querySelector('.player-deck-meta h1')).toHaveTextContent(track.title)
  const dock = screen.getByRole('contentinfo', { name: '播放辅助工具' })
  expect(within(dock).getByRole('slider', { name: '音量' })).toBeInTheDocument()
  expect(dock.querySelector('.player-seek')).toBeNull()
  expect(dock.querySelector('.player-transport')).toBeNull()
  await waitFor(() => expect(view.container.querySelector('.player-lyric-line.current')).toBeTruthy())
  const lyric = view.container.querySelector('.player-lyric-line.current')
  expect(within(dock).queryByRole('button', { name: '显示完整歌词' })).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: '信息' }))
  fireEvent.click(screen.getByRole('button', { name: '歌词' }))
  expect(within(deck).getByRole('slider', { name: '播放进度' })).toBe(seek)
  expect(deck.querySelector('.player-transport')).toBe(controls)
  expect(view.container.querySelector('.player-lyric-line.current')).toBe(lyric)
  expect(view.container.querySelector('.player-immersive')).toHaveAttribute('data-immersed', 'false')
  expect(within(deck).getByRole('slider', { name: '播放进度' })).toBe(seek)
})

it('辅栏默认显示1.0×但不将1.25等真实倍速四舍五入', () => {
  const view = mount()
  expect(view.container.querySelector('.player-rate-select > span')).toHaveTextContent('1.0×')
  act(() => usePlayer.setState({ playbackRate: 1.25 }))
  expect(view.container.querySelector('.player-rate-select > span')).toHaveTextContent('1.25×')
})

it.each([{}, 'unexpected text', 7])('歌词容器异常不卸载播放器：%j', (lines) => {
  queryClient.setQueryData([`/tracks/${encodeURIComponent(track.id)}/lyrics`], { lines })
  const view = mount()
  expect(view.container.querySelector('.player-immersive')).toBeInTheDocument()
  expect(view.container.querySelectorAll('.player-transport.large')).toHaveLength(1)
  expect(within(screen.getByRole('region', { name: '歌词' })).getByRole('heading')).toHaveTextContent(
    '暂无歌词',
  )
  expect(usePlayer.getState().position).toBe(18)
})
it('歌词混有null和非法条目时只用有效行，排序与控制保留，文本不解析为HTML', () => {
  queryClient.setQueryData([`/tracks/${encodeURIComponent(track.id)}/lyrics`], {
    lines: [
      null,
      0,
      'invalid',
      {},
      { time: '10', text: '非法时间' },
      { time: 20, text: '后行' },
      { time: 0, text: '<b>有效歌词</b>' },
      { time: -1, text: '负数' },
    ],
  })
  const view = mount()
  expect([...view.container.querySelectorAll('.player-lyric-line')].map((line) => line.textContent)).toEqual([
    '<b>有效歌词</b>',
    '后行',
  ])
  expect(view.container.querySelector('.player-lyric-line b')).toBeNull()
  expect(view.container.querySelector('.player-transport.large')).toBeInTheDocument()
  expect(usePlayer.getState().position).toBe(18)
})

it('小屏音频选项以紧凑选择行呈现速度和音质，不再显示六块速度矩阵', () => {
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: false }))
  mount()
  clickButton('音频选项')
  const dialog = screen.getByRole('dialog', { name: '音频选项' })
  const speed = within(dialog).getByRole('combobox', { name: '播放速度' })
  expect(dialog.querySelector('select')).toBeNull()
  fireEvent.keyDown(speed, { key: 'ArrowDown' })
  expect(within(dialog).getAllByRole('option')).toHaveLength(6)
  expect(within(dialog).getByRole('option', { name: '1.0×', selected: true })).toBeInTheDocument()
  fireEvent.keyDown(speed, { key: 'ArrowDown' })
  expect(speed).toHaveAttribute(
    'aria-activedescendant',
    within(dialog).getByRole('option', { name: '1.25×' }).id,
  )
  fireEvent.keyDown(speed, { key: 'Escape' })
  expect(speed).toHaveAttribute('aria-expanded', 'false')
  expect(dialog.querySelector('.player-rate-options')).toBeNull()
  const quality = within(dialog).getByRole('combobox', { name: '播放音质' })
  fireEvent.click(quality)
  fireEvent.blur(quality, { relatedTarget: speed })
  expect(quality).toHaveAttribute('aria-expanded', 'true')
  fireEvent.click(speed)
  expect(quality).toHaveAttribute('aria-expanded', 'false')
  expect(speed).toHaveAttribute('aria-expanded', 'true')
  fireEvent.keyDown(speed, { key: 'Tab' })
  expect(speed).toHaveAttribute('aria-expanded', 'false')
  expect(within(dialog).getByRole('slider', { name: '音量' })).toBeInTheDocument()
})
it.each([
  ['/', '打开全屏播放器'],
  ['/now-playing', '选择封面类型'],
])('%s 封面跟随播放界面设置且保留封面和按钮节点', (path, name) => {
  mount(path)
  const button = screen.getByRole('button', { name })
  const image = button.querySelector('img')
  expect(image).toBeInTheDocument()
  for (const style of ['circle', 'vinyl', 'default'] as const) {
    act(() => {
      setPreference('coverStyle', style)
    })
    expect(button).toHaveAttribute('data-cover-style', style)
    if (style === 'vinyl') {
      act(() => usePlayer.setState({ playing: true, loading: false }))
      expect(button).toHaveAttribute('data-spinning', 'true')
      act(() => usePlayer.setState({ playing: false }))
      expect(button).toHaveAttribute('data-spinning', 'false')
    }
    expect(screen.getByRole('button', { name })).toBe(button)
    expect(button.querySelector('img')).toBe(image)
  }
})

it.each(['/', '/now-playing?view=lyrics'])('模拟逐字只更新当前行显示，不重新请求或改写原文 %s', (path) => {
  const key = ['/tracks/fixture%3Aplayer/lyrics']
  const original = {
    source: '本地测试',
    lines: [
      { time: 10, text: '月光落下' },
      { time: 14, text: '下一行' },
    ],
  }
  queryClient.setQueryData(key, original)
  usePlayer.setState({ position: 10.2, playbackRate: 1.5 })
  const { container } = mount(path)
  const parts = () => container.querySelectorAll<HTMLElement>('.timed-lyric-word')
  expect(parts()).toHaveLength(0)
  act(() => setPreference('simulateWordLyrics', true))
  expect(parts()).toHaveLength(4)
  const first = parts()[0]
  expect(parseFloat(first.style.getPropertyValue('--timed-lyric-fill'))).toBeGreaterThan(0)
  expect(first).not.toHaveAttribute('data-singing')
  act(() => usePlayer.setState({ position: 13.9 }))
  expect(parts()[0]).toBe(first)
  expect(first.style.getPropertyValue('--timed-lyric-fill')).toBe('100%')
  act(() => usePlayer.setState({ position: 10 }))
  expect(first.style.getPropertyValue('--timed-lyric-fill')).toBe('0%')
  act(() => setPreference('simulateWordLyrics', false))
  expect(parts()).toHaveLength(0)
  expect(queryClient.getQueryData(key)).toBe(original)
  expect(original.lines[0]).toEqual({ time: 10, text: '月光落下' })
  expect(lyricRequests()).toHaveLength(0)
  expect(usePlayer.getState()).toMatchObject({ position: 10, playbackRate: 1.5, playing: false })
})

it('逐字匹配由用户发起，可切逐行或恢复原文，不改变媒体位置', async () => {
  const actual = { ...track, id: 'tx:1', providerId: 'tx' }
  usePlayer.setState({ track: actual, position: 10 })
  const path = '/tracks/tx%3A1/lyrics'
  const original = { source: '扣扣', lines: [{ time: 10, text: '原文' }] }
  queryClient.setQueryData([path], original)
  const matched = {
    source: '网抑云',
    lines: [
      {
        time: 10,
        text: '同步',
        words: [
          { time: 10, end: 11, text: '同' },
          { time: 11, end: 12, text: '步' },
        ],
      },
    ],
  }
  const mock = vi.fn(
    async (input: RequestInfo | URL) =>
      new Response(
        JSON.stringify(
          String(input).includes('match=words') ? matched : String(input).includes('/lyrics') ? original : [],
        ),
        {
          headers: { 'Content-Type': 'application/json' },
        },
      ),
  )
  vi.stubGlobal('fetch', mock)
  const view = mount('/now-playing?view=lyrics')
  const current = () => view.container.querySelector('.player-lyric-line.current')
  expect(current()).toHaveTextContent('原文')
  clickButton('展开歌词设置')
  act(() => setPreference('simulateWordLyrics', true))
  const lift = screen.getByRole('button', { name: '逐字微浮起' })
  expect(lift).toBeDisabled()
  expect(lift).toHaveAttribute('aria-pressed', 'false')
  expect(lift).toHaveAccessibleDescription('需要原始逐字时间')
  clickButton('歌词来源')
  expect(screen.getByText(/模拟逐字/)).toBeInTheDocument()
  expect(mock.mock.calls.filter(([url]) => String(url).includes('match=words'))).toHaveLength(0)
  fireEvent.click(screen.getByRole('button', { name: '匹配逐字' }))
  await waitFor(() => expect(current()).toHaveTextContent('同步'))
  expect(current()?.querySelectorAll('.timed-lyric-word')).toHaveLength(2)
  expect(lift).toBeEnabled()
  expect(lift).toHaveAttribute('aria-pressed', 'true')
  expect(mock.mock.calls.filter(([url]) => String(url).includes('match=words'))).toHaveLength(1)
  const mode = screen.getByLabelText('歌词显示')
  fireEvent.click(mode)
  fireEvent.click(screen.getByRole('option', { name: '逐行' }))
  expect(current()).toHaveTextContent('原文')
  expect(current()?.querySelector('.timed-lyric-word')).toBeNull()
  fireEvent.click(mode)
  fireEvent.click(screen.getByRole('option', { name: '逐字优先' }))
  fireEvent.click(screen.getByRole('button', { name: '恢复原歌词' }))
  await waitFor(() => expect(current()).toHaveTextContent('原文'))
  expect(lift).toBeDisabled()
  expect(current()?.querySelectorAll('.timed-lyric-word')).toHaveLength(2)
  expect(usePlayer.getState().position).toBe(10)
})

it('封面快捷设置复用全局偏好，沉浸信息显示唱片内页', () => {
  const { container } = mount()
  const album = screen.getByRole('button', { name: '选择封面类型' })
  fireEvent.contextMenu(album)
  fireEvent.click(screen.getByRole('button', { name: '黑胶唱片' }))
  expect(album).toHaveAttribute('data-cover-style', 'vinyl')
  fireEvent.contextMenu(album)
  fireEvent.click(screen.getByRole('button', { name: '进入沉浸模式' }))
  act(() => setPreference('coverStyle', 'default'))
  fireEvent.keyDown(document, { key: 'ArrowLeft' })
  expect(screen.getByText('唱片内页')).toBeInTheDocument()
  expect(container.querySelector('.player-notes-heading')).toHaveTextContent(track.title)
})

const chapter = {
  ...track,
  id: 'kw:111',
  providerId: 'kw',
  bookAlbumId: '99',
  title: '第三集',
  album: '测试有声书',
}
const chapterNext = { ...chapter, id: 'kw:112', title: '第四集' }
const lyricRequests = () => vi.mocked(fetch).mock.calls.filter(([input]) => String(input).includes('/lyrics'))

it('听书底栏显示专辑，切换歌曲后再恢复歌词请求', async () => {
  usePlayer.setState({ track: chapter, queue: [chapter, track] })
  const view = mount('/')
  expect(view.container.querySelector('.player-mini-meta')).toHaveTextContent(chapter.album)
  expect(lyricRequests()).toHaveLength(0)
  act(() => usePlayer.setState({ track }))
  await waitFor(() => expect(lyricRequests()).toHaveLength(1))
})

it('大屏听书不展示章节列表，仅手动读取本集字幕，切集不沿用上一集内容', async () => {
  setPreference('simulateWordLyrics', true)
  vi.stubGlobal(
    'matchMedia',
    vi.fn(() => ({ matches: true })),
  )
  usePlayer.setState({ track: chapter, queue: [chapter, track, chapterNext] })
  mount()
  expect(screen.getByRole('button', { name: '字幕' })).toHaveAttribute('aria-pressed', 'true')
  expect(screen.queryByRole('button', { name: '章节' })).toBeNull()
  expect(screen.queryByText(chapterNext.title)).toBeNull()
  expect(lyricRequests()).toHaveLength(0)
  fireEvent.click(screen.getByRole('button', { name: '查看字幕' }))
  expect(await screen.findByText('第二行测试歌词')).toBeInTheDocument()
  expect(document.querySelector('.timed-lyric-word')).toBeNull()
  act(() => usePlayer.setState({ track: chapterNext }))
  expect(screen.queryByText('第二行测试歌词')).toBeNull()
  expect(screen.getByRole('button', { name: '查看字幕' })).toBeInTheDocument()
  expect(lyricRequests()).toHaveLength(1)
})

it('小屏恢复旧队列时按实际集合成员识别听书，混入的音乐仍可读取歌词', async () => {
  vi.stubGlobal(
    'matchMedia',
    vi.fn(() => ({ matches: false })),
  )
  const legacy = { ...chapter, bookAlbumId: undefined }
  usePlayer.setState({
    track: legacy,
    queue: [legacy, track],
    collectionId: 'kw:book_album_99',
    trackIds: [legacy.id],
  })
  mount()
  fireEvent.click(screen.getByRole('button', { name: '点击封面显示字幕' }))
  expect(screen.getByRole('button', { name: '查看字幕' })).toBeInTheDocument()
  expect(lyricRequests()).toHaveLength(0)
  act(() => usePlayer.setState({ track }))
  expect(await screen.findByText('第二行测试歌词')).toBeInTheDocument()
  expect(lyricRequests()).toHaveLength(1)
})

const localFile = {
  ...track,
  providerId: 'local',
  id: 'local:' + 'a'.repeat(64),
  artist: '',
  album: '',
  coverUrl: '',
  title: '山间回声',
}
const onlineMatch = {
  ...track,
  providerId: 'wy',
  id: 'wy:123',
  artist: '示例歌手',
  title: localFile.title,
  album: '新专辑',
  year: 2024,
}
const localPath = '/local-music/' + encodeURIComponent(localFile.id)

it('快速切歌不闪加载提示和搜索入口，慢请求按当前歌曲独立计时', () => {
  vi.useFakeTimers()
  vi.mocked(fetch).mockImplementation(() => new Promise(() => {}))
  queryClient.setQueryData(['/local-music/settings'], { enabled: true })
  queryClient.setQueryData([`/tracks/${encodeURIComponent(track.id)}/lyrics`], {
    lines: [{ time: 1, text: '上一首的歌词' }],
  })
  const { container } = mount('/now-playing?view=lyrics')
  const panel = screen.getByRole('region', { name: '歌词' })
  const controls = container.querySelector('.player-transport')
  expect(panel).toHaveTextContent('上一首的歌词')
  act(() => usePlayer.setState({ track: localFile }))
  expect(panel).toHaveAttribute('aria-busy', 'true')
  expect(panel).toBeEmptyDOMElement()
  act(() => vi.advanceTimersByTime(400))
  act(() => usePlayer.setState({ track: { ...localFile, id: 'local:' + 'b'.repeat(64) } }))
  act(() => vi.advanceTimersByTime(400))
  expect(panel).toBeEmptyDOMElement()
  act(() => vi.advanceTimersByTime(200))
  expect(panel).toHaveTextContent('正在读取歌词')
  expect(within(panel).getByRole('button', { name: '搜索歌词' })).toBeEnabled()
  act(() => usePlayer.setState({ track: localFile }))
  expect(panel).toBeEmptyDOMElement()
  act(() => usePlayer.setState({ track }))
  expect(panel).toHaveTextContent('上一首的歌词')
  expect(panel).toHaveAttribute('aria-busy', 'false')
  act(() => vi.advanceTimersByTime(1000))
  expect(panel).not.toHaveTextContent('正在读取歌词')
  expect(container.querySelector('.player-transport')).toBe(controls)
})

it('本地歌词为空时，等待起播自动匹配期间不闪暂无歌词，暂停后可手动搜索', () => {
  usePlayer.setState({ track: localFile, loading: true, playing: false })
  queryClient.setQueryData(['/local-music/settings'], { enabled: true, autoComplete: false })
  queryClient.setQueryData([localPath + '/lyrics?prefer=words'], { lines: [] })
  const { container } = mount('/now-playing?view=lyrics')
  const panel = container.querySelector('.player-lyrics-panel')
  expect(panel).toHaveAttribute('aria-busy', 'true')
  expect(panel).toBeEmptyDOMElement()
  act(() => usePlayer.setState({ loading: false }))
  expect(panel).toHaveTextContent('暂无歌词')
  expect(panel).toHaveTextContent('搜索歌词')
})

it('本地普通歌词可以模拟，纯文本保持原样', async () => {
  setPreference('simulateWordLyrics', true)
  usePlayer.setState({ track: localFile, queue: [localFile] })
  queryClient.setQueryData(['/local-music/settings'], { enabled: false })
  const key = [localPath + '/lyrics?prefer=words']
  queryClient.setQueryData(key, { source: '内嵌歌词', lines: [{ time: 18, text: '山风' }] })
  const { container } = mount('/now-playing?view=lyrics')
  expect(container.querySelectorAll('.timed-lyric-word')).toHaveLength(2)
  queryClient.setQueryData(key, { source: '内嵌歌词', lines: [], plain: '无时间轴的歌词' })
  expect(await screen.findByText('无时间轴的歌词')).toBeInTheDocument()
  expect(container.querySelector('.timed-lyric-word')).toBeNull()
  expect(lyricRequests()).toHaveLength(0)
})

it('本地文件无歌词可搜索选用某一版本，不切换音频或改写队列', async () => {
  usePlayer.setState({ track: localFile, queue: [localFile], playing: true })
  queryClient.setQueryData(['/local-music/settings'], { enabled: true, autoComplete: false })
  queryClient.setQueryData([localPath + '/lyrics?prefer=words'], { lines: [], source: '' })
  queryClient.setQueryData(
    ['/search?q=' + encodeURIComponent(localFile.title) + '&type=track&source=all&page=1'],
    { tracks: [onlineMatch] },
  )
  queryClient.setQueryData(['/tracks/wy%3A123/lyrics'], {
    lines: [{ time: 1, text: '手动搜索选用的歌词' }],
    source: 'wy',
  })
  mount('/now-playing?view=lyrics')
  const button = await screen.findByRole('button', { name: '搜索歌词' })
  fireEvent.click(button)
  expect(screen.getByRole('dialog', { name: '歌词来源' })).toBeInTheDocument()
  clickButton('手动搜索')
  const dialog = within(screen.getByRole('dialog', { name: '搜索歌词' }))
  expect(dialog.getByRole('searchbox')).toHaveValue(localFile.title)
  fireEvent.click(dialog.getByRole('button', { name: /新专辑/ }))
  expect(await screen.findByText('手动搜索选用的歌词')).toBeInTheDocument()
  expect(usePlayer.getState().track).toEqual(localFile)
  expect(usePlayer.getState().queue).toEqual([localFile])
  const stored = readClientData(CLIENT_DATA_KEYS.localLyricPicks)
  expect(stored).toContain(onlineMatch.id)
  expect(stored).not.toContain('手动搜索选用的歌词')
  cleanup()
  queryClient.clear()
  queryClient.setQueryData(['/local-music/settings'], { enabled: true })
  queryClient.setQueryData([localPath + '/lyrics?prefer=words'], { lines: [{ time: 0, text: '本地歌词' }] })
  vi.mocked(fetch).mockImplementation(async (url) =>
    Response.json(
      String(url).endsWith('/tracks/wy%3A123/lyrics')
        ? { lines: [{ time: 1, text: '重新取得手选歌词' }] }
        : [],
    ),
  )
  mount('/now-playing?view=lyrics')
  expect(await screen.findByText('重新取得手选歌词')).toBeInTheDocument()
  const another = { ...localFile, id: 'local:' + 'b'.repeat(64) }
  queryClient.setQueryData(['/local-music/' + encodeURIComponent(another.id) + '/lyrics?prefer=words'], {
    lines: [wordsLine],
  })
  act(() => usePlayer.setState({ track: another }))
  expect(screen.queryByText('重新取得手选歌词')).toBeNull()
  act(() => usePlayer.setState({ track: localFile }))
  expect(await screen.findByText('重新取得手选歌词')).toBeInTheDocument()
  clickButton('展开歌词设置')
  clickButton('歌词来源')
  clickButton('清除本曲手选版本')
  expect(await screen.findByText('本地歌词')).toBeInTheDocument()
  expect(readClientData(CLIENT_DATA_KEYS.localLyricPicks)).not.toContain(onlineMatch.id)
})

it('本地播放自动补全只填空缺，原有歌词优先且保留歌曲身份', async () => {
  const original = { ...localFile, artist: '已有歌手' }
  usePlayer.setState({ track: original, queue: [original], playing: true })
  queryClient.setQueryData(['/local-music/settings'], { enabled: true, autoComplete: true })
  queryClient.setQueryData([localPath + '/lyrics?prefer=words'], {
    lines: [{ time: 1, text: '文件中的歌词' }],
    source: '内嵌歌词',
  })
  vi.mocked(fetch).mockImplementation(async (url) =>
    String(url).endsWith('/match') ? Response.json(onlineMatch) : Response.json([]),
  )
  mount('/now-playing?view=lyrics')
  expect(await screen.findByText('文件中的歌词')).toBeInTheDocument()
  await waitFor(() => expect(screen.getByText(/已有歌手.*新专辑/)).toBeInTheDocument())
  expect(screen.getByText('文件中的歌词')).toBeInTheDocument()
  expect(usePlayer.getState().track).toEqual(original)
})

const wordsLine = {
  time: 10,
  text: '同步',
  words: [
    { time: 10, end: 11, text: '同' },
    { time: 11, end: 12, text: '步' },
  ],
}

function localLyricsFixture(lines: { time: number; text: string }[], duration = 120) {
  usePlayer.setState({ track: localFile, queue: [localFile], playing: true, position: 10 })
  queryClient.setQueryData(['/local-music/settings'], { enabled: true, autoComplete: false })
  for (const path of ['/lyrics', '/lyrics?prefer=words']) {
    queryClient.setQueryData([localPath + path], { source: lines.length ? '内嵌歌词' : '', lines })
  }
  queryClient.setQueryData([localPath + '/match?purpose=lyrics'], { ...onlineMatch, duration })
  queryClient.setQueryData(['/tracks/wy%3A123/lyrics'], { source: 'wy', lines: [{ time: 10, text: '原文' }] })
  vi.mocked(fetch).mockImplementation(async (url) =>
    Response.json(String(url).includes('?match=words') ? { source: 'kg', lines: [wordsLine] } : []),
  )
  return mount('/now-playing?view=lyrics').container
}

it('关闭资料补全也能自动跨平台找逐字，且不会给在线歌曲自动套用本地选择', async () => {
  const page = localLyricsFixture([])
  await waitFor(() => expect(page.querySelectorAll('.timed-lyric-word')).toHaveLength(2))
  expect(queryClient.getQueryData(['/tracks/wy%3A123/lyrics?match=words'])).toBeUndefined()
  expect(page).not.toHaveTextContent('新专辑')
  expect(usePlayer.getState().track).toEqual(localFile)
  clickButton('展开歌词设置')
  clickButton('歌词来源')
  const dlg = within(screen.getByRole('dialog', { name: '歌词来源' }))
  expect(dlg.getByRole('button', { name: '逐字优先' })).toHaveAttribute('aria-pressed', 'true')
  expect(dlg.getByRole('status')).toHaveTextContent('逐字歌词')
  expect(dlg.getByRole('button', { name: '仅本地' })).toBeEnabled()
  expect(dlg.queryByRole('searchbox')).toBeNull()
  clickButton('手动搜索')
  clickButton('清空搜索')
  expect(screen.getByRole('searchbox')).toHaveValue('')
  clickButton('返回歌词来源')
  clickButton('逐字优先')
  expect(page.querySelectorAll('.timed-lyric-word')).toHaveLength(2)
  expect(usePlayer.getState().position).toBe(10)
})

it('已有内嵌逐字时直接显示，不联网搜索歌词', async () => {
  const page = localLyricsFixture([wordsLine])
  expect(page.querySelectorAll('.timed-lyric-word')).toHaveLength(2)
  expect(vi.mocked(fetch).mock.calls.some(([url]) => String(url).includes('/lyrics'))).toBe(false)
})

it('自动模式只补时间和正文同时一致的行，可切回内嵌', async () => {
  setPreference('localLyricMode', 'auto')
  const page = localLyricsFixture([
    { time: 10, text: '同步' },
    { time: 12, text: '原有结尾' },
  ])
  await waitFor(() => expect(page.querySelectorAll('.timed-lyric-word')).toHaveLength(2))
  expect(page).toHaveTextContent('原有结尾')
  clickButton('展开歌词设置')
  clickButton('歌词来源')
  clickButton('仅本地')
  await waitFor(() => expect(page.querySelectorAll('.timed-lyric-word')).toHaveLength(0))
  expect(page).toHaveTextContent('同步')
  expect(page).toHaveTextContent('原有结尾')
})

it('同文不同时或正文不同均不覆盖，可主动选用匹配的整版逐字', async () => {
  setPreference('localLyricMode', 'auto')
  const page = localLyricsFixture([
    { time: 9, text: '同步' },
    { time: 10, text: '本地原句' },
  ])
  clickButton('展开歌词设置')
  clickButton('歌词来源')
  await waitFor(() =>
    expect(queryClient.getQueryData(['/tracks/wy%3A123/lyrics?match=words', 'local'])).toBeTruthy(),
  )
  expect(page.querySelectorAll('.timed-lyric-word')).toHaveLength(0)
  expect(page).toHaveTextContent('本地原句')
  clickButton('逐字优先')
  await waitFor(() => expect(page.querySelectorAll('.timed-lyric-word')).toHaveLength(2))
  expect(page).not.toHaveTextContent('本地原句')
})

it('跨版本时长差过大不拿来自动配词', async () => {
  const page = localLyricsFixture([], 123)
  expect(page).toHaveTextContent('暂无歌词')
  expect(vi.mocked(fetch).mock.calls.some(([url]) => String(url).includes('/lyrics'))).toBe(false)
})

it('逐字优先切歌后仍使用同版本完整逐字，本地逐行保留为回退', async () => {
  setPreference('localLyricMode', 'auto')
  const page = localLyricsFixture([{ time: 8, text: '旧的普通歌词' }])
  clickButton('展开歌词设置')
  clickButton('歌词来源')
  clickButton('逐字优先')
  await waitFor(() => expect(page.querySelectorAll('.timed-lyric-word')).toHaveLength(2))
  const second = { ...localFile, id: 'local:' + 'c'.repeat(64) }
  const root = '/local-music/' + encodeURIComponent(second.id)
  for (const path of ['/lyrics', '/lyrics?prefer=words']) {
    queryClient.setQueryData([root + path], { lines: [{ time: 10, text: '第二首本地歌词' }] })
  }
  queryClient.setQueryData([root + '/match?purpose=lyrics'], { ...onlineMatch, id: 'wy:456' })
  queryClient.setQueryData(['/tracks/wy%3A456/lyrics'], {
    lines: [
      {
        ...wordsLine,
        text: '新曲',
        words: [
          { time: 10, end: 11, text: '新' },
          { time: 11, end: 12, text: '曲' },
        ],
      },
    ],
  })
  act(() => usePlayer.setState({ track: second }))
  expect(page).toHaveTextContent('新曲')
  expect(page).not.toHaveTextContent('第二首本地歌词')
  clickButton('歌词来源')
  expect(screen.getByRole('button', { name: '逐字优先' })).toHaveAttribute('aria-pressed', 'true')
  clickButton('仅本地')
  await waitFor(() => expect(page).toHaveTextContent('第二首本地歌词'))
  act(() => usePlayer.setState({ track: localFile }))
  expect(page).toHaveTextContent('旧的普通歌词')
})

it.each([
  {
    change: '新增普通歌词后再进行逐字匹配',
    before: [],
    after: [{ time: 10, text: '新加的同名歌词' }],
    lookup: ['/match?purpose=lyrics'],
  },
  {
    change: '改为逐字歌词后停止在线匹配',
    before: [{ time: 10, text: '修改前的歌词' }],
    after: [wordsLine],
    lookup: [],
  },
])('重新查找先读同名文件，$change', async ({ before, after, lookup }) => {
  const ownPath = '/lyrics?prefer=words'
  const matchPath = '/match?purpose=lyrics'
  usePlayer.setState({ track: localFile, queue: [localFile], playing: true, position: 10 })
  queryClient.setQueryData(['/local-music/settings'], { enabled: true, autoComplete: false })
  queryClient.setQueryData([localPath + ownPath], { lines: before })
  queryClient.setQueryData([localPath + matchPath], null)
  const requests = vi.mocked(fetch)
  requests.mockImplementation(async (url) =>
    String(url).endsWith(localPath + ownPath)
      ? Response.json({ lines: after, source: '同名歌词文件' })
      : Response.json(null),
  )

  const { container } = mount('/now-playing?view=lyrics')
  clickButton('展开歌词设置')
  clickButton('歌词来源')
  clickButton('重新查找')
  await waitFor(() => expect(screen.getByRole('button', { name: '重新查找' })).toBeEnabled())
  expect(container.querySelector('.player-lyrics-panel')).toHaveTextContent(after[0]!.text)
  expect(requests.mock.calls.map(([url]) => String(url).split(localPath)[1]).filter(Boolean)).toEqual([
    ownPath,
    ...lookup,
  ])
})

it('重读歌词未结束时切歌，不再查询上一首的在线匹配', async () => {
  const next = { ...localFile, id: 'local:' + 'b'.repeat(64) }
  const ownPath = localPath + '/lyrics?prefer=words'
  usePlayer.setState({ track: localFile, queue: [localFile, next], playing: true, position: 10 })
  queryClient.setQueryData(['/local-music/settings'], { enabled: true, autoComplete: false })
  queryClient.setQueryData([ownPath], { lines: [] })
  queryClient.setQueryData([localPath + '/match?purpose=lyrics'], null)
  queryClient.setQueryData(['/local-music/' + encodeURIComponent(next.id) + '/lyrics?prefer=words'], {
    lines: [wordsLine],
  })
  let finishRead!: (response: Response) => void
  const read = new Promise<Response>((resolve) => {
    finishRead = resolve
  })
  const requests = vi.mocked(fetch)
  requests.mockImplementation(async (url) => (String(url).endsWith(ownPath) ? read : Response.json(null)))

  const { container } = mount('/now-playing?view=lyrics')
  clickButton('展开歌词设置')
  clickButton('歌词来源')
  clickButton('重新查找')
  await waitFor(() =>
    expect(requests).toHaveBeenCalledWith(expect.stringContaining(ownPath), expect.anything()),
  )
  act(() => usePlayer.setState({ track: next }))
  await act(async () => finishRead(Response.json({ lines: [{ time: 0, text: '上一首的同名歌词' }] })))
  const panel = container.querySelector('.player-lyrics-panel')
  expect(panel).toHaveTextContent(wordsLine.text)
  expect(panel).not.toHaveTextContent('上一首的同名歌词')
  expect(requests.mock.calls.some(([url]) => String(url).includes('/match?purpose='))).toBe(false)
})

it('仅本地即使打开弹窗或重新查找也不请求在线歌词', async () => {
  setPreference('localLyricMode', 'file')
  localLyricsFixture([])
  clickButton('展开歌词设置')
  clickButton('歌词来源')
  expect(screen.getByRole('button', { name: '仅本地' })).toHaveAttribute('aria-pressed', 'true')
  expect(screen.getByRole('button', { name: /手动搜索/ })).toBeDisabled()
  clickButton('重新查找')
  await waitFor(() => expect(screen.getByRole('button', { name: '重新查找' })).toBeEnabled())
  expect(vi.mocked(fetch).mock.calls.some(([url]) => /\/match|\/tracks\//.test(String(url)))).toBe(false)
})

it('远端只有普通歌词或逐字时间轴损坏时不替换本地歌词', async () => {
  queryClient.setQueryData(['/tracks/wy%3A123/lyrics?match=words', 'local'], {
    lines: [{ ...wordsLine, text: '不匹配' }],
  })
  const page = localLyricsFixture([{ time: 10, text: '保留普通歌词' }])
  expect(page).toHaveTextContent('保留普通歌词')
  expect(page.querySelector('.timed-lyric-word')).toBeNull()
})

it('逐字匹配请求失败时继续使用普通本地歌词', async () => {
  const page = localLyricsFixture([{ time: 10, text: '原有歌词' }])
  // 单独换到没有逐字缓存的曲目，模拟匹配源暂时不可用。
  const next = { ...localFile, id: 'local:' + 'e'.repeat(64) }
  const root = '/local-music/' + encodeURIComponent(next.id)
  queryClient.setQueryData([root + '/lyrics?prefer=words'], { lines: [{ time: 10, text: '仍然可见' }] })
  queryClient.setQueryData([root + '/match?purpose=lyrics'], { ...onlineMatch, id: 'wy:987' })
  queryClient.setQueryData(['/tracks/wy%3A987/lyrics'], { lines: [{ time: 10, text: '远端普通歌词' }] })
  vi.mocked(fetch).mockImplementation(async () => new Response('', { status: 503 }))
  act(() => usePlayer.setState({ track: next }))
  await waitFor(() =>
    expect(queryClient.getQueryState(['/tracks/wy%3A987/lyrics?match=words', 'local'])?.status).toBe('error'),
  )
  expect(page).toHaveTextContent('仍然可见')
  expect(page).not.toHaveTextContent('远端普通歌词')
})

it.each(['/', '/now-playing'])('队列收起后还焦到 %s 的真实触发按钮', async (path) => {
  mount(path)
  const trigger = screen.getByRole('button', { name: '播放队列' })
  trigger.focus()
  fireEvent.click(trigger)
  expect(screen.getByRole('button', { name: '收起播放队列' })).toHaveFocus()
  fireEvent.keyDown(document, { key: 'Escape' })
  await waitFor(() => expect(screen.getByRole('button', { name: '播放队列' })).toHaveFocus())
  expect(screen.queryByRole('button', { name: '收起播放队列' })).toBeNull()
})

it('倍速和音质菜单定位当前选项，支持方向键、选择、Escape 还焦和外部点击', () => {
  const rate = vi.spyOn(player, 'setRate').mockImplementation(() => {})
  mount()
  const speed = screen.getByRole('button', { name: /播放倍速/ })
  const quality = screen.getByRole('button', { name: /音质切换/ })
  fireEvent.click(speed)
  const current = screen.getByRole('menuitem', { current: true })
  expect(current).toHaveFocus()
  fireEvent.keyDown(current, { key: 'ArrowDown' })
  const next = screen.getByRole('menuitem', { name: '1.25×' })
  expect(next).toHaveFocus()
  fireEvent.click(next)
  expect(rate).toHaveBeenCalledWith(1.25)
  expect(speed).toHaveFocus()
  fireEvent.click(quality)
  expect(screen.getByRole('menuitem', { current: true })).toHaveFocus()
  fireEvent.keyDown(document, { key: 'Escape' })
  expect(quality).toHaveFocus()
  fireEvent.click(speed)
  act(() => quality.focus())
  expect(screen.queryByRole('menu')).toBeNull()
  expect(quality).toHaveFocus()
})

it('焦点在末行歌词时暂停跟随，切出后恢复', async () => {
  const view = mount('/now-playing?view=lyrics')
  const first = await screen.findByRole('button', { name: '第一行测试歌词' })
  const last = screen.getByRole('button', { name: '第三行测试歌词' })
  const scroll = view.container.querySelector('.player-lyrics-scroll')
  vi.useFakeTimers()
  act(() => first.focus())
  fireEvent.keyDown(first, { key: 'End' })
  expect(last).toHaveFocus()
  act(() => vi.advanceTimersByTime(3600))
  expect(scroll).toHaveAttribute('data-following', 'false')
  act(() => last.blur())
  expect(scroll).toHaveAttribute('data-following', 'true')
})

it.each([true, false])('歌词搜索区分离线和请求失败，不误报空结果，离线 %s', async (offline) => {
  usePlayer.setState({ track: localFile, queue: [localFile] })
  queryClient.setQueryData(['/local-music/settings'], { enabled: true, autoComplete: false })
  queryClient.setQueryData([localPath + '/lyrics?prefer=words'], { lines: [] })
  queryClient.setQueryData([localPath + '/match?purpose=lyrics'], null)
  if (!offline) {
    queryClient.setQueryData(
      ['/search?q=' + encodeURIComponent(localFile.title) + '&type=track&source=all&page=1'],
      { tracks: [onlineMatch] },
    )
    vi.mocked(fetch).mockImplementation(async (input) =>
      String(input).endsWith('?match=words')
        ? Response.json({ error: { message: '逐字请求中断' } }, { status: 502 })
        : Response.json(String(input).includes('/lyrics') ? { lines: [] } : []),
    )
  }
  try {
    if (offline) onlineManager.setOnline(false)
    mount('/now-playing?view=lyrics')
    fireEvent.click(await screen.findByRole('button', { name: '搜索歌词' }))
    clickButton('手动搜索')
    if (!offline) fireEvent.click(screen.getByRole('button', { name: /新专辑/ }))
    expect(await screen.findByText(offline ? /正在等待联网/ : /逐字请求中断/)).toBeVisible()
    expect(screen.queryByText(/没有找到匹配的歌曲|没有可用歌词/)).toBeNull()
  } finally {
    onlineManager.setOnline(true)
  }
})
