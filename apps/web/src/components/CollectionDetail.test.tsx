import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { MemoryRouter } from 'react-router'
import { QueryClientProvider } from '@tanstack/react-query'
import { queryClient } from '../lib/api'
import type { Track } from '../lib/types'
import { player, usePlayer } from '../stores/player'
import { useUI } from '../stores/ui'
import { DetailList, DetailHeader } from './CollectionDetail'
import { TrackList } from './TrackList'
import { episodeNumber } from './EpisodePicker'

const tracks: Track[] = ['星辰', '山海', '花园'].map((title, i) => ({
  title,
  artist: '歌手' + i,
  id: 'demo:' + i,
  providerId: 'demo',
  album: '清晨',
  duration: 90,
  qualities: [],
  canDownload: true,
  coverUrl: '',
}))
const collection = {
  id: 'demo:chart',
  title: '热歌榜',
  providerId: 'demo',
  coverUrl: '',
  trackCount: 3,
  category: '榜单',
  description: '',
}
function show(children: React.ReactNode) {
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter>{children}</MemoryRouter>
    </QueryClientProvider>,
  )
}
const click = (name: string, shiftKey = false) =>
  fireEvent.click(screen.getByRole('button', { name }), { shiftKey })
beforeEach(() => {
  queryClient.setQueryData(['/library/favorites/tracks'], [])
  queryClient.setQueryData(['/providers'], [])
  vi.spyOn(player, 'playCollection').mockResolvedValue()
})
afterEach(() => {
  cleanup()
  queryClient.clear()
  useUI.setState(useUI.getInitialState())
  usePlayer.setState(usePlayer.getInitialState())
  vi.restoreAllMocks()
})
it('筛选不改变榜单原排名，点歌保留完整榜单', () => {
  const { container } = show(<DetailList id={collection.id} kind="榜单" tracks={tracks} />)
  fireEvent.change(screen.getByRole('searchbox'), { target: { value: '歌手1' } })
  expect(container.querySelector('.detail-index')).toHaveTextContent('2')
  click('播放 山海')
  expect(player.playCollection).toHaveBeenCalledWith(collection.id, tracks, tracks[1])
})
it('大歌单按页渲染，末页歌曲可搜索，播放与跨页多选使用完整歌单', () => {
  const all = Array.from({ length: 10_000 }, (_, i) => ({
    ...tracks[0]!,
    id: 'demo:song-' + (i + 1),
    title: '曲目 ' + (i + 1),
  }))
  const { container } = show(<DetailList id="local:large" kind="歌单" tracks={all} paginate />)
  const rows = () => container.querySelectorAll('.track-row')
  expect(rows()).toHaveLength(100)
  click('下一页')
  expect(rows()[0]).toHaveTextContent('曲目 101')
  fireEvent.change(screen.getByRole('combobox', { name: '跳转页码' }), { target: { value: '99' } })
  click('播放 曲目 10000')
  expect(player.playCollection).toHaveBeenLastCalledWith('local:large', all, all.at(-1))
  fireEvent.change(screen.getByRole('searchbox', { name: '筛选歌曲' }), { target: { value: '曲目 10000' } })
  expect(rows()).toHaveLength(1)
  click('播放 曲目 10000')
  expect(player.playCollection).toHaveBeenLastCalledWith('local:large', all, all.at(-1))
  fireEvent.change(screen.getByRole('searchbox', { name: '筛选歌曲' }), { target: { value: '' } })
  click('多选')
  click('选择 曲目 99')
  click('下一页')
  click('选择 曲目 102', true)
  expect(screen.getByRole('status')).toHaveTextContent('已选 4')
  click('添加到歌单')
  expect(useUI.getState().playlistTracks).toEqual(all.slice(98, 102))
  act(() => {
    queryClient.setQueryData(['/auth/session'], { deployMode: 'cloud', downloadMode: 'browser' })
  })
  click('多选')
  click('全选')
  click('下载所选')
  expect(screen.getByRole('status')).toHaveTextContent('已选 10000')
  expect(useUI.getState().downloadTracks).toBeNull()
  expect(useUI.getState().toast?.message).toMatch('500 首')
})
it('按目录顺序范围多选，取消勾选后添加到歌单，行操作不会触发播放', () => {
  show(<DetailList id={collection.id} kind="歌单" tracks={tracks} />)
  click('多选')
  click('选择 花园')
  click('选择 星辰', true)
  expect(screen.getByRole('status')).toHaveTextContent('已选 3')
  click('选择 山海')
  click('添加到歌单')
  expect(useUI.getState().playlistTracks).toEqual([tracks[0], tracks[2]])
  expect(player.playCollection).not.toHaveBeenCalled()
  click('多选')
  click('全选')
  click('下载所选')
  expect(useUI.getState().downloadTracks).toEqual(tracks)
  click('多选')
  fireEvent.keyDown(document, { key: 'Escape' })
  expect(screen.getByRole('button', { name: '多选' })).toBeEnabled()
})
it('浏览器方式可批量下载，沿用选中曲目的目录顺序', () => {
  queryClient.setQueryData(['/auth/session'], { deployMode: 'cloud', downloadMode: 'browser' })
  show(<DetailList id={collection.id} kind="歌单" tracks={tracks} />)
  click('多选')
  click('选择 花园')
  click('选择 星辰')
  click('下载所选')
  expect(useUI.getState().downloadTracks).toEqual([tracks[0], tracks[2]])
})

