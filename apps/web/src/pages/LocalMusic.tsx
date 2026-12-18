import { Link } from 'react-router'
import { memo, useCallback, useLayoutEffect, useMemo, useRef, useState } from 'react'
import {
  ArrowDownAZ,
  ArrowUpAZ,
  Check,
  Download,
  EllipsisVertical,
  Ellipsis,
  ChevronDown,
  FolderOpen,
  Heart,
  Inbox,
  ListChecks,
  ListEnd,
  ListPlus,
  ListMusic,
  LoaderCircle,
  LocateFixed,
  Music2,
  Pencil,
  Play,
  RefreshCw,
  Search,
  Shuffle,
  Trash2,
  X,
} from 'lucide-react'
import { FavoriteButton, TrackTitle, useTrackPlayback } from '../components/TrackList'
import { QualityBadge } from '../components/QualityBadge'
import { catalogQualityBadge } from '../lib/quality-badge'
import { measuredPlaybackAudio } from '../lib/play-quality'
import { LocalMetadataEditor } from './LocalMetadataEditor'
import { LocalSongIndex } from './LocalSongIndex'
import { LocalSortSheet } from './LocalSortSheet'
import { DrawerMenu } from '../components/DrawerMenu'
import { ChromeBackdrop } from '../components/ChromeBackdrop'
import { Cover, EmptyState, IconButton, Modal, QueryState } from '../components/UI'
import { queryClient, send } from '../lib/api'
import { currentDataSignal } from '../lib/data-identity'
import { errorMessage, formatBytes, formatTime } from '../lib/format'
import { saveFavorites } from '../lib/favorites'
import { FnosFileDetailsButton } from '../lib/fnos-file'
import { downloadLocalMusic, localMusicBatchLimit as batchLimit } from '../lib/local-music'
import { usePreference } from '../lib/preferences'
import { player, usePlayer } from '../stores/player'
import { notify, useUI } from '../stores/ui'
import type { Track } from '../lib/types'
import { localSortLabels, orderLocalTracks, type LocalSort, type LocalTrack } from './LocalMusicOrdering'
import { localMusicPath as path, useLocalMusic } from './useLocalMusic'
import { useLocalMusicWindow } from './useLocalMusicWindow'
import './LocalMusic.css'

type DeletionResult = { deleted: string[]; failed: string[] }
const emptyTracks: LocalTrack[] = []
const searchKey = (value: string) => value.normalize('NFKC').toLocaleLowerCase()
const shortDate = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium' })

const orderKey = 'melora:local-order:v1'
const compactLayout = '(width < 800px)'

function initialOrder(): { field: LocalSort; descending: boolean } {
  try {
    const saved = JSON.parse(localStorage.getItem(orderKey) || 'null')
    if (typeof saved?.field === 'string' && Object.hasOwn(localSortLabels, saved.field))
      return { field: saved.field, descending: saved.descending === true }
  } catch {
    // 禁用站点存储时仍可在当前页面排序。
  }
  return { field: 'fileName', descending: false }
}

