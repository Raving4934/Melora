import { useSyncExternalStore } from 'react'
import { MAX_CATALOG_PAGE } from './api'
import {
  androidUidAssignment,
  backupTime,
  parseAndroidSong,
  toAndroidTrack,
  toWebBookId,
  toWebTrack,
  withAndroidSongUid,
  type AndroidProgress,
  type AndroidSong,
  type AndroidUidFor,
} from './android-sync-format'
import {
  CLIENT_DATA_KEYS,
  clientDataStorageKey,
  currentDataSignal,
  readClientData,
  writeClientData,
} from './data-identity'
import type { Track } from './types'

export interface BookCheckpoint {
  track: Track
  contextId: string
  position: number
  duration: number
  completed: boolean
  updatedAt: number
  page?: number
}

const storageKey = CLIENT_DATA_KEYS.bookProgress
const listeners = new Set<() => void>()
const noEntries: BookCheckpoint[] = []
let cachedRaw: string | null
let cached: BookCheckpoint[] = noEntries

function readCheckpoints() {
  try {
    const raw = readClientData(storageKey)
    if (raw !== cachedRaw) {
      const data: unknown = raw && raw.length <= 1_000_000 ? JSON.parse(raw) : null
      cached = Array.isArray(data)
        ? data.filter(
            (item) =>
              item?.track?.id &&
              /^kw:book_album_\d+$/.test(item.contextId) &&
              item.track.providerId === 'kw' &&
              Number.isFinite(item.position) &&
              item.position >= 0 &&
              Number.isFinite(item.duration) &&
              item.duration >= 0 &&
              backupTime(item.updatedAt) === item.updatedAt,
          )
        : noEntries
      cachedRaw = raw
    }
    return cached
  } catch {
    return noEntries
  }
}

function save(checkpoints: BookCheckpoint[]) {
  const rows = checkpoints.sort((a, b) => b.updatedAt - a.updatedAt)
  const raw = JSON.stringify(rows)
  if (raw.length > 1_000_000 || !writeClientData(storageKey, raw)) return false
  cachedRaw = raw
  cached = rows
  for (const listener of listeners) listener()
  return true
}

export function subscribeBookProgress(listener: () => void) {
  listeners.add(listener)
  const storage = (event: StorageEvent) => {
    if (event.key === null || event.key === clientDataStorageKey(storageKey)) listener()
  }
  let signal = currentDataSignal()
  const changed = () => {
    signal = currentDataSignal()
    signal.addEventListener('abort', changed, { once: true })
    listener()
  }
  signal.addEventListener('abort', changed, { once: true })
  window.addEventListener('storage', storage)
  return () => {
    listeners.delete(listener)
    signal.removeEventListener('abort', changed)
    window.removeEventListener('storage', storage)
  }
}

export function useBookResumePoint(contextId?: string, useLatest = false) {
  return useSyncExternalStore(
    subscribeBookProgress,
    () => (contextId || useLatest ? readBookResumePoint(contextId) : undefined),
    () => undefined,
  )
}

export function readBookResumePoint(contextId?: string) {
  const items = readCheckpoints()
  return contextId ? items.find((item) => item.contextId === contextId) : items[0]
}

export function readBookChapterPoint(trackId: string, contextId?: string) {
  return readCheckpoints().find(
    (item) => item.track.id === trackId && (!contextId || contextId === item.contextId),
  )
}

export function bookCheckpointCompleted(entry: BookCheckpoint) {
  return entry.completed || (entry.duration > 0 && entry.position >= entry.duration)
}

export function readSyncedBookProgress(trackId: string, contextId?: string): number | undefined {
  const entry = readBookChapterPoint(trackId, contextId)
  if (entry) return bookCheckpointCompleted(entry) ? 0 : entry.position
}

export function selectSyncedBookChapter(track: Track, contextId: string, page?: number) {
  const saved = readBookChapterPoint(track.id, contextId)
  recordSyncedBookProgress(
    track,
    contextId,
    saved?.position ?? 0,
    saved?.duration ?? track.duration,
    saved?.completed,
    page,
  )
}

