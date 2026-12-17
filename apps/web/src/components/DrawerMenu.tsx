import { createContext, useContext } from 'react'
import { Menu } from 'lucide-react'
import { ChromeBackdrop } from './ChromeBackdrop'

export const DrawerContext = createContext<{ open: boolean; show: () => void } | null>(null)

export function DrawerMenu() {
  const drawer = useContext(DrawerContext)
  if (!drawer) return null
  return (
    <button
      type="button"
      className="drawer-menu"
      aria-label="打开侧栏"
      aria-controls="app-navigation"
      aria-expanded={drawer.open}
      onClick={drawer.show}
    >
      <Menu size={22} aria-hidden="true" />
    </button>
  )
}

// 发现、听书、我的列表没有常驻工具条，直接复用页面标题。
export function DrawerHeading({ title }: { title: string }) {
  const drawer = useContext(DrawerContext)
  return drawer ? (
    <header className="drawer-heading chrome-strip">
      <DrawerMenu />
      <h1>{title}</h1>
      <ChromeBackdrop />
    </header>
  ) : (
    <h1 className="sr-only">{title}</h1>
  )
}
