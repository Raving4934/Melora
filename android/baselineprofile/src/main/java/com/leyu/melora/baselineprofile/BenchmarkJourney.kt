package com.leyu.melora.baselineprofile

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Until

internal const val PACKAGE_NAME = "com.leyu.melora.benchmark"
internal val MAIN_PAGES = listOf("排行榜", "发现", "歌单", "听书", "我的列表")

internal fun MacrobenchmarkScope.prepareLibrary() {
    pressHome()
    startActivityAndWait(Intent().setClassName(PACKAGE_NAME, "com.leyu.melora.MainActivity").putExtra("tab", "6"))
    val seeded = device.executeShellCommand("content call --uri content://$PACKAGE_NAME.fixture --method seed")
    check(seeded.contains("songs=300")) { "测试目录初始化失败：$seeded" }
    device.waitForIdle()
}

internal fun MacrobenchmarkScope.visitLibraryDetails() {
    for ((entry, title) in listOf("收藏" to "我的收藏", "最近" to "最近播放")) {
        requireNotNull(device.wait(Until.findObject(By.text(entry)), UI_TIMEOUT_MS)).click()
        check(device.wait(Until.hasObject(By.text(title)), UI_TIMEOUT_MS)) { "未进入$title" }
        check(device.wait(Until.hasObject(By.textContains("测试歌曲 1")), UI_TIMEOUT_MS)) { "${title}未显示测试歌曲" }
        device.waitForIdle()
        device.pressBack()
        check(device.wait(Until.hasObject(By.text("我的列表")), UI_TIMEOUT_MS)) { "返回后目录页丢失" }
        device.waitForIdle()
    }
}

internal fun MacrobenchmarkScope.openMainPage(label: String) {
    clickStable(By.desc("打开侧栏"))
    clickStable(By.text(label))
    check(device.wait(Until.gone(By.text("乐屿 Melora")), UI_TIMEOUT_MS)) { "侧栏未收回：$label" }
    check(device.wait(Until.hasObject(By.desc("打开侧栏")), UI_TIMEOUT_MS)) { "未返回主页面：$label" }
    device.waitForIdle()
}

/** 标签可能只是菜单项的子节点；等待实际点击区域停止移动，避免点击侧栏入场动画中的旧坐标。 */
private fun MacrobenchmarkScope.clickStable(selector: BySelector) {
    val deadline = SystemClock.elapsedRealtime() + UI_TIMEOUT_MS
    var previous: Rect? = null
    var stableSince = 0L
    while (SystemClock.elapsedRealtime() < deadline) {
        val target = device.findObject(selector)?.let { node ->
            generateSequence(node) { it.parent }.firstOrNull { it.isClickable }
        }
        val bounds = target?.visibleBounds
        val now = SystemClock.elapsedRealtime()
        if (bounds == null || bounds.isEmpty || bounds != previous) {
            previous = bounds
            stableSince = now
        } else if (now - stableSince >= 200L) {
            target.click()
            return
        }
        SystemClock.sleep(50)
    }
    error("点击目标未稳定：$selector")
}

private const val UI_TIMEOUT_MS = 3_000L
