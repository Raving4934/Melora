import { useQuery } from '@tanstack/react-query'
import { setPreference } from '../lib/preferences'
import { useEffect, useMemo, useRef, useState, type FormEvent } from 'react'
import { ArrowLeft, ChevronRight, LoaderCircle, RefreshCw, Search, X } from 'lucide-react'
import { api, idPath, queryClient, useAPI } from '../lib/api'
import { errorMessage, formatTime } from '../lib/format'
import { useLyricSourceName } from '../lib/source-names'
import type { LyricLine, Lyrics, SearchResult, Track } from '../lib/types'
import type { LocalMusicConfig } from '../pages/LocalMusicSettings'
import { usePlayer } from '../stores/player'
import { Cover, Modal, SourceName } from './UI'
import './LocalLyrics.css'

const lyricsPath = (id: string) => '/tracks/' + idPath(id) + '/lyrics'
// 在线歌曲只有主动匹配才切换版本，本地的自动查询不能替它作选择。
function wordQuery(path: string) {
  const url = path + '?match=words'
  return {
    queryKey: [url, 'local'],
    queryFn: ({ signal }: { signal: AbortSignal }) => api<Lyrics>(url, { signal }),
    retry: false,
  }
}
const hasWords = (lyrics?: Lyrics) =>
  Array.isArray(lyrics?.lines) && lyrics.lines.some((line) => line?.words?.length)
const hasLyrics = (lyrics?: Lyrics) => !!(lyrics?.lines?.length || lyrics?.plain)
type Choice = 'file' | { mode: 'words' | 'manual'; track: Track; lyrics: Lyrics } | null

// 与 Android LyricParser.enrich 一致：本地正文不可替换，时间、文字和候选唯一性必须同时满足。
function enrich(file: Lyrics, candidate: Lyrics) {
  const key = (line: LyricLine) => Math.round(line.time * 1000) + ':' + line.text
  const unique = new Map<string, LyricLine | null>()
  for (const line of candidate.lines) {
    if (!line?.words?.length) continue
    const id = key(line)
    unique.set(id, unique.has(id) ? null : line)
  }
  let changed = false
  const lines = file.lines.map((line) => {
    const match = line && !line.words?.length && unique.get(key(line))
    if (!match) return line
    changed = true
    return { ...line, words: match.words }
  })
  return changed ? { ...file, lines } : file
}

