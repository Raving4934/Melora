package com.leyu.melora.playback

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.sqlite.SQLiteConstraintException
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.startup.StartupPage
import com.leyu.melora.startup.resolveStartupTab
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.TestRule
import org.junit.Test
import org.junit.runner.RunWith

/** 真实持久化验证只使用测试专属 prefs，不覆盖应用或用户的设置文件。 */
@RunWith(AndroidJUnit4::class)
class StartupSettingsInstrumentedTest {
    @get:Rule val isolatedSettings: TestRule = IsolatedSettingsRule()

    private val initializedField = MeloraSettings.javaClass.getDeclaredField("initialized").apply { isAccessible = true }
    // 只在日志 IO 完成后模拟新进程的开关初态；这些测试不实际终止应用进程。
    private val diagnosticEnabledField = StartupLogger.javaClass.getDeclaredField("enabled").apply { isAccessible = true }
    private val context = StartupContext(InstrumentationRegistry.getInstrumentation().targetContext)

    @After
    fun tearDown() {
        context.cleanup()
    }

    @Test
    fun previousAudioEffectIsMigratedOnceAndCannotReplaceNewerTuningOnReinstall() {
        val prefs = context.settingsPrefs
        assertTrue(prefs.edit().putString("playback.audioEffect", "pop").commit())
        MeloraSettings.init(context)
        assertEquals("pop", MeloraSettings.soundTuning.value.tone)
        assertFalse(prefs.contains("playback.audioEffect"))
        assertEquals("pop", JSONObject(prefs.getString(MeloraSettings.KEY_SOUND_TUNING, null)!!).getString("tone"))

        val manual = SoundTuning(tone = "rock").withGain(3, 1.5f)
        assertTrue(prefs.edit().putString(MeloraSettings.KEY_SOUND_TUNING, manual.encode().toString())
            .putString("playback.audioEffect", "bass").commit())
        initializedField.setBoolean(MeloraSettings, false)
        MeloraSettings.init(context)
        assertEquals(manual, MeloraSettings.soundTuning.value)
        assertFalse(prefs.contains("playback.audioEffect"))
    }

    @Test
    fun legacyPreferencesWithoutTheSwitchDefaultToEnabledAndKeepTheLastTab() {
        assertTrue(context.settingsPrefs.edit().putInt(MeloraSettings.KEY_LAST_TAB, 4).commit())
        MeloraSettings.init(context)

        assertTrue(MeloraSettings.restoreLastPage.value)
        assertEquals(4, MeloraSettings.lastTab.value)
        assertEquals(4, initialTab(hasSavedState = false))
    }

    @Test
    fun legacyPlaylistUpdateStringMigratesWithoutResettingOtherSettings() {
        val legacy = context.getSharedPreferences(PlaylistAutoUpdate.PREFS, Context.MODE_PRIVATE)
        assertTrue(legacy.edit().putString(PlaylistAutoUpdate.LEGACY_ENABLED, "true").commit())
        assertTrue(context.settingsPrefs.edit().putInt(MeloraSettings.KEY_LAST_TAB, 6).commit())

        MeloraSettings.init(context)

        assertTrue(MeloraSettings.playlistAutoUpdate.value)
        assertTrue(context.settingsPrefs.getBoolean(MeloraSettings.KEY_PLAYLIST_AUTO_UPDATE, false))
        assertFalse(legacy.contains(PlaylistAutoUpdate.LEGACY_ENABLED))
        assertEquals(6, MeloraSettings.lastTab.value)
    }

