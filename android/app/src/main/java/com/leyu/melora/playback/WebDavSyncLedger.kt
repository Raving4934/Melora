package com.leyu.melora.playback

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.File
import java.io.IOException

private const val LEGACY_FILE = "melora-records-v1.json"
// 安装 ID 使用随机 v4 UUID。保留此前缀给只读的旧格式快照。
private const val LEGACY_PREFIX = "00000000-0000-0000-"
private const val CHECKOUT = "checkout.json"

internal interface RecordFiles {
    suspend fun listNames(): List<String>
    suspend fun read(name: String): String?
    suspend fun writeFile(name: String, text: String)
    suspend fun deleteFile(name: String)
}

/** prepare 和 commit 均在同一次本机记录写锁内执行；本机已变更时整个操作返回 false。 */
internal typealias ApplyRecords = (JSONObject, JSONObject, prepare: () -> Unit, commit: () -> Unit) -> Boolean

private data class Checkout(
    val view: String,
    val files: Map<String, String>,
    val choices: Map<String, Boolean>,
    val legacyChecked: Boolean,
    val recoveryId: String?,
) {
    fun json(): JSONObject = JSONObject().put("view", view).put("files", JSONObject(files))
        .put("choices", JSONObject(choices)).put("legacyChecked", legacyChecked).put("recoveryId", recoveryId)
    companion object {
        fun read(root: JSONObject): Checkout {
            val files = root.getJSONObject("files")
            val choices = root.getJSONObject("choices")
            return Checkout(root.getString("view"), files.keys().asSequence().associateWith(files::getString),
                choices.keys().asSequence().associateWith(choices::getBoolean), root.optBoolean("legacyChecked"), root.opt("recoveryId") as? String)
        }
    }
}

internal class WebDavSyncLedger(private val directory: File, private val recoveryId: String? = null) {
    private val cache = File(directory, "replicas")
    init { check(cache.isDirectory || cache.mkdirs()) { "无法创建同步目录" } }

    private fun json(name: String) = File(directory, name).takeIf { it.isFile }?.let { file ->
        file.inputStream().use { backupObject(it.readBackupText()) }
    }
    private fun save(name: String, value: JSONObject) = writeTextAtomically(File(directory, name), boundedBackupJson(value))
    private fun cached(name: String): File {
        require(RecordReplica.filename.matches(name) || name.matches(Regex("view-[0-9a-f]{64}"))) { "同步缓存文件名无效" }
        return File(cache, name)
    }
    private fun store(name: String, text: String) {
        if (!cached(name).isFile) writeTextAtomically(cached(name), text)
    }
    private fun cachedText(name: String): String = cached(name).inputStream().use { it.readBackupText() }
    private fun view(name: String): JSONObject {
        val text = cachedText(name)
        check(name == "view-${text.sha256Hex()}") { "本机同步基线已损坏，无法安全合并" }
        return RecordSyncMerge.parse(text, BackupJsonStructureBudget(MATERIALIZED_LIBRARY_STRUCTURE_TOKENS))
    }
    private fun snapshot(records: JSONObject): String {
        val text = boundedBackupJsonBytes(records, MAX_BACKUP_BYTES,
            BackupJsonStructureBudget(MATERIALIZED_LIBRARY_STRUCTURE_TOKENS)).utf8()
        return "view-${text.sha256Hex()}".also { store(it, text) }
    }
    private fun stage(replica: RecordReplica): String {
        val text = replica.encode()
        val name = "melora-records-v2-${replica.device}-${replica.sequence}-${text.sha256Hex()}.json"
        // 本机与远端遵循相同的文件验证规则，上传前即发现大小、内容和版本错误。
        RecordReplica.decode(name, text)
        store(name, text)
        return name
    }

