import { backupObject, readAndroidBackup } from './android-sync-archive'
import {
  androidUidAssignment,
  backupTime,
  parseAndroidSong,
  toWebTrack,
  type AndroidUidFor,
  parseAndroidData,
  toWebPlaylistId,
  type AndroidBackup,
  type AndroidProgress,
  type AndroidSong,
} from './android-sync-format'
import { bookPointer, chapterOwnerKey, chapterOwners } from './android-sync-progress'
import { trackKey } from './track-key'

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
function songId(raw: AndroidSong) {
  const song = parseAndroidSong(raw)
  return (
    trackKey(toWebTrack(song)) ||
    JSON.stringify([
      song.source,
      song.songmid,
      !!song.isBookChapter,
      song.isBookChapter ? song.albumId : undefined,
    ])
  )
}

// 安卓旧版可以在同一个 UID 下用 chapter: 前缀另存听书进度。库行优先占位，
// 如果它是普通歌，章节必须整体迁移到自己的槽，不动歌曲位置和时长。
function moveChapter(progress: AndroidProgress, uid: string, next: string, album: string) {
  const book = 'book:2:kw:' + album
  const pointer = progress[book]
  const current = bookPointer(book, pointer)
  if (current && current.source + '_' + current.songmid === uid) {
    const value = JSON.parse(String(pointer))
    value.uid = next
    value.raw.songmid = next.slice(3)
    progress[book] = JSON.stringify(value)
  } else progress['chapter:owner:kw:' + album + ':' + next] = 1
  delete progress['chapter:owner:kw:' + album + ':' + uid]
  const separate = progress['kind:' + uid] === 1
  const old = separate ? 'chapter:' + uid : uid
  for (const [from, to] of [
    [old, next],
    ['duration:' + old, 'duration:' + next],
    ['completed:' + uid, 'completed:' + next],
  ]) {
    if (Object.hasOwn(progress, from)) progress[to] = progress[from]!
    delete progress[from]
  }
  if (!separate) delete progress['kind:' + uid]
  progress['kind:' + next] = 2
}

// 手机文件可仅更新部分类别。未导出的类别与歌单基线仍会留在手机上，必须提前占位。
function phoneAssignment(library: AndroidBackup['library'], progress: AndroidProgress) {
  const slots = new Map<string, string>()
  function reserve(song: AndroidSong) {
    const uid = song.source + '_' + song.songmid
    const key = songId(song)
    const previous = slots.get(uid)
    if (previous && previous !== key) throw new Error('安卓备份中的同号曲目无法区分，请保留原资料。')
    slots.set(uid, key)
  }
  for (const song of library.favorites) reserve(song)
  for (const song of library.recents) reserve(song)
  for (const list of library.playlists) for (const song of list.songs) reserve(song)
  for (const list of library.playlists) {
    for (const uid of [
      ...(list.lastSyncedUids ?? []),
      ...(list.excludedImportedUids ?? []),
      ...(list.locallyAddedUids ?? []),
    ]) {
      if (slots.has(uid)) continue
      const match = /^kw_(?:MUSIC_)?([1-9]\d{0,18})$/.exec(uid)
      slots.set(uid, match ? 'kw:' + match[1] : '')
    }
  }
  const owners = chapterOwners(progress)
  const moves = new Map<string, string>()
  for (const [uid, album] of owners) {
    if (!album) throw new Error('安卓备份中同号章节的进度归属不明确，请保留原资料。')
    const key = 'kw:' + uid.replace(/^kw_(?:MUSIC_)?/, '') + '@' + album
    if (slots.has(uid) && slots.get(uid) !== key) moves.set(uid, key)
    else slots.set(uid, key)
  }
  for (const field of Object.keys(progress)) {
    const uid = field.replace(/^(?:duration:)?(?:kind:|completed:|chapter:)?/, '')
    const match = /^kw_(?:MUSIC_)?([1-9]\d{0,18})$/.exec(uid)
    if (match && !slots.has(uid)) slots.set(uid, progress['kind:' + uid] === 1 ? 'kw:' + match[1] : '')
  }
  const uidFor = androidUidAssignment(slots)
  for (const [uid, key] of moves) {
    const next = uidFor(key)
    if (!next || owners.has(next)) throw new Error('安卓备份中的同号曲目无法区分，请保留原资料。')
    moveChapter(progress, uid, next, owners.get(uid)!)
  }
  return { uidFor, moved: !!moves.size }
}

function mergeProgress(mobile: AndroidProgress, web: AndroidProgress, moved: boolean) {
  if (!moved && !Object.keys(web).length) return {}
  const merged = { ...mobile }
  const newer = new Set<string>()
  const owners = chapterOwners(mobile)
  for (const [book, pointer] of Object.entries(web)) {
    const song = bookPointer(book, pointer)
    if (!song) continue
    const stamp = 'updated:' + book
    const uid = song.source + '_' + song.songmid
    // 同一书优先保留较新的有效指针。已完成与重新开始均可能没有位置键。
    if (bookPointer(book, mobile[book]) && backupTime(mobile[stamp]) >= backupTime(web[stamp])) continue
    newer.add(uid)
    merged[book] = pointer
    merged[stamp] = web[stamp]!
  }
  for (const field of Object.keys(web)) {
    if (!field.startsWith('kind:')) continue
    const uid = field.slice(5)
    const separate =
      mobile[field] === 1 ||
      (mobile[field] === undefined &&
        !owners.has(uid) &&
        (Object.hasOwn(mobile, uid) || Object.hasOwn(mobile, 'duration:' + uid)))
    const key = separate ? 'chapter:' + uid : uid
    if (
      !newer.has(uid) &&
      (owners.has(uid) ||
        Object.hasOwn(mobile, key) ||
        Object.hasOwn(mobile, 'duration:' + key) ||
        Object.hasOwn(mobile, 'completed:' + uid))
    )
      continue
    merged[field] = separate ? 1 : 2
    merged[key] = web[uid] ?? 0
    merged['duration:' + key] = web['duration:' + uid]!
    if (web['completed:' + uid]) merged['completed:' + uid] = true
    else delete merged['completed:' + uid]
  }
  // 换章后，原书指针不再覆盖的槽仍要随书走。清掉被当前指针取代的旧归属。
  for (const [uid, album] of chapterOwners(web)) owners.set(uid, album)
  for (const [field, value] of Object.entries(merged)) {
    const song = bookPointer(field, value)
    if (song) owners.delete(song.source + '_' + song.songmid)
    if (chapterOwnerKey.test(field) && value === 1) delete merged[field]
  }
  for (const [uid, album] of owners) {
    const key = merged['kind:' + uid] === 1 ? 'chapter:' + uid : uid
    if (Object.hasOwn(merged, key) || Object.hasOwn(merged, 'duration:' + key) || merged['completed:' + uid])
      merged['chapter:owner:kw:' + album + ':' + uid] = 1
  }
  return merged
}

export async function mergeAndroidExport(
  file: Pick<Blob, 'size' | 'arrayBuffer'>,
  build: (uidFor: AndroidUidFor) => Promise<AndroidBackup>,
) {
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
  const progress = { ...(raw.playbackProgress ?? {}) } as AndroidProgress
  const { uidFor, moved } = phoneAssignment(checked.library, progress)
  const web = await build(uidFor)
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
    playbackProgress: mergeProgress(progress, web.playbackProgress, moved),
  }
  for (const key of Object.keys(lib) as (keyof AndroidBackup['library'])[]) {
    if (!lib[key].length) result.library[key] = []
  }
  parseAndroidData({ ...result })
  return { ...result, historyClearedAt: clearedAt }
}
