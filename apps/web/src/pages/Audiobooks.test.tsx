import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter, Route, Routes, useNavigate } from 'react-router'
import { queryClient } from '../lib/api'
import type { BookAlbum, BookHome, BookRankResult, HistoryEntry } from '../lib/types'
import { player, usePlayer } from '../stores/player'
import { AudioBooksPage, AudiobookAlbumPage, BookLibraryPage, BookRankPage } from './Audiobooks'

const home: BookHome = {
  channels: [
    {
      id: 'kw:book_18',
      title: '小说',
      sections: [
        {
          id: 'kw:book_18_1',
          title: '小编推荐',
          items: [
            {
              id: 'kw:book_album_102904',
              providerId: 'kw',
              title: '话说泰山',
              description: '长篇评书',
              coverUrl: '',
              trackCount: 0,
              category: '有声专辑',
            },
            {
              id: 'kw:book_album_204403',
              providerId: 'kw',
              title: '白眉大侠',
              description: '单田芳评书',
              coverUrl: '',
              trackCount: 0,
              category: '有声专辑',
            },
          ],
        },
      ],
    },
  ],
  ranks: [
    { id: '13', name: '热播榜', tags: [{ id: '27', name: '总榜' }] },
    {
      id: '1',
      name: '有声小说',
      tags: [
        { id: '30', name: '总榜' },
        { id: '44', name: '悬疑热播榜' },
      ],
    },
  ],
}

const rankResult: BookRankResult = {
  tab: home.ranks[1]!,
  tagId: '30',
  page: 1,
  pageSize: 50,
  total: 2,
  items: [
    {
      id: 'kw:book_album_50927272',
      providerId: 'kw',
      title: '从赘婿到女帝宠臣',
      artist: '玥明珠',
      description: '穿越架空世界',
      coverUrl: '',
      trackCount: 1592,
      playCount: 15420978,
      category: '有声专辑',
    },
    {
      id: 'kw:book_album_101176',
      providerId: 'kw',
      title: '白眉大侠',
      artist: '单田芳',
      description: '',
      coverUrl: '',
      trackCount: 320,
      category: '有声专辑',
    },
  ],
}

const album: BookAlbum = {
  id: 'kw:book_album_10250871',
  providerId: 'kw',
  title: '盗墓笔记|周建龙演播',
  artist: '一路听天下&周建龙',
  description: '播音：周建龙\n作者：南派三叔',
  coverUrl: '',
  trackCount: 250,
  category: '有声专辑',
  tracks: [
    {
      id: 'kw:193883468',
      providerId: 'kw',
      title: '第001集',
      artist: '周建龙',
      album: '盗墓笔记',
      duration: 1500,
      coverUrl: '',
      qualities: [],
      canDownload: false,
    },
  ],
  page: 1,
  pageSize: 100,
  total: 250,
}

function renderHome() {
  return render(
    <MemoryRouter initialEntries={['/audiobooks']}>
      <QueryClientProvider client={queryClient}>
        <Routes>
          <Route path="/audiobooks" element={<AudioBooksPage />} />
          <Route path="/audiobooks/albums/:id" element={<AlbumBackHarness />} />
        </Routes>
      </QueryClientProvider>
    </MemoryRouter>,
  )
}

function AlbumBackHarness() {
  const navigate = useNavigate()
  return (
    <>
      <button type="button" onClick={() => navigate(-1)}>
        返回书架
      </button>
      <AudiobookAlbumPage />
    </>
  )
}

const albumId = 'kw:book_album_10250871'
const albumPath = `/audiobooks/albums/${encodeURIComponent(albumId)}`

function AlbumNavigationHarness() {
  const navigate = useNavigate()
  return (
    <>
      <button type="button" onClick={() => navigate('/audiobooks/albums/kw%3Abook_album_204403?page=1')}>
        切换到另一个专辑
      </button>
      <AudiobookAlbumPage />
    </>
  )
}

function renderAlbum(path = `${albumPath}?page=1`) {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <QueryClientProvider client={queryClient}>
        <Routes>
          <Route path="/audiobooks/albums/:id" element={<AudiobookAlbumPage />} />
        </Routes>
      </QueryClientProvider>
    </MemoryRouter>,
  )
}

function renderAlbumWithNavigation() {
  return render(
    <MemoryRouter initialEntries={[`${albumPath}?page=1`]}>
      <QueryClientProvider client={queryClient}>
        <Routes>
          <Route path="/audiobooks/albums/:id" element={<AlbumNavigationHarness />} />
        </Routes>
      </QueryClientProvider>
    </MemoryRouter>,
  )
}

function renderRank(path = '/audiobooks/ranks/1') {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <QueryClientProvider client={queryClient}>
        <Routes>
          <Route path="/audiobooks/ranks/:tabId" element={<BookRankPage />} />
        </Routes>
      </QueryClientProvider>
    </MemoryRouter>,
  )
}

const rankPath = (tagId: string, page = 1) =>
  `/audiobooks/ranks/1?tagId=${encodeURIComponent(tagId)}&page=${page}`

