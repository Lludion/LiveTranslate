package io.github.livetranslate.core

/** A translation in progress. Implementations keep the decoder cache. */
interface Decoding : AutoCloseable {
    /**
     * Appends one token to every beam and returns the next-token log-probabilities per beam.
     * Beam i continues the previous call's beam `parents[i]`. The arrays returned may be modified.
     */
    fun step(tokens: IntArray, parents: IntArray): Array<FloatArray>
}

/** Beam search giving the same results as Hugging Face `generate(num_beams, no_repeat_ngram_size)`. */
object BeamSearch {
    private class Beam(val tokens: IntArray, val score: Double)

    /** Returns the best token sequence, without the start token and without the end token. */
    fun decode(
        decoding: Decoding, start: Int, eos: Int, pad: Int,
        beams: Int, maxNew: Int, noRepeatNgram: Int = 4,
        /** Tokens that are never chosen. */
        banned: IntArray = IntArray(0),
    ): IntArray {
        var running = listOf(Beam(intArrayOf(start), 0.0))
        var parents = intArrayOf(0)
        var finished = emptyList<Beam>()

        for (length in 1..maxNew) {
            val logProbs = decoding.step(IntArray(running.size) { running[it].tokens.last() }, parents)

            // Best 2 x beams continuations over all beams, best first.
            val top = Top(2 * beams)
            running.forEachIndexed { b, beam ->
                val lp = logProbs[b]
                lp[pad] = Float.NEGATIVE_INFINITY
                for (t in banned) lp[t] = Float.NEGATIVE_INFINITY
                banRepeats(beam.tokens, lp, noRepeatNgram)
                for (t in lp.indices) if (lp[t] != Float.NEGATIVE_INFINITY) top.offer(beam.score + lp[t], b, t)
            }

            val next = ArrayList<Beam>(beams)
            val nextParents = ArrayList<Int>(beams)
            val done = ArrayList(finished)
            for (i in 0 until top.size) {
                val end = top.token[i] == eos || length == maxNew
                if (!end && next.size < beams) {
                    next += Beam(running[top.beam[i]].tokens + top.token[i], top.score[i])
                    nextParents += top.beam[i]
                } else if (end && i < beams) {
                    done += Beam(running[top.beam[i]].tokens + top.token[i], top.score[i] / length)
                }
            }
            finished = done.sortedByDescending { it.score }.take(beams)
            if (next.isEmpty()) break
            running = next
            parents = nextParents.toIntArray()
            if (finished.size == beams && running[0].score / length <= finished.last().score) break
        }

        val best = finished.firstOrNull() ?: running[0]
        return best.tokens.drop(1).filter { it != eos }.toIntArray()
    }

    /** Forbids tokens that would complete an n-gram already present in [tokens]. */
    private fun banRepeats(tokens: IntArray, logProbs: FloatArray, n: Int) {
        val tail = tokens.size - (n - 1)
        if (n <= 0 || tail < 0) return
        for (i in 0 until tail) {
            if ((0 until n - 1).all { tokens[i + it] == tokens[tail + it] }) {
                logProbs[tokens[i + n - 1]] = Float.NEGATIVE_INFINITY
            }
        }
    }

    /** Small sorted list of the best candidates. */
    private class Top(private val capacity: Int) {
        val score = DoubleArray(capacity)
        val beam = IntArray(capacity)
        val token = IntArray(capacity)
        var size = 0

        fun offer(s: Double, b: Int, t: Int) {
            if (size == capacity && s <= score[size - 1]) return
            var i = if (size < capacity) size++ else size - 1
            while (i > 0 && score[i - 1] < s) {
                score[i] = score[i - 1]
                beam[i] = beam[i - 1]
                token[i] = token[i - 1]
                i--
            }
            score[i] = s
            beam[i] = b
            token[i] = t
        }
    }
}
