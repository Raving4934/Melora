package com.leyu.melora.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.BackupDestination
import com.leyu.melora.playback.BackupManager
import com.leyu.melora.playback.BackupSchedule
import com.leyu.melora.playback.BackupSection
import com.leyu.melora.playback.WebDavBackup
import com.leyu.melora.playback.WebDavConfig
import com.leyu.melora.playback.WebDavConfigStore
import com.leyu.melora.playback.WebDavException
import com.leyu.melora.playback.WebDavSync
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.enumNameSaver
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraSheetActionBar
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class FeedbackArea { BACKUPS, PREFERENCES, RECORDS }
private enum class BackupMenu { BACKUP, RESTORE }

private enum class BackupIgnoreMode(val title: String, val instructions: String) {
    BACKUP("备份时跳过", "手动和自动备份都会跳过已勾选的内容。至少保留一类。"),
    RESTORE("恢复时跳过", "恢复备份时会跳过已勾选的内容。"),
}

private val BackupSectionSelectionSaver = listSaver<Set<BackupSection>, String>(
    save = { sections -> sections.map(BackupSection::name) },
    restore = { names -> BackupSection.entries.filterTo(linkedSetOf()) { it.name in names } },
)

private val BackupDestination.label get() = when (this) {
    BackupDestination.OFF -> "关闭"
    BackupDestination.LOCAL -> "本地"
    BackupDestination.NETWORK -> "网络"
    BackupDestination.BOTH -> "本地和网络"
}
private val automaticDestinations = listOf(
    BackupDestination.BOTH, BackupDestination.LOCAL, BackupDestination.NETWORK, BackupDestination.OFF,
)

private fun automaticLabel(target: BackupDestination) = when (target) {
    BackupDestination.BOTH -> "备份至本地与网络"
    BackupDestination.LOCAL -> "备份至本地"
    BackupDestination.NETWORK -> "备份至网络"
    BackupDestination.OFF -> "关闭"
}

/** 恢复时从已授权的目录打开，也允许选择旧版导出的其它文件。 */
private class OpenBackupDocument(private val tree: Uri?) : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).apply {
            tree?.let {
                val root = DocumentsContract.buildDocumentUriUsingTree(it, DocumentsContract.getTreeDocumentId(it))
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, root)
            }
        }
}

private class CreateBackupRecoveryDocument : ActivityResultContracts.CreateDocument("application/zip") {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input).apply {
            if (input.endsWith(".json")) type = "application/json"
        }
}

