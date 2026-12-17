import { APIError } from './api'
import { isHighResolutionQuality } from './format'
import type { LXSource, SourcesState } from './source-types'
import type { AudioSpec, PlayInfo, Track } from './types'

const qualities = new Set(['standard', '128k', '320k', 'flac', 'flac24bit', 'master', 'ape', 'wav'])
const losslessFormats = ['flac', 'wav', 'ape']

export function isPlaybackQuality(value: unknown): value is string {
  return typeof value === 'string' && qualities.has(value)
}

export function playbackQualityGroup(value: string): string {
  return losslessFormats.includes(value) ? 'flac' : value
}

export function losslessPlaybackFormats(preferred: string, declared: readonly string[] = []): string[] {
  const supported = losslessFormats.filter((format) => declared.includes(format))
  // 旧的 APE/WAV 选择仍优先使用所保存的格式。无损选项优先使用音源声明的可用格式。
  if (preferred === 'flac' && supported.length) return [...new Set([...supported, preferred])]
  return [preferred, ...supported.filter((format) => format !== preferred)]
}

// Android 从用户指定的档位开始，逐级尝试更低的档位。
export function playbackQualityLevels(preferred: string, declared: readonly string[] = []): string[] {
  switch (preferred) {
    case 'master':
      return ['master', 'flac24bit', ...losslessPlaybackFormats('flac', declared), '320k', '128k']
    case 'flac24bit':
      return ['flac24bit', ...losslessPlaybackFormats('flac', declared), '320k', '128k']
    case 'flac':
    case 'ape':
    case 'wav':
      return [...losslessPlaybackFormats(preferred, declared), '320k', '128k']
    case '320k':
      return ['320k', '128k']
    default:
      return [preferred]
  }
}

export function tierUnavailable(error: unknown): boolean {
  if (
    !(error instanceof APIError) ||
    error.resolution?.stage === 'catalog' ||
    error.catalogRetryAt !== undefined
  )
    return false
  if (error.code === 'unsupported_quality') return error.status === 400 || error.status === 422
  if (error.status !== 502 || error.resolution?.stage !== 'resolve') return false
  return (
    ['media_unavailable', 'no_candidate'].includes(error.code) ||
    (['invalid_media_url', 'invalid_media_result', 'catalog_unavailable'].includes(error.code) &&
      error.resolution.attempts > 0) ||
    (error.code === 'lx_resolve_failed' && error.resolution.attempts > 0)
  )
}

export function qualityTierBudget(remainingMs: number, remainingTiers: number, first: boolean) {
  if (remainingTiers <= 1) return Math.floor(Math.max(0, remainingMs))
  // 次档也要容纳一次换源和文件头探测，不能把大部分预算留到最低档。
  const fairShare = remainingMs / remainingTiers
  const weighted = (2 * remainingMs) / (remainingTiers + 1)
  const reserve = remainingMs - (remainingTiers - 1) * 1_000
  const budget = Math.max(fairShare, first ? reserve : Math.min(reserve, weighted))
  return Math.floor(Math.max(0, Math.min(6_500, budget)))
}

// 只比较有依据的档位。无法识别不等于低码率，有损编码本身也不能证明具体码率。
export function playbackRank(value?: string | null) {
  if (!value || value === 'standard') return 0
  if (value === 'master') return 5
  if (isHighResolutionQuality(value) || value === 'dsd') return 4
  if (losslessFormats.includes(value) || value === 'lossless') return 3
  const rate = /^(?:mp3|aac|ogg|opus)?(\d+)k$/i.exec(value)
  return rate && Number(rate[1]) >= 300 ? 2 : 1
}

function declaredQualities(source: LXSource, platform: string) {
  const capability = source.platforms?.[platform]
  return capability?.actions.includes('musicUrl') ? (capability.qualitys ?? []) : []
}

function playableSources(sourceState: SourcesState, track: Track, autoSwitch: boolean) {
  return sourceState.items
    .filter((source) => source.status === 'ready' && (autoSwitch || source.id === sourceState.activeSourceId))
    .map((source) => {
      // 有声章节只在本平台解析，开启换源的普通歌曲可尝试跨平台。
      const platforms =
        autoSwitch && !track.bookAlbumId
          ? Object.keys(source.platforms ?? {}).filter((platform) =>
              ['wy', 'tx', 'kw', 'kg', 'mg'].includes(platform),
            )
          : [track.providerId]
      return {
        id: source.id,
        qualities: platforms.flatMap((platform) => declaredQualities(source, platform)),
      }
    })
}

export function declaredLosslessFormats(sourceState: SourcesState, track: Track, autoSwitch: boolean) {
  const ready = playableSources(sourceState, track, autoSwitch)
  return losslessFormats.filter((format) => ready.some(({ qualities }) => qualities.includes(format)))
}

