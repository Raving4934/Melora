package com.leyu.melora.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue

import com.leyu.melora.ui.common.contentPressFeedback
import com.leyu.melora.ui.common.pageLink
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.BadgePill

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import com.leyu.melora.ui.common.MeloraIcons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.runtime.Composable
import com.leyu.melora.playback.sdk.CatalogMetadata
import coil3.compose.AsyncImage
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.testTag
import kotlin.math.roundToInt
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.R
import com.leyu.melora.playback.AudioSpecification
import com.leyu.melora.playback.QualityBadgeMode
import com.leyu.melora.playback.sdk.LxScriptPool
import com.leyu.melora.playback.LyricLine
import com.leyu.melora.playback.PlayMode
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.UiTrack
import com.leyu.melora.playback.PlayerUiState
import com.leyu.melora.playback.TrackRegistry
import com.leyu.melora.playback.PlayerLyric
import com.leyu.melora.playback.PlayerCoverStyle
import java.util.Locale

/** 歌曲状态和歌词流分开发射时，绝不能短暂显示上一首歌词。 */
internal fun currentPlayerLyric(uid: String?, lyric: PlayerLyric?): PlayerLyric? =
    lyric?.takeIf { it.uid == uid && it.lines.isNotEmpty() }

internal const val MiniLyricStatusDelayMs = 380L

// 切歌与歌词回填分开发生。只在换曲、缺词与有词之间切换时淡入，逐字进度不参与。
@Composable
internal fun rememberMiniLyricOpacity(uid: String?, pending: Boolean, animate: Boolean): State<Float>? {
    val opacity = remember(uid, pending) { Animatable(if (animate) 0f else 1f) }
    var ready by remember(opacity) { mutableStateOf(!pending) }
    LaunchedEffect(opacity, animate) {
        if (!ready) {
            delay(MiniLyricStatusDelayMs)
            ready = true
        }
        if (!animate) opacity.snapTo(1f)
        else if (opacity.value < 1f) opacity.animateTo(1f, tween(160))
    }
    return if (ready) opacity.asState() else null
}

internal fun fullPlayerLyricsOrFallback(track: UiTrack?, lyrics: List<LyricLine>): List<LyricLine> =
    lyrics.ifEmpty {
        listOf(
            LyricLine(0L, "暂无歌词"),
            LyricLine(2_000L, track?.title ?: "纯净音乐体验"),
            LyricLine(4_000L, track?.artist ?: "静候聆听"),
        )
    }

/** 普通/沉浸 page0 共用来源文案；缓存由真实命中标记判断，不根据资源 ID 猜测。 */
internal data class PlaybackSourceInfo(val name: String, val hint: String? = null) {
    val summary: String get() = "播放源：" + listOfNotNull(name, hint).joinToString(" · ")
}

internal fun playbackSourceInfo(state: PlayerUiState, autoSwitch: Boolean): PlaybackSourceInfo {
    if (state.resolving) return PlaybackSourceInfo("正在解析…")
    if (state.fromCompleteCache) return PlaybackSourceInfo("缓存")
    val id = state.resolvedBy?.trim().orEmpty()
    val source = when {
        id.isBlank() || id.equals("legacy", true) || id.equals("unverified", true) -> "未知/缓存"
        id == "local" -> "本地下载"
        id == "localmedia" -> "本地媒体"
        !id.startsWith("lx:", ignoreCase = true) -> "未知音源"
        else -> id.substring(3).substringBefore(':').trim().let { scriptId ->
            if (scriptId.isBlank()) "未知音源"
            else LxScriptPool.scriptDisplayName(scriptId) ?: scriptId.removeSuffix(".js")
        }
    }
    val switchedPlatform = state.resolvedPlatform
        ?.takeIf { it in PlatformSource.musicIds && it != state.current?.source }
        ?.let { " · ${platformLabel(it)}" }.orEmpty()
    val switchHint = if (autoSwitch && state.resolvedBy !in TrackRegistry.LOCAL_RESOURCE_IDS) "已启用自动换源" else null
    return PlaybackSourceInfo(source + switchedPlatform, switchHint)
}

