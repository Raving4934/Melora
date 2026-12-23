import { trackKey } from '../lib/track-key'
import { useState, type ReactNode } from 'react'
import { AudioLines, ChevronRight, UserRound } from 'lucide-react'
import { Link } from 'react-router'
import { idPath, useAPI } from '../lib/api'
import { normalizeCoverURL } from '../lib/cover'
import { qualityName } from '../lib/format'
import { catalogQualityBadge } from '../lib/quality-badge'
import { useSourceNames } from '../lib/source-names'
import type { SourcesState } from '../lib/source-types'
import type { SearchResult, Track } from '../lib/types'
import { usePlayer } from '../stores/player'
import { Cover } from './Cover'
import { QualityBadge } from './QualityBadge'
import './PlayerInfo.css'

function ArtistPortrait({ source }: { source?: string }) {
  const [failed, setFailed] = useState('')
  const cover = normalizeCoverURL(source)
  return (
    <span className="player-info-avatar" aria-hidden="true">
      {cover && cover !== failed ? (
        <Cover src={cover} onUnavailable={() => setFailed(cover)} />
      ) : (
        <UserRound size={25} />
      )}
    </span>
  )
}

function InfoEntry({
  title,
  subtitle,
  thumbnail,
  to,
}: {
  title: string
  subtitle: string
  thumbnail: ReactNode
  to?: string
}) {
  const content = (
    <>
      {thumbnail}
      <span>
        <small>{subtitle}</small>
        <strong>{title}</strong>
      </span>
    </>
  )
  return to ? (
    <Link className="player-info-entry" to={to} aria-label={title}>
      {content}
      <ChevronRight size={19} aria-hidden="true" />
    </Link>
  ) : (
    <div className="player-info-entry">{content}</div>
  )
}

