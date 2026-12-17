import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { LocalSortSheet } from './LocalSortSheet'

function callbacks() {
  return { onFieldChange: vi.fn(), onDirectionChange: vi.fn(), onClose: vi.fn() }
}

beforeEach(() => {
  HTMLDialogElement.prototype.showModal = function () {
    this.setAttribute('open', '')
  }
  HTMLDialogElement.prototype.close = function () {
    this.removeAttribute('open')
  }
})

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

it('显示排序字段和当前选择，点选字段后更新并关闭', () => {
  const handlers = callbacks()
  render(<LocalSortSheet field="size" descending={false} {...handlers} />)

  const dialog = screen.getByRole('dialog', { name: '排序方式' })
  const options = within(dialog).getByRole('group', { name: '排序字段' })
  expect(
    within(options)
      .getAllByRole('button')
      .map((button) => button.getAttribute('aria-label')),
  ).toEqual(['文件名', '歌曲名', '歌手', '专辑', '年份', '大小', '修改时间'])
  const selected = within(options).getByRole('button', { pressed: true, name: '大小' })
  expect(selected).toHaveAccessibleDescription('按文件占用磁盘大小排布')
  fireEvent.click(within(options).getByRole('button', { name: '专辑' }))
  expect(handlers.onFieldChange).toHaveBeenCalledExactlyOnceWith('album')
  expect(handlers.onClose).toHaveBeenCalledOnce()
})

it('切换方向会留在弹窗内，并使用父页面返回的方向', () => {
  const handlers = callbacks()
  const { rerender } = render(<LocalSortSheet field="fileName" descending={false} {...handlers} />)
  const direction = within(screen.getByRole('group', { name: '排序方向' }))
  expect(direction.getByRole('button', { name: '升序', pressed: true })).toBeVisible()
  const descending = direction.getByRole('button', { name: '降序', pressed: false })
  fireEvent.click(descending)
  expect(handlers.onDirectionChange).toHaveBeenCalledExactlyOnceWith(true)
  expect(handlers.onClose).not.toHaveBeenCalled()

  rerender(<LocalSortSheet field="fileName" descending {...handlers} />)
  expect(direction.getByRole('button', { name: '降序', pressed: true })).toBe(descending)
  fireEvent.click(direction.getByRole('button', { name: '升序' }))
  expect(handlers.onDirectionChange).toHaveBeenLastCalledWith(false)
})

it('随宽度切换 Modal 位置，关闭和键盘取消走同一回调', () => {
  const compact = Object.assign(new EventTarget(), { matches: false })
  vi.stubGlobal('matchMedia', () => compact)
  const handlers = callbacks()
  render(<LocalSortSheet field="fileName" descending={false} {...handlers} />)

  const dialog = screen.getByRole('dialog', { name: '排序方式' })
  expect(dialog).not.toHaveAttribute('data-sheet')
  compact.matches = true
  act(() => {
    compact.dispatchEvent(new Event('change'))
  })
  expect(dialog).toHaveAttribute('data-sheet')
  fireEvent.click(within(dialog).getByRole('button', { name: '关闭' }))
  expect(handlers.onClose).toHaveBeenCalledOnce()

  const cancel = new Event('cancel', { cancelable: true })
  fireEvent(dialog, cancel)
  expect(cancel.defaultPrevented).toBe(true)
  expect(handlers.onClose).toHaveBeenCalledTimes(2)
})
