import { api, APIError, idPath } from './api'
import {
  CLIENT_DATA_KEYS,
  currentDataGeneration,
  currentDataSignal,
  readClientData,
  removeClientData,
  writeClientData,
} from './data-identity'
import { validHistoryGeneration } from './history-kind'

const version = 2
const maxItems = 32
const maxAgeMs = 30 * 24 * 60 * 60 * 1000

type PendingPlayOutcome = {
  eventId: string
  dataGeneration: string
  historyGeneration?: number
  trackId: string
  playedMs: number
  completed: boolean
  createdAt: number
}

type PlayOutcomeInput = Omit<PendingPlayOutcome, 'eventId' | 'createdAt'>

let authorizedGeneration: string | null = null
let deliveryPause: { owner: AbortSignal; depth: number } | undefined
const deliveryPaused = () => deliveryPause?.owner.aborted === false
type OutcomeDelivery = {
  controller: AbortController
  rescan: boolean
  task: Promise<void>
}
let activeDelivery: OutcomeDelivery | null = null

function validGeneration(value: unknown): value is string {
  return typeof value === 'string' && /^[a-f0-9]{32}$/.test(value)
}

function validIdentifier(value: unknown, max = 200): value is string {
  return (
    typeof value === 'string' &&
    value.length > 0 &&
    value.length <= max &&
    !/[\u0000-\u001f\u007f]/.test(value)
  )
}

function validEventId(value: unknown): value is string {
  return (
    typeof value === 'string' && value.length >= 16 && value.length <= 80 && /^[A-Za-z0-9_-]+$/.test(value)
  )
}

function validItem(value: unknown, generation: string): value is PendingPlayOutcome {
  if (!value || typeof value !== 'object') return false
  const item = value as Partial<PendingPlayOutcome>
  return (
    validEventId(item.eventId) &&
    item.dataGeneration === generation &&
    (item.historyGeneration === undefined || validHistoryGeneration(item.historyGeneration)) &&
    validIdentifier(item.trackId) &&
    typeof item.playedMs === 'number' &&
    Number.isSafeInteger(item.playedMs) &&
    item.playedMs >= 0 &&
    item.playedMs <= 6 * 60 * 60 * 1000 &&
    typeof item.completed === 'boolean' &&
    (item.completed || item.playedMs >= 1000) &&
    typeof item.createdAt === 'number' &&
    Number.isSafeInteger(item.createdAt) &&
    item.createdAt > 0
  )
}

function readQueue(generation = currentDataGeneration(), now = Date.now()): PendingPlayOutcome[] {
  if (!validGeneration(generation) || currentDataGeneration() !== generation) return []
  try {
    const raw = readClientData(CLIENT_DATA_KEYS.playOutcomes)
    if (!raw || raw.length > 16 * 1024) return []
    const parsed: unknown = JSON.parse(raw)
    if (!parsed || typeof parsed !== 'object' || (parsed as { version?: unknown }).version !== version)
      return []
    const items = (parsed as { items?: unknown }).items
    if (!Array.isArray(items)) return []
    const seen = new Set<string>()
    return items
      .filter((item) => validItem(item, generation))
      .filter((item) => now - item.createdAt <= maxAgeMs && !seen.has(item.eventId) && seen.add(item.eventId))
      .slice(-maxItems)
  } catch {
    return []
  }
}

function writeQueue(generation: string, items: PendingPlayOutcome[]) {
  if (currentDataGeneration() !== generation) return
  try {
    if (!items.length) {
      removeClientData(CLIENT_DATA_KEYS.playOutcomes)
      return
    }
    writeClientData(CLIENT_DATA_KEYS.playOutcomes, JSON.stringify({ version, items: items.slice(-maxItems) }))
  } catch {
    // 禁用或已满的 localStorage 只影响推荐反馈，不影响播放。
  }
}

function createEventId() {
  try {
    if (typeof crypto.randomUUID === 'function') return crypto.randomUUID()
    const bytes = crypto.getRandomValues(new Uint8Array(16))
    return [...bytes].map((value) => value.toString(16).padStart(2, '0')).join('')
  } catch {
    return `${Date.now().toString(36)}_${Math.random().toString(36).slice(2).padEnd(16, '0')}`.slice(0, 80)
  }
}

export function queuePlayOutcome(input: PlayOutcomeInput): PendingPlayOutcome | null {
  const playedMs = Math.round(input.playedMs)
  if (
    !validGeneration(input.dataGeneration) ||
    currentDataGeneration() !== input.dataGeneration ||
    (input.historyGeneration !== undefined && !validHistoryGeneration(input.historyGeneration)) ||
    !validIdentifier(input.trackId) ||
    !Number.isSafeInteger(playedMs) ||
    playedMs < 0 ||
    (!input.completed && playedMs < 1000)
  )
    return null
  const item: PendingPlayOutcome = {
    eventId: createEventId(),
    dataGeneration: input.dataGeneration,
    historyGeneration: input.historyGeneration,
    trackId: input.trackId,
    playedMs: Math.min(playedMs, 6 * 60 * 60 * 1000),
    completed: input.completed,
    createdAt: Date.now(),
  }
  const items = readQueue(input.dataGeneration).filter((current) => current.eventId !== item.eventId)
  items.push(item)
  writeQueue(input.dataGeneration, items)
  return item
}

