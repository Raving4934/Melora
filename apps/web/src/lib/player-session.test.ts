import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  createPlayerSessionPersistence,
  listenSessionEdits,
  PLAYER_SESSION_KEYS as keys,
  PLAYER_SESSION_MAX_BYTES,
  PLAYER_SESSION_PROGRESS_INTERVAL,
  PLAYER_SESSION_QUEUE_LIMIT,
  readPlayerSession,
  sanitizeSessionTrack,
  type PlayerSession,
} from './player-session'
import { setPreference } from './preferences'
import { trackKey } from './track-key'

const track = {
  id: 'demo:one',
  providerId: 'demo',
  title: '歌曲',
  artist: '歌手',
  album: '专辑',
  duration: 90,
  coverUrl: '/covers/coast.svg',
  qualities: ['standard', 'flac'],
  canDownload: true,
}
let state: PlayerSession
let persistence: ReturnType<typeof createPlayerSessionPersistence>
function change(patch: Partial<PlayerSession>) {
  const previous = state
  state = { ...state, ...patch }
  persistence.sync(state, previous)
}
function seed(queue: unknown, playback: unknown) {
  localStorage.setItem(keys.queue, JSON.stringify(queue))
  localStorage.setItem(keys.playback, JSON.stringify(playback))
}
beforeEach(() => {
  localStorage.clear()
  state = readPlayerSession()
  persistence = createPlayerSessionPersistence(() => state)
})
afterEach(() => {
  persistence.dispose()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
  vi.useRealTimers()
  localStorage.clear()
})

describe('设备会话字段白名单', () => {
  it('恢复队列时保留真实目录档位，旧记录不会从音源能力反推徽标', () => {
    const old = { ...track, qualities: ['master'] }
    expect(sanitizeSessionTrack(old)?.catalogQualities).toBeUndefined()
    expect(
      sanitizeSessionTrack({ ...old, catalogQualities: ['flac', 'flac', 'opus192k', null, {}, 'SECRET'] }),
    ).toMatchObject({
      catalogQualities: ['flac', 'opus192k'],
      qualities: ['master'],
    })
  })
  it('只留下 Track 白名单，不把解析 URL/凭据/PlayInfo 或运行时状态写入任何 key', () => {
    const tainted = {
      ...track,
      url: 'https://media.example.org/song.mp3?token=SECRET',
      token: 'SECRET',
      playInfo: { url: 'SECRET' },
      error: 'SECRET',
      resolvedTrack: { title: 'SECRET' },
      qualities: ['standard', 'flac', 'SECRET', 'flac'],
    }
    change({ track: tainted, queue: [tainted], position: 18, historyRecorded: true })
    const persisted = Object.values(keys)
      .map((key) => localStorage.getItem(key))
      .join('')
    expect(persisted).not.toMatch(/SECRET|playInfo|resolvedTrack|error|https:\/\/media/)
    expect(readPlayerSession()).toMatchObject({ track, queue: [track], position: 18, historyRecorded: true })
    expect(Object.keys(JSON.parse(localStorage.getItem(keys.queue)!).track).sort()).toEqual(
      Object.keys(track).sort(),
    )
  })
  it.each([
    undefined,
    null,
    [],
    'track',
    {},
    { ...track, id: undefined },
    { ...track, id: 'undefined' },
    { ...track, id: 'https://example.org/?token=SECRET' },
    { ...track, providerId: 'null' },
    { ...track, title: 'x'.repeat(513) },
    { ...track, album: '\u0000SECRET' },
  ])('拒绝非法 Track %j', (value) => {
    expect(sanitizeSessionTrack(value)).toBeNull()
  })
  it.each([
    'javascript:alert(1)',
    'data:image/svg+xml,SECRET',
    'blob:https://example.org/SECRET',
    '//example.org/a.jpg',
    '/api/v1/media.png',
    '/covers/../api/a.svg',
    '/covers/%2e%2e/a.svg',
    'https://user:SECRET@example.org/a.jpg',
    'https://img.example.org/a.jpg?token=SECRET',
    'https://img.example.org/a.jpg?X-Amz-Signature=SECRET',
    'https://img.example.org/a.jpg#SECRET',
    'https://img.example.org/signature/SECRET/a.jpg',
    'https://img.example.org/a.mp3',
    'https://img.example.org/' + 'x'.repeat(1024) + '.jpg',
    'https://localhost/a.jpg',
    'https://foo.local/a.jpg',
    'https://127.1/a.jpg',
    'https://2130706433/a.jpg',
    'https://192.168.1.1/a.jpg',
    'https://10.0.0.1/a.jpg',
    'https://100.64.0.1/a.jpg',
    'https://169.254.169.254/a.jpg',
    'https://[::1]/a.jpg',
    'https://[::ffff:127.0.0.1]/a.jpg',
    'https://example.org:1234/a.jpg',
    'https:\\evil.example.org\\a.jpg',
  ])('封面不安全或含签名时丢弃 %s', (coverUrl) => {
    expect(sanitizeSessionTrack({ ...track, coverUrl })?.coverUrl).toBe('')
    change({ track: { ...track, coverUrl }, queue: [{ ...track, coverUrl }] })
    expect(localStorage.getItem(keys.queue)).not.toContain('SECRET')
  })
  it.each(['/covers/coast.svg', 'https://img.example.org/album/a.jpg', 'http://img.example.org/a.webp'])(
    '保留安全封面 %s',
    (coverUrl) => {
      expect(sanitizeSessionTrack({ ...track, coverUrl })?.coverUrl).toBe(coverUrl)
    },
  )
})

