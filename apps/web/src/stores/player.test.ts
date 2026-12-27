import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { availableQualities, MediaPolicyError, player, usePlayer, validatePlayInfo } from './player'
import type { PlayInfo, Provider, Track } from '../lib/types'
import type { SourcesState } from '../lib/source-types'
import { queryClient } from '../lib/api'
import { useUI } from './ui'
import { listenSessionEdits, PLAYER_SESSION_KEYS, readPlayerSession } from '../lib/player-session'
import {
  activateDataIdentity,
  currentDataSignal,
  readClientData,
  writeClientData,
} from '../lib/data-identity'
import { setPreference } from '../lib/preferences'
import { setAudioTransport } from '../lib/audio-transport'
import { downloadLocalMusic } from '../lib/local-music'
import {
  readBookChapterPoint,
  readSyncedBookProgress,
  recordSyncedBookProgress,
} from '../lib/android-sync-progress'
import { fetchBookPage } from '../lib/book-episodes'
import { saveBackupRecords } from '../lib/android-sync-records'
import {
  authorizePlayOutcomeDelivery,
  flushPendingPlayOutcomes,
  pendingPlayOutcomesForTest,
} from '../lib/play-outcome'

const track: Track = {
  id: 'demo:one',
  title: 'One',
  artist: 'Artist',
  providerId: 'demo',
  album: 'Album',
  duration: 90,
  coverUrl: '/covers/coast.svg',
  qualities: ['standard', '128k', '320k', 'flac'],
  canDownload: true,
}
const liveTrack: Track = {
  ...track,
  id: 'wy:online-one',
  providerId: 'wy',
  title: '在线歌曲',
}
const liveProvider: Provider = {
  id: 'wy',
  name: '网抑云',
  description: '真实音乐目录',
  enabled: true,
  isDemo: false,
  status: 'catalog',
  capabilities: {
    search: true,
    charts: true,
    playlists: true,
    recommendations: true,
    play: true,
    download: true,
  },
}
const info: PlayInfo = {
  trackId: track.id,
  direct: true,
  url: 'https://media.example.org/one.ogg',
  mimeType: 'audio/ogg',
}
let currentAudio: FakeAudio | undefined
class FakeAudio extends EventTarget {
  src = ''
  currentTime = 0
  duration = 90
  readyState = 0
  preload = ''
  volume = 0.7
  muted = false
  playbackRate = 1
  paused = true
  ended = false
  error: { code: number } | null = null
  autoMetadata = true
  private generation = 0
  constructor() {
    super()
    currentAudio = this
  }
  pause = vi.fn(() => {
    this.paused = true
    this.dispatchEvent(new Event('pause'))
  })
  play = vi.fn(async () => {
    await Promise.resolve()
    this.ended = false
    this.paused = false
    this.dispatchEvent(new Event('playing'))
  })
  load = vi.fn(() => {
    this.generation++
    this.currentTime = 0
    this.readyState = 0
    this.ended = false
    this.error = null
    this.playbackRate = 1
    this.volume = 0.7
    this.muted = false
    const version = this.generation
    if (this.src && this.autoMetadata)
      queueMicrotask(() => {
        if (version !== this.generation) return
        this.metadata()
      })
  })
  removeAttribute(name: string) {
    if (name === 'src') this.src = ''
  }
  metadata() {
    this.readyState = 1
    this.dispatchEvent(new Event('loadedmetadata'))
    this.dispatchEvent(new Event('canplay'))
  }
  fail(code = 4) {
    this.error = { code }
    this.dispatchEvent(new Event('error'))
  }
  end() {
    this.ended = true
    this.paused = true
    this.dispatchEvent(new Event('ended'))
  }
}
let settings = { defaultQuality: 'standard', autoSwitchSource: true }
let sources: SourcesState | undefined
let resolve: (url: URL, init?: RequestInit) => PlayInfo | Response | Promise<PlayInfo | Response>
let specResponse: () => Response | Promise<Response>
let settingsResponse: () => Response | Promise<Response>
const requests: { url: URL; init?: RequestInit }[] = []
function json(data: unknown, status = 200) {
  return new Response(JSON.stringify(data), { status, headers: { 'Content-Type': 'application/json' } })
}
function playedRequests() {
  return requests.filter(({ url }) => /\/(play|play-info)$/.test(url.pathname))
}
function specRequests() {
  return requests.filter(({ url }) => url.pathname.endsWith('/audio-spec'))
}
beforeEach(() => {
  player.stop()
  localStorage.clear()
  // 模块内代际缓存跨用例存在；先切到临时代际再切回，确保重导入测试能读取持久化 marker。
  activateDataIdentity({ generation: 'b'.repeat(32), resetLegacy: true })
  activateDataIdentity({ generation: 'a'.repeat(32), resetLegacy: true })
  authorizePlayOutcomeDelivery('a'.repeat(32))
  settings = { defaultQuality: 'standard', autoSwitchSource: true }
  sources = undefined
  specResponse = () => json({})
  settingsResponse = () => json(settings)
  resolve = (url) => ({
    ...info,
    trackId: decodeURIComponent(url.pathname.split('/').at(-2)!),
    sourceId: 'source-a',
    quality: '128k',
  })
  requests.length = 0
  queryClient.clear()
  useUI.setState({ sourceGate: null })
  if (currentAudio) {
    currentAudio.autoMetadata = true
    currentAudio.duration = 90
    currentAudio.ended = false
    currentAudio.play.mockClear()
    currentAudio.pause.mockClear()
    currentAudio.load.mockClear()
  }
  usePlayer.setState({ ...usePlayer.getInitialState() })
  vi.stubGlobal('Audio', FakeAudio)
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      const url = new URL(String(input), 'http://localhost')
      requests.push({ url, init })
      if (url.pathname.endsWith('/settings')) return settingsResponse()
      if (url.pathname.endsWith('/sources')) return json(sources)
      if (url.pathname.endsWith('/play'))
        return json({ error: { code: 'wrong_route', message: '播放器只允许使用 play-info' } }, 404)
      if (url.pathname.endsWith('/play-info')) {
        const result = await resolve(url, init)
        return result instanceof Response ? result : json(result)
      }
      if (url.pathname.endsWith('/audio-spec')) return specResponse()
      return json(url.pathname.endsWith('/history') && init?.method === 'POST' ? { ok: true } : [])
    }),
  )
})
afterEach(() => {
  player.stop()
  setAudioTransport('auto')
  setPreference('autoPlay', false)
  setPreference('rememberProgress', true)
  setPreference('clearPlayed', false)
  setPreference('preferMaster', false)
  authorizePlayOutcomeDelivery(null)
  localStorage.clear()
  vi.unstubAllGlobals()
  vi.useRealTimers()
  queryClient.clear()
  useUI.setState({ sourceGate: null })
})

describe('媒体页面协议与歌曲合同', () => {
  it('HTTPS页面接受外部HTTPS，HTTP页面接受外部HTTP但不改写协议', () => {
    expect(validatePlayInfo(info, track.id, 'https://nas.example.com')).toBe(info.url)
    const url = 'http://media.example.org/song.mp3'
    expect(validatePlayInfo({ ...info, url }, track.id, 'http://nas.example.com')).toBe(url)
  })
  it('HTTPS页面明确拒绝HTTP混合内容', () => {
    expect(() =>
      validatePlayInfo(
        { ...info, url: 'http://media.example.org/a.mp3' },
        track.id,
        'https://nas.example.com',
      ),
    ).toThrow(MediaPolicyError)
    expect(() =>
      validatePlayInfo(
        { ...info, url: 'http://media.example.org/a.mp3' },
        track.id,
        'https://nas.example.com',
      ),
    ).toThrow('HTTPS')
  })
  it('拒绝代理标记或曲目不匹配，不把解析失败伪装成另一首歌', () => {
    expect(() => validatePlayInfo({ ...info, direct: false }, track.id)).toThrow('歌曲')
    expect(() => validatePlayInfo(info, 'demo:other')).toThrow('歌曲')
  })
  it.each([
    'javascript:alert(1)',
    '/api/audio',
    'https://nas.example.com/audio',
    'https://nas.example.com:4433/audio',
    'https://user:secret@example.org/a.mp3',
    'https://127.0.0.1/a',
    'https://localhost/a',
    'https://[::1]/a',
    'https://10.0.0.2/a',
    'https://172.16.0.1/a',
    'https://192.168.0.1/a',
    'https://169.254.169.254/a',
    'https://100.64.0.1/a',
    'https://[fd00::1]/a',
    'https://[::ffff:127.0.0.1]/a',
    'http://127.0.0.1/a',
    'http://nas.example.com/audio',
  ])('拒绝不安全地址 %s', (url) => {
    expect(() => validatePlayInfo({ ...info, url }, track.id, 'http://nas.example.com')).toThrow()
  })
})

describe('无源播放保护', () => {
  it('已确认无播放能力时不请求在线地址，也不改变当前队列和播放', async () => {
    await player.play(track)
    const previousURL = currentAudio!.src
    const previousQueue = usePlayer.getState().queue
    requests.length = 0

    queryClient.setQueryData(
      ['/providers'],
      [{ ...liveProvider, capabilities: { ...liveProvider.capabilities, play: false } }],
    )
    await expect(player.play(liveTrack, [liveTrack])).resolves.toBeUndefined()

    expect(usePlayer.getState()).toMatchObject({ track, queue: previousQueue, playing: true, loading: false })
    expect(currentAudio!.src).toBe(previousURL)
    expect(currentAudio!.paused).toBe(false)
    expect(playedRequests()).toHaveLength(0)
    expect(useUI.getState().sourceGate).toBe('play')
  })

  it('后端返回结构化无源错误时保留当前媒体、队列和播放状态', async () => {
    await player.play(track)
    const previousURL = currentAudio!.src
    const previousQueue = usePlayer.getState().queue
    requests.length = 0
    queryClient.setQueryData(['/providers'], [liveProvider])
    resolve = () => json({ error: { code: 'lx_source_required', message: '尚未选择可用的 LX 音源' } }, 409)

    await expect(player.play(liveTrack, [liveTrack])).resolves.toBeUndefined()

    expect(usePlayer.getState()).toMatchObject({
      track,
      queue: previousQueue,
      playing: true,
      loading: false,
      error: null,
    })
    expect(currentAudio!.src).toBe(previousURL)
    expect(currentAudio!.paused).toBe(false)
    expect(playedRequests()).toHaveLength(1)
    expect(useUI.getState().sourceGate).toBe('play')
  })

  it('跨歌单候选解析期间退出只保存已提交会话，保留期间的队列编辑和音量', async () => {
    const second = { ...track, id: 'demo:old-second' }
    const bonus = { ...track, id: 'demo:added' }
    const next = { ...track, id: 'demo:new' }
    const nextSecond = { ...track, id: 'demo:new-second' }
    await player.playCollection('kw:book_album_old', [track, second])
    await vi.waitFor(() => expect(usePlayer.getState().historyRecorded).toBe(true))
    player.seek(37)
    player.pause()
    let finish!: (value: Response) => void
    resolve = () =>
      new Promise<Response>((done) => {
        finish = done
      })
    const pending = player.playCollection('kw:book_album_new', [next, nextSecond])
    await vi.waitFor(() => expect(finish).toBeTypeOf('function'))
    expect(usePlayer.getState().track?.id).toBe(next.id)
    usePlayer.setState((state) => ({ queue: [...state.queue, bonus] }))
    player.volume(0.34)
    window.dispatchEvent(new Event('pagehide'))
    expect(readPlayerSession()).toMatchObject({
      track: { id: track.id },
      queue: [track, second, bonus],
      trackIds: [track.id, second.id],
      collectionId: 'kw:book_album_old',
      position: 37,
      historyRecorded: true,
      volume: 0.34,
    })
    finish(json({ ...info, trackId: next.id }))
    await pending
    expect(readPlayerSession()).toMatchObject({
      track: { id: next.id },
      collectionId: 'kw:book_album_new',
      position: 0,
    })
  })

  it.each([true, false])('切换歌单尚未解析时再选音质，成功或失败都按同一选择提交 %s', async (success) => {
    await player.playCollection('old-list', [track])
    const next = { ...track, id: 'demo:next' }
    const end = { ...track, id: 'demo:last' }
    let release!: (value: Response) => void
    resolve = () =>
      new Promise<Response>((done) => {
        release = done
      })
    const pending = player.playCollection('new-list', [next, end])
    await vi.waitFor(() => expect(release).toBeTypeOf('function'))
    resolve = () =>
      success
        ? { ...info, quality: 'flac', trackId: next.id }
        : json({ error: { code: 'media_unavailable', message: '不可用' } }, 502)
    await player.setQuality('flac')
    expect(readPlayerSession()).toMatchObject({
      track: { id: next.id },
      collectionId: 'new-list',
      trackIds: [next.id, end.id],
    })
    if (!success) {
      expect(usePlayer.getState().playing).toBe(false)
      expect(currentAudio!.src).toBe('')
    }
    release(json({ ...info, trackId: next.id }))
    await pending
    expect(readPlayerSession().collectionId).toBe('new-list')
  })

  it.each([2, 3])('%i 次重叠切歌后无源回滚到已提交歌曲和集合，保留队列编辑与真实媒体', async (count) => {
    const remaining = { ...track, id: 'demo:remaining' }
    const added = { ...track, id: 'demo:added' }
    await player.playCollection('original-list', [track, remaining])
    await vi.waitFor(() => expect(usePlayer.getState().historyRecorded).toBe(true))
    const previousURL = currentAudio!.src
    const loadCalls = currentAudio!.load.mock.calls.length
    const pauseCalls = currentAudio!.pause.mock.calls.length
    const releases = new Map<string, (value: Response) => void>()
    resolve = (url) =>
      new Promise<Response>((done) => {
        releases.set(decodeURIComponent(url.pathname.split('/').at(-2)!), done)
      })
    const candidates = Array.from({ length: count }, (_, index) => ({
      ...liveTrack,
      id: `wy:pending-${index}`,
    }))
    const pending: Promise<void>[] = []
    for (const candidate of candidates) {
      pending.push(player.playCollection(`candidate-${candidate.id}`, [candidate]))
      await vi.waitFor(() => expect(releases.has(candidate.id)).toBe(true))
    }
    // 候选选择从未提交；对当前队列的编辑、音量和真实播放进度继续有效。
    player.remove(track.id)
    player.remove(remaining.id)
    usePlayer.setState((state) => ({ queue: [...state.queue, added] }))
    const editedQueue = usePlayer.getState().queue
    player.volume(0.34)
    currentAudio!.currentTime = 37
    releases.get(candidates.at(-1)!.id)!(
      json({ error: { code: 'lx_source_required', message: '尚未选择可用的 LX 音源' } }, 409),
    )
    await pending.at(-1)

    expect(usePlayer.getState()).toMatchObject({
      track,
      queue: editedQueue,
      playing: true,
      loading: false,
      position: 37,
      volume: 0.34,
      historyRecorded: true,
    })
    expect(usePlayer.getState()).toMatchObject({
      collectionId: 'original-list',
      trackIds: [track.id, remaining.id],
    })
    expect(currentAudio!.paused).toBe(false)
    expect(currentAudio!.src).toBe(previousURL)
    expect(currentAudio!.load).toHaveBeenCalledTimes(loadCalls)
    expect(currentAudio!.pause).toHaveBeenCalledTimes(pauseCalls)

    // 已取消的中间请求即使不理会 AbortSignal 并迟到成功，也不能恢复候选选择。
    for (const candidate of candidates.slice(0, -1))
      releases.get(candidate.id)!(json({ ...info, trackId: candidate.id }))
    await Promise.all(pending)
    expect(usePlayer.getState().track).toBe(track)
    expect(usePlayer.getState().queue).toBe(editedQueue)
    expect(usePlayer.getState().collectionId).toBe('original-list')
    expect(currentAudio!.src).toBe(previousURL)
  })

  it.each(['pause', 'error', 'ended'] as const)(
    '旧媒体在两次重叠解析之间发生 %s 后，无源回滚不能重新声称它在播放',
    async (interruption) => {
      await player.play(track)
      const second = { ...liveTrack, id: 'wy:second' }
      const third = { ...liveTrack, id: 'wy:third' }
      const releases = new Map<string, (value: Response) => void>()
      resolve = (url) =>
        new Promise<Response>((done) => {
          releases.set(decodeURIComponent(url.pathname.split('/').at(-2)!), done)
        })
      const pendingSecond = player.play(second)
      await vi.waitFor(() => expect(releases.has(second.id)).toBe(true))
      if (interruption === 'pause') currentAudio!.pause()
      else if (interruption === 'error') currentAudio!.fail()
      else currentAudio!.end()
      const pendingThird = player.play(third)
      await vi.waitFor(() => expect(releases.has(third.id)).toBe(true))
      releases.get(third.id)!(json({ error: { code: 'lx_source_required', message: '无可用音源' } }, 409))
      await pendingThird
      releases.get(second.id)!(json({ ...info, trackId: second.id }))
      await pendingSecond

      expect(usePlayer.getState()).toMatchObject({ track, playing: false, loading: false })
      expect(usePlayer.getState().queue).toEqual([track])
    },
  )

  it('重叠解析期间用户取消最新选择，迟到的无源响应不再回滚', async () => {
    await player.play(track)
    const candidates = [
      { ...liveTrack, id: 'wy:second' },
      { ...liveTrack, id: 'wy:third' },
    ]
    const releases = new Map<string, (value: Response) => void>()
    resolve = (url) =>
      new Promise<Response>((done) => {
        releases.set(decodeURIComponent(url.pathname.split('/').at(-2)!), done)
      })
    const pending: Promise<void>[] = []
    for (const candidate of candidates) {
      pending.push(player.play(candidate, [candidate]))
      await vi.waitFor(() => expect(releases.has(candidate.id)).toBe(true))
    }
    player.pause()
    for (const candidate of candidates)
      releases.get(candidate.id)!(json({ error: { code: 'lx_source_required', message: '无可用音源' } }, 409))
    await Promise.all(pending)

    expect(usePlayer.getState()).toMatchObject({ track: candidates[1], playing: false, loading: false })
    expect(usePlayer.getState().queue).toEqual([candidates[1]])
    expect(currentAudio!.paused).toBe(true)
  })

  it.each(['track', 'quality'] as const)(
    '%s 解析无源只撤销暂存字段，保留用户设置、队列编辑与旧媒体真实进度',
    async (reason) => {
      const removed = { ...track, id: 'demo:remove' }
      const remaining = { ...track, id: 'demo:remain' }
      const added = { ...track, id: 'demo:added' }
      await player.playCollection('original-list', [track, removed, remaining])
      await vi.waitFor(() => expect(usePlayer.getState().historyRecorded).toBe(true))
      player.seek(11)
      const original = usePlayer.getState()
      const previousURL = currentAudio!.src
      const loadCalls = currentAudio!.load.mock.calls.length
      const playCalls = currentAudio!.play.mock.calls.length
      queryClient.setQueryData(['/providers'], [liveProvider])
      let release!: (value: Response) => void
      resolve = () =>
        new Promise<Response>((done) => {
          release = done
        })
      const pending =
        reason === 'track' ? player.playCollection('pending-list', [liveTrack]) : player.setQuality('flac')
      await vi.waitFor(() => expect(release).toBeTypeOf('function'))

      // 候选队列不对外发布，追加/移除编辑的仍是用户原来的队列。
      expect(usePlayer.getState().queue).toBe(original.queue)
      player.remove(track.id)
      expect(usePlayer.getState().queue).toBe(original.queue)
      player.remove(removed.id)
      // 与 TrackList「加入队列」相同的公开 store 写入，不能靠只拦 player 方法保护。
      usePlayer.setState((state) => ({ queue: [...state.queue, added] }))
      const editedQueue = usePlayer.getState().queue
      player.volume(0.34)
      player.toggleMute()
      player.setRate(1.5)
      player.cycleMode()
      usePlayer.setState({ autoSwitchSource: false })
      currentAudio!.currentTime = 37
      currentAudio!.duration = 102
      currentAudio!.dispatchEvent(new Event('timeupdate'))
      currentAudio!.dispatchEvent(new Event('durationchange'))

      release(json({ error: { code: 'lx_source_required', message: '需要自定义源' } }, 409))
      await expect(pending).resolves.toBeUndefined()
      expect(usePlayer.getState()).toMatchObject({
        track,
        queue: [track, remaining, added],
        playing: true,
        loading: false,
        recovering: false,
        error: null,
        volume: 0,
        muted: true,
        volumeBeforeMute: 0.34,
        playbackRate: 1.5,
        mode: 'single',
        autoSwitchSource: false,
        position: 37,
        duration: 102,
        historyRecorded: true,
        quality: original.quality,
        requestedQuality: original.requestedQuality,
        resolvedQuality: original.resolvedQuality,
        sourceId: original.sourceId,
        attemptedSources: original.attemptedSources,
        resolvedTrack: original.resolvedTrack,
        availableQualities: original.availableQualities,
      })
      expect(usePlayer.getState().queue).toBe(editedQueue)
      expect(usePlayer.getState().collectionId).toBe('original-list')
      expect(currentAudio).toMatchObject({
        src: previousURL,
        paused: false,
        currentTime: 37,
        volume: 0,
        muted: true,
        playbackRate: 1.5,
      })
      expect(currentAudio!.load).toHaveBeenCalledTimes(loadCalls)
      expect(currentAudio!.play).toHaveBeenCalledTimes(playCalls)
      // 恢复后的持久化也不能写回旧偏好和旧队列。
      player.pause()
      expect(readPlayerSession()).toMatchObject({
        track,
        queue: [track, remaining, added],
        position: 37,
        volume: 0,
        muted: true,
        volumeBeforeMute: 0.34,
        playbackRate: 1.5,
        mode: 'single',
      })
      player.toggleMute()
      expect(usePlayer.getState()).toMatchObject({ volume: 0.34, muted: false })
      expect(currentAudio).toMatchObject({ volume: 0.34, muted: false })
    },
  )

  it('解析期间清空待播后再追加歌曲，无源失败不复活被清空项或候选队列', async () => {
    const removed = { ...track, id: 'demo:clear' }
    const added = { ...track, id: 'demo:after-clear' }
    await player.play(track, [track, removed])
    let release!: (value: Response) => void
    resolve = () =>
      new Promise<Response>((done) => {
        release = done
      })
    const pending = player.play(liveTrack, [liveTrack])
    await vi.waitFor(() => expect(release).toBeTypeOf('function'))
    player.clearQueue()
    expect(usePlayer.getState().queue).toEqual([track])
    usePlayer.setState((state) => ({ queue: [...state.queue, added] }))
    const editedQueue = usePlayer.getState().queue
    release(json({ error: { code: 'lx_source_required', message: '需要自定义源' } }, 409))
    await pending

    expect(usePlayer.getState()).toMatchObject({ track, queue: [track, added], playing: true })
    expect(usePlayer.getState().queue).toBe(editedQueue)
    expect(currentAudio!.paused).toBe(false)
  })

  it.each(['resolved', 'failed'] as const)(
    '并发队列编辑优先于候选整队替换，%s 时只补入选中曲目',
    async (result) => {
      const originalNext = { ...track, id: 'demo:original-next' }
      const added = { ...track, id: 'demo:queued-during-resolve' }
      const candidateNext = { ...liveTrack, id: 'wy:candidate-next' }
      await player.play(track, [track, originalNext])
      let release!: (value: PlayInfo | Response) => void
      resolve = () =>
        new Promise<PlayInfo | Response>((done) => {
          release = done
        })
      const pending = player.play(liveTrack, [liveTrack, candidateNext])
      await vi.waitFor(() => expect(release).toBeTypeOf('function'))
      expect(usePlayer.getState().queue).toEqual([track, originalNext])
      usePlayer.setState((state) => ({ queue: [...state.queue, added] }))
      release(
        result === 'resolved'
          ? { ...info, trackId: liveTrack.id }
          : json({ error: { code: 'invalid_media_result', message: '媒体无效' } }, 502),
      )
      await expect(pending).resolves.toBeUndefined()

      expect(usePlayer.getState()).toMatchObject({
        track: liveTrack,
        queue: [liveTrack, track, originalNext, added],
        playing: result === 'resolved',
        error: result === 'resolved' ? null : '媒体无效',
      })
      expect(useUI.getState().sourceGate).toBeNull()
    },
  )

  it('旧媒体在解析期间自然结束时，源错误只恢复曲目与媒体地址，不伪造继续播放', async () => {
    await player.play(track)
    const previousURL = currentAudio!.src
    const previousQueue = usePlayer.getState().queue
    requests.length = 0
    queryClient.setQueryData(['/providers'], [liveProvider])
    let release!: (value: Response) => void
    resolve = () =>
      new Promise<Response>((done) => {
        release = done
      })
    const pending = player.play(liveTrack, [liveTrack])
    await vi.waitFor(() => expect(release).toBeTypeOf('function'))

    currentAudio!.end()
    release(json({ error: { code: 'lx_source_required', message: '尚未选择可用的 LX 音源' } }, 409))
    await pending

    expect(usePlayer.getState()).toMatchObject({
      track,
      queue: previousQueue,
      playing: false,
      loading: false,
    })
    expect(currentAudio!.src).toBe(previousURL)
    expect(currentAudio!.paused).toBe(true)
    expect(useUI.getState().sourceGate).toBe('play')

    // 只靠解析期间的那一次真实 ended 结算，不人工再补一次 ended。
    await vi.waitFor(() =>
      expect(requests.filter(({ url }) => url.pathname.endsWith('/outcome'))).toHaveLength(1),
    )
    const outcome = requests.find(({ url }) => url.pathname.endsWith('/outcome'))!
    expect(outcome.url.pathname).toBe('/api/v1/library/history/demo%3Aone/outcome')
    expect(outcome.init?.method).toBe('POST')
    expect(JSON.parse(String(outcome.init?.body))).toEqual({
      eventId: expect.any(String),
      dataGeneration: 'a'.repeat(32),
      playedMs: expect.any(Number),
      completed: true,
    })
    expect(playedRequests()).toHaveLength(1)
    expect(requests.filter(({ url }) => url.pathname.endsWith('/history'))).toHaveLength(0)
  })

  it('源错误回滚会恢复旧播放结局计时，不把解析期间的暂停区间算给旧歌', async () => {
    const nowSpy = vi.spyOn(Date, 'now').mockReturnValue(10_000)
    try {
      await player.play(track)
      const previousURL = currentAudio!.src
      requests.length = 0
      queryClient.setQueryData(['/providers'], [liveProvider])
      let release!: (value: Response) => void
      resolve = () =>
        new Promise<Response>((done) => {
          release = done
        })
      const pending = player.play(liveTrack, [liveTrack])
      await vi.waitFor(() => expect(release).toBeTypeOf('function'))

      nowSpy.mockReturnValue(12_000)
      currentAudio!.dispatchEvent(new Event('waiting'))
      nowSpy.mockReturnValue(13_000)
      currentAudio!.dispatchEvent(new Event('playing'))
      nowSpy.mockReturnValue(14_000)
      release(json({ error: { code: 'lx_source_required', message: '尚未选择可用的 LX 音源' } }, 409))
      await pending

      expect(usePlayer.getState()).toMatchObject({ track, playing: true, loading: false })
      expect(currentAudio!.src).toBe(previousURL)
      expect(currentAudio!.paused).toBe(false)

      nowSpy.mockReturnValue(15_000)
      usePlayer.setState({ queue: [] })
      currentAudio!.end()
      await vi.waitFor(() =>
        expect(requests.filter(({ url }) => url.pathname.endsWith('/outcome'))).toHaveLength(1),
      )
      const outcome = requests.find(({ url }) => url.pathname.endsWith('/outcome'))!
      expect(outcome.url.pathname).toBe('/api/v1/library/history/demo%3Aone/outcome')
      expect(outcome.init?.method).toBe('POST')
      expect(JSON.parse(String(outcome.init?.body))).toEqual({
        eventId: expect.any(String),
        dataGeneration: 'a'.repeat(32),
        playedMs: 4_000,
        completed: true,
      })
      expect(requests.filter(({ url }) => url.pathname.endsWith('/history'))).toHaveLength(0)
    } finally {
      nowSpy.mockRestore()
    }
  })

  it('无源回滚时旧媒体仍在缓冲，不把回滚到真实 playing 之间的时间计入收听', async () => {
    const nowSpy = vi.spyOn(Date, 'now').mockReturnValue(10_000)
    try {
      await player.play(track)
      requests.length = 0
      let release!: (value: Response) => void
      resolve = () =>
        new Promise<Response>((done) => {
          release = done
        })
      const pending = player.play(liveTrack)
      await vi.waitFor(() => expect(release).toBeTypeOf('function'))
      nowSpy.mockReturnValue(12_000)
      currentAudio!.dispatchEvent(new Event('waiting'))
      nowSpy.mockReturnValue(13_000)
      release(json({ error: { code: 'lx_source_required', message: '需要自定义源' } }, 409))
      await pending

      nowSpy.mockReturnValue(14_000)
      currentAudio!.dispatchEvent(new Event('playing'))
      nowSpy.mockReturnValue(15_000)
      usePlayer.setState({ queue: [] })
      currentAudio!.end()
      await vi.waitFor(() =>
        expect(requests.filter(({ url }) => url.pathname.endsWith('/outcome'))).toHaveLength(1),
      )
      const outcome = requests.find(({ url }) => url.pathname.endsWith('/outcome'))!
      expect(outcome.url.pathname).toBe('/api/v1/library/history/demo%3Aone/outcome')
      expect(JSON.parse(String(outcome.init?.body))).toEqual({
        eventId: expect.any(String),
        dataGeneration: 'a'.repeat(32),
        playedMs: 3_000,
        completed: true,
      })
      expect(requests.filter(({ url }) => url.pathname.endsWith('/history'))).toHaveLength(0)
    } finally {
      nowSpy.mockRestore()
    }
  })

  it('invalid_media_result 不使用无源回滚，停止旧媒体且只结算旧歌曲实际收听', async () => {
    const nowSpy = vi.spyOn(Date, 'now').mockReturnValue(10_000)
    try {
      await player.play(track)
      await vi.waitFor(() => expect(usePlayer.getState().historyRecorded).toBe(true))
      requests.length = 0
      nowSpy.mockReturnValue(12_000)
      resolve = () => json({ error: { code: 'invalid_media_result', message: '音源脚本返回结果无效' } }, 502)
      await player.play(liveTrack)
      expect(usePlayer.getState()).toMatchObject({
        track: liveTrack,
        queue: [track, liveTrack],
        playing: false,
        loading: false,
        historyRecorded: false,
        error: '音源脚本返回结果无效',
      })
      expect(currentAudio).toMatchObject({ src: '', paused: true })
      expect(useUI.getState().sourceGate).toBeNull()
      await vi.waitFor(() =>
        expect(requests.filter(({ url }) => url.pathname.endsWith('/outcome'))).toHaveLength(1),
      )
      const outcome = requests.find(({ url }) => url.pathname.endsWith('/outcome'))!
      expect(outcome.url.pathname).toBe('/api/v1/library/history/demo%3Aone/outcome')
      expect(JSON.parse(String(outcome.init?.body))).toEqual({
        eventId: expect.any(String),
        dataGeneration: 'a'.repeat(32),
        playedMs: 2_000,
        completed: false,
      })
      nowSpy.mockReturnValue(20_000)
      player.stop()
      await flushPendingPlayOutcomes()
      expect(requests.filter(({ url }) => url.pathname.endsWith('/outcome'))).toHaveLength(1)
      expect(requests.filter(({ url }) => url.pathname.endsWith('/history'))).toHaveLength(0)
    } finally {
      nowSpy.mockRestore()
    }
  })

  it('用户在解析期间暂停会取消新请求，不被迟到的无源错误恢复为播放', async () => {
    await player.play(track)
    queryClient.setQueryData(['/providers'], [liveProvider])
    let release!: (value: Response) => void
    resolve = () =>
      new Promise<Response>((done) => {
        release = done
      })
    const pending = player.play(liveTrack, [liveTrack])
    await vi.waitFor(() => expect(release).toBeTypeOf('function'))

    player.pause()
    release(json({ error: { code: 'lx_source_required', message: '尚未选择可用的 LX 音源' } }, 409))
    await pending

    expect(usePlayer.getState()).toMatchObject({
      track: liveTrack,
      queue: [liveTrack],
      playing: false,
      loading: false,
    })
    expect(currentAudio!.paused).toBe(true)
    expect(useUI.getState().sourceGate).toBeNull()
  })
})