export function recordSyncedBookProgress(
  track: Track,
  contextId: string,
  positionSeconds: number,
  durationSeconds: number,
  completed = false,
  page?: number,
) {
  if (
    !/^kw:book_album_[1-9]\d{0,18}$/.test(contextId) ||
    track.providerId !== 'kw' ||
    !/^kw:[1-9]\d{0,18}$/.test(track.id) ||
    !Number.isFinite(positionSeconds) ||
    !Number.isFinite(durationSeconds)
  )
    return
  const duration = Math.max(0, Math.min(86_400, durationSeconds))
  const position = completed ? 0 : Math.max(0, Math.min(duration || 86_400, positionSeconds))
  const snapshot = readCheckpoints()
  const index = snapshot.findIndex((row) => row.track.id === track.id && row.contextId === contextId)
  const previous = snapshot[index]
  const pageHint =
    page && Number.isInteger(page) && page >= 1 && page <= MAX_CATALOG_PAGE ? page : previous?.page
  const unchanged =
    index === 0 &&
    previous?.position === position &&
    previous.duration === duration &&
    previous.completed === completed
  if (unchanged && previous.page === pageHint) return
  const compactTrack = { ...track, coverUrl: track.coverUrl.length <= 2048 ? track.coverUrl : '' }
  save([
    {
      track: compactTrack,
      contextId,
      duration,
      position,
      completed,
      updatedAt: unchanged ? previous.updatedAt : Date.now(),
      ...(pageHint ? { page: pageHint } : {}),
    },
    ...snapshot.filter((_, i) => i !== index),
  ])
}

function point(
  song: AndroidSong,
  progress: AndroidProgress,
  fromPointer = false,
): BookCheckpoint | undefined {
  const contextId = toWebBookId(song.source, song.albumId)
  const track = toWebTrack(song)
  if (!contextId || !track || !song.isBookChapter) return
  const uid = song.source + '_' + song.songmid
  const key = progress['kind:' + uid] === 1 ? 'chapter:' + uid : uid
  const bookKey = 'book:2:kw:' + contextId.slice('kw:book_album_'.length)
  const completed = progress['completed:' + uid] === true
  const duration = Math.min(86_400, backupTime(progress['duration:' + key]) / 1000 || track.duration)
  const saved = backupTime(progress[key]) / 1000
  if (!fromPointer && !Object.hasOwn(progress, key) && !completed) return
  return {
    track,
    contextId,
    duration,
    position: completed ? 0 : Math.min(saved, duration || 86_400),
    completed,
    updatedAt: fromPointer ? backupTime(progress['updated:' + bookKey]) : 0,
  }
}

const checkpointKey = (item: BookCheckpoint) => item.contextId + '\u0000' + item.track.id

export function bookPointer(key: string, item: AndroidProgress[string]) {
  if (!key.startsWith('book:') || typeof item !== 'string') return
  try {
    const { uid, raw } = JSON.parse(item)
    const song = parseAndroidSong(raw)
    const track = toWebTrack(song)
    if (
      !track?.bookAlbumId ||
      key !== 'book:2:kw:' + track.bookAlbumId ||
      uid !== song.source + '_' + song.songmid
    )
      return
    return song
  } catch {
    return
  }
}

// 当前书指针优先。旧章没有 raw 元数据，只有确实存在的断点才能用 owner 判定归属。
export const chapterOwnerKey = /^chapter:owner:kw:([1-9]\d{0,18}):(kw_(?:MUSIC_)?[1-9]\d{0,18})$/
export function chapterOwners(progress: AndroidProgress) {
  const owners = new Map<string, string>()
  for (const [field, value] of Object.entries(progress)) {
    const song = bookPointer(field, value)
    if (song) {
      const uid = song.source + '_' + song.songmid
      const album = field.slice('book:2:kw:'.length)
      owners.set(uid, owners.has(uid) ? '' : album)
    }
  }
  const current = new Set(owners.keys())
  for (const [field, value] of Object.entries(progress)) {
    if (value !== 1) continue
    const match = chapterOwnerKey.exec(field)
    if (!match) continue
    const [, album, uid] = match
    if (!uid || !album || current.has(uid)) continue
    const key = progress['kind:' + uid] === 1 ? 'chapter:' + uid : uid
    if (
      Object.hasOwn(progress, key) ||
      Object.hasOwn(progress, 'duration:' + key) ||
      progress['completed:' + uid] === true
    )
      owners.set(uid, owners.has(uid) ? '' : album)
  }
  return owners
}

