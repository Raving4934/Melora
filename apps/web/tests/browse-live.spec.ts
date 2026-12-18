import { expect, test, type Page } from '@playwright/test'
import type { PlayInfo, Provider, Settings } from '../src/lib/types'

const names: Record<string, string> = {
  wy: '网易云音乐',
  tx: 'QQ音乐',
  kw: '酷我音乐',
  kg: '酷狗音乐',
  mg: '咪咕音乐',
}
const providers = Object.keys(names)

test.use({ serviceWorkers: 'block' })

async function selectSource(page: Page, source: string, context: '榜单' | '搜索') {
  const search = context === '搜索'
  await page.getByRole('button', { name: search ? /^选择平台，当前/ : /^切换平台，当前/ }).click()
  const choice = page
    .getByRole('group', { name: search ? '音乐平台筛选' : '选择榜单平台', exact: true })
    .getByRole('button', { name: names[source], exact: true })
  await expect(choice).toBeVisible()
  await choice.click()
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
const catalog = Array.from({ length: 164 }, (_, n) =>
  collection(n, `精选测试榜${n + 1}`, providers[Math.min(4, Math.floor(n / 33))]),
)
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
async function fixture(
  page: Page,
  { playable = true, streamId }: { playable?: boolean; streamId?: string } = {},
) {
  const state = {
    details: [] as string[],
    dailyRequests: 0,
    newRequests: 0,
    hasNewTracks: true,
    chartRequests: [] as string[],
    playlistRequests: [] as URLSearchParams[],
    searchRequests: [] as string[],
    failDaily: false,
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
    } else if (path === '/charts') {
      const source = url.searchParams.get('source') || 'all'
      state.chartRequests.push(source)
      body = source === 'all' ? catalog : catalog.filter((item) => item.providerId === source)
    } else if (path.startsWith('/charts/')) {
      const id = path.slice('/charts/'.length)
      state.details.push(id)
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
        tracks: !state.hasNewTracks ? [] : area === 'all' ? previewTracks : [track(1001, `${area}新歌测试`)],
        areas: [
          { id: 'all', name: '全部' },
          { id: 'zh', name: '华语' },
        ],
      }
    } else if (path === '/audiobooks/home') {
      body = { channels: [], ranks: [] }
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
      const order = url.searchParams.get('sort')
      const label = category === 'all' ? (order === 'new' ? '最新' : '最热') : category
      state.playlistRequests.push(url.searchParams)
      await route.fulfill({
        headers: { 'X-Melora-Has-More': String(p === 1) },
        json: Array.from({ length: p <= 2 ? 24 : 0 }, (_, n) =>
          collection(p * 100 + n, `${label}歌单第${p}页-${n + 1}`, 'kw'),
        ),
      })
      return
    } else if (path === '/playlists/kw:100')
      body = {
        ...collection(100, '打开的测试歌单', 'kw'),
        trackCount: 1,
        tracks: [track(1234, '歌单歌曲', 'kw')],
      }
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
        streamId: url.searchParams.get('stream') === '1' ? streamId : undefined,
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

for (const [url, trackId, count] of [
  ['/search?q=测试', 'wy:2000', 5],
  ['/playlists/kw%3A100', 'kw:1234', 1],
] as const) {
  test('优先播放本地歌曲：批量标注、无源播放和在线回退 ' + url, async ({ page }, info) => {
    const search = url.startsWith('/search')
    const state = await fixture(page, { playable: !search })
    const localId = 'local:' + 'd'.repeat(64)
    const batches: string[][] = []
    await page.route('**/api/v1/auth/session', (route) =>
      route.fulfill({
        json: { authenticated: true, required: false, localMusicEnabled: true, localPlaybackEnabled: true },
      }),
    )
    let release!: () => void
    const ready = new Promise<void>((done) => (release = done))
    await page.route('**/api/v1/local-music/matches', async (route) => {
      const { tracks } = route.request().postDataJSON()
      batches.push(tracks.map((song: { id: string }) => song.id))
      await ready
      await route.fulfill({
        json: {
          matches: {
            [trackId]: { id: localId, audioSpec: { codec: 'flac', bitDepth: 24, sampleRate: 48000 } },
          },
        },
      })
    })
    let localOpened = false
    await page.route('**/api/v1/local-music/*/audio', async (route) => {
      expect(decodeURIComponent(route.request().url())).toContain('/' + localId + '/audio')
      localOpened = true
      if (search) await route.fulfill({ contentType: 'audio/wav', body: silentWav() })
      else await route.fulfill({ status: 404, body: 'unavailable' })
    })
    if (info.project.name.endsWith('mobile')) await page.setViewportSize({ width: 320, height: 780 })
    await page.emulateMedia({ reducedMotion: 'reduce' })
    await page.goto(url)
    const row = page.locator('.track-row').first()
    await expect.poll(() => batches.length).toBe(1)
    await row.locator('.track-main').click({ trial: true })
    const before = await row.boundingBox()
    release()
    await expect(row.locator('.track-local-badge')).toBeVisible()
    await expect(row.locator('.quality-badge')).toBeVisible()
    expect(await row.boundingBox()).toEqual(before)
    expect(batches).toHaveLength(1)
    expect(batches[0]).toHaveLength(count)
    await expect(page.locator('.track-local-badge')).toHaveCount(1)
    await row.locator('.track-main').click()
    await expect.poll(() => localOpened).toBe(true)
    await expect(row.locator('.track-equalizer')).toBeVisible()
    await expect(page.locator('.mini-player .player-spinner')).toHaveCount(0)
    await expect(row.locator('.track-local-badge')).toHaveCount(search ? 1 : 0)
    expect(state.playInfoRequests).toEqual(search ? [] : [trackId])
    expect(state.mediaRequests).toBe(search ? 0 : 1)
    expect(batches).toHaveLength(1)
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
    await page.screenshot({ path: info.outputPath('local-match.png') })
  })
}

test('全局搜索兼容中文输入法组词，提交前不改写查询参数', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/search')
  const input = page.getByRole('textbox', { name: '搜索关键词' })
  await input.dispatchEvent('compositionstart')
  await input.fill('wo ai')
  await expect(input).toHaveValue('wo ai')
  expect(new URL(page.url()).searchParams.get('q')).toBeNull()

  await input.fill('我爱')
  await expect(input).toHaveValue('我爱')
  await input.dispatchEvent('compositionend', { data: '我爱' })
  expect(new URL(page.url()).searchParams.get('q')).toBeNull()
  expect(state.searchRequests).toHaveLength(0)

  await page.getByRole('button', { name: '开始搜索' }).click()
  await expect(page).toHaveURL((url) => url.searchParams.get('q') === '我爱')
  await expect(input).toHaveValue('我爱')
  await expect(page.locator('.search-result-region .track-row')).toHaveCount(5)
  expect(state.searchRequests).toHaveLength(1)
})

