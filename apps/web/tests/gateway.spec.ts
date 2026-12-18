import { expect, test, type APIRequestContext, type FrameLocator, type Page } from '@playwright/test'

const prefix = '/app/melora'
const firstTitle = 'Maple Leaf Rag · 1906 年录音'
const sourceName = '回归 · 网关 CSRF 导入'

async function gatewayHeaders(request: APIRequestContext, baseURL: string | undefined) {
  expect(baseURL).toBeTruthy()
  const origin = new URL(baseURL!).origin
  const response = await request.get(`${prefix}/api/v1/auth/session`, {
    headers: { 'X-Melora-Origin': origin },
  })
  expect(response.ok()).toBe(true)
  const session = await response.json()
  expect(session).toMatchObject({ authenticated: true, required: false, authMode: 'fnos' })
  expect(session.csrfToken).toEqual(expect.any(String))
  expect(session.csrfToken.length).toBeGreaterThan(0)
  return { Origin: origin, 'X-Melora-CSRF': session.csrfToken as string }
}

async function openFirstChart(app: Page | FrameLocator) {
  await expect(app.getByRole('heading', { name: '排行榜', exact: true })).toBeVisible()
  await expect(app.locator('.board-peak .board-song[type=button]').first()).toBeVisible()
  const card = app.locator('.board-peak-head a').first()
  await expect(card).toHaveAttribute('href', /^\/app\/melora\/charts\/[^/]+$/)
  const href = (await card.getAttribute('href'))!
  const title = (await card.getByRole('heading').textContent())!
  await card.click()
  await expect(app.getByRole('heading', { name: title, exact: true })).toBeVisible()
  await expect(app.locator('.track-row')).toHaveCount(2)
  await expect(app.locator('.detail-byline a')).toHaveAttribute('href', /^\/app\/melora\/?(\?.*)?$/)
  return href
}

test.beforeEach(async ({ request, baseURL }) => {
  const headers = await gatewayHeaders(request, baseURL)
  const demo = await request.patch(`${prefix}/api/v1/providers/demo`, {
    headers,
    data: { enabled: true },
  })
  expect(demo.ok()).toBe(true)
  expect(await demo.json()).toMatchObject({ id: 'demo', enabled: true, isDemo: true })
  for (const path of [
    '/library/favorites/tracks/demo:maple-leaf-rag-1906',
    '/library/favorites/playlists/demo:coast',
  ]) {
    expect((await request.delete(`${prefix}/api/v1${path}`, { headers })).ok()).toBe(true)
  }
  const sources = await request.get(`${prefix}/api/v1/sources`)
  expect(sources.ok()).toBe(true)
  for (const source of (await sources.json()).items as { id: string; name: string }[]) {
    if (source.name === sourceName) {
      expect(
        (await request.delete(`${prefix}/api/v1/sources/${encodeURIComponent(source.id)}`, { headers })).ok(),
      ).toBe(true)
    }
  }
})

test.describe('网关会话恢复', () => {
  test.use({ serviceWorkers: 'block' })

  test('飞牛网关深层刷新遇到慢会话恢复时只显示中性会话画布', async ({ page }) => {
    let releaseSession!: () => void
    const sessionGate = new Promise<void>((resolve) => {
      releaseSession = resolve
    })
    await page.route('**/app/melora/api/v1/auth/session', async (route) => {
      await sessionGate
      await route.continue()
    })

    await page.goto(`${prefix}/library?tab=history`)
    await expect(page.locator('.session-pending')).toBeVisible()
    await expect(page.locator('.app-boot-shell')).toHaveCount(0)
    await expect(page.locator('.app-header, .app-boot-header, .mini-player, .login-page')).toHaveCount(0)
    await expect(page.getByLabel('用户名')).toHaveCount(0)

    releaseSession()
    await expect(page.getByRole('heading', { name: '最近播放', exact: true })).toBeVisible()
    await expect(page.locator('.app-boot-shell')).toHaveCount(0)
    await expect(page.locator('.login-page')).toHaveCount(0)
  })
})

