package com.leyu.melora.playback

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.encodeUtf8
import okio.buffer
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebDavSyncInstrumentedTest {
    @Test
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.CINNAMON_BUN)
    fun revokedLanPermissionRetainsSyncConsentAndDoesNotReportSuccess() = runBlocking<Unit> {
        withSyncFixture { context ->
            val config = WebDavSync.saveConfig(context, WebDavConfig("https://nas.local/"))
            context.lanPermission = PackageManager.PERMISSION_GRANTED
            assertFalse(config.needsLocalPermission(context))
            WebDavConfigStore.setEnabledScope(context, config.scopeKey)
            context.lanPermission = PackageManager.PERMISSION_DENIED
            assertFalse(WebDavSync.syncNow(context))
            assertTrue(WebDavSync.status.value, WebDavSync.status.value.contains(WEB_DAV_PERMISSION_HINT))
            assertTrue(WebDavSync.enabled.value)
            assertEquals(config.scopeKey, WebDavConfigStore.enabledScope(context))
            assertFalse(WebDavConfig("https://127.0.0.1").needsLocalPermission(context))
            assertFalse(WebDavConfig("https://203.0.113.1").needsLocalPermission(context))
            WebDavSync.setEnabled(context, false)
            val failure = runCatching { WebDavSync.setEnabled(context, true) }.exceptionOrNull()
            assertEquals(WEB_DAV_PERMISSION_HINT, failure?.message)
            assertFalse(WebDavSync.enabled.value)
        }
    }

    @Test
    fun interruptedTargetSwitchCannotResumeThePreviouslyEnabledDestination() = runBlocking<Unit> {
        withSyncFixture { context ->
            LoopbackDav().use { dav ->
                val original = WebDavSync.saveConfig(context, dav.config)
                val replacement = original.copy(folder = "Other folder")
                // 模拟旧版应用保存新连接后，在撤销旧同步授权之前退出。
                WebDavConfigStore.save(context, replacement)
                val legacy = context.useLegacyConfig()
                assertTrue(context.syncPrefs.edit().putString("enabled-scope", original.scopeKey).commit())

                assertTrue(WebDavSync.status.value, WebDavSync.syncNow(context))
                assertFalse(WebDavSync.enabled.value)
                assertNull(context.syncPrefs.getString("enabled-scope", null))
                assertFalse(legacy.exists())
                WebDavSync.saveConfig(context, original)
                assertFalse(WebDavSync.enabled.value)
                assertTrue(WebDavSync.syncNow(context))
            }
        }
    }

    @Test
    fun failedSwitchCommitLeavesTheOriginalConfigurationAndConsent() = runBlocking<Unit> {
        withSyncFixture { context ->
            LoopbackDav().use { dav ->
                val original = WebDavSync.saveConfig(context, dav.config)
                assertTrue(context.syncPrefs.edit().putString("enabled-scope", original.scopeKey).commit())
                assertTrue(WebDavSync.syncNow(context))
                val previous = context.syncPrefs.all
                val replacement = original.copy(folder = "Other folder")
                for (failures in 1..2) {
                    context.rejectedCommitsRemaining = failures
                    val error = requireNotNull(runCatching { WebDavSync.saveConfig(context, replacement) }.exceptionOrNull())
                    assertEquals("无法在本机保存 WebDAV 配置", error.message)
                    assertEquals("无法保存 WebDAV 设置", error.cause?.message)
                    assertEquals(failures == 2, error.cause?.cause != null)
                    assertEquals(0, context.rejectedCommitsRemaining)
                    assertEquals(previous, context.syncPrefs.all)
                    assertEquals(original, WebDavConfigStore.load(context))
                    assertTrue(WebDavSync.enabled.value)
                }
            }
        }
    }

    @Test
    fun legacyConsentSurvivesMigrationAndChangingOnlyThePassword() = runBlocking<Unit> {
        withSyncFixture { context ->
            LoopbackDav().use { dav ->
                val config = WebDavSync.saveConfig(context, dav.config.copy(account = "listener", password = "first"))
                assertTrue(context.syncPrefs.edit().putString("enabled-scope", config.scopeKey).commit())
                val legacy = context.useLegacyConfig()

                assertTrue(WebDavSync.syncNow(context))
                assertFalse(legacy.exists())
                val rotated = WebDavSync.saveConfig(context, config.copy(password = "second"))
                assertEquals(rotated, WebDavConfigStore.load(context))
                assertEquals(config.scopeKey, context.syncPrefs.getString("enabled-scope", null))
                assertTrue(WebDavSync.enabled.value)
                assertTrue(WebDavSync.syncNow(context))
            }
        }
    }

    @Test
    fun unreadableCredentialsPreserveRetryAndAllowExplicitDisable() = runBlocking<Unit> {
        withSyncFixture { context ->
            LoopbackDav().use { dav ->
                val config = WebDavSync.saveConfig(context, dav.config)
                assertTrue(context.syncPrefs.edit().putString("enabled-scope", config.scopeKey).commit())
                assertTrue(WebDavSync.syncNow(context))
                val encrypted = requireNotNull(context.syncPrefs.getString("encrypted-config", null))
                context.replaceEncryptedConfig("unreadable")

                assertFalse(WebDavSync.syncNow(context))
                assertTrue(WebDavSync.enabled.value)
                assertEquals(config.scopeKey, context.syncPrefs.getString("enabled-scope", null))
                context.replaceEncryptedConfig(encrypted)
                assertTrue(WebDavSync.syncNow(context))

                context.replaceEncryptedConfig("unreadable")
                WebDavSync.setEnabled(context, false)
                assertFalse(WebDavSync.enabled.value)
                assertEquals("unreadable", context.syncPrefs.getString("encrypted-config", null))
                context.replaceEncryptedConfig(encrypted)
                assertTrue(WebDavSync.syncNow(context))
                assertFalse(WebDavSync.enabled.value)
            }
        }
    }

    @Test
    fun recordDirectoryWithoutWritePermissionDoesNotEnableSync() = runBlocking {
        withSyncFixture { context ->
            LoopbackDav().use { dav ->
                dav.forbidRecordWrites = true
                WebDavSync.saveConfig(context, dav.config)
                val failure = runCatching { WebDavSync.setEnabled(context, true) }.exceptionOrNull()
                assertEquals(403, (failure as? WebDavException)?.status)
                assertFalse(WebDavSync.enabled.value)
                assertNull(WebDavConfigStore.enabledScope(context))
            }
        }
    }

    @Test
    fun noEtagServerCanEnableUploadMergeAndDisableRecordSync() = runBlocking {
        withSyncFixture { context ->
            LoopbackDav().use { dav ->
                val config = WebDavSync.saveConfig(context, dav.config)
                val root = WebDavClient(config)
                val client = WebDavClient(config, childFolder = "records")
                UserLibrary.replaceFromBackup(library("phone-only").toString())
                WebDavSync.setEnabled(context, true)
                assertTrue(WebDavSync.enabled.value)
                val uploaded = WebDavSync.syncNow(context)
                assertTrue(WebDavSync.status.value, uploaded)

                val phoneFile = client.listNames().single()
                assertTrue(root.listNames().isEmpty())
                val phone = RecordReplica.decode(phoneFile, requireNotNull(client.read(phoneFile, MAX_BACKUP_BYTES)))
                assertTrue(RecordKey("favorites", "kw_phone-only") in phone.edits)

                var tablet = RecordSyncMerge.project(library("tablet-only"), JSONArray())
                WebDavSyncLedger(File(context.noBackupFilesDir, "tablet")).sync(
                    UUID.randomUUID().toString(), root, capture = { tablet },
                    apply = { _, after, prepare, commit ->
                        prepare()
                        tablet = after
                        commit()
                        true
                    },
                )
                val merged = WebDavSync.syncNow(context)
                assertTrue(WebDavSync.status.value, merged)
                assertTrue(client.listNames().contains(root.listNames().single()))
                assertEquals(setOf("kw_phone-only", "kw_tablet-only"), UserLibrary.favoriteUids.value)
                UserLibrary.reloadAfterRestore()
                assertEquals(setOf("kw_phone-only", "kw_tablet-only"), UserLibrary.favoriteUids.value)

                WebDavSync.setEnabled(context, false)
                assertFalse(WebDavSync.enabled.value)
                val filenames = client.listNames()
                UserLibrary.replaceFromBackup(library("only-after-disable").toString())
                assertTrue(WebDavSync.syncNow(context))
                assertEquals(filenames, client.listNames())
            }
        }
    }

    @Test
    fun damagedLibraryCannotPublishDeletesAfterOfflineWritesAndRestart() = runBlocking<Unit> {
        withSyncFixture { context ->
            LoopbackDav().use { dav ->
                val config = WebDavSync.saveConfig(context, dav.config)
                val remote = WebDavClient(config, childFolder = "records")
                val tablet = WebDavSyncLedger(File(context.noBackupFilesDir, "tablet"))
                val id = UUID.randomUUID().toString()
                var data = recordDocument()
                suspend fun syncBoth() {
                    assertTrue(WebDavSync.status.value, WebDavSync.syncNow(context))
                    assertTrue(WebDavSync.conflicts.value.isEmpty())
                    tablet.sync(id, remote, { data }, { _, next, prepare, commit ->
                        prepare()
                        data = next
                        commit()
                        true
                    })
                }
                UserLibrary.replaceFromBackup("{}")
                val library = library("saved").put("playlists", JSONArray().put(
                    JSONObject().put("id", "list").put("name", "我的歌单").put("songs", JSONArray()),
                ))
                UserLibrary.replaceFromBackup(library.toString())
                WebDavConfigStore.setEnabledScope(context, config.scopeKey)
                syncBoth()
                val expected = data
                assertEquals(1, expected.getJSONObject("library").getJSONArray("playlists").length())
                val primary = File(context.filesDir, LibraryDatabase.NAME)
                val backup = libraryBackup(primary)
                assertTrue(UserLibrary.decode(readLibraryFixture(backup)).favorites.isEmpty())
                for (damageBackup in listOf(false, true)) {
                    val previousRecovery = UserLibrary.recoveryId
                    val active = physicalLibraryFile(primary)
                    if (damageBackup) physicalLibraryFile(backup).writeText("damaged backup")
                    active.writeText("damaged database")
                    UserLibrary.reloadAfterRestore()
                    val recovery = requireNotNull(UserLibrary.recoveryId)
                    assertTrue(recovery != previousRecovery)
                    assertTrue(UserLibrary.favorites.value.isEmpty())
                    UserLibrary.addSearchKeyword("offline-$damageBackup")
                    UserLibrary.reloadAfterRestore()
                    assertEquals(recovery, UserLibrary.recoveryId)
                    syncBoth()
                    assertTrue(data.toString(), RecordSyncMerge.contentEquals(expected, data))
                    assertEquals(setOf("kw_saved"), UserLibrary.favoriteUids.value)
                    assertEquals("offline-$damageBackup", UserLibrary.searchHistory.value.first())
                }
                // 正常重启后的主动删除必须仍然同步。
                UserLibrary.reloadAfterRestore()
                UserLibrary.setFavorites(UserLibrary.favorites.value, false)
                syncBoth()
                assertEquals(0, data.getJSONObject("library").getJSONArray("favorites").length())
            }
        }
    }

    @Test
    fun syncedCategoryRemovalKeepsOtherHistoryAcrossReloadAndReplay() = runBlocking<Unit> {
        withSyncFixture { context ->
            LoopbackDav().use { dav ->
                WebDavSync.saveConfig(context, dav.config)
                fun track(id: String, chapter: Boolean) = JSONObject().put("source", "kw")
                    .put("songmid", id).put("isBookChapter", chapter).put("playedAt", 100L)
                val song = track("song", false)
                val rows = JSONArray().put(song).put(track("program", true))
                UserLibrary.replaceFromBackup(JSONObject().put("recents", rows).toString())
                for (kind in listOf("book", "playlist")) {
                    UserLibrary.markContainerPlayed(UserLibrary.PlayContainer(kind, kind, kind, null, "kw", kind))
                }
                WebDavSync.setEnabled(context, true)
                fun checkOtherHistory() {
                    assertEquals("program", UserLibrary.recents.value.single().songmid)
                    assertEquals(setOf("book", "playlist"), UserLibrary.recentContainers.value.map { it.kind }.toSet())
                }
                assertTrue(WebDavSync.status.value, WebDavSync.syncNow(context))
                UserLibrary.clearRecents(RecentCategory.SONGS)
                repeat(2) {
                    UserLibrary.reloadAfterRestore()
                    assertTrue(WebDavSync.status.value, WebDavSync.syncNow(context))
                    checkOtherHistory()
                }
                UserLibrary.markPlayed(com.leyu.melora.playback.sdk.OnlineSong(song))
                assertTrue(WebDavSync.status.value, WebDavSync.syncNow(context))
                assertEquals(listOf("song", "program"), UserLibrary.recents.value.map { it.songmid })
            }
        }
    }

    @Test
    fun restoringHistoryReportsThatSyncedClearCanStillRemoveIt() = runBlocking<Unit> {
        withSyncFixture { context ->
            LoopbackDav().use { dav ->
                WebDavSync.saveConfig(context, dav.config)
                val oldHistory = JSONObject().put("recents", JSONArray().put(
                    JSONObject().put("source", "kw").put("songmid", "before-clear").put("name", "清空前")
                        .put("playedAt", 100L),
                ))
                val backup = JSONObject().put("library", oldHistory).toString().encodeUtf8()
                UserLibrary.replaceFromBackup(oldHistory.toString())
                WebDavSync.setEnabled(context, true)
                assertTrue(WebDavSync.status.value, WebDavSync.syncNow(context))
                UserLibrary.clearRecents()
                assertTrue(WebDavSync.status.value, WebDavSync.syncNow(context))

                val restored = BackupManager.restore(context, backup)
                assertTrue(restored, restored.contains("最近播放已写入本机"))
                assertTrue(restored, restored.contains("可能在下次同步时被移除"))
                assertEquals("kw_before-clear", UserLibrary.recents.value.single().uid)
                assertTrue(WebDavSync.status.value, WebDavSync.syncNow(context))
                assertTrue(UserLibrary.recents.value.isEmpty())

                WebDavSync.setEnabled(context, false)
                assertEquals("已恢复最近播放。", BackupManager.restore(context, backup))
                assertEquals("kw_before-clear", UserLibrary.recents.value.single().uid)
            }
        }
    }

    private fun library(id: String) = JSONObject().put("favorites", JSONArray().put(
        JSONObject().put("source", "kw").put("songmid", id).put("name", id),
    ))

    private suspend fun withSyncFixture(block: suspend (SyncFixtureContext) -> Unit) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = Files.createTempDirectory(app.cacheDir.toPath(), "webdav-sync-").toFile()
        val context = SyncFixtureContext(app, storage)
        try {
            UserLibrary.enqueueWrite {}.await()
            bindLibraryDatabase(File(storage, LibraryDatabase.NAME)).use {
                try {
                    block(context)
                } finally {
                    context.rejectedCommitsRemaining = 0
                    try {
                        WebDavSync.setEnabled(context, false)
                    } finally {
                        UserLibrary.enqueueWrite {}.await()
                    }
                }
            }
        } finally {
            context.clean()
        }
    }

    private class SyncFixtureContext(base: Context, private val root: File) : ContextWrapper(base) {
        private val preferenceNames = ConcurrentHashMap.newKeySet<String>()
        var rejectedCommitsRemaining = 0
        var lanPermission: Int? = null
        override fun checkSelfPermission(permission: String): Int {
            if (permission == Manifest.permission.ACCESS_LOCAL_NETWORK) lanPermission?.let { return it }
            return super.checkSelfPermission(permission)
        }
        val syncPrefs get() = getSharedPreferences("webdav-sync", Context.MODE_PRIVATE)
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = root
        override fun getNoBackupFilesDir() = root
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val prefs = super.getSharedPreferences("${root.name}.$name".also(preferenceNames::add), mode)
            if (name != "webdav-sync") return prefs
            return object : SharedPreferences by prefs {
                override fun edit(): SharedPreferences.Editor {
                    val editor = prefs.edit()
                    return object : SharedPreferences.Editor by editor {
                        override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                            editor.putString(key, value)
                            return this
                        }

                        override fun commit(): Boolean {
                            if (rejectedCommitsRemaining == 0) return editor.commit()
                            rejectedCommitsRemaining--
                            // Android 写盘失败时也可能已更新进程内可读的偏好值。
                            editor.apply()
                            return false
                        }
                    }
                }
            }
        }

        fun useLegacyConfig(): File = File(root, "webdav-config.json").apply {
            writeText(requireNotNull(syncPrefs.getString("encrypted-config", null)))
            assertTrue(syncPrefs.edit().remove("encrypted-config").commit())
        }

        fun replaceEncryptedConfig(value: String) {
            assertTrue(syncPrefs.edit().putString("encrypted-config", value).commit())
        }

        fun clean() {
            preferenceNames.forEach(baseContext::deleteSharedPreferences)
            root.deleteRecursively()
        }
    }

    private class LoopbackDav : Closeable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val files = linkedMapOf<String, String>()
        val config = WebDavConfig("http://127.0.0.1:${server.localPort}/")
        private val directory = config.validated().folderUrl().encodedPath
        private val recordsDirectory = directory + "records/"
        private var recordsCreated = false
        @Volatile var forbidRecordWrites = false
        private val worker = thread(name = "webdav-test-loopback", isDaemon = true) {
            try {
                while (!server.isClosed) server.accept().use(::serve)
            } catch (error: SocketException) {
                if (!server.isClosed) throw error
            }
        }

        private fun serve(socket: Socket) {
            socket.soTimeout = 5_000
            val input = socket.getInputStream().source().buffer()
            val (method, path) = input.readUtf8LineStrict().split(' ')
            val headers = generateSequence(input::readUtf8Line).takeWhile { it.isNotEmpty() }
                .associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            val body = input.readUtf8(headers["content-length"]?.toLong() ?: 0)
            val (status, text) = when {
                headers.keys.any { it == "if-match" || it == "if-none-match" } -> 412 to ""
                path == directory && method == "PROPFIND" -> 207 to listing(directory, headers["depth"] == "1")
                path == recordsDirectory && method == "MKCOL" -> {
                    if (recordsCreated) 405 to "" else {
                        recordsCreated = true
                        201 to ""
                    }
                }
                path.startsWith(recordsDirectory) && !recordsCreated -> 404 to ""
                path == recordsDirectory && method == "PROPFIND" -> 207 to listing(recordsDirectory, headers["depth"] == "1")
                !path.startsWith(directory) -> 404 to ""
                method == "GET" -> files[path]?.let { 200 to it } ?: (404 to "")
                method == "PUT" && path.startsWith(recordsDirectory) && forbidRecordWrites -> 403 to ""
                method == "PUT" -> { files[path] = body; 201 to "" }
                method == "DELETE" -> { files.remove(path); 204 to "" }
                else -> 405 to ""
            }
            val bytes = text.toByteArray(Charsets.UTF_8)
            socket.getOutputStream().apply {
                write("HTTP/1.1 $status WebDAV\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                write(bytes)
                flush()
            }
        }

        private fun listing(folder: String, includeFiles: Boolean) = buildString {
            fun resource(path: String, collection: String) {
                append("<response><href>$path</href><propstat><prop><resourcetype>$collection</resourcetype></prop>")
                append("<status>HTTP/1.1 200 OK</status></propstat></response>")
            }
            append("<multistatus xmlns=\"DAV:\">")
            resource(folder, "<collection/>")
            if (includeFiles) {
                if (folder == directory && recordsCreated) resource(recordsDirectory, "<collection/>")
                for (path in files.keys.filter { it.substringBeforeLast('/') + "/" == folder }) resource(path, "")
            }
            append("</multistatus>")
        }

        override fun close() {
            server.close()
            worker.join(5_000)
        }
    }
}
