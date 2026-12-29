package com.leyu.melora.ui.settings

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.R
import com.leyu.melora.playback.ApkUpdatePhase
import com.leyu.melora.playback.ApkUpdateState
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ThemeMode
import com.leyu.melora.playback.UpdateResult
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraAppearance
import com.leyu.melora.ui.theme.MeloraTheme
import com.leyu.melora.ui.withDialogViewport
import java.time.LocalDate
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ApkUpdatePanelTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val release = UpdateResult(true, "android-v0.3.3", "0.3.2", "本次更新说明",
        "https://example.test/update.apk", "https://example.test/releases", publishedDate = LocalDate.of(2026, 12, 23))
    private val longNotes = "【本地音乐与歌词】\n" + (1..50).joinToString("\n") { "- **更新**第${it}条" }
    private val state = mutableStateOf(ApkUpdateState(ApkUpdatePhase.Available, release))
    private val originalTheme = MeloraSettings.themeMode.value
    private val originalInk = MeloraSettings.eInkMode.value
    private val originalAppearance = MeloraAppearance.mode
    private var downloads = 0
    private var cancellations = 0
    private var installs = 0

    @After fun restore() {
        compose.runOnIdle {
            state.value = ApkUpdateState()
            MeloraSettings.themeMode.value = originalTheme
            MeloraSettings.eInkMode.value = originalInk
            MeloraAppearance.mode = originalAppearance
        }
    }

    private fun show(theme: ThemeMode = ThemeMode.Light, ink: Boolean = false, scale: Float = 1f, locale: Locale? = null) {
        val resources = if (locale == null) context.resources else {
            val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
            context.createConfigurationContext(config).resources
        }
        compose.runOnIdle {
            MeloraSettings.themeMode.value = theme
            MeloraSettings.eInkMode.value = ink
        }
        compose.setContent {
            CompositionLocalProvider(
                LocalResources provides resources,
                LocalDensity provides Density(LocalDensity.current.density, scale),
            ) {
                MeloraTheme {
                    if (state.value.phase != ApkUpdatePhase.Idle) ApkUpdateSheet(
                        state = state.value,
                        onCheck = { state.value = state.value.copy(phase = ApkUpdatePhase.Checking, message = null) },
                        onDownload = {
                            downloads++
                            state.value = state.value.copy(phase = ApkUpdatePhase.Downloading, bytes = 128, message = null)
                        },
                        onCancel = {
                            cancellations++
                            state.value = state.value.copy(phase = ApkUpdatePhase.Available)
                        },
                        onInstall = { installs++ },
                        onDismiss = { state.value = ApkUpdateState() },
                    )
                }
            }
        }
        compose.waitUntil(5_000) {
            MeloraAppearance.isDark == (theme == ThemeMode.Dark && !ink) && MeloraAppearance.isEInk == ink
        }
        compose.awaitStable(compose.onNodeWithContentDescription(resources.getString(R.string.app_update_close)))
    }

    private fun label(resource: Int) = compose.onNodeWithText(context.getString(resource))

    @Test fun dateFollowsTheUiLanguageAndDisappearsWhenUnavailable() {
        show(locale = Locale.SIMPLIFIED_CHINESE)
        compose.onNodeWithText("2026年12月23日发布", substring = true).assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(release = release.copy(publishedDate = null)) }
        compose.onNodeWithText("当前 v0.3.2").assertIsDisplayed()
        compose.onNodeWithText("发现新版本 v0.3.3").assertIsDisplayed()
    }

    @Test fun progressCancelAndRetryKeepReleaseNotesAndPrimaryButtonBounds() {
        show()
        val initial = compose.awaitStable("update-action")
        label(R.string.app_update_download).performClick()
        val pending = compose.awaitStable("update-action")
        assertEquals(initial.top, pending.top, 1f)
        assertEquals(initial.height, pending.height, 1f)
        compose.onNodeWithText("本次更新说明").assertIsDisplayed()
        label(R.string.app_update_close_cancels).assertIsDisplayed()
        label(R.string.app_update_cancel).performClick()
        compose.runOnIdle { assertEquals(1, cancellations) }
        label(R.string.app_update_download).performClick()
        compose.runOnIdle {
            assertEquals(2, downloads)
            state.value = state.value.copy(phase = ApkUpdatePhase.Failed, message = "连接中断，请重试")
        }
        val retry = compose.awaitStable("update-action")
        assertEquals(initial.top, retry.top, 1f)
        assertEquals(initial.height, retry.height, 1f)
        compose.onNodeWithText("连接中断，请重试").assertIsDisplayed()
        compose.onNodeWithText("本次更新说明").assertIsDisplayed()
        label(R.string.app_update_redownload).performClick()
        compose.runOnIdle { assertEquals(3, downloads) }
    }

    @Test fun latestExpandsInPlaceAndKeepsReadingPositionWhenCheckingAgain() {
        val latest = ApkUpdateState(ApkUpdatePhase.Latest, release.copy(
            hasUpdate = false, currentVersion = "0.3.3", releaseNotes = longNotes))
        state.value = latest
        show(ThemeMode.Dark)
        label(R.string.app_update_latest).assertIsDisplayed()
        compose.onNodeWithText("2026", substring = true).assertIsDisplayed()
        compose.onNodeWithText("本地音乐与歌词").assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.bottom_sheet_drag_handle))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
        label(R.string.app_update_notes).performClick()
        compose.awaitStable("update-notes")
        compose.onNodeWithText("本地音乐与歌词").assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithTag("update-notes").performScrollToIndex(22)
        val item = compose.onNodeWithText("更新第22条").assertIsDisplayed()
        label(R.string.app_update_check).performClick()
        label(R.string.app_update_check).assertIsNotEnabled()
        item.assertIsDisplayed()
        compose.runOnIdle { state.value = latest }
        item.assertIsDisplayed()
        label(R.string.app_update_collapse).performClick()
        item.assertDoesNotExist()
        compose.onNodeWithContentDescription(context.getString(R.string.app_update_close)).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun downloadAndAuthorizationPreserveReadingPositionAndAllowInstallation() {
        state.value = state.value.copy(release = release.copy(releaseNotes = longNotes))
        show()
        compose.onNodeWithTag("update-notes").performScrollToIndex(24)
        val item = compose.onNodeWithText("更新第24条").assertIsDisplayed()
        label(R.string.app_update_download).performClick()
        compose.runOnIdle { state.value = state.value.copy(bytes = 256, totalBytes = 512) }
        compose.onNodeWithText("256 B / 512 B", substring = true).assertIsDisplayed()
        item.assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(phase = ApkUpdatePhase.Verifying, totalBytes = null) }
        label(R.string.app_update_verifying).assertIsDisplayed()
        label(R.string.app_update_cancel).assertHasClickAction()
        compose.runOnIdle { state.value = state.value.copy(phase = ApkUpdatePhase.AwaitingPermission) }
        label(R.string.app_update_wait_permission).assertIsNotEnabled()
        item.assertIsDisplayed()
        compose.runOnIdle { state.value = state.value.copy(phase = ApkUpdatePhase.Ready) }
        item.assertIsDisplayed()
        label(R.string.app_update_install).performClick()
        compose.runOnIdle { assertEquals(1, installs) }
    }

    @Test fun shortInkDialogWithLargeTextScrollsFromTitleToDownload() {
        state.value = state.value.copy(release = release.copy(releaseNotes = longNotes))
        show(ink = true, scale = 1.8f)
        compose.withDialogViewport(300, 220) {
            val list = compose.onNodeWithTag("update-notes")
            list.performScrollToNode(hasText("更新第50条"))
            compose.onNodeWithText("更新第50条").assertIsDisplayed()
            list.performScrollToNode(hasText(context.getString(R.string.app_update_download)))
            label(R.string.app_update_download).assertIsDisplayed().performClick()
            list.performScrollToNode(hasText(context.getString(R.string.app_update_cancel)))
            label(R.string.app_update_cancel).assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(1, cancellations) }
        }
    }

    @Test fun localBuildDoesNotShowAnOlderReleasesDateOrNotesAndCheckCanRetry() {
        state.value = ApkUpdateState(ApkUpdatePhase.Latest, release.copy(hasUpdate = false, currentVersion = "0.4.0"),
            message = "已安装更高版本")
        show()
        label(R.string.app_update_notes).assertDoesNotExist()
        compose.onNodeWithText("2026", substring = true).assertDoesNotExist()
        label(R.string.app_update_releases).assertHasClickAction()
        compose.runOnIdle { state.value = ApkUpdateState(ApkUpdatePhase.Failed, message = "HTTP 503") }
        compose.onNodeWithText("HTTP 503").assertIsDisplayed()
        label(R.string.app_update_retry).performClick()
        label(R.string.app_update_checking).assertIsDisplayed()
        compose.runOnIdle { state.value = ApkUpdateState(ApkUpdatePhase.Available, release.copy(releaseNotes = "")) }
        label(R.string.app_update_no_notes).assertIsDisplayed()
        label(R.string.app_update_download).assertHasClickAction()
    }
}
