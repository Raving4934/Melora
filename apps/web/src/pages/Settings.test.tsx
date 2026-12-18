import { MemoryRouter } from 'react-router'
import { getPreferences } from '../lib/preferences'
import { AUDIO_TRANSPORT_STORAGE_KEY, getAudioTransport, setAudioTransport } from '../lib/audio-transport'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import { QueryClientProvider } from '@tanstack/react-query'
import { SettingsPage, createSettingsAutosave } from './Settings'
import { queryClient } from '../lib/api'
import { openFnosSettings, useFnosHost } from '../lib/fnos'
import type { Session, Settings } from '../lib/types'
import type { LocalMusicConfig } from './LocalMusicSettings'
import type { SourcesState } from '../components/SourcesPanel'

vi.mock('../lib/fnos', () => ({
  useFnosHost: vi.fn(),
  openFnosSettings: vi.fn(),
}))

const base: Settings = {
  fileNameFormat: 'title-artist',
  downloadRoot: '/vol3/音乐',
  concurrency: 1,
  writeLyrics: false,
  writeCover: false,
  embedTags: false,
  defaultQuality: 'standard',
  autoSwitchSource: false,
  writeMetadata: false,
  showDirect: false,
}
let settings: Settings
let music: LocalMusicConfig
const musicRoot = '/vol1/音乐 & 收藏'
const musicSubfolder = musicRoot + '/歌单 #1'
let sources: SourcesState
let calls: { path: string; method: string; body?: Partial<Settings> }[]
let override: ((path: string, init: RequestInit) => Response | Promise<Response> | undefined) | undefined
function json(data: unknown, status = 200) {
  return new Response(JSON.stringify(data), { status, headers: { 'Content-Type': 'application/json' } })
}
function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (cause: Error) => void
  const promise = new Promise<T>((done, fail) => {
    resolve = done
    reject = fail
  })
  return { promise, resolve, reject }
}
const settle = () => new Promise((done) => setTimeout(done, 0))
beforeAll(() => {
  HTMLDialogElement.prototype.showModal = function () {
    this.setAttribute('open', '')
  }
  HTMLDialogElement.prototype.close = function () {
    this.removeAttribute('open')
  }
})
beforeEach(() => {
  vi.mocked(useFnosHost).mockReset().mockReturnValue(false)
  vi.mocked(openFnosSettings).mockReset()
  queryClient.clear()
  queryClient.setDefaultOptions({ queries: { retry: false, staleTime: 30_000 } })
  settings = { ...base }
  music = {
    autoComplete: false,
    preferLocal: true,
    enabled: false,
    root: '',
    excludeShort: true,
    excludeSmall: true,
    configured: false,
    fnos: true,
  }
  sources = {
    items: [
      {
        id: 'one',
        name: '测试源',
        filename: 'one.js',
        author: '测试',
        version: '1',
        description: '',
        status: 'ready',
        allowHTTPHosts: [],
        platforms: {
          wy: {
            name: '网抑云',
            type: 'music',
            actions: ['musicUrl'],
            qualitys: ['128k', '320k', 'flac', 'flac24bit'],
          },
        },
      },
    ],
    activeSourceId: 'one',
    available: true,
  }
  calls = []
  override = undefined
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string, init: RequestInit = {}) => {
      const url = new URL(input, 'http://localhost')
      const path = url.pathname.replace('/api/v1', '')
      const method = init.method || 'GET'
      const body = typeof init.body === 'string' ? JSON.parse(init.body) : undefined
      calls.push({ path, method, body })
      const extra = override?.(path, init)
      if (extra) return extra
      if (path === '/settings') {
        if (method === 'PATCH') settings = { ...settings, ...body }
        return json(settings)
      }
      if (path === '/sources') return json(sources)
      if (path === '/sources/active') {
        sources = { ...sources, activeSourceId: body.id }
        return json(sources)
      }
      if (path.endsWith('/check')) return json(sources.items.find((source) => path.includes(source.id)))
      if (path === '/sources/one' && method === 'DELETE') {
        sources = { ...sources, items: [] }
        return json({})
      }
      if (path === '/sources/one' && method === 'PATCH') return json(sources.items[0])
      if (path === '/storage/directories') {
        const selected = url.searchParams.get('path') || ''
        return json({
          path: selected,
          parent: '',
          root: selected,
          roots: ['/vol3/音乐'],
          directories: selected ? [] : [{ name: '音乐', path: '/vol3/音乐' }],
          truncated: false,
        })
      }
      if (path === '/local-music/settings') {
        if (method === 'PATCH') {
          music = { ...music, ...body }
          music.configured = music.enabled && !!music.root
        }
        return json(music)
      }
      if (path === '/local-music/directories') {
        const selected = url.searchParams.get('path') || ''
        return json({
          path: selected,
          parent: selected === musicSubfolder ? musicRoot : '',
          root: selected && musicRoot,
          roots: [musicRoot],
          directories:
            selected === musicSubfolder
              ? []
              : selected === musicRoot
                ? [{ name: '歌单 #1', path: musicSubfolder }]
                : [{ name: '音乐 & 收藏', path: musicRoot }],
          truncated: false,
        })
      }
      if (path === '/providers') return json([])
      if (path === '/library/playlist-import/settings') return json({ enabled: false })
      throw new Error(`Unexpected ${method} ${path}`)
    }),
  )
})
afterEach(() => {
  cleanup()
  setAudioTransport('auto')
  localStorage.removeItem(AUDIO_TRANSPORT_STORAGE_KEY)
  queryClient.clear()
  vi.unstubAllGlobals()
})
function choose(label: string, option: string) {
  fireEvent.click(screen.getByRole('combobox', { name: label }))
  fireEvent.click(screen.getByRole('option', { name: option }))
}
function show(canLogout = false, group = 'download') {
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={['/settings#' + group + '-settings']}>
        <SettingsPage canLogout={canLogout} />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}
async function ready() {
  await screen.findByLabelText('文件命名格式')
}
function patches() {
  return calls.filter((call) => call.method === 'PATCH' && call.path === '/settings')
}

