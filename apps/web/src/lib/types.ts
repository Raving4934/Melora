import type { DataIdentity } from './data-identity'
export interface Track {
  year?: number
  bookAlbumId?: string
  id: string
  providerId: string
  title: string
  artist: string
  album: string
  duration: number
  coverUrl: string
  /** 平台逐首声明的目录音质。旧缓存缺失时不显示徽标。 */
  catalogQualities?: string[]
  /** 音源支持的请求档位，供播放和下载选择。 */
  qualities: string[]
  canDownload: boolean
}
export interface Collection {
  nextOffset?: number
  id: string
  providerId: string
  title: string
  artist?: string
  description: string
  coverUrl: string
  trackCount: number
  playCount?: number
  playCountLabel?: string
  category: string
  tracks?: Track[]
}
export interface UserPlaylist {
  id: string
  providerId: string
  title: string
  description: string
  coverUrl: string
  trackCount: number
  tracks?: Track[]
  createdAt: string
  updatedAt: string
  importSource?: { id?: string; source: string; value: string }
  lastSyncedIDs?: string[]
  excludedImportedIDs?: string[]
  locallyAddedIDs?: string[]
  lastSyncedAt?: string
  lastAttemptAt?: string
  syncWarning?: string
}
export interface LibrarySummary {
  favoriteTracks: number
  favoritePlaylists: number
  history: number
  historyTracks: number
  historyPlaylists: number
  historyAudiobooks: number
  userPlaylists: number
}
export type HistoryKind = 'track' | 'playlist' | 'audiobook'
export interface HistoryEntry {
  track: Track
  kind: HistoryKind
  contextId?: string
  playedAt: number
  playCount: number
  completedCount: number
  skipCount: number
  listenedMs: number
}
export interface StorageInfo {
  totalBytes: number
  availableBytes: number
  freeBytes: number
}
export interface StorageStatus {
  authorized: boolean
  configured: boolean
  authorizedRoot?: string
  authorizedRoots?: string[]
  authorizationSource?: 'fnos' | 'environment' | 'none'
  path?: string
  capacity?: StorageInfo
  error?: string
}
export interface StorageDirectory {
  name: string
  path: string
}
export interface StorageDirectories {
  path: string
  parent: string
  root: string
  roots: string[]
  directories: StorageDirectory[]
  truncated: boolean
}
export interface Provider {
  id: string
  name: string
  description: string
  enabled: boolean
  isDemo: boolean
  status: string
  capabilities: Record<'search' | 'charts' | 'playlists' | 'recommendations' | 'play' | 'download', boolean>
}
export interface AudioSpec {
  codec: string
  bitDepth?: number
  sampleRate?: number
  bitrateKbps?: number
}
export interface PlayInfo {
  trackId: string
  url: string
  mimeType: string
  expiresAt?: string
  direct: boolean
  quality?: string
  qualityReported?: boolean
  streamId?: string
  audioSpecId?: string
  audioSpec?: AudioSpec
  verifiedTier?: string
  sourceId?: string
  attemptedSources?: string[]
  pendingSources?: string[]
  resolvedTrack?: Track
}
export type DownloadMode = 'browser' | 'server'
export interface Settings {
  downloadMode?: DownloadMode
  fileNameFormat?: 'title-artist' | 'artist-title' | 'title'
  embedTags?: boolean
  autoSwitchSource?: boolean
  writeMetadata: boolean
  downloadRoot: string
  concurrency: number
  writeLyrics: boolean
  writeCover: boolean
  defaultQuality: string
  showDirect: boolean
}
export interface DownloadJob {
  fileNameFormat?: string
  writeLyrics?: boolean
  writeCover?: boolean
  embedTags?: boolean
  lyricsPath?: string
  coverPath?: string
  tagsWritten?: boolean
  writeMetadata?: boolean
  metadataPath?: string
  warning?: string
  id: string
  track: Track
  quality: string
  state: string
  bytesDone: number
  bytesTotal: number
  speed: number
  targetPath: string
  error?: string
  createdAt: string
  updatedAt: string
}
export interface SearchResult {
  page?: number
  pageSize?: number
  hasMore: boolean
  tracks: Track[]
  playlists: Collection[]
  total: number
  artists: { id: string; name: string; coverUrl: string; trackCount: number }[]
  albums: { id: string; title: string; artist: string; coverUrl: string; trackCount: number }[]
}
export interface LyricWord {
  /** 相对于歌曲起点的秒数。 */
  time: number
  end: number
  text: string
}
export interface LyricLine {
  time: number
  text: string
  words?: LyricWord[]
  /** 仅在播放时派生，不写回原歌词，也不参与逐字匹配。 */
  simulatedWords?: LyricWord[]
}
export interface Lyrics {
  plain?: string
  lines: LyricLine[]
  source: string
}
export interface Session {
  dataIdentity?: DataIdentity
  authenticated: boolean
  required: boolean
  authMode?: 'fnos'
  username?: string
  loginMethod?: 'token' | 'password'
  deployMode?: 'nas' | 'cloud'
  downloadMode?: DownloadMode
  serverDownloads?: boolean
  localMusicEnabled?: boolean
  localPlaybackEnabled?: boolean
  clientState?: boolean
  error?: string
}

export interface DiscoveryFeed {
  tracks: Track[]
  newTracks?: Track[]
  playlists: Collection[]
  personalized: boolean
  reason: string
  unavailableSources?: string[]
  issues?: { sourceId: string; scope: 'tracks' | 'playlists' | 'new-tracks'; code: string }[]
}

export interface BookSection {
  id: string
  title: string
  items: Collection[]
}
export interface BookChannel {
  id: string
  title: string
  sections: BookSection[]
}
export interface BookRankTag {
  id: string
  name: string
}
export interface BookRankTab {
  id: string
  name: string
  tags: BookRankTag[]
}
export interface BookHome {
  channels: BookChannel[]
  ranks: BookRankTab[]
}
export interface BookRankResult {
  tab: BookRankTab
  tagId: string
  page: number
  pageSize: number
  total: number
  items: Collection[]
}
export interface BookAlbum extends Collection {
  page: number
  pageSize: number
  total: number
}
