package com.phind.androidtest.ml

import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.exp

/** A fully connected 784 → 64 → 10 network with ReLU and softmax. */
class DigitNetwork(stream: InputStream) {
    private val hidden: Int
    private val inputWeights: FloatArray
    private val hiddenBias: FloatArray
    private val outputWeights: FloatArray
    private val outputBias: FloatArray

    init {
        val data = DataInputStream(stream)
        require(data.readInt() == 0x4D4C5031) { "Invalid digit model" }
        hidden = data.readInt()
        require(hidden in 1..512)
        inputWeights = FloatArray(hidden * 784) { data.readFloat() }
        hiddenBias = FloatArray(hidden) { data.readFloat() }
        outputWeights = FloatArray(10 * hidden) { data.readFloat() }
        outputBias = FloatArray(10) { data.readFloat() }
    }

    fun predict(input: FloatArray): FloatArray {
        require(input.size == 784)
        val activations = FloatArray(hidden)
        for (h in 0 until hidden) {
            var value = hiddenBias[h]
            val offset = h * 784
            for (i in input.indices) value += inputWeights[offset + i] * input[i]
            activations[h] = maxOf(0f, value)
        }
        val logits = FloatArray(10)
        for (d in 0 until 10) {
            var value = outputBias[d]
            for (h in 0 until hidden) value += outputWeights[d * hidden + h] * activations[h]
            logits[d] = value
        }
        val peak = logits.maxOrNull()!!
        var sum = 0f
        for (d in logits.indices) {
            logits[d] = exp(logits[d] - peak)
            sum += logits[d]
        }
        for (d in logits.indices) logits[d] /= sum
        return logits
    }
}
