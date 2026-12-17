import { api } from './api'
import type { DavConfig } from './dav-address'

export type SharedDavConfig = Omit<DavConfig, 'password'> & { enabled: boolean; hasPassword: boolean }
export type SharedDavView = { config: SharedDavConfig | null; revision: string }
type DavChange = { config: DavConfig & { enabled: boolean } } | { enabled: boolean }

export function davGenerationHeaders(generation: string) {
  return { 'X-Melora-Data-Generation': generation }
}

export function getSharedDav(generation: string, signal: AbortSignal) {
  return api<SharedDavView>('/dav/config', { headers: davGenerationHeaders(generation), signal })
}

export function updateSharedDav(
  generation: string,
  revision: string,
  signal: AbortSignal,
  change?: DavChange,
) {
  return api<SharedDavView>('/dav/config', {
    method: change ? 'PUT' : 'DELETE',
    headers: davGenerationHeaders(generation),
    body: JSON.stringify({ revision, ...change }),
    signal,
  })
}
