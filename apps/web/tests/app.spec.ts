import { expect, test, type Page } from '@playwright/test'
const trackId = 'demo:maple-leaf-rag-1906'
const title = 'Maple Leaf Rag · 1906 年录音'
const secondTitle = 'The Entertainer · 2007 年键盘演奏'

// 必须经过真实卡片点击，避免用深链掩盖首页链接/点击回归。
async function openFirstChart(page: Page) {
  await expect(page.getByRole('heading', { name: '排行榜', exact: true })).toBeVisible()
  await expect(page.locator('.board-peak .board-song[type=button]').first()).toBeVisible()
  const card = page.locator('.board-peak-head a').first()
  await expect(card).toHaveAttribute('href', /^\/charts\/[^/]+$/)
  const href = (await card.getAttribute('href'))!
  const chartTitle = (await card.getByRole('heading').textContent())!
  await card.click()
  await expect(page).toHaveURL((url) => url.pathname === href)
  await expect(page.getByRole('heading', { name: chartTitle, exact: true })).toBeVisible()
  await expect(page.locator('.track-row')).toHaveCount(2)
  await expect(page.getByRole('button', { name: '返回上一页', exact: true })).toHaveCount(0)
  return href
}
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
test.beforeEach(async ({ request }) => {
  // 新浏览器也会恢复服务端队列，先隔离上一用例的播放状态。
  const { dataIdentity } = await (await request.get('/api/v1/auth/session')).json()
  const cleared = await request.patch('/api/v1/client-state', {
    data: {
      generation: dataIdentity.generation,
      queueKey: crypto.randomUUID().replaceAll('-', ''),
      queue: { version: 1, track: null, queue: [] },
      playback: {
        version: 1,
        trackId: null,
        position: 0,
        duration: 0,
        playbackRate: 1,
        quality: 'standard',
        mode: 'list',
      },
    },
  })
  expect(cleared.ok()).toBe(true)
  const demo = await request.patch('/api/v1/providers/demo', { data: { enabled: true } })
  expect(demo.ok()).toBe(true)
  expect(await demo.json()).toMatchObject({ id: 'demo', enabled: true, isDemo: true })
  expect((await request.delete('/api/v1/library/history')).ok()).toBe(true)
  expect((await request.delete(`/api/v1/library/favorites/tracks/${trackId}`)).ok()).toBe(true)
  expect((await request.delete('/api/v1/library/favorites/playlists/demo:coast')).ok()).toBe(true)
  const settings = await request.put('/api/v1/settings', {
    data: {
      downloadRoot: '',
      concurrency: 1,
      writeLyrics: false,
      writeCover: false,
      embedTags: false,
      autoSwitchSource: true,
      fileNameFormat: 'title-artist',
      defaultQuality: 'standard',
      showDirect: true,
    },
  })
  expect(settings.ok()).toBe(true)
})

async function startSlowQualitySwitch(page: Page, paused = false) {
  type AudioProbe = { audio?: HTMLAudioElement; switchedPosition?: number }
  await page.addInitScript(() => {
    const probe: AudioProbe = {}
    Object.assign(window, { __qualityProbe: probe })
    window.Audio = new Proxy(window.Audio, {
      construct(target, args) {
        const audio = Reflect.construct(target, args) as HTMLAudioElement
        probe.audio = audio
        audio.addEventListener('seeked', () => {
          if (audio.src.endsWith('/quality-switched.wav')) probe.switchedPosition ??= audio.currentTime
        })
        return audio
      },
    })
  })
  const wav = silentWav()
  await page.route('https://upload.wikimedia.org/quality-*.wav', (route) => {
    const range = /^bytes=(\d+)-(\d*)$/.exec(route.request().headers().range ?? '')
    if (!range) return route.fulfill({ contentType: 'audio/wav', body: wav })
    const start = Number(range[1])
    const end = range[2] ? Math.min(Number(range[2]), wav.length - 1) : wav.length - 1
    return route.fulfill({
      status: 206,
      contentType: 'audio/wav',
      headers: { 'Accept-Ranges': 'bytes', 'Content-Range': `bytes ${start}-${end}/${wav.length}` },
      body: wav.subarray(start, end + 1),
    })
  })
  let releaseSwitch!: () => void
  const delay = new Promise<void>((resolve) => {
    releaseSwitch = resolve
  })
  let requests = 0
  await page.route('**/api/v1/tracks/*/play-info?*', async (route) => {
    requests++
    const url = new URL(route.request().url())
    const switched = url.searchParams.get('quality') === 'flac'
    if (switched) await delay
    await route.fulfill({
      json: {
        direct: true,
        trackId: decodeURIComponent(url.pathname.split('/').at(-2)!),
        url: `https://upload.wikimedia.org/quality-${switched ? 'switched' : 'initial'}.wav`,
        resolvedTrack: { id: trackId, providerId: 'demo', title, qualities: ['standard', 'flac'] },
        quality: switched ? 'flac' : 'standard',
        mimeType: 'audio/wav',
      },
    })
  })

  const probe = () =>
    page.evaluate(() => {
      const { audio, switchedPosition } =
        (window as Window & { __qualityProbe?: AudioProbe }).__qualityProbe ?? {}
      return { paused: audio?.paused, position: audio?.currentTime ?? 0, src: audio?.src, switchedPosition }
    })
  await page.goto('/')
  await openFirstChart(page)
  await page.getByRole('button', { name: '播放全部', exact: true }).click()
  await expect.poll(async () => (await probe()).paused).toBe(false)
  await page.getByRole('button', { name: '打开全屏播放器', exact: true }).click()
  if (paused) {
    await page.locator('.player-transport.large').getByRole('button', { name: '暂停', exact: true }).click()
    await expect.poll(async () => (await probe()).paused).toBe(true)
  }
  await expect(page.getByLabel('播放辅助工具')).toBeVisible()
  const compact = await page.getByRole('button', { name: '音频选项' }).isVisible()
  const options = page.getByRole('button', { name: '音频选项' })
  const dialog = page.getByRole('dialog', { name: '音频选项' })
  const quality = compact
    ? dialog.getByRole('combobox', { name: '播放音质' })
    : page.getByRole('button', { name: /^音质切换/ })
  if (compact) await options.click()
  await quality.click()
  await page.getByRole(compact ? 'option' : 'menuitem', { name: '无损', exact: true }).click()
  await expect(quality).toBeDisabled()
  const close = async () => {
    if (compact) await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  }
  const checkQuality = async (name: string) => {
    if (compact) {
      if (!(await dialog.isVisible())) await options.click()
      await expect(quality).toContainText(name)
      await close()
    } else {
      await quality.click()
      await expect(page.getByRole('menuitem', { name, exact: true })).toHaveClass(/active/)
      await quality.click()
    }
  }
  return { probe, releaseSwitch, requests: () => requests, close, checkQuality }
}

test('慢网切换音质后从旧音频听到的位置继续播放', async ({ page }) => {
  const { probe, releaseSwitch } = await startSlowQualitySwitch(page)
  const before = (await probe()).position
  try {
    await expect.poll(async () => (await probe()).position).toBeGreaterThan(before + 1.5)
  } finally {
    releaseSwitch()
  }
  await expect.poll(async () => (await probe()).switchedPosition).toBeGreaterThan(before + 1)
})

