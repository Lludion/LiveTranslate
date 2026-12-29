package io.github.livetranslate.core

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Tells which language is spoken, by the sound alone. */
interface LanguageDetector : AutoCloseable {
    /** Probability of "fr" and of "hu", adding up to 1. */
    fun detect(audio: FloatArray): Map<String, Double>
}

/** Speech recognition, with the model made for [transcribe]'s language. */
interface Recognizer : AutoCloseable {
    /** [before] is what the same person said just before in the same language, or empty: context for the model. */
    fun transcribe(audio: FloatArray, language: String, before: String, beams: Int): String
}

interface Translator : AutoCloseable {
    fun translate(text: String, src: String, tgt: String, beams: Int): String
}

data class Utterance(
    val src: String,
    val tgt: String,
    val text: String,
    val translation: String,
    val speaker: Int,
    /** The language was not clear from the sound. */
    val uncertain: Boolean,
    val latencySeconds: Double,
)

/** Speech that gave no usable text. */
class Unwritten(val language: String, val certainty: Double)

/** A finished sentence with its sound, to be able to write it again in the other language. */
class Sentence(val utterance: Utterance, val audio: FloatArray)

interface EngineListener {
    fun onSentence(sentence: Sentence)

    /** Something was heard, but no words came out: usually noise. */
    fun onUnwritten(what: Unwritten)

    /** The answer to [Engine.redo]; null when no words came out. */
    fun onRedone(id: Long, utterance: Utterance?)

    /** True while speech is being heard or written down. */
    fun onBusy(busy: Boolean)

    fun onError(error: Throwable)
}

/**
 * Microphone audio in, translated utterances out: voice detection -> speaker -> language -> recognition
 * with that language's model -> clean-up -> translation.
 *
 * [feed] and [flush] are called from the audio thread. Everything else happens on one worker thread,
 * so only one model ever runs at a time; that thread also calls the listener.
 */
class Engine(
    vad: (FloatArray) -> Float,
    resetVad: () -> Unit,
    private val detector: LanguageDetector,
    private val recognizer: Recognizer,
    private val translator: Translator,
    val diarizer: Diarizer,
    private val listener: EngineListener,
    settings: Settings = Settings(),
) : AutoCloseable {
    /** [language] is set when the user chose it; [redo] and [speaker] when a sentence is written again. */
    private class Job(
        val audio: FloatArray, val conversation: Int, val language: String?, val redo: Long? = null, val speaker: Int = 0,
    )

    private val jobs = LinkedBlockingQueue<Job>()

    /** Last sentence of each speaker, by language. */
    private val before = HashMap<Pair<Int, String>, String>()

    @Volatile private var conversation = 0
    @Volatile private var closed = false
    private val pending = AtomicInteger()
    private var speaking = false

    private val segmenter = Segmenter(vad, resetVad, onFinal = {
        add(Job(it, conversation, language))
    })

    /** "fr" or "hu" when everybody speaks that language, null to detect it for every sentence. */
    @Volatile var language: String? = null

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
                try {
                    if (!closed && job.conversation == conversation) process(job)
                } catch (e: InterruptedException) {
                    throw e
                } catch (e: Exception) { // one bad sentence must not stop the app
                    listener.onError(e)
                }
                pending.decrementAndGet()
                reportBusy()
            }
        } catch (_: InterruptedException) {
            // closing
        }
    }

    fun feed(chunk: FloatArray) {
        segmenter.feed(chunk)
        if (segmenter.speaking != speaking) {
            speaking = segmenter.speaking
            reportBusy()
        }
    }

    /** Writes a sentence again, in [language]. */
    fun redo(id: Long, audio: FloatArray, language: String, speaker: Int) =
        add(Job(audio, conversation, language, id, speaker))

    private fun add(job: Job) {
        pending.incrementAndGet()
        jobs.put(job)
        reportBusy()
    }

    fun flush() {
        segmenter.flush()
        speaking = false
        reportBusy()
    }

    private fun reportBusy() = listener.onBusy(speaking || pending.get() > 0)

    /** Forgets the speakers and everything still waiting to be translated. */
    fun newConversation() {
        conversation++
        diarizer.reset()
    }

    private fun process(job: Job) {
        val t0 = System.nanoTime()
        fun seconds() = (System.nanoTime() - t0) / 1e9
        if (job.redo != null) {
            val lang = job.language!!
            val text = recognize(job.audio, lang, "")
            val utterance = if (isNoise(text)) null else
                Utterance(lang, other(lang), text, translate(text, lang), job.speaker, uncertain = false, seconds())
            if (job.conversation != conversation) return
            if (utterance != null) diarizer.correct(job.speaker, other(lang), lang)
            return listener.onRedone(job.redo, utterance)
        }

        val match = diarizer.identify(job.audio)
        val heard = job.language?.let { it to 1.0 } ?: detector.detect(job.audio).maxByOrNull { it.value }!!.toPair()
        val sure = heard.second >= settings.languageSure
        // When the sound is not clear, the language this person usually speaks is the better guess.
        var lang = if (sure) heard.first else diarizer.usualLang(match.speaker) ?: heard.first

        val context = lastWords(before[match.speaker to lang].orEmpty(), settings.contextLength)
        var text = recognize(job.audio, lang, context)
        // Context can make a model repeat it or stop too early: then try without.
        if (context.isNotEmpty() && (isNoise(text) || text in context)) text = recognize(job.audio, lang, "")
        if (isNoise(text) && !sure) { // maybe it was the other language
            val second = recognize(job.audio, other(lang), "")
            if (!isNoise(second)) {
                lang = other(lang)
                text = second
            }
        }
        if (isNoise(text)) {
            if (!closed && job.conversation == conversation) listener.onUnwritten(Unwritten(lang, heard.second))
            return
        }

        val translation = translate(text, lang)
        if (closed || job.conversation != conversation) return // cleared meanwhile
        val speaker = diarizer.commit(match, if (sure) lang else null)
        before[speaker to lang] = text
        listener.onSentence(Sentence(
            Utterance(lang, other(lang), text, translation, speaker, uncertain = !sure, seconds()), job.audio))
    }

    private fun other(lang: String) = if (lang == "fr") "hu" else "fr"

    private fun translate(text: String, lang: String) =
        translator.translate(text, lang, other(lang), settings.translationBeams)

    private fun recognize(audio: FloatArray, lang: String, context: String) =
        TextFix.collapseRepeats(recognizer.transcribe(audio, lang, context, settings.speechBeams))

    /** The end of [text], starting at a whole word. */
    private fun lastWords(text: String, length: Int) =
        if (text.length <= length) text else text.takeLast(length).substringAfter(' ', "")

    private fun isNoise(text: String) =
        TextFix.isHallucination(text) || TextFix.compressionRatio(text) > settings.maxRepetition

    /** Waits for the sentence in progress, then frees the models. */
    override fun close() {
        closed = true
        worker.interrupt()
        worker.join()
        detector.close()
        recognizer.close()
        translator.close()
    }
}
