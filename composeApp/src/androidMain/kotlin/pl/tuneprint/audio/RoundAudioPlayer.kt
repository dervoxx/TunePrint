package pl.tuneprint.audio

import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import java.io.IOException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import pl.tuneprint.game.GameSession
import pl.tuneprint.net.isApplePreviewUrl

/** Owned by OnlineGame on the main thread. Network preparation and decoding run off the UI thread. */
internal class RoundAudioPlayer(private val client: OkHttpClient, private val audioManager: AudioManager) {
    // The decoder and player read the same downloaded AAC bytes via independent offsets.
    private class Preview(val url: String, val durationMs: Long) {
        var source: ByteArray? = null
        var error = false
        var ready: (() -> Unit)? = null
        @Volatile var envelope = FloatArray(0)
    }

    @Volatile private var preview: Preview? = null
    @Volatile private var gain = 1f
    private var download: Call? = null
    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    @Volatile private var generation = 0L
    // Access only from worker. Stale platform callbacks may arrive after release.
    private var player: MediaPlayer? = null

    private var focusRequest: AudioFocusRequest? = null
    private var focus: AudioManager.OnAudioFocusChangeListener? = null

    fun setGain(value: Float) {
        gain = value.coerceIn(0f, 1f)
        worker?.post { player?.setVolume(gain, gain) }
    }

