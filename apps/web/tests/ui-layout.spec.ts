import { expect, test, type Locator, type Page } from '@playwright/test'
import type { Collection, HistoryEntry, Track } from '../src/lib/types'

// 只纳入 desktop 项目；两个 describe 自设视口，避免被 mobile 项目重复执行。
// 全部 API/媒体/封面在浏览器 route 中隔离；不使用 request fixture 清理或写真实后端。
// 不在此文件启动服务器或构建 dist，运行时由主线准备现有 E2E 服务。
const demoOrigin = 'http://127.0.0.1:3781'
const fixtureOrigin = 'https://ui-layout.invalid'
const firstTitle = 'Maple Leaf Rag · 1906 年录音'
const firstID = 'demo:maple-leaf-rag-1906'
const commonCategories = ['华语', '流行', '欧美', '民谣', '电子', '轻音乐', 'ACG', '运动']
const rareCategory = '场景分类40'
const tracks: Track[] = Array.from({ length: 24 }, (_, index) => ({
  id: index === 0 ? firstID : `demo:layout-track-${index}`,
  providerId: 'demo',
  title:
    index === 0
      ? firstTitle
      : `布局演示歌曲 ${index + 1} · 一个包含中英文的较长歌曲标题 Long Recording Title`,
  artist: '演示歌手 · 长姓名与协作艺术家',
  album: '布局回归专辑 · Complete Demo Recordings',
  duration: 30,
  coverUrl: `${fixtureOrigin}/covers/track.svg`,
  qualities: ['standard'],
  canDownload: true,
}))
const charts: Collection[] = Array.from({ length: 6 }, (_, index) => ({
  id: `demo:layout-chart-${index}`,
  providerId: 'demo',
  title: `演示榜单 ${index + 1}`,
  description: '封面本身已印有榜单名称，界面标题应置于图外，不可再次叠在图上。',
  coverUrl: `${fixtureOrigin}/covers/chart-${index}.svg`,
  trackCount: tracks.length,
  category: '演示',
  tracks,
}))
const categories = [
  { id: 'all', name: '全部', group: '' },
  ...commonCategories.map((name) => ({ id: name, name, group: '常用' })),
  ...Array.from({ length: 40 }, (_, index) => ({
    id: `场景分类${index + 1}`,
    name: `场景分类${index + 1}`,
    group: '场景',
  })),
]
function playlists(category = 'all', page = 1): Collection[] {
  return Array.from({ length: 24 }, (_, index) => ({
    id: `demo:layout-playlist-${page}-${index}`,
    providerId: 'demo',
    title: `${category === 'all' ? '全部' : category} · 演示歌单 ${index + 1}`,
    description: '隔离的布局回归数据',
    coverUrl: `${fixtureOrigin}/covers/playlist.svg`,
    category,
    trackCount: tracks.length,
    playCount: 12500,
    tracks,
  }))
}
const book: Collection = {
  ...playlists()[0]!,
  id: 'kw:book_album_10250871',
  providerId: 'kw',
  title: '盗墓笔记',
  category: '有声专辑',
  trackCount: 250,
}
const played = { playCount: 1, completedCount: 0, skipCount: 0, listenedMs: 1_000 }
function silentWav() {
  const bytes = 8000 * 30 * 2
  const buffer = Buffer.alloc(44 + bytes)
  buffer.write('RIFF', 0)
  buffer.writeUInt32LE(36 + bytes, 4)
  buffer.write('WAVEfmt ', 8)
  buffer.writeUInt32LE(16, 16)
  buffer.writeUInt16LE(1, 20)
  buffer.writeUInt16LE(1, 22)
  buffer.writeUInt32LE(8000, 24)
  buffer.writeUInt32LE(16000, 28)
  buffer.writeUInt16LE(2, 32)
  buffer.writeUInt16LE(16, 34)
  buffer.write('data', 36)
  buffer.writeUInt32LE(bytes, 40)
  return buffer
}

