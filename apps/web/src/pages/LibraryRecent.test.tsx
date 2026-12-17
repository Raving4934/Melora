import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { MemoryRouter } from 'react-router'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { HistoryEntry } from '../lib/types'
import { player } from '../stores/player'
import { groupHistory } from '../lib/library-groups'
import { LibraryRecent } from './LibraryRecent'

function entry(title: string, kind: HistoryEntry['kind'] = 'track', contextId?: string): HistoryEntry {
  return {
    kind,
    contextId,
    track: {
      id: 'demo:' + title,
      providerId: 'demo',
      title,
      artist: '演示歌手',
      album: kind === 'audiobook' ? '夜航故事' : '',
      duration: 120,
      coverUrl: '',
      qualities: [],
      canDownload: false,
    },
    playedAt: 1,
    playCount: 1,
    completedCount: 0,
    skipCount: 0,
    listenedMs: 0,
  }
}

const newest = entry('清晨歌曲')
const fromList = entry('列表曲目', 'playlist', 'wy:playlist_1')
const bookId = 'kw:book_album_99'
const chapter = entry('第三章', 'audiobook', bookId)
const preceding = entry('第二章', 'audiobook', bookId)

function preview(entries: HistoryEntry[], pending = false) {
  return (
    <MemoryRouter>
      <LibraryRecent
        entries={entries}
        recent={groupHistory(
          entries,
          { collections: new Map([[fromList.contextId!, { title: '清晨歌单' }]]), chapters: new Map() },
          new Map(),
        )}
        pending={pending}
      />
    </MemoryRouter>
  )
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('最近播放预览', () => {
  it('封面和播放键分开操作，按来源链接，并只预览每个专辑的最新章节', () => {
    const play = vi.spyOn(player, 'play').mockResolvedValue()
    const playDirectory = vi.spyOn(player, 'playDirectory').mockResolvedValue()
    const entries = [newest, fromList, chapter, preceding]
    render(preview(entries))

    expect(screen.getAllByRole('listitem')).toHaveLength(4)
    expect(screen.getByRole('link', { name: /^播放记录/ })).toHaveAttribute('href', '/library?tab=history')
    expect(screen.queryByRole('link', { name: /清晨歌曲/ })).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: /清晨歌单/ })).toHaveAttribute(
      'href',
      '/playlists/wy%3Aplaylist_1',
    )
    expect(screen.getByRole('link', { name: /夜航故事.*第三章/ })).toHaveAttribute(
      'href',
      '/audiobooks/albums/kw%3Abook_album_99',
    )
    expect(screen.queryByText('第二章')).not.toBeInTheDocument()
    expect(play).not.toHaveBeenCalled()
    expect(playDirectory).not.toHaveBeenCalled()

    fireEvent.click(screen.getByRole('button', { name: '播放最近记录' }))
    expect(play).toHaveBeenCalledWith(
      newest.track,
      entries.map((item) => item.track),
    )
    fireEvent.click(screen.getByRole('button', { name: '播放 第三章' }))
    expect(playDirectory.mock.calls[0]?.[0]).toBe(bookId)
    expect(playDirectory.mock.calls[0]?.slice(4, 6)).toEqual([chapter.track.id, 'resume'])
  })

  it('初次加载保留卡片结构，缓存刷新不替换已有卡片', async () => {
    const view = render(preview([], true))
    expect(screen.getByRole('status')).toHaveTextContent('正在加载')
    const skeleton = view.container.querySelector('.query-skeleton')
    expect(skeleton).toHaveAttribute('aria-hidden', 'true')
    expect(skeleton?.querySelectorAll('.library-recent-card')).toHaveLength(13)
    expect(skeleton?.querySelectorAll('.library-recent-art')).toHaveLength(13)
    expect(screen.queryByRole('link')).not.toBeInTheDocument()

    view.rerender(preview([newest]))
    const link = await screen.findByRole('link', { name: /播放记录/ })
    view.rerender(preview([newest], true))
    expect(screen.getByRole('link', { name: /播放记录/ })).toBe(link)
    expect(screen.queryByRole('status')).not.toBeInTheDocument()
  })

  it('轨道有隐藏卡片时可用鼠标滑动按钮，滑到末尾后可向前翻', () => {
    const { container } = render(preview([newest, fromList, chapter]))
    const viewport = container.querySelector<HTMLDivElement>('.library-recent-viewport')!
    const scrollBy = vi.fn()
    let scrollLeft = 0
    Object.defineProperties(viewport, {
      clientWidth: { value: 300 },
      scrollWidth: { value: 560 },
      scrollLeft: { get: () => scrollLeft },
      scrollBy: { value: scrollBy },
    })

    fireEvent.scroll(viewport)
    expect(screen.queryByRole('button', { name: '向前浏览最近播放' })).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: '向后浏览最近播放' }))
    expect(scrollBy.mock.calls[0][0].left).toBeGreaterThan(0)

    scrollLeft = 260
    fireEvent.scroll(viewport)
    expect(screen.queryByRole('button', { name: '向后浏览最近播放' })).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: '向前浏览最近播放' }))
    expect(scrollBy.mock.calls[1][0].left).toBeLessThan(0)
  })
})
