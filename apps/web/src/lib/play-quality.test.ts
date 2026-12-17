import { describe, expect, it } from 'vitest'
import { measuredPlaybackAudio, qualityTierBudget } from './play-quality'
import type { AudioSpec } from './types'

describe('实测播放音质', () => {
  it('首档超时后，Hi-Res 仍有三秒，余下各档保留一秒以上', () => {
    let left = 14_000
    const budgets = [5, 4, 3, 2, 1].map((count) => {
      const budget = qualityTierBudget(left, count, count === 5)
      left -= budget
      return budget
    })
    expect(budgets).toEqual([6500, 3000, 2250, 1250, 1000])
    expect(left).toBe(0)
  })
  it.each<[AudioSpec, string | null, string]>([
    [{ codec: 'FLAC', bitDepth: 16, sampleRate: 96_000 }, 'master', 'flac'],
    [{ codec: 'FLAC', bitDepth: 24, sampleRate: 44_100 }, 'master', 'flac24bit'],
    [{ codec: 'FLAC', bitDepth: 32, sampleRate: 96_000 }, 'flac24bit', 'flac32bit'],
    [{ codec: 'WAV', bitDepth: 24 }, null, 'flac24bit'],
    [{ codec: 'APE', bitDepth: 16 }, null, 'ape'],
    [{ codec: 'DSD', sampleRate: 2_822_400 }, null, 'dsd'],
    [{ codec: 'MP3', bitrateKbps: 128, sampleRate: 44_100 }, 'flac24bit', '128k'],
    [{ codec: 'MP3', bitrateKbps: 224 }, '320k', '224k'],
    [{ codec: 'AAC', bitrateKbps: 96 }, null, 'aac96k'],
    [{ codec: 'Vorbis', bitrateKbps: 160 }, null, 'ogg160k'],
    [{ codec: 'Opus' }, null, 'opus'],
    [{ codec: 'MP3' }, '320k', '320k'],
    [{ codec: 'MP3' }, 'master', 'mp3'],
    [{ codec: 'FLAC', sampleRate: 96_000 }, null, 'flac'],
    [{ codec: 'FLAC' }, 'flac24bit', 'flac24bit'],
  ])('%j 与上报值 %s → %s', (spec, reported, resolvedQuality) => {
    expect(measuredPlaybackAudio(spec, reported)).toEqual({ audioSpec: spec, resolvedQuality })
  })

  it('无效字段不会显示为实测规格', () => {
    expect(
      measuredPlaybackAudio({ codec: 'flac', sampleRate: 0, bitDepth: '24', bitrateKbps: -1 }, null),
    ).toEqual({ audioSpec: { codec: 'FLAC' }, resolvedQuality: 'flac' })
    expect(measuredPlaybackAudio({ codec: 'audio/flac' }, null)).toBeNull()
    expect(measuredPlaybackAudio(null, 'flac')).toBeNull()
  })
})
