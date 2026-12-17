import { afterEach, expect, it, vi } from 'vitest'
import { checkWebRelease, webReleasesURL } from './web-release'

vi.mock('./version', () => ({ APP_VERSION: '0.1.4' }))

const release = (tag_name: string, flags = {}) => ({
  tag_name,
  draft: false,
  prerelease: false,
  html_url: 'https://example.test/untrusted',
  ...flags,
})

afterEach(() => {
  vi.unstubAllGlobals()
  vi.useRealTimers()
})

it('按数字版本选择 Web 正式发行，只返回指向项目的发布链接', async () => {
  const fetcher = vi
    .fn()
    .mockResolvedValue(
      Response.json([
        release('android-v20.0.0'),
        release('v3.0.0', { draft: true }),
        release('v2.0.0', { prerelease: true }),
        release('v1.3.0-rc.1'),
        release('v0.1.10'),
        release('v0.1.9'),
      ]),
    )
  vi.stubGlobal('fetch', fetcher)
  await expect(checkWebRelease(new AbortController().signal)).resolves.toEqual({
    version: '0.1.10',
    url: webReleasesURL + '/tag/v0.1.10',
    newer: true,
  })
  expect(fetcher).toHaveBeenCalledOnce()
  expect(fetcher).toHaveBeenCalledWith(
    'https://api.github.com/repos/Raving4934/Melora/releases?per_page=100&page=1',
    expect.objectContaining({ credentials: 'omit', referrerPolicy: 'no-referrer' }),
  )
})

it('依据分页提示检查其它发布记录，始终使用 GitHub 的固定仓库接口', async () => {
  const fetcher = vi
    .fn()
    .mockResolvedValueOnce(
      Response.json([release('v0.1.4')], {
        headers: { Link: '<https://example.test/ignored>; rel="next"' },
      }),
    )
    .mockResolvedValueOnce(Response.json([release('v0.2.0')]))
  vi.stubGlobal('fetch', fetcher)
  await expect(checkWebRelease(new AbortController().signal)).resolves.toMatchObject({
    version: '0.2.0',
    newer: true,
  })
  expect(fetcher).toHaveBeenNthCalledWith(
    2,
    'https://api.github.com/repos/Raving4934/Melora/releases?per_page=100&page=2',
    expect.anything(),
  )
})

it.each(['0.1.4', '0.1.3'])('发布版 %s 与本地相同或更早时不提示有新版', async (version) => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(Response.json([release('v' + version)])))
  await expect(checkWebRelease(new AbortController().signal)).resolves.toMatchObject({
    version,
    newer: false,
  })
})

it.each([
  [() => Response.json([release('android-v1.0.0')]), '暂未找到 Web / NAS 的正式发布'],
  [() => Response.json([null, release('v0.1.4')]), '发布信息无法读取'],
  [() => new Response('<html>502</html>'), '发布信息无法读取'],
  [() => new Response('', { status: 403, headers: { 'X-RateLimit-Remaining': '0' } }), 'GitHub 查询频率受限'],
])('找不到正式版或接口异常时呈现错误', async (response, message) => {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(response()))
  await expect(checkWebRelease(new AbortController().signal)).rejects.toThrow(message)
})

it('网络不可用时给出错误反馈', async () => {
  vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('Failed to fetch')))
  await expect(checkWebRelease(new AbortController().signal)).rejects.toThrow('暂时无法连接 GitHub')
})

it.each(['timeout', 'leave'])('检查支持超时与离开页面取消：%s', async (cause) => {
  vi.useFakeTimers()
  const owner = new AbortController()
  const canceled = new DOMException('离开页面', 'AbortError')
  vi.stubGlobal(
    'fetch',
    vi.fn(
      (_url: string, { signal }: { signal: AbortSignal }) =>
        new Promise((_, reject) => {
          signal.addEventListener('abort', () => reject(signal.reason), { once: true })
        }),
    ),
  )
  const result = checkWebRelease(owner.signal)
  if (cause === 'timeout') {
    const check = expect(result).rejects.toThrow('检查更新超时')
    await vi.advanceTimersByTimeAsync(10_000)
    await check
  } else {
    owner.abort(canceled)
    await expect(result).rejects.toBe(canceled)
  }
})
