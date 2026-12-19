package com.leyu.melora.playback

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.EOFException
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WebDavClientTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun localPermissionIsLimitedToLanDestinations() {
        for (host in listOf("10.0.0.1", "172.16.0.1", "192.168.1.4", "169.254.1.1", "fe80::2", "fc00::2", "fd42::1")) {
            assertTrue(host, isLocalDavHost(host))
        }
        for (host in listOf("127.0.0.1", "::1", "172.32.0.1", "100.64.0.8", "2001:db8::2")) {
            assertFalse(host, isLocalDavHost(host))
        }
        assertTrue(isLocalDavHost("nas.LOCAL.") { error("授权前不能解析 mDNS") })
        val lan = InetAddress.getByName("192.168.1.2")
        val public = InetAddress.getByName("203.0.113.1")
        assertTrue(isLocalDavHost("nas.example") { arrayOf(lan) })
        assertFalse(isLocalDavHost("dav.example") { arrayOf(lan, public) })
        assertFalse(isLocalDavHost("dav.example") { throw UnknownHostException() })
    }

    @Test
    fun configurationUsesFolderAsOneEncodedPathSegment() {
        val config = WebDavConfig(" https://dav.example.test:443/base ", " 用户 ", "secret", "乐屿 +%").validated()
        assertEquals("https://dav.example.test/base/", config.server)
        assertEquals("/base/%E4%B9%90%E5%B1%BF%20+%25/", config.folderUrl().encodedPath)
        assertEquals(config.scopeKey, config.copy(password = "another password").scopeKey)
        assertFalse(config.scopeKey == config.copy(folder = "Other").scopeKey)
        assertFalse(config.toString().contains("secret"))
        assertEquals("Melora", config.copy(folder = " ").validated().folder)
        listOf("../elsewhere", "nested/dir", "..", "nested\\dir").forEach { name ->
            assertThrows(IllegalArgumentException::class.java) { config.copy(folder = name).validated() }
        }
        assertThrows(IllegalArgumentException::class.java) {
            config.copy(server = "https://old:secret@dav.example.test/base").validated()
        }
    }

    @Test
    fun probeCreatesFolderVerifiesReadAndListingAndRemovesItsFile() = runBlocking {
        DavFixture().use { dav ->
            assertNull(WebDavBackup.test(dav.config))
            assertTrue(WebDavClient(dav.config).listNames().isEmpty())
            assertEquals(
                listOf("PROPFIND", "MKCOL", "PROPFIND", "PUT", "GET", "PROPFIND", "DELETE", "PROPFIND"),
                dav.methods,
            )
        }
    }

    @Test
    fun invalidConnectionDraftReportsOneFieldErrorBeforeTestingDirectories() = runBlocking {
        DavFixture().use { dav ->
            val draft = dav.config.copy(account = "")
            assertEquals(WebDavConnectionTest("请输入 WebDAV 账号", true), WebDavBackup.testStorage(draft))
            assertTrue(dav.methods.isEmpty())
        }
    }

    @Test
    fun connectionTestChecksBothLiveDirectoriesAndReportsPartialFailure() = runBlocking {
        DavFixture().use { dav ->
            val result = WebDavBackup.testStorage(dav.config)
            assertFalse(result.failed)
            assertEquals("网络备份可用\n记录同步可用", result.message)
            assertTrue(WebDavDataFolder.entries.all { WebDavClient(dav.config, it.path).listNames().isEmpty() })
            assertEquals(2, dav.methods.count { it == "DELETE" })
        }
        DavFixture(blockedWriteFolder = WebDavDataFolder.Records.path).use { dav ->
            val result = WebDavBackup.testStorage(dav.config)
            assertTrue(result.failed)
            assertTrue(result.message.startsWith("网络备份可用\n记录同步失败"))
            assertTrue(result.message.contains("403"))
            assertTrue(WebDavClient(dav.config, WebDavDataFolder.Backups.path).listNames().isEmpty())
        }
        DavFixture().use { dav ->
            dav.listErrors = mapOf("" to 403)
            val result = WebDavBackup.testStorage(dav.config)
            assertFalse(result.failed)
            assertEquals("网络备份可用 · 旧备份目录无读取权限\n记录同步可用", result.message)
            assertEquals(2, dav.methods.count { it == "PUT" })
        }
    }

    @Test
    fun folderCreationRejectedWhenDirectoryIsStillMissing() {
        DavFixture(mkcolStatus = 405, folderExistsAfterMkcol = false).use { dav ->
            val error = assertThrows(WebDavException::class.java) {
                runBlocking { WebDavClient(dav.config).ensureFolder() }
            }
            assertEquals(405, error.status)
            assertTrue(error.message.orEmpty().contains("创建"))
            assertEquals(listOf("PROPFIND", "MKCOL", "PROPFIND"), dav.methods)
        }
    }

    @Test
    fun folderCreationConflictSucceedsWhenDirectoryNowExists() = runBlocking {
        DavFixture(mkcolStatus = 405).use { dav ->
            WebDavClient(dav.config).ensureFolder()
            assertEquals(listOf("PROPFIND", "MKCOL", "PROPFIND"), dav.methods)
        }
    }

    @Test
    fun incompleteTlsHandshakeHasItsOwnDiagnostic() {
        val error = SSLHandshakeException("TLS handshake failed").apply { initCause(EOFException()) }
        val message = webDavTlsError(error).message.orEmpty()
        assertTrue(message.contains("握手"))
        assertFalse(message.contains("证书"))
    }

    @Test
    fun certificateFailuresReportCertificateValidation() {
        val handshake = SSLHandshakeException("TLS handshake failed").apply { initCause(CertificateException()) }
        for (error in listOf(handshake, SSLPeerUnverifiedException("Peer name did not match"))) {
            assertTrue(webDavTlsError(error).message.orEmpty().contains("证书"))
        }
    }

    @Test
    fun serversWithoutStrongEtagOrConditionalWritesPassProbe() = runBlocking {
        for (etag in listOf(null, "W/\"weak\"")) {
            DavFixture(etag = etag).use { dav ->
                assertNull(WebDavBackup.test(dav.config))
                assertTrue(WebDavClient(dav.config).listNames().isEmpty())
            }
        }
    }

    @Test
    fun probeCanSucceedWhenServerDoesNotGrantDeletePermission() = runBlocking {
        DavFixture(deleteStatus = 403).use { dav ->
            val warning = WebDavBackup.test(dav.config)
            assertTrue(warning.orEmpty().contains("DELETE（HTTP 403）"))
            assertTrue(WebDavClient(dav.config).listNames().single().startsWith("melora-test-"))
        }
    }

    @Test
    fun probeReportsFailureWhenServerOmitsTheFileFromDirectoryListing() {
        DavFixture(hideProbeFiles = true).use { dav ->
            val error = assertThrows(IllegalStateException::class.java) {
                runBlocking { WebDavBackup.test(dav.config) }
            }
            assertTrue(error.message.orEmpty().contains("目录列表缺少"))
            assertEquals("DELETE", dav.methods.last())
        }
    }

    @Test
    fun directoryMissingIsAnErrorForSyncButAnEmptyBackupList() = runBlocking {
        DavFixture().use { dav ->
            val error = assertThrows(WebDavException::class.java) {
                runBlocking { WebDavClient(dav.config).listNames() }
            }
            assertEquals(404, error.status)
            assertTrue(WebDavBackup.list(dav.config).entries.isEmpty())
        }
    }

    @Test
    fun concurrentDevicesCanPublishDifferentFilesWithoutConditionalWrites() = runBlocking {
        DavFixture().use { dav ->
            val phone = WebDavClient(dav.config)
            val tablet = WebDavClient(dav.config)
            phone.ensureFolder()
            val phoneWrite = async { phone.writeFile("phone.json", "new from phone") }
            val tabletWrite = async { tablet.writeFile("tablet.json", "new from tablet") }
            phoneWrite.await()
            tabletWrite.await()
            assertEquals(setOf("phone.json", "tablet.json"), phone.listNames().toSet())
            assertEquals("new from phone", tablet.read("phone.json", 128))
            assertEquals("new from tablet", phone.read("tablet.json", 128))
        }
    }

    @Test
    fun twoDevicesConvergeAndResolveOnlyTheConflictingPlaylistFieldOverPlainWebDav() = runBlocking {
        DavFixture(deleteStatus = 403).use { dav ->
            val client = WebDavClient(dav.config)
            val backup = BackupSnapshot(BackupFileId(1680049900000, "0123abcd", UUID.randomUUID()), backupArchive())
            WebDavBackup.upload(dav.config, backup)
            val phone = SyncDevice(temporary.newFolder(), client)
            val tablet = SyncDevice(temporary.newFolder(), WebDavClient(dav.config))
            phone.data = records("原名", listOf("旧收藏"), "原有歌曲")
            assertTrue(phone.sync().isEmpty())
            assertTrue(tablet.sync().isEmpty())

            phone.data = records("通勤", listOf("旧收藏", "手机收藏"), "原有歌曲", "手机新曲")
            tablet.data = records("轻音乐", listOf("平板收藏"), "原有歌曲", "平板新曲")
            val phoneWrite = async { phone.sync() }
            val tabletWrite = async { tablet.sync() }
            phoneWrite.await()
            tabletWrite.await()

            val conflict = tablet.sync().single()
            assertEquals(setOf("通勤", "轻音乐"), setOf(conflict.localLabel, conflict.remoteLabel))
            assertTrue(tablet.sync(mapOf(conflict.key to (conflict.localLabel == "轻音乐"))).isEmpty())
            assertTrue(phone.sync().isEmpty())
            for (device in listOf(phone, tablet)) {
                val library = device.data.getJSONObject("library")
                val playlist = library.getJSONArray("playlists").getJSONObject(0)
                assertEquals("轻音乐", playlist.getString("name"))
                assertEquals(setOf("原有歌曲", "手机新曲", "平板新曲"), trackIds(playlist.getJSONArray("songs")))
                assertEquals(setOf("手机收藏", "平板收藏"), trackIds(library.getJSONArray("favorites")))
            }
            assertTrue(client.listNames().count { it.startsWith("melora-records-v2-") } >= 3)
            assertEquals(backup.id, WebDavBackup.list(dav.config).entries.single())
            assertEquals(backup.bytes, WebDavClient(dav.config, "backups").readBackup(backup.id.networkName))
            assertEquals(BackupOrigin("Fixture", "0.2.8"), WebDavBackup.readOrigin(dav.config, backup.id))
        }
    }

    @Test
    fun backupUploadCanRetryTheSameIdWithoutOverwritingOtherContent() = runBlocking {
        DavFixture().use { dav ->
            val id = BackupFileId(1680049900000, "0123abcd", UUID.randomUUID())
            val backup = BackupSnapshot(id, backupArchive("Fixture A"))
            dav.dropResponseAfterNextPut = true
            val dropped = runCatching { WebDavBackup.upload(dav.config, backup) }.exceptionOrNull()
            assertTrue(dropped is WebDavException)
            assertTrue(dropped?.message.orEmpty().contains("PUT"))
            WebDavBackup.upload(dav.config, backup)
            val error = assertThrows(IllegalStateException::class.java) {
                runBlocking { WebDavBackup.upload(dav.config, BackupSnapshot(id, backupArchive("Fixture B"))) }
            }
            assertTrue(error.message.orEmpty().contains("同名备份"))
            assertEquals(1, dav.methods.count { it == "PUT" })
            assertEquals(backup.bytes, WebDavClient(dav.config, "backups").readBackup(id.networkName))
        }
    }

    @Test
    fun truncatedBackupCannotReportSuccessAndCanRetryItsOwnBytePrefix() = runBlocking {
        DavFixture(chunkedReads = true).use { dav ->
            val id = BackupFileId(1680049900000, "0123abcd", UUID.randomUUID())
            val backup = BackupSnapshot(id, backupArchive("中文设备"))
            // 只收到压缩包前缀时，重试同名文件并按二进制读回校验。
            dav.truncateNextPutAt = backup.bytes.size / 2
            val failure = runCatching { WebDavBackup.upload(dav.config, backup) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("校验"))

            WebDavBackup.upload(dav.config, backup)
            WebDavBackup.upload(dav.config, backup)
            assertEquals(2, dav.methods.count { it == "PUT" })
            assertEquals(backup.bytes, WebDavClient(dav.config, "backups").readBackup(id.networkName))
        }
    }

    @Test
    fun backupListUsesSameOriginChildrenAndRecognizedNamesOnly() = runBlocking {
        DavFixture().use { dav ->
            val client = WebDavClient(dav.config)
            client.ensureFolder()
            val first = "melora-backup-1680049900000-0123abcd-1c2bed1a-0ef5-41af-b62e-ec6cd66f1409.json"
            val latest = "melora-backup-1680049900001-bcde1234-ccdf9dbf-2c5a-4f4c-84eb-3ff7a687df50.json"
            val unrelated = "melora-backup-1680049900002-feed1234-383bfbcb-0953-4851-ab08-3847f0b99823.json"
            client.writeFile(first, "old")
            client.writeFile(latest, "new")
            client.writeFile("records.json", "{}")
            dav.additionalResponses = davResource("https://foreign.example.test/dav/Melora/$unrelated") +
                davResource("/dav/Melora-other/$unrelated") +
                davResource("/dav/Melora/nested/$unrelated") +
                davResource("/dav/Melora/$unrelated", collection = true) +
                davResource("/dav/Melora/$unrelated", status = 404)
            val archiveId = BackupFileId(1680049900003, "abcd0123", UUID.randomUUID())
            WebDavBackup.upload(dav.config, BackupSnapshot(archiveId, backupArchive()))
            val listing = WebDavBackup.list(dav.config)
            val entries = listing.entries
            assertEquals(listOf(archiveId.networkName, latest, first), entries.map(BackupFileId::networkName))
            assertEquals(listOf("abcd0123", "bcde1234", "0123abcd"), entries.map { it.device })
            assertNull(listing.warning)
            assertEquals(setOf(first, latest, "records.json"), client.listNames().toSet())
        }
    }

    @Test
    fun archivesRemainAvailableWhenLegacyRootListingIsForbidden() = runBlocking {
        DavFixture().use { dav ->
            val id = BackupFileId(1680049900000, "0123abcd", UUID.randomUUID())
            val legacy = id.copy(createdAt = id.createdAt - 1, legacy = true)
            val bytes = backupArchive()
            WebDavBackup.upload(dav.config, BackupSnapshot(id, bytes))
            WebDavClient(dav.config).writeFile(legacy.networkName, "{}")
            dav.listErrors = mapOf("" to 403)

            val listing = WebDavBackup.list(dav.config)
            assertEquals(listOf(id), listing.entries)
            assertEquals("旧备份目录无读取权限", listing.warning)
            val saved = requireNotNull(WebDavClient(dav.config, "backups").readBackup(listing.entries.single().networkName))
            assertEquals(bytes, saved)
            assertEquals(BackupOrigin("Fixture", "0.2.8"), WebDavBackup.readOrigin(dav.config, id))
            assertTrue(decodeBackup(saved).availableSections.isNotEmpty())

            dav.listErrors = emptyMap()
            assertEquals(WebDavBackupList(listOf(id, legacy), null), WebDavBackup.list(dav.config))
        }
    }

    @Test
    fun backupListStillReportsAnInaccessibleCurrentDirectoryOrAnUnavailableLegacyServer() = runBlocking {
        DavFixture().use { dav ->
            WebDavClient(dav.config, "backups").ensureFolder()
            for ((folder, status) in listOf("backups/" to 403, "" to 503)) {
                dav.listErrors = mapOf(folder to status)
                val error = runCatching { WebDavBackup.list(dav.config) }.exceptionOrNull()
                assertEquals(status, (error as? WebDavException)?.status)
                val test = WebDavBackup.testStorage(dav.config)
                assertTrue(test.failed)
                assertTrue(test.message.startsWith("网络备份失败"))
                assertTrue(test.message.endsWith("记录同步可用"))
            }
        }
    }

    @Test
    fun backupPreviewReadsOnlyTheRequestedPrefixEvenWhenRangeIsIgnored() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val ranges = CopyOnWriteArrayList<String>()
        server.createContext("/") { exchange -> exchange.use {
            ranges += it.requestHeaders.getFirst("Range").orEmpty()
            when (it.requestURI.path.substringAfterLast('/')) {
                "partial" -> {
                    it.responseHeaders.add("Content-Range", "bytes 0-3/10")
                    it.reply(206, "0123")
                }
                "full" -> it.reply(200, "0123456789", chunked = true)
                "wrong-offset" -> {
                    it.responseHeaders.add("Content-Range", "bytes 4-7/10")
                    it.reply(206, "4567")
                }
                "unsatisfiable" -> it.reply(416)
                else -> it.reply(404)
            }
        } }
        server.start()
        try {
            val client = WebDavClient(WebDavConfig("http://127.0.0.1:${server.address.port}"))
            assertEquals("0123".encodeUtf8(), client.readPrefix("partial", 4))
            assertEquals("0123".encodeUtf8(), client.readPrefix("full", 4))
            for ((name, status) in mapOf("wrong-offset" to 206, "unsatisfiable" to 416, "missing" to 404)) {
                val failure = runCatching { client.readPrefix(name, 4) }.exceptionOrNull()
                assertTrue(failure is WebDavException)
                assertEquals(status, (failure as WebDavException).status)
            }
            assertEquals(List(5) { "bytes=0-3" }, ranges)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun backupOriginPreviewsRunOneAtATimeAndRetryUnauthorizedOnce() = runBlocking {
        val first = BackupFileId(1680049900000L, "0123abcd", UUID.randomUUID())
        val second = first.copy(uuid = UUID.randomUUID())
        val archives = mapOf(
            first.networkName to backupArchive("Phone").toByteArray(),
            second.networkName to backupArchive("Tablet").toByteArray(),
        )
        val requestedFiles = CopyOnWriteArrayList<String>()
        val requestsInFlight = AtomicInteger()
        val overlapped = AtomicBoolean()
        val firstUnauthorized = AtomicBoolean(true)
        withPreviewServer({ exchange ->
            val name = exchange.requestURI.path.substringAfterLast('/')
            requestedFiles += name
            if (requestsInFlight.incrementAndGet() > 1) overlapped.set(true)
            try {
                Thread.sleep(100)
            } finally {
                requestsInFlight.decrementAndGet()
            }
            if (name == first.networkName && firstUnauthorized.getAndSet(false)) {
                exchange.reply(401)
            } else {
                val bytes = archives.getValue(name)
                exchange.responseHeaders.set("Content-Range", "bytes 0-${bytes.size - 1}/${bytes.size}")
                exchange.replyBytes(206, bytes, chunked = false)
            }
        }) { config ->
            val origins = listOf(first, second).map { entry ->
                async { WebDavBackup.readOrigin(config, entry) }
            }.awaitAll()

            assertEquals(listOf(BackupOrigin("Phone", "0.2.8"), BackupOrigin("Tablet", "0.2.8")), origins)
            assertEquals(2, requestedFiles.count { it == first.networkName })
            assertEquals(1, requestedFiles.count { it == second.networkName })
            assertFalse(overlapped.get())
        }
    }

    @Test
    fun backupOriginPreviewSurfacesPersistentUnauthorizedAfterOneRetry() = runBlocking {
        val requests = AtomicInteger()
        withPreviewServer({ exchange ->
            requests.incrementAndGet()
            exchange.reply(401)
        }) { config ->
            val entry = BackupFileId(1680049900000L, "0123abcd", UUID.randomUUID())
            val failure = runCatching { WebDavBackup.readOrigin(config, entry) }.exceptionOrNull()
            assertTrue(failure is WebDavException)
            assertEquals(401, (failure as WebDavException).status)
            assertEquals(2, requests.get())
        }
    }

    private suspend fun withPreviewServer(
        respond: (HttpExchange) -> Unit,
        test: suspend (WebDavConfig) -> Unit,
    ) {
        val workers = Executors.newFixedThreadPool(2)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = workers
            createContext("/") { exchange -> exchange.use(respond) }
            start()
        }
        try {
            test(WebDavConfig("http://127.0.0.1:${server.address.port}", "test", "pass"))
        } finally {
            server.stop(0)
            workers.shutdownNow()
        }
    }

    @Test
    fun responseBodyLimitAppliesToChunkedReads() {
        DavFixture(chunkedReads = true).use { dav ->
            val error = assertThrows(WebDavException::class.java) {
                runBlocking {
                    val client = WebDavClient(dav.config)
                    client.ensureFolder()
                    client.writeFile("records.json", "x".repeat(129))
                    client.read("records.json", 128)
                }
            }
            assertTrue(error.message.orEmpty().contains("大小限制"))
        }
    }

    @Test
    fun redirectIsReportedWithoutFollowingTheTarget() {
        DavFixture(redirectReads = true).use { dav ->
            val error = assertThrows(WebDavException::class.java) {
                runBlocking { WebDavClient(dav.config).read("records.json", 128) }
            }
            assertEquals(307, error.status)
            assertEquals(listOf("GET"), dav.methods)
        }
    }

    private fun backupArchive(model: String = "Fixture") = encodeBackupArchive(
        BackupOrigin(model, "0.2.8"),
        1680049900000L,
        encodeBackupEntries(JSONObject().put("settings", JSONObject()).put("library", JSONObject())
            .put("playbackProgress", JSONObject()).put("scripts", JSONArray())),
    )

    private class SyncDevice(private val directory: File, client: WebDavClient) {
        private val id = UUID.randomUUID().toString()
        private val remote: RecordFiles = client
        var data = RecordSyncMerge.project(JSONObject(), JSONArray())

        suspend fun sync(choices: Map<String, Boolean> = emptyMap()): List<RecordConflict> =
            WebDavSyncLedger(directory).sync(id, remote, { data }, { expected, target, prepare, commit ->
                check(RecordSyncMerge.contentEquals(data, expected))
                prepare()
                data = target
                commit()
                true
            }, choices)
    }

    private fun records(name: String, favorites: List<String>, vararg songs: String): JSONObject {
        fun song(id: String) = JSONObject().put("source", "wy").put("songmid", id).put("name", id)
        val playlist = JSONObject().put("id", "weekly").put("name", name).put("songs", JSONArray(songs.map(::song)))
        return RecordSyncMerge.project(JSONObject().put("playlists", JSONArray(listOf(playlist)))
            .put("favorites", JSONArray(favorites.map(::song))), JSONArray())
    }

    private fun trackIds(rows: JSONArray): Set<String> =
        (0 until rows.length()).mapTo(hashSetOf()) { rows.getJSONObject(it).getString("songmid") }

    private class DavFixture(
        private val etag: String? = null,
        private val chunkedReads: Boolean = false,
        private val redirectReads: Boolean = false,
        private val mkcolStatus: Int = 201,
        private val folderExistsAfterMkcol: Boolean = true,
        private val deleteStatus: Int? = null,
        private val hideProbeFiles: Boolean = false,
        private val blockedWriteFolder: String? = null,
    ) : AutoCloseable {
        private val files = mutableMapOf<String, ByteArray>()
        private val folders = mutableSetOf<String>()
        val methods = CopyOnWriteArrayList<String>()
        @Volatile var additionalResponses = ""
        @Volatile var dropResponseAfterNextPut = false
        @Volatile var truncateNextPutAt: Int? = null
        @Volatile var listErrors: Map<String, Int> = emptyMap()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange -> exchange.use(::respond) }
            start()
        }
        val config = WebDavConfig("http://127.0.0.1:${server.address.port}/dav", "test", "pass")

        private fun respond(exchange: HttpExchange) {
            val method = exchange.requestMethod
            val path = exchange.requestURI.path
            methods += method
            if (!path.startsWith("/dav/Melora/") ||
                exchange.requestHeaders.getFirst("Authorization") != Credentials.basic("test", "pass")) {
                exchange.reply(401)
                return
            }
            val name = path.removePrefix("/dav/Melora/")
            val parent = name.substringBeforeLast('/', "").let { if (it.isEmpty()) it else "$it/" }
            if (method == "PROPFIND" && exchange.requestHeaders.getFirst("Depth") == "1") {
                listErrors[name]?.let {
                    exchange.reply(it)
                    return
                }
            }
            when (method) {
                "PROPFIND" -> {
                    if (name !in folders) {
                        exchange.reply(404)
                        return
                    }
                    val children = if (exchange.requestHeaders.getFirst("Depth") == "1") {
                        files.keys.filter { it.startsWith(name) && '/' !in it.removePrefix(name) }
                            .filterNot { hideProbeFiles && it.startsWith("melora-test-") }
                            .joinToString("") { davResource("/dav/Melora/$it") } + additionalResponses
                    } else ""
                    exchange.reply(
                        207,
                        """<d:multistatus xmlns:d="DAV:">${davResource(path, collection = true)}$children</d:multistatus>""",
                    )
                }
                "MKCOL" -> {
                    if (folderExistsAfterMkcol) folders += name
                    exchange.reply(mkcolStatus)
                }
                "GET" -> {
                    if (redirectReads) {
                        exchange.responseHeaders.add("Location", "/dav/Melora/other")
                        exchange.reply(307)
                        return
                    }
                    val file = files[name]
                    if (file == null) exchange.reply(404) else {
                        etag?.let { exchange.responseHeaders.add("ETag", it) }
                        exchange.replyBytes(200, file, chunkedReads)
                    }
                }
                "PUT" -> {
                    val previous = files[name]
                    val ifNoneMatch = exchange.requestHeaders.getFirst("If-None-Match")
                    val ifMatch = exchange.requestHeaders.getFirst("If-Match")
                    when {
                        parent !in folders -> exchange.reply(409)
                        parent.removeSuffix("/") == blockedWriteFolder -> exchange.reply(403)
                        ifNoneMatch != null || ifMatch != null -> exchange.reply(400)
                        else -> {
                            val bytes = exchange.requestBody.readBytes()
                            files[name] = truncateNextPutAt?.let { bytes.copyOf(it) } ?: bytes
                            truncateNextPutAt = null
                            if (dropResponseAfterNextPut) {
                                dropResponseAfterNextPut = false
                                return
                            }
                            exchange.reply(if (previous == null) 201 else 204)
                        }
                    }
                }
                "DELETE" -> exchange.reply(deleteStatus ?: if (files.remove(name) == null) 404 else 204)
                else -> exchange.reply(405)
            }
        }

        override fun close() = server.stop(0)
    }
}

private fun HttpExchange.reply(code: Int, text: String? = null, chunked: Boolean = false) =
    replyBytes(code, text?.toByteArray(Charsets.UTF_8), chunked)

private fun HttpExchange.replyBytes(code: Int, bytes: ByteArray?, chunked: Boolean) {
    sendResponseHeaders(code, if (chunked) 0L else bytes?.size?.toLong() ?: -1L)
    if (bytes != null) responseBody.use { it.write(bytes) }
}

private fun davResource(href: String, collection: Boolean = false, status: Int = 200): String {
    val resourceType = if (collection) "<d:collection/>" else ""
    return """
        <d:response><d:href>$href</d:href><d:propstat><d:prop><d:resourcetype>$resourceType</d:resourcetype></d:prop>
        <d:status>HTTP/1.1 $status Test</d:status></d:propstat></d:response>
    """.trimIndent()
}
