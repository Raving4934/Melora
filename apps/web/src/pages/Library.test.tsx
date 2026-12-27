import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import type { ReactNode } from 'react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router'
import { queryClient } from '../lib/api'
import { activateDataIdentity } from '../lib/data-identity'
import type { Collection, HistoryEntry, Track } from '../lib/types'
import { toggleSavedMusic } from '../lib/saved-music'
import { removeClientData, CLIENT_DATA_KEYS } from '../lib/data-identity'
import { player } from '../stores/player'
import { useUI } from '../stores/ui'
import { LibraryPage } from './Library'

// 只替换 jsdom 未实现的原生 dialog；页面、查询缓存和请求逻辑保持真实。
vi.mock('../components/UI', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../components/UI')>()),
  Modal: ({ title, children }: { title: string; children: ReactNode }) => (
    <section role="dialog" aria-label={title}>
      {children}
    </section>
  ),
}))

const track: Track = {
  id: 'demo:history-one',
  providerId: 'demo',
  title: '清晨歌曲',
  artist: '演示歌手',
  album: '演示专辑',
  duration: 180,
  coverUrl: '',
  qualities: ['standard'],
  canDownload: false,
}

const playlist: Collection = {
  id: 'wy:playlist_1',
  providerId: 'wy',
  title: '清晨歌单',
  description: '',
  coverUrl: '',
  trackCount: 12,
  category: '歌单',
}
const album: Collection = {
  id: 'kw:book_album_10250871',
  providerId: 'kw',
  title: '盗墓笔记',
  description: '',
  coverUrl: '',
  trackCount: 250,
  category: '有声专辑',
}
const history: HistoryEntry[] = [
  {
    track,
    kind: 'playlist',
    contextId: playlist.id,
    playedAt: 3,
    playCount: 1,
    completedCount: 0,
    skipCount: 0,
    listenedMs: 0,
  },
  {
    track: { ...track, id: 'demo:history-two', title: '夜航章节' },
    kind: 'audiobook',
    contextId: album.id,
    playedAt: 2,
    playCount: 1,
    completedCount: 0,
    skipCount: 0,
    listenedMs: 0,
  },
  {
    track: { ...track, id: 'demo:history-three', title: '独奏单曲' },
    kind: 'track',
    playedAt: 1,
    playCount: 1,
    completedCount: 0,
    skipCount: 0,
    listenedMs: 0,
  },
]

function renderLibrary(path: string) {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <QueryClientProvider client={queryClient}>
        <LibraryPage />
      </QueryClientProvider>
    </MemoryRouter>,
  )
}

beforeEach(() => {
  queryClient.clear()
  queryClient.setDefaultOptions({ queries: { retry: false, staleTime: 30_000 } })
  useUI.setState(useUI.getInitialState())
  queryClient.setQueryData(['/auth/session'], { deployMode: 'nas' })
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('本测试不应触发网络请求')))
  queryClient.setQueryData(['/library/summary'], {
    favoriteTracks: 0,
    favoritePlaylists: 2,
    history: 3,
    historyTracks: 1,
    historyPlaylists: 1,
    historyAudiobooks: 1,
    userPlaylists: 0,
  })
  queryClient.setQueryData(['/library/favorites/tracks'], [])
  queryClient.setQueryData(['/library/favorites/playlists'], [playlist, album])
  queryClient.setQueryData(['/library/history/entries'], history)
  queryClient.setQueryData(['/library/history/entries?kind=playlist'], [history[0]])
  queryClient.setQueryData(['/library/history/entries?kind=audiobook'], [history[1]])
  queryClient.setQueryData(['/library/history/entries?kind=track'], [history[2]])
})

