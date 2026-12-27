import { exportAndroidSavedMusic } from './android-sync'
import {
  type AndroidBackup,
  type AndroidCollection,
  type AndroidRecent,
  type AndroidSong,
  parseAndroidData,
  parseAndroidSong,
  toAndroidSavedMusic,
  toWebBookId,
  toWebSavedMusic,
  toWebTrack,
} from './android-sync-format'
import { type AndroidBookProgress, exportBookRecords, mergeBookRecords } from './android-sync-progress'
import {
  clearBackupHistory,
  containerIdentity,
  latest,
  mergeBackupRecords,
  readBackupRecords,
  songIdentity,
} from './android-sync-records'
import { CLIENT_DATA_KEYS, readClientData, writeClientData } from './data-identity'
import { mergeSavedMusic, type SavedMusic } from './saved-music'

type Library = Pick<
  AndroidBackup['library'],
  'favoriteAlbums' | 'favoriteArtists' | 'recents' | 'recentContainers'
>
type Rows = Library & { books: AndroidBookProgress[] }
type Favorite = 'favoriteAlbums' | 'favoriteArtists'
type RecordField = keyof Rows

export interface DavRecordsReply {
  records: Partial<Rows>
  playlistLinks?: Record<string, string>
  historyGeneration?: number
}

export interface DavRecordChanges {
  records: Partial<Rows>
  playlistLinks?: Record<string, string>
  originals?: AndroidSong[]
  removed?: Partial<Pick<Rows, Favorite>>
  historyGeneration?: number
}

type Stamp = number | string
type Marks = Record<string, Stamp>
type Removal = { field: Favorite; row: AndroidCollection; revision: number }

interface Mirror {
  sent: Marks
  seen: Marks
  removals: Record<string, Removal>
  historyGeneration?: number
  legacyFavorites?: { connection: string; keys: string[] }
}

const storageKey = CLIENT_DATA_KEYS.davMirror
const fields: RecordField[] = ['favoriteAlbums', 'favoriteArtists', 'recents', 'recentContainers', 'books']
const emptyMirror = (): Mirror => ({ sent: {}, seen: {}, removals: {} })
function loadMirror(fallback: Mirror): Mirror {
  try {
    const raw = readClientData(storageKey)
    // 这是已成功写入本机的同步镜像。按字符数丢弃会让清空代际与离线删除同时失效。
    if (raw) {
      const parsed: Partial<Mirror> = JSON.parse(raw)
      if (parsed?.sent && parsed?.seen && parsed?.removals)
        return { ...parsed, sent: parsed.sent, seen: parsed.seen, removals: parsed.removals }
    }
  } catch {
    // 浏览器存储不可用时，仍可使用服务端同步状态和手动控制。
  }
  return fallback
}

function favoriteKey(field: Favorite, row: AndroidCollection) {
  return JSON.stringify([field, row.source, row.name, field === 'favoriteAlbums' ? row.artist : ''])
}

function recordMark<K extends RecordField>(field: K, row: Rows[K][number]): [string, number] {
  if (field === 'favoriteAlbums' || field === 'favoriteArtists')
    return [favoriteKey(field, row as AndroidCollection), 0]
  if (field === 'recents') {
    const entry = row as Library['recents'][number]
    return [field + ':' + songIdentity(entry), entry.playedAt ?? 0]
  }
  if (field === 'recentContainers') {
    const entry = row as Library['recentContainers'][number]
    return [field + ':' + containerIdentity(entry), entry.updatedAt]
  }
  const book = row as AndroidBookProgress
  return ['books:' + toWebBookId(book.song.source, book.song.albumId), book.updatedAt]
}

function unseen(marks: Marks, [key, value]: [string, Stamp]) {
  const before = marks[key]
  return typeof value === 'number' && typeof before === 'number' ? value > before : before !== value
}

function selectRecords(
  rows: Partial<Rows>,
  accept: <K extends RecordField>(field: K, row: Rows[K][number]) => boolean,
) {
  return {
    favoriteAlbums: (rows.favoriteAlbums ?? []).filter((row) => accept('favoriteAlbums', row)),
    favoriteArtists: (rows.favoriteArtists ?? []).filter((row) => accept('favoriteArtists', row)),
    recents: (rows.recents ?? []).filter((row) => accept('recents', row)),
    recentContainers: (rows.recentContainers ?? []).filter((row) => accept('recentContainers', row)),
    books: (rows.books ?? []).filter((row) => accept('books', row)),
  }
}

