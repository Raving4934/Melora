import { useSyncExternalStore } from 'react'
import { syncDocumentTheme } from './document-surface'
import { appURL } from './base'

export const startupPages = {
  '/search': '搜索',
  '/': '排行榜',
  '/discover': '发现',
  '/playlists': '歌单',
  '/audiobooks': '听书',
  '/local-music': '本地歌曲',
  '/library': '我的列表',
} as const

export const coverStyles = { default: '默认方形', circle: '圆形裁切', vinyl: '黑胶唱片' }
export const playerThemes = { system: '跟随系统', auto: '跟随全局', light: '浅色', dark: '深色' }
const choices = {
  localLyricMode: ['auto', 'words', 'file'],
  theme: ['auto', 'light', 'dark'],
  playerTheme: Object.keys(playerThemes) as (keyof typeof playerThemes)[],
  coverStyle: Object.keys(coverStyles) as (keyof typeof coverStyles)[],
  badge: ['compact', 'icon-label', 'split'],
  startup: Object.keys(startupPages) as (keyof typeof startupPages)[],
} as const
type SwitchKey =
  | 'lyricsCentered'
  | 'lyricsBold'
  | 'lyricsBlur'
  | 'lyricsLift'
  | 'wordLyrics'
  | 'simulateWordLyrics'
  | 'preferMaster'
  | 'sourceAliases'
  | 'showCovers'
  | 'autoPlay'
  | 'rememberProgress'
  | 'clearPlayed'
export type Preferences = { [K in keyof typeof choices]: (typeof choices)[K][number] } & Record<
  SwitchKey,
  boolean
>
const sharedFields = [
  'localLyricMode',
  'startup',
  'lyricsLift',
  'wordLyrics',
  'simulateWordLyrics',
  'preferMaster',
  'sourceAliases',
  'rememberProgress',
  'clearPlayed',
] as const satisfies readonly (keyof Preferences)[]
export type SharedPreferences = Partial<Pick<Preferences, (typeof sharedFields)[number]>>
const defaults: Preferences = {
  localLyricMode: 'words',
  theme: 'auto',
  playerTheme: 'system',
  coverStyle: 'default',
  badge: 'compact',
  startup: '/',
  lyricsCentered: false,
  lyricsBold: false,
  lyricsBlur: false,
  lyricsLift: true,
  wordLyrics: true,
  simulateWordLyrics: false,
  preferMaster: false,
  sourceAliases: false,
  showCovers: true,
  autoPlay: false,
  rememberProgress: true,
  clearPlayed: false,
}
// 本机偏好与共享偏好的冷启动缓存共用原有键，保留升级前的设备设置。
const key = 'melora:preferences:v1'
function read(): Preferences {
  try {
    return normalize(JSON.parse(localStorage.getItem(key) || '{}'))
  } catch {
    return { ...defaults }
  }
}
function selectPreferences(parsed: Partial<Preferences>, fields: readonly (keyof Preferences)[]) {
  const result: Partial<Preferences> = {}
  for (const field of fields) {
    const value = parsed?.[field]
    const valid =
      field in choices
        ? typeof value === 'string' &&
          (choices[field as keyof typeof choices] as readonly string[]).includes(value)
        : typeof value === 'boolean'
    if (valid) Object.assign(result, { [field]: value })
  }
  return result
}
const fields = Object.keys(defaults) as (keyof Preferences)[]
function normalize(parsed: Partial<Preferences>): Preferences {
  return { ...defaults, ...selectPreferences(parsed, fields) }
}
export function sharedPreferences(parsed: Partial<Preferences>): SharedPreferences {
  return selectPreferences(parsed, sharedFields)
}
let current = read()
const listeners = new Set<() => void>()
function subscribe(fn: () => void) {
  listeners.add(fn)
  return () => {
    listeners.delete(fn)
  }
}
export const getPreferences = () => current
export function usePreference<K extends keyof Preferences>(field: K) {
  return useSyncExternalStore(subscribe, () => current[field])
}
let onEdit: ((patch: SharedPreferences) => void) | undefined
export function listenPreferenceEdits(listener?: typeof onEdit) {
  onEdit = listener
}
export function setPreference<K extends keyof Preferences>(field: K, value: Preferences[K]) {
  const patch = { [field]: value }
  const shared = sharedPreferences(patch)
  if (Object.keys(shared).length) onEdit?.(shared)
  return applyPreferences(patch)
}
export function applyPreferences(values: Partial<Preferences>) {
  current = normalize({ ...current, ...values })
  listeners.forEach((fn) => fn())
  try {
    localStorage.setItem(key, JSON.stringify(current))
    return true
  } catch {
    return false
  }
}

// 宿主外观仅用于本次运行的“跟随系统”，不写入用户偏好及同步记录。
let hostTheme: 'light' | 'dark' | undefined
export function setHostTheme(theme: typeof hostTheme) {
  if (hostTheme === theme) return
  hostTheme = theme
  listeners.forEach((fn) => fn())
}

export function startPreferences() {
  const dark = window.matchMedia('(prefers-color-scheme: dark)')
  const apply = () => {
    const systemTheme = hostTheme ?? (dark.matches ? 'dark' : 'light')
    const theme = current.theme === 'auto' ? systemTheme : current.theme
    const root = document.documentElement
    const mode = current.playerTheme
    const playerTheme = mode === 'system' ? systemTheme : mode === 'auto' ? theme : mode
    if (root.dataset.theme === theme && root.dataset.playerTheme === playerTheme) return
    root.dataset.theme = theme
    root.dataset.playerTheme = playerTheme
    syncDocumentTheme()
  }
  const reload = (event: StorageEvent) => {
    if (event.key !== key && event.key !== null) return
    current = read()
    listeners.forEach((fn) => fn())
  }
  apply()
  const off = subscribe(apply)
  dark.addEventListener('change', apply)
  window.addEventListener('storage', reload)
  return () => {
    off()
    dark.removeEventListener('change', apply)
    window.removeEventListener('storage', reload)
  }
}

// 仅处理冷启动的首页。站内点击排行榜和外部深链保留原来的目的地。
export function startupURL(url: Pick<Location, 'pathname' | 'search' | 'hash'>) {
  return url.pathname === appURL('/') && !url.search && !url.hash && current.startup !== '/'
    ? appURL(current.startup)
    : null
}
