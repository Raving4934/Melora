import { trackKey } from '../lib/track-key'
import { useLayoutEffect, useRef } from 'react'
import type { LyricLine, LyricWord } from '../lib/types'
import { player, usePlayer } from '../stores/player'
import { alignedWords, TimedLyricText } from './TimedLyricText'
import './MiniLyric.css'

function smoothTravel(time: number, span: number, radius: number) {
  if (time <= -radius) return 0
  if (time >= span + radius) return span
  if (radius <= 0) return time
  const ramp = (value: number) =>
    value <= -radius ? 0 : value >= radius ? value : (value + radius) ** 2 / (4 * radius)
  return ramp(time) - ramp(time - span)
}

type WordWidth = Pick<LyricWord, 'time' | 'end'> & { width: number }

function lyricOffset(
  elapsed: number,
  start: number,
  span: number,
  viewport: number,
  distance: number,
  words: WordWidth[],
) {
  if (elapsed <= 0 || distance <= 0) return 0
  if (elapsed >= span) return distance
  if (words.length && words.every((word) => word.end > word.time && word.end <= start + span)) {
    // 按已经唱过的字宽前进，视口尾部保留即将开始的部分。
    const radius = Math.min(0.12, elapsed, span - elapsed)
    const sung = words.reduce((width, word) => {
      const duration = word.end - word.time
      return width + (word.width * smoothTravel(start + elapsed - word.time, duration, radius)) / duration
    }, 0)
    return smoothTravel(sung - viewport * 0.56, distance, viewport * 0.16)
  }
  const head = Math.min(0.32, span * 0.1)
  const tail = Math.min(0.4, span * 0.12)
  const ease = Math.min(0.14, span * 0.08)
  const travel = span - head - tail - 2 * ease
  return (distance * smoothTravel(elapsed - head - ease, travel, ease)) / travel
}

const motionQuery = '(prefers-reduced-motion: reduce), (forced-colors: active), (update: slow)'

export function MiniLyric({
  line,
  nextTime,
  trackId,
}: {
  line: LyricLine
  nextTime?: number
  trackId: string
}) {
  const clip = useRef<HTMLSpanElement>(null)
  const row = useRef<HTMLSpanElement>(null)

  useLayoutEffect(() => {
    const viewport = clip.current
    const text = row.current
    if (!viewport || !text) return
    const motion = window.matchMedia?.(motionQuery)
    let width = 0
    let overflow = 0
    let rtl = false
    let words: WordWidth[] = []
    let visible = true
    let frame: number | undefined

    function stop() {
      if (frame !== undefined) cancelAnimationFrame(frame)
      frame = undefined
    }

    const update = () => {
      const state = usePlayer.getState()
      if (
        motion?.matches ||
        !overflow ||
        !visible ||
        document.hidden ||
        trackKey(state.resolvedTrack ?? state.track) !== trackId
      ) {
        stop()
        return
      }

      const position = player.currentPosition()
      if (!Number.isFinite(position)) return stop()
      const boundary = Math.min(nextTime ?? Infinity, state.duration > line.time ? state.duration : Infinity)
      const lastWordEnd = words.at(-1)?.end
      const end =
        lastWordEnd && lastWordEnd > line.time
          ? Math.min(lastWordEnd, boundary)
          : boundary - line.time >= 10
            ? line.time + 5
            : boundary
      const offset = lyricOffset(position - line.time, line.time, end - line.time, width, overflow, words)
      const edge = Math.min(14, width * 0.25)
      const left = rtl ? overflow - offset : offset
      viewport.style.setProperty('--mini-lyric-x', (rtl ? offset : -offset) + 'px')
      viewport.style.setProperty('--mini-lyric-left', Math.min(edge, left) + 'px')
      viewport.style.setProperty('--mini-lyric-right', Math.min(edge, overflow - left) + 'px')

      if (!state.playing || state.loading || position >= end || offset >= overflow) {
        stop()
      } else if (frame === undefined) {
        frame = requestAnimationFrame(() => {
          frame = undefined
          update()
        })
      }
    }

    const measure = () => {
      width = viewport.getBoundingClientRect().width
      const textWidth = text.getBoundingClientRect().width
      overflow = width > 0 ? Math.max(0, textWidth - width) : 0
      rtl = window.getComputedStyle(text.querySelector('[dir="auto"]') || text).direction === 'rtl'
      // 幅度只取逐字渲染器已确认的文本，并在字体或容器尺寸变化时更新。
      const parts = text.querySelectorAll('.timed-lyric-word')
      const timed = alignedWords(line)
      words =
        timed && parts.length === timed.length
          ? timed.map((word, index) => ({
              time: word.time,
              end: word.end,
              width: parts[index].getBoundingClientRect().width,
            }))
          : []
      viewport.toggleAttribute('data-lyric-rtl', rtl)
      viewport.toggleAttribute('data-lyric-overflow', overflow > 0 && !motion?.matches)
      viewport.toggleAttribute('data-lyric-layer', overflow > 0 && textWidth <= 4096 && !motion?.matches)
      update()
    }

    const resize = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(measure)
    resize?.observe(viewport)
    resize?.observe(text)
    if (!resize) window.addEventListener('resize', measure)
    const intersection =
      typeof IntersectionObserver === 'undefined'
        ? null
        : new IntersectionObserver(([entry]) => {
            visible = entry.isIntersecting
            update()
          })
    intersection?.observe(viewport)
    const unsubscribe = usePlayer.subscribe((state, previous) => {
      if (
        state.position !== previous.position ||
        state.duration !== previous.duration ||
        state.playing !== previous.playing ||
        state.loading !== previous.loading ||
        state.resolvedTrack !== previous.resolvedTrack ||
        state.track !== previous.track
      )
        update()
    })
    motion?.addEventListener?.('change', measure)
    document.addEventListener('visibilitychange', update)
    measure()

    return () => {
      stop()
      resize?.disconnect()
      if (!resize) window.removeEventListener('resize', measure)
      intersection?.disconnect()
      unsubscribe()
      motion?.removeEventListener?.('change', measure)
      document.removeEventListener('visibilitychange', update)
    }
  }, [line, nextTime, trackId])

  return (
    <span className="player-mini-lyric" ref={clip}>
      <span className="mini-lyric-line" ref={row} dir="auto">
        <TimedLyricText line={line} active />
      </span>
    </span>
  )
}
