package org.openmaic.mobile

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpCookie
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class ApiException(val status: Int, message: String) : IOException(message)

internal class CourseRepository(private val app: Application) {
    private val prefs = app.getSharedPreferences("openmaic", Context.MODE_PRIVATE)
    private val cookies = app.getSharedPreferences("openmaic_sessions", Context.MODE_PRIVATE)
    private val cacheLock = Any()
    private val http = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val streams = http.newBuilder().readTimeout(90, TimeUnit.SECONDS).build()
    val server: String get() = prefs.getString("server", "").orEmpty()
    private val guide by lazy {
        Course(JSONObject(app.assets.open("guide-course/zh.json").bufferedReader().use { it.readText() }), "", true)
    }

    init {
        val previousEndpoint = server
        if (previousEndpoint.isNotBlank()) {
            val legacy = key("", guide.id, "chat")
            val scoped = key(learningScope(previousEndpoint), guide.id, "chat")
            prefs.getString(legacy, null)?.let { history ->
                prefs.edit {
                    if (!prefs.contains(scoped)) putString(scoped, history)
                    remove(legacy)
                }
            }
        }
    }

    fun guideCourse() = guide
    fun saveServer(value: String) = prefs.edit { putString("server", value) }
    fun darkMode() = prefs.getBoolean("dark", false)
    fun saveDark(value: Boolean) = prefs.edit { putBoolean("dark", value) }

    fun englishSettings() = prefs.getBoolean("englishSettings", false)
    fun saveEnglishSettings(value: Boolean) = prefs.edit { putBoolean("englishSettings", value) }

    fun voicePreferences() = VoicePreferences(
        prefs.getFloat("voiceSpeed", 1f), prefs.getBoolean("voiceMute", false),
        prefs.getBoolean("deviceOnly", false), prefs.getFloat("voicePitch", 1f),
    )

    fun saveVoice(value: VoicePreferences) = prefs.edit {
        putFloat("voiceSpeed", value.speed)
        putBoolean("voiceMute", value.mute)
        putBoolean("deviceOnly", value.deviceOnly)
        putFloat("voicePitch", value.pitch)
    }

    fun visitorLabel(base: String) = cookieValue(base, "anonymous_id")?.let { digest("$base/$it").take(8) }

    suspend fun modelSettings(base: String, change: JSONObject? = null) = withContext(Dispatchers.IO) {
        parseSettings(json(base, "/api/model-config", if (change == null) "GET" else "PUT", change))
    }

    fun normalize(raw: String): String {
        val uri = runCatching { URI(raw.trim().trimEnd('/')) }.getOrNull()
        require(uri != null && uri.scheme in listOf("http", "https") && uri.host != null &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/")) {
            "请输入 OpenMAIC 服务根地址，例如 http://10.0.2.2:3000"
        }
        require(uri.port == -1 || uri.port in 1..65535) { "服务端口必须在 1–65535 之间" }
        requireAllowedTransport(uri)
        return URI(uri.scheme, null, uri.host.lowercase(Locale.ROOT),
            if (uri.port == uri.toURL().defaultPort) -1 else uri.port, null, null, null).toString()
    }

    private fun requireAllowedTransport(uri: URI) {
        val debug = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        require(uri.scheme == "https" || (uri.scheme == "http" && debug && isLocalHost(uri.host.orEmpty()))) {
            "请使用 HTTPS。调试版仅允许对本机或私有 IPv4 地址使用 HTTP。"
        }
    }

    private fun isLocalHost(host: String): Boolean {
        if (host.equals("localhost", true) || host == "[::1]") return true
        val octets = host.split('.').mapNotNull { part ->
            part.toIntOrNull()?.takeIf { it in 0..255 && it.toString() == part }
        }
        if (octets.size != 4 || host.count { it == '.' } != 3) return false
        val (first, second) = octets
        return first == 127 || first == 10 || (first == 172 && second in 16..31) || (first == 192 && second == 168)
    }

    suspend fun connect(base: String, code: String): String {
        val status = json(base, "/api/access-code/status")
        if (status.optBoolean("enabled") && (!status.optBoolean("authenticated") || code.isNotBlank())) {
            if (code.isBlank()) throw IOException("此服务需要访问码")
            json(base, "/api/access-code/verify", "POST", obj("code" to code))
        }
        val health = json(base, "/api/health")
        check(health.str("status") == "ok") { "此地址未返回 OpenMAIC 健康状态" }
        library(base)
        return health.str("version")
    }

    suspend fun library(base: String): List<CourseCard> {
        val stages = try {
            json(base, "/api/stages").getJSONArray("stages").objects()
        } catch (e: ApiException) {
            if (e.status in listOf(401, 403)) markAccessDenied(base)
            throw e
        }
        return withContext(Dispatchers.IO) {
            synchronized(cacheLock) {
                val available = stages.map { item ->
                    val id = item.getString("id")
                    CourseCard(id, item.str("name", "课堂"), item.str("description"), item.optInt("sceneCount"),
                        cached = cache(base, id).baseFile.exists(), folderId = item.str("folderId").ifBlank { null })
                }
                val visibleFiles = available.mapTo(hashSetOf()) { "${digest(it.id)}.json" }
                folder(base).listFiles().orEmpty().filter { it.extension == "json" && it.name !in visibleFiles }
                    .forEach { AtomicFile(it).delete() }
                prefs.edit { remove(key(base, "", "offline-denied")) }
                available
            }
        }
    }

