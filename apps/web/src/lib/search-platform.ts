import { useAPI } from './api'
import type { Provider } from './types'

const key = 'melora:search-platform:v1'

// 只记住用户亲自选择的平台。歌手、专辑、听书跳转自带的来源仅对当前页面生效。
export function rememberSearchPlatform(id: string) {
  try {
    localStorage.setItem(key, id)
  } catch {
    // 禁用本地存储时，地址栏仍记录本次选择。
  }
}

export function useSearchPlatform(params: URLSearchParams) {
  let saved = 'all'
  try {
    const id = localStorage.getItem(key)
    if (id && /^(wy|tx|kw|kg|mg|demo)$/.test(id)) saved = id
  } catch {
    // 未选择时默认聚合。
  }
  const providers = useAPI<Provider[]>('/providers', saved !== 'all')
  if (params.get('type') === 'book') return 'kw'
  const explicit = params.get('source')
  if (explicit) return explicit
  return Array.isArray(providers.data) && !providers.data.some((item) => item.enabled && item.id === saved)
    ? 'all'
    : saved
}
