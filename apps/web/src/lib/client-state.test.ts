import { afterEach, expect, it, vi } from 'vitest'
import { startClientState } from './client-state'
import { api } from './api'
import { applyPreferences, getPreferences, setPreference } from './preferences'
import { setLyricFont, getLyricFontPreference } from './lyric-font'
import {
  createPlayerSessionPersistence,
  PLAYER_SESSION_PROGRESS_INTERVAL,
  queueSnapshot,
  sharedPlayback,
  readPlayerSession,
} from './player-session'
import { activateDataIdentity } from './data-identity'
vi.mock('./api', () => ({ api: vi.fn() }))
vi.mock('../stores/ui', () => ({ notify: vi.fn() }))
const generation = 'a'.repeat(32)
const track = {
  id: 'wy:1',
  providerId: 'wy',
  title: '测试',
  artist: '歌手',
  album: '专辑',
  duration: 128,
  coverUrl: '/covers/test.svg',
  qualities: ['standard'],
  canDownload: true,
}
let stop: (() => void) | undefined
const mock = vi.mocked(api)
const initialPreferences = getPreferences()
const patches = () =>
  mock.mock.calls
    .filter(([, opts]) => opts?.method === 'PATCH')
    .map(([, opts]) => JSON.parse(String(opts!.body)))
afterEach(() => {
  stop?.()
  localStorage.clear()
  applyPreferences(initialPreferences)
  setLyricFont('standard')
  mock.mockReset()
})
it('进库恢复共享偏好和队列，设备偏好保留在当前浏览器', async () => {
  activateDataIdentity({ generation, resetLegacy: true })
  const local = {
    theme: 'light',
    playerTheme: 'auto',
    coverStyle: 'circle',
    badge: 'split',
    autoPlay: false,
    lyricsCentered: true,
    lyricsBold: false,
    lyricsBlur: true,
    showCovers: false,
  } as const
  applyPreferences(local)
  setLyricFont('small')
  const state = { ...readPlayerSession(), track, queue: [track], position: 17, duration: 128, volume: 0.05 }
  mock.mockResolvedValueOnce({
    preferences: {
      theme: 'dark',
      playerTheme: 'dark',
      coverStyle: 'vinyl',
      badge: 'compact',
      autoPlay: true,
      lyricsCentered: false,
      lyricsBold: true,
      lyricsBlur: false,
      showCovers: true,
      lyricFont: 'large',
      preferMaster: true,
      sourceAliases: true,
    },
    queue: queueSnapshot(state),
    queueKey: 'c'.repeat(32),
    playback: sharedPlayback(state),
  })
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(true))
  expect(readPlayerSession()).toMatchObject({ queue: [track], position: 17, volume: 1 })
  expect(getPreferences()).toMatchObject({
    ...local,
    preferMaster: true,
    sourceAliases: true,
  })
  expect(getLyricFontPreference().size).toBe('small')
  expect(patches()).toHaveLength(0)
  setPreference('theme', 'dark')
  setPreference('playerTheme', 'light')
  setPreference('coverStyle', 'vinyl')
  setPreference('badge', 'compact')
  setPreference('autoPlay', true)
  setPreference('lyricsCentered', false)
  setPreference('lyricsBold', true)
  setPreference('lyricsBlur', false)
  setPreference('showCovers', true)
  setLyricFont('extra-large')
  expect(patches()).toHaveLength(0)
  expect(JSON.parse(localStorage.getItem('melora:preferences:v1')!)).toMatchObject({
    theme: 'dark',
    playerTheme: 'light',
    autoPlay: true,
  })
  expect(getLyricFontPreference()).toEqual({ size: 'extra-large', persisted: true })
  setPreference('sourceAliases', false)
  await vi.waitFor(() => expect(patches()).toEqual([{ generation, preferences: { sourceAliases: false } }]))
  const next = { ...state, position: 21 }
  const storage = createPlayerSessionPersistence(() => next)
  storage.sync(next, state)
  storage.flush()
  await vi.waitFor(() => expect(patches()).toHaveLength(2))
  expect(patches()[1]).toMatchObject({ queueKey: 'c'.repeat(32), playback: { position: 21 } })
  expect(patches()[1].queue).toBeUndefined()
  expect(patches()[1].playback.volume).toBeUndefined()
  storage.dispose()
})

