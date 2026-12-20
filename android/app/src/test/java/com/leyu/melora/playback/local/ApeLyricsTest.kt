package com.leyu.melora.playback.local

import com.leyu.melora.playback.LocalTagPatch
import com.leyu.melora.playback.EmbeddedLyrics
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApeLyricsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val audioBytes = ByteArray(600) { (it * 13).toByte() }
    private val descriptor = le(52).apply {
        put("MAC ".toByteArray()).putShort(3990).putShort(0)
        putInt(52).putInt(24).putInt(4).putInt(0).putInt(audioBytes.size).putInt(0).putInt(3)
    }.array()
    private val ape = descriptor + ByteArray(24 + 4) + audioBytes + byteArrayOf(1, 2, 3)
    private val id3v2 = byteArrayOf(73, 68, 51, 3, 0, 0, 0, 0, 0, 4, 1, 2, 3, 4)
    private val id3v1 = "TAG".toByteArray() + ByteArray(125) { (it * 11).toByte() }
    private val lyric = EmbeddedLyrics("[00:01.00]新词", """<tt><body><p begin="1s">新词</p></body></tt>""")

    @Test fun apeAudioDigestIgnoresDifferentTagsButDetectsAlteredAudio() {
        val original = file("before.ape", id3v2 + ape + tag(text("Artist", "旧歌手")) + id3v1)
        val target = folder.newFile("after.ape")
        val digest = original.audioDigest(".ape")
        writeApeTag(original, target, LocalTagPatch(artist = "新歌手", lyrics = lyric.plain))
        assertArrayEquals(digest, target.audioDigest(".ape"))

        val bytes = target.readBytes()
        bytes[id3v2.size + descriptor.size + 24 + 4 + 19] = 0
        target.writeBytes(bytes)
        assertFalse(digest.contentEquals(target.audioDigest(".ape")))
    }

    @Test fun patchesFieldsAndClearsOnlySelectedTagsAndLegacyFallbacks() {
        val original = file("original.ape", ape + tag(text("Date", "2001-09"), text("Genre", "Rock")) + id3v1)
        val target = folder.newFile("new.ape")
        val cleared = folder.newFile("partial.ape")
        val image = byteArrayOf(-1, -40, 3, 4, 5, 6, 7, 8)
        val patch = LocalTagPatch("标题", "歌手", "专辑", 2025, lyric.plain, image)
        writeApeTag(original, target, patch)
        val tags = requireNotNull(target.inputStream().channel.use(::readApeTags))
        assertEquals(patch.copy(lyrics = null, cover = null), tags.copy(cover = null))
        assertArrayEquals(image, tags.cover)
        assertEquals(lyric.plain, read(target)?.plain)
        writeApeTag(target, cleared, LocalTagPatch(artist = "", cover = byteArrayOf(), year = 0))
        assertEquals(LocalTagPatch(title = "标题", album = "专辑"), cleared.inputStream().channel.use(::readApeTags))
        assertEquals(lyric.plain, read(cleared)?.plain)
        val bytes = cleared.readBytes()
        assertArrayEquals(ape, bytes.copyOf(ape.size))
        assertTrue(bytes.decodeToString().contains("Rock"))
        assertArrayEquals(id3v1.copyOf().apply { fill(0, 3, 97) }, bytes.copyOfRange(bytes.size - 128, bytes.size))
    }

    @Test
    fun readsFooterOnlyTagBeforeId3v1WithoutOwningChannel() {
        val tagged = file("tagged.ape", ape + tag(
            text("Unsynced Lyrics", "[00:01.00]普通词\u0000第二份"),
            text("lyrics_ttml", lyric.ttml),
        ) + id3v1)

        tagged.inputStream().channel.use { input ->
            input.position(6)
            assertEquals(EmbeddedLyrics("[00:01.00]普通词", lyric.ttml), readApeLyrics(input))
            assertTrue(input.isOpen)
            assertEquals(6L, input.position())
        }
    }

    @Test
    fun keepsMixedTagsAndOriginalAudioWhenReplacingBothLyricFields() {
        val title = text("Title", "曲名", flags = 1)
        val cover = item("Cover Art (Front)", "name.jpg\u0000".toByteArray() + byteArrayOf(0x12, 0x34, 0x56), flags = 2)
        val unusual = text("Store", "original\u0000secondary")
        val old = tag(
            title, cover, text("Lyrics", "old-plain-lyrics"), unusual,
            text("UNSYNCEDLYRICS", "old-other-lyrics"), text("lyrics_ttml", "old-timed-lyrics"),
            header = true,
        )
        val prefix = id3v2 + ape
        val original = prefix + old + id3v1
        val source = file("source.ape", original)
        val updated = folder.newFile("updated.ape")
        val updatedAgain = folder.newFile("updated-again.ape")

        writeApeLyrics(source, updated, lyric)
        writeApeLyrics(updated, updatedAgain, lyric)

        assertArrayEquals(original, source.readBytes())
        val expected = prefix + tag(title, cover, unusual, text("LYRICS", lyric.plain),
            text("LYRICS_TTML", lyric.ttml), header = true) + id3v1
        assertArrayEquals(expected, updated.readBytes())
        assertArrayEquals(expected, updatedAgain.readBytes())
        assertEquals(lyric, read(updated))
    }

    @Test
    fun addsHeaderAndFooterToUntaggedApeAndKeepsId3v1() {
        val source = file("untagged.ape", ape + id3v1)
        val target = folder.newFile("lyrics.ape")
        assertNull(read(source))

        val plain = EmbeddedLyrics(plain = lyric.plain)
        writeApeLyrics(source, target, plain)

        assertArrayEquals(ape + tag(text("LYRICS", plain.plain), header = true) + id3v1, target.readBytes())
        assertEquals(plain, read(target))
    }

    @Test
    fun plainWriteRemovesPreviousTtmlFromFooterOnlyTag() {
        val source = file("old.ape", ape + tag(text("LYRICS", lyric.plain), text("LYRICS_TTML", lyric.ttml)))
        val target = folder.newFile("new.ape")
        val newPlain = EmbeddedLyrics(plain = "[00:02.00]新的普通歌词")

        writeApeLyrics(source, target, newPlain)

        assertArrayEquals(ape + tag(text("LYRICS", newPlain.plain)), target.readBytes())
        assertEquals(newPlain, read(target))
    }

    @Test
    fun skipsNonTextAndInvalidUtf8AndFallsBackToOtherLyricKey() {
        val tagged = file("types.ape", ape + tag(
            item("LYRICS", lyric.plain.toByteArray(), flags = 2),
            item("LYRICS_TTML", byteArrayOf(0xc3.toByte(), 0x28)),
            text("UNSYNCEDLYRICS", lyric.plain),
        ))

        assertEquals(EmbeddedLyrics(plain = lyric.plain), read(tagged))
    }

    @Test
    fun rejectsBrokenOrUnsupportedTagsBeforeChangingTarget() {
        val body = text("LYRICS", lyric.plain)
        val cases = listOf(
            ape + tag(body, version = 1000),
            ape + body + block(Int.MAX_VALUE, 1, 0),
            ape + body + block(body.size + 32, 2, 0),
            ape + tag(body, header = true).copyOfRange(32, body.size + 64),
            ape + tag(body.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 0xffff) }),
            ape + tag(body + byteArrayOf(4)),
            ape + "unexpected tail".toByteArray(),
            ape.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(24, audioBytes.size + 20) } + tag(body),
            ByteArray(200) + tag(body),
        )
        val target = file("keep.ape", byteArrayOf(9, 3, 8))
        for ((index, bytes) in cases.withIndex()) {
            val source = file("invalid-$index.ape", bytes)
            assertThrows(IllegalArgumentException::class.java) { writeApeLyrics(source, target, lyric) }
            assertArrayEquals(byteArrayOf(9, 3, 8), target.readBytes())
        }
        for ((index, bytes) in cases.take(6).withIndex()) {
            assertNull(read(file("invalid-read-$index.ape", bytes)))
        }
    }

    @Test
    fun respectsReadOnlyAndRejectsWritingThroughHardLink() {
        val readOnly = file("read-only.ape", ape + tag(text("LYRICS", lyric.plain, flags = 1)))
        val target = folder.newFile("empty.ape")
        assertEquals(EmbeddedLyrics(plain = lyric.plain), read(readOnly))
        assertThrows(IllegalArgumentException::class.java) { writeApeLyrics(readOnly, target, lyric) }
        assertEquals(0L, target.length())

        val source = file("original.ape", ape)
        val alias = File(folder.root, "alias.ape")
        Files.createLink(alias.toPath(), source.toPath())
        assertThrows(IllegalArgumentException::class.java) { writeApeLyrics(source, alias, lyric) }
        assertArrayEquals(ape, source.readBytes())
        assertFalse(source.canonicalFile == alias.canonicalFile)
    }

    private fun file(name: String, bytes: ByteArray) = folder.newFile(name).apply { writeBytes(bytes) }

    private fun read(file: File): EmbeddedLyrics? = file.inputStream().channel.use(::readApeLyrics)

    private fun text(key: String, value: String, flags: Int = 0) = item(key, value.toByteArray(), flags)

    private fun item(key: String, value: ByteArray, flags: Int = 0): ByteArray =
        le(9 + key.length + value.size).putInt(value.size).putInt(flags).put(key.toByteArray()).put(0).put(value).array()

    private fun tag(vararg items: ByteArray, version: Int = 2000, header: Boolean = false): ByteArray {
        val size = items.sumOf { it.size } + 32
        val flags = if (header) Int.MIN_VALUE else 0
        val lead = if (header) block(size, items.size, flags or 0x20000000, version) else ByteArray(0)
        return lead + items.fold(ByteArray(0), ByteArray::plus) + block(size, items.size, flags, version)
    }

    private fun block(size: Int, count: Int, flags: Int, version: Int = 2000): ByteArray =
        le(32).put("APETAGEX".toByteArray()).putInt(version).putInt(size).putInt(count).putInt(flags).putLong(0).array()

    private fun le(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
}
