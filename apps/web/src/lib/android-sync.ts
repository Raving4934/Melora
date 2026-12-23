import { trackKey } from './track-key'
import { api, APIError, idPath, invalidate, send } from './api'
import { currentDataSignal } from './data-identity'
import { errorMessage } from './format'
import { librarySources, prepareFavoriteChapter } from './library-sources'
import { mergeSavedMusic, readSavedMusic } from './saved-music'
import type { Collection, HistoryEntry, Track, UserPlaylist } from './types'
import {
  androidUidAssignment,
  parseAndroidBackup,
  toAndroidPlaylist,
  toAndroidPlaylistId,
  toAndroidSavedMusic,
  toAndroidTrack,
  toWebBookId,
  toWebPlaylistId,
  toWebSavedMusic,
  toWebTrack,
  withAndroidSongUid,
  type AndroidBackup,
  type AndroidRecent,
  type AndroidUidFor,
} from './android-sync-format'
import { exportBookProgress, mergeBookProgress, unpackBookProgress } from './android-sync-progress'
import {
  historyMillis,
  latest,
  containerIdentity,
  mergeBackupRecords,
  importedRecentCollection,
  mergeRecentEntries,
  readBackupRecords,
  saveBackupRecords,
  toImportedEntry,
} from './android-sync-records'

const favoriteTracks = '/library/favorites/tracks'
const favoriteLists = '/library/favorites/playlists'
const userLists = '/library/playlists'
const historyEntries = '/library/history/entries'
const listPath = (id: string) => userLists + '/' + idPath(id)

export async function previewAndroidImport(file: Pick<Blob, 'size' | 'arrayBuffer'>) {
  const { library, playbackProgress } = await parseAndroidBackup(file)
  let skipped = 0
  function map<A, B>(items: A[], select: (item: A) => B | undefined) {
    return items.flatMap((item) => {
      const value = select(item)
      if (value === undefined) {
        skipped++
        return []
      }
      return [value]
    })
  }
  const tracks = map(library.favorites, (song) => {
    const track = toWebTrack(song)
    if (song.isBookChapter && !toWebBookId(song.source, song.albumId)) return
    return track && { song, trackId: trackKey(track) }
  })
  const playlists = map(library.favoritePlaylists, toWebPlaylistId)
  const albums = map(library.favoriteAlbums, (row) => toWebSavedMusic(row, 'album'))
  const artists = map(library.favoriteArtists, (row) => toWebSavedMusic(row, 'artist'))
  const own = library.playlists.map((row) => ({
    ...row,
    trackIds: map(row.songs, (song) => trackKey(toWebTrack(song)) || undefined),
  }))
  const recents = map(library.recents, (song) => (toImportedEntry(song) ? song : undefined))
  const ownIds = new Set(own.map(({ id }) => id))
  const recentContainers = map(library.recentContainers, (row) =>
    ownIds.has(row.id) || importedRecentCollection(row, {}) ? row : undefined,
  )
  const original = [
    ...library.favorites,
    ...library.recents,
    ...library.playlists.flatMap((item) => item.songs),
  ]
  const { checkpoints, unsupported } = unpackBookProgress(playbackProgress, original)
  return {
    tracks,
    playlists,
    albums,
    artists,
    own,
    recents,
    recentContainers,
    checkpoints,
    skipped: skipped + unsupported,
  }
}

export type AndroidImportPreview = Awaited<ReturnType<typeof previewAndroidImport>>
export type AndroidImportResult = { added: number; errors: string[]; stopped: boolean }

