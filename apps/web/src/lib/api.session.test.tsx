import { act, cleanup, render, screen } from '@testing-library/react'
import { QueryClientProvider } from '@tanstack/react-query'
import { afterEach, describe, expect, it } from 'vitest'
import { queryClient, SessionProvider, useDownloadMode, useServerDownloads } from './api'
import type { Session } from './types'

function DownloadModeProbe() {
  const mode = useDownloadMode()
  const server = useServerDownloads()
  return (
    <>
      <output data-testid="download-mode">{mode}</output>
      <output data-testid="server-downloads">{String(server)}</output>
    </>
  )
}

afterEach(() => {
  cleanup()
  queryClient.clear()
})

describe('SessionProvider / download mode', () => {
  it('应用树共享下载模式并响应会话变动', () => {
    const nasSession: Session = { authenticated: true, required: false, deployMode: 'nas' }
    const { rerender } = render(
      <QueryClientProvider client={queryClient}>
        <SessionProvider session={nasSession}>
          <DownloadModeProbe />
        </SessionProvider>
      </QueryClientProvider>,
    )
    expect(screen.getByTestId('download-mode')).toHaveTextContent('server')

    rerender(
      <QueryClientProvider client={queryClient}>
        <SessionProvider
          session={{ ...nasSession, deployMode: 'cloud', downloadMode: 'browser', serverDownloads: true }}
        >
          <DownloadModeProbe />
        </SessionProvider>
      </QueryClientProvider>,
    )
    expect(screen.getByTestId('download-mode')).toHaveTextContent('browser')
    expect(screen.getByTestId('server-downloads')).toHaveTextContent('true')
  })

  it('Provider 外兼容已有 auth/session 缓存快照', () => {
    queryClient.setQueryData(['/auth/session'], {
      authenticated: true,
      required: false,
      deployMode: 'cloud',
    } satisfies Session)
    render(
      <QueryClientProvider client={queryClient}>
        <DownloadModeProbe />
      </QueryClientProvider>,
    )
    expect(screen.getByTestId('download-mode')).toHaveTextContent('disabled')
  })

  it('Provider 外只响应 auth/session 下载模式变化', () => {
    render(
      <QueryClientProvider client={queryClient}>
        <DownloadModeProbe />
      </QueryClientProvider>,
    )
    expect(screen.getByTestId('download-mode')).toHaveTextContent('server')

    act(() => {
      queryClient.setQueryData(['/unrelated'], { value: 1 })
      queryClient.setQueryData(['/auth/session'], {
        authenticated: true,
        required: false,
        deployMode: 'cloud',
      } satisfies Session)
    })
    expect(screen.getByTestId('download-mode')).toHaveTextContent('disabled')

    act(() =>
      queryClient.setQueryData(['/auth/session'], {
        authenticated: true,
        required: false,
        deployMode: 'cloud',
        downloadMode: 'server',
        serverDownloads: false,
      } satisfies Session),
    )
    expect(screen.getByTestId('download-mode')).toHaveTextContent('browser')
    expect(screen.getByTestId('server-downloads')).toHaveTextContent('false')
  })
})
