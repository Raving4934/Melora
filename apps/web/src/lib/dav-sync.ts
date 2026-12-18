import { useSyncExternalStore } from 'react'
import { APIError, invalidate } from './api'
import { exportRecentContainers } from './android-sync'
import type { AndroidRecent } from './android-sync-format'
import { subscribeBookProgress } from './android-sync-progress'
import { subscribeBackupRecords } from './android-sync-records'
import { currentDataGeneration, currentDataSignal } from './data-identity'
import { normalizeDav, type DavConfig } from './dav-address'
import { browserDavRecords } from './dav-records'
import { davAPI, type SharedDavView } from './dav-settings'
import { readLegacyDav } from './dav-storage'
import { librarySources } from './library-sources'
import { subscribeSavedMusic } from './saved-music'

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
  for (const listener of listeners) listener()
}

function view({ config, status: report }: SharedDavView): Status {
  const { busy, message, problem, lastSync } = report ?? empty
  return { ...empty, ...config, configured: !!config, busy, message, problem, lastSync }
}

const subscribe = (fn: () => void) => {
  listeners.add(fn)
  return () => listeners.delete(fn)
}
export const useDavStatus = () => useSyncExternalStore(subscribe, () => status)
const connectionKey = ({ server, account, folder }: Omit<DavConfig, 'password'>) =>
  JSON.stringify([server, account, folder])

type Operation = 'test' | 'save' | 'enable' | 'disable' | 'clear' | 'manual'
type Runtime = {
  action: (operation: Operation, form?: DavConfig) => Promise<boolean>
  stop: () => void
}
let runtime: Runtime | undefined

export function davAction(operation: Operation, form?: DavConfig) {
  if (runtime) return runtime.action(operation, form)
  publish({ ...empty, problem: true, message: '资料库尚未就绪，请刷新后重试' })
  return Promise.resolve(false)
}

