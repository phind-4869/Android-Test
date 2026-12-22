package com.phind.androidtest.lab

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import ai.onnxruntime.providers.NNAPIFlags
import java.io.File
import java.lang.reflect.Array as ReflectArray
import java.nio.FloatBuffer
import java.util.EnumSet

data class OnnxReport(val description: String, val output: String, val milliseconds: Double)

object OnnxRunner {
    fun run(file: File, nnapi: Boolean, supplied: FloatArray?): OnnxReport {
        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { options ->
            if (nnapi) options.addNnapi(EnumSet.of(NNAPIFlags.CPU_DISABLED))
            env.createSession(file.absolutePath, options).use { session ->
                require(session.inputInfo.size == 1) { "Only single-input models are supported" }
                val entry = session.inputInfo.entries.first()
                val info = entry.value.info as? TensorInfo ?: error("Tensor input required")
                require(info.type == OnnxJavaType.FLOAT) { "Float32 input required" }
                val shape = info.shape.map { if (it <= 0) 1L else it }.toLongArray()
                var size = 1L
                for (dim in shape) {
                    require(dim in 1..1_000_000 && size <= 1_000_000 / dim) { "Input is too large" }
                    size *= dim
                }
                val values = supplied ?: FloatArray(size.toInt())
                require(values.size == size.toInt()) { "Expected $size input values" }
                OnnxTensor.createTensor(env, FloatBuffer.wrap(values), shape).use { tensor ->
                    session.run(mapOf(entry.key to tensor)).use { result ->
                        val start = System.nanoTime()
                        repeat(5) { session.run(mapOf(entry.key to tensor)).close() }
                        val ms = (System.nanoTime() - start) / 5e6
                        val flat = ArrayList<String>()
                        fun collect(value: Any?) {
                            if (value == null || flat.size >= 12) return
                            if (value.javaClass.isArray) {
                                for (i in 0 until ReflectArray.getLength(value)) {
                                    if (flat.size >= 12) break
                                    collect(ReflectArray.get(value, i))
                                }
                            } else flat.add(value.toString())
                        }
                        collect(result[0].value)
                        return OnnxReport("${entry.key} ${shape.joinToString(" × ")} · " +
                            if (nnapi) "NNAPI requested" else "CPU", flat.joinToString(", "), ms)
                    }
                }
            }
        }
    }
}
