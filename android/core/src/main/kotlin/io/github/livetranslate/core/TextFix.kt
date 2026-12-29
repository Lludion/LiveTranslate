package io.github.livetranslate.core

import java.util.zip.Deflater

/** Text clean-up for speech recognition and translation output. Port of desktop/textfix.py. */
object TextFix {
    /** Whisper invents subtitle credits from its training data on noise / near-silence. */
    private val HALLUCINATIONS = listOf(
        "sous-titrage", "sous-titres", "amara.org", "merci d'avoir regardé",
        "köszönöm a figyelmet", "feliratok", "thanks for watching", "subtitles by",
    )

    /** Compression ratio above this = repetition loop (same as openai/whisper). */
    const val COMPRESSION_MAX = 2.4

    // Android's regex engine (ICU) and the JVM's disagree on \b, \w and \s for accented text,
    // so word characters and spaces are spelled out.
    private const val W = "[\\p{L}\\p{N}_]"
    private const val S = "[\\s\\u00A0\\u202F]"
    private const val B = "(?:(?<=$W)(?!$W)|(?<!$W)(?=$W))"

    private val SENTENCE_END = Regex("(?<=[.!?…])$S+")
    private val PHRASE_LOOP = Regex("($B.{4,}?)(?:[\\s,.;]+\\1$B){2,}", RegexOption.IGNORE_CASE)
    private val DIALOGUE_DASH = Regex("^$S*[-–—]$S*")
    private val ALTERNATIVES = Regex("$S+[-–—]$S+")
    private val SPACES = Regex("$S+")

    fun splitSentences(text: String): List<String> = SENTENCE_END.split(text).filter { it.isNotBlank() }

    /** Pieces of code or markup rather than of a sentence. */
    fun isMarkup(piece: String): Boolean = piece.any { it in "_<>#|@{}[]\\^~=*&♪" } || piece.trim('▁') == "BAR"

    fun isEmpty(text: String): Boolean = text.trim(' ', '.', '!', '?', '…').length < 2

    fun isHallucination(text: String): Boolean {
        val t = text.lowercase()
        // "<|": a model that writes its internal codes instead of words.
        return isEmpty(text) || "<|" in t || HALLUCINATIONS.any { it in t }
    }

    fun compressionRatio(text: String): Double {
        val bytes = text.toByteArray()
        if (bytes.isEmpty()) return 0.0
        val deflater = Deflater()
        deflater.setInput(bytes)
        deflater.finish()
        val buf = ByteArray(1024)
        var size = 0
        while (!deflater.finished()) size += deflater.deflate(buf)
        deflater.end()
        return bytes.size.toDouble() / size
    }

    /** "A. A. A. B" -> "A. B" and "x, x, x" -> "x": typical decoding loops. */
    fun collapseRepeats(text: String): String {
        val out = mutableListOf<String>()
        for (s in SENTENCE_END.split(PHRASE_LOOP.replace(text, "$1"))) {
            if (out.isEmpty() || !s.trim().equals(out.last().trim(), ignoreCase = true)) out += s
        }
        return out.joinToString(" ").trim()
    }

    /** Subtitle-trained translators answer short inputs with "- A" or "- A - B" (two alternatives). */
    fun cleanTranslation(text: String): String {
        val t = DIALOGUE_DASH.replaceFirst(text, "")
        val parts = ALTERNATIVES.split(t)
        val alternatives = parts.size > 1 && parts.all {
            it.trim().split(SPACES).size <= 4 && it.trimEnd().lastOrNull() in setOf('.', '!', '?', '…')
        }
        return if (alternatives) parts[0] else t
    }
}
