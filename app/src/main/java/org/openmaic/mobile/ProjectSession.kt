package org.openmaic.mobile

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

internal class ProjectFile(val path: String, val data: JSONObject, val writable: Boolean) {
    var text by mutableStateOf(data.getString("text"))
    val dirty get() = text != data.getString("text")
}

internal class ProjectSession(val course: Course, source: JSONObject, val repo: CourseRepository,
    private val scope: CoroutineScope, private val denied: suspend () -> Unit) {
    val scene = source.getString("id")
    val seed = source.getJSONObject("content").let {
        if (it.has("projectV3") && !it.isNull("projectV3")) null else it.getJSONObject("projectV2")
    }
    val base = course.server
    var view by mutableStateOf<JSONObject?>(null)
        private set
    var capabilities by mutableStateOf<JSONObject?>(null)
    var report by mutableStateOf<JSONObject?>(null)
    var file by mutableStateOf<ProjectFile?>(null)
    var preview by mutableStateOf<URI?>(null)
    var input by mutableStateOf("")
    var error by mutableStateOf("")
    var info by mutableStateOf("")
    var pending by mutableStateOf(false)
    var tab by mutableStateOf("任务")
    private var job: Job? = null
    val study get() = requireNotNull(view).getString("id")

    fun stop() { job?.cancel() }

    private fun runRequest(work: suspend () -> Unit) {
        if (pending) return
        pending = true
        error = ""
        info = ""
        preview = null
        job = scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = when ((e as? ApiException)?.status) {
                    401, 403 -> { denied(); "" }
                    404 -> "项目或功能不可用，请检查服务是否启用了对应版本。"
                    409 -> "进度或文件已变化，未自动重试。请保留修改后刷新。"
                    else -> e.message ?: "项目请求失败，请刷新后重试"
                }
            } finally {
                pending = false
            }
        }
    }

    fun open() = runRequest {
        view = if (seed == null) repo.projectOpen(course, scene) else repo.legacyProject(course, scene, seed)
    }

    fun refresh() = runRequest {
        val updated = repo.projectRead(base, study)
        check(updated.getString("id") == study)
        view = updated
    }

    fun features() = runRequest { capabilities = repo.sandboxFeatures(base) }

    fun command(type: String, fields: JSONObject = JSONObject()) = runRequest {
        val current = requireNotNull(view)
        val updated = repo.projectCommand(base, current, type, fields)
        check(updated.getString("id") == study)
        view = updated
        when (type) {
            "chat" -> input = ""
            "checkpoint" -> info = "沙箱检查点已保存"
            "save" -> { file = null; info = "文件已保存" }
            "next" -> tab = "任务"
        }
    }

    fun read(path: String) = runRequest {
        val current = requireNotNull(view)
        require(path in current.optJSONArray("files").strings())
        val policy = if (current.optBoolean("completedFilesAvailable")) null else repo.projectWorkspace(base, current)
        val editable = policy?.optBoolean("canEdit") == true &&
            "edit" in current.optJSONArray("actions").strings() &&
            (policy.optBoolean("planning") == (path == "PLAN.md"))
        val data = repo.projectRead(base, study, path)
        file = ProjectFile(path, data, editable && data.str("hash").isNotEmpty() && data.getString("text").length <= 64000)
    }

    fun application(action: String) = runRequest {
        val result = repo.projectApplication(base, requireNotNull(view), action)
        info = "应用状态 · " + result.str("state")
        val grant = result.optJSONObject("preview") ?: return@runRequest
        val url = runCatching { URI(grant.getString("url")) }.getOrNull() ?: error("预览链接无效")
        require(url.scheme == "https" && !url.host.isNullOrBlank() && url.userInfo == null &&
            !url.host.trimEnd('.').equals(URI(base).host?.trimEnd('.'), true)) { "已拒绝非隔离的预览地址" }
        preview = url
    }

    fun loadReport(generate: Boolean = false) = runRequest {
        val data = repo.projectReport(base, study, generate)
        check(data.getString("studyId") == study)
        report = data
    }

    fun legacy(action: String, milestone: String = "", task: String = "") = runRequest {
        val copy = JSONObject(requireNotNull(view).toString())
        val result = when (action) {
            "submit" -> {
                if (copy.optJSONObject("pendingTaskCompletion")?.str("microtaskId") == task)
                    copy.remove("pendingTaskCompletion")
                copy.getJSONArray("submissions").put(obj("id" to CourseRepository.id(), "kind" to "text",
                    "microtaskId" to task, "milestoneId" to milestone, "content" to input.trim(),
                    "createdAt" to java.time.Instant.now().toString()))
                copy
            }
            "chat", "task", "milestone", "final" -> {
                val turn = LegacyTurn(copy, task, milestone)
                val body = if (action == "chat") obj("project" to copy, "userMessage" to input.trim())
                    else obj("project" to copy, "kind" to action, "milestoneId" to milestone, "microtaskId" to task)
                repo.legacyStream(base, action != "chat", body) { turn.receive(it) }
                turn.finish(if (action == "chat") input.trim() else null)
                copy
            }
            else -> repo.legacyUpdate(base, obj("project" to copy, "action" to action, "microtaskId" to task))
        }
        view = repo.legacyProject(course, scene, requireNotNull(seed), result)
        if (action == "submit" || action == "chat") input = ""
        info = "已保存到本机"
    }
}

