import { trackKey } from '../lib/track-key'
import { DrawerHeading } from '../components/DrawerMenu'
import { playBook } from '../lib/play-book'
import { useMemo, useRef, useLayoutEffect, useState, type ReactNode } from 'react'
import { useQuery, type Query } from '@tanstack/react-query'
import {
  Play,
  Pause,
  MoreHorizontal,
  FileInput,
  Plus,
  Heart,
  ListMusic,
  History,
  Download,
  Shuffle,
  Trash2,
  ChevronLeft,
  ChevronRight,
} from 'lucide-react'
import { Link, useSearchParams } from 'react-router'
import { api, useAPI, useServerDownloads, invalidate, idPath, queryClient } from '../lib/api'
import { currentDataSignal } from '../lib/data-identity'
import type { Collection, DownloadJob, Provider, LibrarySummary, Track, UserPlaylist } from '../lib/types'
import { CollectionGrid, Cover, EmptyState, IconButton, Modal, QueryState } from '../components/UI'
import {
  PlaylistEditor,
  usePlaylistNavigation,
  userPlaylistPath,
  userPlaylistsPath,
} from '../components/UserPlaylists'
import { PlaylistImportDialog } from '../components/PlaylistImportDialog'
import { CollectionGridSkeleton, TrackListSkeleton } from '../components/ListSkeleton'
import { TrackList, TrackTitle, TrackActionDialog } from '../components/TrackList'
import { DetailList } from '../components/CollectionDetail'
import { player, usePlayer } from '../stores/player'
import { notify } from '../stores/ui'
import { errorMessage } from '../lib/format'
import { useSourceNames } from '../lib/source-names'
import { isAudiobookCollection } from '../lib/history-kind'
import {
  clearBackupHistory,
  importedRecentCollection,
  useBackupRecords,
  useSyncedHistory,
} from '../lib/android-sync-records'
import { ChromeBackdrop } from '../components/ChromeBackdrop'
import { BookCover } from '../components/BookCover'
import { LibraryRecent } from './LibraryRecent'
import './Library.css'
import { groupFavorites, groupHistory, needsChartIndex, type RecentGroups } from '../lib/library-groups'
import { clearRecentSources, librarySources } from '../lib/library-sources'
import { useSavedMusic, savedMusicPath, toggleSavedMusic, type SavedMusic } from '../lib/saved-music'

const favoriteTabs = new Set(['tracks', 'playlists', 'albums', 'books', 'programs', 'artists'])
const historyKinds = new Set(['track', 'playlist', 'audiobook', 'program'])
const historyQueries = {
  predicate: (query: Query) => String(query.queryKey[0]).startsWith('/library/history'),
}
function favoriteLink(item: Pick<Collection, 'id'>) {
  return isAudiobookCollection(item.id)
    ? '/audiobooks/albums/' + idPath(item.id)
    : '/playlists/' + idPath(item.id)
}

function LibrarySectionTitle({
  title,
  count,
  to,
  children,
}: {
  title: string
  count?: number
  to: string
  children?: ReactNode
}) {
  return (
    <header className="shelf-heading">
      <h2>{title}</h2>
      <small>{count}</small>
      <div>
        {children}
        <Link aria-label={'查看全部' + title} to={to}>
          全部
          <ChevronRight size={16} aria-hidden="true" />
        </Link>
      </div>
    </header>
  )
}

function PreviewRows({
  items,
  created = false,
}: {
  items: (Collection | UserPlaylist)[]
  created?: boolean
}) {
  return (
    <div className="shelf-rows">
      {items.slice(0, 3).map((item) => {
        const book = isAudiobookCollection(item.id)
        const to = created ? userPlaylistPath(item.id) : favoriteLink(item)
        return (
          <Link key={item.id} to={to} aria-label={'打开' + item.title}>
            {book ? <BookCover albumId={item.id} src={item.coverUrl} /> : <Cover src={item.coverUrl} />}
            <span>
              <strong>{item.title}</strong>
              <small>
                {book ? '听书专辑' : created ? '自建歌单' : '歌单'} · {item.trackCount} {book ? '集' : '首'}
              </small>
            </span>
            <ChevronRight size={16} aria-hidden="true" />
          </Link>
        )
      })}
    </div>
  )
}