test('榜单按平台读取目录，只有三个主榜预取详情，筛选曲目、整榜播放与返回可用', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/?source=wy')
  const panels = page.locator('article.board-peak')
  const directory = page.getByRole('region', { name: '更多垂类榜单' })
  await expect(panels).toHaveCount(3)
  await expect(page.locator('.board-peak button.board-song')).toHaveCount(9)
  await expect(directory.getByRole('link')).toHaveCount(30)
  expect(new Set(state.details)).toEqual(new Set(['wy:0', 'wy:1', 'wy:2']))
  expect(state.details).toHaveLength(3)

  await selectSource(page, 'tx', '榜单')
  await expect(page).toHaveURL((url) => url.searchParams.get('source') === 'tx')
  const board = page.getByRole('article', { name: '精选测试榜34', exact: true })
  await expect(board.getByRole('button', { name: '播放 精选测试榜34歌曲1', exact: true })).toBeVisible()
  await expect(panels).toHaveCount(3)
  await expect(directory.getByRole('link').first()).toHaveAccessibleName('打开榜单 精选测试榜37')
  await expect(directory.getByRole('link')).toHaveCount(30)
  expect(state.chartRequests).toEqual(['wy', 'tx'])
  expect(new Set(state.details)).toEqual(new Set(['wy:0', 'wy:1', 'wy:2', 'tx:33', 'tx:34', 'tx:35']))

  await board.getByRole('button', { name: '播放 精选测试榜34', exact: true }).click()
  const mini = page.getByRole('contentinfo', { name: '音乐播放器' })
  await expect(mini).toContainText('精选测试榜34歌曲1')
  await expect(mini.getByRole('button', { name: '暂停', exact: true })).toBeVisible()
  expect(state.playInfoRequests).toEqual(['tx:330'])
  expect(state.mediaRequests).toBeGreaterThan(0)
  expect(state.sourceRequests).toBe(0)
  await expect(page.getByRole('dialog', { name: '需要配置自定义源' })).toHaveCount(0)
  await board.getByRole('link', { name: '打开榜单 精选测试榜34' }).click()
  await expect(page.getByRole('heading', { name: '精选测试榜34', exact: true })).toBeVisible()
  await expect(page.locator('.track-row')).toHaveCount(7)
  const filter = page.getByRole('searchbox', { name: '筛选歌曲' })
  await filter.fill('精选测试榜34歌曲5')
  await expect(page.locator('.track-row')).toHaveCount(1)
  await expect(page.locator('.track-row')).toContainText('精选测试榜34歌曲5')
  await filter.clear()
  await expect(page.locator('.track-row')).toHaveCount(7)
  await page.getByRole('link', { name: '回到榜单目录' }).click()
  await expect(board).toBeVisible()
  await expect(directory.getByRole('link')).toHaveCount(30)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.screenshot({ path: test.info().outputPath('charts-directory.png'), fullPage: true })
})

