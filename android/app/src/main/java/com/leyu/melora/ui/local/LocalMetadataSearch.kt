package com.leyu.melora.ui.local

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.LyricParser
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.local.LocalSong
import com.leyu.melora.playback.sdk.CatalogMetadata
import com.leyu.melora.playback.sdk.CoverLoader
import com.leyu.melora.playback.sdk.OnlineLyric
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.SourceResolver
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.MeloraSheetList
import com.leyu.melora.ui.common.MeloraWaitingIndicator
import com.leyu.melora.ui.common.SongArtwork
import com.leyu.melora.ui.common.rememberOnlineSongCover
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.ui.common.sourceAliasDisplay
import com.leyu.melora.ui.search.SearchCategory
import com.leyu.melora.ui.search.searchResultPage
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class LocalSearchMetadata(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val year: Int = 0,
    val lyrics: String = "",
    val coverUrl: String = "",
)

private const val SearchLength = 200
private const val LookupTimeoutMs = 6_000L
private const val MaxLyricBytes = 256 * 1024

private data class MetadataSearchRequest(
    val keyword: String,
    val platform: PlatformSource = PlatformSource.All,
    val attempt: Int = 0,
)

private data class MetadataCandidate(
    val id: String,
    val title: String,
    val artist: String,
    val platform: PlatformSource?,
    val song: OnlineSong? = null,
    val cover: String? = null,
)

