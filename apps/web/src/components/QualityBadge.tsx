import { AudioLines } from 'lucide-react'
import type { Preferences } from '../lib/preferences'
import type { catalogQualityBadge } from '../lib/quality-badge'

export function QualityBadge({
  quality,
  mode,
}: {
  quality: NonNullable<ReturnType<typeof catalogQualityBadge>>
  mode: Preferences['badge']
}) {
  const spec = quality.detail.split(' · ').slice(1).join(' ')
  return (
    <span className="quality-badge" data-quality={quality.label} aria-hidden="true">
      {mode === 'icon-label' && <AudioLines size={11} strokeWidth={2.4} />}
      {quality.label}
      {mode === 'split' && spec && <span>{spec}</span>}
    </span>
  )
}
