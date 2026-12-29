package com.leyu.melora.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.theme.MeloraAppearance

private val PlayBackground = Color.Black.copy(alpha = 0.45f)

/** 小封面沿用歌单的无描边底色。圆面距边缘 6dp，48dp 触区只向封面内侧扩展。 */
@Composable
internal fun BoxScope.CoverPlayButton(
    queueId: String,
    onPlay: () -> Unit,
    alignment: Alignment = Alignment.BottomEnd,
    hasCover: Boolean = true,
    playLabel: String = "播放",
) {
    val ink = MeloraAppearance.isEInk
    CardPlayButton(
        queueId = queueId,
        onPlay = onPlay,
        modifier = Modifier.align(alignment),
        playLabel = playLabel,
        faceModifier = Modifier.size(48.dp).wrapContentSize(alignment).padding(6.dp),
        size = 24.dp,
        iconSize = 14.dp,
        background = when {
            ink -> Color.Black
            hasCover -> PlayBackground
            else -> TextSub.copy(alpha = 0.10f)
        },
        tint = if (hasCover || ink) Color.White else TextSub,
    )
}

/** 同名推荐刷新后，暂停仍作用于当前播放，重新点播放则以卡片展示的批次为准。 */
internal fun playCardQueue(queueId: String, songs: List<OnlineSong>?, onPlay: () -> Unit) {
    val state = PlaybackController.state.value
    if (state.queueId == queueId &&
        (state.playing || songs.isNullOrEmpty() || PlaybackController.isCurrentCollection(queueId, songs))
    ) PlaybackController.toggle() else onPlay()
}

/**
 * 卡片播放按钮：
 * - 仅首次请求队列时显示等尺寸进度环，并禁用重复网络请求。
 * - 活动队列始终按播放意图显示播放/暂停，解析或缓冲不能锁住暂停按钮。
 */
@Composable
fun CardPlayButton(
    queueId: String,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    iconSize: Dp = 18.dp,
    background: Color = PlayBackground,
    tint: Color = Color.White,
    faceModifier: Modifier = Modifier,
    playLabel: String = "播放",
    songs: List<OnlineSong>? = null,
    enabled: Boolean = true,
) {
    val (_, playing, loading) = rememberQueuePlayback(queueId)
    Box(
        modifier = modifier
            .clickable(
                enabled = enabled && !loading,
                role = Role.Button,
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
            ) {
                playCardQueue(queueId, songs, onPlay)
            }
            .then(faceModifier)
            .size(size)
            .clip(CircleShape)
            .background(background),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            MeloraWaitingIndicator(
                modifier = Modifier.size(iconSize),
                color = tint,
                strokeWidth = 1.8.dp,
            )
        } else {
            Icon(
                imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (playing) "暂停" else playLabel,
                tint = tint,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}
