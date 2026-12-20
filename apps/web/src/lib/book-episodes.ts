import { QueryObserver } from '@tanstack/react-query'
import { api, APIError, bookAlbumUnavailable, idPath, MAX_CATALOG_PAGE, queryClient } from './api'
import { readBookChapterPoint } from './android-sync-progress'
import { currentDataSignal } from './data-identity'
import type { BookAlbum, Track } from './types'

const pageIntervalMs = 250
let nextPageRequest = 0
const pageHints = new Map<string, number>()
let pageHintsOwner = currentDataSignal()

const validPageNumber = (page: number) => Number.isSafeInteger(page) && page >= 1 && page <= MAX_CATALOG_PAGE
const chapterKey = (albumId: string, chapterId: string) => albumId + '\u0000' + chapterId

function chapterPages() {
  const owner = currentDataSignal()
  if (owner !== pageHintsOwner) {
    pageHintsOwner = owner
    pageHints.clear()
  }
  return pageHints
}

const isCoolingDown = (error: unknown) =>
  error instanceof APIError && (error.catalogRetryAt ?? 0) > Date.now()

export function bookChapterPage(albumId: string, chapterId: string) {
  return chapterPages().get(chapterKey(albumId, chapterId))
}

function rememberPage(album: BookAlbum) {
  const hints = chapterPages()
  for (const { id } of album.tracks ?? []) {
    const key = chapterKey(album.id, id)
    hints.delete(key)
    hints.set(key, album.page)
  }
  while (hints.size > 2000) hints.delete(hints.keys().next().value!)
}

function isBookPage(data: BookAlbum | undefined, id: string, page: number): data is BookAlbum {
  if (
    data?.id !== id ||
    data.page !== page ||
    !Number.isSafeInteger(data.pageSize) ||
    data.pageSize <= 0 ||
    !Number.isSafeInteger(data.total) ||
    data.total < 0
  )
    return false

  const tracks = data.tracks ?? []
  const expected = Math.max(0, Math.min(data.pageSize, data.total - (page - 1) * data.pageSize))
  // total 是上游原始行数，服务端会过滤无效章节和页内重复。
  return (
    Array.isArray(tracks) &&
    tracks.length <= expected &&
    (expected === 0 || tracks.length > 0) &&
    tracks.every((track) => typeof track?.id === 'string' && track.id.length > 0)
  )
}

class IncompleteBookPage extends Error {
  constructor(page: number) {
    super(`听书目录第 ${page} 页缺少章节或分页信息不符，请刷新后重试。`)
  }
}

async function fetchCatalogPage(path: string, signal: AbortSignal) {
  // Go 目录对同一个上游主机每秒补充 4 个请求额度。只节制缓存未命中的请求。
  for (let wait = nextPageRequest - performance.now(); wait > 0; wait = nextPageRequest - performance.now()) {
    signal.throwIfAborted()
    await new Promise((resolve) => setTimeout(resolve, wait))
  }
  signal.throwIfAborted()
  nextPageRequest = performance.now() + pageIntervalMs
  return api<BookAlbum>(path, { signal })
}

// 取消目录操作时结束该调用的等待，其他调用仍可共享页面请求。
async function waitForPage(request: Promise<BookAlbum>, signal?: AbortSignal) {
  if (!signal) return request
  let abort!: () => void
  const canceled = new Promise<never>((_, reject) => {
    abort = () => reject(signal.reason)
    if (signal.aborted) abort()
    else signal.addEventListener('abort', abort, { once: true })
  })
  try {
    const page = await Promise.race([request, canceled])
    signal.throwIfAborted()
    return page
  } finally {
    signal.removeEventListener('abort', abort)
  }
}

