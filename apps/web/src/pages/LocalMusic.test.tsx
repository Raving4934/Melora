import { MemoryRouter } from 'react-router'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { queryClient } from '../lib/api'
import { readLyricPick, saveLyricPick } from '../lib/local-lyric-picks'
import * as localCover from '../lib/local-cover'
import { downloadLocalMusic } from '../lib/local-music'
import { player, usePlayer } from '../stores/player'
import { useUI } from '../stores/ui'
import { LocalMusicPage } from './LocalMusic'
import { orderLocalTracks, type LocalTrack } from './LocalMusicOrdering'

it('在真正滚动的歌曲列表指定纵向触控，允许侧栏接管横滑', () => {
  // jsdom 无法用 PointerEvent 模拟浏览器在滚动容器边界中止手势。
  const styles = readFileSync(resolve('src/pages/LocalMusic.css'), 'utf8')
  const scrollers = styles.match(/\.local-music-list\s*\{[^}]*touch-action[^}]*\}/)?.[0]
  expect(scrollers).toContain('overflow: hidden auto;')
  expect(scrollers).toContain('touch-action: pan-y pinch-zoom;')
})

vi.mock('../lib/local-music', async (original) => ({
  ...(await original<typeof import('../lib/local-music')>()),
  downloadLocalMusic: vi.fn(),
}))

function song(no: number, title: string, artist = '', size = 1_024): LocalTrack {
  return {
    id: 'local:' + no.toString(16).padStart(64, '0'),
    providerId: 'local',
    title,
    artist,
    fileName: title + '.flac',
    folder: '导入专辑',
    album: '',
    duration: 96,
    size,
    modifiedAt: 1_700_000_000_000,
    coverUrl: '',
    qualities: [],
    canDownload: true,
  }
}

const first = song(1, '繁體', '李明', 14_000)
const second = song(2, 'Éclair', '陈小姐', 2_000)
const third = song(3, '中文歌曲', '周杰伦', 1_000)
const files = [first, second, third]
const json = (value: unknown) =>
  new Response(JSON.stringify(value), { headers: { 'Content-Type': 'application/json' } })

function mount(tracks: LocalTrack[] | null = files) {
  if (tracks) queryClient.setQueryData(['/local-music'], { configured: true, tracks })
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <LocalMusicPage />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

const click = (name: string) => fireEvent.click(screen.getByRole('button', { name }))

function compactLayout(matches: boolean) {
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches }))
}

beforeEach(() => {
  localStorage.removeItem('melora:local-order:v1')
  queryClient.clear()
  compactLayout(true)
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('不应发出网络请求')))
  vi.mocked(downloadLocalMusic).mockResolvedValue(undefined)
  HTMLDialogElement.prototype.showModal = function () {
    this.setAttribute('open', '')
  }
  HTMLDialogElement.prototype.close = function () {
    this.removeAttribute('open')
  }
})

afterEach(() => {
  cleanup()
  queryClient.clear()
  usePlayer.setState(usePlayer.getInitialState(), true)
  useUI.setState(useUI.getInitialState())
  vi.clearAllMocks()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

it.each([true, false])('本地列表仅当前曲目加载时转圈、播放时跳动，暂停保留选中（小屏=%s）', (compact) => {
  compactLayout(compact)
  const { container } = mount()
  act(() => usePlayer.setState({ track: first, loading: true, playing: false }))
  expect(screen.getByRole('button', { name: '取消加载 繁體' }).querySelector('.spin')).toBeVisible()
  act(() => usePlayer.setState({ track: second }))
  expect(container.querySelectorAll('.local-music-track .spin')).toHaveLength(1)
  expect(screen.getByRole('button', { name: '取消加载 Éclair' }).querySelector('.spin')).toBeVisible()
  act(() => usePlayer.setState({ loading: false, playing: true }))
  expect(container.querySelector('.local-music-track .spin')).toBeNull()
  expect(screen.getByRole('button', { name: '暂停 Éclair' }).querySelector('.track-equalizer')).toBeVisible()
  act(() => usePlayer.setState({ playing: false }))
  expect(container.querySelector('.track-equalizer')).toBeNull()
  expect(screen.getByRole('button', { name: '播放 Éclair' })).toHaveAttribute('aria-current', 'true')
})

it('本地曲目可用同一收藏库切换收藏，也能单选和多选加入歌单', async () => {
  const favoritePath = '/library/favorites/tracks'
  const firstPath = favoritePath + '/' + encodeURIComponent(first.id)
  let favorites: LocalTrack[] = []
  const fetcher = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    if (String(input).endsWith(firstPath) && init?.method === 'POST') favorites = [first]
    if (String(input).endsWith(firstPath) && init?.method === 'DELETE') favorites = []
    return json(String(input).endsWith(favoritePath) ? favorites : { ok: true })
  })
  vi.stubGlobal('fetch', fetcher)
  queryClient.setQueryData([favoritePath], [])
  mount()
  click('繁體 的歌曲操作')
  click('收藏 繁體')
  await waitFor(() => expect(screen.getByRole('button', { name: '取消收藏 繁體' })).toBeEnabled())
  expect(queryClient.getQueryData([favoritePath])).toEqual([first])
  click('取消收藏 繁體')
  await waitFor(() => expect(screen.getByRole('button', { name: '收藏 繁體' })).toBeEnabled())
  expect(queryClient.getQueryData([favoritePath])).toEqual([])

  click('添加到歌单')
  expect(useUI.getState().playlistTracks).toEqual([first])
  expect(screen.queryByRole('dialog', { name: first.title })).toBeNull()
  useUI.getState().openPlaylist(null)

  click('多选歌曲')
  click('选择 繁體')
  click('选择 中文歌曲')
  click('将所选歌曲添加到歌单')
  expect(useUI.getState().playlistTracks?.map((track) => track.id)).toEqual([first.id, third.id])
})