describe('有界缓存、旧数据和偏好校验', () => {
  it('没有已保存音量时默认 100%，保留旧会话的 70% 音量', () => {
    expect(state).toMatchObject({ volume: 1, muted: false, volumeBeforeMute: 1 })
    seed(null, { version: 1, volume: 0.7 })
    expect(readPlayerSession()).toMatchObject({ volume: 0.7, muted: false, volumeBeforeMute: 0.7 })
  })

  it('旧缓存未保存静音前音量时，沿用其有效音量或默认值', () => {
    seed(null, { version: 1, volume: 0.3, muted: true })
    expect(readPlayerSession()).toMatchObject({ volume: 0, muted: true, volumeBeforeMute: 0.3 })
    seed(null, { version: 1, volume: 0 })
    expect(readPlayerSession()).toMatchObject({ volume: 0, muted: true, volumeBeforeMute: 1 })
  })

  it('听书仅保存连续章节窗口，并区分窗口尾与真正末章', () => {
    const tracks = Array.from({ length: 320 }, (_, i) => ({
      ...track,
      id: `kw:${i + 1}`,
      providerId: 'kw',
      bookAlbumId: '7',
    }))
    change({
      track: tracks[61],
      queue: tracks,
      collectionId: 'kw:book_album_7',
      trackIds: tracks.map(trackKey),
      bookQueue: 'full',
    })
    expect(readPlayerSession()).toMatchObject({
      track: tracks[61],
      queue: tracks.slice(11, 211),
      bookQueue: 'window',
    })
    change({ track: tracks[319] })
    expect(readPlayerSession()).toMatchObject({
      track: tracks[319],
      queue: tracks.slice(-PLAYER_SESSION_QUEUE_LIMIT),
      bookQueue: 'full',
    })
  })

  it('合法的极低静音前音量也原样保存，不擅自回到默认音量', () => {
    change({ volume: 0, muted: true, volumeBeforeMute: 0.001 })
    expect(readPlayerSession()).toMatchObject({ volume: 0, muted: true, volumeBeforeMute: 0.001 })
  })

  it('持久队列去重、限 200 首且不遗漏超出截断点的当前曲目，不截断内存队列', () => {
    const queue = Array.from({ length: 350 }, (_, i) => ({ ...track, id: `demo:${i}` }))
    change({ queue, track: queue[349] })
    const restored = readPlayerSession()
    expect(state.queue).toHaveLength(350)
    expect(restored.queue).toHaveLength(PLAYER_SESSION_QUEUE_LIMIT)
    expect(restored.queue.at(-1)?.id).toBe('demo:349')
    expect(restored.track?.id).toBe('demo:349')
    expect(restored.queue[0]?.id).toBe('demo:0')
    expect(restored.queue.at(-2)?.id).toBe('demo:348')
    change({ queue: [track, track], track })
    expect(readPlayerSession().queue).toEqual([track])
  })
  it.each([false, true])('最长合法元数据仍限制磁盘字节预算，同时保留当前曲目，含待同步标识 %s', (pending) => {
    const queue = Array.from({ length: 200 }, (_, i) => ({
      ...track,
      id: `demo:${i}`,
      title: '长'.repeat(512),
      artist: '长'.repeat(512),
      album: '长'.repeat(512),
      coverUrl: `https://img.example.org/${'x'.repeat(980)}.jpg`,
    }))
    const upload = { key: 'a'.repeat(32), bases: ['b'.repeat(32), 'c'.repeat(32)] }
    if (pending) listenSessionEdits(() => upload)
    try {
      change({ queue, track: queue[150], collectionId: 'large', trackIds: queue.map((item) => item.id) })
    } finally {
      listenSessionEdits()
    }
    expect(localStorage.getItem(keys.queue)!.length * 2).toBeLessThanOrEqual(PLAYER_SESSION_MAX_BYTES)
    const saved = readPlayerSession()
    expect(saved.queueUpload).toEqual(pending ? upload : undefined)
    expect(saved.track?.id).toBe('demo:150')
    const i = saved.queue.findIndex((item) => item.id === saved.track?.id)
    expect(saved.queue.slice(i - 1, i + 2).map((item) => item.id)).toEqual([
      'demo:149',
      'demo:150',
      'demo:151',
    ])
    expect(saved.trackIds).toEqual(saved.queue.map((item) => item.id))
  })
  it.each(['undefined', '{broken', 'null', '[]', '"text"', '{"version":0}', '{"version":99}'])(
    '非法/未知版本缓存安全回默认 %s',
    (raw) => {
      localStorage.setItem(keys.queue, raw)
      localStorage.setItem(keys.playback, raw)
      expect(readPlayerSession()).toEqual(state)
    },
  )
  it('读取前限制原始缓存尺寸，拒绝超大文档', () => {
    localStorage.setItem(keys.queue, ' '.repeat(PLAYER_SESSION_MAX_BYTES))
    localStorage.setItem(keys.playback, ' '.repeat(4096))
    expect(readPlayerSession()).toEqual(state)
    expect(localStorage.getItem(keys.queue)).toBeNull()
  })
  it('不信任旧缓存中的运行态/元数据额外字段和非有限偏好', () => {
    seed(
      { version: 1, track: { ...track, token: 'SECRET' }, queue: [null, {}, track] },
      {
        version: 1,
        trackId: track.id,
        volume: '0.1',
        muted: 'true',
        playbackRate: 9,
        position: -1,
        duration: 1e100,
        volumeBeforeMute: 0,
        mode: 'evil',
        quality: 'evil',
        playing: true,
        loading: true,
        error: 'SECRET',
        historyRecorded: 'true',
      },
    )
    expect(readPlayerSession()).toEqual({ ...state, track, queue: [track], duration: 90 })
  })
  it('拆分缓存曲目不一致时不把上首进度和历史标志应用给下首，偏好仍可恢复', () => {
    seed(
      { version: 1, track, queue: [track] },
      {
        version: 1,
        trackId: 'demo:other',
        position: 30,
        duration: 180,
        historyRecorded: true,
        volume: 0.3,
        playbackRate: 1.5,
      },
    )
    expect(readPlayerSession()).toMatchObject({
      track,
      position: 0,
      duration: 90,
      historyRecorded: false,
      volume: 0.3,
      playbackRate: 1.5,
    })
  })
  it('同号歌曲与不同专辑的章节各自恢复，断点只属于保存的章节', () => {
    const song = { ...track, id: 'kw:81', providerId: 'kw' }
    const episode = { ...song, bookAlbumId: '99' }
    const other = { ...song, bookAlbumId: '100' }
    const queue = [song, episode, other]
    change({
      track: episode,
      queue,
      collectionId: 'local:mixed',
      trackIds: ['kw:81', 'kw:81@99', 'kw:81@100'],
      nextTrackIds: ['kw:81@100'],
      duration: 90,
      position: 38,
      historyRecorded: true,
      historyGeneration: 4,
    })
    expect(readPlayerSession()).toMatchObject({
      track: episode,
      queue,
      trackIds: ['kw:81', 'kw:81@99', 'kw:81@100'],
      nextTrackIds: ['kw:81@100'],
      historyRecorded: true,
      historyGeneration: 4,
      position: 38,
    })
    const progress = JSON.parse(localStorage.getItem(keys.playback)!)
    expect(progress.trackId).toBe('kw:81@99')
    seed({ version: 1, track: song, queue }, progress)
    expect(readPlayerSession()).toMatchObject({
      queue,
      track: song,
      position: 0,
      historyRecorded: false,
    })
  })

  it('仅有一条对应章节时恢复旧版裸编号的队列成员和断点', () => {
    const episode = { ...track, id: 'kw:81', providerId: 'kw', bookAlbumId: '99' }
    const next = { ...episode, id: 'kw:82' }
    seed(
      {
        version: 1,
        track: episode,
        queue: [episode, next],
        collectionId: 'kw:book_album_99',
        trackIds: [episode.id, next.id],
        nextTrackIds: [next.id],
      },
      { version: 1, trackId: episode.id, position: 37, duration: 90, historyRecorded: true },
    )
    expect(readPlayerSession()).toMatchObject({
      track: episode,
      queue: [episode, next],
      collectionId: 'kw:book_album_99',
      bookQueue: 'window',
      trackIds: ['kw:81@99', 'kw:82@99'],
      nextTrackIds: ['kw:82@99'],
      position: 37,
      historyRecorded: true,
    })
  })

  it('旧版混合队列中裸编号保留为歌曲，章节不沿用模糊的断点', () => {
    const song = { ...track, id: 'kw:81', providerId: 'kw' }
    const episode = { ...song, bookAlbumId: '99' }
    seed(
      { version: 1, track: episode, queue: [episode, song], nextTrackIds: [song.id] },
      { version: 1, trackId: song.id, position: 37, duration: 90, historyRecorded: true },
    )
    expect(readPlayerSession()).toMatchObject({
      track: episode,
      queue: [episode, song],
      nextTrackIds: ['kw:81'],
      position: 0,
      historyRecorded: false,
    })
  })

  it('关闭记住进度后恢复时忽略旧位置，仅保存当前曲目和其它播放偏好', () => {
    change({ track, queue: [track], duration: 90, position: 37 })
    expect(readPlayerSession().position).toBe(37)
    setPreference('rememberProgress', false)
    try {
      expect(readPlayerSession()).toMatchObject({ track, position: 0, duration: 90 })
      change({ position: 42, volume: 0.4 })
      expect(state.position).toBe(42)
      expect(readPlayerSession()).toMatchObject({ track, position: 0, volume: 0.4 })
    } finally {
      setPreference('rememberProgress', true)
    }
    expect(readPlayerSession().position).toBe(0)
  })
  it('旧缓存进度越界归零、静音和静音前音量独立恢复', () => {
    seed(
      { version: 1, track, queue: [track] },
      {
        version: 1,
        trackId: track.id,
        position: 100,
        duration: 90,
        muted: true,
        volume: 0.4,
        volumeBeforeMute: 0.4,
        playbackRate: 1.25,
        quality: 'flac',
        mode: 'single',
      },
    )
    expect(readPlayerSession()).toMatchObject({
      position: 0,
      muted: true,
      volume: 0,
      volumeBeforeMute: 0.4,
      playbackRate: 1.25,
      quality: 'flac',
      mode: 'single',
    })
  })
})

