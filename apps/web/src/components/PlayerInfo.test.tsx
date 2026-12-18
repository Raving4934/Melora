import { QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { idPath, queryClient } from '../lib/api'
import type { Track } from '../lib/types'
import { usePlayer } from '../stores/player'
import { PlayerInfo } from './PlayerInfo'

const track: Track = {
  id: 'tx:321',
  providerId: 'tx',
  title: '潮汐之后',
  artist: '青禾',
  album: '追浪',
  coverUrl: '/covers/coast.svg',
  duration: 200,
  catalogQualities: ['master'],
  qualities: ['master', 'flac24bit'],
  canDownload: false,
}
const artistPath = (artist: string) =>
  '/search?q=' + encodeURIComponent(artist) + '&type=artist&source=tx&page=1'

function playerInfo(trackInput = track, immersive = false) {
  return (
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>
        <PlayerInfo track={trackInput} immersive={immersive} lyricSource="测试歌词" />
      </MemoryRouter>
    </QueryClientProvider>
  )
}

beforeEach(() => {
  queryClient.clear()
  usePlayer.setState({ ...usePlayer.getInitialState(), track })
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => Response.json({ artists: [] })),
  )
})

afterEach(() => {
  cleanup()
  queryClient.clear()
  usePlayer.setState(usePlayer.getInitialState())
  vi.unstubAllGlobals()
})

it('专辑和创作者各显示一次，音质与换源取当前播放结果', () => {
  usePlayer.setState({
    sourceId: 'lx-source',
    resolvedTrack: { ...track, providerId: 'kw' },
    resolvedQuality: 'flac24bit',
    requestedQuality: 'master',
    autoSwitchSource: true,
  })
  queryClient.setQueryData(['/sources'], { items: [{ id: 'lx-source', name: '测试音源' }] })
  queryClient.setQueryData([artistPath(track.artist)], {
    artists: [{ id: 'tx:artist_1', name: track.artist, coverUrl: '/covers/artist.svg' }],
  })
  render(playerInfo())

  const audio = within(screen.getByRole('region', { name: '音频信息' }))
  expect(screen.getAllByText(track.artist)).toHaveLength(1)
  expect(screen.getAllByText(track.album)).toHaveLength(1)
  expect(audio.getByText('歌曲来源')).not.toHaveClass('sr-only')
  expect(audio.getByText('播放音质')).not.toHaveClass('sr-only')
  expect(audio.getByText('QQ音乐')).toBeInTheDocument()
  expect(audio.getByText('HI-RES')).toBeInTheDocument()
  expect(audio.getByText('播放音质').nextElementSibling).toHaveTextContent('24bit')
  expect(audio.getByText('播放源').nextElementSibling).toHaveTextContent(
    '测试音源 · 酷我音乐 · 已启用自动换源',
  )
  expect(audio.getByText('测试歌词')).toBeInTheDocument()
  expect(audio.queryByText(/kHz|母带/)).toBeNull()

  const album = within(screen.getByRole('region', { name: '出自专辑' }))
  expect(album.getByRole('link', { name: track.album })).toHaveAttribute(
    'href',
    '/search?q=' + encodeURIComponent(track.album) + '&type=album&source=tx',
  )
  const artist = within(screen.getByRole('region', { name: '参与创作的艺术家' }))
  expect(artist.getByText('主创艺术家')).toBeInTheDocument()
  expect(artist.getByRole('link', { name: track.artist })).toHaveAttribute(
    'href',
    '/search?q=' + encodeURIComponent(track.artist) + '&type=artist&source=tx',
  )
  const avatar = artist.getByRole('link').querySelector('img')
  expect(avatar).toHaveAttribute('src', '/covers/artist.svg')
  fireEvent.error(avatar!)
  expect(artist.getByRole('link').querySelector('.player-info-avatar svg')).toBeInTheDocument()
  expect(screen.queryByRole('button', { name: '添加到歌单' })).toBeNull()
})

it('只有请求档位时维持未知音质，加载期间隐藏旧播放结果', () => {
  usePlayer.setState({ loading: true, resolvedQuality: 'master' })
  queryClient.setQueryData([artistPath(track.artist)], { artists: [] })
  render(playerInfo())
  const audio = within(screen.getByRole('region', { name: '音频信息' }))
  expect(audio.getByText('播放音质').nextElementSibling).toHaveTextContent('正在解析…')
  expect(audio.queryByText('MASTER')).toBeNull()
  act(() => usePlayer.setState({ loading: false, resolvedQuality: null, requestedQuality: 'master' }))
  expect(audio.getByText('播放音质').nextElementSibling).toHaveTextContent('暂未识别音质')
  expect(audio.queryByText('MASTER')).toBeNull()
})

