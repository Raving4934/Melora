package com.leyu.melora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.R
import com.leyu.melora.playback.AudioEffects
import com.leyu.melora.playback.AudioOutputMode
import com.leyu.melora.playback.AudioOutputSignal
import com.leyu.melora.playback.EqProfiles
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ParametricEq
import com.leyu.melora.playback.PcmEffectsEngine
import com.leyu.melora.ui.common.ChromeScaffold
import com.leyu.melora.ui.common.DuotoneIcons
import com.leyu.melora.ui.common.LocalPageActive
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.PageBackHandler
import com.leyu.melora.ui.common.SheetAction
import com.leyu.melora.ui.common.SheetActionTitle
import com.leyu.melora.ui.common.chromeContentPadding
import com.leyu.melora.ui.common.chromeTitleHeight
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.theme.MeloraAppearance
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

private enum class ProfileAction { Add, Import, Create, Edit, More, Copy, Rename, Delete }

@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
internal fun EqProfilePage(onBack: () -> Unit) {
    val profiles by MeloraSettings.eqProfiles.collectAsStateWithLifecycle()
    val output by AudioOutputSignal.eqDevice.collectAsStateWithLifecycle()
    val mode by MeloraSettings.audioOutputMode.collectAsStateWithLifecycle()
    val rate by MeloraSettings.pcmSampleRate.collectAsStateWithLifecycle()
    val device = output?.key
    val names = profiles.savedNames
    val active = LocalPageActive.current && mode != AudioOutputMode.BitPerfect
    var action by rememberSaveable(profiles, device, active) { mutableStateOf<ProfileAction?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var initial by rememberSaveable(stateSaver = EqDraftSaver) { mutableStateOf(AudioEffects.flat.equalizer) }
    val dismiss = { action = null }
    val add = { action = ProfileAction.Add }
    val titleHeight = chromeTitleHeight()
    PageBackHandler(onBack = onBack)
    ChromeScaffold(
        expectedTopBarHeight = titleHeight,
        topBar = {
            SubPageTopBar(stringResource(R.string.eq_library), titleHeight, onBack) {
                IconButton(enabled = active, onClick = add) {
                    Icon(MeloraIcons.Add, stringResource(R.string.eq_add), tint = MeloraAppearance.titleAction)
                }
            }
        },
    ) {
        if (names.isEmpty()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(chromeContentPadding(PaddingValues(24.dp))),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(DuotoneIcons.Tune, null, tint = SettingsTextSub)
                Text(stringResource(R.string.eq_empty), color = SettingsTextMain, fontWeight = FontWeight.Medium)
                TextButton(enabled = active, onClick = add) { Text(stringResource(R.string.eq_add)) }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(300.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = chromeContentPadding(PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp)),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(names, key = { it }) { key ->
                    val label = key.ifEmpty { stringResource(R.string.eq_default) }
                    SettingsCard(contentPadding = PaddingValues(0.dp)) {
                        Column(
                            Modifier.fillMaxWidth().clickable(enabled = active, role = Role.Button) {
                                name = key
                                action = ProfileAction.Edit
                            }.padding(start = 16.dp, top = 4.dp, end = 8.dp, bottom = 14.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(label, Modifier.weight(1f), fontSize = 16.sp, color = SettingsTextMain,
                                    fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (profiles.isProfileActive(key, device)) {
                                    Text(stringResource(R.string.eq_current), color = MeloraAppearance.brand, fontSize = 12.sp)
                                }
                                IconButton(enabled = active, onClick = { name = key; action = ProfileAction.More }) {
                                    Icon(MeloraIcons.More, stringResource(R.string.eq_more, label), tint = SettingsTextSub)
                                }
                            }
                            EqCurvePreview(profiles.profiles.getValue(key), rate.takeIf { it > 0 } ?: 48_000)
                        }
                    }
                }
            }
        }
    }

    val current = action ?: return
    if (!active) return
    val full = profiles.profiles.size >= EqProfiles.MAX_PROFILES
    val saved = profiles.profiles[name]
    fun persist(value: EqProfiles) {
        MeloraSettings.updateEqProfiles(value)
        dismiss()
    }
    when (current) {
        ProfileAction.Add, ProfileAction.More -> {
            val adding = current == ProfileAction.Add
            MeloraBottomSheet(onDismissRequest = dismiss,
                sheetState = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
                    SheetActionTitle(null, if (adding) stringResource(R.string.eq_add)
                        else name.ifEmpty { stringResource(R.string.eq_default) }, Modifier.padding(horizontal = 20.dp))
                    if (full) Text(stringResource(R.string.eq_full, EqProfiles.MAX_PROFILES - 1),
                        Modifier.padding(20.dp), color = SettingsTextSub)
                    if (adding && !full) {
                        SheetAction(DuotoneIcons.Tune, stringResource(R.string.eq_new)) {
                            initial = AudioEffects.flat.equalizer
                            action = ProfileAction.Create
                        }
                        SheetAction(DuotoneIcons.Download, stringResource(R.string.dsp_eq_import)) {
                            action = ProfileAction.Import
                        }
                    }
                    if (!adding) {
                        if (!full) SheetAction(DuotoneIcons.Copy, stringResource(R.string.eq_copy)) { action = ProfileAction.Copy }
                        if (name.isNotEmpty()) {
                            SheetAction(DuotoneIcons.Rename, stringResource(R.string.eq_rename)) { action = ProfileAction.Rename }
                            SheetAction(DuotoneIcons.Trash, stringResource(R.string.eq_delete), destructive = true) {
                                action = ProfileAction.Delete
                            }
                        }
                    }
                }
            }
        }
        ProfileAction.Import -> AutoEqImportDialog(dismiss) { initial = it; action = ProfileAction.Create }
        ProfileAction.Copy -> if (saved != null) EqNameDialog(profiles, R.string.eq_copy, onDismiss = dismiss) {
            persist(profiles.create(it, saved))
        }
        ProfileAction.Rename -> EqNameDialog(profiles, R.string.eq_rename, name, dismiss) {
            persist(profiles.rename(name, it))
        }
        ProfileAction.Delete -> DspEditorSheet(R.string.eq_delete, R.string.eq_delete, true, dismiss,
            { persist(profiles.remove(name)) }) {
            Text(stringResource(R.string.eq_confirm_delete, name), color = SettingsTextSub)
        }
        ProfileAction.Create, ProfileAction.Edit -> {
            val creating = current == ProfileAction.Create
            val start = if (creating) initial else saved ?: return
            var naming by rememberSaveable { mutableStateOf(false) }
            var pending by rememberSaveable(stateSaver = EqDraftSaver) { mutableStateOf(start) }
            val audience = rememberEqAudition(profiles, device, profiles.forDevice(device))
            if (naming) {
                EqNameDialog(profiles, R.string.dsp_save, onDismiss = { naming = false }) {
                    persist(profiles.create(it, pending))
                }
            } else {
                ParametricEqEditor(pending, dismiss, listen = audience,
                    title = if (creating) R.string.eq_new else R.string.eq_edit, creating = creating) {
                    if (creating) { pending = it; naming = true } else persist(profiles.edit(name, it))
                }
            }
        }
    }
}

