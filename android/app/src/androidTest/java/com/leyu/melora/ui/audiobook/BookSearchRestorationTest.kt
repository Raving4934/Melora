package com.leyu.melora.ui.audiobook

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlatformSource
import com.leyu.melora.playback.UserLibrary
import com.leyu.melora.playback.sdk.BOOK_RANK_TABS_KEY
import com.leyu.melora.playback.sdk.BookShelfTitles
import com.leyu.melora.playback.sdk.KwBookApi
import com.leyu.melora.playback.sdk.OnlineCache
import com.leyu.melora.playback.sdk.OnlinePlaylist
import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.common.SongListStateProvider
import com.leyu.melora.ui.search.SEARCH_BOOK_RECOMMENDATION_KEY
import com.leyu.melora.ui.search.SearchCategory
import com.leyu.melora.ui.search.searchHotKey
import com.leyu.melora.ui.search.searchHotPlaylistKey
import com.leyu.melora.ui.search.searchIntentKey
import com.leyu.melora.ui.search.searchRecommendationKey
import com.leyu.melora.ui.theme.MeloraTheme
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookSearchRestorationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun restoredBookSearchKeepsTheCategoryUntilClosed() {
        val source = PlatformSource.fromId(MeloraSettings.searchPlatform.value) ?: PlatformSource.All
        val kuwo = PlatformSource.Kuwo.id
        val book = OnlinePlaylist(JSONObject().put("source", kuwo).put("id", "book_album_restore-audit")
            .put("name", "离线听书恢复夹具").put("kind", "book"))
        val playlist = OnlinePlaylist(JSONObject().put("source", kuwo).put("id", "playlist-restore-audit")
            .put("name", "离线歌单恢复夹具"))
        val intent = searchIntentKey(UserLibrary.searchHistory.value)
        // 沿用听书首页及搜索测试的内存快照，无须外部接口或文件。
        val samples = mapOf<String, Any>(
            KwBookApi.HOME_SECTIONS_KEY to BookShelfTitles.mapIndexed { index, title ->
                KwBookApi.BookSection("restore-section-$index", title, listOf(book))
            },
            BOOK_RANK_TABS_KEY to listOf(KwBookApi.BookRankTab("13", "热播榜", listOf(KwBookApi.BookTag("27", "总榜")))),
            searchHotKey(SearchCategory.Audiobook, kuwo) to listOf("离线广播剧"),
            SEARCH_BOOK_RECOMMENDATION_KEY to listOf(book),
            searchHotPlaylistKey(source.id) to listOf(playlist),
            searchRecommendationKey(SearchCategory.Playlist, source.id, intent) to listOf(playlist),
            searchHotKey(SearchCategory.Song, source.id) to listOf("离线关键词"),
            searchRecommendationKey(SearchCategory.Song, source.id, intent) to emptyList<OnlineSong>(),
        )
        val previousSamples = samples.keys.associateWith { OnlineCache.peek<Any>(it) }
        val previousRecents = UserLibrary.recents.value
        val visible = mutableStateOf(true)
        val restoration = StateRestorationTester(compose)
        samples.forEach { (key, value) -> OnlineCache.put(key, value) }
        UserLibrary.recents.value = emptyList()
        var contentSet = false
        try {
            restoration.setContent {
                if (visible.value) MeloraTheme {
                    SongListStateProvider {
                        AudiobooksScreen(primaryHeader = { search ->
                            Button(onClick = search) { Text("打开听书搜索") }
                        })
                    }
                }
            }
            contentSet = true
            compose.onNodeWithText("打开听书搜索").performClick()
            val searchBack = compose.onNodeWithContentDescription("返回听书")
            val isTab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            val bookTab = compose.onNode(hasText(SearchCategory.Audiobook.label) and isTab)
            val playlistTab = compose.onNode(hasText(SearchCategory.Playlist.label) and isTab)
            compose.awaitStable(searchBack)
            bookTab.assertIsSelected()
            playlistTab.performClick()
            playlistTab.assertIsSelected()

            restoration.emulateSavedInstanceStateRestore()
            compose.awaitStable(searchBack)
            playlistTab.assertIsSelected()
            bookTab.assertIsNotSelected()

            searchBack.performClick()
            val homeSearch = compose.onNodeWithText("打开听书搜索")
            compose.awaitStable(homeSearch)
            homeSearch.performClick()
            compose.awaitStable(searchBack)
            bookTab.assertIsSelected()
            playlistTab.assertIsNotSelected()
        } finally {
            if (contentSet) {
                compose.runOnIdle { visible.value = false }
                compose.waitForIdle()
            }
            UserLibrary.recents.value = previousRecents
            previousSamples.forEach { (key, old) -> if (old == null) OnlineCache.clear(key) else OnlineCache.put(key, old) }
        }
    }
}
