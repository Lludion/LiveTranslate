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
import io.github.livetranslate.core.Recognizer
import io.github.livetranslate.core.SAMPLE_RATE
import io.github.livetranslate.core.Settings
import io.github.livetranslate.core.Translator
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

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

/**
 * NVIDIA Parakeet TDT 0.6B v3. It detects the language by itself, among 25, and has no setting for it.
 * To impose one, a recording in that language is played first: the model settles on it and stays
 * there. The text of that recording is then cut off, using the time of each word.
 */
private class ParakeetRecognizer(folder: File, private val primers: Map<String, FloatArray>) : Recognizer {
    override val canForceLanguage = true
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
        if (language == null) return decode(audio).text.trim()
        val primer = primers.getValue(language)
        val gain = peak(audio) / peak(primer)
        val gap = SAMPLE_RATE / 2
        val both = FloatArray(primer.size + gap + audio.size)
        for (i in primer.indices) both[i] = primer[i] * gain
        audio.copyInto(both, primer.size + gap)
        val result = decode(both)
        val start = (primer.size + gap / 2f) / SAMPLE_RATE
        return result.tokens.filterIndexed { i, _ -> result.timestamps[i] >= start }.joinToString("").trim()
    }

    private fun decode(audio: FloatArray): OfflineRecognizerResult {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(audio, SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream)
        } finally {
            stream.release()
        }
    }

    private fun peak(audio: FloatArray) = audio.maxOf { abs(it) }.coerceAtLeast(1e-4f)

    override fun close() = recognizer.release()
}

/** OpenAI Whisper, choosing between French and Hungarian only. */
private class WhisperRecognizer(folder: File, private val tokensPerSecond: Int = 20) : Recognizer {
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

    override fun transcribe(audio: FloatArray, language: String?) = decode(audio, language).text.trim()

    /** "fr" or "hu", by the sound. */
    fun language(audio: FloatArray): String? = decode(audio, null).lang.trim('<', '|', '>').takeIf { it == "fr" || it == "hu" }

    private fun decode(audio: FloatArray, language: String?): OfflineRecognizerResult {
        val stream = recognizer.createStream()
        try {
            if (language != null) stream.setOption("language", language)
            else stream.setOption("language_candidates", "fr,hu")
            // The library's default of 6 cuts off fast speech, Hungarian above all.
            stream.setOption("max_tokens_per_second", "$tokensPerSecond")
            stream.acceptWaveform(audio, SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream)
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

    /** A small Whisper that only has to tell French from Hungarian: its text is not used. */
    private val ear = WhisperRecognizer(File(folder, "language"), tokensPerSecond = 1)

    val engine = Engine(
        vad = vad::compute,
        resetVad = vad::reset,
        recognizer = when (model) {
            SpeechModel.PARAKEET -> ParakeetRecognizer(
                File(folder, "parakeet"),
                primers = listOf("fr", "hu").associateWith { readWav(File(folder, "language/$it.wav")) },
            )
            SpeechModel.WHISPER -> WhisperRecognizer(File(folder, "whisper"))
        },
        translator = OpusPair(folder),
        diarizer = diarizer.also { it.embed = ::embed },
        languageByEar = ear::language,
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
        ear.close()
        voices.release()
        vad.release()
    }
}

/** 16-bit mono recording with a plain 44-byte header. */
internal fun readWav(file: File): FloatArray {
    val bytes = file.readBytes()
    val data = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    return FloatArray(data.remaining()) { data.get(it) / 32768f }
}
