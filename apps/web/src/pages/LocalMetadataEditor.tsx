import { saveLyricPick } from '../lib/local-lyric-picks'
import { resetLocalMatches } from '../lib/local-playback'
import { useEffect, useLayoutEffect, useRef, useState, type FormEvent } from 'react'
import { useQuery } from '@tanstack/react-query'
import {
  ArrowLeft,
  Check,
  ChevronRight,
  ImagePlus,
  LoaderCircle,
  Music2,
  RefreshCw,
  Search,
  Undo2,
  X,
} from 'lucide-react'
import { Cover, Modal, SourceName } from '../components/UI'
import { api, idPath, invalidate, queryClient } from '../lib/api'
import { useSourceNames } from '../lib/source-names'
import { normalizeCoverURL } from '../lib/cover'
import { localCoverAccept, prepareLocalCover } from '../lib/local-cover'
import { currentDataSignal } from '../lib/data-identity'
import { errorMessage, formatTime } from '../lib/format'
import type { Lyrics, SearchResult, Track } from '../lib/types'
import { usePlayer } from '../stores/player'
import { notify } from '../stores/ui'
import type { LocalTrack } from './LocalMusicOrdering'
import { localMusicPath, type LocalMusic } from './useLocalMusic'
import './LocalMetadataEditor.css'

type FileTags = { track: LocalTrack; revision: string; lyrics: string; sidecar: boolean; writable: boolean }
const labels = { title: '歌曲名', artist: '歌手', album: '专辑', year: '年份', lyrics: '歌词', cover: '封面' }
type Draft = Record<keyof typeof labels, string>
const fields = Object.keys(labels) as (keyof Draft)[]
const rootFor = (id: string) => localMusicPath + '/' + idPath(id)
const initialTags = ({ track, lyrics }: FileTags): Draft => ({
  title: track.title,
  artist: track.artist || '',
  album: track.album || '',
  year: track.year ? String(track.year) : '',
  lyrics,
  cover: track.coverUrl || '',
})

function timestamp(time: number) {
  const ms = Math.round(time * 1000)
  const minutes = String(Math.floor(ms / 60000)).padStart(2, '0')
  const seconds = ((ms % 60000) / 1000).toFixed(3).padStart(6, '0')
  return minutes + ':' + seconds
}

function lrc(data: Lyrics) {
  if (!data.lines?.length) return data.plain || ''
  return data.lines
    .map(({ time, text, words }) => {
      const start = '[' + timestamp(time) + ']'
      // 保留所选版本已有的逐字时间。字词缺漏时保留完整原句。
      if (
        !words?.length ||
        words
          .map((w) => w.text)
          .join('')
          .trim() !== text.trim()
      )
        return start + text
      const last = words[words.length - 1]!
      return (
        start +
        words.map((w) => '<' + timestamp(w.time) + '>' + w.text).join('') +
        (last.end > last.time ? '<' + timestamp(last.end) + '>' : '')
      )
    })
    .join('\n')
}

async function publishTrack(track: LocalTrack, lyricsChanged: boolean) {
  const root = rootFor(track.id)
  await queryClient.cancelQueries({ queryKey: [localMusicPath], exact: true })
  queryClient.setQueryData<LocalMusic>(
    [localMusicPath],
    (current) =>
      current && { ...current, tracks: current.tracks.map((item) => (item.id === track.id ? track : item)) },
  )
  resetLocalMatches()
  queryClient.setQueryData([root], track)
  if (lyricsChanged && !saveLyricPick(track.id, null)) notify('未能清除本曲手选歌词版本', 'error')
  void invalidate(root + '/lyrics')
  void invalidate(root + '/match')
  void invalidate('/library/')
  const state = usePlayer.getState()
  if (state.track?.id === track.id || state.queue.some((item) => item.id === track.id)) {
    usePlayer.setState({
      track: state.track?.id === track.id ? track : state.track,
      queue: state.queue.map((item) => (item.id === track.id ? track : item)),
    })
  }
  void queryClient.invalidateQueries({ queryKey: [localMusicPath], exact: true })
}

