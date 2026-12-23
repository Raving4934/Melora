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
) {
    init {
        require("" in profiles && selected in profiles && profiles.size <= MAX_PROFILES)
        require(profiles.keys.all { it.isEmpty() || validName(it) })
        require(profiles.keys.map { it.lowercase() }.distinct().size == profiles.size)
        require(bindings.all { (key, name) -> key.matches(deviceKey) && name in profiles })
    }

    fun nameFor(device: String?): String = device?.let(bindings::get) ?: selected
    fun forDevice(device: String?) = profiles.getValue(nameFor(device))

    fun edit(name: String, value: ParametricEq): EqProfiles {
        require(name in profiles)
        return copy(profiles = profiles + (name to value))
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
        return EqProfiles(profiles.mapKeys { if (it.key == old) name else it.key },
            if (selected == old) name else selected, bindings.mapValues { if (it.value == old) name else it.value })
    }

    fun remove(name: String): EqProfiles {
        require(name.isNotEmpty())
        return EqProfiles(profiles - name, if (selected == name) "" else selected, bindings.filterValues { it != name })
    }

    fun encode() = JSONObject().put("selected", selected)
        .put("profiles", JSONArray().apply {
            for ((name, eq) in profiles) put(eq.encodeSettings().put("name", name))
        }).put("devices", JSONObject(bindings))

    companion object {
        const val MAX_PROFILES = 32
        const val MAX_NAME = 40
        private val deviceKey = Regex("[0-9a-f]{32}")
        private fun validName(name: String) = name.length in 1..MAX_NAME && name == name.trim() &&
            name.none(Char::isISOControl) && name != "默认" && !name.equals("Default", ignoreCase = true)

        fun decode(value: JSONObject): EqProfiles {
            if (!value.has("profiles")) return EqProfiles(mapOf("" to decodeParametricEqSettings(value)))
            val entries = value.getJSONArray("profiles")
            require(entries.length() in 1..MAX_PROFILES)
            val profiles = buildMap {
                repeat(entries.length()) { index ->
                    val entry = entries.getJSONObject(index)
                    require(put(entry.get("name") as String, decodeParametricEqSettings(entry)) == null)
                }
            }
            val devices = value.getJSONObject("devices")
            return EqProfiles(profiles, value.get("selected") as String,
                devices.keys().asSequence().associateWith { devices.get(it) as String })
        }
    }
}
