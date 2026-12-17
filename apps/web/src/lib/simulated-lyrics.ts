import type { LyricLine } from './types'

const maxLyricsLength = 65_536
const interludeSpan = 10
const interludeLead = 5
const ideographic = /\p{Ideographic}/u
const characterByCharacter = /[\p{Ideographic}\u3040-\u30ff\uac00-\ud7a3]/u
const letterOrDigit = /[\p{L}\p{Nd}]/u
const continuesWord = /['’\p{Mn}]/u
const nonSinging =
  /^(?:纯音乐|純音樂|此歌曲为纯音乐|暂无歌词|暫無歌詞|版权|版權|未经|未經|本歌曲|instrumental\b)/iu
const creditRole =
  /^(?:作[词詞曲]|词曲|[词詞曲]|[编編]曲|演唱|原唱|歌手|歌名|(?:音乐|项目|制作|宣传|营销|企划)?(?:监制|统筹|策划)|制作人?|混音师?|录音师?|母带|和声|配唱|吉他|贝斯|钢琴|鼓|(?:联合)?出品(?:人|厂牌|方|公司)?|发行统筹|发行(?:人|方|公司)?)/u
const englishCredit =
  /^(?:lyrics?|music|written|produced|arranged|composed|producer|composer|OP(?:\s*[/／]\s*SP)?|SP)(?:\s+by\b|\s*[:：])/iu
const rightsNotice =
  /^(?:[©℗]|版[权權](?:所有|声明|聲明|提供|[:：])|未[经經](?:著作[权權]|版[权權]|授[权權]|[许許]可)|本歌曲(?:版[权權]|由))/u

export function lyricMetadata(text: string, first: boolean, title: string, artist: string) {
  const trimmed = text.trim()
  if (first && title && artist && [title + ' - ' + artist, artist + ' - ' + title].includes(trimmed))
    return 'credit'
  const credit = trimmed.replace(/^[【\[(（]\s*/u, '')
  if (englishCredit.test(credit) || rightsNotice.test(credit)) return 'credit'
  if (nonSinging.test(credit)) return 'notice'
  const role = creditRole.exec(credit)?.[0]
  if (!role) return
  const suffix = credit.slice(role.length)
  // 支持“词 Lyrics：…”和“音乐监制Music Director：…”。仅空格分隔时仍跳过模拟，但保留可能是正文的短句。
  if (/^\s*(?:[a-z][a-z ]{0,39})?[:：/／]/iu.test(suffix) || englishCredit.test(suffix.trimStart()))
    return 'credit'
  if (/^\s/u.test(suffix)) return 'notice'
}

// 与安卓的文本切分一致，保留原文中的标点、空格和补充字符。
function splitBeats(text: string) {
  let offset = 0
  let inWord = false
  const starts: number[] = []
  for (const char of text) {
    if (letterOrDigit.test(char)) {
      const single = characterByCharacter.test(char)
      if (single || !inWord) starts.push(offset)
      inWord = !single
    } else if (!continuesWord.test(char)) {
      inWord = false
    }
    offset += char.length
  }

  return starts.map((start, index) => {
    const part = text.slice(index === 0 ? 0 : start, starts[index + 1])
    const char = String.fromCodePoint(text.codePointAt(start)!)
    let weight = 1
    if ('的了着得地吗呢'.includes(char)) weight = 0.75
    else if (!ideographic.test(char)) {
      const letters = part.match(/[\p{L}\p{Nd}]/gu)?.length ?? 0
      weight += 0.18 * Math.max(0, Math.min(7, letters - 2))
    }
    if (index === starts.length - 1) return { text: part, weight: weight + 0.65, pause: 0 }
    const pause = /[。！？!?…；;]/u.test(part) ? 0.65 : /[，、,:：.]/u.test(part) ? 0.35 : 0
    return { text: part, weight, pause }
  })
}

/** 根据已排序的逐行时间，为显示层估算正文的逐字进度。 */
export function simulateWordTimings(
  lines: LyricLine[],
  duration: number,
  title: string,
  artist: string,
): LyricLine[] {
  if (
    lines.every((line) => line.words?.length) ||
    lines.reduce((length, line) => length + line.text.length, 0) > maxLyricsLength
  ) {
    return lines
  }

  const spans = new Float64Array(lines.length)
  let boundary = duration > 0 && Number.isFinite(duration) ? duration : Infinity
  for (let i = lines.length - 1; i >= 0; i--) {
    const line = lines[i]
    if (!line.text.trim() || !Number.isFinite(line.time) || line.time < 0) continue
    spans[i] = Math.max(0, boundary - line.time)
    boundary = Math.min(line.time, boundary)
  }

  const rows = lines.map((line, i) => {
    if (line.words?.length || spans[i] < 0.16 || line.text.length > 512 || /[\r\n]/u.test(line.text)) {
      return []
    }
    if (lyricMetadata(line.text, i === 0, title, artist)) return []
    return splitBeats(line.text)
  })
  const weights = rows.map((row) => row.reduce((total, beat) => total + beat.weight + beat.pause, 0))

  let changed = false
  const result = lines.map((line, i) => {
    const row = rows[i]
    if (!row.length || spans[i] < row.length * 0.045) return line

    // 用邻近句的中位速度限制过长的时间窗，避免高亮拖到间奏或尾奏结束。
    const nearbyPaces: number[] = []
    for (let j = Math.max(0, i - 3); j <= Math.min(lines.length - 1, i + 3); j++) {
      if (j !== i && weights[j] > 0 && spans[j] >= 0.5 && spans[j] < interludeSpan) {
        nearbyPaces.push(spans[j] / weights[j])
      }
    }
    nearbyPaces.sort((a, b) => a - b)
    const median = nearbyPaces[Math.floor(nearbyPaces.length / 2)] ?? 0.38
    const pace = Math.max(0.16, Math.min(0.65, median))
    const window = spans[i] >= interludeSpan ? interludeLead : spans[i]
    const cap = Math.max(1.2, pace * weights[i] * 1.45)
    const scale = Math.min(window - Math.min(0.18, window / 20), cap) / weights[i]

    let cursor = 0
    const simulatedWords = row.map((beat) => {
      const time = line.time + cursor * scale
      cursor += beat.weight
      const end = line.time + cursor * scale
      cursor += beat.pause
      return { time, end, text: beat.text }
    })
    changed = true
    return { ...line, simulatedWords }
  })
  return changed ? result : lines
}
