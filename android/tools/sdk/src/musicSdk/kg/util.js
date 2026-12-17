import { inflate } from 'pako'
import { Buffer } from 'buffer'
import { sizeFormate } from '../../index'
import { toMD5 } from '../utils'
import { httpFetch } from '../../request'

// 酷狗榜单和旧版歌单用文件大小声明音质，缺省与零值都表示这一档未声明。
export function catalogFileQualities(files) {
  const types = []
  const _types = {}
  for (const [type, value, hash] of files) {
    if (typeof value !== 'number' && typeof value !== 'string') continue
    const bytes = Number(value)
    if (!Number.isFinite(bytes) || bytes <= 0) continue
    const size = sizeFormate(bytes)
    types.push({ type, size, hash })
    _types[type] = { size, hash }
  }
  return { types, _types }
}

// https://github.com/lyswhut/lx-music-desktop/issues/296#issuecomment-683285784
const enc_key = Buffer.from([0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74, 0x47, 0x51, 0x36, 0x31, 0x2d, 0xce, 0xd2, 0x6e, 0x69], 'binary')
export const decodeLyric = str => new Promise((resolve, reject) => {
  if (!str.length) return
  const buf_str = Buffer.from(str, 'base64').slice(4)
  for (let i = 0, len = buf_str.length; i < len; i++) {
    buf_str[i] = buf_str[i] ^ enc_key[i % 16]
  }
  // pako 3 返回字节；QuickJS 不提供浏览器 TextDecoder，统一由 Buffer 解码 UTF-8。
  const result = Buffer.from(inflate(buf_str)).toString('utf8')
  resolve(result)
  // (err, result) => {
  //   if (err) return reject(err)
  //   resolve(result.toString())
  // }
})

// s.content[0].lyricContent.forEach(([str]) => {
//   console.log(str)
// })

/**
 * 签名
 * @param {*} params
 * @param {*} apiver
 */
export const signatureParams = (params, platform = 'android', body = '') => {
  let keyparam = 'OIlwieks28dk2k092lksi2UIkp'
  if (platform === 'web') keyparam = 'NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt'
  let param_list = params.split('&')
  param_list.sort()
  let sign_params = `${keyparam}${param_list.join('')}${body}${keyparam}`
  return toMD5(sign_params)
}

/**
 * 创建一个适用于KG的Http请求
 * @param {*} url
 * @param {*} options
 * @param {*} retryNum
 */
export const createHttpFetch = async(url, options, retryNum = 0) => {
  if (retryNum > 2) throw new Error('try max num')
  let result
  options.cache = 'default'
  try {
    result = await httpFetch(url, options)
  } catch (err) {
    console.log(err)
    return createHttpFetch(url, options, ++retryNum)
  }
  // console.log(result.statusCode, result.body)
  if (result.statusCode !== 200 ||
    (
      result.body.error_code ??
      result.body.errcode ??
      result.body.err_code) != 0
  ) return createHttpFetch(url, options, ++retryNum)
  if (result.body.data) return result.body.data
  if (Array.isArray(result.body.info)) return result.body
  return result.body.info
}