it('歌名和专辑使用各自的字母索引，按年份排序时无标签歌曲始终排在最后', () => {
  const songs = [{ ...first, year: 2025, album: '江南' }, { ...second, year: 2008, album: '北方' }, third]
  expect([...orderLocalTracks(songs, 'album', false).sections.keys()]).toEqual(['#', 'B', 'J'])
  expect([...orderLocalTracks(songs, 'title', true).sections.keys()]).toEqual(['Z', 'F', 'E'])
  expect(orderLocalTracks(songs, 'year', false).queue.map((t) => t.year)).toEqual([2008, 2025, undefined])
  expect(orderLocalTracks(songs, 'year', true).queue.map((t) => t.year)).toEqual([2025, 2008, undefined])
})

it('中英文按拼音及字母分组，可跳转并播放搜索结果', () => {
  const play = vi.spyOn(player, 'play').mockResolvedValue()
  mount()
  expect(screen.queryByRole('heading', { level: 2 })).toBeNull()
  const index = screen.getByRole('navigation', { name: '歌曲字母索引' })
  expect(within(index).getAllByRole('button')).toHaveLength(28)
  expect(screen.getByRole('button', { name: '跳到 E 组' })).toHaveAttribute('aria-current', 'true')
  click('跳到 Z 组')
  expect(screen.getByRole('button', { name: '跳到 Z 组' })).toHaveAttribute('aria-current', 'true')
  click('播放 繁體')
  expect(play).toHaveBeenLastCalledWith(first, [second, first, third])

  expect(screen.queryByRole('searchbox')).toBeNull()
  click('搜索本地歌曲')
  const search = screen.getByRole('searchbox', { name: '搜索本地歌曲' })
  expect(search).toHaveFocus()
  fireEvent.change(search, { target: { value: '导入专辑 中文歌曲.flac' } })
  expect(screen.queryByRole('button', { name: '播放 繁體' })).not.toBeInTheDocument()
  click('播放搜索结果')
  expect(play).toHaveBeenLastCalledWith(third, [third])
  click('清空本地搜索')
  expect(search).toHaveFocus()
  expect(screen.getByText('输入关键词搜索本地歌曲')).toBeVisible()
  click('取消搜索')

  const row = screen.getByRole('button', { name: '播放 繁體' })
  click('排序方式')
  click('大小')
  expect(screen.queryByRole('navigation', { name: '歌曲字母索引' })).not.toBeInTheDocument()
  expect(screen.getByRole('button', { name: '播放 繁體' })).toBe(row)
  click('播放全部')
  expect(play).toHaveBeenLastCalledWith(third, [third, second, first])
  click('排序方式')
  click('降序')
  click('关闭')
  click('播放全部')
  expect(play).toHaveBeenLastCalledWith(first, [first, second, third])
  cleanup()
  mount()
  click('播放全部')
  expect(play).toHaveBeenLastCalledWith(first, [first, second, third])
})