export function LocalMusicPage() {
  const library = useLocalMusic()
  const showCovers = usePreference('showCovers')
  const tracks = library.data?.tracks ?? emptyTracks
  const [desktop, setDesktop] = useState(() => window.matchMedia?.(compactLayout).matches === false)
  const [search, setSearch] = useState<string | null>(null)
  const [order, setOrder] = useState(initialOrder)
  const [sorting, setSorting] = useState(false)
  const openSearch = useRef<HTMLButtonElement>(null)
  const activeSearch = desktop && !search?.trim() ? null : search
  const searching = activeSearch !== null
  const [selected, setSelected] = useState<Set<string> | null>(null)
  const [menu, setMenu] = useState<LocalTrack | null>(null)
  const [editing, setEditing] = useState<LocalTrack | null>(null)
  const [pendingDelete, setPendingDelete] = useState<LocalTrack[]>([])
  const [savingFavorites, setSavingFavorites] = useState(false)
  const [busy, setBusy] = useState<'refresh' | 'download' | 'delete' | null>(null)
  const searchBox = useRef<HTMLInputElement>(null)
  const cancelDelete = useRef<HTMLButtonElement>(null)

  const ordered = useMemo(() => orderLocalTracks(tracks, order.field, order.descending), [tracks, order])
  const queue = useMemo(() => {
    if (activeSearch === null) return ordered.queue
    const terms = searchKey(activeSearch).trim().split(/\s+/).filter(Boolean)
    if (!terms.length) return emptyTracks
    return ordered.queue.filter((track) => {
      const text = searchKey([track.title, track.artist, track.album, track.fileName, track.folder].join(' '))
      return terms.every((term) => text.includes(term))
    })
  }, [ordered, activeSearch])
  const sections = ordered.sections
  const selecting = selected !== null
  const selectedTracks = useMemo(
    () => (selected ? queue.filter((track) => selected.has(track.id)) : emptyTracks),
    [queue, selected],
  )
  const overBatchLimit = selectedTracks.length > batchLimit
  const allSelected = queue.length > 0 && selectedTracks.length === queue.length
  const { start, end, listProps, currentSection, jumpTo, jump, rememberScroll, scrollToTop } =
    useLocalMusicWindow({
      queue,
      sections,
      activeSearch,
      desktop,
      showCovers,
    })
  const refreshDisabled = busy !== null || library.isFetching
  const scanning = library.scanning || busy === 'refresh'
  const loading =
    library.isPending || (!scanning && !tracks.length && library.isFetching && !!library.data?.pending)
  const scanText = busy === 'refresh' ? '正在刷新本地歌曲' : '正在扫描本地歌曲'

  useLayoutEffect(() => {
    const media = window.matchMedia?.(compactLayout)
    if (!media) return
    const update = () => setDesktop(!media.matches)
    media.addEventListener?.('change', update)
    return () => media.removeEventListener?.('change', update)
  }, [])

  function changeOrder(next: typeof order) {
    setOrder(next)
    scrollToTop()
    try {
      localStorage.setItem(orderKey, JSON.stringify(next))
    } catch {
      /* 本次排序仍然生效。 */
    }
  }

  useLayoutEffect(() => {
    if (searching && !desktop) searchBox.current?.focus({ preventScroll: true })
  }, [desktop, searching])
  function leaveSearch() {
    setSelected(null)
    setSearch(null)
    if (desktop) searchBox.current?.focus({ preventScroll: true })
    else requestAnimationFrame(() => openSearch.current?.focus({ preventScroll: true }))
  }
  function changeSearch(value: string) {
    if (desktop && !searching && value.trim()) rememberScroll()
    setSearch(value || (desktop ? null : ''))
    setSelected(null)
  }
  function locate() {
    const playing = usePlayer.getState().track
    const index = queue.findIndex(
      (item) =>
        item.id === playing?.id ||
        (playing?.providerId !== 'local' &&
          !!playing?.artist &&
          item.title === playing.title &&
          item.artist === playing.artist),
    )
    if (index < 0) {
      notify('当前没有正在播放的本地歌曲', 'info')
      return
    }
    jump(index, true)
  }

  function shuffle() {
    const shuffled = [...queue]
    for (let i = shuffled.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1))
      ;[shuffled[i], shuffled[j]] = [shuffled[j]!, shuffled[i]!]
    }
    if (shuffled.length) void player.play(shuffled[0]!, shuffled)
  }
  async function refresh() {
    if (refreshDisabled) return
    const owner = currentDataSignal()
    setBusy('refresh')
    try {
      const refreshed = await library.refresh()
      owner.throwIfAborted()
      setSelected(
        (previous) =>
          previous && new Set(refreshed.filter((track) => previous.has(track.id)).map((track) => track.id)),
      )
    } catch (error) {
      if (!owner.aborted) notify(errorMessage(error), 'error')
    } finally {
      setBusy(null)
    }
  }

  const select = useCallback((id: string) => {
    setSelected((previous) => {
      const next = new Set(previous)
      if (next.has(id)) next.delete(id)
      else next.add(id)
      return next
    })
  }, [])
  const activate = useCallback(
    (track: LocalTrack) => {
      if (selecting) select(track.id)
      else void player.play(track, queue)
    },
    [select, selecting, queue],
  )

  // 选中、播放和排序使用完整队列，只有可见区域创建行组件。
  const rows = useMemo(
    () =>
      queue
        .slice(start, end)
        .map((track, index) => (
          <LocalTrackRow
            position={start + index + 1}
            total={queue.length}
            key={track.id}
            track={track}
            selected={selected ? selected.has(track.id) : undefined}
            desktop={desktop}
            showCover={showCovers}
            onPlay={activate}
            onMenu={setMenu}
            onEdit={setEditing}
          />
        )),
    [queue, selected, desktop, activate, showCovers, start, end],
  )

  function toggleAll() {
    setSelected((previous) => {
      const next = new Set(previous)
      for (const track of queue) {
        if (allSelected) next.delete(track.id)
        else next.add(track.id)
      }
      return next
    })
  }

  function addToQueue(items: LocalTrack[]) {
    const count = player.enqueue(items)
    notify(count ? `已将 ${count} 首歌曲加入播放队列` : '所选歌曲已在播放队列中', count ? 'success' : 'info')
  }

  async function favoriteSelected() {
    if (savingFavorites || !selectedTracks.length) return
    const liked = new Set(
      queryClient.getQueryData<Track[]>(['/library/favorites/tracks'])?.map((track) => track.id),
    )
    const fresh = selectedTracks.filter((track) => !liked.has(track.id))
    if (!fresh.length) {
      notify('所选歌曲已收藏')
      return
    }
    setSavingFavorites(true)
    try {
      if (await saveFavorites('tracks', fresh, true)) {
        notify(`已收藏 ${fresh.length} 首歌曲`, 'success')
        setSelected((current) => (current === selected ? null : current))
      }
    } catch (error) {
      notify(errorMessage(error), 'error')
    } finally {
      setSavingFavorites(false)
    }
  }

  async function download(items: LocalTrack[]) {
    if (busy) return
    const owner = currentDataSignal()
    setMenu(null)
    setBusy('download')
    try {
      await downloadLocalMusic(items.map((track) => track.id))
      if (!owner.aborted) notify('已开始浏览器下载', 'success')
    } catch (error) {
      if (!owner.aborted) notify(errorMessage(error), 'error')
    } finally {
      setBusy(null)
    }
  }

  function confirmDelete(items: LocalTrack[]) {
    setMenu(null)
    setPendingDelete(items)
  }

  async function deleteTracks() {
    if (busy || !pendingDelete.length) return
    const owner = currentDataSignal()
    setBusy('delete')
    try {
      const { deleted, failed } = await send<DeletionResult>(
        path + '/delete',
        'POST',
        { ids: pendingDelete.map((track) => track.id) },
        owner,
      )
      owner.throwIfAborted()
      if (deleted.length) {
        const removed = new Set(deleted)
        library.removeTracks(deleted)
        setSelected((previous) => {
          const remaining = previous && new Set([...previous].filter((id) => !removed.has(id)))
          return remaining?.size ? remaining : null
        })
        player.removeDeletedTracks(deleted)
      }
      if (failed.length)
        notify(
          `已删除 ${deleted.length} 首，${failed.length} 首删除失败。请检查目录写入权限或刷新列表。`,
          'error',
        )
      else notify(`已删除 ${deleted.length} 首歌曲`, 'success')
      setPendingDelete([])
    } catch (error) {
      if (!owner.aborted) notify(errorMessage(error), 'error')
    } finally {
      setBusy(null)
    }
  }

  const searchInput = (
    <div className="local-search-input">
      <Search size={17} aria-hidden />
      <input
        type="search"
        aria-label="搜索本地歌曲"
        placeholder={desktop ? '搜索本地歌曲' : '在 ' + tracks.length + ' 首歌曲中搜索'}
        ref={searchBox}
        value={search ?? ''}
        onChange={(event) => changeSearch(event.target.value)}
      />
      {search && (
        <IconButton
          label="清空本地搜索"
          onClick={() => {
            changeSearch('')
            searchBox.current?.focus()
          }}
        >
          <X size={12} />
        </IconButton>
      )}
    </div>
  )
  const refreshButton = (
    <IconButton
      label="刷新"
      disabled={refreshDisabled}
      aria-busy={busy === 'refresh'}
      onClick={() => void refresh()}
    >
      <RefreshCw size={19} className={busy === 'refresh' ? 'spin' : ''} />
    </IconButton>
  )
  const playLabel = searching ? '播放搜索结果' : '播放全部'
  const playAll = (
    <button
      type="button"
      className={desktop ? 'button primary local-play-all' : 'local-count'}
      aria-label={playLabel}
      title={playLabel}
      disabled={!queue.length}
      onClick={() => void player.play(queue[0]!, queue)}
    >
      {desktop ? (
        <>
          <Play aria-hidden size={16} fill="currentColor" />
          <span>{playLabel}</span>
        </>
      ) : (
        <span>{loading ? '' : queue.length}</span>
      )}
    </button>
  )

  return (
    <div
      className="local-music-page"
      data-desktop={desktop}
      onKeyDown={(event) => {
        if (event.key !== 'Escape' || menu || editing || pendingDelete.length || sorting) return
        if (selected) setSelected(null)
        else if (searching) leaveSearch()
      }}
    >
      <header className="local-music-header">
        {desktop ? (
          <div className="local-library-heading">
            <div>
              <h1>本地歌曲</h1>
              <span className="local-library-count">
                {!loading &&
                  (searching ? `${queue.length} / ${tracks.length} 首` : `${tracks.length} 首歌曲`)}
              </span>
            </div>
            <div className="local-heading-search">
              {searchInput}
              {refreshButton}
            </div>
          </div>
        ) : searching ? (
          <div className="local-search-bar">
            {searchInput}
            <button type="button" onClick={leaveSearch} aria-label="取消搜索">
              取消
            </button>
          </div>
        ) : (
          <div className="local-title-bar">
            <DrawerMenu />
            <h1>
              <button type="button" onClick={scrollToTop}>
                本地歌曲
              </button>
            </h1>
            {refreshButton}
            <button
              type="button"
              ref={openSearch}
              className="icon-button"
              aria-label="搜索本地歌曲"
              data-tooltip="搜索本地歌曲"
              onClick={() => {
                rememberScroll()
                setSelected(null)
                setSearch('')
              }}
            >
              <Search size={22} />
            </button>
          </div>
        )}
        {(desktop || !searching || queue.length > 0) &&
          (selected ? (
            <div className="local-selection-header">
              <button type="button" onClick={toggleAll}>
                {allSelected ? '取消全选' : '全选'}
              </button>
              <span role="status">已选中 {selectedTracks.length} 项</span>
              <button type="button" aria-label="退出多选" onClick={() => setSelected(null)}>
                取消
              </button>
            </div>
          ) : (
            <div className="local-list-header">
              {desktop && playAll}
              <IconButton
                label={searching ? '随机播放搜索结果' : '随机播放全部'}
                onClick={shuffle}
                disabled={!queue.length}
              >
                <Shuffle size={20} />
              </IconButton>
              {!desktop && playAll}
              {scanning && queue.length > 0 && (
                <span className="local-list-scanning" role="status">
                  <LoaderCircle className="spin" size={14} aria-hidden /> <span>{scanText}</span>
                </span>
              )}
              <IconButton
                label="排序方式"
                className="local-sort-trigger"
                aria-haspopup="dialog"
                onClick={() => setSorting(true)}
              >
                {order.descending ? <ArrowUpAZ size={18} /> : <ArrowDownAZ size={18} />}
                {desktop && (
                  <>
                    <span>{localSortLabels[order.field]}</span>
                    <ChevronDown size={14} />
                  </>
                )}
              </IconButton>
              <IconButton label="多选歌曲" disabled={!queue.length} onClick={() => setSelected(new Set())}>
                <ListChecks size={19} />
                {desktop && <span>多选</span>}
              </IconButton>
              {desktop && (
                <IconButton label="定位当前播放" disabled={!queue.length} onClick={locate}>
                  <LocateFixed size={18} />
                  <span>定位</span>
                </IconButton>
              )}
            </div>
          ))}
        <ChromeBackdrop />
      </header>

      <div className="local-music-body">
        <div className="local-music-viewport">
          <QueryState pending={loading} error={library.error} retry={() => library.refetch()}>
            {scanning && !(desktop ? tracks.length : queue.length) ? (
              <div className="local-scan-status" role="status">
                <LoaderCircle className="spin" size={24} aria-hidden />
                <strong>{scanText}…</strong>
                <span aria-hidden="true">
                  {library.data?.scanned ? `已检查 ${library.data.scanned} 个音频文件` : '正在读取音乐目录'}
                </span>
              </div>
            ) : !library.data?.configured ? (
              <EmptyState
                title="尚未配置本地歌曲目录"
                description="请在本地音乐设置中选择已授权或挂载的目录。"
                action={
                  <Link className="button" to="/settings#local-music-settings">
                    选择音乐目录
                  </Link>
                }
                icon={<FolderOpen size={32} />}
              />
            ) : !tracks.length ? (
              <EmptyState
                title="还没有本地歌曲"
                description="请检查音乐目录和音频筛选条件，添加歌曲后点击刷新。"
                action={
                  <Link className="button" to="/settings#local-music-settings">
                    本地音乐设置
                  </Link>
                }
                icon={<Music2 size={38} />}
              />
            ) : !queue.length ? (
              <div className="local-search-empty" role="status">
                {search?.trim() ? (
                  '未找到与「' + search.trim() + '」相关的歌曲'
                ) : (
                  <>
                    <Inbox size={56} aria-hidden />
                    输入关键词搜索本地歌曲
                  </>
                )}
              </div>
            ) : (
              <>
                <ul {...listProps} className="local-music-list" role="list" aria-label="本地歌曲列表">
                  {rows}
                </ul>
                {!searching && sections.size > 0 && (
                  <LocalSongIndex sections={sections} current={currentSection} onJump={jumpTo} />
                )}
                {!desktop && !searching && !selected && (
                  <IconButton className="local-locate" label="定位当前播放" onClick={locate}>
                    <LocateFixed size={19} />
                  </IconButton>
                )}
              </>
            )}
          </QueryState>
        </div>
      </div>
      {selected && (
        <div className="local-batch-area">
          {overBatchLimit && (
            <p role="status" id="local-music-batch-limit">
              每次最多下载或删除 {batchLimit} 首歌曲
            </p>
          )}
          <div className="local-batch-actions">
            <button
              type="button"
              aria-label="收藏所选歌曲"
              disabled={!selectedTracks.length || savingFavorites}
              onClick={() => void favoriteSelected()}
            >
              {savingFavorites ? <LoaderCircle className="spin" /> : <Heart />}
              收藏
            </button>
            <button
              type="button"
              aria-label="将所选歌曲添加到歌单"
              disabled={!selectedTracks.length}
              onClick={() => useUI.getState().openPlaylist(selectedTracks)}
            >
              <ListMusic />
              歌单
            </button>
            <button
              type="button"
              aria-label="将所选歌曲加入队列"
              disabled={!selectedTracks.length}
              onClick={() => addToQueue(selectedTracks)}
            >
              <ListPlus />
              入队
            </button>
            <button
              type="button"
              aria-label="删除所选歌曲"
              disabled={!selectedTracks.length || overBatchLimit || busy !== null}
              aria-describedby={overBatchLimit ? 'local-music-batch-limit' : undefined}
              onClick={() => confirmDelete(selectedTracks)}
            >
              <Trash2 />
              删除
            </button>
            <button
              type="button"
              aria-label="下载所选歌曲"
              disabled={!selectedTracks.length || overBatchLimit || busy !== null}
              aria-describedby={overBatchLimit ? 'local-music-batch-limit' : undefined}
              onClick={() => void download(selectedTracks)}
            >
              <Download />
              下载
            </button>
            <button
              type="button"
              aria-label="播放所选歌曲"
              disabled={!selectedTracks.length}
              onClick={() => {
                void player.play(selectedTracks[0]!, selectedTracks)
                setSelected(null)
              }}
            >
              <Play />
              播放
            </button>
          </div>
        </div>
      )}
      {sorting && (
        <LocalSortSheet
          field={order.field}
          descending={order.descending}
          onFieldChange={(field) => changeOrder({ ...order, field })}
          onDirectionChange={(descending) => changeOrder({ ...order, descending })}
          onClose={() => setSorting(false)}
        />
      )}
      {menu && (
        <Modal title={menu.title} mobileSheet className="local-music-dialog" onClose={() => setMenu(null)}>
          <p className="local-music-file">
            {menu.folder ? menu.folder + '/' : ''}
            {menu.fileName}
            <span>
              {formatBytes(menu.size)}
              {menu.modifiedAt > 0 ? ' · ' + shortDate.format(menu.modifiedAt) : ''}
            </span>
          </p>
          <div className="local-music-menu">
            <FavoriteButton track={menu} menu size={19} />
            <button
              type="button"
              onClick={() => {
                setMenu(null)
                useUI.getState().openPlaylist(menu)
              }}
            >
              <ListMusic size={19} /> 添加到歌单
            </button>
            <button
              type="button"
              onClick={() => {
                addToQueue([menu])
                setMenu(null)
              }}
            >
              <ListPlus size={19} /> 加入播放队列
            </button>
            <button
              type="button"
              onClick={() => {
                const queued = player.enqueueNext(menu)
                setMenu(null)
                if (queued) notify('已添加到下一首', 'success')
              }}
            >
              <ListEnd size={19} /> 下一首播放
            </button>
            <button
              type="button"
              aria-haspopup="dialog"
              onClick={() => {
                setMenu(null)
                setEditing(menu)
              }}
            >
              <Pencil size={19} /> 编辑歌曲信息
            </button>
            <FnosFileDetailsButton track={menu} size={19} onClose={() => setMenu(null)} />
            <button type="button" disabled={busy !== null} onClick={() => void download([menu])}>
              <Download size={19} /> 下载到此设备
            </button>
            <button
              type="button"
              className="local-music-delete"
              disabled={busy !== null}
              onClick={() => confirmDelete([menu])}
            >
              <Trash2 size={18} /> 删除本地文件
            </button>
          </div>
        </Modal>
      )}
      {editing && <LocalMetadataEditor track={editing} onClose={() => setEditing(null)} />}

      {pendingDelete.length > 0 && (
        <Modal
          title="删除本地文件"
          mobileSheet
          className="local-music-dialog"
          initialFocus={cancelDelete}
          onClose={() => {
            if (busy !== 'delete') setPendingDelete([])
          }}
        >
          <p className="local-music-delete-copy">
            {pendingDelete.length === 1
              ? `将从服务器删除「${pendingDelete[0]!.fileName}」。`
              : `将从服务器删除这 ${pendingDelete.length} 首歌曲的文件。`}
            此操作无法撤销。
          </p>
          <div className="modal-actions">
            <button
              ref={cancelDelete}
              type="button"
              className="button secondary"
              disabled={busy === 'delete'}
              onClick={() => setPendingDelete([])}
            >
              取消
            </button>
            <button
              type="button"
              className="button danger"
              disabled={busy === 'delete'}
              aria-busy={busy === 'delete'}
              onClick={() => void deleteTracks()}
            >
              确认删除
            </button>
          </div>
        </Modal>
      )}
    </div>
  )
}