export async function importAndroidBackup(
  preview: AndroidImportPreview,
  signal = currentDataSignal(),
): Promise<AndroidImportResult> {
  signal.throwIfAborted()
  const result: AndroidImportResult = { added: 0, errors: [], stopped: false }
  async function attempt(label: string, action: () => Promise<unknown> | unknown) {
    if (result.stopped) return
    signal.throwIfAborted()
    try {
      return await action()
    } catch (error) {
      signal.throwIfAborted()
      result.errors.push(label + ' · ' + errorMessage(error))
      if (
        error instanceof APIError &&
        (error.status === 0 ||
          error.status === 401 ||
          error.status === 403 ||
          error.status === 429 ||
          error.catalogRetryAt !== undefined)
      )
        result.stopped = true
    }
  }
  const detailsOnly = [
    ...preview.tracks.map((item) => item.song),
    ...preview.recents,
    ...preview.own.flatMap((item) => item.songs),
  ].filter((item) => (item.source === 'kg' || item.source === 'mg') && toWebTrack(item))
  if (preview.recents.length || preview.recentContainers.length || detailsOnly.length)
    await attempt('最近播放', () => {
      result.added += mergeBackupRecords({
        recents: preview.recents,
        recentContainers: preview.recentContainers,
        originals: detailsOnly,
      })
    })
  await attempt('听书断点', () => {
    result.added += mergeBookProgress(preview.checkpoints)
  })
  await attempt('收藏专辑和歌手', () => {
    result.added += mergeSavedMusic([...preview.albums, ...preview.artists])
  })

  try {
    if (preview.tracks.length)
      await attempt('收藏歌曲', async () => {
        const existing = new Set((await api<Track[]>(favoriteTracks, { signal })).map(trackKey))
        for (const { song, trackId } of preview.tracks) {
          if (result.stopped) break
          await attempt(song.name || trackId, async () => {
            if (!existing.has(trackId)) {
              await send(favoriteTracks + '/' + idPath(trackId), 'POST', undefined, signal)
              signal.throwIfAborted()
              existing.add(trackId)
              result.added++
            }
            const album = song.isBookChapter ? toWebBookId(song.source, song.albumId) : undefined
            if (album) prepareFavoriteChapter(trackId, true, album)?.()
          })
        }
      })
    if (preview.playlists.length)
      await attempt('收藏歌单和听书', async () => {
        const existing = new Set((await api<Collection[]>(favoriteLists, { signal })).map((row) => row.id))
        for (const id of preview.playlists) {
          if (existing.has(id) || result.stopped) continue
          await attempt(id, async () => {
            await send(favoriteLists + '/' + idPath(id), 'POST', undefined, signal)
            signal.throwIfAborted()
            existing.add(id)
            result.added++
          })
        }
      })
    if (preview.own.length)
      await attempt('自建歌单', async () => {
        const existing = await api<UserPlaylist[]>(userLists, { signal })
        for (const row of preview.own) {
          if (result.stopped) break
          await attempt(row.name, async () => {
            const links = readBackupRecords().playlistLinks
            if (row.importSource) {
              const { trackIds: _, ...record } = row
              const restored = await api<UserPlaylist>('/library/playlist-import/restore', {
                method: 'POST',
                signal,
                timeoutMs: 125_000,
                body: JSON.stringify({
                  ...record,
                  songs: record.songs.map(({ playedAt: _, ...song }) => song),
                }),
              })
              signal.throwIfAborted()
              const prior = existing.find((item) => item.id === restored.id)
              result.added += Math.max(0, restored.trackCount - (prior?.trackCount ?? 0)) + (prior ? 0 : 1)
              if (!prior) existing.push(restored)
              if (links[row.id] !== restored.id)
                saveBackupRecords({ playlistLinks: { ...links, [row.id]: restored.id } })
              return
            }
            const title = [...row.name].slice(0, 80).join('')
            const known =
              existing.find((item) => item.id === row.id || item.id === links[row.id]) ??
              existing.find((item) => item.title === title)
            const playlist = known
              ? await api<UserPlaylist>(listPath(known.id), { signal })
              : await send<UserPlaylist>(
                  userLists,
                  'POST',
                  { title, description: [...row.description].slice(0, 300).join('') },
                  signal,
                )
            signal.throwIfAborted()
            if (!known) {
              existing.push(playlist)
              result.added++
            }
            if (links[row.id] !== playlist.id)
              saveBackupRecords({ playlistLinks: { ...links, [row.id]: playlist.id } })
            const memberIds = new Set((playlist.tracks ?? []).map(trackKey))
            for (const trackId of row.trackIds) {
              if (result.stopped) break
              if (memberIds.has(trackId)) continue
              await attempt(row.name + ' · ' + trackId, async () => {
                await send(listPath(playlist.id) + '/tracks', 'POST', { trackId }, signal)
                signal.throwIfAborted()
                memberIds.add(trackId)
                result.added++
              })
            }
          })
        }
      })
  } finally {
    if (!signal.aborted) await Promise.all([invalidate('/library'), invalidate('/recommendations')])
  }
  return result
}