internal fun platformLabel(source: String?, fallback: String = "本地音频"): String = when (source) {
    PlatformSource.Tencent.id -> "QQ 音乐"
    "local" -> "本地音频"
    else -> PlatformSource.musicPlatform(source)?.officialLabel ?: fallback
}

internal fun AudioSpecification.playerSpecificationLabel(): String = buildList {
    if (bitDepth > 0) add("$bitDepth-bit")
    sampleRateLabel?.let { add(it) }
    codecLabel?.let { add(it) }
    bitrateLabel()?.let { add(it) }
}.joinToString(" · ")

internal fun AudioSpecification.sourceFormatParts(): List<String> = listOfNotNull(
    codecLabel,
    bitDepth.takeIf { it > 0 }?.let { "$it bit" },
    sampleRateLabel,
)

internal fun AudioSpecification.bitrateLabel(): String? =
    displayBitrateKbps?.let { String.format(Locale.ROOT, "%,d kbps", it) }
        ?: bitrate.takeIf { it > 0 }?.let { "$it bps" }

@Composable
internal fun AudioSpecificationLine(specification: AudioSpecification?, modifier: Modifier = Modifier) {
    val label = remember(specification) { specification?.playerSpecificationLabel().orEmpty() }
    val lineHeight = 18.sp
    Text(
        text = label,
        modifier = modifier.fillMaxWidth().heightIn(min = with(LocalDensity.current) { lineHeight.toDp() }),
        color = FullPlayerTextMuted,
        style = TextStyle(
            fontSize = 12.sp,
            lineHeight = lineHeight,
            letterSpacing = 0.15.sp,
            fontFeatureSettings = "tnum",
            lineBreak = LineBreak.Paragraph,
        ),
    )
}

internal val PlayerInfoLinkShape = RoundedCornerShape(11.dp)

