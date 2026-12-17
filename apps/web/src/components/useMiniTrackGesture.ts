import { useRef, type KeyboardEvent, type MouseEvent, type PointerEvent } from 'react'
import { player } from '../stores/player'

type Drag = {
  id: number
  track: string
  x: number
  y: number
  start: number
  horizontal: boolean
}
const compact = () => window.matchMedia?.('(width < 800px)').matches
const step = (forward: boolean) => (forward ? player.next() : player.previous())

export function useMiniTrackGesture(trackId: string | undefined, open: () => void) {
  const drag = useRef<Drag | null>(null)
  const suppressTap = useRef(false)

  function start(event: PointerEvent<HTMLButtonElement>) {
    if (drag.current) {
      cancel(event.currentTarget)
      return
    }
    suppressTap.current = false
    if (!trackId || !compact() || !event.isPrimary || event.button !== 0) return
    const { pointerId: id, clientX: x, clientY: y, timeStamp: start } = event
    drag.current = { id, track: trackId, x, y, start, horizontal: false }
    if (event.isTrusted) event.currentTarget.setPointerCapture(id)
  }

  function cancel(button: HTMLButtonElement) {
    drag.current = null
    suppressTap.current = true
    button.style.removeProperty('--mini-swipe')
    button.removeAttribute('data-swiping')
  }

  function move(event: PointerEvent<HTMLButtonElement>) {
    const gesture = drag.current
    if (!gesture || gesture.id !== event.pointerId) return
    const dx = event.clientX - gesture.x
    const dy = event.clientY - gesture.y
    if (!gesture.horizontal) {
      if (Math.max(Math.abs(dx), Math.abs(dy)) < 8) return
      if (Math.abs(dx) <= Math.abs(dy)) return cancel(event.currentTarget)
      gesture.horizontal = true
      event.currentTarget.setAttribute('data-swiping', '')
    }
    event.currentTarget.style.setProperty('--mini-swipe', Math.max(-88, Math.min(88, dx)) + 'px')
  }

  function finish(event: PointerEvent<HTMLButtonElement>) {
    const gesture = drag.current
    if (!gesture || gesture.id !== event.pointerId) return
    if (event.type !== 'pointerup' || gesture.track !== trackId || !compact())
      return cancel(event.currentTarget)
    if (!gesture.horizontal) move(event)
    if (!gesture.horizontal) {
      drag.current = null
      return
    }
    cancel(event.currentTarget)
    const dx = event.clientX - gesture.x
    const elapsed = event.timeStamp - gesture.start
    // 与 Android 的 56dp / 600dp/s 一致。短距离抖动不参与快速划动判定。
    if (Math.abs(dx) >= 56 || (Math.abs(dx) >= 24 && elapsed > 0 && Math.abs(dx) / elapsed > 0.6)) {
      step(dx < 0)
    }
  }

  return {
    onPointerDown: start,
    onPointerMove: move,
    onPointerUp: finish,
    onPointerCancel: finish,
    onLostPointerCapture: finish,
    onDragStart: (event: React.DragEvent) => event.preventDefault(),
    onClick(event: MouseEvent<HTMLButtonElement>) {
      if (!suppressTap.current || event.detail === 0) open()
      suppressTap.current = false
    },
    onKeyDown(event: KeyboardEvent<HTMLButtonElement>) {
      if (!trackId || !compact() || event.altKey || event.ctrlKey || event.metaKey || event.repeat) return
      if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
        event.preventDefault()
        step(event.key === 'ArrowRight')
      }
    },
  }
}
