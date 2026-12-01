import { expect, test, type Page } from '@playwright/test'
import { createServer, type Server } from 'node:http'
import { mkdtemp, mkdir, readdir, readFile, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { extname, join, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'
import { createRequire } from 'node:module'
import { build } from 'vite'

// 真正的 Chromium + CacheStorage + 两套 Vite 产物。只模拟 API/音频边界；
// 播放器、PWA 注册/提示、Service Worker 和懒加载页面均使用生产源码。
const web = resolve(import.meta.dirname, '..')
const require = createRequire(join(web, 'package.json'))
const scope = '/app/melora/'
let directory: string
let server: Server
let origin: string
let current = 0
let workerOverride: number | null = null
let keepBothAssets = false
const releases: Array<{ root: string; build: string; assets: string[] }> = []
const missing = new Set<string>()

declare global {
  interface Window {
    pwaFixture: {
      registration: ServiceWorkerRegistration
      state(): { track: { id: string } | null; queue: { id: string }[]; playing: boolean; position: number }
      seek(seconds: number): void
    }
    pwaAudio: HTMLAudioElement[]
  }
}

function wav() {
  const length = 8000 * 90 * 2
  const buffer = Buffer.alloc(44 + length)
  buffer.write('RIFF', 0)
  buffer.writeUInt32LE(36 + length, 4)
  buffer.write('WAVEfmt ', 8)
  buffer.writeUInt32LE(16, 16)
  buffer.writeUInt16LE(1, 20)
  buffer.writeUInt16LE(1, 22)
  buffer.writeUInt32LE(8000, 24)
  buffer.writeUInt32LE(16000, 28)
  buffer.writeUInt16LE(2, 32)
  buffer.writeUInt16LE(16, 34)
  buffer.write('data', 36)
  buffer.writeUInt32LE(length, 40)
  return buffer
}

test.beforeAll(async () => {
  directory = await mkdtemp(join(tmpdir(), 'melora-pwa-browser-'))
  const { preparePWA } = await import(pathToFileURL(resolve(web, '../../scripts/compress-web.mjs')).href)
  for (const release of ['one', 'two']) {
    const root = join(directory, release)
    await mkdir(root)
    await writeFile(
      join(root, 'index.html'),
      `<!doctype html><html><head><meta charset="UTF-8"><base data-melora-base href="${scope}"><meta name="viewport" content="width=device-width, initial-scale=1.0"></head><body><main data-release="${release}"><button id="play">播放测试歌曲</button><button id="library">打开资料库模块</button><button id="downloads">打开下载模块</button><output id="loaded"></output></main><div id="updates"></div><script type="module" src="/entry.js"></script></body></html>`,
    )
    await writeFile(
      join(root, 'entry.js'),
      `
      import { createElement } from ${JSON.stringify(require.resolve('react'))}
      import { createRoot } from ${JSON.stringify(require.resolve('react-dom/client'))}
      import { player, usePlayer } from ${JSON.stringify(join(web, 'src/stores/player.ts'))}
      import { registerPWA } from ${JSON.stringify(join(web, 'src/lib/pwa.ts'))}
      import { PWAUpdatePrompt } from ${JSON.stringify(join(web, 'src/components/PWAUpdatePrompt.tsx'))}
      import ${JSON.stringify(join(web, 'src/styles.css'))}
      const track = { id: 'demo:pwa-one', providerId: 'demo', title: 'PWA test', artist: 'Fixture', album: '', coverUrl: '', duration: 90 }
      const queue = [track, { ...track, id: 'demo:pwa-two' }]
      document.querySelector('#play').onclick = () => player.play(track, queue)
      document.querySelector('#library').onclick = async () => {
        const module = await import(${JSON.stringify(join(web, 'src/pages/Library.tsx'))})
        document.querySelector('#loaded').textContent = typeof module.LibraryPage
      }
      document.querySelector('#downloads').onclick = async () => {
        const module = await import(${JSON.stringify(join(web, 'src/pages/Downloads.tsx'))})
        document.querySelector('#loaded').textContent = typeof module.DownloadsPage
      }
      createRoot(document.querySelector('#updates')).render(createElement(PWAUpdatePrompt))
      sessionStorage.setItem('fixture-loads', String(Number(sessionStorage.getItem('fixture-loads') || 0) + 1))
      registerPWA({ enabled: true }).then(registration => {
        window.pwaFixture = { registration, state: () => usePlayer.getState(), seek: player.seek }
      })
    `,
    )
    await build({
      configFile: join(web, 'vite.config.ts'),
      root,
      publicDir: join(web, 'public'),
      logLevel: 'error',
      plugins: [{ name: 'fixture-release-hash', augmentChunkHash: () => release }],
      build: {
        outDir: join(root, 'dist'),
      },
    })
    const prepared = await preparePWA(join(root, 'dist'))
    releases.push({ root: join(root, 'dist'), ...prepared })
  }
  expect(releases[0]!.build).not.toBe(releases[1]!.build)
  const before = await readdir(join(releases[0]!.root, 'assets'))
  const after = await readdir(join(releases[1]!.root, 'assets'))
  expect(before.find((file) => /^Library-.*\.js$/.test(file))).not.toBe(
    after.find((file) => /^Library-.*\.js$/.test(file)),
  )

  server = createServer(async (request, response) => {
    const url = new URL(request.url!, 'http://127.0.0.1')
    response.setHeader('Cache-Control', 'no-store')
    if (!url.pathname.startsWith(scope)) {
      response.writeHead(404).end()
      return
    }
    const path = url.pathname.slice(scope.length)
    if (path === 'blank') {
      response.setHeader('Content-Type', 'text/html')
      response.end('<!doctype html><title>Unknown old client</title>')
      return
    }
    if (path.startsWith('api/')) {
      response.setHeader('Content-Type', 'application/json')
      response.end(
        JSON.stringify(
          path.endsWith('/auth/session')
            ? { authenticated: true, csrfToken: 'fixture' }
            : path.endsWith('/settings')
              ? { defaultQuality: 'standard', autoSwitchSource: false }
              : path.includes('/play-info')
                ? {
                    trackId: 'demo:pwa-one',
                    direct: true,
                    url: 'https://audio.example.test/pwa.wav',
                    quality: 'standard',
                  }
                : {},
        ),
      )
      return
    }
    try {
      const version = path === 'sw.js' ? (workerOverride ?? current) : current
      const data = await readFile(join(releases[version]!.root, path || 'index.html')).catch((error) => {
        if (keepBothAssets && path.startsWith('assets/'))
          return readFile(join(releases[1 - version]!.root, path))
        throw error
      })
      const types: Record<string, string> = {
        '.html': 'text/html',
        '.js': 'text/javascript',
        '.css': 'text/css',
        '.svg': 'image/svg+xml',
        '.png': 'image/png',
        '.webmanifest': 'application/manifest+json',
      }
      response.setHeader('Content-Type', types[extname(path || 'index.html')] || 'application/octet-stream')
      response.end(data)
    } catch {
      missing.add(path)
      response.writeHead(404).end()
    }
  })
  await new Promise<void>((done) => server.listen(0, '127.0.0.1', done))
  const address = server.address()
  if (!address || typeof address === 'string') throw new Error('Missing test server address')
  origin = `http://127.0.0.1:${address.port}`
})

test.afterAll(async () => {
  if (server) await new Promise<void>((done) => server.close(() => done()))
  if (directory) await rm(directory, { recursive: true, force: true })
})

test.beforeEach(async ({ context }) => {
  current = 0
  workerOverride = null
  keepBothAssets = false
  missing.clear()
  await context.route('https://audio.example.test/**', (route) => {
    const body = wav()
    const range = /^bytes=(\d+)-(\d*)$/.exec(route.request().headers().range || '')
    const start = range ? Number(range[1]) : 0
    const end = range?.[2] ? Number(range[2]) : body.byteLength - 1
    return route.fulfill({
      status: range ? 206 : 200,
      contentType: 'audio/wav',
      body: body.subarray(start, end + 1),
      headers: {
        'Access-Control-Allow-Origin': '*',
        'Accept-Ranges': 'bytes',
        ...(range ? { 'Content-Range': `bytes ${start}-${end}/${body.byteLength}` } : {}),
      },
    })
  })
  await context.addInitScript(() => {
    window.pwaAudio = []
    window.Audio = new Proxy(window.Audio, {
      construct(target, args) {
        const audio = Reflect.construct(target, args) as HTMLAudioElement
        window.pwaAudio.push(audio)
        return audio
      },
    })
  })
})

async function open(page: Page) {
  await page.goto(`${origin}${scope}`)
  await expect
    .poll(() =>
      page.evaluate(
        () =>
          window.pwaFixture?.registration.active?.state === 'activated' &&
          !!navigator.serviceWorker.controller,
      ),
    )
    .toBe(true)
}

test('等待更新与另一标签确认均不中断播放，旧页未访问的真实懒加载模块仍可用', async ({ page, context }) => {
  await open(page)
  const other = await context.newPage()
  await open(other)
  await page.getByRole('button', { name: '播放测试歌曲' }).click()
  await expect
    .poll(() =>
      page.evaluate(
        () => window.pwaFixture.state().playing && window.pwaAudio.some((audio) => !audio.paused),
      ),
    )
    .toBe(true)
  await page.evaluate(() => window.pwaFixture.seek(12))
  await expect.poll(() => page.evaluate(() => window.pwaAudio[0]?.currentTime)).toBeGreaterThanOrEqual(12)
  const oldLibrary = releases[0]!.assets.find((file) => /^assets\/Library-.*\.js$/.test(file))!
  const oldDownloads = releases[0]!.assets.find((file) => /^assets\/Downloads-.*\.js$/.test(file))!
  expect(oldLibrary).toBeTruthy()
  expect(oldDownloads).toBeTruthy()
  expect(
    await page.evaluate(
      (file) => performance.getEntriesByType('resource').some((entry) => entry.name.endsWith(file)),
      oldLibrary,
    ),
  ).toBe(false)
  const cdp = await context.newCDPSession(page)
  await cdp.send('Network.setCacheDisabled', { cacheDisabled: true })
  await cdp.send('Network.clearBrowserCache')

  current = 1 // 服务器只保留第二版文件；旧 hash 请求会真实返回 404。
  await page.evaluate(() => window.pwaFixture.registration.update())
  await expect.poll(() => page.evaluate(() => !!window.pwaFixture.registration.waiting)).toBe(true)
  await expect(page.getByRole('region', { name: '页面更新' })).toBeVisible()
  // 旧 worker 收到版本回报时，不得把尚在 waiting 的新缓存当作无主缓存删除。
  await page.evaluate(() =>
    navigator.serviceWorker.controller!.postMessage({
      type: 'MELORA_CLIENT_BUILD',
      build: document.querySelector<HTMLMetaElement>('meta[name="melora-build"]')!.content,
    }),
  )
  await expect.poll(() => page.evaluate(() => sessionStorage.getItem('fixture-loads'))).toBe('1')
  const cachedLibrary = page.waitForResponse(
    (response) => response.url().endsWith(oldLibrary) && response.fromServiceWorker(),
  )
  await page.getByRole('button', { name: '打开资料库模块' }).click()
  expect((await cachedLibrary).status()).toBe(200)
  await expect(page.locator('#loaded')).toHaveText('function')
  await expect.poll(() => missing.has(oldLibrary)).toBe(true)

  await other.getByRole('button', { name: '更新页面', exact: true }).click()
  await expect(other.locator('main')).toHaveAttribute('data-release', 'two')
  await expect(page.locator('main')).toHaveAttribute('data-release', 'one')
  await expect
    .poll(() =>
      page.evaluate(() => ({
        playing: window.pwaFixture.state().playing,
        audio: window.pwaAudio.map((audio) => ({
          paused: audio.paused,
          ended: audio.ended,
          error: audio.error?.code,
        })),
      })),
    )
    .toEqual({ playing: true, audio: [{ paused: false, ended: false, error: undefined }] })
  await expect.poll(() => page.evaluate(() => window.pwaAudio[0]?.currentTime)).toBeGreaterThan(12)
  const cachedDownloads = page.waitForResponse(
    (response) => response.url().endsWith(oldDownloads) && response.fromServiceWorker(),
  )
  await page.getByRole('button', { name: '打开下载模块' }).click()
  expect((await cachedDownloads).status()).toBe(200)
  await expect.poll(() => missing.has(oldDownloads)).toBe(true)
  expect(
    await page.evaluate(
      (id) => caches.keys().then((keys) => keys.some((key) => key.endsWith(`:${id}`))),
      releases[0]!.build,
    ),
  ).toBe(true)

  await page.getByRole('button', { name: '稍后', exact: true }).click()
  await expect(page.getByRole('region', { name: '页面更新' })).toHaveCount(0)
  expect(await page.evaluate(() => window.pwaFixture.state().playing)).toBe(true)
  await page.getByRole('button', { name: '有新版本', exact: true }).click()
  await expect(page.getByText('更新页面会暂停播放并保存当前进度，也可以稍后更新。')).toBeVisible()
  const position = await page.evaluate(() => window.pwaFixture.state().position)
  await page.getByRole('button', { name: '更新页面', exact: true }).click()
  await expect(page.locator('main')).toHaveAttribute('data-release', 'two')
  await expect
    .poll(() => page.evaluate(() => window.pwaFixture?.state()))
    .toMatchObject({
      track: { id: 'demo:pwa-one' },
      queue: [{ id: 'demo:pwa-one' }, { id: 'demo:pwa-two' }],
      playing: false,
    })
  const restored = await page.evaluate(() => window.pwaFixture.state().position)
  expect(restored).toBeGreaterThanOrEqual(position)
  expect(restored).toBeLessThan(position + 2)
  expect(await page.evaluate(() => sessionStorage.getItem('fixture-loads'))).toBe('2')
  await expect(page.getByRole('region', { name: '页面更新' })).toHaveCount(0)
  await expect
    .poll(() =>
      page.evaluate(
        (id) => caches.keys().then((keys) => keys.some((key) => key.endsWith(`:${id}`))),
        releases[0]!.build,
      ),
    )
    .toBe(false)
})

test('未知旧客户端关闭后只回收可归属的过期缓存，保留 legacy 与其他 scope', async ({ page, context }) => {
  const unknown = await context.newPage()
  await unknown.goto(`${origin}${scope}blank`)
  await unknown.evaluate(async () => {
    const legacy = await caches.open('melora-shell-v0.1.3')
    await legacy.put('/app/melora/old.js', new Response('legacy'))
    await legacy.put(
      '/app/melora/favicon.svg',
      new Response('legacy-favicon', { headers: { 'Content-Type': 'image/svg+xml' } }),
    )
    await caches.open('melora-shell:/app/melora/:old:0000000000000000')
    await caches.open('melora-shell:/other/:melora-shell-v0.1.3:0123456789abcdef')
  })
  await open(page)
  expect(await page.evaluate(() => caches.has('melora-shell-v0.1.3'))).toBe(true)
  expect(await page.evaluate(() => caches.has('melora-shell:/app/melora/:old:0000000000000000'))).toBe(true)
  await unknown.close()
  await page.evaluate(() =>
    navigator.serviceWorker.controller!.postMessage({
      type: 'MELORA_CLIENT_BUILD',
      build: document.querySelector<HTMLMetaElement>('meta[name="melora-build"]')!.content,
    }),
  )
  await expect
    .poll(() => page.evaluate(() => caches.has('melora-shell:/app/melora/:old:0000000000000000')))
    .toBe(false)
  expect(await page.evaluate(() => caches.has('melora-shell-v0.1.3'))).toBe(true)
  expect(
    await page.evaluate(() => caches.has('melora-shell:/other/:melora-shell-v0.1.3:0123456789abcdef')),
  ).toBe(true)
  const favicon = page.waitForResponse(
    (response) => response.url().endsWith('/favicon.svg') && response.fromServiceWorker(),
  )
  await page.evaluate(() => {
    const icon = document.createElement('img')
    icon.src = './favicon.svg'
    document.body.append(icon)
  })
  expect(await (await favicon).text()).toBe(await readFile(join(releases[0]!.root, 'favicon.svg'), 'utf8'))
})

test('部署切换导致 HTML 与 worker 构建不符时拒绝安装，继续使用已完成的版本', async ({ page }) => {
  await open(page)
  workerOverride = 1
  keepBothAssets = true // 两版 hash 都能取到，必须由 build 校验拒绝混合安装。
  const state = await page.evaluate(async () => {
    const registration = window.pwaFixture.registration
    const result = new Promise<string>((done) => {
      registration.addEventListener(
        'updatefound',
        () => {
          const worker = registration.installing!
          worker.addEventListener('statechange', () => {
            if (worker.state === 'redundant' || worker.state === 'installed') done(worker.state)
          })
        },
        { once: true },
      )
    })
    await registration.update()
    return result
  })
  expect(state).toBe('redundant')
  expect(await page.evaluate(() => window.pwaFixture.registration.waiting)).toBeNull()
  expect(await page.evaluate(() => sessionStorage.getItem('fixture-loads'))).toBe('1')
  await expect(page.getByRole('region', { name: '页面更新' })).toHaveCount(0)
  await page.getByRole('button', { name: '打开资料库模块' }).click()
  await expect(page.locator('#loaded')).toHaveText('function')
})
