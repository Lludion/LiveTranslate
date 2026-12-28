package io.github.livetranslate.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads a SentencePiece unigram model (.spm) and splits text exactly like the reference library. */
class SentencePiece(model: ByteArray) {
    private val scores = HashMap<String, Float>()
    private val maxPiece: Int
    private val unkScore: Float
    private var charsMap: CharsMap? = null
    private var dummyPrefix = true
    private var trimSpaces = true

    init {
        Proto(model).forEachField { field, value ->
            when (field) {
                1 -> { // SentencePiece { piece = 1, score = 2, type = 3 }
                    var piece = ""
                    var score = 0f
                    var type = NORMAL
                    (value as Proto).forEachField { f, v ->
                        when (f) {
                            1 -> piece = (v as Proto).string()
                            2 -> score = Float.fromBits((v as Long).toInt())
                            3 -> type = (v as Long).toInt()
                        }
                    }
                    if (type == NORMAL || type == USER_DEFINED) scores[piece] = score
                }
                2 -> (value as Proto).forEachField { f, v -> // TrainerSpec
                    require(f != 3 || v == 1L) { "Only unigram SentencePiece models are supported" }
                }
                3 -> (value as Proto).forEachField { f, v -> // NormalizerSpec
                    when (f) {
                        2 -> (v as Proto).bytes().takeIf { it.isNotEmpty() }?.let { charsMap = CharsMap(it) }
                        3 -> dummyPrefix = v != 0L
                        4 -> trimSpaces = v != 0L
                    }
                }
            }
        }
        require(scores.isNotEmpty()) { "Not a SentencePiece model" }
        maxPiece = scores.keys.maxOf { it.length }
        unkScore = scores.values.min() - 10f
    }

    /** Most probable segmentation (Viterbi). Runs of unknown characters come back as one piece. */
    fun encode(text: String): List<String> {
        val s = normalize(text)
        if (s.isEmpty()) return emptyList()
        val best = FloatArray(s.length + 1) { Float.NEGATIVE_INFINITY }
        val from = IntArray(s.length + 1)
        val unknown = BooleanArray(s.length + 1)
        best[0] = 0f
        var i = 0
        while (i < s.length) {
            val charEnd = i + Character.charCount(s.codePointAt(i))
            var single = false
            for (end in charEnd..minOf(s.length, i + maxPiece)) {
                val score = scores[s.substring(i, end)] ?: continue
                if (end == charEnd) single = true
                if (best[i] + score > best[end]) {
                    best[end] = best[i] + score
                    from[end] = i
                    unknown[end] = false
                }
            }
            if (!single && best[i] + unkScore > best[charEnd]) {
                best[charEnd] = best[i] + unkScore
                from[charEnd] = i
                unknown[charEnd] = true
            }
            i = charEnd
        }
        val out = ArrayDeque<String>()
        var end = s.length
        var lastUnknown = false
        while (end > 0) {
            val piece = s.substring(from[end], end)
            if (unknown[end] && lastUnknown) out[0] = piece + out[0] else out.addFirst(piece)
            lastUnknown = unknown[end]
            end = from[end]
        }
        return out
    }

    internal fun normalize(text: String): String {
        val mapped = charsMap?.apply(text) ?: text
        val words = if (trimSpaces) mapped.split(' ').filter { it.isNotEmpty() }.joinToString(" ") else mapped
        if (words.isEmpty()) return ""
        return ((if (dummyPrefix) " " else "") + words).replace(' ', SPACE)
    }

    /** The model's own Unicode clean-up table: a double-array trie of replacements. */
    private class CharsMap(blob: ByteArray) {
        private val trie: IntArray
        private val strings: ByteArray

        init {
            val buf = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
            val size = buf.int
            trie = IntArray(size / 4) { buf.int }
            strings = blob.copyOfRange(4 + size, blob.size)
        }

        fun apply(text: String): String {
            val input = text.toByteArray()
            val out = java.io.ByteArrayOutputStream(input.size)
            var i = 0
            while (i < input.size) {
                var length = 0
                var value = 0
                var node = offset(trie[0])
                for (j in i until input.size) {
                    val b = input[j].toInt() and 0xFF
                    if (b == 0) break
                    node = node xor b
                    if (node >= trie.size) break
                    val unit = trie[node]
                    if (unit and (Int.MIN_VALUE or 0xFF) != b) break
                    node = node xor offset(unit)
                    if ((unit ushr 8) and 1 == 1) {
                        length = j - i + 1
                        value = trie[node] and Int.MAX_VALUE
                    }
                }
                if (length > 0) {
                    var e = value
                    while (strings[e] != 0.toByte()) e++
                    out.write(strings, value, e - value)
                } else {
                    val lead = input[i].toInt() and 0xFF
                    length = minOf(input.size - i, if (lead < 0x80) 1 else if (lead < 0xE0) 2 else if (lead < 0xF0) 3 else 4)
                    out.write(input, i, length)
                }
                i += length
            }
            return out.toByteArray().decodeToString()
        }

        private fun offset(unit: Int) = (unit ushr 10) shl ((unit and (1 shl 9)) ushr 6)
    }

    /** Just enough protobuf: length-delimited fields come out as Proto, the others as Long. */
    private class Proto(private val data: ByteArray, private var at: Int = 0, private val end: Int = data.size) {
        fun bytes() = data.copyOfRange(at, end)
        fun string() = data.decodeToString(at, end)

        fun forEachField(action: (Int, Any) -> Unit) {
            while (at < end) {
                val key = varint().toInt()
                val value: Any = when (key and 7) {
                    0 -> varint()
                    1 -> fixed(8)
                    2 -> {
                        val n = varint().toInt()
                        Proto(data, at, at + n).also { at += n }
                    }
                    5 -> fixed(4)
                    else -> error("Damaged SentencePiece model")
                }
                action(key ushr 3, value)
            }
        }

        private fun varint(): Long {
            var r = 0L
            var shift = 0
            while (true) {
                val b = data[at++].toInt()
                r = r or ((b and 0x7F).toLong() shl shift)
                if (b >= 0) return r
                shift += 7
            }
        }

        private fun fixed(n: Int): Long {
            var r = 0L
            for (i in 0 until n) r = r or ((data[at++].toLong() and 0xFF) shl (8 * i))
            return r
        }
    }

    companion object {
        /** "▁", SentencePiece's visible space. */
        const val SPACE = '\u2581'
        private const val NORMAL = 1
        private const val USER_DEFINED = 4

        fun decode(pieces: List<String>): String = pieces.joinToString("").replace(SPACE, ' ').trim()
    }
}