beforeEach(() => {
  HTMLDialogElement.prototype.showModal = function () {
    this.setAttribute('open', '')
  }
  HTMLDialogElement.prototype.close = function () {
    this.removeAttribute('open')
  }
  queryClient.clear()
  queryClient.setDefaultOptions({ queries: { retry: false, staleTime: 30_000 } })
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('本测试不应触发网络请求')))
  vi.spyOn(player, 'play').mockResolvedValue()
  queryClient.setQueryData(['/library/favorites/tracks'], [])
  queryClient.setQueryData(['/library/history/entries?kind=audiobook'], [])
})
afterEach(() => {
  cleanup()
  queryClient.clear()
  usePlayer.setState({ collectionId: null, trackIds: [] })
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('听书卡片点播', () => {
  it.each([
    { page: '首页书架', items: home.channels[0]!.sections[0]!.items, render: renderHome },
    { page: '有声子榜', items: rankResult.items, render: renderRank },
  ])('$page 中同一本书只提交一次，迟到的书只补缓存', async (view) => {
    const older = view.items[0]!
    const latest = view.items[1]!
    const earlierPath = `/audiobooks/albums/${encodeURIComponent(older.id)}?page=1`
    const book = (id: string) => ({
      ...album,
      id,
      total: 1,
      tracks: [{ ...album.tracks![0]!, id: `${id}-chapter` }],
    })
    const toResponse = (id: string) =>
      new Response(JSON.stringify(book(id)), { headers: { 'Content-Type': 'application/json' } })
    let finishEarlier!: (response: Response) => void
    const waitingEarlier = new Promise<Response>((done) => {
      finishEarlier = done
    })
    const fetcher = vi.fn((input: RequestInfo | URL) => {
      const path = decodeURIComponent(String(input))
      if (path.includes(older.id)) return waitingEarlier
      if (path.includes(latest.id)) return Promise.resolve(toResponse(latest.id))
      return Promise.reject(new Error('意外请求'))
    })
    vi.stubGlobal('fetch', fetcher)
    const playCollection = vi.spyOn(player, 'playCollection').mockResolvedValue()
    queryClient.setQueryData(['/audiobooks/home'], home)
    queryClient.setQueryData([rankPath('30')], rankResult)

    view.render()
    const firstButton = screen.getByRole('button', { name: `播放 ${older.title}` })
    fireEvent.click(firstButton)
    expect(firstButton).toBeDisabled()
    fireEvent.click(firstButton)
    fireEvent.click(screen.getByRole('button', { name: `播放 ${latest.title}` }))
    await waitFor(() => expect(playCollection.mock.calls.map(([id]) => id)).toEqual([latest.id]))

    await act(async () => finishEarlier(toResponse(older.id)))
    await waitFor(() => expect(queryClient.getQueryData([earlierPath])).toEqual(book(older.id)))
    expect(playCollection).toHaveBeenCalledTimes(1)
    expect(
      fetcher.mock.calls.filter(([url]) => decodeURIComponent(String(url)).includes(older.id)),
    ).toHaveLength(1)
  })
})

describe('听书首页', () => {
  it.each([
    [404, 'book_album_missing', '该版本在酷我目录中已不可用。'],
    [422, 'book_album_restricted', '该版本因版权限制暂无法收听。'],
  ])('明确不可用的书目（%s）可搜索其他演播版本，返回书架后由后续作品补位', async (status, code, hint) => {
    const channel = home.channels[0]!
    const section = channel.sections[0]!
    const [first, next] = section.items
    const book = { ...first!, title: '少年药王|免费精品' }
    const sample = { ...home, channels: [{ ...channel, sections: [{ ...section, items: [book, next!] }] }] }
    queryClient.setQueryData(['/audiobooks/home'], sample)
    const path = `/api/v1/audiobooks/albums/${encodeURIComponent(book.id)}?page=1`
    vi.mocked(fetch).mockImplementationOnce(async (url) => {
      expect(url).toBe(path)
      return Response.json({ error: { code, message: hint } }, { status })
    })
    renderHome()

    const cardName = `打开有声专辑 ${book.title}`
    fireEvent.click(screen.getByRole('link', { name: cardName }))
    expect(await screen.findByRole('heading', { name: book.title })).toBeVisible()
    expect(screen.getByText(hint)).toBeVisible()
    expect(screen.queryByRole('button', { name: '重新加载' })).not.toBeInTheDocument()
    const search = screen.getByRole('link', { name: '搜索其他版本' })
    expect(search).toHaveAttribute('href', `/search?q=${encodeURIComponent(book.title)}&type=book&source=kw`)
    expect(player.play).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('button', { name: '返回书架' }))
    expect(screen.queryByRole('link', { name: cardName })).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: `打开有声专辑 ${next!.title}` })).toBeVisible()
    expect(queryClient.getQueryData(['/audiobooks/home'])).toEqual(sample)
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it.each([
    [404, 'book_album_missing', true],
    [404, 'not_found', false],
    [502, 'catalog_unavailable', false],
  ])('快捷播放失败只隐藏已确认不可用的推荐（%s %s）', async (status, code, hidden) => {
    queryClient.setQueryData(['/audiobooks/home'], home)
    const book = home.channels[0]!.sections[0]!.items[0]!
    const path = `/audiobooks/albums/${encodeURIComponent(book.id)}?page=1`
    vi.mocked(fetch).mockImplementationOnce(async (url) => {
      expect(url).toBe('/api/v1' + path)
      return Response.json({ error: { code, message: '无法打开目录' } }, { status })
    })
    renderHome()
    fireEvent.click(screen.getByRole('button', { name: `播放 ${book.title}` }))
    await waitFor(() => expect(queryClient.getQueryState([path])?.status).toBe('error'))
    const card = () => screen.queryByRole('link', { name: `打开有声专辑 ${book.title}` })
    if (hidden) await waitFor(() => expect(card()).not.toBeInTheDocument())
    else expect(card()).toBeVisible()
    expect(player.play).not.toHaveBeenCalled()
    expect(fetch).toHaveBeenCalledTimes(1)
  })

  it('首载时立即保留快捷卡和书架位置，数据就绪后原位显示', async () => {
    let respond!: (response: Response) => void
    vi.mocked(fetch).mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          respond = resolve
        }),
    )
    const { container } = renderHome()

    const scaffold = container.querySelector('.query-skeleton')
    expect(scaffold).toHaveAttribute('aria-hidden', 'true')
    expect(container.querySelectorAll('.book-rank-card')).toHaveLength(7)
    expect(scaffold?.querySelector('.book-shelf .book-row .book-card .book-art')).toBeInTheDocument()
    expect(screen.getByRole('status')).toHaveTextContent('正在加载')
    const shortcut = screen.getByRole('link', { name: /^热播榜/ })

    await waitFor(() => expect(fetch).toHaveBeenCalledWith('/api/v1/audiobooks/home', expect.anything()))
    await act(async () => {
      respond(new Response(JSON.stringify(home), { headers: { 'Content-Type': 'application/json' } }))
    })
    expect(await screen.findByRole('heading', { name: '小编推荐' })).toBeVisible()
    expect(screen.getByRole('link', { name: /^热播榜/ })).toBe(shortcut)
    expect(screen.getByRole('link', { name: /打开有声专辑 话说泰山/ })).toBeVisible()
    expect(scaffold).not.toBeInTheDocument()
  })

  it('回访过期缓存时保留书架内容，后台失败也不重新挂载', async () => {
    const path = ['/audiobooks/home']
    queryClient.setQueryData(path, home)
    const firstVisit = renderHome()
    expect(screen.getByRole('heading', { name: '小编推荐' })).toBeVisible()
    firstVisit.unmount()

    await queryClient.invalidateQueries({ queryKey: path, refetchType: 'none' })
    let fail!: (error: Error) => void
    const fetcher = vi.mocked(fetch).mockImplementation((url) => {
      if (url !== '/api/v1/audiobooks/home') return Promise.resolve(Response.json({}))
      return new Promise((_, reject) => {
        fail = reject
      })
    })
    const { container } = renderHome()
    const title = screen.getByRole('heading', { name: '小编推荐' })
    const page = container.querySelector('.audiobooks-home')

    await waitFor(() => expect(fetcher).toHaveBeenCalledWith('/api/v1/audiobooks/home', expect.anything()))
    expect(page).toHaveAttribute('aria-busy', 'true')
    expect(container.querySelector('.query-skeleton')).not.toBeInTheDocument()
    await act(async () => fail(new Error('后台暂时不可用')))
    await waitFor(() => expect(page).toHaveAttribute('aria-busy', 'false'))

    expect(screen.getByRole('heading', { name: '小编推荐' })).toBe(title)
    expect(screen.queryByText('加载失败')).not.toBeInTheDocument()
  })

  it('展示排行榜与小说专区条目，链接到榜单和专辑页', () => {
    queryClient.setQueryData(['/audiobooks/home'], home)
    renderHome()
    expect(screen.getByRole('heading', { level: 1, name: '听书' })).toBeVisible()
    expect(screen.getByRole('heading', { name: '小编推荐' })).toBeVisible()
    expect(screen.getByRole('link', { name: /^热播榜/ })).toHaveAttribute('href', '/audiobooks/ranks/13')
    expect(screen.getByRole('link', { name: /^有声小说/ })).toHaveAttribute('href', '/audiobooks/ranks/1')
    // 不同榜单必须使用不同图标，而不是统一耳机占位。
    const emblems = document.querySelectorAll('.book-rank-emblem svg')
    expect(emblems[0]?.getAttribute('class')).toContain('lucide-flame')
    expect(emblems[2]?.getAttribute('class')).toContain('lucide-headphones')
    expect(screen.getByRole('link', { name: /打开有声专辑 话说泰山/ })).toHaveAttribute(
      'href',
      '/audiobooks/albums/kw%3Abook_album_102904',
    )
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument()
  })

  it('最近收听展示真实章节与专辑入口，点播保留专辑上下文', () => {
    const track = album.tracks![0]!
    const recent: HistoryEntry = {
      track,
      kind: 'audiobook',
      contextId: album.id,
      playedAt: 1,
      playCount: 1,
      completedCount: 0,
      skipCount: 0,
      listenedMs: 2200,
    }
    const play = vi.spyOn(player, 'playDirectory').mockResolvedValue()
    queryClient.setQueryData(['/audiobooks/home'], home)
    queryClient.setQueryData(['/library/history/entries?kind=audiobook'], [recent])
    renderHome()

    expect(screen.getByRole('link', { name: /^最近收听/ })).toHaveAttribute('href', albumPath)
    expect(screen.getByRole('link', { name: '搜索有声书' })).toHaveAttribute('href', '/search?type=book')
    fireEvent.click(screen.getByRole('button', { name: '播放最近收听' }))
    expect(play.mock.calls[0]?.[0]).toBe(album.id)
    expect(play.mock.calls[0]?.slice(4, 6)).toEqual([track.id, 'resume'])
  })

  it('无最近收听记录时保留播放记录入口和榜单', () => {
    queryClient.setQueryData(['/audiobooks/home'], home)
    renderHome()

    expect(screen.getByRole('link', { name: /暂无收听记录/ })).toHaveAttribute(
      'href',
      '/library?tab=history&kind=audiobook',
    )
    expect(screen.queryByRole('button', { name: '播放最近收听' })).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: /^热播榜/ })).toBeVisible()
  })

  it('书轨提供翻页与换一批，封面使用磨砂角标和统一播放按钮', () => {
    queryClient.setQueryData(['/audiobooks/home'], home)
    renderHome()
    expect(screen.getAllByText('精选')).toHaveLength(2)
    expect(screen.queryByText('完整专辑')).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: '播放 话说泰山' })).toBeInTheDocument()
    const albumNames = () =>
      screen.getAllByRole('link', { name: /打开有声专辑/ }).map((link) => link.getAttribute('aria-label'))
    const before = albumNames()
    const row = document.querySelector<HTMLDivElement>('.book-row')!
    row.scrollLeft = 180
    fireEvent.scroll(row)
    expect(screen.getByRole('button', { name: '向前翻一批' })).toBeEnabled()
    const change = screen.getByRole('button', { name: '换一批' })
    fireEvent.click(change)
    expect(albumNames()).toEqual([before[1], before[0]])
    expect(row.scrollLeft).toBe(0)
    expect(screen.getByRole('button', { name: '换一批' })).toBe(change)
    expect(screen.getByRole('button', { name: '向前翻一批' })).toBeDisabled()
    expect(screen.getByRole('button', { name: '向后翻一批' })).toBeDisabled()
  })

  it('目录为空时给出可重试的空状态，失败时展示错误', async () => {
    queryClient.setQueryData(['/audiobooks/home'], { channels: [], ranks: [] })
    renderHome()
    expect(screen.getByText('暂时没有听书内容')).toBeVisible()
    expect(screen.getByRole('link', { name: '分类书库' })).toHaveAttribute('href', '/audiobooks/library')
    expect(screen.getByRole('link', { name: '搜索有声书' })).toHaveAttribute('href', '/search?type=book')
    for (const title of ['热播榜', 'VIP会员榜', '口碑榜', '畅销榜', '有声小说榜'])
      expect(screen.getByRole('link', { name: title })).toBeVisible()
    cleanup()
    queryClient.clear()
    renderHome()
    expect(await screen.findByText('加载失败')).toBeVisible()
  })
})

