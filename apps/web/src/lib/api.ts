import { keepPreviousData, QueryClient, useQuery } from '@tanstack/react-query'
import { createContext, createElement, useContext, useSyncExternalStore, type ReactNode } from 'react'
import { notify } from '../stores/ui'
import { apiURL, appBasePath } from './base'
import { currentDataGeneration, validDataIdentity } from './data-identity'
import type { DownloadMode, Session } from './types'

const bookListTime = 15 * 60_000
const stableCatalog = /^\/(?:audiobooks|charts|playlists|playlist-categories)(?:[?/]|$)/
const changingCatalog = /^\/(?:search|recommendations|discovery)(?:[?/]|$)/
const isCatalog = (path: string) => stableCatalog.test(path) || changingCatalog.test(path)
function catalogMayRefetch({
  state: { error, errorUpdatedAt },
}: {
  state: { error: Error | null; errorUpdatedAt: number }
}) {
  const now = Date.now()
  return (
    !(bookAlbumUnavailable(error) && errorUpdatedAt + bookListTime > now) &&
    !(error instanceof APIError && (error.catalogRetryAt ?? 0) > now)
  )
}

export const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: ({ queryKey: [path] }) => {
        if (typeof path !== 'string') return 30_000
        if (path.startsWith('/audiobooks/')) return bookListTime
        return stableCatalog.test(path) ? 120_000 : 30_000
      },
      retry: (count, error) =>
        count < 1 &&
        !bookAlbumUnavailable(error) &&
        !(error instanceof APIError && error.catalogRetryAt !== undefined),
      retryOnMount: catalogMayRefetch,
      refetchOnMount: catalogMayRefetch,
      refetchOnReconnect: catalogMayRefetch,
      refetchOnWindowFocus: false,
    },
  },
})
function gatewaySessionLost(message: string) {
  void queryClient.cancelQueries({ predicate: (query) => query.queryKey[0] !== '/auth/session' })
  queryClient.removeQueries({ predicate: (query) => query.queryKey[0] !== '/auth/session' })
  queryClient.setQueryData(['/auth/session'], {
    authenticated: false,
    required: false,
    authMode: 'fnos',
    error: message,
  })
}
export interface PlaybackFailure {
  stage: 'catalog' | 'resolve'
  attempts: number
  autoSwitch?: boolean
}
function playbackFailure(path: string, headers: Headers): PlaybackFailure | undefined {
  if (!/^\/tracks\/[^/]+\/(play-info|play)(\?|$)/.test(path)) return
  const stage = headers.get('X-Melora-Resolve-Stage')
  const count = headers.get('X-Melora-Resolve-Attempts')
  if ((stage !== 'catalog' && stage !== 'resolve') || count === null || !/^[0-3]$/.test(count)) return
  const mode = headers.get('X-Melora-Auto-Switch')
  return {
    stage,
    attempts: Number(count),
    ...(mode === 'true' || mode === 'false' ? { autoSwitch: mode === 'true' } : {}),
  }
}
export class APIError extends Error {
  constructor(
    message: string,
    public status: number,
    public code: string,
    public resolution?: PlaybackFailure,
    public readonly catalogRetryAt?: number,
    public readonly catalogLimitTitle?: string,
  ) {
    super(message)
    this.name = 'APIError'
  }
}

export function bookAlbumUnavailable(error: unknown) {
  if (!(error instanceof APIError)) return
  if (error.status === 404 && error.code === 'book_album_missing') return 'missing'
  if (error.status === 422 && error.code === 'book_album_restricted') return 'restricted'
}

