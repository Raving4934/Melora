import { QueryObserver } from '@tanstack/react-query'
import { afterEach, expect, it, vi } from 'vitest'
import { api, idPath, MAX_CATALOG_PAGE, queryClient } from './api'
import { recordSyncedBookProgress } from './android-sync-progress'
import { fetchBookPage, findBookChapter, loadBookEpisodes } from './book-episodes'
import type { BookAlbum, Track } from './types'

const bookId = 'kw:book_album_128'
const pageKey = (page: number) => [`/audiobooks/albums/${idPath(bookId)}?page=${page}`]

function chapter(ordinal: number): Track {
  return {
    id: 'kw:' + ordinal,
    bookAlbumId: '128',
    providerId: 'kw',
    title: `第 ${ordinal} 集`,
    artist: '演播者',
    album: '长篇小说',
    duration: 300,
    coverUrl: '',
    qualities: [],
    canDownload: false,
  }
}

function album(page: number, tracks?: Track[], total = 5, pageSize = 2): BookAlbum {
  return {
    id: bookId,
    providerId: 'kw',
    title: '长篇小说',
    description: '',
    coverUrl: '',
    category: '有声专辑',
    trackCount: total,
    total,
    pageSize,
    page,
    tracks,
  }
}

function json(value: unknown, status = 200, headers: Record<string, string> = {}) {
  return new Response(JSON.stringify(value), {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  })
}

function stubPages(respond: (page: number) => Response | Promise<Response>) {
  const pages: number[] = []
  const fetcher = vi.fn(async (url: RequestInfo | URL) => {
    const page = Number(new URL(String(url), window.location.origin).searchParams.get('page'))
    pages.push(page)
    return respond(page)
  })
  vi.stubGlobal('fetch', fetcher)
  return pages
}

afterEach(() => {
  queryClient.clear()
  localStorage.clear()
  vi.unstubAllGlobals()
})

it('复用当前页和已缓存的第一页，拉取末页并保留章节的首次出现顺序', async () => {
  const first = album(1, [chapter(1), chapter(2)])
  const middle = album(2, [{ ...chapter(2), title: '重复标题' }, chapter(3)])
  const last = album(3, [chapter(4)])
  queryClient.setQueryData(pageKey(1), first)
  const pages = stubPages(() => json(last))
  const scanned = vi.fn()

  await expect(loadBookEpisodes(middle, undefined, scanned)).resolves.toEqual([1, 2, 3, 4].map(chapter))
  expect(scanned.mock.calls).toEqual([[first], [middle], [last]])
  expect(pages).toEqual([3])
  await expect(fetchBookPage(bookId, 3)).resolves.toEqual(last)
  expect(pages).toEqual([3])
})

it('作品目录为空时接受 Go 省略的 tracks', async () => {
  const pages = stubPages(() => json(null))

  await expect(loadBookEpisodes(album(1, undefined, 0))).resolves.toEqual([])
  expect(pages).toEqual([])
})

it.each([
  { name: '缺页', response: album(2), message: '第 2 页缺少章节' },
  { name: '错页', response: album(1, [chapter(1), chapter(2)]), message: '第 2 页缺少章节' },
  { name: '目录更新', response: album(2, [chapter(3), chapter(4)], 4), message: '目录已更新' },
])('$name 时明确中止扫描', async ({ response, message }) => {
  const pages = stubPages(() => json(response))
  const scanned = vi.fn()

  await expect(loadBookEpisodes(album(1, [chapter(1), chapter(2)]), undefined, scanned)).rejects.toThrow(
    message,
  )
  expect(scanned).toHaveBeenCalledTimes(1)
  expect(pages).toEqual([2])
})

it('页请求失败时立即停止，保留原始 API 错误供操作重试', async () => {
  const pages = stubPages(() =>
    json({ error: { code: 'catalog_unavailable', message: '章节来源不可用' } }, 502),
  )

  await expect(loadBookEpisodes(album(1, [chapter(1), chapter(2)]))).rejects.toMatchObject({
    code: 'catalog_unavailable',
    message: '章节来源不可用',
  })
  expect(pages).toEqual([2])
})

it('完全重复的页不能冒充完整目录，下次加载会重新读取该页', async () => {
  const first = album(1, [chapter(1), chapter(2)])
  const repeated = album(2, first.tracks)
  const last = album(3, [chapter(5)])
  queryClient.setQueryData(pageKey(2), repeated)
  queryClient.setQueryData(pageKey(3), last)
  const pages = stubPages(() => json(pages.length === 1 ? repeated : album(2, [chapter(3), chapter(4)])))

  await expect(loadBookEpisodes(first)).rejects.toThrow('第 2 页返回重复章节')
  await expect(loadBookEpisodes(first)).resolves.toEqual([1, 2, 3, 4, 5].map(chapter))
  expect(pages).toEqual([2, 2])
})

it('连续扫描中的网络页顺序发出并控制请求间隔', async () => {
  const times: number[] = []
  const pages = stubPages((page) => {
    times.push(performance.now())
    return json(album(page, page === 2 ? [chapter(3), chapter(4)] : [chapter(5)]))
  })

  await expect(loadBookEpisodes(album(1, [chapter(1), chapter(2)]))).resolves.toEqual(
    [1, 2, 3, 4, 5].map(chapter),
  )
  expect(pages).toEqual([2, 3])
  expect(times[1] - times[0]).toBeGreaterThanOrEqual(200)
})

