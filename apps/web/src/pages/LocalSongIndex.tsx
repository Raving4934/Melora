import { useEffect, useRef, useState, type KeyboardEvent, type PointerEvent } from 'react'
import './LocalSongIndex.css'

const labels = [...'0#ABCDEFGHIJKLMNOPQRSTUVWXYZ']
type PressedSlot = { label: string; center: number; size: number }
type Drag = { pointer: number; y: number; label?: string; frame?: number }

function measure(track: HTMLElement) {
  const { top, height } = track.getBoundingClientRect()
  const cell = track.firstElementChild?.getBoundingClientRect().height || height / labels.length
  return { top, height, cell }
}

export function LocalSongIndex({
  sections,
  current,
  onJump,
}: {
  sections: ReadonlyMap<string, unknown>
  current: string
  onJump: (label: string) => void
}) {
  const [preview, setPreview] = useState<PressedSlot>()
  const [focused, setFocused] = useState<string>()
  const drag = useRef<Drag>(undefined)
  const trackRef = useRef<HTMLDivElement>(null)
  const hidePreview = useRef<number>(undefined)
  const tabbable = focused ?? (sections.has(current) ? current : labels.find((label) => sections.has(label)))

  useEffect(
    () => () => {
      window.clearTimeout(hidePreview.current)
      if (drag.current?.frame !== undefined) cancelAnimationFrame(drag.current.frame)
      drag.current = undefined
    },
    [],
  )

  function showSlot(index: number, offset: number, height: number) {
    const size = Math.min(44, height)
    const center = Math.max(size / 2, Math.min(height - size / 2, offset))
    const label = labels[index]!
    setPreview((previous) =>
      previous?.label === label && previous.center === center && previous.size === size
        ? previous
        : { label, center, size },
    )
  }

  function selectSlot(track: HTMLDivElement, gesture: Drag) {
    const { top, height, cell } = measure(track)
    if (!cell || !height) return
    const offset = Math.max(0, Math.min(height - 0.01, gesture.y - top))
    const index = Math.min(labels.length - 1, Math.floor((track.scrollTop + offset) / cell))
    showSlot(index, (index + 0.5) * cell - track.scrollTop, height)
    const label = labels[index]!
    if (gesture.label === label) return
    gesture.label = label
    if (sections.has(label)) onJump(label)
  }

  // 矮窗口只显示部分字母，拖到轨道边缘可继续扫到剩余分组。
  function scrollDrag(track: HTMLDivElement, gesture: Drag) {
    const max = track.scrollHeight - track.clientHeight
    if (max <= 0 || gesture.frame !== undefined) return
    const { top, height } = track.getBoundingClientRect()
    const edge = Math.min(24, height / 4)
    if (!edge) return
    const y = Math.max(0, Math.min(height, gesture.y - top))
    const distance = y < edge ? y - edge : Math.max(0, y - height + edge)
    if (!distance || (distance < 0 ? track.scrollTop <= 0 : track.scrollTop >= max)) return
    gesture.frame = requestAnimationFrame(() => {
      gesture.frame = undefined
      if (drag.current !== gesture) return
      const before = track.scrollTop
      track.scrollTop = Math.max(0, Math.min(max, before + (8 * distance) / edge))
      if (track.scrollTop === before) return
      selectSlot(track, gesture)
      scrollDrag(track, gesture)
    })
  }

  function pointerDown(event: PointerEvent<HTMLDivElement>) {
    if (event.button !== 0 || event.isPrimary === false || drag.current) return
    event.preventDefault()
    window.clearTimeout(hidePreview.current)
    const track = event.currentTarget
    if (event.isTrusted) track.setPointerCapture?.(event.pointerId)
    const gesture = { pointer: event.pointerId, y: event.clientY }
    drag.current = gesture
    selectSlot(track, gesture)
    scrollDrag(track, gesture)
  }

  function pointerMove(event: PointerEvent<HTMLDivElement>) {
    const gesture = drag.current
    if (!gesture || gesture.pointer !== event.pointerId) return
    gesture.y = event.clientY
    // 拖回中间时立即停止已有的边缘滚动帧。
    if (gesture.frame !== undefined) {
      cancelAnimationFrame(gesture.frame)
      gesture.frame = undefined
    }
    selectSlot(event.currentTarget, gesture)
    scrollDrag(event.currentTarget, gesture)
  }

  function stop(event: PointerEvent<HTMLDivElement>) {
    const gesture = drag.current
    if (!gesture || gesture.pointer !== event.pointerId) return
    if (gesture.frame !== undefined) cancelAnimationFrame(gesture.frame)
    drag.current = undefined
    setPreview(undefined)
  }

  function keyDown(event: KeyboardEvent<HTMLButtonElement>, index: number) {
    const track = trackRef.current
    if (!track || event.altKey || event.ctrlKey || event.metaKey) return
    let next: number
    switch (event.key) {
      case 'ArrowDown':
        next = (index + 1) % labels.length
        break
      case 'ArrowUp':
        next = (index + labels.length - 1) % labels.length
        break
      case 'Home':
        next = 0
        break
      case 'End':
        next = labels.length - 1
        break
      default:
        next = labels.indexOf(event.key.toUpperCase())
        if (next < 0) return
    }
    event.preventDefault()
    const button = track.children[next] as HTMLButtonElement
    button.focus({ preventScroll: true })
  }

  function focusSlot(index: number) {
    setFocused(labels[index])
    const track = trackRef.current
    if (!track) return
    const { cell, height } = measure(track)
    const top = index * cell
    if (top < track.scrollTop) track.scrollTop = top
    else if (top + cell > track.scrollTop + height) track.scrollTop = top + cell - height
  }

  function activate(index: number) {
    const track = trackRef.current
    if (!track) return
    const { height, cell } = measure(track)
    if (height) {
      showSlot(index, (index + 0.5) * cell - track.scrollTop, height)
      window.clearTimeout(hidePreview.current)
      hidePreview.current = window.setTimeout(() => setPreview(undefined), 600)
    }
    const label = labels[index]!
    if (sections.has(label)) onJump(label)
  }

  if (!sections.size) return null
  return (
    <nav className="local-song-index" aria-label="歌曲字母索引">
      <div
        ref={trackRef}
        className="local-song-index-track"
        onPointerDown={pointerDown}
        onPointerMove={pointerMove}
        onPointerUp={stop}
        onPointerCancel={stop}
        onLostPointerCapture={stop}
        onBlur={(event) => {
          if (!event.currentTarget.contains(event.relatedTarget)) setFocused(undefined)
        }}
      >
        {labels.map((label, index) => (
          <button
            key={label}
            type="button"
            aria-label={`跳到 ${label} 组`}
            aria-current={(preview?.label ?? current) === label || undefined}
            aria-disabled={!sections.has(label) || undefined}
            tabIndex={label === tabbable ? 0 : -1}
            onFocus={() => focusSlot(index)}
            onKeyDown={(event) => keyDown(event, index)}
            onClick={(event) => {
              // PointerDown 已定位，零点击计数保留键盘和辅助技术的原生激活。
              if (event.detail === 0) activate(index)
            }}
          >
            {label}
          </button>
        ))}
      </div>
      {preview && (
        <span
          aria-hidden="true"
          className="local-song-index-preview"
          style={{
            top: preview.center,
            width: preview.size,
            height: preview.size,
            fontSize: Math.min(24, preview.size * 0.6),
          }}
        >
          {preview.label}
        </span>
      )}
    </nav>
  )
}
