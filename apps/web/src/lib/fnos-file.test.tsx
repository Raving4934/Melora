import { QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { StrictMode } from 'react'
import { MemoryRouter } from 'react-router'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { player, usePlayer } from '../stores/player'
import { useUI } from '../stores/ui'
import { queryClient } from './api'
import { FnosFileDetailsButton, FnosFileLaunch, readFnosFileLaunch } from './fnos-file'
import type { Track } from './types'

const host = vi.hoisted(() => ({ base: '/app/melora', available: true, details: vi.fn() }))
vi.mock('./base', () => ({
  get appBasePath() {
    return host.base
  },
  appURL: (path: string) => host.base + path,
  apiURL: (path: string) => host.base + '/api/v1' + path,
}))
vi.mock('./fnos', () => ({
  useFnosHost: () => host.available,
  showFnosFileDetails: host.details,
}))

const path = '/vol1/1000/音乐/示例 + 与 &.wav'
const track: Track = {
  id: 'local:' + '1'.repeat(64),
  providerId: 'local',
  title: '示例',
  artist: '',
  album: '',
  duration: 1,
  coverUrl: '',
  qualities: [],
  canDownload: true,
}
const json = (value: unknown, status = 200) =>
  new Response(JSON.stringify(value), { status, headers: { 'Content-Type': 'application/json' } })

beforeEach(() => {
  host.base = '/app/melora'
  host.available = true
  host.details.mockReset().mockResolvedValue(undefined)
  queryClient.setQueryData(['/auth/session'], {
    authMode: 'fnos',
    authenticated: true,
    csrfToken: 'fixture-token',
  })
  usePlayer.setState(usePlayer.getInitialState())
  vi.stubGlobal('fetch', vi.fn())
})

afterEach(() => {
  cleanup()
  queryClient.clear()
  window.history.replaceState(null, '', '/')
  useUI.setState(useUI.getInitialState())
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

it.each(['/app/melora', '/app/melora/'])('读取 %s 的打开文件指令后清除地址栏路径', (entry) => {
  const params = new URLSearchParams({ path, other: 'keep' })
  window.history.replaceState(null, '', entry + '?' + params.toString() + '#fragment')
  const historySize = window.history.length

  expect(readFnosFileLaunch()).toBe(path)
  expect(location.pathname + location.search + location.hash).toBe(
    '/app/melora/local-music?other=keep#fragment',
  )
  expect(window.history.length).toBe(historySize)
  expect(readFnosFileLaunch()).toBeNull()
})

it('忽略非飞牛入口，拒绝重复路径参数并清除原值', () => {
  host.base = ''
  window.history.replaceState(null, '', '/?path=' + encodeURIComponent(path))
  expect(readFnosFileLaunch()).toBeNull()
  expect(location.pathname).toBe('/')

  host.base = '/app/melora'
  window.history.replaceState(null, '', '/app/melora/local-music?path=' + encodeURIComponent(path))
  expect(readFnosFileLaunch()).toBeNull()

  window.history.replaceState(
    null,
    '',
    '/app/melora/?path=' + encodeURIComponent(path) + '&path=/vol1/other.wav',
  )
  expect(readFnosFileLaunch()).toBe('')
  expect(location.search).toBe('')
})

function mountLaunch(onHandled = vi.fn()) {
  render(
    <StrictMode>
      <QueryClientProvider client={queryClient}>
        <MemoryRouter initialEntries={['/local-music']}>
          <FnosFileLaunch path={path} enabled onHandled={onHandled} />
        </MemoryRouter>
      </QueryClientProvider>
    </StrictMode>,
  )
  return onHandled
}

it('飞牛打开文件使用带会话校验的单次查找，播放返回的本地歌曲', async () => {
  vi.mocked(fetch).mockResolvedValueOnce(json(track))
  const play = vi.spyOn(player, 'play').mockResolvedValue(undefined)
  const handled = mountLaunch()

  await waitFor(() => expect(handled).toHaveBeenCalledOnce())
  expect(play).toHaveBeenCalledExactlyOnceWith(track)
  expect(fetch).toHaveBeenCalledExactlyOnceWith(
    '/app/melora/api/v1/local-music/open-file',
    expect.objectContaining({ method: 'POST', body: JSON.stringify({ path }) }),
  )
  const options = vi.mocked(fetch).mock.calls[0]?.[1]
  expect(new Headers(options?.headers).get('X-Melora-CSRF')).toBe('fixture-token')
})

it('文件查找期间手动选歌后放弃迟到的打开请求', async () => {
  let resolve!: (response: Response) => void
  vi.mocked(fetch).mockImplementationOnce(() => new Promise((done) => (resolve = done)))
  const play = vi.spyOn(player, 'play').mockResolvedValue(undefined)
  const handled = mountLaunch()
  await waitFor(() => expect(fetch).toHaveBeenCalledOnce())
  act(() => usePlayer.setState({ track: { ...track, id: 'local:' + '2'.repeat(64) }, loading: true }))
  resolve(json(track))

  await waitFor(() => expect(handled).toHaveBeenCalledOnce())
  expect(vi.mocked(fetch).mock.calls[0]?.[1]?.signal?.aborted).toBe(true)
  expect(play).not.toHaveBeenCalled()
  expect(useUI.getState().toast).toBeNull()
})

it('SDK 就绪时本地歌曲可查看系统详情，服务器核实后才把路径交给飞牛', async () => {
  const close = vi.fn()
  host.available = false
  const view = render(<FnosFileDetailsButton track={track} onClose={close} />)
  expect(screen.queryByRole('button', { name: '查看飞牛文件详情' })).not.toBeInTheDocument()

  host.available = true
  view.rerender(<FnosFileDetailsButton track={{ ...track, providerId: 'wy' }} onClose={close} />)
  expect(screen.queryByRole('button', { name: '查看飞牛文件详情' })).not.toBeInTheDocument()

  vi.mocked(fetch).mockResolvedValueOnce(json({ path }))
  view.rerender(<FnosFileDetailsButton track={track} onClose={close} />)
  fireEvent.click(screen.getByRole('button', { name: '查看飞牛文件详情' }))
  await waitFor(() => expect(host.details).toHaveBeenCalledExactlyOnceWith(path))
  expect(fetch).toHaveBeenCalledExactlyOnceWith(
    `/app/melora/api/v1/local-music/${encodeURIComponent(track.id)}/file-path`,
    expect.objectContaining({ credentials: 'same-origin' }),
  )
  expect(close).toHaveBeenCalledOnce()
})

it('曲库文件详情请求失败时不调用宿主，并提供重试提示', async () => {
  vi.mocked(fetch).mockResolvedValueOnce(
    json({ error: { code: 'not_found', message: '请求的资源不存在' } }, 404),
  )
  render(<FnosFileDetailsButton track={track} onClose={vi.fn()} />)
  fireEvent.click(screen.getByRole('button', { name: '查看飞牛文件详情' }))
  await waitFor(() => expect(useUI.getState().toast?.message).toContain('请确认文件仍在曲库后重试'))
  expect(host.details).not.toHaveBeenCalled()
})