function PreviewSkeleton({ count = 1 }: { count?: number }) {
  return (
    <div className="shelf-rows">
      {Array.from({ length: Math.min(3, Math.max(1, count)) }, (_, i) => (
        <div key={i}>
          <span className="cover skeleton-block" />
          <span>
            <strong className="skeleton-block" />
            <small className="skeleton-block" />
          </span>
        </div>
      ))}
    </div>
  )
}

type LibraryActions = { data: LibraryData; onCreate: () => void; onImport: () => void }

function LibraryHome({ data, onCreate, onImport }: LibraryActions) {
  const serverDownloads = useServerDownloads()
  const jobs = useAPI<DownloadJob[]>('/downloads', serverDownloads)
  const { history, own, saved, tracks, albums, artists, recent, favorites } = data
  const listCount = favorites.playlists.length
  const favoriteCount =
    tracks.data && saved.data
      ? tracks.data.length + saved.data.length + albums.length + artists.length
      : undefined
  const ownCount = own.data?.length
  const recentCount = history.data && recent.total
  const firstFavorite = data.favoriteOptions.find(([, , count]) => count)?.[0] ?? 'tracks'
  const entries = history.data || []
  const choices = favorites.songs.length ? favorites.songs : recent.songs
  function shuffle() {
    const queue = choices.slice()
    for (let i = queue.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1))
      ;[queue[i], queue[j]] = [queue[j]!, queue[i]!]
    }
    if (queue[0]) void player.play(queue[0], queue)
  }
  const quick = [
    ['收藏', Heart, firstFavorite, favoriteCount],
    ['最近', History, 'history', recentCount],
    ['自建歌单', ListMusic, 'created', ownCount],
    ['下载', Download, 'downloads', jobs.data?.length],
  ] as const
  return (
    <div className="list-home">
      <DrawerHeading title="我的列表" />
      <nav className="list-shortcuts" aria-label="我的列表快捷入口">
        {quick.map(([label, Icon, destination, count]) =>
          !serverDownloads && destination === 'downloads' ? null : (
            <Link
              key={label}
              to={destination === 'downloads' ? '/downloads' : '/library?tab=' + destination}
              aria-label={label}
              aria-description={count === undefined ? undefined : '共 ' + count + ' 项'}
            >
              <span>
                <Icon size={20} fill={label === '收藏' ? 'currentColor' : 'none'} aria-hidden="true" />
              </span>
              <strong>{label}</strong>
              <small>{count ?? '–'}</small>
            </Link>
          ),
        )}
      </nav>
      <section aria-label="最近播放" aria-busy={history.isFetching}>
        <LibrarySectionTitle title="最近播放" to="/library?tab=history" count={recentCount}>
          <IconButton label="随机播放" disabled={!choices.length} onClick={shuffle}>
            <Shuffle size={18} />
          </IconButton>
        </LibrarySectionTitle>
        <QueryState pending={false} error={history.error} retry={history.refetch}>
          {history.isPending || recent.total ? (
            <LibraryRecent entries={entries} recent={recent} pending={history.isPending} />
          ) : (
            <Link className="shelf-empty" to="/discover">
              <History size={20} />
              暂无播放记录，去发现音乐
              <ChevronRight size={16} />
            </Link>
          )}
        </QueryState>
      </section>
      <div className="list-shelves">
        <section aria-label="自建歌单" aria-busy={own.isFetching}>
          <LibrarySectionTitle title="自建歌单" count={ownCount} to="/library?tab=created">
            <IconButton label="导入在线歌单" aria-haspopup="dialog" onClick={onImport}>
              <FileInput size={18} />
            </IconButton>
            <IconButton label="新建歌单" onClick={onCreate}>
              <Plus size={20} />
            </IconButton>
          </LibrarySectionTitle>
          <QueryState
            pending={own.isPending}
            error={own.error}
            retry={own.refetch}
            fallback={<PreviewSkeleton count={ownCount} />}
          >
            {own.data?.length ? (
              <PreviewRows items={own.data} created />
            ) : (
              <button className="shelf-empty" onClick={onCreate}>
                <span>
                  <Plus size={21} />
                </span>
                <span>
                  <strong>新建歌单</strong>
                  <small>把喜欢的歌曲放在一起</small>
                </span>
                <ChevronRight size={16} />
              </button>
            )}
          </QueryState>
        </section>
        <section aria-label="收藏歌单" aria-busy={saved.isFetching}>
          <LibrarySectionTitle title="收藏歌单" count={listCount} to="/library?tab=playlists" />
          <QueryState
            pending={saved.isPending}
            error={saved.error}
            retry={saved.refetch}
            fallback={<PreviewSkeleton count={listCount} />}
          >
            {favorites.playlists.length ? (
              <PreviewRows items={favorites.playlists} />
            ) : (
              <Link className="shelf-empty" to="/playlists">
                <span>
                  <Heart size={19} />
                </span>
                <span>
                  <strong>浏览歌单</strong>
                  <small>收藏的歌单会显示在这里</small>
                </span>
                <ChevronRight size={16} />
              </Link>
            )}
          </QueryState>
        </section>
      </div>
    </div>
  )
}

