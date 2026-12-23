package com.leyu.melora.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import com.leyu.melora.playback.PcmEffectsEngine
import com.leyu.melora.playback.openPickedDocument
import com.leyu.melora.playback.readBoundedBytes
import com.leyu.melora.ui.common.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.SliderDefaults
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.testTag
import com.leyu.melora.playback.PlaybackController
import com.leyu.melora.ui.player.AudioEffectsBottomSheet
import com.leyu.melora.ui.player.playerColorsFor
import com.leyu.melora.ui.common.DuotoneIcons
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.error
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import kotlin.math.roundToInt
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.leyu.melora.R
import com.leyu.melora.playback.AudioOutputMode
import com.leyu.melora.playback.AudioOutputSignal
import com.leyu.melora.playback.EqProfiles
import com.leyu.melora.playback.MeloraSettings
import com.leyu.melora.playback.ParametricEq
import com.leyu.melora.playback.ReplayGainMode
import com.leyu.melora.playback.decodeParametricEqSettings
import com.leyu.melora.playback.encodeSettings
import com.leyu.melora.ui.common.LocalPageActive
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.leyu.melora.playback.AudioEffects
import com.leyu.melora.ui.common.MeloraBottomSheet
import com.leyu.melora.ui.common.MeloraIcons
import com.leyu.melora.ui.common.MeloraSheetActionBar
import com.leyu.melora.ui.common.MeloraSheetForm
import com.leyu.melora.ui.common.SheetActionTitle
import com.leyu.melora.ui.common.SheetTagChip
import com.leyu.melora.ui.common.rememberMeloraBottomSheetState
import com.leyu.melora.ui.theme.currentMeloraSheetPalette
import com.leyu.melora.ui.theme.meloraSwitchColors
import org.json.JSONObject

@Composable
internal fun PlaybackOutputSettings(outputMode: AudioOutputMode) {
    val rate by MeloraSettings.pcmSampleRate.collectAsStateWithLifecycle()
    val gain by MeloraSettings.replayGainMode.collectAsStateWithLifecycle()
    val active = LocalPageActive.current && outputMode != AudioOutputMode.BitPerfect
    val res = LocalResources.current
    SettingsCard(contentPadding = PaddingValues(vertical = 4.dp)) {
        SettingsChoiceMenu(
            title = stringResource(R.string.audio_output_mode_title),
            subtitle = stringResource(R.string.dsp_output_hint),
            value = outputMode,
            options = AudioOutputMode.entries,
            label = { res.getString(it.title) },
            onSelect = MeloraSettings::updateAudioOutputMode,
            optionSubtitle = { res.getString(it.hint) },
        )
        SettingsDivider(Modifier.padding(horizontal = 14.dp))
        SettingsChoiceMenu(
            title = stringResource(R.string.dsp_sample_rate),
            subtitle = stringResource(R.string.dsp_sample_rate_hint),
            value = rate,
            options = MeloraSettings.PCM_SAMPLE_RATES,
            label = {
                if (it == 0) res.getString(R.string.dsp_source_rate)
                else res.getString(R.string.dsp_khz, (it / 1000f).editText())
            },
            enabled = active,
            onSelect = MeloraSettings::updatePcmSampleRate,
        )
        SettingsDivider(Modifier.padding(horizontal = 14.dp))
        SettingsChoiceMenu(
            title = stringResource(R.string.dsp_replay_gain),
            subtitle = stringResource(R.string.dsp_replay_gain_hint),
            value = gain,
            options = ReplayGainMode.entries,
            label = {
                res.getString(when (it) {
                    ReplayGainMode.Off -> R.string.dsp_off
                    ReplayGainMode.Track -> R.string.dsp_replay_gain_track
                    ReplayGainMode.Album -> R.string.dsp_replay_gain_album
                })
            },
            enabled = active,
            optionSubtitle = {
                res.getString(when (it) {
                    ReplayGainMode.Off -> R.string.dsp_gain_off_hint
                    ReplayGainMode.Track -> R.string.dsp_gain_track_hint
                    ReplayGainMode.Album -> R.string.dsp_gain_album_hint
                })
            },
            onSelect = MeloraSettings::updateReplayGainMode,
        )
    }
}

