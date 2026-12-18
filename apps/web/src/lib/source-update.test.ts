import { beforeEach, expect, it, vi } from 'vitest'
import { api } from './api'
import { activateDataIdentity, currentDataGeneration } from './data-identity'
import {
  applySourceUpdate,
  canCheckSourceUpdate,
  checkSourceUpdate,
  clearMigratedSourceLinks,
  importSourceURL,
} from './source-update'
import type { LXSource } from './source-types'

vi.mock('./api', () => ({ api: vi.fn(), idPath: encodeURIComponent }))

const oldID = '1'.repeat(24)
const nextDigest = '2'.repeat(64)
const nextID = nextDigest.slice(0, 24)
const token = 'e'.repeat(48)
const url = 'https://sources.example.org/release/latest.js'
const previous: LXSource = {
  id: oldID,
  version: 'v1',
  name: '测试音源',
  status: 'ready',
  filename: 'source.js',
  author: '',
  description: '',
  platforms: {},
  allowHTTPHosts: ['public.example.org'],
}
const updated: LXSource = { ...previous, id: nextID, version: 'v2' }
const shared = { ...previous, canCheckUpdate: true }
const summary = { currentVersion: 'v1', remoteVersion: 'v2', digest: nextDigest, token }
let generation = 0
const owner = () => new AbortController().signal
const legacyKey = () => 'melora:lx-source-links:v1:' + currentDataGeneration()
const originUrl = 'https://sources.example.org'

beforeEach(() => {
  activateDataIdentity({ generation: (++generation).toString(16).padStart(32, '0'), resetLegacy: true })
  window.localStorage.clear()
  vi.mocked(api).mockReset()
})

async function linked(input = url) {
  vi.mocked(api).mockResolvedValueOnce(input.includes('?') ? previous : shared)
  return importSourceURL(input, owner())
}

it('普通链接导入由服务端保存，新浏览器可以检查版本', async () => {
  const source = await linked()
  expect(api).toHaveBeenCalledWith(
    '/sources/import-url',
    expect.objectContaining({
      method: 'POST',
      body: JSON.stringify({ url }),
    }),
  )
  expect(window.localStorage.getItem(legacyKey())).toBeNull()
  expect(canCheckSourceUpdate(source)).toBe(true)
  vi.mocked(api).mockResolvedValueOnce({ ...summary, originUrl })
  const checked = await checkSourceUpdate(source, owner())
  expect(checked).toEqual({
    currentVersion: 'v1',
    remoteVersion: 'v2',
    originUrl,
  })
  expect(api).toHaveBeenLastCalledWith(
    '/sources/' + oldID + '/check-update',
    expect.objectContaining({
      method: 'POST',
      body: '{}',
    }),
  )
  expect(api).toHaveBeenCalledTimes(2)
  await expect(applySourceUpdate(source, { ...checked! }, owner())).rejects.toThrow('重新检查')
  expect(api).toHaveBeenCalledTimes(2)
})

it('带查询参数的链接仅留内存，重新检查仍使用完整链接', async () => {
  const privateURL = url + '?access=example'
  const source = await linked(privateURL)
  expect(canCheckSourceUpdate(source)).toBe(true)
  const stored = Object.entries(window.localStorage)
    .filter(([key]) => key.startsWith('melora:lx-source-links:'))
    .map(([, value]) => value)
  expect(stored).toEqual([])
  vi.mocked(api).mockResolvedValueOnce(null)
  await expect(checkSourceUpdate(source, owner())).resolves.toBeNull()
  expect(api).toHaveBeenLastCalledWith(
    '/sources/' + oldID + '/check-update',
    expect.objectContaining({
      body: JSON.stringify({ url: privateURL }),
    }),
  )
})

it.each(['ready', 'error'] as const)('临时链接在脚本状态 %s 时只移动到可用的新版本', async (status) => {
  await linked(url + '?access=example')
  vi.mocked(api).mockResolvedValueOnce(summary)
  const checked = await checkSourceUpdate(previous, owner())
  vi.mocked(api).mockResolvedValueOnce({ ...updated, status })
  if (status === 'ready') {
    await expect(applySourceUpdate(previous, checked!, owner())).resolves.toEqual(updated)
    expect(canCheckSourceUpdate(updated)).toBe(true)
    expect(canCheckSourceUpdate(previous)).toBe(false)
  } else {
    await expect(applySourceUpdate(previous, checked!, owner())).rejects.toThrow('原音源已保留')
    expect(canCheckSourceUpdate(previous)).toBe(true)
    expect(canCheckSourceUpdate(updated)).toBe(false)
  }
  expect(api).toHaveBeenCalledTimes(3)
  expect(api).toHaveBeenLastCalledWith(
    '/sources/' + oldID + '/apply-update',
    expect.objectContaining({ method: 'POST', body: JSON.stringify({ token }) }),
  )
})

it('历史链接参与一次检查，已迁移的链接从浏览器清理', async () => {
  const remaining = [nextID, 'https://mirror.example.org/next.js']
  window.localStorage.setItem(legacyKey(), JSON.stringify([[oldID, url], remaining]))
  expect(canCheckSourceUpdate(previous)).toBe(true)
  vi.mocked(api).mockResolvedValueOnce(null)
  await expect(checkSourceUpdate(previous, owner())).resolves.toBeNull()
  expect(api).toHaveBeenLastCalledWith(
    '/sources/' + oldID + '/check-update',
    expect.objectContaining({ body: JSON.stringify({ url }) }),
  )
  clearMigratedSourceLinks([shared, updated])
  expect(window.localStorage.getItem(legacyKey())).toBe(JSON.stringify([remaining]))
})

it('共享链接优先于浏览器遗留的普通链接', async () => {
  window.localStorage.setItem(legacyKey(), JSON.stringify([[oldID, url]]))
  vi.mocked(api).mockResolvedValueOnce({ ...summary, originUrl: 'https://mirror.example.org' })
  const result = await checkSourceUpdate(shared, owner())
  expect(result?.originUrl).toBe('https://mirror.example.org')
  expect(api).toHaveBeenLastCalledWith(
    '/sources/' + oldID + '/check-update',
    expect.objectContaining({ body: '{}' }),
  )
})

it('切换资料库后隐藏旧链接并丢弃已有确认', async () => {
  await linked(url + '?access=example')
  vi.mocked(api).mockResolvedValueOnce(summary)
  const checked = await checkSourceUpdate(previous, owner())
  activateDataIdentity({ generation: 'f'.repeat(32), resetLegacy: true })
  expect(canCheckSourceUpdate(previous)).toBe(false)
  await expect(applySourceUpdate(previous, checked!, owner())).rejects.toThrow('资料库')
  expect(api).toHaveBeenCalledTimes(2)
})
