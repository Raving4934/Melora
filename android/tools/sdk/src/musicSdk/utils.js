import { stringMd5 } from 'react-native-quick-md5'
import { decodeName } from '../index'

/**
 * 获取音乐音质
 * @param {*} info
 * @param {*} type
 */

export const QUALITYS = ['flac24bit', 'flac', 'wav', 'ape', '320k', '192k', '128k']
export const getMusicType = (info, type) => {
  const list = global.lx.qualityList[info.source]
  if (!list) return '128k'
  if (!list.includes(type)) type = list[list.length - 1]
  const rangeType = QUALITYS.slice(QUALITYS.indexOf(type))
  for (const type of rangeType) {
    if (info._types[type]) return type
  }
  return '128k'
}

export const toMD5 = str => stringMd5(str)


/**
 * 格式化歌手
 * @param singers 歌手数组
 * @param nameKey 歌手名键值
 * @param join 歌手分割字符
 */
export const formatSingerName = (singers, nameKey = 'name', join = '、') => {
  if (Array.isArray(singers)) {
    const singer = []
    singers.forEach(item => {
      const name = item?.[nameKey]
      if (!name) return
      singer.push(name)
    })
    return decodeName(singer.join(join))
  }
  return decodeName(String(singers ?? ''))
}

/** 分享URL的共同语法边界；平台归属和歌单路由由各平台在同一解析入口判定。 */
export const parseMusicUrl = value => {
  const match = /^(https?):\/\/([a-z0-9.-]+)(?::(\d+))?([^?#]*)(?:\?([^#]*))?(?:#(.*))?$/i.exec(String(value))
  if (!match) return null
  if (match[3] && match[3] !== (match[1].toLowerCase() === 'http' ? '80' : '443')) return null
  return { hostname: match[2].toLowerCase(), pathname: match[4] || '/', query: match[5] || '', hash: match[6] || '' }
}