export function declaredPlaybackLevels(
  levels: string[],
  sourceState: SourcesState,
  track: Track,
  autoSwitch: boolean,
) {
  const available = new Set(
    playableSources(sourceState, track, autoSwitch).flatMap(({ qualities }) => qualities),
  )
  const aliases = [...available].some(
    (quality) => isHighResolutionQuality(quality) && (quality !== 'master' || !levels.includes('master')),
  )
  const selected = levels.filter(
    (quality) => quality === 'standard' || available.has(quality) || (quality === 'flac24bit' && aliases),
  )
  // 快照为空或没有首选及其下级时，仍交由服务端按最新状态返回真实结果。
  return selected.length ? selected : levels
}

export function masterCandidates(sourceState: SourcesState, track: Track, autoSwitch: boolean) {
  const ready = playableSources(sourceState, track, autoSwitch)
  const supported = ready.filter(({ qualities }) => qualities.includes('master'))
  return {
    available: supported.length > 0,
    excluded: autoSwitch ? ready.filter((source) => !supported.includes(source)).map(({ id }) => id) : [],
  }
}

export function resolvedPlaybackQuality(info: PlayInfo, track: Track, sources?: SourcesState): string | null {
  // 只返回地址时，服务端保留的 quality 是请求值，不能当成播放结果。
  if (info.qualityReported === false) return null
  if (typeof info.quality !== 'string' || !/^[a-z0-9_-]{1,32}$/i.test(info.quality)) return null
  if (info.qualityReported || info.quality !== 'master') return info.quality
  const source = sources?.items.find((item) => item.id === info.sourceId)
  if (!source) return null
  const declared = declaredQualities(source, info.resolvedTrack?.providerId ?? track.providerId)
  // 旧版 Go 会把只返回 URL 的脚本标为所请求的档位，包括 Hi-Res 别名。
  if (!declared.includes('master')) return declared.find(isHighResolutionQuality) ?? null
  return info.quality
}

const measuredCodecs = new Map<string, { codec: string; quality: string; lossless?: true }>([
  ['DSD', { codec: 'DSD', quality: 'dsd' }],
  ['FLAC', { codec: 'FLAC', quality: 'flac', lossless: true }],
  ['WAV', { codec: 'WAV', quality: 'wav', lossless: true }],
  ['APE', { codec: 'APE', quality: 'ape', lossless: true }],
  ['ALAC', { codec: 'ALAC', quality: 'lossless', lossless: true }],
  ['PCM', { codec: 'PCM', quality: 'lossless', lossless: true }],
  ['MP3', { codec: 'MP3', quality: 'mp3' }],
  ['AAC', { codec: 'AAC', quality: 'aac' }],
  ['VORBIS', { codec: 'Vorbis', quality: 'ogg' }],
  ['OPUS', { codec: 'Opus', quality: 'opus' }],
])
const boundedInt = (value: unknown, maximum: number) =>
  typeof value === 'number' && Number.isInteger(value) && value > 0 && value <= maximum ? value : undefined

export function measuredPlaybackAudio(raw: unknown, reported: string | null) {
  if (!raw || typeof raw !== 'object') return null
  const response = raw as Partial<AudioSpec>
  const format = typeof response.codec === 'string' && measuredCodecs.get(response.codec.toUpperCase())
  if (!format) return null
  const bitDepth = boundedInt(response.bitDepth, 64)
  const sampleRate = boundedInt(response.sampleRate, 50_000_000)
  const bitrateKbps = boundedInt(response.bitrateKbps, 100_000)
  const audioSpec: AudioSpec = {
    codec: format.codec,
    ...(bitDepth && { bitDepth }),
    ...(sampleRate && { sampleRate }),
    ...(bitrateKbps && { bitrateKbps }),
  }
  const resolvedQuality = measuredQuality(format, { bitDepth, bitrateKbps }, reported)
  return { audioSpec, resolvedQuality }
}

function measuredQuality(
  { quality, lossless }: { quality: string; lossless?: true },
  { bitDepth, bitrateKbps }: Pick<AudioSpec, 'bitDepth' | 'bitrateKbps'>,
  reported: string | null,
): string {
  if (lossless) {
    // Android 按流的实际位深判断 Hi-Res。无损编码本身无法推断位深。
    if (bitDepth !== undefined && bitDepth >= 24) {
      if (bitDepth === 24) return 'flac24bit'
      if (bitDepth === 32) return 'flac32bit'
      return 'hires'
    }
    if (
      bitDepth === undefined &&
      (reported === 'hires' || (quality === 'flac' && (reported === 'flac24bit' || reported === 'flac32bit')))
    )
      return reported
    return quality
  }
  if (quality === 'dsd' || quality === 'opus') return quality
  const bitrateTag = bitrateKbps && bitrateKbps <= 9_999
  if (bitrateTag) return (quality === 'mp3' ? '' : quality) + bitrateKbps + 'k'
  // 没有实测平均码率，保留与实测编码一致的脚本码率声明。
  if (reported) {
    const match = /^(mp3|aac|ogg)?[1-9][0-9]{0,3}k$/i.exec(reported)
    if (match && (match[1]?.toLowerCase() || 'mp3') === quality) return reported
  }
  return quality
}
