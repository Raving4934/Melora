// 乐屿 musicSdk 运行时入口：把 musicSdk（Apache-2.0）适配进 QuickJS。
// 统一协议：__meloraInvoke(payloadJson) 发起调用，__meloraTake() 轮询取回 JSON 结果。
import './bootstrap'

import { getAlbumSongs as kwAlbumSongs } from './src/musicSdk/kw/album'
import kwMusicSearch from './src/musicSdk/kw/musicSearch'
import kwSongList from './src/musicSdk/kw/songList'
import kwLeaderboard from './src/musicSdk/kw/leaderboard'
import kwHotSearch from './src/musicSdk/kw/hotSearch'
import kwTipSearch from './src/musicSdk/kw/tipSearch'
import kwLyric from './src/musicSdk/kw/lyric'
import kwPic from './src/musicSdk/kw/pic'

import kgMusicSearch from './src/musicSdk/kg/musicSearch'
import kgSongList from './src/musicSdk/kg/songList'
import kgLeaderboard from './src/musicSdk/kg/leaderboard'
import kgHotSearch from './src/musicSdk/kg/hotSearch'
import kgTipSearch from './src/musicSdk/kg/tipSearch'
import kgLyric from './src/musicSdk/kg/lyric'
import kgPic from './src/musicSdk/kg/pic'

import txMusicSearch from './src/musicSdk/tx/musicSearch'
import txSongList from './src/musicSdk/tx/songList'
import txLeaderboard from './src/musicSdk/tx/leaderboard'
import { getBookBoard, getAlbumSongs as txAlbumSongs } from './src/musicSdk/tx/books'
import txHotSearch from './src/musicSdk/tx/hotSearch'
import txTipSearch from './src/musicSdk/tx/tipSearch'
import txLyric from './src/musicSdk/tx/lyric'

import { search as wyMusicSearch, collectionSongs as wyCollectionSongs } from './src/musicSdk/wy/catalog'
import wySongList from './src/musicSdk/wy/songList'
import wyLeaderboard from './src/musicSdk/wy/leaderboard'
import wyHotSearch from './src/musicSdk/wy/hotSearch'
import wyTipSearch from './src/musicSdk/wy/tipSearch'
import wyLyric from './src/musicSdk/wy/lyric'
import wyMusicInfo from './src/musicSdk/wy/musicInfo'

import mgMusicSearch from './src/musicSdk/mg/musicSearch'
import mgSongList from './src/musicSdk/mg/songList'
import mgLeaderboard from './src/musicSdk/mg/leaderboard'
import mgHotSearch from './src/musicSdk/mg/hotSearch'
import mgTipSearch from './src/musicSdk/mg/tipSearch'
import mgLyric from './src/musicSdk/mg/lyric'
import mgPic from './src/musicSdk/mg/pic'

const PLATFORMS = {
  kw: { search: kwMusicSearch, songList: kwSongList, leaderboard: kwLeaderboard, hotSearch: kwHotSearch, tipSearch: kwTipSearch, lyric: kwLyric, pic: kwPic },
  kg: { search: kgMusicSearch, songList: kgSongList, leaderboard: kgLeaderboard, hotSearch: kgHotSearch, tipSearch: kgTipSearch, lyric: kgLyric, pic: kgPic },
  tx: { search: txMusicSearch, songList: txSongList, leaderboard: txLeaderboard, hotSearch: txHotSearch, tipSearch: txTipSearch, lyric: txLyric },
  wy: { search: { search: wyMusicSearch }, songList: wySongList, leaderboard: wyLeaderboard, hotSearch: wyHotSearch, tipSearch: wyTipSearch, lyric: wyLyricAdapter(wyLyric), musicInfo: wyMusicInfo },
  mg: { search: mgMusicSearch, songList: mgSongList, leaderboard: mgLeaderboard, hotSearch: mgHotSearch, tipSearch: mgTipSearch, lyric: mgLyric, pic: mgPic },
}

// wy 的 lyric 导出是函数本体（getLyric(songmid)），统一包装成对象协议。
function wyLyricAdapter(fn) {
  return { getLyric: (songInfo) => fn(songInfo.songmid ?? songInfo.songId) }
}

const QUALITY_ORDER = ['master', 'atmos_plus', 'atmos', 'hires', 'flac24bit', 'flac', 'ape', 'wav', '320k', '192k', '128k']

// 部分平台接口存在双重转义（字面 \u0026），统一解码避免界面出现原始转义串。
const decodeEscapes = (text) => typeof text === 'string'
  ? text.replace(/\\+u([0-9a-fA-F]{4})/g, (_, code) => String.fromCharCode(parseInt(code, 16)))
  : text

const normalizeSongs = (list, source) => (Array.isArray(list) ? list : []).map((raw) => normalizeSong(raw, source))

const normalizeMemberId = value => typeof value === 'string'
  ? value.trim() ? value : null
  : typeof value === 'number' && Number.isFinite(value) ? String(value) : null