for (const mode of ['设备直连', '服务器中转'] as const) {
  test(`音频传输方式选择${mode}后重新打开页面遵守所选路径`, async ({ page }, testInfo) => {
    const state = await fixture(page, { streamId: 'BROWSEPLAYBACK2026' })
    let relayed = false
    await page.route('**/api/v1/tracks/*/stream?*', (route) => {
      relayed = true
      return route.fulfill({ contentType: 'audio/wav', body: silentWav() })
    })
    await page.goto('/settings#playback-settings')
    const choice = page.getByRole('combobox', { name: '音频传输方式' })
    await expect(choice).toHaveText('自动（推荐）')
    await choice.click()
    await page.getByRole('option', { name: mode }).click()
    await expect(choice).toHaveText(mode)
    await expect(page.getByRole('switch', { name: '模拟逐字歌词' })).toBeAttached()
    await page.screenshot({ path: testInfo.outputPath('transport.png'), scale: 'css' })
    await page.goto('/?source=tx')
    const board = page.getByRole('article', { name: '精选测试榜34', exact: true })
    await board.getByRole('button', { name: '播放 精选测试榜34歌曲1', exact: true }).click()
    await page.getByRole('button', { name: '打开全屏播放器', exact: true }).click()
    const progress = page.getByRole('slider', { name: '播放进度', exact: true })
    await expect.poll(async () => Number(await progress.inputValue())).toBeGreaterThan(0)
    expect(state.playInfoRequests).toEqual(['tx:330'])
    expect(state.mediaRequests > 0).toBe(mode === '设备直连')
    expect(relayed).toBe(mode === '服务器中转')
  })
}

test('自动传输直连失败后复用原音源中转并继续播放', async ({ page }) => {
  const streamId = 'BROWSEPLAYBACK2026'
  const state = await fixture(page, { streamId })
  const mediaRequests: string[] = []
  await page.route(mediaURL, (route) => {
    mediaRequests.push(route.request().url())
    return route.abort()
  })
  await page.route('**/api/v1/tracks/*/stream?*', (route) => {
    mediaRequests.push(route.request().url())
    return route.fulfill({ contentType: 'audio/wav', body: silentWav() })
  })
  await page.goto('/?source=tx')
  const board = page.getByRole('article', { name: '精选测试榜34', exact: true })
  await board.getByRole('button', { name: '播放 精选测试榜34歌曲1', exact: true }).click()

  const mini = page.getByRole('contentinfo', { name: '音乐播放器' })
  await expect(mini).toContainText('精选测试榜34歌曲1')
  await expect(mini.getByRole('button', { name: '暂停', exact: true })).toBeVisible()
  await mini.getByRole('button', { name: '打开全屏播放器', exact: true }).click()
  const progress = page.getByRole('slider', { name: '播放进度', exact: true })
  await expect.poll(async () => Number(await progress.inputValue())).toBeGreaterThan(1)
  expect(state.playInfoRequests).toEqual(['tx:330'])
  expect([...new Set(mediaRequests)]).toEqual([
    mediaURL,
    new URL('/api/v1/tracks/tx%3A330/stream?ref=' + streamId, page.url()).href,
  ])
})

