package io.github.livetranslate.core

const val SAMPLE_RATE = 16000

/** Samples per voice-detection window (32 ms), fixed by the Silero model. */
const val CHUNK = 512

/**
 * Cuts a 16 kHz stream into utterances, with the same rules as the desktop Segmenter.
 * [settings] may change at any time.
 * [vad] returns the speech probability of one chunk; it is stateful, [resetVad] clears it.
 */
class Segmenter(
    private val vad: (FloatArray) -> Float,
    private val resetVad: () -> Unit,
    private val onPartial: (FloatArray) -> Unit,
    private val onFinal: (FloatArray) -> Unit,
    @Volatile var settings: Settings = Settings(),
) {
    private val pre = ArrayDeque<FloatArray>()
    private val buf = ArrayList<FloatArray>()
    private var silence = 0
    private var sincePartial = 0

    var speaking = false
        private set

    private fun chunks(seconds: Double) = (seconds * SAMPLE_RATE / CHUNK).toInt()

    fun feed(chunk: FloatArray) {
        val s = settings
        val p = vad(chunk)
        if (!speaking) {
            pre.addLast(chunk)
            while (pre.size > maxOf(1, chunks(s.preRoll))) pre.removeFirst()
            if (p >= s.voiceThreshold) {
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
        silence = if (p < s.voiceThreshold - 0.15) silence + 1 else 0

        val ended = silence >= chunks(s.pause)
        if (ended || buf.size >= chunks(s.maxSpeech)) {
            emitFinal()
            // On a forced cut (too long) keep listening to the same speaker.
            if (ended) {
                speaking = false
                resetVad()
            }
        } else if (s.previewEvery > 0 && sincePartial >= chunks(s.previewEvery)) {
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
        if (buf.size - silence >= chunks(settings.minSpeech)) onFinal(concat())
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
