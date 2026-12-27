import { trackKey } from '../lib/track-key'
import { LocalLyricSource, useLocalSong } from './LocalLyrics'
import { SettingsChoice } from './SettingsChoice'
import { useLyricSourceName } from '../lib/source-names'
import { usePreference, setPreference } from '../lib/preferences'
import {
  memo,
  useEffect,
  useId,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type CSSProperties,
  type ReactNode,
} from 'react'
import {
  Check,
  List,
  Headphones,
  ChevronDown,
  Download,
  ListMusic,
  LoaderCircle,
  Music2,
  Pause,
  Play,
  Repeat,
  Repeat1,
  Search,
  RotateCw,
  Shuffle,
  SkipBack,
  SkipForward,
  Volume2,
  VolumeX,
  X,
} from 'lucide-react'
import { Link, useLocation, useNavigate } from 'react-router'
import { currentBookId, playbackRates, player, usePlayer } from '../stores/player'
import { useUI } from '../stores/ui'
import { useAPI, idPath, useDownloadMode, queryClient } from '../lib/api'
import { assetURL } from '../lib/base'
import { downloadLocalMusic } from '../lib/local-music'
import { normalizeCoverURL } from '../lib/cover'
import { AmbientCanvas } from './AmbientCanvas'
import { lyricFontScale, useLyricFontPreference, type LyricFontSize } from '../lib/lyric-font'
import { formatTime, isHighResolutionQuality, qualityName } from '../lib/format'
import { playbackQualityGroup } from '../lib/play-quality'
import { guardOnlineOperation } from '../lib/source-state'
import type { Lyrics } from '../lib/types'
import { Cover, EmptyState, IconButton, Modal } from './UI'
import { ScrollEdgeControls } from './ScrollEdgeControls'
import { FavoriteButton } from './TrackList'
import { PlayerToolMenu } from './PlayerToolMenu'
import { PlayerQueue } from './PlayerQueue'
import { LyricTools } from './LyricTools'
import { PlayerAppearance } from './PlayerAppearance'
import { SleepTimer } from './SleepTimer'
import { useMiniTrackGesture } from './useMiniTrackGesture'
import { MiniLyric } from './MiniLyric'
import { PlayerInfo } from './PlayerInfo'
import { playerDragAxis, usePlayerPages } from './usePlayerPages'
import { alignedWords, TimedLyricText } from './TimedLyricText'
import { lyricMetadata, simulateWordTimings } from '../lib/simulated-lyrics'
import './Player.css'

const TimeReadout = memo(function TimeReadout() {
  const position = usePlayer((state) => Math.floor(state.position))
  const duration = usePlayer((state) => Math.floor(state.duration))
  return (
    <span className="player-time" aria-label={`播放时间 ${formatTime(position)} / ${formatTime(duration)}`}>
      {formatTime(position)}
      <span className="player-time-divider" aria-hidden="true">
        /
      </span>
      {formatTime(duration)}
    </span>
  )
})

export function PlaybackControls({ large = false }: { large?: boolean }) {
  const playing = usePlayer((state) => state.playing)
  const loading = usePlayer((state) => state.loading)
  const hasTrack = usePlayer((state) => !!state.track)
  return (
    <div className={`player-transport ${large ? 'large' : ''}`}>
      <IconButton
        label="上一首"
        className="player-previous"
        disabled={!hasTrack}
        onClick={() => player.previous()}
      >
        <SkipBack size={large ? 28 : 22} fill="currentColor" />
      </IconButton>
      <IconButton
        label={playing ? '暂停' : loading ? '取消加载' : '播放'}
        className="main-play"
        onClick={() => player.toggle()}
      >
        {playing ? (
          <Pause size={large ? 30 : 23} fill="currentColor" />
        ) : loading ? (
          <LoaderCircle className="player-spinner" size={large ? 30 : 23} />
        ) : (
          <Play size={large ? 30 : 23} fill="currentColor" />
        )}
      </IconButton>
      <IconButton className="player-next" label="下一首" disabled={!hasTrack} onClick={() => player.next()}>
        <SkipForward size={large ? 28 : 22} fill="currentColor" />
      </IconButton>
    </div>
  )
}
function ModeButton() {
  const mode = usePlayer((state) => state.mode)
  return (
    <IconButton
      label={{ list: '列表循环', single: '单曲循环', shuffle: '随机播放' }[mode]}
      onClick={() => player.cycleMode()}
    >
      {mode === 'shuffle' ? (
        <Shuffle size={21} />
      ) : mode === 'single' ? (
        <Repeat1 size={21} />
      ) : (
        <Repeat size={21} />
      )}
    </IconButton>
  )
}
export function SeekBar({ mini = false, showFeedback = false }: { mini?: boolean; showFeedback?: boolean }) {
  const position = usePlayer((state) => state.position)
  const duration = usePlayer((state) => state.duration)
  const trackId = usePlayer((state) => trackKey(state.track))
  const drag = useRef<{ pointerId: number; trackId?: string; value?: number } | null>(null)
  const [preview, setPreview] = useState<{ trackId?: string; value: number }>()
  function finish(pointerId?: number, commit = false) {
    const pending = drag.current
    if (!pending || (pointerId !== undefined && pointerId !== pending.pointerId)) return
    drag.current = null
    setPreview(undefined)
    if (commit && pending.value !== undefined && pending.trackId === trackKey(usePlayer.getState().track))
      player.seek(pending.value)
  }
  const safeDuration = Number.isFinite(duration) && duration > 0 ? duration : 0
  const shown = preview && preview.trackId === trackId ? preview.value : position
  const safePosition = Number.isFinite(shown) ? Math.max(0, Math.min(shown, safeDuration)) : 0
  const progress = safeDuration ? (safePosition / safeDuration) * 100 : 0
  return (
    <div className={mini ? 'player-mini-progress' : 'player-seek'}>
      {mini && <span className="mini-clock">{formatTime(safePosition)}</span>}
      <input
        type="range"
        className="player-progress-input"
        aria-label="播放进度"
        aria-valuetext={`${formatTime(safePosition)} / ${formatTime(safeDuration)}`}
        min="0"
        max={safeDuration || 1}
        step="0.1"
        value={safePosition}
        disabled={!safeDuration}
        onPointerDown={(event) => {
          if (!event.isPrimary || event.button !== 0) return
          drag.current = { pointerId: event.pointerId, trackId }
          if (event.isTrusted) event.currentTarget.setPointerCapture(event.pointerId)
        }}
        onChange={(event) => {
          const value = event.currentTarget.valueAsNumber
          // 拖动只预览，松手只请求一次媒体区间。键盘及辅助功能直接提交。
          if (!drag.current) return player.seek(value)
          drag.current.value = value
          setPreview({ trackId: drag.current.trackId, value })
        }}
        onPointerUp={(event) => finish(event.pointerId, true)}
        onLostPointerCapture={(event) => finish(event.pointerId)}
        onPointerCancel={(event) => finish(event.pointerId)}
        onBlur={() => finish()}
        style={{ '--progress': `${progress}%` } as CSSProperties}
      />
      {mini && <span className="mini-clock">{formatTime(safeDuration)}</span>}
      {!mini && (
        <div className="player-seek-times">
          <span>{formatTime(safePosition)}</span>
          {showFeedback && <PlayerFeedback />}
          <span>{formatTime(safeDuration)}</span>
        </div>
      )}
    </div>
  )
}
function VolumeControl({ showLevel = false }: { showLevel?: boolean }) {
  const volume = usePlayer((state) => state.volume)
  const isMuted = usePlayer((state) => state.muted || state.volume === 0)
  return (
    <div className="player-volume">
      <IconButton label={isMuted ? '取消静音' : '静音'} onClick={() => player.toggleMute()}>
        {isMuted ? <VolumeX size={19} /> : <Volume2 size={19} />}
      </IconButton>
      <input
        type="range"
        min="0"
        max="1"
        step="0.01"
        className="player-volume-input"
        aria-label="音量"
        aria-valuetext={isMuted ? '静音' : `${Math.round(volume * 100)}%`}
        value={isMuted ? 0 : volume}
        style={{ '--volume-progress': `${(isMuted ? 0 : volume) * 100}%` } as CSSProperties}
        onChange={(event) => player.volume(Number(event.target.value))}
      />
      {showLevel && (
        <span className="player-volume-level" aria-hidden="true">
          {isMuted ? 0 : Math.round(volume * 100)}%
        </span>
      )}
    </div>
  )
}

