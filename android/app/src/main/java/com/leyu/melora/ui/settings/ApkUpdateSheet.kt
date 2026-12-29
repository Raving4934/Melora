package com.leyu.melora.ui.settings

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.leyu.melora.BuildConfig
import com.leyu.melora.R
import com.leyu.melora.playback.ApkUpdatePhase
import com.leyu.melora.playback.ApkUpdateState
import com.leyu.melora.playback.UpdateChecker
import com.leyu.melora.playback.formatCacheBytes
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.MeloraSheetList
import com.leyu.melora.ui.common.MeloraWaitingIndicator
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import com.leyu.melora.ui.theme.MeloraAppearance
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ApkUpdateSheet(
    state: ApkUpdateState,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onInstall: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheet = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val close = rememberSheetDismiss(sheet)
    val release = state.release
    val available = release?.hasUpdate == true
    // 没有发布或本地构建更高时，不把另一版本的日志和日期归给已安装版本。
    val current = remember(release) {
        release != null && !release.hasUpdate && release.latestVersion.startsWith("android-v") &&
            UpdateChecker.compareVersions(release.latestVersion.removePrefix("android-v"), release.currentVersion) == 0
    }
    var expanded by rememberSaveable(release?.latestVersion) { mutableStateOf(false) }
    val canExpand = current && !release?.releaseNotes.isNullOrBlank()
    val showNotes = available || (canExpand && expanded)
    val context = LocalContext.current
    val color = SettingsBrandBlue
    val source = if (showNotes) release.releaseNotes else null
    val notes = remember(source, context, color) {
        if (source.isNullOrBlank()) emptyList() else parseReleaseNotes(source, color, context::openProjectLink)
    }
    val title = stringResource(R.string.app_update_title)
    val list = key(release?.latestVersion) { rememberLazyListState() }
    MeloraBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        containerColor = MeloraAppearance.sheetCard,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().semantics { paneTitle = title }) {
            // 可用高度已经扣除了系统安全区和把手。窄窗、大字和长错误提示让整张抽屉一起滚动。
            val pin = with(LocalDensity.current) {
                maxHeight >= 146.dp + 22.sp.toDp() * 10 && maxWidth >= 260.dp * fontScale &&
                    state.message.orEmpty().let { it.length < 64 && '\n' !in it }
            }
            val inset = if (maxWidth < 350.dp) 16.dp else 22.dp
            val limit = if (pin) minOf(800.dp, maxHeight * 0.9f) else maxHeight
            val divider = SettingsTextSub.copy(alpha = if (MeloraAppearance.isEInk) 0.25f else 0.13f)
            MeloraSheetList(
                modifier = Modifier.heightIn(max = limit).padding(horizontal = inset),
                listModifier = Modifier.testTag("update-notes").then(
                    if (MeloraAppearance.isEInk || !pin) Modifier
                    else Modifier.animateContentSize(tween(220)).readingEdges(list),
                ),
                state = list,
                pinControls = pin,
                header = {
                    UpdateHeader(state, current) { close(onDismiss) }
                    if (showNotes) HorizontalDivider(color = divider)
                },
                actions = {
                    HorizontalDivider(color = divider)
                    if (available) {
                        UpdateActions(state, onDownload, onCancel, onInstall)
                    } else {
                        CheckActions(state.phase, canExpand, expanded, { expanded = !expanded }, onCheck)
                    }
                },
            ) {
                if (showNotes) {
                    itemsIndexed(notes, contentType = { _, note -> note.kind }) { index, note ->
                        UpdateNote(note, first = index == 0)
                    }
                    if (notes.isEmpty()) {
                        item {
                            Text(stringResource(R.string.app_update_no_notes), Modifier.padding(top = 16.dp),
                                color = SettingsTextSub, fontSize = 14.sp)
                        }
                    }
                    item("release-history") { VersionHistoryLink() }
                }
            }
        }
    }
}