const normalizeSong = (raw, source) => {
  const out = {}
  for (const key in raw) {
    const value = raw[key]
    if (typeof value === 'function' || value === undefined) continue
    out[key] = value
  }
  out.source = out.source || source
  out.songmid = String(out.songmid ?? '')
  out.name = decodeEscapes(out.name ?? '')
  out.singer = decodeEscapes(out.singer ?? '')
  out.albumName = decodeEscapes(out.albumName ?? '')
  out.interval = out.interval && out.interval !== '--/--' ? out.interval : '00:00'
  if (!Array.isArray(out.types)) out.types = []
  if (!out._types || typeof out._types !== 'object') out._types = {}
  out.types.sort((a, b) => QUALITY_ORDER.indexOf(a.type) - QUALITY_ORDER.indexOf(b.type))
  if (!out.img) out.img = coverFallback(source, out)
  return out
}

const coverFallback = (source, song) => {
  if (source === 'tx' && song.albumMid) return `https://y.gtimg.cn/music/photo_new/T002R500x500M000${song.albumMid}.jpg`
  return null
}

const normalizePlaylists = (rows, source) => {
  const list = []
  if (!Array.isArray(rows)) return { list }
  for (const raw of rows) {
    if (raw?.id == null || !String(raw.id).trim() || typeof raw.name !== 'string' || !raw.name.trim()) continue
    const out = {}
    for (const key in raw) {
      const value = raw[key]
      if (typeof value === 'function' || value === undefined) continue
      out[key] = value
    }
    out.source = out.source || source
    out.id = String(out.id ?? '')
    out.name = decodeEscapes(out.name ?? '')
    out.img = out.img ?? null
    out.play_count = out.play_count ?? out.playCount ?? ''
    out.total = out.total ?? 0
    out.author = decodeEscapes(out.author ?? out.uname ?? '')
    list.push(out)
  }
  // 只有显示数量不再等于原始行数时，才需要单独传递游标计数。
  return rows.length === list.length ? { list } : { list, rawCount: rows.length }
}


const lyricsOf = (raw) => {
  if (!raw || typeof raw !== 'object') return { lyric: typeof raw === 'string' ? raw : '', tlyric: '', rlyric: '', lxlyric: '' }
  return {
    lyric: raw.lyric ?? raw.lrc ?? '',
    tlyric: raw.tlyric ?? raw.tlrc ?? '',
    rlyric: raw.rlyric ?? '',
    lxlyric: raw.lxlyric ?? '',
    raw: raw.raw ?? null,
  }
}

