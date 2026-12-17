import { useEffect, useRef, useState } from 'react'
import { Timer } from 'lucide-react'
import { create } from 'zustand'
import { player } from '../stores/player'
import { IconButton } from './UI'

// 定时跟随本标签页的播放器，收起全屏或切歌不重置。
const useDeadline = create<number>(() => 0)
let timeout: number | undefined
function schedule(minutes: number) {
  window.clearTimeout(timeout)
  useDeadline.setState(minutes ? Date.now() + minutes * 60000 : 0)
  if (minutes)
    timeout = window.setTimeout(() => {
      useDeadline.setState(0)
      player.pause()
    }, minutes * 60000)
}
export function SleepTimer() {
  const [open, setOpen] = useState(false)
  const [now, setNow] = useState(Date.now)
  const end = useDeadline()
  const root = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (!open) return
    const close = (event: Event) => {
      if (!root.current?.contains(event.target as Node)) setOpen(false)
    }
    const escape = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.stopPropagation()
        setOpen(false)
        root.current?.querySelector('button')?.focus()
      }
    }
    document.addEventListener('pointerdown', close)
    document.addEventListener('focusin', close)
    document.addEventListener('keydown', escape, true)
    const clock = window.setInterval(() => setNow(Date.now()), 1000)
    return () => {
      document.removeEventListener('pointerdown', close)
      document.removeEventListener('focusin', close)
      document.removeEventListener('keydown', escape, true)
      window.clearInterval(clock)
    }
  }, [open])
  return (
    <div ref={root} className="player-tool-select-wrapper player-sleep">
      <IconButton
        label="定时停止"
        aria-pressed={!!end}
        aria-expanded={open}
        aria-haspopup="menu"
        onClick={() => {
          setNow(Date.now())
          setOpen(!open)
        }}
      >
        <Timer />
      </IconButton>
      {open && (
        <div className="player-tool-popover" role="menu" aria-label="定时停止">
          <div className="player-tool-popover-header">
            {end ? '剩余 ' + Math.max(1, Math.ceil((end - now) / 60000)) + ' 分钟' : '定时停止'}
          </div>
          {[15, 30, 45, 60, 90, ...(end ? [0] : [])].map((n) => (
            <button
              key={n}
              type="button"
              className="player-tool-popover-item"
              role="menuitem"
              onClick={() => {
                schedule(n)
                setOpen(false)
                root.current?.querySelector('button')?.focus()
              }}
            >
              {n ? n + ' 分钟' : '取消定时'}
            </button>
          ))}
        </div>
      )}
    </div>
  )
}