@Composable
internal fun LocalMetadataSearch(
    initialQuery: String,
    coverOnly: Boolean,
    localSong: LocalSong,
    onBack: () -> Unit,
    onApply: (LocalSearchMetadata) -> Unit,
) {
    val context = LocalContext.current
    val palette = currentMeloraSheetPalette()
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val input = rememberTextFieldState(initialText = initialQuery.take(SearchLength).trim())
    val listState = rememberLazyListState()
    var request by remember { mutableStateOf(MetadataSearchRequest(input.text.toString())) }
    var matches by remember { mutableStateOf(emptyList<MetadataCandidate>()) }
    var loading by remember { mutableStateOf(request.keyword.isNotBlank()) }
    var error by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<String?>(null) }
    var showProgress by remember { mutableStateOf(false) }

    fun submit(platform: PlatformSource = request.platform) {
        if (picking != null) return
        val keyword = input.text.toString().take(SearchLength).trim()
        if (keyword != request.keyword || platform != request.platform) matches = emptyList()
        request = MetadataSearchRequest(keyword, platform, request.attempt + 1)
        error = null
        loading = keyword.isNotEmpty()
        focus.clearFocus()
    }

    LaunchedEffect(request) {
        val query = request
        if (query.keyword.isBlank()) return@LaunchedEffect
        listState.requestScrollToItem(0)
        try {
            coroutineScope {
                // Android 目录的专辑查询只能确认同名专辑。歌曲候选继续从各平台的搜索结果中获取。
                val album = async {
                    if (coverOnly && query.platform in listOf(PlatformSource.All, PlatformSource.Netease)) {
                        withTimeoutOrNull(LookupTimeoutMs) {
                            CatalogMetadata.album(query.keyword, null)?.let { match ->
                                remoteCoverUrl(match.image)?.let {
                                    MetadataCandidate("album:${match.id ?: it}", query.keyword, match.artist,
                                        PlatformSource.Netease, cover = it)
                                }
                            }
                        }
                    } else null
                }
                val songs = runCatchingCancellable {
                    searchResultPage(context, SearchCategory.Song, query.platform, query.keyword, 1,
                        onUpdate = { page ->
                            if (request == query && page.songs.isNotEmpty()) matches = metadataCandidates(page.songs, coverOnly)
                        },
                        keepSongVersions = true,
                    ).songs
                }
                val albumMatch = album.await()
                if (request == query) {
                    val candidates = songs.getOrNull()?.let { metadataCandidates(it, coverOnly) } ?: matches
                    matches = candidates + listOfNotNull(albumMatch?.takeUnless { album -> candidates.any { it.cover == album.cover } })
                    if (songs.isFailure && matches.isEmpty()) error = "搜索失败，请检查网络后重试"
                }
            }
        } finally {
            if (request == query) loading = false
        }
    }

    fun choose(candidate: MetadataCandidate) {
        if (picking != null) return
        focus.clearFocus()
        error = null
        picking = candidate.id
        scope.launch {
            try {
                val selected = readMetadataCandidate(context, candidate, coverOnly)
                if (selected == null) error = "无法读取这张封面，可重试或选择其他封面"
                else onApply(selected)
            } finally {
                picking = null
            }
        }
    }

    LaunchedEffect(loading, picking) {
        showProgress = false
        if (loading || picking != null) {
            delay(300)
            showProgress = true
        }
    }
    val instruction = if (coverOnly) "选图后返回编辑" else "选择一个版本填入草稿"
    val status = when {
        picking != null && showProgress -> if (coverOnly) "正在读取封面…" else "正在读取歌曲资料…"
        error != null -> error.orEmpty()
        request.keyword.isBlank() -> "输入关键词开始搜索"
        loading -> if (showProgress) "正在搜索…" else instruction
        matches.isEmpty() -> if (coverOnly) "暂无封面，试试歌曲名或完整专辑名" else "暂无相关歌曲，试试其他关键词"
        else -> instruction
    }
    BoxWithConstraints(Modifier.fillMaxWidth().imePadding(), contentAlignment = Alignment.TopCenter) {
        val columns = if (coverOnly) ((minOf(maxWidth, 680.dp) - 28.dp) / 134.dp).toInt().coerceIn(2, 4) else 1
        val rows = remember(matches, columns) { matches.chunked(columns) }
        MeloraSheetList(
            modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().height(minOf(maxHeight, 560.dp))
                .testTag("local-metadata-search"),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (coverOnly) 10.dp else 4.dp),
            header = {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) {
                        Icon(MeloraIcons.Back, "返回编辑", tint = palette.textMain)
                    }
                    Text(if (coverOnly) "搜索封面" else "搜索歌曲信息", Modifier.weight(1f),
                        color = palette.textMain, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    MetadataSearchPlatform(request.platform, enabled = picking == null, onSelect = ::submit)
                }
                val hint = if (coverOnly) "歌曲名、歌手或专辑名" else "歌曲名或歌手"
                BasicTextField(
                    state = input,
                    enabled = picking == null,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = LocalTextStyle.current.copy(fontSize = 14.sp, color = palette.textMain),
                    cursorBrush = SolidColor(palette.brand),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    onKeyboardAction = { submit() },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        .semantics { contentDescription = hint }
                        .testTag("local-metadata-search-query"),
                    decorator = { field ->
                        Surface(shape = RoundedCornerShape(16.dp), color = palette.softFill, border = palette.cardBorder) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                    if (input.text.isEmpty()) Text(hint, color = palette.textSub, fontSize = 14.sp,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    field()
                                }
                                IconButton(onClick = { submit() }, enabled = picking == null && input.text.isNotBlank()) {
                                    Icon(MeloraIcons.Search, "搜索", tint = if (input.text.isNotBlank()) palette.brand else palette.textMuted)
                                }
                            }
                        }
                    },
                )
                MetadataSearchReference(localSong)
                Text(status, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                    color = palette.textSub, fontSize = 12.sp, lineHeight = 17.sp, minLines = 2)
            },
        ) {
            items(rows, key = { it.first().id }) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { candidate ->
                        MetadataSearchResult(candidate, coverOnly, showProgress && picking == candidate.id, picking == null,
                            Modifier.weight(1f), onClick = { choose(candidate) })
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun MetadataSearchReference(song: LocalSong) {
    val palette = currentMeloraSheetPalette()
    // 参考信息来自打开编辑器时的本地曲目，应用搜索结果后也不会被替换成候选曲。
    val track = listOf(song.title, song.artist).filter(String::isNotBlank).joinToString(" — ")
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 10.dp, end = 16.dp)
            .testTag("local-metadata-search-reference"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("本地歌曲", color = palette.textSub, fontSize = 11.sp, lineHeight = 15.sp)
            Text(track, color = palette.textMain, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        MetadataSearchDuration(song.durationMs.takeIf { it > 0L }?.div(1_000L))
    }
}

@Composable
private fun MetadataSearchDuration(seconds: Long?) {
    val label = seconds?.let { LocalSong.formatDuration(it) }
    Text(
        text = label ?: "—",
        modifier = Modifier.semantics { contentDescription = label?.let { "时长 $it" } ?: "时长未知" },
        color = currentMeloraSheetPalette().textSub,
        fontSize = 12.sp,
        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
        maxLines = 1,
        softWrap = false,
    )
}

@Composable
private fun MetadataSearchPlatform(
    selected: PlatformSource,
    enabled: Boolean,
    onSelect: (PlatformSource) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val palette = currentMeloraSheetPalette()
    Box {
        val label = sourceAliasDisplay(selected.id, selected.label)
        TextButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)
            .semantics { contentDescription = "搜索平台 $label" }) {
            Text(label, color = palette.textSub,
                fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            (listOf(PlatformSource.All) + PlatformSource.musicPlatforms).forEach { platform ->
                DropdownMenuItem(
                    text = { Text(sourceAliasDisplay(platform.id, platform.label)) },
                    onClick = {
                        expanded = false
                        if (platform != selected) onSelect(platform)
                    },
                )
            }
        }
    }
}

@Composable
private fun MetadataSearchResult(
    item: MetadataCandidate,
    coverOnly: Boolean,
    busy: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val cover = item.cover ?: remoteCoverUrl(rememberOnlineSongCover(item.song, enabled = true))
    val source = item.platform?.let { sourceAliasDisplay(it.id, it.boardLabel) }.orEmpty()
    val subtitle = (if (coverOnly) listOf(item.artist, source) else listOf(source, item.song?.albumName.orEmpty()))
        .filter { it.isNotBlank() && !it.equals("null", ignoreCase = true) }.joinToString(" · ")
    val artwork: @Composable (Modifier) -> Unit = { bounds ->
        if (cover != null) SongArtwork(cover, bounds)
        else Box(bounds.clip(RoundedCornerShape(10.dp)).background(palette.softFill), contentAlignment = Alignment.Center) {
            Icon(MeloraIcons.Song, null, Modifier.size(20.dp), tint = palette.textSub)
        }
    }
    val icon: @Composable () -> Unit = {
        if (busy) MeloraWaitingIndicator(Modifier.size(18.dp), palette.brand, 2.dp)
        else if (!coverOnly) Icon(MeloraIcons.ChevronRight, null, Modifier.size(16.dp), tint = palette.textMuted)
    }
    val caption: @Composable () -> Unit = {
        Text(item.title, color = palette.textMain, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            lineHeight = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!coverOnly) Text(item.artist.ifBlank { "未知歌手" }, color = palette.textSub, fontSize = 12.sp,
            lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(subtitle, color = palette.textSub, fontSize = 12.sp,
            lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = palette.sheetCard,
        shape = RoundedCornerShape(12.dp),
        border = if (palette.isEInk) palette.cardBorder else null,
        modifier = modifier.testTag("local-metadata-search-result"),
    ) {
        if (coverOnly) {
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
                    artwork(Modifier.fillMaxWidth().aspectRatio(1f))
                    icon()
                }
                caption()
            }
        } else {
            Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                artwork(Modifier.size(42.dp))
                Column(Modifier.weight(1f)) { caption() }
                MetadataSearchDuration(item.song?.intervalSeconds?.takeIf { it > 0 }?.toLong())
                Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) { icon() }
            }
        }
    }
}

