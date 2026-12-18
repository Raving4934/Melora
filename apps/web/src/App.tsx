import { getPreferences, startupURL, usePreference } from './lib/preferences'
import { startDav } from './lib/dav-sync'
import { BrandMark } from './components/BrandMark'
import { ClientDataBoundary } from './components/ClientDataBoundary'
import {
  Component,
  lazy,
  Suspense,
  useCallback,
  useEffect,
  useState,
  type FormEvent,
  type ReactNode,
} from 'react'
import { AlertCircle, Eye, EyeOff, LoaderCircle, LockKeyhole, UserRound } from 'lucide-react'
import { Link, Navigate, Route, Routes, useLocation } from 'react-router'
import { DocumentSurface, isImmersivePath } from './lib/document-surface'
import { readRememberedUsername, writeRememberedUsername } from './lib/login-prefs'
import { AppShell } from './components/AppShell'
import { Tooltips } from './components/Tooltips'
import { SourceSetupDialog } from './components/SourceSetupDialog'
import { NowPlaying } from './components/Player'
import { EmptyState, LoadingSurface, QueryState, Toast } from './components/UI'
import {
  SessionProvider,
  sessionDownloadMode,
  sessionServerDownloads,
  useAPI,
  send,
  invalidate,
  queryClient,
} from './lib/api'
import { SourceStateBootstrap } from './lib/source-state'
import type { Session } from './lib/types'
import { errorMessage } from './lib/format'
import { FnosFileLaunch } from './lib/fnos-file'
import './styles.css'
import { ChartsPage } from './pages/Leaderboard'
import { player } from './stores/player'
import { useUI } from './stores/ui'
import './login.css'

// 首页和常驻播放器同步可用，其余页面只在第一次进入时加载。
const browse = () => import('./pages/Browse')
const books = () => import('./pages/Audiobooks')
const ChartDetailPage = lazy(() => browse().then((m) => ({ default: m.ChartDetailPage })))
const DiscoverPage = lazy(() => browse().then((m) => ({ default: m.DiscoverPage })))
const RecommendationPage = lazy(() => browse().then((m) => ({ default: m.RecommendationPage })))
const NewTracksPage = lazy(() => browse().then((m) => ({ default: m.NewTracksPage })))
const PlaylistDetailPage = lazy(() => browse().then((m) => ({ default: m.PlaylistDetailPage })))
const AudioBooksPage = lazy(() => books().then((m) => ({ default: m.AudioBooksPage })))
const BookLibraryPage = lazy(() => books().then((m) => ({ default: m.BookLibraryPage })))
const BookRankPage = lazy(() => books().then((m) => ({ default: m.BookRankPage })))
const AudiobookAlbumPage = lazy(() => books().then((m) => ({ default: m.AudiobookAlbumPage })))
const MillionPlaylistsPage = lazy(() =>
  import('./pages/MillionPlaylists').then((m) => ({ default: m.MillionPlaylistsPage })),
)
const PlaylistsPage = lazy(() => import('./pages/Playlists').then((m) => ({ default: m.PlaylistsPage })))
const SearchPage = lazy(() => import('./pages/Search').then((m) => ({ default: m.SearchPage })))
const LocalMusicPage = lazy(() => import('./pages/LocalMusic').then((m) => ({ default: m.LocalMusicPage })))
const LibraryPage = lazy(() => import('./pages/Library').then((m) => ({ default: m.LibraryPage })))
const UserPlaylistPage = lazy(() =>
  import('./pages/UserPlaylist').then((m) => ({ default: m.UserPlaylistPage })),
)
const DownloadsPage = lazy(() => import('./pages/Downloads').then((m) => ({ default: m.DownloadsPage })))
const SettingsPage = lazy(() => import('./pages/Settings').then((m) => ({ default: m.SettingsPage })))
const AddToPlaylistDialog = lazy(() =>
  import('./components/UserPlaylists').then((m) => ({ default: m.AddToPlaylistDialog })),
)
const DownloadDialog = lazy(() =>
  import('./components/DownloadDialog').then((m) => ({ default: m.DownloadDialog })),
)
export class ErrorBoundary extends Component<{ children: ReactNode; resetKey?: string }, { error: boolean }> {
  state = { error: false }
  static getDerivedStateFromError() {
    return { error: true }
  }
  componentDidCatch(error: unknown, info: { componentStack?: string | null }) {
    console.error('页面渲染失败', error, info.componentStack)
  }
  componentDidUpdate(previous: Readonly<{ children: ReactNode; resetKey?: string }>) {
    if (this.state.error && previous.resetKey !== this.props.resetKey) this.setState({ error: false })
  }
  render() {
    return this.state.error ? (
      <>
        <DocumentSurface immersive={false} />
        <EmptyState
          title="页面遇到了一点问题"
          description="请刷新页面重试。已保存的收藏和下载不受影响。"
          action={
            <button className="button primary" onClick={() => window.location.reload()}>
              刷新页面
            </button>
          }
        />
      </>
    ) : (
      this.props.children
    )
  }
}
function SessionPending({ immersive }: { immersive: boolean }) {
  return (
    <main className={`session-pending${immersive ? ' app-boot-immersive' : ''}`} aria-busy="true">
      <LoadingSurface label="正在确认会话…" />
    </main>
  )
}