// 没有图片的同一张专辑使用同一张唱片底图，切歌、排序时不变色。
function sleeveTone(track: LocalTrack) {
  const key = (track.album || track.artist || track.title).slice(0, 64)
  let hash = 0
  for (const char of key) hash = (hash * 31 + char.charCodeAt(0)) | 0
  return Math.abs(hash) % 8
}

const LocalTrackRow = memo(function LocalTrackRow({
  position,
  total,
  track,
  selected,
  desktop,
  showCover,
  onPlay,
  onMenu,
  onEdit,
}: {
  position: number
  total: number
  track: LocalTrack
  selected?: boolean
  desktop: boolean
  showCover: boolean
  onPlay: (track: LocalTrack) => void
  onMenu: (track: LocalTrack) => void
  onEdit: (track: LocalTrack) => void
}) {
  const { current, playing, loading } = useTrackPlayback(track.id)
  const mode = usePreference('badge')
  const command = selected !== undefined ? '选择' : playing ? '暂停' : loading ? '取消加载' : '播放'
  const audio = measuredPlaybackAudio(track.audioSpec, null)
  const badge = catalogQualityBadge(audio ? [audio.resolvedQuality] : track.catalogQualities)
  const duration = track.duration > 0 ? formatTime(track.duration) : undefined
  const check = (
    <span aria-hidden className="local-check">
      {selected && <Check size={14} strokeWidth={3} />}
    </span>
  )
  const more = (
    <IconButton label={track.title + ' 的歌曲操作'} aria-haspopup="dialog" onClick={() => onMenu(track)}>
      {desktop ? <Ellipsis size={19} /> : <EllipsisVertical size={20} />}
    </IconButton>
  )
  return (
    <li
      aria-posinset={position}
      aria-setsize={total}
      className="local-music-row"
      data-current={current}
      data-selected={selected === true}
    >
      <button
        type="button"
        className="local-music-track"
        onClick={selected === undefined && current ? player.toggle : () => onPlay(track)}
        aria-current={current || undefined}
        aria-label={command + ' ' + track.title}
        aria-description={
          desktop
            ? [track.artist, track.album, badge?.detail, duration].filter(Boolean).join('，')
            : undefined
        }
        aria-pressed={selected}
      >
        <span className="local-track-identity">
          {showCover &&
            (track.coverUrl ? (
              <Cover src={track.coverUrl} loading="lazy" />
            ) : (
              <span
                className="cover local-note"
                aria-hidden
                data-tone={desktop ? sleeveTone(track) : undefined}
              >
                {desktop ? <i /> : <Music2 size={18} />}
              </span>
            ))}
          <span className="local-music-copy">
            <span className="local-track-name">
              <TrackTitle title={track.title} playing={playing} loading={loading} />
              {desktop && badge && <QualityBadge mode={mode} quality={badge} />}
            </span>
            <span className="local-music-sub">
              {!desktop && badge && <QualityBadge mode={mode} quality={badge} />}
              {desktop ? (
                <span>
                  {track.artist && <span>{track.artist}</span>}
                  {track.artist && track.album && <span aria-hidden> · </span>}
                  {track.album && <span>{track.album}</span>}
                  {!track.artist && !track.album && (track.folder || track.fileName)}
                </span>
              ) : (
                <span>
                  {[track.artist, track.album].filter(Boolean).join(' - ') || duration || track.fileName}
                </span>
              )}
            </span>
          </span>
        </span>
        {desktop && selected === undefined && <span className="local-track-duration">{duration}</span>}
        {selected !== undefined && (desktop ? <span className="local-row-tools">{check}</span> : check)}
      </button>
      {selected === undefined &&
        (desktop ? (
          <span className="local-row-tools">
            <IconButton
              label={`编辑 ${track.title} 的歌曲信息`}
              aria-haspopup="dialog"
              onClick={() => onEdit(track)}
            >
              <Pencil size={17} />
            </IconButton>
            {more}
          </span>
        ) : (
          more
        ))}
    </li>
  )
})
