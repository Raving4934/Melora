// @vitest-environment node
import { createHash } from 'node:crypto'
import { crc32, deflateRawSync } from 'node:zlib'
import { describe, expect, it } from 'vitest'
import {
  parseAndroidBackup,
  toAndroidPlaylistId,
  toAndroidTrack,
  toWebPlaylistId,
  toWebTrack,
} from './android-sync-format'

const favorite = {
  source: 'kw',
  songmid: 423,
  name: '样例章节',
  albumId: 789,
  isBookChapter: true,
  interval: '06:18',
}

function androidZip(data: Record<string, unknown>, manifestVersion = 2, broken = false) {
  const files = Object.entries(data).map(
    ([name, value]) => [name, Buffer.from(JSON.stringify(value))] as const,
  )
  const sha256 = Object.fromEntries(
    files.map(([name, body]) => [
      name,
      broken ? '0'.repeat(64) : createHash('sha256').update(body).digest('hex'),
    ]),
  )
  files.unshift([
    'manifest.json',
    Buffer.from(JSON.stringify({ version: manifestVersion, exportedAt: 100, sha256 })),
  ])
  const locals: Buffer[] = []
  const central: Buffer[] = []
  let offset = 0
  for (const [name, body] of files) {
    const fileName = Buffer.from(name)
    const packed = deflateRawSync(body)
    const local = Buffer.alloc(30)
    const index = Buffer.alloc(46)
    const descriptor = Buffer.alloc(16)
    local.writeUInt32LE(0x04034b50, 0)
    local.writeUInt16LE(20, 4)
    local.writeUInt16LE(8, 6)
    local.writeUInt16LE(8, 8)
    local.writeUInt16LE(fileName.length, 26)
    index.writeUInt32LE(0x02014b50, 0)
    index.writeUInt16LE(20, 4)
    index.writeUInt16LE(20, 6)
    index.writeUInt16LE(8, 8)
    index.writeUInt16LE(8, 10)
    index.writeUInt32LE(crc32(body), 16)
    index.writeUInt32LE(packed.length, 20)
    index.writeUInt32LE(body.length, 24)
    index.writeUInt16LE(fileName.length, 28)
    index.writeUInt32LE(offset, 42)
    descriptor.writeUInt32LE(0x08074b50, 0)
    index.copy(descriptor, 4, 16, 28)
    locals.push(local, fileName, packed, descriptor)
    central.push(index, fileName)
    offset += local.length + fileName.length + packed.length + descriptor.length
  }
  const directory = Buffer.concat(central)
  const end = Buffer.alloc(22)
  end.writeUInt32LE(0x06054b50, 0)
  end.writeUInt16LE(files.length, 8)
  end.writeUInt16LE(files.length, 10)
  end.writeUInt32LE(directory.length, 12)
  end.writeUInt32LE(offset, 16)
  return new Blob([Buffer.concat([...locals, directory, end])])
}

describe('安卓备份格式', () => {
  it('往返转换酷狗公开歌单、酷我歌单与听书专辑的编号', async () => {
    const file = new Blob([
      JSON.stringify({
        library: {
          favoritePlaylists: [
            { source: 'kg', id: 'id_123', name: '酷狗歌单' },
            { source: 'kw', id: 'digest-8__531', name: '酷我歌单' },
            { source: 'kw', id: 'book_album_42', name: '听书专辑' },
            { source: 'kw', id: 'digest-5__234', name: '非公共详情类型' },
          ],
        },
      }),
    ])
    const { library } = await parseAndroidBackup(file)
    expect(library.favoritePlaylists.map(toWebPlaylistId)).toEqual([
      'kg:playlist_123',
      'kw:playlist_531',
      'kw:book_album_42',
      undefined,
    ])
    expect(toAndroidPlaylistId('kg', 'kg:playlist_123')).toBe('id_123')
    expect(toAndroidPlaylistId('kw', 'kw:playlist_531')).toBe('digest-8__531')
    expect(toAndroidPlaylistId('kw', 'kw:book_album_42')).toBe('book_album_42')
  })

  it('读取安卓 V2 压缩包及章节编号，只提取同步资料', async () => {
    const archive = androidZip({
      'favorites.json': { favorites: [favorite] },
      'playback-progress.json': { kw_423: 12000 },
      'settings.json': { someValue: '忽略' },
      'sources.json': [{ code: '忽略' }],
    })
    const restored = await parseAndroidBackup(archive)
    expect(restored.library.favorites).toHaveLength(1)
    expect(restored.playbackProgress).toEqual({ kw_423: 12000 })
    expect(JSON.stringify(restored)).not.toContain('忽略')
    const track = toWebTrack(restored.library.favorites[0]!)!
    expect(track).toMatchObject({ id: 'kw:423', title: '样例章节', duration: 378 })
    expect(toAndroidTrack({ ...track, bookAlbumId: '789' })).toMatchObject({
      songmid: '423',
      source: 'kw',
      albumId: '789',
      isBookChapter: true,
    })
  })

  it('安卓歌曲与同号章节保留原编号和章节父专辑', async () => {
    const { library } = await parseAndroidBackup(
      androidZip({
        'favorites.json': {
          favorites: [
            { ...favorite, name: '同号歌曲', isBookChapter: false },
            { ...favorite, songmid: 'MUSIC_423' },
          ],
        },
      }),
    )
    const [song, chapter] = library.favorites
    expect(toWebTrack(song!)).toMatchObject({ id: 'kw:423', bookAlbumId: undefined })
    const track = toWebTrack(chapter!)!
    expect(track).toMatchObject({ id: 'kw:423', bookAlbumId: '789' })
    expect(toAndroidTrack(track, undefined, chapter)).toMatchObject({
      songmid: 'MUSIC_423',
      isBookChapter: true,
      albumId: '789',
    })
    expect(toWebTrack({ ...chapter!, albumId: undefined })).toBeUndefined()
  })

  it('读取带有字符串化资料库的早期 JSON 备份', async () => {
    const data = new Blob([
      JSON.stringify({ version: 1, library: JSON.stringify({ favorites: [favorite] }) }),
    ])
    expect((await parseAndroidBackup(data)).library.favorites[0]?.songmid).toBe('423')
  })

  it('兼容 V1 ZIP，损坏或哈希不匹配时拒绝导入', async () => {
    const archive = androidZip(
      {
        'library.json': { favorites: [favorite] },
        'playback-progress.json': {},
        'settings.json': {},
        'sources.json': [],
      },
      1,
    )
    expect((await parseAndroidBackup(archive)).library.favorites).toHaveLength(1)
    await expect(parseAndroidBackup(archive.slice(0, archive.size - 22))).rejects.toThrow('压缩包不完整')
    await expect(
      parseAndroidBackup(androidZip({ 'favorites.json': { favorites: [favorite] } }, 2, true)),
    ).rejects.toThrow('备份数据校验失败')
  })
})
