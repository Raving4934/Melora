package com.leyu.melora.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 唯一预设目录与PCM处理状态；不再创建Android原生音效或控制播放器音量。 */
internal object AudioEffects {
    const val OFF = "off"
    // 曲线只表达音色，不在目录层叠加峰值归一化、负前级或第二套 BassBoost。
    // 引擎按实际滤波器频响一次校准宽带电平；峰值由末端声道联动限幅保护。
    data class Preset(
        val id: String,
        val label: String,
        val hint: String,
        val concert: Boolean = false,
        val equalizer: ParametricEq = ParametricEq(),
        val replayGain: Float = 1f,
    ) {
        val normalizationGain = replayGain.takeIf { it.isFinite() && it > 0f } ?: 1f
        val enabled get() = concert || equalizer.active || normalizationGain != 1f
    }

    private val hz = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    private fun tone(id: String, label: String, hint: String, vararg gains: Float): Preset {
        require(gains.size == hz.size)
        return Preset(id, label, hint, equalizer = ParametricEq(true, bands = hz.mapIndexed { i, f ->
            ParametricEq.Band(ParametricEq.Type.Graphic, f.toFloat(), gains[i])
        }))
    }

    val effectPresets = listOf(
        tone("pop", "流行音乐", "节奏饱满，高频明亮", 1.5f, 2f, 2.4f, .7f, -1.2f, -1f, .5f, 2.4f, 3f, 1f),
        tone("vocal", "清澈人声", "减轻低频遮蔽", -3.5f, -3f, -2.5f, -1f, 1f, 2.8f, 3.8f, 2.6f, -.8f, -2f),
        tone("speech", "听书增强", "减少轰鸣，突出对白", -12f, -11f, -8f, -3f, 1f, 4.5f, 3f, -2.5f, -8f, -10f),
        tone("rock", "摇滚重音", "突出鼓点和吉他", 1f, 2f, 3.5f, 1f, 2.5f, 5.5f, 1f, 5f, 1f, -2f),
        tone("warm", "温暖", "柔化高频，增厚中低频", 1f, 2f, 2.5f, 2f, 1f, 0f, -.5f, -1f, -1.5f, -1f),
        tone("bass", "震撼重低音", "增强低频力度", 2f, 4.5f, 6f, 5.5f, 1.5f, -2f, -3f, -1.5f, -1f, -2f),
    )
    val flat = tone("flat", "平直", "", *FloatArray(10))
    val tones = listOf(flat) + effectPresets +
        tone("soft", "柔和耐听", "降低高频刺激", 0f, 1f, 1f, .5f, 0f, 0f, -1f, -2f, -2.5f, -3f)
    // 仅供旧版现场大厅导入。新开关只控制混响。
    val stageTone = tone("stage", "大厅音色", "", -2f, -1.5f, -1f, -.5f, 0f, .5f, .5f, 0f, -.5f, -1.5f)
    val hall = Preset("concert", "现场大厅", "增加大厅空间感", concert = true)
    val presets = listOf(Preset(OFF, "音效关闭", ""), hall) + tones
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
