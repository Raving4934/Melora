package com.leyu.melora.ui.settings

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.R
import com.leyu.melora.playback.GraphicEq
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import kotlin.math.roundToInt

private val gainRange = GraphicEq.GAIN_DB
private const val gainStepsPerDb = 10f
private val gainSteps = ((gainRange.endInclusive - gainRange.start) * gainStepsPerDb).roundToInt() - 1
private val bandGroups = listOf(
    R.string.graphic_eq_low to 0..2,
    R.string.graphic_eq_mid to 3..6,
    R.string.graphic_eq_high to 7..9,
)

@Composable
internal fun GraphicEqualizer(curve: GraphicEq, onGainChange: (Int, Float) -> Unit) {
    val palette = currentMeloraSheetPalette()
    val labels = LocalTextStyle.current.copy(
        fontSize = 11.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum",
    )
    val measurer = rememberTextMeasurer()
    val bandWidth = with(LocalDensity.current) {
        maxOf(34.dp, measurer.measure("+29.9", style = labels.copy(fontWeight = FontWeight.Medium)).size.width.toDp() + 4.dp)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val bands = GraphicEq.frequencies.indices
        val columns = when {
            maxWidth >= bandWidth * bands.count() -> bands.count()
            maxWidth >= bandWidth * 5 -> 5
            else -> (maxWidth / bandWidth).toInt().coerceAtLeast(1)
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (row in bands.chunked(columns)) {
                Column {
                    Row(Modifier.fillMaxWidth()) {
                        for (index in row) {
                            key(index) {
                                GraphicBand(index, GraphicEq.frequencies[index], curve.gains[index], labels, Modifier.weight(1f)) {
                                    onGainChange(index, it)
                                }
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                        for ((label, group) in bandGroups) {
                            val count = row.count { it in group }
                            if (count == 0) continue
                            Column(
                                Modifier.weight(count.toFloat()).padding(horizontal = 4.dp),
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
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GraphicBand(
    index: Int,
    frequency: Int,
    gain: Float,
    labels: TextStyle,
    modifier: Modifier,
    onGainChange: (Float) -> Unit,
) {
    val palette = currentMeloraSheetPalette()
    val inkColor = if (palette.isEInk) palette.textMain else palette.brand
    val rail = palette.textMain.copy(alpha = if (palette.isEInk) 0.4f else 0.16f)
    val colors = SliderDefaults.colors(thumbColor = inkColor, activeTrackColor = inkColor, inactiveTrackColor = rail)
    val interactions = remember { MutableInteractionSource() }
    val slider = remember {
        SliderState(value = gain, steps = gainSteps, trackRange = gainRange).apply {
            shouldAutoSnap = false
            value = gain
        }
    }
    SideEffect { slider.value = gain }

    fun updateGain(requested: Float): Boolean {
        if (!requested.isFinite()) return false
        val snapped = (requested.coerceIn(gainRange) * gainStepsPerDb).roundToInt() / gainStepsPerDb
        if (slider.value == snapped) return false
        slider.value = snapped
        onGainChange(snapped)
        return true
    }
    val frequencyLabel = if (frequency < 1_000) frequency.toString() else "${frequency / 1000}k"
    val displayGain = (gain * gainStepsPerDb).roundToInt() / gainStepsPerDb
    val gainLabel = (if (displayGain > 0f) "+" else "") + displayGain.toString().removeSuffix(".0")
    val description = stringResource(R.string.graphic_eq_band_gain, frequency)
    val resetLabel = stringResource(R.string.graphic_eq_reset_gain)
    val labelModifier = Modifier.clearAndSetSemantics {}
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            gainLabel, modifier = labelModifier, color = if (gain == 0f) palette.textSub else inkColor,
            fontWeight = FontWeight.Medium, style = labels, maxLines = 1,
        )
        VerticalSlider(
            state = slider,
            onValueChange = { updateGain(it) },
            modifier = Modifier.fillMaxWidth().height(140.dp)
                .testTag("eq-graphic-band-$index")
                .semantics {
                    contentDescription = description
                    stateDescription = "${gain.toString().removeSuffix(".0")} dB"
                    customActions = listOf(CustomAccessibilityAction(resetLabel) { updateGain(0f) })
                },
            topToBottom = false,
            colors = colors,
            interactionSource = interactions,
            thumb = {
                SliderDefaults.Thumb(
                    interactionSource = interactions, isVertical = true, colors = colors,
                    thumbSize = DpSize(13.dp, 13.dp),
                )
            },
            track = {
                SliderDefaults.CenteredTrack(
                    sliderState = it, modifier = Modifier.width(3.dp), colors = colors,
                    drawStopIndicator = null, drawTick = { _, _ -> }, thumbTrackGapSize = 0.dp,
                    trackCornerSize = 2.dp, trackInsideCornerSize = 0.dp,
                )
            },
        )
        Text(frequencyLabel, modifier = labelModifier, color = palette.textSub, style = labels, maxLines = 1)
    }
}
