import { expect, test, type Page } from '@playwright/test'
import type { PlayInfo, Provider, Settings } from '../src/lib/types'

const names: Record<string, string> = {
  wy: '网抑云',
  tx: '扣扣',
  kw: '酷沃',
  kg: '酷购',
  mg: '米咕',
}
const providers = Object.keys(names)

// 响应式平台筛选：桌面端是按钮组，移动端渲染为下拉框；两套布局都要能选中。
async function selectSource(page: Page, source: string, name: string) {
  const select = page.getByRole('combobox', { name: '选择音乐平台' })
  const button = page.getByRole('button', { name, exact: true })
  // 应用外壳可能仍在启动，先等待任一形态的控件挂载，再做响应式分支。
  await expect(select.or(button).first()).toBeVisible()
  if (await select.isVisible()) {
    await select.selectOption(source)
    return
  }
  await button.click()
}

// 榜单搜索在窄屏需要先展开；清空按钮在两种布局下标签不同。
async function searchCharts(page: Page, text: string) {
  const toggle = page.getByRole('button', { name: '搜索榜单', exact: true })
  if (await toggle.isVisible()) await toggle.click()
  await page.getByRole('searchbox', { name: '在榜单中检索' }).fill(text)
}
async function clearChartSearch(page: Page) {
  const inline = page.getByRole('button', { name: '清空榜单搜索', exact: true })
  const expanded = page.getByRole('button', { name: '关闭或清空榜单搜索', exact: true })
  if (await inline.isVisible()) await inline.click()
  else await expanded.click()
}

