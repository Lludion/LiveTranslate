package io.github.livetranslate.core

/**
 * What the user can tune. The defaults are the desktop app's values (docs/ARCHITECTURE.md).
 * Durations are in seconds.
 */
data class Settings(
    /** Speech probability above which a chunk of sound counts as voice. */
    val voiceThreshold: Double = 0.5,
    /** Silence that ends a sentence. */
    val pause: Double = 0.6,
    /** Shorter sounds are ignored. */
    val minSpeech: Double = 0.3,
    /** Longer sentences are cut. */
    val maxSpeech: Double = 12.0,
    /** Sound kept from before the voice was noticed, so that first syllables are not lost. */
    val preRoll: Double = 0.3,
    /** Certainty about the language below which the speaker's usual language is used. */
    val languageSure: Double = 0.8,
    /** Alternatives compared while recognising Hungarian. */
    val speechBeams: Int = 5,
    /** Characters of this person's previous sentence given to the Hungarian model as context. */
    val contextLength: Int = 0,
    /** How repetitive a text may be before it is dropped as a recognition loop. */
    val maxRepetition: Double = 2.4,
    /** Sentences compared while translating. */
    val translationBeams: Int = 4,
    /** Voice similarity needed to recognise a known speaker. */
    val speakerThreshold: Double = Diarizer.DEFAULT_THRESHOLD,
    /** Speech needed before somebody counts as a new speaker. */
    val newSpeaker: Double = 2.0,
)