function MiniVolume() {
  const muted = usePlayer((state) => state.muted || state.volume === 0)
  const [mode, setMode] = useState<'hover' | 'pinned' | null>(null)
  const root = useRef<HTMLDivElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const id = useId()
  const open = mode !== null

  useEffect(() => {
    if (!open) return
    const outside = (event: Event) => {
      if (!root.current?.contains(event.target as Node)) setMode(null)
    }
    const dismiss = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return
      if (root.current?.contains(document.activeElement)) trigger.current?.focus()
      setMode(null)
    }
    document.addEventListener('pointerdown', outside)
    document.addEventListener('focusin', outside)
    document.addEventListener('keydown', dismiss)
    return () => {
      document.removeEventListener('pointerdown', outside)
      document.removeEventListener('focusin', outside)
      document.removeEventListener('keydown', dismiss)
    }
  }, [open])

  return (
    <div
      ref={root}
      className="player-mini-volume"
      onPointerEnter={(event) => {
        if (event.pointerType === 'mouse' && !event.buttons && !open) setMode('hover')
      }}
      onPointerLeave={() => {
        if (mode === 'hover') setMode(null)
      }}
    >
      <button
        ref={trigger}
        type="button"
        className="icon-button"
        aria-label="调节音量"
        aria-expanded={open}
        aria-controls={open ? id : undefined}
        onClick={() => setMode(mode === 'pinned' ? null : 'pinned')}
      >
        {muted ? <VolumeX size={19} /> : <Volume2 size={19} />}
      </button>
      {open && (
        <div
          className="player-volume-popover"
          id={id}
          role="group"
          aria-label="音量控制"
          onPointerDown={() => setMode('pinned')}
          onFocus={() => setMode('pinned')}
        >
          <VolumeControl showLevel />
        </div>
      )}
    </div>
  )
}

function rateLabel(value: number) {
  return (Number.isInteger(value) ? value.toFixed(1) : value) + '×'
}

function qualityOptionLabel(value: string) {
  return value === 'flac' ? '无损' : qualityName(value)
}

function PlayerDialog({
  kind,
  onClose,
  lyric,
}: {
  kind: 'audio' | 'source'
  onClose: () => void
  lyric: ReturnType<typeof useTrackLyrics>
}) {
  const wordLyrics = usePreference('wordLyrics')
  const track = usePlayer((s) => s.track)
  const localAudio = usePlayer((state) => state.track?.providerId === 'local' || !!state.localPlaybackId)
  const canMatch =
    !!track && !track.bookAlbumId && track.providerId !== 'demo' && track.providerId !== 'local'
  const rate = usePlayer((state) => state.playbackRate)
  const quality = usePlayer((state) => playbackQualityGroup(state.requestedQuality))
  const qualities = usePlayer((state) => state.availableQualities)
  const loading = usePlayer((state) => state.loading)
  const resolvedQuality = usePlayer((state) => state.resolvedQuality)
  return (
    <Modal playerTheme title={kind === 'source' ? '歌词来源' : '音频选项'} onClose={onClose}>
      <div className="player-settings-rows">
        {kind === 'audio' ? (
          <>
            <div className="player-setting-row">
              <strong>播放速度</strong>
              <SettingsChoice
                inline
                id="player-rate"
                label="播放速度"
                value={String(rate)}
                options={playbackRates.map((value) => ({ value: String(value), label: rateLabel(value) }))}
                onChange={(value) => player.setRate(Number(value))}
              />
            </div>
            <div className="player-setting-row">
              <span className="player-setting-copy">
                <strong>播放音质</strong>
                <small id="actual-playback-quality">
                  {resolvedQuality ? `当前播放 ${qualityName(resolvedQuality)}` : '暂未识别音质'}
                </small>
              </span>
              {!localAudio && (
                <SettingsChoice
                  inline
                  id="player-quality"
                  allowReselect
                  label="播放音质"
                  value={quality}
                  feedback="actual-playback-quality"
                  disabled={!track || loading}
                  options={qualities.map((value) => ({ value, label: qualityOptionLabel(value) }))}
                  fallback={qualityOptionLabel(quality) + '（首选）'}
                  onChange={(value) => void player.setQuality(value)}
                />
              )}
            </div>
            <div className="player-setting-row player-option-volume">
              <span className="player-setting-copy">
                <strong>音量</strong>
              </span>
              <VolumeControl />
            </div>
          </>
        ) : (
          <>
            <p className="player-lyric-origin">
              {lyric.source || '暂无歌词来源'} ·{' '}
              {lyric.hasWords ? '逐字歌词' : lyric.simulated ? '模拟逐字' : '逐行歌词'}
            </p>
            <div className="player-setting-row">
              <strong>歌词显示</strong>
              <SettingsChoice
                inline
                id="player-words"
                label="歌词显示"
                value={wordLyrics ? 'words' : 'lines'}
                options={[
                  { value: 'words', label: '逐字优先' },
                  { value: 'lines', label: '逐行' },
                ]}
                onChange={(value) => setPreference('wordLyrics', value === 'words')}
              />
            </div>
            {canMatch && wordLyrics && (lyric.matched || !lyric.hasWords) && (
              <div className="player-setting-row">
                <span className="player-setting-copy">
                  <strong>逐字歌词</strong>
                  <small role="status">
                    {lyric.matched
                      ? '已匹配 · ' + lyric.source
                      : lyric.match.isFetching
                        ? '正在查找同一版本…'
                        : lyric.match.error
                          ? '匹配失败，请稍后重试'
                          : lyric.match.data && !lyric.match.isPlaceholderData
                            ? '未找到同一版本的逐字歌词'
                            : '从其他平台查找同一版本'}
                  </small>
                </span>
                <button
                  type="button"
                  className="player-word-match"
                  disabled={lyric.match.isFetching || lyric.lyrics.isFetching}
                  onClick={lyric.changeMatch}
                >
                  {lyric.matched ? '恢复原歌词' : '匹配逐字'}
                </button>
              </div>
            )}
          </>
        )}
      </div>
    </Modal>
  )
}
function playbackSummary(error: string) {
  if (error.startsWith('已尝试可用音源')) return '音源不可用'
  if (error.startsWith('浏览器暂停了自动播放')) return '自动播放已暂停'
  if (error.startsWith('歌曲目录读取失败')) return '目录读取失败'
  const attempts = error.match(/已尝试 \d+ 个音源/)
  if (attempts) return attempts[0]
  return error.length <= 14 ? error.replace(/。$/, '') : '播放失败'
}

