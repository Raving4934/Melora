package com.leyu.melora.ui.settings

import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.playback.withPersistableTreeAccess
import com.leyu.melora.playback.local.LocalMediaScanner
import com.leyu.melora.playback.local.LocalMediaScanPhase
import com.leyu.melora.playback.local.LocalMediaScanTasks
import com.leyu.melora.ui.common.runCatchingCancellable
import com.leyu.melora.playback.local.LocalMediaStore
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 本地歌曲设置页：
 * - 本地媒体库索引状态与一键全盘扫描
 * - 扫描过滤规则（安卓媒体库、排除短音频/小音频）
 * - 自定义目录树管理（添加后自动关闭系统媒体库）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalMusicSettingsSubPage(split: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val useMediaStore by MeloraSettings.localUseMediaStore.collectAsStateWithLifecycle()
    val folders by MeloraSettings.localFolders.collectAsStateWithLifecycle()
    val excludeShort by MeloraSettings.localExcludeShort.collectAsStateWithLifecycle()
    val excludeSmall by MeloraSettings.localExcludeSmall.collectAsStateWithLifecycle()
    val scanState by LocalMediaScanTasks.state.collectAsStateWithLifecycle()
    val songs by LocalMediaStore.songs.collectAsStateWithLifecycle()
    var hasAllFilesAccess by remember { mutableStateOf(isAllFilesAccessGranted()) }
    var permissionPending by rememberSaveable { mutableStateOf(false) }
    var rescanAfterPermission by rememberSaveable { mutableStateOf(false) }
    val busy = scanState.running || permissionPending

    fun startScan(rescanIfRunning: Boolean = false) {
        LocalMediaScanTasks.request(context, rescanIfRunning)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionPending = false
        val rescan = rescanAfterPermission
        rescanAfterPermission = false
        if (granted) {
            startScan(rescanIfRunning = rescan)
        } else {
            PlaybackController.postMessage(context, "未获得音频读取权限，无法扫描本地歌曲")
        }
    }

    val allFilesAccessLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        hasAllFilesAccess = isAllFilesAccessGranted()
        PlaybackController.postMessage(
            context,
            if (hasAllFilesAccess) "已获得所有文件访问权限" else "未获得所有文件访问权限",
        )
    }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            val permissionError = "无法保留所选文件夹权限，请重新选择目录"
            val app = context.applicationContext
            scope.launch {
                runCatchingCancellable {
                    withContext(Dispatchers.IO) {
                        val path = uri.toString()
                        val changed = app.contentResolver.withPersistableTreeAccess(uri, permissionError) { alreadyAuthorized ->
                            if (alreadyAuthorized && path in MeloraSettings.localFolders.value) false
                            else MeloraSettings.addLocalFolder(path) || !alreadyAuthorized
                        }
                        // 目录已提交就交给应用任务，不能等切回已可能离开的页面后才发起扫描。
                        if (changed) LocalMediaScanTasks.request(app, rescanIfRunning = true)
                        changed
                    }
                }.onSuccess { changed ->
                    if (!changed) PlaybackController.postMessage(context, "此文件夹已添加")
                }.onFailure {
                    PlaybackController.postMessage(context, it.message ?: permissionError)
                }
            }
        }
    }

    fun openAllFilesAccessSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val appSettings = Intent(
            AndroidSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            "package:${context.packageName}".toUri(),
        )
        runCatching { allFilesAccessLauncher.launch(appSettings) }
            .recoverCatching {
                allFilesAccessLauncher.launch(Intent(AndroidSettings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
            .onFailure { PlaybackController.postMessage(context, "无法打开所有文件访问权限设置") }
    }

    fun requestScan(rescanIfRunning: Boolean = false) {
        if (permissionPending) {
            rescanAfterPermission = rescanAfterPermission || rescanIfRunning
            return
        }
        if (!rescanIfRunning && LocalMediaScanTasks.state.value.running) return
        val permission = LocalMediaScanner.missingAudioPermission(context)
        if (permission == null) startScan(rescanIfRunning) else {
            permissionPending = true
            rescanAfterPermission = rescanIfRunning
            permissionLauncher.launch(permission)
        }
    }

    val compact = LocalCompactSettingsForm.current
    val supportsFileAccess = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val scanButtonWidth = with(LocalDensity.current) { 20.dp + 60.sp.toDp() }
    val compactRowPadding = if (compact) {
        Modifier.heightIn(min = SettingsCompactRowHeight).padding(horizontal = 16.dp, vertical = 2.dp)
    } else Modifier
    val scan: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth().then(compactRowPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!compact) {
                SettingsRowIcon(DuotoneIcons.Local)
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "本地音乐索引",
                    fontSize = 15.sp,
                    lineHeight = if (compact) 20.sp else TextUnit.Unspecified,
                    fontWeight = FontWeight.Medium,
                    color = SettingsTextMain,
                )
                Text(
                    text = when {
                        permissionPending -> "等待音频读取权限…"
                        scanState.phase == LocalMediaScanPhase.Scanning -> "正在扫描本地音频…"
                        scanState.phase == LocalMediaScanPhase.Enriching ->
                            "正在识别音频信息 ${scanState.completed}/${scanState.total}"
                        songs.isNotEmpty() -> "已收录 ${songs.size} 首设备音频"
                        else -> "尚未收录本地音频"
                    } + if (scanState.rescanPending) "；将按新设置再次扫描" else "",
                    fontSize = 12.sp,
                    lineHeight = if (compact) 17.sp else TextUnit.Unspecified,
                    color = SettingsTextSub,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Surface(
                onClick = { if (!busy) requestScan() },
                enabled = !busy,
                modifier = if (compact) Modifier.width(scanButtonWidth) else Modifier,
                shape = RoundedCornerShape(10.dp),
                color = if (busy) MeloraAppearance.softFill else MeloraAppearance.tintBlue,
            ) {
                Text(
                    text = when {
                        permissionPending -> "等待授权…"
                        scanState.phase == LocalMediaScanPhase.Scanning -> "扫描中…"
                        scanState.phase == LocalMediaScanPhase.Enriching -> "识别中…"
                        else -> "开始扫描"
                    },
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    fontWeight = FontWeight.Bold,
                    color = if (busy) SettingsTextSub else SettingsBrandBlue,
                    modifier = Modifier.padding(horizontal = if (compact) 10.dp else 14.dp, vertical = 7.dp),
                )
            }
        }
    }
    val fileAccess: @Composable () -> Unit = {
        SettingsEntryItem(
            icon = if (compact) null else SettingsIcons.Folder,
            title = "管理所有文件",
            desc = when {
                compact -> "删除本地媒体、写入歌曲信息"
                hasAllFilesAccess -> "已授权；便于删除本地媒体及写入歌曲信息"
                else -> "未授权；开启后可直接管理共享存储中的本地媒体文件"
            },
            status = when {
                !compact -> null
                hasAllFilesAccess -> "已授权"
                else -> "未授权"
            },
            onClick = ::openAllFilesAccessSettings,
        )
    }
    val directorySettings: @Composable () -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth().then(compactRowPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "自定义目录",
                    fontSize = 15.sp,
                    lineHeight = if (compact) 20.sp else TextUnit.Unspecified,
                    fontWeight = FontWeight.Medium,
                    color = SettingsTextMain,
                )
                Text(
                    text = when {
                        folders.isNotEmpty() -> "扫描以下文件夹（共 ${folders.size} 个）"
                        useMediaStore -> if (compact) "尚未添加，当前使用系统媒体库" else "尚未添加自定义目录，当前使用系统媒体库"
                        else -> "尚未启用任何本地音乐目录"
                    },
                    fontSize = 12.sp,
                    lineHeight = if (compact) 17.sp else TextUnit.Unspecified,
                    color = SettingsTextSub,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            Surface(
                onClick = { context.launchSystemFilePicker { folderPicker.launch(null) } },
                shape = RoundedCornerShape(10.dp),
                color = MeloraAppearance.tintBlue,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        SettingsIcons.AddFolder,
                        contentDescription = null,
                        tint = SettingsBrandBlue,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        "添加",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = SettingsBrandBlue,
                    )
                }
            }
        }

        if (folders.isNotEmpty()) {
            val padding = if (compact) Modifier.padding(horizontal = 16.dp) else Modifier
            SettingsDivider(padding.padding(vertical = 10.dp))
            Column(padding.padding(bottom = if (compact) 12.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                folders.forEach { tree ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MeloraAppearance.softFill)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SettingsRowIcon(SettingsIcons.Folder, slot = 30.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = displayTreeName(tree),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = SettingsTextMain,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = decodedPath(tree),
                                fontSize = 11.sp,
                                color = SettingsTextSub,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 1.dp),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            onClick = {
                                MeloraSettings.updateLocalFolders(folders - tree)
                                startScan(rescanIfRunning = true)
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = MeloraAppearance.tintRed,
                        ) {
                            Text(
                                text = "移除",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFDC2626),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    SettingsForm(split) {
        section("本地媒体库")
        item {
            SettingsCard(contentPadding = PaddingValues(if (compact) 0.dp else 16.dp)) {
                scan()
                if (compact) {
                    if (supportsFileAccess) {
                        SettingsDivider(Modifier.padding(horizontal = 16.dp))
                        fileAccess()
                    }
                    SettingsDivider(Modifier.padding(horizontal = 16.dp))
                    directorySettings()
                }
            }
        }

        if (!compact && supportsFileAccess) {
            section("文件访问权限")
            item { SettingsCard(contentPadding = PaddingValues(0.dp)) { fileAccess() } }
        }

        section("扫描过滤规则", trailing = true)
        item {
            SettingsCard(contentPadding = PaddingValues(vertical = 4.dp)) {
                SwitchItem(
                    "使用安卓媒体库",
                    if (compact) "添加自定义目录后会自动关闭"
                    else "自动索引系统媒体库中已收录的音乐；添加自定义目录后会自动关闭",
                    useMediaStore,
                ) {
                    MeloraSettings.updateLocalUseMediaStore(it)
                    requestScan(rescanIfRunning = true)
                }
                SettingsDivider(Modifier.padding(horizontal = 14.dp))
                SwitchItem(
                    "排除短音频",
                    if (compact) "跳过时长小于 60 秒的音频"
                    else "跳过时长小于 60 秒的音频（如通知提示音、语音消息）",
                    excludeShort,
                ) {
                    MeloraSettings.updateLocalExcludeShort(it)
                    requestScan(rescanIfRunning = true)
                }
                SettingsDivider(Modifier.padding(horizontal = 14.dp))
                SwitchItem(
                    "排除小音频",
                    if (compact) "跳过体积小于 1 MB 的音频"
                    else "跳过体积小于 1 MB 的音频（如缓存片段、短铃声）",
                    excludeSmall,
                ) {
                    MeloraSettings.updateLocalExcludeSmall(it)
                    requestScan(rescanIfRunning = true)
                }
            }
        }

        section("歌词匹配", trailing = compact)
        item("local-lyrics-preference") {
            val wordLyrics by MeloraSettings.localFillWordLyrics.collectAsStateWithLifecycle()
            SettingsCard(contentPadding = PaddingValues(vertical = 4.dp)) {
                SwitchItem(
                    title = "优先获取逐字歌词",
                    subtitle = "播放和补全时优先匹配逐字歌词，找不到时用普通歌词",
                    checked = wordLyrics,
                    onCheckedChange = MeloraSettings::updateLocalFillWordLyrics,
                )
            }
        }

        section("信息补全（实验性）", trailing = true)
        item("local-fill-settings") { LocalFillSettingsCard() }

        if (!compact) {
            section("自定义扫描目录")
            item { SettingsCard { directorySettings() } }
        }
    }
}

private fun isAllFilesAccessGranted(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

private fun displayTreeName(tree: String): String {
    val decoded = decodedPath(tree)
    return decoded.substringAfterLast('/').substringAfterLast(':').ifBlank { "自定义目录" }
}

private fun decodedPath(tree: String): String {
    val decoded = runCatching { android.net.Uri.decode(tree) }.getOrDefault(tree)
    return decoded.substringAfterLast("tree/").substringBefore("/document")
}
