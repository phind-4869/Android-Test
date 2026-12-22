package com.phind.androidtest.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Parcelable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class DigitPad(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val image = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
    private val drawing = Canvas(image)
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        strokeWidth = 22f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val display = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var lastX = 0f
    private var lastY = 0f
    private var hasInk = false
    var onDrawStarted: (() -> Unit)? = null

    init {
        image.eraseColor(Color.WHITE)
        isClickable = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = resolveSize(width, heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawBitmap(image, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), display)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (width == 0 || height == 0) return false
        val x = (event.x * SIDE / width).coerceIn(0f, SIDE - 1f)
        val y = (event.y * SIDE / height).coerceIn(0f, SIDE - 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastX = x
                lastY = y
                drawing.drawCircle(x, y, brush.strokeWidth / 2, brush)
                hasInk = true
                onDrawStarted?.invoke()
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.historySize) {
                    val hx = (event.getHistoricalX(i) * SIDE / width).coerceIn(0f, SIDE - 1f)
                    val hy = (event.getHistoricalY(i) * SIDE / height).coerceIn(0f, SIDE - 1f)
                    drawing.drawLine(lastX, lastY, hx, hy, brush)
                    lastX = hx
                    lastY = hy
                }
                drawing.drawLine(lastX, lastY, x, y, brush)
                lastX = x
                lastY = y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    drawing.drawLine(lastX, lastY, x, y, brush)
                    performClick()
                }
            }
        }
        invalidate()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    fun clear() {
        image.eraseColor(Color.WHITE)
        hasInk = false
        invalidate()
    }

    /** Fit the ink into 20x20 pixels and center its mass in a 28x28 image. */
    fun toModelInput(): FloatArray? {
        if (!hasInk) return null
        val pixels = IntArray(SIDE * SIDE)
        image.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
        var left = SIDE
        var top = SIDE
        var right = -1
        var bottom = -1
        for (y in 0 until SIDE) for (x in 0 until SIDE) {
            if (Color.red(pixels[y * SIDE + x]) < 220) {
                left = min(left, x)
                right = max(right, x)
                top = min(top, y)
                bottom = max(bottom, y)
            }
        }
        if (right < left) return null
        val source = Rect(left, top, right + 1, bottom + 1)
        val scale = 20f / max(source.width(), source.height())
        val w = source.width() * scale
        val h = source.height() * scale
        val small = Bitmap.createBitmap(28, 28, Bitmap.Config.ARGB_8888)
        small.eraseColor(Color.WHITE)
        Canvas(small).drawBitmap(image, source, RectF((28 - w) / 2, (28 - h) / 2,
            (28 + w) / 2, (28 + h) / 2), display)
        val raw = IntArray(784)
        small.getPixels(raw, 0, 28, 0, 0, 28, 28)
        var mass = 0f
        var cx = 0f
        var cy = 0f
        val values = FloatArray(784) { (255 - Color.red(raw[it])) / 255f }
        for (i in values.indices) {
            mass += values[i]
            cx += (i % 28) * values[i]
            cy += (i / 28) * values[i]
        }
        if (mass == 0f) return null
        val dx = (13.5f - cx / mass).roundToInt()
        val dy = (13.5f - cy / mass).roundToInt()
        val centered = FloatArray(784)
        for (y in 0 until 28) for (x in 0 until 28) {
            val nx = x + dx
            val ny = y + dy
            if (nx in 0 until 28 && ny in 0 until 28) centered[ny * 28 + nx] = values[y * 28 + x]
        }
        return centered
    }

    override fun onSaveInstanceState(): Parcelable {
        val parentState = super.onSaveInstanceState()
        return Bundle().apply {
            putParcelable("parent", parentState)
            putParcelable("image", image.copy(Bitmap.Config.ARGB_8888, false))
            putBoolean("ink", hasInk)
        }
    }

    @Suppress("DEPRECATION")
    override fun onRestoreInstanceState(state: Parcelable?) {
        if (state is Bundle) {
            super.onRestoreInstanceState(state.getParcelable("parent"))
            state.getParcelable<Bitmap>("image")?.let { drawing.drawBitmap(it, 0f, 0f, null) }
            hasInk = state.getBoolean("ink")
            invalidate()
        } else super.onRestoreInstanceState(state)
    }

    companion object {
        private const val SIDE = 280
    }
}
