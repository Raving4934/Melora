package com.leyu.melora.playback

import org.json.JSONArray
import org.json.JSONObject

/** 偏好、备份和编辑草稿共用同一份参数格式。 */
internal fun ParametricEq.encodeSettings() = JSONObject()
    .put("enabled", enabled)
    .put("preampDb", preampDb.toDouble())
    .put("bands", JSONArray().apply {
        for (band in bands) {
            put(JSONObject()
                .put("type", band.type.name)
                .put("frequencyHz", band.frequencyHz.toDouble())
                .put("gainDb", band.gainDb.toDouble())
                .put("q", band.q.toDouble())
                .put("enabled", band.enabled))
        }
    })

internal fun decodeParametricEqSettings(value: JSONObject): ParametricEq {
    val bands = value.getJSONArray("bands")
    require(bands.length() <= ParametricEq.MAX_BANDS) { "均衡器滤波器过多" }
    return ParametricEq(
        enabled = value.getBoolean("enabled"),
        preampDb = value.getDouble("preampDb").toFloat(),
        bands = List(bands.length()) { index ->
            val band = bands.getJSONObject(index)
            ParametricEq.Band(
                type = ParametricEq.Type.valueOf(band.getString("type")),
                frequencyHz = band.getDouble("frequencyHz").toFloat(),
                gainDb = band.getDouble("gainDb").toFloat(),
                q = band.getDouble("q").toFloat(),
                enabled = band.getBoolean("enabled"),
            )
        },
    )
}

