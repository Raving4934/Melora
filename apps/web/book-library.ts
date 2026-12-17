import { bookCache, bookListTTL, bookMetadataTTL, BookRateLimit, publicBooks } from './book-cache.ts'
import type { Connect } from 'vite'
import { normalizeCoverURL } from './src/lib/cover.ts'
import type { Collection } from './src/lib/types.ts'

const basePath = '/api/v1/audiobooks/library'
const upstream = 'https://tingshu.kuwo.cn/v2/api/search/filter/kw/'
const pageSize = 20
const maxPage = 50 // 与 Web 目录 MAX_CATALOG_PAGE 一致。
type Row = Record<string, unknown>
type Tag = { id: string; name: string }
type BookPage = { items: Collection[]; page: number; pageSize: number; total: number; hasMore: boolean }
type LibraryResult = { items: Tag[] } | BookPage

function asObject(value: unknown): Row {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('书库响应格式异常')
  return value as Row
}

function asArray(value: unknown): unknown[] {
  if (!Array.isArray(value)) throw new Error('书库响应缺少列表')
  return value
}

function count(value: unknown): number | undefined {
  if (typeof value === 'string' && /^\d{1,16}$/.test(value)) value = Number(value)
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 ? value : undefined
}

const entities: Record<string, string> = {
  '&amp;': '&',
  '&quot;': '"',
  '&lt;': '<',
  '&gt;': '>',
  '&#39;': "'",
}

