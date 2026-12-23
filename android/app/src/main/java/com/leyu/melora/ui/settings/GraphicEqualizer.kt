package com.leyu.melora.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.R
import com.leyu.melora.playback.ParametricEq
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import kotlin.math.roundToInt

private val gainRange = ParametricEq.GAIN_DB
private const val gainStepsPerDb = 10f
private val gainSteps = ((gainRange.endInclusive - gainRange.start) * gainStepsPerDb).roundToInt() - 1

@Composable
internal fun GraphicEqualizer(profile: ParametricEq, onChange: (ParametricEq) -> Unit) {
    val labels = LocalTextStyle.current.copy(fontSize = 11.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum")
    val measurer = rememberTextMeasurer()
    val scroll = rememberScrollState()
    val bandWidth = with(LocalDensity.current) {
        maxOf(34.dp, measurer.measure("+29.9", style = labels).size.width.toDp() + 4.dp)
    }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(scroll).width(maxOf(maxWidth, bandWidth * profile.bands.size))) {
            // 显示按频率排序，写回沿用原索引，保留 DSP 的滤波器顺序。
            for (index in profile.bands.indices.sortedBy { profile.bands[it].frequencyHz }) {
                key(index) {
                    GraphicBand(
                        index = index,
                        band = profile.bands[index],
                        labels = labels,
                        modifier = Modifier.weight(1f),
                        onGainChange = { gain ->
                            val bands = profile.bands.toMutableList()
                            bands[index] = bands[index].copy(gainDb = gain)
                            onChange(profile.copy(bands = bands))
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GraphicBand(
    index: Int,
    band: ParametricEq.Band,
    labels: TextStyle,
    modifier: Modifier,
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
        else ((frequency / 100f).roundToInt() / 10f).toString().removeSuffix(".0") + "k"
    val gain = (band.gainDb * gainStepsPerDb).roundToInt() / 10f
    val gainLabel = (if (gain > 0f) "+" else "") + gain.toString().removeSuffix(".0")
    val description = "${index + 1} · ${frequency.toString().removeSuffix(".0")} Hz · ${stringResource(R.string.dsp_eq_gain)}"
    val valueDescription = "${band.gainDb.toString().removeSuffix(".0")} dB"
    val status = if (band.enabled) valueDescription else "${stringResource(R.string.dsp_off)} · $valueDescription"
    val labelModifier = Modifier.clearAndSetSemantics { }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(gainLabel, modifier = labelModifier, color = if (band.enabled) palette.textMain else palette.textSub,
            style = labels, maxLines = 1)
        VerticalSlider(
            state = slider,
            onValueChange = { requested ->
                val snapped = (requested * gainStepsPerDb).roundToInt() / gainStepsPerDb
                if (band.enabled && slider.value != snapped) {
                    slider.value = snapped
                    onGainChange(snapped)
                }
            },
            modifier = Modifier.widthIn(max = 48.dp).fillMaxWidth().height(150.dp)
                .testTag("eq-graphic-band-$index")
                .semantics {
                    contentDescription = description
                    stateDescription = status
                },
            enabled = band.enabled,
            topToBottom = false,
            colors = colors,
            interactionSource = interactions,
            thumb = {
                SliderDefaults.Thumb(
                    interactionSource = interactions, isVertical = true, colors = colors, enabled = band.enabled,
                    thumbSize = DpSize(14.dp, 14.dp),
                )
            },
            track = {
                SliderDefaults.CenteredTrack(
                    sliderState = it, modifier = Modifier.width(4.dp), enabled = band.enabled, colors = colors,
                    drawStopIndicator = null, drawTick = { _, _ -> }, thumbTrackGapSize = 0.dp,
                    trackCornerSize = 2.dp, trackInsideCornerSize = 0.dp,
                )
            },
        )
        Text(frequencyLabel, modifier = labelModifier, color = palette.textSub, style = labels, maxLines = 1)
    }
}
