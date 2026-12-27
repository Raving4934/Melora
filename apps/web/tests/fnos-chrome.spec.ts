import { expect, test, type Locator, type Page } from '@playwright/test'

const prefix = '/app/melora'
const inset = { top: 24, right: 12, bottom: 18, left: 8 }
const menuSize = { width: 96, height: 52 }

test.use({
  userAgent: 'Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Mobile FNAppVer/1.36.0',
  serviceWorkers: 'block',
})

async function applyInsets(page: Page) {
  await page.evaluate((inset) => {
    const root = document.documentElement.style
    for (const [edge, size] of Object.entries(inset)) root.setProperty(`--safe-area-${edge}`, `${size}px`)
  }, inset)
}

async function expectCapsuleClear(page: Page, controls: Locator) {
  await expect(controls.first()).toBeVisible()
  await expect
    .poll(() =>
      controls.evaluateAll(
        (nodes, { inset, menuSize }) => {
          const left = innerWidth - inset.right - menuSize.width
          const bottom = inset.top + menuSize.height
          return nodes
            .filter((node) => {
              const rect = node.getBoundingClientRect()
              return rect.width && rect.height && rect.right > left + 1 && rect.top < bottom - 1
            })
            .map((node) => node.getAttribute('aria-label') || node.textContent?.trim())
        },
        { inset, menuSize },
      ),
    )
    .toEqual([])
  expect(await page.locator('html').evaluate((html) => html.scrollWidth)).toBe(page.viewportSize()!.width)
}

async function expectMenuCenter(control: Locator) {
  await expect(control).toBeVisible()
  const box = (await control.boundingBox())!
  expect(box.y + box.height / 2).toBeCloseTo(inset.top + menuSize.height / 2, 0)
}

test('飞牛吸顶栏与本地歌曲首行同高，滚动后顶部不露出列表', async ({ page }) => {
  await page.setViewportSize({ width: 411, height: 714 })
  for (const path of [
    '/search',
    '/discover',
    '/audiobooks',
    '/',
    '/playlists',
    '/library',
    '/settings',
    '/downloads',
  ]) {
    await page.goto(prefix + path)
    await applyInsets(page)
    const bar = page.locator('.chrome-strip')
    const menu = bar.getByRole('button', { name: '打开侧栏' })
    await expectMenuCenter(menu)
    // 即使测试数据为空也让页面产生真实滚动，检查吸顶时的遮挡。
    await bar.evaluate((node) => {
      const spacer = document.createElement('div')
      spacer.style.height = '150vh'
      node.parentElement!.append(spacer)
    })
    const content = page.locator('.main-content')
    await content.evaluate((node) => (node.scrollTop = 160))
    await expect.poll(() => content.evaluate((node) => node.scrollTop)).toBeGreaterThan(0)
    await expectMenuCenter(menu)
    expect((await bar.boundingBox())!.y).toBe(inset.top)
    expect(
      await bar.evaluate((node) =>
        node.contains(
          document.elementFromPoint(20, node.closest('.main-content')!.getBoundingClientRect().top + 1),
        ),
      ),
    ).toBe(true)
    if (path === '/search') {
      const tabs = bar.getByRole('group', { name: '搜索类型' })
      await expectMenuCenter(tabs)
      await expectCapsuleClear(page, tabs.getByRole('button'))
    }
  }
})

