import { QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { useState, type ReactNode } from 'react'
import { MemoryRouter, Route, Routes, useNavigate } from 'react-router'
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { queryClient } from '../lib/api'
import { currentDataGeneration } from '../lib/data-identity'
import type { Track, UserPlaylist } from '../lib/types'
import { LibraryPage } from '../pages/Library'
import { UserPlaylistPage } from '../pages/UserPlaylist'
import { useUI } from '../stores/ui'
import { ClientDataBoundary } from './ClientDataBoundary'
import {
  AddToPlaylistDialog,
  cacheUserPlaylist,
  PlaylistEditor,
  PlaylistFields,
  userPlaylistPath,
  userPlaylistsPath,
} from './UserPlaylists'

const playlist = (id: string): UserPlaylist => ({
  id,
  providerId: 'local',
  title: id,
  description: '',
  coverUrl: '',
  trackCount: 0,
  createdAt: '2026-09-07T00:00:00Z',
  updatedAt: '2026-09-07T00:00:00Z',
})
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
  queryClient.clear()
  useUI.setState({ playlistTracks: null, toast: null })
  vi.unstubAllGlobals()
})
function compactViewport() {
  const media = Object.assign(new EventTarget(), { matches: true })
  vi.stubGlobal('matchMedia', () => media)
  return media
}

describe('新建歌单抽屉', () => {
  function openEditor() {
    function Entry() {
      const [open, setOpen] = useState(false)
      return (
        <>
          <button onClick={() => setOpen(true)}>打开新建表单</button>
          {open && <PlaylistEditor onClose={() => setOpen(false)} onSaved={vi.fn()} />}
        </>
      )
    }
    render(<Entry />)
    const opener = screen.getByRole('button', { name: '打开新建表单' })
    opener.focus()
    fireEvent.click(opener)
    return {
      opener,
      dialog: screen.getByRole<HTMLDialogElement>('dialog', { name: '新建歌单' }),
      name: screen.getByLabelText('歌单名称'),
    }
  }

  it('小屏显示抽屉，拉宽后保留同一表单、输入值和焦点', () => {
    const media = compactViewport()
    const { dialog, name } = openEditor()
    expect(dialog).toHaveAttribute('data-sheet')
    expect(name).toHaveFocus()
    fireEvent.change(name, { target: { value: '雨天' } })

    act(() => {
      media.matches = false
      media.dispatchEvent(new Event('change'))
    })
    expect(screen.getByRole('dialog', { name: '新建歌单' })).toBe(dialog)
    expect(dialog).not.toHaveAttribute('data-sheet')
    expect(name).toHaveValue('雨天')
    expect(name).toHaveFocus()
    expect(screen.getByRole('button', { name: '创建歌单' })).toBeEnabled()
  })

  it('输入框滑动保留表单，下拉标题收起并恢复入口焦点', () => {
    compactViewport()
    const { dialog, name, opener } = openEditor()
    function swipe(target: Element) {
      const down = { isPrimary: true, button: 0, pointerId: 1, clientY: 16 }
      fireEvent.pointerDown(target, down)
      fireEvent.pointerMove(target, { ...down, clientY: 110 })
      fireEvent.pointerUp(target, { ...down, clientY: 110 })
    }
    swipe(name)
    expect(dialog).toBeVisible()
    swipe(dialog.querySelector('header')!)
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(opener).toHaveFocus()
  })

  it('键盘打开后按可见视口收缩，浏览器上移时更新底部位置', () => {
    compactViewport()
    vi.stubGlobal('innerHeight', 740)
    const viewport = Object.assign(new EventTarget(), { height: 740, offsetTop: 0, scale: 1 })
    vi.stubGlobal('visualViewport', viewport)
    const { dialog, name, opener } = openEditor()
    fireEvent.change(name, { target: { value: '短窗歌单' } })
    viewport.height = 220
    viewport.dispatchEvent(new Event('resize'))
    expect(dialog.style.getPropertyValue('--sheet-viewport-height')).toBe('220px')
    expect(dialog.style.getPropertyValue('--sheet-viewport-bottom')).toBe('520px')
    viewport.offsetTop = 100
    viewport.dispatchEvent(new Event('scroll'))
    expect(dialog.style.getPropertyValue('--sheet-viewport-bottom')).toBe('420px')
    expect(name).toHaveValue('短窗歌单')
    expect(screen.getByRole('button', { name: '创建歌单' })).toBeEnabled()
    viewport.height = 740
    viewport.offsetTop = 0
    viewport.dispatchEvent(new Event('resize'))
    expect(dialog.style.getPropertyValue('--sheet-viewport-height')).toBe('')
    expect(dialog.style.getPropertyValue('--sheet-viewport-bottom')).toBe('')
    fireEvent(dialog, new Event('cancel', { cancelable: true }))
    expect(opener).toHaveFocus()
  })
})

