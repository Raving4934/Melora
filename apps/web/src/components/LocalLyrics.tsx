import { onlineManager, useQuery } from '@tanstack/react-query'
import { getPreferences, setPreference, usePreference, type Preferences } from '../lib/preferences'
import { currentDataSignal } from '../lib/data-identity'
import { lyricPickKey, readLyricPick, saveLyricPick, type LyricPick } from '../lib/local-lyric-picks'
import { notify } from '../stores/ui'
import { alignedWords } from './TimedLyricText'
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
  Array.isArray(lyrics?.lines) &&
  lyrics.lines.some((line) => line?.words?.length && typeof line.text === 'string' && alignedWords(line))
const hasLyrics = (lyrics?: Lyrics) => !!(lyrics?.lines?.length || lyrics?.plain)
const needsOnlineLyrics = (file: Lyrics | undefined, wordLyrics: boolean) =>
  !hasLyrics(file) || (wordLyrics && !hasWords(file))
const modes = [
  ['auto', '自动', '保留本地歌词，只给完全匹配的歌词行补充逐字时间。'],
  ['words', '逐字优先', '优先使用本地或同版本的在线逐字歌词，找不到时显示普通歌词。'],
  ['file', '仅本地', '只读取同名歌词文件或内嵌歌词，暂停使用手选版本。'],
] as const

