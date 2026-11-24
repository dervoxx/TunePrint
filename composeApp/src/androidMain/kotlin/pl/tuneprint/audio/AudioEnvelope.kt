package pl.tuneprint.audio

import android.media.MediaDataSource
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.sqrt

/** Decodes only the played fragment; no microphone or output-capture permission is needed. */
internal object AudioEnvelope {
    const val BIN_MS = 40

    fun decode(source: MediaDataSource, durationMs: Long, cancelled: () -> Boolean, publish: (FloatArray) -> Unit) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(source)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return
            val endUs = durationMs * 1_000L
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            val sums = DoubleArray((durationMs / BIN_MS).toInt() + 1)
            val counts = IntArray(sums.size)
            val info = MediaCodec.BufferInfo()
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            var inputEnded = false
            var outputEnded = false
            var lastBin = -1
            var publishedBin = -1
            val deadline = SystemClock.elapsedRealtime() + 20_000

            while (!outputEnded && !cancelled() && !Thread.currentThread().isInterrupted &&
                SystemClock.elapsedRealtime() < deadline
            ) {
                if (!inputEnded) {
                    val inputIndex = decoder.dequeueInputBuffer(5_000)
                    if (inputIndex >= 0) {
                        val input = decoder.getInputBuffer(inputIndex) ?: break
                        val sampleTime = extractor.sampleTime
                        val size = if (extractor.sampleTrackIndex < 0 || sampleTime >= endUs) -1 else extractor.readSampleData(input, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(inputIndex, 0, 0, endUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            decoder.queueInputBuffer(inputIndex, 0, size, sampleTime.coerceAtLeast(0), 0)
                            extractor.advance()
                        }
                    }
                }

                when (val outputIndex = decoder.dequeueOutputBuffer(info, 5_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val output = decoder.outputFormat
                        channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        sampleRate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        encoding = if (output.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            output.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else AudioFormat.ENCODING_PCM_16BIT
                    }
                    else -> if (outputIndex >= 0) {
                        try {
                            val output = decoder.getOutputBuffer(outputIndex)
                            if (output != null && info.size > 0 && channels > 0 && sampleRate > 0) {
                                val bytes = output.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                                bytes.position(info.offset)
                                bytes.limit(info.offset + info.size)
                                val floatPcm = encoding == AudioFormat.ENCODING_PCM_FLOAT
                                val sampleBytes = if (floatPcm) 4 else 2
                                if (encoding == AudioFormat.ENCODING_PCM_16BIT || floatPcm) {
                                    var sample = 0
                                    while (bytes.remaining() >= sampleBytes) {
                                        val value = if (floatPcm) bytes.float.toDouble() else bytes.short / 32768.0
                                        val relativeUs = info.presentationTimeUs +
                                            (sample / channels) * 1_000_000L / sampleRate
                                        if (relativeUs >= 0) {
                                            val bin = (relativeUs / (BIN_MS * 1_000L)).toInt()
                                            if (bin in sums.indices && value.isFinite()) {
                                                sums[bin] += value * value
                                                counts[bin]++
                                                lastBin = maxOf(lastBin, bin)
                                            }
                                        }
                                        sample++
                                    }
                                }
                            }
                        } finally {
                            decoder.releaseOutputBuffer(outputIndex, false)
                        }
                        // Playback can start before the decoder has finished the round, especially on a cold join.
                        if (lastBin >= 1 && (publishedBin < 0 || lastBin - publishedBin >= 8)) {
                            publish(normalized(sums, counts, lastBin + 1))
                            publishedBin = lastBin
                        }
                        outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    }
                }
            }
            if (lastBin >= 0 && !cancelled() && !Thread.currentThread().isInterrupted)
                publish(normalized(sums, counts, lastBin + 1))
        } finally {
            // release() is valid from both configured and executing codec states.
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    private fun normalized(sums: DoubleArray, counts: IntArray, size: Int): FloatArray {
        val rms = FloatArray(size) { bin -> if (counts[bin] == 0) 0f else sqrt(sums[bin] / counts[bin]).toFloat() }
        val peak = (rms.maxOrNull() ?: 0f).coerceAtLeast(.04f)
        for (bin in rms.indices) rms[bin] = (rms[bin] / peak).coerceIn(0f, 1f).pow(1.6f)
        return rms
    }
}
