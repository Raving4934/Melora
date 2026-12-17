import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { idPath, queryClient } from './api'
import { recordSyncedBookProgress } from './android-sync-progress'
import { player, usePlayer } from '../stores/player'
import type { BookAlbum } from './types'
import { playBook } from './play-book'

const id = 'kw:book_album_331'
const catalog = (page: number, total = 62): BookAlbum => ({
  id,
  title: '长篇故事',
  providerId: 'kw',
  description: '',
  coverUrl: '',
  trackCount: total,
  category: '听书',
  page,
  pageSize: 1,
  total,
  tracks: [
    {
      id: 'kw:' + page,
      providerId: 'kw',
      bookAlbumId: '331',
      title: '第' + page + '集',
      artist: '主播',
      album: '长篇故事',
      duration: 240,
      coverUrl: '',
      qualities: [],
      canDownload: false,
    },
  ],
})
const seed = (page: number, total = 62) =>
  queryClient.setQueryData([`/audiobooks/albums/${idPath(id)}?page=${page}`], catalog(page, total))

beforeEach(() => {
  queryClient.clear()
  vi.spyOn(player, 'play').mockResolvedValue()
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('不应发请求')))
})
afterEach(() => {
  queryClient.clear()
  localStorage.clear()
  usePlayer.setState(usePlayer.getInitialState())
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})
it('长书从当前页点播不会发起全书请求，播放全部回到首集并预留自动续页', async () => {
  const album = catalog(34)
  seed(1)
  await playBook(id, album.title, 'kw:34', undefined, album)
  expect(player.play).toHaveBeenCalledWith(
    album.tracks![0],
    album.tracks,
    expect.objectContaining({ bookQueue: 'window' }),
  )
  await playBook(id, album.title, undefined, 'restart', album)
  expect(player.play).toHaveBeenLastCalledWith(
    catalog(1).tracks![0],
    catalog(1).tracks,
    expect.objectContaining({ bookQueue: 'window', restart: true }),
  )
  expect(fetch).not.toHaveBeenCalled()
})
it('从最近收听跨页找到指定章节，末页不再请求续页', async () => {
  for (let page = 1; page <= 4; page++) seed(page, 4)
  await playBook(id, '长篇故事', 'kw:4', 'resume')
  expect(player.play).toHaveBeenCalledWith(
    catalog(4).tracks![0],
    catalog(4).tracks,
    expect.objectContaining({ collectionId: id, bookQueue: undefined }),
  )
  expect(fetch).not.toHaveBeenCalled()
})

it('刷新后从断点对应页继续收听，只请求该页', async () => {
  const album = catalog(38)
  const track = album.tracks![0]!
  recordSyncedBookProgress(track, id, 61, 240, false, album.page)
  vi.mocked(fetch).mockResolvedValue(Response.json(album))

  await playBook(id, album.title, track.id, 'resume')

  expect(player.play).toHaveBeenCalledWith(
    track,
    album.tracks,
    expect.objectContaining({ bookQueue: 'window' }),
  )
  expect(fetch).toHaveBeenCalledTimes(1)
  expect(String(vi.mocked(fetch).mock.calls[0]?.[0])).toContain('?page=38')
})