async function dispatch(action, source, params = {}) {
  const platform = PLATFORMS[source]
  if (!platform) throw new Error(`不支持的平台: ${source}`)

  switch (action) {
    case 'search': {
      const result = await platform.search.search(params.text, params.page || 1, params.limit || 30)
      const list = normalizeSongs(result.list, source)
      return {
        kind: 'songs',
        source,
        list,
        rawCount: result.rawCount ?? list.length,
        total: result.total ?? 0,
        allPage: result.allPage ?? 1,
        limit: result.limit ?? 30,
        page: params.page || 1,
      }
    }
    case 'songlistSearch': {
      if (!platform.songList || !platform.songList.search) throw new Error(`${source} 不支持歌单搜索`)
      const page = params.page || 1
      const limit = params.limit || 20
      const result = await platform.songList.search(params.text, page, limit)
      const normalized = normalizePlaylists(result.list, source)
      return {
        kind: 'playlists',
        source,
        list: normalized.list,
        rawCount: result.rawCount ?? normalized.rawCount ?? normalized.list.length,
        total: result.total ?? 0,
        page,
        limit: result.limit ?? limit,
      }
    }
    case 'hotSearch': {
      const result = await platform.hotSearch.getList()
      return { kind: 'words', source, list: (result && result.list) || [] }
    }
    case 'tipSearch': {
      const result = await platform.tipSearch.search(params.text)
      return { kind: 'words', source, list: Array.isArray(result) ? result : (result && result.list) || [] }
    }
    case 'boards': {
      const result = await platform.leaderboard.getBoards()
      return {
        kind: 'boards',
        source,
        list: ((result && result.list) || []).map((item) => ({
          id: String(item.id ?? ''),
          name: item.name ?? '',
          bangid: String(item.bangid ?? item.id ?? ''),
          img: item.img ?? null,
        })),
      }
    }
    case 'boardSongs': {
      const result = await platform.leaderboard.getList(params.bangId, params.page || 1, params.limit)
      const list = normalizeSongs(result.list, source)
      return {
        kind: 'songs',
        source,
        list,
        rawCount: result.rawCount ?? list.length,
        total: result.total ?? 0,
        allPage: result.allPage ?? 0,
        limit: result.limit ?? 30,
        page: params.page || 1,
      }
    }
    case 'boardBooks': {
      if (source !== 'tx') throw new Error('此平台暂无有声榜')
      const page = params.page || 1
      const limit = params.limit || 30
      const result = await getBookBoard(params.bangId, page, limit)
      return { ...result, kind: 'playlists', source, page, limit, ...normalizePlaylists(result.list, source) }
    }
    case 'bookChapters':
    case 'collectionSongs': {
      const book = action === 'bookChapters'
      const page = params.page ?? 1
      const limit = params.limit ?? (book ? 100 : 30)
      let result
      if (book) {
        if (source !== 'tx') throw new Error('此平台不支持此章节目录')
        result = await txAlbumSongs(params.id, page, limit, true)
      } else if (source === 'wy') {
        result = await wyCollectionSongs(params.kind, params.id, page, limit)
      } else if (params.kind === 'album' && source === 'kw') {
        result = await kwAlbumSongs(params.id, page, limit)
      } else if (params.kind === 'album' && source === 'tx') {
        result = await txAlbumSongs(params.id, page, limit)
      } else throw new Error('此平台不支持此曲目目录')
      return { ...result, kind: 'songs', source, page, limit, list: normalizeSongs(result.list, source) }
    }
    case 'playlistTags': {
      const result = await platform.songList.getTags()
      return {
        kind: 'tags',
        source,
        hotTag: ((result && result.hotTag) || []).map((item) => ({ id: String(item.id ?? ''), name: item.name ?? '' })),
        tags: ((result && result.tags) || []).map((group) => ({
          name: group.name ?? '',
          list: (group.list || []).map((item) => ({ id: String(item.id ?? ''), name: item.name ?? '' })),
        })),
      }
    }
    case 'playlists': {
      const requestedSort = params.sortId ?? 'hot'
      const sortId = platform.songList.sortList.find(item => item.tid === requestedSort || String(item.id) === String(requestedSort))?.id ?? requestedSort
      const result = await platform.songList.getList(sortId, params.tagId ?? '', params.page || 1)
      return {
        kind: 'playlists',
        source,
        ...normalizePlaylists(result.list, source),
        total: result.total ?? 0,
        limit: result.limit ?? 0,
        hasMore: result.hasMore,
        page: params.page || 1,
      }
    }
    case 'playlistSongs': {
      const result = await platform.songList.getListDetail(params.id, params.page || 1)
      const rawList = Array.isArray(result.list) ? result.list : []
      const list = normalizeSongs(rawList, source)
      return {
        kind: 'songs',
        source,
        list,
        // 成员清单独立于可用详情；未知身份保持 null，不能用详情缺失推断歌曲已被移除。
        memberIds: Array.isArray(result.memberIds)
          ? result.memberIds.map(normalizeMemberId)
          : rawList.map(song => normalizeMemberId(song?.songmid)).filter(id => id !== null),
        total: result.total ?? 0,
        allPage: result.allPage ?? 0,
        limit: result.limit ?? 30,
        page: result.page ?? (params.page || 1),
        playlistName: result.info?.name ?? null,
        playlistCover: result.info?.img ?? null,
        rawCount: Number.isInteger(result.rawCount) && result.rawCount >= 0 ? result.rawCount : rawList.length,
      }
    }
    case 'lyric': {
      const result = await platform.lyric.getLyric(params.song)
      return Object.assign({ kind: 'lyric', source }, lyricsOf(result))
    }
    case 'pic': {
      if (platform.pic) {
        const url = await platform.pic.getPic(params.song)
        return { kind: 'pic', source, url: typeof url === 'string' ? url : null }
      }
      if (source === 'tx') {
        return { kind: 'pic', source, url: coverFallback('tx', params.song) }
      }
      if (source === 'wy') {
        const info = await platform.musicInfo(params.song.songmid)
        return { kind: 'pic', source, url: (info && info.img) || null }
      }
      return { kind: 'pic', source, url: null }
    }
    default:
      throw new Error(`不支持的动作: ${action}`)
  }
}

let pendingResult
let invocationGeneration = 0

globalThis.__meloraInvoke = (payloadJson) => {
  const generation = ++invocationGeneration
  pendingResult = undefined
  let payload
  try {
    payload = JSON.parse(payloadJson)
  } catch (error) {
    pendingResult = JSON.stringify({ ok: false, error: '调用参数解析失败' })
    return
  }
  Promise.resolve()
    .then(() => dispatch(payload.action, payload.source, payload.params || {}))
    .then(
      (data) => { if (generation === invocationGeneration) pendingResult = JSON.stringify({ ok: true, data }) },
      (error) => { if (generation === invocationGeneration) pendingResult = JSON.stringify({ ok: false, error: String(globalThis.__meloraDebug ? (error && error.stack) || error : (error && error.message) || error) }) },
    )
}

globalThis.__meloraTake = () => {
  const value = pendingResult
  pendingResult = undefined
  return value === undefined ? '' : value
}
