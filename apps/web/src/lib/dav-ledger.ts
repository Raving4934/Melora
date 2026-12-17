import { backupObject } from './android-sync-archive'
import { oldRecord as davLegacyFilename, recordName as davReplicaNamePattern } from './dav-address'
import {
  backupTime,
  parseAndroidData,
  parseAndroidSong,
  toWebPlaylistId,
  toWebTrack,
  type AndroidBackup,
  type AndroidPlaylist,
  type AndroidProgress,
} from './android-sync-format'

export const libraryFields = [
  'favorites',
  'recents',
  'favoritePlaylists',
  'favoriteAlbums',
  'favoriteArtists',
  'recentContainers',
  'playlists',
] as const

export type RecordField = (typeof libraryFields)[number] | 'books'
type RowField = RecordField | 'songs'
export type RecordRow = Record<string, unknown>
export type RecordClock = Record<string, number>

export interface RecordEdit {
  field: RecordField
  id: string
  clock: RecordClock
  ancestor: RecordClock
  before: RecordRow | null
  value: RecordRow | null
  decision: boolean
  rewind: [string, number] | null
  deletedPlaybackTime: number
}

export interface RecordReplica {
  device: string
  sequence: number
  clearedAt: number
  historyFloor: Partial<Record<RecordField, number>>
  edits: RecordEdit[]
}

export const davActorPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/
export const davLegacyPrefix = '00000000-0000-0000-'
export { davReplicaNamePattern, davLegacyFilename }
const maxBytes = 16 * 1024 * 1024
const tokenBudget = 500_000
const materializedTokenBudget = 2_000_000
const timestampMaximum = 253402300799999
export const historyFields = {
  recents: { time: 'playedAt', limit: 100 },
  recentContainers: { time: 'updatedAt', limit: 30 },
} as const
const privateFields = new Set(['uri', 'localuri', 'localpath', 'filepath', 'relativepath'])
const displayFields = new Set([
  'name',
  'title',
  'singer',
  'artist',
  'album',
  'albumname',
  'description',
  'desc',
  'subtitle',
  'alias',
])
const localValue = /^(?:content:|file:|android\.resource:|\/storage\/|\/sdcard\/|\/mnt\/|\/data\/)/i

function invalid(): never {
  throw new Error('WebDAV 同步记录格式无效')
}

function array(value: unknown): unknown[] {
  return Array.isArray(value) ? value : invalid()
}

function integer(value: unknown, low = 0, high = Number.MAX_SAFE_INTEGER): number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= low && value <= high
    ? value
    : invalid()
}

function string(value: unknown) {
  if (typeof value !== 'string') return invalid()
  return value
}

function optionalString(value: unknown) {
  if (typeof value === 'string' || typeof value === 'number') return String(value)
  return ''
}

function requiredId(value: unknown, numeric = false) {
  if (typeof value !== 'string' && (!numeric || typeof value !== 'number')) return invalid()
  const name = String(value)
  return name.trim() && name.length <= 4096 ? name : invalid()
}

function isRecordField(field: string): field is RecordField {
  return field === 'books' || (libraryFields as readonly string[]).includes(field)
}

export function historyFor(field: RecordField) {
  return field === 'recents' || field === 'recentContainers' ? historyFields[field] : undefined
}

export function historyTime(field: RecordField, row: RecordRow | null) {
  const history = historyFor(field)
  return history && row ? backupTime(row[history.time]) : 0
}

export function hasClock(clock: RecordClock, ancestor: RecordClock) {
  return Object.entries(ancestor).every(([device, sequence]) => (clock[device] ?? 0) >= sequence)
}

function parseClock(value: unknown): RecordClock {
  const entries = Object.entries(backupObject(value))
  if (entries.length > 512) return invalid()
  return Object.fromEntries(
    entries.map(([device, sequence]) => {
      if (!davActorPattern.test(device)) return invalid()
      return [device, integer(sequence, 1)]
    }),
  )
}

export function editKey(field: RecordField, id: string) {
  return JSON.stringify([field, id])
}

