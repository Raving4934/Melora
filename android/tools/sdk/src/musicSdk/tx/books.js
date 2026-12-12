import { decodeName } from '../../index'
import leaderboard from './leaderboard'
import { catalogSong, musicuRequest } from './utils'

const albumCover = id => `https://y.gtimg.cn/music/photo_new/T002R500x500M000${id}.jpg`

export async function getBookBoard(bangId, page, limit) {
  if (String(bangId) !== '75') throw new Error('不支持的 QQ 音乐有声榜')
  const offset = (page - 1) * limit
  const response = await leaderboard.listDetailRequest(Number(bangId), undefined, limit, offset)
  const board = response.body?.toplist?.data?.data
  if (response.statusCode !== 200 || response.body?.code !== 0 || response.body.toplist?.code !== 0 ||
      String(board?.topId) !== String(bangId) || !Array.isArray(board.song) ||
      !Number.isInteger(board.totalNum) || board.totalNum < 0 ||
      board.song.length !== Math.min(limit, Math.max(0, board.totalNum - offset))) {
    throw new Error('QQ 音乐有声榜读取失败，请重试')
  }
  const seen = new Set()
  const list = []
  for (const row of board.song) {
    const id = row?.albumMid
    if (row?.recType !== 2 || typeof id !== 'string' || !id.trim() || typeof row.title !== 'string' || !row.title.trim() || seen.has(id)) continue
    seen.add(id)
    list.push({
      source: 'tx',
      id,
      kind: 'book',
      name: decodeName(row.title),
      author: typeof row.singerName === 'string' ? decodeName(row.singerName) : '',
      img: row.cover || albumCover(id),
      rank: row.rank,
    })
  }
  if (board.song.length && !list.length) throw new Error('QQ 音乐本页作品数据无效，请重试')
  return { list, total: board.totalNum, hasMore: offset + board.song.length < board.totalNum }
}

export async function getAlbumSongs(id, page, limit, book = false) {
  const begin = (page - 1) * limit
  const response = await musicuRequest('album', 'music.musichallAlbum.AlbumSongList', 'GetAlbumSongList', {
    albumMid: id,
    begin,
    num: limit,
    order: 2,
  })
  const album = response.body?.album?.data
  if (response.statusCode !== 200 || response.body?.code !== 0 || response.body.album?.code !== 0 ||
      album?.albumMid !== id || album.curBegin !== begin || !Array.isArray(album.songList) ||
      !Number.isInteger(album.totalNum) || album.totalNum < 0 ||
      album.songList.length !== Math.min(limit, Math.max(0, album.totalNum - begin))) {
    throw new Error(book ? 'QQ 音乐章节目录读取失败，请重试' : 'QQ 音乐专辑目录读取失败，请重试')
  }
  const rawCount = album.songList.length
  const total = album.totalNum
  const hasMore = begin + rawCount < total
  const seen = new Set()
  const list = []
  for (const [index, row] of album.songList.entries()) {
    const song = catalogSong(row?.songInfo, id)
    if (!song || seen.has(song.songmid)) continue
    seen.add(song.songmid)
    if (book) Object.assign(song, {
      isBookChapter: true,
      bookOrdinal: begin + index + 1,
      bookTotal: total,
      bookPage: page,
      bookPageEnd: false,
      bookHasMore: hasMore,
    })
    list.push(song)
  }
  if (!book) return { list, total, hasMore, rawCount, allPage: Math.ceil(total / limit) }
  if (rawCount && !list.length) throw new Error('QQ 音乐本页章节数据无效，请重试')
  if (list.length) list[list.length - 1].bookPageEnd = true
  return {
    list, total, hasMore, rawCount,
    allPage: Math.ceil(total / limit),
    playlistName: list[0]?.albumName ?? null,
    playlistCover: albumCover(id),
  }
}
