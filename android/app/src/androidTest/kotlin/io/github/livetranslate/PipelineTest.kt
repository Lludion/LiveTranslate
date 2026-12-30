package io.github.livetranslate

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.livetranslate.core.CHUNK
import io.github.livetranslate.core.Diarizer
import io.github.livetranslate.core.EngineListener
import io.github.livetranslate.core.Sentence
import io.github.livetranslate.core.Settings
import io.github.livetranslate.core.Unwritten
import io.github.livetranslate.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Feeds real recordings through the complete app pipeline on a device:
 *
 *     adb push out/models /data/local/tmp/models      (plus fr.wav, hu.wav: 16 kHz mono 16-bit)
 *     ./gradlew :app:connectedDebugAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class PipelineTest {
    private val folder = File("/data/local/tmp/models")

    @Test fun understandsBothLanguages() {
        assumeTrue("no models on this device", File(folder, "fr.wav").canRead())
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val events = LinkedBlockingQueue<Any>()
        val listener = object : EngineListener {
            override fun onBusy(busy: Boolean) = Unit
            override fun onSentence(sentence: Sentence) { events.put(sentence.utterance) }
            override fun onUnwritten(what: Unwritten) { events.put("dropped") }
            override fun onRedone(id: Long, utterance: Utterance?) = Unit
            override fun onError(error: Throwable) { events.put(error) }
        }
        LoadedEngine(assets, folder, SpeechModel.DEFAULTS, Diarizer({ error("replaced") }), Settings(), listener).use { loaded ->
            for (lang in listOf("fr", "hu")) {
                val audio = readWav(File(folder, "$lang.wav"))
                for (i in 0..audio.size - CHUNK step CHUNK) loaded.feed(audio.copyOfRange(i, i + CHUNK))
                loaded.flush()
                val heard = mutableListOf<Utterance>()
                while (true) {
                    val event = events.poll(if (heard.isEmpty()) 180 else 40, TimeUnit.SECONDS) ?: break
                    if (event is Throwable) throw AssertionError("engine error", event)
                    if (event is Utterance) heard += event
                }
                println("RESULT $lang (${audio.size / 16000} s of speech)")
                heard.forEach { println("RESULT   #${it.speaker} ${it.src} ${it.latencySeconds} s: ${it.text}  =>  ${it.translation}") }
                assertTrue("nothing recognised", heard.isNotEmpty())
                assertEquals(lang, heard.maxBy { it.text.length }.src)
                assertTrue(heard.all { it.translation.isNotBlank() })
            }
        }
    }

    private fun readWav(file: File): FloatArray {
        val bytes = file.readBytes()
        val data = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return FloatArray(data.remaining()) { data.get(it) / 32768f }
    }
}
