package org.openmaic.mobile

import android.util.Base64
import android.webkit.WebResourceResponse
import org.json.JSONObject
import java.io.ByteArrayInputStream

internal val clipFormats = mapOf(
    "video/mp4" to "mp4", "video/webm" to "webm", "audio/mp4" to "m4a", "audio/webm" to "webm",
    "audio/wav" to "wav", "audio/ogg" to "ogg", "audio/mpeg" to "mp3", "audio/aac" to "aac",
)

internal fun JSONObject.clips() = items("elements").filter { it.str("type") in listOf("video", "audio") }

internal fun clipMime(kind: String, bytes: ByteArray): String {
    fun at(offset: Int, text: String) = bytes.size >= offset + text.length &&
        String(bytes, offset, text.length, Charsets.US_ASCII) == text
    val second = bytes.getOrNull(1)?.toInt()?.and(255) ?: 0
    val mime = when {
        at(4, "ftyp") -> "$kind/mp4"
        bytes.take(4) == listOf<Byte>(26, 69, -33, -93) -> "$kind/webm"
        at(0, "RIFF") && at(8, "WAVE") -> "audio/wav"
        at(0, "OggS") -> "audio/ogg"
        at(0, "ID3") -> "audio/mpeg"
        bytes.firstOrNull()?.toInt() == -1 && second and 0xf6 == 0xf0 -> "audio/aac"
        bytes.firstOrNull()?.toInt() == -1 && second and 0xe0 == 0xe0 -> "audio/mpeg"
        else -> error("无法识别课件中的音视频格式")
    }
    require(mime.startsWith("$kind/") && mime in clipFormats) { "课件媒体类型不匹配" }
    return mime
}

internal suspend fun CourseArchive.inlineClips(course: Course, canvas: JSONObject) {
    var remaining = 12 * 1024 * 1024
    for (clip in canvas.clips()) {
        val ref = clip.str("src", clip.str("mediaRef"))
        if (ref.isEmpty() || ref.startsWith("data:")) continue
        val bytes = media(course, ref)
        remaining -= bytes.size
        require(remaining >= 0) { "单页音视频超过 12 MB，请使用课堂包" }
        val mime = clipMime(clip.str("type"), bytes)
        clip.put("src", "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP))
        clip.remove("mediaRef")
    }
}

// Serve only an indexed ZIP entry inside the existing isolated slide origin.
internal fun clipResponse(data: ByteArray, mime: String, range: String?): WebResourceResponse {
    val size = data.size
    val headers = mutableMapOf("Accept-Ranges" to "bytes", "X-Content-Type-Options" to "nosniff",
        "Cache-Control" to "no-store", "Content-Length" to size.toString())
    if (range == null) return WebResourceResponse(mime, null, 200, "OK", headers, ByteArrayInputStream(data))
    fun invalid(): WebResourceResponse {
        headers["Content-Range"] = "bytes */$size"
        headers["Content-Length"] = "0"
        return WebResourceResponse(mime, null, 416, "Range Not Satisfiable", headers, ByteArrayInputStream(ByteArray(0)))
    }
    val match = Regex("bytes=([0-9]*)-([0-9]*)").matchEntire(range) ?: return invalid()
    val (first, last) = match.destructured
    val start = if (first.isEmpty()) (size - (last.toIntOrNull() ?: return invalid())).coerceAtLeast(0)
        else first.toIntOrNull() ?: return invalid()
    val end = if (first.isEmpty() || last.isEmpty()) size - 1
        else minOf(last.toIntOrNull() ?: return invalid(), size - 1)
    if (start > end) return invalid()
    headers["Content-Range"] = "bytes $start-$end/$size"
    headers["Content-Length"] = (end - start + 1).toString()
    return WebResourceResponse(mime, null, 206, "Partial Content", headers, ByteArrayInputStream(data, start, end - start + 1))
}
