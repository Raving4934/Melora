import { useMemo } from 'react'
import { useQuery } from '@tanstack/react-query'
import { api, queryClient } from './api'
import { currentDataSignal } from './data-identity'
import type { AudioSpec, Session, Track } from './types'

const path = '/local-music/matches'
const lifetime = 60_000
let libraryRevision = 0
export type LocalMatch = { id: string; audioSpec?: AudioSpec }
type MatchResponse = { matches: Record<string, LocalMatch>; scanning?: boolean }
type Batch = {
  checkedAt: number
  scanning: boolean
  songs: Map<string, string>
  matches: Map<string, LocalMatch>
}
const empty: ReadonlyMap<string, LocalMatch> = new Map()

function eligible(track: Track) {
  return (
    !track.bookAlbumId &&
    /^(kw|kg|wy|tx|mg)$/.test(track.providerId) &&
    track.id.startsWith(track.providerId + ':') &&
    !track.id.startsWith('kw:book_')
  )
}

export function canMatchLocal(track: Track) {
  return (
    eligible(track) && queryClient.getQueryData<Session>(['/auth/session'])?.localPlaybackEnabled === true
  )
}

// 不传封面、播放地址或音源信息。相同平台 ID 的元数据也可能在补全后改变。
function identity({ id, providerId, title, artist, album, duration }: Track) {
  return {
    id,
    json: JSON.stringify({ id, providerId, title, artist, album, duration: Math.round(duration || 0) }),
  }
}

type Song = ReturnType<typeof identity>

function recentBatch(id: string) {
  let recent: Batch | undefined
  const cutoff = Date.now() - lifetime
  for (const [, batch] of queryClient.getQueriesData<Batch>({ queryKey: [path] })) {
    if (!batch || batch.scanning || batch.checkedAt <= cutoff || !batch.songs.has(id)) continue
    if (!recent || batch.checkedAt >= recent.checkedAt) recent = batch
  }
  return recent
}

async function lookup(songs: Song[], signal: AbortSignal, timeoutMs?: number): Promise<Batch> {
  const matches = new Map<string, LocalMatch>()
  const checked = new Map<string, string>()
  // 歌单分页会反复发布越来越长的列表。复用前一批的有效结果，不延长其寿命。
  const previous = songs.length > 1 ? recentBatch(songs[0]!.id) : undefined
  if (previous) {
    songs = songs.filter(({ id, json }) => {
      if (previous.songs.get(id) !== json) return true
      checked.set(id, json)
      const match = previous.matches.get(id)
      if (match) matches.set(id, match)
      return false
    })
  }
  const checkedAt = checked.size ? previous!.checkedAt : Date.now()
  // 受服务端 64 KiB 请求上限约束，长歌单分批处理，避免并发冲击网关。
  const encoder = new TextEncoder()
  for (let i = 0; i < songs.length;) {
    const chunk: Song[] = []
    let bytes = 0
    while (i < songs.length && chunk.length < 100) {
      const entry = songs[i]!
      const size = encoder.encode(entry.json).length + 1
      if (size > 60_000) {
        i++
        continue
      }
      if (bytes + size > 60_000) break
      bytes += size
      chunk.push(entry)
      i++
    }
    if (!chunk.length) continue
    const response = await api<MatchResponse>(path, {
      method: 'POST',
      body: '{"tracks":[' + chunk.map((s) => s.json).join(',') + ']}',
      signal,
      timeoutMs,
    })
    if (response.scanning) return { checkedAt: Date.now(), scanning: true, songs: checked, matches }
    for (const { id, json } of chunk) {
      checked.set(id, json)
      const match = response.matches[id]
      if (match && /^local:[0-9a-f]{64}$/.test(match.id)) matches.set(id, match)
    }
  }
  return { checkedAt, scanning: false, songs: checked, matches }
}

export function useLocalMatches(tracks: Track[]): ReadonlyMap<string, LocalMatch> {
  const { data: session } = useQuery<Session>({ queryKey: ['/auth/session'], enabled: false })
  const enabled = session?.localPlaybackEnabled === true
  const songs = useMemo(() => (enabled ? tracks.filter(eligible).map(identity) : []), [tracks, enabled])
  const { data } = useQuery({
    queryKey: [path, songs],
    queryFn: ({ signal }) => lookup(songs, signal),
    enabled: songs.length > 0,
    staleTime: ({ state }) =>
      state.data && !state.data.scanning
        ? Math.max(0, state.data.checkedAt + lifetime - state.dataUpdatedAt)
        : 0,
    retry: false,
    refetchInterval: ({ state }) =>
      state.data?.scanning && !state.error ? Math.min(2500 * state.dataUpdateCount, 15_000) : false,
  })
  return enabled && data ? data.matches : empty
}

export async function findLocalPlayback(track: Track, signal: AbortSignal) {
  const song = identity(track)
  // 列表中查过的命中和未命中都可复用。恢复队列或未展开歌单时才单独查一次。
  const recent = recentBatch(song.id)
  if (recent?.songs.get(song.id) === song.json) return recent.matches.get(track.id)
  const revision = libraryRevision
  const owner = currentDataSignal()
  try {
    const batch = await lookup([song], signal, 1500)
    signal.throwIfAborted()
    if (batch.scanning || owner.aborted || revision !== libraryRevision || !canMatchLocal(track)) return
    // 队列恢复时可能没有挂载列表。单曲也进入同一缓存，播放失败后才能撤销命中。
    queryClient.setQueryData([path, [song]], batch)
    return batch.matches.get(track.id)
  } catch {
    signal.throwIfAborted()
    return undefined
  }
}

// 文件在匹配后可能被移走，或当前浏览器无法解码。在下一次刷新前也不要再选中它。
export function forgetLocalPlayback(localId: string) {
  for (const [key, batch] of queryClient.getQueriesData<Batch>({ queryKey: [path] })) {
    if (!batch) continue
    let matches: Map<string, LocalMatch> | undefined
    for (const [trackId, match] of batch.matches) {
      if (match.id !== localId) continue
      matches ??= new Map(batch.matches)
      matches.delete(trackId)
    }
    if (matches) queryClient.setQueryData(key, { ...batch, matches })
  }
}

export function resetLocalMatches() {
  libraryRevision++
  void queryClient.resetQueries({ queryKey: [path] })
}
