import { beforeEach, expect, it, vi } from 'vitest'

const mocks = vi.hoisted(() => ({ api: vi.fn() }))
vi.mock('./api', async (original) => ({
  ...(await original<object>()),
  api: mocks.api,
}))

import { APIError } from './api'
import { activateDataIdentity } from './data-identity'
import {
  authorizePlayOutcomeDelivery,
  bindQueuedOutcomeHistory,
  flushPendingPlayOutcomes,
  pendingPlayOutcomesForTest,
  pausePlayOutcomeDelivery,
  queuePlayOutcome,
} from './play-outcome'

const generationA = 'a'.repeat(32)
const generationB = 'b'.repeat(32)
const outcome = (trackId: string, playedMs: number, completed = false) => ({
  dataGeneration: generationA,
  trackId,
  playedMs,
  completed,
})

beforeEach(() => {
  localStorage.clear()
  activateDataIdentity({ generation: generationA, resetLegacy: true })
  authorizePlayOutcomeDelivery(generationA)
  mocks.api.mockReset().mockResolvedValue({ ok: true })
})

it('离线队列校验输入并限制为最近 32 条', () => {
  expect(queuePlayOutcome(outcome('', 2_000))).toBeNull()
  expect(queuePlayOutcome(outcome('demo:one', 999))).toBeNull()
  for (let index = 0; index < 40; index++) {
    queuePlayOutcome(outcome(`demo:${index}`, 1_000 + index))
  }
  const queue = pendingPlayOutcomesForTest()
  expect(queue).toHaveLength(32)
  expect(queue[0]?.trackId).toBe('demo:8')
  expect(queue.at(-1)?.trackId).toBe('demo:39')
  expect(queue.every((item) => item.dataGeneration === generationA)).toBe(true)
  expect(queue.every((item) => /^[A-Za-z0-9_-]{16,80}$/.test(item.eventId))).toBe(true)
})

it('发送成功后删除，网络/鉴权/历史乱序故障保留待重试', async () => {
  queuePlayOutcome(outcome('demo:network', 2_000))
  mocks.api.mockRejectedValueOnce(new APIError('offline', 0, 'NETWORK_ERROR'))
  await flushPendingPlayOutcomes()
  expect(pendingPlayOutcomesForTest()).toHaveLength(1)

  mocks.api.mockRejectedValueOnce(new APIError('history pending', 409, 'history_not_ready'))
  await flushPendingPlayOutcomes()
  expect(pendingPlayOutcomesForTest()).toHaveLength(1)

  await flushPendingPlayOutcomes()
  expect(pendingPlayOutcomesForTest()).toHaveLength(0)
  expect(mocks.api).toHaveBeenLastCalledWith(
    '/library/history/demo%3Anetwork/outcome',
    expect.objectContaining({
      method: 'POST',
      signal: expect.any(AbortSignal),
      body: expect.any(String),
    }),
  )
  expect(JSON.parse(mocks.api.mock.calls.at(-1)?.[1]?.body)).toEqual(
    expect.objectContaining({
      dataGeneration: generationA,
      playedMs: 2_000,
      completed: false,
      eventId: expect.any(String),
    }),
  )
})

it('服务器明确拒绝的损坏或跨代际事件不无限重放', async () => {
  queuePlayOutcome(outcome('demo:bad', 2_000))
  mocks.api.mockRejectedValueOnce(new APIError('identity changed', 409, 'data_identity_changed'))
  await flushPendingPlayOutcomes()
  expect(pendingPlayOutcomesForTest()).toHaveLength(0)
})

it('同一首歌的旧代际待补发被丢弃，本轮事件继续投递', async () => {
  queuePlayOutcome({ ...outcome('demo:same-track', 3_000), historyGeneration: 0 })
  queuePlayOutcome(outcome('demo:same-track', 2_500))
  queuePlayOutcome({ ...outcome('demo:same-track', 2_000), historyGeneration: 1 })
  mocks.api.mockImplementation(async (_path: string, init: RequestInit) => {
    const event = JSON.parse(String(init.body))
    if (event.historyGeneration !== 1)
      throw new APIError('history cleared', 409, 'history_generation_changed')
    return { ok: true }
  })

  await flushPendingPlayOutcomes()
  expect(mocks.api.mock.calls.map(([, init]) => JSON.parse(init.body).historyGeneration)).toEqual([
    0,
    undefined,
    1,
  ])
  expect(pendingPlayOutcomesForTest()).toHaveLength(0)
})