// Apply a complete V2 turn to a private copy. Interrupted streams never replace the saved project.
private class LegacyTurn(val project: JSONObject, val task: String, val milestone: String) {
    private val tokens = StringBuilder()
    private val messages = mutableListOf<JSONObject>()
    private var evaluated = false

    fun receive(event: JSONObject) {
        when (event.str("type")) {
            "error" -> error(event.str("message", "项目导师请求失败"))
            "token" -> tokens.append(event.optString("delta"))
            "reset_draft" -> tokens.clear()
            "project_patch" -> {
                val patch = event.getJSONObject("patch")
                when (patch.str("kind")) {
                    "message" -> messages.add(patch.getJSONObject("message"))
                    "evaluation" -> {
                        val rating = patch.getJSONObject("evaluation")
                        project.getJSONArray("evaluations").put(rating)
                        stageCompletion(rating)
                        evaluated = true
                    }
                    "handover" -> project.put("pendingHandover", patch.getJSONObject("handover"))
                    "proficiency" -> project.put("proficiencyAssessment", patch.getJSONObject("assessment"))
                    "engagement_event" -> patch.optJSONObject("event")?.let { project.getJSONArray("engagementEvents").put(it) }
                    "advance" -> {
                        project.remove("pendingTaskCompletion")
                        patch.optJSONObject("milestone")?.let { replace(project.getJSONArray("milestones"), it) }
                        for (key in listOf("completedMicrotask", "nextMicrotask")) {
                            patch.optJSONObject(key)?.let { item ->
                                project.items("milestones").forEach { replace(it.getJSONArray("microtasks"), item) }
                            }
                        }
                        for (key in listOf("engagementEvents", "runtimeEvents"))
                            patch.optJSONArray(key)?.let { project.put(key, it) }
                        if (patch.optBoolean("projectCompleted")) project.put("status", "completed").put("uiPhase", "completed")
                    }
                }
            }
        }
    }

    // Mirror taskEvaluationCanComplete in the upstream V2 task-completion kernel.
    private fun stageCompletion(rating: JSONObject) {
        if (rating.str("kind") != "task" || rating.str("microtaskId") != task) return
        val step = project.items("milestones").find { it.str("id") == milestone && it.str("status") == "active" }
            ?.items("microtasks")?.find { it.str("id") == task && it.str("status") == "in_progress" } ?: return
        project.remove("pendingTaskCompletion")
        val score = (rating.opt("score") as? Number)?.toDouble() ?: return
        if (score < 60) return
        val reason = "Latest task submission passed evaluation ($score/100)."
        project.put("pendingTaskCompletion", obj("microtaskId" to task, "milestoneId" to milestone,
            "reason" to reason, "createdAt" to java.time.Instant.now().toString(),
            "evidence" to obj("path" to "submission_passed", "signature" to "submission_passed_$task",
                "label" to step.str("title"), "note" to reason)))
    }

    private fun replace(array: JSONArray, item: JSONObject) {
        for (i in 0 until array.length()) if (array.getJSONObject(i).str("id") == item.str("id")) array.put(i, item)
    }

    fun finish(question: String?) {
        if (question == null) {
            check(evaluated) { "未收到完整评价" }
            return
        }
        val instructor = project.items("roles").first { it.str("type") == "instructor" }.getString("id")
        val thread = project.items("threads").first { it.str("agentId") == instructor }.getJSONArray("messages")
        fun message(role: String, content: String) = obj("id" to CourseRepository.id(), "roleType" to role,
            "ts" to java.time.Instant.now().toString(), "content" to content, "microtaskId" to task)
        thread.put(message("user", question))
        if (messages.isEmpty() && tokens.isNotBlank()) thread.put(message("instructor", tokens.toString()).put("agentId", instructor))
        messages.filter { it.str("roleType") != "user" }.forEach { thread.put(it) }
    }
}
