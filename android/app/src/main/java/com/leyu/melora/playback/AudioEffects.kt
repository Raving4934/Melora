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
        @StringRes val hint: Int = R.string.dsp_eq_hint,
        val concert: Boolean = false,
        val equalizer: ParametricEq = ParametricEq(),
        val replayGain: Float = 1f,
        val auditioning: Boolean = false,
    ) {
        val normalizationGain = replayGain.takeIf { it.isFinite() && it > 0f } ?: 1f
        val enabled get() = concert || equalizer.active || normalizationGain != 1f
        // 试听归零和原声对比时只切滤波器，避免在短暂旁路时重建输出。
        val needsFloat get() = enabled || auditioning
    }

    // 仅存在于编辑期间。源方案或路由一旦改变，旧草稿对新输出立即失效。
    data class Preview(val source: EqProfiles, val device: String?, val draft: ParametricEq, val original: Boolean)
    val preview = MutableStateFlow<Preview?>(null)

    private val hz = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    private fun tone(id: String, @StringRes label: Int, @StringRes hint: Int, vararg gains: Float): Preset {
        require(gains.size == hz.size)
        return Preset(id, label, hint, equalizer = ParametricEq(true, bands = hz.mapIndexed { i, f ->
            ParametricEq.Band(ParametricEq.Type.Graphic, f.toFloat(), gains[i])
        }))
    }

    val effectPresets = listOf(
        tone("pop", R.string.dsp_tone_pop, R.string.dsp_tone_pop_hint, 1.5f, 2f, 2.4f, .7f, -1.2f, -1f, .5f, 2.4f, 3f, 1f),
        tone("vocal", R.string.dsp_tone_vocal, R.string.dsp_tone_vocal_hint, -3.5f, -3f, -2.5f, -1f, 1f, 2.8f, 3.8f, 2.6f, -.8f, -2f),
        tone("speech", R.string.dsp_tone_speech, R.string.dsp_tone_speech_hint, -12f, -11f, -8f, -3f, 1f, 4.5f, 3f, -2.5f, -8f, -10f),
        tone("rock", R.string.dsp_tone_rock, R.string.dsp_tone_rock_hint, 1f, 2f, 3.5f, 1f, 2.5f, 5.5f, 1f, 5f, 1f, -2f),
        tone("warm", R.string.dsp_tone_warm, R.string.dsp_tone_warm_hint, 1f, 2f, 2.5f, 2f, 1f, 0f, -.5f, -1f, -1.5f, -1f),
        tone("bass", R.string.dsp_tone_bass, R.string.dsp_tone_bass_hint, 2f, 4.5f, 6f, 5.5f, 1.5f, -2f, -3f, -1.5f, -1f, -2f),
    )
    val flat = tone("flat", R.string.dsp_tone_flat, R.string.dsp_eq_hint, *FloatArray(10))
    val tones = listOf(flat) + effectPresets +
        tone("soft", R.string.dsp_tone_soft, R.string.dsp_eq_hint, 0f, 1f, 1f, .5f, 0f, 0f, -1f, -2f, -2.5f, -3f)
    // 仅供旧版现场大厅导入。新开关只控制混响。
    val stageTone = tone("stage", R.string.dsp_tone_stage, R.string.dsp_eq_hint, -2f, -1.5f, -1f, -.5f, 0f, .5f, .5f, 0f, -.5f, -1.5f)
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
    fun statusText(selected: String, result: State, playing: Boolean): String = when {
        result.presetId != selected -> "等待应用所选预设"
        result.phase == Phase.Idle -> if (selected == OFF && !result.processing) "未启用音效，点击卡片开启" else "开始播放后应用"
        result.phase == Phase.Applying -> "正在应用…"
        result.phase == Phase.Failed -> result.message ?: "未能启用，请关闭后重试"
        result.message != null -> "已启用 · ${result.message}"
        selected == OFF && result.processing -> "调音已启用"
        selected == OFF -> "未启用音效，点击卡片开启"
        playing -> "已启用，再点当前预设取消选择"
        else -> "音效已就绪，再点当前预设取消选择"
    }

    internal fun report(state: State) { mutableState.value = state }
    internal fun resetState() { mutableState.value = State() }
}