const track = (n: number, title: string, providerId = 'wy') => ({
  id: `${providerId}:${n}`,
  providerId,
  title,
  artist: '目录测试歌手',
  album: '目录测试专辑',
  duration: 180,
  coverUrl: '',
  qualities: ['128k'],
  canDownload: false,
})
const collection = (n: number, title: string, providerId = 'wy') => ({
  id: `${providerId}:${n}`,
  providerId,
  title,
  description: '',
  coverUrl: '',
  category: '测试',
  trackCount: 7,
  playCount: 125000,
})
const previewTracks = [track(999, 'all新歌测试'), track(1000, '第二首新歌')]
const chartCategories = ['综合', '欧美', '摇滚', '影视']
const catalog = Array.from({ length: 164 }, (_, n) => ({
  ...collection(n, `精选测试榜${n + 1}`, providers[Math.min(4, Math.floor(n / 33))]),
  category: chartCategories[n % chartCategories.length],
}))
// 与现有浏览器播放用例相同的 PCM WAV；只截获媒体响应，不替换 Audio 或播放器状态。
const mediaURL = 'https://media.example.org/browse-fixture.wav'
function silentWav() {
  const length = 8000 * 30 * 2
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
async function fixture(page: Page, { playable = true } = {}) {
  const state = {
    details: [] as string[],
    dailyRequests: 0,
    newRequests: 0,
    hasNewTracks: true,
    searchRequests: [] as string[],
    failDaily: false,
    failChart: false,
    sourceRequired: !playable,
    providerRequests: 0,
    sourceRequests: 0,
    playInfoRequests: [] as string[],
    mediaRequests: 0,
  }
  await page.route(mediaURL, async (route) => {
    state.mediaRequests++
    await route.fulfill({
      status: 200,
      contentType: 'audio/wav',
      headers: { 'Access-Control-Allow-Origin': '*' },
      body: silentWav(),
    })
  })
  await page.route('**/api/v1/**', async (route) => {
    const url = new URL(route.request().url())
    const path = decodeURIComponent(url.pathname.replace('/api/v1', ''))
    let body: unknown
    if (path === '/auth/session') body = { authenticated: true, required: false }
    else if (path.startsWith('/library/')) body = route.request().method() === 'GET' ? [] : { ok: true }
    else if (path === '/providers') {
      state.providerRequests++
      // 普通用户可见的完整能力合同；download=false 是未配置目录，不代表没有音频源。
      body = providers.map((id): Provider => ({
        id,
        name: names[id]!,
        description: '离线目录与媒体夹具',
        enabled: true,
        isDemo: false,
        status: 'catalog',
        capabilities: {
          charts: true,
          search: true,
          playlists: true,
          recommendations: id === 'wy',
          play: playable,
          download: false,
        },
      }))
    } else if (path === '/sources') {
      // 不能为试听补管理员权限；若生产代码误依赖 sources，测试仍暴露真实拒绝。
      state.sourceRequests++
      await route.fulfill({
        status: 403,
        json: {
          error: { code: 'fnos_admin_required', message: '当前版本使用共享音乐数据，仅允许飞牛管理员访问' },
        },
      })
      return
    } else if (path === '/settings') {
      body = {
        defaultQuality: 'standard',
        autoSwitchSource: false,
        downloadRoot: '',
        concurrency: 1,
        writeMetadata: false,
        writeLyrics: false,
        writeCover: false,
        embedTags: false,
        showDirect: true,
      } satisfies Settings
    } else if (path === '/charts/featured') {
      const source = url.searchParams.get('source') || 'all'
      if (source !== 'all') await new Promise((resolve) => setTimeout(resolve, 350))
      const available = source === 'all' ? catalog : catalog.filter((item) => item.providerId === source)
      const grouped = providers.map((providerId) =>
        available.filter((item) => item.providerId === providerId),
      )
      const ordered = Array.from({ length: Math.max(0, ...grouped.map((items) => items.length)) }, (_, row) =>
        grouped.map((items) => items[row]).filter((item) => item !== undefined),
      ).flat()
      const batches = Math.max(1, Math.ceil(ordered.length / 4))
      const requestedBatch = Number(url.searchParams.get('batch') || 1)
      const batch = Math.min(
        Number.isSafeInteger(requestedBatch) && requestedBatch > 0 ? requestedBatch : 1,
        batches,
      )
      const visible = ordered.slice((batch - 1) * 4, batch * 4)
      const unavailableIds: string[] = []
      const items = visible.map((item) => {
        state.details.push(item.id)
        if (state.failChart && item.id === catalog[0]!.id) {
          unavailableIds.push(item.id)
          return { ...item, tracks: [] }
        }
        return {
          ...item,
          tracks: Array.from({ length: 3 }, (_, n) =>
            track(Number(item.id.split(':')[1]) * 10 + n, `${item.title}歌曲${n + 1}`, item.providerId),
          ),
        }
      })
      body = { items, unavailableIds, total: ordered.length, batch, batches }
    } else if (path === '/charts') {
      const source = url.searchParams.get('source') || 'all'
      body = source === 'all' ? catalog : catalog.filter((item) => item.providerId === source)
    } else if (path.startsWith('/charts/')) {
      const id = path.slice('/charts/'.length)
      const item = catalog.find((entry) => entry.id === id)!
      body = {
        ...item,
        tracks: Array.from({ length: 7 }, (_, n) =>
          track(Number(id.split(':')[1]) * 10 + n, `${item.title}歌曲${n + 1}`, item.providerId),
        ),
      }
    } else if (path === '/recommendations/daily') {
      state.dailyRequests++
      if (state.dailyRequests > 1) await new Promise((resolve) => setTimeout(resolve, 350))
      if (state.failDaily) {
        await route.fulfill({
          status: 503,
          json: { error: { code: 'unavailable', message: '测试推荐暂不可用' } },
        })
        return
      }
      body = {
        tracks: Array.from({ length: 18 }, (_, n) => track(800 + n, `推荐歌曲${n + 1}`, providers[n % 5])),
        newTracks: state.hasNewTracks ? previewTracks : [],
        playlists: Array.from({ length: 12 }, (_, n) =>
          collection(900 + n, `推荐歌单${n + 1}`, providers[n % 5]),
        ),
        personalized: true,
        reason: '根据最近播放和收藏的歌手推荐',
        unavailableSources: ['mg'],
      }
    } else if (path === '/discovery/new-tracks') {
      state.newRequests++
      const area = url.searchParams.get('area') || 'all'
      body = {
        tracks: area === 'all' ? previewTracks : [track(1001, `${area}新歌测试`)],
        areas: [
          { id: 'all', name: '全部' },
          { id: 'zh', name: '华语' },
        ],
      }
    } else if (path === '/playlist-categories')
      body = {
        categories: [
          { id: 'all', name: '全部', group: '' },
          { id: '华语', name: '华语', group: '语种' },
          { id: '摇滚', name: '摇滚', group: '风格' },
        ],
      }
    else if (path === '/playlists') {
      const category = url.searchParams.get('category') || 'all'
      const p = Number(url.searchParams.get('page') || 1)
      body = Array.from({ length: 24 }, (_, n) => collection(p * 100 + n, `${category}歌单第${p}页-${n + 1}`))
    } else if (path.startsWith('/playlists/'))
      body = { ...collection(100, '打开的测试歌单'), tracks: [track(1234, '歌单歌曲')] }
    else if (path === '/search') {
      state.searchRequests.push(url.search)
      const source = url.searchParams.get('source') || 'all'
      const selected = source === 'all' ? providers : [source]
      body = {
        tracks: selected.map((id, n) => track(2000 + n, `${names[id]}搜索歌曲`, id)),
        playlists: [],
        artists: [],
        albums: [],
        total: selected.length,
      }
    } else if (path.startsWith('/tracks/') && path.endsWith('/play-info')) {
      const trackId = path.slice('/tracks/'.length, -'/play-info'.length)
      state.playInfoRequests.push(trackId)
      if (state.sourceRequired) {
        await route.fulfill({
          status: 409,
          json: { error: { code: 'lx_source_required', message: '请先导入并选择 LX 音源' } },
        })
        return
      }
      body = {
        trackId,
        direct: true,
        url: mediaURL,
        mimeType: 'audio/wav',
        quality: '128k',
        sourceId: 'browse-fixture',
        attemptedSources: ['browse-fixture'],
      } satisfies PlayInfo
    } else if (path.startsWith('/tracks/') && path.endsWith('/lyrics')) {
      body = { lines: [], source: 'browse-fixture' }
    } else {
      await route.continue()
      return
    }
    await route.fulfill({ json: body })
  })
  return state
}

test('榜单搜索兼容中文输入法组词，选词前不改写查询参数', async ({ page }) => {
  await fixture(page)
  await page.goto('/')
  if ((page.viewportSize()?.width ?? 999) <= 700) {
    const searchToggle = page.getByRole('button', { name: '搜索榜单' })
    await expect(searchToggle).toBeVisible()
    await searchToggle.click()
  }
  const input = page.getByRole('searchbox', { name: '在榜单中检索' })

  await input.dispatchEvent('compositionstart')
  await input.fill('wo ai')
  await expect(input).toHaveValue('wo ai')
  expect(new URL(page.url()).searchParams.get('q')).toBeNull()

  await input.fill('我爱')
  await expect(input).toHaveValue('我爱')
  expect(new URL(page.url()).searchParams.get('q')).toBeNull()

  await input.dispatchEvent('compositionend', { data: '我爱' })
  await expect.poll(() => new URL(page.url()).searchParams.get('q')).toBe('我爱')
  await expect(input).toHaveValue('我爱')
})

test('164榜以4个热门榜试听、全量目录检索与平台筛选呈现', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/')
  const panels = page.locator('article.chart-panel')
  const directoryCards = page.locator('.chart-directory-card')
  await expect(panels).toHaveCount(4)
  await expect(page.locator('.chart-panel .track-row')).toHaveCount(12)
  await expect(directoryCards).toHaveCount(164)
  await expect(page.getByRole('button', { name: '换一批', exact: true })).toHaveCount(0)
  expect(new Set(state.details).size).toBe(4)
  expect(state.details).toHaveLength(4)
  await expect(panels.first()).toContainText('网抑云')
  await expect(panels.nth(3)).toContainText('酷购')

  const first = await panels.first().boundingBox()
  await page.getByRole('button', { name: '刷新排行榜', exact: true }).click()
  await expect(page.getByRole('button', { name: '刷新排行榜', exact: true })).toBeEnabled()
  expect(await panels.first().boundingBox()).toEqual(first)
  expect(new Set(state.details).size).toBe(4)

  await searchCharts(page, '精选测试榜35')
  await expect(page).toHaveURL(/q=/)
  await expect(directoryCards).toHaveCount(1)
  await expect(directoryCards.first()).toContainText('精选测试榜35')
  expect(new Set(state.details).size).toBe(4)
  await clearChartSearch(page)
  await expect(directoryCards).toHaveCount(164)
  await page.getByRole('button', { name: '语种榜', exact: true }).click()
  await expect(page).toHaveURL(/kind=language/)
  await expect(directoryCards).toHaveCount(41)
  await page.getByRole('button', { name: '全部', exact: true }).click()
  await expect(directoryCards).toHaveCount(164)

  await selectSource(page, 'tx', '扣扣')
  await expect(page).toHaveURL(/source=tx/)
  await expect(panels).toHaveCount(4)
  await expect(directoryCards).toHaveCount(33)
  await expect
    .poll(async () => (await panels.allTextContents()).every((text) => text.includes('扣扣')))
    .toBe(true)
  await page.getByRole('button', { name: '播放 精选测试榜34 前三首', exact: true }).click()
  await expect(page.locator('.mini-player')).toContainText('精选测试榜34歌曲1')
  await expect(page.locator('.mini-player').getByRole('button', { name: '暂停', exact: true })).toBeVisible()
  expect(state.playInfoRequests).toEqual(['tx:330'])
  expect(state.mediaRequests).toBeGreaterThan(0)
  expect(state.sourceRequests).toBe(0)
  await expect(page.getByRole('dialog', { name: '需要配置自定义源' })).toHaveCount(0)
  await panels.first().locator('.chart-panel-link').click()
  await expect(page.getByRole('heading', { name: '精选测试榜34', exact: true })).toBeVisible()
  await expect(page.locator('.track-row')).toHaveCount(7)
  await expect(page.locator('.browse-back')).toHaveCount(0)
  await expect(page.getByRole('link', { name: '返回排行榜', exact: true })).toHaveCount(0)
  await page.goBack()
  await expect(panels).toHaveCount(4)
  await expect(directoryCards).toHaveCount(33)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.screenshot({ path: test.info().outputPath('charts-directory.png'), fullPage: true })
})

