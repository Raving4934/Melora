// @vitest-environment node
import { createHash } from 'node:crypto'
import { gzipSync } from 'node:zlib'
import { describe, expect, it } from 'vitest'
import { parseAndroidData } from './android-sync-format'
import {
  decodeDavReplica,
  davLegacyFilename,
  encodeDavReplica,
  type RecordField,
  type RecordRow,
} from './dav-ledger'
import { syncDavRecords, type DavRecordFiles } from './dav-protocol'

const phone = '89de5743-7a5c-45f6-9908-5c85577162de'
const secondPhone = '973ee44e-9613-491a-9662-52759dea18fb'
const web = 'b06459fc-8a33-4d4a-8e79-5eff37e79a11'
const song = (id: number) => ({ source: 'kw', songmid: String(id), name: '曲目 ' + id })
const mobileSong = (id: number) => ({ ...song(id), songmid: 'MUSIC_' + id })
const playlist = (songs: RecordRow[]) => ({ id: 'phone-31', name: '收藏歌单', songs })
const bookSong = (id: number) => ({ ...song(id), albumId: '456', isBookChapter: true })
const book = (id: number, position: number, time: number) => ({
  song: bookSong(id),
  positionMs: position * 1000,
  durationMs: 180_000,
  completed: false,
  updatedAt: time,
})

function library(fields: Record<string, unknown[]> = {}) {
  return parseAndroidData({ version: 1, library: fields })
}

function listening(id: number, position: number, time: number) {
  return parseAndroidData({
    version: 1,
    playbackProgress: {
      'book:2:kw:456': JSON.stringify({ uid: 'kw_' + id, raw: bookSong(id) }),
      ['kw_' + id]: position * 1000,
      ['duration:kw_' + id]: 180_000,
      ['kind:kw_' + id]: 2,
      'updated:book:2:kw:456': time,
    },
  })
}

class WebDavFixture implements DavRecordFiles {
  records = new Map<string, string>()
  writes: string[] = []
  async listNames() {
    return [...this.records.keys()].reverse()
  }
  async read(name: string) {
    return this.records.get(name) ?? null
  }
  async writeFile(name: string, text: string) {
    this.writes.push(name)
    this.records.set(name, text)
  }
}

// Android RecordReplica.encode 保存九列编辑。v3 引用祖先曲目，v4 额外压缩编辑表。
function edit(
  field: RecordField,
  id: string,
  value: unknown,
  {
    device = phone,
    sequence = 1,
    ancestor = {},
    before = null,
    rewind = null,
    deletedTime = 0,
  }: {
    device?: string
    sequence?: number
    ancestor?: Record<string, number>
    before?: RecordRow | null
    rewind?: [string, number] | null
    deletedTime?: number
  } = {},
) {
  return [field, id, { ...ancestor, [device]: sequence }, ancestor, before, value, false, rewind, deletedTime]
}

function replica(
  server: WebDavFixture,
  rows: unknown[][],
  {
    device = phone,
    sequence = 1,
    version = 2,
    clear = 0,
    historyFloor = {},
  }: {
    device?: string
    sequence?: number
    version?: number
    clear?: number
    historyFloor?: Record<string, number>
  } = {},
) {
  const edits = version === 4 ? gzipSync(JSON.stringify(rows)).toString('base64') : rows
  const text = JSON.stringify({ version, device, sequence, clearedAt: clear, historyFloor, edits })
  const digest = createHash('sha256').update(text).digest('hex')
  const name = `melora-records-v2-${device}-${sequence}-${digest}.json`
  server.records.set(name, text)
  return name
}