export function LibraryPage() {
  const [params] = useSearchParams()
  const navigate = usePlaylistNavigation()

  const [dialog, setDialog] = useState<'create' | 'import'>()
  const close = () => setDialog(undefined)
  const actions = { onCreate: () => setDialog('create'), onImport: () => setDialog('import') }
  const saved = (playlist: UserPlaylist) => {
    close()
    navigate(userPlaylistPath(playlist.id))
  }
  const requested = params.get('tab') || ''
  const tab =
    requested === 'history' || requested === 'created' || favoriteTabs.has(requested) ? requested : ''
  const data = useLibraryData(tab)
  const positions = useRef(new Map<string, number>())
  const page = tab === 'history' ? 'history/' + (params.get('kind') || 'all') : tab
  useLayoutEffect(() => {
    const main = document.getElementById('main-content')
    if (!main) return
    main.scrollTo(0, positions.current.get(page) || 0)
    const save = () => positions.current.set(page, main.scrollTop)
    main.addEventListener('scroll', save, { passive: true })
    return () => main.removeEventListener('scroll', save)
  }, [page])
  return (
    <>
      {tab ? <LibraryDetails tab={tab} data={data} {...actions} /> : <LibraryHome data={data} {...actions} />}
      {dialog === 'create' && <PlaylistEditor onClose={close} onSaved={saved} />}
      {dialog === 'import' && <PlaylistImportDialog onClose={close} onSaved={saved} />}
    </>
  )
}

const historyPath = '/library/history/entries'

function useLibraryData(tab: string) {
  const home = !tab
  const history = useSyncedHistory(historyPath, tab !== 'created')
  const sync = useBackupRecords()
  const tracks = useAPI<Track[]>('/library/favorites/tracks', tab !== 'created')
  const saved = useAPI<Collection[]>('/library/favorites/playlists', tab !== 'created')
  const own = useAPI<UserPlaylist[]>(
    userPlaylistsPath,
    home || tab === 'created' || !!history.data?.some((entry) => entry.contextId?.startsWith('local:')),
  )
  const savedMusic = useSavedMusic()
  const providers = useAPI<Provider[]>('/providers', false)
  // 旧版没有榜单标题。共享一次目录读取，失败时继续显示本地记录。
  const unresolved = useMemo(() => {
    const sources = librarySources()
    return history.data?.some(
      ({ contextId: id }) => id && needsChartIndex(id) && !sources.collections.has(id),
    )
  }, [history.data])
  const boards = useQuery({
    queryKey: ['/charts?source=all'],
    queryFn: ({ signal }) => api<Collection[]>('/charts?source=all', { signal }),
    enabled: (home || tab === 'history') && !!unresolved,
    staleTime: 60 * 60_000,
    gcTime: 60 * 60_000,
    retry: false,
    refetchOnWindowFocus: false,
  })
  const displayName = useSourceNames()
  const groups = useMemo(() => {
    const sources = librarySources()
    const names = new Map(providers.data?.map((p) => [p.id, displayName(p.id, p.name, p.isDemo)]))
    for (const item of savedMusic) sources.collections.set(item.kind + ':' + item.id, item)
    const imported = sync.recentContainers.flatMap(
      (row) => importedRecentCollection(row, sync.playlistLinks) ?? [],
    )
    const recent = groupHistory(history.data ?? [], sources, names, imported)
    const favorites = groupFavorites(tracks.data ?? [], saved.data ?? [], recent.chapters)
    const albums = savedMusic.filter((item) => item.kind === 'album')
    const artists = savedMusic.filter((item) => item.kind === 'artist')
    const favoriteOptions = [
      ['tracks', '单曲', favorites.songs.length],
      ['playlists', '歌单', favorites.playlists.length],
      ['albums', '专辑', albums.length],
      ['books', '听书', favorites.books.length],
      ['programs', '节目', favorites.programs.length],
      ['artists', '歌手', artists.length],
    ] as const
    return { recent, favorites, albums, artists, favoriteOptions }
  }, [
    history.data,
    tracks.data,
    saved.data,
    own.data,
    savedMusic,
    providers.data,
    boards.data,
    displayName,
    sync,
  ])
  return { history, tracks, saved, own, ...groups }
}
type LibraryData = ReturnType<typeof useLibraryData>