describe('play-info 共享后端合同', () => {
  const streamId = 'ABCD2345EFGH6789JKLM'
  const relay = window.location.origin + '/api/v1/tracks/wy%3Aonline-one/stream?ref=' + streamId
  const live = { ...info, trackId: liveTrack.id, streamId, sourceId: 'source-a' }
  it.each(['phone', 'lan', 'desktop'])('%s 自动模式先直连，同曲中转保留进度、规格和历史', async (mode) => {
    if (mode === 'phone') vi.stubGlobal('navigator', { maxTouchPoints: 5 })
    vi.stubGlobal('isSecureContext', mode !== 'lan')
    settings.autoSwitchSource = false
    const audioSpec = { codec: 'flac', sampleRate: 48000, bitDepth: 16 }
    resolve = () => ({ ...live, audioSpec, quality: 'flac' })
    await player.play(liveTrack)
    expect(playedRequests()[0].url.searchParams.get('stream')).toBe('1')
    expect(currentAudio!.src).toBe(info.url)
    player.setRate(1.5)
    player.seek(27)
    currentAudio!.fail(2)
    await vi.waitFor(() => expect(usePlayer.getState().playing).toBe(true))
    expect(currentAudio).toMatchObject({ src: relay, currentTime: 27, playbackRate: 1.5 })
    expect(usePlayer.getState()).toMatchObject({
      sourceId: 'source-a',
      audioSpec: { ...audioSpec, codec: 'FLAC' },
    })
    expect(playedRequests()).toHaveLength(1)
    expect(
      requests.filter((r) => r.url.pathname.endsWith('/history') && r.init?.method === 'POST'),
    ).toHaveLength(1)
  })
  it.each([undefined, '../../download?x=1'])(
    '旧后端或无效的音频引用仍使用经过校验的外部地址 %s',
    async (streamId) => {
      vi.stubGlobal('isSecureContext', false)
      resolve = () => ({ ...info, trackId: liveTrack.id, streamId })
      await player.play(liveTrack)
      expect(currentAudio!.src).toBe(info.url)
    },
  )
  it('设备直连不申请也不使用意外返回的中转引用，演示曲目同样不申请', async () => {
    setAudioTransport('direct')
    resolve = () => live
    await player.play(liveTrack)
    expect(currentAudio!.src).toBe(info.url)
    setAudioTransport('relay')
    resolve = () => info
    await player.play(track)
    expect(playedRequests().map(({ url }) => url.searchParams.has('stream'))).toEqual([false, false])
  })
  it('指定服务器中转时不直连，旧后端不提供有效引用时明确提示', async () => {
    setAudioTransport('relay')
    resolve = () => live
    await player.play(liveTrack)
    expect(currentAudio!.src).toBe(relay)
    expect(playedRequests()[0].url.searchParams.get('stream')).toBe('1')
    resolve = () => ({ ...live, streamId: '../bad' })
    await player.retry()
    expect(usePlayer.getState().error).toContain('服务器中转')
    expect(currentAudio!.src).toBe('')
  })
  it('直连启动挂起时改走中转，之后中转也失败才排除原音源', async () => {
    vi.useFakeTimers()
    player.setRate(1)
    currentAudio!.play.mockImplementationOnce(() => new Promise<void>(() => {}))
    resolve = () => live
    const first = player.play(liveTrack)
    await vi.advanceTimersByTimeAsync(3400)
    expect(currentAudio!.src).toBe(live.url)
    await vi.advanceTimersByTimeAsync(100)
    await first
    expect(currentAudio!.src).toBe(relay)
    expect(playedRequests()).toHaveLength(1)
    resolve = () => ({ ...live, sourceId: 'source-b', url: 'https://other.example.org/song' })
    currentAudio!.fail(2)
    await vi.advanceTimersByTimeAsync(1)
    expect(playedRequests()).toHaveLength(2)
    expect(playedRequests()[1].url.searchParams.get('excludeSources')).toBe(live.sourceId)
    expect(currentAudio!.src).toBe('https://other.example.org/song')
  })
  it('浏览器拒绝自动播放时留在直连，手动重试不走中转', async () => {
    player.setRate(1)
    currentAudio!.play.mockRejectedValueOnce(new DOMException('blocked', 'NotAllowedError'))
    resolve = () => live
    await player.play(liveTrack)
    expect(usePlayer.getState().error).toContain('自动播放')
    await player.retry()
    expect(currentAudio).toMatchObject({ src: live.url, paused: false })
    expect(playedRequests()).toHaveLength(1)
  })
  it('已过期的备用引用不能接管直连，正常换源', async () => {
    resolve = () => ({ ...live, expiresAt: new Date(Date.now() - 1000).toISOString() })
    await player.play(liveTrack)
    resolve = () => ({ ...live, sourceId: 'source-b', url: 'https://other.example.org/audio' })
    currentAudio!.fail(2)
    await vi.waitFor(() => expect(usePlayer.getState().sourceId).toBe('source-b'))
    expect(playedRequests()).toHaveLength(2)
    expect(currentAudio!.src).toBe('https://other.example.org/audio')
  })
  it('直连成功后刷新不会把备用引用变成中转播放，也不会保存签名地址', async () => {
    resolve = () => ({ ...live, url: live.url + '?token=PRIVATE' })
    await player.play(liveTrack)
    window.dispatchEvent(new PageTransitionEvent('pagehide'))
    expect(JSON.stringify(sessionStorage)).not.toMatch(/PRIVATE|media\.example\.org|ABCD2345EFGH6789JKLM/)
    sessionStorage.clear()
  })
  it('听书直连在元数据前失败，切到中转后仍定位用户指定的章节进度', async () => {
    const chapter = { ...liveTrack, id: 'kw:112233', providerId: 'kw', bookAlbumId: '5678' }
    resolve = () => ({ ...live, trackId: 'kw:112233@5678' })
    player.setRate(1)
    currentAudio!.play.mockRejectedValueOnce(new DOMException('network', 'NotSupportedError'))
    currentAudio!.autoMetadata = false
    await player.play(chapter, [chapter], { position: 36 })
    expect(currentAudio!.src).toContain('/kw%3A112233%405678/stream?ref=' + streamId)
    currentAudio!.metadata()
    expect(currentAudio!.currentTime).toBe(36)
    expect(playedRequests()).toHaveLength(1)
  })
  it('直接请求原 play-info 路由，不先探测 play 别名', async () => {
    await player.play(track)
    expect(playedRequests()).toHaveLength(1)
    expect(playedRequests()[0].url.pathname).toBe('/api/v1/tracks/demo%3Aone/play-info')
  })
  it.each([404, 405, 502])('play-info 返回 %i 后保留错误，不重复请求另一路由', async (status) => {
    resolve = () => json({ error: { code: 'unavailable', message: '解析不可用' } }, status)
    await player.play(track)
    expect(playedRequests()).toHaveLength(1)
    expect(playedRequests()[0].url.pathname).toMatch(/\/play-info$/)
    expect(usePlayer.getState()).toMatchObject({ playing: false, loading: false, error: '解析不可用' })
  })
})

describe('当前媒体的音频规格', () => {
  it('地址返回后立即播放，收到实测规格再更新音质', async () => {
    const audioSpec = { codec: 'FLAC', bitDepth: 24, sampleRate: 96_000 }
    resolve = () => ({ ...info, quality: 'master', qualityReported: false, audioSpecId: 'reference' })
    let complete!: (result: Response) => void
    specResponse = () =>
      new Promise((done) => {
        complete = done
      })

    await player.play(track)
    expect(usePlayer.getState()).toMatchObject({ playing: true, audioSpec: null, resolvedQuality: null })
    expect(specRequests()).toHaveLength(1)
    expect(specRequests()[0].url.pathname).toBe('/api/v1/tracks/demo%3Aone/audio-spec')
    expect(specRequests()[0].url.searchParams.get('ref')).toBe('reference')

    complete(json({ audioSpec }))
    await vi.waitFor(() =>
      expect(usePlayer.getState()).toMatchObject({
        audioSpec,
        resolvedQuality: 'flac24bit',
        requestedQuality: 'standard',
        playing: true,
      }),
    )
    expect(playedRequests()).toHaveLength(1)
    expect(specRequests()).toHaveLength(1)
  })

  it('切歌取消旧规格探测，迟到结果不会覆盖当前歌曲', async () => {
    let complete!: (result: Response) => void
    resolve = () => ({ ...info, audioSpecId: 'old' })
    specResponse = () =>
      new Promise((done) => {
        complete = done
      })
    await player.play(track)
    const before = specRequests()[0].init?.signal
    const next = { ...track, id: 'demo:next' }
    resolve = () => ({ ...info, quality: '320k', qualityReported: true, trackId: next.id })
    await player.play(next)

    expect(before?.aborted).toBe(true)
    complete(json({ audioSpec: { codec: 'WAV', bitDepth: 24 } }))
    await Promise.resolve()
    expect(usePlayer.getState()).toMatchObject({ track: next, resolvedQuality: '320k', audioSpec: null })
    expect(specRequests()).toHaveLength(1)
  })

  it('探测失败保留已上报档位，暂停与继续均不会重试', async () => {
    resolve = () => ({ ...info, quality: '128k', qualityReported: true, audioSpecId: 'reference' })
    specResponse = () => json({ error: { code: 'unavailable', message: '未探测到规格' } }, 502)
    await player.play(track)
    player.pause()
    player.resume()
    await vi.waitFor(() =>
      expect(usePlayer.getState()).toMatchObject({
        playing: true,
        error: null,
        audioSpec: null,
        resolvedQuality: '128k',
      }),
    )
    expect(specRequests()).toHaveLength(1)
  })

  it('切换音质失败后保留当前实测音频规格，清空会话后清除规格', async () => {
    const audioSpec = { codec: 'MP3', bitrateKbps: 128, sampleRate: 44_100 }
    resolve = () => ({ ...info, audioSpecId: 'reference' })
    specResponse = () => json({ audioSpec })
    await player.play(track)
    await vi.waitFor(() => expect(usePlayer.getState().audioSpec).toEqual(audioSpec))

    resolve = () => json({ error: { code: 'unavailable', message: '无法切换' } }, 502)
    await player.setQuality('flac')
    expect(usePlayer.getState()).toMatchObject({ playing: true, audioSpec, resolvedQuality: '128k' })

    player.stop()
    expect(usePlayer.getState()).toMatchObject({ audioSpec: null, resolvedQuality: null })
  })
})