const PlayerFeedback = memo(function PlayerFeedback() {
  const error = usePlayer((state) => state.error)
  const recovering = usePlayer((state) => state.recovering)
  const repeated = useUI((state) => !!error && state.toast?.kind === 'error' && state.toast.message === error)
  useLayoutEffect(() => {
    // 播放栏可见时由它承接本次错误。迷你播放器和沉浸页仍使用全局通知。
    if (repeated) useUI.setState({ toast: null })
  }, [repeated])
  if (!error && !recovering) return null
  if (!error)
    return (
      <span className="player-feedback" role="status">
        正在换源…
      </span>
    )
  return (
    <div className="player-feedback" role="alert">
      <span className="sr-only">{error}</span>
      <span aria-hidden="true" data-tooltip={error}>
        {playbackSummary(error)}
      </span>
      <button type="button" aria-description={error} data-tooltip={error} onClick={() => void player.retry()}>
        <RotateCw size={13} aria-hidden="true" />
        重试
      </button>
    </div>
  )
})

function useTrackLyrics(dialogId = '') {
  const bookId = usePlayer(currentBookId)
  const track = usePlayer((s) => s.track)
  const local = track?.providerId === 'local'
  const lyricId = usePlayer((state) => (state.track ? trackKey(state.resolvedTrack ?? state.track) : ''))
  const wordLyrics = usePreference('wordLyrics')
  const simulate = usePreference('simulateWordLyrics') && wordLyrics && !bookId
  const duration = usePlayer((s) => (simulate ? s.duration || s.track?.duration || 0 : 0))
  const localSong = useLocalSong(track, wordLyrics, dialogId)
  const path = `/tracks/${idPath(lyricId || '_')}/lyrics`
  const matchPath = path + '?match=words'
  // 仅在用户主动匹配时请求。独立的曲目缓存让迷你播放器与全屏页共用选择。
  const match = useAPI<Lyrics>(matchPath, false)
  const matched =
    !bookId &&
    !local &&
    wordLyrics &&
    !match.isPlaceholderData &&
    Array.isArray(match.data?.lines) &&
    match.data.lines.some(
      (line) => line?.words?.length && typeof line.text === 'string' && alignedWords(line),
    )
  // 听书切集不自动查歌词，只有主动查看字幕时读取本集的同步文本。
  const original = useAPI<Lyrics>(path, !!lyricId && !matched && !bookId && !local)
  const lyrics = local ? localSong.lyrics : matched ? match : original
  const changeMatch = () => {
    if (matched) queryClient.setQueryData([matchPath], null)
    else void match.refetch()
  }
  const title = localSong.track?.title ?? ''
  const artist = localSong.track?.artist ?? ''
  const lines = useMemo<LyricLine[]>(() => {
    const received = lyrics.data?.lines
    // TypeScript不校验响应的运行时结构；坏歌词只能影响歌词区，不能卸载整个播放器。
    if (lyrics.isPlaceholderData || !Array.isArray(received)) return []
    const original = received
      .filter(
        (line) =>
          line !== null &&
          typeof line === 'object' &&
          Number.isFinite(line.time) &&
          line.time >= 0 &&
          typeof line.text === 'string' &&
          line.text.trim(),
      )
      .slice(0, 3000)
      .sort((a, b) => a.time - b.time)
      .map((line) => ({
        time: line.time,
        text: line.text,
        words: wordLyrics && line.words?.length ? alignedWords(line) : undefined,
      }))
    return simulate ? simulateWordTimings(original, duration, title, artist) : original
  }, [lyrics.data, lyrics.isPlaceholderData, wordLyrics, simulate, duration, title, artist])
  const source = useLyricSourceName(lyrics.isPlaceholderData ? undefined : lyrics.data?.source)
  return {
    track: localSong.track,
    localSong,
    bookId,
    local,
    lyricId,
    lyrics,
    lines,
    match,
    matched,
    changeMatch,
    source: localSong.source || source,
    hasWords: lines.some((line) => !!line.words?.length),
    simulated: lines.some((line) => !!line.simulatedWords?.length),
  }
}

