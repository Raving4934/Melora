import { forgetSourceUpdateURL } from '../lib/source-update'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClientProvider } from '@tanstack/react-query'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import { SourcesPanel, type LXSource, type SourcesState } from './SourcesPanel'
import { queryClient } from '../lib/api'
import { ClientDataBoundary } from './ClientDataBoundary'
import { useUI } from '../stores/ui'
import { getPreferences, setPreference } from '../lib/preferences'
import { parseSourceBundle } from '../lib/source-transfer'

const source: LXSource = {
  id: '0123456789abcdef01234567',
  name: '在线测试源',
  filename: 'online-source.js',
  version: '1',
  author: '测试',
  description: '',
  status: 'ready',
  allowHTTPHosts: [],
  platforms: {},
}
const updatedSource = {
  ...source,
  id: 'b'.repeat(24),
  version: '1.1.0',
  name: '已更新测试源',
  canCheckUpdate: true,
}
let state: SourcesState
let fetcher: ReturnType<typeof vi.fn>
let expectedImportURL = 'https://cdn.example.test/source.js'
let rejectedUploads: Set<string>

function json(data: unknown, status = 200) {
  return new Response(JSON.stringify(data), { status, headers: { 'Content-Type': 'application/json' } })
}

beforeAll(() => {
  HTMLDialogElement.prototype.showModal = function () {
    this.setAttribute('open', '')
  }
  HTMLDialogElement.prototype.close = function () {
    this.removeAttribute('open')
  }
})

beforeEach(() => {
  queryClient.clear()
  queryClient.setDefaultOptions({ queries: { retry: false, staleTime: 30_000 } })
  state = { items: [], activeSourceId: '', available: true }
  rejectedUploads = new Set()
  expectedImportURL = 'https://cdn.example.test/source.js'
  fetcher = vi.fn(async (input: string, init: RequestInit = {}) => {
    const url = new URL(input, 'http://localhost')
    const path = url.pathname.replace('/api/v1', '')
    if (path === '/sources') return json(state)
    if (path === '/providers') return json([])
    if (path === '/sources/import') {
      const file = (init.body as FormData).get('file') as File
      if (rejectedUploads.has(file.name)) return json({ error: { message: '脚本无法读取' } }, 400)
      const item = { ...source, id: file.name, filename: file.name, name: file.name }
      state = { ...state, items: [...state.items, item] }
      return json(item, 201)
    }
    if (path.startsWith('/sources/') && path.endsWith('/export')) {
      const id = decodeURIComponent(path.split('/')[2]!)
      const item = state.items.find((entry) => entry.id === id)
      return item ? json({ filename: item.filename, content: '// ' + item.name }) : json({}, 404)
    }
    if (path === '/sources/' + source.id + '/check-update')
      return json({
        currentVersion: '1.0.0',
        remoteVersion: '1.1.0',
        token: 'a'.repeat(48),
        digest: 'b'.repeat(64),
        originUrl: new URL(expectedImportURL).origin,
      })
    if (path === '/sources/' + source.id + '/apply-update') {
      expect(init.method).toBe('POST')
      expect(JSON.parse(String(init.body))).toEqual({ token: 'a'.repeat(48) })
      state = {
        ...state,
        items: [{ ...source, canCheckUpdate: true }, updatedSource],
        activeSourceId: updatedSource.id,
      }
      return json(updatedSource, 201)
    }
    if (path === '/sources/import-url') {
      const body = JSON.parse(String(init.body)) as { url: string }
      expect(body.url).toBe(expectedImportURL)
      const item = { ...source, canCheckUpdate: !expectedImportURL.includes('?') }
      state = { ...state, items: [item], activeSourceId: source.id }
      return json(item, 201)
    }
    throw new Error(`Unexpected ${init.method || 'GET'} ${path}`)
  })
  vi.stubGlobal('fetch', fetcher)
})

afterEach(() => {
  cleanup()
  forgetSourceUpdateURL(source.id)
  forgetSourceUpdateURL(updatedSource.id)
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  setPreference('sourceAliases', false)
  queryClient.clear()
})

function renderPanel() {
  return render(
    <QueryClientProvider client={queryClient}>
      <SourcesPanel />
    </QueryClientProvider>,
  )
}