it('旧服务只有设备字段或无效偏好时，仅迁移本机共享偏好', async () => {
  activateDataIdentity({ generation, resetLegacy: true })
  applyPreferences({ startup: '/library', theme: 'light', autoPlay: false, simulateWordLyrics: true })
  setLyricFont('small')
  mock.mockResolvedValue(undefined).mockResolvedValueOnce({
    preferences: {
      theme: 'dark',
      autoPlay: true,
      lyricFont: 'large',
      startup: '//invalid',
      wordLyrics: 'false',
    },
  })
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
  expect(patches()).toEqual([
    {
      generation,
      seed: true,
      preferences: {
        startup: '/library',
        lyricsLift: true,
        wordLyrics: true,
        localLyricMode: 'words',
        simulateWordLyrics: true,
        preferMaster: false,
        sourceAliases: false,
        rememberProgress: true,
        clearPlayed: false,
      },
    },
  ])
  expect(getPreferences()).toMatchObject({ startup: '/library', theme: 'light', autoPlay: false })
  expect(getLyricFontPreference().size).toBe('small')
})

it('连续调整本机音量保留立即保存，进度只按原节奏同步', async () => {
  activateDataIdentity({ generation, resetLegacy: true })
  let state = { ...readPlayerSession(), track, queue: [track], position: 17, duration: 128 }
  mock.mockResolvedValue(undefined).mockResolvedValueOnce({
    preferences: { rememberProgress: true },
    queue: queueSnapshot(state),
    queueKey: 'c'.repeat(32),
    playback: sharedPlayback(state),
  })
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(true))
  vi.useFakeTimers()
  const storage = createPlayerSessionPersistence(() => state)
  const change = (patch: Partial<typeof state>) => {
    const previous = state
    state = { ...state, ...patch }
    storage.sync(state, previous)
  }
  try {
    for (let step = 1; step <= 20; step++) {
      change({ position: 17 + step * 0.1 })
      change({ volume: step / 100 })
      await vi.advanceTimersByTimeAsync(50)
    }
    expect(readPlayerSession()).toMatchObject({ position: 19, volume: 0.2 })
    expect(patches()).toHaveLength(0)
    await vi.advanceTimersByTimeAsync(PLAYER_SESSION_PROGRESS_INTERVAL)
    expect(patches()).toHaveLength(1)
    expect(patches()[0]).toEqual({
      generation,
      queueKey: 'c'.repeat(32),
      playback: sharedPlayback(state),
    })
  } finally {
    storage.dispose()
    vi.useRealTimers()
  }
})
it('恢复已保存的模拟逐字歌词偏好，关闭时同步布尔值', async () => {
  activateDataIdentity({ generation, resetLegacy: true })
  mock.mockResolvedValueOnce({ preferences: { simulateWordLyrics: true } })
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
  expect(getPreferences().simulateWordLyrics).toBe(true)
  expect(patches()).toHaveLength(0)
  setPreference('simulateWordLyrics', false)
  await vi.waitFor(() =>
    expect(patches()).toEqual([{ generation, preferences: { simulateWordLyrics: false } }]),
  )
})
it('已有本机队列只在空服务器首次合并，换歌后使用新版本号，不上传媒体地址', async () => {
  const original = readPlayerSession()
  const current = { ...original, track: { ...track, url: 'secret' }, queue: [track] }
  const storage = createPlayerSessionPersistence(() => current)
  storage.sync(current, original)
  mock.mockResolvedValue(undefined).mockResolvedValueOnce({ preferences: {} })
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
  expect(patches()[0]).toMatchObject({ generation, seed: true, queue: { queue: [track] } })
  expect(JSON.stringify(patches())).not.toContain('secret')
  const before = { ...current }
  current.queue = [track, { ...track, id: 'wy:2' }]
  storage.sync(current, before)
  await vi.waitFor(() => expect(patches()).toHaveLength(2))
  expect(patches()[1].queueKey).not.toBe(patches()[0].queueKey)
  expect(patches()[1].queue.queue).toHaveLength(2)
  storage.dispose()
})
it.each([true, false])('刷新优先保留本机断点，只有相同队列才继续共享进度（相同=%s）', async (same) => {
  activateDataIdentity({ generation, resetLegacy: true })
  const original = readPlayerSession()
  let local = { ...original, track, queue: [track], position: 44, duration: 128 }
  const storage = createPlayerSessionPersistence(() => local)
  storage.sync(local, original)
  const remote = { ...local, position: 12, queue: same ? [track] : [track, { ...track, id: 'wy:other' }] }
  mock.mockResolvedValueOnce({
    preferences: { sourceAliases: true },
    queue: queueSnapshot(remote),
    queueKey: 'd'.repeat(32),
    playback: sharedPlayback(remote),
  })
  const ready = vi.fn()
  stop = startClientState(generation, ready, true)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
  expect(getPreferences().sourceAliases).toBe(true)
  expect(readPlayerSession()).toMatchObject({ track, queue: [track], position: 44 })
  const before = local
  local = { ...local, position: 46 }
  storage.sync(local, before)
  storage.flush()
  expect(patches()).toHaveLength(same ? 1 : 0)
  if (same) expect(patches()[0]).toMatchObject({ queueKey: 'd'.repeat(32), playback: { position: 46 } })
  storage.dispose()
})

