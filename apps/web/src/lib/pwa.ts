type ServiceWorkerRegistrar = Pick<ServiceWorkerContainer, 'register' | 'controller' | 'addEventListener'>

type RegisterPWAOptions = {
  enabled?: boolean
  secure?: boolean
  container?: ServiceWorkerRegistrar
  doc?: Document
  reload?: () => void
}

type UpdateState = { available: boolean; applying: boolean; error: string | null }
let updateState: UpdateState = { available: false, applying: false, error: null }
const listeners = new Set<() => void>()
let applyUpdate: (() => Promise<void>) | undefined
let reloadPage: (() => void) | undefined

function setUpdateState(state: UpdateState) {
  updateState = state
  for (const listener of listeners) listener()
}

export const getPWAUpdate = () => updateState
export function subscribePWAUpdate(listener: () => void) {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

export async function applyPWAUpdate(beforeReload: () => void) {
  if (!applyUpdate || updateState.applying) return
  setUpdateState({ available: true, applying: true, error: null })
  try {
    await applyUpdate()
    // 仅确认过更新的页面保存会话并刷新；其他标签页继续使用其已缓存的旧资源。
    beforeReload()
    reloadPage?.()
  } catch {
    setUpdateState({ available: true, applying: false, error: '更新尚未就绪，请稍后重试。' })
  }
}

export function serviceWorkerPaths(doc: Document = document) {
  const base = new URL('./', doc.baseURI)
  return {
    scriptURL: new URL('sw.js', base).href,
    scope: base.pathname,
  }
}

function activate(worker: ServiceWorker): Promise<void> {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => finish(new Error('Worker activation timed out')), 15_000)
    function finish(error?: Error) {
      clearTimeout(timer)
      worker.removeEventListener('statechange', changed)
      if (error) reject(error)
      else resolve()
    }
    function changed() {
      if (worker.state === 'activated') finish()
      else if (worker.state === 'redundant') finish(new Error('Worker replaced'))
    }
    worker.addEventListener('statechange', changed)
    changed()
    if (worker.state === 'installed') worker.postMessage({ type: 'MELORA_ACTIVATE' })
  })
}

export async function registerPWA({
  enabled = import.meta.env.PROD,
  secure = typeof window !== 'undefined' && window.isSecureContext,
  container = typeof navigator !== 'undefined' && 'serviceWorker' in navigator
    ? navigator.serviceWorker
    : undefined,
  doc = document,
  reload = () => window.location.reload(),
}: RegisterPWAOptions = {}) {
  if (!enabled || !secure || !container) return
  const { scriptURL, scope } = serviceWorkerPaths(doc)
  try {
    const registration = await container.register(scriptURL, { scope, updateViaCache: 'none' })
    const build = doc.querySelector<HTMLMetaElement>('meta[name="melora-build"]')?.content
    const reportBuild = () => {
      if (build) container.controller?.postMessage({ type: 'MELORA_CLIENT_BUILD', build })
    }
    const offerUpdate = () => {
      if (!updateState.applying) setUpdateState({ available: true, applying: false, error: null })
    }
    reloadPage = reload
    applyUpdate = async () => {
      if (registration.waiting) await activate(registration.waiting)
    }
    let controlled = !!container.controller
    container.addEventListener('controllerchange', () => {
      reportBuild()
      // 首次接管不属于升级；其他标签已接受升级时，本页仍等待自己的确认。
      if (controlled) offerUpdate()
      controlled = true
    })
    container.addEventListener('message', (event: MessageEvent) => {
      if (event.data?.type === 'MELORA_REPORT_BUILD') reportBuild()
    })
    const observeInstall = () => {
      const worker = registration.installing
      if (!worker) return
      const changed = () => {
        if (worker.state === 'installed' && container.controller) offerUpdate()
      }
      worker.addEventListener('statechange', changed)
      changed()
    }
    registration.addEventListener('updatefound', observeInstall)
    observeInstall()
    if (registration.waiting) offerUpdate()
    reportBuild()
    doc.addEventListener('visibilitychange', () => {
      if (doc.visibilityState !== 'visible') return
      reportBuild()
      void registration.update().catch(() => undefined)
    })
    return registration
  } catch {
    // PWA 增强失败不能阻断音乐应用启动；浏览器仍可作为普通网页使用。
  }
}
