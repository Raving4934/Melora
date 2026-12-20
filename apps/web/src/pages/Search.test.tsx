import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router'
import { APIError, queryClient } from '../lib/api'
import { CLIENT_DATA_KEYS, readClientData, removeClientData } from '../lib/data-identity'
import type { DiscoveryFeed, SearchResult, Track } from '../lib/types'
import { player } from '../stores/player'
import { SearchPage } from './Search'
import { PlaylistsPage } from './Playlists'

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
        <main>
          <SearchPage />
        </main>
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
  removeClientData(CLIENT_DATA_KEYS.savedMusic)
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('搜索结果摘要', () => {
  const path = '/search?q=first&type=album&source=all&page=1'
  let finish: (response: Response) => void
  beforeEach(() => {
    queryClient.setQueryData(['/providers'], [{ id: 'mg', name: '米咕', enabled: true }])
    queryClient.setQueryData([path], result)
    vi.mocked(fetch).mockImplementationOnce(
      () =>
        new Promise<Response>((resolve) => {
          finish = resolve
        }),
    )
  })

  it('更换关键词时保留列表，仅在数量旁显示进度并向读屏说明旧结果', async () => {
    const { container } = renderSearch('/search?q=first&type=album')
    const source = screen.getByRole('button', { name: '选择平台，当前聚合' })
    expect(container.querySelector('.result-scope')).toHaveTextContent('专辑结果 · 聚合')
    fireEvent.click(source)
    expect(screen.getByRole('button', { name: '聚合' })).toHaveAttribute('aria-pressed', 'true')
    fireEvent.keyDown(source, { key: 'Escape' })
    const row = screen.getByRole('link', { name: /雪中悍刀行/ })
    fireEvent.change(screen.getByRole('textbox', { name: '搜索关键词' }), { target: { value: 'second' } })
    fireEvent.submit(screen.getByRole('search'))
    expect(container.querySelector('.result-count .query-activity')).toBeInTheDocument()
    expect(container.querySelector('.search-result-region')).toHaveAttribute('aria-busy', 'true')
    expect(screen.getByText(/正在查询“second”，当前仍为“first”/)).toHaveClass('sr-only')
    expect(screen.getByRole('link', { name: /雪中悍刀行/ })).toBe(row)
    await waitFor(() =>
      expect(fetch).toHaveBeenCalledWith('/api/v1' + path.replace('q=first', 'q=second'), expect.anything()),
    )
    finish(Response.json({ ...result, total: 0, albums: [] }))
    expect(await screen.findByText('没有找到相关内容')).toBeVisible()
    expect(container.querySelector('.query-activity')).toBeNull()
  })

  it('局部失败和重试留在同一行，成功后移除提示并保留结果节点', async () => {
    queryClient.setQueryData(['catalog-warnings', path], ['mg'])
    queryClient.setQueryData(['catalog-issues', path], { mg: 'timeout' })
    const { container } = renderSearch('/search?q=first&type=album')
    const row = screen.getByRole('link', { name: /雪中悍刀行/ })
    const warning = container.querySelector('.search-summary .catalog-warning')
    expect(warning).toHaveTextContent('咪咕音乐未返回')
    expect(warning).toHaveAttribute('data-tooltip', '咪咕音乐的本次搜索请求超时')
    expect(warning).not.toHaveAttribute('title')
    expect(warning).not.toHaveClass('floating-warning')
    const retry = screen.getByRole('button', { name: '重试' })
    fireEvent.click(retry)
    await waitFor(() => expect(retry).toBeDisabled())
    expect(row).toBeInTheDocument()
    finish(Response.json(result))
    await waitFor(() => expect(retry).not.toBeInTheDocument())
    expect(screen.getByRole('link', { name: /雪中悍刀行/ })).toBe(row)
  })
})