// 与 Android LyricParser.enrich 一致：本地正文不可替换，时间、文字和候选唯一性必须同时满足。
function enrich(file: Lyrics, candidate: Lyrics) {
  const key = (line: LyricLine) => Math.round(line.time * 1000) + ':' + line.text
  const unique = new Map<string, LyricLine | null>()
  for (const line of candidate.lines) {
    if (!line?.words?.length || typeof line.text !== 'string' || !alignedWords(line)) continue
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
  const mode = usePreference('localLyricMode')
  const preferWords = mode === 'words' && wordLyrics
  const filePath = root + '/lyrics'
  const own = useAPI<Lyrics>(preferWords ? filePath + '?prefer=words' : filePath, !!local)
  const readPick = () => (local ? readLyricPick(local.id) : null)
  const { data: pick } = useQuery({
    queryKey: lyricPickKey(local?.id || '_'),
    queryFn: readPick,
    initialData: readPick,
    enabled: false,
  })
  const localOnly = mode === 'file'
  const pinned = localOnly ? null : pick
  // 切换偏好时只暂用同一首歌的本地缓存，不能沿用上一首的占位数据。
  const file =
    own.isPlaceholderData || own.isPending
      ? queryClient.getQueryData<Lyrics>([preferWords ? filePath : filePath + '?prefer=words'])
      : own.data
  const fill = !!local && !!config.data?.enabled && !!config.data.autoComplete
  const missing = local && (!local.year || !local.album || !local.artist || !local.coverUrl)
  const needLyrics =
    !localOnly && !pinned && !own.isPending && !own.isPlaceholderData && needsOnlineLyrics(file, wordLyrics)
  const lookup = !!local && !!config.data?.enabled && (opened || playing) && needLyrics
  const match = useAPI<Track | null>(
    root + (fill ? '/match' : '/match?purpose=lyrics'),
    lookup || (fill && playing && !!missing),
  )
  const found = match.isPlaceholderData ? null : match.data
  const metadata = fill ? found : null
  // 歌曲资料可以容忍片头的少量差异，逐字时间轴只用相差两秒以内的同一录音。
  const sameRecording =
    local &&
    found?.id &&
    (!local.duration || (found.duration > 0 && Math.abs(found.duration - local.duration) <= 2))
  const online = pinned ?? (needLyrics && sameRecording ? found : null)
  const path = lyricsPath(online?.id || '_')
  const fetchOnline = !!online && (lookup || !!pinned)
  const original = useAPI<Lyrics>(path, fetchOnline)
  const base = online && !original.isPlaceholderData ? original.data : undefined
  const timed = useQuery({
    ...wordQuery(path),
    enabled:
      fetchOnline &&
      (wordLyrics || !!pinned) &&
      !original.isPending &&
      !original.isPlaceholderData &&
      !hasWords(base),
  })
  const words = online && !hasWords(base) && hasWords(timed.data) ? timed.data : undefined
  const candidate = words ?? (hasLyrics(base) ? base : undefined)
  const data = useMemo(() => {
    if (pinned) return candidate ?? file
    if (!hasLyrics(file)) return candidate
    if (!candidate || !wordLyrics || !hasWords(candidate)) return file
    if (mode === 'words') return candidate
    return file?.lines?.length ? enrich(file, candidate) : file
  }, [pinned, file, candidate, mode, wordLyrics])
  const source = useLyricSourceName(data?.source)
  const extraSource = useLyricSourceName(candidate?.source)
  const merged = data && data !== file && data !== candidate
  const origin = merged ? [source, extraSource && extraSource + '逐字'].filter(Boolean).join(' · ') : source
  const busy =
    own.isFetching || (lookup && match.isFetching) || (!!online && (original.isFetching || timed.isFetching))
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
    if (!local) return
    const owner = currentDataSignal()
    const stillCurrent = () => {
      const preferences = getPreferences()
      return (
        !owner.aborted &&
        usePlayer.getState().track?.id === local.id &&
        preferences.localLyricMode === mode &&
        preferences.wordLyrics === wordLyrics &&
        (localOnly || queryClient.getQueryData<LyricPick | null>(lyricPickKey(local.id))?.id === pinned?.id)
      )
    }
    if (!pinned) {
      // 驱动后续匹配的是重读结果，同名文件可能刚刚新增或替换。
      const refreshed = await own.refetch()
      if (
        !stillCurrent() ||
        localOnly ||
        !queryClient.getQueryData<LocalMusicConfig>(['/local-music/settings'])?.enabled ||
        !needsOnlineLyrics(refreshed.data, wordLyrics)
      )
        return
    }
    const next = pinned ?? (await match.refetch({ cancelRefetch: false })).data
    if (online && next?.id === online.id && stillCurrent()) {
      const result = await original.refetch({ cancelRefetch: false })
      if ((wordLyrics || pinned) && !hasWords(result.data) && stillCurrent())
        await timed.refetch({ cancelRefetch: false })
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
    source: origin,
    mode,
    pick,
    busy,
    refresh,
    failed: !!(lookup && match.error) || (!!online && !candidate && !!original.error),
    choose(value: LyricPick | null) {
      if (!local || usePlayer.getState().track?.id !== local.id) return
      if (!saveLyricPick(local.id, value)) notify('无法保存手选版本，本次播放仍然生效', 'error')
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
  const { mode, pick, busy, failed, source, lyrics } = song
  const owner = currentDataSignal()
  const wordsEnabled = usePreference('wordLyrics')
  const selectMode = (next: Preferences['localLyricMode']) => {
    if (next === 'words' && !wordsEnabled) setPreference('wordLyrics', true)
    if (!setPreference('localLyricMode', next)) notify('浏览器未能保存歌词偏好', 'error')
    onClose()
  }
  const selectVersion = ({ id, title, artist }: Track) => {
    if (owner.aborted || usePlayer.getState().track?.id !== track.id) return
    song.choose({ id, title, artist })
    onClose()
  }
  if (searching && mode !== 'file')
    return (
      <LocalLyricSearch
        track={track}
        onSelect={selectVersion}
        back={() => setSearching(false)}
        onClose={onClose}
      />
    )
  return (
    <Modal title="歌词来源" playerTheme className="local-lyric-dialog" onClose={onClose}>
      <div className="local-lyric-summary">
        <Cover src={track.coverUrl} />
        <div>
          <strong>{track.title}</strong>
          <small role="status">
            {hasLyrics(lyrics.data)
              ? [source, hasWords(lyrics.data) ? '逐字歌词' : '逐行歌词'].filter(Boolean).join(' · ')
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
      <div className="local-lyric-label">所有本地歌曲</div>
      <div
        className="local-lyric-modes"
        role="group"
        aria-label="选择歌词来源"
        aria-describedby="lyric-mode-hint"
      >
        {modes.map(([value, label]) => (
          <button key={value} type="button" aria-pressed={mode === value} onClick={() => selectMode(value)}>
            {label}
          </button>
        ))}
      </div>
      <p className="local-lyric-hint" id="lyric-mode-hint">
        {mode === 'words' && !wordsEnabled
          ? '逐字显示已关闭。再次选择「逐字优先」即可开启。'
          : modes.find(([value]) => value === mode)?.[2]}
      </p>
      <button
        type="button"
        className="local-lyric-manual"
        aria-label="手动搜索"
        aria-describedby="lyric-picked-version"
        disabled={mode === 'file'}
        onClick={() => setSearching(true)}
      >
        <Search size={17} />
        手动搜索
        <span id="lyric-picked-version">
          {pick ? [pick.title, pick.artist].filter(Boolean).join(' · ') : '仅此歌曲'}
        </span>
        <ChevronRight size={16} />
      </button>
      {pick && (
        <button type="button" className="local-lyric-reset" onClick={() => song.choose(null)}>
          清除本曲手选版本
        </button>
      )}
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
  onSelect: (item: Track) => void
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
    if (!onlineManager.isOnline()) {
      setError('网络已断开，请联网后重试。')
      return
    }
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
        : await queryClient.fetchQuery(wordQuery(url)).catch((err: unknown) => {
            error ??= err
            return undefined
          })
      const lyrics = hasWords(words) ? words : original
      if (!active.current) return
      if (!lyrics || !hasLyrics(lyrics)) {
        if (error) throw error
        setError('这首歌没有可用歌词，请试试其他版本。')
        return
      }
      onSelect(item)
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
          (search.isPaused && '网络已断开，正在等待联网…') ||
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
