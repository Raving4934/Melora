import { useQuery } from '@tanstack/react-query'
import { useRef } from 'react'
import { api, idPath, queryClient } from '../lib/api'
import { currentDataSignal } from '../lib/data-identity'
import type { LocalTrack } from './LocalMusicOrdering'

export const localMusicPath = '/local-music'
const queryKey = [localMusicPath]
const updateInterval = 300

export type LocalMusic = {
  configured: boolean
  tracks: LocalTrack[]
  pending?: boolean
  scanned?: number
}

type ScanPage = LocalMusic & { cursor?: string; reset?: boolean }

export function useLocalMusic() {
  const activeDeletion = useRef<Set<string> | undefined>(undefined)
  const query = useQuery<LocalMusic>({
    queryKey,
    // 中途离开后，重新进入仍应取完尚未发布的批次。
    staleTime: ({ state }) => (state.data?.pending ? 0 : 30_000),
    queryFn: async ({ signal }): Promise<LocalMusic> => {
      const owner = currentDataSignal()
      const deleted = new Set<string>()
      activeDeletion.current = deleted
      const initial = queryClient.getQueryData<LocalMusic>(queryKey)
      let keepPrevious = !!initial?.tracks.length && !initial.pending
      let visible = initial?.tracks ?? []
      let cursor = ''
      let lastUpdate = -Infinity
      const accumulated = new Map<string, LocalTrack>()

      try {
        for (;;) {
          owner.throwIfAborted()
          const suffix = cursor ? `&cursor=${idPath(cursor)}` : ''
          const page = await api<ScanPage>(`${localMusicPath}?progressive=1${suffix}`, { signal })
          owner.throwIfAborted()
          signal.throwIfAborted()
          if (page.reset) {
            accumulated.clear()
            keepPrevious = false
          }
          for (const track of page.tracks) if (!deleted.has(track.id)) accumulated.set(track.id, track)
          for (const id of deleted) accumulated.delete(id)
          const status = { configured: page.configured, scanned: page.scanned, pending: page.pending }
          if (!page.pending || !page.configured) return { ...status, tracks: [...accumulated.values()] }
          if (!page.cursor) throw new Error('本地歌曲扫描进度已失效，请重新加载。')
          cursor = page.cursor

          const now = performance.now()
          // 首批可播放的文件立即展示，随后合并短时间内到达的分页。
          if (page.reset || (!visible.length && accumulated.size) || now - lastUpdate >= updateInterval) {
            visible = keepPrevious
              ? (queryClient.getQueryData<LocalMusic>(queryKey)?.tracks ?? visible)
              : [...accumulated.values()]
            queryClient.setQueryData<LocalMusic>(queryKey, { ...status, tracks: visible })
            lastUpdate = now
          }
          if (!page.tracks.length) await new Promise((resolve) => setTimeout(resolve, updateInterval))
        }
      } finally {
        if (activeDeletion.current === deleted) activeDeletion.current = undefined
      }
    },
  })
  return {
    ...query,
    error: query.data?.tracks.length ? null : query.error,
    scanning: query.isFetching && query.data?.pending !== false,
    removeTracks(ids: string[]) {
      const removed = new Set(ids)
      for (const id of removed) activeDeletion.current?.add(id)
      queryClient.setQueryData<LocalMusic>(queryKey, (current) =>
        current ? { ...current, tracks: current.tracks.filter((track) => !removed.has(track.id)) } : current,
      )
    },
  }
}
