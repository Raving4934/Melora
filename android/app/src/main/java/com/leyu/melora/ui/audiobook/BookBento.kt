package com.leyu.melora.ui.audiobook

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.common.CatalogShortcut
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.duotoneIcon
import com.leyu.melora.ui.common.roundedLine
import com.leyu.melora.ui.common.shape
import com.leyu.melora.ui.theme.MeloraAppearance

private data class BookShortcut(
    val rankId: String?,
    val title: String,
    val icon: ImageVector,
    val tint: Color,
    val shortTitle: String = title,
)

private val Crown by duotoneIcon("BookCrown") {
    shape("M2 7l5 3 4-6a1.2 1.2 0 0 1 2 0l4 6 5-3q1.3-.6 1 1l-2.3 9H3.3L1 8q-.3-1.6 1-1Z", 0.48f)
    roundedLine("M6 18.3h12", 4.6f)
    shape("M9.8 11.5a2.2 2.2 0 1 0 4.4 0a2.2 2.2 0 1 0-4.4 0Z")
}
private val Star by duotoneIcon("BookStar") {
    shape("M10.6 2.7q1.4-2 2.8 0l2.6 5 5.1.8q2.5.5.8 2.5l-3.7 4 .8 5.1q.4 2.4-1.8 1.4L12 19l-5.2 2.5Q4.6 22.5 5 20.1L6 15l-4-4q-1.6-2 .9-2.5L8 7.7Z", 0.47f)
    shape("M16 7.7l5.1.8q2.5.5.8 2.5l-3.7 4 .8 5.1q.4 2.4-1.8 1.4L12 19l-5.2 2.5Q4.6 22.5 5 20.1Z")
}
private val Trend by duotoneIcon("BookTrend") {
    shape("M2 16l7-6 4 3 9-8v14q0 2-2 2H4q-2 0-2-2Z", 0.38f)
    roundedLine("M2.5 16l6.2-6.3 4.1 3.6 8-8m-5 0h5v5", 2.9f)
}
private val Books by duotoneIcon("BookLibrary") {
    roundedLine("M4.5 5.5v13M17 6l3 12.5", 5f)
    roundedLine("M11 5.5v13", 5f, 0.46f)
}

private val BookShortcuts = listOf(
    BookShortcut("13", "热播榜", DuotoneIcons.Flame, Color(0xFFEE6358)),
    BookShortcut("20", "VIP会员榜", Crown, Color(0xFFDE942F), "会员榜"),
    BookShortcut("1", "有声小说榜", DuotoneIcons.Book, Color(0xFF4D86E8), "小说榜"),
    BookShortcut("14", "口碑榜", Star, Color(0xFF9770DA)),
    BookShortcut("15", "畅销榜", Trend, Color(0xFF25A18E)),
    BookShortcut(null, "分类书库", Books, Color(0xFF5E75D9), "书库"),
)

private val SplitWidth = 760.dp

internal fun bookShortcutColumns(contentWidth: Dp, fontScale: Float, hasRecent: Boolean = true): Int {
    val width = contentWidth / fontScale.coerceAtLeast(1f)
    return when {
        width >= SplitWidth && hasRecent -> 3
        // 分栏时两侧边距分别取整，320dp 屏的净宽可能略小于 288dp。
        width >= 287.5.dp -> 6
        width >= 144.dp -> 3
        width >= 96.dp -> 2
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
) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("book-bento"),
        shape = RoundedCornerShape(18.dp),
        color = MeloraAppearance.card,
        border = MeloraAppearance.cardBorder,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val wide = maxWidth / scale >= SplitWidth
            val columns = bookShortcutColumns(maxWidth, scale, recent != null)
            val divider = Modifier.testTag("book-recent-divider")
            if (wide && recent != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RecentCard(recent, chapter, onRecent, onRecentPlay, Modifier.weight(0.45f))
                    VerticalDivider(divider.height(92.dp * scale), color = MeloraAppearance.divider)
                    ShortcutGrid(columns, wide, onRank, onLibrary, Modifier.weight(0.55f))
                }
            } else {
                // 窄屏优先保留各入口的点击范围，余量充足时再留出两侧内边距。
                val inset = ((maxWidth - 48.dp * columns) / 2).coerceIn(0.dp, 10.dp)
                Column {
                    if (recent != null) {
                        RecentCard(recent, chapter, onRecent, onRecentPlay, Modifier.fillMaxWidth())
                        HorizontalDivider(divider.padding(horizontal = 16.dp), color = MeloraAppearance.divider)
                    }
                    ShortcutGrid(columns, wide, onRank, onLibrary, Modifier.padding(horizontal = inset))
                }
            }
        }
    }
}

@Composable
private fun ShortcutGrid(
    columns: Int,
    wide: Boolean,
    onRank: (String) -> Unit,
    onLibrary: () -> Unit,
    modifier: Modifier,
) {
    Column(
        modifier.padding(horizontal = if (wide) 8.dp else 0.dp, vertical = if (wide) 8.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (wide) 0.dp else 8.dp),
    ) {
        BookShortcuts.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { shortcut ->
                    val id = shortcut.rankId
                    CatalogShortcut(
                        title = shortcut.title, icon = shortcut.icon, color = shortcut.tint,
                        split = wide, shortTitle = shortcut.shortTitle, showIconBackground = false,
                        modifier = Modifier.weight(1f).testTag("book-shortcut-${id ?: "library"}"),
                    ) {
                        if (id == null) onLibrary() else onRank(id)
                    }
                }
            }
        }
    }
}