test('慢网取消音质切换后从原音频的实际进度恢复播放', async ({ page }) => {
  const { probe, releaseSwitch, requests, close, checkQuality } = await startSlowQualitySwitch(page)
  const transport = page.locator('.player-transport.large')
  const before = (await probe()).position
  try {
    await expect.poll(requests).toBe(2)
    await expect.poll(async () => (await probe()).position).toBeGreaterThan(before + 1.5)
    await close()
    await transport.getByRole('button', { name: '取消加载', exact: true }).click()
    await expect.poll(async () => (await probe()).paused).toBe(true)
  } finally {
    releaseSwitch()
  }
  const paused = await probe()
  expect(paused.position).toBeGreaterThan(before + 1.5)
  await checkQuality('自动')
  await transport.getByRole('button', { name: '播放', exact: true }).click()
  await expect.poll(async () => (await probe()).position).toBeGreaterThan(paused.position + 0.4)
  expect((await probe()).src).toMatch(/\/quality-initial\.wav$/)
  expect(requests()).toBe(2)
})

test('系统媒体继续播放保留正在解析的音质', async ({ page }) => {
  type PlaybackControlsWindow = Window & { __resumeFromMediaSession?: () => void }
  await page.addInitScript(() => {
    const session = navigator.mediaSession
    const register = session.setActionHandler.bind(session)
    session.setActionHandler = (action, handler) => {
      if (action === 'play') {
        ;(window as PlaybackControlsWindow).__resumeFromMediaSession = () => handler?.({ action: 'play' })
      }
      register(action, handler)
    }
  })
  const { probe, releaseSwitch, requests, checkQuality } = await startSlowQualitySwitch(page, true)
  try {
    await expect.poll(requests).toBe(2)
    await page.evaluate(() => (window as PlaybackControlsWindow).__resumeFromMediaSession!())
  } finally {
    releaseSwitch()
  }
  await expect.poll(async () => (await probe()).src).toMatch(/\/quality-switched\.wav$/)
  await expect.poll(async () => (await probe()).paused).toBe(false)
  await checkQuality('无损')
  expect(requests()).toBe(2)
})

test('选中新歌后重试解析使用新歌的音质', async ({ page }) => {
  let defaultQuality = 'flac'
  await page.route('**/api/v1/settings', async (route) => {
    const response = await route.fetch()
    await route.fulfill({ response, json: { ...(await response.json()), defaultQuality } })
  })
  await page.route('https://upload.wikimedia.org/quality-retry.wav', (route) =>
    route.fulfill({ contentType: 'audio/wav', body: silentWav() }),
  )
  const secondQualities: (string | null)[] = []
  await page.route('**/api/v1/tracks/*/play-info?*', async (route) => {
    const url = new URL(route.request().url())
    const id = decodeURIComponent(url.pathname.split('/').at(-2)!)
    const quality = url.searchParams.get('quality')
    if (id !== trackId) {
      secondQualities.push(quality)
      if (secondQualities.length === 1 || quality !== '128k')
        return route.fulfill({
          status: 502,
          json: { error: { code: 'unavailable', message: '暂时无法解析第二首歌' } },
        })
    }
    await route.fulfill({
      json: {
        direct: true,
        trackId: id,
        url: 'https://upload.wikimedia.org/quality-retry.wav',
        quality,
        mimeType: 'audio/wav',
      },
    })
  })
  await page.goto('/')
  await openFirstChart(page)
  const miniPlayer = page.locator('.mini-player')
  const pausedControl = miniPlayer.getByRole('button', { name: '暂停', exact: true })
  await page.getByRole('button', { name: `播放 ${title}`, exact: true }).click()
  await expect(pausedControl).toBeVisible()
  defaultQuality = '128k'
  await page.getByRole('button', { name: `播放 ${secondTitle}`, exact: true }).click()
  await miniPlayer.getByRole('button', { name: '播放失败：暂时无法解析第二首歌，点击重试' }).click()
  await expect(pausedControl).toBeVisible()
  expect(secondQualities).toEqual(['128k', '128k'])
})

async function monitorSessionAudio(page: Page) {
  await page.addInitScript(() => {
    const probe = window as Window & { __sessionAudio?: HTMLAudioElement[] }
    probe.__sessionAudio = []
    window.Audio = new Proxy(window.Audio, {
      construct(target, args) {
        const audio = Reflect.construct(target, args) as HTMLAudioElement
        probe.__sessionAudio!.push(audio)
        return audio
      },
    })
  })
}

test('播放结局补发请求较慢时，切歌后产生的新结局仍会自动送达', async ({ page }) => {
  await monitorSessionAudio(page)
  await page.route('https://upload.wikimedia.org/**', (route) =>
    route.fulfill({ contentType: 'audio/wav', body: silentWav() }),
  )
  const settled: { path: string; status: number }[] = []
  let started = 0
  let finishFirst!: () => void
  const firstResponse = new Promise<void>((resolve) => {
    finishFirst = resolve
  })
  await page.route('**/api/v1/library/history/*/outcome', async (route) => {
    if (++started === 1) await firstResponse
    const response = await route.fetch()
    settled.push({ path: new URL(route.request().url()).pathname, status: response.status() })
    await route.fulfill({ response })
  })
  await page.goto('/')
  await openFirstChart(page)
  const miniPlayer = page.locator('.mini-player')
  const waitForListening = () =>
    expect
      .poll(() =>
        page.evaluate(() =>
          (window as Window & { __sessionAudio?: HTMLAudioElement[] }).__sessionAudio?.some(
            (audio) => !audio.paused && audio.currentTime > 1.5,
          ),
        ),
      )
      .toBe(true)
  const playRow = (name: string) => page.getByRole('button', { name: `播放 ${name}`, exact: true }).click()
  try {
    await playRow(title)
    await waitForListening()
    await playRow(secondTitle)
    await expect.poll(() => started).toBe(1)
    await waitForListening()
    await playRow(title)
    await expect(miniPlayer.getByRole('button', { name: '暂停', exact: true })).toBeVisible()
  } finally {
    finishFirst()
  }
  await expect.poll(() => settled.map((entry) => entry.status)).toEqual([200, 200])
  expect(settled[0]?.path).not.toBe(settled[1]?.path)
})

