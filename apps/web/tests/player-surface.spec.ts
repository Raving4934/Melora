import { test, expect } from '@playwright/test'

const prefixFor = (project: string) => (project.startsWith('fnos-') ? '/app/melora' : '')
const themes = {
  light: { label: '浅色', page: 'rgb(244, 245, 247)', immersive: 'rgb(250, 251, 254)' },
  dark: { label: '深色', page: 'rgb(21, 23, 28)', immersive: 'rgb(23, 26, 30)' },
} as const

test('独立部署不探测飞牛宿主或消费文件管理器的路径参数', async ({ page }, info) => {
  test.skip(!!prefixFor(info.project.name), '仅验证独立部署')
  const requests: string[] = []
  page.on('request', (request) => requests.push(request.url()))
  await page.goto('/?path=/vol1/example.mp3')
  await expect(page.locator('.app-shell')).toBeVisible()
  await expect(page).toHaveURL('/?path=/vol1/example.mp3')
  await expect(page.locator('html')).not.toHaveAttribute('data-host', 'fnos')
  expect(requests.some((url) => /\/assets\/fnos-|\/local-music\/open-file/.test(url))).toBe(false)
})

test('普通入口CSS先就绪而JS尚未挂载时，空根画布不透出白底或顶栏', async ({ page }, info) => {
  const prefix = prefixFor(info.project.name)
  await page.route('**/*', (route) =>
    route.request().resourceType() === 'script' ? route.abort() : route.continue(),
  )
  await page.goto(`${prefix}/`)
  const root = page.locator('#root')
  await expect(root).toBeEmpty()
  await expect(root).toHaveCSS('background-color', 'rgb(244, 245, 247)')
  const bounds = await root.boundingBox()
  const viewport = page.viewportSize()!
  expect(bounds).toMatchObject({ x: 0, y: 0, width: viewport.width })
  expect(bounds!.height).toBeGreaterThanOrEqual(viewport.height)
  await expect(page.locator('.app-header, .mini-player, .login-page')).toHaveCount(0)
})

test('沉浸冷加载：JS和外部CSS不可用时，实际Go入口已跟随系统提供画布且普通页面不误染', async ({
  browser,
  baseURL,
}, info) => {
  expect(new URL(baseURL!).hostname).toBe('127.0.0.1')
  const context = await browser.newContext({
    baseURL,
    javaScriptEnabled: false,
    colorScheme: 'light',
    viewport: info.project.use.viewport,
  })
  const prefix = prefixFor(info.project.name)
  try {
    await context.route('**/*', (route) =>
      ['script', 'stylesheet'].includes(route.request().resourceType()) ? route.abort() : route.continue(),
    )
    const page = await context.newPage()
    const response = await page.goto(`${prefix}/now-playing?view=lyrics`)
    expect(response?.status()).toBe(200)
    expect(response?.headers()['cache-control']).toBe('no-store')
    await expect(page.locator('html')).toHaveAttribute('data-melora-surface', 'immersive')
    for (const selector of ['html', 'body', '#root'])
      await expect(page.locator(selector)).toHaveCSS('background-color', 'rgb(250, 251, 254)')
    await expect(page.locator('meta[name="theme-color"]:not([media])')).toHaveAttribute('content', '#fafbfe')
    await expect(
      page.locator('meta[name="theme-color"][media="(prefers-color-scheme: dark)"]'),
    ).toHaveAttribute('content', '#171a1e')
    await page.emulateMedia({ colorScheme: 'dark' })
    for (const selector of ['html', 'body', '#root'])
      await expect(page.locator(selector)).toHaveCSS('background-color', 'rgb(23, 26, 30)')
    await expect(page.locator('.player-immersive')).toHaveCount(0)
    await page.screenshot({ path: info.outputPath('immersive-before-js-css.png') })
    await page.reload()
    await expect(page.locator('html')).toHaveCSS('background-color', 'rgb(23, 26, 30)')
    await page.emulateMedia({ colorScheme: 'light' })
    await page.goto(`${prefix}/settings?next=/now-playing`)
    await expect(page.locator('html')).toHaveAttribute('data-melora-surface', 'page')
    await expect(page.locator('html')).toHaveCSS('background-color', 'rgb(244, 245, 247)')
    await expect(page.locator('meta[name="theme-color"]:not([media])')).toHaveAttribute('content', '#f4f5f7')
    await expect(
      page.locator('meta[name="theme-color"][media="(prefers-color-scheme: dark)"]'),
    ).toHaveAttribute('content', '#15171c')
    await page.emulateMedia({ colorScheme: 'dark' })
    for (const selector of ['html', '#root'])
      await expect(page.locator(selector)).toHaveCSS('background-color', 'rgb(21, 23, 28)')
  } finally {
    await context.close()
  }
})