/** 空名称为内建默认方案。只有明确绑定的输出才覆盖手动选择，切换设备不写偏好。 */
internal data class EqProfiles(
    val profiles: Map<String, ParametricEq> = mapOf("" to ParametricEq()),
    val selected: String = "",
    val bindings: Map<String, String> = emptyMap(),
    val concert: Boolean = false,
    val quick: Map<String, String> = emptyMap(),
) {
    init {
        require("" in profiles && selected in profiles && profiles.size <= MAX_PROFILES)
        require(profiles.keys.all { it.isEmpty() || validName(it) })
        require(profiles.keys.map { it.lowercase() }.distinct().size == profiles.size)
        require(quick.all { (name, id) -> name in profiles && tone(id) != null })
        require(bindings.all { (key, name) -> key.matches(deviceKey) && name in profiles })
    }

    fun nameFor(device: String?): String = device?.let(bindings::get) ?: selected
    fun effective(name: String) = quick[name]?.let { tone(it)?.equalizer } ?: profiles.getValue(name)
    fun forDevice(device: String?) = effective(nameFor(device))

    fun output(device: String?, preview: AudioEffects.Preview? = null): AudioEffects.Preset {
        val listening = preview?.takeIf { it.device == device && it.source === this }
        if (listening?.original == true) return AudioEffects.preset(AudioEffects.OFF).copy(auditioning = true)
        val eq = listening?.draft ?: forDevice(device)
        val preset = AudioEffects.tones.firstOrNull { it.equalizer == eq } ?: AudioEffects.preset(AudioEffects.OFF)
        return preset.copy(equalizer = eq, concert = concert, auditioning = listening != null && !eq.active && !concert)
    }

    /** 快捷选择临时替代该方案。再次点击时恢复，绝不把预设追加到耳机校正上。 */
    fun toggle(id: String, device: String?): EqProfiles {
        val name = nameFor(device)
        val preset = AudioEffects.tones.first { it.id == id }
        if (effective(name) != preset.equalizer) return copy(quick = quick + (name to id))
        return if (name in quick) restore(name)
            else edit(name, preset.equalizer.copy(enabled = false))
    }

    fun restore(name: String) = copy(quick = quick - name)

    fun edit(name: String, value: ParametricEq): EqProfiles {
        require(name in profiles)
        // 关闭临时预设时保留原校正参数，不能用临时曲线覆盖它。
        val saved = if (name in quick && !value.enabled && value == effective(name).copy(enabled = false))
            profiles.getValue(name).copy(enabled = false) else value
        return copy(profiles = profiles + (name to saved), quick = quick - name)
    }

    fun choose(name: String, device: String?): EqProfiles =
        if (device != null && device in bindings) copy(bindings = bindings + (device to name))
        else copy(selected = name)

    fun bind(device: String, enabled: Boolean) =
        copy(bindings = if (enabled) bindings + (device to nameFor(device)) else bindings - device)

    fun available(name: String, except: String? = null) = validName(name) &&
        profiles.keys.none { it != except && it.equals(name, ignoreCase = true) }

    fun duplicate(name: String, device: String?): EqProfiles {
        require(available(name))
        return copy(profiles = profiles + (name to forDevice(device))).choose(name, device)
    }

    fun rename(old: String, name: String): EqProfiles {
        require(old.isNotEmpty() && old in profiles && available(name, old))
        return copy(profiles.mapKeys { if (it.key == old) name else it.key },
            if (selected == old) name else selected, bindings.mapValues { if (it.value == old) name else it.value },
            quick = quick.mapKeys { if (it.key == old) name else it.key })
    }

    fun remove(name: String): EqProfiles {
        require(name.isNotEmpty())
        return copy(profiles - name, if (selected == name) "" else selected, bindings.filterValues { it != name },
            quick = quick - name)
    }

    fun encode() = JSONObject().put("selected", selected)
        .put("profiles", JSONArray().apply {
            for ((name, eq) in profiles) put(eq.encodeSettings().put("name", name))
        }).put("devices", JSONObject(bindings)).put("concert", concert).put("quick", JSONObject(quick))

    companion object {
        const val MAX_PROFILES = 32
        const val MAX_NAME = 40
        private val deviceKey = Regex("[0-9a-f]{32}")
        private fun validName(name: String) = name.length in 1..MAX_NAME && name == name.trim() &&
            name.none(Char::isISOControl) && name != "默认" && !name.equals("Default", ignoreCase = true)

        private fun tone(id: String) = if (id == AudioEffects.stageTone.id) AudioEffects.stageTone
            else AudioEffects.tones.firstOrNull { it.id == id }

        /** 全量旧档合并实际串联的滤波器。只含旧音效字段的部分备份只切换预设，不改任何方案。 */
        fun migrate(value: EqProfiles, id: String?, presetOnly: Boolean = false): EqProfiles {
            if (id == AudioEffects.OFF) return value.copy(quick = emptyMap(), concert = false)
            val hall = id == AudioEffects.hall.id
            val preset = if (hall) AudioEffects.stageTone else AudioEffects.tones
                .firstOrNull { it.id == id && id in listOf("pop", "vocal", "rock", "speech", "bass") } ?: return value
            val quick = mutableMapOf<String, String>()
            val profiles = value.profiles.mapValues { (name, eq) ->
                if (presetOnly || !eq.enabled) {
                    quick[name] = preset.id
                    eq
                } else eq.copy(bands = preset.equalizer.bands + eq.bands)
            }
            return value.copy(profiles = profiles, concert = hall, quick = quick)
        }

        fun decode(value: JSONObject, old: String? = null): EqProfiles {
            val decoded = parse(value)
            // 恢复后即使磁盘仍遗留旧键，也不能再次叠加音色。
            return if (value.has("quick") || old == null) decoded else migrate(decoded, old)
        }

        private fun parse(value: JSONObject): EqProfiles {
            if (!value.has("profiles")) return EqProfiles(mapOf("" to decodeParametricEqSettings(value)))
            val entries = value.getJSONArray("profiles")
            require(entries.length() in 1..MAX_PROFILES)
            val profiles = buildMap {
                repeat(entries.length()) { index ->
                    val entry = entries.getJSONObject(index)
                    require(put(entry.get("name") as String, decodeParametricEqSettings(entry)) == null)
                }
            }
            fun names(key: String): Map<String, String> {
                val obj = value.getJSONObject(key)
                return obj.keys().asSequence().associateWith { obj.get(it) as String }
            }
            return EqProfiles(profiles, value.get("selected") as String,
                names("devices"), if (value.has("concert")) value.getBoolean("concert") else false,
                if (value.has("quick")) names("quick") else emptyMap())
        }
    }
}
