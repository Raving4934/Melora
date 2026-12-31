package com.leyu.melora.playback.sdk

import android.content.Context
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.UserLibrary
import java.lang.ref.WeakReference
import java.time.LocalDate
import java.util.Locale
import kotlin.math.pow
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select as awaitFirst
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 推荐域唯一入口。
 *
 * 发现页使用收藏/最近播放形成长期口味与短期行为两套模型；搜索页则优先使用搜索历史和
 * 收藏歌单名称，避免复用发现页结果。全部音乐入口在此再次执行内容边界和多样性约束。
 */
object Recommender {
    private const val SONG_LIMIT = 30
    internal const val CARD_LIMIT = 6
    private const val PERSONALIZED_ARTIST_LIMIT = 4
    private const val DISCOVER_SONG_TTL_MS = 60 * 60_000L
    private const val DISCOVER_PLAYLIST_TTL_MS = 3 * 60 * 60_000L
    private const val DISCOVER_BOOK_TTL_MS = 6 * 60 * 60_000L
    private const val BOOK_MIX_GRACE_MS = 400L
    private const val BASE_TTL_MS = 15 * 60 * 1000L
    private const val DISCOVER_GUESS_KEY = "discover.home.guess"
    internal const val DISCOVER_NEW_SONGS_KEY = "discover.home.new"
    internal const val DISCOVER_PLAYLISTS_KEY = "discover.home.featured.v1"
    private const val DISCOVER_BOOKS_KEY = "discover.home.books"
    private val guessFallbackBoards = listOf("93", "17", "16")
    private val knownRecordings = KnownRecordings()
    private val refreshLock = Any()
    private var discoveryRefreshGeneration: Long? = null

    /**
     * 开启一次发现页刷新代次。
     *
     * UI 应在同一轮 daily/guess/new/精选 launch 之前调用一次；同代次的 force 请求共享
     * 已完成的基础结果，不会因为后到的 guess 再次强刷同一 artist/榜单 key。
     */
    fun beginDiscoveryRefresh() {
        synchronized(refreshLock) {
            discoveryRefreshGeneration = (discoveryRefreshGeneration ?: 0L) + 1L
        }
    }

    private fun today() = LocalDate.now().toEpochDay()

    fun peekDaily(): List<OnlineSong>? = OnlineCache.peek(dailyRecommendationCacheKey(today()))

    fun peekGuess(): List<OnlineSong>? = OnlineCache.peek(DISCOVER_GUESS_KEY)

    const val ROAM_QUEUE_ID = "discover.roam"
    internal const val ROAM_BATCH = 12

    internal data class RoamPage(val board: String, val page: Int = 1, val received: Int = 0)
    internal val firstRoamPages = guessFallbackBoards.map { RoamPage(it) }
    internal data class RoamBatch(
        val songs: List<OnlineSong>,
        val remaining: List<RoamPage>,
        /** 无可用歌曲时才报告故障，调用方仍需保留其它榜单的进度。 */
        val failure: Exception? = null,
    )

    /** 先选发现页候选，榜单与发现页共用缓存。游标只属于当前漫游队列。 */
    internal suspend fun roam(
        context: Context,
        previous: List<OnlineSong> = emptyList(),
        blockedUids: Set<String> = emptySet(),
        pages: List<RoamPage>,
    ): RoamBatch = withContext(Dispatchers.Default) {
        val pool = peekGuess().orEmpty() + peekDaily().orEmpty()
        val seed = today() xor previous.size.toLong()
        buildRoam(pool.shuffled(Random(seed)), previous, captureKnownSongs().invoke(), blockedUids, pages, seed) {
            cachedBoardPage(context, "kw", it.board, it.page, false)
        }
    }

    internal suspend fun buildRoam(
        pool: List<OnlineSong>,
        previous: List<OnlineSong>,
        known: RecordingIndex,
        blockedUids: Set<String> = emptySet(),
        pages: List<RoamPage> = firstRoamPages,
        seed: Long = 0,
        loadMore: suspend (RoamPage) -> SongPage,
    ): RoamBatch {
        val profile = MusicProfile(daily = false)
        val selection = SongSelection(known, ROAM_BATCH, blocked = previous, blockedUids = blockedUids)
        selection.add(profile.rank(pool), 2)
        if (selection.songs.size == ROAM_BATCH) return RoamBatch(selection.songs, pages)

        // 每个榜单最多探两页。暂缓页和故障页都不在同一批内重试。
        val remaining = ArrayDeque(pages)
        val deferred = mutableListOf<RoamPage>()
        val failed = mutableListOf<RoamPage>()
        var failure: Exception? = null
        val before = selection.songs.size
        round@ for (pass in 1..2) {
            for (index in remaining.indices) {
                val cursor = remaining.removeFirst()
                val response = try {
                    loadMore(cursor)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (failure == null) failure = error
                    failed += cursor
                    continue
                }
                val moreCandidates = selection.add(profile.rank(response.list.shuffleCandidates(seed, cursor.board)), 2)
                if (moreCandidates) {
                    // 发现页候选也会占用歌手名额，整页暂未选中时仍有可用歌曲。
                    deferred += cursor
                } else {
                    val received = cursor.received + response.rawCount
                    val page = if (response.page == cursor.page) response else response.copy(page = cursor.page)
                    if (page.hasMore(received)) remaining.addLast(cursor.copy(page = cursor.page + 1, received = received))
                }
                if (selection.songs.size > before) break@round
            }
        }
        return RoamBatch(selection.songs, deferred + remaining + failed, failure.takeIf { selection.songs.isEmpty() })
    }