@Composable
internal fun PlaybackDspSettings(outputMode: AudioOutputMode) {
    val profiles by MeloraSettings.eqProfiles.collectAsStateWithLifecycle()
    val output by AudioOutputSignal.eqDevice.collectAsStateWithLifecycle()
    val device = output?.key
    val name = profiles.nameFor(device)
    val selected = profiles.output(device)
    val active = LocalPageActive.current && outputMode != AudioOutputMode.BitPerfect
    var tuning by rememberSaveable(active) { mutableStateOf(false) }
    val res = LocalResources.current
    SettingsCard(contentPadding = PaddingValues(vertical = 4.dp)) {
        SettingsEntryItem(
            title = stringResource(R.string.dsp_tone_title),
            desc = stringResource(
                if (outputMode == AudioOutputMode.BitPerfect) R.string.dsp_bypassed else R.string.dsp_eq_hint,
            ),
            status = stringResource(selected.toneTitle),
            enabled = active,
            onClick = { tuning = true },
        )
        SettingsDivider(Modifier.padding(horizontal = 14.dp))
        SettingsChoiceMenu(
            title = stringResource(R.string.eq_profile),
            value = name,
            options = profiles.profiles.keys.toList(),
            label = { it.ifEmpty { res.getString(R.string.eq_default) } },
            enabled = active && profiles.profiles.size > 1,
            onSelect = { MeloraSettings.updateEqProfiles(profiles.choose(it, device)) },
        )
        SettingsDivider(Modifier.padding(horizontal = 14.dp))
        SwitchItem(
            title = stringResource(R.string.eq_bind),
            subtitle = output?.let { stringResource(R.string.eq_output, it.label) } ?: stringResource(R.string.eq_no_output),
            labelEndPadding = 12.dp,
            checked = device != null && device in profiles.bindings,
            enabled = active && device != null,
            onCheckedChange = { enabled ->
                if (device != null) MeloraSettings.updateEqProfiles(profiles.bind(device, enabled))
            },
        )
    }

    if (active && tuning) {
        val player by PlaybackController.state.collectAsStateWithLifecycle()
        val palette = currentMeloraSheetPalette()
        AudioEffectsBottomSheet(player.playing, onDismiss = { tuning = false },
            colors = playerColorsFor(palette.isDark, eInk = palette.isEInk))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EqProfileDialog(
    profiles: EqProfiles, name: String, device: String?, draft: ParametricEq?,
    onCancel: () -> Unit, dismiss: () -> Unit,
) {
    var deleting by rememberSaveable { mutableStateOf(false) }
    val input = rememberTextFieldState(if (draft == null) name else "")
    val value = input.text.toString().trim()
    val valid = profiles.available(value, name.takeIf { draft == null })
    val full = profiles.profiles.size >= EqProfiles.MAX_PROFILES
    fun save(updated: EqProfiles) {
        MeloraSettings.updateEqProfiles(updated)
        dismiss()
    }
    if (deleting) {
        DspEditorSheet(R.string.eq_manage, R.string.eq_delete, true, { deleting = false }, { save(profiles.remove(name)) }) {
            Text(stringResource(R.string.eq_confirm_delete, name), color = currentMeloraSheetPalette().textMain)
        }
        return
    }
    DspEditorSheet(R.string.eq_manage, R.string.eq_duplicate, !full && profiles.available(value),
        onCancel, {
            val copy = profiles.duplicate(value, device)
            save(if (draft == null) copy else copy.edit(value, draft))
        }) {
        OutlinedTextField(
            state = input,
            inputTransformation = InputTransformation.maxLengthReject(EqProfiles.MAX_NAME),
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.eq_name)) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            lineLimits = TextFieldLineLimits.SingleLine,
            isError = value.isNotEmpty() && !valid,
            supportingText = {
                when {
                    value.isNotEmpty() && !valid -> Text(stringResource(R.string.eq_name_error))
                    full -> Text(stringResource(R.string.eq_full, EqProfiles.MAX_PROFILES))
                    else -> Text(stringResource(R.string.eq_copy_hint))
                }
            },
        )
        if (draft == null && name.isNotEmpty()) {
            TextButton(onClick = { save(profiles.rename(name, value)) }, enabled = valid && value != name) {
                Text(stringResource(R.string.eq_rename))
            }
            TextButton(onClick = { deleting = true }) { Text(stringResource(R.string.eq_delete)) }
        }
    }
}

