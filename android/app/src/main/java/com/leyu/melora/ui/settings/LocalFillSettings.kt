package com.leyu.melora.ui.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.LocalFillFields
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraSheetActionBar
import com.leyu.melora.ui.common.MeloraSheetForm
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import com.leyu.melora.ui.theme.currentMeloraSheetPalette

private data class FillFieldOption(val flag: Int, val label: String, val icon: () -> ImageVector)

private val fillFieldOptions = listOf(
    FillFieldOption(LocalFillFields.ARTIST, "歌手") { DuotoneIcons.Account },
    FillFieldOption(LocalFillFields.ALBUM, "专辑") { DuotoneIcons.Vinyl },
    FillFieldOption(LocalFillFields.YEAR, "年份") { DuotoneIcons.Calendar },
    FillFieldOption(LocalFillFields.COVER, "封面") { DuotoneIcons.Picture },
    FillFieldOption(LocalFillFields.LYRICS, "歌词") { DuotoneIcons.Lyrics },
)

@Composable
internal fun LocalFillSettingsCard() {
    val enabled by MeloraSettings.localAutoFillInfo.collectAsStateWithLifecycle()
    val fields by MeloraSettings.localFillFields.collectAsStateWithLifecycle()
    val writeFile by MeloraSettings.localFillWriteFile.collectAsStateWithLifecycle()
    val wifiOnly by MeloraSettings.localFillWifiOnly.collectAsStateWithLifecycle()
    var showFields by rememberSaveable { mutableStateOf(false) }
    val dividerPadding = Modifier.padding(horizontal = 14.dp)

    SettingsCard(contentPadding = PaddingValues(vertical = 4.dp)) {
        SwitchItem(
            title = "播放时补全缺失信息",
            subtitle = "在线匹配所选信息，保留已有内容",
            checked = enabled,
            onCheckedChange = MeloraSettings::updateLocalAutoFillInfo,
        )
        SettingsDivider(dividerPadding)
        SettingsEntryItem(
            title = "补全内容",
            desc = fillFieldOptions.filter { fields and it.flag != 0 }
                .joinToString("、") { it.label }.ifEmpty { "未选择补全内容" },
            onClick = { showFields = true },
        )
        SettingsDivider(dividerPadding)
        SettingsChoiceMenu(
            title = "保存方式",
            subtitle = if (writeFile) "切歌后写入，需文件权限" else "原音频文件保持不变",
            value = writeFile,
            options = listOf(false, true),
            label = { if (it) "同时写入音频文件" else "仅保存到曲库" },
            onSelect = MeloraSettings::updateLocalFillWriteFile,
        )
        SettingsDivider(dividerPadding)
        SwitchItem(
            title = "仅在 Wi-Fi 下补全",
            checked = wifiOnly,
            onCheckedChange = MeloraSettings::updateLocalFillWifiOnly,
        )
    }

    if (showFields) {
        LocalFillFieldsSheet(
            current = fields,
            onDismiss = { showFields = false },
            onSave = MeloraSettings::updateLocalFillFields,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LocalFillFieldsSheet(current: Int, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    val title = "补全内容"
    var draft by rememberSaveable(current) { mutableIntStateOf(current) }
    val sheet = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    val close = rememberSheetDismiss(sheet)
    MeloraBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        val palette = currentMeloraSheetPalette()
        MeloraSheetForm(
            modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp)
                .padding(start = 20.dp, end = 20.dp, bottom = 18.dp)
                .semantics { paneTitle = title },
            header = {
                Text(
                    title,
                    modifier = Modifier.padding(bottom = 12.dp).semantics { heading() },
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textMain,
                )
            },
            actions = {
                MeloraSheetActionBar(
                    secondaryText = "取消",
                    onSecondary = { close(onDismiss) },
                    primaryText = "保存",
                    onPrimary = {
                        val selected = draft
                        close {
                            onSave(selected)
                            onDismiss()
                        }
                    },
                    primaryEnabled = draft != current,
                    modifier = Modifier.padding(top = 14.dp),
                    minHeight = 46.dp,
                    stackWhenLabelsOverflow = true,
                )
            },
        ) { bodyModifier ->
            SettingsSheetCheckCard(bodyModifier) {
                fillFieldOptions.forEachIndexed { index, (flag, label, icon) ->
                    SettingsSheetCheckRow(
                        label = label,
                        icon = icon(),
                        checked = draft and flag != 0,
                        dividerBefore = index > 0,
                    ) { checked ->
                        draft = if (checked) draft or flag else draft and flag.inv()
                    }
                }
            }
        }
    }
}
