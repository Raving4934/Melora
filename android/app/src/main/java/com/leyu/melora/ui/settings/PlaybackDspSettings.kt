package com.leyu.melora.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
import com.leyu.melora.ui.common.MeloraAlertDialog
import org.json.JSONObject

@Composable
internal fun PlaybackDspSettings(outputMode: AudioOutputMode) {
    val rate by MeloraSettings.pcmSampleRate.collectAsStateWithLifecycle()
    val gain by MeloraSettings.replayGainMode.collectAsStateWithLifecycle()
    val profiles by MeloraSettings.eqProfiles.collectAsStateWithLifecycle()
    val output by AudioOutputSignal.eqDevice.collectAsStateWithLifecycle()
    val device = output?.key
    val name = profiles.nameFor(device)
    val eq = profiles.profiles.getValue(name)
    val active = LocalPageActive.current && outputMode != AudioOutputMode.BitPerfect
    var editing by rememberSaveable(active) { mutableStateOf<String?>(null) }
    var managing by rememberSaveable(active, name, device) { mutableStateOf(false) }
    val res = LocalResources.current
    SettingsCard(contentPadding = PaddingValues(vertical = 4.dp)) {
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
        SettingsDivider()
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
            onSelect = MeloraSettings::updateReplayGainMode,
        )
        SettingsDivider()
        SettingsEntryItem(
            title = stringResource(R.string.dsp_eq),
            desc = stringResource(
                if (outputMode == AudioOutputMode.BitPerfect) R.string.dsp_bypassed else R.string.dsp_eq_hint,
            ),
            status = stringResource(if (eq.enabled) R.string.dsp_on else R.string.dsp_off),
            enabled = active,
            onClick = { editing = name },
        )
        SettingsDivider()
        SettingsChoiceMenu(
            title = stringResource(R.string.eq_profile),
            value = name,
            options = profiles.profiles.keys.toList(),
            label = { it.ifEmpty { res.getString(R.string.eq_default) } },
            enabled = active && profiles.profiles.size > 1,
            onSelect = { MeloraSettings.updateEqProfiles(profiles.choose(it, device)) },
        )
        SettingsDivider()
        SettingsEntryItem(title = stringResource(R.string.eq_manage), enabled = active, onClick = { managing = true })
        SettingsDivider()
        SwitchItem(
            title = stringResource(R.string.eq_bind),
            subtitle = output?.let { stringResource(R.string.eq_output, it.label) } ?: stringResource(R.string.eq_no_output),
            checked = device != null && device in profiles.bindings,
            enabled = active && device != null,
            onCheckedChange = { enabled ->
                if (device != null) MeloraSettings.updateEqProfiles(profiles.bind(device, enabled))
            },
        )
    }

    val target = editing
    if (active && target != null && target in profiles.profiles) {
        ParametricEqEditor(
            profile = profiles.profiles.getValue(target),
            onDismiss = { editing = null },
            onSave = {
                MeloraSettings.updateEqProfiles(profiles.edit(target, it))
                editing = null
            },
        )
    } else if (active && managing) {
        EqProfileDialog(profiles, name, device) { managing = false }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EqProfileDialog(profiles: EqProfiles, name: String, device: String?, dismiss: () -> Unit) {
    var deleting by rememberSaveable { mutableStateOf(false) }
    val input = rememberTextFieldState(name)
    val value = input.text.toString().trim()
    val valid = profiles.available(value, name)
    val full = profiles.profiles.size >= EqProfiles.MAX_PROFILES
    fun save(updated: EqProfiles) {
        MeloraSettings.updateEqProfiles(updated)
        dismiss()
    }
    if (deleting) {
        DspEditorDialog(R.string.eq_manage, R.string.eq_delete, true, dismiss, { save(profiles.remove(name)) }) {
            Text(stringResource(R.string.eq_confirm_delete, name), color = SettingsTextMain)
        }
        return
    }
    DspEditorDialog(R.string.eq_manage, R.string.eq_duplicate, !full && profiles.available(value),
        dismiss, { save(profiles.duplicate(value, device)) }) {
        OutlinedTextField(
            state = input,
            inputTransformation = InputTransformation.maxLengthReject(EqProfiles.MAX_NAME),
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.eq_name)) },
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
        if (name.isNotEmpty()) {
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
private fun ParametricEqEditor(profile: ParametricEq, onDismiss: () -> Unit, onSave: (ParametricEq) -> Unit) {
    var draft by rememberSaveable(profile, stateSaver = EqDraftSaver) { mutableStateOf(profile) }
    val preamp = rememberSaveable(profile, saver = TextFieldState.Saver) { TextFieldState(profile.preampDb.editText()) }
    var editingBand by rememberSaveable(profile) { mutableIntStateOf(-1) }
    var importing by rememberSaveable(profile) { mutableStateOf(false) }
    if (importing) {
        AutoEqImportDialog(onDismiss = { importing = false }, onImport = {
            draft = it
            preamp.setTextAndPlaceCursorAtEnd(it.preampDb.editText())
            importing = false
        })
        return
    }
    if (editingBand >= 0) {
        val index = editingBand
        val old = draft.bands.getOrNull(index)
        val removeBand: (() -> Unit)? = if (old == null) null else ({
            draft = draft.copy(bands = draft.bands.toMutableList().apply { removeAt(index) })
            editingBand = -1
        })
        EqBandDialog(old ?: ParametricEq.Band(), onDismiss = { editingBand = -1 }, onRemove = removeBand) { band ->
            val bands = draft.bands.toMutableList().apply { if (index == size) add(band) else set(index, band) }
            draft = draft.copy(bands = bands)
            editingBand = -1
        }
        return
    }

    val preampDb = preamp.text.eqNumber(ParametricEq.PREAMP_DB)
    DspEditorDialog(
        title = R.string.dsp_eq,
        action = R.string.dsp_save,
        canConfirm = preampDb != null && draft.copy(preampDb = preampDb) != profile,
        onDismiss = onDismiss,
        onConfirm = { preampDb?.let { onSave(draft.copy(preampDb = it)) } },
    ) {
        SwitchItem(title = stringResource(R.string.dsp_eq_enabled), checked = draft.enabled) {
            draft = draft.copy(enabled = it)
        }
        EqNumberField(R.string.dsp_eq_preamp, preamp, ParametricEq.PREAMP_DB)
        for ((index, band) in draft.bands.withIndex()) {
            SettingsEntryItem(
                title = stringResource(R.string.dsp_eq_band, index + 1, stringResource(band.type.label)),
                desc = stringResource(
                    R.string.dsp_eq_band_values, band.frequencyHz.editText(), band.gainDb.editText(), band.q.editText(),
                ),
                status = if (band.enabled) null else stringResource(R.string.dsp_off),
                onClick = { editingBand = index },
            )
        }
        TextButton(onClick = { editingBand = draft.bands.size }, enabled = draft.bands.size < ParametricEq.MAX_BANDS) {
            Text(stringResource(R.string.dsp_eq_add_band))
        }
        TextButton(onClick = { importing = true }) { Text(stringResource(R.string.dsp_eq_import)) }
    }
}

@Composable
private fun EqBandDialog(
    band: ParametricEq.Band,
    onDismiss: () -> Unit,
    onRemove: (() -> Unit)?,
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
    DspEditorDialog(
        title = R.string.dsp_eq_filter,
        action = R.string.dsp_done,
        canConfirm = value != null,
        onDismiss = onDismiss,
        onConfirm = { value?.let(onConfirm) },
    ) {
        SwitchItem(title = stringResource(R.string.dsp_eq_filter_enabled), checked = enabled) { enabled = it }
        Column(Modifier.selectableGroup()) {
            Text(stringResource(R.string.dsp_eq_type), Modifier.semantics { heading() }, color = SettingsTextSub)
            for (option in ParametricEq.Type.entries) {
                val selected = option == type
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected, role = Role.RadioButton) { typeName = option.name },
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = selected, onClick = null)
                    Text(stringResource(option.label), color = SettingsTextMain)
                }
            }
        }
        EqNumberField(R.string.dsp_eq_frequency, frequency, ParametricEq.FREQUENCY_HZ)
        EqNumberField(R.string.dsp_eq_gain, gain, ParametricEq.GAIN_DB)
        EqNumberField(R.string.dsp_eq_q, q, ParametricEq.Q)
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
    val input = rememberTextFieldState()
    val text = input.text
    var invalid by remember(text) { mutableStateOf(false) }
    DspEditorDialog(
        title = R.string.dsp_eq_import,
        action = R.string.dsp_import,
        canConfirm = text.isNotBlank(),
        onDismiss = onDismiss,
        onConfirm = {
            val imported = runCatching { ParametricEq.parseAutoEq(text.toString()) }.getOrNull()
            if (imported == null) invalid = true else onImport(imported)
        },
    ) {
        Text(stringResource(R.string.dsp_eq_import_hint), color = SettingsTextSub)
        OutlinedTextField(
            state = input,
            inputTransformation = InputTransformation.maxLengthReject(ParametricEq.MAX_AUTO_EQ_TEXT),
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.dsp_eq_import_file)) },
            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 5),
            isError = invalid,
            supportingText = {
                if (invalid) Text(stringResource(R.string.dsp_eq_import_error))
            },
        )
    }
}

