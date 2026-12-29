package io.github.livetranslate.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiarizerTest {
    /** The first two samples of the "audio" are its embedding. */
    private val diarizer = Diarizer({ floatArrayOf(it[0], it[1]) })

    private fun say(x: Float, y: Float, seconds: Double = 3.0, lang: String = "fr"): Int {
        val audio = FloatArray((seconds * SAMPLE_RATE).toInt()).also { it[0] = x; it[1] = y }
        return diarizer.commit(diarizer.identify(audio), lang)
    }

    @Test fun separatesVoices() {
        assertEquals(1, say(1f, 0f))
        assertEquals(2, say(0f, 1f))
        assertEquals(1, say(0.9f, 0.1f))
    }

    @Test fun shortUtteranceJoinsNearestVoice() {
        say(1f, 0f)
        say(0f, 1f)
        assertEquals(2, say(-0.5f, 0.6f, seconds = 1.0))
    }

    @Test fun merge() {
        say(1f, 0f)
        say(0f, 1f)
        diarizer.merge(2, 1)
        assertEquals(1, say(0.7f, 0.7f))
        assertEquals(1, say(0.5f, 0.6f))
    }

    @Test fun voicesSurviveARestart() {
        say(1f, 0f, lang = "hu")
        say(1f, 0f, lang = "hu")
        say(0f, 1f)
        val restarted = Diarizer({ floatArrayOf(it[0], it[1]) })
        restarted.restore(diarizer.snapshot())
        fun who(x: Float, y: Float) = restarted.identify(FloatArray(3 * SAMPLE_RATE).also { it[0] = x; it[1] = y })
        assertEquals(1, who(0.9f, 0.1f).speaker)
        assertEquals("hu", restarted.usualLang(1))
        assertEquals(3, restarted.commit(who(-1f, 0f), "fr"))
    }

    @Test fun correctionsChangeTheUsualLanguage() {
        repeat(2) { say(1f, 0f, lang = "hu") }
        repeat(2) { diarizer.correct(1, "hu", "fr") }
        assertEquals("fr", diarizer.usualLang(1))
    }

    @Test fun usualLanguageNeedsTwoUtterances() {
        say(1f, 0f, lang = "hu")
        assertNull(diarizer.usualLang(1))
        say(1f, 0f, lang = "hu")
        assertEquals("hu", diarizer.usualLang(1))
        assertNull(diarizer.usualLang(null))
    }
}
