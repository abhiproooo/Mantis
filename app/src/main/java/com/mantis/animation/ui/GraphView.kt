package com.mantis.animation.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Motion graph for one animated channel: the interpolated value curve, its
 * keys and the playhead. Dragging a key up or down changes its value; the
 * editor writes that back to the engine.
 *
 * Pure display and input: it never touches the native engine itself.
 */
class GraphView(context: Context) : View(context) {

    /** (frame, value, easing) for one channel. */
    var keys: List<Triple<Int, Float, Int>> = emptyList()
        set(value) {
            field = value.sortedBy { it.first }
            // While dragging, keep the axis fixed: rescaling under the finger
            // would make the key chase the touch.
            if (dragFrame < 0) recomputeRange()
            invalidate()
        }
    var frameCount = 1
    var playhead = 0

    var onDragStart: (() -> Unit)? = null
    var onKeyMoved: ((frame: Int, value: Float) -> Unit)? = null
    var onDragEnd: (() -> Unit)? = null

    private var minValue = 0f
    private var maxValue = 1f
    private var dragFrame = -1
    private var selectedFrame = -1

    private val density = resources.displayMetrics.density
    private val padX = 10f * density
    private val padY = 12f * density

    private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        color = Color.parseColor("#FF9CCC65")
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
        color = Color.parseColor("#22FFFFFF")
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 8f * density
        color = Color.parseColor("#FF9E9E9E")
    }
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FFFFB74D")
    }
    private val selectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        color = Color.parseColor("#FFFF6D00")
    }
    private val playheadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        color = Color.parseColor("#FFFF6D00")
    }

    private fun recomputeRange() {
        if (keys.isEmpty()) {
            minValue = 0f
            maxValue = 1f
            return
        }
        var lo = keys.first().second
        var hi = lo
        for (k in keys) {
            lo = min(lo, k.second)
            hi = max(hi, k.second)
        }
        val span = (hi - lo).let { if (it < 1e-4f) 1f else it }
        minValue = lo - span * 0.15f
        maxValue = hi + span * 0.15f
    }

    private fun xOf(frame: Int): Float {
        val n = max(1, frameCount - 1)
        return padX + (width - padX * 2f) * frame / n
    }

    private fun yOf(value: Float): Float {
        val span = (maxValue - minValue).let { if (it < 1e-6f) 1f else it }
        return height - padY - (height - padY * 2f) * (value - minValue) / span
    }

    private fun valueOf(y: Float): Float {
        val span = (maxValue - minValue).let { if (it < 1e-6f) 1f else it }
        return minValue + (height - padY - y) / (height - padY * 2f) * span
    }

    /** Same easing rules as the engine: hold, linear, smooth. */
    private fun valueAt(frame: Float): Float {
        if (keys.isEmpty()) return 0f
        if (frame <= keys.first().first) return keys.first().second
        if (frame >= keys.last().first) return keys.last().second
        for (i in 1 until keys.size) {
            val a = keys[i - 1]
            val b = keys[i]
            if (frame > b.first) continue
            if (b.first == a.first) return b.second
            var t = (frame - a.first) / (b.first - a.first).toFloat()
            when (a.third) {
                2 -> return a.second
                1 -> {}
                else -> t = t * t * (3f - 2f * t)
            }
            return a.second + (b.second - a.second) * t
        }
        return keys.last().second
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.parseColor("#FF1B1B1B"))

        // Value grid: five lines with their labels.
        for (i in 0..4) {
            val v = minValue + (maxValue - minValue) * i / 4f
            val y = yOf(v)
            canvas.drawLine(padX, y, width - padX, y, gridPaint)
            canvas.drawText(String.format("%.3f", v), 2f * density, y - 2f * density, labelPaint)
        }
        // Playhead.
        if (playhead in 0 until max(1, frameCount))
            canvas.drawLine(xOf(playhead), 0f, xOf(playhead), height.toFloat(), playheadPaint)

        if (keys.isEmpty()) {
            canvas.drawText("No keys on this channel", padX, height / 2f, labelPaint)
            return
        }

        // Curve.
        val path = Path()
        var started = false
        val lastFrame = max(keys.last().first, 1)
        for (f in 0..lastFrame) {
            val x = xOf(f)
            val y = yOf(valueAt(f.toFloat()))
            if (!started) {
                path.moveTo(x, y)
                started = true
            } else {
                path.lineTo(x, y)
            }
        }
        canvas.drawPath(path, curvePaint)

        // Keys.
        for (k in keys) {
            val x = xOf(k.first)
            val y = yOf(k.second)
            canvas.drawCircle(x, y, 3.2f * density, keyPaint)
            if (k.first == selectedFrame) canvas.drawCircle(x, y, 6f * density, selectedPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (keys.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                var best = -1
                var bestDist = Float.MAX_VALUE
                for (i in keys.indices) {
                    val d = abs(xOf(keys[i].first) - event.x) +
                        abs(yOf(keys[i].second) - event.y)
                    if (d < bestDist) {
                        bestDist = d
                        best = i
                    }
                }
                if (best < 0 || bestDist > 30f * density) return false
                dragFrame = keys[best].first
                selectedFrame = dragFrame
                onDragStart?.invoke()
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragFrame < 0) return false
                val value = valueOf(event.y)
                val list = keys.toMutableList()
                val i = list.indexOfFirst { it.first == dragFrame }
                if (i >= 0) {
                    list[i] = Triple(dragFrame, value, list[i].third)
                    keys = list
                    onKeyMoved?.invoke(dragFrame, value)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragFrame >= 0) {
                    dragFrame = -1
                    onDragEnd?.invoke()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
