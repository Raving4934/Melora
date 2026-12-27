import { backupObject, readAndroidBackup } from './android-sync-archive'
import type { SavedMusic } from './saved-music'
import type { Collection, Track } from './types'
import { trackKey } from './track-key'

export interface AndroidSong {
  source: string
  songmid: string
  name: string
  singer: string
  albumName: string
  albumId?: string
  img: string
  interval: string
  isBookChapter?: boolean
  hash?: string
  copyrightId?: string
  playedAt?: number
}

export interface AndroidCollection {
  name: string
  source: string
  img: string
  artist: string
  albumId?: string
  artistId?: string
  trackCount?: number
}

export interface AndroidPlaylist extends AndroidCollection {
  id: string
  description: string
  total: number
  kind?: string
}

export interface AndroidRecent extends AndroidPlaylist {
  queueId: string
  updatedAt: number
}

export interface AndroidOwnPlaylist {
  id: string
  name: string
  description: string
  songs: AndroidSong[]
  importSource?: { source: string; value: string }
  lastSyncedUids?: string[]
  excludedImportedUids?: string[]
  locallyAddedUids?: string[]
}

function parsePlaylistBinding(row: Record<string, unknown>) {
  if (row.importSource === undefined) return
  const link = backupObject(row.importSource)
  const source = required(provider(link.source))
  const value = required(str(link.value, 4096))
  if (!platformSupported(source) || value !== link.value) throw new Error('备份中的歌单来源无效')
  function uids(raw: unknown) {
    if (raw === undefined) return
    if (
      !Array.isArray(raw) ||
      raw.length > 10_000 ||
      !raw.every((id) => typeof id === 'string' && id.length <= 1024 && id.trim())
    )
      throw new Error('备份中的歌单更新记录无效')
    return raw as string[]
  }
  return {
    importSource: { source, value },
    lastSyncedUids: uids(row.lastSyncedUids),
    excludedImportedUids: uids(row.excludedImportedUids),
    locallyAddedUids: uids(row.locallyAddedUids),
  }
}

export type AndroidProgress = Record<string, string | number | boolean>

export interface AndroidBackup {
  version: 1
  library: {
    favorites: AndroidSong[]
    favoritePlaylists: AndroidPlaylist[]
    favoriteAlbums: AndroidCollection[]
    favoriteArtists: AndroidCollection[]
    playlists: AndroidOwnPlaylist[]
    recents: AndroidSong[]
    recentContainers: AndroidRecent[]
  }
  playbackProgress: AndroidProgress
}

export const platformSupported = (source: string) => ['kw', 'kg', 'wy', 'tx', 'mg'].includes(source)
const maxTimestamp = 253402300799999
export const backupTime = (value: unknown): number =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 && value <= maxTimestamp ? value : 0
const str = (value: unknown, max = 500): string =>
  typeof value === 'string' ? value.trim().slice(0, max) : ''
const identifier = (value: unknown): string =>
  typeof value === 'number' && Number.isSafeInteger(value) ? String(value) : str(value, 200)
const provider = (value: unknown) => str(value, 24)
const required = (value: string) => {
  if (!value) throw new Error('备份包含缺少标识或名称的条目')
  return value
}

function artwork(value: unknown) {
  const raw = str(value, 2050)
  if (!raw || raw.length > 2048) return ''
  try {
    const url = new URL(raw.startsWith('//') ? 'https:' + raw : raw)
    return ['https:', 'http:'].includes(url.protocol) && !url.username && !url.password ? url.href : ''
  } catch {
    return ''
  }
}

export function parseAndroidSong(value: unknown): AndroidSong {
  const row = backupObject(value)
  return {
    source: required(provider(row.source)),
    songmid: required(identifier(row.songmid)),
    name: str(row.name),
    singer: str(row.singer),
    albumName: str(row.albumName),
    albumId: identifier(row.albumId) || undefined,
    img: artwork(row.img),
    interval: str(row.interval, 16),
    isBookChapter: row.isBookChapter === true || undefined,
    hash: str(row.hash, 80) || undefined,
    copyrightId: identifier(row.copyrightId) || undefined,
    playedAt: backupTime(row.playedAt) || undefined,
  }
}

