package com.leyu.melora.playback

import android.content.SharedPreferences
import androidx.core.content.edit

enum class ComponentBlurMode(val storageValue: String) {
    Off("off"), Header("header"), All("all");

    companion object {
        internal fun restore(value: String?, fallback: ComponentBlurMode = Off): ComponentBlurMode =
            entries.firstOrNull { it.storageValue == value } ?: fallback

        internal fun fromLegacy(enabled: Boolean): ComponentBlurMode = if (enabled) Header else Off
    }
}

private const val LEGACY_BLUR_TOP_BAR = "basic.blurTopBar"

internal fun loadComponentBlurMode(preferences: SharedPreferences, migrate: Boolean = true): ComponentBlurMode {
    val key = MeloraSettings.KEY_COMPONENT_BLUR_MODE
    val values = preferences.all
    val stored = values[key] as? String
    if (!values.containsKey(LEGACY_BLUR_TOP_BAR)) return ComponentBlurMode.restore(stored)

    val mode = if (stored == null) {
        ComponentBlurMode.fromLegacy(values[LEGACY_BLUR_TOP_BAR] as? Boolean ?: false)
    } else {
        ComponentBlurMode.restore(stored)
    }
    if (migrate) preferences.edit {
        if (stored == null) putString(key, mode.storageValue)
        remove(LEGACY_BLUR_TOP_BAR)
    }
    return mode
}
