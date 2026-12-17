import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, expect, it } from 'vitest'
import { getPreferences, setPreference } from './preferences'
import { useLyricSourceName } from './source-names'

const previousAliases = getPreferences().sourceAliases

beforeEach(() => {
  setPreference('sourceAliases', false)
})

afterEach(() => {
  setPreference('sourceAliases', previousAliases)
})

it.each([
  ['wy', '网抑云', '网易云音乐', '小云音乐'],
  ['tx', '扣扣', 'QQ音乐', '企鹅音乐'],
  ['kw', '酷沃', '酷我音乐', '盒子音乐'],
  ['kg', '酷购', '酷狗音乐', '小狗音乐'],
  ['mg', '米咕', '咪咕音乐', '咕咕音乐'],
])('将 %s 的歌词来源随原名和假名设置即时转换', (id, catalog, original, alias) => {
  const { result, rerender } = renderHook((source: string) => useLyricSourceName(source), {
    initialProps: catalog,
  })
  expect(result.current).toBe(original)
  act(() => {
    setPreference('sourceAliases', true)
  })
  for (const source of [id, catalog, original, alias]) {
    rerender(source)
    expect(result.current).toBe(alias)
  }
})

it('保留自定义歌词来源和缺失状态', () => {
  const { result, rerender } = renderHook((source?: string) => useLyricSourceName(source), {
    initialProps: '酷沃用户上传',
  })
  act(() => {
    setPreference('sourceAliases', true)
  })
  expect(result.current).toBe('酷沃用户上传')
  rerender('  ')
  expect(result.current).toBeUndefined()
})
