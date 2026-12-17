import { fireEvent, render, screen } from '@testing-library/react'
import { expect, it, vi } from 'vitest'
import { SettingsChoice } from './SettingsChoice'

it('打开后忽略位置未变的迟到滚动，实际滚动设置页时正常收起菜单', () => {
  const pick = vi.fn()
  const { container } = render(
    <section>
      <SettingsChoice
        id="concurrency"
        label="同时下载任务数"
        value="1"
        options={[
          { value: '1', label: '1 个任务' },
          { value: '2', label: '2 个任务' },
        ]}
        onChange={pick}
      />
    </section>,
  )
  const trigger = screen.getByRole('combobox', { name: '同时下载任务数' })
  const scroller = container.querySelector('section')!
  let top = 208
  vi.spyOn(trigger, 'getBoundingClientRect').mockImplementation(() => new DOMRect(26, top, 334, 44))

  fireEvent.click(trigger)
  fireEvent.scroll(scroller)
  const menu = screen.getByRole('listbox')
  fireEvent.scroll(menu)
  fireEvent.click(screen.getByRole('option', { name: '2 个任务' }))
  expect(pick).toHaveBeenCalledExactlyOnceWith('2')
  expect(trigger).toHaveAttribute('aria-expanded', 'false')

  fireEvent.click(trigger)
  top -= 48
  fireEvent.scroll(scroller)
  expect(trigger).toHaveAttribute('aria-expanded', 'false')
})
