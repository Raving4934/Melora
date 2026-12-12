import { create } from 'zustand'
import { api, APIError, idPath, invalidate, send } from '../lib/api'
import type { PlayInfo, Settings, Track } from '../lib/types'
import { historyKindFor, validHistoryGeneration } from '../lib/history-kind'
import { notify } from './ui'
import { errorMessage } from '../lib/format'
import { guardOnlineOperation, handleSourceRequiredError } from '../lib/source-state'
import { createPlayerSessionPersistence, readPlayerSession, type PlayerSession } from '../lib/player-session'
import { currentDataGeneration, currentDataSignal } from '../lib/data-identity'
import { bindQueuedOutcomeHistory, flushPendingPlayOutcomes, queuePlayOutcome } from '../lib/play-outcome'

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
const knownQualities = new Set(['standard', '128k', '320k', 'flac', 'flac24bit', 'ape', 'wav'])
const sourceRecoveryLimit = 3
const resolveTimeout = 15_000
const mediaTimeout = 15_000

interface PlayerState extends PlayerSession {
  resolvedTrack: Track | null
  pendingCollectionId: string | null
  playing: boolean
  loading: boolean
  requestedQuality: string
  resolvedQuality: string | null
  availableQualities: string[]
  sourceId: string | null
  attemptedSources: string[]
  autoSwitchSource: boolean
  recovering: boolean
  error: string | null
}
// SPA 首屏前同步读一次安全元数据；不创建 Audio、不解析、不自动播放。
const restoredSession = readPlayerSession()
export const usePlayer = create<PlayerState>(() => ({
  resolvedTrack: null,
  pendingCollectionId: null,
  playing: false,
  loading: false,
  resolvedQuality: null,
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
let expectedURL = ''
let desiredPlaying = false
let recoveryCount = 0
let legacyRefreshCount = 0
let excludedSources: string[] = []
type PendingSeek = { version: number; value: number }
let pendingSeek: PendingSeek | undefined
let stallTimer: ReturnType<typeof setTimeout> | undefined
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
}
type DirectoryIntent = { id: string; title: string }
let directoryIntent: DirectoryIntent | undefined
type PlayOptions = {
  preserveCollection?: boolean
  collectionId?: string
  directory?: DirectoryIntent
  automatic?: boolean
}
type ResolveResult = 'resolved' | 'source-required' | 'failed' | 'cancelled'
type ResolveTransaction = {
  version: number
  directory?: DirectoryIntent
  rollbackState: PlayerState
  previousTrack: Track | null
  commitSelection?: () => void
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
      restoredSession.track.id,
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
function resetPlayOutcome(trackId: string | null, historyRecorded = false, historyGeneration?: number) {
  playOutcomeSession = trackId ? createPlayOutcomeSession(trackId, historyRecorded, historyGeneration) : null
}
function bindHistoryWrite(session: PlayOutcomeSession, request: Promise<{ historyGeneration?: number }>) {
  const ready = request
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
      if (playOutcomeSession === session && usePlayer.getState().track?.id === session.trackId) set(history)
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

function persistOutcomeOnPageHide() {
  const session = playOutcomeSession
  if (!session || session.sent) return
  stopPlayClock(session)
  session.sent = true
  // pagehide 内只做同步本地写入，避免依赖 WebView 在销毁阶段完成网络请求。
  session.queuedEventId = queueOutcomeSession(session, false)?.eventId
}

function resumeOutcomeAfterPageShow(event: PageTransitionEvent) {
  void flushPendingPlayOutcomes()
  if (!event.persisted) return
  const state = usePlayer.getState()
  const trackId = state.track?.id
  if (!trackId || !playOutcomeSession?.sent) return
  playOutcomeSession = createPlayOutcomeSession(trackId, state.historyRecorded, state.historyGeneration)
  if (state.playing) startPlayClock(playOutcomeSession)
}

function supportedQuality(value: unknown): value is string {
  return typeof value === 'string' && knownQualities.has(value)
}
export function availableQualities(track: Track, info?: PlayInfo): string[] {
  // resolvedTrack 是本次实际选中的同曲，不把上一音源的音质菜单混入新音源。
  const declared = info?.resolvedTrack?.qualities ?? track.qualities ?? []
  return [...new Set(['standard', ...declared, ...(info?.quality ? [info.quality] : [])])].filter(
    supportedQuality,
  )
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
  ].slice(0, 16)
}
function clearStallTimer() {
  if (stallTimer !== undefined) clearTimeout(stallTimer)
  stallTimer = undefined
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
// 解析尚未提交时，队列仍属于原当前曲目；移除/清空不能把待解析曲目当成已选中。
function currentQueueTrack(state: PlayerState) {
  const transaction = activeResolveTransaction
  return resolving && transaction?.version === requestVersion && !transaction.committing
    ? transaction.previousTrack
    : state.track
}
function failPlayback(message: string) {
  clearStallTimer()
  desiredPlaying = false
  resolving = false
  set({ loading: false, recovering: false, playing: false, error: message })
  notify(message, 'error')
}
// 异常收尾必须同时撤销媒体所有权和实际音频，不能只把 store 标成暂停。
function discardMediaAfterFailure(element: HTMLAudioElement | undefined) {
  desiredPlaying = false
  expectedURL = ''
  mediaVersion = 0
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
  clearStallTimer()
  const version = requestVersion
  stallTimer = setTimeout(() => {
    if (version === requestVersion && desiredPlaying && activeMedia()) recoverMedia()
  }, mediaTimeout)
}
function restorePosition() {
  if (!audio || !pendingSeek || pendingSeek.version !== requestVersion || !activeMedia()) return
  const position = pendingSeek.value
  const duration =
    Number.isFinite(audio.duration) && audio.duration > 0 ? audio.duration : usePlayer.getState().duration
  try {
    audio.currentTime = Math.max(0, Math.min(position, duration || position))
    pendingSeek = undefined
    set({ position: audio.currentTime, ...(duration > 0 ? { duration } : {}) })
  } catch {
    // 个别浏览器在 metadata 之后、canplay 之前仍不可 seek；下一次 canplay 再应用。
  }
}
function updateMediaSession(track: Track) {
  if (!('mediaSession' in navigator) || typeof MediaMetadata === 'undefined') return
  try {
    navigator.mediaSession.metadata = new MediaMetadata({
      title: track.title,
      artist: track.artist,
      album: track.album,
    })
    navigator.mediaSession.setActionHandler('play', () => player.resume())
    navigator.mediaSession.setActionHandler('pause', () => player.pause())
    navigator.mediaSession.setActionHandler('previoustrack', () => player.previous())
    navigator.mediaSession.setActionHandler('nexttrack', () => player.next())
    navigator.mediaSession.setActionHandler('seekto', (event) => {
      if (typeof event.seekTime === 'number') player.seek(event.seekTime)
    })
  } catch {
    // WebView 不支持某个 Media Session action 时，不影响基本播放。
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
    if (activeMedia() && !pendingSeek && Number.isFinite(element.currentTime))
      set({ position: element.currentTime })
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
  element.addEventListener('playing', () => {
    const transaction = oldMediaTransaction(element)
    if (transaction) {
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
    clearStallTimer()
    set({ playing: true, loading: false, recovering: false, error: null })
    const state = usePlayer.getState()
    const track = state.track
    if (!track) return
    const session = ensurePlayOutcomeSession(track.id, state.historyRecorded, state.historyGeneration)
    startPlayClock(session)
    if (!state.historyRecorded && !session.historyReady) {
      const kind = historyKindFor(state.collectionId, state.trackIds, track.id)
      const contextId = kind === 'track' ? undefined : state.collectionId
      bindHistoryWrite(
        session,
        send(
          '/library/history',
          'POST',
          { trackId: track.id, kind, ...(contextId ? { contextId } : {}) },
          session.owner,
        ),
      )
    }
  })
  element.addEventListener('pause', () => {
    const transaction = oldMediaTransaction(element)
    if (transaction) transaction.oldMediaInterrupted = true
    stopPlayClock()
    if (activeMedia()) set({ playing: false })
  })
  element.addEventListener('waiting', () => {
    stopPlayClock()
    const transaction = oldMediaTransaction(element)
    if (transaction) transaction.oldMediaWaiting = true
    else if (activeMedia() && desiredPlaying) {
      set({ loading: true })
      armStallTimer()
    }
  })
  element.addEventListener('ended', () => {
    const transaction = oldMediaTransaction(element)
    if (transaction) {
      transaction.oldMediaInterrupted = true
      clearStallTimer()
      flushPlayOutcome(true, transaction.previousOutcome)
      return
    }
    if (!activeMedia()) return
    clearStallTimer()
    const track = usePlayer.getState().track
    flushPlayOutcome(true)
    if (usePlayer.getState().mode === 'single') {
      // 单曲循环属于再次播放：重置历史标记与结局统计，重复强度才会累加。
      resetPlayOutcome(track?.id ?? null)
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
    if (!activeMedia() || resolving || element.error?.code === 1) return
    recoverMedia()
  })
  return element
}
async function resumeAudio(version = requestVersion) {
  desiredPlaying = true
  try {
    await getAudio().play()
    if (version === requestVersion && desiredPlaying && activeMedia()) {
      clearStallTimer()
      set({ playing: true, loading: false, recovering: false })
    }
  } catch (error) {
    if (version !== requestVersion || !desiredPlaying) return
    if (error instanceof DOMException && error.name === 'AbortError') return
    if (error instanceof DOMException && error.name === 'NotAllowedError') {
      failPlayback('浏览器暂停了自动播放，请点击播放继续。')
      resumeWithoutResolve = true
    } else if (!resolving) recoverMedia()
  }
}
function recoverMedia() {
  const state = usePlayer.getState()
  if (!state.track || resolving) return
  if (recoveryCount >= sourceRecoveryLimit) {
    failPlayback('已尝试可用音源，仍无法播放。请重试或检查音源设置。')
    return
  }
  const knownSources = sourceIDs([...state.attemptedSources, state.sourceId])
  if ((!state.autoSwitchSource || !knownSources.length) && legacyRefreshCount >= 1) {
    failPlayback('媒体暂不可用或不支持此格式。请重试或检查音源设置。')
    return
  }
  recoveryCount++
  if (!state.autoSwitchSource || !knownSources.length) legacyRefreshCount++
  if (state.autoSwitchSource) excludedSources = sourceIDs([...excludedSources, ...knownSources])
  void resolveTrack(state.track, {
    quality: state.quality,
    position: state.position,
    autoplay: desiredPlaying,
    reason: 'recover',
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
  clearStallTimer()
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
    resolvedTrack: rollbackState.resolvedTrack,
    requestedQuality: rollbackState.requestedQuality,
    quality: rollbackState.quality,
    resolvedQuality: rollbackState.resolvedQuality,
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

function changeDirectoryIntent(next?: DirectoryIntent) {
  const previous = directoryIntent
  if (previous === next) return
  directoryIntent = next
  const transaction = activeResolveTransaction
  if (
    previous &&
    transaction?.directory === previous &&
    transaction.version === requestVersion &&
    !transaction.committing
  ) {
    // 目录缓存可以继续填充，已开始但尚未提交的媒体解析须立即撤销。
    requestVersion++
    resolving = false
    activeController?.abort()
    activeController = undefined
    activeResolveTransaction = undefined
    restorePreviousSelection(transaction)
  }
  if (directoryIntent === next) set({ pendingCollectionId: next?.id ?? null })
}

type ResolveOptions = {
  quality?: string
  position: number
  autoplay: boolean
  reason: 'track' | 'quality' | 'retry' | 'recover'
  sourceGuarded?: boolean
  directory?: DirectoryIntent
  rollbackState?: PlayerState
  commitSelection?: () => void
}
function requestPlayInfo(track: Track, quality: string, signal: AbortSignal, excluded: string[]) {
  const query = new URLSearchParams({ quality })
  if (excluded.length) query.set('excludeSources', excluded.join(','))
  // 原 play-info handler 已承接音质与换源参数，不探测别名或吞掉真实解析错误。
  return api<PlayInfo>(`/tracks/${idPath(track.id)}/play-info?${query}`, {
    signal,
    headers: { 'X-Melora-Origin': window.location.origin },
  })
}

async function resolveTrack(track: Track, options: ResolveOptions): Promise<ResolveResult> {
  if (!options.sourceGuarded && !guardOnlineOperation(track, 'play')) return 'source-required'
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
  const switchingCurrentQuality =
    options.reason === 'quality' &&
    previousMediaActive &&
    !commitSelection &&
    rollbackState.track?.id === track.id
  const version = ++requestVersion
  const transaction: ResolveTransaction = {
    version,
    directory: options.directory,
    rollbackState,
    previousTrack: rollbackState.track,
    commitSelection,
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
  const controller = new AbortController()
  activeController = controller
  const timeout = setTimeout(
    () => controller.abort(new DOMException('解析超时', 'TimeoutError')),
    resolveTimeout,
  )
  let element: HTMLAudioElement | undefined
  let phase: 'prepare' | 'resolve' | 'media' = 'prepare'
  clearStallTimer()
  desiredPlaying = options.autoplay
  resolving = true
  resumeWithoutResolve = false
  mediaVersion = 0
  // 原音频在解析期间继续播放。优先保留显式拖动或尚未应用的断点。
  const seekBeforeResolve = switchingCurrentQuality ? pendingSeek?.value : options.position
  pendingSeek = seekBeforeResolve === undefined ? undefined : { version, value: seekBeforeResolve }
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
          resolvedTrack: null,
          resolvedQuality: null,
          sourceId: null,
          attemptedSources: [],
          availableQualities: availableQualities(track),
        }
      : {}),
  })
  try {
    element = getAudio()
    // 保留当前媒体直到新地址通过校验；无源/后端保底失败时可无缝回到原播放。
    phase = 'resolve'
    const settings = await api<Pick<Settings, 'defaultQuality' | 'autoSwitchSource'>>('/settings', {
      signal: controller.signal,
    })
    if (version !== requestVersion) return 'cancelled'
    const quality =
      options.quality ?? (supportedQuality(settings.defaultQuality) ? settings.defaultQuality : 'standard')
    const autoSwitchSource = settings.autoSwitchSource === true
    const excluded = autoSwitchSource ? excludedSources : []
    set({ requestedQuality: quality, autoSwitchSource })
    let failedSources = excluded
    let info: PlayInfo
    let url: string
    // HTTPS 页面不能播放 HTTP。只在明确混合内容错误时排除已返回的源，不修改 URL。
    for (;;) {
      info = await requestPlayInfo(track, quality, controller.signal, failedSources)
      if (version !== requestVersion) return 'cancelled'
      if (info.sourceId && failedSources.includes(info.sourceId))
        throw new Error('音源未切换成功，请检查可用音源后重试。')
      try {
        url = validatePlayInfo(info, track.id)
        break
      } catch (error) {
        const attempted = sourceIDs([...failedSources, ...(info.attemptedSources || []), info.sourceId])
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
        excludedSources = attempted
        set({ recovering: true, attemptedSources: attempted })
      }
    }
    const position =
      pendingSeek?.value ??
      (switchingCurrentQuality && Number.isFinite(element.currentTime)
        ? element.currentTime
        : options.position)
    phase = 'media'
    transaction.committing = true
    pendingSeek = { version, value: position }
    transaction.commitSelection?.()
    element.pause()
    element.src = url
    expectedURL = url
    mediaVersion = version
    set({
      position,
      quality,
      requestedQuality: quality,
      resolvedQuality:
        typeof info.quality === 'string' && /^[a-z0-9_-]{1,32}$/i.test(info.quality) ? info.quality : null,
      resolvedTrack: info.resolvedTrack ?? null,
      sourceId: typeof info.sourceId === 'string' ? info.sourceId : null,
      attemptedSources: sourceIDs([...failedSources, ...(info.attemptedSources || [])]),
      availableQualities: availableQualities(track, info),
    })
    element.load()
    applyAudioPreferences(element)
    updateMediaSession(track)
    resolving = false
    if (element.readyState >= 1) restorePosition()
    if (desiredPlaying) {
      armStallTimer()
      await resumeAudio(version)
    } else set({ playing: false, loading: false, recovering: false })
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
      transaction.commitSelection?.()
    }
    return 'failed'
  } finally {
    clearTimeout(timeout)
    if (activeController === controller) activeController = undefined
    if (activeResolveTransaction === transaction) activeResolveTransaction = undefined
  }
}

export const player = {
  // 显式 stop 是清空会话（现有网关拒绝入口已调用），不是关闭抽屉/切路由。
  stop() {
    directoryIntent = undefined
    requestVersion++
    activeController?.abort()
    activeController = undefined
    clearStallTimer()
    resolving = false
    resumeWithoutResolve = false
    desiredPlaying = false
    expectedURL = ''
    mediaVersion = 0
    pendingSeek = undefined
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
    excludedSources = []
    flushPlayOutcome(false)
    resetPlayOutcome(null)
    set({
      collectionId: null,
      pendingCollectionId: null,
      trackIds: [],
      track: null,
      historyRecorded: false,
      historyGeneration: undefined,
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
      availableQualities: ['standard'],
    })
    sessionPersistence.clear()
  },
  // 用户明确清空历史时丢弃清空边界前的统计，避免旧 outcome 复活新记录。
  historyCleared() {
    stopPlayClock()
    if (playOutcomeSession) playOutcomeSession.sent = true
    const history = { historyRecorded: false, historyGeneration: undefined }
    const transaction = activeResolveTransaction
    if (transaction && !transaction.committing) {
      resetPlayOutcome(transaction.previousTrack?.id ?? null)
      transaction.previousOutcome = playOutcomeSession
      transaction.rollbackState = { ...transaction.rollbackState, ...history }
    } else resetPlayOutcome(usePlayer.getState().track?.id ?? null)
    set(history)
  },
  // 登录退出/账号切换请主线调用；清掉内存与磁盘，不删除服务器播放历史。
  clearSession() {
    player.stop()
    set({ volume: 0.7, muted: false, volumeBeforeMute: 0.7, playbackRate: 1, mode: 'list' })
    sessionPersistence.clear()
  },
  // 新数据库不能复活旧媒体/队列；同代际已有快照只恢复为暂停态。
  restoreDataSession() {
    sessionPersistence.withoutSaving(() => {
      player.clearSession()
      const restored = readPlayerSession()
      resetPlayOutcome(restored.track?.id ?? null, restored.historyRecorded, restored.historyGeneration)
      set({
        ...restored,
        requestedQuality: restored.quality,
        availableQualities: restored.track ? availableQualities(restored.track) : ['standard'],
      })
      try {
        if (audio) applyAudioPreferences(audio)
        if ('mediaSession' in navigator) navigator.mediaSession.metadata = null
      } catch {
        // 原生媒体界面不支持重置时，不影响新代际的内存/存储隔离。
      }
    })
  },
  async playDirectory(
    id: string,
    title: string,
    load: () => Promise<Track[]>,
    messages: { empty: string; error: string },
  ) {
    if (directoryIntent?.id === id) return
    const intent = { id, title }
    changeDirectoryIntent(intent)
    try {
      const tracks = await load()
      if (directoryIntent !== intent) return
      if (tracks.length) await player.playCollection(id, tracks, undefined, intent)
      else notify(messages.empty, 'error')
    } catch (error) {
      if (directoryIntent === intent) notify(`${messages.error}：${errorMessage(error)}`, 'error')
    } finally {
      if (directoryIntent === intent) changeDirectoryIntent()
    }
  },
  // 集合身份和队列随同一次曲目选择提交。
  playCollection(collectionId: string, tracks: Track[], start?: Track, directory?: DirectoryIntent) {
    if (!directory) changeDirectoryIntent()
    const track = start ?? tracks[0]
    if (!track || !tracks.length) return Promise.resolve()
    if (!guardOnlineOperation(track, 'batch')) return Promise.resolve()
    return player.play(track, tracks, directory ? { collectionId, directory } : { collectionId })
  },
  play(track: Track, queue?: Track[], options: PlayOptions = {}) {
    const directory = options.directory
    if (!directory && !options.automatic) changeDirectoryIntent()
    if (directory && directoryIntent !== directory) return Promise.resolve()
    if (!guardOnlineOperation(track, 'play')) return Promise.resolve()
    const previousState = usePlayer.getState()
    recoveryCount = 0
    legacyRefreshCount = 0
    excludedSources = []
    const existing = usePlayer.getState().queue
    const nextQueue = queue?.length
      ? queue
      : existing.some((item) => item.id === track.id)
        ? existing
        : [track]
    const selectedQueue = [...new Map(nextQueue.map((item) => [item.id, item])).values()]
    let selectionCommitted = false
    return resolveTrack(track, {
      position: 0,
      autoplay: true,
      reason: 'track',
      sourceGuarded: true,
      directory,
      rollbackState: previousState,
      commitSelection: () => {
        if (selectionCommitted) return
        selectionCommitted = true
        flushPlayOutcome(false)
        resetPlayOutcome(track.id)
        set((state) => ({
          ...(options.preserveCollection
            ? {}
            : {
                collectionId: options.collectionId ?? null,
                trackIds: options.collectionId ? selectedQueue.map((item) => item.id) : [],
              }),
          // 候选队列不提前发布；期间若用户编辑过队列，以用户的新队列为准。
          queue:
            state.queue === previousState.queue
              ? selectedQueue
              : state.queue.some((item) => item.id === track.id)
                ? state.queue
                : [track, ...state.queue],
          // 暂停取消和普通失败也会提交选曲，重试与会话恢复要沿用新曲目的音质。
          quality: state.requestedQuality,
          historyRecorded: false,
          historyGeneration: undefined,
        }))
      },
    }).then((result) => {
      if (directory && directory === directoryIntent && result === 'resolved' && usePlayer.getState().playing)
        notify(`开始播放：${directory.title}`, 'info')
    })
  },
  pause() {
    changeDirectoryIntent()
    desiredPlaying = false
    clearStallTimer()
    const transaction =
      resolving && activeResolveTransaction?.version === requestVersion ? activeResolveTransaction : undefined
    const seek = pendingSeek
    if (resolving) {
      // 主动取消仍保留已选曲目；与成功/普通失败共用一次性选择提交。
      if (transaction) {
        transaction.committing = true
        transaction.commitSelection?.()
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
    sessionPersistence.flush()
  },
  resume() {
    // 媒体控件的继续播放只改变当前候选的播放意图。
    if (resolving) {
      desiredPlaying = true
      return
    }
    changeDirectoryIntent()
    const { track, queue, position, quality } = usePlayer.getState()
    if (!track) {
      if (queue[0]) void player.play(queue[0], queue)
      else notify('请先选择歌曲。')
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
    excludedSources = []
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
    if (!state.track || !supportedQuality(quality) || !state.availableQualities.includes(quality)) return
    if (quality === state.quality && !state.error) return
    recoveryCount = 0
    legacyRefreshCount = 0
    excludedSources = []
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
  next(direction = 1, automatic = false) {
    if (!automatic) changeDirectoryIntent()
    const { track, queue, mode } = usePlayer.getState()
    if (!queue.length) return
    const current = queue.findIndex((item) => item.id === track?.id)
    const offset =
      mode === 'shuffle' && queue.length > 1 ? 1 + Math.floor(Math.random() * (queue.length - 1)) : direction
    void player.play(queue[(current + offset + queue.length) % queue.length]!, queue, {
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
    const duration = usePlayer.getState().duration
    const position = Math.max(0, Math.min(value, duration || value))
    if (resolving || pendingSeek) {
      pendingSeek = { version: requestVersion, value: position }
      set({ position })
      sessionPersistence.flush()
      return
    }
    if (audio && activeMedia()) {
      try {
        audio.currentTime = position
        set({ position })
        sessionPersistence.flush()
      } catch {
        /* metadata 尚未就绪时不让组件崩溃。 */
      }
    } else if (usePlayer.getState().track) {
      // 恢复后尚未解析的暂停会话也允许预选进度。
      set({ position })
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
  remove(id: string) {
    const state = usePlayer.getState()
    if (currentQueueTrack(state)?.id !== id) set({ queue: state.queue.filter((item) => item.id !== id) })
  },
  clearQueue() {
    const track = currentQueueTrack(usePlayer.getState())
    set({ queue: track ? [track] : [] })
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
const unsubscribeSession = usePlayer.subscribe(syncCommittedSession)
type OutcomeLifecycleWindow = Window & { __meloraDisposeOutcomeLifecycle?: () => void }
const outcomeLifecycleWindow = window as OutcomeLifecycleWindow
// 测试模块重载和 HMR 都先移除旧监听，避免一次 pagehide 重复记录多个结局。
outcomeLifecycleWindow.__meloraDisposeOutcomeLifecycle?.()
const disposeOutcomeLifecycle = () => {
  window.removeEventListener('pagehide', persistOutcomeOnPageHide)
  window.removeEventListener('pageshow', resumeOutcomeAfterPageShow)
  if (outcomeLifecycleWindow.__meloraDisposeOutcomeLifecycle === disposeOutcomeLifecycle)
    delete outcomeLifecycleWindow.__meloraDisposeOutcomeLifecycle
}
outcomeLifecycleWindow.__meloraDisposeOutcomeLifecycle = disposeOutcomeLifecycle
window.addEventListener('pagehide', persistOutcomeOnPageHide)
window.addEventListener('pageshow', resumeOutcomeAfterPageShow)
if (import.meta.hot) {
  import.meta.hot.dispose(() => {
    unsubscribeSession()
    sessionPersistence.dispose()
    disposeOutcomeLifecycle()
  })
}