it('大屏常显搜索和播放工具，整行可以点播，筛选结束后恢复字母索引', () => {
  compactLayout(false)
  const tagged = {
    ...first,
    album: '海边录音',
    audioSpec: { codec: 'FLAC', bitDepth: 24, sampleRate: 96000 },
    coverUrl: '/covers/coast.svg',
  }
  const play = vi.spyOn(player, 'play').mockResolvedValue()
  mount([tagged, second])

  expect(screen.getByRole('heading', { name: '本地歌曲' })).toBeVisible()
  expect(screen.getByText('2 首歌曲')).toBeVisible()
  expect(screen.getByRole('button', { name: '播放全部' })).toHaveTextContent('播放全部')
  expect(screen.getByRole('button', { name: '定位当前播放' })).toBeVisible()

  const row = screen.getByRole('button', { name: '播放 繁體' })
  expect(row.querySelector('img')).toBeInTheDocument()
  expect(within(row).getByText('HR')).toBeVisible()
  expect(within(row).getByText('01:36')).toBeVisible()
  fireEvent.click(within(row).getByText('海边录音'))
  expect(play).toHaveBeenLastCalledWith(tagged, [second, tagged])

  const search = screen.getByRole('searchbox', { name: '搜索本地歌曲' })
  fireEvent.change(search, { target: { value: '海边录音' } })
  expect(screen.getByText('1 / 2 首')).toBeVisible()
  expect(screen.queryByRole('button', { name: '播放 Éclair' })).not.toBeInTheDocument()
  expect(screen.queryByRole('navigation', { name: '歌曲字母索引' })).not.toBeInTheDocument()
  click('播放搜索结果')
  expect(play).toHaveBeenLastCalledWith(tagged, [tagged])

  fireEvent.change(search, { target: { value: '不存在的歌曲' } })
  expect(screen.getByRole('button', { name: '播放搜索结果' })).toBeDisabled()
  expect(screen.getByRole('button', { name: '排序方式' })).toBeVisible()
  click('清空本地搜索')
  expect(search).toHaveValue('')
  expect(search).toHaveFocus()
  expect(screen.getByRole('navigation', { name: '歌曲字母索引' })).toBeVisible()
})

it.each([
  { compact: false, menu: false },
  { compact: false, menu: true },
  { compact: true, menu: true },
])('打开所选歌曲的编辑器并能关闭（小屏 $compact，更多菜单 $menu）', async ({ compact, menu }) => {
  compactLayout(compact)
  const fetcher = vi
    .fn()
    .mockResolvedValue(json({ track: first, revision: 'v1', writable: true, lyrics: '', sidecar: false }))
  vi.stubGlobal('fetch', fetcher)
  mount()

  const directEdit = '编辑 繁體 的歌曲信息'
  if (compact) expect(screen.queryByRole('button', { name: directEdit })).not.toBeInTheDocument()
  if (menu) {
    click('繁體 的歌曲操作')
    click('编辑歌曲信息')
    expect(screen.queryByRole('dialog', { name: first.title })).not.toBeInTheDocument()
  } else click(directEdit)

  const editor = screen.getByRole('dialog', { name: '编辑歌曲信息' })
  expect(editor.hasAttribute('data-sheet')).toBe(compact)
  expect(await within(editor).findByRole('textbox', { name: '歌曲名' })).toHaveValue(first.title)
  expect(fetcher).toHaveBeenCalledWith(
    expect.stringContaining(`/local-music/${encodeURIComponent(first.id)}/metadata`),
    expect.anything(),
  )
  fireEvent.click(within(editor).getByRole('button', { name: '关闭' }))
  expect(screen.queryByRole('dialog', { name: '编辑歌曲信息' })).not.toBeInTheDocument()
  expect(screen.getByRole('button', { name: '播放 繁體' })).toBeVisible()
})

it('多选在右侧切换勾选圈，保留实测音质与封面，底部仅播放所选并退出多选', () => {
  const play = vi.spyOn(player, 'play').mockResolvedValue()
  const tagged = {
    ...first,
    audioSpec: { codec: 'FLAC', bitDepth: 24, sampleRate: 96000 },
    coverUrl: '/covers/coast.svg',
  }
  mount([tagged, third])
  const row = screen.getByRole('button', { name: '播放 繁體' })
  const cover = row.querySelector('img')
  expect(cover).toBeInTheDocument()
  expect(row).toHaveTextContent('HR')
  click('多选歌曲')
  click('选择 繁體')
  expect(screen.getByRole('button', { name: '选择 繁體' }).querySelector('img')).toBe(cover)
  expect(screen.queryByRole('button', { name: '定位当前播放' })).toBeNull()
  click('播放所选歌曲')
  expect(play).toHaveBeenCalledWith(tagged, [tagged])
  expect(screen.getByRole('button', { name: '多选歌曲' })).toBeVisible()
})

it('随机播放只使用当前搜索命中的歌曲，不修改原列表顺序', () => {
  const play = vi.spyOn(player, 'play').mockResolvedValue()
  mount()
  click('搜索本地歌曲')
  const field = screen.getByRole('searchbox')
  fireEvent.change(field, { target: { value: '中文' } })
  click('随机播放搜索结果')
  expect(play).toHaveBeenCalledWith(third, [third])
  fireEvent.keyDown(field, { key: 'Escape' })
  click('播放全部')
  expect(play).toHaveBeenLastCalledWith(second, [second, first, third])
})

