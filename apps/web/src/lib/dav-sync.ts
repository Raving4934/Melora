import { useSyncExternalStore } from 'react'
import { currentDataSignal, currentDataGeneration } from './data-identity'
import { APIError, queryClient } from './api'
import { davClient, davTransport } from './dav-client'
import { normalizeDav, type DavConfig } from './dav-address'
import { getSharedDav, updateSharedDav, type SharedDavConfig, type SharedDavView } from './dav-settings'
import { loadDavProfile, saveDavProfile, type DavDevice } from './dav-storage'
import { exportAndroidBackup, importAndroidBackup, previewAndroidImport } from './android-sync'
import { syncDavRecords } from './dav-protocol'

interface Status {
  configured: boolean
  enabled: boolean
  busy: boolean
  message: string
  problem: boolean
  lastSync?: number
  server?: string
  account?: string
  folder?: string
  hasPassword?: boolean
}
const empty: Status = { configured: false, enabled: false, busy: false, message: '', problem: false }
let status = empty
const listeners = new Set<() => void>()
function publish(next: Status) {
  status = next
  listeners.forEach((fn) => fn())
}
interface DavSnapshot {
  shared: SharedDavView
  device: DavDevice | null
}
function view({ shared, device }: DavSnapshot): Status {
  if (!shared.config) return empty
  return {
    ...empty,
    ...shared.config,
    configured: true,
    lastSync: device?.lastSync,
  }
}
const subscribe = (fn: () => void) => {
  listeners.add(fn)
  return () => {
    listeners.delete(fn)
  }
}
export const useDavStatus = () => useSyncExternalStore(subscribe, () => status)
const scopeKey = (generation: string) => 'melora:dav:' + generation
const failText = (error: unknown) =>
  error instanceof APIError || (error instanceof Error && error.name === 'Error')
    ? error.message
    : '同步失败，请检查连接和浏览器的存储权限'

function connectionKey({ server, account, folder }: { server: string; account: string; folder: string }) {
  return JSON.stringify([server, account, folder])
}
function bindDevice(config: SharedDavConfig | null, device: DavDevice | null): DavDevice | null {
  if (!config) return null
  const connection = connectionKey(config)
  return device?.connection === connection ? device : { connection, deviceId: crypto.randomUUID() }
}

async function loadSnapshot(generation: string, scope: string, signal: AbortSignal): Promise<DavSnapshot> {
  let shared = await getSharedDav(generation, signal)
  const local = await loadDavProfile(scope)
  signal.throwIfAborted()
  let device = local && 'connection' in local ? local : null
  if (local && 'config' in local) {
    const config = normalizeDav(local.config)
    const { deviceId, baseline, lastSync } = local
    device = { deviceId, baseline, lastSync, connection: connectionKey(config) }
    // 已清空也有 revision，旧浏览器不会重新写回已删除的连接。
    if (!shared.revision) {
      try {
        shared = await updateSharedDav(generation, '', signal, {
          config: { ...config, enabled: local.enabled },
        })
      } catch (error) {
        if (!(error instanceof APIError && error.code === 'dav_config_changed')) throw error
        shared = await getSharedDav(generation, signal)
      }
    }
  }
  const next = bindDevice(shared.config, device)
  signal.throwIfAborted()
  if (next !== local) await saveDavProfile(scope, next)
  signal.throwIfAborted()
  return { shared, device: next }
}

async function syncProfile(
  generation: string,
  shared: SharedDavConfig,
  revision: string,
  profile: DavDevice,
  signal: AbortSignal,
) {
  const config = { ...shared, password: '' }
  const dav = davClient(config, signal, davTransport(generation, revision))
  await dav.ensure()
  const local = await exportAndroidBackup(signal)
  const result = await syncDavRecords({
    files: dav.files,
    legacy: dav.legacy,
    deviceId: profile.deviceId,
    baseline: profile.baseline,
    local,
    signal,
  })
  signal.throwIfAborted()
  let skipped = 0
  if (result.needsImport) {
    const payload = await previewAndroidImport(new Blob([JSON.stringify(result.backup)]))
    signal.throwIfAborted()
    const report = await importAndroidBackup(payload, signal)
    if (report.errors.length) throw new Error('部分记录未合并 · ' + report.errors[0])
    skipped = payload.skipped
  }
  signal.throwIfAborted()
  return {
    next: { ...profile, baseline: result.baseline, lastSync: Date.now() },
    message:
      [
        result.conflicts ? '保留 ' + result.conflicts + ' 项冲突记录' : '',
        skipped ? '跳过 ' + skipped + ' 项不支持的记录' : '',
      ]
        .filter(Boolean)
        .join(' · ') || (result.changed || result.needsImport ? '同步完成' : '已是最新'),
    problem: !!(result.conflicts || skipped),
  }
}