export function LocalMetadataEditor({ track, onClose }: { track: LocalTrack; onClose: () => void }) {
  const path = rootFor(track.id) + '/metadata'
  const info = useQuery({
    queryKey: [path],
    gcTime: 0,
    staleTime: Infinity,
    retry: false,
    queryFn: ({ signal }) => api<FileTags>(path, { signal }),
  })
  const [saving, setSaving] = useState(false)
  const [searching, setSearching] = useState<SearchMode | null>(null)
  return (
    <Modal
      title={searching === 'cover' ? '搜索封面' : searching ? '搜索歌曲信息' : '编辑歌曲信息'}
      className="tag-editor"
      mobileSheet
      onClose={() => {
        if (!saving) onClose()
      }}
    >
      {info.data ? (
        <EditForm
          key={info.data.revision}
          file={info.data}
          saving={saving}
          setSaving={setSaving}
          searching={searching}
          setSearching={setSearching}
          onClose={onClose}
        />
      ) : (
        <div role="status" className="tag-message">
          {info.error ? errorMessage(info.error) : '正在读取文件标签…'}
        </div>
      )}
    </Modal>
  )
}

function EditForm({
  file,
  onClose,
  saving,
  setSaving,
  searching,
  setSearching,
}: {
  file: FileTags
  onClose: () => void
  saving: boolean
  setSaving: (v: boolean) => void
  searching: SearchMode | null
  setSearching: (v: SearchMode | null) => void
}) {
  const original = initialTags(file)
  const [draft, setDraft] = useState(original)
  const [confirm, setConfirm] = useState(false)
  const [error, setError] = useState('')
  const [reading, setReading] = useState(false)
  const picker = useRef<HTMLInputElement>(null)
  const pending = useRef<AbortController | null>(null)
  const [history, setHistory] = useState<Partial<Record<SearchMode, SearchState>>>({})
  const [coverError, setCoverError] = useState<{ url?: string; message: string }>()
  const [manualCover, setManualCover] = useState(false)
  useEffect(() => () => pending.current?.abort(), [])
  const diff = fields.filter((key) => draft[key] !== original[key])
  function update(key: keyof Draft, value: string) {
    setDraft((current) => ({ ...current, [key]: value }))
    setConfirm(false)
    setError('')
  }
  function changeCover(value: string, manual: boolean) {
    update('cover', value)
    setManualCover(manual)
    setCoverError(undefined)
  }
  async function readCover(input: File | string, manual: boolean) {
    pending.current?.abort()
    const task = new AbortController()
    pending.current = task
    setReading(true)
    setConfirm(false)
    try {
      const value = await prepareLocalCover(input, task.signal)
      if (task.signal.aborted) return false
      changeCover(value, manual)
      return true
    } catch (err) {
      if (!task.signal.aborted && searching !== 'cover') {
        setCoverError(
          typeof input === 'string'
            ? {
                url: input,
                message: draft.cover ? '封面读取失败，已保留当前封面。' : '未能读取封面，其他资料仍可保存。',
              }
            : { message: errorMessage(err) },
        )
      }
      return false
    } finally {
      if (!task.signal.aborted) setReading(false)
    }
  }
  function openSearch(mode: SearchMode) {
    setConfirm(false)
    setSearching(mode)
  }
  async function save(event: FormEvent) {
    event.preventDefault()
    if (!file.writable || !diff.length || saving || reading) return
    if (!draft.title.trim()) {
      setError('请填写歌曲名')
      return
    }
    if (draft.year && !/^[1-9]\d{3}$/.test(draft.year)) {
      setError('请填写四位年份或留空')
      return
    }
    if (!confirm) {
      setConfirm(true)
      setError('')
      return
    }
    const patch: Record<string, string | number> = { revision: file.revision }
    for (const field of diff) {
      const value = draft[field]
      if (field === 'cover') patch.cover = value.split(',')[1] || ''
      else if (field === 'year') patch.year = Number(value)
      else patch[field] = value
    }
    setSaving(true)
    const owner = currentDataSignal()
    try {
      const updated = await api<LocalTrack>(rootFor(file.track.id) + '/metadata', {
        method: 'PATCH',
        body: JSON.stringify(patch),
        timeoutMs: 125000,
        signal: owner,
      })
      if (owner.aborted) return
      await publishTrack(updated, diff.includes('lyrics'))
      notify('已写入歌曲文件', 'success')
      onClose()
    } catch (err) {
      if (!owner.aborted) {
        setError(errorMessage(err))
        setConfirm(false)
      }
    } finally {
      setSaving(false)
    }
  }
  if (searching)
    return (
      <TagSearch
        trackQuery={keyword(draft.title, draft.artist)}
        mode={searching}
        initial={
          history[searching] ?? { query: keyword(draft.title, draft.artist), kind: 'track', offset: 0 }
        }
        albumQuery={draft.album.trim() ? keyword(draft.album, draft.artist) : ''}
        back={(state) => {
          setHistory((h) => ({ ...h, [searching]: state }))
          setSearching(null)
        }}
        pickCover={(url) => readCover(url, true)}
        pickTrack={(item, lyrics, state) => {
          // 复用刚才那次歌曲检索的其它封面，不必重新输入或重选整首歌。
          setHistory({ info: state, cover: { ...state, offset: 0 } })
          setSearching(null)
          setCoverError(undefined)
          if (item.coverUrl && !manualCover) void readCover(item.coverUrl, false)
          setDraft((d) => ({
            ...d,
            title: item.title,
            artist: item.artist || d.artist,
            album: item.album || d.album,
            year: item.year ? String(item.year) : d.year,
            lyrics: lyrics || d.lyrics,
          }))
          setConfirm(false)
          setError('')
        }}
      />
    )
  return (
    <form
      onSubmit={save}
      onKeyDown={(e) => {
        if (confirm && e.key === 'Enter' && e.target instanceof HTMLInputElement) e.preventDefault()
      }}
    >
      <div className="tag-toolbar">
        <span title={file.track.fileName}>
          <Music2 size={16} />
          <span>{file.track.fileName}</span>
        </span>
        <button
          type="button"
          disabled={saving || reading || !file.writable}
          onClick={() => openSearch('info')}
        >
          <Search size={16} />
          联网搜索
        </button>
      </div>
      <fieldset disabled={saving || !file.writable}>
        <div className="tag-grid">
          <div className="tag-art">
            <button
              type="button"
              aria-label="选择封面"
              title="从设备上传封面"
              onClick={() => picker.current?.click()}
              disabled={reading}
            >
              <Cover src={draft.cover} loading="eager" />
              <span>
                {reading ? <LoaderCircle size={16} className="spin" /> : <ImagePlus size={16} />}
                {reading ? '读取中…' : '本地上传'}
              </span>
            </button>
            <input
              ref={picker}
              type="file"
              accept={localCoverAccept}
              hidden
              onChange={(e) => {
                const file = e.target.files?.[0]
                if (file) void readCover(file, true)
                e.target.value = ''
              }}
            />
            {draft.cover && (
              <button
                type="button"
                aria-label="移除封面"
                className="tag-remove"
                disabled={reading}
                onClick={() => changeCover('', true)}
              >
                <X size={15} />
              </button>
            )}
            <div className="tag-art-actions">
              <button type="button" disabled={reading} onClick={() => openSearch('cover')}>
                <Search size={15} />
                搜索封面
              </button>
              {draft.cover !== original.cover && (
                <button
                  type="button"
                  aria-label="恢复原封面"
                  title="恢复原封面"
                  disabled={reading}
                  onClick={() => changeCover(original.cover, false)}
                >
                  <Undo2 size={16} />
                </button>
              )}
            </div>
          </div>
          <div className="tag-fields">
            {(['title', 'artist', 'album', 'year'] as const).map((key) => (
              <label key={key} data-field={key}>
                {labels[key]}
                <input
                  value={draft[key]}
                  autoComplete="off"
                  maxLength={key === 'year' ? 4 : 512}
                  inputMode={key === 'year' ? 'numeric' : undefined}
                  placeholder={key === 'year' ? 'YYYY' : '填写' + labels[key]}
                  onChange={(e) => update(key, e.target.value)}
                />
              </label>
            ))}
          </div>
        </div>
        {coverError && (
          <div className="tag-cover-warning" role="status">
            <span>{reading ? '正在读取封面…' : coverError.message}</span>
            {coverError.url && (
              <button type="button" disabled={reading} onClick={() => void readCover(coverError.url!, false)}>
                重试
              </button>
            )}
            <button type="button" disabled={reading} onClick={() => openSearch('cover')}>
              换一张
            </button>
          </div>
        )}
        <label className="tag-lyrics">
          歌词
          <textarea
            aria-label="歌词"
            value={draft.lyrics}
            spellCheck={false}
            placeholder="粘贴 LRC 或纯文本歌词"
            onChange={(e) => update('lyrics', e.target.value)}
          />
        </label>
        {file.sidecar && <small>同目录的 LRC 文件仍优先播放，这里只修改歌曲里的歌词。</small>}
      </fieldset>
      <div className="tag-footer">
        <div role="status" data-warning={!!error || !file.writable}>
          {error ||
            (!file.writable
              ? '目录或歌曲只读，请先授予读写权限。'
              : confirm
                ? '将永久修改原文件中的' + diff.map((k) => labels[k]).join('、') + '。'
                : '仅写入已修改的标签，不重命名文件。')}
        </div>
        <div className="tag-actions">
          <button type="button" disabled={saving} onClick={() => (confirm ? setConfirm(false) : onClose())}>
            {confirm ? '返回编辑' : '取消'}
          </button>
          <button
            type="submit"
            onClick={(event) => {
              if (confirm && event.detail > 1) event.preventDefault()
            }}
            disabled={saving || reading || !diff.length || !file.writable}
          >
            {saving ? <LoaderCircle size={16} className="spin" /> : confirm ? <Check size={16} /> : null}
            {confirm ? '确认写入' : '写入歌曲'}
          </button>
        </div>
      </div>
    </form>
  )
}