    private suspend fun replica(name: String, sources: List<RecordFiles>, copiedFrom: (RecordFiles) -> Unit): RecordReplica? {
        val file = cached(name)
        // 磁盘副本损坏时用服务端的同一哈希修复，保留原件直到校验新副本成功。
        if (file.isFile) runCatching { RecordReplica.decode(name, cachedText(name)) }.getOrNull()?.let { return it }
        for (source in sources) {
            val text = source.read(name) ?: continue
            try {
                return RecordReplica.decode(name, text).also {
                    writeTextAtomically(file, text)
                    copiedFrom(source)
                }
            } catch (_: IncompleteRecordReplica) {
                // 同一文件的旧目录副本可能完整。
            }
        }
        return null
    }

    private suspend fun publish(name: String, remote: RecordFiles) {
        val text = cachedText(name)
        // 文件名包含内容哈希。回包丢失或留下不完整的 UTF-8 时，原样重传同一文件。
        remote.writeFile(name, text)
        check(remote.read(name) == text) { "服务器未完整保存设备记录，请重试" }
    }

    private fun applyView(sent: JSONObject, after: JSONObject, state: Checkout, apply: ApplyRecords) {
        val sentName = snapshot(sent)
        val afterName = snapshot(after)
        check(apply(sent, after, {
            save("applying", JSONObject().put("sent", sentName).put("after", afterName).put("next", state.json()))
        }, { finishApplying(state) })) { "本机记录已更新，稍后重新合并" }
    }

    private fun recover(capture: () -> JSONObject, apply: ApplyRecords, choices: Map<String, Boolean>): List<RecordConflict> {
        val pending = json("applying") ?: return emptyList()
        val state = Checkout.read(pending.getJSONObject("next"))
        val before = view(pending.getString("sent"))
        val after = view(pending.getString("after"))
        val current = capture()
        // 崩溃可能发生在写入用户库和听书断点之间。重放不覆盖重启后新增的编辑。
        val decisions = pending.optJSONObject("choices").decisions() + choices
        val recovered = RecordSyncMerge.review(before, current, after) { decisions[it.key] }
        if (recovered.conflicts.isNotEmpty()) {
            save("applying", pending.put("choices", JSONObject(decisions)))
            return recovered.conflicts
        }
        check(apply(current, recovered.records, {}, { finishApplying(state) })) { "本机记录正在更新，请重试" }
        return emptyList()
    }

    private fun finishApplying(state: Checkout) {
        save(CHECKOUT, state.json())
        check(File(directory, "applying").delete())
    }

    private suspend fun latest(names: Collection<String>, device: String, load: suspend (String) -> RecordReplica?) = buildMap {
        val byDevice = names.distinct().mapNotNull { name ->
            val match = RecordReplica.filename.matchEntire(name) ?: return@mapNotNull null
            val sequence = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
            Triple(match.groupValues[1], sequence, name)
        }.groupBy { it.first }
        for ((actor, files) in byDevice) {
            // 目录里可能还留着中断的 PUT。只接纳校验完整的远端版本。
            for (version in files.groupBy { it.second }.toSortedMap(reverseOrder()).values) {
                val name = version.singleOrNull()?.third ?: error("同一设备存在互斥的同步版本，请检查目录")
                if (load(name) != null) {
                    put(actor, name)
                    break
                }
                check(actor != device) { "本机同步版本已变更，请检查设备标识" }
            }
        }
    }

