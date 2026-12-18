import { ChevronLeft, ChevronRight } from 'lucide-react'
import { IconButton } from './UI'
import './PlaylistPager.css'

export const playlistPageSize = 100

export function PlaylistPager({
  label,
  page,
  pages,
  onPage,
}: {
  label: string
  page: number
  pages: number
  onPage: (page: number) => void
}) {
  if (pages <= 1) return null
  return (
    <nav className="playlist-pager" aria-label={label}>
      <IconButton label="上一页" disabled={page === 0} onClick={() => onPage(page - 1)}>
        <ChevronLeft size={18} />
        <span aria-hidden="true">上一页</span>
      </IconButton>
      <select aria-label="跳转页码" value={page} onChange={(event) => onPage(Number(event.target.value))}>
        {Array.from({ length: pages }, (_, index) => (
          <option key={index} value={index}>
            第 {index + 1} / {pages} 页
          </option>
        ))}
      </select>
      <IconButton label="下一页" disabled={page === pages - 1} onClick={() => onPage(page + 1)}>
        <span aria-hidden="true">下一页</span>
        <ChevronRight size={18} />
      </IconButton>
    </nav>
  )
}
