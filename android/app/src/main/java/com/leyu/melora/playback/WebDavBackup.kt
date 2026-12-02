package com.leyu.melora.playback

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal object WebDavBackup {
    private const val PROBE_LIMIT = 1024
    private val previewLock = Mutex()

    /** 返回清理提示。写入、回读或列举失败会抛出对应的错误。 */
    suspend fun test(config: WebDavConfig, childFolder: String? = null): String? {
        val client = WebDavClient(config, childFolder)
        client.ensureFolder()
        val id = UUID.randomUUID()
        val name = "melora-test-$id.json"
        val document = """{"test":"$id"}"""
        var created = false
        val cleanupWarning: String?
        try {
            client.writeFile(name, document)
            created = true
            check(client.read(name, PROBE_LIMIT) == document) { "WebDAV 无法完整读回测试文件" }
            check(name in client.listNames()) { "WebDAV 目录列表缺少已写入的测试文件" }
        } finally {
            cleanupWarning = withContext(NonCancellable) {
                try {
                    val cleaned = withTimeoutOrNull(5_000) {
                        // 写入响应可能丢失，此时完整读回才能确认文件由本次测试创建。
                        if (created || client.read(name, PROBE_LIMIT) == document) client.deleteFile(name)
                        true
                    }
                    if (cleaned == null) "测试文件未清理 · 删除请求超时" else null
                } catch (error: WebDavException) {
                    "测试文件未清理 · ${error.message}"
                }
            }
        }
        return cleanupWarning
    }

    suspend fun list(config: WebDavConfig): List<BackupFileId> {
        val archives = WebDavClient(config, "backups").availableNames()
            .mapNotNull(BackupFileId::parseNetworkName).filterNot { it.legacy }
        val legacy = WebDavClient(config).availableNames()
            .mapNotNull(BackupFileId::parseNetworkName).filter { it.legacy }
        return (archives + legacy).sortedByDescending(BackupFileId::createdAt)
    }

    private suspend fun WebDavClient.availableNames(): List<String> = try {
        listNames()
    } catch (error: WebDavException) {
        if (error.status != 404) throw error
        emptyList()
    }

    private fun client(config: WebDavConfig, id: BackupFileId) =
        WebDavClient(config, if (id.legacy) null else "backups")

    suspend fun readOrigin(config: WebDavConfig, entry: BackupFileId): BackupOrigin? {
        val client = client(config, entry)
        // 部分 WebDAV 服务在同时读取多个预览时会偶发返回 401。
        suspend fun prefix() = previewLock.withLock {
            client.readPrefix(entry.networkName, BACKUP_ORIGIN_PREFIX_BYTES)
        }
        val bytes = try {
            prefix()
        } catch (error: WebDavException) {
            when (error.status) {
                null -> if (error.cause is javax.net.ssl.SSLException) throw error
                401, 408, 500, 502, 503, 504 -> Unit
                else -> throw error
            }
            delay(250)
            prefix()
        }
        return readBackupFileOrigin(bytes)
    }

    suspend fun upload(config: WebDavConfig, snapshot: BackupSnapshot) = client(config, snapshot.id).run {
        ensureFolder()
        saveBackup(snapshot.id.networkName, snapshot.bytes)
    }

    suspend fun restore(context: Context, config: WebDavConfig, entry: BackupFileId): String {
        val backup = client(config, entry).readBackup(entry.networkName)
            ?: throw WebDavException("WebDAV 备份文件已不存在")
        return BackupManager.restore(context, backup)
    }
}