export function rowKey(field: RowField, row: RecordRow) {
  if (field === 'books') {
    const song = backupObject(row.song)
    const source = requiredId(song.source)
    requiredId(song.songmid, true)
    const rawAlbumId = requiredId(song.albumId, true).trim()
    const id = source === 'kw' ? rawAlbumId.replace(/^kw:/, '').replace(/^book_album_/, '') : rawAlbumId
    if (!id || song.isBookChapter !== true) return invalid()
    return `${source.length}:${source}:${id}`
  }
  const source = optionalString(row.source)
  switch (field) {
    case 'favorites':
    case 'recents':
    case 'songs':
      return `${requiredId(row.source)}_${requiredId(row.songmid, true)}`
    case 'favoritePlaylists':
      requiredId(row.name)
      return `${source}_${requiredId(row.id, true)}`
    case 'favoriteAlbums':
      return `${source}_${requiredId(row.name)}_${optionalString(row.artist)}`
    case 'favoriteArtists':
      return `${source}_${requiredId(row.name)}`
    case 'recentContainers': {
      requiredId(row.name)
      const kind = optionalString(row.kind)
      return `${kind.length}:${kind}:${source.length}:${source}:${requiredId(row.id, true)}`
    }
    case 'playlists':
      requiredId(row.name)
      return requiredId(row.id)
  }
}

export function canonicalRowKey(field: RowField, row: RecordRow) {
  if (field === 'favorites' || field === 'recents' || field === 'songs') {
    const track = toWebTrack(parseAndroidSong(row))
    if (track) return track.id
  }
  if (field === 'favoritePlaylists') {
    const normalized = toWebPlaylistId({
      ...row,
      id: optionalString(row.id),
      source: optionalString(row.source),
    } as unknown as AndroidPlaylist)
    if (normalized) return normalized
  }
  return rowKey(field, row)
}

export function rowSongs(row: RecordRow) {
  return array(row.songs).map(backupObject)
}

export function sameJSON(left: unknown, right: unknown): boolean {
  if (left === right) return true
  if (Array.isArray(left)) {
    return (
      Array.isArray(right) &&
      left.length === right.length &&
      left.every((value, index) => sameJSON(value, right[index]))
    )
  }
  if (!left || !right || typeof left !== 'object' || typeof right !== 'object' || Array.isArray(right))
    return false
  const keys = Object.keys(left)
  const first = left as RecordRow
  const second = right as RecordRow
  return (
    keys.length === Object.keys(right).length &&
    keys.every((key) => Object.hasOwn(second, key) && sameJSON(first[key], second[key]))
  )
}

class DavSizeLimit extends Error {
  constructor() {
    super('WebDAV 同步记录超出大小限制')
  }
}

function structure(value: unknown, maxTokens: number) {
  let tokens = maxTokens
  function visit(node: unknown, depth: number) {
    if (depth > 64 || --tokens < 0) throw new DavSizeLimit()
    if (Array.isArray(node)) {
      for (const entry of node) visit(entry, depth + 1)
    } else if (node && typeof node === 'object') {
      for (const entry of Object.values(node)) {
        --tokens
        visit(entry, depth + 1)
      }
    }
  }
  visit(value, 0)
}

// 对齐 RecordSyncMerge.project 的可移植性约束，避免上传本地路径或 URI。
function portableValue(value: unknown, field: string): unknown {
  if (
    typeof value === 'string' &&
    !displayFields.has(field.toLowerCase()) &&
    localValue.test(value.trimStart())
  )
    return undefined
  if (Array.isArray(value))
    return value.map((item) => portableValue(item, field)).filter((item) => item !== undefined)
  if (value && typeof value === 'object') return portableRow(value as RecordRow)
  return value
}

function portableRow(row: RecordRow, field?: RowField) {
  const entries = Object.entries(row).filter(
    ([key]) =>
      !privateFields.has(key.toLowerCase()) &&
      (key !== 'playedAt' || field === undefined || field === 'recents'),
  )
  return Object.fromEntries(
    entries.map(([key, value]) => [key, portableValue(value, key)]).filter(([, item]) => item !== undefined),
  )
}

