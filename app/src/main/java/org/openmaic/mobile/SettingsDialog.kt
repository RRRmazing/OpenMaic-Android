package org.openmaic.mobile

import android.content.res.Configuration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.util.Locale

@Composable
internal fun SettingsDialog(model: ClassroomViewModel) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val localized = remember(context, configuration, model.englishSettings) {
        val config = Configuration(configuration)
        config.setLocale(if (model.englishSettings) Locale.ENGLISH else Locale.SIMPLIFIED_CHINESE)
        context.createConfigurationContext(config)
    }
    fun text(id: Int) = localized.getString(id)
    var address by rememberSaveable { mutableStateOf(model.server) }
    var code by remember { mutableStateOf("") }
    var panel by rememberSaveable { mutableIntStateOf(0) }
    if (panel != 0) {
        SettingsPanel(model, panel == 1, ::text) { panel = 0 }
        return
    }
    AlertDialog(
        onDismissRequest = { if (!model.busy) model.settings = false },
        title = { Text(text(R.string.settings)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ panel = 1 }, enabled = !model.busy) { Text(text(R.string.voice)) }
                    OutlinedButton({
                        panel = 2
                        if (model.server.isNotBlank()) model.loadModels()
                    }, enabled = !model.busy) { Text(text(R.string.models)) }
                }
                Text(text(R.string.connection), fontWeight = FontWeight.SemiBold)
                OutlinedTextField(address, { address = it }, label = { Text(text(R.string.endpoint)) },
                    placeholder = { Text("http://10.0.2.2:3000") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(code, { code = it }, label = { Text(text(R.string.access)) },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth())
                if (model.server.isNotBlank()) Text(text(R.string.current) + " · ${model.server}", style = MaterialTheme.typography.bodySmall)
                if (model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (model.connectionError.isNotBlank()) Text(model.connectionError, color = MaterialTheme.colorScheme.error)
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(text(R.string.appearance), Modifier.weight(1f))
                    Switch(model.dark, { model.toggleDark() })
                }
                if (model.server.isNotBlank()) {
                    val alias = model.repo.visitorLabel(model.server)
                    Text(if (alias == null) text(R.string.unknown_guest) else text(R.string.guest) + " · " + alias,
                        style = MaterialTheme.typography.bodySmall)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(text(R.string.settings_language), Modifier.weight(1f))
                    TextButton({ model.changeSettingsLanguage(!model.englishSettings) }) {
                        Text(if (model.englishSettings) "中文" else "English")
                    }
                }
            }
        },
        confirmButton = {
            Button({ model.connect(address, code) }, enabled = address.isNotBlank() && !model.busy) { Text(text(R.string.connect)) }
        },
        dismissButton = { TextButton({ model.settings = false }, enabled = !model.busy) { Text(text(R.string.close)) } },
    )
}

@Composable
private fun SettingsPanel(model: ClassroomViewModel, voice: Boolean, text: (Int) -> String, back: () -> Unit) {
    val settings = model.serviceSettings
    var selected by remember(settings) { mutableStateOf<ModelSlot?>(null) }
    val slot = selected
    fun dismiss() {
        if (!model.busy) {
            if (slot != null) selected = null else back()
        }
    }
    AlertDialog(::dismiss, title = {
        Text(text(if (voice) R.string.voice else if (slot == null) R.string.models else R.string.select_model))
    }, text = {
        key(slot) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    voice -> VoiceControls(model, text)
                    model.server.isBlank() -> Text(text(R.string.connect_first))
                    model.busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    model.serviceError != 0 -> Text(text(model.serviceError), color = MaterialTheme.colorScheme.error)
                    settings == null || settings.slots.isEmpty() -> Text(text(R.string.empty_models))
                    slot != null -> ModelSelection(slot, text) { target ->
                        selected = null
                        model.loadModels(settings.change(slot, target))
                    }
                    else -> {
                        Text(text(R.string.scope), style = MaterialTheme.typography.bodySmall)
                        settings.slots.forEach { item ->
                            HorizontalDivider()
                            Text(listOf(item.id, item.capability).distinct().joinToString(" · "),
                                fontWeight = FontWeight.SemiBold)
                            Text(item.current.ifBlank { text(item.status) })
                            when {
                                item.readOnly -> Text(text(R.string.locked), color = MaterialTheme.colorScheme.secondary)
                                item.options.isEmpty() && !item.hasAssignment -> Text(text(R.string.no_models))
                                else -> OutlinedButton({ selected = item }) { Text(text(R.string.select_model)) }
                            }
                        }
                    }
                }
            }
        }
    }, confirmButton = {
        if (voice) TextButton({ model.updateVoice(VoicePreferences()) }) { Text(text(R.string.reset)) }
        else if (slot == null && model.server.isNotBlank()) {
            TextButton({ model.loadModels() }, enabled = !model.busy) { Text(text(R.string.refresh)) }
        }
    }, dismissButton = { TextButton(::dismiss, enabled = !model.busy) { Text(text(R.string.back)) } })
}

@Composable
private fun VoiceControls(model: ClassroomViewModel, text: (Int) -> String) {
    val voice = model.voice
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text(R.string.start_muted), Modifier.weight(1f))
        Switch(voice.mute, { model.updateVoice(voice.copy(mute = it)) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text(R.string.device_only), Modifier.weight(1f))
        Switch(voice.deviceOnly, { model.updateVoice(voice.copy(deviceOnly = it)) })
    }
    Text(text(R.string.device_hint), style = MaterialTheme.typography.bodySmall)
    Text(text(R.string.rate), fontWeight = FontWeight.SemiBold)
    playbackRates.chunked(3).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEach { rate ->
                FilterChip(voice.speed == rate, { model.updateVoice(voice.copy(speed = rate)) }, { Text("$rate×") })
            }
        }
    }
    Text(text(R.string.pitch), fontWeight = FontWeight.SemiBold)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(.8f, 1f, 1.2f).forEach { pitch ->
            FilterChip(voice.pitch == pitch, { model.updateVoice(voice.copy(pitch = pitch)) }, { Text("$pitch×") })
        }
    }
}

@Composable
private fun ModelSelection(slot: ModelSlot, text: (Int) -> String, save: (String?) -> Unit) {
    var query by remember { mutableStateOf("") }
    var choice by remember { mutableStateOf<String?>(null) }
    var follow by remember { mutableStateOf(false) }
    Text(slot.id + " · " + slot.current.ifBlank { text(slot.status) })
    if (slot.hasAssignment) FilterChip(follow, { follow = true; choice = null }, { Text(text(R.string.inherit)) })
    if (slot.options.size > 6) {
        OutlinedTextField(query, { query = it }, label = { Text(text(R.string.filter_models)) }, singleLine = true)
    }
    choice?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
    Button({ save(choice) }, enabled = follow || choice != null) { Text(text(R.string.save_model)) }
    val matches = slot.options.filter { it.contains(query, ignoreCase = true) }
    if (matches.isEmpty()) Text(text(R.string.no_models))
    var limit by remember(query) { mutableIntStateOf(30) }
    matches.take(limit).forEach { option ->
        FilterChip(option == choice, { choice = option; follow = false }, { Text(option) })
    }
    if (matches.size > limit) TextButton({ limit += 30 }) { Text(text(R.string.more_models)) }
}
