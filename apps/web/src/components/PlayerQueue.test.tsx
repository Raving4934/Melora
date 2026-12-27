import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import type { Track } from '../lib/types'
import { player, usePlayer } from '../stores/player'
import { PlayerQueue } from './PlayerQueue'

const first: Track = {
  id: 'queue:1',
  providerId: 'local',
  title: '远处的风',
  artist: '演出者',
  album: '唱片名',
  coverUrl: '/covers/coast.svg',
  duration: 131,
  qualities: [],
  canDownload: false,
}
const second = { ...first, id: 'queue:2', title: '海边的月' }
const third = { ...first, id: 'queue:3', title: '最后一首' }
const dialogMethods = ['showModal', 'close'] as const
const originalMethods = dialogMethods.map((method) =>
  Object.getOwnPropertyDescriptor(HTMLDialogElement.prototype, method),
)

beforeEach(() => {
  usePlayer.setState({ ...usePlayer.getInitialState(), track: second, queue: [first, second, third] })
  dialogMethods.forEach((method) => {
    Object.defineProperty(HTMLDialogElement.prototype, method, {
      configurable: true,
      value(this: HTMLDialogElement) {
        this.open = method === 'showModal'
      },
    })
  })
})
afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  usePlayer.setState(usePlayer.getInitialState(), true)
  dialogMethods.forEach((method, index) => {
    const original = originalMethods[index]
    if (original) Object.defineProperty(HTMLDialogElement.prototype, method, original)
    else Reflect.deleteProperty(HTMLDialogElement.prototype, method)
  })
})

it('大队列打开时定位当前页，按页访问其余歌曲并保留完整队列', () => {
  const all = Array.from({ length: 600 }, (_, index) => ({
    ...first,
    id: 'queue:' + (index + 1),
    title: '歌曲 ' + (index + 1),
  }))
  usePlayer.setState({ queue: all, track: all[580] })
  const play = vi.spyOn(player, 'play').mockResolvedValue()
  render(<PlayerQueue onClose={vi.fn()} />)
  const list = within(screen.getByRole('list', { name: '待播列表' }))
  expect(list.getAllByRole('listitem')).toHaveLength(100)
  expect(list.getByRole('button', { name: /歌曲 581.*当前/ })).toHaveAttribute('aria-current', 'true')
  fireEvent.change(screen.getByRole('combobox', { name: '跳转页码' }), { target: { value: '0' } })
  fireEvent.click(list.getByRole('button', { name: '歌曲 1 · 演出者' }))
  expect(play).toHaveBeenCalledWith(all[0], undefined, { preserveCollection: true })
  expect(usePlayer.getState().queue).toEqual(all)
})

it('展示安卓式队列层次和无障碍当前状态', () => {
  const close = vi.fn()
  render(<PlayerQueue onClose={close} />)
  const queue = within(screen.getByRole('region', { name: '播放队列' }))
  const trackCard = queue.getByRole('group', { name: '当前播放' })
  expect(trackCard).toHaveTextContent('海边的月')
  expect(trackCard).toHaveTextContent('演出者 · 唱片名')
  expect(queue.getByText('2 / 3')).toBeInTheDocument()
  const list = within(queue.getByRole('list', { name: '待播列表' }))
  const track = list.getByRole('button', { name: /海边的月.*当前/ })
  expect(track).toHaveAttribute('aria-current', 'true')
  expect(track.querySelector('.track-equalizer')).toBeInTheDocument()
  expect(track.closest('li')).toHaveAttribute('data-playing', 'false')
  act(() => usePlayer.setState({ playing: true }))
  expect(track.closest('li')).toHaveAttribute('data-playing', 'true')
  expect(list.queryByRole('img')).toBeNull()
  const back = queue.getByRole('button', { name: '收起播放队列' })
  expect(back).toHaveFocus()
  fireEvent.click(back)
  expect(close).toHaveBeenCalledOnce()
})

it('点击曲目保留原队列语境，当前曲目切换播放，减号只移除其他曲目', () => {
  const play = vi.spyOn(player, 'play').mockResolvedValue(undefined)
  const toggle = vi.spyOn(player, 'toggle').mockImplementation(() => {})
  render(<PlayerQueue onClose={vi.fn()} />)
  fireEvent.click(screen.getByRole('button', { name: /最后一首.*演出者/ }))
  expect(play).toHaveBeenCalledWith(third, undefined, { preserveCollection: true })
  fireEvent.click(screen.getByRole('button', { name: /海边的月.*当前/ }))
  expect(toggle).toHaveBeenCalledOnce()
  expect(screen.getByRole('button', { name: '移出队列 海边的月' })).toBeDisabled()
  fireEvent.click(screen.getByRole('button', { name: '移出队列 远处的风' }))
  expect(usePlayer.getState().queue).toEqual([second, third])
  expect(screen.getByText('1 / 2')).toBeInTheDocument()
})

