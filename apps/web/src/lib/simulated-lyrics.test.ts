import { expect, it } from 'vitest'
import { lyricMetadata, simulateWordTimings } from './simulated-lyrics'
import type { LyricLine } from './types'

it('保留中英文、补充字符、空格和标点，按字词分配进度', () => {
  const text = '“我爱你，don’t stop 🎵 𠮷野家！”'
  const [line] = simulateWordTimings([{ time: 1, text }], 5, '', '')
  const words = line.simulatedWords!

  expect(words.map((word) => word.text)).toEqual([
    '“我',
    '爱',
    '你，',
    'don’t ',
    'stop 🎵 ',
    '𠮷',
    '野',
    '家！”',
  ])
  expect(words.map((word) => word.text).join('')).toBe(text)
  expect(words[0].time).toBe(1)
  expect(words[2].end).toBeLessThan(words[3].time)
  expect(words.at(-1)!.end).toBeLessThan(5)
  for (const [i, word] of words.entries()) {
    expect(word.end).toBeGreaterThan(word.time)
    expect(words[i - 1]?.end ?? line.time).toBeLessThanOrEqual(word.time)
  }
  const tail = words.at(-1)!
  expect(tail.end - tail.time).toBeGreaterThan(words[1].end - words[1].time)
})

it('保留真实词轨，只给缺少逐字时间的正文字词估算', () => {
  const real: LyricLine = { time: 0, text: '真', words: [{ time: 0, end: 0.85, text: '真' }] }
  const plain: LyricLine = { time: 1, text: '唱着自己的歌' }
  const original = [real, plain]
  const result = simulateWordTimings(original, 4, '', '')

  expect(result[0]).toBe(real)
  expect(result[0].simulatedWords).toBeUndefined()
  expect(result[1].simulatedWords).toHaveLength(6)
  expect(result[1].words).toBeUndefined()
  expect(original).toEqual([real, { time: 1, text: '唱着自己的歌' }])
})

it('长间奏和未知尾奏有明确边界，短时间窗保留逐行显示', () => {
  const lines = [
    { time: 0, text: '唱得太快' },
    { time: 0.1, text: '轻声唱' },
    { time: 22, text: '尾音' },
  ]
  const [short, middle, last] = simulateWordTimings(lines, 0, '', '')
  expect(short).toBe(lines[0])
  expect(middle.simulatedWords!.at(-1)!.end).toBeLessThan(5.1)
  expect(last.simulatedWords!.at(-1)!.end).toBeLessThan(27)
  expect(simulateWordTimings(lines, 22.5, '', '').at(-1)!.simulatedWords!.at(-1)!.end).toBeLessThan(22.5)
  expect(simulateWordTimings(lines, 21, '', '').at(-1)).toBe(lines[2])
})

it('同时间戳只为播放器会选中的最后一句生成时间', () => {
  const first = { time: 1, text: '叠在一起的歌词' }
  const second = { time: 1, text: '实际显示的歌词' }
  const result = simulateWordTimings([first, second, { time: 3, text: '下一句' }], 5, '', '')
  expect(result[0]).toBe(first)
  expect(result[1].simulatedWords?.[0].time).toBe(1)
  expect(result[1].simulatedWords?.at(-1)?.end).toBeLessThan(3)
})

it('跳过署名、纯音乐提示、无可读词的行和合并的多行文本', () => {
  const lines = [
    '标题 - 歌手',
    '作词：大河',
    '【未经授权不得翻唱】',
    '出品厂牌：乐屿',
    'Lyrics by A',
    'OP/SP：独立厂牌',
    '纯音乐，请欣赏',
    '…🎵',
    '正文\n另一行',
    '字'.repeat(513),
  ].map((text, i) => ({ time: i * 2, text }))

  expect(simulateWordTimings(lines, 22, '标题', '歌手')).toBe(lines)
  expect(
    simulateWordTimings([{ time: 0, text: 'Music never stops' }], 4, '', '')[0].simulatedWords,
  ).toHaveLength(3)
})

it('舞台只略过明确署名，提示、短句和相似开头仍保留', () => {
  for (const text of [
    '【OP/SP：发行方】',
    '音乐监制Music Director: 甲',
    '词 Lyrics by A',
    '音乐统筹 Production Coordination：甲',
    '营销策划 Marketing Promotion：乙',
    '【未经著作权人许可不得翻唱】',
  ]) {
    expect(lyricMetadata(text, false, '', '')).toBe('credit')
  }
  for (const text of [
    '纯音乐，请欣赏',
    '鼓 起勇气',
    '未经你同意',
    'Music never stops',
    'OPen',
    '海边的信 - 测试歌手',
  ]) {
    expect(lyricMetadata(text, false, '海边的信', '测试歌手')).not.toBe('credit')
  }
})

it('用邻近短句的节奏限制较长句间的高亮持续时间', () => {
  const lines = [
    { time: 0, text: '轻声的和' },
    { time: 0.8, text: '小小回声' },
    { time: 8.8, text: '到那远方' },
    { time: 9.6, text: '最后一声' },
  ]
  const [, end] = simulateWordTimings(lines, 10.4, '', '')
  expect(end.simulatedWords!.at(-1)!.end).toBeLessThan(2.1)
})

it('超长词轨保持原状，限制浏览器的估算开销', () => {
  const lines = Array.from({ length: 129 }, (_, i) => ({ time: i * 30, text: '字'.repeat(512) }))
  expect(simulateWordTimings(lines, 4_000, '', '')).toBe(lines)
})
