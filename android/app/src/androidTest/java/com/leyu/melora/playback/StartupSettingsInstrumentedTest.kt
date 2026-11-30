package com.leyu.melora.playback

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.startup.StartupPage
import com.leyu.melora.startup.resolveStartupTab
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.rules.TestRule
import org.junit.Test
import org.junit.runner.RunWith

/** 真实持久化验证只使用测试专属 prefs，不覆盖应用或用户的设置文件。 */
@RunWith(AndroidJUnit4::class)
class StartupSettingsInstrumentedTest {
    @get:Rule val isolatedSettings: TestRule = IsolatedSettingsRule()

    private val initializedField = MeloraSettings.javaClass.getDeclaredField("initialized").apply { isAccessible = true }
    private val context = StartupContext(InstrumentationRegistry.getInstrumentation().targetContext)

    @After
    fun tearDown() {
        context.cleanup()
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
