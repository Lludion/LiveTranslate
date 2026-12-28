package io.github.livetranslate

import com.k2fsa.sherpa.onnx.OfflineCohereTranscribeModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import io.github.livetranslate.core.Diarizer
import io.github.livetranslate.core.Engine
import io.github.livetranslate.core.EngineListener
import io.github.livetranslate.core.LanguageDetector
import io.github.livetranslate.core.OpusTranslator
import io.github.livetranslate.core.OrtMarian
import io.github.livetranslate.core.Recognizer
import io.github.livetranslate.core.SAMPLE_RATE
import io.github.livetranslate.core.Settings
import io.github.livetranslate.core.Translator
import java.io.File

/** All recent phones have four fast cores (or more); the slow ones would only hold them back. */
private const val THREADS = 4

/** Whisper base, only asked "French or Hungarian?". */
private class EarDetector(file: File) : LanguageDetector {
    private val whisper = WhisperCpp(file, THREADS)

    override fun detect(audio: FloatArray) = whisper.languages(audio, listOf("fr", "hu"))

    override fun close() = whisper.close()
}

/** Cohere Transcribe 2 Nano, told to write French. It has no way to use context. */
private class FrenchModel(folder: File) {
    private val recognizer = OfflineRecognizer(
        config = OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                cohereTranscribe = OfflineCohereTranscribeModelConfig(
                    encoder = "$folder/encoder.onnx",
                    decoder = "$folder/decoder.onnx",
                    language = "fr",
                ),
                tokens = "$folder/tokens.txt",
                numThreads = THREADS,
            ),
        ),
    )

    fun transcribe(audio: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(audio, SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    fun close() = recognizer.release()
}

/** One model per language: neither can slip into another one. */
private class TwoModels(folder: File) : Recognizer {
    private val french = FrenchModel(File(folder, "cohere"))
    private val hungarian = WhisperCpp(File(folder, "whisper-hu/model.bin"), THREADS)

    override fun transcribe(audio: FloatArray, language: String, before: String, beams: Int) =
        if (language == "fr") french.transcribe(audio) else hungarian.transcribe(audio, language, before, beams)

    override fun close() {
        french.close()
        hungarian.close()
    }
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
    folder: File, diarizer: Diarizer, settings: Settings, listener: EngineListener,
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

    private val engine = Engine(
        vad = vad::compute,
        resetVad = vad::reset,
        detector = EarDetector(File(folder, "detector/model.bin")),
        recognizer = TwoModels(folder),
        translator = OpusPair(folder),
        diarizer = diarizer.also { it.embed = ::embed },
        listener = listener,
        settings = settings,
    )

    var settings: Settings by engine::settings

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
