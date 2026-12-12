package com.leyu.melora.playback

import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject

private const val MANIFEST_NAME = "manifest.json"
private const val ARCHIVE_VERSION = 2
internal const val BACKUP_ORIGIN_PREFIX_BYTES = 8 * 1024
private const val MANIFEST_LIMIT = 4 * 1024
private val archiveSections = BackupSection.entries.associateBy(BackupSection::fileName)
private val legacyArchiveSections = mapOf(
    "settings.json" to "settings",
    "library.json" to "library",
    "playback-progress.json" to "playbackProgress",
    "sources.json" to "scripts",
)
private val zipSignature = "PK\u0003\u0004".encodeUtf8()
private val zipEndSignature = "PK\u0005\u0006".encodeUtf8()

internal fun encodeBackupEntries(
    root: JSONObject,
    sections: Set<BackupSection> = BackupSection.entries.toSet(),
    checkCancelled: () -> Unit = {},
): Map<String, ByteString> {
    require(sections.isNotEmpty()) { "请至少选择一类备份内容" }
    val library = if (sections.any { it.libraryKeys.isNotEmpty() }) {
        root.opt("library")?.let {
            require(it is JSONObject) { "library 格式无效" }
            it
        }
    } else null
    val selected = JSONObject()
    val values = BackupSection.entries.filter(sections::contains).associateWith { section ->
        checkCancelled()
        val value = if (section.libraryKeys.isEmpty()) root.get(section.rootKey) else {
            JSONObject().apply {
                for (key in section.libraryKeys) if (library?.has(key) == true) put(key, library.get(key))
            }
        }
        section.putValue(selected, value)
        value
    }
    validateBackupPayload(selected)

    // 已合并的用户库遵循同一结构限额，所有文件共用未压缩字节限额。
    val libraryBudget = BackupJsonStructureBudget(MATERIALIZED_LIBRARY_STRUCTURE_TOKENS)
    var remaining = MAX_BACKUP_BYTES - MANIFEST_LIMIT
    return values.entries.associate { (section, value) ->
        checkCancelled()
        val budget = if (section.libraryKeys.isEmpty()) BackupJsonStructureBudget() else libraryBudget
        val bytes = boundedBackupJsonBytes(value, remaining, budget, checkCancelled)
        remaining -= bytes.size
        section.fileName to bytes
    }
}

internal fun encodeBackupArchive(
    origin: BackupOrigin,
    createdAt: Long,
    files: Map<String, ByteString>,
    checkCancelled: () -> Unit = {},
): ByteString {
    val manifest = JSONObject()
        .put(BACKUP_ORIGIN_KEY, origin.toJson())
        .put("version", ARCHIVE_VERSION)
        .put("exportedAt", createdAt)
        .put("sha256", JSONObject(files.mapValues { (_, bytes) -> bytes.sha256().hex() }))
    val result = Buffer()
    ZipOutputStream(result.outputStream()).use { zip ->
        val entries = mapOf(MANIFEST_NAME to boundedBackupJsonBytes(manifest, MANIFEST_LIMIT)) + files
        for ((name, bytes) in entries) {
            checkCancelled()
            zip.putNextEntry(ZipEntry(name).apply { time = 0L })
            bytes.write(zip)
            zip.closeEntry()
        }
    }
    require(result.size <= MAX_BACKUP_BYTES) { "备份超过大小限制" }
    return result.readByteString()
}

internal fun decodeBackup(bytes: ByteString, checkCancelled: () -> Unit = {}): ParsedBackup {
    require(bytes.size <= MAX_BACKUP_BYTES) { "备份超过大小限制" }
    if (!bytes.isBackupArchive()) {
        return bytes.asInputStream().use { parseBackupDocument(it.readBackupText(checkCancelled = checkCancelled)) }
    }
    // 本应用输出的 ZIP 无注释。必须有结束记录，避免把上传中断的前缀当成完整包。
    require(bytes.rangeEquals(bytes.size - 22, zipEndSignature, 0, zipEndSignature.size)) { "备份压缩包不完整" }
    return ZipInputStream(bytes.asInputStream()).use { zip ->
        require(zip.nextEntry?.name == MANIFEST_NAME) { "备份缺少清单" }
        val manifest = backupObject(zip.readBackupText(MANIFEST_LIMIT, checkCancelled))
        val version = manifest.opt("version")
        require(version == 1 || version == ARCHIVE_VERSION) { "不支持的备份压缩包版本" }
        val legacy = version == 1
        val hashes = manifest.getJSONObject("sha256")
        val expected = hashes.keys().asSequence().toSet()
        require(if (legacy) expected == legacyArchiveSections.keys else
            expected.isNotEmpty() && expected.all(archiveSections::containsKey)) { "备份清单包含无效文件" }

        val root = JSONObject()
        val librarySections = linkedSetOf<BackupSection>()
        val libraryBudget = BackupJsonStructureBudget(MATERIALIZED_LIBRARY_STRUCTURE_TOKENS)
        val seen = hashSetOf<String>()
        var remaining = MAX_BACKUP_BYTES - MANIFEST_LIMIT
        while (true) {
            checkCancelled()
            val entry = zip.nextEntry ?: break
            val name = entry.name
            require(name in expected) { "备份包含清单外的文件 · $name" }
            require(seen.add(name)) { "备份包含重复文件 · $name" }
            val bytes = zip.readBackupBytes(remaining, checkCancelled)
            require(bytes.sha256().hex() == hashes.optString(name)) { "备份文件校验失败 · $name" }
            remaining -= bytes.size
            val section = if (legacy) null else archiveSections.getValue(name)
            val key = section?.rootKey ?: legacyArchiveSections.getValue(name)
            val librarySection = section?.libraryKeys?.isNotEmpty() == true
            val budget = if (librarySection) libraryBudget else BackupJsonStructureBudget()
            val text = bytes.asInputStream().use { it.readBackupText(checkCancelled = checkCancelled) }
            val parsed = if (key == "scripts") backupArray(text, budget) else backupObject(text, budget)
            if (section == null) {
                root.put(key, parsed)
            } else {
                section.putValue(root, parsed)
                if (librarySection) librarySections.add(section)
            }
        }
        require(seen == expected) { "备份缺少清单中的数据文件" }
        parseBackupDocument(root, librarySections.takeUnless { legacy })
    }
}

private fun BackupSection.putValue(root: JSONObject, value: Any) {
    if (libraryKeys.isEmpty()) {
        root.put(rootKey, value)
        return
    }
    val data = value as JSONObject
    val library = root.optJSONObject(rootKey) ?: JSONObject().also { root.put(rootKey, it) }
    for (key in data.keys()) {
        require(key in libraryKeys) { "备份文件包含其它类别的数据 · $fileName" }
        library.put(key, data.get(key))
    }
}

internal fun readBackupFileOrigin(prefix: ByteString): BackupOrigin? =
    if (!prefix.isBackupArchive()) readBackupOrigin(prefix.utf8()) else
        ZipInputStream(prefix.asInputStream()).use { zip ->
            if (zip.nextEntry?.name != MANIFEST_NAME) null else
                BackupOrigin.fromJson(backupObject(zip.readBackupText(MANIFEST_LIMIT)).optJSONObject(BACKUP_ORIGIN_KEY))
        }

internal fun ByteString.isBackupArchive() = startsWith(zipSignature)

private fun ByteString.asInputStream(): InputStream = Buffer().write(this).inputStream()