test('飞牛同源 iframe 内打开，所有资源和导航保留网关前缀', async ({ page, baseURL }, testInfo) => {
  const origin = new URL(baseURL!).origin
  const errors: string[] = []
  const localRequests: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  page.on('request', (request) => {
    const url = new URL(request.url())
    if (url.origin === origin) localRequests.push(url.pathname)
  })
  await page.goto('/__test/desktop')
  const app = page.frameLocator('iframe[title="乐屿 · Melora"]')
  await expect(app.getByRole('heading', { name: '排行榜', exact: true })).toBeVisible()
  await expect(app.locator('.board-peak .board-song[type=button]').first()).toBeVisible()
  await expect(app.locator('.board-peak-head a').first()).toBeVisible()
  await expect(app.locator('html')).toHaveAttribute('data-host', 'fnos')
  await expect(app.locator('html')).not.toHaveAttribute('data-fnos-mobile', 'custom')
  await expect(app.locator('.app-shell')).toHaveCSS('margin-top', '0px')
  await expect(app.locator('.app-shell')).toHaveCSS('border-top-width', '0px')
  expect(await app.locator('.board-peak-head a img').first().getAttribute('src')).toContain(
    '/app/melora/covers/',
  )
  const chartPath = await openFirstChart(app)
  expect(page.frames().some((frame) => frame.url() === `${origin}${chartPath}`)).toBe(true)
  await app.locator('.detail-byline a').click()
  await expect(app.getByRole('heading', { name: '排行榜', exact: true })).toBeVisible()
  await expect(app.locator('.board-peak .board-song[type=button]').first()).toBeVisible()
  for (const name of ['发现', '歌单', '我的列表', '排行榜']) {
    const menu = app.getByRole('button', { name: '打开侧栏' })
    if (await menu.isVisible()) await menu.click()
    await app.getByRole('navigation', { name: '主导航' }).getByRole('link', { name, exact: true }).click()
    await expect(app.getByRole('heading', { name, exact: true, level: 1 })).toBeVisible()
    if (name === '发现') {
      await expect(app.getByRole('link', { name: '查看每日推荐完整清单 1 首' })).toBeVisible()
      await expect(app.getByRole('link', { name: '查看猜你喜欢完整清单 1 首' })).toBeVisible()
      await expect(app.locator('.discover-page .collection-item').first()).toBeVisible()
      await expect(app.getByRole('link', { name: '新歌推荐' })).toHaveAttribute(
        'href',
        '/app/melora/discover/new-tracks',
      )
      expect(localRequests.some((path) => path.endsWith('/api/v1/discovery/new-tracks'))).toBe(false)
    }
    await expect(app.locator('.query-pending:visible')).toHaveCount(0)
    await expect(app.locator('.mini-player')).toBeVisible()
  }
  await page.screenshot({ path: testInfo.outputPath('fnos-iframe.png') })
  expect(localRequests.some((path) => path.startsWith('/app/melora/assets/'))).toBe(true)
  expect(localRequests.some((path) => path.startsWith('/app/melora/api/v1/charts'))).toBe(true)
  expect(localRequests.filter((path) => /^\/(api|assets|covers)\//.test(path))).toEqual([])
  expect(errors).toEqual([])
})

test('网关深层页面刷新、收藏与 SSE 可用，不要求独立令牌', async ({ page, request, baseURL }) => {
  const sessionResponse = await request.get('/app/melora/api/v1/auth/session', {
    headers: { 'X-Melora-Origin': new URL(baseURL!).origin },
  })
  expect(sessionResponse.ok()).toBe(true)
  expect(await sessionResponse.json()).toMatchObject({
    authenticated: true,
    required: false,
    authMode: 'fnos',
    csrfToken: expect.any(String),
  })
  await page.goto('/app/melora/playlists/demo:coast')
  await expect(page.getByRole('heading', { name: '海岸慢听', exact: true })).toBeVisible()
  await page.reload()
  await expect(page.locator('.track-row')).toHaveCount(2)
  // 不按 button.last() 猜收藏控件：详情现在还包含刷新按钮。
  const favoriteResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      decodeURIComponent(new URL(response.url()).pathname) ===
        `${prefix}/api/v1/library/favorites/playlists/demo:coast`,
  )
  await page.getByRole('button', { name: '收藏歌单', exact: true }).click()
  const favorite = await favoriteResponse
  expect(favorite.ok()).toBe(true)
  expect(await favorite.request().headerValue('x-melora-csrf')).toBeTruthy()
  await expect(page.getByRole('button', { name: '已收藏', exact: true })).toBeVisible()
  await page.goto('/app/melora/downloads')
  await expect(page.getByText('实时更新', { exact: true })).toBeVisible()
  const event = await page.evaluate(
    () =>
      new Promise<string>((resolve) => {
        const source = new EventSource('/app/melora/api/v1/downloads/events')
        const timeout = setTimeout(() => {
          source.close()
          resolve('timeout')
        }, 3000)
        source.addEventListener(
          'downloads',
          (message) => {
            clearTimeout(timeout)
            source.close()
            resolve((message as MessageEvent<string>).data)
          },
          { once: true },
        )
      }),
  )
  expect(JSON.parse(event)).toEqual([])
  const menu = page.getByRole('button', { name: '打开侧栏' })
  if (await menu.isVisible()) await menu.click()
  await page.getByRole('link', { name: '设置', exact: true }).click()
  await expect(page).toHaveURL(/\/app\/melora\/settings$/)
  await expect(page.getByRole('heading', { name: '设置', exact: true })).toBeVisible()
  await expect(page.getByText('访问令牌', { exact: true })).toHaveCount(0)
  await page.getByRole('link', { name: '自定义源', exact: true }).click()
  const sources = page.getByRole('region', { name: 'LX音源管理', exact: true })
  await expect(sources.getByRole('heading', { name: '自定义源管理', exact: true })).toBeVisible()
  await expect(sources.getByText('尚未导入音源', { exact: true })).toBeVisible()
  await expect(sources.getByRole('button', { name: '导入 LX 音源', exact: true })).toBeVisible()
})

test('网关普通用户及无身份被拒绝，伪造身份与无令牌跨站写入仍被拦截', async ({ request, baseURL }) => {
  const anonymous = await request.get('/app/melora/api/v1/settings', {
    headers: {
      'x-fixture-user': 'anonymous',
      'x-trim-isadmin': 'true',
      'x-trim-userid': '1000',
      'x-trim-username': 'forged',
    },
  })
  expect(anonymous.status()).toBe(401)
  const member = await request.get('/app/melora/api/v1/settings', {
    headers: { 'x-fixture-user': 'member', 'x-trim-isadmin': 'true' },
  })
  expect(member.status()).toBe(403)
  const csrf = await request.delete('/app/melora/api/v1/library/history', {
    headers: { Origin: 'https://evil.example' },
  })
  expect(csrf.status()).toBe(403)
  const headers = await gatewayHeaders(request, baseURL)
  // 即使客户端 Origin 正确，主线反代移除 Fetch Metadata 后也不能免 token。
  const missingToken = await request.delete(`${prefix}/api/v1/library/history`, {
    headers: { Origin: headers.Origin, 'X-Melora-Origin': headers.Origin },
  })
  expect(missingToken.status()).toBe(403)
  const forgedToken = await request.delete(`${prefix}/api/v1/library/history`, {
    headers: { ...headers, 'X-Melora-CSRF': 'not-a-valid-csrf-token' },
  })
  expect(forgedToken.status()).toBe(403)
  const otherOrigin = await request.delete(`${prefix}/api/v1/library/history`, {
    headers: { ...headers, Origin: 'https://evil.example' },
  })
  expect(otherOrigin.status()).toBe(403)
  const allowed = await request.delete(`${prefix}/api/v1/library/history`, { headers })
  expect(allowed.ok()).toBe(true)
  expect(await allowed.json()).toEqual({ ok: true })
})

test('管理员会话丢失后清空旧页面，不继续显示受保护内容', async ({ page }) => {
  await page.goto('/app/melora/')
  const chartPath = await openFirstChart(page)
  await expect(page).toHaveURL((url) => url.pathname === chartPath)
  const row = page.locator('.track-row').first()
  const favoriteName = `收藏 ${firstTitle}`
  let favorite = row.getByRole('button', { name: favoriteName, exact: true })
  if (!(await favorite.isVisible())) {
    await row.getByRole('button', { name: `更多操作 ${firstTitle}`, exact: true }).click()
    favorite = page.getByRole('dialog', { name: '歌曲操作', exact: true }).getByRole('button', {
      name: favoriteName,
      exact: true,
    })
  }
  await expect(favorite).toBeEnabled()
  // 让身份恰好在收藏写入时失效，避免抽屉动画期间的后台读取先触发拒绝。
  const isFavoriteWrite = (url: string, method: string) =>
    method === 'POST' && url.includes('/library/favorites/tracks/')
  let expired = false
  await page.route('**/app/melora/api/v1/**', (route) => {
    const request = route.request()
    expired ||= isFavoriteWrite(request.url(), request.method())
    if (!expired) return route.continue()
    return route.continue({ headers: { ...request.headers(), 'x-fixture-user': 'member' } })
  })
  const rejected = page.waitForResponse((response) =>
    isFavoriteWrite(response.url(), response.request().method()),
  )
  await favorite.click()
  expect((await rejected).status()).toBe(403)
  await expect(page.getByRole('heading', { name: '需要飞牛管理员身份' })).toBeVisible()
  await expect(page.locator('.track-row')).toHaveCount(0)
  await expect(page.locator('.mini-player')).toHaveCount(0)
})

test('网关真实反代差异下导入LX、刷新与删除均携带CSRF令牌', async ({ page, request, baseURL }) => {
  // 自包含 SDK 注册夹具，无远端请求，不读取仓库中的任何用户音源。
  const code = `/**
 * @name ${sourceName}
 * @version 1.0.0
 */
const { on, send, EVENT_NAMES } = globalThis.lx;
on(EVENT_NAMES.request, () => { throw new Error('fixture-no-media'); });
send(EVENT_NAMES.inited, { sources: { wy: { name: '回归测试接口', type: 'music', actions: ['musicUrl'], qualitys: ['128k'] } } });
/* ${'x'.repeat(80 * 1024)} */`
  const errors: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  await page.goto(`${prefix}/settings#lx-source-settings`)
  await page.getByRole('button', { name: '导入 LX 音源', exact: true }).click()
  await page.getByLabel('LX音源文件').setInputFiles({
    name: 'gateway-csrf-fixture.js',
    mimeType: 'text/javascript',
    buffer: Buffer.from(code),
  })
  const importResponse = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname === `${prefix}/api/v1/sources/import`,
  )
  await page.getByRole('button', { name: '导入并检查', exact: true }).click()
  const imported = await importResponse
  expect(imported.ok()).toBe(true)
  expect(await imported.request().headerValue('x-melora-csrf')).toBeTruthy()
  expect(await imported.request().headerValue('origin')).toBe(new URL(baseURL!).origin)
  const row = page.locator('.lx-source-row').filter({ hasText: sourceName })
  const status = row.locator('.lx-status-pill span:visible')
  const ready = /^(已初始化（正常）|使用中|正常)$/
  const command = async (action: '检查音源' | '删除音源') => {
    const more = row.getByRole('button', { name: `更多操作 ${sourceName}`, exact: true })
    if (!(await more.isVisible()))
      return row.getByRole('button', { name: `${action} ${sourceName}`, exact: true })
    await more.click()
    return page.getByRole('dialog', { name: sourceName, exact: true }).getByRole('button', {
      name: action,
      exact: true,
    })
  }
  await expect(status).toHaveText(ready, { timeout: 15_000 })
  await page.reload()
  await expect(status).toHaveText(ready)
  const checked = page.waitForResponse(
    (response) =>
      response.request().method() === 'POST' &&
      new URL(response.url()).pathname.startsWith(`${prefix}/api/v1/sources/`) &&
      new URL(response.url()).pathname.endsWith('/check'),
  )
  await (await command('检查音源')).click()
  const rechecked = await checked
  expect(rechecked.ok()).toBe(true)
  expect(await rechecked.request().headerValue('x-melora-csrf')).toBeTruthy()
  await expect(status).toHaveText(ready, { timeout: 15_000 })
  await (await command('删除音源')).click()
  const deleted = page.waitForResponse(
    (response) =>
      response.request().method() === 'DELETE' &&
      new URL(response.url()).pathname.startsWith(`${prefix}/api/v1/sources/`),
  )
  await page
    .getByRole('dialog', { name: '删除 LX 音源？', exact: true })
    .getByRole('button', { name: '确认删除', exact: true })
    .click()
  const removed = await deleted
  expect(removed.ok()).toBe(true)
  expect(await removed.request().headerValue('x-melora-csrf')).toBeTruthy()
  await expect(row).toHaveCount(0)
  const state = await request.get(`${prefix}/api/v1/sources`)
  expect(state.ok()).toBe(true)
  expect((await state.json()).items.some((item: { name: string }) => item.name === sourceName)).toBe(false)
  expect(errors).toEqual([])
})

