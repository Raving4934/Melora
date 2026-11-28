package com.leyu.melora.playback

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/** 夹具内仍由正常 init 绑定偏好；即使用例失败也归还原来的绑定和内存设置。 */
internal class IsolatedSettingsRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val type = MeloraSettings.javaClass
            val prefs = type.getDeclaredField("prefs").apply { isAccessible = true }
            val initialized = type.getDeclaredField("initialized").apply { isAccessible = true }
            val previousPrefs = prefs.get(null)
            val previousInitialized = initialized.getBoolean(null)
            val previousStates = type.declaredFields.filter { it.type == MutableStateFlow::class.java }.map {
                @Suppress("UNCHECKED_CAST")
                val state = it.apply { isAccessible = true }.get(null) as MutableStateFlow<Any?>
                state to state.value
            }
            try {
                initialized.setBoolean(null, false)
                base.evaluate()
            } finally {
                prefs.set(null, previousPrefs)
                initialized.setBoolean(null, previousInitialized)
                previousStates.forEach { (state, value) -> state.value = value }
            }
        }
    }
}