// 首次认证恢复偏好后才应用首页，避免先打开旧设备的首页再跳转。
function StartupRoute({ children }: { children: ReactNode }) {
  const location = useLocation()
  const [target] = useState(() =>
    location.key === 'default' && startupURL(window.location) ? getPreferences().startup : null,
  )
  return target && location.key === 'default' ? <Navigate to={target} replace /> : children
}

function LoginFrame({ children }: { children: ReactNode }) {
  return (
    <main className="login-page">
      <section className="login-brand" aria-hidden="true">
        <span className="login-brand-mark">
          <BrandMark size={30} />
        </span>
        <div className="login-brand-word">
          <strong>乐屿</strong>
          <span>MELORA</span>
        </div>
        <p>轻量、优雅的自托管音乐空间</p>
      </section>
      <section className="login-panel">{children}</section>
    </main>
  )
}

export default function App({ fileLaunch = null }: { fileLaunch?: string | null }) {
  const home = usePreference('startup')
  const session = useAPI<Session>('/auth/session')
  const location = useLocation()
  const loginRequired = !!session.data?.required && !session.data.authenticated
  const gatewayDenied = session.data?.authMode === 'fnos' && !session.data.authenticated
  const accessDenied = loginRequired || gatewayDenied
  const loginMethod = session.data?.loginMethod === 'password' ? 'password' : 'token'
  const localMusicEnabled = session.data?.localMusicEnabled !== false
  const downloadMode = sessionDownloadMode(session.data)
  const downloading = useUI((state) => !!state.downloadTracks)
  const addingToPlaylist = useUI((state) => !!state.playlistTracks)
  const immersiveRoute = isImmersivePath(location.pathname)
  const [pendingFile, setPendingFile] = useState(fileLaunch)
  const clearPendingFile = useCallback(() => setPendingFile(null), [])
  useEffect(() => {
    if (accessDenied) {
      clearPendingFile()
      void queryClient.cancelQueries({ predicate: (query) => query.queryKey[0] !== '/auth/session' })
      queryClient.removeQueries({ predicate: (query) => query.queryKey[0] !== '/auth/session' })
      player.stop()
      useUI.setState({
        downloadTracks: null,
        playlistTracks: null,
        sourceGate: null,
        toast: null,
      })
    }
  }, [accessDenied, clearPendingFile])
  return (
    <ErrorBoundary resetKey={location.key}>
      <DocumentSurface immersive={immersiveRoute && !accessDenied && !session.error} />
      {session.isPending ? (
        <SessionPending immersive={immersiveRoute} />
      ) : (
        <QueryState pending={false} error={session.error} retry={session.refetch}>
          {gatewayDenied ? (
            <EmptyState
              title="需要飞牛管理员身份"
              description={session.data?.error || '请回到飞牛桌面，使用管理员账号登录后重新打开乐屿。'}
              action={
                <a className="button primary" href="/" target="_top">
                  返回飞牛桌面
                </a>
              }
            />
          ) : loginRequired ? (
            <Login method={loginMethod} />
          ) : (
            <SessionProvider session={session.data}>
              <SourceStateBootstrap />
              <ClientDataBoundary
                session={session.data}
                fallback={<SessionPending immersive={immersiveRoute} />}
                resumeOnMount={fileLaunch === null}
              >
                {pendingFile !== null && session.data?.authMode === 'fnos' && session.data.authenticated && (
                  <FnosFileLaunch
                    path={pendingFile}
                    enabled={localMusicEnabled}
                    onHandled={clearPendingFile}
                  />
                )}
                <DavRuntime generation={session.data?.dataIdentity?.generation} />
                <StartupRoute>
                  <Routes>
                    <Route element={<AppShell localMusicEnabled={localMusicEnabled} />}>
                      <Route index element={<ChartsPage />} />
                      <Route path="charts/:id" element={<ChartDetailPage />} />
                      <Route path="discover" element={<DiscoverPage />} />
                      <Route
                        path="discover/daily"
                        element={<RecommendationPage key="daily" kind="daily" />}
                      />
                      <Route
                        path="discover/guess"
                        element={<RecommendationPage key="guess" kind="guess" />}
                      />
                      <Route path="discover/million" element={<MillionPlaylistsPage />} />
                      <Route path="discover/new-tracks" element={<NewTracksPage />} />
                      <Route path="playlists" element={<PlaylistsPage />} />
                      <Route path="playlists/:id" element={<PlaylistDetailPage />} />
                      <Route path="audiobooks" element={<AudioBooksPage />} />
                      <Route path="audiobooks/library" element={<BookLibraryPage />} />
                      <Route path="audiobooks/ranks/:tabId" element={<BookRankPage />} />
                      <Route path="audiobooks/albums/:id" element={<AudiobookAlbumPage />} />
                      <Route path="search" element={<SearchPage />} />
                      <Route
                        path="local-music"
                        element={
                          localMusicEnabled ? (
                            <LocalMusicPage />
                          ) : (
                            <Navigate to="/settings#local-music-settings" replace />
                          )
                        }
                      />
                      <Route path="library" element={<LibraryPage />} />
                      <Route path="library/playlists/:id" element={<UserPlaylistPage />} />
                      {sessionServerDownloads(session.data) && (
                        <Route path="downloads" element={<DownloadsPage />} />
                      )}
                      <Route
                        path="settings"
                        element={<SettingsPage canLogout={!!session.data?.required} />}
                      />
                      <Route
                        path="*"
                        element={
                          <EmptyState
                            title="这个音乐角落还不存在"
                            description="页面地址可能已经改变，回到首页继续听歌吧。"
                            action={
                              <Link className="button primary" to={home}>
                                回到首页
                              </Link>
                            }
                          />
                        }
                      />
                    </Route>
                    <Route path="now-playing" element={<NowPlaying />} />
                  </Routes>
                </StartupRoute>

                <Suspense fallback={null}>
                  {downloading && downloadMode !== 'disabled' && (
                    <DownloadDialog playerTheme={immersiveRoute} />
                  )}
                  {addingToPlaylist && <AddToPlaylistDialog />}
                </Suspense>
                <SourceSetupDialog />
              </ClientDataBoundary>
            </SessionProvider>
          )}
        </QueryState>
      )}
      <Tooltips />
      <Toast />
    </ErrorBoundary>
  )
}
function Login({ method }: { method: 'token' | 'password' }) {
  const [token, setToken] = useState('')
  const [username, setUsername] = useState(() => (method === 'password' ? readRememberedUsername() : ''))
  const [password, setPassword] = useState('')
  const [showPassword, setShowPassword] = useState(false)
  const [remember, setRemember] = useState(() => method === 'password' && !!readRememberedUsername())
  const [pending, setPending] = useState(false)
  const [error, setError] = useState('')
  const submit = async (event: FormEvent) => {
    event.preventDefault()
    setPending(true)
    setError('')
    try {
      await send('/auth/session', 'POST', method === 'password' ? { username, password } : { token })
      if (method === 'password') writeRememberedUsername(remember ? username : '')
      setToken('')
      setPassword('')
      await invalidate('/auth/session')
    } catch (err) {
      setError(errorMessage(err))
    } finally {
      setPending(false)
    }
  }
  return (
    <LoginFrame>
      <form
        className="login-form"
        onSubmit={(event) => {
          void submit(event)
        }}
      >
        <header className="login-heading">
          <h1>欢迎回来</h1>
          <p>{method === 'password' ? '使用管理员账号登录你的音乐空间。' : '输入管理员设置的访问令牌。'}</p>
        </header>
        {method === 'password' ? (
          <>
            <label htmlFor="admin-username">用户名</label>
            <div className="login-input">
              <UserRound size={17} />
              <input
                autoFocus
                id="admin-username"
                type="text"
                autoComplete="username"
                required
                aria-invalid={error ? true : undefined}
                value={username}
                onChange={(event) => setUsername(event.target.value)}
              />
            </div>
            <label htmlFor="admin-password">密码</label>
            <div className="login-input">
              <LockKeyhole size={17} />
              <input
                id="admin-password"
                type={showPassword ? 'text' : 'password'}
                autoComplete="current-password"
                required
                aria-invalid={error ? true : undefined}
                value={password}
                onChange={(event) => setPassword(event.target.value)}
              />
              <button
                type="button"
                className="login-input-toggle"
                aria-label={showPassword ? '隐藏密码' : '显示密码'}
                aria-pressed={showPassword}
                onClick={() => setShowPassword((value) => !value)}
              >
                {showPassword ? <EyeOff size={16} /> : <Eye size={16} />}
              </button>
            </div>
            <label className="login-remember">
              <input
                type="checkbox"
                checked={remember}
                onChange={(event) => setRemember(event.target.checked)}
              />
              <span>记住用户名</span>
            </label>
          </>
        ) : (
          <>
            <label htmlFor="access-token">访问令牌</label>
            <div className="login-input">
              <LockKeyhole size={17} />
              <input
                autoFocus
                id="access-token"
                type="password"
                autoComplete="current-password"
                required
                aria-invalid={error ? true : undefined}
                value={token}
                onChange={(event) => setToken(event.target.value)}
              />
            </div>
          </>
        )}
        {error && (
          <p className="inline-error login-error" role="alert">
            <AlertCircle size={14} />
            <span>{error}</span>
          </p>
        )}
        <button className="button primary login-submit" disabled={pending} type="submit">
          {pending && <LoaderCircle className="spin" size={16} />}进入乐屿
        </button>
        <small>
          {method === 'password'
            ? '凭据只用于本机验证，不存入浏览器本地存储。'
            : '令牌只用于本机验证，不存入浏览器本地存储。'}
        </small>
      </form>
    </LoginFrame>
  )
}

function DavRuntime({ generation }: { generation?: string }) {
  useEffect(() => (generation ? startDav(generation) : undefined), [generation])
  return null
}
