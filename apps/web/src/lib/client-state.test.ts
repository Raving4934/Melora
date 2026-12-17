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
const patches = () =>
  mock.mock.calls
    .filter(([, opts]) => opts?.method === 'PATCH')
    .map(([, opts]) => JSON.parse(String(opts!.body)))
afterEach(() => {
  stop?.()
  localStorage.clear()
  applyPreferences({
    theme: 'auto',
    preferMaster: false,
    coverStyle: 'default',
    sourceAliases: false,
    simulateWordLyrics: false,
  })
  setLyricFont('standard')
  mock.mockReset()
})
it('进库先恢复外观和队列，局部改动只提交对应字段和当前队列的进度', async () => {
  activateDataIdentity({ generation, resetLegacy: true })
  const state = { ...readPlayerSession(), track, queue: [track], position: 17, duration: 128, volume: 0.05 }
  mock.mockResolvedValueOnce({
    preferences: {
      theme: 'dark',
      preferMaster: true,
      coverStyle: 'vinyl',
      sourceAliases: true,
      lyricFont: 'large',
    },
    queue: queueSnapshot(state),
    queueKey: 'c'.repeat(32),
    playback: sharedPlayback(state),
  })
  const ready = vi.fn()
  stop = startClientState(generation, ready)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(true))
  expect(readPlayerSession()).toMatchObject({ queue: [track], position: 17, volume: 0.7 })
  expect(getPreferences()).toMatchObject({
    theme: 'dark',
    preferMaster: true,
    coverStyle: 'vinyl',
    sourceAliases: true,
  })
  expect(getLyricFontPreference().size).toBe('large')
  expect(patches()).toHaveLength(0)
  setPreference('theme', 'light')
  setLyricFont('extra-large')
  await vi.waitFor(() => expect(patches()).toHaveLength(2))
  expect(patches()[0]).toEqual({ generation, preferences: { theme: 'light' } })
  expect(patches()[1]).toEqual({ generation, preferences: { lyricFont: 'extra-large' } })
  const next = { ...state, position: 21 }
  const storage = createPlayerSessionPersistence(() => next)
  storage.sync(next, state)
  storage.flush()
  await vi.waitFor(() => expect(patches()).toHaveLength(3))
  expect(patches()[2]).toMatchObject({ queueKey: 'c'.repeat(32), playback: { position: 21 } })
  expect(patches()[2].queue).toBeUndefined()
  expect(patches()[2].playback.volume).toBeUndefined()
  storage.dispose()
})

it('连续调整本机音量保留立即保存，进度只按原节奏同步', async () => {
  activateDataIdentity({ generation, resetLegacy: true })
  let state = { ...readPlayerSession(), track, queue: [track], position: 17, duration: 128 }
  mock.mockResolvedValue(undefined).mockResolvedValueOnce({
    preferences: { theme: 'auto' },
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
    preferences: { theme: 'dark' },
    queue: queueSnapshot(remote),
    queueKey: 'd'.repeat(32),
    playback: sharedPlayback(remote),
  })
  const ready = vi.fn()
  stop = startClientState(generation, ready, true)
  await vi.waitFor(() => expect(ready).toHaveBeenCalledWith(false))
  expect(getPreferences().theme).toBe('dark')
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
  resolve({ preferences: { theme: 'dark' } })
  await Promise.resolve()
  expect(ready).not.toHaveBeenCalled()
  expect(getPreferences().theme).toBe('auto')
})