function parseCollection(value: unknown): AndroidCollection {
  const row = backupObject(value)
  return {
    name: required(str(row.name)),
    source: provider(row.source),
    img: artwork(row.img),
    artist: str(row.artist || row.author),
    artistId: identifier(row.artistId) || undefined,
    trackCount: Math.min(1_000_000_000, backupTime(row.trackCount)) || undefined,
    albumId: identifier(row.albumId) || undefined,
  }
}

function parsePlaylist(value: unknown): AndroidPlaylist {
  const row = backupObject(value)
  return {
    ...parseCollection(row),
    id: required(identifier(row.id)),
    kind: str(row.kind, 32) || undefined,
    description: str(row.description),
    total: Math.min(1_000_000, backupTime(row.total)),
  }
}

export async function parseAndroidBackup(file: Pick<Blob, 'size' | 'arrayBuffer'>): Promise<AndroidBackup> {
  return parseAndroidData(await readAndroidBackup(file))
}

export function parseAndroidData(root: Record<string, unknown>): AndroidBackup {
  if (root.version !== undefined && root.version !== 1 && root.version !== '1')
    throw new Error('不支持此版本的安卓备份')
  const value = root.library
  const library =
    value === undefined ? {} : backupObject(typeof value === 'string' ? JSON.parse(value) : value)
  const progress = root.playbackProgress === undefined ? {} : backupObject(root.playbackProgress)
  let remaining = 50_000
  function rows<T>(list: unknown, decode: (row: unknown) => T): T[] {
    if (list === undefined) return []
    if (!Array.isArray(list) || list.length > remaining) throw new Error('备份列表格式无效或含有过多条目')
    remaining -= list.length
    return list.map(decode)
  }
  const backup: AndroidBackup = {
    version: 1,
    library: {
      favorites: rows(library.favorites, parseAndroidSong),
      favoritePlaylists: rows(library.favoritePlaylists, parsePlaylist),
      favoriteAlbums: rows(library.favoriteAlbums, parseCollection),
      favoriteArtists: rows(library.favoriteArtists, parseCollection),
      playlists: rows(library.playlists, (value) => {
        const row = backupObject(value)
        return {
          id: required(identifier(row.id)),
          name: required(str(row.name)),
          description: str(row.description),
          songs: rows(row.songs, parseAndroidSong),
          ...parsePlaylistBinding(row),
        }
      }),
      recents: rows(library.recents, parseAndroidSong),
      recentContainers: rows(library.recentContainers, (value) => {
        const row = backupObject(value)
        return { ...parsePlaylist(row), queueId: str(row.queueId), updatedAt: backupTime(row.updatedAt) }
      }),
    },
    playbackProgress: {},
  }
  const progressKeys = Object.keys(progress)
  if (progressKeys.length > 50_000) throw new Error('备份中的听书断点过多')
  for (const key of progressKeys) {
    const item = progress[key]
    if (
      !/^(?:book|chapter|completed|kind|duration|updated):|^(?:kw|kg|tx|wy|mg)_/.test(key) ||
      key.length > 256
    )
      continue
    if (
      (key.startsWith('book:') && typeof item === 'string' && item.length <= 20_000) ||
      typeof item === 'boolean' ||
      (typeof item === 'number' && backupTime(item) === item)
    )
      backup.playbackProgress[key] = item
  }
  return backup
}

export function toWebBookId(source: string, input?: string) {
  const id = input?.replace(/^(?:kw:)?(?:book_album_)?/, '')
  return source === 'kw' && id && /^[1-9]\d{0,18}$/.test(id) ? 'kw:book_album_' + id : undefined
}