function webRecentCollection(
  entry: HistoryEntry,
  title: string,
  cover: string,
  chart = false,
): AndroidRecent | undefined {
  const { contextId: id, track, playedAt } = entry
  if (!id || !title) return
  const source = /^(kw|kg|wy|tx|mg):/.exec(id)?.[1] || track.providerId
  const samePlatform = id.startsWith(source + ':')
  const raw = samePlatform ? id.slice(source.length + 1) : id
  let kind = 'playlist'
  let target = raw
  if (entry.kind === 'audiobook') {
    kind = 'book'
    const book = toAndroidPlaylistId(source, id)
    if (!book) return
    target = book
  } else if (chart || raw.startsWith('chart_') || raw.startsWith('chart:')) {
    kind = 'board'
    target = raw.replace(/^chart[_:]/, '')
  } else if (id.startsWith('album:')) kind = 'album'
  else if (id.startsWith('artist:')) kind = 'artist'
  else if (id.startsWith('local:')) kind = 'user'
  else if (id === 'daily-recommendations' || id === 'guess-recommendations') kind = id.split('-')[0]!
  else if (id.startsWith('new-tracks-')) kind = 'new'
  else {
    const playlistId = samePlatform && toAndroidPlaylistId(source, id)
    if (!playlistId) return
    target = playlistId
  }
  return {
    id: target,
    source: kind === 'user' ? 'local' : source,
    name: title,
    artist: track.artist,
    img: cover,
    description: '',
    total: 0,
    kind,
    updatedAt: historyMillis(playedAt),
    queueId: id,
  }
}

export function exportAndroidSavedMusic() {
  const fields = readSavedMusic()
  return {
    favoriteAlbums: fields.filter((row) => row.kind === 'album').map(toAndroidSavedMusic),
    favoriteArtists: fields.filter((row) => row.kind === 'artist').map(toAndroidSavedMusic),
  }
}

export function exportRecentContainers(
  history: HistoryEntry[],
  sources = librarySources().collections,
  playlists: UserPlaylist[] = [],
  playlistLinks = readBackupRecords().playlistLinks,
) {
  return history.flatMap((entry) => {
    const id = entry.contextId
    if (!id) return []
    const collection = sources.get(id)
    const cached = collection || playlists.find((item) => item.id === id)
    const title =
      cached?.title ||
      (entry.kind === 'audiobook' || id.startsWith('album:') ? entry.track.album : '') ||
      (id.startsWith('artist:') ? entry.track.artist : '')
    const item = webRecentCollection(
      entry,
      title,
      cached?.coverUrl || entry.track.coverUrl,
      collection?.chart,
    )
    if (item?.source === 'local')
      item.id = Object.keys(playlistLinks).find((key) => playlistLinks[key] === id) || id
    return item ?? []
  })
}

function playlistBinding(item: UserPlaylist, uidFor: AndroidUidFor) {
  if (!item.importSource) return
  const uids = (ids?: string[]) => (ids ?? []).flatMap((key) => uidFor(key) ?? [])
  const { source, value } = item.importSource
  return {
    importSource: { source, value },
    lastSyncedUids: uids(item.lastSyncedIDs),
    excludedImportedUids: uids(item.excludedImportedIDs),
    locallyAddedUids: uids(item.locallyAddedIDs),
  }
}

