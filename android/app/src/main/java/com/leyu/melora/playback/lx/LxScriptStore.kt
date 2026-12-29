package com.leyu.melora.playback.lx

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.leyu.melora.playback.writeTextAtomically
import com.leyu.melora.playback.BackupRestoreTransaction
import com.leyu.melora.playback.BackupStateLock
import com.leyu.melora.playback.BackupScript
import com.leyu.melora.playback.MAX_SCRIPT_BYTES
import com.leyu.melora.playback.MAX_BACKUP_BYTES
import com.leyu.melora.playback.readBackupText
import com.leyu.melora.playback.replaceValues
import com.leyu.melora.playback.sdk.SourceResolver
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class LxScript(
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    val enabled: Boolean,
    val originUrl: String? = null,
)

class LxScriptStore(context: Context) {
    private val transactionContext = context.applicationContext
    private val dir = File(context.filesDir, DIRECTORY).absoluteFile
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private class ScriptRevision(val number: Long, var metadata: Map<String, String>? = null)

    internal companion object {
        const val DIRECTORY = "lx-sources"
        const val PREFS = "lx-sources"
        private const val ORIGIN_PREFIX = "origin:"
        private val enabledStateLock = BackupStateLock.monitor
        private val enabledSnapshots = ConcurrentHashMap<File, Boolean>()
        // 引擎与展示元数据共用文件版本，开关仍读取当前偏好。
        private val contentRevisions = mutableMapOf<File, ScriptRevision>()
        private var nextRevision = 0L

        private fun originKey(id: String) = "$ORIGIN_PREFIX$id"

        internal fun invalidateDirectoryRevisions(directory: File) = synchronized(enabledStateLock) {
            enabledSnapshots.remove(directory.absoluteFile)
            contentRevisions.keys.removeAll { it.parentFile == directory.absoluteFile }
        }
    }

    private fun scriptFiles(): Array<File>? {
        if (!dir.isDirectory && !dir.mkdirs()) return null
        return dir.listFiles { it.isFile && it.name.endsWith(".js") }
    }

    /** 设置首页只统计已安装的音源，无需读取脚本正文。 */
    internal fun installedCount(): Int? = synchronized(enabledStateLock) {
        scriptFiles()?.size
    }

    fun list(): List<LxScript> = synchronized(enabledStateLock) {
        scriptFiles().orEmpty().map { script(it) }.sortedBy(LxScript::name)
    }

    fun hasEnabledScripts(): Boolean = enabledSnapshots[dir] ?: synchronized(enabledStateLock) {
        enabledSnapshots.getOrPut(dir) {
            prefs.all.any { (id, value) -> value == true && id.endsWith(".js") && dir.resolve(id).isFile }
        }
    }

    fun code(id: String): String? = content(id)?.first

    internal fun exportScript(id: String): String = synchronized(enabledStateLock) {
        exportPayload(requireScriptFile(id)).scriptExport()
    }

    internal fun exportBundle(): Pair<String, Int> = synchronized(enabledStateLock) {
        val files = scriptFiles() ?: error("无法读取音源目录")
        validateSourceBundleCount(files.size)
        requireLxSourceContentLength(files.sumOf { it.length() }, MAX_LOCAL_SOURCE_DOCUMENT_BYTES)
        val sources = files.map { file ->
            val payload = exportPayload(file)
            script(file, payload.code).name to payload
        }.sortedBy { it.first }.map { it.second }
        sourceBundleExport(sources) to sources.size
    }

    private fun requireScriptFile(id: String): File =
        dir.resolve(id).takeIf { it.isFile } ?: error("脚本不存在：$id")

    private fun exportPayload(file: File): LxSourcePayload {
        requireLxSourceContentLength(file.length(), MAX_IMPORTED_SCRIPT_BYTES)
        return LxSourcePayload(file.name, validateImportedScriptCode(file.readText()), prefs.getString(originKey(file.name), null))
    }

    /** 查询不读脚本正文；删除后重导入也不能复用旧revision。 */
    internal fun revision(id: String): Long? = synchronized(enabledStateLock) {
        dir.resolve(id).takeIf { it.isFile }?.let { revisionOf(it).number }
    }

    /** 加载代码与其revision必须取自同一次存储快照。 */
    internal fun content(id: String): Pair<String, Long>? = synchronized(enabledStateLock) {
        dir.resolve(id).takeIf { it.isFile }?.let { it.readText() to revisionOf(it).number }
    }

    private fun revisionOf(file: File): ScriptRevision =
        contentRevisions.getOrPut(file.absoluteFile) { ScriptRevision(++nextRevision) }

