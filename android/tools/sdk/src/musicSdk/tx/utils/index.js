import { httpFetch } from '../../../request'
import { formatPlayTime, sizeFormate } from '../../../index'
import { formatSingerName } from '../../utils'
import { zzcSign } from './crypto'

export const musicuRequest = (key, module, method, param) =>
  httpFetch('https://u.y.qq.com/cgi-bin/musicu.fcg', {
    method: 'post',
    headers: {
      'User-Agent': 'Mozilla/5.0 (compatible; MSIE 9.0; Windows NT 6.1; WOW64; Trident/5.0)',
    },
    body: {
      [key]: { module, method, param },
      comm: { uin: 0, format: 'json', ct: 20, cv: 1859 },
    },
  })

export const signRequest = async(data) => {
  // console.log(data)
  const sign = await zzcSign(JSON.stringify(data))
  // console.log('sign', sign)
  return httpFetch(`https://u.y.qq.com/cgi-bin/musics.fcg?sign=${sign}`, {
    method: 'post',
    headers: {
      'User-Agent': 'QQMusic 14090508(android 12)',
    },
    body: data,
  })
}

// 搜索、歌单、榜单和专辑共用曲目格式。分页、歌单成员和章节序号始终按过滤前的行计算。
export function catalogSong(item, directoryMid) {
  if (typeof item?.mid !== 'string' || !item.mid.trim() ||
      typeof item.title !== 'string' || !item.title.trim()) return null
  const types = []
  const _types = {}
  const file = item.file
  for (const [type, bytes] of [
    ['128k', file?.size_128mp3],
    ['320k', file?.size_320mp3],
    ['flac', file?.size_flac],
    ['flac24bit', file?.size_hires],
  ]) {
    if (!(bytes > 0)) continue
    const size = sizeFormate(bytes)
    types.push({ type, size })
    _types[type] = { size }
  }
  const albumId = directoryMid || item.album?.mid || ''
  const singerMid = Array.isArray(item.singer) && item.singer.find(s => s?.mid)?.mid
  const img = albumId && albumId !== '空'
    ? `https://y.gtimg.cn/music/photo_new/T002R500x500M000${albumId}.jpg`
    : singerMid ? `https://y.gtimg.cn/music/photo_new/T001R500x500M000${singerMid}.jpg` : ''
  return {
    singer: formatSingerName(item.singer),
    name: item.title,
    albumName: item.album?.name ?? '',
    releaseDate: item.time_public || item.album?.time_public || undefined,
    albumId, albumMid: albumId,
    source: 'tx',
    interval: formatPlayTime(item.interval > 0 ? item.interval : 0),
    songId: item.id, songmid: item.mid, strMediaMid: file?.media_mid,
    img, lrc: null, otherSource: null, types, _types, typeUrl: {},
  }
}
