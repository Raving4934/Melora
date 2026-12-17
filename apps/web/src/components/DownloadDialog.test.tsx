import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { MemoryRouter } from 'react-router'
import { activateDataIdentity, currentDataSignal } from '../lib/data-identity'
import { DownloadDialog } from './DownloadDialog'
import { useUI } from '../stores/ui'
import type { Settings, Track } from '../lib/types'
const mocks = vi.hoisted(() => ({
  api: vi.fn(),
  send: vi.fn(),
  useAPI: vi.fn(),
  invalidate: vi.fn(),
  refetch: vi.fn(),
  useDownloadMode: vi.fn(() => 'server'),
  APIError: class APIError extends Error {},
  queryClient: { getQueryData: vi.fn(), getQueryState: vi.fn() },
}))
vi.mock('../lib/api', () => ({ ...mocks, idPath: encodeURIComponent }))
// jsdom 尚无 dialog API；只补测试宿主方法，不替换生产 Modal。
beforeAll(() => {
  HTMLDialogElement.prototype.showModal = function () {
    this.setAttribute('open', '')
  }
  HTMLDialogElement.prototype.close = function () {
    this.removeAttribute('open')
  }
})
const old: Track = {
  id: 'wy:123',
  providerId: 'wy',
  title: '旧队列歌曲',
  artist: '歌手',
  album: '专辑',
  duration: 120,
  coverUrl: '',
  canDownload: true,
  qualities: ['320k'],
}
afterEach(() => {
  cleanup()
  useUI.setState({ downloadTracks: null, toast: null, sourceGate: null })
  mocks.useDownloadMode.mockReturnValue('server')
  vi.unstubAllGlobals()
  vi.clearAllMocks()
})
function show(
  current: Track,
  fetching = false,
  backgroundError: Error | null = null,
  preferences: Partial<Settings> = {},
  selection: Track | Track[] = old,
  playerTheme = false,
) {
  mocks.useAPI.mockImplementation((path: string) => ({
    data: path === '/settings' ? { downloadRoot: '/music', writeMetadata: false, ...preferences } : current,
    isPending: false,
    isFetching: fetching,
    error: null,
    backgroundError: path === '/settings' ? null : backgroundError,
    refetch: mocks.refetch,
  }))
  useUI.getState().openDownload(selection)
  render(
    <MemoryRouter>
      <DownloadDialog playerTheme={playerTheme} />
    </MemoryRouter>,
  )
}
it('播放页下载沿用播放器抽屉，拖动内容不关闭，拖动手柄可以收起', () => {
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: false }))
  show(old, false, null, {}, old, true)
  const dialog = screen.getByRole('dialog', { name: '下载' })
  expect(dialog).toHaveClass('player-dialog')
  expect(dialog).toHaveAttribute('data-sheet')
  const header = dialog.querySelector('header')!
  header.setPointerCapture = vi.fn()
  function drag(el: Element) {
    const down = { isPrimary: true, button: 0, pointerId: 4, clientY: 20 }
    fireEvent.pointerDown(el, down)
    fireEvent.pointerMove(el, { ...down, clientY: 100 })
    fireEvent.pointerUp(el, { ...down, clientY: 100 })
  }
  drag(screen.getByLabelText('下载音质'))
  expect(dialog).toBeVisible()
  drag(header)
  expect(screen.queryByRole('dialog')).toBeNull()
  expect(mocks.send).not.toHaveBeenCalled()
})
it('宽屏播放页沿用播放器主题，窗口变窄时才切换为抽屉，保留已选音质', () => {
  const media = Object.assign(new EventTarget(), { matches: true })
  vi.stubGlobal('matchMedia', () => media)
  show({ ...old, qualities: ['128k', '320k'] }, false, null, {}, old, true)
  const dialog = screen.getByRole('dialog')
  expect(dialog).toHaveClass('player-dialog')
  expect(dialog).not.toHaveAttribute('data-sheet')
  fireEvent.click(screen.getByLabelText('下载音质'))
  fireEvent.click(screen.getByRole('option', { name: /320/ }))
  media.matches = false
  act(() => {
    media.dispatchEvent(new Event('change'))
  })
  expect(dialog).toHaveAttribute('data-sheet')
  expect(screen.getByLabelText('下载音质')).toHaveTextContent('320')
})
it('普通下载随窗口宽度切换抽屉和弹窗，保留选中的音质与控件焦点', () => {
  const media = Object.assign(new EventTarget(), { matches: true })
  vi.stubGlobal('matchMedia', () => media)
  show({ ...old, qualities: ['128k', '320k'] })
  const dialog = screen.getByRole('dialog', { name: '下载' })
  expect(dialog).toHaveAttribute('data-sheet')
  expect(dialog).not.toHaveClass('player-dialog')
  const quality = screen.getByLabelText('下载音质')
  quality.focus()
  fireEvent.change(quality, { target: { value: '320k' } })
  act(() => {
    media.matches = false
    media.dispatchEvent(new Event('change'))
  })
  expect(dialog).not.toHaveAttribute('data-sheet')
  expect(screen.getByRole('dialog', { name: '下载' })).toBe(dialog)
  expect(quality).toHaveValue('320k')
  expect(quality).toHaveFocus()
})

