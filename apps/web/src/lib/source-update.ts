import { api, idPath } from './api'
import { currentDataGeneration, currentDataSignal } from './data-identity'
import type { LXSource, SourcesState } from './source-types'

export interface SourceUpdate {
  readonly currentVersion: string
  readonly remoteVersion: string
  readonly originUrl: string
}

type PendingUpdate = {
  id: string
  token: string
  digest: string
  url: string
  dataOwner: AbortSignal
}

const linkLimit = 20
const maxURLBytes = 8192
const sourceID = /^[a-f0-9]{24}$/
const pendingUpdates = new WeakMap<SourceUpdate, PendingUpdate>()
const applying = new WeakSet<SourceUpdate>()
let inMemory: { key: string; entries: Map<string, string>; memoryOnly: boolean } | undefined

function urlValue(input: string) {
  const value = input.trim()
  try {
    const parsed = new URL(value)
    if (
      !['http:', 'https:'].includes(parsed.protocol) ||
      !/^https?:\/\//i.test(value) ||
      /[\\\u0000-\u0020#]/.test(value) ||
      parsed.username ||
      parsed.password ||
      parsed.port ||
      new TextEncoder().encode(value).length > maxURLBytes
    )
      throw new Error()
    return value
  } catch {
    throw new Error('请输入不含凭据、片段或非标准端口的公网 HTTP/HTTPS 音源链接')
  }
}

function linkKey() {
  return 'melora:lx-source-links:v1:' + (currentDataGeneration() || 'local')
}

function readLinks(key: string) {
  const temporary = inMemory?.key === key ? inMemory : undefined
  const entries = new Map(temporary?.entries)
  if (temporary?.memoryOnly) return entries
  try {
    const stored = window.localStorage.getItem(key)
    if (!stored || stored.length > linkLimit * (maxURLBytes + 64)) return entries
    const rows = JSON.parse(stored)
    if (!Array.isArray(rows)) return entries
    for (const row of rows.slice(-linkLimit)) {
      if (
        !Array.isArray(row) ||
        typeof row[0] !== 'string' ||
        !sourceID.test(row[0]) ||
        typeof row[1] !== 'string'
      )
        continue
      try {
        const url = urlValue(row[1])
        if (!entries.has(row[0]) && !url.includes('?')) entries.set(row[0], url)
      } catch {
        // 忽略已损坏的单条记录。
      }
    }
  } catch {
    // 浏览器无法使用持久存储时保留当前窗口内的记录。
  }
  return entries
}

function writeLinks(key: string, entries: Map<string, string>) {
  const rows = [...entries].slice(-linkLimit)
  try {
    // 查询参数可能携带临时访问凭据。只让当页更新检查复用这类链接。
    window.localStorage.setItem(key, JSON.stringify(rows.filter(([, url]) => !url.includes('?'))))
    inMemory = { key, entries: new Map(rows.filter(([, url]) => url.includes('?'))), memoryOnly: false }
  } catch {
    inMemory = { key, entries: new Map(rows), memoryOnly: true }
  }
}

function rememberLink(id: string, url: string, previousID = id) {
  if (!sourceID.test(id)) return
  const key = linkKey()
  const entries = readLinks(key)
  entries.delete(previousID)
  entries.delete(id)
  entries.set(id, url)
  writeLinks(key, entries)
}

function requireOwner(owner: AbortSignal, dataOwner: AbortSignal) {
  owner.throwIfAborted()
  dataOwner.throwIfAborted()
}

export function sourceUpdateURL(id: string): string | undefined {
  const url = readLinks(linkKey()).get(id)
  return url && new URL(url).origin
}

export function forgetSourceUpdateURL(id: string) {
  const key = linkKey()
  const entries = readLinks(key)
  if (entries.delete(id)) writeLinks(key, entries)
}

export async function importSourceURL(input: string, owner: AbortSignal) {
  const url = urlValue(input)
  const dataOwner = currentDataSignal()
  const result = await api<LXSource>('/sources/import-url', {
    method: 'POST',
    body: JSON.stringify({ url }),
    signal: owner,
    timeoutMs: 20_000,
  })
  requireOwner(owner, dataOwner)
  rememberLink(result.id, url)
  return result
}

export async function checkSourceUpdate(sourceId: string, owner: AbortSignal): Promise<SourceUpdate | null> {
  const dataOwner = currentDataSignal()
  const url = readLinks(linkKey()).get(sourceId)
  if (!url) throw new Error('此音源没有可检查的原始链接')
  const result = await api<{
    currentVersion: string
    remoteVersion: string
    token: string
    digest: string
  } | null>('/sources/' + idPath(sourceId) + '/check-update', {
    method: 'POST',
    body: JSON.stringify({ url }),
    signal: owner,
    timeoutMs: 18_000,
  })
  requireOwner(owner, dataOwner)
  if (!result) return null
  if (
    typeof result.currentVersion !== 'string' ||
    typeof result.remoteVersion !== 'string' ||
    !/^[a-f0-9]{48}$/.test(result.token) ||
    !/^[a-f0-9]{64}$/.test(result.digest)
  )
    throw new Error('更新检查结果无效，请重试')
  const update: SourceUpdate = Object.freeze({
    currentVersion: result.currentVersion,
    remoteVersion: result.remoteVersion,
    originUrl: new URL(url).origin,
  })
  pendingUpdates.set(update, { id: sourceId, token: result.token, digest: result.digest, url, dataOwner })
  return update
}

export async function applySourceUpdate(
  sourceId: string,
  update: SourceUpdate,
  owner: AbortSignal,
): Promise<LXSource> {
  const pending = pendingUpdates.get(update)
  if (
    !pending ||
    pending.id !== sourceId ||
    pending.dataOwner.aborted ||
    readLinks(linkKey()).get(sourceId) !== pending.url
  )
    throw new Error('音源链接或资料库已变化，请重新检查更新')
  if (applying.has(update)) throw new Error('正在应用此音源的更新')
  applying.add(update)
  const path = '/sources/' + idPath(sourceId)
  try {
    const before = await api<SourcesState>('/sources', { signal: owner })
    requireOwner(owner, pending.dataOwner)
    const previous = before.items.find((source) => source.id === sourceId)
    if (!previous) throw new Error('原音源已移除，请重新检查更新')
    const candidate = await api<{ content: string; digest: string }>(path + '/read-update', {
      method: 'POST',
      body: JSON.stringify({ token: pending.token }),
      signal: owner,
    })
    requireOwner(owner, pending.dataOwner)
    if (candidate?.digest !== pending.digest || typeof candidate.content !== 'string')
      throw new Error('更新脚本已变化，请重新检查更新')
    const upload = new FormData()
    upload.append('file', new File([candidate.content], previous.filename, { type: 'text/javascript' }))
    const installed = await api<LXSource>('/sources/import', {
      method: 'POST',
      body: upload,
      signal: owner,
      timeoutMs: 20_000,
    })
    requireOwner(owner, pending.dataOwner)
    if (installed?.id !== pending.digest.slice(0, 24))
      throw new Error('服务器返回的音源校验不匹配，请重新检查')
    if (installed.status !== 'ready') throw new Error('新版脚本未通过初始化，原音源已保留')
    const after = await api<SourcesState>('/sources', { signal: owner })
    requireOwner(owner, pending.dataOwner)
    if (after.activeSourceId === sourceId) {
      await api('/sources/active', {
        method: 'PUT',
        body: JSON.stringify({ id: installed.id }),
        signal: owner,
      })
      requireOwner(owner, pending.dataOwner)
    }
    pendingUpdates.delete(update)
    // 链接若被另一页面更新，保留它的选择，仍能从新版音源继续检查当前链接。
    if (readLinks(linkKey()).get(sourceId) === pending.url) rememberLink(installed.id, pending.url, sourceId)
    return installed
  } finally {
    applying.delete(update)
  }
}