async function installLayoutMock(page: Page, baseURL: string | undefined) {
  expect(baseURL, '布局用例只能连接既有 E2E Demo 静态入口').toBeTruthy()
  expect(new URL(baseURL!).origin).toBe(demoOrigin)
  const unexpected: string[] = []
  const favorites = new Set(tracks.map((track) => track.id))
  let history: HistoryEntry[] = [
    { ...played, track: tracks[0]!, kind: 'track', playedAt: 3 },
    { ...played, track: tracks[1]!, kind: 'playlist', contextId: playlists()[0]!.id, playedAt: 2 },
    {
      ...played,
      track: { ...tracks[2]!, id: 'kw:book_chapter_42' },
      kind: 'audiobook',
      contextId: book.id,
      playedAt: 1,
    },
  ]
  let wav: Buffer | undefined
  await page.route('**/*', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    const path = decodeURIComponent(url.pathname)
    const method = request.method()
    if (url.origin === fixtureOrigin && path.startsWith('/covers/')) {
      const chart = charts.find((item) => new URL(item.coverUrl).pathname === path)
      const title = chart?.title || 'Demo'
      // 模拟真实提供方已印字的封面；无需第三方封面、OCR 或截图像素快照。
      await route.fulfill({
        contentType: 'image/svg+xml',
        body: `<svg xmlns="http://www.w3.org/2000/svg" width="400" height="400"><rect width="400" height="400" fill="#365564"/><text x="200" y="210" text-anchor="middle" font-size="42" fill="white">${title}</text></svg>`,
      })
      return
    }
    if (url.origin === fixtureOrigin && path === '/audio.wav') {
      wav ??= silentWav()
      const range = /^bytes=(\d+)-(\d*)$/.exec(request.headers().range || '')
      const start = range ? Number(range[1]) : 0
      const end = range?.[2] ? Math.min(Number(range[2]), wav.length - 1) : wav.length - 1
      if (start > end || start >= wav.length) {
        await route.fulfill({ status: 416, headers: { 'Content-Range': `bytes */${wav.length}` } })
        return
      }
      await route.fulfill({
        status: range ? 206 : 200,
        contentType: 'audio/wav',
        headers: {
          'Accept-Ranges': 'bytes',
          'Access-Control-Allow-Origin': '*',
          ...(range ? { 'Content-Range': `bytes ${start}-${end}/${wav.length}` } : {}),
        },
        body: wav.subarray(start, end + 1),
      })
      return
    }
    if (url.origin === demoOrigin && path.startsWith('/api/v1/')) {
      const endpoint = path.slice('/api/v1'.length)
      if (method === 'GET' && endpoint === '/covers') {
        // 布局用例不做真实封面代理：拒绝后由 <img> 回退直连隔离的 fixture 封面。
        await route.fulfill({
          status: 400,
          json: { error: { code: 'cover_proxy_disabled', message: '布局用例直连封面' } },
        })
        return
      }
      let body: unknown
      if (method === 'GET') {
        if (endpoint === '/auth/session') body = { authenticated: true, required: false }
        else if (endpoint === '/providers')
          body = [
            {
              id: 'demo',
              name: '演示音源',
              enabled: true,
              isDemo: true,
              status: 'available',
              description: '浏览器内隔离的 Demo 数据',
              capabilities: {
                search: true,
                charts: true,
                playlists: true,
                recommendations: true,
                play: true,
                download: true,
              },
            },
          ]
        else if (endpoint === '/settings')
          body = {
            downloadRoot: '',
            concurrency: 1,
            writeMetadata: false,
            writeLyrics: false,
            writeCover: false,
            defaultQuality: 'standard',
            showDirect: true,
          }
        else if (endpoint === '/downloads') body = []
        else if (endpoint === '/audiobooks/ranks/13')
          body = {
            tab: { id: '13', name: '推荐' },
            tagId: '27',
            page: 1,
            pageSize: 20,
            total: 1,
            items: [book],
          }
        else if (endpoint === '/audiobooks/home') body = { channels: [], ranks: [] }
        else if (endpoint === '/recommendations/daily')
          body = {
            tracks: tracks.slice(0, 18),
            newTracks: tracks.slice(18),
            playlists: playlists().slice(0, 12),
            personalized: true,
            reason: '根据最近播放和收藏的歌手推荐',
          }
        else if (endpoint === '/charts') body = charts
        else if (endpoint === '/charts/featured')
          body = {
            items: charts.map((chart) => ({ ...chart, tracks: chart.tracks?.slice(0, 3) })),
            total: charts.length,
            batch: Number(url.searchParams.get('batch') || 1),
            batches: 1,
            unavailableIds: [],
          }
        else if (endpoint.startsWith('/charts/'))
          body = charts.find((item) => item.id === endpoint.slice('/charts/'.length))
        else if (endpoint === '/discovery/new-tracks')
          body = {
            title: '新歌速递',
            area: url.searchParams.get('area') || 'all',
            areas: [
              { id: 'all', name: '全部' },
              { id: 'zh', name: '华语' },
              { id: 'western', name: '欧美' },
            ],
            tracks,
          }
        else if (endpoint === '/playlist-categories') body = { categories }
        else if (endpoint === '/playlists')
          body = playlists(
            url.searchParams.get('category') || 'all',
            Number(url.searchParams.get('page') || 1),
          )
        else if (endpoint.startsWith('/playlists/')) body = playlists()[0]
        else if (endpoint === '/library/summary')
          body = {
            favoriteTracks: favorites.size,
            favoritePlaylists: 4,
            userPlaylists: 0,
            history: history.length,
            historyTracks: 1,
            historyPlaylists: 1,
            historyAudiobooks: 1,
          }
        else if (endpoint === '/library/favorites/tracks')
          body = tracks.filter((track) => favorites.has(track.id))
        else if (endpoint === '/library/favorites/playlists') body = [...playlists().slice(0, 3), book]
        else if (endpoint === '/library/playlists') body = []
        else if (endpoint === '/library/history/entries') {
          const kind = url.searchParams.get('kind')
          body = kind ? history.filter((entry) => entry.kind === kind) : history
        } else if (endpoint === '/search')
          body = {
            tracks,
            playlists: playlists(),
            total: tracks.length,
            artists: [],
            albums: [],
            page: 1,
            pageSize: 24,
          }
        else if (endpoint.endsWith('/play-info')) {
          const id = endpoint.slice('/tracks/'.length, -'/play-info'.length)
          if (tracks.some((track) => track.id === id))
            body = { trackId: id, url: `${fixtureOrigin}/audio.wav`, mimeType: 'audio/wav', direct: true }
        } else if (endpoint.endsWith('/lyrics'))
          body = { lines: [{ time: 0, text: '布局演示歌词' }], source: 'Demo' }
        else if (endpoint.startsWith('/tracks/'))
          body = tracks.find((track) => track.id === endpoint.slice('/tracks/'.length))
      } else if (endpoint === '/library/history' && method === 'POST') {
        const data = request.postDataJSON() as { trackId: string }
        const track = tracks.find((item) => item.id === data.trackId)
        if (track)
          history = [
            { ...played, track, kind: 'track', playedAt: history.length + 1 },
            ...history.filter((item) => item.track.id !== track.id),
          ]
        body = { ok: true }
      } else if (endpoint.startsWith('/library/favorites/tracks/') && ['POST', 'DELETE'].includes(method)) {
        const id = endpoint.slice('/library/favorites/tracks/'.length)
        if (method === 'POST') favorites.add(id)
        else favorites.delete(id)
        body = { ok: true }
      }
      if (body !== undefined) {
        await route.fulfill({
          json: body,
          ...(endpoint === '/playlists' ? { headers: { 'X-Melora-Has-More': 'false' } } : {}),
        })
        return
      }
      // 未声明 API 失败关闭，不能 route.continue() 读取或修改共享用户数据。
      unexpected.push(`${method} ${endpoint}`)
      await route.fulfill({
        status: 501,
        json: { error: { code: 'layout_mock_missing', message: '布局测试缺少 mock' } },
      })
      return
    }
    if (url.origin === demoOrigin && method === 'GET' && !path.startsWith('/api/')) {
      await route.continue() // 只加载现有 HTML、JS、CSS、字体等静态资源。
      return
    }
    unexpected.push(`${method} ${url.origin}${path}`)
    await route.abort('blockedbyclient')
  })
  return unexpected
}

