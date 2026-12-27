import { create } from 'zustand'
import { canMatchLocal, findLocalPlayback, forgetLocalPlayback, type LocalMatch } from '../lib/local-playback'
import { apiURL } from '../lib/base'
import { getAudioTransport, type AudioTransport } from '../lib/audio-transport'
import { api, APIError, idPath, invalidate, queryClient, send } from '../lib/api'
import type { AudioSpec, HistoryEntry, PlayInfo, Settings, Track } from '../lib/types'
import { trackKey } from '../lib/track-key'
import type { SourcesState } from '../lib/source-types'
import {
  declaredLosslessFormats,
  declaredPlaybackLevels,
  isPlaybackQuality,
  losslessPlaybackFormats,
  masterCandidates,
  measuredPlaybackAudio,
  playbackQualityGroup,
  playbackQualityLevels,
  playbackRank,
  qualityTierBudget,
  resolvedPlaybackQuality,
  tierUnavailable,
} from '../lib/play-quality'
import { historyKindFor, isAudiobookCollection, validHistoryGeneration } from '../lib/history-kind'
import { notify } from './ui'
import { errorMessage } from '../lib/format'
import {
  guardOnlineOperation,
  handleSourceRequiredError,
  isDemoTrack,
  SOURCES_QUERY_KEY,
} from '../lib/source-state'
import {
  createPlayerSessionPersistence,
  DEFAULT_PLAYER_VOLUME,
  PLAYER_SESSION_PROGRESS_INTERVAL,
  PLAYER_SESSION_QUEUE_LIMIT,
  readPlayerSession,
  sanitizeSessionTrack,
  trackBookAlbumId,
  type PlayerSession,
} from '../lib/player-session'
import {
  saveReload,
  takeReload,
  validStreamId,
  type ReloadStream,
  type StreamRef,
} from '../lib/player-reload'
import { currentDataGeneration, currentDataSignal } from '../lib/data-identity'
import {
  bindQueuedOutcomeHistory,
  flushPendingPlayOutcomes,
  pausePlayOutcomeDelivery,
  queuePlayOutcome,
} from '../lib/play-outcome'
import { prepareRecentSource } from '../lib/library-sources'
import { getPreferences } from '../lib/preferences'
import {
  bookCheckpointCompleted,
  readBookChapterPoint,
  readBookResumePoint,
  readSyncedBookProgress,
  recordSyncedBookProgress,
  selectSyncedBookChapter,
} from '../lib/android-sync-progress'
import { mergeRecentEntries, readBackupRecords } from '../lib/android-sync-records'
import { bookChapterPage, findBookChapter, loadBookEpisodes } from '../lib/book-episodes'

export class MediaPolicyError extends Error {
  constructor(
    public readonly code: 'mixed_content' | 'unsafe_media',
    message: string,
  ) {
    super(message)
    this.name = 'MediaPolicyError'
  }
}

