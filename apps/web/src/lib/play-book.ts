import { player, usePlayer } from '../stores/player'
import { readBookResumePoint } from './android-sync-progress'
import { fetchBookPage, loadBookEpisodes } from './book-episodes'
import { getPreferences } from './preferences'
import type { BookAlbum } from './types'

// 书架、详情、最近收听共用目录请求；更晚的播放动作取消旧扫描。
export function playBook(
  id: string,
  title: string,
  startId?: string,
  mode?: 'resume' | 'restart',
  page?: BookAlbum,
) {
  const { collectionId, track, trackIds } = usePlayer.getState()
  const current =
    track &&
    ((collectionId === id && trackIds.includes(track.id)) ||
      (track.bookAlbumId && 'kw:book_album_' + track.bookAlbumId === id))
      ? track.id
      : undefined
  const saved = mode === 'resume' && getPreferences().rememberProgress ? readBookResumePoint(id) : undefined
  const target = mode === 'resume' ? (current ?? saved?.track.id ?? startId) : startId
  let windowed = false
  return player.playDirectory(
    id,
    title,
    async (signal) => {
      const album = page ?? (await fetchBookPage(id, 1, signal))
      // 短书直接装入整本。长书先取播放点附近的目录，播到窗口尾再接下页。
      if (album.total <= album.pageSize * 3) return loadBookEpisodes(album, signal)
      let first = album
      if (!target && album.page !== 1) first = await fetchBookPage(id, 1, signal)
      if (target && !album.tracks?.some((t) => t.id === target)) {
        await loadBookEpisodes(album, signal, (candidate) => {
          if (!candidate.tracks?.some((t) => t.id === target)) return
          first = candidate
          return true
        })
      }
      windowed = first.page * first.pageSize < first.total
      return first.tracks || []
    },
    { empty: '本书暂无可播放章节', error: '无法加载章节目录' },
    target,
    mode,
    () => windowed,
  )
}
