package io.github.livetranslate.core

/**
 * Silero VAD 5 wants the last [SIZE] samples of the previous chunk in front of every new one. sherpa-onnx's
 * `Vad.compute` leaves that to the caller.
 */
class VoiceContext(private val compute: (FloatArray) -> Float, private val resetModel: () -> Unit) {
    private var last = FloatArray(SIZE)

    fun compute(chunk: FloatArray): Float {
        val input = last + chunk
        last = input.copyOfRange(input.size - SIZE, input.size)
        return compute.invoke(input)
    }

    fun reset() {
        last = FloatArray(SIZE)
        resetModel()
    }

    companion object {
        const val SIZE = 64
    }
}