private fun metadataCandidates(songs: List<OnlineSong>, coverOnly: Boolean): List<MetadataCandidate> {
    val covers = hashSetOf<String>()
    return songs.mapNotNull { song ->
        val title = song.name.trim().takeIf { it.isNotEmpty() && it != "null" } ?: return@mapNotNull null
        val cover = remoteCoverUrl(CoverLoader.cachedUrl(song))
        if (coverOnly && cover != null && !covers.add(cover)) return@mapNotNull null
        MetadataCandidate(song.uid, title, song.singer, PlatformSource.musicPlatform(song.source), song, cover)
    }
}

private suspend fun readMetadataCandidate(context: Context, item: MetadataCandidate, coverOnly: Boolean): LocalSearchMetadata? =
    coroutineScope {
        val song = item.song
        val cover = async {
            item.cover ?: song?.let {
                withTimeoutOrNull(LookupTimeoutMs) {
                    remoteCoverUrl(runCatchingCancellable { CoverLoader.resolve(context, song) }.getOrNull())
                }
            }
        }
        if (coverOnly) return@coroutineScope cover.await()?.let { LocalSearchMetadata(coverUrl = it) }
        val lyrics = withTimeoutOrNull(LookupTimeoutMs) {
            song?.let { runCatchingCancellable { SourceResolver.lyric(context, song)?.toEditorLrc() }.getOrNull() }
        }
        LocalSearchMetadata(item.title, item.artist, song?.albumName.orEmpty(), song?.year ?: 0,
            lyrics.orEmpty(), cover.await().orEmpty())
    }

private fun remoteCoverUrl(value: String?): String? {
    val raw = value?.trim()?.takeIf { it.length <= 2048 && it.isNotEmpty() } ?: return null
    val url = if (raw.startsWith("//")) "https:$raw" else raw
    return url.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()?.toString()
}

internal fun OnlineLyric.toEditorLrc(): String {
    val lines = LyricParser.parse(lyric, wordByWord = lxlyric)
    val value = if (lines.isEmpty()) lyric else buildString {
        lines.filter { it.text.isNotBlank() }.forEachIndexed { index, line ->
            if (index > 0) append('\n')
            val timestamp = "[${metadataLrcTime(line.startMs)}]"
            if (line.words.isEmpty() || line.text.contains('\n') || line.words.joinToString("") { it.text } != line.text) {
                line.text.split('\n').forEachIndexed { partIndex, text ->
                    if (partIndex > 0) append('\n')
                    append(timestamp).append(text)
                }
            } else {
                append(timestamp)
                line.words.forEachIndexed { i, word ->
                    append('<').append(metadataLrcTime(word.startMs)).append('>').append(word.text)
                    // 空时间标记保留词间停顿，避免上一字被拉长到下一字起点。
                    val next = line.words.getOrNull(i + 1)
                    if (next == null || word.endMs < next.startMs) {
                        append('<').append(metadataLrcTime(word.endMs)).append('>')
                    }
                }
            }
        }
    }
    return value.takeIf { it.length <= MaxLyricBytes && it.toByteArray(Charsets.UTF_8).size <= MaxLyricBytes }.orEmpty()
}

private fun metadataLrcTime(milliseconds: Long): String {
    val safe = milliseconds.coerceIn(0L, 59_999_999L)
    return String.format(Locale.ROOT, "%02d:%02d.%03d", safe / 60_000L, safe / 1_000L % 60, safe % 1_000L)
}
