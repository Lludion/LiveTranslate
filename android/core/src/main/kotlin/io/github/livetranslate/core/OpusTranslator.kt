package io.github.livetranslate.core

import java.io.File
import java.util.Properties

/** Source sentence (token ids) -> decoding session. Implemented with ONNX Runtime by [OrtMarian]. */
interface Seq2Seq : AutoCloseable {
    fun start(source: IntArray): Decoding
}

/** One translation direction: a folder written by android/models/export_opus.py. */
class OpusTranslator(folder: File, load: (File, MarianConfig) -> Seq2Seq) : AutoCloseable {
    private val config = MarianConfig.read(File(folder, "config.properties"))
    private val spm = SentencePiece(File(folder, "source.spm").readBytes())
    private val pieces: List<String> = File(folder, "vocab.txt").readText().removeSuffix("\n").split("\n")
    private val ids = HashMap<String, Int>(pieces.size * 2).apply { pieces.forEachIndexed { i, p -> put(p, i) } }
    private val model = load(folder, config)

    /** Leftovers of its training texts ("__BAR__", "<", "#"…), which nobody says. */
    private val junk = pieces.indices.filter { it != config.eos && TextFix.isMarkup(pieces[it]) }.toIntArray()

    fun tokenize(text: String): IntArray =
        (spm.encode(text).map { ids[it] ?: config.unk } + config.eos).toIntArray()

    fun detokenize(tokens: IntArray): String =
        SentencePiece.decode(tokens.filter { it != config.unk && it != config.pad }.map { pieces[it] })

    fun generate(source: IntArray, beams: Int): IntArray = model.start(source).use {
        BeamSearch.decode(it, config.start, config.eos, config.pad, beams,
            maxNew = minOf(2 * source.size + 10, config.maxPositions - 1), banned = junk)
    }

    /** Sentence by sentence: the model drops or loops parts of longer inputs. */
    fun translate(text: String, beams: Int): String =
        TextFix.splitSentences(text).joinToString(" ") { sentence ->
            val source = tokenize(sentence).let {
                if (it.size <= MAX_SOURCE) it else it.copyOf(MAX_SOURCE).also { s -> s[MAX_SOURCE - 1] = config.eos }
            }
            TextFix.cleanTranslation(detokenize(generate(source, beams)))
        }

    override fun close() = model.close()

    private companion object {
        const val MAX_SOURCE = 200
    }
}

class MarianConfig(
    val layers: Int, val heads: Int, val headSize: Int, val maxPositions: Int,
    val eos: Int, val pad: Int, val start: Int, val unk: Int,
) {
    companion object {
        fun read(file: File): MarianConfig {
            val p = Properties().apply { file.inputStream().use { load(it) } }
            fun int(key: String) = requireNotNull(p.getProperty(key)) { "$key missing in $file" }.trim().toInt()
            return MarianConfig(int("layers"), int("heads"), int("head_size"), int("max_positions"),
                int("eos"), int("pad"), int("start"), int("unk"))
        }
    }
}
