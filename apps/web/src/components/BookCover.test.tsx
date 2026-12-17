import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { useAPI } from '../lib/api'
import { bookHomePath } from '../lib/book-artwork'
import type { BookHome } from '../lib/types'
import { BookCover } from './BookCover'

const id = 'kw:book_album_14593455'
const alternative = 'https://img1.kuwo.cn/star/albumcover/180/1/40/3737698857.jpg'
const restore = new QueryClient({ defaultOptions: { queries: { gcTime: 0, retry: false } } })
const homeKey = [bookHomePath]
const homePath = '/api/v1' + bookHomePath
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
              id,
              providerId: 'kw',
              category: '有声专辑',
              title: '听书',
              description: '',
              coverUrl: alternative,
              trackCount: 20,
            },
          ],
        },
      ],
    },
  ],
  ranks: [],
}

function HomeReader() {
  const { data } = useAPI<BookHome>(bookHomePath)
  return <p>{data?.channels[0]?.title}</p>
}

afterEach(() => {
  cleanup()
  restore.clear()
  vi.unstubAllGlobals()
})

describe('听书缺图恢复', () => {
  it('没有首页缓存时，两个缺图卡片和首页只发一次同 key 请求并保持封面尺寸', async () => {
    const fetcher = vi.fn(async () => Response.json(home))
    vi.stubGlobal('fetch', fetcher)

    render(
      <QueryClientProvider client={restore}>
        <BookCover albumId={id} title="推荐卡" />
        <BookCover albumId={id} title="榜单卡" />
        <HomeReader />
      </QueryClientProvider>,
    )
    const recommendation = screen.getByRole('img', { name: '推荐卡' })
    expect(recommendation).toHaveAttribute('src', '/covers/placeholder.svg')

    await waitFor(() => {
      expect(recommendation).toHaveAttribute('src', alternative)
      expect(screen.getByRole('img', { name: '榜单卡' })).toHaveAttribute('src', alternative)
      expect(screen.getByText('小说')).toBeInTheDocument()
    })
    expect(recommendation).toHaveAttribute('width', '400')
    expect(recommendation).toHaveAttribute('height', '400')
    expect(fetcher).toHaveBeenCalledExactlyOnceWith(homePath, expect.anything())
    expect(restore.getQueryData(homeKey)).toEqual(home)
  })

  it('仅在直连和图片代理都失败后使用缓存封面，旧缓存也不会为补图刷新', async () => {
    const broken = 'https://img1.kuwo.cn/404.jpg'
    const fetcher = vi.fn()
    vi.stubGlobal('fetch', fetcher)
    restore.setQueryData(homeKey, home, { updatedAt: 1 })
    const view = render(
      <QueryClientProvider client={restore}>
        <BookCover albumId={id} src={broken} title="听书" />
      </QueryClientProvider>,
    )
    const image = screen.getByRole('img', { name: '听书' })
    expect(image).toHaveAttribute('src', broken)
    fireEvent.error(image)
    expect(image).toHaveAttribute('src', '/api/v1/covers?url=' + encodeURIComponent(broken))
    expect(fetcher).not.toHaveBeenCalled()
    fireEvent.error(image)
    await waitFor(() => expect(image).toHaveAttribute('src', alternative))

    view.rerender(
      <QueryClientProvider client={restore}>
        <BookCover albumId="kw:book_album_1" title="听书" />
      </QueryClientProvider>,
    )
    expect(image).toHaveAttribute('src', '/covers/placeholder.svg')
    expect(fetcher).not.toHaveBeenCalled()
  })

  it('首页没有缓存时独立书架能补图，限流失败后别的缺图卡片不会继续发请求', async () => {
    const fetcher = vi.fn(async () => Response.json(home))
    vi.stubGlobal('fetch', fetcher)
    const view = render(
      <QueryClientProvider client={restore}>
        <BookCover albumId={id} title="书架卡" />
      </QueryClientProvider>,
    )
    await waitFor(() =>
      expect(screen.getByRole('img', { name: '书架卡' })).toHaveAttribute('src', alternative),
    )
    expect(fetcher).toHaveBeenCalledExactlyOnceWith(homePath, expect.anything())
    view.unmount()
    restore.clear()
    fetcher.mockClear()
    fetcher.mockResolvedValue(
      Response.json(
        { error: { code: 'catalog_rate_limited', message: '目录请求频率受限' } },
        { status: 429 },
      ),
    )
    const limited = render(
      <QueryClientProvider client={restore}>
        <BookCover albumId={id} title="限流卡" />
      </QueryClientProvider>,
    )
    await waitFor(() => expect(restore.getQueryState(homeKey)?.status).toBe('error'))
    limited.rerender(
      <QueryClientProvider client={restore}>
        <BookCover albumId={id} title="限流卡" />
        <BookCover albumId="kw:book_album_2" title="另一张缺图卡" />
      </QueryClientProvider>,
    )
    expect(screen.getByRole('img', { name: '另一张缺图卡' })).toHaveAttribute(
      'src',
      '/covers/placeholder.svg',
    )
    expect(fetcher).toHaveBeenCalledExactlyOnceWith(homePath, expect.anything())
  })

  it('旧 81 端口封面直接使用标准 HTTPS，跳过目录请求', () => {
    const fetcher = vi.fn()
    vi.stubGlobal('fetch', fetcher)
    render(
      <QueryClientProvider client={restore}>
        <BookCover
          albumId={id}
          src="http://img1.kwcdn.kuwo.cn:81/star/albumcover/180/1/40/3737698857.jpg"
          title="听书"
        />
      </QueryClientProvider>,
    )
    expect(screen.getByRole('img', { name: '听书' })).toHaveAttribute('src', alternative)
    expect(fetcher).not.toHaveBeenCalled()
  })
})
