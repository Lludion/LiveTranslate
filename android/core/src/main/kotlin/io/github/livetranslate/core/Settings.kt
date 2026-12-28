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
    /** Time between previews of the sentence being spoken; 0 = no previews. */
    val previewEvery: Double = 1.0,
    /** Certainty about the language below which the speaker's usual language is used. */
    val languageSure: Double = 0.8,
    /** Whisper: speech shorter than this is taken to be in the speaker's usual language. */
    val trustEar: Double = 1.5,
    /** Whisper: silence added after a sentence. It needs some, but the more there is, the slower it gets. */
    val whisperSilence: Double = 10.0,
    /** How repetitive a text may be before it is dropped as a recognition loop. */
    val maxRepetition: Double = 2.4,
    /** Sentences compared while translating; previews always use 1. */
    val translationBeams: Int = 4,
    /** Voice similarity needed to recognise a known speaker. */
    val speakerThreshold: Double = Diarizer.DEFAULT_THRESHOLD,
    /** Speech needed before somebody counts as a new speaker. */
    val newSpeaker: Double = 2.0,
)
