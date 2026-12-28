package io.github.livetranslate.core

const val SAMPLE_RATE = 16000

/** Samples per voice-detection window (32 ms), fixed by the Silero model. */
const val CHUNK = 512

/**
 * Cuts a 16 kHz stream into utterances. Same rules and defaults as the desktop Segmenter.
 * [vad] returns the speech probability of one chunk; it is stateful, [resetVad] clears it.
 */
class Segmenter(
    private val vad: (FloatArray) -> Float,
    private val resetVad: () -> Unit,
    private val onPartial: (FloatArray) -> Unit,
    private val onFinal: (FloatArray) -> Unit,
    private val threshold: Float = 0.5f,
    minSilence: Double = 0.6,
    minSpeech: Double = 0.3,
    maxSpeech: Double = 12.0,
    partialEvery: Double = 1.0,
    preRoll: Double = 0.3,
) {
    private val silenceChunks = chunks(minSilence)
    private val minSpeechChunks = chunks(minSpeech)
    private val maxChunks = chunks(maxSpeech)
    private val partialChunks = chunks(partialEvery)
    private val preChunks = chunks(preRoll)

    private val pre = ArrayDeque<FloatArray>()
    private val buf = ArrayList<FloatArray>()
    private var silence = 0
    private var sincePartial = 0

    var speaking = false
        private set

    private fun chunks(seconds: Double) = (seconds * SAMPLE_RATE / CHUNK).toInt()

    fun feed(chunk: FloatArray) {
        val p = vad(chunk)
        if (!speaking) {
            pre.addLast(chunk)
            if (pre.size > preChunks) pre.removeFirst()
            if (p >= threshold) {
                speaking = true
                buf.clear()
                buf.addAll(pre)
                pre.clear()
                silence = 0
                sincePartial = 0
            }
            return
        }

        buf += chunk
        sincePartial++
        silence = if (p < threshold - 0.15f) silence + 1 else 0

        val ended = silence >= silenceChunks
        if (ended || buf.size >= maxChunks) {
            emitFinal()
            // On a forced cut (too long) keep listening to the same speaker.
            if (ended) {
                speaking = false
                resetVad()
            }
        } else if (sincePartial >= partialChunks) {
            sincePartial = 0
            onPartial(concat())
        }
    }

    /** The microphone was switched off: finish the sentence in progress instead of losing it. */
    fun flush() {
        if (speaking) emitFinal()
        speaking = false
        pre.clear()
        resetVad()
    }

    private fun emitFinal() {
        if (buf.size - silence >= minSpeechChunks) onFinal(concat())
        buf.clear()
        sincePartial = 0
        silence = 0
    }

    private fun concat(): FloatArray {
        val out = FloatArray(buf.sumOf { it.size })
        var at = 0
        for (c in buf) {
            c.copyInto(out, at)
            at += c.size
        }
        return out
    }
}
