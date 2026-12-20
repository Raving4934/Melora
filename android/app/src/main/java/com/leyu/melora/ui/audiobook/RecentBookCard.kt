package com.leyu.melora.ui.audiobook

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.common.CardPlayButton
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.chapterTitle
import com.leyu.melora.ui.common.collectionQueueId
import com.leyu.melora.ui.common.isLoadableArtworkUri
import com.leyu.melora.ui.common.rememberBookResumePoint
import com.leyu.melora.ui.theme.MeloraAppearance

private val RecentLight = Brush.linearGradient(listOf(Color(0xFF6268A7), Color(0xFF49447F), Color(0xFF252748)))
private val RecentDark = Brush.linearGradient(listOf(Color(0xFF494F84), Color(0xFF383668), Color(0xFF1E2038)))
private val RecentArtworkInk = Color(0xFF161A27)
private val RecentArtworkShade = Brush.verticalGradient(
    0f to RecentArtworkInk.copy(alpha = 0.62f),
    0.32f to RecentArtworkInk.copy(alpha = 0.10f),
    0.58f to RecentArtworkInk.copy(alpha = 0.58f),
    1f to RecentArtworkInk.copy(alpha = 0.88f),
)

@Composable
internal fun RecentCard(
    playlist: OnlinePlaylist?,
    chapter: OnlineSong?,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier,
) {
    val eInk = MeloraAppearance.isEInk
    val dark = MeloraAppearance.isDark
    val artwork = playlist?.img?.takeIf(::isLoadableArtworkUri)
    var hasArtwork by remember(artwork) { mutableStateOf(false) }
    val plain = eInk && !hasArtwork
    val ink = if (plain) MeloraAppearance.textMain else Color.White
    val supportingInk = if (plain) MeloraAppearance.textSub else Color.White.copy(alpha = 0.88f)
    val position = chapter?.let { rememberBookResumePoint(it, chapterOnly = true) }
    val progress = when {
        position?.completed == true -> 1f
        position != null && position.durationMs > 0L && position.positionMs > 0L ->
            (position.positionMs.toDouble() / position.durationMs).toFloat().coerceIn(0f, 1f)
        else -> null
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MeloraAppearance.card,
        border = MeloraAppearance.cardBorder,
        modifier = modifier.testTag("book-recent"),
    ) {
        Box(Modifier.fillMaxSize()) {
            if (!eInk) Box(Modifier.matchParentSize().background(if (dark) RecentDark else RecentLight))
            if (artwork != null) {
                val context = LocalContext.current
                val request = remember(context, artwork) {
                    ImageRequest.Builder(context).data(artwork).crossfade(false).build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                    onSuccess = { hasArtwork = true },
                    onError = { hasArtwork = false },
                )
            }
            if (hasArtwork) Box(Modifier.matchParentSize().background(RecentArtworkShade))

            Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(
                    "最近收听",
                    color = supportingInk,
                    fontSize = 11.sp, lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    if (!hasArtwork) Icon(
                        MeloraIcons.Headphones,
                        contentDescription = null,
                        tint = if (eInk) ink else ink.copy(alpha = 0.54f),
                        modifier = Modifier.size(46.dp),
                    )
                }
                Text(
                    playlist?.name ?: "暂无记录",
                    color = ink,
                    fontSize = 16.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (playlist == null) {
                    Text(
                        "从热播榜开始",
                        color = supportingInk,
                        fontSize = 11.sp, lineHeight = 16.sp,
                        modifier = Modifier.padding(top = 4.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(
                                chapter?.let(::chapterTitle) ?: "继续上次的节目",
                                color = supportingInk,
                                fontSize = 11.sp, lineHeight = 16.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            // 断点异步读取时保留细进度条的高度，章节文案不会跳位。
                            Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape)) {
                                if (progress != null) {
                                    Box(Modifier.matchParentSize().background(ink.copy(alpha = 0.18f)))
                                    Box(
                                        Modifier.fillMaxWidth(progress).fillMaxHeight().background(ink)
                                            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f) },
                                    )
                                }
                            }
                        }
                        CardPlayButton(
                            queueId = collectionQueueId(playlist.source, playlist.id, isBook = true),
                            onPlay = onPlay,
                            faceModifier = Modifier.size(48.dp).wrapContentSize(Alignment.CenterEnd),
                        )
                    }
                }
            }
        }
    }
}
