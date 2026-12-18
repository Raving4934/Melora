import { DrawerMenu } from './DrawerMenu'
import { useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { ChevronDown } from 'lucide-react'
import { ChromeBackdrop } from './ChromeBackdrop'
import { useSourceNames } from '../lib/source-names'
import './CatalogHeader.css'

const platformColors: Record<string, string> = {
  kw: '#d97706',
  kg: '#2085df',
  tx: '#059669',
  wy: '#dc2626',
  mg: '#db2777',
}

function catalogName(name: string) {
  if (!name.endsWith('音乐') || name.length <= 2) return name
  return (
    <span>
      {name.slice(0, -2)}
      <span className="catalog-name-suffix" data-compact={name === '网易云音乐' || undefined}>
        音乐
      </span>
    </span>
  )
}

export function CatalogHeader({
  title,
  actions,
  scope,
  platforms,
  source,
  onSelect,
}: {
  title: ReactNode
  actions?: ReactNode
  scope: '榜单' | '歌单'
  platforms: { id: string; name: string; isDemo?: boolean }[]
  source: string
  onSelect: (id: string) => void
}) {
  const [picking, setPicking] = useState(false)
  const header = useRef<HTMLElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const displayName = useSourceNames()
  const selected = platforms.find((p) => p.id === source)
  const name = selected && displayName(selected.id, selected.name, selected.isDemo)
  const wasPicking = useRef(false)
  useLayoutEffect(() => {
    if (picking)
      header.current
        ?.querySelector<HTMLButtonElement>('[aria-pressed="true"]')
        ?.focus({ preventScroll: true })
    else if (wasPicking.current) trigger.current?.focus({ preventScroll: true })
    wasPicking.current = picking
  }, [picking])
  return (
    <header
      className="catalog-header chrome-strip"
      ref={header}
      onKeyDown={(e) => {
        if (e.key === 'Escape') setPicking(false)
      }}
      onBlur={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget)) {
          wasPicking.current = false
          setPicking(false)
        }
      }}
    >
      {(!picking || scope === '歌单') && <DrawerMenu />}
      <h2>{title}</h2>
      {!picking && actions}
      {picking ? (
        <div className="catalog-platforms" role="group" aria-label={'选择' + scope + '平台'}>
          {platforms.map((p) => {
            const label = displayName(p.id, p.name, p.isDemo)
            return (
              <button
                type="button"
                key={p.id}
                aria-label={label}
                aria-pressed={p.id === source}
                style={{ color: p.id === source ? platformColors[p.id] : undefined }}
                onClick={() => {
                  onSelect(p.id)
                  setPicking(false)
                }}
              >
                {catalogName(label)}
              </button>
            )
          })}
        </div>
      ) : (
        <button
          ref={trigger}
          type="button"
          className="catalog-trigger"
          aria-label={name ? '切换平台，当前' + name : '切换平台'}
          disabled={!platforms.length}
          onClick={() => setPicking(true)}
        >
          <i style={{ background: platformColors[source] }} />
          {catalogName(name || '平台')}
          <ChevronDown size={15} aria-hidden="true" />
        </button>
      )}
      <ChromeBackdrop />
    </header>
  )
}
