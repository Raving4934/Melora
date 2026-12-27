import { expect, test, type APIRequestContext, type Page } from '@playwright/test'

test.use({ serviceWorkers: 'block' })

const track = {
  id: 'demo:deck-regression',
  providerId: 'demo',
  title: '沉浸布局回归',
  artist: '离线测试',
  album: '暮色',
  duration: 230,
  coverUrl: '/covers/dusk.svg',
  qualities: ['128k', '320k'],
  canDownload: true,
}
const lines = Array.from({ length: 24 }, (_, index) => ({
  time: index * 7,
  text: `第${index + 1}行·让旋律陪你慢慢走`,
}))

// 页面和身份来自实际 Go。固定测试曲目，避免前一个场景的共享快照改写测试起点。
async function scene(
  page: Page,
  request: APIRequestContext,
  project: string,
  playerTheme = 'dark',
  lyrics = lines,
  queue = [track],
) {
  const prefix = project.startsWith('fnos-') ? '/app/melora' : ''
  const response = await request.get(`${prefix}/api/v1/auth/session`)
  expect(response.ok()).toBe(true)
  const { dataIdentity } = await response.json()
  expect(dataIdentity.generation).toMatch(/^[a-f0-9]{32}$/)
  await page.addInitScript(
    ({ identity, track, playerTheme, queue }) => {
      localStorage.setItem('melora:preferences:v1', JSON.stringify({ playerTheme, autoPlay: false }))
      const generation = identity.generation
      localStorage.setItem(
        'melora:client-data-identity:v1',
        JSON.stringify({ version: 1, generation, legacyFallback: false }),
      )
      localStorage.setItem(
        `melora:player-session:v1:queue:data:${generation}`,
        JSON.stringify({ version: 1, track, queue }),
      )
      localStorage.setItem(
        `melora:player-session:v1:playback:data:${generation}`,
        JSON.stringify({
          version: 1,
          trackId: track.id,
          position: 30,
          duration: 230,
          volume: 0.7,
          playbackRate: 1,
          quality: '128k',
          mode: 'list',
        }),
      )
    },
    { identity: dataIdentity, track, playerTheme, queue },
  )
  await page.route('**/api/v1/client-state', (route) =>
    route.request().method() === 'GET'
      ? route.fulfill({
          json: { preferences: { rememberProgress: true } },
        })
      : route.continue(),
  )
  await page.route('**/api/v1/tracks/*/lyrics', (route) => route.fulfill({ json: { lines: lyrics } }))
  await page.goto(`${prefix}/now-playing`)
  await expect(page.locator('.player-deck-meta h1')).toHaveText(track.title)
  await expect(page.locator('.player-lyric-line.current')).toHaveText(lyrics[4]!.text)
}

async function openCompactLyrics(page: Page) {
  const root = page.locator('.player-immersive')
  if (
    (await root.getAttribute('data-wide')) === 'false' &&
    (await root.getAttribute('data-view')) === 'cover'
  )
    await root.getByRole('button', { name: '点击封面显示完整歌词', exact: true }).click()
}

async function touchScreen(page: Page) {
  const session = await page.context().newCDPSession(page)
  return (type: 'touchStart' | 'touchMove' | 'touchEnd' | 'touchCancel', point?: { x: number; y: number }) =>
    session.send('Input.dispatchTouchEvent', { type, touchPoints: point ? [point] : [] })
}

