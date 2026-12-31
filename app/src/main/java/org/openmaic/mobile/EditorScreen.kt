package org.openmaic.mobile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

@Composable
internal fun EditorScreen(model: ClassroomViewModel, editor: CourseEditor) {
    var leaving by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val enabled = !model.busy
    fun back() {
        if (!enabled) return
        if (editor.dirty) leaving = true else model.leaveEditor()
    }
    BackHandler { back() }
    if (leaving) {
        AlertDialog(onDismissRequest = { leaving = false }, title = { Text(uiText(R.string.ui_unsaved_changes)) },
            text = {
                Column {
                    Text(uiText(R.string.ui_keep_a_draft_to_resume_this_version_on_this_d))
                    TextButton({ leaving = false; model.leaveEditor(true) }) { Text(uiText(R.string.ui_keep_draft_and_exit)) }
                }
            },
            confirmButton = { TextButton({ leaving = false; model.leaveEditor() }) { Text(uiText(R.string.ui_discard_changes)) } },
            dismissButton = { TextButton({ leaving = false }) { Text(uiText(R.string.ui_keep_editing)) } })
    }
    val palette = MaterialTheme.colorScheme
    val page = editor.page
    Column(Modifier.fillMaxSize().wrapContentWidth().widthIn(max = 830.dp).fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(::back, enabled = enabled) { Text(uiText(R.string.ui_back)) }
            Text(uiText(R.string.ui_course_editor), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Button(model::saveEditor, enabled = enabled && editor.dirty) { Text(uiText(R.string.ui_save)) }
        }
        Text(editor.source.title, color = palette.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        EditTools(model, editor)
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ editor.index-- }, enabled = enabled && editor.index > 0) { Text(uiText(R.string.ui_previous_alt)) }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                TextButton({ menu = true }, enabled = enabled) {
                    Text("${kindLabel(page.type)} · ${editor.index + 1}/${editor.pages.size} ▾")
                }
                DropdownMenu(menu, { menu = false }) {
                    editor.pages.forEachIndexed { index, item ->
                        DropdownMenuItem({ Text("${index + 1}. ${item.title}" + if (item.changed) " · 已修改" else "",
                            maxLines = 2, overflow = TextOverflow.Ellipsis) }, { menu = false; editor.index = index })
                    }
                }
            }
            TextButton({ editor.index++ }, enabled = enabled && editor.index < editor.pages.lastIndex) { Text(uiText(R.string.ui_next)) }
        }
        val problem = if (editor.showValidation) page.problem() else null
        val message = problem?.let { "第 ${editor.index + 1} 页 · $it" } ?: editor.error
        if (message.isNotEmpty()) Text(message, color = palette.error, modifier = Modifier.padding(bottom = 6.dp))
        key(page) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (page.type == "slide" || page.type == "quiz") {
                    EditorField("场景标题", page.title, enabled, single = true) {
                        editor.history.change("title") { page.title = it }
                    }
                }
                when (page.type) {
                    "slide" -> {
                        var preview by remember(editor.history.revision) { mutableStateOf<JSONObject?>(null) }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(uiText(R.string.ui_slide_text), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            OutlinedButton({
                                preview = if (preview != null) null else JSONObject(page.scene.toString()).also(page::applyTo)
                            }) { Text(if (preview != null) "继续编辑" else "预览课件") }
                        }
                        val rendered = preview
                        if (rendered != null) {
                            SceneContent(rendered, editor.source, model.repo, null) { model.notice = it }
                        } else {
                            if (page.blocks.isEmpty()) Text(uiText(R.string.ui_no_editable_text_on_this_page))
                            page.blocks.forEachIndexed { i, block ->
                                block.parts.forEachIndexed { j, value ->
                                    val label = "文本 ${i + 1}" + if (block.parts.size > 1) " · 片段 ${j + 1}" else ""
                                    EditorField(label, value, enabled) {
                                        editor.history.change("block-$i-$j") { block.parts[j] = it }
                                    }
                                }
                            }
                        }
                    }
                    "quiz" -> {
                        if (page.questions.isEmpty()) Text(uiText(R.string.ui_no_questions_on_this_page))
                        page.questions.forEachIndexed { i, question -> QuestionFields(i, question, enabled, editor.history) }
                    }
                    else -> Text("本页为${kindLabel(page.type)}场景，仅保留原始内容。")
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun EditorField(label: String, value: String, enabled: Boolean, single: Boolean = false, update: (String) -> Unit) {
    OutlinedTextField(value, update, Modifier.fillMaxWidth(), enabled = enabled, singleLine = single,
        label = { Text(label) })
}

@Composable
private fun QuestionFields(index: Int, question: EditorQuestion, enabled: Boolean, history: EditHistory) {
    val kind = when (question.type) {
        "single" -> "单选"
        "multiple" -> "多选"
        "short_answer" -> "简答"
        else -> { Text("第 ${index + 1} 题暂不支持编辑"); return }
    }
    Surface(shape = CardShape, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("第 ${index + 1} 题 · $kind", style = MaterialTheme.typography.titleMedium)
            EditorField("题干", question.prompt, enabled) { history.change("prompt-$index") { question.prompt = it } }
            if (question.type == "short_answer") {
                EditorField("参考答案", question.answers.joinToString("\n"), enabled) {
                    history.change("answer-$index") { question.answers = if (it.isEmpty()) emptyList() else listOf(it) }
                }
                EditorField("评分指引", question.guidance, enabled) { history.change("guide-$index") { question.guidance = it } }
            } else {
                Text(uiText(R.string.ui_select_correct_answers), style = MaterialTheme.typography.bodySmall)
                question.options.forEachIndexed { i, option ->
                    val value = option.str("value")
                    val selected = value in question.answers
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (question.type == "multiple") {
                            Checkbox(selected, { checked ->
                                history.change("") {
                                    question.answers = if (checked) question.answers + value else question.answers - value
                                }
                            }, enabled = enabled)
                        } else {
                            RadioButton(selected, { history.change("") { question.answers = listOf(value) } }, enabled = enabled)
                        }
                        EditorField("选项 $value", question.labels[i], enabled) {
                            history.change("label-$index-$i") { question.labels[i] = it }
                        }
                    }
                }
            }
            OutlinedTextField(question.points, { history.change("points-$index") { question.points = it } },
                Modifier.fillMaxWidth(), enabled = enabled,
                label = { Text(uiText(R.string.ui_points)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            EditorField("答案解析", question.analysis, enabled) { history.change("analysis-$index") { question.analysis = it } }
        }
    }
}
