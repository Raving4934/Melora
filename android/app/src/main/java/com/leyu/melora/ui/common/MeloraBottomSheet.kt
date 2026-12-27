package com.leyu.melora.ui.common

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.leyu.melora.R
import com.leyu.melora.ui.theme.DarkGlass
import com.leyu.melora.ui.theme.LightSheetFrost
import com.leyu.melora.ui.theme.SheetFrost
import com.leyu.melora.ui.theme.SystemBarsVisibility
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch

/** 保留同一个状态与档位，手势阈值和业务确认回调始终读取最新值。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberMeloraBottomSheetState(
    skipPartiallyExpanded: Boolean = false,
    confirmValueChange: (SheetValue) -> Boolean = { true },
): SheetState {
    val density by rememberUpdatedState(LocalDensity.current)
    val confirm by rememberUpdatedState(confirmValueChange)
    val enabledValues = remember(skipPartiallyExpanded) {
        if (skipPartiallyExpanded) setOf(SheetValue.Hidden, SheetValue.Expanded)
        else setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded)
    }
    // 与 Material3 1.4 的默认阈值一致；lambda 不捕获首次创建时的 Density。
    val positionalThreshold = { with(density) { 56.dp.toPx() } }
    val velocityThreshold = { with(density) { 125.dp.toPx() } }
    val confirmChange: (SheetValue) -> Boolean = { confirm(it) }
    fun createSheet(initialValue: SheetValue) = SheetState(
        enabledValues = enabledValues,
        positionalThreshold = positionalThreshold,
        velocityThreshold = velocityThreshold,
        initialValue = initialValue,
        confirmValueChange = confirmChange,
    )
    return rememberSaveable(
        enabledValues,
        saver = Saver(
            save = { it.currentValue.name },
            restore = { name -> enabledValues.firstOrNull { it.name == name }?.let(::createSheet) },
        ),
    ) { createSheet(SheetValue.Hidden) }
}

/** 内容滚动到下边界后，不能将剩余上抛速度交给抽屉的弹簧动画。下拉关闭仍由抽屉处理。 */
internal object SheetBoundaryFlingConnection : NestedScrollConnection {
    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        Velocity(0f, available.y.coerceAtMost(0f))
}

/** 显式关闭与遮罩/返回一样先退场，再交还业务；重复点击不启动第二次关闭。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberSheetDismiss(sheetState: SheetState): (() -> Unit) -> Unit {
    val scope = rememberCoroutineScope()
    var closing by remember(sheetState) { mutableStateOf(false) }
    return remember(sheetState, scope) {
        { onHidden ->
            if (!closing) {
                closing = true
                scope.launch {
                    try {
                        sheetState.hide()
                        if (!sheetState.isVisible) onHidden()
                    } finally {
                        closing = false
                    }
                }
            }
        }
    }
}

private val LocalGlassHandleColor = compositionLocalOf { Color.Unspecified }

internal fun Density.sheetControlsFit(height: Dp): Boolean {
    // 为窄屏折行的两行按钮和间隔预留空间，正文至少能显示五行。
    val controls = (SheetActionMinHeight + SheetActionSpacing) * 2
    val titleAndBody = 20.sp.toDp() * (2 + 5)
    return height >= controls + titleAndBody
}

/** 短窗或大字号时，标题、正文和操作栏一起滚动。 */
@Composable
internal fun MeloraSheetForm(
    modifier: Modifier = Modifier,
    fillBody: Boolean = false,
    header: @Composable () -> Unit,
    actions: @Composable () -> Unit,
    body: @Composable (Modifier) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val pinControls = with(LocalDensity.current) { sheetControlsFit(maxHeight) }
        val scroll = rememberScrollState()
        Column(Modifier.fillMaxWidth().then(if (pinControls) Modifier else Modifier.verticalScroll(scroll))) {
            header()
            body(if (pinControls) Modifier.weight(1f, fill = fillBody).verticalScroll(scroll) else Modifier)
            actions()
        }
    }
}