test.describe('会话恢复', () => {
  test.use({ serviceWorkers: 'block' })

  test('播放中会话失效会停止真实音频并清除队列，不依赖刷新页面', async ({ page }) => {
    await monitorSessionAudio(page)
    let authenticated = true
    await page.route('**/api/v1/auth/session', (route) =>
      route.fulfill({
        json: { required: true, authenticated, loginMethod: 'password', deployMode: 'cloud' },
      }),
    )
    await page.route('https://upload.wikimedia.org/**', (route) =>
      route.fulfill({
        contentType: 'audio/wav',
        body: silentWav(),
        headers: { 'Access-Control-Allow-Origin': '*' },
      }),
    )
    await page.goto('/')
    await openFirstChart(page)
    await page.getByRole('button', { name: '播放全部', exact: true }).click()
    await expect(
      page.locator('.mini-player').getByRole('button', { name: '暂停', exact: true }),
    ).toBeVisible()
    await expect
      .poll(() =>
        page.evaluate(() =>
          (window as Window & { __sessionAudio?: HTMLAudioElement[] }).__sessionAudio?.some(
            (audio) => !audio.paused,
          ),
        ),
      )
      .toBe(true)

    authenticated = false
    await page.route('**/api/v1/search?**', (route) =>
      route.fulfill({ status: 401, json: { error: { code: 'unauthorized', message: '会话已过期' } } }),
    )
    await page.goBack()
    await expect(page.getByRole('heading', { name: '排行榜', exact: true })).toBeVisible()
    const trigger = page.getByRole('button', { name: '打开侧栏', exact: true })
    if (await trigger.isVisible()) await trigger.click()
    await page.getByRole('link', { name: '搜索', exact: true }).click()
    const field = page.getByRole('textbox', { name: '搜索关键词' })
    await field.fill('expired-session')
    await field.press('Enter')
    await expect(page.locator('.login-page')).toBeVisible()
    await expect(page.locator('.mini-player')).toHaveCount(0)
    await expect
      .poll(() =>
        page.evaluate(() => {
          const audios = (window as Window & { __sessionAudio?: HTMLAudioElement[] }).__sessionAudio ?? []
          return audios.length > 0 && audios.every((audio) => audio.paused && !audio.getAttribute('src'))
        }),
      )
      .toBe(true)
  })

  test('鉴权请求延迟时刷新任意页面只显示中性会话画布', async ({ page }) => {
    let releaseSession!: () => void
    const sessionGate = new Promise<void>((resolve) => {
      releaseSession = resolve
    })
    await page.route('**/api/v1/auth/session', async (route) => {
      await sessionGate
      await route.continue()
    })

    await page.goto('/library?tab=history')
    await expect(page.locator('.session-pending')).toBeVisible()
    await expect(page.locator('.app-boot-shell')).toHaveCount(0)
    await expect(page.locator('.app-header, .app-boot-header, .mini-player, .login-page')).toHaveCount(0)
    await expect(page.getByLabel('用户名')).toHaveCount(0)

    releaseSession()
    await expect(page.getByRole('heading', { name: '最近播放', exact: true })).toBeVisible()
    await expect(page.locator('.app-boot-shell')).toHaveCount(0)
    await expect(page.locator('.login-page')).toHaveCount(0)
  })

  test('未登录连续刷新不闪顶栏或播放器，确认会话后立即显示登录表单', async ({ page }, testInfo) => {
    const cdp = await page.context().newCDPSession(page)
    await cdp.send('Emulation.setCPUThrottlingRate', { rate: 4 })
    await page.addInitScript(() => {
      const probe = window as Window & { __meloraChromeMounts?: string[] }
      probe.__meloraChromeMounts = []
      const record = (root: Document | Element = document) => {
        for (const selector of ['.app-header', '.app-boot-header', '.mini-player']) {
          const present = (root instanceof Element && root.matches(selector)) || root.querySelector(selector)
          if (present && !probe.__meloraChromeMounts!.includes(selector)) {
            probe.__meloraChromeMounts!.push(selector)
          }
        }
      }
      record()
      new MutationObserver((records) => {
        record()
        // 即使同一批次插入后立即移除，也检查保留在mutation记录中的节点，不能只看最终DOM。
        for (const mutation of records) {
          if (mutation.target instanceof Element) record(mutation.target)
          for (const node of mutation.addedNodes) if (node instanceof Element) record(node)
        }
      }).observe(document, {
        childList: true,
        subtree: true,
        attributes: true,
        attributeFilter: ['class'],
      })
      // 旧身份/用户名缓存只允许预填表单，不能替代服务端会话。
      localStorage.setItem('melora:auth-hint:v1', 'in')
      localStorage.setItem('melora:login-username:v1', 'cached-owner')
    })

    const sessionGate = () => {
      let release!: () => void
      const promise = new Promise<void>((resolve) => {
        release = resolve
      })
      return { promise, release }
    }
    let gate = sessionGate()
    await page.route('**/api/v1/auth/session', async (route) => {
      if (route.request().method() !== 'GET') return route.continue()
      await gate.promise
      await route.fulfill({
        json: {
          required: true,
          authenticated: false,
          loginMethod: 'password',
          deployMode: 'cloud',
        },
        headers: { 'Cache-Control': 'no-store' },
      })
    })

    for (let attempt = 0; attempt < 4; attempt += 1) {
      if (attempt > 0) gate = sessionGate()
      await page.emulateMedia({ reducedMotion: attempt === 3 ? 'reduce' : 'no-preference' })
      if (attempt === 0) await page.goto('/', { waitUntil: 'commit' })
      else await page.reload({ waitUntil: 'commit' })

      await expect(page.locator('.session-pending')).toBeVisible()
      await expect(page.locator('.session-pending')).toHaveCount(1)
      await expect(page.locator('.app-boot-shell')).toHaveCount(0)
      await expect(page.locator('.app-header, .app-boot-header, .mini-player, .login-page')).toHaveCount(0)
      await expect(page.getByLabel('用户名')).toHaveCount(0)
      await expect
        .poll(() =>
          page.evaluate(
            () => (window as Window & { __meloraChromeMounts?: string[] }).__meloraChromeMounts ?? null,
          ),
        )
        .toEqual([])
      await page.waitForLoadState('domcontentloaded')
      if (attempt === 0) {
        await page.screenshot({ path: testInfo.outputPath('session-pending.png') })
      }

      gate.release()
      await expect(page.locator('.login-page')).toBeVisible()
      await expect(page.locator('.session-pending')).toHaveCount(0)
      await expect(page.locator('.app-boot-shell')).toHaveCount(0)
      await expect(page.locator('.app-header, .app-boot-header, .mini-player')).toHaveCount(0)
      const form = page.locator('.login-form')
      await expect(form).toBeVisible()
      const loginPaint = await form.evaluate((node) => {
        const style = getComputedStyle(node)
        return { opacity: style.opacity, animationName: style.animationName }
      })
      expect(loginPaint).toEqual({ opacity: '1', animationName: 'none' })
      await expect(page.getByRole('textbox', { name: '用户名', exact: true })).toHaveValue('cached-owner')
      await expect
        .poll(() =>
          page.evaluate(
            () => (window as Window & { __meloraChromeMounts?: string[] }).__meloraChromeMounts ?? null,
          ),
        )
        .toEqual([])
      if (attempt === 0) {
        await page.screenshot({ path: testInfo.outputPath('login-session-ready.png') })
      }
    }
  })
})

async function navigateFromSidebar(page: Page, name: string) {
  const menu = page.getByRole('button', { name: '打开侧栏' })
  if (await menu.isVisible()) await menu.click()
  await page.getByRole('navigation', { name: '主导航' }).getByRole('link', { name, exact: true }).click()
}

test('侧栏触摸打开不画外圈，键盘接手时显示焦点', async ({ page, isMobile }) => {
  test.skip(!isMobile)
  await page.goto('/')
  await page.getByRole('button', { name: '打开侧栏' }).tap()
  const nav = page.getByRole('navigation', { name: '主导航' })
  const charts = nav.getByRole('link', { name: '排行榜', exact: true })
  await expect(charts).toBeFocused()
  await expect(charts).toHaveCSS('outline-style', 'none')
  await page.keyboard.press('Shift+Tab')
  const search = nav.getByRole('link', { name: '搜索', exact: true })
  await expect(search).toBeFocused()
  await expect(search).toHaveCSS('outline-style', 'solid')
})