test('新歌试听播放独立的新歌队列，缺少新歌时只保留目录入口', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/discover')
  const card = page.getByRole('article', { name: '新歌速递' })
  await expect(card.getByRole('heading', { name: 'all新歌测试' })).toBeVisible()
  await card.getByRole('button', { name: '试听 all新歌测试' }).click()
  await expect(page.locator('.mini-player')).toContainText('all新歌测试')
  await page.getByRole('button', { name: '播放队列', exact: true }).click()
  const queue = page.getByRole('dialog', { name: '播放队列 · 2' })
  await expect(queue).toContainText('第二首新歌')
  await queue.getByRole('button', { name: '关闭' }).click()
  expect(state.playInfoRequests).toEqual(['wy:999'])
  expect(state.newRequests).toBe(0)

  state.hasNewTracks = false
  await page.getByRole('button', { name: '刷新发现推荐' }).click()
  await expect(card.getByRole('button', { name: '暂无新歌可试听' })).toBeDisabled()
  await expect(card.getByRole('link', { name: '进入新碟专区完整列表' })).toBeVisible()
  await expect(page.getByRole('button', { name: '播放推荐' })).toBeEnabled()
})

test('发现直接消费daily的18曲12歌单，失败保留内容，次级新歌按需请求', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/discover')
  await expect(page.getByRole('heading', { name: '猜你喜欢', exact: true })).toBeVisible()
  await expect(page.locator('.daily-track-region .track-row')).toHaveCount(18)
  await expect(page.locator('.daily-playlists .collection-item')).toHaveCount(12)
  await expect(page.locator('.daily-playlists .collection-item').first()).toContainText('12.5万')
  await expect(page.getByRole('heading', { name: '发现', level: 1, exact: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: '推荐歌单', exact: true })).toBeVisible()
  await expect(page.locator('.discovery-intro, .discovery-kicker')).toHaveCount(0)
  await expect(page.getByText('为你发现', { exact: true })).toHaveCount(0)
  await expect(page.locator('.daily-tracks .section-heading')).toContainText('根据最近播放和收藏的歌手推荐')
  await page.getByRole('button', { name: /推荐说明|推荐状态/ }).click()
  await expect(page.getByRole('dialog', { name: '推荐说明' })).toContainText('米咕')
  await page
    .getByRole('dialog', { name: '推荐说明' })
    .getByRole('button', { name: '关闭', exact: true })
    .click()
  expect(state.dailyRequests).toBe(1)
  expect(state.newRequests).toBe(0)
  const first = page.locator('.daily-playlists .collection-item').first()
  const before = await first.boundingBox()
  await page.getByRole('button', { name: '刷新发现推荐', exact: true }).click()
  await expect(page.locator('.daily-track-region .track-row')).toHaveCount(18)
  await expect(page.getByRole('button', { name: '刷新发现推荐', exact: true })).toBeEnabled()
  expect(await first.boundingBox()).toEqual(before)
  state.failDaily = true
  await page.getByRole('button', { name: '刷新发现推荐', exact: true }).click()
  await expect(page.getByRole('button', { name: '刷新发现推荐', exact: true })).toBeEnabled()
  await expect(page.locator('.daily-track-region .track-row')).toHaveCount(18)
  await expect(page.locator('.daily-playlists .collection-item')).toHaveCount(12)
  // capability 缓存仍可用，但解析时源已不可用：验证后端 409 保底，而不是让预检挡住请求。
  state.sourceRequired = true
  await page.getByRole('button', { name: '播放推荐', exact: true }).click()
  const sourceDialog = page.getByRole('dialog', { name: '需要配置自定义源' })
  await expect(sourceDialog).toContainText('请先在设置中导入并启用一个可用的自定义音源。')
  await expect(sourceDialog.getByRole('link', { name: '打开自定义源设置' })).toHaveAttribute(
    'href',
    '/settings#lx-source-settings',
  )
  expect(state.playInfoRequests).toEqual(['wy:800'])
  expect(state.mediaRequests).toBe(0)
  await expect(page.locator('.mini-player')).toContainText('未播放')
  await expect(page.locator('.discovery-feedback [role="alert"]')).toHaveCount(0)
  await sourceDialog.getByRole('button', { name: '稍后', exact: true }).click()
  await page.getByRole('button', { name: '播放推荐', exact: true }).click()
  await expect(sourceDialog).toBeVisible()
  expect(state.playInfoRequests).toEqual(['wy:800', 'wy:800'])
  expect(state.sourceRequests).toBe(0)
  await sourceDialog.getByRole('button', { name: '稍后', exact: true }).click()
  await page.getByRole('link', { name: '进入新碟专区完整列表' }).click()
  await expect(page.locator('.new-tracks-page .track-row').first()).toContainText('all新歌测试')
  await page
    .getByRole('group', { name: '新歌地区' })
    .getByRole('button', { name: '华语', exact: true })
    .click()
  await expect(page.locator('.new-tracks-page .track-row').first()).toContainText('zh新歌测试')
  expect(state.newRequests).toBe(2)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.screenshot({ path: test.info().outputPath('discovery-daily.png'), fullPage: true })
})

