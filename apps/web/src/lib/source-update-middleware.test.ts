// @vitest-environment node
import { createHash } from 'node:crypto'
import { EventEmitter } from 'node:events'
import type { IncomingMessage, ServerResponse } from 'node:http'
import { Readable } from 'node:stream'
import { expect, it, vi } from 'vitest'
import {
  inspectSourceUpdate,
  parseSourceUpdateURL,
  pickSourceAddress,
  sourceUpdateMiddleware,
} from '../../source-update-middleware.ts'

const url = 'https://scripts.example.org/stable.js'
const id = '1'.repeat(24)
const source = { id, version: '1.0' }

it('只解析公网标准端口并保持重定向的 HTTPS 安全级别', () => {
  expect(parseSourceUpdateURL(url).href).toBe(url)
  expect(parseSourceUpdateURL('/new.js', new URL(url)).href).toBe('https://scripts.example.org/new.js')
  for (const value of [
    'http://127.0.0.1/script.js',
    'http://192.168.1.1/script.js',
    'https://music.local/script.js',
    'https://scripts.example.org:8080/script.js',
    'https://a:b@scripts.example.org/script.js',
    'https://scripts.example.org/script.js#section',
  ])
    expect(() => parseSourceUpdateURL(value)).toThrow('公网')
  expect(() => parseSourceUpdateURL('http://scripts.example.org/next.js', new URL(url))).toThrow('公网')
})

it('混合 DNS 结果和宿主机自有公网地址不能用于联网', () => {
  const publicIP = { address: '1.1.1.1', family: 4 }
  const privateIP = { address: '10.0.0.2', family: 4 }
  expect(pickSourceAddress([publicIP], ['127.0.0.1'])).toEqual(publicIP)
  expect(() => pickSourceAddress([publicIP, privateIP], [])).toThrow('公网')
  expect(() => pickSourceAddress([publicIP], ['1.1.1.1'])).toThrow('公网')
  expect(() => pickSourceAddress([{ address: 'fd00::1', family: 6 }], [])).toThrow('公网')
  expect(() => pickSourceAddress([{ address: '::ffff:127.0.0.1', family: 6 }], [])).toThrow('公网')
})

it('检查内容大小与编码，SHA-256 与 Go 的 BOM 处理一致', () => {
  const code = '/*\n * @version 2.0\n */\nvoid 0'
  expect(inspectSourceUpdate(Buffer.from('\uFEFF' + code))).toEqual({
    content: '\uFEFF' + code,
    version: '2.0',
    digest: createHash('sha256').update(code).digest('hex'),
  })
  expect(() => inspectSourceUpdate(Buffer.alloc(512 * 1024 + 1, 65))).toThrow('512 KiB')
  expect(() => inspectSourceUpdate(Buffer.from([0xff]))).toThrow('UTF-8')
  expect(() => inspectSourceUpdate(Buffer.from('<html></html>'))).toThrow('网页')
})

function call(
  handle: ReturnType<typeof sourceUpdateMiddleware>,
  action: 'check-update' | 'read-update',
  body: unknown,
  { host = '127.0.0.1:5174', origin = 'http://127.0.0.1:5174', cookie = 'session=A' } = {},
) {
  const req = Object.assign(Readable.from([Buffer.from(JSON.stringify(body))]), {
    url: '/api/v1/sources/' + id + '/' + action,
    method: 'POST',
    socket: { remoteAddress: '127.0.0.1' },
    headers: { host, origin, cookie, 'content-type': 'application/json', 'sec-fetch-site': 'same-origin' },
  }) as unknown as IncomingMessage
  return new Promise<{ status: number; body: unknown }>((resolve, reject) => {
    let status: number
    const res = Object.assign(new EventEmitter(), {
      writeHead(value: number) {
        status = value
      },
      end(value: string) {
        resolve({ status, body: JSON.parse(value) })
      },
    }) as unknown as ServerResponse
    handle(req, res, () => reject(new Error('unexpected next')))
  })
}

it('检查阶段只返回摘要，只有同一会话取得确认串后可读取原候选脚本', async () => {
  const remote = inspectSourceUpdate(Buffer.from('/*\n * @version 2.0\n */\nvoid 0'))
  const findSource = vi.fn(async () => source)
  const fetchSource = vi.fn(async () => remote)
  const handle = sourceUpdateMiddleware({ findSource, fetchSource })
  const checked = await call(handle, 'check-update', { url })
  expect(checked).toEqual({
    status: 200,
    body: {
      token: expect.stringMatching(/^[a-f0-9]{48}$/),
      digest: remote.digest,
      currentVersion: '1.0',
      remoteVersion: '2.0',
    },
  })
  expect(findSource).toHaveBeenCalledWith(id, 'session=A', expect.anything())
  const { token } = checked.body as { token: string }
  expect((await call(handle, 'read-update', { token }, { cookie: 'session=B' })).status).toBe(409)
  const read = await call(handle, 'read-update', { token })
  expect(read).toEqual({ status: 200, body: { content: remote.content, digest: remote.digest } })
  expect(fetchSource).toHaveBeenCalledTimes(1)
})

it('跨站或缺少已安装音源的请求无法触发远端检查', async () => {
  const findSource = vi.fn(async () => undefined)
  const fetchSource = vi.fn()
  const handle = sourceUpdateMiddleware({ findSource, fetchSource })
  expect((await call(handle, 'check-update', { url }, { origin: 'https://other.example.org' })).status).toBe(
    403,
  )
  expect(findSource).not.toHaveBeenCalled()
  expect((await call(handle, 'check-update', { url })).status).toBe(404)
  expect(fetchSource).not.toHaveBeenCalled()
})

it('脚本版本文字相同但内容变化时仍返回更新，原始内容相同返回 null', async () => {
  const remote = inspectSourceUpdate(Buffer.from('/*\n * @version 1.0\n */\nvoid 0'))
  const fetchSource = vi.fn(async () => remote)
  const original = inspectSourceUpdate(Buffer.from('/*\n * @version 1.0\n */\nvoid 1'))
  const findSource = vi
    .fn()
    .mockResolvedValueOnce({ ...source, sha256: original.digest })
    .mockResolvedValueOnce({ ...source, sha256: remote.digest })
  const handle = sourceUpdateMiddleware({ findSource, fetchSource })
  expect((await call(handle, 'check-update', { url })).body).toMatchObject({
    currentVersion: '1.0',
    remoteVersion: '1.0',
  })
  expect(await call(handle, 'check-update', { url })).toEqual({ status: 200, body: null })
})