// 离开页面可以早于历史写入响应。若页面仍存活，用该次写入的代际补全已暂存事件。
export function bindQueuedOutcomeHistory(dataGeneration: string, eventId: string, historyGeneration: number) {
  const items = readQueue(dataGeneration)
  const item = items.find((entry) => entry.eventId === eventId)
  if (!item || item.historyGeneration !== undefined) return
  item.historyGeneration = historyGeneration
  writeQueue(dataGeneration, items)
}

function removeOutcome(generation: string, sent: PendingPlayOutcome, acknowledged: boolean) {
  const items = readQueue(generation)
  // 旧回执只淘汰当时发送的版本，之后补齐历史代际的事件仍需投递。
  const remaining = items.filter(
    (item) =>
      item.eventId !== sent.eventId || (!acknowledged && item.historyGeneration !== sent.historyGeneration),
  )
  if (remaining.length < items.length) writeQueue(generation, remaining)
}

async function deliver(item: PendingPlayOutcome, generation: string, signal: AbortSignal) {
  if (
    signal.aborted ||
    deliveryPaused() ||
    authorizedGeneration !== generation ||
    currentDataGeneration() !== generation
  )
    return
  try {
    await api(`/library/history/${idPath(item.trackId)}/outcome`, {
      method: 'POST',
      body: JSON.stringify({
        eventId: item.eventId,
        dataGeneration: item.dataGeneration,
        historyGeneration: item.historyGeneration,
        playedMs: item.playedMs,
        completed: item.completed,
      }),
      signal,
    })
    if (!signal.aborted && authorizedGeneration === generation && currentDataGeneration() === generation)
      removeOutcome(generation, item, true)
  } catch (error) {
    if (signal.aborted || authorizedGeneration !== generation || currentDataGeneration() !== generation)
      return
    // history 与网络/鉴权问题可重试；其它明确的 4xx 表示事件本身无效，继续重放没有意义。
    const retryable =
      error instanceof APIError &&
      (error.status === 0 ||
        [401, 403, 429].includes(error.status) ||
        (error.status === 409 && error.code === 'history_not_ready'))
    if (error instanceof APIError && error.status >= 400 && error.status < 500 && !retryable)
      removeOutcome(generation, item, false)
  }
}

export function authorizePlayOutcomeDelivery(generation: string | null) {
  const next = validGeneration(generation) && currentDataGeneration() === generation ? generation : null
  if (authorizedGeneration === next) return
  authorizedGeneration = next
  activeDelivery?.controller.abort()
  activeDelivery = null
}

export function pausePlayOutcomeDelivery() {
  const generation = authorizedGeneration
  const owner = currentDataSignal()
  const pause = deliveryPause?.owner === owner ? deliveryPause : { owner, depth: 0 }
  deliveryPause = pause
  pause.depth++
  activeDelivery?.controller.abort()
  activeDelivery = null
  let released = false
  return (discard = false, keep?: ReadonlySet<string>) => {
    if (released) return
    released = true
    if (deliveryPause !== pause) return
    if (discard && !owner.aborted && generation)
      writeQueue(
        generation,
        readQueue(generation).filter((item) => keep?.has(item.eventId)),
      )
    if (--pause.depth === 0) {
      deliveryPause = undefined
      // 正在等待首条历史的记录由它的回执绑定代际后再投递。
      if (!keep?.size) void flushPendingPlayOutcomes()
    }
  }
}

export function flushPendingPlayOutcomes() {
  const generation = authorizedGeneration
  if (deliveryPaused() || !generation || currentDataGeneration() !== generation) return Promise.resolve()
  if (activeDelivery) {
    activeDelivery.rescan = true
    return activeDelivery.task
  }
  const controller = new AbortController()
  const delivery: OutcomeDelivery = {
    controller,
    rescan: false,
    task: Promise.resolve().then(async () => {
      try {
        const attempted = new Map<string, number | undefined>()
        do {
          delivery.rescan = false
          for (const item of readQueue(generation)) {
            if (
              controller.signal.aborted ||
              deliveryPaused() ||
              authorizedGeneration !== generation ||
              currentDataGeneration() !== generation
            )
              return
            // 补发在途的新事件和已绑定的事件，保留失败事件给下一次触发。
            if (attempted.has(item.eventId) && attempted.get(item.eventId) === item.historyGeneration)
              continue
            attempted.set(item.eventId, item.historyGeneration)
            await deliver(item, generation, controller.signal)
          }
        } while (delivery.rescan)
      } finally {
        if (activeDelivery === delivery) activeDelivery = null
      }
    }),
  }
  activeDelivery = delivery
  return delivery.task
}

export function pendingPlayOutcomesForTest() {
  return readQueue()
}