describe('v5 Settings 字段自动保存界面', () => {
  it('需要登录时设置页提供退出入口，独立访问时隐藏', async () => {
    const view = show()
    await ready()
    expect(screen.queryByRole('button', { name: '退出登录' })).not.toBeInTheDocument()
    view.unmount()
    show(true)
    await ready()
    expect(screen.getByRole('button', { name: '退出登录' })).toBeEnabled()
    expect(calls.some((call) => call.method === 'DELETE')).toBe(false)
  })
  it('首载分组和跳转目标就位，背景读取期间保留已读表单', async () => {
    const initialRead = deferred<Response>()
    override = (path) => (path === '/settings' ? initialRead.promise : undefined)
    show(false, 'playback')
    const playback = screen.getByRole('link', { name: '播放设置' })
    const transport = screen.getByRole('combobox', { name: '音频传输方式' })
    const target = document.getElementById('playback-settings')
    expect(playback).toHaveAttribute('href', '/settings#playback-settings')
    expect(target?.querySelector('.query-skeleton')).toHaveAttribute('aria-hidden', 'true')
    expect(target?.querySelectorAll('.settings-item')).toHaveLength(6)
    await act(async () => initialRead.resolve(json(settings)))
    const quality = await screen.findByLabelText('在线播放音质')
    expect(screen.getByRole('link', { name: '播放设置' })).toBe(playback)
    expect(screen.getByRole('combobox', { name: '音频传输方式' })).toBe(transport)

    const refresh = deferred<Response>()
    override = (path) => (path === '/settings' ? refresh.promise : undefined)
    act(() => {
      void queryClient.invalidateQueries({ queryKey: ['/settings'] })
    })
    await waitFor(() => expect(queryClient.isFetching({ queryKey: ['/settings'] })).toBe(1))
    expect(screen.getByLabelText('在线播放音质')).toBe(quality)
    expect(document.querySelector('.settings-content .query-skeleton')).toBeNull()
    await act(async () => refresh.resolve(json(settings)))
  })

  it('音频传输方式默认自动，独立于服务端设置保存，重开时同步读取', async () => {
    localStorage.setItem(AUDIO_TRANSPORT_STORAGE_KEY, 'invalid')
    override = (path) => (path === '/settings' ? json({}, 503) : undefined)
    const view = show(false, 'playback')
    const control = screen.getByRole('combobox', { name: '音频传输方式' })
    expect(control).toHaveTextContent('自动（推荐）')
    expect(control).toHaveAccessibleDescription(/当前浏览器下次加载在线歌曲或听书时生效/)
    await screen.findByText('加载失败')
    choose('音频传输方式', '设备直连')
    expect(getAudioTransport()).toBe('direct')
    expect(localStorage.getItem(AUDIO_TRANSPORT_STORAGE_KEY)).toBe('direct')
    fireEvent.keyDown(control, { key: 'End' })
    fireEvent.keyDown(control, { key: 'Enter' })
    expect(getAudioTransport()).toBe('relay')
    expect(patches()).toHaveLength(0)
    view.unmount()
    show(false, 'playback')
    expect(screen.getByRole('combobox', { name: '音频传输方式' })).toHaveTextContent('服务器中转')
  })

  it('音频传输方式随其它标签页更新，存储不可写时仍可在当前标签页使用', () => {
    show(false, 'playback')
    const control = screen.getByRole('combobox', { name: '音频传输方式' })
    localStorage.setItem(AUDIO_TRANSPORT_STORAGE_KEY, 'relay')
    fireEvent(window, new StorageEvent('storage', { key: AUDIO_TRANSPORT_STORAGE_KEY }))
    expect(control).toHaveTextContent('服务器中转')

    const write = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('Quota exceeded', 'QuotaExceededError')
    })
    try {
      choose('音频传输方式', '设备直连')
      expect(control).toHaveTextContent('设备直连')
      expect(getAudioTransport()).toBe('direct')
      expect(localStorage.getItem(AUDIO_TRANSPORT_STORAGE_KEY)).toBe('relay')
    } finally {
      write.mockRestore()
    }
  })

  it('设置分类直达现有配置分组', async () => {
    show()
    await ready()
    const menu = screen.getByRole('navigation', { name: '设置分类' })
    for (const [name, id] of [
      ['基本设置', 'basic-settings'],
      ['同步与备份', 'sync-settings'],
      ['关于', 'about-settings'],
      ['自定义源', 'lx-source-settings'],
      ['播放设置', 'playback-settings'],
      ['下载设置', 'download-settings'],
      ['本地音乐', 'local-music-settings'],
    ]) {
      expect(within(menu).getByRole('link', { name })).toHaveAttribute('href', '/settings#' + id)
      const link = within(menu).getByRole('link', { name })
      fireEvent.click(link)
      await waitFor(() => expect(link).toHaveAttribute('aria-current', 'page'))
      expect(document.getElementById(id)).toBeInTheDocument()
      if (id === 'sync-settings') {
        const dav = screen.getByRole('region', { name: 'WebDAV 同步' })
        expect(within(dav).getByRole('switch', { name: '同步我的记录' })).toHaveAccessibleDescription(
          /在后台合并/,
        )
      }
      expect(
        document.querySelectorAll(
          '#basic-settings,#sync-settings,#about-settings,#lx-source-settings,#playback-settings,#download-settings,#local-music-settings',
        ),
      ).toHaveLength(1)
    }
  })

  it('手动打开缺失信息补全，保留当前扫描列表', async () => {
    const snapshot = { configured: true, tracks: [{ id: 'local:cached' }] }
    queryClient.setQueryData(['/local-music'], snapshot)
    show(false, 'local-music')
    const toggle = await screen.findByRole('switch', { name: '播放时补全歌曲信息' })
    await waitFor(() => expect(toggle).toHaveAttribute('aria-disabled', 'false'))
    expect(toggle).not.toBeChecked()
    fireEvent.click(toggle)
    await waitFor(() => expect(toggle).toBeChecked())
    expect(music.autoComplete).toBe(true)
    expect(queryClient.getQueryData(['/local-music'])).toEqual(snapshot)
  })

  it('本地音乐开关更新导航状态与列表缓存，关闭保留目录和筛选', async () => {
    music = { ...music, enabled: true, configured: true, root: musicRoot }
    queryClient.setQueryData<Session>(['/auth/session'], {
      authenticated: true,
      required: false,
      localMusicEnabled: true,
      localPlaybackEnabled: true,
    })
    queryClient.setQueryData(['/local-music'], { configured: true, tracks: [{ id: 'local:stale' }] })
    show(false, 'local-music')
    await waitFor(() =>
      expect(screen.getByRole('switch', { name: '启用本地音乐' })).toHaveAttribute('aria-disabled', 'false'),
    )
    expect(screen.getByRole('switch', { name: '排除短音频' })).toBeChecked()
    expect(screen.getByRole('switch', { name: '排除小音频' })).toBeChecked()
    fireEvent.click(screen.getByRole('switch', { name: '启用本地音乐' }))
    await waitFor(() =>
      expect(queryClient.getQueryData<Session>(['/auth/session'])?.localMusicEnabled).toBe(false),
    )
    expect(queryClient.getQueryData(['/local-music'])).toBeUndefined()
    expect(queryClient.getQueryData<Session>(['/auth/session'])?.localPlaybackEnabled).toBe(false)
    expect(music.root).toBe(musicRoot)
    expect(screen.getByText(musicRoot)).toBeVisible()
    expect(screen.queryByText('无法读取已选目录，请检查目录的访问权限或重新选择。')).toBeNull()
    fireEvent.click(screen.getByRole('switch', { name: '排除短音频' }))
    await waitFor(() => expect(screen.getByRole('switch', { name: '排除短音频' })).not.toBeChecked())
    expect(screen.getByRole('switch', { name: '排除小音频' })).toBeChecked()
    expect(calls.filter((call) => call.method === 'PATCH').map((call) => call.body)).toEqual([
      { enabled: false },
      { excludeShort: false },
    ])
  })

  it('本地优先默认开启，保存后立即更新播放能力并清理匹配，保留曲库列表', async () => {
    music = { ...music, enabled: true, configured: true, root: musicRoot }
    queryClient.setQueryData<Session>(['/auth/session'], {
      authenticated: true,
      required: false,
      localMusicEnabled: true,
      localPlaybackEnabled: true,
    })
    const listKey = ['/local-music?progressive=1']
    const matchesKey = ['/local-music/matches', ['kw:track_1']]
    const previousList = { configured: true, tracks: [{ id: 'local:cached' }] }
    queryClient.setQueryData(listKey, previousList)
    queryClient.setQueryData(matchesKey, { 'kw:track_1': { id: 'local:cached' } })
    const view = show(false, 'local-music')
    const toggle = await screen.findByRole('switch', { name: '优先播放本地歌曲' })
    await waitFor(() => expect(toggle).toHaveAttribute('aria-disabled', 'false'))
    expect(toggle).toHaveAccessibleDescription(/搜索和歌单/)
    expect(toggle).toBeChecked()
    fireEvent.click(toggle)
    await waitFor(() => expect(toggle).not.toBeChecked())
    expect(queryClient.getQueryData<Session>(['/auth/session'])).toMatchObject({
      localMusicEnabled: true,
      localPlaybackEnabled: false,
    })
    expect(queryClient.getQueryData(matchesKey)).toBeUndefined()
    expect(queryClient.getQueryData(listKey)).toEqual(previousList)
    expect(
      calls.filter(({ path, method }) => method === 'PATCH' && path === '/local-music/settings'),
    ).toEqual([{ path: '/local-music/settings', method: 'PATCH', body: { preferLocal: false } }])
    view.unmount()
    queryClient.removeQueries({ queryKey: ['/local-music/settings'], exact: true })
    show(false, 'local-music')
    const saved = screen.getByRole('switch', { name: '优先播放本地歌曲' })
    await waitFor(() => expect(saved).toHaveAttribute('aria-disabled', 'false'))
    expect(saved).not.toBeChecked()
  })

  it('从授权根和子目录中选择本地音乐目录，清空仅保存空路径', async () => {
    show(false, 'local-music')
    const selectDirectory = screen.getByRole('button', { name: '选择目录' })
    await waitFor(() => expect(selectDirectory).toBeEnabled())
    expect(screen.queryByRole('button', { name: '授权目录' })).toBeNull()
    expect(screen.queryByRole('button', { name: '飞牛应用设置' })).toBeNull()
    expect(screen.queryByRole('textbox')).toBeNull()
    selectDirectory.focus()
    fireEvent.click(selectDirectory)
    const dialog = screen.getByRole('dialog', { name: '选择音乐目录' })
    expect(within(dialog).queryByRole('button', { name: '飞牛应用设置' })).toBeNull()
    expect(within(dialog).getByRole('button', { name: '选择此目录' })).toBeDisabled()
    const root = await within(dialog).findByRole('button', { name: `打开目录 ${musicRoot}` })
    fireEvent.click(root)
    const subfolder = await within(dialog).findByRole('button', { name: `打开目录 ${musicSubfolder}` })
    fireEvent.click(subfolder)
    const confirm = within(dialog).getByRole('button', { name: '选择此目录' })
    await waitFor(() => expect(confirm).toBeEnabled())
    expect(calls.filter((call) => call.method === 'PATCH')).toEqual([])
    confirm.focus()
    fireEvent.click(confirm)
    expect(await screen.findByText(musicSubfolder)).toBeVisible()
    expect(selectDirectory).toHaveFocus()
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(calls.some(({ path }) => path === '/storage/directories')).toBe(false)
    fireEvent.click(screen.getByRole('button', { name: '取消选择' }))
    expect(await screen.findByText('未选择目录')).toBeVisible()
    expect(calls.filter((call) => call.method === 'PATCH').map((call) => call.body)).toEqual([
      { root: musicSubfolder },
      { root: '' },
    ])
  })

  it('飞牛只有一个选择目录入口，返回后刷新授权列表并保留已有配置', async () => {
    const authorized = '/vol1/新音乐'
    const native = deferred<void>()
    vi.mocked(useFnosHost).mockReturnValue(true)
    vi.mocked(openFnosSettings).mockReturnValue(native.promise)
    music = { ...music, enabled: true, configured: true, root: musicRoot }
    let granted = false
    override = (path) => {
      if (path !== '/local-music/directories') return
      return json({
        path: '',
        directories: granted ? [{ name: '新音乐', path: authorized }] : [],
      })
    }
    show(false, 'local-music')
    const selectDirectory = screen.getByRole('button', { name: '选择目录' })
    await waitFor(() => expect(selectDirectory).toBeEnabled())
    expect(screen.queryByRole('button', { name: '授权目录' })).toBeNull()
    expect(screen.queryByRole('button', { name: '飞牛应用设置' })).toBeNull()
    fireEvent.click(selectDirectory)
    const dialog = screen.getByRole('dialog', { name: '选择音乐目录' })
    expect(await within(dialog).findByText(/请先在飞牛应用设置的/)).toBeVisible()
    const systemSettings = within(dialog).getByRole('button', { name: '飞牛应用设置' })
    fireEvent.click(systemSettings)
    await waitFor(() => expect(systemSettings).toHaveAttribute('aria-disabled', 'true'))
    fireEvent.click(systemSettings)
    expect(openFnosSettings).toHaveBeenCalledOnce()

    granted = true
    await act(async () => native.resolve())
    fireEvent.focus(window)
    expect(await within(dialog).findByRole('button', { name: `打开目录 ${authorized}` })).toBeVisible()
    expect(within(dialog).getByText(/若仍未看到新目录/)).toBeVisible()
    expect(music.root).toBe(musicRoot)
    expect(calls.filter((call) => call.method === 'PATCH')).toHaveLength(0)
  })

  it('打开飞牛设置失败后仍可选择目录，独立部署不启用飞牛入口', async () => {
    vi.mocked(useFnosHost).mockReturnValue(true)
    vi.mocked(openFnosSettings).mockRejectedValue(new Error('宿主暂不可用'))
    const view = show(false, 'local-music')
    const selectDirectory = screen.getByRole('button', { name: '选择目录' })
    await waitFor(() => expect(selectDirectory).toBeEnabled())
    fireEvent.click(selectDirectory)
    const dialog = screen.getByRole('dialog', { name: '选择音乐目录' })
    fireEvent.click(within(dialog).getByRole('button', { name: '飞牛应用设置' }))
    expect(await within(dialog).findByText(/请从飞牛应用中心打开/)).toBeVisible()
    expect(within(dialog).getByRole('button', { name: `打开目录 ${musicRoot}` })).toBeEnabled()
    expect(calls.filter((call) => call.method === 'PATCH')).toHaveLength(0)

    view.unmount()
    music.fnos = false
    queryClient.clear()
    show(false, 'local-music')
    await waitFor(() => expect(screen.getByRole('button', { name: '选择目录' })).toBeEnabled())
    fireEvent.click(screen.getByRole('button', { name: '选择目录' }))
    expect(screen.queryByRole('button', { name: '飞牛应用设置' })).toBeNull()
  })

  it('保存失败保留已生效的设置并可重试', async () => {
    override = (path, init) =>
      path === '/local-music/settings' && init.method === 'PATCH'
        ? json({ error: { message: '音乐目录暂不可访问' } }, 400)
        : undefined
    show(false, 'local-music')
    const toggle = screen.getByRole('switch', { name: '排除小音频' })
    await waitFor(() => expect(toggle).toHaveAttribute('aria-disabled', 'false'))
    fireEvent.click(toggle)
    expect(await screen.findByText('音乐目录暂不可访问')).toBeVisible()
    expect(toggle).toBeChecked()
    override = undefined
    fireEvent.click(screen.getByRole('button', { name: '重试' }))
    await waitFor(() => expect(toggle).not.toBeChecked())
  })

  it('旧云端会话隐藏下载偏好且保留播放设置', async () => {
    override = (path) =>
      path === '/auth/session'
        ? json({ authenticated: true, required: false, deployMode: 'cloud' })
        : undefined
    show(false, 'playback')
    await screen.findByLabelText('在线播放音质')
    await waitFor(() => expect(screen.queryByLabelText('下载保存目录')).toBeNull())
    expect(screen.queryByLabelText('文件命名格式')).toBeNull()
    expect(screen.queryByRole('link', { name: '下载设置' })).toBeNull()
    expect(screen.queryByLabelText('同时下载任务数')).toBeNull()
    fireEvent.click(screen.getByRole('link', { name: '自定义源' }))
    expect(await screen.findByRole('switch', { name: '自动换源' })).toBeVisible()
  })

  it.each(['cloud', 'nas'])('浏览器下载隐藏服务器配置，骨架与表单一致：%s', async (deployMode) => {
    queryClient.setQueryData(['/auth/session'], {
      authenticated: true,
      required: false,
      deployMode,
      downloadMode: 'browser',
      serverDownloads: false,
    })
    const read = deferred<Response>()
    settings = { ...base, downloadMode: 'browser', writeMetadata: true, showDirect: true }
    override = (path, init) => (path === '/settings' && init.method !== 'PATCH' ? read.promise : undefined)
    show()
    expect(screen.getByRole('link', { name: '下载设置' })).toHaveAttribute('aria-current', 'page')
    const section = document.getElementById('download-settings')!
    expect(section.closest('.query-skeleton')).toHaveAttribute('aria-hidden', 'true')
    expect(section.querySelectorAll('.settings-select-skeleton')).toHaveLength(2)
    expect(section.querySelectorAll('.download-directory, .settings-switch-skeleton')).toHaveLength(0)
    await act(async () => read.resolve(json(settings)))
    expect(await screen.findByLabelText('文件命名格式')).toBeVisible()
    const mode = screen.getByRole('combobox', { name: '下载方式' })
    expect(mode).toHaveAccessibleDescription(/MELORA_DOWNLOAD_ROOT/)
    fireEvent.click(mode)
    const onDevice = screen.getByRole('option', { name: '浏览器下载' })
    const onServer = screen.getByRole('option', { name: '服务器下载' })
    expect(onServer).toHaveAttribute('aria-disabled', 'true')
    fireEvent.keyDown(mode, { key: 'End' })
    expect(mode).toHaveAttribute('aria-activedescendant', onDevice.id)
    fireEvent.click(onServer)
    expect(mode).toHaveTextContent('浏览器下载')
    expect(patches()).toEqual([])
    fireEvent.keyDown(mode, { key: 'Escape' })
    expect(screen.getByText('保存位置由浏览器的下载设置决定')).toBeVisible()
    expect(screen.queryByLabelText('下载保存目录')).toBeNull()
    expect(screen.queryByLabelText('同时下载任务数')).toBeNull()
    expect(screen.queryByRole('switch', { name: /内嵌元数据/ })).toBeNull()
    choose('文件命名格式', '仅歌名')
    await waitFor(() => expect(settings.fileNameFormat).toBe('title'))
    expect(patches().map(({ body }) => body)).toEqual([{ fileNameFormat: 'title' }])
    expect(calls.some(({ path }) => path.startsWith('/storage/'))).toBe(false)
  })

  it('授权后的云端会话可以切换方式，提交确认后同步队列入口读取的会话缓存', async () => {
    const session = {
      authenticated: true,
      required: false,
      deployMode: 'cloud',
      downloadMode: 'browser',
      serverDownloads: true,
    }
    queryClient.setQueryData(['/auth/session'], session)
    settings = { ...base, downloadMode: 'browser' }
    const write = deferred<Response>()
    override = (path, init) => (path === '/settings' && init.method === 'PATCH' ? write.promise : undefined)
    show()
    await ready()
    choose('下载方式', '服务器下载')
    await waitFor(() => expect(patches().map(({ body }) => body)).toEqual([{ downloadMode: 'server' }]))
    expect(queryClient.getQueryData(['/auth/session'])).toEqual(session)
    expect(screen.queryByLabelText('下载保存目录')).toBeNull()
    override = undefined
    settings = { ...settings, downloadMode: 'server' }
    await act(async () => write.resolve(json(settings)))
    expect(queryClient.getQueryData(['/auth/session'])).toEqual({ ...session, downloadMode: 'server' })
    expect(await screen.findByLabelText('下载保存目录')).toBeVisible()
    choose('下载方式', '浏览器下载')
    await waitFor(() => expect(queryClient.getQueryData(['/auth/session'])).toEqual(session))
    expect(screen.queryByLabelText('下载保存目录')).toBeNull()
    expect(screen.getByRole('combobox', { name: '下载方式' })).toHaveTextContent('浏览器下载')
    expect(patches().map(({ body }) => body)).toEqual([
      { downloadMode: 'server' },
      { downloadMode: 'browser' },
    ])
  })

  it('移除Provider/全局保存/JSON/统计/授权/网络面板，提供三种命名与真实设置', async () => {
    show()
    await ready()
    expect(screen.queryByRole('button', { name: '保存设置' })).toBeNull()
    expect(
      screen.queryByText(/音乐目录|JSON|存储空间|已读取.*授权|刷新授权|授权步骤|显示直连|网络路径/),
    ).toBeNull()
    fireEvent.click(screen.getByLabelText('文件命名格式'))
    expect(screen.getAllByRole('option')).toHaveLength(3)
    fireEvent.keyDown(screen.getByRole('combobox', { name: '文件命名格式' }), { key: 'Escape' })
    for (const name of ['内嵌元数据（ID3）与封面']) expect(screen.getByRole('switch', { name })).toBeVisible()
    expect(screen.queryByRole('switch', { name: '另存歌词文件（LRC）' })).toBeNull()
    expect(screen.queryByRole('switch', { name: '另存封面图片' })).toBeNull()
    expect(patches()).toEqual([])
  })
  it('开关即时更新，PATCH只发变动字段并在新保存关闭两个旧字段', async () => {
    settings = { ...base, writeMetadata: true, showDirect: true }
    show()
    await ready()
    const delayed = deferred<Response>()
    override = (path, init) => (path === '/settings' && init.method === 'PATCH' ? delayed.promise : undefined)
    const toggle = screen.getByRole('switch', { name: '内嵌元数据（ID3）与封面' })
    expect(toggle).not.toBeChecked()
    fireEvent.click(toggle)
    await waitFor(() => expect(patches()).toHaveLength(1))
    expect(toggle).toBeChecked()
    expect(patches()[0].body).toEqual({ embedTags: true, writeMetadata: false, showDirect: false })
    override = undefined
    settings = { ...settings, ...patches()[0].body }
    await act(async () => delayed.resolve(json(settings)))
    expect(toggle).toBeChecked()
    choose('文件命名格式', '歌手 - 歌名')
    await waitFor(() => expect(settings.fileNameFormat).toBe('artist-title'))
    expect(patches()[1].body).toEqual({ fileNameFormat: 'artist-title' })
  })
  it('目录不逐键提交；Enter、blur、确认同版本去重，失败保留路径并局部重试', async () => {
    show()
    await ready()
    const input = screen.getByLabelText('下载保存目录')
    fireEvent.change(input, { target: { value: '/vol3/无权限' } })
    expect(patches()).toEqual([])
    const delayed = deferred<Response>()
    override = (path, init) => (path === '/settings' && init.method === 'PATCH' ? delayed.promise : undefined)
    fireEvent.keyDown(input, { key: 'Enter' })
    fireEvent.blur(input)
    fireEvent.click(screen.getByRole('button', { name: '确认下载目录' }))
    await waitFor(() => expect(patches()).toHaveLength(1))
    await act(async () =>
      delayed.resolve(
        json({ error: { code: 'invalid_download_root', message: '保存目录不可写：请检查挂载权限' } }, 400),
      ),
    )
    await screen.findByText('保存目录不可写：请检查挂载权限')
    expect(input).toHaveValue('/vol3/无权限')
    expect(document.getElementById('setting-downloadRoot-feedback')).not.toHaveTextContent('已保存')
    override = undefined
    fireEvent.click(screen.getByRole('button', { name: '重试保存下载保存目录' }))
    await waitFor(() => expect(settings.downloadRoot).toBe('/vol3/无权限'))
    expect(patches()).toHaveLength(2)
    expect(patches()[1].body).toEqual({ downloadRoot: '/vol3/无权限' })
  })
  it('真实blur提交与浏览选择走同一自动保存队列，不预先用旧授权快照拦截NAS路径', async () => {
    show()
    await ready()
    fireEvent.change(screen.getByLabelText('下载保存目录'), { target: { value: '/vol3/新目录' } })
    fireEvent.blur(screen.getByLabelText('下载保存目录'))
    await waitFor(() => expect(settings.downloadRoot).toBe('/vol3/新目录'))
    fireEvent.click(screen.getByRole('button', { name: '浏览' }))
    fireEvent.click(await screen.findByRole('button', { name: '打开目录 /vol3/音乐' }))
    await waitFor(() => expect(screen.getByRole('button', { name: '选择此目录' })).toBeEnabled())
    fireEvent.click(screen.getByRole('button', { name: '选择此目录' }))
    expect(screen.queryByRole('dialog')).toBeNull()
    await waitFor(() => expect(settings.downloadRoot).toBe('/vol3/音乐'))
    expect(calls.some((call) => call.path === '/storage/status' || call.path === '/storage/validate')).toBe(
      false,
    )
  })
  it('保存中仍可连续操作；旧响应不覆盖同字段新意图，其他字段不丢', async () => {
    show()
    await ready()
    const delayed = deferred<Response>()
    let first = true
    override = (path, init) => {
      if (path === '/settings' && init.method === 'PATCH' && first) {
        first = false
        return delayed.promise
      }
    }
    const embedding = screen.getByRole('switch', { name: '内嵌元数据（ID3）与封面' })
    fireEvent.click(embedding)
    await waitFor(() => expect(patches()).toHaveLength(1))
    fireEvent.click(embedding)
    choose('同时下载任务数', '2 个任务')
    expect(embedding).toHaveAttribute('aria-checked', 'false')
    expect(screen.getByLabelText('同时下载任务数')).toHaveTextContent('2 个任务')
    expect(patches()).toHaveLength(1)
    settings = { ...base, embedTags: true }
    await act(async () => delayed.resolve(json(settings)))
    await waitFor(() => expect(patches()).toHaveLength(3))
    expect(embedding).toHaveAttribute('aria-checked', 'false')
    await waitFor(() => expect(settings).toMatchObject({ embedTags: false, concurrency: 2 }))
    expect(patches().map((call) => call.body)).toEqual([
      { embedTags: true },
      { embedTags: false },
      { concurrency: 2 },
    ])
  })
  it('失败不阻塞其它字段，保留最新值且提供单字段重试', async () => {
    show()
    await ready()
    override = (path, init) =>
      path === '/settings' && init.method === 'PATCH' && String(init.body).includes('embedTags')
        ? json({ error: { message: '暂时无法保存内嵌选项' } }, 503)
        : undefined
    fireEvent.click(screen.getByRole('switch', { name: '内嵌元数据（ID3）与封面' }))
    choose('同时下载任务数', '2 个任务')
    await screen.findByText('暂时无法保存内嵌选项')
    await waitFor(() => expect(settings.concurrency).toBe(2))
    expect(screen.getByRole('switch', { name: '内嵌元数据（ID3）与封面' })).toHaveAttribute(
      'aria-checked',
      'true',
    )
    override = undefined
    fireEvent.click(screen.getByRole('button', { name: '重试保存内嵌元数据与封面' }))
    await waitFor(() => expect(settings.embedTags).toBe(true))
    expect(patches().at(-1)?.body).toEqual({ embedTags: true })
  })
  it('音质菜单显示真实徽标，换源不改变偏好，母带优先留在浏览器', async () => {
    show(false, 'playback')
    const control = await screen.findByLabelText('在线播放音质')
    fireEvent.click(control)
    expect(screen.getByRole('option', { name: '母带优先' })).toHaveTextContent('MASTER')
    fireEvent.click(screen.getByRole('option', { name: '母带优先' }))
    expect(getPreferences().preferMaster).toBe(true)
    expect(patches()).toHaveLength(0)
    choose('在线播放音质', 'Hi-Res · 24bit')
    await waitFor(() => expect(settings.defaultQuality).toBe('flac24bit'))
    expect(getPreferences().preferMaster).toBe(false)
    sources.items[0].platforms.wy.qualitys = ['128k']
    await act(() => queryClient.invalidateQueries({ queryKey: ['/sources'] }))
    expect(control).toHaveTextContent('Hi-Res · 24bit')
    expect(patches()).toHaveLength(1)
  })
  it.each(['flac', 'ape', 'wav'])('旧的 %s 偏好统一为一个无损入口，查看时不改写', async (quality) => {
    settings.defaultQuality = quality
    show(false, 'playback')
    const trigger = await screen.findByRole('combobox', { name: '在线播放音质' })
    expect(trigger).toHaveTextContent('无损')
    fireEvent.click(trigger)
    expect(screen.getAllByRole('option', { name: /无损/ })).toHaveLength(1)
    expect(screen.getByRole('option', { name: '无损' })).toHaveAttribute('aria-selected', 'true')
    expect(screen.getByRole('option', { name: '无损' })).toHaveTextContent('SQ')
    expect(patches()).toHaveLength(0)
  })
  it('键盘选择音质，Escape 不提交', async () => {
    show(false, 'playback')
    const control = await screen.findByLabelText('在线播放音质')
    fireEvent.keyDown(control, { key: 'ArrowDown' })
    fireEvent.keyDown(control, { key: 'End' })
    fireEvent.keyDown(control, { key: 'Escape' })
    expect(screen.queryByRole('listbox')).toBeNull()
    expect(patches()).toHaveLength(0)
    fireEvent.keyDown(control, { key: 'Enter' })
    fireEvent.keyDown(control, { key: 'ArrowDown' })
    fireEvent.keyDown(control, { key: 'Enter' })
    await waitFor(() => expect(settings.defaultQuality).toBe('128k'))
  })
  it('切页不中断排队请求，返回后同一编辑器保留未完成意图', async () => {
    const mounted = show()
    await ready()
    const delayed = deferred<Response>()
    let first = true
    override = (path, init) => {
      if (path === '/settings' && init.method === 'PATCH' && first) {
        first = false
        return delayed.promise
      }
    }
    choose('同时下载任务数', '2 个任务')
    fireEvent.click(screen.getByRole('switch', { name: '内嵌元数据（ID3）与封面' }))
    await waitFor(() => expect(patches()).toHaveLength(1))
    mounted.unmount()
    show()
    await ready()
    expect(screen.getByRole('switch', { name: '内嵌元数据（ID3）与封面' })).toHaveAttribute(
      'aria-checked',
      'true',
    )
    settings = { ...base, concurrency: 2 }
    await act(async () => delayed.resolve(json(settings)))
    await waitFor(() => expect(settings.embedTags).toBe(true))
    expect(patches().at(-1)?.body).toEqual({ embedTags: true })
  })
  it('保存过程中启动的GET迟到也不能回滚新设置或缓存', async () => {
    show(false, 'lx-source')
    await screen.findByRole('switch', { name: '自动换源' })
    const write = deferred<Response>()
    const read = deferred<Response>()
    override = (path, init) =>
      path === '/settings' ? (init.method === 'PATCH' ? write.promise : read.promise) : undefined
    fireEvent.click(screen.getByRole('switch', { name: '自动换源' }))
    await waitFor(() => expect(patches()).toHaveLength(1))
    void queryClient.invalidateQueries({ queryKey: ['/settings'] })
    settings = { ...base, autoSwitchSource: true }
    await act(async () => write.resolve(json(settings)))
    await waitFor(() =>
      expect(document.getElementById('setting-autoSwitchSource-feedback')).toHaveTextContent('已保存'),
    )
    await act(async () => read.resolve(json(base)))
    expect(screen.getByRole('switch', { name: '自动换源' })).toHaveAttribute('aria-checked', 'true')
    expect(queryClient.getQueryData<Settings>(['/settings'])?.autoSwitchSource).toBe(true)
  })
  it('较早GET迟到不能回滚已成功自动保存的值', async () => {
    show(false, 'lx-source')
    await screen.findByRole('switch', { name: '自动换源' })
    const delayed = deferred<Response>()
    override = (path, init) =>
      path === '/settings' && (!init.method || init.method === 'GET') ? delayed.promise : undefined
    void queryClient.invalidateQueries({ queryKey: ['/settings'] })
    fireEvent.click(screen.getByRole('switch', { name: '自动换源' }))
    await waitFor(() => expect(settings.autoSwitchSource).toBe(true))
    await act(async () => delayed.resolve(json(base)))
    expect(screen.getByRole('switch', { name: '自动换源' })).toHaveAttribute('aria-checked', 'true')
  })
})