    /** 当天已展示的顺序固定。下拉时只补空缺，满额后直接复用。 */
    suspend fun daily(
        context: Context,
        refresh: Boolean = false,
        onCached: (List<OnlineSong>) -> Unit = {},
    ): List<OnlineSong> = dailyForDay(context, today(), refresh, onCached)

    private suspend fun dailyForDay(
        context: Context,
        day: Long,
        refresh: Boolean,
        onCached: (List<OnlineSong>) -> Unit = {},
    ): List<OnlineSong> {
        val key = dailyRecommendationCacheKey(day)
        val token = checkNotNull(OnlineCache.capturePageSnapshot(key))
        if (OnlineCache.peek<List<OnlineSong>>(key) == null) {
            OnlineCache.hydrateDailyRecommendation(context, key, token)
        }
        OnlineCache.peek<List<OnlineSong>>(key)?.let(onCached)
        return OnlineCache.refresh<List<OnlineSong>>(key, Long.MAX_VALUE,
            acceptCached = { !refresh || it.size >= SONG_LIMIT },
        ) {
            val retained = OnlineCache.peek<List<OnlineSong>>(key).orEmpty()
            val profile = MusicProfile(daily = true)
            buildMusicCandidates(
                profile = profile,
                artistSeeds = discoveryArtistSeeds(4, 1, day, profile),
                fallbackBoards = listOf("16", "17", "93"),
                known = captureKnownSongs(),
                search = { seed -> cachedSongSearch(context, "kw", seed, 1, 25, refresh) },
                board = { boardId -> cachedBoardPage(context, "kw", boardId, 1, refresh).list },
                day = day,
                retained = retained,
            ).also { songs ->
                if (songs.size > retained.size) OnlineCache.persistDailyRecommendation(context, key, songs, token)
            }
        }
    }

    /** 到期或下拉时读取最新口味，同一天再次生成时优先展示上一批之外的歌曲。 */
    suspend fun guess(
        context: Context,
        refresh: Boolean = false,
        onCached: (List<OnlineSong>) -> Unit = {},
    ): List<OnlineSong> {
        val day = today()
        val songs = OnlineCache.refreshPage(
            context, DISCOVER_GUESS_KEY, DISCOVER_SONG_TTL_MS, songListCodec,
            force = refresh, onCached = onCached,
        ) {
            val profile = MusicProfile(daily = false)
            buildGuessSongs(
                profile = profile,
                known = captureKnownSongs(),
                fallbackBoards = guessFallbackBoards,
                daily = { dailyForDay(context, day, refresh) },
                artist = { orderSeed ->
                    loadArtistCandidates(discoveryArtistSeeds(1, 4, day, profile), orderSeed) { seed ->
                        cachedSongSearch(context, "kw", seed, 1, 25, refresh)
                    }
                },
                board = { boardId -> cachedBoardPage(context, "kw", boardId, 1, refresh).list },
                previous = peekGuess().orEmpty(),
                day = day,
            )
        }
        return songs.ifEmpty { peekGuess().orEmpty() }
    }

    /** 搜索页歌曲猜你喜欢：搜索意图优先，不复用发现页池。 */
    suspend fun searchSongs(context: Context, sources: List<String>): List<OnlineSong> {
        val targets = validSources(sources)
        val intentSeeds = distinctSearchSeeds(
            values = UserLibrary.searchHistory.value.take(3) +
                favoritePlaylistSeeds(2) +
                artistSeeds(UserLibrary.favorites.value, UserLibrary.recents.value, 1, 1).take(2),
            limit = 5,
        )
        val hotSeeds = if (intentSeeds.isEmpty()) hotSearch(context, targets) else emptyList()
        val seeds = intentSeeds.ifEmpty { hotSeeds.take(3) }
        val candidates = searchSongsBySeeds(context, targets, seeds).toMutableList()
        val excluded = captureKnownSongs().invoke()
        var result = withContext(Dispatchers.Default) { diversifySongs(candidates, excluded, CARD_LIMIT, perArtist = 1) }
        if (result.size < CARD_LIMIT) {
            val seedKeys = seeds.mapTo(hashSetOf(), ::searchSeedKey)
            val fallbackPool = if (intentSeeds.isEmpty()) {
                hotSeeds.drop(3)
            } else {
                hotSearch(context, targets)
            }
            val fallbackSeeds = distinctSearchSeeds(
                fallbackPool.filterNot { searchSeedKey(it) in seedKeys },
                limit = 3,
            )
            if (fallbackSeeds.isNotEmpty()) {
                candidates += searchSongsBySeeds(context, targets, fallbackSeeds)
                result = withContext(Dispatchers.Default) { diversifySongs(candidates, excluded, CARD_LIMIT, perArtist = 1) }
            }
        }
        return result
    }