describe('默认音质、倍速与音质重解析', () => {
  it('保留实际AAC编码与码率，但不把返回描述加入可请求音质菜单', async () => {
    resolve = () => ({ ...info, quality: 'aac100k', mimeType: 'audio/aac' })
    await player.play(track)
    expect(usePlayer.getState()).toMatchObject({
      playing: true,
      requestedQuality: 'standard',
      resolvedQuality: 'aac100k',
    })
    expect(usePlayer.getState().availableQualities).not.toContain('aac100k')
    expect(playedRequests()).toHaveLength(1)
  })

  it('自动音质不沿用队列中的旧320k；页面origin发送给后端', async () => {
    await player.play({ ...track, qualities: ['320k'] })
    expect(playedRequests()[0].url.searchParams.get('quality')).toBe('standard')
    expect(new Headers(playedRequests()[0].init?.headers).get('X-Melora-Origin')).toBe(window.location.origin)
    expect(usePlayer.getState().playing).toBe(true)
  })
  it('设置默认音质真实参与解析，不因为旧目录未列出而静默回退', async () => {
    settings.defaultQuality = 'flac'
    resolve = () => ({ ...info, quality: 'flac', sourceId: 'source-a' })
    await player.play({ ...track, qualities: [] })
    expect(playedRequests()[0].url.searchParams.get('quality')).toBe('flac')
    expect(usePlayer.getState().resolvedQuality).toBe('flac')
  })
  it.each(['retry', 'resume'] as const)('新曲目的 %s 使用自己的请求音质与断点', async (action) => {
    settings.defaultQuality = 'flac'
    await player.play(track)
    const next = { ...track, id: 'demo:next', qualities: ['standard', '128k'] }
    settings.defaultQuality = '128k'
    let complete!: (value: Response) => void
    resolve = () =>
      new Promise((done) => {
        complete = done
      })
    const selecting = player.play(next)
    await vi.waitFor(() => expect(playedRequests()).toHaveLength(2))
    expect(playedRequests()[1]!.url.searchParams.get('quality')).toBe('128k')
    player.seek(17)
    if (action === 'resume') player.pause()
    complete(json({ error: { code: 'unavailable', message: '暂时不可用' } }, 502))
    await selecting

    expect(usePlayer.getState()).toMatchObject({
      track: next,
      playing: false,
      requestedQuality: '128k',
      resolvedQuality: null,
    })
    expect(usePlayer.getState().quality).toBe('128k')
    if (action === 'resume') expect(readPlayerSession()).toMatchObject({ track: next, quality: '128k' })
    resolve = (url) =>
      url.searchParams.get('quality') === '128k'
        ? { ...info, trackId: next.id, quality: '128k' }
        : json({ error: { code: 'unsupported_quality', message: '音质不支持' } }, 422)
    await player[action]()
    await vi.waitFor(() => expect(playedRequests()).toHaveLength(3))
    expect(playedRequests()[2]!.url.searchParams.get('quality')).toBe('128k')
    await vi.waitFor(() =>
      expect(usePlayer.getState()).toMatchObject({ playing: true, quality: '128k', position: 17 }),
    )
  })
  it('倍速立即写入同一个Audio，重新加载媒体仍保留倍速', async () => {
    await player.play(track)
    const element = currentAudio!
    player.setRate(1.5)
    expect(element.playbackRate).toBe(1.5)
    expect(usePlayer.getState().playbackRate).toBe(1.5)
    await player.setQuality('flac')
    expect(currentAudio).toBe(element)
    expect(element.playbackRate).toBe(1.5)
    player.setRate(Number.NaN)
    player.setRate(8)
    expect(element.playbackRate).toBe(1.5)
  })
  it('音质切换保留暂停与进度，metadata期间不回写零', async () => {
    await player.play(track)
    player.seek(37)
    player.pause()
    currentAudio!.autoMetadata = false
    await player.setQuality('flac')
    expect(playedRequests().at(-1)?.url.searchParams.get('quality')).toBe('flac')
    expect(usePlayer.getState().position).toBe(37)
    expect(usePlayer.getState().playing).toBe(false)
    currentAudio!.dispatchEvent(new Event('timeupdate'))
    expect(usePlayer.getState().position).toBe(37)
    currentAudio!.metadata()
    expect(currentAudio!.currentTime).toBe(37)
    expect(currentAudio!.paused).toBe(true)
  })
  it('正在播放的歌曲切换音质后仍播放且保持当前位置', async () => {
    await player.play(track)
    player.seek(24)
    await player.setQuality('320k')
    expect(currentAudio!.currentTime).toBe(24)
    expect(usePlayer.getState().playing).toBe(true)
  })
  it('暂停时切换音质，系统继续播放沿用在途解析和指定进度', async () => {
    await player.play(track)
    player.pause()
    player.seek(23)
    let finish!: (value: PlayInfo) => void
    resolve = () =>
      new Promise((done) => {
        finish = done
      })
    const switching = player.setQuality('flac')
    await vi.waitFor(() => expect(playedRequests()).toHaveLength(2))
    const request = playedRequests()[1]!
    const finishSwitch = finish

    player.resume()
    await new Promise((done) => setTimeout(done, 0))
    expect(request.init?.signal?.aborted).toBe(false)
    expect(playedRequests()).toHaveLength(2)
    finishSwitch({ ...info, url: 'https://media.example.org/flac.ogg', quality: 'flac' })
    await switching

    expect(currentAudio).toMatchObject({ src: 'https://media.example.org/flac.ogg', currentTime: 23 })
    expect(usePlayer.getState()).toMatchObject({ quality: 'flac', playing: true, position: 23 })
  })
  it.each([undefined, 70])('取消正在解析的音质后从旧媒体的进度恢复播放（拖动=%s）', async (seek) => {
    await player.play(track)
    player.seek(24)
    const element = currentAudio!
    const loads = element.load.mock.calls.length
    let release!: (response: Response) => void
    resolve = () =>
      new Promise<Response>((done) => {
        release = done
      })
    const switching = player.setQuality('flac')
    await vi.waitFor(() => expect(release).toBeTypeOf('function'))

    element.currentTime = 32
    element.dispatchEvent(new Event('timeupdate'))
    if (seek !== undefined) player.seek(seek)
    player.toggle()
    release(json({ ...info, url: 'https://media.example.org/one.flac', quality: 'flac' }))
    await switching

    const position = seek ?? 32
    expect(usePlayer.getState()).toMatchObject({
      position,
      playing: false,
      loading: false,
      quality: 'standard',
      requestedQuality: 'standard',
    })
    expect(element).toMatchObject({ src: info.url, currentTime: position, paused: true })
    player.toggle()
    await vi.waitFor(() => expect(usePlayer.getState().playing).toBe(true))
    expect(playedRequests()).toHaveLength(2)
    expect(element.load).toHaveBeenCalledTimes(loads)
  })
  it.each([false, true])('音质失败回滚后，仅旧媒体仍在缓冲时允许自动换源（缓冲=%s）', async (waiting) => {
    vi.useFakeTimers()
    await player.play(track)
    let release!: (response: Response) => void
    resolve = () =>
      new Promise<Response>((done) => {
        release = done
      })
    const switching = player.setQuality('flac')
    await vi.waitFor(() => expect(release).toBeTypeOf('function'))
    const element = currentAudio!
    if (waiting) element.dispatchEvent(new Event('waiting'))
    release(json({ error: { code: 'lx_resolve_failed', message: '解析失败' } }, 502))
    await switching
    const attempts = playedRequests().length
    resolve = () => ({ ...info, url: 'https://media.example.org/new.ogg', sourceId: 'source-b' })
    if (!waiting) {
      element.currentTime = 12
      element.dispatchEvent(new Event('timeupdate'))
    }
    await vi.advanceTimersByTimeAsync(15_000)
    expect(playedRequests()).toHaveLength(attempts + (waiting ? 1 : 0))
    expect(element.src).toBe(waiting ? 'https://media.example.org/new.ogg' : info.url)
  })
  it.each(['success', 'failure'] as const)(
    '音质解析 %s 使用旧媒体在等待期间继续推进的进度',
    async (result) => {
      await player.play(track)
      player.seek(24)
      const element = currentAudio!
      const loaded = element.load.mock.calls.length
      const played = element.play.mock.calls.length
      const paused = element.pause.mock.calls.length
      let release!: (response: Response) => void
      resolve = () =>
        new Promise<Response>((done) => {
          release = done
        })
      const switching = player.setQuality('flac')
      await vi.waitFor(() => expect(release).toBeTypeOf('function'))

      element.currentTime = 32
      element.dispatchEvent(new Event('timeupdate'))
      release(
        result === 'success'
          ? json({ ...info, url: 'https://media.example.org/one.flac', quality: 'flac' })
          : json({ error: { code: 'lx_resolve_failed', message: '解析失败' } }, 502),
      )
      await switching
      expect(element.currentTime).toBe(32)
      expect(usePlayer.getState()).toMatchObject({ position: 32, playing: true })
      if (result === 'failure') {
        expect(element.src).toBe(info.url)
        expect(element.pause).toHaveBeenCalledTimes(paused)
        expect(element.load).toHaveBeenCalledTimes(loaded)
        expect(element.play).toHaveBeenCalledTimes(played)
      }
    },
  )

  it('切换音质期间主动拖动进度后，后续同曲音质选择沿用该位置', async () => {
    await player.play(track)
    player.seek(24)
    const releases = new Map<string, (response: Response) => void>()
    resolve = (url) =>
      new Promise<Response>((done) => {
        releases.set(url.searchParams.get('quality')!, done)
      })
    const first = player.setQuality('flac')
    await vi.waitFor(() => expect(releases.has('flac')).toBe(true))
    player.seek(70)
    const second = player.setQuality('320k')
    await vi.waitFor(() => expect(releases.has('320k')).toBe(true))
    currentAudio!.currentTime = 31
    releases.get('320k')!(json({ ...info, quality: '320k' }))
    releases.get('flac')!(json({ ...info, quality: 'flac' }))
    await Promise.all([first, second])
    expect(currentAudio!.currentTime).toBe(70)
    expect(usePlayer.getState()).toMatchObject({ position: 70, resolvedQuality: '320k', playing: true })
  })
  it('音质请求失败恢复原媒体与暂停状态，不标为切换成功', async () => {
    await player.play(track)
    player.seek(19)
    player.pause()
    resolve = () => json({ error: { code: 'unsupported_quality', message: '没有该音质' } }, 422)
    await player.setQuality('flac')
    expect(currentAudio!.src).toBe(info.url)
    expect(currentAudio!.currentTime).toBe(19)
    expect(currentAudio!.paused).toBe(true)
    expect(usePlayer.getState().quality).toBe('standard')
    expect(usePlayer.getState().error).toContain('保留原音质')
  })

  it('新音质播放器初始化失败后，旧媒体从用户指定的位置继续播放', async () => {
    await player.play(track)
    const element = currentAudio!
    player.seek(24)
    const originalURL = element.src
    let release!: (response: Response) => void
    resolve = () =>
      new Promise<Response>((done) => {
        release = done
      })
    element.load.mockImplementationOnce(() => {
      throw new Error('媒体无法打开')
    })
    const pending = player.setQuality('flac')
    await vi.waitFor(() => expect(release).toBeTypeOf('function'))
    player.seek(70)
    release(json({ ...info, url: 'https://media.example.org/one.flac', quality: 'flac' }))
    await pending
    expect(usePlayer.getState()).toMatchObject({ position: 70, playing: true, resolvedQuality: '128k' })
    expect(element).toMatchObject({ src: originalURL, currentTime: 70, paused: false })
  })
  it.each(['pause', 'end'] as const)(
    '音质解析期间旧媒体 %s 后，解析失败恢复原音质但不重新播放',
    async (event) => {
      await player.play(track)
      player.seek(19)
      const playCalls = currentAudio!.play.mock.calls.length
      let release!: (value: Response) => void
      resolve = () =>
        new Promise<Response>((done) => {
          release = done
        })
      const pending = player.setQuality('flac')
      await vi.waitFor(() => expect(release).toBeTypeOf('function'))
      currentAudio![event]()
      release(json({ error: { code: 'lx_resolve_failed', message: '解析失败' } }, 502))
      await expect(pending).resolves.toBeUndefined()
      expect(usePlayer.getState()).toMatchObject({
        track,
        quality: 'standard',
        position: 19,
        playing: false,
        loading: false,
        recovering: false,
      })
      expect(usePlayer.getState().error).toContain('保留原音质')
      expect(currentAudio).toMatchObject({ src: info.url, currentTime: 19, paused: true })
      expect(currentAudio!.play).toHaveBeenCalledTimes(playCalls)
    },
  )
  it('菜单只列音源声明的档位，目录和单次解析结果不会扩充选项', async () => {
    expect(
      availableQualities(
        { ...track, qualities: ['320k'], catalogQualities: ['master'] },
        { ...info, quality: 'flac' },
      ),
    ).toEqual(['standard', '320k'])
    expect(availableQualities({ ...track, qualities: [] })).toEqual(['standard'])
    expect(availableQualities(track, { ...info, resolvedTrack: { ...track, qualities: ['128k'] } })).toEqual([
      'standard',
      '128k',
    ])
    await player.play({ ...track, qualities: ['standard'] })
    const count = playedRequests().length
    await player.setQuality('flac')
    expect(playedRequests()).toHaveLength(count)
  })
})

describe('异步竞态与有界换源', () => {
  const directoryMessages = { empty: '目录为空', error: '目录加载失败' }

  it('系统继续播放不会撤销已经开始解析的目录点播', async () => {
    await player.play(track)
    const episode = { ...track, id: 'demo:pending-episode' }
    let finish!: (value: PlayInfo) => void
    resolve = () =>
      new Promise((done) => {
        finish = done
      })
    const pending = player.playDirectory('book', '听书', async () => [episode], directoryMessages)
    await vi.waitFor(() => expect(playedRequests()).toHaveLength(2))
    const request = playedRequests()[1]!

    player.resume()
    expect(request.init?.signal?.aborted).toBe(false)
    finish({ ...info, trackId: episode.id, url: 'https://media.example.org/episode.ogg' })
    await pending

    expect(playedRequests()).toHaveLength(2)
    expect(usePlayer.getState()).toMatchObject({ track: episode, collectionId: 'book', playing: true })
  })

  it.each(['play', 'pause', 'stop'] as const)('%s 作废仍在等待的目录点播', async (action) => {
    await player.play(track)
    useUI.setState({ toast: null })
    const episode = { ...track, id: 'demo:late-episode' }
    const manualTrack = { ...track, id: 'demo:manual-track' }
    let finish!: (value: Track[]) => void
    const pending = player.playDirectory(
      'book-old',
      '迟到的书',
      () =>
        new Promise((done) => {
          finish = done
        }),
      directoryMessages,
    )
    expect(usePlayer.getState().pendingCollectionId).toBe('book-old')

    if (action === 'play') await player.play(manualTrack)
    else player[action]()
    finish([episode])
    await pending

    const state = usePlayer.getState()
    expect(state.pendingCollectionId).toBeNull()
    expect(state.track?.id ?? null).toBe(
      action === 'stop' ? null : action === 'play' ? manualTrack.id : track.id,
    )
    expect(state.playing).toBe(action === 'play')
    expect(playedRequests().some(({ url }) => decodeURIComponent(url.pathname).includes(episode.id))).toBe(
      false,
    )
    expect(useUI.getState().toast).toBeNull()
  })

  it('榜单点播接管正在解析的听书，期间保留已播放曲目和进度', async () => {
    await player.play(track)
    player.seek(21)
    useUI.setState({ toast: null })
    const episode = { ...track, id: 'demo:episode' }
    const chartTrack = { ...track, id: 'demo:chart-track' }
    let finishEpisode!: (result: PlayInfo) => void
    const pendingEpisode = new Promise<PlayInfo>((done) => {
      finishEpisode = done
    })
    resolve = (url) => {
      const id = decodeURIComponent(url.pathname.split('/').at(-2)!)
      return id === episode.id ? pendingEpisode : { ...info, trackId: id }
    }
    const book = player.playDirectory('book', '听书', async () => [episode], directoryMessages)
    await vi.waitFor(() => expect(playedRequests()).toHaveLength(2))
    expect(usePlayer.getState().track?.id).toBe(episode.id)
    let finishChart!: (value: Track[]) => void
    const chart = player.playDirectory(
      'chart',
      '榜单',
      () =>
        new Promise((done) => {
          finishChart = done
        }),
      directoryMessages,
    )
    expect(playedRequests()[1]?.init?.signal?.aborted).toBe(true)
    expect(usePlayer.getState()).toMatchObject({ track, position: 21, playing: true })

    finishEpisode({ ...info, trackId: episode.id })
    await book
    expect(usePlayer.getState()).toMatchObject({ track, position: 21, pendingCollectionId: 'chart' })
    expect(useUI.getState().toast).toBeNull()
    finishChart([chartTrack])
    await chart
    expect(usePlayer.getState()).toMatchObject({
      track: chartTrack,
      collectionId: 'chart',
      pendingCollectionId: null,
    })
    expect(useUI.getState().toast?.message).toBe('开始播放：榜单')
  })

  it('过期的目录读取失败不覆盖最新点播提示', async () => {
    let rejectEarlier!: (error: Error) => void
    const earlier = player.playDirectory(
      'earlier',
      '旧榜单',
      () =>
        new Promise((_, reject) => {
          rejectEarlier = reject
        }),
      directoryMessages,
    )
    await player.playDirectory('latest', '新专辑', async () => [track], directoryMessages)
    rejectEarlier(new Error('旧请求失败'))
    await earlier
    expect(useUI.getState().toast?.message).toBe('开始播放：新专辑')
  })

  it('当前队列自动接播时继续等待用户点选的目录', async () => {
    const next = { ...track, id: 'demo:queue-next' }
    const episode = { ...track, id: 'demo:book-chapter' }
    await player.play(track, [track, next])
    let finish!: (value: Track[]) => void
    const book = player.playDirectory(
      'book',
      '听书',
      () =>
        new Promise((done) => {
          finish = done
        }),
      directoryMessages,
    )
    currentAudio!.end()
    await vi.waitFor(() => expect(usePlayer.getState()).toMatchObject({ track: next, playing: true }))
    expect(usePlayer.getState().pendingCollectionId).toBe('book')
    finish([episode])
    await book
    expect(usePlayer.getState()).toMatchObject({
      track: episode,
      collectionId: 'book',
      pendingCollectionId: null,
    })
  })

  it('后返回的旧歌曲请求不能覆盖最新歌曲', async () => {
    let finish!: (value: PlayInfo) => void
    const delayed = new Promise<PlayInfo>((done) => {
      finish = done
    })
    resolve = (url) =>
      decodeURIComponent(url.pathname).includes(track.id)
        ? delayed
        : { ...info, trackId: 'demo:two', url: 'https://media.example.org/two.ogg' }
    const first = player.play(track)
    await vi.waitFor(() => expect(playedRequests()).toHaveLength(1))
    await player.play({ ...track, id: 'demo:two', title: 'Two' })
    finish(info)
    await first
    expect(usePlayer.getState().track?.id).toBe('demo:two')
    expect(currentAudio!.src).toContain('/two.ogg')
  })
  it('取消解析后迟到响应不能开始播放', async () => {
    let finish!: (value: PlayInfo) => void
    resolve = () =>
      new Promise((done) => {
        finish = done
      })
    const task = player.play(track)
    await vi.waitFor(() => expect(playedRequests()).toHaveLength(1))
    player.toggle()
    finish(info)
    await task
    expect(usePlayer.getState().playing).toBe(false)
    expect(usePlayer.getState().loading).toBe(false)
    expect(currentAudio!.src).toBe('')
  })
  it('媒体失败排除已失败源；后端返回新源后仍是原队列歌曲', async () => {
    resolve = (url) => ({
      ...info,
      sourceId: url.searchParams.has('excludeSources') ? 'source-b' : 'source-a',
      attemptedSources: ['source-a'],
      url: url.searchParams.has('excludeSources') ? 'https://media.example.org/b.ogg' : info.url,
    })
    await player.play(track)
    player.seek(32)
    currentAudio!.fail()
    await vi.waitFor(() => expect(usePlayer.getState().sourceId).toBe('source-b'))
    expect(playedRequests().at(-1)?.url.searchParams.get('excludeSources')).toBe('source-a')
    expect(currentAudio!.currentTime).toBe(32)
    expect(usePlayer.getState().track?.id).toBe(track.id)
    expect(usePlayer.getState().queue).toEqual([track])
  })
  it('媒体下载停滞但仍在播放时保持当前音源', async () => {
    vi.useFakeTimers()
    await player.play(track)
    const element = currentAudio!
    resolve = () => ({ ...info, url: 'https://media.example.org/new.ogg', sourceId: 'source-b' })
    element.dispatchEvent(new Event('stalled'))
    element.currentTime = 12
    element.dispatchEvent(new Event('timeupdate'))
    await vi.advanceTimersByTimeAsync(15_000)

    expect(playedRequests()).toHaveLength(1)
    expect(element.src).toBe(info.url)
    expect(usePlayer.getState()).toMatchObject({ playing: true, position: 12 })
  })
  it('暂停时自动换源保留进度、倍速与队列，metadata前不归零', async () => {
    resolve = (url) => ({
      ...info,
      sourceId: url.searchParams.has('excludeSources') ? 'source-b' : 'source-a',
      attemptedSources: ['source-a'],
      url: url.searchParams.has('excludeSources') ? 'https://media.example.org/b.ogg' : info.url,
    })
    await player.play(track)
    player.seek(31)
    player.pause()
    player.setRate(1.5)
    currentAudio!.autoMetadata = false
    currentAudio!.fail()
    await vi.waitFor(() => expect(usePlayer.getState().sourceId).toBe('source-b'))
    currentAudio!.dispatchEvent(new Event('timeupdate'))
    expect(usePlayer.getState()).toMatchObject({
      playing: false,
      loading: false,
      position: 31,
      queue: [track],
    })
    currentAudio!.metadata()
    expect(currentAudio!.currentTime).toBe(31)
    expect(currentAudio!.paused).toBe(true)
    expect(currentAudio!.playbackRate).toBe(1.5)
    expect(playedRequests().map(({ url }) => url.pathname)).toEqual([
      '/api/v1/tracks/demo%3Aone/play-info',
      '/api/v1/tracks/demo%3Aone/play-info',
    ])
    expect(playedRequests()[1].url.searchParams.get('excludeSources')).toBe('source-a')
  })
  it('换源请求失败后不退回未排除失败源的请求', async () => {
    await player.play(track)
    resolve = () => json({ error: { code: 'unavailable', message: '没有其它可用源' } }, 404)
    currentAudio!.fail()
    await vi.waitFor(() => expect(usePlayer.getState().error).toBe('没有其它可用源'))
    expect(playedRequests()).toHaveLength(2)
    expect(playedRequests()[1].url.pathname).toMatch(/\/play-info$/)
    expect(playedRequests()[1].url.searchParams.get('excludeSources')).toBe('source-a')
  })
  it('源重复返回或耗尽时停止，不无限自动重试', async () => {
    await player.play(track)
    currentAudio!.fail()
    await vi.waitFor(() => expect(usePlayer.getState().error).toContain('未切换成功'))
    expect(playedRequests()).toHaveLength(2)
    expect(usePlayer.getState().playing).toBe(false)
    currentAudio!.fail()
    expect(playedRequests()).toHaveLength(2)
  })
  it('旧响应缺少sourceId时最多通过play-info重新解析一次', async () => {
    settings.autoSwitchSource = false
    resolve = () => info
    await player.play(track)
    currentAudio!.fail()
    await vi.waitFor(() =>
      expect(playedRequests().filter(({ url }) => url.pathname.endsWith('/play-info'))).toHaveLength(2),
    )
    await vi.waitFor(() => expect(usePlayer.getState().playing).toBe(true))
    currentAudio!.fail()
    await vi.waitFor(() => expect(usePlayer.getState().error).toBeTruthy())
    expect(playedRequests().filter(({ url }) => url.pathname.endsWith('/play-info'))).toHaveLength(2)
  })
  it('自动换源关闭时不发送excludeSources', async () => {
    settings.autoSwitchSource = false
    await player.play(track)
    currentAudio!.fail()
    await vi.waitFor(() => expect(playedRequests()).toHaveLength(2))
    expect(playedRequests()[1].url.searchParams.has('excludeSources')).toBe(false)
  })
  it('HTTPS页面遇到HTTP媒体尝试其它源，而不是篡改为HTTPS', async () => {
    vi.stubGlobal('window', { location: new URL('https://nas.example.com') })
    resolve = (url) => ({
      ...info,
      sourceId: url.searchParams.has('excludeSources') ? 'https-source' : 'http-source',
      url: url.searchParams.has('excludeSources') ? info.url : 'http://media.example.org/insecure.mp3',
    })
    await player.play(track)
    expect(playedRequests()).toHaveLength(2)
    expect(playedRequests()[1].url.searchParams.get('excludeSources')).toBe('http-source')
    expect(currentAudio!.src).toBe(info.url)
  })
  it('HTTPS页面关闭自动换源时直接拒绝HTTP，既不播放也不绕过协议校验', async () => {
    vi.stubGlobal('window', { location: new URL('https://nas.example.com') })
    settings.autoSwitchSource = false
    resolve = () => ({ ...info, sourceId: 'http-source', url: 'http://media.example.org/a.mp3' })
    await player.play(track)
    expect(playedRequests()).toHaveLength(1)
    expect(currentAudio!.src).toBe('')
    expect(usePlayer.getState()).toMatchObject({ playing: false, loading: false })
    expect(usePlayer.getState().error).toContain('HTTPS')
  })
  it('HTTP页面允许HTTP媒体原样使用；不会强制升级协议', async () => {
    vi.stubGlobal('window', { location: new URL('http://nas.example.com') })
    resolve = () => ({ ...info, url: 'http://media.example.org/a.mp3' })
    await player.play(track)
    expect(currentAudio!.src).toBe('http://media.example.org/a.mp3')
  })
})

describe('队列与基本控制', () => {
  it('循环模式稳定切换', () => {
    player.cycleMode()
    expect(usePlayer.getState().mode).toBe('single')
    player.cycleMode()
    expect(usePlayer.getState().mode).toBe('shuffle')
    player.cycleMode()
    expect(usePlayer.getState().mode).toBe('list')
  })
  it('清空队列保留当前，移出待播不影响播放', () => {
    usePlayer.setState({ track, queue: [track, { ...track, id: 'demo:two' }] })
    player.remove(track.id)
    expect(usePlayer.getState().queue).toHaveLength(2)
    player.remove('demo:two')
    expect(usePlayer.getState().queue).toEqual([track])
    player.clearQueue()
    expect(usePlayer.getState().queue).toEqual([track])
  })
  it('切歌复用Audio，上一首先回到开头，音量有界', async () => {
    await player.play(track, [track, { ...track, id: 'demo:two' }])
    const instance = currentAudio
    player.seek(12)
    player.previous()
    expect(usePlayer.getState().position).toBe(0)
    player.volume(2)
    expect(currentAudio!.volume).toBe(1)
    player.volume(-1)
    expect(currentAudio!.volume).toBe(0)
    player.next()
    await vi.waitFor(() => expect(usePlayer.getState().track?.id).toBe('demo:two'))
    expect(currentAudio).toBe(instance)
  })
})

it('解析中拖动进度不会被迟到的初始位置覆盖', async () => {
  let finish!: (value: PlayInfo) => void
  resolve = () =>
    new Promise((done) => {
      finish = done
    })
  const task = player.play(track)
  await vi.waitFor(() => expect(playedRequests()).toHaveLength(1))
  player.seek(26)
  expect(usePlayer.getState().position).toBe(26)
  finish(info)
  await task
  expect(currentAudio!.currentTime).toBe(26)
})

it('浏览器拒绝自动播放后点击继续复用已有URL，不再次解析失去用户手势', async () => {
  // 先初始化单例，再模拟浏览器一次性自动播放限制。
  player.setRate(1)
  currentAudio!.play.mockRejectedValueOnce(new DOMException('blocked', 'NotAllowedError'))
  await player.play(track)
  expect(usePlayer.getState().error).toContain('点击播放')
  const count = playedRequests().length
  await player.retry()
  expect(playedRequests()).toHaveLength(count)
  expect(usePlayer.getState().playing).toBe(true)
})