describe('v5 字段队列边界', () => {
  it('成功提示自动消失，后续的错误提示仍保留', async () => {
    vi.useFakeTimers()
    try {
      const editor = createSettingsAutosave(base, async (patch) => {
        if (patch.concurrency === 3) throw new Error('保存失败')
        return { ...base, ...patch }
      })
      editor.edit('concurrency', 2)
      editor.edit('writeLyrics', true)
      await vi.advanceTimersByTimeAsync(100)
      expect(editor.getSnapshot().feedback.concurrency?.state).toBe('saved')
      editor.edit('concurrency', 3)
      await vi.advanceTimersByTimeAsync(3000)
      expect(editor.getSnapshot().feedback.concurrency?.state).toBe('error')
      expect(editor.getSnapshot().feedback.writeLyrics).toBeUndefined()
    } finally {
      vi.useRealTimers()
    }
  })

  it('200响应未确认请求字段时不能伪造保存成功', async () => {
    const editor = createSettingsAutosave(base, async () => base)
    editor.edit('writeLyrics', true)
    await settle()
    expect(editor.getSnapshot().values.writeLyrics).toBe(true)
    expect(editor.getSnapshot().feedback.writeLyrics).toEqual({
      state: 'error',
      message: '服务未确认这项变更，请重试',
    })
  })
  it('快速反转回在途目标时合并冗余写入，仍为最新版本标记成功', async () => {
    const delayed = deferred<Settings>()
    const request = vi.fn(() => delayed.promise)
    const editor = createSettingsAutosave(base, request)
    editor.edit('writeLyrics', true)
    editor.edit('writeLyrics', false)
    editor.edit('writeLyrics', true)
    delayed.resolve({ ...base, writeLyrics: true })
    await settle()
    expect(request).toHaveBeenCalledTimes(1)
    expect(editor.getSnapshot().values.writeLyrics).toBe(true)
    expect(editor.getSnapshot().feedback.writeLyrics?.state).toBe('saved')
  })
  it('响应丢失时仍发送回退意图，即使回退值等于最后已知值', async () => {
    const delayed = deferred<Settings>()
    const request = vi
      .fn()
      .mockImplementationOnce(() => delayed.promise)
      .mockResolvedValue(base)
    const editor = createSettingsAutosave(base, request)
    editor.edit('writeLyrics', true)
    editor.edit('writeLyrics', false)
    delayed.reject(new Error('连接中断'))
    await settle()
    expect(request.mock.calls).toEqual([[{ writeLyrics: true }], [{ writeLyrics: false }]])
    expect(editor.getSnapshot().feedback.writeLyrics?.state).toBe('saved')
  })
  it('失败已经返回后改回原值，也必须确认写入而非静默忽略', async () => {
    const request = vi.fn().mockRejectedValueOnce(new Error('响应丢失')).mockResolvedValue(base)
    const editor = createSettingsAutosave(base, request)
    editor.edit('writeLyrics', true)
    await settle()
    expect(editor.getSnapshot().feedback.writeLyrics?.state).toBe('error')
    editor.edit('writeLyrics', false)
    await settle()
    expect(request.mock.calls).toEqual([[{ writeLyrics: true }], [{ writeLyrics: false }]])
    expect(editor.getSnapshot().feedback.writeLyrics?.state).toBe('saved')
  })
  it('未提交目录新文本会取消旧目录排队项，但不取消其它字段或已发请求', async () => {
    const delayed = deferred<Settings>()
    const request = vi
      .fn()
      .mockImplementationOnce(() => delayed.promise)
      .mockImplementation(async (patch: Partial<Settings>) => ({ ...base, writeCover: true, ...patch }))
    const editor = createSettingsAutosave(base, request)
    editor.edit('writeCover', true)
    editor.edit('downloadRoot', '/one')
    editor.edit('downloadRoot', '/two', false)
    delayed.resolve({ ...base, writeCover: true })
    await settle()
    expect(request).toHaveBeenCalledTimes(1)
    expect(editor.getSnapshot().values.downloadRoot).toBe('/two')
    editor.commit('downloadRoot')
    await settle()
    expect(request).toHaveBeenLastCalledWith({ downloadRoot: '/two' })
  })
  it('同字段旧失败不会覆盖新值状态或吞掉排队保存', async () => {
    const delayed = deferred<Settings>()
    const request = vi
      .fn()
      .mockImplementationOnce(() => delayed.promise)
      .mockResolvedValue({ ...base, concurrency: 3 })
    const editor = createSettingsAutosave(base, request)
    editor.edit('concurrency', 2)
    editor.edit('concurrency', 3)
    delayed.reject(new Error('旧错误'))
    await settle()
    expect(editor.getSnapshot().values.concurrency).toBe(3)
    expect(editor.getSnapshot().feedback.concurrency).toEqual({ state: 'saved' })
    expect(request).toHaveBeenLastCalledWith({ concurrency: 3 })
  })
})