export function useLocalSong(track: Track | null, wordLyrics: boolean, dialogId: string) {
  const local = track?.providerId === 'local' ? track : null
  const playing = usePlayer((state) => state.playing && state.track?.id === local?.id)
  const starting = usePlayer((state) => !!local && state.loading && !state.playing)
  const opened = !!local && dialogId === local.id
  const config = useAPI<LocalMusicConfig>('/local-music/settings', !!local)
  const root = '/local-music/' + idPath(local?.id || '_')
  const own = useAPI<Lyrics>(root + '/lyrics', !!local)
  const selected = useAPI<Choice>(root + '/selection', false)
  const choice = selected.isPlaceholderData ? null : selected.data || null
  const file = own.isPlaceholderData ? undefined : own.data
  const fill = !!local && !!config.data?.enabled && !!config.data.autoComplete
  const missing = local && (!local.year || !local.album || !local.artist || !local.coverUrl)
  const needLyrics =
    !choice &&
    !own.isPending &&
    !own.isPlaceholderData &&
    (!hasLyrics(file) || (wordLyrics && !hasWords(file)))
  const lookup = !!local && !!config.data?.enabled && (opened || (playing && needLyrics))
  const match = useAPI<Track | null>(
    root + (fill ? '/match' : '/match?purpose=lyrics'),
    lookup || (fill && playing && !!missing),
  )
  const found = match.isPlaceholderData ? null : match.data
  const metadata = fill ? found : null
  // 歌曲资料可以容忍片头的少量差异，逐字时间轴只用相差两秒以内的同一录音。
  const online =
    local &&
    found?.id &&
    (!local.duration || (found.duration > 0 && Math.abs(found.duration - local.duration) <= 2))
      ? found
      : null
  const path = lyricsPath(online?.id || '_')
  const original = useAPI<Lyrics>(path, !!online && lookup)
  const base = online && !original.isPlaceholderData ? original.data : undefined
  const timed = useQuery({
    ...wordQuery(path),
    enabled:
      !!online &&
      lookup &&
      (wordLyrics || opened) &&
      !original.isPending &&
      !original.isPlaceholderData &&
      !hasWords(base),
  })
  const words = online && hasWords(timed.data) ? timed.data : undefined
  const candidate = words ?? (hasLyrics(base) ? base : undefined)
  const pinned = choice && choice !== 'file' ? choice : null
  const data = useMemo(() => {
    if (pinned) return pinned.lyrics
    if (choice === 'file') return file
    if (!hasLyrics(file)) return candidate
    if (file?.lines?.length && candidate && hasWords(candidate) && !hasWords(file))
      return enrich(file, candidate)
    return file
  }, [pinned, choice, file, candidate])
  const source = useLyricSourceName(candidate?.source)
  const merged = !choice && hasLyrics(file) && data !== file
  const busy = match.isFetching || (!!online && (original.isFetching || timed.isFetching))
  // 文件无歌词时，自动匹配要等曲库设置与起播就绪。期间不提前判为空。
  const waitingForMatch =
    needLyrics &&
    ((playing && config.isPending) ||
      (starting && !match.isFetched && (config.isPending || !!config.data?.enabled)))
  const displayTrack = useMemo(
    () =>
      local && metadata
        ? {
            ...local,
            artist: local.artist || metadata.artist,
            album: local.album || metadata.album,
            year: local.year || metadata.year,
            coverUrl: local.coverUrl || metadata.coverUrl,
          }
        : track,
    [local, metadata, track],
  )
  async function refresh() {
    const next = await match.refetch()
    if (online && next.data?.id === online.id && usePlayer.getState().track?.id === local?.id) {
      const result = await original.refetch()
      if (!hasWords(result.data) && usePlayer.getState().track?.id === local?.id) await timed.refetch()
    }
  }
  return {
    track: displayTrack,
    lyrics: {
      data,
      error: data ? null : own.error,
      isPlaceholderData: !data && own.isPlaceholderData,
      isPending: !data && !own.error && (own.isPending || busy || waitingForMatch),
      isFetching: own.isFetching || busy,
      isFetched: own.isFetched,
      fetchStatus: own.fetchStatus,
      refetch: own.refetch,
    },
    source: merged ? file?.source + ' · ' + source + '逐字' : undefined,
    choice,
    online,
    candidate,
    file,
    busy,
    refresh,
    failed: !!match.error || (!!online && !candidate && !!original.error),
    choose(value: Choice) {
      if (local && usePlayer.getState().track?.id === local.id)
        queryClient.setQueryData([root + '/selection'], value)
    },
  }
}

type LocalSong = ReturnType<typeof useLocalSong>

export function LocalLyricSource({
  track,
  song,
  onClose,
}: {
  track: Track
  song: LocalSong
  onClose: () => void
}) {
  const [searching, setSearching] = useState(false)
  const { choice, online, candidate, file, busy, failed } = song
  const mode = choice === 'file' ? 'file' : choice?.mode || 'auto'
  const source = useLyricSourceName(candidate?.source)
  const display = online || track
  const select = (next: Choice) => {
    if (next && next !== 'file' && next.mode === 'words') setPreference('wordLyrics', true)
    song.choose(next)
    onClose()
  }
  if (searching)
    return (
      <LocalLyricSearch track={track} onSelect={select} back={() => setSearching(false)} onClose={onClose} />
    )
  return (
    <Modal title="歌词来源" playerTheme className="local-lyric-dialog" onClose={onClose}>
      <div className="local-lyric-summary">
        <Cover src={display.coverUrl} />
        <div>
          <strong>{display.title}</strong>
          <small role="status">
            {candidate
              ? [source, hasWords(candidate) ? '逐字歌词' : '逐行歌词'].filter(Boolean).join(' · ')
              : busy
                ? '正在匹配歌词…'
                : failed
                  ? '暂时无法获取歌词'
                  : '未找到匹配的歌词'}
          </small>
        </div>
        <button type="button" disabled={busy} onClick={() => void song.refresh()}>
          <RefreshCw className={busy ? 'spin' : ''} size={15} />
          重新查找
        </button>
      </div>
      <div className="local-lyric-modes" role="group" aria-label="选择歌词来源">
        <button type="button" aria-pressed={mode === 'auto'} onClick={() => select(null)}>
          自动
        </button>
        <button
          type="button"
          aria-pressed={mode === 'file'}
          disabled={!hasLyrics(file)}
          onClick={() => select('file')}
        >
          {file?.source === '内嵌歌词' ? '内嵌' : '本地'}
        </button>
        <button
          type="button"
          aria-pressed={mode === 'words'}
          disabled={!online || !hasWords(candidate)}
          onClick={() => online && candidate && select({ mode: 'words', track: online, lyrics: candidate })}
        >
          匹配逐字
        </button>
      </div>
      <button
        type="button"
        className="local-lyric-manual"
        aria-pressed={mode === 'manual'}
        onClick={() => setSearching(true)}
      >
        <Search size={17} />
        手动搜索
        {choice && choice !== 'file' && choice.mode === 'manual' && (
          <span>
            {choice.track.title} · {choice.track.artist}
          </span>
        )}
        <ChevronRight size={16} />
      </button>
    </Modal>
  )
}

