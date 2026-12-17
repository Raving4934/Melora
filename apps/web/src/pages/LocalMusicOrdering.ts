import type { AudioSpec, Track } from '../lib/types'

export type LocalTrack = Track & {
  size: number
  modifiedAt: number
  year?: number
  fileName: string
  audioSpec?: AudioSpec
  folder?: string
}

export const localSortLabels = {
  fileName: '文件名',
  title: '歌曲名',
  artist: '歌手',
  album: '专辑',
  year: '年份',
  size: '大小',
  modifiedAt: '修改时间',
} as const

export type LocalSort = keyof typeof localSortLabels

const collator = new Intl.Collator('zh-CN-u-co-pinyin', { sensitivity: 'base', numeric: true })
const labels = '0#ABCDEFGHIJKLMNOPQRSTUVWXYZ'
// ICU 拼音排序的特殊分界符会排在对应字母开头的汉字之前。
const initials = [...'ABCDEFGHJKLMNOPQRSTWXYZ']
const boundaries = initials.map((letter) => '\ufdd0' + letter)
const supportsBoundaries =
  collator.compare(boundaries[0]!, '阿') < 0 && collator.compare('阿', boundaries[1]!) < 0

function section(value: string) {
  const first = value.trimStart().match(/^./u)?.[0]?.normalize('NFKD') ?? ''
  if (/^\p{Decimal_Number}/u.test(first)) return '0'
  if (/^[a-z]/i.test(first)) return first[0]!.toUpperCase()
  if (!supportsBoundaries || !/^\p{Script=Han}/u.test(first)) return '#'
  let start = 0
  let end = boundaries.length
  while (start < end) {
    const middle = Math.floor((start + end) / 2)
    if (collator.compare(boundaries[middle]!, first) <= 0) start = middle + 1
    else end = middle
  }
  return initials[start - 1] ?? '#'
}

export function orderLocalTracks(tracks: LocalTrack[], field: LocalSort, descending: boolean) {
  const indexed = field !== 'year' && field !== 'size' && field !== 'modifiedAt'
  const entries = tracks.map((track) => ({
    track,
    label: indexed ? section(track[field] || (field === 'fileName' ? track.title : '')) : '',
  }))
  entries.sort((a, b) => {
    const left = a.track
    const right = b.track
    const first = indexed
      ? labels.indexOf(a.label) - labels.indexOf(b.label) ||
        collator.compare((left[field] || left.title).trimStart(), (right[field] || right.title).trimStart())
      : (left[field] ?? 0) - (right[field] ?? 0)
    // 未写年份的文件始终放在最后。
    if (field === 'year' && !left.year !== !right.year) return left.year ? -1 : 1
    if (descending && first) return -first
    return first || collator.compare(left.title, right.title) || left.id.localeCompare(right.id)
  })
  const sections = new Map<string, number>()
  const queue = entries.map(({ label, track }, index) => {
    if (label && !sections.has(label)) sections.set(label, index)
    return track
  })
  return { queue, sections }
}
