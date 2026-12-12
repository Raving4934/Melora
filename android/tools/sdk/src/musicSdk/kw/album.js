import { httpFetch } from '../../request'
import { decodeName } from '../../index'
import { catalogSong, objStr2JSON } from './util'

// 专辑页和 digest-13 歌单共用真实曲序。坏行保留在原始计数中，避免提前结束分页。
export async function getAlbumSongs(id, page, limit, retryNum = 0) {
  if (!/^[1-9]\d*$/.test(id)) throw new Error('酷我专辑编号无效')
  const url = `http://search.kuwo.cn/r.s?pn=${page - 1}&rn=${limit}&stype=albuminfo&albumid=${id}&show_copyright_off=0&encoding=utf&vipver=MUSIC_9.1.0`
  const { statusCode, body } = await httpFetch(url)
  const data = statusCode === 200 && typeof body === 'string' ? objStr2JSON(body) : body
  const rows = data?.musiclist
  const total = Number(data?.songnum)
  if (statusCode !== 200 || String(data?.albumid) !== String(id) || !Array.isArray(rows) ||
      !Number.isSafeInteger(total) || total < 0 || (!rows.length && (page - 1) * limit < total)) {
    if (retryNum < 2) return getAlbumSongs(id, page, limit, retryNum + 1)
    throw new Error('酷我专辑曲目加载失败，请稍后重试')
  }
  const img = data.hts_img || data.img
  const list = rows.map(item => catalogSong({
    id: item?.id,
    name: item?.name,
    artist: item?.artist,
    album: data.name,
    albumId: data.albumid,
    duration: item?.duration,
    musicInfo: item?.N_MINFO || item?.MINFO,
    formats: item?.formats,
    img: img || item?.pic,
  })).filter(Boolean)
  return {
    list, page, limit, total, source: 'kw',
    rawCount: rows.length, allPage: Math.ceil(total / limit),
    memberIds: rows.map(item => item?.id ?? null),
    info: {
      name: decodeName(data.name || ''), img,
      desc: decodeName(data.info || ''), author: decodeName(data.artist || ''),
    },
  }
}
