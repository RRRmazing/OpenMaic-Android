package org.openmaic.mobile

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.text.Html
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URL
import java.util.Locale

private const val CONTENT_ORIGIN = "https://openmaic-content.invalid"
private const val CSP = "default-src 'none'; script-src 'none'; style-src 'unsafe-inline'; img-src data: https://openmaic-content.invalid; media-src https://openmaic-content.invalid data: blob:; base-uri 'none'; form-action 'none'"
private const val WIDGET_CSP = "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data: blob:; media-src data: blob:; font-src data:; connect-src 'none'; base-uri 'none'; form-action 'none'"
private const val WIDGET_FRAME_CSP = "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; frame-src about:; base-uri 'none'; form-action 'none'"

internal fun plainText(value: String): String =
    if ('<' in value || '&' in value) Html.fromHtml(value, Html.FROM_HTML_MODE_COMPACT).toString().trim() else value

internal fun escaped(text: String) = text.replace("&", "&amp;").replace("<", "&lt;")
    .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

@Composable
internal fun SceneContent(scene: JSONObject, course: Course, repo: CourseRepository, effect: JSONObject?,
    onNotice: (String) -> Unit) {
    val body = scene.optJSONObject("content") ?: return
    val canvas = body.optJSONObject("canvas")
    val isWidget = scene.str("type") == "interactive"
    val palette = MaterialTheme.colorScheme
    val ratio = if (isWidget) .71f else (canvas?.optDouble("viewportRatio", .5625) ?: .5625)
        .let { if (it > 1) 1 / it else it }.toFloat().takeIf(Float::isFinite)?.coerceIn(.25f, 1.25f) ?: .5625f
    Surface(Modifier.fillMaxWidth(), shape = CardShape, border = BorderStroke(1.dp, palette.outlineVariant), color = palette.surface) {
        if (isWidget) {
            val html = body.str("html")
            if (html.isNotBlank()) {
                Column {
                    val page = remember(html) { widgetPage(html) }
                    SceneWeb(page, course, repo, Modifier.fillMaxWidth().aspectRatio(1f / ratio).heightIn(min = 180.dp),
                        interactive = true, label = scene.str("title"), widgetEffect = effect, contentId = scene.str("id"))
                    if (effect?.str("type") in widgetTypes) {
                        effect?.str("content")?.takeIf(String::isNotBlank)?.let {
                            Text(plainText(it), Modifier.padding(9.dp), style = MaterialTheme.typography.bodySmall, color = palette.primary)
                        }
                    }
                }
            } else {
                val context = LocalContext.current
                val address = remember(body, course.server) {
                    val source = body.str("url")
                    if (source.isBlank()) null else runCatching {
                        val url = if (course.server.isBlank()) URL(source) else URL(URL(course.server + "/"), source)
                        url.takeIf { it.protocol in listOf("https", "http") && it.userInfo == null }?.toString()
                    }.getOrNull()
                }
                Column(Modifier.padding(16.dp)) {
                    Text(if (address == null) "互动内容暂不可用" else "此场景使用独立互动页面")
                    if (address != null) OutlinedButton({
                        try { context.startActivity(Intent(Intent.ACTION_VIEW, address.toUri())) }
                        catch (_: android.content.ActivityNotFoundException) { onNotice("设备上没有可打开此页面的应用") }
                    }) { Text(uiText(R.string.ui_open_activity)) }
                }
            }
        } else if (canvas != null) {
            val page = remember(canvas, course.server, course.guide, effect) { SlideMarkup(course).page(canvas, effect) }
            SceneWeb(page, course, repo, Modifier.fillMaxWidth().aspectRatio(1f / ratio), label = scene.str("title"),
                contentId = scene.str("id"))
        } else {
            val html = body.str("html")
            if (html.isNotBlank()) {
                val page = remember(html) { document(html) }
                SceneWeb(page, course, repo, Modifier.fillMaxWidth().aspectRatio(1f / ratio), label = scene.str("title"),
                    contentId = scene.str("id"))
            } else {
                Text(scene.str("title"), Modifier.padding(15.dp))
            }
        }
    }
}

