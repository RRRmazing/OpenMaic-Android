package org.openmaic.mobile

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import androidx.core.graphics.createBitmap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File

// Encode locally. No account, render queue, microphone or upload is needed.
internal suspend fun video(file: File, course: Course, render: suspend (JSONObject) -> Bitmap) {
    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        setInteger(MediaFormat.KEY_FRAME_RATE, 1)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
    }
    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    try {
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val mux = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            var track = -1
            val info = MediaCodec.BufferInfo()
            suspend fun drain(end: Boolean) {
                val deadline = SystemClock.elapsedRealtime() + 30000
                while (true) {
                    currentCoroutineContext().ensureActive()
                    check(SystemClock.elapsedRealtime() < deadline) { "视频编码超时" }
                    val index = codec.dequeueOutputBuffer(info, if (end) 10000L else 0L)
                    when {
                        index == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end) return
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            track = mux.addTrack(codec.outputFormat)
                            mux.start()
                        }
                        index >= 0 -> {
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                mux.writeSampleData(track, requireNotNull(codec.getOutputBuffer(index)), info)
                            }
                            codec.releaseOutputBuffer(index, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                        }
                    }
                }
            }
            suspend fun input(): Int {
                val deadline = SystemClock.elapsedRealtime() + 30000
                while (true) {
                    drain(false)
                    val index = codec.dequeueInputBuffer(10000)
                    if (index >= 0) return index
                    check(SystemClock.elapsedRealtime() < deadline) { "视频编码器没有响应" }
                }
            }
            val frame = createBitmap(1280, 720)
            val pixels = IntArray(1280 * 720)
            val canvas = Canvas(frame)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                textSize = 32f
                textAlign = Paint.Align.CENTER
                color = Color.WHITE
            }
            var time = 0L
            for (scene in course.scenes) {
                val image = render(scene)
                try {
                    val text = narrationText(scene).replace(Regex("\\s+"), " ").ifBlank { scene.str("title", "课堂") }
                    var offset = 0
                    while (offset < text.length) {
                        var n = paint.breakText(text, offset, text.length, true, 1200f, null).coerceAtLeast(1)
                        if (n > 1 && text[offset + n - 1].isHighSurrogate()) n--
                        val caption = text.substring(offset, offset + n)
                        canvas.drawColor(Color.rgb(25, 21, 48))
                        canvas.drawBitmap(image, null, Rect(64, 0, 1216, 648), paint)
                        canvas.drawText(caption, 640f, 694f, paint)
                        frame.getPixels(pixels, 0, 1280, 0, 0, 1280, 720)
                        val index = input()
                        val target = requireNotNull(codec.getInputImage(index)) { "当前编码器不支持 YUV 输入" }
                        writePlanes(pixels, target)
                        codec.queueInputBuffer(index, 0, 1280 * 720 * 3 / 2, time, 0)
                        time += (n / 8).coerceIn(3, 7) * 1_000_000L
                        offset += n
                    }
                } finally {
                    image.recycle()
                }
            }
            frame.recycle()
            val last = input()
            writePlanes(pixels, requireNotNull(codec.getInputImage(last)))
            codec.queueInputBuffer(last, 0, 1280 * 720 * 3 / 2, time - 1_000_000L, 0)
            codec.queueInputBuffer(input(), 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
            mux.stop()
        } finally {
            mux.release()
        }
    } finally {
        codec.release()
    }
}

private fun writePlanes(pixels: IntArray, target: Image) {
    val planes = target.planes
    for (i in 0..2) {
        val plane = planes[i]
        val bytes = plane.buffer
        val step = if (i == 0) 1 else 2
        val stride = plane.pixelStride
        for (y in 0 until 720 step step) {
            var pos = bytes.position() + y / step * plane.rowStride
            for (x in 0 until 1280 step step) {
                val pixel = pixels[y * 1280 + x]
                val r = pixel shr 16 and 255
                val g = pixel shr 8 and 255
                val b = pixel and 255
                val value = when (i) {
                    0 -> ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                    1 -> ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    else -> ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                }
                bytes.put(pos, value.toByte())
                pos += stride
            }
        }
    }
}