type SearchState = { query: string; kind: 'track' | 'album'; offset: number; alternate?: string }
type SearchMode = 'info' | 'cover'

function keyword(title: string, artist: string) {
  return [title, artist].filter(Boolean).join(' ').replace(' - ', ' ').trim().slice(0, 200)
}

type Candidate = Pick<Track, 'id' | 'title' | 'coverUrl' | 'artist'> & { providerId?: string }
function coverCandidates(items: Candidate[], query: string) {
  const unique = new Map<string, Candidate>()
  for (const item of items) {
    const url = normalizeCoverURL(item.coverUrl).trim()
    if (!/^(?:https?:)?\/\//i.test(url)) continue
    const key = url.replace(/^(?:https?:)?\/\//i, '').split('#')[0]!
    if (!unique.has(key)) unique.set(key, item)
  }
  const q = query.toLocaleLowerCase()
  const score = (item: Candidate) =>
    Number(!!item.title && q.includes(item.title.toLocaleLowerCase())) +
    Number(!!item.artist && q.includes(item.artist.toLocaleLowerCase()))
  return [...unique.values()].sort((a, b) => score(b) - score(a))
}

function TagSearch({
  mode,
  initial,
  trackQuery,
  albumQuery,
  back,
  pickCover,
  pickTrack,
}: {
  mode: SearchMode
  initial: SearchState
  trackQuery: string
  albumQuery: string
  back: (state: SearchState) => void
  pickCover: (url: string) => Promise<boolean>
  pickTrack: (track: Track, lyrics: string, state: SearchState) => void
}) {
  const gallery = mode === 'cover'
  const sourceName = useSourceNames()
  const [term, setTerm] = useState(initial.query)
  const [search, setSearch] = useState(initial)
  const { kind, query } = search
  const [busy, setBusy] = useState('')
  const [failed, setFailed] = useState('')
  const list = useRef<HTMLDivElement>(null)
  const path = '/search?q=' + encodeURIComponent(query) + '&type=' + kind + '&source=all&page=1'
  // 歌曲和封面使用相同的检索结果，返回换图时直接恢复原列表。
  const results = useQuery({
    queryKey: [path],
    enabled: !!query,
    staleTime: Infinity,
    queryFn: ({ signal }) => api<SearchResult>(path, { signal }),
  })
  const matches = results.data?.tracks || []
  const candidates = gallery
    ? coverCandidates(kind === 'album' ? results.data?.albums || [] : matches, query)
    : []
  const hasResults = (gallery ? candidates : matches).length > 0
  useLayoutEffect(() => {
    if (list.current) list.current.scrollTop = search.offset
  }, [search, hasResults])
  function snapshot() {
    return { ...search, offset: list.current?.scrollTop ?? 0 }
  }
  function switchKind(next: SearchState['kind']) {
    if (kind === next || busy) return
    const fallback = next === 'album' ? albumQuery : trackQuery
    run(next, term !== query && term.trim() ? term : search.alternate || fallback || query)
  }
  function run(kind: SearchState['kind'], term: string) {
    const text = term.trim()
    if (busy || !text) return
    setFailed('')
    setTerm(text)
    if (text === query && kind === search.kind) void results.refetch()
    else
      setSearch({ kind, query: text, offset: 0, alternate: kind === search.kind ? search.alternate : query })
  }
  async function pick(track: Track) {
    setBusy(track.id)
    const url = '/tracks/' + idPath(track.id) + '/lyrics'
    const lyrics = await queryClient
      .fetchQuery({ queryKey: [url], retry: false, queryFn: ({ signal }) => api<Lyrics>(url, { signal }) })
      .then(lrc)
      .catch(() => '')
    if (list.current) pickTrack(track, lyrics, snapshot())
  }
  async function chooseCover(item: Candidate) {
    setBusy(item.id)
    setFailed('')
    const ok = await pickCover(item.coverUrl)
    if (!list.current) return
    if (ok) back(snapshot())
    else {
      setBusy('')
      setFailed(item.id)
    }
  }
  function caption(item: Candidate) {
    const source = item.providerId || item.id.split(':')[0]!
    return [item.artist, sourceName(source)].filter(Boolean).join(' · ')
  }
  const placeholder = kind === 'album' ? '搜索专辑名或歌手' : '搜索歌名或歌手'
  return (
    <div className="tag-search">
      <form
        role="search"
        onSubmit={(e) => {
          e.preventDefault()
          run(kind, term)
        }}
      >
        <button type="button" aria-label="返回编辑" onClick={() => back(snapshot())} disabled={!!busy}>
          <ArrowLeft size={18} />
        </button>
        <input
          type="search"
          value={term}
          maxLength={200}
          aria-label={placeholder}
          placeholder={placeholder}
          onChange={(e) => setTerm(e.target.value)}
        />
        <button type="submit" aria-label="搜索" disabled={!term.trim() || !!busy}>
          <Search size={18} />
        </button>
      </form>
      {gallery && (
        <div className="tag-cover-tabs" role="group" aria-label="封面来源">
          <button
            type="button"
            aria-pressed={kind === 'track'}
            disabled={!!busy}
            onClick={() => switchKind('track')}
          >
            歌曲
          </button>
          <button
            type="button"
            aria-pressed={kind === 'album'}
            disabled={!!busy}
            onClick={() => switchKind('album')}
          >
            专辑
          </button>
        </div>
      )}
      <p role="status" data-warning={!!failed}>
        {busy
          ? gallery
            ? '正在读取封面…'
            : '正在读取歌词…'
          : failed
            ? '这张封面暂时无法使用，点图重试或选另一张。'
            : results.isFetching
              ? '正在查找…'
              : hasResults
                ? gallery
                  ? '只替换封面，保留其他歌曲信息。'
                  : '选择一个版本填入草稿，确认前不会写入文件。'
                : results.error?.message || (gallery ? '没有找到封面，试试其他关键词。' : '没有找到相关歌曲')}
      </p>
      <div className={gallery ? 'tag-results tag-cover-grid' : 'tag-results'} ref={list}>
        {gallery
          ? candidates.map((item) => (
              <button
                type="button"
                key={item.id}
                disabled={!!busy}
                onClick={() => void chooseCover(item)}
                aria-label={
                  (failed === item.id ? '重试封面 ' : '使用封面 ') + item.title + ' ' + caption(item)
                }
              >
                <Cover src={item.coverUrl} />
                <span>
                  <strong>{item.title}</strong>
                  <small title={caption(item)}>{caption(item)}</small>
                </span>
                {(busy === item.id || failed === item.id) && (
                  <span className="tag-cover-overlay" aria-hidden>
                    {busy === item.id ? (
                      <LoaderCircle size={22} className="spin" />
                    ) : (
                      <>
                        <RefreshCw size={16} />
                        重试
                      </>
                    )}
                  </span>
                )}
              </button>
            ))
          : matches.map((item) => (
              <button type="button" key={item.id} disabled={!!busy} onClick={() => void pick(item)}>
                <Cover src={item.coverUrl} />
                <span>
                  <strong>{item.title}</strong>
                  <small>
                    <SourceName id={item.providerId} /> · {item.artist}
                    {item.album && ' · ' + item.album}
                  </small>
                </span>
                <time>{item.duration > 0 && formatTime(item.duration)}</time>
                {busy === item.id ? <LoaderCircle size={17} className="spin" /> : <ChevronRight size={16} />}
              </button>
            ))}
      </div>
    </div>
  )
}
