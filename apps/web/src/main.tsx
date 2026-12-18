import { startPreferences } from './lib/preferences'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import { QueryClientProvider } from '@tanstack/react-query'
import App from './App'
import { queryClient } from './lib/api'
import { appBasePath } from './lib/base'
import { startFnos } from './lib/fnos'
import { readFnosFileLaunch } from './lib/fnos-file'
import { isImmersivePath, setDocumentSurface } from './lib/document-surface'
import { startInputModality } from './lib/input-modality'
import { registerPWA } from './lib/pwa'
import { PWAUpdatePrompt } from './components/PWAUpdatePrompt'
import './themes.css'
const fileLaunch = readFnosFileLaunch()
const stopPreferences = startPreferences()
import.meta.hot?.dispose(stopPreferences)
const stopInputModality = startInputModality()
import.meta.hot?.dispose(stopInputModality)
if (appBasePath) {
  document.documentElement.dataset.host = 'fnos'
  const stopFnos = startFnos()
  import.meta.hot?.dispose(stopFnos)
}
// 开发入口与生产入口保持一致；生产冷加载的首帧由Go在HTML中提前标记。
setDocumentSurface(isImmersivePath(window.location.pathname, appBasePath || '/'))
createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <BrowserRouter basename={appBasePath || '/'}>
        <App fileLaunch={fileLaunch} />
        <PWAUpdatePrompt />
      </BrowserRouter>
    </QueryClientProvider>
  </StrictMode>,
)
void registerPWA()
