package org.openmaic.mobile

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

internal class Narration(private val context: Context, private val repo: CourseRepository) {
    private val ready = CompletableDeferred<Boolean>()
    private val engine = TextToSpeech(context.applicationContext) { ready.complete(it == TextToSpeech.SUCCESS) }
    private val playback = Mutex()

    suspend fun play(course: Course, action: JSONObject, speed: Float, voice: VoicePreferences): Boolean = playback.withLock {
        val direct = action.str("audioUrl")
        val id = action.str("audioId")
        val spoken = action.str("text")
        val source = when {
            direct.isNotBlank() -> direct
            id.startsWith('/') || id.startsWith("http:") || id.startsWith("https:") -> id
            course.server.isNotBlank() && id.isNotBlank() -> "/api/persistence/assets/${android.net.Uri.encode(id)}/content"
            else -> ""
        }
        if (!voice.deviceOnly && !action.optBoolean("audioInvalidated") && source.isNotBlank()) {
            val played = try {
                withTimeoutOrNull(90_000) { playAudio(course, source, speed) } == true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (played) return@withLock true
        }
        if (spoken.isBlank() || withTimeoutOrNull(4_000) { ready.await() } != true) return@withLock false
        val locale = if (spoken.any { it in '\u4e00'..'\u9fff' }) Locale.SIMPLIFIED_CHINESE else Locale.US
        if (engine.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) return@withLock false
        withTimeoutOrNull(90_000) {
            suspendCancellableCoroutine { continuation ->
                val utterance = CourseRepository.id()
                val delivered = AtomicBoolean(false)
                fun finish(success: Boolean) {
                    if (delivered.compareAndSet(false, true) && continuation.isActive) continuation.resume(success)
                }
                engine.setPitch(voice.pitch)
                engine.setSpeechRate(speed)
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) { if (utteranceId == utterance) finish(true) }
                    @Deprecated("Android bridge") override fun onError(utteranceId: String?) {
                        if (utteranceId == utterance) finish(false)
                    }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId == utterance) finish(false)
                    }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        if (utteranceId == utterance) finish(false)
                    }
                })
                continuation.invokeOnCancellation { engine.stop() }
                if (engine.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, utterance) == TextToSpeech.ERROR) finish(false)
            }
        } ?: false
    }

    private suspend fun playAudio(course: Course, source: String, speed: Float): Boolean {
        var cached: File? = null
        try {
            if (!course.guide || course.archive != null) {
                val bytes = if (course.archive != null) withContext(Dispatchers.IO) {
                    archiveMedia(course.archive, source)
                } else repo.media(course.server, URL(URL(course.server + "/"), source))
                withContext(Dispatchers.IO) {
                    val file = File.createTempFile("narration-", ".audio", context.cacheDir)
                    cached = file
                    file.writeBytes(bytes)
                }
            }
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                if (course.guide && course.archive == null) {
                    require(source.startsWith("/guide-course/") && ".." !in source)
                    context.assets.openFd(source.removePrefix("/")).use {
                        player.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                    }
                } else {
                    player.setDataSource(requireNotNull(cached).absolutePath)
                }
                return suspendCancellableCoroutine { continuation ->
                    player.setOnPreparedListener {
                        if (continuation.isActive) {
                            try {
                                it.playbackParams = it.playbackParams.setSpeed(speed)
                                it.start()
                            } catch (_: IllegalStateException) {
                                if (continuation.isActive) continuation.resume(false)
                            }
                        }
                    }
                    player.setOnCompletionListener {
                        if (continuation.isActive) continuation.resume(true)
                    }
                    player.setOnErrorListener { _, _, _ ->
                        if (continuation.isActive) continuation.resume(false)
                        true
                    }
                    player.prepareAsync()
                }
            } finally {
                player.release()
            }
        } finally {
            cached?.delete()
        }
    }

    fun close() {
        engine.stop()
        engine.shutdown()
    }
}
