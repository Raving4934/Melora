package com.leyu.melora.playback

import androidx.annotation.StringRes
import com.leyu.melora.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 唯一预设目录与PCM处理状态；不再创建Android原生音效或控制播放器音量。 */
internal object AudioEffects {
    const val OFF = "off"
    // 曲线只表达音色，不在目录层叠加峰值归一化、负前级或第二套 BassBoost。
    // 引擎按实际滤波器频响一次校准宽带电平；峰值由末端声道联动限幅保护。
    data class Preset(
        val id: String,
        @StringRes val label: Int = R.string.dsp_tone_off,
        val concert: Boolean = false,
        val equalizer: ParametricEq = ParametricEq(),
        val replayGain: Float = 1f,
        val auditioning: Boolean = false,
    ) {
        val normalizationGain = replayGain.takeIf { it.isFinite() && it > 0f } ?: 1f
        val enabled get() = concert || equalizer.active || normalizationGain != 1f
        // 试听归零和原声对比时只切滤波器，避免在短暂旁路时重建输出。
        val needsFloat get() = enabled || auditioning
        val toneTitle get() = when {
            id != OFF -> label
            equalizer.active -> R.string.dsp_custom
            concert -> R.string.dsp_hall
            else -> R.string.dsp_tone_off
        }
    }

    // 仅存在于编辑期间。源方案或路由一旦改变，旧草稿对新输出立即失效。
    data class Preview(val source: EqProfiles, val device: String?, val draft: ParametricEq, val original: Boolean)
    val preview = MutableStateFlow<Preview?>(null)

    private val hz = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    private fun tone(id: String, @StringRes label: Int, vararg gains: Float): Preset {
        require(gains.size == hz.size)
        return Preset(id, label, equalizer = ParametricEq(true, bands = hz.mapIndexed { i, f ->
            ParametricEq.Band(ParametricEq.Type.Graphic, f.toFloat(), gains[i])
        }))
    }

    val flat = tone("flat", R.string.dsp_tone_flat, *FloatArray(10))
    val tones = listOf(
        flat,
        tone("pop", R.string.dsp_tone_pop, 1.5f, 2f, 2.4f, .7f, -1.2f, -1f, .5f, 2.4f, 3f, 1f),
        tone("vocal", R.string.dsp_tone_vocal, -3.5f, -3f, -2.5f, -1f, 1f, 2.8f, 3.8f, 2.6f, -.8f, -2f),
        tone("bass", R.string.dsp_tone_bass, 2f, 4.5f, 6f, 5.5f, 1.5f, -2f, -3f, -1.5f, -1f, -2f),
        tone("rock", R.string.dsp_tone_rock, 1f, 2f, 3.5f, 1f, 2.5f, 5.5f, 1f, 5f, 1f, -2f),
        tone("soft", R.string.dsp_tone_soft, 0f, 1f, 1f, .5f, 0f, 0f, -1f, -2f, -2.5f, -3f),
        tone("warm", R.string.dsp_tone_warm, 1f, 2f, 2.5f, 2f, 1f, 0f, -.5f, -1f, -1.5f, -1f),
        tone("speech", R.string.dsp_tone_speech, -12f, -11f, -8f, -3f, 1f, 4.5f, 3f, -2.5f, -8f, -10f),
    )
    // 仅供旧版现场大厅导入。新开关只控制混响。
    val stageTone = tone("stage", R.string.dsp_tone_stage, -2f, -1.5f, -1f, -.5f, 0f, .5f, .5f, 0f, -.5f, -1.5f)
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
