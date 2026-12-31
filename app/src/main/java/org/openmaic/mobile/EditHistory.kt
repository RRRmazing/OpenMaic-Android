package org.openmaic.mobile

import android.os.SystemClock
import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject

// The same editable values drive history, local drafts and AI target selection.
// Neither the model nor a restored draft can replace scene IDs or HTML markup.
internal class EditSlot(val label: String, val read: () -> String, val write: (String) -> Unit)

internal fun EditorPage.slots(): List<EditSlot> = buildList {
    if (type !in listOf("slide", "quiz")) return@buildList
    add(EditSlot("场景标题", { title }, { title = it }))
    blocks.forEachIndexed { i, block ->
        block.parts.indices.forEach { j ->
            val label = "文本 ${i + 1}" + if (block.parts.size > 1) " · 片段 ${j + 1}" else ""
            add(EditSlot(label, { block.parts[j] }, { block.parts[j] = it }))
        }
    }
    questions.forEachIndexed { i, q ->
        val prefix = "第 ${i + 1} 题 · "
        add(EditSlot(prefix + "题干", { q.prompt }, { q.prompt = it }))
        add(EditSlot(prefix + "解析", { q.analysis }, { q.analysis = it }))
        if (q.type == "short_answer") add(EditSlot(prefix + "评分指引", { q.guidance }, { q.guidance = it }))
        q.labels.indices.forEach { j ->
            add(EditSlot(prefix + "选项 ${j + 1}", { q.labels[j] }, { q.labels[j] = it }))
        }
        // The empty label marks values not available for free-text rewriting.
        add(EditSlot("", { q.points }, { q.points = it }))
        add(EditSlot("", { JSONArray(q.answers).toString() }, { q.answers = JSONArray(it).strings() }))
    }
}

internal class EditHistory(private val editor: CourseEditor) {
    private val fields = editor.pages.map { it.slots() }
    private data class Step(val page: Int, val key: String, val before: List<List<String>>,
        val after: List<List<String>>, val time: Long)
    private val past = mutableStateListOf<Step>()
    private val future = mutableStateListOf<Step>()
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()
    var revision by mutableIntStateOf(0)
        private set

    private val initial = fields.map { row -> row.map { it.read() } }
    private var current = initial
    fun snapshot(original: Boolean = false): JSONObject {
        val rows = if (original) initial else current
        return obj("page" to editor.index, "values" to JSONArray(rows.map { JSONArray(it) }))
    }

    private fun apply(rows: List<List<String>>, index: Int) {
        require(rows.size == fields.size && rows.indices.all { rows[it].size == fields[it].size }) {
            "课程结构已变化，无法恢复此版本"
        }
        fields.forEachIndexed { i, row ->
            if (rows[i] !== current[i]) {
                row.forEachIndexed { j, field -> if (field.read() != rows[i][j]) field.write(rows[i][j]) }
            }
        }
        current = rows
        editor.index = index.coerceIn(editor.pages.indices)
        editor.error = ""
        revision++
    }

    fun restore(snapshot: JSONObject) {
        val data = snapshot.getJSONArray("values")
        val rows = (0 until data.length()).map { data.getJSONArray(it).strings() }
        val previous = current
        val index = editor.index
        apply(rows, snapshot.optInt("page"))
        record(index, "", previous)
    }

    fun change(key: String, edit: () -> Unit) {
        val index = editor.index
        val before = current
        edit()
        // Share unchanged pages between versions instead of copying an entire course on every keypress.
        current = before.toMutableList().apply { this[index] = fields[index].map { it.read() } }
        record(index, key, before)
    }

    private fun record(index: Int, key: String, before: List<List<String>>) {
        if (before == current) return
        val now = SystemClock.elapsedRealtime()
        val last = past.lastOrNull()
        val merge = key.isNotEmpty() && future.isEmpty() && last != null && last.key == key &&
            last.page == index && now - last.time < 900
        val start = if (merge) past.removeAt(past.lastIndex).before else before
        if (start != current) past.add(Step(index, key, start, current, now))
        if (past.size > 32) past.removeAt(0)
        future.clear()
        revision++
    }

    fun undo() {
        val step = past.removeAt(past.lastIndex)
        apply(step.before, step.page)
        future.add(step)
    }

    fun redo() {
        val step = future.removeAt(future.lastIndex)
        apply(step.after, step.page)
        past.add(step)
    }
}
