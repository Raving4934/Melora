import { createHash, randomBytes } from 'node:crypto'
import { lookup } from 'node:dns/promises'
import { request as httpRequest, type IncomingMessage, type ServerResponse } from 'node:http'
import { request as httpsRequest } from 'node:https'
import { BlockList, isIP, type LookupFunction } from 'node:net'
import { networkInterfaces } from 'node:os'
import type { Connect } from 'vite'
import { desktopUserAgent } from './user-agent.ts'

const maxScriptBytes = 512 * 1024
const maxURLBytes = 8192
const updatePath = /^\/api\/v1\/sources\/([a-f0-9]{24})\/(check-update|read-update)$/
const goSourcesURL = 'http://127.0.0.1:3780/api/v1/sources'
const updateLifetime = 5 * 60_000
const tokenLimit = 24

class UpdateError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
  ) {
    super(message)
  }
}

const rejectURL = () =>
  new UpdateError(400, 'invalid_source_url', '仅支持不含凭据、片段或非标准端口的公网 HTTP/HTTPS 音源链接')
const unavailable = () =>
  new UpdateError(422, 'source_url_fetch_failed', '无法读取在线音源，请检查原链接是否可访问')
const tooLarge = () => new UpdateError(413, 'source_too_large', '在线音源最大 512 KiB')

// 与 Go 音源入口一样，只接受标准 HTTP(S) 端口的公网地址，并验证 DNS 与实际连接。
const blocked = new BlockList()
for (const prefix of [
  '0.0.0.0/8',
  '10.0.0.0/8',
  '100.64.0.0/10',
  '127.0.0.0/8',
  '168.63.129.16/32',
  '169.254.0.0/16',
  '172.16.0.0/12',
  '192.0.0.0/24',
  '192.0.2.0/24',
  '192.31.196.0/24',
  '192.52.193.0/24',
  '192.88.99.0/24',
  '192.168.0.0/16',
  '192.175.48.0/24',
  '198.18.0.0/15',
  '198.51.100.0/24',
  '203.0.113.0/24',
  '224.0.0.0/4',
  '240.0.0.0/4',
  '2001::/23',
  '2001:db8::/32',
  '2002::/16',
  '2620:4f:8000::/48',
  '3ffe::/16',
  '3fff::/20',
]) {
  const [address, bits] = prefix.split('/') as [string, string]
  blocked.addSubnet(address, Number(bits), address.includes(':') ? 'ipv6' : 'ipv4')
}
const globalV6 = new BlockList()
globalV6.addSubnet('2000::', 3, 'ipv6')

export function isPublicSourceAddress(address: string) {
  if (address.includes('%')) return false
  const family = isIP(address)
  if (family === 4) return !blocked.check(address, 'ipv4')
  return family === 6 && globalV6.check(address, 'ipv6') && !blocked.check(address, 'ipv6')
}

function hostname(url: URL) {
  return url.hostname.replace(/(^\[|\]$|\.$)/g, '')
}

