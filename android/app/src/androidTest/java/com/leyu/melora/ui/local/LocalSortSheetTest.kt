package com.leyu.melora.ui.local

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.local.LocalSortField
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.WithMeloraSheetTheme
import com.leyu.melora.ui.withDialogViewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class LocalSortSheetTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun directionButtonsRemainClickableOutsideTheVisibleCapsule() {
        val ascending = mutableStateOf(true)
        compose.setContent {
            WithMeloraSheetTheme(darkTheme = false) {
                LocalSortSheet(LocalSortField.FileName, ascending.value, {}, { ascending.value = it }, {})
            }
        }
        val up = compose.onNodeWithText("升序")
        val down = compose.onNodeWithText("降序")
        compose.awaitStable(down)
        val minHeight = with(compose.density) { 48.dp.roundToPx() }
        fun SemanticsNodeInteraction.assertDirectionTouchHeight() = apply {
            // 布局两侧取整可多出一个物理像素，最小触控范围仍为 48 dp。
            val height = fetchSemanticsNode().touchBoundsInRoot.height.roundToInt()
            assertTrue("触摸高度为 ${height}px，预期 ${minHeight}–${minHeight + 1}px", height in minHeight..(minHeight + 1))
        }
        down.assertDirectionTouchHeight().performTouchInput { click(Offset(center.x, 2f)) }
        down.assertIsSelected()
        up.assertDirectionTouchHeight().performTouchInput { click(Offset(center.x, height - 2f)) }
        up.assertIsSelected()
    }

    @Test
    fun directionChangesKeepTheShortSheetOpenUntilTheLastFieldIsSelected() {
        val field = mutableStateOf(LocalSortField.FileName)
        val ascending = mutableStateOf(true)
        val open = mutableStateOf(true)
        val directionChanges = mutableListOf<Boolean>()
        val fieldChanges = mutableListOf<LocalSortField>()
        var dismissals = 0
        var fieldAtDismiss: LocalSortField? = null
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                WithMeloraSheetTheme(darkTheme = false) {
                    if (open.value) {
                        LocalSortSheet(
                            field = field.value,
                            ascending = ascending.value,
                            onFieldChange = {
                                fieldChanges += it
                                field.value = it
                            },
                            onDirectionChange = {
                                directionChanges += it
                                ascending.value = it
                            },
                            onDismiss = {
                                fieldAtDismiss = field.value
                                dismissals++
                                open.value = false
                            },
                        )
                    }
                }
            }
        }

        val ascendingOption = compose.onNodeWithText("升序")
        val descendingOption = compose.onNodeWithText("降序")
        compose.awaitStable(ascendingOption)
        compose.onNodeWithText("排序方式").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.withDialogViewport(widthDp = 300, heightDp = 220) {
            ascendingOption.assertIsDisplayed().assertIsSelected()
            descendingOption.assertIsDisplayed().assertIsNotSelected().performClick()
            ascendingOption.assertIsNotSelected()
            descendingOption.assertIsSelected()
            compose.onNode(isDialog()).assertExists()
            compose.runOnIdle {
                assertEquals(listOf(false), directionChanges)
                assertTrue(fieldChanges.isEmpty())
                assertEquals(0, dismissals)
            }

            val firstOption = compose.onNodeWithText(LocalSortField.FileName.label)
            firstOption.performScrollTo()
            compose.awaitStable(firstOption)
            firstOption.assertIsDisplayed().assertIsSelected().assert(hasContentDescription("已选") or hasText("已选"))
            val lastField = LocalSortField.entries.last()
            val lastOption = compose.onNodeWithText(lastField.label)
            lastOption.assertIsNotDisplayed().performScrollTo()
            compose.awaitStable(lastOption)
            lastOption.assertIsDisplayed().assertIsNotSelected().assertHasClickAction().performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            compose.runOnIdle {
                assertEquals(listOf(lastField), fieldChanges)
                assertEquals(listOf(false), directionChanges)
                assertEquals(1, dismissals)
                assertEquals(lastField, fieldAtDismiss)
            }
        }
    }
}
