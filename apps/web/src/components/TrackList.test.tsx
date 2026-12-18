import { setPreference } from '../lib/preferences'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { LocalMatch } from '../lib/local-playback'
import type { Track } from '../lib/types'
import { player, usePlayer } from '../stores/player'
import { useUI } from '../stores/ui'
import { TrackActionDialog, TrackList } from './TrackList'

const mocks = vi.hoisted(() => ({
  useAPI: vi.fn(),
  useLocalMatches: vi.fn<(tracks: Track[]) => ReadonlyMap<string, LocalMatch>>(),
  send: vi.fn(),
  invalidate: vi.fn(),
  coverRender: vi.fn(),
  useDownloadMode: vi.fn(() => 'server'),
  APIError: class APIError extends Error {},
  queryClient: {
    getQueryData: vi.fn(),
    getQueriesData: vi.fn(() => []),
    getQueryState: vi.fn(),
    setQueryData: vi.fn(),
    getQueryCache: () => ({ find: () => undefined }),
    cancelQueries: vi.fn().mockResolvedValue(undefined),
  },
}))

vi.mock('../lib/local-playback', () => ({ useLocalMatches: mocks.useLocalMatches }))

vi.mock('../lib/api', () => ({
  useAPI: mocks.useAPI,
  send: mocks.send,
  invalidate: mocks.invalidate,
  idPath: (id: string) => encodeURIComponent(id),
  useDownloadMode: mocks.useDownloadMode,
  APIError: mocks.APIError,
  queryClient: mocks.queryClient,
}))

vi.mock('./UI', async (importOriginal) => {
  const original = await importOriginal<typeof import('./UI')>()
  return {
    ...original,
    Cover: ({ src }: { src?: string }) => {
      mocks.coverRender(src)
      return <span className="cover" data-cover={src} />
    },
  }
})

const tracks: Track[] = [
  {
    id: 'demo:first',
    providerId: 'demo',
    title: '第一首',
    artist: '歌手甲',
    album: '专辑甲',
    duration: 61,
    coverUrl: '/covers/first.svg',
    catalogQualities: ['standard'],
    qualities: ['standard'],
    canDownload: true,
  },
  {
    id: 'demo:second',
    providerId: 'demo',
    title: '第二首',
    artist: '歌手乙',
    album: '专辑乙',
    duration: 122,
    coverUrl: '/covers/second.svg',
    qualities: ['standard'],
    canDownload: false,
  },
]