    private fun contentChanged(file: File, code: String? = null) {
        contentRevisions[file.absoluteFile] = ScriptRevision(++nextRevision, code?.let(::parseLxScriptMetadata))
    }

    internal fun requireUpdateBase(id: String, originUrl: String?, expectedRevision: Long) = synchronized(enabledStateLock) {
        check(revision(id) == expectedRevision && prefs.getString(originKey(id), null) == originUrl) {
            "音源在更新期间已更改或删除，请重新检查后重试"
        }
    }

    fun import(name: String, code: String, originUrl: String? = null, expectedRevision: Long? = null): LxScript =
        BackupStateLock.write {
            val editor = prefs.edit()
            val file = writeImport(LxSourcePayload(name, code, originUrl), editor, expectedRevision)
            editor.apply()
            // 未启用的脚本也可作为自动换源候选。即使更新后页面退出，旧地址也必须立即过期。
            SourceResolver.clearCache(sourcesChanged = true)
            script(file)
        }

    internal fun importAll(entries: List<LxSourcePayload>, checkCancelled: () -> Unit): List<LxScript> {
        checkCancelled()
        entries.singleOrNull()?.let { return listOf(import(it.fileName, it.code, it.originUrl)) }
        return BackupRestoreTransaction.run(transactionContext, checkCancelled, setOf(BackupRestoreTransaction.Store.SOURCES)) {
            val editor = prefs.edit()
            val files = entries.map { entry ->
                checkCancelled()
                writeImport(entry, editor)
            }
            checkCancelled()
            check(editor.commit()) { "无法保存音源配置" }
            SourceResolver.clearCache(sourcesChanged = true)
            files.map { script(it) }
        }
    }

    private fun writeImport(
        entry: LxSourcePayload,
        editor: SharedPreferences.Editor,
        expectedRevision: Long? = null,
    ): File {
        val code = validateImportedScriptCode(entry.code)
        val originUrl = entry.originUrl?.let { LxSourceUrlPolicy.validate(it).toString() }
        val file = File(dir, backupScriptId(entry.fileName))
        if (expectedRevision != null) requireUpdateBase(file.name, originUrl, expectedRevision)
        val currentCode = file.takeIf { it.isFile }?.readText()
        // 旧导出缺少来源字段。同名且内容完全相同时，沿用该文件已有的链接。
        val savedOrigin = originUrl ?: prefs.getString(originKey(file.name), null).takeIf { currentCode == code }
        if (currentCode != code) {
            check(dir.isDirectory || dir.mkdirs()) { "无法创建音源目录" }
            enabledSnapshots.remove(dir)
            writeTextAtomically(file, code)
            contentChanged(file, code)
        }
        with(editor) {
            if (!prefs.contains(file.name)) putBoolean(file.name, false)
            if (savedOrigin == null) remove(originKey(file.name)) else putString(originKey(file.name), savedOrigin)
        }
        return file
    }

    private fun script(file: File, code: String? = null): LxScript {
        val id = file.name
        val revision = revisionOf(file)
        val meta = revision.metadata ?: parseLxScriptMetadata(code ?: file.readText()).also { revision.metadata = it }
        return LxScript(
            id = id,
            name = meta["name"].orEmpty().ifEmpty { "未命名脚本" },
            description = meta["description"].orEmpty(),
            version = meta["version"].orEmpty(),
            enabled = prefs.getBoolean(id, false),
            originUrl = prefs.getString(originKey(id), null),
        )
    }

    fun remove(id: String) = BackupStateLock.write {
        val file = dir.resolve(id)
        enabledSnapshots.remove(dir)
        check(!file.exists() || file.delete()) { "无法删除音源文件" }
        contentRevisions.remove(file.absoluteFile)
        dir.resolve("$id.bak").delete()
        dir.resolve("$id.tmp").delete()
        prefs.edit {
            remove(id)
            remove(originKey(id))
        }
        SourceResolver.clearCache(sourcesChanged = true)
    }

    /**
     * 开启一个已安装源时自动关闭其它源；关闭源时不自动开启其它源，因此允许全部关闭。
     *
     * 返回值是这次操作后的启用 id 集合，供 UI 立即同步内存状态。SharedPreferences 的
     * apply 会先更新进程内状态，不需要为开关操作重建脚本池。
     */
    fun setEnabled(id: String, enabled: Boolean): Set<String> = BackupStateLock.write {
        val installedIds = scriptFiles().orEmpty().mapTo(linkedSetOf()) { it.name }
        val currentEnabledIds = installedIds.filter { prefs.getBoolean(it, false) }
        if (id !in installedIds) return@write currentEnabledIds.toSet()

        val nextEnabledIds = singleSelectEnabledIds(
            installedIds = installedIds,
            currentlyEnabledIds = currentEnabledIds,
            targetId = id,
            targetEnabled = enabled,
        )
        prefs.edit {
            installedIds.forEach { scriptId ->
                putBoolean(scriptId, scriptId in nextEnabledIds)
            }
        }
        enabledSnapshots[dir] = nextEnabledIds.isNotEmpty()
        if (currentEnabledIds.toSet() != nextEnabledIds) SourceResolver.clearCache(sourcesChanged = true)
        nextEnabledIds
    }

