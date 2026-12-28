package com.leyu.melora.playback

import com.leyu.melora.playback.lx.backupScriptId
import com.leyu.melora.playback.lx.LxSourceUrlPolicy
import com.leyu.melora.playback.sdk.OnlineSong
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.CodingErrorAction
import okio.Buffer
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal const val MAX_BACKUP_BYTES = 16 * 1024 * 1024
internal const val MATERIALIZED_LIBRARY_STRUCTURE_TOKENS = 2_000_000
internal const val MAX_SCRIPT_BYTES = 4 * 1024 * 1024
internal const val MAX_LIBRARY_TIMESTAMP = 253402300799999L
private const val MAX_ITEMS = 50_000
private const val MAX_STRUCTURE_TOKENS = 500_000
internal data class BackupScript(
    val fileName: String,
    val code: String,
    val enabled: Boolean,
    val originUrl: String? = null,
)
internal data class ParsedBackup(
    val settings: JSONObject?,
    val library: String?,
    val scripts: List<BackupScript>?,
    val playbackProgress: Map<String, Any>?,
    val availableSections: Set<BackupSection>,
)

/** 不信任provider报告的长度：实际读取计数有上限，取消检查覆盖每个块。 */
internal fun InputStream.readBackupBytes(limit: Int = MAX_BACKUP_BYTES, checkCancelled: () -> Unit = {}): ByteString {
    val output = Buffer()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        checkCancelled()
        val remaining = (limit - output.size).toInt()
        val count = read(buffer, 0, minOf(buffer.size, remaining + 1))
        if (count < 0) return output.readByteString()
        require(count <= remaining) { "备份超过大小限制（${limit / 1024 / 1024} MiB）" }
        output.write(buffer, 0, count)
    }
}

internal fun InputStream.readBackupText(limit: Int = MAX_BACKUP_BYTES, checkCancelled: () -> Unit = {}): String =
    Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(readBackupBytes(limit, checkCancelled).asByteBuffer()).toString()

internal fun backupObject(text: String, budget: BackupJsonStructureBudget = BackupJsonStructureBudget()): JSONObject =
    requireNotNull(backupJson(text, budget) as? JSONObject) { "备份必须为完整JSON对象" }

internal fun backupArray(text: String, budget: BackupJsonStructureBudget = BackupJsonStructureBudget()): JSONArray =
    requireNotNull(backupJson(text, budget) as? JSONArray) { "备份必须为完整JSON数组" }

private fun backupJson(text: String, budget: BackupJsonStructureBudget = BackupJsonStructureBudget()): Any {
    require(text.length <= MAX_BACKUP_BYTES && text.toByteArray(Charsets.UTF_8).size <= MAX_BACKUP_BYTES) { "备份超过16 MiB限制" }
    // JSONObject自身没有深度上限；在构造树之前拒绝异常嵌套，兼容历史JSONTokener的单双引号。
    var quote = '\u0000'
    var escape = false
    var depth = 0
    text.forEach { char ->
        if (quote != '\u0000') {
            if (escape) escape = false else if (char == '\\') escape = true else if (char == quote) quote = '\u0000'
        } else {
            // 大量极小对象也能把16MiB文本膨胀成巨量对象；限制建树前的结构密度。
            if (char == '{' || char == '[' || char == ':' || char == ',') budget.countTokens(1)
            when (char) {
                '"', '\'' -> quote = char
                '{', '[' -> { depth++; require(depth <= 64) { "备份嵌套过深" } }
                '}', ']' -> depth--
            }
        }
    }
    val parser = JSONTokener(text.removePrefix("\uFEFF"))
    val root = parser.nextValue()
    require(parser.nextClean() == '\u0000') { "备份必须为完整JSON文档" }
    return root
}

internal fun parseBackupDocument(text: String): ParsedBackup = parseBackupDocument(backupObject(text))

internal fun parseBackupDocument(root: JSONObject, librarySections: Set<BackupSection>? = null): ParsedBackup {
    validateBackupRoot(root)
    val settings = root.opt("settings")?.let(::validatedBackupSettings)
    val library = root.opt("library")?.let(::backupLibraryObject)?.also(::validateBackupLibrary)
    val scripts = root.opt("scripts")?.let { value ->
        buildList {
            forEachBackupScript(value) { id, code, enabled, originUrl ->
                add(BackupScript(id, code, enabled, originUrl))
            }
        }
    }
    val progress = root.opt("playbackProgress")?.let(::backupProgressObject)?.let {
        val recents = library?.optJSONArray("recents")
        val songs = if (recents == null) emptySequence() else (0 until recents.length()).asSequence()
            .mapNotNull { index -> OnlineSong.from(recents.optJSONObject(index)) }
        BookListeningProgress.parseBackup(it, songs)
    }
    val availableSections = BackupSection.entries.filterTo(linkedSetOf()) { section ->
        if (section.libraryKeys.isEmpty()) root.has(section.rootKey)
        else librarySections?.contains(section) ?: section.libraryKeys.any { library?.has(it) == true }
    }
    return ParsedBackup(settings, library?.toString(), scripts, progress, availableSections)
}