@Composable
internal fun WhiteboardContent(elements: List<JSONObject>, course: Course, repo: CourseRepository) {
    val canvas = remember(elements) {
        obj("viewportSize" to 1000, "viewportRatio" to .5625,
            "elements" to org.json.JSONArray(elements.map(::boardElement)))
    }
    val page = remember(canvas, course) { SlideMarkup(course).page(canvas, null) }
    SceneWeb(page, course, repo, Modifier.fillMaxWidth().aspectRatio(16f / 9f), label = "课堂白板图示")
}

private fun boardElement(action: JSONObject): JSONObject {
    val type = action.str("type")
    if (!type.startsWith("wb_draw_")) return action
    val left = action.optDouble("x", 0.0)
    val top = action.optDouble("y", 0.0)
    val width = action.optDouble("width", 400.0)
    val height = action.optDouble("height", 55.0)
    val color = action.str("color", "#26364d")
    val result = JSONObject(action.toString()).put("type", type.removePrefix("wb_draw_"))
        .put("id", action.str("elementId", action.str("id")))
        .put("left", left).put("top", top).put("width", width).put("height", height)
    when (type) {
        "wb_draw_text" -> result.put("content", "<span style=\"font-size:${action.optInt("fontSize", 22)}px;color:${safeColor(color)}\">${escaped(plainText(action.str("content")))}</span>")
        "wb_draw_shape" -> result.put("fill", action.str("fillColor", "#d9cffb"))
        "wb_draw_line" -> {
            val x1 = action.optDouble("startX", 0.0)
            val y1 = action.optDouble("startY", 0.0)
            val x2 = action.optDouble("endX", 0.0)
            val y2 = action.optDouble("endY", 0.0)
            result.put("left", minOf(x1, x2)).put("top", minOf(y1, y2))
                .put("width", kotlin.math.abs(x2 - x1).coerceAtLeast(1.0))
                .put("height", kotlin.math.abs(y2 - y1).coerceAtLeast(1.0))
                .put("start", org.json.JSONArray(listOf(x1 - minOf(x1, x2), y1 - minOf(y1, y2))))
                .put("end", org.json.JSONArray(listOf(x2 - minOf(x1, x2), y2 - minOf(y1, y2))))
                .put("lineSize", action.optDouble("width", 2.0))
        }
    }
    return result
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SceneWeb(html: String, course: Course, repo: CourseRepository, modifier: Modifier,
    interactive: Boolean = false, label: String, widgetEffect: JSONObject? = null, contentId: String = "") {
    val effect by rememberUpdatedState(widgetEffect)
    key(course.server, course.id, interactive, contentId) {
        AndroidView(
            factory = { context ->
                CourseWebView(context).apply {
                    settings.javaScriptEnabled = interactive
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.domStorageEnabled = false
                    settings.useWideViewPort = true
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    settings.setSupportMultipleWindows(false)
                    settings.mediaPlaybackRequiresUserGesture = interactive
                    setBackgroundColor(android.graphics.Color.WHITE)
                    importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                            request.isForMainFrame || request.url.toString() != "about:srcdoc"

                        override fun onPageFinished(view: WebView, url: String) {
                            if ((view as CourseWebView).page?.first != url) return
                            if (interactive) effect?.let { sendWidgetEffect(view, it) }
                            view.postVisualStateCallback(System.nanoTime(), object : WebView.VisualStateCallback() {
                                override fun onComplete(requestId: Long) = view.invalidate()
                            })
                        }

                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            val uri = request.url
                            if (interactive && !request.isForMainFrame && uri.toString() == "about:srcdoc") return null
                            if (request.isForMainFrame) {
                                val page = (view as CourseWebView).page
                                if (page != null && uri.toString() == page.first && request.method == "GET") {
                                    return WebResourceResponse("text/html", "UTF-8", 200, "OK",
                                        mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff",
                                            "Content-Security-Policy" to if (interactive) WIDGET_FRAME_CSP else CSP),
                                        ByteArrayInputStream(page.second))
                                }
                                return deniedResponse()
                            }
                            if (interactive || uri.scheme != "https" || uri.host != "openmaic-content.invalid" ||
                                request.method != "GET" || uri.pathSegments.any { it == "." || it == ".." || '/' in it || '\\' in it }) {
                                return deniedResponse()
                            }
                            return try {
                                when {
                                    course.archive != null && uri.pathSegments.firstOrNull() == "__clip" -> {
                                        val path = uri.pathSegments.drop(1).joinToString("/")
                                        val mime = course.clipTypes[path] ?: return deniedResponse()
                                        clipResponse(archiveMedia(course.archive, path), mime,
                                            request.requestHeaders.entries.firstOrNull { it.key.equals("Range", true) }?.value)
                                    }
                                    course.guide && uri.pathSegments.firstOrNull() == "guide-course" -> {
                                        val path = uri.pathSegments.joinToString("/")
                                        WebResourceResponse(resourceType(path), null, context.assets.open(path))
                                    }
                                    course.server.isNotBlank() && uri.encodedPath.orEmpty().startsWith("/__asset/") -> {
                                        val path = uri.encodedPath.orEmpty().removePrefix("/__asset")
                                        val url = URL(course.server + path + (uri.encodedQuery?.let { "?$it" } ?: ""))
                                        if (!CourseRepository.isMediaPath(path)) return deniedResponse()
                                        val bytes = runBlocking { repo.media(course.server, url) }
                                        val type = uri.fragment ?: resourceType(path)
                                        WebResourceResponse(type, null, ByteArrayInputStream(bytes))
                                    }
                                    else -> deniedResponse()
                                }
                            } catch (_: Exception) {
                                deniedResponse()
                            }
                        }
                    }
                }
            },
            modifier = modifier,
            onRelease = { it.stopLoading(); it.destroy() },
            update = { view ->
                view.contentDescription = label
                if (!view.setMarkup(html) && interactive) {
                    widgetEffect?.let { sendWidgetEffect(view, it) }
                }
            },
        )
    }
}

