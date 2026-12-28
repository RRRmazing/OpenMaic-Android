package org.openmaic.mobile

import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject

// Object member ordering can change on a server round trip, array ordering is significant.
internal fun stableJson(value: Any?): String = when (value) {
    is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") {
        JSONObject.quote(it) + ":" + stableJson(value.opt(it))
    }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { stableJson(value.opt(it)) }
    is String -> JSONObject.quote(value)
    else -> value.toString()
}

internal class CourseEditor(val source: Course) {
    val pages = source.scenes.map(::EditorPage)
    val history = EditHistory(this)
    var localDraft by mutableStateOf<JSONObject?>(null)
    var previous by mutableStateOf<JSONObject?>(null)
    var rewrite by mutableStateOf<Rewrite?>(null)
    var sharing by mutableStateOf<ShareState?>(null)
    var index by mutableIntStateOf(0)
    var error by mutableStateOf("")
    var showValidation by mutableStateOf(false)
    val dirty get() = pages.any { it.changed }
    val page get() = pages[index]

    fun document(): JSONObject {
        val result = JSONObject(source.document.toString())
        val scenes = result.items("scenes").associateBy { it.getString("id") }
        pages.filter { it.changed }.forEach { it.applyTo(scenes.getValue(it.scene.getString("id"))) }
        return result
    }
}

internal class EditorPage(val scene: JSONObject) {
    val type = scene.str("type")
    var title by mutableStateOf(scene.str("title"))
    private val content = scene.optJSONObject("content")
    val blocks = if (type == "slide") content?.optJSONObject("canvas")?.items("elements")
        .orEmpty().mapIndexedNotNull { index, item ->
            if (item.str("type") == "text") SlideText(index, item.str("content")) else null
        }.filter { it.parts.isNotEmpty() } else emptyList()
    val questions = if (type == "quiz") content?.items("questions").orEmpty().map(::EditorQuestion) else emptyList()
    val changed get() = title != scene.str("title") || blocks.any { it.changed } || questions.any { it.changed }

    fun problem(): String? {
        if (title != scene.str("title") && title.isBlank()) return "请填写场景标题"
        questions.forEachIndexed { i, question ->
            if (question.changed) question.problem()?.let { return "第 ${i + 1} 题：$it" }
        }
        return null
    }

    fun applyTo(target: JSONObject) {
        if (title != scene.str("title")) target.put("title", title.trim())
        blocks.filter { it.changed }.forEach { block ->
            target.getJSONObject("content").getJSONObject("canvas").getJSONArray("elements")
                .getJSONObject(block.index).put("content", block.html())
        }
        questions.forEachIndexed { i, question ->
            if (question.changed) question.applyTo(target.getJSONObject("content").getJSONArray("questions").getJSONObject(i))
        }
        target.put("updatedAt", System.currentTimeMillis())
    }
}

// Keep HTML tags, styling, element IDs and untouched text verbatim. Only edit visible runs.
internal class SlideText(val index: Int, private val source: String) {
    private val ranges = Regex("""<[^>]*>|[^<]+""").findAll(source)
        .filter { !it.value.startsWith('<') && it.value.isNotBlank() }.toList()
    private val original = ranges.map { plainText(it.value) }
    val parts = original.toMutableStateList()
    val changed get() = parts.toList() != original

    fun html(): String {
        val result = StringBuilder(source)
        for (i in ranges.indices.reversed()) {
            if (parts[i] == original[i]) continue
            val range = ranges[i].range
            result.replace(range.first, range.last + 1, escaped(parts[i]).replace("\n", "<br>"))
        }
        return result.toString()
    }
}

internal class EditorQuestion(private val raw: JSONObject) {
    val type = raw.str("type")
    val options = raw.items("options")
    private val originalLabels = options.map { it.str("label", it.str("value")) }
    val labels = originalLabels.toMutableStateList()
    private val originalAnswers = quizAnswerKey(raw)
    var answers by mutableStateOf(originalAnswers)
    var prompt by mutableStateOf(raw.str("question"))
    var analysis by mutableStateOf(raw.str("analysis"))
    var guidance by mutableStateOf(raw.str("commentPrompt"))
    private val originalPoints = raw.optInt("points", 1).toString()
    var points by mutableStateOf(originalPoints)
    val changed get() = prompt != raw.str("question") || labels.toList() != originalLabels || answers != originalAnswers ||
        points != originalPoints || analysis != raw.str("analysis") || guidance != raw.str("commentPrompt")

    fun problem(): String? {
        if (prompt.isBlank()) return "题干不能为空"
        if ((points.toIntOrNull() ?: 0) < 1) return "分值应为正整数"
        if (type == "short_answer") return null
        if (labels.size < 2 || labels.any { it.isBlank() }) return "请填写每个选项"
        if (labels.map { it.trim() }.distinct().size != labels.size) return "选项不能重复"
        if (answers.isEmpty() && !raw.optBoolean("hasAnswer", originalAnswers.isNotEmpty())) return null
        if (answers.isEmpty() || (type == "single" && answers.size != 1) ||
            answers.any { key -> options.none { it.str("value") == key } }) return "请设置正确答案"
        return null
    }

    fun applyTo(target: JSONObject) {
        if (prompt != raw.str("question")) target.put("question", prompt.trim())
        if (points != originalPoints) target.put("points", points.toInt())
        if (analysis != raw.str("analysis")) target.put("analysis", analysis.trim())
        if (guidance != raw.str("commentPrompt")) target.put("commentPrompt", guidance.trim())
        labels.forEachIndexed { i, text ->
            if (text != originalLabels[i]) target.getJSONArray("options").getJSONObject(i).put("label", text.trim())
        }
        if (answers != originalAnswers || (labels.toList() != originalLabels && answers.isNotEmpty())) {
            target.put("answer", JSONArray(answers))
            if (answers != originalAnswers && type != "short_answer") target.put("hasAnswer", answers.isNotEmpty())
        }
    }
}
