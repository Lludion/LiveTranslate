package io.github.livetranslate.core

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import kotlin.math.ln

class BeamSearchTest {
    private companion object {
        const val EOS = 0
        const val START = 1
    }

    /** Next-token probabilities depend on the last token only. */
    private class Markov(private val table: Map<Int, Map<Int, Double>>) : Decoding {
        override fun step(tokens: IntArray, parents: IntArray) = Array(tokens.size) { b ->
            FloatArray(6) { t -> ln(table[tokens[b]]?.get(t) ?: 1e-9).toFloat() }
        }

        override fun close() = Unit
    }

    private fun decode(beams: Int, table: Map<Int, Map<Int, Double>>, max: Int = 10) =
        BeamSearch.decode(Markov(table), START, EOS, START, beams, max)

    @Test fun beamsFindTheBetterSentence() {
        val table = mapOf(
            START to mapOf(2 to 0.6, 3 to 0.4),
            2 to mapOf(4 to 0.4, 5 to 0.3, EOS to 0.3), // tempting start, weak continuation
            3 to mapOf(5 to 1.0),
            4 to mapOf(EOS to 1.0),
            5 to mapOf(EOS to 1.0),
        )
        assertArrayEquals(intArrayOf(2, 4), decode(1, table))
        assertArrayEquals(intArrayOf(3, 5), decode(4, table))
    }

    @Test fun bannedTokensAreNeverChosen() {
        val table = mapOf(START to mapOf(2 to 0.9, 3 to 0.1), 2 to mapOf(EOS to 1.0), 3 to mapOf(EOS to 1.0))
        assertArrayEquals(intArrayOf(3), BeamSearch.decode(Markov(table), START, EOS, START, 2, 10, banned = intArrayOf(2)))
    }

    @Test fun repeatedNgramsAreBlocked() {
        // 2 -> 3 -> 2 -> 3 … forever, unless the repetition ban forces the way out.
        val table = mapOf(START to mapOf(2 to 1.0), 2 to mapOf(3 to 0.9, EOS to 0.1), 3 to mapOf(2 to 0.9, EOS to 0.1))
        assertArrayEquals(intArrayOf(2, 3, 2, 3, 2), decode(1, table, max = 50))
    }
}