it('刷新只在第一页重扫，保留列表与筛选到末页并按歌曲去重', async () => {
  let finish!: (response: Response) => void
  const fetcher = vi
    .fn()
    .mockResolvedValueOnce(json({ configured: true, tracks: [first], pending: true, cursor: 'refresh:1' }))
    .mockReturnValueOnce(
      new Promise<Response>((resolve) => {
        finish = resolve
      }),
    )
  vi.stubGlobal('fetch', fetcher)
  mount()
  click('刷新')
  expect(screen.getByRole('button', { name: '刷新' })).toBeDisabled()
  expect(screen.getByRole('status')).toHaveTextContent('正在刷新本地歌曲')
  click('搜索本地歌曲')
  const search = screen.getByRole('searchbox')
  fireEvent.change(search, { target: { value: '中文' } })
  await waitFor(() =>
    expect(fetcher).toHaveBeenCalledWith(
      expect.stringContaining('/local-music?progressive=1&cursor=refresh%3A1'),
      expect.anything(),
    ),
  )
  expect(fetcher.mock.calls.map(([url]) => new URL(String(url), window.location.origin).search)).toEqual([
    '?progressive=1&refresh=1',
    '?progressive=1&cursor=refresh%3A1',
  ])
  expect(screen.getByRole('button', { name: '播放 中文歌曲' })).toBeInTheDocument()
  finish(json({ configured: true, tracks: [first, song(4, '中文新曲')] }))
  expect(await screen.findByRole('button', { name: '播放 中文新曲' })).toBeVisible()
  expect(search).toHaveValue('中文')
  expect(screen.queryByRole('button', { name: '播放 中文歌曲' })).not.toBeInTheDocument()
  expect(queryClient.getQueryData(['/local-music'])).toMatchObject({ tracks: [first, song(4, '中文新曲')] })
})

it.each([true, false])('首次请求和已完成索引的分页均不显示扫描或空态（小屏 %s）', async (compact) => {
  compactLayout(compact)
  function deferred() {
    let resolve!: (response: Response) => void
    const promise = new Promise<Response>((done) => {
      resolve = done
    })
    return { promise, resolve }
  }
  const start = deferred()
  const end = deferred()
  vi.stubGlobal('fetch', vi.fn().mockReturnValueOnce(start.promise).mockReturnValueOnce(end.promise))
  mount(null)
  expect(screen.queryByText(/正在扫描|尚未配置|还没有本地歌曲/)).toBeNull()
  start.resolve(
    json({ configured: true, tracks: [first], pending: true, scanning: false, cursor: 'cached:1' }),
  )
  const ready = await screen.findByRole('button', { name: '播放 繁體' })
  expect(screen.queryByText(/正在扫描/)).toBeNull()
  expect(screen.getByRole('button', { name: '刷新' })).toBeDisabled()
  end.resolve(json({ configured: true, tracks: [second], pending: false, scanning: false }))
  expect(await screen.findByRole('button', { name: '播放 Éclair' })).toBeVisible()
  expect(screen.getByRole('button', { name: '播放 繁體' })).toBe(ready)
  expect(screen.getByRole('button', { name: '刷新' })).toBeEnabled()
})

it.each([true, false])('渐进读取空批次时显示扫描状态，首批就能点播（小屏 %s）', async (compact) => {
  compactLayout(compact)
  let finish!: (response: Response) => void
  const tail = new Promise<Response>((resolve) => {
    finish = resolve
  })
  const fetcher = vi
    .fn()
    .mockResolvedValueOnce(
      json({ configured: true, tracks: [], pending: true, scanning: true, cursor: 'scan:0', scanned: 16 }),
    )
    .mockResolvedValueOnce(
      json({
        configured: true,
        tracks: [first],
        pending: true,
        scanning: true,
        cursor: 'scan:1',
        scanned: 24,
      }),
    )
    .mockReturnValueOnce(tail)
  vi.stubGlobal('fetch', fetcher)
  const play = vi.spyOn(player, 'play').mockResolvedValue()
  mount(null)
  expect(await screen.findByText('已检查 16 个音频文件')).toBeVisible()
  expect(fetcher).toHaveBeenCalledTimes(1)
  const ready = await screen.findByRole('button', { name: '播放 繁體' })
  fireEvent.click(ready)
  expect(play).toHaveBeenCalledWith(first, [first])
  expect(fetcher.mock.calls.map(([url]) => new URL(String(url), window.location.origin).search)).toEqual([
    '?progressive=1',
    '?progressive=1&cursor=scan%3A0',
    '?progressive=1&cursor=scan%3A1',
  ])
  expect(screen.getByRole('status')).toHaveTextContent('正在扫描本地歌曲')
  finish(json({ configured: true, tracks: [second], pending: false, cursor: 'scan:2', scanned: 25 }))
  expect(await screen.findByRole('button', { name: '播放 Éclair' })).toBeVisible()
  expect(screen.getByRole('button', { name: '播放 繁體' })).toBe(ready)
  expect(screen.queryByText('正在扫描本地歌曲')).not.toBeInTheDocument()
})