async function readBookPage(
  id: string,
  page: number,
  signal?: AbortSignal,
  acceptCached?: (data: BookAlbum) => boolean,
): Promise<BookAlbum> {
  signal?.throwIfAborted()
  if (!id || !validPageNumber(page)) throw new RangeError('听书目录页码无效。')

  const path = `/audiobooks/albums/${idPath(id)}?page=${page}`
  const queryKey = [path]
  const state = queryClient.getQueryState<BookAlbum>(queryKey)
  const cached = state?.data
  const usable = isBookPage(cached, id, page) && (!acceptCached || acceptCached(cached))
  const error = state?.error
  if (isCoolingDown(error)) {
    if (usable) return cached
    throw error
  }

  const options = {
    queryKey,
    retry: false,
    ...(cached !== undefined && !usable ? { staleTime: 0 } : {}),
    queryFn: async ({ signal }: { signal: AbortSignal }) => {
      const data = await fetchCatalogPage(path, signal)
      if (!isBookPage(data, id, page)) throw new IncompleteBookPage(page)
      return data
    },
  }
  // 详情卸载或播放取消后，已经发出的页面请求仍可完成并填充缓存。
  const observer = new QueryObserver(queryClient, { ...options, enabled: false })
  const release = observer.subscribe(() => {})
  const request = queryClient.fetchQuery(options).finally(release)
  try {
    const data = await waitForPage(request, signal)
    if (!isBookPage(data, id, page)) throw new IncompleteBookPage(page)
    return data
  } catch (error) {
    signal?.throwIfAborted()
    if (usable && isCoolingDown(error)) return cached
    throw error
  }
}

export async function fetchBookPage(id: string, page: number, signal?: AbortSignal): Promise<BookAlbum> {
  const data = await readBookPage(id, page, signal)
  rememberPage(data)
  return data
}

/** 页码只辅助定位。实际章节 ID 不匹配时，按目录重新查找。 */
export async function findBookChapter(
  id: string,
  chapterId: string,
  signal?: AbortSignal,
  album?: BookAlbum,
) {
  signal?.throwIfAborted()
  if (album && (!validPageNumber(album.page) || !isBookPage(album, id, album.page))) album = undefined
  const hasChapter = (page: BookAlbum) => page.tracks?.some((track) => track.id === chapterId)
  if (album && hasChapter(album)) {
    rememberPage(album)
    return album
  }
  const hint = bookChapterPage(id, chapterId) ?? readBookChapterPoint(chapterId, id)?.page
  if (hint && validPageNumber(hint) && hint !== album?.page) {
    try {
      const candidate = await fetchBookPage(id, hint, signal)
      if (hasChapter(candidate)) return candidate
    } catch (error) {
      if (
        bookAlbumUnavailable(error) ||
        (!(error instanceof IncompleteBookPage) && !(error instanceof APIError && error.status === 404))
      )
        throw error
    }
    chapterPages().delete(chapterKey(id, chapterId))
  }
  let found: BookAlbum | undefined
  await loadBookEpisodes(album ?? (await fetchBookPage(id, 1, signal)), signal, (page) => {
    if (hasChapter(page)) {
      found = page
      return true
    }
  })
  return found
}

/** 按目录正序收集可用章节，定位时可在匹配的原始页停止。 */
export async function loadBookEpisodes(
  album: BookAlbum,
  signal?: AbortSignal,
  onPage?: (page: BookAlbum) => boolean | void,
  fromPage = 1,
): Promise<Track[]> {
  signal?.throwIfAborted()
  if (!validPageNumber(album.page) || !isBookPage(album, album.id, album.page))
    throw new IncompleteBookPage(album.page)

  const episodes = new Map<string, Track>()
  const lastPage = Math.max(1, Math.ceil(album.total / album.pageSize))
  const pageLimitError = () => new Error(`听书目录超过网页可读取的 ${MAX_CATALOG_PAGE} 页。`)
  if (lastPage > MAX_CATALOG_PAGE && !onPage) throw pageLimitError()

  const sameLayout = (data: BookAlbum) => data.total === album.total && data.pageSize === album.pageSize
  const addsChapter = (data: BookAlbum) =>
    !data.tracks?.length || data.tracks.some((track) => !episodes.has(track.id))

  for (let page = fromPage; page <= Math.min(lastPage, MAX_CATALOG_PAGE); page++) {
    signal?.throwIfAborted()
    const data =
      page === album.page && addsChapter(album)
        ? album
        : await readBookPage(
            album.id,
            page,
            signal,
            (candidate) => sameLayout(candidate) && addsChapter(candidate),
          )
    signal?.throwIfAborted()
    if (!sameLayout(data)) throw new Error('听书目录已更新，请刷新专辑后重试。')
    if (!addsChapter(data)) throw new Error(`听书目录第 ${page} 页返回重复章节，请刷新后重试。`)
    rememberPage(data)
    for (const track of data.tracks ?? []) {
      if (!episodes.has(track.id)) episodes.set(track.id, track)
    }
    const stop = onPage?.(data)
    signal?.throwIfAborted()
    if (stop) return [...episodes.values()]
  }

  if (lastPage > MAX_CATALOG_PAGE) throw pageLimitError()
  return [...episodes.values()]
}