it('首载独立占位六个热搜和六首推荐歌曲，返回缓存时不重现骨架', async () => {
  queryClient.setQueryData(
    ['/providers'],
    [
      { id: 'kw', name: '酷沃', enabled: true },
      { id: 'tx', name: '扣扣', enabled: false },
    ],
  )
  let complete!: (response: Response) => void
  vi.mocked(fetch).mockImplementation(async (path) => {
    if (path === '/api/v1/search/hot?source=all&enabled=kw')
      return Response.json({ words: [{ term: '实时词', source: 'kw' }] })
    if (path !== '/api/v1/recommendations/daily') throw new Error(String(path))
    return new Promise<Response>((resolve) => {
      complete = resolve
    })
  })
  const { container } = renderSearch('/search')
  expect(container.querySelector('.search-controls')?.firstElementChild).toHaveClass('search-type-tabs')
  expect(container.querySelector('.search-controls .chrome-backdrop')).toHaveAttribute('aria-hidden', 'true')
  const field = screen.getByRole('textbox', { name: '搜索关键词' })
  expect(container.querySelectorAll('.query-skeleton .suggestion')).toHaveLength(6)
  expect(container.querySelectorAll('.query-skeleton .track-row')).toHaveLength(6)
  expect(container.querySelector('.query-skeleton :is(button, a)')).toBeNull()
  await waitFor(() => {
    expect(fetch).toHaveBeenCalledWith('/api/v1/search/hot?source=all&enabled=kw', expect.anything())
    expect(fetch).toHaveBeenCalledWith('/api/v1/recommendations/daily', expect.anything())
  })
  complete(
    Response.json({
      tracks: [
        {
          id: 'kw:1',
          providerId: 'kw',
          title: '光',
          artist: '歌手甲',
          album: '专辑甲',
          duration: 68,
          coverUrl: '',
          qualities: [],
        },
      ],
    }),
  )
  const word = await screen.findByRole('button', { name: '实时词' })
  expect(word).toHaveTextContent('酷我音乐')
  expect(word).toHaveAccessibleDescription('酷我音乐')
  expect(word).not.toHaveAttribute('data-tooltip')
  expect(await screen.findByRole('button', { name: '播放 光' })).toBeVisible()
  expect(container.querySelector('.query-skeleton')).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: '专辑' }))
  expect(screen.getByRole('button', { name: '专辑甲' })).toBeVisible()
  fireEvent.click(screen.getByRole('button', { name: '歌曲' }))
  expect(screen.getByRole('textbox', { name: '搜索关键词' })).toBe(field)
  expect(container.querySelector('.query-skeleton')).toBeNull()
  expect(screen.getByRole('button', { name: '实时词' })).toBeVisible()
})

it.each([
  ['track', '.track-row'],
  ['album', '.album-item'],
  ['artist', '.artist-bubble'],
  ['playlist', '.collection-item'],
  ['book', '.collection-item'],
])('首次搜索 %s 时按当前类别占位且不可点击', (type, selector) => {
  queryClient.setQueryData(['/providers'], [])
  vi.mocked(fetch).mockImplementation(() => new Promise<Response>(() => {}))
  const { container } = renderSearch('/search?q=new&type=' + type)
  const skeleton = container.querySelector('.search-result-region .query-skeleton')
  expect(skeleton?.querySelector(selector)).toBeInTheDocument()
  expect(skeleton?.querySelector('button,a')).toBeNull()
})

it('从所选平台的推荐搜索复用当前类别并返回第一页', () => {
  const track: Track = {
    id: 'kw:1',
    providerId: 'kw',
    title: '测试歌曲',
    artist: '测试歌手',
    album: '测试专辑',
    duration: 60,
    coverUrl: '',
    qualities: [],
    canDownload: false,
  }
  const feed: DiscoveryFeed = {
    tracks: [
      track,
      { ...track, id: 'kw:2' },
      { ...track, id: 'wy:1', providerId: 'wy', artist: '其他平台歌手' },
    ],
    playlists: [],
    personalized: true,
    reason: '',
  }
  queryClient.setQueryData(['/recommendations/daily'], feed)
  queryClient.setQueryData([`/search?q=${encodeURIComponent(track.artist)}&type=artist&source=kw&page=1`], {
    ...result,
    total: 1,
    artists: [{ id: 'kw:artist-1', name: track.artist, coverUrl: '', trackCount: 1 }],
  })
  renderSearch('/search?type=artist&source=kw&page=3')

  expect(screen.queryByRole('button', { name: '其他平台歌手' })).not.toBeInTheDocument()
  fireEvent.click(screen.getByRole('button', { name: '测试歌手' }))
  expect(screen.getByRole('link', { name: /测试歌手/ })).toBeVisible()
  expect(screen.queryByText('第 3 页')).not.toBeInTheDocument()
  expect(screen.getByRole('button', { name: '歌手' })).toHaveAttribute('aria-pressed', 'true')
})