function MiniSubtitle({ lyric }: { lyric: ReturnType<typeof useTrackLyrics> }) {
  const { bookId, local, lyricId, lyrics, lines } = lyric
  const album = lyric.track?.album
  const index = usePlayer((state) => activeLyric(lines, state.position))
  const line = lines[index]
  return (
    <span className="player-mini-meta">
      {line ? (
        <MiniLyric
          key={lyricId + ':' + line.time}
          trackId={lyricId}
          line={line}
          nextTime={lines[index + 1]?.time}
        />
      ) : (
        <span className="player-mini-lyric">
          {local
            ? album || '本地歌曲'
            : bookId
              ? album || '有声专辑'
              : lines.length || lyrics.isPending || lyrics.isPlaceholderData
                ? '♪'
                : '暂无歌词'}
        </span>
      )}
      <TimeReadout />
    </span>
  )
}

let miniQueueOrigin: string | undefined
function focusQueueButton(root: HTMLElement | null) {
  if (document.activeElement === document.body && !document.querySelector('dialog[open]'))
    root?.querySelector<HTMLButtonElement>('[data-queue-trigger]')?.focus({ preventScroll: true })
}

export function MiniPlayer({ compact }: { compact: boolean }) {
  const spinning = usePlayer((state) => state.playing && !state.loading)
  const coverStyle = usePreference('coverStyle')
  const lyric = useTrackLyrics()
  const track = lyric.track
  const error = usePlayer((state) => state.error)
  const navigate = useNavigate()
  const location = useLocation()
  const footer = useRef<HTMLElement>(null)
  useLayoutEffect(() => {
    if (miniQueueOrigin === location.key) focusQueueButton(footer.current)
    miniQueueOrigin = undefined
  }, [location.key])
  const gesture = useMiniTrackGesture(trackKey(track), () => navigate('/now-playing'))
  const trackCaption = track ? [track.title, track.artist].filter(Boolean).join(' · ') : '请选择歌曲'
  return (
    <footer ref={footer} className="mini-player player-mini" aria-label="音乐播放器">
      <button
        className="mini-track player-mini-track"
        data-cover-style={track ? coverStyle : undefined}
        data-spinning={spinning}
        type="button"
        {...gesture}
        aria-label="打开全屏播放器"
        aria-description={trackCaption}
      >
        {track ? (
          <Cover src={track.coverUrl} />
        ) : (
          <span className="cover player-mini-placeholder" aria-hidden="true">
            <Music2 size={20} />
          </span>
        )}
        <span className="player-mini-identity">
          <span className="player-mini-title">
            <strong>{track?.title || '未播放'}</strong>
            {track?.artist?.trim() && <span className="player-mini-artist"> · {track.artist}</span>}
          </span>
          {track ? <MiniSubtitle lyric={lyric} /> : <span className="player-mini-meta">请选择歌曲</span>}
        </span>
      </button>
      <div className="player-mini-controls">
        <PlaybackControls />
      </div>
      <div className="player-mini-tools">
        <span className="player-mini-favorite">{track && <FavoriteButton track={track} />}</span>
        <span className="wide-only mode">
          <ModeButton />
        </span>
        <MiniVolume />
        <IconButton
          label="播放队列"
          data-queue-trigger=""
          onClick={() => {
            miniQueueOrigin = location.key
            navigate('/now-playing?queue=1', { state: { fromMini: true } })
          }}
        >
          <ListMusic size={21} />
        </IconButton>
      </div>
      {error && (
        <button
          className="player-mini-error"
          type="button"
          data-tooltip={error}
          aria-label={`播放失败：${error}，点击重试`}
          onClick={() => void player.retry()}
        >
          重试
        </button>
      )}
      {!compact && <SeekBar mini />}
    </footer>
  )
}

type LyricLine = Lyrics['lines'][number]
function activeLyric(lines: LyricLine[], position: number) {
  let low = 0
  let high = lines.length - 1
  let result = -1
  while (low <= high) {
    const mid = (low + high) >>> 1
    if (lines[mid].time <= position) {
      result = mid
      low = mid + 1
    } else high = mid - 1
  }
  return result
}
function CoverProgress({ round }: { round: boolean }) {
  const fraction = usePlayer(({ duration, position }) =>
    duration > 0 ? Math.min(1, Math.max(0, Math.floor(position) / duration)) : 0,
  )
  const path = round
    ? 'M50 0 a50 50 0 1 1 0 100 a50 50 0 1 1 0 -100'
    : 'M50 0 H92 Q100 0 100 8 V92 Q100 100 92 100 H8 Q0 100 0 92 V8 Q0 0 8 0 Z'
  return (
    <svg
      className="cover-progress"
      viewBox="0 0 100 100"
      fill="none"
      stroke="currentColor"
      strokeWidth=".36"
      aria-hidden="true"
    >
      <path d={path} opacity=".07" />
      <path
        d={path}

        opacity=".65"
        pathLength="1"
        strokeDasharray={fraction + ' 1'}
      />
    </svg>
  )
}

// 与安卓舞台歌词一致，光点按当前句的时间推进，独立于单词填色。
const arc = Array.from({ length: 15 }, (_, i) => (i + 0.5) / 15)
function StageProgress({ line, next }: { line: LyricLine; next?: LyricLine }) {
  const progress = usePlayer(({ position, duration }) => {
    const end =
      (line.words ?? line.simulatedWords)?.at(-1)?.end ??
      next?.time ??
      (duration > line.time ? duration : line.time + 4)
    return Math.min(1, Math.max(0, (position - line.time) / Math.max(0.001, end - line.time)))
  })
  return (
    <span className="stage-progress" aria-hidden="true">
      {arc.map((u) => {
        const focus = Math.max(0, 1 - Math.abs(u - progress) / 0.28)
        return (
          <i
            key={u}
            style={{
              top: 86 - 64 * Math.sin(Math.PI * u) + '%',
              opacity: 0.05 + 0.38 * focus,
              transform: 'scale(' + (0.45 + 0.55 * focus) + ')',
            }}
          />
        )
      })}
    </span>
  )
}

