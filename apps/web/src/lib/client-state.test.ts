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