it('游标重置后发布新扫描，新增前序歌曲时保持已阅读的滚动位置', async () => {
  let reset!: (response: Response) => void
  const next = new Promise<Response>((resolve) => {
    reset = resolve
  })
  let finish!: (response: Response) => void
  const later = new Promise<Response>((resolve) => {
    finish = resolve
  })
  const fetcher = vi
    .fn()
    .mockResolvedValueOnce(json({ configured: true, tracks: [third], pending: true, cursor: 'old:1' }))
    .mockReturnValueOnce(next)
    .mockReturnValueOnce(later)
  vi.stubGlobal('fetch', fetcher)
  vi.spyOn(HTMLElement.prototype, 'offsetTop', 'get').mockImplementation(function (this: HTMLElement) {
    return this.parentElement ? [...this.parentElement.children].indexOf(this) * 58 : 0
  })
  vi.spyOn(HTMLElement.prototype, 'offsetHeight', 'get').mockReturnValue(58)
  mount(null)
  await screen.findByRole('button', { name: '播放 中文歌曲' })
  reset(json({ configured: true, tracks: [first, second], pending: true, cursor: 'new:2', reset: true }))
  await screen.findByRole('button', { name: '播放 繁體' })
  expect(screen.queryByRole('button', { name: '播放 中文歌曲' })).not.toBeInTheDocument()
  const list = screen.getByRole('list', { name: '本地歌曲列表' })
  list.scrollTop = 60
  fireEvent.scroll(list)
  finish(json({ configured: true, tracks: [song(4, 'A 首曲')], cursor: 'new:3', pending: false }))
  expect(await screen.findByRole('button', { name: '播放 A 首曲' })).toBeVisible()
  expect(list.scrollTop).toBe(118)
})

it('扫描期间删除曲目，在途的旧分页无法把它加回来', async () => {
  let finish!: (response: Response) => void
  const tail = new Promise<Response>((resolve) => {
    finish = resolve
  })
  const fetcher = vi.fn(async (input: RequestInfo | URL) => {
    const url = new URL(String(input), window.location.origin)
    if (url.pathname.endsWith('/delete')) return json({ deleted: [first.id], failed: [] })
    if (url.searchParams.has('cursor')) return tail
    return json({ configured: true, tracks: [first], pending: true, scanning: true, cursor: 'scan:1' })
  })
  vi.stubGlobal('fetch', fetcher)
  mount(null)
  fireEvent.click(await screen.findByRole('button', { name: '繁體 的歌曲操作' }))
  click('删除本地文件')
  click('确认删除')
  await waitFor(() => expect(screen.queryByRole('button', { name: '播放 繁體' })).not.toBeInTheDocument())
  finish(json({ configured: true, tracks: [first, third], pending: false, cursor: 'scan:3' }))
  expect(await screen.findByRole('button', { name: '播放 中文歌曲' })).toBeVisible()
  expect(screen.queryByRole('button', { name: '播放 繁體' })).not.toBeInTheDocument()
  const paths = fetcher.mock.calls.map(([url]) => new URL(String(url), window.location.origin))
  expect(paths.filter(({ pathname }) => pathname.endsWith('/local-music'))).toHaveLength(2)
})

it('小屏歌曲操作使用抽屉，下载单首与多选可走同一个下载入口', async () => {
  vi.stubGlobal('matchMedia', (query: string) =>
    Object.assign(new EventTarget(), { matches: query.includes('800px') }),
  )
  mount()
  click('中文歌曲 的歌曲操作')
  const menu = screen.getByRole('dialog', { name: '中文歌曲' })
  expect(menu).toHaveAttribute('data-sheet', '')
  fireEvent.click(within(menu).getByRole('button', { name: '下载到此设备' }))
  await waitFor(() => expect(downloadLocalMusic).toHaveBeenCalledWith([third.id]))
  click('多选歌曲')
  click('全选')
  const enqueue = vi.spyOn(player, 'enqueue').mockReturnValue(3)
  click('将所选歌曲加入队列')
  expect(enqueue).toHaveBeenCalledWith([second, first, third])
  click('下载所选歌曲')
  await waitFor(() => expect(downloadLocalMusic).toHaveBeenLastCalledWith([second.id, first.id, third.id]))
})