@Composable
internal fun EqNameDialog(
    profiles: EqProfiles, action: Int, original: String = "", onDismiss: () -> Unit, onName: (String) -> Unit,
) {
    val input = rememberTextFieldState(original)
    val name = input.text.toString().trim()
    val valid = profiles.available(name, original.takeIf { it.isNotEmpty() })
    val full = original.isEmpty() && profiles.profiles.size >= EqProfiles.MAX_PROFILES
    DspEditorSheet(action, action, !full && valid && name != original, onDismiss, { onName(name) }) {
        OutlinedTextField(
            state = input, inputTransformation = InputTransformation.maxLengthReject(EqProfiles.MAX_NAME),
            modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.eq_name)) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            lineLimits = TextFieldLineLimits.SingleLine, isError = full || name.isNotEmpty() && !valid,
            supportingText = {
                if (full) Text(stringResource(R.string.eq_full, EqProfiles.MAX_PROFILES - 1))
                else if (name.isNotEmpty() && !valid) Text(stringResource(R.string.eq_name_error))
            },
        )
    }
}

@Composable
private fun EqCurvePreview(eq: ParametricEq, rate: Int) {
    val values = remember(eq, rate) {
        val low = ln(ParametricEq.FREQUENCY_HZ.start.toDouble())
        val span = ln(minOf(rate / 2.0, ParametricEq.FREQUENCY_HZ.endInclusive.toDouble())) - low
        val frequencies = DoubleArray(129) { exp(low + span * it / 128) }
        PcmEffectsEngine.equalizerResponseDb(eq.copy(enabled = true), rate, frequencies)
    }
    val ink = MeloraAppearance.isEInk
    val color = if (ink) SettingsTextMain else MeloraAppearance.brand
    Spacer(Modifier.fillMaxWidth().padding(end = 8.dp).height(50.dp).drawWithCache {
        val range = maxOf(8.0, values.maxOf { abs(it) }) * 2.25
        val curve = Path()
        values.forEachIndexed { index, gain ->
            val x = index * size.width / values.lastIndex
            val y = size.height * (.5f - (gain / range).toFloat())
            if (index == 0) curve.moveTo(x, y) else curve.lineTo(x, y)
        }
        val area = Path().apply { addPath(curve); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
        val wash = Brush.verticalGradient(listOf(color.copy(alpha = .16f), Color.Transparent))
        val line = Stroke(1.6.dp.toPx())
        onDrawBehind {
            drawLine(color.copy(alpha = .18f), Offset(0f, center.y), Offset(size.width, center.y))
            if (!ink) drawPath(area, wash)
            drawPath(curve, color, style = line)
        }
    })
}
