package com.leyu.melora.ui.audiobook

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.common.CatalogGridSpacing
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.lineIcon
import com.leyu.melora.ui.discover.WatermarkGradientCard
import com.leyu.melora.ui.theme.MeloraAppearance

private data class BookShortcut(
    val rankId: String?,
    val title: String,
    val icon: ImageVector,
    val gradient: Brush,
)

private val BookShortcuts = listOf(
    BookShortcut("13", "热播榜", lineIcon("HotBooks",
        "M12 21a7.5 7.5 0 0 1-7.5-7.5c0-2.4 1-4.1 2.5-5.8.2 2 1.1 3 2.4 3.7C12 9.1 12.8 6 12 2.5c4.8 3 7.5 7 7.5 11A7.5 7.5 0 0 1 12 21Z M9.3 16.3Q10 18 12 18"),
        Brush.linearGradient(listOf(Color(0xFFAE534B), Color(0xFF823C55)))),
    BookShortcut("20", "VIP会员榜", lineIcon("BookCrown",
        "M4.6 16 2.5 6.5 8 10l4-6.5 4 6.5 5.5-3.5-2.1 9.5Z M6 20h12"),
        Brush.linearGradient(listOf(Color(0xFFA06637), Color(0xFF784730)))),
    BookShortcut("1", "有声小说榜", MeloraIcons.Book, Brush.linearGradient(listOf(Color(0xFF4779A2), Color(0xFF395988)))),
    BookShortcut("14", "口碑榜", lineIcon("BookStar",
        "M12 2.5 15 8.6 21.6 9.6 16.8 14.3 17.9 21 12 17.8 6.1 21 7.2 14.3 2.4 9.6 9 8.6Z"),
        Brush.linearGradient(listOf(Color(0xFF81649D), Color(0xFF594A80)))),
    BookShortcut("15", "畅销榜", lineIcon("BookTrend",
        "M2.5 18 9 11.5l4 4 8-9 M14.5 6.5H21V13"),
        Brush.linearGradient(listOf(Color(0xFF337C7D), Color(0xFF285662)))),
    BookShortcut(null, "分类书库", lineIcon("BookLibrary",
        "M3.5 4.5h5v15h-5z M12 4.5v15 M15.5 5.5l3.5-1 3 14-3.5 1z M4 9h4"),
        Brush.linearGradient(listOf(Color(0xFF5E73A5), Color(0xFF454C80)))),
)

private val BookSearchGradient = Brush.linearGradient(listOf(Color(0xFF4C6091), Color(0xFF3B4370)))

// 最近收听与三列榜单共用一行。放大字号时也为书库和搜索入口各留足宽度。
internal fun supportsBookSearchCard(contentWidth: Dp, fontScale: Float): Boolean =
    contentWidth >= 660.dp * fontScale.coerceAtLeast(1f)

internal fun bookShortcutColumns(contentWidth: Dp, fontScale: Float): Int {
    val textAdjustedWidth = contentWidth / fontScale.coerceAtLeast(1f)
    return when {
        textAdjustedWidth >= 1000.dp -> 6
        textAdjustedWidth >= 560.dp -> 3
        textAdjustedWidth >= 100.dp -> 2
        else -> 1
    }
}

@Composable
internal fun BookBento(
    recent: OnlinePlaylist?,
    chapter: OnlineSong?,
    onRecent: () -> Unit,
    onRecentPlay: () -> Unit,
    onLibrary: () -> Unit,
    onRank: (String) -> Unit,
    onSearch: (() -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val fontScale = density.fontScale.coerceAtLeast(1f)
        val columns = bookShortcutColumns(maxWidth, fontScale).coerceAtMost(if (onSearch == null) 6 else 3)
        val stackRecent = maxWidth < 232.dp * fontScale
        val rowsOfText = when {
            maxWidth < 136.dp * fontScale -> 2
            !stackRecent && maxWidth < 288.dp * fontScale -> 2
            else -> 1
        }
        val rowHeight = maxOf(
            when (columns) {
                6 -> 144.dp
                3 -> 86.dp
                else -> 54.dp
            },
            16.dp + with(density) { 18.sp.toDp() * rowsOfText },
        )
        val rows = BookShortcuts.size / columns
        val narrow = maxWidth < 320.dp
        val spacing = if (narrow) 6.dp else CatalogGridSpacing
        if (stackRecent) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing)) {
                RecentCard(recent, chapter, onRecent, onRecentPlay,
                    Modifier.fillMaxWidth().height(with(density) { 72.dp + 64.sp.toDp() }))
                BookShortcutGrid(columns, rowHeight, spacing, onLibrary, onRank, onSearch)
            }
        } else {
            val height = rowHeight * rows + spacing * (rows - 1)
            val recentWeight = when {
                onSearch != null -> 1.04f
                narrow -> 1.25f
                else -> 1.35f
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                RecentCard(recent, chapter, onRecent, onRecentPlay, Modifier.weight(recentWeight).height(height))
                BookShortcutGrid(columns, rowHeight, spacing, onLibrary, onRank, onSearch, Modifier.weight(columns.toFloat()))
            }
        }
    }
}

@Composable
private fun BookShortcutGrid(
    columns: Int,
    rowHeight: Dp,
    spacing: Dp,
    onLibrary: () -> Unit,
    onRank: (String) -> Unit,
    onSearch: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing)) {
        BookShortcuts.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                row.forEach { shortcut ->
                    val rankId = shortcut.rankId
                    val slot = Modifier.weight(1f).height(rowHeight)
                    if (rankId == null && onSearch != null) {
                        Row(slot, horizontalArrangement = Arrangement.spacedBy(spacing)) {
                            BookAccessCard(
                                shortcut.title, shortcut.icon, shortcut.gradient, onLibrary,
                                Modifier.weight(1f).testTag("book-shortcut-library"),
                            )
                            BookAccessCard(
                                "搜索听书", MeloraIcons.Search, BookSearchGradient, onSearch,
                                Modifier.weight(1f).testTag("book-shortcut-search"),
                            )
                        }
                    } else {
                        WatermarkGradientCard(
                            title = shortcut.title,
                            icon = shortcut.icon,
                            gradient = shortcut.gradient,
                            onClick = if (rankId == null) onLibrary else ({ onRank(rankId) }),
                            modifier = slot.testTag("book-shortcut-${rankId ?: "library"}"),
                            compact = columns <= 2,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BookAccessCard(
    title: String,
    icon: ImageVector,
    gradient: Brush,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val ink = MeloraAppearance.isEInk
    val foreground = if (ink) MeloraAppearance.textMain else Color.White
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = if (ink) MeloraAppearance.card else Color.Transparent,
        border = if (ink) MeloraAppearance.cardBorder else null,
    ) {
        Column(
            Modifier.fillMaxSize().then(if (ink) Modifier else Modifier.background(gradient)).padding(horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
        ) {
            Icon(icon, contentDescription = null, tint = foreground, modifier = Modifier.size(22.dp))
            Text(
                title, color = foreground, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
