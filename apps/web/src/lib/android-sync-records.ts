import { trackKey } from './track-key'
import { useMemo, useSyncExternalStore } from 'react'
import { useAPI } from './api'
import {
  CLIENT_DATA_KEYS,
  clientDataStorageKey,
  currentDataSignal,
  readClientData,
  writeClientData,
} from './data-identity'
import {
  backupTime,
  platformSupported,
  toWebBookId,
  toWebPlaylistId,
  toWebTrack,
  type AndroidRecent,
  type AndroidSong,
} from './android-sync-format'
import type { HistoryEntry } from './types'

type BackupRecords = {
  recents: AndroidSong[]
  recentContainers: AndroidRecent[]
  playlistLinks: Record<string, string>
  originals: AndroidSong[]
}

const storageKey = CLIENT_DATA_KEYS.androidBackupRecords
const listeners = new Set<() => void>()
const empty: BackupRecords = { recents: [], recentContainers: [], playlistLinks: {}, originals: [] }
let previousRaw: string | null | undefined
let previous = empty
const storageLimit = 1_000_000

export function readBackupRecords(): BackupRecords {
  const raw = readClientData(storageKey)
  if (raw !== previousRaw) {
    const parsed = raw && raw.length <= storageLimit ? JSON.parse(raw) : null
    previous =
      parsed?.version === 1 &&
      Array.isArray(parsed.recents) &&
      Array.isArray(parsed.recentContainers) &&
      Array.isArray(parsed.originals) &&
      typeof parsed.playlistLinks === 'object' &&
      parsed.playlistLinks
        ? parsed
        : empty
    previousRaw = raw
  }
  return previous
}

export function saveBackupRecords(update: Partial<BackupRecords>) {
  const value = { ...readBackupRecords(), ...update }
  const serialized = JSON.stringify({ ...value, version: 1 })
  if (serialized.length > storageLimit || !writeClientData(storageKey, serialized))
    throw new Error('无法保存导入的资料，请检查浏览器存储空间')
  previousRaw = serialized
  previous = value
  for (const listener of listeners) listener()
}

export function latest<T>(old: T[], incoming: T[], key: (row: T) => string, time: (row: T) => number) {
  const rows = new Map(old.map((item) => [key(item), item]))
  let added = 0
  for (const item of incoming) {
    const id = key(item)
    const previous = rows.get(id)
    if (!previous || time(previous) < time(item)) {
      rows.set(id, item)
      added++
    }
  }
  return { rows: [...rows.values()], added }
}

export const songIdentity = (row: AndroidSong) =>
  JSON.stringify([trackKey(toWebTrack(row)), !!row.isBookChapter])
export const containerIdentity = (row: AndroidRecent) => JSON.stringify([row.source, row.kind, row.id])

export function mergeBackupRecords(update: Partial<BackupRecords>) {
  const current = readBackupRecords()
  const recents = latest(current.recents, update.recents ?? [], songIdentity, (item) => item.playedAt || 0)
  const containers = latest(
    current.recentContainers,
    update.recentContainers ?? [],
    containerIdentity,
    (item) => item.updatedAt,
  )
  const originals = latest(current.originals, update.originals ?? [], songIdentity, () => 0)
  const links = Object.entries(update.playlistLinks ?? {}).filter(
    ([id]) => !Object.hasOwn(current.playlistLinks, id),
  )
  if (recents.added || containers.added || originals.added || links.length)
    saveBackupRecords({
      recents: recents.rows,
      recentContainers: containers.rows,
      originals: originals.rows,
      playlistLinks: { ...current.playlistLinks, ...Object.fromEntries(links) },
    })
  return recents.added + containers.added
}

export function clearBackupHistory() {
  const current = getSnapshot()
  if (current.recents.length || current.recentContainers.length)
    saveBackupRecords({ recents: [], recentContainers: [] })
}

function getSnapshot() {
  try {
    return readBackupRecords()
  } catch {
    return empty
  }
}