test('Demo 目录 API、全部页面与稳定导航', async ({ page, request }, testInfo) => {
  const errors: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  await page.goto('/')
  await expect(page.getByRole('heading', { name: '排行榜', exact: true })).toBeVisible()
  await expect(page.locator('.board-peak .board-song[type=button]').first()).toBeVisible()
  await expect(page.locator('.board-peak-head a').first()).toBeVisible()
  await expect(page.locator('.main-nav a')).toHaveCount(8)
  await expect(page.locator('.main-nav a[href$="/downloads"]')).toHaveCount(1)
  await expect(page.locator('.page-heading .eyebrow, .chart-copy small, .content-footer')).toHaveCount(0)
  await expect(page.locator('.mini-track')).toContainText('未播放')
  await expect(page.locator('.mini-track')).toContainText('请选择歌曲')
  const response = await request.get('/api/v1/recommendations/daily')
  expect(response.ok()).toBe(true)
  const daily = (await response.json()) as {
    tracks: { title: string }[]
    playlists: { title: string }[]
  }
  expect(daily.tracks).toHaveLength(2)
  expect(daily.playlists.length).toBeGreaterThan(0)
  const newTracks = await request.get('/api/v1/discovery/new-tracks?area=all')
  expect(newTracks.ok()).toBe(true)
  const discovery = (await newTracks.json()) as {
    area: string
    areas: { id: string; name: string }[]
    tracks: { title: string; providerId: string }[]
  }
  expect(discovery.area).toBe('all')
  expect(discovery.tracks).toHaveLength(2)
  expect(discovery.tracks.every((track) => track.providerId === 'demo')).toBe(true)
  await page.screenshot({ path: testInfo.outputPath('home.png') })
  const chartPath = await openFirstChart(page)
  const chartResponse = await request.get(`/api/v1${chartPath}`)
  expect(chartResponse.ok()).toBe(true)
  expect((await chartResponse.json()).tracks).toHaveLength(2)
  await page.reload()
  await expect(page.locator('.track-row')).toHaveCount(2)
  await page.locator('.detail-byline a').click()
  await expect(page).toHaveURL((url) => url.pathname === '/')
  await expect(page.locator('.board-peak .board-song[type=button]').first()).toBeVisible()
  for (const [name, heading] of [
    ['发现', '发现'],
    ['歌单', '歌单'],
    ['我的列表', '我的列表'],
  ]) {
    await navigateFromSidebar(page, name)
    await expect(page.getByRole('heading', { name: heading, exact: true })).toBeVisible()
    if (name === '发现') {
      await expect(page.getByRole('article', { name: '猜你喜欢' })).toBeVisible()
      await expect(page.locator('.discover-feature')).toHaveCount(daily.tracks.length)
      await expect(page.locator('.discover-page .collection-item')).toHaveCount(daily.playlists.length)
      await expect(page.getByRole('link', { name: '音源设置', exact: true })).toHaveCount(0)
      await expect(page.getByRole('link', { name: '管理音源', exact: true })).toHaveCount(0)
      await page.getByRole('link', { name: '新歌推荐' }).click()
      await expect(page.locator('.new-tracks-page .track-row')).toHaveCount(discovery.tracks.length)
      await page.getByRole('link', { name: '返回发现', exact: true }).click()
      await expect(page.getByRole('heading', { name: '发现', exact: true, level: 1 })).toBeVisible()
      await expect(page.locator('.daily-feature, .demo-note')).toHaveCount(0)
    }
    await expect(page.locator('.mini-player')).toBeVisible()
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  }
  await navigateFromSidebar(page, '下载任务')
  await expect(page.getByRole('heading', { name: '下载任务', exact: true })).toBeVisible()
  await expect(page.getByText('暂时没有进行中的任务')).toBeVisible()
  await navigateFromSidebar(page, '设置')
  await expect(page.getByRole('heading', { name: '设置', exact: true })).toBeVisible()
  await page.getByRole('link', { name: '自定义源', exact: true }).click()
  const sources = page.locator('#lx-source-settings')
  await expect(sources.getByRole('heading', { name: '自定义源管理', exact: true })).toBeVisible()
  await expect(sources.getByText('尚未导入音源', { exact: true })).toBeVisible()
  await expect(sources.getByRole('button', { name: '导入 LX 音源', exact: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: '音乐目录', exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '保存设置', exact: true })).toHaveCount(0)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.screenshot({ path: testInfo.outputPath('settings.png') })
  expect(errors).toEqual([])
})
test('收藏歌曲、歌单和服务器持久化', async ({ page }) => {
  await page.goto('/')
  await openFirstChart(page)
  const favorite = page.getByRole('button', { name: `收藏 ${title}`, exact: true })
  const more = page.getByRole('button', { name: `更多操作 ${title}`, exact: true })
  if (!(await favorite.isVisible())) await more.click()
  await favorite.click()
  const remove = page.getByRole('button', { name: `取消收藏 ${title}`, exact: true })
  await expect(remove).toBeVisible()
  await page.goto('/library?tab=tracks')
  await expect(page.locator('.track-row')).toHaveCount(1)
  await page.reload()
  await expect(page.getByText(title, { exact: true })).toBeVisible()
  await page.goto('/playlists/demo:coast')
  await page.getByRole('button', { name: '收藏歌单', exact: true }).click()
  await expect(page.getByRole('button', { name: '已收藏', exact: true })).toBeVisible()
  await page.goto('/library?tab=playlists')
  await expect(page.getByText('海岸慢听', { exact: true })).toBeVisible()
})
test('搜索歌曲/歌手/专辑/歌单与空态', async ({ page }) => {
  async function search(query: string) {
    const field = page.getByRole('textbox', { name: '搜索关键词' })
    await field.fill(query)
    await field.press('Enter')
  }
  await page.goto('/search?q=Joplin')
  await expect(page.locator('.track-row')).toHaveCount(2)
  await page.getByRole('button', { name: '歌手', exact: true }).click()
  await expect(page.getByText('没有找到相关内容')).toBeVisible()
  await search('Marine')
  await expect(page.locator('.artist-bubble .artist-link')).toHaveCount(1)
  await page.getByRole('button', { name: '专辑', exact: true }).click()
  // Router 的导航可能延后提交；先确认类型确已切换，再从全局入口发下一次查询。
  await expect(page).toHaveURL((url) => url.searchParams.get('type') === 'album')
  await expect(page.getByRole('button', { name: '专辑', exact: true })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
  await search('Joplin')
  await expect(page.locator('.collection-item')).toHaveCount(2)
  await page.getByRole('button', { name: '歌单', exact: true }).click()
  await expect(page).toHaveURL((url) => url.searchParams.get('type') === 'playlist')
  await expect(page.getByRole('button', { name: '歌单', exact: true })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
  await search('海岸')
  await expect(page.getByText('海岸慢听', { exact: true })).toBeVisible()
  await search('NO_MATCH_24680')
  await expect(page).toHaveURL(
    (url) => url.searchParams.get('q') === 'NO_MATCH_24680' && url.searchParams.get('type') === 'playlist',
  )
  await expect(page.getByText('没有找到相关内容')).toBeVisible()
})
test('浏览器实际播放、跨页不断播、沉浸封面歌词切换与队列', async ({ page }, testInfo) => {
  let directRequests = 0
  await page.route('https://upload.wikimedia.org/**', async (route) => {
    directRequests++
    await route.fulfill({
      status: 200,
      contentType: 'audio/wav',
      body: silentWav(),
      headers: { 'Access-Control-Allow-Origin': '*' },
    })
  })
  await page.goto('/')
  await openFirstChart(page)
  await page.getByRole('button', { name: '播放全部', exact: true }).click()
  await expect(page.locator('.mini-player').getByRole('button', { name: '暂停', exact: true })).toBeVisible()
  expect(directRequests).toBeGreaterThan(0)
  await page.locator('.detail-byline a').click()
  await expect(page.locator('.board-peak').first()).toBeVisible()
  await navigateFromSidebar(page, '发现')
  await expect(page.getByRole('heading', { name: '发现', exact: true, level: 1 })).toBeVisible()
  await expect(page.locator('.mini-player').getByRole('button', { name: '暂停', exact: true })).toBeVisible()
  await page.getByRole('button', { name: '打开全屏播放器' }).click()
  await expect(page).toHaveURL(/now-playing/)
  await expect(page.locator('.main-nav')).toHaveCount(0)
  await expect(page.locator('.mini-player')).toHaveCount(0)
  await expect(page.getByRole('heading', { name: title, exact: true })).toBeVisible()
  await page.screenshot({ path: testInfo.outputPath('now-playing.png') })
  await expect(page.locator('.direct-status')).toHaveCount(0)
  const coverButton = page.getByRole('button', { name: '点击封面显示完整歌词', exact: true })
  if (await coverButton.isVisible()) await coverButton.click()
  else {
    await page.getByRole('button', { name: '信息', exact: true }).click()
    await expect(page.getByText('音频信息', { exact: true })).toBeVisible()
    await page.getByRole('button', { name: '歌词', exact: true }).click()
  }
  await expect(page.getByRole('dialog', { name: '歌词', exact: true })).toHaveCount(0)
  await expect(page.locator('.player-lyrics-panel')).toContainText('暂无歌词')
  await page.getByRole('button', { name: '播放队列', exact: true }).click()
  const queue = page.getByRole('region', { name: '播放队列', exact: true })
  await expect(queue.locator('.queue-track')).toHaveCount(2)
  await queue.locator('.queue-track').filter({ hasText: secondTitle }).click()
  await queue.getByRole('button', { name: '收起播放队列' }).click()
  await expect(page.getByRole('heading', { name: secondTitle, exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: '暂停', exact: true })).toBeVisible()
  await page.getByRole('button', { name: '暂停', exact: true }).click()
  await page.getByRole('button', { name: '收起播放器' }).click()
  await expect(page.getByRole('heading', { name: '发现', exact: true })).toBeVisible()
  await navigateFromSidebar(page, '我的列表')
  await page.getByRole('link', { name: '最近', exact: true }).click()
  await expect(page.locator('.track-row')).toHaveCount(2)
})
test('未授权下载不伪造成功，目录自动保存明确报错且其它偏好可保存', async ({ page, request }) => {
  expect((await request.patch('/api/v1/settings', { data: { downloadMode: 'server' } })).ok()).toBe(true)
  await page.goto('/')
  await openFirstChart(page)
  const row = page.locator('.track-row').first()
  const save = row.getByRole('button', { name: `下载 ${title}`, exact: true })
  if (await save.isVisible()) await save.click()
  else {
    await row.getByRole('button', { name: `更多操作 ${title}`, exact: true }).click()
    await page
      .getByRole('dialog', { name: '歌曲操作', exact: true })
      .getByRole('button', { name: `下载 ${title}`, exact: true })
      .click()
  }
  await expect(page.getByText('先选择一个音乐保存位置')).toBeVisible()
  await page.getByRole('link', { name: '前往下载设置' }).click()
  const directory = page.getByRole('textbox', { name: '下载保存目录', exact: true })
  await directory.fill('/etc')
  await directory.press('Tab')
  await expect(page.locator('#download-directory-feedback')).toContainText(/授权|目录/)
  for (const label of ['另存歌词文件（LRC）', '另存封面图片']) {
    await expect(page.getByRole('switch', { name: label, exact: true })).toHaveCount(0)
  }
  await page.getByRole('switch', { name: '内嵌元数据（ID3）与封面', exact: true }).click()
  await expect(page.locator('#setting-embedTags-feedback')).toHaveText('已保存')
  await page.reload()
  await expect(page.getByRole('switch', { name: '内嵌元数据（ID3）与封面', exact: true })).toHaveAttribute(
    'aria-checked',
    'true',
  )
  await expect(directory).toHaveValue('')
  await expect(page.getByRole('switch', { name: '显示直连播放状态' })).toHaveCount(0)
})

test('刷新与移动端所有主要页面无横向溢出', async ({ page }) => {
  for (const path of [
    '/',
    '/discover',
    '/playlists',
    '/search?q=Joplin',
    '/library',
    '/downloads',
    '/settings',
    '/now-playing',
  ]) {
    await page.goto(path)
    await expect(page.locator('h1,h3').first()).toBeVisible()
    await expect(page.locator('.query-pending:visible')).toHaveCount(0)
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), path).toBe(true)
  }
})

