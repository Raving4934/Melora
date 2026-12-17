import { expect, test, type Page } from '@playwright/test'

// 本文件大量使用 page.route 固定目录响应；禁止 Service Worker 抢先消费请求。
test.use({ serviceWorkers: 'block' })
const platforms = { wy: '网易云音乐', tx: 'QQ音乐', kw: '酷我音乐', kg: '酷狗音乐', mg: '咪咕音乐' }
async function selectSource(page: Page, name: string) {
  await page.getByRole('button', { name: /^切换平台，当前/ }).click()
  const choice = page
    .getByRole('group', { name: '选择榜单平台', exact: true })
    .getByRole('button', { name, exact: true })
  await expect(choice).toBeVisible()
  await choice.click()
}
const item = (source: string) => ({
  id: `${source}:chart_1`,
  providerId: source,
  title: `${platforms[source as keyof typeof platforms]}榜单测试`,
  description: '平台路由回归',
  coverUrl: '/covers/placeholder.svg',
  trackCount: 1,
  category: 'all',
})
const song = (source: string) => ({
  id: `${source}:song`,
  providerId: source,
  title: `${source}测试歌曲`,
  artist: '测试歌手',
  album: '测试专辑',
  duration: 180,
  coverUrl: '/covers/placeholder.svg',
  qualities: [],
  canDownload: false,
})
test('五个平台筛选可见且查询/榜单详情按对应ID请求', async ({ page, request }) => {
  const response = await request.get('/api/v1/providers')
  expect(response.ok()).toBe(true)
  const providers = await response.json()
  expect(providers.map((provider: { id: string }) => provider.id)).toEqual(Object.keys(platforms))
  const read = new Set<string>()
  await page.route(/\/api\/v1\/charts(?:[/?]|$)/, async (route) => {
    const url = new URL(route.request().url())
    if (url.pathname === '/api/v1/charts') {
      const source = url.searchParams.get('source') || ''
      read.add(source)
      expect(Object.keys(platforms)).toContain(source)
      return route.fulfill({ json: [item(source)] })
    }
    const source = decodeURIComponent(url.pathname.split('/').at(-1)!).split(':')[0]!
    await route.fulfill({ json: { ...item(source), tracks: [song(source)] } })
  })
  for (const [source, name] of Object.entries(platforms)) {
    await page.goto('/')
    await selectSource(page, name)
    await expect(page).toHaveURL((url) => url.searchParams.get('source') === source)
    const panel = page.getByRole('article', { name: `${name}榜单测试`, exact: true })
    await expect(panel).toBeVisible()
    await expect(panel.getByRole('button', { name: `播放 ${source}测试歌曲`, exact: true })).toBeVisible()
    await expect(panel.getByRole('button', { name: `播放 ${name}榜单测试`, exact: true })).toBeEnabled()
    await panel.getByRole('link', { name: `打开榜单 ${name}榜单测试` }).click()
    await expect(page).toHaveURL((url) => decodeURIComponent(url.pathname) === `/charts/${source}:chart_1`)
    await expect(page.getByRole('heading', { name: `${name}榜单测试`, exact: true })).toBeVisible()
    await expect(page.locator('.track-row')).toHaveCount(1)
    await expect(page.locator('.track-row')).toContainText(`${source}测试歌曲`)
  }
  expect(read).toEqual(new Set(Object.keys(platforms)))
})
test('歌单分类使用所选平台参数，榜单预览局部失败时保留其他榜单并支持独立重试', async ({ page }) => {
  const queries: string[] = []
  await page.route('**/api/v1/playlist-categories*', (route) => {
    const source = new URL(route.request().url()).searchParams.get('source') || 'all'
    return route.fulfill({
      json: {
        categories:
          source === 'all' ? [] : [{ id: `${source}:tag_1`, name: `${source}分类`, group: '平台分类' }],
      },
    })
  })
  await page.route('**/api/v1/playlists?*', (route) => {
    const url = new URL(route.request().url())
    queries.push(url.search)
    const source = url.searchParams.get('source') || 'wy'
    return route.fulfill({
      json: [{ ...item(source === 'all' ? 'wy' : source), id: `${source}:playlist_1` }],
    })
  })
  await page.goto('/playlists?source=mg')
  await page.getByRole('button', { name: '选择歌单分类', exact: true }).click()
  await page
    .getByRole('dialog', { name: '咪咕音乐歌单分类', exact: true })
    .getByRole('button', { name: 'mg分类', exact: true })
    .click()
  await expect
    .poll(() =>
      queries.some((query) => {
        const params = new URLSearchParams(query)
        return params.get('source') === 'mg' && params.get('category') === 'mg:tag_1'
      }),
    )
    .toBe(true)
  let failing = true
  let affectedRequests = 0
  let neighborRequests = 0
  const affected = { ...item('kw'), title: '待恢复榜单' }
  const neighbor = { ...item('kw'), id: 'kw:chart_2', title: '正常榜单' }
  await page.route(/\/api\/v1\/charts(?:[/?]|$)/, (route) => {
    const url = new URL(route.request().url())
    if (url.pathname === '/api/v1/charts') {
      expect(url.searchParams.get('source')).toBe('kw')
      return route.fulfill({ json: [affected, neighbor] })
    }
    const id = decodeURIComponent(url.pathname.slice('/api/v1/charts/'.length))
    if (id === affected.id) {
      affectedRequests++
      if (failing)
        return route.fulfill({
          status: 503,
          json: { error: { code: 'catalog_unavailable', message: '测试榜单暂不可用' } },
        })
      return route.fulfill({ json: { ...affected, tracks: [song('kw')] } })
    }
    expect(id).toBe(neighbor.id)
    neighborRequests++
    return route.fulfill({ json: { ...neighbor, tracks: [{ ...song('kw'), title: '正常榜单歌曲' }] } })
  })
  await page.goto('/?source=kw')
  const workingBoard = page.getByRole('article', { name: neighbor.title, exact: true })
  const failedBoard = page.getByRole('article', { name: affected.title, exact: true })
  const workingSong = workingBoard.getByRole('button', { name: '播放 正常榜单歌曲', exact: true })
  const retry = failedBoard.getByRole('button', { name: '榜单数据暂不可用，点击重试' })
  await expect(workingSong).toBeVisible()
  await expect(retry).toBeVisible()
  const node = await workingSong.elementHandle()
  const before = await workingSong.boundingBox()
  const attempts = affectedRequests
  failing = false
  await retry.click()
  await expect(failedBoard.getByRole('button', { name: '播放 kw测试歌曲', exact: true })).toBeVisible()
  await expect(workingSong).toBeVisible()
  expect(await node!.evaluate((element) => element.isConnected)).toBe(true)
  expect(await workingSong.boundingBox()).toEqual(before)
  expect(neighborRequests).toBe(1)
  expect(affectedRequests).toBe(attempts + 1)
})

