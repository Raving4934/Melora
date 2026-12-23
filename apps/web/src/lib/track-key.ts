import type { Track } from './types'

// 与服务端 model.TrackKey 一致。传给音源及安卓备份的曲目 ID 保持原样。
export function trackKey(track: Pick<Track, 'id' | 'bookAlbumId'> | undefined | null): string {
  if (!track) return ''
  const album = typeof track.bookAlbumId === 'string' && track.bookAlbumId.replace(/^kw:book_album_/, '')
  return album && /^kw:[1-9]\d{0,18}$/.test(track.id) && /^[1-9]\d{0,18}$/.test(album)
    ? track.id + '@' + album
    : track.id
}
