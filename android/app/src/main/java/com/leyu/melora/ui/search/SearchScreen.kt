package com.leyu.melora.ui.search

import com.leyu.melora.ui.common.submitLibraryWrite
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.DetailPageHost
import com.leyu.melora.ui.common.findPlaylistDetail
import com.leyu.melora.ui.common.playlistDetailSaver
import com.leyu.melora.ui.common.rememberFastScrollToTop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.catalogMessage
import com.leyu.melora.playback.sdk.KwBookAvailability
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.Recommender
import com.leyu.melora.playback.sdk.playlistListCodec
import com.leyu.melora.playback.sdk.songListCodec
import com.leyu.melora.playback.sdk.wordListCodec
import com.leyu.melora.ui.common.LocalChromeTopInset
import com.leyu.melora.ui.common.PlaylistDetailContent
import com.leyu.melora.ui.common.SongMoreSheet
import com.leyu.melora.ui.common.chromeTitleHeight
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.WindowLayout
import com.leyu.melora.ui.theme.currentWindowLayout
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal val SearchPanelContentInset = 24.dp
private val SearchPanelInset = 16.dp
private val SearchPanelShape = RoundedCornerShape(20.dp)

private data class SearchPageRequest(val page: Int, val error: String? = null)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    category: SearchCategory,
    onCategoryChange: (SearchCategory) -> Unit,
    navigationIcon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    initialQuery: String = "",
    excludedKuwoBookId: String? = null,
    isDetail: Boolean = false,
) {
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    val platformId by MeloraSettings.searchPlatform.collectAsStateWithLifecycle()
    val selectedPlatform = if (category == SearchCategory.Audiobook) PlatformSource.Kuwo
        else PlatformSource.fromId(platformId) ?: PlatformSource.All
    var platformMenuExpanded by remember { mutableStateOf(false) }

    val queryState = rememberTextFieldState(initialText = initialQuery)
    var submitted by rememberSaveable { mutableStateOf(initialQuery) }
    val searchHistory by UserLibrary.searchHistory.collectAsStateWithLifecycle()

    val suggestionText = queryState.text.toString().trim().takeUnless { it == submitted }.orEmpty()
    var suggestions by remember(suggestionText, selectedPlatform, category) { mutableStateOf(emptyList<String>()) }
    val recommendationSources = selectedPlatform.searchSources
    val sourceKey = selectedPlatform.id
    val hotKey = searchHotKey(category, sourceKey)
    // 搜索意图改变后不能继续命中另一组热词/历史的推荐结果。
    val intentKey = remember(searchHistory) { searchIntentKey(searchHistory) }
    val songRecommendKey = searchRecommendationKey(SearchCategory.Song, sourceKey, intentKey)
    val playlistRecommendKey = searchRecommendationKey(SearchCategory.Playlist, sourceKey, intentKey)
    val hotPlaylistKey = searchHotPlaylistKey(sourceKey)
    var hotWords by remember(hotKey) { mutableStateOf(OnlineCache.peek<List<String>>(hotKey).orEmpty()) }
    var hotLoading by remember(hotKey) { mutableStateOf(hotWords.isEmpty()) }
    var recommendSongs by remember(songRecommendKey) { mutableStateOf(OnlineCache.peek<List<OnlineSong>>(songRecommendKey).orEmpty()) }
    var recommendLoading by remember(songRecommendKey) { mutableStateOf(recommendSongs.isEmpty()) }
    var recommendPlaylists by remember(playlistRecommendKey) {
        mutableStateOf(OnlineCache.peek<List<OnlinePlaylist>>(playlistRecommendKey).orEmpty())
    }
    var recommendBooks by remember {
        mutableStateOf(OnlineCache.peek<List<OnlinePlaylist>>(SEARCH_BOOK_RECOMMENDATION_KEY).orEmpty())
    }
    var hotPlaylists by remember(hotPlaylistKey) {
        mutableStateOf(OnlineCache.peek<List<OnlinePlaylist>>(hotPlaylistKey).orEmpty())
    }
    var hotPlaylistsLoading by remember(hotPlaylistKey) { mutableStateOf(hotPlaylists.isEmpty()) }
    var openedPlaylist by rememberSaveable(stateSaver = playlistDetailSaver { target ->
        if (target.isBookAlbum) recommendBooks.findPlaylistDetail(target)
        else recommendPlaylists.findPlaylistDetail(target) ?: hotPlaylists.findPlaylistDetail(target)
    }) { mutableStateOf<OnlinePlaylist?>(null) }
    var moreSong by remember { mutableStateOf<OnlineSong?>(null) }

    val queryEmpty = queryState.text.isBlank()
    // 键盘删除、剪切和清除按钮使用同一个空查询状态。重新输入仍需显式提交。
    LaunchedEffect(queryEmpty) { if (queryEmpty) submitted = "" }
    val searching = !queryEmpty && submitted.isNotBlank()
    val searchKey = Triple(submitted, category, selectedPlatform)
    var results by remember(searchKey) { mutableStateOf(SearchResults()) }
    // 过滤发生在显示层，缓存与分页游标仍对应上游原始页。
    val exclusions by KwBookAvailability.exclusions.collectAsStateWithLifecycle()
    val visibleResults = remember(results, category, exclusions, excludedKuwoBookId) {
        if (category != SearchCategory.Audiobook) results
        else results.copy(playlists = KwBookAvailability.visible(results.playlists, exclusions, excludedKuwoBookId))
    }
    var request by remember(searchKey) { mutableStateOf<SearchPageRequest?>(SearchPageRequest(1)) }
    val idleListState = key(category, selectedPlatform) { rememberLazyListState() }
    val resultListState = key(searchKey) { rememberLazyListState() }
    val scrollToTop = rememberFastScrollToTop(if (searching) resultListState else idleListState)
    val favoriteUids by UserLibrary.favoriteUids.collectAsStateWithLifecycle()

    // 换词、换类和换平台会取消旧请求，失败请求保留页码供原位重试。
    val current = request
    LaunchedEffect(searchKey, current) {
        if (!searching || current == null || current.error != null) return@LaunchedEffect
        try {
            val onUpdate: ((SearchResults) -> Unit)? =
                if (category == SearchCategory.Song && selectedPlatform == PlatformSource.All && current.page == 1) {
                    { partial ->
                        if (request === current && !partial.isEmpty) results = partial.copy(hasMore = false)
                    }
                } else null
            val next = searchResultPage(context, category, selectedPlatform, submitted, current.page, onUpdate,
                sourcePages = results.nextSourcePages.takeIf { current.page > 1 })
            ensureActive()
            if (request !== current) return@LaunchedEffect
            results = results.withPage(next)
            request = null
        } catch (failure: Exception) {
            ensureActive()
            if (request === current) request = current.copy(error = failure.catalogMessage("搜索失败，请稍后重试"))
        }
    }

    // 空闲态先恢复热搜和推荐快照，再按有效期更新。
    LaunchedEffect(hotKey, searching) {
        if (searching) return@LaunchedEffect
        // 歌单分类不取热词：该区块直接展示真实热门歌单
        if (category == SearchCategory.Playlist) {
            hotLoading = false
            return@LaunchedEffect
        }
        hotLoading = hotWords.isEmpty()
        try {
            runCatchingCancellable {
                OnlineCache.refreshPage(
                    context, hotKey, SEARCH_HOT_TTL_MS, wordListCodec, cancelWhenUnobserved = true,
                    onCached = { if (it.isNotEmpty()) hotWords = it },
                ) {
                    if (category == SearchCategory.Audiobook) audiobookScenarioWords()
                    else Recommender.hotSearch(context, recommendationSources)
                }
            }.onSuccess { words ->
                if (words.isNotEmpty()) hotWords = words
                else if (category == SearchCategory.Audiobook && hotWords.isEmpty()) hotWords = DefaultAudiobookKeywords
            }
        } finally {
            hotLoading = false
        }
    }

    LaunchedEffect(category, songRecommendKey, searching) {
        if (searching || category != SearchCategory.Song) return@LaunchedEffect
        recommendLoading = recommendSongs.isEmpty()
        try {
            runCatchingCancellable {
                OnlineCache.refreshPage(
                    context, songRecommendKey, SEARCH_SONG_RECOMMENDATION_TTL_MS, songListCodec,
                    cancelWhenUnobserved = true,
                    onCached = { if (it.isNotEmpty()) recommendSongs = it },
                ) { Recommender.searchSongs(context, recommendationSources) }
            }.onSuccess { if (it.isNotEmpty()) recommendSongs = it }
        } finally {
            recommendLoading = false
        }
    }

    // 歌单分类猜你喜欢：搜索意图模型，与发现页精选歌单独立。
    LaunchedEffect(category, playlistRecommendKey, searching) {
        if (searching || category != SearchCategory.Playlist) return@LaunchedEffect
        runCatchingCancellable {
            OnlineCache.refreshPage(
                context, playlistRecommendKey, SEARCH_PLAYLIST_TTL_MS, playlistListCodec,
                cancelWhenUnobserved = true,
                onCached = { if (it.isNotEmpty()) recommendPlaylists = it },
            ) { Recommender.searchPlaylists(context, recommendationSources) }
        }.onSuccess { if (it.isNotEmpty()) recommendPlaylists = it }
    }

    // 听书分类猜你喜欢：最近收听专辑相似项，专区目录负责冷启动。
    LaunchedEffect(category, searching) {
        if (searching || category != SearchCategory.Audiobook) return@LaunchedEffect
        runCatchingCancellable {
            OnlineCache.refreshPage(
                context, SEARCH_BOOK_RECOMMENDATION_KEY, SEARCH_BOOK_RECOMMENDATION_TTL_MS, playlistListCodec,
                cancelWhenUnobserved = true,
                onCached = { if (it.isNotEmpty()) recommendBooks = it },
            ) { Recommender.searchAudiobooks(context) }
        }.onSuccess { if (it.isNotEmpty()) recommendBooks = it }
    }

    // 歌单分类空闲态：拉平台真实热门歌单。
    LaunchedEffect(category, hotPlaylistKey, searching) {
        if (searching || category != SearchCategory.Playlist) return@LaunchedEffect
        hotPlaylistsLoading = hotPlaylists.isEmpty()
        try {
            runCatchingCancellable {
                OnlineCache.refreshPage(
                    context, hotPlaylistKey, SEARCH_PLAYLIST_TTL_MS, playlistListCodec,
                    cancelWhenUnobserved = true,
                    onCached = { if (it.isNotEmpty()) hotPlaylists = it },
                ) { Recommender.hotPlaylists(context, recommendationSources) }
            }.onSuccess { if (it.isNotEmpty()) hotPlaylists = it }
        } finally {
            hotPlaylistsLoading = false
        }
    }

    // 与输入、分类和来源绑定，切换后马上移除旧联想。
    LaunchedEffect(suggestionText, selectedPlatform, category) {
        if (suggestionText.isEmpty()) return@LaunchedEffect
        delay(280)
        suggestions = runCatchingCancellable {
            searchSuggestions(context, category, selectedPlatform, suggestionText) { suggestions = it }
        }.getOrDefault(emptyList())
    }

    fun submit(keyword: String) {
        val text = keyword.trim()
        if (text.isEmpty()) return
        submitLibraryWrite { UserLibrary.addSearchKeyword(text) }
        if (queryState.text.toString() != text) queryState.setTextAndPlaceCursorAtEnd(text)
        if (submitted == text) request = SearchPageRequest(1) else submitted = text
        keyboardController?.hide()
        focusManager.clearFocus()
    }

    DetailPageHost(
        target = openedPlaylist,
        modifier = modifier.fillMaxSize(),
        contentKey = { playlist -> "${playlist.source}_${playlist.id}_${playlist.isBookAlbum}" },
        detail = { playlist ->
            val selected = remember(visibleResults.playlists, playlist) {
                visibleResults.playlists.findPlaylistDetail(playlist) ?: playlist
            }
            PlaylistDetailContent(
                playlist = selected,
                onBack = { openedPlaylist = null },
                modifier = Modifier.fillMaxSize(),
            )
        },
        content = {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val window = currentWindowLayout()
                val density = LocalDensity.current
                val scale = density.fontScale.coerceAtLeast(1f)
                val panel = window.wideContent && maxWidth >= 600.dp
                // 扣除侧栏后的内容宽度决定分栏，大字号时保留可读的搜索和推荐列宽。
                val split = panel && window == WindowLayout.Expanded && maxWidth >= 760.dp + 268.dp * (scale - 1f)
                // 使用稳定的窗口方向，避免软键盘压缩高度时切换输入框位置。
                val size = LocalWindowInfo.current.containerSize
                val landscape = size.width > size.height
                val inlineMinWidth = 340.dp + 230.dp * scale
                val safeDrawing = WindowInsets.safeDrawing
                val direction = LocalLayoutDirection.current
                val horizontalInset = with(density) {
                    (safeDrawing.getLeft(this, direction) + safeDrawing.getRight(this, direction)).toDp()
                }
                val inlineHeader = if (panel) maxWidth >= inlineMinWidth
                    else landscape && maxWidth - horizontalInset >= inlineMinWidth
                val titleHeight = chromeTitleHeight()
                val header: @Composable () -> Unit = {
                    SearchTopBar(
                        navigationIcon = navigationIcon,
                        selectedCategory = category,
                        onCategoryChange = onCategoryChange,
                        onTitleClick = scrollToTop,
                        inlineHeader = inlineHeader,
                        titleHeight = titleHeight,
                        panel = panel,
                        isDetail = isDetail,
                    ) {
                        SearchInputSection(
                            category = category,
                            queryState = queryState,
                            selectedPlatform = selectedPlatform,
                            platformMenuExpanded = platformMenuExpanded,
                            suggestions = suggestions,
                            onSubmit = { submit(it) },
                            onClear = { queryState.clearText() },
                            onPlatformMenuExpandedChange = { platformMenuExpanded = it },
                            onPlatformChange = { platform ->
                                MeloraSettings.updateSearchPlatform(platform.id)
                                platformMenuExpanded = false
                            },
                            panel = panel,
                        )
                    }
                }
                val body: @Composable () -> Unit = {
                    if (!searching) {
                        SearchIdleContent(
                            panel = panel,
                            split = split,
                            listState = idleListState,
                            category = category,
                            selectedPlatform = selectedPlatform,
                            searchHistory = searchHistory,
                            hotWords = hotWords,
                            hotLoading = hotLoading,
                            hotPlaylists = hotPlaylists,
                            hotPlaylistsLoading = hotPlaylistsLoading,
                            recommendSongs = recommendSongs,
                            recommendLoading = recommendLoading,
                            recommendedCollections = if (category == SearchCategory.Audiobook) {
                                KwBookAvailability.visible(recommendBooks, exclusions, excludedKuwoBookId)
                            } else recommendPlaylists,
                            favoriteUids = favoriteUids,
                            onSubmit = { submit(it) },
                            onOpenPlaylist = { openedPlaylist = it },
                            onMoreSong = { moreSong = it },
                            onPlaySong = { song ->
                                PlaybackController.playTrack(context, UiTrack.fromOnline(song))
                            },
                        )
                    } else {
                        SearchResultsContent(
                            listState = resultListState,
                            category = category,
                            submitted = submitted,
                            selectedPlatform = selectedPlatform,
                            results = visibleResults,
                            loading = request != null && request?.error == null,
                            error = request?.error,
                            favoriteUids = favoriteUids,
                            onLoadPage = {
                                val pending = request
                                if (pending?.error != null) request = pending.copy(error = null)
                                else if (pending == null && results.hasMore) request = SearchPageRequest(results.page + 1)
                            },
                            onOpenPlaylist = { openedPlaylist = it },
                            onMoreSong = { moreSong = it },
                            onPlaySong = { song ->
                                PlaybackController.playTrack(context, UiTrack.fromOnline(song))
                            },
                        )
                    }
                }
                ChromeScaffold(
                    expectedTopBarHeight = if (panel) 0.dp else searchExpectedTopBarHeight(
                        titleHeight = titleHeight,
                        suggestionsVisible = suggestions.isNotEmpty(),
                        inlineHeader = inlineHeader,
                    ),
                    topBar = { if (!panel) header() },
                ) {
                    if (panel) {
                        Column(
                            Modifier.fillMaxSize()
                                .padding(
                                    start = SearchPanelInset,
                                    end = SearchPanelInset,
                                    top = LocalChromeTopInset.current + 12.dp,
                                    bottom = SearchPanelInset,
                                )
                                .clip(SearchPanelShape)
                                .background(MeloraAppearance.card)
                                .then(
                                    if (MeloraAppearance.isEInk) Modifier.border(MeloraAppearance.cardBorder, SearchPanelShape)
                                    else Modifier,
                                ),
                        ) {
                            header()
                            HorizontalDivider(
                                Modifier.padding(horizontal = SearchPanelContentInset),
                                color = MeloraAppearance.divider,
                            )
                            Box(
                                Modifier.fillMaxWidth().weight(1f)
                                    .padding(
                                        horizontal = if (searching) SearchPanelContentInset else 0.dp,
                                    ),
                            ) {
                                CompositionLocalProvider(LocalChromeTopInset provides 0.dp, content = body)
                            }
                        }
                    } else {
                        Box(Modifier.fillMaxSize().padding(horizontal = SearchPanelInset)) { body() }
                    }
                }
            }
        },
    )

    moreSong?.let { song -> SongMoreSheet(song) { moreSong = null } }
}