private class CourseWebView(context: android.content.Context) : WebView(context) {
    @Volatile
    var page: Pair<String, ByteArray>? = null
        private set

    private var markup: String? = null

    fun setMarkup(value: String): Boolean {
        if (markup == value) return false
        markup = value
        showSizedPage(width, height)
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) showSizedPage(w, h)
    }

    private fun showSizedPage(w: Int, h: Int) {
        val html = markup ?: return
        if (w <= 0 || h <= 0) return
        val density = resources.displayMetrics.density
        val viewport = "<style>:root{--maic-width:${w / density}px;--maic-height:${h / density}px}</style>"
        val sized = html.replaceFirst("<!--android-viewport-->", viewport)
        val address = "$CONTENT_ORIGIN/__page/${CourseRepository.id()}"
        page = address to sized.toByteArray(Charsets.UTF_8)
        loadUrl(address)
    }
}

private val widgetTypes = mapOf(
    "widget_highlight" to "HIGHLIGHT_ELEMENT",
    "widget_setState" to "SET_WIDGET_STATE",
    "widget_annotation" to "ANNOTATE_ELEMENT",
    "widget_reveal" to "REVEAL_ELEMENT",
)

private fun sendWidgetEffect(view: WebView, effect: JSONObject) {
    val type = widgetTypes[effect.str("type")] ?: return
    val message = obj("type" to type, "target" to effect.str("target"), "content" to effect.str("content"),
        "state" to effect.optJSONObject("state"))
    val encoded = JSONObject.quote(message.toString())
    view.evaluateJavascript("document.querySelector('iframe')?.contentWindow.postMessage(JSON.parse($encoded), '*')", null)
}

private fun deniedResponse() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(),
    ByteArrayInputStream(ByteArray(0)))

private fun resourceType(path: String) = when (path.substringAfterLast('.').lowercase(Locale.ROOT)) {
    "webp" -> "image/webp"; "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"
    "gif" -> "image/gif"; "svg" -> "image/svg+xml"; "mp4" -> "video/mp4"; "webm" -> "video/webm"
    "mp3" -> "audio/mpeg"; "wav" -> "audio/wav"
    else -> "application/octet-stream"
}