const testWithMock = test.extend<{ layoutMock: void }>({
  layoutMock: [
    async ({ page, baseURL }, use) => {
      const unexpected = await installLayoutMock(page, baseURL)
      await use()
      expect(unexpected, '所有 API 和外部请求必须经过隔离 mock').toEqual([])
    },
    { auto: true },
  ],
})
testWithMock.use({ serviceWorkers: 'block', reducedMotion: 'reduce' })

const pages = [
  { path: '/', heading: '排行榜', items: 'article.board-peak', count: 3, songList: false },
  { path: '/discover', heading: '发现', items: '.discover-feature', count: 2, songList: false },
  { path: '/discover/daily', heading: '每日推荐', items: '.track-row', count: 10, songList: true },
  {
    path: '/playlists',
    heading: '歌单',
    items: '.collection-grid .collection-item',
    count: 24,
    songList: false,
  },
  { path: '/library?tab=tracks', heading: '我的收藏', items: '.track-row', count: 24, songList: true },
  { path: '/search?q=Maple', heading: '搜索', items: '.track-row', count: 24, songList: true },
]
async function openPage(page: Page, entry: (typeof pages)[number]) {
  await page.goto(entry.path)
  await expect(page.getByRole('heading', { name: entry.heading, exact: true, level: 1 })).toBeVisible()
  await expect(page.locator(entry.items)).toHaveCount(entry.count)
  if (entry.path === '/') await expect(page.locator('.board-peak button.board-song')).toHaveCount(9)
  if (entry.path === '/discover') {
    await expect(page.locator('.discover-playlists .collection-copy strong')).toHaveCount(6)
  }
  if (entry.path === '/playlists') {
    await expect(page.locator('.playlist-section .collection-copy strong')).toHaveCount(entry.count)
  }
  await page.evaluate(() => document.fonts.ready.then(() => undefined))
}
async function minimumFont(locator: Locator, minimum: number) {
  const visible = await locator.evaluateAll((elements) =>
    elements
      .filter((element) => {
        const box = element.getBoundingClientRect()
        const style = getComputedStyle(element)
        return box.width > 0 && box.height > 0 && style.visibility !== 'hidden' && Number(style.opacity) > 0
      })
      .map((element) => ({
        text: element.textContent?.trim(),
        size: Number.parseFloat(getComputedStyle(element).fontSize),
      })),
  )
  expect(visible.length, '字体断言必须命中实际可见的正文，不能空列表通过').toBeGreaterThan(0)
  for (const item of visible) expect(item.size, `文字字号不足：${item.text}`).toBeGreaterThanOrEqual(minimum)
}
async function readableText(page: Page, entry: (typeof pages)[number]) {
  if (entry.path === '/') {
    await minimumFont(page.locator('.board-peak-head h3, .board-song-copy strong'), 14)
    await minimumFont(page.locator('.board-song-copy small'), 12)
  } else if (entry.path === '/discover') {
    await minimumFont(page.locator('.discover-feature-copy strong, .collection-copy strong'), 14)
    await minimumFont(
      page.locator('.discover-feature-copy small, .collection-play-count, .discover-book-copy small'),
      12,
    )
  } else if (entry.songList) {
    await expect(page.locator('.track-row .track-main strong').first()).toBeVisible()
    await minimumFont(page.locator('.track-row .track-main strong'), 14)
    await minimumFont(
      page.locator('.track-main small, .track-artist, .track-artist small, .track-duration'),
      12,
    )
  } else {
    await minimumFont(page.locator('.collection-copy strong'), 14)
    await minimumFont(page.locator('.collection-meta'), 12)
  }
}

