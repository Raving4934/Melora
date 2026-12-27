import { useLayoutEffect, useRef, type RefObject } from 'react'

const systemBackEdge = 20
const touchSlop = 8
const fallbackDrawerWidth = 208
const flingSpeed = 500
const openFraction = 0.4
const velocityWindowMs = 100

const swipeSurfaces = 'header.app-header, main.main-content, button.drawer-dismiss'
const excludedTargets = [
  'dialog',
  '[role="dialog"]',
  '[role="alertdialog"]',
  '[aria-modal="true"]',
  '[popover]',
  'form',
  'input',
  'textarea',
  'select',
  'label',
  '[contenteditable]:not([contenteditable="false"])',
  '[role="slider"]',
  '.local-song-index',
  '.mini-player',
  '.now-playing-page',
].join(', ')

type Sample = { x: number; time: number }
type Position = { offset: number; width: number }
type Gesture = {
  pointerId: number
  startX: number
  startY: number
  samples: Sample[]
  position?: Position
  dragging: boolean
}

function isSwipeTarget(track: HTMLElement, target: EventTarget | null) {
  if (!(target instanceof Element) || target.closest(excludedTargets)) return false
  if (target !== track && target.closest(swipeSurfaces)?.parentElement !== track) return false

  for (let node: Element | null = target; node && node !== track; node = node.parentElement) {
    if (node.scrollWidth <= node.clientWidth) continue
    const { overflowX } = getComputedStyle(node)
    if (overflowX === 'auto' || overflowX === 'scroll') return false
  }
  return true
}

function clamp(offset: number, width: number) {
  return Math.max(0, Math.min(width, offset))
}

function translate(x: number) {
  return `translate3d(${x}px, 0, 0)`
}

// Android 的临界阻尼弹簧（stiffness = 1500）。只在松手时采样，交给浏览器合成。
function drawerSpring(track: HTMLElement, from: number, to: number, velocity: number) {
  const distance = from - to
  if (
    Math.abs(distance) < 0.25 ||
    !track.animate ||
    window.matchMedia?.('(prefers-reduced-motion: reduce)').matches
  )
    return
  const omega = Math.sqrt(1500)
  const frames = [translate(from)]
  for (let i = 1; i < 40; i++) {
    const t = i / 120
    const remaining = (distance + (velocity + omega * distance) * t) * Math.exp(-omega * t)
    if (Math.abs(remaining) < 0.25 || remaining * distance <= 0) break
    frames.push(translate(to + remaining))
  }
  frames.push(translate(to))
  return track.animate({ transform: frames }, ((frames.length - 1) * 1000) / 120)
}

function releaseVelocity(samples: Sample[], event: PointerEvent) {
  const sample = samples.find(({ time }) => event.timeStamp - time <= velocityWindowMs)
  if (!sample || sample.time >= event.timeStamp) return 0
  return ((event.clientX - sample.x) * 1000) / (event.timeStamp - sample.time)
}

