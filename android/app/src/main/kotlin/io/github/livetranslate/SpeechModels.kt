package io.github.livetranslate

import androidx.annotation.StringRes
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import io.github.livetranslate.core.Diarizer
import io.github.livetranslate.core.Engine
import io.github.livetranslate.core.EngineListener
import io.github.livetranslate.core.OpusTranslator
import io.github.livetranslate.core.OrtMarian
import io.github.livetranslate.core.Recognition
import io.github.livetranslate.core.Recognizer
import io.github.livetranslate.core.SAMPLE_RATE
import io.github.livetranslate.core.Settings
import io.github.livetranslate.core.Translator
import java.io.File

/** All recent phones have four fast cores (or more); the slow ones would only hold them back. */
private const val THREADS = 4

/** The choices for speech recognition. [folders] are the files needed on top of the common ones. */
enum class SpeechModel(@param:StringRes val title: Int, @param:StringRes val hint: Int, val folders: Set<String>) {
    /** Whisper writes the sentences, Parakeet the previews. */
    WHISPER(R.string.engine_whisper, R.string.engine_whisper_text, setOf("whisper", "parakeet")),
    PARAKEET(R.string.engine_parakeet, R.string.engine_parakeet_text, setOf("parakeet"));

    companion object {
        val DEFAULT = WHISPER
    }
}

private fun OfflineRecognizer.recognize(audio: FloatArray, options: Map<String, String> = emptyMap()): OfflineRecognizerResult {
    val stream = createStream()
    try {
        options.forEach { (key, value) -> stream.setOption(key, value) }
        stream.acceptWaveform(audio, SAMPLE_RATE)
        decode(stream)
        return getResult(stream)
    } finally {
        stream.release()
    }
}

/**
 * NVIDIA Parakeet TDT 0.6B v3: fast, but it picks one of 25 languages by itself and cannot be limited
 * to two. (Playing it a recording in the right language first was tried: no better.)
 */
private class ParakeetRecognizer(folder: File) : Recognizer {
    override val canChooseLanguage = false
    override val hallucinates = false

    private val recognizer = OfflineRecognizer(
        config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = "$folder/encoder.onnx",
                    decoder = "$folder/decoder.onnx",
                    joiner = "$folder/joiner.onnx",
                ),
                tokens = "$folder/tokens.txt",
                modelType = "nemo_transducer",
                numThreads = THREADS,
            ),
        ),
    )

    override fun transcribe(audio: FloatArray, language: String?) = Recognition(recognizer.recognize(audio).text.trim(), null)

    override fun close() = recognizer.release()
}

/** OpenAI Whisper large-v3-turbo, choosing between French and Hungarian only. */
private class WhisperRecognizer(folder: File, silence: Double) : Recognizer {
    override val canChooseLanguage = true
    override val hallucinates = true

    private val config = OfflineRecognizerConfig(
        modelConfig = OfflineModelConfig(
            whisper = OfflineWhisperModelConfig(
                encoder = "$folder/encoder.onnx",
                decoder = "$folder/decoder.onnx",
                language = "",
                tailPaddings = frames(silence),
            ),
            tokens = "$folder/tokens.txt",
            modelType = "whisper",
            numThreads = THREADS,
        ),
    )
    private val recognizer = OfflineRecognizer(config = config)

    /** Seconds of silence added after the speech; used from the next sentence on. */
    @Volatile var silence = silence

    private fun frames(seconds: Double) = (seconds * 100).toInt()

    override fun transcribe(audio: FloatArray, language: String?): Recognition {
        val whisper = config.modelConfig.whisper
        if (whisper.tailPaddings != frames(silence)) {
            whisper.tailPaddings = frames(silence)
            recognizer.setConfig(config)
        }
        val result = recognizer.recognize(audio, mapOf(
            if (language != null) "language" to language else "language_candidates" to "fr,hu",
            // The library's default of 6 cuts off fast speech, Hungarian above all.
            "max_tokens_per_second" to "20",
        ))
        return Recognition(result.text.trim(), result.lang.trim('<', '|', '>').takeIf { it == "fr" || it == "hu" })
    }

    override fun close() = recognizer.release()
}

private class OpusPair(folder: File) : Translator {
    private val directions = mapOf("fr" to "fr-hu", "hu" to "hu-fr").mapValues { (_, name) ->
        OpusTranslator(File(folder, name)) { f, config -> OrtMarian(f, config, THREADS) }
    }

    override fun translate(text: String, src: String, tgt: String, beams: Int) =
        directions.getValue(src).translate(text, beams)

    override fun close() = directions.values.forEach { it.close() }
}

/** An [Engine] together with the native models it needs. Loading takes a few seconds. */
class LoadedEngine(
    folder: File, model: SpeechModel, diarizer: Diarizer, settings: Settings, listener: EngineListener,
) : AutoCloseable {
    private val vad = Vad(
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(model = "$folder/silero_vad.onnx"),
            sampleRate = SAMPLE_RATE,
        ),
    )
    private val voices = SpeakerEmbeddingExtractor(
        config = SpeakerEmbeddingExtractorConfig(model = "$folder/campplus.onnx", numThreads = 2),
    )

    private val parakeet = ParakeetRecognizer(File(folder, "parakeet"))
    private val whisper =
        if (model == SpeechModel.WHISPER) WhisperRecognizer(File(folder, "whisper"), settings.whisperSilence) else null

    private val engine = Engine(
        vad = vad::compute,
        resetVad = vad::reset,
        recognizer = whisper ?: parakeet,
        previewer = parakeet,
        translator = OpusPair(folder),
        diarizer = diarizer.also { it.embed = ::embed },
        listener = listener,
        settings = settings,
    )

    var settings: Settings
        get() = engine.settings
        set(value) {
            engine.settings = value
            whisper?.silence = value.whisperSilence
        }

    fun feed(chunk: FloatArray) = engine.feed(chunk)

    fun flush() = engine.flush()

    fun newConversation() = engine.newConversation()

    private fun embed(audio: FloatArray): FloatArray {
        val stream = voices.createStream()
        try {
            stream.acceptWaveform(audio, SAMPLE_RATE)
            stream.inputFinished()
            return voices.compute(stream)
        } finally {
            stream.release()
        }
    }

    override fun close() {
        engine.close()
        voices.release()
        vad.release()
    }
}
