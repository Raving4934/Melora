import { trackKey } from '../lib/track-key'
import { QualityBadge } from './QualityBadge'
import { usePreference } from '../lib/preferences'
import { memo, useCallback, useMemo, useState, type ReactNode } from 'react'
import {
  Check,
  ListStart,
  Download,
  Heart,
  ListMusic,
  ListPlus,
  LoaderCircle,
  MoreHorizontal,
  Pause,
  Play,
} from 'lucide-react'
import { useAPI, useDownloadMode } from '../lib/api'
import { catalogQualityBadge } from '../lib/quality-badge'
import { setFavorite } from '../lib/favorites'
import { FnosFileDetailsButton } from '../lib/fnos-file'
import { errorMessage, formatTime } from '../lib/format'
import { downloadLocalMusic } from '../lib/local-music'
import { useLocalMatches, type LocalMatch } from '../lib/local-playback'
import { measuredPlaybackAudio } from '../lib/play-quality'
import { guardOnlineOperation } from '../lib/source-state'
import type { SavedMusic } from '../lib/saved-music'
import type { Track } from '../lib/types'
import { player, usePlayer } from '../stores/player'
import { notify, useUI } from '../stores/ui'
import { Cover, IconButton, Modal, SourceName } from './UI'

const favoritesPath = '/library/favorites/tracks'

const FavoriteControl = memo(function FavoriteControl({
  track,
  liked,
  loading,
  size = 16,
  menu = false,
}: {
  track: Track
  liked: boolean
  loading: boolean
  size?: number
  menu?: boolean
}) {
  const [pending, setPending] = useState(false)
  const toggle = async () => {
    if (pending || loading) return
    setPending(true)
    try {
      if (await setFavorite('tracks', track, !liked)) {
        notify(liked ? '已取消收藏' : '已添加到喜欢的音乐', 'success')
      }
    } catch (error) {
      notify(errorMessage(error), 'error')
    } finally {
      setPending(false)
    }
  }
  const label = liked ? '取消收藏' : '收藏'
  return (
    <button
      type="button"
      className={`${menu ? 'track-menu-action' : 'icon-button'}${liked ? ' liked' : ''}`}
      aria-label={`${label} ${track.title}`}
      data-tooltip={menu ? undefined : label}
      aria-pressed={liked}
      disabled={pending || loading}
      onClick={(event) => {
        event.stopPropagation()
        void toggle()
      }}
    >
      <Heart size={size} fill={liked ? 'currentColor' : 'none'} />
      {menu && label}
    </button>
  )
})

export function FavoriteButton({
  track,
  size = 16,
  menu = false,
}: {
  track: Track
  size?: number
  menu?: boolean
}) {
  const favorites = useAPI<Track[]>(favoritesPath)
  const liked = favorites.data?.some((item) => trackKey(item) === trackKey(track)) || false
  return <FavoriteControl track={track} liked={liked} loading={favorites.isPending} size={size} menu={menu} />
}