@Composable
private fun DspEditorDialog(
    title: Int,
    action: Int,
    canConfirm: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    content: @Composable () -> Unit,
) {
    MeloraAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title), Modifier.semantics { heading() }, color = SettingsTextMain) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        },
        confirmButton = { TextButton(onClick = onConfirm, enabled = canConfirm) { Text(stringResource(action)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dsp_cancel)) } },
        containerColor = SettingsCardBg,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EqNumberField(label: Int, state: TextFieldState, range: ClosedFloatingPointRange<Float>) {
    OutlinedTextField(
        state = state,
        inputTransformation = InputTransformation.maxLengthReject(24),
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(label)) },
        supportingText = { Text(stringResource(R.string.dsp_eq_range, range.start.editText(), range.endInclusive.editText())) },
        keyboardOptions = KeyboardOptions(keyboardType = if (range.start < 0f) KeyboardType.Ascii else KeyboardType.Decimal),
        lineLimits = TextFieldLineLimits.SingleLine,
        isError = state.text.eqNumber(range) == null,
    )
}

private val ParametricEq.Type.label: Int
    get() = when (this) {
        ParametricEq.Type.Peak -> R.string.dsp_eq_peak
        ParametricEq.Type.LowShelf -> R.string.dsp_eq_low_shelf
        ParametricEq.Type.HighShelf -> R.string.dsp_eq_high_shelf
    }

private fun Float.editText(): String = toString().removeSuffix(".0")
private fun CharSequence.eqNumber(range: ClosedFloatingPointRange<Float>): Float? =
    trim().toString().replace(',', '.').toFloatOrNull()?.takeIf { it in range }