describe('听书榜单页', () => {
  it('分类抽屉随视口宽度切换，并在键盘取消后恢复入口焦点', () => {
    const compact = Object.assign(new EventTarget(), { matches: true })
    vi.stubGlobal('matchMedia', () => compact)
    queryClient.setQueryData([rankPath('30')], rankResult)
    renderRank()

    const choose = screen.getByRole('button', { name: '选择有声小说榜分类' })
    choose.focus()
    fireEvent.click(choose)
    const dialog = screen.getByRole('dialog', { name: '有声小说榜分类' })
    expect(dialog).toHaveAttribute('data-sheet')
    expect(dialog).not.toHaveClass('playlist-sheet')
    compact.matches = false
    act(() => compact.dispatchEvent(new Event('change')))
    expect(dialog).not.toHaveAttribute('data-sheet')

    const cancel = new Event('cancel', { cancelable: true })
    fireEvent(dialog, cancel)
    expect(cancel.defaultPrevented).toBe(true)
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(choose).toHaveAttribute('aria-expanded', 'false')
    expect(choose).toHaveFocus()
  })

  it('展示子榜切换与专辑列表，专辑链接到章节页', async () => {
    queryClient.setQueryData([rankPath('30')], rankResult)
    renderRank()
    expect(screen.getByRole('heading', { level: 1, name: '听书排行榜' })).toBeVisible()
    expect(screen.getByRole('heading', { name: '有声小说榜' })).toBeVisible()
    const choose = screen.getByRole('button', { name: '选择有声小说榜分类' })
    fireEvent.click(choose)
    expect(screen.getByRole('button', { name: '总榜' })).toHaveAttribute('aria-pressed', 'true')
    expect(
      screen.getByRole('button', { name: '总榜' }).querySelector('svg')?.getAttribute('class'),
    ).toContain('lucide-trophy')
    expect(
      screen.getByRole('button', { name: '悬疑热播榜' }).querySelector('svg')?.getAttribute('class'),
    ).toContain('lucide-ghost')
    expect(screen.getByRole('link', { name: /打开有声专辑 从赘婿到女帝宠臣/ })).toHaveAttribute(
      'href',
      '/audiobooks/albums/kw%3Abook_album_50927272',
    )
    expect(screen.getByText(/1592 集/)).toBeVisible()
    expect(screen.getByText(/共 2 部/)).toBeVisible()

    queryClient.setQueryData([rankPath('44')], {
      ...rankResult,
      tagId: '44',
      total: 1,
      items: [rankResult.items[1]!],
    })
    fireEvent.click(screen.getByRole('button', { name: '悬疑热播榜' }))
    await waitFor(() => expect(screen.getByText(/共 1 部/)).toBeVisible())
    expect(screen.getByRole('link', { name: /打开有声专辑 白眉大侠/ })).toHaveAttribute(
      'href',
      '/audiobooks/albums/kw%3Abook_album_101176',
    )
  })

  it('空子榜给出空状态，失败时展示错误', async () => {
    queryClient.setQueryData([rankPath('30')], { ...rankResult, total: 0, items: [] })
    renderRank()
    expect(screen.getByText('这个子榜暂时没有内容')).toBeVisible()
    cleanup()
    queryClient.clear()
    renderRank()
    expect(await screen.findByText('加载失败')).toBeVisible()
  })

  it('切换子榜请求未完成时保留旧榜单内容', async () => {
    queryClient.setQueryData([rankPath('30')], rankResult)
    vi.stubGlobal('fetch', vi.fn().mockReturnValue(new Promise(() => {})))
    renderRank()
    const choose = screen.getByRole('button', { name: '选择有声小说榜分类' })
    fireEvent.click(choose)
    fireEvent.click(screen.getByRole('button', { name: '悬疑热播榜' }))
    expect(choose).toHaveTextContent('悬疑热播榜')
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: /打开有声专辑 从赘婿到女帝宠臣/ })).toBeVisible()
    expect(screen.getByText('正在更新')).toBeVisible()
  })

  it('深链页码超过实际页数时归一到最后一页', () => {
    queryClient.setQueryData([rankPath('30', 50)], {
      ...rankResult,
      page: 50,
      total: 100,
      items: [],
    })
    renderRank('/audiobooks/ranks/1?page=50')
    expect(screen.getByText(/第 2 \/ 2 页/)).toBeVisible()
    expect(screen.queryByText(/第 50 \//)).not.toBeInTheDocument()
  })
})