    private suspend fun migrate(
        device: String, heads: Map<String, String>, remote: RecordFiles, legacy: RecordFiles?,
        records: MutableMap<String, RecordReplica?>,
        capture: () -> JSONObject, apply: ApplyRecords, choices: Map<String, Boolean>,
    ): List<RecordConflict> {
        // v1 已把 agreed 移到 base.json 表示本地事务完成，即使旧 journal 还没清理。
        val oldTransaction = if (File(directory, "pending/agreed").isFile) File(directory, "pending/id").readText() else null
        val seeds = heads.filterKeys { it.startsWith(LEGACY_PREFIX) }.toMutableMap()
        val v1 = when {
            oldTransaction != null -> legacySnapshot(legacy ?: remote, required = true)
            heads.isEmpty() -> legacySnapshot(legacy ?: remote, required = legacy == null)
            else -> LegacySnapshot(checked = legacy == null || seeds.isNotEmpty())
        }
        val oldDocument = v1.document
        val receipt = oldDocument?.optJSONObject("writeReceipts")?.optString(device)
        oldDocument?.remove("writeReceipts")
        if (oldDocument != null && heads.isEmpty()) {
            val (actor, name) = publishLegacySeed(oldDocument, remote, records)
            seeds[actor] = name
        }
        val seeded = RecordHeads(seeds.values.map { requireNotNull(records.getValue(it)) }).view(RecordReplica(device), emptyMap()).records
        val sent = capture()
        val base = if (oldTransaction != null && (oldTransaction.isEmpty() || oldTransaction == receipt))
            json("pending/sent") else json("base.json")
        base?.let(RecordSyncMerge::validateRemote)
        val agreed = RecordSyncMerge.review(base.takeIf { recoveryId == null }, sent,
            if (seeds.isEmpty()) null else seeded) { choices[it.key] }
        if (agreed.conflicts.isNotEmpty()) {
            save("migration-choices", JSONObject(choices))
            return agreed.conflicts
        }
        // 本地基线先指向旧云端种子。迁移后的净本机修改在下一步发布，离线重启也不会丢。
        applyView(sent, agreed.records, Checkout(snapshot(seeded), seeds, emptyMap(), v1.checked, recoveryId), apply)
        File(directory, "migration-choices").delete()
        return emptyList()
    }

    private data class LegacySnapshot(val checked: Boolean, val document: JSONObject? = null)

    private suspend fun legacySnapshot(source: RecordFiles, required: Boolean): LegacySnapshot = try {
        LegacySnapshot(checked = true, document = source.read(LEGACY_FILE)?.let(::backupObject))
    } catch (error: WebDavException) {
        if (required || error.status != 403) throw error
        LegacySnapshot(checked = false)
    }

    private suspend fun publishLegacySeed(
        document: JSONObject, remote: RecordFiles, records: MutableMap<String, RecordReplica?>,
    ): Pair<String, String> {
        val doc = RecordSyncMerge.validateRemote(document)
        val digest = boundedBackupJson(doc).sha256Hex()
        val actor = LEGACY_PREFIX + digest.take(4) + "-" + digest.substring(4, 16)
        val origin = RecordHeads(emptyList()).edit(RecordReplica(actor), recordDocument(), doc).copy(sequence = 1L)
        val name = stage(origin)
        publish(name, remote)
        records[name] = origin
        return actor to name
    }

