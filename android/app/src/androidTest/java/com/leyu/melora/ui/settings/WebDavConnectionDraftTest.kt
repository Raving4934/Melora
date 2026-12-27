package com.leyu.melora.ui.settings

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebDavConnectionDraftTest {
    @get:Rule val compose = createComposeRule()

    @Test fun changingSettingsLayoutAndRestoringWindowRetainDraftOnlyUntilDismissal() {
        val split = mutableStateOf(false)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MeloraTheme {
                // 与 SettingsMasterScreen 中单栏与多栏切换时的详情生命周期一致。
                key(split.value) {
                    WebDavConnectionEntry(null, ready = true) { error("编辑和取消均不可保存") }
                }
            }
        }
        val entry = compose.onNodeWithText("配置")
        val server = compose.onNode(hasContentDescription("服务器地址") and hasSetTextAction())
        val value = "https://draft.example.invalid/dav/"
        entry.performClick()
        compose.awaitStable(server)
        server.performTextReplacement(value)
        compose.runOnIdle { split.value = true }
        compose.awaitStable(server)
        server.assertTextContains(value)
        restoration.emulateSavedInstanceStateRestore()
        compose.awaitStable(server)
        server.assertTextContains(value)
        compose.onNode(hasAnyAncestor(isDialog()) and SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))
            .performSemanticsAction(SemanticsActions.Dismiss)
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
        entry.performClick()
        compose.awaitStable(server)
        compose.onNodeWithText("保存配置").assertIsNotEnabled()
    }
}