function StageLyrics({
  lines,
  title,
  artist,
  subtitle,
}: {
  lines: LyricLine[]
  title: string
  artist: string
  subtitle: boolean
}) {
  const verses = useMemo(() => {
    if (subtitle) return lines
    const body = lines.filter((line, i) => lyricMetadata(line.text, i === 0, title, artist) !== 'credit')
    return body.length ? body : lines
  }, [lines, title, artist, subtitle])
  const active = usePlayer((s) => activeLyric(verses, s.position))
  const index = Math.max(0, active)
  const line = verses[index]
  const next = verses[index + 1]
  // 署名只从舞台展示中略去，不能把上一句的光点进度拖到尾奏结束。
  const boundary = lines[activeLyric(lines, line.time) + 1]
  // 只保留紧邻的上一帧供 CSS 淡出。拖动跨句时旧节点直接卸载。
  const frames = index > 0 ? [index, index - 1] : [index]
  return (
    <section className="lyric-stage" aria-label="舞台歌词">
      <span className="stage-heading">{[title, artist].filter(Boolean).join(' · ')}</span>
      <span className="stage-echo stage-echo-left" aria-hidden="true">
        {frames.map((i) => (
          <span className="stage-wing" key={i}>
            <span>{verses[i - 1]?.text}</span>
          </span>
        ))}
      </span>
      <span className="stage-echo stage-echo-right" aria-hidden="true">
        {frames.map((i) => (
          <span className="stage-wing" key={i}>
            <span>{verses[i + 1]?.text}</span>
            <small>{verses[i + 2]?.text}</small>
          </span>
        ))}
      </span>
      <div className="stage-verse" key={line.time}>
        <button type="button" className="stage-current" onClick={() => player.seek(line.time)}>
          <StageProgress line={line} next={boundary} />
          <TimedLyricText line={line} active={active >= 0} />
        </button>
        {next && (
          <button type="button" className="stage-next" onClick={() => player.seek(next.time)}>
            {next.text}
          </button>
        )}
      </div>
      <TimeReadout />
    </section>
  )
}

// 只延迟提示。切歌时按曲目重新计时，歌词、空结果或错误到达即替换。
function PendingLyrics({ label, children }: { label: string; children: ReactNode }) {
  const [show, setShow] = useState(false)
  useEffect(() => {
    const timer = window.setTimeout(() => setShow(true), 600)
    return () => window.clearTimeout(timer)
  }, [])
  return show ? (
    <div className="player-lyrics-empty player-lyrics-loading" role="status">
      <p>正在读取{label}…</p>
      {children}
    </div>
  ) : null
}

function LyricsPanel({
  subtitle = false,
  onSearch,
  plain,
  lines,
  pending,
  error,
  retry,
  visible,
  trackId,
  fontSize,
}: {
  subtitle?: boolean
  onSearch?: () => void
  plain?: string
  lines: LyricLine[]
  pending: boolean
  error: Error | null
  retry: () => unknown
  visible: boolean
  trackId: string
  fontSize: LyricFontSize
}) {
  const active = usePlayer((state) => activeLyric(lines, state.position))
  const scroll = useRef<HTMLDivElement>(null)
  const current = useRef<HTMLButtonElement>(null)
  const [following, setFollowing] = useState(true)
  const alignImmediately = useRef(true)
  const touchStart = useRef<{ x: number; y: number } | null>(null)
  const restoreTimer = useRef<number>(undefined)
  function follow() {
    window.clearTimeout(restoreTimer.current)
    setFollowing(true)
  }
  function browse() {
    setFollowing(false)
    window.clearTimeout(restoreTimer.current)
    const focus = document.activeElement
    // 键盘仍在浏览某一行时，让焦点保持可见，离开或点选后恢复跟随。
    if (
      focus instanceof HTMLButtonElement &&
      scroll.current?.contains(focus) &&
      !document.documentElement.hasAttribute('data-pointer-input')
    )
      return
    if (!touchStart.current) restoreTimer.current = window.setTimeout(follow, 3000)
  }
  function endTouch() {
    touchStart.current = null
    if (!following) browse()
  }
  useLayoutEffect(() => {
    alignImmediately.current = true
    touchStart.current = null
    follow()
    return () => window.clearTimeout(restoreTimer.current)
  }, [trackId, fontSize, visible])
  useLayoutEffect(() => {
    const container = scroll.current
    if (!container) return
    // 首个时间戳之前也展示首行；不伪造 aria-current 或播放进度。
    const line = current.current || container.querySelector<HTMLButtonElement>('.player-lyric-line')
    const reduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches
    const align = (immediate: boolean) => {
      if (!container.clientHeight || !line?.offsetHeight) {
        alignImmediately.current = true
        return
      }
      if (!following) return
      const lineBox = line.getBoundingClientRect()
      const top =
        container.scrollTop +
        lineBox.top -
        container.getBoundingClientRect().top -
        (container.clientHeight - lineBox.height) / 2
      container.scrollTo?.({
        top: Math.max(0, top),
        behavior: immediate || reduced ? 'instant' : 'smooth',
      })
      alignImmediately.current = false
    }
    align(alignImmediately.current)
    // 只在实际几何改变时重新对齐；不将尺寸写进 React state，也不订阅每帧播放时间。
    const dimensions = () => `${container.clientWidth}:${container.clientHeight}:${line?.offsetHeight}`
    let previous = dimensions()
    const onResize = () => {
      const next = dimensions()
      if (next === previous) return
      previous = next
      align(true)
    }
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(onResize)
    observer?.observe(container)
    if (line) observer?.observe(line)
    if (!observer) window.addEventListener('resize', onResize)
    return () => {
      observer?.disconnect()
      if (!observer) window.removeEventListener('resize', onResize)
    }
  }, [active, following, visible, lines, fontSize])
  const label = subtitle ? '字幕' : '歌词'
  const searchButton = onSearch && (
    <button type="button" className="player-inline-action local-lyric-search" onClick={onSearch}>
      <Search size={16} />
      搜索歌词
    </button>
  )
  return (
    <section className="player-lyrics-panel" aria-label={label} aria-busy={pending}>
      {error ? (
        <div className="player-lyrics-empty" role="alert">
          <h2>{label}暂不可用</h2>
          <p>{error.message}</p>
          <button type="button" className="player-inline-action" onClick={() => void retry()}>
            重新读取
          </button>
          {searchButton}
        </div>
      ) : plain ? (
        <div className="player-lyrics-plain">{plain}</div>
      ) : pending && !lines.length ? (
        <PendingLyrics key={trackId} label={label}>
          {searchButton}
        </PendingLyrics>
      ) : !lines.length ? (
        <div className="player-lyrics-empty" role="status">
          <h2>暂无{label}</h2>
          {searchButton}
        </div>
      ) : (
        <>
          <div
            className="player-lyrics-scroll"
            ref={scroll}
            onFocus={(event) => {
              if (
                event.target !== event.currentTarget &&
                !document.documentElement.hasAttribute('data-pointer-input')
              )
                browse()
            }}
            onBlur={(event) => {
              if (event.target !== event.currentTarget && !event.currentTarget.contains(event.relatedTarget))
                follow()
            }}
            onWheel={browse}
            onScroll={following ? undefined : browse}
            onTouchEnd={endTouch}
            onTouchCancel={endTouch}
            data-following={following}
            onTouchStart={(event) => {
              window.clearTimeout(restoreTimer.current)
              const finger = event.touches[0]
              touchStart.current = { x: finger?.clientX ?? 0, y: finger?.clientY ?? 0 }
            }}
            onTouchMove={(event) => {
              const start = touchStart.current
              const finger = event.touches[0]
              if (!start || !finger) return
              const axis = playerDragAxis((finger.clientX ?? 0) - start.x, finger.clientY - start.y)
              if (axis === 'x') touchStart.current = null
              else if (axis === 'y') browse()
            }}
            onKeyDown={(event) => {
              const container = event.currentTarget
              const top = {
                ArrowUp: container.scrollTop - 44,
                ArrowDown: container.scrollTop + 44,
                PageUp: container.scrollTop - container.clientHeight * 0.8,
                PageDown: container.scrollTop + container.clientHeight * 0.8,
                Home: 0,
                End: container.scrollHeight,
              }[event.key]
              if (top === undefined) return
              // 避免浏览器的 PageUp/PageDown 滚动动画在点击“恢复跟随”后继续覆盖定位。
              event.preventDefault()
              browse()
              if (event.target instanceof HTMLButtonElement) {
                const index = Array.from(container.children).indexOf(event.target)
                const step = Math.max(
                  1,
                  Math.floor((container.clientHeight * 0.8) / Math.max(1, event.target.offsetHeight)),
                )
                const next = {
                  ArrowUp: index - 1,
                  ArrowDown: index + 1,
                  Home: 0,
                  End: lines.length - 1,
                  PageUp: index - step,
                  PageDown: index + step,
                }[event.key]
                if (next !== undefined) {
                  const target = container.children[Math.max(0, Math.min(lines.length - 1, next))]
                  if (target instanceof HTMLButtonElement) target.focus()
                  return
                }
              }
              container.scrollTo?.({ top, behavior: 'instant' })
            }}
            tabIndex={0}
            aria-label={'完整' + label + '，可点击跳转播放进度'}
          >
            {lines.map((line, index) => (
              <button
                key={`${line.time}-${index}`}
                ref={index === active ? current : undefined}
                type="button"
                className={`player-lyric-line ${index === active ? 'current' : ''}`}
                data-distance={Math.min(3, Math.abs(index - Math.max(0, active)))}
                aria-current={index === active ? 'true' : undefined}
                onClick={() => {
                  player.seek(line.time)
                  follow()
                }}
              >
                <TimedLyricText line={line} active={index === active} />
              </button>
            ))}
          </div>
        </>
      )}
    </section>
  )
}