it('普通下载抽屉只支持标题下拉，取消手势恢复原位', () => {
  vi.stubGlobal('matchMedia', () => Object.assign(new EventTarget(), { matches: true }))
  show(old)
  const dialog = screen.getByRole('dialog', { name: '下载' })
  const header = dialog.querySelector('header')!
  const start = { isPrimary: true, button: 0, pointerId: 2, clientY: 16 }
  const end = { ...start, clientY: 110 }
  const content = screen.getByLabelText('下载音质')
  fireEvent.pointerDown(content, start)
  fireEvent.pointerMove(content, end)
  fireEvent.pointerUp(content, end)
  expect(dialog.style.translate).toBe('')
  expect(dialog).toBeVisible()

  fireEvent.pointerDown(header, start)
  fireEvent.pointerMove(header, end)
  expect(dialog.style.translate).toBe('0px 94px')
  fireEvent.pointerCancel(header, end)
  expect(dialog.style.translate).toBe('')
  expect(dialog).toBeVisible()

  fireEvent.pointerDown(header, start)
  fireEvent.pointerMove(header, end)
  fireEvent.pointerUp(header, end)
  expect(screen.queryByRole('dialog')).toBeNull()
})
describe('切源后的下载能力', () => {
  it('旧 cloud 服务未提供浏览器下载能力时不渲染下载弹窗', () => {
    mocks.useDownloadMode.mockReturnValue('disabled')
    show(old)
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
  })

  it('读取当前音质，不把旧队列的320k交给仅支持128k的新源', async () => {
    mocks.send.mockResolvedValue({ id: 'job' })
    show({ ...old, qualities: ['128k'] })
    expect(screen.getByRole('dialog', { name: '下载' })).toBeVisible()
    expect(mocks.useAPI).toHaveBeenCalledWith('/tracks/wy%3A123', true)
    expect(screen.getByLabelText('下载音质')).toHaveValue('128k')
    expect(screen.queryByRole('option', { name: '320K' })).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: '确认下载' }))
    await waitFor(() =>
      expect(mocks.send).toHaveBeenCalledWith(
        '/downloads',
        'POST',
        {
          trackId: 'wy:123',
          quality: '128k',
          writeLyrics: false,
          writeCover: false,
          embedTags: true,
        },
        currentDataSignal(),
      ),
    )
  })
  it.each([
    { qualities: ['128k', 'hires'], expected: 'hires' },
    { qualities: ['128k', 'master', 'flac24bit'], expected: 'flac24bit' },
    { qualities: ['128k', 'flac32bit'], expected: 'flac32bit' },
  ])('默认 Hi-Res 使用音源声明的 $expected 档位', async ({ qualities, expected }) => {
    mocks.send.mockResolvedValue({ id: 'job' })
    show({ ...old, qualities }, false, null, { defaultQuality: 'flac24bit' })
    const selector = screen.getByLabelText('下载音质')
    expect(selector).toHaveValue(expected)
    fireEvent.click(screen.getByRole('button', { name: '确认下载' }))
    await waitFor(() =>
      expect(mocks.send).toHaveBeenCalledWith(
        '/downloads',
        'POST',
        expect.objectContaining({ quality: expected }),
        currentDataSignal(),
      ),
    )
  })
  it('当前源不支持或仍在刷新时不提交旧能力', () => {
    show({ ...old, qualities: [], canDownload: false })
    expect(screen.getByRole('button', { name: '确认下载' })).toBeDisabled()
    expect(screen.getByText('当前音源不支持下载此曲目，请先选择可用的 LX 音源。')).toBeVisible()
    expect(mocks.send).not.toHaveBeenCalled()
  })
  it('刷新期间保持控件但禁用提交，防止抢用旧缓存', () => {
    show({ ...old, qualities: ['128k'] }, true)
    expect(screen.getByLabelText('下载音质')).toBeVisible()
    expect(screen.getByRole('button', { name: '确认下载' })).toBeDisabled()
  })
  it('旧能力的后台刷新失败时仍禁止提交，并可主动重试', () => {
    show(old, false, new Error('目录暂不可用'))
    expect(screen.getByRole('button', { name: '确认下载' })).toBeDisabled()
    expect(screen.getByText('无法刷新当前音质：目录暂不可用')).toBeVisible()
    fireEvent.click(screen.getByRole('button', { name: '重新读取音质' }))
    expect(mocks.refetch).toHaveBeenCalledOnce()
    expect(mocks.send).not.toHaveBeenCalled()
  })
})