it('旧库迟到的响应不能回填新库', async () => {
  let resolve!: (value: unknown) => void
  mock.mockImplementationOnce(() => new Promise((done) => (resolve = done)))
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  activateDataIdentity({ generation: 'b'.repeat(32), resetLegacy: true })
  resolve({ preferences: { sourceAliases: true } })
  await Promise.resolve()
  expect(ready).not.toHaveBeenCalled()
  expect(getPreferences().sourceAliases).toBe(false)
})

it('共享偏好上传失败后重开保留本机修改，并补传给原资料库', async () => {
  activateDataIdentity({ generation, resetLegacy: true })
  const stale = { preferences: { simulateWordLyrics: false, preferMaster: true } }
  mock.mockResolvedValueOnce(stale).mockRejectedValueOnce(new TypeError('offline'))
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
  setPreference('simulateWordLyrics', true)
  await vi.waitFor(() =>
    expect(patches()).toEqual([{ generation, preferences: { simulateWordLyrics: true } }]),
  )
  stop()
  mock.mockReset()
  ready.mockReset()
  mock.mockResolvedValueOnce(stale).mockResolvedValueOnce(undefined)
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
  expect(getPreferences()).toMatchObject({ simulateWordLyrics: true, preferMaster: true })
  expect(patches()).toEqual([{ generation, preferences: { simulateWordLyrics: true } }])

  stop()
  mock.mockReset()
  ready.mockReset()
  mock.mockResolvedValueOnce({ preferences: { simulateWordLyrics: false, preferMaster: false } })
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
  expect(getPreferences()).toMatchObject({ simulateWordLyrics: false, preferMaster: false })
  expect(patches()).toEqual([])
})

it('旧偏好写入的回执不会清空排队中的新设置', async () => {
  activateDataIdentity({ generation, resetLegacy: true })
  const stale = { preferences: { simulateWordLyrics: true, preferMaster: false } }
  let finishFirst!: () => void
  let finishSecond!: () => void
  mock
    .mockResolvedValueOnce(stale)
    .mockImplementationOnce(() => new Promise<void>((done) => (finishFirst = done)))
    .mockImplementationOnce(() => new Promise<void>((done) => (finishSecond = done)))
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
  setPreference('simulateWordLyrics', false)
  setPreference('preferMaster', true)
  finishFirst()
  await vi.waitFor(() => expect(patches()).toHaveLength(2))
  expect(patches()[1]).toMatchObject({ preferences: { simulateWordLyrics: false, preferMaster: true } })
  stop()

  mock.mockReset()
  mock.mockResolvedValueOnce(stale).mockResolvedValueOnce(undefined)
  stop = startClientState(generation, vi.fn())
  finishSecond()
  await vi.waitFor(() => {
    expect(getPreferences()).toMatchObject({ simulateWordLyrics: false, preferMaster: true })
    expect(patches()).toEqual([
      { generation, preferences: { simulateWordLyrics: false, preferMaster: true } },
    ])
  })
})

