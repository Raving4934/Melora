import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { serviceWorkerPaths } from './pwa'

let pwa: typeof import('./pwa')
beforeEach(async () => {
  vi.resetModules()
  pwa = await import('./pwa')
})
afterEach(() => {
  vi.useRealTimers()
})

class Worker extends EventTarget {
  state: ServiceWorkerState = 'installed'
  postMessage = vi.fn()
  change(state: ServiceWorkerState) {
    this.state = state
    this.dispatchEvent(new Event('statechange'))
  }
  get value() {
    return this as unknown as ServiceWorker
  }
}

function environment(controlled = true) {
  const doc = document.implementation.createHTMLDocument('PWA fixture')
  doc.head.innerHTML =
    '<base href="https://nas.example/app/melora/"><meta name="melora-build" content="0123456789abcdef">'
  const current = new Worker()
  current.state = 'activated'
  const registration = Object.assign(new EventTarget(), {
    waiting: null as ServiceWorker | null,
    installing: null as ServiceWorker | null,
    update: vi.fn().mockResolvedValue(undefined),
  })
  const container = Object.assign(new EventTarget(), {
    controller: controlled ? current.value : null,
    register: vi.fn().mockResolvedValue(registration),
  })
  const reload = vi.fn()
  return {
    doc,
    current,
    registration,
    container,
    reload,
    options: { enabled: true, secure: true, container, doc, reload },
  }
}

it('从可信 base 标签推导 Service Worker 地址和作用域', () => {
  const doc = document.implementation.createHTMLDocument('PWA fixture')
  const base = doc.createElement('base')
  base.href = 'https://nas.example/app/melora/'
  doc.head.append(base)

  expect(serviceWorkerPaths(doc)).toEqual({
    scriptURL: 'https://nas.example/app/melora/sw.js',
    scope: '/app/melora/',
  })
})

it('安全生产环境以子路径 scope 注册 Service Worker', async () => {
  const env = environment()
  await pwa.registerPWA(env.options)
  expect(env.container.register).toHaveBeenCalledExactlyOnceWith('https://nas.example/app/melora/sw.js', {
    scope: '/app/melora/',
    updateViaCache: 'none',
  })
  expect(env.current.postMessage).toHaveBeenCalledWith({
    type: 'MELORA_CLIENT_BUILD',
    build: '0123456789abcdef',
  })
})

it('开发环境和非安全上下文不注册 Service Worker', async () => {
  const { container } = environment()

  await pwa.registerPWA({ enabled: false, secure: true, container })
  await pwa.registerPWA({ enabled: true, secure: false, container })

  expect(container.register).not.toHaveBeenCalled()
})

it('新 worker 等待用户确认，激活完成后才保存播放并刷新一次', async () => {
  const env = environment()
  const waiting = new Worker()
  env.registration.waiting = waiting.value
  await pwa.registerPWA(env.options)
  expect(pwa.getPWAUpdate()).toMatchObject({ available: true, applying: false })
  expect(waiting.postMessage).not.toHaveBeenCalled()
  expect(env.reload).not.toHaveBeenCalled()
  const save = vi.fn()
  const pending = pwa.applyPWAUpdate(save)
  await pwa.applyPWAUpdate(save)
  expect(waiting.postMessage).toHaveBeenCalledExactlyOnceWith({ type: 'MELORA_ACTIVATE' })
  expect(save).not.toHaveBeenCalled()
  waiting.change('activating')
  expect(env.reload).not.toHaveBeenCalled()
  waiting.change('activated')
  await pending
  expect(save).toHaveBeenCalledOnce()
  expect(env.reload).toHaveBeenCalledOnce()
  expect(save.mock.invocationCallOrder[0]).toBeLessThan(env.reload.mock.invocationCallOrder[0]!)
})

it('其他标签接管新 worker 只提示更新，本页保持播放直到自己确认', async () => {
  const env = environment()
  await pwa.registerPWA(env.options)
  env.container.controller = new Worker().value
  env.container.dispatchEvent(new Event('controllerchange'))
  expect(pwa.getPWAUpdate().available).toBe(true)
  expect(env.reload).not.toHaveBeenCalled()
  const save = vi.fn()
  await pwa.applyPWAUpdate(save)
  expect(save).toHaveBeenCalledOnce()
  expect(env.reload).toHaveBeenCalledOnce()
})

it('首次安装接管不提示升级，后续安装才提供更新', async () => {
  const env = environment(false)
  await pwa.registerPWA(env.options)
  env.container.controller = env.current.value
  env.container.dispatchEvent(new Event('controllerchange'))
  expect(pwa.getPWAUpdate().available).toBe(false)
  const next = new Worker()
  next.state = 'installing'
  env.registration.installing = next.value
  env.registration.dispatchEvent(new Event('updatefound'))
  next.change('installed')
  expect(pwa.getPWAUpdate().available).toBe(true)
  expect(env.reload).not.toHaveBeenCalled()
})

it.each(['redundant', 'timeout'])('激活 %s 时不暂停、不刷新，允许稍后重试', async (failure) => {
  vi.useFakeTimers()
  const env = environment()
  const waiting = new Worker()
  env.registration.waiting = waiting.value
  await pwa.registerPWA(env.options)
  const save = vi.fn()
  const pending = pwa.applyPWAUpdate(save)
  if (failure === 'redundant') waiting.change('redundant')
  else await vi.advanceTimersByTimeAsync(15_000)
  await pending
  expect(save).not.toHaveBeenCalled()
  expect(env.reload).not.toHaveBeenCalled()
  expect(pwa.getPWAUpdate()).toMatchObject({ available: true, applying: false, error: expect.any(String) })
})

it('worker 重启请求版本时再次回报，以保留本页仍需要的旧懒加载资源', async () => {
  const env = environment()
  await pwa.registerPWA(env.options)
  env.current.postMessage.mockClear()
  env.container.dispatchEvent(new MessageEvent('message', { data: { type: 'MELORA_REPORT_BUILD' } }))
  expect(env.current.postMessage).toHaveBeenCalledExactlyOnceWith({
    type: 'MELORA_CLIENT_BUILD',
    build: '0123456789abcdef',
  })
})