/** 大列表继续懒加载，空间不够时把固定控件放回同一个列表。 */
@Composable
internal fun MeloraSheetList(
    modifier: Modifier = Modifier,
    listModifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    pinControls: Boolean = true,
    header: @Composable () -> Unit,
    actions: (@Composable () -> Unit)? = null,
    entries: LazyListScope.() -> Unit,
) {
    BoxWithConstraints(modifier) {
        val controlsPinned = pinControls && with(LocalDensity.current) { sheetControlsFit(maxHeight) }
        Column(Modifier.fillMaxWidth()) {
            if (controlsPinned) header()
            LazyColumn(
                modifier = listModifier.fillMaxWidth().weight(1f, fill = false),
                state = state,
                contentPadding = contentPadding,
                verticalArrangement = verticalArrangement,
            ) {
                if (!controlsPinned) item("sheet-header") { Column { header() } }
                entries()
                if (!controlsPinned && actions != null) item("sheet-actions") { Column { actions() } }
            }
            if (controlsPinned) actions?.invoke()
        }
    }
}

@Composable
internal fun MeloraSheetHandle(
    color: Color = currentMeloraSheetPalette().textSub.copy(alpha = 0.25f),
    width: Dp = 36.dp,
    topPadding: Dp = 10.dp,
    bottomPadding: Dp = 6.dp,
) {
    val glassColor = LocalGlassHandleColor.current
    val handleDescription = stringResource(R.string.bottom_sheet_drag_handle)
    Box(
        modifier = Modifier.fillMaxWidth().padding(top = topPadding, bottom = bottomPadding)
            .semantics { contentDescription = handleDescription },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(width, 4.dp)
                .background(if (glassColor.isSpecified) glassColor else color, RoundedCornerShape(2.dp)),
        )
    }
}

@Composable
internal fun MeloraWaitingIndicator(modifier: Modifier, color: Color, strokeWidth: Dp) {
    if (currentMeloraSheetPalette().isEInk) {
        Icon(
            DuotoneIcons.Hourglass,
            contentDescription = null,
            tint = color,
            modifier = modifier.semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate },
        )
    } else {
        CircularProgressIndicator(modifier = modifier, color = color, strokeWidth = strokeWidth)
    }
}

// Material3 1.5 的展开与松手归位共用空间动效，使用临界阻尼承接手势速度，避免越过锚点。
// 点击遮罩、返回与主动 hide 走 fastEffects，短距离收尾后立即交还操作。
private class SheetWindowMotion(base: MotionScheme) : MotionScheme by base {
    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> =
        spring(dampingRatio = 1f, stiffness = 2400f)

    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> =
        tween(durationMillis = 160, easing = SheetExitEasing)
}

private val SheetExitEasing = CubicBezierEasing(0.26f, 0f, 0.18f, 1f)

/** 只改变窗口的位移动效，正文中的开关、按钮及嵌套抽屉仍使用原主题。 */
@Composable
private fun SheetMotionScope(
    motion: MotionScheme,
    density: Density,
    content: @Composable () -> Unit,
) {
    // 切换墨水屏时保持 Dialog 和正文的组合位置，沿用上层的焦点反馈和文字样式。
    val indication = LocalIndication.current
    val textStyle = LocalTextStyle.current
    MaterialTheme(motionScheme = motion) {
        CompositionLocalProvider(
            LocalDensity provides density,
            LocalIndication provides indication,
            LocalTextStyle provides textStyle,
            content = content,
        )
    }
}

