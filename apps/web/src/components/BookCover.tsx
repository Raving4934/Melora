import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { api } from '../lib/api'
import {
  bookArtworkFromHome,
  bookHomePath,
  isBookArtworkId,
  normalizeBookArtworkURL,
} from '../lib/book-artwork'
import type { BookHome } from '../lib/types'
import { Cover, type CoverProps } from './Cover'

type BookCoverProps = Omit<CoverProps, 'onUnavailable'> & { albumId?: string | null }

export function BookCover({ albumId, src, ...props }: BookCoverProps) {
  const primary = normalizeBookArtworkURL(src)
  const [failed, setFailed] = useState<{ albumId: typeof albumId; src: string }>()
  const missing = !primary || (failed?.albumId === albumId && failed?.src === primary)
  const artworkId = missing && isBookArtworkId(albumId) ? albumId : undefined
  const { data: artwork } = useQuery({
    queryKey: [bookHomePath],
    queryFn: ({ signal }) => api<BookHome>(bookHomePath, { signal }),
    // 仅在目录还没有结果时发起共享请求，失败交给首页显式重试。
    enabled: ({ state }) => !!artworkId && state.data === undefined && state.status !== 'error',
    select: (home) => artworkId && bookArtworkFromHome(home).get(artworkId),
    retry: false,
  })

  return (
    <Cover
      {...props}
      src={missing ? (artwork === primary ? undefined : artwork) : primary}
      onUnavailable={missing ? undefined : () => setFailed({ albumId, src: primary })}
    />
  )
}