function LibraryTabs({
  options,
  value,
  onChange,
  label,
}: {
  options: readonly (readonly [string, string, number | undefined])[]
  value: string
  onChange: (key: string) => void
  label: string
}) {
  return (
    <div className="list-filters" role="tablist" aria-label={label}>
      {options.map(([key, name, count], index) => (
        <button
          key={key}
          type="button"
          role="tab"
          id={'library-tab-' + key}
          aria-controls="library-panel"
          aria-selected={value === key}
          tabIndex={value === key ? 0 : -1}
          onKeyDown={(event) => {
            const length = options.length
            const nextIndex = (
              {
                Home: 0,
                End: length - 1,
                ArrowLeft: (index + length - 1) % length,
                ArrowRight: (index + 1) % length,
              } as Record<string, number>
            )[event.key]
            if (nextIndex === undefined) return
            event.preventDefault()
            const next = options[nextIndex]![0]
            onChange(next)
            document.getElementById('library-tab-' + next)?.focus({ preventScroll: true })
          }}
          onClick={() => onChange(key)}
        >
          {name}
          <small data-empty={!count || undefined}>{count}</small>
        </button>
      ))}
    </div>
  )
}

function MusicRows({ items }: { items: SavedMusic[] }) {
  return (
    <div className="library-rows">
      {items.map((item) => (
        <div className="library-row" key={item.id}>
          <Link to={savedMusicPath(item)} state={{ music: item }} className="library-entity">
            <Cover src={item.coverUrl} className={item.kind === 'artist' ? 'library-portrait' : ''} />
            <span>
              <strong>{item.title}</strong>
              <small>
                {item.artist || (item.kind === 'artist' ? '歌手' : '专辑')}
                {item.trackCount ? ' · ' + item.trackCount + ' 首作品' : ''}
              </small>
            </span>
          </Link>
          <IconButton
            label={'取消收藏 ' + item.title}
            onClick={() => toggleSavedMusic(item)}
            className="liked"
          >
            <Heart size={17} fill="currentColor" />
          </IconButton>
        </div>
      ))}
    </div>
  )
}

function ProgramRow({
  track,
  album,
  favorite,
  onMore,
}: {
  track: Track
  album?: string
  favorite: boolean
  onMore: () => void
}) {
  const current = usePlayer((s) => trackKey(s.track) === trackKey(track))
  const playing = usePlayer((s) => s.playing)
  const loading = usePlayer((s) => s.loading)
  const link = album ? '/audiobooks/albums/' + idPath(album) : ''
  const openBook = favorite && link
  const content = (
    <>
      <BookCover src={track.coverUrl} albumId={album} />
      <span>
        <TrackTitle
          title={(openBook && track.album) || track.title}
          playing={current && playing}
          loading={current && loading}
        />
        <small>{openBook && track.album ? track.title : track.album || track.artist}</small>
      </span>
    </>
  )
  const play = () => {
    if (current) player.toggle()
    else if (album) void playBook(album, track.album || track.title, track.id)
    else void player.play(track, [track])
  }
  const label = (current && playing ? '暂停 ' : '播放 ') + track.title
  return (
    <div className="library-row">
      {openBook ? (
        <Link className="library-entity" to={link}>
          {content}
        </Link>
      ) : (
        <button className="library-entity" aria-label={label} onClick={play}>
          {content}
        </button>
      )}

      {openBook ? (
        <IconButton label={label} onClick={play}>
          {current && playing ? (
            <Pause size={16} fill="currentColor" />
          ) : (
            <Play size={16} fill="currentColor" />
          )}
        </IconButton>
      ) : (
        link && (
          <Link className="icon-button" to={link} aria-label={'打开听书专辑 ' + track.album}>
            <ChevronRight size={16} />
          </Link>
        )
      )}
      <IconButton label={'更多操作 ' + track.title} aria-haspopup="dialog" onClick={onMore}>
        <MoreHorizontal size={19} />
      </IconButton>
    </div>
  )
}