    fun preload(url: String, roundDurationMs: Long) {
        if (preview?.let { it.url == url && it.durationMs == roundDurationMs } == true) return
        stop()
        val next = Preview(url, roundDurationMs)
        preview = next
        if (!isApplePreviewUrl(url)) {
            next.error = true
            return
        }
        val call = client.newCall(Request.Builder().url(url).build())
        download = call
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = failed()
            private fun failed() {
                main.post {
                    if (preview === next) {
                        next.error = true
                        next.ready?.invoke()
                        next.ready = null
                    }
                }
            }
            override fun onResponse(call: Call, response: Response) {
                val bytes = try {
                    response.use {
                        val body = it.body ?: throw IOException("Empty preview")
                        if (!it.isSuccessful || !isApplePreviewUrl(it.request.url.toString())) throw IOException("Invalid preview")
                        // Stop reading at the limit even if the server omits Content-Length.
                        val source = body.source()
                        if (source.request(16L * 1024 * 1024 + 1)) throw IOException("Oversized preview")
                        source.readByteArray()
                    }
                } catch (_: IOException) { failed(); return }
                if (preview !== next) return
                main.post {
                    if (preview === next) {
                        next.source = bytes
                        next.ready?.invoke()
                        next.ready = null
                    }
                }
                try {
                    AudioEnvelope.decode(PreviewData(bytes), roundDurationMs, { preview !== next }) { next.envelope = it }
                } catch (_: Exception) { /* Playback remains available when analysis fails. */ }
            }
        })
    }

    fun play(
        previewUrl: String,
        onLevels: (List<Float>) -> Unit,
        onError: (String) -> Unit,
        roundDurationMs: Long,
        elapsedInRoundMs: () -> Long,
    ) {
        preload(previewUrl, roundDurationMs)
        val clip = requireNotNull(preview)
        val startWhenReady = {
            val bytes = clip.source
            if (clip.error || bytes == null) onError("Nie udało się pobrać fragmentu Apple. Spróbuj ponownie.")
            else start(clip, bytes, onLevels, onError, roundDurationMs, elapsedInRoundMs)
        }
        if (clip.source != null || clip.error) startWhenReady() else clip.ready = startWhenReady
    }

    private fun start(
        clip: Preview, bytes: ByteArray, onLevels: (List<Float>) -> Unit,
        onError: (String) -> Unit, roundDurationMs: Long, elapsedInRoundMs: () -> Long,
    ) {
        val request = generation
        val roundStart = SystemClock.elapsedRealtime() - elapsedInRoundMs().coerceAtLeast(0)
        fun elapsed() = SystemClock.elapsedRealtime() - roundStart
        val handler = worker ?: HandlerThread("TunePrint playback").let {
            it.start()
            thread = it
            Handler(it.looper).also { newHandler -> worker = newHandler }
        }
        handler.post {
            if (request != generation || elapsed() >= roundDurationMs) return@post
            fun fail(message: String = "Nie udało się odtworzyć fragmentu Apple. Spróbuj ponownie.") {
                if (request != generation) return
                disposePlayer()
                main.post { if (request == generation) onError(message) }
            }
            try {
                disposePlayer()
                val current = MediaPlayer()
                player = current
                current.setVolume(gain, gain)
                val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
                current.setAudioAttributes(attributes)
                current.setOnErrorListener { failed, _, _ ->
                    if (player === failed) fail()
                    true
                }
                fun start() {
                    if (generation != request || player !== current || elapsed() >= roundDurationMs) return
                    try {
                        val listener = AudioManager.OnAudioFocusChangeListener { change ->
                            if (change < 0) handler.post { if (player === current) fail("Odtwarzanie zostało przerwane. Spróbuj ponownie.") }
                        }
                        @Suppress("DEPRECATION")
                        val granted = if (Build.VERSION.SDK_INT >= 26) {
                            val focusForClip = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                                .setAudioAttributes(attributes)
                                .setWillPauseWhenDucked(true)
                                .setOnAudioFocusChangeListener(listener, handler)
                                .build()
                            audioManager.requestAudioFocus(focusForClip).also {
                                if (it == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focusRequest = focusForClip
                            }
                        } else audioManager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                        if (granted != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                            fail("Dźwięk jest zajęty. Spróbuj ponownie.")
                            return
                        }
                        focus = listener
                        current.start()
                        val meter = object : Runnable {
                            override fun run() {
                                if (request != generation || player !== current || elapsed() >= roundDurationMs) return
                                try {
                                    val levels = envelopeWindow(clip.envelope, current.currentPosition, gain)
                                    main.post { if (request == generation) onLevels(levels) }
                                    handler.postDelayed(this, 65)
                                } catch (_: IllegalStateException) { fail() }
                            }
                        }
                        handler.post(meter)
                    } catch (_: IllegalStateException) { fail() }
                }
                current.setOnPreparedListener { prepared ->
                    if (generation != request || player !== prepared) return@setOnPreparedListener
                    try {
                        val duration = prepared.duration
                        val position = previewOffset(elapsed(), duration, roundDurationMs) ?: return@setOnPreparedListener
                        prepared.isLooping = duration in 1 until roundDurationMs.toInt()
                        if (position == 0) {
                            start()
                        } else {
                            prepared.setOnSeekCompleteListener {
                                if (player === prepared && generation == request) {
                                    prepared.setOnSeekCompleteListener(null)
                                    start()
                                }
                            }
                            if (Build.VERSION.SDK_INT >= 26) {
                                prepared.seekTo(position.toLong(), MediaPlayer.SEEK_CLOSEST)
                            } else {
                                @Suppress("DEPRECATION")
                                prepared.seekTo(position)
                            }
                        }
                    } catch (_: IllegalStateException) { fail() }
                }
                current.setDataSource(PreviewData(bytes))
                if (request == generation) current.prepareAsync()
            } catch (_: Exception) { fail() }
        }
    }

    fun stop() {
        generation++
        preview = null
        download?.cancel()
        download = null
        worker?.post { disposePlayer() }
    }

    fun release() {
        stop()
        thread?.quitSafely()
        thread = null
        worker = null
    }

    private fun disposePlayer() {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 26) focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        else focus?.let { audioManager.abandonAudioFocus(it) }
        focusRequest = null
        focus = null
        val current = player ?: return
        player = null
        current.setOnPreparedListener(null)
        current.setOnSeekCompleteListener(null)
        current.setOnErrorListener(null)
        current.release()
    }
}

/** A short preview repeats within one round. Some streams report an unknown duration. */
internal fun previewOffset(elapsedMs: Long, durationMs: Int, roundDurationMs: Long = GameSession.ROUND_MS): Int? {
    if (elapsedMs >= roundDurationMs) return null
    val elapsed = elapsedMs.coerceAtLeast(0).toInt()
    return if (durationMs > 0) elapsed % durationMs else elapsed
}


/** Android may read the same offsets concurrently for analysis and playback. */
private class PreviewData(private val bytes: ByteArray) : MediaDataSource() {
    override fun getSize(): Long = bytes.size.toLong()
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || position >= bytes.size) return -1
        val count = minOf(size, bytes.size - position.toInt())
        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }
    override fun close() = Unit
}

internal fun envelopeWindow(envelope: FloatArray, positionMs: Int, gain: Float): List<Float> {
    if (envelope.isEmpty() || gain == 0f) return emptyList()
    val bin = positionMs / AudioEnvelope.BIN_MS
    // Show the signal before output volume is applied so quiet listening retains its dynamics.
    return List(24) { bar -> envelope.getOrNull(bin + bar - 12) ?: 0f }
}
