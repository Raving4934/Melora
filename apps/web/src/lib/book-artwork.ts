import { normalizeCoverURL } from './cover.ts'
import type { BookHome } from './types.ts'

export const bookHomePath = '/audiobooks/home'
const homeArtwork = new WeakMap<BookHome, ReadonlyMap<string, string>>()

export function isBookArtworkId(value: unknown): value is string {
  return typeof value === 'string' && /^kw:book_album_[1-9]\d{0,18}$/.test(value)
}

// 听书专区仍返回带 81 端口的旧地址。同一分片的标准 HTTPS 地址可使用原图路径。
export function normalizeBookArtworkURL(src?: string): string {
  const raw = src?.trim() || ''
  const legacy =
    /^(?:http:)?\/\/img([1-4])\.kwcdn\.kuwo\.cn:81(\/star\/albumcover\/[\w/-]+\.(?:jpe?g|png|webp))$/i.exec(
      raw,
    )
  if (legacy) return 'https://img' + legacy[1] + '.kuwo.cn' + legacy[2]
  return normalizeCoverURL(raw)
}

// 使用首页已有的橱窗条目，补图只接受酷我已知分片的专辑封面。
export function bookArtworkFromHome(home: BookHome) {
  const cached = homeArtwork.get(home)
  if (cached) return cached
  const artwork = new Map<string, string>()
  for (const channel of home.channels ?? []) {
    for (const section of channel.sections) {
      for (const item of section.items) {
        if (!isBookArtworkId(item.id) || !item.coverUrl || artwork.has(item.id)) continue
        const cover = normalizeBookArtworkURL(item.coverUrl).replace(/^(?:http:)?\/\//i, 'https://')
        if (
          /^https:\/\/(?:img|kwimg)[1-4]\.kuwo\.cn\/star\/albumcover\/[\w/-]+\.(?:jpe?g|png|webp)$/i.test(
            cover,
          )
        )
          artwork.set(item.id, cover)
      }
    }
  }
  homeArtwork.set(home, artwork)
  return artwork
}