test('飞牛手机保留本地曲库操作和侧栏，歌单筛选完整保留', async ({ page }) => {
  await page.route('**/api/v1/auth/session', async (route) => {
    const response = await route.fetch()
    const session = await response.json()
    await route.fulfill({ response, json: { ...session, localMusicEnabled: true } })
  })
  await page.setViewportSize({ width: 320, height: 600 })
  await page.goto(prefix + '/local-music')
  await applyInsets(page)
  await expect(page.locator('html')).toHaveAttribute('data-fnos-mobile', 'custom')
  const bar = page.locator('.local-title-bar')
  await expect(bar.getByRole('heading', { name: '本地歌曲' })).toBeVisible()
  await expectMenuCenter(bar.getByRole('button', { name: '打开侧栏' }))
  await expectCapsuleClear(page, bar.getByRole('button'))
  await expect(page.locator('.app-shell')).toHaveCSS('padding-top', `${inset.top}px`)
  await expect(page.locator('.mini-player')).toHaveCSS('padding-bottom', `${inset.bottom}px`)
  await expect(page.locator('.mini-player .player-mini-progress')).toHaveCount(0)
  await bar.getByRole('button', { name: '搜索本地歌曲' }).click()
  const search = page.getByRole('searchbox', { name: '搜索本地歌曲' })
  await expect(search).toBeFocused()
  await expectCapsuleClear(page, page.getByRole('button', { name: '取消搜索' }))
  await page.getByRole('button', { name: '取消搜索' }).click()
  await bar.getByRole('button', { name: '打开侧栏' }).click()
  const drawer = page.getByRole('navigation', { name: '主导航' })
  await drawer.getByRole('link', { name: '歌单', exact: true }).click()
  const catalog = page.locator('.catalog-header')
  await expectCapsuleClear(page, catalog.getByRole('button'))
  expect((await catalog.locator('.playlist-tools').boundingBox())!.y).toBeGreaterThanOrEqual(
    inset.top + menuSize.height,
  )
})

test('飞牛本地歌曲滚入模糊区，标题与胶囊保持对齐，短窗回退无重叠', async ({ page }, info) => {
  await page.route('**/api/v1/auth/session', async (route) => {
    const response = await route.fetch()
    await route.fulfill({ response, json: { ...(await response.json()), localMusicEnabled: true } })
  })
  const tracks = Array.from({ length: 60 }, (_, i) => ({
    id: 'local:' + i.toString(16).padStart(64, '0'),
    title: '本地歌曲 ' + (i + 1),
    fileName: '音乐 ' + (i + 1) + '.flac',
    providerId: 'local',
    artist: '本地歌手',
    duration: 180,
    qualities: ['flac'],
  }))
  await page.route('**/api/v1/local-music?*', (route) =>
    route.fulfill({ json: { configured: true, tracks } }),
  )
  await page.setViewportSize({ width: 411, height: 714 })
  await page.goto(prefix + '/local-music')
  await applyInsets(page)
  const header = page.locator('.local-music-header')
  const list = page.locator('.local-music-list')
  await expect(list).toBeVisible()
  const mask = header.locator('.chrome-backdrop')
  await expect(mask).toBeVisible()
  await expect(mask.locator('span').last()).toHaveCSS('backdrop-filter', 'blur(15px)')
  const bottom = await header.evaluate((node) => node.getBoundingClientRect().bottom)
  const first = list.locator('li').first()
  expect((await first.boundingBox())!.y).toBe(bottom)
  await list.evaluate((node) => (node.scrollTop = 40))
  expect((await first.boundingBox())!.y).toBe(bottom - 40)
  expect((await list.boundingBox())!.y).toBeLessThanOrEqual(bottom - 40)
  await expectMenuCenter(header.getByRole('button', { name: '打开侧栏' }))
  for (const theme of ['light', 'dark']) {
    await page.locator('html').evaluate((node, value) => (node.dataset.theme = value), theme)
    await page.screenshot({ path: info.outputPath('local-' + theme + '.png'), scale: 'css' })
  }
  await page.setViewportSize({ width: 411, height: 340 })
  await expect(mask).toBeHidden()
  expect((await list.boundingBox())!.y).toBe(
    await header.evaluate((node) => node.getBoundingClientRect().bottom),
  )
})

