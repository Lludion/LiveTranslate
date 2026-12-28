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
        val text = transcribe(handle, audio, language.toByteArray(), before.toByteArray(), beams, steps(audio), threads)
        return checkNotNull(text) { "Whisper failed" }.decodeToString().trim()
    }

    /** Whisper listens to 30 s (1500 steps) whatever it is given. Fewer steps save most of the time. */
    private fun steps(audio: FloatArray) = (audio.size * 50 / SAMPLE_RATE + MARGIN).coerceAtMost(1500)

    override fun close() {
        if (handle != 0L) close(handle)
        handle = 0
    }

    private external fun open(path: ByteArray): Long
    private external fun close(handle: Long)
    private external fun transcribe(
        handle: Long, audio: FloatArray, language: ByteArray, before: ByteArray, beams: Int, steps: Int, threads: Int,
    ): ByteArray?

    private companion object {
        // Steps (20 ms each) listened to after the end of the speech. With too few, Whisper drops or repeats
        // words: this value lost nothing in tests (docs/ANDROID.md).
        const val MARGIN = 100

        init {
            System.loadLibrary("daellu")
        }
    }
}