it.each([false, true])('本地命中显示实际播放源并沿用在线歌曲和歌词来源（沉浸=%s）', (immersive) => {
  queryClient.setQueryData([artistPath(track.artist)], { artists: [] })
  queryClient.setQueryData(['/sources'], { items: [{ id: 'online', name: '测试音源' }] })
  usePlayer.setState({
    localPlaybackId: 'local:' + '1'.repeat(64),
    audioSpec: { codec: 'FLAC', bitDepth: 24, sampleRate: 96000 },
    resolvedQuality: 'flac24bit',
    autoSwitchSource: true,
  })
  render(playerInfo(track, immersive))
  expect(screen.getByText(immersive ? '音乐平台' : '歌曲来源').nextElementSibling).toHaveTextContent('QQ音乐')
  expect(screen.getByText('播放源').nextElementSibling).toHaveTextContent(/^本地音乐$/)
  expect(screen.getByText('歌词来源').nextElementSibling).toHaveTextContent(/^测试歌词$/)
  expect(screen.getByText('24-bit · 96 kHz · FLAC')).toBeInTheDocument()
  expect(screen.queryByText(/已启用自动换源/)).not.toBeInTheDocument()

  act(() => usePlayer.setState({ localPlaybackId: null, sourceId: 'online' }))
  expect(screen.getByText('播放源').nextElementSibling).toHaveTextContent('测试音源 · 已启用自动换源')
})

it('歌手变化或存在同名歧义时使用占位头像', () => {
  queryClient.setQueryData([artistPath(track.artist)], {
    artists: [{ id: 'tx:artist_1', name: track.artist, coverUrl: '/covers/artist.svg' }],
  })
  const next = { ...track, artist: '岑木' }
  queryClient.setQueryData([artistPath(next.artist)], {
    artists: [
      { id: 'tx:artist_2', name: next.artist, coverUrl: '/covers/possibly-the-artist.svg' },
      { id: 'tx:artist_3', name: next.artist, coverUrl: '/covers/different-artist.svg' },
    ],
  })
  const view = render(playerInfo())
  view.rerender(playerInfo(next))
  const portrait = screen.getByRole('link', { name: next.artist }).querySelector('.player-info-avatar')
  expect(portrait?.querySelector('img')).toBeNull()
  expect(portrait?.querySelector('svg')).toBeInTheDocument()
})

it('沉浸模式展示唱片内页，不为未展示的头像发起搜索', () => {
  usePlayer.setState({ resolvedQuality: '320k' })
  render(playerInfo(track, true))

  expect(screen.getByRole('heading', { name: track.title })).toBeInTheDocument()
  expect(screen.getByText('唱片内页')).toBeInTheDocument()
  expect(screen.getByText('实际音质').nextElementSibling).toHaveTextContent('HQ')
  expect(screen.getByText('音乐平台').nextElementSibling).toHaveTextContent('QQ音乐')
  expect(screen.getByRole('link', { name: track.album })).toBeInTheDocument()
  expect(screen.getByRole('link', { name: track.artist })).toBeInTheDocument()
  expect(fetch).not.toHaveBeenCalled()
})

it('有声书打开实际章节目录并按有声书搜索演播者', () => {
  const book = { ...track, providerId: 'kw', bookAlbumId: '289', album: '远舟' }
  render(playerInfo(book))
  expect(screen.getByText('听书平台')).toBeInTheDocument()
  expect(screen.getByText('字幕来源')).toBeInTheDocument()
  expect(screen.getByRole('link', { name: book.album })).toHaveAttribute(
    'href',
    '/audiobooks/albums/' + idPath('kw:book_album_289'),
  )
  expect(screen.getByRole('link', { name: book.artist })).toHaveAttribute(
    'href',
    '/search?q=' + encodeURIComponent(book.artist) + '&type=book&source=kw',
  )
  expect(fetch).not.toHaveBeenCalled()
})

it('实际位深、采样率和编码同时用于普通和沉浸信息', () => {
  usePlayer.setState({
    audioSpec: { codec: 'FLAC', sampleRate: 96000, bitDepth: 24 },
    resolvedQuality: 'flac24bit',
    loading: false,
  })
  const view = render(playerInfo())
  expect(screen.getByText('24-bit · 96 kHz · FLAC')).toBeInTheDocument()
  view.rerender(playerInfo(track, true))
  expect(screen.getByText('24-bit · 96 kHz · FLAC')).toBeInTheDocument()
})

it('缺少专辑和歌手时不提供空链接，音质解析期间不泄漏上一曲的换源状态', () => {
  usePlayer.setState({ sourceId: 'old', autoSwitchSource: true, loading: true })
  queryClient.setQueryData(['/sources'], { items: [{ id: 'old', name: '上一曲音源' }] })
  render(playerInfo({ ...track, artist: '', album: '' }))
  expect(screen.queryByRole('link')).toBeNull()
  expect(screen.getByText('未知专辑')).toBeVisible()
  expect(screen.getByText('未知艺术家')).toBeVisible()
  expect(screen.queryByText(/上一曲音源|已启用自动换源/)).toBeNull()
})

it('本地专辑和主创分别打开对应聚合检索且不自动联网', () => {
  const file = {
    ...track,
    id: 'local:' + 'f'.repeat(64),
    providerId: 'local',
    artist: '歌手 & 甲',
    album: '专辑 #1',
    year: 2022,
  }
  render(playerInfo(file))
  expect(screen.getByRole('link', { name: file.album })).toHaveAttribute(
    'href',
    '/search?q=' + encodeURIComponent(file.album) + '&type=album&source=all',
  )
  expect(screen.getByRole('link', { name: file.artist })).toHaveAttribute(
    'href',
    '/search?q=' + encodeURIComponent(file.artist) + '&type=artist&source=all',
  )
  expect(screen.getByText('2022')).toBeVisible()
  expect(fetch).not.toHaveBeenCalled()
})
