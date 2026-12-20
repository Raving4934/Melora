package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.LocalTagPatch
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AsfLyricsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val originalLyric = "[00:01.25]旧词"
    private val lyric = "[00:02.00]听见风"
    private val ttml = """<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="2s">听见风</p></div></body></tt>"""
    private val id = ByteArray(16) { 18 }
    private val audio = byteArrayOf(3, 9, 4, 6, 0, 107)
    private val indexEntries = le(6) { putInt(0); putShort(1) }

    @Test
    fun asfAudioDigestSurvivesHeaderGrowthButDetectsAlteredPackets() {
        val source = file("before.wma", asf(index = true))
        val target = folder.newFile("after.wma")
        val digest = source.audioDigest(".wma")
        writeAsfLyrics(source, target, EmbeddedLyrics("[00:01]校验音频"))
        assertArrayEquals(digest, target.audioDigest(".wma"))

        val bytes = target.readBytes()
        assertTrue(bytes.littleEndian().getLong(16) > source.readBytes().littleEndian().getLong(16))
        val audioStart = bytes.littleEndian().getLong(16).toInt() + 50
        bytes[audioStart] = (bytes[audioStart].toInt() xor 1).toByte()
        target.writeBytes(bytes)
        assertFalse(digest.contentEquals(target.audioDigest(".wma")))
    }

    @Test
    fun readsExtendedContentAndStreamMetadata() {
        val extendedContent = descriptions(CONTENT, content("WM/Lyrics", lyric))
        val metadata = descriptions(METADATA, record("WM/Lyrics_TTML", ttml, stream = 1))
        val source = file("read.wma", asf(extendedContent, metadata))

        val result = read(source)

        assertEquals(EmbeddedLyrics(lyric, ttml), result)
        assertEquals("听见风", result?.parse()?.single()?.text)
    }

    @Test
    fun replacesStaleLyricsAndReusesPaddingWithoutMovingPacketsOrIndex() {
        val cover = byteArrayOf(17, 56, 106, 11, 32, 10, -1, 19)
        val extendedContent = descriptions(CONTENT,
            content("WM/Lyrics", originalLyric),
            content("WM/AlbumTitle", "保留专辑"),
            content("WM/Picture", cover, 1),
        )
        val metadata = descriptions(METADATA, record("LYRICS_TTML", "<tt>stale-words</tt>", stream = 1))
        val library = descriptions(LIBRARY, record("UNSYNCEDLYRICS", "[00:05.00]旧别名"))
        val before = asf(extendedContent, metadata + library, padding = 1024, index = true)
        val source = file("source.wma", before)
        val target = folder.newFile("edited.wma")

        writeAsfLyrics(source, target, EmbeddedLyrics(plain = lyric))

        val after = target.readBytes()
        val headerSize = before.littleEndian().getLong(16).toInt()
        val indexStart = headerSize + 50 + audio.size
        val updatedId = after.copyOfRange(54, 70)
        assertEquals(before.size, after.size)
        assertEquals(headerSize.toLong(), after.littleEndian().getLong(16))
        assertArrayEquals(audio, after.copyOfRange(headerSize + 50, indexStart))
        assertArrayEquals(indexEntries, after.copyOfRange(indexStart + 56, after.size))
        assertFalse(updatedId.contentEquals(id))
        assertArrayEquals(updatedId, after.copyOfRange(headerSize + 24, headerSize + 40))
        assertArrayEquals(updatedId, after.copyOfRange(indexStart + 24, indexStart + 40))
        assertTrue(after.containsBytes(cover))
        assertTrue(after.containsBytes(text("保留专辑")))
        assertFalse(after.containsBytes(text(originalLyric)))
        assertFalse(after.containsBytes(text("<tt>stale-words</tt>")))
        assertFalse(after.containsBytes(text("[00:05.00]旧别名")))
        assertArrayEquals(before, source.readBytes())
        assertEquals(EmbeddedLyrics(plain = lyric), read(target))
    }

    @Test
    fun growsHeaderAndWritesLargeTtmlInMetadataLibrary() {
        val longTtml = ttml.replace("听见风", "风".repeat(35_000))
        val before = asf()
        val source = file("untagged.wma", before)
        val target = folder.newFile("rich.wma")
        val expected = EmbeddedLyrics(lyric, longTtml)

        writeAsfLyrics(source, target, expected)

        val after = target.readBytes()
        assertTrue(after.containsBytes(hex(LIBRARY)))
        assertEquals(after.size.toLong(), after.littleEndian().getLong(70))
        assertArrayEquals(audio, after.takeLast(audio.size).toByteArray())
        assertEquals(expected, read(target))
    }

    @Test
    fun rejectsTruncatedDescriptorsBeforeTouchingTemporaryTarget() {
        val broken = content("WM/Lyrics", originalLyric).copyOf()
        val typeOffset = 2 + text("WM/Lyrics").size
        broken.littleEndian().putShort(typeOffset + 2, -1)
        val source = file("damaged.wma", asf(descriptions(CONTENT, broken)))
        val target = folder.newFile("untouched.wma").apply { writeText("原有内容") }

        assertNull(read(source))
        assertThrows(IllegalArgumentException::class.java) {
            writeAsfLyrics(source, target, EmbeddedLyrics(plain = lyric))
        }
        assertEquals("原有内容", target.readText())
    }

    @Test
    fun refusesTruncatedDataObjectBeforeTouchingTemporaryTarget() {
        val source = file("damaged-data.wma", asf().dropLast(1).toByteArray().apply {
            littleEndian().putLong(70, size.toLong())
        })
        val target = folder.newFile("keep.wma").apply { writeText("原有内容") }

        assertThrows(IllegalArgumentException::class.java) {
            writeAsfLyrics(source, target, EmbeddedLyrics(plain = lyric))
        }
        assertEquals("原有内容", target.readText())
    }

    @Test
    fun patchesAllSixFieldsAndKeepsUnrelatedAttributesAndPackets() {
        val before = asf(
            attributes = descriptions(CONTENT,
                content("WM/Title", "旧标题别名"),
                content("WM/Artist", "旧歌手别名"),
                content("WM/AlbumTitle", "旧专辑"),
                content("WM/AlbumArtist", "保留专辑歌手"),
                content("WM/Year", le(4) { putInt(1987) }, type = 3),
                content("WM/Lyrics", originalLyric),
            ),
            extended = descriptions(METADATA, record("WM/Lyrics_TTML", ttml, stream = 1)),
            description = description("旧歌名", "旧歌手", "版权信息", "保留描述", ""),
        )
        val source = file("all-fields.wma", before)
        val old = source.inputStream().use { readAsfTags(it.channel) }
        assertEquals("旧歌名", old?.title)
        assertEquals("旧歌手", old?.artist)
        assertEquals(1987, old?.year)
        val largePicture = ByteArray(80_000).apply {
            byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10).copyInto(this)
        }

        patchAsfTags(source, LocalTagPatch("新歌名", "新歌手", "新专辑", 2187, lyric, largePicture))

        val result = requireNotNull(source.inputStream().use { readAsfTags(it.channel) })
        val bytes = source.readBytes()
        assertEquals("新歌名", result.title)
        assertEquals("新歌手", result.artist)
        assertEquals("新专辑", result.album)
        assertEquals(2187, result.year)
        assertArrayEquals(largePicture, result.cover)
        assertEquals(EmbeddedLyrics(lyric), read(source))
        assertTrue(bytes.containsBytes(hex(LIBRARY)))
        assertTrue(bytes.containsBytes(text("保留专辑歌手")))
        assertTrue(bytes.containsBytes(text("版权信息")))
        assertTrue(bytes.containsBytes(text("保留描述")))
        assertFalse(bytes.containsBytes(text("旧标题别名")))
        assertFalse(bytes.containsBytes(text("旧歌手别名")))
        assertArrayEquals(audio, bytes.takeLast(audio.size).toByteArray())

        patchAsfTags(source, LocalTagPatch(artist = "", album = "", year = 0, lyrics = "", cover = ByteArray(0)))

        assertEquals(LocalTagPatch(title = "新歌名"), source.inputStream().use { readAsfTags(it.channel) })
        assertNull(read(source))
        assertTrue(source.readBytes().containsBytes(text("保留专辑歌手")))
        assertArrayEquals(audio, source.readBytes().takeLast(audio.size).toByteArray())
    }

    @Test
    fun coverOnlyKeepsTextAndTtmlAndFailedEditKeepsTheFile() {
        val source = file("cover.wma", asf(
            attributes = descriptions(CONTENT, content("WM/Lyrics", lyric), content("WM/Year", "2025")),
            extended = descriptions(LIBRARY, record("LYRICS_TTML", ttml)),
            description = description("保留歌名", "保留歌手", "", "", ""),
        ))
        val picture = byteArrayOf(-1, -40, -1, -32, 0, 2, -1, -39)

        patchAsfTags(source, LocalTagPatch(cover = picture))

        val result = requireNotNull(source.inputStream().use { readAsfTags(it.channel) })
        assertEquals("保留歌名", result.title)
        assertEquals("保留歌手", result.artist)
        assertEquals(2025, result.year)
        assertArrayEquals(picture, result.cover)
        assertEquals(EmbeddedLyrics(lyric, ttml), read(source))

        val broken = source.readBytes().dropLast(1).toByteArray()
        source.writeBytes(broken)
        assertThrows(IllegalArgumentException::class.java) { patchAsfTags(source, LocalTagPatch(album = "不能写入")) }
        assertArrayEquals(broken, source.readBytes())
    }

    @Test
    fun refusesRemovingBackAndMultiplePicturesButPreservesThemWhenEditingText() {
        val jpeg = byteArrayOf(-1, -40, -1, -32, 0, 2, -1, -39)
        fun picture(type: Int) = content(
            "WM/Picture", le(5) { put(type.toByte()); putInt(jpeg.size) } + text("image/jpeg") + text("") + jpeg, type = 1,
        )
        val back = picture(4)
        val front = picture(3)
        val source = file("pictures.wma", ByteArray(0))
        for (pictures in listOf(arrayOf(back), arrayOf(front, back))) {
            val original = asf(attributes = descriptions(CONTENT, *pictures))
            source.writeBytes(original)
            assertThrows(IllegalArgumentException::class.java) {
                patchAsfTags(source, LocalTagPatch(cover = ByteArray(0)))
            }
            assertArrayEquals(original, source.readBytes())

            patchAsfTags(source, LocalTagPatch(title = "新曲名"))
            val edited = source.readBytes()
            assertTrue(pictures.all { edited.containsBytes(it) })
            assertArrayEquals(audio, edited.takeLast(audio.size).toByteArray())
        }
    }

    private fun read(file: File): EmbeddedLyrics? = file.inputStream().use { readAsfLyrics(it.channel) }

    private fun file(name: String, bytes: ByteArray) = folder.newFile(name).apply { writeBytes(bytes) }

    private fun asf(
        attributes: ByteArray = ByteArray(0),
        extended: ByteArray = ByteArray(0),
        padding: Int = 0,
        index: Boolean = false,
        description: ByteArray = ByteArray(0),
    ): ByteArray {
        val ext = obj(EXTENSION, hex("11d2d3abbaa9cf118ee600c00c205365") +
            le(6) { putShort(6); putInt(extended.size) } + extended)
        val stream = obj(STREAM, hex("409e69f84d5bcf11a8fd00805f5c442b") +
            ByteArray(32) + le(6) { putShort(1); putInt(0) })
        val pad = if (padding == 0) ByteArray(0) else obj(PADDING, ByteArray(padding))
        val data = obj(DATA, id + le(10) { putLong(1); putShort(0x0101) } + audio)
        val tail = if (index) obj(INDEX, id + le(16) { putLong(10_000_000); putInt(1); putInt(1) } + indexEntries) else ByteArray(0)
        val size = 30L + 104 + ext.size + stream.size + pad.size + attributes.size + description.size + data.size + tail.size
        val props = obj(PROPERTIES, id + le(64) {
            putLong(size)
            putLong(0)
            putLong(1)
            putLong(10_000_000)
            putLong(10_000_000)
            putLong(0)
            putInt(2)
            putInt(audio.size)
            putInt(audio.size)
            putInt(96_000)
        })
        val optional = listOf(attributes, description, pad).filter { it.isNotEmpty() }
        val header = obj(HEADER, le(6) { putInt(3 + optional.size); put(1); put(2) } + props + ext + stream +
            optional.fold(ByteArray(0), ByteArray::plus))
        return header + data + tail
    }

    private fun description(vararg strings: String): ByteArray {
        require(strings.size == 5)
        val values = strings.map(::text)
        return obj("3326b2758e66cf11a6d900aa0062ce6c", le(10) {
            values.forEach { putShort(it.size.toShort()) }
        } + values.fold(ByteArray(0), ByteArray::plus))
    }

    private fun descriptions(kind: String, vararg records: ByteArray): ByteArray =
        obj(kind, le(2) { putShort(records.size.toShort()) } + records.fold(ByteArray(0), ByteArray::plus))

    private fun content(name: String, value: String): ByteArray = content(name, text(value))

    private fun content(name: String, value: ByteArray, type: Int = 0): ByteArray {
        val key = text(name)
        return le(2) { putShort(key.size.toShort()) } + key +
            le(4) { putShort(type.toShort()); putShort(value.size.toShort()) } + value
    }

    private fun record(name: String, value: String, stream: Int = 0): ByteArray {
        val key = text(name)
        val bytes = text(value)
        return le(12) {
            putShort(0)
            putShort(stream.toShort())
            putShort(key.size.toShort())
            putShort(0)
            putInt(bytes.size)
        } + key + bytes
    }

    private fun obj(kind: String, body: ByteArray): ByteArray =
        hex(kind) + le(8) { putLong(body.size.toLong() + 24) } + body

    private fun text(value: String): ByteArray = value.toByteArray(Charsets.UTF_16LE) + byteArrayOf(0, 0)
    private fun hex(value: String): ByteArray = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.littleEndian(): ByteBuffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
    private fun le(size: Int, write: ByteBuffer.() -> Unit): ByteArray =
        ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(write).array()

    private fun ByteArray.containsBytes(bytes: ByteArray): Boolean =
        toString(Charsets.ISO_8859_1).contains(bytes.toString(Charsets.ISO_8859_1))

    private companion object {
        const val HEADER = "3026b2758e66cf11a6d900aa0062ce6c"
        const val DATA = "3626b2758e66cf11a6d900aa0062ce6c"
        const val PROPERTIES = "a1dcab8c47a9cf118ee400c00c205365"
        const val STREAM = "9107dcb7b7a9cf118ee600c00c205365"
        const val EXTENSION = "b503bf5f2ea9cf118ee300c00c205365"
        const val CONTENT = "40a4d0d207e3d21197f000a0c95ea850"
        const val METADATA = "eacbf8c5af5b77488467aa8c44fa4cca"
        const val LIBRARY = "941c23449894d149a1411d134e457054"
        const val PADDING = "74d40618dfca0945a4ba9aabcb96aae8"
        const val INDEX = "90080033b1e5cf1189f400a0c90349cb"
    }
}