    @Test
    fun malformedSettingsFallBackIndividuallyOnStartupAndReload() {
        val legacy = context.getSharedPreferences(PlaylistAutoUpdate.PREFS, Context.MODE_PRIVATE)
        assertTrue(legacy.edit().putInt(PlaylistAutoUpdate.LEGACY_ENABLED, 7).commit())
        assertTrue(context.settingsPrefs.edit()
            .putString(MeloraSettings.KEY_LAST_TAB, "bad")
            .putBoolean(MeloraSettings.KEY_RESTORE_LAST_PAGE, false)
            .putInt(THEME_MODE_PREFERENCE, 7)
            .putString("basic.followSystemTheme", "bad")
            .putInt(MeloraSettings.KEY_COMPONENT_BLUR_MODE, 7)
            .putString("basic.blurTopBar", "bad")
            .putFloat(MeloraSettings.KEY_LYRICS_ALPHA, Float.NaN)
            .commit())

        MeloraSettings.init(context)
        MeloraSettings.reloadAfterRestore()

        assertFalse(MeloraSettings.playlistAutoUpdate.value)
        assertEquals(false, context.settingsPrefs.all[MeloraSettings.KEY_PLAYLIST_AUTO_UPDATE])
        assertEquals(5, MeloraSettings.lastTab.value)
        assertFalse(MeloraSettings.restoreLastPage.value)
        assertEquals(ThemeMode.Auto, MeloraSettings.themeMode.value)
        assertEquals(ComponentBlurMode.Off, MeloraSettings.componentBlurMode.value)
        assertEquals(90f, MeloraSettings.lyricAlpha.value, 0f)
    }

    @Test
    fun booleanUpdatesAndNavigationSurviveSettingsReinitialization() {
        MeloraSettings.init(context)
        for (enabled in listOf(false, true)) {
            MeloraSettings.updateRestoreLastPage(enabled)
            MeloraSettings.updateLastTab(2)
            assertEquals(enabled, context.settingsPrefs.all[MeloraSettings.KEY_RESTORE_LAST_PAGE])
            assertEquals(2, context.settingsPrefs.getInt(MeloraSettings.KEY_LAST_TAB, -1))
            MeloraSettings.restoreLastPage.value = !enabled
            MeloraSettings.lastTab.value = 5
            initializedField.setBoolean(null, false)
            MeloraSettings.init(context)

            assertEquals(enabled, MeloraSettings.restoreLastPage.value)
            assertEquals(2, MeloraSettings.lastTab.value)
            assertEquals(if (enabled) 2 else 5, initialTab(hasSavedState = false))
            assertEquals(2, initialTab(hasSavedState = true))
        }
    }

    @Test
    fun backupImportPersistsBothBooleanValuesAndTheLastTabTogether() {
        MeloraSettings.init(context)
        for (enabled in listOf(false, true)) {
            MeloraSettings.updateRestoreLastPage(enabled)
            MeloraSettings.updateLastTab(7)
            val backup = JSONObject(BackupSettings.collect().toString())
            MeloraSettings.updateRestoreLastPage(!enabled)
            MeloraSettings.updateLastTab(5)
            val prepared = BackupSettings.prepare(backup, emptySet(), emptySet()).first
            BackupSettings.apply(prepared)

            assertEquals(enabled, context.settingsPrefs.all[MeloraSettings.KEY_RESTORE_LAST_PAGE])
            assertEquals(7, context.settingsPrefs.getInt(MeloraSettings.KEY_LAST_TAB, -1))
            MeloraSettings.restoreLastPage.value = !enabled
            MeloraSettings.lastTab.value = 5
            MeloraSettings.reloadAfterRestore()
            assertEquals(enabled, MeloraSettings.restoreLastPage.value)
            assertEquals(7, MeloraSettings.lastTab.value)
        }
    }

    @Test
    fun bottomNavigationSurvivesReloadAndBackupImport() {
        MeloraSettings.init(context)
        assertFalse(MeloraSettings.useBottomNavigation.value)
        for (enabled in listOf(true, false)) {
            MeloraSettings.updateUseBottomNavigation(enabled)
            assertEquals(enabled, context.settingsPrefs.all[MeloraSettings.KEY_BOTTOM_NAVIGATION])
            MeloraSettings.useBottomNavigation.value = !enabled
            MeloraSettings.reloadAfterRestore()
            assertEquals(enabled, MeloraSettings.useBottomNavigation.value)

            val exported = BackupSettings.collect().get("useBottomNavigation")
            assertEquals(enabled, exported)
            val backup = JSONObject().put("useBottomNavigation", exported)
            MeloraSettings.updateUseBottomNavigation(!enabled)
            BackupSettings.apply(BackupSettings.prepare(backup, emptySet(), emptySet()).first)
            MeloraSettings.reloadAfterRestore()
            assertEquals(enabled, MeloraSettings.useBottomNavigation.value)

            val legacy = JSONObject().put("lastTab", 3)
            BackupSettings.apply(BackupSettings.prepare(legacy, emptySet(), emptySet()).first)
            MeloraSettings.reloadAfterRestore()
            assertEquals(enabled, MeloraSettings.useBottomNavigation.value)
        }
    }

