package com.leyu.melora.playback

import com.leyu.melora.playback.sdk.OnlineSong
import com.leyu.melora.playback.sdk.PlaylistImportLink
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupArchiveTest {
    private val origin = BackupOrigin("测试手机", "0.2.8")
    private val createdAt = 1796000000000L
    private val root = JSONObject()
        .put("settings", JSONObject().put("showExitButton", false))
        .put("library", JSONObject().put("searchHistory", JSONArray().put("测试")))
        .put("playbackProgress", JSONObject().put("kw_fixture", 12_345))
        .put("scripts", JSONArray().put(JSONObject().put("fileName", "fixture.js")
            .put("code", "// example").put("originUrl", "https://example.test/source.js").put("enabled", false)))

    @Test
    fun archiveDoesNotReuseAnExcludedSourceIdWhenAChapterHasNoFreeAlias() {
        val removed = UserLibrary.UserPlaylist(
            "removed", "来源歌单", emptyList(),
            importSource = PlaylistImportLink.parse("https://www.kuwo.cn/playlist/101"),
            lastSyncedUids = setOf("kw_123"), excludedImportedUids = setOf("kw_123"),
        )
        val chapter = OnlineSong(JSONObject().put("source", "kw").put("songmid", "123")
            .put("albumId", "11").put("isBookChapter", true))
        val manual = UserLibrary.UserPlaylist(
            "manual", "本地添加章节", listOf(chapter),
            importSource = PlaylistImportLink.parse("https://www.kuwo.cn/playlist/102"),
            locallyAddedUids = setOf(chapter.uid),
        )
        val alternateMusic = JSONObject().put("source", "kw").put("songmid", "MUSIC_123")
        val library = JSONObject().put("playlists", JSONArray(listOf(removed.toJson(), manual.toJson())))
            .put("favorites", JSONArray().put(alternateMusic))
        val ids = PortableChapterIds().apply { reserveLibrary(library) }
        assertEquals(CHAPTER_CONFLICT, assertThrows(IllegalArgumentException::class.java) {
            ids.project(library)
        }.message)
        assertEquals("kw_123", chapter.uid)
    }

    @Test
    fun sevenDocumentsRoundTripAndManifestCanBePreviewedFromTheFirstBytes() {
        val archive = archive()
        val entries = zipEntries(archive)
        assertEquals(
            setOf("manifest.json", "settings.json", "favorites.json", "playlists.json", "recent-plays.json",
                "search-history.json", "playback-progress.json", "sources.json"),
            entries.keys,
        )
        assertEquals("manifest.json", entries.keys.first())
        val manifest = JSONObject(entries.getValue("manifest.json").utf8())
        assertEquals(2, manifest.getInt("version"))
        assertEquals(entries.keys - "manifest.json", manifest.getJSONObject("sha256").keys().asSequence().toSet())
        assertEquals(origin, readBackupFileOrigin(archive.substring(0, 600)))
        val restored = decodeBackup(archive)
        assertEquals(BackupSection.entries.toSet(), restored.availableSections)
        assertFalse(restored.settings!!.getBoolean("showExitButton"))
        assertEquals("测试", JSONObject(restored.library!!).getJSONArray("searchHistory").getString(0))
        assertEquals(12_345L, restored.playbackProgress!!["kw_fixture"])
        assertEquals(BackupScript("fixture.js", "// example", false, "https://example.test/source.js"), restored.scripts!!.single())
    }

    @Test
    fun legacyJsonAndItsOriginRemainReadable() {
        val legacy = """{"backupOrigin":${origin.toJson()},"version":1,"scripts":${root.getJSONArray("scripts")}}""".encodeUtf8()
        assertEquals(origin, readBackupFileOrigin(legacy))
        val restored = decodeBackup(legacy)
        assertEquals("fixture.js", restored.scripts!!.single().fileName)
        assertEquals(setOf(BackupSection.SOURCES), restored.availableSections)
    }

    @Test
    fun oldZipOffersCategoriesBasedOnItsLibraryFields() {
        val files = linkedMapOf(
            "settings.json" to root.getJSONObject("settings").toString().encodeUtf8(),
            "library.json" to root.getJSONObject("library").toString().encodeUtf8(),
            "playback-progress.json" to root.getJSONObject("playbackProgress").toString().encodeUtf8(),
            "sources.json" to root.getJSONArray("scripts").toString().encodeUtf8(),
        )
        val manifest = JSONObject().put(BACKUP_ORIGIN_KEY, origin.toJson()).put("version", 1)
            .put("sha256", JSONObject(files.mapValues { (_, bytes) -> bytes.sha256().hex() }))
        val oldZip = zip(mapOf("manifest.json" to manifest.toString().encodeUtf8()) + files)
        val restored = decodeBackup(oldZip)

        assertEquals(origin, readBackupFileOrigin(oldZip))
        assertEquals(
            setOf(BackupSection.SETTINGS, BackupSection.SEARCH_HISTORY, BackupSection.PLAYBACK_PROGRESS, BackupSection.SOURCES),
            restored.availableSections,
        )
        assertEquals(root.getJSONObject("library").toString(), restored.library)
    }

    @Test
    fun selectiveZipOmitsUnselectedDataAndCanRestoreAnEmptySelectedCategory() {
        val selected = setOf(BackupSection.FAVORITES)
        val archive = archive(selected)
        val entries = zipEntries(archive)
        assertEquals(setOf("manifest.json", "favorites.json"), entries.keys)
        assertEquals("{}", entries.getValue("favorites.json").utf8())
        val restored = decodeBackup(archive)
        assertEquals(selected, restored.availableSections)
        assertEquals("{}", restored.library)
        assertNull(restored.settings)
        assertNull(restored.playbackProgress)
        assertNull(restored.scripts)

        val archiveWithoutLibrary = archive(setOf(BackupSection.SOURCES))
        assertNull(decodeBackup(archiveWithoutLibrary).library)
    }

    @Test
    fun declaredMissingFilesAndFilesOutsideTheManifestAreRejected() {
        val entries = zipEntries(archive(setOf(BackupSection.SETTINGS, BackupSection.SOURCES)))
        val missing = assertThrows(IllegalArgumentException::class.java) {
            decodeBackup(zip(entries - "sources.json"))
        }
        assertEquals("备份缺少清单中的数据文件", missing.message)

        val extra = assertThrows(IllegalArgumentException::class.java) {
            decodeBackup(zip(entries + ("search-history.json" to "{}".encodeUtf8())))
        }
        assertEquals("备份包含清单外的文件 · search-history.json", extra.message)
    }

    @Test
    fun refusesAnIncompleteZipOrAnEditedSectionWithAValidZipCrc() {
        val archive = archive()
        assertThrows(IllegalArgumentException::class.java) { decodeBackup(archive.substring(0, archive.size - 1)) }

        val edited = zipEntries(archive) + ("settings.json" to "{}".encodeUtf8())
        val error = assertThrows(IllegalArgumentException::class.java) { decodeBackup(zip(edited)) }
        assertEquals("备份文件校验失败 · settings.json", error.message)
    }

    @Test
    fun rejectsCrossCategoryFieldsAndTrailingSourceDataEvenWithMatchingFingerprints() {
        val archive = archive(setOf(BackupSection.FAVORITES, BackupSection.SOURCES))
        val entries = zipEntries(archive)
        fun rewrite(name: String, text: String): ByteString {
            val edited = text.encodeUtf8()
            val manifest = JSONObject(entries.getValue("manifest.json").utf8())
            manifest.getJSONObject("sha256").put(name, edited.sha256().hex())
            return zip(entries + mapOf("manifest.json" to manifest.toString().encodeUtf8(), name to edited))
        }

        val wrongCategory = assertThrows(IllegalArgumentException::class.java) {
            decodeBackup(rewrite("favorites.json", """{"searchHistory":["hidden"]}"""))
        }
        assertEquals("备份文件包含其它类别的数据 · favorites.json", wrongCategory.message)
        val malformedSources = assertThrows(IllegalArgumentException::class.java) {
            decodeBackup(rewrite("sources.json", """[],"trailing":true"""))
        }
        assertEquals("备份必须为完整JSON文档", malformedSources.message)
    }

    @Test
    fun sectionBytesKeepTheOriginalSnapshotAfterTheSourceChanges() {
        val entries = encodeBackupEntries(root, setOf(BackupSection.SEARCH_HISTORY))
        root.getJSONObject("library").getJSONArray("searchHistory").put(0, "new search")
        val backup = decodeBackup(encodeBackupArchive(origin, createdAt, entries))
        assertEquals("测试", JSONObject(backup.library!!).getJSONArray("searchHistory").getString(0))
    }

    @Test
    fun separatelyEncodedLibrarySectionsShareTheStructureLimit() {
        val metadata = JSONArray(java.util.Collections.nCopies(MATERIALIZED_LIBRARY_STRUCTURE_TOKENS / 2, 0))
        val song = JSONObject().put("source", "kw").put("songmid", "fixture").put("extra", metadata)
        val library = JSONObject().put("favorites", JSONArray().put(song)).put("recents", JSONArray().put(song))
        val payload = JSONObject().put("library", library)
        val favorites = setOf(BackupSection.FAVORITES)
        assertEquals(setOf("favorites.json"), encodeBackupEntries(payload, favorites).keys)
        val error = assertThrows(IllegalArgumentException::class.java) {
            encodeBackupEntries(payload, favorites + BackupSection.RECENT_PLAYS)
        }
        assertEquals("备份JSON结构条目过多", error.message)
        val sections = encodeBackupEntries(payload, favorites) +
            encodeBackupEntries(payload, setOf(BackupSection.RECENT_PLAYS))
        val oversizedArchive = encodeBackupArchive(origin, createdAt, sections)
        assertThrows(BackupJsonStructureLimit::class.java) { decodeBackup(oversizedArchive) }
    }

    private fun archive(sections: Set<BackupSection> = BackupSection.entries.toSet()) =
        encodeBackupArchive(origin, createdAt, encodeBackupEntries(root, sections))

    private fun zipEntries(archive: ByteString): Map<String, ByteString> =
        ZipInputStream(archive.toByteArray().inputStream()).use { source ->
            buildMap {
                while (true) put(source.nextEntry?.name ?: break, source.readBytes().toByteString())
            }
        }

    private fun zip(entries: Map<String, ByteString>): ByteString {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                bytes.write(zip)
                zip.closeEntry()
            }
        }
        return output.toByteArray().toByteString()
    }
}