test('飞牛窄屏的设置分类和清除记录操作避开胶囊', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 600 })
  await page.goto(prefix + '/settings#local-music-settings')
  await applyInsets(page)
  const nav = page.getByRole('navigation', { name: '设置分类' })
  await expectCapsuleClear(page, nav.getByRole('link'))
  await expect(nav.getByRole('heading', { name: '设置' })).toBeVisible()
  await page.goto(prefix + '/downloads')
  await applyInsets(page)
  await expectCapsuleClear(page, page.locator('.downloads-overview button'))
})

test('飞牛短横窗的筛选抽屉留出胶囊并可滚动关闭', async ({ page }) => {
  await page.route('**/api/v1/playlist-categories?*', (route) =>
    route.fulfill({
      json: {
        categories: Array.from({ length: 36 }, (_, i) => ({
          id: String(i + 1),
          name: '测试分类 ' + (i + 1),
          group: '曲风',
        })),
      },
    }),
  )
  await page.setViewportSize({ width: 640, height: 264 })
  await page.goto(prefix + '/playlists?source=demo')
  await applyInsets(page)
  await page.locator('html').evaluate((html) => (html.style.fontSize = '18px'))
  const category = page.getByRole('button', { name: '选择歌单分类' })
  await expect(category).toBeVisible()
  await category.click()
  const dialog = page.getByRole('dialog')
  await expect(dialog).toBeVisible()
  await expect
    .poll(async () => (await dialog.boundingBox())!.y)
    .toBeGreaterThanOrEqual(inset.top + menuSize.height - 1)
  await expect
    .poll(async () => {
      const box = (await dialog.boundingBox())!
      return box.y + box.height
    })
    .toBeLessThanOrEqual(265)
  await expectCapsuleClear(page, dialog.getByRole('button', { name: '关闭', exact: true }))
  const lastCategory = dialog.getByRole('button', { name: '测试分类 36', exact: true })
  await lastCategory.scrollIntoViewIfNeeded()
  await expect(lastCategory).toBeInViewport()
  await expect.poll(() => dialog.evaluate((element) => element.scrollTop)).toBeGreaterThan(0)
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await expect(dialog).toHaveCount(0)
  await expect(category).toBeFocused()
})

test('飞牛播放器、队列和沉浸模式避开系统控件', async ({ page, request }) => {
  const response = await request.get(prefix + '/api/v1/auth/session')
  expect(response.ok()).toBe(true)
  const { dataIdentity } = await response.json()
  const track = {
    id: 'demo:fnos-player-layout',
    providerId: 'demo',
    title: '飞牛播放器回归',
    album: '测试专辑',
    artist: '测试歌手',
    duration: 160,
    coverUrl: '/covers/dusk.svg',
    qualities: ['128k'],
  }
  await page.addInitScript(
    ({ identity, track }) => {
      localStorage.setItem(
        'melora:client-data-identity:v1',
        JSON.stringify({ version: 1, generation: identity.generation, legacyFallback: false }),
      )
      localStorage.setItem(
        `melora:player-session:v1:queue:data:${identity.generation}`,
        JSON.stringify({ version: 1, track, queue: [track] }),
      )
    },
    { identity: dataIdentity, track },
  )
  // 只验证当前队列的布局，避免先前的文件打开用例通过共享播放记录替换它。
  await page.route('**/api/v1/client-state', (route) =>
    route.fulfill({ json: { preferences: { autoPlay: false } } }),
  )
  await page.route('**/api/v1/tracks/*/lyrics', (route) =>
    route.fulfill({ json: { lines: [{ time: 0, text: '测试歌词' }] } }),
  )
  await page.setViewportSize({ width: 320, height: 560 })
  await page.goto(prefix + '/now-playing')
  await applyInsets(page)
  const player = page.locator('.player-immersive')
  await expect(player).toHaveAttribute('data-title', track.title)
  await expectCapsuleClear(page, player.locator('.player-immersive-header button'))
  await player.getByRole('button', { name: '播放队列', exact: true }).click()
  const queue = player.getByRole('region', { name: '播放队列' })
  await expectCapsuleClear(page, queue.locator('.queue-heading button'))
  const original = page.viewportSize()!
  for (const [width, height, size] of [
    [300, 220, 150],
    [670, 511, 170],
  ]) {
    await page.setViewportSize({ width, height })
    await page.evaluate((scale) => {
      document.documentElement.style.fontSize = scale + '%'
    }, size)
    await expectCapsuleClear(page, queue.locator('.queue-heading button'))
    await expect
      .poll(() => queue.locator('.queue-list').evaluate((list) => list.clientHeight))
      .toBeGreaterThanOrEqual(44)
  }
  await page.evaluate(() => document.documentElement.style.removeProperty('font-size'))
  await page.setViewportSize(original)
  await queue.getByRole('button', { name: '收起播放队列' }).click()
  await page.setViewportSize({ width: 640, height: 360 })
  await expect(player).toHaveAttribute('data-wide', 'true')
  await expectCapsuleClear(page, player.locator('.player-immersive-header button'))
  await expectCapsuleClear(page, player.locator('.player-page-tabs button'))
  await player.getByRole('button', { name: '选择封面类型', exact: true }).click()
  await player.getByRole('button', { name: '进入沉浸模式' }).click()
  await expect(player).toHaveAttribute('data-immersed', 'true')
  await expect(player).toHaveCSS('padding-top', `${inset.top + menuSize.height}px`)
})