function ImmersiveControls({ onExit, wake }: { onExit: () => void; wake: () => void }) {
  return (
    <div className="immersion-capsule" onPointerDown={wake}>
      <PlaybackControls />
      <IconButton label="退出沉浸模式" onClick={onExit}>
        <X />
      </IconButton>
    </div>
  )
}

function hiddenPage(hidden: boolean) {
  return { inert: hidden, 'aria-hidden': hidden || undefined }
}

export function NowPlaying() {
  const coverStyle = usePreference('coverStyle')
  const lyricFont = useLyricFontPreference()
  const downloadsEnabled = useDownloadMode() !== 'disabled'
  const [localSourceId, setLocalSourceId] = useState('')
  const lyric = useTrackLyrics(localSourceId)
  const track = lyric.track
  const localAudio = usePlayer((state) => state.track?.providerId === 'local' || !!state.localPlaybackId)
  useEffect(() => setLocalSourceId(''), [trackKey(track)])
  const rate = usePlayer((state) => state.playbackRate)
  const quality = usePlayer((state) => playbackQualityGroup(state.requestedQuality))
  const resolvedQuality = usePlayer((state) => state.resolvedQuality)
  const qualities = usePlayer((state) => state.availableQualities)
  const loading = usePlayer((state) => state.loading)
  const playing = usePlayer((state) => state.playing)
  const navigate = useNavigate()
  const {
    appearance,
    setAppearance,
    showAppearance,
    page,
    wide,
    queue,
    setQueue,
    immersive,
    toggleImmersive,
    showControls,
    wake,
    select,
    flip,
    gestures,
    strip,
    slot,
    split,
  } = usePlayerPages()
  const poster = !!track && !wide && !immersive && page === 'cover'
  const heading = (
    <div className="player-track-heading player-deck-meta">
      <h1>{track?.title || '未播放'}</h1>
      <p>{track ? [track.artist, track.album].filter(Boolean).join(' · ') : '请选择歌曲'}</p>
    </div>
  )
  const fullLyrics = page === 'lyrics'
  const home = usePreference('startup')
  const visibleQuality = loading ? null : resolvedQuality
  const qualityTitle = visibleQuality
    ? `当前播放 ${qualityName(visibleQuality)}`
    : localAudio
      ? '暂未识别音质'
      : `首选${qualityOptionLabel(quality)}，暂未识别音质`
  const atmosphereCover = normalizeCoverURL(track?.coverUrl)
  const [playerTint, setPlayerTint] = useState<string>()
  const toggleLyrics = () => select('lyrics')
  const [options, setOptions] = useState<'audio' | 'source' | null>(null)
  const centered = usePreference('lyricsCentered')
  const bold = usePreference('lyricsBold')
  const blur = usePreference('lyricsBlur')
  const lift = usePreference('lyricsLift')
  const [tool, setTool] = useState<'quality' | 'rate' | null>(null)
  const qualityMenuOpen = tool === 'quality'
  const rateMenuOpen = tool === 'rate'
  const pageRef = useRef<HTMLDivElement>(null)
  const wasWide = useRef(wide)
  const hadQueue = useRef(queue)
  useLayoutEffect(() => {
    if (hadQueue.current && !queue) focusQueueButton(pageRef.current)
    hadQueue.current = queue
  }, [queue])
  useLayoutEffect(() => {
    if (wasWide.current && !wide && tool) {
      setTool(null)
      pageRef.current
        ?.querySelector<HTMLButtonElement>('[data-audio-options]')
        ?.focus({ preventScroll: true })
    } else if (qualityMenuOpen && (localAudio || loading || !track)) {
      setTool(null)
      pageRef.current?.querySelector<HTMLButtonElement>('.player-rate-select')?.focus({ preventScroll: true })
    }
    wasWide.current = wide
  }, [wide, tool, qualityMenuOpen, localAudio, loading, track])

  useEffect(() => {
    function keyboard(event: KeyboardEvent) {
      if (
        event.defaultPrevented ||
        appearance ||
        options ||
        tool ||
        pageRef.current?.querySelector('.player-sleep [role="menu"]') ||
        document.querySelector('dialog[open]')
      )
        return
      if (event.key === 'Escape') {
        if (queue) setQueue(false)
        else if (immersive) toggleImmersive()
        else if (page !== 'cover') select('cover', false)
        return
      }
      if (
        !track ||
        event.altKey ||
        event.metaKey ||
        event.ctrlKey ||
        (event.target as Element)?.closest?.('input,select,textarea,[contenteditable]')
      )
        return
      if (event.key === 'ArrowRight' || event.key === 'ArrowLeft') {
        event.preventDefault()
        flip(event.key === 'ArrowRight')
      }
    }
    document.addEventListener('keydown', keyboard)
    return () => document.removeEventListener('keydown', keyboard)
  })
  const { bookId, local, lyricId, lyrics, lines } = lyric
  const showLyrics = !queue && (fullLyrics || (split && page === 'cover'))
  const offset = { '--page-offset': -slot * 100 + '%' } as CSSProperties
  const renderLyrics = (visible: boolean, stage = false) =>
    !track ? null : bookId && !lyrics.isFetched && lyrics.fetchStatus === 'idle' ? (
      <section className="player-lyrics-panel" aria-label="字幕">
        <div className="player-lyrics-empty">
          <button type="button" className="player-inline-action" onClick={() => void lyrics.refetch()}>
            查看字幕
          </button>
        </div>
      </section>
    ) : stage && lines.length ? (
      <StageLyrics lines={lines} title={track.title} artist={track.artist} subtitle={!!bookId} />
    ) : (
      <LyricsPanel
        subtitle={!!bookId}
        lines={lines}
        pending={lyrics.isPending || lyrics.isPlaceholderData}
        plain={lyrics.isPlaceholderData ? undefined : lyrics.data?.plain}
        onSearch={local ? () => setLocalSourceId(track.id) : undefined}
        error={lyrics.error}
        retry={lyrics.refetch}
        visible={visible}
        trackId={lyricId}
        fontSize={lyricFont.size}
      />
    )
  return (
    <div
      ref={pageRef}
      className="now-playing-page player-immersive"
      data-view={page}
      data-page={queue ? 3 : page === 'info' ? 0 : fullLyrics ? 2 : 1}
      data-immersed={immersive}
      data-controls={showControls}
      data-centered={centered}
      data-bold={bold}
      data-blur={blur}
      data-lift={lift && lyric.hasWords}
      data-wide={wide}
      data-title={track?.title}
      data-queue={queue}
      onKeyDown={(event) => {
        if (event.target instanceof Element && event.target.closest('.immersion-capsule')) wake()
      }}
      data-embedded={window.self !== window.top}
      data-lyric-font={lyricFont.size}
      style={
        {
          '--player-lyric-scale': lyricFontScale(lyricFont.size),
          '--player-tint': playerTint,
        } as CSSProperties
      }
    >
      <AmbientCanvas
        cover={atmosphereCover ? assetURL(atmosphereCover) : undefined}
        trackKey={trackKey(track)}
        playing={playing}
        onTintChange={setPlayerTint}
      />
      <header className="player-immersive-header">
        <IconButton
          className="player-collapse"
          label="收起播放器"
          onClick={() => (window.history.state?.idx > 0 ? navigate(-1) : navigate(home))}
        >
          <ChevronDown size={wide ? 22 : 26} aria-hidden="true" />
        </IconButton>
        {!poster && heading}
        {!wide && track && <FavoriteButton track={track} size={21} />}
      </header>
      <main
        {...(track || queue ? gestures : {})}
        aria-label="播放页面，左右滑动或使用方向键切换页面"
        aria-keyshortcuts="ArrowLeft ArrowRight Escape"
        className={`player-stage${!track ? ' is-empty' : ''}`}
      >
        {queue && <PlayerQueue besideTransport={wide} onClose={() => setQueue(false)} />}
        {!track ? (
          <section className="player-empty">
            <EmptyState
              title="未播放"
              description="请选择歌曲"
              icon={<Music2 size={32} />}
              action={
                <Link className="player-inline-action" to="/">
                  浏览排行榜
                </Link>
              }
            />
          </section>
        ) : (
          <>
            {wide && !immersive && !queue && (
              <nav className="player-page-tabs" aria-label="播放器页面">
                <button
                  type="button"
                  className="tab-info"
                  aria-pressed={page === 'info'}
                  onClick={() => select('info')}
                >
                  信息
                </button>
                <button
                  type="button"
                  className="tab-lyrics"
                  aria-pressed={showLyrics}
                  onClick={() => select('cover')}
                >
                  {bookId ? '字幕' : '歌词'}
                </button>
              </nav>
            )}
            <div className="player-pager" data-split={split}>
              <div
                className="player-strip"
                ref={split ? undefined : strip}
                style={split ? undefined : offset}
              >
                <div className="player-slide player-cover-page" {...hiddenPage(!split && page !== 'cover')}>
                  <section className="player-art-panel" aria-label="歌曲封面与信息">
                    <div className="player-artwork">
                      <button
                        className="player-album-button"
                        data-cover-style={coverStyle}
                        data-spinning={playing && !loading}
                        type="button"
                        aria-label={
                          immersive
                            ? '显示播放控制'
                            : wide
                              ? '选择封面类型'
                              : bookId
                                ? '点击封面显示字幕'
                                : '点击封面显示完整歌词'
                        }
                        aria-description="长按或右键选择封面类型、主题与沉浸模式"
                        aria-haspopup={wide && !immersive ? 'dialog' : undefined}
                        onContextMenu={(event) => {
                          event.preventDefault()
                          showAppearance()
                        }}
                        onClick={immersive ? wake : wide ? showAppearance : toggleLyrics}
                      >
                        <Cover
                          className="player-album-cover"
                          src={track.coverUrl}
                          title={track.album ? `${track.album} 封面` : `${track.title} 封面`}
                          loading="eager"
                          fetchPriority="high"
                        />
                        {immersive && <CoverProgress round={coverStyle !== 'default'} />}
                      </button>
                      {immersive && page === 'cover' && (
                        <ImmersiveControls onExit={toggleImmersive} wake={wake} />
                      )}
                    </div>
                    {immersive && <TimeReadout />}
                    {!wide && !immersive && heading}
                  </section>
                  {immersive && <div className="player-reading">{renderLyrics(page === 'cover')}</div>}
                </div>
                <div className="player-read-pages">
                  <div
                    className="player-read-strip"
                    ref={split ? strip : undefined}
                    style={split ? offset : undefined}
                  >
                    <div
                      className="player-slide player-reading player-info-page"
                      {...hiddenPage(page !== 'info' || queue)}
                    >
                      <PlayerInfo
                        active={page === 'info' && !queue}
                        immersive={immersive}
                        track={track}
                        lyricSource={lyric.source}
                      />
                    </div>
                    <div
                      className="player-slide player-reading player-lyrics-page"
                      {...hiddenPage(!showLyrics)}
                      onClick={(event) => {
                        if (
                          immersive &&
                          page === 'lyrics' &&
                          !(event.target as Element).closest('a,.immersion-capsule')
                        )
                          wake()
                      }}
                    >
                      {renderLyrics(showLyrics, immersive && wide)}
                      {immersive && page === 'lyrics' && (
                        <ImmersiveControls onExit={toggleImmersive} wake={wake} />
                      )}
                      {!bookId && !immersive && showLyrics && (
                        <LyricTools
                          canLift={lyric.hasWords}
                          onSource={() => (local ? setLocalSourceId(track.id) : setOptions('source'))}
                        />
                      )}
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </>
        )}
        <section className="player-deck-controls" aria-label="播放控制台">
          <SeekBar showFeedback={!immersive && (!queue || wide)} />
          <div className="player-deck-transport">
            {wide && <ModeButton />}
            <PlaybackControls large />
            {wide &&
              (track ? (
                <FavoriteButton track={track} size={21} />
              ) : (
                <span className="player-control-placeholder" aria-hidden="true" />
              ))}
          </div>
        </section>
      </main>
      <footer className="player-immersive-footer" aria-label="播放辅助工具">
        <div className="player-bottom-tools">
          {!wide && (
            <>
              <ModeButton />
              <SleepTimer />
              <IconButton label="音频选项" data-audio-options="" onClick={() => setOptions('audio')}>
                <Headphones />
              </IconButton>
            </>
          )}
          <div className="player-tool-select-wrapper">
            <button
              type="button"
              className={`player-tool-select player-rate-select ${rateMenuOpen ? 'is-active' : ''}`}
              data-tooltip="播放速度"
              aria-label={`播放倍速：${rateLabel(rate)}`}
              onClick={() => {
                setTool(rateMenuOpen ? null : 'rate')
              }}
              aria-haspopup="menu"
              aria-expanded={rateMenuOpen}
            >
              <span aria-hidden="true">{rateLabel(rate)}</span>
            </button>
            {rateMenuOpen && (
              <PlayerToolMenu label="播放倍速" onClose={() => setTool(null)}>
                <div className="player-tool-popover-header">播放倍速</div>
                <div className="player-tool-popover-list">
                  {playbackRates.map((value) => (
                    <button
                      key={value}
                      type="button"
                      role="menuitem"
                      className={`player-tool-popover-item ${rate === value ? 'active' : ''}`}
                      aria-current={rate === value}
                      onClick={() => player.setRate(value)}
                    >
                      <span>{rateLabel(value)}</span>
                      {rate === value && <Check size={15} className="popover-check" />}
                    </button>
                  ))}
                </div>
              </PlayerToolMenu>
            )}
          </div>
          <div className="player-tool-select-wrapper">
            <button
              type="button"
              className={`player-tool-select player-quality-select ${qualityMenuOpen ? 'is-active' : ''}`}
              data-tooltip={qualityTitle}
              aria-label={`音质切换，${qualityTitle}`}
              disabled={!track || loading || localAudio}
              data-disabled={!track || loading || localAudio}
              onClick={() => {
                if (!track || loading || localAudio) return
                setTool(qualityMenuOpen ? null : 'quality')
              }}
              aria-haspopup="menu"
              aria-expanded={qualityMenuOpen}
            >
              <span aria-hidden="true">
                {!visibleQuality || visibleQuality === 'standard'
                  ? '音质'
                  : visibleQuality !== 'master' && isHighResolutionQuality(visibleQuality)
                    ? 'Hi-Res'
                    : visibleQuality.toUpperCase()}
              </span>
            </button>
            {qualityMenuOpen && (
              <PlayerToolMenu
                className="player-quality-popover"
                label="播放音质"
                onClose={() => setTool(null)}
              >
                <div className="player-tool-popover-header">播放音质</div>
                <div className="player-tool-popover-list">
                  {qualities.map((value) => (
                    <button
                      key={value}
                      type="button"
                      role="menuitem"
                      className={`player-tool-popover-item ${quality === value ? 'active' : ''}`}
                      aria-current={quality === value}
                      onClick={() => void player.setQuality(value)}
                    >
                      <span className="popover-quality-name">{qualityOptionLabel(value)}</span>
                      {quality === value && <Check size={15} className="popover-check" />}
                    </button>
                  ))}
                </div>
              </PlayerToolMenu>
            )}
          </div>
          {wide && <SleepTimer />}
          <div className="player-dock-volume">
            <VolumeControl />
          </div>
          <IconButton
            label="播放队列"
            data-queue-trigger=""
            aria-expanded={queue}
            onClick={() => setQueue(!queue)}
          >
            <List size={22} />
          </IconButton>
          {(local || downloadsEnabled) && (
            <IconButton
              className="player-direct-download"
              label="下载当前歌曲"
              data-tooltip="下载"
              disabled={!local && !track?.canDownload}
              onClick={() => {
                if (local && track) void downloadLocalMusic([track.id])
                else if (track && guardOnlineOperation(track, 'download'))
                  useUI.getState().openDownload(track)
              }}
            >
              <Download size={21} />
            </IconButton>
          )}
        </div>
      </footer>
      {appearance && track && (
        <PlayerAppearance
          track={track}
          immersive={immersive}
          onClose={() => setAppearance(false)}
          onToggleImmersive={toggleImmersive}
        />
      )}
      {local && track && localSourceId === track.id && (
        <LocalLyricSource track={track} song={lyric.localSong} onClose={() => setLocalSourceId('')} />
      )}
      {options && <PlayerDialog kind={options} lyric={lyric} onClose={() => setOptions(null)} />}
      <ScrollEdgeControls target={pageRef} className="scroll-edge-controls--immersive" />
    </div>
  )
}
