package com.leyu.melora.ui.settings

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalSlider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.R
import com.leyu.melora.playback.AudioEffects
import com.leyu.melora.playback.ParametricEq
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import kotlin.math.roundToInt

private val gainRange = ParametricEq.GAIN_DB
private const val gainStepsPerDb = 10f
private val gainSteps = ((gainRange.endInclusive - gainRange.start) * gainStepsPerDb).roundToInt() - 1
private val standardBandGroups = listOf(
    R.string.graphic_eq_low to 3f,
    R.string.graphic_eq_mid to 4f,
    R.string.graphic_eq_high to 3f,
)

@Composable
internal fun GraphicEqualizer(profile: ParametricEq, onEditGain: (Int) -> Unit, onChange: (ParametricEq) -> Unit) {
    val palette = currentMeloraSheetPalette()
    val labels = LocalTextStyle.current.copy(fontSize = 11.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum")
    val measurer = rememberTextMeasurer()
    val scroll = rememberScrollState()
    val orderedIndices = profile.bands.indices.sortedBy { profile.bands[it].frequencyHz }
    val standardBands = AudioEffects.flat.equalizer.bands
    val showGroups = orderedIndices.size == standardBands.size && orderedIndices.indices.all { position ->
        val band = profile.bands[orderedIndices[position]]
        band.type == ParametricEq.Type.Graphic && band.frequencyHz == standardBands[position].frequencyHz
    }
    val bandWidth = with(LocalDensity.current) {
        maxOf(34.dp, measurer.measure("+29.9", style = labels.copy(fontWeight = FontWeight.Medium)).size.width.toDp() + 4.dp)
    }
    fun changeGain(index: Int, gain: Float) {
        val band = profile.bands[index]
        if (band.enabled && band.gainDb != gain) {
            val updated = profile.bands.toMutableList()
            updated[index] = band.copy(gainDb = gain)
            onChange(profile.copy(bands = updated))
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = maxOf(maxWidth, bandWidth * orderedIndices.size)
            Column(Modifier.fillMaxWidth().horizontalScroll(scroll).width(width)) {
                Row(Modifier.fillMaxWidth()) {
                    // 显示按频率排序，写回沿用原索引，保留 DSP 的滤波器顺序。
                    for (index in orderedIndices) {
                        key(index) {
                            GraphicBand(
                                index = index,
                                band = profile.bands[index],
                                labels = labels,
                                modifier = Modifier.weight(1f),
                                onEditGain = { onEditGain(index) },
                                onGainChange = { changeGain(index, it) },
                            )
                        }
                    }
                }
                if (showGroups) {
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        for ((label, weight) in standardBandGroups) {
                            Column(
                                Modifier.weight(weight).padding(horizontal = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                HorizontalDivider(color = palette.textMain.copy(alpha = if (palette.isEInk) 0.4f else 0.16f))
                                Text(stringResource(label), color = palette.textSub, style = labels)
                            }
                        }
                    }
                }
            }
        }
        Text(stringResource(R.string.graphic_eq_gain_hint), Modifier.fillMaxWidth().padding(top = 4.dp),
            color = palette.textSub, style = labels, textAlign = TextAlign.Center)
    }
}

@Composable
private fun graphicBandName(index: Int, frequency: Float): String =
    stringResource(R.string.dsp_eq_band, index + 1, frequency.editText() + " Hz")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GraphicBand(
    index: Int,
    band: ParametricEq.Band,
    labels: TextStyle,
    modifier: Modifier,
    onEditGain: () -> Unit,
    onGainChange: (Float) -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val rail = palette.textMain.copy(alpha = if (palette.isEInk) 0.4f else 0.16f)
    val colors = SliderDefaults.colors(
        thumbColor = palette.brand,
        activeTrackColor = palette.brand,
        inactiveTrackColor = rail,
        disabledThumbColor = palette.textMuted,
        disabledActiveTrackColor = rail,
        disabledInactiveTrackColor = rail,
    )
    val interactions = remember { MutableInteractionSource() }
    val slider = remember {
        SliderState(value = band.gainDb, steps = gainSteps, trackRange = gainRange).apply {
            // 外部导入和参数编辑的原始值只在用户实际移动滑杆时才会量化。
            shouldAutoSnap = false
            value = band.gainDb
        }
    }
    SideEffect { slider.value = band.gainDb }

    val frequency = band.frequencyHz
    val frequencyLabel = if (frequency < 1_000f) frequency.roundToInt().toString()
        else ((frequency / 100f).roundToInt() / 10f).editText() + "k"
    val gain = (band.gainDb * gainStepsPerDb).roundToInt() / 10f
    val gainLabel = (if (gain > 0f) "+" else "") + gain.editText()
    val description = "${graphicBandName(index, frequency)} · ${stringResource(R.string.dsp_eq_gain)}"
    val valueDescription = band.gainDb.editText() + " dB"
    val editLabel = stringResource(R.string.graphic_eq_enter_gain)
    val resetLabel = stringResource(R.string.graphic_eq_reset_gain)
    fun reset(): Boolean {
        if (!band.enabled || slider.value == 0f) return false
        slider.value = 0f
        onGainChange(0f)
        return true
    }
    val resetAction = CustomAccessibilityAction(resetLabel, ::reset)
    val status = if (band.enabled) valueDescription else "${stringResource(R.string.dsp_off)} · $valueDescription"
    val labelModifier = Modifier.clearAndSetSemantics { }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp))
                .combinedClickable(
                    enabled = band.enabled, role = Role.Button, onClickLabel = editLabel,
                    onClick = onEditGain, onDoubleClick = { reset() },
                )
                .testTag("eq-graphic-gain-$index")
                .semantics {
                    contentDescription = description
                    stateDescription = status
                    if (band.enabled) customActions = listOf(resetAction)
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(gainLabel, modifier = labelModifier, color = when {
                !band.enabled -> palette.textMuted
                gain == 0f -> palette.textSub
                else -> palette.brand
            }, fontWeight = FontWeight.Medium,
                style = labels, maxLines = 1)
        }
        VerticalSlider(
            state = slider,
            onValueChange = { requested ->
                val snapped = (requested * gainStepsPerDb).roundToInt() / gainStepsPerDb
                if (band.enabled && slider.value != snapped) {
                    slider.value = snapped
                    onGainChange(snapped)
                }
            },
            modifier = Modifier.widthIn(max = 48.dp).fillMaxWidth().height(140.dp)
                .testTag("eq-graphic-band-$index")
                .semantics {
                    contentDescription = description
                    stateDescription = status
                    if (band.enabled) customActions = listOf(
                        CustomAccessibilityAction(editLabel) {
                            onEditGain()
                            true
                        },
                        resetAction,
                    )
                },
            enabled = band.enabled,
            topToBottom = false,
            colors = colors,
            interactionSource = interactions,
            thumb = {
                SliderDefaults.Thumb(
                    interactionSource = interactions, isVertical = true, colors = colors, enabled = band.enabled,
                    thumbSize = DpSize(13.dp, 13.dp),
                )
            },
            track = {
                SliderDefaults.CenteredTrack(
                    sliderState = it, modifier = Modifier.width(3.dp), enabled = band.enabled, colors = colors,
                    drawStopIndicator = null, drawTick = { _, _ -> }, thumbTrackGapSize = 0.dp,
                    trackCornerSize = 2.dp, trackInsideCornerSize = 0.dp,
                )
            },
        )
        Text(frequencyLabel, modifier = labelModifier, color = palette.textSub, style = labels, maxLines = 1)
    }
}
