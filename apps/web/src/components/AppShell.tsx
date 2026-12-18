import { BrandMark } from './BrandMark'
import { DrawerContext } from './DrawerMenu'
import { useDrawerSwipe } from './useDrawerSwipe'
import { Suspense, useCallback, useEffect, useLayoutEffect, useRef, useState, type MouseEvent } from 'react'
import {
  ChartNoAxesColumn,
  Compass,
  ListMusic,
  Headphones,
  HardDrive,
  Heart,
  Download,
  Search,
  Settings,
} from 'lucide-react'
import { Link, NavLink, Outlet, useLocation, useNavigate } from 'react-router'
import { LoadingSurface, ProviderNamesProvider } from './UI'
import { MiniPlayer } from './Player'
import { ScrollEdgeControls } from './ScrollEdgeControls'
import { useServerDownloads } from '../lib/api'
import { startupPages, usePreference } from '../lib/preferences'
import { appURL } from '../lib/base'
import '../practical-ui.css'
import './Tablet.css'
import './FnosMobile.css'
const navigation = [
  ['/search', '搜索', Search],
  ['/', '排行榜', ChartNoAxesColumn],
  ['/discover', '发现', Compass],
  ['/playlists', '歌单', ListMusic],
  ['/audiobooks', '听书', Headphones],
  ['/local-music', '本地歌曲', HardDrive],
  ['/library', '我的列表', Heart],
  ['/downloads', '下载任务', Download],
  ['/settings', '设置', Settings],
] as const
const narrowScreen = '(width < 800px)'
type DrawerReturnFocus = 'menu' | 'main' | 'search'

function plainClick(event: MouseEvent<HTMLAnchorElement>) {
  return event.button === 0 && !event.ctrlKey && !event.metaKey && !event.shiftKey && !event.altKey
}

function scrollDrawerLinkIntoView(link: HTMLElement) {
  const list = link.parentElement
  if (!list) return
  // 常规屏滚动导航列表，矮屏由侧栏容器整体滚动。
  const scrollBox = list.scrollHeight > list.clientHeight ? list : list.parentElement
  if (!scrollBox || scrollBox.scrollHeight <= scrollBox.clientHeight) return
  const row = link.getBoundingClientRect()
  const viewport = scrollBox.getBoundingClientRect()
  if (row.top < viewport.top) scrollBox.scrollTop += row.top - viewport.top
  else if (row.bottom > viewport.bottom) scrollBox.scrollTop += row.bottom - viewport.bottom
}

