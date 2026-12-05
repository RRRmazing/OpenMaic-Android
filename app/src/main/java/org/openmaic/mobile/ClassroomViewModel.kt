package org.openmaic.mobile

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

internal class ClassroomViewModel(app: Application) : AndroidViewModel(app) {
    val repo = CourseRepository(app)
    var server by mutableStateOf(repo.server)
        private set
    var dark by mutableStateOf(repo.darkMode())
        private set
    var settings by mutableStateOf(false)
    var course by mutableStateOf<Course?>(null)
        private set
    var page by mutableIntStateOf(0)
        private set
    var tab by mutableStateOf("课堂")
    var completed by mutableStateOf(false)
        private set
    var notes by mutableStateOf("")
        private set
    var cards by mutableStateOf<List<CourseCard>>(emptyList())
        private set
    var runs by mutableStateOf<List<Run>>(emptyList())
        private set
    var run by mutableStateOf<Run?>(null)
        private set
    var showRun by mutableStateOf(false)
    var attachments by mutableStateOf<List<Attachment>>(emptyList())
        private set
    var title by mutableStateOf("")
    var interactive by mutableStateOf(false)
    var review by mutableStateOf(true)
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf("")
    var connectionError by mutableStateOf("")
        private set
    var runActionError by mutableStateOf("")
        private set
    var chat by mutableStateOf<List<ChatLine>>(emptyList())
        private set
    var draft by mutableStateOf("")
        private set
    var asking by mutableStateOf(false)
        private set
    var cue by mutableStateOf<List<String>>(emptyList())
        private set
    var board by mutableStateOf<List<JSONObject>>(emptyList())
        private set
    var boardOpen by mutableStateOf(false)
    var remoteEffect by mutableStateOf<JSONObject?>(null)
        private set
    var mute by mutableStateOf(false)
    var speed by mutableFloatStateOf(1f)

    private var chatWork: Job? = null
    private var poll: Job? = null
    private var director: JSONObject? = null
    private var activeTurn: String? = null
    private var presetAgents by mutableStateOf<List<JSONObject>>(emptyList())
    private val librarySync = Mutex()
    private val quizAttempts = mutableMapOf<Triple<String, String, String>, QuizAttempt>()

    fun participants(value: Course): List<JSONObject> {
        val ids = value.stage.optJSONArray("agentIds").strings().ifEmpty { listOf("default-1", "default-2", "default-3") }
        return value.agents.ifEmpty { ids.mapNotNull { id -> presetAgents.firstOrNull { it.str("id") == id } } }
    }
    private var boardRevision = 0