describe('SourcesPanel 在线 LX 音源导入', () => {
  it('切换在线链接模式并提交到 import-url，导入后刷新现有源列表', async () => {
    renderPanel()
    await screen.findByText('尚未导入音源')
    fireEvent.click(screen.getByRole('button', { name: '导入 LX 音源' }))
    expect(screen.getByRole('tab', { name: '本地文件' })).toHaveAttribute('aria-selected', 'true')
    fireEvent.keyDown(screen.getByRole('tab', { name: '本地文件' }), { key: 'ArrowRight' })
    expect(screen.getByRole('tab', { name: '在线链接' })).toHaveFocus()
    expect(screen.getByRole('tabpanel', { name: '在线链接' })).toBeVisible()
    const input = screen.getByLabelText('LX音源链接')
    fireEvent.change(input, { target: { value: 'https://cdn.example.test/source.js' } })
    fireEvent.click(screen.getByRole('button', { name: '导入并检查' }))
    await waitFor(() => expect(screen.getByText('在线测试源')).toBeVisible())
    expect(
      fetcher.mock.calls.some(
        ([input, init]) => String(input).endsWith('/sources/import-url') && init.method === 'POST',
      ),
    ).toBe(true)
  })

  it.each(['取消', '确认更新'])('网链源在更多操作中检查并显示版本，支持%s', async (action) => {
    renderPanel()
    fireEvent.click(await screen.findByRole('button', { name: '导入 LX 音源' }))
    fireEvent.click(screen.getByRole('tab', { name: '在线链接' }))
    fireEvent.change(screen.getByLabelText('LX音源链接'), { target: { value: expectedImportURL } })
    fireEvent.click(screen.getByRole('button', { name: '导入并检查' }))
    await waitFor(() => expect(screen.getByRole('button', { name: '更多操作 在线测试源' })).toBeEnabled())
    fireEvent.click(screen.getByRole('button', { name: '更多操作 在线测试源' }))
    const sheet = within(screen.getByRole('dialog', { name: source.name }))
    expect(sheet.getByText('1 · 测试')).toBeVisible()
    expect(sheet.getByRole('button', { name: '使用中' })).toHaveAttribute('aria-current', 'true')
    expect(sheet.getByRole('button', { name: '使用中' })).toBeDisabled()
    expect(sheet.getByRole('button', { name: '检查音源' })).toBeEnabled()
    fireEvent.click(sheet.getByRole('button', { name: '检查更新' }))
    const update = await screen.findByRole('dialog', { name: '发现音源更新' })
    expect(update).toHaveTextContent('1.0.0 → 1.1.0')
    expect(update).toHaveTextContent('cdn.example.test')
    fireEvent.click(within(update).getByRole('button', { name: action }))
    if (action === '确认更新') {
      expect(await screen.findByText(updatedSource.name)).toBeVisible()
      expect(state.activeSourceId).toBe(updatedSource.id)
    }
    expect(screen.queryByRole('dialog', { name: '发现音源更新' })).toBeNull()
    const writes = fetcher.mock.calls.filter(([input]) =>
      /\/(import|apply-update|check)$/.test(String(input)),
    )
    expect(writes).toHaveLength(action === '确认更新' ? 1 : 0)
  })
  it('浏览器没有历史链接时也能使用服务端保存的更新地址', async () => {
    state.items = [{ ...source, canCheckUpdate: true }]
    renderPanel()
    fireEvent.click(await screen.findByRole('button', { name: '更多操作 在线测试源' }))
    fireEvent.click(
      within(screen.getByRole('dialog', { name: source.name })).getByRole('button', { name: '检查更新' }),
    )
    expect(await screen.findByRole('dialog', { name: '发现音源更新' })).toHaveTextContent('cdn.example.test')
    const check = fetcher.mock.calls.find(([path]) => String(path).endsWith('/check-update'))
    expect(check?.[1]?.body).toBe('{}')
  })
  it('本地源保留切换、检查、导出与删除，不显示网络更新操作', async () => {
    state.items = [source]
    renderPanel()
    fireEvent.click(await screen.findByRole('button', { name: '更多操作 在线测试源' }))
    const sheet = within(screen.getByRole('dialog', { name: source.name }))
    for (const name of ['设为当前', '检查音源', '导出音源', '删除音源'])
      expect(sheet.getByRole('button', { name })).toBeEnabled()
    expect(sheet.queryByRole('button', { name: '检查更新' })).toBeNull()
    fireEvent.click(sheet.getByRole('button', { name: '删除音源' }))
    expect(screen.getByRole('dialog', { name: '删除 LX 音源？' })).toBeVisible()
    expect(fetcher.mock.calls.some(([, init]) => init.method === 'DELETE')).toBe(false)
  })
  it('允许 HTTP 在线链接并显示明文风险提示，但不阻断导入', async () => {
    expectedImportURL = 'http://cdn.example.test/source.js'
    renderPanel()
    await screen.findByText('尚未导入音源')
    fireEvent.click(screen.getByRole('button', { name: '导入 LX 音源' }))
    fireEvent.click(screen.getByRole('tab', { name: '在线链接' }))
    const input = screen.getByLabelText('LX音源链接')
    fireEvent.change(input, { target: { value: expectedImportURL } })
    expect(screen.getByRole('note')).toHaveTextContent('HTTP 明文传输风险')
    fireEvent.click(screen.getByRole('button', { name: '导入并检查' }))
    await waitFor(() => expect(screen.getByText('在线测试源')).toBeVisible())
    expect(
      fetcher.mock.calls.some(
        ([input, init]) => String(input).endsWith('/sources/import-url') && init.method === 'POST',
      ),
    ).toBe(true)
  })

  it('在线链接客户端先拒绝凭据和片段，不发起导入请求', async () => {
    renderPanel()
    await screen.findByText('尚未导入音源')
    fireEvent.click(screen.getByRole('button', { name: '导入 LX 音源' }))
    fireEvent.click(screen.getByRole('tab', { name: '在线链接' }))
    const input = screen.getByLabelText('LX音源链接')
    fireEvent.change(input, { target: { value: 'http://user:secret@example.test/source.js#token' } })
    fireEvent.click(screen.getByRole('button', { name: '导入并检查' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('公网 HTTP/HTTPS')
    expect(fetcher.mock.calls.some(([input]) => String(input).endsWith('/sources/import-url'))).toBe(false)
  })
})

it.each(['本地文件', '在线链接'])('切换资料库后忽略迟到的%s导入回执', async (mode) => {
  const page = (generation: string) => (
    <QueryClientProvider client={queryClient}>
      <ClientDataBoundary
        session={{ authenticated: true, required: false, dataIdentity: { generation, resetLegacy: true } }}
      >
        <SourcesPanel />
      </ClientDataBoundary>
    </QueryClientProvider>
  )
  const view = render(page('a'.repeat(32)))
  await screen.findByText('尚未导入音源')
  fireEvent.click(screen.getByRole('button', { name: '导入 LX 音源' }))
  if (mode === '本地文件') {
    fireEvent.change(screen.getByLabelText('LX音源文件'), {
      target: { files: [new File(['// test'], 'a.js')] },
    })
  } else {
    fireEvent.click(screen.getByRole('tab', { name: mode }))
    fireEvent.change(screen.getByLabelText('LX音源链接'), { target: { value: expectedImportURL } })
  }
  let finish!: (response: Response) => void
  fetcher.mockImplementationOnce(
    () =>
      new Promise<Response>((resolve) => {
        finish = resolve
      }),
  )
  fireEvent.click(screen.getByRole('button', { name: '导入并检查' }))
  await waitFor(() => expect(finish).toBeTypeOf('function'))
  view.rerender(page('b'.repeat(32)))
  await screen.findByText('尚未导入音源')
  const callsAfterSwitch = fetcher.mock.calls.length
  await act(async () => finish(json(source, 201)))
  expect(useUI.getState().toast).toBeNull()
  expect(fetcher.mock.calls).toHaveLength(callsAfterSwitch)
})

function pickScripts(files: File[]) {
  fireEvent.click(screen.getByRole('button', { name: '导入 LX 音源' }))
  const picker = screen.getByLabelText('LX音源文件')
  expect(picker).toHaveAttribute('multiple')
  fireEvent.change(picker, { target: { files } })
  fireEvent.click(screen.getByRole('button', { name: '导入并检查' }))
}

function uploadNames() {
  return fetcher.mock.calls
    .filter(([input]) => String(input).endsWith('/sources/import'))
    .map(([, init]) => ((init.body as FormData).get('file') as File).name)
}

describe('SourcesPanel 音源合集', () => {
  it('导入 Android 音源合集，提交每个有效脚本并刷新已安装列表', async () => {
    renderPanel()
    await screen.findByText('尚未导入音源')
    const document = {
      app: 'melora',
      type: 'lx-sources',
      scripts: [
        { name: '盒子音乐.js', code: '// android export', originUrl: 'https://example.test/unused.js' },
        { name: '小云音乐.js', code: '// web import' },
      ],
    }
    pickScripts([new File([JSON.stringify(document)], 'melora-sources.json')])
    expect(await screen.findByText('小云音乐.js', { selector: 'strong' })).toBeVisible()
    expect(uploadNames()).toEqual(['盒子音乐.js', '小云音乐.js'])
    expect(fetcher.mock.calls.some(([input]) => String(input).includes('unused.js'))).toBe(false)
  })

  it('先检查完整合集，损坏条目不会让部分脚本进入导入接口', async () => {
    renderPanel()
    await screen.findByText('尚未导入音源')
    const body = { scripts: [{ name: 'valid.js', code: '// source' }, { name: 'invalid.js' }] }
    pickScripts([new File([JSON.stringify(body)], 'broken.json')])
    expect(await screen.findByRole('alert')).toHaveTextContent('invalid.js')
    expect(uploadNames()).toEqual([])
  })

  it('多选脚本时继续处理其他项，重试只提交失败项', async () => {
    rejectedUploads.add('first.js')
    renderPanel()
    await screen.findByText('尚未导入音源')
    pickScripts([new File(['// first'], 'first.js'), new File(['// second'], 'second.js')])
    expect(await screen.findByText('first.js · 脚本无法读取')).toBeVisible()
    expect(await screen.findByText('second.js', { selector: 'strong' })).toBeVisible()
    expect(uploadNames()).toEqual(['first.js', 'second.js'])
    rejectedUploads.clear()
    fireEvent.click(screen.getByRole('button', { name: '导入并检查' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(uploadNames()).toEqual(['first.js', 'second.js', 'first.js'])
  })

  it('读取真实导出响应，打包同名原始脚本，生成可重新导入的 Android 合集', async () => {
    state = {
      ...state,
      items: [source, { ...source, id: 'second', name: '备用测试源' }],
    }
    const create = vi.fn((_blob: Blob) => 'blob:https://app.test/source-bundle')
    vi.stubGlobal(
      'URL',
      class extends URL {
        static createObjectURL = create
        static revokeObjectURL = vi.fn()
      },
    )
    const anchor = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    renderPanel()
    await screen.findByRole('button', { name: '导出音源 在线测试源' })
    fireEvent.click(screen.getByRole('button', { name: '批量导出' }))
    expect(screen.getByRole('checkbox', { name: '备用测试源' })).toBeChecked()
    fireEvent.click(screen.getByRole('button', { name: '导出合集' }))
    await waitFor(() => expect(anchor).toHaveBeenCalledOnce())
    const [blob] = create.mock.calls[0]!
    const content = await new Promise<string>((resolve) => {
      const reader = new FileReader()
      reader.onload = () => resolve(String(reader.result))
      reader.readAsText(blob)
    })
    expect(JSON.parse(content)).toMatchObject({ app: 'melora', type: 'lx-sources' })
    expect(parseSourceBundle(content)).toEqual([
      { name: 'online-source.js', code: '// 在线测试源' },
      { name: 'online-source-2.js', code: '// 备用测试源' },
    ])
  })
})

it('原名和安卓假名根据平台标识即时切换', async () => {
  const platform = { name: '音源内的旧标签', type: 'music', actions: ['musicUrl'], qualitys: ['128k'] }
  const names = [
    ['wy', '网易云音乐', '小云音乐'],
    ['tx', 'QQ音乐', '企鹅音乐'],
    ['kw', '酷我音乐', '盒子音乐'],
    ['kg', '酷狗音乐', '小狗音乐'],
    ['mg', '咪咕音乐', '咕咕音乐'],
  ] as const
  state = {
    ...state,
    items: [{ ...source, platforms: Object.fromEntries(names.map(([id]) => [id, platform])) }],
  }
  renderPanel()
  await screen.findByText('酷我音乐')
  expect(screen.getByRole('radiogroup', { name: '歌曲来源显示名称' })).toBeVisible()
  const original = screen.getByRole('radio', { name: '原名' })
  const alias = screen.getByRole('radio', { name: '假名' })
  expect(original).toBeChecked()
  for (const [, name] of names) expect(screen.getByText(name)).toBeVisible()
  fireEvent.click(alias)
  expect(alias).toBeChecked()
  expect(getPreferences().sourceAliases).toBe(true)
  for (const [, , name] of names) expect(screen.getByText(name)).toBeVisible()
  fireEvent.click(original)
  expect(original).toBeChecked()
  expect(getPreferences().sourceAliases).toBe(false)
  expect(screen.getByRole('row', { name: /在线测试源.*酷我音乐/ })).toBeVisible()
})