test.describe('播放器触摸翻页', () => {
  test.use({ hasTouch: true })

  test('小屏封面没有厚阴影，拖动中封面与歌词留出间距，反向拖回不误翻页', async ({ page, request }, info) => {
    await page.setViewportSize({ width: 392, height: 760 })
    await scene(page, request, info.project.name, 'light')
    const root = page.locator('.player-immersive')
    const art = root.locator('.player-album-button')
    const lyrics = root.locator('.player-lyrics-panel')
    const touch = await touchScreen(page)
    await expect(art).toHaveCSS('box-shadow', 'none')
    const box = (await art.boundingBox())!
    const x = box.x + box.width * 0.8
    const y = box.y + box.height / 2
    await touch('touchStart', { x, y })
    await touch('touchMove', { x: x - 32, y })
    await touch('touchMove', { x: x - 158, y })
    await expect.poll(async () => box.x - (await art.boundingBox())!.x).toBeGreaterThan(150)
    const moved = (await art.boundingBox())!
    const next = (await lyrics.boundingBox())!
    expect(next.x - moved.x - moved.width).toBeGreaterThanOrEqual(24)
    expect(next.x).toBeLessThan(300)
    await page.screenshot({ path: info.outputPath('compact-swipe.png') })
    await touch('touchMove', { x: x - 6, y })
    await touch('touchEnd')
    await expect(lyrics).toBeHidden()
    await expect(root).toHaveAttribute('data-view', 'cover')
    await expect.poll(async () => (await art.boundingBox())!.x).toBeCloseTo(box.x, 0)
  })

  test('宽屏歌词和信息在右栏连续滑动，保留封面并允许纵向滚动', async ({ page, request }, info) => {
    await page.setViewportSize({ width: 1024, height: 720 })
    await scene(page, request, info.project.name)
    const root = page.locator('.player-immersive')
    const art = root.locator('.player-art-panel')
    const controls = root.locator('.player-deck-controls')
    const lyrics = root.locator('.player-lyrics-panel')
    const details = root.locator('.player-info-scroll')
    const originalCover = await art.boundingBox()
    const originalControls = await controls.boundingBox()
    const start = (await lyrics.boundingBox())!
    const point = { x: start.x + start.width * 0.78, y: start.y + start.height * 0.46 }
    const touch = await touchScreen(page)

    await touch('touchStart', point)
    await touch('touchMove', { ...point, x: point.x - 36 })
    await touch('touchMove', { ...point, x: point.x - 90 })
    await expect.poll(async () => start.x - (await lyrics.boundingBox())!.x).toBeGreaterThan(72)
    await expect(details).toBeVisible()
    expect((await details.boundingBox())!.x).toBeLessThan(start.x + start.width - 30)
    await expect(root).toHaveAttribute('data-view', 'cover')
    await expect(root.getByRole('region', { name: '歌曲信息' })).toHaveCount(0)
    expect(await art.boundingBox()).toEqual(originalCover)
    expect(await controls.boundingBox()).toEqual(originalControls)
    await touch('touchMove', { ...point, x: point.x - start.width * 0.42 })
    await touch('touchEnd')

    await expect(root).toHaveAttribute('data-view', 'info')
    await expect(root.getByRole('region', { name: '音频信息' })).toBeInViewport()
    await expect(lyrics).toBeHidden()
    await root.getByRole('button', { name: '歌词', exact: true }).click()
    await expect(root).toHaveAttribute('data-view', 'cover')
    await expect(details).toBeHidden()
    expect(await art.boundingBox()).toEqual(originalCover)
    expect(await controls.boundingBox()).toEqual(originalControls)

    const scroll = lyrics.locator('.player-lyrics-scroll')
    const scrollTop = await scroll.evaluate((element) => element.scrollTop)
    const list = (await scroll.boundingBox())!
    const origin = { x: list.x + list.width / 2, y: list.y + list.height * 0.65 }
    await touch('touchStart', origin)
    await touch('touchMove', { ...origin, y: origin.y - 36 })
    await touch('touchMove', { ...origin, y: origin.y - 116 })
    await touch('touchEnd')
    await expect.poll(() => scroll.evaluate((element) => element.scrollTop)).toBeGreaterThan(scrollTop + 30)
    await expect(root).toHaveAttribute('data-view', 'cover')
  })

  test('沉浸封面跟手露出舞台歌词，取消归位后可再次滑动切页', async ({ page, request }, info) => {
    await page.setViewportSize({ width: 1024, height: 720 })
    await scene(page, request, info.project.name)
    await page.getByRole('button', { name: '选择封面类型', exact: true }).click()
    await page.getByRole('button', { name: '进入沉浸模式' }).click()
    const root = page.locator('.player-immersive')
    const cover = root.locator('.player-cover-page')
    const stage = root.locator('.lyric-stage')
    const box = (await cover.boundingBox())!
    const point = { x: box.x + box.width * 0.36, y: box.y + box.height / 2 }
    const touch = await touchScreen(page)
    const drag = async () => {
      await touch('touchStart', point)
      await touch('touchMove', { ...point, x: point.x - 30 })
      await touch('touchMove', { ...point, x: point.x - 90 })
    }

    await drag()
    await expect.poll(async () => box.x - (await cover.boundingBox())!.x).toBeGreaterThan(72)
    await expect(stage).toBeVisible()
    const stageX = (await stage.boundingBox())!.x
    expect(stageX).toBeLessThan(box.x + box.width - 40)
    expect(stageX - (await cover.boundingBox())!.x - box.width).toBeGreaterThanOrEqual(24)
    await expect(root.getByRole('region', { name: '舞台歌词' })).toHaveCount(0)
    await touch('touchCancel')
    await expect(root).toHaveAttribute('data-view', 'cover')
    await expect(stage).toBeHidden()
    await expect.poll(async () => (await cover.boundingBox())!.x).toBeCloseTo(box.x, 0)

    await drag()
    await touch('touchMove', { ...point, x: Math.max(24, point.x - 305) })
    await touch('touchEnd')
    await expect(root).toHaveAttribute('data-view', 'lyrics')
    await expect(root.getByRole('region', { name: '舞台歌词' })).toBeInViewport({ ratio: 0.95 })
    await expect(cover).toBeHidden()
  })
})

