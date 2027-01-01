package com.leyu.melora.ui.player

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ScrollAxisRange
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.horizontalScrollAxisRange
import androidx.compose.ui.semantics.scrollBy
import androidx.compose.ui.semantics.scrollToIndex
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.R
import com.leyu.melora.playback.PlayerCoverStyle
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

private val CoverCardPadding = 7.dp
private val PickerGutter = 20.dp
private val CoverCardLabelSize = 12.sp
private val CoverCardShape = RoundedCornerShape(15.dp)
private val CoverCheckSize = 13.dp
private val CoverCheckGap = 4.dp
private val CoverPickerEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

// 焦点由卡片自己归中，避免滚动容器同时尝试将焦点拖到边缘。
private val CoverFanFocusPolicy = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

private val PlayerCoverStyle.pickerLabel: String
    get() = when (this) {
        PlayerCoverStyle.Default -> "默认方形"
        PlayerCoverStyle.Circle -> "圆形裁切"
        PlayerCoverStyle.Vinyl -> "黑胶唱片"
        PlayerCoverStyle.FluidGlow -> "流体光晕"
        PlayerCoverStyle.LiquidPlanet -> "液态星球"
    }

/** 横向浏览只移动焦点，轻点或长按分别应用普通或扩散封面。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerCoverPicker(
    selected: PlayerCoverStyle,
    artwork: PlayerArtwork,
    immersive: Boolean,
    motionEnabled: Boolean,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    onSelect: (PlayerCoverStyle) -> Unit,
    onToggleImmersive: () -> Unit,
    onDismiss: () -> Unit,
    diffusionEnabled: Boolean = false,
    onSelectDiffusion: ((PlayerCoverStyle) -> Unit)? = null,
) {
    val colors = LocalPlayerColors.current
    val selectDiffusion = onSelectDiffusion?.takeUnless { MeloraAppearance.isEInk }
    val diffusionActive = diffusionEnabled && selectDiffusion != null
    val selectionHint = stringResource(
        when {
            selectDiffusion == null -> R.string.player_cover_tap_hint
            diffusionActive -> R.string.player_cover_diffusion_active_hint
            else -> R.string.player_cover_diffusion_hint
        },
    )
    val sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val closeSheet = rememberSheetDismiss(sheetState)
    MeloraBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        // 透明抽屉没有底板，遮住下层的进度和操作按钮，避免与主题选项叠字。
        scrimColor = colors.background.copy(alpha = if (MeloraAppearance.isEInk) 1f else 0.94f),
        dragHandle = null,
    ) {
        BoxWithConstraints(Modifier.widthIn(max = 620.dp).fillMaxWidth().align(Alignment.CenterHorizontally)) {
            // 横屏把操作放在标题两侧，窄窗、大字号下整张抽屉仍可一起滚动。
            val compact = maxWidth >= 520.dp && maxHeight < 420.dp
            val heading: @Composable () -> Unit = {
                Column(
                    Modifier.widthIn(max = if (compact) maxWidth * 0.46f else maxWidth)
                        .testTag("player-cover-heading"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("封面类型", color = colors.textPrimary, fontSize = 20.sp, lineHeight = 24.sp,
                        fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
                    Text(selectionHint, color = colors.textSecondary, fontSize = 11.sp,
                        lineHeight = 15.sp, textAlign = TextAlign.Center)
                }
            }
            val toggle: @Composable () -> Unit = {
                TextButton(
                    onClick = { closeSheet(onToggleImmersive) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("player-cover-immersive"),
                ) {
                    Text(if (immersive) "退出沉浸模式" else "进入沉浸模式", color = colors.textPrimary, fontSize = 14.sp)
                }
            }
            val cancel: @Composable () -> Unit = {
                TextButton(
                    onClick = { closeSheet(onDismiss) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("player-cover-cancel"),
                ) {
                    Text("取消", color = colors.textSecondary, fontSize = 12.sp)
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(vertical = if (compact) 6.dp else 14.dp)
                    .verticalScroll(rememberScrollState()).testTag("player-cover-picker"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (compact) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { cancel() }
                        heading()
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { toggle() }
                    }
                } else heading()
                PlayerCoverCards(
                    selected = selected,
                    artwork = artwork,
                    motionEnabled = motionEnabled && !MeloraAppearance.isEInk,
                    diffusionActive = diffusionActive,
                    onSelect = { style -> closeSheet { onSelect(style) } },
                    onSelectDiffusion = if (selectDiffusion == null) null else {
                        { style -> closeSheet { selectDiffusion(style) } }
                    },
                )
                Text("主题模式", color = colors.textSecondary, fontSize = 11.sp,
                    modifier = Modifier.padding(top = if (compact) 4.dp else 10.dp, bottom = 8.dp))
                PlayerCoverThemes(themeMode, onThemeModeChange)
                if (!compact) {
                    Spacer(Modifier.height(5.dp))
                    toggle()
                    cancel()
                }
            }
        }
    }
}

@Composable
private fun PlayerCoverThemes(themeMode: ThemeMode, onThemeModeChange: (ThemeMode) -> Unit) {
    val colors = LocalPlayerColors.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = PickerGutter).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        ThemeMode.entries.forEach { mode ->
            val current = mode == themeMode
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                    .background(if (current) colors.cardSelected else colors.cardSurface)
                    .border(1.dp, if (current) colors.textPrimary.copy(alpha = 0.6f) else colors.outline, RoundedCornerShape(14.dp))
                    .selectable(selected = current, role = Role.RadioButton,
                        onClick = { onThemeModeChange(mode) })
                    .testTag("player-cover-theme-${mode.storageValue}")
                    .heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(when (mode) {
                    ThemeMode.Auto -> "跟随系统"
                    ThemeMode.Light -> "浅色"
                    ThemeMode.Dark -> "深色"
                }, color = if (current) colors.textPrimary else colors.textSecondary,
                    fontSize = 12.sp, fontWeight = if (current) FontWeight.Medium else FontWeight.Normal)
            }
        }
    }
}

private fun coverPickerTile(colors: PlayerColors, eInk: Boolean): Color = when {
    eInk -> Color.White
    colors.isDark -> lerp(colors.background, Color.White, 0.09f)
    else -> lerp(colors.background, Color.White, 0.83f)
}

@Composable
private fun PlayerCoverCards(
    selected: PlayerCoverStyle,
    artwork: PlayerArtwork,
    motionEnabled: Boolean,
    diffusionActive: Boolean,
    onSelect: (PlayerCoverStyle) -> Unit,
    onSelectDiffusion: ((PlayerCoverStyle) -> Unit)?,
) {
    val density = LocalDensity.current
    val options = PlayerCoverStyle.entries
    val gap = 9.dp
    val labelStyle = LocalTextStyle.current.copy(
        fontSize = CoverCardLabelSize,
        lineHeight = 18.sp,
        textAlign = TextAlign.Center,
    )
    val labelVariants = remember(labelStyle) {
        options.flatMap { option ->
            listOf(FontWeight.Normal, FontWeight.Medium).map { weight ->
                option.pickerLabel to labelStyle.copy(fontWeight = weight)
            }
        }
    }
    val measurer = rememberTextMeasurer(cacheSize = labelVariants.size * 2)
    // 实测字形与字距，给选中勾号和系统大字号留出位置。
    val titleWidth = with(density) {
        labelVariants.maxOf { (label, style) ->
            measurer.measure(label, style, softWrap = false).size.width
        }.toDp()
    }
    val minWideCardWidth = maxOf(92.dp, titleWidth + CoverCheckSize + CoverCheckGap + CoverCardPadding * 2 + 4.dp)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val viewportWidth = constraints.maxWidth
        val gutter = minOf(PickerGutter, maxWidth / 8)
        val innerWidth = (viewportWidth - with(density) { 2 * gutter.roundToPx() }).coerceAtLeast(1)
        val gapPx = with(density) { gap.roundToPx() }
        val gaps = gapPx * options.lastIndex
        val wide = innerWidth >= with(density) { minWideCardWidth.roundToPx() } * options.size + gaps
        val cardWidth = if (wide) {
            (innerWidth - gaps) / options.size
        } else with(density) {
            (maxWidth * 0.2915f).coerceIn(92.dp, 136.dp).coerceAtMost(maxWidth).roundToPx()
        }
        val labelHeight = with(density) {
            val labelWidth = (cardWidth - CoverCardPadding.roundToPx() * 2 -
                CoverCheckSize.roundToPx() - CoverCheckGap.roundToPx()).coerceAtLeast(1)
            val constraint = Constraints(maxWidth = labelWidth)
            labelVariants.maxOf { (label, style) ->
                measurer.measure(label, style, constraints = constraint).size.height
            }.toDp()
        }
        key(wide, viewportWidth, cardWidth, selected) {
            PlayerCoverFan(
                selected = selected,
                artwork = artwork,
                wide = wide,
                cardWidth = cardWidth,
                gap = gapPx,
                motionEnabled = motionEnabled,
                labelStyle = labelStyle,
                labelHeight = labelHeight,
                diffusionActive = diffusionActive,
                onSelect = onSelect,
                onSelectDiffusion = onSelectDiffusion,
            )
        }
    }
}

@Composable
private fun PlayerCoverFan(
    selected: PlayerCoverStyle,
    artwork: PlayerArtwork,
    wide: Boolean,
    cardWidth: Int,
    gap: Int,
    motionEnabled: Boolean,
    labelStyle: TextStyle,
    labelHeight: Dp,
    diffusionActive: Boolean,
    onSelect: (PlayerCoverStyle) -> Unit,
    onSelectDiffusion: ((PlayerCoverStyle) -> Unit)?,
) {
    val options = PlayerCoverStyle.entries
    val count = options.size
    val pitch = cardWidth * 1.065f
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val eInk = MeloraAppearance.isEInk
    val colors = LocalPlayerColors.current
    val scope = rememberCoroutineScope()
    val position = remember { mutableFloatStateOf(selected.ordinal.toFloat()) }
    val requests = remember { List(count) { FocusRequester() } }
    val interactions = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val scroll = rememberScrollableState { delta ->
        position.floatValue = wrapCoverPosition(position.floatValue + delta / pitch, count)
        delta
    }
    val fling = remember(pitch, motionEnabled) {
        object : FlingBehavior {
            override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
                val origin = position.floatValue
                val momentum = (initialVelocity * 0.10f / pitch).coerceIn(-0.67f, 0.67f)
                val target = (origin + momentum).roundToInt()
                alignCoverBy((target - origin) * pitch, motionEnabled)
                return 0f
            }
        }
    }
    fun centerCard(index: Int, animate: Boolean) {
        if (wide) {
            position.floatValue = index.toFloat()
        } else {
            scope.launch {
                scroll.scroll {
                    alignCoverBy(coverDistance(index, position.floatValue, count) * pitch, animate && motionEnabled)
                }
            }
        }
    }
    val dragged by interactions.collectIsDraggedAsState()
    LaunchedEffect(dragged, haptics) {
        if (dragged && !eInk) {
            snapshotFlow { position.floatValue.roundToInt() % count }.drop(1).collect {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
        }
    }
    val scrollModifier = if (wide) Modifier else Modifier.semantics {
        // 首尾仍可继续翻页，集合本身始终只报告真实的五个选项。
        horizontalScrollAxisRange = ScrollAxisRange(
            value = { position.floatValue + 1f },
            maxValue = { count + 1f },
            reverseScrolling = rtl,
        )
        scrollBy { x, _ ->
            if (x == 0f) false else {
                val step = if ((x > 0f) != rtl) 1 else -1
                centerCard((position.floatValue.roundToInt() + step + count) % count, animate = true)
                true
            }
        }
        scrollToIndex { index ->
            if (index !in options.indices) false else {
                centerCard(index, animate = false)
                true
            }
        }
    }.scrollable(
        state = scroll,
        orientation = Orientation.Horizontal,
        overscrollEffect = null,
        reverseDirection = !rtl,
        flingBehavior = fling,
        interactionSource = interactions,
        bringIntoViewSpec = CoverFanFocusPolicy,
    )
    Layout(
        modifier = Modifier.fillMaxWidth().clipToBounds().selectableGroup().testTag("player-cover-cards")
            .semantics { collectionInfo = CollectionInfo(1, count) }
            .then(scrollModifier),
        content = {
            options.forEach { style ->
                key(style.storageValue) {
                    val index = style.ordinal
                    val visible by remember {
                        derivedStateOf { wide || abs(coverDistance(index, position.floatValue, count)) < 1.9f }
                    }
                    PlayerCoverCard(
                        style = style,
                        artwork = artwork,
                        selected = style == selected,
                        labelStyle = labelStyle,
                        labelHeight = labelHeight,
                        modifier = Modifier.focusRequester(requests[index])
                            .onPreviewKeyEvent { event ->
                                if (wide || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                val step = when (event.key) {
                                    Key.DirectionLeft -> if (rtl) 1 else -1
                                    Key.DirectionRight -> if (rtl) -1 else 1
                                    else -> return@onPreviewKeyEvent false
                                }
                                requests[(index + step + count) % count].requestFocus()
                                true
                            }.semantics {
                                collectionItemInfo = CollectionItemInfo(0, 1, index, 1)
                                if (!visible) hideFromAccessibility()
                            },
                        onFocus = { centerCard(index, animate = true) },
                        onClick = { onSelect(style) },
                        onLongClick = onSelectDiffusion?.let { apply -> { apply(style) } },
                        diffusionActive = style == selected && diffusionActive,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val cards = measurables.map { it.measure(Constraints.fixedWidth(cardWidth)) }
        val top = if (wide) 10.dp.roundToPx() else 15.dp.roundToPx()
        val bottom = if (wide) 12.dp.roundToPx() else 23.dp.roundToPx()
        val height = constraints.constrainHeight(cards.maxOf { it.height } + top + bottom)
        val wideStart = (width - cardWidth * count - gap * (count - 1)) / 2f
        val centerStart = (width - cardWidth) / 2f
        layout(width, height) {
            val focus = position.floatValue
            cards.forEachIndexed { index, card ->
                val distance = if (wide) index - focus else coverDistance(index, focus, count)
                val magnitude = abs(distance)
                val side = magnitude.coerceAtMost(1f)
                val lift = (1f - side).pow(1.56f)
                val start = when {
                    wide -> wideStart + index * (cardWidth + gap)
                    // 完全淡出的卡片移出触控区，在下一边出现之前保留自己的语义节点。
                    magnitude >= 1.9f -> if (distance < 0f) -width.toFloat() - cardWidth else width * 2f
                    else -> centerStart + distance * pitch
                }
                val x = start.roundToInt()
                val direction = if (rtl) -1f else 1f
                val z = count - magnitude
                card.placeRelativeWithLayer(x, top, zIndex = z) {
                    transformOrigin = TransformOrigin(0.5f, 0.64f)
                    translationX = (start - x) * direction
                    if (motionEnabled) {
                        scaleX = 0.94f + 0.06f * lift
                        scaleY = scaleX
                        translationY = if (wide) (3f - 7f * lift).dp.toPx()
                            else (8f * side - 9f * lift + (magnitude - 1f).coerceAtLeast(0f) * 8f).dp.toPx()
                        rotationZ = direction * (if (wide) distance.coerceIn(-1f, 1f) * 3f
                            else (distance * 5.8f).coerceIn(-8.5f, 8.5f))
                    }
                    if (!wide) alpha = (1f - (magnitude - 1.4f) * 2f).coerceIn(0f, 1f)
                    if (!eInk) {
                        shape = CoverCardShape
                        shadowElevation = (2f + 2.5f * lift).dp.toPx()
                        val tint = Color.Black.copy(alpha = if (colors.isDark) 0.43f else 0.19f)
                        ambientShadowColor = tint
                        spotShadowColor = tint
                    }
                }
            }
        }
    }
}

private fun wrapCoverPosition(position: Float, count: Int): Float =
    ((position % count) + count) % count

private fun coverDistance(index: Int, position: Float, count: Int): Float =
    wrapCoverPosition(index - position + count / 2f, count) - count / 2f

private suspend fun ScrollScope.alignCoverBy(distance: Float, motionEnabled: Boolean) {
    if (!motionEnabled || abs(distance) < 0.5f) {
        scrollBy(distance)
        return
    }
    var consumed = 0f
    animate(0f, distance, animationSpec = tween(260, easing = CoverPickerEasing)) { offset, _ ->
        consumed += scrollBy(offset - consumed)
    }
}

@Composable
private fun PlayerCoverCard(
    style: PlayerCoverStyle,
    artwork: PlayerArtwork,
    selected: Boolean,
    labelStyle: TextStyle,
    labelHeight: Dp,
    modifier: Modifier,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    diffusionActive: Boolean,
) {
    val colors = LocalPlayerColors.current
    val eInk = MeloraAppearance.isEInk
    val diffusionState = if (diffusionActive) stringResource(R.string.player_cover_diffusion_active) else null
    var keyboardFocused by remember { mutableStateOf(false) }
    val strokeColor = when {
        keyboardFocused || eInk -> colors.textPrimary
        selected -> colors.textPrimary.copy(alpha = 0.55f)
        else -> colors.textPrimary.copy(alpha = 0.09f)
    }
    Column(
        modifier.heightIn(min = 48.dp).clip(CoverCardShape).background(coverPickerTile(colors, eInk))
            .border(
                if (keyboardFocused || selected) 1.2.dp else if (eInk) 1.dp else 0.6.dp,
                strokeColor,
                CoverCardShape,
            )
            .onFocusChanged {
                if (it.isFocused && !keyboardFocused) onFocus()
                keyboardFocused = it.isFocused
            }
            .semantics {
                this.selected = selected
                diffusionState?.let { stateDescription = it }
            }
            .combinedClickable(
                role = Role.RadioButton,
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = if (onLongClick == null) null else stringResource(R.string.player_cover_apply_diffusion),
            )
            .testTag("player-cover-${style.storageValue}").padding(CoverCardPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val previewRadius = 12
        val previewShape = if (artwork.hasImage) null else when (style) {
            PlayerCoverStyle.Default -> RoundedCornerShape(previewRadius.dp)
            PlayerCoverStyle.Circle -> CircleShape
            else -> null
        }
        NowPlayingArtwork(
            artwork, style,
            Modifier.widthIn(max = PlayerArtworkPreviewSide).fillMaxWidth().aspectRatio(1f)
                .testTag("player-cover-preview-${style.storageValue}")
                .then(if (previewShape == null) Modifier else {
                    Modifier.border(1.dp, colors.textPrimary.copy(alpha = 0.54f), previewShape)
                }),
            cornerRadius = previewRadius,
            motionEnabled = false,
        )
        Row(
            Modifier.fillMaxWidth().heightIn(min = maxOf(32.dp, labelHeight + 10.dp))
                .padding(top = 6.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected) {
                Icon(MeloraIcons.Check, contentDescription = null, tint = colors.textPrimary,
                    modifier = Modifier.size(CoverCheckSize).testTag("player-cover-check-${style.storageValue}"))
                Spacer(Modifier.width(CoverCheckGap))
            }
            Text(
                text = style.pickerLabel,
                color = colors.textPrimary,
                style = labelStyle.copy(fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal),
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}
