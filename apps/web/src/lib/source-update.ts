import { api, idPath } from './api'
import { currentDataGeneration, currentDataSignal } from './data-identity'
import type { LXSource } from './source-types'

export interface SourceUpdate {
  readonly currentVersion: string
  readonly remoteVersion: string
  readonly originUrl: string
}

type UpdateTarget = Pick<LXSource, 'id' | 'canCheckUpdate'>

type PendingUpdate = {
  id: string
  token: string
  digest: string
  url?: string
  dataOwner: AbortSignal
}

const linkLimit = 20
const maxURLBytes = 8192
const sourceID = /^[a-f0-9]{24}$/
const pendingUpdates = new WeakMap<SourceUpdate, PendingUpdate>()
const applying = new WeakSet<SourceUpdate>()
let temporary: { owner: AbortSignal; entries: Map<string, string> } | undefined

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

function legacyLinkKey() {
  return 'melora:lx-source-links:v1:' + (currentDataGeneration() || 'local')
}

function readLegacyLinks(key: string) {
  const entries = new Map<string, string>()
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
    // 浏览器可能阻止读取站点存储。
  }
  return entries
}

function clearLegacyLinks(ids: string[]) {
  if (!ids.length) return
  const key = legacyLinkKey()
  const entries = readLegacyLinks(key)
  const count = entries.size
  for (const id of ids) entries.delete(id)
  if (entries.size === count) return
  try {
    if (entries.size) window.localStorage.setItem(key, JSON.stringify([...entries]))
    else window.localStorage.removeItem(key)
  } catch {
    // 共享链接已经可用。浏览器允许时再清理已迁移的副本。
  }
}

function temporaryLinks() {
  const owner = currentDataSignal()
  if (temporary?.owner !== owner) temporary = { owner, entries: new Map() }
  return temporary.entries
}

function rememberTemporaryLink(id: string, url: string) {
  if (!sourceID.test(id)) return
  const entries = temporaryLinks()
  entries.delete(id)
  entries.set(id, url)
  if (entries.size > linkLimit) entries.delete(entries.keys().next().value!)
}

function localLink(source: UpdateTarget) {
  return (
    temporaryLinks().get(source.id) ??
    (source.canCheckUpdate ? undefined : readLegacyLinks(legacyLinkKey()).get(source.id))
  )
}

function requireOwner(owner: AbortSignal, dataOwner: AbortSignal) {
  owner.throwIfAborted()
  dataOwner.throwIfAborted()
}

export function canCheckSourceUpdate(source: UpdateTarget) {
  return source.canCheckUpdate === true || !!localLink(source)
}

export function clearMigratedSourceLinks(sources: UpdateTarget[]) {
  clearLegacyLinks(sources.filter((source) => source.canCheckUpdate).map(({ id }) => id))
}

export function forgetSourceUpdateURL(id: string) {
  temporaryLinks().delete(id)
  clearLegacyLinks([id])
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
  if (url.includes('?')) rememberTemporaryLink(result.id, url)
  else if (result.canCheckUpdate) forgetSourceUpdateURL(result.id)
  return result
}

export async function checkSourceUpdate(
  source: UpdateTarget,
  owner: AbortSignal,
): Promise<SourceUpdate | null> {
  const dataOwner = currentDataSignal()
  const url = localLink(source)
  if (!url && !source.canCheckUpdate) throw new Error('此音源没有可检查的原始链接')
  const result = await api<{
    currentVersion: string
    remoteVersion: string
    token: string
    digest: string
    originUrl?: string
  } | null>('/sources/' + idPath(source.id) + '/check-update', {
    method: 'POST',
    body: JSON.stringify({ url }),
    signal: owner,
    timeoutMs: 18_000,
  })
  requireOwner(owner, dataOwner)
  if (!result) return null
  const checkedURL = result.originUrl ?? url
  if (
    typeof checkedURL !== 'string' ||
    typeof result.currentVersion !== 'string' ||
    typeof result.remoteVersion !== 'string' ||
    !/^[a-f0-9]{48}$/.test(result.token) ||
    !/^[a-f0-9]{64}$/.test(result.digest)
  )
    throw new Error('更新检查结果无效，请重试')
  const update: SourceUpdate = Object.freeze({
    currentVersion: result.currentVersion,
    remoteVersion: result.remoteVersion,
    originUrl: new URL(urlValue(checkedURL)).origin,
  })
  pendingUpdates.set(update, { id: source.id, token: result.token, digest: result.digest, url, dataOwner })
  return update
}

export async function applySourceUpdate(
  source: UpdateTarget,
  update: SourceUpdate,
  owner: AbortSignal,
): Promise<LXSource> {
  const pending = pendingUpdates.get(update)
  if (!pending || pending.id !== source.id || pending.dataOwner.aborted || localLink(source) !== pending.url)
    throw new Error('音源链接或资料库已变化，请重新检查更新')
  if (applying.has(update)) throw new Error('正在应用此音源的更新')
  applying.add(update)
  const path = '/sources/' + idPath(source.id)
  try {
    const installed = await api<LXSource>(path + '/apply-update', {
      method: 'POST',
      body: JSON.stringify({ token: pending.token }),
      signal: owner,
      timeoutMs: 20_000,
    })
    requireOwner(owner, pending.dataOwner)
    if (installed?.id !== pending.digest.slice(0, 24))
      throw new Error('服务器返回的音源校验不匹配，请重新检查')
    if (installed.status !== 'ready') throw new Error('新版脚本未通过初始化，原音源已保留')
    pendingUpdates.delete(update)
    if (pending.url && localLink(source) === pending.url) {
      forgetSourceUpdateURL(source.id)
      if (pending.url.includes('?')) rememberTemporaryLink(installed.id, pending.url)
    }
    return installed
  } finally {
    applying.delete(update)
  }
}