    /** 搜索页歌单猜你喜欢：搜索历史/收藏歌单驱动，热门歌单仅用于补足。 */
    suspend fun searchPlaylists(context: Context, sources: List<String>): List<OnlinePlaylist> {
        val targets = validSources(sources)
        val seeds = (
            UserLibrary.searchHistory.value.take(3) +
                favoritePlaylistSeeds(3)
            ).filter(String::isNotBlank).distinct().take(5)
        return fillCollectionCards(searchPlaylistsBySeeds(context, targets, seeds), books = false) {
            hotPlaylists(context, targets, page = 2)
        }
    }

    /** 搜索页听书猜你喜欢：优先找最近收听专辑的同类结果，专区目录负责冷启动。 */
    suspend fun searchAudiobooks(context: Context): List<OnlinePlaylist> {
        val recentAlbums = bookAlbumSeeds(3)
        val searched = recentAlbums.flatMap { seed ->
            recoverOr(emptyList()) { KwBookApi.search(seed, 1).items }
        }
        return fillCollectionCards(searched, books = true) {
            val sections = recoverOr(emptyList()) { KwBookApi.homeSections(context) }
            roundRobinDistinct(sections.map { it.items.filter(OnlinePlaylist::isBookAlbum) }, CARD_LIMIT, ::collectionCardKey)
        }
    }

    internal fun peekDiscoverPlaylists(): FeaturedPlaylistsSnapshot? = OnlineCache.peek(DISCOVER_PLAYLISTS_KEY)

    private fun playlistPreferences(context: Context) =
        context.getSharedPreferences("discover_playlists", Context.MODE_PRIVATE)

    private fun hiddenPlaylists(context: Context) = playlistPreferences(context).getStringSet("hidden", null).orEmpty()

    internal suspend fun discoverPlaylists(
        context: Context,
        refresh: Boolean = false,
        onCached: (FeaturedPlaylistsSnapshot) -> Unit = {},
    ): FeaturedPlaylistsSnapshot {
        // 先应用本机负反馈，避免旧磁盘快照在首帧闪回被隐藏的歌单。
        val hidden = withContext(Dispatchers.IO) { hiddenPlaylists(context) }
        OnlineCache.hydrate(context, DISCOVER_PLAYLISTS_KEY, featuredPlaylistsCodec)?.let { cached ->
            val filtered = cached.without(hidden)
            if (filtered !== cached) OnlineCache.replaceIfSame(DISCOVER_PLAYLISTS_KEY, cached, filtered)
        }
        val day = today()
        return OnlineCache.refreshPage(
            context, DISCOVER_PLAYLISTS_KEY, DISCOVER_PLAYLIST_TTL_MS, featuredPlaylistsCodec,
            force = refresh, onCached = onCached, acceptCached = { it.day == day && it.items.isNotEmpty() },
            cacheResult = { it.items.isNotEmpty() },
        ) {
            val previous = peekDiscoverPlaylists()
            val profile = playlistInterests(day)
            val seen = previous?.items.orEmpty().take(CARD_LIMIT).mapTo(hashSetOf()) { it.featuredId }
            val next = loadFeatured(context, profile, profile.queries(day), emptyList(), seen, refresh)
            // 冷启动连续筛空时仍能从当前游标继续，但不以空结果覆盖旧推荐。
            check(next.items.isNotEmpty() || (previous?.items.isNullOrEmpty() && next.hasMore))
            next
        }
    }

    private fun playlistInterests(day: Long): PlaylistInterests {
        val titles = UserLibrary.favoritePlaylists.value.filterNot(OnlinePlaylist::isBookAlbum).take(20).map { it.name } +
            UserLibrary.playlists.value.take(12).map { it.name } +
            UserLibrary.recentContainers.value.filter { it.kind == "playlist" }.take(6).map { it.name }
        // 原始播放历史含秒切曲目；短期兴趣只用已结算的有效行为。
        return PlaylistInterests(
            artistSeeds(UserLibrary.favorites.value, emptyList(), 3, 0, day, libraryAffinities(), MusicProfile(daily = true)),
            artistSeeds(emptyList(), emptyList(), 0, 0, profile = MusicProfile(daily = false)),
            titles, UserLibrary.searchHistory.value,
        )
    }

    private suspend fun loadFeatured(
        context: Context, profile: PlaylistInterests, queries: List<FeaturedQuery>,
        previous: List<OnlinePlaylist>, seen: Set<String>, refresh: Boolean,
    ): FeaturedPlaylistsSnapshot {
        val excluded = UserLibrary.favoritePlaylists.value.mapTo(hashSetOf()) { it.featuredId } + hiddenPlaylists(context)
        return profile.fetchWindow(queries, previous, excluded, seen) { (source, term, page) ->
            refreshShared(baseKey("featured", source, term, page), BASE_TTL_MS, refresh) {
                if (term.isEmpty()) {
                    val sort = if (source == "mg") "recommend" else "hot"
                    OnlineRepository.playlists(context, source, sort, "", page, background = true)
                } else OnlineRepository.songlistSearch(context, source, term, page, background = true)
            }
        }
    }