private fun document(body: String, css: String = "", csp: String = CSP) = """
    <!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
    <meta name="viewport" content="width=device-width,initial-scale=1">
    <meta http-equiv="Content-Security-Policy" content="$csp">
    <!--android-viewport-->
    <style>*{box-sizing:border-box}html,body{margin:0;width:var(--maic-width,100vw);height:var(--maic-height,100vh);overflow:hidden}body{font-family:system-ui,sans-serif}
    $css</style></head><body>$body</body></html>
""".trimIndent()

private fun widgetPage(html: String): String {
    // The opaque iframe has no native bridge. A separate policy permits inline widget code.
    val meta = "<meta http-equiv=\"Content-Security-Policy\" content=\"$WIDGET_CSP\">"
    val markup = html.replaceFirst(Regex("^\\s*<!doctype\\s+html\\s*>", RegexOption.IGNORE_CASE), "")
    val restricted = "<!doctype html>$meta$markup"
    val frame = "<iframe sandbox=\"allow-scripts\" allow=\"camera 'none'; microphone 'none'; geolocation 'none'\" title=\"课堂互动\" srcdoc=\"${escaped(restricted)}\"></iframe>"
    return document(frame, "iframe{display:block;border:0;width:var(--maic-width,100vw);height:var(--maic-height,100vh)}",
        WIDGET_FRAME_CSP)
}

private fun safeColor(value: String, fallback: String = "#20243a"): String =
    value.takeIf { it.matches(Regex("#[0-9A-Fa-f]{3,8}|[a-zA-Z]{1,18}|rgba?\\([0-9., %]+\\)")) } ?: fallback

internal class SlideMarkup(private val course: Course) {
    private var width = 1000.0
    private var height = 562.5

    fun page(canvas: JSONObject, effect: JSONObject?): String {
        width = canvas.optDouble("viewportSize", 1000.0).takeIf { it in 100.0..10_000.0 } ?: 1000.0
        val ratio = canvas.optDouble("viewportRatio", .5625).let { if (it > 1) 1 / it else it }
            .takeIf { it in .25..1.25 } ?: .5625
        height = width * ratio
        val backdrop = canvas.optJSONObject("background")
        val base = backgroundPaint(backdrop)
        val backgroundImage = asset(backdrop?.optJSONObject("image")?.str("src").orEmpty())
        val target = effect?.str("elementId")
        val effects = effect?.str("type")
        val elements = canvas.items("elements")
        val spotlight = effects == "spotlight" && !target.isNullOrBlank() && elements.any { it.str("id") == target }
        val dim = effect?.optDouble("dimOpacity", .45)?.coerceIn(0.0, 1.0) ?: .45
        val body = buildString {
            append("<main id=\"frame\" style=\"background:$base\">")
            if (backgroundImage.isNotBlank()) append("<img class=\"bg\" src=\"$backgroundImage\" alt=\"\">")
            elements.forEach { element ->
                val selected = !target.isNullOrBlank() && element.str("id") == target
                append(element(element, if (selected && spotlight) 3 else 1, selected && effects == "laser", selected && effects == "play_video"))
            }
            if (spotlight) append("<div class=\"shade\" style=\"opacity:$dim\"></div>")
            append("</main>")
        }
        return document(body, """
            #frame{position:relative;width:var(--maic-width,100vw);height:var(--maic-height,100vh);container-type:inline-size;overflow:hidden}
            .element{position:absolute}.rich{width:100%;height:100%;overflow:hidden;overflow-wrap:anywhere}
            .rich p,.rich ul,.rich ol{margin:0}.rich img{max-width:100%}
            .bg,.shade{position:absolute;inset:0;width:100%;height:100%;object-fit:cover}
            .shade{background:#11182a;z-index:2;pointer-events:none}
            .fill{width:100%;height:100%;object-fit:fill;display:block}
            .pin{position:absolute;right:10%;top:45%;background:#ff384f;border-radius:50%;width:1.2cqw;height:1.2cqw;box-shadow:0 0 1.5cqw #ff384f}
            .over{position:absolute;inset:0;display:flex;align-items:center;justify-content:center}
            table{border-collapse:collapse;width:100%;height:100%;font-size:1.5cqw;table-layout:fixed}
            td{border:1px solid #c7c9d7;text-align:center;padding:.35cqw;overflow:hidden}
            pre{margin:0;white-space:pre-wrap;background:#25283a;color:#f6f5ff;padding:1cqw;height:100%;font-size:1.55cqw}
        """.trimIndent())
    }