it('切歌后迟到的暂停不会覆盖正在播放的新歌，系统媒体键只操作当前歌曲', async () => {
  const actions = new Map<string, MediaSessionActionHandler | null>()
  const session = {
    metadata: null,
    playbackState: 'none',
    setActionHandler(action: string, fn: MediaSessionActionHandler | null) {
      if (action === 'previoustrack') throw new Error('unsupported')
      actions.set(action, fn)
    },
  }
  vi.stubGlobal('navigator', { mediaSession: session })
  vi.stubGlobal(
    'MediaMetadata',
    class {
      constructor(input: MediaMetadataInit) {
        Object.assign(this, input)
      }
    },
  )
  const second = { ...track, id: 'demo:two', title: 'Two' }
  await player.play(track, [track, second])
  await player.next()
  const element = currentAudio!
  element.dispatchEvent(new Event('pause'))
  expect(usePlayer.getState()).toMatchObject({ track: second, playing: true, loading: false })
  expect(session).toMatchObject({ metadata: { title: second.title }, playbackState: 'playing' })
  actions.get('seekto')!({ action: 'seekto', seekTime: 24 })
  expect(element.currentTime).toBe(24)
  actions.get('pause')!({ action: 'pause' })
  element.dispatchEvent(new Event('playing'))
  expect(element.paused).toBe(true)
  expect(usePlayer.getState().playing).toBe(false)
  expect(session.playbackState).toBe('paused')
  actions.get('play')!({ action: 'play' })
  await vi.waitFor(() => expect(session.playbackState).toBe('playing'))
  expect(element.paused).toBe(false)
  player.stop()
  expect(session).toMatchObject({ metadata: null, playbackState: 'none' })
  expect(actions.get('play')).toBeNull()
})

it('跳转后只有进度事件也能结束缓冲，真实的系统暂停会撤销恢复计时', async () => {
  vi.useFakeTimers()
  await player.play(track)
  const element = currentAudio!
  player.seek(18)
  element.dispatchEvent(new Event('waiting'))
  element.readyState = 3
  element.currentTime = 18.2
  element.dispatchEvent(new Event('timeupdate'))
  expect(usePlayer.getState()).toMatchObject({ playing: true, loading: false, position: 18.2 })
  element.readyState = 2
  element.dispatchEvent(new Event('waiting'))
  expect(usePlayer.getState().loading).toBe(true)
  element.pause()
  await vi.advanceTimersByTimeAsync(16_000)
  expect(playedRequests()).toHaveLength(1)
  expect(usePlayer.getState()).toMatchObject({ playing: false, loading: false, recovering: false })
})

it('连续不同源媒体失败最多自动恢复三次', async () => {
  let nextSource = 0
  resolve = () => ({
    ...info,
    sourceId: `source-${++nextSource}`,
    url: `https://media.example.org/${nextSource}.ogg`,
  })
  await player.play(track)
  for (let expected = 2; expected <= 4; expected++) {
    currentAudio!.fail()
    await vi.waitFor(() => expect(usePlayer.getState().sourceId).toBe(`source-${expected}`))
  }
  currentAudio!.fail()
  expect(usePlayer.getState().error).toContain('仍无法播放')
  expect(playedRequests()).toHaveLength(4)
})

it('起播挂起时重复 waiting 不延长超时，换源后旧 play 不会干扰新媒体', async () => {
  vi.useFakeTimers()
  player.setRate(1)
  let resume!: () => void
  currentAudio!.play.mockImplementationOnce(
    () =>
      new Promise<void>((done) => {
        resume = done
      }),
  )
  const first = player.play(track)
  await vi.advanceTimersByTimeAsync(3500)
  currentAudio!.dispatchEvent(new Event('waiting'))
  expect(usePlayer.getState().loading).toBe(true)
  resolve = () => ({ ...info, sourceId: 'source-b', url: 'https://media.example.org/b.ogg' })
  await vi.advanceTimersByTimeAsync(2500)
  await first
  expect(usePlayer.getState()).toMatchObject({ playing: true, loading: false, sourceId: 'source-b' })
  player.pause()
  resume()
  await vi.advanceTimersByTimeAsync(30_000)
  expect(usePlayer.getState().playing).toBe(false)
  expect(playedRequests()).toHaveLength(2)
})

it('暂停后恢复没有发出 waiting 也会超时，连续失败在同一次起播预算内收尾', async () => {
  vi.useFakeTimers()
  await player.play(track)
  player.pause()
  let index = 0
  resolve = () => ({ ...info, sourceId: 'next-' + ++index })
  for (let i = 0; i < 4; i++) currentAudio!.play.mockImplementationOnce(() => new Promise<void>(() => {}))
  player.resume()
  expect(usePlayer.getState().loading).toBe(true)
  await vi.advanceTimersByTimeAsync(24_000)
  expect(usePlayer.getState()).toMatchObject({ loading: false, playing: false, recovering: false })
  expect(usePlayer.getState().error).toContain('仍无法播放')
  expect(playedRequests()).toHaveLength(4)
})

it('解析超时结束loading，用户不会永久困在取消加载按钮', async () => {
  vi.useFakeTimers()
  resolve = (_url, init) =>
    new Promise((_done, reject) => {
      init?.signal?.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')), {
        once: true,
      })
    })
  const task = player.play(track)
  await vi.waitFor(() => expect(playedRequests()).toHaveLength(1))
  await vi.advanceTimersByTimeAsync(15_000)
  await task
  expect(usePlayer.getState().loading).toBe(false)
  expect(usePlayer.getState().playing).toBe(false)
  expect(usePlayer.getState().error).toContain('解析超时')
})

describe('v7 解析诊断与Promise拒绝边界', () => {
  it('后端已做三次换源的502显示实际尝试数，不重复整个解析链', async () => {
    resolve = () =>
      new Response(JSON.stringify({ error: { code: 'lx_resolve_failed', message: 'LX音源解析失败' } }), {
        status: 502,
        headers: {
          'Content-Type': 'application/json',
          'X-Melora-Resolve-Stage': 'resolve',
          'X-Melora-Resolve-Attempts': '3',
          'X-Melora-Auto-Switch': 'true',
        },
      })
    await expect(player.play(track)).resolves.toBeUndefined()
    expect(playedRequests()).toHaveLength(1)
    expect(usePlayer.getState().error).toContain('已尝试 3 个音源')
    expect(usePlayer.getState().error).toContain('自动换源已开启')
  })
  it('目录失败且尚未调用脚本时不声称已经换源', async () => {
    resolve = () =>
      new Response(JSON.stringify({ error: { code: 'catalog_unavailable', message: '目录暂不可用' } }), {
        status: 502,
        headers: {
          'Content-Type': 'application/json',
          'X-Melora-Resolve-Stage': 'catalog',
          'X-Melora-Resolve-Attempts': '0',
        },
      })
    await player.play(track)
    expect(usePlayer.getState().error).toContain('尚未进入音源解析')
    expect(playedRequests()).toHaveLength(1)
  })
  it.each(['pause', 'load'] as const)(
    '新地址提交阶段 Audio.%s 抛出 undefined 仍显示初始化错误并停止真实媒体',
    async (method) => {
      await player.play(track)
      requests.length = 0
      currentAudio![method].mockImplementationOnce(() => {
        throw undefined
      })
      await expect(player.play(liveTrack)).resolves.toBeUndefined()
      expect(usePlayer.getState()).toMatchObject({ track: liveTrack, playing: false, loading: false })
      expect(usePlayer.getState().error).toContain('播放器初始化失败')
      expect(currentAudio).toMatchObject({ src: '', paused: true })
      expect(playedRequests()).toHaveLength(1)
      expect(requests.filter(({ url }) => url.pathname.endsWith('/history'))).toHaveLength(0)
      expect(useUI.getState().sourceGate).toBeNull()
    },
  )

  it('没有旧媒体时 load 抛出 undefined 也清理已写入的新地址', async () => {
    player.volume(0.7)
    currentAudio!.load.mockImplementationOnce(() => {
      throw undefined
    })
    await expect(player.play(track)).resolves.toBeUndefined()
    expect(usePlayer.getState()).toMatchObject({ playing: false, loading: false })
    expect(usePlayer.getState().error).toContain('播放器初始化失败')
    expect(currentAudio).toMatchObject({ src: '', paused: true })
    expect(requests.filter(({ url }) => url.pathname.endsWith('/history'))).toHaveLength(0)
  })
  it('fetch拒绝undefined时错误被处理，不伪造播放成功', async () => {
    resolve = () => Promise.reject(undefined)
    await expect(player.play(track)).resolves.toBeUndefined()
    expect(usePlayer.getState()).toMatchObject({ playing: false, loading: false })
    expect(usePlayer.getState().error).toContain('无法连接服务')
  })
  it('Audio.play拒绝undefined时有限换源，而不是未处理Promise', async () => {
    player.volume(0.7)
    currentAudio!.play.mockRejectedValueOnce(undefined)
    resolve = (url) => ({
      ...info,
      sourceId: url.searchParams.has('excludeSources') ? 'source-b' : 'source-a',
      quality: '128k',
    })
    await expect(player.play(track)).resolves.toBeUndefined()
    await vi.waitFor(() =>
      expect(usePlayer.getState()).toMatchObject({
        playing: true,
        loading: false,
        sourceId: 'source-b',
        error: null,
      }),
    )
    expect(playedRequests()).toHaveLength(2)
    expect(playedRequests()[1].url.searchParams.get('excludeSources')).toContain('source-a')
  })
})

it('切换音质失败后恢复旧Audio再次抛出undefined也不会漏出拒绝', async () => {
  await player.play(track)
  currentAudio!.load.mockClear()
  const playCalls = currentAudio!.play.mock.calls.length
  // 新地址已经通过解析，对新资源与恢复的旧资源都注入媒体初始化失败。
  currentAudio!.load.mockImplementationOnce(() => {
    throw undefined
  })
  currentAudio!.load.mockImplementationOnce(() => {
    throw undefined
  })
  await expect(player.setQuality('flac')).resolves.toBeUndefined()
  expect(usePlayer.getState()).toMatchObject({
    track,
    quality: 'standard',
    playing: false,
    loading: false,
    recovering: false,
  })
  expect(usePlayer.getState().error).toContain('播放器无法恢复媒体')
  expect(currentAudio).toMatchObject({ src: '', paused: true })
  // 两次初始化失败后清理媒体，不能继续调用 play。
  expect(currentAudio!.load).toHaveBeenCalledTimes(3)
  expect(currentAudio!.play).toHaveBeenCalledTimes(playCalls)
  const requestCount = playedRequests().length
  currentAudio!.dispatchEvent(new Event('playing'))
  currentAudio!.fail()
  expect(usePlayer.getState().playing).toBe(false)
  expect(playedRequests()).toHaveLength(requestCount)
})

it('从 BFCache 返回不重复报告跳过，冻结时间不计入收听', async () => {
  const now = vi.spyOn(Date, 'now').mockReturnValue(10000)
  try {
    await player.play(track, [track, { ...track, id: 'demo:b' }])
    await vi.waitFor(() => expect(usePlayer.getState().historyRecorded).toBe(true))
    now.mockReturnValue(12000)
    window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }))
    expect(pendingPlayOutcomesForTest()).toHaveLength(0)
    now.mockReturnValue(22000)
    window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true }))
    now.mockReturnValue(110000)
    currentAudio!.end()
    const outcomes = () => requests.filter(({ url }) => url.pathname.endsWith('/outcome'))
    await vi.waitFor(() => expect(outcomes()).toHaveLength(1))
    expect(JSON.parse(String(outcomes()[0].init?.body))).toMatchObject({ completed: true, playedMs: 90000 })
  } finally {
    now.mockRestore()
  }
})

it.each(['POST', 'DELETE'])('历史 %s 超时也能解除清空期间的写入等待，保留新曲实际代际', async (stalled) => {
  const original = vi.mocked(fetch).getMockImplementation()!
  const next = { ...track, id: 'demo:two' }
  const requests: string[] = []
  vi.mocked(fetch).mockImplementation(async (input, init) => {
    if (!String(input).endsWith('/library/history')) return original(input, init)
    const id = init?.method === 'POST' ? JSON.parse(String(init.body)).trackId : undefined
    requests.push(id ?? 'DELETE')
    const signal = init?.signal
    if (signal && init?.method === stalled && id !== next.id)
      return new Promise<Response>((_, reject) =>
        signal.addEventListener('abort', () => reject(signal.reason), { once: true }),
      )
    return json({ historyGeneration: id === next.id ? 2 : 1 })
  })
  vi.useFakeTimers()
  try {
    await player.play(track, [track, next])
    await vi.advanceTimersByTimeAsync(1)
    const cache = vi.fn(async () => {})
    const result = player.clearHistory(currentDataSignal(), cache).then(
      () => true,
      () => false,
    )
    currentAudio!.end()
    await vi.advanceTimersByTimeAsync(100)
    expect(usePlayer.getState().track?.id).toBe(next.id)
    expect(requests).not.toContain(next.id)
    await vi.advanceTimersByTimeAsync(15100)
    expect(await result).toBe(stalled === 'POST')
    expect(cache).toHaveBeenCalledTimes(stalled === 'POST' ? 1 : 0)
    expect(usePlayer.getState()).toMatchObject({
      track: next,
      playing: true,
      historyRecorded: true,
      historyGeneration: 2,
    })
    expect(requests).toEqual([track.id, 'DELETE', next.id])
  } finally {
    vi.useRealTimers()
  }
})

it('清空历史的回调未完成时离开页面，保留随后播放的曲目并绑定新代际', async () => {
  const now = vi.spyOn(Date, 'now').mockReturnValue(10000)
  const original = vi.mocked(fetch).getMockImplementation()!
  const next = { ...track, id: 'demo:next' }
  vi.mocked(fetch).mockImplementation(async (input, init) => {
    if (String(input).endsWith('/library/history') && init?.method === 'POST') {
      const id = JSON.parse(String(init.body)).trackId
      return json({ historyGeneration: id === next.id ? 3 : 2 })
    }
    return original(input, init)
  })
  let release!: () => void
  try {
    await player.play(track, [track, next])
    await vi.waitFor(() => expect(usePlayer.getState().historyGeneration).toBe(2))
    const clear = player.clearHistory(
      currentDataSignal(),
      () =>
        new Promise<void>((resolve) => {
          release = resolve
        }),
    )
    await vi.waitFor(() => expect(release).toBeTypeOf('function'))
    await player.next()
    expect(usePlayer.getState()).toMatchObject({ track: next, playing: true, historyRecorded: false })
    now.mockReturnValue(12500)
    window.dispatchEvent(new Event('pagehide'))
    expect(pendingPlayOutcomesForTest()).toMatchObject([{ trackId: next.id, playedMs: 2500 }])
    release()
    await clear
    const outcomes = () => requests.filter(({ url }) => url.pathname.endsWith('/outcome'))
    await vi.waitFor(() => expect(outcomes()).toHaveLength(1))
    expect(JSON.parse(String(outcomes()[0].init?.body))).toMatchObject({
      historyGeneration: 3,
      playedMs: 2500,
    })
    expect(pendingPlayOutcomesForTest()).toEqual([])
  } finally {
    now.mockRestore()
  }
})

it('页面离开时若历史写入仍在途，补发使用那次写入实际返回的代际', async () => {
  const now = vi.spyOn(Date, 'now').mockReturnValue(10_000)
  const fetchFixture = vi.mocked(fetch).getMockImplementation()!
  let acknowledgeHistory!: (response: Response) => void
  vi.mocked(fetch).mockImplementation(async (input, init) => {
    const response = await fetchFixture(input, init)
    if (String(input).endsWith('/library/history') && init?.method === 'POST')
      return new Promise<Response>((resolve) => {
        acknowledgeHistory = resolve
      })
    return response
  })
  try {
    await player.play(track)
    await vi.waitFor(() => expect(typeof acknowledgeHistory).toBe('function'))
    now.mockReturnValue(12_000)
    window.dispatchEvent(new Event('pagehide'))
    expect(pendingPlayOutcomesForTest()).toHaveLength(1)
    expect(pendingPlayOutcomesForTest()[0]?.historyGeneration).toBeUndefined()
    acknowledgeHistory(json({ ok: true, historyGeneration: 9 }))
    await vi.waitFor(() => {
      const outcome = requests.find(({ url }) => url.pathname.endsWith('/outcome'))
      expect(outcome).toBeDefined()
      expect(JSON.parse(String(outcome?.init?.body))).toMatchObject({
        historyGeneration: 9,
        playedMs: 2_000,
      })
    })
  } finally {
    now.mockRestore()
  }
})

it('pagehide 同步持久化播放结局并在下次可用时补发', async () => {
  let now = 10_000
  const nowSpy = vi.spyOn(Date, 'now').mockImplementation(() => now)
  try {
    await player.play(track)
    await vi.waitFor(() => expect(usePlayer.getState().historyRecorded).toBe(true))
    now += 2_500
    window.dispatchEvent(new Event('pagehide'))
    expect(requests.filter(({ url }) => url.pathname.endsWith('/outcome'))).toHaveLength(0)
    expect(pendingPlayOutcomesForTest()).toEqual([
      expect.objectContaining({ trackId: track.id, playedMs: 2_500, completed: false }),
    ])

    await flushPendingPlayOutcomes()
    const outcomes = requests.filter(({ url }) => url.pathname.endsWith('/outcome'))
    expect(outcomes).toHaveLength(1)
    expect(JSON.parse(String(outcomes[0]!.init?.body))).toEqual({
      eventId: expect.any(String),
      dataGeneration: 'a'.repeat(32),
      playedMs: 2_500,
      completed: false,
    })
    expect(pendingPlayOutcomesForTest()).toHaveLength(0)
  } finally {
    nowSpy.mockRestore()
  }
})

describe('v10 本设备会话与真实模块重导入', () => {
  it('模块重建同步恢复队列/曲目/进度/偏好但不创建Audio或请求，用户播放重新解析且不重复历史', async () => {
    await player.play(track, [track, { ...track, id: 'demo:two' }])
    player.seek(37)
    player.volume(0.26)
    player.setRate(1.5)
    player.cycleMode()
    await player.setQuality('flac')
    const previousAudio = currentAudio
    const originalRequests = playedRequests().length
    const historyCount = () =>
      requests.filter(({ url, init }) => url.pathname.endsWith('/history') && init?.method === 'POST').length
    const originalHistory = historyCount()
    const originalAudio = currentAudio
    vi.resetModules()
    const fresh = await import('./player')
    try {
      expect(fresh.usePlayer).not.toBe(usePlayer)
      expect(fresh.usePlayer.getState()).toMatchObject({
        track,
        queue: [track, { ...track, id: 'demo:two' }],
        position: 37,
        volume: 0.26,
        playbackRate: 1.5,
        mode: 'single',
        quality: 'flac',
        playing: false,
        loading: false,
        recovering: false,
        error: null,
        sourceId: null,
        resolvedTrack: null,
        resolvedQuality: null,
        attemptedSources: [],
      })
      expect(currentAudio).toBe(previousAudio)
      // 上层组件接收热更新时，旧模块不能继续控制后台音频。
      expect(previousAudio).toMatchObject({ paused: true, src: '' })
      await fresh.player.startupPlayback()
      expect(playedRequests()).toHaveLength(originalRequests)
      expect(historyCount()).toBe(originalHistory)
      // 恢复后尚无媒体，也能拖动；首个用户播放才取新地址。
      fresh.player.seek(39)
      resolve = () => ({
        ...info,
        url: 'https://media.example.org/new-session.ogg',
        sourceId: 'fresh-source',
      })
      fresh.player.resume()
      await vi.waitFor(() => expect(fresh.usePlayer.getState().playing).toBe(true))
      expect(currentAudio).not.toBe(previousAudio)
      expect(currentAudio).toMatchObject({
        currentTime: 39,
        playbackRate: 1.5,
        volume: 0.26,
        muted: false,
        src: 'https://media.example.org/new-session.ogg',
      })
      expect(playedRequests()).toHaveLength(originalRequests + 1)
      expect(historyCount()).toBe(originalHistory)
      resolve = () => ({ ...info, trackId: 'demo:two', sourceId: 'fresh-source' })
      await fresh.player.play({ ...track, id: 'demo:two' })
      // 显式重新选歌仍按原行为记录，不把整个新会话永久标为已记录。
      expect(fresh.usePlayer.getState().playing).toBe(true)
      expect(historyCount()).toBe(originalHistory + 1)
    } finally {
      fresh.player.stop()
      currentAudio = originalAudio
    }
  })
  it('刷新保留静音和静音前音量，取消静音/换源时恢复速率、音量与暂停进度', async () => {
    await player.play(track)
    player.seek(24)
    player.volume(0.38)
    player.volume(0)
    player.setRate(1.25)
    player.pause()
    const originalAudio = currentAudio
    vi.resetModules()
    const fresh = await import('./player')
    try {
      expect(fresh.usePlayer.getState()).toMatchObject({
        volume: 0,
        muted: true,
        volumeBeforeMute: 0.38,
        position: 24,
        playing: false,
      })
      fresh.player.resume()
      await vi.waitFor(() => expect(fresh.usePlayer.getState().playing).toBe(true))
      expect(currentAudio).toMatchObject({ currentTime: 24, playbackRate: 1.25, volume: 0, muted: true })
      fresh.player.toggleMute()
      expect(currentAudio).toMatchObject({ volume: 0.38, muted: false })
      fresh.player.pause()
      resolve = () => ({ ...info, sourceId: 'source-b', url: 'https://media.example.org/b.ogg' })
      currentAudio!.fail()
      await vi.waitFor(() => expect(fresh.usePlayer.getState().sourceId).toBe('source-b'))
      expect(currentAudio).toMatchObject({
        currentTime: 24,
        playbackRate: 1.25,
        volume: 0.38,
        muted: false,
        paused: true,
      })
      expect(readPlayerSession()).toMatchObject({
        position: 24,
        playbackRate: 1.25,
        volume: 0.38,
        muted: false,
      })
    } finally {
      fresh.player.stop()
      currentAudio = originalAudio
    }
  })
  it('没成功播放的恢复曲目首次用户播放仍提交一条历史', async () => {
    resolve = () => json({ error: { code: 'unavailable', message: '解析失败' } }, 502)
    await player.play(track)
    const originalAudio = currentAudio
    vi.resetModules()
    const fresh = await import('./player')
    try {
      expect(fresh.usePlayer.getState()).toMatchObject({
        track,
        playing: false,
        error: null,
        historyRecorded: false,
      })
      resolve = () => ({ ...info, sourceId: 'source-a' })
      fresh.player.resume()
      await vi.waitFor(() => expect(fresh.usePlayer.getState().playing).toBe(true))
      expect(
        requests.filter(({ url, init }) => url.pathname.endsWith('/history') && init?.method === 'POST'),
      ).toHaveLength(1)
    } finally {
      fresh.player.stop()
      currentAudio = originalAudio
    }
  })
  it('暂停立刻落盘；路由切换保留会话；显式清理不删除服务器历史', async () => {
    await player.play(track)
    player.setRate(1.5)
    player.volume(0.4)
    currentAudio!.currentTime = 28
    currentAudio!.dispatchEvent(new Event('timeupdate'))
    player.pause()
    expect(readPlayerSession().position).toBe(28)
    window.dispatchEvent(new PopStateEvent('popstate'))
    expect(usePlayer.getState().track).toEqual(track)
    player.clearSession()
    window.dispatchEvent(new Event('pagehide'))
    expect(Object.values(PLAYER_SESSION_KEYS).map((key) => localStorage.getItem(key))).toEqual([null, null])
    expect(usePlayer.getState()).toMatchObject({
      track: null,
      queue: [],
      playing: false,
      playbackRate: 1,
      volume: 1,
      muted: false,
      volumeBeforeMute: 1,
    })
    expect(requests.some(({ init }) => init?.method === 'DELETE')).toBe(false)
  })
})

