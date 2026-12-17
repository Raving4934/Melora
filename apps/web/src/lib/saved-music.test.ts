import { act, cleanup, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { notify } from '../stores/ui'
import { activateDataIdentity, CLIENT_DATA_KEYS, clientDataStorageKey, readClientData } from './data-identity'
import { savedMusicPath, toggleSavedMusic, useSavedMusic, type SavedMusic } from './saved-music'

vi.mock('../stores/ui', () => ({ notify: vi.fn() }))

const artist: SavedMusic = {
  id: 'kw:artist_1',
  title: 'A & B',
  source: 'kw',
  kind: 'artist',
  trackCount: 3,
}
const album: SavedMusic = {
  id: 'kw:album_1',
  title: '夜航',
  artist: artist.title,
  source: 'all',
  kind: 'album',
  coverUrl: '/covers/album.jpg',
  trackCount: 7,
}

const scope = { generation: 'a'.repeat(32), resetLegacy: true }
const otherScope = { generation: 'b'.repeat(32), resetLegacy: true }
const storageKey = CLIENT_DATA_KEYS.savedMusic

beforeEach(() => {
  localStorage.clear()
  activateDataIdentity(scope)
  vi.clearAllMocks()
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

it('收藏立即写入当前数据代际，聚合与单平台视图共用同一收藏', () => {
  const { result, unmount } = renderHook(useSavedMusic)
  act(() => toggleSavedMusic(artist))
  act(() => toggleSavedMusic(album))
  expect(result.current).toEqual([album, artist])
  expect(readClientData(storageKey)).toBe(JSON.stringify([album, artist]))
  expect(localStorage.getItem(storageKey)).toBeNull()
  expect(savedMusicPath(artist)).toBe('/search?q=A%20%26%20B&type=track&source=kw')
  expect(savedMusicPath(album)).toBe('/search?q=%E5%A4%9C%E8%88%AA&type=track&source=all')
  unmount()
  expect(renderHook(useSavedMusic).result.current).toEqual([album, artist])
  act(() => toggleSavedMusic({ ...artist, source: 'all' }))
  expect(readClientData(storageKey)).toBe(JSON.stringify([album]))
})

it('切换数据库后立即隔离收藏，只响应当前代际的标签页更新', () => {
  const { result } = renderHook(useSavedMusic)
  act(() => toggleSavedMusic(album))
  const oldKey = clientDataStorageKey(storageKey)
  act(() => {
    activateDataIdentity(otherScope)
  })
  expect(result.current).toEqual([])
  const newKey = clientDataStorageKey(storageKey)
  act(() => {
    localStorage.setItem(oldKey, JSON.stringify([album]))
    window.dispatchEvent(new StorageEvent('storage', { key: oldKey }))
  })
  expect(result.current).toEqual([])
  act(() => {
    localStorage.setItem(newKey, JSON.stringify([artist, { id: 'invalid' }]))
    window.dispatchEvent(new StorageEvent('storage', { key: newKey }))
  })
  expect(result.current).toEqual([artist])
})

it('存储配额或读取权限异常时保留原收藏，只显示失败提示', () => {
  const { result } = renderHook(useSavedMusic)
  act(() => toggleSavedMusic(artist))
  const before = result.current
  vi.mocked(notify).mockClear()
  const write = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
    throw new DOMException('Quota', 'QuotaExceededError')
  })
  act(() => toggleSavedMusic(artist))
  expect(result.current).toBe(before)
  expect(readClientData(storageKey)).toBe(JSON.stringify([artist]))
  expect(notify).toHaveBeenCalledExactlyOnceWith(expect.any(String), 'error')
  write.mockRestore()
  vi.mocked(notify).mockClear()
  const read = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
    throw new DOMException('denied', 'SecurityError')
  })
  act(() => toggleSavedMusic(album))
  read.mockRestore()
  expect(readClientData(storageKey)).toBe(JSON.stringify([artist]))
  expect(notify).toHaveBeenCalledExactlyOnceWith(expect.any(String), 'error')
})
