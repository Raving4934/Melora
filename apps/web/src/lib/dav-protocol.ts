import { backupTime, type AndroidBackup } from './android-sync-format'
import {
  backupFromRows,
  canonicalRowKey,
  davActorPattern,
  davLegacyFilename,
  davLegacyPrefix,
  davReplicaNamePattern,
  decodeDavReplica,
  decodeLegacyRows,
  editKey,
  encodeDavReplica,
  hasClock,
  historyFor,
  historyTime,
  IncompleteDavReplica,
  projectBackup,
  rowKey,
  rowSongs,
  sameJSON,
  type RecordClock,
  type RecordEdit,
  type RecordField,
  type RecordReplica,
  type RecordRow,
} from './dav-ledger'

type ReadFiles = {
  listNames(): Promise<string[]>
  read(name: string): Promise<string | null>
}

export type DavRecordFiles = ReadFiles & { writeFile(name: string, text: string): Promise<void> }

type SeenRow = {
  stamp: string
  members?: string[]
  localBook?: string
  conflict?: boolean
}

export interface DavSyncBaseline {
  version: 1
  files: Record<string, string>
  rows: Record<string, SeenRow>
}

interface SyncOptions {
  deviceId: string
  files: DavRecordFiles
  legacy?: ReadFiles
  local: AndroidBackup
  baseline?: DavSyncBaseline
  signal?: AbortSignal
}

type RemoteRow = {
  field: RecordField
  id: string
  row: RecordRow | null
  heads: RecordEdit[]
  stamp: string
  conflict?: boolean
}

function optionalLegacy<T>(promise: Promise<T>, fallback: T) {
  return promise.catch((error: unknown) => {
    const status = (error as { status?: number } | null)?.status
    if (status === 403 || status === 404) return fallback
    throw error
  })
}

async function loadHeads({ files, legacy, baseline, deviceId, signal }: SyncOptions) {
  const [listed, oldNames] = await Promise.all([
    files.listNames(),
    legacy ? optionalLegacy(legacy.listNames(), []) : [],
  ])
  signal?.throwIfAborted()
  const previous = baseline?.version === 1 ? (baseline.files ?? {}) : {}
  const byDevice = new Map<string, Map<number, string>>()
  const allNames = new Set([...listed, ...oldNames, ...Object.values(previous)])
  for (const name of allNames) {
    const match = davReplicaNamePattern.exec(name)
    if (!match) continue
    const device = match[1]!
    const sequence = Number(match[2])
    if (!Number.isSafeInteger(sequence)) throw new Error('设备记录的序号超出浏览器支持范围')
    const deviceFiles = byDevice.get(device) ?? new Map<number, string>()
    if (deviceFiles.has(sequence) && deviceFiles.get(sequence) !== name)
      throw new Error('同一设备存在互斥的同步版本，请检查目录')
    deviceFiles.set(sequence, name)
    byDevice.set(device, deviceFiles)
  }
  if (byDevice.size > 128) throw new Error('WebDAV 同步目录中的设备过多')

  const legacyNames = new Set(oldNames)
  const currentNames = new Set(listed)
  const replicas: RecordReplica[] = []
  const selected = new Map<string, string>()
  let ownSequence = 0
  for (const [device, names] of [...byDevice].sort(([a], [b]) => a.localeCompare(b))) {
    const revisions = [...names.keys()].sort((a, b) => b - a)
    if (device === deviceId) ownSequence = revisions[0] ?? 0
    for (const sequence of revisions) {
      signal?.throwIfAborted()
      const name = names.get(sequence)!
      const current = !legacyNames.has(name) || currentNames.has(name)
      const sources = current ? [files, ...(legacyNames.has(name) && legacy ? [legacy] : [])] : [legacy!]
      for (const source of sources) {
        const result =
          source === files ? await source.read(name) : await optionalLegacy(source.read(name), null)
        if (result === null) continue
        try {
          const replica = await decodeDavReplica(name, result)
          selected.set(device, name)
          replicas.push(replica)
          break
        } catch (error) {
          if (!(error instanceof IncompleteDavReplica)) throw error
        }
      }
      if (selected.has(device)) break
    }
    if (previous[device]) {
      const prior = davReplicaNamePattern.exec(previous[device])
      const found = selected.get(device)
      if (prior && (!found || Number(davReplicaNamePattern.exec(found)![2]) < Number(prior[2])))
        throw new Error('无法读回先前的设备记录，请检查同步目录后重试')
    }
  }

  let old: ReturnType<typeof decodeLegacyRows> | undefined
  if (!replicas.some((replica) => replica.device.startsWith(davLegacyPrefix))) {
    const raw = currentNames.has(davLegacyFilename)
      ? await files.read(davLegacyFilename)
      : legacyNames.has(davLegacyFilename) && legacy
        ? await optionalLegacy(legacy.read(davLegacyFilename), null)
        : null
    if (raw !== null) old = decodeLegacyRows(raw)
  }
  signal?.throwIfAborted()
  return { replicas, old, ownSequence, names: selected }
}

