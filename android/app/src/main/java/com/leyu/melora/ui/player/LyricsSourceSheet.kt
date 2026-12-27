package com.leyu.melora.ui.player

import androidx.compose.foundation.border
import com.leyu.melora.ui.theme.MeloraAppearance

import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.MeloraAlertDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.*
import com.leyu.melora.playback.local.LocalTagFiller
import com.leyu.melora.playback.local.tagExtension
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraSheetHandle
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.sourceAliasDisplay
import com.leyu.melora.ui.theme.WithMeloraSheetTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 来源选择不写音频；物理写入只有独立确认按钮才能发起。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricsSourceSheet(track: UiTrack, localFile: LocalPlaybackFile?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val colors = LocalPlayerColors.current
    val scope = rememberCoroutineScope()
    val local = localFile?.song
    val publication by PlaybackController.lyricPublication.collectAsStateWithLifecycle()
    val audioUid = track.audioUid
    var choice by remember(audioUid) { mutableStateOf<LyricChoice?>(null) }
    var embedded by remember(audioUid) { mutableStateOf<PlayerLyric?>(null) }
    var candidate by remember(audioUid) { mutableStateOf<PlayerLyric?>(null) }
    var loading by remember(audioUid) { mutableStateOf(true) }
    var choosing by remember(audioUid) { mutableStateOf(false) }
    var writing by remember(audioUid) { mutableStateOf(false) }
    val findCandidate: suspend (Boolean) -> Unit = { force ->
        try {
            candidate = recoverableOrNull { LyricRepository.candidate(context, track, localFile, force = force) }
        } finally { loading = false }
    }
    LaunchedEffect(audioUid) {
        choice = withContext(Dispatchers.IO) { LyricRepository.sourceChoice(context, audioUid) }
        embedded = LyricRepository.embedded(context, track, localFile)
        findCandidate(false)
    }
    // 正文允许继续显示旧值，写入只认可当前文件和所选来源已经发布的快照。
    val writable = publication?.takeIf {
        !loading && !choosing && localFile != null && localFile.cue == null && local?.tagExtension() != null &&
            it.uid == audioUid && it.localFile?.uri == localFile.uri && it.localFile.cue == null &&
            it.choice == choice && it.lyric?.uid == audioUid && it.lyric.lines.isNotEmpty()
    }
    var confirmWrite by remember(writable) { mutableStateOf(false) }
    WithMeloraSheetTheme(darkTheme = colors.isDark) {
        MeloraBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.sheetBackground,
            dragHandle = { MeloraSheetHandle(color = colors.textSecondary.copy(alpha = 0.35f), width = 32.dp) },
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 12.dp)
                .testTag("lyrics-source-sheet"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("歌词来源", color = colors.textPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(enabled = !loading && !choosing && !writing,
                        onClick = {
                            if (loading || choosing || writing) return@TextButton
                            loading = true
                            scope.launch {
                                findCandidate(true)
                                PlaybackController.refreshLyrics(audioUid)
                            }
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.textPrimary, disabledContentColor = colors.textSecondary),
                        contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.width(100.dp).heightIn(min = 48.dp).testTag("lyrics-source-search")) {
                        Icon(DuotoneIcons.Reload, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("重新查找", fontSize = 13.sp)
                    }
                }
                LyricsCandidateSummary(track, candidate, loading)
                if (localFile != null) {
                    val selectedMode = remember(choice, candidate) { choice?.selectedMode(candidate) }
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(colors.cardSurface)
                        .then(if (MeloraAppearance.isEInk) Modifier.border(MeloraAppearance.cardBorder, RoundedCornerShape(16.dp)) else Modifier)
                        .padding(4.dp).selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
                        LyricSourceMode.entries.forEach { option ->
                            val enabled = choice != null && !choosing && !writing && when (option) {
                                LyricSourceMode.Auto -> true
                                LyricSourceMode.Embedded -> embedded != null
                                LyricSourceMode.Matched -> !loading && candidate?.lines?.any { it.words.isNotEmpty() } == true
                            }
                            val isSelected = selectedMode == option
                            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) colors.textPrimary else Color.Transparent)
                                .selectable(selected = isSelected, enabled = enabled, role = Role.RadioButton) {
                                    if (choosing || writing) return@selectable
                                    val selected = candidate
                                    choosing = true
                                    scope.launch {
                                        try {
                                            val saved = recoverableOrNull {
                                                LyricRepository.chooseSource(context, audioUid, option, selected)
                                            }
                                            if (saved != null) {
                                                choice = saved
                                                PlaybackController.refreshLyrics(audioUid)
                                            } else PlaybackController.postMessage(context, "无法保存歌词选择，请重试")
                                        } finally { choosing = false }
                                    }
                                }.testTag("lyrics-source-${option.storageValue}").padding(horizontal = 4.dp, vertical = 10.dp),
                                contentAlignment = Alignment.Center) {
                                Text(when (option) {
                                    LyricSourceMode.Auto -> "自动"
                                    LyricSourceMode.Embedded -> "内嵌"
                                    LyricSourceMode.Matched -> "匹配逐字"
                                }, color = if (isSelected) colors.sheetBackground else colors.textPrimary.copy(alpha = if (enabled) 1f else 0.4f),
                                    fontSize = 13.sp, fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal)
                            }
                        }
                    }
                    Text(when {
                        localFile.cue != null -> "CUE 分轨共用音频文件，无法单独写入歌词。"
                        local == null -> "将当前文件加入本地曲库后即可写入歌词。"
                        local.tagExtension() == null -> "支持 MP3、FLAC、M4A/MP4、Ogg、APE、WAV、WMA 和 DSF。"
                        choosing || loading || publication == null -> "正在获取歌词，完成后即可确认写入。"
                        writable == null -> "当前来源暂无可写歌词，请重新查找或切换来源。"
                        choice?.mode == LyricSourceMode.Embedded -> "只使用歌曲文件里的歌词，不使用匹配结果。"
                        choice?.mode == LyricSourceMode.Matched -> "重查不会替换已固定的歌词，点选「匹配逐字」可更新。"
                        else -> "优先使用同名外挂歌词，其次使用内嵌歌词。仅为能对齐的原句补充逐字时间。"
                    }, color = colors.textSecondary, fontSize = 12.sp, lineHeight = 18.sp, minLines = 2, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                    FilledTonalButton(enabled = writable != null && !writing, onClick = { confirmWrite = true },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("lyrics-source-write")
                            .then(if (MeloraAppearance.isEInk) Modifier.border(MeloraAppearance.cardBorder, RoundedCornerShape(14.dp)) else Modifier),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = colors.cardSurface, contentColor = colors.textPrimary,
                            disabledContainerColor = colors.cardSurface, disabledContentColor = colors.textPrimary.copy(alpha = 0.4f))) {
                        Text("写入当前歌词", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
            if (confirmWrite && writable != null) MeloraAlertDialog(
                onDismissRequest = { confirmWrite = false }, containerColor = colors.sheetBackground,
                shape = RoundedCornerShape(22.dp),
                title = { Text("写入歌词？", color = colors.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
                text = { Text("只更新歌词，保留其它标签。普通歌词作为兼容底稿，同时保存完整逐字数据（若有）。\n\n为避免影响播放，当前文件会在切歌或清空播放队列后写入，系统可能再请求授权。",
                    color = colors.textSecondary, fontSize = 14.sp, lineHeight = 20.sp) },
                confirmButton = {
                    TextButton(onClick = {
                        confirmWrite = false
                        val lyric = writable.lyric ?: return@TextButton
                        val active = PlaybackController.state.value
                        if (writing || choosing || loading || PlaybackController.lyricPublication.value !== writable ||
                            active.current?.audioUid != audioUid || active.localPlaybackFile?.uri != localFile?.uri ||
                            active.localPlaybackFile?.cue != localFile?.cue
                        ) return@TextButton
                        writing = true
                        scope.launch {
                            try {
                                val message = recoverableOrNull {
                                    withContext(Dispatchers.IO) { LocalTagFiller.requestLyricWrite(context, track, lyric, local) }
                                } ?: "无法排队写入歌词，请重试"
                                PlaybackController.postMessage(context, message)
                            } finally { writing = false }
                        }
                    }, modifier = Modifier.testTag("lyrics-source-confirm-write")) {
                        Text("确认写入", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = { TextButton(onClick = { confirmWrite = false }) { Text("取消", color = colors.textSecondary) } },
            )
        }
    }
}

/** 固定两行歌曲信息和一行状态，不展示歌词首行，加载完成也不推挤下方控件。 */
@Composable
internal fun LyricsCandidateSummary(track: UiTrack, candidate: PlayerLyric?, loading: Boolean) {
    val fixedLineStyle = LocalTextStyle.current.copy(platformStyle = PlatformTextStyle(includeFontPadding = false))
    val titleStyle = fixedLineStyle.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
    // 使用相同排版器测量两行，不能把合计 sp 当高度（大字号是非线性缩放）。
    val titleHeight = with(LocalDensity.current) { rememberTextMeasurer().measure("国Ag\n国Ag", titleStyle).size.height.toDp() }
    Column(Modifier.fillMaxWidth().testTag("lyrics-source-candidate"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(listOf(candidate?.title ?: track.title, candidate?.artist ?: track.artist).filter(String::isNotBlank).joinToString(" · "),
            style = titleStyle, color = LocalPlayerColors.current.textPrimary, modifier = Modifier.height(titleHeight),
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(when {
            loading -> "正在查找匹配歌词…"
            candidate == null -> "暂未找到匹配，保留原有歌词"
            else -> "${sourceAliasDisplay(candidate.source, platformLabel(candidate.source))} · ${if (candidate.lines.any { it.words.isNotEmpty() }) "逐字歌词" else "普通歌词"}"
        }, style = fixedLineStyle.copy(color = LocalPlayerColors.current.textSecondary, fontSize = 12.sp, lineHeight = 18.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
