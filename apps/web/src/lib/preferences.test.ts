import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { getPreferences, setPreference, startupURL, startPreferences } from './preferences'

let stop: () => void
let media: EventTarget & { matches: boolean }
beforeEach(() => {
  media = Object.assign(new EventTarget(), { matches: false })
  vi.stubGlobal('matchMedia', () => media)
  stop = startPreferences()
})
afterEach(() => {
  localStorage.clear()
  window.dispatchEvent(new StorageEvent('storage'))
  stop()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})
it('播放界面默认跟随系统实时切换，也可选择跟随全局', () => {
  const root = document.documentElement
  expect(getPreferences().playerTheme).toBe('system')
  expect(root.dataset).toMatchObject({ theme: 'light', playerTheme: 'light' })
  media.matches = true
  media.dispatchEvent(new Event('change'))
  expect(root.dataset).toMatchObject({ theme: 'dark', playerTheme: 'dark' })
  setPreference('theme', 'light')
  expect(root.dataset).toMatchObject({ theme: 'light', playerTheme: 'dark' })
  setPreference('theme', 'dark')
  media.matches = false
  media.dispatchEvent(new Event('change'))
  expect(root.dataset).toMatchObject({ theme: 'dark', playerTheme: 'light' })
  setPreference('playerTheme', 'auto')
  expect(root.dataset.playerTheme).toBe('dark')
  setPreference('theme', 'light')
  expect(root.dataset.playerTheme).toBe('light')
})
it.each([
  ['system', 'system', 'light', 'dark'],
  ['auto', 'auto', 'dark', 'dark'],
  ['light', 'light', 'light', 'light'],
  ['dark', 'dark', 'dark', 'dark'],
  ['unknown', 'system', 'light', 'dark'],
  [undefined, 'system', 'light', 'dark'],
])('从本地偏好恢复播放界面主题 %s', (stored, mode, light, dark) => {
  const root = document.documentElement
  localStorage.setItem('melora:preferences:v1', JSON.stringify({ theme: 'dark', playerTheme: stored }))
  window.dispatchEvent(new StorageEvent('storage'))
  expect(getPreferences().playerTheme).toBe(mode)
  expect(root.dataset.playerTheme).toBe(light)
  media.matches = true
  media.dispatchEvent(new Event('change'))
  expect(root.dataset.playerTheme).toBe(dark)
})
it('启动页只在没有深链、查询和锚点的根路径应用', () => {
  setPreference('startup', '/discover')
  const start = (path: string) => startupURL(new URL(path, 'http://localhost'))
  expect(start('/')).toBe('/discover')
  for (const path of [
    '/library',
    '/search?q=alice',
    '/?type=chart',
    '/#main-content',
    '/settings#sync-settings',
  ])
    expect(start(path)).toBeNull()
})
it('偏好可跨页面恢复，非法值不能启动自动播放或导致外部跳转', () => {
  setPreference('badge', 'split')
  window.dispatchEvent(new StorageEvent('storage'))
  expect(getPreferences().badge).toBe('split')
  localStorage.setItem(
    'melora:preferences:v1',
    JSON.stringify({ autoPlay: 'true', theme: 'unknown', startup: '//example.org', showCovers: false }),
  )
  window.dispatchEvent(new StorageEvent('storage'))
  expect(getPreferences()).toMatchObject({ autoPlay: false, theme: 'auto', startup: '/', showCovers: false })
})
it('本地歌曲可设为首页并从持久化偏好恢复', () => {
  setPreference('startup', '/local-music')
  window.dispatchEvent(new StorageEvent('storage'))
  expect(startupURL(new URL('http://localhost/'))).toBe('/local-music')
})
it('模拟逐字歌词旧配置默认关闭，保存为布尔值后可恢复', () => {
  expect(getPreferences().simulateWordLyrics).toBe(false)
  setPreference('simulateWordLyrics', true)
  window.dispatchEvent(new StorageEvent('storage'))
  expect(getPreferences().simulateWordLyrics).toBe(true)
  localStorage.setItem('melora:preferences:v1', JSON.stringify({ simulateWordLyrics: 'true' }))
  window.dispatchEvent(new StorageEvent('storage'))
  expect(getPreferences().simulateWordLyrics).toBe(false)
})
it('持久化不可用时仅在内存生效，并报告保存失败', () => {
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
    throw new Error('storage unavailable')
  })
  expect(setPreference('badge', 'split')).toBe(false)
  expect(getPreferences().badge).toBe('split')
})

it('本地歌词默认逐字优先，跨页面恢复选择，非法来源回退默认值', () => {
  expect(getPreferences().localLyricMode).toBe('words')
  for (const mode of ['file', 'auto', 'words'] as const) {
    expect(setPreference('localLyricMode', mode)).toBe(true)
    window.dispatchEvent(new StorageEvent('storage'))
    expect(getPreferences().localLyricMode).toBe(mode)
  }
  localStorage.setItem('melora:preferences:v1', JSON.stringify({ localLyricMode: 'bad', wordLyrics: false }))
  window.dispatchEvent(new StorageEvent('storage'))
  expect(getPreferences()).toMatchObject({ localLyricMode: 'words', wordLyrics: false })
})
