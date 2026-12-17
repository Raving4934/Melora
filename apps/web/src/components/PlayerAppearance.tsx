import { useRef, useState, type KeyboardEvent, type PointerEvent } from 'react'
import { coverStyles, setPreference, usePreference, type Preferences } from '../lib/preferences'
import type { Track } from '../lib/types'
import { Cover } from './Cover'
import { Modal } from './UI'
import './PlayerAppearance.css'

type CoverStyle = Preferences['coverStyle']

const styles = Object.keys(coverStyles) as CoverStyle[]
const themes = {
  auto: '跟随全局',
  light: '浅色',
  dark: '深色',
} satisfies Record<Preferences['playerTheme'], string>
const themeModes = Object.keys(themes) as Preferences['playerTheme'][]

interface CoverDrag {
  pointerId: number
  startX: number
  startY: number
  sliding: boolean
}

export function PlayerAppearance({
  track,
  immersive,
  onClose,
  onToggleImmersive,
}: {
  track: Track
  immersive: boolean
  onClose: () => void
  onToggleImmersive: () => void
}) {
  const style = usePreference('coverStyle')
  const theme = usePreference('playerTheme')
  const [focused, setFocused] = useState(style)
  const drag = useRef<CoverDrag | null>(null)
  const suppressClick = useRef(false)
  const instructions = useRef<HTMLParagraphElement>(null)

  function startDrag(event: PointerEvent<HTMLDivElement>) {
    if (!event.isPrimary || event.button !== 0) return
    suppressClick.current = false
    drag.current = {
      pointerId: event.pointerId,
      startX: event.clientX,
      startY: event.clientY,
      sliding: false,
    }
  }

  function moveDrag(event: PointerEvent<HTMLDivElement>) {
    const gesture = drag.current
    if (!gesture || gesture.pointerId !== event.pointerId) return
    if (!gesture.sliding) {
      const x = Math.abs(event.clientX - gesture.startX)
      const y = Math.abs(event.clientY - gesture.startY)
      if (x < 8 || x < y) return
      gesture.sliding = true
      event.currentTarget.setPointerCapture?.(event.pointerId)
    }
    const box = event.currentTarget.getBoundingClientRect()
    if (!box.width) return
    const index = Math.floor(((event.clientX - box.left) / box.width) * styles.length)
    setFocused(styles[Math.min(styles.length - 1, Math.max(0, index))])
  }

  function finishDrag(event: PointerEvent<HTMLDivElement>) {
    const gesture = drag.current
    if (!gesture || gesture.pointerId !== event.pointerId) return
    if (event.type === 'lostpointercapture' && event.target !== event.currentTarget) return
    suppressClick.current = gesture.sliding
    drag.current = null
  }

  function moveFocus(event: KeyboardEvent<HTMLButtonElement>, index: number) {
    const direction = event.key === 'ArrowLeft' ? -1 : event.key === 'ArrowRight' ? 1 : 0
    if (direction === 0) return
    event.preventDefault()
    const buttons = event.currentTarget.parentElement?.querySelectorAll('button')
    buttons?.[(index + direction + styles.length) % styles.length]?.focus()
  }

  return (
    <Modal title="封面类型" className="player-appearance" onClose={onClose} initialFocus={instructions}>
      <div className="player-appearance-layout">
        <div className="player-appearance-styles">
          <p ref={instructions} tabIndex={-1} className="player-appearance-hint">
            滑动聚焦 · 点击应用
          </p>
          <div
            className="player-appearance-cards"
            role="group"
            aria-label="选择封面样式"
            onPointerDown={startDrag}
            onPointerMove={moveDrag}
            onPointerUp={finishDrag}
            onPointerCancel={finishDrag}
            onLostPointerCapture={finishDrag}
            onPointerLeave={(event) => {
              if (!drag.current?.sliding) finishDrag(event)
            }}
            onClickCapture={(event) => {
              if (suppressClick.current && event.detail > 0) {
                event.preventDefault()
                event.stopPropagation()
              }
              suppressClick.current = false
            }}
          >
            {styles.map((value, index) => (
              <button
                key={value}
                type="button"
                className="player-appearance-card"
                aria-label={coverStyles[value]}
                aria-pressed={style === value}
                data-focused={focused === value}
                onFocus={() => setFocused(value)}
                onKeyDown={(event) => moveFocus(event, index)}
                onClick={() => {
                  setPreference('coverStyle', value)
                  onClose()
                }}
              >
                <span
                  className="player-appearance-preview player-album-button"
                  data-cover-style={value}
                  aria-hidden="true"
                >
                  <Cover src={track.coverUrl} className="player-album-cover" loading="eager" />
                </span>
                <span className="player-appearance-card-name">{coverStyles[value]}</span>
                <small>{style === value ? '当前封面' : '点击应用'}</small>
              </button>
            ))}
          </div>
        </div>
        <div className="player-appearance-settings">
          <fieldset className="player-appearance-theme">
            <legend>主题模式</legend>
            <div className="player-appearance-modes">
              {themeModes.map((mode) => (
                <label key={mode}>
                  <input
                    type="radio"
                    name="player-appearance-theme"
                    value={mode}
                    checked={theme === mode}
                    onChange={() => setPreference('playerTheme', mode)}
                  />
                  <span>{themes[mode]}</span>
                </label>
              ))}
            </div>
          </fieldset>
          <div className="player-appearance-actions">
            <button
              type="button"
              onClick={() => {
                onToggleImmersive()
                onClose()
              }}
            >
              {immersive ? '退出沉浸模式' : '进入沉浸模式'}
            </button>
            <button type="button" onClick={onClose}>
              取消
            </button>
          </div>
        </div>
      </div>
    </Modal>
  )
}
