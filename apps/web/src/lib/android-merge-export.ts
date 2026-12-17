import { backupObject, readAndroidBackup } from './android-sync-archive'
import {
  backupTime,
  parseAndroidData,
  toWebPlaylistId,
  type AndroidBackup,
  type AndroidProgress,
  type AndroidSong,
} from './android-sync-format'

// 同步回手机时保留安卓专有的歌曲字段和自建歌单元数据。只返回这次网页有更新的资料类别。
function union<T>(mobile: T[], web: T[], key: (row: T) => string, combine?: (a: T, b: T) => T) {
  const result = new Map(mobile.map((row) => [key(row), row]))
  for (const row of web) {
    const id = key(row)
    const previous = result.get(id)
    if (!previous) result.set(id, row)
    else if (combine) result.set(id, combine(previous, row))
  }
  return [...result.values()]
}
const songId = (song: AndroidSong) =>
  JSON.stringify([song.source, String(song.songmid), !!song.isBookChapter])

function mergeProgress(mobile: AndroidProgress, web: AndroidProgress) {
  if (!Object.keys(web).length) return {}
  const merged = { ...mobile }
  const newer = new Set<string>()
  for (const [book, pointer] of Object.entries(web)) {
    if (!book.startsWith('book:') || typeof pointer !== 'string') continue
    const stamp = 'updated:' + book
    if (Object.hasOwn(mobile, book) && backupTime(mobile[stamp]) >= backupTime(web[stamp])) continue
    newer.add(JSON.parse(pointer).uid)
    merged[book] = pointer
    merged[stamp] = web[stamp]!
  }
  for (const field of Object.keys(web)) {
    if (!field.startsWith('kind:')) continue
    const uid = field.slice(5)
    // 同编号的单曲已占用默认槽时，章节另存，与安卓 progressKey 一致。
    const separate = mobile[field] === 1 || (mobile[field] === undefined && Object.hasOwn(mobile, uid))
    const key = separate ? 'chapter:' + uid : uid
    if (Object.hasOwn(mobile, key) && !newer.has(uid)) continue
    merged[field] = separate ? 1 : 2
    merged[key] = web[uid]!
    merged['duration:' + key] = web['duration:' + uid]!
    if (web['completed:' + uid]) merged['completed:' + uid] = true
    else delete merged['completed:' + uid]
  }
  return merged
}

export async function mergeAndroidExport(file: Pick<Blob, 'size' | 'arrayBuffer'>, web: AndroidBackup) {
  const raw = await readAndroidBackup(file)
  const checked = parseAndroidData(raw)
  if (
    !Object.values(checked.library).some((rows) => rows.length) &&
    !Object.keys(raw.playbackProgress || {}).length
  )
    throw new Error('请先选择包含个人资料的安卓备份')
  const original = backupObject(
    typeof raw.library === 'string' ? JSON.parse(raw.library) : (raw.library ?? {}),
  )
  // 解析器已校验所有数组及标识。保留原条目，绝不把设置、音源脚本带到导出文件中。
  const phone = { ...original } as Partial<AndroidBackup['library']>
  const lib = web.library
  const mobileLists = phone.playlists ?? []
  const ids = new Set(mobileLists.map((row) => row.id))
  const names = new Map<string, string | null>()
  for (const row of mobileLists) names.set(row.name, names.has(row.name) ? null : row.id)
  const lists = lib.playlists.map((row) => {
    const id = names.get(row.name)
    return id && !ids.has(row.id) ? { ...row, id } : row
  })
  const clearedAt = backupTime(original.historyClearedAt)
  const result: AndroidBackup = {
    version: 1,
    library: {
      favorites: union(phone.favorites ?? [], lib.favorites, songId),
      favoritePlaylists: union(phone.favoritePlaylists ?? [], lib.favoritePlaylists, (row) =>
        JSON.stringify([row.source, toWebPlaylistId(row) ?? String(row.id)]),
      ),
      favoriteAlbums: union(phone.favoriteAlbums ?? [], lib.favoriteAlbums, (row) =>
        JSON.stringify([row.source, row.name, row.artist || '']),
      ),
      favoriteArtists: union(phone.favoriteArtists ?? [], lib.favoriteArtists, (row) =>
        JSON.stringify([row.source, row.name]),
      ),
      playlists: union(
        mobileLists,
        lists,
        (row) => row.id,
        (a, b) => ({ ...a, songs: union(a.songs ?? [], b.songs, songId) }),
      ),
      recents: union(
        phone.recents ?? [],
        lib.recents.filter((row) => !clearedAt || backupTime(row.playedAt) > clearedAt),
        songId,
        (a, b) => (backupTime(b.playedAt) > backupTime(a.playedAt) ? { ...a, playedAt: b.playedAt } : a),
      ).sort((a, b) => backupTime(b.playedAt) - backupTime(a.playedAt)),
      recentContainers: union(
        phone.recentContainers ?? [],
        lib.recentContainers.filter((row) => !clearedAt || row.updatedAt > clearedAt),
        (row) =>
          JSON.stringify([
            row.kind,
            row.source,
            (row.kind === 'playlist' || row.kind === 'book' ? toWebPlaylistId(row) : undefined) ??
              String(row.id),
          ]),
        (a, b) => (backupTime(b.updatedAt) > backupTime(a.updatedAt) ? { ...a, updatedAt: b.updatedAt } : a),
      ).sort((a, b) => backupTime(b.updatedAt) - backupTime(a.updatedAt)),
    },
    playbackProgress: mergeProgress((raw.playbackProgress ?? {}) as AndroidProgress, web.playbackProgress),
  }
  for (const key of Object.keys(lib) as (keyof AndroidBackup['library'])[]) {
    if (!lib[key].length) result.library[key] = []
  }
  parseAndroidData({ ...result })
  return { ...result, historyClearedAt: clearedAt }
}
