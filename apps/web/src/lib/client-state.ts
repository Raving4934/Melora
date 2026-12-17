import { api } from './api'
import { currentDataSignal } from './data-identity'
import { getPreferences, applyPreferences, listenPreferenceEdits, type Preferences } from './preferences'
import { getLyricFontPreference, setLyricFont, subscribeLyricFont, type LyricFontSize } from './lyric-font'
import {
  cacheSharedSession,
  listenSessionEdits,
  queueSnapshot,
  readPlayerSession,
  sharedPlayback,
  type PlaybackSnapshot,
  type QueueSnapshot,
} from './player-session'
import { notify } from '../stores/ui'

type SharedPreferences = Partial<Preferences> & { lyricFont?: LyricFontSize }
type Snapshot = {
  preferences?: SharedPreferences
  queue?: QueueSnapshot
  playback?: PlaybackSnapshot
  queueKey?: string
}

function newKey() {
  return Array.from(crypto.getRandomValues(new Uint8Array(16)), (n) => n.toString(16).padStart(2, '0')).join(
    '',
  )
}

// 认证完成后只在进入资料库时恢复，避免其他设备切歌打断正在进行的播放。
export function startClientState(
  generation: string,
  ready: (restored: boolean) => void,
  keepPlayback = false,
) {
  const owner = currentDataSignal()
  const controller = new AbortController()
  const signal = controller.signal
  const stop = () => controller.abort()
  owner.addEventListener('abort', stop, { once: true })
  let unsubscribe: (() => void) | undefined
  let queueKey = ''
  let pending: Snapshot = {}
  let migration: Snapshot | undefined
  let writing = false
  let warned = false
  const warn = () => {
    if (!warned && !signal.aborted) notify('暂时无法同步播放设置和队列，已保留本机状态。', 'error')
    warned = true
  }
  // 串行合并快速修改，防止异步响应乱序。失败后保留未提交的字段，联网或下次修改时重试。
  async function flush() {
    if (writing || signal.aborted) return
    writing = true
    try {
      if (migration) {
        try {
          await api('/client-state', {
            method: 'PATCH',
            body: JSON.stringify({ generation, seed: true, ...migration }),
            signal,
          })
          migration = undefined
        } catch {
          warn()
          return
        }
      }
      while (Object.keys(pending).length && !signal.aborted) {
        const patch = pending
        pending = {}
        try {
          const body = JSON.stringify({ generation, ...patch })
          await api('/client-state', { method: 'PATCH', signal, body, keepalive: body.length < 16000 })
          warned = false
        } catch {
          pending = { ...patch, ...pending, preferences: { ...patch.preferences, ...pending.preferences } }
          warn()
          break
        }
      }
    } finally {
      writing = false
    }
  }
  function editPreferences(patch: SharedPreferences) {
    pending.preferences = { ...pending.preferences, ...patch }
    void flush()
  }
  async function init() {
    let restored = false
    try {
      const saved = await api<Snapshot>('/client-state', { signal, timeoutMs: 4000 })
      if (signal.aborted) return
      const { lyricFont, ...prefs } = saved.preferences ?? {}
      applyPreferences(prefs)
      if (lyricFont) setLyricFont(lyricFont)
      const local = readPlayerSession()
      const seed: Snapshot = {}
      if (!saved.preferences || !Object.keys(saved.preferences).length) {
        seed.preferences = { ...getPreferences(), lyricFont: getLyricFontPreference().size }
      }
      if (saved.queue && saved.playback && saved.queueKey) {
        if (!keepPlayback) {
          queueKey = saved.queueKey
          cacheSharedSession(saved.queue, saved.playback)
          restored = true
        } else if (JSON.stringify(queueSnapshot(saved.queue)) === JSON.stringify(queueSnapshot(local))) {
          // 刷新沿用本标签页的断点。其他设备已经换队列时，不把本机进度写到那个队列。
          queueKey = saved.queueKey
        }
      } else if (local.track || local.queue.length) {
        queueKey = newKey()
        seed.queueKey = queueKey
        seed.queue = queueSnapshot(local)
        seed.playback = sharedPlayback(local)
      }
      if (Object.keys(seed).length) {
        migration = seed
        void flush()
      }
    } catch {
      warn()
    }
    if (signal.aborted) return
    listenPreferenceEdits(editPreferences)
    let font = getLyricFontPreference().size
    unsubscribe = subscribeLyricFont(() => {
      const size = getLyricFontPreference().size
      if (size !== font) {
        font = size
        editPreferences({ lyricFont: size })
      }
    })
    listenSessionEdits((playback, queue) => {
      if (queue) {
        queueKey = newKey()
        pending.queue = queue
      }
      if (!queueKey) return
      pending.queueKey = queueKey
      pending.playback = playback
      void flush()
    })
    window.addEventListener('online', flush)
    ready(restored)
  }
  void init()
  return () => {
    stop()
    owner.removeEventListener('abort', stop)
    unsubscribe?.()
    listenPreferenceEdits()
    listenSessionEdits()
    window.removeEventListener('online', flush)
  }
}