private fun Modifier.readingEdges(list: LazyListState): Modifier =
    graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithCache {
        val depth = minOf(16.dp.toPx(), size.height / 3f)
        val colors = listOf(Color.Black, Color.Transparent)
        val top = Brush.verticalGradient(colors, endY = depth)
        val bottom = Brush.verticalGradient(colors.reversed(), startY = size.height - depth, endY = size.height)
        onDrawWithContent {
            drawContent()
            if (depth > 0f && list.canScrollBackward) drawRect(top, blendMode = BlendMode.DstOut)
            if (depth > 0f && list.canScrollForward) drawRect(bottom, blendMode = BlendMode.DstOut)
        }
    }

@Composable
private fun UpdateHeader(state: ApkUpdateState, current: Boolean, onClose: () -> Unit) {
    val release = state.release
    val available = release?.hasUpdate == true
    val checking = state.phase == ApkUpdatePhase.Checking
    val failed = state.phase == ApkUpdatePhase.Failed
    val installed = release?.currentVersion ?: BuildConfig.VERSION_NAME
    val title = when {
        checking -> stringResource(R.string.app_update_checking)
        available -> stringResource(R.string.app_update_available, release.latestVersion.removePrefix("android-"))
        failed -> stringResource(R.string.app_update_check_failed)
        current -> stringResource(R.string.app_update_latest)
        else -> stringResource(R.string.app_update_none)
    }
    val locale = LocalResources.current.configuration.locales[0]
    val date = remember(release?.publishedDate, locale) {
        release?.publishedDate?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale))
    }?.let { stringResource(R.string.app_update_date, it) }
    val installedLabel = stringResource(R.string.app_update_current, installed)
    val detail = state.message ?: when {
        state.phase == ApkUpdatePhase.Ready -> stringResource(R.string.app_update_ready)
        state.phase == ApkUpdatePhase.PermissionRequired || state.phase == ApkUpdatePhase.AwaitingPermission ->
            stringResource(R.string.app_update_authorize)
        available -> listOfNotNull(date, installedLabel).joinToString(" · ")
        current -> listOfNotNull("v$installed", date).joinToString(" · ")
        else -> installedLabel
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val tint = if (failed) MeloraAppearance.accent else SettingsBrandBlue
        Box(Modifier.size(35.dp).background(tint.copy(alpha = 0.12f), CircleShape), contentAlignment = Alignment.Center) {
            if (checking) {
                MeloraWaitingIndicator(Modifier.size(19.dp), tint, 2.dp)
            } else {
                Icon(
                    when {
                        failed -> MeloraIcons.Close
                        available -> SettingsIcons.Update
                        current -> MeloraIcons.Check
                        else -> DuotoneIcons.Info
                    },
                    contentDescription = null, tint = tint, modifier = Modifier.size(22.dp),
                )
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, Modifier.semantics { heading() }, fontSize = 18.sp, lineHeight = 25.sp,
                fontWeight = FontWeight.SemiBold, color = SettingsTextMain)
            Text(detail, color = SettingsTextSub, fontSize = 13.sp, lineHeight = 19.sp)
        }
        IconButton(onClick = onClose) {
            Icon(MeloraIcons.Close, stringResource(R.string.app_update_close), Modifier.size(19.dp), SettingsTextSub)
        }
    }
}

