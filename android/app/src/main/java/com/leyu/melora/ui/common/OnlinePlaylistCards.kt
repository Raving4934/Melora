package com.leyu.melora.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.Whatshot
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.R
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineRepository
import com.leyu.melora.playback.sdk.PLAYLIST_DETAIL_TTL_MS
import com.leyu.melora.playback.sdk.SongPage
import com.leyu.melora.playback.sdk.songPageCodec
import com.leyu.melora.playback.sdk.coverKind
import com.leyu.melora.ui.theme.MeloraAppearance

internal val CatalogGridSpacing = 10.dp

internal fun LazyListScope.playlistGridItems(
    playlists: List<OnlinePlaylist>,
    columns: Int,
    spacing: Dp = 12.dp,
    enabled: Boolean = true,
    placeholder: Color = CardWhite,
    onActions: ((OnlinePlaylist) -> Unit)? = null,
    onOpen: (OnlinePlaylist) -> Unit,
) {
    items(
        items = playlists.chunked(columns),
        key = { row -> row.first().let { "${it.source}:${it.id}" } },
        contentType = { "playlist-grid-row" },
    ) { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
            row.forEach { playlist ->
                OnlinePlaylistCard(
                    playlist, { onOpen(playlist) }, Modifier.weight(1f), enabled, placeholder,
                    onActions = onActions?.let { action -> { action(playlist) } },
                )
            }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

internal fun OnlinePlaylist.playContainer(queueId: String): UserLibrary.PlayContainer =
    UserLibrary.PlayContainer(
        kind = if (isBookAlbum) "book" else "playlist",
        id = id,
        name = name,
        img = img,
        source = source,
        queueId = queueId,
        artist = if (isBookAlbum) author else "",
    )

// 歌单/有声专辑点击播放：优先使用缓存的首个可播页，queueId 供卡片按钮跟随状态。
fun playOnlinePlaylist(context: android.content.Context, playlist: OnlinePlaylist) {
    if (playlist.isBookAlbum) {
        PlaybackController.playBook(context, playlist)
        return
    }
    val queueId = collectionQueueId(playlist.source, playlist.id, playlist.isBookAlbum)
    PlaybackController.requestQueue(
        context, queueId, OnlineRepository.playlistEntryPageKey(playlist), SongPage::list,
        container = { playlist.playContainer(queueId) },
        cacheTtlMs = PLAYLIST_DETAIL_TTL_MS, codec = songPageCodec,
    ) {
        OnlineRepository.playlistEntryPage(context, playlist)
    }
}

/** 使用网格实际可用宽度（已扣除外部边距），列间距与卡片共同占宽；窄屏保留双列。 */
fun responsiveGridColumns(
    availableWidth: Dp,
    minCardWidth: Dp = 180.dp,
    horizontalSpacing: Dp = 12.dp,
): Int = ((availableWidth + horizontalSpacing) / (minCardWidth + horizontalSpacing)).toInt().coerceAtLeast(2)

/** 方形歌单保留完整封面。听书目录仍显示演播信息和集数。 */
@Composable
fun OnlinePlaylistCard(
    playlist: OnlinePlaylist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    placeholder: Color = CardWhite,
    onActions: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val isBook = playlist.isBookAlbum
    val ink = MeloraAppearance.isEInk
    val image = playlist.img
    val coverReady = LocalCatalogCoverReady.current
    // 保持同一张图的请求不变，避免交接时再次解码和淡入。
    val sharedFade = remember(image) { coverReady != null }
    val metadata = listOfNotNull(
        playlist.author.takeIf { it.isNotBlank() },
        playlist.total.takeIf { it > 0 }?.let { if (isBook) "$it 集" else "$it 首" },
    ).joinToString(" · ")
    val linesHeight = with(LocalDensity.current) {
        19.sp.toDp() * 2 + if (isBook) 14.sp.toDp() + 2.dp else 0.dp
    }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (sharedFade) Color(0xFF242730) else placeholder,
        border = MeloraAppearance.cardBorder,
        modifier = modifier.fillMaxWidth().aspectRatio(1f),
    ) {
        Box(Modifier.fillMaxSize().pageLink(
            enabled = enabled,
            onClick = onClick,
            onLongClick = onActions,
            onLongClickLabel = if (onActions != null) stringResource(R.string.featured_playlist_actions) else null,
        )) {
            SongArtwork(
                image, Modifier.fillMaxSize(), cornerRadius = 18, kind = playlist.coverKind,
                crossfade = !sharedFade,
                onSuccess = { if (image != null) coverReady?.invoke(image) },
                onError = { if (image != null) coverReady?.invoke(image) },
            )
            // 渐变随字号扩展，长短标题切换时封面亮度保持一致。
            val shade = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            if (ink) {
                Box(shade.height(linesHeight + 16.dp).background(Color.Black))
            } else {
                Box(
                    shade.height(linesHeight + 48.dp).background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.46f to Color.Black.copy(alpha = 0.53f),
                            1f to Color.Black.copy(alpha = 0.82f),
                        ),
                    ),
                )
            }

            if (playlist.playCountLabel.isNotBlank()) {
                Row(
                    modifier = Modifier.align(Alignment.TopEnd)
                        .padding(8.dp)
                        .background(Color.Black.copy(alpha = if (ink) 1f else 0.46f), RoundedCornerShape(50))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        if (isBook) Icons.Outlined.Whatshot else Icons.Outlined.Headphones,
                        contentDescription = null,
                        tint = if (isBook && !ink) Color(0xFFFF9D4D) else Color.White,
                        modifier = Modifier.size(11.dp),
                    )
                    Text(
                        playlist.playCountLabel, fontSize = 10.sp, lineHeight = 14.sp,
                        fontWeight = FontWeight.Medium, color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .padding(start = 11.dp, end = 38.dp, bottom = 10.dp),
            ) {
                Text(
                    playlist.name,
                    modifier = if (isBook || metadata.isBlank()) Modifier else Modifier.semantics {
                        contentDescription = "${playlist.name} · $metadata"
                    },
                    fontSize = 13.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium,
                    color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (isBook) {
                    Text(
                        metadata.ifBlank { "乐屿精选有声" }, modifier = Modifier.padding(top = 2.dp),
                        fontSize = 11.sp, lineHeight = 14.sp, color = Color.White.copy(alpha = 0.88f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            CardPlayButton(
                queueId = collectionQueueId(playlist.source, playlist.id, isBook),
                enabled = enabled,
                onPlay = { playOnlinePlaylist(context, playlist) },
                modifier = Modifier.align(Alignment.BottomEnd),
                faceModifier = Modifier.size(48.dp).wrapContentSize(Alignment.BottomEnd).padding(9.dp),
                size = 22.dp, iconSize = 14.dp,
                background = if (ink) Color.Transparent else Color.Black.copy(alpha = 0.38f),
            )
        }
    }
}