it('热播总榜复用发现页缓存，不显示没有选项的分类', () => {
  queryClient.setQueryData(['/audiobooks/ranks/13?tagId=27&page=1'], {
    ...rankResult,
    tab: home.ranks[0],
    tagId: '27',
    items: [],
  })
  renderRank('/audiobooks/ranks/13')
  expect(screen.getByRole('heading', { name: '热播榜' })).toBeVisible()
  expect(screen.queryByRole('button', { name: /选择.*分类/ })).not.toBeInTheDocument()
  expect(fetch).not.toHaveBeenCalled()
})

it('书库切换分类重置页码并依分类读取排序，翻页保留排序，末页停止', async () => {
  const root = '/audiobooks/library'
  queryClient.setQueryData([root + '/categories'], {
    items: [
      { id: '0', name: '全部' },
      { id: '42', name: '都市传说' },
    ],
  })
  const options = {
    items: [
      { id: 'tsScore', name: '综合排序' },
      { id: 'pubDate', name: '最新上架' },
    ],
  }
  for (const id of [0, 42]) queryClient.setQueryData([root + '/sorts?classifyId=' + id], options)
  for (const [id, sort, page, title] of [
    [0, 'tsScore', 2, '全部二'],
    [42, 'tsScore', 1, '都市一'],
    [42, 'pubDate', 1, '新书一'],
    [42, 'pubDate', 2, '新书二'],
  ] as const) {
    queryClient.setQueryData([root + '?classifyId=' + id + '&sortId=' + sort + '&page=' + page], {
      total: 21,
      pageSize: 20,
      page,
      hasMore: page === 1,
      items: [{ ...rankResult.items[0], title, coverUrl: 'https://img1.kuwo.cn/a.jpg' }],
    })
  }
  render(
    <MemoryRouter initialEntries={['/audiobooks/library?page=2']}>
      <QueryClientProvider client={queryClient}>
        <BookLibraryPage />
      </QueryClientProvider>
    </MemoryRouter>,
  )
  expect(screen.getByText('全部二')).toBeVisible()
  const choose = screen.getByRole('button', { name: '选择分类与排序' })
  fireEvent.click(choose)
  fireEvent.click(screen.getByRole('button', { name: '都市传说' }))
  expect(screen.getByText('都市一')).toBeVisible()
  fireEvent.click(choose)
  expect(screen.getByRole('button', { name: '都市传说' })).toHaveAttribute('aria-pressed', 'true')
  fireEvent.click(screen.getByRole('button', { name: '最新上架' }))
  expect(screen.getByText('新书一')).toBeVisible()
  fireEvent.click(screen.getByRole('button', { name: '下一页' }))
  expect(screen.getByText('新书二')).toBeVisible()
  expect(screen.getByRole('button', { name: '下一页' })).toBeDisabled()
  expect(choose).toHaveTextContent('都市传说 · 最新上架')
  expect(choose).toHaveAccessibleDescription('都市传说 · 最新上架')
})

