import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { Tooltips } from './Tooltips'

afterEach(() => {
  cleanup()
  vi.useRealTimers()
  vi.restoreAllMocks()
})

function mount() {
  vi.useFakeTimers()
  const view = render(
    <>
      <Tooltips />
      <button data-tooltip="加入播放队列" aria-label="将歌曲加入队列">
        <span>图标</span>
      </button>
    </>,
  )
  const button = screen.getByRole('button')
  vi.spyOn(button, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 36, 36))
  return { button, ...view }
}

it('悬停跨过子图标时不闪烁，短暂停留不出现提示，滚动后取消描述', () => {
  const { button } = mount()
  const icon = screen.getByText('图标')
  fireEvent.pointerOver(icon, { pointerType: 'mouse' })
  vi.advanceTimersByTime(120)
  fireEvent.pointerOut(icon)
  vi.advanceTimersByTime(300)
  expect(screen.queryByRole('tooltip')).toBeNull()
  fireEvent.pointerOver(button, { pointerType: 'mouse' })
  vi.advanceTimersByTime(240)
  const tip = screen.getByRole('tooltip')
  expect(tip).toHaveTextContent('加入播放队列')
  expect(button).toHaveAttribute('aria-describedby', tip.id)
  expect(tip.style.top).toBe('44px')
  fireEvent.pointerOut(button, { relatedTarget: icon })
  fireEvent.pointerOver(icon)
  expect(screen.getByRole('tooltip')).toBe(tip)
  fireEvent.scroll(document)
  expect(screen.queryByRole('tooltip')).toBeNull()
  expect(button).not.toHaveAttribute('aria-describedby')
})

it('键盘焦点立即显示，Esc 不挡按键，卸载不残留浮层', () => {
  const { button, unmount } = mount()
  button.focus()
  expect(screen.getByRole('tooltip')).toBeVisible()
  expect(fireEvent.keyDown(button, { key: 'Escape' })).toBe(true)
  expect(screen.queryByRole('tooltip')).toBeNull()
  fireEvent.pointerOver(button)
  vi.advanceTimersByTime(240)
  expect(screen.getByRole('tooltip')).toBeVisible()
  unmount()
  expect(screen.queryByRole('tooltip')).toBeNull()
})

it('触屏轻点不弹出鼠标提示，保留已有描述', () => {
  const { button } = mount()
  button.setAttribute('aria-describedby', 'existing')
  fireEvent.pointerOver(button, { pointerType: 'touch' })
  vi.advanceTimersByTime(500)
  expect(screen.queryByRole('tooltip')).toBeNull()
  button.focus()
  expect(screen.getByRole('tooltip')).toBeVisible()
  fireEvent.pointerDown(button)
  expect(screen.queryByRole('tooltip')).toBeNull()
  expect(button).toHaveAttribute('aria-describedby', 'existing')
})

it('导航文字可见时不重复提示，折叠成纯图标后支持悬停和键盘提示', () => {
  vi.useFakeTimers()
  const { container } = render(
    <>
      <Tooltips />
      <nav className="main-nav">
        <a href="/audiobooks" data-tooltip="听书" aria-label="听书">
          <span aria-hidden="true" className="nav-symbol" />
          <span className="nav-name">听书</span>
        </a>
      </nav>
    </>,
  )
  const link = screen.getByRole('link', { name: '听书' })
  const icon = container.querySelector('.nav-symbol')!
  vi.spyOn(link, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 52, 52))
  fireEvent.pointerOver(icon)
  vi.advanceTimersByTime(300)
  expect(screen.queryByRole('tooltip')).toBeNull()
  link.focus()
  expect(screen.queryByRole('tooltip')).toBeNull()
  link.blur()
  screen.getByText('听书').style.display = 'none'
  fireEvent.pointerOver(icon)
  vi.advanceTimersByTime(300)
  expect(screen.getByRole('tooltip')).toHaveTextContent('听书')
  fireEvent.pointerOut(icon)
  link.focus()
  expect(screen.getByRole('tooltip')).toHaveTextContent('听书')
})