export function unpackBookProgress(progress: AndroidProgress, songs: AndroidSong[]) {
  const owners = chapterOwners(progress)
  const owned = (song: AndroidSong) => {
    const album = owners.get(song.source + '_' + song.songmid)
    return album === undefined || toWebBookId(song.source, song.albumId) === 'kw:book_album_' + album
  }
  const result = new Map<string, BookCheckpoint>()
  let unsupported = 0
  for (const [key, item] of Object.entries(progress)) {
    if (!key.startsWith('book:')) continue
    const song = bookPointer(key, item)
    const entry = song && owned(song) && point(song, progress, true)
    if (entry) result.set(checkpointKey(entry), entry)
    else unsupported++
  }
  for (const song of songs) {
    const entry = owned(song) && point(song, progress)
    if (entry && !result.has(checkpointKey(entry))) result.set(checkpointKey(entry), entry)
  }
  return { checkpoints: [...result.values()], unsupported }
}

export function mergeBookProgress(incoming: BookCheckpoint[]) {
  const rows = new Map(readCheckpoints().map((item) => [checkpointKey(item), item]))
  let added = 0
  for (const item of incoming) {
    const key = checkpointKey(item)
    const existing = rows.get(key)
    if (!existing || item.updatedAt > existing.updatedAt) {
      rows.set(key, existing?.page ? { ...item, page: existing.page } : item)
      added++
    }
  }
  if (added && !save([...rows.values()])) throw new Error('无法保存听书断点，请检查浏览器存储空间')
  return added
}

export interface AndroidBookProgress {
  song: AndroidSong
  positionMs: number
  durationMs: number
  completed: boolean
  updatedAt: number
}

function* androidBookProgress(): Generator<AndroidBookProgress> {
  for (const point of readCheckpoints()) {
    const song = toAndroidTrack(point.track, point.contextId)
    if (!song?.albumId) continue
    yield {
      song,
      positionMs: point.completed ? 0 : Math.round(point.position * 1000),
      durationMs: Math.round(point.duration * 1000),
      completed: point.completed,
      updatedAt: point.updatedAt,
    }
  }
}

export function exportBookRecords() {
  const books = new Set<string>()
  return [...androidBookProgress()].filter(({ song }) => {
    if (!song.albumId || books.has(song.albumId)) return false
    books.add(song.albumId)
    return true
  })
}

export function mergeBookRecords(rows: AndroidBookProgress[]) {
  return mergeBookProgress(
    rows.flatMap((row) => {
      const song = parseAndroidSong(row.song)
      const track = toWebTrack(song)
      const contextId = toWebBookId(song.source, song.albumId)
      if (!track || !contextId || !song.isBookChapter) return []
      const duration = Math.min(86_400, backupTime(row.durationMs) / 1000 || track.duration)
      const position = row.completed ? 0 : Math.min(backupTime(row.positionMs) / 1000, duration || 86_400)
      return {
        track,
        contextId,
        position,
        duration,
        completed: row.completed === true,
        updatedAt: backupTime(row.updatedAt),
      }
    }),
  )
}

export function exportBookProgress(uidFor: AndroidUidFor = androidUidAssignment()): AndroidProgress {
  const result: AndroidProgress = {}
  for (const point of androidBookProgress()) {
    const song = withAndroidSongUid(point.song, uidFor)
    const uid = song.source + '_' + song.songmid
    const bookKey = 'book:2:kw:' + song.albumId
    if (!Object.hasOwn(result, bookKey)) {
      result[bookKey] = JSON.stringify({ uid, raw: song })
      result['updated:' + bookKey] = point.updatedAt
    } else result['chapter:owner:kw:' + song.albumId + ':' + uid] = 1
    result['kind:' + uid] = 2
    result['duration:' + uid] = point.durationMs
    result[uid] = point.positionMs
    if (point.completed) result['completed:' + uid] = true
  }
  return result
}
