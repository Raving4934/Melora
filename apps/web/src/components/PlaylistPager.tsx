import { useRef } from 'react'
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
  const picker = useRef<HTMLSelectElement>(null)
  if (pages <= 1) return null
  function step(button: HTMLButtonElement, next: number) {
    // 到达首末页后按钮会禁用，先把键盘焦点移交给页码。
    if ((next === 0 || next === pages - 1) && document.activeElement === button) {
      picker.current?.focus({ preventScroll: true })
    }
    onPage(next)
  }
  return (
    <nav className="playlist-pager" aria-label={label}>
      <IconButton
        label="上一页"
        disabled={page === 0}
        onClick={(event) => step(event.currentTarget, page - 1)}
      >
        <ChevronLeft size={18} />
        <span aria-hidden="true">上一页</span>
      </IconButton>
      <select
        ref={picker}
        aria-label="跳转页码"
        value={page}
        onChange={(event) => onPage(Number(event.target.value))}
      >
        {Array.from({ length: pages }, (_, index) => (
          <option key={index} value={index}>
            第 {index + 1} / {pages} 页
          </option>
        ))}
      </select>
      <IconButton
        label="下一页"
        disabled={page === pages - 1}
        onClick={(event) => step(event.currentTarget, page + 1)}
      >
        <span aria-hidden="true">下一页</span>
        <ChevronRight size={18} />
      </IconButton>
    </nav>
  )
}
