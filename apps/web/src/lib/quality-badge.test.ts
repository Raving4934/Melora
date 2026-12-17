import { expect, it } from 'vitest'
import { catalogQualityBadge } from './quality-badge'

it.each([
  ['flac,master,dsd', 'MASTER'],
  ['dsd,atmos_plus', 'DSD'],
  ['atmos,spatial,hires', 'DA'],
  ['atmos_plus,flac24bit', 'DA'],
  ['spatial,flac32bit', '3D'],
  ['hires,flac', 'HR'],
  ['flac24bit,320k', 'HR'],
  ['ape,320k', 'SQ'],
  ['wav', 'SQ'],
  ['lossless,320k', 'SQ'],
  ['ogg320k,128k,192k', 'HQ'],
  ['aac319k', 'SD'],
  ['opus192k', 'SD'],
  ['97k', 'SD'],
  ['96k', 'EC'],
  ['65k', 'EC'],
  ['64k', 'LQ'],
  ['33k', 'LQ'],
  ['32k', 'LF'],
  ['opus,standard', 'OPUS'],
  ['standard', 'SD'],
])('安卓在线目录音质 %s 使用 %s', (declared, expected) => {
  expect(catalogQualityBadge(declared.split(','))?.label).toBe(expected)
})

it('忽略大小写和顺序，保留最高档位的明确规格', () => {
  expect(catalogQualityBadge([' FlAc32Bit ', 'flac24bit', 'FLAC'])).toEqual({
    label: 'HR',
    detail: 'Hi-Res · 32-bit',
  })
  expect(catalogQualityBadge(['128k', 'opus320k', '320k'])).toEqual({
    label: 'HQ',
    detail: '高品质 · Opus · 320 kbps',
  })
  expect(catalogQualityBadge(['standard', '128K', 'FLAC'])).toEqual({ label: 'SQ', detail: '无损 · FLAC' })
})

it('不从未知、缺失或无效目录档位推测音质', () => {
  expect(catalogQualityBadge()).toBeNull()
  expect(catalogQualityBadge([])).toBeNull()
  expect(catalogQualityBadge(['unknown', '0k', '10000k', 'sample320k'])).toBeNull()
})
