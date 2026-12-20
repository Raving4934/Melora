package com.leyu.melora.ui.audiobook

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.ui.common.*
import com.leyu.melora.ui.theme.MeloraAppearance

private val BookCoverShape = RoundedCornerShape(12.dp)

// 只压暗书名所在的下半部，保留封面上半部的原色。
private val BookTitleShade = Brush.verticalGradient(
    0f to Color.Transparent,
    0.40f to Color(0x81101521),
    0.74f to Color(0xB80C101A),
    1f to Color(0xD40A0D16),
)

@Composable
internal fun BookShelfRow(
    books: List<OnlinePlaylist>?,
    columns: Int,
    onOpen: (OnlinePlaylist) -> Unit,
    shelfTitle: String? = null,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // 首页留出一小段滑入区，停稳时封面与标题对齐。「查看全部」仍按行排版。
        val gutter = if (shelfTitle == null) 0.dp else ShelfGutter
        val width = (maxWidth - gutter * 2 - CatalogGridSpacing * (columns - 1)) / columns
        val cell = Modifier.size(width)
        val spacing = Arrangement.spacedBy(CatalogGridSpacing)
        val playAtTop = width < 56.dp + with(LocalDensity.current) { 12.sp.toDp() * 4 }
        if (shelfTitle != null && books != null && books.size > columns) {
            val state = rememberLazyListState()
            LazyRow(
                modifier = Modifier.fillMaxWidth().testTag("book-row-$shelfTitle")
                    .horizontalEdgeFade(state, 24.dp),
                state = state,
                contentPadding = PaddingValues(horizontal = gutter),
                horizontalArrangement = spacing,
                flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start),
            ) {
                items(books, key = { it.id }) { book -> BookShelfCard(book, cell, playAtTop, onOpen) }
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = gutter), horizontalArrangement = spacing) {
                if (books == null) {
                    WithSkeletonPulse { repeat(columns) { CoverSkeleton(cell) } }
                } else {
                    books.forEach { book ->
                        key(book.id) { BookShelfCard(book, cell, playAtTop, onOpen) }
                    }
                }
            }
        }
    }
}

@Composable
private fun BookShelfCard(
    book: OnlinePlaylist,
    modifier: Modifier,
    playAtTop: Boolean,
    onOpen: (OnlinePlaylist) -> Unit,
) {
    val context = LocalContext.current
    val ink = MeloraAppearance.isEInk
    val url = book.img?.takeIf(::isLoadableArtworkUri)
    var loading by remember(url) { mutableStateOf(url != null) }
    var missing by remember(url) { mutableStateOf(url == null) }
    val skeleton = rememberCoverSkeleton(url, loading)
    val ready = !loading && !skeleton
    Box(
        modifier.testTag("book-cover-${book.id}").clip(BookCoverShape)
            .background(if (ready) MeloraAppearance.card else Color.Transparent)
            .border(MeloraAppearance.cardBorder, BookCoverShape)
            .clickable(enabled = ready, role = Role.Button) { onOpen(book) },
    ) {
        if (missing) {
            Icon(MeloraIcons.Book, null, Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                .fillMaxSize(0.30f), tint = TextMuted)
        } else {
            AsyncImage(
                model = remember(context, url) { ImageRequest.Builder(context).data(url).crossfade(false).build() },
                contentDescription = if (ready) null else book.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                onSuccess = { loading = false },
                onError = { missing = true; loading = false },
            )
        }
        if (ready) {
            if (!missing && !ink) {
                Box(Modifier.fillMaxWidth().fillMaxHeight(0.60f).align(Alignment.BottomCenter).background(BookTitleShade))
            }
            // 墨水屏使用实色文字底板，书名避开完整的播放触控区。
            val caption = if (ink) Modifier.background(MeloraAppearance.card) else Modifier
            Box(
                Modifier.fillMaxWidth().align(Alignment.BottomStart)
                    .padding(top = if (playAtTop) 48.dp else 0.dp).then(caption)
                    .padding(start = 8.dp, end = if (playAtTop) 8.dp else 48.dp, bottom = 9.dp, top = 3.dp),
            ) {
                Text(
                    book.name,
                    color = if (ink || missing) TextMain else Color.White,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (book.total > 0) {
                Text(
                    "${book.total} 集",
                    Modifier.align(if (playAtTop) Alignment.TopStart else Alignment.TopEnd)
                        .padding(end = if (playAtTop) 48.dp else 0.dp)
                        .background(Color.Black.copy(alpha = 0.54f),
                            if (playAtTop) RoundedCornerShape(bottomEnd = 8.dp) else RoundedCornerShape(bottomStart = 8.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    fontSize = 10.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            CoverPlayButton(
                queueId = collectionQueueId(book.source, book.id, book.isBookAlbum),
                onPlay = { playOnlinePlaylist(context, book) },
                alignment = if (playAtTop) Alignment.TopEnd else Alignment.BottomEnd,
                hasCover = !missing,
            )
        }
        CoverSkeletonOverlay(skeleton, Modifier.fillMaxSize())
    }
}
