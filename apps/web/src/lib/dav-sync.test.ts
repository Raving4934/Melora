import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { act, renderHook } from '@testing-library/react'
import { toWebSavedMusic, type AndroidCollection, type AndroidSong } from './android-sync-format'
import { readBookResumePoint, recordSyncedBookProgress } from './android-sync-progress'
import { clearBackupHistory, readBackupRecords, saveBackupRecords } from './android-sync-records'
import { queryClient } from './api'
import { activateDataIdentity, CLIENT_DATA_KEYS, readClientData, writeClientData } from './data-identity'
import { davAction, startDav, useDavStatus } from './dav-sync'
import { browserDavRecords, type DavRecordsReply } from './dav-records'
import type { SharedDavView } from './dav-settings'
import { readSavedMusic, toggleSavedMusic } from './saved-music'

const legacy = vi.hoisted(() => vi.fn())
vi.mock('./dav-storage', () => ({ readLegacyDav: legacy }))
const headers = { 'Content-Type': 'application/json' }
const generation = '1'.repeat(32)
const song: AndroidSong = {
  source: 'kg',
  songmid: 'android-kugou-1',
  hash: '1'.repeat(32),
  name: '远端收藏',
  singer: '',
  albumName: '',
  img: '',
  interval: '02:50',
}
const album: AndroidCollection = { source: 'kg', name: '原专辑', artist: '歌手', img: '' }
const track = { ...song, playedAt: 1720000000000 }
const config = { server: 'https://dav.example/dav/', folder: 'Melora', account: 'testing', password: '' }
type Call = {
  prefer?: string | null
  path: string
  method: string
  body?: any
  signal?: AbortSignal
  keepalive?: boolean
}
let server: SharedDavView
let response: DavRecordsReply
let calls: Call[]
let stop: ReturnType<typeof startDav>
let respond: ((request: Call) => Promise<Response> | Response | undefined) | undefined
const ok = (body: unknown) => new Response(JSON.stringify(body), { headers })
const count = (path: string, method: string) =>
  calls.filter((entry) => entry.path === path && entry.method === method).length

beforeEach(() => {
  vi.useFakeTimers()
  window.localStorage.clear()
  activateDataIdentity({ generation, resetLegacy: true })
  vi.stubGlobal('navigator', { onLine: true })
  vi.stubGlobal('crypto', undefined)
  Object.defineProperty(document, 'hidden', { configurable: true, value: false })
  legacy.mockReset()
  legacy.mockResolvedValue(undefined)
  calls = []
  respond = undefined
  server = {
    revision: 'current',
    config: {
      server: config.server,
      folder: config.folder,
      account: config.account,
      hasPassword: false,
      enabled: false,
    },
    status: { busy: false, message: '', problem: false, dataVersion: 'v0' },
  }
  response = { records: {}, historyGeneration: 2, playlistLinks: {} }
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init: RequestInit) => {
      const call = {
        prefer: new Headers(init.headers).get('Prefer'),
        path: url.replace(/^.*\/dav\//, ''),
        method: init.method ?? 'GET',
        body: init.body ? JSON.parse(String(init.body)) : undefined,
        signal: init.signal ?? undefined,
        keepalive: init.keepalive,
      }
      if (!call.path.startsWith('/api/'))
        expect(new Headers(init.headers).get('X-Melora-Data-Generation')).toBe(generation)
      calls.push(call)
      const result = await respond?.(call)
      if (result) return result
      if (call.path === 'config' && call.method === 'GET') return ok(server)
      if (call.path === 'config' && call.method === 'PUT') {
        expect(call.body.revision).toBe(server.revision)
        const next = call.body.config
        server = {
          ...server,
          revision: 'updated',
          config: next
            ? {
                server: next.server,
                folder: next.folder,
                account: next.account,
                hasPassword: !!next.password,
                enabled: next.enabled,
              }
            : { ...server.config!, enabled: call.body.enabled },
        }
        return ok(server)
      }
      if (call.path === 'records') return ok(response)
      if (call.path === 'test') return ok({ ok: true })
      if (call.path === 'sync') {
        server = { ...server, status: { ...server.status, busy: true, message: '正在同步…' } }
        return ok(server)
      }
      throw new Error('Unexpected request ' + call.path)
    }),
  )
})