    suspend fun agents(base: String): List<JSONObject> = json(base, "/api/agents").items("agents")

    suspend fun cachedLibrary(base: String): List<CourseCard> = withContext(Dispatchers.IO) {
        if (!offlineAllowed(base)) return@withContext emptyList()
        synchronized(cacheLock) {
            folder(base).listFiles().orEmpty().filter { it.extension == "json" }.mapNotNull { file ->
                readCache(AtomicFile(file), base)?.let { CourseCard(it.id, it.title, it.description, it.scenes.size, cached = true) }
            }.sortedBy { it.title }
        }
    }

    suspend fun course(base: String, id: String): Course {
        if (id == guide.id) return guide
        val result = try {
            Course(json(base, "/api/stages/${segment(id)}"), base, learningScope = learningScope(base))
        } catch (e: IOException) {
            if (e is ApiException && e.status == 401) markAccessDenied(base)
            if (e is ApiException && e.status in listOf(403, 404)) {
                withContext(Dispatchers.IO) { synchronized(cacheLock) { cache(base, id).delete() } }
            }
            if (!canUseCache(e) || !offlineAllowed(base)) throw e
            val local = withContext(Dispatchers.IO) { synchronized(cacheLock) { readCache(cache(base, id), base) } }
            if (local == null) throw e
            migrateQuizAnswers(local, local)
            return local
        }
        withContext(Dispatchers.IO) {
            synchronized(cacheLock) {
                // A cache write failure should not turn a successful fetch into an old lesson.
                runCatching { cacheCourse(result) }
            }
        }
        return result
    }

    // Never edit a stale fallback from the offline course cache.
    suspend fun editableCourse(base: String, id: String): Course {
        require(id != guide.id) { "内置入门课只读" }
        val course = Course(json(base, "/api/stages/${segment(id)}"), base, learningScope = learningScope(base))
        check(course.id == id && course.finished) { "课程尚未生成完成，暂不可编辑" }
        check(course.scenes.isNotEmpty() && course.scenes.all { it.str("id").isNotBlank() } &&
            course.scenes.distinctBy { it.str("id") }.size == course.scenes.size) { "场景为空或标识异常，无法编辑" }
        return course
    }

    private suspend fun checkCurrent(original: Course) {
        val latest = editableCourse(original.server, original.id)
        val unchanged = withContext(Dispatchers.Default) { stableJson(original.document) == stableJson(latest.document) }
        if (!unchanged) throw ApiException(409, "课程已在其他位置修改，请重新打开最新版本")
    }

    suspend fun saveEdits(original: Course, document: JSONObject, previous: JSONObject) {
        val base = original.server
        val id = original.id
        // The upstream PUT has no If-Match support. Check the entire source immediately before writing.
        checkCurrent(original)
        val result = json(base, "/api/stages/${segment(id)}", "PUT", document)
        if (!result.optBoolean("success")) throw IOException("未收到保存确认，请重新打开核对")
        withContext(Dispatchers.IO) {
            synchronized(cacheLock) {
                runCatching { cacheCourse(Course(document, base, learningScope = original.learningScope)) }.onFailure { cache(base, id).delete() }
                editFile(base, id, "draft").delete()
                runCatching { saveSnapshot(base, id, "previous", document, previous) }
                    .onFailure { editFile(base, id, "previous").delete() }
            }
        }
    }

    private fun editFile(base: String, id: String, kind: String) =
        AtomicFile(File(folder(base), "workbench/${digest(id)}-$kind.json"))

    private fun signature(document: JSONObject): String {
        // PUT sets stage.updatedAt on the server. Compare all other content for local recovery.
        val copy = JSONObject(document.toString())
        copy.getJSONObject("stage").remove("updatedAt")
        return digest(stableJson(copy))
    }

    private fun saveSnapshot(base: String, id: String, kind: String, document: JSONObject, snapshot: JSONObject) {
        writeCache(editFile(base, id, kind), snapshot.put("source", signature(document)))
    }

    suspend fun editorSnapshot(course: Course, kind: String): JSONObject? = withContext(Dispatchers.IO) {
        val file = editFile(course.server, course.id, kind)
        val data = synchronized(cacheLock) {
            runCatching { JSONObject(file.readFully().toString(Charsets.UTF_8)) }.getOrNull()
        }
        data?.takeIf { it.str("source") == signature(course.document) }
    }

    suspend fun keepDraft(course: Course, snapshot: JSONObject?) = withContext(Dispatchers.IO) {
        synchronized(cacheLock) {
            if (snapshot == null) editFile(course.server, course.id, "draft").delete()
            else saveSnapshot(course.server, course.id, "draft", course.document, snapshot)
        }
    }

    suspend fun isPublic(course: Course) =
        json(course.server, "/api/stages/${segment(course.id)}/status").getBoolean("isPublic")

    fun classroomLink(course: Course) = "${course.server}/classroom/${segment(course.id)}"

    suspend fun publish(course: Course, makePublic: Boolean) {
        if (makePublic) checkCurrent(course)
        val action = if (makePublic) "publish" else "unpublish"
        val result = json(course.server, "/api/stages/${segment(course.id)}/$action", "POST")
        check(result.optBoolean("success")) { "未收到服务确认，请重新查看发布状态" }
    }

    suspend fun discardCachedCourse(base: String, id: String) = withContext(Dispatchers.IO) {
        synchronized(cacheLock) { cache(base, id).delete() }
    }