describe('听书专辑页', () => {
  it('普通 404 保留重试，重新读取成功后显示目录', async () => {
    vi.mocked(fetch)
      .mockResolvedValueOnce(
        Response.json({ error: { code: 'not_found', message: '请求的资源不存在' } }, { status: 404 }),
      )
      .mockResolvedValueOnce(Response.json(album))
    renderAlbum()
    expect(await screen.findByRole('heading', { name: '加载失败' })).toBeVisible()
    expect(screen.queryByRole('link', { name: '搜索其他版本' })).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: '重新加载' }))
    expect(await screen.findByText('第001集')).toBeVisible()
  })

  it('切换专辑 ID 时不展示旧内容，并保留原详情高度占位', async () => {
    const height = vi.spyOn(HTMLElement.prototype, 'scrollHeight', 'get').mockReturnValue(1_200)
    try {
      queryClient.setQueryData([`${albumPath}?page=1`], album)
      vi.stubGlobal('fetch', vi.fn().mockReturnValue(new Promise(() => {})))
      renderAlbumWithNavigation()

      expect(screen.getByRole('heading', { name: '盗墓笔记|周建龙演播' })).toBeVisible()
      fireEvent.click(screen.getByRole('button', { name: '切换到另一个专辑' }))

      await waitFor(() => expect(screen.getByText('正在加载…')).toBeVisible())
      expect(screen.queryByRole('heading', { name: '盗墓笔记|周建龙演播' })).not.toBeInTheDocument()
      expect(screen.queryByText('第001集')).not.toBeInTheDocument()
      expect(document.querySelector('.audiobook-album-content.is-switching')).toHaveStyle({
        minHeight: '1200px',
      })
    } finally {
      height.mockRestore()
    }
  })

  it('展示演播者、简介、章节与分页，并从第二页播放整本', async () => {
    queryClient.setQueryData([`${albumPath}?page=1`], album)
    renderAlbum()
    expect(screen.getByRole('heading', { name: '盗墓笔记|周建龙演播' })).toBeVisible()
    expect(screen.getByText('演播：一路听天下&周建龙')).toBeVisible()
    expect(screen.getByText(/播音：周建龙/)).toBeVisible()
    expect(screen.getByText('共 250 集 · 第 1 / 3 页')).toBeVisible()
    expect(screen.getByText('第001集')).toBeVisible()
    expect(screen.getByRole('button', { name: '收藏专辑' })).toBeInTheDocument()
    queryClient.setQueryData([`${albumPath}?page=3`], {
      ...album,
      page: 3,
      tracks: [{ ...album.tracks![0], id: 'kw:201', title: '第201集' }],
    })
    queryClient.setQueryData([`${albumPath}?page=2`], {
      ...album,
      page: 2,
      tracks: [{ ...album.tracks?.[0], id: 'kw:193883469', title: '第101集' }],
    })
    fireEvent.click(screen.getByRole('button', { name: /下一页/ }))
    await waitFor(() => expect(screen.getByText('共 250 集 · 第 2 / 3 页')).toBeVisible())
    expect(screen.getByText('第101集')).toBeVisible()
    fireEvent.click(screen.getByRole('button', { name: '播放全部' }))
    await waitFor(() =>
      expect(player.play).toHaveBeenCalledWith(
        album.tracks![0],
        [
          album.tracks![0],
          expect.objectContaining({ title: '第101集' }),
          expect.objectContaining({ title: '第201集' }),
        ],
        expect.objectContaining({ collectionId: album.id }),
      ),
    )
  })

  it('按实际集号跨页定位，搜索标题命中可返回目录，不触发播放', async () => {
    const items = ['片头', '第001集', '第二集', '第００３集', '第四集 归途', '第五集']
    items.forEach((title, i) => {
      const page = 1 + Math.floor(i / 2)
      if (i % 2 === 0)
        queryClient.setQueryData([`${albumPath}?page=${page}`], {
          ...album,
          page,
          pageSize: 2,
          total: 6,
          tracks: [title, items[i + 1]].map((title, n) => ({
            ...album.tracks![0],
            title,
            id: 'kw:' + (i + n),
          })),
        })
    })
    renderAlbum()
    const click = (name: string) => fireEvent.click(screen.getByRole('button', { name }))
    const search = (value: string) => {
      expect(screen.getByText('章节目录')).toBeVisible()
      expect(screen.getByRole('button', { name: '选集' })).toHaveAttribute('aria-expanded', 'false')
      click('选集')
      fireEvent.change(screen.getByRole('searchbox'), { target: { value } })
      click('搜索章节')
    }
    search('2')
    expect(await screen.findByRole('button', { name: '播放 第二集' })).toHaveFocus()
    search('归途')
    fireEvent.click(await screen.findByRole('button', { name: /第四集 归途/ }))
    expect(await screen.findByRole('button', { name: '播放 第四集 归途' })).toHaveFocus()
    click('切换为倒序')
    expect(document.querySelector('.track-row')).toHaveTextContent('第五集')
    click('下一页')
    expect(document.querySelector('.track-row')).toHaveTextContent('第００３集')
    expect(player.play).not.toHaveBeenCalled()
  })

  it('长书集号先核对预计页，用户可继续查找其他卷的同号章节', async () => {
    const book = { ...album, total: 400 }
    queryClient.setQueryData([`${albumPath}?page=1`], book)
    const requests: number[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const page = Number(new URL(String(input), location.href).searchParams.get('page'))
        if (!page) return Response.json([])
        requests.push(page)
        const title = page === 2 ? '上卷 第350集' : page === 4 ? '下卷 第350集' : '第201集'
        return Response.json({ ...book, page, tracks: [{ ...album.tracks![0], id: 'kw:' + page, title }] })
      }),
    )
    renderAlbum()
    fireEvent.click(screen.getByRole('button', { name: '选集' }))
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: '350' } })
    fireEvent.click(screen.getByRole('button', { name: '搜索章节' }))
    expect(await screen.findByText('下卷 第350集')).toBeVisible()
    expect(requests).toEqual([4])
    fireEvent.click(screen.getByRole('button', { name: '搜索全书' }))
    expect(await screen.findByText('找到 2 集', {}, { timeout: 3000 })).toBeVisible()
    expect(requests).toEqual([4, 2, 3])
    fireEvent.click(screen.getByRole('button', { name: /上卷 第350集/ }))
    expect(await screen.findByRole('button', { name: '播放 上卷 第350集' })).toHaveFocus()
    expect(player.play).not.toHaveBeenCalled()
  })

  it('长书预计页被片头错开时回到全书匹配，不按行号跳转', async () => {
    const titles = ['片头', '第一集', '第二集', '第三集']
    titles.forEach((title, index) => {
      queryClient.setQueryData([`${albumPath}?page=${index + 1}`], {
        ...album,
        total: titles.length,
        pageSize: 1,
        page: index + 1,
        tracks: [{ ...album.tracks![0], id: 'kw:' + (index + 1), title }],
      })
    })
    renderAlbum()
    fireEvent.click(screen.getByRole('button', { name: '选集' }))
    fireEvent.change(screen.getByRole('searchbox'), { target: { value: '3' } })
    fireEvent.click(screen.getByRole('button', { name: '搜索章节' }))
    expect(await screen.findByRole('button', { name: '播放 第三集' })).toHaveFocus()
    expect(screen.getByText('共 4 集 · 第 4 / 4 页')).toBeVisible()
  })

  it('章节目录定位当前章节，章节行显示实时收听进度', async () => {
    const first = album.tracks![0]!
    const second = { ...first, id: 'kw:193883469', title: '第002集' }
    queryClient.setQueryData([`${albumPath}?page=1`], { ...album, total: 2, pageSize: 1 })
    queryClient.setQueryData([`${albumPath}?page=2`], {
      ...album,
      page: 2,
      total: 2,
      pageSize: 1,
      tracks: [second],
    })
    const initialPlayerState = usePlayer.getState()
    usePlayer.setState({
      track: second,
      collectionId: album.id,
      trackIds: [first.id, second.id],
      position: 63,
      playing: false,
      loading: false,
    })
    try {
      renderAlbum()
      expect(screen.queryByRole('button', { name: '定位收听进度' })).not.toBeInTheDocument()
      expect(screen.getByRole('button', { name: '继续收听' })).toBeEnabled()

      fireEvent.click(screen.getByRole('button', { name: '定位当前章节' }))
      const chapter = await screen.findByRole('button', { name: '播放 第002集' })
      expect(chapter).toHaveFocus()
      expect(chapter).toHaveTextContent('已听 01:03')
      expect(player.play).not.toHaveBeenCalled()
    } finally {
      act(() => usePlayer.setState(initialPlayerState))
    }
  })

  it('多选在翻页后保留，按目录顺序加入队列', () => {
    for (const page of [1, 2])
      queryClient.setQueryData([`${albumPath}?page=${page}`], {
        ...album,
        page,
        total: 2,
        pageSize: 1,
        tracks: [{ ...album.tracks![0], title: '测试' + page, id: 'kw:' + page }],
      })
    usePlayer.setState({ queue: [] })
    renderAlbum()
    for (const name of ['多选', '全选本页', '下一页', '选择 测试2', '加入播放队列'])
      fireEvent.click(screen.getByRole('button', { name }))
    expect(usePlayer.getState().queue.map((t) => t.id)).toEqual(['kw:1', 'kw:2'])
    expect(player.play).not.toHaveBeenCalled()
  })

  it('越界页码回落到第一页而不是请求第 0 页', () => {
    queryClient.setQueryData([`${albumPath}?page=1`], album)
    renderAlbum(`${albumPath}?page=0`)
    expect(screen.getByText('共 250 集 · 第 1 / 3 页')).toBeVisible()
  })

  it('翻页请求未完成时保留上一页章节而不是整页消失', async () => {
    queryClient.setQueryData([`${albumPath}?page=1`], album)
    vi.stubGlobal('fetch', vi.fn().mockReturnValue(new Promise(() => {})))
    renderAlbum()
    expect(screen.getByText('第001集')).toBeVisible()
    fireEvent.click(screen.getByRole('button', { name: /下一页/ }))
    await waitFor(() => expect(screen.getByRole('button', { name: /下一页/ })).toBeDisabled())
    expect(screen.getByText('第001集')).toBeVisible()
    expect(screen.getByText('共 250 集 · 第 1 / 3 页')).toBeVisible()
    expect(screen.queryByText('第101集')).not.toBeInTheDocument()
  })

  it('弱网翻页失败时保留上一页和多选，重试后可按原顺序加入队列', async () => {
    const first = { ...album, pageSize: 1, total: 2 }
    const second = {
      ...first,
      page: 2,
      tracks: [{ ...album.tracks![0]!, id: 'kw:193883469', title: '第002集' }],
    }
    const endpoint = `/api/v1${albumPath}?page=2`
    const pages: string[] = []
    vi.mocked(fetch).mockImplementation(async (input) => {
      const url = String(input)
      if (url !== endpoint) throw new Error('意外请求 ' + url)
      pages.push(url)
      if (pages.length === 1)
        return Response.json(
          { error: { code: 'catalog_unavailable', message: '暂时不可用' } },
          { status: 502 },
        )
      return Response.json(second)
    })
    queryClient.setQueryData([`${albumPath}?page=1`], first)
    usePlayer.setState({ queue: [] })
    renderAlbum()
    fireEvent.click(screen.getByRole('button', { name: '多选' }))
    const selected = screen.getByRole('button', { name: '选择 第001集' })
    fireEvent.click(selected)
    fireEvent.click(screen.getByRole('button', { name: '下一页' }))

    await waitFor(() => expect(queryClient.getQueryState([`${albumPath}?page=2`])?.status).toBe('error'))
    expect(screen.queryByRole('button', { name: '选择 第001集' })).toBe(selected)
    expect(selected).toHaveAttribute('aria-pressed', 'true')
    expect(screen.getByText('第 2 页加载失败')).toBeVisible()
    fireEvent.click(screen.getByRole('button', { name: '下一页' }))
    fireEvent.click(await screen.findByRole('button', { name: '选择 第002集' }))
    fireEvent.click(screen.getByRole('button', { name: '加入播放队列' }))
    expect(usePlayer.getState().queue.map(({ id }) => id)).toEqual([
      first.tracks![0]!.id,
      second.tracks[0]!.id,
    ])
    expect(pages).toEqual([endpoint, endpoint])
  })

  it('听书专辑可收藏，收藏后按钮进入已收藏态', async () => {
    queryClient.setQueryData([`${albumPath}?page=1`], album)
    queryClient.setQueryData(['/library/favorites/playlists'], [])
    const requests: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input)
        requests.push(`${init?.method || 'GET'} ${url}`)
        const json = (body: unknown) =>
          new Response(JSON.stringify(body), {
            status: 200,
            headers: { 'Content-Type': 'application/json' },
          })
        if (url.includes('/library/favorites/playlists'))
          return json([{ ...album, id: albumId, tracks: undefined }])
        if (url.includes('/library/favorites/tracks')) return json([])
        return json([])
      }),
    )
    renderAlbum()
    fireEvent.click(await screen.findByRole('button', { name: '收藏专辑' }))
    await waitFor(() =>
      expect(
        requests.some((entry) => entry.startsWith('POST') && entry.includes(encodeURIComponent(albumId))),
      ).toBe(true),
    )
    expect(await screen.findByRole('button', { name: '已收藏' })).toBeInTheDocument()
  })

  it('收藏写入成功但刷新失败时仍保留已提交状态，下一次点击执行取消', async () => {
    queryClient.setQueryData([`${albumPath}?page=1`], album)
    queryClient.setQueryData(['/library/favorites/playlists'], [])
    const mutations: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        if (String(input).includes('/library/favorites/playlists')) {
          if (init?.method === 'POST' || init?.method === 'DELETE') {
            mutations.push(init.method)
            return new Response('{"ok":true}', { headers: { 'Content-Type': 'application/json' } })
          }
          return new Response('{"error":{"code":"unavailable","message":"刷新失败"}}', {
            status: 503,
            headers: { 'Content-Type': 'application/json' },
          })
        }
        return new Response('[]', { headers: { 'Content-Type': 'application/json' } })
      }),
    )
    renderAlbum()
    fireEvent.click(await screen.findByRole('button', { name: '收藏专辑' }))
    const liked = await screen.findByRole('button', { name: '已收藏' })
    await waitFor(() => expect(liked).toBeEnabled())
    fireEvent.click(liked)
    await waitFor(() => expect(mutations).toEqual(['POST', 'DELETE']))
    expect(await screen.findByRole('button', { name: '收藏专辑' })).toBeInTheDocument()
    expect(queryClient.getQueryData(['/library/favorites/playlists'])).toEqual([])
  })

  it('深链页码超过实际页数时归一到最后一页', () => {
    queryClient.setQueryData([`${albumPath}?page=50`], { ...album, page: 50, tracks: [] })
    renderAlbum(`${albumPath}?page=50`)
    expect(screen.getByText('共 250 集 · 第 3 / 3 页')).toBeVisible()
    expect(screen.queryByText(/第 50 \//)).not.toBeInTheDocument()
  })

  it('专辑读取失败时展示错误并可重试', async () => {
    renderAlbum()
    expect(await screen.findByText('加载失败')).toBeVisible()
  })
})