async function collectionTitlesDoNotCoverPlay(page: Page) {
  const collision = await page.locator('.collection-item').evaluateAll((items) =>
    items.flatMap((item) => {
      const title = item.querySelector('.collection-copy strong')
      const play = item.querySelector('.collection-actions button')
      if (!title || !play) return []
      const text = title.getBoundingClientRect()
      const button = play.getBoundingClientRect()
      const overlapX = Math.min(text.right, button.right) - Math.max(text.left, button.left)
      const overlapY = Math.min(text.bottom, button.bottom) - Math.max(text.top, button.top)
      return overlapX > 1 && overlapY > 1 ? [title.textContent] : []
    }),
  )
  expect(collision).toEqual([])
}
async function desktopWidth(page: Page) {
  const box = await page.locator('.content-inner').evaluate((element) => {
    const rect = element.getBoundingClientRect()
    const main = element.closest('main')!.getBoundingClientRect()
    const style = getComputedStyle(element)
    const left = rect.left + Number.parseFloat(style.paddingLeft) + Number.parseFloat(style.borderLeftWidth)
    const right =
      rect.right - Number.parseFloat(style.paddingRight) - Number.parseFloat(style.borderRightWidth)
    return {
      width: right - left,
      left: left - main.left,
      rightGap: main.right - right,
      available: main.width,
    }
  })
  expect(box.width, '大屏内容使用主栏至少 70% 宽度').toBeGreaterThanOrEqual(box.available * 0.7)
  expect(box.left, '主栏左侧留白不超过 10%').toBeLessThanOrEqual(box.available * 0.1 + 1)
  expect(box.rightGap, '主栏右侧留白不超过 10%').toBeLessThanOrEqual(box.available * 0.1 + 1)
  expect(box.left).toBeGreaterThanOrEqual(-1)
  expect(box.rightGap).toBeGreaterThanOrEqual(-1)
}
async function noHorizontalOverflow(page: Page) {
  const layout = await page.evaluate(() => {
    const main = document.querySelector('#main-content')
    const content = document.querySelector('.content-inner')
    const mainBox = main?.getBoundingClientRect()
    const contentBox = content?.getBoundingClientRect()
    // 铺到主栏边缘的顶栏和轮播可占用其留白，测量仍不允许任何元素撑宽主栏。
    const edges = Array.from(
      content?.querySelectorAll('.chrome-strip, .discover-scroll, .discover-playlists .query-skeleton') ?? [],
    )
      .map((node) => node.getBoundingClientRect())
      .filter((box) => box.width && box.height)
    const edgeOverflow = edges.some(
      (box) => !!mainBox && (box.left < mainBox.left - 1 || box.right > mainBox.right + 1),
    )
    const bleed = Math.max(0, ...edges.map((box) => box.right - (contentBox?.right ?? innerWidth)))
    return {
      viewport: innerWidth,
      root: document.documentElement.scrollWidth,
      body: document.body.scrollWidth,
      mainOverflow: main ? main.scrollWidth - main.clientWidth : 0,
      contentOverflow: content ? content.scrollWidth - content.clientWidth : 0,
      edgeOverflow,
      bleed,
      left: contentBox?.left ?? 0,
      right: contentBox?.right ?? innerWidth,
    }
  })
  expect(layout.root).toBeLessThanOrEqual(layout.viewport + 1)
  expect(layout.body).toBeLessThanOrEqual(layout.viewport + 1)
  expect(layout.mainOverflow, '不能仅靠根 overflow:hidden 掩盖主内容溢出').toBeLessThanOrEqual(1)
  expect(layout.edgeOverflow, '铺到边缘的工具栏和轮播仍须位于主栏内').toBe(false)
  expect(layout.contentOverflow - Math.ceil(layout.bleed)).toBeLessThanOrEqual(1)
  expect(layout.left).toBeGreaterThanOrEqual(-1)
  expect(layout.right).toBeLessThanOrEqual(layout.viewport + 1)
}
// 窄栏把收藏、下载等完整操作放在歌曲菜单，行内只留能容纳的快捷按钮。
async function mobileTrackGeometry(page: Page, selector = '.track-row') {
  const geometry = await page.locator(selector).evaluateAll((elements) => {
    const box = (element: Element) => {
      const rect = element.getBoundingClientRect()
      return {
        left: rect.left,
        right: rect.right,
        top: rect.top,
        bottom: rect.bottom,
        width: rect.width,
        height: rect.height,
      }
    }
    return elements.map((row, index) => {
      const main = row.querySelector('.track-main')
      const title = row.querySelector('.track-main strong')
      const actions = row.querySelector('.track-actions')
      if (!main || !title || !actions) return { index, missing: true } as const
      const buttons = [...actions.querySelectorAll('button')]
        .filter((button) => {
          const rect = button.getBoundingClientRect()
          return rect.width > 0 && rect.height > 0 && getComputedStyle(button).visibility !== 'hidden'
        })
        .map((button) => ({ ...box(button), label: button.getAttribute('aria-label') || '' }))
      return {
        index,
        missing: false,
        main: box(main),
        title: box(title),
        actions: box(actions),
        buttons,
      } as const
    })
  })
  expect(geometry.length, '必须用真实渲染的可下载歌曲行校验几何关系').toBeGreaterThan(0)
  for (const row of geometry) {
    expect(row.missing, `第${row.index + 1}行缺少标题或操作区`).toBe(false)
    if (row.missing) continue
    for (const [label, box] of [
      ['标题', row.title],
      ['歌曲点击区域', row.main],
    ] as const) {
      const overlapX = Math.min(box.right, row.actions.right) - Math.max(box.left, row.actions.left)
      const overlapY = Math.min(box.bottom, row.actions.bottom) - Math.max(box.top, row.actions.top)
      expect(overlapX > 1 && overlapY > 1, `第${row.index + 1}行${label}与操作区重叠`).toBe(false)
    }
    expect(row.buttons.length).toBeGreaterThanOrEqual(1)
    expect(row.buttons.length, '390px行内最多两个快捷按钮').toBeLessThanOrEqual(2)
    expect(row.buttons.some(({ label }) => label.startsWith('更多操作 '))).toBe(true)
    for (const button of row.buttons) {
      expect(button.width).toBeGreaterThanOrEqual(44)
      expect(button.height).toBeGreaterThanOrEqual(44)
      expect(button.left).toBeGreaterThanOrEqual(row.actions.left - 1)
      expect(button.right, '按钮不能溢出操作槽').toBeLessThanOrEqual(row.actions.right + 1)
      expect(button.right).toBeLessThanOrEqual(391)
    }
  }
}