beforeEach(() => {
  vi.clearAllMocks()
  mocks.useAPI.mockReturnValue({ data: [tracks[0]], isPending: false })
  mocks.useLocalMatches.mockReturnValue(new Map())
  mocks.send.mockResolvedValue(undefined)
  mocks.invalidate.mockResolvedValue(undefined)
  mocks.useDownloadMode.mockReturnValue('server')
  usePlayer.setState({ ...usePlayer.getInitialState(), track: null, queue: [] })
  useUI.setState({ toast: null, downloadTracks: null })
  Object.defineProperty(HTMLDialogElement.prototype, 'showModal', {
    configurable: true,
    value: function (this: HTMLDialogElement) {
      this.open = true
    },
  })
  Object.defineProperty(HTMLDialogElement.prototype, 'close', {
    configurable: true,
    value: function (this: HTMLDialogElement) {
      this.open = false
    },
  })
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('TrackList 性能与行为契约', () => {
  it('整张列表只读取一次下载模式，不让每个歌曲操作按钮建立 session 订阅', () => {
    render(<TrackList tracks={tracks} />)

    expect(mocks.useDownloadMode).toHaveBeenCalledOnce()
  })

  it('整张列表只订阅一次收藏数据，并从共享集合派生每行状态', () => {
    const view = render(<TrackList tracks={tracks} />)

    expect(mocks.useAPI).toHaveBeenCalledOnce()
    expect(mocks.useAPI).toHaveBeenCalledWith('/library/favorites/tracks', true)
    expect(screen.getByRole('button', { name: '取消收藏 第一首' })).toHaveAttribute('aria-pressed', 'true')
    expect(screen.getByRole('button', { name: '收藏 第二首' })).toHaveAttribute('aria-pressed', 'false')
    expect(view.container.querySelector('.track-list')).not.toHaveClass('compact')
    expect(view.container.querySelectorAll('.track-row')).toHaveLength(2)
    expect(view.container.querySelectorAll('.track-labels')).toHaveLength(1)
    expect(view.container.querySelectorAll('.track-actions')).toHaveLength(2)
    expect(screen.getByRole('button', { name: '播放 第一首' })).toContainElement(
      view.container.querySelector('[data-cover="/covers/first.svg"]'),
    )
  })

  it.each([false, true])('列表无序号且只在播放曲目的标题前显示音柱（compact=%s）', (compact) => {
    const { container } = render(<TrackList tracks={tracks} compact={compact} />)
    expect(screen.queryByText(/^(#|01|02)$/)).not.toBeInTheDocument()
    const first = screen.getByRole('button', { name: '播放 第一首' })
    expect(first).toHaveAccessibleDescription('歌手甲 · 专辑甲 · 目录最高音质 · 标准')
    expect(first.querySelector('.cover')).toBeInTheDocument()
    const title = within(first).getByText('第一首')
    expect(title.previousElementSibling).toBeNull()
    act(() => usePlayer.setState({ track: tracks[0], loading: true, playing: false }))
    expect(title.previousElementSibling).toHaveClass('spin')
    act(() => usePlayer.setState({ loading: false, playing: true }))
    expect(first).toHaveAttribute('aria-current', 'true')
    expect(title.previousElementSibling).toHaveClass('track-equalizer')
    expect(title.previousElementSibling).toHaveAttribute('aria-hidden', 'true')
    expect(container.querySelectorAll('.track-equalizer .bar')).toHaveLength(3)
    act(() => usePlayer.setState({ track: tracks[1] }))
    expect(title.previousElementSibling).toBeNull()
    expect(screen.getByText('第二首').previousElementSibling).toHaveClass('track-equalizer')
    act(() => usePlayer.setState({ playing: false }))
    expect(container.querySelector('.track-equalizer')).toBeNull()
  })

  it('歌手名前使用安卓紧凑音质，缺少音质的歌曲不显示徽标', () => {
    const { container } = render(
      <TrackList
        tracks={[
          { ...tracks[0], catalogQualities: ['flac', 'flac24bit'], qualities: ['128k', 'master'] },
          { ...tracks[1], qualities: ['128k', 'master'] },
        ]}
      />,
    )
    const rows = container.querySelectorAll('.track-row')
    const subtitle = rows[0].querySelector('.track-main .track-title + small')
    const badge = subtitle?.querySelector('.quality-badge')
    expect(badge).toHaveTextContent('HR')
    expect(
      rows[0].querySelector(
        '.track-main [data-tooltip], .track-main[data-tooltip], .track-album[data-tooltip]',
      ),
    ).toBeNull()
    expect(badge?.nextElementSibling).toHaveClass('track-artist-name')
    expect(badge?.nextElementSibling).toHaveTextContent('歌手甲')
    expect(rows[0].querySelectorAll('.quality-badge')).toHaveLength(1)
    expect(rows[0].querySelector('.track-album')).toHaveTextContent(/^专辑甲$/)
    expect(container.querySelector('.track-labels > span:nth-child(2)')).toHaveTextContent(/^专辑$/)
    expect(rows[1].querySelector('.quality-badge')).toBeNull()
    expect(screen.getByRole('button', { name: '播放 第一首' })).toHaveAccessibleDescription(/Hi-Res · 24-bit/)
  })

  it('母带使用 MASTER 徽标，保留中文音质说明', () => {
    render(<TrackList tracks={[{ ...tracks[0], catalogQualities: ['master', 'flac'], qualities: [] }]} />)
    const badge = screen.getByText('MASTER')
    expect(badge).toHaveAttribute('data-quality', 'MASTER')
    expect(badge).not.toHaveAttribute('data-tooltip')
    expect(screen.getByRole('button', { name: '播放 第一首' })).toHaveAccessibleDescription(
      /目录最高音质 · 母带/,
    )
  })

  it('异步命中后显示本地标识和实测音质，保留歌曲行与在线平台', () => {
    const songs = tracks.map((track, i) => ({
      ...track,
      providerId: 'tx',
      id: 'tx:' + (i + 1),
      catalogQualities: ['master'],
    }))
    const play = vi.spyOn(player, 'play').mockResolvedValue(undefined)
    const renderList = () => <TrackList tracks={songs} showPlatform />
    const view = render(renderList())
    const first = screen.getByRole('button', { name: '播放 第一首' })
    expect(mocks.useLocalMatches).toHaveBeenCalledExactlyOnceWith(songs)
    expect(within(first).getByText('MASTER')).toBeInTheDocument()

    mocks.useLocalMatches.mockReturnValue(
      new Map([
        [songs[0].id, { id: 'local:' + '1'.repeat(64), audioSpec: { codec: 'FLAC', bitDepth: 16 } }],
        [songs[1].id, { id: 'local:' + '2'.repeat(64) }],
      ]),
    )
    view.rerender(renderList())
    const second = screen.getByRole('button', { name: '播放 第二首' })
    expect(screen.getByRole('button', { name: '播放 第一首' })).toBe(first)
    expect(within(first).getByText('本地')).toBeInTheDocument()
    expect(within(first).getByText('QQ音乐')).toBeInTheDocument()
    expect(within(first).getByText('SQ')).toBeInTheDocument()
    expect(first).toHaveAccessibleDescription(/匹配本地歌曲 · 本地音质 · 无损 · FLAC/)
    expect(within(second).getByText('本地')).toBeInTheDocument()
    expect(second.querySelector('.quality-badge')).toBeNull()
    expect(second).toHaveAccessibleDescription('歌手乙 · 专辑乙 · 匹配本地歌曲')
    expect(screen.queryByText('MASTER')).not.toBeInTheDocument()
    fireEvent.click(first)
    expect(play).toHaveBeenCalledWith(songs[0], songs)
  })

  it('播放器无关状态不重渲染歌曲行，切歌时只更新新旧当前行', () => {
    render(<TrackList tracks={tracks} />)
    mocks.coverRender.mockClear()

    act(() => usePlayer.setState({ position: 30, volume: 0.5 }))
    expect(mocks.coverRender).not.toHaveBeenCalled()

    act(() => usePlayer.setState({ track: tracks[0], playing: true, loading: false }))
    expect(mocks.coverRender.mock.calls).toEqual([['/covers/first.svg']])
    expect(screen.getByRole('button', { name: '暂停 第一首' })).toBeVisible()
    expect(screen.getByRole('button', { name: '播放 第二首' })).toBeVisible()

    mocks.coverRender.mockClear()
    act(() => usePlayer.setState({ track: tracks[1], playing: true }))
    expect(mocks.coverRender.mock.calls).toEqual([['/covers/first.svg'], ['/covers/second.svg']])
    expect(screen.getByRole('button', { name: '播放 第一首' })).toBeVisible()
    expect(screen.getByRole('button', { name: '暂停 第二首' })).toBeVisible()
  })

  it('保持播放、收藏、队列和更多操作行为', async () => {
    const play = vi.spyOn(player, 'play').mockImplementation(() => Promise.resolve())
    const toggle = vi.spyOn(player, 'toggle').mockImplementation(() => {})
    render(<TrackList tracks={tracks} />)

    fireEvent.click(screen.getByRole('button', { name: '播放 第一首' }))
    expect(play).toHaveBeenCalledWith(tracks[0], tracks)

    act(() => usePlayer.setState({ track: tracks[0], playing: true }))
    fireEvent.click(screen.getByRole('button', { name: '暂停 第一首' }))
    expect(toggle).toHaveBeenCalledOnce()

    fireEvent.click(screen.getByRole('button', { name: '取消收藏 第一首' }))
    await waitFor(() =>
      expect(mocks.send).toHaveBeenCalledWith(
        '/library/favorites/tracks/demo%3Afirst',
        'DELETE',
        undefined,
        expect.any(AbortSignal),
      ),
    )
    expect(mocks.invalidate).toHaveBeenCalledWith('/library/favorites/tracks')

    expect(screen.getByRole('button', { name: '将 第二首 添加到歌单' }).querySelector('svg')).toHaveClass(
      'lucide-list-plus',
    )
    expect(screen.getByRole('button', { name: '将 第二首 加入队列' }).querySelector('svg')).toHaveClass(
      'lucide-list-music',
    )
    fireEvent.click(screen.getByRole('button', { name: '将 第二首 加入队列' }))
    expect(usePlayer.getState().queue).toEqual([tracks[1]])

    fireEvent.click(screen.getByRole('button', { name: '更多操作 第一首' }))
    const dialog = screen.getByRole('dialog', { name: '歌曲操作' })
    expect(dialog).toHaveClass('track-action-dialog')
    expect(within(dialog).getByRole('button', { name: '下载 第一首' })).toHaveTextContent(/^下载$/)
    fireEvent.click(within(dialog).getByRole('button', { name: '将 第一首 添加到歌单' }))
    expect(useUI.getState().playlistTracks).toEqual([tracks[0]])
    expect(screen.queryByRole('dialog', { name: '歌曲操作' })).not.toBeInTheDocument()
  })

  it('操作提示不含冗长歌名，更多菜单支持直接收藏和取消收藏', async () => {
    render(<TrackList tracks={tracks} />)
    for (const [name, hint] of [
      ['将 第一首 添加到歌单', '添加到歌单'],
      ['将 第一首 加入队列', '加入播放队列'],
      ['下载 第一首', '下载'],
      ['取消收藏 第一首', '取消收藏'],
      ['更多操作 第一首', '更多操作'],
    ]) {
      const button = screen.getByRole('button', { name })
      expect(button).toHaveAttribute('data-tooltip', hint)
      expect(button).not.toHaveAttribute('title')
    }
    fireEvent.click(screen.getByRole('button', { name: '更多操作 第二首' }))
    const dialog = within(screen.getByRole('dialog', { name: '歌曲操作' }))
    const favorite = dialog.getByRole('button', { name: '收藏 第二首' })
    expect(favorite).toHaveTextContent('收藏')
    expect(favorite).toHaveAttribute('aria-pressed', 'false')
    fireEvent.click(favorite)
    await waitFor(() => expect(mocks.send).toHaveBeenCalledOnce())
    fireEvent.click(dialog.getByRole('button', { name: '关闭' }))
    fireEvent.click(screen.getByRole('button', { name: '更多操作 第一首' }))
    const remove = within(screen.getByRole('dialog')).getByRole('button', { name: '取消收藏 第一首' })
    expect(remove).toHaveTextContent('取消收藏')
    expect(remove).toHaveAttribute('aria-pressed', 'true')
  })

  it('小屏歌曲操作使用抽屉，Esc 关闭后焦点回到原歌曲按钮', () => {
    vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: true }))
    render(<TrackList tracks={tracks} />)
    const opener = screen.getByRole('button', { name: '更多操作 第一首' })
    opener.focus()
    fireEvent.click(opener)
    const dialog = screen.getByRole('dialog', { name: '歌曲操作' })
    expect(dialog).toHaveAttribute('data-sheet')
    const close = within(dialog).getByRole('button', { name: '关闭' })
    close.focus()
    fireEvent(dialog, new Event('cancel', { cancelable: true }))
    expect(screen.queryByRole('dialog', { name: '歌曲操作' })).toBeNull()
    expect(opener).toHaveFocus()
  })

  it('大屏歌曲操作与小屏的章节操作仍使用普通弹窗', () => {
    const media = Object.assign(new EventTarget(), { matches: false })
    vi.stubGlobal('matchMedia', () => media)
    const onClose = vi.fn()
    const view = render(
      <TrackActionDialog track={tracks[0]} onClose={onClose} liked={false} loading={false} />,
    )
    const song = screen.getByRole('dialog', { name: '歌曲操作' })
    expect(song).not.toHaveAttribute('data-sheet')
    act(() => {
      media.matches = true
      media.dispatchEvent(new Event('change'))
    })
    expect(song).toHaveAttribute('data-sheet')
    view.rerender(
      <TrackActionDialog
        track={tracks[0]}
        title="章节操作"
        onClose={onClose}
        liked={false}
        loading={false}
      />,
    )
    expect(screen.getByRole('dialog', { name: '章节操作' })).not.toHaveAttribute('data-sheet')
  })

  it('旧云端会话隐藏下载入口，其余操作不受影响', () => {
    mocks.useDownloadMode.mockReturnValue('disabled')
    render(<TrackList tracks={tracks} />)

    expect(screen.queryByRole('button', { name: '下载 第一首' })).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: '将 第一首 添加到歌单' })).toBeVisible()
    expect(screen.getByRole('button', { name: '将 第一首 加入队列' })).toBeVisible()
  })

  it('浏览器模式支持直接和菜单下载，曲目不可下载时保持隐藏', () => {
    mocks.useDownloadMode.mockReturnValue('browser')
    render(<TrackList tracks={tracks} />)
    expect(screen.queryByRole('button', { name: '下载 第二首' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '下载 第一首' }))
    expect(useUI.getState().downloadTracks).toEqual([tracks[0]])
    act(() => useUI.getState().openDownload(null))
    fireEvent.click(screen.getByRole('button', { name: '更多操作 第一首' }))
    const menu = within(screen.getByRole('dialog', { name: '歌曲操作' }))
    fireEvent.click(menu.getByRole('button', { name: '下载 第一首' }))
    expect(useUI.getState().downloadTracks).toEqual([tracks[0]])
    expect(screen.queryByRole('dialog', { name: '歌曲操作' })).toBeNull()
  })

  it('自定义 actions 保持 DOM 契约且不启用收藏请求', () => {
    const actions = vi.fn((track: Track) => <button type="button">移除 {track.title}</button>)
    const view = render(<TrackList tracks={tracks} compact actions={actions} />)

    expect(mocks.useAPI).toHaveBeenCalledOnce()
    expect(mocks.useAPI).toHaveBeenCalledWith('/library/favorites/tracks', false)
    expect(view.container.querySelector('.track-list')).toHaveClass('compact')
    expect(view.container.querySelector('.track-labels')).toBeNull()
    expect(view.container.querySelectorAll('.track-actions.custom-actions')).toHaveLength(2)
    expect(screen.queryByRole('button', { name: '收藏 第一首' })).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: '移除 第一首' })).toBeVisible()
    expect(actions).toHaveBeenCalledTimes(2)
  })
})
it('列表封面可以完全不加载，按设置预览双段和图标徽标', () => {
  setPreference('showCovers', false)
  setPreference('badge', 'split')
  try {
    const view = render(<TrackList tracks={[{ ...tracks[0], catalogQualities: ['flac24bit'] }]} />)
    expect(mocks.coverRender).not.toHaveBeenCalled()
    expect(view.container.querySelector('.quality-badge')).toHaveTextContent('HR24-bit')
    act(() => {
      setPreference('badge', 'icon-label')
      setPreference('showCovers', true)
    })
    expect(view.container.querySelector('.quality-badge svg')).not.toBeNull()
    expect(view.container.querySelector('.track-art .cover')).not.toBeNull()
  } finally {
    act(() => {
      setPreference('showCovers', true)
      setPreference('badge', 'compact')
    })
  }
})