test('飞牛搜索栏使用公共分层模糊，不遮挡热搜标题或结果摘要', async ({ page }, info) => {
  await page.setViewportSize({ width: 411, height: 714 })
  await page.route('**/api/v1/providers', (route) =>
    route.fulfill({
      json: [
        { id: 'wy', name: '网易云音乐', enabled: true },
        { id: 'kw', name: '酷我音乐', enabled: true },
      ],
    }),
  )
  await page.route('**/api/v1/search/hot?*', (route) =>
    route.fulfill({
      json: {
        words: Array.from({ length: 6 }, (_, i) => ({
          term: '示例歌曲 ' + (i + 1),
          source: i % 2 ? 'kw' : 'wy',
        })),
      },
    }),
  )
  await page.route('**/api/v1/search?*', (route) => route.fulfill({ json: { tracks: [], total: 0 } }))
  for (const q of ['', '?q=melora']) {
    await page.goto(prefix + '/search' + q)
    const heading = page.locator(q ? '.search-summary' : '.hot-search .starter-heading')
    await expect(heading).toBeVisible()
    await expect(page.locator('.search-controls')).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
    const mask = page.locator('.search-controls .chrome-backdrop')
    await expect(mask).toBeVisible()
    expect(
      await mask.locator('span').evaluateAll((nodes) => nodes.map((n) => getComputedStyle(n).backdropFilter)),
    ).toEqual(['blur(2px)', 'blur(6px)', 'blur(15px)'])
    const bottom = await mask.evaluate((el) => el.getBoundingClientRect().bottom)
    expect((await heading.boundingBox())!.y).toBeGreaterThanOrEqual(bottom)
    if (!q) {
      await expect(page.getByText('示例歌曲 1', { exact: true })).toBeVisible()
      await page.screenshot({ path: info.outputPath('hot.png'), scale: 'css' })
    }
  }
})