for (const { source, total, offsets } of [
  { source: 'kw', total: 300, offsets: [0, 120, 240] },
  { source: 'kg', total: 500, offsets: [0, 100, 200, 300, 400] },
]) {
  test(`${names[source]}榜单从首页预览续读至第 ${total} 首，榜尾可筛选`, async ({ page }) => {
    await fixture(page)
    const board = catalog.find((item) => item.providerId === source)!
    const reads: string[] = []
    await page.route(`**/api/v1/charts/${encodeURIComponent(board.id)}**`, async (route) => {
      const params = new URL(route.request().url()).searchParams
      const offset = Number(params.get('offset'))
      if (params.get('preview') === '1') {
        reads.push('preview')
        return route.fulfill({
          json: {
            ...board,
            trackCount: total,
            tracks: Array.from({ length: 5 }, (_, i) => track(i + 1, `排名第${i + 1}首`, source)),
          },
        })
      }
      reads.push(String(offset))
      const end = Math.min(total, offset + offsets[1])
      await route.fulfill({
        json: {
          ...board,
          trackCount: total,
          nextOffset: end < total ? end : undefined,
          tracks: Array.from({ length: end - offset }, (_, i) =>
            track(offset + i + 1, `排名第${offset + i + 1}首`, source),
          ),
        },
      })
    })
    await page.goto('/?source=' + source)
    const preview = page.getByRole('article', { name: board.title, exact: true })
    await expect(preview.getByRole('button', { name: '播放 排名第1首', exact: true })).toBeVisible()
    expect(reads).toEqual([source === 'kw' ? 'preview' : '0'])
    await preview.getByRole('link', { name: '打开榜单 ' + board.title, exact: true }).click()
    await expect(page.locator('.detail-hero')).toContainText(total + ' 首歌曲')
    await expect(page.locator('.track-row')).toHaveCount(total)
    expect(reads).toEqual([...(source === 'kw' ? ['preview'] : []), ...offsets.map(String)])
    const last = `排名第${total}首`
    await page.getByRole('searchbox', { name: '筛选歌曲' }).fill(last)
    await expect(page.locator('.track-row')).toHaveCount(1)
    await expect(page.locator('.track-row')).toContainText(last)
  })
}

test('新歌入口只在进入后加载，播放使用独立队列，空地区保留新歌目录', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/discover')
  const entry = page.getByRole('link', { name: '新歌推荐', exact: true })
  await expect(entry).toBeVisible()
  expect(state.newRequests).toBe(0)
  await entry.click()
  await expect(page.locator('.new-tracks-page .track-row')).toHaveCount(2)
  await page.getByRole('button', { name: '播放全部', exact: true }).click()
  const mini = page.getByRole('contentinfo', { name: '音乐播放器' })
  await expect(mini).toContainText('all新歌测试')
  await expect(mini.getByRole('button', { name: '暂停', exact: true })).toBeVisible()
  await mini.getByRole('button', { name: '播放队列', exact: true }).click()
  const queue = page.getByRole('region', { name: '播放队列', exact: true })
  await expect(queue.getByRole('list', { name: '待播列表' }).getByRole('listitem')).toHaveCount(2)
  await expect(queue).toContainText('第二首新歌')
  expect(state.playInfoRequests).toEqual(['wy:999'])
  await page.goBack()
  await expect(page.getByRole('heading', { name: '新歌推荐', exact: true })).toBeVisible()
  state.hasNewTracks = false
  await page
    .getByRole('group', { name: '新歌地区' })
    .getByRole('button', { name: '华语', exact: true })
    .click()
  await expect(page.getByText('该地区暂无新歌', { exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '播放全部', exact: true })).toBeDisabled()
  await page.getByRole('link', { name: '返回发现', exact: true }).click()
  await expect(entry).toBeVisible()
})

