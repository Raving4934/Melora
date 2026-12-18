import { FileSearch } from 'lucide-react'
import { useEffect } from 'react'
import { useLocation } from 'react-router'
import { player, usePlayer } from '../stores/player'
import { notify } from '../stores/ui'
import { api, idPath, send } from './api'
import { appBasePath, appURL } from './base'
import { currentDataSignal } from './data-identity'
import { errorMessage } from './format'
import { showFnosFileDetails, useFnosHost } from './fnos'
import type { Track } from './types'

const localTrackId = /^local:[0-9a-f]{64}$/

// 飞牛在桌面入口的查询串中传入音频路径。先擦除路径再挂载路由，页面历史只保留本地歌曲入口。
export function readFnosFileLaunch(): string | null {
  if (!appBasePath) return null
  const url = new URL(window.location.href)
  if (url.pathname !== appBasePath && url.pathname !== appURL('/')) return null
  const paths = url.searchParams.getAll('path')
  if (!paths.length) return null
  url.searchParams.delete('path')
  url.pathname = appURL('/local-music')
  window.history.replaceState(window.history.state, '', url)
  return paths.length === 1 ? paths[0]! : ''
}

export function FnosFileLaunch({
  path,
  enabled,
  onHandled,
}: {
  path: string
  enabled: boolean
  onHandled: () => void
}) {
  const { pathname } = useLocation()
  useEffect(() => {
    if (!enabled) {
      notify('请先在本地音乐设置中启用曲库并选择音乐目录', 'info')
      onHandled()
      return
    }
    if (pathname !== '/local-music') {
      onHandled()
      return
    }
    const owner = currentDataSignal()
    const controller = new AbortController()
    const { signal } = controller
    const cancel = () => controller.abort()
    owner.addEventListener('abort', cancel, { once: true })
    let active = true
    // 查询未完成时，用户手动选歌或切换队列有优先权。
    const unsubscribe = usePlayer.subscribe((next, previous) => {
      if (
        next.track !== previous.track ||
        next.loading !== previous.loading ||
        next.playing !== previous.playing ||
        next.pendingCollectionId !== previous.pendingCollectionId
      )
        cancel()
    })
    void Promise.resolve()
      .then(async () => {
        signal.throwIfAborted()
        if (!path) throw new Error('飞牛文件路径无效，请从文件管理器重新打开')
        const track = await send<Track>('/local-music/open-file', 'POST', { path }, signal)
        signal.throwIfAborted()
        if (track?.providerId !== 'local' || !localTrackId.test(track.id))
          throw new Error('未找到可播放的本地歌曲，请刷新曲库后重试')
        unsubscribe()
        // WebView 若拦截自动播放，现有播放器保留所选歌曲与可手动起播的播放条。
        await player.play(track)
      })
      .catch((error) => {
        if (!signal.aborted) notify(errorMessage(error), 'error')
      })
      .finally(() => {
        unsubscribe()
        if (active) onHandled()
      })
    return () => {
      active = false
      owner.removeEventListener('abort', cancel)
      cancel()
      unsubscribe()
    }
  }, [enabled, onHandled, path, pathname])
  return null
}

export function FnosFileDetailsButton({
  track,
  onClose,
  className,
  size = 18,
}: {
  track: Track
  onClose: () => void
  className?: string
  size?: number
}) {
  const available = useFnosHost()
  if (!available || track.providerId !== 'local' || !localTrackId.test(track.id)) return null

  const open = async () => {
    const signal = currentDataSignal()
    onClose()
    try {
      const { path } = await api<{ path: string }>('/local-music/' + idPath(track.id) + '/file-path', {
        signal,
      })
      signal.throwIfAborted()
      await showFnosFileDetails(path)
    } catch {
      if (!signal.aborted) notify('未能打开飞牛文件详情，请确认文件仍在曲库后重试', 'error')
    }
  }

  return (
    <button type="button" className={className} onClick={() => void open()}>
      <FileSearch size={size} aria-hidden="true" />
      查看飞牛文件详情
    </button>
  )
}