function TrackActionButtons({
  track,
  menu = false,
  onAction,
  downloadsEnabled,
  chapter = false,
  inlineNext = false,
}: {
  inlineNext?: boolean
  chapter?: boolean
  track: Track
  menu?: boolean
  onAction?: () => void
  downloadsEnabled: boolean
}) {
  const nextLabel = chapter ? '下一集播放' : '下一首播放'
  const action = (callback: () => void) => {
    onAction?.()
    callback()
  }
  return (
    <>
      <button
        type="button"
        className={menu ? 'track-menu-action' : 'icon-button'}
        data-tooltip={menu ? undefined : '添加到歌单'}
        aria-label={`将 ${track.title} 添加到歌单`}
        onClick={() => action(() => useUI.getState().openPlaylist(track))}
      >
        <ListPlus size={18} />
        {menu && '添加到歌单'}
      </button>
      <button
        type="button"
        className={menu ? 'track-menu-action' : 'icon-button queue-add'}
        data-tooltip={menu ? undefined : '加入播放队列'}
        aria-label={`将 ${track.title} 加入队列`}
        onClick={() =>
          action(() => {
            const added = player.enqueue([track])
            notify(added ? '已加入播放队列' : '已在播放队列中', 'success')
          })
        }
      >
        <ListMusic size={18} />
        {menu && '加入播放队列'}
      </button>
      {(menu || inlineNext) && (
        <button
          type="button"
          className={menu ? 'track-menu-action' : 'icon-button'}
          aria-label={menu ? undefined : nextLabel + ' ' + track.title}
          data-tooltip={menu ? undefined : nextLabel}
          onClick={() =>
            action(() => {
              const added = player.enqueueNext(track)
              notify(added ? (chapter ? '已设为下一集播放' : '已设为下一首播放') : '当前正在播放', 'success')
            })
          }
        >
          <ListStart size={18} />
          {menu && nextLabel}
        </button>
      )}
      {(downloadsEnabled || track.providerId === 'local') && track.canDownload && (
        <button
          type="button"
          className={menu ? 'track-menu-action' : 'icon-button'}
          data-tooltip={menu ? undefined : '下载'}
          aria-label={`下载 ${track.title}`}
          onClick={() => {
            if (track.providerId === 'local') {
              action(
                () =>
                  void downloadLocalMusic([track.id]).catch((error) => notify(errorMessage(error), 'error')),
              )
            } else if (guardOnlineOperation(track, 'download')) {
              action(() => useUI.getState().openDownload(track))
            }
          }}
        >
          <Download size={18} />
          {menu && '下载'}
        </button>
      )}
    </>
  )
}

export function TrackArtist({
  artist,
  quality,
}: {
  artist: string
  quality: ReturnType<typeof catalogQualityBadge>
}) {
  const mode = usePreference('badge')
  return (
    <>
      {quality && <QualityBadge quality={quality} mode={mode} />}
      <span className="track-artist-name">{artist}</span>
    </>
  )
}

export function useTrackPlayback(trackId: string) {
  // 使用稳定的数字 selector；播放进度、音量等更新不会让无关歌曲行重渲染。
  const playbackState = usePlayer((state) => {
    if (trackKey(state.track) !== trackId) return 0
    return 1 | (state.playing ? 2 : 0) | (state.loading ? 4 : 0)
  })
  return {
    current: (playbackState & 1) !== 0,
    playing: (playbackState & 2) !== 0,
    loading: (playbackState & 4) !== 0,
  }
}

export function TrackTitle({
  title,
  playing,
  loading,
  localMatch,
}: {
  title: string
  playing: boolean
  loading: boolean
  localMatch?: boolean
}) {
  return (
    <span className="track-title">
      {loading ? (
        <LoaderCircle className="spin" size={14} aria-hidden="true" />
      ) : playing ? (
        <span className="track-equalizer" aria-hidden="true">
          <span className="bar bar-1" />
          <span className="bar bar-2" />
          <span className="bar bar-3" />
        </span>
      ) : null}
      <strong>{title}</strong>
      {localMatch && (
        <span className="track-local-badge" aria-hidden="true">
          本地
        </span>
      )}
    </span>
  )
}

export interface DetailRows {
  kind: '歌单' | '榜单' | '听书' | '收藏'
  ordinal: (track: Track, index: number) => number
  onPlay?: (track: Track) => void
  selected?: ReadonlySet<string>
  onSelect: (track: Track, index: number, range: boolean) => void
  progress?: { id: string; label: string }
}