@Composable
internal fun TrackCredits(
    track: UiTrack?,
    artwork: PlayerArtwork,
    onOpenAlbum: (String) -> Unit,
    onOpenArtist: ((String) -> Unit)?,
    compact: Boolean,
) {
    val album = track?.album?.takeIf { it.isNotBlank() }
    val artist = track?.artist?.takeIf { it.isNotBlank() }
    val size = if (compact) 48.dp else 58.dp
    val ink = FullPlayerTextPrimary
    val albumShape = RoundedCornerShape(11.dp)
    val thumbnail = Modifier.size(size).background(ink.copy(alpha = 0.065f))
    var avatar by remember(artist) { mutableStateOf<String?>(null) }
    LaunchedEffect(artist) { avatar = artist?.let { CatalogMetadata.artist(it)?.image } }

    CreditRow("收录专辑", album, "未知专辑", "查看专辑歌曲", onOpenAlbum, compact) {
        artwork.Draw(
            Modifier.clip(albumShape).border(0.5.dp, ink.copy(alpha = 0.10f), albumShape).then(thumbnail),
            PlayerCoverStyle.Default,
        )
    }
    Spacer(Modifier.height(if (compact) 6.dp else 10.dp))
    CreditRow("主创艺术家", artist, "未知艺术家", "查看歌手歌曲", onOpenArtist, compact) {
        Box(
            Modifier.clip(CircleShape).border(0.5.dp, ink.copy(alpha = 0.10f), CircleShape).then(thumbnail),
            contentAlignment = Alignment.Center,
        ) {
            val initial = artist?.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()
            if (initial != null) {
                Text(initial.toString(), Modifier.clearAndSetSemantics {}, color = FullPlayerTextMuted,
                    fontSize = 21.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            } else {
                Icon(DuotoneIcons.Account, null, tint = FullPlayerTextMuted, modifier = Modifier.size(size / 2))
            }
            if (!avatar.isNullOrBlank()) {
                AsyncImage(avatar, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
    }
}

@Composable
private fun CreditRow(
    label: String,
    name: String?,
    fallback: String,
    action: String,
    onOpen: ((String) -> Unit)?,
    compact: Boolean,
    artwork: @Composable () -> Unit,
) {
    val enabled = name != null && onOpen != null
    val nameStyle = LocalTextStyle.current.copy(
        fontSize = if (compact) 15.sp else 17.sp, lineHeight = if (compact) 21.sp else 23.sp,
        fontWeight = FontWeight.SemiBold,
    )
    // minLines 的默认字形高度与中英文混排不同，按同一字体量出两行的实际空间。
    val nameHeight = with(LocalDensity.current) {
        rememberTextMeasurer().measure("国Ag\n国Ag", nameStyle).size.height.toDp()
    }
    Row(
        Modifier.fillMaxWidth().clip(PlayerInfoLinkShape)
            .pageLink(enabled = enabled) { if (name != null) onOpen?.invoke(name) },
        horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 16.dp),
    ) {
        artwork()
        Column(Modifier.weight(1f).padding(top = if (compact) 2.dp else 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, color = FullPlayerTextMuted, fontSize = 12.sp, lineHeight = 17.sp, letterSpacing = 0.45.sp)
            Text(name ?: fallback, Modifier.height(nameHeight), color = FullPlayerTextPrimary,
                style = nameStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (enabled) {
            Icon(MeloraIcons.ChevronRight, action, tint = FullPlayerTextMuted,
                modifier = Modifier.padding(top = if (compact) 15.dp else 20.dp).size(18.dp))
        }
    }
}

@Composable
internal fun AudioInfoSection(
    platformName: String,
    audioSpec: AudioSpecification?,
    source: PlaybackSourceInfo,
    lyricSource: String,
    inlineHint: Boolean,
    onOpenAudioSignal: () -> Unit,
    compact: Boolean = false,
) {
    val colors = LocalPlayerColors.current
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(top = if (compact) 8.dp else 19.dp, bottom = if (compact) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.GraphicEq, null, tint = colors.textPrimary, modifier = Modifier.size(19.dp))
            Text("音频信息", Modifier.padding(start = 7.dp, end = 16.dp).semantics { heading() },
                fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.4.sp,
                fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            HorizontalDivider(Modifier.weight(1f), color = colors.divider)
        }
        AudioInfoRow("歌曲来源") { InfoValue(platformName) }
        AudioInfoRow(
            "播放音质",
            modifier = Modifier.clip(PlayerInfoLinkShape).pageLink(
                onClickLabel = stringResource(R.string.audio_signal_open),
                onClick = onOpenAudioSignal,
            ),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                audioSpec?.qualityBadge?.let { badge ->
                    BadgePill(badge, mode = QualityBadgeMode.Compact, outlineInk = colors.textSecondary)
                }
                AudioQualitySummary(audioSpec, Modifier.weight(1f))
                Icon(MeloraIcons.ChevronRight, null, Modifier.size(18.dp), tint = colors.textSecondary)
            }
        }
        AudioInfoRow("播放源", twoLines = !inlineHint) {
            Text(
                buildAnnotatedString {
                    append(source.name)
                    source.hint?.let {
                        withStyle(SpanStyle(color = colors.textSecondary, fontSize = if (inlineHint) 13.sp else 11.5.sp,
                            fontWeight = FontWeight.Normal)) {
                            append(if (inlineHint) " · " else "\n")
                            append(it)
                        }
                    }
                },
                color = colors.textPrimary, textAlign = TextAlign.End, fontSize = 13.5.sp, lineHeight = 20.sp,
                fontWeight = FontWeight.Medium, minLines = if (inlineHint) 1 else 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        AudioInfoRow("歌词来源") { InfoValue(lyricSource) }
    }
}

@Composable
private fun AudioQualitySummary(specification: AudioSpecification?, modifier: Modifier) {
    val style = infoValueStyle()
    val measurer = rememberTextMeasurer()
    val candidates = remember(specification) {
        val format = specification?.sourceFormatParts().orEmpty().ifEmpty { listOfNotNull(specification?.bitrateLabel()) }
        val codecAndRate = listOfNotNull(specification?.codecLabel, specification?.sampleRateLabel)
        (listOf(format.joinToString(" · "), codecAndRate.joinToString(" · ")) + format)
            .filter(String::isNotEmpty).distinct()
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterEnd) {
        // 只展示能完整读出的规格。窄窗和大字不截断单位，完整信息仍可在信号链查看。
        val summary = candidates.firstOrNull {
            measurer.measure(it, style, softWrap = false, maxLines = 1).size.width <= constraints.maxWidth
        } ?: "—"
        val full = candidates.firstOrNull()
        val semantics = if (full != null && summary != full) Modifier.semantics { contentDescription = full } else Modifier
        Text(summary, semantics.fillMaxWidth(), color = FullPlayerTextPrimary, style = style, softWrap = false, maxLines = 1)
    }
}

@Composable
private fun AudioInfoRow(
    label: String,
    modifier: Modifier = Modifier,
    twoLines: Boolean = false,
    value: @Composable () -> Unit,
) {
    // 根据字号预留固定高度，保持解析前后的行距稳定。
    val line = with(LocalDensity.current) { 20.sp.toDp() }
    val height = if (twoLines) line * 2 + 20.dp else maxOf(44.dp, line * 2 + 4.dp)
    Row(modifier.fillMaxWidth().heightIn(min = height), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = FullPlayerTextMuted, fontSize = 13.sp, lineHeight = 20.sp, minLines = if (twoLines) 2 else 1)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { value() }
    }
}

@Composable
private fun infoValueStyle() = LocalTextStyle.current.copy(
    fontSize = 13.5.sp, lineHeight = 20.sp, textAlign = TextAlign.End,
    fontFeatureSettings = "tnum", lineBreak = LineBreak.Paragraph,
)

@Composable
private fun InfoValue(text: String) = Text(text, color = FullPlayerTextPrimary, style = infoValueStyle())

internal val CompactLandscapeTitleSize = 20.sp

@Composable
internal fun CompactPlaybackDevice(onClick: () -> Unit, iconOnly: Boolean = false) {
    val label = stringResource(R.string.audio_signal_device)
    val tint = FullPlayerTextMuted
    val interactions = remember { MutableInteractionSource() }
    val button = Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp)
        .clickable(interactionSource = interactions, indication = null, role = Role.Button, onClick = onClick)
        .contentPressFeedback(interactions)
        .semantics { contentDescription = label }
    if (iconOnly) {
        Box(button.padding(top = 3.dp, end = 4.dp), contentAlignment = Alignment.TopEnd) {
            Icon(MeloraIcons.PlaybackDevice, null, Modifier.size(18.dp), tint = tint)
        }
        return
    }
    Row(
        modifier = button,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(MeloraIcons.PlaybackDevice, null, Modifier.size(18.dp), tint = tint)
        Text(
            label, color = tint, fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
internal fun CompactLandscapeControls(
    scrollState: ScrollState,
    heading: @Composable () -> Unit,
    transport: (@Composable () -> Unit)?,
    artwork: @Composable () -> Unit,
) {
    Layout(
        content = {
            heading()
            artwork()
            transport?.invoke()
        },
        modifier = Modifier.widthIn(max = 376.dp).fillMaxSize().verticalScroll(scrollState),
    ) { slots, constraints ->
        val (titleSlot, coverSlot) = slots
        // fillMaxSize 在滚动层外保留视口高度。先测实际控制栏，包含换行的次级按钮和系统字体缩放。
        val width = constraints.maxWidth
        val viewport = constraints.minHeight
        val loose = constraints.copy(minHeight = 0, minWidth = 0)
        // 进度与控制位于两栏下方时，左栏只留封面和固定高度的曲目信息。
        if (transport == null) {
            val title = titleSlot.measure(loose)
            val gap = 6.dp.roundToPx()
            val available = viewport - title.height - gap
            val side = minOf(width, CompactLandscapeArtworkMaxSide.roundToPx(), available.coerceAtLeast(56.dp.roundToPx()))
            val cover = coverSlot.measure(Constraints.fixed(side, side))
            val height = maxOf(viewport, side + gap + title.height)
            val top = (height - side - title.height - gap) / 2
            return@Layout layout(width, height) {
                cover.placeRelative((width - side) / 2, top)
                title.placeRelative(0, top + side + gap)
            }
        }
        val controls = slots[2].measure(loose)
        val room = viewport - controls.height
        val gap = 8.dp.roundToPx()
        val minimumSide = 48.dp.roundToPx()
        val inlineLimit = compactLandscapeInlineCoverLimit(width.toDp(), CompactLandscapeTitleSize.toDp())
        val inline = inlineLimit != null
        val fraction = if (inline) 0.45f else 0.32f
        val preferredSide = (viewport * fraction).roundToInt().coerceIn(minimumSide, CompactLandscapeArtworkMaxSide.roundToPx())
        val inlineSide = inlineLimit?.let {
            minOf(it.roundToPx(), preferredSide, (room - gap).coerceAtLeast(minimumSide))
        }
        val titleOffset = inlineSide?.let { it + CompactLandscapeHeadingGap.roundToPx() } ?: 0
        val title = titleSlot.measure(loose.copy(maxWidth = width - titleOffset))
        val side = inlineSide ?: minOf(width, preferredSide, (room - title.height - 2 * gap).coerceAtLeast(minimumSide))
        val cover = coverSlot.measure(Constraints.fixed(side, side))

        val groupHeight = if (inline) maxOf(title.height, side) else title.height + gap + side
        val height = maxOf(viewport, groupHeight + gap + controls.height)
        val controlsY = height - controls.height
        // 封面与标题共享进度条上方的空间，接近方屏的窗口也均分上下留白。
        val groupY = (controlsY - gap - groupHeight) / 2
        layout(width, height) {
            title.placeRelative(titleOffset, if (inline) groupY + (groupHeight - title.height) / 2 else groupY)
            if (inline) cover.placeRelative(0, groupY + (groupHeight - side) / 2)
            else cover.placeRelative((width - side) / 2, groupY + title.height + gap)
            controls.placeRelative(0, controlsY)
        }
    }
}

internal val PlayMode.controlIcon
    get() = when (this) {
        PlayMode.List -> MeloraIcons.Repeat
        PlayMode.Single -> MeloraIcons.RepeatOne
        PlayMode.Shuffle -> MeloraIcons.Shuffle
    }

internal val PlayerSecondaryControlsBottomPadding = 4.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FullPlayerControls(
    playing: Boolean,
    onPrevious: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    mode: PlayMode,
    effectActive: Boolean,
    onCycleMode: () -> Unit,
    onShowTimer: () -> Unit,
    onOpenEffects: () -> Unit,
    onOpenQueue: () -> Unit,
    onShowMore: () -> Unit,
    queueOpen: Boolean,
    compact: Boolean,
    shared: Boolean,
    compactLandscape: Boolean,
    gap: Dp,
) {
    val skipBurstGate = remember { PlayerSkipBurstGate() }
    val skipSize = if (shared) 25.dp else if (compact) 28.dp else 38.dp
    val toggleIconSize = if (shared) 34.dp else if (compact) 40.dp else 54.dp
    val skipTint = FullPlayerTextPrimary.copy(alpha = if (compact) 0.84f else 1f)
    val iconSize = if (compact) 19.dp else 22.dp
    val mutedTint = FullPlayerTextMuted.copy(alpha = if (compact) 0.72f else 1f)

    @Composable
    fun Primary(button: Modifier, toggle: Modifier) {
        IconButton(onClick = { if (skipBurstGate.tryAcquire(SystemClock.uptimeMillis())) onPrevious() }, modifier = button) {
            Icon(Icons.Rounded.SkipPrevious, "上一首", tint = skipTint, modifier = Modifier.size(skipSize))
        }
        IconButton(onClick = onToggle, modifier = toggle) {
            Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "暂停" else "播放",
                tint = FullPlayerTextPrimary, modifier = Modifier.size(toggleIconSize))
        }
        IconButton(onClick = { if (skipBurstGate.tryAcquire(SystemClock.uptimeMillis())) onNext() }, modifier = button) {
            Icon(Icons.Rounded.SkipNext, "下一首", tint = skipTint, modifier = Modifier.size(skipSize))
        }
    }

    @Composable
    fun PlaybackOptions(button: Modifier) {
        IconButton(onClick = onCycleMode, modifier = button) {
            Icon(mode.controlIcon, "循环模式", tint = mutedTint, modifier = Modifier.size(iconSize))
        }
        if (!shared) {
            IconButton(onClick = onShowTimer, modifier = button) {
                Icon(MeloraIcons.Timer, "定时与播放设置", tint = mutedTint, modifier = Modifier.size(iconSize))
            }
        }
        IconButton(onClick = onOpenEffects, modifier = button) {
            Icon(MeloraIcons.Effects, if (effectActive) "音效已开启" else "音效设置",
                tint = if (effectActive) FullPlayerTextPrimary else mutedTint, modifier = Modifier.size(iconSize))
        }
    }

    @Composable
    fun QueueAndMore(button: Modifier) {
        IconButton(onClick = onOpenQueue, modifier = button) {
            Icon(MeloraIcons.Queue, if (queueOpen) "收起播放队列" else "播放队列",
                tint = if (queueOpen) FullPlayerTextPrimary else mutedTint, modifier = Modifier.size(iconSize))
        }
        IconButton(onClick = onShowMore, modifier = button) {
            Icon(MeloraIcons.More, "更多操作", tint = mutedTint, modifier = Modifier.size(iconSize))
        }
    }

    if (shared) {
        Layout(
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("player-compact-shared-transport"),
            content = {
                PlaybackOptions(Modifier)
                Primary(Modifier, Modifier)
                QueueAndMore(Modifier)
            },
        ) { buttons, constraints ->
            // 按边界取整，避免等权分配把所有余数像素堆到主键同一侧。
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            fun edge(index: Int) = (width.toFloat() * index / buttons.size).roundToInt()
            val slots = buttons.mapIndexed { index, button ->
                button.measure(Constraints.fixed(edge(index + 1) - edge(index), height))
            }
            layout(width, height) {
                slots.forEachIndexed { index, slot -> slot.placeRelative(edge(index), 0) }
            }
        }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
            Primary(Modifier, Modifier.size(if (compact) 52.dp else 68.dp))
        }
        Spacer(Modifier.height(gap))
        val actions = Modifier.fillMaxWidth().padding(bottom = PlayerSecondaryControlsBottomPadding)
        @Composable fun Secondary(cell: Modifier) {
            val button = if (compact) cell.size(40.dp) else cell
            PlaybackOptions(button)
            QueueAndMore(button)
        }
        if (compactLandscape) {
            // 横屏左栏可滚动，极窄时保留按钮触控宽度。
            FlowRow(actions, horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Secondary(Modifier)
            }
        } else {
            // 单栏的控制区固定在底部，窄窗等分五格，常规宽度保留原尺寸。
            Row(actions, horizontalArrangement = Arrangement.SpaceBetween) {
                Secondary(Modifier.weight(1f, fill = false))
            }
        }
    }
}