it('旧库未回复的偏好修改不会补传到新库', async () => {
  activateDataIdentity({ generation, resetLegacy: true })
  let finish!: () => void
  mock
    .mockResolvedValueOnce({ preferences: { simulateWordLyrics: false } })
    .mockImplementationOnce(() => new Promise<void>((done) => (finish = done)))
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalled())
  setPreference('simulateWordLyrics', true)
  const next = 'b'.repeat(32)
  activateDataIdentity({ generation: next, resetLegacy: true })
  stop()
  ready.mockReset()
  mock.mockReset().mockResolvedValueOnce({ preferences: { simulateWordLyrics: false } })
  stop = startClientState(next, ready)
  finish()
  await vi.waitFor(() => expect(ready).toHaveBeenCalled())
  expect(getPreferences().simulateWordLyrics).toBe(false)
  expect(patches()).toEqual([])
})

it.each([
  { same: true, moved: true },
  { same: true, moved: false },
  { same: false, moved: true },
])('冷启动读取失败，重连仅给同队列补传新断点（相同=$same，本地进度变化=$moved）', async ({ same, moved }) => {
  activateDataIdentity({ generation, resetLegacy: true })
  const original = readPlayerSession()
  let local = { ...original, track, queue: [track], position: 32, duration: track.duration }
  const storage = createPlayerSessionPersistence(() => local)
  storage.sync(local, original)
  const remote = {
    ...local,
    queue: same ? [track] : [track, { ...track, id: 'wy:different' }],
    position: 55,
  }
  const originalQueueKey = 'd'.repeat(32)
  mock
    .mockRejectedValueOnce(new TypeError('offline'))
    .mockResolvedValueOnce({
      preferences: { rememberProgress: true },
      queue: queueSnapshot(remote),
      playback: sharedPlayback(remote),
      queueKey: originalQueueKey,
    })
    .mockResolvedValueOnce(undefined)
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  try {
    await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
    const before = local
    local = moved ? { ...local, position: 37 } : { ...local, playbackRate: 1.25 }
    storage.sync(local, before)
    storage.flush()
    expect(patches()).toEqual([])
    window.dispatchEvent(new Event('online'))
    await vi.waitFor(() => expect(mock.mock.calls.filter(([, opts]) => !opts?.method)).toHaveLength(2))
    if (same && moved)
      await vi.waitFor(() =>
        expect(patches()).toEqual([
          { generation, queueKey: originalQueueKey, playback: sharedPlayback(local) },
        ]),
      )
    else {
      await Promise.resolve()
      expect(patches()).toEqual([])
    }
    expect(ready).toHaveBeenCalledOnce()
    expect(readPlayerSession()).toMatchObject({ position: moved ? 37 : 32, queue: [track] })
  } finally {
    storage.dispose()
  }
})

it('本地歌词来源跨浏览器同步，只提交模式', async () => {
  activateDataIdentity({ generation, resetLegacy: true })
  mock.mockResolvedValueOnce({ preferences: { localLyricMode: 'auto' } })
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
  expect(getPreferences().localLyricMode).toBe('auto')
  setPreference('localLyricMode', 'file')
  await vi.waitFor(() => expect(patches()).toEqual([{ generation, preferences: { localLyricMode: 'file' } }]))
})