test('飞牛平台名称保持单行，歌单分类与平台同排，展开后列表位置不动', async ({ page }, info) => {
  const providers = ['kw', 'kg', 'tx', 'wy', 'mg'].map((id) => ({ id, name: id, enabled: true }))
  await page.route('**/api/v1/providers', (route) => route.fulfill({ json: providers }))
  await page.route('**/api/v1/charts?*', (route) => route.fulfill({ json: [] }))
  await page.route('**/api/v1/playlist-categories?*', (route) => route.fulfill({ json: { categories: [] } }))
  await page.route('**/api/v1/playlists?*', (route) => route.fulfill({ json: { items: [], total: 0 } }))
  const trigger = page.getByRole('button', { name: /切换平台，当前/ })
  for (const width of [411, 320]) {
    await page.setViewportSize({ width, height: 720 })
    for (const scope of ['榜单', '歌单']) {
      await page.goto(prefix + (scope === '榜单' ? '/?source=kw' : '/playlists?source=kw'))
      const header = page.locator('.catalog-header')
      await expect(trigger).toBeEnabled()
      const before = (await header.boundingBox())!.height
      if (scope === '歌单') {
        const tags = page.getByRole('button', { name: '选择歌单分类' })
        await expect(tags).toBeVisible()
        const category = (await tags.boundingBox())!
        const platform = (await trigger.boundingBox())!
        expect(category.y).toBeCloseTo(platform.y, 0)
        expect(category.x + category.width).toBeLessThanOrEqual(platform.x + 1)
        await expect(header.getByRole('heading', { name: '歌单广场' })).toBeVisible()
        await page.screenshot({
          path: info.outputPath('filters' + width + '.png'),
          scale: 'css',
          clip: { x: 0, y: 0, width, height: 136 },
        })
      }
      await trigger.click()
      const options = page.getByRole('group', { name: '选择' + scope + '平台' })
      const wy = options.getByRole('button', { name: '网易云音乐' })
      await expect(wy).toBeVisible()
      expect(await wy.innerText()).toBe('网易云')
      expect(await options.evaluate((group) => group.scrollWidth <= group.clientWidth + 1)).toBe(true)
      expect(
        await options
          .getByRole('button')
          .evaluateAll((nodes) =>
            nodes.every(
              (n) => n.scrollWidth <= n.clientWidth + 1 && getComputedStyle(n).whiteSpace === 'nowrap',
            ),
          ),
      ).toBe(true)
      if (scope === '歌单') {
        await expect(header.getByRole('heading', { name: '歌单广场' })).toBeVisible()
        expect((await header.boundingBox())!.height).toBe(before)
      }
      await page.screenshot({
        path: info.outputPath(scope + width + '.png'),
        scale: 'css',
        clip: { x: 0, y: 0, width, height: 136 },
      })
      await wy.click()
      await expect(trigger).toHaveAccessibleName('切换平台，当前网易云音乐')
      await expect(trigger).toBeFocused()
    }
  }
})

test('飞牛歌单详情吸顶时搜索、多选和批量操作避开胶囊，圆角下没有歌曲穿透', async ({ page }, info) => {
  const tracks = Array.from({ length: 48 }, (_, i) => ({
    id: 'demo:song-' + i,
    providerId: 'demo',
    title: '测试歌曲' + i,
    artist: '演唱者',
    album: '',
    coverUrl: '',
    duration: 90,
    qualities: [],
    canDownload: false,
  }))
  await page.route('**/api/v1/playlists/demo%3Along**', (route) =>
    route.fulfill({
      json: {
        id: 'demo:long',
        providerId: 'demo',
        title: '测试歌单',
        trackCount: tracks.length,
        coverUrl: '',
        tracks,
      },
    }),
  )
  await page.goto(prefix + '/playlists/demo:long')
  await applyInsets(page)
  const tools = page.locator('.detail-list > .detail-tools')
  const filter = tools.getByRole('searchbox', { name: '筛选歌曲' })
  await expect(filter).toBeVisible()
  for (const width of [411, 320, 600]) {
    await page.setViewportSize({ width, height: 714 })
    await page.locator('.main-content').evaluate((node) => (node.scrollTop = 690))
    await expect.poll(async () => Math.round((await tools.boundingBox())!.y)).toBe(inset.top)
    await expectCapsuleClear(page, tools.locator('button, .detail-search'))
    expect(
      await tools.evaluate((node) => {
        const rect = node.getBoundingClientRect()
        return node.contains(document.elementFromPoint(rect.left + 1, rect.top + 1))
      }),
    ).toBe(true)
    await page.screenshot({
      path: info.outputPath('detail-' + width + '.png'),
      scale: 'css',
      animations: 'disabled',
    })
    const select = tools.getByRole('button', { name: '多选', exact: true })
    expect(await select.evaluate((node) => parseFloat(getComputedStyle(node).fontSize))).toBeGreaterThan(0)
    await select.click()
    await expect(tools.getByRole('button', { name: '取消', exact: true })).toBeVisible()
    await expectCapsuleClear(page, tools.locator('button, .detail-count'))
    await tools.getByRole('button', { name: '取消', exact: true }).click()
  }
})