afterEach(() => {
  act(() => stop?.())
  queryClient.clear()
  stop = undefined
  Reflect.deleteProperty(document, 'hidden')
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

it('HTTP 浏览器没有加密和锁接口仍能测试、保存和触发服务端同步', async () => {
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(await davAction('test', config)).toBe(true)
  expect(count('config', 'PUT')).toBe(0)

  expect(await davAction('save', config)).toBe(true)
  expect(server.config?.enabled).toBe(false)
  await vi.advanceTimersByTimeAsync(120_000)
  expect(count('sync', 'POST')).toBe(0)

  saveBackupRecords({ recents: [track], originals: [song], playlistLinks: { 'android-list': 'local:abc' } })
  expect(await davAction('manual')).toBe(true)
  const push = calls.find(({ path, method }) => path === 'records' && method === 'POST')
  expect(push?.body).toMatchObject({
    revision: server.revision,
    historyGeneration: 2,
    records: { recents: [track] },
    originals: [song],
    playlistLinks: { 'android-list': 'local:abc' },
  })
  expect(calls.indexOf(push!)).toBeLessThan(calls.findIndex(({ path }) => path === 'sync'))
})

it('手动同步显示服务端进度并读取完成状态，自动开启后的变更不触发浏览器任务', async () => {
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  const rendered = renderHook(useDavStatus)
  await act(async () => {
    await davAction('manual')
  })
  expect(rendered.result.current.busy).toBe(true)
  server.status = {
    busy: false,
    message: '同步完成',
    problem: false,
    lastSync: 1720000000000,
    dataVersion: 'v1',
  }
  await act(async () => {
    await vi.advanceTimersByTimeAsync(1500)
  })
  expect(rendered.result.current).toMatchObject({ busy: false, message: '同步完成', lastSync: 1720000000000 })
  expect(count('records', 'GET')).toBe(2)
  await act(async () => {
    await davAction('enable')
  })
  saveBackupRecords({ recents: [track] })
  saveBackupRecords({ originals: [song] })
  await act(async () => {
    await vi.advanceTimersByTimeAsync(1000)
  })
  expect(count('records', 'POST')).toBe(1)
  expect(count('sync', 'POST')).toBe(1)
  rendered.unmount()
})

it('旧加密配置迁移顺序保留本地记录，其他客户端已清除连接时不重新创建', async () => {
  const finish = vi.fn().mockResolvedValue(undefined)
  legacy.mockResolvedValue({ config: { ...config, password: 'test-only' }, enabled: true, finish })
  server = { ...server, config: null, revision: '' }
  saveBackupRecords({ recents: [track] })
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(server.config).toMatchObject({ enabled: true, hasPassword: true })
  expect(finish).toHaveBeenCalledOnce()
  expect(calls.findIndex(({ path, method }) => path === 'records' && method === 'POST')).toBeLessThan(
    calls.findIndex(({ path, method }) => path === 'config' && method === 'PUT'),
  )
  stop?.()
  calls = []
  server = { ...server, config: null, revision: 'cleared' }
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(count('config', 'PUT')).toBe(0)
  expect(finish).toHaveBeenCalledTimes(2)
})

it('同步收到的收藏无需回传，取消收藏后重启网页不恢复旧数据', async () => {
  server.config!.enabled = true
  response.records.favoriteAlbums = [album]
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(count('records', 'POST')).toBe(0)
  expect(readSavedMusic()).toHaveLength(1)
  toggleSavedMusic(readSavedMusic()[0]!)
  await vi.advanceTimersByTimeAsync(1000)
  expect(calls.find(({ path, method }) => path === 'records' && method === 'POST')?.body).toMatchObject({
    removed: { favoriteAlbums: [{ ...album }] },
  })
  expect(readSavedMusic()).toEqual([])
  stop?.()
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(readSavedMusic()).toEqual([])
  expect(count('records', 'POST')).toBe(1)
})

it('历史代际切换后清理浏览器旧记录，停止上传旧快照', async () => {
  server.config!.enabled = true
  response.records.recents = [track]
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(readBackupRecords().recents).toHaveLength(1)
  response = { records: {}, historyGeneration: 3 }
  server.status.dataVersion = 'v1'
  await vi.advanceTimersByTimeAsync(60_000)
  expect(readBackupRecords().recents).toEqual([])
  expect(count('records', 'POST')).toBe(0)
  clearBackupHistory()
  saveBackupRecords({ recents: [{ ...track, playedAt: track.playedAt + 1 }] })
  await vi.advanceTimersByTimeAsync(1000)
  expect(
    calls.find(({ path, method }) => path === 'records' && method === 'POST')!.body.historyGeneration,
  ).toBe(3)
})

it('服务端断点落地且不回传，继续收听仅上报更新后的章节位置', async () => {
  server.config!.enabled = true
  const contextId = 'kw:book_album_456'
  const bookSong = {
    ...song,
    source: 'kw',
    songmid: '321',
    albumId: '456',
    hash: undefined,
    isBookChapter: true,
  }
  response.records.books = [
    { song: bookSong, positionMs: 11000, durationMs: 170000, completed: false, updatedAt: 1720000000000 },
  ]
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  const saved = readBookResumePoint(contextId)!
  expect(saved).toMatchObject({ position: 11, duration: 170, track: { id: 'kw:321' } })
  expect(count('records', 'POST')).toBe(0)
  recordSyncedBookProgress(saved.track, contextId, 18, 170)
  await vi.advanceTimersByTimeAsync(1000)
  const upload = calls.find(({ path, method }) => path === 'records' && method === 'POST')
  expect(upload?.body.records.books).toEqual([
    expect.objectContaining({ positionMs: 18000, durationMs: 170000, completed: false }),
  ])
  expect(readBookResumePoint(contextId)?.position).toBe(18)
})

it('上传暂时失败时保留增量，下一次立即同步重新提交', async () => {
  server.config!.enabled = false
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  saveBackupRecords({ recents: [track] })
  respond = ({ path, method }) =>
    path === 'records' && method === 'POST'
      ? new Response(JSON.stringify({ error: { code: 'unavailable', message: '暂时不可用' } }), {
          status: 503,
          headers,
        })
      : undefined
  expect(await davAction('manual')).toBe(false)
  expect(count('sync', 'POST')).toBe(0)
  respond = undefined
  expect(await davAction('manual')).toBe(true)
  expect(count('sync', 'POST')).toBe(1)
  const bodies = calls
    .filter(({ path, method }) => path === 'records' && method === 'POST')
    .map(({ body }) => body)
  expect(bodies).toHaveLength(2)
  expect(bodies[0]).toEqual(bodies[1])
})

it('退出页面时立即提交可保活的小批断点更新', async () => {
  server.config!.enabled = true
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  saveBackupRecords({ recents: [track] })
  expect(count('records', 'POST')).toBe(0)
  window.dispatchEvent(new Event('pagehide'))
  await vi.advanceTimersByTimeAsync(0)
  const sent = calls.find(({ path, method }) => path === 'records' && method === 'POST')
  expect(sent?.keepalive).toBe(true)
  expect(sent?.body.records.recents).toHaveLength(1)
})

it('同一旧连接中过去看过并取关的收藏在首次迁移时不会回到该浏览器', async () => {
  const finish = vi.fn().mockResolvedValue(undefined)
  legacy.mockResolvedValue({
    connection: JSON.stringify([config.server, config.account, config.folder]),
    favorites: [JSON.stringify(['favoriteAlbums', 'kg_原专辑_歌手'])],
    finish,
  })
  server.config!.enabled = true
  response.records.favoriteAlbums = [album, { ...album, name: '新专辑' }]
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(readSavedMusic().map(({ title }) => title)).toEqual(['新专辑'])
  expect(count('records', 'POST')).toBe(0)
  expect(finish).toHaveBeenCalledOnce()
})

it('保留已访问榜单的最近来源，使用已缓存的标题和封面', async () => {
  server.config!.enabled = true
  const id = 'kg:chart_91'
  queryClient.setQueryData(['/charts/' + encodeURIComponent(id)], {
    id,
    title: '测试榜单',
    coverUrl: 'https://example.test/chart.jpg',
  })
  respond = ({ path }) =>
    path.endsWith('/library/history/entries')
      ? ok([
          {
            track: {
              id: 'kg:' + song.hash,
              providerId: 'kg',
              title: '测试歌曲',
              artist: '试听歌手',
              album: '',
              coverUrl: '',
            },
            kind: 'playlist',
            contextId: id,
            playedAt: 1720000000000,
          },
        ])
      : undefined
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  const sent = calls.find(({ path, method }) => path === 'records' && method === 'POST')
  expect(sent?.body.records.recentContainers).toMatchObject([
    { source: 'kg', kind: 'board', id: '91', name: '测试榜单', img: 'https://example.test/chart.jpg' },
  ])
})

it('切换资料库后取消请求，旧响应不能修改新资料的浏览器记录', async () => {
  let finish!: (value: Response) => void
  respond = (call) => {
    if (call.path === 'records')
      return new Promise((resolve) => {
        finish = resolve
      })
  }
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(calls.find(({ path }) => path === 'records')!.signal?.aborted).toBe(false)
  activateDataIdentity({ generation: '2'.repeat(32), resetLegacy: true })
  expect(calls.find(({ path }) => path === 'records')!.signal?.aborted).toBe(true)
  finish(ok({ records: { recents: [track] } }))
  await vi.advanceTimersByTimeAsync(120_000)
  expect(readBackupRecords().recents).toEqual([])
  expect(count('records', 'POST')).toBe(0)
})

it.each([false, true])('WebDAV 未启用时迁移收藏，跨设备取消后可重新收藏（已配置 %s）', async (configured) => {
  if (!configured) server = { ...server, config: null, revision: '' }
  const artist = { kind: 'artist' as const, title: '歌手', id: 'kw:artist_12', source: 'all', trackCount: 18 }
  toggleSavedMusic(artist)
  saveBackupRecords({ recents: [track] })
  response.records = { favoriteAlbums: [album], favoriteArtists: [] }
  respond = ({ path, method, body }) => {
    if (path === 'records' && method === 'POST') {
      response.records.favoriteArtists = body.records.favoriteArtists
      return ok(response)
    }
  }
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(readSavedMusic()).toHaveLength(2)
  expect(response.records.favoriteArtists).toMatchObject([
    { source: 'kw', name: '歌手', artistId: '12', trackCount: 18 },
  ])
  expect(calls.find(({ method }) => method === 'POST')?.body.records.recents).toEqual([])
  stop?.()
  window.localStorage.clear()
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  expect(readSavedMusic()).toContainEqual(expect.objectContaining({ ...artist, source: 'kw' }))
  expect(count('records', 'POST')).toBe(1)
  response.records.favoriteArtists = []
  server.status.dataVersion = 'cancelled'
  await vi.advanceTimersByTimeAsync(60_000)
  expect(readSavedMusic().map((item) => item.title)).toEqual([album.name])
  toggleSavedMusic(artist)
  await vi.advanceTimersByTimeAsync(1000)
  expect(count('records', 'POST')).toBe(2)
  expect(response.records.favoriteArtists).toHaveLength(1)
  expect(count('sync', 'POST')).toBe(0)
})

it('未配置 WebDAV 也会重试听书断点，收到最小响应后不重复上报', async () => {
  server = { ...server, config: null, revision: '' }
  stop = startDav()
  await vi.advanceTimersByTimeAsync(0)
  const contextId = 'kw:book_album_456'
  const chapter = {
    id: 'kw:321',
    providerId: 'kw',
    title: '第一章',
    artist: '测试',
    album: '书',
    duration: 120,
    coverUrl: '',
    qualities: [],
    canDownload: false,
  }
  respond = ({ path, method }) => {
    if (path === 'records' && method === 'POST')
      return new Response(null, { status: count('records', 'POST') === 1 ? 503 : 204 })
  }
  recordSyncedBookProgress(chapter, contextId, 37, 120)
  await vi.advanceTimersByTimeAsync(1000)
  window.dispatchEvent(new Event('online'))
  await vi.advanceTimersByTimeAsync(0)
  window.dispatchEvent(new Event('pagehide'))
  await vi.advanceTimersByTimeAsync(0)
  const sent = calls.filter(({ method }) => method === 'POST')
  expect(sent).toHaveLength(2)
  expect(sent[1].prefer).toBe('return=minimal')
  expect(sent[1].body).toEqual(sent[0].body)
  expect(sent[1].body.records.books).toMatchObject([{ positionMs: 37000 }])
})

it.each([false, true])(
  '删除请求在途时重新收藏，迟到回执保留本地新选择（首次添加在途=%s）',
  async (additionPending) => {
    server = { ...server, config: null, revision: '' }
    response.records.favoriteAlbums = additionPending ? [] : [album]
    stop = startDav()
    await vi.advanceTimersByTimeAsync(0)
    const item = toWebSavedMusic(album, 'album')!
    let finishAddition!: (response: Response) => void
    let finishRemoval!: (response: Response) => void
    respond = ({ method, body }) => {
      if (method !== 'POST') return
      if (body.removed)
        return new Promise((resolve) => {
          finishRemoval = resolve
        })
      if (additionPending && count('records', 'POST') === 1)
        return new Promise((resolve) => {
          finishAddition = resolve
        })
      return ok({ ...response, records: { favoriteAlbums: [album] } })
    }
    if (additionPending) {
      toggleSavedMusic(item)
      await vi.advanceTimersByTimeAsync(1000)
    }
    toggleSavedMusic(item)
    if (additionPending) finishAddition(ok({ ...response, records: { favoriteAlbums: [album] } }))
    await vi.advanceTimersByTimeAsync(1000)
    toggleSavedMusic(item)
    finishRemoval(ok({ ...response, records: { favoriteAlbums: [] } }))
    await vi.advanceTimersByTimeAsync(1000)
    expect(readSavedMusic()).toEqual([item])
    expect(count('records', 'POST')).toBe(additionPending ? 3 : 2)
    expect(calls.at(-1)?.body.records.favoriteAlbums).toMatchObject([album])
  },
)

it.each(['artist', 'album'] as const)('聚合与单平台收藏 %s 跨端后使用原目录 ID 和真实来源', (kind) => {
  for (const provider of ['wy', 'mg', 'kw', 'kg', 'tx']) {
    for (const source of [provider, 'all']) {
      const id = provider + ':' + (provider === 'wy' ? '' : kind + (provider === 'mg' ? ':' : '_')) + '123'
      const item = { id, source, kind, title: '同名条目', trackCount: 3 }
      const client = browserDavRecords()
      toggleSavedMusic(item)
      const records = client.push(undefined, undefined)!.body.records
      const row = kind === 'artist' ? records.favoriteArtists?.[0] : records.favoriteAlbums?.[0]
      expect(row?.source).toBe(provider)
      expect(row?.artistId ?? row?.albumId).toBe('123')
      localStorage.clear()
      browserDavRecords().pull({ records }, undefined)
      expect(readSavedMusic()[0]).toMatchObject({ id, kind, source: provider })
      toggleSavedMusic(item)
      expect(readSavedMusic()).toEqual([])
      localStorage.clear()
    }
  }
})

it('重开大容量镜像后保留离线取消，响应远端取消及清空历史代际', () => {
  const albums = Array.from({ length: 1500 }, (_, i) => ({
    ...album,
    name: '模拟专辑' + i + '字'.repeat(330),
    albumId: String(1000 + i),
  }))
  const before = browserDavRecords()
  before.pull({ historyGeneration: 2, records: { favoriteAlbums: albums, recents: [track] } }, undefined)
  const removed = readSavedMusic()[0]
  toggleSavedMusic(removed)
  before.remove(removed)
  expect(readClientData(CLIENT_DATA_KEYS.davMirror)!.length).toBeGreaterThan(1_000_000)
  const after = browserDavRecords()
  after.pull(
    { historyGeneration: 3, records: { favoriteAlbums: [albums[0], ...albums.slice(2)], recents: [] } },
    undefined,
  )
  expect(readSavedMusic()).toHaveLength(albums.length - 2)
  expect(readBackupRecords().recents).toEqual([])
  const push = after.push([], undefined)!.body
  expect(push.removed?.favoriteAlbums?.map((row) => row.albumId)).toEqual([albums[0].albumId])
  expect(push.records.favoriteAlbums).toEqual([])
  expect(push.records.recents).toEqual([])
  expect(push.historyGeneration).toBe(3)
})

it('旧同步别名和目录 ID 并存时只显示一次，同号歌手与专辑仍独立', () => {
  const item = { kind: 'album' as const, title: '同名条目', trackCount: 3, source: 'wy', id: 'wy:123' }
  writeClientData(
    CLIENT_DATA_KEYS.savedMusic,
    JSON.stringify([
      item,
      { ...item, id: 'wy:album_123' },
      { ...item, kind: 'artist', id: 'wy:artist_123' },
      { ...item, source: 'mg', id: 'mg:album_123' },
      { ...item, source: 'mg', id: 'mg:album:123' },
    ]),
  )
  expect(readSavedMusic().map((i) => [i.kind, i.id])).toEqual([
    ['album', 'wy:123'],
    ['artist', 'wy:123'],
    ['album', 'mg:album:123'],
  ])
  toggleSavedMusic(item)
  expect(readSavedMusic().map((i) => i.kind)).toEqual(['artist', 'album'])
})