it('历史清空边界会中止发送并丢弃边界内的旧 outcome', async () => {
  queuePlayOutcome(outcome('demo:clear', 2_000))
  const resume = pausePlayOutcomeDelivery()
  resume(true)
  await flushPendingPlayOutcomes()
  expect(pendingPlayOutcomesForTest()).toHaveLength(0)
  expect(mocks.api).not.toHaveBeenCalled()
})

it('旧资料库清空未返回时，新资料库仍能投递播放结算，切回也不会被迟到回执清空', async () => {
  queuePlayOutcome(outcome('demo:old', 2_000))
  const resume = pausePlayOutcomeDelivery()
  try {
    activateDataIdentity({ generation: generationB, resetLegacy: true })
    authorizePlayOutcomeDelivery(generationB)
    queuePlayOutcome({ ...outcome('demo:other-library', 2_000), dataGeneration: generationB })
    await flushPendingPlayOutcomes()
    expect(mocks.api).toHaveBeenCalledWith('/library/history/demo%3Aother-library/outcome', expect.anything())
    expect(pendingPlayOutcomesForTest()).toEqual([])

    activateDataIdentity({ generation: generationA, resetLegacy: true })
    authorizePlayOutcomeDelivery(generationA)
    queuePlayOutcome(outcome('demo:after-switch-back', 2_000))
    resume(true)
    await flushPendingPlayOutcomes()
    expect(mocks.api).toHaveBeenCalledWith(
      '/library/history/demo%3Aafter-switch-back/outcome',
      expect.anything(),
    )
  } finally {
    resume()
  }
})

it('代际切换会中止旧 flush，迟到会话不能写入新代际队列', async () => {
  queuePlayOutcome(outcome('demo:old', 2_000))
  let aborted = false
  mocks.api.mockImplementationOnce(
    (_path: string, init: RequestInit) =>
      new Promise((_resolve, reject) => {
        init.signal?.addEventListener('abort', () => {
          aborted = true
          reject(new DOMException('aborted', 'AbortError'))
        })
      }),
  )
  const oldFlush = flushPendingPlayOutcomes()
  await vi.waitFor(() => expect(mocks.api).toHaveBeenCalledOnce())

  activateDataIdentity({ generation: generationB, resetLegacy: true })
  authorizePlayOutcomeDelivery(generationB)
  await oldFlush
  expect(aborted).toBe(true)
  expect(queuePlayOutcome(outcome('demo:late', 2_000))).toBeNull()
  expect(pendingPlayOutcomesForTest()).toHaveLength(0)
})

it('投递期间新增的播放结局在同一轮补发，旧失败事件只尝试一次', async () => {
  queuePlayOutcome(outcome('demo:slow', 2_000))
  let failFirst!: (error: Error) => void
  mocks.api.mockImplementationOnce(
    () =>
      new Promise((_resolve, reject) => {
        failFirst = reject
      }),
  )
  const flushing = flushPendingPlayOutcomes()
  await vi.waitFor(() => expect(mocks.api).toHaveBeenCalledOnce())
  queuePlayOutcome(outcome('demo:new', 3_000, true))
  const next = flushPendingPlayOutcomes()
  expect(mocks.api).toHaveBeenCalledOnce()
  failFirst(new APIError('offline', 0, 'NETWORK_ERROR'))

  await Promise.all([flushing, next])
  expect(mocks.api.mock.calls.map(([path]) => path)).toEqual([
    '/library/history/demo%3Aslow/outcome',
    '/library/history/demo%3Anew/outcome',
  ])
  expect(pendingPlayOutcomesForTest().map((item) => item.trackId)).toEqual(['demo:slow'])
})

it('在途的旧回执不能删除刚绑定到正确代际的结局', async () => {
  const item = queuePlayOutcome(outcome('demo:late-history', 2_000))!
  let rejectUnbound!: (error: Error) => void
  mocks.api.mockImplementationOnce(
    () =>
      new Promise((_resolve, reject) => {
        rejectUnbound = reject
      }),
  )
  const flushing = flushPendingPlayOutcomes()
  await vi.waitFor(() => expect(mocks.api).toHaveBeenCalledOnce())
  bindQueuedOutcomeHistory(generationA, item.eventId, 9)
  const next = flushPendingPlayOutcomes()
  rejectUnbound(new APIError('history cleared', 409, 'history_generation_changed'))

  await Promise.all([flushing, next])
  expect(
    mocks.api.mock.calls.map(([, init]) => {
      const sent = JSON.parse(init.body)
      return [sent.eventId, sent.historyGeneration]
    }),
  ).toEqual([
    [item.eventId, undefined],
    [item.eventId, 9],
  ])
  expect(pendingPlayOutcomesForTest()).toEqual([])
})
