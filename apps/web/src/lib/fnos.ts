import type { TrimApp } from '@trimjs/web-app'
import { useSyncExternalStore } from 'react'
import { setHostTheme } from './preferences'

let host: TrimApp | undefined
const listeners = new Set<() => void>()
function subscribe(listener: () => void) {
  listeners.add(listener)
  return () => listeners.delete(listener)
}
function publish(sdk?: TrimApp) {
  host = sdk
  listeners.forEach((listener) => listener())
}
export function useFnosHost() {
  return useSyncExternalStore(subscribe, () => !!host)
}

function versionAtLeast(version: string | undefined, minor: number) {
  if (typeof version !== 'string') return false
  const [major, current] = version.split('.').map(Number)
  return major > 1 || (major === 1 && current >= minor)
}

// 仅由统一网关入口启动。与 TrimApp 使用相同的版本标记，在首帧前为原生菜单留位。
// UA 只决定布局，系统操作必须等待 SDK 完成宿主握手。
export function startFnos() {
  const root = document.documentElement
  const version = navigator.userAgent.match(/\bFNAppVer\/([\d.]+)/)?.[1]
  if (versionAtLeast(version, 36)) root.dataset.fnosMobile = 'custom'
  let stopped = false
  let revision = 0
  let sdk: TrimApp | undefined
  const themeChanged = (theme: unknown) => {
    if (stopped || (theme !== 'dark' && theme !== 'light')) return
    revision++
    setHostTheme(theme)
  }
  async function refresh() {
    if (!sdk || stopped || document.hidden) return
    const request = ++revision
    try {
      const config = await sdk.getPlatformConfig()
      if (stopped || request !== revision) return
      const appVersion = config.appVersion || version
      if (!sdk.isWeb && versionAtLeast(appVersion, 36)) root.dataset.fnosMobile = 'custom'
      themeChanged(config.theme)
      if (host !== sdk && (sdk.isWeb || versionAtLeast(appVersion, 34))) publish(sdk)
    } catch {
      // 旧宿主或暂时断开时保留当前外观与手动目录选择。
    }
  }
  async function connect() {
    const { TrimApp } = await import('@trimjs/web-app')
    if (stopped) return
    const app = new TrimApp()
    await app.ready()
    if (stopped || app.isStandaloneWeb) return
    sdk = app
    document.addEventListener('visibilitychange', refresh)
    window.addEventListener('pageshow', onPageShow)
    await refresh()
    if (!stopped && app.isWeb) await app.$on('os/theme', themeChanged)
  }
  function onPageShow(event: PageTransitionEvent) {
    if (event.persisted) void refresh()
  }
  // SDK 探测不得阻塞界面挂载，普通浏览器直接访问网关也可正常使用。
  void connect().catch(() => {})
  return () => {
    stopped = true
    document.removeEventListener('visibilitychange', refresh)
    window.removeEventListener('pageshow', onPageShow)
    if (sdk?.isWeb) void sdk.$off('os/theme', themeChanged).catch(() => {})
    delete root.dataset.fnosMobile
    publish()
    setHostTheme(undefined)
  }
}

function requireHost() {
  if (!host) throw new Error('请在飞牛中打开乐屿')
  return host
}

export async function openFnosSettings() {
  await requireHost().openAppSetting()
}

export async function showFnosFileDetails(path: string) {
  await requireHost().showFileDetails([path])
}
