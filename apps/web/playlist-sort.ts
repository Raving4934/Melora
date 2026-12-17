import { desktopUserAgent } from './user-agent.ts'
import type { Connect } from 'vite'
import { normalizeCoverURL } from './src/lib/cover.ts'
import type { Collection } from './src/lib/types.ts'

type Item = Record<string, unknown>
type Sort = 'hot' | 'new'
type Page = { items: Collection[]; hasMore: boolean }
type Category = { id: string; name: string; group: string }

const maxPage = 50
const kgDirectory = 'http://www2.kugou.kugou.com/yueku/v9/special/getSpecial'
const kwDirectory = 'https://wapi.kuwo.cn/api/pc/classify/playlist/getRcmPlayList'

function asObject(value: unknown): Item {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('目录响应缺少数据')
  return value as Item
}

function text(value: unknown, limit = 200) {
  return typeof value === 'string' ? value.trim().slice(0, limit) : ''
}

function uint(value: unknown) {
  if (typeof value === 'string' && /^\d{1,16}$/.test(value)) value = Number(value)
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 ? value : undefined
}

function id(value: unknown) {
  const number = uint(value)
  return number ? String(number) : undefined
}

function cover(value: unknown, domain: string) {
  const raw = normalizeCoverURL(text(value, 2048)).replace('{size}', '400')
  try {
    const url = new URL(raw.startsWith('//') ? 'https:' + raw : raw)
    if (
      (url.protocol !== 'https:' && url.protocol !== 'http:') ||
      !url.hostname.endsWith('.' + domain) ||
      url.username ||
      url.password ||
      url.port
    )
      return ''
    url.protocol = 'https:'
    return url.href
  } catch {
    return ''
  }
}

async function readCatalog(base: string, params: Record<string, string>, headers?: Record<string, string>) {
  const url = new URL(base)
  url.search = new URLSearchParams(params).toString()
  const response = await fetch(url, {
    headers: { 'User-Agent': desktopUserAgent, Accept: 'application/json', ...headers },
    redirect: 'error',
    signal: AbortSignal.timeout(8000),
  })
  if (!response.ok) throw new Error('目录请求失败')
  return asObject(await response.json())
}

function getPage(
  records: unknown,
  page: number,
  size: number,
  total: number | undefined,
  parse: (row: Item) => Collection | undefined,
): Page {
  if (!Array.isArray(records) || !size || total === undefined) throw new Error('目录缺少分页数据')
  const remaining = Math.max(0, total - (page - 1) * size)
  if (records.length > Math.min(size, remaining) || (records.length === 0 && remaining > 0))
    throw new Error('目录分页与返回条目不一致')
  const items = new Map<string, Collection>()
  for (const record of records) {
    const item = parse(asObject(record))
    if (item && !items.has(item.id)) items.set(item.id, item)
  }
  if (records.length && !items.size) throw new Error('目录缺少有效歌单')
  return { items: [...items.values()], hasMore: page < maxPage && page * size < total }
}

async function kuwo(sort: Sort, page: number) {
  const response = await readCatalog(
    kwDirectory,
    {
      loginUid: '0',
      loginSid: '0',
      pn: String(page),
      rn: '24',
      order: sort,
    },
    { Referer: 'https://www.kuwo.cn/' },
  )
  if (uint(response.code) !== 200) throw new Error('酷沃目录请求失败')
  const data = asObject(response.data)
  if (uint(data.pn) !== page || uint(data.rn) !== 24) throw new Error('酷沃目录分页异常')
  return getPage(data.data, page, 24, uint(data.total), (row) => {
    const playlistId = id(row.playlistid) || id(row.id)
    const title = text(row.name) || text(row.title)
    if (!playlistId || !title) return
    return {
      id: 'kw:playlist_' + playlistId,
      providerId: 'kw',
      category: 'all',
      title,
      artist: text(row.uname) || undefined,
      description: text(row.info, 1000) || text(row.desc, 1000),
      coverUrl: cover(text(row.hts_pic, 2048) || row.img, 'kuwo.cn'),
      trackCount: uint(row.total) ?? uint(row.songnum) ?? 0,
      playCount: uint(row.listencnt) ?? uint(row.playnum),
    }
  })
}

async function kugouInfo(params: Record<string, string> = {}) {
  const response = await readCatalog(kgDirectory, { is_smarty: '1', ...params })
  if (uint(response.status) !== 1) throw new Error('酷购目录请求失败')
  return asObject(response.data)
}