const TrackRow = memo(function TrackRow({
  showPlatform,
  track,
  localMatch,
  tracks,
  index,
  liked,
  favoritesPending,
  actions,
  collectionId,
  detail,
  single,
  onOpenActions,
  downloadsEnabled,
}: {
  track: Track
  localMatch?: LocalMatch
  tracks: Track[]
  index: number
  liked: boolean
  favoritesPending: boolean
  actions?: (track: Track, index: number) => ReactNode
  collectionId?: string
  detail?: DetailRows
  showPlatform: boolean
  single: boolean
  onOpenActions: (track: Track) => void
  downloadsEnabled: boolean
}) {
  const { current, playing, loading } = useTrackPlayback(trackKey(track))
  const showCovers = usePreference('showCovers')
  const measured = measuredPlaybackAudio(localMatch?.audioSpec, null)
  const quality = localMatch
    ? measured && catalogQualityBadge([measured.resolvedQuality])
    : catalogQualityBadge(track.catalogQualities)
  const chapter = detail?.kind === '听书'
  const selected = detail?.selected?.has(trackKey(track))
  const ordinal = detail?.kind === '收藏' ? undefined : detail?.ordinal(track, index)
  const position = usePlayer((state) => (chapter && current ? Math.floor(state.position) : 0))
  const progress = position
    ? '已听 ' + formatTime(position)
    : detail?.progress?.id === track.id
      ? detail.progress.label
      : undefined
  const togglePlayback = () => {
    if (current) {
      player.toggle()
      return
    }
    if (detail?.onPlay) return detail.onPlay(track)
    // 集合内的单曲播放同样保留来源上下文，历史才能按歌单/听书分类。
    if (collectionId) void player.playCollection(collectionId, tracks, track)
    else if (single) void player.play(track)
    else void player.play(track, tracks)
  }

  return (
    <div
      data-track-id={detail && trackKey(track)}
      className={`track-row ${current ? 'is-current' : ''} ${selected ? 'is-picked' : ''}`}
    >
      <button
        type="button"
        className="track-main"
        aria-label={`${selected !== undefined ? '选择' : playing ? '暂停' : '播放'} ${track.title}`}
        aria-pressed={selected}
        aria-description={
          chapter
            ? [formatTime(track.duration), progress].filter(Boolean).join(' · ')
            : [
                track.artist,
                track.album,
                localMatch && '匹配本地歌曲',
                quality && `${localMatch ? '本地音质' : '目录最高音质'} · ${quality.detail}`,
              ]
                .filter(Boolean)
                .join(' · ')
        }
        aria-current={current || undefined}
        onClick={(e) =>
          selected !== undefined ? detail?.onSelect(track, index, e.shiftKey) : togglePlayback()
        }
      >
        {selected !== undefined ? (
          <span className="detail-check" aria-hidden="true">
            {selected && <Check size={14} strokeWidth={3} />}
          </span>
        ) : (
          ordinal !== undefined && (
            <span className="detail-index" data-rank={ordinal} aria-hidden="true">
              {ordinal}
            </span>
          )
        )}
        {showCovers && !chapter && (
          <span className="track-art">
            <Cover src={track.coverUrl} />
            <span className="row-play" aria-hidden="true">
              {playing ? <Pause size={16} fill="currentColor" /> : <Play size={16} fill="currentColor" />}
            </span>
          </span>
        )}
        <span>
          <TrackTitle title={track.title} playing={playing} loading={loading} localMatch={!!localMatch} />
          {chapter ? (
            <small className="episode-meta">
              {formatTime(track.duration)}
              {progress && <b>{progress}</b>}
            </small>
          ) : (
            <small>
              <TrackArtist artist={track.artist} quality={quality} />
              {showPlatform && (
                <span className="search-track-platform">
                  <SourceName id={track.providerId} />
                </span>
              )}
            </small>
          )}
        </span>
      </button>
      {selected === undefined && (
        <>
          {!chapter && <span className="track-album">{track.album}</span>}
          {chapter ? (
            <span className="episode-time">
              {progress && <b>{progress}</b>}
              {formatTime(track.duration)}
            </span>
          ) : (
            <span className="track-duration">{formatTime(track.duration)}</span>
          )}
          <div className={`track-actions ${actions ? 'custom-actions' : ''}`}>
            {actions ? (
              actions(track, index)
            ) : (
              <>
                <FavoriteControl track={track} liked={liked} loading={favoritesPending} />
                <TrackActionButtons
                  track={track}
                  downloadsEnabled={downloadsEnabled}
                  inlineNext={!!detail && detail.kind !== '收藏'}
                  chapter={chapter}
                />
                <IconButton
                  label={`更多操作 ${track.title}`}
                  className="track-more-button"
                  data-tooltip="更多操作"
                  aria-haspopup="dialog"
                  onClick={() => onOpenActions(track)}
                >
                  <MoreHorizontal size={20} />
                </IconButton>
              </>
            )}
          </div>
        </>
      )}
    </div>
  )
})