    @Test
    fun importingAnOldBackupDoesNotResetOrRemoveTheSwitch() {
        MeloraSettings.init(context)
        for (enabled in listOf(false, true)) {
            MeloraSettings.updateRestoreLastPage(enabled)
            val prepared = BackupSettings.prepare(
                JSONObject().put("lastTab", 3), emptySet(), emptySet(),
            ).first
            assertFalse(prepared.has("restoreLastPage"))
            BackupSettings.apply(prepared)
            MeloraSettings.reloadAfterRestore()

            assertEquals(enabled, context.settingsPrefs.all[MeloraSettings.KEY_RESTORE_LAST_PAGE])
            assertEquals(enabled, MeloraSettings.restoreLastPage.value)
            assertEquals(3, MeloraSettings.lastTab.value)
        }
    }

    @Test
    fun audioCacheCapacityDefaultsToOneGigabyteAndPersistsManualValues() {
        MeloraSettings.init(context)
        assertEquals(1024, MeloraSettings.maxCacheMb.value)
        for (mb in listOf(256, 8704, 0)) {
            MeloraSettings.updateMaxCacheMb(mb)
            assertEquals(mb, context.settingsPrefs.getInt(MeloraSettings.KEY_MAX_CACHE_MB, -1))
            MeloraSettings.maxCacheMb.value = 1024
            initializedField.setBoolean(null, false)
            MeloraSettings.init(context)
            assertEquals(mb, MeloraSettings.maxCacheMb.value)
        }
    }

    @Test
    fun startupPageSurvivesReloadAndLeavesLastTabForRecreation() {
        MeloraSettings.init(context)
        assertEquals(StartupPage.LocalSongs, MeloraSettings.startupPage.value)
        MeloraSettings.updateLastTab(7)
        MeloraSettings.updateRestoreLastPage(false)
        MeloraSettings.updateStartupPage(StartupPage.Discover)
        assertEquals(2, context.settingsPrefs.getInt(MeloraSettings.KEY_STARTUP_TAB, -1))
        MeloraSettings.startupPage.value = StartupPage.LocalSongs
        initializedField.setBoolean(null, false)
        MeloraSettings.init(context)
        assertEquals(StartupPage.Discover, MeloraSettings.startupPage.value)
        assertEquals(2, initialTab(hasSavedState = false))
        assertEquals(7, initialTab(hasSavedState = true))
    }

    @Test
    fun automaticAppUpdatesAreOptInAndThrottled() = runBlocking {
        MeloraSettings.init(context)
        var now = 1_800_000_000_000L
        var queries = 0
        val available = UpdateResult(true, "android-v99.0", "0.2.3", "", "", "")
        val checkRelease: suspend () -> UpdateResult = {
            queries++
            if (queries == 1) available else available.copy(hasUpdate = false, checkFailed = true)
        }
        suspend fun check() = UpdateChecker.checkAutomatically(context, { now }, checkRelease)

        assertFalse(MeloraSettings.autoCheckAppUpdates.value)
        assertNull(check())
        assertEquals(0, queries)
        MeloraSettings.updateAutoCheckAppUpdates(true)
        assertTrue(context.settingsPrefs.getBoolean(MeloraSettings.KEY_AUTO_CHECK_APP_UPDATES, false))
        MeloraSettings.reloadAfterRestore()
        assertEquals(available, check())

        now += TimeUnit.DAYS.toMillis(1) - 1
        assertNull(check())
        assertEquals(1, queries)
        now++
        assertNull(check())
        assertEquals(2, queries)
        assertNull(check())
        assertEquals(2, queries)

        MeloraSettings.updateAutoCheckAppUpdates(false)
        now += TimeUnit.DAYS.toMillis(1)
        assertNull(check())
        assertEquals(2, queries)
        assertFalse(context.settingsPrefs.getBoolean(MeloraSettings.KEY_AUTO_CHECK_APP_UPDATES, true))
    }