    suspend fun sync(device: String, remote: RecordFiles, capture: () -> JSONObject, apply: ApplyRecords,
                     choices: Map<String, Boolean> = emptyMap(), legacy: RecordFiles? = null): List<RecordConflict> {
        require(RecordReplica.actor.matches(device) && !device.startsWith(LEGACY_PREFIX))
        val interrupted = recover(capture, apply, choices)
        if (interrupted.isNotEmpty()) return interrupted
        val listed = remote.listNames()
        val childNames = listed.toHashSet()
        val rootNames = legacy?.let { optionalLegacyAccess { it.listNames() } }
            .orEmpty().filter(RecordReplica.filename::matches).toSet()
        val candidates = listed + rootNames
        val legacyCopies = (rootNames - childNames).toMutableSet()
        val records = mutableMapOf<String, RecordReplica?>()
        suspend fun load(name: String): RecordReplica? {
            if (name in records) return records[name]
            val sources = if (name in legacyCopies) listOfNotNull(legacy, remote)
                else listOfNotNull(remote, legacy?.takeIf { name in rootNames })
            return replica(name, sources) { source ->
                if (source === legacy) legacyCopies += name
            }.also { records[name] = it }
        }
        val saved = json(CHECKOUT)
        val initialHeads = if (saved == null) latest(candidates, device, ::load) else null
        if (initialHeads != null) {
            val conflicts = migrate(device, initialHeads, remote, legacy, records,
                capture, apply, json("migration-choices").decisions() + choices)
            if (conflicts.isNotEmpty()) return conflicts
        }
        var state = Checkout.read(saved ?: requireNotNull(json(CHECKOUT)))
        val available = state.files.mapValues { (_, name) -> load(name) }
        check(device !in available || available[device] != null) { "无法读回本机设备记录，请重试" }
        val needsRecovery = available.values.any { it == null }
        val replacements = if (needsRecovery) {
            latest((initialHeads?.values ?: candidates) + state.files.values, device, ::load)
        } else emptyMap()
        val alreadySeen = mutableMapOf<RecordKey, MutableMap<String, Long>>()
        val prior = available.map { (actor, replica) ->
            replica ?: recoverPriorHead(state.files.getValue(actor), replacements[actor]?.let(records::get), alreadySeen)
        }
        val baseline = view(state.view)
        var local = capture()
        if (recoveryId != null && recoveryId != state.recoveryId) {
            // 回退库缺失的行不代表用户删除。先用该目录上次的视图补齐，断点在独立偏好中，不随库回退。
            val saved = RecordSyncMerge.document(baseline.getJSONObject("library"), local.getJSONArray("books"))
            val repair = RecordSyncMerge.review(null, local, saved) { choices[it.key] }
            if (repair.conflicts.isNotEmpty()) return repair.conflicts
            state = state.copy(recoveryId = recoveryId)
            // 沿用原基线，确保回退后离线新增的条目仍会被下面的 edit 发布。
            applyView(local, repair.records, state, apply)
            local = repair.records
        }
        val mine = state.files[device]?.let(records::get) ?: RecordReplica(device)
        val updated = RecordHeads(prior).edit(mine, baseline, local, alreadySeen)
        val edited = if (updated === mine && mine.legacyPackedAncestors) {
            // 即使本机没有新修改，也重发旧的简化祖先，避免旧客户端继续误判并发变更。
            mine.copy(sequence = Math.addExact(mine.sequence, 1L), legacyPackedAncestors = false)
        } else updated
        if (edited !== mine) {
            val file = stage(edited)
            records[file] = edited
            state = state.copy(view = snapshot(local), files = state.files + (device to file))
            save(CHECKOUT, state.json()) // 持久发件箱，网络请求之前落盘
        }
        var files = latest((initialHeads?.values ?: candidates) + state.files.values, device, ::load)
        check(files[device] == state.files[device]) { "本机同步版本已变更，请检查设备标识" }
        var legacyChecked = state.legacyChecked || files.keys.any { it.startsWith(LEGACY_PREFIX) }
        if (!legacyChecked && initialHeads == null && legacy != null) {
            val v1 = legacySnapshot(legacy, required = false)
            legacyChecked = v1.checked
            v1.document?.let { document ->
                document.remove("writeReceipts")
                RecordSyncMerge.validateRemote(document)
                // v1 无因果版本。已进入 v2 的行及删除标记优先，补入未见过的旧记录。
                val known = files.values.flatMapTo(hashSetOf()) { requireNotNull(records.getValue(it)).edits.keys }
                val missing = recordRows(document).filterKeys { it !in known }
                val cleared = document.getJSONObject("library").optLong("historyClearedAt")
                if (missing.isNotEmpty() || cleared > 0L) {
                    val seed = publishLegacySeed(recordDocument(missing, cleared), remote, records)
                    files = files + seed
                }
            }
        }
        val merged = RecordHeads(files.values.map { requireNotNull(records.getValue(it)) }).view(edited, state.choices + choices)
        val ownFile = if (merged.decided !== edited) stage(merged.decided) else files[device]
        if (ownFile != null) files = files + (device to ownFile)
        // 保留旧目录供尚未升级的设备读取。新版只向子目录发布，复制已校验的旧设备最新版本。
        for (name in files.values) {
            if (name != ownFile && name in legacyCopies) publish(name, remote)
        }
        val target = Checkout(snapshot(merged.records), files, merged.pending, legacyChecked, recoveryId)
        if (target != state || !RecordSyncMerge.contentEquals(local, merged.records)) {
            applyView(local, merged.records, target, apply)
        }
        val confirmed = File(directory, "confirmed")
        if (ownFile != null) {
            val published = ownFile !in childNames || ownFile in legacyCopies || !confirmed.isFile || confirmed.readText() != ownFile
            if (published) {
                publish(ownFile, remote)
                writeTextAtomically(confirmed, ownFile)
            }
            pruneOldVersions(device, ownFile, remote, listed, published, legacy, rootNames)
        }
        val keep = files.values.toSet() + target.view
        cache.listFiles()?.filter { it.name !in keep }?.forEach { it.delete() }
        return merged.conflicts
    }

