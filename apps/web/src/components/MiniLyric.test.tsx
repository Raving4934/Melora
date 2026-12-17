import { act, cleanup, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import type { LyricLine, Track } from '../lib/types'
import { player, usePlayer } from '../stores/player'
import { MiniLyric } from './MiniLyric'

const track: Track = {
  id: 'fixture:mini-lyric',
  providerId: 'demo',
  title: '测试歌曲',
  artist: '测试歌手',
  album: '测试专辑',
  coverUrl: '',
  duration: 120,
  qualities: [],
  canDownload: false,
}
const line = { time: 0, text: '从山顶看见灯火沿着远方的河流一直延伸到城市的尽头' }
let width: number
let textWidth: number
let frames: Map<number, FrameRequestCallback>
let reduced: boolean

function renderLyric(active: LyricLine = line, nextTime = 6) {
  const view = render(<MiniLyric line={active} nextTime={nextTime} trackId={track.id} />)
  return { ...view, clip: view.container.querySelector<HTMLElement>('.player-mini-lyric')! }
}

function offset(element: HTMLElement) {
  return Number.parseFloat(element.style.getPropertyValue('--mini-lyric-x'))
}

function tick() {
  act(() => {
    const callbacks = [...frames.values()]
    frames.clear()
    callbacks.forEach((callback) => callback(performance.now()))
  })
}

beforeEach(() => {
  usePlayer.setState({ ...usePlayer.getInitialState(), track, duration: track.duration, position: 0.25 })
  width = 100
  textWidth = 300
  reduced = false
  frames = new Map()
  let frameId = 0
  vi.spyOn(document, 'hidden', 'get').mockReturnValue(false)
  vi.stubGlobal('ResizeObserver', undefined)
  vi.stubGlobal('IntersectionObserver', undefined)
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: reduced }))
  vi.stubGlobal('requestAnimationFrame', (callback: FrameRequestCallback) => {
    frames.set(++frameId, callback)
    return frameId
  })
  vi.stubGlobal('cancelAnimationFrame', (id: number) => frames.delete(id))
  vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
    const measured = this.matches('.mini-lyric-line')
      ? textWidth
      : this.matches('.timed-lyric-word')
        ? this.textContent === '长词'
          ? 240
          : 60
        : width
    return new DOMRect(0, 0, measured, 18)
  })
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
  usePlayer.setState(usePlayer.getInitialState(), true)
})

it('长句只平移一份文本，随播放时钟推进并在句尾停住', () => {
  usePlayer.setState({ playing: true })
  const clock = vi.spyOn(player, 'currentPosition').mockReturnValue(0.25)
  const { clip } = renderLyric()
  const text = screen.getByText(line.text)
  expect(clip).toHaveAttribute('data-lyric-overflow')
  expect(offset(clip)).toBe(0)
  tick()
  expect(offset(clip)).toBe(0)
  expect(frames.size).toBe(1)

  clock.mockReturnValue(2.25)
  tick()
  expect(offset(clip)).toBeLessThan(-40)
  expect(clip.querySelector('.mini-lyric-line')).toBe(text)
  expect(screen.getAllByText(line.text)).toHaveLength(1)
  expect(usePlayer.getState().position).toBe(0.25)

  clock.mockReturnValue(5.96)
  tick()
  expect(offset(clip)).toBeCloseTo(-200)
  expect(frames.size).toBe(0)
})

it('暂停保留偏移，拖动和同词换句按各自时间重新显示', () => {
  usePlayer.setState({ playing: true, position: 2.3 })
  const { clip, rerender } = renderLyric()
  const beforePause = offset(clip)
  expect(beforePause).toBeLessThan(0)
  act(() => usePlayer.setState({ playing: false }))
  expect(offset(clip)).toBe(beforePause)
  expect(frames.size).toBe(0)
  tick()
  expect(offset(clip)).toBe(beforePause)

  act(() => player.seek(3.7))
  expect(offset(clip)).toBeLessThan(beforePause)
  act(() => player.seek(2.3))
  expect(offset(clip)).toBe(beforePause)

  act(() => player.seek(6.25))
  rerender(<MiniLyric line={{ ...line, time: 6 }} nextTime={12} trackId={track.id} />)
  expect(offset(clip)).toBe(0)
})

it('逐字歌词使用实际字宽，到演唱末尾停住，即使下一句还有较长间隔', () => {
  const timed = {
    time: 0,
    text: '长词短',
    words: [
      { time: 0, end: 1, text: '长词' },
      { time: 1, end: 2, text: '短' },
    ],
  }
  usePlayer.setState({ position: 0.75 })
  const { clip } = renderLyric(timed, 15)
  expect(offset(clip)).toBeCloseTo(-124)
  act(() => player.seek(2))
  expect(offset(clip)).toBeCloseTo(-200)
  act(() => player.seek(10))
  expect(offset(clip)).toBeCloseTo(-200)
})

it('变宽后短句脱离滚动，变窄后从同一阅读进度恢复', () => {
  usePlayer.setState({ position: 2.5 })
  const { clip } = renderLyric()
  const beforeResize = offset(clip)
  width = 330
  act(() => window.dispatchEvent(new Event('resize')))
  expect(clip).not.toHaveAttribute('data-lyric-overflow')
  expect(frames.size).toBe(0)
  width = 100
  act(() => window.dispatchEvent(new Event('resize')))
  expect(clip).toHaveAttribute('data-lyric-overflow')
  expect(offset(clip)).toBe(beforeResize)
})

it('减少动态效果时继续提供完整语义文本，停止合成层和动画帧', () => {
  reduced = true
  usePlayer.setState({ playing: true, position: 2.5 })
  const { clip } = renderLyric()
  expect(clip).toHaveTextContent(line.text)
  expect(clip).not.toHaveAttribute('data-lyric-overflow')
  expect(clip).not.toHaveAttribute('data-lyric-layer')
  expect(frames.size).toBe(0)
})