function validateRow(field: RecordField, row: RecordRow) {
  const id = rowKey(field, row)
  if (row.source === 'local') return invalid()
  if (field === 'books') {
    const song = backupObject(row.song)
    if (!sameJSON(song, portableRow(song, 'songs')) || song.source === 'local') return invalid()
    integer(row.positionMs)
    integer(row.durationMs)
    integer(row.updatedAt, 0, timestampMaximum)
    if (typeof row.completed !== 'boolean' || Object.keys(row).length !== 5) return invalid()
  } else if (field === 'playlists') {
    const ids = new Set<string>()
    for (const song of rowSongs(row)) {
      const id = rowKey('songs', song)
      if (ids.has(id) || song.source === 'local' || !sameJSON(song, portableRow(song, 'songs')))
        return invalid()
      ids.add(id)
    }
    if (row.importSource !== undefined) {
      const binding = backupObject(row.importSource)
      requiredId(binding.source)
      requiredId(binding.value)
    }
    for (const key of ['lastSyncedUids', 'excludedImportedUids', 'locallyAddedUids']) {
      if (row[key] === undefined) continue
      for (const uid of array(row[key])) if (string(uid).startsWith('local_')) return invalid()
    }
  } else {
    if (!sameJSON(row, portableRow(row, field))) return invalid()
    const history = historyFor(field)
    if (history && Object.hasOwn(row, history.time)) integer(row[history.time], 0, timestampMaximum)
  }
  return id
}

function expandBefore(row: RecordRow, after: RecordRow | null, version: number) {
  if (version === 2) {
    const references = rowSongs(row)
    const packed = references[0]?.meloraRecordAncestorSongs
    if (packed === undefined) return row
    const songs = array(JSON.parse(string(packed))).map(backupObject)
    structure(songs, tokenBudget)
    if (references.length !== songs.length) return invalid()
    if (references.some((reference, index) => rowKey('songs', reference) !== rowKey('songs', songs[index]!)))
      return invalid()
    return { ...row, songs }
  }
  const references = array(version === 3 ? JSON.parse(string(row.songs)) : row.songs)
  structure(references, materializedTokenBudget)
  const current = after ? rowSongs(after) : []
  return {
    ...row,
    songs: references.map((entry) =>
      typeof entry === 'number' ? current[integer(entry, 0, current.length - 1)] : backupObject(entry),
    ),
  }
}

async function decompressRows(payload: string) {
  const stored = atob(payload)
  const bytes = Uint8Array.from(stored, (character) => character.charCodeAt(0))
  if (typeof DecompressionStream === 'undefined') throw new Error('当前浏览器无法解压新版安卓同步记录')
  const reader = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('gzip')).getReader()
  const decoder = new TextDecoder('utf-8', { fatal: true })
  const chunks: string[] = []
  let size = 0
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      size += value.byteLength
      if (size > maxBytes) throw new Error('WebDAV 同步记录超出大小限制')
      chunks.push(decoder.decode(value, { stream: true }))
    }
    return array(JSON.parse(chunks.join('') + decoder.decode()))
  } finally {
    await reader.cancel().catch(() => {})
  }
}

export class IncompleteDavReplica extends Error {
  constructor() {
    super('设备记录尚未完整上传')
  }
}

function recordBytes(text: string) {
  if (text.length > maxBytes) throw new DavSizeLimit()
  const bytes = new TextEncoder().encode(text)
  if (bytes.byteLength > maxBytes) throw new DavSizeLimit()
  return bytes
}

async function digest(text: string) {
  const bytes = recordBytes(text)
  if (!globalThis.crypto?.subtle) throw new Error('请通过 HTTPS 或本机地址打开网页，以便校验同步记录')
  const hash = new Uint8Array(await globalThis.crypto.subtle.digest('SHA-256', bytes))
  return Array.from(hash, (byte) => byte.toString(16).padStart(2, '0')).join('')
}

function libraryRowBudget() {
  let library = 50_000
  let books = 10_000
  return (field: RecordField, row: RecordRow) => {
    if (field === 'books') books--
    else library--
    if (field === 'playlists') {
      for (const key of ['songs', 'lastSyncedUids', 'excludedImportedUids', 'locallyAddedUids']) {
        if (Array.isArray(row[key])) library -= row[key].length
      }
    }
    if (library < 0 || books < 0) throw new Error('WebDAV 同步记录超出条目限制')
  }
}

