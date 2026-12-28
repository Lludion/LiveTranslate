package io.github.livetranslate.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SegmenterTest {
    private val partials = mutableListOf<Int>()
    private val finals = mutableListOf<Int>()

    /** Chunk value = speech probability; sizes are recorded in chunks. */
    private val segmenter = Segmenter({ it[0] }, {}, { partials += it.size / CHUNK }, { finals += it.size / CHUNK })

    private fun feed(p: Float, chunks: Int) = repeat(chunks) { segmenter.feed(FloatArray(CHUNK) { p }) }

    @Test fun oneUtterance() {
        feed(0f, 50)
        feed(1f, 70)
        feed(0f, 30)
        // 9 chunks of pre-roll (the last one is the first speech chunk) + 69 more + 18 of silence
        assertEquals(listOf(9 + 69 + 18), finals)
        assertEquals(2, partials.size)
        assertFalse(segmenter.speaking)
    }

    @Test fun shortPauseDoesNotSplit() {
        feed(1f, 40)
        feed(0f, 10)
        feed(1f, 40)
        feed(0f, 20)
        assertEquals(1, finals.size)
    }

    @Test fun longSpeechIsCut() {
        feed(1f, 400)
        assertEquals(listOf(375), finals)
        feed(0f, 20)
        assertEquals(2, finals.size)
    }

    @Test fun settingsApplyWhileListening() {
        feed(1f, 40)
        segmenter.settings = Settings(pause = 0.2, previewEvery = 0.0)
        feed(1f, 60)
        feed(0f, 7)
        assertEquals(1, finals.size)
        assertEquals(1, partials.size)
    }

    @Test fun clickIsIgnored() {
        segmenter.feed(FloatArray(CHUNK) { 1f })
        feed(0f, 40)
        assertEquals(emptyList<Int>(), finals)
    }

    @Test fun switchingOffTheMicKeepsTheSentence() {
        feed(1f, 40)
        segmenter.flush()
        assertEquals(listOf(40), finals)
        assertFalse(segmenter.speaking)
    }
}