test('短窗队列跟随当前曲目，翻页从首行开始，取消清空和收起后归还焦点', async ({ page, request }, info) => {
  const queue = Array.from({ length: 200 }, (_, i) =>
    i === 52 ? track : { ...track, id: 'demo:queue-' + i, title: '待播放 ' + i },
  )
  await scene(page, request, info.project.name, 'light', lines, queue)
  const trigger = page.getByRole('button', { name: '播放队列', exact: true })
  await trigger.focus()
  await page.keyboard.press('Enter')
  const panel = page.getByRole('region', { name: '播放队列' })
  const current = panel.locator('.queue-track[aria-current=true]')
  await expect(current).toBeInViewport({ ratio: 0.95 })
  await page.setViewportSize({ width: 300, height: 220 })
  await expect(current).toBeInViewport({ ratio: 0.95 })
  const clear = panel.getByRole('button', { name: '清空待播' })
  await clear.focus()
  await page.keyboard.press('Enter')
  await expect(page.getByRole('button', { name: '取消', exact: true })).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(clear).toBeFocused()
  await page.setViewportSize({ width: 320, height: 260 })
  await page.evaluate(() => {
    document.documentElement.style.fontSize = '20px'
  })
  await expect(current).toBeInViewport({ ratio: 0.95 })
  const next = panel.getByRole('button', { name: '下一页' })
  await expect(next).toBeInViewport({ ratio: 0.95 })
  await next.focus()
  await page.keyboard.press('Enter')
  await expect(panel.getByRole('combobox', { name: '跳转页码' })).toBeFocused()
  await expect(panel.locator('.queue-track').first()).toHaveText(/待播放 100/)
  await expect(panel.locator('.queue-track').first()).toBeInViewport({ ratio: 0.95 })
  await page.keyboard.press('Escape')
  await expect(trigger).toBeFocused()
})

test('双列歌词与信息、窄屏封面滑动、队列和刷新复用一套控制', async ({ page, request }, info) => {
  await scene(page, request, info.project.name)
  const root = page.locator('.player-immersive')
  const desktop = (await root.getAttribute('data-wide')) === 'true'
  await expect(page.locator('.player-lyrics-panel'))[desktop ? 'toBeVisible' : 'toBeHidden']()
  const art = await page.locator('.player-art-panel').boundingBox()
  const controls = page.locator('.player-deck-controls')
  const controlBox = await controls.boundingBox()
  expect(art!.y + art!.height).toBeLessThanOrEqual(controlBox!.y + 1)
  if (desktop) {
    const lyrics = await page.locator('.player-lyrics-panel').boundingBox()
    expect(controlBox!.x + controlBox!.width).toBeLessThan(lyrics!.x)
    expect(lyrics!.height).toBeGreaterThan(500)
  }
  await expect(root.locator('.player-seek')).toHaveCount(1)
  await expect(root.locator('.player-transport.large')).toHaveCount(1)
  await expect(page.locator('.player-bottom-tools .player-seek')).toHaveCount(0)
  const seek = await page.locator('.player-seek').elementHandle()
  const deckTransport = await page.locator('.player-deck-transport').elementHandle()
  if (desktop) {
    await root.getByRole('button', { name: '信息', exact: true }).click()
    await expect(page.getByRole('region', { name: '音频信息', exact: true })).toBeVisible()
    await expect(page.locator('.player-art-panel')).toBeVisible()
    await expect(page.locator('.player-lyrics-panel')).toBeHidden()
    await root.getByRole('button', { name: '歌词', exact: true }).click()
  } else {
    await openCompactLyrics(page)
    await expect(page.locator('.player-art-panel')).toBeHidden()
    await expect(page.locator('.player-lyrics-panel')).toBeVisible()
    await page.keyboard.press('ArrowLeft')
    await expect(root).toHaveAttribute('data-view', 'cover')
    await page.keyboard.press('ArrowLeft')
    await expect(root).toHaveAttribute('data-view', 'info')
    const infoPage = page.locator('.player-info-scroll')
    await expect(infoPage).toBeInViewport({ ratio: 0.95 })
    const infoPanel = await infoPage.boundingBox()
    expect(infoPanel).toBeTruthy()
    const { x, y, width, height } = infoPanel!
    await page.mouse.move(x + width * 0.82, y + height * 0.48)
    await page.mouse.down()
    await page.mouse.move(x + width * 0.18, y + height * 0.48, { steps: 7 })
    await page.mouse.up()
    await expect(root).toHaveAttribute('data-view', 'cover')
  }
  expect(await seek!.evaluate((node) => node === document.querySelector('.player-seek'))).toBe(true)
  expect(
    await deckTransport!.evaluate((node) => node === document.querySelector('.player-deck-transport')),
  ).toBe(true)
  await root.getByRole('button', { name: '播放队列', exact: true }).click()
  await expect(root.getByRole('region', { name: '播放队列', exact: true })).toBeVisible()
  await expect(page).toHaveURL(
    (url) => url.pathname.endsWith('/now-playing') && url.searchParams.get('queue') === '1',
  )
  await root.getByRole('button', { name: '收起播放队列', exact: true }).click()
  await expect(root).toHaveAttribute('data-queue', 'false')
  await page.reload()
  await expect(page.locator('.player-deck-meta h1')).toHaveText(track.title)
  expect(await controls.boundingBox()).toEqual(controlBox)
  await page.getByRole('button', { name: '播放队列', exact: true }).scrollIntoViewIfNeeded()
  await expect(page.getByRole('button', { name: '播放队列', exact: true })).toBeInViewport()
  expect(await root.evaluate((node) => node.scrollWidth - node.clientWidth)).toBe(0)
  await page.screenshot({ path: info.outputPath('new-immersive-deck.png') })
})