export async function decodeDavReplica(filename: string, text: string): Promise<RecordReplica> {
  const match = davReplicaNamePattern.exec(filename)
  if (!match) return invalid()
  const hash = await digest(text)
  let value: unknown
  try {
    value = JSON.parse(text)
  } catch {
    if (hash !== match[3]) throw new IncompleteDavReplica()
    return invalid()
  }
  if (hash !== match[3]) throw new Error('WebDAV 同步记录校验失败')
  const document = backupObject(value)
  structure(document, tokenBudget)
  const version = integer(document.version, 2)
  if (version > 4) throw new Error('设备记录版本不受支持，请升级乐屿后再同步')
  const device = string(document.device)
  const sequence = integer(document.sequence, 1)
  if (device !== match[1] || String(sequence) !== match[2]) return invalid()
  const clearedAt = integer(document.clearedAt, 0, timestampMaximum)
  const historyFloor = Object.fromEntries(
    Object.entries(backupObject(document.historyFloor)).map(([field, time]) => {
      if (field !== 'recents' && field !== 'recentContainers') return invalid()
      return [field, integer(time, 1, timestampMaximum)]
    }),
  )
  const rows = version === 4 ? await decompressRows(string(document.edits)) : array(document.edits)
  if (version === 4) structure(rows, materializedTokenBudget)
  if (rows.length > 60_000) throw new Error('WebDAV 同步记录超出条目限制')

  const keys = new Set<string>()
  const beforeBudget = libraryRowBudget()
  const afterBudget = libraryRowBudget()
  const edits = rows.map((value): RecordEdit => {
    const tuple = array(value)
    const field = string(tuple[0])
    if (tuple.length !== 9 || !isRecordField(field) || typeof tuple[6] !== 'boolean') return invalid()
    const id = requiredId(tuple[1])
    const key = editKey(field, id)
    if (keys.has(key)) return invalid()
    keys.add(key)
    const clock = parseClock(tuple[2])
    const ancestor = parseClock(tuple[3])
    const revision = integer(clock[device], 1, sequence)
    if (!hasClock(clock, ancestor) || revision <= (ancestor[device] ?? 0)) return invalid()
    const valueAfter = tuple[5] === null ? null : backupObject(tuple[5])
    if (valueAfter) {
      if (validateRow(field, valueAfter) !== id) return invalid()
      afterBudget(field, valueAfter)
    }
    let before = tuple[4] === null ? null : backupObject(tuple[4])
    if (before && field === 'playlists') before = expandBefore(before, valueAfter, version)
    if (before) {
      if (validateRow(field, before) !== id) return invalid()
      beforeBudget(field, before)
    }
    let rewind: RecordEdit['rewind'] = null
    if (tuple[7] !== null) {
      const stamp = array(tuple[7])
      if (stamp.length !== 2 || field !== 'books' || !valueAfter) return invalid()
      const origin = string(stamp[0])
      rewind = [origin, integer(stamp[1], 1, clock[origin] ?? 0)]
    }
    const deletedPlaybackTime = integer(tuple[8], 0, timestampMaximum)
    if (deletedPlaybackTime && (!historyFor(field) || valueAfter)) return invalid()
    return {
      field,
      id,
      clock,
      ancestor,
      before,
      value: valueAfter,
      decision: tuple[6],
      rewind,
      deletedPlaybackTime,
    }
  })
  return { device, sequence, clearedAt, historyFloor, edits }
}

function compactBefore(edit: RecordEdit, version: number) {
  if (version === 2 || edit.field !== 'playlists' || !edit.before) return edit.before
  const after = edit.value ? rowSongs(edit.value) : []
  const indexes = new Map(after.map((row, index) => [rowKey('songs', row), index]))
  const songs = rowSongs(edit.before).map((song) => {
    const index = indexes.get(rowKey('songs', song))
    return index !== undefined && sameJSON(after[index], song) ? index : song
  })
  return { ...edit.before, songs: version === 3 ? JSON.stringify(songs) : songs }
}

async function compressRows(rows: unknown[]) {
  structure(rows, materializedTokenBudget)
  if (typeof CompressionStream === 'undefined') throw new Error('当前浏览器无法压缩大型 WebDAV 同步记录')
  const packed = new Blob([recordBytes(JSON.stringify(rows))])
    .stream()
    .pipeThrough(new CompressionStream('gzip'))
  const bytes = new Uint8Array(await new Response(packed).arrayBuffer())
  const chars: string[] = []
  for (let index = 0; index < bytes.length; index += 32_768)
    chars.push(String.fromCharCode(...bytes.subarray(index, index + 32_768)))
  return btoa(chars.join(''))
}

