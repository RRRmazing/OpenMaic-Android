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
    private val archive = CourseArchive(app, repo)
    var localCourses by mutableStateOf<List<LocalCourse>>(emptyList())
        private set
    var showExport by mutableStateOf(false)
    var exportKind by mutableStateOf(ExportKind.SCRIPT)
    var savedExport by mutableStateOf<Pair<ExportKind, Uri>?>(null)
    var exportError by mutableStateOf("")
    private var exporting: Job? = null
    var server by mutableStateOf(repo.server)
        private set
    var dark by mutableStateOf(repo.darkMode())
        private set
    var settings by mutableStateOf(false)
    var course by mutableStateOf<Course?>(null)
        private set
    var editor by mutableStateOf<CourseEditor?>(null)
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
    var folders by mutableStateOf<List<CourseFolder>?>(null)
        private set
    var folderFilter by mutableStateOf<String?>(null)
    var search by mutableStateOf("")
    var folderDialog by mutableStateOf<FolderDialog?>(null)
        private set
    var folderError by mutableStateOf("")
        private set

    fun showFolderDialog(value: FolderDialog?) {
        folderError = ""
        folderDialog = value
    }

    private fun resetFolders() {
        folders = null
        folderFilter = null
        showFolderDialog(null)
    }
    var runs by mutableStateOf<List<Run>>(emptyList())
        private set
    var run by mutableStateOf<Run?>(null)
        private set
    var showRun by mutableStateOf(false)
    var attachments by mutableStateOf<List<Attachment>>(emptyList())
        private set
    var materials by mutableStateOf<Materials?>(null)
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
    var englishSettings by mutableStateOf(repo.englishSettings())
        private set

    fun changeSettingsLanguage(english: Boolean) {
        englishSettings = english
        repo.saveEnglishSettings(english)
    }

    var voice by mutableStateOf(repo.voicePreferences())
        private set
    var mute by mutableStateOf(voice.mute)
    var speed by mutableFloatStateOf(voice.speed)
    var serviceSettings by mutableStateOf<ServiceSettings?>(null)
        private set
    var serviceError by mutableIntStateOf(0)
        private set

    fun updateVoice(value: VoicePreferences) {
        voice = value
        repo.saveVoice(value)
        mute = value.mute
        speed = value.speed
    }

    fun loadModels(change: JSONObject? = null) = work {
        val base = server
        serviceError = 0
        serviceSettings = null
        try {
            val result = librarySync.withLock { repo.modelSettings(base, change) }
            if (server == base && settings) serviceSettings = result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (server != base) return@work
            serviceError = when ((e as? ApiException)?.status) {
                401, 403 -> {
                    clearUnauthorizedState(base)
                    R.string.denied_model
                }
                404 -> R.string.missing_model
                409 -> R.string.conflict_model
                else -> R.string.retry_model
            }
        }
    }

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
        viewModelScope.launch { localCourses = withContext(Dispatchers.IO) { archive.list() } }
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
        val previousScope = repo.learningScope(server)
        val (base, version) = try {
            val endpoint = repo.normalize(address)
            endpoint to librarySync.withLock { repo.connect(endpoint, code) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            connectionError = errorMessage(e)
            return@work
        }
        if (server != base || previousScope != repo.learningScope(base)) {
            materials = null
            outlineDraft = null
            stopChat()
            poll?.cancel()
            run = null
            showRun = false
            attachments = emptyList()
            cards = emptyList()
            resetFolders()
            search = ""
            runs = emptyList()
            if (course?.guide == true) {
                chat = repo.chatHistory(requireNotNull(course), base)
                director = null
                cue = emptyList()
            }
        }
        repo.saveServer(base)
        serviceSettings = null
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
            // Older servers can serve the course list without the folder API.
            try {
                val updated = repo.folders(base)
                folders = updated
                if (!folderFilter.isNullOrEmpty() && updated.none { it.id == folderFilter }) folderFilter = null
            } catch (e: IOException) {
                if (e is ApiException && e.status in listOf(401, 403)) throw e
                resetFolders()
            } catch (_: org.json.JSONException) {
                resetFolders()
            }
        } catch (e: IOException) {
            if (server != base) return@withLock
            if (CourseRepository.canUseCache(e)) {
                resetFolders()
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
        closeWorkspace()
        serviceSettings = null
        if (project != null) close()
        materials = null
        outlineDraft = null
        rewriteJob?.cancel()
        editor = null
        cards = emptyList()
        resetFolders()
        search = ""
        runs = emptyList()
        run = null
        showRun = false
        attachments = emptyList()
        repo.markAccessDenied(base)
        if (poll != currentCoroutineContext()[Job]) poll?.cancel()
    }

    fun openMaterials(rewrite: Rewrite? = null) {
        if (busy) return
        if (server.isBlank()) {
            openSettings()
            return
        }
        materials = Materials(rewrite)
        listMaterials()
    }

    fun closeMaterials() { if (!busy) materials = null }

    private fun materialWork(task: suspend Materials.() -> Unit) {
        val state = materials ?: return
        val base = server
        whenConnected {
            state.error = ""
            state.message = ""
            try {
                state.task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ApiException && e.status in listOf(401, 403)) {
                    clearUnauthorizedState(base)
                    notice = errorMessage(e)
                } else state.error = if (e is ApiException && e.status == 404)
                    "资料不存在或服务未启用知识库，请刷新或检查服务配置。" else errorMessage(e)
            }
        }
    }

    fun listMaterials(folderId: String? = null, more: Boolean = false) = materialWork {
        if (!more) {
            folder = folderId ?: folder
            filter = query.trim()
            page = page.copy(files = emptyList(), next = "")
        }
        load(repo, server, more)
    }

    fun inspectMaterial(file: MaterialFile) = materialWork {
        selected = file
        detail = null
        detail = repo.extraction(server, file.id)
    }

    fun useMaterial(file: MaterialFile) = materialWork {
        val editing = rewrite
        if (editing == null) {
            require(attachments.none { it.id == file.id }) { "本次生成已添加此资料" }
            require(attachments.size < MAX_ATTACHMENTS) { "每次生成最多添加 $MAX_ATTACHMENTS 个文件" }
            // Library 'done' also covers agent-only results, which generation rejects.
            require(detail?.str("status") == "ready") { "仅支持已完成经典提取的资料，请刷新详情或从首页添加原件。" }
            attachments = attachments + Attachment(file.id, file.name)
        } else {
            require(file.text)
            val excerpt = repo.original(server, file.id)
            if (materials !== this || editor?.rewrite !== editing) return@materialWork
            editing.reference = "@${file.name}\n$excerpt"
            editing.result = ""
        }
        materials = null
    }

    fun saveOriginal(file: MaterialFile, uri: Uri) = materialWork {
        repo.original(server, file.id, uri)
        message = "原件已保存"
    }

    fun updateMaterials(action: MaterialAction? = null, value: String = "", upload: Uri? = null) = materialWork {
        if (upload != null) {
            // Classic uploads remain available both in the library and to generation runs.
            repo.upload(server, upload)
            folder = ""
            filter = ""
            query = ""
            message = "已上传到未归档"
        } else {
            val change = requireNotNull(action)
            repo.changeMaterial(server, change, value)
            when (change.type) {
                MaterialOp.FOLDER_DELETE -> folder = ""
                MaterialOp.DELETE -> attachments = attachments.filterNot { it.id == change.id }
                MaterialOp.RENAME -> attachments = attachments.map {
                    if (it.id == change.id) it.copy(name = value.trim()) else it
                }
                else -> Unit
            }
            message = change.type.label + " · 已提交"
        }
        this.action = null
        selected = null
        detail = null
        page = page.copy(files = emptyList(), next = "")
        load(repo, server)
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

    private var outlineDraft: OutlineDraft? = null

    fun outlineFor(value: Run): OutlineDraft {
        val revision = value.outline?.optInt("revision") ?: -1
        return outlineDraft?.takeIf { it.runId == value.id && it.revision == revision }
            ?: OutlineDraft(value.id, revision, value.outline?.items("outlines").orEmpty()).also { outlineDraft = it }
    }

    fun confirm(draft: OutlineDraft) = runCommand { value ->
        check(value.id == draft.runId && value.outline?.optInt("revision") == draft.revision &&
            value.state == "awaiting_outline_confirmation") { "大纲已变化，请重新查看" }
        try {
            repo.confirm(server, value, draft.payload())
        } catch (e: ApiException) {
            if (e.status != 409) throw e
            runActionError = "大纲或任务状态已变化，请核对最新内容后再确认"
            observeRun(value.id)
            return@runCommand
        }
        outlineDraft = null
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

    var workspace by mutableStateOf<Workspace?>(null)
        private set

    fun closeWorkspace() { workspace = null }

    fun openWorkspace(card: CourseCard) {
        val state = Workspace(card, server, repo.learningScope(server))
        workspace = state
        workspaceAction(state, "list")
    }

    fun workspaceAction(state: Workspace, action: String) = work {
        if (workspace !== state) return@work
        state.message = ""
        val base = state.base
        try {
            check(base == server && state.scope == repo.learningScope(base)) { "身份已变化，请重新连接" }
            when (action) {
                "list" -> {
                    state.available = false
                    state.sessions = repo.workspaceSessions(base, state.card.id)
                    state.available = true
                    state.skills = repo.workspaceSkills(base)
                }
                "create" -> {
                    val session = repo.createWorkspace(base, state.card.id, state.skill)
                    check(session.str("stageId") == state.card.id && session.str("id").isNotBlank())
                    state.sessions = listOf(session) + state.sessions
                    state.select(session)
                    state.message = "已建立会话"
                }
                "history" -> state.history = repo.workspaceHistory(base, state.selected)
                "send" -> {
                    val text = state.input.trim()
                    check(text.isNotEmpty())
                    repo.workspaceMessage(base, state.selected, text)
                    state.input = ""
                    state.message = "服务端已接收，请稍后刷新记录"
                }
            }
            if (state.scope != repo.learningScope(base)) closeWorkspace()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (state.scope != repo.learningScope(base)) {
                closeWorkspace()
                throw IOException("身份已变化，请重新连接")
            }
            if (e is ApiException && e.status in listOf(401, 403)) {
                closeWorkspace()
                clearUnauthorizedState(base)
                throw e
            }
            state.message = if (e is ApiException && e.status == 404) "工作台未启用或会话不可用"
                else errorMessage(e)
        }
    }

    fun editCourse(id: String) = work {
        check(runs.none { it.stageId == id && it.state !in listOf("completed", "ended") }) {
            "生成任务尚未结束，暂不可编辑"
        }
        try {
            librarySync.withLock {
                val loaded = repo.editableCourse(server, id)
                editor = CourseEditor(loaded).also {
                    it.localDraft = repo.editorSnapshot(loaded, "draft")
                    it.previous = repo.editorSnapshot(loaded, "previous")
                }
            }
        } catch (e: ApiException) {
            editorAccessError(id, e)
            throw e
        }
    }

    private suspend fun editorAccessError(id: String, error: ApiException) {
        when (error.status) {
            401 -> clearUnauthorizedState(server)
            403, 404 -> {
                editor = null
                cards = cards.filterNot { it.id == id }
                repo.discardCachedCourse(server, id)
            }
        }
    }

    fun leaveEditor(keep: Boolean = false) = work {
        val current = editor ?: return@work
        try {
            repo.keepDraft(current.source, if (keep) current.history.snapshot() else null)
            editor = null
            if (keep) notice = "草稿已保存在本机"
        } catch (e: IOException) {
            current.error = "草稿存储失败，请重试"
        }
    }

    private var rewriteJob: Job? = null

    fun cancelRewrite() {
        rewriteJob?.cancel()
        editor?.rewrite = null
    }

    fun suggestEdit() {
        val current = editor ?: return
        val request = current.rewrite ?: return
        if (request.loading || request.instruction.isBlank()) return
        request.loading = true
        request.error = ""
        request.result = ""
        rewriteJob = viewModelScope.launch {
            try {
                val result = StringBuilder()
                repo.chat(current.source.server, request.body(current)) { frame ->
                    val data = frame.optJSONObject("data")
                    when (frame.str("type")) {
                        "text_delta" -> {
                            result.append(data?.optString("content").orEmpty())
                            check(result.length <= 12_000) { "建议过长，请缩小修改范围" }
                        }
                        "error" -> throw IOException(data?.str("message", "生成失败"))
                    }
                }
                check(result.isNotBlank()) { "没有收到可用文本，请修改要求后重试" }
                if (editor === current && current.rewrite === request) request.result = result.toString().trim()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is ApiException && e.status == 401) {
                    notice = errorMessage(e)
                    clearUnauthorizedState(current.source.server)
                } else request.error = errorMessage(e)
            } finally {
                request.loading = false
            }
        }
    }

    fun sharing(change: Boolean? = null) = work {
        val current = editor ?: return@work
        val state = current.sharing ?: ShareState().also { current.sharing = it }
        state.error = ""
        state.published = null
        try {
            if (change != null) {
                check(!current.dirty || !change) { "请先保存当前修改" }
                repo.publish(current.source, change)
            }
            state.published = repo.isPublic(current.source)
            if (change != null && state.published != change) state.error = "服务状态未更新，请刷新核对"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            when {
                e.message == "login_required" -> state.error = "匿名访客不能发布，请使用已登录且有发布权限的服务身份。"
                e.message == "forbidden" -> state.error = "当前身份没有课程发布权限。"
                e is ApiException && e.status == 401 -> {
                    clearUnauthorizedState(current.source.server)
                    throw e
                }
                else -> state.error = errorMessage(e)
            }
        }
    }

    fun saveEditor() = work {
        val draft = editor ?: return@work
        if (!draft.dirty) return@work
        draft.error = ""
        draft.showValidation = true
        draft.pages.forEachIndexed { index, page ->
            if (page.problem() != null) {
                draft.index = index
                return@work
            }
        }
        try {
            val document = withContext(Dispatchers.Default) { draft.document() }
            librarySync.withLock {
                if (editor !== draft) return@work
                repo.saveEdits(draft.source, document, draft.history.snapshot(original = true))
            }
            editor = null
            notice = "课程已保存"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ApiException) editorAccessError(draft.source.id, e)
            if (editor == null) throw e
            draft.error = if (e is ApiException && e.status in listOf(409, 412))
                "课程已更新，未覆盖其他修改。请复制要保留的内容，再退出并重新打开课程。" else errorMessage(e)
        }
    }

    fun importCourse(uri: Uri) = work {
        val selected = withContext(Dispatchers.IO) { archive.importFile(uri) }
        localCourses = withContext(Dispatchers.IO) { archive.list() }
        enterCourse(selected)
        notice = "已导入本机课程"
    }

    fun openLocal(local: LocalCourse) = work {
        enterCourse(withContext(Dispatchers.IO) { archive.read(local.file, local.id) })
    }

    fun removeLocal(local: LocalCourse) = work {
        clearAttempts("", local.id)
        localCourses = withContext(Dispatchers.IO) {
            check(local.file.delete()) { "无法移除本机课堂包" }
            repo.clearLearningData("", local.id)
            archive.list()
        }
    }

    fun cancelExport() { exporting?.cancel() }

    fun exportCourse(current: Course, uri: Uri?) = work {
        if (course !== current) return@work
        val kind = exportKind
        exportError = ""
        savedExport = null
        exporting = currentCoroutineContext()[Job]
        try {
            if (uri == null) {
                require(kind == ExportKind.ARCHIVE)
                val copy = withContext(Dispatchers.IO) { archive.download(current) }
                repo.savePage(copy, page)
                repo.saveNotes(copy, notes)
                localCourses = withContext(Dispatchers.IO) { archive.list() }
                showExport = false
                notice = "已保存离线副本，可从首页打开"
            } else {
                withContext(Dispatchers.IO) { archive.export(getApplication(), current, kind, uri) }
                savedExport = kind to uri
            }
        } catch (e: CancellationException) {
            exportError = "已取消导出，请检查目标位置是否存在空文件"
            throw e
        } catch (e: Exception) {
            if (e is ApiException && e.status in listOf(401, 403)) {
                close()
                clearUnauthorizedState(current.server)
                notice = "资源访问已被拒绝，请重新连接服务"
            } else exportError = errorMessage(e)
        } finally {
            exporting = null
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
        enterCourse(selected)
    }

    private fun enterCourse(selected: Course) {
        savedExport = null
        exportError = ""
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

    var project by mutableStateOf<ProjectSession?>(null)
        private set

    fun openProject(current: Course, scene: JSONObject) {
        if (course !== current || busy || project != null) return
        stopChat()
        val session = ProjectSession(current, scene, repo, viewModelScope) {
            if (current === course) {
                clearUnauthorizedState(current.server)
                notice = "项目访问已被拒绝，请重新连接服务"
            }
        }
        project = session
        session.open()
    }

    fun closeProject() {
        project?.stop()
        project = null
    }

    fun close() {
        studyCopy = null
        showExport = false
        savedExport = null
        closeProject()
        stopChat()
        course = null
    }

    fun goTo(index: Int) {
        if (project != null) return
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

    var studyCopy by mutableStateOf<StudyCopy?>(null)
        private set

    fun dismissStudy() { studyCopy = null }

    fun previewStudy() = work {
        val current = course ?: return@work
        val copy = repo.readStudy(current)
        if (current === course && tab == "笔记") studyCopy = copy
    }

    fun transferStudy(upload: Boolean) = work {
        val current = course ?: return@work
        val copy = studyCopy ?: return@work
        dismissStudy()
        if (upload) {
            val scene = current.scenes[page].getString("id")
            try {
                repo.uploadStudy(current, copy, scene, notes)
                notice = "笔记和学习位置已上传"
            } catch (e: ApiException) {
                if (e.status !in listOf(409, 500)) throw e
                notice = "未确认写入，请重新读取并核对版本"
            }
        } else {
            check(copy.seq != null && current.learningScope == repo.learningScope(current.server))
            val index = current.scenes.indexOfFirst { it.str("id") == copy.scene }
            check(index >= 0) { "对应场景已被删除，本机记录保持不变" }
            editNotes(copy.notes)
            goTo(index)
            notice = "已恢复笔记和学习位置"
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
        quizAttempts.getOrPut(Triple(course.learningScope, course.id, repo.quizVersion(course, sceneId))) {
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
        val endpoint = if (course.archive != null) "" else course.server.ifBlank { server }
        attempt.submitting = true
        attempt.grading = viewModelScope.launch {
            try {
                val graded = JSONArray(questions.mapIndexed { index, question ->
                    val key = quizQuestionId(question, index)
                    val points = question.optInt("points", 1).coerceAtLeast(1)
                    val grade = if (question.str("type") == "short_answer") {
                        if (course.archive != null) Grade(null, "本机课程请参考解析自评")
                        else if (endpoint.isBlank()) Grade(null, "连接服务后可进行 AI 评分")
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

    fun confirmFolder(name: String = "", destination: String? = null) = work {
        val action = folderDialog ?: return@work
        val base = server
        folderError = ""
        try {
            librarySync.withLock {
                if (folderDialog !== action || server != base) return@work
                when (action) {
                    is FolderDialog.Edit -> repo.saveFolder(base, action.folder?.id, name)
                    is FolderDialog.Delete -> repo.ungroupFolder(base, action.folder.id)
                    is FolderDialog.Move -> repo.moveCourse(base, action.card.id, destination)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ApiException && e.status in listOf(401, 403)) {
                clearUnauthorizedState(base)
                throw e
            }
            folderError = errorMessage(e)
            return@work
        }
        // Never repeat a successful write if the following refresh fails.
        showFolderDialog(null)
        try {
            syncLibrary(base)
            notice = when (action) {
                is FolderDialog.Edit -> "文件夹已保存"
                is FolderDialog.Delete -> "文件夹已删除，课程已保留"
                is FolderDialog.Move -> "课程已移动"
            }
        } catch (e: IOException) {
            notice = "操作已保存，请刷新课程列表。${errorMessage(e)}"
        }
    }

    fun rename(id: String, name: String) = work {
        repo.rename(server, id, name)
        syncLibrary(server)
    }

    private fun clearAttempts(base: String, id: String) {
        quizAttempts.keys.filter { it.first == repo.learningScope(base) && it.second == id }.forEach { key ->
            quizAttempts.remove(key)?.grading?.cancel()
        }
    }

    fun delete(id: String) = work {
        clearAttempts(server, id)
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
        if (current.archive != null) {
            notice = "本机课堂包不发送在线讨论请求"
            return
        }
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
