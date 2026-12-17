import { afterEach, beforeAll, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, within, waitFor } from '@testing-library/react'
import { StrictMode } from 'react'
import { APP_VERSION } from '../lib/version'
import { AboutSettings } from './AboutSettings'
beforeAll(() => {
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
const click = (name: string) => fireEvent.click(screen.getByRole('button', { name }))
it('常见问题和协议可离线查看，不自动联网检查更新', () => {
  const fetcher = vi.fn()
  vi.stubGlobal('fetch', fetcher)
  render(<AboutSettings />)
  expect(screen.getByText('Web / NAS · v' + APP_VERSION)).toBeVisible()
  expect(screen.getByRole('heading', { name: '常见问题' })).toBeVisible()
  expect(screen.getByRole('link', { name: '反馈问题' })).toHaveAttribute(
    'href',
    'https://github.com/Raving4934/Melora/issues',
  )
  expect(screen.getByRole('link', { name: '项目主页' })).toHaveAttribute(
    'href',
    'https://github.com/Raving4934/Melora',
  )
  fireEvent.click(screen.getByText('如何与安卓同步？'))
  expect(screen.getByText(/WebDAV.*「同步我的记录」/)).toBeVisible()
  expect(screen.queryByRole('dialog')).toBeNull()
  expect(screen.getByText('如何与安卓同步？').closest('details')).toHaveAttribute('open')
  for (const [name, file] of [
    ['用户协议', 'LICENSE'],
    ['免责声明', 'DISCLAIMER.md'],
  ]) {
    click(name!)
    const dialog = screen.getByRole('dialog', { name })
    expect(within(dialog).getByRole('link')).toHaveAttribute(
      'href',
      'https://github.com/Raving4934/Melora/blob/main/' + file,
    )
    fireEvent(dialog, new Event('cancel', { cancelable: true }))
    expect(screen.queryByRole('dialog')).toBeNull()
  }
  expect(fetcher).not.toHaveBeenCalled()
})
it('检查失败后可重试，显示 Web 正式版并跳转对应发布页', async () => {
  const fetcher = vi
    .fn()
    .mockResolvedValueOnce(new Response(null, { status: 503 }))
    .mockResolvedValueOnce(
      Response.json(
        ['android-v98.0.0', 'v20.3.9'].map((tag_name) => ({ tag_name, draft: false, prerelease: false })),
      ),
    )
  vi.stubGlobal('fetch', fetcher)
  render(
    <StrictMode>
      <AboutSettings />
    </StrictMode>,
  )
  click('检查更新')
  await screen.findByText('暂时无法检查更新')
  click('重试')
  expect(await screen.findByText('发现新版本 v20.3.9')).toBeVisible()
  expect(screen.getByRole('link', { name: '查看新版发布说明' })).toHaveAttribute(
    'href',
    'https://github.com/Raving4934/Melora/releases/tag/v20.3.9',
  )
  expect(fetcher).toHaveBeenCalledTimes(2)
})
it('关闭时取消进行中的检查', async () => {
  const fetcher = vi.fn(
    (_link: string, options: RequestInit) =>
      new Promise<Response>((_, reject) =>
        options.signal!.addEventListener('abort', () => reject(new Error('cancel'))),
      ),
  )
  vi.stubGlobal('fetch', fetcher)
  render(<AboutSettings />)
  click('检查更新')
  await waitFor(() => expect(fetcher).toHaveBeenCalledOnce())
  click('关闭')
  expect(fetcher.mock.calls[0]![1].signal!.aborted).toBe(true)
})
