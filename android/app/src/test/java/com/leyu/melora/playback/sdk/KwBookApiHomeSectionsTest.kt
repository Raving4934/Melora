package com.leyu.melora.playback.sdk

import android.content.ContextWrapper
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class KwBookApiHomeSectionsTest {
    @Test fun shelvesKeepTheirOrderAndShareBooksWithoutRepeatingWithinAShelf() {
        val sections = KwBookApi.homeSectionsFromResponse(JSONArray("""[
            {"label":"小编推荐","list":[
                {"digest":"13","id":"14593455","name":"<b>雪中悍刀行</b>","desc":"多人广播剧"},
                {"digest":13,"id":14593455,"name":"重复书目"},
                {"digest":"13","id":"14591200","name":"诡神冢"}
            ]},
            {"label":"新书推荐","list":[{"digest":"13","id":"14591200","name":"诡神冢"}]},
            {"label":"男频热门推荐","list":[{"digest":"13","id":"14591195","name":"凡人修仙之仙界篇"}]},
            {"label":"女频热门推荐","list":[
                {"digest":"13","id":"14842511","name":"大神你人设崩了"},
                {"digest":"13","id":"14591200","name":"诡神冢"}
            ]}
        ]"""))

        assertEquals(listOf("小编推荐", "新书推荐", "男频热门推荐", "女频热门推荐"), sections.map { it.title })
        assertEquals(listOf("book_18_1", "book_18_2", "book_18_3", "book_18_4"), sections.map { it.id })
        assertEquals(listOf("book_album_14593455", "book_album_14591200"), sections[0].items.map { it.id })
        assertEquals(listOf("book_album_14591200"), sections[1].items.map { it.id })
        assertEquals(listOf("book_album_14842511", "book_album_14591200"), sections[3].items.map { it.id })
        val first = sections.first().items.first()
        assertEquals("kw", first.source)
        assertEquals("雪中悍刀行", first.name)
        assertEquals("多人广播剧", first.description)
        assertTrue(first.isBookAlbum)
    }

    @Test fun duplicateLabelsMergeInOrderAndInvalidRowsDoNotCreateSectionsOrBooks() {
        val sections = KwBookApi.homeSectionsFromResponse(JSONArray("""[
            null,
            {"label":true,"list":[{"digest":"13","id":"2","name":"错误栏目"}]},
            {"label":"<b>　</b>","list":[{"digest":"13","id":"2","name":"缺少栏目名"}]},
            {"label":"缺少列表"},
            {"label":"空列表","list":[]},
            {"label":"小编推荐","list":[
                123,
                {"digest":"5","id":"1","name":"不能打开的内容"},
                {"digest":"13","id":0,"name":"无效专辑"},
                {"digest":"13","id":"500","name":false},
                {"digest":"13","name":"缺少专辑 ID"},
                {"digest":"13","id":null,"albumid":"3","name":"有效作品"}
            ]},
            {"label":"另一个有效栏目","list":[{"digest":"13","id":"5","name":"其他作品"}]},
            {"label":"<b>小编推荐</b>","list":[
                {"digest":"13","id":3,"name":"重复作品"},
                {"digest":"13","id":4,"name":"新增作品"}
            ]}
        ]"""))

        assertEquals(listOf("小编推荐", "另一个有效栏目"), sections.map { it.title })
        assertEquals(listOf("有效作品", "新增作品"), sections.first().items.map { it.name })
        assertTrue(KwBookApi.homeSectionsFromResponse(null).isEmpty())
        assertTrue(KwBookApi.homeSectionsFromResponse(JSONArray("""[{"label":"缺少列表"}]""")).isEmpty())
    }

    @Test fun legacyAlbumCoverUsesTheHttpsImageHostAndOtherImageUrlsKeepTheirExistingHandling() {
        val sections = KwBookApi.homeSectionsFromResponse(JSONArray("""[
            {"label":"小编推荐","list":[
                {"digest":"13","id":"1","name":"旧域名封面",
                 "img":"http://img1.kwcdn.kuwo.cn:81/star/albumcover/180/1/40/3737698857.jpg"},
                {"digest":"13","id":"2","name":"常规封面",
                 "img":"http://img4.kuwo.cn/star/albumcover/700/96/1/3654636697.jpg"},
                {"digest":"13","id":"3","name":"相对路径封面","img":"180/1/40/3737698857.jpg"},
                {"digest":"13","id":"4","name":"非专辑封面路径",
                 "img":"http://img1.kwcdn.kuwo.cn:81/other/cover.jpg"}
            ]}
        ]"""))

        assertEquals(
            listOf(
                "https://img1.kuwo.cn/star/albumcover/180/1/40/3737698857.jpg",
                "https://img4.kuwo.cn/star/albumcover/700/96/1/3654636697.jpg",
                "https://img1.kuwo.cn/star/albumcover/180/1/40/3737698857.jpg",
                "http://img1.kwcdn.kuwo.cn:81/other/cover.jpg",
            ),
            sections.single().items.map { it.img },
        )
    }

    @Test fun freshHomeSectionsCacheIsReused() = runBlocking {
        val sections = KwBookApi.homeSectionsFromResponse(JSONArray("""[
            {"label":"新书推荐","list":[{"digest":"13","albumid":23,"name":"新书"}]}
        ]"""))
        val key = KwBookApi.HOME_SECTIONS_KEY
        OnlineCache.put(key, sections)
        try {
            assertSame(sections, KwBookApi.homeSections(ContextWrapper(null)) { error("应命中内存缓存") })
        } finally {
            OnlineCache.clear(key)
        }
    }
}