@Composable
private fun UpdateNote(note: ReleaseNote, first: Boolean) {
    if (note.kind == NoteKind.Heading) {
        Text(note.text, Modifier.padding(top = if (first) 18.dp else 22.dp).semantics { heading() },
            color = SettingsTextMain, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 24.sp)
    } else {
        Row(Modifier.padding(top = if (first) 16.dp else 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (note.kind == NoteKind.Bullet) {
                val center = with(LocalDensity.current) { 11.5.sp.toDp() }
                Box(Modifier.padding(top = center - 2.dp).size(4.dp).background(MeloraAppearance.textMuted, CircleShape))
            }
            Text(note.text, color = SettingsTextMain.copy(alpha = if (MeloraAppearance.isEInk) 1f else 0.8f),
                fontSize = 14.sp, lineHeight = 23.sp)
        }
    }
}

@Composable
private fun VersionHistoryLink() {
    val context = LocalContext.current
    TextButton(
        onClick = { context.openProjectLink(UpdateChecker.RELEASES_PAGE_URL) },
        contentPadding = PaddingValues(0.dp),
    ) {
        Text(stringResource(R.string.app_update_releases), color = SettingsTextSub, fontSize = 14.sp)
        Icon(SettingsIcons.ExternalLink, null, Modifier.padding(start = 6.dp).size(14.dp), SettingsTextSub)
    }
}

@Composable
private fun CheckActions(
    phase: ApkUpdatePhase,
    canExpand: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    onCheck: () -> Unit,
) {
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (canExpand) {
            TextButton(onClick = onToggle, contentPadding = PaddingValues(0.dp)) {
                Text(stringResource(if (expanded) R.string.app_update_collapse else R.string.app_update_notes),
                    color = SettingsBrandBlue, fontSize = 14.sp)
                Icon(if (expanded) MeloraIcons.ChevronUp else MeloraIcons.ChevronDown, null,
                    Modifier.padding(start = 5.dp).size(16.dp), SettingsBrandBlue)
            }
        } else VersionHistoryLink()
        TextButton(onClick = onCheck, enabled = phase != ApkUpdatePhase.Checking, contentPadding = PaddingValues(0.dp)) {
            val color = if (phase == ApkUpdatePhase.Checking) MeloraAppearance.textMuted else SettingsTextSub
            Icon(DuotoneIcons.Reload, null, Modifier.size(17.dp), color)
            Text(stringResource(if (phase == ApkUpdatePhase.Failed) R.string.app_update_retry else R.string.app_update_check),
                Modifier.padding(start = 5.dp), color = color, fontSize = 14.sp)
        }
    }
}

@Composable
private fun UpdateActions(state: ApkUpdateState, onDownload: () -> Unit, onCancel: () -> Unit, onInstall: () -> Unit) {
    val phase = state.phase
    Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 16.dp).heightIn(min = 48.dp)
        .testTag("update-action"), contentAlignment = Alignment.Center) {
        if (phase == ApkUpdatePhase.Downloading || phase == ApkUpdatePhase.Verifying) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val total = state.totalBytes?.takeIf { it > 0L }
                    val status = when {
                        phase == ApkUpdatePhase.Verifying -> stringResource(R.string.app_update_verifying)
                        total == null -> stringResource(R.string.app_update_downloaded, formatCacheBytes(state.bytes))
                        else -> stringResource(R.string.app_update_downloading, formatCacheBytes(state.bytes), formatCacheBytes(total))
                    }
                    Text(status, fontSize = 13.sp, lineHeight = 19.sp, color = SettingsTextMain)
                    Text(stringResource(R.string.app_update_close_cancels), color = SettingsTextSub, fontSize = 12.sp, lineHeight = 18.sp)
                    val track = Modifier.fillMaxWidth().padding(top = 4.dp).height(4.dp)
                    if (total != null) {
                        LinearProgressIndicator(progress = { (state.bytes.toFloat() / total).coerceIn(0f, 1f) },
                            modifier = track, color = SettingsBrandBlue)
                    } else if (!MeloraAppearance.isEInk) {
                        LinearProgressIndicator(modifier = track, color = SettingsBrandBlue)
                    }
                }
                TextButton(onClick = onCancel) {
                    Text(stringResource(R.string.app_update_cancel), color = SettingsBrandBlue)
                }
            }
        } else {
            val (label, action) = when (phase) {
                ApkUpdatePhase.Available -> R.string.app_update_download to onDownload
                ApkUpdatePhase.Failed -> R.string.app_update_redownload to onDownload
                ApkUpdatePhase.Ready -> R.string.app_update_install to onInstall
                ApkUpdatePhase.InstallRequested -> R.string.app_update_installing to null
                else -> R.string.app_update_wait_permission to null
            }
            Button(
                onClick = action ?: {}, enabled = action != null, shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(stringResource(label), fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
