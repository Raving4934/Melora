import { trackKey } from './track-key'
import { api } from './api'
import {
  CLIENT_DATA_KEYS,
  currentDataSignal,
  readClientData,
  removeClientData,
  writeClientData,
} from './data-identity'
import {
  getPreferences,
  applyPreferences,
  listenPreferenceEdits,
  sharedPreferences,
  type SharedPreferences,
} from './preferences'
import {
  cacheSharedSession,
  listenSessionEdits,
  queueSnapshot,
  readPlayerSession,
  sharedPlayback,
  type PlaybackSnapshot,
  type PlayerSession,
  type QueueSnapshot,
} from './player-session'
import { notify } from '../stores/ui'

type Snapshot = {
  preferences?: SharedPreferences
  queue?: QueueSnapshot
  playback?: PlaybackSnapshot
  queueKey?: string
}

type PreferenceEdit = { id: string; values: SharedPreferences }
const editsKey = CLIENT_DATA_KEYS.pendingPreferences
function readPreferenceEdit(): PreferenceEdit | undefined {
  try {
    const raw = readClientData(editsKey)
    if (!raw || raw.length > 1024) return
    const item = JSON.parse(raw)
    if (typeof item?.id !== 'string' || !/^[a-f0-9]{32}$/.test(item.id)) return
    const values = sharedPreferences(item.values ?? {})
    if (Object.keys(values).length) return { id: item.id, values }
  } catch {
    // 浏览器禁用本地存储时，当前页面仍可保存共享偏好。
  }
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
  let queueKey = ''
  let pending: Omit<Snapshot, 'preferences'> = {}
  let preferenceEdit = readPreferenceEdit()
  let migration: Snapshot | undefined
  let writing = false
  let reconnecting = false
  let disconnectedPosition: number | undefined
  let unsentPlayback: PlaybackSnapshot | undefined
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
      while (!signal.aborted && (migration || preferenceEdit || Object.keys(pending).length)) {
        const seed = migration
        const patch = seed ?? pending
        const edit = seed ? undefined : preferenceEdit
        if (!seed) pending = {}
        try {
          const body = JSON.stringify({
            generation,
            seed: seed ? true : undefined,
            ...patch,
            preferences: seed?.preferences ?? edit?.values,
          })
          await api('/client-state', {
            method: 'PATCH',
            signal,
            body,
            keepalive: !seed && body.length < 16000,
          })
          if (signal.aborted) return
          if (seed) migration = undefined
          if (edit && preferenceEdit === edit) preferenceEdit = undefined
          // 迟到回执只能清除已确认的版本，保留在此期间保存的新值。
          if (edit && readPreferenceEdit()?.id === edit.id) removeClientData(editsKey)
          warned = false
        } catch {
          if (!seed) pending = { ...patch, ...pending }
          warn()
          break
        }
      }
    } finally {
      writing = false
    }
  }
  function editPreferences(patch: SharedPreferences) {
    if (signal.aborted) return
    preferenceEdit = {
      id: newKey(),
      values: { ...preferenceEdit?.values, ...readPreferenceEdit()?.values, ...patch },
    }
    writeClientData(editsKey, JSON.stringify(preferenceEdit))
    void flush()
  }
  function bindQueue(saved: Snapshot, local: PlayerSession, seed: Snapshot, restore: boolean) {
    if (saved.queue && saved.playback && saved.queueKey) {
      if (restore) {
        cacheSharedSession(saved.queue, saved.playback)
        queueKey = saved.queueKey
        return true
      }
      // 同标签刷新和恢复连接均沿用本机播放。仅在相同队列时补传本机断点。
      if (JSON.stringify(queueSnapshot(saved.queue)) === JSON.stringify(queueSnapshot(local)))
        queueKey = saved.queueKey
    } else if (local.track || local.queue.length) {
      queueKey = newKey()
      seed.queueKey = queueKey
      seed.queue = queueSnapshot(local)
      seed.playback = sharedPlayback(local)
    }
    return false
  }
  async function bindAfterReconnect() {
    if (disconnectedPosition === undefined || queueKey || reconnecting || signal.aborted) return
    reconnecting = true
    try {
      const saved = await api<Snapshot>('/client-state', { signal, timeoutMs: 4000 })
      if (signal.aborted || queueKey) return
      const local = readPlayerSession()
      const seed: Snapshot = {}
      bindQueue(saved, local, seed, false)
      disconnectedPosition = undefined
      if (seed.queue) migration = seed
      else if (queueKey && unsentPlayback && unsentPlayback.trackId === trackKey(local.track))
        pending = { ...pending, queueKey, playback: unsentPlayback }
      unsentPlayback = undefined
      void flush()
    } catch {
      warn()
    } finally {
      reconnecting = false
    }
  }
  function online() {
    void bindAfterReconnect()
    void flush()
  }
  async function init() {
    let restored = false
    try {
      const saved = await api<Snapshot>('/client-state', { signal, timeoutMs: 4000 })
      if (signal.aborted) return
      const prefs = sharedPreferences(saved.preferences ?? {})
      const seed: Snapshot = {}
      if (Object.keys(prefs).length) applyPreferences({ ...prefs, ...preferenceEdit?.values })
      else seed.preferences = sharedPreferences(getPreferences())
      restored = bindQueue(saved, readPlayerSession(), seed, !keepPlayback)
      if (Object.keys(seed).length) migration = seed
    } catch {
      if (signal.aborted) return
      disconnectedPosition = readPlayerSession().position
      warn()
    }
    if (signal.aborted) return
    listenPreferenceEdits(editPreferences)
    listenSessionEdits((playback, queue) => {
      if (signal.aborted) return
      if (queue) {
        queueKey = newKey()
        pending.queue = queue
      }
      if (!queueKey) {
        // 本页实际产生过新进度才补传，避免重连时回写进入页面前的旧断点。
        if (
          disconnectedPosition !== undefined &&
          (unsentPlayback || playback.position !== disconnectedPosition)
        )
          unsentPlayback = playback
        return
      }
      pending.queueKey = queueKey
      pending.playback = playback
      void flush()
    })
    window.addEventListener('online', online)
    void flush()
    ready(restored)
  }
  if (preferenceEdit) applyPreferences(preferenceEdit.values)
  void init()
  return () => {
    stop()
    owner.removeEventListener('abort', stop)
    listenPreferenceEdits()
    listenSessionEdits()
    window.removeEventListener('online', online)
  }
}
