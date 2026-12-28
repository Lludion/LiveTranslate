package io.github.livetranslate

import androidx.annotation.StringRes
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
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
import io.github.livetranslate.core.Recognizer
import io.github.livetranslate.core.SAMPLE_RATE
import io.github.livetranslate.core.Settings
import io.github.livetranslate.core.Translator
import java.io.File

/** All recent phones have four fast cores (or more); the slow ones would only hold them back. */
private const val THREADS = 4

/** The speech recognition models to choose from. [folders] are the ones only this model needs. */
enum class SpeechModel(@param:StringRes val title: Int, @param:StringRes val hint: Int, val folders: Set<String>) {
    PARAKEET(R.string.engine_parakeet, R.string.engine_parakeet_text, setOf("parakeet")),
    WHISPER(R.string.engine_whisper, R.string.engine_whisper_text, setOf("whisper"));

    companion object {
        val DEFAULT = PARAKEET
    }
}

/** NVIDIA Parakeet TDT 0.6B v3. Detects the language by itself and cannot be told which one to use. */
private class ParakeetRecognizer(folder: File) : Recognizer {
    override val canForceLanguage = false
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

    override fun transcribe(audio: FloatArray, language: String?): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(audio, SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    override fun close() = recognizer.release()
}

/** OpenAI Whisper large-v3-turbo, choosing between French and Hungarian only. */
private class WhisperRecognizer(folder: File) : Recognizer {
    override val canForceLanguage = true
    override val hallucinates = true

    private val recognizer = OfflineRecognizer(
        config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = "$folder/encoder.onnx",
                    decoder = "$folder/decoder.onnx",
                    language = "",
                ),
                tokens = "$folder/tokens.txt",
                modelType = "whisper",
                numThreads = THREADS,
            ),
        ),
    )

    override fun transcribe(audio: FloatArray, language: String?): String {
        val stream = recognizer.createStream()
        try {
            if (language != null) stream.setOption("language", language)
            else stream.setOption("language_candidates", "fr,hu")
            // The default of 6 cuts off fast speech, Hungarian above all.
            stream.setOption("max_tokens_per_second", "20")
            stream.acceptWaveform(audio, SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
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

    val engine = Engine(
        vad = vad::compute,
        resetVad = vad::reset,
        recognizer = when (model) {
            SpeechModel.PARAKEET -> ParakeetRecognizer(File(folder, "parakeet"))
            SpeechModel.WHISPER -> WhisperRecognizer(File(folder, "whisper"))
        },
        translator = OpusPair(folder),
        diarizer = diarizer.also { it.embed = ::embed },
        listener = listener,
        settings = settings,
    )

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
