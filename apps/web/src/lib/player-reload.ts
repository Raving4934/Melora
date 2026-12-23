import { trackKey } from './track-key'
import { currentDataGeneration } from './data-identity'
import { isPlaybackQuality, measuredPlaybackAudio } from './play-quality'
import { sanitizeSessionTrack, type PlayerSession } from './player-session'
import { getPreferences } from './preferences'
import type { AudioSpec, Track } from './types'

// 仅交给下一次同标签刷新。队列、历史以及个人偏好仍由 player-session 统一维护。
const key = 'melora:reload:v1'
const maxAge = 90_000
export function validStreamId(value: unknown): value is string {
  return typeof value === 'string' && /^[a-zA-Z0-9_-]{16,128}$/.test(value)
}

export type StreamRef = { id: string; expires: number }
export type ReloadStream = StreamRef & {
  tier: string
  sourceId?: string
  resolvedQuality?: string
  resolvedTrack?: Track
  audioSpec?: AudioSpec
  autoSwitchSource: boolean
}

function cleanStream(value: Partial<ReloadStream> | undefined): ReloadStream | undefined {
  if (
    !value ||
    !validStreamId(value.id) ||
    !isPlaybackQuality(value.tier) ||
    typeof value.expires !== 'number' ||
    value.expires < Date.now() + 5_000
  )
    return
  const quality = value.resolvedQuality
  const source = value.sourceId
  return {
    id: value.id,
    expires: value.expires,
    tier: value.tier,
    sourceId: typeof source === 'string' && /^[\w.:-]{1,200}$/.test(source) ? source : undefined,
    resolvedQuality: typeof quality === 'string' && /^[\w-]{1,32}$/.test(quality) ? quality : undefined,
    resolvedTrack: sanitizeSessionTrack(value.resolvedTrack) ?? undefined,
    audioSpec: measuredPlaybackAudio(value.audioSpec, null)?.audioSpec,
    autoSwitchSource: value.autoSwitchSource === true,
  }
}

export function saveReload(
  session: PlayerSession,
  playing: boolean,
  position: number,
  stream?: ReloadStream,
) {
  try {
    sessionStorage.removeItem(key)
    if (!session.track) return
    sessionStorage.setItem(
      key,
      JSON.stringify({
        time: Date.now(),
        generation: currentDataGeneration(),
        trackId: trackKey(session.track),
        playing,
        position: getPreferences().rememberProgress ? position : 0,
        quality: session.quality,
        stream: playing ? cleanStream(stream) : undefined,
      }),
    )
  } catch {
    // 存储被禁用时沿用正常启动策略。
  }
}

export function takeReload(session: PlayerSession) {
  try {
    const raw = sessionStorage.getItem(key)
    if (!raw) return
    sessionStorage.removeItem(key)
    const navigation = performance.getEntriesByType?.('navigation')[0] as
      PerformanceNavigationTiming | undefined
    if (navigation?.type !== 'reload' || !session.track || raw.length > 16_384) return
    const saved = JSON.parse(raw)
    if (
      saved?.generation !== currentDataGeneration() ||
      saved.trackId !== trackKey(session.track) ||
      typeof saved.playing !== 'boolean' ||
      typeof saved.time !== 'number' ||
      saved.time > Date.now() ||
      Date.now() - saved.time > maxAge
    )
      return
    return {
      playing: saved.playing as boolean,
      position:
        Number.isFinite(saved.position) && saved.position >= 0
          ? Math.min(saved.position, session.duration || session.position)
          : session.position,
      stream: saved.quality === session.quality ? cleanStream(saved.stream) : undefined,
    }
  } catch {
    return
  }
}
