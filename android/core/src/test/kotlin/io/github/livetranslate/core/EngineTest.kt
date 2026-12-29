package io.github.livetranslate.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class EngineTest {
    private val texts = ArrayDeque<String>()
    private val sentences = LinkedBlockingQueue<Any>()
    private val errors = LinkedBlockingQueue<Throwable>()
    private val asked = mutableListOf<Pair<String, String>>()
    private var hungarian = 0.0

    @Volatile private var busy = false
    private var running = 0

    /** Every fake model goes through here: two at the same time would be noticed. */
    private fun <T> alone(work: () -> T): T {
        check(++running == 1) { "two models at once" }
        try {
            return work()
        } finally {
            running--
        }
    }

    private val detector = object : LanguageDetector {
        override fun detect(audio: FloatArray) = alone { mapOf("fr" to 1 - hungarian, "hu" to hungarian) }
        override fun close() = Unit
    }
    private val recognizer = object : Recognizer {
        override fun transcribe(audio: FloatArray, language: String, before: String, beams: Int): String = alone {
            asked += language to before
            texts.removeFirst().also { check(it != "BOOM") { "boom" } }
        }
        override fun close() = Unit
    }
    private val translator = object : Translator {
        override fun translate(text: String, src: String, tgt: String, beams: Int) = alone { "[$src-$tgt] $text" }
        override fun close() = Unit
    }
    private val listener = object : EngineListener {
        override fun onSentence(sentence: Sentence) { sentences.put(sentence) }
        override fun onUnwritten(what: Unwritten) { sentences.put(what) }
        override fun onRedone(id: Long, utterance: Utterance?) { sentences.put(id to utterance) }
        override fun onBusy(busy: Boolean) { this@EngineTest.busy = busy }
        override fun onError(error: Throwable) { errors.put(error) }
    }
    private val engine = Engine({ it[0] }, {}, detector, recognizer, translator, Diarizer({ floatArrayOf(1f, 0f) }), listener,
        Settings(contextLength = 100))

    @After fun close() = engine.close()

    private fun speak() {
        repeat(25) { engine.feed(FloatArray(CHUNK) { 1f }) }
        engine.flush()
    }

    private fun say(hu: Double, vararg recognised: String): Utterance? {
        hungarian = hu
        texts += recognised
        speak()
        return (sentences.poll(5, TimeUnit.SECONDS)!! as? Sentence)?.utterance
    }

    @Test fun eachLanguageGetsItsModel() {
        assertEquals("[fr-hu] Bonjour, ça va ?", say(0.05, "Bonjour, ça va ?")!!.translation)
        val hu = say(0.99, "Igen, köszönöm.")!!
        assertEquals("hu" to "fr", hu.src to hu.tgt)
        assertEquals(listOf("fr", "hu"), asked.map { it.first })
        assertFalse(hu.uncertain)
    }

    @Test fun dropsNoise() {
        assertNull(say(0.1, "."))
        assertNull(say(0.1, "Sous-titrage Société Radio-Canada"))
    }

    @Test fun unclearLanguageFollowsTheSpeaker() {
        say(0.99, "Igen, köszönöm.")
        say(0.99, "Nem értem.")
        val unclear = say(0.4, "Anna.")!!
        assertEquals("hu", unclear.src)
        assertTrue(unclear.uncertain)
    }

    @Test fun guessesDoNotBecomeAHabit() {
        for (text in listOf("Igen, köszönöm.", "Nem értem.", "Jól van.")) say(0.6, text) // never sure
        assertEquals("fr", say(0.4, "Oui, merci.")!!.src)
    }

    @Test fun triesTheOtherLanguageWhenNothingComesOut() {
        val said = say(0.6, "", "Oui, merci.")!!
        assertEquals("fr", said.src)
        assertEquals(listOf("hu", "fr"), asked.map { it.first })
        assertNull(say(0.99, "")) // sure of the language: just noise
        assertEquals(3, asked.size)
    }

    @Test fun userCanChooseTheLanguage() {
        engine.language = "fr"
        val said = say(0.99, "Oui.")!!
        assertEquals("fr", said.src)
        assertFalse(said.uncertain)
    }

    @Test fun sentencesCanBeWrittenAgain() {
        hungarian = 0.99
        texts += "Vuzet."
        speak()
        val first = sentences.poll(5, TimeUnit.SECONDS) as Sentence
        texts += "Vous êtes là ?"
        engine.redo(7, first.audio, "fr", first.utterance.speaker)
        val (id, again) = sentences.poll(5, TimeUnit.SECONDS) as Pair<*, *>
        assertEquals(7L, id)
        assertEquals("[fr-hu] Vous êtes là ?", (again as Utterance).translation)
    }

    @Test fun internalCodesAreNotText() = assertNull(say(0.0, "<|startoftranscript|><|startoftranscript|>"))

    @Test fun previousWordsAreContext() {
        say(0.0, "On part à huit heures.")
        say(0.0, "D'accord.")
        assertEquals("fr" to "On part à huit heures.", asked.last())
        say(1.0, "Rendben.")
        assertEquals("hu" to "", asked.last())
    }

    @Test fun longContextIsCutAtAWord() {
        engine.settings = Settings(contextLength = 12)
        say(0.0, "On part à huit heures.")
        say(0.0, "D'accord.")
        assertEquals("heures.", asked.last().second)
        engine.settings = Settings(contextLength = 0)
        say(0.0, "Très bien.")
        assertEquals("", asked.last().second)
    }

    @Test fun contextRepeatedByTheModelIsNotTrusted() {
        say(0.0, "On part à huit heures.")
        assertEquals("D'accord.", say(0.0, "On part à huit heures.", "D'accord.")!!.text)
        assertEquals("fr" to "", asked.last())
    }

    @Test fun survivesAFailure() {
        texts += "BOOM"
        speak()
        assertEquals("boom", errors.poll(5, TimeUnit.SECONDS)!!.message)
        assertEquals("fr", say(0.0, "Merci beaucoup.")!!.src)
    }

    @Test fun newConversationStartsFromSpeakerOne() {
        say(0.0, "Bonjour.")
        engine.newConversation()
        assertEquals(1, say(0.0, "Bonjour.")!!.speaker)
    }

    @Test fun showsWhenItIsWorking() {
        repeat(5) { engine.feed(FloatArray(CHUNK) { 1f }) }
        assertTrue(busy)
        say(0.0, "Bonjour.")
        Thread.sleep(50)
        assertFalse(busy)
    }
}