it.each(['queue', 'playback'])('本机 %s 写满时保留原有队列和断点配对，不报告已恢复', async (field) => {
  activateDataIdentity({ generation, resetLegacy: true })
  const original = readPlayerSession()
  const local = { ...original, track, queue: [track], position: 7, duration: 128 }
  const other = { ...track, id: 'wy:2' }
  const remote = { ...local, track: other, queue: [other], position: 42 }
  const storage = createPlayerSessionPersistence(() => local)
  storage.sync(local, original)
  storage.dispose()
  const set = Storage.prototype.setItem
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(function (this: Storage, key, value) {
    if (key.startsWith('melora:player-session:v1:' + field))
      throw new DOMException('full', 'QuotaExceededError')
    set.call(this, key, value)
  })
  mock.mockResolvedValueOnce({
    preferences: { preferMaster: false },
    queue: queueSnapshot(remote),
    queueKey: 'c'.repeat(32),
    playback: sharedPlayback(remote),
  })
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
  expect(readPlayerSession()).toMatchObject({ track, position: 7, queue: [track] })
})

it('在途写入失败时处理重连与更新请求，合并最新队列且不重复上报', async () => {
  activateDataIdentity({ generation, resetLegacy: true })
  let reject!: (error: Error) => void
  const initial = { ...readPlayerSession(), track, queue: [track], position: 12, duration: 128 }
  mock
    .mockResolvedValueOnce({
      preferences: { preferMaster: false },
      queue: queueSnapshot(initial),
      queueKey: 'd'.repeat(32),
      playback: sharedPlayback(initial),
    })
    .mockImplementationOnce(
      () =>
        new Promise((_, fail) => {
          reject = fail
        }),
    )
    .mockResolvedValue(undefined)
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalled())
  setPreference('preferMaster', true)
  await vi.waitFor(() => expect(reject).toBeTypeOf('function'))
  const next = { ...track, id: 'wy:2' }
  const state = { ...initial, track: next, queue: [next], position: 21 }
  const storage = createPlayerSessionPersistence(() => state)
  try {
    storage.sync(state, initial)
    window.dispatchEvent(new Event('online'))
    reject(new TypeError('迟到的写入失败'))
    await vi.waitFor(() => expect(patches()).toHaveLength(2))
    expect(patches()[1]).toMatchObject({
      preferences: { preferMaster: true },
      queue: queueSnapshot(state),
      playback: { position: 21 },
    })
  } finally {
    storage.dispose()
  }
})

it('设备保持联网，服务重启后仅补交已编辑的同队列断点，注销停止重试', async () => {
  vi.useFakeTimers()
  activateDataIdentity({ generation, resetLegacy: true })
  const initial = readPlayerSession()
  let state = { ...initial, track, queue: [track], position: 32, duration: 128 }
  const storage = createPlayerSessionPersistence(() => state)
  try {
    storage.sync(state, initial)
    const saved = {
      preferences: { preferMaster: false },
      queue: queueSnapshot(state),
      queueKey: 'd'.repeat(32),
      playback: sharedPlayback({ ...state, position: 55 }),
    }
    mock
      .mockRejectedValueOnce(new Error('服务重启'))
      .mockRejectedValueOnce(new Error('服务未就绪'))
      .mockResolvedValueOnce(saved)
      .mockRejectedValueOnce(new Error('临时离线'))
    const ready = vi.fn()
    stop = startClientState(generation, ready)
    await vi.advanceTimersByTimeAsync(1)
    expect(ready).toHaveBeenCalledWith(false)
    const previous = state
    state = { ...state, position: 76 }
    storage.sync(state, previous)
    storage.flush()
    await vi.advanceTimersByTimeAsync(13000)
    expect(patches()).toEqual([{ generation, queueKey: saved.queueKey, playback: sharedPlayback(state) }])
    expect(mock).toHaveBeenCalledTimes(4)
    stop()
    await vi.advanceTimersByTimeAsync(120000)
    expect(mock).toHaveBeenCalledTimes(4)
  } finally {
    storage.dispose()
    vi.useRealTimers()
  }
})

