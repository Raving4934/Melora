import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { queryClient } from './api'
import { activateDataIdentity, CLIENT_DATA_KEYS, readClientData } from './data-identity'
import { setFavorite } from './favorites'
import { clearRecentSources, librarySources, prepareRecentSource } from './library-sources'
import type { Collection, HistoryEntry, Track } from './types'

const bookId = 'kw:book_album_7'
const bookPath = '/audiobooks/albums/kw%3Abook_album_7?page=2'
const historyPath = '/library/history/entries'
const favoritesPath = '/library/favorites/tracks'
const chapter: Track = {
  id: 'kw:77',
  providerId: 'kw',
  title: '第二集',
  album: '夜航故事',
  artist: '演示播音',
  coverUrl: '',
  duration: 260,
  qualities: ['standard'],
  canDownload: false,
}
const book: Collection = {
  id: bookId,
  providerId: 'kw',
  title: '夜航故事',
  category: '有声专辑',
  coverUrl: '',
  description: '',
  trackCount: 2,
  tracks: [chapter],
}
const entry: HistoryEntry = {
  track: chapter,
  kind: 'audiobook',
  contextId: book.id,
  playedAt: 1,
  playCount: 1,
  completedCount: 0,
  skipCount: 0,
  listenedMs: 0,
}

beforeEach(() => {
  localStorage.clear()
  queryClient.clear()
  activateDataIdentity({ generation: 'a'.repeat(32), resetLegacy: true })
})
afterEach(() => {
  queryClient.clear()
  vi.unstubAllGlobals()
})

it('直接读取榜单目录和第二页听书章节的实际关联，不请求详情', () => {
  vi.stubGlobal('fetch', vi.fn())
  queryClient.setQueryData(
    ['/charts?source=all'],
    [null, { id: 'wy:456', title: 42 }, { id: 'wy:123', title: '热歌榜', coverUrl: '/cover.png' }],
  )
  queryClient.setQueryData([bookPath], book)
  const { collections, chapters } = librarySources()
  expect(collections.get('wy:123')).toEqual({ title: '热歌榜', coverUrl: '/cover.png', chart: true })
  expect(collections.has('wy:456')).toBe(false)
  expect(chapters.get(chapter.id)).toBe(bookId)
  expect(fetch).not.toHaveBeenCalled()
})

it('成功保存播放记录后才持久化集合标题，目录缓存清掉后仍可找回', () => {
  const id = 'tx:chart_17'
  const track = { ...chapter, album: '原唱专辑', coverUrl: '/song.png' }
  queryClient.setQueryData(['/charts/tx%3Achart_17'], {
    id,
    title: '新歌榜',
    coverUrl: '/board.png',
  })
  const written = prepareRecentSource(id, track)
  expect(readClientData(CLIENT_DATA_KEYS.librarySources)).toBeNull()
  queryClient.clear()
  written?.()
  expect(librarySources().collections.get(id)).toEqual({
    title: '新歌榜',
    coverUrl: '/board.png',
    chart: true,
  })
  expect(prepareRecentSource('tx:playlist_7', track)).toBeUndefined()
})

it('未听过的章节收藏后保留真实归属，失败与取消分别保留和移除', async () => {
  queryClient.setQueryData([bookPath], book)
  queryClient.setQueryData([favoritesPath], [])
  const send = vi
    .fn()
    .mockImplementationOnce(async () => new Response(null, { status: 204 }))
    .mockImplementationOnce(async () => Response.json({ error: { message: '保存失败' } }, { status: 503 }))
    .mockImplementationOnce(async () => new Response(null, { status: 204 }))
  vi.stubGlobal('fetch', send)

  await expect(setFavorite('tracks', chapter, true)).resolves.toBe(true)
  queryClient.removeQueries({ queryKey: [bookPath] })
  expect(librarySources().chapters.get(chapter.id)).toBe(bookId)
  await expect(setFavorite('tracks', chapter, false)).rejects.toThrow('保存失败')
  expect(librarySources().chapters.get(chapter.id)).toBe(bookId)
  await expect(setFavorite('tracks', chapter, false)).resolves.toBe(true)
  expect(librarySources().chapters.has(chapter.id)).toBe(false)
})

it('清空历史保留已收藏章节的归属，较早的播放响应不会重新存入集合', () => {
  queryClient.setQueryData([favoritesPath], [chapter])
  queryClient.setQueryData([historyPath], [entry])
  prepareRecentSource(book.id, chapter)?.()
  const delayed = prepareRecentSource('local:late', chapter, '旧歌单')
  clearRecentSources()
  queryClient.clear()
  delayed?.()
  const { collections, chapters } = librarySources()
  expect(collections.size).toBe(0)
  expect(chapters.get(chapter.id)).toBe(bookId)
})

it('切换数据代际清除缓存快照，迟到提交不写入新库', () => {
  prepareRecentSource(book.id, chapter)?.()
  const delayed = prepareRecentSource('local:late', chapter, '旧歌单')
  activateDataIdentity({ generation: 'b'.repeat(32), resetLegacy: true })
  delayed?.()
  expect(librarySources().collections.size).toBe(0)
  expect(readClientData(CLIENT_DATA_KEYS.librarySources)).toBeNull()
})