    private fun recoverPriorHead(
        previousName: String,
        successor: RecordReplica?,
        alreadySeen: MutableMap<RecordKey, MutableMap<String, Long>>,
    ): RecordReplica {
        val (actor, revision) = requireNotNull(RecordReplica.filename.matchEntire(previousName)).destructured
        val sequence = revision.toLong()
        check(successor != null && successor.device == actor && successor.sequence > sequence) { "无法读回设备记录，请重试" }
        // 旧远端副本被清理后，最新版仍包含未改动的行与删除标记。已改动的行只继承旧版本
        // 的已读范围，让本机离线变更与真正更新的远端版本继续按并发修改合并。
        val unchanged = successor.edits.filter { (key, edit) ->
            val seen = edit.clock.getValue(actor) <= sequence
            if (!seen) alreadySeen.getOrPut(key) { mutableMapOf() }[actor] = sequence
            seen
        }
        return successor.copy(sequence = sequence, clearedAt = 0L, edits = unchanged, historyFloor = emptyMap())
    }

    /** 部分 WebDAV 账号只获准访问 records 子目录，旧入口仍在可读时参与迁移。 */
    private inline fun <T> optionalLegacyAccess(block: () -> T): T? = try {
        block()
    } catch (error: WebDavException) {
        if (error.status != 403) throw error
        null
    }

    private suspend fun pruneOldVersions(
        device: String, current: String, remote: RecordFiles, listed: List<String>, published: Boolean,
        legacy: RecordFiles?, rootNames: Set<String>,
    ) {
        fun versions(names: Collection<String>) = buildMap {
            for (name in names) {
                val parts = RecordReplica.filename.matchEntire(name)?.groupValues ?: continue
                if (parts[1] == device) parts[2].toLongOrNull()?.let { put(name, it) }
            }
        }
        val sequence = requireNotNull(RecordReplica.filename.matchEntire(current)).groupValues[2].toLong()
        val outdated = versions(listed).filterValues { it < sequence }.keys
        val rootVersions = versions(rootNames)
        val rootSequence = rootVersions.values.maxOrNull()
        val rootHead = rootVersions.entries.singleOrNull { it.value == rootSequence }
        val obsoleteInRoot = rootHead?.let { head -> rootVersions.filterValues { it < head.value }.keys }.orEmpty()
        if (outdated.isEmpty() && obsoleteInRoot.isEmpty()) return
        // 只有新版本可列出且内容可读时，才回收本机早期版本。清理失败不阻塞同步。
        try {
            val visible = if (published) current in remote.listNames() else remote.read(current) == cachedText(current)
            if (!visible) return
            outdated.take(8).forEach { remote.deleteFile(it) }
            // 旧版仍可能访问根目录。仅当最新根目录副本仍完整时才删除更早版本。
            if (legacy != null && rootHead != null && obsoleteInRoot.isNotEmpty()) {
                val text = legacy.read(rootHead.key) ?: return
                if (runCatching { RecordReplica.decode(rootHead.key, text) }.isSuccess) {
                    obsoleteInRoot.take(8).forEach { legacy.deleteFile(it) }
                }
            }
        } catch (_: IOException) {
        }
    }
}

private fun JSONObject?.decisions() = this?.let { it.keys().asSequence().associateWith(it::getBoolean) }.orEmpty()