it('混合收藏的本地附件可直接下载，线上曲目继续打开下载选项', () => {
  const local = { ...tracks[0]!, id: 'local:' + '1'.repeat(64), title: '本地录音', providerId: 'local' }
  const tap = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
    this: HTMLAnchorElement,
  ) {
    expect(this.href).toContain('/api/v1/local-music/' + encodeURIComponent(local.id) + '/audio?download=1')
  })
  show(<DetailList kind="收藏" tracks={[local, tracks[1]!]} />)
  click('多选')
  click('全选')
  click('下载所选')
  expect(tap).toHaveBeenCalledOnce()
  expect(useUI.getState().downloadTracks).toEqual([tracks[1]])
})

it('收藏中本地下载超过服务器批量上限时保留勾选，允许缩减范围', () => {
  const many = Array.from({ length: 101 }, (_, i) => ({
    ...tracks[0]!,
    id: 'local:' + i.toString(16).padStart(64, '0'),
    providerId: 'local',
  }))
  show(<DetailList kind="收藏" tracks={many} />)
  click('多选')
  click('全选')
  click('下载所选')
  expect(screen.getByRole('status')).toHaveTextContent('已选 101')
})

it('本集合的暂停与继续不重建队列', () => {
  const play = vi.fn()
  const toggle = vi.spyOn(player, 'toggle').mockImplementation(() => {})
  show(
    <DetailHeader
      item={collection}
      kind="榜单"
      back="/"
      label="返回榜单"
      count="3 首"
      refresh={() => {}}
      refreshing={false}
      disabled={false}
      play={play}
    />,
  )
  click('播放全部')
  act(() =>
    usePlayer.setState({
      collectionId: collection.id,
      track: tracks[0],
      trackIds: [tracks[0]!.id],
      playing: true,
    }),
  )
  click('暂停播放')
  act(() => usePlayer.setState({ playing: false }))
  click('继续播放')
  expect(play).toHaveBeenCalledTimes(1)
  expect(toggle).toHaveBeenCalledTimes(2)
})
it('搜索点播以单曲方式进入已有队列', () => {
  const play = vi.spyOn(player, 'play').mockResolvedValue()
  show(<TrackList tracks={tracks} single />)
  click('播放 花园')
  expect(play).toHaveBeenCalledWith(tracks[2])
})
it.each([
  ['【第一季】001 开篇', undefined],
  ['片头曲 2', undefined],
  ['第０１２集', 12],
  ['第两百三十六章', 236],
  ['第〇三回', 3],
  ['012 · 雨夜', 12],
] as const)('识别标题中的真实集号 %s', (title, expected) => {
  expect(episodeNumber(title)).toBe(expected)
})

it.each(['听书', '歌单'] as const)('详情行可直接指定下一首或下一集 · %s', (kind) => {
  const next = vi.spyOn(player, 'enqueueNext').mockReturnValue(true)
  show(<DetailList id={collection.id} kind={kind} tracks={tracks} />)
  click((kind === '听书' ? '下一集播放' : '下一首播放') + ' 山海')
  expect(next).toHaveBeenCalledWith(tracks[1])
  expect(player.playCollection).not.toHaveBeenCalled()
})