async function touchable(locator: Locator) {
  await expect(locator).toBeVisible()
  await expect(locator).toBeEnabled()
  await locator.scrollIntoViewIfNeeded()
  const box = await locator.boundingBox()
  expect(box).not.toBeNull()
  expect(box!.width, '关键触控目标宽度至少 44px').toBeGreaterThanOrEqual(44)
  expect(box!.height, '关键触控目标高度至少 44px').toBeGreaterThanOrEqual(44)
  await locator.click({ trial: true }) // 同时检查遮挡和真实命中区域，不用 force 点击绕过问题。
}

for (const width of [320, 390, 768, 1440, 1920]) {
  const mobile = width < 600
  testWithMock.describe(`${width}px 最终操作布局`, () => {
    testWithMock.use({
      viewport: { width, height: mobile ? 844 : 1080 },
      isMobile: mobile,
      hasTouch: mobile,
      deviceScaleFactor: 1,
    })
    for (const entry of pages) {
      testWithMock(`${entry.heading}：正文、页面与播放器无溢出`, async ({ page }, testInfo) => {
        if (entry.path.startsWith('/library?')) {
          await page.goto('/library')
          await expect(page.getByRole('heading', { name: '我的列表', exact: true })).toBeVisible()
          await expect(page.getByRole('link', { name: '收藏', exact: true })).toBeEnabled()
          await noHorizontalOverflow(page)
        }
        await openPage(page, entry)
        await noHorizontalOverflow(page)
        if (entry.path === '/discover') {
          const heading = (await page.locator('.drawer-heading').count())
            ? await page.locator('.drawer-heading').boundingBox()
            : null
          const content = (await page.locator('.content-inner').boundingBox())!
          const start = heading ? heading.y + heading.height : content.y
          const firstSection = await page.locator('.discover-top').boundingBox()
          expect(firstSection).not.toBeNull()
          expect(firstSection!.y - start, '发现标题后不能预留巨大空白').toBeGreaterThanOrEqual(0)
          expect(firstSection!.y - start, '首次推荐紧跟标题').toBeLessThanOrEqual(40)
        }
        if (!mobile) await desktopWidth(page)
        await readableText(page, entry)
        if (entry.path === '/discover' || entry.path === '/playlists') {
          await collectionTitlesDoNotCoverPlay(page)
        }
        if (width === 390 && entry.songList) {
          await mobileTrackGeometry(page)
          const more = page
            .locator('.track-row')
            .first()
            .getByRole('button', { name: /^更多操作 / })
          await more.click()
          const menu = page.getByRole('dialog', { name: '歌曲操作', exact: true })
          await expect(menu.getByRole('button', { name: /^(收藏|取消收藏) / })).toBeEnabled()
          await expect(menu.getByRole('button', { name: /^下载/ })).toBeEnabled()
          await menu.getByRole('button', { name: '关闭', exact: true }).click()
        }
        await expect(page.getByRole('button', { name: '返回上一页', exact: true })).toHaveCount(0)
        await expect(page.getByRole('link', { name: '管理音源', exact: true })).toHaveCount(0)
        const footer = await page.locator('.mini-player').boundingBox()
        expect(footer).not.toBeNull()
        expect(footer!.x).toBeGreaterThanOrEqual(-1)
        expect(footer!.x + footer!.width).toBeLessThanOrEqual(width + 1)
        if (entry.path === '/' || entry.path === '/discover')
          await page.screenshot({ path: testInfo.outputPath('layout.png') })
      })
    }
    if (width < 840) {
      testWithMock('发现推荐加载时不撑宽主栏，并保留歌单占位', async ({ page }) => {
        let release!: () => void
        const stalled = new Promise<void>((resolve) => {
          release = resolve
        })
        await page.route('**/api/v1/recommendations/daily', async (route) => {
          await stalled
          await route.fallback()
        })
        await page.goto('/discover')
        const skeleton = page.locator('.discover-playlists .collection-skeleton .collection-item')
        await expect(skeleton).toHaveCount(6)
        const before = (await skeleton.first().boundingBox())!
        try {
          await noHorizontalOverflow(page)
        } finally {
          release()
        }
        const cards = page.locator('.discover-playlists .discover-scroll .collection-item')
        await expect(cards).toHaveCount(6)
        await noHorizontalOverflow(page)
        const after = (await cards.first().boundingBox())!
        expect(Math.abs(after.y - before.y)).toBeLessThanOrEqual(1)
        expect(Math.abs(after.x - before.x)).toBeLessThanOrEqual(1)
        expect(Math.abs(after.width - before.width)).toBeLessThanOrEqual(1)
      })
    }
    testWithMock('榜单封面与标题不重叠，根页面可直接播放', async ({ page }) => {
      await openPage(page, pages[0]!)
      const panel = page.getByRole('article', { name: charts[0]!.title, exact: true })
      // 卡面可全幅铺图，测试图中约 165–214px 行印着原榜单标题。
      const tagged = charts[3]!
      const tile = page.getByRole('link', { name: '打开榜单 ' + tagged.title, exact: true })
      const art = tile.locator('.board-cover')
      const title = tile.locator('strong')
      await expect(title).toHaveText(tagged.title)
      const image = art.locator('img')
      await expect(image).toHaveAttribute('src', tagged.coverUrl)
      await image.scrollIntoViewIfNeeded()
      await expect.poll(() => image.evaluate((e) => (e as HTMLImageElement).naturalWidth)).toBeGreaterThan(0)
      const a = (await art.boundingBox())!
      const b = (await title.boundingBox())!
      expect(
        Math.min(a.x + a.width, b.x + b.width) - Math.max(a.x, b.x) > 1 &&
          Math.min(a.y + a.height * 0.535, b.y + b.height) - Math.max(a.y + a.height * 0.4125, b.y) > 1,
      ).toBe(false)
      await panel.getByRole('button', { name: `播放 ${charts[0]!.title}`, exact: true }).click()
      await expect(
        page.locator('.mini-player').getByRole('button', { name: '暂停', exact: true }),
      ).toBeVisible()
      await expect(page).toHaveURL((url) => url.pathname === '/')
      await expect(page.locator('.mini-track strong')).toHaveText(firstTitle)
      await panel.getByRole('link', { name: `打开榜单 ${charts[0]!.title}`, exact: true }).click()
      await expect(page.locator('.track-row')).toHaveCount(tracks.length)
      if (width === 390) await mobileTrackGeometry(page)
    })
    testWithMock('分类移到标题右侧弹窗，展开关闭不推动歌单列表', async ({ page }) => {
      await openPage(
        page,
        pages.find((entry) => entry.path === '/playlists')!,
      )
      const trigger = page.getByRole('button', { name: '选择歌单分类', exact: true })
      await touchable(trigger)
      const card = page.locator('.collection-item').first()
      const before = await card.boundingBox()
      await trigger.click()
      const dialog = page.getByRole('dialog', { name: /歌单分类$/ })
      await expect(dialog.getByRole('button', { name: '全部歌单', exact: true })).toHaveCount(1)
      await expect(dialog.getByRole('button', { name: rareCategory, exact: true })).toBeVisible()
      expect(await card.boundingBox()).toEqual(before)
      await page.keyboard.press('Escape')
      await expect(dialog).not.toBeVisible()
      expect(await card.boundingBox()).toEqual(before)
      await trigger.click()
      await dialog.getByRole('button', { name: rareCategory, exact: true }).click()
      await expect(dialog).not.toBeVisible()
      await expect(trigger).toContainText(rareCategory)
      await expect(page.locator('.collection-copy strong').first()).toContainText(rareCategory)
      await expect(card.locator('.collection-play-count')).toContainText('1.3万')
      await noHorizontalOverflow(page)
    })
    testWithMock('底栏时间、响应式进度入口和播放倍速可用', async ({ page }) => {
      // 无歌词时也保留底栏时间。
      await page.route('**/api/v1/tracks/*/lyrics', (route) => route.fulfill({ json: { lines: [] } }))
      await page.addInitScript(() => {
        window.Audio = new Proxy(window.Audio, {
          construct(target, args) {
            const audio = Reflect.construct(target, args) as HTMLAudioElement
            Object.defineProperty(window, '__layoutAudio', { configurable: true, value: audio })
            return audio
          },
        })
      })
      await openPage(
        page,
        pages.find((entry) => entry.path === '/discover/daily')!,
      )
      const mini = page.locator('.mini-player')
      const miniProgress = mini.getByRole('slider', { name: '播放进度', exact: true })
      const compact = width < 800
      if (compact) await expect(miniProgress).toHaveCount(0)
      else await expect(miniProgress).toHaveAttribute('aria-valuetext', '00:00 / 00:00')
      await expect(mini.locator('.direct-status')).toHaveCount(0)
      await page.locator('.track-row .track-main').first().click()
      const pause = mini.getByRole('button', { name: '暂停', exact: true })
      await expect(pause).toBeVisible()
      await touchable(pause)
      await pause.click()
      if (compact) {
        await expect(miniProgress).toHaveCount(0)
        const time = mini.locator('.player-time')
        await expect(time).toBeVisible()
        await expect(time).toHaveText(/^\d{2}:\d{2}\s*\/\s*00:30$/)
        expect((await time.boundingBox())!.height).toBeLessThanOrEqual(26)
      } else {
        const clocks = mini.locator('.mini-clock:visible')
        await expect(clocks).toHaveText([/^\d{2}:\d{2}$/, /^00:30$/])
        const [start, end] = await Promise.all([clocks.first().boundingBox(), clocks.last().boundingBox()])
        expect(Math.abs(start!.y - end!.y)).toBeLessThanOrEqual(1)
        expect(Math.max(start!.height, end!.height)).toBeLessThanOrEqual(26)
      }
      const openPlayer = mini.getByRole('button', { name: '打开全屏播放器', exact: true })
      const player = page.locator('.player-immersive')
      if (compact) await openPlayer.click()
      const progress = compact ? player.getByRole('slider', { name: '播放进度', exact: true }) : miniProgress
      await expect(progress).toHaveAttribute('aria-valuetext', /^\d{2}:\d{2} \/ 00:30$/)
      await expect(progress).toBeEnabled()
      const before = Number(await progress.inputValue())
      await progress.focus()
      await progress.press('ArrowRight')
      await expect.poll(async () => Number(await progress.inputValue())).toBeGreaterThan(before)
      if (!compact) await openPlayer.click()
      if (width < 840) {
        await player.getByRole('button', { name: '音频选项', exact: true }).click()
        const dialog = page.getByRole('dialog', { name: '音频选项', exact: true })
        const dialogBox = (await dialog.boundingBox())!
        expect(dialogBox.width).toBeLessThanOrEqual(Math.min(width, 520))
        const speed = dialog.getByRole('combobox', { name: '播放速度', exact: true })
        await speed.click()
        await dialog.getByRole('option', { name: '1.5×', exact: true }).click()
        await expect(speed).toHaveText('1.5×')
        await dialog.getByRole('button', { name: '关闭', exact: true }).click()
      } else {
        await player.getByRole('button', { name: /^播放倍速：/ }).click()
        const menu = player.getByRole('menu', { name: '播放倍速', exact: true })
        const menuBox = (await menu.boundingBox())!
        expect(menuBox.width).toBeLessThanOrEqual(442)
        expect(menuBox.height).toBeLessThanOrEqual(560)
        await menu.getByRole('menuitem', { name: '1.5×', exact: true }).click()
        await expect(player.getByRole('button', { name: '播放倍速：1.5×', exact: true })).toBeVisible()
      }
      await expect
        .poll(() =>
          page.evaluate(
            () => (window as Window & { __layoutAudio?: HTMLAudioElement }).__layoutAudio?.playbackRate,
          ),
        )
        .toBe(1.5)
      await player.getByRole('button', { name: '收起播放器', exact: true }).click()
      await expect(mini.getByRole('button', { name: '播放', exact: true })).toBeVisible()
      await noHorizontalOverflow(page)
    })
  })
}

