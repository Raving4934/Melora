import { useWidePlayer } from './useWidePlayer'
import { useEffect, useLayoutEffect, useRef, useState, type PointerEvent, type MouseEvent } from 'react'
import { useSearchParams, useLocation, useNavigate } from 'react-router'

export type PlayerPage = 'info' | 'cover' | 'lyrics'
const pages: PlayerPage[] = ['info', 'cover', 'lyrics']
const splitPages: PlayerPage[] = ['cover', 'info']

export function playerDragAxis(dx: number, dy: number) {
  if (Math.abs(dx) > Math.max(8, Math.abs(dy) * 1.2)) return 'x'
  if (Math.abs(dy) > Math.max(8, Math.abs(dx) * 1.2)) return 'y'
}

function releasePanel(panel: HTMLElement) {
  panel.style.removeProperty('translate')
  panel.removeAttribute('data-drag')
}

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
  function select(next: PlayerPage, animate = true) {
    if (next === page && !queue) return
    strip.current?.toggleAttribute('data-paging', animate)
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
  // 双栏下 cover 和直接进入的 lyrics 都对应右栏歌词。
  const split = wide && !immersive
  const order = split ? splitPages : pages
  const slot = order.indexOf(split && page === 'lyrics' ? 'cover' : page)
  const strip = useRef<HTMLDivElement>(null)
  const settling = useRef<HTMLElement | null>(null)
  function flip(forward: boolean) {
    const next = order[slot + (forward ? 1 : -1)]
    if (!queue && next) select(next, false)
  }
  const drag = useRef<{
    id: number
    x: number
    y: number
    axis?: 'x' | 'y'
    width: number
    origin: number
    sampleX: number
    sampleTime: number
    velocity: number
    scrollable: boolean
    panel: HTMLElement
  } | null>(null)
  const suppress = useRef(false)
  const longPress = useRef<number>(undefined)
  const [appearance, setAppearance] = useState(false)
  // 切换单双栏或进入沉浸模式时直接排好页面，只有主动翻页才启用过渡。
  useLayoutEffect(() => {
    const rail = strip.current
    return () => rail?.removeAttribute('data-paging')
  }, [split, immersive, queue])
  // 等路由提交新的目标页后再移除手指位移，避免先回到原点再翻页。
  useLayoutEffect(() => {
    if (settling.current) releasePanel(settling.current)
    settling.current = null
    return () => resetDrag()
  }, [slot, split, immersive, queue])
  function showAppearance() {
    resetDrag()
    suppress.current = true
    setAppearance(true)
  }
  function down(event: PointerEvent<HTMLElement>) {
    resetDrag()
    suppress.current = false
    const target = event.target as Element
    if (
      !event.isPrimary ||
      event.button !== 0 ||
      target.closest(
        'input,select,.player-deck-controls,.lyric-tools,.player-page-tabs,.player-tool-popover,.immersion-capsule,dialog',
      )
    )
      return
    // 回弹或切换中按下时，手指可能落在页间留白或已禁用的上一页上。
    const panel =
      target.closest<HTMLElement>('.player-slide,.player-queue-page') ??
      (strip.current?.parentElement?.contains(target) ? strip.current : null)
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
      width: 0,
      origin: 0,
      sampleX: event.clientX,
      sampleTime: event.timeStamp,
      velocity: 0,
      scrollable:
        panel === strip.current ||
        !!target.closest(
          '.queue-list,.player-lyrics-scroll,.player-lyrics-plain,.player-info-scroll,.stage-verse',
        ),
    }
  }
  function resetDrag() {
    window.clearTimeout(longPress.current)
    const start = drag.current
    if (start) releasePanel(start.panel)
    drag.current = null
  }

  function move(event: PointerEvent<HTMLElement>) {
    const start = drag.current
    if (!start || start.id !== event.pointerId) return
    const dx = event.clientX - start.x
    const dy = event.clientY - start.y
    if (!start.axis) {
      if (Math.max(Math.abs(dx), Math.abs(dy)) <= 8) return
      window.clearTimeout(longPress.current)
      start.axis = playerDragAxis(dx, dy)
      if (!start.axis) return
      suppress.current = true
      if (start.axis === 'x') {
        const rail = strip.current
        if (queue || !rail?.contains(start.panel)) return
        // 只在锁定方向时测量一次。再次按住正在滑动的页面时从当前帧接手。
        const rect = rail.getBoundingClientRect()
        start.width = rect.width || 320
        start.origin = rect.width
          ? rect.left - rail.parentElement!.getBoundingClientRect().left + slot * rect.width
          : 0
        start.panel = rail
        // 舞台换句会替换歌词按钮，横滑锁定后让稳定的容器接管后续事件。
        if (event.isTrusted && event.type === 'pointermove') rail.setPointerCapture(event.pointerId)
        rail.setAttribute('data-paging', '')
        rail.setAttribute('data-drag', '')
      }
    }
    if (start.axis === 'y') {
      if (immersive || start.scrollable || (queue ? dy : -dy) <= 0) return
      start.panel.setAttribute('data-drag', '')
      start.panel.style.translate = '0 ' + Math.max(-80, Math.min(80, dy * 0.46)) + 'px'
      return
    }
    if (!start.width) return
    const elapsed = event.timeStamp - start.sampleTime
    if (elapsed > 0) {
      start.velocity = (event.clientX - start.sampleX) / elapsed
      if (elapsed > 60) {
        start.sampleTime = event.timeStamp
        start.sampleX = event.clientX
      }
    }
    const distance = start.origin + dx
    const edge = !order[slot + (distance < 0 ? 1 : -1)]
    const offset = edge
      ? distance / (3 + Math.abs(distance) / 56)
      : Math.max(-start.width, Math.min(start.width, distance))
    start.panel.style.translate = offset - slot * start.width + 'px'
  }

  function up(event: PointerEvent<HTMLElement>) {
    const start = drag.current
    if (!start || event.pointerId !== start.id) return
    const dx = event.clientX - start.x,
      dy = event.clientY - start.y
    if (!start.axis) move(event)
    if (Math.max(Math.abs(dx), Math.abs(dy)) >= 12) suppress.current = true
    if (start.width && Math.abs(dx) > Math.abs(dy) * 1.2) {
      const distance = start.origin + dx
      const threshold = Math.min(112, Math.max(44, start.width * 0.18))
      const flick =
        Math.abs(dx) >= 24 && event.timeStamp - start.sampleTime < 100 && Math.abs(start.velocity) >= 0.6
      const next = order[slot + (distance < 0 ? 1 : -1)]
      const advance = flick
        ? Math.sign(start.velocity) === Math.sign(distance)
        : Math.abs(distance) >= threshold
      if (next && advance) {
        settling.current = start.panel
        drag.current = null
        select(next)
        return
      }
    }
    resetDrag()
    if (
      start.axis === 'y' &&
      !immersive &&
      !start.scrollable &&
      Math.abs(dy) > Math.max(58, Math.abs(dx) * 1.25)
    )
      setQueue(dy < 0)
  }
  function cancel(event: PointerEvent<HTMLElement>) {
    const start = drag.current
    if (!start || start.id !== event.pointerId) return
    if (event.type === 'lostpointercapture' && start.width && event.target !== start.panel) return
    resetDrag()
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
    strip,
    slot,
    split,
  }
}