    private fun cacheCourse(course: Course) {
        val file = cache(course.server, course.id)
        // Attribute pre-editor answers only to the questions actually present in the old cache.
        if (course.scenes.any { it.str("type") == "quiz" && prefs.contains(key(course.learningScope, course.id, "quiz:${it.str("id")}")) })
            migrateQuizAnswers(course, readCache(file, course.server))
        writeCache(file, course.document)
    }

    private fun migrateQuizAnswers(course: Course, old: Course?) {
        course.scenes.filter { it.str("type") == "quiz" }.forEach { scene ->
            val id = scene.str("id")
            val legacy = key(course.learningScope, course.id, "quiz:$id")
            val saved = prefs.getString(legacy, null) ?: return@forEach
            val version = if (old != null && old.scenes.any { it.str("id") == id && it.str("type") == "quiz" })
                quizVersion(old, id) else "$id:unverified"
            val versioned = key(course.learningScope, course.id, "quiz:$version")
            prefs.edit {
                if (!prefs.contains(versioned)) putString(versioned, saved)
                remove(legacy)
            }
        }
    }

    suspend fun folders(base: String): List<CourseFolder> =
        json(base, "/api/folders").getJSONArray("folders").objects().map {
            CourseFolder(it.getString("id"), it.getString("name"))
        }

    suspend fun saveFolder(base: String, id: String?, name: String) {
        val body = obj("name" to name.trim())
        if (id == null) json(base, "/api/folders", "POST", body)
        else json(base, "/api/folders/${segment(id)}", "PATCH", body)
    }

    suspend fun ungroupFolder(base: String, id: String) {
        json(base, "/api/folders/${segment(id)}?mode=ungroup", "DELETE")
    }

    suspend fun moveCourse(base: String, id: String, folderId: String?) {
        json(base, "/api/folders/members", "POST", obj("stageId" to id, "folderId" to folderId))
    }

    suspend fun rename(base: String, id: String, title: String) {
        json(base, "/api/stages/${segment(id)}", "PATCH", obj("name" to title))
        withContext(Dispatchers.IO) {
            synchronized(cacheLock) {
                val file = cache(base, id)
                readCache(file, base)?.let { course ->
                    course.stage.put("name", title)
                    try { writeCache(file, course.document) } catch (_: IOException) { file.delete() }
                }
            }
        }
    }

    suspend fun delete(base: String, id: String) {
        json(base, "/api/stages/${segment(id)}", "DELETE")
        withContext(Dispatchers.IO) {
            synchronized(cacheLock) {
                cache(base, id).delete()
                editFile(base, id, "draft").delete()
                editFile(base, id, "previous").delete()
            }
        }
        clearLearningData(base, id)
    }

    fun clearLearningData(base: String, id: String) {
        prefs.edit {
            listOf("page", "notes", "draft", "chat").forEach { remove(key(learningScope(base), id, it)) }
            allQuizKeys(base, id).forEach { remove(it) }
        }
    }

    suspend fun materials(base: String, folder: String, query: String, before: String): MaterialPage {
        val path = buildString {
            append("/api/materials/library?sources=1&limit=30")
            if (folder.isNotEmpty()) append("&folderId=" + segment(folder))
            if (query.isNotBlank()) append("&query=" + segment(query.trim()))
            if (before.isNotEmpty()) append("&limits=0&before=" + segment(before))
        }
        val data = json(base, path)
        val folders = if (before.isEmpty()) json(base, "/api/materials/folders").items("folders").map {
            MaterialFolder(it.getString("id"), it.getString("name"), it.optInt("materialCount"))
        } else emptyList()
        return MaterialPage(data.items("materials").filter { it.str("kind") == "source" }.map(::MaterialFile),
            folders, data.str("nextBefore"), data.optJSONObject("limits")?.let {
                "资料 ${it.optInt("usedCount")} / ${it.optInt("maxCount")}  ·  已用 ${materialSize(it.optLong("usedBytes"))}"
            }.orEmpty())
    }

    private fun materialPath(id: String, folder: Boolean = false): String {
        require(id.isNotBlank() && id != "." && id != "..")
        return "/api/materials/" + (if (folder) "folders/" else "") + segment(id)
    }

    suspend fun extraction(base: String, id: String): JSONObject {
        val file = json(base, materialPath(id)).getJSONObject("material")
        require(file.str("materialId") == id && file.str("kind") == "source")
        return file.optJSONObject("extraction") ?: JSONObject()
    }

    suspend fun changeMaterial(base: String, action: MaterialAction, value: String) {
        val id = action.id
        val folders = "/api/materials/folders"
        val name = obj("name" to value.trim())
        when (action.type) {
            MaterialOp.CREATE -> json(base, folders, "POST", name)
            MaterialOp.FOLDER_NAME -> json(base, materialPath(id, folder = true), "PATCH", name)
            MaterialOp.FOLDER_DELETE -> json(base, materialPath(id, folder = true), "DELETE")
            MaterialOp.RENAME -> json(base, materialPath(id), "PATCH", name)
            MaterialOp.DELETE -> json(base, materialPath(id), "DELETE")
            MaterialOp.EXTRACT -> json(base, materialPath(id) + "/extraction", "POST")
            MaterialOp.MOVE -> json(base, "/api/materials/move", "POST",
                obj("materialIds" to JSONArray(listOf(id)), "folderId" to value.ifEmpty { null }))
        }
    }

