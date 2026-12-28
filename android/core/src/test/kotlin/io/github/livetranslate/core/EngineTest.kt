package io.github.livetranslate.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class EngineTest {
    private val texts = ArrayDeque<String>()
    private val finals = LinkedBlockingQueue<List<Utterance?>>()
    private val errors = LinkedBlockingQueue<Throwable>()
    private var canChoose = false
    private var ear: String? = null
    private var forced: String? = null

    private val recognizer = object : Recognizer {
        override val canChooseLanguage get() = canChoose
        override val hallucinates = false
        override fun transcribe(audio: FloatArray, language: String?): Recognition {
            forced = language
            if (texts.first() == "BOOM") { texts.removeFirst(); error("boom") }
            return Recognition(texts.removeFirst(), language ?: ear)
        }
        override fun close() = Unit
    }
    private val translator = object : Translator {
        override fun translate(text: String, src: String, tgt: String, beams: Int) = "[$src-$tgt] $text"
        override fun close() = Unit
    }
    private val listener = object : EngineListener {
        override fun onPartial(utterance: Utterance) = Unit
        override fun onFinal(utterance: Utterance?) { finals.put(listOf(utterance)) }
        override fun onError(error: Throwable) { errors.put(error) }
    }
    private val engine = Engine({ it[0] }, {}, recognizer, recognizer, translator, Diarizer({ floatArrayOf(1f, 0f) }), listener)

    @After fun close() = engine.close()

    /** Speaks for under a second, so that no previews are involved. */
    private fun say(vararg recognised: String): Utterance? {
        texts += recognised
        repeat(25) { engine.feed(FloatArray(CHUNK) { 1f }) }
        engine.flush()
        return finals.poll(5, TimeUnit.SECONDS)!!.single()
    }

    @Test fun translatesBothWays() {
        assertEquals("[fr-hu] Bonjour, ça va ?", say("Bonjour, ça va ?")!!.translation)
        val hu = say("Igen, köszönöm.")!!
        assertEquals("hu" to "fr", hu.src to hu.tgt)
        assertEquals(1, hu.speaker)
    }

    @Test fun dropsNoise() = assertNull(say("."))

    @Test fun ambiguousPhraseUsesTheSpeakersLanguage() {
        say("Igen, köszönöm.")
        say("Nem értem.")
        val ok = say("Alex.")!!
        assertEquals("hu", ok.src)
        assertTrue(ok.uncertain)
        assertNull(forced)
    }

    @Test fun whisperIsToldTheSpeakersLanguageForShortPhrases() {
        canChoose = true
        ear = "hu"
        say("Igen, köszönöm.")
        assertNull(forced)
        say("Nem értem.")
        ear = "fr"
        assertEquals("hu", say("Alex.")!!.src)
        assertEquals("hu", forced)
    }

    @Test fun whispersEarBeatsTheWords() {
        canChoose = true
        ear = "fr"
        assertEquals("fr", say("Anna, Budapest.")!!.src)
    }

    @Test fun otherLanguagesAreNeverShown() {
        assertNull(say("So you have a fair fee."))
        assertNull(say("А шпактру машик опікав."))
    }

    @Test fun survivesAFailure() {
        texts += "BOOM"
        repeat(25) { engine.feed(FloatArray(CHUNK) { 1f }) }
        engine.flush()
        assertEquals("boom", errors.poll(5, TimeUnit.SECONDS)!!.message)
        assertEquals("fr", say("Merci beaucoup.")!!.src)
    }

    @Test fun newConversationStartsFromSpeakerOne() {
        say("Bonjour.")
        engine.newConversation()
        assertEquals(1, say("Bonjour.")!!.speaker)
    }
}
