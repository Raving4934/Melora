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
  discardQueueUpload,
  listenSessionEdits,
  queueSnapshot,
  readPlayerSession,
  sharedPlayback,
  type PlaybackSnapshot,
  type QueueSnapshot,
  type QueueUpload,
} from './player-session'
import { notify } from '../stores/ui'

type Snapshot = {
  preferences?: SharedPreferences
  queue?: QueueSnapshot
  playback?: PlaybackSnapshot
  queueKey?: string
  expectedQueueKey?: string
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
  let retryTimer: ReturnType<typeof setTimeout> | undefined
  let retryDelay = 4000
  const stop = () => {
    controller.abort()
    clearTimeout(retryTimer)
  }
  owner.addEventListener('abort', stop, { once: true })
  let queueKey = ''
  let confirmedQueue: string | undefined
  let sendingQueue: string | undefined
  let lookupQueueKey: string | undefined
  let unconfirmedPlayback: PlaybackSnapshot | undefined
  let pending: Omit<Snapshot, 'preferences'> = {}
  let preferenceEdit = readPreferenceEdit()
  let migration: Snapshot | undefined
  let writing = false
  let requested = false
  let reconnecting = false
  let disconnectedPosition: number | undefined
  let unsentPlayback: PlaybackSnapshot | undefined
  let warned = false
  const warn = () => {
    if (!warned && !signal.aborted) notify('暂时无法同步播放设置和队列，已保留本机状态。', 'error')
    warned = true
  }
  // 代理或服务重启时设备仍在线，不一定收到 online 事件。仅有未提交的改动才重试。
  function retryLater(error?: unknown) {
    if (signal.aborted || retryTimer !== undefined) return
    const status = (error as { status?: number } | undefined)?.status
    if (status && status < 500 && status !== 429 && status !== 408) return
    retryTimer = setTimeout(() => {
      retryTimer = undefined
      online()
    }, retryDelay)
    retryDelay = Math.min(60000, retryDelay * 2)
  }
  function discardRecovery(key: string | undefined, conflict: boolean) {
    if (key) discardQueueUpload(key)
    confirmedQueue = undefined
    if (queueKey !== key) return
    pending = {}
    queueKey = ''
    unconfirmedPlayback = undefined
    notify(
      conflict
        ? '其他设备已更新队列，当前播放仅保留在本机。'
        : '服务器未接受恢复请求，当前播放仅保留在本机。',
    )
  }
  // 串行合并快速修改，防止异步响应乱序。失败后保留未提交的字段，联网或下次修改时重试。
  async function flush() {
    if (signal.aborted) return
    if (writing) {
      requested = true
      return
    }
    writing = true
    try {
      while (!signal.aborted && (migration || preferenceEdit || Object.keys(pending).length)) {
        requested = false
        const seed = migration
        const patch = seed ?? pending
        const recovery = patch.expectedQueueKey !== undefined
        const checkingQueue = lookupQueueKey !== undefined && lookupQueueKey === patch.queueKey
        const edit = seed || recovery ? undefined : preferenceEdit
        if (!seed) pending = {}
        sendingQueue = patch.queue ? patch.queueKey : undefined
        try {
          if (checkingQueue) {
            const latest = await api<Snapshot>('/client-state', { signal, timeoutMs: 4000 })
            if (signal.aborted) return
            lookupQueueKey = undefined
            if (latest?.queueKey !== patch.queueKey) {
              discardRecovery(patch.queueKey, true)
              continue
            }
            // 首次写入已落库，只补交其后实际改变的断点。
            if (
              queueKey === patch.queueKey &&
              !pending.playback &&
              unconfirmedPlayback &&
              unconfirmedPlayback !== patch.playback
            )
              pending = { queueKey, playback: patch.playback }
          } else {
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
          }
          if (signal.aborted) return
          if (sendingQueue) {
            confirmedQueue = sendingQueue
            unconfirmedPlayback = undefined
          }
          if (seed) migration = undefined
          if (edit && preferenceEdit === edit) preferenceEdit = undefined
          // 迟到回执只能清除已确认的版本，保留在此期间保存的新值。
          if (edit && readPreferenceEdit()?.id === edit.id) removeClientData(editsKey)
          warned = false
          retryDelay = 4000
        } catch (error) {
          if (signal.aborted) return
          const failed = error as { code?: string; status?: number } | undefined
          const conflict = failed?.code === 'queue_changed'
          if (recovery && !checkingQueue && conflict && patch.queueKey && queueKey === patch.queueKey) {
            // 首次写入可能已提交但回包丢失。核对失败时沿用退避，只重试读取。
            lookupQueueKey = patch.queueKey
            pending = { ...patch, ...pending }
            continue
          }
          if (
            recovery &&
            !checkingQueue &&
            (conflict || failed?.status === 400 || failed?.status === 413 || failed?.status === 422)
          ) {
            // 不向其他设备的新队列写断点，旧服务拒绝条件写入时也不能改为无条件覆盖。
            discardRecovery(patch.queueKey, conflict)
            continue
          }
          if (!seed && !pending.queue) {
            pending = { ...patch, ...pending }
            // 同页重连和跨刷新恢复共用条件写入。未知原队列时只能补空，不能覆盖其他设备。
            if (patch.queue) {
              pending.expectedQueueKey ??= confirmedQueue ?? ''
              unconfirmedPlayback ??= patch.playback
            }
          }
          warn()
          if (requested) continue
          retryLater(error)
          break
        } finally {
          sendingQueue = undefined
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
  function bindQueue(
    saved: Snapshot,
    local: ReturnType<typeof readPlayerSession>,
    seed: Snapshot,
    restore: boolean,
  ) {
    confirmedQueue = saved.queueKey ?? (saved.queue || saved.playback ? undefined : '')
    const upload = local.queueUpload
    // 刷新前可能没收到最后一次保存的回包。只向已知基线补交，本地标识不进入共享队列。
    if (
      upload &&
      upload.key !== confirmedQueue &&
      confirmedQueue !== undefined &&
      upload.bases.includes(confirmedQueue)
    ) {
      queueKey = upload.key
      pending = {
        queueKey,
        queue: queueSnapshot(local),
        playback: sharedPlayback(local),
        expectedQueueKey: confirmedQueue,
      }
      return false
    }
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
    } catch (error) {
      warn()
      if (unsentPlayback) retryLater(error)
    } finally {
      reconnecting = false
    }
  }
  function online() {
    void bindAfterReconnect()
    void flush()
  }
  function foreground() {
    if (!document.hidden) online()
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
      let upload: QueueUpload | undefined
      if (queue) {
        queueKey = newKey()
        lookupQueueKey = undefined
        unconfirmedPlayback = undefined
        // 在途旧提交也可能已生效。只记最后确认及正在提交的两个候选，冷启动仍由服务端原子校验。
        const bases = [confirmedQueue, sendingQueue].filter((id): id is string => id !== undefined)
        if (bases.length) upload = { key: queueKey, bases }
        pending = { queue }
        disconnectedPosition = undefined
        unsentPlayback = undefined
      }
      if (!queueKey) {
        // 本页实际产生过新进度才补传，避免重连时回写进入页面前的旧断点。
        if (
          disconnectedPosition !== undefined &&
          (unsentPlayback || playback.position !== disconnectedPosition)
        ) {
          unsentPlayback = playback
          retryLater()
        }
        return
      }
      pending.queueKey = queueKey
      pending.playback = playback
      void flush()
      return upload
    })
    window.addEventListener('online', online)
    document.addEventListener('visibilitychange', foreground)
    window.addEventListener('pageshow', foreground)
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
    document.removeEventListener('visibilitychange', foreground)
    window.removeEventListener('pageshow', foreground)
  }
}
