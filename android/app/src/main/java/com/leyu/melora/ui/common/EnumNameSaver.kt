package com.leyu.melora.ui.common

import androidx.compose.runtime.saveable.Saver

/** 只把名称写进界面状态，恢复时未知名称由 rememberSaveable 使用初始值。 */
internal fun <T : Enum<*>?> enumNameSaver(entries: List<T>): Saver<T, String> = Saver(
    save = { it?.name },
    restore = { name -> entries.firstOrNull { it?.name == name } },
)