describe('v5 LX 紧凑行与失败反馈', () => {
  it('使用表格式行，无目录重复面板或长说明', async () => {
    show(false, 'lx-source')
    await screen.findByRole('switch', { name: '自动换源' })
    const table = screen.getByRole('table', { name: '已导入 LX 音源' })
    expect(within(table).getAllByRole('row')).toHaveLength(2)
    expect(within(table).getByText('测试源')).toBeVisible()
    expect(screen.queryByText(/音乐平台目录与 LX|未选择音源。搜索可用/)).toBeNull()
    expect(screen.getByRole('button', { name: '导入 LX 音源' })).toBeVisible()
  })
  it('设为当前失败保留目标和短错误，点击重试成功后才显示使用中', async () => {
    sources.activeSourceId = ''
    show(false, 'lx-source')
    await screen.findByRole('switch', { name: '自动换源' })
    override = (path) =>
      path === '/sources/active' ? json({ error: { message: '切源失败，请重试' } }, 503) : undefined
    fireEvent.click(screen.getByRole('button', { name: '设为当前' }))
    await screen.findByText('切源失败，请重试')
    expect(screen.queryByRole('button', { name: '使用中' })).toBeNull()
    override = undefined
    fireEvent.click(screen.getByRole('button', { name: '重试音源 测试源' }))
    await screen.findByRole('button', { name: '使用中' })
  })
  it('检查返回error不能冒充成功，保留可重试状态', async () => {
    show(false, 'lx-source')
    await screen.findByRole('switch', { name: '自动换源' })
    override = (path) =>
      path.endsWith('/check')
        ? json({ ...sources.items[0], status: 'error', error: '脚本初始化未通过' })
        : undefined
    fireEvent.click(screen.getByRole('button', { name: '检查音源 测试源' }))
    await screen.findByText('脚本初始化未通过')
    expect(screen.getByRole('button', { name: '重试音源 测试源' })).toBeEnabled()
  })
})