export async function exportAndroidBackup(signal = currentDataSignal()): Promise<AndroidBackup> {
  const [tracks, collections, history, playlistHeaders] = await Promise.all([
    api<Track[]>(favoriteTracks, { signal }),
    api<Collection[]>(favoriteLists, { signal }),
    api<HistoryEntry[]>(historyEntries, { signal }),
    api<UserPlaylist[]>(userLists, { signal }),
  ])
  const playlists: UserPlaylist[] = []
  // 本机数据库查询也逐项读，避免多个大列表同时载入。
  for (const header of playlistHeaders)
    playlists.push(await api<UserPlaylist>(listPath(header.id), { signal }))
  signal.throwIfAborted()
  const stored = readBackupRecords()
  const sources = librarySources()
  const original = new Map(
    [...stored.originals, ...stored.recents].map((song) => [trackKey(toWebTrack(song)), song]),
  )
  const androidTrack = (track: Track, album?: string) => {
    const song = original.get(trackKey(track))
    return toAndroidTrack(track, album || sources.chapters.get(trackKey(track)), song)
  }
  const uidFor = androidUidAssignment()
  for (const item of playlists) {
    if (!item.importSource) continue
    // 被排除的歌曲仍须占用原 UID，否则手机刷新平台歌单时会重新加回。
    for (const key of [...(item.lastSyncedIDs ?? []), ...(item.excludedImportedIDs ?? [])]) {
      if (!key.includes('@')) uidFor(key, original.get(key)?.songmid)
    }
  }
  const favorites = tracks
    .flatMap((track) => androidTrack(track) ?? [])
    .map((song) => withAndroidSongUid(song, uidFor))
  const recents = mergeRecentEntries(history, stored.recents).flatMap((entry) => {
    const song = androidTrack(entry.track, entry.kind === 'audiobook' ? entry.contextId : undefined)
    return song ? [{ ...withAndroidSongUid(song, uidFor), playedAt: historyMillis(entry.playedAt) }] : []
  })
  const newerContainers = exportRecentContainers(
    history,
    sources.collections,
    playlists,
    stored.playlistLinks,
  )
  return {
    version: 1,
    library: {
      favorites,
      favoritePlaylists: collections.flatMap((item) => toAndroidPlaylist(item) ?? []),
      ...exportAndroidSavedMusic(),
      recents,
      recentContainers: latest(
        stored.recentContainers,
        newerContainers,
        containerIdentity,
        (row) => row.updatedAt,
      ).rows.sort((a, b) => b.updatedAt - a.updatedAt),
      playlists: playlists.map((item) => {
        const songs = (item.tracks ?? [])
          .flatMap((track) => androidTrack(track) ?? [])
          .map((song) => withAndroidSongUid(song, uidFor))
        return {
          id:
            Object.keys(stored.playlistLinks).find((key) => stored.playlistLinks[key] === item.id) || item.id,
          name: item.title,
          description: item.description,
          songs,
          ...playlistBinding(item, uidFor),
        }
      }),
    },
    playbackProgress: exportBookProgress(uidFor),
  }
}

export function encodeAndroidBackup(data: AndroidBackup & { historyClearedAt?: number }) {
  const library = Object.fromEntries(Object.entries(data.library).filter(([, rows]) => rows.length))
  const hasProgress = Object.keys(data.playbackProgress).length > 0
  if (!Object.keys(library).length && !hasProgress) throw new Error('当前没有可导出的资料')
  return JSON.stringify({
    version: data.version,
    ...(Object.keys(library).length
      ? {
          library: {
            ...library,
            ...(data.historyClearedAt && library.recents ? { historyClearedAt: data.historyClearedAt } : {}),
          },
        }
      : {}),
    ...(hasProgress ? { playbackProgress: data.playbackProgress } : {}),
  })
}
