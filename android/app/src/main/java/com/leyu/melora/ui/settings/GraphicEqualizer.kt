package com.leyu.melora.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.R
import com.leyu.melora.playback.GraphicEq
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

private val gainRange = GraphicEq.GAIN_DB
private const val gainStepsPerDb = 10f
private val gainSteps = ((gainRange.endInclusive - gainRange.start) * gainStepsPerDb).roundToInt() - 1
private const val fineGainDb = 6f
private const val fineTravel = 0.3f
private val railInset = 12.dp
internal val GraphicEqualizerInset = 6.dp
private val bandRowSpacing = 12.dp
private val bandLabelSpacing = 4.dp
private val groupTopSpacing = 6.dp
private val groupLabelSpacing = 3.dp
private val groupDividerThickness = 1.dp
private val bandGroups = listOf(
    R.string.graphic_eq_low to 0..2,
    R.string.graphic_eq_mid to 3..6,
    R.string.graphic_eq_high to 7..9,
)

// 让 ±6 dB 使用滑轨中间 60%，刻度、无障碍与播放参数仍以实际 dB 为准。
internal fun graphicEqTrackFraction(gain: Float): Float {
    val magnitude = abs(gain)
    val distance = if (magnitude <= fineGainDb) magnitude / fineGainDb * fineTravel
        else fineTravel + (magnitude - fineGainDb) / (gainRange.endInclusive - fineGainDb) * (0.5f - fineTravel)
    return 0.5f + sign(gain) * distance
}

internal fun graphicEqGainAt(fraction: Float): Float {
    val offset = fraction - 0.5f
    val distance = abs(offset)
    val magnitude = if (distance <= fineTravel) distance / fineTravel * fineGainDb
        else fineGainDb + (distance - fineTravel) / (0.5f - fineTravel) * (gainRange.endInclusive - fineGainDb)
    return sign(offset) * magnitude
}

private fun snapGain(gain: Float): Float = (gain * gainStepsPerDb).roundToInt() / gainStepsPerDb

internal fun graphicEqGainLabel(gain: Float): String =
    snapGain(gain).let { (if (it > 0f) "+" else "") + it.toString().removeSuffix(".0") }

internal data class GraphicEqualizerLayout(
    val columns: Int,
    val labels: TextStyle,
    val railHeight: Dp,
    val height: Dp,
)

@Composable
internal fun graphicEqualizerLayout(width: Dp, viewportHeight: Dp): GraphicEqualizerLayout {
    val regular = LocalTextStyle.current.copy(
        fontSize = 11.sp, lineHeight = 16.sp, letterSpacing = 0.sp,
        fontFeatureSettings = "tnum", fontWeight = FontWeight.Medium,
    )
    val compact = regular.copy(fontSize = 10.sp)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    fun bandWidth(style: TextStyle): Dp = with(density) {
        val widerGain = maxOf(
            measurer.measure("+29.9", style = style, softWrap = false).size.width,
            measurer.measure("-29.9", style = style, softWrap = false).size.width,
        )
        maxOf(30.dp, widerGain.toDp() + 2.dp)
    }
    val count = GraphicEq.frequencies.size
    val availablePerBand = width / count
    val regularBandWidth = bandWidth(regular)
    // 按最宽增益预留列宽，保证推杆拖到正负极值时不会触发重排。
    val singleRowStyle = when {
        availablePerBand >= regularBandWidth -> regular
        availablePerBand >= bandWidth(compact) -> compact
        else -> null
    }
    val columns = if (singleRowStyle != null) count else (width / regularBandWidth).toInt().coerceIn(1, count / 2)
    val labels = singleRowStyle ?: regular
    // 短窗口要能把整条滑杆滚进可见区，拖动时无需在滑杆与滚动容器间交接。
    val preferred = if (columns == count) 174.dp else 138.dp
    val railHeight = viewportHeight.coerceIn(48.dp, preferred)
    val rows = (count + columns - 1) / columns
    val lineHeight = with(density) { labels.lineHeight.toDp() }
    val rowHeight = railHeight + lineHeight * 3 + bandLabelSpacing * 2 + groupTopSpacing +
        groupDividerThickness + groupLabelSpacing
    return GraphicEqualizerLayout(columns, labels, railHeight, rowHeight * rows + bandRowSpacing * (rows - 1))
}

