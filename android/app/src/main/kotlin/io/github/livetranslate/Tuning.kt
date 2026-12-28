package io.github.livetranslate

import android.content.SharedPreferences
import android.media.MediaRecorder
import androidx.annotation.StringRes
import androidx.core.content.edit
import io.github.livetranslate.core.Settings

/** One slider of the settings screen, and how it is stored. */
class Tuning(
    private val key: String,
    @param:StringRes val title: Int,
    @param:StringRes val hint: Int,
    val range: ClosedFloatingPointRange<Double>,
    val step: Double,
    /** Shown after the value: "s" for seconds, or nothing. */
    val unit: String,
    val get: (Settings) -> Double,
    val set: (Settings, Double) -> Settings,
) {
    companion object {
        val LISTENING = listOf(
            Tuning("pause", R.string.tune_pause, R.string.tune_pause_hint, 0.2..2.0, 0.1, "s",
                { it.pause }, { s, v -> s.copy(pause = v) }),
            Tuning("voice", R.string.tune_voice, R.string.tune_voice_hint, 0.2..0.9, 0.05, "",
                { it.voiceThreshold }, { s, v -> s.copy(voiceThreshold = v) }),
            Tuning("pre_roll", R.string.tune_pre_roll, R.string.tune_pre_roll_hint, 0.1..1.0, 0.1, "s",
                { it.preRoll }, { s, v -> s.copy(preRoll = v) }),
            Tuning("min_speech", R.string.tune_min_speech, R.string.tune_min_speech_hint, 0.1..1.5, 0.1, "s",
                { it.minSpeech }, { s, v -> s.copy(minSpeech = v) }),
            Tuning("max_speech", R.string.tune_max_speech, R.string.tune_max_speech_hint, 4.0..25.0, 1.0, "s",
                { it.maxSpeech }, { s, v -> s.copy(maxSpeech = v) }),
            Tuning("preview", R.string.tune_preview, R.string.tune_preview_hint, 0.0..3.0, 0.5, "s",
                { it.previewEvery }, { s, v -> s.copy(previewEvery = v) }),
        )
        val TEXT = listOf(
            Tuning("language", R.string.tune_language, R.string.tune_language_hint, 0.5..1.0, 0.05, "",
                { it.languageSure }, { s, v -> s.copy(languageSure = v) }),
            Tuning("trust_ear", R.string.tune_trust_ear, R.string.tune_trust_ear_hint, 0.0..5.0, 0.5, "s",
                { it.trustEar }, { s, v -> s.copy(trustEar = v) }),
            Tuning("whisper_silence", R.string.tune_whisper, R.string.tune_whisper_hint, 1.0..10.0, 1.0, "s",
                { it.whisperSilence }, { s, v -> s.copy(whisperSilence = v) }),
            Tuning("repetition", R.string.tune_repetition, R.string.tune_repetition_hint, 1.6..4.0, 0.2, "",
                { it.maxRepetition }, { s, v -> s.copy(maxRepetition = v) }),
            Tuning("beams", R.string.tune_beams, R.string.tune_beams_hint, 1.0..8.0, 1.0, "",
                { it.translationBeams.toDouble() }, { s, v -> s.copy(translationBeams = v.toInt()) }),
        )
        val SPEAKERS = listOf(
            Tuning("speaker", R.string.matching, R.string.tune_speaker_hint, 0.5..0.95, 0.05, "",
                { it.speakerThreshold }, { s, v -> s.copy(speakerThreshold = v) }),
            Tuning("new_speaker", R.string.tune_new_speaker, R.string.tune_new_speaker_hint, 0.5..5.0, 0.5, "s",
                { it.newSpeaker }, { s, v -> s.copy(newSpeaker = v) }),
        )
        private val ALL = LISTENING + TEXT + SPEAKERS

        fun load(prefs: SharedPreferences) = ALL.fold(Settings()) { settings, t ->
            val saved = prefs.getFloat("tune_${t.key}", Float.NaN)
            if (saved.isNaN()) settings else t.set(settings, saved.toDouble().coerceIn(t.range))
        }

        /** Only values that differ from the defaults are stored, so that better defaults reach everybody. */
        fun save(prefs: SharedPreferences, settings: Settings) = prefs.edit {
            for (t in ALL) {
                val value = t.get(settings)
                if (value == t.get(Settings())) remove("tune_${t.key}") else putFloat("tune_${t.key}", value.toFloat())
            }
        }
    }
}

/** What the phone does to the sound before the app gets it. */
enum class MicMode(val source: Int, @param:StringRes val title: Int, @param:StringRes val hint: Int) {
    SPEECH(MediaRecorder.AudioSource.VOICE_RECOGNITION, R.string.mic_speech, R.string.mic_speech_hint),
    CLEANED(MediaRecorder.AudioSource.VOICE_COMMUNICATION, R.string.mic_cleaned, R.string.mic_cleaned_hint),
    PLAIN(MediaRecorder.AudioSource.MIC, R.string.mic_plain, R.string.mic_plain_hint),
}
