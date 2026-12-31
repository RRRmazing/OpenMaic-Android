package org.openmaic.mobile

import android.app.Application
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.net.URL
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

private const val MB = 1024 * 1024
private const val MANIFEST = "manifest.json"

internal fun ZipOutputStream.entry(name: String, bytes: ByteArray) {
    putNextEntry(ZipEntry(name))
    write(bytes)
    closeEntry()
}

private fun ZipFile.bytes(path: String, limit: Int): ByteArray {
    val entry = requireNotNull(getEntry(path)) { "课堂包缺少文件 · $path" }
    return getInputStream(entry).use { CourseRepository.readBounded(it, limit) }
}

internal fun archiveMedia(file: File, path: String) = ZipFile(file).use { it.bytes(path, 16 * MB) }

private fun JSONObject.fields(vararg names: String) = JSONObject().also { copy ->
    for (key in names) if (!isNull(key)) copy.put(key, get(key))
}

internal data class LocalCourse(val file: File) {
    // Imported files are named <uuid>-<title>.zip. Two copies can share the same title.
    val id = file.name.take(36)
    val title = file.nameWithoutExtension.drop(37)
    val label = "$title · ${id.take(8)}"
}

internal class CourseArchive(private val app: Application, private val repo: CourseRepository) {
    private val directory = File(app.filesDir, "imported")
    fun list() = directory.listFiles().orEmpty().filter { it.extension == "zip" }
        .sortedByDescending { it.lastModified() }.map(::LocalCourse)

    suspend fun download(course: Course) = store { file ->
        file.outputStream().use { write(course, it) }
    }