    internal suspend fun PlaylistInterests.fetchWindow(
        queries: List<FeaturedQuery>, previous: List<OnlinePlaylist>, excluded: Set<String>,
        seen: Set<String>, fetch: suspend (FeaturedQuery) -> PlaylistPage,
    ): FeaturedPlaylistsSnapshot {
        val loaded = previous.mapTo(hashSetOf()) { it.featuredId }
        var pending = queries
        val failed = mutableListOf<FeaturedQuery>()
        var pool = emptyList<OnlinePlaylist>()
        // 每个来源最多自动跨过一页。失败来源留在原页，下一次手势再重试。
        for (round in 0..1) {
            val replies = parallel(pending) { query ->
                val response = fetch(query)
                check(response.page == query.page)
                listOf(query to response)
            }.flatten()
            check(round > 0 || replies.isNotEmpty())
            pending.filterTo(failed) { query -> replies.none { it.first == query } }
            pending = replies.mapNotNull { (query, response) ->
                query.advance(response, response.list.count { it.featuredId !in loaded })
            }
            pool = rank(replies.map { it.first to it.second.list }, excluded, previous, seen)
            if (pool.isNotEmpty() || pending.isEmpty()) break
            if (round == 0) replies.forEach { (_, response) -> response.list.mapTo(loaded) { it.featuredId } }
        }
        return FeaturedPlaylistsSnapshot(previous, 0, true, pool, pending + failed).nextWindow()
    }

    internal suspend fun moreDiscoverPlaylists(context: Context, previous: FeaturedPlaylistsSnapshot) =
        withContext(Dispatchers.IO) {
            if (!previous.hasMore) return@withContext previous
            val next = if (previous.reserve.isNotEmpty()) previous.nextWindow() else {
                loadFeatured(context, playlistInterests(previous.day), previous.queries,
                    previous.items, emptySet(), false).copy(page = previous.page + 1, day = previous.day)
            }
            updateFeaturedWindow(previous, next)
        }

    private fun updateFeaturedWindow(previous: FeaturedPlaylistsSnapshot, next: FeaturedPlaylistsSnapshot) =
        if (OnlineCache.replaceIfSame(DISCOVER_PLAYLISTS_KEY, previous, next)) next
        else peekDiscoverPlaylists() ?: next

    internal suspend fun shuffleDiscoverPlaylists(context: Context, previous: FeaturedPlaylistsSnapshot): FeaturedPlaylistsSnapshot {
        if (previous.items.size + previous.reserve.size <= CARD_LIMIT) {
            beginDiscoveryRefresh()
            return discoverPlaylists(context, refresh = true)
        }
        // 换批只改变本次浏览顺序，不能续期网络缓存或把全部翻页数据写回磁盘。
        return updateFeaturedWindow(previous, previous.rotate())
    }

    internal suspend fun hideDiscoverPlaylist(
        context: Context, previous: FeaturedPlaylistsSnapshot, playlist: OnlinePlaylist,
    ) = withContext(Dispatchers.IO) {
        val hidden = hiddenPlaylists(context) + playlist.featuredId
        playlistPreferences(context).edit().putStringSet("hidden", hidden).apply()
        val current = peekDiscoverPlaylists() ?: previous
        updateFeaturedWindow(current, current.without(hidden))
    }

    fun peekDiscoverAudiobooks(): List<OnlinePlaylist>? = OnlineCache.peek(DISCOVER_BOOKS_KEY)

    /** 各偏好、榜单和专区独立返回，按既定配额一次性展示。 */
    suspend fun discoverAudiobooks(
        context: Context,
        refresh: Boolean = false,
        onCached: (List<OnlinePlaylist>) -> Unit = {},
    ): List<OnlinePlaylist> = OnlineCache.refreshPage(
        context, DISCOVER_BOOKS_KEY, DISCOVER_BOOK_TTL_MS, playlistListCodec,
        force = refresh, onCached = onCached,
    ) {
        coroutineScope {
            val profile = BookRecommendations()
            val seen = visibleDiscoverBooks(peekDiscoverAudiobooks().orEmpty()).mapTo(hashSetOf()) { it.id }
            fun lookup(key: String, load: suspend () -> List<OnlinePlaylist>) = async {
                recoverOr(emptyList()) {
                    refreshShared(key, BASE_TTL_MS, refresh, cancelWhenUnobserved = true, load = load)
                }
            }
            val searches = profile.seeds.map { seed ->
                lookup(baseKey("book-search", seed, 1)) { KwBookApi.search(seed, 1).items }
            }
            val ranked = lookup(baseKey("book-rank", "13", "27", 1)) { KwBookApi.rank("13", "27", 1).items }
            val sections = async { recoverOr(emptyList()) { KwBookApi.homeSections(context, refresh) } }
            profile.mixBookCandidates(searches, ranked, sections, seen)
        }
    }

