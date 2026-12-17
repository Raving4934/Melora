import { desktopUserAgent } from './user-agent.ts'
// 仅用于匿名公开目录。章节、播放权限和用户数据仍由 Go 处理。
export const bookMetadataTTL = 24 * 60 * 60_000
export const bookListTTL = 15 * 60_000

export class BookRateLimit extends Error {
  constructor(readonly seconds = 60) {
    super('听书目录请求频率受限，请稍后重试')
  }
}

export function bookCache<T>() {
  const cache = new Map<string, { expires: number; data: T }>()
  const inFlight = new Map<string, Promise<T>>()
  let blockedUntil = 0
  return function load(key: string, ttl: number, read: () => Promise<T>): Promise<T> {
    const saved = cache.get(key)
    const now = Date.now()
    if (saved && saved.expires > now) return Promise.resolve(saved.data)
    const pending = inFlight.get(key)
    if (pending) return pending
    // 上游明确限流时最多复用过期一天的同一页，不把别的分类或页码当成当前结果。
    const usable = saved && now - saved.expires <= bookMetadataTTL
    if (blockedUntil > now)
      return usable
        ? Promise.resolve(saved.data)
        : Promise.reject(new BookRateLimit(Math.ceil((blockedUntil - now) / 1000)))
    const request = read()
      .then((data) => {
        cache.delete(key)
        if (cache.size >= 128) cache.delete(cache.keys().next().value!)
        cache.set(key, { expires: Date.now() + ttl, data })
        return data
      })
      .catch((error: unknown) => {
        if (error instanceof BookRateLimit) {
          blockedUntil = Math.max(blockedUntil, Date.now() + error.seconds * 1000)
          if (usable) return saved.data
        }
        throw error
      })
      .finally(() => inFlight.delete(key))
    inFlight.set(key, request)
    return request
  }
}
export async function publicBooks(url: URL, gallery = false) {
  const response = await fetch(url, {
    headers: { 'User-Agent': desktopUserAgent, Accept: 'application/json', Referer: 'https://www.kuwo.cn/' },
    redirect: 'error',
    signal: AbortSignal.timeout(8000),
  })
  const retry = response.headers.get('Retry-After')
  if (response.status === 429 || (response.status === 503 && retry)) {
    const seconds =
      retry && /^\d+$/.test(retry) ? Number(retry) : Math.ceil((Date.parse(retry || '') - Date.now()) / 1000)
    throw new BookRateLimit(seconds > 0 ? seconds : 60)
  }
  if (!response.ok) throw new Error('听书目录暂不可用')
  const payload = await response.json()
  if (gallery && Array.isArray(payload)) return payload as unknown
  if (Number(payload?.code) === 429) throw new BookRateLimit()
  if (Number(payload?.code) !== 200 || !payload.data) throw new Error('听书目录数据无效')
  return payload.data as unknown
}