export function toWebTrack(song: AndroidSong): Track | undefined {
  if (!platformSupported(song.source)) return
  let id = song.songmid
  if (song.source === 'kg') id = (song.hash || id).toLowerCase()
  if (song.source === 'mg') id = song.copyrightId || id
  if (song.source === 'kw') id = id.replace(/^MUSIC_/, '')
  if (!safePlatformId(id) || (song.source === 'kg' && !/^[0-9a-f]{32}$/.test(id))) return
  const bookId = song.isBookChapter ? toWebBookId(song.source, song.albumId) : undefined
  if (song.isBookChapter && (!bookId || !/^[1-9]\d{0,18}$/.test(id))) return
  const parts = song.interval.split(':')
  const duration =
    parts.length >= 2 && parts.length <= 3 && parts.every((part) => /^\d{1,4}$/.test(part))
      ? Math.min(
          86_400,
          parts.reduce((total, part) => total * 60 + Number(part), 0),
        )
      : 0
  return {
    id: song.source + ':' + id,
    providerId: song.source,
    bookAlbumId: bookId?.slice('kw:book_album_'.length),
    title: song.name || id,
    artist: song.singer,
    album: song.albumName,
    coverUrl: song.img,
    duration,
    qualities: [],
    canDownload: false,
  }
}

export function androidUidAssignment(reserved: ReadonlyMap<string, string> = new Map()) {
  const assigned = new Map<string, string>()
  const occupied = new Set(reserved.keys())
  for (const [uid, key] of reserved) if (key && !assigned.has(key)) assigned.set(key, uid)
  return (key: string, preferredMid?: string) => {
    const existing = assigned.get(key)
    if (existing) return existing
    const match = /^(kw|kg|wy|tx|mg):([A-Za-z0-9_-]{1,100})(?:@([1-9]\d{0,18}))?$/.exec(key)
    if (!match) return
    const source = match[1]!
    const id = match[2]!
    const mid = preferredMid ?? (match[3] ? 'MUSIC_' + id : id)
    let uid = source + '_' + mid
    if (occupied.has(uid)) {
      // Android 文件按 source_songmid 区分条目。酷我客户端也接受带 MUSIC_ 的编号。
      const rid = mid.replace(/^MUSIC_/, '')
      const alternate = mid === rid ? 'kw_MUSIC_' + rid : 'kw_' + rid
      if (source !== 'kw' || !rid || !/^[1-9]\d{0,18}$/.test(rid) || occupied.has(alternate))
        throw new Error('安卓备份无法同时保存这些同号曲目，请保留原资料。')
      uid = alternate
    }
    assigned.set(key, uid)
    occupied.add(uid)
    return uid
  }
}

export type AndroidUidFor = ReturnType<typeof androidUidAssignment>

export function withAndroidSongUid<T extends AndroidSong>(song: T, uidFor: AndroidUidFor): T {
  const uid = uidFor(trackKey(toWebTrack(song)), song.songmid)
  return uid ? { ...song, songmid: uid.slice(song.source.length + 1) } : song
}

function safePlatformId(id: string) {
  return /^[A-Za-z0-9_-]{1,100}$/.test(id)
}

function webPlaylistPrefix(source: string) {
  return source === 'wy' ? 'wy:' : source === 'mg' ? 'mg:playlist:' : source + ':playlist_'
}

export function toWebPlaylistId(row: AndroidPlaylist): string | undefined {
  if (!platformSupported(row.source)) return
  const sourcePrefix = row.source + ':'
  const raw = row.id.startsWith(sourcePrefix) ? row.id.slice(sourcePrefix.length) : row.id
  if (row.kind === 'book' || raw.startsWith('book_album_')) return toWebBookId(row.source, raw)
  const candidate = raw.replace(/^playlist[_:]/, '')
  const id =
    row.source === 'kg'
      ? candidate.replace(/^id_/, '')
      : row.source === 'kw'
        ? candidate.replace(/^digest-8__/, '')
        : candidate
  if (/^[1-9]\d{0,18}$/.test(id)) return webPlaylistPrefix(row.source) + id
}

