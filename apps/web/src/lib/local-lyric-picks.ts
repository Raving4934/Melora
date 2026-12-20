import { idPath, queryClient } from './api'
import { CLIENT_DATA_KEYS, readClientData, writeClientData } from './data-identity'
import type { Track } from './types'

const key = CLIENT_DATA_KEYS.localLyricPicks
export type LyricPick = Pick<Track, 'id' | 'title' | 'artist'>

// 只保存版本标识和摘要，歌词正文继续使用播放器的查询缓存。
function readPicks(): Record<string, LyricPick> {
  try {
    const raw = readClientData(key)
    if (!raw || raw.length > 256 * 1024) return {}
    const parsed = JSON.parse(raw)
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) return parsed
  } catch {
    // 浏览器存储不可用时仍允许在本次播放中选择。
  }
  return {}
}

export function readLyricPick(localId: string): LyricPick | null {
  const pick = readPicks()[localId]
  return typeof pick?.id === 'string' &&
    /^[a-z0-9_.-]+:[a-z0-9_.:-]+$/i.test(pick.id) &&
    pick.id.length <= 512 &&
    typeof pick.title === 'string' &&
    typeof pick.artist === 'string'
    ? pick
    : null
}

export function lyricPickKey(localId: string) {
  return ['/local-music/' + idPath(localId) + '/selection']
}

export function saveLyricPick(localId: string, pick: LyricPick | null) {
  queryClient.setQueryData(lyricPickKey(localId), pick)
  const entries = readPicks()
  if (pick) entries[localId] = pick
  else {
    if (!Object.hasOwn(entries, localId)) return true
    delete entries[localId]
  }
  const encoded = JSON.stringify(entries)
  return encoded.length <= 256 * 1024 && writeClientData(key, encoded)
}