    internal suspend fun BookRecommendations.mixBookCandidates(
        searches: List<Deferred<List<OnlinePlaylist>>>,
        ranked: Deferred<List<OnlinePlaylist>>,
        sections: Deferred<List<KwBookApi.BookSection>>,
        seen: Set<String>,
    ): List<OnlinePlaylist> {
        val requests = searches + listOf(ranked, sections)
        suspend fun <T> Deferred<T>.ready() = if (isCompleted) await() else null
        suspend fun mix(useCache: Boolean = false): List<OnlinePlaylist> {
            val rows = sections.ready() ?: if (useCache) {
                OnlineCache.peek<List<KwBookApi.BookSection>>(KwBookApi.HOME_SECTIONS_KEY)
            } else null
            return select(
                searches.mapNotNull { it.ready() }, ranked.ready().orEmpty(), rows.orEmpty().map { it.items },
                seen, CARD_LIMIT * 3 + KwBookAvailability.exclusions.value.size,
            )
        }

        while (true) {
            val pending = requests.filterNot { it.isCompleted }
            if (pending.isEmpty()) return mix()
            // 从首次凑齐六本可展示的不同作品起计时。后续回包不重置期限，也不改变偏好顺序。
            if (pending.size < requests.size && visibleDiscoverBooks(mix()).size == CARD_LIMIT) {
                withTimeoutOrNull(BOOK_MIX_GRACE_MS) { pending.awaitAll() }
                val result = mix(useCache = true)
                pending.forEach { it.cancel() }
                return result
            }
            awaitFirst<Unit> { pending.forEach { request -> request.onAwait { } } }
        }
    }

    fun peekNewSongs(): List<OnlineSong>? = OnlineCache.peek(DISCOVER_NEW_SONGS_KEY)

    /** 发现页新歌：与推荐回退共用酷我榜单基础请求，返回和原 list.take(30) 一致。 */
    suspend fun newSongs(
        context: Context,
        refresh: Boolean = false,
        onCached: (List<OnlineSong>) -> Unit = {},
    ): List<OnlineSong> = OnlineCache.refreshPage(
        context, DISCOVER_NEW_SONGS_KEY, DISCOVER_SONG_TTL_MS, songListCodec,
        force = refresh, onCached = onCached,
    ) {
        recoverOr(emptyList()) { cachedBoardPage(context, "kw", "17", 1, refresh).list.take(SONG_LIMIT) }
    }

    /** 多平台实时热搜，按平台轮询交错，避免第一个平台垄断。 */
    suspend fun hotSearch(context: Context, sources: List<String>): List<String> {
        val groups = parallel(validSources(sources)) { source ->
            cachedSearch(baseKey("search-hot", source)) {
                recoverOr(emptyList()) {
                    OnlineRepository.hotSearch(context, source, background = true).take(10)
                }
            }
        }
        return roundRobinDistinct(groups, CARD_LIMIT) { normalize(it) }
    }

    /** 多平台真实热门歌单，聚合视图不再伪装成单平台数据。 */
    suspend fun hotPlaylists(context: Context, sources: List<String>, page: Int = 1): List<OnlinePlaylist> {
        val groups = parallel(validSources(sources)) { source ->
            OnlineRepository.playlists(context, source, "hot", "", page, background = true).list
                .filterNot(OnlinePlaylist::isBookAlbum)
        }
        return roundRobinDistinct(groups, CARD_LIMIT, ::collectionCardKey)
    }

    /** 歌手结果按偏好顺序轮询，各首检索结果都可参与最终选曲。 */
    private suspend fun loadArtistCandidates(
        artistSeeds: List<String>,
        orderSeed: Long,
        search: suspend (String) -> List<OnlineSong>,
    ): List<OnlineSong> {
        val groups = parallel(artistSeeds) { seed ->
            val artist = SourceResolver.recordingTextKey(seed)
            search(seed).filter { song ->
                SourceResolver.splitArtists(song.singer).any { SourceResolver.recordingTextKey(it) == artist }
            }.shuffleCandidates(orderSeed, seed)
        }
        return roundRobinDistinct(groups, groups.sumOf { it.size }, OnlineSong::uid)
    }

    /** 猜你喜欢先并发准备 daily 与歌手候选；确定候选即使不扣 daily 也不足时，提前并发回退榜。 */
    internal suspend fun buildGuessSongs(
        known: suspend () -> RecordingIndex,
        fallbackBoards: List<String>,
        daily: suspend () -> List<OnlineSong>,
        artist: suspend (Long) -> List<OnlineSong>,
        board: suspend (String) -> List<OnlineSong>,
        day: Long,
        previous: List<OnlineSong> = emptyList(),
        profile: MusicProfile = MusicProfile(daily = false),
    ): List<OnlineSong> = coroutineScope {
        val shown = previous.takeIf { it.isNotEmpty() }?.let { RecordingIndex(it.asSequence()) }
        val orderSeed = previous.fold(day) { seed, song -> seed * 31 + song.uid.hashCode() }
        val artistCandidates = async { profile.rank(artist(orderSeed)) }
        val dailyCandidates = async { daily() }
        val excluded = known()
        val prefetchedFallback = async {
            val selection = SongSelection(excluded, SONG_LIMIT)
            selection.add(artistCandidates.await(), PERSONALIZED_ARTIST_LIMIT, shown)
            if (selection.songs.size < SONG_LIMIT) loadFallbackCandidates(fallbackBoards, orderSeed, board) else null
        }
        val dailySongs = dailyCandidates.await()
        selectMusic(artistCandidates.await(), SongSelection(excluded, SONG_LIMIT, dailySongs), shown) {
            profile.rank(prefetchedFallback.await() ?: loadFallbackCandidates(fallbackBoards, orderSeed, board))
        }
    }

