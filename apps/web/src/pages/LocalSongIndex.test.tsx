import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { LocalSongIndex } from './LocalSongIndex'

const letters = '0#ABCDEFGHIJKLMNOPQRSTUVWXYZ'
const railTop = 36
const cellSize = 16
const y = (label: string) => railTop + (letters.indexOf(label) + 0.5) * cellSize
const button = (label: string) => screen.getByRole('button', { name: `跳到 ${label} 组` })

function mount(available: string, current = '', height = letters.length * cellSize) {
  const onJump = vi.fn()
  const sections = new Map([...available].map((label) => [label, 0]))
  render(<LocalSongIndex sections={sections} current={current} onJump={onJump} />)
  const nav = screen.getByRole('navigation', { name: '歌曲字母索引' })
  const track = nav.querySelector<HTMLDivElement>('.local-song-index-track')!
  const preview = () => nav.querySelector('.local-song-index-preview')
  vi.spyOn(track, 'getBoundingClientRect').mockReturnValue(new DOMRect(10, railTop, 20, height))
  vi.spyOn(track.firstElementChild!, 'getBoundingClientRect').mockReturnValue(
    new DOMRect(10, railTop, 20, cellSize),
  )
  Object.defineProperties(track, {
    clientHeight: { value: height },
    scrollHeight: { value: letters.length * cellSize },
  })
  return { onJump, nav, track, preview }
}

const pointer = (clientY: number, pointerId = 1) => ({
  clientY,
  pointerId,
  pointerType: 'touch',
  isPrimary: true,
  button: 0,
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.useRealTimers()
})

it('保留数字、符号和全部 26 个字母，当前分组可直接由键盘进入', () => {
  const { nav } = mount('0AZ', 'A')
  expect(
    within(nav)
      .getAllByRole('button')
      .map((item) => item.textContent)
      .join(''),
  ).toBe(letters)
  expect(button('A')).toHaveAttribute('aria-current', 'true')
  expect(button('A')).toHaveAttribute('tabindex', '0')
  expect(button('#')).toHaveAttribute('aria-disabled', 'true')
  expect(button('#')).toHaveAttribute('tabindex', '-1')
})

it('触摸空位只预览，拖过同一分组不重复定位，取消后恢复当前分组', () => {
  const { onJump, track, preview } = mount('AZ', 'A')
  fireEvent.pointerDown(track, pointer(y('#')))
  expect(preview()).toHaveTextContent('#')
  expect(button('#')).toHaveAttribute('aria-current', 'true')
  expect(onJump).not.toHaveBeenCalled()

  fireEvent.pointerMove(track, pointer(y('Z')))
  fireEvent.pointerMove(track, pointer(y('Z') + 2))
  fireEvent.pointerMove(track, pointer(y('A'), 9))
  fireEvent.pointerMove(track, pointer(y('A')))
  expect(onJump.mock.calls).toEqual([['Z'], ['A']])
  fireEvent.pointerCancel(track, pointer(y('A')))
  expect(preview()).toBeNull()
  expect(button('A')).toHaveAttribute('aria-current', 'true')
})

it('点击边界夹在首尾分组，原生点击不会再触发第二次定位', () => {
  const { onJump, track, preview } = mount('0Z')
  fireEvent.pointerDown(track, pointer(railTop - 2))
  expect(preview()).toHaveTextContent('0')
  fireEvent.pointerUp(track, pointer(railTop - 2))
  fireEvent.click(button('0'), { detail: 1 })
  fireEvent.pointerDown(track, pointer(railTop + letters.length * cellSize + 2))
  expect(preview()).toHaveTextContent('Z')
  fireEvent.pointerUp(track, pointer(railTop + letters.length * cellSize + 2))
  expect(preview()).toBeNull()
  expect(onJump.mock.calls).toEqual([['0'], ['Z']])
})

it('短轨在指尖停留于底边时滚动到末尾，放手后清理气泡和滚动', () => {
  vi.useFakeTimers()
  const height = 96
  const { onJump, track, preview } = mount('0Z', '0', height)
  fireEvent.pointerDown(track, pointer(railTop + height - 1))
  act(() => vi.advanceTimersByTime(1_000))
  expect(track.scrollTop).toBeGreaterThan(300)
  expect(onJump).toHaveBeenCalledExactlyOnceWith('Z')
  expect(preview()).toHaveTextContent('Z')
  fireEvent.pointerUp(track, pointer(railTop + height - 1))
  expect(preview()).toBeNull()
  const stop = track.scrollTop
  act(() => vi.advanceTimersByTime(1_000))
  expect(track.scrollTop).toBe(stop)
})

it('键盘支持方向键、首尾与字母直达，可原生激活分组', () => {
  const { onJump, preview } = mount('AZ', 'A')
  act(() => button('A').focus())
  fireEvent.keyDown(button('A'), { key: 'ArrowUp' })
  expect(button('#')).toHaveFocus()
  fireEvent.click(button('#'))
  expect(preview()).toHaveTextContent('#')
  expect(onJump).not.toHaveBeenCalled()
  fireEvent.keyDown(button('#'), { key: 'End' })
  expect(button('Z')).toHaveFocus()
  fireEvent.click(button('Z'))
  expect(onJump).toHaveBeenCalledExactlyOnceWith('Z')
  fireEvent.keyDown(button('Z'), { key: 'Home' })
  expect(button('0')).toHaveFocus()
  fireEvent.keyDown(button('0'), { key: 'a' })
  expect(button('A')).toHaveFocus()
})

it('短轨的键盘焦点只滚动索引，确认前不跳转歌曲列表', () => {
  const height = 96
  const { onJump, track } = mount('0Z', 'Z', height)
  act(() => button('Z').focus())
  expect(track.scrollTop).toBe(letters.length * cellSize - height)
  fireEvent.keyDown(button('Z'), { key: 'Home' })
  expect(button('0')).toHaveFocus()
  expect(track.scrollTop).toBe(0)
  expect(onJump).not.toHaveBeenCalled()
})