function ProgramRows({
  items,
  chapters,
  favorite = false,
}: {
  items: Track[]
  chapters: Map<string, string>
  favorite?: boolean
}) {
  const [selected, setSelected] = useState<Track | null>(null)
  const saved = useAPI<Track[]>('/library/favorites/tracks', false)
  return (
    <div className="library-rows">
      {items.map((track) => (
        <ProgramRow
          key={trackKey(track)}
          track={track}
          album={track.bookAlbumId ? 'kw:book_album_' + track.bookAlbumId : chapters.get(trackKey(track))}
          favorite={favorite}
          onMore={() => setSelected(track)}
        />
      ))}
      {selected && (
        <TrackActionDialog
          track={selected}
          title="节目操作"
          liked={!!saved.data?.some((track) => trackKey(track) === trackKey(selected))}
          loading={saved.isPending}
          onClose={() => setSelected(null)}
        />
      )}
    </div>
  )
}

function RecentSection({ recent, kind }: { recent: RecentGroups; kind: string }) {
  const all = kind === 'all'
  const sources = all
    ? recent.collections
    : kind === 'playlist'
      ? recent.music
      : kind === 'audiobook'
        ? recent.books
        : []
  return (
    <>
      {sources.length > 0 && (
        <section>
          {all && <h2>最近收听</h2>}
          <div className="library-rows">
            {sources.map((item) => (
              <Link className="library-row library-entity" key={item.id} to={item.to}>
                {item.book ? (
                  <BookCover albumId={item.id} src={item.coverUrl} />
                ) : (
                  <Cover src={item.coverUrl} />
                )}
                <span>
                  <strong>{item.title}</strong>
                  <small>{item.subtitle}</small>
                </span>
                <ChevronRight size={16} aria-hidden="true" />
              </Link>
            ))}
          </div>
        </section>
      )}
      {(all || kind === 'track') && recent.songs.length > 0 && (
        <section>
          {all && <h2>单曲</h2>}
          <TrackList tracks={recent.songs} />
        </section>
      )}
      {(all || kind === 'program') && recent.programs.length > 0 && (
        <section>
          {all && <h2>节目</h2>}
          <ProgramRows items={recent.programs} chapters={recent.chapters} />
        </section>
      )}
    </>
  )
}

const emptyLabels: Record<string, [string, string, string, string]> = {
  tracks: ['暂无喜欢的歌曲', '点击歌曲旁的爱心，就能在这里找到它。', '/search', '搜索歌曲'],
  playlists: ['暂无收藏歌单', '在歌单详情页点击爱心，即可收藏。', '/playlists', '浏览歌单'],
  albums: ['暂无收藏专辑', '在专辑搜索结果中点击爱心，即可收藏。', '/search?type=album', '搜索专辑'],
  books: ['暂无收藏听书', '在听书专辑页点击爱心，即可收藏。', '/audiobooks', '去听书'],
  programs: ['暂无收藏节目', '在听书章节旁点击爱心，即可收藏。', '/audiobooks', '去听书'],
  artists: ['暂无收藏歌手', '在歌手搜索结果中点击爱心，即可收藏。', '/search?type=artist', '搜索歌手'],
  history: ['暂无播放记录', '播放过的歌曲和听书节目会出现在这里。', '/discover', '发现音乐'],
  program: ['暂无节目播放记录', '听过的章节会出现在这里。', '/audiobooks', '去听书'],
  audiobook: ['暂无听书播放记录', '听过的有声专辑会出现在这里。', '/audiobooks', '去听书'],
  playlist: ['暂无歌单或专辑播放记录', '从歌单、专辑或榜单播放后会出现在这里。', '/playlists', '浏览歌单'],
}
function LibraryEmpty({ tab, onCreate }: { tab: string; onCreate: () => void }) {
  if (tab === 'created')
    return (
      <EmptyState
        title="暂无自建歌单"
        description="新建歌单后，可从歌曲菜单添加歌曲。"
        action={
          <button className="button primary library-empty-cta" onClick={onCreate}>
            <Plus size={15} />
            创建第一张歌单
          </button>
        }
      />
    )
  const [title, description, to, action] = emptyLabels[tab] ?? emptyLabels.history!
  return (
    <EmptyState
      title={title}
      description={description}
      action={
        <Link className="button primary library-empty-cta" to={to}>
          {action}
        </Link>
      }
    />
  )
}