export function useDrawerSwipe(
  shell: RefObject<HTMLDivElement | null>,
  enabled: boolean,
  open: boolean,
  onChange: (next: boolean) => void,
) {
  const change = useRef(onChange)
  const sync = useRef<((next: boolean) => void) | null>(null)
  useLayoutEffect(() => {
    change.current = onChange
    sync.current?.(open)
  }, [open, onChange])

  useLayoutEffect(() => {
    const element = shell.current
    if (!enabled || !element) return
    const track = element.querySelector<HTMLElement>(':scope > .drawer-track')
    const header = track?.querySelector(':scope > .app-header')
    if (!track || !header) return

    const document = element.ownerDocument
    let expanded = element.dataset.drawerOpen === 'true'
    let gesture: Gesture | null = null
    let dragClick: { pointerId: number; until: number } | null = null
    let animation: Animation | undefined

    const measure = (): Position => {
      const width = header.getBoundingClientRect().width
      if (!width) return { width: fallbackDrawerWidth, offset: expanded ? fallbackDrawerWidth : 0 }
      const offset = track.getBoundingClientRect().left - element.getBoundingClientRect().left
      return { width, offset: clamp(offset, width) }
    }

    const stop = () => {
      animation?.cancel()
      animation = undefined
      delete element.dataset.settling
    }
    const settle = ({ offset, width }: Position, next: boolean, velocity = 0) => {
      stop()
      track.style.removeProperty('transform')
      const spring = drawerSpring(track, offset, next ? width : 0, velocity)
      if (!spring) return
      animation = spring
      element.dataset.settling = ''
      const done = () => {
        if (animation === spring) {
          animation = undefined
          delete element.dataset.settling
        }
      }
      void spring.finished.then(done, done)
    }

    // 仅在抽屉接管横拖后取消原生滑动，避免移动浏览器把下次点按用来停止惯性滚动。
    const preventNativeSwipe = (event: TouchEvent) => {
      if (gesture?.dragging && event.cancelable && event.touches.length === 1) event.preventDefault()
    }

    const reset = () => {
      const previous = gesture
      gesture = null
      track.removeEventListener('touchmove', preventNativeSwipe, true)
      if (!previous?.dragging) return
      dragClick = { pointerId: previous.pointerId, until: performance.now() + 400 }
      element.removeAttribute('data-dragging')
      if (element.hasPointerCapture?.(previous.pointerId)) {
        element.releasePointerCapture(previous.pointerId)
      }
    }

    const abort = () => {
      if (gesture?.position) settle(gesture.position, expanded)
      reset()
    }

    // 点击菜单、系统返回也从当前画面起步。滑动已经启动了动画，历史提交时不重播。
    sync.current = (next) => {
      if (next === expanded) return
      const previous = expanded
      expanded = next
      if (element.hasAttribute('data-drawer-target')) {
        delete element.dataset.drawerTarget
        return
      }
      const width = header.getBoundingClientRect().width || fallbackDrawerWidth
      const position = gesture?.position ?? (animation ? measure() : { width, offset: previous ? width : 0 })
      reset()
      if (!document.documentElement.hasAttribute('data-pointer-input')) {
        stop()
        track.style.removeProperty('transform')
        return
      }
      settle(position, next)
    }

    const start = (event: PointerEvent) => {
      if (event.isPrimary) dragClick = null
      if (event.pointerType !== 'touch') return
      if (gesture) {
        if (gesture.pointerId !== event.pointerId) abort()
        return
      }
      if (
        !event.isPrimary ||
        event.button !== 0 ||
        event.clientX < systemBackEdge ||
        element.hasAttribute('data-drawer-target') ||
        !isSwipeTarget(track, event.target)
      )
        return

      gesture = {
        pointerId: event.pointerId,
        startX: event.clientX,
        startY: event.clientY,
        samples: [{ x: event.clientX, time: event.timeStamp }],
        dragging: false,
      }
      track.addEventListener('touchmove', preventNativeSwipe, { capture: true, passive: false })
      if (animation) {
        gesture.position = measure()
        stop()
        track.style.transform = translate(gesture.position.offset)
      }
    }

    const move = (event: PointerEvent) => {
      if (!gesture || gesture.pointerId !== event.pointerId) return
      const { samples } = gesture
      const lastX = samples[samples.length - 1].x
      samples.push({ x: event.clientX, time: event.timeStamp })
      while (event.timeStamp - samples[0].time > velocityWindowMs) samples.shift()

      if (!gesture.dragging) {
        const dx = event.clientX - gesture.startX
        const dy = event.clientY - gesture.startY
        // 按住动画只冻结位置，达到正常拖动距离后再接管，避免吞掉导航点按。
        if (Math.max(Math.abs(dx), Math.abs(dy)) < touchSlop) return
        if (Math.abs(dx) <= Math.abs(dy)) {
          abort()
          return
        }

        const { width, offset } = gesture.position ?? measure()
        const moved = clamp(offset + dx, width)
        if (moved === offset) {
          abort()
          return
        }
        gesture.position = { width, offset: moved }
        gesture.dragging = true
        element.setAttribute('data-dragging', '')
        if (event.isTrusted) element.setPointerCapture?.(event.pointerId)
      } else if (gesture.position) {
        // 到达边界后丢弃越界位移，反向一像素也能立即跟手。
        const position = gesture.position
        position.offset = clamp(position.offset + event.clientX - lastX, position.width)
      }
      if (gesture.position) track.style.transform = translate(gesture.position.offset)
    }

    const finish = (event: PointerEvent) => {
      if (!gesture || gesture.pointerId !== event.pointerId) return
      const { position, samples, dragging } = gesture
      if (!position || !dragging) {
        abort()
        return
      }
      const velocity = releaseVelocity(samples, event)
      position.offset = clamp(position.offset + event.clientX - samples[samples.length - 1].x, position.width)
      const next =
        Math.abs(velocity) > flingSpeed ? velocity > 0 : position.offset > position.width * openFraction
      // 历史回退异步提交，先锁定松手终点，避免一帧动画朝旧状态回弹。
      if (next !== expanded) element.dataset.drawerTarget = next ? 'open' : 'closed'
      reset()
      settle(position, next, velocity)
      if (next !== expanded) change.current(next)
    }

    const cancel = (event: PointerEvent) => {
      if (event.pointerId !== gesture?.pointerId) return
      if (event.type === 'lostpointercapture' && event.target !== element) return
      abort()
    }

    const suppressClick = (event: MouseEvent) => {
      const suppressed = dragClick
      if (
        !suppressed ||
        performance.now() > suppressed.until ||
        event.detail === 0 ||
        !element.contains(event.target as Node | null)
      )
        return
      const pointer = event as PointerEvent
      if (
        pointer.pointerType &&
        (pointer.pointerType !== 'touch' || pointer.pointerId !== suppressed.pointerId)
      ) {
        return
      }
      dragClick = null
      event.preventDefault()
      event.stopPropagation()
    }

    document.addEventListener('pointerdown', start, true)
    document.addEventListener('pointermove', move, { capture: true, passive: true })
    document.addEventListener('pointerup', finish, true)
    document.addEventListener('pointercancel', cancel, true)
    document.addEventListener('lostpointercapture', cancel, true)
    document.addEventListener('click', suppressClick, true)
    document.defaultView?.addEventListener('blur', abort)
    return () => {
      sync.current = null
      reset()
      stop()
      track.style.removeProperty('transform')
      delete element.dataset.drawerTarget
      document.removeEventListener('pointerdown', start, true)
      document.removeEventListener('pointermove', move, true)
      document.removeEventListener('pointerup', finish, true)
      document.removeEventListener('pointercancel', cancel, true)
      document.removeEventListener('lostpointercapture', cancel, true)
      document.removeEventListener('click', suppressClick, true)
      document.defaultView?.removeEventListener('blur', abort)
    }
  }, [enabled, shell])
}