test('宽屏收起播放器固定在右上角，标题与左栏对齐且不遮挡标签和队列', async ({ page, request }, info) => {
  test.skip(!info.project.name.endsWith('desktop'), '双栏播放器')
  await scene(page, request, info.project.name, 'light')
  const root = page.locator('.player-immersive')
  const collapse = root.getByRole('button', { name: '收起播放器', exact: true })
  const box = async (selector: string) => (await root.locator(selector).boundingBox())!
  for (const [width, height] of [
    [1137, 867],
    [840, 600],
    [540, 360],
  ] as const) {
    await page.setViewportSize({ width, height })
    const title = await box('.player-track-heading')
    const controls = await box('.player-deck-controls')
    const tabs = await box('.player-page-tabs')
    const button = (await collapse.boundingBox())!
    expect(title.x).toBeCloseTo(controls.x, 0)
    expect(title.width).toBeCloseTo(controls.width, 0)
    expect(button.x + button.width).toBeCloseTo(tabs.x + tabs.width, 0)
    expect(button.width).toBeGreaterThanOrEqual(44)
    expect(button.height).toBeGreaterThanOrEqual(44)
    const lyrics = await box('.tab-lyrics')
    const details = await box('.tab-info')
    expect(lyrics.x + details.x + details.width).toBeCloseTo(2 * tabs.x + tabs.width, 0)
    expect(details.x + details.width).toBeLessThanOrEqual(button.x)
    if (width === 1137) await page.screenshot({ path: info.outputPath('player-wide-light.png') })
    await root.getByRole('button', { name: '信息', exact: true }).click()
    expect(await collapse.boundingBox()).toEqual(button)
    await root.getByRole('button', { name: '播放队列', exact: true }).click()
    const queue = root.getByRole('region', { name: '播放队列' })
    await expect(queue).toBeVisible()
    await collapse.click({ trial: true })
    expect(await collapse.boundingBox()).toEqual(button)
    const clear = await box('.queue-clear')
    expect(clear.y >= button.y + button.height || clear.x + clear.width <= button.x).toBe(true)
    await queue.getByRole('button', { name: '收起播放队列' }).click()
    await root.getByRole('button', { name: '歌词', exact: true }).click()
  }
  await collapse.focus()
  await page.keyboard.press('Enter')
  await expect(root).toBeHidden()
})

