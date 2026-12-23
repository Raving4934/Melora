package com.leyu.melora.ui.audiobook

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.bookAlbumProgressPercent
import com.leyu.melora.playback.sdk.CoverKind
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.common.CardPlayButton
import com.leyu.melora.ui.common.CoverImage
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.chapterTitle
import com.leyu.melora.ui.common.collectionQueueId
import com.leyu.melora.ui.common.isLoadableArtworkUri
import com.leyu.melora.ui.common.rememberBookResumePoint
import com.leyu.melora.ui.theme.MeloraAppearance

// 只精简首页展示，专辑详情、播放队列仍使用原始标题。
internal fun recentBookTitle(name: String): String =
    name.substringBefore('|').substringBefore('｜').trim().removeSurrounding("《", "》").ifBlank { name }

private val EpisodeSeparator = Regex("""^(第\s*\d+\s*[集章节回])\s*[-—:：]\s*(?=\S)""")

internal fun recentChapterLabel(title: String, episode: String): String {
    val label = episode.removePrefix("《$title》").trimStart(' ', '　', '-', '·', '：', ':')
    return label.replaceFirst(EpisodeSeparator, "$1 · ").ifBlank { "继续上次的节目" }
}

@Composable
internal fun RecentCard(
    playlist: OnlinePlaylist,
    chapter: OnlineSong?,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier,
) {
    val title = remember(playlist.name) { recentBookTitle(playlist.name) }
    val label = remember(title, chapter) { recentChapterLabel(title, chapter?.let(::chapterTitle).orEmpty()) }
    val foreground = MeloraAppearance.textMain
    val supporting = MeloraAppearance.textSub
    BoxWithConstraints(modifier.testTag("book-recent").clickable(role = Role.Button, onClick = onClick)) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val compact = maxWidth < 330.dp
        val showCover = maxWidth >= 144.dp + 76.dp * scale
        Row(
            Modifier.fillMaxWidth().padding(horizontal = if (compact) 10.dp else 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 14.dp),
        ) {
            if (showCover) {
                val artwork = playlist.img?.takeIf(::isLoadableArtworkUri)
                Box(
                    Modifier.size(if (compact) 68.dp else 88.dp)
                        .clip(RoundedCornerShape(12.dp)).background(MeloraAppearance.softFill),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(DuotoneIcons.Headphones, null, Modifier.fillMaxSize(0.44f), tint = supporting)
                    if (artwork != null) CoverImage(artwork, CoverKind.Book, Modifier.fillMaxSize())
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("最近收听", fontSize = 11.sp, lineHeight = 16.sp, color = supporting, maxLines = 1)
                Text(
                    title, color = foreground, fontSize = 17.sp, lineHeight = 23.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    label, color = supporting, fontSize = 12.sp, lineHeight = 18.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                RecentProgress(chapter)
            }
            CardPlayButton(
                queueId = collectionQueueId(playlist.source, playlist.id, isBook = true),
                onPlay = onPlay,
                faceModifier = Modifier.size(48.dp).wrapContentSize(),
                size = 36.dp, iconSize = 22.dp,
                background = if (MeloraAppearance.isEInk) foreground else MeloraAppearance.softFill,
                tint = if (MeloraAppearance.isEInk) MeloraAppearance.card else foreground,
            )
        }
    }
}

@Composable
private fun RecentProgress(chapter: OnlineSong?) {
    val point = chapter?.let { rememberBookResumePoint(it, chapterOnly = true) }
        ?.takeIf { it.completed || it.positionMs > 0 }
    val percent = point?.let { bookAlbumProgressPercent(it) }
    val progress = when {
        percent != null -> percent / 100f
        point?.completed == true -> 1f
        point != null && point.durationMs > 0L ->
            (point.positionMs.toDouble() / point.durationMs).toFloat().coerceIn(0f, 1f)
        else -> null
    }
    // 保留进度行高度。总集数未知时只画单集进度，不把它标成整本进度。
    Row(
        Modifier.widthIn(max = 224.dp).fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val track = Modifier.weight(1f).height(3.dp).clip(CircleShape)
        if (progress != null) {
            Box(
                track.background(MeloraAppearance.textSub.copy(alpha = 0.2f))
                    .semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f) },
            ) {
                Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(MeloraAppearance.brand))
            }
        } else {
            Spacer(track)
        }
        Text(
            percent?.let { "$it%" }.orEmpty(), Modifier.padding(start = 7.dp),
            color = MeloraAppearance.textSub, fontSize = 11.sp, lineHeight = 16.sp, maxLines = 1,
        )
    }
}
