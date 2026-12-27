package com.leyu.melora.ui.audiobook

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.sdk.CoverKind
import com.leyu.melora.ui.common.CoverImage
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.ui.common.*
import com.leyu.melora.ui.theme.MeloraAppearance

private val BookCoverShape = RoundedCornerShape(12.dp)

@Composable
internal fun BookShelfRow(
    books: List<OnlinePlaylist>?,
    columns: Int,
    onOpen: (OnlinePlaylist) -> Unit,
    shelfTitle: String? = null,
) {
    // 独立栏目页由整页统一计时，首页按各栏目分别计时。
    val skeleton = if (shelfTitle == null) books == null else rememberSkeletonVisible(shelfTitle, books == null)
    CatalogShelfRow(
        entries = if (skeleton) null else books,
        columns = columns,
        modifier = if (shelfTitle == null) Modifier else Modifier.testTag("book-row-$shelfTitle"),
        gutter = if (shelfTitle == null) 0.dp else ShelfGutter,
    ) { book, cell -> BookShelfCard(book, cell, skeleton, onOpen) }
}

@Composable
private fun BookShelfCard(
    book: OnlinePlaylist?,
    modifier: Modifier,
    skeleton: Boolean,
    onOpen: (OnlinePlaylist) -> Unit,
) {
    // 书名和封面各自占位，列表数据、封面加载和横滑都不改变整行高度。
    val action = if (book == null) Modifier else Modifier.pageLink { onOpen(book) }
    Column(modifier.then(action), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        val cover = Modifier.fillMaxWidth().aspectRatio(1f)
        when {
            book != null -> ShelfCover(book, cover)
            skeleton -> CoverSkeleton(cover)
            else -> Spacer(cover.background(MeloraAppearance.card, BookCoverShape))
        }
        Text(
            book?.name.orEmpty(),
            modifier = Modifier.fillMaxWidth(),
            fontSize = 13.sp, lineHeight = 19.sp,
            fontWeight = FontWeight.Medium, color = TextMain,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ShelfCover(book: OnlinePlaylist, modifier: Modifier) {
    val context = LocalContext.current
    val url = book.img?.takeIf(::isLoadableArtworkUri)
    var loading by remember(url) { mutableStateOf(url != null) }
    var missing by remember(url) { mutableStateOf(url == null) }
    val skeleton = rememberSkeletonVisible(url, loading)
    Box(
        modifier.testTag("book-cover-${book.id}").clip(BookCoverShape)
            .background(MeloraAppearance.card)
            .border(MeloraAppearance.cardBorder, BookCoverShape),
    ) {
        if (missing || url == null) {
            Icon(MeloraIcons.Book, null, Modifier.align(Alignment.Center).fillMaxSize(0.30f), tint = TextMuted)
        } else {
            CoverImage(
                url = url,
                kind = CoverKind.Book,
                modifier = Modifier.fillMaxSize(),
                onSuccess = { loading = false },
                onError = { missing = true; loading = false },
            )
        }
        CoverSkeletonOverlay(skeleton, Modifier.fillMaxSize())
        if (book.total > 0) {
            Text(
                "${book.total} 集",
                Modifier.align(Alignment.TopEnd)
                    .background(Color.Black.copy(alpha = if (MeloraAppearance.isEInk) 1f else 0.54f),
                        RoundedCornerShape(bottomStart = 8.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                fontSize = 10.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        CoverPlayButton(
            queueId = collectionQueueId(book.source, book.id, book.isBookAlbum),
            onPlay = { playOnlinePlaylist(context, book) },
            hasCover = !missing,
        )
    }
}
