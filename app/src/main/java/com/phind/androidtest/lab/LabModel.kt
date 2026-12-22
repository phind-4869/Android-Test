package com.phind.androidtest.lab

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

enum class Architecture { MLP, CNN, TRANSFORMER }
data class LabConfig(val architecture: Architecture, val width: Int, val depth: Int)
data class Example(val input: FloatArray, val label: Int)
data class Epoch(val loss: Float, val accuracy: Float)
data class Prediction(val scores: FloatArray, val activations: FloatArray)

/** Small trainable classifiers for four features or a 4x4 image. */
class LabModel(val config: LabConfig) {
    val parameters = ArrayList<Tensor>()
    private val random = Random(42)
    private var cursor = 0
    private var capture = FloatArray(0)

    private fun parameter(rows: Int, cols: Int, bias: Boolean = false): Tensor {
        val index = cursor++
        if (index < parameters.size) return parameters[index]
        val scale = sqrt(2f / rows)
        val p = Tensor(rows, cols, FloatArray(rows * cols) {
            if (bias) 0f else (random.nextFloat() * 2 - 1) * scale
        })
        parameters.add(p)
        return p
    }

    private fun dense(x: Tensor, size: Int): Tensor {
        val weights = parameter(x.cols, size)
        val bias = parameter(1, size, true)
        return x.matmul(weights).plus(bias.gather(x.rows, size, IntArray(x.rows * size) { it % size }))
    }

    fun forward(input: FloatArray): Tensor {
        cursor = 0
        val width = config.width
        var x = when (config.architecture) {
            Architecture.MLP -> {
                var layer = Tensor(1, 4, input.copyOf())
                repeat(config.depth) {
                    layer = dense(layer, width).relu()
                    if (it == 0) capture = layer.data.copyOf()
                }
                layer
            }
            Architecture.CNN -> {
                // Im2col for a valid 2x2 convolution over a 4x4 image.
                val image = Tensor(1, 16, input.copyOf())
                val indices = IntArray(9 * 4) { i ->
                    val patch = i / 4
                    (patch / 3 + (i % 4) / 2) * 4 + patch % 3 + i % 2
                }
                val features = dense(image.gather(9, 4, indices), width).relu()
                capture = features.data.copyOf()
                var layer = features.gather(1, 9 * width, IntArray(9 * width) { it })
                repeat(config.depth - 1) { layer = dense(layer, width).relu() }
                layer
            }
            Architecture.TRANSFORMER -> {
                val tokens = Tensor(4, 1, input.copyOf())
                var layer = dense(tokens, width)
                // Fixed positional encoding distinguishes the four tokens.
                val position = Tensor(4, width, FloatArray(4 * width) { i ->
                    kotlin.math.sin((i / width + 1).toDouble() / (i % width + 1)).toFloat() * 0.1f
                })
                layer = layer.plus(position)
                repeat(config.depth) {
                    val q = dense(layer, width)
                    val k = dense(layer, width)
                    val v = dense(layer, width)
                    val attention = q.matmul(k.transpose()).scale(1f / sqrt(width.toFloat())).softmax()
                    layer = layer.plus(dense(attention.matmul(v), width)).normalize()
                    layer = layer.plus(dense(dense(layer, width * 2).relu(), width)).normalize()
                    if (it == 0) capture = attention.data.copyOf()
                }
                val pooled = layer.transpose()
                // Sum each feature across tokens using a constant column.
                pooled.matmul(Tensor(4, 1, FloatArray(4) { 0.25f })).transpose()
            }
        }
        x = dense(x, 2).softmax()
        return x
    }

    fun predict(input: FloatArray): Prediction {
        val output = forward(input)
        return Prediction(output.data.copyOf(), capture.copyOf())
    }

    fun train(train: List<Example>, validation: List<Example>, epochs: Int, adam: Boolean,
              onEpoch: (Epoch) -> Unit, cancelled: () -> Boolean) {
        val first = ArrayList<FloatArray>()
        val second = ArrayList<FloatArray>()
        var step = 0
        repeat(epochs) {
            for (sample in train.shuffled(random)) {
                if (cancelled()) return
                val output = forward(sample.input)
                val seed = FloatArray(2)
                seed[sample.label] = -1f / maxOf(output.data[sample.label], 1e-8f)
                output.backwardFrom(seed)
                step++
                while (first.size < parameters.size) {
                    val n = parameters[first.size].data.size
                    first.add(FloatArray(n)); second.add(FloatArray(n))
                }
                parameters.forEachIndexed { p, tensor ->
                    for (i in tensor.data.indices) {
                        val g = tensor.grad[i]
                        val delta = if (adam) {
                            first[p][i] = 0.9f * first[p][i] + 0.1f * g
                            second[p][i] = 0.999f * second[p][i] + 0.001f * g * g
                            val m = first[p][i] / (1 - Math.pow(0.9, step.toDouble()).toFloat())
                            val v = second[p][i] / (1 - Math.pow(0.999, step.toDouble()).toFloat())
                            0.003f * m / (sqrt(v) + 1e-8f)
                        } else 0.02f * g
                        tensor.data[i] -= delta
                    }
                }
            }
            onEpoch(evaluate(validation))
        }
    }

    fun evaluate(samples: List<Example>): Epoch {
        var loss = 0f
        var correct = 0
        for (sample in samples) {
            val p = predict(sample.input).scores
            loss -= ln(maxOf(p[sample.label], 1e-8f))
            if (p[1] > p[0] && sample.label == 1 || p[1] <= p[0] && sample.label == 0) correct++
        }
        return Epoch(loss / samples.size, correct.toFloat() / samples.size)
    }

    fun save(file: File) {
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeInt(config.architecture.ordinal); out.writeInt(config.width); out.writeInt(config.depth)
            out.writeInt(parameters.size)
            for (p in parameters) { out.writeInt(p.data.size); p.data.forEach { out.writeFloat(it) } }
        }
    }

    companion object {
        fun load(file: File): LabModel = DataInputStream(file.inputStream().buffered()).use { input ->
            val model = LabModel(LabConfig(Architecture.entries[input.readInt()], input.readInt(), input.readInt()))
            model.forward(FloatArray(if (model.config.architecture == Architecture.CNN) 16 else 4))
            require(input.readInt() == model.parameters.size)
            for (p in model.parameters) {
                require(input.readInt() == p.data.size)
                for (i in p.data.indices) p.data[i] = input.readFloat()
            }
            model
        }
    }
}

object LabData {
    fun synthetic(architecture: Architecture, count: Int): List<Example> {
        val random = Random(123)
        return List(count) {
            val a = random.nextInt(2)
            val b = random.nextInt(2)
            val label = if (architecture == Architecture.CNN) a else a xor b
            val input = if (architecture == Architecture.CNN) FloatArray(16) { i ->
                val ink = if (a == 0) i % 4 == 1 || i % 4 == 2 else i / 4 == 1 || i / 4 == 2
                (if (ink) 0.8f else 0f) + random.nextFloat() * 0.2f
            } else floatArrayOf(a.toFloat(), b.toFloat(), random.nextFloat(), random.nextFloat())
            Example(input, label)
        }
    }
}
