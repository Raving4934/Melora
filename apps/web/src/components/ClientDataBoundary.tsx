import { startClientState } from '../lib/client-state'
import { useLayoutEffect, useState, type ReactNode } from 'react'
import { activateDataIdentity, validDataIdentity } from '../lib/data-identity'
import { queryClient } from '../lib/api'
import { reloadLyricFontPreference } from '../lib/lyric-font'
import { authorizePlayOutcomeDelivery, flushPendingPlayOutcomes } from '../lib/play-outcome'
import type { Session } from '../lib/types'
import { player } from '../stores/player'
import { useUI } from '../stores/ui'

/** 认证完成后先绑定数据代际，再首次绘制私有页面；不是刷新时反复卸载列表。 */
export function ClientDataBoundary({
  session,
  children,
  fallback = null,
  resumeOnMount = true,
}: {
  session?: Session
  children: ReactNode
  fallback?: ReactNode
  resumeOnMount?: boolean
}) {
  const identity =
    session?.authenticated && validDataIdentity(session.dataIdentity) ? session.dataIdentity : null
  const generation = identity?.generation ?? null
  const resetLegacy = identity?.resetLegacy ?? false
  const [ready, setReady] = useState<string | null>(null)
  useLayoutEffect(() => {
    if (!generation) {
      authorizePlayOutcomeDelivery(null)
      if (session?.authenticated && resumeOnMount) void player.startupPlayback()
      return
    }
    if (activateDataIdentity({ generation, resetLegacy })) {
      // 子页面此时尚未挂载；迟到的旧请求必须取消，不能把旧音源/歌单回填给新数据库。
      void queryClient.cancelQueries({ predicate: (query) => query.queryKey[0] !== '/auth/session' })
      queryClient.removeQueries({ predicate: (query) => query.queryKey[0] !== '/auth/session' })
      player.restoreDataSession()
      reloadLyricFontPreference()
      useUI.setState({
        downloadTracks: null,
        playlistTracks: null,
        sourceGate: null,
        toast: null,
      })
    }
    // 身份代际绑定完成后才授权网络补发，旧代际 Promise 即使迟到也无法跨界写入。
    authorizePlayOutcomeDelivery(generation)
    void flushPendingPlayOutcomes()
    // 同标签刷新已在本机确认曲目和播放状态，鉴权通过后即可与偏好同步并行续播。
    const reloading = player.hasReloadSession
    if (resumeOnMount && reloading) void player.startupPlayback()
    const finish = (restored: boolean) => {
      if (restored) player.restoreDataSession()
      if (resumeOnMount && !reloading) void player.startupPlayback()
      setReady(generation)
    }
    const stop = session?.clientState ? startClientState(generation, finish, reloading) : undefined
    if (!stop) finish(false)
    return () => {
      stop?.()
      authorizePlayOutcomeDelivery(null)
    }
  }, [generation, resetLegacy, resumeOnMount, session?.authenticated, session?.clientState])
  // 在layout effect中同步准备，浏览器不会画出一次旧队列再清空的中间帧。
  return generation && ready !== generation ? fallback : children
}