    internal fun backupSnapshot(checkCancelled: () -> Unit): List<BackupScript> = synchronized(enabledStateLock) {
        val files = scriptFiles() ?: error("无法读取音源目录")
        require(files.size <= 128 && files.sumOf { it.length() } <= MAX_BACKUP_BYTES) { "音源总量超过备份限制" }
        files.map { file ->
            checkCancelled()
            require(file.length() <= MAX_SCRIPT_BYTES) { "音源${file.name}超过4 MiB备份限制" }
            BackupScript(
                fileName = file.name,
                code = file.inputStream().use { it.readBackupText(MAX_SCRIPT_BYTES, checkCancelled) },
                enabled = prefs.getBoolean(file.name, false),
                originUrl = prefs.getString(originKey(file.name), null),
            )
        }.sortedBy { parseLxScriptMetadata(it.code)["name"].orEmpty() }
    }

    /** 保持历史合并语义：同名覆盖、其它已装源保留；单选启用状态最后统一commit。 */
    internal fun restoreBackup(scripts: List<BackupScript>, checkCancelled: () -> Unit) = BackupStateLock.write {
        enabledSnapshots.remove(dir)
        val installed = (scriptFiles() ?: error("无法读取音源目录")).mapTo(linkedSetOf()) { it.name }
        var enabled = installed.filter { prefs.getBoolean(it, false) }.toSet()
        val originUrls = linkedMapOf<String, String>()
        installed.forEach { id -> prefs.getString(originKey(id), null)?.let { originUrls[id] = it } }
        val changed = linkedSetOf<String>()
        scripts.forEach { script ->
            checkCancelled()
            val file = File(dir, script.fileName)
            if (!file.isFile || file.length() != script.code.toByteArray(Charsets.UTF_8).size.toLong() || file.readText() != script.code) {
                writeTextAtomically(file, script.code)
                contentChanged(file)
                changed += script.fileName
            }
            installed += script.fileName
            enabled = singleSelectEnabledIds(installed, enabled, script.fileName, script.enabled)
            if (script.originUrl == null) originUrls.remove(script.fileName)
            else originUrls[script.fileName] = script.originUrl
        }
        checkCancelled()
        val values = buildMap<String, Any> {
            installed.forEach { id -> put(id, id in enabled) }
            originUrls.forEach { (id, url) -> if (id in installed) put(originKey(id), url) }
        }
        prefs.replaceValues(values, clear = true)
        changed
    }
}

private val LX_SCRIPT_METADATA_PATTERN = Regex("@(name|description|version|author|homepage)\\s+(.+)")

/** Store 与 QuickJS 注入共用一次扫描；重复标签保持历史的首项优先语义。 */
internal fun parseLxScriptMetadata(code: String): Map<String, String> =
    LX_SCRIPT_METADATA_PATTERN.findAll(code).toList().asReversed()
        .associate { it.groupValues[1] to it.groupValues[2].trim() }

/** 单选启用策略：开启目标时只保留目标，关闭目标时不改变其它源。 */
internal fun singleSelectEnabledIds(
    installedIds: Collection<String>,
    currentlyEnabledIds: Collection<String>,
    targetId: String,
    targetEnabled: Boolean,
): Set<String> {
    val installed = installedIds.toSet()
    val currentEnabled = currentlyEnabledIds
        .asSequence()
        .filter { it in installed }
        .toCollection(linkedSetOf())
    if (targetId !in installed) return currentEnabled

    return if (targetEnabled) {
        setOf(targetId)
    } else {
        currentEnabled.filterTo(linkedSetOf()) { it != targetId }
    }
}

/** 源导入与备份校验共享文件名归一化，重复名称在写盘前判定。 */
internal fun backupScriptId(name: String): String {
    val safe = name.substringAfterLast('/')
        .replace(Regex("[^A-Za-z0-9_.\\-\\u4e00-\\u9fa5]"), "_")
        .take(60).ifEmpty { "script" }
    return if (safe.endsWith(".js")) safe else "$safe.js"
}
