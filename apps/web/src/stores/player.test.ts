import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { availableQualities, MediaPolicyError, player, usePlayer, validatePlayInfo } from './player'
import type { PlayInfo, Provider, Track } from '../lib/types'
import { queryClient } from '../lib/api'
import { useUI } from './ui'
import { PLAYER_SESSION_KEYS, readPlayerSession } from '../lib/player-session'
import { activateDataIdentity } from '../lib/data-identity'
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
let resolve: (url: URL, init?: RequestInit) => PlayInfo | Response | Promise<PlayInfo | Response>
const requests: { url: URL; init?: RequestInit }[] = []
function json(data: unknown, status = 200) {
  return new Response(JSON.stringify(data), { status, headers: { 'Content-Type': 'application/json' } })
}
function playedRequests() {
  return requests.filter(({ url }) => /\/(play|play-info)$/.test(url.pathname))
}
beforeEach(() => {
  player.stop()
  localStorage.clear()
  // 模块内代际缓存跨用例存在；先切到临时代际再切回，确保重导入测试能读取持久化 marker。
  activateDataIdentity({ generation: 'b'.repeat(32), resetLegacy: true })
  activateDataIdentity({ generation: 'a'.repeat(32), resetLegacy: true })
  authorizePlayOutcomeDelivery('a'.repeat(32))
  settings = { defaultQuality: 'standard', autoSwitchSource: true }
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
      if (url.pathname.endsWith('/settings')) return json(settings)
      if (url.pathname.endsWith('/play'))
        return json({ error: { code: 'wrong_route', message: '播放器只允许使用 play-info' } }, 404)
      if (url.pathname.endsWith('/play-info')) {
        const result = await resolve(url, init)
        return result instanceof Response ? result : json(result)
      }
      return json(url.pathname.endsWith('/history') && init?.method === 'POST' ? { ok: true } : [])
    }),
  )
})
afterEach(() => {
  player.stop()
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
        queue: [liveTrack],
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
  it('只列出已声明/已返回的音质，不凭平台名伪造FLAC', async () => {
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
      volume: 0.7,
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
    expect(fresh.usePlayer.getState()).toMatchObject({ track: null, queue: [], playing: false, volume: 0.7 })
    await expect(fresh.player.play(track)).resolves.toBeUndefined()
    expect(fresh.usePlayer.getState().playing).toBe(true)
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
      volume: 0.7,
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
  player.historyCleared()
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