    private suspend fun loadFallbackCandidates(
        fallbackBoards: List<String>,
        orderSeed: Long,
        board: suspend (String) -> List<OnlineSong>,
    ): List<OnlineSong> = parallel(fallbackBoards) { boardId ->
        board(boardId).shuffleCandidates(orderSeed, boardId)
    }.flatten()

    internal suspend fun buildMusicCandidates(
        artistSeeds: List<String>,
        fallbackBoards: List<String>,
        known: suspend () -> RecordingIndex,
        search: suspend (String) -> List<OnlineSong>,
        board: suspend (String) -> List<OnlineSong>,
        day: Long,
        retained: List<OnlineSong> = emptyList(),
        profile: MusicProfile = MusicProfile(daily = true),
    ): List<OnlineSong> {
        val artistCandidates = profile.rank(loadArtistCandidates(artistSeeds, day, search))
        val selection = SongSelection(known(), SONG_LIMIT, retained = retained)
        return selectMusic(artistCandidates, selection) { profile.rank(loadFallbackCandidates(fallbackBoards, day, board)) }
    }

    private suspend fun selectMusic(
        artistCandidates: List<OnlineSong>,
        selection: SongSelection,
        previous: RecordingIndex? = null,
        loadBoards: suspend () -> List<OnlineSong>,
    ): List<OnlineSong> {
        selection.add(artistCandidates, PERSONALIZED_ARTIST_LIMIT, previous)
        if (selection.songs.size == SONG_LIMIT) return selection.songs
        val boardCandidates = loadBoards()
        selection.add(boardCandidates, 2, previous)
        if (previous != null) {
            selection.add(artistCandidates, PERSONALIZED_ARTIST_LIMIT)
            selection.add(boardCandidates, 2)
        }
        return selection.songs
    }

    private fun List<OnlineSong>.shuffleCandidates(orderSeed: Long, group: String): List<OnlineSong> =
        shuffled(Random(orderSeed xor group.hashCode().toLong()))

    /**
     * 推荐结果和同参基础查询共用的 single-flight。
     *
     * force 刷新在显式代次内只给外层结果增加版本 key；真正的网络 load 始终通过稳定 key
     * 再走一次 OnlineCache.refresh，因此正常请求、同代次请求和重叠代次请求都能复用同一
     * 在途任务。空/失败/取消由 OnlineCache.refresh 原样保护，不手工回填或更新 TTL。
     */
    internal suspend fun <T : Any> refreshShared(
        key: String,
        ttlMs: Long,
        refresh: Boolean,
        cancelWhenUnobserved: Boolean = false,
        load: suspend () -> T,
    ): T {
        val cacheResult: (T) -> Boolean = {
            when (it) {
                is SongPage -> it.list.isNotEmpty()
                is PlaylistPage -> it.rawCount > 0
                else -> true
            }
        }
        suspend fun base(ttl: Long) = OnlineCache.refresh(
            key, ttl, cancelWhenUnobserved = cancelWhenUnobserved, cacheResult = cacheResult, load = load,
        )
        if (!refresh) return base(ttlMs)
        val generation = synchronized(refreshLock) { discoveryRefreshGeneration }
        if (generation == null) return base(-1L)

        val generationKey = "$key.refresh.$generation"
        // 可撤销请求必须在基础层登记等待者，直接 await 已有任务会漏计，导致其他页面被误取消。
        val pending = if (cancelWhenUnobserved) null else OnlineCache.pendingRefresh<T>(key)
        return OnlineCache.refresh(generationKey, ttlMs, cancelWhenUnobserved = cancelWhenUnobserved, cacheResult = cacheResult) {
            pending?.await() ?: base(-1L)
        }
    }

    private suspend fun searchSongsBySeeds(
        context: Context,
        sources: List<String>,
        seeds: List<String>,
    ): List<OnlineSong> {
        if (seeds.isEmpty()) return emptyList()
        val requests = seeds.mapIndexed { index, seed -> sources[index % sources.size] to seed }
        return parallel(requests) { (source, seed) ->
            cachedSearch(baseKey("search-song", source, seed, 1, 20)) {
                recoverOr(emptyList()) {
                    OnlineRepository.search(context, source, seed, 1, 20, background = true).list
                }
            }
        }.flatten()
    }

    private suspend fun searchPlaylistsBySeeds(
        context: Context,
        sources: List<String>,
        seeds: List<String>,
    ): List<OnlinePlaylist> {
        if (seeds.isEmpty()) return emptyList()
        val requests = seeds.mapIndexed { index, seed -> sources[index % sources.size] to seed }
        return parallel(requests) { (source, seed) ->
            OnlineRepository.songlistSearch(context, source, seed, 1, background = true).list
        }.flatten()
    }

    private suspend fun cachedSongSearch(
        context: Context,
        source: String,
        text: String,
        page: Int,
        limit: Int,
        refresh: Boolean,
    ): List<OnlineSong> = refreshShared(baseKey("song-search", source, text, page, limit), BASE_TTL_MS, refresh) {
        OnlineRepository.search(context, source, text, page, limit, background = true).list
    }