it('v10 隐私清理遇到 Audio.load 抛 undefined 仍销毁缓存与内存', async () => {
  await player.play(track)
  currentAudio!.load.mockImplementationOnce(() => {
    throw undefined
  })
  expect(() => player.clearSession()).not.toThrow()
  expect(usePlayer.getState()).toMatchObject({
    track: null,
    queue: [],
    playing: false,
    historyRecorded: false,
  })
  expect(Object.values(PLAYER_SESSION_KEYS).map((key) => localStorage.getItem(key))).toEqual([null, null])
})

it('v10 页面存储禁用时重新导入模块及后续用户播放仍可用', async () => {
  const originalAudio = currentAudio
  vi.spyOn(window, 'localStorage', 'get').mockImplementation(() => {
    throw undefined
  })
  vi.resetModules()
  const fresh = await import('./player')
  try {
    expect(fresh.usePlayer.getState()).toMatchObject({ track: null, queue: [], playing: false, volume: 1 })
    await expect(fresh.player.play(track)).resolves.toBeUndefined()
    expect(fresh.usePlayer.getState().playing).toBe(true)
    expect(currentAudio).toMatchObject({ volume: 1, muted: false })
    fresh.player.seek(19)
    fresh.player.volume(0.25)
    fresh.player.setRate(1.5)
    expect(fresh.usePlayer.getState()).toMatchObject({ position: 19, volume: 0.25, playbackRate: 1.5 })
    expect(() => fresh.player.clearSession()).not.toThrow()
  } finally {
    fresh.player.stop()
    currentAudio = originalAudio
    vi.restoreAllMocks()
  }
})

it('数据换代停止旧Audio并恢复新代际快照，清理过程和旧进度定时器不能覆盖新快照', async () => {
  const originalAudio = currentAudio
  vi.resetModules()
  const identity = await import('../lib/data-identity')
  const fresh = await import('./player')
  const a = 'a'.repeat(32),
    b = 'b'.repeat(32)
  try {
    identity.activateDataIdentity({ generation: a, resetLegacy: false })
    await fresh.player.play(track)
    const oldAudio = currentAudio!
    vi.useFakeTimers()
    fresh.usePlayer.setState({ position: 23 })
    identity.activateDataIdentity({ generation: b, resetLegacy: true })
    const next = { ...track, id: 'demo:new-data', title: 'New data' }
    const queue = JSON.stringify({ version: 1, track: next, queue: [next] })
    const playback = JSON.stringify({
      version: 1,
      trackId: next.id,
      position: 9,
      duration: 90,
      volume: 0.4,
      playbackRate: 1.5,
      quality: '128k',
      mode: 'single',
    })
    identity.writeClientData(identity.CLIENT_DATA_KEYS.queue, queue)
    identity.writeClientData(identity.CLIENT_DATA_KEYS.playback, playback)
    fresh.player.restoreDataSession()
    expect(oldAudio.paused).toBe(true)
    expect(oldAudio.src).toBe('')
    expect(fresh.usePlayer.getState()).toMatchObject({
      track: next,
      queue: [next],
      position: 9,
      playing: false,
      loading: false,
      volume: 0.4,
      playbackRate: 1.5,
      requestedQuality: '128k',
    })
    expect(oldAudio.volume).toBe(0.4)
    expect(oldAudio.playbackRate).toBe(1.5)
    vi.advanceTimersByTime(10000)
    window.dispatchEvent(new Event('pagehide'))
    expect(identity.readClientData(identity.CLIENT_DATA_KEYS.queue)).toBe(queue)
    expect(identity.readClientData(identity.CLIENT_DATA_KEYS.playback)).toBe(playback)
  } finally {
    fresh.player.stop()
    currentAudio = originalAudio
    vi.useRealTimers()
  }
})

it('旧解析请求迟到不能在新数据库建立后重新播放旧曲目', async () => {
  const originalAudio = currentAudio
  vi.resetModules()
  const identity = await import('../lib/data-identity')
  const fresh = await import('./player')
  let release!: (value: PlayInfo) => void
  resolve = () =>
    new Promise<PlayInfo>((done) => {
      release = done
    })
  try {
    identity.activateDataIdentity({ generation: 'a'.repeat(32), resetLegacy: false })
    const pending = fresh.player.play(track)
    await vi.waitFor(() => expect(release).toBeTypeOf('function'))
    identity.activateDataIdentity({ generation: 'b'.repeat(32), resetLegacy: true })
    fresh.player.restoreDataSession()
    release(info)
    await pending
    expect(fresh.usePlayer.getState()).toMatchObject({
      track: null,
      queue: [],
      playing: false,
      loading: false,
      volume: 1,
    })
    expect(identity.readClientData(identity.CLIENT_DATA_KEYS.queue)).toBeNull()
  } finally {
    fresh.player.stop()
    currentAudio = originalAudio
  }
})

it('旧库播放记录迟到失败时不打扰新库', async () => {
  const fetchFixture = vi.mocked(fetch).getMockImplementation()!
  let complete!: (value: Response) => void
  vi.mocked(fetch).mockImplementation(async (input, init) => {
    const response = await fetchFixture(input, init)
    if (String(input).endsWith('/library/history') && init?.method === 'POST')
      return new Promise<Response>((done) => {
        complete = done
      })
    return response
  })
  await player.play(track)
  await vi.waitFor(() => expect(complete).toBeTypeOf('function'))
  const historyWrite = requests.find(({ url }) => url.pathname.endsWith('/history'))
  activateDataIdentity({ generation: 'b'.repeat(32), resetLegacy: true })
  player.restoreDataSession()
  useUI.setState({ toast: null })
  complete(json({ error: { message: '旧库写入失败' } }, 503))
  await new Promise((done) => setTimeout(done, 0))
  expect(historyWrite?.init?.signal?.aborted).toBe(true)
  expect(useUI.getState().toast).toBeNull()
})

it('播放结局等待对应历史写入成功后再上报', async () => {
  let releaseHistory!: () => void
  let historySaved = false
  let outcomeBeforeHistory = false
  vi.mocked(fetch).mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = new URL(String(input), 'http://localhost')
    requests.push({ url, init })
    if (url.pathname.endsWith('/settings')) return json(settings)
    if (url.pathname.endsWith('/play'))
      return json({ error: { code: 'wrong_route', message: '播放器只允许使用 play-info' } }, 404)
    if (url.pathname.endsWith('/play-info')) {
      const result = await resolve(url, init)
      return result instanceof Response ? result : json(result)
    }
    if (url.pathname.endsWith('/history') && init?.method === 'POST')
      return new Promise<Response>((done) => {
        releaseHistory = () => {
          historySaved = true
          done(json({ ok: true }))
        }
      })
    if (url.pathname.endsWith('/outcome') && init?.method === 'POST') {
      outcomeBeforeHistory = !historySaved
      return json({ ok: true })
    }
    return json([])
  })

  await player.play(track)
  await vi.waitFor(() => expect(releaseHistory).toBeTypeOf('function'))
  usePlayer.setState({ queue: [] })
  currentAudio!.dispatchEvent(new Event('ended'))
  await Promise.resolve()
  expect(requests.filter(({ url }) => url.pathname.endsWith('/outcome'))).toHaveLength(0)
  releaseHistory()
  await vi.waitFor(() =>
    expect(requests.filter(({ url }) => url.pathname.endsWith('/outcome'))).toHaveLength(1),
  )
  expect(outcomeBeforeHistory).toBe(false)
})

it('清空历史会丢弃当前会话的旧统计，不在结束时复活记录', async () => {
  await player.play(track)
  await vi.waitFor(() => expect(usePlayer.getState().historyRecorded).toBe(true))
  await player.clearHistory(currentDataSignal(), async () => {})
  expect(usePlayer.getState().historyRecorded).toBe(false)
  usePlayer.setState({ queue: [] })
  currentAudio!.dispatchEvent(new Event('ended'))
  await Promise.resolve()
  expect(requests.filter(({ url }) => url.pathname.endsWith('/outcome'))).toHaveLength(0)
  expect(pendingPlayOutcomesForTest()).toHaveLength(0)
})

it('历史请求迟到时不会把旧代际 outcome 写入新数据库', async () => {
  let releaseHistory!: () => void
  vi.mocked(fetch).mockImplementation(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = new URL(String(input), 'http://localhost')
    requests.push({ url, init })
    if (url.pathname.endsWith('/settings')) return json(settings)
    if (url.pathname.endsWith('/play-info')) return json(info)
    if (url.pathname.endsWith('/history') && init?.method === 'POST')
      return new Promise<Response>((done) => {
        releaseHistory = () => done(json({ ok: true }))
      })
    return json({ ok: true })
  })

  await player.play(track)
  await vi.waitFor(() => expect(releaseHistory).toBeTypeOf('function'))
  usePlayer.setState({ queue: [] })
  currentAudio!.dispatchEvent(new Event('ended'))
  activateDataIdentity({ generation: 'b'.repeat(32), resetLegacy: true })
  authorizePlayOutcomeDelivery('b'.repeat(32))
  releaseHistory()
  await Promise.resolve()
  await Promise.resolve()

  expect(requests.filter(({ url }) => url.pathname.endsWith('/outcome'))).toHaveLength(0)
  expect(pendingPlayOutcomesForTest()).toHaveLength(0)
})

it('恢复暂停会话时沿用本次播放确认的历史代际', async () => {
  const fetchFixture = vi.mocked(fetch).getMockImplementation()!
  vi.mocked(fetch).mockImplementation(async (input, init) => {
    const response = await fetchFixture(input, init)
    if (String(input).endsWith('/library/history') && init?.method === 'POST')
      return json({ ok: true, historyGeneration: 7 })
    return response
  })
  await player.play(track)
  await vi.waitFor(() =>
    expect(readPlayerSession()).toMatchObject({ historyRecorded: true, historyGeneration: 7 }),
  )
  player.pause()
  const originalAudio = currentAudio
  requests.length = 0
  vi.resetModules()
  const fresh = await import('./player')
  const freshOutcome = await import('../lib/play-outcome')
  freshOutcome.authorizePlayOutcomeDelivery('a'.repeat(32))
  try {
    fresh.player.resume()
    await vi.waitFor(() => expect(fresh.usePlayer.getState().playing).toBe(true))
    fresh.usePlayer.setState({ queue: [] })
    currentAudio!.dispatchEvent(new Event('ended'))
    await vi.waitFor(() =>
      expect(requests.filter(({ url }) => url.pathname.endsWith('/outcome'))).toHaveLength(1),
    )
    const outcome = requests.find(({ url }) => url.pathname.endsWith('/outcome'))!
    expect(JSON.parse(String(outcome.init?.body)).historyGeneration).toBe(7)
    expect(
      requests.filter(({ url, init }) => url.pathname.endsWith('/history') && init?.method === 'POST'),
    ).toHaveLength(0)
  } finally {
    fresh.player.stop()
    currentAudio = originalAudio
  }
})

it('普通单曲播放会清除旧集合上下文，即使曲目 ID 相同', async () => {
  await player.playCollection('wy:playlist_1', [track])
  await vi.waitFor(() =>
    expect(requests.filter(({ url }) => url.pathname.endsWith('/history'))).toHaveLength(1),
  )
  requests.length = 0
  await player.play(track, [track])
  await vi.waitFor(() =>
    expect(requests.filter(({ url }) => url.pathname.endsWith('/history'))).toHaveLength(1),
  )
  const historyRequest = requests.find(({ url }) => url.pathname.endsWith('/history'))!
  expect(JSON.parse(String(historyRequest.init?.body))).toEqual({ trackId: track.id, kind: 'track' })
  expect(usePlayer.getState()).toMatchObject({ collectionId: null, trackIds: [] })
})

it.each([
  ['kw:book_album_9', 'audiobook'],
  ['wy:playlist_1', 'playlist'],
])('队列恢复后仅集合成员继承 %s 的历史分类', async (collectionId, kind) => {
  const next = { ...track, id: 'demo:second' }
  const inserted = { ...track, id: 'demo:extra' }
  const history = () =>
    requests
      .filter(({ url }) => url.pathname.endsWith('/history'))
      .map(({ init }) => JSON.parse(String(init?.body)))
  await player.playCollection(collectionId, [track, next])
  await vi.waitFor(() => expect(history()[0]).toMatchObject({ kind, contextId: collectionId }))
  usePlayer.setState({ queue: [track, next, inserted] })
  player.pause()
  player.restoreDataSession()
  player.next()
  await vi.waitFor(() =>
    expect(history().at(-1)).toEqual({ trackId: next.id, kind, contextId: collectionId }),
  )
  player.next()
  await vi.waitFor(() => expect(history().at(-1)).toEqual({ trackId: inserted.id, kind: 'track' }))
})

it('300 首歌单在第 250 首刷新后，点击下一首继续第 251 首', async () => {
  const tracks = Array.from({ length: 300 }, (_, i) => ({ ...track, id: `demo:t${i + 1}` }))
  await player.playCollection('local-playlist', tracks, tracks[249])
  await vi.waitFor(() => expect(usePlayer.getState().playing).toBe(true))
  player.pause()
  expect(readPlayerSession().queue).toHaveLength(200)
  player.restoreDataSession()
  expect(usePlayer.getState().track?.id).toBe('demo:t250')
  player.next()
  await vi.waitFor(() => expect(usePlayer.getState().track?.id).toBe('demo:t251'))
})

describe('播放设置', () => {
  const second = { ...track, id: 'demo:two', title: 'Two' }
  const third = { ...track, id: 'demo:three', title: 'Three' }
  const album = 'kw:book_album_7'
  const chapter = { ...track, providerId: 'kw', id: 'kw:1234' }
  const nextChapter = { ...chapter, id: 'kw:1235' }

  it('有已保存队列时仅尝试恢复一次，浏览器拒绝播放时仍可用同一媒体地址继续', async () => {
    setPreference('autoPlay', true)
    await player.play(track, [track, second])
    player.seek(39)
    player.pause()
    const originalAudio = currentAudio
    vi.resetModules()
    const fresh = await import('./player')
    try {
      fresh.player.setRate(1)
      currentAudio!.play.mockRejectedValueOnce(new DOMException('blocked', 'NotAllowedError'))
      const count = playedRequests().length
      await Promise.all([fresh.player.startupPlayback(), fresh.player.startupPlayback()])
      expect(playedRequests()).toHaveLength(count + 1)
      expect(currentAudio!.currentTime).toBe(39)
      expect(fresh.usePlayer.getState()).toMatchObject({ playing: false, queue: [track, second] })
      await fresh.player.retry()
      expect(playedRequests()).toHaveLength(count + 1)
      expect(fresh.usePlayer.getState().playing).toBe(true)
    } finally {
      fresh.player.stop()
      currentAudio = originalAudio
    }
  })

  it('启动的最近播放兜底不会盖过等待期间的主动选曲', async () => {
    setPreference('autoPlay', true)
    const backend = vi.mocked(fetch).getMockImplementation()!
    let reply!: (response: Response) => void
    vi.mocked(fetch).mockImplementation((input, init) =>
      String(input).endsWith('/library/history/entries')
        ? new Promise((done) => {
            reply = done
          })
        : backend(input, init),
    )
    const originalAudio = currentAudio
    vi.resetModules()
    const fresh = await import('./player')
    try {
      const startup = fresh.player.startupPlayback()
      await vi.waitFor(() => expect(reply).toBeTypeOf('function'))
      await fresh.player.play(second)
      reply(json([{ track, kind: 'track' }]))
      await startup
      expect(fresh.usePlayer.getState()).toMatchObject({ playing: true, track: second })
      expect(playedRequests()).toHaveLength(1)
    } finally {
      fresh.player.stop()
      currentAudio = originalAudio
    }
  })

  it.each([false, true])('只有空队列能恢复最近播放，快照损坏=%s', async (corrupted) => {
    setPreference('autoPlay', true)
    if (corrupted) writeClientData(PLAYER_SESSION_KEYS.queue, '{broken')
    const backend = vi.mocked(fetch).getMockImplementation()!
    const recent = vi.fn(async () => json([{ track: second, kind: 'track' }]))
    vi.mocked(fetch).mockImplementation((input, init) =>
      String(input).endsWith('/library/history/entries') ? recent() : backend(input, init),
    )
    const originalAudio = currentAudio
    vi.resetModules()
    const fresh = await import('./player')
    try {
      await fresh.player.startupPlayback()
      expect(recent).toHaveBeenCalledTimes(corrupted ? 0 : 1)
      expect(fresh.usePlayer.getState().track).toEqual(corrupted ? null : second)
    } finally {
      fresh.player.stop()
      currentAudio = originalAudio
    }
  })

  it('空队列优先恢复比服务端更新的安卓听书记录及其章节断点', async () => {
    setPreference('autoPlay', true)
    recordSyncedBookProgress(chapter, album, 16, 90)
    saveBackupRecords({
      recents: [
        {
          source: 'kw',
          songmid: '1234',
          name: '最近的章节',
          singer: '演播者',
          albumName: '听书',
          albumId: '7',
          img: '',
          interval: '01:30',
          isBookChapter: true,
          playedAt: 1_800_000_000_001,
        },
      ],
    })
    const backend = vi.mocked(fetch).getMockImplementation()!
    vi.mocked(fetch).mockImplementation((input, init) =>
      String(input).endsWith('/library/history/entries')
        ? Promise.resolve(json([{ track, kind: 'track', playedAt: 1_800_000_000_000_000_000 }]))
        : backend(input, init),
    )
    const originalAudio = currentAudio
    vi.resetModules()
    const fresh = await import('./player')
    try {
      await fresh.player.startupPlayback()
      expect(fresh.usePlayer.getState()).toMatchObject({
        track: { id: chapter.id },
        collectionId: album,
        playing: true,
        position: 16,
      })
    } finally {
      fresh.player.stop()
      currentAudio = originalAudio
    }
  })

  it('只从最新队列移除自然播完的歌曲，手动切歌和单曲循环保留队列', async () => {
    setPreference('clearPlayed', true)
    await player.playCollection('local:mix', [track, second, third])
    await player.play(second, [track, second, third], { preserveCollection: true })
    expect(usePlayer.getState().queue).toEqual([track, second, third])
    let reply!: (value: PlayInfo) => void
    resolve = () =>
      new Promise((done) => {
        reply = done
      })
    currentAudio!.end()
    await vi.waitFor(() => expect(reply).toBeTypeOf('function'))
    player.remove(track.id)
    reply({ ...info, trackId: third.id })
    await vi.waitFor(() => expect(usePlayer.getState().playing).toBe(true))
    expect(usePlayer.getState()).toMatchObject({
      track: third,
      queue: [third],
      trackIds: [track.id, third.id],
    })
    player.cycleMode()
    const count = playedRequests().length
    currentAudio!.end()
    await vi.waitFor(() => expect(usePlayer.getState().playing).toBe(true))
    expect(usePlayer.getState().queue).toEqual([third])
    expect(playedRequests()).toHaveLength(count)
  })

  it('切出时保存实际章节位置，章节播完保留完成状态且专辑断点互相隔离', async () => {
    recordSyncedBookProgress(chapter, album, 25, 90)
    recordSyncedBookProgress(chapter, 'kw:book_album_8', 46, 90)
    await player.playCollection(album, [chapter, nextChapter])
    expect(currentAudio!.currentTime).toBe(25)
    currentAudio!.currentTime = 36
    await player.play(nextChapter, [chapter, nextChapter], { preserveCollection: true })
    expect(readSyncedBookProgress(chapter.id, album)).toBe(36)
    expect(readSyncedBookProgress(chapter.id, 'kw:book_album_8')).toBe(46)
    player.seek(23)
    expect(readSyncedBookProgress(nextChapter.id, album)).toBe(23)
    currentAudio!.currentTime = 90
    currentAudio!.end()
    expect(usePlayer.getState()).toMatchObject({ track: nextChapter, playing: false })
    expect(readSyncedBookProgress(nextChapter.id, album)).toBe(0)
    expect(readSyncedBookProgress(chapter.id, album)).toBe(36)
  })

  it('暂停恢复的章节可以在解析媒体前将断点明确拖回开头', async () => {
    await player.playCollection(album, [chapter])
    player.seek(27)
    player.pause()
    player.restoreDataSession()
    expect(usePlayer.getState().position).toBe(27)
    player.seek(0)
    expect(readSyncedBookProgress(chapter.id, album)).toBe(0)
    expect(readPlayerSession().position).toBe(0)
    player.restoreDataSession()
    expect(usePlayer.getState().position).toBe(0)
  })

  it('有可信父专辑的有声章节单独播放时保留进度和原来的历史分类', async () => {
    const direct = { ...chapter, bookAlbumId: '7' }
    recordSyncedBookProgress(direct, album, 18, 90)
    await player.play(direct)
    expect(currentAudio!.currentTime).toBe(18)
    player.seek(29)
    player.pause()
    expect(readSyncedBookProgress(direct.id, album)).toBe(29)
    expect(readPlayerSession().track?.bookAlbumId).toBe('7')
    player.restoreDataSession()
    expect(usePlayer.getState()).toMatchObject({ track: direct, collectionId: null, position: 29 })
    const history = requests.find(
      ({ init, url }) => init?.method === 'POST' && url.pathname.endsWith('/history'),
    )
    expect(JSON.parse(String(history?.init?.body))).toEqual({ trackId: 'kw:1234@7', kind: 'track' })
  })

  it('关闭记录进度后从头播放，不覆盖已保存的听书断点', async () => {
    recordSyncedBookProgress(chapter, album, 26, 90)
    setPreference('rememberProgress', false)
    await player.playCollection(album, [chapter])
    expect(currentAudio!.currentTime).toBe(0)
    player.seek(40)
    player.pause()
    window.dispatchEvent(new Event('pagehide'))
    expect(readSyncedBookProgress(chapter.id, album)).toBe(26)
    expect(readPlayerSession()).toMatchObject({ track: chapter, position: 0 })
  })
})