let session: AbortController | undefined
let active: AbortController | undefined
let failures = 0
let channel: BroadcastChannel | undefined
type Operation = 'test' | 'save' | 'enable' | 'disable' | 'clear' | 'manual' | 'auto'
export async function davAction(action: Operation, form?: DavConfig) {
  const generation = currentDataGeneration()
  if (!session || session.signal.aborted || !generation || !crypto.subtle || !navigator.locks) {
    publish({ ...empty, problem: true, message: '请在本机浏览器中打开设置以使用 WebDAV' })
    return false
  }
  if (active) return false
  const task = new AbortController()
  const signal = task.signal
  active = task
  const owner = session.signal
  const abort = () => task.abort()
  owner.addEventListener('abort', abort, { once: true })
  const scope = scopeKey(generation)
  let observed = status
  if (action !== 'auto' || status.enabled)
    publish({
      ...status,
      busy: true,
      problem: false,
      message: action === 'test' ? '正在测试连接…' : action === 'save' ? '正在验证并保存…' : '正在同步…',
    })
  try {
    // 同一浏览器多个标签共用设备 ID，锁内重读配置和基线，避免并发生成相同序列。
    return await navigator.locks.request(scope, { signal }, async () => {
      let { shared, device } = await loadSnapshot(generation, scope, signal)
      observed = view({ shared, device })
      let message = ''
      let problem = false
      if (form) {
        const data = normalizeDav(form)
        await davClient(data, signal, davTransport(generation, shared.revision, true)).test()
        signal.throwIfAborted()
        if (action === 'test') {
          publish({ ...view({ shared, device }), message: '连接成功，服务器目录可读' })
          return true
        }
        const enabled = !!shared.config?.enabled && connectionKey(shared.config) === connectionKey(data)
        shared = await updateSharedDav(generation, shared.revision, signal, { config: { ...data, enabled } })
        device = bindDevice(shared.config, device)
        observed = view({ shared, device })
        signal.throwIfAborted()
        await saveDavProfile(scope, device)
        message = '连接已保存'
      } else if (action === 'clear') {
        shared = await updateSharedDav(generation, shared.revision, signal)
        device = null
        observed = view({ shared, device })
        signal.throwIfAborted()
        await saveDavProfile(scope, null)
      } else if (action === 'auto' && !shared.config?.enabled) {
        publish(view({ shared, device }))
        return true
      } else if (!shared.config || !device) {
        throw new Error('请先配置 WebDAV')
      } else if (action === 'enable' || action === 'disable') {
        shared = await updateSharedDav(generation, shared.revision, signal, { enabled: action === 'enable' })
      } else {
        const result = await syncProfile(generation, shared.config, shared.revision, device, signal)
        device = result.next
        message = result.message
        problem = result.problem
        signal.throwIfAborted()
        await saveDavProfile(scope, device)
      }
      signal.throwIfAborted()
      failures = 0
      channel?.postMessage('changed')
      publish({ ...view({ shared, device }), message, problem })
      return true
    })
  } catch (error) {
    if (!signal.aborted) {
      failures++
      publish({ ...observed, busy: false, problem: true, message: failText(error) })
    }
    return false
  } finally {
    owner.removeEventListener('abort', abort)
    if (active === task) active = undefined
    if (action === 'enable' && status.enabled && !signal.aborted) void davAction('auto')
  }
}

export function startDav() {
  const generation = currentDataGeneration()
  if (!generation || !window.indexedDB || !crypto.subtle || !navigator.locks) return
  const scope = scopeKey(generation)
  const lifecycle = new AbortController()
  session = lifecycle
  const { signal } = lifecycle
  const owner = currentDataSignal()
  let last = 0
  let timer: number | undefined
  const refresh = async () => {
    try {
      const snapshot = await navigator.locks.request(scope, { signal }, () =>
        loadSnapshot(generation, scope, signal),
      )
      if (!signal.aborted && !active) publish(view(snapshot))
    } catch (error) {
      if (!signal.aborted) publish({ ...status, problem: true, message: failText(error) })
    }
  }
  const run = () => {
    if (signal.aborted || active || document.hidden || !navigator.onLine) return
    const minimum = failures ? Math.min(900000, 30000 * 2 ** (failures - 1)) : 15000
    if (Date.now() - last < minimum) return
    last = Date.now()
    void davAction('auto')
  }
  const stop = () => {
    if (signal.aborted) return
    lifecycle.abort()
    if (session === lifecycle) {
      active = undefined
      session = undefined
      channel?.close()
      channel = undefined
      failures = 0
      publish(empty)
    }
    window.clearTimeout(timer)
    window.clearInterval(poll)
    unsubscribe()
  }
  const poll = window.setInterval(run, 120000)
  const unsubscribe = queryClient.getQueryCache().subscribe((event) => {
    if (
      event.type !== 'updated' ||
      event.action.type !== 'invalidate' ||
      !String(event.query.queryKey[0]).startsWith('/library') ||
      active ||
      !status.enabled
    )
      return
    window.clearTimeout(timer)
    timer = window.setTimeout(run, 15000)
  })
  if (typeof BroadcastChannel !== 'undefined') {
    channel = new BroadcastChannel(scope)
    channel.onmessage = () => void refresh()
  }
  owner.addEventListener('abort', stop, { signal, once: true })
  window.addEventListener('online', run, { signal })
  document.addEventListener('visibilitychange', run, { signal })
  run()
  return stop
}