@Composable
internal fun GraphicEqualizer(
    layout: GraphicEqualizerLayout,
    curve: GraphicEq,
    baseCurve: GraphicEq,
    activeBand: Int?,
    onActiveBandChange: (Int?) -> Unit,
    onGainChange: (Int, Float) -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val (columns, labels, railHeight) = layout
    val guideColor = palette.textMain.copy(alpha = if (palette.isEInk) 0.4f else 0.16f)
    Column(verticalArrangement = Arrangement.spacedBy(bandRowSpacing)) {
        for (row in GraphicEq.frequencies.indices.chunked(columns)) {
            Column {
                Row(Modifier.fillMaxWidth()) {
                    for (index in row) {
                        key(index) {
                            GraphicBand(
                                index, GraphicEq.frequencies[index], curve.gains[index], labels, railHeight,
                                resetGain = baseCurve.gains[index], active = activeBand == index,
                                modifier = Modifier.weight(1f),
                                onDragChange = { dragging ->
                                    onActiveBandChange(index.takeIf { dragging })
                                },
                            ) { onGainChange(index, it) }
                        }
                    }
                    if (row.size < columns) Spacer(Modifier.weight((columns - row.size).toFloat()))
                }
                Row(Modifier.fillMaxWidth().padding(top = groupTopSpacing)) {
                    for ((label, group) in bandGroups) {
                        val count = row.count { it in group }
                        if (count == 0) continue
                        Column(
                            Modifier.weight(count.toFloat()).padding(horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(groupLabelSpacing),
                        ) {
                            HorizontalDivider(thickness = groupDividerThickness, color = guideColor)
                            Text(stringResource(label), color = palette.textSub, style = labels)
                        }
                    }
                    if (row.size < columns) Spacer(Modifier.weight((columns - row.size).toFloat()))
                }
            }
        }
    }
}

@Composable
private fun GraphicBand(
    index: Int,
    frequency: Int,
    gain: Float,
    labels: TextStyle,
    railHeight: Dp,
    resetGain: Float,
    active: Boolean,
    modifier: Modifier,
    onDragChange: (Boolean) -> Unit,
    onGainChange: (Float) -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val ink = palette.brand
    val railColor = if (active && !palette.isEInk) ink.copy(alpha = 0.18f)
        else palette.textMain.copy(alpha = if (palette.isEInk) 0.44f else 0.16f)
    val zeroColor = palette.textMain.copy(alpha = if (palette.isEInk) 0.55f else 0.14f)
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    // 保留同一帧内的连续操作，同时在外部曲线更换时立即以外部增益为准。
    var value by remember(gain) { mutableFloatStateOf(gain) }

    fun updateGain(requested: Float): Boolean {
        if (!requested.isFinite()) return false
        val snapped = snapGain(requested.coerceIn(gainRange))
        if (value == snapped) return false
        value = snapped
        onGainChange(snapped)
        return true
    }

    val travel = with(LocalDensity.current) { (railHeight - railInset * 2).toPx() }
    var fraction by remember { mutableFloatStateOf(0f) }
    val resetBand by rememberUpdatedState { updateGain(resetGain) }
    val frequencyLabel = if (frequency < 1_000) frequency.toString() else "${frequency / 1000}k"
    val description = stringResource(R.string.graphic_eq_band_gain, frequency)
    val resetLabel = stringResource(R.string.graphic_eq_reset_gain)
    val labelModifier = Modifier.clearAndSetSemantics {}
    val gainColor = if (active) ink else palette.titleAction
    val frequencyColor = if (active) ink else palette.textSub
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(bandLabelSpacing)) {
        Text(graphicEqGainLabel(value), modifier = labelModifier, color = gainColor, style = labels, maxLines = 1)
        Box(
            Modifier.fillMaxWidth().drawBehind {
                drawLine(zeroColor, Offset(0f, center.y), Offset(size.width, center.y), 1.dp.toPx())
            },
            contentAlignment = Alignment.Center,
        ) {
            // 推杆留在各列中心，窄窗可从列间和边缘滚动。
            Canvas(
                Modifier.widthIn(max = 48.dp).fillMaxWidth().height(railHeight)
                    .testTag("eq-graphic-band-$index")
                    .semantics {
                        contentDescription = description
                        stateDescription = "${value.toString().removeSuffix(".0")} dB"
                        progressBarRangeInfo = ProgressBarRangeInfo(value, gainRange, gainSteps)
                        setProgress { updateGain(it) }
                        customActions = listOf(CustomAccessibilityAction(resetLabel, resetBand))
                    }
                    .onKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                        val requested = when (event.key) {
                            Key.DirectionUp, Key.NumPadDirectionUp -> value + 1f / gainStepsPerDb
                            Key.DirectionDown, Key.NumPadDirectionDown -> value - 1f / gainStepsPerDb
                            Key.PageUp, Key.NumPadPageUp -> value + 1f
                            Key.PageDown, Key.NumPadPageDown -> value - 1f
                            Key.MoveHome, Key.NumPadMoveHome -> gainRange.start
                            Key.MoveEnd, Key.NumPadMoveEnd -> gainRange.endInclusive
                            else -> return@onKeyEvent false
                        }
                        updateGain(requested)
                        true
                    }
                    .focusable(interactionSource = interactions)
                    .draggable(
                        orientation = Orientation.Vertical,
                        state = rememberDraggableState { delta ->
                            fraction = (fraction - delta / travel).coerceIn(0f, 1f)
                            updateGain(graphicEqGainAt(fraction))
                        },
                        onDragStarted = {
                            fraction = graphicEqTrackFraction(value)
                            onDragChange(true)
                        },
                        onDragStopped = { onDragChange(false) },
                    )
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { val _ = resetBand() }) },
            ) {
                val top = railInset.toPx()
                val bottom = size.height - top
                val knob = Offset(center.x, bottom - (bottom - top) * graphicEqTrackFraction(value))
                val thickness = 3.dp.toPx()
                drawLine(railColor, Offset(center.x, top), Offset(center.x, bottom), thickness, StrokeCap.Round)
                if (value != 0f) drawLine(ink, center, knob, thickness, StrokeCap.Round)
                if (focused || (active && palette.isEInk)) {
                    drawCircle(ink, radius = 10.dp.toPx(), center = knob, style = Stroke(1.25.dp.toPx()))
                } else if (active) {
                    drawCircle(ink.copy(alpha = 0.16f), radius = 12.dp.toPx(), center = knob)
                }
                drawCircle(ink, radius = 6.5.dp.toPx(), center = knob)
            }
        }
        Text(frequencyLabel, modifier = labelModifier, color = frequencyColor, style = labels, maxLines = 1)
    }
}