export function parseSourceUpdateURL(raw: string, from?: URL) {
  let url: URL
  try {
    if (
      Buffer.byteLength(raw) > maxURLBytes ||
      /[\\\u0000-\u0020#]/.test(raw) ||
      (!from && !/^https?:\/\//i.test(raw))
    )
      throw new Error()
    url = new URL(raw, from)
  } catch {
    throw rejectURL()
  }
  if (
    !['http:', 'https:'].includes(url.protocol) ||
    url.username ||
    url.password ||
    url.port ||
    url.hash ||
    (from?.protocol === 'https:' && url.protocol !== 'https:') ||
    Buffer.byteLength(url.href) > maxURLBytes
  )
    throw rejectURL()
  const host = hostname(url)
  if (isIP(host)) {
    if (!isPublicSourceAddress(host)) throw rejectURL()
  } else if (
    host.length > 253 ||
    !host.includes('.') ||
    /\.(?:local|localhost|internal|home\.arpa)$/.test(host) ||
    !host.split('.').every((part) => /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(part))
  )
    throw rejectURL()
  return url
}

type SourceAddress = { address: string; family: number }
export function pickSourceAddress(entries: readonly SourceAddress[], localIPs: readonly string[]) {
  const local = new BlockList()
  for (const address of localIPs) {
    const normalized = address.split('%')[0]!
    const family = isIP(normalized)
    if (family) local.addAddress(normalized, family === 4 ? 'ipv4' : 'ipv6')
  }
  if (
    !entries.length ||
    entries.length > 64 ||
    entries.some(
      ({ address, family }) =>
        isIP(address) !== family ||
        !isPublicSourceAddress(address) ||
        local.check(address, family === 4 ? 'ipv4' : 'ipv6'),
    )
  )
    throw rejectURL()
  return entries[0]!
}

async function pinAddress(url: URL, signal: AbortSignal) {
  const host = hostname(url)
  const family = isIP(host)
  const addresses = family
    ? [{ address: host, family }]
    : await lookup(host, { all: true, order: 'verbatim' })
  signal.throwIfAborted()
  const local = Object.values(networkInterfaces()).flatMap((rows) => (rows ?? []).map((item) => item.address))
  return pickSourceAddress(addresses, local)
}

function pinnedGet(url: URL, target: SourceAddress, signal: AbortSignal) {
  return new Promise<IncomingMessage>((resolve, reject) => {
    const pin: LookupFunction = (_hostname, options, callback) => {
      if (options.all) callback(null, [target])
      else callback(null, target.address, target.family)
    }
    const request = url.protocol === 'https:' ? httpsRequest : httpRequest
    const remote = request(
      url,
      {
        lookup: pin,
        agent: false,
        family: target.family,
        maxHeaderSize: 64 * 1024,
        minVersion: 'TLSv1.2',
        signal,
        headers: {
          Accept: 'application/javascript, text/javascript, */*;q=0.8',
          'Accept-Encoding': 'identity',
          'User-Agent': desktopUserAgent,
        },
      },
      resolve,
    )
    remote.on('error', reject)
    remote.end()
  })
}

export function inspectSourceUpdate(body: Buffer, contentType = '') {
  if (!body.length) throw new UpdateError(400, 'invalid_source_url_content', '在线音源内容为空')
  if (body.length > maxScriptBytes) throw tooLarge()
  const normalized = body.subarray(body.subarray(0, 3).equals(Buffer.from([0xef, 0xbb, 0xbf])) ? 3 : 0)
  let content: string
  try {
    content = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(body)
  } catch {
    throw new UpdateError(400, 'invalid_source_url_content', '在线音源不是有效的 UTF-8 JavaScript 文件')
  }
  if (
    /^(text\/html|application\/xhtml\+xml)(?:\s*;|$)/i.test(contentType) ||
    /^\s*<(?:!doctype\s+html|html|head|body)\b/i.test(content)
  )
    throw new UpdateError(400, 'invalid_source_url_content', '链接返回的是网页，请使用 JS 原始文件链接')
  if (!content.trim() || content.includes('\0'))
    throw new UpdateError(400, 'invalid_source_url_content', '在线音源不是有效的 UTF-8 JavaScript 文件')
  const header = normalized
    .subarray(0, 8192)
    .toString()
    .match(/^\s*\*?\s*@version[ \t]+([^\r\n]*)/m)
  const version = Array.from((header?.[1] || '').replace(/[\p{Cc}\p{Cf}]/gu, ' ').trim())
    .slice(0, 40)
    .join('')
  return { content, version, digest: createHash('sha256').update(normalized).digest('hex') }
}

async function fetchSourceUpdate(raw: string, signal: AbortSignal) {
  let url = parseSourceUpdateURL(raw)
  for (let turn = 0; turn < 4; turn++) {
    const address = await pinAddress(url, signal)
    const res = await pinnedGet(url, address, signal)
    const status = res.statusCode || 0
    if ([301, 302, 303, 307, 308].includes(status)) {
      res.destroy()
      if (!res.headers.location || turn === 3) throw unavailable()
      url = parseSourceUpdateURL(res.headers.location, url)
      continue
    }
    if (status < 200 || status >= 300 || !['', 'identity'].includes(res.headers['content-encoding'] || '')) {
      res.destroy()
      throw unavailable()
    }
    if (Number(res.headers['content-length']) > maxScriptBytes) {
      res.destroy()
      throw tooLarge()
    }
    const chunks: Buffer[] = []
    let length = 0
    for await (const chunk of res) {
      length += chunk.length
      if (length > maxScriptBytes) throw tooLarge()
      chunks.push(chunk)
    }
    return inspectSourceUpdate(Buffer.concat(chunks, length), res.headers['content-type'])
  }
  throw unavailable()
}

type InstalledSource = { id: string; version?: string; sha256?: string }
type Candidate = { owner: string; id: string; content: string; digest: string; expires: number }
type UpdateHandlers = {
  findSource: (id: string, cookie: string, signal: AbortSignal) => Promise<InstalledSource | undefined>
  fetchSource: typeof fetchSourceUpdate
}

async function findSource(id: string, cookie: string, signal: AbortSignal) {
  // 用户原会话只带给 Go 的固定回环地址，绝不带到脚本服务器。
  const response = await fetch(goSourcesURL, {
    signal,
    headers: cookie ? { Cookie: cookie } : {},
    redirect: 'error',
  })
  if (response.status === 401 || response.status === 403) {
    await response.body?.cancel()
    throw new UpdateError(response.status, 'authentication_required', '请先登录后再检查音源更新')
  }
  if (!response.ok) {
    await response.body?.cancel()
    throw new UpdateError(503, 'source_unavailable', '暂时无法读取已安装音源，请稍后重试')
  }
  const state = (await response.json()) as { items?: InstalledSource[] }
  return state.items?.find((source) => source.id === id)
}

function writeJSON(res: ServerResponse, status: number, body: unknown) {
  res.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' })
  res.end(JSON.stringify(body))
}

async function readBody(req: IncomingMessage) {
  const chunks: Buffer[] = []
  let length = 0
  for await (const chunk of req) {
    length += chunk.length
    if (length > 16_384) throw new UpdateError(413, 'request_too_large', '更新请求过大')
    chunks.push(chunk)
  }
  try {
    const body = JSON.parse(Buffer.concat(chunks, length).toString('utf8'))
    if (body && typeof body === 'object' && !Array.isArray(body))
      return body as { url?: unknown; token?: unknown }
  } catch {
    // 请求格式由调用点统一报告。
  }
  throw new UpdateError(400, 'invalid_request', '更新请求格式无效')
}

export function sourceUpdateMiddleware(
  handlers: UpdateHandlers = { findSource, fetchSource: fetchSourceUpdate },
): Connect.NextHandleFunction {
  const candidates = new Map<string, Candidate>()
  let checking = 0
  return (req, res, next) => {
    const match = updatePath.exec(req.url || '')
    if (!match) {
      next()
      return
    }
    const host = req.headers.host || ''
    if (
      req.method !== 'POST' ||
      req.headers['content-type'] !== 'application/json' ||
      !['127.0.0.1', '::1', '::ffff:127.0.0.1'].includes(req.socket.remoteAddress || '') ||
      !/^(127\.0\.0\.1|localhost|\[::1\]):[0-9]+$/.test(host) ||
      req.headers.origin !== 'http://' + host ||
      req.headers['sec-fetch-site'] !== 'same-origin'
    ) {
      writeJSON(res, 403, { error: { code: 'invalid_origin', message: '请从本机的乐屿预览页面发起检查' } })
      return
    }
    const id = match[1]!
    const action = match[2]
    const owner = createHash('sha256')
      .update(host + '\0' + (req.headers.cookie || ''))
      .digest('hex')
    const cancel = new AbortController()
    const timeout = setTimeout(() => cancel.abort(), 15_000)
    res.once('close', () => cancel.abort())
    void (async () => {
      try {
        const body = await readBody(req)
        const source = await handlers.findSource(id, req.headers.cookie || '', cancel.signal)
        cancel.signal.throwIfAborted()
        if (!source) throw new UpdateError(404, 'source_missing', '原音源已移除，请刷新音源列表')

        const now = Date.now()
        for (const [token, candidate] of candidates) if (candidate.expires <= now) candidates.delete(token)
        if (action === 'read-update') {
          const candidate = typeof body.token === 'string' && candidates.get(body.token)
          if (!candidate || candidate.owner !== owner || candidate.id !== id)
            throw new UpdateError(409, 'source_update_expired', '更新确认已过期，请重新检查')
          writeJSON(res, 200, { content: candidate.content, digest: candidate.digest })
          return
        }
        if (typeof body.url !== 'string') throw rejectURL()
        if (checking >= 3) throw new UpdateError(429, 'source_update_busy', '检查中的音源过多，请稍后重试')
        checking++
        let remote: Awaited<ReturnType<typeof fetchSourceUpdate>>
        try {
          remote = await handlers.fetchSource(body.url, cancel.signal)
        } finally {
          checking--
        }
        cancel.signal.throwIfAborted()
        if (source.sha256 ? source.sha256 === remote.digest : id === remote.digest.slice(0, 24)) {
          writeJSON(res, 200, null)
          return
        }
        const token = randomBytes(24).toString('hex')
        if (candidates.size >= tokenLimit) candidates.delete(candidates.keys().next().value!)
        candidates.set(token, {
          owner,
          id,
          content: remote.content,
          digest: remote.digest,
          expires: Date.now() + updateLifetime,
        })
        writeJSON(res, 200, {
          token,
          digest: remote.digest,
          currentVersion: source.version || '',
          remoteVersion: remote.version,
        })
      } catch (cause) {
        if (res.destroyed || res.headersSent) return
        const failure = cancel.signal.aborted
          ? new UpdateError(504, 'source_update_timeout', '检查更新超时，请稍后重试')
          : cause instanceof UpdateError
            ? cause
            : unavailable()
        writeJSON(res, failure.status, { error: { code: failure.code, message: failure.message } })
      } finally {
        clearTimeout(timeout)
      }
    })()
  }
}

export function registerSourceUpdates({ middlewares }: { middlewares: Connect.Server }) {
  middlewares.use(sourceUpdateMiddleware())
}
