package com.leyu.melora.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraAppearance
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class HorizontalEdgeFadeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun translucentSheetRevealsItsBackdropOnlyAtTheClippedEnd() {
        compose.setContent {
            val state = rememberLazyListState()
            LazyRow(
                modifier = Modifier.size(100.dp, 40.dp).testTag("sheet")
                    .background(Color.Red).horizontalEdgeFade(state, 16.dp, Color.Unspecified),
                state = state,
            ) {
                item { Box(Modifier.size(200.dp, 40.dp).background(Color.Blue)) }
            }
        }
        val row = compose.onNodeWithTag("sheet")
        compose.awaitStable(row)
        val pixels = row.captureToImage().toPixelMap()
        val right = pixels[pixels.width - 1, pixels.height / 2]
        assertEquals(Color.Blue, pixels[0, pixels.height / 2])
        assertEquals(1f, right.red, 0.1f)
        assertEquals(0f, right.green, 0.1f)
        assertEquals(0f, right.blue, 0.1f)
    }

    @Test fun onlyClippedEdgesFadeAndResizingRemovesBothFades() {
        val wide = mutableStateOf(false)
        val card = if (MeloraAppearance.canvas.red > 0.5f) Color.Black else Color.White
        compose.setContent {
            val state = rememberLazyListState()
            LazyRow(
                modifier = Modifier.size(if (wide.value) 200.dp else 100.dp, 40.dp)
                    .testTag("lazy").horizontalEdgeFade(state, 16.dp),
                state = state,
            ) {
                item { Box(Modifier.size(200.dp, 40.dp).background(card)) }
            }
        }

        val row = compose.onNodeWithTag("lazy")
        fun checkEdges(left: Boolean, right: Boolean) {
            val pixels = row.captureToImage().toPixelMap()
            fun faded(x: Int) = kotlin.math.abs(pixels[x, pixels.height / 2].red - card.red) > 0.5f
            assertEquals("左缘", left, faded(0))
            assertEquals("右缘", right, faded(pixels.width - 1))
            assertEquals("中间应保留原色", card, pixels[pixels.width / 2, pixels.height / 2])
        }
        val width = compose.awaitStable(row).width
        checkEdges(left = false, right = true)
        for (distance in listOf(width / 2, width)) {
            row.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> check(scroll(distance, 0f)) }
            compose.waitForIdle()
            checkEdges(left = true, right = distance < width)
        }
        compose.runOnIdle { wide.value = true }
        checkEdges(left = false, right = false)
    }
}
