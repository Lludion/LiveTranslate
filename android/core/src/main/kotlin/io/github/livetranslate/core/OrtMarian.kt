package io.github.livetranslate.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** Runs the graphs described in android/models/export_opus.py with ONNX Runtime. */
class OrtMarian(folder: File, private val config: MarianConfig, threads: Int) : Seq2Seq {
    private val env = OrtEnvironment.getEnvironment()
    private val encoder = open(File(folder, "encoder.onnx"), threads)
    private val decoder = open(File(folder, "decoder.onnx"), threads)

    private fun open(file: File, threads: Int): OrtSession = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(threads)
        env.createSession(file.path, it)
    }

    override fun start(source: IntArray): Decoding {
        val ids = LongBuffer.wrap(LongArray(source.size) { source[it].toLong() })
        OnnxTensor.createTensor(env, ids, longArrayOf(1, source.size.toLong())).use {
            return Run(encoder.run(mapOf("input_ids" to it)))
        }
    }

    override fun close() {
        encoder.close()
        decoder.close()
    }

    private inner class Run(private val cross: OrtSession.Result) : Decoding {
        private var previous: OrtSession.Result? = null
        private var position = 0

        override fun step(tokens: IntArray, parents: IntArray): Array<FloatArray> {
            val beams = tokens.size
            val token = OnnxTensor.createTensor(
                env, LongBuffer.wrap(LongArray(beams) { tokens[it].toLong() }), longArrayOf(beams.toLong(), 1))
            val pos = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(position.toLong())), longArrayOf(1))
            val before = previous
            // Greedy decoding hands the cache back untouched; beams need theirs shuffled.
            val reuse = before != null && beams == 1 && tensor(before, 1).info.shape[1] == 1L
            val k = if (reuse) tensor(before!!, 1) else cache(before, 1, parents)
            val v = if (reuse) tensor(before!!, 2) else cache(before, 2, parents)
            try {
                val out = decoder.run(mapOf(
                    "token" to token, "position" to pos, "self_k" to k, "self_v" to v,
                    "cross_k" to tensor(cross, 0), "cross_v" to tensor(cross, 1)))
                previous = out
                position++
                val lp = tensor(out, 0).floatBuffer
                val vocab = lp.remaining() / beams
                return Array(beams) { FloatArray(vocab).also { row -> lp.get(row) } }
            } finally {
                token.close()
                pos.close()
                if (!reuse) {
                    k.close()
                    v.close()
                }
                if (previous !== before) before?.close()
            }
        }

        /** The cache [L, B, H, T, D] with its beams picked by [parents]; empty before the first step. */
        private fun cache(result: OrtSession.Result?, index: Int, parents: IntArray): OnnxTensor {
            val shape = longArrayOf(config.layers.toLong(), parents.size.toLong(), config.heads.toLong(),
                position.toLong(), config.headSize.toLong())
            if (result == null) return OnnxTensor.createTensor(env, FloatBuffer.allocate(0), shape)
            val old = tensor(result, index)
            val data = FloatArray(old.info.numElements.toInt()).also { old.floatBuffer.get(it) }
            val oldBeams = old.info.shape[1].toInt()
            val size = config.heads * position * config.headSize
            val out = FloatArray(config.layers * parents.size * size)
            for (l in 0 until config.layers) {
                parents.forEachIndexed { b, p ->
                    data.copyInto(out, (l * parents.size + b) * size, (l * oldBeams + p) * size, (l * oldBeams + p + 1) * size)
                }
            }
            return OnnxTensor.createTensor(env, FloatBuffer.wrap(out), shape)
        }

        override fun close() {
            previous?.close()
            cross.close()
        }
    }

    private companion object {
        fun tensor(result: OrtSession.Result, index: Int) = result.get(index) as OnnxTensor
    }
}
