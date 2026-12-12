const CACHE_VERSION = 'melora-shell-v0.1.3'
// 构建后填入完整静态资产清单，包含 HTML 没有直接引用的懒加载路由。
const BUILD_ID = 'development'
const PRECACHE_ASSETS = []
const scopeURL = new URL(self.registration.scope)
const CACHE_PREFIX = `melora-shell:${scopeURL.pathname}:`
const CACHE_NAME = `${CACHE_PREFIX}${CACHE_VERSION}:${BUILD_ID}`
const shellURL = new URL('./', scopeURL).href
const clientBuilds = new Map()
const coreAssets = [
  'manifest.webmanifest',
  'favicon.svg',
  'icons/melora-192.png',
  'icons/melora-512.png',
  'icons/melora-maskable-512.png',
  'icons/apple-touch-icon.png',
].map((path) => new URL(path, scopeURL).href)

async function discoverShellAssets() {
  const response = await fetch(shellURL, { cache: 'reload' })
  if (!response.ok) throw new Error('Melora shell unavailable')
  const html = await response.clone().text()
  if (!html.includes(`<meta name="melora-build" content="${BUILD_ID}"`)) {
    throw new Error('Melora build changed during installation')
  }
  const assets = [...html.matchAll(/(?:src|href)="([^"#]+)"/g)]
    .map((match) => new URL(match[1], shellURL))
    .filter(
      (url) =>
        url.origin === self.location.origin &&
        url.pathname.startsWith(scopeURL.pathname) &&
        !url.pathname.includes('/api/'),
    )
    .map((url) => url.href)
  return {
    response,
    assets: [
      ...new Set([...coreAssets, ...assets, ...PRECACHE_ASSETS.map((path) => new URL(path, scopeURL).href)]),
    ],
  }
}

self.addEventListener('install', (event) => {
  event.waitUntil(
    (async () => {
      const cache = await caches.open(CACHE_NAME)
      const { response, assets } = await discoverShellAssets()
      await cache.addAll(assets.map((url) => new Request(url, { cache: 'reload' })))
      await cache.put(shellURL, response)
      // 有旧页面时保持 waiting；用户选择更新后才接管，不在播放中自动刷新。
    })(),
  )
})

function inScope(client) {
  if (typeof client.url !== 'string') return false
  const url = new URL(client.url)
  return url.origin === scopeURL.origin && url.pathname.startsWith(scopeURL.pathname)
}

async function retireUnusedCaches() {
  const clients = (await self.clients.matchAll({ type: 'window', includeUncontrolled: true })).filter(inScope)
  const unknown = clients.filter((client) => !clientBuilds.has(client.id))
  for (const client of unknown) client.postMessage({ type: 'MELORA_REPORT_BUILD' })
  // worker 重启或旧版页面尚未回报时保守保留，不猜测旧标签已结束播放。
  if (unknown.length) return
  const liveBuilds = new Set([BUILD_ID, ...clients.map((client) => clientBuilds.get(client.id))])
  const names = await caches.keys()
  // CacheStorage.keys 按创建顺序返回；仅回收本 worker 之前的缓存。
  // 后续 installing / waiting worker 的预缓存尚无页面使用，不能误删。
  const olderNames = names.slice(0, Math.max(0, names.indexOf(CACHE_NAME)))
  // 旧版 melora-shell-v... 无 scope，无法可靠区分根路径与嵌套部署；保守保留。
  await Promise.all(
    olderNames.map(async (name) => {
      if (name.startsWith(CACHE_PREFIX) && ![...liveBuilds].some((build) => name.endsWith(`:${build}`))) {
        await caches.delete(name)
      }
    }),
  )
  for (const id of clientBuilds.keys())
    if (!clients.some((client) => client.id === id)) clientBuilds.delete(id)
}

self.addEventListener('activate', (event) => {
  event.waitUntil(
    (async () => {
      await self.clients.claim()
      await retireUnusedCaches()
    })(),
  )
})

self.addEventListener('message', (event) => {
  if (!event.source || !inScope(event.source)) return
  if (event.data?.type === 'MELORA_ACTIVATE') event.waitUntil(self.skipWaiting())
  if (event.data?.type === 'MELORA_CLIENT_BUILD' && /^[a-f0-9]{16}$/.test(event.data.build)) {
    clientBuilds.set(event.source.id, event.data.build)
    event.waitUntil(retireUnusedCaches())
  }
})

self.addEventListener('fetch', (event) => {
  const { request } = event
  if (request.method !== 'GET' || request.headers.has('range')) return
  const url = new URL(request.url)
  if (url.origin !== self.location.origin || !url.pathname.startsWith(scopeURL.pathname)) return
  if (url.pathname.includes('/api/') || url.pathname.endsWith('/health')) return
  if (request.destination === 'audio' || request.destination === 'video') return
  const navigation = request.mode === 'navigate'
  if (!navigation && !['script', 'style', 'font', 'image', 'manifest'].includes(request.destination)) return

  const network = fetch(request)
  // 独立保存响应副本，缓存满或不可用时仍向页面交付在线响应。
  event.waitUntil(
    network
      .then(async (response) => {
        if (response.status !== 200) return
        const copy = response.clone()
        // 等待更新期间只保存本构建的页面，避免替换仍在使用的离线入口。
        if (
          navigation &&
          !(await copy.clone().text()).includes(`<meta name="melora-build" content="${BUILD_ID}"`)
        )
          return
        const cache = await caches.open(CACHE_NAME)
        await cache.put(request, copy)
      })
      .catch(() => undefined),
  )

  const current = { cacheName: CACHE_NAME }
  if (navigation) {
    event.respondWith(
      network.catch(
        async () =>
          (await caches.match(request, current)) ||
          (await caches.match(shellURL, current)) ||
          Response.error(),
      ),
    )
  } else {
    // 当前构建优先，保留的旧缓存只补旧页面的 hash 资产。
    const cached = caches.match(request, current).then((hit) => hit || caches.match(request))
    event.respondWith(cached.catch(() => undefined).then((hit) => hit || network))
  }
})