export function TrackList({
  showPlatform = false,
  tracks,
  compact = false,
  actions,
  collectionId,
  single = false,
  detail,
  music,
}: {
  tracks: Track[]
  compact?: boolean
  actions?: (track: Track, index: number) => ReactNode
  collectionId?: string
  detail?: DetailRows
  showPlatform?: boolean
  single?: boolean
  music?: SavedMusic
}) {
  // 从专辑或歌手跳到搜索时，只把同平台且元数据吻合的结果计入来源。
  const matches = useMemo(
    () =>
      music
        ? tracks.filter(
            (track) =>
              music.id.startsWith(track.providerId + ':') &&
              (music.kind === 'album'
                ? track.album === music.title && (!music.artist || track.artist === music.artist)
                : track.artist === music.title),
          )
        : [],
    [music, tracks],
  )
  const members = useMemo(() => new Set(matches), [matches])
  const localMatches = useLocalMatches(detail?.kind === '听书' ? [] : tracks)
  const [actionTrack, setActionTrack] = useState<Track | null>(null)
  const downloadsEnabled = useDownloadMode() !== 'disabled'
  const favorites = useAPI<Track[]>(favoritesPath, !actions)
  const favoriteIds = useMemo(() => new Set(favorites.data?.map(trackKey) ?? []), [favorites.data])
  const openActions = useCallback((track: Track) => setActionTrack(track), [])

  return (
    <>
      <div className={`track-list ${compact ? 'compact' : ''}`}>
        {!compact && !detail && (
          <div className="track-labels" aria-hidden="true">
            <span>歌曲</span>
            <span>专辑</span>
            <span>时长</span>
            <span />
          </div>
        )}
        {tracks.map((track, index) => (
          <TrackRow
            key={trackKey(track)}
            track={track}
            localMatch={!track.bookAlbumId ? localMatches.get(track.id) : undefined}
            tracks={members.has(track) ? matches : tracks}
            index={index}
            detail={detail}
            showPlatform={showPlatform}
            single={single}
            liked={favoriteIds.has(trackKey(track))}
            favoritesPending={favorites.isPending}
            actions={actions}
            collectionId={music && members.has(track) ? music.kind + ':' + music.id : collectionId}
            onOpenActions={openActions}
            downloadsEnabled={downloadsEnabled}
          />
        ))}
      </div>
      {actionTrack && (
        <TrackActionDialog
          title={detail?.kind === '听书' ? '章节操作' : '歌曲操作'}
          track={actionTrack}
          onClose={() => setActionTrack(null)}
          liked={favoriteIds.has(trackKey(actionTrack))}
          loading={favorites.isPending}
        />
      )}
    </>
  )
}

export function TrackActionDialog({
  track: actionTrack,
  onClose,
  liked,
  loading,
  title = '歌曲操作',
}: {
  track: Track
  onClose: () => void
  liked: boolean
  loading: boolean
  title?: string
}) {
  const downloadsEnabled = useDownloadMode() !== 'disabled'
  const chapter = title === '章节操作' || title === '节目操作' || !!actionTrack.bookAlbumId
  return (
    <Modal title={title} className="track-action-dialog" onClose={onClose} mobileSheet={!chapter}>
      <div className="track-menu-heading">
        <Cover src={actionTrack.coverUrl} />
        <div>
          <strong>{actionTrack.title}</strong>
          <p>{actionTrack.artist}</p>
        </div>
      </div>
      <FavoriteControl track={actionTrack} liked={liked} loading={loading} size={18} menu />
      <TrackActionButtons
        track={actionTrack}
        chapter={chapter}
        menu
        downloadsEnabled={downloadsEnabled}
        onAction={onClose}
      />
      <FnosFileDetailsButton track={actionTrack} className="track-menu-action" onClose={onClose} />
    </Modal>
  )
}