test('发现消费每日推荐与歌单，刷新失败保留内容，后端未配源时保留原播放状态', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/discover')
  const daily = page.getByRole('article', { name: '每日推荐', exact: true })
  await expect(daily).toContainText('推荐歌曲1')
  await expect(page.getByRole('article', { name: '猜你喜欢', exact: true })).toBeVisible()
  const playlists = page.getByRole('region', { name: '推荐精选歌单', exact: true })
  const cards = playlists.locator('.collection-item')
  await expect(cards).toHaveCount(6)
  await expect(cards.first()).toContainText('12.5万')
  await expect(page.getByRole('heading', { name: '发现', level: 1, exact: true })).toBeVisible()
  expect(state.dailyRequests).toBe(1)
  expect(state.newRequests).toBe(0)
  const first = cards.first()
  const before = await first.boundingBox()
  const refresh = page.getByRole('button', { name: '刷新发现推荐' })
  await refresh.click()
  await expect(refresh).toBeEnabled()
  expect(await first.boundingBox()).toEqual(before)
  state.failDaily = true
  await refresh.click()
  await expect(refresh).toBeEnabled()
  await expect(page.locator('.toast')).toHaveText('测试推荐暂不可用')
  await expect(daily).toContainText('推荐歌曲1')
  await expect(cards).toHaveCount(6)
  expect(await first.boundingBox()).toEqual(before)
  await daily.getByRole('link', { name: '查看每日推荐完整清单 8 首' }).click()
  await expect(page.getByRole('heading', { name: '每日推荐', level: 1 })).toBeVisible()
  await expect(page.locator('.track-row')).toHaveCount(8)
  await expect(page.getByRole('button', { name: /部分推荐未更新（咪咕音乐）/ })).toBeVisible()
  // 平台能力缓存仍可用，但解析时音源被移除，后端 409 仍需提示用户。
  state.sourceRequired = true
  const play = page.getByRole('button', { name: '播放全部', exact: true })
  const sourceDialog = page.getByRole('dialog', { name: '需要配置自定义源' })
  for (let attempt = 1; attempt <= 2; attempt++) {
    await play.click()
    await expect(sourceDialog).toContainText('请先在设置中导入并启用一个可用的自定义音源。')
    await expect(sourceDialog.getByRole('link', { name: '打开自定义源设置' })).toHaveAttribute(
      'href',
      '/settings#lx-source-settings',
    )
    expect(state.playInfoRequests).toEqual(Array(attempt).fill('wy:800'))
    expect(state.mediaRequests).toBe(0)
    expect(state.sourceRequests).toBe(0)
    await expect(page.getByRole('contentinfo', { name: '音乐播放器' })).toContainText('未播放')
    await sourceDialog.getByRole('button', { name: '稍后', exact: true }).click()
  }
  await page.getByRole('link', { name: '返回发现', exact: true }).click()
  await page.getByRole('link', { name: '新歌推荐', exact: true }).click()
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
  const state = await fixture(page, { playable: false })
  await page.goto('/?source=wy')
  await expect(page.locator('.board-peak button.board-song')).toHaveCount(9)
  await expect(page.getByRole('region', { name: '更多垂类榜单' }).getByRole('link')).toHaveCount(30)
  const mini = page.getByRole('contentinfo', { name: '音乐播放器' })
  const before = await mini.textContent()
  const providerRequests = state.providerRequests
  expect(providerRequests).toBeGreaterThan(0)

  for (const label of ['播放 精选测试榜1', '播放 精选测试榜1歌曲1']) {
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
  await expect(page.getByRole('region', { name: '播放队列', exact: true })).toContainText('播放队列为空')
})