it('下载偏好只呈现内嵌选项；旧独立文件字段保留兼容但不提供新 UI 入口', async () => {
  settings = { ...base, writeLyrics: true, writeCover: true, embedTags: false, concurrency: 3 }
  show()
  await ready()
  expect(screen.queryByText('另存歌词文件（LRC）')).toBeNull()
  expect(screen.queryByText('另存封面图片')).toBeNull()
  expect(screen.queryByRole('button', { name: '仅内嵌，不另存文件' })).toBeNull()
  expect(screen.getByText('开启后将歌曲信息、专辑封面及歌词直接写入音频文件')).toBeVisible()
  expect(patches()).toEqual([])
  fireEvent.click(screen.getByRole('switch', { name: '内嵌元数据（ID3）与封面' }))
  await waitFor(() => expect(settings.embedTags).toBe(true))
  expect(settings).toMatchObject({
    writeLyrics: true,
    writeCover: true,
    concurrency: 3,
    downloadRoot: base.downloadRoot,
  })
  expect(patches().map((call) => call.body)).toEqual([{ embedTags: true }])
})

describe('源文件导出契约', () => {
  function captureDownloads() {
    const createObjectURL = vi.fn<(blob: Blob) => string>(() => 'blob:synthetic-export')
    const revokeObjectURL = vi.fn<(url: string) => void>()
    const BaseURL = URL
    vi.stubGlobal(
      'URL',
      class extends BaseURL {
        static createObjectURL = createObjectURL
        static revokeObjectURL = revokeObjectURL
      },
    )
    const links: { filename: string; href: string }[] = []
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
      this: HTMLAnchorElement,
    ) {
      links.push({ filename: this.download, href: this.href })
    })
    return { createObjectURL, revokeObjectURL, links, restore: () => click.mockRestore() }
  }
  it('初始化失败源也可导出原始内容，操作不切源不检查，Blob及时回收且不入查询缓存', async () => {
    const capture = captureDownloads()
    try {
      sources.items[0].status = 'error'
      sources.items[0].error = '初始化失败'
      sources.activeSourceId = ''
      const content = '// 合成导出文件\nconst marker = "FIXTURE-EXPORT-ONLY";\n'
      override = (path) =>
        path === '/sources/one/export' ? json({ filename: 'fixture.js', content }) : undefined
      show(false, 'lx-source')
      await screen.findByRole('switch', { name: '自动换源' })
      const button = screen.getByRole('button', { name: '导出音源 测试源' })
      expect(button).toBeEnabled()
      fireEvent.click(button)
      await waitFor(() =>
        expect(capture.links).toEqual([{ filename: 'fixture.js', href: 'blob:synthetic-export' }]),
      )
      const blob = capture.createObjectURL.mock.calls[0][0]
      expect(blob.size).toBe(new TextEncoder().encode(content).length)
      const text = await new Promise<string>((resolve, reject) => {
        const reader = new FileReader()
        reader.onload = () => resolve(String(reader.result))
        reader.onerror = reject
        reader.readAsText(blob)
      })
      expect(text).toBe(content)
      expect(calls.filter((call) => call.path.includes('/sources/'))).toEqual([
        { path: '/sources/one/export', method: 'GET', body: undefined },
      ])
      expect(sources.activeSourceId).toBe('')
      expect(
        JSON.stringify(
          queryClient
            .getQueryCache()
            .getAll()
            .map((entry) => entry.state.data),
        ),
      ).not.toContain('FIXTURE-EXPORT-ONLY')
      await waitFor(() => expect(capture.revokeObjectURL).toHaveBeenCalledWith('blob:synthetic-export'), {
        timeout: 2000,
      })
    } finally {
      capture.restore()
    }
  })
  it('导出失败后的重试仍只执行导出，不误触设为当前或检查', async () => {
    const capture = captureDownloads()
    try {
      override = (path) =>
        path === '/sources/one/export' ? json({ error: { message: '暂时不能导出' } }, 503) : undefined
      show(false, 'lx-source')
      await screen.findByRole('switch', { name: '自动换源' })
      fireEvent.click(screen.getByRole('button', { name: '导出音源 测试源' }))
      await screen.findByText('暂时不能导出')
      expect(capture.createObjectURL).not.toHaveBeenCalled()
      override = (path) =>
        path === '/sources/one/export'
          ? json({ filename: 'fixture.js', content: '// synthetic retry fixture' })
          : undefined
      fireEvent.click(screen.getByRole('button', { name: '重试音源 测试源' }))
      await waitFor(() => expect(capture.createObjectURL).toHaveBeenCalledOnce())
      expect(calls.filter((call) => call.path.includes('/sources/'))).toEqual([
        { path: '/sources/one/export', method: 'GET', body: undefined },
        { path: '/sources/one/export', method: 'GET', body: undefined },
      ])
      expect(sources.activeSourceId).toBe('one')
      await waitFor(() => expect(capture.revokeObjectURL).toHaveBeenCalledOnce(), { timeout: 2000 })
    } finally {
      capture.restore()
    }
  })
})