    suspend fun original(base: String, id: String, destination: Uri? = null): String {
        val call = request(base, materialPath(id) + "/original", "GET").header("Accept", "*/*").build()
        return execute(http.newCall(call)) { response ->
            checkResponse(base, response)
            val input = requireNotNull(response.body).byteStream()
            if (destination == null) {
                val reader = input.bufferedReader(Charsets.UTF_8)
                val excerpt = StringBuilder()
                while (excerpt.length <= 3000) {
                    val ch = reader.read()
                    if (ch < 0) break
                    excerpt.append(ch.toChar())
                }
                require(excerpt.isNotBlank() && '\u0000' !in excerpt && '\uFFFD' !in excerpt) { "需要 UTF-8 文本原件" }
                excerpt.take(3000).toString().dropLastWhile { it.isHighSurrogate() } +
                    if (excerpt.length > 3000) "…（已截取）" else ""
            } else {
                val out = app.contentResolver.openOutputStream(destination, "wt") ?: throw IOException("无法写入原件")
                out.use { input.copyTo(it) }
                ""
            }
        }
    }

    suspend fun upload(base: String, uri: Uri): Attachment {
        val source = withContext(Dispatchers.IO) {
            val resolver = app.contentResolver
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "material"
            val size = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L } ?: -1L
            val reportedMime = resolver.getType(uri).orEmpty()
            val mime = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
                "pdf" -> "application/pdf"
                "md", "markdown" -> "text/markdown"
                "txt" -> "text/plain"
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                else -> reportedMime.ifBlank { "application/octet-stream" }
            }
            Triple(name, size, mime)
        }
        val (name, size, mime) = source
        require(size != 0L) { "所选文件为空" }
        val body = object : RequestBody() {
            override fun contentType() = mime.toMediaTypeOrNull() ?: BINARY
            override fun contentLength() = size.coerceAtLeast(-1L)
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                val input = app.contentResolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
                input.use { it.copyTo(sink.outputStream()) }
            }
        }
        val response = exchange(base, request(base, "/api/materials", "POST", body)
            .header("x-material-filename", segment(name)).build())
        return Attachment(response.getString("materialId"), name)
    }

    suspend fun start(base: String, title: String, files: List<Attachment>, interactive: Boolean, review: Boolean) =
        Run(json(base, "/api/generation-runs", "POST", obj(
            "requirement" to title, "materialIds" to JSONArray(files.map { it.id }),
            "interactive" to interactive, "outlineReview" to if (review) "wait" else "auto",
        )).getJSONObject("run"))

    suspend fun runs(base: String) =
        json(base, "/api/generation-runs?active=1").items("runs").map(::Run)

    suspend fun run(base: String, id: String) = Run(json(base, "/api/generation-runs/${segment(id)}").getJSONObject("run"))

    suspend fun confirm(base: String, run: Run, outlines: JSONArray?) {
        val revision = requireNotNull(run.outline).getInt("revision")
        val suffix = if (outlines == null) "" else "-${digest(stableJson(outlines)).take(24)}"
        val body = obj("commandId" to "android-confirm-$revision$suffix", "outlineRevision" to revision)
        if (outlines != null) body.put("outlines", outlines)
        json(base, "/api/generation-runs/${segment(run.id)}/confirm-outline", "POST", body)
    }

    suspend fun retry(base: String, run: Run) {
        json(base, "/api/generation-runs/${segment(run.id)}/retry", "POST",
            obj("commandId" to "android-retry-${run.data.optLong("seq")}"))
    }

    suspend fun discard(base: String, run: Run) {
        json(base, "/api/generation-runs/${segment(run.id)}", "DELETE")
    }

    fun lastRun(base: String) = prefs.getString(key(learningScope(base), "", "run"), "").orEmpty()
    fun saveRun(base: String, id: String) = prefs.edit { putString(key(learningScope(base), "", "run"), id) }
    fun page(course: Course) = prefs.getInt(key(course.learningScope, course.id, "page"), 0)
    fun savePage(course: Course, page: Int) = prefs.edit { putInt(key(course.learningScope, course.id, "page"), page) }
    fun notes(course: Course) = prefs.getString(key(course.learningScope, course.id, "notes"), "").orEmpty()
    fun saveNotes(course: Course, notes: String) = prefs.edit { putString(key(course.learningScope, course.id, "notes"), notes) }
    fun draft(course: Course) = prefs.getString(key(course.learningScope, course.id, "draft"), "").orEmpty()
    fun saveDraft(course: Course, value: String) = prefs.edit { putString(key(course.learningScope, course.id, "draft"), value) }
    fun quizVersion(course: Course, sceneId: String): String {
        if (course.guide) return sceneId
        return course.quizVersions.getOrPut(sceneId) {
            val questions = course.scenes.firstOrNull { it.str("id") == sceneId }
                ?.optJSONObject("content")?.optJSONArray("questions")
            "$sceneId:${digest(stableJson(questions))}"
        }
    }

    fun quiz(course: Course, sceneId: String): JSONObject =
        runCatching { JSONObject(prefs.getString(key(course.learningScope, course.id, "quiz:${quizVersion(course, sceneId)}"), "{}").orEmpty()) }
            .getOrDefault(JSONObject())
    fun saveQuiz(course: Course, sceneId: String, state: JSONObject) = prefs.edit {
        putString(key(course.learningScope, course.id, "quiz:${quizVersion(course, sceneId)}"), state.toString())
    }

    fun chatHistory(course: Course, endpoint: String): List<ChatLine> {
        val raw = prefs.getString(key(if (course.guide) learningScope(endpoint) else course.learningScope, course.id, "chat"), "[]").orEmpty()
        return runCatching {
            JSONArray(raw).objects().map { ChatLine(it.getString("id"), it.str("role"), it.str("name"), it.str("text")) }
        }.getOrDefault(emptyList())
    }

    fun saveChatHistory(course: Course, history: List<ChatLine>, endpoint: String) {
        val messages = history.takeLast(60).map {
            obj("id" to it.id, "role" to it.role, "name" to it.name, "text" to it.text)
        }
        prefs.edit { putString(key(if (course.guide) learningScope(endpoint) else course.learningScope, course.id, "chat"), JSONArray(messages).toString()) }
    }

    suspend fun replyBoard(base: String, event: JSONObject, shown: Boolean) {
        json(base, "/api/chat/pi/whiteboard-visibility", "POST", obj(
            "queryId" to event.str("queryId"), "stageId" to event.str("stageId"),
            "visibility" to if (shown) "open" else "closed",
        ))
    }

    private suspend fun studySession(course: Course, create: Boolean): String? {
        val base = course.server
        check(base.isNotBlank() && !course.guide && course.finished && offlineAllowed(base))
        val owner = json(base, "/api/persistence/learner-key").getString("learnerKey")
        check(owner.isNotBlank() && learningScope(base) == course.learningScope) { "身份已变化，请重新打开课程" }
        val path = "/api/persistence/runtime"
        val sessions = json(base, "$path/stages/${segment(course.id)}/learners/${segment(owner)}/sessions")
            .items("items").filter { it.str("kind") == "androidStudy" && it.str("status") == "active" }
        check(sessions.size <= 1) { "存在多份学习记录，请先核对" }
        sessions.singleOrNull()?.let { return it.getString("id") }
        if (!create) return null
        val now = java.time.Instant.now().toString()
        val id = digest("androidStudy\n$owner\n${course.id}")
        check(learningScope(base) == course.learningScope) { "身份已变化，请重新打开课程" }
        val result = json(base, "$path/sessions", "POST", obj("id" to id, "stageId" to course.id,
            "kind" to "androidStudy", "learnerKey" to owner, "status" to "active",
            "createdAt" to now, "updatedAt" to now))
        check(result.str("id") == id) { "请重新读取学习记录" }
        return id
    }

    suspend fun readStudy(course: Course): StudyCopy {
        val session = studySession(course, false) ?: return StudyCopy()
        val rows = json(course.server, "/api/persistence/runtime/sessions/${segment(session)}/records").items("items")
        check(learningScope(course.server) == course.learningScope) { "身份已变化，请重新打开课程" }
        val row = rows.maxByOrNull { it.getLong("seq") } ?: return StudyCopy(session)
        val payload = row.getJSONObject("payload")
        val notes = payload.getString("notes")
        check(payload.getInt("version") == 1 && notes.length <= 40_000) { "服务端笔记格式不兼容" }
        return StudyCopy(session, row.getLong("seq"), row.getString("sceneId"), notes)
    }

    suspend fun uploadStudy(course: Course, previous: StudyCopy, scene: String, notes: String) {
        val session = requireNotNull(studySession(course, true))
        check(previous.session == null || session == previous.session) { "记录已变化，请重新读取" }
        check(learningScope(course.server) == course.learningScope) { "身份已变化，请重新打开课程" }
        val id = UUID.randomUUID().toString()
        val result = json(course.server, "/api/persistence/runtime/sessions/${segment(session)}/records", "POST",
            obj("id" to id, "sessionId" to session, "sceneId" to scene, "expectedLastSeq" to previous.seq,
                "createdAt" to java.time.Instant.now().toString(), "payload" to obj("version" to 1, "notes" to notes)))
        check(result.str("id") == id) { "未确认写入，请重新读取" }
    }

    suspend fun boardProjection(base: String, stageId: String): List<JSONObject>? {
        val owner = json(base, "/api/persistence/learner-key").getString("learnerKey")
        val prefix = "/api/persistence/runtime"
        val sessions = json(base, "$prefix/stages/${segment(stageId)}/learners/${segment(owner)}/sessions").items("items")
        val session = sessions.firstOrNull { it.str("kind") == "whiteboard" && it.str("status") == "active" }
            ?: return null
        val records = json(base, "$prefix/sessions/${segment(session.getString("id"))}/records").items("items")
        val elements = linkedMapOf<String, JSONObject>()
        for (record in records.sortedBy { it.optLong("seq") }) {
            val operation = record.optJSONObject("payload")?.optJSONObject("operation") ?: continue
            when (operation.str("kind")) {
                "legacy_snapshot_imported" -> {
                    elements.clear()
                    operation.optJSONObject("whiteboard")?.items("elements")?.forEach {
                        elements[it.str("id")] = it
                    }
                }
                "element_added" -> operation.optJSONObject("element")?.let { elements[it.str("id")] = it }
                "element_deleted" -> elements.remove(operation.str("elementId"))
                "elements_cleared" -> elements.clear()
                "code_lines_edited" -> {
                    val id = operation.str("elementId")
                    val element = elements[id] ?: continue
                    val edit = operation.optJSONObject("edit") ?: continue
                    if (element.str("type") == "code") elements[id] = editBoardCode(element, edit)
                }
            }
        }
        return elements.values.toList()
    }

    suspend fun grade(base: String, question: JSONObject, answer: String): Grade {
        val points = question.optInt("points", 1).coerceAtLeast(1)
        val response = json(base, "/api/quiz-grade", "POST", obj(
            "question" to question.str("question"), "userAnswer" to answer, "points" to points,
            "commentPrompt" to question.optString("commentPrompt"), "language" to "zh-CN",
        ))
        return Grade(response.getInt("score").coerceIn(0, points), response.str("comment"))
    }

    suspend fun projectOpen(course: Course, scene: String) = json(course.server, "/api/pbl/v3", "POST",
        obj("action" to "open", "stageId" to course.id, "sceneId" to scene))

    suspend fun projectRead(base: String, id: String, file: String? = null) =
        json(base, "/api/pbl/v3?id=" + segment(id) + (file?.let { "&file=" + segment(it) } ?: ""))

    suspend fun projectCommand(base: String, view: JSONObject, type: String, fields: JSONObject) =
        json(base, "/api/pbl/v3", "POST", obj("action" to "command", "studyId" to view.getString("id"),
            "command" to fields.put("id", id()).put("type", type).put("revision", view.getLong("revision"))))
            .getJSONObject("view")

    suspend fun projectReport(base: String, study: String, generate: Boolean) =
        json(base, "/api/pbl/v3/report?id=" + segment(study), if (generate) "POST" else "GET")

    suspend fun sandboxFeatures(base: String): JSONObject {
        val query = request(base, "/api/sandbox/capabilities", "GET")
            .header("x-openmaic-sandbox", "1").build()
        return exchange(base, query).getJSONObject("data")
    }

    suspend fun projectWorkspace(base: String, view: JSONObject): JSONObject {
        val policy = json(base, "/api/pbl/v3/workspace?id=" + segment(view.getString("id")))
        check(policy.getString("environmentId") == view.getString("environmentId") &&
            policy.getLong("revision") == view.getLong("revision")) { "工作区已变化，请刷新项目" }
        return policy
    }

    suspend fun projectApplication(base: String, view: JSONObject, action: String): JSONObject {
        val policy = projectWorkspace(base, view)
        return json(base, "/api/pbl/v3/application", "POST", obj("studyId" to view.getString("id"),
            "action" to action, "id" to id(), "environmentId" to policy.getString("environmentId"),
            "epoch" to policy.getLong("epoch"), "revision" to policy.getLong("revision")))
    }

    suspend fun legacyUpdate(base: String, body: JSONObject) =
        json(base, "/api/pbl/v2/task/update", "POST", body).getJSONObject("project")

    suspend fun legacyStream(base: String, evaluate: Boolean, body: JSONObject, event: suspend (JSONObject) -> Unit) =
        events(base, if (evaluate) "/api/pbl/v2/evaluate" else "/api/pbl/v2/instructor", body, true, event)

    suspend fun legacyProject(course: Course, scene: String, seed: JSONObject, save: JSONObject? = null) =
        withContext(Dispatchers.IO) {
            check(offlineAllowed(course.server)) { "请重新连接服务" }
            val key = digest(JSONArray(listOf(course.id, scene, seed.toString())).toString())
            val file = AtomicFile(File(folder(course.server), "projects/$key.json"))
            if (save != null) {
                writeCache(file, save)
                save
            } else if (file.baseFile.exists()) JSONObject(file.readFully().toString(Charsets.UTF_8))
            else JSONObject(seed.toString())
        }

    suspend fun workspaceSessions(base: String, stage: String) =
        json(base, "/api/agent/sessions").items("items").filter { it.str("stageId") == stage }

    suspend fun workspaceSkills(base: String) = json(base, "/api/agent/skills").items("items")

    suspend fun createWorkspace(base: String, stage: String, skill: String): JSONObject {
        check(editableCourse(base, stage).finished)
        return json(base, "/api/agent/sessions", "POST",
            obj("stageId" to stage, "existingCourse" to true, "locale" to "zh-CN").apply {
                if (skill.isNotBlank()) put("skill", skill)
            })
    }

    suspend fun workspaceMessage(base: String, id: String, text: String) {
        val result = json(base, "/api/agent/sessions/${segment(id)}/messages", "POST", obj("text" to text))
        check(result.str("id") == id && result.has("message")) { "未确认发送，请刷新会话" }
    }

    // Read only the durable backlog. Never render tool arguments or reasoning.
    suspend fun workspaceHistory(base: String, id: String): List<String> {
        val messages = ArrayDeque<String>()
        val call = streams.newCall(request(base, "/api/agent/sessions/${segment(id)}/events", "GET")
            .header("Accept", "text/event-stream").build())
        call.timeout().timeout(30, TimeUnit.SECONDS)
        return execute(call) { response ->
            checkResponse(base, response)
            val source = requireNotNull(response.body).source()
            var name = ""
            var size = 0
            while (!source.exhausted()) {
                val line = source.readUtf8LineStrict(MAX_EVENT.toLong())
                size += line.length + 1
                check(size <= 8 * MAX_EVENT) { "会话过长，请在网页工作台查看" }
                if (line.startsWith("event:")) name = line.substringAfter(':').trim()
                if (!line.startsWith("data:")) continue
                val event = JSONObject(line.substringAfter(':').trim())
                if (name == "caught_up") {
                    check(!event.optBoolean("degraded")) { "历史记录不完整，请刷新" }
                    return@execute messages.toList()
                }
                val data = event.optJSONObject("data") ?: continue
                val message = data.optJSONObject("message")
                val text = when {
                    name == "user_message" -> data.str("text")
                    name == "message_end" && message?.str("role") == "assistant" ->
                        message.items("content").filter { it.str("type") == "text" }.joinToString("\n") { it.str("text") }
                    else -> ""
                }
                if (text.isNotBlank()) {
                    messages.addLast((if (name == "user_message") "我 · " else "助手 · ") + text.take(4000))
                    if (messages.size > 30) messages.removeFirst()
                }
            }
            throw IOException("历史记录连接提前结束")
        }
    }

    suspend fun chat(base: String, request: JSONObject, event: suspend (JSONObject) -> Unit) =
        events(base, "/api/chat/pi", request, false, event)

    private suspend fun events(base: String, path: String, request: JSONObject, named: Boolean,
        event: suspend (JSONObject) -> Unit) =
        execute(streams.newCall(request(base, path, "POST", singleSend(request.toString().toRequestBody(JSON)))
            .header("Accept", "text/event-stream").build())) { response ->
            checkResponse(base, response)
            val body = response.body ?: throw IOException("课堂讨论服务未返回事件流")
            val type = body.contentType()
            if (type?.type != "text" || type.subtype != "event-stream") {
                throw IOException("课堂讨论服务未返回事件流")
            }
            val source = body.source()
            val frame = StringBuilder()
            var name = ""
            var first = true
            while (!source.exhausted()) {
                currentCoroutineContext().ensureActive()
                val raw = source.readUtf8LineStrict(MAX_EVENT.toLong())
                val line = if (first) raw.removePrefix("\uFEFF") else raw
                first = false
                if (named && line.startsWith("event:")) {
                    name = line.substringAfter(':').trim()
                } else if (line.isEmpty() && frame.isNotEmpty()) {
                    val data = JSONObject(frame.toString())
                    if (named) data.put("type", name)
                    name = ""
                    frame.clear()
                    event(data)
                    if (data.str("type") == "done") return@execute
                } else if (line == "data" || line.startsWith("data:")) {
                    val payload = line.substringAfter(':', "").removePrefix(" ")
                    if (frame.length + payload.length >= MAX_EVENT) throw IOException("课堂讨论事件超过读取上限")
                    frame.append(payload).append('\n')
                }
            }
            throw IOException("课堂讨论连接提前结束")
        }

    suspend fun media(base: String, url: URL, limit: Int = 24 * 1024 * 1024): ByteArray {
        val origin = base.toHttpUrl()
        val target = url.toString().toHttpUrl()
        require(target.scheme == origin.scheme && target.host == origin.host && target.port == origin.port &&
            url.userInfo == null && isMediaPath(target.encodedPath) &&
            target.pathSegments.none { it == "." || it == ".." || '/' in it || '\\' in it }) {
            "媒体地址不属于当前服务的资源目录"
        }
        val path = target.encodedPath + (target.encodedQuery?.let { "?$it" } ?: "")
        return execute(http.newCall(request(base, path, "GET").header("Accept", "*/*").build())) { response ->
            checkResponse(base, response)
            val body = response.body ?: throw IOException("媒体响应为空")
            readBounded(body.byteStream(), limit)
        }
    }

    private fun cookieValue(base: String, name: String): String? {
        val prefix = key(base, "", "cookie:$name")
        return cookies.getString(prefix, null)?.takeIf {
            cookies.getLong("$prefix:expires", 0L) > System.currentTimeMillis()
        }
    }

    private fun cookieHeader(base: String): String = listOf("anonymous_id", "openmaic_access").mapNotNull { name ->
        cookieValue(base, name)?.let { "$name=$it" }
    }.joinToString("; ")

    private fun rememberCookies(base: String, response: Response) {
        val headers = response.headers("Set-Cookie")
        if (headers.isEmpty()) return
        cookies.edit {
            for (value in headers) {
                val cookie = runCatching { HttpCookie.parse(value).firstOrNull() }.getOrNull() ?: continue
                if (cookie.name !in listOf("anonymous_id", "openmaic_access")) continue
                if (cookie.domain != null || cookie.path != "/") continue
                if (cookie.secure && !base.startsWith("https:")) continue
                val marker = key(base, "", "cookie:${cookie.name}")
                if (cookie.maxAge == 0L || cookie.value.isBlank()) {
                    remove(marker)
                    remove("$marker:expires")
                } else {
                    val age = if (cookie.maxAge < 0) 86_400L else cookie.maxAge.coerceAtMost(400 * 86_400L)
                    putString(marker, cookie.value)
                    putLong("$marker:expires", System.currentTimeMillis() + age * 1000)
                }
            }
        }
    }

    private fun request(base: String, path: String, method: String, body: RequestBody? = null): Request.Builder {
        require(base.isNotBlank()) { "请先配置 OpenMAIC 服务" }
        require(path.startsWith('/') && !path.startsWith("//"))
        requireAllowedTransport(URI(base))
        bindLegacyCache(base)
        return Request.Builder().url("$base$path").method(method, body).header("Accept", "application/json").apply {
            // Local development servers may close idle sockets before a one-shot write starts.
            if (base.startsWith("http://")) header("Connection", "close")
            cookieHeader(base).takeIf(String::isNotBlank)?.let { header("Cookie", it) }
        }
    }

    private fun checkResponse(base: String, response: Response) {
        val status = response.code
        rememberCookies(base, response)
        if (status in 200..299) return
        val message = runCatching {
            response.body?.let {
                val data = JSONObject(readBounded(it.byteStream(), 32_768).toString(Charsets.UTF_8))
                data.optJSONObject("error")?.str("message") ?: data.str("error")
            }
        }.getOrNull()
        throw ApiException(status, message?.takeIf(String::isNotBlank) ?: "服务请求失败（HTTP $status）")
    }

    private suspend fun json(base: String, path: String, method: String = "GET", body: JSONObject? = null) =
        exchange(base, request(base, path, method, when (method) {
            "GET" -> null
            else -> singleSend(body?.toString()?.toRequestBody(JSON) ?: ByteArray(0).toRequestBody())
        }).build())

    private fun singleSend(body: RequestBody) = object : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
        override fun isOneShot() = true
    }

    private suspend fun exchange(base: String, request: Request): JSONObject =
        execute(http.newCall(request)) { response ->
            checkResponse(base, response)
            val text = response.body?.let { readBounded(it.byteStream(), 32 * 1024 * 1024) }
                ?.toString(Charsets.UTF_8)?.trim().orEmpty()
            try {
                when { text.isBlank() -> JSONObject(); text.startsWith("[") -> obj("items" to JSONArray(text)); else -> JSONObject(text) }
            } catch (_: org.json.JSONException) {
                throw ApiException(response.code, "服务未返回有效的 OpenMAIC 数据")
            }
        }

    private suspend fun <T> execute(call: Call, read: suspend (Response) -> T): T = coroutineScope {
        // Blocking socket reads must be closed when the caller stops a request.
        val finished = CompletableDeferred<Unit>()
        launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                finished.await()
            } catch (e: CancellationException) {
                call.cancel()
                throw e
            }
        }
        try {
            withContext(Dispatchers.IO) { call.execute().use { read(it) } }
        } finally {
            finished.complete(Unit)
        }
    }

    private fun offlineAllowed(base: String) = !prefs.getBoolean(key(base, "", "offline-denied"), false)

    fun markAccessDenied(base: String) = prefs.edit { putBoolean(key(base, "", "offline-denied"), true) }

    private fun bindLegacyCache(base: String): String = synchronized(cacheLock) {
        val binding = key(base, "", "legacy-cache-owner")
        prefs.getString(binding, null) ?: digest(cookies.getString(key(base, "", "cookie:anonymous_id"), "").orEmpty())
            .also { owner -> prefs.edit { putString(binding, owner) } }
    }

    // Keep old preferences only for the previously bound visitor. Never guess an unknown owner.
    fun learningScope(base: String): String {
        if (base.isBlank()) return base
        val visitor = cookieValue(base, "anonymous_id")
        val owner = digest(visitor.orEmpty())
        val legacy = prefs.getString(key(base, "", "legacy-cache-owner"), null)
        return if (visitor != null && legacy == owner) base else "$base\nvisitor:$owner"
    }

    private fun folder(base: String): File {
        val root = File(app.filesDir, "courses/${digest(base)}")
        val owner = digest(cookieValue(base, "anonymous_id").orEmpty())
        return if (bindLegacyCache(base) == owner) root else File(root, "owner-$owner")
    }
    private fun cache(base: String, id: String) = AtomicFile(File(folder(base), "${digest(id)}.json"))
    private fun readCache(file: AtomicFile, base: String): Course? =
        runCatching { Course(JSONObject(file.readFully().toString(Charsets.UTF_8)), base, learningScope = learningScope(base)) }.getOrNull()

    private fun writeCache(file: AtomicFile, document: JSONObject) {
        file.baseFile.parentFile?.mkdirs()
        val output = file.startWrite()
        try {
            output.write(document.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (e: IOException) {
            file.failWrite(output)
            throw e
        }
    }

    private fun key(base: String, id: String, field: String) = "$field:${digest("$base\n$id")}"
    private fun allQuizKeys(base: String, id: String): List<String> {
        val suffix = ":" + digest("${learningScope(base)}\n$id")
        return prefs.all.keys.filter { it.startsWith("quiz:") && it.endsWith(suffix) }
    }
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun segment(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    companion object {
        private const val MAX_EVENT = 1024 * 1024
        private val JSON = "application/json; charset=utf-8".toMediaTypeOrNull()
        private val BINARY = "application/octet-stream".toMediaTypeOrNull()
        fun effectivePort(url: URL) = if (url.port >= 0) url.port else url.defaultPort
        fun isMediaPath(path: String) = listOf("/api/classroom-media/", "/api/persistence/assets/", "/guide-course/")
            .any(path::startsWith)
        fun canUseCache(error: IOException) = error !is ApiException || error.status in 500..599

        fun readBounded(input: InputStream, limit: Int): ByteArray {
            val buffer = ByteArray(8192)
            val result = java.io.ByteArrayOutputStream()
            while (true) {
                val count = input.read(buffer)
                if (count < 0) return result.toByteArray()
                if (result.size() + count > limit) throw IOException("服务数据超过设备读取上限")
                result.write(buffer, 0, count)
            }
        }

        fun id() = UUID.randomUUID().toString()
    }
}