export function subscribeBackupRecords(listener: () => void) {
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

export function useBackupRecords() {
  return useSyncExternalStore(subscribeBackupRecords, getSnapshot, () => empty)
}

// 服务端写入 UnixNano，安卓写入 Unix 毫秒，展示排序使用统一的毫秒值。
export const historyMillis = (time: number) => backupTime(time > 1e15 ? Math.floor(time / 1e6) : time)

export function toImportedEntry(song: AndroidSong): HistoryEntry | undefined {
  const track = toWebTrack(song)
  if (!track) return
  const contextId = song.isBookChapter ? toWebBookId(song.source, song.albumId) : undefined
  if (song.isBookChapter && !contextId) return
  return {
    track,
    playedAt: song.playedAt || 0,
    kind: contextId ? 'audiobook' : 'track',
    contextId,
    playCount: 0,
    skipCount: 0,
    completedCount: 0,
    listenedMs: 0,
  }
}

export function mergeRecentEntries(remote: HistoryEntry[], local: AndroidSong[], kind?: 'audiobook') {
  const key = (entry: HistoryEntry) =>
    trackKey(
      entry.track.bookAlbumId || entry.kind !== 'audiobook'
        ? entry.track
        : { id: entry.track.id, bookAlbumId: entry.contextId },
    )
  const entries = new Map(remote.map((entry) => [key(entry), entry]))
  for (const song of local) {
    const entry = toImportedEntry(song)
    if (!entry || (kind && entry.kind !== kind)) continue
    const id = key(entry)
    const prior = entries.get(id)
    if (!prior) entries.set(id, entry)
    else if (historyMillis(prior.playedAt) < entry.playedAt)
      entries.set(id, { ...prior, playedAt: entry.playedAt, contextId: entry.contextId ?? prior.contextId })
  }
  return [...entries.values()].sort((a, b) => historyMillis(b.playedAt) - historyMillis(a.playedAt))
}

export function useSyncedHistory(path: string, enabled = true, kind?: 'audiobook') {
  const query = useAPI<HistoryEntry[]>(path, enabled)
  const { recents } = useBackupRecords()
  const data = useMemo(() => {
    if (!enabled || !recents.length) return query.data
    const rows = mergeRecentEntries(query.data ?? [], recents, kind)
    return rows.length || query.data ? rows : undefined
  }, [enabled, recents, query.data, kind])
  return {
    ...query,
    data,
    isPending: query.isPending && data === undefined,
    error: data ? null : query.error,
  }
}

export function importedRecentCollection(row: AndroidRecent, playlistLinks: Record<string, string>) {
  const q = new URLSearchParams({ q: row.name, type: 'track', source: row.source })
  const offline = row.kind === 'user' || row.kind === 'local' || row.source === 'local'
  const book = row.kind === 'book' || row.id.startsWith('book_album_')
  const id = book ? toWebBookId(row.source, row.id) : toWebPlaylistId(row)
  if (book && !id) return
  let item: { id: string; to: string; label: string } | undefined
  if (book) item = { id: id!, to: '/audiobooks/albums/' + encodeURIComponent(id!), label: '听书' }
  else if (offline) {
    const target = playlistLinks[row.id] || (row.id.startsWith('local:') ? row.id : '')
    if (target)
      item = { id: target, to: '/library/playlists/' + encodeURIComponent(target), label: '自建歌单' }
  } else if (row.kind === 'album' || row.kind === 'artist') {
    if (!platformSupported(row.source)) q.set('source', 'all')
    item = {
      id: row.kind + ':' + row.source + ':' + row.name,
      to: '/search?' + q,
      label: row.kind === 'album' ? '专辑' : '歌手',
    }
  } else if (row.kind === 'board' && platformSupported(row.source) && /^[A-Za-z0-9_-]+$/.test(row.id)) {
    const chart =
      row.source + ':' + (row.source === 'wy' ? '' : row.source === 'mg' ? 'chart:' : 'chart_') + row.id
    item = { id: chart, to: '/charts/' + encodeURIComponent(chart), label: '榜单' }
  } else if (
    row.kind === 'daily' ||
    row.kind === 'guess' ||
    row.kind === 'new' ||
    row.kind === 'new-tracks'
  ) {
    const kind = row.kind === 'new' ? 'new-tracks' : row.kind
    item = { id: kind + '-recommendations', to: '/discover/' + kind, label: '推荐' }
  } else if (id) item = { id, to: '/playlists/' + encodeURIComponent(id), label: '歌单' }
  return (
    item && {
      id: item.id,
      to: item.to,
      title: row.name,
      subtitle: item.label,
      coverUrl: row.img,
      book,
      playedAt: row.updatedAt,
    }
  )
}
