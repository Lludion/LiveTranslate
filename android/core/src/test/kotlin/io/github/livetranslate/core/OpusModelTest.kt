package io.github.livetranslate.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs the real translation models through the same code as the phone and compares with PyTorch.
 * Needs the folder made by android/models/build.sh: LIVETRANSLATE_MODELS=… ./gradlew :core:test
 */
class OpusModelTest {
    private val root = System.getenv("LIVETRANSLATE_MODELS")

    @Test fun frenchToHungarian() = check("fr-hu")

    @Test fun hungarianToFrench() = check("hu-fr")

    private fun check(direction: String) {
        assumeTrue("LIVETRANSLATE_MODELS is not set", root != null)
        val folder = File(root, direction)
        assumeTrue("$folder does not exist", folder.isDirectory)
        OpusTranslator(folder) { f, c -> OrtMarian(f, c, threads = 2) }.use { opus ->
            val scores = File(folder, "reference.tsv").readLines().map { line ->
                val (text, expected, ids) = line.split("\t")
                assertArrayEquals(text, ids.split(" ").map(String::toInt).toIntArray(), opus.tokenize(text))
                val t0 = System.nanoTime()
                val got = opus.detokenize(opus.generate(opus.tokenize(text), beams = 4))
                println("$text\n  expected: $expected\n  got:      $got  (${(System.nanoTime() - t0) / 1_000_000} ms)")
                similarity(expected, got)
            }
            println("$direction: ${"%.2f".format(scores.average())} average word overlap with PyTorch")
            // The phone models are int8: small wording differences are expected, nonsense is not.
            assertTrue("average similarity ${scores.average()}", scores.average() > 0.6)
        }
    }

    private fun similarity(a: String, b: String): Double {
        val x = a.lowercase().split(Regex("\\P{L}+")).filter { it.isNotEmpty() }.toSet()
        val y = b.lowercase().split(Regex("\\P{L}+")).filter { it.isNotEmpty() }.toSet()
        return 2.0 * (x intersect y).size / (x.size + y.size).coerceAtLeast(1)
    }
}
