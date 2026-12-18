import { api, send } from './api'
import type { Track, UserPlaylist } from './types'

const importPath = '/library/playlist-import'
export const playlistImportSettingsPath = importPath + '/settings'
export const playlistWriteTimeout = 125_000

export interface PlaylistImportSettings {
  enabled: boolean
}

export type PlaylistImportTarget =
  { source: string; playlistId?: never } | { playlistId: string; source?: never }

export interface PlaylistImportPreview {
  token: string
  source: { id: string; source: string; value: string }
  title: string
  coverUrl: string
  total: number
  tracks: Track[]
  added: Track[]
  removed: Track[]
  addedCount: number
  removedCount: number
  duplicates: { id: string; title: string }[]
  partial: boolean
  warning?: string
  changed: boolean
}

export function previewPlaylistImport(target: PlaylistImportTarget, signal: AbortSignal) {
  return api<PlaylistImportPreview>(importPath + '/preview', {
    method: 'POST',
    body: JSON.stringify(target),
    signal,
    timeoutMs: playlistWriteTimeout,
  })
}

export function commitPlaylistImport(token: string, copy: boolean, signal: AbortSignal) {
  return api<UserPlaylist>(importPath + '/commit', {
    method: 'POST',
    body: JSON.stringify({ token, ...(copy && { copy: true }) }),
    signal,
    timeoutMs: playlistWriteTimeout,
  })
}

export function setPlaylistAutoUpdate(enabled: boolean, signal: AbortSignal) {
  return send<PlaylistImportSettings>(playlistImportSettingsPath, 'PATCH', { enabled }, signal)
}

const playlistProviders = new Set(['wy', 'tx', 'kw', 'kg', 'mg'])
export function canImportPlaylist(provider: string) {
  return playlistProviders.has(provider)
}