export function validatePlayInfo(info: PlayInfo, trackId: string, origin = window.location.origin): string {
  if (info.direct !== true || info.trackId !== trackId)
    throw new Error('音源返回的歌曲与请求不匹配，已停止播放。')
  let url: URL
  try {
    url = new URL(info.url)
  } catch {
    throw new Error('音源返回了无效地址。')
  }
  const pageURL = new URL(origin)
  if (url.protocol === 'http:' && pageURL.protocol !== 'http:')
    throw new MediaPolicyError(
      'mixed_content',
      '当前页面使用 HTTPS，不能播放 HTTP 音频，请选择支持 HTTPS 的音源。',
    )
  if (
    !['http:', 'https:'].includes(url.protocol) ||
    url.origin === pageURL.origin ||
    url.username ||
    url.password
  )
    throw new MediaPolicyError('unsafe_media', '音源返回的媒体地址不安全，已停止播放。')
  const host = url.hostname.toLowerCase().replace(/\.$/, '')
  const ipv4 = /^(\d+)\.(\d+)\.(\d+)\.(\d+)$/.exec(host)
  const localV4 =
    ipv4 &&
    (Number(ipv4[1]) === 0 ||
      Number(ipv4[1]) === 10 ||
      Number(ipv4[1]) === 127 ||
      Number(ipv4[1]) >= 224 ||
      (Number(ipv4[1]) === 169 && Number(ipv4[2]) === 254) ||
      (Number(ipv4[1]) === 172 && Number(ipv4[2]) >= 16 && Number(ipv4[2]) <= 31) ||
      (Number(ipv4[1]) === 192 && Number(ipv4[2]) === 168) ||
      (Number(ipv4[1]) === 100 && Number(ipv4[2]) >= 64 && Number(ipv4[2]) <= 127))
  if (
    host === pageURL.hostname.toLowerCase().replace(/\.$/, '') ||
    host === 'localhost' ||
    host.endsWith('.localhost') ||
    host.endsWith('.local') ||
    localV4 ||
    /^\[(::|f[cdef])/i.test(host)
  )
    throw new Error('不能播放本机或内网代理地址。')
  return url.href
}
export const playbackRates = [0.5, 0.75, 1, 1.25, 1.5, 2] as const
const sourceRecoveryLimit = 3
const resolveTimeout = 15_000
const playbackQualityTimeout = 14_000
const startupBudget = 24_000
const startupWait = 6_000
const bufferingWait = 15_000

interface PlayerState extends PlayerSession {
  // 仅标记当前音频文件。原平台歌曲仍拥有队列、收藏、歌词及播放历史。
  localPlaybackId: string | null
  resolvedTrack: Track | null
  pendingCollectionId: string | null
  playing: boolean
  loading: boolean
  requestedQuality: string
  resolvedQuality: string | null
  audioSpec: AudioSpec | null
  mediaRequestQuality: string | null
  availableQualities: string[]
  sourceId: string | null
  attemptedSources: string[]
  autoSwitchSource: boolean
  recovering: boolean
  error: string | null
}
function chapterContextId(track: Track, collectionId?: string | null) {
  if (collectionId && isAudiobookCollection(collectionId)) return collectionId
  const bookAlbumId = trackBookAlbumId(track)
  if (bookAlbumId) return 'kw:book_album_' + bookAlbumId
}
function queueBookId(
  track: Track,
  { collectionId, trackIds }: Pick<PlayerSession, 'collectionId' | 'trackIds'>,
) {
  return isAudiobookCollection(collectionId) && trackIds.includes(trackKey(track)) ? collectionId : undefined
}
export function currentBookId(state: PlayerState) {
  const { track } = state
  return track ? chapterContextId(track, queueBookId(track, state)) : undefined
}
function chapterPosition(track: Track, collectionId?: string | null) {
  if (!getPreferences().rememberProgress) return
  const contextId = chapterContextId(track, collectionId)
  if (contextId) return readSyncedBookProgress(track.id, contextId)
}
let unavailableQueueGeneration: string | null | undefined
function readRestoredSession() {
  const session = readPlayerSession(() => {
    unavailableQueueGeneration = currentDataGeneration()
  })
  const saved = session.track
  const contextId = saved && queueBookId(saved, session)
  const point =
    contextId && session.bookQueue && getPreferences().rememberProgress && readBookResumePoint(contextId)
  if (point && saved) {
    const targetKey = trackKey({ id: point.track.id, bookAlbumId: contextId })
    const savedKey = trackKey({ id: saved.id, bookAlbumId: saved.bookAlbumId ?? contextId })
    if (targetKey !== savedKey) {
      const queued = session.queue.find((item) => trackKey(item) === targetKey)
      const target = queued ?? sanitizeSessionTrack({ ...point.track, bookAlbumId: contextId })
      if (target) {
        session.track = target
        session.position = 0
        session.duration = target.duration
        session.historyRecorded = false
        session.historyGeneration = undefined
        if (!queued) {
          session.queue = [target]
          session.trackIds = [targetKey]
          session.bookQueue = 'window'
        }
      }
    }
  }
  const track = session.track
  if (track) {
    const position = chapterPosition(track, queueBookId(track, session))
    if (position !== undefined) session.position = Math.min(position, session.duration || position)
  }
  return session
}
// React 热更新可以在上层组件生效，旧依赖未必收到 dispose。先交还媒体并保存进度，再读快照。
type OutcomeLifecycleWindow = Window & { __meloraDisposeOutcomeLifecycle?: () => void }
const outcomeLifecycleWindow = window as OutcomeLifecycleWindow
outcomeLifecycleWindow.__meloraDisposeOutcomeLifecycle?.()
// 首屏同步读取安全元数据。媒体启动在鉴权和数据代际绑定之后。
const restoredSession = readRestoredSession()
let reload = takeReload(restoredSession)
export const usePlayer = create<PlayerState>(() => ({
  localPlaybackId: null,
  resolvedTrack: null,
  pendingCollectionId: null,
  playing: false,
  loading: false,
  resolvedQuality: null,
  audioSpec: null,
  mediaRequestQuality: null,
  sourceId: null,
  attemptedSources: [],
  autoSwitchSource: false,
  recovering: false,
  error: null,
  ...restoredSession,
  requestedQuality: restoredSession.quality,
  availableQualities: restoredSession.track ? availableQualities(restoredSession.track) : ['standard'],
}))

// 时间进度由细粒度订阅消费；一个 Audio 实例跨页面、全屏和歌词视图复用。
let audio: HTMLAudioElement | undefined
let requestVersion = 0
let mediaVersion = 0
let activeController: AbortController | undefined
let audioSpecController: AbortController | undefined
let localPlaybackDiagnosis: AbortController | undefined
let expectedURL = ''
// standby 只持有同次解析的备用引用，直连成功时不请求本站音频，也不把备用引用写入续播记录。
type MediaStreamRef = StreamRef & { mode: 'standby' | 'relay' | 'reload' }
let streamRef: MediaStreamRef | undefined
let desiredPlaying = false
let recoveryCount = 0
let legacyRefreshCount = 0
type PendingSeek = { version: number; value: number; explicit?: boolean }
let pendingSeek: PendingSeek | undefined
let startupDeadline = 0
let stall: { timer: ReturnType<typeof setTimeout>; done: Promise<void>; finish: () => void } | undefined
let resolving = false
let resumeWithoutResolve = false
// 每次显式播放拥有独立结局会话；旧请求即使迟到，也不能写进下一首歌。
type PlayOutcomeSession = {
  trackId: string
  dataGeneration: string | null
  owner: AbortSignal
  historyGeneration?: number
  queuedEventId?: string
  listenedMs: number
  clockStartedAt: number
  sent: boolean
  historyReady: Promise<boolean> | null
  bookCheckpoint?: { position: number; duration: number; completed: boolean; time: number }
}
type BookMode = 'resume' | 'restart'
type QueueItems = Pick<PlayerSession, 'queue' | 'trackIds' | 'nextTrackIds'>
type CommitSelection = (deletedTrackIds?: ReadonlySet<string>) => void
type DirectoryIntent = {
  id: string
  title: string
  controller: AbortController
  startId?: string
  bookMode?: BookMode
  bookWindow?: boolean
  continuation?: boolean
}
type DirectoryMessages = { empty: string; error: string }
let directoryIntent: DirectoryIntent | undefined
let startupHandled = false
let startupRecents: AbortController | undefined
type PlayOptions = {
  preserveCollection?: boolean
  collectionId?: string
  directory?: DirectoryIntent
  automatic?: boolean
  position?: number
  restart?: boolean
  bookQueue?: PlayerSession['bookQueue']
}
type ResolveResult = 'resolved' | 'source-required' | 'failed' | 'cancelled'
type ResolveTransaction = {
  version: number
  directory?: DirectoryIntent
  rollbackState: PlayerState
  previousTrack: Track | null
  commitSelection?: CommitSelection
  deletedTrackIds?: Set<string>
  element: HTMLAudioElement | undefined
  previousURL: string
  previousMediaActive: boolean
  previousDesiredPlaying: boolean
  previousOutcome: PlayOutcomeSession | null
  switchingCurrentQuality: boolean
  oldMediaWaiting: boolean
  oldMediaInterrupted: boolean
  committing: boolean
}
let activeResolveTransaction: ResolveTransaction | undefined

function createPlayOutcomeSession(
  trackId: string,
  historyRecorded = false,
  historyGeneration?: number,
): PlayOutcomeSession {
  return {
    trackId,
    dataGeneration: currentDataGeneration(),
    owner: currentDataSignal(),
    historyGeneration: historyRecorded ? historyGeneration : undefined,
    listenedMs: 0,
    clockStartedAt: 0,
    sent: false,
    historyReady: historyRecorded ? Promise.resolve(true) : null,
  }
}

let playOutcomeSession = restoredSession.track
  ? createPlayOutcomeSession(
      trackKey(restoredSession.track),
      restoredSession.historyRecorded,
      restoredSession.historyGeneration,
    )
  : null
const set = usePlayer.setState

function ensurePlayOutcomeSession(trackId: string, historyRecorded: boolean, historyGeneration?: number) {
  if (!playOutcomeSession || playOutcomeSession.trackId !== trackId)
    playOutcomeSession = createPlayOutcomeSession(trackId, historyRecorded, historyGeneration)
  else if (historyRecorded && !playOutcomeSession.historyReady) {
    playOutcomeSession.historyGeneration = historyGeneration
    playOutcomeSession.historyReady = Promise.resolve(true)
  }
  return playOutcomeSession
}
function startPlayClock(session: PlayOutcomeSession) {
  if (session.clockStartedAt === 0) session.clockStartedAt = Date.now()
}
function stopPlayClock(session = playOutcomeSession) {
  if (session && session.clockStartedAt !== 0) {
    session.listenedMs += Date.now() - session.clockStartedAt
    session.clockStartedAt = 0
  }
}
function resetPlayOutcome(track: Track | null, historyRecorded = false, historyGeneration?: number) {
  playOutcomeSession = track
    ? createPlayOutcomeSession(trackKey(track), historyRecorded, historyGeneration)
    : null
}
// 只等待已发出的记录。清空期间新曲可立即出声，历史和结局在清空完成后按原会话发送。
const historyWrites = new Map<Promise<boolean>, AbortSignal>()
let historyClear:
  { owner: AbortSignal; wait: Promise<void>; keep: Set<string>; newest?: PlayOutcomeSession } | undefined

function bindHistoryWrite(
  session: PlayOutcomeSession,
  track: Track,
  kind: ReturnType<typeof historyKindFor>,
  contextId?: string | null,
  directoryTitle?: string,
) {
  const { owner, trackId } = session
  const gate = historyClear?.owner === owner ? historyClear : undefined
  if (gate) gate.newest = session
  let saveSource: (() => void) | undefined
  function post() {
    owner.throwIfAborted()
    // 清空会更新来源缓存版本，待发记录要等到清空后再绑定版本。
    if (contextId) saveSource = prepareRecentSource(contextId, track, directoryTitle)
    return send<{ historyGeneration?: number }>(
      '/library/history',
      'POST',
      { trackId, kind, ...(contextId ? { contextId } : {}) },
      owner,
    )
  }
  const ready = (gate ? gate.wait.then(post) : post())
    .then((response) => {
      if (session.owner.aborted) return false
      const generation = response?.historyGeneration
      if (validHistoryGeneration(generation)) {
        session.historyGeneration = generation
        if (session.dataGeneration && session.queuedEventId)
          bindQueuedOutcomeHistory(session.dataGeneration, session.queuedEventId, generation)
      }
      const history = { historyRecorded: true, historyGeneration: session.historyGeneration }
      const transaction = activeResolveTransaction
      if (transaction?.previousOutcome === session && !transaction.committing) {
        transaction.rollbackState = { ...transaction.rollbackState, ...history }
        syncCommittedSession(usePlayer.getState())
      }
      const track = usePlayer.getState().track
      if (playOutcomeSession === session && track && trackKey(track) === session.trackId) set(history)
      saveSource?.()
      void Promise.all([invalidate('/library/history'), invalidate('/library/summary')]).catch(() => {})
      // 页面退出时暂存的 outcome 可能先于 history 到达；记录建立后立即补发。
      void flushPendingPlayOutcomes()
      return true
    })
    .catch(() => {
      if (session.owner.aborted) return false
      // 当前会话仍在播放时允许下一次 playing 事件重试；已结算的旧会话保持失败结果。
      if (playOutcomeSession === session && !session.sent) session.historyReady = null
      notify('正在播放，但播放记录暂未保存。')
      return false
    })
  historyWrites.set(ready, owner)
  void ready.finally(() => historyWrites.delete(ready))
  session.historyReady = ready
}
function queueOutcomeSession(session: PlayOutcomeSession, completed: boolean) {
  // 不足 1 秒且不是自然播完的上报没有信号价值，直接忽略。
  if (session.owner.aborted || (!completed && session.listenedMs < 1000)) return null
  return queuePlayOutcome({
    dataGeneration: session.dataGeneration ?? '',
    historyGeneration: session.historyGeneration,
    trackId: session.trackId,
    playedMs: Math.round(session.listenedMs),
    completed,
  })
}
function flushPlayOutcome(completed: boolean, session = playOutcomeSession) {
  if (!session || session.sent) return
  stopPlayClock(session)
  session.sent = true
  if (!completed && session.listenedMs < 1000) return
  const ready = session.historyReady ?? Promise.resolve(false)
  void ready
    .then((saved) => {
      if (!saved || !queueOutcomeSession(session, completed)) return
      return flushPendingPlayOutcomes()
    })
    .catch(() => {
      // 已持久化的结局会在下次认证或 history 建立后补发，不影响当前播放。
    })
}

function persistOutcomeOnPageHide(event: PageTransitionEvent) {
  checkpointBookProgress()
  if (event.persisted) {
    stopPlayClock()
    return
  }
  // 切歌解析中，页面标题可能已经变化，仍以实际出声的已提交曲目为准。
  const old = audio && oldMediaTransaction(audio)
  const state = old?.rollbackState ?? usePlayer.getState()
  const media = old || activeMedia() ? audio : undefined
  const playing =
    !!media &&
    !media.paused &&
    !media.ended &&
    !media.error &&
    (old ? old.previousDesiredPlaying : desiredPlaying)
  const position =
    media && (old || !pendingSeek) && Number.isFinite(media.currentTime)
      ? media.currentTime
      : committedSession.position
  saveReload(
    committedSession,
    playing,
    position,
    streamRef && streamRef.mode !== 'standby'
      ? {
          ...streamRef,
          tier: state.mediaRequestQuality ?? state.quality,
          sourceId: state.sourceId ?? undefined,
          resolvedQuality: state.resolvedQuality ?? undefined,
          resolvedTrack: state.resolvedTrack ?? undefined,
          audioSpec: state.audioSpec ?? undefined,
          autoSwitchSource: state.autoSwitchSource,
        }
      : undefined,
  )
  const session = playOutcomeSession
  if (!session || session.sent) return
  stopPlayClock(session)
  session.sent = true
  // pagehide 内只做同步本地写入，避免依赖 WebView 在销毁阶段完成网络请求。
  session.queuedEventId = queueOutcomeSession(session, false)?.eventId
  if (session.queuedEventId && session.owner === historyClear?.owner && session === historyClear.newest)
    historyClear.keep.add(session.queuedEventId)
}

function resumeOutcomeAfterPageShow(event: PageTransitionEvent) {
  void flushPendingPlayOutcomes()
  if (!event.persisted) return
  // BFCache 保留同一播放，冻结时间既不计入收听时长也不产生一次跳过。
  if (
    playOutcomeSession &&
    !playOutcomeSession.sent &&
    audio &&
    !audio.paused &&
    !audio.ended &&
    !audio.error &&
    (usePlayer.getState().playing || oldMediaTransaction(audio))
  )
    startPlayClock(playOutcomeSession)
}

export function availableQualities(track: Track, info?: PlayInfo): string[] {
  // 换平台后仍从原曲发起解析，保留原平台的母带入口，避免降档后无法重试。
  const declared = info?.resolvedTrack?.qualities ?? track.qualities ?? []
  const retryMaster =
    info?.resolvedTrack &&
    info.resolvedTrack.providerId !== track.providerId &&
    track.qualities?.includes('master')
  const options = [
    'standard',
    ...declared.map((q) => (q === 'hires' || q === 'flac32bit' ? 'flac24bit' : q)),
    ...(retryMaster ? ['master'] : []),
  ].filter(isPlaybackQuality)
  return [...new Set(options.map(playbackQualityGroup))]
}
function sourceIDs(values: unknown): string[] {
  if (!Array.isArray(values)) return []
  return [
    ...new Set(
      values.filter(
        (id): id is string =>
          typeof id === 'string' && id.length > 0 && id.length <= 200 && !/[\s,\x00-\x1f]/.test(id),
      ),
    ),
  ].slice(0, 20)
}
function completedSources(info: PlayInfo) {
  const pending = new Set(sourceIDs(info.pendingSources))
  return sourceIDs(info.attemptedSources).filter((source) => source === info.sourceId || !pending.has(source))
}
function clearStallTimer() {
  if (!stall) return
  clearTimeout(stall.timer)
  stall.finish()
  stall = undefined
}
function activeMedia() {
  return !!audio && !!expectedURL && mediaVersion === requestVersion && audio.src === expectedURL
}
function oldMediaTransaction(element: HTMLAudioElement) {
  const transaction = activeResolveTransaction
  if (
    !transaction ||
    transaction.version !== requestVersion ||
    transaction.committing ||
    !transaction.previousMediaActive ||
    transaction.element !== element ||
    element.src !== transaction.previousURL
  )
    return undefined
  return transaction
}
function checkpointBookProgress(reason: 'tick' | 'seek' | 'ended' | 'checkpoint' = 'checkpoint') {
  if (!audio?.readyState || !getPreferences().rememberProgress) return
  const transaction = oldMediaTransaction(audio)
  if (!transaction && (!activeMedia() || pendingSeek)) return
  const session = transaction ? transaction.previousOutcome : playOutcomeSession
  const state = transaction?.rollbackState ?? usePlayer.getState()
  const { track } = state
  if (!track || !session || session.owner.aborted || session.trackId !== trackKey(track)) return
  const contextId = chapterContextId(track, queueBookId(track, state))
  if (!contextId) return
  const completed = reason === 'ended'
  const position = audio.currentTime
  const duration = Number.isFinite(audio.duration) && audio.duration > 0 ? audio.duration : state.duration
  const previous = session.bookCheckpoint
  // 选中或缓冲时媒体可能仍在 0 秒。只有明确拖回开头才能用 0 覆盖断点。
  if (!Number.isFinite(position) || ((!position || audio.ended) && reason !== 'seek' && !completed)) return
  const time = Date.now()
  if (
    reason === 'tick' &&
    time - (previous?.time ?? session.clockStartedAt) < PLAYER_SESSION_PROGRESS_INTERVAL
  )
    return
  if (previous?.position === position && previous.duration === duration && previous.completed === completed)
    return
  recordSyncedBookProgress(
    track,
    contextId,
    position,
    duration,
    completed,
    bookChapterPage(contextId, track.id),
  )
  session.bookCheckpoint = { position, duration, completed, time }
}
// 解析尚未提交时，队列仍属于原当前曲目；移除/清空不能把待解析曲目当成已选中。
function currentQueueTrack(state: PlayerState) {
  const transaction = activeResolveTransaction
  return resolving && transaction?.version === requestVersion && !transaction.committing
    ? transaction.previousTrack
    : state.track
}
function unqueuedTracks(queue: Track[], tracks: Track[]) {
  const queued = new Set(queue.map(trackKey))
  return tracks.filter((item) => {
    const key = trackKey(item)
    if (queued.has(key)) return false
    queued.add(key)
    return true
  })
}
function placeAfterCurrent(queue: Track[], track: Track, currentId?: string) {
  const next = queue.findIndex((item) => trackKey(item) === currentId) + 1
  return [...queue.slice(0, next), track, ...queue.slice(next)]
}
function failPlayback(message: string) {
  startupDeadline = 0
  clearStallTimer()
  desiredPlaying = false
  resolving = false
  updateMediaSession(usePlayer.getState().track)
  set({ loading: false, recovering: false, playing: false, error: message })
  notify(message, 'error')
}
// 异常收尾必须同时撤销媒体所有权和实际音频，不能只把 store 标成暂停。
function discardMediaAfterFailure(element: HTMLAudioElement | undefined) {
  checkpointBookProgress()
  desiredPlaying = false
  expectedURL = ''
  streamRef = undefined
  mediaVersion = 0
  cancelAudioSpec()
  set({ audioSpec: null, resolvedQuality: null })
  pendingSeek = undefined
  stopPlayClock()
  if (!element) return
  try {
    element.pause()
  } catch {
    // pause 本身也可能抛出；仍需解除媒体地址。
  }
  try {
    element.removeAttribute('src')
    element.load()
  } catch {
    // 清理失败不遮蔽原始错误，已撤销的媒体事件也不能重启播放器。
  }
}
function armStallTimer() {
  // 同一段缓冲的重复 waiting 不能不断延长等待。暂停、切歌或真正起播时释放悬挂的 play()。
  if (stall) return stall
  const version = requestVersion
  let finish!: () => void
  const done = new Promise<void>((resolve) => {
    finish = resolve
  })
  const standby = streamRef?.mode === 'standby'
  const wait = streamRef?.mode === 'reload' ? 2500 : standby ? 3500 : startupWait
  const delay = startupDeadline
    ? Math.min(wait, startupDeadline - performance.now())
    : standby
      ? startupWait
      : bufferingWait
  const timer = setTimeout(
    () => {
      clearStallTimer()
      if (version === requestVersion && desiredPlaying && activeMedia()) recoverMedia()
    },
    Math.max(0, delay),
  )
  stall = { timer, done, finish }
  return stall
}
function restorePosition() {
  if (!audio || !pendingSeek || pendingSeek.version !== requestVersion || !activeMedia()) return
  const { value: position, explicit } = pendingSeek
  const duration =
    Number.isFinite(audio.duration) && audio.duration > 0 ? audio.duration : usePlayer.getState().duration
  try {
    audio.currentTime = Math.max(0, Math.min(position, duration || position))
    pendingSeek = undefined
    set({ position: audio.currentTime, ...(duration > 0 ? { duration } : {}) })
    if (explicit) checkpointBookProgress('seek')
  } catch {
    // 个别浏览器在 metadata 之后、canplay 之前仍不可 seek；下一次 canplay 再应用。
  }
}
let mediaSessionTrack: Track | null = null
const mediaActions: Partial<Record<MediaSessionAction, MediaSessionActionHandler>> = {
  play: () => player.resume(),
  pause: () => player.pause(),
  previoustrack: () => {
    if (trackKey(mediaSessionTrack) === trackKey(usePlayer.getState().track)) player.previous()
    else void player.next(-1)
  },
  nexttrack: () => player.next(),
  seekto: ({ seekTime }) => {
    // 系统仍展示旧曲时，网页已能拖动候选曲目；两者的进度不能混用。
    if (
      typeof seekTime === 'number' &&
      mediaSessionTrack &&
      trackKey(mediaSessionTrack) === trackKey(usePlayer.getState().track)
    )
      player.seek(seekTime)
  },
}
function updateMediaSession(track: Track | null, playing = false) {
  const session = navigator.mediaSession
  if (!session) return
  try {
    session.playbackState = !track ? 'none' : playing ? 'playing' : 'paused'
  } catch {
    // 有些 WebView 只能设置曲目信息。
  }
  if (track === mediaSessionTrack) return
  const hadTrack = !!mediaSessionTrack
  mediaSessionTrack = track
  try {
    session.metadata =
      track &&
      new MediaMetadata({
        title: track.title,
        artist: track.artist,
        album: track.album,
      })
  } catch {
    // 不支持 MediaMetadata 时仍保留系统播放键。
  }
  if (hadTrack === !!track) return
  for (const action of Object.keys(mediaActions) as MediaSessionAction[]) {
    try {
      session.setActionHandler(action, track ? mediaActions[action]! : null)
    } catch {
      // 单个动作不受支持时，继续注册其它动作。
    }
  }
}
function applyAudioPreferences(element: HTMLAudioElement) {
  const { volume, playbackRate, muted } = usePlayer.getState()
  element.volume = volume
  element.muted = muted
  element.playbackRate = playbackRate
}
function getAudio() {
  if (audio) return audio
  const element = new Audio()
  audio = element
  element.preload = 'metadata'
  applyAudioPreferences(element)
  element.addEventListener('timeupdate', () => {
    if (activeMedia() && !pendingSeek && Number.isFinite(element.currentTime)) {
      const state = usePlayer.getState()
      // 部分手机从后台恢复或跳转后只上报了进度，按正在前进的真实媒体校正按钮。
      if (
        desiredPlaying &&
        !element.seeking &&
        (!state.playing || state.loading) &&
        element.currentTime > state.position &&
        element.readyState >= 2
      )
        playing()
      set({ position: element.currentTime })
      checkpointBookProgress('tick')
    }
  })
  element.addEventListener('durationchange', () => {
    if (activeMedia() && Number.isFinite(element.duration) && element.duration > 0)
      set({ duration: element.duration })
  })
  element.addEventListener('loadedmetadata', restorePosition)
  element.addEventListener('canplay', () => {
    restorePosition()
    if (activeMedia() && !desiredPlaying) set({ loading: false, recovering: false })
  })
  function playing() {
    if (element.paused || element.ended) return
    const transaction = oldMediaTransaction(element)
    if (transaction) {
      if (transaction.oldMediaInterrupted) {
        element.pause()
        return
      }
      // 解析时仍在响的是旧媒体；缓冲恢复只接续旧会话，不能给待解析的新歌记历史。
      transaction.oldMediaWaiting = false
      const session = transaction.previousOutcome
      if (session && !session.sent) startPlayClock(session)
      return
    }
    if (!activeMedia()) return
    if (!desiredPlaying) {
      element.pause()
      return
    }
    if (localPlaybackDiagnosis && element.error) return
    cancelLocalPlaybackDiagnosis()
    if (streamRef?.mode === 'reload') streamRef.mode = 'relay'
    startupDeadline = 0
    clearStallTimer()
    set({ playing: true, loading: false, recovering: false, error: null })
    const state = usePlayer.getState()
    const track = state.track
    updateMediaSession(track, true)
    if (!track) return
    const key = trackKey(track)
    const session = ensurePlayOutcomeSession(key, state.historyRecorded, state.historyGeneration)
    startPlayClock(session)
    const book = chapterContextId(track, queueBookId(track, state))
    if (book && getPreferences().rememberProgress)
      selectSyncedBookChapter(track, book, bookChapterPage(book, track.id))
    if (!state.historyRecorded && !session.historyReady) {
      const kind = historyKindFor(state.collectionId, state.trackIds, key)
      const contextId = kind === 'track' ? undefined : state.collectionId
      const directoryTitle = directoryIntent?.id === contextId ? directoryIntent?.title : undefined
      bindHistoryWrite(session, track, kind, contextId, directoryTitle)
    }
  }
  element.addEventListener('playing', playing)
  element.addEventListener('pause', () => {
    // 切换 src 时上一首的 pause 可能在下一首已播放后才送达。
    if (!element.paused) return
    const transaction = oldMediaTransaction(element)
    if (transaction) {
      transaction.oldMediaInterrupted = true
      if (transaction.switchingCurrentQuality && !element.ended && !element.error) {
        desiredPlaying = false
        updateMediaSession(transaction.previousTrack)
      }
    }
    checkpointBookProgress()
    stopPlayClock()
    if (activeMedia() && !element.ended && !element.error) {
      desiredPlaying = false
      cancelLocalPlaybackDiagnosis()
      startupDeadline = 0
      clearStallTimer()
      set({ playing: false, loading: false, recovering: false })
      updateMediaSession(usePlayer.getState().track)
    }
  })
  element.addEventListener('waiting', () => {
    // 复用同一个 audio，事件送达时新曲可能已经有足够的数据继续播放。
    if (element.paused || element.ended || element.readyState >= 3) return
    const transaction = oldMediaTransaction(element)
    if (!transaction && !activeMedia()) return
    stopPlayClock()
    if (transaction) transaction.oldMediaWaiting = true
    else if (desiredPlaying && !localPlaybackDiagnosis) {
      set({ loading: true })
      armStallTimer()
    }
  })
  element.addEventListener('ended', () => {
    const transaction = oldMediaTransaction(element)
    checkpointBookProgress('ended')
    if (transaction) {
      transaction.oldMediaInterrupted = true
      clearStallTimer()
      updateMediaSession(transaction.previousTrack)
      const { queue, mode, bookQueue } = usePlayer.getState()
      if (
        !transaction.switchingCurrentQuality ||
        !desiredPlaying ||
        (queue.length < 2 && !bookQueue && mode !== 'single')
      ) {
        flushPlayOutcome(true, transaction.previousOutcome)
        return
      }
      // 正在切换同曲音质时播完，取消未接管的解析，按原队列结算一次并续播。
      cancelSelection(transaction)
    }
    if (!activeMedia()) return
    updateMediaSession(usePlayer.getState().track)
    clearStallTimer()
    // 下一首可能在检查音源时直接返回，先结束当前曲目的播放状态。
    desiredPlaying = false
    set({ playing: false, loading: false, recovering: false })
    const { track, mode, bookQueue } = usePlayer.getState()
    flushPlayOutcome(true)
    if (mode === 'single' && !bookQueue) {
      // 单曲循环属于再次播放：重置历史标记与结局统计，重复强度才会累加。
      resetPlayOutcome(track)
      set({ historyRecorded: false, historyGeneration: undefined })
      player.seek(0)
      void resumeAudio()
    } else player.next(1, true)
  })
  element.addEventListener('error', () => {
    const transaction = oldMediaTransaction(element)
    if (transaction) {
      transaction.oldMediaInterrupted = true
      stopPlayClock()
      return
    }
    const code = element.error?.code
    if (!activeMedia() || resolving || !code || code === 1) return
    recoverMedia(code === 3 ? 'decode' : code === 4 ? 'format' : undefined)
  })
  return element
}
async function resumeAudio(version = requestVersion) {
  cancelLocalPlaybackDiagnosis()
  desiredPlaying = true
  if (!startupDeadline) startupDeadline = performance.now() + startupBudget
  if (!usePlayer.getState().playing) set({ loading: true, error: null })
  const wait = armStallTimer()
  try {
    await Promise.race([getAudio().play(), wait.done])
    if (stall === wait && version === requestVersion && desiredPlaying && activeMedia()) {
      startupDeadline = 0
      clearStallTimer()
      set({ playing: true, loading: false, recovering: false })
      updateMediaSession(usePlayer.getState().track, true)
    }
  } catch (error) {
    if (stall !== wait || version !== requestVersion || !desiredPlaying) return
    if (error instanceof DOMException && error.name === 'AbortError') return
    if (error instanceof DOMException && error.name === 'NotAllowedError') {
      failPlayback('浏览器暂停了自动播放，请点击播放继续。')
      resumeWithoutResolve = true
    } else if (!resolving)
      recoverMedia(error instanceof DOMException && error.name === 'NotSupportedError' ? 'format' : undefined)
  }
}

function cancelLocalPlaybackDiagnosis() {
  const controller = localPlaybackDiagnosis
  localPlaybackDiagnosis = undefined
  controller?.abort()
}

const audioProbeLimit = 64
type MediaFormatFailure = 'decode' | 'format'
async function localAudioFailure(response: Response, failure: MediaFormatFailure): Promise<string> {
  let reader: ReadableStreamDefaultReader<Uint8Array> | undefined
  try {
    switch (response.status) {
      case 401:
        return '登录已失效，请重新登录后播放本地歌曲。'
      case 403:
        return '无法访问这首本地歌曲，请检查目录访问权限。'
      case 404:
        return '找不到本地音频文件，请刷新本地音乐列表。'
      case 416:
        return '本地音频的文件范围已失效，请刷新本地音乐列表。'
    }
    if (response.type === 'opaqueredirect' || (response.status >= 300 && response.status < 400))
      return '本地音频请求被重定向，请重新打开乐屿后重试。'
    if (!response.ok) return `本地音频暂时无法读取（HTTP ${response.status}），请重试。`
    if (!response.headers.get('content-type')?.toLowerCase().startsWith('audio/'))
      return '本地音频服务返回了非音频内容，请刷新后重试。'
    const rangeError = '本地音频服务返回的文件范围异常，请刷新后重试。'
    let rangeSize: number | undefined
    if (response.status === 206) {
      const range = /^bytes 0-(\d+)\/(\d+|\*)$/i.exec(response.headers.get('content-range') ?? '')
      if (!range) return rangeError
      rangeSize = Number(range[1]) + 1
      if (rangeSize > audioProbeLimit || (range[2] !== '*' && Number(range[2]) < rangeSize)) return rangeError
    }
    if (!response.body) return '本地音频服务返回了空文件，请刷新本地音乐列表。'

    reader = response.body.getReader()
    const prefix = new Uint8Array(audioProbeLimit)
    let size = 0
    while (size < prefix.length) {
      const { done, value } = await reader.read()
      if (done) break
      const part = value.subarray(0, prefix.length - size)
      prefix.set(part, size)
      size += part.length
    }
    if (!size) return '本地音频服务返回了空文件，请刷新本地音乐列表。'
    if (rangeSize !== undefined && size !== rangeSize) return rangeError
    const firstCharacter = new TextDecoder().decode(prefix.subarray(0, size)).trimStart()[0]
    if (firstCharacter === '<' || firstCharacter === '{' || firstCharacter === '[')
      return '本地音频服务返回了非音频内容，请刷新后重试。'
    return failure === 'decode' ? '浏览器未能解码本地音频。' : '浏览器未能播放此本地音频文件。'
  } finally {
    void (reader ?? response.body)?.cancel().catch(() => undefined)
  }
}

async function diagnoseLocalPlayback(failure: MediaFormatFailure) {
  if (localPlaybackDiagnosis || !activeMedia()) return
  const controller = new AbortController()
  localPlaybackDiagnosis = controller
  const version = requestVersion
  const url = expectedURL
  const timeout = setTimeout(() => controller.abort(), 4000)
  startupDeadline = 0
  clearStallTimer()
  stopPlayClock()
  set({ playing: false, loading: true, recovering: false })
  let message: string
  try {
    const response = await fetch(url, {
      credentials: 'same-origin',
      cache: 'no-store',
      redirect: 'manual',
      headers: { Range: `bytes=0-${audioProbeLimit - 1}` },
      signal: controller.signal,
    })
    message = await localAudioFailure(response, failure)
  } catch {
    message = '暂时无法读取本地音频，请重试。'
  } finally {
    clearTimeout(timeout)
  }
  if (localPlaybackDiagnosis !== controller) return
  localPlaybackDiagnosis = undefined
  if (desiredPlaying && version === requestVersion && expectedURL === url && activeMedia())
    failPlayback(message)
}

function loadMedia(element: HTMLAudioElement, url: string, ref: MediaStreamRef | undefined) {
  element.src = url
  element.load()
  applyAudioPreferences(element)
  expectedURL = url
  streamRef = ref
  mediaVersion = requestVersion
}

function recoverMedia(mediaFormatFailure?: MediaFormatFailure) {
  const state = usePlayer.getState()
  if (!state.track || resolving) return
  if (state.localPlaybackId) {
    if (!desiredPlaying) return
    forgetLocalPlayback(state.localPlaybackId)
    const position = pendingSeek?.value ?? state.position
    discardMediaAfterFailure(audio)
    set({ localPlaybackId: null, playing: false, loading: false })
    // 已经提交的是原平台歌曲，回退只替换媒体，不能再匹配同一个坏文件或重复写历史。
    if (!guardOnlineOperation(state.track, 'play')) {
      failPlayback('本地文件不可用，请配置在线音源后重试。')
      return
    }
    void resolveTrack(state.track, {
      position,
      autoplay: true,
      reason: 'retry',
      fallbackFromLocal: true,
      sourceGuarded: true,
    })
    return
  }
  if (streamRef?.mode === 'reload') {
    // 临时引用过期不代表原音源或格式失效，按原请求档重新解析一次。
    streamRef = undefined
    if (desiredPlaying)
      void resolveTrack(state.track, {
        quality: state.quality,
        position: state.position,
        autoplay: true,
        reason: 'retry',
      })
    else discardMediaAfterFailure(audio)
    return
  }
  if (state.track.providerId === 'local') {
    if (!desiredPlaying || localPlaybackDiagnosis) return
    if (mediaFormatFailure) void diagnoseLocalPlayback(mediaFormatFailure)
    else failPlayback('无法读取本地歌曲，请检查挂载目录或刷新列表。')
    return
  }
  // 直连和中转使用同一条已验证地址。每次解析仅切换一次，不消耗换源次数或重新提交播放历史。
  if (
    streamRef?.mode === 'standby' &&
    audio &&
    activeMedia() &&
    desiredPlaying &&
    streamRef.expires > Date.now() &&
    (!startupDeadline || performance.now() < startupDeadline)
  ) {
    const ref = streamRef
    const position =
      pendingSeek?.value ??
      (Number.isFinite(audio.currentTime) && audio.currentTime > 0 ? audio.currentTime : state.position)
    clearStallTimer()
    stopPlayClock()
    mediaVersion = 0
    pendingSeek = { version: requestVersion, value: position, explicit: pendingSeek?.explicit }
    try {
      audio.pause()
      loadMedia(audio, streamURL(trackKey(state.track), ref.id), { ...ref, mode: 'relay' })
      set({ position, playing: false, loading: true })
      if (audio.readyState >= 1) restorePosition()
      void resumeAudio()
      return
    } catch {
      // WebView 同步拒绝切换媒体时，继续原有换源/降档流程。
      streamRef = undefined
    }
  }
  if (recoveryCount >= sourceRecoveryLimit || (startupDeadline && performance.now() >= startupDeadline)) {
    failPlayback('已尝试可用音源，仍无法播放。请重试或检查音源设置。')
    return
  }
  void resolveTrack(state.track, {
    quality: state.quality,
    position: state.position,
    autoplay: desiredPlaying,
    reason: 'recover',
    mediaFormatFailed: !!mediaFormatFailure,
  })
}

function playbackErrorMessage(error: unknown): string {
  const message = errorMessage(error)
  const resolution = error instanceof APIError ? error.resolution : undefined
  if (!resolution) return message
  if (resolution.stage === 'catalog') return `歌曲目录读取失败，尚未进入音源解析：${message}`
  if (resolution.attempts > 0) {
    const mode =
      resolution.autoSwitch === true
        ? '自动换源已开启，'
        : resolution.autoSwitch === false
          ? '自动换源已关闭，'
          : ''
    return `${mode}已尝试 ${resolution.attempts} 个音源：${message}`
  }
  return `${message}（尚未取得支持当前歌曲与音质的播放地址）`
}

function restorePreviousSelection(transaction: ResolveTransaction, seek?: PendingSeek) {
  const { rollbackState, previousMediaActive, previousURL } = transaction
  startupDeadline = 0
  clearStallTimer()
  cancelAudioSpec()
  playOutcomeSession = transaction.previousOutcome
  const previousMedia = previousMediaActive ? transaction.element : undefined
  const restorePlaying =
    transaction.previousDesiredPlaying &&
    !transaction.oldMediaInterrupted &&
    rollbackState.playing &&
    !!previousMedia &&
    !previousMedia.paused &&
    !previousMedia.ended
  desiredPlaying = restorePlaying
  expectedURL = previousMediaActive ? previousURL : ''
  mediaVersion = previousMediaActive ? requestVersion : 0
  pendingSeek = previousMediaActive ? seek : undefined
  // 只还原本次解析暂存的字段，保留队列编辑和当前媒体进度。
  set({
    track: rollbackState.track,
    historyRecorded: rollbackState.historyRecorded,
    historyGeneration: rollbackState.historyGeneration,
    localPlaybackId: rollbackState.localPlaybackId,
    resolvedTrack: rollbackState.resolvedTrack,
    requestedQuality: rollbackState.requestedQuality,
    quality: rollbackState.quality,
    resolvedQuality: rollbackState.resolvedQuality,
    audioSpec: rollbackState.audioSpec,
    mediaRequestQuality: rollbackState.mediaRequestQuality,
    availableQualities: rollbackState.availableQualities,
    sourceId: rollbackState.sourceId,
    attemptedSources: rollbackState.attemptedSources,
    error: rollbackState.error,
    playing: restorePlaying,
    loading: restorePlaying && transaction.oldMediaWaiting,
    recovering: restorePlaying && rollbackState.recovering,
    position:
      pendingSeek?.value ??
      (previousMedia && Number.isFinite(previousMedia.currentTime)
        ? previousMedia.currentTime
        : rollbackState.position),
    duration:
      previousMedia && Number.isFinite(previousMedia.duration) && previousMedia.duration > 0
        ? previousMedia.duration
        : rollbackState.duration,
  })
  if (restorePlaying && transaction.oldMediaWaiting) armStallTimer()
}

function cancelSelection(transaction: ResolveTransaction) {
  requestVersion++
  resolving = false
  activeController?.abort()
  activeController = undefined
  activeResolveTransaction = undefined
  restorePreviousSelection(transaction)
}

function changeDirectoryIntent(next?: DirectoryIntent) {
  cancelStartupPlayback()
  const previous = directoryIntent
  if (previous === next) return
  directoryIntent = next
  previous?.controller.abort()
  const transaction = activeResolveTransaction
  if (
    previous &&
    transaction?.directory === previous &&
    transaction.version === requestVersion &&
    !transaction.committing
  ) {
    // 目录缓存可以继续填充，已开始但尚未提交的媒体解析须立即撤销。
    cancelSelection(transaction)
  }
  if (directoryIntent === next) set({ pendingCollectionId: next?.id ?? null })
}
function cancelStartupPlayback() {
  startupHandled = true
  startupRecents?.abort()
}

type ResolveOptions = {
  stream?: ReloadStream
  quality?: string
  position: number
  autoplay: boolean
  reason: 'track' | 'quality' | 'retry' | 'recover'
  mediaFormatFailed?: boolean
  sourceGuarded?: boolean
  fallbackFromLocal?: boolean
  directory?: DirectoryIntent
  rollbackState?: PlayerState
  commitSelection?: CommitSelection
  explicitPosition?: boolean
}
const tierTimedOut = new Error('音源解析超时，请重试或切换音源。')

async function requestPlayInfo(
  track: Track,
  transport: AudioTransport,
  quality: string,
  signal: AbortSignal,
  excluded: string[],
  timeoutMs?: number,
  afterMaster = false,
) {
  const query = new URLSearchParams({ quality })
  if (transport !== 'direct') query.set('stream', '1')
  if (!track.bookAlbumId && !isDemoTrack(track) && playbackRank(quality) >= 2) {
    // 给响应返回和提交预留余量，避免超时先于后端返回已验证的保底地址。
    query.set('tierMs', String(Math.max(1, Math.floor((timeoutMs ?? playbackQualityTimeout) - 250))))
    if (afterMaster && quality === 'flac24bit') query.set('afterMaster', '1')
  }
  if (excluded.length) query.set('excludeSources', excluded.join(','))
  // 原 play-info handler 已承接音质与换源参数，不探测别名或吞掉真实解析错误。
  const request = (owner: AbortSignal) =>
    api<PlayInfo>(`/tracks/${idPath(trackKey(track))}/play-info?${query}`, {
      signal: owner,
    })
  if (timeoutMs === undefined) return request(signal)
  signal.throwIfAborted()
  if (timeoutMs <= 0) throw tierTimedOut
  const tier = new AbortController()
  let timer: ReturnType<typeof setTimeout> | undefined
  let abort!: () => void
  const boundary = new Promise<never>((_, reject) => {
    abort = () => {
      reject(signal.reason)
      tier.abort(signal.reason)
    }
    signal.addEventListener('abort', abort, { once: true })
    timer = setTimeout(() => {
      reject(tierTimedOut)
      tier.abort(tierTimedOut)
    }, timeoutMs)
  })
  try {
    return await Promise.race([boundary, request(tier.signal)])
  } finally {
    clearTimeout(timer)
    signal.removeEventListener('abort', abort)
  }
}

function cancelAudioSpec() {
  audioSpecController?.abort()
  audioSpecController = undefined
}

async function readAudioSpec(track: Track, id: PlayInfo['audioSpecId'], version: number) {
  if (typeof id !== 'string' || !id || id.length > 256 || version !== requestVersion || !activeMedia()) return
  const controller = new AbortController()
  audioSpecController = controller
  try {
    const { audioSpec } =
      (await api<{ audioSpec?: AudioSpec }>(
        `/tracks/${idPath(trackKey(track))}/audio-spec?ref=${encodeURIComponent(id)}`,
        { signal: controller.signal, timeoutMs: 4_000 },
      )) ?? {}
    if (controller.signal.aborted || version !== requestVersion || !activeMedia()) return
    const measured = measuredPlaybackAudio(audioSpec, usePlayer.getState().resolvedQuality)
    if (measured) set(measured)
  } catch {
    // 规格探测可选，网络或格式不支持时保留音源明确上报的档位。
  } finally {
    if (audioSpecController === controller) audioSpecController = undefined
  }
}

function cachedPlaybackSourceState() {
  const cached = queryClient.getQueryState<SourcesState>(SOURCES_QUERY_KEY)
  if (
    Array.isArray(cached?.data?.items) &&
    !cached.isInvalidated &&
    Date.now() - cached.dataUpdatedAt < 30_000
  )
    return cached.data
}
async function playbackSourceState(signal: AbortSignal, timeoutMs = 2_500) {
  const snapshot = await api<SourcesState>('/sources', { signal, timeoutMs }).catch(() => undefined)
  if (Array.isArray(snapshot?.items)) return snapshot
}

async function localPlayback(track: Track, signal: AbortSignal) {
  if (!/^local:[0-9a-f]{64}$/.test(track.id)) throw new Error('本地歌曲标识无效。')
  const path = '/local-music/' + idPath(track.id)
  const item = await api<Track & { audioSpec?: AudioSpec }>(path, { signal })
  if (item.id !== track.id || item.providerId !== 'local') throw new Error('本地歌曲已经变更，请刷新列表。')
  return localMedia(track.id, item)
}

function localMedia(trackId: string, item: LocalMatch) {
  // 同源媒体只允许由可信路由和已核实的文件 ID 构造，不接受外部音源返回的同源地址。
  const url = new URL(apiURL('/local-music/' + idPath(item.id) + '/audio'), window.location.origin).href
  const info: PlayInfo = { trackId, url, mimeType: '', direct: true, audioSpec: item.audioSpec }
  return {
    info,
    url,
    tier: 'standard',
    preferred: 'standard',
    failedSources: [] as string[],
    declared: undefined,
  }
}

function streamURL(trackId: string, ref: string) {
  return new URL(apiURL(`/tracks/${idPath(trackId)}/stream?ref=${ref}`), window.location.origin).href
}

async function onlinePlayback(
  track: Track,
  transport: AudioTransport,
  options: ResolveOptions,
  snapshot: PlayerState,
  controller: AbortController,
  version: number,
  playbackDeadline: number,
) {
  const key = trackKey(track)
  const stream = options.stream
  if (stream && transport !== 'direct') {
    // 只从已校验的歌曲 ID 和短期引用构造本站路径，不接受缓存中的任意 URL。
    const url = streamURL(key, stream.id)
    const info: PlayInfo = {
      trackId: key,
      direct: true,
      url,
      mimeType: '',
      streamId: stream.id,
      quality: stream.resolvedQuality,
      qualityReported: true,
      audioSpec: stream.audioSpec,
      sourceId: stream.sourceId,
      resolvedTrack: stream.resolvedTrack,
    }
    set({ autoSwitchSource: stream.autoSwitchSource })
    return {
      info,
      url,
      tier: stream.tier,
      failedSources: [] as string[],
      preferred: snapshot.quality,
      declared: undefined,
    }
  }
  const settingsRequest = api<Pick<Settings, 'defaultQuality' | 'autoSwitchSource'>>('/settings', {
    signal: controller.signal,
  })
  const startingQuality = options.quality ?? (getPreferences().preferMaster ? 'master' : undefined)
  const expectedTier =
    options.reason === 'recover' ? (snapshot.mediaRequestQuality ?? startingQuality) : startingQuality
  // 母带别名需核对真实声明。与最新设置一起读取，减少起播前串行往返。
  const sourceRequest =
    expectedTier === 'master' && !options.mediaFormatFailed && !cachedPlaybackSourceState()
      ? playbackSourceState(controller.signal)
      : undefined
  const settings = await settingsRequest
  if (version !== requestVersion) return
  const preferred =
    options.quality ??
    (getPreferences().preferMaster
      ? 'master'
      : isPlaybackQuality(settings.defaultQuality)
        ? settings.defaultQuality
        : 'standard')
  const autoSwitchSource = settings.autoSwitchSource === true
  set({ requestedQuality: preferred, autoSwitchSource })

  const currentTier = options.reason === 'recover' ? (snapshot.mediaRequestQuality ?? preferred) : preferred
  let declared = cachedPlaybackSourceState()
  let checkedLossless = false
  if (currentTier === 'master' && !declared && !options.mediaFormatFailed) {
    declared = await (sourceRequest ?? playbackSourceState(controller.signal))
    checkedLossless = true
  }
  if (version !== requestVersion) return
  controller.signal.throwIfAborted()
  const formats = declared
    ? declaredLosslessFormats(declared, track, autoSwitchSource)
    : (track.qualities ?? [])
  const availableFormats = options.reason === 'recover' ? [...formats, currentTier] : formats
  const ladder =
    options.reason !== 'quality' || (currentTier === 'master' && !isDemoTrack(track) && !track.bookAlbumId)
  let levels = ladder
    ? playbackQualityLevels(currentTier, availableFormats)
    : playbackQualityGroup(currentTier) === 'flac'
      ? losslessPlaybackFormats(currentTier, availableFormats)
      : [currentTier]
  if (ladder && declared && !track.bookAlbumId && !isDemoTrack(track)) {
    levels = declaredPlaybackLevels(levels, declared, track, autoSwitchSource)
  }
  const master =
    levels.includes('master') && declared ? masterCandidates(declared, track, autoSwitchSource) : null
  if (ladder && master?.available === false && levels.length > 1)
    levels = levels.filter((tier) => tier !== 'master')
  const canLowerFormat = options.mediaFormatFailed && levels.some((tier) => tier !== currentTier)
  // 浏览器明确报告格式不能解码时，允许原音源以更低档位重新解析。
  if (canLowerFormat) levels = levels.filter((tier) => tier !== currentTier)
  let failedSources: string[] = []
  if (options.reason === 'recover') {
    const failed = sourceIDs([...snapshot.attemptedSources, snapshot.sourceId])
    if (autoSwitchSource && !canLowerFormat && levels[0] === currentTier) failedSources = failed
    if (!canLowerFormat && (!autoSwitchSource || failed.length === 0)) {
      if (legacyRefreshCount >= 1) throw new Error('媒体暂不可用或不支持此格式。请重试或检查音源设置。')
      legacyRefreshCount++
    }
    recoveryCount++
  }
  // 手选母带可退到仍有提升的 Hi-Res / 无损，但不为一次升级把正在播放的媒体换成更低档。
  const previousRank = options.reason === 'quality' ? playbackRank(snapshot.resolvedQuality) : 0
  if (options.reason === 'quality' && currentTier === 'master') {
    levels = levels.filter((q) => q === 'master' || playbackRank(q) > Math.max(previousRank, 2))
    if (!levels.length) throw new Error('没有更高音质的可用音源。')
  }
  const splitTiers = ladder && levels.length > 1
  // 演示服务只接受 standard。先保留现有请求，遇到明确拒绝才切回演示格式。
  let level = 0
  let firstPlayableTier = true
  let budgetTier: string | undefined
  let tierDeadline = 0
  let best: { info: PlayInfo; url: string; tier: string; failedSources: string[]; rank: number } | undefined
  let info: PlayInfo
  let url: string
  for (;;) {
    const tier = levels[level]!
    if (best && best.rank >= playbackRank(tier)) break
    const excluded = sourceIDs([...failedSources, ...(tier === 'master' ? (master?.excluded ?? []) : [])])
    if (splitTiers && budgetTier !== tier) {
      const now = performance.now()
      tierDeadline = now + qualityTierBudget(playbackDeadline - now, levels.length - level, firstPlayableTier)
      budgetTier = tier
    }
    try {
      info = await requestPlayInfo(
        track,
        transport,
        tier,
        controller.signal,
        excluded,
        splitTiers ? tierDeadline - performance.now() : undefined,
        preferred === 'master',
      )
    } catch (error) {
      if (version !== requestVersion) return
      controller.signal.throwIfAborted()
      const locallyTimedOut = error === tierTimedOut
      if (!locallyTimedOut && !tierUnavailable(error)) throw error
      // 无此档且未调用脚本时，首轮等待时间留给真正能解析的档位。
      if (
        locallyTimedOut ||
        !(error instanceof APIError) ||
        (error.resolution?.attempts ?? (error.code === 'unsupported_quality' ? 0 : 1)) > 0
      )
        firstPlayableTier = false
      if (isDemoTrack(track) && options.reason !== 'quality' && tier !== 'standard') {
        levels = ['standard']
        level = 0
        failedSources = []
        continue
      }
      // 目录缓存可能落后于音源设置。仅在已知的无损格式都失败时，补读一次源声明。
      if (
        !checkedLossless &&
        !locallyTimedOut &&
        playbackQualityGroup(tier) === 'flac' &&
        !levels.slice(level + 1).some((next) => playbackQualityGroup(next) === 'flac')
      ) {
        checkedLossless = true
        const sourceBudget = splitTiers ? Math.min(2_500, (playbackDeadline - performance.now()) / 4) : 2_500
        if (sourceBudget > 0) declared = await playbackSourceState(controller.signal, sourceBudget)
        if (version !== requestVersion) return
        controller.signal.throwIfAborted()
        if (declared) {
          const added = declaredLosslessFormats(declared, track, autoSwitchSource).filter(
            (format) => !levels.includes(format) && !(canLowerFormat && format === currentTier),
          )
          levels.splice(level + 1, 0, ...added)
        }
      }
      if (level + 1 >= levels.length) {
        if (best) break
        throw error
      }
      level++
      // 失败源可能有可用的低一档流。母带和同档失败的排除都只属于原档。
      failedSources = []
      continue
    }
    if (version !== requestVersion) return
    if (info.sourceId && excluded.includes(info.sourceId))
      throw new Error('音源未切换成功，请检查可用音源后重试。')
    // HTTPS 页面不能播放 HTTP。只在混合内容错误时排除已返回的源。
    try {
      url = validatePlayInfo(info, key)
      if (transport === 'relay') {
        if (!validStreamId(info.streamId))
          throw new Error('未取得服务器中转地址，请检查服务端版本或切换音频传输方式。')
        url = streamURL(key, info.streamId)
      }
      const rank = playbackRank(info.verifiedTier)
      if ((!rank && !best) || rank >= playbackRank(tier))
        return { info, url, tier, failedSources, preferred, declared }
      if (
        !best ||
        rank > best.rank ||
        (rank === best.rank && (info.audioSpec?.bitrateKbps ?? 0) > (best.info.audioSpec?.bitrateKbps ?? 0))
      ) {
        best = { info, url, tier, failedSources, rank }
      }
      if (++level >= levels.length) break
      firstPlayableTier = false
      failedSources = []
    } catch (error) {
      const attempted = sourceIDs([...failedSources, ...completedSources(info), info.sourceId])
      if (
        !(error instanceof MediaPolicyError) ||
        error.code !== 'mixed_content' ||
        !autoSwitchSource ||
        !info.sourceId ||
        attempted.length <= failedSources.length ||
        recoveryCount >= sourceRecoveryLimit
      )
        throw error
      recoveryCount++
      failedSources = attempted
      set({ recovering: true, attemptedSources: attempted })
    }
  }

  if (!best || (options.reason === 'quality' && best.rank <= Math.max(previousRank, 2)))
    throw new Error('没有更高音质的可用音源。')
  return { ...best, preferred, declared }
}

async function resolveTrack(track: Track, options: ResolveOptions): Promise<ResolveResult> {
  const tryLocal =
    (options.reason === 'track' || options.reason === 'retry') &&
    !options.fallbackFromLocal &&
    canMatchLocal(track)
  if (!tryLocal && !options.sourceGuarded && !guardOnlineOperation(track, 'play')) {
    if (options.reason === 'recover') player.pause()
    return 'source-required'
  }
  const snapshot = usePlayer.getState()
  // 前一次解析只发布了候选曲目，真实媒体仍属于它保存的已提交选择。
  // 连续切歌必须继承这份基线，不能把临时 track / 空 URL 当作可回滚状态。
  const previousTransaction =
    resolving && activeResolveTransaction?.version === requestVersion && !activeResolveTransaction.committing
      ? activeResolveTransaction
      : undefined
  const previousURL = previousTransaction?.previousURL ?? expectedURL
  const previousMediaActive = previousTransaction?.previousMediaActive ?? activeMedia()
  const previousDesiredPlaying = previousTransaction?.previousDesiredPlaying ?? desiredPlaying
  const rollbackState = previousTransaction?.rollbackState ?? options.rollbackState ?? snapshot
  const commitSelection = options.commitSelection ?? previousTransaction?.commitSelection
  const key = trackKey(track)
  const previousKey = trackKey(rollbackState.track)
  const switchingCurrentQuality =
    options.reason === 'quality' && previousMediaActive && !commitSelection && previousKey === key
  const version = ++requestVersion
  const transaction: ResolveTransaction = {
    version,
    directory: options.directory,
    rollbackState,
    previousTrack: rollbackState.track,
    commitSelection,
    deletedTrackIds: previousTransaction?.deletedTrackIds,
    element: audio,
    previousURL,
    previousMediaActive,
    previousDesiredPlaying,
    previousOutcome: previousTransaction?.previousOutcome ?? playOutcomeSession,
    switchingCurrentQuality,
    oldMediaWaiting: previousTransaction?.oldMediaWaiting ?? rollbackState.loading,
    oldMediaInterrupted: previousTransaction?.oldMediaInterrupted ?? false,
    committing: false,
  }
  activeResolveTransaction = transaction
  activeController?.abort()
  cancelAudioSpec()
  cancelLocalPlaybackDiagnosis()
  const controller = new AbortController()
  const now = performance.now()
  // 自动恢复沿用本次起播预算，避免每个音源重新等待完整的解析和加载超时。
  if (options.reason !== 'recover' || !startupDeadline) startupDeadline = now + startupBudget
  const playbackDeadline = Math.min(startupDeadline, now + playbackQualityTimeout)
  activeController = controller
  const timeout = setTimeout(
    () => controller.abort(new DOMException('解析超时', 'TimeoutError')),
    Math.min(resolveTimeout, startupDeadline - now),
  )
  let element: HTMLAudioElement | undefined
  let phase: 'prepare' | 'resolve' | 'media' = 'prepare'
  clearStallTimer()
  desiredPlaying = options.autoplay
  resolving = true
  resumeWithoutResolve = false
  mediaVersion = 0
  // 优先保留显式拖动或尚未应用的断点。
  pendingSeek = switchingCurrentQuality
    ? pendingSeek && { ...pendingSeek, version }
    : {
        version,
        value: options.position,
        explicit:
          options.explicitPosition ||
          !!(previousTransaction?.commitSelection && !options.commitSelection && pendingSeek?.explicit),
      }
  expectedURL = ''
  set({
    track,
    loading: true,
    recovering: options.reason === 'recover',
    playing: false,
    error: null,
    position: options.position,
    duration: options.reason === 'track' ? track.duration : snapshot.duration,
    requestedQuality: options.quality ?? 'standard',
    ...(options.reason === 'track'
      ? {
          localPlaybackId: null,
          resolvedTrack: null,
          resolvedQuality: null,
          audioSpec: null,
          mediaRequestQuality: null,
          sourceId: null,
          attemptedSources: [],
          availableQualities: availableQualities(track),
        }
      : {}),
  })
  try {
    element = getAudio()
    // 切歌时取消旧曲等待中的起播，避免新地址解析期间旧曲突然出声。
    // 正常播放和切换音质仍保留原媒体，解析失败时可回退。
    if (
      options.reason === 'track' &&
      previousMediaActive &&
      previousKey !== key &&
      transaction.oldMediaWaiting &&
      !transaction.oldMediaInterrupted
    ) {
      transaction.oldMediaInterrupted = true
      element.pause()
    }
    phase = 'resolve'
    const candidate = tryLocal ? await findLocalPlayback(track, controller.signal) : undefined
    if (version !== requestVersion) return 'cancelled'
    controller.signal.throwIfAborted()
    const matched = candidate && canMatchLocal(track) ? candidate : undefined
    if (tryLocal && !matched && !guardOnlineOperation(track, 'play')) {
      resolving = false
      restorePreviousSelection(transaction)
      return 'source-required'
    }
    const transport =
      matched || track.providerId === 'local' || isDemoTrack(track) ? 'direct' : getAudioTransport()
    const selected = matched
      ? localMedia(track.id, matched)
      : track.providerId === 'local'
        ? await localPlayback(track, controller.signal)
        : await onlinePlayback(track, transport, options, snapshot, controller, version, playbackDeadline)
    if (!selected || version !== requestVersion) return 'cancelled'
    controller.signal.throwIfAborted()
    const { info, url, tier, failedSources, preferred, declared } = selected
    const position =
      pendingSeek?.value ??
      (switchingCurrentQuality && Number.isFinite(element.currentTime)
        ? element.currentTime
        : options.position)
    checkpointBookProgress()
    phase = 'media'
    transaction.committing = true
    pendingSeek = { version, value: position, explicit: pendingSeek?.explicit }
    transaction.commitSelection?.(transaction.deletedTrackIds)
    element.pause()
    const reported = resolvedPlaybackQuality(info, track, declared)
    const measured = measuredPlaybackAudio(info.audioSpec, reported)
    const resolvedQuality = measured?.resolvedQuality ?? reported
    // 服务端为“自动”选中的请求档仅供换源/降档使用，播放音质仍由独立的实际字段判定。
    const mediaTier =
      tier === 'standard' && !isDemoTrack(track) && isPlaybackQuality(info.quality) ? info.quality : tier
    // 与服务端的一小时引用寿命一致。连续刷新不能延长同一引用的有效期。
    const ref: MediaStreamRef | undefined =
      transport !== 'direct' && validStreamId(info.streamId)
        ? {
            id: info.streamId,
            mode: options.stream ? 'reload' : transport === 'auto' ? 'standby' : 'relay',
            expires:
              options.stream?.expires ??
              Math.min(Date.now() + 3600000, Date.parse(info.expiresAt ?? '') || Infinity),
          }
        : undefined
    loadMedia(element, url, ref)
    set({
      position,
      quality: preferred,
      requestedQuality: preferred,
      mediaRequestQuality: mediaTier,
      resolvedQuality,
      audioSpec: measured?.audioSpec ?? null,
      localPlaybackId: matched?.id ?? null,
      resolvedTrack: info.resolvedTrack ?? null,
      sourceId: typeof info.sourceId === 'string' ? info.sourceId : null,
      attemptedSources: sourceIDs([...failedSources, ...completedSources(info)]),
      availableQualities: availableQualities(track, info),
    })
    updateMediaSession(track)
    resolving = false
    if (!measured) void readAudioSpec(track, info.audioSpecId, version)
    if (element.readyState >= 1) restorePosition()
    if (desiredPlaying) await resumeAudio(version)
    else {
      startupDeadline = 0
      set({ playing: false, loading: false, recovering: false })
    }
    return 'resolved'
  } catch (error) {
    if (version !== requestVersion) return 'cancelled'
    resolving = false
    const message = controller.signal.aborted
      ? '歌曲解析超时，请重试。'
      : phase !== 'resolve'
        ? '播放器初始化失败，请刷新页面重试。'
        : playbackErrorMessage(error)
    if (handleSourceRequiredError(error, 'play')) {
      restorePreviousSelection(transaction, switchingCurrentQuality ? pendingSeek : undefined)
      if (element && element.readyState >= 1) restorePosition()
      return 'source-required'
    }
    // 切换音质失败可恢复同一首歌的旧媒体；不能把失败的新音质标成成功。
    if (element && switchingCurrentQuality) {
      transaction.committing = true
      try {
        restorePreviousSelection(transaction, pendingSeek)
        // 地址未换时直接恢复状态，避免暂停和重新加载正在响的媒体。
        if (phase === 'media') {
          element.pause()
          element.src = previousURL
          element.load()
          applyAudioPreferences(element)
        }
        if (element.readyState >= 1) restorePosition()
        if (phase === 'media' && previousDesiredPlaying && !transaction.oldMediaInterrupted)
          await resumeAudio(version)
        if (version !== requestVersion) return 'cancelled'
        if (!usePlayer.getState().playing && !usePlayer.getState().error)
          set({ error: '切换音质失败，已保留原音质。' })
        notify(`切换音质失败：${message}`, 'error')
      } catch {
        // 恢复旧媒体也可能被WebView拒绝，不能从错误处理分支再泄露Promise拒绝。
        discardMediaAfterFailure(element)
        failPlayback('播放器无法恢复媒体，请刷新页面重试。')
      }
    } else {
      // 普通失败沿用旧行为：新解析失败时停止旧媒体；只有源必需错误才保留当前播放。
      discardMediaAfterFailure(element)
      failPlayback(message)
      // 普通失败保留选中失败曲目的既有行为；无源错误不提交选择。
      transaction.committing = true
      transaction.commitSelection?.(transaction.deletedTrackIds)
    }
    return 'failed'
  } finally {
    clearTimeout(timeout)
    controller.abort()
    if (activeController === controller) activeController = undefined
    if (activeResolveTransaction === transaction) activeResolveTransaction = undefined
  }
}

async function requestDirectory(
  intent: DirectoryIntent,
  load: (signal: AbortSignal) => Promise<Track[]>,
  messages: DirectoryMessages,
  select: (tracks: Track[]) => Promise<void>,
) {
  if (
    directoryIntent?.id === intent.id &&
    directoryIntent.startId === intent.startId &&
    directoryIntent.bookMode === intent.bookMode &&
    directoryIntent.continuation === intent.continuation
  )
    return
  changeDirectoryIntent(intent)
  try {
    const tracks = await load(intent.controller.signal)
    if (directoryIntent !== intent) return
    if (tracks.length || intent.continuation) await select(tracks)
    else notify(messages.empty, 'error')
  } catch (error) {
    if (directoryIntent === intent) notify(`${messages.error}：${errorMessage(error)}`, 'error')
  } finally {
    if (directoryIntent === intent) changeDirectoryIntent()
  }
}

async function playCollectionSelection(
  collectionId: string,
  tracks: Track[],
  start?: Track,
  bookMode?: BookMode,
  directory?: DirectoryIntent,
) {
  const isBook = isAudiobookCollection(collectionId)
  const startRequested = !!start || !!directory?.startId
  const selected = startRequested
    ? directory
      ? start
      : tracks.find((track) => trackKey(track) === trackKey(start))
    : tracks[0]
  if (!selected) {
    if (startRequested) notify('未在目录中找到所选条目，请刷新后重试。', 'error')
    return
  }
  if (!canMatchLocal(selected) && !guardOnlineOperation(selected, 'batch')) return
  const state = usePlayer.getState()
  const selectedKey = trackKey(selected)
  const bookQueue = isBook && directory?.bookWindow ? 'window' : undefined
  if (
    startRequested &&
    !bookMode &&
    state.collectionId === collectionId &&
    (!isBook || state.bookQueue === 'full') &&
    state.queue.some((track) => trackKey(track) === selectedKey)
  ) {
    return player.play(selected, undefined, { preserveCollection: true, directory })
  }
  if (bookMode !== 'resume' || !isBook) {
    return player.play(selected, tracks, {
      collectionId,
      directory,
      bookQueue,
      restart: bookMode === 'restart',
    })
  }

  const current = currentQueueTrack(state)
  const sameBook = current && chapterContextId(current, queueBookId(current, state)) === collectionId
  const live = sameBook && activeMedia()
  const checkpoint = getPreferences().rememberProgress
    ? sameBook
      ? readBookChapterPoint(current.id, collectionId)
      : readBookResumePoint(collectionId)
    : undefined
  const targetId = sameBook ? current.id : (checkpoint?.track.id ?? selected.id)
  const index = tracks.findIndex((track) => track.id === targetId)
  if (index === -1) {
    notify('未在目录中找到上次收听的章节，请刷新后重试。', 'error')
    return
  }
  const completed = live ? audio!.ended : checkpoint && bookCheckpointCompleted(checkpoint)
  const target = tracks[index + Number(!!completed)]
  if (!target) {
    if (bookQueue === 'window' && directory) {
      const following = await loadFollowingBookEpisodes(
        collectionId,
        tracks[index]!.id,
        tracks,
        directory.controller.signal,
      )
      if (directoryIntent !== directory) return
      const next = following.tracks[0]
      if (next)
        return player.play(next, [...tracks, ...following.tracks], {
          collectionId,
          directory,
          bookQueue: following.hasMore ? 'window' : 'full',
        })
    }
    notify('这本书已听完')
    return
  }
  if (live && !completed) {
    if (state.bookQueue !== 'full') {
      const queue = unqueuedTracks([], tracks)
      set({
        queue,
        collectionId,
        trackIds: queue.map(trackKey),
        bookQueue: bookQueue ?? 'full',
        nextTrackIds: [],
      })
    }
    if (!state.playing) await resumeAudio()
    return
  }
  return player.play(target, tracks, {
    collectionId,
    directory,
    bookQueue,
    position: sameBook && !completed ? state.position : undefined,
  })
}

function restoredChapterCompleted(state: PlayerState) {
  const { track, collectionId, bookQueue, error } = state
  if (!track || !collectionId || !bookQueue || error) return false
  if (activeMedia()) return !!audio?.ended
  if (!getPreferences().rememberProgress) return false
  const point = readBookChapterPoint(track.id, collectionId)
  return !!point && bookCheckpointCompleted(point)
}

async function loadFollowingBookEpisodes(
  id: string,
  chapterId: string,
  knownTracks: Track[],
  signal: AbortSignal,
) {
  const current = await findBookChapter(id, chapterId, signal)
  if (!current) throw new Error('未找到当前章节，请重新打开目录后重试。')
  const known = new Set(knownTracks.map(trackKey))
  let hasMore = false
  const tracks = await loadBookEpisodes(
    current,
    signal,
    (page) => {
      const items = page.tracks ?? []
      const start = page.page === current.page ? items.findIndex((track) => track.id === chapterId) + 1 : 0
      hasMore = page.page * page.pageSize < page.total
      return items.slice(start).some((track) => !known.has(trackKey(track)))
    },
    current.page,
  )
  const index = tracks.findIndex((track) => track.id === chapterId)
  if (index === -1) throw new Error('未找到当前章节，请重新打开目录后重试。')
  const following = tracks.slice(index + 1).filter((track) => !known.has(trackKey(track)))
  if (!following.length && hasMore) throw new Error('目录未返回新的章节，请重新打开目录后重试。')
  return { tracks: following, hasMore }
}

function continueBookWindow(state: PlayerState, chapter: Track, automatic: boolean) {
  if (!state.collectionId || directoryIntent) return
  const intent: DirectoryIntent = {
    id: state.collectionId,
    title: chapter.album || chapter.title,
    controller: new AbortController(),
    startId: chapter.id,
    continuation: true,
  }
  const key = trackKey(chapter)
  let hasMore = false
  return requestDirectory(
    intent,
    async (signal) => {
      const following = await loadFollowingBookEpisodes(intent.id, chapter.id, state.queue, signal)
      hasMore = following.hasMore
      return following.tracks
    },
    { empty: '这本书已听完', error: '后续章节加载失败' },
    async (tracks) => {
      const latest = usePlayer.getState()
      const current = currentQueueTrack(latest)
      if (
        latest.collectionId !== intent.id ||
        latest.bookQueue !== 'window' ||
        !current ||
        trackKey(current) !== key
      )
        return
      const known = new Set(latest.trackIds)
      const additions = unqueuedTracks(
        latest.queue,
        tracks.filter((track) => !known.has(trackKey(track))),
      )
      if (!additions.length) {
        if (hasMore) throw new Error('目录未返回新的章节，请重新打开目录后重试。')
        set({ bookQueue: 'full' })
        if (!automatic) notify('这本书已听完')
        return
      }
      set({
        queue: [...latest.queue, ...additions],
        trackIds: [...new Set([...latest.trackIds, ...additions.map(trackKey)])],
        bookQueue: hasMore ? 'window' : 'full',
      })
      return player.play(additions[0]!, undefined, { preserveCollection: true, directory: intent, automatic })
    },
  )
}

function resetPlayback(session?: Partial<PlayerSession>) {
  reload = undefined
  streamRef = undefined
  startupDeadline = 0
  startupRecents?.abort()
  directoryIntent?.controller.abort()
  directoryIntent = undefined
  requestVersion++
  activeController?.abort()
  activeController = undefined
  activeResolveTransaction = undefined
  cancelAudioSpec()
  cancelLocalPlaybackDiagnosis()
  clearStallTimer()
  resolving = false
  resumeWithoutResolve = false
  desiredPlaying = false
  expectedURL = ''
  mediaVersion = 0
  pendingSeek = undefined
  updateMediaSession(null)
  try {
    if (audio) {
      audio.pause()
      audio.removeAttribute('src')
      audio.load()
    }
  } catch {
    // WebView 媒体销毁失败也必须继续执行隐私清理。
  }
  recoveryCount = 0
  legacyRefreshCount = 0
  flushPlayOutcome(false)
  resetPlayOutcome(null)
  set({
    collectionId: null,
    pendingCollectionId: null,
    trackIds: [],
    bookQueue: null,
    nextTrackIds: [],
    track: null,
    historyRecorded: false,
    historyGeneration: undefined,
    localPlaybackId: null,
    resolvedTrack: null,
    queue: [],
    playing: false,
    loading: false,
    position: 0,
    duration: 0,
    error: null,
    recovering: false,
    sourceId: null,
    attemptedSources: [],
    quality: 'standard',
    requestedQuality: 'standard',
    resolvedQuality: null,
    audioSpec: null,
    mediaRequestQuality: null,
    availableQualities: ['standard'],
    ...session,
  })
}

function clearLocalPlayback(preferences?: Partial<PlayerSession>) {
  sessionPersistence.withoutSaving(() => resetPlayback(preferences))
  sessionPersistence.clear()
}

export const player = {
  // 逐字渲染按需读取已提交媒体的时钟，不为取时间创建音频或逐帧更新全局状态。
  currentPosition() {
    if (audio && activeMedia() && !pendingSeek && !resolving && Number.isFinite(audio.currentTime)) {
      return audio.currentTime
    }
    return usePlayer.getState().position
  },
  get hasReloadSession() {
    return !!reload
  },
  async startupPlayback() {
    if (startupHandled) return
    startupHandled = true
    if (desiredPlaying || resolving || directoryIntent) return
    const restored = usePlayer.getState()
    const { track, queue, quality } = restored
    // 启动只执行一次，但同一页面重复绑定同步服务时也要保留本标签页的断点。
    const restart = reload
    const position = getPreferences().rememberProgress ? (restart?.position ?? restored.position) : 0
    if (restart && restored.position !== position) set({ position })
    if (!(restart?.playing ?? getPreferences().autoPlay)) return
    if (track) {
      if (restoredChapterCompleted(restored)) {
        await player.next(1, true)
        return
      }
      await resolveTrack(track, {
        quality,
        position,
        autoplay: true,
        reason: 'retry',
        stream: restart?.stream,
      })
      return
    }
    if (queue.length) {
      await player.play(queue[0]!, queue, { automatic: true, preserveCollection: true })
      return
    }
    // Android 只对确实为空的队列用最近播放兜底；损坏的快照保持暂停。
    if (unavailableQueueGeneration === currentDataGeneration()) return
    const controller = new AbortController()
    const owner = currentDataSignal()
    const abort = () => controller.abort()
    owner.addEventListener('abort', abort, { once: true })
    startupRecents = controller
    // 启动补读最近播放失败时保持当前会话，用户仍可选歌。
    const entries = await api<HistoryEntry[]>('/library/history/entries', { signal: controller.signal })
      .catch(() => undefined)
      .finally(() => {
        owner.removeEventListener('abort', abort)
        if (startupRecents === controller) startupRecents = undefined
      })
    if (controller.signal.aborted || owner.aborted || !getPreferences().autoPlay || !Array.isArray(entries))
      return
    let history = entries
    try {
      const { recents } = readBackupRecords()
      if (recents.length) history = mergeRecentEntries(entries, recents)
    } catch {
      // 浏览器备份记录不可读时仍能使用服务端最近播放。
    }
    const recents = history.slice(0, PLAYER_SESSION_QUEUE_LIMIT).flatMap((entry) => {
      const track = sanitizeSessionTrack(entry?.track)
      return track ? [{ track, entry }] : []
    })
    const first = recents[0]
    if (!first) return
    const collectionId =
      first.entry.kind === 'audiobook' && isAudiobookCollection(first.entry.contextId)
        ? first.entry.contextId
        : undefined
    const tracks = collectionId ? [first.track] : recents.map(({ track }) => track)
    await player.play(first.track, tracks, {
      automatic: true,
      collectionId,
      bookQueue: collectionId ? 'window' : null,
    })
  },
  // 失去访问权限时清理本机，服务器队列保留供下次认证恢复。
  stop() {
    clearLocalPlayback()
  },
  async clearHistory(signal: AbortSignal, onCleared: () => Promise<void>) {
    signal.throwIfAborted()
    if (historyClear?.owner === signal) throw new Error('正在清空播放记录。')
    const previous = playOutcomeSession
    const pending = [...historyWrites].filter(([, owner]) => owner === signal).map(([ready]) => ready)
    let release!: () => void
    const wait = new Promise<void>((resolve) => {
      release = resolve
    })
    const gate = { owner: signal, wait, keep: new Set<string>() }
    historyClear = gate
    const resume = pausePlayOutcomeDelivery()
    let cleared = false
    try {
      // send 本身有 15 秒超时。等待同一资料库的旧 POST 全部退出，防止它们迟于 DELETE 入库。
      if (pending.length) await Promise.all(pending)
      await send('/library/history', 'DELETE', undefined, signal)
      signal.throwIfAborted()
      cleared = true
      if (previous && previous === playOutcomeSession && historyClear?.newest !== previous) {
        stopPlayClock(previous)
        previous.sent = true
        const history = { historyRecorded: false, historyGeneration: undefined }
        const transaction = activeResolveTransaction
        if (transaction && !transaction.committing) {
          resetPlayOutcome(transaction.previousTrack)
          transaction.previousOutcome = playOutcomeSession
          transaction.rollbackState = { ...transaction.rollbackState, ...history }
        } else resetPlayOutcome(usePlayer.getState().track)
        set(history)
      }
      await onCleared()
    } finally {
      if (historyClear === gate) historyClear = undefined
      resume(cleared, gate.keep)
      release()
    }
  },
  // 退出登录时一并重置本机的播放偏好。
  clearSession() {
    clearLocalPlayback({
      volume: DEFAULT_PLAYER_VOLUME,
      muted: false,
      volumeBeforeMute: DEFAULT_PLAYER_VOLUME,
      playbackRate: 1,
      mode: 'list',
    })
  },
  // 新数据库不能复活旧媒体/队列；同代际已有快照只恢复为暂停态。
  restoreDataSession() {
    sessionPersistence.withoutSaving(() => {
      resetPlayback()
      const restored = readRestoredSession()
      resetPlayOutcome(restored.track, restored.historyRecorded, restored.historyGeneration)
      set({
        ...restored,
        requestedQuality: restored.quality,
        availableQualities: restored.track ? availableQualities(restored.track) : ['standard'],
      })
      try {
        if (audio) applyAudioPreferences(audio)
      } catch {
        // 原生媒体界面不支持重置时，不影响新代际的内存/存储隔离。
      }
    })
  },
  playDirectory(
    id: string,
    title: string,
    load: (signal: AbortSignal) => Promise<Track[]>,
    messages: DirectoryMessages,
    startId?: string,
    bookMode?: BookMode,
    bookWindow?: boolean | (() => boolean),
  ) {
    const intent: DirectoryIntent = { id, title, controller: new AbortController(), startId, bookMode }
    return requestDirectory(intent, load, messages, (tracks) => {
      intent.bookWindow = typeof bookWindow === 'function' ? bookWindow() : bookWindow
      const start = startId
        ? tracks.find(
            (track) => trackKey(track) === startId || (isAudiobookCollection(id) && track.id === startId),
          )
        : undefined
      return player.playCollection(id, tracks, start, bookMode, intent)
    })
  },
  // 集合身份和队列随同一次曲目选择提交。
  playCollection(
    collectionId: string,
    tracks: Track[],
    start?: Track,
    bookMode?: BookMode,
    directory?: DirectoryIntent,
  ) {
    if (!directory) changeDirectoryIntent()
    return playCollectionSelection(collectionId, tracks, start, bookMode, directory)
  },
  play(track: Track, queue?: Track[], options: PlayOptions = {}): Promise<void> {
    const directory = options.directory
    if (!directory && !options.automatic) changeDirectoryIntent()
    if (directory && directoryIntent !== directory) return Promise.resolve()
    if (!canMatchLocal(track) && !guardOnlineOperation(track, 'play')) return Promise.resolve()
    const previousState = usePlayer.getState()
    const previousTrack = currentQueueTrack(previousState)
    const previousKey = trackKey(previousTrack)
    const key = trackKey(track)
    const requestedQueue =
      queue?.length && !options.preserveCollection ? unqueuedTracks([], queue) : undefined
    if (
      !requestedQueue &&
      !options.preserveCollection &&
      previousKey === key &&
      activeMedia() &&
      !audio?.ended
    )
      return resumeAudio()
    recoveryCount = 0
    legacyRefreshCount = 0
    const chapterContext =
      options.collectionId ?? (!requestedQueue ? queueBookId(track, previousState) : undefined)
    const playedId =
      options.automatic && previousKey !== key && getPreferences().clearPlayed ? previousKey : undefined
    let selectionCommitted = false
    return resolveTrack(track, {
      position: options.restart ? 0 : (options.position ?? chapterPosition(track, chapterContext) ?? 0),
      explicitPosition: options.restart,
      autoplay: true,
      reason: 'track',
      sourceGuarded: true,
      directory,
      rollbackState: previousState,
      commitSelection: (deletedTrackIds) => {
        if (selectionCommitted) return
        selectionCommitted = true
        flushPlayOutcome(false)
        resetPlayOutcome(track)
        set((state) => {
          // 解析时编辑的队列优先，成功和普通失败都只补入选中的曲目。
          const replacement = deletedTrackIds
            ? requestedQueue?.filter((item) => !deletedTrackIds.has(trackKey(item)))
            : requestedQueue
          const replace = replacement && state.queue === previousState.queue
          let nextQueue = replace ? replacement : state.queue
          const alreadyQueued = nextQueue.some((item) => trackKey(item) === key)
          if (!alreadyQueued)
            nextQueue = placeAfterCurrent(nextQueue, track, requestedQueue ? undefined : previousKey)
          const preserve = options.preserveCollection || (!requestedQueue && alreadyQueued)
          const collectionId = options.collectionId ?? (preserve ? state.collectionId : null)
          const trackIds =
            replacement && options.collectionId ? replacement.map(trackKey) : preserve ? state.trackIds : []
          const bookQueue =
            options.bookQueue !== undefined
              ? options.bookQueue
              : options.collectionId && isAudiobookCollection(options.collectionId)
                ? 'full'
                : preserve
                  ? state.bookQueue
                  : null
          const members = bookQueue && new Set(trackIds)
          return {
            collectionId,
            trackIds: playedId ? trackIds.filter((id) => id !== playedId) : trackIds,
            bookQueue: members && nextQueue.every((item) => members.has(trackKey(item))) ? bookQueue : null,
            queue: playedId ? nextQueue.filter((item) => trackKey(item) !== playedId) : nextQueue,
            nextTrackIds: replace ? [] : state.nextTrackIds.filter((id) => id !== key && id !== playedId),
            // 暂停取消和普通失败也会提交选曲，重试与会话恢复要沿用新曲目的音质。
            quality: state.requestedQuality,
            historyRecorded: false,
            historyGeneration: undefined,
          }
        })
      },
    }).then((result) => {
      if (
        directory &&
        !directory.continuation &&
        directory === directoryIntent &&
        result === 'resolved' &&
        usePlayer.getState().playing
      )
        notify(`开始播放：${directory.title}`, 'info')
    })
  },
  pause() {
    changeDirectoryIntent()
    startupDeadline = 0
    desiredPlaying = false
    cancelLocalPlaybackDiagnosis()
    clearStallTimer()
    const transaction =
      resolving && activeResolveTransaction?.version === requestVersion ? activeResolveTransaction : undefined
    const seek = pendingSeek
    if (resolving) {
      // 主动取消仍保留已选曲目；与成功/普通失败共用一次性选择提交。
      if (transaction) {
        transaction.committing = true
        transaction.commitSelection?.(transaction.deletedTrackIds)
      }
      requestVersion++
      activeController?.abort()
      activeController = undefined
      resolving = false
      pendingSeek = undefined
    }
    audio?.pause()
    if (transaction?.switchingCurrentQuality) {
      // 音质候选尚未接管 Audio，保留已暂停的旧媒体和拖动过的进度。
      restorePreviousSelection(transaction, seek && { version: requestVersion, value: seek.value })
      if (audio && audio.readyState >= 1) restorePosition()
    } else set({ loading: false, recovering: false, playing: false })
    updateMediaSession(usePlayer.getState().track)
    sessionPersistence.flush()
  },
  resume() {
    // 媒体控件的继续播放只改变当前候选的播放意图。
    if (resolving) {
      desiredPlaying = true
      return
    }
    let state = usePlayer.getState()
    if (directoryIntent?.continuation && restoredChapterCompleted(state)) return
    changeDirectoryIntent()
    state = usePlayer.getState()
    const { track, queue, position, quality } = state
    if (!track) {
      if (queue[0]) void player.play(queue[0], undefined, { preserveCollection: true })
      else notify('请先选择歌曲。')
      return
    }
    if (restoredChapterCompleted(state)) {
      void player.next()
      return
    }
    if (!activeMedia()) {
      void resolveTrack(track, { quality, position, autoplay: true, reason: 'retry' })
      return
    }
    void resumeAudio()
  },
  toggle() {
    const { playing, loading, error } = usePlayer.getState()
    if (loading || playing) player.pause()
    else if (error) player.retry()
    else player.resume()
  },
  retry() {
    changeDirectoryIntent()
    const state = usePlayer.getState()
    if (!state.track) return
    if (resumeWithoutResolve && activeMedia()) {
      resumeWithoutResolve = false
      return resumeAudio()
    }
    recoveryCount = 0
    legacyRefreshCount = 0
    return resolveTrack(state.track, {
      quality: state.quality,
      position: state.position,
      autoplay: true,
      reason: 'retry',
    })
  },
  setQuality(quality: string) {
    changeDirectoryIntent()
    const state = usePlayer.getState()
    const option = playbackQualityGroup(quality)
    if (!state.track || !isPlaybackQuality(quality) || !state.availableQualities.includes(option)) return
    if (state.track.providerId === 'local' || state.localPlaybackId) return
    if (
      option === playbackQualityGroup(state.quality) &&
      !state.error &&
      (option === 'standard' || playbackRank(state.resolvedQuality) >= playbackRank(option))
    )
      return
    recoveryCount = 0
    legacyRefreshCount = 0
    return resolveTrack(state.track, {
      quality,
      position: state.position,
      autoplay: desiredPlaying,
      reason: 'quality',
    }).then(() => undefined)
  },
  setRate(value: number) {
    if (!Number.isFinite(value) || value < 0.5 || value > 2) return
    const element = getAudio()
    try {
      element.playbackRate = value
      set({ playbackRate: value })
    } catch {
      notify('当前浏览器不支持这个播放速度。', 'error')
    }
  },
  next(direction = 1, automatic = false): Promise<void> | undefined {
    if (!automatic && !(direction === 1 && directoryIntent?.continuation)) changeDirectoryIntent()
    const state = usePlayer.getState()
    const { queue, mode, bookQueue, nextTrackIds } = state
    if (!queue.length) return
    // 手动连跳按队列内的候选位置推进，自动续播和队列编辑仍按已提交的曲目。
    const track =
      !automatic && resolving && state.track && queue.some((item) => trackKey(item) === trackKey(state.track))
        ? state.track
        : currentQueueTrack(state)
    const key = trackKey(track)
    const current = queue.findIndex((item) => trackKey(item) === key)
    if (bookQueue && track && direction === 1 && current + 1 >= queue.length) {
      if (automatic) {
        desiredPlaying = false
        set({ playing: false, loading: false, recovering: false })
      }
      if (bookQueue === 'window') return continueBookWindow(state, track, automatic)
      if (!automatic) notify('这本书已听完')
      return
    }
    const nextId =
      !bookQueue && direction === 1 && mode === 'shuffle'
        ? nextTrackIds[nextTrackIds.indexOf(key) + 1]
        : undefined
    const upcoming = nextId ? queue.find((item) => trackKey(item) === nextId) : undefined
    const offset =
      !bookQueue && current >= 0 && mode === 'shuffle' && queue.length > 1
        ? 1 + Math.floor(Math.random() * (queue.length - 1))
        : direction
    const index = current + offset
    const target = upcoming ?? queue[bookQueue ? index : (index + queue.length) % queue.length]
    if (!target) return
    return player.play(target, undefined, {
      preserveCollection: true,
      ...(automatic ? { automatic } : {}),
    })
  },
  previous() {
    changeDirectoryIntent()
    if (usePlayer.getState().position > 3) player.seek(0)
    else player.next(-1)
  },
  seek(value: number) {
    if (!Number.isFinite(value)) return
    cancelStartupPlayback()
    const state = usePlayer.getState()
    const { track, duration } = state
    const position = Math.max(0, Math.min(value, duration || value))
    if (resolving || pendingSeek) {
      pendingSeek = { version: requestVersion, value: position, explicit: true }
      set({ position })
      sessionPersistence.flush()
      return
    }
    if (audio && activeMedia()) {
      try {
        audio.currentTime = position
        set({ position })
        checkpointBookProgress('seek')
        sessionPersistence.flush()
      } catch {
        /* metadata 尚未就绪时不让组件崩溃。 */
      }
    } else if (track) {
      // 恢复后尚未解析的暂停会话也允许预选进度。
      set({ position })
      const contextId = chapterContextId(track, queueBookId(track, state))
      if (contextId && getPreferences().rememberProgress && !playOutcomeSession?.owner.aborted)
        recordSyncedBookProgress(
          track,
          contextId,
          position,
          duration,
          false,
          bookChapterPage(contextId, track.id),
        )
      sessionPersistence.flush()
    }
  },
  volume(value: number) {
    if (!Number.isFinite(value)) return
    const volume = Math.max(0, Math.min(1, value))
    const element = getAudio()
    element.volume = volume
    element.muted = volume === 0
    set({
      volume,
      muted: volume === 0,
      ...(volume > 0 ? { volumeBeforeMute: volume } : {}),
    })
  },
  toggleMute() {
    const { volume, volumeBeforeMute } = usePlayer.getState()
    player.volume(volume > 0 ? 0 : volumeBeforeMute)
  },
  cycleMode() {
    const modes: PlayerState['mode'][] = ['list', 'single', 'shuffle']
    set((state) => ({ mode: modes[(modes.indexOf(state.mode) + 1) % modes.length] }))
  },
  enqueue(tracks: Track[]) {
    const { queue } = usePlayer.getState()
    const additions = unqueuedTracks(queue, tracks)
    if (additions.length) {
      cancelStartupPlayback()
      if (directoryIntent?.continuation) changeDirectoryIntent()
      set({ queue: [...queue, ...additions], bookQueue: null })
    }
    return additions.length
  },
  enqueueNext(track: Track) {
    const state = usePlayer.getState()
    const current = currentQueueTrack(state)
    const currentKey = current ? trackKey(current) : undefined
    const key = trackKey(track)
    if (currentKey === key) return false
    const { queue, nextTrackIds, mode } = state
    const index = queue.findIndex((item) => trackKey(item) === key)
    const currentIndex = queue.findIndex((item) => trackKey(item) === currentKey)
    if (index === currentIndex + 1 && mode !== 'shuffle') return true
    const remaining = queue.filter((item) => trackKey(item) !== key)
    cancelStartupPlayback()
    if (directoryIntent?.continuation) changeDirectoryIntent()
    set({
      queue: placeAfterCurrent(remaining, queue[index] ?? track, currentKey),
      bookQueue: null,
      nextTrackIds: [key, ...nextTrackIds.filter((id) => id !== key)],
    })
    return true
  },
  remove(id: string) {
    cancelStartupPlayback()
    const state = usePlayer.getState()
    const current = currentQueueTrack(state)
    if (!current || trackKey(current) !== id)
      set({
        queue: state.queue.filter((item) => trackKey(item) !== id),
        nextTrackIds: state.nextTrackIds.filter((item) => item !== id),
      })
  },
  removeDeletedTracks(ids: string[]) {
    if (!ids.length) return
    const deleted = new Set(ids)
    const state = usePlayer.getState()
    const current = currentQueueTrack(state)
    const remaining: QueueItems = {
      queue: state.queue.filter((item) => !deleted.has(trackKey(item))),
      trackIds: state.trackIds.filter((id) => !deleted.has(id)),
      nextTrackIds: state.nextTrackIds.filter((id) => !deleted.has(id)),
    }
    if (current && deleted.has(trackKey(current))) {
      // 删除正在播放的文件时停止媒体，并直接提交删减后的队列。
      resetPlayback(remaining)
      return
    }
    const transaction = activeResolveTransaction
    if (resolving && transaction?.version === requestVersion && !transaction.committing) {
      if (state.track && deleted.has(trackKey(state.track))) {
        cancelSelection(transaction)
        changeDirectoryIntent()
      } else if (transaction.commitSelection) {
        transaction.deletedTrackIds ??= new Set()
        for (const id of deleted) transaction.deletedTrackIds.add(id)
      }
    }
    if (
      remaining.queue.length !== state.queue.length ||
      remaining.trackIds.length !== state.trackIds.length ||
      remaining.nextTrackIds.length !== state.nextTrackIds.length
    )
      set(remaining)
  },
  clearQueue() {
    cancelStartupPlayback()
    if (directoryIntent?.continuation) changeDirectoryIntent()
    const track = currentQueueTrack(usePlayer.getState())
    set({ queue: track ? [track] : [], collectionId: null, trackIds: [], bookQueue: null, nextTrackIds: [] })
  },
}

// 播放页可以先展示候选歌曲，磁盘上的曲目、断点和历史标志必须属于同一次已提交选择。
let committedSession: PlayerSession = usePlayer.getState()
const sessionPersistence = createPlayerSessionPersistence(() => committedSession)
function syncCommittedSession(state: PlayerState) {
  const previous = committedSession
  const tx = activeResolveTransaction
  if (tx?.commitSelection && tx.version === requestVersion && !tx.committing) {
    const old = tx.rollbackState
    const media = tx.previousMediaActive ? tx.element : undefined
    committedSession = {
      ...state,
      track: old.track,
      position: media && Number.isFinite(media.currentTime) ? media.currentTime : old.position,
      duration:
        media && Number.isFinite(media.duration) && media.duration > 0 ? media.duration : old.duration,
      historyRecorded: old.historyRecorded,
      historyGeneration: old.historyGeneration,
    }
  } else committedSession = state
  sessionPersistence.sync(committedSession, previous)
}
usePlayer.subscribe(syncCommittedSession)
const disposeOutcomeLifecycle = () => {
  if (outcomeLifecycleWindow.__meloraDisposeOutcomeLifecycle !== disposeOutcomeLifecycle) return
  delete outcomeLifecycleWindow.__meloraDisposeOutcomeLifecycle
  window.removeEventListener('pagehide', persistOutcomeOnPageHide)
  window.removeEventListener('pageshow', resumeOutcomeAfterPageShow)
  if (import.meta.hot) {
    sessionPersistence.dispose()
    sessionPersistence.withoutSaving(resetPlayback)
  }
}
outcomeLifecycleWindow.__meloraDisposeOutcomeLifecycle = disposeOutcomeLifecycle
window.addEventListener('pagehide', persistOutcomeOnPageHide)
window.addEventListener('pageshow', resumeOutcomeAfterPageShow)
if (import.meta.hot) import.meta.hot.dispose(disposeOutcomeLifecycle)