    private fun initialTab(hasSavedState: Boolean): Int = resolveStartupTab(
        explicitTab = null,
        lastTab = MeloraSettings.lastTab.value,
        restoreLastPage = MeloraSettings.restoreLastPage.value,
        hasSavedInstanceState = hasSavedState,
        startupPage = MeloraSettings.startupPage.value,
    )

    @Test
    fun diagnosticLogStaysOffByDefaultAndWritesNothing() = withDiagnosticLogOff {
        StartupLogger.init(context)
        StartupLogger.firstFrame(context, committed = true)
        StartupLogger.recordCrash(context, "不应落盘")
        assertFalse(MeloraSettings.diagnosticLog.value)
        assertEquals(0, countDiagnosticFiles(StartupLogger.STARTUP_FILE))
        assertEquals(0, countDiagnosticFiles(StartupLogger.CRASH_FILE))
    }

    @Test
    fun turningOnWritesToPublicDirectoryAndOffRemovesIt() = withDiagnosticLogOff {
        MeloraSettings.updateDiagnosticLog(context, true)
        StartupLogger.step(context, "用户操作")
        assertTrue(MeloraSettings.diagnosticLog.value)
        awaitDiagnosticFlushes()
        assertTrue(checkNotNull(readDiagnosticLog(StartupLogger.STARTUP_FILE)).contains("用户操作"))
        assertTrue(context.settingsPrefs.getBoolean(MeloraSettings.KEY_DIAGNOSTIC_LOG, false))

        MeloraSettings.updateDiagnosticLog(context, false)
        StartupLogger.step(context, "不应落盘")
        assertFalse(MeloraSettings.diagnosticLog.value)
        awaitDiagnosticLogsRemoved()
    }

    @Test
    fun crashLogOnlyContainsCrashesWhileEnabledAndKeepsTheLatestWithinTheLimit() = withDiagnosticLogOff {
        StartupLogger.recordCrash(context, "先前的私有崩溃")
        assertEquals(0, countDiagnosticFiles(StartupLogger.CRASH_FILE))

        MeloraSettings.updateDiagnosticLog(context, true)
        StartupLogger.recordCrash(context, "旧".repeat(180_000))
        StartupLogger.recordCrash(context, "最近的崩溃堆栈\n")
        val log = checkNotNull(readDiagnosticLog(StartupLogger.CRASH_FILE))
        assertTrue(log.endsWith("最近的崩溃堆栈\n"))
        assertTrue(log.toByteArray(Charsets.UTF_8).size <= 512 * 1024)
        assertFalse(log.contains('\uFFFD'))
        assertFalse(log.contains("先前的私有崩溃"))
        assertEquals(1, countDiagnosticFiles(StartupLogger.CRASH_FILE))
    }

    @Test
    fun diagnosticSnapshotOmitsPrivateValues() = withDiagnosticLogOff {
        val privateValue = "private-value-from-test"
        assertTrue(context.settingsPrefs.edit().putString(privateValue, privateValue).commit())
        MeloraSettings.updateDiagnosticLog(context, true)
        StartupLogger.snapshotData(context)
        awaitDiagnosticFlushes()
        val log = checkNotNull(readDiagnosticLog(StartupLogger.STARTUP_FILE))
        assertTrue(log.contains("---- 数据概况 ----"))
        assertTrue(log.contains("animator_duration_scale"))
        assertTrue(log.contains("[melora-settings]"))
        assertFalse(log.contains(privateValue))
    }

    @Test
    fun diagnosticLogSwitchIsNotPartOfBackup() = withDiagnosticLogOff {
        MeloraSettings.updateDiagnosticLog(context, true)
        awaitDiagnosticFlushes()
        assertTrue(checkNotNull(readDiagnosticLog(StartupLogger.STARTUP_FILE)).contains("诊断日志"))
        assertFalse(BackupSettings.collect().has("diagnosticLog"))
    }

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    @Test
    fun diagnosticLogWritesAndAppendsWhenMediaStoreRejectsPublicationRenames() =
        verifyDiagnosticAppend()

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    @Test
    fun newlyCreatedLogSurvivesMediaScannerRemovingItsRowWhileOpen() =
        verifyDiagnosticAppend(DiagnosticOpenRace.REMOVE_AFTER_OPEN)

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    @Test
    fun newlyCreatedLogSurvivesMediaScannerRemovingItsRowBeforeOpen() =
        verifyDiagnosticAppend(DiagnosticOpenRace.REMOVE_BEFORE_OPEN)

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    @Test
    fun existingDiagnosticLogKeepsHistoryAfterTransientOpenFailure() =
        verifyDiagnosticAppend(DiagnosticOpenRace.FAIL_EXISTING_OPEN)

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    @Test
    fun diagnosticLogSurvivesAStaleMediaStorePathAndReusesItsNumberedFile() =
        verifyDiagnosticAppend(DiagnosticOpenRace.INSERT_CONFLICT)