testWithMock.describe('滚动辅助与播放队列', () => {
  testWithMock.use({ viewport: { width: 1440, height: 940 } })
  const libraryPage = pages.find((entry) => entry.path.startsWith('/library?'))!
  testWithMock('长页面滚动时显示单个返回顶部/底部按钮并自动隐藏', async ({ page }) => {
    await openPage(page, libraryPage)
    const scroller = page.locator('.main-content')
    const up = page.getByRole('button', { name: '返回顶部', exact: true })
    const down = page.getByRole('button', { name: '返回底部', exact: true })
    const box = (await scroller.boundingBox())!
    await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2)
    await expect(up).toHaveCount(0)
    await expect(down).toHaveCount(0)
    await page.mouse.wheel(0, 600)
    await expect(up).toBeVisible()
    await expect(down).toHaveCount(0)
    await up.click()
    await expect.poll(() => scroller.evaluate((element) => element.scrollTop)).toBe(0)
    await expect(down).toBeVisible()
    await expect(up).toHaveCount(0)
    await expect(down).toHaveCount(0)
    await page.mouse.wheel(0, 600)
    await expect(up).toBeVisible()
    await expect(down).toHaveCount(0)
  })
  testWithMock('播放队列可用滚轮滚动且表头保持可见', async ({ page }) => {
    await openPage(page, libraryPage)
    await page.getByRole('button', { name: '播放全部', exact: true }).click()
    await expect(
      page.locator('.mini-player').getByRole('button', { name: '暂停', exact: true }),
    ).toBeVisible()
    await page.locator('.mini-player').getByRole('button', { name: '播放队列', exact: true }).click()
    const queue = page.getByRole('region', { name: '播放队列', exact: true })
    const list = queue.getByRole('list', { name: '待播列表', exact: true })
    await expect(list).toBeVisible()
    const heading = queue.getByRole('heading', { name: '播放队列', exact: true })
    const headingBefore = (await heading.boundingBox())!
    const box = (await list.boundingBox())!
    await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2)
    await page.mouse.wheel(0, 600)
    await expect.poll(() => list.evaluate((element) => element.scrollTop)).toBeGreaterThan(100)
    const headingAfter = (await heading.boundingBox())!
    expect(Math.abs(headingAfter.y - headingBefore.y)).toBeLessThanOrEqual(1)
    expect(await queue.evaluate((element) => element.scrollTop)).toBe(0)
  })
})

