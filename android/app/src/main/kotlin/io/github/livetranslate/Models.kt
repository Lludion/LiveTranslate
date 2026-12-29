package io.github.livetranslate

import androidx.annotation.StringRes

/**
 * A speech recognition model the user can choose. [folder] is its place on the phone and in the release.
 * To offer another one: publish its files (android/models/build.sh), add it here and to [LoadedEngine].
 */
enum class SpeechModel(
    /** The language it writes. */
    val language: String,
    val folder: String,
    @param:StringRes val title: Int,
    @param:StringRes val hint: Int,
) {
    COHERE_NANO("fr", "cohere-nano", R.string.model_cohere_nano, R.string.model_cohere_nano_hint),
    PARAKEET_FR("fr", "parakeet", R.string.model_parakeet, R.string.model_parakeet_hint),
    WHISPER_SMALL("hu", "whisper-hu-small", R.string.model_whisper_small, R.string.model_whisper_small_hint),
    WHISPER_LARGE("hu", "whisper-hu", R.string.model_whisper_large, R.string.model_whisper_large_hint),
    PARAKEET_HU("hu", "parakeet", R.string.model_parakeet, R.string.model_parakeet_hint);

    companion object {
        /** The first of each language is the default. */
        val DEFAULTS = Choice(COHERE_NANO, WHISPER_SMALL)

        fun of(language: String) = entries.filter { it.language == language }
    }

    /** The models in use, one per language. */
    data class Choice(val french: SpeechModel, val hungarian: SpeechModel) {
        val folders get() = setOf(french.folder, hungarian.folder)

        fun with(model: SpeechModel) = if (model.language == "fr") copy(french = model) else copy(hungarian = model)
    }
}

/** A model that is always used: there is nothing to choose, but the user should know about it. */
enum class FixedModel(val files: List<String>, @param:StringRes val job: Int, @param:StringRes val title: Int) {
    DETECTOR(listOf("detector"), R.string.job_detector, R.string.model_detector),
    TRANSLATION(listOf("fr-hu", "hu-fr"), R.string.job_translation, R.string.model_opus),
    VOICES(listOf("campplus.onnx"), R.string.job_voices, R.string.model_campplus),
    SPEECH(listOf("silero_vad.onnx"), R.string.job_speech, R.string.model_silero),
}
