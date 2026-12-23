package com.leyu.melora.playback

/** 固定十段的增益，按频率从低到高排列。 */
internal data class GraphicEq(val gains: List<Float> = flatGains) {
    init {
        require(gains.size == frequencies.size && gains.all { it in GAIN_DB })
    }

    val active = gains.any { it != 0f }

    companion object {
        val frequencies = listOf(31, 62, 125, 250, 500, 1_000, 2_000, 4_000, 8_000, 16_000)
        val GAIN_DB = -30f..30f
        private val flatGains = List(frequencies.size) { 0f }
    }
}