test('状态栏跟随页面，手动主题优先于系统，独立播放器退出后恢复', async ({ page }, info) => {
  await page.route('**/api/v1/client-state', (route) => route.fulfill({ json: { preferences: {} } }))
  await page.emulateMedia({ colorScheme: 'dark' })
  await page.goto(prefixFor(info.project.name) + '/settings')
  const theme = page.locator('meta[name="theme-color"]')
  const checkPage = async (dark: boolean) => {
    await expect(theme).toHaveAttribute('content', dark ? '#15171c' : '#f4f5f7')
    for (const selector of ['html', '.app-shell'])
      await expect(page.locator(selector)).toHaveCSS(
        'background-color',
        dark ? 'rgb(21, 23, 28)' : 'rgb(244, 245, 247)',
      )
    if (info.project.name.endsWith('mobile'))
      await expect(page.locator('.player-mini')).toHaveCSS(
        'background-color',
        dark ? 'rgb(32, 35, 41)' : 'rgb(255, 255, 255)',
      )
  }
  const group = page.getByRole('group', { name: '主题模式' })
  await expect(group).toBeVisible()
  const player = page.getByRole('group', { name: '页面主题' })
  await expect(player.getByRole('radio', { name: '跟随系统' })).toBeChecked()
  await checkPage(true)
  await page.emulateMedia({ colorScheme: 'light' })
  await checkPage(false)
  await group.locator('label').filter({ hasText: '深色模式' }).click()
  await checkPage(true)
  await page.emulateMedia({ colorScheme: 'dark' })
  await group.locator('label').filter({ hasText: '浅色模式' }).click()
  await checkPage(false)
  await player.locator('label').filter({ hasText: '跟随全局' }).click()
  await expect(page.locator('html')).toHaveAttribute('data-player-theme', 'light')
  await player.locator('label').filter({ hasText: '跟随系统' }).click()
  await expect(page.locator('html')).toHaveAttribute('data-player-theme', 'dark')
  await page.getByRole('button', { name: '打开全屏播放器' }).click()
  await expect(theme).toHaveAttribute('content', '#171a1e')
  await page.emulateMedia({ colorScheme: 'light' })
  await expect(theme).toHaveAttribute('content', '#fafbfe')
  await page.emulateMedia({ colorScheme: 'dark' })
  await expect(theme).toHaveAttribute('content', '#171a1e')
  await page.getByRole('button', { name: '收起播放器' }).click()
  await checkPage(false)
  await group.locator('label').filter({ hasText: '跟随系统' }).click()
  await checkPage(true)
})

test('同一实例的两个浏览器独立设置主题和自动播放，共享模拟逐字歌词', async ({
  page,
  browser,
  baseURL,
}, info) => {
  const settings = `${prefixFor(info.project.name)}/settings`
  const playback = `${settings}#playback-settings`
  await page.goto(settings)
  await page.getByRole('group', { name: '主题模式' }).locator('label').filter({ hasText: '深色模式' }).click()
  await page.goto(playback)
  const autoPlay = page.getByRole('switch', { name: '启动后自动播放' })
  const simulation = page.getByRole('switch', { name: '模拟逐字歌词' })
  await expect(autoPlay).toHaveAttribute('aria-checked', 'false')
  await autoPlay.click()
  await expect(autoPlay).toHaveAttribute('aria-checked', 'true')
  const previous = (await simulation.getAttribute('aria-checked')) === 'true'
  const toggleSimulation = async (enabled: boolean) => {
    const saved = page.waitForResponse(
      (response) =>
        response.url().endsWith('/api/v1/client-state') &&
        response.request().method() === 'PATCH' &&
        response.request().postDataJSON().preferences?.simulateWordLyrics === enabled,
    )
    await simulation.click()
    expect((await saved).status()).toBe(204)
  }

  await toggleSimulation(!previous)
  const other = await browser.newContext({ baseURL, colorScheme: 'light', serviceWorkers: 'block' })
  try {
    const second = await other.newPage()
    await second.goto(playback)
    await expect(second.locator('html')).toHaveAttribute('data-theme', 'light')
    await expect(second.getByRole('switch', { name: '启动后自动播放' })).toHaveAttribute(
      'aria-checked',
      'false',
    )
    await expect(second.getByRole('switch', { name: '模拟逐字歌词' })).toHaveAttribute(
      'aria-checked',
      String(!previous),
    )
    await page.reload()
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
    await expect(autoPlay).toHaveAttribute('aria-checked', 'true')
  } finally {
    await other.close()
    await toggleSimulation(previous)
  }
})