function catalogRetryAt(response: Response, code: string, message: string) {
  // Go 目录还会将限流包成通用 502，保留原始错误码供调用者显示。
  if (
    response.status !== 429 &&
    code !== 'catalog_rate_limited' &&
    code !== 'rate_limited' &&
    !(code === 'catalog_unavailable' && message.includes('目录请求频率受限'))
  )
    return
  const value = response.headers.get('Retry-After')?.trim() || ''
  const now = Date.now()
  const delay = /^\d+$/.test(value) ? Number(value) * 1000 : Date.parse(value) - now
  return now + (Number.isNaN(delay) ? 60_000 : Math.min(600_000, Math.max(0, delay)))
}
interface GatewaySession {
  authenticated: boolean
  csrfToken?: string
  dataIdentity?: Session['dataIdentity']
}
async function gatewayCSRF(force: boolean, signal: AbortSignal, generation: string | null): Promise<string> {
  let session = force ? undefined : queryClient.getQueryData<GatewaySession>(['/auth/session'])
  if (!session?.csrfToken) {
    session = await request<GatewaySession>('/auth/session', {}, signal)
    signal.throwIfAborted()
    queryClient.setQueryData(['/auth/session'], session)
  }
  if (!session.authenticated) {
    gatewaySessionLost('请使用飞牛管理员账号重新登录。')
    throw new APIError('飞牛管理员会话已失效，请重新打开应用。', 401, 'fnos_identity_required')
  }
  if (generation && validDataIdentity(session.dataIdentity) && session.dataIdentity.generation !== generation)
    throw new APIError('资料库已切换，请重新操作。', 409, 'data_identity_changed')
  if (!session.csrfToken)
    throw new APIError('无法取得写操作校验信息，请关闭并重新打开应用。', 403, 'csrf_unavailable')
  return session.csrfToken
}
export async function api<T>(
  path: string,
  {
    signal: owner,
    timeoutMs = 15_000,
    readResponse,
    ...init
  }: RequestInit & { timeoutMs?: number; readResponse?: (response: Response) => Promise<T> } = {},
): Promise<T> {
  // Strict Mode 会同步卸载后重新订阅。先让已作废的目录读取收到取消信号。
  if (owner && (init.method || 'GET').toUpperCase() === 'GET' && isCatalog(path)) await Promise.resolve()
  owner?.throwIfAborted()
  const controller = new AbortController()
  const cancel = () => controller.abort(owner?.reason)
  owner?.addEventListener('abort', cancel, { once: true })
  const timer = setTimeout(() => controller.abort(new DOMException('请求超时', 'TimeoutError')), timeoutMs)
  try {
    return await request<T>(path, init, controller.signal, undefined, readResponse)
  } finally {
    clearTimeout(timer)
    owner?.removeEventListener('abort', cancel)
  }
}
async function request<T>(
  path: string,
  init: RequestInit,
  signal: AbortSignal,
  csrfRetry?: { generation: string | null },
  readResponse?: (response: Response) => Promise<T>,
): Promise<T> {
  signal.throwIfAborted()
  const method = (init.method || 'GET').toUpperCase()
  const mutation = !['GET', 'HEAD', 'OPTIONS'].includes(method)
  const gatewayWrite = appBasePath && mutation
  const generation = gatewayWrite ? (csrfRetry ? csrfRetry.generation : currentDataGeneration()) : null
  const headers = new Headers(init.headers)
  if (init.body && !(init.body instanceof FormData) && !headers.has('Content-Type'))
    headers.set('Content-Type', 'application/json')
  if (method === 'GET') headers.set('X-Melora-Origin', window.location.origin)
  if (gatewayWrite) {
    headers.set('X-Melora-CSRF', await gatewayCSRF(false, signal, generation))
    signal.throwIfAborted()
  }
  let response: Response
  try {
    response = await fetch(apiURL(path), {
      credentials: 'same-origin',
      ...init,
      headers,
      signal,
    })
  } catch (error) {
    if (signal.aborted && signal.reason?.name !== 'TimeoutError') signal.throwIfAborted()
    if (error instanceof DOMException && error.name === 'AbortError') throw error
    throw new APIError('无法连接服务，请稍后重试。', 0, 'NETWORK_ERROR')
  }
  signal.throwIfAborted()
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    signal.throwIfAborted()
    if (gatewayWrite && !csrfRetry && response.status === 403 && body?.error?.code === 'csrf_rejected') {
      // 校验失败在写入前返回，允许更新会话后最多重发一次，不重复成功写操作。
      await gatewayCSRF(true, signal, generation)
      return request<T>(path, init, signal, { generation }, readResponse)
    }
    if (
      appBasePath &&
      (response.status === 401 ||
        (response.status === 403 && (!body?.error?.code || String(body.error.code).startsWith('fnos_'))))
    ) {
      gatewaySessionLost(body?.error?.message || '请使用飞牛管理员账号重新登录。')
    }
    if (!appBasePath && response.status === 401 && path !== '/auth/session')
      void queryClient.invalidateQueries({ queryKey: ['/auth/session'] })
    const message =
      typeof body?.error?.message === 'string' && body.error.message
        ? body.error.message
        : `请求失败（${response.status}）`
    const code = body?.error?.code || 'REQUEST_FAILED'
    const limit = code === 'catalog_rate_limited' ? response.headers.get('X-Melora-Catalog-Limit') : null
    const limitTitle =
      limit === 'local' ? '乐屿目录请求较多' : limit === 'upstream' ? '上游平台暂时限制目录请求' : undefined
    throw new APIError(
      limitTitle ? limitTitle + '，请稍后重试' : message,
      response.status,
      code,
      playbackFailure(path, response.headers),
      method === 'GET' && isCatalog(path) ? catalogRetryAt(response, code, message) : undefined,
      limitTitle,
    )
  }
  if (readResponse) return readResponse(response)
  if (response.status === 204) return undefined as T
  if (!response.headers.get('Content-Type')?.includes('application/json')) {
    if (appBasePath) gatewaySessionLost('飞牛登录已失效或网关尚未就绪，请重新打开应用。')
    throw new APIError(
      appBasePath
        ? '飞牛登录已失效或网关尚未就绪，请回到飞牛桌面重新打开乐屿。'
        : '服务未返回有效的 JSON，请检查后端是否正常启动。',
      response.status,
      'INVALID_API_RESPONSE',
    )
  }
  const result = (await response.json()) as T
  signal.throwIfAborted()
  if (method === 'GET' && /^\/(charts|playlists|search)(?:[?\/]|$)/.test(path)) {
    const unavailable = [
      ...new Set(
        (response.headers.get('X-Melora-Unavailable-Sources') || '')
          .slice(0, 256)
          .split(',')
          .map((id) => id.trim())
          .filter((id) => ['wy', 'tx', 'kw', 'kg', 'mg'].includes(id)),
      ),
    ]
    const issues: Record<string, CatalogIssueCode> = {}
    const rawIssues = response.headers.get('X-Melora-Catalog-Issues') || ''
    // 可选、能力级诊断：只接受有界白名单；不把任意响应文本/URL放进提示。
    if (rawIssues.length <= 512) {
      for (const pair of rawIssues.split(',').slice(0, 10)) {
        const [source, code, extra] = pair.split('=')
        if (
          source &&
          code &&
          extra === undefined &&
          unavailable.includes(source) &&
          catalogIssueCodes.has(code as CatalogIssueCode) &&
          !Object.hasOwn(issues, source)
        )
          issues[source] = code as CatalogIssueCode
      }
    }
    queryClient.setQueryData(['catalog-warnings', path], unavailable)
    queryClient.setQueryData(['catalog-issues', path], issues)
    const more = response.headers.get('X-Melora-Has-More')
    queryClient.setQueryData(
      ['catalog-pagination', path],
      more === 'true' ? true : more === 'false' ? false : null,
    )
  }
  return result
}
export function useAPI<T>(path: string, enabled = true) {
  const query = useQuery<T>({
    queryKey: [path],
    queryFn: ({ signal }) => api<T>(path, { signal }),
    ...(path.startsWith('/audiobooks/') ? { gcTime: bookListTime } : {}),
    enabled,
    placeholderData: keepPreviousData,
    refetchInterval: appBasePath && path === '/auth/session' ? 30_000 : false,
    refetchIntervalInBackground: !!appBasePath && path === '/auth/session',
  })
  // 后台更新失败时保留内容，目录和下载等需要处理错误的界面可读取 backgroundError。
  return {
    ...query,
    error: query.data !== undefined ? null : query.error,
    backgroundError: query.data !== undefined ? query.error : null,
  }
}
// 仅用于用户主动刷新。首次加载失败由页面提供重试，一次操作涉及多个请求时只提示一次。
export async function refreshContent(
  ...queries: { refetch(): Promise<{ data: unknown; error: Error | null }> }[]
) {
  const results = await Promise.all(queries.map((query) => query.refetch()))
  const error = results.find((result) => result.data !== undefined && result.error)?.error
  if (!error) return
  const message =
    error instanceof APIError && error.code === 'NETWORK_ERROR'
      ? '暂时无法连接，已保留当前内容'
      : error.message
  notify(message, 'error')
}
export function send<T>(path: string, method: string, body?: unknown, owner?: AbortSignal) {
  return api<T>(path, {
    method,
    ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
    signal: owner,
  })
}
type EffectiveDownloadMode = DownloadMode | 'disabled'
type DownloadSession = { mode: EffectiveDownloadMode; serverDownloads: boolean }
const downloadSessions: Record<'server' | 'browser' | 'authorizedBrowser' | 'disabled', DownloadSession> = {
  server: { mode: 'server', serverDownloads: true },
  browser: { mode: 'browser', serverDownloads: false },
  authorizedBrowser: { mode: 'browser', serverDownloads: true },
  disabled: { mode: 'disabled', serverDownloads: false },
}
const DownloadContext = createContext<DownloadSession | undefined>(undefined)
const defaultDownloadSession = () => downloadSessions.server
const noSessionSubscription = () => () => undefined