export function cleanText(value: unknown, limit = 200) {
  if (typeof value !== 'string' || value === 'null') return ''
  return value
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/<[^>]*>/g, '')
    .replace(/&(?:amp|quot|lt|gt|#39);/g, (entity) => entities[entity])
    .trim()
    .slice(0, limit)
}

function bookCover(value: unknown) {
  if (typeof value !== 'string') return ''
  const raw = normalizeCoverURL(value.trim())
  if (!raw || raw === 'null' || raw.length > 2048 || raw.includes('\\')) return ''
  try {
    const url = /^https?:\/\//i.test(raw)
      ? new URL(raw)
      : raw.startsWith('//')
        ? new URL('https:' + raw)
        : new URL(raw, 'https://img1.kuwo.cn/star/albumcover/')
    if (
      !/^https?:$/.test(url.protocol) ||
      !/^(?:(?:kw)?img[1-4]|kwcdn|sycdn|h5s)\.kuwo\.cn$/.test(url.hostname) ||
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

async function readLibrary(path: 'classify' | 'list' | 'albums', params: Record<string, string> = {}) {
  const url = new URL(path, upstream)
  url.search = new URLSearchParams({
    categoryId: '2',
    ...params,
    appType: '1',
    loginUid: '0',
    loginSid: '0',
  }).toString()
  return publicBooks(url)
}

async function libraryCategories() {
  const rows = asArray(await readLibrary('classify'))
  const categories = new Map<string, Tag>([['0', { id: '0', name: '全部' }]])
  for (const value of rows) {
    const row = asObject(value)
    const id = count(row.id)?.toString()
    const name = cleanText(row.name)
    if (id === undefined || !name) throw new Error('书库分类数据无效')
    if (!categories.has(id)) categories.set(id, { id, name })
  }
  if (categories.size < 2) throw new Error('书库分类为空')
  return { items: [...categories.values()] }
}

async function librarySorts(classifyId: string) {
  const data = asObject(await readLibrary('list', { classifyId }))
  const sorts = new Map<string, Tag>()
  for (const value of asArray(data.sortFilter)) {
    const row = asObject(value)
    const id = typeof row.tag === 'string' ? row.tag.trim() : ''
    const name = cleanText(row.name)
    if (!/^[A-Za-z][A-Za-z0-9_-]{0,31}$/.test(id) || !name) throw new Error('书库排序数据无效')
    if (!sorts.has(id)) sorts.set(id, { id, name })
  }
  if (!sorts.size) throw new Error('书库排序为空')
  return { items: [...sorts.values()] }
}

async function libraryAlbums(classifyId: string, sortId: string, page: number): Promise<BookPage> {
  const data = asObject(
    await readLibrary('albums', {
      classifyId,
      filterType: '',
      sortType: sortId,
      rn: String(pageSize),
      pn: String(page),
    }),
  )
  const rows = asArray(data.data)
  const total = count(data.total)
  const offset = (page - 1) * pageSize
  // 上游不回显页码，按官方固定页大小校验原始行数，避免把截断响应当成末页。
  if (total === undefined || rows.length !== Math.min(pageSize, Math.max(0, total - offset)))
    throw new Error('书库分页条目数不一致')

  const items = new Map<string, Collection>()
  for (const value of rows) {
    if (!value || typeof value !== 'object' || Array.isArray(value)) continue
    const row = value as Row
    const albumId = count(row.albumId)
    const title = cleanText(row.albumName)
    if (!albumId || !title) continue
    const id = 'kw:book_album_' + albumId
    if (items.has(id)) continue
    items.set(id, {
      id,
      providerId: 'kw',
      title,
      artist: cleanText(row.artistName) || undefined,
      category: '有声专辑',
      description: cleanText(row.title, 1000),
      coverUrl: bookCover(row.coverImg),
      trackCount: count(row.songTotal) ?? 0,
      playCount: count(row.playCnt),
    })
  }
  if (rows.length && !items.size) throw new Error('书库当前页缺少有效专辑')
  return {
    items: [...items.values()],
    page,
    pageSize,
    total,
    hasMore: page < maxPage && offset + rows.length < total,
  }
}

export function registerBookLibrary({ middlewares }: { middlewares: Connect.Server }) {
  const load = bookCache<LibraryResult>()
  middlewares.use(async (req, res, next) => {
    const [path, query] = (req.url || '').split('?')
    const categories = path === basePath + '/categories'
    const sorts = path === basePath + '/sorts'
    if (!categories && !sorts && path !== basePath) return next()

    res.setHeader('Content-Type', 'application/json; charset=utf-8')
    res.setHeader('Cache-Control', 'no-store')
    const fail = (status: number, code: string, message: string) =>
      res.writeHead(status).end(JSON.stringify({ error: { code, message } }))
    if (req.method !== 'GET') {
      res.setHeader('Allow', 'GET')
      fail(405, 'method_not_allowed', '书库仅支持读取')
      return
    }

    try {
      if (categories) {
        res.end(JSON.stringify(await load(path, bookMetadataTTL, libraryCategories)))
        return
      }
      const params = new URLSearchParams(query)
      const classifyId = params.get('classifyId') ?? '0'
      if (!/^(?:0|[1-9]\d{0,9})$/.test(classifyId)) {
        fail(400, 'invalid_category', '分类参数无效')
        return
      }
      if (sorts) {
        res.end(
          JSON.stringify(
            await load(path + '/' + classifyId, bookMetadataTTL, () => librarySorts(classifyId)),
          ),
        )
        return
      }
      const page = count(params.get('page') ?? '1')
      const sortId = params.get('sortId') ?? 'tsScore'
      if (!page || page > maxPage) {
        fail(400, 'invalid_page', '书库页码超出范围')
        return
      }
      if (!/^[A-Za-z][A-Za-z0-9_-]{0,31}$/.test(sortId)) {
        fail(400, 'invalid_sort', '排序参数无效')
        return
      }
      const key = [path, classifyId, sortId, page].join('/')
      res.end(JSON.stringify(await load(key, bookListTTL, () => libraryAlbums(classifyId, sortId, page))))
    } catch (error) {
      if (error instanceof BookRateLimit) {
        res.setHeader('Retry-After', String(error.seconds))
        fail(429, 'catalog_rate_limited', '书库请求频率受限，请稍后重试')
        return
      }
      fail(503, 'catalog_unavailable', '书库暂时无法读取，请稍后重试')
    }
  })
}
