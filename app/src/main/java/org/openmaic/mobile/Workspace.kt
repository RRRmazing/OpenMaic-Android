package org.openmaic.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONObject

internal class Workspace(val card: CourseCard, val base: String, val scope: String) {
    var available by mutableStateOf(false)
    var skills by mutableStateOf(emptyList<JSONObject>())
    var sessions by mutableStateOf(emptyList<JSONObject>())
    var selected by mutableStateOf("")
    var skill by mutableStateOf("")
    var input by mutableStateOf("")
    var message by mutableStateOf("")
    var history by mutableStateOf(emptyList<String>())

    fun select(session: JSONObject?) {
        selected = session?.str("id").orEmpty()
        history = emptyList()
        input = ""
        message = ""
    }
}

@Composable
internal fun WorkspaceDialog(model: ClassroomViewModel, state: Workspace) {
    val ready = !model.busy
    var picking by remember(state) { mutableStateOf(false) }
    var confirm by remember(state) { mutableStateOf(false) }
    fun back() {
        if (!ready) return
        if (state.selected.isBlank()) model.closeWorkspace() else state.select(null)
    }
    Dialog(::back, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row {
                    Text(uiText(R.string.ui_workspace), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(::back, enabled = ready) { Text(if (state.selected.isBlank()) uiText(R.string.ui_close) else uiText(R.string.ui_back)) }
                }
                Text(state.card.title, maxLines = 2)
                if (!ready) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state.message.isNotBlank()) Text(state.message, color = MaterialTheme.colorScheme.primary)
                if (state.selected.isBlank()) {
                    Box {
                        val skill = state.skills.find { it.str("id") == state.skill }
                        OutlinedButton({ picking = true }, enabled = ready) {
                            Text(skill?.str("title", skill.str("name")) ?: uiText(R.string.ui_choose_a_skill_optional), maxLines = 1)
                        }
                        DropdownMenu(picking, { picking = false }) {
                            DropdownMenuItem({ Text(uiText(R.string.ui_no_skill)) }, { state.skill = ""; picking = false })
                            state.skills.forEach { item ->
                                DropdownMenuItem({
                                    Column {
                                        Text(item.str("title", item.str("name")) + " · " + item.str("id"))
                                        Text(item.str("description"), maxLines = 2, style = MaterialTheme.typography.bodySmall)
                                    }
                                }, { state.skill = item.str("id"); picking = false })
                            }
                        }
                    }
                    Row {
                        Button({ model.workspaceAction(state, "create") }, enabled = ready && state.available) { Text(uiText(R.string.ui_new_session)) }
                        TextButton({ model.workspaceAction(state, "list") }, enabled = ready) { Text(uiText(R.string.ui_refresh_list)) }
                    }
                    if (state.sessions.isEmpty() && ready) Text(uiText(R.string.ui_no_sessions_for_this_course))
                    LazyColumn {
                        items(state.sessions) { session ->
                            OutlinedButton({
                                state.select(session)
                                model.workspaceAction(state, "history")
                            }, Modifier.fillMaxWidth(), enabled = ready) {
                                Text(session.str("title", "课程会话") + " · " + session.str("id").takeLast(8) +
                                    " · " + session.str("status"), maxLines = 2)
                            }
                        }
                    }
                } else {
                    Text(uiText(R.string.ui_last_30_messages) + state.selected.takeLast(8))
                    TextButton({ model.workspaceAction(state, "history") }, enabled = ready) { Text(uiText(R.string.ui_refresh_messages)) }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(state.history) { Text(it) }
                    }
                    OutlinedTextField(state.input, { state.input = it.take(4000) }, Modifier.fillMaxWidth(),
                        enabled = ready, label = { Text(uiText(R.string.ui_message_the_workspace)) }, maxLines = 4)
                    Button({ confirm = true }, enabled = ready && state.input.isNotBlank()) { Text(uiText(R.string.ui_send_request)) }
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(uiText(R.string.ui_send_this_request)) },
        text = { Text(uiText(R.string.ui_the_workspace_may_edit_this_course_and_use_mo)) },
        confirmButton = { Button({ confirm = false; model.workspaceAction(state, "send") }) { Text(uiText(R.string.ui_confirm_send)) } },
        dismissButton = { TextButton({ confirm = false }) { Text(uiText(R.string.ui_cancel)) } })
}