test('慢速后台刷新保留歌曲行与播放器位置', async ({ page }) => {
  await page.goto('/')
  const chartPath = await openFirstChart(page)
  const firstRow = page.locator('.track-row').first()
  const before = await page.locator('.mini-player').boundingBox()
  const rowBefore = (await firstRow.boundingBox())!
  await firstRow.evaluate((element) => element.setAttribute('data-stability-marker', 'original'))
  await page.route(`**/api/v1${chartPath}`, async (route) => {
    await new Promise((resolve) => setTimeout(resolve, 800))
    await route.continue()
  })
  const refresh = page.getByRole('button', { name: '刷新榜单', exact: true })
  // 桌面/移动都必须能实际操作刷新，不以绕过控件的导航替代。
  await expect(refresh).toBeVisible()
  const response = page.waitForResponse(
    (response) => new URL(response.url()).pathname === `/api/v1${chartPath}`,
  )
  const buttonBefore = (await refresh.boundingBox())!
  await refresh.click()
  await expect(refresh).toBeDisabled()
  await expect(page.locator('.track-row[data-stability-marker="original"]')).toHaveCount(1)
  await expect(page.locator('.query-pending:visible')).toHaveCount(0)
  const buttonDuring = (await refresh.boundingBox())!
  expect(buttonDuring.width).toBeCloseTo(buttonBefore.width, 0)
  expect(buttonDuring.height).toBeCloseTo(buttonBefore.height, 0)
  expect(Math.abs((await firstRow.boundingBox())!.y - rowBefore.y)).toBeLessThan(2)
  expect(await page.locator('.mini-player').boundingBox()).toEqual(before)
  expect((await response).ok()).toBe(true)
  await expect(refresh).toBeEnabled()
  await expect(page.locator('.track-row[data-stability-marker="original"]')).toHaveCount(1)
  expect(await page.locator('.mini-player').boundingBox()).toEqual(before)
})

test('下载退避不丢失任务，可暂停和继续', async ({ page }) => {
  // 此项使用明确的 API/SSE 状态夹具，不声称写入实际音频。
  let state = 'retry_wait'
  const job = () => ({
    id: 'test-retry',
    quality: 'standard',
    state,
    bytesDone: 512,
    bytesTotal: 4096,
    speed: 0,
    targetPath: '/test-fixture/music.ogg',
    createdAt: '2026-09-07T00:00:00Z',
    updatedAt: '2026-09-07T00:00:00Z',
    track: {
      id: trackId,
      providerId: 'demo',
      title,
      artist: 'United States Marine Band',
      album: 'Demo',
      duration: 115,
      coverUrl: '/covers/paper.svg',
      qualities: ['standard'],
      canDownload: true,
    },
  })
  await page.route('**/api/v1/downloads', (route) => route.fulfill({ json: [job()] }))
  await page.route('**/api/v1/downloads/events', (route) =>
    route.fulfill({
      contentType: 'text/event-stream',
      body: `event: downloads\ndata: ${JSON.stringify([job()])}\n\n`,
    }),
  )
  await page.route('**/api/v1/downloads/test-retry/*', async (route) => {
    state = route.request().url().endsWith('/pause') ? 'paused' : 'queued'
    await route.fulfill({ json: job() })
  })
  await page.goto('/downloads')
  await expect(page.getByText('等待重试', { exact: true })).toBeVisible()
  await expect(page.locator('.download-row')).toHaveCount(1)
  await page.getByRole('button', { name: `暂停 ${title}`, exact: true }).click()
  await expect(page.getByText('已暂停', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: `继续 ${title}`, exact: true }).click()
  await expect(page.getByText('排队中', { exact: true })).toBeVisible()
})