function observe(marks: Marks, rows: Partial<Rows>) {
  for (const field of fields)
    for (const row of rows[field] ?? []) {
      const mark = recordMark(field, row)
      if (unseen(marks, mark)) marks[mark[0]] = mark[1]
    }
}

function cleanLibrary(rows: Partial<Library>): Library {
  const parsed = parseAndroidData({ version: 1, library: rows }).library
  return {
    favoriteAlbums: parsed.favoriteAlbums.filter((row) => row.source && row.source !== 'local'),
    favoriteArtists: parsed.favoriteArtists.filter((row) => row.source && row.source !== 'local'),
    recents: parsed.recents.filter((row) => toWebTrack(row) && row.playedAt),
    recentContainers: parsed.recentContainers.filter(
      (row) => row.source && row.source !== 'local' && row.updatedAt,
    ),
  }
}

function collectLocal(derived: AndroidRecent[] | undefined) {
  const backup = derived ? readBackupRecords() : undefined
  const records = {
    ...cleanLibrary({
      ...exportAndroidSavedMusic(),
      recents: backup?.recents,
      recentContainers:
        backup && derived
          ? latest(backup.recentContainers, derived, containerIdentity, (row) => row.updatedAt).rows
          : [],
    }),
    books: exportBookRecords(),
  }
  // 导出仅补充安卓曾导入的曲目标识，避免重复读取服务端已有的收藏和歌单。
  return {
    records,
    playlistLinks: backup?.playlistLinks ?? {},
    originals: (backup?.originals ?? [])
      .map(parseAndroidSong)
      .filter((song) => toWebTrack(song) && ['kg', 'mg'].includes(song.source)),
  }
}

const originalKey = (song: AndroidSong) => 'original:' + songIdentity(song)
const linkKey = (id: string) => 'link:' + id
function savedFavoriteKey(item: SavedMusic) {
  const field = item.kind === 'album' ? 'favoriteAlbums' : 'favoriteArtists'
  return favoriteKey(field, toAndroidSavedMusic(item))
}

function applyPreview(rows: Rows, playlistLinks: Record<string, string>, removed: Set<string>) {
  mergeBackupRecords({
    recents: rows.recents,
    recentContainers: rows.recentContainers,
    originals: rows.recents.filter((row) => ['kg', 'mg'].includes(row.source)),
    playlistLinks,
  })
  mergeBookRecords(rows.books)
  mergeSavedMusic(
    [
      ...rows.favoriteAlbums.flatMap((row) => toWebSavedMusic(row, 'album') ?? []),
      ...rows.favoriteArtists.flatMap((row) => toWebSavedMusic(row, 'artist') ?? []),
    ],
    removed.size ? (item) => !removed.has(savedFavoriteKey(item)) : undefined,
  )
}