export function toAndroidPlaylistId(source: string, webId: string): string | undefined {
  if (!platformSupported(source)) return
  if (source === 'kw' && webId.startsWith('kw:book_album_')) return toWebBookId(source, webId)?.slice(3)
  const prefix = webPlaylistPrefix(source)
  if (!webId.startsWith(prefix)) return
  const raw = webId.slice(prefix.length)
  if (!/^[1-9]\d{0,18}$/.test(raw)) return
  if (source === 'kg') return 'id_' + raw
  if (source === 'kw') return 'digest-8__' + raw
  return raw
}

export function toAndroidTrack(
  track: Track,
  albumId?: string,
  original?: AndroidSong,
): AndroidSong | undefined {
  if (!platformSupported(track.providerId)) return
  const id = track.id.slice(track.providerId.length + 1)
  if (!safePlatformId(id) || !track.id.startsWith(track.providerId + ':')) return
  const seconds = Number.isFinite(track.duration) ? Math.max(0, Math.floor(track.duration)) : 0
  const bookId = toWebBookId(track.providerId, albumId) ?? toWebBookId(track.providerId, track.bookAlbumId)
  return {
    source: track.providerId,
    songmid: original?.songmid ?? id,
    name: track.title.slice(0, 500),
    singer: track.artist.slice(0, 500),
    albumName: track.album.slice(0, 500),
    albumId: bookId?.slice('kw:book_album_'.length) ?? original?.albumId,
    img: artwork(track.coverUrl),
    interval: String(Math.floor(seconds / 60)).padStart(2, '0') + ':' + String(seconds % 60).padStart(2, '0'),
    isBookChapter: !!bookId || original?.isBookChapter || undefined,
    hash: track.providerId === 'kg' ? id : undefined,
    copyrightId: track.providerId === 'mg' ? id : undefined,
  }
}

export function toAndroidPlaylist(row: Collection): AndroidPlaylist | undefined {
  const id = toAndroidPlaylistId(row.providerId, row.id)
  if (!id) return
  return {
    id,
    source: row.providerId,
    name: row.title,
    img: artwork(row.coverUrl),
    artist: row.artist || '',
    description: row.description,
    total: row.trackCount,
    kind: id.startsWith('book_album_') ? 'book' : undefined,
  }
}

// 聚合搜索保留各目录的原始 ID。网易云不带分类，咪咕用冒号，其余用下划线。
function musicPrefix(source: string, kind: SavedMusic['kind']) {
  if (source === 'wy') return 'wy:'
  return source + ':' + kind + (source === 'mg' ? ':' : '_')
}

export function catalogMusicId(item: SavedMusic) {
  const match = /^(wy|mg):(artist|album)_([A-Za-z0-9_-]+)$/.exec(item.id)
  return match && match[2] === item.kind ? musicPrefix(match[1], item.kind) + match[3] : item.id
}

export function toWebSavedMusic(row: AndroidCollection, kind: 'album' | 'artist') {
  if (!row.source) return
  const source = platformSupported(row.source) ? row.source : 'all'
  const id = kind === 'artist' ? row.artistId : row.albumId
  return {
    id: id
      ? musicPrefix(row.source, kind) + id
      : row.source + ':' + kind + '_' + encodeURIComponent(row.name + '\u0000' + row.artist),
    title: row.name,
    artist: row.artist,
    coverUrl: row.img,
    trackCount: row.trackCount ?? 0,
    source,
    kind,
  }
}

export function toAndroidSavedMusic(item: SavedMusic): AndroidCollection {
  const key = catalogMusicId(item)
  const boundary = key.indexOf(':')
  // 聚合筛选与实体来源分开，保留未知平台原有的来源。
  const source = item.source === 'all' && boundary > 0 ? key.slice(0, boundary) : item.source
  const prefix = musicPrefix(source, item.kind)
  const id = key.startsWith(prefix) && !key.includes('%00') ? key.slice(prefix.length) : undefined
  return {
    name: item.title,
    source,
    artist: item.kind === 'album' ? item.artist || '' : '',
    img: artwork(item.coverUrl),
    trackCount: item.trackCount || undefined,
    artistId: item.kind === 'artist' ? id : undefined,
    albumId: item.kind === 'album' ? id : undefined,
  }
}
