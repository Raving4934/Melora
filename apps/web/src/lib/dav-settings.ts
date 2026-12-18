import { api } from './api'
import type { DavConfig } from './dav-address'
import type { DavRecordChanges, DavRecordsReply } from './dav-records'
import type { HistoryEntry } from './types'

export type SharedDavConfig = Omit<DavConfig, 'password'> & { enabled: boolean; hasPassword: boolean }

export interface SharedDavView {
  config: SharedDavConfig | null
  revision: string
  status: {
    busy: boolean
    problem: boolean
    message: string
    dataVersion: string
    lastSync?: number
  }
}

type DavChange = { config: DavConfig & { enabled: boolean } } | { enabled: boolean }

export function davAPI(generation: string, signal: AbortSignal) {
  const send = <T>(path: string, method: string, body?: unknown, timeoutMs?: number) =>
    api<T>('/dav/' + path, {
      method,
      headers: { 'X-Melora-Data-Generation': generation },
      signal,
      body: body === undefined ? undefined : JSON.stringify(body),
      timeoutMs,
    })

  return {
    config: () => send<SharedDavView>('config', 'GET'),
    update: (revision: string, change?: DavChange) =>
      send<SharedDavView>('config', change ? 'PUT' : 'DELETE', { revision, ...change }),
    test: (revision: string, config: DavConfig) => send('test', 'POST', { revision, config }, 28_000),
    sync: (revision: string) => send<SharedDavView>('sync', 'POST', { revision }),
    records: () => send<DavRecordsReply>('records', 'GET'),
    history: () => api<HistoryEntry[]>('/library/history/entries', { signal }),
    merge: (revision: string, changes: DavRecordChanges, keepalive = false) => {
      const body = JSON.stringify({ revision, ...changes })
      const headers = new Headers({ 'X-Melora-Data-Generation': generation })
      if (
        changes.records.books?.length &&
        !changes.removed &&
        !changes.playlistLinks &&
        !changes.originals &&
        !changes.records.recents?.length &&
        !changes.records.recentContainers?.length &&
        !changes.records.favoriteAlbums?.length &&
        !changes.records.favoriteArtists?.length
      )
        headers.set('Prefer', 'return=minimal')
      return api<DavRecordsReply | undefined>('/dav/records', {
        method: 'POST',
        headers,
        signal,
        body,
        keepalive: keepalive && new TextEncoder().encode(body).length < 60 * 1024,
      })
    },
  }
}