function joinedClock(heads: RecordEdit[]): RecordClock {
  const clock: RecordClock = {}
  for (const head of heads) {
    for (const [actor, sequence] of Object.entries(head.clock)) {
      clock[actor] = Math.max(clock[actor] ?? 0, sequence)
    }
  }
  return clock
}

function commonClock(heads: RecordEdit[]): RecordClock {
  const first = heads[0]?.clock ?? {}
  return Object.fromEntries(
    Object.entries(first).flatMap(([actor, revision]) => {
      const common = heads.reduce((lowest, row) => Math.min(lowest, row.clock[actor] ?? 0), revision)
      return common ? [[actor, common]] : []
    }),
  )
}

function bookChapter(row: RecordRow) {
  return rowKey('songs', row.song as RecordRow)
}

function bookPoint(row: RecordRow) {
  return row.completed === true ? Number.POSITIVE_INFINITY : backupTime(row.positionMs)
}

function bookSignature(row: RecordRow) {
  return JSON.stringify([bookChapter(row), row.positionMs, row.completed, row.updatedAt])
}

function equivalentBook(left: RecordRow, right: RecordRow) {
  return bookChapter(left) === bookChapter(right) && bookPoint(left) === bookPoint(right)
}

function bookCanAdvance(from: RecordRow, to: RecordRow) {
  return bookChapter(from) === bookChapter(to) && bookPoint(to) >= bookPoint(from)
}

function compareBookHeads(heads: RecordEdit[], rows: RecordRow[]) {
  const first = rows[0]!
  if (rows.every((row) => equivalentBook(first, row)))
    return rows.reduce((latest, row) =>
      backupTime(row.updatedAt) >= backupTime(latest.updatedAt) ? row : latest,
    )
  const common = commonClock(heads)
  const anchors = heads.filter((head) => !head.decision && sameJSON(head.ancestor, common))
  const original = anchors[0]?.before
  if (
    !original ||
    !anchors.every((head) => sameJSON(head.before, original)) ||
    heads.some((head) => head.rewind && head.rewind[1] > (common[head.rewind[0]] ?? 0)) ||
    !rows.every((row) => bookCanAdvance(original, row))
  )
    return null
  return rows.reduce((furthest, row) => (bookPoint(row) >= bookPoint(furthest) ? row : furthest))
}

function reviewHeads(field: RecordField, heads: RecordEdit[]): { row: RecordRow | null; conflict?: boolean } {
  const first = heads[0]!.value
  if (heads.every((head) => sameJSON(head.value, first))) return { row: first }
  if (heads.some((head) => !head.value)) return { row: null, conflict: true }
  const rows = heads.map((head) => head.value!)
  const last = rows.at(-1)!
  if (field === 'books') {
    const point = compareBookHeads(heads, rows)
    return { row: point, conflict: !point }
  }
  if (field === 'playlists') {
    // 由 Android 自己处理分叉的名称、绑定和曲序。
    return { row: null, conflict: true }
  }
  if (
    (field === 'favorites' || field === 'recents') &&
    rows.some((row) => (row.isBookChapter === true) !== (last.isBookChapter === true))
  )
    return { row: null, conflict: true }
  if (historyFor(field))
    return {
      row: rows.reduce((latest, row) =>
        historyTime(field, row) >= historyTime(field, latest) ? row : latest,
      ),
    }
  return { row: last }
}

function groupKey(field: RecordField, id: string, row: RecordRow | null) {
  if (row) return editKey(field, canonicalRowKey(field, row))
  // 决议删除可能没有旧行。保留有平台别名的旧编号也能抑制复活。
  const prefix = /^(kw|kg|mg|tx|wy)_(.+)$/.exec(id)
  if (prefix && (field === 'favorites' || field === 'recents'))
    return editKey(field, canonicalRowKey(field, { source: prefix[1], songmid: prefix[2] }))
  if (prefix && field === 'favoritePlaylists')
    return editKey(field, canonicalRowKey(field, { source: prefix[1], id: prefix[2], name: id }))
  return editKey(field, id)
}