describe('自建歌单缓存与表单稳定性', () => {
  it('编辑已有歌单保持卡片原顺序，不先跳到第一位再回弹', async () => {
    const first = playlist('local:first')
    const second = playlist('local:second')
    queryClient.setQueryData([userPlaylistsPath], [first, second])
    await cacheUserPlaylist({ ...second, title: '新标题' })
    expect(queryClient.getQueryData<UserPlaylist[]>([userPlaylistsPath])?.map((item) => item.id)).toEqual([
      first.id,
      second.id,
    ])
    expect(queryClient.getQueryData<UserPlaylist[]>([userPlaylistsPath])?.[1]?.title).toBe('新标题')
    expect(second.title).toBe('local:second')
  })
  it('跨入口添加后才收到同一毫秒内的旧排序回执，保留详情和摘要的新版本', async () => {
    const order = { ...playlist('local:version'), trackCount: 2, updatedAt: '2026-09-07T00:00:00.123456701Z' }
    const added = { ...order, trackCount: 3, updatedAt: '2026-09-07T00:00:00.123456702Z' }
    await cacheUserPlaylist(added)
    await cacheUserPlaylist(order)
    const key = [userPlaylistPath(added.id)]
    expect(queryClient.getQueryData(key)).toEqual(added)
    expect(queryClient.getQueryData([userPlaylistsPath])).toEqual([added])
    queryClient.removeQueries({ queryKey: key, exact: true })
    await cacheUserPlaylist(order)
    expect(queryClient.getQueryData(key)).toBeUndefined()
    expect(queryClient.getQueryData([userPlaylistsPath])).toEqual([added])
  })
  it('详情读取先发后回时保留已经收到的歌单更新', async () => {
    const older = { ...playlist('local:version'), trackCount: 2, updatedAt: '2026-09-07T00:00:00.123456701Z' }
    const newer = { ...older, trackCount: 3, updatedAt: '2026-09-07T00:00:00.123456702Z' }
    const key = [userPlaylistPath(older.id)]
    let finishRead!: (data: UserPlaylist) => void
    const read = queryClient.fetchQuery({
      queryKey: key,
      queryFn: () => new Promise<UserPlaylist>((resolve) => (finishRead = resolve)),
    })
    const settled = read.catch(() => undefined)
    await cacheUserPlaylist(newer)
    expect(queryClient.getQueryData(key)).toEqual(newer)
    finishRead(older)
    await settled
    expect(queryClient.getQueryData(key)).toEqual(newer)
  })
  it('新歌单插入顶部，摘要不复制全部歌曲而详情保留空集合', async () => {
    const existing = playlist('local:old')
    const created = { ...playlist('local:new'), tracks: [] }
    queryClient.setQueryData([userPlaylistsPath], [existing])
    await cacheUserPlaylist(created)
    expect(queryClient.getQueryData<UserPlaylist[]>([userPlaylistsPath])?.[0]).not.toHaveProperty('tracks')
    expect(queryClient.getQueryData([userPlaylistPath(created.id)])).toEqual(created)
    expect(queryClient.getQueryData<UserPlaylist[]>([userPlaylistsPath])).toHaveLength(2)
  })
  it('未访问过歌单页时仍能更新摘要，ID按路径段编码', async () => {
    const created = playlist('local:example')
    await cacheUserPlaylist(created)
    expect(queryClient.getQueryData([userPlaylistsPath])).toEqual([created])
    expect(userPlaylistPath('local:a/b')).toBe('/library/playlists/local%3Aa%2Fb')
  })
  it('表单字段有标签、长度上限及受控输入，不使用placeholder代替标签', () => {
    const onTitle = vi.fn()
    const onDescription = vi.fn()
    render(
      <PlaylistFields
        title="我的歌单"
        description="一段描述"
        disabled={false}
        onTitle={onTitle}
        onDescription={onDescription}
      />,
    )
    expect(screen.getByLabelText('歌单名称', { exact: true })).toHaveAttribute('maxlength', '80')
    expect(screen.getByLabelText(/歌单简介/)).toHaveAttribute('maxlength', '300')
    fireEvent.change(screen.getByLabelText('歌单名称'), { target: { value: '新名称' } })
    expect(onTitle).toHaveBeenCalledWith('新名称')
    fireEvent.change(screen.getByLabelText(/歌单简介/), { target: { value: '新描述' } })
    expect(onDescription).toHaveBeenCalledWith('新描述')
  })
  it('保存中禁用两个输入，保持值和相同DOM控件', () => {
    const props = { title: '草稿', description: '', onTitle: vi.fn(), onDescription: vi.fn() }
    const { rerender } = render(<PlaylistFields {...props} disabled={false} />)
    const input = screen.getByLabelText('歌单名称')
    rerender(<PlaylistFields {...props} disabled />)
    expect(screen.getByLabelText('歌单名称')).toBe(input)
    expect(input).toBeDisabled()
    expect(input).toHaveValue('草稿')
    expect(screen.getByLabelText(/歌单简介/)).toBeDisabled()
  })
})

