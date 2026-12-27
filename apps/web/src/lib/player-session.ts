import {
  CLIENT_DATA_KEYS,
  readClientData,
  writeClientData,
  removeClientData,
  type ClientDataKey,
} from './data-identity'
import type { Track } from './types'
import { trackKey } from './track-key'
import { isAudiobookCollection, validHistoryGeneration } from './history-kind'
import { getPreferences } from './preferences'
import { isPlaybackQuality } from './play-quality'
import { catalogQualityBadge } from './quality-badge'

// 与 /library/history 分离，跨设备恢复只使用清洗后的待播会话。
export const PLAYER_SESSION_KEYS = {
  queue: CLIENT_DATA_KEYS.queue,
  playback: CLIENT_DATA_KEYS.playback,
} as const
export const PLAYER_SESSION_QUEUE_LIMIT = 200
export const PLAYER_SESSION_MAX_BYTES = 512 * 1024
export const PLAYER_SESSION_PROGRESS_INTERVAL = 5_000
export const DEFAULT_PLAYER_VOLUME = 1
const version = 1
const maxDuration = 7 * 24 * 60 * 60

export interface PlayerSession {
  track: Track | null
  queue: Track[]
  collectionId: string | null
  trackIds: string[]
  bookQueue: 'full' | 'window' | null
  nextTrackIds: string[]
  position: number
  duration: number
  volume: number
  muted: boolean
  volumeBeforeMute: number
  playbackRate: number
  quality: string
  mode: 'list' | 'single' | 'shuffle'
  historyRecorded: boolean
  historyGeneration?: number
}
function defaults(): PlayerSession {
  return {
    track: null,
    queue: [],
    collectionId: null,
    trackIds: [],
    bookQueue: null,
    nextTrackIds: [],
    position: 0,
    duration: 0,
    volume: DEFAULT_PLAYER_VOLUME,
    muted: false,
    volumeBeforeMute: DEFAULT_PLAYER_VOLUME,
    playbackRate: 1,
    quality: 'standard',
    mode: 'list',
    historyRecorded: false,
  }
}
function record(value: unknown): value is Record<string, unknown> {
  return !!value && typeof value === 'object' && !Array.isArray(value)
}
function number(value: unknown, min: number, max: number, fallback: number): number {
  return typeof value === 'number' && Number.isFinite(value) && value >= min && value <= max
    ? value
    : fallback
}
function text(value: unknown, limit: number): value is string {
  return typeof value === 'string' && value.length <= limit && !/[\x00-\x1f\x7f]/.test(value)
}
function identifier(value: unknown, limit = 200): value is string {
  return (
    text(value, limit) &&
    /^[a-z0-9][a-z0-9_.:-]*$/i.test(value) &&
    !['undefined', 'null', 'NaN'].includes(value)
  )
}
function safeCover(value: unknown): string {
  if (!text(value, 1024) || !value || /[\s\\?#]/.test(value)) return ''
  // 本地只允许静态封面，不缓存 API/代理路径。远端拒绝所有 query/hash，避免签名落盘。
  if (/^\/covers\/[a-z0-9][a-z0-9/_.-]*\.(svg|png|jpe?g|webp|avif)$/i.test(value))
    return value.includes('..') ? '' : value
  try {
    const url = new URL(value)
    if (
      !['http:', 'https:'].includes(url.protocol) ||
      url.username ||
      url.password ||
      url.port ||
      !/\.(svg|png|jpe?g|webp|avif|gif)$/i.test(url.pathname) ||
      /(?:token|signature|credential|authorization)/i.test(url.pathname)
    )
      return ''
    const host = url.hostname.toLowerCase().replace(/\.$/, '')
    // 封面缓存宁可丢弃，也不恢复本机、内网或 IPv6 字面量。
    if (
      !host.includes('.') ||
      host.includes(':') ||
      /\.(localhost|local|internal|lan)$/.test(host) ||
      host === 'localhost'
    )
      return ''
    const ip = /^(\d+)\.(\d+)\.(\d+)\.(\d+)$/.exec(host)
    if (ip) {
      const a = Number(ip[1])
      const b = Number(ip[2])
      if (
        a === 0 ||
        a === 10 ||
        a === 127 ||
        a >= 224 ||
        (a === 169 && b === 254) ||
        (a === 172 && b >= 16 && b <= 31) ||
        (a === 192 && b === 168) ||
        (a === 100 && b >= 64 && b <= 127)
      )
        return ''
    }
    return url.href
  } catch {
    return ''
  }
}
export function trackBookAlbumId(value: { providerId?: unknown; bookAlbumId?: unknown }) {
  if (value.providerId !== 'kw' || typeof value.bookAlbumId !== 'string') return
  const album = value.bookAlbumId.replace(/^kw:book_album_/, '')
  if (/^[1-9]\d{0,18}$/.test(album)) return album
}
/** 读和写共用字段白名单，绝不展开 Track/PlayInfo 等外部对象。 */
export function sanitizeSessionTrack(value: unknown): Track | null {
  if (
    !record(value) ||
    !identifier(value.id) ||
    !identifier(value.providerId, 100) ||
    !text(value.title, 512) ||
    !value.title.trim() ||
    !text(value.artist, 512) ||
    !text(value.album, 512)
  )
    return null
  const bookAlbumId = trackBookAlbumId(value)
  const catalogQualities = Array.isArray(value.catalogQualities)
    ? value.catalogQualities
        .slice(0, 16)
        .filter((q) => typeof q === 'string' && q.length <= 16 && catalogQualityBadge([q]))
    : []
  return {
    id: value.id,
    providerId: value.providerId,
    title: value.title,
    artist: value.artist,
    album: value.album,
    duration: number(value.duration, 0, maxDuration, 0),
    coverUrl:
      value.providerId === 'local' &&
      /^local:[a-f0-9]{64}$/.test(value.id) &&
      value.coverUrl === '/api/v1/local-music/' + value.id + '/cover'
        ? value.coverUrl
        : safeCover(value.coverUrl),
    ...(catalogQualities.length ? { catalogQualities: [...new Set(catalogQualities)] } : {}),
    qualities: Array.isArray(value.qualities)
      ? [...new Set(value.qualities.slice(0, 16).filter(isPlaybackQuality))]
      : ['standard'],
    canDownload: value.canDownload === true,
    ...(bookAlbumId ? { bookAlbumId } : {}),
  }
}
function sessionTrackKey(value: unknown) {
  if (!record(value) || !identifier(value.id)) return
  return trackKey({ id: value.id, bookAlbumId: trackBookAlbumId(value) })
}

function metadata(
  value: {
    track?: unknown
    queue?: unknown
    collectionId?: unknown
    trackIds?: unknown
    bookQueue?: unknown
    nextTrackIds?: unknown
  },
  restoreLegacyReferences = false,
  reservedCharacters = 0,
) {
  const track = sanitizeSessionTrack(value.track)
  const currentKey = track ? trackKey(track) : undefined
  const source: unknown[] = Array.isArray(value.queue) ? value.queue : []
  const sourceKeys = source.map(sessionTrackKey)
  const aliases = new Map<string, string | null>()
  if (restoreLegacyReferences) {
    // 旧快照只保存了原编号。存在普通歌曲时裸编号仍指向歌曲，多个同号章节则不推测。
    const keys = new Set([...sourceKeys, currentKey])
    for (const key of keys) {
      if (!key?.includes('@')) continue
      const id = key.slice(0, key.indexOf('@'))
      if (!keys.has(id)) aliases.set(id, aliases.has(id) ? null : key)
    }
  }
  const references = (value: unknown) =>
    new Set(
      Array.isArray(value)
        ? value.filter((id): id is string => typeof id === 'string').map((id) => aliases.get(id) ?? id)
        : [],
    )
  const members = identifier(value.collectionId) ? references(value.trackIds) : null
  const collectionId = members ? String(value.collectionId) : null
  const bookOrder =
    isAudiobookCollection(collectionId) &&
    (!currentKey || members?.has(currentKey)) &&
    sourceKeys.length > 0 &&
    sourceKeys.every((key) => key !== undefined && members?.has(key))
  // 旧版只保存章节窗口，没有完整目录标记。
  const bookQueue =
    bookOrder && (value.bookQueue === undefined || value.bookQueue === 'window' || value.bookQueue === 'full')
  const nextTrackIds = references(value.nextTrackIds)
  const current = currentKey ? sourceKeys.indexOf(currentKey) : -1
  const queue = new Map<string, { index: number; item: Track }>()
  let length =
    reservedCharacters +
    JSON.stringify({
      version,
      track,
      queue: [],
      collectionId,
      trackIds: [],
      bookQueue: bookQueue ? 'window' : null,
      nextTrackIds: [],
    }).length
  let memberCount = 0
  let nextCount = 0
  function retain(index: number, item: Track) {
    const key = trackKey(item)
    if (queue.has(key)) return true
    const member = members?.has(key)
    const next = nextTrackIds.has(key) && key !== currentKey
    const added =
      JSON.stringify(item).length +
      Number(queue.size > 0) +
      (member ? JSON.stringify(key).length + Number(memberCount > 0) : 0) +
      (next ? JSON.stringify(key).length + Number(nextCount > 0) : 0)
    if ((length + added) * 2 > PLAYER_SESSION_MAX_BYTES) return false
    length += added
    if (member) memberCount++
    if (next) nextCount++
    queue.set(key, { index, item })
    return true
  }
  if (track) retain(current < 0 ? source.length : current, track)
  // 听书保持章节窗口连续并给后续章节多留空间；音乐保留首尾相接的相邻歌曲。
  const start = bookQueue
    ? Math.max(0, Math.min(current - 50, source.length - PLAYER_SESSION_QUEUE_LIMIT))
    : 0
  const end = Math.min(source.length, start + (bookQueue ? PLAYER_SESSION_QUEUE_LIMIT : source.length))
  const steps =
    bookQueue && current >= 0 ? 1 + 2 * Math.max(current - start, end - 1 - current) : source.length
  for (let step = 0; step < steps && queue.size < PLAYER_SESSION_QUEUE_LIMIT; step++) {
    const delta = step % 2 === 0 ? -step / 2 : (step + 1) / 2
    const index =
      current < 0 ? step : bookQueue ? current + delta : (current + delta + source.length) % source.length
    if (index < start || index >= end) continue
    const item = sanitizeSessionTrack(source[index])
    if (item && !retain(index, item)) break
  }
  const ordered = [...queue.values()].sort((a, b) => a.index - b.index).map(({ item }) => item)
  const trackIds = ordered.map(trackKey).filter((id) => members?.has(id))
  const tail = sourceKeys.at(-1)
  const keepsBookTail = tail !== undefined && queue.has(tail)
  const retainedBookQueue: PlayerSession['bookQueue'] =
    bookQueue && trackIds.length ? (value.bookQueue !== 'full' || !keepsBookTail ? 'window' : 'full') : null
  return {
    track,
    queue: ordered,
    collectionId: trackIds.length ? collectionId : null,
    trackIds,
    bookQueue: retainedBookQueue,
    nextTrackIds: [...nextTrackIds].filter((id) => id !== currentKey && queue.has(id)),
  }
}
// 包括 window/localStorage 属性 getter 在内的全部存储访问都留在安全边界内。
function read(key: ClientDataKey, limit: number, onUnavailable?: () => void): Record<string, unknown> | null {
  try {
    const raw = readClientData(key)
    if (raw === null) return null
    if (raw.length * 2 <= limit) {
      const value: unknown = JSON.parse(raw)
      if (record(value) && value.version === version) return value
    }
  } catch {
    // SSR、隐私模式、损坏旧缓存都降级为默认会话。
  }
  onUnavailable?.()
  remove(key)
  return null
}
function remove(key: ClientDataKey) {
  try {
    removeClientData(key)
  } catch {
    // 禁用存储时仍允许当前内存会话工作。
  }
}
function write(key: ClientDataKey, value: unknown, limit: number): boolean {
  try {
    const raw = JSON.stringify(value)
    if (raw.length * 2 > limit) return false
    return writeClientData(key, raw)
  } catch {
    return false
  }
}
// 仅存于本机队列，重启时标识最后一次修改所基于的服务器队列，不能传入共享快照。
export interface QueueUpload {
  key: string
  bases: string[]
}
type LocalSession = PlayerSession & { queueUpload?: QueueUpload }
export function readPlayerSession(onQueueUnavailable?: () => void): LocalSession {
  const result: LocalSession = defaults()
  const savedQueue = read(PLAYER_SESSION_KEYS.queue, PLAYER_SESSION_MAX_BYTES, onQueueUnavailable)
  const saved = read(PLAYER_SESSION_KEYS.playback, 4096)
  if (savedQueue) {
    Object.assign(result, metadata(savedQueue, true))
    if (
      !result.queue.length &&
      (!Array.isArray(savedQueue.queue) || savedQueue.queue.length || savedQueue.track != null)
    )
      onQueueUnavailable?.()
  }
  if (!saved) {
    result.duration = result.track?.duration ?? 0
    return result
  }
  const volume = number(saved.volume, 0, 1, DEFAULT_PLAYER_VOLUME)
  result.muted = saved.muted === true || volume === 0
  result.volume = result.muted ? 0 : volume
  result.volumeBeforeMute = number(
    saved.volumeBeforeMute,
    Number.MIN_VALUE,
    1,
    volume || DEFAULT_PLAYER_VOLUME,
  )
  result.playbackRate = number(saved.playbackRate, 0.5, 2, 1)
  if (isPlaybackQuality(saved.quality)) result.quality = saved.quality
  if (saved.mode === 'list' || saved.mode === 'single' || saved.mode === 'shuffle') result.mode = saved.mode
  const track = result.track
  const currentKey = track && trackKey(track)
  const sameTrack =
    !!track &&
    (saved.trackId === currentKey ||
      (saved.trackId === track.id &&
        Array.isArray(savedQueue?.queue) &&
        !savedQueue.queue.some(
          (item) => record(item) && item.id === track.id && sessionTrackKey(item) !== currentKey,
        )))
  result.duration = sameTrack
    ? number(saved.duration, 0, maxDuration, result.track?.duration ?? 0)
    : (result.track?.duration ?? 0)
  result.position =
    sameTrack && getPreferences().rememberProgress
      ? number(saved.position, 0, result.duration || maxDuration, 0)
      : 0
  const upload = savedQueue?.queueUpload
  const id = /^[0-9a-f]{32}$/
  if (
    (sameTrack || (!track && saved.trackId === null && savedQueue?.track === null)) &&
    Array.isArray(savedQueue?.queue) &&
    savedQueue.queue.length === result.queue.length &&
    record(upload) &&
    typeof upload.key === 'string' &&
    id.test(upload.key) &&
    Array.isArray(upload.bases) &&
    upload.bases.length <= 2 &&
    upload.bases.every((base) => typeof base === 'string' && (!base || id.test(base)))
  )
    result.queueUpload = { key: upload.key, bases: upload.bases }
  result.historyRecorded = sameTrack && saved.historyRecorded === true
  if (result.historyRecorded && validHistoryGeneration(saved.historyGeneration))
    result.historyGeneration = saved.historyGeneration
  return result
}
function playback(state: PlayerSession) {
  const volume = number(state.volume, 0, 1, DEFAULT_PLAYER_VOLUME)
  const duration = number(state.duration, 0, maxDuration, 0)
  return {
    version,
    trackId: state.track && identifier(state.track.id) ? trackKey(state.track) : null,
    position: getPreferences().rememberProgress ? number(state.position, 0, duration || maxDuration, 0) : 0,
    duration,
    volume,
    muted: state.muted === true || volume === 0,
    volumeBeforeMute: number(state.volumeBeforeMute, Number.MIN_VALUE, 1, volume || DEFAULT_PLAYER_VOLUME),
    playbackRate: number(state.playbackRate, 0.5, 2, 1),
    quality: isPlaybackQuality(state.quality) ? state.quality : 'standard',
    mode: ['list', 'single', 'shuffle'].includes(state.mode) ? state.mode : 'list',
    historyRecorded: !!state.track && state.historyRecorded === true,
    historyGeneration:
      state.track && state.historyRecorded && validHistoryGeneration(state.historyGeneration)
        ? state.historyGeneration
        : undefined,
  }
}
export function queueSnapshot(
  state: Pick<PlayerSession, 'track' | 'queue' | 'collectionId' | 'trackIds' | 'bookQueue' | 'nextTrackIds'>,
  reserveUpload = false,
) {
  // 仅生成新队列时给一枚新键与至多两枚基线键预留序列化空间，不截短已保存的旧队列。
  return { version, ...metadata(state, 'version' in state, reserveUpload ? 160 : 0) }
}
function shareablePlayback(snapshot: ReturnType<typeof playback>) {
  const { volume, muted, volumeBeforeMute, ...shared } = snapshot
  return shared
}
export function sharedPlayback(state: PlayerSession) {
  return shareablePlayback(playback(state))
}
export type QueueSnapshot = ReturnType<typeof queueSnapshot>
export type PlaybackSnapshot = ReturnType<typeof sharedPlayback>
let onFlush: ((playback: PlaybackSnapshot, queue?: QueueSnapshot) => QueueUpload | void) | undefined
export function listenSessionEdits(listener?: typeof onFlush) {
  onFlush = listener
}

// 队列与进度要成对保存。先写小快照，队列失败时恢复旧进度，下一次 flush 重试整组。
function savePair(queue: QueueSnapshot, snapshot: ReturnType<typeof playback>) {
  try {
    const previous = readClientData(PLAYER_SESSION_KEYS.playback)
    if (!write(PLAYER_SESSION_KEYS.playback, snapshot, 4096)) return false
    if (write(PLAYER_SESSION_KEYS.queue, queue, PLAYER_SESSION_MAX_BYTES)) return true
    if (previous === null) remove(PLAYER_SESSION_KEYS.playback)
    else writeClientData(PLAYER_SESSION_KEYS.playback, previous)
  } catch {
    // 私密浏览或配额耗尽时会拒绝读取或恢复。
  }
  return false
}

export function discardQueueUpload(key: string) {
  const queue = read(PLAYER_SESSION_KEYS.queue, PLAYER_SESSION_MAX_BYTES)
  if (!queue || !record(queue.queueUpload) || queue.queueUpload.key !== key) return
  delete queue.queueUpload
  write(PLAYER_SESSION_KEYS.queue, queue, PLAYER_SESSION_MAX_BYTES)
}

export function cacheSharedSession(queue: QueueSnapshot, progress: PlaybackSnapshot) {
  const local = readPlayerSession()
  const safe = metadata(queue, true)
  if (!safe.queue.length && queue.queue.length) throw new Error('播放队列无效')
  const { volume, muted, volumeBeforeMute } = playback(local)
  if (!savePair({ version, ...safe }, { ...progress, volume, muted, volumeBeforeMute }))
    throw new Error('无法在本机保存播放队列')
}
/** 跨设备同步只处理共享字段，设备音量立即落盘且不抢占进度定时器。 */
export function createPlayerSessionPersistence(getState: () => PlayerSession) {
  let timer: ReturnType<typeof setTimeout> | undefined
  let localDirty = false
  let sharedDirty = false
  let pendingQueue: (QueueSnapshot & { queueUpload?: QueueUpload }) | undefined
  let suspended = 0
  function stopTimer() {
    if (timer !== undefined) clearTimeout(timer)
    timer = undefined
  }
  function saveLocal(snapshot: ReturnType<typeof playback>) {
    if (!pendingQueue) return write(PLAYER_SESSION_KEYS.playback, snapshot, 4096)
    if (!savePair(pendingQueue, snapshot)) return false
    pendingQueue = undefined
    return true
  }
  function persist(queue?: QueueSnapshot) {
    if (suspended) return
    stopTimer()
    if (!localDirty && !sharedDirty) return
    const snapshot = playback(getState())
    if (sharedDirty) {
      sharedDirty = false
      const queueUpload = onFlush?.(shareablePlayback(snapshot), queue)
      if (queue) pendingQueue = queueUpload ? { ...queue, queueUpload } : queue
    }
    if (localDirty) localDirty = !saveLocal(snapshot)
  }
  function flush() {
    persist()
  }
  function sync(state: PlayerSession, previous: PlayerSession) {
    if (suspended) return
    const changedQueue =
      state.queue !== previous.queue ||
      state.track !== previous.track ||
      state.collectionId !== previous.collectionId ||
      state.trackIds !== previous.trackIds ||
      state.bookQueue !== previous.bookQueue ||
      state.nextTrackIds !== previous.nextTrackIds
    const changedSharedSettings =
      state.playbackRate !== previous.playbackRate ||
      state.quality !== previous.quality ||
      state.mode !== previous.mode ||
      state.historyRecorded !== previous.historyRecorded ||
      state.historyGeneration !== previous.historyGeneration
    if (changedQueue || changedSharedSettings) {
      localDirty = sharedDirty = true
      persist(changedQueue ? queueSnapshot(state, !!onFlush) : undefined)
      return
    }
    if (
      state.duration !== previous.duration ||
      (state.position !== previous.position && getPreferences().rememberProgress)
    ) {
      localDirty = sharedDirty = true
      timer ??= setTimeout(flush, PLAYER_SESSION_PROGRESS_INTERVAL)
    }
    if (
      state.volume !== previous.volume ||
      state.muted !== previous.muted ||
      state.volumeBeforeMute !== previous.volumeBeforeMute
    )
      localDirty = !saveLocal(playback(state))
  }
  function discardPending() {
    stopTimer()
    localDirty = sharedDirty = false
    pendingQueue = undefined
  }
  function clear() {
    discardPending()
    if (suspended) return
    remove(PLAYER_SESSION_KEYS.queue)
    remove(PLAYER_SESSION_KEYS.playback)
  }
  function hidden() {
    if (document.visibilityState === 'hidden') flush()
  }
  // 不监听路由、组件卸载或 storage：页面切换/BFCache 不重置会话，也不与其它标签抢播放权。
  if (typeof window !== 'undefined') window.addEventListener('pagehide', flush)
  if (typeof document !== 'undefined') document.addEventListener('visibilitychange', hidden)
  return {
    sync,
    flush,
    clear,
    // 更换已验证服务端数据代际：废弃旧定时写入，重置内存时不擦掉新代际快照。
    withoutSaving<T>(callback: () => T): T {
      discardPending()
      suspended++
      try {
        return callback()
      } finally {
        suspended--
      }
    },
    dispose() {
      flush()
      if (typeof window !== 'undefined') window.removeEventListener('pagehide', flush)
      if (typeof document !== 'undefined') document.removeEventListener('visibilitychange', hidden)
    },
  }
}
