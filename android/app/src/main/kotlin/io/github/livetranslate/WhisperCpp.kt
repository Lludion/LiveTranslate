package io.github.livetranslate

import io.github.livetranslate.core.SAMPLE_RATE
import java.io.File

/** A Whisper model run by whisper.cpp (see src/main/cpp). Not thread-safe. */
class WhisperCpp(file: File, private val threads: Int) : AutoCloseable {
    private var handle = open(file.path.toByteArray())

    init {
        check(handle != 0L) { "Cannot load ${file.name}" }
    }

    /** [before] is what was said just before, as context for the model; it is not repeated in the result. */
    fun transcribe(audio: FloatArray, language: String, before: String, beams: Int): String {
        val text = transcribe(handle, audio, language.toByteArray(), before.toByteArray(), beams, steps(audio, TEXT_MARGIN), threads)
        return checkNotNull(text) { "Whisper failed" }.decodeToString().trim()
    }

    /** How likely each of [languages] is, from the sound. */
    fun languages(audio: FloatArray, languages: List<String>): Map<String, Double> {
        val codes = Array(languages.size) { languages[it].toByteArray() }
        val p = checkNotNull(languages(handle, audio, codes, steps(audio, LANGUAGE_MARGIN), threads)) { "Whisper failed" }
        return languages.indices.associate { languages[it] to p[it].toDouble() }
    }

    /** Whisper listens to 30 s (1500 steps) whatever it is given. Fewer steps save most of the time. */
    private fun steps(audio: FloatArray, margin: Int) = (audio.size * 50 / SAMPLE_RATE + margin).coerceAtMost(1500)

    override fun close() {
        if (handle != 0L) close(handle)
        handle = 0
    }

    private external fun open(path: ByteArray): Long
    private external fun close(handle: Long)
    private external fun transcribe(
        handle: Long, audio: FloatArray, language: ByteArray, before: ByteArray, beams: Int, steps: Int, threads: Int,
    ): ByteArray?
    private external fun languages(handle: Long, audio: FloatArray, languages: Array<ByteArray>, steps: Int, threads: Int): FloatArray?

    private companion object {
        // Steps (20 ms each) listened to after the end of the speech. With too few, Whisper drops or repeats
        // words: these are the lowest values that lost nothing in tests (docs/ANDROID.md).
        const val TEXT_MARGIN = 256
        const val LANGUAGE_MARGIN = 150

        init {
            System.loadLibrary("daellu")
        }
    }
}
