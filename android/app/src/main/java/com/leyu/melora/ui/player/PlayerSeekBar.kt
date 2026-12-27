package com.leyu.melora.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp

internal enum class PlayerSeekLayout { Standard, Mini, Shared }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerSeekBar(
    trackUid: String?,
    position: State<Long>,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    activeColor: Color,
    inactiveColor: Color,
    clockColor: Color,
    clockSize: TextUnit,
    enabled: Boolean = true,
    layout: PlayerSeekLayout = PlayerSeekLayout.Standard,
    clockLineHeight: TextUnit = LocalTextStyle.current.lineHeight,
) = key(trackUid) {
    // 固定 0..1，媒体从未知时长切到实测时长时保留同一 Slider 和手势。
    val slider = remember { SliderState() }
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val canSeek = enabled && durationMs > 0
    LaunchedEffect(canSeek) {
        if (!canSeek) dragFraction = null
    }
    val positionMs by position
    val previewMs = dragFraction?.let { (it.toDouble() * durationMs).toLong() } ?: positionMs
    val fraction = dragFraction ?: if (durationMs > 0) {
        (positionMs.toDouble() / durationMs).toFloat().coerceIn(0f, 1f)
    } else 0f
    SideEffect { slider.value = fraction }

    val clockStyle = LocalTextStyle.current.copy(fontSize = clockSize, lineHeight = clockLineHeight, fontFeatureSettings = "tnum")
    val clock: @Composable (String) -> Unit = { text ->
        Text(text, style = clockStyle, color = clockColor, maxLines = 1)
    }
    val mini = layout == PlayerSeekLayout.Mini
    val seekHeight = when (layout) {
        PlayerSeekLayout.Standard -> 20.dp
        PlayerSeekLayout.Mini -> 16.dp
        PlayerSeekLayout.Shared -> 38.dp
    }
    val seek: @Composable (Modifier) -> Unit = { modifier ->
        val barHeight = if (mini && dragFraction != null) 4.dp else 2.5.dp
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
            Slider(
                state = slider,
                onValueChange = { dragFraction = it },
                onValueChangeFinished = {
                    if (canSeek) dragFraction?.let { onSeek((it.toDouble() * durationMs).toLong()) }
                    dragFraction = null
                },
                enabled = canSeek,
                colors = SliderDefaults.colors(activeTrackColor = activeColor, inactiveTrackColor = inactiveColor),
                thumb = {},
                track = {
                    Box(
                        Modifier.fillMaxWidth().height(if (layout == PlayerSeekLayout.Standard) barHeight else seekHeight),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Box(
                            Modifier.fillMaxWidth().height(barHeight)
                                .clip(RoundedCornerShape(if (mini) 2.dp else 1.5.dp))
                                .background(inactiveColor),
                        ) {
                            Box(Modifier.fillMaxWidth(fraction).height(barHeight).background(activeColor))
                        }
                    }
                },
                modifier = modifier.height(seekHeight)
                    .testTag(if (mini) "player-mini-seek-slider" else "player-seek-slider")
                    .semantics {
                        val range = 0f..durationMs.coerceAtLeast(1L).toFloat()
                        val displayed = previewMs.toFloat().coerceIn(range)
                        progressBarRangeInfo = ProgressBarRangeInfo(displayed, range)
                        if (canSeek) setProgress { requested ->
                            val target = requested.toLong().coerceIn(0L, durationMs)
                            if (target == previewMs) false else {
                                onSeek(target)
                                true
                            }
                        }
                    },
            )
        }
    }

    val stackedClocks: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth()) {
            seek(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp)) {
                clock(formatClock(previewMs))
                Spacer(Modifier.weight(1f))
                clock(formatClock(durationMs))
            }
        }
    }
    if (layout == PlayerSeekLayout.Standard) {
        stackedClocks()
    } else {
        val total = if (durationMs > 0) formatClock(durationMs, padMinutes = !mini) else "--:--"
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        // 两端按总时长的位数留宽，分钟位数变化时滑轨位置保持稳定。
        val clockWidth = remember(total, mini, measurer, clockStyle, density) {
            with(density) {
                val totalWidth = measurer.measure(total, clockStyle).size.width
                if (total == "--:--" && !mini) {
                    maxOf(totalWidth, measurer.measure(formatClock(0), clockStyle).size.width).toDp()
                } else totalWidth.toDp()
            }
        }
        val gap = 10.dp
        val inlineClocks: @Composable () -> Unit = {
            Row(
                Modifier.fillMaxWidth().padding(top = if (mini) 2.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                Box(
                    modifier = if (mini) Modifier.widthIn(min = clockWidth) else Modifier.width(clockWidth),
                    contentAlignment = if (mini) Alignment.CenterEnd else Alignment.CenterStart,
                ) {
                    clock(formatClock(previewMs, padMinutes = !mini))
                }
                seek(Modifier.weight(1f))
                if (mini) clock(total)
                else Box(Modifier.width(clockWidth), contentAlignment = Alignment.CenterEnd) { clock(total) }
            }
        }
        if (mini) {
            inlineClocks()
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth >= (clockWidth + gap) * 2 + 72.dp) inlineClocks() else stackedClocks()
            }
        }
    }
}
