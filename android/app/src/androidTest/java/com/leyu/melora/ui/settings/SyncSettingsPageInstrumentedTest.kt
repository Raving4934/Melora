package com.leyu.melora.ui.settings

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.autofill.AutofillManager
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.window.DialogWindowProvider
import com.leyu.melora.playback.BackupDestination
import com.leyu.melora.playback.BackupSchedule
import com.leyu.melora.playback.BackupSection
import com.leyu.melora.playback.RecordConflict
import com.leyu.melora.playback.WebDavConfig
import com.leyu.melora.playback.WebDavConfigStore
import com.leyu.melora.playback.WEB_DAV_PERMISSION_HINT
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraTheme
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncSettingsPageInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    private fun openPage(
        fixture: Context? = null,
        picker: ActivityResultRegistryOwner? = null,
        fontScale: Float? = null,
    ): () -> Unit {
        val visible = mutableStateOf(true)
        compose.setContent {
            if (visible.value) {
                val activity = LocalContext.current
                val density = LocalDensity.current
                val context = remember(activity, fixture) {
                    if (fixture == null) activity else object : ContextWrapper(activity) {
                        override fun getApplicationContext() = fixture
                    }
                }
                CompositionLocalProvider(
                    LocalContext provides context,
                    LocalDensity provides (fontScale?.let { Density(density.density, it) } ?: density),
                    LocalActivityResultRegistryOwner provides checkNotNull(picker ?: LocalActivityResultRegistryOwner.current),
                ) {
                    MeloraTheme { SettingsPageContent(SettingsSubPage.Sync, onBack = {}) }
                }
            }
        }
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText("配置") and isEnabled() and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        return {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
        }
    }

    private fun dismissSheet() {
        compose.onNode(
            hasAnyAncestor(isDialog()) and SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss),
        ).performSemanticsAction(SemanticsActions.Dismiss)
    }

    private fun withSheetViewport(widthDp: Int, heightDp: Int, test: () -> Unit) {
        val dialog = compose.onNode(isDialog()).assertIsDisplayed()
        val rootView = (dialog.fetchSemanticsNode().root as ViewRootForTest).view
        val dialogView = generateSequence(rootView) { it.parent as? View }
            .first { it is DialogWindowProvider }
        val density = dialogView.resources.displayMetrics.density
        val targetWidth = (widthDp * density).roundToInt()
        val targetHeight = (heightDp * density).roundToInt()
        val originalWidth = dialogView.layoutParams.width
        val originalHeight = dialogView.layoutParams.height
        try {
            compose.runOnUiThread {
                // ModalBottomSheet 在新窗口中布局，宿主 Box 的尺寸不会限制它。
                // 约束实际 dialog Compose 容器；Window 自身的 MATCH_PARENT 重设不会覆盖此约束。
                dialogView.layoutParams = dialogView.layoutParams.apply {
                    width = targetWidth
                    height = targetHeight
                }
            }
            compose.waitUntil(5_000) {
                compose.runOnUiThread { dialogView.width == targetWidth && dialogView.height == targetHeight }
            }
            val bounds = compose.awaitStable(dialog.assertIsDisplayed())
            assertEquals(targetWidth.toFloat(), bounds.width, 1f)
            assertEquals(targetHeight.toFloat(), bounds.height, 1f)
            test()
        } finally {
            compose.runOnUiThread {
                if (dialogView.isAttachedToWindow) {
                    dialogView.layoutParams = dialogView.layoutParams.apply {
                        this.width = originalWidth
                        this.height = originalHeight
                    }
                }
            }
        }
    }

    @Test
    fun backupsRestoreAndAutomaticHaveDistinctDestinationMenus() {
        openPage()
        fun open(title: String) {
            compose.waitUntil { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(title))
            compose.onNodeWithText(title).performClick()
        }
        open("备份")
        listOf("备份至本地", "备份至网络", "备份至本地与网络").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        dismissSheet()
        open("恢复")
        listOf("本地恢复", "网络恢复").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        dismissSheet()
        open("自动备份")
        val option = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        listOf("备份至本地与网络", "备份至本地", "备份至网络", "关闭").forEach {
            compose.onNode(hasText(it) and option).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun backupSheetDisablesUnconfiguredNetworkAndReturnsTheChosenDestination() {
        var selected: BackupDestination? = null
        compose.setContent {
            MeloraTheme { BackupDestinationSheet(restore = false, networkReady = false, onDismiss = {}) { selected = it } }
        }
        compose.onNodeWithText("备份至网络").assertIsNotEnabled()
        compose.onNodeWithText("备份至本地与网络").assertIsNotEnabled()
        compose.onNodeWithText("备份至本地").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { selected == BackupDestination.LOCAL }
    }

    @Test
    fun slowNetworkRestoreKeepsTheDestinationSheetUntilDismissed() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val visible = mutableStateOf(true)
            val config = WebDavConfig("http://127.0.0.1:${server.localPort}/")
            compose.setContent {
                MeloraTheme {
                    if (visible.value) BackupDestinationSheet(
                        restore = true, networkReady = true, networkRestoreConfig = config,
                        onDismiss = { visible.value = false },
                    ) { error("读取列表时不应关闭抽屉") }
                }
            }
            val originalSheet = compose.onNode(isDialog()).fetchSemanticsNode().id
            compose.onNodeWithText("网络恢复").performSemanticsAction(SemanticsActions.OnClick)
            val progress = hasContentDescription("正在读取网络备份")
            compose.waitUntil(5_000) { compose.onAllNodes(progress).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(originalSheet, compose.onNode(isDialog()).fetchSemanticsNode().id)
            dismissSheet()
            compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        }
    }

    @Test
    fun recordConflictsAcceptPartialChoicesAndAllowDeferringTheRest() {
        val playlist = RecordConflict("playlist", "歌单名称", "夜跑", "运动")
        val book = RecordConflict("book", "听书断点", "第 33 章 · 03:15", "第 30 章 · 00:23")
        val conflicts = mutableStateOf(listOf(playlist, book))
        val visible = mutableStateOf(true)
        var submitted = emptyMap<String, Boolean>()
        compose.setContent {
            MeloraTheme {
                if (visible.value) RecordConflictSheet(conflicts.value, onDismiss = { visible.value = false }) { choices ->
                    submitted = choices
                    conflicts.value = conflicts.value.filterNot { it.key in choices }
                }
            }
        }

        val apply = compose.onNodeWithText("应用选择")
        apply.assertIsNotEnabled()
        compose.onNodeWithText(playlist.remoteLabel).performClick().assertIsSelected()
        apply.assertIsEnabled().performClick()
        compose.waitUntil(5_000) { conflicts.value == listOf(book) }
        compose.runOnIdle { assertEquals(mapOf(playlist.key to false), submitted) }
        compose.onNodeWithText(book.title).assertIsDisplayed()
        compose.onNodeWithText(book.localLabel).assertIsNotSelected()
        apply.assertIsNotEnabled()
        compose.onNodeWithText("稍后处理").performClick()
        compose.waitUntil(5_000) { !visible.value }
        compose.runOnIdle { assertEquals(listOf(book), conflicts.value) }
    }

    @Test
    fun recordConflictChoiceSurvivesAFailedAttemptAndClearsWhenCandidatesChange() {
        val original = RecordConflict("old", "歌单名称", "夜跑", "运动")
        val changed = original.copy(key = "changed", remoteLabel = "有氧运动")
        val conflicts = mutableStateOf(listOf(original))
        compose.setContent {
            MeloraTheme { RecordConflictSheet(conflicts.value, onDismiss = {}) { error("连接已断开") } }
        }

        val apply = compose.onNodeWithText("应用选择")
        compose.onNodeWithText(original.localLabel).performClick()
        apply.performClick()
        compose.waitUntil(5_000) { compose.onNodeWithText("连接已断开").isDisplayed() }
        compose.onNodeWithText(original.localLabel).assertIsSelected()
        apply.assertIsEnabled()
        compose.runOnIdle { conflicts.value = listOf(changed) }
        compose.onNodeWithText(changed.localLabel).assertIsNotSelected()
        compose.onNodeWithText(changed.remoteLabel).assertIsDisplayed()
        apply.assertIsNotEnabled()
    }

    @Test
    fun backupAndRestoreIgnorePreferencesCanBeSavedIndependently() = withSettingsFixture { fixture ->
        openPage(fixture)
        val inDialog = hasAnyAncestor(isDialog())
        val checkbox = inDialog and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)

        fun skipOption(label: String) = compose.onNode(checkbox and hasText(label))

        fun selectOption(option: SemanticsNodeInteraction) {
            val bounds = compose.awaitStable(option.performScrollTo().assertIsOff())
            option.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已包含"))
            option.performClick().assertIsOn()
            option.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "已跳过"))
            assertEquals("勾选后选项应停留在原位置", bounds, compose.awaitStable(option))
            compose.onAllNodes(checkbox, useUnmergedTree = true).assertCountEquals(BackupSection.entries.size)
            compose.onAllNodes(hasText("跳过") and inDialog, useUnmergedTree = true).assertCountEquals(0)
            compose.onNode(hasText("已跳过 1 类") and inDialog).assertExists()
        }

        fun entry(title: String, ignoredCount: Int = 0): SemanticsNodeInteraction {
            compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(title))
            val status = if (ignoredCount == 0) {
                !hasText("已跳过", substring = true) and !hasText("未跳过", substring = true)
            } else {
                hasText("已跳过 $ignoredCount 类")
            }
            return compose.onNode(hasText(title) and hasClickAction()).assert(status)
        }

        entry("备份时跳过").performClick()
        compose.onNode(hasText("备份时跳过") and inDialog).assertIsDisplayed()
        val save = compose.onNode(hasText("保存") and hasClickAction() and inDialog)
        val saveBounds = compose.awaitStable(save)
        save.assertIsNotEnabled()
        val searchHistory = skipOption("搜索历史")
        selectOption(searchHistory)
        save.assertIsEnabled()
        searchHistory.performClick().assertIsOff()
        save.assertIsNotEnabled()
        searchHistory.performClick().assertIsOn()
        assertEquals(saveBounds, compose.awaitStable(save))
        save.performClick()
        compose.waitUntil(5_000) { BackupSchedule.settings.value.backupIgnored == setOf(BackupSection.SEARCH_HISTORY) }
        assertEquals(emptySet<BackupSection>(), BackupSchedule.settings.value.restoreIgnored)

        entry("恢复时跳过").performClick()
        searchHistory.performScrollTo().assertIsOff()
        selectOption(skipOption("最近播放"))
        save.performClick()
        compose.waitUntil(5_000) { BackupSchedule.settings.value.restoreIgnored == setOf(BackupSection.RECENT_PLAYS) }
        assertEquals(setOf(BackupSection.SEARCH_HISTORY), BackupSchedule.settings.value.backupIgnored)

        entry("备份时跳过", ignoredCount = 1).performClick()
        for (section in BackupSection.entries.filterNot { it == BackupSection.SEARCH_HISTORY }) {
            skipOption(section.label).performScrollTo().assertIsOff().performClick()
        }
        save.assertIsNotEnabled()
        dismissSheet()
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        assertEquals(setOf(BackupSection.SEARCH_HISTORY), BackupSchedule.settings.value.backupIgnored)

        entry("备份时跳过", ignoredCount = 1).performClick()
        save.assertIsNotEnabled()
        searchHistory.performScrollTo().assertIsOn().performClick().assertIsOff()
        save.assertIsEnabled().performClick()
        compose.waitUntil(5_000) { BackupSchedule.settings.value.backupIgnored == emptySet<BackupSection>() }
        assertEquals(setOf(BackupSection.RECENT_PLAYS), BackupSchedule.settings.value.restoreIgnored)
        entry("备份时跳过").assertIsDisplayed()
        entry("恢复时跳过", ignoredCount = 1).assertIsDisplayed()
    }

    @Test
    fun brokenRestoreSelectionDoesNotHideBackupRulesAndCanBeSavedEmpty() = withSettingsFixture { fixture ->
        val prefs = fixture.getSharedPreferences("melora-backup-schedule", Context.MODE_PRIVATE)
        prefs.edit().putString("restoreIgnored", "invalid")
            .putStringSet("backupIgnored", setOf("SEARCH_HISTORY")).commit()
        val dispose = openPage(fixture)
        try {
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("备份时跳过"))
            compose.onNode(hasText("备份时跳过") and hasClickAction()).assert(hasText("已跳过 1 类"))
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("恢复时跳过"))
            compose.onNode(hasText("恢复时跳过") and hasClickAction()).assert(hasText("请重新设置")).performClick()
            compose.onNode(hasText("保存") and hasClickAction() and hasAnyAncestor(isDialog()))
                .performScrollTo().assertIsEnabled().performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            assertEquals(emptySet<String>(), prefs.all["restoreIgnored"])
            assertEquals(setOf("SEARCH_HISTORY"), prefs.all["backupIgnored"])
        } finally {
            dispose()
        }
    }

    @Test
    fun shortBackupIgnoreSheetWithLargeTextCanReachLastOptionCancelAndSave() = withSettingsFixture { fixture ->
        val disposePage = openPage(fixture, fontScale = 2f)
        fun openIgnoreSheet() {
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("备份时跳过"))
            compose.onNode(hasText("备份时跳过") and hasClickAction()).performClick()
            compose.onNode(hasText("备份时跳过") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        }
        fun action(text: String) = compose.onNode(hasText(text) and hasClickAction() and hasAnyAncestor(isDialog()))
        fun awaitClosed() = compose.waitUntil(5_000) {
            compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }

        try {
            openIgnoreSheet()
            withSheetViewport(widthDp = 300, heightDp = 220) {
                compose.onNodeWithText("音源").performScrollTo().assertIsDisplayed().assertIsOff().performClick().assertIsOn()
                action("保存").performScrollTo().assertIsDisplayed().assertIsEnabled()
                action("取消").performScrollTo().assertIsDisplayed().performClick()
                awaitClosed()
            }
            compose.runOnIdle {
                assertEquals(emptySet<BackupSection>(), BackupSchedule.settings.value.backupIgnored)
                assertEquals(emptySet<BackupSection>(), BackupSchedule.settings.value.restoreIgnored)
            }

            openIgnoreSheet()
            withSheetViewport(widthDp = 300, heightDp = 220) {
                compose.onNodeWithText("音源").performScrollTo().assertIsDisplayed().assertIsOff().performClick().assertIsOn()
                action("保存").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
                compose.waitUntil(5_000) { BackupSchedule.settings.value.backupIgnored == setOf(BackupSection.SOURCES) }
                awaitClosed()
            }
            assertEquals(emptySet<BackupSection>(), BackupSchedule.settings.value.restoreIgnored)
        } finally {
            disposePage()
        }
    }

    @Test
    fun backupIgnoreActionsStayVisibleWhileLargeTextOptionsScrollInATallWindow() = withSettingsFixture { fixture ->
        val disposePage = openPage(fixture, fontScale = 2f)
        try {
            compose.onNode(hasScrollAction()).performScrollToNode(hasText("备份时跳过"))
            compose.onNode(hasText("备份时跳过") and hasClickAction()).performClick()
            withSheetViewport(widthDp = 300, heightDp = 500) {
                val save = compose.onNode(hasText("保存") and hasClickAction() and hasAnyAncestor(isDialog()))
                val cancel = compose.onNode(hasText("取消") and hasClickAction() and hasAnyAncestor(isDialog()))
                val saveBounds = compose.awaitStable(save.assertIsDisplayed())
                val cancelBounds = compose.awaitStable(cancel.assertIsDisplayed())
                val last = compose.onNodeWithText("音源")
                last.assertIsNotDisplayed().performScrollTo().assertIsDisplayed().performClick().assertIsOn()
                assertEquals(saveBounds, compose.awaitStable(save.assertIsDisplayed().assertIsEnabled()))
                assertEquals(cancelBounds, compose.awaitStable(cancel.assertIsDisplayed()))
                cancel.performClick()
                compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            }
            assertEquals(emptySet<BackupSection>(), BackupSchedule.settings.value.backupIgnored)
        } finally {
            disposePage()
        }
    }

    @Test
    fun choosingALocalBackupStartsRestoreWithTheSavedSkipRules() = withSettingsFixture { fixture ->
        runBlocking {
            BackupSchedule.setIgnoredSections(fixture, forRestore = true, ignored = setOf(BackupSection.SEARCH_HISTORY))
        }
        val backup = File(fixture.noBackupFilesDir, "melora-backup.json").apply {
            writeText("""{"library":{"searchHistory":["测试"]}}""")
        }
        var pendingPickerRequest: Int? = null
        val picker = object : ActivityResultRegistry(), ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry get() = this
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
            ) {
                pendingPickerRequest = requestCode
            }
        }
        openPage(fixture, picker)
        val page = compose.onNode(hasScrollAction())
        page.performScrollToNode(hasText("恢复"))
        compose.onNodeWithText("恢复").performClick()
        compose.onNodeWithText("本地恢复").performClick()
        compose.waitUntil(5_000) { compose.runOnIdle { pendingPickerRequest != null } }
        compose.runOnIdle {
            val result = Intent().setData(Uri.fromFile(backup))
            check(picker.dispatchResult(checkNotNull(pendingPickerRequest), Activity.RESULT_OK, result))
        }
        val notice = "这份备份中的内容均已跳过，未恢复数据。"
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(notice)).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(isDialog()).assertCountEquals(0)
    }

    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.CINNAMON_BUN)
    fun lanSyncAsksOnlyOnEnableAndDenialLeavesSwitchOff() = withSettingsFixture { fixture ->
        val denied = object : ContextWrapper(fixture) {
            override fun checkSelfPermission(permission: String): Int =
                if (permission == Manifest.permission.ACCESS_LOCAL_NETWORK) PackageManager.PERMISSION_DENIED
                else super.checkSelfPermission(permission)
        }
        WebDavConfigStore.save(fixture, WebDavConfig("https://nas.local/"))
        var launches = 0
        val picker = object : ActivityResultRegistry(), ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry get() = this
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
            ) {
                assertEquals(Manifest.permission.ACCESS_LOCAL_NETWORK, input)
                launches++
                dispatchResult(requestCode, false)
            }
        }
        openPage(denied, picker)
        assertEquals(0, launches)
        val toggle = compose.onNode(hasContentDescription("同步我的记录"))
        toggle.assertIsOff().performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(WEB_DAV_PERMISSION_HINT)).fetchSemanticsNodes().isNotEmpty() }
        toggle.assertIsOff().assertIsEnabled()
        assertEquals(1, launches)
    }

    @Test
    fun waitingForWebDavDoesNotDisableOrMoveTheLocalBackupSwitch() = withSettingsFixture { fixture ->
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            WebDavConfigStore.save(fixture, WebDavConfig("http://127.0.0.1:${server.localPort}/"))
            compose.setContent {
                val activity = LocalContext.current
                val context = remember(activity) {
                    object : ContextWrapper(activity) {
                        override fun getApplicationContext() = fixture
                    }
                }
                CompositionLocalProvider(LocalContext provides context) {
                    MeloraTheme {
                        // 窄屏上同步说明会换行，忙态也应保持同一排版高度。
                        Box(Modifier.width(300.dp)) { SettingsPageContent(SettingsSubPage.Sync, onBack = {}) }
                    }
                }
            }

            val sync = hasContentDescription("同步我的记录")
            val syncSwitch = compose.onNode(sync)
            val keepLatest = compose.onNode(hasContentDescription("仅保留最新本地备份"))
            compose.waitUntil(10_000) { compose.onAllNodes(sync and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            val initialBounds = compose.awaitStable(keepLatest.assertIsEnabled().assertIsOff())
            syncSwitch.assertIsOff().performSemanticsAction(SemanticsActions.OnClick)
            // 先让 Compose 测试时钟派发点击启动的协程，再阻塞等待服务端收到请求。
            compose.awaitStable(compose.onNode(hasContentDescription("正在处理 WebDAV 同步")))
            syncSwitch.assertIsNotEnabled()
            server.accept().use { connection ->
                connection.soTimeout = 5_000
                assertEquals(
                    "PROPFIND /Melora/records/ HTTP/1.1",
                    connection.getInputStream().bufferedReader(Charsets.US_ASCII).readLine(),
                )
                assertEquals(initialBounds, compose.awaitStable(keepLatest.assertIsEnabled()))
                keepLatest.performClick()
                compose.waitUntil(5_000) { BackupSchedule.settings.value.keepLatest }
                assertEquals(initialBounds, compose.awaitStable(keepLatest.assertIsEnabled().assertIsOn()))
                syncSwitch.assertIsNotEnabled()
            }
            compose.waitUntil(5_000) { compose.onAllNodes(sync and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        }
    }

    private fun withSettingsFixture(test: (Context) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = Files.createTempDirectory(target.cacheDir.toPath(), "sync-settings-").toFile()
        val preferenceNames = ConcurrentHashMap.newKeySet<String>()
        val fixture = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir() = storage
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("${storage.name}.$name".also { preferenceNames.add(it) }, mode)
        }
        try {
            test(fixture)
        } finally {
            preferenceNames.forEach { target.deleteSharedPreferences(it) }
            storage.deleteRecursively()
        }
    }

    @Test
    fun serverEditorIsCollapsedUntilOpenedAndDoesNotSaveOnCancel() {
        compose.setContent { MeloraTheme { WebDavConnectionEntry(null, ready = true) { error("意外保存") } } }
        compose.onNodeWithText("服务器地址").assertDoesNotExist()
        compose.onNodeWithText("配置").performClick()
        compose.waitUntil(5_000) { compose.onNodeWithText("WebDAV 配置").isDisplayed() }
        compose.onNodeWithText("测试配置").assertIsNotEnabled()
        compose.onNodeWithText("保存配置").assertIsNotEnabled()
        compose.onNode(hasContentDescription("关闭 WebDAV 配置")).assertDoesNotExist()
        dismissSheet()
        compose.waitUntil { compose.onAllNodes(hasText("WebDAV 配置")).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun serverEditorMasksPasswordAndValidatesTheCurrentDraft() {
        compose.setContent { MeloraTheme { WebDavConnectionEntry(null, ready = true) { error("意外保存") } } }
        val entry = compose.onNodeWithText("配置")
        val hostAutofill = excludeFixtureFromAutofill(entry)
        entry.performClick()
        compose.waitUntil(5_000) { compose.onNodeWithText("WebDAV 配置").isDisplayed() }
        val editorAutofill = excludeFixtureFromAutofill(compose.onNode(isDialog()))

        fun field(label: String) = compose.onNode(hasContentDescription(label) and hasSetTextAction())
        fun checkPasswordDisplay(expected: String) {
            val layouts = mutableListOf<TextLayoutResult>()
            field("密码").performScrollTo().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            assertEquals(expected, layouts.single().layoutInput.text.text)
        }

        try {
            field("服务器地址").performTextReplacement("https://example.invalid/dav/")
            val password = "test-password"
            field("密码").performScrollTo().performTextReplacement(password)
            val masked = "•".repeat(password.length)
            checkPasswordDisplay(masked)
            compose.onNode(hasContentDescription("显示密码")).performClick()
            checkPasswordDisplay(password)
            compose.onNode(hasContentDescription("隐藏密码")).performClick()
            checkPasswordDisplay(masked)

            // 横屏软键盘会把操作栏挤出可视区域，先用表单的“完成”收键盘再点击。
            fun submit(label: String) {
                field("密码").performImeAction()
                val button = compose.onNodeWithText(label).assertIsEnabled()
                compose.awaitStable(button)
                button.performClick()
            }
            submit("测试配置")
            val accountError = compose.onNodeWithText("请输入 WebDAV 账号")
            compose.waitUntil(5_000) { accountError.isDisplayed() }

            field("子文件夹名称").performScrollTo().performTextReplacement("invalid/folder")
            field("账号").performScrollTo().performTextReplacement("test-user")
            accountError.assertDoesNotExist()
            submit("保存配置")
            compose.waitUntil(5_000) {
                compose.onNodeWithText("子文件夹名称须为单个目录名，最多 64 个字符").isDisplayed()
            }
        } finally {
            compose.runOnUiThread {
                editorAutofill?.cancel()
                hostAutofill?.cancel()
            }
        }
        dismissSheet()
        compose.waitUntil(5_000) {
            compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun excludeFixtureFromAutofill(node: SemanticsNodeInteraction): AutofillManager? {
        val view = (node.fetchSemanticsNode().root as ViewRootForTest).view
        return compose.runOnUiThread {
            // 对话框拥有独立窗口，宿主页面的自动填充设置不会作用到它。
            view.rootView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            view.context.getSystemService(AutofillManager::class.java)?.also { it.cancel() }
        }
    }
}
