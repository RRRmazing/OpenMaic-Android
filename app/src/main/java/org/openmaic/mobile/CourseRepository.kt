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
            val scoped = key(previousEndpoint, guide.id, "chat")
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
                        cached = cache(base, id).baseFile.exists())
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
            Course(json(base, "/api/stages/${segment(id)}"), base)
        } catch (e: IOException) {
            if (e is ApiException && e.status == 401) markAccessDenied(base)
            if (e is ApiException && e.status in listOf(403, 404)) {
                withContext(Dispatchers.IO) { synchronized(cacheLock) { cache(base, id).delete() } }
            }
            if (!canUseCache(e) || !offlineAllowed(base)) throw e
            val local = withContext(Dispatchers.IO) { synchronized(cacheLock) { readCache(cache(base, id), base) } }
            return local ?: throw e
        }
        withContext(Dispatchers.IO) {
            synchronized(cacheLock) {
                // A cache write failure should not turn a successful fetch into an old lesson.
                runCatching { writeCache(cache(base, id), result.document) }
            }
        }
        return result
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
        withContext(Dispatchers.IO) { synchronized(cacheLock) { cache(base, id).delete() } }
        prefs.edit {
            listOf("page", "notes", "draft", "chat").forEach { remove(key(base, id, it)) }
            allQuizKeys(base, id).forEach { remove(it) }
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
        val body = obj("commandId" to "android-confirm-$revision", "outlineRevision" to revision)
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

    fun lastRun(base: String) = prefs.getString(key(base, "", "run"), "").orEmpty()
    fun saveRun(base: String, id: String) = prefs.edit { putString(key(base, "", "run"), id) }
    fun page(course: Course) = prefs.getInt(key(course.server, course.id, "page"), 0)
    fun savePage(course: Course, page: Int) = prefs.edit { putInt(key(course.server, course.id, "page"), page) }
    fun notes(course: Course) = prefs.getString(key(course.server, course.id, "notes"), "").orEmpty()
    fun saveNotes(course: Course, notes: String) = prefs.edit { putString(key(course.server, course.id, "notes"), notes) }
    fun draft(course: Course) = prefs.getString(key(course.server, course.id, "draft"), "").orEmpty()
    fun saveDraft(course: Course, value: String) = prefs.edit { putString(key(course.server, course.id, "draft"), value) }
    fun quiz(course: Course, sceneId: String): JSONObject =
        runCatching { JSONObject(prefs.getString(key(course.server, course.id, "quiz:$sceneId"), "{}").orEmpty()) }
            .getOrDefault(JSONObject())
    fun saveQuiz(course: Course, sceneId: String, state: JSONObject) = prefs.edit {
        putString(key(course.server, course.id, "quiz:$sceneId"), state.toString())
    }

    fun chatHistory(course: Course, endpoint: String): List<ChatLine> {
        val raw = prefs.getString(key(endpoint, course.id, "chat"), "[]").orEmpty()
        return runCatching {
            JSONArray(raw).objects().map { ChatLine(it.getString("id"), it.str("role"), it.str("name"), it.str("text")) }
        }.getOrDefault(emptyList())
    }

    fun saveChatHistory(course: Course, history: List<ChatLine>, endpoint: String) {
        val messages = history.takeLast(60).map {
            obj("id" to it.id, "role" to it.role, "name" to it.name, "text" to it.text)
        }
        prefs.edit { putString(key(endpoint, course.id, "chat"), JSONArray(messages).toString()) }
    }

    suspend fun replyBoard(base: String, event: JSONObject, shown: Boolean) {
        json(base, "/api/chat/pi/whiteboard-visibility", "POST", obj(
            "queryId" to event.str("queryId"), "stageId" to event.str("stageId"),
            "visibility" to if (shown) "open" else "closed",
        ))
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

    suspend fun chat(base: String, request: JSONObject, event: suspend (JSONObject) -> Unit) =
        execute(streams.newCall(request(base, "/api/chat/pi", "POST", singleSend(request.toString().toRequestBody(JSON)))
            .header("Accept", "text/event-stream").build())) { response ->
            checkResponse(base, response)
            val body = response.body ?: throw IOException("课堂讨论服务未返回事件流")
            val type = body.contentType()
            if (type?.type != "text" || type.subtype != "event-stream") {
                throw IOException("课堂讨论服务未返回事件流")
            }
            val source = body.source()
            val frame = StringBuilder()
            var first = true
            while (!source.exhausted()) {
                currentCoroutineContext().ensureActive()
                val raw = source.readUtf8LineStrict(MAX_EVENT.toLong())
                val line = if (first) raw.removePrefix("\uFEFF") else raw
                first = false
                if (line.isEmpty() && frame.isNotEmpty()) {
                    val data = JSONObject(frame.toString())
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
            response.body?.let { JSONObject(readBounded(it.byteStream(), 32_768).toString(Charsets.UTF_8)).str("error") }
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

    private fun folder(base: String): File {
        val root = File(app.filesDir, "courses/${digest(base)}")
        val owner = digest(cookieValue(base, "anonymous_id").orEmpty())
        return if (bindLegacyCache(base) == owner) root else File(root, "owner-$owner")
    }
    private fun cache(base: String, id: String) = AtomicFile(File(folder(base), "${digest(id)}.json"))
    private fun readCache(file: AtomicFile, base: String): Course? =
        runCatching { Course(JSONObject(file.readFully().toString(Charsets.UTF_8)), base) }.getOrNull()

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
        val suffix = ":" + digest("$base\n$id")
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