function LibraryDetails({ tab, data, onCreate, onImport }: LibraryActions & { tab: string }) {
  const [params, setParams] = useSearchParams()
  const { history, tracks, saved, own, albums, artists, recent, favorites } = data
  const showingHistory = tab === 'history'
  const created = tab === 'created'
  const title = showingHistory ? '最近播放' : created ? '自建歌单' : '我的收藏'
  const requested = params.get('kind') || 'all'
  const kind = historyKinds.has(requested) ? requested : 'all'
  const active = showingHistory ? kind : tab
  const options = showingHistory
    ? ([
        ['all', '全部', recent.total],
        ['track', '单曲', recent.songs.length],
        ['playlist', '歌单专辑', recent.music.length],
        ['audiobook', '听书', recent.books.length],
        ['program', '节目', recent.programs.length],
      ] as const)
    : data.favoriteOptions
  const change = (key: string) =>
    setParams(showingHistory ? (key === 'all' ? { tab } : { tab, kind: key }) : { tab: key }, {
      replace: true,
    })
  const count = created ? own.data?.length : options.find(([key]) => key === active)?.[2]
  const query = showingHistory
    ? history
    : created
      ? own
      : tab === 'playlists' || tab === 'books'
        ? saved
        : tab === 'albums' || tab === 'artists'
          ? null
          : tracks
  const recentSongs = showingHistory && kind === 'track' ? recent.songs : null
  const [toolbarHost, setToolbarHost] = useState<HTMLDivElement | null>(null)
  const favoriteSongs = tab === 'tracks' ? favorites.songs : null
  // 节目和单曲共用收藏接口，等已播放章节的来源就绪再分流。
  const pending = !!query?.isPending || ((tab === 'programs' || tab === 'tracks') && history.isPending)
  const [confirm, setConfirm] = useState(false)
  const [clearing, setClearing] = useState(false)
  const [clearError, setClearError] = useState('')
  function closeConfirm() {
    if (clearing) return
    setConfirm(false)
    setClearError('')
  }
  const clear = async () => {
    if (clearing) return
    setClearError('')
    setClearing(true)
    const cache = queryClient.getQueryCache()
    const filter = { queryKey: [historyPath], exact: true }
    const owner = cache.find(filter)
    const signal = currentDataSignal()
    const isCurrent = () => !signal.aborted && cache.find(filter) === owner
    try {
      await player.clearHistory(signal, async () => {
        if (!isCurrent()) return
        await Promise.all([
          queryClient.cancelQueries(historyQueries),
          queryClient.cancelQueries({ queryKey: ['/library/summary'], exact: true }),
        ])
        if (!isCurrent()) return
        clearRecentSources()
        clearBackupHistory()
        // 删除已获确认；后续刷新失败也不能让旧记录/分类计数重新出现。
        queryClient.setQueriesData(historyQueries, [])
        queryClient.setQueryData<LibrarySummary>(['/library/summary'], (current) =>
          current
            ? { ...current, history: 0, historyTracks: 0, historyPlaylists: 0, historyAudiobooks: 0 }
            : current,
        )
      })
      if (!isCurrent()) return
      await Promise.all([invalidate('/library/history'), invalidate('/library/summary')])
      if (!isCurrent()) return
      setConfirm(false)
      notify('播放记录已清空，下载文件不会受影响。', 'success')
    } catch (error) {
      if (isCurrent()) setClearError(errorMessage(error))
    } finally {
      setClearing(false)
    }
  }
  const grid = created || tab === 'books' || tab === 'playlists'
  return (
    <div className="list-details">
      <header
        className="chrome-strip list-header"
        data-history={showingHistory || undefined}
        data-favorites={(!created && !showingHistory) || undefined}
      >
        <div className="list-toolbar">
          <Link to="/library" aria-label="返回我的列表">
            <ChevronLeft size={22} aria-hidden="true" />
          </Link>
          <h1>{title}</h1>
          {created && <small>{count}</small>}
          <div className="list-tools">
            {recentSongs && (
              <IconButton
                label="播放全部"
                disabled={!recentSongs.length}
                aria-hidden={!recentSongs.length}
                onClick={() => recentSongs[0] && player.play(recentSongs[0], recentSongs)}
              >
                <Play size={17} fill="currentColor" />
              </IconButton>
            )}
            {showingHistory && (
              <IconButton label="清空记录" disabled={!recent.total} onClick={() => setConfirm(true)}>
                <Trash2 size={17} />
              </IconButton>
            )}
            {created && (
              <>
                <IconButton label="导入在线歌单" aria-haspopup="dialog" onClick={onImport}>
                  <FileInput size={18} />
                </IconButton>
                <IconButton label="新建歌单" onClick={onCreate}>
                  <Plus size={20} />
                </IconButton>
              </>
            )}
          </div>
        </div>
        {!created && (
          <LibraryTabs
            value={active}
            options={options}
            onChange={change}
            label={showingHistory ? '播放记录筛选' : '收藏分类'}
          />
        )}
        {favoriteSongs && <div className="favorite-tools" ref={setToolbarHost} />}
        <ChromeBackdrop />
      </header>
      <div
        id="library-panel"
        className="library-results"
        role={created ? 'region' : 'tabpanel'}
        aria-label={created ? title : undefined}
        aria-labelledby={created ? undefined : 'library-tab-' + active}
        aria-busy={query?.isFetching || false}
      >
        {favoriteSongs ? (
          <DetailList
            kind="收藏"
            toolbarHost={toolbarHost}
            tracks={favoriteSongs}
            pending={pending}
            error={tracks.error}
            retry={tracks.refetch}
            emptyContent={<LibraryEmpty tab="tracks" onCreate={onCreate} />}
          >
            <button
              type="button"
              className="library-play-all"
              disabled={pending || !favoriteSongs.length}
              onClick={() => {
                const first = favoriteSongs[0]
                if (first) void player.play(first, favoriteSongs)
              }}
            >
              <span aria-hidden="true">
                <Play size={12} fill="currentColor" />
              </span>
              播放全部
            </button>
          </DetailList>
        ) : (
          <QueryState
            pending={pending}
            error={query?.error ?? null}
            retry={query?.refetch}
            fallback={
              grid ? (
                <CollectionGridSkeleton overlay={!created} />
              ) : recentSongs ? (
                <TrackListSkeleton />
              ) : (
                <div aria-hidden="true">
                  {active === 'all' && <h2>最近收听</h2>}
                  <div className="library-rows">
                    {Array.from({ length: 6 }, (_, i) => (
                      <div key={i} className="library-row library-entity">
                        <span className="cover skeleton-block" />
                        <span>
                          <strong className="skeleton-block" />
                          <small className="skeleton-block" />
                        </span>
                      </div>
                    ))}
                  </div>
                </div>
              )
            }
          >
            {!count ? (
              <LibraryEmpty tab={active} onCreate={onCreate} />
            ) : showingHistory ? (
              <RecentSection recent={recent} kind={kind} />
            ) : created ? (
              <div className="collection-grid user-playlist-grid">
                {own.data?.map((playlist) => (
                  <Link key={playlist.id} className="collection-item" to={userPlaylistPath(playlist.id)}>
                    <div className="collection-art">
                      <Cover src={playlist.coverUrl} />
                      <span className="cover-play">
                        <Play size={20} fill="currentColor" />
                      </span>
                    </div>
                    <div className="collection-copy">
                      <strong>{playlist.title}</strong>
                      <span>自建歌单 · {playlist.trackCount} 首</span>
                    </div>
                  </Link>
                ))}
              </div>
            ) : tab === 'programs' ? (
              <ProgramRows items={favorites.programs} chapters={recent.chapters} favorite />
            ) : tab === 'playlists' ? (
              <CollectionGrid items={favorites.playlists} linkFor={favoriteLink} />
            ) : tab === 'books' ? (
              <CollectionGrid items={favorites.books} linkFor={favoriteLink} kind="有声专辑" unit="集" />
            ) : (
              <MusicRows items={tab === 'artists' ? artists : albums} />
            )}
          </QueryState>
        )}
      </div>
      {confirm && (
        <Modal title="清空播放记录？" onClose={closeConfirm}>
          <p className="modal-description">将清空所有分类的播放记录。收藏和下载文件会保留。</p>
          {clearError && (
            <p className="form-feedback" role="alert">
              {clearError}
            </p>
          )}
          <div className="modal-actions">
            <button className="button secondary" disabled={clearing} onClick={closeConfirm}>
              保留记录
            </button>
            <button
              className="button danger"
              disabled={clearing}
              onClick={() => {
                void clear()
              }}
            >
              确认清空
            </button>
          </div>
        </Modal>
      )}
    </div>
  )
}
