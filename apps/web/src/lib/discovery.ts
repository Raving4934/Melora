import type { DiscoveryFeed, Track } from './types'

export const recommendations = {
  daily: { title: '每日推荐', id: 'daily-recommendations' },
  guess: { title: '猜你喜欢', id: 'guess-recommendations' },
}

export type RecommendationKind = keyof typeof recommendations

// 服务端不同 batch 仍会返回大量相同录音。先分配偏好歌曲，再用新歌补齐两份清单。
export function discoveryQueues(feed?: DiscoveryFeed, next?: DiscoveryFeed, batch = 0) {
  const ids = new Set<string>()
  const recordings = new Set<string>()
  function unique(track: Track) {
    const key = [track.title, track.artist]
      .map((s) => (s || '').trim().normalize('NFKC').toLowerCase())
      .join('\n')
    if (ids.has(track.id) || recordings.has(key)) return false
    ids.add(track.id)
    recordings.add(key)
    return true
  }
  const picks = (feed?.tracks ?? []).filter(unique)
  const fresh = (feed?.newTracks ?? []).filter(unique)
  // 每日清单侧重新发行歌曲，猜你喜欢侧重最近播放和收藏的歌手。
  const daily = [...picks.filter((_, i) => i % 3 === 0), ...fresh.filter((_, i) => i % 3 !== 2)]
  const guess = [...picks.filter((_, i) => i % 3 !== 0), ...fresh.filter((_, i) => i % 3 === 2)]
  if (!guess.length && daily.length > 1) guess.push(daily.pop()!)
  if (next) {
    const offset = batch % Math.max(guess.length, 1)
    const extra = [...(next.tracks ?? []), ...(next.newTracks ?? [])].filter(unique)
    guess.push(...guess.splice(0, offset))
    guess.unshift(...extra)
  }
  // 预览的封面、曲名与直接播放的第一首始终对应。
  for (const list of [daily, guess]) {
    const cover = list.findIndex((t) => t.coverUrl)
    if (cover > 0) list.unshift(...list.splice(cover, 1))
  }
  return { daily: daily.slice(0, 18), guess: guess.slice(0, 18) }
}