test('发现推荐与次级新歌独立，地区切换保留旧歌并显示更新状态', async ({ page, request }) => {
  const response = await request.get('/api/v1/discovery/new-tracks?area=all')
  expect(response.ok()).toBe(true)
  const demo = (await response.json()) as { tracks: { id: string; title: string; providerId: string }[] }
  expect(demo.tracks).toHaveLength(2)
  expect(demo.tracks.every((track) => track.providerId === 'demo')).toBe(true)
  // Demo 实际只提供“全部”；地区切换是明确的 UI 夹具，不冒充实时地区新歌数据。
  const areas = [
    { id: 'all', name: '全部' },
    { id: 'western', name: '欧美' },
    { id: 'zh', name: '华语' },
  ]
  const requestedAreas: string[] = []
  await page.route('**/api/v1/discovery/new-tracks?*', async (route) => {
    const query = new URL(route.request().url()).searchParams
    const area = query.get('area') || 'all'
    requestedAreas.push(area)
    expect(query.has('source')).toBe(false)
    if (area !== 'all') await new Promise((resolve) => setTimeout(resolve, 650))
    await route.fulfill({
      json: {
        title: '新歌速递',
        area,
        areas,
        tracks: area === 'all' ? demo.tracks : area === 'western' ? [demo.tracks[1]] : [],
      },
    })
  })
  await page.goto('/discover')
  await page.getByRole('link', { name: '新歌推荐' }).click()
  await expect(page.getByRole('heading', { name: '新歌推荐', exact: true, level: 1 })).toBeVisible()
  await expect(page.locator('.new-tracks-page .track-row')).toHaveCount(2)
  const filter = page.getByRole('group', { name: '新歌地区', exact: true })
  await expect(filter.getByRole('button')).toHaveText(areas.map((area) => area.name))
  await filter.getByRole('button', { name: '欧美', exact: true }).click()
  await expect(filter.getByRole('status')).toContainText('正在切换地区，暂时保留上次歌曲…')
  await expect(page.locator('.new-tracks-page .track-row')).toHaveCount(2)
  await expect.poll(() => requestedAreas.includes('western')).toBe(true)
  await expect(filter.getByRole('button', { name: '欧美', exact: true })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
  await expect(page.locator('.new-tracks-page .track-row .track-title strong')).toHaveText([
    demo.tracks[1].title,
  ])
  await expect(filter.getByRole('status')).toContainText('1 首新歌')
  await filter.getByRole('button', { name: '华语', exact: true }).click()
  await expect(page.getByRole('heading', { name: '该地区暂无新歌', exact: true })).toBeVisible()
  await expect(page.locator('.new-tracks-page .track-row')).toHaveCount(0)
  await expect(filter.getByRole('status')).toContainText('0 首新歌')
  await filter.getByRole('button', { name: '全部', exact: true }).click()
  await expect(page.locator('.new-tracks-page .track-row')).toHaveCount(2)
  await expect(filter.getByRole('button', { name: '全部', exact: true })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
  expect(requestedAreas).toEqual(expect.arrayContaining(['all', 'western', 'zh']))
  await page.getByRole('link', { name: '返回发现', exact: true }).click()
  await expect(page.locator('.discover-page .collection-item').first()).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('歌单分类来自API，全部仅一个，分类按钮实际切换结果', async ({ page, request }) => {
  const response = await request.get('/api/v1/playlist-categories')
  expect(response.ok()).toBe(true)
  const { categories } = (await response.json()) as {
    categories: { id: string; name: string; group: string }[]
  }
  expect(categories.length).toBeGreaterThan(0)
  const category = categories.find((item) => item.id !== 'all' && item.name !== '全部')!
  expect(category).toBeTruthy()
  const playlists = await request.get(
    `/api/v1/playlists?category=${encodeURIComponent(category.id)}&source=all&page=1`,
  )
  expect(playlists.ok()).toBe(true)
  const expected = (await playlists.json()) as { title: string }[]
  expect(expected.length).toBeGreaterThan(0)
  expect(expected.length).toBeLessThanOrEqual(24)
  await page.goto('/playlists')
  await page.getByRole('button', { name: '选择歌单分类', exact: true }).click()
  const categoryDialog = page.getByRole('dialog', { name: /歌单分类$/ })
  await expect(categoryDialog).toBeVisible()
  await expect(categoryDialog.getByRole('button', { name: '全部歌单', exact: true })).toHaveCount(1)
  for (const item of categories.filter((item) => item.id !== 'all')) {
    await expect(categoryDialog.getByRole('button', { name: item.name, exact: true })).toBeVisible()
  }
  await categoryDialog.getByRole('button', { name: category.name, exact: true }).click()
  await expect(categoryDialog).not.toBeVisible()
  await expect(page).toHaveURL(
    (url) => url.searchParams.get('category') === category.id && url.searchParams.get('page') === '1',
  )
  await expect(page.getByRole('button', { name: '选择歌单分类', exact: true })).toContainText(category.name)
  await expect(page.locator('.collection-grid .collection-copy > strong')).toHaveText(
    expected.map((item) => item.title),
  )
  await expect(page.locator('.playlist-more')).toHaveCount(0)
})

test('歌单按24条追加分页，保留旧卡片且更换分类重置到第一页', async ({ page, request }) => {
  const categoryResponse = await request.get('/api/v1/playlist-categories')
  expect(categoryResponse.ok()).toBe(true)
  const { categories } = (await categoryResponse.json()) as { categories: { id: string; name: string }[] }
  const category = categories.find((item) => item.id !== 'all' && item.name !== '全部')!
  expect(category).toBeTruthy()
  const seedResponse = await request.get('/api/v1/playlists?source=all&category=all&page=1')
  expect(seedResponse.ok()).toBe(true)
  const seed = (await seedResponse.json())[0]
  expect(seed).toBeTruthy()
  // 25 张显式分页夹具，只验证 UI/查询参数，不宣称后端 Demo 有 25 张真实歌单。
  const items = Array.from({ length: 25 }, (_, index) => ({
    ...seed,
    id: `ui-fixture:page-${index + 1}`,
    title: `分页夹具 · ${index + 1}`,
    description: '仅用于分页控件回归测试',
  }))
  const queries: { page: number; category: string; source: string | null }[] = []
  await page.route('**/api/v1/playlists?*', async (route) => {
    const query = new URL(route.request().url()).searchParams
    const pageNumber = Number(query.get('page'))
    const selected = query.get('category') || 'all'
    expect(pageNumber).toBeGreaterThanOrEqual(1)
    queries.push({ page: pageNumber, category: selected, source: query.get('source') })
    await route.fulfill({
      json:
        selected === 'all'
          ? items.slice((pageNumber - 1) * 24, pageNumber * 24)
          : [{ ...items[0], title: '分类夹具 · 第一页' }],
    })
  })
  await page.goto('/playlists')
  const links = page.locator('.collection-grid .collection-copy')
  await expect(links.first()).toContainText('分页夹具 · 1')
  const first = await links.first().elementHandle()
  await page.locator('.collection-grid').scrollIntoViewIfNeeded()
  await links.nth(23).scrollIntoViewIfNeeded()
  await expect(links).toHaveCount(25)
  await expect(links.last()).toContainText('分页夹具 · 25')
  expect(await links.first().evaluate((el, prev) => el === prev, first)).toBe(true)
  await expect(page.locator('.playlist-more')).toHaveCount(0)
  await page.getByRole('button', { name: '选择歌单分类', exact: true }).click()
  await page
    .getByRole('dialog', { name: /歌单分类$/ })
    .getByRole('button', { name: category.name, exact: true })
    .click()
  await expect(page).toHaveURL(
    (url) => url.searchParams.get('category') === category.id && url.searchParams.get('page') === '1',
  )
  await expect(page.locator('.collection-grid .collection-copy > strong')).toHaveText(['分类夹具 · 第一页'])
  await expect(links).toHaveCount(1)
  expect(queries).toEqual(
    expect.arrayContaining([
      { page: 1, category: 'all', source: 'demo' },
      { page: 2, category: 'all', source: 'demo' },
      { page: 1, category: category.id, source: 'demo' },
    ]),
  )
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('下载请求与文件格式分别可见，素材写入期间行和按钮不消失', async ({ page }, testInfo) => {
  // UI+真实EventSource重连夹具：不冒充真实平台媒体，不向真实目录写文件。
  if (testInfo.project.name === 'mobile') await page.setViewportSize({ width: 320, height: 740 })
  const errors: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  const track = {
    id: 'kw:format-v8',
    providerId: 'kw',
    title: '下载格式回归歌曲',
    artist: '测试歌手',
    album: '测试专辑',
    duration: 180,
    coverUrl: '',
    qualities: ['flac'],
    canDownload: true,
  }
  let current = {
    id: 'format-v8',
    track,
    quality: 'flac',
    state: 'resolving',
    bytesDone: 0,
    bytesTotal: 0,
    speed: 0,
    targetPath: '/fixture/Singles/下载格式回归歌曲.audio',
    createdAt: '2026-09-08T00:00:00Z',
    updatedAt: '2026-09-08T00:00:00Z',
    warning: '',
  }
  await page.route('**/api/v1/downloads', (route) => route.fulfill({ json: [current] }))
  await page.route('**/api/v1/downloads/events', (route) =>
    route.fulfill({
      contentType: 'text/event-stream',
      body: `retry: 300\nevent: downloads\ndata: ${JSON.stringify([current])}\n\n`,
    }),
  )
  await page.goto('/downloads')
  const row = page.locator('.download-row')
  await expect(row).toHaveCount(1)
  await expect(row).toContainText('请求 无损·FLAC')
  await expect(row).toContainText('文件 未识别')
  const original = await row.elementHandle()
  const cancel = page.getByRole('button', { name: `取消 ${track.title}`, exact: true })
  const beforeRow = await row.boundingBox()
  const beforeCancel = await cancel.boundingBox()
  current = {
    ...current,
    state: 'downloading',
    bytesDone: 1024,
    bytesTotal: 2048,
    targetPath: '/fixture/Singles/下载格式回归歌曲.mp3',
  }
  await expect(row).toContainText('文件 MP3')
  expect(await original!.evaluate((node) => node.isConnected)).toBe(true)
  const afterRow = await row.boundingBox()
  const afterCancel = await cancel.boundingBox()
  expect(Math.abs(afterRow!.height - beforeRow!.height)).toBeLessThanOrEqual(1)
  expect(Math.abs(afterCancel!.x - beforeCancel!.x)).toBeLessThanOrEqual(1)
  expect(Math.abs(afterCancel!.y - beforeCancel!.y)).toBeLessThanOrEqual(1)
  current = { ...current, state: 'writing_metadata', bytesDone: 2048, speed: 0 }
  await expect(row).toContainText('正在写入附加信息')
  const writingCancel = await cancel.boundingBox()
  expect(Math.abs(writingCancel!.x - beforeCancel!.x)).toBeLessThanOrEqual(1)
  expect(Math.abs(writingCancel!.y - beforeCancel!.y)).toBeLessThanOrEqual(1)
  await expect(page.getByRole('tab', { name: /^进行中/ })).toContainText('1')
  expect(await original!.evaluate((node) => node.isConnected)).toBe(true)
  await expect(row).toContainText('文件 MP3')
  current = { ...current, state: 'completed', warning: '歌词获取失败，已保留音频' }
  await expect(page.getByRole('tab', { name: /^已完成/ })).toContainText('1')
  await page.getByRole('tab', { name: /^已完成/ }).click()
  await expect(row).toContainText('请求 无损·FLAC')
  await expect(row).toContainText('文件 MP3')
  await expect(row).toContainText('已完成')
  const completedWarning = row.getByText(current.warning, { exact: true })
  await expect(completedWarning).toHaveCount(1)
  await expect(completedWarning).toBeHidden()
  await row.getByText('下载详情', { exact: true }).click()
  await expect(completedWarning).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  expect(errors).toEqual([])
  await page.screenshot({ path: testInfo.outputPath('download-requested-vs-file.png') })
})

test('MIME纠正后的文件格式真实可见、技术说明按需展开，不把MP3宣称为FLAC', async ({ page }, testInfo) => {
  if (testInfo.project.name === 'mobile') await page.setViewportSize({ width: 320, height: 740 })
  const errors: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  const jobs = ['flac', 'mp3'].map((format) => ({
    id: `mime-v9-${format}`,
    track: {
      id: `tx:mime-v9-${format}`,
      providerId: 'tx',
      title: `内容核验 ${format.toUpperCase()}`,
      artist: '测试歌手',
      album: '测试专辑',
      duration: 180,
      coverUrl: '',
      qualities: ['flac'],
      canDownload: true,
    },
    quality: 'flac',
    state: 'completed',
    bytesDone: 2048,
    bytesTotal: 2048,
    speed: 0,
    targetPath: `/fixture/Singles/内容核验.${format}`,
    createdAt: '2026-09-08T00:00:00Z',
    updatedAt: '2026-09-08T00:00:00Z',
    warning: `来源 MIME 声明与音频内容不一致，已通过结构核验并按 ${format.toUpperCase()} 格式保存；文件格式不代表实测音质（media_mime_corrected）`,
  }))
  await page.route('**/api/v1/downloads', (route) => route.fulfill({ json: jobs }))
  await page.route('**/api/v1/downloads/events', (route) =>
    route.fulfill({
      contentType: 'text/event-stream',
      body: `retry: 60000\nevent: downloads\ndata: ${JSON.stringify(jobs)}\n\n`,
    }),
  )
  await page.goto('/downloads')
  await page.getByRole('tab', { name: /^已完成/ }).click()
  await expect(page.locator('.download-row')).toHaveCount(2)
  for (const [index, format] of ['FLAC', 'MP3'].entries()) {
    const row = page.locator('.download-row').nth(index)
    await expect(row).toContainText('请求 无损·FLAC')
    await expect(row).toContainText(`文件 ${format}`)
    const warning = row.getByText(jobs[index]!.warning, { exact: true })
    await expect(warning).toContainText('media_mime_corrected')
    await expect(warning).toBeHidden()
    await row.getByText('下载详情', { exact: true }).click()
    await expect(warning).toBeVisible()
    await expect(row.locator('.inline-error')).toHaveCount(0)
    await expect(row).toContainText('已完成')
  }
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.reload()
  await page.getByRole('tab', { name: /^已完成/ }).click()
  await expect(page.locator('.download-row').nth(1)).toContainText('文件 MP3')
  for (const [index, job] of jobs.entries()) {
    const warning = page.locator('.download-row').nth(index).getByText(job.warning, { exact: true })
    await expect(warning).toHaveCount(1)
    await expect(warning).toBeHidden()
  }
  expect(errors).toEqual([])
  await page.screenshot({ path: testInfo.outputPath('mime-corrected-formats.png') })
})

test('保存本地音乐开关时其余开关与目录按钮不闪烁，也不重复写入', async ({ page }) => {
  let finish!: () => void
  const response = new Promise<void>((resolve) => (finish = resolve))
  const config = {
    enabled: true,
    root: '/music',
    configured: true,
    preferLocal: true,
    excludeShort: false,
    excludeSmall: false,
    autoComplete: false,
    fnos: false,
  }
  const patches: unknown[] = []
  await page.route('**/api/v1/local-music/settings', async (route) => {
    if (route.request().method() === 'PATCH') {
      const patch = route.request().postDataJSON()
      patches.push(patch)
      await response
      Object.assign(config, patch)
    }
    await route.fulfill({ json: config })
  })
  await page.goto('/settings#local-music-settings')
  const panel = page.locator('#local-music-settings')
  const toggle = panel.getByRole('switch', { name: '排除小音频' })
  const clear = panel.getByRole('button', { name: '取消选择' })
  await expect(clear).toBeEnabled()
  const appearance = () =>
    panel.locator('.switch, .local-music-directory-actions button').evaluateAll((controls) =>
      controls.map((control) => {
        const { x, y, width, height } = control.getBoundingClientRect()
        return { opacity: getComputedStyle(control).opacity, x, y, width, height }
      }),
    )
  const initial = await appearance()
  await expect(panel.getByRole('switch', { name: '优先播放本地歌曲' })).toBeChecked()
  expect(initial).toHaveLength(7)
  try {
    await toggle.click()
    await expect(panel).toHaveAttribute('aria-busy', 'true')
    expect(await appearance()).toEqual(initial)
    await clear.evaluate((button: HTMLButtonElement) => button.click())
    await toggle.evaluate((button: HTMLButtonElement) => button.click())
  } finally {
    finish()
  }
  await expect(toggle).toBeChecked()
  await expect(panel).toHaveAttribute('aria-busy', 'false')
  expect(await appearance()).toEqual(initial)
  expect(patches).toEqual([{ excludeSmall: true }])
  await expect(clear).toBeEnabled()
  await clear.click()
  await expect(clear).toBeDisabled()
  await expect(panel.getByText('未选择目录')).toBeVisible()
})

test('大曲库滚动和搜索保留完整的字母索引、选择与队列定位', async ({ page }) => {
  const count = 2400
  const tracks = Array.from({ length: count }, (_, i) => {
    const title = (i < 1200 ? 'A' : 'Z') + String(i + 1).padStart(4, '0')
    return {
      id: 'local:' + i.toString(16).padStart(64, '0'),
      providerId: 'local',
      title,
      artist: '本地歌手',
      album: '测试专辑',
      duration: 180,
      coverUrl: '',
      qualities: ['flac'],
      fileName: title + '.flac',
      size: 12000000,
      modifiedAt: 1,
    }
  })
  await page.route('**/api/v1/auth/session', async (route) => {
    const response = await route.fetch()
    await route.fulfill({ response, json: { ...(await response.json()), localMusicEnabled: true } })
  })
  await page.route('**/api/v1/local-music?*', async (route) => {
    const cursor = Number(new URL(route.request().url()).searchParams.get('cursor'))
    const end = cursor + 200
    await route.fulfill({
      json: {
        configured: true,
        pending: end < count,
        cursor: String(end),
        scanned: end,
        tracks: tracks.slice(cursor, end),
      },
    })
  })
  const current = tracks[1200]!
  const localPath = '**/api/v1/local-music/' + encodeURIComponent(current.id)
  await page.route(localPath, (route) => route.fulfill({ json: current }))
  await page.route(localPath + '/audio', (route) =>
    route.fulfill({ contentType: 'audio/wav', body: silentWav() }),
  )
  await page.goto('/local-music')
  const list = page.getByRole('list', { name: '本地歌曲列表' })
  await expect(list).toBeVisible({ timeout: 20000 })
  await expect(page.getByRole('button', { name: '刷新', exact: true })).toBeEnabled({ timeout: 20000 })
  await expect(list.locator('li').first()).toHaveAttribute('aria-setsize', String(count))
  expect(await list.locator('li').count()).toBeLessThan(100)
  const backdrop = page.locator('.local-music-header .chrome-backdrop')
  await expect(backdrop).toBeVisible()
  const headerBottom = await backdrop.evaluate((node) => node.getBoundingClientRect().bottom)
  expect((await list.boundingBox())!.y).toBeLessThan(headerBottom)
  expect((await list.locator('li').first().boundingBox())!.y).toBeGreaterThanOrEqual(headerBottom)
  await page.getByRole('button', { name: '跳到 Z 组' }).click()
  await expect(list.getByRole('button', { name: '播放 Z1201' })).toBeInViewport()
  await expect
    .poll(async () => (await list.locator('li[aria-posinset="1201"]').boundingBox())!.y)
    .toBeCloseTo(headerBottom, 0)
  await list.getByRole('button', { name: '播放 Z1201' }).click()
  await expect(list.getByRole('button', { name: '暂停 Z1201' })).toBeVisible()
  await page.getByRole('button', { name: '多选歌曲' }).click()
  await list.getByRole('button', { name: '选择 Z1201' }).click()
  await list.evaluate((element) => {
    element.scrollTop = element.scrollHeight
  })
  await expect(list.getByRole('button', { name: '选择 Z2400' })).toBeInViewport()
  await list.getByRole('button', { name: '选择 Z2400' }).click()
  await expect(page.getByText('已选中 2 项')).toBeVisible()
  await page.getByRole('button', { name: '全选', exact: true }).click()
  await expect(page.getByText('已选中 2400 项')).toBeVisible()
  await page.getByRole('button', { name: '退出多选' }).click()
  await page.getByRole('button', { name: '定位当前播放' }).click()
  await expect(list.locator('li[aria-posinset="1201"][data-current=true]')).toBeInViewport()
  const currentBox = (await list.locator('li[aria-posinset="1201"]').boundingBox())!
  const listBox = (await list.boundingBox())!
  expect(
    Math.abs(currentBox.y + currentBox.height / 2 - (headerBottom + listBox.y + listBox.height) / 2),
  ).toBeLessThan(1)
  const search = page.getByRole('searchbox', { name: '搜索本地歌曲' })
  if (!(await search.isVisible()))
    await page.getByRole('button', { name: '搜索本地歌曲', exact: true }).click()
  await search.fill('Z2400')
  await expect(list.locator('li')).toHaveCount(1)
  await expect(list.getByRole('button', { name: '播放 Z2400' })).toBeInViewport()
  const cancel = page.getByRole('button', { name: '取消搜索', exact: true })
  if (await cancel.isVisible()) await cancel.click()
  else await page.getByRole('button', { name: '清空本地搜索', exact: true }).click()
  const playing = list.locator('li[aria-posinset="1201"][data-current=true]')
  await expect(playing).toBeInViewport()
  const { width, height } = page.viewportSize()!
  await page.setViewportSize({ width: width >= 800 ? 390 : 1440, height })
  await expect(page.locator('.local-music-page')).toHaveAttribute('data-desktop', String(width < 800))
  await expect(playing).toBeInViewport()
  await expect(list.locator('li').first()).toHaveAttribute('aria-setsize', String(count))
})

test('歌单从 100 首自动加载到 300 首，末页可筛选', async ({ page }) => {
  const offsets: number[] = []
  await page.route('https://upload.wikimedia.org/**', (route) =>
    route.fulfill({
      contentType: 'audio/wav',
      body: silentWav(),
      headers: { 'Access-Control-Allow-Origin': '*' },
    }),
  )
  await page.route('**/api/v1/playlists/demo%3Along**', async (route) => {
    const offset = Number(new URL(route.request().url()).searchParams.get('offset'))
    offsets.push(offset)
    await route.fulfill({
      json: {
        id: 'demo:long',
        providerId: 'demo',
        title: '长歌单',
        trackCount: 300,
        coverUrl: '',
        nextOffset: offset < 200 ? offset + 100 : undefined,
        tracks: Array.from({ length: 100 }, (_, i) => ({
          id: offset + i === 299 ? trackId : 'demo:song-' + (offset + i),
          title: '第' + (offset + i + 1) + '首',
          providerId: 'demo',
          artist: '演唱者',
          album: '',
          coverUrl: '',
          duration: 60,
          qualities: [],
          canDownload: false,
        })),
      },
    })
  })
  await page.goto('/playlists/demo:long')
  await expect(page.locator('.detail-hero')).toContainText('300 首歌曲')
  await expect(page.locator('.track-row')).toHaveCount(300)
  expect(offsets).toEqual([0, 100, 200])
  const filter = page.getByRole('searchbox', { name: '筛选歌曲' })
  await filter.fill('第300首')
  await expect(page.locator('.track-row')).toHaveCount(1)
  await expect(page.locator('.track-row')).toContainText('第300首')
  await page.getByRole('button', { name: '播放 第300首', exact: true }).click()
  await expect(page.locator('.mini-player').getByRole('button', { name: '暂停', exact: true })).toBeVisible()
  await page.getByRole('button', { name: '打开全屏播放器' }).click()
  await page.getByRole('button', { name: '播放队列', exact: true }).click()
  await expect(page.locator('.queue-position')).toContainText('300 / 300')
})
