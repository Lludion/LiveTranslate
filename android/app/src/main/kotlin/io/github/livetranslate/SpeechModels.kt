package io.github.livetranslate

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.OfflineCohereTranscribeModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import io.github.livetranslate.core.Diarizer
import io.github.livetranslate.core.Engine
import io.github.livetranslate.core.EngineListener
import io.github.livetranslate.core.OpusTranslator
import io.github.livetranslate.core.OrtDetector
import io.github.livetranslate.core.OrtMarian
import io.github.livetranslate.core.Recognizer
import io.github.livetranslate.core.SAMPLE_RATE
import io.github.livetranslate.core.Settings
import io.github.livetranslate.core.Translator
import io.github.livetranslate.core.VoiceContext
import java.io.File
import kotlin.random.Random

/** All recent phones have four fast cores (or more); the slow ones would only hold them back. */
private const val THREADS = 4

/** A model run by sherpa-onnx. */
private class SherpaModel(config: OfflineModelConfig) : AutoCloseable {
    private val recognizer = OfflineRecognizer(config = OfflineRecognizerConfig(modelConfig = config))

    fun transcribe(audio: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            // Without some silence at the end, the last words get lost.
            stream.acceptWaveform(audio.copyOf(audio.size + SAMPLE_RATE / 2), SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    override fun close() = recognizer.release()
}

/** Told to write French. It has no way to use context. */
private fun cohere(folder: File) = SherpaModel(OfflineModelConfig(
    cohereTranscribe = OfflineCohereTranscribeModelConfig("$folder/encoder.onnx", "$folder/decoder.onnx", language = "fr"),
    tokens = "$folder/tokens.txt",
    numThreads = THREADS,
))

/** Knows 25 languages and cannot be limited to one. */
private fun parakeet(folder: File) = SherpaModel(OfflineModelConfig(
    transducer = OfflineTransducerModelConfig("$folder/encoder.onnx", "$folder/decoder.onnx", "$folder/joiner.onnx"),
    tokens = "$folder/tokens.txt",
    modelType = "nemo_transducer",
    numThreads = THREADS,
))

/** One model per language, or the same one for both. */
private class ChosenModels(folder: File, choice: SpeechModel.Choice) : Recognizer {
    private val loaded = choice.engines.mapValues { (name, engine) ->
        val files = File(folder, name)
        when (engine) {
            SpeechEngine.COHERE -> cohere(files)
            SpeechEngine.PARAKEET -> parakeet(files)
            SpeechEngine.WHISPER -> WhisperCpp(File(files, "model.bin"), THREADS)
        }
    }
    private val byLanguage = mapOf(
        "fr" to loaded.getValue(choice.french.folder),
        "hu" to loaded.getValue(choice.hungarian.folder),
    )

    override fun transcribe(audio: FloatArray, language: String, before: String, beams: Int) =
        when (val model = byLanguage.getValue(language)) {
            is WhisperCpp -> model.transcribe(audio, language, before, beams)
            else -> (model as SherpaModel).transcribe(audio)
        }

    /**
     * One second of faint noise for each model. It makes them take the memory they need: a phone that has too
     * little shows it now, and the first sentence does not have to wait.
     */
    fun warmUp() {
        val random = Random(0)
        val noise = FloatArray(SAMPLE_RATE) { (random.nextFloat() - 0.5f) * 0.002f }
        for (language in byLanguage.keys) transcribe(noise, language, "", 1)
    }

    override fun close() = loaded.values.forEach { it.close() }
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
    assets: AssetManager, folder: File, choice: SpeechModel.Choice, diarizer: Diarizer, settings: Settings, listener: EngineListener,
) : AutoCloseable {
    private val vad = Vad(
        assetManager = assets,
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(model = "silero_vad_v5.onnx"),
            sampleRate = SAMPLE_RATE,
        ),
    )
    private val voice = VoiceContext(vad::compute, vad::reset)
    private val voices = SpeakerEmbeddingExtractor(
        config = SpeakerEmbeddingExtractorConfig(model = "$folder/campplus.onnx", numThreads = 2),
    )

    private val engine = Engine(
        vad = voice::compute,
        resetVad = voice::reset,
        detector = OrtDetector(File(folder, "detector/model.onnx"), THREADS),
        recognizer = ChosenModels(folder, choice).also { it.warmUp() },
        translator = OpusPair(folder),
        diarizer = diarizer.also { it.embed = ::embed },
        listener = listener,
        settings = settings,
    )

    var settings: Settings by engine::settings

    var language: String? by engine::language

    fun redo(id: Long, audio: FloatArray, language: String, speaker: Int) = engine.redo(id, audio, language, speaker)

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
