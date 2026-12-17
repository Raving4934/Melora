import { api } from './api'
import type { DavConfig } from './dav-address'
import type { DavRecordsReply } from './dav-records'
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
    merge: (revision: string, records: object, keepalive = false) => {
      const body = JSON.stringify({ revision, ...records })
      return api<DavRecordsReply>('/dav/records', {
        method: 'POST',
        headers: { 'X-Melora-Data-Generation': generation },
        signal,
        body,
        keepalive: keepalive && new TextEncoder().encode(body).length < 60 * 1024,
      })
    },
  }
}