function readView({ replicas, old }: Awaited<ReturnType<typeof loadHeads>>) {
  const windowClear = replicas.reduce(
    (time, replica) => Math.max(time, replica.clearedAt),
    old?.clearedAt ?? 0,
  )
  const floors = new Map<RecordField, number>()
  const candidates = new Map<string, { head: RecordEdit; mark: string }[]>()
  for (const replica of replicas) {
    for (const [field, floor] of Object.entries(replica.historyFloor))
      floors.set(field as RecordField, Math.max(floors.get(field as RecordField) ?? 0, floor!))
    for (const head of replica.edits) {
      const key = editKey(head.field, head.id)
      const versions = candidates.get(key) ?? []
      versions.push({ head, mark: replica.device + ':' + head.clock[replica.device] })
      candidates.set(key, versions)
    }
  }
  const withinWindow = (field: RecordField, time: number) =>
    !historyFor(field) || (time >= (floors.get(field) ?? 0) && (!windowClear || time > windowClear))

  const visible = new Map<string, RemoteRow>()
  function save(key: string, value: RemoteRow) {
    const prior = visible.get(key)
    if (!prior) visible.set(key, value)
    else if (!prior.row || !value.row || prior.conflict || value.conflict)
      visible.set(key, { ...prior, row: null, conflict: true })
    else if (historyTime(value.field, value.row) > historyTime(prior.field, prior.row))
      visible.set(key, value)
  }
  for (const versions of candidates.values()) {
    const inside = versions.filter(({ head }) =>
      withinWindow(head.field, head.value ? historyTime(head.field, head.value) : head.deletedPlaybackTime),
    )
    const active = inside.filter(
      (version) =>
        !inside.some(
          ({ head }) =>
            head !== version.head &&
            hasClock(head.clock, version.head.clock) &&
            !hasClock(version.head.clock, head.clock),
        ),
    )
    const { head } = versions[0]!
    if (!active.length) {
      if (historyFor(head.field)) continue
      throw new Error('同步记录的版本关系无效')
    }
    const heads = active.map((item) => item.head)
    const stamp = active.map((item) => item.mark).join('/')
    const review = reviewHeads(head.field, heads)
    const known =
      review.row ??
      heads.find((item) => item.before)?.before ??
      heads.find((item) => item.value)?.value ??
      null
    const key = groupKey(head.field, head.id, known)
    save(key, { field: head.field, id: head.id, heads, stamp, ...review })
  }
  if (old) {
    for (const [field, rows] of old.fields) {
      for (const row of rows) {
        const id = rowKey(field, row)
        const key = groupKey(field, id, row)
        if (!visible.has(key) && withinWindow(field, historyTime(field, row))) {
          const updatedAt = field === 'books' ? backupTime(row.updatedAt) : historyTime(field, row)
          save(key, { field, id, row, heads: [], stamp: 'legacy:' + updatedAt })
        }
      }
    }
  }
  return { visible, withinWindow }
}

function members(row: RecordRow) {
  return new Set(rowSongs(row).map((song) => canonicalRowKey('songs', song)))
}

function uniquePlaylistNames<T>(playlists: T[], getRow: (item: T) => RecordRow) {
  const result = new Map<string, T | null>()
  for (const item of playlists) {
    const name = String(getRow(item).name)
    result.set(name, result.has(name) ? null : item)
  }
  return result
}

function localView(backup: AndroidBackup, remote: Map<string, RemoteRow>) {
  const rowsByField = projectBackup(backup)
  const remotePlaylists = [...remote].flatMap(([key, value]) =>
    value.field === 'playlists' && value.row ? [{ key, row: value.row }] : [],
  )
  const remoteNames = uniquePlaylistNames(remotePlaylists, (item) => item.row)
  const localNames = uniquePlaylistNames(rowsByField.get('playlists') ?? [], (row) => row)
  const local = new Map<string, { field: RecordField; id: string; row: RecordRow }>()
  for (const [field, rows] of rowsByField) {
    for (const row of rows) {
      const id = rowKey(field, row)
      const key = groupKey(field, id, row)
      const name = String(row.name)
      const remoteMatch =
        field === 'playlists' && !remote.has(key) && localNames.get(name) === row && remoteNames.get(name)
      const alignedKey = remoteMatch ? remoteMatch.key : key
      const existing = local.get(alignedKey)
      if (!existing || historyTime(field, row) > historyTime(field, existing.row))
        local.set(alignedKey, { field, id, row })
    }
  }
  return local
}