it('删除需确认，部分失败时仅清除已删除的歌曲并保留失败项', async () => {
  const removeDeletedTracks = vi.spyOn(player, 'removeDeletedTracks').mockImplementation(() => {})
  const fetcher = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    if (String(input).endsWith('/local-music/delete') && init?.method === 'POST')
      return json({ deleted: [first.id], failed: [third.id] })
    return json({ configured: true, tracks: [second, third] })
  })
  vi.stubGlobal('fetch', fetcher)
  mount()
  click('多选歌曲')
  click('选择 繁體')
  click('选择 中文歌曲')
  click('删除所选歌曲')
  let confirm = screen.getByRole('dialog', { name: '删除本地文件' })
  expect(within(confirm).getByRole('button', { name: '取消' })).toHaveFocus()
  fireEvent.click(within(confirm).getByRole('button', { name: '取消' }))
  expect(fetcher).not.toHaveBeenCalled()
  click('删除所选歌曲')
  confirm = screen.getByRole('dialog', { name: '删除本地文件' })
  fireEvent.click(within(confirm).getByRole('button', { name: '确认删除' }))
  await waitFor(() => expect(removeDeletedTracks).toHaveBeenCalledWith([first.id]))
  expect(fetcher.mock.calls[0]?.[1]).toMatchObject({ body: JSON.stringify({ ids: [first.id, third.id] }) })
  expect(screen.queryByRole('button', { name: '选择 繁體' })).not.toBeInTheDocument()
  expect(screen.getByRole('button', { name: '选择 中文歌曲' })).toHaveAttribute('aria-pressed', 'true')
  expect(screen.getByText('已选中 1 项')).toBeVisible()
})

it('超出服务端上限时限制批量删除和下载，仍可加入队列', () => {
  mount(Array.from({ length: 101 }, (_, index) => song(index, '文件 ' + index)))
  click('多选歌曲')
  click('全选')
  expect(screen.getByText('每次最多下载或删除 100 首歌曲')).toBeVisible()
  expect(screen.getByRole('button', { name: '下载所选歌曲' })).toBeDisabled()
  expect(screen.getByRole('button', { name: '删除所选歌曲' })).toBeDisabled()
  expect(screen.getByRole('button', { name: '将所选歌曲加入队列' })).toBeEnabled()
})

it('未配置目录时展示说明与刷新', () => {
  queryClient.setQueryData(['/local-music'], { configured: false, tracks: [] })
  mount(null)
  expect(screen.getByText('尚未配置本地歌曲目录')).toBeVisible()
  expect(screen.getByRole('link', { name: '选择音乐目录' })).toHaveAttribute(
    'href',
    '/settings#local-music-settings',
  )
  expect(screen.getByRole('button', { name: '播放全部' })).toBeDisabled()
  expect(screen.getByRole('button', { name: '刷新' })).toBeEnabled()
})

it('搜索填入草稿并保留逐字歌词，二次确认才把变更字段写入歌曲', async () => {
  compactLayout(false)
  const patches: unknown[] = []
  vi.spyOn(localCover, 'prepareLocalCover').mockResolvedValue('data:image/jpeg;base64,QUJD')
  const match = {
    ...first,
    title: '繁体',
    id: 'kw:45',
    providerId: 'kw',
    album: '同名专辑',
    year: 2020,
    coverUrl: 'https://example.com/a.jpg',
  }
  saveLyricPick(first.id, { id: match.id, title: match.title, artist: match.artist })
  const updated = { ...first, title: match.title, year: 2026, album: match.album }
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: RequestInfo | URL, init?: RequestInit) => {
      if (init?.method === 'PATCH') {
        patches.push(JSON.parse(String(init.body)))
        return json(updated)
      }
      if (String(url).endsWith('/providers')) return json([])
      if (String(url).includes('/search?')) return json({ tracks: [match] })
      if (String(url).endsWith('/lyrics'))
        return json({
          lines: [
            {
              time: 3,
              text: '早安',
              words: [
                { time: 3, end: 3.4, text: '早' },
                { time: 3.4, end: 4.05, text: '安' },
              ],
            },
          ],
        })
      if (String(url).endsWith('/metadata'))
        return json({ track: first, lyrics: '', revision: 'rev1', writable: true })
      return json({ configured: true, tracks: [updated] })
    }),
  )
  mount([first])
  click('编辑 繁體 的歌曲信息')
  fireEvent.click(await screen.findByRole('button', { name: '联网搜索' }))
  fireEvent.click(await screen.findByRole('button', { name: /繁体.*同名专辑/ }))
  const lyrics = '[00:03.000]<00:03.000>早<00:03.400>安<00:04.050>'
  expect(await screen.findByLabelText('歌词')).toHaveValue(lyrics)
  expect(screen.getByLabelText('年份')).toHaveValue('2020')
  click('写入歌曲')
  expect(screen.getByText(/将永久修改原文件/)).toBeVisible()
  fireEvent.change(screen.getByLabelText('年份'), { target: { value: '2026' } })
  expect(screen.queryByRole('button', { name: '确认写入' })).toBeNull()
  click('写入歌曲')
  expect(patches).toEqual([])
  click('确认写入')
  await screen.findByRole('button', { name: '播放 繁体' })
  expect(readLyricPick(first.id)).toBeNull()
  expect(patches).toEqual([
    {
      revision: 'rev1',
      year: 2026,
      album: match.album,
      title: match.title,
      cover: 'QUJD',
      lyrics,
    },
  ])
})