// 发送和应用均只记录成功项，旧响应不会把已移除的收藏重新加回来。
export function browserDavRecords() {
  let cached = loadMirror(emptyMirror())
  let persisted = true
  function save() {
    persisted = writeClientData(storageKey, JSON.stringify(cached))
  }

  function remove(item: SavedMusic) {
    const field = item.kind === 'album' ? 'favoriteAlbums' : 'favoriteArtists'
    const [clean] = cleanLibrary({ [field]: [toAndroidSavedMusic(item)] })[field]
    if (!clean) return
    const key = favoriteKey(field, clean)
    if (persisted) cached = loadMirror(cached)
    cached.removals[key] = {
      field,
      row: clean,
      revision: Math.max(Date.now(), (cached.removals[key]?.revision ?? 0) + 1),
    }
    cached.seen[key] = 0
    delete cached.sent[key]
    save()
  }

  function push(derived: AndroidRecent[] | undefined, connection: string | undefined) {
    if (persisted) cached = loadMirror(cached)
    const local = collectLocal(derived)
    const records = selectRecords(local.records, (field, row) => unseen(cached.sent, recordMark(field, row)))
    const originals = local.originals.filter((row) => unseen(cached.sent, [originalKey(row), row.songmid]))
    const links = Object.entries(local.playlistLinks).filter(
      ([id, value]) => typeof value === 'string' && unseen(cached.sent, [linkKey(id), value]),
    )
    const removed: Required<DavRecordChanges>['removed'] = {}
    const removals = Object.entries(cached.removals)
    for (const [key, { field, row }] of removals) {
      // 离线期间重新收藏，取消尚未发出的删除。
      if (local.records[field].some((item) => favoriteKey(field, item) === key)) {
        delete cached.removals[key]
        continue
      }
      const items = (removed[field] ??= [])
      items.push(row)
    }
    if (removals.length) save()
    const playlistLinks = Object.fromEntries(links)
    if (
      !Object.values(records).some((rows) => rows.length) &&
      !originals.length &&
      !links.length &&
      !Object.keys(removed).length
    )
      return undefined

    return {
      body: {
        records,
        ...(links.length ? { playlistLinks } : {}),
        ...(originals.length ? { originals } : {}),
        ...(Object.keys(removed).length ? { removed } : {}),
        historyGeneration: cached.historyGeneration,
      } satisfies DavRecordChanges,
      accept: (response: DavRecordsReply | undefined) => {
        if (persisted) cached = loadMirror(cached)
        observe(cached.sent, records)
        for (const row of originals) cached.sent[originalKey(row)] = row.songmid
        for (const [id, value] of links) cached.sent[linkKey(id)] = value
        for (const [key, item] of removals) {
          if (cached.removals[key]?.revision !== item.revision) continue
          delete cached.removals[key]
          // 删除确认使旧的添加回执失效。期间重新收藏的条目留待下次上传。
          delete cached.sent[key]
        }
        if (response) apply(response, connection)
        else save()
      },
    }
  }

  function apply(response: DavRecordsReply, connection: string | undefined) {
    const incoming = { ...cleanLibrary(response.records), books: response.records.books ?? [] }
    const legacy =
      cached.legacyFavorites?.connection === connection ? new Set(cached.legacyFavorites?.keys) : undefined
    const rows = selectRecords(incoming, (field, row) => {
      if (!unseen(cached.seen, recordMark(field, row))) return false
      if (!legacy || (field !== 'favoriteAlbums' && field !== 'favoriteArtists')) return true
      const item = row as AndroidCollection
      const identity = item.source + '_' + item.name + (field === 'favoriteAlbums' ? '_' + item.artist : '')
      return !legacy.has(JSON.stringify([field, identity]))
    })
    const links = response.playlistLinks ?? {}
    if (response.historyGeneration !== undefined) {
      if (cached.historyGeneration !== undefined && cached.historyGeneration !== response.historyGeneration) {
        clearBackupHistory()
        // 已清空的当前快照可能包含服务端合并的新记录。
        rows.recents = incoming.recents
        rows.recentContainers = incoming.recentContainers
      }
      cached.historyGeneration = response.historyGeneration
    }
    // 只清理服务端曾确认、现在已取消的收藏。未上传的旧浏览器记录仍需迁移。
    const removed = new Set<string>()
    for (const field of ['favoriteAlbums', 'favoriteArtists'] as const) {
      if (!Array.isArray(response.records[field])) continue
      const present = new Set(incoming[field].map((row) => favoriteKey(field, row)))
      for (const key of Object.keys(cached.seen)) {
        if (!key.startsWith('["' + field + '",') || present.has(key) || cached.removals[key]) continue
        if (key in cached.sent) removed.add(key)
        delete cached.seen[key]
        delete cached.sent[key]
      }
    }
    applyPreview(rows, links, removed)
    observe(cached.seen, incoming)
    const delivered = selectRecords(incoming, (field, row) => !cached.removals[recordMark(field, row)[0]])
    observe(cached.sent, delivered)
    for (const song of incoming.recents)
      if (['kg', 'mg'].includes(song.source)) cached.sent[originalKey(song)] = song.songmid
    for (const [id, value] of Object.entries(links)) cached.sent[linkKey(id)] = value
    save()
  }

  return {
    remove,
    push,
    rememberFavorites(connection: string, keys: string[]) {
      if (persisted) cached = loadMirror(cached)
      cached.legacyFavorites = { connection, keys }
      save()
    },
    pull(response: DavRecordsReply, connection: string | undefined) {
      if (persisted) cached = loadMirror(cached)
      apply(response, connection)
    },
  }
}