function incomingPlaylist(remote: RecordRow, local: RecordRow | undefined, prior: SeenRow | undefined) {
  if (!local) return remote
  const seen = new Set([...(prior?.members ?? []), ...members(local)])
  const songs = rowSongs(remote).filter((song) => !seen.has(canonicalRowKey('songs', song)))
  return songs.length ? { ...remote, songs } : undefined
}

function outgoingPlaylist(remote: RecordRow, local: RecordRow, prior: SeenRow | undefined) {
  if (!prior?.members) return
  const seen = new Set([...prior.members, ...members(remote)])
  const songs = rowSongs(local).filter((song) => !seen.has(canonicalRowKey('songs', song)))
  return songs.length ? { ...remote, songs: [...rowSongs(remote), ...songs] } : undefined
}

function plannedEdit(
  device: string,
  sequence: number,
  field: RecordField,
  value: RecordRow,
  prior: RemoteRow | undefined,
  previous: RecordEdit | undefined,
): RecordEdit {
  const context = joinedClock(prior?.heads ?? [])
  const sameBranch = previous && sameJSON(previous.clock, context)
  const ancestor = sameBranch ? previous.ancestor : context
  const priorValue = prior?.heads.length ? prior.row : null
  const before = sameBranch ? previous.before : priorValue
  let rewind: RecordEdit['rewind'] = null
  if (field === 'books' && priorValue && bookChapter(priorValue) === bookChapter(value)) {
    if (bookPoint(value) < bookPoint(priorValue)) rewind = [device, sequence]
    else if (sameBranch) rewind = previous.rewind
  }
  return {
    field,
    id: rowKey(field, value),
    clock: { ...context, [device]: sequence },
    ancestor,
    before,
    value,
    decision: false,
    rewind,
    deletedPlaybackTime: 0,
  }
}

function newerLocal(
  local: RecordRow,
  remote: RemoteRow,
  seen: SeenRow | undefined,
  conflicts: Set<RemoteRow>,
) {
  const { field, row } = remote
  if (remote.conflict || !remote.heads.length) return
  if (!row) {
    const history = historyFor(field)
    const removedAt = Math.max(...remote.heads.map((edit) => edit.deletedPlaybackTime))
    if (!history || !removedAt || historyTime(field, local) <= removedAt) return
    const before = remote.heads.find((edit) => edit.before)?.before
    if (before && field === 'recents' && (before.isBookChapter === true) !== (local.isBookChapter === true))
      return
    if (before) return { ...before, [history.time]: historyTime(field, local) }
    if (rowKey(field, local) === remote.id) return local
    return
  }
  if (field === 'playlists') return outgoingPlaylist(row, local, seen)
  if (field === 'books') {
    if (backupTime(local.updatedAt) <= backupTime(row.updatedAt) || equivalentBook(row, local)) return
    if (
      bookCanAdvance(row, local) ||
      (seen?.stamp === remote.stamp && seen.localBook && seen.localBook !== bookSignature(local))
    )
      return local
    conflicts.add(remote)
    return
  }
  const history = historyFor(field)
  if (!history || historyTime(field, local) <= historyTime(field, row)) return
  if (field === 'recents' && (row.isBookChapter === true) !== (local.isBookChapter === true)) {
    conflicts.add(remote)
    return
  }
  return { ...row, [history.time]: historyTime(field, local) }
}

function newerRemote(
  remote: RemoteRow,
  local: RecordRow | undefined,
  seen: SeenRow | undefined,
  conflicts: Set<RemoteRow>,
) {
  const { field, row, stamp } = remote
  if (!row || remote.conflict) return
  if (seen?.stamp === stamp) {
    if (field === 'books' && seen.conflict && local && !equivalentBook(row, local)) conflicts.add(remote)
    return
  }
  if (!local) return row
  if (field === 'playlists') return incomingPlaylist(row, local, seen)
  if (field === 'books') {
    if (backupTime(row.updatedAt) <= backupTime(local.updatedAt) || equivalentBook(row, local)) return
    if (bookCanAdvance(local, row) || seen?.localBook === bookSignature(local)) return row
    conflicts.add(remote)
    return
  }
  if (!historyFor(field) || historyTime(field, row) <= historyTime(field, local)) return
  if (field === 'recents' && (row.isBookChapter === true) !== (local.isBookChapter === true)) {
    conflicts.add(remote)
    return
  }
  return row
}