testWithMock.describe('音乐库来源与收藏', () => {
  testWithMock.use({ viewport: { width: 1440, height: 940 } })
  testWithMock('播放记录按来源筛选，收藏区分歌单与听书专辑', async ({ page }) => {
    await page.goto('/library?tab=history')
    await expect(page.getByRole('heading', { level: 1, name: '最近播放' })).toBeVisible()
    const filters = page.getByRole('tablist', { name: '播放记录筛选' })
    await expect(filters.getByRole('tab', { name: /^听书/ })).toBeVisible()
    const records = page.getByRole('tabpanel')
    await expect(
      records.locator('.library-entity:is([href^="/playlists/"], [href^="/audiobooks/albums/"])'),
    ).toHaveCount(2)
    await expect(records.locator('a[href^="/audiobooks/albums/"]')).toHaveCount(2)
    await filters.getByRole('tab', { name: /^歌单专辑/ }).click()
    await expect(page).toHaveURL(/kind=playlist/)
    await expect(records.locator('.library-entity')).toHaveCount(1)
    await expect(records.locator('a[href^="/audiobooks/albums/"]')).toHaveCount(0)
    await expect(records.locator('a[href^="/playlists/"]')).toHaveCount(1)
    await page.getByRole('link', { name: '返回我的列表', exact: true }).click()
    await page.getByRole('link', { name: '收藏', exact: true }).click()
    const favorites = page.getByRole('tablist', { name: '收藏分类' })
    await favorites.getByRole('tab', { name: /^歌单/ }).click()
    await expect(page.locator('.collection-item')).toHaveCount(3)
    await expect(page.locator('a[href^="/audiobooks/albums/"]')).toHaveCount(0)
    await favorites.getByRole('tab', { name: /^听书/ }).click()
    await expect(page.locator('.collection-item')).toHaveCount(1)
    await expect(page.locator('a[href="/audiobooks/albums/kw%3Abook_album_10250871"]').first()).toBeVisible()
  })
})

