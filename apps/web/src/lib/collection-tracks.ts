import { trackKey } from './track-key'
import { QueryObserver, useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query'
import { api, APIError, idPath } from './api'
import type { Collection, Track } from './types'
import { player } from '../stores/player'

type Kind = '歌单' | '榜单'

class ChangedCollection extends Error {}

// 预览只需第一页；详情和播放共用一次续读。出错时，成功的批次和原始游标一起保留。
function collectionQuery(client: QueryClient, kind: Kind, id: string) {
  const path = (kind === '榜单' ? '/charts/' : '/playlists/') + idPath(id)
  const queryKey = [path, 'detail']
  return {
    queryKey,
    retry: false,
    ...(client.getQueryData<Collection>(queryKey)?.nextOffset ? { staleTime: 0 } : {}),
    queryFn: async ({ signal }: { signal: AbortSignal }): Promise<Collection> => {
      const saved = client.getQueryData<Collection>(queryKey)
      const restart = client.getQueryState(queryKey)?.error instanceof ChangedCollection
      const first =
        saved?.nextOffset && !restart
          ? saved
          : await client
              .fetchQuery({
                queryKey: [path],
                queryFn: ({ signal }) => api<Collection>(path, { signal }),
                ...(saved || restart ? { staleTime: 0 } : {}),
              })
              .catch((error: unknown) => {
                // 首页临时读取失败后，下次继续重读首页。
                if (restart && !signal.aborted)
                  throw new ChangedCollection('曲目列表重新加载失败，请重试。', { cause: error })
                throw error
              })
      signal.throwIfAborted()
      if (first.id !== id) throw new ChangedCollection('曲目列表已变化，请刷新后重试。')
      if (!first.nextOffset) return first
      const seen = new Map<string, Track>()
      let page = first
      let offset = 0
      let published = -Infinity
      for (;;) {
        if (page.id !== id || page.trackCount !== first.trackCount)
          throw new ChangedCollection('曲目列表已变化，请刷新后重试。')
        for (const t of page.tracks ?? []) if (!seen.has(trackKey(t))) seen.set(trackKey(t), t)
        const next = page.nextOffset
        if (!next) return { ...first, tracks: [...seen.values()], nextOffset: undefined }
        if (!Number.isSafeInteger(next) || next <= offset || next >= first.trackCount)
          throw new ChangedCollection('曲目分页信息无效，请刷新后重试。')
        offset = next
        // 刷新完整列表时继续展示原有曲目，避免页面收缩丢失滚动位置。
        const publish = () => {
          if (!saved || saved.nextOffset)
            client.setQueryData<Collection>(queryKey, {
              ...first,
              tracks: [...seen.values()],
              nextOffset: next,
            })
        }
        const now = performance.now()
        if (now - published >= 250) {
          publish()
          published = now
        }
        try {
          page = await api<Collection>(path + '?offset=' + next, { signal })
          signal.throwIfAborted()
        } catch (error) {
          if (!signal.aborted) {
            publish()
            // 网易云歌单可能缩短至已保存的偏移之前，服务器会拒绝该续页。
            if (error instanceof APIError && error.code === 'invalid_catalog_request')
              throw new ChangedCollection('曲目列表已变化，请重新加载。', { cause: error })
          }
          throw error
        }
      }
    },
  }
}

export function useCollectionDetail(kind: Kind, id: string) {
  const client = useQueryClient()
  const result = useQuery(collectionQuery(client, kind, id))
  return {
    ...result,
    error: result.data ? null : result.error,
    incomplete: !!result.data?.nextOffset && !!result.error,
    changed: result.error instanceof ChangedCollection,
    play: (track?: Track) => {
      const item = result.data
      if (!item) return
      if (!item.nextOffset || (result.error && track))
        void player.playCollection(id, item.tracks ?? [], track)
      else void playDirectoryCollection(client, kind, item, { start: track })
    },
  }
}

export function playDirectoryCollection(
  client: QueryClient,
  kind: Kind,
  item: Collection,
  { start, label = kind }: { start?: Track; label?: string } = {},
) {
  return player.playDirectory(
    item.id,
    item.title,
    async (signal) => {
      if (kind === '歌单' && item.tracks?.length && !item.nextOffset && item.tracks.length >= item.trackCount)
        return item.tracks
      // 播放和详情各自持有一次订阅。离开详情不打断播放，换单后可释放旧请求。
      const options = collectionQuery(client, kind, item.id)
      const observer = new QueryObserver(client, { ...options, enabled: false })
      const release = observer.subscribe(() => {})
      signal.addEventListener('abort', release, { once: true })
      try {
        const data = await client.fetchQuery(options)
        return data.tracks ?? []
      } finally {
        signal.removeEventListener('abort', release)
        release()
      }
    },
    { empty: `该${label}暂无可播放内容`, error: `无法加载${label}` },
    start && trackKey(start),
  )
}