internal fun validateBackupPayload(root: JSONObject) {
    validateBackupRoot(root)
    root.opt("settings")?.let(::validatedBackupSettings)
    root.opt("library")?.let(::backupLibraryObject)?.let(::validateBackupLibrary)
    root.opt("scripts")?.let { forEachBackupScript(it) { _, _, _, _ -> } }
    root.opt("playbackProgress")?.let(::backupProgressObject)?.let(BookListeningProgress::validateBackup)
}

private fun validateBackupRoot(root: JSONObject) {
    if (root.has("version")) {
        val version = root.get("version")
        require((version is Number && version.toDouble() == 1.0) || version == "1") { "不支持的备份版本" }
    }
    require(BackupSection.entries.any { root.has(it.rootKey) }) { "文件不包含可恢复的备份内容" }
}

private fun validatedBackupSettings(value: Any): JSONObject {
    require(value is JSONObject) { "settings 格式无效" }
    BackupSettings.normalize(value)
    return value
}

internal fun backupLibraryObject(value: Any): JSONObject = when (value) {
    is JSONObject -> value
    is String -> backupObject(value)
    else -> error("library 格式无效")
}

private inline fun forEachBackupScript(
    value: Any,
    visit: (id: String, code: String, enabled: Boolean, originUrl: String?) -> Unit,
) {
    require(value is JSONArray && value.length() <= 128) { "音源列表无效或超过128个" }
    val ids = hashSetOf<String>()
    repeat(value.length()) { index ->
        val script = value.optJSONObject(index) ?: error("脚本 #${index + 1} 格式无效")
        val code = script.opt("code") as? String ?: error("脚本 #${index + 1} 缺少代码")
        require(code.isNotBlank() && code.toByteArray(Charsets.UTF_8).size <= MAX_SCRIPT_BYTES) { "脚本代码为空或超过4 MiB" }
        val name = if (script.has("fileName")) script.get("fileName") else script.opt("name") ?: "restored.js"
        require(name is String && name.isNotBlank()) { "脚本文件名无效" }
        val id = backupScriptId(name)
        require(ids.add(id)) { "备份包含重名音源: $id" }
        val originUrl = when (val origin = script.opt("originUrl")) {
            null -> null
            JSONObject.NULL -> null
            is String -> LxSourceUrlPolicy.validate(origin).toString()
            else -> error("脚本 #${index + 1} 来源链接无效")
        }
        val enabled = if (script.has("enabled")) backupBoolean(script.get("enabled")) else true
        visit(id, code, enabled, originUrl)
    }
}

private fun backupProgressObject(value: Any): JSONObject {
    require(value is JSONObject && value.length() <= MAX_ITEMS) { "播放断点格式无效或条目过多" }
    return value
}

internal fun validateBackupLibrary(root: JSONObject) = validateLibraryCollections(root, backup = true)

/** 本地资料库能超过导出条目上限，历史歌单的来源解析失败时仍能读取曲目。 */
internal fun JSONObject.hasReadableLibraryCollections(): Boolean = runCatching {
    validateLibraryCollections(this, backup = false)
}.isSuccess

