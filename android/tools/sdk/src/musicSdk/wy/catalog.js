import { httpFetch } from '../../request'
import { formatTrackDetails } from './musicDetail'

const origin = 'https://music.163.com'

async function requestCatalog(path, query, error) {
  const search = Object.entries(query).map(([key, value]) => `${key}=${encodeURIComponent(value)}`).join('&')
  const { statusCode, body } = await httpFetch(`${origin}${path}${search ? `?${search}` : ''}`, {
    headers: { Referer: `${origin}/` },
  })
  if (statusCode !== 200 || body?.code !== 200) throw new Error(error)
  return body
}

function pageOffset(page, limit) {
  const offset = (page - 1) * limit
  if (!Number.isSafeInteger(offset) || offset < 0 || !Number.isInteger(page) || !Number.isInteger(limit) || limit < 1) {
    throw new Error('网易云曲目分页参数无效')
  }
  return offset
}

function songPage(rows, total, page, limit, more = page * limit < total) {
  const countedPages = Math.ceil(total / limit)
  return {
    list: formatTrackDetails(rows),
    rawCount: rows.length,
    total,
    allPage: more ? Math.max(page + 1, countedPages) : Math.min(page, countedPages),
    hasMore: more,
    limit,
    page,
    source: 'wy',
  }
}

export async function search(text, page, limit) {
  const offset = pageOffset(page, limit)
  const error = '网易云搜索暂时无法加载，请稍后重试'
  const { result } = await requestCatalog('/api/cloudsearch/pc', { s: text, type: 1, offset, limit, total: true }, error)
  const total = result?.songCount
  if (!Number.isSafeInteger(total) || total < 0) throw new Error(error)
  if (offset >= total) return songPage([], total, page, limit)
  if (!Array.isArray(result.songs) || !result.songs.length) throw new Error(error)
  return songPage(result.songs.slice(0, Math.min(limit, total - offset)), total, page, limit)
}

export async function collectionSongs(kind, id, page, limit) {
  if (!/^[1-9][0-9]*$/.test(id)) throw new Error('网易云曲目目录编号无效')
  const offset = pageOffset(page, limit)
  switch (kind) {
    case 'album': {
      const error = '网易云专辑曲目加载失败，请稍后重试'
      const album = await requestCatalog(`/api/v1/album/${id}`, {}, error)
      if (String(album.album?.id) !== String(id) || !Array.isArray(album.songs)) throw new Error(error)
      return songPage(album.songs.slice(offset, offset + limit), album.songs.length, page, limit)
    }
    case 'artist': {
      const error = '网易云歌手曲目加载失败，请稍后重试'
      const { songs, total, more } = await requestCatalog('/api/v1/artist/songs', {
        id, private_cloud: true, work_type: 1, order: 'hot', offset, limit,
      }, error)
      if (!Array.isArray(songs) || !Number.isSafeInteger(total) || total < 0 || typeof more !== 'boolean' ||
          (more && !songs.length)) throw new Error(error)
      return songPage(songs, total, page, limit, more)
    }
    default:
      throw new Error('不支持的网易云曲目目录')
  }
}
