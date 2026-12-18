import { expect, test, type Page } from '@playwright/test'
import type { Settings } from '../src/lib/types'
import { jsonOK, mutationHeaders } from './settings-v5-e2e.helpers'

const firstTitle = 'Maple Leaf Rag · 1906 年录音'
const secondTitle = 'The Entertainer · 2007 年键盘演奏'
const prefixFor = (project: string) => (project.startsWith('fnos-') ? '/app/melora' : '')
const newPlaylist = (page: Page) =>
  page.locator('.list-toolbar').getByRole('button', { name: '新建歌单', exact: true })

async function clickSongAction(page: Page, title: string, action: string) {
  const target = page.getByRole('button', { name: action, exact: true })
  if (!(await target.isVisible()))
    await page.getByRole('button', { name: `更多操作 ${title}`, exact: true }).click()
  await target.click()
}

async function openFirstChart(page: Page, prefix: string) {
  await expect(page.getByRole('heading', { name: '排行榜', exact: true })).toBeVisible()
  await expect(page.locator('.board-peak .board-song[type=button]').first()).toBeVisible()
  const card = page.locator('.board-peak-head a').first()
  await expect(card).toBeVisible()
  const href = (await card.getAttribute('href'))!
  expect(href.startsWith(`${prefix}/charts/`)).toBe(true)
  await card.click()
  await expect(page).toHaveURL((url) => url.pathname === href)
  await expect(page.locator('.track-row')).toHaveCount(2)
  await expect(page.getByRole('button', { name: '返回上一页', exact: true })).toHaveCount(0)
}

test.beforeEach(async ({ request, baseURL }, testInfo) => {
  const prefix = prefixFor(testInfo.project.name)
  const headers = await mutationHeaders(request, prefix, baseURL)
  const demo = await request.patch(`${prefix}/api/v1/providers/demo`, {
    headers,
    data: { enabled: true },
  })
  expect(demo.ok()).toBe(true)
  expect(await demo.json()).toMatchObject({ id: 'demo', enabled: true, isDemo: true })
  const playlists = await request.get(`${prefix}/api/v1/library/playlists`)
  expect(playlists.ok()).toBe(true)
  for (const playlist of (await playlists.json()) as { id: string; title: string }[]) {
    if (playlist.title.startsWith('回归 ·')) {
      const removed = await request.delete(
        `${prefix}/api/v1/library/playlists/${encodeURIComponent(playlist.id)}`,
        { headers },
      )
      expect(removed.ok()).toBe(true)
    }
  }
})

