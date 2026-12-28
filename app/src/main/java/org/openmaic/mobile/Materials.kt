package org.openmaic.mobile

import androidx.compose.runtime.*
import org.json.JSONObject
import java.util.Locale

internal fun materialSize(bytes: Long) = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1048576 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
}

internal data class MaterialFolder(val id: String, val name: String, val count: Int)
internal data class MaterialPage(val files: List<MaterialFile>, val folders: List<MaterialFolder>,
    val next: String, val usage: String)

internal class MaterialFile(data: JSONObject) {
    val id = data.getString("materialId")
    val name = data.getString("name")
    val original = data.str("originalName", name)
    val mime = data.str("mime").substringBefore(';')
    val text = mime in listOf("text/plain", "text/markdown", "text/x-markdown", "text/csv")
    val extraction = data.optJSONObject("extraction") ?: JSONObject()
    val summary = data.str("folderName", "未归档") + " · " + materialSize(data.optLong("bytes")) +
        " · " + extractionLabel(extraction)
}

internal fun extractionLabel(data: JSONObject): String = when (data.str("status")) {
    "ready", "done" -> "已提取"
    "pending" -> "排队中"
    "running", "extracting" -> "提取中"
    "failed" -> "提取失败"
    else -> "未提取"
}

internal enum class MaterialOp(val label: String) {
    CREATE("新建文件夹"), FOLDER_NAME("修改文件夹名称"), FOLDER_DELETE("删除文件夹"),
    RENAME("重命名资料"), DELETE("删除资料"), EXTRACT("请求提取"), MOVE("移动到")
}

internal data class MaterialAction(val type: MaterialOp, val id: String = "", val name: String = "")

internal class Materials(val rewrite: Rewrite?) {
    var page by mutableStateOf(MaterialPage(emptyList(), emptyList(), "", ""))
    var query by mutableStateOf("")
    var filter by mutableStateOf("")
    var folder by mutableStateOf("")
    var selected by mutableStateOf<MaterialFile?>(null)
    var detail by mutableStateOf<JSONObject?>(null)
    var action by mutableStateOf<MaterialAction?>(null)
    var error by mutableStateOf("")
    var message by mutableStateOf("")

    suspend fun load(repo: CourseRepository, base: String, more: Boolean = false) {
        val result = repo.materials(base, folder, filter, if (more) page.next else "")
        page = if (more) page.copy(files = (page.files + result.files).distinctBy { it.id }, next = result.next)
            else result
    }
}