export function PlayerInfo({
  active = true,
  track,
  lyricSource,
  immersive,
}: {
  active?: boolean
  track: Track
  lyricSource?: string
  immersive: boolean
}) {
  const label = useSourceNames()
  const source = usePlayer((state) => state.sourceId)
  const matchedLocal = usePlayer(
    (state) => trackKey(state.track) === trackKey(track) && !!state.localPlaybackId,
  )
  const resolvedPlatform = usePlayer((state) => state.resolvedTrack?.providerId)
  const quality = usePlayer((state) => state.resolvedQuality)
  const spec = usePlayer((state) => state.audioSpec)
  const loading = usePlayer((state) => state.loading)
  const autoSwitch = usePlayer((state) => state.autoSwitchSource)
  const local = track.providerId === 'local'
  const localAudio = local || matchedLocal
  const sources = useAPI<SourcesState>('/sources', active && !!source && !localAudio)
  const name = sources.isPlaceholderData
    ? undefined
    : sources.data?.items?.find((item) => item.id === source)?.name
  const platform = local
    ? '本地歌曲'
    : label(track.providerId, undefined, track.providerId === 'demo') || '本地音频'
  const playbackSource = localAudio
    ? local
      ? '本地文件'
      : '本地音乐'
    : loading
      ? '正在解析…'
      : [
          name || (source ? '自定义音源' : '暂无信息'),
          resolvedPlatform && resolvedPlatform !== track.providerId ? label(resolvedPlatform) : null,
        ]
          .filter(Boolean)
          .join(' · ')
  const qualityText = loading
    ? '正在解析…'
    : quality
      ? quality === 'standard'
        ? '标准'
        : qualityName(quality)
      : '暂未识别音质'
  const details =
    !loading && spec
      ? [
          spec.bitDepth && spec.bitDepth + '-bit',
          spec.sampleRate && spec.sampleRate / 1000 + ' kHz',
          spec.bitrateKbps && spec.bitrateKbps + ' kbps',
          spec.codec.toUpperCase(),
        ]
          .filter(Boolean)
          .join(' · ')
      : qualityText
  const badge = quality && !loading ? catalogQualityBadge([quality]) : null
  const badgeLabel = badge?.label === 'HR' ? 'HI-RES' : badge?.label
  const artist = track.artist?.trim() || ''
  const book = track.bookAlbumId
  const album = track.album?.trim() || (book ? track.title : '')
  const search = (type: 'album' | 'artist' | 'book', q: string) =>
    `/search?q=${encodeURIComponent(q)}&type=${type}&source=${encodeURIComponent(local ? 'all' : track.providerId)}`
  const albumLink = book ? '/audiobooks/albums/' + idPath('kw:book_album_' + book) : search('album', album)
  const artistLink = search(book ? 'book' : 'artist', artist)
  const findPortrait =
    active && !immersive && !book && !!artist && /^(tx|wy|kw|kg|mg)$/.test(track.providerId)
  const artistResult = useAPI<SearchResult>(artistLink + '&page=1', findPortrait)
  const match =
    !artistResult.isPlaceholderData && Array.isArray(artistResult.data?.artists)
      ? artistResult.data.artists.filter((candidate) => candidate?.name === artist)
      : []
  const portrait = match.length === 1 && typeof match[0].coverUrl === 'string' ? match[0].coverUrl : undefined

  const audioSources = (
    <>
      <div>
        <dt>播放源</dt>
        <dd>
          {playbackSource}
          {!localAudio && !loading && source && autoSwitch && (
            <span className="player-info-switch">
              <span aria-hidden="true"> · </span>已启用自动换源
            </span>
          )}
        </dd>
      </div>
      {local && !!track.year && (
        <div>
          <dt>发行年份</dt>
          <dd>{track.year}</dd>
        </div>
      )}
      {lyricSource && (
        <div>
          <dt>{book ? '字幕来源' : '歌词来源'}</dt>
          <dd>{lyricSource}</dd>
        </div>
      )}
    </>
  )
  const creator = artist || (book ? '未知演播者' : '未知艺术家')
  const collection = album || '未知专辑'

  return (
    <section className="player-info-scroll" aria-label="歌曲信息">
      {immersive ? (
        <div className="player-info-notes">
          <span className="player-notes-watermark" aria-hidden="true">
            <span>{Array.from(track.title).slice(0, 12).join('')}</span>
          </span>
          <div className="player-notes-heading">
            <p>{book ? '有声专辑' : '唱片内页'}</p>
            <h1>{track.title}</h1>
            {artist ? (
              <Link className="player-notes-creator" to={artistLink} aria-label={creator}>
                <span>{creator}</span>
                <ChevronRight size={19} aria-hidden="true" />
              </Link>
            ) : (
              <p className="player-notes-creator">{creator}</p>
            )}
          </div>
          <div className="player-notes-metadata">
            <div className="player-notes-album">
              <p>收录专辑</p>
              {album ? (
                <Link to={albumLink} aria-label={collection}>
                  <span>{collection}</span>
                  <ChevronRight size={19} aria-hidden="true" />
                </Link>
              ) : (
                <span>{collection}</span>
              )}
            </div>
            <dl className="player-notes-facts">
              <div>
                <dt>实际音质</dt>
                <dd>{badgeLabel || qualityText}</dd>
              </div>
              <div>
                <dt>音乐平台</dt>
                <dd>{platform}</dd>
              </div>
            </dl>
            {(badgeLabel || details !== qualityText) && <p className="player-info-format">{details}</p>}
            <dl className="player-info-sources">{audioSources}</dl>
          </div>
        </div>
      ) : (
        <div className="player-info-profile">
          <section aria-label={book ? '有声专辑' : '出自专辑'}>
            <InfoEntry
              title={collection}
              subtitle={book ? '有声专辑' : '收录专辑'}
              thumbnail={<Cover src={track.coverUrl} />}
              to={album ? albumLink : undefined}
            />
          </section>
          <section aria-label={book ? '演播者' : '参与创作的艺术家'}>
            <InfoEntry
              title={creator}
              subtitle={book ? '演播者' : '主创艺术家'}
              thumbnail={<ArtistPortrait source={portrait} />}
              to={artist ? artistLink : undefined}
            />
          </section>
          <section className="player-info-audio" aria-label="音频信息">
            <h2>
              <AudioLines size={18} aria-hidden="true" />
              音频信息
            </h2>
            <dl className="player-info-facts">
              <div>
                <dt>{book ? '听书平台' : '歌曲来源'}</dt>
                <dd>{platform}</dd>
              </div>
              <div>
                <dt>播放音质</dt>
                <dd className="player-info-quality">
                  {badge && badgeLabel && (
                    <QualityBadge quality={{ ...badge, label: badgeLabel }} mode="icon-label" />
                  )}
                  {details !== qualityText && <span className="sr-only">{qualityText} </span>}
                  <span>{details}</span>
                </dd>
              </div>
              {audioSources}
            </dl>
          </section>
        </div>
      )}
    </section>
  )
}
