import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { getPreferences, setPreference, startPreferences } from '../lib/preferences'
import type { Track } from '../lib/types'
import { PlayerAppearance } from './PlayerAppearance'

const track: Track = {
  id: 'kw:1',
  providerId: 'kw',
  title: '潮声',
  artist: '歌手',
  album: '海岸',
  coverUrl: '/covers/coast.svg',
  duration: 120,
  qualities: [],
  canDownload: false,
}

const initial = getPreferences()
const showModal = Object.getOwnPropertyDescriptor(HTMLDialogElement.prototype, 'showModal')
const close = Object.getOwnPropertyDescriptor(HTMLDialogElement.prototype, 'close')

beforeEach(() => {
  setPreference('coverStyle', 'default')
  setPreference('playerTheme', 'dark')
  Object.defineProperty(HTMLDialogElement.prototype, 'showModal', {
    configurable: true,
    value: function (this: HTMLDialogElement) {
      this.open = true
    },
  })
  Object.defineProperty(HTMLDialogElement.prototype, 'close', {
    configurable: true,
    value: function (this: HTMLDialogElement) {
      this.open = false
    },
  })
})

afterEach(() => {
  cleanup()
  setPreference('coverStyle', initial.coverStyle)
  setPreference('playerTheme', initial.playerTheme)
  setPreference('theme', initial.theme)
  if (showModal) Object.defineProperty(HTMLDialogElement.prototype, 'showModal', showModal)
  else Reflect.deleteProperty(HTMLDialogElement.prototype, 'showModal')
  if (close) Object.defineProperty(HTMLDialogElement.prototype, 'close', close)
  else Reflect.deleteProperty(HTMLDialogElement.prototype, 'close')
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

function mount(immersive = false) {
  const onClose = vi.fn()
  const onToggleImmersive = vi.fn()
  render(
    <PlayerAppearance
      track={track}
      immersive={immersive}
      onClose={onClose}
      onToggleImmersive={onToggleImmersive}
    />,
  )
  return { onClose, onToggleImmersive }
}

it('横划只有聚焦变化，下一次直接点击应用封面并关闭', () => {
  const { onClose } = mount()
  const cards = screen.getByRole('group', { name: '选择封面样式' })
  vi.spyOn(cards, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 100, 300, 122))
  const square = screen.getByRole('button', { name: '默认方形', pressed: true })
  const vinyl = screen.getByRole('button', { name: '黑胶唱片', pressed: false })
  const pointer = { pointerId: 1, isPrimary: true, pointerType: 'touch', button: 0 }
  fireEvent.pointerDown(square, { ...pointer, clientX: 45, clientY: 140 })
  fireEvent.pointerMove(cards, { ...pointer, clientX: 247, clientY: 142 })
  expect(vinyl).toHaveAttribute('data-focused', 'true')
  fireEvent.pointerUp(cards, { ...pointer, clientX: 247, clientY: 142 })
  fireEvent.click(vinyl, { detail: 1 })
  expect(getPreferences().coverStyle).toBe('default')
  expect(onClose).not.toHaveBeenCalled()

  fireEvent.pointerDown(vinyl, { ...pointer, clientX: 247, clientY: 142 })
  fireEvent.pointerUp(vinyl, { ...pointer, clientX: 247, clientY: 142 })
  fireEvent.click(vinyl, { detail: 1 })
  expect(getPreferences().coverStyle).toBe('vinyl')
  expect(onClose).toHaveBeenCalledTimes(1)
})

it('方向键先预览，键盘激活时再写入偏好', () => {
  const { onClose } = mount()
  expect(screen.getByText('滑动聚焦 · 点击应用')).toHaveFocus()
  const square = screen.getByRole('button', { name: '默认方形', pressed: true })
  const circle = screen.getByRole('button', { name: '圆形裁切' })
  fireEvent.keyDown(square, { key: 'ArrowRight' })
  expect(circle).toHaveFocus()
  expect(getPreferences().coverStyle).toBe('default')
  fireEvent.click(circle, { detail: 0 })
  expect(getPreferences().coverStyle).toBe('circle')
  expect(onClose).toHaveBeenCalledTimes(1)
})

it('主题应用后保留原生对话框，Escape 只请求关闭', () => {
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: false }))
  setPreference('theme', 'dark')
  const stop = startPreferences()
  try {
    const { onClose, onToggleImmersive } = mount()
    const dialog = screen.getByRole('dialog', { name: '封面类型' })
    const root = document.documentElement
    fireEvent.click(screen.getByRole('radio', { name: '浅色' }))
    expect(root).toHaveAttribute('data-player-theme', 'light')
    expect(getPreferences().theme).toBe('dark')
    expect(screen.getByRole('radio', { name: '浅色' })).toBeChecked()
    expect(onClose).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole('radio', { name: '跟随全局' }))
    expect(root).toHaveAttribute('data-player-theme', 'dark')
    fireEvent.click(screen.getByRole('radio', { name: '跟随系统' }))
    expect(root).toHaveAttribute('data-player-theme', 'light')
    expect(root).toHaveAttribute('data-theme', 'dark')
    fireEvent(dialog, new Event('cancel', { cancelable: true }))
    expect(onClose).toHaveBeenCalledTimes(1)
    expect(onToggleImmersive).not.toHaveBeenCalled()
  } finally {
    stop()
    delete document.documentElement.dataset.playerTheme
    delete document.documentElement.dataset.theme
  }
})

it.each([false, true])('沉浸开关切换一次再关闭（当前沉浸 %s）', (immersive) => {
  const { onClose, onToggleImmersive } = mount(immersive)
  fireEvent.click(screen.getByRole('button', { name: immersive ? '退出沉浸模式' : '进入沉浸模式' }))
  expect(onToggleImmersive).toHaveBeenCalledTimes(1)
  expect(onClose).toHaveBeenCalledTimes(1)
  expect(onToggleImmersive.mock.invocationCallOrder[0]).toBeLessThan(onClose.mock.invocationCallOrder[0])
})