test.describe('飞牛手机宿主', () => {
  test.use({ userAgent: 'Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Mobile FNAppVer/1.36.0' })
  test.beforeEach(async ({ page }) => {
    // 使用随包发布的官方 SDK，仅替代手机端的 WebView 桥。
    await page.route('**/api/v1/client-state', (route) =>
      route.fulfill({ json: { preferences: { rememberProgress: true } } }),
    )
    await page.addInitScript(() => {
      Object.assign(window, {
        flutter_inappwebview: {
          _platformReady: true,
          async callHandler(method: string, params?: string) {
            const payload: Record<string, unknown> = {
              getAppMessage: { appApi: 'v1.0' },
              getPlatformConfig: { theme: 'dark', appVersion: '1.36.0' },
            }
            if (method === 'openAppSetting' || method === 'showFileDetails')
              document.documentElement.dataset.lastCall = method + (params || '')
            return JSON.stringify({ result: JSON.stringify(payload[method] ?? null) })
          },
        },
      })
    })
  })

  test('单一目录选择器可打开飞牛应用设置并刷新服务端授权列表', async ({ page, request }, info) => {
    const url = prefix + '/api/v1/local-music/settings'
    const before = await (await request.get(url)).json()
    await page.goto(prefix + '/settings#local-music-settings')
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
    await expect(page.getByRole('button', { name: '授权目录', exact: true })).toHaveCount(0)
    await page.getByRole('button', { name: '选择目录', exact: true }).click()
    const picker = page.getByRole('dialog', { name: '选择音乐目录' })
    await picker.getByRole('button', { name: '飞牛应用设置' }).click()
    await expect(page.locator('html')).toHaveAttribute('data-last-call', 'openAppSetting')
    const roots = page.waitForResponse((response) => response.url().endsWith('/local-music/directories'))
    await picker.getByRole('button', { name: '刷新列表' }).click()
    expect((await roots).ok()).toBe(true)
    await expect(picker.getByRole('button', { name: /打开目录/ }).first()).toBeEnabled()
    expect(await (await request.get(url)).json()).toEqual(before)
    await page.screenshot({ path: info.outputPath('fnos-settings.png'), scale: 'css' })
  })

  test('飞牛目录抽屉首次授权和再次刷新时保持按钮位置，短窗口可滚动到底部', async ({ page }, info) => {
    const root = '/vol1/1000/Music'
    let authorized = false
    let pendingRead = Promise.resolve()
    await page.route('**/api/v1/local-music/directories', async (route) => {
      await pendingRead
      await route.fulfill({
        json: {
          path: '',
          parent: '',
          root: '',
          roots: authorized ? [root] : [],
          directories: authorized ? [{ name: 'Music', path: root }] : [],
          truncated: false,
        },
      })
    })

    await page.setViewportSize({ width: 393, height: 800 })
    if (info.project.name === 'fnos-mobile') {
      await page.goto(prefix + '/settings')
      await page
        .getByRole('group', { name: '主题模式' })
        .locator('label')
        .filter({ hasText: '浅色模式' })
        .click()
      await expect(page.locator('html')).toHaveAttribute('data-theme', 'light')
    }
    await page.goto(prefix + '/settings#local-music-settings')
    await page.getByRole('button', { name: '选择目录', exact: true }).click()
    const picker = page.getByRole('dialog', { name: '选择音乐目录' })
    const browser = picker.getByRole('region', { name: '目录浏览器' })
    const refresh = picker.getByRole('button', { name: '刷新列表' })
    const choose = picker.getByRole('button', { name: '选择此目录' })
    const directory = picker.getByRole('button', { name: '打开目录 ' + root, exact: true })
    await expect(picker).toHaveAttribute('data-sheet', '')
    await expect(browser).toHaveAttribute('aria-busy', 'false')
    await expect(directory).toHaveCount(0)
    await picker.evaluate(async (node) => {
      await Promise.all(node.getAnimations().map((animation) => animation.finished.catch(() => {})))
    })
    const positions = () => Promise.all([picker, refresh, choose].map((node) => node.boundingBox()))
    const initial = await positions()
    expect(initial.every(Boolean)).toBe(true)

    const refreshAndCompare = async (whileReading?: () => Promise<void>) => {
      let finishRead!: () => void
      pendingRead = new Promise<void>((resolve) => (finishRead = resolve))
      try {
        await refresh.click()
        await expect(browser).toHaveAttribute('aria-busy', 'true')
        expect(await positions()).toEqual(initial)
        await whileReading?.()
      } finally {
        finishRead()
      }
      await expect(browser).toHaveAttribute('aria-busy', 'false')
      expect(await positions()).toEqual(initial)
      await expect(directory).toBeEnabled()
    }

    authorized = true
    await refreshAndCompare()
    await refreshAndCompare(async () => {
      await expect(directory).toBeVisible()
      await expect(directory).toBeDisabled()
      await page.screenshot({
        path: info.outputPath('fnos-directory-refresh.png'),
        scale: 'css',
        animations: 'disabled',
      })
    })

    await page.setViewportSize({ width: 300, height: 220 })
    await page.addStyleTag({
      content: '.download-directory-modal :is(button, p, h2) { font-size: 22px !important }',
    })
    for (const button of [choose, picker.getByRole('button', { name: '飞牛应用设置' })]) {
      await button.scrollIntoViewIfNeeded()
      await expect(button).toBeInViewport({ ratio: 0.95 })
    }
    await picker.getByRole('button', { name: '飞牛应用设置' }).click()
    await expect(page.locator('html')).toHaveAttribute('data-last-call', 'openAppSetting')
  })

  test('文件管理器打开授权歌曲，清理路径并按本地 ID 查询飞牛详情', async ({
    page,
    request,
    baseURL,
  }, info) => {
    const headers = await gatewayHeaders(request, baseURL)
    const music = prefix + '/api/v1/local-music'
    const { roots } = await (await request.get(music + '/directories')).json()
    const root = roots.find((item: string) => item.endsWith('/music')) + '/测试专辑'
    const path = root + '/飞牛 + 乐屿 & 01.mp3'
    const {
      enabled,
      root: oldRoot,
      excludeSmall,
      excludeShort,
    } = await (await request.get(music + '/settings')).json()
    const save = async (data: object) => {
      const saved = await request.patch(music + '/settings', { headers, data })
      expect(saved.ok(), await saved.text()).toBe(true)
    }
    await save({ enabled: true, root, excludeSmall: false, excludeShort: false })
    try {
      const opened = page.waitForResponse((res) => res.url().endsWith('/local-music/open-file'))
      await page.goto(prefix + '?path=' + encodeURIComponent(path))
      await expect(page).toHaveURL(prefix + '/local-music')
      const response = await opened
      expect(response.ok(), await response.text()).toBe(true)
      expect(response.request().postDataJSON()).toEqual({ path })
      const track = await response.json()
      expect(JSON.stringify(track)).not.toContain(root)
      await expect(page.locator('.mini-player')).toContainText(track.title)
      await expect(page.getByRole('button', { name: track.title + ' 的歌曲操作' })).toBeVisible()
      await page.screenshot({ path: info.outputPath('fnos-local.png'), scale: 'css' })
      await page.getByRole('button', { name: track.title + ' 的歌曲操作' }).click()
      await page.getByRole('button', { name: /文件详情/ }).click()
      await expect(page.locator('html')).toHaveAttribute(
        'data-last-call',
        'showFileDetails' + JSON.stringify({ paths: [path] }),
      )
    } finally {
      await save({ enabled, root: oldRoot || '', excludeSmall, excludeShort })
    }
  })
})