it.each([true, false])('仅呈现内嵌选项，继承 embedTags=%s 但忽略旧独立文件偏好', async (embedTags) => {
  mocks.send.mockResolvedValue({ id: 'job' })
  show({ ...old, qualities: ['128k', 'flac'] }, false, null, {
    defaultQuality: 'flac',
    writeLyrics: true,
    writeCover: true,
    embedTags,
  })
  expect(screen.getByLabelText('下载音质')).toHaveValue('flac')
  expect(screen.getAllByRole('checkbox')).toHaveLength(1)
  const embedding = screen.getByRole('checkbox', { name: '内嵌歌曲信息、歌词与封面' })
  expect(embedding).toHaveProperty('checked', embedTags)
  expect(screen.queryByText('另存歌词文件（LRC）')).toBeNull()
  expect(screen.queryByText('另存封面图片')).toBeNull()
  expect(screen.queryByRole('button', { name: '仅内嵌，不另存文件' })).toBeNull()
  fireEvent.click(screen.getByRole('button', { name: '确认下载' }))
  await waitFor(() =>
    expect(mocks.send).toHaveBeenCalledWith(
      '/downloads',
      'POST',
      {
        trackId: old.id,
        quality: 'flac',
        writeLyrics: false,
        writeCover: false,
        embedTags,
      },
      currentDataSignal(),
    ),
  )
  expect(mocks.send).toHaveBeenCalledOnce()
})

it('本任务可覆盖内嵌偏好，不修改全局设置', async () => {
  mocks.send.mockResolvedValue({ id: 'job' })
  show({ ...old, qualities: ['flac'] }, false, null, {
    writeLyrics: true,
    writeCover: true,
    embedTags: false,
  })
  const embedding = screen.getByRole('checkbox', { name: '内嵌歌曲信息、歌词与封面' })
  expect(embedding).not.toBeChecked()
  fireEvent.click(embedding)
  expect(embedding).toBeChecked()
  expect(mocks.send).not.toHaveBeenCalled()
  fireEvent.click(screen.getByRole('button', { name: '确认下载' }))
  await waitFor(() =>
    expect(mocks.send).toHaveBeenCalledWith(
      '/downloads',
      'POST',
      {
        trackId: old.id,
        quality: 'flac',
        embedTags: true,
        writeLyrics: false,
        writeCover: false,
      },
      currentDataSignal(),
    ),
  )
  expect(mocks.send).not.toHaveBeenCalledWith('/settings', expect.anything(), expect.anything())
})

it('创建失败后保留音质和内嵌选项，重试仍明确禁止另存文件', async () => {
  mocks.send.mockRejectedValueOnce(new Error('保存目录暂不可用')).mockResolvedValueOnce({ id: 'job' })
  show({ ...old, qualities: ['128k', 'flac'] }, false, null, {
    writeLyrics: true,
    writeCover: true,
    embedTags: true,
  })
  fireEvent.change(screen.getByLabelText('下载音质'), { target: { value: 'flac' } })
  fireEvent.click(screen.getByRole('checkbox', { name: '内嵌歌曲信息、歌词与封面' }))
  const submit = screen.getByRole('button', { name: '确认下载' })
  fireEvent.click(submit)
  await screen.findByText('保存目录暂不可用')
  expect(screen.getByLabelText('下载音质')).toHaveValue('flac')
  expect(screen.getByRole('checkbox', { name: '内嵌歌曲信息、歌词与封面' })).not.toBeChecked()
  expect(screen.getByRole('button', { name: '确认下载' })).toBe(submit)
  expect(submit).toBeEnabled()
  fireEvent.click(submit)
  await waitFor(() => expect(mocks.send).toHaveBeenCalledTimes(2))
  expect(mocks.send.mock.calls).toEqual(
    Array.from({ length: 2 }, () => [
      '/downloads',
      'POST',
      { trackId: old.id, quality: 'flac', embedTags: false, writeLyrics: false, writeCover: false },
      currentDataSignal(),
    ]),
  )
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
})

