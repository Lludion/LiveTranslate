package io.github.livetranslate

import androidx.annotation.StringRes

/** The program that runs a speech model, and the files it expects. */
enum class SpeechEngine { COHERE, PARAKEET, WHISPER }

/**
 * A speech recognition model the user can choose. [folder] is its place on the phone and in the lists of files.
 * To offer another one: add its files to assets/direct-models.json (or publish them with android/models/build.sh),
 * then add it here. Check its text on the Pixel 6's kind of processor first: see docs/ANDROID.md.
 */
enum class SpeechModel(
    /** The language it writes. */
    val language: String,
    val folder: String,
    val engine: SpeechEngine,
    @param:StringRes val title: Int,
    @param:StringRes val hint: Int,
) {
    COHERE_NANO("fr", "cohere-nano", SpeechEngine.COHERE, R.string.model_cohere_nano, R.string.model_cohere_nano_hint),
    COHERE_2("fr", "cohere-2", SpeechEngine.COHERE, R.string.model_cohere_2, R.string.model_cohere_2_hint),
    COHERE_1("fr", "cohere-1", SpeechEngine.COHERE, R.string.model_cohere_1, R.string.model_cohere_1_hint),
    PARAKEET_ULTRA("fr", "parakeet-ultra", SpeechEngine.PARAKEET, R.string.model_parakeet_ultra, R.string.model_parakeet_ultra_hint),
    WHISPER_TURBO("fr", "whisper-turbo", SpeechEngine.WHISPER, R.string.model_whisper_turbo, R.string.model_whisper_turbo_hint),
    PARAKEET_FR("fr", "parakeet", SpeechEngine.PARAKEET, R.string.model_parakeet, R.string.model_parakeet_hint),
    WHISPER_SMALL("hu", "whisper-hu-small", SpeechEngine.WHISPER, R.string.model_whisper_small, R.string.model_whisper_small_hint),
    WHISPER_LARGE("hu", "whisper-hu", SpeechEngine.WHISPER, R.string.model_whisper_large, R.string.model_whisper_large_hint),
    PARAKEET_HU("hu", "parakeet", SpeechEngine.PARAKEET, R.string.model_parakeet, R.string.model_parakeet_hint);

    companion object {
        /** The first of each language is the default. */
        val DEFAULTS = Choice(COHERE_NANO, WHISPER_SMALL)

        fun of(language: String) = entries.filter { it.language == language }
    }

    /** The models in use, one per language. */
    data class Choice(val french: SpeechModel, val hungarian: SpeechModel) {
        val folders get() = setOf(french.folder, hungarian.folder)

        val engines get() = listOf(french, hungarian).associate { it.folder to it.engine }

        fun with(model: SpeechModel) = if (model.language == "fr") copy(french = model) else copy(hungarian = model)
    }
}

/** A model that is always used, without [files] when it is part of the app: there is nothing to choose, but the user should know about it. */
enum class FixedModel(val files: List<String>, @param:StringRes val job: Int, @param:StringRes val title: Int) {
    DETECTOR(listOf("detector"), R.string.job_detector, R.string.model_detector),
    TRANSLATION(listOf("fr-hu", "hu-fr"), R.string.job_translation, R.string.model_opus),
    VOICES(listOf("campplus.onnx"), R.string.job_voices, R.string.model_campplus),
    SPEECH(emptyList(), R.string.job_speech, R.string.model_silero),
}