afterEach(() => {
  cleanup()
  removeClientData(CLIENT_DATA_KEYS.savedMusic)
  queryClient.clear()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('我的列表', () => {
  it('首页展示四个入口，单曲为空时收藏直达首个有内容的分类，返回仍可新建', () => {
    queryClient.setQueryData(['/downloads'], [])
    queryClient.setQueryData(
      ['/library/playlists'],
      [{ id: 'own:1', providerId: 'local', title: '旅行歌单', trackCount: 3, coverUrl: '' }],
    )
    renderLibrary('/library')
    expect(screen.getByRole('heading', { name: '我的列表' })).toBeVisible()
    const quick = within(screen.getByRole('navigation', { name: '我的列表快捷入口' }))
    expect(quick.getByRole('link', { name: '收藏' })).toHaveTextContent('2')
    expect(quick.getByRole('link', { name: '最近' })).toHaveAttribute('href', '/library?tab=history')
    expect(quick.getByRole('link', { name: '自建歌单' })).toHaveAttribute('href', '/library?tab=created')
    expect(quick.getByRole('link', { name: '下载' })).toHaveAttribute('href', '/downloads')
    expect(screen.getByRole('link', { name: '打开旅行歌单' })).toHaveAttribute(
      'href',
      '/library/playlists/own%3A1',
    )
    expect(screen.getByRole('link', { name: /盗墓笔记.*听书/ })).toHaveAttribute(
      'href',
      '/audiobooks/albums/kw%3Abook_album_10250871',
    )
    fireEvent.click(quick.getByRole('link', { name: '收藏' }))
    expect(screen.getByRole('tab', { name: /^歌单/ })).toHaveAttribute('aria-selected', 'true')
    expect(screen.queryByRole('button', { name: '新建歌单' })).not.toBeInTheDocument()
    fireEvent.keyDown(screen.getByRole('tab', { name: /^歌单/ }), { key: 'ArrowLeft' })
    expect(screen.getByRole('tab', { name: /单曲/ })).toHaveFocus()
    fireEvent.click(screen.getByRole('link', { name: '返回我的列表' }))
    fireEvent.click(screen.getByRole('button', { name: '新建歌单' }))
    expect(screen.getByRole('dialog', { name: '新建歌单' })).toBeVisible()
    expect(screen.queryByText(/歌单保存在这台 NAS/)).not.toBeInTheDocument()
  })

  it.each([
    { deployMode: 'cloud' },
    { deployMode: 'cloud', downloadMode: 'browser', serverDownloads: false },
    { deployMode: 'nas', downloadMode: 'browser', serverDownloads: false },
  ])('无服务器目录授权时隐藏任务入口，收藏总数包含单曲与听书：%j', (session) => {
    queryClient.setQueryData(['/auth/session'], session)
    queryClient.setQueryData(['/library/playlists'], [])
    queryClient.setQueryData(['/library/favorites/tracks'], [track])
    renderLibrary('/library')
    expect(screen.queryByRole('link', { name: '下载' })).not.toBeInTheDocument()
    expect(fetch).not.toHaveBeenCalledWith('/api/v1/downloads', expect.anything())
    const entry = screen.getByRole('link', { name: '收藏' })
    expect(entry).toHaveTextContent('3')
    expect(entry).toHaveAttribute('href', '/library?tab=tracks')
  })

  it('浏览器下载方式仍展示服务器授权账号的历史任务入口', () => {
    queryClient.setQueryData(['/auth/session'], {
      deployMode: 'cloud',
      downloadMode: 'browser',
      serverDownloads: true,
    })
    queryClient.setQueryData(['/downloads'], [{ id: 'previous-job' }])
    queryClient.setQueryData(['/library/playlists'], [])
    renderLibrary('/library')
    expect(screen.getByRole('link', { name: '下载' })).toHaveAttribute('href', '/downloads')
    expect(screen.getByRole('link', { name: '下载' })).toHaveAccessibleDescription('共 1 项')
  })

  it('首页随机播放优先使用收藏歌曲，收藏为空时使用最近记录且不打乱缓存', () => {
    const play = vi.spyOn(player, 'play').mockResolvedValue()
    queryClient.setQueryData(['/downloads'], [])
    queryClient.setQueryData(['/library/playlists'], [])
    const { unmount } = renderLibrary('/library')
    fireEvent.click(screen.getByRole('button', { name: '随机播放' }))
    const queue = play.mock.calls[0]![1]
    const songs = history.filter((e) => e.kind !== 'audiobook')
    expect(queue).toHaveLength(songs.length)
    expect(queue).toEqual(expect.arrayContaining(songs.map((entry) => entry.track)))
    expect(play.mock.calls[0]![0]).toBe(queue?.[0])
    unmount()
    queryClient.setQueryData(['/library/favorites/tracks'], [track])
    renderLibrary('/library')
    fireEvent.click(screen.getByRole('button', { name: '随机播放' }))
    expect(play).toHaveBeenLastCalledWith(track, [track])
  })

  it('冷启动先保留工具栏和曲目列，后台刷新继续展示已读列表', async () => {
    const path = ['/library/favorites/tracks']
    queryClient.removeQueries({ queryKey: path, exact: true })
    let resolve!: (response: Response) => void
    vi.stubGlobal(
      'fetch',
      vi.fn(
        () =>
          new Promise<Response>((done) => {
            resolve = done
          }),
      ),
    )
    renderLibrary('/library?tab=tracks')
    const panel = screen.getByRole('tabpanel')
    const select = screen.getByRole('button', { name: '多选' })
    const playAll = screen.getByRole('button', { name: '播放全部' })
    const header = screen.getByRole('tablist', { name: '收藏分类' }).closest('header')
    expect(header).toContainElement(select)
    expect(header).toContainElement(playAll)
    expect(panel.querySelector('.detail-tools')).toBeNull()
    const skeleton = panel.querySelector('.track-list')
    expect(skeleton).toHaveAttribute('aria-hidden', 'true')
    expect(skeleton?.querySelectorAll('.track-row')).toHaveLength(6)
    expect(panel).toHaveAttribute('aria-busy', 'true')
    expect(select).toBeDisabled()
    expect(playAll).toBeDisabled()
    await act(async () => resolve(Response.json([track])))
    const title = await screen.findByText(track.title)
    expect(screen.getByRole('button', { name: '多选' })).toBe(select)
    expect(select).toBeEnabled()
    expect(playAll).toBeEnabled()
    act(() => {
      void queryClient.invalidateQueries({ queryKey: path })
    })
    await waitFor(() => expect(panel).toHaveAttribute('aria-busy', 'true'))
    expect(screen.getByText(track.title)).toBe(title)
    expect(panel.querySelector('.query-skeleton')).toBeNull()
    await act(async () => resolve(Response.json([track])))
  })

  it('自建歌单仍可新建，空收藏禁用多选并保留搜索入口', () => {
    queryClient.setQueryData(['/library/playlists'], [])
    renderLibrary('/library?tab=tracks')
    expect(screen.getByRole('button', { name: '多选' })).toBeDisabled()
    expect(screen.getByRole('link', { name: '搜索歌曲' })).toHaveAttribute('href', '/search')
    expect(screen.queryByRole('button', { name: '新建歌单' })).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('link', { name: '返回我的列表' }))
    const quick = within(screen.getByRole('navigation', { name: '我的列表快捷入口' }))
    fireEvent.click(quick.getByRole('link', { name: '自建歌单' }))
    fireEvent.click(screen.getByRole('button', { name: '新建歌单' }))
    expect(screen.getByRole('dialog', { name: '新建歌单' })).toBeVisible()
  })

  it('收藏多选沿用列表顺序，支持批量加入歌单、队列和关闭选择模式', () => {
    const other = history[2]!.track
    const favorites = [track, other]
    const play = vi.spyOn(player, 'play').mockResolvedValue()
    const enqueue = vi.spyOn(player, 'enqueue').mockReturnValue(2)
    queryClient.setQueryData(['/library/favorites/tracks'], [...favorites, history[1]!.track])
    renderLibrary('/library?tab=tracks')
    const button = (name: string) => screen.getByRole('button', { name })
    const click = (name: string) => fireEvent.click(button(name))

    click('播放全部')
    click('播放 独奏单曲')
    expect(play.mock.calls).toEqual([
      [track, favorites],
      [other, favorites],
    ])
    play.mockClear()

    click('多选')
    expect(button('全选')).toHaveFocus()
    expect(screen.getByRole('tablist').closest('header')).toContainElement(button('全选'))
    expect(button('加入播放队列')).toBeDisabled()
    click('选择 独奏单曲')
    click('选择 清晨歌曲')
    expect(button('选择 清晨歌曲')).toHaveAttribute('aria-pressed', 'true')
    click('添加到歌单')
    expect(useUI.getState().playlistTracks).toEqual(favorites)
    expect(play).not.toHaveBeenCalled()

    click('多选')
    click('全选')
    expect(screen.getByRole('status')).toHaveTextContent('已选 2')
    click('加入播放队列')
    expect(enqueue).toHaveBeenCalledWith(favorites)
    click('多选')
    click('全选')
    click('取消全选')
    expect(screen.getByRole('status')).toHaveTextContent('已选 0')
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(button('多选')).toHaveFocus()

    click('多选')
    click('全选')
    fireEvent.click(screen.getByRole('tab', { name: /节目/ }))
    expect(screen.queryByRole('button', { name: '多选' })).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('tab', { name: /单曲/ }))
    click('多选')
    expect(screen.getByRole('status')).toHaveTextContent('已选 0')
  })

  it('批量取消收藏部分失败时保留未成功的勾选，重试只提交剩余单曲', async () => {
    const other = history[2]!.track
    const chapter = history[1]!.track
    queryClient.setQueryData(['/library/favorites/tracks'], [track, other, chapter])
    let allowOther = false
    const fetcher = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      if (init?.method !== 'DELETE') return Response.json({ error: { message: '刷新失败' } }, { status: 503 })
      if (String(input).endsWith(encodeURIComponent(other.id)) && !allowOther)
        return Response.json({ error: { message: '请稍后重试' } }, { status: 429 })
      return new Response(null, { status: 204 })
    })
    vi.stubGlobal('fetch', fetcher)
    renderLibrary('/library?tab=tracks')
    for (const name of ['多选', '全选', '取消收藏所选']) fireEvent.click(screen.getByRole('button', { name }))
    await waitFor(() => expect(useUI.getState().toast?.message).toContain('已取消收藏 1/2'))
    const remove = await screen.findByRole('button', { name: '取消收藏所选' })
    await waitFor(() => expect(remove).toBeEnabled())
    expect(screen.getByRole('button', { name: '选择 独奏单曲' })).toHaveAttribute('aria-pressed', 'true')
    expect(screen.queryByText('清晨歌曲')).not.toBeInTheDocument()

    allowOther = true
    fireEvent.click(remove)
    expect(await screen.findByText('暂无喜欢的歌曲')).toBeVisible()
    expect(queryClient.getQueryData(['/library/favorites/tracks'])).toEqual([chapter])
    expect(
      fetcher.mock.calls
        .filter(([, init]) => init?.method === 'DELETE')
        .map(([input]) => decodeURIComponent(String(input).split('/').at(-1)!)),
    ).toEqual([track.id, other.id, other.id])
  })

  it('清空确认成功后即使重新读取失败也移除各分类旧记录和计数', async () => {
    const fetch = vi.fn(async (_input: RequestInfo | URL, init?: RequestInit) =>
      init?.method === 'DELETE'
        ? new Response(null, { status: 204 })
        : Response.json({ error: { message: '刷新失败' } }, { status: 503 }),
    )
    vi.stubGlobal('fetch', fetch)
    renderLibrary('/library?tab=history')
    fireEvent.click(screen.getByRole('button', { name: '清空记录' }))
    fireEvent.click(screen.getByRole('button', { name: '确认清空' }))
    expect(await screen.findByText('暂无播放记录')).toBeVisible()
    for (const kind of ['', '?kind=track', '?kind=playlist', '?kind=audiobook']) {
      expect(queryClient.getQueryData([`/library/history/entries${kind}`])).toEqual([])
    }
    expect(queryClient.getQueryData(['/library/summary'])).toMatchObject({
      history: 0,
      historyTracks: 0,
      historyPlaylists: 0,
      historyAudiobooks: 0,
      favoritePlaylists: 2,
    })
    expect(fetch.mock.calls.filter(([, init]) => init?.method === 'DELETE')).toHaveLength(1)
  })

  it('清空写入失败保留记录与确认入口，不伪造空态', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => Response.json({ error: { message: '写入失败' } }, { status: 503 })),
    )
    renderLibrary('/library?tab=history')
    fireEvent.click(screen.getByRole('button', { name: '清空记录' }))
    fireEvent.click(screen.getByRole('button', { name: '确认清空' }))
    await waitFor(() => expect(screen.getByRole('button', { name: '确认清空' })).toBeEnabled())
    expect(within(screen.getByRole('dialog')).getByRole('alert')).toHaveTextContent('写入失败')
    fireEvent.click(screen.getByRole('button', { name: '保留记录' }))
    fireEvent.click(screen.getByRole('button', { name: '清空记录' }))
    expect(within(screen.getByRole('dialog')).queryByRole('alert')).toBeNull()
    expect(queryClient.getQueryData(['/library/history/entries'])).toEqual(history)
    expect(queryClient.getQueryData(['/library/summary'])).toMatchObject({ history: 3 })
  })

  it('会话已切换时，旧清空请求的迟到确认不抹掉新历史', async () => {
    let resolve!: (response: Response) => void
    vi.stubGlobal(
      'fetch',
      vi.fn(
        () =>
          new Promise<Response>((done) => {
            resolve = done
          }),
      ),
    )
    renderLibrary('/library?tab=history')
    fireEvent.click(screen.getByRole('button', { name: '清空记录' }))
    fireEvent.click(screen.getByRole('button', { name: '确认清空' }))
    const nextHistory = [{ ...history[0], track: { ...track, id: 'new-session' } }]
    await act(async () => {
      queryClient.removeQueries({
        predicate: (query) => String(query.queryKey[0]).startsWith('/library/history'),
      })
      queryClient.setQueryData(['/library/history/entries'], nextHistory)
      queryClient.setQueryData(['/library/summary'], { history: 1 })
      resolve(new Response(null, { status: 204 }))
    })
    await waitFor(() => expect(screen.getByRole('button', { name: '确认清空' })).toBeEnabled())
    expect(queryClient.getQueryData(['/library/history/entries'])).toEqual(nextHistory)
    expect(queryClient.getQueryData(['/library/summary'])).toEqual({ history: 1 })
  })

  it('切换资料库撤销正在清空记录的请求，迟到失败不覆盖本轮提示', async () => {
    activateDataIdentity({ generation: 'a'.repeat(32), resetLegacy: true })
    let reject!: (error: Error) => void
    const fetcher = vi.fn(async (_url: RequestInfo | URL, init?: RequestInit) => {
      if (init?.method !== 'DELETE') return Response.json([])
      return new Promise<Response>((_resolve, fail) => {
        reject = fail
      })
    })
    vi.stubGlobal('fetch', fetcher)
    renderLibrary('/library?tab=history')
    fireEvent.click(screen.getByRole('button', { name: '清空记录' }))
    fireEvent.click(screen.getByRole('button', { name: '确认清空' }))

    await act(async () => {
      activateDataIdentity({ generation: 'b'.repeat(32), resetLegacy: true })
      reject(new Error('旧请求失败'))
    })
    await waitFor(() => expect(screen.getByRole('button', { name: '确认清空' })).toBeEnabled())
    expect(fetcher.mock.calls.find(([, init]) => init?.method === 'DELETE')?.[1]?.signal?.aborted).toBe(true)
    expect(useUI.getState().toast).toBeNull()
  })

  it('本机收藏的专辑歌手可独立打开和取消，不混入歌单', () => {
    toggleSavedMusic({ kind: 'artist', id: 'wy:1', title: '北风', trackCount: 2, source: 'wy' })
    toggleSavedMusic({
      kind: 'album',
      id: 'wy:1',
      title: '春日',
      artist: '北风',
      trackCount: 2,
      source: 'wy',
    })
    renderLibrary('/library?tab=albums')
    expect(screen.getByRole('link', { name: /春日/ })).toHaveAttribute(
      'href',
      '/search?q=' + encodeURIComponent('春日') + '&type=track&source=wy',
    )
    fireEvent.click(screen.getByRole('button', { name: '取消收藏 春日' }))
    expect(screen.getByText('暂无收藏专辑')).toBeVisible()
    fireEvent.click(screen.getByRole('tab', { name: /歌手/ }))
    expect(screen.getByRole('link', { name: /北风/ })).toHaveAttribute(
      'href',
      '/search?q=' + encodeURIComponent('北风') + '&type=track&source=wy',
    )
  })
  it('旧榜单复用目录名称，来源入口分别跳到榜单、推荐、专辑和自建歌单', () => {
    const items = ['kw:chart_1', 'daily-recommendations', 'album:wy:1', 'local:demo']
    queryClient.setQueryData(
      ['/library/history/entries'],
      items.map((id, i) => ({
        ...history[0],
        contextId: id,
        track: { ...track, id: 'wy:' + i, providerId: 'wy' },
      })),
    )
    queryClient.setQueryData(['/charts?source=all'], [{ id: items[0], title: '热歌榜' }])
    queryClient.setQueryData(['/library/playlists'], [{ id: items[3], title: '我的歌单' }])
    renderLibrary('/library?tab=history&kind=playlist')
    expect(screen.getByRole('link', { name: /热歌榜/ })).toHaveAttribute('href', '/charts/kw%3Achart_1')
    expect(screen.getByRole('link', { name: /每日推荐/ })).toHaveAttribute('href', '/discover/daily')
    expect(screen.getByRole('link', { name: /演示专辑/ })).toHaveAttribute(
      'href',
      '/search?q=' + encodeURIComponent(track.album) + '&type=track&source=wy',
    )
    expect(screen.getByRole('link', { name: /我的歌单/ })).toHaveAttribute(
      'href',
      '/library/playlists/local%3Ademo',
    )
    expect(fetch).not.toHaveBeenCalled()
  })
  it('六个收藏分类分开显示歌曲、歌单、听书作品和章节', () => {
    queryClient.setQueryData(['/library/favorites/tracks'], [track, history[1]!.track])
    renderLibrary('/library?tab=playlists')
    expect(screen.getAllByRole('tab').map((t) => t.textContent)).toEqual([
      '单曲1',
      '歌单1',
      '专辑0',
      '听书1',
      '节目1',
      '歌手0',
    ])
    expect(screen.getByRole('link', { name: /清晨歌单/ })).toHaveAttribute(
      'href',
      '/playlists/wy%3Aplaylist_1',
    )
    expect(screen.queryByText('盗墓笔记')).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('tab', { name: /听书/ }))
    expect(screen.getByRole('link', { name: /盗墓笔记/ })).toHaveAttribute(
      'href',
      '/audiobooks/albums/kw%3Abook_album_10250871',
    )
    fireEvent.click(screen.getByRole('tab', { name: /节目/ }))
    expect(screen.getByRole('link', { name: /夜航章节/ })).toHaveAttribute(
      'href',
      '/audiobooks/albums/kw%3Abook_album_10250871',
    )
    fireEvent.click(screen.getByRole('tab', { name: /单曲/ }))
    expect(screen.queryByText('夜航章节')).not.toBeInTheDocument()
    expect(screen.getByText('清晨歌曲')).toBeVisible()
    fireEvent.keyDown(screen.getByRole('tab', { name: /单曲/ }), { key: 'End' })
    expect(screen.getByRole('tab', { name: /歌手/ })).toHaveFocus()
    expect(screen.getByRole('link', { name: '搜索歌手' })).toHaveAttribute('href', '/search?type=artist')
  })

  it('最近全部展示来源、单曲和节目，按来源去重后分组计数，分类切换不再发请求', () => {
    const directory = vi.spyOn(player, 'playDirectory').mockResolvedValue()
    queryClient.setQueryData(
      ['/library/history/entries'],
      [...history, { ...history[0], track: { ...track, id: 'demo:other', title: '另一首歌' } }],
    )
    renderLibrary('/library?tab=history')
    const filters = within(screen.getByRole('tablist', { name: '播放记录筛选' }))
    expect(filters.getAllByRole('tab').map((t) => t.textContent)).toEqual([
      '全部6',
      '单曲3',
      '歌单专辑1',
      '听书1',
      '节目1',
    ])
    expect(screen.getAllByRole('heading').map((t) => t.textContent)).toEqual([
      '最近播放',
      '最近收听',
      '单曲',
      '节目',
    ])
    expect(screen.getByRole('link', { name: /清晨歌单/ })).toHaveAttribute(
      'href',
      '/playlists/wy%3Aplaylist_1',
    )
    expect(screen.getByText('独奏单曲')).toBeVisible()
    fireEvent.click(filters.getByRole('tab', { name: /歌单专辑/ }))
    expect(screen.getByText('清晨歌单')).toBeVisible()
    expect(screen.queryByText('清晨歌曲')).not.toBeInTheDocument()
    fireEvent.click(filters.getByRole('tab', { name: /单曲/ }))
    expect(screen.getByText('清晨歌曲')).toBeVisible()
    expect(screen.queryByText('夜航章节')).not.toBeInTheDocument()
    fireEvent.click(filters.getByRole('tab', { name: /听书/ }))
    expect(screen.getByRole('link', { name: /盗墓笔记/ })).toHaveAttribute(
      'href',
      '/audiobooks/albums/kw%3Abook_album_10250871',
    )
    expect(screen.queryByText('独奏单曲')).not.toBeInTheDocument()
    fireEvent.click(filters.getByRole('tab', { name: /节目/ }))
    fireEvent.click(screen.getByRole('button', { name: '播放 夜航章节' }))
    expect(directory.mock.calls[0]?.[0]).toBe(album.id)
    expect(directory.mock.calls[0]?.[4]).toBe(history[1]!.track.id)
    fireEvent.click(screen.getByRole('button', { name: '更多操作 夜航章节' }))
    expect(screen.getByRole('dialog', { name: '节目操作' })).toBeVisible()
    expect(screen.getByRole('button', { name: '收藏 夜航章节' })).toBeVisible()
    expect(fetch).not.toHaveBeenCalled()
  })
})
