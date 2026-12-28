package org.openmaic.mobile

import org.json.JSONArray
import org.json.JSONObject

internal fun obj(vararg values: Pair<String, Any?>) = JSONObject().apply {
    values.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
}

internal fun JSONObject.items(key: String): List<JSONObject> = optJSONArray(key).objects()
internal fun JSONArray?.objects(): List<JSONObject> =
    this?.let { array -> (0 until array.length()).mapNotNull(array::optJSONObject) }.orEmpty()

internal fun JSONArray?.strings(): List<String> =
    this?.let { array -> (0 until array.length()).mapNotNull { array.opt(it) as? String } }.orEmpty()

internal fun JSONObject.str(key: String, fallback: String = "") =
    (opt(key) as? String)?.takeIf { it.isNotBlank() } ?: fallback

internal data class Course(val document: JSONObject, val server: String, val guide: Boolean = false,
    val archive: java.io.File? = null, val learningScope: String = server,
    val clipTypes: Map<String, String> = emptyMap()) {
    val stage = document.getJSONObject("stage")
    val id = stage.getString("id")
    val title = stage.str("name", "课堂")
    val description = stage.str("description")
    val scenes = document.items("scenes").sortedBy { it.optInt("order") }
    val quizVersions = mutableMapOf<String, String>()
    val agents = stage.items("generatedAgentConfigs")
    val finished = guide || document.optJSONObject("outline")?.optBoolean("generationComplete", true) != false
}

internal data class CourseCard(
    val id: String,
    val title: String,
    val description: String,
    val count: Int,
    val guide: Boolean = false,
    val cached: Boolean = false,
    val folderId: String? = null,
)

internal data class CourseFolder(val id: String, val name: String)

// null selects all courses, "" selects only unfiled courses.
internal fun CourseCard.matches(folder: String?, query: String): Boolean =
    (folder == null || folderId.orEmpty() == folder) &&
        (title.contains(query, ignoreCase = true) || description.contains(query, ignoreCase = true))

internal data class Run(val data: JSONObject) {
    val id = data.getString("id")
    val state = data.str("state")
    val title = data.optJSONObject("input")?.str("requirement", "生成课堂") ?: "生成课堂"
    val stageId = data.str("stageId")
    val outline = data.optJSONObject("outline")
    val progress = data.optJSONObject("progress")
    val count = progress?.optInt("scenesCompleted") ?: 0
    val total = progress?.optInt("scenesTotal") ?: 0
    val error = data.optJSONObject("error")?.str("message").orEmpty()
    val status = when (state) {
        "preparing" -> "正在准备资料"
        "outlining" -> "正在编排大纲"
        "awaiting_outline_confirmation" -> "等待确认大纲"
        "generating" -> "正在生成场景"
        "completed" -> "已生成"
        "paused" -> "生成已暂停"
        "ended" -> "任务已结束"
        else -> "处理中"
    }
}

internal data class Attachment(val id: String, val name: String)
internal data class ChatLine(val id: String, val role: String, val name: String, val text: String)
internal data class Grade(val points: Int?, val feedback: String)

internal fun editBoardCode(element: JSONObject, edit: JSONObject): JSONObject {
    val operation = edit.str("kind")
    val targets = if (operation in listOf("insert_before", "insert_after")) listOf(edit.str("lineId"))
        else edit.optJSONArray("lineIds").strings()
    val lines = element.items("lines").toMutableList()
    val knownIds = lines.map { it.str("id") }.toSet()
    if (targets.isEmpty() || !knownIds.containsAll(targets)) return element
    val index = lines.indexOfFirst { it.str("id") in targets }
    val replacements = edit.items("lines")
    when (operation) {
        "insert_before" -> lines.addAll(index, replacements)
        "insert_after" -> lines.addAll(index + 1, replacements)
        "delete_lines" -> lines.removeAll { it.str("id") in targets }
        "replace_lines" -> {
            lines.removeAll { it.str("id") in targets }
            lines.addAll(index, replacements)
        }
        else -> return element
    }
    return JSONObject(element.toString()).put("lines", JSONArray(lines))
}

internal fun quizQuestionId(question: JSONObject, index: Int) = question.str("id", "question-$index")

internal fun quizAnswerKey(question: JSONObject): List<String> {
    val answers = question.optJSONArray("answer").strings().ifEmpty { listOfNotNull(question.opt("answer") as? String) }
    val options = question.items("options")
    return answers.map { stored ->
        options.singleOrNull { it.str("value") == stored }?.str("value")
            ?: options.singleOrNull { it.str("label") == stored }?.str("value")
            ?: stored
    }
}

internal fun kindLabel(type: String) = when (type) {
    "slide" -> "讲解"
    "quiz" -> "测验"
    "interactive" -> "互动"
    "pbl" -> "项目"
    else -> "场景"
}
