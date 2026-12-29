package io.github.livetranslate.core

import kotlin.math.sqrt

/**
 * Online speaker clustering: one voice embedding per utterance, matched by cosine similarity with
 * each known speaker's running centroid. Port of the desktop Diarizer.
 *
 * [identify] only looks; [commit] changes state, so utterances dropped as noise never create or
 * skew a speaker.
 */
class Diarizer(
    /** Turns a voice into numbers; replaced when the models are loaded again. */
    @Volatile var embed: (FloatArray) -> FloatArray,
    @Volatile var threshold: Double = DEFAULT_THRESHOLD,
    @Volatile var minNewSpeaker: Double = 2.0,
) {
    class Match(val speaker: Int?, val similarity: Double?, val embedding: FloatArray, val reliable: Boolean)

    class SavedVoice(val id: Int, val sum: FloatArray, val langs: Map<String, Int>)

    /** All known voices, to continue a conversation later. */
    class Snapshot(val voices: List<SavedVoice>, val nextId: Int)

    private class Voice(val sum: FloatArray) {
        val langs = HashMap<String, Int>()
    }

    private val voices = LinkedHashMap<Int, Voice>()
    private var nextId = 1

    @Synchronized
    fun reset() {
        voices.clear()
        nextId = 1
    }

    @Synchronized
    fun snapshot() = Snapshot(voices.map { (id, v) -> SavedVoice(id, v.sum.copyOf(), v.langs.toMap()) }, nextId)

    @Synchronized
    fun restore(snapshot: Snapshot) {
        voices.clear()
        for (v in snapshot.voices) voices[v.id] = Voice(v.sum.copyOf()).also { it.langs.putAll(v.langs) }
        nextId = snapshot.nextId
    }

    fun identify(audio: FloatArray): Match {
        val e = normalized(embed(audio))
        // Short utterances give noisy embeddings: attach them to the closest speaker, but never
        // create a speaker or update a voice print from them.
        val reliable = audio.size.toDouble() / SAMPLE_RATE >= minNewSpeaker
        synchronized(this) {
            val best = voices.mapValues { (_, v) -> dot(normalized(v.sum), e) }.maxByOrNull { it.value }
            return if (best != null && (best.value >= threshold || !reliable)) {
                Match(best.key, best.value, e, reliable)
            } else {
                Match(null, null, e, reliable)
            }
        }
    }

    /** [lang] is null when the language was only a guess: a guess must not become a habit. */
    @Synchronized
    fun commit(match: Match, lang: String?): Int {
        var id = match.speaker
        val known = id?.let { voices[it] }
        val voice = when {
            known == null -> Voice(match.embedding.copyOf()).also { id = nextId++; voices[id!!] = it }
            else -> known.also { if (match.reliable) add(it.sum, match.embedding) }
        }
        if (lang != null) voice.langs.merge(lang, 1, Int::plus)
        return id!!
    }

    /** The user said that a sentence of [speaker] was in [lang], not in [wrong]. */
    @Synchronized
    fun correct(speaker: Int, wrong: String, lang: String) {
        val langs = voices[speaker]?.langs ?: return
        langs.computeIfPresent(wrong) { _, n -> if (n > 1) n - 1 else null }
        langs.merge(lang, 1, Int::plus)
    }

    /** The language this speaker has used most, once they have spoken at least twice. */
    @Synchronized
    fun usualLang(speaker: Int?): String? {
        val langs = voices[speaker]?.langs ?: return null
        return if (langs.values.sum() >= 2) langs.maxByOrNull { it.value }?.key else null
    }

    @Synchronized
    fun merge(src: Int, dst: Int) {
        if (src == dst) return
        val to = voices[dst] ?: return
        val from = voices.remove(src) ?: return
        add(to.sum, from.sum)
        from.langs.forEach { (l, n) -> to.langs.merge(l, n, Int::plus) }
    }

    companion object {
        /** Calibrated for CAM++ on real speech, see docs/ARCHITECTURE.md. */
        const val DEFAULT_THRESHOLD = 0.70

        private fun dot(a: FloatArray, b: FloatArray): Double {
            var s = 0.0
            for (i in a.indices) s += a[i] * b[i]
            return s
        }

        private fun normalized(a: FloatArray): FloatArray {
            val n = (sqrt(dot(a, a)) + 1e-9).toFloat()
            return FloatArray(a.size) { a[it] / n }
        }

        private fun add(to: FloatArray, other: FloatArray) {
            for (i in to.indices) to[i] += other[i]
        }
    }
}