async function readLyrics(url: string) {
  return queryClient.fetchQuery({
    queryKey: [url],
    queryFn: ({ signal }) => api<Lyrics>(url, { signal }),
    retry: false,
  })
}

function LocalLyricSearch({
  track,
  onSelect,
  back,
  onClose,
}: {
  track: Track
  onSelect: (choice: Choice) => void
  back: () => void
  onClose: () => void
}) {
  const active = useRef(true)
  const field = useRef<HTMLInputElement>(null)
  useEffect(() => {
    active.current = true
    return () => {
      active.current = false
    }
  }, [])
  const [term, setTerm] = useState(() => {
    const title = track.title.replace(' - ', ' ')
    return (track.artist && !title.includes(track.artist) ? title + ' ' + track.artist : title)
      .trim()
      .slice(0, 200)
  })
  const [query, setQuery] = useState(term.trim())
  const [loading, setLoading] = useState('')
  const [error, setError] = useState('')
  const path = '/search?q=' + encodeURIComponent(query) + '&type=track&source=all&page=1'
  const search = useAPI<SearchResult>(path, !!query)
  const tracks = search.isPlaceholderData ? [] : search.data?.tracks || []
  function submit(event: FormEvent) {
    event.preventDefault()
    if (!term.trim() || loading) return
    setError('')
    field.current?.blur()
    if (term.trim() === query) void search.refetch()
    else setQuery(term.trim())
  }
  async function choose(item: Track) {
    setLoading(item.id)
    setError('')
    try {
      const url = lyricsPath(item.id)
      let error: unknown
      const original = await readLyrics(url).catch((err: unknown) => {
        error = err
        return undefined
      })
      if (!active.current) return
      const words = hasWords(original)
        ? original
        : await queryClient.fetchQuery(wordQuery(url)).catch(() => undefined)
      const lyrics = hasWords(words) ? words : original
      if (!active.current) return
      if (!lyrics || !hasLyrics(lyrics)) {
        if (error) throw error
        setError('这首歌没有可用歌词，请试试其他版本。')
        return
      }
      onSelect({ mode: 'manual', track: item, lyrics })
    } catch (err) {
      if (active.current) setError(errorMessage(err))
    } finally {
      if (active.current) setLoading('')
    }
  }
  return (
    <Modal
      title="搜索歌词"
      playerTheme
      className="local-lyric-dialog local-lyric-search-dialog"
      onClose={onClose}
    >
      <form role="search" onSubmit={submit}>
        <button type="button" aria-label="返回歌词来源" onClick={back}>
          <ArrowLeft size={18} />
        </button>
        <input
          ref={field}
          type="search"
          aria-label="歌名或歌手"
          placeholder="输入歌名或歌手"
          value={term}
          maxLength={200}
          onChange={(e) => setTerm(e.target.value)}
        />
        {term && (
          <button
            type="button"
            aria-label="清空搜索"
            onClick={() => {
              setTerm('')
              field.current?.focus()
            }}
          >
            <X size={15} />
          </button>
        )}
        <button type="submit" aria-label="搜索" disabled={!term.trim() || !!loading}>
          <Search size={19} />
        </button>
      </form>
      <div className="local-lyric-feedback" role="status">
        {error ||
          search.error?.message ||
          (loading
            ? '正在查找逐字歌词…'
            : search.isFetching
              ? '正在搜索…'
              : !tracks.length
                ? '没有找到匹配的歌曲'
                : '选择歌曲版本，优先使用逐字歌词')}
      </div>
      <div className="local-lyric-results" key={query}>
        {tracks.map((item) => (
          <button
            type="button"
            className="local-lyric-choice"
            key={item.id}
            disabled={!!loading}
            onClick={() => void choose(item)}
          >
            <Cover src={item.coverUrl} />
            <span>
              <strong>{item.title}</strong>
              <small>
                <SourceName id={item.providerId} /> · {item.artist}
                {item.album && ' · ' + item.album}
              </small>
            </span>
            {loading === item.id ? (
              <LoaderCircle className="spin" size={17} />
            ) : (
              item.duration > 0 && <time>{formatTime(item.duration)}</time>
            )}
          </button>
        ))}
      </div>
    </Modal>
  )
}