describe('切换数据库时的自建歌单操作', () => {
  const a = 'a'.repeat(32)
  const b = 'b'.repeat(32)
  const firstTrack: Track = {
    id: 'kw:1',
    providerId: 'kw',
    title: '第一首',
    artist: '歌手',
    album: '',
    duration: 20,
    coverUrl: '',
    qualities: [],
    canDownload: false,
  }
  const secondTrack = { ...firstTrack, id: 'kw:2', title: '第二首' }
  const existing = { ...playlist('local:shared-id'), title: '甲库歌单', tracks: [firstTrack, secondTrack] }
  const replacement = { ...existing, title: '乙库歌单', tracks: [secondTrack] }
  const detailPath = userPlaylistPath(existing.id)

  function page(generation: string, children: ReactNode) {
    return (
      <QueryClientProvider client={queryClient}>
        <MemoryRouter initialEntries={[detailPath]}>
          <ClientDataBoundary
            session={{
              authenticated: true,
              required: false,
              dataIdentity: { generation, resetLegacy: true },
            }}
          >
            {children}
          </ClientDataBoundary>
        </MemoryRouter>
      </QueryClientProvider>
    )
  }

  function json(data: unknown, status = 200) {
    return new Response(JSON.stringify(data), { status, headers: { 'Content-Type': 'application/json' } })
  }

  function holdWrite() {
    let release!: (response: Response) => void
    const pending = new Promise<Response>((resolve) => {
      release = resolve
    })
    const requests: { method: string; path: string; signal?: AbortSignal | null }[] = []
    vi.stubGlobal('fetch', async (url: string, init: RequestInit = {}) => {
      const path = String(url).replace('/api/v1', '')
      const current = currentDataGeneration() === a ? existing : replacement
      if (init.method && init.method !== 'GET') {
        requests.push({ method: init.method, path, signal: init.signal })
        return requests.length === 1 ? pending : json({ error: { message: '意外写入' } }, 400)
      }
      return json(path === detailPath ? current : path === userPlaylistsPath ? [current] : [])
    })
    return { requests, resolve: (response: Response) => act(async () => release(response)) }
  }

  it('从添加歌单列表打开新建时复用抽屉，返回后恢复入口焦点和草稿', async () => {
    compactViewport()
    vi.stubGlobal('fetch', async () => json([existing]))
    render(page(a, <AddToPlaylistDialog />))
    act(() => useUI.getState().openPlaylist(firstTrack))
    const dialog = screen.getByRole<HTMLDialogElement>('dialog', { name: '添加到自建歌单' })
    expect(dialog).toHaveAttribute('data-sheet')
    await screen.findByRole('button', { name: '加入歌单 甲库歌单' })
    fireEvent.click(screen.getByRole('button', { name: '新建一张歌单' }))
    expect(screen.getByRole('dialog', { name: '新建歌单' })).toBe(dialog)
    expect(screen.getByLabelText('歌单名称')).toHaveFocus()
    fireEvent.change(screen.getByLabelText('歌单名称'), { target: { value: '秋游' } })
    dialog.scrollTop = 100
    fireEvent.click(screen.getByRole('button', { name: '返回歌单列表' }))
    expect(screen.getByRole('dialog', { name: '添加到自建歌单' })).toBe(dialog)
    expect(screen.getByRole('button', { name: '新建一张歌单' })).toHaveFocus()
    expect(dialog.scrollTop).toBe(0)
    fireEvent.click(screen.getByRole('button', { name: '新建一张歌单' }))
    expect(screen.getByLabelText('歌单名称')).toHaveValue('秋游')
    expect(screen.getByRole('button', { name: '创建并添加' })).toBeEnabled()
  })

  it.each(['创建并添加', '追加到已有歌单'])('%s的旧库响应不会修改新库或关闭新库抽屉', async (action) => {
    const write = holdWrite()
    const view = render(page(a, <AddToPlaylistDialog />))
    act(() => useUI.getState().openPlaylist(firstTrack))
    const created = { ...playlist('local:created'), title: '旧库新建歌单', tracks: [] }
    if (action === '创建并添加') {
      fireEvent.click(await screen.findByRole('button', { name: '新建一张歌单' }))
      fireEvent.change(screen.getByLabelText('歌单名称'), { target: { value: created.title } })
      fireEvent.click(screen.getByRole('button', { name: action }))
    } else {
      fireEvent.click(await screen.findByRole('button', { name: '加入歌单 甲库歌单' }))
    }
    await waitFor(() => expect(write.requests).toHaveLength(1))
    view.rerender(page(b, <AddToPlaylistDialog />))
    act(() => useUI.getState().openPlaylist(secondTrack))
    await screen.findByRole('button', { name: '加入歌单 乙库歌单' })
    await write.resolve(json(action === '创建并添加' ? created : existing))
    expect(write.requests.map(({ method, path }) => ({ method, path }))).toEqual([
      { method: 'POST', path: action === '创建并添加' ? userPlaylistsPath : `${detailPath}/tracks` },
    ])
    expect(queryClient.getQueryData([userPlaylistsPath])).toEqual([replacement])
    expect(queryClient.getQueryData([detailPath])).toBeUndefined()
    expect(queryClient.getQueryData([userPlaylistPath(created.id)])).toBeUndefined()
    expect(useUI.getState()).toMatchObject({ playlistTracks: [secondTrack], toast: null })
    expect(write.requests[0]?.signal?.aborted).toBe(true)
  })

  it.each(['编辑', '删除', '排序', '移除歌曲'])('切库后丢弃迟到的%s响应', async (action) => {
    const write = holdWrite()
    const routes = (
      <Routes>
        <Route path="/library/playlists/:id" element={<UserPlaylistPage />} />
        <Route path="/library" element={<p>返回了列表</p>} />
      </Routes>
    )
    const view = render(page(a, routes))
    await screen.findByRole('heading', { name: existing.title })
    if (action === '编辑') {
      fireEvent.click(screen.getByRole('button', { name: '编辑歌单' }))
      fireEvent.change(screen.getByLabelText('歌单名称'), { target: { value: '旧库修改' } })
      fireEvent.click(screen.getByRole('button', { name: '保存修改' }))
    } else if (action === '删除') {
      fireEvent.click(screen.getByRole('button', { name: '删除这张歌单' }))
      fireEvent.click(screen.getByRole('button', { name: '确认删除' }))
    } else {
      fireEvent.click(screen.getByRole('button', { name: '管理歌曲' }))
      if (action === '排序') {
        fireEvent.click(screen.getByRole('button', { name: '下移 第一首' }))
      } else {
        fireEvent.click(screen.getByRole('button', { name: '从歌单移除 第一首' }))
        fireEvent.click(screen.getByRole('button', { name: '确认移除' }))
      }
    }
    await waitFor(() => expect(write.requests).toHaveLength(1))
    view.rerender(page(b, routes))
    await screen.findByRole('heading', { name: replacement.title })
    await write.resolve(action === '删除' ? new Response(null, { status: 204 }) : json(existing))
    expect(screen.getByRole('heading', { name: replacement.title })).toBeInTheDocument()
    expect(queryClient.getQueryData([detailPath])).toEqual(replacement)
    expect(queryClient.getQueryData([userPlaylistsPath])).toBeUndefined()
    expect(useUI.getState().toast).toBeNull()
    expect(write.requests[0]?.signal?.aborted).toBe(true)
  })

  it('排序回执未到就重新打开歌单，仍需等上一笔写入', async () => {
    const write = holdWrite()
    const detail = (
      <Routes>
        <Route path="/library/playlists/:id" element={<UserPlaylistPage />} />
      </Routes>
    )
    const view = render(page(a, detail))
    fireEvent.click(await screen.findByRole('button', { name: '管理歌曲' }))
    fireEvent.click(screen.getByRole('button', { name: '下移 第一首' }))
    await waitFor(() => expect(write.requests).toHaveLength(1))
    view.rerender(page(a, <div />))
    view.rerender(page(a, detail))
    expect(await screen.findByRole('button', { name: '管理歌曲' })).toBeDisabled()
    await write.resolve(json({ ...existing, tracks: [secondTrack, firstTrack] }))
    await waitFor(() => expect(screen.getByRole('button', { name: '管理歌曲' })).toBeEnabled())
    fireEvent.click(screen.getByRole('button', { name: '管理歌曲' }))
    expect(screen.getByRole('button', { name: '上移 第二首' })).toBeDisabled()
  })

  it('排序取消在途的详情请求后补读，显示另一台设备更新的歌单', async () => {
    const original = { ...existing, updatedAt: '2026-09-07T00:00:00.123456700Z' }
    const ordered = {
      ...original,
      tracks: [secondTrack, firstTrack],
      updatedAt: '2026-09-07T00:00:00.123456701Z',
    }
    const latest = { ...ordered, title: '其他设备已更新', updatedAt: '2026-09-07T00:00:00.123456702Z' }
    let finishWrite!: (value: Response) => void
    let finishRead!: (value: Response) => void
    let readSignal: AbortSignal | null | undefined
    let detailReads = 0
    vi.stubGlobal('fetch', async (url: string, init: RequestInit = {}) => {
      if (init.method === 'PUT') return new Promise<Response>((resolve) => (finishWrite = resolve))
      if (!String(url).endsWith(detailPath)) return json([])
      detailReads += 1
      if (detailReads === 1) return json(original)
      if (detailReads === 2) {
        readSignal = init.signal
        return new Promise<Response>((resolve) => (finishRead = resolve))
      }
      return json(latest)
    })
    render(
      page(
        a,
        <Routes>
          <Route path="/library/playlists/:id" element={<UserPlaylistPage />} />
        </Routes>,
      ),
    )
    fireEvent.click(await screen.findByRole('button', { name: '管理歌曲' }))
    fireEvent.click(screen.getByRole('button', { name: '刷新自建歌单' }))
    await waitFor(() => expect(detailReads).toBe(2))
    fireEvent.click(screen.getByRole('button', { name: '下移 第一首' }))
    await waitFor(() => expect(finishWrite).toBeTypeOf('function'))

    await act(async () => finishWrite(json(ordered)))
    expect(readSignal?.aborted).toBe(true)
    await act(async () => finishRead(json(latest)))
    expect(await screen.findByRole('heading', { name: latest.title })).toBeInTheDocument()
    expect(detailReads).toBe(3)
  })

  it.each([
    [409, 'playlist_changed', '歌单已发生变化'],
    [400, 'invalid_json', '网页和服务器版本是否一致'],
  ] as const)('排序被拒绝（%s）时重新读取服务端顺序且不重放旧写入', async (status, code, notice) => {
    let changed = false
    const requestedVersions: string[] = []
    vi.stubGlobal('fetch', async (url: string, init: RequestInit = {}) => {
      if (init.method === 'PUT') {
        requestedVersions.push(JSON.parse(String(init.body)).expectedUpdatedAt)
        changed = true
        return json({ error: { code, message: status === 409 ? '歌单已发生变化' : 'JSON 无效' } }, status)
      }
      if (!String(url).endsWith(detailPath)) return json([])
      return json(changed ? { ...existing, tracks: [secondTrack, firstTrack] } : existing)
    })
    render(
      page(
        a,
        <Routes>
          <Route path="/library/playlists/:id" element={<UserPlaylistPage />} />
        </Routes>,
      ),
    )
    fireEvent.click(await screen.findByRole('button', { name: '管理歌曲' }))
    fireEvent.click(screen.getByRole('button', { name: '下移 第一首' }))
    await waitFor(() => expect(screen.getByRole('button', { name: '下移 第二首' })).toBeEnabled())
    expect(requestedVersions).toEqual([existing.updatedAt])
    expect(useUI.getState().toast?.message).toContain(notice)
    expect(screen.getByRole('button', { name: '上移 第二首' })).toBeDisabled()
  })

  function renderWithBack(initialPage: string) {
    function Back() {
      const navigate = useNavigate()
      return <button onClick={() => navigate(-1)}>浏览器后退</button>
    }
    render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter initialEntries={['/settings', initialPage]}>
          <ClientDataBoundary
            session={{
              authenticated: true,
              required: false,
              dataIdentity: { generation: a, resetLegacy: true },
            }}
          >
            <Back />
            <Routes>
              <Route path="/library/playlists/:id" element={<UserPlaylistPage />} />
              <Route path="/settings" element={<h1>正在浏览设置</h1>} />
              <Route path="/library" element={<LibraryPage />} />
            </Routes>
          </ClientDataBoundary>
        </MemoryRouter>
      </QueryClientProvider>,
    )
  }

  it('离开资料库后创建成功更新缓存但保留当前页面', async () => {
    const write = holdWrite()
    renderWithBack('/library?tab=created')
    const created = { ...playlist('local:new'), title: '旅途', tracks: [] }
    fireEvent.click(await screen.findByRole('button', { name: '新建歌单' }))
    fireEvent.change(screen.getByLabelText('歌单名称'), { target: { value: created.title } })
    fireEvent.click(screen.getByRole('button', { name: '创建歌单' }))
    await waitFor(() => expect(write.requests).toHaveLength(1))
    fireEvent.click(screen.getByRole('button', { name: '浏览器后退' }))
    expect(screen.getByRole('heading', { name: '正在浏览设置' })).toBeVisible()
    await write.resolve(json(created, 201))
    expect(screen.getByRole('heading', { name: '正在浏览设置' })).toBeVisible()
    expect(queryClient.getQueryData([userPlaylistPath(created.id)])).toEqual(created)
    expect(useUI.getState().toast?.message).toBe('新歌单已创建')
  })

  it.each([
    ['删除这张歌单', '确认删除', '保留歌单'],
    ['从歌单移除 第一首', '确认移除', '保留歌曲'],
  ])('%s失败时在对话框内报错，关闭后重新打开清除旧提示', async (action, confirm, cancel) => {
    const write = holdWrite()
    renderWithBack(detailPath)
    await screen.findByRole('heading', { name: existing.title })
    if (confirm === '确认移除') fireEvent.click(screen.getByRole('button', { name: '管理歌曲' }))
    fireEvent.click(screen.getByRole('button', { name: action }))
    fireEvent.click(screen.getByRole('button', { name: confirm }))
    await waitFor(() => expect(write.requests).toHaveLength(1))
    await write.resolve(json({ error: { message: '稍后再试' } }, 503))
    expect(await within(screen.getByRole('dialog')).findByRole('alert')).toHaveTextContent('稍后再试')
    fireEvent.click(screen.getByRole('button', { name: cancel }))
    fireEvent.click(screen.getByRole('button', { name: action }))
    expect(within(screen.getByRole('dialog')).queryByRole('alert')).toBeNull()
  })

  it('离开旧歌单后删除成功更新缓存但保留当前页面', async () => {
    const write = holdWrite()
    renderWithBack(detailPath)
    await screen.findByRole('heading', { name: existing.title })
    queryClient.setQueryData([userPlaylistsPath], [existing])
    fireEvent.click(screen.getByRole('button', { name: '删除这张歌单' }))
    fireEvent.click(screen.getByRole('button', { name: '确认删除' }))
    await waitFor(() => expect(write.requests).toHaveLength(1))
    fireEvent.click(screen.getByRole('button', { name: '浏览器后退' }))
    expect(screen.getByRole('heading', { name: '正在浏览设置' })).toBeVisible()
    await write.resolve(new Response(null, { status: 204 }))

    expect(screen.getByRole('heading', { name: '正在浏览设置' })).toBeVisible()
    expect(queryClient.getQueryData([detailPath])).toBeUndefined()
    expect(queryClient.getQueryData([userPlaylistsPath])).toEqual([])
    expect(useUI.getState().toast?.message).toBe('歌单已删除，收藏和音乐文件均保留')
  })

  it('同库创建成功但添加失败时保留新歌单，允许直接重试加歌', async () => {
    const created = { ...playlist('local:created'), title: '测试歌单', tracks: [] }
    const create = vi.fn(() => json(created, 201))
    const add = vi
      .fn()
      .mockImplementationOnce(() => json({ error: { message: '稍后再试' } }, 503))
      .mockImplementationOnce(() => json({ ...created, tracks: [firstTrack], trackCount: 1 }))
    vi.stubGlobal('fetch', async (url: string, init: RequestInit = {}) => {
      if (init.method === 'POST') return String(url).endsWith(userPlaylistsPath) ? create() : add()
      return json(create.mock.calls.length ? [created] : [])
    })
    render(page(a, <AddToPlaylistDialog />))
    act(() => useUI.getState().openPlaylist(firstTrack))
    fireEvent.click(await screen.findByRole('button', { name: '新建一张歌单' }))
    fireEvent.change(screen.getByLabelText('歌单名称'), { target: { value: created.title } })
    fireEvent.click(screen.getByRole('button', { name: '创建并添加' }))
    const error = await screen.findByRole('alert')
    expect(error).toHaveTextContent('歌单已创建，但歌曲未加入：稍后再试')
    expect(queryClient.getQueryData([userPlaylistPath(created.id)])).toEqual(created)
    fireEvent.click(await screen.findByRole('button', { name: '加入歌单 测试歌单' }))
    await waitFor(() => expect(useUI.getState().toast?.message).toBe('已加入「测试歌单」'))
    expect(create).toHaveBeenCalledOnce()
    expect(add).toHaveBeenCalledTimes(2)
  })

  it('批量追加按所选顺序去重，一次写入，失败后可重试同批歌曲', async () => {
    const thirdTrack = { ...firstTrack, id: 'kw:3', title: '第三首' }
    const selected = [secondTrack, firstTrack, secondTrack, thirdTrack]
    let target = { ...existing, tracks: [] as Track[] }
    let resolveFirst!: () => void
    const pending = new Promise<void>((resolve) => (resolveFirst = resolve))
    const requests: string[][] = []
    vi.stubGlobal('fetch', async (url: string, init: RequestInit = {}) => {
      if (init.method !== 'POST') return json([target])
      expect(String(url)).toBe(`/api/v1${detailPath}/tracks`)
      const { trackIds } = JSON.parse(String(init.body))
      requests.push(trackIds)
      if (requests.length === 1) {
        await pending
        return json({ error: { message: '目录暂不可用' } }, 503)
      }
      const tracks = trackIds.map((id: string) => selected.find((item) => item.id === id)!)
      target = { ...target, tracks, trackCount: tracks.length }
      return json(target)
    })
    render(page(a, <AddToPlaylistDialog />))
    act(() => useUI.getState().openPlaylist(selected))
    expect(screen.getByRole('dialog')).toHaveTextContent('已选 3 项')
    const addButton = await screen.findByRole('button', { name: '加入歌单 甲库歌单' })
    fireEvent.click(addButton)
    expect(addButton).toBeDisabled()
    const batch = [secondTrack.id, firstTrack.id, thirdTrack.id]
    expect(requests).toEqual([batch])
    await act(async () => resolveFirst())

    expect(screen.getByRole('alert')).toHaveTextContent('目录暂不可用')
    expect(requests).toEqual([batch])
    expect(queryClient.getQueryData([detailPath])).toBeUndefined()
    fireEvent.click(addButton)
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(requests).toEqual([batch, batch])
    expect(queryClient.getQueryData([detailPath])).toEqual(target)
    expect(useUI.getState().toast?.message).toBe('已加入「甲库歌单」 · 3 项')
  })
})
