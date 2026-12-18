import { useLayoutEffect, useRef, useState, type CSSProperties } from 'react'
import type { LocalTrack } from './LocalMusicOrdering'

// 行高由实际字号、封面开关决定，列数还取决于侧栏宽度。
const overscan = 8
type RowLayout = { columns: number; step: number; gap: number; top: number; visible: number }
const initialLayout: RowLayout = { columns: 1, step: 0, gap: 0, top: 0, visible: 48 }

type Options = {
  queue: LocalTrack[]
  sections: Map<string, number>
  activeSearch: string | null
  desktop: boolean
  showCovers: boolean
}

export function useLocalMusicWindow({ queue, sections, activeSearch, desktop, showCovers }: Options) {
  const searching = activeSearch !== null
  const hasIndex = !searching && sections.size > 0
  const currentQueue = useRef(queue)
  const [currentSection, setCurrentSection] = useState('')
  const list = useRef<HTMLUListElement>(null)
  const savedOffset = useRef(0)
  const scrollAnchor = useRef<{ id: string; offset: number } | null>(null)

  function rememberScroll() {
    savedOffset.current = list.current?.scrollTop ?? 0
  }
  function scrollToTop() {
    savedOffset.current = 0
    scrollAnchor.current = null
    if (list.current) list.current.scrollTop = 0
  }

  const revealAnimation = useRef<Animation | null>(null)
  function reveal(target: Element) {
    if (!desktop || !target.animate) return
    revealAnimation.current?.cancel()
    revealAnimation.current = target.animate(
      [{ backgroundColor: 'var(--blue-soft)' }, { backgroundColor: 'var(--blue-soft)', offset: 0.55 }, {}],
      {
        duration: 1050,
        easing: window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ? 'step-end' : 'ease',
      },
    )
  }

  const [layout, setLayout] = useState(initialLayout)
  const [firstRow, setFirstRow] = useState(0)
  const windowOffset = useRef(0)
  const { columns, step, gap, top, visible } = layout
  const rowCount = Math.ceil(queue.length / columns)
  const windowRows = visible + 2 * overscan
  const startRow = Math.min(firstRow, Math.max(0, rowCount - windowRows))
  const start = startRow * columns
  const end = Math.min(queue.length, start + windowRows * columns)
  const trailingRows = rowCount - Math.ceil(end / columns)
  const listStyle = {
    '--local-before': Math.max(0, startRow * step - gap) + 'px',
    '--local-after': Math.max(0, trailingRows * step - gap) + 'px',
  } as CSSProperties

  function offsetFor(index: number) {
    if (step) return top + Math.floor(index / columns) * step
    return (list.current?.children[index] as HTMLElement | undefined)?.offsetTop ?? 0
  }

  function jump(index: number, center = false) {
    const container = list.current
    if (!container) return
    const offset = offsetFor(index)
    const visibleHeight = container.clientHeight + container.offsetTop
    container.scrollTop = center ? offset - (visibleHeight - step + gap) / 2 : offset
    updateSection()
    if (desktop)
      requestAnimationFrame(() => {
        const target = list.current?.querySelector('[aria-posinset="' + (index + 1) + '"]')
        if (target) reveal(target)
      })
  }

  function jumpTo(label: string) {
    const index = sections.get(label)
    if (index === undefined) return
    jump(index)
    setCurrentSection(label)
  }

  function updateSection() {
    const container = list.current
    if (!container) return
    const offset = container.scrollTop
    windowOffset.current = offset
    const row = step ? Math.max(0, Math.floor((offset - top) / step)) : 0
    // 分段移动窗口，滚动一个像素不触发整张表重新渲染。
    const chunk = Math.floor(row / overscan)
    setFirstRow(Math.max(0, chunk - 1) * overscan)
    if (offset <= 0) {
      scrollAnchor.current = null
      setCurrentSection(sections.keys().next().value ?? '')
      return
    }
    let first = row * columns
    if (!step) {
      while (first + 1 < container.children.length && offsetFor(first + 1) <= offset) first++
    }
    scrollAnchor.current =
      offset > 0 && queue[first] ? { id: queue[first].id, offset: offset - offsetFor(first) } : null
    if (!hasIndex) return
    let active = sections.keys().next().value ?? ''
    for (const [label, index] of sections) {
      if (offsetFor(index) > offset + 1) break
      active = label
    }
    setCurrentSection(active)
  }

  useLayoutEffect(() => {
    // 回收仍有焦点的行时，浏览器可能在补齐占位前收缩滚动范围。
    if (list.current && currentQueue.current === queue) list.current.scrollTop = windowOffset.current
  }, [start])
  useLayoutEffect(() => {
    const container = list.current
    const row = container?.firstElementChild as HTMLElement | null
    if (!container || !row) return
    function measure() {
      if (!container) return
      const first = container.firstElementChild as HTMLElement | null
      if (!first) return
      const height = first.getBoundingClientRect().height
      if (!height) return
      const css = getComputedStyle(container)
      const columns = css.display === 'grid' ? css.gridTemplateColumns.split(' ').length : 1
      const gap = parseFloat(css.rowGap) || 0
      const next = {
        columns,
        gap,
        step: height + gap,
        // 列表顶部延伸到模糊栏下，跳转和分组仍以栏底为可见原点。
        top: (parseFloat(css.paddingTop) || 0) + container.offsetTop,
        visible: Math.ceil((container.clientHeight + container.offsetTop) / (height + gap)) + 1,
      }
      setLayout((old) =>
        old.columns === columns &&
        old.gap === gap &&
        old.step === next.step &&
        old.top === next.top &&
        old.visible === next.visible
          ? old
          : next,
      )
    }
    measure()
    if (typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(measure)
    observer.observe(container)
    observer.observe(row)
    return () => observer.disconnect()
  }, [desktop, showCovers, queue, start])
  useLayoutEffect(() => {
    scrollAnchor.current = null
    if (list.current) list.current.scrollTop = searching ? 0 : savedOffset.current
  }, [activeSearch, searching])
  useLayoutEffect(() => {
    currentQueue.current = queue
    const anchor = scrollAnchor.current
    const container = list.current
    if (container && anchor) {
      const index = queue.findIndex((track) => track.id === anchor.id)
      if (index >= 0) container.scrollTop = offsetFor(index) + anchor.offset
    }
    updateSection()
  }, [queue, sections, layout])

  return {
    start,
    end,
    currentSection,
    jump,
    jumpTo,
    rememberScroll,
    scrollToTop,
    listProps: {
      ref: list,
      onScroll: updateSection,
      style: listStyle,
      'data-indexed': hasIndex,
      'data-before': start > 0,
      'data-after': end < queue.length,
    },
  }
}