it.each(['existing', 'empty', 'changed', 'conflict', 'legacy'] as const)(
  '整份队列离线保存后重开，只向已知旧队列提交一次，场景 %s',
  async (scenario) => {
    activateDataIdentity({ generation, resetLegacy: true })
    const previous = readPlayerSession()
    const initial = { ...previous, track, queue: [track], position: 16, duration: 128 }
    const preferences = { rememberProgress: true }
    const base = scenario === 'empty' ? '' : 'c'.repeat(32)
    const saved = {
      preferences,
      ...(base ? { queue: queueSnapshot(initial), queueKey: base, playback: sharedPlayback(initial) } : {}),
    }
    const next = { ...track, id: 'wy:2' }
    const state = { ...initial, track: next, queue: [next], position: 42 }
    const storage = createPlayerSessionPersistence(() => state)
    try {
      mock.mockResolvedValueOnce(saved).mockRejectedValueOnce(new TypeError('offline'))
      const ready = vi.fn()
      stop = startClientState(generation, ready)
      await vi.waitFor(() => expect(ready).toHaveBeenCalled())
      storage.sync(state, initial)
      await vi.waitFor(() => expect(patches()).toHaveLength(1))
      const sent = patches()[0]!
      expect(sent.expectedQueueKey).toBeUndefined()
      expect(sent.queue.queueUpload).toBeUndefined()
      stop()
      mock
        .mockReset()
        .mockResolvedValueOnce(scenario === 'changed' ? { ...saved, queueKey: 'd'.repeat(32) } : saved)
      const rejected = scenario === 'conflict' || scenario === 'legacy'
      if (rejected) {
        mock.mockRejectedValueOnce(
          scenario === 'conflict'
            ? Object.assign(new Error('其他设备已改动'), { status: 409, code: 'queue_changed' })
            : Object.assign(new Error('旧服务不识别版本字段'), { status: 400, code: 'bad_json' }),
        )
      }
      mock.mockResolvedValue(undefined)
      ready.mockReset()
      stop = startClientState(generation, ready, true)
      await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
      window.dispatchEvent(new Event('online'))
      window.dispatchEvent(new Event('pageshow'))
      expect(readPlayerSession()).toMatchObject({ track: next, position: 42 })
      expect(patches()).toEqual(scenario === 'changed' ? [] : [{ ...sent, expectedQueueKey: base }])
      if (scenario === 'changed') return
      if (rejected) {
        setPreference('preferMaster', !getPreferences().preferMaster)
        await vi.waitFor(() => expect(patches()).toHaveLength(2))
        expect(patches()[1]).toEqual({
          generation,
          preferences: { preferMaster: getPreferences().preferMaster },
        })
        expect(readPlayerSession().queueUpload).toBeUndefined()
        stop()
        mock.mockReset().mockResolvedValueOnce(saved)
        ready.mockReset()
        stop = startClientState(generation, ready, true)
        await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
        expect(patches()).toEqual([])
        return
      }
      stop()
      mock.mockReset().mockResolvedValueOnce({ ...sent, preferences })
      ready.mockReset()
      stop = startClientState(generation, ready)
      await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(true))
      expect(readPlayerSession()).toMatchObject({ track: next, position: 42 })
      expect(patches()).toEqual([])
    } finally {
      storage.dispose()
    }
  },
)

it('旧队列回执在后一首本机快照之后到达，补交仅继承实际已落库的队列号', async () => {
  activateDataIdentity({ generation, resetLegacy: true })
  const initial = { ...readPlayerSession(), track, queue: [track], position: 16, duration: 128 }
  const preferences = { rememberProgress: true }
  const saved = {
    preferences,
    queue: queueSnapshot(initial),
    queueKey: 'a'.repeat(32),
    playback: sharedPlayback(initial),
  }
  let state = initial
  const storage = createPlayerSessionPersistence(() => state)
  try {
    let ack!: () => void
    const ready = vi.fn()
    mock
      .mockResolvedValueOnce(saved)
      .mockImplementationOnce(
        () =>
          new Promise<void>((done) => {
            ack = done
          }),
      )
      .mockRejectedValueOnce(new TypeError('offline'))
    stop = startClientState(generation, ready)
    await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(true))
    for (const id of ['wy:2', 'wy:3', 'wy:4']) {
      const old = state
      const next = { ...track, id }
      state = { ...old, track: next, queue: [next] }
      storage.sync(state, old)
    }
    expect(patches()).toHaveLength(1)
    ack()
    await vi.waitFor(() => expect(patches()).toHaveLength(2))
    const [first, last] = patches()
    expect(first.queue.track.id).toBe('wy:2')
    expect(last.queue.track.id).toBe('wy:4')
    stop()
    mock
      .mockReset()
      .mockResolvedValueOnce({ ...first, preferences })
      .mockResolvedValueOnce(undefined)
    ready.mockReset()
    stop = startClientState(generation, ready)
    await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
    expect(patches()).toEqual([{ ...last, expectedQueueKey: first.queueKey }])
    expect(readPlayerSession().track?.id).toBe('wy:4')
  } finally {
    storage.dispose()
  }
})