it('文件冲突保留草稿，清空标签后返回编辑、取消都不再写入', async () => {
  compactLayout(false)
  const writes: unknown[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (_url: RequestInfo | URL, init?: RequestInit) => {
      if (init?.method === 'PATCH') {
        writes.push(JSON.parse(String(init.body)))
        return new Response(JSON.stringify({ code: 'local_music_changed', message: '文件已变更' }), {
          status: 409,
          headers: { 'Content-Type': 'application/json' },
        })
      }
      return json({
        track: { ...first, year: 2020, coverUrl: '/covers/old.jpg' },
        lyrics: '保留歌词',
        revision: 'v1',
        writable: true,
        sidecar: true,
      })
    }),
  )
  mount([first])
  click('编辑 繁體 的歌曲信息')
  expect(await screen.findByText(/同目录的 LRC/)).toBeVisible()
  click('移除封面')
  fireEvent.change(screen.getByLabelText('年份'), { target: { value: '' } })
  fireEvent.change(screen.getByLabelText('歌手'), { target: { value: '新歌手' } })
  click('写入歌曲')
  click('返回编辑')
  expect(writes).toEqual([])
  click('写入歌曲')
  click('确认写入')
  await screen.findByRole('button', { name: '写入歌曲' })
  expect(screen.getByLabelText('歌手')).toHaveValue('新歌手')
  expect(screen.getByLabelText('歌词')).toHaveValue('保留歌词')
  click('取消')
  expect(writes).toEqual([{ revision: 'v1', year: 0, cover: '', artist: '新歌手' }])
})

it('只读文件可以查看标签，无法提交或自动联网', async () => {
  compactLayout(false)
  const get = vi.fn(async () => json({ track: first, lyrics: '只读内容', revision: 'rev1', writable: false }))
  vi.stubGlobal('fetch', get)
  mount([first])
  click('编辑 繁體 的歌曲信息')
  expect(await screen.findByLabelText('歌词')).toHaveValue('只读内容')
  expect(screen.getByLabelText('歌曲名')).toBeDisabled()
  expect(screen.getByRole('button', { name: '写入歌曲' })).toBeDisabled()
  expect(screen.getByRole('button', { name: '联网搜索' })).toBeDisabled()
  expect(screen.getByRole('button', { name: '搜索封面' })).toBeDisabled()
  expect(get).toHaveBeenCalledTimes(1)
})