    private suspend fun cachedBoardPage(
        context: Context,
        source: String,
        boardId: String,
        page: Int,
        refresh: Boolean,
    ): SongPage = refreshShared(baseKey("board-songs", source, boardId, page), BASE_TTL_MS, refresh) {
        OnlineRepository.boardSongs(context, source, boardId, page, background = true)
    }

    private suspend fun <I, O> parallel(inputs: List<I>, block: suspend (I) -> List<O>): List<List<O>> =
        supervisorScope {
            inputs.map { input -> async { recoverOr(emptyList()) { block(input) } } }.awaitAll()
        }

    private suspend fun <T> recoverOr(default: T, block: suspend () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        default
    }

    /** 清空缓存时撤销在途查询。页面没有其它等待者时停止请求，避免切换搜索范围后继续拉取。 */
    internal suspend fun <T> cachedSearch(key: String, load: suspend () -> List<T>): List<T> =
        OnlineCache.refresh(key, BASE_TTL_MS, cancelWhenUnobserved = true, load = load)

    private fun validSources(sources: List<String>): List<String> =
        sources.filter { it in PlatformSource.musicIds }.distinct().ifEmpty { listOf(PlatformSource.Kuwo.id) }

    private fun captureKnownSongs(): suspend () -> RecordingIndex {
        val favorites = UserLibrary.favorites.value
        val recents = UserLibrary.recents.value
        return { withContext(Dispatchers.Default) { knownRecordings.capture(favorites, recents) } }
    }

    private fun favoritePlaylistSeeds(limit: Int): List<String> =
        UserLibrary.favoritePlaylists.value.asSequence().filterNot(OnlinePlaylist::isBookAlbum)
            .map(OnlinePlaylist::name).take(limit).toList()

    private fun bookAlbumSeeds(limit: Int): List<String> =
        sequenceOf(UserLibrary.recents.value, UserLibrary.favorites.value).flatten()
            .filter(OnlineSong::isBookChapter)
            .map { it.albumName.trim() }
            .filter(String::isNotBlank)
            .distinct()
            .take(limit)
            .toList()

    private fun distinctSearchSeeds(values: Iterable<String>, limit: Int): List<String> {
        if (limit <= 0) return emptyList()
        val seen = HashSet<String>()
        return values.asSequence()
            .map(String::trim)
            .filter { it.isNotBlank() && seen.add(searchSeedKey(it)) }
            .take(limit)
            .toList()
    }

    private fun searchSeedKey(value: String): String = value.trim().lowercase(Locale.ROOT)

    private fun baseKey(kind: String, vararg parts: Any): String =
        "recommend.base.$kind.${parts.joinToString("\u001f")}"

    internal fun diversifySongs(
        candidates: List<OnlineSong>,
        excluded: RecordingIndex,
        limit: Int,
        perArtist: Int = 2,
    ): List<OnlineSong> {
        val selection = SongSelection(excluded, limit)
        for (artistLimit in perArtist..maxOf(perArtist, 2)) {
            selection.add(candidates, artistLimit)
        }
        return selection.songs
    }

    private class SongSelection(
        private val excluded: RecordingIndex,
        private val limit: Int,
        blocked: List<OnlineSong> = emptyList(),
        retained: List<OnlineSong> = emptyList(),
        private val blockedUids: Set<String> = emptySet(),
    ) {
        val songs = ArrayList<OnlineSong>(limit).apply { addAll(retained) }
        private val used = RecordingIndex(sequenceOf(blocked, retained).flatten())
        private val artistCounts = retained.groupingBy(::primaryArtist).eachCount().toMutableMap()

        private fun primaryArtist(song: OnlineSong) =
            SourceResolver.recordingTextKey(SourceResolver.splitArtists(song.singer).first())

        /** 是否还有因本批容量或歌手上限而留给下一批的候选。 */
        fun add(candidates: List<OnlineSong>, perArtist: Int, previous: RecordingIndex? = null): Boolean {
            var deferred = false
            for (song in candidates) {
                if (songs.size == limit) return true
                if (song.isBookChapter || (blockedUids.isNotEmpty() && song.audioUid in blockedUids)) continue
                val title = SourceResolver.recordingTextKey(song.name)
                if (excluded.contains(song, title) || used.contains(song, title) ||
                    previous?.contains(song, title) == true
                ) continue
                val artist = primaryArtist(song)
                val count = artistCounts[artist] ?: 0
                if (count >= perArtist) {
                    deferred = true
                    continue
                }
                used.add(song, title)
                artistCounts[artist] = count + 1
                songs += song
            }
            return deferred
        }
    }

    /** 收藏快照按引用复用。缓存可以随 GC 回收，最近播放变化时无需失效收藏索引。 */
    internal class KnownRecordings {
        private var cached: Pair<WeakReference<List<OnlineSong>>, WeakReference<RecordingIndex>>? = null

        @Synchronized
        fun capture(favorites: List<OnlineSong>, recents: List<OnlineSong>): RecordingIndex {
            val index = cached?.takeIf { it.first.get() === favorites }?.second?.get()
                ?: RecordingIndex(favorites.musicEntries()).also { cached = WeakReference(favorites) to WeakReference(it) }
            return RecordingIndex(recents.musicEntries(), index)
        }
    }