it('重开时队列冲突不吞掉同时离线修改的偏好，偏好单独提交', async () => {
  activateDataIdentity({ generation, resetLegacy: true })
  const initial = readPlayerSession()
  const state = { ...initial, track, queue: [track], position: 12, duration: 128 }
  const storage = createPlayerSessionPersistence(() => state)
  const saved = { preferences: { preferMaster: false } }
  const ready = vi.fn()
  try {
    mock.mockResolvedValueOnce(saved).mockRejectedValue(new TypeError('offline'))
    stop = startClientState(generation, ready)
    await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
    storage.sync(state, initial)
    setPreference('preferMaster', true)
    await vi.waitFor(() => expect(patches()).toHaveLength(2))
    const queue = patches()[0]
    stop()
    mock
      .mockReset()
      .mockResolvedValueOnce(saved)
      .mockRejectedValueOnce(
        Object.assign(new Error('其他设备已改动'), { status: 409, code: 'queue_changed' }),
      )
      .mockResolvedValueOnce(undefined)
    stop = startClientState(generation, vi.fn(), true)
    await vi.waitFor(() => expect(patches()).toHaveLength(2))
    expect(patches()).toEqual([
      { ...queue, expectedQueueKey: '' },
      { generation, preferences: { preferMaster: true } },
    ])
    expect(readPlayerSession()).toMatchObject({ track, position: 12 })
  } finally {
    storage.dispose()
  }
})

it.each(['same', 'changed', 'unknown', 'lost', 'lost-and-moved', 'new-selection'] as const)(
  '同页重连仅向旧队列条件补交，先前已落库时不误报或覆盖进度，场景 %s',
  async (scenario) => {
    activateDataIdentity({ generation, resetLegacy: true })
    const initial = { ...readPlayerSession(), track, queue: [track], position: 17, duration: 128 }
    const saved = {
      preferences: { rememberProgress: true },
      queue: queueSnapshot(initial),
      queueKey: 'a'.repeat(32),
      playback: sharedPlayback(initial),
    }
    const next = { ...track, id: 'wy:2' }
    let state = { ...initial, track: next, queue: [next], position: 30 }
    const storage = createPlayerSessionPersistence(() => state)
    try {
      const ready = vi.fn()
      if (scenario === 'unknown') mock.mockRejectedValueOnce(new TypeError('offline'))
      else mock.mockResolvedValueOnce(saved)
      mock.mockRejectedValueOnce(new TypeError('请求失败或回执丢失'))
      stop = startClientState(generation, ready)
      await vi.waitFor(() => expect(ready).toHaveBeenCalled())
      storage.sync(state, initial)
      await Promise.resolve()
      const first = patches()[0]
      expect(first.expectedQueueKey).toBeUndefined()
      const accepted = scenario === 'lost' || scenario === 'lost-and-moved'
      const active = scenario === 'new-selection'
      const conflict = scenario !== 'same' && !active
      if (conflict) {
        mock
          .mockRejectedValueOnce(
            Object.assign(new Error('队列已变更'), { status: 409, code: 'queue_changed' }),
          )
          .mockResolvedValueOnce(
            accepted ? { ...first, preferences: saved.preferences } : { ...saved, queueKey: 'c'.repeat(32) },
          )
      }
      mock.mockResolvedValue(undefined)
      if (active || scenario === 'lost-and-moved') {
        const before = state
        const chosen = { ...track, id: 'wy:3' }
        state = active ? { ...state, track: chosen, queue: [chosen] } : { ...state, position: 74 }
        storage.sync(state, before)
        storage.flush()
      }
      window.dispatchEvent(new Event('online'))
      const moved = scenario === 'lost-and-moved'
      await vi.waitFor(() => expect(mock).toHaveBeenCalledTimes(3 + Number(conflict) + Number(moved)))
      window.dispatchEvent(new Event('pageshow'))
      expect(patches()).toHaveLength(moved ? 3 : 2)
      const retry = patches()[1]
      if (active) {
        expect(retry.expectedQueueKey).toBeUndefined()
        expect(retry.queue.track.id).toBe('wy:3')
        return
      }
      expect(retry).toEqual({
        ...first,
        expectedQueueKey: scenario === 'unknown' ? '' : saved.queueKey,
        playback: sharedPlayback(state),
      })
      if (moved)
        expect(patches()[2]).toEqual({
          generation,
          queueKey: first.queueKey,
          playback: sharedPlayback(state),
        })
      expect(readPlayerSession()).toMatchObject({ track: next, position: state.position })
      if (conflict && !accepted) expect(readPlayerSession().queueUpload).toBeUndefined()
    } finally {
      storage.dispose()
    }
  },
)