test('酷沃最热和最新分别请求，歌单分类选择、续页与回到目录可用', async ({ page }) => {
  // 验证未提供 IntersectionObserver 的页面仍可手动续页。
  await page.addInitScript(() => Object.defineProperty(window, 'IntersectionObserver', { value: undefined }))
  const state = await fixture(page)
  await page.goto('/playlists?source=kw')
  const cards = page.locator('.playlist-section .collection-item')
  const sort = page.getByRole('group', { name: '歌单排序', exact: true })
  const category = page.getByRole('button', { name: '选择歌单分类' })
  await expect(sort.getByRole('button', { name: '最热', exact: true })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
  await expect(cards.first()).toContainText('最热歌单第1页')
  await sort.getByRole('button', { name: '最新', exact: true }).click()
  await expect(cards.first()).toContainText('最新歌单第1页')
  expect(state.playlistRequests.map((query) => query.get('sort'))).toEqual(['hot', 'new'])

  await category.click()
  const dialog = page.getByRole('dialog', { name: '酷我音乐歌单分类' })
  await expect(dialog.getByRole('button', { name: '全部歌单', exact: true })).toHaveCount(1)
  await dialog.getByRole('button', { name: '华语', exact: true }).click()
  await expect(dialog).toHaveCount(0)
  await expect(sort).toHaveCount(0)
  await expect(cards.first()).toContainText('华语歌单第1页')
  await page.getByRole('button', { name: '加载更多', exact: true }).click()
  await expect(cards).toHaveCount(48)
  await expect(cards.first()).toContainText('华语歌单第1页')
  await expect(cards.last()).toContainText('华语歌单第2页')
  await expect(page.getByRole('button', { name: '加载更多', exact: true })).toHaveCount(0)

  await category.click()
  await dialog.getByRole('button', { name: '摇滚', exact: true }).click()
  await expect(cards.first()).toContainText('摇滚歌单第1页')
  await page.getByRole('link', { name: '打开歌单 摇滚歌单第1页-1', exact: true }).click()
  await expect(page.getByRole('heading', { name: '打开的测试歌单', exact: true })).toBeVisible()
  await expect(page.locator('.track-row')).toContainText('歌单歌曲')
  await page.getByRole('link', { name: '回到歌单目录', exact: true }).click()
  await expect(cards.first()).toContainText('摇滚歌单第1页')
})

test('生产书库可直接打开和刷新，保留分类、排序与当前页', async ({ page }) => {
  // HTML 和路由由 Go 提供，仅固定目录 JSON，使 CI 不依赖外部请求配额。
  await page.route(/\/api\/v1\/audiobooks\/library(?:[/?]|$)/, (route) => {
    const url = new URL(route.request().url())
    if (url.pathname.endsWith('/categories'))
      return route.fulfill({
        json: {
          items: [
            { id: '0', name: '全部' },
            { id: '1550', name: '悬疑推理' },
          ],
        },
      })
    expect(url.searchParams.get('classifyId')).toBe('1550')
    if (url.pathname.endsWith('/sorts'))
      return route.fulfill({
        json: {
          items: [
            { id: 'tsScore', name: '综合排序' },
            { id: 'pubDate', name: '最新上架' },
          ],
        },
      })
    expect(url.searchParams.get('sortId')).toBe('pubDate')
    const current = Number(url.searchParams.get('page'))
    expect([2, 3]).toContain(current)
    return route.fulfill({
      json: {
        items: [
          {
            ...collection(current, `悬疑书库第${current}页`, 'kw'),
            id: `kw:book_album_${current}`,
            category: '有声专辑',
            coverUrl: '/covers/placeholder.svg',
          },
        ],
        page: current,
        pageSize: 20,
        total: 41,
        hasMore: current === 2,
      },
    })
  })
  const response = await page.goto('/audiobooks/library?classifyId=1550&sortId=pubDate&page=2')
  expect(response?.status()).toBe(200)
  const books = page.getByRole('region', { name: '分类书库', exact: true })
  await expect(books.getByRole('link', { name: '打开有声专辑 悬疑书库第2页' })).toBeVisible()
  const picker = page.getByRole('button', { name: '选择分类与排序' })
  await expect(picker).toContainText('悬疑推理 · 最新上架')
  const paginator = page.getByRole('navigation', { name: '书库分页' })
  await expect(paginator).toContainText('第 2 / 3 页')
  await paginator.getByRole('button', { name: '下一页' }).click()
  await expect(paginator).toContainText('第 3 / 3 页')
  expect((await page.reload())?.status()).toBe(200)
  await expect(books.getByRole('link', { name: '打开有声专辑 悬疑书库第3页' })).toBeVisible()
  await expect(picker).toContainText('悬疑推理 · 最新上架')
  await expect(paginator.getByRole('button', { name: '下一页' })).toBeDisabled()
})

test('搜索all只发一条聚合请求，保持后端五平台首曲顺序', async ({ page }) => {
  const state = await fixture(page)
  await page.goto('/search?q=测试')
  await expect(page.locator('.track-row')).toHaveCount(5)
  await expect(page.locator('.track-main strong')).toHaveText(providers.map((id) => `${names[id]}搜索歌曲`))
  expect(state.searchRequests).toHaveLength(1)
  expect(new URLSearchParams(state.searchRequests[0]).get('source')).toBe('all')
  await selectSource(page, 'tx', '搜索')
  await expect(page.locator('.track-row')).toHaveCount(1)
  await expect(page.locator('.track-main strong')).toHaveText(['QQ音乐搜索歌曲'])
  expect(state.searchRequests).toHaveLength(2)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})
