import { it, expect, vi, afterEach } from 'vitest'
import { normalizeDav, type DavConfig, type DavRequest } from './dav-address'
import { davClient, davTransport, parseDavListing } from './dav-client'
const config: DavConfig = {
  server: 'https://dav.example/dav',
  folder: '乐屿',
  account: 'sample',
  password: '',
}
const listing = (path: string, names: string[] = []) => `<d:multistatus xmlns:d="DAV:">
 <d:response><d:href>${path}</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>
 ${names.map((h) => '<d:response><d:href>' + h + '</d:href></d:response>').join('')}
 </d:multistatus>`
const name = 'melora-records-v2-12345678-1234-1234-1234-123456789123-7-' + 'f'.repeat(64) + '.json'
afterEach(() => vi.unstubAllGlobals())
it('只读取指定目录中有效记录名，忽略嵌套和其它内容', () => {
  const root = '/dav/%E4%B9%90%E5%B1%BF/records/'
  expect(
    parseDavListing(
      listing(root, [
        root + name,
        root + name,
        root + 'child/' + name,
        root + 'other.json',
        '/unrelated/' + name,
      ]),
      'https://dav.example' + root,
    ),
  ).toEqual([name])
  expect(() => parseDavListing('<html></html>', 'https://dav.example')).toThrow()
  expect(() => parseDavListing(listing('/other/'), 'https://dav.example/dav/')).toThrow()
})
it('测试连接只读，首次同步按安卓版目录逐级创建并复查', async () => {
  const created = new Set<string>()
  const transport = vi.fn(async (req: DavRequest) => {
    if (req.method === 'MKCOL') {
      created.add(req.location)
      return { status: 201, text: '' }
    }
    if (req.location !== 'base' && !created.has(req.location)) return { status: 404, text: '' }
    return {
      status: 207,
      text: listing(
        '/dav/' + (req.location === 'base' ? '' : '乐屿/' + (req.location === 'records' ? 'records/' : '')),
      ),
    }
  })
  const client = davClient(config, new AbortController().signal, transport)
  await client.test()
  expect(created.size).toBe(0)
  await client.ensure()
  expect([...created]).toEqual(['folder', 'records'])
  await expect(client.legacy.writeFile(name, 'data')).rejects.toThrow()
})
it('拒绝带凭据的地址、不合法目录和公网明文地址，401 不当作空资料库', async () => {
  for (const bad of [
    { folder: '..' },
    { server: 'https://someone@example.com' },
    { server: 'http://example.org' },
    { server: 'https://example.com/?token=bad' },
  ]) {
    expect(() => normalizeDav({ ...config, ...bad })).toThrow()
  }
  const client = davClient(config, new AbortController().signal, async () => ({ status: 401, text: '' }))
  await expect(client.ensure()).rejects.toThrow('401')
})
it('已有连接请求只传代际和版本，测试时才提交用户填写的配置', async () => {
  const upstream = vi.fn(async (_url: string, _options: RequestInit) =>
    Response.json({ status: 207, text: listing('/dav/') }),
  )
  vi.stubGlobal('fetch', upstream)
  const generation = 'a'.repeat(32)
  const signal = new AbortController().signal
  const profile = { ...config, password: 'test-only-secret' }
  await davClient(profile, signal, davTransport(generation, 'revision')).test()
  await davClient(profile, signal, davTransport(generation, 'revision', true)).test()
  const [normal, testing] = upstream.mock.calls
  expect(normal![0]).toMatch(/\/api\/v1\/dav\/relay$/)
  expect(new Headers(normal![1].headers).get('X-Melora-Data-Generation')).toBe(generation)
  expect(JSON.parse(String(normal![1].body))).toEqual({
    method: 'PROPFIND',
    location: 'base',
    depth: 0,
    revision: 'revision',
  })
  expect(JSON.parse(String(testing![1].body)).config).toMatchObject({ password: 'test-only-secret' })
})
