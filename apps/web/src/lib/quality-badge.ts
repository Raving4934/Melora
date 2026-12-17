// 沿用 Android 的目录音质优先级，母带使用英文全称。
const catalogTiers = [
  ['master', 'MASTER', '母带'],
  ['dsd', 'DSD', 'DSD'],
  ['atmos_plus', 'DA', '杜比全景声'],
  ['atmos', 'DA', '杜比全景声'],
  ['spatial', '3D', '空间音频'],
  ['flac32bit', 'HR', 'Hi-Res · 32-bit'],
  ['flac24bit', 'HR', 'Hi-Res · 24-bit'],
  ['hires', 'HR', 'Hi-Res'],
  ['flac', 'SQ', '无损 · FLAC'],
  ['ape', 'SQ', '无损 · APE'],
  ['wav', 'SQ', '无损 · WAV'],
  ['lossless', 'SQ', '无损'],
] as const

const bitrateTiers = [
  [320, 'HQ', '高品质'],
  [97, 'SD', '标准'],
  [65, 'EC', '经济'],
  [33, 'LQ', '低码率'],
  [1, 'LF', '低保真'],
] as const

export function catalogQualityBadge(qualities?: readonly string[]) {
  if (!qualities?.length) return null
  const keys = new Set(qualities.map((value) => value.trim().toLowerCase()))
  for (const [key, label, detail] of catalogTiers) {
    if (keys.has(key)) return { label, detail }
  }
  let best = 0
  let codec = ''
  for (const key of keys) {
    const match = /^(aac|ogg|opus)?([1-9][0-9]{0,3})k$/.exec(key)
    if (!match) continue
    const rate = Number(match[2])
    const prefix = match[1] || ''
    if (rate > best || (rate === best && prefix > codec)) {
      best = rate
      codec = prefix
    }
  }
  for (const [minimum, label, tier] of bitrateTiers) {
    if (best >= minimum) {
      const format = codec === 'opus' ? 'Opus' : codec.toUpperCase()
      return { label, detail: [tier, format, `${best} kbps`].filter(Boolean).join(' · ') }
    }
  }
  if (keys.has('opus')) return { label: 'OPUS', detail: 'Opus' }
  if (keys.has('standard')) return { label: 'SD', detail: '标准' }
  return null
}
