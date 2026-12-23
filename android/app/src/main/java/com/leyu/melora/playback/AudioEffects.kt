package com.leyu.melora.playback

import androidx.annotation.StringRes
import com.leyu.melora.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 唯一预设目录与PCM处理状态；不再创建Android原生音效或控制播放器音量。 */
internal object AudioEffects {
    const val OFF = "off"
    // 曲线定义各频段的相对增益。播放引擎负责电平补偿和声道联动限幅。
    data class Preset(
        val id: String,
        @StringRes val label: Int = R.string.dsp_tone_off,
        val concert: Boolean = false,
        val equalizer: GraphicEq = GraphicEq(),
    ) {
        val enabled get() = concert || equalizer.active
    }

    private fun tone(id: String, @StringRes label: Int, vararg gains: Float) =
        Preset(id, label, equalizer = GraphicEq(gains.toList()))

    val tones = listOf(
        tone("pop", R.string.dsp_tone_pop, 1.5f, 2f, 2.4f, .7f, -1.2f, -1f, .5f, 2.4f, 3f, 1f),
        tone("vocal", R.string.dsp_tone_vocal, -3.5f, -3f, -2.5f, -1f, 1f, 2.8f, 3.8f, 2.6f, -.8f, -2f),
        tone("bass", R.string.dsp_tone_bass, 2f, 4.5f, 6f, 5.5f, 1.5f, -2f, -3f, -1.5f, -1f, -2f),
        tone("rock", R.string.dsp_tone_rock, 1f, 2f, 3.5f, 1f, 2.5f, 5.5f, 1f, 5f, 1f, -2f),
        tone("soft", R.string.dsp_tone_soft, 0f, 1f, 1f, .5f, 0f, 0f, -1f, -2f, -2.5f, -3f),
        tone("warm", R.string.dsp_tone_warm, 1f, 2f, 2.5f, 2f, 1f, 0f, -.5f, -1f, -1.5f, -1f),
        tone("speech", R.string.dsp_tone_speech, -12f, -11f, -8f, -3f, 1f, 4.5f, 3f, -2.5f, -8f, -10f),
    )
    val hall = Preset("concert", R.string.dsp_hall, concert = true)
    val presets = listOf(Preset(OFF), hall) + tones
    fun preset(id: String): Preset = presets.firstOrNull { it.id == id } ?: presets.first()

    enum class Phase { Idle, Applying, Applied, Failed }
    data class State(
        val presetId: String = OFF,
        val phase: Phase = Phase.Idle,
        val message: String? = null,
        val processing: Boolean = presetId != OFF,
    ) {
        val active get() = phase == Phase.Applied && processing
    }
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    @StringRes
    fun statusLabel(selected: String, result: State, playing: Boolean): Int = when {
        result.presetId != selected -> R.string.dsp_waiting
        result.phase == Phase.Applying -> R.string.dsp_applying
        result.phase == Phase.Failed -> R.string.dsp_failed
        result.phase == Phase.Applied && result.message != null -> R.string.dsp_applied_detail
        selected == OFF && !result.processing -> R.string.dsp_inactive
        result.phase == Phase.Idle -> R.string.dsp_on_play
        selected == OFF -> R.string.dsp_active
        playing -> R.string.dsp_selected
        else -> R.string.dsp_ready
    }

    internal fun report(state: State) { mutableState.value = state }
    internal fun resetState() { mutableState.value = State() }
}