describe('存储安全边界和进度写入预算', () => {
  it('window 不存在时安全返回默认值', () => {
    vi.stubGlobal('window', undefined)
    expect(readPlayerSession()).toEqual(state)
    expect(() => change({ track, queue: [track] })).not.toThrow()
  })
  it('localStorage getter 抛错时读取、写入、清理都不崩', () => {
    vi.spyOn(window, 'localStorage', 'get').mockImplementation(() => {
      throw new DOMException('denied', 'SecurityError')
    })
    expect(readPlayerSession()).toEqual(state)
    expect(() => change({ track, queue: [track] })).not.toThrow()
    expect(() => persistence.clear()).not.toThrow()
  })
  it.each(['getItem', 'setItem', 'removeItem'] as const)('%s 抛 undefined 不影响内存播放或清理', (method) => {
    vi.spyOn(Storage.prototype, method).mockImplementation(() => {
      throw undefined
    })
    expect(() => readPlayerSession()).not.toThrow()
    expect(() => change({ track, queue: [track], position: 12 })).not.toThrow()
    expect(state.track).toEqual(track)
    expect(() => persistence.clear()).not.toThrow()
  })
  it('高频进度只写小快照；队列不变时零次重写队列，设置立即保存', () => {
    vi.useFakeTimers()
    change({ track, queue: [track] })
    const write = vi.spyOn(Storage.prototype, 'setItem')
    for (let i = 1; i <= 120; i++) change({ position: i / 4 })
    expect(write).not.toHaveBeenCalled()
    vi.advanceTimersByTime(PLAYER_SESSION_PROGRESS_INTERVAL)
    expect(write).toHaveBeenCalledTimes(1)
    expect(write.mock.calls[0][0]).toBe(keys.playback)
    expect(readPlayerSession().position).toBe(30)
    change({ volume: 0.2, playbackRate: 1.5 })
    expect(readPlayerSession()).toMatchObject({ volume: 0.2, playbackRate: 1.5 })
    expect(write.mock.calls.every(([key]) => key === keys.playback)).toBe(true)
  })
  it('pagehide/hidden 补写最后进度；清理取消定时器防止缓存复活', () => {
    vi.useFakeTimers()
    change({ track, queue: [track], position: 12 })
    change({ position: 15 })
    window.dispatchEvent(new Event('pagehide'))
    expect(readPlayerSession().position).toBe(15)
    change({ position: 18 })
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('hidden')
    document.dispatchEvent(new Event('visibilitychange'))
    expect(readPlayerSession().position).toBe(18)
    change({ position: 22 })
    persistence.clear()
    vi.runAllTimers()
    window.dispatchEvent(new Event('pagehide'))
    expect(Object.values(keys).map((key) => localStorage.getItem(key))).toEqual([null, null])
  })
  it('普通路由 popstate 不清理、不重建队列', () => {
    change({ track, queue: [track], position: 12 })
    window.dispatchEvent(new PopStateEvent('popstate'))
    expect(readPlayerSession()).toMatchObject({ track, queue: [track], position: 12 })
  })
  it('短暂 quota 异常后仍可补写，不丢内存状态', () => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementationOnce(() => {
      throw new DOMException('full', 'QuotaExceededError')
    })
    const sync = vi.fn()
    listenSessionEdits(sync)
    try {
      change({ track, queue: [track], position: 21 })
      expect(readPlayerSession().queue).toEqual([])
      persistence.flush()
      expect(readPlayerSession()).toMatchObject({ track, queue: [track], position: 21 })
      expect(sync).toHaveBeenCalledExactlyOnceWith(
        expect.objectContaining({ position: 21 }),
        expect.objectContaining({ track, queue: [track] }),
      )
    } finally {
      listenSessionEdits()
    }
  })
})

it.each(['queue', 'playback'] as const)(
  '切歌时本机 %s 无法保存，保留前一整组断点，空间恢复后只重试本机',
  (key) => {
    change({ track, queue: [track], position: 77, duration: track.duration })
    const original = Storage.prototype.setItem
    const spy = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(function (this: Storage, k, v) {
      if (k === keys[key]) throw new DOMException('full', 'QuotaExceededError')
      original.call(this, k, v)
    })
    const sync = vi.fn()
    listenSessionEdits(sync)
    try {
      const next = { ...track, id: 'demo:two' }
      change({ track: next, queue: [next], position: 42 })
      change({ volume: 0.6 })
      persistence.flush()
      expect(readPlayerSession()).toMatchObject({ track, queue: [track], position: 77 })
      spy.mockRestore()
      persistence.flush()
      expect(readPlayerSession()).toMatchObject({ track: next, queue: [next], position: 42, volume: 0.6 })
      expect(sync).toHaveBeenCalledTimes(1)
    } finally {
      listenSessionEdits()
    }
  },
)