    private fun element(item: JSONObject, z: Int, pointer: Boolean, playVideo: Boolean): String {
        val kind = item.str("type")
        val left = item.optDouble("left", 0.0)
        val top = item.optDouble("top", 0.0)
        val w = item.optDouble("width", 160.0).takeIf(Double::isFinite)?.coerceAtLeast(1.0) ?: 160.0
        val end = item.optJSONArray("end")
        val h = item.optDouble("height", if (kind == "line") kotlin.math.abs(end?.optDouble(1, 2.0) ?: 2.0) else 55.0)
            .takeIf(Double::isFinite)?.coerceAtLeast(if (kind == "line") 2.0 else 1.0) ?: 55.0
        val rotation = item.optDouble("rotate", 0.0).takeIf(Double::isFinite) ?: 0.0
        val placement = "left:${pct(left, width)}%;top:${pct(top, height)}%;width:${pct(w, width)}%;height:${pct(h, height)}%;z-index:$z;transform:rotate(${rotation}deg)"
        val content = when (kind) {
            "text" -> rich(item.str("content"), item)
            "shape" -> shape(item, w, h)
            "line" -> line(item, w, h)
            "image" -> asset(item.str("src", item.str("mediaRef")), "image/png").takeIf(String::isNotBlank)
                ?.let { "<img class=\"fill\" src=\"$it\" alt=\"\">" }.orEmpty()
            "latex" -> rich(item.str("html").ifBlank { escaped(item.str("latex")) }, item)
            "code" -> {
                val code = if (item.has("lines")) item.items("lines").joinToString("\n") { it.str("text", it.str("content")) }
                    else item.str("code")
                "<pre>${escaped(code)}</pre>"
            }
            "table" -> table(item)
            "chart" -> chartMarkup(item)
            "video", "audio" -> {
                val src = asset(item.str("src", item.str("mediaRef")), if (kind == "video") "video/mp4" else "audio/mpeg")
                val autoplay = if (playVideo) " autoplay" else ""
                if (src.isBlank()) "" else "<$kind class=\"fill\" controls playsinline$autoplay src=\"$src\"></$kind>"
            }
            else -> ""
        }
        return "<div class=\"element\" style=\"$placement\">$content${if (pointer) "<i class=\"pin\"></i>" else ""}</div>"
    }

    private fun rich(text: String, item: JSONObject): String {
        val normalized = Regex("(-?\\d+(?:\\.\\d+)?)px", RegexOption.IGNORE_CASE).replace(text) { match ->
            "${pct(match.groupValues[1].toDouble(), width)}cqw"
        }
        return "<div class=\"rich\" style=\"font-size:2.1cqw;color:${safeColor(item.str("defaultColor"))};line-height:${item.optDouble("lineHeight", 1.25).coerceIn(1.0, 3.0)}\">$normalized</div>"
    }

    private fun shape(item: JSONObject, w: Double, h: Double): String {
        val view = item.optJSONArray("viewBox")
        val viewW = view?.optDouble(0, w) ?: w
        val viewH = view?.optDouble(1, h) ?: h
        val defaultPath = when (item.str("shape")) {
            "triangle" -> "M ${viewW / 2} 0 L $viewW $viewH H 0 Z"
            "circle" -> {
                val radiusX = viewW / 2
                val radiusY = viewH / 2
                "M $radiusX 0 A $radiusX $radiusY 0 1 1 $radiusX $viewH A $radiusX $radiusY 0 1 1 $radiusX 0 Z"
            }
            else -> "M0 0 H$viewW V$viewH H0 Z"
        }
        val path = item.str("path", defaultPath)
        val color = safeColor(item.str("fill"), "#e8e1f8")
        val outline = item.optJSONObject("outline")
        val stroke = safeColor(outline?.str("color").orEmpty(), "none")
        val sw = outline?.optDouble("width", 0.0) ?: 0.0
        val svg = "<svg class=\"fill\" viewBox=\"0 0 $viewW $viewH\" preserveAspectRatio=\"none\"><path d=\"${escaped(path)}\" fill=\"$color\" stroke=\"$stroke\" stroke-width=\"$sw\"/></svg>"
        val text = item.optJSONObject("text") ?: return svg
        return "$svg<div class=\"over\"><div style=\"width:100%\">${rich(text.str("content"), text)}</div></div>"
    }

    private fun line(item: JSONObject, w: Double, h: Double): String {
        val start = item.optJSONArray("start")
        val end = item.optJSONArray("end")
        val color = safeColor(item.str("color"))
        val weight = item.optDouble("lineSize", 2.0)
        return "<svg class=\"fill\" style=\"overflow:visible\" viewBox=\"0 0 $w $h\" preserveAspectRatio=\"none\"><line x1=\"${start?.optDouble(0) ?: 0}\" y1=\"${start?.optDouble(1) ?: 1}\" x2=\"${end?.optDouble(0) ?: w}\" y2=\"${end?.optDouble(1) ?: h}\" stroke=\"$color\" stroke-width=\"$weight\"/></svg>"
    }

    private fun table(item: JSONObject): String {
        val rows = item.optJSONArray("data") ?: return ""
        return (0 until rows.length()).joinToString("", "<table>", "</table>") { r ->
            val row = rows.optJSONArray(r) ?: return@joinToString ""
            (0 until row.length()).joinToString("", "<tr>", "</tr>") { c ->
                val value = row.optJSONObject(c)?.str("text", row.optJSONObject(c)?.str("content").orEmpty()) ?: row.optString(c)
                "<td>${escaped(plainText(value))}</td>"
            }
        }
    }

    private fun asset(raw: String, mime: String = ""): String {
        if (raw.isBlank()) return ""
        if (mime.startsWith("audio/") || mime.startsWith("video/")) {
            val kind = mime.substringBefore('/')
            if (raw.startsWith("data:$kind/") && raw.substringAfter("data:").substringBefore(";base64,") in clipFormats)
                return escaped(raw)
            if (course.archive != null && course.clipTypes[raw]?.startsWith("$kind/") == true)
                return escaped("$CONTENT_ORIGIN/__clip/" + raw.split('/').joinToString("/") { Uri.encode(it) })
        }
        if (raw.startsWith("data:image/") && !raw.startsWith("data:image/svg")) return escaped(raw)
        if (course.guide && raw.startsWith("/guide-course/") && ".." !in raw) return escaped("$CONTENT_ORIGIN$raw")
        if (course.server.isBlank()) return ""
        val path = if (raw.startsWith('/') || raw.startsWith("https:") || raw.startsWith("http:")) {
            val url = runCatching { URL(URL(course.server + "/"), raw) }.getOrNull() ?: return ""
            val base = URL(course.server)
            if (url.protocol != base.protocol || !url.host.equals(base.host, true) ||
                CourseRepository.effectivePort(url) != CourseRepository.effectivePort(base) || url.userInfo != null) return ""
            if (!CourseRepository.isMediaPath(url.path)) return ""
            url.file
        } else if (raw.matches(Regex("[a-zA-Z0-9_:.\\-]{1,200}"))) {
            "/api/persistence/assets/${Uri.encode(raw)}/content"
        } else return ""
        return escaped("$CONTENT_ORIGIN/__asset$path" + if (mime.isBlank()) "" else "#$mime")
    }

    private fun pct(value: Double, full: Double) = if (value.isFinite()) value / full * 100 else 0.0

    private fun backgroundPaint(value: JSONObject?): String {
        val solid = safeColor(value?.str("color").orEmpty(), "#ffffff")
        val gradient = value?.optJSONObject("gradient") ?: return solid
        val stops = gradient.items("colors").joinToString(",") {
            "${safeColor(it.str("color"), solid)} ${it.optInt("pos").coerceIn(0, 100)}%"
        }
        if (gradient.items("colors").size < 2) return solid
        return if (gradient.str("type") == "radial") "radial-gradient($stops)"
        else "linear-gradient(${gradient.optInt("rotate")}deg,$stops)"
    }
}
