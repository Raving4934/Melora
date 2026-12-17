import { Check, ChevronDown } from 'lucide-react'
import { useId, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import './SettingsChoice.css'

type Choice = { value: string; label: string; badge?: ReactNode; disabled?: boolean }
export function SettingsChoice({
  id,
  label,
  value,
  options,
  onChange,
  feedback,
  inline = false,
  allowReselect = false,
  disabled = false,
  fallback,
}: {
  id: string
  label: string
  value: string
  options: readonly Choice[]
  onChange: (value: string) => void
  feedback?: string
  inline?: boolean
  allowReselect?: boolean
  disabled?: boolean
  fallback?: string
}) {
  const list = useId()
  const trigger = useRef<HTMLButtonElement>(null)
  const menu = useRef<HTMLDivElement>(null)
  const [cursor, setCursor] = useState<number | null>(null)
  const enabled = options.flatMap((option, index) => (option.disabled ? [] : [index]))
  const inactive = disabled || !enabled.length
  const open = cursor !== null && !inactive
  const selectedIndex = options.findIndex((entry) => entry.value === value)
  const current = options[selectedIndex]
  const selected = enabled.includes(selectedIndex) ? selectedIndex : (enabled[0] ?? 0)
  useLayoutEffect(() => {
    if (inactive) setCursor(null)
  }, [inactive])
  const position = cursor !== null && enabled.includes(cursor) ? cursor : selected
  const step = (delta: number) =>
    enabled[(enabled.indexOf(position) + delta + enabled.length) % enabled.length]
  useLayoutEffect(() => {
    if (!open) return
    const button = trigger.current!,
      panel = menu.current!
    const outside = (event: Event) => {
      if (!panel.contains(event.target as Node) && !button.contains(event.target as Node)) setCursor(null)
    }
    // 内联展开会改变抽屉高度。等另一控件收到完整点击再收起，避免指针抬起时落在遮罩上。
    if (inline) {
      document.addEventListener('click', outside)
      return () => document.removeEventListener('click', outside)
    }
    let anchor: DOMRect
    function place() {
      const bounds = (anchor = button.getBoundingClientRect())
      const below = window.innerHeight - bounds.bottom - 14
      const above = bounds.top - 14
      const width = Math.min(
        window.innerWidth - 20,
        Math.max(bounds.width, options.some((item) => item.badge) ? 235 : 174),
      )
      const height = options.length * 44 + 12
      const up = below < height && above > below
      panel.style.width = width + 'px'
      panel.style.maxHeight = Math.max(64, up ? above : below) + 'px'
      panel.style.left = Math.max(10, Math.min(bounds.right - width, window.innerWidth - width - 10)) + 'px'
      panel.style.top =
        Math.max(
          6,
          Math.min(
            up ? bounds.top - 6 - panel.offsetHeight : bounds.bottom + 6,
            window.innerHeight - panel.offsetHeight - 6,
          ),
        ) + 'px'
    }
    function scrolled(event: Event) {
      if (panel.contains(event.target as Node)) return
      const bounds = button.getBoundingClientRect()
      // 移动浏览器可能在点击之后才发出滚入视口的 scroll。菜单按当前坐标展开时继续保留。
      if (bounds.left !== anchor.left || bounds.top !== anchor.top) setCursor(null)
    }
    place()
    window.addEventListener('resize', place)
    document.addEventListener('pointerdown', outside, true)
    document.addEventListener('scroll', scrolled, true)
    return () => {
      window.removeEventListener('resize', place)
      document.removeEventListener('pointerdown', outside, true)
      document.removeEventListener('scroll', scrolled, true)
    }
  }, [open, options, inline])
  useLayoutEffect(() => {
    if (open) menu.current?.children[position]?.scrollIntoView?.({ block: 'nearest' })
  }, [open, position])
  function choose(option: Choice) {
    if (option.disabled) return
    setCursor(null)
    trigger.current?.focus({ preventScroll: true })
    if (allowReselect || option.value !== value) onChange(option.value)
  }
  const choices = open && (
    <div
      ref={menu}
      id={list}
      role="listbox"
      aria-label={label}
      className="settings-choice-menu"
      onMouseDown={(e) => e.preventDefault()}
    >
      {options.map((option, index) => (
        <div
          role="option"
          id={list + '-' + index}
          key={option.value}
          aria-label={option.label}
          aria-selected={value === option.value}
          aria-disabled={option.disabled || undefined}
          data-highlighted={position === index}
          onClick={() => choose(option)}
        >
          {option.badge}
          <span>{option.label}</span>
          {option.value === value && <Check size={16} strokeWidth={2.5} aria-hidden />}
        </div>
      ))}
    </div>
  )
  return (
    <>
      <button
        ref={trigger}
        id={id}
        type="button"
        disabled={inactive}
        className="settings-choice"
        role="combobox"
        aria-label={label}
        aria-describedby={feedback}
        aria-expanded={open}
        aria-controls={open ? list : undefined}
        aria-haspopup="listbox"
        aria-activedescendant={open ? list + '-' + position : undefined}
        onClick={() => setCursor(open ? null : selected)}
        onBlur={inline ? undefined : () => setCursor(null)}
        onKeyDown={(e) => {
          switch (e.key) {
            case 'Tab':
              setCursor(null)
              return
            case 'ArrowDown':
              setCursor(open ? step(1) : selected)
              break
            case 'ArrowUp':
              setCursor(open ? step(-1) : selected)
              break
            case 'Home':
              setCursor(enabled[0] ?? null)
              break
            case 'End':
              setCursor(enabled.at(-1) ?? null)
              break
            case 'Escape':
              if (!open) return
              setCursor(null)
              break
            case 'Enter':
            case ' ':
              if (open) choose(options[position]!)
              else setCursor(selected)
              break
            default:
              return
          }
          e.preventDefault()
        }}
      >
        {current?.badge}
        <span>{current?.label ?? fallback ?? options[0]?.label}</span>
        <ChevronDown size={16} aria-hidden />
      </button>
      {inline ? choices : choices && createPortal(choices, document.body)}
    </>
  )
}
