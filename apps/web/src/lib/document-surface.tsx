import { useLayoutEffect } from 'react'
import { matchRoutes } from 'react-router'
import { installImmersiveFrameSurface } from './immersive-frame-surface'

// 与实际客户端Route共用匹配语义，包含大小写、末尾斜杠与已编码的合法路径。
export function isImmersivePath(pathname: string, basename = '/') {
  return !!matchRoutes([{ path: '/now-playing' }], { pathname }, basename)
}

// 浏览器只有一个 theme-color，跟随当前页面上沿。直接读色板的内联值，不做布局测量。
export function syncDocumentTheme(doc: Document = document) {
  const meta = doc.head.querySelector<HTMLMetaElement>('meta[name="theme-color"]:not([media])')
  if (!meta) return
  const { theme, playerTheme, meloraSurface } = doc.documentElement.dataset
  let color = theme === 'dark' ? '#15171c' : '#f4f5f7'
  if (meloraSurface === 'immersive') {
    const light = playerTheme === 'light'
    const canvas = doc.querySelector<HTMLElement>('.player-immersive .ambient-canvas')
    color =
      canvas?.style.getPropertyValue(light ? '--ambient-light-top' : '--ambient-dark-top') ||
      (light ? '#fafbfe' : '#171a1e')
  }
  if (meta.content !== color) meta.content = color
  doc.head.querySelector('meta[name="theme-color"][media]')?.remove()
}

export function setDocumentSurface(immersive: boolean, doc: Document = document) {
  doc.documentElement.dataset.meloraSurface = immersive ? 'immersive' : 'page'
  syncDocumentTheme(doc)
}

// 由 App 持有，不跟播放器进度重渲染；路由、鉴权和 ErrorBoundary 统一管理生命周期。
export function DocumentSurface({ immersive }: { immersive: boolean }) {
  useLayoutEffect(() => {
    setDocumentSurface(immersive)
    const restoreFrame = immersive ? installImmersiveFrameSurface() : () => {}
    return () => {
      try {
        restoreFrame()
      } finally {
        setDocumentSurface(false)
      }
    }
  }, [immersive])
  return null
}