    init {
        val savedServer = server
        viewModelScope.launch {
            try {
                syncLibrary(savedServer, restoreTask = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (server == savedServer) notice = errorMessage(e)
            }
        }
    }

    fun toggleDark() {
        dark = !dark
        repo.saveDark(dark)
    }

    fun connect(address: String, code: String) = work {
        connectionError = ""
        val (base, version) = try {
            val endpoint = repo.normalize(address)
            endpoint to librarySync.withLock { repo.connect(endpoint, code) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            connectionError = errorMessage(e)
            return@work
        }
        if (server != base) {
            stopChat()
            poll?.cancel()
            run = null
            showRun = false
            attachments = emptyList()
            cards = emptyList()
            runs = emptyList()
            if (course?.guide == true) {
                chat = repo.chatHistory(requireNotNull(course), base)
                director = null
                cue = emptyList()
            }
        }
        repo.saveServer(base)
        server = base
        settings = false
        syncLibrary(base, restoreTask = true)
        notice = "已连接 OpenMAIC $version".trim()
    }

    fun refresh() = work {
        syncLibrary(server)
    }

    private suspend fun syncLibrary(base: String, restoreTask: Boolean = false) = librarySync.withLock {
        if (base.isBlank() || server != base) return@withLock
        try {
            val nextCards = repo.library(base)
            if (server != base) return@withLock
            cards = nextCards
        } catch (e: IOException) {
            if (server != base) return@withLock
            if (CourseRepository.canUseCache(e)) {
                cards = repo.cachedLibrary(base)
            } else if (e is ApiException && e.status in listOf(401, 403)) {
                clearUnauthorizedState(base)
            }
            throw e
        }
        try {
            val nextRuns = repo.runs(base)
            if (server != base) return@withLock
            runs = nextRuns
            if (restoreTask) {
                val saved = repo.lastRun(base)
                nextRuns.firstOrNull { it.id == saved }?.let { task ->
                    run = task
                    observeRun(task.id)
                } ?: repo.saveRun(base, "")
            }
        } catch (e: ApiException) {
            if (server == base && e.status in listOf(401, 403)) clearUnauthorizedState(base)
            throw e
        }
    }

    private suspend fun clearUnauthorizedState(base: String) {
        cards = emptyList()
        runs = emptyList()
        run = null
        showRun = false
        attachments = emptyList()
        repo.markAccessDenied(base)
        if (poll != currentCoroutineContext()[Job]) poll?.cancel()
    }

    fun uploadAll(uris: List<Uri>) {
        if (uris.isEmpty()) return
        whenConnected {
            val remaining = MAX_ATTACHMENTS - attachments.size
            val files = uris.distinct()
            var failures = 0
            var firstError = ""
            for (uri in files.take(remaining)) {
                try {
                    attachments = attachments + repo.upload(server, uri)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is ApiException && e.status in listOf(401, 403)) throw e
                    if (failures++ == 0) firstError = errorMessage(e)
                }
            }
            val skipped = (files.size - remaining).coerceAtLeast(0)
            notice = listOfNotNull(
                "有 ${failures} 个文件未上传。$firstError".takeIf { failures > 0 },
                "每次生成最多添加 ${MAX_ATTACHMENTS} 个文件，本次已跳过 ${skipped} 个。".takeIf { skipped > 0 },
            ).joinToString(" ")
        }
    }

    fun remove(file: Attachment) {
        attachments = attachments - file
    }

    fun generate() {
        if (title.isBlank()) {
            notice = "先写下你想学的主题"
            return
        }
        whenConnected {
            val submittedTitle = title
            val submittedFiles = attachments
            val created = repo.start(server, submittedTitle.trim(), submittedFiles, interactive, review)
            if (title == submittedTitle) title = ""
            attachments = attachments - submittedFiles.toSet()
            showTask(created)
        }
    }

    fun selectRun(value: Run) {
        if (!busy) showTask(value)
    }

    private fun showTask(value: Run) {
        run = value
        runActionError = ""
        showRun = true
        repo.saveRun(server, value.id)
        observeRun(value.id)
    }

    fun confirm(outlines: JSONArray?) = runCommand { value ->
        repo.confirm(server, value, outlines)
        observeRun(value.id)
    }

    fun retry() = runCommand { value ->
        repo.retry(server, value)
        observeRun(value.id)
    }

    fun discard() = runCommand { value ->
        repo.discard(server, value)
        poll?.cancel()
        run = null
        runs = runs.filterNot { it.id == value.id }
        showRun = false
        repo.saveRun(server, "")
        syncLibrary(server)
    }

    private fun runCommand(command: suspend (Run) -> Unit) = work {
        val value = run ?: return@work
        runActionError = ""
        try {
            command(value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ApiException && e.status in listOf(401, 403)) clearUnauthorizedState(server)
            val message = errorMessage(e)
            if (showRun) runActionError = message else notice = message
        }
    }

    private fun observeRun(id: String) {
        poll?.cancel()
        val base = server
        poll = viewModelScope.launch {
            var failed = 0
            while (true) {
                try {
                    val value = repo.run(base, id)
                    run = value
                    failed = 0
                    if (value.state == "completed" || value.state == "ended") {
                        runs = runs.filterNot { it.id == id }
                        repo.saveRun(base, "")
                        try { syncLibrary(base) } catch (e: IOException) { notice = errorMessage(e) }
                        break
                    }
                    runs = runs.map { if (it.id == id) value else it }
                    if (value.state == "paused" || value.state == "awaiting_outline_confirmation") {
                        break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is ApiException && e.status == 404) {
                        repo.saveRun(base, "")
                        run = null
                        runs = runs.filterNot { it.id == id }
                        showRun = false
                        break
                    }
                    if (e is ApiException && e.status in listOf(401, 403)) {
                        clearUnauthorizedState(base)
                        notice = errorMessage(e)
                        break
                    }
                    if (++failed >= 3) {
                        notice = "${errorMessage(e)}。选择任务可重新查询。"
                        break
                    }
                    delay(1500)
                }
                delay(2500)
            }
        }
    }

    fun open(id: String) = work {
        val selected = try {
            repo.course(server, id)
        } catch (e: ApiException) {
            when (e.status) {
                401 -> clearUnauthorizedState(server)
                403, 404 -> cards = cards.filterNot { it.id == id }
            }
            throw e
        }
        course = selected
        page = repo.page(selected).coerceIn(0, (selected.scenes.size - 1).coerceAtLeast(0))
        notes = repo.notes(selected)
        chat = repo.chatHistory(selected, selected.server.ifBlank { server })
        draft = repo.draft(selected)
        presetAgents = emptyList()
        board = selected.stage.optJSONArray("whiteboard").objects().firstOrNull()?.items("elements").orEmpty()
        boardOpen = false
        director = null
        cue = emptyList()
        boardRevision = 0
        remoteEffect = null
        tab = "课堂"
        completed = false
        showRun = false
        if (!selected.guide && selected.agents.isEmpty()) {
            viewModelScope.launch {
                try {
                    val profiles = repo.agents(selected.server)
                    if (course?.id == selected.id && course?.server == selected.server) presetAgents = profiles
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The service can still resolve its built-in IDs.
                }
            }
        }
    }

    fun reloadCourse() = work {
        val current = course ?: return@work
        if (current.guide) return@work
        val refreshed = try {
            repo.course(current.server, current.id)
        } catch (e: ApiException) {
            if (e.status in listOf(401, 403, 404) && course === current) {
                if (e.status == 401) clearUnauthorizedState(current.server)
                else cards = cards.filterNot { it.id == current.id }
                close()
            }
            throw e
        }
        if (course !== current) return@work
        val currentId = current.scenes.getOrNull(page)?.str("id")
        course = refreshed
        page = refreshed.scenes.indexOfFirst { it.str("id") == currentId }.takeIf { it >= 0 }
            ?: page.coerceAtMost((refreshed.scenes.size - 1).coerceAtLeast(0))
        repo.savePage(refreshed, page)
    }

    fun close() {
        stopChat()
        course = null
    }

    fun goTo(index: Int) {
        val current = course ?: return
        if (index > current.scenes.lastIndex && current.finished && current.scenes.isNotEmpty()) {
            completed = true
            return
        }
        if (index in current.scenes.indices) {
            completed = false
            page = index
            remoteEffect = null
            repo.savePage(current, index)
            tab = "课堂"
        }
    }

    fun editNotes(value: String) {
        notes = value
        course?.let { repo.saveNotes(it, value) }
    }

    fun editDraft(value: String) {
        draft = value
        course?.let { repo.saveDraft(it, value) }
    }

    fun quizAttempt(course: Course, sceneId: String): QuizAttempt =
        quizAttempts.getOrPut(Triple(course.server, course.id, sceneId)) {
            QuizAttempt(repo.quiz(course, sceneId))
        }

    fun editQuizAnswer(course: Course, sceneId: String, questionId: String, value: Any) {
        val attempt = quizAttempt(course, sceneId)
        if (attempt.submitting || attempt.results != null) return
        attempt.answers = JSONObject(attempt.answers.toString()).put(questionId, value)
        repo.saveQuiz(course, sceneId, obj("answers" to attempt.answers))
    }

    fun resetQuiz(course: Course, sceneId: String) {
        val attempt = quizAttempt(course, sceneId)
        if (attempt.submitting) return
        attempt.answers = JSONObject()
        attempt.results = null
        repo.saveQuiz(course, sceneId, obj("answers" to attempt.answers))
    }

    fun submitQuiz(course: Course, sceneId: String, questions: List<JSONObject>) {
        val attempt = quizAttempt(course, sceneId)
        if (attempt.submitting || attempt.results != null || !attempt.allAnswered(questions)) return
        val answers = attempt.answers
        val endpoint = course.server.ifBlank { server }
        attempt.submitting = true
        attempt.grading = viewModelScope.launch {
            try {
                val graded = JSONArray(questions.mapIndexed { index, question ->
                    val key = quizQuestionId(question, index)
                    val points = question.optInt("points", 1).coerceAtLeast(1)
                    val grade = if (question.str("type") == "short_answer") {
                        if (endpoint.isBlank()) Grade(null, "连接服务后可进行 AI 评分")
                        else try {
                            repo.grade(endpoint, question, answers.str(key))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            Grade(null, "评分服务暂不可用，可参考解析自评")
                        }
                    } else {
                        val expected = quizAnswerKey(question).sorted()
                        val picked = answers.optJSONArray(key).strings().sorted()
                        if (expected.isEmpty() || !question.optBoolean("hasAnswer", true)) Grade(null, "请参考解析自评")
                        else Grade(if (picked == expected) points else 0, "")
                    }
                    val correct = grade.points?.let { it == points }
                    val status = when (correct) { null -> "pending"; true -> "correct"; false -> "incorrect" }
                    obj("questionId" to key, "correct" to correct, "earned" to grade.points,
                        "status" to status, "aiComment" to grade.feedback)
                })
                repo.saveQuiz(course, sceneId, obj("answers" to answers, "results" to graded))
                attempt.results = graded
            } finally {
                attempt.submitting = false
            }
        }
    }

    fun rename(id: String, name: String) = work {
        repo.rename(server, id, name)
        syncLibrary(server)
    }

    fun delete(id: String) = work {
        quizAttempts.keys.filter { it.first == server && it.second == id }.forEach { key ->
            quizAttempts.remove(key)?.grading?.cancel()
        }
        repo.delete(server, id)
        cards = cards.filterNot { it.id == id }
        syncLibrary(server)
    }

    fun openSettings() {
        connectionError = ""
        settings = true
    }

    fun changeBoard(value: Boolean) {
        boardRevision++
        boardOpen = value
        val current = course ?: return
        if (!value || current.server.isBlank() || asking) return
        val revision = boardRevision
        viewModelScope.launch {
            try {
                val projection = repo.boardProjection(current.server, current.id)
                if (projection != null && course === current && boardRevision == revision && !asking) {
                    board = projection
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The locally displayed board is still available.
            }
        }
    }

    fun ask(value: String = draft, discussion: Boolean = false, trigger: JSONObject? = null) {
        val current = course ?: return
        val text = value.trim()
        if (text.isBlank() || asking) return
        val endpoint = current.server.ifBlank { server }
        if (endpoint.isBlank()) {
            openSettings()
            notice = "连接服务后可以向课堂智能体提问"
            return
        }
        val history = chat.filter { it.text.isNotBlank() }.takeLast(30)
        val learner = ChatLine(CourseRepository.id(), "user", "我", text)
        activeTurn = learner.id
        chat = chat.filter { it.text.isNotBlank() } + learner
        repo.saveChatHistory(current, chat, endpoint)
        editDraft("")
        cue = emptyList()
        asking = true
        val scene = current.scenes.getOrNull(page)
        val initialBoardRevision = boardRevision
        val request = chatRequest(current, (history + learner), scene, discussion, trigger)
        chatWork = viewModelScope.launch {
            try {
                repo.chat(endpoint, request) { frame ->
                    withContext(Dispatchers.Main) {
                        if (activeTurn != learner.id || course?.id != current.id) return@withContext
                        val data = frame.optJSONObject("data") ?: JSONObject()
                        when (frame.str("type")) {
                            "agent_start" -> {
                                val id = data.str("messageId", CourseRepository.id())
                                if (chat.none { it.id == id }) {
                                    chat = chat + ChatLine(id, "assistant", data.str("agentName", "AI 老师"), "")
                                }
                            }
                            "text_delta" -> {
                                val id = data.str("messageId", chat.lastOrNull { it.role == "assistant" }?.id.orEmpty())
                                val content = data.optString("content")
                                if (id.isNotBlank() && chat.any { it.id == id }) {
                                    chat = chat.map { if (it.id == id) it.copy(text = it.text + content) else it }
                                } else if (content.isNotBlank()) {
                                    chat = chat + ChatLine(id.ifBlank { CourseRepository.id() }, "assistant", "AI 老师", content)
                                }
                            }
                            "action" -> data.optJSONObject("params")?.let { params ->
                                val action = JSONObject(params.toString()).put("type", data.str("actionName"))
                                if (!action.has("id")) action.put("id", data.str("actionId", CourseRepository.id()))
                                val visibleScene = course?.scenes?.getOrNull(page)
                                if (action.str("type") !in sceneEffects || visibleScene?.str("id") == scene?.str("id")) {
                                    applyAction(action, allowVisibilityChange = boardRevision == initialBoardRevision)
                                }
                            }
                            "whiteboard" -> when (data.str("kind")) {
                                "open", "close" -> if (data.optInt("manualVisibilityRevision") == boardRevision) {
                                    boardOpen = data.str("kind") == "open"
                                }
                                "visibility_query" -> repo.replyBoard(endpoint, data, boardOpen)
                                "projection" -> repo.boardProjection(endpoint, current.id)?.let { projected ->
                                    board = projected
                                }
                            }
                            "cue_user" -> {
                                val prompt = data.str("prompt")
                                if (prompt.isNotBlank()) chat = chat + ChatLine(CourseRepository.id(), "assistant", "课堂讨论", prompt)
                                cue = data.optJSONArray("options").strings()
                            }
                            "done" -> {
                                director = data.optJSONObject("directorState")
                                if (data.optBoolean("teachingAgentFailedOrEmpty") && chat.none { it.id !in (history + learner).map(ChatLine::id) && it.text.isNotBlank() }) {
                                    notice = "课堂智能体未返回可显示的内容"
                                }
                            }
                            "error" -> throw java.io.IOException(data.str("message", "课堂讨论失败"))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (activeTurn == learner.id) notice = errorMessage(e)
            } finally {
                if (activeTurn == learner.id && course?.id == current.id) {
                    activeTurn = null
                    chat = chat.filter { it.text.isNotBlank() }
                    repo.saveChatHistory(current, chat, endpoint)
                    asking = false
                }
            }
        }
    }

    fun stopChat() {
        activeTurn = null
        chatWork?.cancel()
        asking = false
        chat = chat.filter { it.text.isNotBlank() }
        course?.let { repo.saveChatHistory(it, chat, it.server.ifBlank { server }) }
    }

    fun clearBoard() {
        board = emptyList()
    }

    fun applyAction(action: JSONObject, allowVisibilityChange: Boolean = true) {
        when (val type = action.str("type")) {
            "wb_open" -> if (allowVisibilityChange) boardOpen = true
            "wb_close" -> if (allowVisibilityChange) boardOpen = false
            "wb_clear" -> clearBoard()
            "wb_delete" -> board = board.filterNot { it.str("elementId", it.str("id")) == action.str("elementId") }
            in sceneEffects -> remoteEffect = action
            "wb_edit_code" -> {
                val id = action.str("elementId")
                val operation = action.str("operation")
                val newIds = action.optJSONArray("newLineIds").strings()
                val replacedIds = action.optJSONArray("lineIds").strings()
                val replacements = if (operation == "delete_lines") emptyList() else
                    action.optString("content", "").split('\n').mapIndexed { index, line ->
                        val lineId = newIds.getOrNull(index) ?: replacedIds.getOrNull(index) ?: CourseRepository.id()
                        obj("id" to lineId, "content" to line)
                    }
                val edit = obj("kind" to operation, "lineId" to action.str("lineId"),
                    "lineIds" to action.optJSONArray("lineIds"), "lines" to JSONArray(replacements))
                board = board.map {
                    if (it.str("elementId", it.str("id")) == id && it.str("type") in listOf("wb_draw_code", "code")) {
                        editBoardCode(it, edit)
                    } else it
                }
            }
            else -> if (type.startsWith("wb_draw_")) {
                val key = action.str("elementId")
                val element = if (type == "wb_draw_code") {
                    val ids = action.optJSONArray("lineIds").strings()
                    JSONObject(action.toString()).put("lines", JSONArray(action.str("code").split('\n').mapIndexed { index, line ->
                        obj("id" to (ids.getOrNull(index) ?: "L${index + 1}"), "content" to line)
                    }))
                } else action
                board = board.filterNot { key.isNotBlank() && it.str("elementId", it.str("id")) == key } + element
                if (allowVisibilityChange) boardOpen = true
            }
        }
    }

    private fun chatRequest(current: Course, history: List<ChatLine>, scene: JSONObject?, discussion: Boolean, trigger: JSONObject?): JSONObject {
        val whiteboardActions = listOf("wb_open", "wb_close", "wb_draw_text", "wb_draw_shape", "wb_draw_latex",
            "wb_draw_table", "wb_draw_chart", "wb_draw_line", "wb_draw_code", "wb_edit_code", "wb_delete", "wb_clear")
        val generated = current.agents.map {
            val actions = if (it.str("role") == "teacher") whiteboardActions + listOf("spotlight", "laser", "play_video") else whiteboardActions
            JSONObject(it.toString()).put("allowedActions", JSONArray(actions)).put("isGenerated", true)
                .put("boundStageId", current.id)
        }
        val preset = current.stage.optJSONArray("agentIds").strings()
        val overrides = generated.ifEmpty { presetAgents.filter { !it.optBoolean("readOnly") && it.str("id") in preset } }
        val agents = if (generated.isNotEmpty()) generated.map { it.str("id") } else preset.ifEmpty {
            listOf("default-1", "default-2", "default-3")
        }
        val config = obj("agentIds" to JSONArray(agents), "agentConfigs" to JSONArray(overrides),
            "sessionType" to if (discussion) "discussion" else "qa", "piEnableWhiteboardTools" to !current.guide)
        if (discussion) config.put("discussionTopic", history.last().text)
        trigger?.str("prompt")?.takeIf(String::isNotBlank)?.let { config.put("discussionPrompt", it) }
        trigger?.str("agentId")?.takeIf { it in agents }?.let { config.put("triggerAgentId", it) }
        val messages = history.map {
            obj("id" to it.id, "role" to it.role, "parts" to JSONArray(listOf(obj("type" to "text", "text" to it.text))))
        }
        val state = obj("stage" to current.stage, "scenes" to JSONArray(current.scenes),
            "currentSceneId" to scene?.str("id"), "mode" to "playback",
            "whiteboardOpen" to boardOpen, "whiteboardManualVisibilityRevision" to boardRevision)
        current.document.optJSONObject("outline")?.optJSONArray("outlines")?.let { state.put("outlines", it) }
        scene?.str("id")?.let { id ->
            val quiz = repo.quiz(current, id)
            if (quiz.has("results")) state.put("quizResults", obj("sceneId" to id,
                "answers" to quiz.optJSONObject("answers"),
                "results" to JSONArray(quiz.items("results").filterNot { it.isNull("earned") })))
        }
        return obj("messages" to JSONArray(messages), "storeState" to state, "config" to config,
            "apiKey" to "").also { body -> director?.let { body.put("directorState", it) } }
    }

    private fun whenConnected(task: suspend () -> Unit) {
        if (server.isBlank()) {
            settings = true
            return
        }
        work(task)
    }

    private fun work(task: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = errorMessage(e)
            } finally {
                busy = false
            }
        }
    }

    private fun errorMessage(error: Exception) = when (error) {
        is ApiException -> if (error.status == 401) "访问未授权，请检查服务访问码。${error.message}" else error.message.orEmpty()
        is java.net.SocketTimeoutException -> "连接超时，请检查服务是否可达"
        is java.net.ConnectException, is java.net.UnknownHostException -> "无法连接 OpenMAIC 服务"
        else -> error.message ?: "操作失败，请重试"
    }

    companion object {
        const val MAX_ATTACHMENTS = 5
        private val sceneEffects = setOf("spotlight", "laser", "widget_highlight", "widget_setState",
            "widget_annotation", "widget_reveal", "play_video")
    }
}

internal class QuizAttempt(saved: JSONObject) {
    var answers by mutableStateOf(saved.optJSONObject("answers") ?: JSONObject())
    var results by mutableStateOf(saved.optJSONArray("results"))
    var submitting by mutableStateOf(false)
    var grading: Job? = null

    fun allAnswered(questions: List<JSONObject>) = questions.isNotEmpty() && questions.withIndex().all { (index, question) ->
        val id = quizQuestionId(question, index)
        if (question.str("type") == "short_answer") answers.str(id).isNotBlank()
        else answers.optJSONArray(id).strings().isNotEmpty()
    }
}
