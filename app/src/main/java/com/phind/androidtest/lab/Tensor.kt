package com.phind.androidtest.lab

import kotlin.math.exp
import kotlin.math.sqrt

object NativeMath {
    init { System.loadLibrary("neural_lab") }
    val useGpu = ThreadLocal.withInitial { false }
    external fun multiply(a: FloatArray, b: FloatArray, rows: Int, inner: Int, cols: Int): FloatArray
    external fun gpuMultiply(a: FloatArray, b: FloatArray, rows: Int, inner: Int, cols: Int): FloatArray?
}

/** Two dimensional tensor with reverse mode differentiation. */
class Tensor(val rows: Int, val cols: Int, val data: FloatArray,
             private val parents: List<Tensor> = emptyList(),
             private val backward: ((FloatArray) -> Unit)? = null) {
    init { require(rows > 0 && cols > 0 && data.size == rows * cols) }
    val grad = FloatArray(data.size)

    fun transpose(): Tensor {
        val indices = IntArray(data.size) { i -> (i % rows) * cols + i / rows }
        return gather(cols, rows, indices)
    }

    fun gather(r: Int, c: Int, indices: IntArray): Tensor {
        require(indices.size == r * c)
        return Tensor(r, c, FloatArray(indices.size) { data[indices[it]] }, listOf(this)) { g ->
            for (i in indices.indices) grad[indices[i]] += g[i]
        }
    }

    fun plus(other: Tensor): Tensor {
        require(rows == other.rows && cols == other.cols)
        return Tensor(rows, cols, FloatArray(data.size) { data[it] + other.data[it] }, listOf(this, other)) { g ->
            for (i in g.indices) { grad[i] += g[i]; other.grad[i] += g[i] }
        }
    }

    fun scale(factor: Float): Tensor =
        Tensor(rows, cols, FloatArray(data.size) { data[it] * factor }, listOf(this)) { g ->
            for (i in g.indices) grad[i] += g[i] * factor
        }

    fun relu(): Tensor = Tensor(rows, cols, FloatArray(data.size) { maxOf(0f, data[it]) }, listOf(this)) { g ->
        for (i in g.indices) if (data[i] > 0f) grad[i] += g[i]
    }

    fun matmul(other: Tensor): Tensor {
        require(cols == other.rows)
        val out = if (NativeMath.useGpu.get()) {
            NativeMath.gpuMultiply(data, other.data, rows, cols, other.cols)
                ?: error("OpenGL ES 3.1 compute unavailable")
        } else NativeMath.multiply(data, other.data, rows, cols, other.cols)
        return Tensor(rows, other.cols, out, listOf(this, other)) { g ->
            for (r in 0 until rows) for (k in 0 until cols) for (c in 0 until other.cols) {
                val v = g[r * other.cols + c]
                grad[r * cols + k] += v * other.data[k * other.cols + c]
                other.grad[k * other.cols + c] += v * data[r * cols + k]
            }
        }
    }

    fun softmax(): Tensor {
        val out = FloatArray(data.size)
        for (r in 0 until rows) {
            val start = r * cols
            val peak = (0 until cols).maxOf { data[start + it] }
            var sum = 0f
            for (c in 0 until cols) { out[start + c] = exp(data[start + c] - peak); sum += out[start + c] }
            for (c in 0 until cols) out[start + c] /= sum
        }
        return Tensor(rows, cols, out, listOf(this)) { g ->
            for (r in 0 until rows) {
                val s = r * cols
                var dot = 0f
                for (c in 0 until cols) dot += g[s + c] * out[s + c]
                for (c in 0 until cols) grad[s + c] += out[s + c] * (g[s + c] - dot)
            }
        }
    }

    fun normalize(): Tensor {
        val out = FloatArray(data.size)
        val inv = FloatArray(rows)
        for (r in 0 until rows) {
            val s = r * cols
            val mean = (0 until cols).sumOf { data[s + it].toDouble() }.toFloat() / cols
            var variance = 0f
            for (c in 0 until cols) variance += (data[s + c] - mean) * (data[s + c] - mean)
            inv[r] = 1f / sqrt(variance / cols + 1e-5f)
            for (c in 0 until cols) out[s + c] = (data[s + c] - mean) * inv[r]
        }
        return Tensor(rows, cols, out, listOf(this)) { g ->
            for (r in 0 until rows) {
                val s = r * cols
                var meanG = 0f
                var meanGX = 0f
                for (c in 0 until cols) { meanG += g[s+c]; meanGX += g[s+c] * out[s+c] }
                for (c in 0 until cols) grad[s+c] += inv[r] * (g[s+c] - meanG / cols - out[s+c] * meanGX / cols)
            }
        }
    }

    fun backwardFrom(seed: FloatArray) {
        require(seed.size == data.size)
        val order = ArrayList<Tensor>()
        val seen = HashSet<Tensor>()
        fun visit(t: Tensor) {
            if (seen.add(t)) { t.parents.forEach { visit(it) }; order.add(t) }
        }
        visit(this)
        order.forEach { it.grad.fill(0f) }
        seed.copyInto(grad)
        for (i in order.indices.reversed()) order[i].backward?.invoke(order[i].grad)
    }
}