export function sessionDownloadMode(session?: Session): EffectiveDownloadMode {
  if (session?.serverDownloads === false) return 'browser'
  const mode = session?.downloadMode
  if (mode === 'server' || mode === 'browser') return mode
  if (session?.serverDownloads === true) return 'browser'
  return session?.deployMode === 'cloud' ? 'disabled' : 'server'
}

export function sessionServerDownloads(session?: Session): boolean {
  return session?.serverDownloads ?? sessionDownloadMode(session) === 'server'
}

function downloadSession(session?: Session): DownloadSession {
  const mode = sessionDownloadMode(session)
  return mode === 'browser' && sessionServerDownloads(session)
    ? downloadSessions.authorizedBrowser
    : downloadSessions[mode]
}

const cachedDownloadSession = () => downloadSession(queryClient.getQueryData<Session>(['/auth/session']))
const subscribeCachedSession = (onStoreChange: () => void) => {
  const unsubscribe = queryClient.getQueryCache().subscribe((event) => {
    if (event.query.queryKey[0] === '/auth/session') onStoreChange()
  })
  if (queryClient.getQueryData(['/auth/session']) === undefined) {
    void queryClient
      .fetchQuery<Session>({
        queryKey: ['/auth/session'],
        queryFn: ({ signal }) => api<Session>('/auth/session', { signal }),
      })
      .catch(() => undefined)
  }
  return unsubscribe
}

