import { api, APIError, idPath, MAX_CATALOG_PAGE, queryClient } from './api'
import type { BookAlbum, Track } from './types'

const pageIntervalMs = 250
let nextPageRequest = 0

const validPageNumber = (page: number) => Number.isSafeInteger(page) && page >= 1 && page <= MAX_CATALOG_PAGE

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

function incompletePage(page: number) {
  return new Error(`听书目录第 ${page} 页缺少章节或分页信息不符，请刷新后重试。`)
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

// 取消目录操作时只结束该调用的等待，保留共享的页面请求。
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
  if (error instanceof APIError && (error.catalogRetryAt ?? 0) > Date.now()) {
    if (usable) return cached
    throw error
  }

  const request = queryClient.fetchQuery({
    queryKey,
    retry: false,
    ...(cached !== undefined && !usable ? { staleTime: 0 } : {}),
    queryFn: async ({ signal }) => {
      const data = await fetchCatalogPage(path, signal)
      if (!isBookPage(data, id, page)) throw incompletePage(page)
      return data
    },
  })
  const data = await waitForPage(request, signal)
  if (!isBookPage(data, id, page)) throw incompletePage(page)
  return data
}

export function fetchBookPage(id: string, page: number, signal?: AbortSignal): Promise<BookAlbum> {
  return readBookPage(id, page, signal)
}

/** 按目录正序收集可用章节，定位时可在匹配的原始页停止。 */
export async function loadBookEpisodes(
  album: BookAlbum,
  signal?: AbortSignal,
  onPage?: (page: BookAlbum) => boolean | void,
): Promise<Track[]> {
  signal?.throwIfAborted()
  if (!validPageNumber(album.page) || !isBookPage(album, album.id, album.page))
    throw incompletePage(album.page)

  const episodes = new Map<string, Track>()
  const lastPage = Math.max(1, Math.ceil(album.total / album.pageSize))
  const pageLimitError = () => new Error(`听书目录超过网页可读取的 ${MAX_CATALOG_PAGE} 页。`)
  if (lastPage > MAX_CATALOG_PAGE && !onPage) throw pageLimitError()

  const sameLayout = (data: BookAlbum) => data.total === album.total && data.pageSize === album.pageSize
  const addsChapter = (data: BookAlbum) =>
    !data.tracks?.length || data.tracks.some((track) => !episodes.has(track.id))

  for (let page = 1; page <= Math.min(lastPage, MAX_CATALOG_PAGE); page++) {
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