test('舞台换句时侧翼不跳位，预告换行或消失不挤动主句', async ({ page, request }, info) => {
  const lyrics = [
    ...lines.slice(0, 5),
    { time: 35, text: '长句换行也不挤动主句'.repeat(7) },
    { time: 39, text: '短句' },
    { time: 43, text: '最后一句' },
    { time: 47, text: '音乐统筹 Production Coordination：甲' },
    { time: 47.5, text: '营销策划 Marketing Promotion：乙' },
    { time: 48, text: 'OP：测试发行' },
    { time: 49, text: '【未经著作权人许可不得翻唱】' },
  ]
  await page.setViewportSize({ width: 1024, height: 720 })
  await scene(
    page,
    request,
    info.project.name,
    info.project.name.startsWith('fnos-') ? 'light' : 'dark',
    lyrics,
  )
  await page.getByRole('button', { name: '选择封面类型', exact: true }).click()
  await page.getByRole('button', { name: '进入沉浸模式' }).click()
  await page.keyboard.press('ArrowRight')
  const stage = page.getByRole('region', { name: '舞台歌词' })
  const current = stage.locator('.stage-current')
  const next = stage.locator('.stage-next')
  await expect(current).toHaveText(lines[4].text)
  await expect(stage.locator('.stage-echo-left .stage-wing:first-child > span')).toHaveText(lyrics[3].text)
  await expect(stage.locator('.stage-echo-right .stage-wing:first-child > span')).toHaveText(lyrics[5].text)
  await expect(stage.locator('.stage-echo-right .stage-wing:first-child > small')).toHaveText(lyrics[6].text)
  const clock = stage.locator('.player-time')
  await expect(clock).toHaveCSS('opacity', '0.5')
  const top = (await current.boundingBox())!.y
  await next.click()
  await expect(current).toHaveText(lyrics[5].text)
  await expect(stage.locator('.stage-echo-right .stage-wing:last-child')).toBeHidden()
  const controls = page.locator('.immersion-capsule')
  await expect(controls).toHaveCSS('opacity', '1')
  await expect(clock).toHaveCSS('opacity', '0')
  await expect(controls).toHaveCSS('backdrop-filter', /blur\(/)
  await expect(controls).toHaveCSS('filter', 'none')
  await controls.screenshot({ path: info.outputPath('immersive-controls.png') })
  const color = await page
    .locator('.ambient-canvas')
    .evaluate((el) => el.style.getPropertyValue('--ambient-primary'))
  await expect(controls).toHaveCSS('--player-tint', color)
  await next.click()
  await expect(current).toHaveText('短句')
  const positions = await stage.evaluate((el) => {
    const verse = el.querySelector('.stage-verse')!
    const echo = el.querySelectorAll('.stage-echo')[1]
    const sample = () => {
      const { x, y } = echo.getBoundingClientRect()
      return { x, y, opacity: Number(getComputedStyle(verse).opacity) }
    }
    const animations = verse.getAnimations()
    for (const animation of animations) animation.currentTime = 0
    const start = sample()
    for (const animation of animations) animation.finish()
    return [start, sample()]
  })
  expect(positions[0].opacity).toBeGreaterThanOrEqual(0.75)
  expect(positions[0].x).toBeCloseTo(positions[1].x)
  expect(positions[0].y).toBeCloseTo(positions[1].y)
  expect((await current.boundingBox())!.y).toBeCloseTo(top)
  await next.click()
  await expect(current).toHaveText('最后一句')
  await expect(next).toHaveCount(0)
  await expect(stage).not.toContainText('OP')
  expect((await current.boundingBox())!.y).toBeCloseTo(top)
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await expect(stage.locator('.stage-echo-left .stage-wing:first-child')).toHaveCSS(
    'transition-property',
    'none',
  )
  await expect(clock).toHaveCSS('opacity', '0.5')
  await page.emulateMedia({ forcedColors: 'active' })
  await expect(stage.locator('.stage-echo-left')).toBeHidden()
  await expect(controls).toHaveCSS('backdrop-filter', 'none')
  await expect(controls).toHaveCSS('background-image', 'none')
})

test('小屏底栏长歌词与时间同排，宽屏只显示居中的进度时间', async ({ page, request }, info) => {
  const prefix = info.project.name.startsWith('fnos-') ? '/app/melora' : ''
  await scene(page, request, info.project.name)
  await page.goto(prefix + '/settings#playback-settings')
  const mini = page.locator('.mini-player')
  const lyric = mini.locator('.player-mini-lyric')
  const time = mini.locator('.player-time')
  await expect(lyric).toHaveText(lines[4]!.text)
  for (const width of [320, 390, 419, 420, 800]) {
    await page.setViewportSize({ width, height: 810 })
    if (width >= 800) {
      await expect(time).toBeHidden()
      await expect(mini.locator('.mini-clock:visible')).toHaveText(['00:30', '03:50'])
      continue
    }
    await expect(mini.locator('.player-mini-progress')).toHaveCount(0)
    await expect(time).toBeVisible()
    await expect(time).toHaveAccessibleName('播放时间 00:30 / 03:50')
    const clock = (await time.boundingBox())!
    const text = (await lyric.boundingBox())!
    expect(text.width).toBeGreaterThan(50)
    expect(text.x + text.width).toBeLessThan(clock.x)
    expect(Math.abs(text.y - clock.y)).toBeLessThan(3)
    expect(clock.x + clock.width).toBeLessThanOrEqual((await mini.locator('.main-play').boundingBox())!.x)
    if (width === 390) await mini.screenshot({ path: info.outputPath('mini-clock.png'), scale: 'css' })
  }
})

test('模拟逐字歌词从播放设置即时应用到底栏和全屏，逐行模式可关闭高亮', async ({ page, request }, info) => {
  const prefix = info.project.name.startsWith('fnos-') ? '/app/melora' : ''
  await scene(page, request, info.project.name)
  await page.goto(`${prefix}/settings#playback-settings`)
  const toggle = page.getByRole('switch', { name: '模拟逐字歌词' })
  const mini = page.locator('.player-mini-lyric')
  await expect(mini).toHaveText(lines[4]!.text)
  await expect(toggle).not.toBeChecked()
  await toggle.click()
  await expect(toggle).toBeChecked()
  await expect(mini.locator('.timed-lyric-word').first()).toBeVisible()
  await page.getByRole('button', { name: '打开全屏播放器' }).click()
  await openCompactLyrics(page)
  const current = page.locator('.player-lyric-line.current')
  await expect(current).toHaveAccessibleName(lines[4]!.text)
  const words = current.locator('.timed-lyric-word')
  await expect(words.first()).toHaveCSS('--timed-lyric-fill', '100%')
  await expect(words.last()).toHaveCSS('--timed-lyric-fill', '0%')
  await page.getByRole('button', { name: '展开歌词设置' }).click()
  const lift = page.getByRole('button', { name: '逐字微浮起' })
  await expect(lift).toBeDisabled()
  await expect(lift).toHaveAttribute('aria-pressed', 'false')
  const control = page.getByRole('button', { name: '逐字歌词', exact: true })
  await control.click()
  await expect(words).toHaveCount(0)
  await expect(current).toHaveText(lines[4]!.text)
  await control.click()
  await expect(words.first()).toBeVisible()
})

test('主动滚动歌词后自动恢复跟随，点击定位时播放控制保持稳定', async ({ page, request }, info) => {
  await scene(page, request, info.project.name)
  await openCompactLyrics(page)
  const scroller = page.locator('.player-lyrics-scroll')
  const controls = await page.locator('.player-deck-controls').boundingBox()
  await scroller.focus()
  await expect(scroller).toHaveAttribute('data-following', 'true')
  const aligned = await scroller.evaluate((node) => node.scrollTop)
  await page.keyboard.press('PageDown')
  await expect(scroller).toHaveAttribute('data-following', 'false')
  expect(await scroller.evaluate((node) => node.scrollTop)).toBeGreaterThan(aligned)
  await expect(scroller).toHaveAttribute('data-following', 'true')
  await expect.poll(() => scroller.evaluate((node) => node.scrollTop)).toBeCloseTo(aligned, 0)
  await scroller.getByRole('button', { name: lines[5]!.text, exact: true }).click()
  await expect(page.locator('.player-lyric-line.current')).toHaveText(lines[5]!.text)
  expect(await page.locator('.player-deck-controls').boundingBox()).toEqual(controls)
  await expect
    .poll(async () =>
      scroller.evaluate((node) => {
        const outer = node.getBoundingClientRect(),
          current = node.querySelector('.current')!.getBoundingClientRect()
        return Math.abs(current.y + current.height / 2 - outer.y - outer.height / 2)
      }),
    )
    .toBeLessThan(3)
})

test('浅色播放页的三层封面色缓慢移动，暂停时保持位置', async ({ page, request }, info) => {
  await scene(page, request, info.project.name, 'light')
  const canvas = page.locator('.ambient-canvas')
  await expect(canvas).toHaveCSS('opacity', '1')
  const shade = await canvas
    .locator('.ambient-palette-layer')
    .first()
    .evaluate((layer) => getComputedStyle(layer, '::after').backgroundImage)
  expect(shade).toContain('rgba(250, 251, 254, 0.58)')
  const washes = canvas.locator('.ambient-palette-layer').first().locator('.ambient-canvas__wash')
  await expect(washes).toHaveCount(3)
  // 在暂停的时间轴上采样，避免把测试结果绑在渲染帧率或计时器精度上。
  const travel = await washes.evaluateAll((nodes) =>
    nodes.map((node) => {
      const [animation] = node.getAnimations()
      const timing = animation.effect!.getTiming()
      const width = node.clientWidth
      const height = node.clientHeight
      const sample = (fraction: number) => {
        animation.currentTime = timing.delay! + Number(timing.duration) * fraction
        return new DOMMatrix(getComputedStyle(node).transform)
      }
      const start = sample(0)
      const end = sample(1)
      return {
        state: animation.playState,
        distance: Math.hypot((end.e - start.e) / width, (end.f - start.f) / height),
      }
    }),
  )
  for (const { state, distance } of travel) {
    expect(state).toBe('paused')
    expect(distance).toBeGreaterThan(0.25)
    expect(distance).toBeLessThan(0.45)
  }
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await expect(washes.first()).toHaveCSS('transform', 'none')
})

test('静止会话和减少动态效果模式不持续动画；背景已提色且控制栏尺寸稳定', async ({ page, request }, info) => {
  await scene(page, request, info.project.name)
  const canvas = page.locator('.ambient-canvas')
  await expect(canvas).toHaveAttribute('data-motion', 'paused')
  await expect
    .poll(() => canvas.evaluate((node) => (node as HTMLElement).style.getPropertyValue('--ambient-primary')))
    .not.toBe('rgb(110 79 86)')
  const controls = await page.locator('.player-deck-controls').boundingBox()
  await page.emulateMedia({ reducedMotion: 'reduce' })
  await expect(page.locator('.ambient-canvas__wash').first()).toHaveCSS('animation-name', 'none')
  expect(await page.locator('.player-deck-controls').boundingBox()).toEqual(controls)
})

test('异常歌词响应只降级歌词区，混合null保留有效行且播放控制可用', async ({ page, request }, info) => {
  await scene(page, request, info.project.name)
  let payload: unknown = { lines: [null, {}, { time: 0, text: '<b>有效歌词</b>' }] }
  await page.route('**/api/v1/tracks/*/lyrics', (route) => route.fulfill({ json: payload }))
  await page.reload()
  await expect(page.locator('.player-deck-meta h1')).toHaveText(track.title)
  await openCompactLyrics(page)
  await expect(page.locator('.player-lyric-line')).toHaveText('<b>有效歌词</b>')
  await expect(page.locator('.player-lyric-line b')).toHaveCount(0)
  await expect(page.locator('.player-transport.large')).toHaveCount(1)
  await expect(page.getByRole('button', { name: '播放', exact: true })).toBeEnabled()
  payload = { lines: { unexpected: 'shape' } }
  await page.reload()
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(track.title)
  await openCompactLyrics(page)
  await expect(page.locator('.player-lyrics-panel h2')).toHaveText('暂无歌词')
  await expect(page.locator('.player-transport.large')).toHaveCount(1)
  await expect(page.locator('.player-seek')).toHaveCount(1)
})

test('窄屏错误提示不挤走底部工具，音频抽屉沿用主题且不移动播放控制', async ({ page, request }, info) => {
  await page.setViewportSize({ width: 406, height: 776 })
  await scene(page, request, info.project.name)
  await page.route('**/api/v1/tracks/*/play-info?*', (route) =>
    route.fulfill({
      status: 502,
      headers: {
        'X-Melora-Resolve-Stage': 'resolve',
        'X-Melora-Resolve-Attempts': '3',
        'X-Melora-Auto-Switch': 'true',
      },
      json: {
        error: { code: 'media_unavailable', message: '未能确认该 HTTP 媒体有可用的 HTTPS 地址，请切换音源' },
      },
    }),
  )
  const root = page.locator('.player-immersive')
  const play = root.locator('.player-transport.large').getByRole('button', { name: '播放', exact: true })
  await play.click()
  await expect(page.locator('.player-feedback[role="alert"]')).toContainText('HTTPS')
  const controls = await page.locator('.player-deck-controls').boundingBox()
  const dock = await page.locator('.player-immersive-footer').boundingBox()
  expect(dock!.y + dock!.height).toBeLessThanOrEqual(776)
  expect(await root.evaluate((node) => node.scrollTop)).toBe(0)
  await expect(page.getByRole('button', { name: '播放队列', exact: true })).toBeInViewport()
  await page.getByRole('button', { name: '音频选项', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '音频选项', exact: true })
  await expect(dialog).toHaveAttribute('data-sheet', '')
  await expect(dialog).toHaveCSS('color-scheme', 'dark')
  await expect(dialog).toHaveCSS('backdrop-filter', 'none')
  const rate = dialog.getByRole('combobox', { name: '播放速度', exact: true })
  await rate.click()
  await dialog.getByRole('option', { name: '1.5×', exact: true }).click()
  await expect(rate).toHaveText('1.5×')
  const quality = dialog.getByRole('combobox', { name: '播放音质', exact: true })
  await quality.click()
  await expect(dialog.getByRole('option', { name: /320 kbps/ })).toBeVisible()
  await quality.press('Escape')
  await expect(dialog.getByRole('slider', { name: '音量', exact: true })).toBeInViewport()
  await page.screenshot({ path: info.outputPath('compact-player-settings.png') })
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  expect(await page.locator('.player-deck-controls').boundingBox()).toEqual(controls)
  await page.screenshot({ path: info.outputPath('mobile-player-first-viewport.png') })
})

test('移动搜索栏焦点和短视口稳定，清除与提交保留平台和类型筛选', async ({ page }, info) => {
  const prefix = info.project.name.startsWith('fnos-') ? '/app/melora' : ''
  await page.setViewportSize({ width: 406, height: 776 })
  await page.route('**/api/v1/search?*', (route) =>
    route.fulfill({ json: { tracks: [], playlists: [], albums: [], artists: [], total: 0 } }),
  )
  await page.goto(`${prefix}/search?q=旧关键词&type=album&source=kw&page=3`)
  const search = page.getByRole('search', { name: '全局搜索', exact: true })
  const input = search.getByRole('textbox', { name: '搜索关键词', exact: true })
  await search.waitFor()
  await page.keyboard.press('Control+k')
  await expect(input).toBeFocused()
  await expect(input).toHaveAttribute('enterkeyhint', 'search')
  expect((await search.boundingBox())!.width).toBeGreaterThan(350)
  expect((await input.boundingBox())!.width).toBeGreaterThan(180)
  const before = await input.boundingBox()
  await search.getByRole('button', { name: '清除关键词', exact: true }).click()
  await expect(input).toBeFocused()
  expect(await input.boundingBox()).toEqual(before)
  await input.fill('新关键词')
  await page.setViewportSize({ width: 406, height: 426 })
  await expect(input).toBeFocused()
  expect(await input.boundingBox()).toEqual(before)
  await expect(search.getByRole('button', { name: '开始搜索', exact: true })).toBeInViewport()
  await page.screenshot({ path: info.outputPath('mobile-search-keyboard-viewport.png') })
  await input.press('Enter')
  await expect(input).toBeFocused()
  await expect(page).toHaveURL(
    (url) =>
      url.searchParams.get('q') === '新关键词' &&
      url.searchParams.get('source') === 'kw' &&
      url.searchParams.get('type') === 'album' &&
      !url.searchParams.has('page'),
  )
  await expect(page.getByRole('button', { name: '专辑', exact: true })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
})

test('冷封面进页不运行颜色重绘或大模糊，减少动态效果即时收敛，热进入首帧直接复用色板', async ({
  page,
  request,
}, info) => {
  await page.setViewportSize({ width: 406, height: 776 })
  let releaseCover!: () => void
  const coverReady = new Promise<void>((resolve) => {
    releaseCover = resolve
  })
  await page.route('**/covers/dusk.svg', async (route) => {
    await coverReady
    const response = await route.fetch()
    await route.fulfill({ response })
  })
  try {
    await scene(page, request, info.project.name)
    const canvas = page.locator('.ambient-canvas')
    await expect(canvas).toHaveAttribute('data-color-state', 'settled')
    await expect(canvas.locator('.ambient-palette-layer')).toHaveCount(2)
    expect(
      await canvas
        .locator('.ambient-canvas__wash')
        .evaluateAll((nodes) => nodes.map((node) => getComputedStyle(node).filter)),
    ).toEqual(Array(6).fill('none'))
    const controls = await page.locator('.player-deck-controls').boundingBox()
    releaseCover()
    await expect(canvas).toHaveAttribute('data-color-state', 'fading')
    await expect(canvas.locator("[data-role='outgoing']")).toHaveCSS('opacity', '1')
    await expect(canvas.locator("[data-role='outgoing']")).not.toHaveCSS(
      'background-color',
      'rgba(0, 0, 0, 0)',
    )
    expect(
      await canvas.evaluate((node) =>
        node
          .getAnimations({ subtree: true })
          .some(
            (animation) =>
              'transitionProperty' in animation && animation.transitionProperty === 'background-color',
          ),
      ),
    ).toBe(false)
    // 系统偏好在淡入过程中改变，不等待fallback计时，更不留下半透明背景。
    await page.emulateMedia({ reducedMotion: 'reduce' })
    await expect(canvas).toHaveAttribute('data-color-state', 'settled')
    await expect(canvas.locator("[data-role='current']")).toHaveCSS('opacity', '1')
    await expect(canvas.locator("[data-role='incoming']")).toHaveCount(0)
    expect(await canvas.evaluate((node) => node.getAnimations({ subtree: true }).length)).toBe(0)
    const base = await canvas.evaluate((node) => node.style.getPropertyValue('--ambient-base'))
    expect(await page.locator('.player-deck-controls').boundingBox()).toEqual(controls)
    await page.emulateMedia({ reducedMotion: 'no-preference' })
    await page.getByRole('button', { name: '收起播放器', exact: true }).click()
    await expect(page.getByRole('button', { name: '打开全屏播放器', exact: true })).toBeVisible()
    await page.evaluate(() => {
      const result = { first: '', observed: false }
      ;(window as unknown as { ambientEntry: typeof result }).ambientEntry = result
      const observer = new MutationObserver(() => {
        const root = document.querySelector<HTMLElement>('.ambient-canvas')
        if (!root) return
        result.first = root.style.getPropertyValue('--ambient-base')
        result.observed = true
        observer.disconnect()
      })
      observer.observe(document.getElementById('root')!, { childList: true, subtree: true })
    })
    await page.getByRole('button', { name: '打开全屏播放器', exact: true }).click()
    await expect(canvas).toHaveAttribute('data-color-state', 'settled')
    expect(
      await page.evaluate(
        () => (window as unknown as { ambientEntry: { first: string; observed: boolean } }).ambientEntry,
      ),
    ).toEqual({ first: base, observed: true })
    expect(await page.locator('.player-deck-controls').boundingBox()).toEqual(controls)
    expect(await page.locator('.player-immersive').evaluate((node) => node.scrollTop)).toBe(0)
  } finally {
    releaseCover()
  }
})

test.describe('移动端系统栏', () => {
  test.use({ userAgent: 'Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Mobile FNAppVer/1.36.0' })
  test('手机播放和沉浸歌词的顶部跟随封面取色，底部保留原有留白', async ({ page, request }, info) => {
    test.skip(!info.project.name.endsWith('mobile'), '移动设备')
    await page.setViewportSize({ width: 393, height: 800 })
    await page.emulateMedia({ colorScheme: 'light', reducedMotion: 'reduce' })
    await scene(page, request, info.project.name)
    if (info.project.name === 'fnos-mobile')
      await expect(page.locator('html')).toHaveAttribute('data-fnos-mobile', 'custom')
    await page.evaluate(() => {
      const root = document.documentElement.style
      root.setProperty('--safe-area-top', '26px')
      root.setProperty('--safe-area-bottom', '34px')
    })
    const theme = page.locator('meta[name="theme-color"]')
    const canvas = page.locator('.ambient-canvas')
    const player = page.locator('.player-immersive')
    const checkTop = async (mode: 'light' | 'dark') => {
      await expect
        .poll(() =>
          canvas.evaluate((el, mode) => {
            const layer = el.querySelector('[data-role="current"]')
            if (!layer) return false
            const edge = getComputedStyle(layer, '::after')
            const top = el.style.getPropertyValue('--ambient-' + mode + '-top')
            return (
              top === document.querySelector<HTMLMetaElement>('meta[name="theme-color"]')?.content &&
              top === edge.getPropertyValue('--edge-top').trim() &&
              edge.backgroundImage.includes('108px')
            )
          }, mode),
        )
        .toBe(true)
      const rect = (await canvas.boundingBox())!
      expect(rect.y).toBeLessThanOrEqual(0)
      expect(rect.y + rect.height).toBeGreaterThanOrEqual(800)
    }
    await expect(theme).not.toHaveAttribute('content', '#171a1e')
    await checkTop('dark')
    await page.screenshot({ path: info.outputPath('player-dark.png'), scale: 'css' })
    await player.locator('.player-album-button').first().click({ button: 'right' })
    const dialog = page.getByRole('dialog', { name: '封面类型' })
    await expect(dialog).toHaveCSS('padding-bottom', '34px')
    await dialog.locator('label').filter({ hasText: '浅色' }).click()
    await checkTop('light')
    await dialog.getByRole('button', { name: '进入沉浸模式' }).click()
    await page.keyboard.press('ArrowRight')
    await expect(player).toHaveAttribute('data-immersed', 'true')
    await checkTop('light')
    await page.screenshot({ path: info.outputPath('lyrics-light.png'), scale: 'css' })
    await page.keyboard.press('Escape')
    await player.getByRole('button', { name: '收起播放器' }).click()
    await expect(theme).toHaveAttribute('content', '#f4f5f7')
    await expect(page.locator('.mini-player')).toHaveCSS('padding-bottom', '34px')
  })
})
