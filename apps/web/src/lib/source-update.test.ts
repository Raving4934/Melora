import { beforeEach, expect, it, vi } from 'vitest'
import { api } from './api'
import { activateDataIdentity } from './data-identity'
import { applySourceUpdate, checkSourceUpdate, importSourceURL, sourceUpdateURL } from './source-update'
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
const active = { activeSourceId: oldID, items: [previous] }
const updated: LXSource = { ...previous, allowHTTPHosts: [], id: nextID, version: 'v2' }
const summary = { currentVersion: 'v1', remoteVersion: 'v2', digest: nextDigest, token }
let generation = 0
const owner = () => new AbortController().signal

beforeEach(() => {
  activateDataIdentity({ generation: (++generation).toString(16).padStart(32, '0'), resetLegacy: true })
  window.localStorage.clear()
  vi.mocked(api).mockReset()
})

async function linked(input = url) {
  vi.mocked(api).mockResolvedValueOnce(previous)
  return importSourceURL(input, owner())
}

it('网链导入继续使用 Go 的原有接口，随后检查只向用户返回版本和站点', async () => {
  await linked()
  expect(api).toHaveBeenCalledWith(
    '/sources/import-url',
    expect.objectContaining({
      method: 'POST',
      body: JSON.stringify({ url }),
    }),
  )
  vi.mocked(api).mockResolvedValueOnce(summary)
  const checked = await checkSourceUpdate(oldID, owner())
  expect(checked).toEqual({
    currentVersion: 'v1',
    remoteVersion: 'v2',
    originUrl: 'https://sources.example.org',
  })
  expect(api).toHaveBeenLastCalledWith(
    '/sources/' + oldID + '/check-update',
    expect.objectContaining({
      method: 'POST',
      body: JSON.stringify({ url }),
    }),
  )
  expect(api).toHaveBeenCalledTimes(2)
  await expect(applySourceUpdate(oldID, { ...checked! }, owner())).rejects.toThrow('重新检查')
  expect(api).toHaveBeenCalledTimes(2)
})

it('带查询参数的链接仅留内存，重新检查仍使用完整链接', async () => {
  const privateURL = url + '?access=example'
  await linked(privateURL)
  expect(sourceUpdateURL(oldID)).toBe('https://sources.example.org')
  const stored = Object.entries(window.localStorage)
    .filter(([key]) => key.startsWith('melora:lx-source-links:'))
    .map(([, value]) => value)
  expect(stored).toEqual(['[]'])
  vi.mocked(api).mockResolvedValueOnce(null)
  await expect(checkSourceUpdate(oldID, owner())).resolves.toBeNull()
  expect(api).toHaveBeenLastCalledWith(
    '/sources/' + oldID + '/check-update',
    expect.objectContaining({
      body: JSON.stringify({ url: privateURL }),
    }),
  )
})

it.each(['ready', 'error'] as const)('确认后导入 %s 新版，只有新版就绪才切换当前音源', async (status) => {
  await linked()
  vi.mocked(api).mockResolvedValueOnce(summary)
  const checked = await checkSourceUpdate(oldID, owner())
  vi.mocked(api)
    .mockResolvedValueOnce(active)
    .mockResolvedValueOnce({ content: '// v2', digest: nextDigest })
    .mockResolvedValueOnce({ ...updated, status })
  if (status === 'ready') {
    vi.mocked(api).mockResolvedValueOnce(active).mockResolvedValueOnce({ activeSourceId: nextID })
    await expect(applySourceUpdate(oldID, checked!, owner())).resolves.toEqual(updated)
    expect(api).toHaveBeenLastCalledWith(
      '/sources/active',
      expect.objectContaining({
        method: 'PUT',
        body: JSON.stringify({ id: nextID }),
      }),
    )
    expect(sourceUpdateURL(nextID)).toBe('https://sources.example.org')
    expect(sourceUpdateURL(oldID)).toBeUndefined()
  } else {
    await expect(applySourceUpdate(oldID, checked!, owner())).rejects.toThrow('原音源已保留')
    expect(vi.mocked(api).mock.calls.every(([path]) => path !== '/sources/active')).toBe(true)
    expect(sourceUpdateURL(oldID)).toBe('https://sources.example.org')
  }
  const data = vi.mocked(api).mock.calls.find(([path]) => path === '/sources/import')?.[1]?.body as FormData
  expect(data.get('file')).toMatchObject({ name: previous.filename })
  expect(data.has('allowHTTPHosts')).toBe(false)
  expect(vi.mocked(api).mock.calls.every(([, init]) => init?.method !== 'DELETE')).toBe(true)
})

it('切换资料库后隐藏旧链接并丢弃已有确认', async () => {
  await linked()
  vi.mocked(api).mockResolvedValueOnce(summary)
  const checked = await checkSourceUpdate(oldID, owner())
  activateDataIdentity({ generation: 'f'.repeat(32), resetLegacy: true })
  expect(sourceUpdateURL(oldID)).toBeUndefined()
  await expect(applySourceUpdate(oldID, checked!, owner())).rejects.toThrow('资料库')
  expect(api).toHaveBeenCalledTimes(2)
})