it('保存中复用内嵌开关和提交按钮，并禁用变更与重复提交', async () => {
  let finish!: (value: { id: string }) => void
  mocks.send.mockImplementationOnce(
    () =>
      new Promise((resolve) => {
        finish = resolve
      }),
  )
  show({ ...old, qualities: ['flac'] }, false, null, { writeLyrics: true, writeCover: true })
  const embedding = screen.getByRole('checkbox', { name: '内嵌歌曲信息、歌词与封面' })
  const submit = screen.getByRole('button', { name: '确认下载' })
  fireEvent.click(submit)
  expect(screen.getByRole('checkbox', { name: '内嵌歌曲信息、歌词与封面' })).toBe(embedding)
  expect(screen.getByRole('button', { name: '确认下载' })).toBe(submit)
  expect(embedding).toBeDisabled()
  expect(submit).toBeDisabled()
  fireEvent.click(submit)
  expect(mocks.send).toHaveBeenCalledOnce()
  expect(mocks.send).toHaveBeenCalledWith(
    '/downloads',
    'POST',
    {
      trackId: old.id,
      quality: 'flac',
      embedTags: true,
      writeLyrics: false,
      writeCover: false,
    },
    currentDataSignal(),
  )
  finish({ id: 'job' })
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
})

it.each(['成功', '缺少音源'])('切库后旧下载回执（%s）保留新下载框与提示', async (outcome) => {
  activateDataIdentity({ generation: 'a'.repeat(32), resetLegacy: true })
  const owner = currentDataSignal()
  let finish!: () => void
  mocks.send.mockImplementationOnce(
    () =>
      new Promise((resolve, reject) => {
        finish = () =>
          outcome === '成功'
            ? resolve({ id: 'old-job' })
            : reject(Object.assign(new mocks.APIError(), { code: 'lx_source_required' }))
      }),
  )
  show(old)
  fireEvent.click(screen.getByRole('button', { name: '确认下载' }))
  const next = { ...old, id: 'wy:234', title: '新库歌曲' }
  act(() => {
    activateDataIdentity({ generation: 'b'.repeat(32), resetLegacy: true })
    useUI.setState({ downloadTracks: [next], toast: null, sourceGate: null })
  })
  await act(async () => finish())
  expect(useUI.getState()).toMatchObject({ downloadTracks: [next], toast: null, sourceGate: null })
  expect(mocks.invalidate).not.toHaveBeenCalled()
  expect(mocks.send.mock.calls[0]?.[3]).toBe(owner)
  expect(owner.aborted).toBe(true)
})

it('批量下载依序读取当前能力，部分失败后只重试未入队的曲目', async () => {
  const second = { ...old, id: 'kw:2', title: '未授权曲目' }
  const third = { ...old, id: 'wy:3', title: '第三首' }
  let holdFirst!: (track: Track) => void
  mocks.api
    .mockImplementationOnce(() => new Promise((resolve) => (holdFirst = resolve)))
    .mockResolvedValueOnce({ ...second, canDownload: false })
    .mockResolvedValueOnce({ ...third, qualities: ['hires'] })
    .mockResolvedValueOnce({ ...second, qualities: ['320k'] })
  mocks.send.mockResolvedValue({ id: 'job' })
  show(old, false, null, { defaultQuality: 'flac24bit' }, [old, second, old, third])

  expect(screen.getByRole('dialog', { name: '批量下载' })).toHaveTextContent('已选 3 项')
  expect(screen.getByLabelText('优先音质')).toHaveValue('flac24bit')
  expect(mocks.api).not.toHaveBeenCalled()
  const submit = screen.getByRole('button', { name: '确认下载' })
  fireEvent.click(submit)
  expect(submit).toBeDisabled()
  expect(mocks.api).toHaveBeenCalledExactlyOnceWith('/tracks/wy%3A123', { signal: currentDataSignal() })
  expect(mocks.send).not.toHaveBeenCalled()
  await act(async () => holdFirst({ ...old, qualities: ['128k'] }))

  expect(screen.getByRole('alert')).toHaveTextContent('已将 2/3 项加入下载队列。未授权曲目')
  expect(mocks.api.mock.calls.map(([path]) => path)).toEqual([
    '/tracks/wy%3A123',
    '/tracks/kw%3A2',
    '/tracks/wy%3A3',
  ])
  expect(mocks.send.mock.calls.map(([, , body]) => [body.trackId, body.quality])).toEqual([
    [old.id, '128k'],
    [third.id, 'hires'],
  ])
  expect(mocks.invalidate).toHaveBeenCalledOnce()

  fireEvent.click(submit)
  await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
  expect(mocks.api).toHaveBeenCalledTimes(4)
  expect(mocks.send).toHaveBeenCalledTimes(3)
  expect(mocks.send).toHaveBeenLastCalledWith(
    '/downloads',
    'POST',
    { trackId: second.id, quality: '320k', writeLyrics: false, writeCover: false, embedTags: true },
    currentDataSignal(),
  )
  expect(useUI.getState().toast?.message).toBe('已将 3 项加入下载队列')
})