/** 统一抽屉的边界行为与随位移变化的遮罩，保留原生档位及关闭手势。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MeloraBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState,
    containerColor: Color = currentMeloraSheetPalette().sheet,
    tonalElevation: Dp = 0.dp,
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    frost: SheetFrost? = null,
    dragHandle: @Composable (() -> Unit)? = { MeloraSheetHandle() },
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!LocalPageActive.current) return
    val eInk = currentMeloraSheetPalette().isEInk
    val resolvedContainerColor = if (eInk) Color.White else containerColor
    val glassSource = if (eInk) null else glassBackdropSource(resolvedContainerColor)
    // 显式指定材质的浅色抽屉在关闭模糊时仍沿用实色底板、把手与遮罩。
    val lightFrost = !eInk && (glassSource != null || frost != null) && resolvedContainerColor.isSpecified &&
        resolvedContainerColor.alpha == 1f && resolvedContainerColor.luminance() > 0.5f
    val glassHandleColor = when {
        eInk -> Color.Black
        lightFrost -> LightSheetFrost.handle
        glassSource != null && resolvedContainerColor.luminance() <= 0.5f -> DarkGlass.handle
        else -> Color.Unspecified
    }
    val panelScrim = when {
        scrimColor != BottomSheetDefaults.ScrimColor -> scrimColor
        eInk -> Color.Black.copy(alpha = 0.25f)
        lightFrost -> LightSheetFrost.scrim
        glassSource != null -> Color.Black.copy(alpha = glassScrimAlpha(resolvedContainerColor))
        else -> scrimColor
    }
    // 窗口沿用系统 Density，避免应用缩放触发 Material 重建窗口及其 Composition。
    val contentDensity = LocalDensity.current
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val systemDensity = LocalResources.current.displayMetrics.density
    val windowDensity = remember(systemDensity, configuration.fontScale) { Density(context) }
    val windowScale = contentDensity.density / windowDensity.density
    val windowShape = remember(shape, contentDensity) {
        object : Shape {
            override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
                shape.createOutline(size, layoutDirection, contentDensity)
        }
    }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val backProgress = remember(sheetState) { Animatable(0f) }
    var backToHalf by remember(sheetState) { mutableStateOf(false) }
    val maxPreview = with(contentDensity) { 72.dp.toPx() }
    // 返回确认后仍沿用同一目标，预览位移随剩余行程自然归零，避免先弹回再关闭。
    fun backOffset(): Float {
        val progress = backProgress.value
        if (progress == 0f) return 0f
        val target = viewport.height * if (backToHalf) 0.5f else 1f
        val remaining = (target - sheetState.requireOffset()).coerceAtLeast(0f)
        return minOf(remaining * 0.24f, maxPreview) * progress
    }
    var handleHeight by remember(dragHandle != null) { mutableIntStateOf(0) }
    val contentMotion = MaterialTheme.motionScheme
    val windowMotion = remember(contentMotion, eInk) {
        if (eInk) contentMotion else SheetWindowMotion(contentMotion)
    }
    SheetMotionScope(windowMotion, windowDensity) {
        ModalBottomSheet(
            // 外层位于 Material3 的位移和 Surface 裁剪之前，遮罩不会随面板移动。
            modifier = Modifier
                .layout { measurable, constraints ->
                    val sheet = measurable.measure(constraints)
                    viewport = IntSize(constraints.maxWidth, constraints.maxHeight)
                    layout(sheet.width, sheet.height) { sheet.place(0, 0) }
                }
                .drawBehind {
                    if (panelScrim == Color.Unspecified || size.height == 0f) return@drawBehind
                    val height = viewport.height.toFloat()
                    val visibleHeight = if (sheetState.hasPartiallyExpandedState) {
                        minOf(size.height, height / 2f)
                    } else {
                        size.height.coerceAtMost(height)
                    }
                    val progress = ((height - sheetState.requireOffset() - backOffset()) / visibleHeight)
                        .coerceIn(0f, 1f)
                    drawRect(
                        color = panelScrim,
                        alpha = progress,
                        topLeft = Offset((size.width - viewport.width) / 2f, 0f),
                        size = Size(viewport.width.toFloat(), height),
                    )
                }
                .graphicsLayer { translationY = backOffset() },
            properties = remember { ModalBottomSheetProperties(shouldDismissOnBackPress = false) },
            onDismissRequest = onDismissRequest,
            sheetState = sheetState,
            sheetMaxWidth = BottomSheetDefaults.SheetMaxWidth * windowScale,
            containerColor = when {
                glassSource != null -> Color.Transparent
                eInk -> Color.White
                lightFrost -> LightSheetFrost.base
                else -> resolvedContainerColor
            },
            contentColor = contentColorFor(resolvedContainerColor),
            // 保留原生遮罩的点击/无障碍关闭；可视遮罩只由上方物理位移驱动。
            scrimColor = if (scrimColor == Color.Unspecified) Color.Unspecified else Color.Transparent,
            tonalElevation = tonalElevation,
            shape = windowShape,
            contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
            dragHandle = dragHandle?.let { handle ->
                {
                    CompositionLocalProvider(
                        LocalDensity provides contentDensity,
                        LocalGlassHandleColor provides glassHandleColor,
                    ) {
                        if (glassSource == null) handle()
                        else Box(Modifier.onSizeChanged { handleHeight = it.height }) { handle() }
                    }
                }
            },
        ) {
            // 在 Dialog 内先注册，正文中的二级返回处理仍有优先权。
            val scope = rememberCoroutineScope()
            fun resetPreview() {
                if (backProgress.value == 0f) return
                scope.launch {
                    if (backOffset() == 0f) backProgress.snapTo(0f)
                    else backProgress.animateTo(0f, tween(160))
                }
            }
            PredictiveBackHandler { events ->
                val toHalf = sheetState.currentValue == SheetValue.Expanded && sheetState.hasPartiallyExpandedState
                events.onCompletion { cause -> if (cause != null) resetPreview() }.collect { event ->
                    if (!eInk && sheetState.targetValue != SheetValue.Hidden) {
                        backToHalf = toHalf
                        backProgress.snapTo(event.progress.coerceIn(0f, 1f))
                    }
                }
                // 下一次返回会取消上次的手势协程。由窗口完成已确认的退场。
                if (sheetState.targetValue == SheetValue.Hidden) return@PredictiveBackHandler
                scope.launch {
                    try {
                        if (toHalf) sheetState.partialExpand() else sheetState.hide()
                        if (!sheetState.isVisible) onDismissRequest()
                    } finally {
                        resetPreview()
                    }
                }
            }
            SystemBarsVisibility()
            CompositionLocalProvider(
                LocalOverscrollFactory provides null,
                LocalDensity provides contentDensity,
            ) {
                val nestedSource = if (glassSource == null) null else rememberHazeState()
                val backdropModifier = if (nestedSource == null) Modifier
                    else Modifier.zIndex(-1f).hazeSource(nestedSource)
                val insets = BottomSheetDefaults.modalWindowInsets
                // Material 会按拖动位置消费顶部 inset。用窗口的原始安全区限制最大高度，
                // 让把手与内容一起移动，避免动态顶边距反过来改变展开锚点。
                Box(Modifier.fillMaxWidth().layout { measurable, constraints ->
                    val limit = (constraints.maxHeight - insets.getTop(this)).coerceAtLeast(constraints.minHeight)
                    val body = measurable.measure(constraints.copy(maxHeight = limit))
                    layout(body.width, body.height) { body.place(0, 0) }
                }.then(backdropModifier)) {
                    if (glassSource != null) {
                        val material = frost ?: SheetFrost.Standard
                        // 由原生面板负责裁切与位移，将底板向上延伸到原生把手区域。
                        Box(
                            Modifier.matchParentSize()
                                .layout { measurable, constraints ->
                                    val height = constraints.maxHeight + handleHeight
                                    val panel = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
                                    layout(panel.width, constraints.maxHeight) { panel.place(0, -handleHeight) }
                                }
                                .glassPanel(
                                    containerColor, windowShape, backdropScrim = panelScrim,
                                    frostTint = if (lightFrost) material.light else material.dark,
                                ),
                        )
                    }
                    CompositionLocalProvider(LocalGlassBackdrop provides (nestedSource ?: LocalGlassBackdrop.current)) {
                        Column(
                            Modifier.fillMaxWidth()
                                .windowInsetsPadding(insets.only(WindowInsetsSides.Bottom))
                                .nestedScroll(SheetBoundaryFlingConnection)
                                // 静态菜单仍通过嵌套滚动交接手势，滚动距离由子列表消费。
                                .scrollable(rememberScrollableState { 0f }, Orientation.Vertical),
                            content = { SheetMotionScope(contentMotion, contentDensity) { content() } },
                        )
                    }
                }
            }
        }
    }
}

/** 歌单与有声书分类抽屉共用的标签胶囊，保持亮/暗与纯色/毛玻璃下的一致质感。 */
@Composable
internal fun SheetTagChip(
    label: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val eInk = palette.isEInk
    val dark = !eInk && palette.isDark
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = when {
            eInk -> if (isSelected) Color.Black else Color.White
            dark -> if (isSelected) DarkGlass.selectedFill else DarkGlass.chip
            isSelected -> LightSheetFrost.blue
            else -> LightSheetFrost.chip
        },
        contentColor = when {
            eInk -> if (isSelected) Color.White else Color.Black
            isSelected -> if (dark) DarkGlass.selectedText else Color.White
            else -> palette.textMain
        },
        border = when {
            eInk -> if (isSelected) null else BorderStroke(1.dp, Color.Black)
            dark -> BorderStroke(0.5.dp, if (isSelected) DarkGlass.selectedEdge else DarkGlass.border)
            isSelected -> null
            else -> LightSheetFrost.chipBorder
        },
        modifier = modifier.semantics { selected = isSelected },
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

private val SheetButtonHorizontalPadding = 12.dp
private val SheetActionSpacing = 12.dp
private val SheetActionMinHeight = 44.dp
private const val SHEET_BUTTON_MAX_LINES = 2

@Composable
private fun sheetButtonTextStyle(primary: Boolean) = LocalTextStyle.current.copy(
    fontSize = 14.sp,
    lineHeight = 18.sp,
    textAlign = TextAlign.Center,
    fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
)

/** 破坏性或重要操作的统一底部确认抽屉；整页可滚，适配短窗口与大字号。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MeloraConfirmSheet(
    title: String,
    message: String,
    confirmText: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    cancelText: String = "取消",
    destructive: Boolean = true,
    confirmEnabled: Boolean = true,
    options: @Composable (() -> Unit)? = null,
) {
    val palette = currentMeloraSheetPalette()
    val sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val closeSheet = rememberSheetDismiss(sheetState)
    MeloraBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().semantics { paneTitle = title }.verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 24.dp),
        ) {
            Text(
                text = title,
                modifier = Modifier.semantics { heading() },
                fontSize = 18.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textMain,
            )
            Text(
                text = message,
                modifier = Modifier.padding(top = 12.dp, bottom = 20.dp),
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = palette.textSub,
            )
            options?.invoke()
            MeloraSheetActionBar(
                secondaryText = cancelText,
                onSecondary = { closeSheet(onDismiss) },
                primaryText = confirmText,
                onPrimary = { closeSheet(onConfirm) },
                primaryEnabled = confirmEnabled,
                minHeight = 48.dp,
                stackWhenLabelsOverflow = true,
                destructivePrimary = destructive,
            )
        }
    }
}

/** 抽屉主/次胶囊按钮，统一亮暗色、毛玻璃与墨水屏语义配色。 */
@Composable
internal fun MeloraSheetButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    working: Boolean = false,
    minHeight: Dp = SheetActionMinHeight,
    maxLines: Int = SHEET_BUTTON_MAX_LINES,
    destructive: Boolean = false,
) {
    val palette = currentMeloraSheetPalette()
    val colors = MaterialTheme.colorScheme
    val accented = primary && (enabled || working)
    val fill = when {
        accented && destructive -> colors.error
        accented -> colors.primary
        primary -> palette.softFill
        palette.isEInk -> Color.White
        else -> palette.softFill
    }
    val content = when {
        accented && destructive -> colors.onError
        accented -> colors.onPrimary
        primary -> palette.textSub
        enabled || working -> palette.textMain
        else -> palette.textMuted
    }
    val border = when {
        accented -> null
        primary && !palette.isEInk -> null
        palette.isEInk -> BorderStroke(1.dp, if (enabled || working) Color.Black else palette.divider)
        else -> palette.chipBorder
    }
    Surface(
        onClick = onClick,
        enabled = enabled && !working,
        shape = CircleShape,
        color = fill,
        contentColor = content,
        border = border,
        modifier = modifier.heightIn(min = minHeight).semantics { role = Role.Button },
    ) {
        Box(Modifier.padding(horizontal = SheetButtonHorizontalPadding, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(
                text = text,
                modifier = Modifier.alpha(if (working) 0f else 1f),
                style = sheetButtonTextStyle(primary),
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
            )
            if (working) {
                MeloraWaitingIndicator(
                    color = content,
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
            }
        }
    }
}

/** 抽屉底部双操作栏。歌单操作等含动态长文案的场景可在横排放不下时改为纵排。 */
@Composable
internal fun MeloraSheetActionBar(
    secondaryText: String,
    onSecondary: () -> Unit,
    primaryText: String,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    secondaryEnabled: Boolean = true,
    secondaryWorking: Boolean = false,
    primaryEnabled: Boolean = true,
    primaryWorking: Boolean = false,
    secondaryWeight: Float = 1f,
    primaryWeight: Float = 1f,
    minHeight: Dp = SheetActionMinHeight,
    secondaryModifier: Modifier = Modifier,
    primaryModifier: Modifier = Modifier,
    stackWhenLabelsOverflow: Boolean = false,
    destructivePrimary: Boolean = false,
) {
    val buttons: @Composable (Modifier, Modifier, Int) -> Unit = { secondary, primary, maxLines ->
        MeloraSheetButton(
            text = secondaryText,
            onClick = onSecondary,
            enabled = secondaryEnabled,
            working = secondaryWorking,
            minHeight = minHeight,
            maxLines = maxLines,
            modifier = secondary.then(secondaryModifier),
        )
        MeloraSheetButton(
            text = primaryText,
            onClick = onPrimary,
            primary = true,
            destructive = destructivePrimary,
            enabled = primaryEnabled,
            working = primaryWorking,
            minHeight = minHeight,
            maxLines = maxLines,
            modifier = primary.then(primaryModifier),
        )
    }
    val row: @Composable (Modifier) -> Unit = { rowModifier ->
        Row(
            modifier = rowModifier.fillMaxWidth().height(IntrinsicSize.Max).heightIn(min = minHeight),
            horizontalArrangement = Arrangement.spacedBy(SheetActionSpacing),
        ) {
            buttons(Modifier.weight(secondaryWeight).fillMaxHeight(), Modifier.weight(primaryWeight).fillMaxHeight(), SHEET_BUTTON_MAX_LINES)
        }
    }
    if (!stackWhenLabelsOverflow) {
        row(modifier)
        return
    }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val spacingPx = with(density) { SheetActionSpacing.roundToPx() }
        val paddingPx = with(density) { SheetButtonHorizontalPadding.roundToPx() } * 2
        val buttonWidth = (constraints.maxWidth - spacingPx).coerceAtLeast(0)
        val primaryWidth = (buttonWidth * primaryWeight / (secondaryWeight + primaryWeight)).roundToInt()
        val secondaryWidth = buttonWidth - primaryWidth
        val secondaryStyle = sheetButtonTextStyle(primary = false)
        val primaryStyle = sheetButtonTextStyle(primary = true)
        val secondaryOverflows = measurer.measure(
            secondaryText, secondaryStyle, overflow = TextOverflow.Ellipsis, maxLines = SHEET_BUTTON_MAX_LINES,
            constraints = Constraints(maxWidth = (secondaryWidth - paddingPx).coerceAtLeast(0)),
        ).hasVisualOverflow
        val primaryOverflows = measurer.measure(
            primaryText, primaryStyle, overflow = TextOverflow.Ellipsis, maxLines = SHEET_BUTTON_MAX_LINES,
            constraints = Constraints(maxWidth = (primaryWidth - paddingPx).coerceAtLeast(0)),
        ).hasVisualOverflow
        if (secondaryOverflows || primaryOverflows) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SheetActionSpacing)) {
                buttons(Modifier.fillMaxWidth(), Modifier.fillMaxWidth(), Int.MAX_VALUE)
            }
        } else {
            row(Modifier)
        }
    }
}
