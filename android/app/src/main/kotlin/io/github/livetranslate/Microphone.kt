package io.github.livetranslate

import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import androidx.annotation.RequiresPermission
import io.github.livetranslate.core.CHUNK
import io.github.livetranslate.core.SAMPLE_RATE
import kotlin.concurrent.thread

/** Reads the microphone on its own thread, in chunks of [CHUNK] samples. */
class Microphone private constructor(
    private val record: AudioRecord,
    private val onChunk: (FloatArray) -> Unit,
    private val onLost: () -> Unit,
) {
    @Volatile private var running = true

    private val reader = thread(name = "microphone") {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        while (running) {
            val chunk = FloatArray(CHUNK)
            var filled = 0
            while (running && filled < CHUNK) {
                val n = record.read(chunk, filled, CHUNK - filled, AudioRecord.READ_BLOCKING)
                if (n < 0) {
                    if (running) onLost()
                    return@thread
                }
                filled += n
            }
            if (filled == CHUNK) onChunk(chunk)
        }
    }

    /** Once this returns, no more chunks arrive. Must not be called from [onChunk] or [onLost]. */
    fun stop() {
        running = false
        runCatching { record.stop() }
        reader.join()
        record.release()
    }

    companion object {
        /** Returns null when the microphone cannot be opened. */
        @RequiresPermission(Manifest.permission.RECORD_AUDIO)
        fun open(onChunk: (FloatArray) -> Unit, onLost: () -> Unit): Microphone? {
            // Room for two seconds, so that nothing is lost when the phone is busy translating.
            val size = maxOf(
                2 * SAMPLE_RATE * Float.SIZE_BYTES,
                AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT),
            )
            val record = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, size)
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (record.state == AudioRecord.STATE_INITIALIZED) {
                runCatching { record.startRecording() }
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) return Microphone(record, onChunk, onLost)
            }
            record.release()
            return null
        }
    }
}