it('批量下载遇到整批目录权限拦截时停止提交', async () => {
  const second = { ...old, id: 'kw:2' }
  mocks.api.mockResolvedValueOnce(old)
  mocks.send.mockRejectedValueOnce(
    Object.assign(new mocks.APIError('下载目录尚未授权'), { status: 403, code: 'downloads_disabled' }),
  )
  show(old, false, null, {}, [old, second])
  fireEvent.click(screen.getByRole('button', { name: '确认下载' }))
  await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('下载目录尚未授权'))
  expect(mocks.api).toHaveBeenCalledOnce()
  expect(mocks.send).toHaveBeenCalledOnce()
  expect(mocks.invalidate).not.toHaveBeenCalled()
})

it('批量读取能力期间切库，取消旧批次且保留新下载框', async () => {
  activateDataIdentity({ generation: 'a'.repeat(32), resetLegacy: true })
  const owner = currentDataSignal()
  const second = { ...old, id: 'kw:2' }
  const next = { ...old, id: 'wy:234', title: '新库歌曲' }
  let finish!: (track: Track) => void
  mocks.api.mockImplementationOnce(() => new Promise((resolve) => (finish = resolve)))
  show(old, false, null, {}, [old, second])
  fireEvent.click(screen.getByRole('button', { name: '确认下载' }))

  act(() => {
    activateDataIdentity({ generation: 'b'.repeat(32), resetLegacy: true })
    useUI.getState().openDownload(next)
  })
  await act(async () => finish(old))

  expect(owner.aborted).toBe(true)
  expect(mocks.api).toHaveBeenCalledOnce()
  expect(mocks.send).not.toHaveBeenCalled()
  expect(mocks.invalidate).not.toHaveBeenCalled()
  expect(useUI.getState()).toMatchObject({ downloadTracks: [next], toast: null, sourceGate: null })
  expect(screen.getByRole('dialog', { name: '下载' })).toHaveTextContent(next.title)
})

describe('浏览器下载', () => {
  it.each([false, true])('无需服务器目录，整次选择只保存一个文件（批量 %s）', async (batch) => {
    mocks.useDownloadMode.mockReturnValue('browser')
    const selection = batch ? [old, { ...old, id: 'tx:21' }] : [old]
    const name = batch ? 'Melora.zip' : '歌曲.flac'
    const url = vi.fn(() => 'blob:melora')
    vi.stubGlobal(
      'URL',
      class extends URL {
        static createObjectURL = url
      },
    )
    const clicked = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
      this: HTMLAnchorElement,
    ) {
      expect(this.download).toBe(name)
      expect(this.href).toBe('blob:melora')
    })
    try {
      mocks.api.mockResolvedValueOnce({ file: new Blob(['data']), name })
      show(old, false, null, { downloadRoot: '', defaultQuality: '320k' }, selection)
      expect(screen.queryByText('保存位置')).toBeNull()
      expect(screen.queryByRole('checkbox')).toBeNull()
      fireEvent.click(screen.getByRole('button', { name: batch ? '下载 ZIP' : '下载到本机' }))
      await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
      expect(clicked).toHaveBeenCalledOnce()
      expect(mocks.api).toHaveBeenCalledOnce()
      expect(mocks.api).toHaveBeenCalledWith(
        '/browser-download',
        expect.objectContaining({
          method: 'POST',
          body: JSON.stringify({ trackIds: selection.map((t) => t.id), quality: '320k' }),
        }),
      )
      expect(mocks.send).not.toHaveBeenCalled()
    } finally {
      clicked.mockRestore()
    }
  })
  it('取消时终止请求，忽略迟到的文件', async () => {
    mocks.useDownloadMode.mockReturnValue('browser')
    let finish!: () => void
    mocks.api.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = () => resolve({ file: new Blob(['data']), name: 'old.mp3' })
        }),
    )
    show(old)
    fireEvent.click(screen.getByRole('button', { name: '下载到本机' }))
    const signal = mocks.api.mock.calls[0][1].signal
    expect(signal.aborted).toBe(false)
    fireEvent.click(screen.getByRole('button', { name: '取消' }))
    expect(signal.aborted).toBe(true)
    await act(async () => finish())
    expect(useUI.getState().toast).toBeNull()
    expect(mocks.send).not.toHaveBeenCalled()
  })
})
