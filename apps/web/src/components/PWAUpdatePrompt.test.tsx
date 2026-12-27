import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { registerPWA } from '../lib/pwa'
import { player } from '../stores/player'
import { PWAUpdatePrompt } from './PWAUpdatePrompt'

afterEach(cleanup)

it('升级失败后可以推迟，重新展开仍可重试，失败不暂停播放或刷新', async () => {
  const pause = vi.spyOn(player, 'pause')
  const reload = vi.fn()
  const waiting = Object.assign(new EventTarget(), { state: 'installed', postMessage: vi.fn() })
  const registration = Object.assign(new EventTarget(), { waiting })
  const container = Object.assign(new EventTarget(), {
    controller: null,
    register: vi.fn().mockResolvedValue(registration),
  })
  const doc = document.implementation.createHTMLDocument()
  doc.head.innerHTML = '<base href="https://nas.example/app/melora/">'
  await registerPWA({ enabled: true, secure: true, doc, container, reload })
  render(<PWAUpdatePrompt />)
  fireEvent.click(screen.getByRole('button', { name: '更新页面' }))
  await act(async () => {
    waiting.state = 'redundant'
    waiting.dispatchEvent(new Event('statechange'))
  })
  expect(await screen.findByText(/更新尚未就绪/)).toBeVisible()
  fireEvent.click(screen.getByRole('button', { name: '稍后' }))
  expect(screen.queryByRole('region', { name: '页面更新' })).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: '有新版本' }))
  fireEvent.click(screen.getByRole('button', { name: '更新页面' }))
  expect(await screen.findByText(/更新尚未就绪/)).toBeVisible()
  expect(reload).not.toHaveBeenCalled()
  expect(pause).not.toHaveBeenCalled()
})