async function synchronize(options: SyncOptions) {
  const { deviceId, files, baseline, signal } = options
  const heads = await loadHeads(options)
  const { visible, withinWindow } = readView(heads)
  const current = localView(options.local, visible)
  const seen = baseline?.version === 1 ? (baseline.rows ?? {}) : {}
  const conflicts = new Set([...visible.values()].filter((item) => item.conflict))
  const previous = heads.replicas.find((replica) => replica.device === deviceId)
  const own = new Map(previous?.edits.map((row) => [editKey(row.field, row.id), row]))
  const sequence = heads.ownSequence + 1
  const sent = new Map<string, RecordEdit>()
  for (const [key, { field, row }] of current) {
    if (!withinWindow(field, historyTime(field, row))) continue
    const remote = visible.get(key)
    const next = remote ? newerLocal(row, remote, seen[key], conflicts) : row
    if (!next) continue
    const edit = plannedEdit(
      deviceId,
      sequence,
      field,
      next,
      remote,
      own.get(editKey(field, rowKey(field, next))),
    )
    own.set(editKey(field, edit.id), edit)
    sent.set(key, edit)
  }
  if (sent.size) {
    const edits = [...own.values()].filter((edit) =>
      withinWindow(edit.field, historyTime(edit.field, edit.value) || edit.deletedPlaybackTime),
    )
    const { name, text } = await encodeDavReplica({
      device: deviceId,
      sequence,
      clearedAt: previous?.clearedAt ?? 0,
      historyFloor: previous?.historyFloor ?? {},
      edits,
    })
    signal?.throwIfAborted()
    await files.writeFile(name, text)
    signal?.throwIfAborted()
    if ((await files.read(name)) !== text) throw new Error('WebDAV 服务器未完整保存设备记录，请重试')
    heads.names.set(deviceId, name)
    for (const [key, edit] of sent) {
      visible.set(key, {
        field: edit.field,
        id: edit.id,
        heads: [edit],
        row: edit.value,
        stamp: deviceId + ':' + sequence,
      })
    }
  }
  signal?.throwIfAborted()

  const delta = new Map<RecordField, RecordRow[]>()
  const observed = new Map<string, SeenRow>()
  for (const [key, remote] of visible) {
    const local = current.get(key)?.row
    const pulled = newerRemote(remote, local, seen[key], conflicts)
    const { field, row, stamp } = remote
    if (pulled) {
      const rows = delta.get(field) ?? []
      rows.push(pulled)
      delta.set(field, rows)
    }
    const view: SeenRow = { stamp }
    if (field === 'playlists' && row)
      view.members = [
        ...new Set([...(seen[key]?.members ?? []), ...(local ? members(local) : []), ...members(row)]),
      ]
    if (field === 'books') {
      const saved = pulled ?? local
      if (saved) view.localBook = bookSignature(saved)
      if (conflicts.has(remote)) view.conflict = true
    }
    observed.set(key, view)
  }
  for (const field of ['recents', 'recentContainers'] as const) {
    const rows = delta.get(field)
    if (!rows) continue
    rows.sort((left, right) => historyTime(field, right) - historyTime(field, left))
    rows.splice(historyFor(field)!.limit)
  }
  const backup = backupFromRows(delta)
  const nextBaseline: DavSyncBaseline = {
    version: 1,
    files: Object.fromEntries(heads.names),
    rows: Object.fromEntries(observed),
  }
  return {
    backup,
    changed: sent.size > 0,
    needsImport:
      Object.keys(backup.playbackProgress).length > 0 ||
      Object.values(backup.library).some((rows) => rows.length),
    conflicts: conflicts.size,
    baseline: nextBaseline,
  }
}

/** 安卓设备各自发布累积记录。网页只写自己的文件，缺失的本机条目不发布删除。 */
export function syncDavRecords(options: SyncOptions): ReturnType<typeof synchronize> {
  if (!davActorPattern.test(options.deviceId) || options.deviceId.startsWith(davLegacyPrefix))
    return Promise.reject(new Error('本机 WebDAV 同步设备标识无效'))
  // 多个 Web 标签页共用同一设备标识时，避免分别提交同一版本。
  const locks = typeof navigator !== 'undefined' ? navigator.locks : undefined
  return locks
    ? locks.request('melora:dav:' + options.deviceId, { signal: options.signal }, () => synchronize(options))
    : synchronize(options)
}
