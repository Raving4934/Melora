import { davRoot, normalizeDav, oldRecord, recordName, type DavConfig, type DavRequest } from './dav-address'
import { api } from './api'
import { davGenerationHeaders } from './dav-settings'

type DavResponse = { status: number; text: string }
export type Transport = (request: DavRequest, signal: AbortSignal) => Promise<DavResponse>
export function davTransport(generation: string, revision: string, testing = false): Transport {
  return ({ config, ...request }, signal) =>
    api<DavResponse>('/dav/relay', {
      method: 'POST',
      headers: davGenerationHeaders(generation),
      cache: 'no-store',
      redirect: 'error',
      signal,
      timeoutMs: 30_000,
      body: JSON.stringify({ ...request, revision, ...(testing ? { config } : {}) }),
    })
}
function failed(status: number): never {
  const hint =
    status === 401
      ? '请核对账号与应用密码'
      : status === 403
        ? '请检查文件夹读写权限'
        : status === 404
          ? '找不到目录，请检查服务器根地址'
          : status === 429
            ? '请求过于频繁，请稍后再试'
            : status >= 300 && status < 400
              ? '请填写重定向后的 WebDAV 地址'
              : '请核对服务器地址和权限'
  throw Object.assign(new Error('WebDAV ' + status + ' · ' + hint), { status })
}

export function parseDavListing(text: string, url: string) {
  const doc = new DOMParser().parseFromString(text, 'application/xml')
  const folder = new URL(url)
  const wanted = decodeURIComponent(folder.pathname).replace(/\/+$/, '')
  if (
    doc.doctype ||
    doc.documentElement.namespaceURI !== 'DAV:' ||
    doc.documentElement.localName !== 'multistatus'
  )
    throw new Error('服务器没有返回 WebDAV 目录，请核对地址')
  let exists = false
  const names = new Set<string>()
  for (const item of doc.getElementsByTagNameNS('DAV:', 'response')) {
    const href = item.getElementsByTagNameNS('DAV:', 'href')[0]?.textContent?.trim()
    if (!href) continue
    const entry = new URL(href, url)
    const path = decodeURIComponent(entry.pathname).replace(/\/+$/, '')
    if (path === wanted && item.getElementsByTagNameNS('DAV:', 'collection').length) exists = true
    if (!path.startsWith(wanted + '/')) continue
    const name = path.slice(wanted.length + 1)
    if (recordName.test(name) || name === oldRecord) names.add(name)
  }
  if (!exists) throw new Error('WebDAV 返回的目录与配置不符，请核对路径')
  return [...names]
}

export function davClient(config: DavConfig, signal: AbortSignal, request: Transport) {
  const normalized = normalizeDav(config)
  const root = davRoot(normalized)
  const send = (args: Omit<DavRequest, 'config'>) => {
    signal.throwIfAborted()
    return request({ ...args, config: normalized }, signal)
  }
  async function list(location: DavRequest['location'], depth: 0 | 1, allowMissing = false) {
    const { text, status } = await send({ location, method: 'PROPFIND', depth })
    if (allowMissing && status === 404) return null
    if (status !== 207) return failed(status)
    return parseDavListing(
      text,
      location === 'base' ? normalized.server : root + (location === 'records' ? 'records/' : ''),
    )
  }
  async function ensure(location: 'folder' | 'records') {
    if (await list(location, 0, true)) return
    if (location === 'records') await ensure('folder')
    const { status } = await send({ location, method: 'MKCOL' })
    if (status !== 201 && status !== 405) failed(status)
    await list(location, 0)
  }
  function records(location: 'folder' | 'records') {
    return {
      async listNames() {
        return (await list(location, 1)) ?? []
      },
      async read(name: string) {
        if (!recordName.test(name) && name !== oldRecord) throw new Error('无效的同步文件名')
        const { status, text } = await send({ location, method: 'GET', name })
        if (status === 404) return null
        return status === 200 ? text : failed(status)
      },
      async writeFile(name: string, body: string) {
        if (location !== 'records' || !recordName.test(name)) throw new Error('只能写入本设备记录')
        const { status } = await send({ location, method: 'PUT', name, body })
        if (![200, 201, 204].includes(status)) failed(status)
      },
    }
  }
  return {
    test: async () => {
      await list('base', 0)
    },
    ensure: () => ensure('records'),
    files: records('records'),
    legacy: records('folder'),
  }
}
