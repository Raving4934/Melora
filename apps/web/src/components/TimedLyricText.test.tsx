import { act, cleanup, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import type { LyricLine, Track } from '../lib/types'
import { player, usePlayer } from '../stores/player'
import { TimedLyricText } from './TimedLyricText'

const track: Track = {
  id: 'kw:1',
  providerId: 'kw',
  title: '测试曲目',
  artist: '测试歌手',
  album: '',
  duration: 120,
  coverUrl: '',
  qualities: [],
  canDownload: false,
}
const line: LyricLine = {
  time: 10,
  text: '落在 深夜',
  words: [
    { time: 10, end: 11, text: '落在 ' },
    { time: 11.5, end: 12, text: '深夜' },
  ],
}
let position: number
let motion: EventTarget & { matches: boolean }
let frames: Map<number, FrameRequestCallback>

beforeEach(() => {
  usePlayer.setState({ ...usePlayer.getInitialState(), track, playing: true, loading: false })
  position = 10.25
  vi.spyOn(player, 'currentPosition').mockImplementation(() => position)
  vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
  motion = Object.assign(new EventTarget(), { matches: false })
  vi.stubGlobal('matchMedia', () => motion)
  vi.stubGlobal('IntersectionObserver', undefined)
  frames = new Map()
  let id = 0
  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => {
    frames.set(++id, callback)
    return id
  })
  vi.stubGlobal('cancelAnimationFrame', (id: number) => frames.delete(id))
})

afterEach(() => {
  cleanup()
  usePlayer.setState(usePlayer.getInitialState())
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

function fills(container: HTMLElement) {
  return [...container.querySelectorAll<HTMLElement>('.timed-lyric-word')].map((word) =>
    word.style.getPropertyValue('--timed-lyric-fill'),
  )
}

function frameAt(next: number) {
  position = next
  const queued = [...frames.values()]
  frames.clear()
  act(() => queued.forEach((callback) => callback(0)))
}

it('使用媒体时钟推进真实词段并保留单一可访问名称', () => {
  const view = render(
    <button type="button">
      <TimedLyricText line={line} active />
    </button>,
  )
  expect(screen.getByRole('button', { name: line.text })).toBeInTheDocument()
  expect(fills(view.container)).toEqual(['25%', '0%'])
  expect(frames.size).toBe(1)
  frameAt(11.3)
  expect(fills(view.container)).toEqual(['100%', '0%'])
  frameAt(11.75)
  expect(fills(view.container)).toEqual(['100%', '50%'])
  expect(frames.size).toBe(1)
  frameAt(12.1)
  expect(fills(view.container)).toEqual(['100%', '100%'])
  expect(frames.size).toBe(0)
})

it('暂停或缓冲时停止逐帧更新，播放位置仍可立即向前或向后跳转', () => {
  const view = render(<TimedLyricText line={line} active />)
  act(() => usePlayer.setState({ loading: true }))
  expect(frames.size).toBe(0)
  act(() => usePlayer.setState({ loading: false, playing: false }))
  position = 11.75
  act(() => usePlayer.setState({ position }))
  expect(fills(view.container)).toEqual(['100%', '50%'])
  position = 10
  act(() => usePlayer.setState({ position }))
  expect(fills(view.container)).toEqual(['0%', '0%'])
  expect(frames.size).toBe(0)
  act(() => usePlayer.setState({ playing: true }))
  expect(frames.size).toBe(1)
  act(() => usePlayer.setState({ track: { ...track, id: 'kw:2' }, position: 0 }))
  expect(frames.size).toBe(0)
})

it('系统开启减少动态效果后按词更新，取消连续绘制', () => {
  const view = render(<TimedLyricText line={line} active />)
  motion.matches = true
  act(() => motion.dispatchEvent(new Event('change')))
  expect(frames.size).toBe(0)
  expect(fills(view.container)).toEqual(['100%', '0%'])
  position = 11.51
  act(() => usePlayer.setState({ position }))
  expect(fills(view.container)).toEqual(['100%', '100%'])
})

it('没有完整有效逐字数据的歌词及非当前行均保留原文', () => {
  const view = render(<TimedLyricText line={line} active={false} />)
  expect(view.container.textContent).toBe(line.text)
  for (const words of [undefined, [line.words![0]], [{ time: 9, end: 8, text: line.text }]]) {
    view.rerender(<TimedLyricText line={{ ...line, words }} active />)
    expect(view.container.textContent).toBe(line.text)
    expect(fills(view.container)).toHaveLength(0)
    expect(frames.size).toBe(0)
  }
  view.rerender(<TimedLyricText line={line} active />)
  expect(frames.size).toBe(1)
  view.unmount()
  expect(frames.size).toBe(0)
})

it('没有时长的标点到达时间戳时直接着色，其余词仍连续扫色', () => {
  const punctuated = {
    ...line,
    text: line.text + '。',
    words: [...line.words!, { time: 12, end: 12, text: '。' }],
  }
  const view = render(<TimedLyricText line={punctuated} active />)
  frameAt(11.75)
  expect(fills(view.container)).toEqual(['100%', '50%', '0%'])
  frameAt(12)
  expect(fills(view.container)).toEqual(['100%', '100%', '100%'])
})