async function encodeVersion(replica: RecordReplica, version: number) {
  const rows = replica.edits.map((edit) => [
    edit.field,
    edit.id,
    edit.clock,
    edit.ancestor,
    compactBefore(edit, version),
    edit.value,
    edit.decision,
    edit.rewind,
    edit.deletedPlaybackTime,
  ])
  const document = {
    version,
    device: replica.device,
    sequence: replica.sequence,
    clearedAt: replica.clearedAt,
    historyFloor: replica.historyFloor,
    edits: version === 4 ? await compressRows(rows) : rows,
  }
  structure(document, tokenBudget)
  const text = JSON.stringify(document)
  const name = `melora-records-v2-${replica.device}-${replica.sequence}-${await digest(text)}.json`
  await decodeDavReplica(name, text)
  return { name, text }
}

export async function encodeDavReplica(replica: RecordReplica) {
  for (const version of [2, 3]) {
    try {
      return await encodeVersion(replica, version)
    } catch (error) {
      if (!(error instanceof DavSizeLimit)) throw error
    }
  }
  return encodeVersion(replica, 4)
}

export function decodeLegacyRows(text: string) {
  if (text.length > maxBytes || new TextEncoder().encode(text).length > maxBytes)
    throw new Error('WebDAV 同步记录超出大小限制')
  const body = backupObject(JSON.parse(text))
  structure(body, tokenBudget)
  if (body.version !== 1) throw new Error('旧同步记录版本不受支持')
  const library = backupObject(body.library)
  const fields = new Map<RecordField, RecordRow[]>()
  for (const field of libraryFields) fields.set(field, array(library[field]).map(backupObject))
  fields.set('books', array(body.books).map(backupObject))
  const clearedAt = Object.hasOwn(library, 'historyClearedAt')
    ? integer(library.historyClearedAt, 0, timestampMaximum)
    : 0
  for (const [field, rows] of fields) for (const row of rows) validateRow(field, row)
  return { fields, clearedAt }
}

function bookRowsFromBackup(progress: AndroidProgress) {
  const rows: RecordRow[] = []
  for (const [pointer, raw] of Object.entries(progress)) {
    if (!pointer.startsWith('book:') || typeof raw !== 'string') continue
    const parsed = backupObject(JSON.parse(raw))
    const song = portableRow(backupObject(parsed.raw), 'songs')
    const id = rowKey('books', { song })
    const uid = rowKey('songs', song)
    if (pointer !== 'book:' + id || parsed.uid !== uid) return invalid()
    const key = progress['kind:' + uid] === 1 ? 'chapter:' + uid : uid
    rows.push({
      song,
      positionMs: progress['completed:' + uid] === true ? 0 : backupTime(progress[key]),
      durationMs: backupTime(progress['duration:' + key]),
      completed: progress['completed:' + uid] === true,
      updatedAt: backupTime(progress['updated:' + pointer]),
    })
  }
  return rows
}

export function projectBackup(backup: AndroidBackup) {
  const fields = new Map<RecordField, RecordRow[]>()
  for (const field of libraryFields) {
    const rows = backup.library[field].map(backupObject).filter((row) => row.source !== 'local')
    if (field !== 'playlists') {
      fields.set(
        field,
        rows.map((row) => portableRow(row, field)),
      )
      continue
    }
    fields.set(
      field,
      rows.map((row) => ({
        id: row.id,
        name: row.name,
        songs: rowSongs(row)
          .filter((song) => song.source !== 'local')
          .map((song) => portableRow(song, 'songs')),
      })),
    )
  }
  fields.set('books', bookRowsFromBackup(backup.playbackProgress))
  return fields
}

export function backupFromRows(rows: ReadonlyMap<RecordField, RecordRow[]>) {
  const library = Object.fromEntries(libraryFields.map((field) => [field, rows.get(field) ?? []]))
  const playbackProgress: AndroidProgress = {}
  for (const row of rows.get('books') ?? []) {
    const song = parseAndroidSong(row.song)
    const uid = rowKey('songs', backupObject(row.song))
    const pointer = 'book:' + rowKey('books', row)
    playbackProgress[pointer] = JSON.stringify({ uid, raw: song })
    playbackProgress['updated:' + pointer] = backupTime(row.updatedAt)
    playbackProgress['kind:' + uid] = 2
    playbackProgress['duration:' + uid] = backupTime(row.durationMs)
    playbackProgress[uid] = backupTime(row.positionMs)
    if (row.completed === true) playbackProgress['completed:' + uid] = true
  }
  return parseAndroidData({ version: 1, library, playbackProgress })
}
