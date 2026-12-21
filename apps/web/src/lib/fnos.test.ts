import { cleanup, renderHook, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { openFnosSettings, showFnosFileDetails, startFnos, useFnosHost } from './fnos'
import { getPreferences, setPreference, startPreferences } from './preferences'

const app = vi.hoisted(() => ({
  ready: vi.fn(),
  isWeb: true,
  isStandaloneWeb: false,
  getPlatformConfig: vi.fn(),
  $on: vi.fn(),
  $off: vi.fn(),
  openAppSetting: vi.fn(),
  showFileDetails: vi.fn(),
}))
vi.mock('@trimjs/web-app', () => ({
  TrimApp: class {
    constructor() {
      return app
    }
  },
}))

const root = document.documentElement
let stop: (() => void) | undefined
let stopPreferences: () => void
beforeEach(() => {
  vi.resetAllMocks()
  app.isWeb = true
  app.isStandaloneWeb = false
  app.getPlatformConfig.mockResolvedValue({ theme: 'dark' })
  app.$off.mockResolvedValue(undefined)
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: false }))
  stopPreferences = startPreferences()
})
afterEach(() => {
  cleanup()
  stop?.()
  localStorage.clear()
  window.dispatchEvent(new StorageEvent('storage'))
  stopPreferences()
  vi.unstubAllGlobals()
})

it('桌面跟随飞牛主题，不覆盖手动外观或同步偏好', async () => {
  stop = startFnos()
  const { result } = renderHook(useFnosHost)
  await waitFor(() => expect(result.current).toBe(true))
  expect(root.dataset.theme).toBe('dark')
  expect(root.dataset.playerTheme).toBe('dark')
  expect(getPreferences().theme).toBe('auto')
  expect(root.dataset.fnosMobile).toBeUndefined()
  const [event, change] = app.$on.mock.calls[0]
  expect(event).toBe('os/theme')
  change('light')
  expect(root.dataset.theme).toBe('light')
  expect(root.dataset.playerTheme).toBe('light')
  setPreference('theme', 'light')
  change('dark')
  expect(root.dataset.theme).toBe('light')
  expect(root.dataset.playerTheme).toBe('dark')
  setPreference('playerTheme', 'auto')
  expect(root.dataset.playerTheme).toBe('light')
  setPreference('theme', 'auto')
  expect(root.dataset.playerTheme).toBe('dark')
  cleanup()
  stop()
  stop = undefined
  expect(app.$off).toHaveBeenCalledWith('os/theme', change)
  expect(root.dataset.theme).toBe('light')
})

it('宿主切换外观后，迟到的恢复页查询不再把主题改回去', async () => {
  stop = startFnos()
  await waitFor(() => expect(app.$on).toHaveBeenCalledOnce())
  const change = app.$on.mock.calls[0][1]
  const pending = Promise.resolve({ theme: 'dark' })
  app.getPlatformConfig.mockReturnValueOnce(pending)
  window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true }))
  expect(app.getPlatformConfig).toHaveBeenCalledTimes(2)
  change('light')
  await pending
  expect(root.dataset.theme).toBe('light')
})

it.each([
  ['1.33.9', false, undefined],
  ['1.35.9', true, undefined],
  ['1.36.0', true, 'custom'],
  ['2.0.0', true, 'custom'],
])('手机 %s 仅在支持的版本使用宿主能力，返回前台重新读主题', async (appVersion, available, style) => {
  app.isWeb = false
  app.getPlatformConfig.mockResolvedValue({ theme: 'dark', appVersion })
  stop = startFnos()
  const { result } = renderHook(useFnosHost)
  await waitFor(() => expect(root.dataset.theme).toBe('dark'))
  expect(root.dataset.fnosMobile).toBe(style)
  expect(result.current).toBe(available)
  expect(app.$on).not.toHaveBeenCalled()
  app.getPlatformConfig.mockResolvedValue({ theme: 'light', appVersion })
  document.dispatchEvent(new Event('visibilitychange'))
  await waitFor(() => expect(root.dataset.theme).toBe('light'))
})

it('独立浏览器打开网关时保留原目录操作，不请求宿主权限', async () => {
  app.isStandaloneWeb = true
  stop = startFnos()
  await waitFor(() => expect(app.ready).toHaveBeenCalled())
  expect(app.getPlatformConfig).not.toHaveBeenCalled()
  await expect(openFnosSettings()).rejects.toThrow()
  expect(app.openAppSetting).not.toHaveBeenCalled()
})

it('握手失败不影响常规主题，返回前台恢复后可打开飞牛应用设置和文件详情', async () => {
  app.getPlatformConfig.mockRejectedValueOnce(new Error('unavailable'))
  stop = startFnos()
  const { result } = renderHook(useFnosHost)
  await waitFor(() => expect(app.getPlatformConfig).toHaveBeenCalled())
  expect(result.current).toBe(false)
  expect(root.dataset.theme).toBe('light')
  document.dispatchEvent(new Event('visibilitychange'))
  await waitFor(() => expect(result.current).toBe(true))
  await openFnosSettings()
  expect(app.openAppSetting).toHaveBeenCalledOnce()
  await showFnosFileDetails('/vol1/音乐/示例.mp3')
  expect(app.showFileDetails).toHaveBeenCalledWith(['/vol1/音乐/示例.mp3'])
})