test('飞牛在线歌单抽屉避开胶囊，短窗和大字号下仍可操作', async ({ page }) => {
  for (const size of [
    { width: 320, height: 600 },
    { width: 300, height: 220 },
  ]) {
    await page.setViewportSize(size)
    await page.goto(prefix + '/library?tab=created')
    await applyInsets(page)
    if (size.height === 220) await page.evaluate(() => (document.documentElement.style.fontSize = '22px'))
    await expectCapsuleClear(page, page.locator('.list-toolbar .list-tools button'))
    await page.getByRole('button', { name: '导入在线歌单' }).click()
    const dialog = page.getByRole('dialog')
    const close = dialog.getByRole('button', { name: '关闭' })
    await expectCapsuleClear(page, close)
    await dialog.getByLabel('歌单分享链接或文本').fill('https://music.163.com/playlist?id=999')
    await dialog.getByRole('button', { name: '读取歌单' }).click({ trial: true })
    await close.click()
    await expect(dialog).not.toBeVisible()
  }
})

test('飞牛歌单操作在胶囊下方保持单行，收藏前后刷新按钮不跳位', async ({ page }, info) => {
  const id = 'kg:playlist_987'
  const item = {
    id,
    providerId: 'kg',
    title: '公路音乐精选：日落前最后一程',
    trackCount: 2,
    coverUrl: '',
    tracks: [1, 2].map((i) => ({
      id: 'kg:' + i,
      providerId: 'kg',
      title: '歌曲' + i,
      artist: '歌手',
      duration: 100,
      coverUrl: '',
      qualities: [],
    })),
  }
  await page.route('**/api/v1/playlists/kg%3Aplaylist_987**', (route) => route.fulfill({ json: item }))
  let liked = false
  await page.route('**/api/v1/library/favorites/playlists', (route) =>
    route.fulfill({ json: liked ? [item] : [] }),
  )
  await page.route('**/api/v1/library/favorites/playlists/kg%3Aplaylist_987', (route) => {
    liked = route.request().method() === 'POST'
    return route.fulfill({ json: { ok: true } })
  })
  await page.goto(prefix + '/playlists/' + id)
  await applyInsets(page)
  const hero = page.locator('.detail-hero')
  const actions = hero.getByRole('button')
  await expect(actions).toHaveCount(4)
  const refresh = hero.getByRole('button', { name: '刷新歌单' })
  const favorite = hero.getByRole('button', { name: '收藏歌单' })
  await expect(favorite).toBeEnabled()
  for (const width of [390, 300, 320, 360, 411, 600]) {
    await page.setViewportSize({ width, height: 740 })
    await expectCapsuleClear(page, hero.locator('.detail-byline a, .detail-byline span, h1, button'))
    await expect(refresh).toBeInViewport({ ratio: 1 })
    if (width === 300)
      await page.screenshot({
        path: info.outputPath('playlist-narrow.png'),
        scale: 'css',
        animations: 'disabled',
      })
    const centers = await actions.evaluateAll((nodes) =>
      nodes.map((node) => {
        const rect = node.getBoundingClientRect()
        return rect.top + rect.height / 2
      }),
    )
    expect(Math.max(...centers) - Math.min(...centers)).toBeLessThan(1)
  }
  await page.setViewportSize({ width: 390, height: 740 })
  await page.emulateMedia({ colorScheme: 'dark' })
  const initial = await refresh.boundingBox()
  await favorite.click()
  await expect(hero.getByRole('button', { name: '已收藏' })).toBeEnabled()
  await expect(hero.getByRole('button', { name: '导入为自建歌单' })).toBeVisible()
  expect(await refresh.boundingBox()).toEqual(initial)
  await page.screenshot({ path: info.outputPath('playlist.png'), scale: 'css', animations: 'disabled' })
})