private val EqDraftSaver = Saver<ParametricEq, String>(
    save = { it.encodeSettings().toString() },
    restore = { decodeParametricEqSettings(JSONObject(it)) },
)

@Composable
internal fun ProfileEditor(profiles: EqProfiles, name: String, device: String?, dismiss: () -> Unit) {
    val restore: (() -> Unit)? = if (name !in profiles.quick) null else ({
        MeloraSettings.updateEqProfiles(profiles.restore(name))
        dismiss()
    })
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    LifecycleResumeEffect(profiles, device) {
        onPauseOrDispose { AudioEffects.preview.value = null }
    }
    val initial = profiles.effective(name)
    ParametricEqEditor(initial, dismiss, listen = { draft, original ->
        if (lifecycle == Lifecycle.State.RESUMED) {
            AudioEffects.preview.value = if (draft == initial && !original) null
                else AudioEffects.Preview(profiles, device, draft, original)
        }
    }, restore = restore, profileAction = { draft, cancel ->
        EqProfileDialog(profiles, name, device, draft, cancel, dismiss)
    }) {
        MeloraSettings.updateEqProfiles(profiles.edit(name, it))
        dismiss()
    }
}

private enum class EqAction { Import, Profile }

@Composable
internal fun ParametricEqEditor(
    profile: ParametricEq, onDismiss: () -> Unit,
    listen: (ParametricEq, Boolean) -> Unit,
    restore: (() -> Unit)? = null,
    profileAction: (@Composable (ParametricEq?, () -> Unit) -> Unit)? = null,
    onSave: (ParametricEq) -> Unit,
) {
    var draft by rememberSaveable(profile, stateSaver = EqDraftSaver) { mutableStateOf(profile) }
    val preamp = rememberSaveable(profile, saver = TextFieldState.Saver) { TextFieldState(profile.preampDb.editText()) }
    var editingBand by rememberSaveable(profile) { mutableIntStateOf(-1) }
    var action by rememberSaveable(profile) { mutableStateOf<EqAction?>(null) }
    var advanced by rememberSaveable(profile) { mutableStateOf(false) }
    val fixedRate by MeloraSettings.pcmSampleRate.collectAsStateWithLifecycle()
    val sampleRate = fixedRate.takeIf { it > 0 } ?: 48_000
    val preampDb = preamp.text.eqNumber(ParametricEq.PREAMP_DB)
    val validDraft = preampDb?.let { draft.copy(enabled = draft.enabled || it != draft.preampDb, preampDb = it) }
    val graph = if (!advanced && draft.bands.isEmpty()) draft.copy(bands = AudioEffects.flat.equalizer.bands) else draft
    if (action == EqAction.Import) {
        AutoEqImportDialog(onDismiss = { action = null }, onImport = {
            draft = it
            preamp.setTextAndPlaceCursorAtEnd(it.preampDb.editText())
            action = null
        })
        return
    }
    if (action != null && profileAction != null && validDraft != null) {
        profileAction(validDraft.takeUnless { it == profile }) { action = null }
        return
    }
    if (editingBand >= 0 && validDraft != null) {
        val index = editingBand
        val old = graph.bands.getOrNull(index)
        val initial = old ?: ParametricEq.Band()
        fun withBand(band: ParametricEq.Band): ParametricEq = if (band == old) draft else graph.copy(
            enabled = true,
            bands = graph.bands.toMutableList().apply { if (index == size) add(band) else set(index, band) },
        )
        val removeBand: (() -> Unit)? = if (old == null) null else ({
            draft = draft.copy(bands = draft.bands.toMutableList().apply { removeAt(index) })
            editingBand = -1
        })
        EqBandDialog(
            initial, sampleRate, gainOnly = !advanced, onDismiss = { editingBand = -1 }, onRemove = removeBand,
            listen = { listen(it, false) },
            preview = { band ->
                if (band == initial) validDraft else band?.let { withBand(it).copy(preampDb = validDraft.preampDb) }
            },
        ) { band ->
            draft = withBand(band)
            editingBand = -1
        }
        return
    }

    val palette = currentMeloraSheetPalette()
    val compare = remember { MutableInteractionSource() }
    val pressed by compare.collectIsPressedAsState()
    var latched by remember(validDraft, advanced) { mutableStateOf(false) }
    val original = pressed || latched
    SideEffect { validDraft?.let { listen(it, original) } }
    val enableLabel = stringResource(R.string.dsp_eq_enabled)
    DspEditorSheet(
        title = R.string.dsp_eq,
        action = if (restore != null && (validDraft ?: draft).enabled) R.string.dsp_replace else R.string.dsp_save,
        canConfirm = validDraft != null && validDraft != profile,
        onDismiss = onDismiss,
        onConfirm = { validDraft?.let(onSave) },
        trailing = {
            val current = validDraft ?: draft
            Switch(current.enabled, { draft = current.copy(enabled = it) },
                modifier = Modifier.semantics { contentDescription = enableLabel }, colors = meloraSwitchColors())
        },
    ) {
        EqModeSelector(advanced, validDraft != null) { advanced = it }
        EqResponseChart(validDraft, sampleRate)
        if (!advanced) {
            GraphicEqualizer(graph, onEditGain = { editingBand = it }) { draft = it.copy(enabled = true) }
        } else {
            EqNumberField(R.string.dsp_eq_preamp, preamp, ParametricEq.PREAMP_DB)
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            EqTool(R.string.dsp_reset, DuotoneIcons.Undo) {
                draft = draft.copy(preampDb = 0f, bands = draft.bands.map { it.copy(gainDb = 0f) })
                preamp.setTextAndPlaceCursorAtEnd("0")
            }
            if (restore != null) EqTool(R.string.dsp_restore, null, onClick = restore)
            val tint = when {
                validDraft == null -> palette.textMuted
                original -> if (palette.isEInk) Color.White else palette.sheet
                else -> palette.brand
            }
            Row(
                Modifier.clip(RoundedCornerShape(24.dp))
                    .background(if (original) palette.brand else if (palette.isEInk) palette.softFill else palette.brand.copy(alpha = 0.09f))
                    .testTag("eq-compare").semantics {
                        selected = original
                        onClick { latched = !latched; true }
                    }
                    .clickable(interactionSource = compare, indication = null, enabled = validDraft != null,
                        role = Role.Button) { latched = false }
                    .heightIn(min = 44.dp).padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(DuotoneIcons.Headphones, null, Modifier.size(17.dp), tint = tint)
                // 两种文案占同一块空间，按下和松开时整行工具都不移动。
                Box(contentAlignment = Alignment.Center) {
                    for (playingOriginal in listOf(false, true)) {
                        val shown = original == playingOriginal
                        Text(
                            stringResource(if (playingOriginal) R.string.dsp_listening else R.string.dsp_compare),
                            modifier = if (shown) Modifier else Modifier.clearAndSetSemantics { },
                            color = if (shown) tint else Color.Transparent,
                            fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
        if (advanced) {
            HorizontalDivider(color = palette.textMain.copy(alpha = if (palette.isEInk) 0.3f else 0.08f))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                EqTool(R.string.dsp_eq_add_band, MeloraIcons.Add,
                    draft.bands.size < ParametricEq.MAX_BANDS && validDraft != null) { editingBand = draft.bands.size }
                EqTool(R.string.dsp_eq_import, DuotoneIcons.Download) { action = EqAction.Import }
                if (profileAction != null) {
                    EqTool(if (validDraft == profile) R.string.eq_manage else R.string.eq_duplicate,
                        DuotoneIcons.Copy, validDraft != null) { action = EqAction.Profile }
                }
            }
            if (draft.bands.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(if (palette.isEInk) palette.softFill else palette.sheetCard.copy(alpha = 0.62f))) {
                    draft.bands.forEachIndexed { index, band ->
                        if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 14.dp),
                            color = palette.textMain.copy(alpha = if (palette.isEInk) 0.32f else 0.06f))
                        EqBandRow(index, band, enabled = validDraft != null) { editingBand = index }
                    }
                }
            }
        }
    }
}

@Composable
private fun EqModeSelector(advanced: Boolean, valid: Boolean, select: (Boolean) -> Unit) {
    val palette = currentMeloraSheetPalette()
    Row(
        Modifier.fillMaxWidth().selectableGroup().background(palette.segmentTrack, RoundedCornerShape(24.dp))
            .padding(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (parametric in listOf(false, true)) {
            val active = advanced == parametric
            val enabled = parametric || valid
            val fill = when {
                !active -> Color.Transparent
                palette.isEInk -> Color.Black
                else -> palette.segmentThumb
            }
            Text(
                stringResource(if (parametric) R.string.dsp_parametric else R.string.dsp_graphic),
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(22.dp)).background(fill)
                    .selectable(active, enabled = enabled, role = Role.Tab) { select(parametric) }
                    .padding(horizontal = 6.dp, vertical = 11.dp),
                color = when {
                    !enabled -> palette.textMuted
                    !active -> palette.textSub
                    palette.isEInk -> Color.White
                    else -> palette.brand
                },
                textAlign = TextAlign.Center, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun EqTool(label: Int, icon: ImageVector?, enabled: Boolean = true, onClick: () -> Unit) {
    val palette = currentMeloraSheetPalette()
    val color = if (enabled) palette.titleAction else palette.textMuted
    Row(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 44.dp).padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(17.dp), tint = color)
        Text(stringResource(label), color = color, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun EqBandRow(index: Int, band: ParametricEq.Band, enabled: Boolean, edit: () -> Unit) {
    val palette = currentMeloraSheetPalette()
    val gain = (if (band.gainDb > 0) "+" else "") + band.gainDb.editText() + " dB"
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = edit)
        .heightIn(min = 58.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.dsp_eq_band, index + 1, stringResource(band.type.label)),
                color = palette.textMain, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(stringResource(R.string.dsp_eq_band_values, band.frequencyHz.editText(),
                ((band.q * 1000).roundToInt() / 1000f).editText()), color = palette.textSub, fontSize = 12.sp)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(gain, color = if (band.enabled && band.gainDb != 0f) palette.brand else palette.textSub,
                fontWeight = FontWeight.Medium, fontSize = 13.sp)
            if (!band.enabled) Text(stringResource(R.string.dsp_off), color = palette.textSub, fontSize = 12.sp)
        }
        Icon(MeloraIcons.ChevronRight, null, Modifier.size(16.dp), tint = palette.textMuted)
    }
}

@Composable
private fun EqBandDialog(
    band: ParametricEq.Band,
    sampleRate: Int,
    gainOnly: Boolean,
    onDismiss: () -> Unit,
    onRemove: (() -> Unit)?,
    preview: (ParametricEq.Band?) -> ParametricEq?,
    listen: (ParametricEq) -> Unit,
    onConfirm: (ParametricEq.Band) -> Unit,
) {
    var enabled by rememberSaveable(band) { mutableStateOf(band.enabled) }
    var typeName by rememberSaveable(band) { mutableStateOf(band.type.name) }
    val frequency = rememberSaveable(band, saver = TextFieldState.Saver) { TextFieldState(band.frequencyHz.editText()) }
    val gain = rememberSaveable(band, saver = TextFieldState.Saver) { TextFieldState(band.gainDb.editText()) }
    val q = rememberSaveable(band, saver = TextFieldState.Saver) { TextFieldState(band.q.editText()) }
    val type = ParametricEq.Type.valueOf(typeName)
    val frequencyHz = frequency.text.eqNumber(ParametricEq.FREQUENCY_HZ)
    val gainDb = gain.text.eqNumber(ParametricEq.GAIN_DB)
    val quality = q.text.eqNumber(ParametricEq.Q)
    val value = if (frequencyHz != null && gainDb != null && quality != null) {
        ParametricEq.Band(type, frequencyHz, gainDb, quality, enabled)
    } else null
    val response = preview(value)
    SideEffect { response?.let(listen) }
    DspEditorSheet(
        title = if (gainOnly) R.string.graphic_eq_enter_gain else R.string.dsp_eq_filter,
        action = if (gainOnly) R.string.graphic_eq_apply_gain else R.string.dsp_done,
        canConfirm = value != null,
        onDismiss = onDismiss,
        onConfirm = { value?.let(onConfirm) },
    ) {
        EqResponseChart(response, sampleRate)
        if (gainOnly) {
            Text(band.frequencyHz.editText() + " Hz", color = currentMeloraSheetPalette().textMain)
            EqNumberField(R.string.dsp_eq_gain, gain, ParametricEq.GAIN_DB)
            return@DspEditorSheet
        }
        val label = stringResource(R.string.dsp_eq_filter_enabled)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = currentMeloraSheetPalette().textMain)
            Switch(enabled, { enabled = it }, Modifier.semantics { contentDescription = label }, colors = meloraSwitchColors())
        }
        val typeLabel = stringResource(R.string.dsp_eq_type)
        FlowRow(Modifier.selectableGroup().semantics { contentDescription = typeLabel }, horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (option in ParametricEq.Type.entries) {
                if (option == ParametricEq.Type.Graphic && band.type != option) continue
                SheetTagChip(stringResource(option.label), option == type, Modifier.semantics { role = Role.RadioButton }) {
                    typeName = option.name
                }
            }
        }
        EqNumberField(R.string.dsp_eq_frequency, frequency, ParametricEq.FREQUENCY_HZ, logarithmic = true)
        EqNumberField(R.string.dsp_eq_gain, gain, ParametricEq.GAIN_DB)
        EqNumberField(R.string.dsp_eq_q, q, ParametricEq.Q, logarithmic = true)
        if (onRemove != null) {
            TextButton(onClick = onRemove) {
                Text(stringResource(R.string.dsp_eq_remove_band), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AutoEqImportDialog(onDismiss: () -> Unit, onImport: (ParametricEq) -> Unit) {
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val fileError = stringResource(R.string.dsp_eq_import_file_error)
    val input = rememberTextFieldState()
    val text = input.text
    var invalid by remember(text) { mutableStateOf(false) }
    var readFailed by remember(text) { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            reading = true
            readFailed = false
            runCatchingCancellable {
                withContext(Dispatchers.IO) {
                    resolver.openPickedDocument(uri, fileError).use { stream ->
                        checkNotNull(stream.readBoundedBytes(ParametricEq.MAX_AUTO_EQ_TEXT * 3))
                            .decodeToString(throwOnInvalidSequence = true)
                            .also { require(it.isNotBlank() && it.length <= ParametricEq.MAX_AUTO_EQ_TEXT) }
                    }
                }
            }.onSuccess(input::setTextAndPlaceCursorAtEnd).onFailure { readFailed = true }
            reading = false
        }
    }
    DspEditorSheet(
        title = R.string.dsp_eq_import,
        action = R.string.dsp_import,
        canConfirm = !reading && text.isNotBlank(),
        onDismiss = onDismiss,
        onConfirm = {
            val imported = runCatching { ParametricEq.parseAutoEq(text.toString()) }.getOrNull()
            if (imported == null) invalid = true else onImport(imported)
        },
    ) {
        Text(stringResource(R.string.dsp_eq_import_hint), color = currentMeloraSheetPalette().textSub)
        TextButton(
            enabled = !reading,
            onClick = {
                runCatchingCancellable { picker.launch(arrayOf("text/plain", "application/octet-stream")) }
                    .onFailure { readFailed = true }
            },
        ) { Text(stringResource(R.string.dsp_eq_choose_file)) }
        OutlinedTextField(
            state = input,
            enabled = !reading,
            inputTransformation = InputTransformation.maxLengthReject(ParametricEq.MAX_AUTO_EQ_TEXT),
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.dsp_eq_import_file)) },
            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 5),
            isError = invalid || readFailed,
            supportingText = {
                when {
                    reading -> Text(stringResource(R.string.dsp_eq_reading_file))
                    readFailed -> Text(fileError)
                    invalid -> Text(stringResource(R.string.dsp_eq_import_error))
                }
            },
        )
    }
}

@Composable
private fun EqResponseChart(profile: ParametricEq?, sampleRate: Int) {
    val minHz = ParametricEq.FREQUENCY_HZ.start.toDouble()
    val maxHz = minOf(ParametricEq.FREQUENCY_HZ.endInclusive.toDouble(), sampleRate / 2.0)
    val logWidth = ln(maxHz / minHz)
    val bands = profile?.bands.orEmpty()
    val frequencies = remember(maxHz, bands) {
        // 把滤波器中心纳入采样点，避免窄带滤波器的峰值落在网格点之间。
        val grid = List(193) { minHz * exp(logWidth * it / 192) }
        (grid + bands.filter { it.enabled && it.frequencyHz < maxHz }.map { it.frequencyHz.toDouble() })
            .sorted().toDoubleArray()
    }
    val response = remember(profile, sampleRate, frequencies) {
        profile?.let { PcmEffectsEngine.equalizerResponseDb(it, sampleRate, frequencies) }
    }
    val minDb = response?.minOrNull() ?: 0.0
    val maxDb = response?.maxOrNull() ?: 0.0
    val limit = ceil(maxOf(12.0, abs(minDb), abs(maxDb)) / 6.0).toInt() * 6
    val axisStyle = MaterialTheme.typography.labelSmall
    val axisLineHeight = with(LocalDensity.current) { axisStyle.lineHeight.toDp() }
    val chartHeight = maxOf(92.dp, axisLineHeight * 3)
    val palette = currentMeloraSheetPalette()
    val ink = palette.textSub
    val curveColor = palette.brand
    val previewRate = (sampleRate / 1000f).editText()
    val summary = if (response == null) stringResource(R.string.dsp_eq_response_invalid)
        else stringResource(R.string.dsp_eq_response_summary, minDb, maxDb, previewRate)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.dsp_eq_response), Modifier.padding(end = 8.dp).semantics { heading() },
                color = palette.textMain, fontWeight = FontWeight.Medium, fontSize = 14.sp,
            )
            Text(stringResource(R.string.dsp_eq_response_rate, previewRate), color = ink, style = axisStyle)
        }
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = summary }) {
            Column(
                Modifier.height(chartHeight).padding(end = 8.dp),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                for (label in listOf("+$limit", "0", "−$limit")) {
                    Text(label, style = axisStyle, color = ink, maxLines = 1)
                }
            }
            Column(Modifier.weight(1f)) {
                Spacer(Modifier.fillMaxWidth().height(chartHeight).drawWithCache {
                    val top = axisLineHeight.toPx() / 2
                    val bottom = size.height - top
                    fun x(hz: Double): Float = (ln(hz / minHz) / logWidth).toFloat() * size.width
                    fun y(db: Double): Float = top + ((1 - db / limit) / 2).toFloat() * (bottom - top)
                    val columns = listOf(minHz, 100.0, 1000.0, 10_000.0, maxHz).map(::x)
                    val rows = listOf(-limit.toDouble(), 0.0, limit.toDouble()).map(::y)
                    val path = Path()
                    response?.forEachIndexed { index, db ->
                        val px = x(frequencies[index])
                        if (index == 0) path.moveTo(px, y(db)) else path.lineTo(px, y(db))
                    }
                    val gridColor = ink.copy(alpha = if (palette.isEInk) 0.36f else 0.14f)
                    val underCurve = Path().apply {
                        addPath(path)
                        lineTo(size.width, bottom)
                        lineTo(0f, bottom)
                        close()
                    }
                    val wash = Brush.verticalGradient(
                        listOf(curveColor.copy(alpha = 0.22f), curveColor.copy(alpha = 0f)), top, bottom,
                    )
                    onDrawBehind {
                        for (px in columns) {
                            drawLine(gridColor, Offset(px, top), Offset(px, bottom))
                        }
                        for (py in rows) {
                            drawLine(gridColor, Offset(0f, py), Offset(size.width, py))
                        }
                        if (response != null) {
                            if (!palette.isEInk) drawPath(underCurve, wash)
                            drawPath(path, curveColor, style = Stroke(width = 2.dp.toPx()))
                        }
                    }
                })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.dsp_eq_hz, minHz.toInt()), style = axisStyle, color = ink, maxLines = 1)
                    Text(
                        stringResource(R.string.dsp_khz, (maxHz / 1000).toFloat().editText()),
                        style = axisStyle, color = ink, maxLines = 1,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DspEditorSheet(
    title: Int,
    action: Int,
    canConfirm: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    trailing: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val state = rememberMeloraBottomSheetState(skipPartiallyExpanded = true)
    MeloraBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        MeloraSheetForm(
            modifier = Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp).padding(bottom = 16.dp),
            header = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    SheetActionTitle(null, stringResource(title), Modifier.weight(1f))
                    trailing()
                }
            },
            actions = {
                MeloraSheetActionBar(stringResource(R.string.dsp_cancel), onDismiss, stringResource(action),
                    onConfirm, primaryEnabled = canConfirm, stackWhenLabelsOverflow = true,
                    modifier = Modifier.padding(top = 10.dp))
            },
        ) { body ->
            Column(body.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EqNumberField(
    label: Int, state: TextFieldState, range: ClosedFloatingPointRange<Float>, logarithmic: Boolean = false,
) {
    val name = stringResource(label)
    val value = state.text.eqNumber(range)
    val palette = currentMeloraSheetPalette()
    val slider = remember(range) { SliderState(trackRange = 0f..1f) }
    val span = if (logarithmic) ln(range.endInclusive / range.start) else range.endInclusive - range.start
    if (value != null) SideEffect {
        slider.value = (if (logarithmic) ln(value / range.start) else value - range.start) / span
    }
    val interactions = remember { MutableInteractionSource() }
    val colors = SliderDefaults.colors(thumbColor = palette.brand, activeTrackColor = palette.brand,
        inactiveTrackColor = palette.textMain.copy(alpha = if (palette.isEInk) 0.4f else 0.14f))
    val invalid = if (value == null) stringResource(R.string.dsp_eq_range, range.start.editText(), range.endInclusive.editText()) else null
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(name, Modifier.weight(1f), fontSize = 14.sp, color = palette.textMain)
            var focused by remember { mutableStateOf(false) }
            BasicTextField(
                state = state,
                inputTransformation = InputTransformation.maxLengthReject(24),
                modifier = Modifier.width(86.dp).onFocusChanged { focused = it.isFocused }
                    .semantics {
                        contentDescription = name
                        if (invalid != null) error(invalid)
                    },
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = if (invalid != null) palette.accent else palette.textMain,
                    fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                ),
                cursorBrush = SolidColor(palette.brand),
                decorator = { input ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 4.dp)
                        .background(if (focused) palette.tintBlue else palette.segmentTrack, RoundedCornerShape(12.dp))
                        .padding(6.dp), contentAlignment = Alignment.Center) { input() }
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (range.start < 0f) KeyboardType.Ascii else KeyboardType.Decimal,
                    imeAction = ImeAction.Done,
                ),
                lineLimits = TextFieldLineLimits.SingleLine,
            )
        }
        if (invalid != null) Text(invalid, color = palette.accent, fontSize = 12.sp)
        Slider(
            state = slider,
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = name
                stateDescription = state.text.toString()
            },
            interactionSource = interactions,
            colors = colors,
            thumb = {
                SliderDefaults.Thumb(interactionSource = interactions, colors = colors, thumbSize = DpSize(16.dp, 16.dp))
            },
            track = {
                SliderDefaults.Track(sliderState = it, modifier = Modifier.height(4.dp), colors = colors,
                    drawStopIndicator = null, thumbTrackGapSize = 0.dp)
            },
            onValueChange = { fraction ->
                val raw = if (logarithmic) range.start * exp(fraction * span) else range.start + fraction * span
                val scale = when (range) {
                    ParametricEq.FREQUENCY_HZ -> 1f
                    ParametricEq.Q -> 1000f
                    else -> 10f
                }
                state.setTextAndPlaceCursorAtEnd(((raw * scale).roundToInt() / scale).coerceIn(range).editText())
            },
        )
    }
}

private val ParametricEq.Type.label: Int
    get() = when (this) {
        ParametricEq.Type.Graphic -> R.string.dsp_graphic_point
        ParametricEq.Type.Peak -> R.string.dsp_eq_peak
        ParametricEq.Type.LowShelf -> R.string.dsp_eq_low_shelf
        ParametricEq.Type.HighShelf -> R.string.dsp_eq_high_shelf
    }

internal fun Float.editText(): String = toString().removeSuffix(".0")
private fun CharSequence.eqNumber(range: ClosedFloatingPointRange<Float>): Float? =
    trim().toString().replace(',', '.').toFloatOrNull()?.takeIf { it in range }
