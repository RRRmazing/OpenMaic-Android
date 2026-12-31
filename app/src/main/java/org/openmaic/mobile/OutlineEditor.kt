package org.openmaic.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

internal class OutlineDraft(val runId: String, val revision: Int, initial: List<JSONObject>) {
    private val original = initial.sortedBy { it.optInt("order") }
    val rows = original.map { OutlineRow(it) }.toMutableStateList()
    var selected by mutableIntStateOf(0)
    val valid get() = rows.isNotEmpty() && rows.all { it.valid }
    fun payload(): JSONArray? {
        val reordered = rows.map { it.raw } != original
        val data = JSONArray(rows.mapIndexed { i, row ->
            row.build().also { if (reordered) it.put("order", i + 1) }
        })
        if (!reordered && stableJson(data) == stableJson(JSONArray(original))) return null
        require(data.toString().toByteArray().size <= 512 * 1024) { "大纲超过 512 KB，请缩短内容" }
        return data
    }
}

internal class OutlineRow(val raw: JSONObject) {
    var title by mutableStateOf(raw.str("title"))
    var type by mutableStateOf(raw.str("type"))
    var description by mutableStateOf(raw.str("description"))
    var points by mutableStateOf(raw.optJSONArray("keyPoints").strings().joinToString("\n"))
    var objective by mutableStateOf(raw.str("teachingObjective"))
    var duration by mutableStateOf(if (raw.isNull("estimatedDuration")) "" else raw.optString("estimatedDuration"))
    private val quiz = raw.optJSONObject("quizConfig")
    var count by mutableStateOf((quiz?.optInt("questionCount", 3) ?: 3).toString())
    var difficulty by mutableStateOf(quiz?.str("difficulty", "medium") ?: "medium")
    var kinds by mutableStateOf(quiz?.optJSONArray("questionTypes").strings().ifEmpty { listOf("single") })
    private val project = raw.optJSONObject("pblConfig")
    var topic by mutableStateOf(project?.str("projectTopic").orEmpty())
    var brief by mutableStateOf(project?.str("projectDescription").orEmpty())
    var skills by mutableStateOf(project?.optJSONArray("targetSkills").strings().joinToString("\n"))
    private val widget = raw.optJSONObject("widgetOutline")
    var widgetType by mutableStateOf(raw.str("widgetType", "simulation"))
    var concept by mutableStateOf(widget?.str("concept").orEmpty())
    var design by mutableStateOf(widget?.str("designIdea").orEmpty())
    val valid get() = title.isNotBlank() && (duration.isBlank() || (duration.toDoubleOrNull()?.let { it.isFinite() && it > 0 } == true)) &&
        (type != "quiz" || ((count.toIntOrNull() ?: 0) in 1..100 && kinds.isNotEmpty()))

    fun build(): JSONObject = JSONObject(raw.toString()).apply {
        put("title", title.trim())
        if (type != raw.str("type")) {
            put("type", type)
            listOf("quizConfig", "interactiveConfig", "pblConfig", "widgetType", "widgetOutline").forEach { remove(it) }
        }
        if (description != raw.str("description")) put("description", description.trim())
        if (objective != raw.str("teachingObjective")) put("teachingObjective", objective.trim())
        if (points != raw.optJSONArray("keyPoints").strings().joinToString("\n"))
            put("keyPoints", JSONArray(points.lines().map(String::trim).filter(String::isNotBlank)))
        if (duration.isBlank()) remove("estimatedDuration") else put("estimatedDuration", duration.toDouble())
        if (type == "pbl" && (raw.str("type") != type || topic != project?.str("projectTopic").orEmpty() ||
                brief != project?.str("projectDescription").orEmpty() ||
                skills != project?.optJSONArray("targetSkills").strings().joinToString("\n"))) {
            put("pblConfig", (project?.let { JSONObject(it.toString()) } ?: JSONObject())
                .put("projectTopic", topic.trim().ifEmpty { title.trim() })
                .put("projectDescription", brief.trim().ifEmpty { description.trim() })
                .put("targetSkills", JSONArray(skills.lines().map(String::trim).filter(String::isNotBlank))))
        }
        if (type == "interactive" && (raw.str("type") != type || widgetType != raw.str("widgetType", "simulation") ||
                concept != widget?.str("concept").orEmpty() || design != widget?.str("designIdea").orEmpty())) {
            val details = if (widget != null && widgetType == raw.str("widgetType")) JSONObject(widget.toString()) else JSONObject()
            put("widgetType", widgetType)
            put("widgetOutline", details.put("concept", concept.trim().ifEmpty { title.trim() })
                .put("designIdea", design.trim().ifEmpty { description.trim() }))
        }
        if (type == "quiz" && (quiz != null || raw.str("type") != "quiz" || count != "3" ||
                difficulty != "medium" || kinds != listOf("single") || !raw.has("order"))) {
            put("quizConfig", (quiz?.let { JSONObject(it.toString()) } ?: JSONObject())
                .put("questionCount", count.toInt()).put("difficulty", difficulty).put("questionTypes", JSONArray(kinds)))
        }
    }
}