it('切换数据库后废弃旧设置队列和迟到回包，同库的新编辑仍能保存', async () => {
  const { ClientDataBoundary } = await import('../components/ClientDataBoundary')
  const page = (generation: string) => (
    <QueryClientProvider client={queryClient}>
      <ClientDataBoundary
        session={{ authenticated: true, required: false, dataIdentity: { generation, resetLegacy: true } }}
      >
        <MemoryRouter initialEntries={['/settings#download-settings']}>
          <SettingsPage />
        </MemoryRouter>
      </ClientDataBoundary>
    </QueryClientProvider>
  )
  const pending = deferred<Response>()
  let firstSignal: AbortSignal | null | undefined
  override = (path, init) => {
    if (path === '/settings' && init.method === 'PATCH' && !firstSignal) {
      firstSignal = init.signal
      return pending.promise
    }
  }
  const view = render(page('1'.repeat(32)))
  await ready()
  fireEvent.click(screen.getByRole('switch', { name: '内嵌元数据（ID3）与封面' }))
  await waitFor(() => expect(patches()).toHaveLength(1))
  choose('文件命名格式', '歌手 - 歌名')
  view.rerender(page('2'.repeat(32)))
  await ready()
  expect(firstSignal?.aborted).toBe(true)
  await act(async () => {
    pending.resolve(json({ ...base, embedTags: true }))
    await settle()
  })
  expect(patches()).toHaveLength(1)
  expect(queryClient.getQueryData(['/settings'])).toMatchObject(base)
  choose('文件命名格式', '歌手 - 歌名')
  await waitFor(() => expect(settings.fileNameFormat).toBe('artist-title'))
  expect(patches()).toHaveLength(2)
})