testWithMock.describe('每日推荐批次', () => {
  testWithMock.use({ viewport: { width: 1440, height: 940 } })
  testWithMock('换一批请求新的探索批次', async ({ page }) => {
    const searches: string[] = []
    page.on('request', (request) => {
      if (request.url().includes('/api/v1/recommendations/daily')) {
        searches.push(new URL(request.url()).search)
      }
    })
    await page.goto('/discover/guess')
    await expect(page.getByRole('heading', { name: '猜你喜欢' })).toBeVisible()
    const first = page.locator('.track-row .track-main strong').first()
    await expect(first).toBeVisible()
    const original = (await first.textContent())!
    await page.getByRole('button', { name: '换一批' }).click()
    await expect.poll(() => searches.some((search) => search.includes('batch=1'))).toBe(true)
    await expect(first).not.toHaveText(original)
  })
})

testWithMock('关于页使用同色卡片并保留可操作的更新入口', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/settings#about-settings')
  const about = page.getByRole('region', { name: '关于乐屿' })
  const identity = about.locator('.about-identity')
  const faq = about.getByRole('region', { name: '常见问题' })
  const landscape = identity.locator('.about-landscape')

  for (const viewport of [
    { width: 390, height: 844 },
    { width: 1440, height: 940 },
  ]) {
    await page.setViewportSize(viewport)
    for (const theme of ['light', 'dark'] as const) {
      await page.emulateMedia({ colorScheme: theme })
      await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
      await expect(faq).toBeVisible()
      await expect(identity).toHaveCSS(
        'background-color',
        await faq.evaluate((card) => getComputedStyle(card).backgroundColor),
      )
      await expect(landscape).toHaveAttribute('aria-hidden', 'true')
      await expect(landscape).toHaveCSS('pointer-events', 'none')
      await expect(identity.getByRole('heading', { name: '乐屿 Melora' })).toBeVisible()
      await noHorizontalOverflow(page)
      expect(await identity.evaluate((card) => card.scrollWidth - card.clientWidth)).toBeLessThanOrEqual(1)
      await identity.getByRole('button', { name: '检查更新' }).click({ trial: true })
      await identity.getByRole('link', { name: '版本记录' }).click({ trial: true })
    }
  }
})

for (const width of [390, 1440]) {
  testWithMock.describe(`暗色布局 ${width}px`, () => {
    testWithMock.use({ colorScheme: 'dark', viewport: { width, height: 940 } })
    for (const entry of pages.filter(({ path }) => ['/', '/discover', '/playlists'].includes(path))) {
      testWithMock(`${entry.heading}文字和播放控件保持可读可用`, async ({ page }) => {
        await openPage(page, entry)
        await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark')
        await noHorizontalOverflow(page)
        await readableText(page, entry)
        if (entry.path === '/') {
          await page.locator('.board-peak .board-play').first().click({ trial: true })
        } else {
          await collectionTitlesDoNotCoverPlay(page)
          await page.locator('.collection-actions button').first().click({ trial: true })
        }
      })
    }
  })
}