describe('和安卓互通的 WebDAV 设备记录', () => {
  it('只下载安卓端新增资料，发布独立版本，重复同步不重复写', async () => {
    const files = new WebDavFixture()
    replica(files, [
      edit('favorites', 'kw_MUSIC_11', mobileSong(11)),
      edit('favoritePlaylists', 'kw_digest-8__47', { source: 'kw', id: 'digest-8__47', name: '官方列表' }),
      edit('favoriteAlbums', 'kw_专辑_歌手', { source: 'kw', name: '专辑', artist: '歌手' }),
      edit('favoriteArtists', 'kw_歌手', { source: 'kw', name: '歌手' }),
      edit('playlists', 'phone-31', playlist([mobileSong(11)])),
      edit('recents', 'kw_11', { ...song(11), playedAt: 1720000000000 }),
      edit('books', '2:kw:456', book(17, 27, 1720000001000)),
    ])

    const local = library({ favorites: [song(20)] })
    const synced = await syncDavRecords({ deviceId: web, files, local })
    expect(synced).toMatchObject({ needsImport: true, changed: true, conflicts: 0 })
    expect(synced.backup.library).toMatchObject({
      favorites: [mobileSong(11)],
      recentContainers: [],
      favoritePlaylists: [{ source: 'kw', id: 'digest-8__47' }],
      favoriteAlbums: [{ name: '专辑' }],
      favoriteArtists: [{ name: '歌手' }],
      playlists: [{ ...playlist([mobileSong(11)]) }],
      recents: [{ ...song(11), playedAt: 1720000000000 }],
    })
    expect(synced.backup.playbackProgress.kw_17).toBe(27000)
    const firstWrite = files.writes[0]!
    expect(await decodeDavReplica(firstWrite, files.records.get(firstWrite)!)).toMatchObject({
      device: web,
      sequence: 1,
      edits: [
        { field: 'favorites', id: 'kw_20', clock: { [web]: 1 }, ancestor: {}, before: null, value: song(20) },
      ],
    })

    const next = await syncDavRecords({
      deviceId: web,
      files,
      baseline: synced.baseline,
      local: parseAndroidData({
        ...synced.backup,
        library: { ...synced.backup.library, favorites: [...synced.backup.library.favorites, song(20)] },
      }),
    })
    expect(next).toMatchObject({ needsImport: false, changed: false, conflicts: 0 })
    expect(files.writes).toEqual([firstWrite])
  })

  it('安卓已删除的收藏不会从网页旧数据重新发布，网页缺项也不会删除云端', async () => {
    const files = new WebDavFixture()
    const original = replica(files, [edit('favorites', 'kw_MUSIC_41', mobileSong(41))])
    const first = await syncDavRecords({ deviceId: web, files, local: library({ favorites: [song(43)] }) })
    files.records.delete(original)
    replica(
      files,
      [
        edit('favorites', 'kw_MUSIC_41', null, {
          sequence: 2,
          ancestor: { [phone]: 1 },
          before: mobileSong(41),
        }),
      ],
      { sequence: 2 },
    )
    const next = await syncDavRecords({
      deviceId: web,
      files,
      baseline: first.baseline,
      local: library({ favorites: [song(41)] }),
    })
    expect(next).toMatchObject({ changed: false, needsImport: false })
    expect(files.writes).toHaveLength(1)
    expect(JSON.parse(files.records.get(files.writes[0]!)!).edits[0][5]).toMatchObject(song(43))
  })

  it('安卓清空历史和播放窗口生效，但清空之后真正重播可以同步', async () => {
    const files = new WebDavFixture()
    replica(
      files,
      [
        edit('recents', 'kw_21', null, {
          sequence: 2,
          ancestor: { [phone]: 1 },
          before: { ...song(21), playedAt: 155 },
          deletedTime: 155,
        }),
        edit('recents', 'kw_23', { ...song(23), playedAt: 98 }),
      ],
      { sequence: 2, clear: 100, historyFloor: { recents: 110 } },
    )
    const result = await syncDavRecords({
      deviceId: web,
      files,
      local: library({
        recents: [
          { ...song(92), playedAt: 96 },
          { ...song(21), playedAt: 200 },
        ],
      }),
    })
    expect(result.needsImport).toBe(false)
    const [row] = JSON.parse(files.records.get(files.writes[0]!)!).edits
    expect(row).toEqual([
      'recents',
      'kw_21',
      { [phone]: 2, [web]: 1 },
      { [phone]: 2 },
      null,
      { ...song(21), playedAt: 200 },
      false,
      null,
      0,
    ])
  })

  it('用已观察成员识别歌单的两端新增，安卓移除的成员保留移除状态', async () => {
    const files = new WebDavFixture()
    const original = playlist([song(1), song(2)])
    replica(files, [edit('playlists', 'phone-31', original)])
    const local = library({ playlists: [original] })
    const first = await syncDavRecords({ deviceId: web, files, local })
    expect(first).toMatchObject({ changed: false, needsImport: false })

    const androidCurrent = { ...playlist([song(1), song(8)]), lastSyncedUids: ['kw_1'] }
    replica(
      files,
      [
        edit('playlists', 'phone-31', androidCurrent, {
          sequence: 2,
          ancestor: { [phone]: 1 },
          before: original,
        }),
      ],
      { sequence: 2 },
    )
    const next = await syncDavRecords({
      deviceId: web,
      files,
      baseline: first.baseline,
      local: library({ playlists: [playlist([song(1), song(2), song(9)])] }),
    })
    expect(next).toMatchObject({ needsImport: true, changed: true, conflicts: 0 })
    expect(next.backup.library.playlists).toMatchObject([playlist([song(8)])])
    const [row] = JSON.parse(files.records.get(files.writes[0]!)!).edits
    expect(row[4]).toEqual(androidCurrent)
    expect(row[5]).toMatchObject({ ...androidCurrent, songs: [song(1), song(8), song(9)] })
  })

  it('已观察断点允许更换章节，并发跳章保守保留冲突', async () => {
    const files = new WebDavFixture()
    replica(files, [edit('books', '2:kw:456', book(1, 28, 100))])
    const first = await syncDavRecords({ deviceId: web, files, local: listening(1, 28, 100) })
    expect(first).toMatchObject({ needsImport: false, changed: false })

    const next = await syncDavRecords({
      deviceId: web,
      files,
      baseline: first.baseline,
      local: listening(2, 12, 101),
    })
    expect(next).toMatchObject({ needsImport: false, changed: true })
    replica(
      files,
      [
        edit('books', '2:kw:456', book(3, 15, 102), {
          device: secondPhone,
          ancestor: { [phone]: 1 },
          before: book(1, 28, 100),
        }),
      ],
      { device: secondPhone },
    )
    const parallel = await syncDavRecords({
      deviceId: web,
      files,
      baseline: next.baseline,
      local: listening(2, 30, 109),
    })
    expect(parallel).toMatchObject({ needsImport: false, changed: false, conflicts: 1 })
    expect(files.writes).toHaveLength(1)
  })

  it('网页回退后继续听仍保留回退标记，避免覆盖安卓离线断点', async () => {
    const files = new WebDavFixture()
    const initial = await syncDavRecords({ deviceId: web, files, local: listening(1, 45, 100) })
    const rewind = await syncDavRecords({
      deviceId: web,
      files,
      baseline: initial.baseline,
      local: listening(1, 9, 101),
    })
    const advanced = await syncDavRecords({
      deviceId: web,
      files,
      baseline: rewind.baseline,
      local: listening(1, 46, 102),
    })
    const name = files.writes.at(-1)!
    const value = await decodeDavReplica(name, files.records.get(name)!)
    expect(value.edits[0]?.rewind).toEqual([web, 2])
    replica(files, [
      edit('books', '2:kw:456', book(1, 52, 103), {
        ancestor: { [web]: 1 },
        before: book(1, 45, 100),
      }),
    ])
    await expect(
      syncDavRecords({
        deviceId: web,
        files,
        baseline: advanced.baseline,
        local: listening(1, 46, 102),
      }),
    ).resolves.toMatchObject({ needsImport: false, changed: false, conflicts: 1 })
  })

  it.each([2, 3, 4])('解析版本 %i 的祖先记录和压缩曲目引用', async (version) => {
    const files = new WebDavFixture()
    const after = playlist([song(1), song(3)])
    const before =
      version === 2
        ? playlist([
            { source: 'kw', songmid: '1', meloraRecordAncestorSongs: JSON.stringify([song(1), song(2)]) },
            { source: 'kw', songmid: '2' },
          ])
        : { ...playlist([]), songs: version === 3 ? JSON.stringify([0, song(2)]) : [0, song(2)] }
    const name = replica(
      files,
      [edit('playlists', 'phone-31', after, { sequence: 2, ancestor: { [phone]: 1 }, before })],
      { sequence: 2, version },
    )
    const result = await decodeDavReplica(name, files.records.get(name)!)
    expect(result.edits[0]?.before).toEqual(playlist([song(1), song(2)]))
    expect(
      (await syncDavRecords({ deviceId: web, files, local: library() })).backup.library.playlists,
    ).toMatchObject([after])
  })

  it.each([
    [3, 32],
    [4, 64],
  ])('大歌单可按安卓版版本 %i 写入', async (version, fields) => {
    const extra = Object.fromEntries(Array.from({ length: fields! }, (_, index) => ['meta' + index, 1]))
    const songs = Array.from({ length: 4000 }, (_, index) => ({ ...song(index + 1), ...extra }))
    const before = playlist(songs)
    const after = { ...before, name: '更名后的歌单' }
    const encoded = await encodeDavReplica({
      device: web,
      sequence: 2,
      clearedAt: 0,
      historyFloor: {},
      edits: [
        {
          field: 'playlists',
          id: 'phone-31',
          clock: { [web]: 2 },
          ancestor: { [web]: 1 },
          before,
          value: after,
          decision: false,
          rewind: null,
          deletedPlaybackTime: 0,
        },
      ],
    })
    expect(JSON.parse(encoded.text).version).toBe(version)
    const [result] = (await decodeDavReplica(encoded.name, encoded.text)).edits
    expect(result?.before?.name).toBe(before.name)
    expect(result?.value?.name).toBe(after.name)
    expect((result?.before?.songs as unknown[]).at(-1)).toEqual(songs.at(-1))
  })

  it('支持旧根目录记录，优先检查最新完整版本，坏校验阻止写入', async () => {
    const files = new WebDavFixture()
    const legacy = new WebDavFixture()
    replica(legacy, [edit('favorites', 'kw_64', song(64))])
    legacy.records.set(
      davLegacyFilename,
      JSON.stringify({
        version: 1,
        writeReceipts: {},
        library: { ...library({ favorites: [song(65)] }).library },
        books: [],
      }),
    )
    const interrupted = replica(files, [edit('favorites', 'kw_66', song(66), { sequence: 2 })], {
      sequence: 2,
    })
    files.records.set(interrupted, '{')
    const first = await syncDavRecords({ deviceId: web, files, legacy, local: library() })
    expect(first.backup.library.favorites).toMatchObject([song(64), song(65)])
    files.records.set(interrupted, '{}')
    await expect(
      syncDavRecords({
        deviceId: web,
        files,
        legacy,
        local: library({ favorites: [song(67)] }),
      }),
    ).rejects.toThrow('校验失败')
    expect(files.writes).toHaveLength(0)
  })

  it('读不到上次见过的设备记录时停止，防止在错目录重复发布', async () => {
    const files = new WebDavFixture()
    const name = replica(files, [edit('favorites', 'kw_15', song(15))])
    const first = await syncDavRecords({ deviceId: web, files, local: library() })
    files.records.delete(name)
    await expect(
      syncDavRecords({
        deviceId: web,
        files,
        baseline: first.baseline,
        local: library({ favorites: [song(15), song(16)] }),
      }),
    ).rejects.toThrow('先前的设备记录')
    expect(files.writes).toHaveLength(0)
  })
})