it('蜂窝歌手结果按原顺序跳转到同平台，缺图或无作品数仍保留可读名称', () => {
  const artists = ['我只吃晚饭', 'A & B', '甲', '乙', '丙', '丁'].map((name, index) => ({
    id: 'kw:' + index,
    name,
    trackCount: index,
    coverUrl: index ? '/covers/artist.svg' : '',
  }))
  queryClient.setQueryData(['/search?q=test&type=artist&source=kw&page=1'], {
    ...result,
    total: artists.length,
    artists,
  })
  const { container } = renderSearch('/search?q=test&type=artist&source=kw')
  const links = screen.getAllByRole('link')
  expect(links.map((link) => link.querySelector('.artist-label')?.textContent)).toEqual(
    artists.map((a) => a.name),
  )
  expect(links[0]).toHaveAccessibleName('我只吃晚饭')
  expect(links[0].querySelector('.artist-monogram')).toHaveTextContent('晚饭')
  expect(links[1]).toHaveAccessibleName('A & B 1 首作品')
  expect(links[1]).toHaveAttribute('href', '/search?q=A%20%26%20B&type=track&source=kw')
  expect(container.querySelectorAll('.artist-portrait img')).toHaveLength(5)
  expect(links.map((link) => link.closest<HTMLElement>('.artist-bubble')?.style.gridColumn)).toEqual([
    '2 / span 2',
    '4 / span 2',
    '1 / span 2',
    '3 / span 2',
    '5 / span 2',
    '3 / span 2',
  ])
  fireEvent.click(screen.getByRole('button', { name: '收藏 A & B' }))
  expect(screen.getByRole('button', { name: '取消收藏 A & B' })).toHaveAttribute('aria-pressed', 'true')
  expect(screen.getByRole('link', { name: 'A & B 1 首作品' })).toBe(links[1])
  expect(readClientData(CLIENT_DATA_KEYS.savedMusic)).toContain('"kind":"artist"')
  fireEvent.click(screen.getByRole('button', { name: '取消收藏 A & B' }))
  expect(screen.getByRole('button', { name: '收藏 A & B' })).toHaveAttribute('aria-pressed', 'false')
})

