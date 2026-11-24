package pl.tuneprint.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import pl.tuneprint.game.GameSession

class RoundAudioPlayerTest {
    @Test fun lateJoinAndResumeUseTheRoundClock() {
        assertEquals(7500, previewOffset(7500, 30_000))
        assertEquals(8700, previewOffset(8700, -1))
        assertEquals(0, previewOffset(-5, 30_000))
        assertNull(previewOffset(GameSession.ROUND_MS, 30_000))
        assertNull(previewOffset(GameSession.ROUND_MS + 1, 30_000))
    }

    @Test fun waveformTracksPlaybackPositionAndVolume() {
        val bins = floatArrayOf(0.2f, 0.8f, 0.4f)
        val first = envelopeWindow(bins, 0, 1f)
        assertEquals(24, first.size)
        assertEquals(0f, first[11])
        assertEquals(0.2f, first[12])
        assertEquals(0.8f, envelopeWindow(bins, AudioEnvelope.BIN_MS, 0.01f)[12])
        assertEquals(emptyList(), envelopeWindow(bins, 0, 0f))
        assertEquals(emptyList(), envelopeWindow(floatArrayOf(), 0, 1f))
    }

    @Test fun shortPreviewsResumeAtTheSameLoopPosition() {
        assertEquals(0, previewOffset(6000, 3000))
        assertEquals(100, previewOffset(6100, 3000))
    }
}