describe('安卓播放队列与听书续播', () => {
  const first = { ...track, id: 'demo:queue-first' }
  const second = { ...track, id: 'demo:queue-second' }
  const third = { ...track, id: 'demo:queue-third' }
  const extra = { ...track, id: 'demo:queue-extra' }
  const album = 'kw:book_album_7'
  const chapter = { ...track, providerId: 'kw', bookAlbumId: '7', id: 'kw:7001' }
  const nextChapter = { ...chapter, id: 'kw:7002' }
  const lastChapter = { ...chapter, id: 'kw:7003' }
  const messages = { empty: '目录为空', error: '目录加载失败' }

  function bookPages(catalog: Track[]) {
    const initial = vi.mocked(fetch).getMockImplementation()!
    vi.mocked(fetch).mockImplementation(async (input, init) => {
      const url = new URL(String(input), 'http://localhost')
      if (!url.pathname.includes('/audiobooks/albums/')) return initial(input, init)
      const page = Number(url.searchParams.get('page'))
      return json({
        id: album,
        page,
        pageSize: 2,
        total: catalog.length,
        tracks: catalog.slice((page - 1) * 2, page * 2),
      })
    })
  }

  it('同号歌曲与章节可以分别入队、选择下一首和单独移除', async () => {
    const song = { ...first, id: 'kw:81', providerId: 'kw', title: '同号歌曲' }
    const episode = { ...song, title: '第八十一集', bookAlbumId: '99' }
    const otherEpisode = { ...episode, title: '另一专辑的八十一集', bookAlbumId: '100' }
    expect(player.enqueue([song, episode, otherEpisode, episode])).toBe(3)
    await player.play(song)

    usePlayer.setState({ mode: 'shuffle' })
    expect(player.enqueueNext(episode)).toBe(true)
    expect(usePlayer.getState().nextTrackIds).toEqual(['kw:81@99'])
    await player.next()
    expect(usePlayer.getState().track).toEqual(episode)
    expect(playedRequests().map(({ url }) => decodeURIComponent(url.pathname))).toEqual([
      '/api/v1/tracks/kw:81/play-info',
      '/api/v1/tracks/kw:81@99/play-info',
    ])
    await vi.waitFor(() =>
      expect(
        requests
          .filter(({ url }) => url.pathname.endsWith('/history'))
          .map(({ init }) => JSON.parse(String(init?.body))),
      ).toEqual([
        { trackId: 'kw:81', kind: 'track' },
        { trackId: 'kw:81@99', kind: 'track' },
      ]),
    )
    player.remove('kw:81@100')
    player.remove('kw:81')
    expect(usePlayer.getState().queue).toEqual([episode])
  })

  it('混合歌单按所选章节切歌，自动清理仅移除播完的歌曲', async () => {
    const song = { ...first, id: 'kw:81', providerId: 'kw', title: '同号歌曲' }
    const episode = { ...song, title: '第八十一集', bookAlbumId: '99' }
    const mixedCollection = 'local:mixed'
    const queue = [song, episode]
    setPreference('clearPlayed', true)
    await player.playCollection(mixedCollection, queue, episode)
    expect(usePlayer.getState()).toMatchObject({
      track: episode,
      queue,
      trackIds: ['kw:81', 'kw:81@99'],
    })
    await player.playCollection(mixedCollection, queue, song)
    currentAudio!.end()
    await vi.waitFor(() =>
      expect(usePlayer.getState()).toMatchObject({
        track: episode,
        queue: [episode],
        trackIds: ['kw:81@99'],
        playing: true,
      }),
    )
  })

  it('同号歌曲和章节的自然播放结局分别发送给对应历史', async () => {
    const song = { ...first, id: 'kw:81', providerId: 'kw', title: '同号歌曲' }
    const episode = { ...song, title: '第八十一集', bookAlbumId: '99' }
    const fetchFixture = vi.mocked(fetch).getMockImplementation()!
    vi.mocked(fetch).mockImplementation(async (input, init) => {
      const response = await fetchFixture(input, init)
      if (String(input).endsWith('/library/history') && init?.method === 'POST')
        return json({ ok: true, historyGeneration: 7 })
      return response
    })
    await player.play(song, [song, episode])
    currentAudio!.end()
    await vi.waitFor(() => expect(usePlayer.getState()).toMatchObject({ track: episode, playing: true }))
    // 播完最后一首时留在当前项，避免循环影响历史回执断言。
    usePlayer.setState({ queue: [] })
    currentAudio!.end()
    await vi.waitFor(() =>
      expect(
        requests
          .filter(({ url }) => url.pathname.endsWith('/outcome'))
          .map(({ url, init }) => [decodeURIComponent(url.pathname), JSON.parse(String(init?.body))])
          .sort(),
      ).toEqual([
        [
          '/api/v1/library/history/kw:81/outcome',
          expect.objectContaining({ historyGeneration: 7, completed: true }),
        ],
        [
          '/api/v1/library/history/kw:81@99/outcome',
          expect.objectContaining({ historyGeneration: 7, completed: true }),
        ],
      ]),
    )
  })

  it('单独播放有声章节时不接受裸编号返回的同号媒体', async () => {
    const episode = { ...first, id: 'kw:81', providerId: 'kw', title: '第八十一集', bookAlbumId: '99' }
    resolve = () => ({ ...info, trackId: 'kw:81' })
    await player.play(episode)
    expect(usePlayer.getState().error).toContain('与请求不匹配')
  })

  it('批量追加按输入顺序去重且保持当前音频；点播新歌插入当前之后', async () => {
    await player.play(second, [first, second, third])
    player.seek(21)
    const loadCount = currentAudio!.load.mock.calls.length
    expect(player.enqueue([third, extra, extra])).toBe(1)
    expect(player.enqueue([extra])).toBe(0)
    expect(usePlayer.getState()).toMatchObject({
      track: second,
      queue: [first, second, third, extra],
      position: 21,
      playing: true,
    })
    expect(currentAudio!.load).toHaveBeenCalledTimes(loadCount)

    await player.play(track)
    expect(usePlayer.getState().queue).toEqual([first, second, track, third, extra])
    await player.play(first)
    expect(usePlayer.getState()).toMatchObject({ track: first, queue: [first, second, track, third, extra] })
    player.seek(17)
    player.pause()
    const requestsBeforeResume = playedRequests().length
    await player.play(first)
    expect(usePlayer.getState()).toMatchObject({ track: first, position: 17, playing: true })
    expect(playedRequests()).toHaveLength(requestsBeforeResume)
  })

  it('歌单内点选已在队列的歌曲时保留队列编辑', async () => {
    await player.playCollection('local:music', [first, second, third])
    player.remove(third.id)
    player.enqueue([extra])
    await player.playCollection('local:music', [first, second, third], second)
    expect(usePlayer.getState()).toMatchObject({
      collectionId: 'local:music',
      track: second,
      queue: [first, second, extra],
    })
  })

  it('下一首移动已有歌曲，保存随机模式下的指定后继且不重新解析当前曲目', async () => {
    await player.play(second, [first, second, third])
    player.cycleMode()
    player.cycleMode()
    const count = playedRequests().length
    expect(player.enqueueNext(second)).toBe(false)
    expect(player.enqueueNext(extra)).toBe(true)
    expect(player.enqueueNext(first)).toBe(true)
    expect(playedRequests()).toHaveLength(count)
    expect(readPlayerSession()).toMatchObject({
      track: second,
      queue: [second, first, extra, third],
      nextTrackIds: [first.id, extra.id],
    })
    player.pause()
    player.restoreDataSession()
    await player.next()
    expect(usePlayer.getState().track).toEqual(first)
    await player.next()
    expect(usePlayer.getState().track).toEqual(extra)
  })

  it('同一本书快速选择不同集时取消旧目录请求，并从新选章节断点开始', async () => {
    recordSyncedBookProgress(nextChapter, album, 19, 90)
    let earlierSignal!: AbortSignal
    let finishEarlier!: (value: Track[]) => void
    const earlier = player.playDirectory(
      album,
      '新书',
      (signal) => {
        earlierSignal = signal
        return new Promise((resolve) => {
          finishEarlier = resolve
        })
      },
      messages,
      chapter.id,
    )
    const catalog = [chapter, nextChapter, lastChapter]
    await player.playDirectory(album, '新书', async () => catalog, messages, nextChapter.id)
    expect(earlierSignal.aborted).toBe(true)
    finishEarlier(catalog)
    await earlier
    expect(usePlayer.getState()).toMatchObject({
      track: nextChapter,
      queue: catalog,
      position: 19,
      playing: true,
    })
    await player.playDirectory(album, '新书', async () => catalog, messages, 'kw:9999')
    expect(useUI.getState().toast?.message).toMatch(/未在目录中找到/)
    expect(playedRequests()).toHaveLength(1)
  })

  it('续听已完成章节进入下一集，同书实时续听保持原媒体，从头播放清除断点', async () => {
    recordSyncedBookProgress(chapter, album, 90, 90, true)
    const catalog = [chapter, nextChapter, lastChapter]
    await player.playCollection(album, catalog, chapter, 'resume')
    expect(usePlayer.getState()).toMatchObject({ track: nextChapter, position: 0 })
    player.seek(33)
    player.pause()
    const count = playedRequests().length
    await player.playCollection(album, catalog, chapter, 'resume')
    expect(usePlayer.getState()).toMatchObject({ track: nextChapter, position: 33, playing: true })
    expect(playedRequests()).toHaveLength(count)
    await player.playCollection(album, catalog, nextChapter, 'restart')
    expect(usePlayer.getState()).toMatchObject({ track: nextChapter, position: 0, playing: true })
    expect(readSyncedBookProgress(nextChapter.id, album)).toBe(0)
  })

  it('小说按目录顺序切集，音乐单曲循环设置不影响全书，末集停在原处', async () => {
    player.cycleMode()
    const catalog = [chapter, nextChapter]
    await player.playCollection(album, catalog)
    currentAudio!.currentTime = 90
    currentAudio!.end()
    await vi.waitFor(() => expect(usePlayer.getState()).toMatchObject({ track: nextChapter, playing: true }))
    currentAudio!.currentTime = 90
    currentAudio!.end()
    expect(usePlayer.getState()).toMatchObject({ track: nextChapter, playing: false, mode: 'single' })
    player.resume()
    expect(useUI.getState().toast?.message).toBe('这本书已听完')
    expect(playedRequests()).toHaveLength(2)
  })

  it('冷恢复采用同书更新的断点，断点位于落盘窗口外时不回到旧章', async () => {
    await player.playCollection(album, [chapter, nextChapter])
    player.seek(16)
    player.pause()
    recordSyncedBookProgress(lastChapter, album, 42, 90)
    player.restoreDataSession()
    expect(usePlayer.getState()).toMatchObject({
      track: lastChapter,
      queue: [lastChapter],
      bookQueue: 'window',
      position: 42,
      playing: false,
    })
  })

  it('书内冷恢复按父专辑选择章节，不误选同号歌曲', async () => {
    const sameNumberSong = { ...track, id: nextChapter.id, providerId: 'kw', title: '同号歌曲' }
    const queue = [chapter, sameNumberSong, nextChapter]
    await player.playCollection(album, [chapter, nextChapter])
    player.pause()
    // 浏览器曾保存混合队列及整本标记。恢复时断点仍应定位相同父书的章节。
    usePlayer.setState({
      queue,
      trackIds: ['kw:7001@7', 'kw:7002', 'kw:7002@7'],
      bookQueue: 'window',
    })
    recordSyncedBookProgress(nextChapter, album, 43, 90)
    player.restoreDataSession()
    expect(usePlayer.getState()).toMatchObject({
      track: nextChapter,
      queue,
      bookQueue: 'window',
      position: 43,
      playing: false,
    })
  })

  it('小说窗口在目录下一页接回后续章节，不把窗口尾章当成整本听完', async () => {
    const catalog = Array.from({ length: 17 }, (_, index) => ({ ...chapter, id: 'kw:' + (7100 + index) }))
    const tail = catalog[15]!
    bookPages(catalog)
    await player.playDirectory(
      album,
      '新书',
      async (signal) => (await fetchBookPage(album, 8, signal)).tracks!,
      messages,
      tail.id,
      undefined,
      true,
    )
    expect(readPlayerSession()).toMatchObject({ bookQueue: 'window' })
    expect(readBookChapterPoint(tail.id, album)?.page).toBe(8)
    player.pause()
    player.restoreDataSession()
    expect(usePlayer.getState().track).toEqual(tail)
    await player.next()
    expect(usePlayer.getState()).toMatchObject({
      track: catalog[16],
      queue: catalog.slice(14),
      bookQueue: 'full',
      playing: true,
    })
    expect(
      vi.mocked(fetch).mock.calls.flatMap(([input]) => {
        const url = new URL(String(input), 'http://localhost')
        return url.pathname.includes('/audiobooks/albums/') ? [url.searchParams.get('page')] : []
      }),
    ).toEqual(['8', '9'])
  })

  it('清空待播取消已补页但仍在解析的续播，随后单曲采用自己的来源', async () => {
    bookPages([chapter, nextChapter, lastChapter])
    await player.playDirectory(
      album,
      '新书',
      async () => [chapter, nextChapter],
      messages,
      nextChapter.id,
      undefined,
      true,
    )
    let finish!: (value: PlayInfo) => void
    resolve = () =>
      new Promise((resolve) => {
        finish = resolve
      })
    const pending = player.next()
    await vi.waitFor(() => expect(finish).toBeTypeOf('function'))
    expect(usePlayer.getState().track).toEqual(lastChapter)
    const canceled = playedRequests().at(-1)?.init?.signal
    player.clearQueue()
    expect(canceled?.aborted).toBe(true)
    finish({ ...info, trackId: lastChapter.id })
    await pending
    expect(usePlayer.getState()).toMatchObject({
      track: nextChapter,
      queue: [nextChapter],
      collectionId: null,
      trackIds: [],
      bookQueue: null,
    })

    resolve = () => ({ ...info, trackId: extra.id })
    await player.play(extra)
    expect(usePlayer.getState()).toMatchObject({
      track: extra,
      queue: [nextChapter, extra],
      collectionId: null,
      trackIds: [],
    })
  })
})