test('无音频源仍可浏览榜单，单曲和批量预检不解析地址、不请求管理员 sources', async ({ page }) => {
  // 曲目元数据可来自旧源缓存；以已加载的 provider.play=false 为当前能力，不伪造本地缓存。
  const state = await fixture(page, { playable: false })
  await page.goto('/')
  await selectSource(page, 'wy', '网抑云')
  await expect(page.locator('.chart-panel .track-row')).toHaveCount(12)
  await expect(page.locator('.chart-directory-card')).toHaveCount(33)
  const mini = page.locator('.mini-player')
  const before = await mini.textContent()
  const providerRequests = state.providerRequests
  expect(providerRequests).toBeGreaterThan(0)

  for (const label of ['播放 精选测试榜1 前三首', '播放 精选测试榜1歌曲1']) {
    await page.getByRole('button', { name: label, exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '需要配置自定义源' })
    await expect(dialog).toContainText('请先在设置中导入并启用一个可用的自定义音源。')
    await expect(dialog.getByRole('link', { name: '打开自定义源设置' })).toHaveAttribute(
      'href',
      '/settings#lx-source-settings',
    )
    await expect(mini).toHaveText(before!)
    expect(state.playInfoRequests).toEqual([])
    expect(state.mediaRequests).toBe(0)
    expect(state.sourceRequests).toBe(0)
    expect(state.providerRequests).toBe(providerRequests)
    await dialog.getByRole('button', { name: '稍后', exact: true }).click()
  }
  await mini.getByRole('button', { name: '播放队列', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '播放队列 · 0', exact: true })).toContainText('播放队列为空')
})

