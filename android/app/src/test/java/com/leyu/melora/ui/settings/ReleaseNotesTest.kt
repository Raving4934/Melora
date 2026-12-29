package com.leyu.melora.ui.settings

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesTest {
    @Test
    fun readsExistingReleaseGroupsAndMarkdownBlocksInOrder() {
        val source = listOf(
            "【本地音乐与歌词】",
            "",
            "- 本地播放新增 APE、ALAC、WMA、DSF 和 DFF 支持。",
            "【播放与护屏】",
            "- 减少切歌时封面、歌名和迷你歌词的跳动。",
            "###### 兼容性 ######",
            "* 支持传统列表",
            "+ 支持加号列表",
            "",
            "安装前请关闭应用。",
        ).joinToString("\r\n")

        assertEquals(
            listOf(
                NoteKind.Heading to "本地音乐与歌词",
                NoteKind.Bullet to "本地播放新增 APE、ALAC、WMA、DSF 和 DFF 支持。",
                NoteKind.Heading to "播放与护屏",
                NoteKind.Bullet to "减少切歌时封面、歌名和迷你歌词的跳动。",
                NoteKind.Heading to "兼容性",
                NoteKind.Bullet to "支持传统列表",
                NoteKind.Bullet to "支持加号列表",
                NoteKind.Paragraph to "安装前请关闭应用。",
            ),
            parseReleaseNotes(source, Color.Blue) {}.map { it.kind to it.text.text },
        )
        assertTrue(parseReleaseNotes(" \n\t\n", Color.Blue) {}.isEmpty())
    }

    @Test
    fun highlightsInlineTextAndOpensOnlyTheActivatedLink() {
        val target = "https://github.com/Raving4934/Melora/releases?tag=android-v0.3.3#notes"
        val opened = mutableListOf<String>()
        val text = parseReleaseNotes("- **更新**见 [**版本记录**]($target)", Color.Blue, opened::add)
            .single().text

        assertEquals("更新见 版本记录", text.text)
        assertEquals(listOf("更新", "版本记录"), text.spanStyles.map {
            assertEquals(FontWeight.Bold, it.item.fontWeight)
            text.text.substring(it.start, it.end)
        })
        val range = text.getLinkAnnotations(0, text.length).single()
        assertEquals("版本记录", text.text.substring(range.start, range.end))
        val link = range.item as LinkAnnotation.Url
        assertEquals(target, link.url)
        assertEquals(Color.Blue, link.styles?.style?.color)
        assertEquals(TextDecoration.Underline, link.styles?.style?.textDecoration)
        assertTrue(opened.isEmpty())
        requireNotNull(link.linkInteractionListener).onClick(link)
        assertEquals(listOf(target), opened)
    }

    @Test
    fun preservesUnsupportedMarkupAndInvalidUrlsAsText() {
        val lines = listOf(
            "![预览](https://example.org/preview.png)",
            "<img src=\"https://example.org/preview.png\">",
            "[不受支持](javascript:alert)",
            "[相对链接](//example.org/notes)",
            "[没有主机](https:///notes)",
            "[含有身份信息](https://user@example.org/notes)",
            "[非法端口](https://example.org:65536/notes)",
            "[未闭合](https://example.org/notes",
            "**未闭合",
            "####### 太多井号",
            "#话题",
        )
        val notes = parseReleaseNotes(lines.joinToString("\n"), Color.Blue) { error(it) }

        assertEquals(lines, notes.map { it.text.text })
        assertTrue(notes.all { it.kind == NoteKind.Paragraph && it.text.getLinkAnnotations(0, it.text.length).isEmpty() })
    }

    @Test
    fun retainsLongPlainTextAndMalformedLinks() {
        val source = "[异常](".repeat(4_096) + "正文".repeat(4_096)
        val note = parseReleaseNotes(source, Color.Blue) {}.single()
        assertEquals(source, note.text.text)
        assertTrue(note.text.getLinkAnnotations(0, note.text.length).isEmpty())
    }
}
