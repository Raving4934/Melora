package com.leyu.melora.playback

import com.leyu.melora.R
import org.json.JSONArray
import org.json.JSONObject

/** 切换预设或关闭音效不会覆盖上次手动调整。 */
internal data class SoundTuning(
    val tone: String = AudioEffects.OFF,
    val manual: GraphicEq = GraphicEq(),
    val concert: Boolean = false,
) {
    init {
        require(tone == AudioEffects.OFF || tone == MANUAL || AudioEffects.tones.any { it.id == tone })
    }

    val preset = if (tone == MANUAL) AudioEffects.Preset(MANUAL, R.string.dsp_eq, concert, manual)
        else AudioEffects.preset(tone).copy(concert = concert)
    val curve get() = preset.equalizer

    fun encode() = JSONObject().put("tone", tone).put("manual", JSONArray(manual.gains)).put("concert", concert)

    companion object {
        const val MANUAL = "manual"

        fun decode(value: JSONObject): SoundTuning {
            val gains = value.getJSONArray("manual")
            require(gains.length() == GraphicEq.frequencies.size)
            return SoundTuning(
                value.get("tone") as String,
                GraphicEq(List(gains.length()) { (gains.get(it) as Number).toFloat() }),
                value.get("concert") as Boolean,
            )
        }
    }
}
