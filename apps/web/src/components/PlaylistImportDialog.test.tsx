import { QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { StrictMode } from 'react'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { queryClient } from '../lib/api'
import type { PlaylistImportPreview } from '../lib/playlist-import'
import type { Track, UserPlaylist } from '../lib/types'
import { useUI } from '../stores/ui'
import { PlaylistAutoUpdateSetting } from './PlaylistAutoUpdateSetting'
import { PlaylistImportDialog } from './PlaylistImportDialog'
import { userPlaylistPath } from './UserPlaylists'

const importPath = '/api/v1/library/playlist-import'
const share = '朋友分享的歌单：放松一刻 https://music.163.com/playlist?id=42'
const song: Track = {
  id: 'wy:1',
  providerId: 'wy',
  title: '叶间风',
  artist: '演出者',
  album: '',
  duration: 60,
  coverUrl: '',
  qualities: [],
  canDownload: false,
}
const preview: PlaylistImportPreview = {
  token: 'preview-1',
  source: { id: 'wy:playlist_42', source: 'wy', value: 'https://music.163.com/playlist?id=42' },
  title: '放松一刻',
  coverUrl: '',
  total: 1,
  tracks: [song],
  added: [song],
  removed: [],
  addedCount: 1,
  removedCount: 0,
  duplicates: [],
  partial: false,
  changed: true,
}
const saved: UserPlaylist = {
  id: 'local:quiet',
  providerId: 'local',
  title: preview.title,
  description: '',
  coverUrl: '',
  trackCount: 1,
  tracks: [song],
  importSource: preview.source,
  createdAt: '2026-12-18T00:00:00Z',
  updatedAt: '2026-12-18T00:00:00Z',
}
const json = (value: unknown, status?: number) => Response.json(value, { status })
const routes = new Map<string, (body: unknown) => Response | Promise<Response>>()
let calls: { path: string; method: string; body: unknown }[] = []

beforeEach(() => {
  HTMLDialogElement.prototype.showModal = function () {
    this.open = true
  }
  HTMLDialogElement.prototype.close = function () {
    this.open = false
  }
  calls = []
  vi.stubGlobal('fetch', (path: string, { method = 'GET', body }: RequestInit = {}) => {
    const payload = body ? JSON.parse(String(body)) : undefined
    calls.push({ path, method, body: payload })
    const route = routes.get(method + ' ' + path)
    if (!route) return Promise.resolve(json([], 200))
    return Promise.resolve(route(payload))
  })
  routes.set('POST ' + importPath + '/commit', () => json(saved))
})
afterEach(() => {
  cleanup()
  queryClient.clear()
  routes.clear()
  useUI.setState({ toast: null })
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})
function show(children: React.ReactNode) {
  return render(<QueryClientProvider client={queryClient}>{children}</QueryClientProvider>)
}
const click = (name: string) => fireEvent.click(screen.getByRole('button', { name }))
function paste() {
  fireEvent.change(screen.getByRole('textbox', { name: '歌单分享链接或文本' }), { target: { value: share } })
  click('读取歌单')
}

it('分享文本先预览，确认后只提交预览令牌，并写入同一自建歌单缓存', async () => {
  const onSaved = vi.fn()
  routes.set('POST ' + importPath + '/preview', () => json(preview))
  show(<PlaylistImportDialog onClose={vi.fn()} onSaved={onSaved} />)
  expect(screen.getByRole('button', { name: '导入歌单' })).toBeDisabled()
  paste()
  await screen.findByRole('region', { name: '歌单预览' })
  expect(screen.getByText(song.title)).toBeVisible()
  expect(calls).toEqual([{ method: 'POST', path: importPath + '/preview', body: { source: share } }])
  click('导入歌单')
  await waitFor(() => expect(onSaved).toHaveBeenCalledWith(saved))
  expect(calls.at(-1)?.body).toEqual({ token: preview.token })
  expect(queryClient.getQueryData([userPlaylistPath(saved.id)])).toEqual(saved)
})

it('已导入的来源能选择目标更新，部分读取显示差异，返回仍能选择另存副本', async () => {
  const duplicates = [saved, { ...saved, id: 'local:copy', title: '出行' }].map(({ id, title }) => ({
    id,
    title,
  }))
  routes.set('POST ' + importPath + '/preview', (body) =>
    'source' in (body as object)
      ? json({ ...preview, duplicates })
      : json({
          ...preview,
          token: 'update-2',
          duplicates: [],
          partial: true,
          warning: '第 2 页未读完，保留现有歌曲。',
        }),
  )
  show(<PlaylistImportDialog initial={{ source: preview.source.id }} onClose={vi.fn()} onSaved={vi.fn()} />)
  await screen.findByText('已导入相同来源')
  fireEvent.change(screen.getByRole('combobox', { name: '选择要更新的歌单' }), {
    target: { value: 'local:copy' },
  })
  click('更新已有歌单')
  const review = await screen.findByRole('region', { name: '更新预览' })
  expect(review).toHaveTextContent('第 2 页未读完，保留现有歌曲。')
  expect(within(review).getByText('新增 1 首')).toBeVisible()
  expect(within(review).getByText('移除 0 首')).toBeVisible()
  expect(calls[1].body).toEqual({ playlistId: 'local:copy' })
  expect(calls).toHaveLength(2)
  click('返回导入')
  click('另存为副本')
  await waitFor(() => expect(calls.at(-1)?.body).toEqual({ token: preview.token, copy: true }))
})

it('手动更新在 StrictMode 下只首读一次，过期的预览可重新读取，确认才保存差异', async () => {
  let attempts = 0
  routes.set('POST ' + importPath + '/preview', () =>
    json({
      ...preview,
      token: `update-${++attempts}`,
      added: [],
      addedCount: 0,
      removed: [song],
      removedCount: 1,
    }),
  )
  const commit = vi.fn((body: unknown) =>
    (body as { token: string }).token === 'update-1'
      ? json({ error: { code: 'preview_expired', message: '预览已失效，请重新读取歌单。' } }, 409)
      : json(saved),
  )
  routes.set('POST ' + importPath + '/commit', commit)
  const onSaved = vi.fn()
  show(
    <StrictMode>
      <PlaylistImportDialog
        initial={{ playlistId: saved.id }}
        heading={saved}
        onClose={vi.fn()}
        onSaved={onSaved}
      />
    </StrictMode>,
  )
  expect(await screen.findByText('移除 1 首')).toBeVisible()
  expect(attempts).toBe(1)
  expect(commit).not.toHaveBeenCalled()
  click('确认更新')
  expect(await screen.findByRole('alert')).toHaveTextContent('预览已失效')
  expect(screen.getByRole('button', { name: '确认更新' })).toBeDisabled()
  const original = screen.getByRole('region', { name: '更新预览' })
  click('重新读取')
  expect(screen.getByRole('region', { name: '更新预览' })).toBe(original)
  await waitFor(() => expect(screen.getByRole('button', { name: '确认更新' })).toBeEnabled())
  click('确认更新')
  await waitFor(() => expect(onSaved).toHaveBeenCalledOnce())
  expect(commit.mock.calls.map(([request]) => request)).toEqual([
    { token: 'update-1' },
    { token: 'update-2' },
  ])
})

it('取消读取后不接收迟到的预览，也不写入歌单', async () => {
  let complete!: (response: Response) => void
  const delay = new Promise<Response>((resolve) => (complete = resolve))
  const onSaved = vi.fn()
  routes.set('POST ' + importPath + '/preview', () => delay)
  const { unmount } = show(<PlaylistImportDialog onClose={() => unmount()} onSaved={onSaved} />)
  paste()
  expect(await screen.findByRole('status')).toHaveTextContent('正在读取在线歌单')
  click('取消')
  await act(async () => complete(json(preview)))
  expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
  expect(calls).toHaveLength(1)
  expect(onSaved).not.toHaveBeenCalled()
  expect(queryClient.getQueryData([userPlaylistPath(saved.id)])).toBeUndefined()
})

it('后台更新读取服务端默认值，一次写入后以确认值更新开关', async () => {
  const path = importPath + '/settings'
  routes.set('GET ' + path, () => json({ enabled: false }))
  routes.set('PATCH ' + path, () => json({ enabled: true }))
  show(<PlaylistAutoUpdateSetting />)
  const toggle = screen.getByRole('switch', { name: '自动更新在线歌单' })
  expect(toggle).not.toBeChecked()
  await waitFor(() => expect(toggle).toHaveAttribute('aria-disabled', 'false'))
  fireEvent.click(toggle)
  await waitFor(() => expect(toggle).toBeChecked())
  expect(calls.filter(({ method }) => method === 'PATCH')).toEqual([
    { path, method: 'PATCH', body: { enabled: true } },
  ])
})
