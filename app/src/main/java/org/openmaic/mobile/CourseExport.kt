package org.openmaic.mobile

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import android.webkit.WebResourceRequest
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.io.OutputStream

internal enum class ExportKind(val label: Int, val suffix: String, val mime: String, val detail: Int) {
    SCRIPT(R.string.ui_export_script_name, "txt", "text/plain", R.string.ui_export_script_detail),
    HTML(R.string.ui_export_html_name, "html", "text/html", R.string.ui_export_html_detail),
    DECK(R.string.ui_export_deck_name, "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        R.string.ui_export_deck_detail),
    ARCHIVE(R.string.ui_export_archive_name, "maic.zip", "application/zip", R.string.ui_export_archive_detail),
    VIDEO(R.string.ui_export_video_name, "mp4", "video/mp4", R.string.ui_export_video_detail)
}

internal fun safeTitle(title: String) = title.replace(Regex("""[\p{Cntrl}\\/:*?"<>|]"""), "_")
    .trim(' ', '.').take(55).trimEnd { it.isHighSurrogate() }.ifBlank { "OpenMAIC" }

private fun speeches(scene: JSONObject) = scene.items("actions").filter { it.str("type") == "speech" }
internal fun narrationText(scene: JSONObject) = speeches(scene).joinToString("\n") { it.str("text") }.trim()

private fun summary(scene: JSONObject): String {
    val body = scene.optJSONObject("content") ?: return ""
    return when (scene.str("type")) {
        "quiz" -> body.items("questions").mapIndexed { i, q ->
            "${i + 1}. " + plainText(q.str("question", q.str("title"))) +
                q.items("options").joinToString("") { "\n    " + it.str("value") + "  " + plainText(it.str("label")) }
        }.joinToString("\n\n")
        "pbl" -> (body.optJSONObject("projectV2") ?: body).let { p ->
            p.str("description", "请在原课堂进入项目工作区") +
                p.items("milestones").joinToString("") { "\n• " + it.str("title") }
        }
        "interactive" -> body.str("description", "互动场景，请在原课堂或导入的课堂包中操作。")
        else -> body.optJSONObject("canvas")?.items("elements").orEmpty()
            .filter { it.str("type") == "text" }.joinToString("\n") { plainText(it.str("content")) }
    }
}

private fun script(course: Course) = buildString {
    appendLine(course.title)
    if (course.description.isNotBlank()) appendLine(course.description)
    course.scenes.forEachIndexed { index, scene ->
        appendLine("\n${index + 1}. ${scene.str("title")} · ${kindLabel(scene.str("type"))}")
        val text = narrationText(scene)
        if (text.isNotBlank()) appendLine(text)
        if (text.isBlank() || scene.str("type") != "slide") appendLine(summary(scene))
        scene.items("actions").filter { it.str("type") == "discussion" }.forEach { appendLine("讨论 · " + it.str("topic")) }
    }
}

private suspend fun CourseArchive.page(course: Course, scene: JSONObject, includeClips: Boolean = false): String {
    val canvas = scene.optJSONObject("content")?.optJSONObject("canvas")
    if (canvas != null && scene.str("type") == "slide") {
        val copy = JSONObject(canvas.toString())
        inlineImages(course, copy)
        if (includeClips) inlineClips(course, copy)
        return SlideMarkup(course).page(copy, null)
    }
    val title = escaped(scene.str("title"))
    return """<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width">
        <style>body{margin:0;padding:5vw;background:#f5f3ff;color:#201945;font:2.2vw/1.45 sans-serif}
        b{font-size:1.7vw;color:#6947bd}h1{font-size:3.6vw;margin:1vw 0 2vw}
        div{white-space:pre-wrap;font-size:1.9vw;line-height:1.35}</style>
        <b>${kindLabel(scene.str("type"))}</b><h1>$title</h1><div>${escaped(summary(scene))}</div>"""
}

private suspend fun CourseArchive.html(course: Course, out: OutputStream) {
    val writer = out.bufferedWriter()
    writer.write("""<!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>${escaped(course.title)}</title>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; frame-src data:; img-src data:; media-src data:; base-uri 'none'; form-action 'none'">
        <style>body{max-width:980px;margin:auto;padding:4vw;font:17px/1.8 system-ui;color:#201945;background:#f5f4fb}
        section{margin:2em 0;background:white;padding:3%;border-radius:18px}h2{font-size:1.25em}
        iframe{width:100%;aspect-ratio:16/9;border:0}audio{width:100%;height:38px}p{white-space:pre-wrap}
        a{color:#5534ad;margin-right:1em}</style><h1>${escaped(course.title)}</h1>""")
    course.scenes.forEachIndexed { i, scene ->
        writer.write("<a href='#s$i'>${i + 1} · ${escaped(scene.str("title"))}</a> ")
    }
    course.scenes.forEachIndexed { i, scene ->
        currentCoroutineContext().ensureActive()
        val title = escaped(scene.str("title"))
        writer.write("<section id='s$i'><h2>${i + 1} · $title</h2>")
        if (scene.str("type") == "slide") {
            val encoded = Base64.encodeToString(page(course, scene, includeClips = true).toByteArray(), Base64.NO_WRAP)
            writer.write("<iframe title=\"$title\" sandbox src=\"data:text/html;base64,$encoded\"></iframe>")
        } else writer.write("<p>${escaped(summary(scene))}</p>")
        for (a in speeches(scene)) {
            writer.write("<p>${escaped(a.str("text"))}</p>")
            val ref = a.str("audioUrl", a.str("audioId"))
            if (ref.isNotBlank() && !a.optBoolean("audioInvalidated")) {
                val data = Base64.encodeToString(media(course, ref), Base64.NO_WRAP)
                writer.write("<audio controls preload='metadata' src='data:audio/mpeg;base64,$data'></audio>")
            }
        }
        writer.write("</section>")
    }
    writer.write("</html>")
    writer.flush()
}

// Render only the slide markup or an escaped summary. Never execute a widget during export.
private suspend fun snapshot(app: Application, page: String) = withContext(Dispatchers.Main) {
    val view = WebView(app)
    try {
        val loaded = CompletableDeferred<Unit>()
        view.settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            useWideViewPort = true
            javaScriptEnabled = false
        }
        val address = "https://openmaic-content.invalid/__export/" + CourseRepository.id()
        val bytes = page.toByteArray()
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                when {
                    request.isForMainFrame && request.url.toString() == address ->
                        WebResourceResponse("text/html", "UTF-8", bytes.inputStream())
                    !request.isForMainFrame && request.url.scheme == "data" -> null
                    else -> WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), null)
                }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) loaded.completeExceptionally(IllegalStateException("无法加载课件画面"))
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (url == address) loaded.complete(Unit)
            }
        }
        view.layout(0, 0, 1280, 720)
        view.loadUrl(address)
        withTimeout(15000) { loaded.await() }
        delay(220)
        val bitmap = createBitmap(1280, 720)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        view.draw(canvas)
        bitmap
    } finally {
        view.destroy()
    }
}

internal suspend fun CourseArchive.export(app: Application, course: Course, kind: ExportKind, uri: Uri) {
    require(course.scenes.isNotEmpty()) { "没有可导出的场景" }
    val file = File.createTempFile("export-", ".${kind.suffix}", app.cacheDir)
    try {
        val render: suspend (JSONObject) -> Bitmap = { snapshot(app, page(course, it)) }
        when (kind) {
            ExportKind.SCRIPT -> file.writeText(script(course))
            ExportKind.ARCHIVE -> {
                file.outputStream().buffered().use { write(course, it) }
                read(file, CourseRepository.id())
            }
            ExportKind.HTML -> file.outputStream().use { html(course, it) }
            ExportKind.DECK -> presentation(file, course, render)
            ExportKind.VIDEO -> video(file, course, render)
        }
        currentCoroutineContext().ensureActive()
        requireNotNull(app.contentResolver.openOutputStream(uri, "wt")) { "无法写入目标文件" }.use { dest ->
            file.inputStream().use { it.copyTo(dest) }
        }
    } finally {
        file.delete()
    }
}