test('飞牛最近播放分类整行展示数量，清空按钮保留在胶囊左边', async ({ page }, info) => {
  const entries = Array.from({ length: 2 }, (_, i) => ({
    track: {
      id: 'kg:' + i,
      providerId: 'kg',
      title: '歌曲' + i,
      artist: '歌手',
      duration: 100,
      coverUrl: '',
      qualities: [],
    },
    kind: i ? 'playlist' : 'track',
    contextId: i ? 'kg:playlist_123' : undefined,
    playedAt: 100 + i,
  }))
  await page.route('**/api/v1/library/history/entries', (route) => route.fulfill({ json: entries }))
  await page.goto(prefix + '/library?tab=history')
  await applyInsets(page)
  const tabs = page.getByRole('tablist', { name: '播放记录筛选' })
  const counts = tabs.locator('small')
  await expect(counts).toHaveText(['3', '2', '1', '0', '0'])
  for (const width of [390, 300, 320, 360, 411, 600]) {
    await page.setViewportSize({ width, height: 740 })
    await expectCapsuleClear(page, page.locator('.list-header button'))
    await expect(page.getByRole('button', { name: '清空记录' })).toBeEnabled()
    const dimensions = await counts.evaluateAll((nodes) =>
      nodes.map((node) => {
        const rect = node.getBoundingClientRect()
        return (
          rect.width >= node.scrollWidth - 1 &&
          rect.height >= 10 &&
          getComputedStyle(node).clipPath === 'none'
        )
      }),
    )
    expect(dimensions.every(Boolean)).toBe(true)
    const row = (await tabs.boundingBox())!
    expect(Math.abs(width - row.x - row.width - row.x)).toBeLessThanOrEqual(1)
    expect(await tabs.evaluate((el) => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
  }
  await page.setViewportSize({ width: 390, height: 740 })
  await page.screenshot({ path: info.outputPath('history.png'), scale: 'css', animations: 'disabled' })
  await page.setViewportSize({ width: 320, height: 740 })
  await tabs.getByRole('tab', { name: /^单曲/ }).click()
  await expect(counts).toHaveText(['3', '2', '1', '0', '0'])
  await expectCapsuleClear(page, page.locator('.list-header button'))
  const before = await tabs.boundingBox()
  entries.push(
    ...Array.from({ length: 98 }, (_, index) => ({
      ...entries[0]!,
      track: { ...entries[0]!.track, id: 'kg:' + (index + 2) },
    })),
  )
  await page.reload()
  await applyInsets(page)
  await expect(counts).toHaveText(['101', '100', '1', '0', '0'])
  await expect(tabs).toBeInViewport({ ratio: 1 })
  expect(await tabs.boundingBox()).toEqual(before)
  expect(await tabs.evaluate((el) => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)

  // 不同系统的等宽数字字宽不同，窄屏也要放得下三位计数。
  await page.addStyleTag({ content: '.list-filters small { font-family: "DejaVu Sans", monospace }' })
  await page.setViewportSize({ width: 300, height: 740 })
  const sizes = await tabs.evaluate((el) => ({
    width: el.clientWidth,
    content: el.scrollWidth,
    targets: Array.from(el.querySelectorAll('button'), (button) => button.getBoundingClientRect().width),
  }))
  expect(sizes.content).toBeLessThanOrEqual(sizes.width + 1)
  expect(Math.min(...sizes.targets)).toBeGreaterThanOrEqual(44)
})