    private enum class DiagnosticOpenRace { REMOVE_BEFORE_OPEN, REMOVE_AFTER_OPEN, FAIL_EXISTING_OPEN, INSERT_CONFLICT }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun verifyDiagnosticAppend(race: DiagnosticOpenRace? = null) = withDiagnosticLogOff {
        var pendingRace = race?.takeUnless { it == DiagnosticOpenRace.FAIL_EXISTING_OPEN }
        val downloads = context.contentResolver
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "text/plain"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor? =
                downloads.query(uri, projection, selection, selectionArgs, sortOrder)
            override fun insert(uri: Uri, values: ContentValues?): Uri? {
                if (race == DiagnosticOpenRace.INSERT_CONFLICT &&
                    values?.getAsString(MediaStore.MediaColumns.DISPLAY_NAME) == StartupLogger.STARTUP_FILE
                ) {
                    pendingRace = null
                    throw SQLiteConstraintException("UNIQUE constraint failed: files._data")
                }
                return downloads.insert(uri, values)
            }
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) =
                downloads.delete(uri, selection, selectionArgs)
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
                val interruption = pendingRace
                pendingRace = null
                if (interruption == DiagnosticOpenRace.REMOVE_BEFORE_OPEN) {
                    downloads.delete(uri, null, null)
                    throw FileNotFoundException("模拟打开之前媒体扫描移除下载记录")
                }
                if (interruption == DiagnosticOpenRace.FAIL_EXISTING_OPEN) {
                    throw FileNotFoundException("模拟已存在日志暂时无法打开")
                }
                return checkNotNull(downloads.openFileDescriptor(uri, mode)).also {
                    // 行被撤销后，有些设备仍可写入，有些会在 fstat 时返回 ENOENT。
                    if (interruption == DiagnosticOpenRace.REMOVE_AFTER_OPEN) downloads.delete(uri, null, null)
                }
            }
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
                if (values?.getAsInteger(MediaStore.MediaColumns.IS_PENDING) == 0) {
                    throw SQLiteConstraintException("UNIQUE constraint failed: files._data")
                }
                return downloads.update(uri, values, selection, selectionArgs)
            }
        }
        provider.attachInfo(context, ProviderInfo().apply { authority = MediaStore.AUTHORITY })
        val resolver = ContentResolver.wrap(provider)
        val diagnostics = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getContentResolver(): ContentResolver = resolver
        }

        MeloraSettings.updateDiagnosticLog(diagnostics, true)
        awaitDiagnosticFlushes()
        assertNull(pendingRace)
        val initial = checkNotNull(readDiagnosticLog(StartupLogger.STARTUP_FILE))
        assertEquals(1, initial.lineSequence().count { it == "================ 诊断日志 ================" })
        pendingRace = race?.takeIf { it == DiagnosticOpenRace.FAIL_EXISTING_OPEN }
        StartupLogger.step(diagnostics, "下一条启动记录")
        awaitDiagnosticFlushes()
        assertNull(pendingRace)
        val log = checkNotNull(readDiagnosticLog(StartupLogger.STARTUP_FILE))
        assertTrue(log.startsWith(initial))
        assertEquals(1, log.lineSequence().count { it == "→ 下一条启动记录" })
        assertEquals(1, countDiagnosticFiles(StartupLogger.STARTUP_FILE))
    }

    @Test
    fun initialDisabledStateRemovesLogsLeftBeforePreviousCleanup() = withDiagnosticLogOff {
        MeloraSettings.updateDiagnosticLog(context, true)
        StartupLogger.step(context, "上次启动残留")
        StartupLogger.recordCrash(context, "上次崩溃残留")
        awaitDiagnosticFlushes()
        assertEquals(1, countDiagnosticFiles(StartupLogger.STARTUP_FILE))
        assertEquals(1, countDiagnosticFiles(StartupLogger.CRASH_FILE))

        // 构造“关闭已落盘，但清理尚未执行”的状态，不调用会触发清理的设置更新入口。
        assertTrue(context.settingsPrefs.edit().putBoolean(MeloraSettings.KEY_DIAGNOSTIC_LOG, false).commit())
        MeloraSettings.reloadAfterRestore()
        diagnosticEnabledField.set(StartupLogger, null)

        StartupLogger.init(context)
        StartupLogger.step(context, "关闭期间不应新增启动日志")
        StartupLogger.recordCrash(context, "关闭期间不应新增崩溃日志")
        awaitDiagnosticFlushes()
        assertFalse(MeloraSettings.diagnosticLog.value)
        assertFalse(context.settingsPrefs.getBoolean(MeloraSettings.KEY_DIAGNOSTIC_LOG, true))
        assertEquals(0, countDiagnosticFiles(StartupLogger.STARTUP_FILE))
        assertEquals(0, countDiagnosticFiles(StartupLogger.CRASH_FILE))

        StartupLogger.init(context)
        StartupLogger.step(context, "重复初始化后仍不应落盘")
        StartupLogger.recordCrash(context, "重复初始化后仍不应新增崩溃日志")
        awaitDiagnosticFlushes()
        assertEquals(0, countDiagnosticFiles(StartupLogger.STARTUP_FILE))
        assertEquals(0, countDiagnosticFiles(StartupLogger.CRASH_FILE))
    }

    @Test
    fun initialEnabledStateKeepsExistingLogsAndInitializesOnce() = withDiagnosticLogOff {
        MeloraSettings.updateDiagnosticLog(context, true)
        StartupLogger.step(context, "应保留的历史启动记录")
        StartupLogger.recordCrash(context, "应保留的历史崩溃记录")
        awaitDiagnosticFlushes()
        val previousStartup = checkNotNull(readDiagnosticLog(StartupLogger.STARTUP_FILE))
        val previousCrash = checkNotNull(readDiagnosticLog(StartupLogger.CRASH_FILE))
        assertTrue(context.settingsPrefs.edit().putBoolean(MeloraSettings.KEY_DIAGNOSTIC_LOG, true).commit())
        diagnosticEnabledField.set(StartupLogger, null)

        StartupLogger.init(context)
        StartupLogger.init(context)
        StartupLogger.step(context, "本次启动记录")
        awaitDiagnosticFlushes()

        val startup = checkNotNull(readDiagnosticLog(StartupLogger.STARTUP_FILE))
        assertTrue(startup.startsWith(previousStartup))
        assertTrue(startup.contains("本次启动记录"))
        assertEquals(1, startup.removePrefix(previousStartup).lineSequence()
            .count { it == "================ 诊断日志 ================" })
        assertEquals(previousCrash, readDiagnosticLog(StartupLogger.CRASH_FILE))
        assertTrue(MeloraSettings.diagnosticLog.value)
    }

    @Test
    fun reopeningWhileInitialCleanupIsQueuedKeepsOnlyTheNewSession() = withDiagnosticLogOff {
        MeloraSettings.updateDiagnosticLog(context, true)
        StartupLogger.step(context, "应清除的旧启动记录")
        StartupLogger.recordCrash(context, "应清除的旧崩溃记录")
        awaitDiagnosticFlushes()
        assertTrue(context.settingsPrefs.edit().putBoolean(MeloraSettings.KEY_DIAGNOSTIC_LOG, false).commit())
        MeloraSettings.reloadAfterRestore()
        diagnosticEnabledField.set(StartupLogger, null)
        val storageLock = checkNotNull(StartupLogger.javaClass.getDeclaredField("storageLock").apply { isAccessible = true }
            .get(StartupLogger))

        // 阻止后台任务提前取得存储锁，确定性覆盖清理排队时立即重新开启的顺序。
        synchronized(storageLock) {
            StartupLogger.init(context)
            MeloraSettings.updateDiagnosticLog(context, true)
            StartupLogger.step(context, "重新开启后的新启动记录")
        }
        StartupLogger.recordCrash(context, "重新开启后的新崩溃记录")
        awaitDiagnosticFlushes()

        val startup = checkNotNull(readDiagnosticLog(StartupLogger.STARTUP_FILE))
        val crash = checkNotNull(readDiagnosticLog(StartupLogger.CRASH_FILE))
        assertTrue(startup.contains("重新开启后的新启动记录"))
        assertFalse(startup.contains("应清除的旧启动记录"))
        assertTrue(crash.contains("重新开启后的新崩溃记录"))
        assertFalse(crash.contains("应清除的旧崩溃记录"))
        assertEquals(1, countDiagnosticFiles(StartupLogger.STARTUP_FILE))
        assertEquals(1, countDiagnosticFiles(StartupLogger.CRASH_FILE))
        assertTrue(MeloraSettings.diagnosticLog.value)
        assertTrue(context.settingsPrefs.getBoolean(MeloraSettings.KEY_DIAGNOSTIC_LOG, false))
    }

    private fun withDiagnosticLogOff(block: () -> Unit) {
        // 这组用例覆盖不申请旧版存储权限的 MediaStore 路径。
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        MeloraSettings.init(context)
        MeloraSettings.updateDiagnosticLog(context, false)
        awaitDiagnosticFlushes()
        awaitDiagnosticLogsRemoved()
        try {
            block()
        } finally {
            MeloraSettings.updateDiagnosticLog(context, false)
            awaitDiagnosticFlushes()
            awaitDiagnosticLogsRemoved()
        }
    }

    private fun awaitDiagnosticFlushes() = runBlocking {
        val scope = StartupLogger.javaClass.getDeclaredField("scope").apply { isAccessible = true }
            .get(StartupLogger) as CoroutineScope
        withTimeout(5_000) { scope.coroutineContext.job.children.toList().joinAll() }
    }

    // 清理只检查记录是否消失，不能在后台删除期间再打开刚查询到的旧 URI。
    private fun awaitDiagnosticLogsRemoved() = awaitDiagnosticState {
        countDiagnosticFiles(StartupLogger.STARTUP_FILE) == 0 &&
            countDiagnosticFiles(StartupLogger.CRASH_FILE) == 0
    }

    private fun awaitDiagnosticState(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "诊断日志未在预期时间内更新" }
            SystemClock.sleep(25)
        }
    }

    private fun countDiagnosticFiles(name: String): Int = downloads(name).use { it.count }

    private fun readDiagnosticLog(name: String): String? {
        val id = downloads(name).use { if (it.moveToFirst()) it.getLong(0) else null } ?: return null
        val uri = ContentUris.withAppendedId(downloadCollection(), id)
        return context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
    }

    @android.annotation.SuppressLint("NewApi") // withDiagnosticLogOff runs these tests only on Android 10+.
    private fun downloadCollection() = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    private fun downloads(name: String) = checkNotNull(context.contentResolver.query(
        downloadCollection(),
        arrayOf(MediaStore.MediaColumns._ID),
        "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? " +
            "AND (${MediaStore.MediaColumns.DISPLAY_NAME} = ? OR ${MediaStore.MediaColumns.DISPLAY_NAME} GLOB ?)",
        arrayOf("${StartupLogger.DOWNLOAD_FOLDER}/", context.packageName, name, "${name.substringBeforeLast('.')} ([0-9]*).txt"),
        "${MediaStore.MediaColumns._ID} ASC",
    ))

    private class StartupContext(base: Context) : ContextWrapper(base) {
        private val prefix = "isolated-startup-settings-tests.${UUID.randomUUID()}."
        private val openedPrefs = mutableMapOf<String, SharedPreferences>()
        val settingsPrefs: SharedPreferences
            get() = getSharedPreferences(MeloraSettings.PREFS, Context.MODE_PRIVATE)

        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            openedPrefs.getOrPut(prefix + name) { super.getSharedPreferences(prefix + name, mode) }

        fun cleanup() {
            // 同步此前 apply 写入后只删除这个测试实例的设置文件。
            openedPrefs.forEach { (name, prefs) ->
                check(prefs.edit().commit())
                super.deleteSharedPreferences(name)
            }
        }
    }
}