for (const colorScheme of ['light', 'dark'] as const) {
  const { label, page: pageBackground, immersive } = themes[colorScheme]
  test(`${label}系统主题下沉浸反复进出与刷新同步根画布、主题色`, async ({ page }, info) => {
    const prefix = prefixFor(info.project.name)
    await page.emulateMedia({ colorScheme })
    await page.goto(`${prefix}/now-playing`)
    const checkImmersive = async () => {
      await expect(page.locator('.player-immersive')).toBeVisible()
      const surface = await page.evaluate(
        (scheme) => ({
          background: getComputedStyle(document.documentElement).backgroundColor,
          theme: document.querySelector<HTMLMetaElement>('meta[name="theme-color"]')?.content,
          top: document
            .querySelector<HTMLElement>('.ambient-canvas')
            ?.style.getPropertyValue(`--ambient-${scheme}-top`),
        }),
        colorScheme,
      )
      expect(surface.background).toBe(immersive)
      expect(surface.top).toMatch(/^#[a-f0-9]{6}$/)
      expect(surface.theme).toBe(surface.top)
    }
    for (let i = 0; i < 3; i++) {
      await checkImmersive()
      await page.getByRole('button', { name: '收起播放器' }).click()
      await expect(page.locator('.player-mini')).toBeVisible()
      expect(await page.locator('html').evaluate((el) => getComputedStyle(el).backgroundColor)).toBe(
        pageBackground,
      )
      await page.getByRole('button', { name: '打开全屏播放器' }).click()
    }
    await page.reload()
    await checkImmersive()
    await expect(page.locator('html')).toHaveAttribute('data-melora-surface', 'immersive')
  })
}

// 宿主夹具只提供边框，不冒充已获取真实fnOS内部DOM；iframe内运行当前实际Go/生产Web。
test('沉浸边界遵守独立模式拒绝嵌入；网关仅自身右底边变暗并在退出或导航还原', async ({
  page,
  baseURL,
}, info) => {
  const prefix = prefixFor(info.project.name)
  const entry = `${baseURL}${prefix}/now-playing`
  if (!prefix) {
    // standalone明确禁止被嵌入；不能为了边框测试放宽真实安全头。
    const response = await page.goto(entry)
    expect(response?.headers()['x-frame-options']).toBe('DENY')
    expect(response?.headers()['content-security-policy']).toContain("frame-ancestors 'none'")
    await expect(page.locator('.player-immersive')).toBeVisible()
    expect(await page.evaluate(() => window.frameElement)).toBeNull()
    return
  }
  await page.route(`**${prefix}/__edge-fixture`, (route) =>
    route.fulfill({
      contentType: 'text/html',
      body: `<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1"><style>html,body{margin:0;background:white}#marker{height:40px;background:lime}#pane{width:390px;height:600px;background:orange}iframe{display:block;box-sizing:border-box;width:390px;height:600px;border:0;border-right:1px solid white;border-bottom:1px solid white}</style><div id="marker">host marker</div><div id="pane"><iframe name="melora-edge" title="边缘回归" src="${entry}"></iframe></div>`,
    }),
  )
  await page.goto(`${prefix}/__edge-fixture`)
  const frame = page.frames().find((item) => item.name() === 'melora-edge')!
  await expect(frame.locator('.player-immersive')).toBeVisible()
  const element = page.locator('iframe[name="melora-edge"]')
  const originalBox = await element.boundingBox()
  await expect(element).toHaveCSS('border-right-color', 'rgb(23, 26, 30)')
  await expect(element).toHaveCSS('border-bottom-color', 'rgb(23, 26, 30)')
  await expect(element).toHaveCSS('border-right-width', '1px')
  await expect(page.locator('#marker')).toHaveCSS('background-color', 'rgb(0, 255, 0)')
  await expect(page.locator('#pane')).toHaveCSS('background-color', 'rgb(255, 165, 0)')
  await expect(frame.locator('html')).toHaveCSS('overflow', 'hidden')
  await expect(frame.locator('.player-immersive')).toHaveCSS('overflow-y', 'auto')
  for (let i = 0; i < 3; i++) {
    await frame.getByRole('button', { name: '收起播放器', exact: true }).click()
    await expect(frame.locator('.player-mini')).toBeVisible()
    await expect(element).toHaveCSS('border-right-color', 'rgb(255, 255, 255)')
    await expect(element).toHaveCSS('border-bottom-color', 'rgb(255, 255, 255)')
    expect(await element.boundingBox()).toEqual(originalBox)
    await frame.getByRole('button', { name: '打开全屏播放器', exact: true }).click()
    await expect(element).toHaveCSS('border-bottom-color', 'rgb(23, 26, 30)')
  }
  await page.screenshot({ path: info.outputPath('own-frame-dark-edge-host-unchanged.png') })
  await frame.goto('about:blank')
  await expect(element).toHaveCSS('border-right-color', 'rgb(255, 255, 255)')
  await expect(element).toHaveCSS('border-bottom-color', 'rgb(255, 255, 255)')
  expect(await element.boundingBox()).toEqual(originalBox)
})

// 使用真实设置页的可滚动内容；不靠 overflow:hidden 或空夹具伪造“去掉滚动条”。
test('主内容不绘制滚动条但保留滚轮与键盘滚动，刷新和切页不改变可用宽度', async ({ page }, info) => {
  const prefix = prefixFor(info.project.name)
  // 设置删去两个外置文件选项后，高桌面可无需滚动；使用真实矮窗口建立可滚动场景。
  const viewport = page.viewportSize()
  if (viewport && viewport.width >= 900) await page.setViewportSize({ ...viewport, height: 600 })
  await page.goto(`${prefix}/settings`)
  const main = page.locator('#main-content')
  await expect(page.getByRole('heading', { name: '设置', exact: true })).toBeVisible()
  await expect.poll(() => main.evaluate((el) => el.scrollHeight > el.clientHeight)).toBe(true)
  const geometry = () =>
    main.evaluate((el) => ({ width: el.getBoundingClientRect().width, client: el.clientWidth }))
  const initial = await geometry()
  expect.soft(await main.evaluate((el) => getComputedStyle(el).scrollbarWidth)).toBe('none')
  expect.soft(initial.client).toBe(Math.round(initial.width))
  await page.screenshot({ path: info.outputPath('main-scrollbar.png') })
  await main.hover({ position: { x: 16, y: 40 } })
  await page.mouse.wheel(0, 240)
  await expect.poll(() => main.evaluate((el) => el.scrollTop)).toBeGreaterThan(0)
  await main.evaluate((el) => {
    el.scrollTop = 0
    el.focus({ preventScroll: true })
  })
  await page.keyboard.press('PageDown')
  await expect.poll(() => main.evaluate((el) => el.scrollTop)).toBeGreaterThan(0)
  await page.keyboard.press('End')
  await expect
    .poll(() => main.evaluate((el) => el.scrollHeight - el.clientHeight - el.scrollTop))
    .toBeLessThan(2)
  expect(await geometry()).toEqual(initial)
  const controls = await page.locator('.player-mini').boundingBox()
  await page.reload()
  await expect(page.getByRole('heading', { name: '设置', exact: true })).toBeVisible()
  expect(await geometry()).toEqual(initial)
  expect(await page.locator('.player-mini').boundingBox()).toEqual(controls)
  await page.getByRole('button', { name: '打开全屏播放器', exact: true }).click()
  await expect(page.locator('.player-immersive')).toBeVisible()
  await page.getByRole('button', { name: '收起播放器', exact: true }).click()
  await expect(main).toBeVisible()
  expect(await geometry()).toEqual(initial)
})

for (const colorScheme of ['light', 'dark'] as const) {
  const { label, immersive } = themes[colorScheme]
  test(`${label}系统主题下移动独立窗口避让四边安全区，背景铺满到设备边缘`, async ({ page }, info) => {
    test.skip(!info.project.name.endsWith('mobile'), '仅移动视口需要状态栏安全区回归')
    const prefix = prefixFor(info.project.name)
    await page.emulateMedia({ colorScheme })
    const applySafeArea = () =>
      page.evaluate(() => {
        const root = document.documentElement.style
        root.setProperty('--safe-area-top', '24px')
        root.setProperty('--safe-area-right', '28px')
        root.setProperty('--safe-area-bottom', '22px')
        root.setProperty('--safe-area-left', '26px')
      })

    await page.goto(`${prefix}/settings`)
    await applySafeArea()
    const { width, height } = page.viewportSize()!
    const shell = page.locator('.app-shell')
    const main = page.locator('#main-content')
    await expect(shell).toHaveCSS('padding-top', '24px')
    expect(await shell.boundingBox()).toMatchObject({ x: 0, y: 0, width, height })
    await expect(main).toHaveCSS('padding-right', '28px')
    await expect(main).toHaveCSS('padding-left', '28px')
    expect((await main.boundingBox())!.y).toBe(24)
    const mini = page.locator('.player-mini')
    await expect(mini).toHaveCSS('padding-right', '28px')
    await expect(mini).toHaveCSS('padding-left', '26px')
    await expect(mini).toHaveCSS('padding-bottom', '22px')
    expect(await mini.boundingBox()).toMatchObject({ y: height - 94, height: 94 })
    await page.setViewportSize({ width: 844, height: 390 })
    await expect(mini).toHaveCSS('padding-bottom', '4px')
    await expect.poll(() => mini.boundingBox()).toMatchObject({ y: 312, height: 78 })
    await page.setViewportSize({ width, height })

    await page.goto(`${prefix}/now-playing`)
    await applySafeArea()
    const player = page.locator('.player-immersive')
    await expect(player).toHaveCSS('background-color', immersive)
    expect(await player.boundingBox()).toMatchObject({ x: 0, y: 0, width, height })
    const header = (await player.locator('.player-immersive-header').boundingBox())!
    const footer = (await player.locator('.player-immersive-footer').boundingBox())!
    expect(header.y).toBeGreaterThanOrEqual(24)
    expect(footer.y + footer.height).toBeLessThanOrEqual(height - 22 + 1)
    for (const control of [header, footer]) {
      expect(control.x).toBeGreaterThanOrEqual(26)
      expect(control.x + control.width).toBeLessThanOrEqual(width - 28)
    }
  })
}

test('本地歌词来源刷新后保持，短窗可以滚动到全部操作', async ({ page, request }, info) => {
  const prefix = prefixFor(info.project.name)
  const { dataIdentity } = await (await request.get(prefix + '/api/v1/auth/session')).json()
  await page.addInitScript(({ generation }) => {
    const track = {
      id: 'local:' + 'c'.repeat(64),
      providerId: 'local',
      title: '月光下的慢舞',
      artist: '远山',
      album: '夜色',
      duration: 180,
      coverUrl: '',
      qualities: ['128k'],
      canDownload: false,
    }
    localStorage.setItem(
      'melora:client-data-identity:v1',
      JSON.stringify({ version: 1, generation, legacyFallback: false }),
    )
    localStorage.setItem(
      'melora:player-session:v1:queue:data:' + generation,
      JSON.stringify({ version: 1, track, queue: [track] }),
    )
    localStorage.setItem(
      'melora:player-session:v1:playback:data:' + generation,
      JSON.stringify({
        version: 1,
        trackId: track.id,
        position: 12,
        duration: 180,
        quality: '128k',
        mode: 'list',
      }),
    )
  }, dataIdentity)
  await page.route('**/api/v1/client-state', (route) =>
    route.fulfill(
      route.request().method() === 'GET'
        ? { json: { preferences: { rememberProgress: true } } }
        : { status: 204 },
    ),
  )
  await page.route('**/api/v1/local-music/*/lyrics*', (route) =>
    route.fulfill({ json: { source: '内嵌歌词', lines: [{ time: 1, text: '本地原文' }] } }),
  )
  await page.route('**/api/v1/local-music/*/match*', (route) =>
    route.fulfill({ body: 'null', contentType: 'application/json' }),
  )
  await page.goto(prefix + '/now-playing?view=lyrics')
  const dialog = page.getByRole('dialog', { name: '歌词来源' })
  const open = async () => {
    await page.getByRole('button', { name: '展开歌词设置' }).click()
    await page.getByRole('button', { name: '歌词来源' }).click()
    await expect(dialog).toBeVisible()
  }
  await open()
  await expect(dialog.getByRole('button', { name: '逐字优先' })).toHaveAttribute('aria-pressed', 'true')
  await dialog.screenshot({ path: info.outputPath('local-lyric-source.png') })
  await dialog.getByRole('button', { name: '仅本地' }).click()
  await expect(dialog).toBeHidden()
  await page.reload()
  await open()
  await expect(dialog.getByRole('button', { name: '仅本地' })).toHaveAttribute('aria-pressed', 'true')
  await expect(dialog.getByRole('button', { name: '手动搜索' })).toBeDisabled()
  await page.setViewportSize({ width: 300, height: 220 })
  await page.addStyleTag({ content: 'html { font-size: 24px !important; }' })
  await expect(dialog).toBeVisible()
  await expect.poll(() => dialog.evaluate((el) => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
  const search = dialog.getByRole('button', { name: '手动搜索' })
  await search.scrollIntoViewIfNeeded()
  await expect(search).toBeInViewport()
  await dialog.getByRole('button', { name: '逐字优先' }).click()
  await expect(dialog).toBeHidden()
})