describe('播放设置的母带优先与自动降级', () => {
  const primary = 'a'.repeat(24)
  const backup = 'b'.repeat(24)
  const describeSource = (id: string, qualitys: string[]): SourcesState['items'][number] => ({
    id,
    name: id,
    filename: id + '.js',
    version: '1',
    author: '',
    description: '',
    status: 'ready',
    allowHTTPHosts: [],
    platforms: { wy: { name: '网抑云', type: 'music', actions: ['musicUrl'], qualitys } },
  })
  const levels = () => playedRequests().map(({ url }) => url.searchParams.get('quality'))
  const usable = (quality: string, sourceId = primary) => ({
    ...info,
    trackId: liveTrack.id,
    quality,
    sourceId,
  })
  const unsupported = () =>
    json({ error: { code: 'unsupported_quality', message: '当前音源没有这一档' } }, 400)
  const sourceUnavailable = () =>
    new Response(JSON.stringify({ error: { code: 'media_unavailable', message: '没有可尝试的音源' } }), {
      status: 502,
      headers: {
        'Content-Type': 'application/json',
        'X-Melora-Resolve-Stage': 'resolve',
        'X-Melora-Resolve-Attempts': '0',
      },
    })

  const measured = (tier: string, verifiedTier: string, bitDepth?: number): PlayInfo => ({
    ...usable(tier),
    qualityReported: false,
    verifiedTier,
    audioSpec: bitDepth ? { codec: 'flac', bitDepth, sampleRate: 96000 } : { codec: 'mp3', bitrateKbps: 128 },
    url: 'https://media.example.org/' + tier,
  })
  it('母带脚本实际返回 128k 时继续找 Hi-Res，实测结果不再发起二次探测', async () => {
    settings.defaultQuality = 'master'
    sources = {
      activeSourceId: primary,
      items: [describeSource(primary, ['master', 'hires', 'flac', '128k'])],
    }
    resolve = (url) =>
      url.searchParams.get('quality') === 'master'
        ? measured('master', '128k')
        : measured('flac24bit', 'flac24bit', 24)
    await player.play(liveTrack)
    expect(levels()).toEqual(['master', 'flac24bit'])
    expect(Number(playedRequests()[0].url.searchParams.get('tierMs'))).toBeGreaterThan(0)
    expect(playedRequests()[1].url.searchParams.get('afterMaster')).toBe('1')
    expect(specRequests()).toHaveLength(0)
    expect(currentAudio!.src).toBe('https://media.example.org/flac24bit')
    expect(usePlayer.getState()).toMatchObject({
      requestedQuality: 'master',
      resolvedQuality: 'flac24bit',
      audioSpec: { codec: 'FLAC', bitDepth: 24 },
    })
  })

  it('母带实测无损，后续 Hi-Res 更低时直接复用无损；再次手选母带仍会重试', async () => {
    settings.defaultQuality = 'master'
    sources = {
      activeSourceId: primary,
      items: [describeSource(primary, ['master', 'hires', 'flac', '320k', '128k'])],
    }
    resolve = (url) =>
      url.searchParams.get('quality') === 'master'
        ? measured('master', 'flac', 16)
        : measured('flac24bit', '128k')
    await player.play({ ...liveTrack, qualities: ['master', 'hires', 'flac'] })
    expect(levels()).toEqual(['master', 'flac24bit'])
    expect(currentAudio!.src).toBe('https://media.example.org/master')
    expect(usePlayer.getState().resolvedQuality).toBe('flac')
    player.pause()
    player.seek(20)
    resolve = () => measured('master', 'master', 24)
    await player.setQuality('master')
    expect(levels()).toEqual(['master', 'flac24bit', 'master'])
    expect(usePlayer.getState()).toMatchObject({ resolvedQuality: 'flac24bit', position: 20, playing: false })
  })

  it('跨平台退到无损时保留母带入口，未识别的次档不能覆盖已验证的结果', async () => {
    settings.defaultQuality = 'master'
    sources = {
      activeSourceId: primary,
      items: [describeSource(primary, ['master', 'hires', 'flac', '128k'])],
    }
    resolve = (url) =>
      url.searchParams.get('quality') === 'master'
        ? {
            ...measured('master', 'flac', 16),
            resolvedTrack: { ...liveTrack, providerId: 'kw', id: 'kw:one', qualities: ['flac'] },
          }
        : { ...usable('flac24bit'), qualityReported: false }
    await player.play({ ...liveTrack, qualities: ['master', 'flac'] })
    expect(levels()).toEqual(['master', 'flac24bit'])
    expect(usePlayer.getState().availableQualities).toContain('master')
    expect(usePlayer.getState().resolvedQuality).toBe('flac')
  })

  it('手选母带拿到低码率不会替换正在播放的无损文件', async () => {
    sources = {
      activeSourceId: primary,
      items: [describeSource(primary, ['master', 'hires', 'flac', '320k'])],
    }
    settings.defaultQuality = 'flac'
    resolve = () => measured('flac', 'flac', 16)
    await player.play({ ...liveTrack, qualities: ['master', 'flac'] })
    const old = currentAudio!.src
    player.seek(19)
    resolve = () => measured('master', '128k')
    await player.setQuality('master')
    expect(levels()).toEqual(['flac', 'master', 'flac24bit'])
    expect(currentAudio!.src).toBe(old)
    expect(usePlayer.getState()).toMatchObject({ resolvedQuality: 'flac', position: 19, playing: true })
  })
  it('启用母带偏好时，源能力与最新设置并发读取', async () => {
    setPreference('preferMaster', true)
    sources = { activeSourceId: primary, items: [describeSource(primary, ['master'])] }
    let finishSettings!: (response: Response) => void
    settingsResponse = () =>
      new Promise((done) => {
        finishSettings = done
      })
    resolve = () => usable('master')

    const selecting = player.play(liveTrack)
    await vi.waitFor(() => expect(requests.some(({ url }) => url.pathname.endsWith('/sources'))).toBe(true))
    expect(playedRequests()).toHaveLength(0)
    finishSettings(json(settings))
    await selecting
    expect(levels()).toEqual(['master'])
  })

  it('新鲜源声明跳过不可用档位，不依赖歌曲目录音质', async () => {
    queryClient.setQueryData(['/sources'], {
      activeSourceId: primary,
      items: [describeSource(primary, ['320k', '128k'])],
    })
    settings.defaultQuality = 'flac24bit'
    resolve = () => usable('320k')
    await player.play({ ...liveTrack, qualities: ['flac24bit'], catalogQualities: ['flac24bit'] })
    expect(levels()).toEqual(['320k'])
    expect(usePlayer.getState()).toMatchObject({
      playing: true,
      requestedQuality: 'flac24bit',
      resolvedQuality: '320k',
    })
  })

  it('过期源声明不会限制后端现在可选的首档', async () => {
    queryClient.setQueryData(
      ['/sources'],
      {
        activeSourceId: primary,
        items: [describeSource(primary, ['320k', '128k'])],
      },
      { updatedAt: Date.now() - 30_001 },
    )
    settings.defaultQuality = 'flac24bit'
    resolve = () => usable('flac24bit')
    await player.play(liveTrack)
    expect(levels()).toEqual(['flac24bit'])
  })

  it('母带源未声明其它 Hi-Res 档时，不重复用别名解析同档', async () => {
    setPreference('preferMaster', true)
    sources = { activeSourceId: primary, items: [describeSource(primary, ['master', '128k'])] }
    resolve = (url) => (url.searchParams.get('quality') === 'master' ? unsupported() : usable('128k'))
    await player.play(liveTrack)
    expect(levels()).toEqual(['master', '128k'])
  })

  it('首档本地预算用完时取消慢请求并降档，忽略原请求迟到的成功', async () => {
    vi.useFakeTimers()
    settings.defaultQuality = 'flac24bit'
    let finishSlow!: (response: PlayInfo) => void
    resolve = (url) =>
      url.searchParams.get('quality') === 'flac24bit'
        ? new Promise((done) => {
            finishSlow = done
          })
        : { ...usable('flac'), url: 'https://media.example.org/low.flac' }

    const selecting = player.play(liveTrack)
    await vi.advanceTimersByTimeAsync(6_400)
    expect(levels()).toEqual(['flac24bit'])
    await vi.advanceTimersByTimeAsync(100)
    await selecting
    expect(levels()).toEqual(['flac24bit', 'flac'])
    expect(playedRequests()[0].init?.signal?.aborted).toBe(true)
    expect(currentAudio!.src).toBe('https://media.example.org/low.flac')
    finishSlow(usable('flac24bit'))
    await vi.advanceTimersByTimeAsync(0)
    expect(usePlayer.getState()).toMatchObject({ playing: true, resolvedQuality: 'flac' })
  })

  it('不支持首选时为首个可解析档保留完整预算，不会过早降到有损', async () => {
    vi.useFakeTimers()
    settings.defaultQuality = 'flac24bit'
    resolve = (url) => {
      const tier = url.searchParams.get('quality')
      if (tier === 'flac24bit') return unsupported()
      if (tier === 'flac')
        return new Promise<PlayInfo>((done) => setTimeout(() => done(usable('flac')), 4800))
      return usable('320k')
    }
    const selecting = player.play(liveTrack)
    await vi.advanceTimersByTimeAsync(4800)
    await selecting
    expect(levels()).toEqual(['flac24bit', 'flac'])
    expect(usePlayer.getState()).toMatchObject({
      playing: true,
      requestedQuality: 'flac24bit',
      resolvedQuality: 'flac',
    })
  })

  it('多个档位全部卡住时，14 秒内结束，不积累未取消的请求', async () => {
    vi.useFakeTimers()
    settings.defaultQuality = 'flac24bit'
    resolve = () => new Promise(() => {})
    const selecting = player.play(liveTrack)
    await vi.advanceTimersByTimeAsync(14_000)
    await selecting
    expect(levels()).toEqual(['flac24bit', 'flac', '320k', '128k'])
    expect(playedRequests().every(({ init }) => init?.signal?.aborted)).toBe(true)
    expect(usePlayer.getState()).toMatchObject({ loading: false, playing: false })
    expect(usePlayer.getState().error).toContain('解析超时')
  })

  it('恢复同档耗尽音源时允许降档，下一档可重新使用旧源', async () => {
    settings.defaultQuality = '320k'
    resolve = (url) =>
      url.searchParams.has('excludeSources') ? sourceUnavailable() : usable(url.searchParams.get('quality')!)
    await player.play(liveTrack)
    player.seek(26)
    currentAudio!.fail(2)
    await vi.waitFor(() =>
      expect(usePlayer.getState()).toMatchObject({
        resolvedQuality: '128k',
        requestedQuality: '320k',
        position: 26,
        playing: true,
      }),
    )
    expect(levels()).toEqual(['320k', '320k', '128k'])
    expect(playedRequests().map(({ url }) => url.searchParams.get('excludeSources'))).toEqual([
      null,
      primary,
      null,
    ])
  })

  it('自动档按服务端选定的档位恢复，未实测前不显示为实际音质', async () => {
    resolve = (url) => {
      const quality = url.searchParams.get('quality')
      if (quality === 'standard') return { ...usable('320k'), qualityReported: false }
      return quality === '320k' ? sourceUnavailable() : usable('128k')
    }
    await player.play(liveTrack)
    expect(usePlayer.getState()).toMatchObject({ requestedQuality: 'standard', resolvedQuality: null })
    currentAudio!.fail(2)
    await vi.waitFor(() =>
      expect(usePlayer.getState()).toMatchObject({
        playing: true,
        requestedQuality: 'standard',
        resolvedQuality: '128k',
      }),
    )
    expect(levels()).toEqual(['standard', '320k', '128k'])
  })

  it('竞速取消的源可在媒体错误时重试，已确定失败的源保持排除', async () => {
    const failed = 'c'.repeat(24)
    resolve = () => ({
      ...usable('128k'),
      attemptedSources: [primary, backup, failed],
      pendingSources: [backup],
    })
    await player.play(liveTrack)
    expect(usePlayer.getState().attemptedSources).toEqual([primary, failed])
    resolve = () => ({ ...usable('128k', backup), url: 'https://media.example.org/backup.mp3' })
    currentAudio!.fail(2)
    await vi.waitFor(() => expect(usePlayer.getState().sourceId).toBe(backup))
    expect(playedRequests()[1].url.searchParams.get('excludeSources')).toBe([primary, failed].join(','))
  })

  it('手动点击 320k 时保留档位，报错后仍听原来的媒体', async () => {
    resolve = () => usable('128k')
    await player.play({ ...liveTrack, qualities: ['320k', '128k'] })
    resolve = () => unsupported()
    await player.setQuality('320k')
    expect(levels()).toEqual(['standard', '320k'])
    expect(usePlayer.getState()).toMatchObject({ resolvedQuality: '128k', playing: true })
  })

  it('优先请求实际声明母带的源，浏览器偏好不会覆盖服务端保存值', async () => {
    sources = {
      activeSourceId: primary,
      items: [describeSource(primary, ['flac24bit', '320k']), describeSource(backup, ['master'])],
    }
    settings.defaultQuality = 'flac'
    setPreference('preferMaster', true)
    resolve = () => usable('master', backup)
    await player.play(liveTrack)
    expect(levels()).toEqual(['master'])
    expect(playedRequests()[0]?.url.searchParams.get('excludeSources')).toBe(primary)
    expect(usePlayer.getState()).toMatchObject({
      playing: true,
      requestedQuality: 'master',
      resolvedQuality: 'master',
      sourceId: backup,
    })
    expect(readPlayerSession().quality).toBe('master')
    expect(settings.defaultQuality).toBe('flac')
    expect(requests.some(({ init }) => init?.method === 'PATCH')).toBe(false)
  })

  it('脚本只返回地址时保留请求档位，不把请求的母带当成实际结果', async () => {
    sources = { activeSourceId: primary, items: [describeSource(primary, ['master', '128k'])] }
    setPreference('preferMaster', true)
    resolve = () => ({ ...usable('master'), qualityReported: false })
    await player.play({ ...liveTrack, catalogQualities: ['128k'] })
    expect(usePlayer.getState()).toMatchObject({
      playing: true,
      requestedQuality: 'master',
      resolvedQuality: null,
    })
  })

  it('母带不可用时解除只属于母带请求的候选排除，回落到主源 Hi-Res', async () => {
    sources = {
      activeSourceId: primary,
      items: [describeSource(primary, ['flac24bit']), describeSource(backup, ['master'])],
    }
    setPreference('preferMaster', true)
    resolve = (url) => (url.searchParams.get('quality') === 'master' ? unsupported() : usable('flac24bit'))
    await player.play(liveTrack)
    expect(levels()).toEqual(['master', 'flac24bit'])
    expect(playedRequests()[0]?.url.searchParams.get('excludeSources')).toBe(primary)
    expect(playedRequests()[1]?.url.searchParams.has('excludeSources')).toBe(false)
    expect(usePlayer.getState()).toMatchObject({
      sourceId: primary,
      requestedQuality: 'master',
      resolvedQuality: 'flac24bit',
    })
  })

  it('音源上报母带但当前播放平台只能提供 Hi-Res 时，使用真实档位标签', async () => {
    const mixed = describeSource(primary, ['hires'])
    mixed.platforms.kw = { ...mixed.platforms.wy, qualitys: ['master'] }
    sources = { activeSourceId: primary, items: [mixed] }
    setPreference('preferMaster', true)
    resolve = () => usable('master')
    await player.play(liveTrack)
    expect(levels()).toEqual(['master'])
    expect(usePlayer.getState()).toMatchObject({
      playing: true,
      requestedQuality: 'master',
      resolvedQuality: 'hires',
    })
    expect(usePlayer.getState().availableQualities).not.toContain('master')
  })

  it('关闭换源时按当前脚本能力降至 Hi-Res，不将别名标成母带', async () => {
    sources = {
      activeSourceId: primary,
      items: [describeSource(primary, ['hires', '320k']), describeSource(backup, ['master'])],
    }
    settings.autoSwitchSource = false
    setPreference('preferMaster', true)
    resolve = () => usable('hires')
    await player.play(liveTrack)
    expect(levels()).toEqual(['flac24bit'])
    expect(playedRequests()[0]?.url.searchParams.has('excludeSources')).toBe(false)
    expect(usePlayer.getState()).toMatchObject({
      playing: true,
      requestedQuality: 'master',
      resolvedQuality: 'hires',
      sourceId: primary,
      autoSwitchSource: false,
    })
  })

  it.each(['ape', 'wav'])('无损选项直接请求音源仅声明的格式 %s，并保留真实格式', async (format) => {
    settings.defaultQuality = 'flac'
    settings.autoSwitchSource = false
    const singleFormat = { ...liveTrack, qualities: [format, '320k'] }
    resolve = (url) => usable(url.searchParams.get('quality')!)
    await player.play(singleFormat)
    expect(levels()).toEqual([format])
    expect(usePlayer.getState()).toMatchObject({
      requestedQuality: 'flac',
      resolvedQuality: format,
      playing: true,
    })
    expect(usePlayer.getState().availableQualities).toEqual(['standard', 'flac', '320k'])
    expect(requests.some(({ url }) => url.pathname.endsWith('/sources'))).toBe(false)
  })

  it.each(['ape', 'wav'])('历史首选格式 %s 仍优先解析，继续保存在队列会话', async (format) => {
    settings.defaultQuality = format
    resolve = (url) => usable(url.searchParams.get('quality')!)
    await player.play({ ...liveTrack, qualities: ['flac', 'ape', 'wav'] })
    expect(levels()).toEqual([format])
    expect(readPlayerSession().quality).toBe(format)
    expect(usePlayer.getState().availableQualities).toEqual(['standard', 'flac'])
    expect(usePlayer.getState().resolvedQuality).toBe(format)
  })

  it('单曲手动切换无损时，先试其它无损格式再报错', async () => {
    resolve = (url) => {
      const format = url.searchParams.get('quality')!
      return format === 'flac' ? unsupported() : usable(format)
    }
    await player.play({ ...liveTrack, qualities: ['flac', 'ape', 'wav', '320k'] })
    player.seek(22)
    await player.setQuality('flac')
    expect(levels()).toEqual(['standard', 'flac', 'wav'])
    expect(usePlayer.getState()).toMatchObject({
      requestedQuality: 'flac',
      resolvedQuality: 'wav',
      playing: true,
      position: 22,
    })
    expect(requests.some(({ url }) => url.pathname.endsWith('/sources'))).toBe(false)
  })

  it('旧目录遗漏可用无损格式时，确认失败后读取一次源能力并维持无损', async () => {
    settings.defaultQuality = 'flac'
    settings.autoSwitchSource = false
    sources = {
      activeSourceId: primary,
      items: [describeSource(primary, ['ape']), describeSource(backup, ['wav'])],
    }
    resolve = (url) => (url.searchParams.get('quality') === 'flac' ? unsupported() : usable('ape'))
    await player.play({ ...liveTrack, qualities: ['flac', '320k'] })
    expect(levels()).toEqual(['flac', 'ape'])
    expect(requests.filter(({ url }) => url.pathname.endsWith('/sources'))).toHaveLength(1)
    expect(playedRequests().every(({ url }) => !url.searchParams.has('excludeSources'))).toBe(true)
    expect(usePlayer.getState()).toMatchObject({
      requestedQuality: 'flac',
      resolvedQuality: 'ape',
      playing: true,
    })
  })

  it('依序尝试下一级，保留首选音质和队列', async () => {
    settings.defaultQuality = 'flac24bit'
    const other = { ...liveTrack, id: 'wy:other' }
    resolve = (url) => {
      const quality = url.searchParams.get('quality')
      if (quality === 'flac24bit') return unsupported()
      if (quality === 'flac')
        return new Response(
          JSON.stringify({ error: { code: 'lx_resolve_failed', message: '脚本没有可用地址' } }),
          {
            status: 502,
            headers: {
              'Content-Type': 'application/json',
              'X-Melora-Resolve-Stage': 'resolve',
              'X-Melora-Resolve-Attempts': '1',
            },
          },
        )
      return usable('320k')
    }
    await player.play(liveTrack, [liveTrack, other])
    expect(levels()).toEqual(['flac24bit', 'flac', '320k'])
    expect(usePlayer.getState()).toMatchObject({
      playing: true,
      requestedQuality: 'flac24bit',
      resolvedQuality: '320k',
      queue: [liveTrack, other],
    })
    expect(settings.defaultQuality).toBe('flac24bit')
  })

  it.each([401, 429, 504])('遇到需要登录、限流和超时不会继续降级请求 %s', async (status) => {
    settings.defaultQuality = 'flac24bit'
    resolve = () => json({ error: { code: 'resolve_timeout', message: '暂时不可用' } }, status)
    await player.play(liveTrack)
    expect(levels()).toEqual(['flac24bit'])
    expect(usePlayer.getState()).toMatchObject({ playing: false, loading: false })
  })

  it('浏览器不能解码已选格式时，关闭换源也能使用同源更低音质并保留进度', async () => {
    settings.defaultQuality = 'flac24bit'
    settings.autoSwitchSource = false
    resolve = (url) => usable(url.searchParams.get('quality')!)
    await player.play(liveTrack)
    player.seek(27)
    player.setRate(1.5)
    currentAudio!.fail(4)
    await vi.waitFor(() => expect(usePlayer.getState().resolvedQuality).toBe('flac'))
    expect(levels()).toEqual(['flac24bit', 'flac'])
    expect(playedRequests().at(-1)?.url.searchParams.has('excludeSources')).toBe(false)
    expect(usePlayer.getState()).toMatchObject({
      requestedQuality: 'flac24bit',
      position: 27,
      playbackRate: 1.5,
    })
  })

  it.each([true, false])('媒体失败时读取最新自动换源设置 %s', async (enabled) => {
    settings.autoSwitchSource = !enabled
    resolve = (url) => usable('128k', url.searchParams.has('excludeSources') ? backup : primary)
    await player.play(liveTrack)
    settings.autoSwitchSource = enabled
    currentAudio!.fail(2)
    await vi.waitFor(() =>
      expect(usePlayer.getState()).toMatchObject({
        playing: true,
        autoSwitchSource: enabled,
        sourceId: enabled ? backup : primary,
      }),
    )
    expect(playedRequests()).toHaveLength(2)
    expect(playedRequests().at(-1)?.url.searchParams.get('excludeSources')).toBe(enabled ? primary : null)
  })
})

it('本地附件下载不创建服务器任务，删除当前项时保留其余队列', async () => {
  const local = { ...liveTrack, providerId: 'local', id: 'local:' + '2'.repeat(64), qualities: [] }
  const clicks: string[] = []
  const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
    this: HTMLAnchorElement,
  ) {
    clicks.push(this.href)
  })
  try {
    await downloadLocalMusic([local.id])
    expect(clicks).toEqual([
      window.location.origin + '/api/v1/local-music/' + encodeURIComponent(local.id) + '/audio?download=1',
    ])
    await expect(downloadLocalMusic(['local:../settings'])).rejects.toThrow()
    expect(fetch).not.toHaveBeenCalled()
  } finally {
    click.mockRestore()
  }
  vi.mocked(fetch).mockImplementation(async () => json(local))
  await player.play(local, [track, local, liveTrack])
  player.removeDeletedTracks([liveTrack.id])
  expect(usePlayer.getState().playing).toBe(true)
  await vi.waitFor(() => expect(usePlayer.getState().historyRecorded).toBe(true))
  const sync = vi.fn()
  listenSessionEdits(sync)
  try {
    player.removeDeletedTracks([local.id])
    expect(usePlayer.getState()).toMatchObject({ playing: false, track: null, queue: [track] })
    expect(sync).toHaveBeenCalledExactlyOnceWith(
      expect.objectContaining({ trackId: null }),
      expect.objectContaining({ track: null, queue: [track] }),
    )
  } finally {
    listenSessionEdits()
  }
})

describe('删歌与在途播放请求', () => {
  const local = { ...track, id: 'local:' + '2'.repeat(64), providerId: 'local' }
  const path = '/local-music/' + encodeURIComponent(local.id)

  it('删除仍在出声的旧曲时停止媒体，迟到的无源结果无法恢复旧曲', async () => {
    const backend = vi.mocked(fetch).getMockImplementation()!
    vi.mocked(fetch).mockImplementation(async (input, init) =>
      String(input).endsWith(path) ? json(local) : backend(input, init),
    )
    await player.play(local, [local, track])
    let release!: (response: Response) => void
    resolve = () => new Promise((done) => (release = done))
    const selecting = player.play(liveTrack)
    await vi.waitFor(() => expect(release).toBeTypeOf('function'))
    expect(usePlayer.getState().track).toEqual(liveTrack)
    expect(currentAudio!.paused).toBe(false)

    const sync = vi.fn()
    listenSessionEdits(sync)
    try {
      player.removeDeletedTracks([local.id])
      expect(playedRequests()[0].init?.signal?.aborted).toBe(true)
      release(json({ error: { code: 'lx_source_required', message: '没有音源' } }, 409))
      await selecting
      expect(usePlayer.getState()).toMatchObject({ track: null, queue: [track], playing: false })
      expect(currentAudio).toMatchObject({ paused: true, src: '' })
      expect(readPlayerSession()).toMatchObject({ track: null, queue: [track] })
      expect(sync).toHaveBeenCalledExactlyOnceWith(
        expect.objectContaining({ trackId: null }),
        expect.objectContaining({ track: null, queue: [track] }),
      )
    } finally {
      listenSessionEdits()
    }
  })

  it('删除尚未接管媒体的曲目时取消该请求并保留当前歌曲的真实进度', async () => {
    await player.play(track, [track, local])
    const element = currentAudio!
    player.seek(25)
    const backend = vi.mocked(fetch).getMockImplementation()!
    let release!: (response: Response) => void
    let signal: AbortSignal | null | undefined
    vi.mocked(fetch).mockImplementation((input, init) => {
      if (!String(input).endsWith(path)) return backend(input, init)
      signal = init?.signal
      return new Promise((done) => (release = done))
    })
    const selecting = player.play(local)
    await vi.waitFor(() => expect(release).toBeTypeOf('function'))
    element.currentTime = 26
    player.removeDeletedTracks([local.id])
    expect(signal?.aborted).toBe(true)
    release(json(local))
    await selecting
    expect(usePlayer.getState()).toMatchObject({ track, position: 26, queue: [track], playing: true })
    expect(element).toMatchObject({ paused: false, src: info.url })
    expect(readPlayerSession()).toMatchObject({ track, position: 26, queue: [track] })
  })

  it('异步载入的替换队列剔除解析期间删除的文件', async () => {
    await player.play(track)
    let release!: (response: Response) => void
    resolve = () => new Promise((done) => (release = done))
    const selecting = player.play(liveTrack, [liveTrack, local])
    await vi.waitFor(() => expect(release).toBeTypeOf('function'))
    player.removeDeletedTracks([local.id])
    release(json({ ...info, trackId: liveTrack.id }))
    await selecting
    expect(usePlayer.getState()).toMatchObject({ track: liveTrack, queue: [liveTrack], playing: true })
    expect(readPlayerSession().queue).toEqual([liveTrack])
  })
})

it.each(['stop', 'clearSession'] as const)('%s 只清理本机，明确清空待播仍同步剩余队列', async (action) => {
  await player.play(track, [track, liveTrack])
  await vi.waitFor(() => expect(usePlayer.getState().historyRecorded).toBe(true))
  const sync = vi.fn()
  listenSessionEdits(sync)
  try {
    player.clearQueue()
    expect(sync).toHaveBeenCalledTimes(1)
    expect(sync).toHaveBeenLastCalledWith(
      expect.objectContaining({ trackId: track.id }),
      expect.objectContaining({ track, queue: [track] }),
    )
    sync.mockClear()
    player[action]()
    expect(sync).not.toHaveBeenCalled()
    expect(readClientData(PLAYER_SESSION_KEYS.queue)).toBeNull()
    expect(readClientData(PLAYER_SESSION_KEYS.playback)).toBeNull()
    expect(currentAudio).toMatchObject({ paused: true, src: '' })
  } finally {
    listenSessionEdits()
  }
})

it('本地歌曲被浏览器阻止自动播放后，点播放沿用选中的本地文件', async () => {
  const local = { ...liveTrack, providerId: 'local', id: 'local:' + '4'.repeat(64), qualities: [] }
  vi.mocked(fetch).mockImplementation(async (input) =>
    String(input).endsWith('/library/history')
      ? json({ ok: true, historyGeneration: 1 })
      : json({ ...local, audioSpec: { codec: 'wav', bitDepth: 16, sampleRate: 8000 } }),
  )
  player.setRate(1)
  currentAudio!.play.mockRejectedValueOnce(new DOMException('blocked', 'NotAllowedError'))

  await player.play(local)

  expect(usePlayer.getState()).toMatchObject({
    track: local,
    playing: false,
    loading: false,
    error: expect.stringContaining('请点击播放继续'),
  })
  expect(fetch).toHaveBeenCalledTimes(1)
  const url = currentAudio!.src
  await player.retry()
  expect(usePlayer.getState()).toMatchObject({ track: local, playing: true, error: null })
  expect(currentAudio!.src).toBe(url)
  const reads = vi.mocked(fetch).mock.calls.filter(([input]) => String(input).includes('/local-music/'))
  expect(reads).toHaveLength(1)
})

describe('在线歌曲优先使用本地录音', () => {
  const id = 'local:' + 'c'.repeat(64)
  const audioSpec = { codec: 'flac', bitDepth: 24, sampleRate: 96000 }
  const matches = { [liveTrack.id]: { id, audioSpec } }
  const second = { ...liveTrack, id: 'wy:two', title: '第二首' }
  const queue = [liveTrack, second]
  function enable(online = true) {
    queryClient.setQueryData(['/auth/session'], { localPlaybackEnabled: true })
    queryClient.setQueryData(['/providers'], online ? [liveProvider] : [])
  }
  it('未配源的歌单仍能播本地，以原平台身份写入历史，未命中保留当前播放', async () => {
    enable(false)
    vi.mocked(fetch).mockResolvedValueOnce(json({ matches }))
    await player.playCollection('wy:playlist_123', queue, liveTrack)
    expect(usePlayer.getState()).toMatchObject({
      track: liveTrack,
      queue,
      localPlaybackId: id,
      sourceId: null,
      playing: true,
      audioSpec: { bitDepth: 24 },
      resolvedQuality: 'flac24bit',
    })
    expect(currentAudio!.src).toContain('/local-music/' + encodeURIComponent(id) + '/audio')
    expect(useUI.getState().sourceGate).toBeNull()
    expect(playedRequests()).toHaveLength(0)
    expect(requests.some(({ url }) => url.pathname.endsWith('/settings'))).toBe(false)
    await vi.waitFor(() =>
      expect(
        requests.some(
          ({ url, init }) =>
            url.pathname.endsWith('/library/history') &&
            JSON.parse(String(init?.body)).trackId === liveTrack.id,
        ),
      ).toBe(true),
    )
    vi.mocked(fetch).mockResolvedValueOnce(json({ matches: {} }))
    await player.play(second)
    expect(useUI.getState().sourceGate).toBe('play')
    expect(usePlayer.getState()).toMatchObject({
      track: liveTrack,
      localPlaybackId: id,
      playing: true,
      loading: false,
    })
    expect(playedRequests()).toHaveLength(0)
  })
  it.each([2, 3, 4])('本地媒体错误 %s 仅回退一次在线，保留进度和歌曲身份', async (code) => {
    enable()
    vi.mocked(fetch).mockResolvedValueOnce(json({ matches }))
    await player.play(liveTrack, queue)
    const element = currentAudio!
    player.seek(22)
    element.fail(code)
    await vi.waitFor(() => expect(element.src).toBe(info.url))
    expect(usePlayer.getState()).toMatchObject({
      track: liveTrack,
      queue,
      playing: true,
      loading: false,
      localPlaybackId: null,
      sourceId: 'source-a',
    })
    expect(element.currentTime).toBe(22)
    expect(playedRequests()).toHaveLength(1)
    expect(requests.filter(({ url }) => url.pathname.endsWith('/library/history'))).toHaveLength(1)
  })
  it('迟到的本地匹配不能覆盖用户新选的歌曲', async () => {
    enable()
    let release!: (response: Response) => void
    const pending = new Promise<Response>((done) => (release = done))
    vi.mocked(fetch)
      .mockReturnValueOnce(pending)
      .mockResolvedValueOnce(json({ matches: {} }))
    const delayed = player.play(liveTrack, queue)
    await vi.waitFor(() => expect(fetch).toHaveBeenCalledTimes(1))
    await player.play(second, queue)
    release(json({ matches }))
    await delayed
    expect(usePlayer.getState()).toMatchObject({ track: second, localPlaybackId: null, playing: true })
    expect(currentAudio!.src).toBe(info.url)
    expect(playedRequests()).toHaveLength(1)
  })
  it.each([{}, { matches: { [liveTrack.id]: { id: '../settings' } } }, { matches: {}, scanning: true }])(
    '匹配异常、非法 ID 和首次索引均不干扰在线解析 %#',
    async (data) => {
      enable()
      vi.mocked(fetch).mockResolvedValueOnce(json(data))
      await player.play(liveTrack)
      expect(usePlayer.getState()).toMatchObject({ track: liveTrack, playing: true, localPlaybackId: null })
      expect(currentAudio!.src).toBe(info.url)
    },
  )
  it('关闭偏好或播放有声书不查询本地录音', async () => {
    queryClient.setQueryData(['/auth/session'], { localPlaybackEnabled: false })
    await player.play(liveTrack)
    queryClient.setQueryData(['/auth/session'], { localPlaybackEnabled: true })
    await player.play({ ...liveTrack, id: 'kw:123', providerId: 'kw', bookAlbumId: '42' })
    expect(playedRequests()).toHaveLength(2)
    expect(requests.some(({ url }) => url.pathname.endsWith('/local-music/matches'))).toBe(false)
  })
})

it('弱网切换本地歌曲时，上一首尚未完成的起播不能在下一首读取期间出声', async () => {
  const first = { ...liveTrack, providerId: 'local', id: 'local:' + '1'.repeat(64), qualities: [] }
  const second = { ...first, id: 'local:' + '2'.repeat(64) }
  const queue = [first, second]
  let release!: (response: Response) => void
  const pending = new Promise<Response>((done) => (release = done))
  vi.mocked(fetch).mockImplementation(async (input) => {
    if (String(input).endsWith(encodeURIComponent(second.id))) return pending
    return json(String(input).endsWith('/library/history') ? { ok: true, historyGeneration: 1 } : first)
  })
  player.setRate(1)
  const element = currentAudio!
  let started!: () => void
  element.play.mockImplementationOnce(() => {
    element.paused = false
    return new Promise<void>((done) => (started = done))
  })
  const initial = player.play(first, queue)
  await vi.waitFor(() => expect(started).toBeTypeOf('function'))
  const next = player.play(second, queue)
  expect(element.paused).toBe(true)
  element.paused = false
  element.dispatchEvent(new Event('playing'))
  started()
  await initial
  expect(element.paused).toBe(true)
  expect(usePlayer.getState()).toMatchObject({ track: second, playing: false, loading: true })
  release(json(second))
  await next
  expect(element.src).toContain(encodeURIComponent(second.id))
  expect(usePlayer.getState()).toMatchObject({ track: second, playing: true, loading: false })
})

