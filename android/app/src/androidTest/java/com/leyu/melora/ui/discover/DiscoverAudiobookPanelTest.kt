package com.leyu.melora.ui.discover

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.boundsInSameFrame
import com.leyu.melora.ui.theme.MeloraTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DiscoverAudiobookPanelTest {
    @get:Rule val compose = createComposeRule()

    @Test fun wideBookRowsMatchTheSkeletonAndRetainTheirOrderWhenNarrowed() {
        val loading = mutableStateOf(true)
        val columns = mutableIntStateOf(2)
        val books = (1..6).map { index ->
            OnlinePlaylist(JSONObject()
                .put("id", "book_album_featured$index")
                .put("kind", "book")
                .put("source", "kw")
                .put("name", "推荐作品$index"))
        }
        var opened: OnlinePlaylist? = null
        compose.setContent {
            val widthPx = LocalWindowInfo.current.containerSize.width.toFloat()
            CompositionLocalProvider(LocalDensity provides Density(widthPx / 760f)) {
                MeloraTheme {
                    Box(Modifier.requiredWidth(720.dp).testTag("featured-books-panel")) {
                        DiscoverAudiobookPanel(
                            books = books,
                            columns = columns.intValue,
                            loading = loading.value,
                            refreshing = false,
                            onOpen = { opened = it },
                            onRefresh = {},
                        )
                    }
                }
            }
        }

        val panel = compose.onNodeWithTag("featured-books-panel")
        val loadingBounds = compose.awaitStable(panel)
        val first = compose.onNodeWithText(books.first().name)
        val second = compose.onNodeWithText(books[1].name)
        val third = compose.onNodeWithText(books[2].name)
        compose.runOnIdle { loading.value = false }
        compose.awaitStable(first)
        val (populated, left, right, next) = compose.boundsInSameFrame(panel, first, second, third)
        assertEquals(loadingBounds.height, populated.height, 1f)
        assertEquals(left.top, right.top, 1f)
        // 查询命中包含内边距的整行点击区域；两列应在面板中线衔接。
        assertEquals(populated.center.x, left.right, 1f)
        assertEquals(left.right, right.left, 1f)
        assertEquals(left.left, next.left, 1f)
        assertTrue(left.top < next.top)

        second.performClick()
        compose.runOnIdle { assertEquals(books[1].id, opened?.id) }
        compose.runOnIdle { columns.intValue = 1 }
        compose.awaitStable(second)
        val (firstRow, secondRow) = compose.boundsInSameFrame(first, second)
        assertEquals(firstRow.left, secondRow.left, 1f)
        assertTrue(firstRow.top < secondRow.top)
    }
}