async function kugou(sort: Sort, category: string, page: number) {
  const params = { cdn: 'cdn', t: sort === 'hot' ? '6' : '7', c: category, p: String(page) }
  const [result, info] = await Promise.all([
    readCatalog(kgDirectory, { is_ajax: '1', ...params }),
    kugouInfo(params),
  ])
  const paging = asObject(info.params)
  if (
    uint(result.status) !== 1 ||
    uint(paging.p) !== page ||
    String(paging.t) !== params.t ||
    String(paging.c) !== category
  )
    throw new Error('酷购目录分页异常')
  return getPage(result.special_db, page, uint(paging.pagesize) || 0, uint(paging.total), (row) => {
    const playlistId = id(row.specialid)
    const title = text(row.specialname)
    if (!playlistId || !title) return
    const art = row.img || row.imgurl
    const playLabel = text(row.total_play_count, 24)
    return {
      id: 'kg:playlist_' + playlistId,
      providerId: 'kg',
      category: category ? 'kg:category_' + category : 'all',
      title,
      artist: text(row.nickname) || undefined,
      description: text(row.intro, 1000),
      coverUrl: cover(art, 'kgimg.com') || cover(art, 'kugou.com'),
      trackCount: uint(row.songcount) ?? uint(row.song_count) ?? 0,
      playCount: uint(row.total_play_count),
      // Preserve the upstream abbreviated label without inventing an exact count.
      playCountLabel: /^\d{1,12}(?:\.\d{1,2})?[万亿]$/.test(playLabel) ? playLabel : undefined,
    }
  })
}

async function kugouCategories() {
  const data = await kugouInfo()
  const entries: Category[] = []
  function add(group: string, value: unknown, idKey: string, nameKey: string) {
    const row = asObject(value)
    const categoryId = id(row[idKey])
    const name = text(row[nameKey])
    if (categoryId && name) entries.push({ id: 'kg:category_' + categoryId, name, group })
  }
  const hot = asObject(data.hotTag)
  if (uint(hot.status) === 1)
    for (const value of Object.values(asObject(hot.data))) add('热门', value, 'special_id', 'special_name')
  for (const [group, value] of Object.entries(asObject(data.tagids))) {
    const rows = asObject(value).data
    if (!Array.isArray(rows)) throw new Error('酷购分类数据异常')
    for (const row of rows) add(group, row, 'id', 'name')
  }
  if (!entries.length) throw new Error('酷购分类列表为空')
  return { categories: entries }
}

// 酷购客户端的公开目录地址使用 HTTP。本代理仅供本地预览，不转发登录凭据。
export function registerPlaylistSort({ middlewares }: { middlewares: Connect.Server }) {
  middlewares.use(async (req, res, next) => {
    if (req.method !== 'GET' || !req.url) return next()
    const queryStart = req.url.indexOf('?')
    if (queryStart < 0) return next()
    const path = req.url.slice(0, queryStart)
    if (path !== '/api/v1/playlist-categories' && path !== '/api/v1/playlists') return next()
    const searchParams = new URLSearchParams(req.url.slice(queryStart + 1))
    const source = searchParams.get('source')
    const sort = searchParams.get('sort')
    const category = searchParams.get('category') || 'all'
    const isCategoryList = path === '/api/v1/playlist-categories' && source === 'kg'
    const isSortedList =
      path === '/api/v1/playlists' &&
      (sort === 'new' || sort === 'hot') &&
      (source === 'kg' || (source === 'kw' && category === 'all'))
    if (!isCategoryList && !isSortedList) return next()

    res.setHeader('Content-Type', 'application/json; charset=utf-8')
    res.setHeader('Cache-Control', 'no-store')
    const fail = (status: number, code: string, message: string) =>
      res.writeHead(status).end(JSON.stringify({ error: { code, message } }))
    try {
      if (isCategoryList) {
        res.end(JSON.stringify(await kugouCategories()))
        return
      }
      const page = uint(searchParams.get('page') ?? '1')
      if (!page || page > maxPage) {
        fail(400, 'invalid_page', '歌单页码超出范围')
        return
      }
      const kgTag = /^kg:category_([1-9]\d{0,10})$/.exec(category)?.[1]
      if (source === 'kg' && category !== 'all' && !kgTag) {
        fail(422, 'catalog_capability_unsupported', '酷购不支持该分类')
        return
      }
      const order = sort === 'new' ? 'new' : 'hot'
      const catalog = source === 'kw' ? await kuwo(order, page) : await kugou(order, kgTag || '', page)
      res.setHeader('X-Melora-Has-More', String(catalog.hasMore))
      res.end(JSON.stringify(catalog.items))
    } catch {
      fail(503, 'catalog_upstream_unavailable', '歌单目录暂时无法读取，请稍后重试')
    }
  })
}
