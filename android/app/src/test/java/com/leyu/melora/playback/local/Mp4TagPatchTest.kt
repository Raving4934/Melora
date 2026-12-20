package com.leyu.melora.playback.local

import com.leyu.melora.playback.EmbeddedLyrics
import com.leyu.melora.playback.LocalTagPatch
import java.io.File
import java.nio.ByteBuffer
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Mp4TagPatchTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val fileType = atom("ftyp", "M4A \u0000\u0000\u0000\u0000M4A ".toByteArray())
    private val mediaData = atom("mdat", byteArrayOf(5, 29, 3, 17, 92, 83))
    private val title = tag("\u00a9nam", "原曲名")
    private val artist = tag("\u00a9ART", "原歌手")
    private val album = tag("\u00a9alb", "原专辑")
    private val date = tag("\u00a9day", "2003-02-01")
    private val lyric = tag("\u00a9lyr", "[00:01.00]原歌词")
    private val ttml = freeform("LYRICS_TTML", "旧逐字歌词")
    private val coverPng = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+tmioAAAAASUVORK5CYII=",
    )
    private val cover = tag("covr", 14, coverPng)
    private val composer = tag("\u00a9wrt", "保留作曲")
    private val catalogId = freeform("CATALOGNUMBER", "乐辑-0002")

    @Test
    fun selectiveEditPreservesUntouchedFieldsAndBothChunkTables() {
        val allTags = title + artist + album + date + lyric + ttml + cover + composer + catalogId
        val placeholder = movie(allTags, tracks = tracksAt(0))
        val mediaStart = fileType.size + placeholder.size
        val tracks = tracksAt(mediaStart + 8)
        val file = makeFile(fileType + movie(allTags, tracks = tracks) + mediaData)
        val longerTitle = "更长的歌曲名".repeat(24)
        val audio = mp4AudioDigest(file)

        patchMp4Tags(file, LocalTagPatch(title = longerTitle))

        assertArrayEquals(audio, mp4AudioDigest(file))
        val result = file.readBytes()
        assertEquals("free", String(result, fileType.size + 4, 4, Charsets.US_ASCII))
        assertArrayEquals(mediaData, result.copyOfRange(mediaStart, mediaStart + mediaData.size))
        assertFalse(result.containsAtom(title))
        assertTrue(result.containsAtom(tag("\u00a9nam", longerTitle)))
        for (part in listOf(tracks, artist, album, date, lyric, ttml, cover, composer, catalogId)) {
            assertTrue(result.containsAtom(part))
        }
    }

    @Test
    fun audioDigestCoversEachMdatAndIgnoresPaddingAndBoxHeaderSizes() {
        val payload = ByteArray(80_000) { (it * 5).toByte() }
        val file = makeFile(fileType + movie(title) + mediaData + atom("mdat", payload))
        val original = mp4AudioDigest(file)
        val extendedMdat = int32(1) + "mdat".toByteArray() + ByteBuffer.allocate(8).putLong(payload.size + 16L).array()
        file.writeBytes(fileType + mediaData + atom("free", ByteArray(57)) + extendedMdat + payload + movie(artist))

        assertArrayEquals(original, mp4AudioDigest(file))
        val openEndedMdat = int32(0) + "mdat".toByteArray() + payload
        file.writeBytes(fileType + movie(album) + mediaData + openEndedMdat)
        assertArrayEquals(original, mp4AudioDigest(file))

        payload[payload.lastIndex] = 17
        file.writeBytes(fileType + movie(title) + mediaData + atom("mdat", payload))
        assertFalse(original.contentEquals(mp4AudioDigest(file)))
        file.writeBytes(fileType + movie(title) + mediaData + extendedMdat + payload.copyOf(payload.size - 1))
        assertThrows(IllegalArgumentException::class.java) { mp4AudioDigest(file) }
    }

    @Test
    fun editsAllFieldsInExistingItunesMetadata() {
        val file = makeFile(fileType + mediaData + movie(title + artist + album + date + lyric + ttml + composer))
        val lyrics = "[00:01.00]已更新\n[00:02.00]第二行"

        patchMp4Tags(file, LocalTagPatch("新曲名", "新歌手", "新专辑", 9999, lyrics, coverPng))

        val result = file.readBytes()
        assertArrayEquals(fileType + mediaData, result.copyOfRange(0, fileType.size + mediaData.size))
        for (part in listOf(title, artist, album, date, lyric, ttml)) {
            assertFalse(result.containsAtom(part))
        }
        for (part in listOf(
            tag("\u00a9nam", "新曲名"), tag("\u00a9ART", "新歌手"), tag("\u00a9alb", "新专辑"),
            tag("\u00a9day", "9999"), cover, composer,
        )) {
            assertTrue(result.containsAtom(part))
        }
        assertEquals(EmbeddedLyrics(plain = lyrics), file.inputStream().use(::readMp4Lyrics))
    }

    @Test
    fun clearingFieldsRemovesEverySelectedItemAndLegacyLyrics() {
        val oldTags = title + artist + album + date + lyric + cover + ttml + catalogId +
            freeform("unsynced lyrics", "旧自由格式歌词")
        val file = makeFile(fileType + mediaData + movie(oldTags))

        patchMp4Tags(file, LocalTagPatch(artist = "", album = "", year = 0, lyrics = "", cover = ByteArray(0)))

        assertArrayEquals(fileType + mediaData + movie(title + catalogId), file.readBytes())
        assertNull(file.inputStream().use(::readMp4Lyrics))
    }

    @Test
    fun rejectsReplacingMultiplePicturesButPreservesThemWhenEditingText() {
        val images = atom("data", int32(14) + int32(0) + coverPng) +
            atom("data", int32(13) + int32(0) + byteArrayOf(-1, -40, -1, -39))
        val file = makeFile(ByteArray(0))
        for (pictures in listOf(atom("covr", images), cover + cover)) {
            val original = fileType + mediaData + movie(title + pictures)
            file.writeBytes(original)

            assertThrows(IllegalArgumentException::class.java) {
                patchMp4Tags(file, LocalTagPatch(cover = ByteArray(0)))
            }
            assertArrayEquals(original, file.readBytes())

            patchMp4Tags(file, LocalTagPatch(title = "新曲名"))
            assertTrue(file.readBytes().containsAtom(pictures))
        }
    }

    @Test
    fun rejectsFragmentedMovieWithoutModifyingTheOriginalBytes() {
        val original = fileType + atom("moof", ByteArray(0)) + mediaData + movie(title)
        val file = makeFile(original)

        assertThrows(IllegalArgumentException::class.java) {
            patchMp4Tags(file, LocalTagPatch(title = "新曲名"))
        }

        assertArrayEquals(original, file.readBytes())
        assertEquals(listOf(file.name), folder.root.list()?.toList())
    }

    private fun makeFile(content: ByteArray): File = folder.newFile("song.m4a").apply { writeBytes(content) }

    private fun movie(items: ByteArray, tracks: ByteArray = ByteArray(0)): ByteArray {
        val handler = atom("hdlr", ByteArray(8) + "mdirappl".toByteArray() + ByteArray(9))
        val metadata = atom("meta", int32(0) + handler + atom("ilst", items))
        return atom("moov", tracks + atom("udta", metadata))
    }

    private fun tracksAt(offset: Int): ByteArray {
        fun track(table: ByteArray) = atom("trak", atom("mdia", atom("minf", atom("stbl", table))))
        val stco = atom("stco", int32(0) + int32(1) + int32(offset))
        val co64 = atom("co64", int32(0) + int32(1) + ByteBuffer.allocate(8).putLong(offset.toLong()).array())
        return track(stco) + track(co64)
    }

    private fun freeform(name: String, value: String): ByteArray = atom(
        "----", atom("mean", int32(0) + "com.apple.iTunes".toByteArray()) +
            atom("name", int32(0) + name.toByteArray()) + atom("data", int32(1) + int32(0) + value.toByteArray()),
    )

    private fun tag(type: String, value: String): ByteArray = tag(type, 1, value.toByteArray())

    private fun tag(type: String, detail: Int, value: ByteArray): ByteArray =
        atom(type, atom("data", int32(detail) + int32(0) + value))

    private fun atom(type: String, content: ByteArray): ByteArray =
        int32(content.size + 8) + type.toByteArray(Charsets.ISO_8859_1) + content

    private fun int32(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()

    private fun ByteArray.containsAtom(part: ByteArray): Boolean =
        toString(Charsets.ISO_8859_1).contains(part.toString(Charsets.ISO_8859_1))
}
