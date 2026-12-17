import { apiURL, assetURL } from '../lib/base'
import { normalizeCoverURL } from '../lib/cover'

export interface CoverProps {
  src?: string
  title?: string
  className?: string
  loading?: 'eager' | 'lazy'
  fetchPriority?: 'high' | 'low' | 'auto'
  onUnavailable?: () => void
}

export function Cover({
  src,
  title = '',
  className = '',
  loading = 'lazy',
  fetchPriority = 'auto',
  onUnavailable,
}: CoverProps) {
  const placeholder = assetURL('/covers/placeholder.svg')
  const normalized = normalizeCoverURL(src)
  // 列表封面优先由浏览器直连平台 CDN，避免把正常图片流量集中到 Melora；
  // 协议相对地址统一提升为 HTTPS，直连失败后才使用受限同源代理兜底。
  const target = normalized.startsWith('//') ? `https:${normalized}` : normalized
  const direct = target ? assetURL(target) : ''
  const proxied =
    target && /^https?:\/\//i.test(target) ? apiURL(`/covers?url=${encodeURIComponent(target)}`) : ''
  return (
    <span className={`cover ${className}`}>
      <img
        src={direct || placeholder}
        alt={title}
        width="400"
        height="400"
        decoding="async"
        loading={loading}
        fetchPriority={fetchPriority}
        referrerPolicy="no-referrer"
        onError={(event) => {
          const current = event.currentTarget.getAttribute('src') || ''
          // 直连失败才进入代理；代理或本地图片失败后落到占位图，且不重复赋值形成错误循环。
          if (proxied && current === direct) {
            event.currentTarget.setAttribute('src', proxied)
            return
          }
          if (current !== placeholder) {
            event.currentTarget.setAttribute('src', placeholder)
            onUnavailable?.()
          }
        }}
      />
    </span>
  )
}
