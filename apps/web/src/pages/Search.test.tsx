import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router'
import { queryClient } from '../lib/api'
import type { SearchResult } from '../lib/types'
import { SearchPage } from './Search'
import { PlaylistsPage } from './Browse'

const result: SearchResult = {
  total: 2,
  hasMore: false,
  tracks: [],
  playlists: [],
  artists: [],
  albums: [
    {
      id: 'kw:book_album_14593455',
      title: '雪中悍刀行',
      artist: '声娱文化',
      coverUrl: '',
      trackCount: 388,
    },
    {
      id: 'kw:book_album_14693800',
      title: '凡人修仙传',
      artist: '微媒有道',
      coverUrl: '',
      trackCount: 1926,
    },
  ],
}

function renderSearch(path: string) {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <QueryClientProvider client={queryClient}>
        <SearchPage />
      </QueryClientProvider>
    </MemoryRouter>,
  )
}

beforeEach(() => {
  queryClient.clear()
  queryClient.setDefaultOptions({ queries: { retry: false, staleTime: 30_000 } })
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('本测试不应触发网络请求')))
  queryClient.setQueryData(['/library/favorites/tracks'], [])
})
afterEach(() => {
  localStorage.removeItem('melora:search-platform:v1')
  cleanup()
  queryClient.clear()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('搜索页有声书标签', () => {
  it('展示酷沃有声书结果并链接到章节页，同时隐藏平台筛选', () => {
    const q = '凡人修仙传'
    const path = `/search?q=${encodeURIComponent(q)}&type=book&source=kw&page=1`
    queryClient.setQueryData([path], result)
    renderSearch(`/search?q=${encodeURIComponent(q)}&type=book`)

    expect(screen.getByRole('button', { name: '有声书' })).toHaveAttribute('aria-pressed', 'true')
    expect(screen.getByText('有声书结果来自酷沃')).toBeVisible()
    expect(screen.getByRole('link', { name: /打开有声专辑 凡人修仙传/ })).toHaveAttribute(
      'href',
      '/audiobooks/albums/kw%3Abook_album_14693800',
    )
    expect(screen.getByRole('link', { name: /打开有声专辑 雪中悍刀行/ })).toHaveAttribute(
      'href',
      '/audiobooks/albums/kw%3Abook_album_14593455',
    )
    expect(screen.getByText(/1926 集/)).toBeVisible()
  })

  it('从其它类型切到有声书时改用酷沃目录，不携带平台筛选', () => {
    const q = '凡人修仙传'
    const bookPath = `/search?q=${encodeURIComponent(q)}&type=book&source=kw&page=1`
    queryClient.setQueryData([bookPath], result)
    renderSearch(`/search?q=${encodeURIComponent(q)}&type=track&source=all`)

    expect(screen.getByRole('button', { name: '歌曲' })).toHaveAttribute('aria-pressed', 'true')
    fireEvent.click(screen.getByRole('button', { name: '有声书' }))
    expect(screen.getByRole('link', { name: /打开有声专辑 凡人修仙传/ })).toHaveAttribute(
      'href',
      '/audiobooks/albums/kw%3Abook_album_14693800',
    )
  })

  it('普通专辑结果继续按曲目搜索，不跳听书详情', () => {
    const q = '周杰伦'
    const path = `/search?q=${encodeURIComponent(q)}&type=album&source=kw&page=1`
    queryClient.setQueryData([path], {
      ...result,
      total: 1,
      albums: [
        {
          id: 'kw:album_14365066',
          title: 'Mojito',
          artist: '周杰伦',
          coverUrl: '',
          trackCount: 1,
        },
      ],
    })
    renderSearch(`/search?q=${encodeURIComponent(q)}&type=album&source=kw`)

    const link = screen.getByRole('link', { name: /Mojito/ })
    expect(link).toHaveAttribute('href', `/search?q=${encodeURIComponent('Mojito')}&type=track&source=kw`)
    expect(link.getAttribute('href')).not.toContain('/audiobooks/')
  })
})

it('聚合分页按平台剩余结果继续翻页，最后一页仍可返回上一页', () => {
  const q = '测试'
  for (const page of [1, 2, 3]) {
    const path = `/search?q=${encodeURIComponent(q)}&type=track&source=all&page=${page}`
    queryClient.setQueryData([path], { ...result, albums: [], total: 75, pageSize: 60, hasMore: page < 3 })
  }
  renderSearch(`/search?q=${encodeURIComponent(q)}`)

  const next = screen.getByRole('button', { name: '下一页' })
  fireEvent.click(next)
  expect(screen.getByText('第 2 页')).toBeVisible()
  expect(next).toBeEnabled()
  fireEvent.click(next)
  expect(screen.getByText('第 3 页')).toBeVisible()
  expect(next).toBeDisabled()
  fireEvent.click(screen.getByRole('button', { name: '上一页' }))
  expect(screen.getByText('第 2 页')).toBeVisible()
})

it('即使上游仍有结果，搜索达到可请求的第 50 页就停止翻页', () => {
  for (const page of [49, 50]) {
    queryClient.setQueryData([`/search?q=melora&type=track&source=all&page=${page}`], {
      ...result,
      total: 3300,
      hasMore: true,
    })
  }
  renderSearch('/search?q=melora&page=49')
  const next = screen.getByRole('button', { name: '下一页' })
  expect(next).toBeEnabled()
  fireEvent.click(next)
  expect(screen.getByText('第 50 页')).toBeVisible()
  expect(next).toBeDisabled()
  expect(screen.getByRole('button', { name: '上一页' })).toBeEnabled()
})

it('歌单广场的越界地址按目录上限读取，末页仍可返回', () => {
  queryClient.setQueryData(['/playlist-categories?source=all'], { categories: [] })
  const listPath = '/playlists?category=all&source=all&page=50'
  queryClient.setQueryData([listPath], [])
  queryClient.setQueryData(['catalog-pagination', listPath], true)
  render(
    <MemoryRouter initialEntries={['/playlists?page=51']}>
      <QueryClientProvider client={queryClient}>
        <PlaylistsPage />
      </QueryClientProvider>
    </MemoryRouter>,
  )
  expect(screen.queryAllByText('第 50 页').length).toBeGreaterThan(0)
  expect(
    screen
      .getAllByRole('button', { name: '下一页' })
      .every((button) => (button as HTMLButtonElement).disabled),
  ).toBe(true)
  expect(screen.getAllByRole('button', { name: '上一页' })[0]).toBeEnabled()
})

it('再次打开搜索使用上次平台，显式聚合时显示每首歌的真实来源', () => {
  localStorage.setItem('melora:search-platform:v1', 'tx')
  queryClient.setQueryData(
    ['/providers'],
    [
      { id: 'tx', name: 'QQ音乐', enabled: true },
      { id: 'wy', name: '网易云音乐', enabled: true },
    ],
  )
  const song = {
    id: 'tx:1',
    providerId: 'tx',
    title: '单平台歌曲',
    artist: '甲',
    album: '测试',
    coverUrl: '',
    duration: 100,
    qualities: [],
    canDownload: false,
  }
  queryClient.setQueryData(['/search?q=t&type=track&source=tx&page=1'], { ...result, tracks: [song] })
  queryClient.setQueryData(['/search?q=t&type=track&source=all&page=1'], {
    ...result,
    tracks: [song, { ...song, title: '第二首', providerId: 'wy', id: 'wy:2' }],
  })
  queryClient.setQueryData(['/library/favorites/tracks'], [])
  const view = renderSearch('/search?q=t')
  expect(screen.getByText(song.title)).toBeVisible()
  expect(screen.queryByText('第二首')).toBeNull()
  view.unmount()
  renderSearch('/search?q=t&source=all')
  expect(screen.getByText(song.title).closest('.track-row')).toHaveTextContent('QQ音乐')
  expect(screen.getByText('第二首').closest('.track-row')).toHaveTextContent('网易云音乐')
  expect(localStorage.getItem('melora:search-platform:v1')).toBe('tx')
})
