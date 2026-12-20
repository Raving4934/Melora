package com.leyu.melora.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.playback.LocalFillFields
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraSheetActionBar
import com.leyu.melora.ui.common.MeloraSheetForm
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.common.rememberSheetDismiss
import com.leyu.melora.ui.theme.currentMeloraSheetPalette

private val fillFieldOptions = listOf(
    LocalFillFields.ARTIST to "歌手",
    LocalFillFields.ALBUM to "专辑",
    LocalFillFields.YEAR to "年份",
    LocalFillFields.COVER to "封面",
    LocalFillFields.LYRICS to "歌词",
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
            desc = fillFieldOptions.filter { (flag, _) -> fields and flag != 0 }
                .joinToString("、") { it.second }.ifEmpty { "未选择补全内容" },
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
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp)
                .semantics { paneTitle = title },
            header = {
                Text(
                    title,
                    modifier = Modifier.padding(bottom = 8.dp).semantics { heading() },
                    fontSize = 19.sp,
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
                    modifier = Modifier.padding(top = 12.dp),
                    stackWhenLabelsOverflow = true,
                )
            },
        ) { bodyModifier ->
            Column(bodyModifier.fillMaxWidth()) {
                fillFieldOptions.forEachIndexed { index, (flag, label) ->
                    if (index > 0) SettingsDivider(Modifier.padding(horizontal = 12.dp))
                    val checked = draft and flag != 0
                    Row(
                        Modifier.fillMaxWidth()
                            .toggleable(value = checked, role = Role.Checkbox) { draft = draft xor flag }
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            label,
                            modifier = Modifier.weight(1f),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textMain,
                        )
                        Checkbox(
                            checked = checked,
                            onCheckedChange = null,
                            colors = CheckboxDefaults.colors(checkedColor = palette.brand, uncheckedColor = palette.textSub),
                        )
                    }
                }
            }
        }
    }
}
