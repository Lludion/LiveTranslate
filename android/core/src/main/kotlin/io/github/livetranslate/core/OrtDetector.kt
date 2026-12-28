package io.github.livetranslate.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.exp

/** French or Hungarian, with the graph made by android/models/export_detector.py. */
class OrtDetector(file: File, threads: Int) : LanguageDetector {
    private val env = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(threads)
        env.createSession(file.path, it)
    }

    override fun detect(audio: FloatArray): Map<String, Double> {
        OnnxTensor.createTensor(env, FloatBuffer.wrap(audio), longArrayOf(1, audio.size.toLong())).use { input ->
            session.run(mapOf("audio" to input)).use { result ->
                val french = 1 / (1 + exp(-(result.get(0) as OnnxTensor).floatBuffer.get().toDouble()))
                return mapOf("fr" to french, "hu" to 1 - french)
            }
        }
    }

    override fun close() = session.close()
}