@Composable
internal fun SyncSettingsSubPage(split: Boolean) {
    val context = LocalContext.current.applicationContext
    val requestAccess = rememberWebDavAccess()
    val scope = rememberCoroutineScope()
    val preferences by BackupSchedule.settings.collectAsStateWithLifecycle()
    val lastAutomatic by BackupSchedule.lastAutomaticResult.collectAsStateWithLifecycle()
    val recoveryAvailable by BackupManager.hasExportRecovery.collectAsStateWithLifecycle()
    val syncEnabled by WebDavSync.enabled.collectAsStateWithLifecycle()
    val syncStatus by WebDavSync.status.collectAsStateWithLifecycle()
    val syncConflicts by WebDavSync.conflicts.collectAsStateWithLifecycle()
    var saved by remember { mutableStateOf<WebDavConfig?>(null) }
    var ready by remember { mutableStateOf(false) }
    var busyAreas by remember { mutableStateOf(emptySet<FeedbackArea>()) }
    var notice by remember { mutableStateOf("") }
    var preferenceNotice by remember { mutableStateOf("") }
    var recordNotice by remember { mutableStateOf("") }
    var configNotice by remember { mutableStateOf("") }
    var showConflicts by rememberSaveable { mutableStateOf(false) }
    var menu by rememberSaveable(stateSaver = enumNameSaver<BackupMenu?>(BackupMenu.entries)) {
        mutableStateOf<BackupMenu?>(null)
    }
    var ignoreMode by rememberSaveable(stateSaver = enumNameSaver<BackupIgnoreMode?>(BackupIgnoreMode.entries)) {
        mutableStateOf<BackupIgnoreMode?>(null)
    }
    var pendingDirectoryTarget by rememberSaveable(
        stateSaver = enumNameSaver<BackupDestination?>(BackupDestination.entries),
    ) { mutableStateOf<BackupDestination?>(null) }
    var pendingAutomatic by rememberSaveable { mutableStateOf(false) }

    fun runAction(message: String, area: FeedbackArea = FeedbackArea.BACKUPS, action: suspend () -> String) {
        if (area in busyAreas) return
        fun report(text: String) {
            when (area) {
                FeedbackArea.BACKUPS -> notice = text
                FeedbackArea.PREFERENCES -> preferenceNotice = text
                FeedbackArea.RECORDS -> recordNotice = text
            }
        }
        busyAreas = busyAreas + area
        if (message.isNotBlank()) report(message)
        scope.launch {
            try {
                report(runCatchingCancellable { action() }.getOrElse { it.localizedMessage ?: "操作失败，请重试" })
            } finally {
                busyAreas = busyAreas - area
            }
        }
    }

    LaunchedEffect(context) {
        runCatchingCancellable { BackupSchedule.load(context) }
            .onFailure { notice = it.localizedMessage ?: "无法读取备份设置" }
        runCatchingCancellable { withContext(Dispatchers.IO) { WebDavConfigStore.load(context) } }
            .onSuccess { saved = it }.onFailure { configNotice = "无法读取已保存的 WebDAV 配置，请重新输入" }
        ready = true
    }

    suspend fun applyTarget(target: BackupDestination, automatic: Boolean): String {
        if (target.network) {
            val config = requireNotNull(saved) { "请先保存 WebDAV 配置" }
            try {
                requestAccess(config)
            } catch (denied: WebDavException) {
                // 手动双份备份独立报告结果，拒绝网络权限也要保留本地副本。
                if (automatic || !target.local) throw denied
            }
        }
        if (!automatic) return BackupSchedule.backupNow(context, target)
        BackupSchedule.setAutomatic(context, target)
        return if (target == BackupDestination.OFF) "自动备份已关闭" else "已开启每日备份至${target.label}"
    }

    val directoryPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val target = pendingDirectoryTarget
        val automatic = pendingAutomatic
        pendingDirectoryTarget = null
        pendingAutomatic = false
        if (uri != null) runAction("正在设置备份目录…", if (automatic) FeedbackArea.PREFERENCES else FeedbackArea.BACKUPS) {
            // 系统目录选择器可能跨越 Activity 重建。双份备份须等这一页的配置回读完成。
            if (target?.network == true) snapshotFlow { ready }.first { it }
            BackupSchedule.chooseDirectory(context, uri)
            if (target == null) "已设置本地备份目录" else applyTarget(target, automatic)
        }
    }
    val restorePicker = rememberLauncherForActivityResult(remember(preferences.directory) {
        OpenBackupDocument(preferences.directory)
    }) { uri ->
        if (uri != null) runAction("正在恢复备份…") { BackupManager.import(context, uri).getOrThrow() }
    }
    val recoveryPicker = rememberLauncherForActivityResult(remember { CreateBackupRecoveryDocument() }) { uri ->
        if (uri != null) runAction("正在导出副本…") { BackupManager.saveExportRecovery(context, uri).getOrThrow() }
    }

    fun openSystemPicker(open: () -> Unit) {
        context.launchSystemFilePicker(onUnavailable = {
            pendingDirectoryTarget = null
            pendingAutomatic = false
        }, launch = open)
    }

    fun selectTarget(target: BackupDestination, automatic: Boolean) {
        menu = null
        if (target.local && preferences.directory == null) {
            pendingDirectoryTarget = target
            pendingAutomatic = automatic
            openSystemPicker { directoryPicker.launch(null) }
        } else {
            runAction(if (automatic) "正在更新自动备份…" else "正在备份至${target.label}…",
                if (automatic) FeedbackArea.PREFERENCES else FeedbackArea.BACKUPS) {
                applyTarget(target, automatic)
            }
        }
    }

    val directoryLabel = remember(preferences.directory, preferences.directoryName) {
        val tree = preferences.directory
        if (tree?.authority == "com.android.externalstorage.documents" && DocumentsContract.isTreeUri(tree)) {
            val id = DocumentsContract.getTreeDocumentId(tree)
            val volume = id.substringBefore(':').let { if (it == "primary") "内部存储" else it }
            listOf(volume, id.substringAfter(':', "")).filter(String::isNotBlank).joinToString(" / ")
        } else preferences.directoryName
    }
    val recordsBusy = FeedbackArea.RECORDS in busyAreas
    val recordsAvailable = ready && !recordsBusy
    val preferencesAvailable = ready && FeedbackArea.PREFERENCES !in busyAreas
    val backupsAvailable = preferencesAvailable && FeedbackArea.BACKUPS !in busyAreas
    val compact = LocalCompactSettingsForm.current
    SettingsForm(split) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionCaption("WebDav设置", Modifier.weight(1f))
                Box(Modifier.padding(end = 6.dp).size(14.dp)) {
                    if (recordsBusy) {
                        val label = "正在处理 WebDAV 同步"
                        if (MeloraAppearance.isEInk) {
                            Icon(DuotoneIcons.Hourglass, contentDescription = label, tint = SettingsTextMain)
                        } else {
                            CircularProgressIndicator(
                                modifier = Modifier.semantics { contentDescription = label },
                                color = SettingsBrandBlue,
                                strokeWidth = 1.5.dp,
                            )
                        }
                    }
                }
            }
        }
        item {
            SettingsCard(contentPadding = PaddingValues(0.dp)) {
                WebDavConnectionEntry(config = saved, ready = ready, enabled = busyAreas.isEmpty()) {
                    saved = it
                    configNotice = ""
                    recordNotice = ""
                }
                OperationNotice(configNotice)
                SettingsDivider()
                SwitchItem("同步我的记录", "同步收藏、歌单、最近播放和听书断点",
                    syncEnabled, enabled = recordsAvailable && (syncEnabled || saved != null)) { value ->
                    runAction("", FeedbackArea.RECORDS) {
                        if (value) saved?.let { requestAccess(it) }
                        WebDavSync.setEnabled(context, value)
                        ""
                    }
                }
                if (syncEnabled) {
                    SettingsDivider()
                    SettingsEntryItem(DuotoneIcons.Sync, "立即同步",
                        syncStatus.ifBlank { "等待同步" },
                        enabled = recordsAvailable && saved != null) {
                        runAction("", FeedbackArea.RECORDS) {
                            saved?.let { requestAccess(it) }
                            WebDavSync.syncNow(context)
                            ""
                        }
                    }
                    if (syncConflicts.isNotEmpty()) {
                        SettingsDivider()
                        SettingsEntryItem(
                            icon = DuotoneIcons.Sync,
                            title = "处理同步冲突",
                            desc = "${syncConflicts.size} 项记录需要你选择",
                            enabled = recordsAvailable && saved != null,
                            onClick = { showConflicts = true },
                        )
                    }
                }
                OperationNotice(recordNotice)
            }
        }
        section("备份设置", trailing = true)
        item {
            SettingsCard(contentPadding = PaddingValues(0.dp)) {
                SettingsChoiceMenu(
                    title = "自动备份",
                    subtitle = "选择每日备份的保存位置",
                    value = preferences.automatic,
                    options = automaticDestinations,
                    label = ::automaticLabel,
                    onSelect = { selectTarget(it, automatic = true) },
                    enabled = preferencesAvailable,
                    optionEnabled = { !it.network || saved != null },
                )
                if (preferences.automatic != BackupDestination.OFF) OperationNotice(lastAutomatic.orEmpty())
                SettingsDivider()
                SwitchItem("仅保留最新本地备份", checked = preferences.keepLatest, enabled = preferencesAvailable) {
                    runAction("", FeedbackArea.PREFERENCES) {
                        BackupSchedule.setKeepLatest(context, it)
                        ""
                    }
                }
                for (mode in BackupIgnoreMode.entries) {
                    val ignored = if (mode == BackupIgnoreMode.RESTORE) preferences.restoreIgnored else preferences.backupIgnored
                    SettingsDivider()
                    SettingsEntryItem(
                        title = mode.title,
                        status = when {
                            ignored == null -> "请重新设置"
                            ignored.isEmpty() -> null
                            else -> "已跳过 ${ignored.size} 类"
                        },
                        enabled = preferencesAvailable && FeedbackArea.BACKUPS !in busyAreas,
                    ) {
                        preferenceNotice = ""
                        ignoreMode = mode
                    }
                }
                OperationNotice(preferenceNotice)
            }
        }
        section("备份与恢复", trailing = compact)
        item {
            SettingsCard(contentPadding = PaddingValues(0.dp)) {
                SettingsEntryItem(SettingsIcons.Folder, "本地备份目录",
                    directoryLabel ?: "选择保存备份的文件夹", enabled = backupsAvailable) {
                    openSystemPicker { directoryPicker.launch(preferences.directory) }
                }
                SettingsDivider()
                SettingsEntryItem(SettingsIcons.Backup, "备份", "按备份设置保存 ZIP 文件", enabled = backupsAvailable) { menu = BackupMenu.BACKUP }
                SettingsDivider()
                SettingsEntryItem(SettingsIcons.Restore, "恢复", "从本地或网络备份按跳过配置恢复", enabled = backupsAvailable) { menu = BackupMenu.RESTORE }
                if (recoveryAvailable) {
                    SettingsDivider()
                    SettingsEntryItem(SettingsIcons.Folder, "另存上次保留的原文件副本", enabled = backupsAvailable) {
                        scope.launch {
                            runCatchingCancellable { BackupManager.recoveryFileName(context) }
                                .onSuccess { name -> openSystemPicker { recoveryPicker.launch(name) } }
                                .onFailure { notice = it.localizedMessage ?: "无法读取原文件副本" }
                        }
                    }
                }
                OperationNotice(notice)
            }
        }
    }

    if (showConflicts && syncEnabled) {
        RecordConflictSheet(syncConflicts, onDismiss = { showConflicts = false }) { choices ->
            saved?.let { requestAccess(it) }
            WebDavSync.resolve(context, choices)
        }
    }
    ignoreMode?.takeIf { ready }?.let { mode ->
        val forRestore = mode == BackupIgnoreMode.RESTORE
        BackupIgnoreSheet(
            mode = mode,
            initialIgnored = if (forRestore) preferences.restoreIgnored else preferences.backupIgnored,
            onDismiss = { ignoreMode = null },
            onSave = { ignored -> BackupSchedule.setIgnoredSections(context, forRestore, ignored) },
        )
    }
    menu?.let { action ->
        val restoring = action == BackupMenu.RESTORE
        BackupDestinationSheet(
            restore = restoring,
            networkReady = saved != null,
            onDismiss = { menu = null },
            networkRestoreConfig = saved.takeIf { restoring },
            recordsSyncEnabled = syncEnabled,
            onSelectNetworkBackup = { config, entry ->
                menu = null
                runAction("正在恢复备份…") {
                    requestAccess(config)
                    WebDavBackup.restore(context, config, entry)
                }
            },
        ) { target ->
            menu = null
            if (restoring) openSystemPicker { restorePicker.launch(arrayOf("*/*")) }
            else selectTarget(target, automatic = false)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackupIgnoreSheet(
    mode: BackupIgnoreMode,
    initialIgnored: Set<BackupSection>?,
    onDismiss: () -> Unit,
    onSave: suspend (Set<BackupSection>) -> Unit,
) {
    var ignored by rememberSaveable(mode, initialIgnored, stateSaver = BackupSectionSelectionSaver) {
        mutableStateOf(initialIgnored.orEmpty())
    }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val sheet = rememberMeloraBottomSheetState(skipPartiallyExpanded = true) {
        it != SheetValue.Hidden || !saving || saved
    }
    val close = rememberSheetDismiss(sheet)
    val editable = !saving && sheet.targetValue != SheetValue.Hidden
    val canSave = editable && ignored != initialIgnored &&
        (mode == BackupIgnoreMode.RESTORE || ignored.size < BackupSection.entries.size)

    MeloraBottomSheet(
        onDismissRequest = { if (!saving || saved) onDismiss() },
        sheetState = sheet,
    ) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().heightIn(max = 580.dp)
                .padding(start = 20.dp, end = 20.dp, bottom = 18.dp)
                .semantics { paneTitle = mode.title },
        ) {
            val density = LocalDensity.current
            val scroll = rememberScrollState()
            // 底栏按两行按钮文案预留高度；主体至少保留五行文字的可视空间。
            // 短窗口或大字下整张表单一起滚动，避免固定内容把选择区域压到零高。
            val actionHeight = maxOf(48.dp, with(density) { 18.sp.toDp() } * 2 + 16.dp)
            val pinActions = maxHeight >= with(density) { 24.sp.toDp() } * 5 + actionHeight + 14.dp
            val body: @Composable () -> Unit = {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        mode.title,
                        modifier = Modifier.weight(1f).semantics { heading() },
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SettingsTextMain,
                    )
                    Text(
                        text = if (ignored.isEmpty()) "全部包含" else "已跳过 ${ignored.size} 类",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = SettingsTextSub,
                        maxLines = 1,
                    )
                }
                Text(
                    mode.instructions,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = SettingsTextSub,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                )
                SettingsSheetCheckCard {
                    BackupSection.entries.forEachIndexed { index, section ->
                        val skipped = section in ignored
                        SettingsSheetCheckRow(
                            label = section.label,
                            icon = section.icon,
                            checked = skipped,
                            dividerBefore = index > 0,
                            modifier = Modifier.semantics {
                                stateDescription = if (skipped) "已跳过" else "已包含"
                            },
                            enabled = editable,
                        ) { checked ->
                            ignored = if (checked) ignored + section else ignored - section
                        }
                    }
                }
                failure?.let {
                    Text(
                        it,
                        fontSize = 12.5.sp,
                        color = SettingsTextSub,
                        modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            val actions: @Composable () -> Unit = {
                Spacer(Modifier.height(14.dp))
                MeloraSheetActionBar(
                    secondaryText = "取消",
                    onSecondary = { close(onDismiss) },
                    primaryText = "保存",
                    onPrimary = {
                        if (saving || !canSave) return@MeloraSheetActionBar
                        saving = true
                        failure = null
                        scope.launch {
                            try {
                                runCatchingCancellable { onSave(ignored) }
                                    .onSuccess {
                                        saved = true
                                        close(onDismiss)
                                    }
                                    .onFailure { failure = it.localizedMessage ?: "无法保存备份设置，请重试" }
                            } finally {
                                if (!saved) saving = false
                            }
                        }
                    },
                    secondaryEnabled = editable,
                    primaryEnabled = canSave,
                    primaryWorking = saving,
                    minHeight = 46.dp,
                )
            }
            if (pinActions) {
                Column(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(scroll)) { body() }
                    actions()
                }
            } else {
                Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
                    body()
                    actions()
                }
            }
        }
    }
}

private val BackupSection.icon get() = when (this) {
    BackupSection.SETTINGS -> DuotoneIcons.Tune
    BackupSection.FAVORITES -> DuotoneIcons.Heart
    BackupSection.PLAYLISTS -> DuotoneIcons.Playlist
    BackupSection.RECENT_PLAYS -> DuotoneIcons.History
    BackupSection.SEARCH_HISTORY -> DuotoneIcons.Search
    BackupSection.PLAYBACK_PROGRESS -> DuotoneIcons.Book
    BackupSection.SOURCES -> DuotoneIcons.AudioSource
}

@Composable
private fun OperationNotice(text: String) {
    if (text.isNotBlank()) Text(text, color = SettingsTextSub, fontSize = 13.sp,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite })
}
