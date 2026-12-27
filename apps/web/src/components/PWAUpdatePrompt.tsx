import { useState, useSyncExternalStore } from 'react'
import { applyPWAUpdate, getPWAUpdate, subscribePWAUpdate } from '../lib/pwa'
import { player } from '../stores/player'
import './PWAUpdatePrompt.css'

export function PWAUpdatePrompt() {
  const update = useSyncExternalStore(subscribePWAUpdate, getPWAUpdate)
  const [later, setLater] = useState<typeof update>()
  if (!update.available) return null
  if (later === update && !update.applying) {
    return (
      <button className="pwa-update-chip" onClick={() => setLater(undefined)}>
        有新版本
      </button>
    )
  }
  return (
    <section className="pwa-update" aria-label="页面更新" aria-live="polite">
      <strong>新版本已准备好</strong>
      <p>{update.error ?? '更新页面会暂停播放并保存当前进度，也可以稍后更新。'}</p>
      <div>
        <button disabled={update.applying} onClick={() => setLater(update)}>
          稍后
        </button>
        <button
          className="pwa-update-confirm"
          disabled={update.applying}
          onClick={() => {
            void applyPWAUpdate(() => player.pause())
          }}
        >
          {update.applying ? '正在更新…' : '更新页面'}
        </button>
      </div>
    </section>
  )
}