it.each([
  ['local', '乐屿目录请求较多'],
  ['upstream', '上游平台暂时限制目录请求'],
  ['unknown', '章节目录暂时受限'],
])('章节目录区分限流原因 %s 并保留倒计时', async (origin, title) => {
  const fetcher = vi
    .mocked(fetch)
    .mockImplementation(async () =>
      Response.json(
        { error: { code: 'catalog_rate_limited', message: '目录请求频率受限' } },
        { status: 429, headers: { 'Retry-After': '60', 'X-Melora-Catalog-Limit': origin } },
      ),
    )
  renderAlbum()
  expect(await screen.findByText(title)).toBeVisible()
  expect(screen.getByRole('button', { name: '重新加载' })).toBeDisabled()
  expect(fetcher).toHaveBeenCalledOnce()
})

it('章节遇到真实限流后只在冷却结束时自动恢复一次', async () => {
  const limited = () =>
    Response.json(
      { error: { code: 'catalog_rate_limited', message: '目录请求频率受限' } },
      { status: 429, headers: { 'Retry-After': '1' } },
    )
  const fetcher = vi.mocked(fetch).mockImplementation(async () => limited())
  const { unmount } = renderAlbum()
  expect(await screen.findByText('章节目录暂时受限')).toBeVisible()
  expect(screen.getByRole('button', { name: '重新加载' })).toBeDisabled()
  expect(fetcher).toHaveBeenCalledOnce()
  await waitFor(() => expect(fetcher).toHaveBeenCalledTimes(2), { timeout: 3000 })
  await waitFor(() => expect(screen.getByRole('button', { name: '重新加载' })).toBeEnabled(), {
    timeout: 3000,
  })
  expect(fetcher).toHaveBeenCalledTimes(2)
  unmount()
})
