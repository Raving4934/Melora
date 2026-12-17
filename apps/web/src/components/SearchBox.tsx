import { useEffect, useLayoutEffect, useRef, useState, type FormEvent } from 'react'
import { useLocation, useNavigate, useNavigationType } from 'react-router'
import { Check, ChevronDown, History, Search, Trash2, X } from 'lucide-react'
import { useQuery } from '@tanstack/react-query'
import { queryClient, useAPI } from '../lib/api'
import type { Provider } from '../lib/types'
import { useSourceNames } from '../lib/source-names'
import { aggregateSourceLabel } from './UI'

const tones: Record<string, string> = {
  all: '#3567e8',
  wy: '#e44746',
  tx: '#10ad78',
  kg: '#3299ed',
  kw: '#eca71a',
  mg: '#e05296',
}
const prompts: Record<string, string> = {
  track: '搜索单曲、歌手、专辑…',
  artist: '搜索歌手…',
  album: '搜索专辑…',
  playlist: '搜索精选歌单、专辑…',
  book: '搜索有声书、小说、评书…',
}

// 搜索记录仅在当前页面会话的缓存中保留。退出账号、切换数据身份会同步清除。
const historyKey = (type: string) => ['search-history', type === 'book' ? 'book' : 'music'] as const

export function recordSearch(keyword: string, type: string) {
  queryClient.setQueryData<string[]>(historyKey(type), (old = []) =>
    [keyword, ...old.filter((word) => word !== keyword)].slice(0, 10),
  )
}

export function SearchHistory({ type, onSearch }: { type: string; onSearch: (term: string) => void }) {
  const key = historyKey(type)
  const { data: history } = useQuery<string[]>({
    queryKey: key,
    queryFn: () => [],
    enabled: false,
    initialData: [],
  })
  if (!history.length) return null
  return (
    <section className="search-memory" aria-label="搜索历史">
      <div>
        <h2>
          <History size={15} />
          搜索历史
        </h2>
        <button type="button" aria-label="清空搜索历史" onClick={() => queryClient.setQueryData(key, [])}>
          <Trash2 size={13} aria-hidden="true" />
          清空
        </button>
      </div>
      <ul>
        {history.map((word) => (
          <li key={word}>
            <button type="button" onClick={() => onSearch(word)}>
              {word}
            </button>
          </li>
        ))}
      </ul>
    </section>
  )
}

function PlatformPicker({ source, onChange }: { source: string; onChange: (id: string) => void }) {
  const { data, error, refetch } = useAPI<Provider[]>('/providers')
  const displayName = useSourceNames()
  const [open, setOpen] = useState(false)
  const box = useRef<HTMLDivElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const options = [
    { id: 'all', name: aggregateSourceLabel },
    ...(data || [])
      .filter((p) => p.enabled)
      .map((p) => ({ id: p.id, name: displayName(p.id, p.name, p.isDemo) })),
  ]
  const active = options.find((option) => option.id === source)?.name || displayName(source)
  useEffect(() => {
    if (!open) return
    const outside = (event: PointerEvent) => {
      if (!box.current?.contains(event.target as Node)) setOpen(false)
    }
    document.addEventListener('pointerdown', outside)
    return () => document.removeEventListener('pointerdown', outside)
  }, [open])
  return (
    <div
      className="platform-chooser"
      ref={box}
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget)) setOpen(false)
      }}
      onKeyDown={(event) => {
        if (event.key === 'Escape' && open) {
          event.preventDefault()
          setOpen(false)
          trigger.current?.focus()
        }
      }}
    >
      <button
        type="button"
        className="platform-trigger"
        ref={trigger}
        aria-label={'选择平台，当前' + active}
        aria-expanded={open}
        onClick={() => setOpen(!open)}
      >
        <i style={{ background: tones[source] || tones.all }} />
        <span>{active}</span>
        <ChevronDown size={16} />
      </button>
      {open && (
        <div className="platform-options" role="group" aria-label="音乐平台筛选">
          {options.map(({ id, name }) => (
            <button
              type="button"
              key={id}
              aria-pressed={source === id}
              onClick={() => {
                setOpen(false)
                trigger.current?.focus()
                onChange(id)
              }}
            >
              <i style={{ background: tones[id] || tones.all }} />
              {name}
              {source === id && <Check size={15} />}
            </button>
          ))}
          {error && (
            <button type="button" onClick={() => void refetch()}>
              重试加载
            </button>
          )}
        </div>
      )}
    </div>
  )
}

export function SearchBox({
  source,
  onPlatform,
  onRepeat,
}: {
  source?: string
  onPlatform: (id: string) => void
  onRepeat: () => void
}) {
  const location = useLocation()
  const params = new URLSearchParams(location.search)
  const nav = useNavigate()
  const kind = params.get('type') || 'track'
  const term = params.get('q') || ''
  const [draft, setDraft] = useState(term)
  const input = useRef<HTMLInputElement>(null)
  useEffect(() => {
    if (location.state?.focusSearch) input.current?.focus()
  }, [location.state])
  const ownSubmit = useNavigationType() === 'PUSH' && location.state?.submittedSearch === true
  const previousTerm = useRef(term)
  useLayoutEffect(() => {
    // 较早的路由提交完成时，保留输入框里已经开始输入的下一次搜索。
    if (term !== previousTerm.current && !ownSubmit) setDraft(term)
    previousTerm.current = term
  }, [term, ownSubmit])
  const search = (keyword: string) => {
    setDraft(keyword)
    if (keyword) recordSearch(keyword, kind)
    if (term === keyword && !params.has('page')) {
      if (keyword) onRepeat()
      return
    }
    if (keyword) params.set('q', keyword)
    else params.delete('q')
    params.delete('page')
    nav({ pathname: '/search', search: params.toString() }, { state: { submittedSearch: true } })
  }
  const submit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const value = input.current?.value.trim()
    if (value) search(value)
  }
  return (
    <form role="search" aria-label="全局搜索" className="search-pill" onSubmit={submit}>
      {kind !== 'book' && (
        <PlatformPicker source={source || params.get('source') || 'all'} onChange={onPlatform} />
      )}
      <input
        aria-label="搜索关键词"
        ref={input}
        id="search-query"
        name="q"
        enterKeyHint="search"
        maxLength={200}
        placeholder={prompts[kind] || prompts.track}
        value={draft}
        onChange={(event) => setDraft(event.currentTarget.value)}
        autoComplete="off"
        autoCapitalize="none"
        spellCheck={false}
      />
      <button
        type="button"
        className="erase-query"
        aria-label="清除关键词"
        data-tooltip="清除关键词"
        disabled={!draft && !term}
        onClick={() => {
          search('')
          input.current?.focus()
        }}
      >
        <X size={16} />
      </button>
      <button
        type="submit"
        className="send-query"
        aria-label="开始搜索"
        data-tooltip="开始搜索"
        disabled={!draft.trim()}
      >
        <Search size={17} />
      </button>
    </form>
  )
}