describe('搜索页有声书标签', () => {
  it('隐藏缓存结果中的失效有声专辑，本页全部失效时仍可继续翻页', async () => {
    const stale = { ...result.albums[0]!, id: 'kw:book_album_13492504', title: '少年药王|免费精品' }
    const next = { ...stale, id: 'kw:book_album_30572450', title: '少年药王 | 免费精品', trackCount: 963 }
    const path = `/search?q=${encodeURIComponent(stale.title)}&type=book&source=kw`
    const chapterKey = [`/audiobooks/albums/${encodeURIComponent(stale.id)}?page=1`]
    queryClient.setQueryData([path + '&page=1'], { ...result, hasMore: true, albums: [stale] })
    queryClient.setQueryData([path + '&page=2'], { ...result, albums: [next] })
    await expect(
      queryClient.fetchQuery({
        queryKey: chapterKey,
        queryFn: async () => {
          throw new APIError('没有此专辑', 404, 'book_album_missing')
        },
      }),
    ).rejects.toMatchObject({ code: 'book_album_missing' })

    renderSearch(path)
    expect(screen.queryByRole('link', { name: `打开有声专辑 ${stale.title}` })).not.toBeInTheDocument()
    expect(screen.getByRole('heading', { name: '本页暂无可用版本' })).toBeVisible()
    fireEvent.click(screen.getByRole('button', { name: '下一页' }))
    expect(screen.getByRole('link', { name: `打开有声专辑 ${next.title}` })).toBeVisible()
    expect(screen.getByText('第 2 页')).toBeVisible()
  })

  it('展示酷我有声书结果并链接到章节页，同时隐藏平台筛选', () => {
    const q = '凡人修仙传'
    const path = `/search?q=${encodeURIComponent(q)}&type=book&source=kw&page=1`
    queryClient.setQueryData([path], result)
    renderSearch(`/search?q=${encodeURIComponent(q)}&type=book`)

    expect(screen.getByRole('button', { name: '有声书' })).toHaveAttribute('aria-pressed', 'true')
    expect(screen.getByText('有声书结果来自酷我音乐')).toBeVisible()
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

  it('从其它类型切到有声书时改用酷我目录，不携带平台筛选', () => {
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
    const favorite = screen.getByRole('button', { name: '收藏 Mojito' })
    expect(link).not.toContainElement(favorite)
    fireEvent.click(favorite)
    expect(favorite).toHaveAccessibleName('取消收藏 Mojito')
    expect(favorite).toHaveAttribute('aria-pressed', 'true')
    expect(screen.getByRole('link', { name: /Mojito/ })).toBe(link)
    expect(readClientData(CLIENT_DATA_KEYS.savedMusic)).toContain('"kind":"album"')
    const play = vi.spyOn(player, 'playCollection').mockResolvedValue()
    const track = {
      id: 'kw:1',
      providerId: 'kw',
      album: 'Mojito',
      title: '主题曲',
      artist: '周杰伦',
      duration: 90,
      coverUrl: '',
      qualities: [],
      canDownload: false,
    }
    queryClient.setQueryData(['/search?q=Mojito&type=track&source=kw&page=1'], {
      ...result,
      tracks: [track, { ...track, id: 'kw:2', album: '另一张专辑' }],
    })
    fireEvent.click(link)
    fireEvent.click(screen.getAllByRole('button', { name: '播放 主题曲' })[0]!)
    expect(play).toHaveBeenCalledWith('album:kw:album_14365066', [track], track)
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

it('歌单广场越界地址只读取第 50 页，忽略错误的续页标记并可返回第一页', async () => {
  queryClient.setQueryData(['/providers'], [{ id: 'wy', enabled: true, name: '网抑云' }])
  queryClient.setQueryData(['/playlist-categories?source=wy'], { categories: [] })
  const paths: string[] = []
  vi.mocked(fetch).mockImplementation(async (input) => {
    paths.push(String(input))
    return Response.json([], { headers: { 'X-Melora-Has-More': 'true' } })
  })
  render(
    <MemoryRouter initialEntries={['/playlists?page=51']}>
      <QueryClientProvider client={queryClient}>
        <PlaylistsPage />
      </QueryClientProvider>
    </MemoryRouter>,
  )
  await screen.findByText('这一页没有更多歌单')
  expect(paths).toEqual(['/api/v1/playlists?category=all&source=wy&page=50'])
  expect(screen.queryByRole('button', { name: '加载更多' })).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: '回到第一页' }))
  await waitFor(() => expect(paths[1]).toBe('/api/v1/playlists?category=all&source=wy&page=1'))
})

it('搜索框记住已提交的关键词，清空后可复用并清除记录', async () => {
  queryClient.setQueryData(['/recommendations/daily'], { tracks: [], playlists: [] })
  queryClient.setQueryData(['/search?q=Melora&type=track&source=all&page=1'], { ...result, total: 0 })
  renderSearch('/search')
  const field = screen.getByRole('textbox', { name: '搜索关键词' })
  fireEvent.change(field, { target: { value: '  Melora  ' } })
  fireEvent.submit(screen.getByRole('search'))
  expect(field).toHaveValue('Melora')
  const main = screen.getByRole('main')
  main.scrollTop = 158
  fireEvent.click(screen.getByRole('button', { name: '清除关键词' }))
  expect(main.scrollTop).toBe(0)
  expect(field).toHaveValue('')
  fireEvent.click(screen.getByRole('button', { name: 'Melora' }))
  expect(field).toHaveValue('Melora')
  fireEvent.click(screen.getByRole('button', { name: '清除关键词' }))
  expect(screen.getAllByRole('button', { name: 'Melora' })).toHaveLength(1)
  fireEvent.click(screen.getByRole('button', { name: '清空搜索历史' }))
  await waitFor(() => expect(screen.queryByRole('heading', { name: '搜索历史' })).not.toBeInTheDocument())
})

it('四个音乐类别共用记录，听书的记录与清除操作相互独立', async () => {
  queryClient.setQueryData(['/providers'], [])
  queryClient.setQueryData(['/recommendations/daily'], { tracks: [], playlists: [] })
  queryClient.setQueryData(['/playlists?category=all&source=all&page=1'], [])
  queryClient.setQueryData(['/audiobooks/home'], { channels: [], ranks: [] })
  queryClient.setQueryData(['/search?q=Paper&type=track&source=all&page=1'], { ...result, total: 0 })
  queryClient.setQueryData(['/search?q=Novel&type=book&source=kw&page=1'], result)
  queryClient.setQueryData(['/search?q=Paper&type=artist&source=all&page=1'], {
    ...result,
    total: 1,
    artists: [{ id: 'kw:artist-1', name: 'Paper Artist', coverUrl: '', trackCount: 1 }],
  })
  renderSearch('/search')
  const field = screen.getByRole('textbox', { name: '搜索关键词' })
  const input = (term: string) => {
    fireEvent.change(field, { target: { value: term } })
    fireEvent.submit(screen.getByRole('search'))
    fireEvent.click(screen.getByRole('button', { name: '清除关键词' }))
  }
  const switchType = (name: string) => fireEvent.click(screen.getByRole('button', { name }))
  const historyButton = (name: string) =>
    within(screen.getByRole('region', { name: '搜索历史' })).getByRole('button', { name })

  input('Paper')
  for (const type of ['歌单', '专辑', '歌手']) {
    switchType(type)
    expect(historyButton('Paper')).toBeVisible()
  }
  fireEvent.click(historyButton('Paper'))
  expect(screen.getByRole('link', { name: /Paper Artist/ })).toBeVisible()
  fireEvent.click(screen.getByRole('button', { name: '清除关键词' }))

  switchType('有声书')
  expect(screen.queryByRole('region', { name: '搜索历史' })).not.toBeInTheDocument()
  input('Novel')
  expect(historyButton('Novel')).toBeVisible()
  expect(screen.queryByRole('button', { name: 'Paper' })).not.toBeInTheDocument()

  switchType('歌曲')
  expect(historyButton('Paper')).toBeVisible()
  expect(screen.queryByRole('button', { name: 'Novel' })).not.toBeInTheDocument()
  fireEvent.click(screen.getByRole('button', { name: '清空搜索历史' }))
  await waitFor(() => expect(screen.queryByRole('region', { name: '搜索历史' })).not.toBeInTheDocument())
  switchType('有声书')
  expect(historyButton('Novel')).toBeVisible()
})

it('选择平台后不沿用聚合热搜，点击单平台词条沿用平台并从第一页搜索', async () => {
  queryClient.setQueryData(
    ['/providers'],
    [
      { id: 'tx', enabled: true, name: '扣扣' },
      { id: 'kw', enabled: true, name: '酷沃' },
    ],
  )
  queryClient.setQueryData(['/recommendations/daily'], { tracks: [] })
  queryClient.setQueryData(['/charts/featured?source=tx&batch=1'], { items: [] })
  queryClient.setQueryData(['/search/hot?source=all&enabled=tx,kw'], {
    words: [{ term: '聚合热词', source: 'kw' }],
  })
  queryClient.setQueryData(['/search?q=A%20%26%20B&type=track&source=tx&page=1'], { total: 0 })
  vi.mocked(fetch).mockResolvedValueOnce(Response.json({ words: [{ term: 'A & B', source: 'tx' }] }))
  renderSearch('/search?page=3')
  expect(screen.getByRole('region', { name: '多平台实时热搜' })).toHaveTextContent('聚合热词')
  fireEvent.click(screen.getByRole('button', { name: '选择平台，当前聚合' }))
  fireEvent.click(screen.getByRole('button', { name: 'QQ音乐' }))
  expect(localStorage.getItem('melora:search-platform:v1')).toBe('tx')
  expect(screen.queryByText('聚合热词')).toBeNull()
  fireEvent.click(await screen.findByRole('button', { name: 'A & B' }))
  expect(screen.getByRole('textbox')).toHaveValue('A & B')
  expect(screen.getByText('没有找到相关内容')).toBeVisible()
  expect(screen.getByRole('button', { name: '选择平台，当前QQ音乐' })).toBeVisible()
  expect(fetch).toHaveBeenCalledTimes(1)
})

it('热搜失败可单独重试，保留推荐列表', async () => {
  queryClient.setQueryData(['/auth/session'], { deployMode: 'nas' })
  queryClient.setQueryData(['/providers'], [{ id: 'wy', enabled: true, name: '网抑云' }])
  queryClient.setQueryData(['/recommendations/daily'], {
    tracks: [
      { id: 'wy:one', providerId: 'wy', title: '保留的歌曲', artist: '歌手甲', duration: 100, qualities: [] },
    ],
  })
  let attempts = 0
  vi.mocked(fetch).mockImplementation(async (path) => {
    if (path !== '/api/v1/search/hot?source=all&enabled=wy') throw new Error(String(path))
    attempts++
    return attempts === 1
      ? Response.json({}, { status: 503 })
      : Response.json({ words: [{ term: '重试成功', source: 'wy' }] })
  })
  renderSearch('/search')
  const song = screen.getByRole('button', { name: '播放 保留的歌曲' })
  fireEvent.click(await screen.findByRole('button', { name: '重试' }))
  expect(await screen.findByRole('button', { name: '重试成功' })).toBeVisible()
  expect(attempts).toBe(2)
  expect(screen.getByRole('button', { name: '播放 保留的歌曲' })).toBe(song)
})

it('单平台空推荐仅从该平台的榜单补充，重复曲目只展示一次', () => {
  const track = {
    id: 'tx:a',
    providerId: 'tx',
    title: '潮汐',
    artist: '测试歌手',
    album: '专辑',
    duration: 35,
    coverUrl: '',
    qualities: [],
    canDownload: false,
  }
  const other = { ...track, id: 'wy:a', providerId: 'wy', title: '其他平台' }
  queryClient.setQueryData(['/providers'], [{ id: 'tx', enabled: true, name: '扣扣' }])
  queryClient.setQueryData(['/recommendations/daily'], { tracks: [other], playlists: [] })
  queryClient.setQueryData(['/charts/featured?source=tx&batch=1'], {
    items: [{ tracks: [track, track, other] }],
  })
  renderSearch('/search?source=tx')
  expect(screen.getByRole('region', { name: 'QQ音乐实时热搜' })).not.toHaveTextContent('潮汐')
  expect(screen.getByRole('heading', { name: /平台推荐/ })).toBeVisible()
  expect(screen.getAllByRole('button', { name: '播放 潮汐' })).toHaveLength(1)
  expect(screen.queryByText('其他平台')).not.toBeInTheDocument()
  const trigger = screen.getByRole('button', { name: '选择平台，当前QQ音乐' })
  fireEvent.click(trigger)
  const selected = screen.getByRole('button', { name: 'QQ音乐' })
  expect(selected).toHaveAttribute('aria-pressed', 'true')
  fireEvent.keyDown(selected, { key: 'Escape' })
  expect(trigger).toHaveFocus()
  expect(trigger).toHaveAttribute('aria-expanded', 'false')
})

it('歌单探索换批只更新六个探索入口，保留推荐节点，末批补满且排除推荐', () => {
  const directory = Array.from({ length: 11 }, (_, i) => ({
    id: 'wy:' + i,
    providerId: 'wy',
    title: '测试歌单' + i,
    coverUrl: '',
    trackCount: 10,
    category: '',
    description: '',
  }))
  queryClient.setQueryData(['/playlists?category=all&source=all&page=1'], directory)
  queryClient.setQueryData(['/recommendations/daily'], {
    tracks: [],
    playlists: [directory[0], directory[7]],
  })
  renderSearch('/search?type=playlist')
  const explore = within(screen.getByRole('region', { name: '歌单探索' }))
  const picks = within(screen.getByRole('region', { name: '猜你喜欢' }))
  const target = picks.getByRole('link', { name: '打开歌单 测试歌单7' })
  expect(explore.getAllByRole('link')).toHaveLength(6)
  expect(explore.getByText('测试歌单0')).toBeVisible()
  fireEvent.click(explore.getByRole('button', { name: '换一批' }))
  expect(explore.getByText('测试歌单6')).toBeVisible()
  expect(explore.queryByText('测试歌单7')).toBeNull()
  expect(new Set(explore.getAllByRole('link').map((link) => link.getAttribute('href'))).size).toBe(6)
  expect(picks.getByRole('link', { name: '打开歌单 测试歌单7' })).toBe(target)
  fireEvent.click(explore.getByRole('button', { name: '换一批' }))
  expect(explore.queryByText('测试歌单6')).toBeNull()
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
