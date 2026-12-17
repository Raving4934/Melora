const archiveMax = 16 * 1024 * 1024
const manifestMax = 4 * 1024
const modern = new Set([
  'settings.json',
  'favorites.json',
  'playlists.json',
  'recent-plays.json',
  'search-history.json',
  'playback-progress.json',
  'sources.json',
])
const legacy = new Set(['settings.json', 'library.json', 'playback-progress.json', 'sources.json'])

const selected = {
  'library.json': [
    'favorites',
    'favoritePlaylists',
    'favoriteAlbums',
    'favoriteArtists',
    'playlists',
    'recents',
    'recentContainers',
    'historyClearedAt',
  ],
  'favorites.json': ['favorites', 'favoritePlaylists', 'favoriteAlbums', 'favoriteArtists'],
  'playlists.json': ['playlists'],
  'recent-plays.json': ['recents', 'recentContainers', 'historyClearedAt'],
} as const

export function backupObject(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('备份数据格式无效')
  return value as Record<string, unknown>
}

function readJson(bytes: Uint8Array) {
  try {
    return backupObject(JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes)))
  } catch {
    throw new Error('无法读取备份中的 JSON 数据')
  }
}

async function inflate(packed: Uint8Array<ArrayBuffer>, size: number, method: number) {
  if (method === 0 && packed.length === size) return packed
  if (method !== 8) throw new Error('备份使用了不支持的压缩方式')
  let inflater: DecompressionStream
  try {
    inflater = new DecompressionStream('deflate-raw')
  } catch {
    throw new Error('当前浏览器无法解压安卓备份，请使用较新版本的浏览器')
  }
  const reader = new Blob([packed]).stream().pipeThrough(inflater).getReader()
  const result = new Uint8Array(size)
  let length = 0
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      if (length + value.byteLength > size) throw new Error('备份解压大小异常')
      result.set(value, length)
      length += value.byteLength
    }
    if (length !== size) throw new Error('备份数据不完整')
    return result
  } finally {
    await reader.cancel().catch(() => undefined)
  }
}

// 安卓备份使用无注释的单卷 ZIP，Java 写入 DEFLATE 条目时会在末尾补写长度。
// 从中央目录取长度，只解压清单和本页面支持的资料。
async function readArchive(buffer: ArrayBuffer) {
  const view = new DataView(buffer)
  const u16 = (offset: number) => view.getUint16(offset, true)
  const u32 = (offset: number) => view.getUint32(offset, true)
  const badArchive = () => new Error('备份压缩包不完整或格式无效')
  const end = view.byteLength - 22
  if (end < 0 || u32(end) !== 0x06054b50 || u16(end + 20) !== 0 || u32(end + 4) !== 0) throw badArchive()
  const count = u16(end + 10)
  const start = u32(end + 16)
  if (count !== u16(end + 8) || count < 2 || count > modern.size + 1 || start + u32(end + 12) !== end)
    throw badArchive()
  const files = new Map<string, { packed: Uint8Array<ArrayBuffer>; size: number; method: number }>()
  let expanded = 0
  let offset = start
  for (let index = 0; index < count; index++) {
    if (offset + 46 > end || u32(offset) !== 0x02014b50 || (u16(offset + 8) & 1) !== 0) throw badArchive()
    const method = u16(offset + 10)
    const packedSize = u32(offset + 20)
    const size = u32(offset + 24)
    const nameSize = u16(offset + 28)
    const header = u32(offset + 42)
    const next = offset + 46 + nameSize + u16(offset + 30) + u16(offset + 32)
    if (
      next > end ||
      header + 30 > start ||
      u32(header) !== 0x04034b50 ||
      (u16(header + 6) & 1) !== 0 ||
      u16(header + 8) !== method ||
      u16(header + 26) !== nameSize
    )
      throw badArchive()
    const nameBytes = new Uint8Array(buffer, offset + 46, nameSize)
    const body = header + 30 + nameSize + u16(header + 28)
    if (body + packedSize > start || nameBytes.some((byte, i) => byte !== view.getUint8(header + 30 + i)))
      throw badArchive()
    const name = new TextDecoder('utf-8', { fatal: true }).decode(nameBytes)
    if (files.has(name)) throw badArchive()
    expanded += size
    if (expanded > archiveMax || (name === 'manifest.json' && size > manifestMax))
      throw new Error('备份超过 16 MiB 限制')
    files.set(name, { packed: new Uint8Array(buffer, body, packedSize), size, method })
    offset = next
  }
  const manifestFile = files.get('manifest.json')
  if (offset !== end || !manifestFile) throw badArchive()
  files.delete('manifest.json')
  const manifest = readJson(await inflate(manifestFile.packed, manifestFile.size, manifestFile.method))
  const expected = manifest.version === 1 ? legacy : manifest.version === 2 ? modern : null
  if (!expected) throw new Error('不支持此版本的安卓备份')
  const hashes = backupObject(manifest.sha256)
  const names = Object.keys(hashes)
  if (
    names.length !== files.size ||
    (expected === legacy && names.length !== legacy.size) ||
    names.some(
      (name) =>
        !files.has(name) ||
        !expected.has(name) ||
        typeof hashes[name] !== 'string' ||
        !/^[a-f0-9]{64}$/.test(hashes[name]),
    )
  )
    throw badArchive()

  const subtle = globalThis.crypto?.subtle
  if (!subtle) throw new Error('请通过 HTTPS 或本机地址打开网页，以便校验安卓压缩备份')
  const library: Record<string, unknown> = {}
  const root: Record<string, unknown> = { version: 1, library }
  for (const [name, file] of files) {
    const keys = Object.hasOwn(selected, name) ? selected[name as keyof typeof selected] : undefined
    if (!keys && name !== 'playback-progress.json') continue
    const bytes = await inflate(file.packed, file.size, file.method)
    const hash = new Uint8Array(await subtle.digest('SHA-256', bytes))
    if (Array.from(hash, (byte) => byte.toString(16).padStart(2, '0')).join('') !== hashes[name])
      throw new Error('备份数据校验失败，请重新从安卓导出')
    const data = readJson(bytes)
    if (keys) {
      for (const key of keys) if (Object.hasOwn(data, key)) library[key] = data[key]
    } else root.playbackProgress = data
  }
  return root
}

export async function readAndroidBackup(file: Pick<Blob, 'size' | 'arrayBuffer'>) {
  if (file.size > archiveMax) throw new Error('备份超过 16 MiB 限制')
  const buffer = await file.arrayBuffer()
  if (buffer.byteLength > archiveMax) throw new Error('备份超过 16 MiB 限制')
  const view = new DataView(buffer)
  try {
    return buffer.byteLength >= 4 && view.getUint32(0, true) === 0x04034b50
      ? await readArchive(buffer)
      : readJson(new Uint8Array(buffer))
  } catch (error) {
    if (error instanceof TypeError || error instanceof RangeError) throw new Error('备份文件损坏或格式无效')
    throw error
  }
}