it('基本设置和播放偏好即时生效，切换不写入服务端配置', async () => {
  const { getPreferences, setPreference } = await import('../lib/preferences')
  const initial = getPreferences()
  const view = show(false, 'basic')

  try {
    fireEvent.click(
      within(screen.getByRole('group', { name: '主题模式' })).getByRole('radio', { name: '深色模式' }),
    )
    fireEvent.click(
      within(screen.getByRole('group', { name: '页面主题' })).getByRole('radio', { name: '浅色模式' }),
    )
    fireEvent.click(screen.getByRole('radio', { name: '黑胶唱片' }))
    fireEvent.click(screen.getByRole('radio', { name: '双段规格' }))
    choose('首页', '搜索')
    fireEvent.click(screen.getByRole('switch', { name: '显示单曲封面' }))
    fireEvent.click(screen.getByRole('link', { name: '播放设置' }))
    await screen.findByLabelText('在线播放音质')
    expect(screen.getByRole('switch', { name: '模拟逐字歌词' })).not.toBeChecked()
    for (const name of ['启动后自动播放', '记住播放进度', '自动清空已播放列表', '模拟逐字歌词'])
      fireEvent.click(screen.getByRole('switch', { name }))
    expect(getPreferences()).toMatchObject({
      theme: 'dark',
      playerTheme: 'light',
      coverStyle: 'vinyl',
      badge: 'split',
      startup: '/search',
      showCovers: false,
      autoPlay: true,
      rememberProgress: false,
      clearPlayed: true,
      simulateWordLyrics: true,
    })
    expect(patches()).toHaveLength(0)
    view.unmount()
    show(false, 'basic')
    expect(screen.getByRole('radio', { name: '双段规格' })).toBeChecked()
    expect(screen.getByRole('combobox', { name: '首页' })).toHaveTextContent('搜索')
  } finally {
    cleanup()
    for (const key of Object.keys(initial) as (keyof typeof initial)[]) setPreference(key, initial[key])
  }
})

