import { useEffect, useRef, useState } from 'react'
import { ChevronRight, Search } from 'lucide-react'
import { loadBookEpisodes } from '../lib/book-episodes'
import { errorMessage, formatTime } from '../lib/format'
import type { BookAlbum, Track } from '../lib/types'
import { IconButton, Modal } from './UI'

// 与安卓选集一致，片头、预告占目录位置，不能用行号推断集号。
export function episodeNumber(title: string) {
  const value =
    /第\s*([0-9零〇一二三四五六七八九十百千万两]+)\s*[集章回]|^\s*(\d{1,6})(?:[集章回]|[\s.、:：_-])/.exec(
      title.normalize('NFKC'),
    )
  const raw = value?.[1] || value?.[2]
  if (!raw) return
  const digits = raw.replace(/[零〇一二三四五六七八九两]/g, (c) =>
    String(c === '两' ? 2 : c === '〇' ? 0 : '零一二三四五六七八九'.indexOf(c)),
  )
  if (/^\d+$/.test(digits)) return Number(digits)
  let number = 0,
    section = 0,
    total = 0
  for (const char of digits) {
    if (char === '万') {
      total += (section + number) * 10000
      section = number = 0
    } else if (/\d/.test(char)) number = Number(char)
    else {
      section += (number || 1) * (char === '十' ? 10 : char === '百' ? 100 : 1000)
      number = 0
    }
  }
  return total + section + number
}

type Match = { page: number; track: Track }
export function EpisodePicker({
  album,
  pages,
  descending,
  choose,
  close,
}: {
  album: BookAlbum
  pages: number
  descending: boolean
  choose: (page: number, id?: string) => void
  close: () => void
}) {
  const [query, setQuery] = useState('')
  const [results, setResults] = useState<Match[]>([])
  const [scanned, setScanned] = useState(0)
  const [partial, setPartial] = useState(false)
  const [error, setError] = useState('')
  const [pending, setPending] = useState(false)
  const [limit, setLimit] = useState(50)
  const request = useRef<AbortController>(null)
  useEffect(() => () => request.current?.abort(), [])
  function reset() {
    request.current?.abort()
    setResults([])
    setScanned(0)
    setPartial(false)
    setError('')
    setPending(false)
    setLimit(50)
  }
  async function run(fullSearch = false) {
    if (!fullSearch) reset()
    else setPartial(false)
    const text = query.trim().normalize('NFKC').toLowerCase()
    if (!text) return
    const controller = new AbortController()
    request.current = controller
    const { signal } = controller
    setPending(true)
    const number = /^\d+$/.test(text) ? Number(text) : undefined
    const found = new Map<string, Match>()
    function collect(page: BookAlbum) {
      setScanned(page.page)
      for (const track of page.tracks ?? []) {
        const matches =
          number !== undefined
            ? episodeNumber(track.title) === number
            : track.title.normalize('NFKC').toLowerCase().includes(text)
        if (matches && !found.has(track.id)) found.set(track.id, { page: page.page, track })
      }
      if (!fullSearch) setResults([...found.values()])
    }
    try {
      // 长书先核对预计页的实际标题。分卷可能重号，局部命中由用户选择，不自动跳转。
      const hint = Math.ceil((number ?? 0) / album.pageSize)
      if (!fullSearch && pages > 3 && hint >= 1 && hint <= pages) {
        await loadBookEpisodes(
          album,
          signal,
          (page) => {
            collect(page)
            return true
          },
          hint,
        )
        signal.throwIfAborted()
        if (found.size) {
          setPartial(true)
          return
        }
      }
      await loadBookEpisodes(album, signal, collect)
      signal.throwIfAborted()
      if (fullSearch) setResults([...found.values()])
      const first = found.values().next().value
      if (number !== undefined && found.size === 1 && first) choose(first.page, first.track.id)
    } catch (e) {
      if (!signal.aborted) setError(errorMessage(e))
    } finally {
      if (!signal.aborted) setPending(false)
    }
  }
  const ranges = Array.from({ length: pages }, (_, i) => (descending ? pages - i : i + 1))
  function status() {
    if (pending) return scanned ? `正在检索第 ${scanned} / ${pages} 页` : '正在检索目录'
    if (error) return error
    if (partial) return `第 ${scanned} 页找到 ${results.length} 集`
    if (!scanned) return `目录分段 · 共 ${album.total || album.tracks?.length || 0} 集`
    return results.length ? `找到 ${results.length} 集` : '未找到匹配章节'
  }
  return (
    <Modal className="detail-modal" title="选集" onClose={close}>
      <form
        className="episode-form"
        onSubmit={(e) => {
          e.preventDefault()
          void run()
        }}
      >
        <input
          aria-label="集号或章节名"
          placeholder="输入集号或章节名"
          type="search"
          value={query}
          onChange={(e) => {
            reset()
            setQuery(e.target.value)
          }}
        />
        <IconButton type="submit" label="搜索章节" disabled={pending || !query.trim()}>
          <Search size={18} />
        </IconButton>
      </form>
      <div className="episode-heading" role="status">
        {status()}
      </div>
      {!scanned && (
        <div className="episode-ranges">
          {ranges.map((page) => (
            <button
              key={page}
              aria-current={page === album.page ? 'page' : undefined}
              onClick={() => choose(page)}
            >
              {(page - 1) * album.pageSize + 1} –{' '}
              {Math.min(page * album.pageSize, album.total || album.tracks?.length || 0)}
            </button>
          ))}
        </div>
      )}
      {results.slice(0, limit).map(({ page, track }) => (
        <button className="episode-match" key={track.id} onClick={() => choose(page, track.id)}>
          <span>{track.title}</span>
          <small>{formatTime(track.duration)}</small>
          <ChevronRight size={15} />
        </button>
      ))}
      {results.length > limit && (
        <button className="detail-tool" onClick={() => setLimit(limit + 50)}>
          更多结果
        </button>
      )}
      {partial && (
        <button className="detail-tool" onClick={() => void run(true)}>
          搜索全书
        </button>
      )}
    </Modal>
  )
}
