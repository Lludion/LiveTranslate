package io.github.livetranslate.core

import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/** [language] is "fr" or "hu" when the model could tell. */
class Recognition(val text: String, val language: String?)

/** Speech recognition. */
interface Recognizer : AutoCloseable {
    /** True when the model can be limited to French and Hungarian, and told which one to expect. */
    val canChooseLanguage: Boolean

    /** True for models that invent text on silence (Whisper). */
    val hallucinates: Boolean

    /** [language] imposes "fr" or "hu", if the model can do that. */
    fun transcribe(audio: FloatArray, language: String? = null): Recognition
}

interface Translator : AutoCloseable {
    fun translate(text: String, src: String, tgt: String, beams: Int): String
}

data class Utterance(
    val src: String,
    val tgt: String,
    val text: String,
    val translation: String,
    /** Null for previews. */
    val speaker: Int?,
    val uncertain: Boolean,
    val latencySeconds: Double,
)

interface EngineListener {
    /** Preview of the sentence being spoken. */
    fun onPartial(utterance: Utterance)

    /** Finished sentence, or null when it was dropped as noise. */
    fun onFinal(utterance: Utterance?)

    fun onError(error: Throwable)
}

/**
 * Microphone audio in, translated utterances out. Same pipeline as the desktop Engine:
 * voice detection -> recognition -> speaker -> language -> clean-up -> translation.
 *
 * [feed] and [flush] are called from the audio thread; models run on one worker thread, which also
 * calls the listener.
 */
class Engine(
    vad: (FloatArray) -> Float,
    resetVad: () -> Unit,
    /** Writes the finished sentences. */
    private val recognizer: Recognizer,
    /** Writes the previews while somebody speaks; null = no previews. May be the same as [recognizer]. */
    private val previewer: Recognizer?,
    private val translator: Translator,
    val diarizer: Diarizer,
    private val listener: EngineListener,
    settings: Settings = Settings(),
) : AutoCloseable {
    private class Job(val audio: FloatArray, val final: Boolean, val conversation: Int)

    private val jobs = LinkedBlockingQueue<Job>()

    @Volatile private var conversation = 0
    @Volatile private var closed = false

    private val segmenter = Segmenter(
        vad, resetVad,
        onPartial = { jobs.put(Job(it, false, conversation)) },
        onFinal = { jobs.put(Job(it, true, conversation)) },
    )

    /** Can be changed while listening. */
    @Volatile var settings: Settings = settings
        set(value) {
            field = value
            applySettings()
        }

    init {
        applySettings()
    }

    private fun applySettings() {
        segmenter.settings = settings
        diarizer.threshold = settings.speakerThreshold
        diarizer.minNewSpeaker = settings.newSpeaker
    }

    private val worker = thread(name = "translate") {
        try {
            while (!closed) {
                val job = jobs.take()
                // Previews are optional: skip them when more work is waiting.
                if (closed || job.conversation != conversation || (!job.final && jobs.isNotEmpty())) continue
                try {
                    process(job)
                } catch (e: InterruptedException) {
                    throw e
                } catch (e: Exception) { // one bad sentence must not stop the app
                    listener.onError(e)
                }
            }
        } catch (_: InterruptedException) {
            // closing
        }
    }

    fun feed(chunk: FloatArray) = segmenter.feed(chunk)

    fun flush() = segmenter.flush()

    /** Forgets the speakers and everything still waiting to be translated. */
    fun newConversation() {
        conversation++
        diarizer.reset()
    }

    private fun process(job: Job) {
        val t0 = System.nanoTime()
        val match = if (job.final) diarizer.identify(job.audio) else null
        val model = (if (job.final) recognizer else previewer) ?: return
        val heard = recognize(model, job.audio, match?.let { diarizer.usualLang(it.speaker) }) ?: return emit(job, null)
        val tgt = if (heard.lang == "fr") "hu" else "fr"
        val translation = translator.translate(heard.text, heard.lang, tgt, beams = if (job.final) settings.translationBeams else 1)
        if (job.conversation != conversation) return // cleared meanwhile
        emit(job, Utterance(
            src = heard.lang, tgt = tgt, text = heard.text, translation = translation,
            speaker = match?.let { diarizer.commit(it, heard.lang) },
            uncertain = heard.uncertain,
            latencySeconds = (System.nanoTime() - t0) / 1e9,
        ))
    }

    private class Heard(val text: String, val lang: String, val uncertain: Boolean)

    /** Text and language, or null for noise. [usual] is the language this speaker normally uses, if known. */
    private fun recognize(recognizer: Recognizer, audio: FloatArray, usual: String?): Heard? {
        // Very short sounds say little about the language; there the person is the better clue.
        val assumed = usual.takeIf { recognizer.canChooseLanguage && audio.size < settings.trustEar * SAMPLE_RATE }
        val heard = recognizer.transcribe(audio, assumed)
        val text = TextFix.collapseRepeats(heard.text)
        // A model that cannot be limited to two languages slips into others: that text is worthless.
        if (isNoise(recognizer, text) || !recognizer.canChooseLanguage && LanguageId.isForeign(text)) return null

        val probabilities = LanguageId.probabilities(text)
        val fromText = probabilities.maxByOrNull { it.value }!!
        val told = assumed ?: heard.language
        return when {
            // Whisper judged the sound. Doubt it only when the words clearly say otherwise.
            told != null -> Heard(text, told, uncertain = fromText.key != told && fromText.value >= settings.languageSure)
            fromText.value >= settings.languageSure -> Heard(text, fromText.key, uncertain = false)
            else -> Heard(text, usual ?: fromText.key, uncertain = true)
        }
    }

    private fun isNoise(recognizer: Recognizer, text: String) =
        (if (recognizer.hallucinates) TextFix.isHallucination(text) else TextFix.isEmpty(text)) ||
            TextFix.compressionRatio(text) > settings.maxRepetition

    private fun emit(job: Job, utterance: Utterance?) {
        if (closed || job.conversation != conversation) return
        if (job.final) listener.onFinal(utterance) else utterance?.let(listener::onPartial)
    }

    /** Waits for the sentence in progress, then frees the models. */
    override fun close() {
        closed = true
        worker.interrupt()
        worker.join()
        recognizer.close()
        if (previewer !== recognizer) previewer?.close()
        translator.close()
    }
}