it('安卓备份先预览再合并，关闭预览或停止导入都不会继续写入', async () => {
  const bytes = new TextEncoder().encode(
    JSON.stringify({
      version: 1,
      library: {
        favorites: [
          { source: 'kw', songmid: '355', name: '单曲' },
          { source: 'kw', songmid: '456', name: '另一首' },
        ],
      },
    }),
  )
  const file = { name: 'android.json', size: bytes.length, arrayBuffer: async () => bytes.buffer }
  const pending = deferred<Response>()
  override = (path) => (path === '/library/favorites/tracks' ? pending.promise : undefined)
  show(false, 'sync')
  const open = async () => {
    fireEvent.change(screen.getByLabelText('备份文件'), { target: { files: [file] } })
    return await screen.findByRole('dialog', { name: '合并备份' })
  }
  const first = await open()
  expect(first).toHaveTextContent('收藏2')
  fireEvent.click(within(first).getByRole('button', { name: '取消' }))
  expect(calls.filter((call) => call.path.startsWith('/library') && call.method !== 'GET')).toHaveLength(0)
  const second = await open()
  fireEvent.click(within(second).getByRole('button', { name: '合并导入' }))
  const stop = await screen.findByRole('button', { name: '停止导入' })
  await waitFor(() => expect(calls.some((call) => call.path === '/library/favorites/tracks')).toBe(true))
  fireEvent.click(stop)
  await act(async () => pending.resolve(json([])))
  await screen.findByText(/已停止导入/)
  expect(calls.filter((call) => call.method === 'POST')).toHaveLength(0)
})