// 应用内共享稳定的会话能力，单独挂载的组件才订阅缓存。
export function SessionProvider({ session, children }: { session?: Session; children: ReactNode }) {
  return createElement(DownloadContext.Provider, { value: downloadSession(session) }, children)
}

function useDownloadSession(): DownloadSession {
  const session = useContext(DownloadContext)
  const cached = useSyncExternalStore(
    session === undefined ? subscribeCachedSession : noSessionSubscription,
    session === undefined ? cachedDownloadSession : defaultDownloadSession,
    defaultDownloadSession,
  )
  return session ?? cached
}

export function useDownloadMode(): EffectiveDownloadMode {
  return useDownloadSession().mode
}

export function useServerDownloads(): boolean {
  return useDownloadSession().serverDownloads
}
export function invalidate(prefix: string) {
  return queryClient.invalidateQueries({ predicate: (query) => String(query.queryKey[0]).startsWith(prefix) })
}
export const idPath = (id: string) => encodeURIComponent(id)

export type CatalogIssueCode =
  | 'cancelled'
  | 'timeout'
  | 'unsupported'
  | 'invalid_response'
  | 'upstream_rejected'
  | 'access_restricted'
  | 'rate_limited'
  | 'upstream_unavailable'
const catalogIssueCodes = new Set<CatalogIssueCode>([
  'cancelled',
  'timeout',
  'unsupported',
  'invalid_response',
  'upstream_rejected',
  'access_restricted',
  'rate_limited',
  'upstream_unavailable',
])
export function useCatalogIssues(path: string) {
  return useQuery<Record<string, CatalogIssueCode>>({
    queryKey: ['catalog-issues', path],
    queryFn: () => ({}),
    enabled: false,
    initialData: {},
    staleTime: Infinity,
  }).data
}

export function useCatalogWarnings(path: string) {
  return useQuery<string[]>({
    queryKey: ['catalog-warnings', path],
    queryFn: () => [],
    enabled: false,
    initialData: [],
    staleTime: Infinity,
  }).data
}

// 服务端公开目录只接受 1–50 页。
export const MAX_CATALOG_PAGE = 50
export function catalogPage(value: string | null) {
  const page = Number(value)
  return Number.isSafeInteger(page) && page > 0 ? Math.min(MAX_CATALOG_PAGE, page) : 1
}

export function catalogHasMore(path: string) {
  return queryClient.getQueryData<boolean | null>(['catalog-pagination', path])
}
