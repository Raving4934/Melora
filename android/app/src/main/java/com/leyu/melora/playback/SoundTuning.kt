package com.leyu.melora.playback

import com.leyu.melora.R
import org.json.JSONArray
import org.json.JSONObject

/** 切换预设或关闭音效不会覆盖上次手动调整。 */
internal data class SoundTuning(
    val tone: String = AudioEffects.OFF,
    val manual: GraphicEq = GraphicEq(),
    val concert: Boolean = false,
    val manualBase: String = AudioEffects.OFF,
) {
    init {
        require(tone == MANUAL || isBaseTone(tone))
        require(isBaseTone(manualBase))
    }

    val isManual get() = tone == MANUAL
    val preset = if (isManual) AudioEffects.Preset(MANUAL, R.string.dsp_eq, concert, manual)
        else AudioEffects.preset(tone).copy(concert = concert)
    val curve get() = preset.equalizer

    // 浏览预设时以当前音色为起点，恢复手动曲线后仍沿用首次微调的音色。
    private val baseTone get() = if (isManual) manualBase else tone
    val baseCurve get() = AudioEffects.preset(baseTone).equalizer
    val hasManualCurve get() = manual != AudioEffects.preset(manualBase).equalizer

    fun withGain(index: Int, gain: Float): SoundTuning {
        if (curve.gains[index] == gain) return this
        val gains = curve.gains.toMutableList().apply { this[index] = gain }
        return if (gains == baseCurve.gains) resetManual()
        else copy(tone = MANUAL, manual = GraphicEq(gains), manualBase = baseTone)
    }

    fun resetManual() = SoundTuning(tone = baseTone, concert = concert)

    fun encode() = JSONObject().put("tone", tone).put("manual", JSONArray(manual.gains))
        .put("concert", concert).put("manualBase", manualBase)

    companion object {
        const val MANUAL = "manual"

        private fun isBaseTone(id: String) = id == AudioEffects.OFF || AudioEffects.tones.any { it.id == id }

        fun fromLegacyPreset(id: String): SoundTuning =
            if (id == AudioEffects.hall.id) SoundTuning(concert = true)
            else SoundTuning(tone = AudioEffects.preset(id).id)

        fun decode(value: JSONObject): SoundTuning {
            val gains = value.getJSONArray("manual")
            require(gains.length() == GraphicEq.frequencies.size)
            return SoundTuning(
                value.get("tone") as String,
                GraphicEq(List(gains.length()) { (gains.get(it) as Number).toFloat() }),
                value.get("concert") as Boolean,
                if (value.has("manualBase")) value.get("manualBase") as String else AudioEffects.OFF,
            )
        }
    }
}