export function startDav(generation: string | null = currentDataGeneration()) {
  if (!generation || generation !== currentDataGeneration()) return
  runtime?.stop()

  const controller = new AbortController()
  const { signal } = controller
  const owner = currentDataSignal()
  const identity = generation
  const API = davAPI(identity, signal)
  const records = browserDavRecords()
  let configuration: SharedDavView | undefined
  let readVersion: string | undefined
  let read = false
  let sourceVersion: string | undefined
  let recentSources: AndroidRecent[] = []
  let sending: Promise<void> | undefined
  let migrated = false
  let actionPending = false
  let refreshing = false
  let importing = false
  let poll: number | undefined
  let pendingUpload: number | undefined
  let tail = Promise.resolve()

  function enqueue<T>(run: () => Promise<T>) {
    const task = tail.then(() => {
      signal.throwIfAborted()
      return run()
    })
    tail = task.then(
      () => {},
      () => {},
    )
    return task
  }

  function apply(action: () => void) {
    signal.throwIfAborted()
    importing = true
    try {
      action()
    } finally {
      importing = false
    }
  }

  async function storeRecords(current: SharedDavView, includeBackup: boolean, keepalive = false) {
    if (sending) await sending
    signal.throwIfAborted()
    const pending = records.push(
      includeBackup ? recentSources : undefined,
      current.config ? connectionKey(current.config) : undefined,
    )
    if (!pending) return
    const request = API.merge(current.revision, pending.body, keepalive).then((response) => {
      apply(() => pending.accept(response))
    })
    sending = request
    try {
      await request
    } finally {
      if (sending === request) sending = undefined
    }
  }

  async function exchange(current: SharedDavView, includeBackup = !!current.config?.enabled) {
    const version = current.status?.dataVersion ?? ''
    if (!read || readVersion !== version) {
      const response = await API.records()
      apply(() => records.pull(response, current.config ? connectionKey(current.config) : undefined))
      read = true
      readVersion = version
      recentSources = []
      sourceVersion = undefined
      if (current.config) {
        void invalidate('/library')
        void invalidate('/recommendations')
      }
    }
    // 歌手、专辑和听书断点属于当前资料库。只有额外的安卓备份信息需要 WebDAV。
    if (includeBackup && sourceVersion !== version) {
      const known = librarySources().collections
      // 仅补充浏览器有标题的集合，歌曲播放历史由服务端直接读取。
      if (known.size)
        recentSources = exportRecentContainers(await API.history(), known)
          .sort((a, b) => b.updatedAt - a.updatedAt)
          .slice(0, 30)
      sourceVersion = version
    }
    await storeRecords(current, includeBackup)
  }

  async function config() {
    let current = await API.config()
    signal.throwIfAborted()
    if (!migrated && (current.config || !current.status?.problem)) {
      const legacy = await readLegacyDav(identity).catch(() => undefined)
      signal.throwIfAborted()
      if (legacy?.config && !current.revision) {
        // 先转入本浏览器的记录，避免启用后服务端读取到缺失的快照。
        if (legacy.enabled) await exchange(current, true)
        try {
          current = await API.update(current.revision, {
            config: { ...normalizeDav(legacy.config), enabled: !!legacy.enabled },
          })
        } catch (error) {
          if (!(error instanceof APIError && error.code === 'dav_config_changed')) throw error
          current = await API.config()
        }
      }
      signal.throwIfAborted()
      if (legacy && (!legacy.config || current.revision)) {
        if (legacy.favorites?.length && current.config) {
          const currentConnection = connectionKey(current.config)
          const legacyConnection = legacy.config
            ? connectionKey(normalizeDav(legacy.config))
            : legacy.connection
          if (currentConnection === legacyConnection)
            records.rememberFavorites(currentConnection, legacy.favorites)
        }
        await legacy.finish().catch(() => undefined)
      }
      migrated = true
    }
    configuration = current
    return current
  }

  function failure(error: unknown) {
    if (!signal.aborted)
      publish({
        ...(configuration ? view(configuration) : empty),
        busy: false,
        problem: true,
        message: error instanceof Error ? error.message : '同步失败，请检查 WebDAV 连接',
      })
  }

  function schedule() {
    window.clearTimeout(poll)
    if (signal.aborted || document.hidden) return
    poll = window.setTimeout(refresh, configuration?.status?.busy ? 1500 : 60_000)
  }

  function refresh() {
    if (signal.aborted || actionPending || refreshing || document.hidden || !navigator.onLine) return
    refreshing = true
    void enqueue(async () => {
      const current = await config()
      await exchange(current)
      if (!signal.aborted && !actionPending) publish(view(current))
    })
      .catch(failure)
      .finally(() => {
        refreshing = false
        schedule()
      })
  }

  function upload() {
    if (importing || !configuration || signal.aborted) return
    window.clearTimeout(pendingUpload)
    pendingUpload = window.setTimeout(() => {
      if (signal.aborted || !navigator.onLine) return
      void enqueue(async () => {
        if (configuration) await exchange(configuration)
      }).catch(failure)
    }, 1000)
  }

  async function action(operation: Operation, form?: DavConfig) {
    if (actionPending || signal.aborted) return false
    actionPending = true
    publish({
      ...status,
      busy: true,
      problem: false,
      message:
        operation === 'test' ? '正在测试连接…' : operation === 'save' ? '正在验证并保存…' : '正在同步…',
    })
    try {
      return await enqueue(async () => {
        let current = await config()
        let message = ''
        if (form && (operation === 'test' || operation === 'save')) {
          const data = normalizeDav(form)
          await API.test(current.revision, data)
          if (operation === 'save') {
            const enabled = !!current.config?.enabled && connectionKey(current.config) === connectionKey(data)
            current = await API.update(current.revision, { config: { ...data, enabled } })
            message = '连接已保存'
          } else {
            message = '连接成功，服务器目录可读'
          }
        } else if (operation === 'clear') {
          current = await API.update(current.revision)
        } else if (!current.config) {
          throw new Error('请先配置 WebDAV')
        } else {
          if (operation === 'enable' || operation === 'manual') await exchange(current, true)
          current =
            operation === 'manual'
              ? await API.sync(current.revision)
              : await API.update(current.revision, { enabled: operation === 'enable' })
        }
        signal.throwIfAborted()
        configuration = current
        publish({ ...view(current), ...(message ? { message, problem: false } : {}) })
        return true
      })
    } catch (error) {
      failure(error)
      return false
    } finally {
      actionPending = false
      schedule()
    }
  }

  function flushBeforeHiding() {
    window.clearTimeout(pendingUpload)
    const current = configuration
    if (!current || signal.aborted || !navigator.onLine || sending || !read) return
    void storeRecords(current, !!current.config?.enabled, true).catch(failure)
  }

  const stops = [
    subscribeSavedMusic((removed) => {
      if (removed) records.remove(removed)
      upload()
    }),
    subscribeBookProgress(upload),
    subscribeBackupRecords(() => {
      if (configuration?.config?.enabled) upload()
    }),
  ]

  function stop() {
    controller.abort()
    window.clearTimeout(poll)
    window.clearTimeout(pendingUpload)
    for (const unsubscribe of stops) unsubscribe()
    if (runtime?.stop === stop) {
      runtime = undefined
      publish(empty)
    }
  }

  owner.addEventListener('abort', stop, { once: true, signal })
  window.addEventListener('online', refresh, { signal })
  document.addEventListener('visibilitychange', () => (document.hidden ? flushBeforeHiding() : refresh()), {
    signal,
  })
  window.addEventListener('pagehide', flushBeforeHiding, { signal })
  runtime = { action, stop }
  refresh()
  return stop
}