test('自建歌单创建、添加去重、排序、编辑、刷新持久化与删除', async ({ page, request }, testInfo) => {
  const prefix = prefixFor(testInfo.project.name)
  const title = '回归 · 旅途歌单'
  const errors: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  await page.goto(`${prefix}/library?tab=created`)
  // 空态和页头都提供创建入口，限定页头而不是依赖按钮出现顺序。
  await newPlaylist(page).click()
  const create = page.getByRole('dialog', { name: '新建歌单', exact: true })
  await create.getByLabel('歌单名称', { exact: true }).fill(title)
  await create.getByLabel('歌单简介', { exact: false }).fill('给每一段旅程留一首歌。')
  await create.getByRole('button', { name: '创建歌单', exact: true }).click()
  await expect(page.getByRole('heading', { name: title, exact: true })).toBeVisible()
  const detailURL = page.url()
  const id = decodeURIComponent(new URL(detailURL).pathname.split('/').at(-1)!)
  await expect(page.getByRole('heading', { name: '歌单暂无歌曲', exact: true })).toBeVisible()
  const cover = page.locator('.user-playlist-heading > .cover img')
  await expect(cover).toHaveAttribute('src', `${prefix}/covers/placeholder.svg`)
  await expect(cover).toHaveJSProperty('complete', true)
  expect(await cover.evaluate((image) => (image as HTMLImageElement).naturalWidth)).toBeGreaterThan(0)
  await page.goto(`${prefix}/`)
  await openFirstChart(page, prefix)
  // 重复添加第一首，不制造重复项。
  for (const trackTitle of [firstTitle, firstTitle, secondTitle]) {
    await clickSongAction(page, trackTitle, `将 ${trackTitle} 添加到歌单`)
    const picker = page.getByRole('dialog', { name: '添加到自建歌单' })
    await picker.getByRole('button', { name: `加入歌单 ${title}`, exact: true }).click()
    await expect(picker).toHaveCount(0)
  }
  await page.goto(detailURL)
  await expect(page.locator('.track-row')).toHaveCount(2)
  await page.reload()
  await expect(page.locator('.track-row').first()).toContainText(firstTitle)
  await page.getByRole('button', { name: '管理歌曲', exact: true }).click()
  await page.getByRole('button', { name: `下移 ${firstTitle}`, exact: true }).click()
  await expect(page.locator('.track-row').first()).toContainText(secondTitle)
  await page.getByRole('button', { name: '编辑歌单', exact: true }).click()
  const editor = page.getByRole('dialog', { name: '编辑歌单', exact: true })
  await editor.getByLabel('歌单名称', { exact: true }).fill(`${title} · 已编辑`)
  await editor.getByRole('button', { name: '保存修改' }).click()
  await expect(page.getByRole('heading', { name: `${title} · 已编辑`, exact: true })).toBeVisible()
  await page.reload()
  await expect(page.locator('.track-row').first()).toContainText(secondTitle)
  await expect(page.getByText('给每一段旅程留一首歌。', { exact: true })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.screenshot({ path: testInfo.outputPath('user-playlist.png') })
  // 后台慢刷新保留现有行与播放器高度。
  await page.route(`**${prefix}/api/v1/library/playlists/${encodeURIComponent(id)}`, async (route) => {
    if (route.request().method() === 'GET') await new Promise((resolve) => setTimeout(resolve, 800))
    await route.continue()
  })
  const top = (await page.locator('.track-row').first().boundingBox())!.y
  await page.getByRole('button', { name: '刷新自建歌单' }).click()
  await expect(page.locator('.track-row')).toHaveCount(2)
  expect(Math.abs((await page.locator('.track-row').first().boundingBox())!.y - top)).toBeLessThan(2)
  await expect(page.getByRole('button', { name: '刷新自建歌单' })).toBeEnabled()
  await page.unrouteAll({ behavior: 'wait' })
  await page.getByRole('button', { name: '管理歌曲', exact: true }).click()
  await page.getByRole('button', { name: `从歌单移除 ${firstTitle}`, exact: true }).click()
  await page
    .getByRole('dialog', { name: '从歌单移除这首歌？' })
    .getByRole('button', { name: '确认移除' })
    .click()
  await expect(page.locator('.track-row')).toHaveCount(1)
  await page.getByRole('button', { name: '删除这张歌单' }).click()
  await page.getByRole('dialog', { name: '删除这张歌单？' }).getByRole('button', { name: '确认删除' }).click()
  await expect(page).toHaveURL(/\/library\?tab=created$/)
  await expect(page.getByRole('link', { name: new RegExp(title) })).toHaveCount(0)
  expect((await request.get(`${prefix}/api/v1/library/playlists/${encodeURIComponent(id)}`)).status()).toBe(
    404,
  )
  expect(errors).toEqual([])
})

async function holdPlaylistWrite(page: Page, path: string, method: 'POST' | 'DELETE') {
  let saved = false
  let release!: () => void
  const delayedResponse = new Promise<void>((resolve) => {
    release = resolve
  })
  await page.route(`**${path}`, async (route) => {
    if (route.request().method() !== method) return route.continue()
    const response = await route.fetch()
    saved = response.ok()
    await delayedResponse
    await route.fulfill({ response })
  })
  return { waitForSave: () => expect.poll(() => saved).toBe(true), release }
}

test('创建歌单期间后退到喜欢，迟到的回执保留当前分类', async ({ page }, testInfo) => {
  const prefix = prefixFor(testInfo.project.name)
  const title = '回归 · 延迟创建'
  await page.goto(`${prefix}/library?tab=tracks`)
  const overview = page.getByRole('link', { name: '返回我的列表', exact: true })
  const created = page.getByRole('link', { name: '查看全部自建歌单', exact: true })
  await overview.click()
  await created.click()
  await expect(page).toHaveURL(/library\?tab=created$/)
  await newPlaylist(page).click()
  await page.getByLabel('歌单名称', { exact: true }).fill(title)
  const pending = await holdPlaylistWrite(page, `${prefix}/api/v1/library/playlists`, 'POST')
  try {
    await page.getByRole('button', { name: '创建歌单', exact: true }).click()
    await pending.waitForSave()
    await page.goBack()
    await expect(page).toHaveURL(/library$/)
    await page.goBack()
    await expect(page).toHaveURL(/library\?tab=tracks$/)
  } finally {
    pending.release()
  }
  await expect(page.getByText('新歌单已创建')).toBeVisible()
  await expect(page.getByRole('tab', { name: /^单曲/ })).toHaveAttribute('aria-selected', 'true')
  await overview.click()
  await created.click()
  await expect(page.getByRole('link', { name: new RegExp(title) })).toBeVisible()
})

test('删除歌单的迟到回执保留新打开的详情页', async ({ page, request, baseURL }, testInfo) => {
  const prefix = prefixFor(testInfo.project.name)
  const headers = await mutationHeaders(request, prefix, baseURL)
  const create = async (title: string) =>
    jsonOK<{ id: string; title: string }>(
      await request.post(`${prefix}/api/v1/library/playlists`, { headers, data: { title } }),
    )
  const old = await create('回归 · 待删除歌单')
  const current = await create('回归 · 新打开的歌单')
  const apiPath = `${prefix}/api/v1/library/playlists/${encodeURIComponent(old.id)}`
  const pending = await holdPlaylistWrite(page, apiPath, 'DELETE')
  await page.goto(`${prefix}/library?tab=created`)
  await page.getByRole('link', { name: new RegExp(old.title) }).click()
  await page.getByRole('button', { name: '删除这张歌单' }).click()
  try {
    await page.getByRole('button', { name: '确认删除', exact: true }).click()
    await pending.waitForSave()
    await page.goBack()
    await page.getByRole('link', { name: new RegExp(current.title) }).click()
    await expect(page.getByRole('heading', { name: current.title })).toBeVisible()
  } finally {
    pending.release()
  }
  await expect(page.getByText('歌单已删除，收藏和音乐文件均保留')).toBeVisible()
  await expect(page.getByRole('heading', { name: current.title })).toBeVisible()
  expect((await request.get(apiPath)).status()).toBe(404)
})

test('歌曲弹窗新建并添加，创建失败保留输入且提交按钮不跳位', async ({ page }, testInfo) => {
  const prefix = prefixFor(testInfo.project.name)
  await page.goto(`${prefix}/`)
  await openFirstChart(page, prefix)
  await clickSongAction(page, firstTitle, `将 ${firstTitle} 添加到歌单`)
  const picker = page.getByRole('dialog', { name: '添加到自建歌单', exact: true })
  await picker.getByRole('button', { name: '新建一张歌单' }).click()
  const modal = page.getByRole('dialog', { name: '新建歌单', exact: true })
  await modal.getByLabel('歌单名称', { exact: true }).fill('回归 · 从歌曲创建')
  let fail = true
  await page.route(`**${prefix}/api/v1/library/playlists`, async (route) => {
    if (route.request().method() === 'POST' && fail) {
      fail = false
      await new Promise((resolve) => setTimeout(resolve, 800))
      await route.fulfill({
        status: 503,
        contentType: 'application/json',
        body: JSON.stringify({ error: { code: 'test_failure', message: '测试：保存暂不可用' } }),
      })
    } else await route.continue()
  })
  const submit = modal.getByRole('button', { name: '创建并添加', exact: true })
  const before = (await submit.boundingBox())!
  await submit.click()
  await expect(submit).toBeDisabled()
  await page.keyboard.press('Escape')
  await expect(modal).toBeVisible()
  const during = (await submit.boundingBox())!
  expect(during.width).toBeCloseTo(before.width, 0)
  expect(during.height).toBeCloseTo(before.height, 0)
  await expect(modal.getByRole('alert')).toContainText('保存暂不可用')
  await expect(modal.getByLabel('歌单名称', { exact: true })).toHaveValue('回归 · 从歌曲创建')
  await submit.click()
  await expect(modal).toHaveCount(0)
  await page.goto(`${prefix}/library?tab=created`)
  await page.getByRole('link', { name: /回归 · 从歌曲创建/ }).click()
  await expect(page.locator('.track-row')).toHaveCount(1)
})

test('内嵌选项自动保存并跨刷新保持，旧独立文件偏好不被新下载继承', async ({
  page,
  request,
  baseURL,
}, testInfo) => {
  const prefix = prefixFor(testInfo.project.name)
  // 复用隔离 harness 校验及网关 CSRF；写真实旧偏好，任务 POST 则只验证 UI 请求，不下载媒体。
  const headers = await mutationHeaders(request, prefix, baseURL)
  const previous = await jsonOK<Settings>(await request.get(`${prefix}/api/v1/settings`))
  const restore = {
    downloadMode: previous.downloadMode,
    downloadRoot: previous.downloadRoot,
    writeLyrics: previous.writeLyrics,
    writeCover: previous.writeCover,
    embedTags: previous.embedTags ?? true,
    writeMetadata: previous.writeMetadata,
    showDirect: previous.showDirect,
  }
  const storage = await jsonOK<{ authorized: boolean; authorizedRoots: string[] }>(
    await request.get(`${prefix}/api/v1/storage/status`),
  )
  expect(storage.authorized).toBe(true)
  expect(storage.authorizedRoots.length).toBeGreaterThan(0)
  try {
    const seeded = await jsonOK<Settings>(
      await request.patch(`${prefix}/api/v1/settings`, {
        headers,
        data: {
          downloadMode: 'server',
          downloadRoot: storage.authorizedRoots.at(-1)!,
          writeLyrics: true,
          writeCover: true,
          embedTags: false,
          writeMetadata: false,
          showDirect: false,
        },
      }),
    )
    expect(seeded).toMatchObject({ writeLyrics: true, writeCover: true, embedTags: false })
    await page.goto(`${prefix}/settings#download-settings`)
    await expect(page.getByRole('region', { name: '存储空间' })).toHaveCount(0)
    await expect(page.getByRole('switch', { name: '保存歌曲信息 JSON', exact: true })).toHaveCount(0)
    await expect(page.getByRole('button', { name: '保存设置', exact: true })).toHaveCount(0)
    const toggle = page.getByRole('switch', { name: '内嵌元数据（ID3）与封面', exact: true })
    await expect(toggle).toHaveAttribute('aria-checked', 'false')
    for (const enabled of [true, false, true]) {
      for (const label of ['另存歌词文件（LRC）', '另存封面图片']) {
        await expect(page.getByRole('switch', { name: label, exact: true })).toHaveCount(0)
        await expect(page.getByText(label, { exact: true })).toHaveCount(0)
      }
      const saving = page.waitForResponse(
        (response) =>
          new URL(response.url()).pathname === `${prefix}/api/v1/settings` &&
          response.request().method() === 'PATCH',
      )
      await toggle.click()
      const response = await saving
      expect(response.request().postDataJSON()).toEqual({ embedTags: enabled })
      expect(await jsonOK<Settings>(response)).toMatchObject({
        embedTags: enabled,
        writeLyrics: true,
        writeCover: true,
      })
      if (prefix) expect(response.request().headers()['x-melora-csrf']).toBeTruthy()
      await expect(page.locator('#setting-embedTags-feedback')).toHaveText('已保存')
      const current = await jsonOK<Settings>(await request.get(`${prefix}/api/v1/settings`))
      expect(current).toMatchObject({ embedTags: enabled, writeLyrics: true, writeCover: true })
      await page.reload()
      await expect(toggle).toHaveAttribute('aria-checked', String(enabled))
    }
    await expect(page.getByRole('button', { name: '刷新授权', exact: true })).toHaveCount(0)
    await expect(page.getByText('授权步骤', { exact: true })).toHaveCount(0)
    await expect(page.getByRole('button', { name: '仅内嵌，不另存文件', exact: true })).toHaveCount(0)

    let submissions = 0
    await page.route(`**${prefix}/api/v1/downloads`, (route) => {
      if (route.request().method() !== 'POST') return route.continue()
      submissions += 1
      return route.fulfill({ status: 201, json: { id: 'fixture-v18-embed-only', state: 'queued' } })
    })
    await page.goto(`${prefix}/`)
    await openFirstChart(page, prefix)
    await clickSongAction(page, firstTitle, `下载 ${firstTitle}`)
    const dialog = page.getByRole('dialog', { name: '下载', exact: true })
    await expect(dialog).toBeVisible()
    await expect(dialog.getByRole('checkbox')).toHaveCount(1)
    await expect(
      dialog.getByRole('checkbox', { name: '内嵌歌曲信息、歌词与封面', exact: true }),
    ).toBeChecked()
    for (const label of ['另存歌词文件（LRC）', '另存封面图片']) {
      await expect(dialog.getByRole('checkbox', { name: label, exact: true })).toHaveCount(0)
      await expect(dialog.getByText(label, { exact: true })).toHaveCount(0)
    }
    const submitted = page.waitForRequest(
      (request) =>
        new URL(request.url()).pathname === `${prefix}/api/v1/downloads` && request.method() === 'POST',
    )
    await dialog.getByRole('button', { name: '确认下载', exact: true }).click()
    const creation = await submitted
    expect(creation.postDataJSON()).toEqual({
      trackId: 'demo:maple-leaf-rag-1906',
      quality: 'standard',
      embedTags: true,
      writeLyrics: false,
      writeCover: false,
    })
    if (prefix) expect(creation.headers()['x-melora-csrf']).toBeTruthy()
    await expect(dialog).not.toBeVisible()
    expect(submissions).toBe(1)
    expect(await jsonOK<Settings>(await request.get(`${prefix}/api/v1/settings`))).toMatchObject({
      embedTags: true,
      writeLyrics: true,
      writeCover: true,
    })
  } finally {
    // 成功或失败都恢复原设置，避免污染后续用例；不删除任何历史附件或音乐。
    await jsonOK(await request.patch(`${prefix}/api/v1/settings`, { headers, data: restore }))
  }
})

test('歌词封面标签的实际结果与警告明确区分，路径弹窗不冒充成功', async ({ page }, testInfo) => {
  // 仅 UI 状态夹具；文件写入由 Go 与实际包下载测试另行验证。
  const prefix = prefixFor(testInfo.project.name)
  const job = {
    id: 'fixture-metadata-ok',
    quality: 'standard',
    state: 'completed',
    bytesDone: 2048,
    bytesTotal: 2048,
    speed: 0,
    targetPath: '/fixture/Singles/music.ogg',
    writeLyrics: true,
    writeCover: true,
    embedTags: true,
    lyricsPath: '/fixture/Singles/music.lrc',
    coverPath: '/fixture/Singles/music.jpg',
    tagsWritten: true,
    createdAt: '2026-09-07T00:00:00Z',
    updatedAt: '2026-09-07T00:00:00Z',
    track: {
      id: 'demo:maple-leaf-rag-1906',
      providerId: 'demo',
      title: firstTitle,
      artist: 'Test artist',
      album: 'Test album',
      duration: 115,
      coverUrl: '/covers/paper.svg',
      qualities: ['standard'],
      canDownload: true,
    },
  }
  const warning = {
    ...job,
    id: 'fixture-metadata-warning',
    track: { ...job.track, title: secondTitle },
    lyricsPath: undefined,
    coverPath: undefined,
    tagsWritten: false,
    warning: '音频已完成；歌词文件已存在，未覆盖，标签写入失败',
  }
  const jobs = [job, warning]
  await page.route(`**${prefix}/api/v1/downloads`, (route) => route.fulfill({ json: jobs }))
  await page.route(`**${prefix}/api/v1/downloads/events`, (route) =>
    route.fulfill({
      contentType: 'text/event-stream',
      body: `event: downloads\ndata: ${JSON.stringify(jobs)}\n\n`,
    }),
  )
  await page.goto(`${prefix}/downloads`)
  await page.getByRole('tab', { name: /^已完成/ }).click()
  await expect(page.locator('.download-row')).toHaveCount(2)
  await expect(page.locator('.download-row').first()).toContainText('已写入标签')
  const warningRow = page.locator('.download-row').nth(1)
  const rowWarning = warningRow.getByText(warning.warning, { exact: true })
  await expect(rowWarning).toHaveCount(1)
  await expect(rowWarning).toBeHidden()
  await warningRow.getByText('下载详情', { exact: true }).click()
  await expect(rowWarning).toBeVisible()
  await expect(warningRow).not.toContainText('已写入标签')
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.getByRole('button', { name: `查看 ${firstTitle} 保存位置`, exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '音乐保存位置' })
  await expect(dialog).toContainText('/fixture/Singles/music.lrc')
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await page.getByRole('button', { name: `查看 ${secondTitle} 保存位置`, exact: true }).click()
  const dialogWarning = dialog.getByText(warning.warning, { exact: true })
  await expect(dialogWarning).toHaveCount(1)
  await expect(dialogWarning).toBeHidden()
  await dialog.getByText('下载详情', { exact: true }).click()
  await expect(dialogWarning).toBeVisible()
  await expect(dialog).not.toContainText('音频内嵌标签已写入')
  await expect(dialog.locator('.path-display')).toHaveCount(1)
  await expect(dialog).not.toContainText('/fixture/Singles/music.lrc')
})

test('未配置 WebDAV 时跨浏览器恢复和取消歌手收藏', async ({ page, browser, request, baseURL }, info) => {
  const prefix = prefixFor(info.project.name)
  const { dataIdentity } = await jsonOK<{ dataIdentity: { generation: string } }>(
    await request.get(prefix + '/api/v1/auth/session'),
  )
  const name = '回归歌手' + info.project.name
  const artist = { kind: 'artist', source: 'all', id: 'kw:artist_123', title: name, trackCount: 19 }
  const library = prefix + '/library?tab=artists'
  const savedKey = 'melora:saved-music:v1:data:' + dataIdentity.generation
  await page.addInitScript(
    ({ savedKey, artist }) => {
      if (!localStorage.getItem(savedKey)) localStorage.setItem(savedKey, JSON.stringify([artist]))
    },
    { savedKey, artist },
  )
  const saved = (client: Page) =>
    client.waitForResponse(
      (response) => response.url().endsWith('/api/v1/dav/records') && response.request().method() === 'POST',
    )
  const uploaded = saved(page)
  await page.goto(library)
  expect((await uploaded).ok()).toBe(true)
  const other = await browser.newPage({ baseURL })
  try {
    await other.goto(library)
    const remove = other.getByRole('button', { name: '取消收藏 ' + name, exact: true })
    await expect(remove).toBeVisible()
    await expect(other.getByText('歌手 · 19 首作品', { exact: true })).toBeVisible()
    const deleted = saved(other)
    await remove.click()
    expect((await deleted).ok()).toBe(true)
    await page.reload()
    await expect(page.getByRole('heading', { name: '暂无收藏歌手' })).toBeVisible()
  } finally {
    await other.close()
  }
})

test('重复打开 590 首本地歌曲只读取缓存分页，首屏和翻页不闪扫描提示', async ({ page }, info) => {
  const prefix = prefixFor(info.project.name)
  const tracks = Array.from({ length: 590 }, (_, i) => ({
    id: 'local:' + i.toString(16).padStart(64, '0'),
    title: '本地歌曲 ' + i,
    fileName: i + '.flac',
    providerId: 'local',
    artist: '本地歌手',
    duration: 180,
    qualities: ['flac'],
  }))
  await page.route('**/api/v1/auth/session', async (route) => {
    const response = await route.fetch()
    await route.fulfill({ response, json: { ...(await response.json()), localMusicEnabled: true } })
  })
  const cursors: string[] = []
  await page.route('**/api/v1/local-music?*', async (route) => {
    const params = new URL(route.request().url()).searchParams
    expect(params.has('refresh')).toBe(false)
    cursors.push(params.get('cursor') ?? '')
    const start = Number(params.get('cursor'))
    const end = start + 200
    await route.fulfill({
      json: {
        configured: true,
        scanning: false,
        scanned: 590,
        pending: end < tracks.length,
        tracks: tracks.slice(start, end),
        cursor: String(end),
      },
    })
  })
  await page.addInitScript(() => {
    new MutationObserver(() => {
      if (document.querySelector('.local-scan-status, .local-list-scanning'))
        document.documentElement.dataset.scanSeen = 'true'
    }).observe(document, { childList: true, subtree: true })
  })
  for (const theme of ['light', 'dark'] as const) {
    await page.emulateMedia({ colorScheme: theme })
    await page.goto(prefix + '/local-music')
    await expect(page.getByRole('list', { name: '本地歌曲列表' })).toBeVisible()
    await expect(page.getByRole('button', { name: '刷新', exact: true })).toBeEnabled()
    await expect(page.locator('html')).not.toHaveAttribute('data-scan-seen', 'true')
  }
  expect(cursors).toEqual(['', '200', '400', '', '200', '400'])
})

test.describe('听书小屏', () => {
  test.use({ userAgent: 'Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Mobile FNAppVer/1.36.0' })
  test('分类抽屉按内容收高，书库标题用足空间，短窗能选末项', async ({ page }, info) => {
    const prefix = prefixFor(info.project.name)
    const tags = ['总榜', 'VIP新书榜', '儿童VIP热播', '男频VIP热播榜', '女频VIP热播榜'].map((name, i) => ({
      id: String(128 + i),
      name,
    }))
    const items = [
      '全部',
      '都市传说',
      '悬疑推理',
      '玄幻奇幻',
      '武侠仙侠',
      '历史军事',
      '穿越架空',
      '古代言情',
      '现代言情',
      '科幻竞技',
      '青春校园',
      '官场商战',
      '文学名著',
      '广播剧',
      '畅销书',
      '影视原声',
      '外国文学',
    ].map((name, i) => ({ id: String(i), name }))
    const empty = { items: [], page: 1, pageSize: 20, total: 0 }
    await page.route('**/api/v1/audiobooks/ranks/20?*', (route) =>
      route.fulfill({ json: { ...empty, tab: { id: '20', name: 'VIP会员榜', tags } } }),
    )
    await page.route('**/api/v1/audiobooks/library/categories', (route) => route.fulfill({ json: { items } }))
    await page.route('**/api/v1/audiobooks/library/sorts?*', (route) =>
      route.fulfill({
        json: {
          items: [
            { id: 'score', name: '综合排序' },
            { id: 'date', name: '最新上架' },
            { id: 'count', name: '按总播放' },
          ],
        },
      }),
    )
    await page.route('**/api/v1/audiobooks/library?*', (route) => route.fulfill({ json: empty }))
    await page.setViewportSize({ width: 393, height: 766 })
    const dialog = page.getByRole('dialog')
    const checkHeight = async () => {
      await expect(dialog).toHaveAttribute('data-sheet', '')
      await expect
        .poll(() =>
          dialog.evaluate((node) => {
            const rect = node.getBoundingClientRect()
            const last = node.querySelectorAll('button[aria-pressed]')
            return Math.round(
              Math.abs(innerHeight - rect.bottom) +
                rect.bottom -
                last[last.length - 1]!.getBoundingClientRect().bottom,
            )
          }),
        )
        .toBeLessThanOrEqual(36)
    }
    await page.goto(prefix + '/audiobooks/ranks/20')
    await page.getByRole('button', { name: '选择VIP会员榜分类' }).click()
    await checkHeight()
    await page.screenshot({ path: info.outputPath('vip.png'), scale: 'css', animations: 'disabled' })
    await dialog.getByRole('button', { name: '关闭' }).click()
    await page.goto(prefix + '/audiobooks/library?classifyId=16')
    const trigger = page.getByRole('button', { name: '选择分类与排序' })
    await expect(trigger).toHaveText('外国文学 · 综合排序')
    await expect
      .poll(() =>
        trigger.evaluate((button) =>
          [button, ...button.querySelectorAll('span')].every(
            (el) => el.clientWidth > 0 && el.scrollWidth <= el.clientWidth + 1,
          ),
        ),
      )
      .toBe(true)
    await page.screenshot({ path: info.outputPath('filter.png'), scale: 'css', animations: 'disabled' })
    await trigger.click()
    await checkHeight()
    await page.screenshot({ path: info.outputPath('categories.png'), scale: 'css', animations: 'disabled' })
    await page.setViewportSize({ width: 300, height: 220 })
    await page.addStyleTag({ content: '.book-sheet :is(button,h2,h3){font-size: 22px !important}' })
    await expect
      .poll(() =>
        dialog.evaluate(
          (node) => node.scrollHeight > node.clientHeight && node.scrollWidth <= node.clientWidth + 1,
        ),
      )
      .toBe(true)
    await dialog.getByRole('button', { name: '外国文学' }).click()
    await expect(dialog).toHaveCount(0)
    await expect(trigger).toBeFocused()
    await page.setViewportSize({ width: 320, height: 640 })
    await page.emulateMedia({ colorScheme: 'dark' })
    const title = page.locator('.book-browser h2')
    expect(await title.evaluate((node) => node.scrollWidth <= node.clientWidth + 1)).toBe(true)
    await page.screenshot({
      path: info.outputPath('filter-narrow.png'),
      scale: 'css',
      animations: 'disabled',
    })
  })
})

test('在线歌单导入、复核更新与大歌单分页在同一窗口完成', async ({ page }, info) => {
  if (info.project.name === 'mobile') await page.emulateMedia({ colorScheme: 'dark' })
  const prefix = prefixFor(info.project.name)
  const source = { source: 'wy', value: 'https://music.163.com/playlist?id=999', id: 'wy:999' }
  const id = 'local:import-example'
  const title = '山间电台'
  const tracks = Array.from({ length: 201 }, (_, i) => ({
    id: 'wy:' + (i + 1),
    providerId: 'wy',
    title: '山间录音 ' + (i + 1),
    artist: '演奏者',
    album: '',
    duration: 182,
    coverUrl: '',
    qualities: [],
    canDownload: false,
  }))
  const changed = [...tracks.slice(1), { ...tracks[0]!, id: 'wy:202', title: '新增曲目' }]
  let saved = 0
  const detail = () => ({
    id,
    title,
    description: '我的说明',
    providerId: 'local',
    trackCount: 201,
    coverUrl: '',
    importSource: source,
    tracks: saved === 2 ? changed : tracks,
    createdAt: '2026-11-12T00:00:00Z',
    updatedAt: '2026-11-12T00:00:00Z',
    lastSyncedAt: '2026-11-12T00:00:00Z',
  })
  await page.route('**/api/v1/library/playlists', (route) => route.fulfill({ json: saved ? [detail()] : [] }))
  await page.route('**/api/v1/library/playlists/*', (route) => route.fulfill({ json: detail() }))
  const reads: unknown[] = []
  await page.route('**/api/v1/library/playlist-import/preview', (route) => {
    const body = route.request().postDataJSON()
    reads.push(body)
    const update = body.playlistId === id
    return route.fulfill({
      json: {
        token: update ? 'update' : 'import',
        source,
        title,
        coverUrl: '',
        total: 201,
        tracks: tracks.slice(0, 30),
        added: update ? changed.slice(-1) : tracks.slice(0, 100),
        removed: update ? [tracks[0]] : [],
        addedCount: update ? 1 : 201,
        removedCount: update ? 1 : 0,
        duplicates: saved && !update ? [{ id, title }] : [],
        partial: false,
        changed: true,
      },
    })
  })
  const writes: unknown[] = []
  await page.route('**/api/v1/library/playlist-import/commit', (route) => {
    writes.push(route.request().postDataJSON())
    saved++
    return route.fulfill({ json: detail() })
  })
  await page.goto(prefix + '/library?tab=created')
  await page.getByRole('button', { name: '导入在线歌单' }).click()
  const dialog = page.getByRole('dialog')
  const text = '来自网易云的歌单 ' + source.value
  await dialog.getByLabel('歌单分享链接或文本').fill(text)
  await dialog.getByRole('button', { name: '读取歌单' }).click()
  await expect(dialog.getByText(title, { exact: true })).toBeVisible()
  await expect(dialog.getByRole('region', { name: '歌单预览' })).toBeVisible()
  expect(writes).toHaveLength(0)
  await page.screenshot({ path: info.outputPath('import-review.png'), animations: 'disabled' })
  await dialog.getByRole('button', { name: '导入歌单', exact: true }).click()
  await expect(page.getByRole('heading', { name: title })).toBeVisible()
  await expect(page.locator('.track-row')).toHaveCount(100)
  await page.getByLabel('跳转页码').selectOption('2')
  await expect(page.locator('.track-row')).toHaveCount(1)
  await expect(page.locator('.track-row')).toContainText('山间录音 201')
  await page.getByRole('button', { name: '从原歌单更新' }).click()
  await expect(dialog.getByText('新增 1 首')).toBeVisible()
  await expect(dialog.getByText('移除 1 首')).toBeVisible()
  await page.screenshot({ path: info.outputPath('update-review.png'), animations: 'disabled' })
  await dialog.getByRole('button', { name: '确认更新' }).click()
  await expect(dialog).toHaveCount(0)
  expect(reads).toEqual([{ source: text }, { playlistId: id }])
  expect(writes).toEqual([{ token: 'import' }, { token: 'update' }])
  await page.reload()
  await expect(page.locator('.track-row').first()).toContainText('山间录音 2')
  await page.goto(prefix + '/library?tab=created')
  await page.getByRole('button', { name: '导入在线歌单' }).click()
  await dialog.getByLabel('歌单分享链接或文本').fill(text)
  await dialog.getByRole('button', { name: '读取歌单' }).click()
  await expect(dialog.getByRole('button', { name: '另存为副本' })).toBeEnabled()
  await page.setViewportSize({ width: 320, height: 240 })
  await dialog.evaluate((el) => ((el as HTMLElement).style.fontSize = '22px'))
  await dialog.getByRole('button', { name: '更新已有歌单' }).click()
  await expect(dialog.getByText('新增 1 首')).toBeVisible()
  await dialog.getByRole('button', { name: '取消' }).click()
  expect(writes).toHaveLength(2)
})

test('在线歌单自动更新在服务器保存，重新打开设置后仍然生效', async ({ page }, info) => {
  const prefix = prefixFor(info.project.name)
  await page.goto(prefix + '/settings#sync-settings')
  const toggle = page.getByRole('switch', { name: '自动更新在线歌单' })
  await expect(toggle).toBeEnabled()
  await expect(toggle).not.toBeChecked()
  await toggle.click()
  await expect(toggle).toBeChecked()
  await page.reload()
  await expect(toggle).toBeChecked()
  await toggle.click()
  await expect(toggle).not.toBeChecked()
})
