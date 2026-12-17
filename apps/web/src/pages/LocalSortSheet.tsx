import {
  ArrowDown,
  ArrowUp,
  CalendarDays,
  Check,
  Disc3,
  HardDrive,
  History,
  Music2,
  Type,
  User,
} from 'lucide-react'
import { useId } from 'react'
import { Modal } from '../components/UI'
import { localSortLabels, type LocalSort } from './LocalMusicOrdering'
import './LocalSortSheet.css'

const fields = {
  fileName: { icon: Type, description: '按文件名字母与拼音顺序排布' },
  title: { icon: Music2, description: '按歌曲名字母与拼音顺序排布' },
  artist: { icon: User, description: '按歌手/艺术家名称排布' },
  album: { icon: Disc3, description: '按专辑名字母与拼音顺序排布' },
  year: { icon: CalendarDays, description: '按音频标签记录的发行年份排布' },
  size: { icon: HardDrive, description: '按文件占用磁盘大小排布' },
  modifiedAt: { icon: History, description: '按音频文件最后修改时间排布' },
} satisfies Record<LocalSort, { icon: typeof Type; description: string }>

export function LocalSortSheet({
  field,
  descending,
  onFieldChange,
  onDirectionChange,
  onClose,
}: {
  field: LocalSort
  descending: boolean
  onFieldChange: (field: LocalSort) => void
  onDirectionChange: (descending: boolean) => void
  onClose: () => void
}) {
  const id = useId()
  return (
    <Modal title="排序方式" className="local-sort-sheet" onClose={onClose} mobileSheet>
      <div className="local-sort-direction" role="group" aria-label="排序方向">
        <button type="button" aria-pressed={!descending} onClick={() => onDirectionChange(false)}>
          <ArrowUp size={15} aria-hidden="true" />
          升序
        </button>
        <button type="button" aria-pressed={descending} onClick={() => onDirectionChange(true)}>
          <ArrowDown size={15} aria-hidden="true" />
          降序
        </button>
      </div>
      <div className="local-sort-fields" role="group" aria-label="排序字段">
        {(Object.keys(localSortLabels) as LocalSort[]).map((option) => {
          const { icon: Icon, description } = fields[option]
          const label = localSortLabels[option]
          const selected = field === option
          const descriptionId = `${id}-${option}`
          return (
            <button
              key={option}
              type="button"
              className="local-sort-field"
              aria-label={label}
              aria-describedby={descriptionId}
              aria-pressed={selected}
              onClick={() => {
                onFieldChange(option)
                onClose()
              }}
            >
              <span className="local-sort-field-icon">
                <Icon size={17} aria-hidden="true" />
              </span>
              <span className="local-sort-field-text">
                <span>{label}</span>
                <small id={descriptionId}>{description}</small>
              </span>
              {selected && <Check className="local-sort-check" size={18} aria-hidden="true" />}
            </button>
          )
        })}
      </div>
    </Modal>
  )
}