    suspend fun importFile(uri: Uri) = store { temp ->
        requireNotNull(app.contentResolver.openInputStream(uri)).use { source ->
            temp.outputStream().use { out ->
                val buffer = ByteArray(65536)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = source.read(buffer)
                    if (n < 0) break
                    total += n
                    require(total <= 128 * MB) { "课堂包超过 128 MB" }
                    out.write(buffer, 0, n)
                }
            }
        }
    }

    private suspend fun store(fill: suspend (File) -> Unit): Course {
        directory.mkdirs()
        val temp = File.createTempFile("read-", ".part", directory)
        try {
            fill(temp)
            currentCoroutineContext().ensureActive()
            val id = CourseRepository.id()
            val course = read(temp, id)
            val target = File(directory, "$id-${safeTitle(course.title)}.zip")
            check(temp.renameTo(target)) { "无法保存本机课堂包" }
            return course.copy(archive = target)
        } finally {
            temp.delete()
        }
    }

    // Never extract archive paths into the filesystem. Open media by exact ZIP key.
    fun read(file: File, id: String): Course = ZipFile(file).use { zip ->
        require(zip.size() in 1..2048) { "课堂包文件数量异常" }
        val names = hashSetOf<String>()
        var total = 0L
        for (item in zip.entries()) {
            val name = item.name
            require(!name.startsWith('/') && '\\' !in name && ':' !in name &&
                name.split('/').none { it == ".." || it == "." } && names.add(name)) { "课堂包路径无效或重复" }
            require(item.size in 0L..(16L * MB)) { "单个课堂文件超过 16 MB" }
            total += item.size
            require(total <= 128 * MB) { "课堂包解压后超过 128 MB" }
        }
        val m = JSONObject(zip.bytes(MANIFEST, 16 * MB).toString(Charsets.UTF_8))
        require(m.optInt("formatVersion") == 1) { "仅支持课堂 ZIP v1" }
        require(m.optJSONArray("requiredCapabilities").strings().isEmpty()) { "课堂包需要当前版本不支持的扩展能力" }
        val stage = m.getJSONObject("stage")
        require(stage.str("name").isNotBlank()) { "课程名称为空" }
        stage.put("id", id).put("languageDirective", stage.str("language"))
        val agents = m.items("agents").mapIndexed { index, agent -> agent.put("id", "$id-agent-$index") }
        stage.put("generatedAgentConfigs", JSONArray(agents))
        val mediaIndex = m.optJSONObject("mediaIndex") ?: JSONObject()
        val imageRefs = mutableMapOf<String, String>()
        val clips = mutableMapOf<String, String>()
        val clipRefs = mutableMapOf<String, String>()
        for (path in mediaIndex.keys()) {
            val entry = mediaIndex.optJSONObject(path) ?: continue
            if (entry.optBoolean("missing")) continue
            val mime = entry.str("mimeType")
            if (mime in clipFormats && entry.str("type") in listOf("generated", "audio")) {
                require(path in names && path != MANIFEST) { "课堂包缺少音视频文件" }
                clips[path] = mime
                clipRefs[path] = path
                entry.str("sourceRef").takeIf { it.isNotEmpty() }?.let { clipRefs[it] = path }
                continue
            }
            if (entry.str("type") !in listOf("image", "generated")) continue
            if (path in names) {
                imageRefs[path] = path
                entry.str("sourceRef").takeIf { it.isNotEmpty() }?.let { imageRefs[it] = path }
            }
        }
        var imageBudget = 12 * MB
        fun restoreImage(element: JSONObject) {
            val path = imageRefs[element.str("src", element.str("mediaRef"))] ?: return
            val bytes = zip.bytes(path, minOf(imageBudget, 6 * MB))
            imageBudget -= bytes.size
            embedImage(element, bytes)
        }
        val scenes = m.items("scenes")
        require(scenes.size in 1..300 && scenes.size == m.getJSONArray("scenes").length()) { "课堂包需要 1–300 个有效场景" }
        for ((index, scene) in scenes.withIndex()) {
            require(scene.str("type") in listOf("slide", "interactive", "quiz", "pbl")) { "场景类型不支持" }
            val content = scene.getJSONObject("content")
            require(content.str("type") == scene.str("type")) { "场景内容类型不匹配" }
            content.optJSONObject("canvas")?.let { canvas ->
                canvas.optJSONObject("background")?.optJSONObject("image")?.let(::restoreImage)
                canvas.items("elements").filter { it.str("type") == "image" }.forEach(::restoreImage)
                for (clip in canvas.clips()) {
                    val ref = clip.str("src", clip.str("mediaRef"))
                    val path = clipRefs[ref] ?: continue
                    require(clips.getValue(path).startsWith(clip.str("type") + "/")) { "课件媒体类型不匹配" }
                    clip.put("src", path).remove("mediaRef")
                }
            }
            scene.put("stageId", id).put("id", "$id-$index")
            for (action in scene.items("actions")) {
                if (action.str("type") == "speech") {
                    action.remove("audioId")
                    action.remove("audioUrl")
                    val ref = action.str("audioRef")
                    if (ref.isNotEmpty()) {
                        require(ref in names && ref != MANIFEST) { "课堂包缺少讲解音频" }
                        action.put("audioUrl", ref)
                    }
                }
                agents.getOrNull(action.optInt("agentIndex", -1))?.let { action.put("agentId", it.str("id")) }
            }
            scene.optJSONObject("multiAgent")?.let { group ->
                val indices = group.optJSONArray("agentIndices") ?: JSONArray()
                group.put("agentIds", JSONArray((0 until indices.length()).mapNotNull {
                    agents.getOrNull(indices.optInt(it, -1))?.str("id")
                }))
            }
        }
        Course(obj("stage" to stage, "scenes" to JSONArray(scenes)), "", guide = true, archive = file, clipTypes = clips)
    }

    suspend fun media(course: Course, ref: String): ByteArray {
        course.archive?.let { return archiveMedia(it, ref) }
        if (course.guide) {
            require(ref.startsWith("/guide-course/") && ".." !in ref)
            return app.assets.open(ref.drop(1)).use { CourseRepository.readBounded(it, 16 * MB) }
        }
        val path = if (ref.startsWith('/') || ref.contains("://")) ref
            else "/api/persistence/assets/${Uri.encode(ref)}/content"
        return repo.media(course.server, URL(URL(course.server + "/"), path), 16 * MB)
    }

    private fun embedImage(image: JSONObject, data: ByteArray) {
        val mime = when {
            data.take(4) == listOf<Byte>(-119, 80, 78, 71) -> "png"
            data.take(2) == listOf<Byte>(-1, -40) -> "jpeg"
            data.take(3) == listOf<Byte>(71, 73, 70) -> "gif"
            data.size >= 12 && String(data, 8, 4, Charsets.US_ASCII) == "WEBP" -> "webp"
            else -> error("不支持的图片格式，请检查课件资源")
        }
        image.put("src", "data:image/$mime;base64," + Base64.encodeToString(data, Base64.NO_WRAP))
        image.remove("mediaRef")
    }

    suspend fun inlineImages(course: Course, canvas: JSONObject) {
        var budget = 12 * MB
        suspend fun inline(image: JSONObject) {
            val ref = image.str("src", image.str("mediaRef"))
            if (ref.isEmpty() || ref.startsWith("data:")) return
            val data = media(course, ref)
            budget -= data.size
            require(data.size <= 6 * MB && budget >= 0) { "图片超过大小限制，单张最多 6 MB，每页最多 12 MB" }
            embedImage(image, data)
        }
        canvas.optJSONObject("background")?.optJSONObject("image")?.let { inline(it) }
        for (element in canvas.items("elements")) if (element.str("type") == "image") inline(element)
    }

    suspend fun write(course: Course, out: OutputStream) {
        val agents = course.agents.map { it.fields("name", "role", "persona", "avatar", "color", "priority",
            "voiceConfig", "voiceDesign") }
        val indices = course.agents.mapIndexed { i, agent -> agent.str("id") to i }.toMap()
        val stage = course.stage.fields("name", "description", "style", "createdAt", "updatedAt")
            .put("language", course.stage.str("languageDirective"))
        val entries = JSONObject()
        val scenes = JSONArray()
        val audio = mutableMapOf<String, String>()
        val clipPaths = mutableMapOf<Pair<String, String>, String>()
        var size = 0
        var sceneBytes = 0L
        ZipOutputStream(out).use { zip ->
            for (source in course.scenes) {
                currentCoroutineContext().ensureActive()
                val scene = JSONObject(source.fields("type", "title", "order", "content", "actions",
                    "whiteboards", "multiAgent").toString())
                val content = scene.getJSONObject("content")
                require(content.isNull("projectV3")) { "V3 项目需由网页端打包，请改选讲稿或静态课件" }
                content.optJSONObject("canvas")?.let { canvas ->
                    inlineImages(course, canvas)
                    for (clip in canvas.clips()) {
                        val kind = clip.str("type")
                        val ref = clip.str("src", clip.str("mediaRef"))
                        if (ref.isBlank() || ref.startsWith("data:")) continue
                        val path = clipPaths[kind to ref] ?: run {
                            val bytes = media(course, ref)
                            val mime = clipMime(kind, bytes)
                            size += bytes.size
                            require(size <= 100 * MB) { "音视频总大小超过 100 MB" }
                            val ext = clipFormats.getValue(mime)
                            val name = "media/slide-${clipPaths.size}.$ext"
                            zip.entry(name, bytes)
                            entries.put(name, obj("type" to if (kind == "audio") "audio" else "generated",
                                "mimeType" to mime, "format" to ext, "size" to bytes.size))
                            clipPaths[kind to ref] = name
                            name
                        }
                        clip.put("src", path).remove("mediaRef")
                    }
                }
                scene.optJSONObject("multiAgent")?.let { group ->
                    group.put("agentIndices", JSONArray(group.optJSONArray("agentIds").strings().mapNotNull(indices::get)))
                    group.remove("agentIds")
                }
                for (action in scene.items("actions")) {
                    if (action.str("type") == "discussion") indices[action.str("agentId")]?.let {
                        action.remove("agentId")
                        action.put("agentIndex", it)
                    }
                    if (action.str("type") != "speech") continue
                    val sourceRef = action.str("audioUrl", action.str("audioId"))
                    listOf("audioId", "audioUrl", "audioRef").forEach(action::remove)
                    if (sourceRef.isBlank() || action.optBoolean("audioInvalidated")) continue
                    val path = audio[sourceRef] ?: run {
                        val bytes = media(course, sourceRef)
                        size += bytes.size
                        require(size <= 100 * MB) { "音视频总大小超过 100 MB" }
                        val ext = sourceRef.substringBefore('?').substringAfterLast('.').lowercase()
                            .takeIf { it in listOf("mp3", "wav", "m4a", "ogg", "aac") } ?: "mp3"
                        val name = "audio/speech-${audio.size}.$ext"
                        zip.entry(name, bytes)
                        entries.put(name, obj("type" to "audio", "format" to ext, "size" to bytes.size))
                        audio[sourceRef] = name
                        name
                    }
                    action.put("audioRef", path)
                }
                sceneBytes += scene.toString().toByteArray().size
                require(sceneBytes <= 16 * MB) { "课堂清单超过 16 MB" }
                scenes.put(scene)
            }
            val manifest = obj("formatVersion" to 1, "appVersion" to "0.1.0", "exportedAt" to Instant.now().toString(),
                "stage" to stage, "agents" to JSONArray(agents), "scenes" to scenes, "mediaIndex" to entries)
            val bytes = manifest.toString().toByteArray()
            require(bytes.size <= 16 * MB) { "课堂清单超过 16 MB" }
            zip.entry(MANIFEST, bytes)
        }
    }
}
