import { useCallback } from 'react'
import { usePreference } from './preferences'

// 原名与假名都按平台 ID 选择，独立于接口为目录返回的标签。
const names = new Map([
  ['wy', { original: '网易云音乐', alias: '小云音乐', catalog: '网抑云' }],
  ['tx', { original: 'QQ音乐', alias: '企鹅音乐', catalog: '扣扣' }],
  ['kw', { original: '酷我音乐', alias: '盒子音乐', catalog: '酷沃' }],
  ['kg', { original: '酷狗音乐', alias: '小狗音乐', catalog: '酷购' }],
  ['mg', { original: '咪咕音乐', alias: '咕咕音乐', catalog: '米咕' }],
])

// 歌词的接口标签标识实际取词平台，匹配或回退时可能与歌曲来源不同。
const lyricProviderByLabel = new Map(
  Array.from(names, ([id, { original, alias, catalog }]) =>
    [id, original, alias, catalog].map((label) => [label, id] as const),
  ).flat(),
)

export function useSourceNames() {
  const aliases = usePreference('sourceAliases')
  return useCallback(
    (id: string, original?: string, isDemo?: boolean) => {
      if (isDemo) return '演示音源'
      const configured = names.get(id)
      return configured
        ? aliases
          ? configured.alias
          : configured.original
        : original || (id === 'local' ? '自定义' : id)
    },
    [aliases],
  )
}

export function useLyricSourceName(source?: string): string | undefined {
  const displayName = useSourceNames()
  const label = typeof source === 'string' ? source.trim() : ''
  const providerId = lyricProviderByLabel.get(label)
  return providerId ? displayName(providerId) : label || undefined
}