test('歌单分类只从标题右侧弹层选择，翻页与详情可用', async ({ page }) => {
  await fixture(page)
  await page.goto('/playlists')
  await expect(page.getByRole('button', { name: '选择歌单分类' })).toBeVisible()
  await expect(page.locator('.category-shortcuts')).toHaveCount(0)
  await page.getByRole('button', { name: '选择歌单分类' }).click()
  const dialog = page.getByRole('dialog', { name: '全部分类' })
  await expect(dialog.getByRole('button', { name: '全部', exact: true })).toHaveCount(1)
  await dialog.getByRole('button', { name: '华语', exact: true }).click()
  await expect(dialog).toHaveCount(0)
  await expect(page.locator('.collection-item').first()).toContainText('华语歌单第1页')
  await page.getByRole('button', { name: '下一页', exact: true }).last().click()
  await expect(page.locator('.collection-item').first()).toContainText('华语歌单第2页')
  await page.getByRole('button', { name: '选择歌单分类' }).click()
  await page.getByRole('dialog').getByRole('button', { name: '摇滚', exact: true }).click()
  await expect(page.locator('.collection-item').first()).toContainText('摇滚歌单第1页')
  await page.getByRole('link', { name: '打开歌单 摇滚歌单第1页-1', exact: true }).click()
  await expect(page.getByRole('heading', { name: '打开的测试歌单', exact: true })).toBeVisible()
  await expect(page.locator('.browse-back')).toHaveCount(0)
  await expect(page.getByRole('link', { name: '返回歌单', exact: true })).toHaveCount(0)
})

test('搜索all只发一条聚合请求，保持后端五平台首曲顺序', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/search?q=测试')
  await expect(page.locator('.track-row')).toHaveCount(5)
  await expect(page.locator('.track-main strong')).toHaveText(providers.map((id) => `${names[id]}搜索歌曲`))
  expect(state.searchRequests).toHaveLength(1)
  expect(new URLSearchParams(state.searchRequests[0]).get('source')).toBe('all')
  await selectSource(page, 'tx', '扣扣')
  await expect(page.locator('.track-row')).toHaveCount(1)
  await expect(page.locator('.track-main strong')).toHaveText(['扣扣搜索歌曲'])
  expect(state.searchRequests).toHaveLength(2)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})