it('清除待播可以取消，确认后保留当前，底部胶囊切换真实播放模式', () => {
  render(<PlayerQueue onClose={vi.fn()} />)
  const trigger = screen.getByRole('button', { name: '清空待播' })
  fireEvent.click(trigger)
  let dialog = within(screen.getByRole('dialog', { name: '清空播放队列' }))
  expect(dialog.getByRole('button', { name: '取消' })).toHaveFocus()
  fireEvent.click(dialog.getByRole('button', { name: '取消' }))
  expect(usePlayer.getState().queue).toEqual([first, second, third])
  fireEvent.click(trigger)
  dialog = within(screen.getByRole('dialog', { name: '清空播放队列' }))
  fireEvent.click(dialog.getByRole('button', { name: '确认清空待播' }))
  expect(usePlayer.getState().queue).toEqual([second])
  expect(trigger).toBeDisabled()
  fireEvent.click(screen.getByRole('button', { name: '列表循环模式' }))
  expect(usePlayer.getState().mode).toBe('single')
  expect(screen.getByRole('button', { name: '单曲循环模式' })).toBeInTheDocument()
})

it('空队列保留返回和模式入口，清除按钮禁用', () => {
  usePlayer.setState({ track: null, queue: [] })
  render(<PlayerQueue onClose={vi.fn()} />)
  expect(screen.getByRole('status')).toHaveTextContent('播放队列为空')
  expect(screen.getByText('0 / 0')).toBeInTheDocument()
  expect(screen.getByRole('button', { name: '清空待播' })).toBeDisabled()
  expect(screen.getByRole('button', { name: '收起播放队列' })).toBeInTheDocument()
  expect(screen.getByRole('button', { name: '列表循环模式' })).toBeInTheDocument()
})

it('只有当前剧集时仍可停止加载后续剧集', () => {
  usePlayer.setState({ queue: [second], bookQueue: 'window', collectionId: 'book:queue' })
  render(<PlayerQueue onClose={vi.fn()} />)
  fireEvent.click(screen.getByRole('button', { name: '清空待播' }))
  const dialog = within(screen.getByRole('dialog', { name: '清空播放队列' }))
  expect(dialog.getByText(/停止加载后续剧集/)).toBeInTheDocument()
  fireEvent.click(dialog.getByRole('button', { name: '确认清空待播' }))
  expect(usePlayer.getState().queue).toEqual([second])
  expect(usePlayer.getState().bookQueue).toBeNull()
})

it('初次打开定位当前曲目，用户滚动浏览后切歌不抢位置', () => {
  vi.spyOn(Element.prototype, 'scrollHeight', 'get').mockReturnValue(500)
  vi.spyOn(Element.prototype, 'clientHeight', 'get').mockReturnValue(200)
  vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (this: Element) {
    return new DOMRect(0, this.matches('.queue-track') ? 95 : 15, 260, 56)
  })
  render(<PlayerQueue onClose={vi.fn()} />)
  const queue = screen.getByRole('list', { name: '待播列表' })
  expect(queue.scrollTop).toBe(80)
  fireEvent.wheel(queue, { deltaY: 120 })
  queue.scrollTop = 55
  act(() => usePlayer.setState({ track: third }))
  expect(queue.scrollTop).toBe(55)
  expect(screen.getByRole('button', { name: /最后一首.*当前/ })).toHaveAttribute('aria-current', 'true')
})

it('右栏沿用同一队列，调整布局后保留选择、焦点和滚动节点', () => {
  const close = vi.fn()
  const { rerender } = render(<PlayerQueue onClose={close} />)
  const region = screen.getByRole('region', { name: '播放队列' })
  const list = within(region).getByRole('list', { name: '待播列表' })
  const back = within(region).getByRole('button', { name: '收起播放队列' })
  expect(back).toHaveFocus()
  rerender(<PlayerQueue onClose={close} besideTransport />)
  expect(region).toHaveAttribute('data-beside-transport', 'true')
  expect(screen.getByRole('list', { name: '待播列表' })).toBe(list)
  expect(screen.getByRole('button', { name: '收起播放队列' })).toBe(back)
  expect(back).toHaveFocus()
  expect(within(list).getByRole('button', { name: /海边的月.*当前/ })).toHaveAttribute('aria-current', 'true')
  fireEvent.click(back)
  expect(close).toHaveBeenCalledOnce()
})

it('队列翻到末页后焦点交给页码，取消清空时交还原按钮', () => {
  const queue = Array.from({ length: 101 }, (_, i) => ({ ...first, id: 'test:' + i }))
  usePlayer.setState({ queue, track: queue[5] })
  render(<PlayerQueue onClose={vi.fn()} />)
  const next = screen.getByRole('button', { name: '下一页' })
  next.focus()
  fireEvent.click(next)
  expect(next).toBeDisabled()
  expect(screen.getByRole('combobox', { name: '跳转页码' })).toHaveFocus()
  const clear = screen.getByRole('button', { name: '清空待播' })
  clear.focus()
  fireEvent.click(clear)
  const cancel = screen.getByRole('button', { name: '取消' })
  expect(cancel).toHaveFocus()
  fireEvent.click(cancel)
  expect(clear).toHaveFocus()
})