it('同一页面的并发读取只发一次请求，取消一个扫描不会取消另一个扫描', async () => {
  let release!: () => void
  const gate = new Promise<void>((resolve) => {
    release = resolve
  })
  const pages = stubPages(async () => {
    await gate
    return json(album(2, [chapter(3), chapter(4)]))
  })
  const first = album(1, [chapter(1), chapter(2)])
  const owner = new AbortController()
  const canceled = expect(loadBookEpisodes(first, owner.signal)).rejects.toMatchObject({ name: 'AbortError' })
  const locate = loadBookEpisodes(first, undefined, (page) => page.page === 2)

  await vi.waitFor(() => expect(pages).toEqual([2]))
  owner.abort()
  await canceled
  release()
  await expect(locate).resolves.toEqual([1, 2, 3, 4].map(chapter))
  expect(pages).toEqual([2])
})

it('离开听书详情时，同一页正在被播放目录读取的请求继续完成', async () => {
  let release!: () => void
  const gate = new Promise<void>((resolve) => {
    release = resolve
  })
  const second = album(2, [chapter(3), chapter(4)], 4)
  const pages = stubPages(async () => {
    await gate
    return json(second)
  })
  const queryKey = pageKey(2)
  const detail = new QueryObserver(queryClient, {
    queryKey,
    queryFn: ({ signal }) => api<BookAlbum>(queryKey[0]!, { signal }),
  })
  const leaveDetail = detail.subscribe(() => {})

  await vi.waitFor(() => expect(pages).toEqual([2]))
  const playback = loadBookEpisodes(album(1, [chapter(1), chapter(2)], 4))
  leaveDetail()
  release()

  await expect(playback).resolves.toEqual([1, 2, 3, 4].map(chapter))
  expect(pages).toEqual([2])
})

it('目录限流冷却期间不会重复请求同一页', async () => {
  const pages = stubPages(() =>
    json({ error: { code: 'catalog_rate_limited', message: '目录请求频率受限' } }, 429, {
      'Retry-After': '60',
    }),
  )

  await expect(fetchBookPage(bookId, 1)).rejects.toMatchObject({ code: 'catalog_rate_limited' })
  await expect(fetchBookPage(bookId, 1)).rejects.toMatchObject({ code: 'catalog_rate_limited' })
  expect(pages).toEqual([1])
})

it('首次收到限流时继续使用已验证的同一页', async () => {
  const saved = album(1, [chapter(1), chapter(2)])
  queryClient.setQueryData(pageKey(1), saved, { updatedAt: Date.now() - 60 * 60_000 })
  const pages = stubPages(() =>
    json({ error: { code: 'catalog_rate_limited', message: '目录请求频率受限' } }, 429, {
      'Retry-After': '60',
    }),
  )

  await expect(fetchBookPage(bookId, 1)).resolves.toEqual(saved)
  expect(pages).toEqual([1])
})

it('没有缓存时按断点页码定位，章节移动后回到真实目录查找', async () => {
  const target = chapter(62)
  recordSyncedBookProgress(target, bookId, 22, 300, false, 31)
  const oldPage = album(31, [chapter(61), chapter(63)], 64)
  const newPage = album(2, [chapter(3), target], 64)
  const pages = stubPages((page) =>
    json(page === 31 ? oldPage : page === 2 ? newPage : album(1, [chapter(1), chapter(2)], 64)),
  )

  await expect(findBookChapter(bookId, target.id)).resolves.toEqual(newPage)
  expect(pages).toEqual([31, 1, 2])
})

it('断点提示页受限时立即停止查找', async () => {
  const target = chapter(72)
  recordSyncedBookProgress(target, bookId, 22, 300, false, 36)
  const pages = stubPages(() =>
    json({ error: { code: 'catalog_rate_limited', message: '目录请求频率受限' } }, 429, {
      'Retry-After': '60',
    }),
  )

  await expect(findBookChapter(bookId, target.id)).rejects.toMatchObject({ code: 'catalog_rate_limited' })
  expect(pages).toEqual([36])
})

it('第 50 页可以读取，超过接口上限后回报目录未覆盖', async () => {
  const pages = stubPages(() => json(null))
  const total = MAX_CATALOG_PAGE + 1
  for (let page = 1; page <= MAX_CATALOG_PAGE; page++) {
    queryClient.setQueryData(pageKey(page), album(page, [chapter(page)], total, 1))
  }
  const first = album(1, [chapter(1)], total, 1)
  const scan = vi.fn((page: BookAlbum) => page.page === MAX_CATALOG_PAGE)

  await expect(loadBookEpisodes(first, undefined, scan)).resolves.toHaveLength(MAX_CATALOG_PAGE)
  expect(scan).toHaveBeenLastCalledWith(album(MAX_CATALOG_PAGE, [chapter(MAX_CATALOG_PAGE)], total, 1))
  await expect(loadBookEpisodes(first, undefined, () => false)).rejects.toThrow('超过网页可读取的 50 页')
  await expect(loadBookEpisodes(first)).rejects.toThrow('超过网页可读取的 50 页')
  await expect(fetchBookPage(bookId, total)).rejects.toThrow('页码无效')
  await expect(fetchBookPage(bookId, 0)).rejects.toThrow('页码无效')
  await expect(fetchBookPage(bookId, 1.5)).rejects.toThrow('页码无效')
  expect(pages).toEqual([])
})
