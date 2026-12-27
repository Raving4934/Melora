import { useSyncExternalStore } from 'react'
import { catalogMusicId } from './android-sync-format'
import { notify } from '../stores/ui'
import {
  CLIENT_DATA_KEYS,
  clientDataStorageKey,
  currentDataSignal,
  readClientData,
  writeClientData,
} from './data-identity'

export type SavedMusic = {
  id: string
  title: string
  artist?: string
  coverUrl?: string
  trackCount: number
  source: string
  kind: 'artist' | 'album'
}

const storageKey = CLIENT_DATA_KEYS.savedMusic
const empty: SavedMusic[] = []
type SavedMusicListener = (removed?: SavedMusic) => void
const listeners = new Set<SavedMusicListener>()
let cachedRaw: string | null = null
let cachedItems = empty

export function isSavedMusic(value: unknown): value is SavedMusic {
  if (!value || typeof value !== 'object') return false
  const item = value as Partial<SavedMusic>
  return (
    (item.kind === 'artist' || item.kind === 'album') &&
    typeof item.id === 'string' &&
    !!item.id &&
    typeof item.title === 'string' &&
    !!item.title &&
    typeof item.source === 'string' &&
    !!item.source &&
    typeof item.trackCount === 'number' &&
    Number.isSafeInteger(item.trackCount) &&
    item.trackCount >= 0 &&
    (item.artist === undefined || typeof item.artist === 'string') &&
    (item.coverUrl === undefined || typeof item.coverUrl === 'string')
  )
}

function readItems() {
  const raw = readClientData(storageKey)
  if (raw !== cachedRaw) {
    cachedRaw = raw
    try {
      const value: unknown = raw ? JSON.parse(raw) : null
      // 旧版同步使用平台前缀，目录中又可能收藏过同一实体，按真实 ID 只保留最新一条。
      const seen = new Set<string>()
      cachedItems = Array.isArray(value)
        ? value.flatMap((item) => {
            if (!isSavedMusic(item)) return []
            const id = catalogMusicId(item)
            const key = item.kind + ':' + id
            if (seen.has(key)) return []
            seen.add(key)
            return [id === item.id ? item : { ...item, id }]
          })
        : empty
    } catch {
      cachedItems = empty
    }
  }
  return cachedItems
}

function getSnapshot() {
  try {
    return readItems()
  } catch {
    return empty
  }
}

export function subscribeSavedMusic(listener: SavedMusicListener) {
  let owner = currentDataSignal()
  const onIdentityChange = () => {
    owner = currentDataSignal()
    owner.addEventListener('abort', onIdentityChange, { once: true })
    listener()
  }
  const onStorage = (event: StorageEvent) => {
    if (event.key === null || event.key === storageKey || event.key === clientDataStorageKey(storageKey)) {
      listener()
    }
  }
  listeners.add(listener)
  owner.addEventListener('abort', onIdentityChange, { once: true })
  window.addEventListener('storage', onStorage)
  return () => {
    listeners.delete(listener)
    owner.removeEventListener('abort', onIdentityChange)
    window.removeEventListener('storage', onStorage)
  }
}

export function useSavedMusic(): SavedMusic[] {
  return useSyncExternalStore(subscribeSavedMusic, getSnapshot, () => empty)
}

export function readSavedMusic() {
  return readItems()
}

export function mergeSavedMusic(items: SavedMusic[], retain?: (item: SavedMusic) => boolean): number {
  if (!items.length && !retain) return 0
  const previous = readItems()
  const current = retain ? previous.filter(retain) : previous
  const key = (item: SavedMusic) =>
    JSON.stringify([item.kind, item.source, item.title, item.kind === 'album' ? item.artist || '' : ''])
  const names = new Set(current.map(key))
  const ids = new Set(current.map((item) => item.kind + ':' + item.id))
  const unseen = items.filter((item) => {
    const name = key(item)
    const id = item.kind + ':' + item.id
    if (names.has(name) || ids.has(id)) return false
    names.add(name)
    ids.add(id)
    return true
  })
  if (!unseen.length && previous.length === current.length) return 0
  if (!writeClientData(storageKey, JSON.stringify([...unseen, ...current])))
    throw new Error('无法保存收藏，请检查浏览器存储空间')
  listeners.forEach((listener) => listener())
  return unseen.length
}

export function toggleSavedMusic(item: SavedMusic): void {
  try {
    const current = readItems()
    const removed = current.find(({ id, kind }) => id === item.id && kind === item.kind)
    const next = removed ? current.filter((entry) => entry !== removed) : [item, ...current]
    if (writeClientData(storageKey, JSON.stringify(next))) {
      listeners.forEach((listener) => listener(removed))
      notify(removed ? '已取消收藏' : '已添加到我的收藏', 'success')
      return
    }
  } catch {
    // 读取失败时保留已保存的数据，避免把读不到的收藏当成空列表覆盖。
  }
  notify('无法更新收藏，请检查浏览器的存储权限或可用空间。', 'error')
}

export function savedMusicPath(item: SavedMusic): string {
  return `/search?q=${encodeURIComponent(item.title)}&type=track&source=${encodeURIComponent(item.source)}`
}