// 生产页面和真实会话来自Go；此处仅固定目录响应及其安全头，外部扣扣不参与离线CI。
test('扣扣搜索受限提示来自本次安全原因头，保留结果和重试几何，恢复后清除', async ({ page }) => {
  let attempts = 0
  let releaseRetry: (() => void) | undefined
  const retryGate = new Promise<void>((resolve) => {
    releaseRetry = resolve
  })
  const requests: string[] = []
  await page.route('**/api/v1/search?*', async (route) => {
    requests.push(route.request().url())
    attempts += 1
    const partial = attempts === 1
    if (!partial) await retryGate
    await route.fulfill({
      headers: partial
        ? {
            'X-Melora-Unavailable-Sources': 'tx',
            'X-Melora-Catalog-Issues': 'tx=access_restricted,wy=timeout',
          }
        : {},
      json: {
        tracks: [song('wy')],
        playlists: [],
        artists: [],
        albums: [],
        total: 1,
      },
    })
  })
  await page.goto('/search?q=TX%E6%8F%90%E7%A4%BA%E5%9B%9E%E5%BD%92&source=all')
  const warning = page.locator('.catalog-warning')
  await expect(warning).toContainText('QQ音乐的本次搜索访问受平台限制')
  await expect(warning).not.toContainText(/网易云音乐|登录|会员|QQ音乐暂不可用/)
  const rows = page.locator('.search-result-region .track-row')
  await expect(rows).toHaveCount(1)
  await expect(rows.first()).toContainText('wy测试歌曲')
  const rowElement = await rows.first().elementHandle()
  const before = await rows.first().boundingBox()
  const retry = warning.getByRole('button', { name: '重试', exact: true })
  const buttonBefore = await retry.boundingBox()
  await retry.click()
  await expect(retry).toBeDisabled()
  expect(await retry.boundingBox()).toEqual(buttonBefore)
  expect(await rows.first().boundingBox()).toEqual(before)
  await expect(page.locator('.search-result-region .query-skeleton')).toHaveCount(0)
  releaseRetry!()
  await expect(warning).toHaveCount(0)
  await expect(rows).toHaveCount(1)
  expect(await rowElement!.evaluate((node) => node.isConnected)).toBe(true)
  expect(await rows.first().boundingBox()).toEqual(before)
  expect(requests).toHaveLength(2)
  expect(requests[0]).toBe(requests[1])
})
