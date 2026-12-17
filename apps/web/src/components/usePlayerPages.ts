import { useWidePlayer } from './useWidePlayer'
import { useEffect, useRef, useState, type PointerEvent, type MouseEvent } from 'react'
import { useSearchParams, useLocation, useNavigate } from 'react-router'

export type PlayerPage = 'info' | 'cover' | 'lyrics'
export function usePlayerPages() {
  const [params, setParams] = useSearchParams()
  const view = params.get('view')
  const page: PlayerPage = view === 'lyrics' || view === 'info' ? view : 'cover'
  const wide = useWidePlayer()
  const navigate = useNavigate()
  const location = useLocation()
  const queue = params.get('queue') === '1'
  function setQueue(open: boolean) {
    if (open === queue) return
    if (!open && location.state?.fromMini) {
      navigate(-1)
      return
    }
    const updated = new URLSearchParams(params)
    if (open) updated.set('queue', '1')
    else updated.delete('queue')
    setParams(updated, { replace: true })
  }
  const [immersive, setImmersive] = useState(false)
  const [showControls, setShowControls] = useState(false)
  const timer = useRef<number>(undefined)
  function wake() {
    setShowControls(true)
    window.clearTimeout(timer.current)
    timer.current = window.setTimeout(() => setShowControls(false), 3000)
  }
  useEffect(() => {
    setShowControls(false)
    return () => window.clearTimeout(timer.current)
  }, [immersive, page])
  function select(next: PlayerPage) {
    if (next === page && !queue) return
    const updated = new URLSearchParams(params)
    updated.delete('queue')
    if (next === 'cover') updated.delete('view')
    else updated.set('view', next)
    setParams(updated, { replace: true })
  }
  function toggleImmersive() {
    if (!immersive) select('cover')
    setImmersive(!immersive)
  }
  function flip(forward: boolean) {
    if (queue) return
    if (!immersive && wide) {
      select(forward ? 'info' : 'cover')
    } else {
      const order: PlayerPage[] = ['info', 'cover', 'lyrics']
      const next = order[order.indexOf(page) + (forward ? 1 : -1)]
      if (next) select(next)
    }
  }
  const drag = useRef<{
    id: number
    x: number
    y: number
    axis?: 'x' | 'y'
    scrollable: boolean
    panel: HTMLElement
  } | null>(null)
  const suppress = useRef(false)
  const longPress = useRef<number>(undefined)
  const [appearance, setAppearance] = useState(false)
  useEffect(() => () => window.clearTimeout(longPress.current), [])
  function showAppearance() {
    resetDrag()
    suppress.current = true
    setAppearance(true)
  }
  function down(event: PointerEvent<HTMLElement>) {
    suppress.current = false
    resetDrag()
    const target = event.target as Element
    if (
      !event.isPrimary ||
      event.button !== 0 ||
      target.closest(
        'input,select,.player-deck-controls,.lyric-tools,.player-page-tabs,.player-tool-popover,.immersion-capsule,dialog',
      )
    )
      return
    const panel = target.closest<HTMLElement>('.player-art-panel,.player-reading,.player-queue-page')
    if (!panel) return
    if (target.closest('.player-album-button')) longPress.current = window.setTimeout(showAppearance, 520)
    // 歌曲信息中的封面、音质和图标可能异步替换。把指针留在稳定的交互控件或滚动层。
    const owner =
      target.closest<HTMLElement>('a,button,.player-info-scroll,.player-lyrics-scroll,.queue-list') ?? panel
    if (event.isTrusted && owner.isConnected) owner.setPointerCapture(event.pointerId)
    drag.current = {
      panel,
      id: event.pointerId,
      x: event.clientX,
      y: event.clientY,
      scrollable: !!target.closest('.queue-list,.player-lyrics-scroll,.player-info-scroll'),
    }
  }
  function resetDrag() {
    window.clearTimeout(longPress.current)
    const panel = drag.current?.panel
    panel?.style.removeProperty('translate')
    panel?.removeAttribute('data-drag')
    drag.current = null
  }
  function move(event: PointerEvent<HTMLElement>) {
    const start = drag.current
    if (!start || start.id !== event.pointerId) return
    const dx = event.clientX - start.x
    const dy = event.clientY - start.y
    if (Math.max(Math.abs(dx), Math.abs(dy)) <= 8) return
    window.clearTimeout(longPress.current)
    if (!start.axis) {
      if (Math.abs(dx) > Math.abs(dy) * 1.2) start.axis = 'x'
      else if (Math.abs(dy) > Math.abs(dx) * 1.2) start.axis = 'y'
      else return
    }
    const horizontal = start.axis === 'x'
    if (horizontal ? queue : immersive || start.scrollable || (queue ? dy : -dy) <= 0) return
    const panel = start.panel
    if (horizontal && wide && !immersive && panel.matches('.player-art-panel')) return
    const delta = Math.max(-80, Math.min(80, (horizontal ? dx : dy) * 0.46))
    panel.setAttribute('data-drag', '')
    panel.style.translate = horizontal ? delta + 'px' : '0 ' + delta + 'px'
  }
  function up(event: PointerEvent<HTMLElement>) {
    const start = drag.current
    if (!start || event.pointerId !== start.id) return
    resetDrag()
    const dx = event.clientX - start.x,
      dy = event.clientY - start.y
    if (Math.max(Math.abs(dx), Math.abs(dy)) < 12) return
    suppress.current = true
    if (start.axis !== 'y' && Math.abs(dx) > Math.max(36, Math.abs(dy) * 1.2)) flip(dx < 0)
    else if (
      start.axis !== 'x' &&
      !immersive &&
      !start.scrollable &&
      Math.abs(dy) > Math.max(58, Math.abs(dx) * 1.25)
    )
      setQueue(dy < 0)
  }
  function cancel(event: PointerEvent<HTMLElement>) {
    if (drag.current?.id === event.pointerId) resetDrag()
  }
  const gestures = {
    onPointerDown: down,
    onPointerUp: up,
    onPointerMove: move,
    onPointerCancel: cancel,
    onLostPointerCapture: cancel,
    onDragStart: (event: React.DragEvent) => event.preventDefault(),
    onClickCapture: (event: MouseEvent) => {
      if (suppress.current && event.detail > 0) {
        event.stopPropagation()
        event.preventDefault()
      }
      suppress.current = false
    },
  }
  return {
    appearance,
    setAppearance,
    showAppearance,
    page,
    wide,
    queue,
    setQueue,
    immersive,
    toggleImmersive,
    showControls,
    wake,
    select,
    flip,
    gestures,
  }
}
