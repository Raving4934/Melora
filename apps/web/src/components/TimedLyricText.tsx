import { trackKey } from '../lib/track-key'
import { memo, useLayoutEffect, useRef } from 'react'
import type { LyricLine, LyricWord } from '../lib/types'
import { player, usePlayer } from '../stores/player'
import './TimedLyricText.css'

export function alignedWords(line: LyricLine) {
  const words = line.words?.length ? line.words : line.simulatedWords
  if (!Array.isArray(words) || !words.length || words.length > 512) return undefined
  let previousTime = 0
  let offset = 0
  for (const word of words) {
    if (
      !word ||
      typeof word.text !== 'string' ||
      !word.text.length ||
      !Number.isFinite(word.time) ||
      word.time < previousTime ||
      !Number.isFinite(word.end) ||
      word.end < word.time ||
      !line.text.startsWith(word.text, offset)
    )
      return undefined
    previousTime = word.time
    offset += word.text.length
  }
  return offset === line.text.length ? words : undefined
}

function lyricTrackId(state: ReturnType<typeof usePlayer.getState>) {
  return state.track && trackKey(state.resolvedTrack ?? state.track)
}

function TimedWords({ text, words, simulated }: { text: string; words: LyricWord[]; simulated: boolean }) {
  const content = useRef<HTMLSpanElement>(null)

  useLayoutEffect(() => {
    const element = content.current
    if (!element) return
    const pieces = Array.from(element.querySelectorAll<HTMLSpanElement>('.timed-lyric-word'))
    const fills = new Int16Array(pieces.length).fill(-1)
    const lastEnd = words.reduce((end, word) => Math.max(end, word.end), 0)
    const trackId = lyricTrackId(usePlayer.getState())
    const motion = window.matchMedia?.('(prefers-reduced-motion: reduce)')
    let visible = true
    let frame: number | undefined
    let disposed = false

    function stopFrame() {
      if (frame !== undefined) cancelAnimationFrame(frame)
      frame = undefined
    }

    function update() {
      const state = usePlayer.getState()
      if (disposed || !visible || document.hidden || lyricTrackId(state) !== trackId) {
        stopFrame()
        return
      }
      const position = player.currentPosition()
      if (!Number.isFinite(position)) {
        stopFrame()
        return
      }
      const reduced = motion?.matches
      for (let i = 0; i < words.length; i++) {
        const { time, end } = words[i]
        const progress =
          reduced || time === end
            ? Number(position >= time)
            : Math.max(0, Math.min(1, (position - time) / (end - time)))
        const fill = Math.round(progress * 1000)
        if (fills[i] !== fill) {
          fills[i] = fill
          pieces[i].style.setProperty('--timed-lyric-fill', `${fill / 10}%`)
          pieces[i].toggleAttribute('data-singing', !simulated && !reduced && progress > 0 && progress < 1)
        }
      }

      // 只有可见的当前句需要逐帧采样，更新色阶不会触发 React 重新渲染。
      if (!state.playing || state.loading || reduced || position >= lastEnd) {
        stopFrame()
      } else if (frame === undefined) {
        frame = requestAnimationFrame(() => {
          frame = undefined
          update()
        })
      }
    }

    const unsubscribe = usePlayer.subscribe((state, previous) => {
      if (
        state.position !== previous.position ||
        state.playing !== previous.playing ||
        state.loading !== previous.loading ||
        lyricTrackId(state) !== lyricTrackId(previous)
      )
        update()
    })
    const observer =
      typeof IntersectionObserver === 'undefined'
        ? undefined
        : new IntersectionObserver(([entry]) => {
            visible = entry.isIntersecting
            update()
          })
    observer?.observe(element)
    motion?.addEventListener?.('change', update)
    document.addEventListener('visibilitychange', update)
    update()

    return () => {
      disposed = true
      stopFrame()
      unsubscribe()
      observer?.disconnect()
      motion?.removeEventListener?.('change', update)
      document.removeEventListener('visibilitychange', update)
    }
  }, [words, simulated])

  return (
    <span dir="auto">
      <span className="sr-only">{text}</span>
      <span aria-hidden="true" ref={content}>
        {words.map((word, index) => (
          <span className="timed-lyric-word" key={`${word.time}-${index}`}>
            {word.text}
          </span>
        ))}
      </span>
    </span>
  )
}

export const TimedLyricText = memo(function TimedLyricText({
  line,
  active,
}: {
  line: LyricLine
  active: boolean
}) {
  const words = active ? alignedWords(line) : undefined
  return words ? (
    <TimedWords text={line.text} words={words} simulated={words === line.simulatedWords} />
  ) : (
    line.text
  )
})
