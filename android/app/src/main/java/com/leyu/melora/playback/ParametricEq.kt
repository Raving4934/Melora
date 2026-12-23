package com.leyu.melora.playback

/** 可编辑的均衡器配置。关闭时保留前级和所有频段，供用户再次启用。 */
internal data class ParametricEq(
    val enabled: Boolean = false,
    val preampDb: Float = 0f,
    val bands: List<Band> = emptyList(),
) {
    init {
        require(preampDb in PREAMP_DB)
        require(bands.size <= MAX_BANDS)
    }

    // 图示频点与参数滤波器共享可编辑列表。提前排序，音频线程不分配临时集合。
    val points = bands.filter { it.type == Type.Graphic && it.enabled }.sortedBy { it.frequencyHz }
    val active = enabled && (preampDb != 0f || bands.any { it.enabled && it.gainDb != 0f })

    enum class Type {
        Peak,
        LowShelf,
        HighShelf,
        Graphic,
    }

    data class Band(
        val type: Type = Type.Peak,
        val frequencyHz: Float = 1000f,
        val gainDb: Float = 0f,
        val q: Float = 0.70710677f,
        val enabled: Boolean = true,
    ) {
        init {
            require(frequencyHz in FREQUENCY_HZ)
            require(gainDb in GAIN_DB)
            require(q in Q)
        }
    }

    companion object {
        const val MAX_AUTO_EQ_BANDS = 20
        const val MAX_BANDS = MAX_AUTO_EQ_BANDS + 10 // 旧档还可能包含一条十段曲线
        const val MAX_AUTO_EQ_TEXT = 64 * 1024
        val FREQUENCY_HZ = 10f..24_000f
        val GAIN_DB = -30f..30f
        val Q = 0.05f..50f
        val PREAMP_DB = -60f..12f

        private const val NUMBER = "[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?"
        private val preampLine = Regex("Preamp:\\s*($NUMBER)\\s*dB", RegexOption.IGNORE_CASE)
        private val filterLine = Regex(
            "Filter\\s+(\\d+)\\s*:\\s*(ON|OFF)\\s+(PK|LSC?|HSC?)\\s+" +
                "Fc\\s+($NUMBER)\\s*Hz\\s+Gain\\s+($NUMBER)\\s*dB\\s+Q\\s+($NUMBER)",
            RegexOption.IGNORE_CASE,
        )

        /** 读取 AutoEQ 的 ParametricEQ.txt。解析成功后，结果可直接在同一组参数中编辑。 */
        fun parseAutoEq(text: String): ParametricEq {
            require(text.length <= MAX_AUTO_EQ_TEXT) { "ParametricEQ file is too large" }
            var preamp: Float? = null
            val bands = mutableListOf<Band>()
            val indexes = mutableSetOf<Int>()
            for ((index, raw) in text.removePrefix("\uFEFF").lineSequence().withIndex()) {
                val line = raw.substringBefore('#').trim()
                if (line.isBlank()) continue
                val errorMessage = "Invalid ParametricEQ at line ${index + 1}"
                val preampMatch = preampLine.matchEntire(line)
                if (preampMatch != null) {
                    val value = preampMatch.groupValues[1].toFloat()
                    require(preamp == null && value in PREAMP_DB) { errorMessage }
                    preamp = value
                    continue
                }
                val match = requireNotNull(filterLine.matchEntire(line)) { errorMessage }
                val (number, toggle, kind, frequency, gain, quality) = match.destructured
                val id = number.toIntOrNull()
                require(id != null && id > 0 && indexes.add(id) && bands.size < MAX_AUTO_EQ_BANDS) { errorMessage }
                val type = when {
                    kind.equals("PK", ignoreCase = true) -> Type.Peak
                    kind.startsWith("L", ignoreCase = true) -> Type.LowShelf
                    else -> Type.HighShelf
                }
                val frequencyHz = frequency.toFloat()
                val gainDb = gain.toFloat()
                val q = quality.toFloat()
                require(frequencyHz in FREQUENCY_HZ && gainDb in GAIN_DB && q in Q) { errorMessage }
                bands += Band(type, frequencyHz, gainDb, q, toggle.equals("ON", ignoreCase = true))
            }
            require(bands.isNotEmpty()) { "ParametricEQ file contains no bands" }
            return ParametricEq(enabled = true, preampDb = preamp ?: 0f, bands = bands.toList())
        }
    }
}