    internal class RecordingIndex(
        initial: Sequence<OnlineSong> = emptySequence(),
        private val favorites: RecordingIndex? = null,
    ) {
        private val uids = HashSet<String>()
        private val byTitle = HashMap<String, MutableList<OnlineSong>>()

        init {
            initial.forEach { add(it, SourceResolver.recordingTextKey(it.name)) }
        }

        fun contains(song: OnlineSong, title: String): Boolean = song.uid in uids ||
            favorites?.contains(song, title) == true ||
            byTitle[title]?.any { SourceResolver.alternativeScore(it, song) != null } == true

        fun add(song: OnlineSong, title: String) {
            uids += song.uid
            if (title.isNotEmpty()) byTitle.getOrPut(title, ::ArrayList).add(song)
        }
    }

    internal suspend fun fillCollectionCards(
        primary: List<OnlinePlaylist>,
        books: Boolean,
        loadFallback: suspend () -> List<OnlinePlaylist>,
    ): List<OnlinePlaylist> {
        val selected = LinkedHashMap<String, OnlinePlaylist>(CARD_LIMIT)
        fun add(candidates: List<OnlinePlaylist>) {
            for (item in candidates) {
                if (item.isBookAlbum != books) continue
                selected.putIfAbsent(collectionCardKey(item), item)
                if (selected.size == CARD_LIMIT) return
            }
        }
        add(primary)
        if (selected.size < CARD_LIMIT) add(loadFallback())
        return selected.values.toList()
    }

    private fun collectionCardKey(item: OnlinePlaylist): String =
        if (item.isBookAlbum) item.id else "${item.source}_${item.id}"

    private fun libraryAffinities() = buildList {
        UserLibrary.favoriteArtists.value.take(20).forEach { add(it.name to 2.0) }
        UserLibrary.favoriteAlbums.value.take(20).forEach { add(it.artist to 0.75) }
        UserLibrary.playlists.value.asSequence().take(6)
            .flatMap { playlist -> playlist.songs.asSequence().filterNot(OnlineSong::isBookChapter).take(12) }
            .distinctBy(OnlineSong::uid)
            .forEach { add(it.singer to 0.15) }
    }

    private fun discoveryArtistSeeds(favoriteWeight: Int, recentWeight: Int, day: Long, profile: MusicProfile): List<String> {
        return artistSeeds(
            UserLibrary.favorites.value,
            UserLibrary.recents.value,
            favoriteWeight,
            recentWeight,
            day,
            libraryAffinities(),
            profile,
        )
    }

    internal fun artistSeeds(
        favorites: List<OnlineSong>,
        recents: List<OnlineSong>,
        favoriteWeight: Int,
        recentWeight: Int,
        day: Long? = null,
        affinities: List<Pair<String, Double>> = emptyList(),
        profile: MusicProfile? = null,
    ): List<String> {
        val names = HashMap<String, String>()
        val scores = linkedMapOf<String, Double>()
        fun add(credit: String, weight: Double) {
            if (weight <= 0.0) return
            val seen = HashSet<String>()
            for (name in SourceResolver.splitArtists(credit)) {
                val key = SourceResolver.recordingTextKey(name)
                if (key.isBlank() || key in SourceResolver.unknownArtists || !seen.add(key)) continue
                names.putIfAbsent(key, name)
                scores[key] = (scores[key] ?: 0.0) + weight
            }
        }
        favorites.musicEntries().take(80).forEachIndexed { index, song -> add(song.singer, favoriteWeight * 0.5.pow(index / 60.0)) }
        recents.musicEntries().take(40).forEachIndexed { index, song -> add(song.singer, recentWeight * 0.5.pow(index / 10.0)) }
        affinities.forEach { (credit, weight) -> add(credit, favoriteWeight * weight) }
        profile?.adjustSeeds(scores, names)
        val ranked = scores.entries.sortedByDescending { it.value }.map { names.getValue(it.key) }
        if (day == null || ranked.size <= 4) return ranked.take(4)
        // 保留前三位主要偏好，第四次查询在接下来五位中按天轮换。
        val exploration = ranked.drop(3).take(5)
        return ranked.take(3) + exploration[Math.floorMod(day, exploration.size.toLong()).toInt()]
    }

    private fun List<OnlineSong>.musicEntries() = asSequence().filterNot(OnlineSong::isBookChapter)

    private fun normalize(value: String): String =
        value.lowercase().replace(Regex("[\\s'\\.,，&\"、()（）`~\\-<>|\\[\\]!！/]"), "")
}

internal fun <T, K> roundRobinDistinct(groups: List<List<T>>, limit: Int, key: (T) -> K): List<T> {
    if (limit <= 0 || groups.isEmpty()) return emptyList()
    val result = ArrayList<T>(limit)
    val seen = HashSet<K>()
    val maxSize = groups.maxOfOrNull { it.size } ?: 0
    for (index in 0 until maxSize) {
        for (group in groups) {
            val item = group.getOrNull(index) ?: continue
            if (seen.add(key(item))) result += item
            if (result.size >= limit) return result
        }
    }
    return result
}
