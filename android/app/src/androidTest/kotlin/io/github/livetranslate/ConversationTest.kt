package io.github.livetranslate

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.livetranslate.core.Diarizer
import io.github.livetranslate.core.Utterance
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ConversationTest {
    private val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "conversation-test.json")

    @Test fun survivesARestart() {
        val said = Utterance("hu", "fr", "Igen, \"köszönöm\".", "Oui, merci.", 2, uncertain = true, latencySeconds = 0.5)
        val print = floatArrayOf(0.1f, -2.5f, 3e-7f)
        val voices = Diarizer.Snapshot(listOf(Diarizer.SavedVoice(2, print, mapOf("hu" to 3))), nextId = 3)
        ConversationStore(file).save(Conversation(listOf(Message(7, said, 2)), mapOf(2 to "Éva"), listOf(2), voices))

        val back = ConversationStore(file).load()!!
        assertEquals(said, back.messages.single().utterance)
        assertEquals(mapOf(2 to "Éva"), back.names)
        assertEquals(listOf(2), back.speakers)
        assertEquals(3, back.voices.nextId)
        assertArrayEquals(print, back.voices.voices.single().sum, 0f)
        assertEquals(mapOf("hu" to 3), back.voices.voices.single().langs)

        ConversationStore(file).save(Conversation(emptyList(), emptyMap(), emptyList(), Diarizer.Snapshot(emptyList(), 1)))
        assertNull(ConversationStore(file).load())
    }

    @Test fun damagedFileIsIgnored() {
        file.writeText("{\"messages\": [")
        assertNull(ConversationStore(file).load())
        file.delete()
    }
}
