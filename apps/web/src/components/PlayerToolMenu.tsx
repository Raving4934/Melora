import { useLayoutEffect, useRef, type ReactNode } from 'react'

/** 倍速、音质和定时菜单共用焦点规则。触发按钮与菜单在同一个工具容器内。 */
export function PlayerToolMenu({
  label,
  className = '',
  children,
  onClose,
}: {
  label: string
  className?: string
  children: ReactNode
  onClose: () => void
}) {
  const root = useRef<HTMLDivElement>(null)
  const close = useRef(onClose)
  close.current = onClose
  function dismiss() {
    root.current?.parentElement
      ?.querySelector<HTMLButtonElement>('button[aria-haspopup="menu"]')
      ?.focus({ preventScroll: true })
    close.current()
  }
  useLayoutEffect(() => {
    const menu = root.current!
    const selected =
      menu.querySelector<HTMLButtonElement>('[aria-current="true"]') ?? menu.querySelector('button')
    selected?.focus()
    const outside = (event: Event) => {
      if (!menu.parentElement?.contains(event.target as Node)) close.current()
    }
    const key = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault()
        event.stopPropagation()
        dismiss()
        return
      }
      if (!menu.contains(document.activeElement)) return
      const items = Array.from(menu.querySelectorAll<HTMLButtonElement>('button:not(:disabled)'))
      const current = items.indexOf(document.activeElement as HTMLButtonElement)
      const target = { ArrowUp: current - 1, ArrowDown: current + 1, Home: 0, End: items.length - 1 }[
        event.key
      ]
      if (target === undefined) return
      event.preventDefault()
      items[(target + items.length) % items.length]?.focus()
    }
    document.addEventListener('pointerdown', outside)
    document.addEventListener('focusin', outside)
    document.addEventListener('keydown', key, true)
    return () => {
      document.removeEventListener('pointerdown', outside)
      document.removeEventListener('focusin', outside)
      document.removeEventListener('keydown', key, true)
    }
  }, [])
  return (
    <div
      ref={root}
      className={('player-tool-popover ' + className).trim()}
      role="menu"
      aria-label={label}
      onClick={(event) => {
        if ((event.target as Element).closest('[role="menuitem"]')) dismiss()
      }}
    >
      {children}
    </div>
  )
}
