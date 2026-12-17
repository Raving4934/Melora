import { usePreference } from '../lib/preferences'
// 与 TrackList、CollectionGrid 共享列宽、行高和容器断点。占位不挂载播放器及交互控件。
export function TrackListSkeleton({ count = 6, compact = false }: { count?: number; compact?: boolean }) {
  const showCovers = usePreference('showCovers')
  return (
    <div className={`track-list track-skeleton ${compact ? 'compact' : ''}`} aria-hidden="true">
      {!compact && <div className="track-labels" />}
      {Array.from({ length: count }, (_, index) => (
        <div className="track-row" key={index}>
          <div className="track-main">
            {showCovers && (
              <span className="track-art">
                <span className="cover skeleton-block" />
              </span>
            )}
            <span className="skeleton-copy">
              <span className="skeleton-block skeleton-line" />
              <small className="skeleton-block" />
            </span>
          </div>
          <span className="track-album">
            <span className="skeleton-block skeleton-line" />
          </span>
          <span className="track-duration skeleton-block" />
          <span className="track-actions skeleton-block" />
        </div>
      ))}
    </div>
  )
}
export function CollectionGridSkeleton({ count = 6, overlay = true }: { count?: number; overlay?: boolean }) {
  return (
    <div
      className={`collection-grid collection-skeleton ${overlay ? '' : 'user-playlist-grid'}`}
      aria-hidden="true"
    >
      {Array.from({ length: count }, (_, index) => (
        <div className="collection-item" key={index}>
          <div className="collection-art">
            {overlay ? (
              <>
                <span className="collection-art-link">
                  <span className="cover skeleton-block" />
                </span>
                <span className="collection-actions">
                  <span className="skeleton-block" />
                </span>
              </>
            ) : (
              <span className="cover skeleton-block" />
            )}
          </div>
          <div className="collection-copy">
            <span className="skeleton-block skeleton-line" />
            <span className="skeleton-block skeleton-line" />
          </div>
        </div>
      ))}
    </div>
  )
}