it.each([true, false])('队列核对超时后重试读取，只向已写入的本机队列补传（同队列 %s）', async (same) => {
  vi.useFakeTimers()
  activateDataIdentity({ generation, resetLegacy: true })
  const initial = { ...readPlayerSession(), track, queue: [track], duration: 128 }
  const saved = {
    preferences: { rememberProgress: true },
    queue: queueSnapshot(initial),
    queueKey: 'a'.repeat(32),
    playback: sharedPlayback(initial),
  }
  const next = { ...track, id: 'wy:2' }
  let state = { ...initial, track: next, queue: [next], position: 30 }
  const storage = createPlayerSessionPersistence(() => state)
  const seek = (position: number) => {
    const before = state
    state = { ...state, position }
    storage.sync(state, before)
    storage.flush()
  }
  try {
    mock.mockResolvedValueOnce(saved).mockRejectedValueOnce(new TypeError('回执丢失'))
    const ready = vi.fn()
    stop = startClientState(generation, ready)
    await vi.advanceTimersByTimeAsync(0)
    expect(ready).toHaveBeenCalledWith(true)
    storage.sync(state, initial)
    await vi.advanceTimersByTimeAsync(0)
    const [first] = patches()

    let finishLookup!: (value: unknown) => void
    mock
      .mockRejectedValueOnce(Object.assign(new Error('队列已变更'), { status: 409, code: 'queue_changed' }))
      .mockRejectedValueOnce(new DOMException('核对服务端队列超时', 'TimeoutError'))
      .mockImplementationOnce(() => new Promise((resolve) => (finishLookup = resolve)))
      .mockResolvedValue(undefined)
    seek(74)
    await vi.advanceTimersByTimeAsync(0)
    expect(mock).toHaveBeenCalledTimes(4)
    expect(readPlayerSession().queueUpload?.key).toBe(first.queueKey)

    // 没有新的 online 事件。到原计划的重试时间，只重试 GET。
    await vi.advanceTimersByTimeAsync(4000)
    expect(mock.mock.calls.map(([, options]) => options?.method ?? 'GET')).toEqual([
      'GET',
      'PATCH',
      'PATCH',
      'GET',
      'GET',
    ])
    seek(96)
    finishLookup({ queueKey: same ? first.queueKey : 'b'.repeat(32) })
    await vi.advanceTimersByTimeAsync(0)

    expect(patches().slice(1)).toEqual([
      { ...first, expectedQueueKey: saved.queueKey, playback: { ...sharedPlayback(state), position: 74 } },
      ...(same ? [{ generation, queueKey: first.queueKey, playback: sharedPlayback(state) }] : []),
    ])
    expect(readPlayerSession().position).toBe(96)
    if (!same) expect(readPlayerSession().queueUpload).toBeUndefined()
  } finally {
    storage.dispose()
    stop?.()
    vi.useRealTimers()
  }
})