export function AppShell({ localMusicEnabled = true }: { localMusicEnabled?: boolean }) {
  const shell = useRef<HTMLDivElement>(null)
  const [compact, setCompact] = useState(() => window.matchMedia?.(narrowScreen).matches ?? false)
  const mainRef = useRef<HTMLElement>(null)
  const playlistScroll = useRef({ search: '', top: 0 })
  const nav = useNavigate()
  const location = useLocation()
  const serverDownloads = useServerDownloads()
  const home = usePreference('startup')
  const drawerEntry = location.state?.navigationDrawer === true
  const open = compact && drawerEntry
  const wasOpen = useRef<boolean | null>(null)
  const returnFocus = useRef<DrawerReturnFocus>(open ? 'main' : 'menu')
  const changeDrawer = useCallback(
    (next: boolean, focus: DrawerReturnFocus = 'menu') => {
      if (!compact || next === open) return
      returnFocus.current = focus
      // 抽屉占用一条同址历史，系统返回只关抽屉；导航到新页面时替换这一条。
      if (next)
        nav(
          { pathname: location.pathname, search: location.search, hash: location.hash },
          { state: { ...location.state, navigationDrawer: true, focusSearch: false } },
        )
      else nav(-1)
    },
    [compact, open, nav, location],
  )
  useDrawerSwipe(shell, compact, open, (next) => changeDrawer(next, 'main'))
  useLayoutEffect(() => {
    const media = window.matchMedia?.(narrowScreen)
    if (!media) return
    const update = () => setCompact(media.matches)
    media.addEventListener('change', update)
    return () => media.removeEventListener('change', update)
  }, [])
  useLayoutEffect(() => {
    if (!compact && drawerEntry) nav(-1)
    if (open && !wasOpen.current) {
      const menu = shell.current?.querySelector<HTMLElement>(
        '.main-nav a.active, .main-nav a[aria-current="page"]',
      )
      const link = menu ?? shell.current?.querySelector<HTMLElement>('.main-nav a')
      if (link) {
        // 刷新恢复侧栏时只滚到当前项，避免首次渲染触发键盘焦点框。
        if (wasOpen.current === false) link.focus({ preventScroll: true })
        scrollDrawerLinkIntoView(link)
      }
    } else if (!open && wasOpen.current) {
      if (compact && !document.querySelector('dialog[open]')) {
        const main = mainRef.current
        // 触摸收起将焦点放回正文；显式键盘导航仍回到菜单或搜索框。
        const destination =
          returnFocus.current === 'search'
            ? document.getElementById('search-query')
            : returnFocus.current === 'menu'
              ? main?.querySelector<HTMLElement>('.drawer-menu')
              : main
        ;(destination || main)?.focus({ preventScroll: true })
      }
      returnFocus.current = 'menu'
    }
    wasOpen.current = open
  }, [compact, drawerEntry, open, nav])
  const playlistSearch = location.pathname === '/playlists' ? location.search : null
  useEffect(() => {
    function shortcut(event: KeyboardEvent) {
      if (open && event.key === 'Escape' && !document.querySelector('dialog[open]')) {
        event.preventDefault()
        changeDrawer(false)
        return
      }
      if (
        !(event.ctrlKey || event.metaKey) ||
        event.key.toLowerCase() !== 'k' ||
        document.querySelector('dialog[open]')
      )
        return
      event.preventDefault()
      if (location.pathname === '/search') {
        if (open) changeDrawer(false, 'search')
        else document.getElementById('search-query')?.focus()
      } else nav('/search', { replace: open, state: { focusSearch: true } })
    }
    document.addEventListener('keydown', shortcut)
    return () => document.removeEventListener('keydown', shortcut)
  }, [location.pathname, nav, open, changeDrawer])
  useLayoutEffect(() => {
    const main = mainRef.current!
    // 从歌单详情回到已加载的长列表时，保留原阅读位置。
    if (playlistSearch !== null) {
      const top = playlistScroll.current.search === playlistSearch ? playlistScroll.current.top : 0
      main.scrollTo(0, top)
      playlistScroll.current = { search: playlistSearch, top }
      const save = () => {
        playlistScroll.current.top = main.scrollTop
      }
      main.addEventListener('scroll', save, { passive: true })
      return () => main.removeEventListener('scroll', save)
    }
    if (!location.pathname.startsWith('/playlists/')) playlistScroll.current.top = 0
    main.scrollTo(0, 0)
  }, [location.pathname, playlistSearch])
  return (
    <div ref={shell} className="app-shell practical-shell" data-drawer-open={open}>
      <a
        inert={open}
        className="skip-link"
        href={appURL(location.pathname + location.search) + '#main-content'}
      >
        跳到主要内容
      </a>
      <div className="drawer-track">
        <header
          className="app-header"
          id="app-navigation"
          onClickCapture={(event) => {
            if (open) returnFocus.current = event.detail > 0 ? 'main' : 'menu'
          }}
          inert={compact && !open}
          aria-hidden={(compact && !open) || undefined}
        >
          <div className="side-column">
            <div className="brand-group">
              <Link
                to={home}
                replace={open}
                className="brand"
                aria-label={`乐屿 Melora 首页，${startupPages[home]}`}
                onClick={(event) => {
                  if (!plainClick(event)) return
                  // 收藏、最近等二级页与「我的列表」共用路径，点首页应退出二级页。
                  const libraryTab = home === '/library' && new URLSearchParams(location.search).get('tab')
                  if (location.pathname !== home || libraryTab) {
                    if (home === '/playlists') playlistScroll.current.top = 0
                    return
                  }
                  event.preventDefault()
                  if (open) changeDrawer(false, returnFocus.current)
                  const reduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches
                  mainRef.current?.scrollTo({ top: 0, behavior: reduced ? 'auto' : 'smooth' })
                }}
              >
                <span className="brand-symbol">
                  <BrandMark size={22} />
                </span>
                <span>
                  乐屿<span className="brand-en">Melora</span>
                </span>
              </Link>
            </div>
            <nav className="main-nav" aria-label="主导航">
              {navigation.map(([path, name, Icon]) =>
                (!serverDownloads && path === '/downloads') ||
                (!localMusicEnabled && path === '/local-music') ? null : (
                  <NavLink
                    key={path}
                    to={path}
                    replace={open}
                    end={path === '/'}
                    data-tooltip={name}
                    aria-label={name}
                    onClick={(event) => {
                      if (!plainClick(event)) return
                      const samePage = location.pathname === path
                      if (samePage && path === '/search') {
                        event.preventDefault()
                        if (open) changeDrawer(false, 'search')
                        else document.getElementById('search-query')?.focus()
                      } else if (open && samePage && !location.search && !location.hash) {
                        event.preventDefault()
                        changeDrawer(false, returnFocus.current)
                      }
                    }}
                    className={({ isActive }) =>
                      isActive || (path === '/' && location.pathname.startsWith('/charts/')) ? 'active' : ''
                    }
                  >
                    <span className="nav-symbol" aria-hidden="true">
                      <Icon size={19} />
                    </span>
                    <span className="nav-name">{name}</span>
                  </NavLink>
                ),
              )}
            </nav>
          </div>
        </header>
        <main inert={open} ref={mainRef} id="main-content" className="main-content" tabIndex={-1}>
          <div className="content-inner">
            <DrawerContext.Provider value={compact ? { open, show: () => changeDrawer(true) } : null}>
              <ProviderNamesProvider>
                <Suspense fallback={<LoadingSurface label="正在加载页面…" />}>
                  <Outlet />
                </Suspense>
              </ProviderNamesProvider>
            </DrawerContext.Provider>
          </div>
        </main>
        {compact && (
          <button
            type="button"
            className="drawer-dismiss"
            disabled={!open}
            aria-hidden={!open || undefined}
            aria-label="关闭侧栏"
            onClick={(event) => changeDrawer(false, event.detail > 0 ? 'main' : 'menu')}
          />
        )}
      </div>
      <ScrollEdgeControls target={mainRef} />
      <MiniPlayer compact={compact} />
    </div>
  )
}