private fun validateLibraryCollections(root: JSONObject, backup: Boolean) {
    var remaining = if (backup) MAX_ITEMS else Int.MAX_VALUE
    fun array(owner: JSONObject, name: String, visit: (Any) -> Unit) {
        if (!owner.has(name)) return
        val list = owner.get(name)
        require(list is JSONArray && list.length() <= remaining) { "用户库$name 格式无效或条目过多" }
        remaining -= list.length()
        repeat(list.length()) { visit(list.get(it)) }
    }
    fun node(value: Any): JSONObject = value as? JSONObject ?: error("用户库含非对象条目")
    fun required(item: JSONObject, key: String, numeric: Boolean = false) {
        val value = item.opt(key)
        require((value is String || numeric && value is Number) && value.toString().isNotBlank()) { "用户库条目缺少有效$key" }
    }
    fun timestamp(owner: JSONObject, key: String) {
        val value = owner.opt(key) ?: return
        require((value is Int || value is Long) && (value as Number).toLong() in 0L..MAX_LIBRARY_TIMESTAMP) {
            "用户库时间 $key 无效"
        }
    }
    fun songs(owner: JSONObject, name: String, validateSong: (JSONObject) -> Unit = {}) = array(owner, name) { value ->
        val item = node(value)
        required(item, "source")
        required(item, "songmid", numeric = true)
        validateSong(item)
    }
    songs(root, "favorites")
    songs(root, "recents") { timestamp(it, "playedAt") }
    timestamp(root, "historyClearedAt")
    array(root, "favoritePlaylists") { value ->
        val item = node(value); required(item, "id", true); required(item, "name")
    }
    for (key in listOf("favoriteAlbums", "favoriteArtists")) array(root, key) { required(node(it), "name") }
    array(root, "recentContainers") { value ->
        val item = node(value); required(item, "id", true); required(item, "name")
    }
    array(root, "searchHistory") { require(it is String && it.isNotBlank()) { "搜索历史条目无效" } }
    array(root, "playlists") { value ->
        val item = node(value); required(item, "id"); required(item, "name")
        require(item.has("songs")) { "自建歌单缺少歌曲列表" }
        songs(item, "songs")
        if (backup) {
            playlistSyncMetadata(item)
            array(item, "lastSyncedUids") {}
            array(item, "excludedImportedUids") {}
            array(item, "locallyAddedUids") {}
        }
    }
}

internal fun restoredDownloadPath(savedPath: String, writableTreeUris: Set<String>): String =
    if (savedPath.startsWith("content://") && savedPath !in writableTreeUris) MeloraSettings.DEFAULT_DOWNLOAD_PATH else savedPath

internal sealed class BackupJsonLimit(message: String) : IllegalArgumentException(message)
internal class BackupJsonStructureLimit : BackupJsonLimit("备份JSON结构条目过多")
private class BackupJsonSizeLimit(message: String) : BackupJsonLimit(message)

internal class BackupJsonStructureBudget(maxTokens: Int = MAX_STRUCTURE_TOKENS) {
    private var remaining = maxTokens.toLong()

    fun countContainer(depth: Int, size: Int, objectKeys: Int = 0) {
        require(depth < 64) { "备份嵌套过深" }
        countTokens(1L + (size - 1).coerceAtLeast(0) + objectKeys)
    }

    fun countTokens(count: Long) {
        remaining -= count
        if (remaining < 0) throw BackupJsonStructureLimit()
    }
}

internal fun boundedBackupJson(value: Any, limit: Int = MAX_BACKUP_BYTES): String =
    boundedBackupJsonBytes(value, limit).utf8()

/** 导出时边编码边限额，ZIP 直接使用 UTF-8 字节。 */
internal fun boundedBackupJsonBytes(
    value: Any,
    limit: Int,
    budget: BackupJsonStructureBudget = BackupJsonStructureBudget(),
    checkCancelled: () -> Unit = {},
): ByteString {
    val bytes = Buffer()
    val sizeError = "备份超过大小限制（${limit / 1024 / 1024} MiB）"
    val output = object : OutputStream() {
        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            checkCancelled()
            if (length > limit - bytes.size) throw BackupJsonSizeLimit(sizeError)
            bytes.write(buffer, offset, length)
        }

        override fun write(value: Int) {
            checkCancelled()
            if (bytes.size >= limit) throw BackupJsonSizeLimit(sizeError)
            bytes.writeByte(value)
        }
    }
    val writer = output.writer(Charsets.UTF_8)
    fun encode(node: Any?, depth: Int) {
        when (node) {
            is JSONObject -> {
                budget.countContainer(depth, node.length(), node.length())
                writer.write("{")
                node.keys().asSequence().forEachIndexed { i, key ->
                    if (i > 0) writer.write(",")
                    writer.write(JSONObject.quote(key)); writer.write(":")
                    encode(node.get(key), depth + 1)
                }
                writer.write("}")
            }
            is JSONArray -> {
                budget.countContainer(depth, node.length())
                writer.write("[")
                repeat(node.length()) { i ->
                    if (i > 0) writer.write(",")
                    encode(node.get(i), depth + 1)
                }
                writer.write("]")
            }
            is String -> {
                if (node.length > limit) throw BackupJsonSizeLimit("备份文字过长")
                writer.write(JSONObject.quote(node))
            }
            null, JSONObject.NULL -> writer.write("null")
            else -> writer.write(node.toString())
        }
    }
    writer.use { encode(value, 0) }
    return bytes.readByteString()
}
