import { useEffect, useState } from 'react'
import { Timer } from 'lucide-react'
import { create } from 'zustand'
import { player } from '../stores/player'
import { currentDataSignal } from '../lib/data-identity'
import { PlayerToolMenu } from './PlayerToolMenu'
import { IconButton } from './UI'

// 定时跟随本标签页的播放器，收起全屏或切歌不重置。
const useDeadline = create<number>(() => 0)
let timeout: number | undefined
let owner: AbortSignal | undefined
function cancelTimer() {
  window.clearTimeout(timeout)
  owner?.removeEventListener('abort', cancelTimer)
  owner = undefined
  useDeadline.setState(0)
}
function schedule(minutes: number) {
  cancelTimer()
  if (!minutes) return
  owner = currentDataSignal()
  owner.addEventListener('abort', cancelTimer, { once: true })
  useDeadline.setState(Date.now() + minutes * 60000)
  timeout = window.setTimeout(() => {
    cancelTimer()
    player.pause()
  }, minutes * 60000)
}
import.meta.hot?.dispose(cancelTimer)
export function SleepTimer() {
  const [open, setOpen] = useState(false)
  const [now, setNow] = useState(Date.now)
  const end = useDeadline()
  useEffect(() => {
    if (!open) return
    const clock = window.setInterval(() => setNow(Date.now()), 1000)
    return () => window.clearInterval(clock)
  }, [open])
  return (
    <div className="player-tool-select-wrapper player-sleep">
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
        <PlayerToolMenu label="定时停止" onClose={() => setOpen(false)}>
          <div className="player-tool-popover-header">
            {end ? '剩余 ' + Math.max(1, Math.ceil((end - now) / 60000)) + ' 分钟' : '定时停止'}
          </div>
          {[15, 30, 45, 60, 90, ...(end ? [0] : [])].map((n) => (
            <button
              key={n}
              type="button"
              className="player-tool-popover-item"
              role="menuitem"
              onClick={() => schedule(n)}
            >
              {n ? n + ' 分钟' : '取消定时'}
            </button>
          ))}
        </PlayerToolMenu>
      )}
    </div>
  )
}