@Composable
internal fun OutlineControls(draft: OutlineDraft, enabled: Boolean) {
    val rows = draft.rows
    val index = draft.selected
    val row = rows.getOrNull(index)
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Box {
            TextButton({ menu = true }, enabled = row != null && enabled) {
                Text("目录 · ${if (row == null) 0 else index + 1}/${rows.size} ▾")
            }
            DropdownMenu(menu, { menu = false }) {
                rows.forEachIndexed { i, entry ->
                    DropdownMenuItem({ Text("${i + 1}. " + entry.title.ifBlank { "未命名" }, maxLines = 2) },
                        { draft.selected = i; menu = false })
                }
            }
        }
        TextButton({
            val added = OutlineRow(obj("id" to CourseRepository.id(), "type" to "slide", "title" to "",
                "description" to "", "keyPoints" to JSONArray()))
            val next = (index + 1).coerceAtMost(rows.size)
            rows.add(next, added)
            draft.selected = next
        }, enabled = enabled && rows.size < 100) { Text(uiText(R.string.ui_add_scene)) }
    }
    if (row == null) return
    key(row) {
        fun move(to: Int) {
            rows.add(to, rows.removeAt(index))
            draft.selected = to
        }
        Row {
            TextButton({ move(index - 1) }, enabled = enabled && index > 0) { Text(uiText(R.string.ui_move_up)) }
            TextButton({ move(index + 1) }, enabled = enabled && index < rows.lastIndex) { Text(uiText(R.string.ui_move_down)) }
            TextButton({ deleting = true }, enabled = enabled && rows.size > 1) { Text(uiText(R.string.ui_delete)) }
        }
        if (deleting) {
            AlertDialog(onDismissRequest = { deleting = false }, title = { Text("删除第 ${index + 1} 个场景？") },
                confirmButton = { TextButton({
                    deleting = false
                    rows.removeAt(index)
                    draft.selected = index.coerceAtMost(rows.lastIndex)
                }) { Text(uiText(R.string.ui_confirm_deletion)) } },
                dismissButton = { TextButton({ deleting = false }) { Text(uiText(R.string.ui_cancel)) } })
        }
        @Composable fun field(label: String, value: String, update: (String) -> Unit) {
            OutlinedTextField(value, update, Modifier.fillMaxWidth(), enabled = enabled, label = { Text(label) })
        }
        field("场景标题", row.title) { row.title = it.take(180) }
        var types by remember { mutableStateOf(false) }
        Box {
            OutlinedButton({ types = true }, enabled = enabled) { Text("类型 · ${kindLabel(row.type)} ▾") }
            DropdownMenu(types, { types = false }) {
                (listOf("slide", "quiz", "interactive", "pbl") + row.raw.str("type")).distinct().forEach { type ->
                    DropdownMenuItem({ Text(kindLabel(type)) }, { row.type = type; types = false })
                }
            }
        }
        field("场景说明", row.description) { row.description = it }
        field("知识点（每行一个）", row.points) { row.points = it }
        field("教学目标", row.objective) { row.objective = it }
        field("预计时长（秒，可选）", row.duration) { row.duration = it }
        if (row.type == "pbl") {
            field("项目主题", row.topic) { row.topic = it }
            field("项目任务", row.brief) { row.brief = it }
            field("目标技能（每行一个）", row.skills) { row.skills = it }
        }
        if (row.type == "interactive") {
            val widgets = mapOf("simulation" to "模拟", "diagram" to "图解", "code" to "编程",
                "game" to "游戏", "visualization3d" to "三维", "procedural-skill" to "操作流程")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                widgets.forEach { (id, text) ->
                    FilterChip(row.widgetType == id, { row.widgetType = id }, { Text(text) }, enabled = enabled)
                }
            }
            field("核心概念", row.concept) { row.concept = it }
            field("互动设计", row.design) { row.design = it }
        }
        if (row.type == "quiz") {
            field("题量（1–100）", row.count) { row.count = it }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                mapOf("easy" to "简单", "medium" to "中等", "hard" to "困难").forEach { (id, text) ->
                    FilterChip(row.difficulty == id, { row.difficulty = id }, { Text(text) }, enabled = enabled)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                mapOf("single" to "单选", "multiple" to "多选", "text" to "简答").forEach { (id, text) ->
                    FilterChip(id in row.kinds, {
                        row.kinds = if (id in row.kinds) row.kinds - id else row.kinds + id
                    }, { Text(text) }, enabled = enabled)
                }
            }
        }
        if (!draft.valid) Text("请检查第 ${rows.indexOfFirst { !it.valid } + 1} 页的标题、时长或测验设置。",
            color = MaterialTheme.colorScheme.error)
    }
}