it('切歌后迟到的 waiting 不让已流畅播放的新曲重新转圈', async () => {
  const second = { ...track, id: 'demo:two' }
  await player.play(track, [track, second])
  await player.next()
  const element = currentAudio!
  element.readyState = 4
  element.dispatchEvent(new Event('waiting'))
  expect(usePlayer.getState()).toMatchObject({ track: second, playing: true, loading: false })
  player.pause()
  element.readyState = 1
  element.dispatchEvent(new Event('waiting'))
  expect(usePlayer.getState()).toMatchObject({ playing: false, loading: false })
})

it('本地歌曲直连授权文件并写入一次最近播放，不调用在线解析或换源', async () => {
  const local = { ...liveTrack, providerId: 'local', id: 'local:' + '1'.repeat(64), qualities: [] }
  queryClient.setQueryData(['/providers'], [])
  vi.mocked(fetch).mockImplementation(async (input, init) => {
    if (String(input).endsWith('/library/history') && init?.method === 'POST')
      return json({ ok: true, historyGeneration: 1 })
    return json({ ...local, audioSpec: { codec: 'flac', bitDepth: 24, sampleRate: 96000 } })
  })
  await player.play(local, [local])
  expect(usePlayer.getState()).toMatchObject({ playing: true, resolvedQuality: 'flac24bit', sourceId: null })
  expect(currentAudio!.src).toBe(
    window.location.origin + '/api/v1/local-music/' + encodeURIComponent(local.id) + '/audio',
  )
  await vi.waitFor(() => expect(usePlayer.getState().historyRecorded).toBe(true))
  expect(fetch).toHaveBeenCalledTimes(2)
  expect(vi.mocked(fetch).mock.calls[1]).toEqual([
    expect.stringMatching(/\/library\/history$/),
    expect.objectContaining({ method: 'POST', body: JSON.stringify({ trackId: local.id, kind: 'track' }) }),
  ])
  currentAudio!.dispatchEvent(new Event('playing'))
  currentAudio!.fail(2)
  expect(usePlayer.getState().error).toContain('本地歌曲')
  expect(fetch).toHaveBeenCalledTimes(2)
  await player.play({ ...local, id: 'local:../settings' })
  expect(fetch).toHaveBeenCalledTimes(2)
})

describe('本地音频播放失败诊断', () => {
  const first = { ...liveTrack, id: 'local:' + '2'.repeat(64), providerId: 'local', qualities: [] }
  const second = { ...first, id: 'local:' + '3'.repeat(64) }
  const received: (RequestInit | undefined)[] = []
  let probe: () => Response | Promise<Response>

  function flacResponse() {
    const data = new Uint8Array(64)
    data.set(new TextEncoder().encode('fLaC'))
    return new Response(data, {
      status: 206,
      headers: { 'Content-Type': 'audio/flac', 'Content-Range': 'bytes 0-63/1024' },
    })
  }

  beforeEach(() => {
    received.length = 0
    probe = flacResponse
    queryClient.setQueryData(['/providers'], [])
    vi.mocked(fetch).mockImplementation(async (input, init) => {
      const url = String(input)
      if (url.endsWith('/audio')) {
        received.push(init)
        return probe()
      }
      if (url.endsWith('/library/history') && init?.method === 'POST')
        return json({ ok: true, historyGeneration: 1 })
      if (url.includes('/local-music/'))
        return json({
          ...(url.endsWith(encodeURIComponent(second.id)) ? second : first),
          audioSpec: { codec: 'flac', bitDepth: 16, sampleRate: 44100 },
        })
      throw new Error('unexpected diagnostic request')
    })
  })

  it.each([
    [401, 'application/json', '{}', '登录已失效'],
    [403, 'application/json', '{}', '目录访问权限'],
    [404, 'application/json', '{}', '找不到本地音频文件'],
    [416, 'application/json', '{}', '文件范围已失效'],
    [200, 'text/html', '<html>login</html>', '返回了非音频内容'],
    [200, 'audio/flac', '  <html>login</html>', '返回了非音频内容'],
    [206, 'audio/flac', 'fLaC', '返回的文件范围异常'],
  ])('根据音频响应 %s %s 给出对应提示', async (status, contentType, body, message) => {
    probe = () => new Response(body, { status, headers: { 'Content-Type': contentType } })
    await player.play(first)
    expect(received).toHaveLength(0)
    currentAudio!.fail(4)
    currentAudio!.fail(4)
    await vi.waitFor(() => expect(usePlayer.getState().error).toContain(message))
    expect(received).toEqual([expect.objectContaining({ headers: { Range: 'bytes=0-63' } })])
    expect(usePlayer.getState()).toMatchObject({ loading: false, playing: false })
  })

  it('有实际音频响应时才报告浏览器解码失败', async () => {
    await player.play(first)
    currentAudio!.fail(3)
    await vi.waitFor(() => expect(usePlayer.getState().error).toBe('浏览器未能解码本地音频。'))
    expect(received).toHaveLength(1)
  })

  it('音频范围响应被截断时报告响应错误', async () => {
    probe = () =>
      new Response('fLaC', {
        status: 206,
        headers: { 'Content-Type': 'audio/flac', 'Content-Range': 'bytes 0-63/1024' },
      })
    await player.play(first)
    currentAudio!.fail(3)
    await vi.waitFor(() => expect(usePlayer.getState().error).toContain('返回的文件范围异常'))
  })

  it('服务忽略 Range 时仅检查文件开头并停止读取', async () => {
    const cancel = vi.fn()
    const data = new Uint8Array(2048)
    data.set(new TextEncoder().encode('fLaC'))
    probe = () =>
      new Response(new ReadableStream({ start: (stream) => stream.enqueue(data), cancel }), {
        headers: { 'Content-Type': 'audio/flac' },
      })
    await player.play(first)
    currentAudio!.fail(3)
    await vi.waitFor(() => expect(usePlayer.getState().error).toBe('浏览器未能解码本地音频。'))
    expect(cancel).toHaveBeenCalledTimes(1)
  })

  it('浏览器 play 报 NotSupportedError 后检查真实媒体响应', async () => {
    await player.play(first)
    player.pause()
    currentAudio!.play.mockRejectedValueOnce(new DOMException('unsupported media', 'NotSupportedError'))
    player.resume()
    await vi.waitFor(() => expect(usePlayer.getState().error).toBe('浏览器未能播放此本地音频文件。'))
    expect(received).toHaveLength(1)
  })

  it.each(['pause', 'switch'] as const)('忽略 %s 后迟到的本地音频错误', async (action) => {
    let complete!: (result: Response) => void
    probe = () => new Promise((resolve) => (complete = resolve))
    await player.play(first)
    currentAudio!.fail(3)
    expect(received).toHaveLength(1)
    expect(usePlayer.getState()).toMatchObject({ loading: true, error: null })
    if (action === 'pause') {
      player.pause()
      currentAudio!.fail(3)
    } else {
      await player.play(second)
      currentAudio!.dispatchEvent(new Event('error'))
    }
    expect(received[0]?.signal?.aborted).toBe(true)
    complete(json({ error: 'expired' }, 401))
    await new Promise((resolve) => setTimeout(resolve, 0))
    expect(received).toHaveLength(1)
    expect(usePlayer.getState()).toMatchObject({
      track: { id: action === 'switch' ? second.id : first.id },
      playing: action === 'switch',
      loading: false,
      error: null,
    })
  })
})

describe('当前标签刷新续播', () => {
  let oldAudio: FakeAudio | undefined
  let app: typeof import('./player')
  const ref = 'abcdefghij1234567890'
  const streamPath = '/api/v1/tracks/wy%3Aonline-one/stream?ref=' + ref
  const historyRequests = () =>
    requests.filter(({ url, init }) => url.pathname.endsWith('/history') && init?.method === 'POST')
  beforeEach(async () => {
    oldAudio = currentAudio
    sessionStorage.clear()
    vi.resetModules()
    app = await import('./player')
    // 在自动模式中模拟直连失败后已切到中转的会话。
    app.player.setRate(1)
    currentAudio!.play.mockRejectedValueOnce(new DOMException('network', 'NotSupportedError'))
    settings.defaultQuality = 'flac'
    resolve = () => ({
      ...info,
      trackId: liveTrack.id,
      streamId: ref,
      url: 'https://media.example.org/music?token=PRIVATE',
      quality: 'flac',
      sourceId: 'source-a',
      audioSpec: { codec: 'FLAC', bitDepth: 16, sampleRate: 44100 },
    })
    await app.player.play(liveTrack, [liveTrack, track])
    await vi.waitFor(() => expect(app.usePlayer.getState().historyRecorded).toBe(true))
    app.player.seek(28)
    currentAudio!.currentTime = 28.85
  })
  afterEach(() => {
    app.player.stop()
    sessionStorage.clear()
    currentAudio = oldAudio
  })
  async function navigate(type = 'reload', persisted = false) {
    window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted }))
    vi.stubGlobal('performance', {
      now: performance.now.bind(performance),
      getEntriesByType: () => [{ type }],
    })
    vi.resetModules()
    app = await import('./player')
  }
  it('关闭启动播放仍按实际时钟续播，复用后端引用，不重复出声或记历史', async () => {
    const previous = currentAudio
    app.player.setRate(1.25)
    await navigate()
    expect(previous).toMatchObject({ paused: true, src: '' })
    expect(app.player.hasReloadSession).toBe(true)
    expect(sessionStorage.length).toBe(0)
    await Promise.all([app.player.startupPlayback(), app.player.startupPlayback()])
    expect(app.player.hasReloadSession).toBe(true)
    expect(currentAudio).toMatchObject({
      currentTime: 28.85,
      paused: false,
      playbackRate: 1.25,
      src: location.origin + streamPath,
    })
    expect(currentAudio!.play).toHaveBeenCalledOnce()
    expect(app.usePlayer.getState()).toMatchObject({
      playing: true,
      track: liveTrack,
      quality: 'flac',
      resolvedQuality: 'flac',
      sourceId: 'source-a',
      audioSpec: { codec: 'FLAC', bitDepth: 16 },
    })
    expect(playedRequests()).toHaveLength(1)
    expect(historyRequests()).toHaveLength(1)
    window.dispatchEvent(new PageTransitionEvent('pagehide'))
    expect(JSON.stringify(sessionStorage)).not.toMatch(/PRIVATE|media\.example\.org/)
    expect(JSON.stringify(localStorage)).not.toContain(ref)
  })
  it('启动自动播放开启时，暂停后刷新仍暂停；普通重新打开遵循原设置', async () => {
    setPreference('autoPlay', true)
    app.player.pause()
    await navigate()
    await app.player.startupPlayback()
    expect(app.usePlayer.getState()).toMatchObject({ playing: false, loading: false, position: 28.85 })
    expect(playedRequests()).toHaveLength(1)
    await navigate('navigate')
    await app.player.startupPlayback()
    expect(app.usePlayer.getState().playing).toBe(true)
    expect(playedRequests()).toHaveLength(2)
  })
  it.each([
    ['navigate', false],
    ['back_forward', false],
    ['reload', true],
  ] as const)('普通导航或 BFCache 不触发刷新续播 %s/%s', async (type, persisted) => {
    await navigate(type, persisted)
    await app.player.startupPlayback()
    expect(app.usePlayer.getState().playing).toBe(false)
    expect(playedRequests()).toHaveLength(1)
  })
  it('临时引用失效重新解析原音质，保留原音源和进度', async () => {
    await navigate()
    app.player.setRate(1)
    currentAudio!.play.mockRejectedValueOnce(new DOMException('expired', 'NotSupportedError'))
    resolve = () => ({ ...info, trackId: liveTrack.id, sourceId: 'source-a', quality: 'flac' })
    await app.player.startupPlayback()
    await vi.waitFor(() => expect(app.usePlayer.getState().playing).toBe(true))
    expect(playedRequests()).toHaveLength(2)
    const params = playedRequests()[1].url.searchParams
    expect(params.get('quality')).toBe('flac')
    expect(params.has('excludeSources')).toBe(false)
    expect(currentAudio).toMatchObject({ currentTime: 28.85, src: info.url })
    expect(historyRequests()).toHaveLength(1)
  })
  it('选择设备直连后刷新不再复用此前的中转引用', async () => {
    setAudioTransport('direct')
    await navigate()
    await app.player.startupPlayback()
    expect(playedRequests()).toHaveLength(2)
    expect(playedRequests()[1].url.searchParams.has('stream')).toBe(false)
    expect(currentAudio).toMatchObject({
      currentTime: 28.85,
      src: 'https://media.example.org/music?token=PRIVATE',
    })
  })
  it('自动播放受限不换源，点击播放直接使用该流', async () => {
    await navigate()
    app.player.setRate(1)
    currentAudio!.play.mockRejectedValueOnce(new DOMException('blocked', 'NotAllowedError'))
    await app.player.startupPlayback()
    expect(app.usePlayer.getState()).toMatchObject({
      playing: false,
      loading: false,
      error: expect.stringContaining('自动播放'),
    })
    await app.player.retry()
    expect(currentAudio).toMatchObject({ currentTime: 28.85, paused: false })
    expect(playedRequests()).toHaveLength(1)
  })
  it('过期引用会在加载前丢弃，直连地址重新解析且不写入刷新记录', async () => {
    resolve = () => ({
      ...info,
      trackId: liveTrack.id,
      streamId: ref,
      expiresAt: new Date(Date.now() - 1000).toISOString(),
    })
    await app.player.setQuality('320k')
    app.player.seek(13)
    const count = playedRequests().length
    resolve = () => ({
      ...info,
      trackId: liveTrack.id,
      url: 'https://media.example.org/test?token=TEMPORARY',
    })
    await navigate()
    await app.player.startupPlayback()
    expect(playedRequests()).toHaveLength(count + 1)
    expect(currentAudio).toMatchObject({
      currentTime: 13,
      paused: false,
      src: 'https://media.example.org/test?token=TEMPORARY',
    })
    window.dispatchEvent(new PageTransitionEvent('pagehide'))
    expect(JSON.stringify(sessionStorage)).not.toMatch(/TEMPORARY|media\.example\.org/)
  })
  it('关闭记住进度时刷新继续播放，但不留断点', async () => {
    const { setPreference } = await import('../lib/preferences')
    setPreference('rememberProgress', false)
    await navigate()
    await app.player.startupPlayback()
    expect(currentAudio).toMatchObject({ currentTime: 0, paused: false })
  })
  it('连续刷新时第二次沿用原流引用，但读取最新进度', async () => {
    await navigate()
    await app.player.startupPlayback()
    currentAudio!.currentTime = 31.94
    await navigate()
    await app.player.startupPlayback()
    expect(currentAudio).toMatchObject({
      currentTime: 31.94,
      paused: false,
      src: location.origin + streamPath,
    })
    expect(playedRequests()).toHaveLength(1)
    expect(historyRequests()).toHaveLength(1)
  })
  it('未确认的新曲目不会接手旧曲的播放引用', async () => {
    let release!: () => void
    const gate = new Promise<void>((done) => {
      release = done
    })
    settingsResponse = async () => {
      await gate
      return json(settings)
    }
    const pending = app.player.play(track)
    expect(app.usePlayer.getState().track?.id).toBe(track.id)
    await navigate()
    release()
    await pending
    await app.player.startupPlayback()
    expect(currentAudio).toMatchObject({
      src: location.origin + streamPath,
      paused: false,
      currentTime: 28.85,
    })
    expect(app.usePlayer.getState().track?.id).toBe(liveTrack.id)
  })
  it('数据代际切换清除刷新意图', async () => {
    await navigate()
    const { activateDataIdentity } = await import('../lib/data-identity')
    activateDataIdentity({ generation: 'e'.repeat(32), resetLegacy: true })
    app.player.restoreDataSession()
    expect(app.player.hasReloadSession).toBe(false)
    await app.player.startupPlayback()
    expect(app.usePlayer.getState()).toMatchObject({ track: null, playing: false })
    expect(playedRequests()).toHaveLength(1)
  })
})

it.each([true, false])(
  '清空等待旧 POST，解除清空后才发送期间真实出声的新会话，删除成功 %s',
  async (success) => {
    const next = { ...track, id: 'demo:second' }
    const original = vi.mocked(fetch).getMockImplementation()!
    const order: string[] = []
    let finishOld!: () => void
    let finishDelete!: () => void
    let finishCache!: () => void
    vi.mocked(fetch).mockImplementation(async (input, init) => {
      if (!String(input).endsWith('/library/history')) return original(input, init)
      if (init?.method === 'DELETE') {
        order.push('delete')
        return new Promise<Response>((resolve) => {
          finishDelete = () =>
            resolve(success ? json({ ok: true }) : json({ error: { message: '删除失败' } }, 503))
        })
      }
      const id = JSON.parse(String(init?.body)).trackId
      order.push(id)
      if (id === track.id)
        return new Promise<Response>((resolve) => {
          finishOld = () => resolve(json({ ok: true, historyGeneration: 1 }))
        })
      return json({ ok: true, historyGeneration: success ? 2 : 1 })
    })
    await player.play(track, [track, next])
    await vi.waitFor(() => expect(order).toEqual([track.id]))
    const clearing = player.clearHistory(
      currentDataSignal(),
      () =>
        new Promise<void>((resolve) => {
          order.push('cache')
          finishCache = resolve
        }),
    )
    await Promise.resolve()
    expect(order).toEqual([track.id])
    finishOld()
    await vi.waitFor(() => expect(order).toEqual([track.id, 'delete']))
    currentAudio!.end()
    await vi.waitFor(() => expect(usePlayer.getState()).toMatchObject({ track: next, playing: true }))
    expect(order).toEqual([track.id, 'delete'])
    finishDelete()
    if (success) {
      await vi.waitFor(() => expect(order).toEqual([track.id, 'delete', 'cache']))
      finishCache()
      await clearing
    } else await expect(clearing).rejects.toThrow('删除失败')
    await vi.waitFor(() =>
      expect(usePlayer.getState()).toMatchObject({
        historyRecorded: true,
        historyGeneration: success ? 2 : 1,
      }),
    )
    expect(order).toEqual([track.id, 'delete', ...(success ? ['cache'] : []), next.id])
    expect(pendingPlayOutcomesForTest()).toEqual([])
    expect(requests.filter(({ url }) => url.pathname.endsWith('/outcome'))).toHaveLength(success ? 0 : 1)
  },
)

it('切音质时系统暂停，迟到的解析不再自行播放', async () => {
  await player.play(track)
  let finish!: (info: PlayInfo) => void
  resolve = () =>
    new Promise<PlayInfo>((done) => {
      finish = done
    })
  const pending = player.setQuality('flac')
  await vi.waitFor(() => expect(finish).toBeTypeOf('function'))
  currentAudio!.pause()
  finish({ ...info, quality: 'flac', url: 'https://media.example.org/hi.ogg' })
  await pending
  expect(currentAudio!.paused).toBe(true)
  expect(usePlayer.getState()).toMatchObject({ playing: false, loading: false })
})

it('自然播完遇到下一首缺源时停止播放状态', async () => {
  queryClient.setQueryData(
    ['/providers'],
    [{ ...liveProvider, capabilities: { ...liveProvider.capabilities, play: false } }],
  )
  await player.play(track, [track, liveTrack])
  currentAudio!.end()
  await vi.waitFor(() => expect(useUI.getState().sourceGate).toBe('play'))
  expect(usePlayer.getState()).toMatchObject({ playing: false, loading: false, recovering: false })
})

it.each(['list', 'shuffle'] as const)('连续手动下一首跳过在途候选，迟到回执不回退，模式 %s', async (mode) => {
  const following = ['b', 'c', 'd'].map((id) => ({ ...track, id: 'demo:' + id }))
  await player.play(track, [track, ...following])
  usePlayer.setState({ mode })
  if (mode === 'shuffle') for (const next of [...following].reverse()) player.enqueueNext(next)
  const releases: Array<() => void> = []
  resolve = (url) =>
    new Promise<PlayInfo>((done) =>
      releases.push(() => done({ ...info, trackId: decodeURIComponent(url.pathname.split('/').at(-2)!) })),
    )
  const pending = []
  for (const next of following) {
    pending.push(player.next())
    await vi.waitFor(() => expect(releases).toHaveLength(pending.length))
    expect(usePlayer.getState().track).toEqual(next)
  }
  releases.reverse().forEach((release) => release())
  await Promise.all(pending)
  expect(usePlayer.getState()).toMatchObject({ track: following[2], playing: true })
})

it.each([true, false])('切换音质期间自然播完不等待迟到回执，成功 %s', async (success) => {
  const next = { ...track, id: 'demo:two' }
  await player.play(track, [track, next])
  let finish!: (value: PlayInfo | Response) => void
  resolve = () =>
    new Promise<PlayInfo | Response>((done) => {
      finish = done
    })
  const pending = player.setQuality('flac')
  await vi.waitFor(() => expect(finish).toBeTypeOf('function'))
  resolve = () => ({ ...info, trackId: next.id })
  currentAudio!.currentTime = 90
  currentAudio!.end()
  await vi.waitFor(() => expect(usePlayer.getState()).toMatchObject({ track: next, playing: true }))
  finish(
    success
      ? { ...info, quality: 'flac', url: 'https://media.example.org/hi.ogg' }
      : json({ error: { message: '不可用' } }, 400),
  )
  await pending
  expect(usePlayer.getState()).toMatchObject({ track: next, playing: true, error: null })
  expect(requests.filter(({ url }) => url.pathname.endsWith('/outcome'))).toHaveLength(1)
})

it.each([true, false])('系统旧曲定位不影响候选同号章节，网页主动定位 %s', async (manual) => {
  const actions = new Map<string, MediaSessionActionHandler>()
  const session = {
    metadata: null,
    playbackState: 'none',
    setActionHandler(action: string, fn: MediaSessionActionHandler) {
      actions.set(action, fn)
    },
  }
  vi.stubGlobal('navigator', { mediaSession: session })
  vi.stubGlobal(
    'MediaMetadata',
    class {
      constructor(input: MediaMetadataInit) {
        Object.assign(this, input)
      }
    },
  )
  const a = { ...track, id: 'kw:81', providerId: 'kw', bookAlbumId: '11', title: '章节甲' }
  const b = { ...a, bookAlbumId: '22', title: '章节乙' }
  const album = 'kw:book_album_22'
  recordSyncedBookProgress(b, album, 66, 90)
  resolve = () => ({ ...info, trackId: 'kw:81@11' })
  await player.play(a, [a, b])
  let finish!: (value: PlayInfo) => void
  resolve = () =>
    new Promise<PlayInfo>((done) => {
      finish = done
    })
  const pending = player.next()
  await vi.waitFor(() => expect(finish).toBeTypeOf('function'))
  expect(session.metadata).toMatchObject({ title: a.title })
  actions.get('seekto')!({ action: 'seekto', seekTime: 7 })
  if (manual) player.seek(16)
  finish({ ...info, trackId: 'kw:81@22', url: 'https://media.example.org/b.ogg' })
  await pending
  expect(currentAudio!.currentTime).toBe(manual ? 16 : 66)
  expect(readSyncedBookProgress(b.id, album)).toBe(manual ? 16 : 66)
})