it('联网封面失败后原图和新资料都保留，重新选图复用关键词与候选，保存只发送已验证图片', async () => {
  compactLayout(false)
  const match = {
    ...first,
    id: 'wy:1',
    providerId: 'wy',
    title: '晚风',
    coverUrl: 'https://p1.music.126.net/err.jpg',
  }
  const alt = {
    ...match,
    id: 'kg:2',
    providerId: 'kg',
    title: '晚风现场',
    artist: '其他歌手',
    coverUrl: 'https://imge.kugou.com/good.jpg',
  }
  const prepare = vi
    .spyOn(localCover, 'prepareLocalCover')
    .mockRejectedValueOnce(new Error('CDN'))
    .mockRejectedValueOnce(new Error('CDN'))
    .mockResolvedValue('data:image/jpeg;base64,QUJD')
  const original = '/covers/orig.jpg'
  let queries = 0,
    lyrics = 0
  const writes: unknown[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: RequestInfo | URL, init?: RequestInit) => {
      if (init?.method === 'PATCH') {
        writes.push(JSON.parse(String(init.body)))
        return json({ ...first, title: match.title })
      }
      const path = String(url)
      if (path.endsWith('/providers')) return json([])
      if (path.includes('/search?')) {
        queries++
        return json({
          tracks: [
            match,
            alt,
            { ...alt, id: 'kg:3', coverUrl: alt.coverUrl + '#mirror' },
            { ...alt, id: 'kg:4', coverUrl: '' },
          ],
        })
      }
      if (path.endsWith('/lyrics')) {
        lyrics++
        return json({ plain: '原版歌词' })
      }
      if (path.endsWith('/metadata'))
        return json({ track: { ...first, coverUrl: original }, lyrics: '', writable: true, revision: 'v4' })
      return json({ configured: true, tracks: [first] })
    }),
  )
  mount([first])
  click('编辑 繁體 的歌曲信息')
  fireEvent.click(await screen.findByRole('button', { name: '联网搜索' }))
  fireEvent.click(await screen.findByText('晚风'))
  expect(await screen.findByText(/封面读取失败/)).toBeVisible()
  expect(screen.getByRole('button', { name: '选择封面' }).querySelector('img')).toHaveAttribute(
    'src',
    original,
  )
  expect(screen.getByLabelText('歌词')).toHaveValue('原版歌词')
  fireEvent.change(screen.getByLabelText('歌词'), { target: { value: '修正后的歌词' } })
  click('换一张')
  expect(screen.getAllByRole('button', { name: /^使用封面/ })).toHaveLength(2)
  fireEvent.click(screen.getByRole('button', { name: /^使用封面 晚风 / }))
  await screen.findByRole('button', { name: /重试封面/ })
  fireEvent.click(screen.getByRole('button', { name: /^使用封面 晚风现场/ }))
  expect(await screen.findByLabelText('歌曲名')).toHaveValue('晚风')
  expect(screen.getByLabelText('歌词')).toHaveValue('修正后的歌词')
  expect(screen.getByLabelText('歌手')).toHaveValue(first.artist)
  expect(queries).toBe(1)
  expect(lyrics).toBe(1)
  expect(writes).toHaveLength(0)
  click('写入歌曲')
  click('确认写入')
  await waitFor(() => expect(writes).toHaveLength(1))
  expect(writes[0]).toEqual({ revision: 'v4', title: '晚风', lyrics: '修正后的歌词', cover: 'QUJD' })
  expect(prepare).toHaveBeenCalledTimes(3)
})

it('独立搜索专辑封面可撤销，手选封面不会被后续整首联网匹配替换', async () => {
  compactLayout(true)
  const prepare = vi.spyOn(localCover, 'prepareLocalCover').mockResolvedValue('data:image/png;base64,QUJD')
  const cover = {
    id: 'wy:4',
    artist: '候选歌手',
    title: '夏日',
    providerId: 'wy',
    coverUrl: 'https://p1.music.126.net/summer.jpg',
  }
  const paths: string[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: RequestInfo | URL) => {
      const path = String(url)
      paths.push(path)
      if (path.endsWith('/providers')) return json([])
      if (path.includes('type=album')) return json({ albums: [cover] })
      if (path.includes('type=track'))
        return json({
          tracks: [{ ...first, ...cover, title: '云朵', coverUrl: 'https://p1.music.126.net/song.jpg' }],
        })
      if (path.endsWith('/lyrics')) return json({ lines: [] })
      return json({ track: { ...first, album: '海边' }, lyrics: '', revision: 'v3', writable: true })
    }),
  )
  mount()
  click('繁體 的歌曲操作')
  click('编辑歌曲信息')
  fireEvent.click(await screen.findByRole('button', { name: '搜索封面' }))
  expect(screen.getByRole('dialog', { name: '搜索封面' })).toHaveAttribute('data-sheet')
  click('专辑')
  fireEvent.click(await screen.findByRole('button', { name: /使用封面 夏日/ }))
  expect(await screen.findByLabelText('专辑')).toHaveValue('海边')
  expect(screen.getByLabelText('歌曲名')).toHaveValue(first.title)
  expect(paths.some((p) => p.endsWith('/lyrics'))).toBe(false)
  click('恢复原封面')
  expect(screen.getByRole('button', { name: '写入歌曲' })).toBeDisabled()
  click('搜索封面')
  fireEvent.click(await screen.findByRole('button', { name: /使用封面 夏日/ }))
  fireEvent.click(await screen.findByRole('button', { name: '联网搜索' }))
  fireEvent.click(await screen.findByRole('button', { name: /云朵/ }))
  expect(await screen.findByLabelText('歌曲名')).toHaveValue('云朵')
  expect(prepare).toHaveBeenCalledTimes(2)
  expect(screen.getByRole('button', { name: '选择封面' }).querySelector('img')).toHaveAttribute(
    'src',
    'data:image/png;base64,QUJD',
  )
  expect(paths.filter((p) => p.includes('type=album'))).toHaveLength(1)
})
