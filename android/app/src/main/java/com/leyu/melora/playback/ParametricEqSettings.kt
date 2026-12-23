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

/** 空名称保留默认方案。每个已绑定的输出拥有独立选择，全局选择供未绑定输出使用。 */
internal data class EqProfiles(
    val profiles: Map<String, ParametricEq> = mapOf("" to ParametricEq()),
    val selected: String = "",
    val bindings: Map<String, String> = emptyMap(),
    val concert: Boolean = false,
    private val overrides: Map<String, QuickEffect> = emptyMap(),
) {
    sealed interface QuickEffect {
        data class Tone(val id: String) : QuickEffect {
            init { require(tone(id) != null) }
        }

        data class Adjustment(val equalizer: ParametricEq) : QuickEffect
    }

    init {
        require("" in profiles && selected in profiles && profiles.size <= MAX_PROFILES)
        require(profiles.keys.all { it.isEmpty() || validName(it) })
        require(profiles.keys.map { it.lowercase() }.distinct().size == profiles.size)
        require(bindings.all { (key, name) -> key.matches(deviceKey) && name in profiles })
        require(overrides.keys.all { it.isEmpty() || it in bindings })
    }

    // 旧版默认方案可能包含用户的曲线，空白默认项无需出现在保存列表中。
    val savedNames: List<String> = if (profiles.getValue("") == ParametricEq()) {
        profiles.keys.filter(String::isNotEmpty)
    } else profiles.keys.toList()

    fun nameFor(device: String?): String = device?.let(bindings::get) ?: selected

    // 快捷音色随当前选择的作用域生效，多个设备使用同名方案时也不会彼此改写。
    private fun scopeFor(device: String?): String = device?.takeIf { it in bindings }.orEmpty()
    private fun overrideFor(device: String?) = overrides[scopeFor(device)]

    fun hasOverride(device: String?) = overrideFor(device) != null
    fun hasQuickAdjustment(device: String?) = overrideFor(device) is QuickEffect.Adjustment
    fun isProfileActive(name: String, device: String?) = !hasOverride(device) && nameFor(device) == name
    fun activeTone(device: String?) = (overrideFor(device) as? QuickEffect.Tone)?.id

    fun forDevice(device: String?): ParametricEq = when (val effect = overrideFor(device)) {
        is QuickEffect.Tone -> checkNotNull(tone(effect.id)).equalizer
        is QuickEffect.Adjustment -> effect.equalizer
        null -> profiles.getValue(nameFor(device))
    }

    fun output(device: String?, preview: AudioEffects.Preview? = null): AudioEffects.Preset {
        val listening = preview?.takeIf { it.device == device && it.source === this }
        if (listening?.original == true) return AudioEffects.preset(AudioEffects.OFF).copy(auditioning = true)
        val eq = listening?.draft ?: forDevice(device)
        val preset = activeTone(device)?.takeIf { listening == null }?.let(::tone)
            ?: AudioEffects.preset(AudioEffects.OFF)
        return preset.copy(equalizer = eq, concert = concert, auditioning = listening != null && !eq.active && !concert)
    }

    /** 再次点击当前内置音色时恢复基础方案。 */
    fun toggle(id: String, device: String?): EqProfiles =
        if (activeTone(device) == id) restoreFor(device)
        else copy(overrides = overrides + (scopeFor(device) to QuickEffect.Tone(id)))

    fun restoreFor(device: String?): EqProfiles = copy(overrides = overrides - scopeFor(device))

    fun applyQuick(value: ParametricEq, device: String?): EqProfiles =
        copy(overrides = overrides + (scopeFor(device) to QuickEffect.Adjustment(value)))

    fun edit(name: String, value: ParametricEq): EqProfiles {
        require(name in profiles)
        return copy(profiles = profiles + (name to value))
    }

    fun choose(name: String, device: String?): EqProfiles {
        require(name in profiles)
        val scope = scopeFor(device)
        val remaining = overrides - scope
        return if (scope.isEmpty()) copy(selected = name, overrides = remaining)
        else copy(bindings = bindings + (scope to name), overrides = remaining)
    }

    fun bind(device: String, enabled: Boolean): EqProfiles {
        if (!enabled) return copy(bindings = bindings - device, overrides = overrides - device)
        if (device in bindings) return this
        val effect = overrides[""]
        return copy(
            bindings = bindings + (device to selected),
            overrides = if (effect != null) overrides + (device to effect) else overrides,
        )
    }

    fun available(name: String, except: String? = null) = validName(name) &&
        profiles.keys.none { it != except && it.equals(name, ignoreCase = true) }

    fun create(name: String, value: ParametricEq): EqProfiles {
        require(available(name) && profiles.size < MAX_PROFILES)
        return copy(profiles = profiles + (name to value))
    }

    fun rename(old: String, name: String): EqProfiles {
        require(old.isNotEmpty() && old in profiles && available(name, old))
        return copy(
            profiles = profiles.mapKeys { if (it.key == old) name else it.key },
            selected = if (selected == old) name else selected,
            bindings = bindings.mapValues { if (it.value == old) name else it.value },
        )
    }

    fun remove(name: String): EqProfiles {
        require(name.isNotEmpty())
        val removed = bindings.filterValues { it == name }.keys
        val remaining = overrides - removed
        return copy(
            profiles = profiles - name,
            selected = if (selected == name) "" else selected,
            bindings = bindings - removed,
            overrides = if (selected == name) remaining - "" else remaining,
        )
    }

    fun encode() = JSONObject().put("selected", selected)
        .put("profiles", JSONArray().apply {
            for ((name, eq) in profiles) put(eq.encodeSettings().put("name", name))
        })
        .put("devices", JSONObject(bindings))
        .put("concert", concert)
        .put("overrides", JSONObject().apply {
            overrides.forEach { (scope, effect) ->
                put(scope, when (effect) {
                    is QuickEffect.Tone -> effect.id
                    is QuickEffect.Adjustment -> effect.equalizer.encodeSettings()
                })
            }
        })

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
            if (id == AudioEffects.OFF) return value.copy(overrides = emptyMap(), concert = false)
            val hall = id == AudioEffects.hall.id
            val preset = if (hall) AudioEffects.stageTone else AudioEffects.tones
                .firstOrNull { it.id == id && id in listOf("pop", "vocal", "rock", "speech", "bass") } ?: return value
            val effect = QuickEffect.Tone(preset.id)
            val overrides = buildMap {
                (value.bindings + ("" to value.selected)).forEach { (scope, name) ->
                    if (presetOnly || !value.profiles.getValue(name).enabled) put(scope, effect)
                }
            }
            val profiles = if (presetOnly) value.profiles else value.profiles.mapValues { (_, eq) ->
                if (eq.enabled) eq.copy(bands = preset.equalizer.bands + eq.bands) else eq
            }
            return value.copy(profiles = profiles, concert = hall, overrides = overrides)
        }

        fun decode(value: JSONObject, old: String? = null): EqProfiles {
            val decoded = parse(value)
            // 只在尚无独立音色选择的旧档上应用遗留音效。
            return if (value.has("overrides") || value.has("quick") || old == null) decoded else migrate(decoded, old)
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
            val selected = value.get("selected") as String
            val bindings = names("devices")
            val overrides = when {
                value.has("overrides") -> {
                    val obj = value.getJSONObject("overrides")
                    obj.keys().asSequence().associateWith { scope ->
                        when (val effect = obj.get(scope)) {
                            is String -> QuickEffect.Tone(effect)
                            is JSONObject -> QuickEffect.Adjustment(decodeParametricEqSettings(effect))
                            else -> error("无效的快捷音效")
                        }
                    }
                }
                value.has("quick") -> {
                    // 旧档按方案名存储预设。迁移时保留当前选中方案与各绑定设备上实际生效的音色。
                    val tones = names("quick").mapValues { (name, id) ->
                        require(name in profiles)
                        QuickEffect.Tone(id)
                    }
                    buildMap {
                        (bindings + ("" to selected)).forEach { (scope, name) ->
                            tones[name]?.let { put(scope, it) }
                        }
                    }
                }
                else -> emptyMap()
            }
            val concert = if (value.has("concert")) value.getBoolean("concert") else false
            return EqProfiles(profiles, selected, bindings, concert, overrides)
        }
    }
}
