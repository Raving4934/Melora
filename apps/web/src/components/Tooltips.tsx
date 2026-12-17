import { useEffect } from 'react'

// 全页共享一个提示框。挂在当前弹窗或 body 下，避免歌曲行的绘制裁剪和滚动容器遮挡。
export function Tooltips() {
  useEffect(() => {
    const tip = document.createElement('div')
    tip.className = 'app-tooltip'
    tip.id = 'app-tooltip'
    tip.setAttribute('role', 'tooltip')
    let target: HTMLElement | null = null
    let timer: number | undefined

    function hide() {
      window.clearTimeout(timer)
      if (target?.getAttribute('aria-describedby') === tip.id) target.removeAttribute('aria-describedby')
      target = null
      tip.remove()
    }

    function show() {
      if (!target?.isConnected || !target.dataset.tooltip) return hide()
      // 导航是否只显示图标由当前布局决定，避免在这里重复维护断点。
      const label = target.querySelector('.nav-name')
      if (label && getComputedStyle(label).display !== 'none') return hide()
      const rect = target.getBoundingClientRect()
      if (!rect.width || !rect.height) return hide()
      tip.textContent = target.dataset.tooltip
      const host = target.closest('dialog[open]') ?? document.body
      host.appendChild(tip)
      if (
        !target.hasAttribute('aria-describedby') &&
        !target.hasAttribute('aria-description') &&
        target.getAttribute('aria-label') !== tip.textContent &&
        target.textContent !== tip.textContent
      )
        target.setAttribute('aria-describedby', tip.id)

      const { width, height } = tip.getBoundingClientRect()
      const gap = 8
      const rail = target.closest('.main-nav')?.getBoundingClientRect()
      const beside = rail && rail.height > rail.width && rect.right + width + gap * 2 <= window.innerWidth
      const x = beside ? rect.right + gap : rect.left + (rect.width - width) / 2
      const top = rect.top - height - gap
      const y = beside ? rect.top + (rect.height - height) / 2 : top >= gap ? top : rect.bottom + gap
      tip.style.left = Math.max(gap, Math.min(x, window.innerWidth - width - gap)) + 'px'
      tip.style.top = Math.max(gap, Math.min(y, window.innerHeight - height - gap)) + 'px'
    }

    function enter(event: PointerEvent | FocusEvent) {
      const el = event.target
      if (!(el instanceof Element)) return
      if ('pointerType' in event && event.pointerType === 'touch') return
      const next = el.closest<HTMLElement>('[data-tooltip]')
      if (!next || next === target) return
      const keyboard = event.type === 'focusin'
      if (keyboard && !el.matches(':focus-visible')) return
      hide()
      target = next
      if (keyboard) show()
      else timer = window.setTimeout(show, 240)
    }
    function leave(event: PointerEvent | FocusEvent) {
      if (!(event.target instanceof Node) || !target?.contains(event.target)) return
      if (event.relatedTarget instanceof Node && target.contains(event.relatedTarget)) return
      hide()
    }
    const controller = new AbortController()
    const signal = controller.signal
    document.addEventListener('pointerover', enter, { signal })
    document.addEventListener('pointerout', leave, { signal })
    document.addEventListener('focusin', enter, { signal })
    document.addEventListener('focusout', leave, { signal })
    document.addEventListener('pointerdown', hide, { capture: true, signal })
    document.addEventListener('keydown', hide, { signal })
    document.addEventListener('scroll', hide, { capture: true, signal })
    window.addEventListener('resize', hide, { signal })
    window.addEventListener('blur', hide, { signal })
    return () => {
      controller.abort()
      hide()
    }
  }, [])
  return null
}
