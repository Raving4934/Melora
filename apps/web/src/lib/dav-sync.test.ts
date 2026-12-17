import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { davAction, startDav } from './dav-sync'
import { invalidate, queryClient } from './api'
import { activateDataIdentity } from './data-identity'
import type { SharedDavView } from './dav-settings'
import type { DavDevice, DavLegacyProfile } from './dav-storage'

const service = vi.hoisted(() => ({
  load: vi.fn(),
  save: vi.fn(),
  sync: vi.fn(),
  check: vi.fn(),
  pull: vi.fn(),
  getShared: vi.fn(),
  updateShared: vi.fn(),
}))
vi.mock('./dav-storage', () => ({ loadDavProfile: service.load, saveDavProfile: service.save }))
vi.mock('./dav-client', () => ({
  davClient: () => ({ test: service.check, ensure: vi.fn() }),
  davTransport: vi.fn(),
}))
vi.mock('./dav-settings', () => ({ getSharedDav: service.getShared, updateSharedDav: service.updateShared }))
vi.mock('./dav-protocol', () => ({ syncDavRecords: service.sync }))
vi.mock('./android-sync', () => ({
  exportAndroidBackup: async () => ({}),
  previewAndroidImport: async () => ({ skipped: 0 }),
  importAndroidBackup: service.pull,
}))
const config = { server: 'https://dav.example/dav/', folder: 'Melora', account: '', password: '' }
const sharedConfig = {
  server: config.server,
  folder: config.folder,
  account: config.account,
  hasPassword: false,
}
const generation = '1'.repeat(32)
const oldDevice: DavDevice = {
  deviceId: 'old-device',
  connection: JSON.stringify([config.server, config.account, config.folder]),
}
let saved: DavDevice | DavLegacyProfile | null
let shared: SharedDavView
let stop: ReturnType<typeof startDav>
beforeEach(() => {
  vi.useFakeTimers()
  activateDataIdentity({ generation, resetLegacy: true })
  vi.stubGlobal('crypto', { subtle: {}, randomUUID: () => 'device' })
  vi.stubGlobal('indexedDB', {})
  vi.stubGlobal('BroadcastChannel', undefined)
  vi.stubGlobal('navigator', {
    onLine: true,
    locks: { request: (_name: string, _options: unknown, run: () => Promise<boolean>) => run() },
  })
  saved = { ...oldDevice }
  shared = { revision: 'some-revision', config: { ...sharedConfig, enabled: true } }
  service.load.mockImplementation(async () => saved)
  service.save.mockImplementation(async (_scope, next) => {
    saved = next
  })
  service.getShared.mockImplementation(async () => shared)
  service.updateShared.mockImplementation(async (_generation, revision, _signal, change) => {
    expect(revision).toBe(shared.revision)
    if (change?.config) {
      const { password, ...next } = change.config
      shared = { revision: 'new-revision', config: { ...next, hasPassword: !!password } }
    } else {
      const next = change && shared.config ? { ...shared.config, enabled: change.enabled } : null
      shared = { revision: 'new-revision', config: next }
    }
    return shared
  })
  service.sync.mockResolvedValue({ baseline: { version: 1 }, changed: false, needsImport: false })
})
afterEach(() => {
  stop?.()
  queryClient.clear()
  vi.unstubAllGlobals()
  vi.useRealTimers()
  vi.resetAllMocks()
})
it('停用后不再轮询，启用后立即同步，连续收藏只触发一次合并', async () => {
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(service.sync).toHaveBeenCalledTimes(1)
  expect(service.pull).not.toHaveBeenCalled()
  await davAction('disable')
  await vi.advanceTimersByTimeAsync(240000)
  expect(service.sync).toHaveBeenCalledTimes(1)
  await davAction('enable')
  await vi.advanceTimersByTimeAsync(0)
  expect(service.sync).toHaveBeenCalledTimes(2)
  queryClient.setQueryData(['/library/tracks'], [])
  await invalidate('/library')
  await vi.advanceTimersByTimeAsync(8000)
  queryClient.setQueryData(['/library/tracks'], [1])
  await invalidate('/library')
  await vi.advanceTimersByTimeAsync(14999)
  expect(service.sync).toHaveBeenCalledTimes(2)
  await vi.advanceTimersByTimeAsync(1)
  expect(service.sync).toHaveBeenCalledTimes(3)
})
it('测试连接不保存，首次保存不擅自启用自动同步', async () => {
  saved = null
  shared = { revision: '', config: null }
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(await davAction('test', config)).toBe(true)
  expect(service.save).not.toHaveBeenCalled()
  expect(await davAction('save', config)).toBe(true)
  expect(shared.config?.enabled).toBe(false)
  await vi.advanceTimersByTimeAsync(120000)
  expect(service.sync).not.toHaveBeenCalled()
  expect(await davAction('manual')).toBe(true)
  expect(service.sync).toHaveBeenCalledTimes(1)
})
it('第一次迁移本浏览器的加密配置，保留本设备 ID，并移除本地密码副本', async () => {
  saved = {
    config: { ...config, account: 'legacy', password: 'test-only-secret' },
    enabled: false,
    deviceId: 'old-device',
    lastSync: 123,
  }
  shared = { revision: '', config: null }
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(service.updateShared).toHaveBeenCalledTimes(1)
  expect(service.updateShared.mock.calls[0]!.slice(0, 2)).toEqual([generation, ''])
  expect(shared.config).toMatchObject({ account: 'legacy', hasPassword: true, enabled: false })
  expect(saved).toMatchObject({ deviceId: 'old-device', lastSync: 123 })
  expect(saved).not.toHaveProperty('config')
  expect(JSON.stringify(saved)).not.toContain('test-only-secret')
})
it('其他浏览器清空后，旧配置不会重新写回', async () => {
  saved = { config, enabled: true, deviceId: 'old-device' }
  shared = { revision: 'cleared', config: null }
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(service.updateShared).not.toHaveBeenCalled()
  expect(service.sync).not.toHaveBeenCalled()
  expect(saved).toBeNull()
})
it('远端关闭后停止自动同步，连接变更后旧设备基线不会复用', async () => {
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(service.sync).toHaveBeenCalledTimes(1)
  shared = { revision: 'remote-off', config: { ...sharedConfig, enabled: false } }
  await vi.advanceTimersByTimeAsync(120000)
  expect(service.sync).toHaveBeenCalledTimes(1)
  expect(saved).toMatchObject({ deviceId: 'old-device', baseline: { version: 1 } })
  shared = { revision: 'remote-new', config: { ...sharedConfig, folder: 'Different', enabled: true } }
  await vi.advanceTimersByTimeAsync(120000)
  expect(service.sync.mock.calls[1]![0]).toMatchObject({ deviceId: 'device', baseline: undefined })
})
it('网络错误后退避，部分导入失败不更新基线', async () => {
  service.sync.mockRejectedValueOnce(new Error('网络中断'))
  stop = startDav()
  await vi.advanceTimersByTimeAsync(20000)
  window.dispatchEvent(new Event('online'))
  expect(service.sync).toHaveBeenCalledTimes(1)
  service.sync.mockResolvedValueOnce({ needsImport: true, backup: {} })
  service.pull.mockResolvedValueOnce({ errors: ['合并失败'] })
  expect(await davAction('manual')).toBe(false)
  expect(service.pull).toHaveBeenCalledOnce()
  expect(service.save).not.toHaveBeenCalled()
})
it('切换资料时取消在途同步，不再写入或发起后续轮询', async () => {
  let resolve!: () => void
  service.sync.mockImplementationOnce(
    () =>
      new Promise<void>((done) => {
        resolve = done
      }),
  )
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  stop?.()
  resolve()
  await vi.advanceTimersByTimeAsync(240000)
  expect(service.sync).toHaveBeenCalledOnce()
  expect(service.sync.mock.calls[0]![0].signal.aborted).toBe(true)
  expect(service.save).not.toHaveBeenCalled()
})
