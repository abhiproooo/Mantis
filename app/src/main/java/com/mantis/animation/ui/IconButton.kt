package com.mantis.animation.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/** Small icon-only control drawn with Canvas, so the Studio chrome has no text labels. */
class IconButton @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Icon {
        CLOSE, DIAMOND, CANVAS, SHARE, MORE, HANDLE,
        BRUSH, ERASER, LASSO, FILL, TEXT,
        PREV, PLAY, PAUSE, NEXT, PLUS,
        UNDO, REDO, COPY, PASTE, IMAGE, SELECT,
        SIZE, COLOR, RULER, MOVE, DELETE, PLUS_CIRCLE, FADE, ALPHA, THRESHOLD, FONT
    }

    var icon: Icon = Icon.MORE
    var selected: Boolean = false
    var tint: Int = Color.WHITE
    var onClick: (() -> Unit)? = null

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFE91E63") }
    private val bgClear = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.TRANSPARENT }

    init {
        setWillNotDraw(false)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        if (selected) {
            val r = minOf(w, h) * 0.42f
            canvas.drawRoundRect(RectF(w / 2 - r, h / 2 - r, w / 2 + r, h / 2 + r), r * 0.35f, r * 0.35f, bgPaint)
        }
        val cx = w / 2; val cy = h / 2
        val s = minOf(w, h) * 0.28f
        paint.color = if (selected) Color.WHITE else tint
        fillPaint.color = if (selected) Color.WHITE else tint
        when (icon) {
            Icon.CLOSE -> {
                canvas.drawLine(cx - s, cy - s, cx + s, cy + s, paint)
                canvas.drawLine(cx + s, cy - s, cx - s, cy + s, paint)
            }
            Icon.DIAMOND -> {
                val p = Path().apply {
                    moveTo(cx, cy - s); lineTo(cx + s, cy); lineTo(cx, cy + s); lineTo(cx - s, cy); close()
                }
                canvas.drawPath(p, fillPaint)
            }
            Icon.CANVAS -> {
                canvas.drawRect(RectF(cx - s, cy - s * 0.8f, cx + s, cy + s * 0.8f), paint)
                canvas.drawLine(cx - s, cy - s * 0.3f, cx + s, cy - s * 0.3f, paint)
            }
            Icon.SHARE -> {
                canvas.drawCircle(cx - s, cy, s * 0.22f, fillPaint)
                canvas.drawCircle(cx + s, cy - s * 0.7f, s * 0.22f, fillPaint)
                canvas.drawCircle(cx + s, cy + s * 0.7f, s * 0.22f, fillPaint)
                canvas.drawLine(cx - s * 0.7f, cy - s * 0.1f, cx + s * 0.7f, cy - s * 0.6f, paint)
                canvas.drawLine(cx - s * 0.7f, cy + s * 0.1f, cx + s * 0.7f, cy + s * 0.6f, paint)
            }
            Icon.MORE -> {
                canvas.drawCircle(cx, cy - s * 0.6f, 3.5f, fillPaint)
                canvas.drawCircle(cx, cy, 3.5f, fillPaint)
                canvas.drawCircle(cx, cy + s * 0.6f, 3.5f, fillPaint)
            }
            Icon.HANDLE -> {
                for (yy in -1..1) for (xx in 0..1) {
                    canvas.drawCircle(cx + (xx * 0.5f - 0.25f) * s, cy + yy * s * 0.55f, 3f, fillPaint)
                }
            }
            Icon.BRUSH -> {
                canvas.drawLine(cx - s * 0.7f, cy + s * 0.7f, cx + s * 0.4f, cy - s * 0.4f, paint)
                canvas.drawCircle(cx - s * 0.75f, cy + s * 0.75f, s * 0.28f, fillPaint)
            }
            Icon.ERASER -> {
                val p = Path().apply {
                    moveTo(cx - s * 0.8f, cy + s * 0.5f)
                    lineTo(cx + s * 0.2f, cy - s * 0.8f)
                    lineTo(cx + s * 0.9f, cy - s * 0.1f)
                    lineTo(cx - s * 0.1f, cy + s * 0.8f)
                    close()
                }
                canvas.drawPath(p, paint)
                canvas.drawLine(cx - s * 0.35f, cy + s * 0.1f, cx + s * 0.55f, cy - s * 0.45f, paint)
            }
            Icon.LASSO -> {
                canvas.drawOval(RectF(cx - s * 0.85f, cy - s * 0.6f, cx + s * 0.6f, cy + s * 0.7f), paint)
                canvas.drawCircle(cx + s * 0.75f, cy + s * 0.85f, s * 0.16f, fillPaint)
            }
            Icon.FILL -> {
                val p = Path().apply {
                    moveTo(cx - s * 0.6f, cy + s * 0.1f)
                    lineTo(cx + s * 0.1f, cy - s * 0.8f)
                    lineTo(cx + s * 0.8f, cy - s * 0.05f)
                    lineTo(cx + s * 0.1f, cy + s * 0.7f)
                    close()
                }
                canvas.drawPath(p, paint)
                canvas.drawCircle(cx + s * 0.75f, cy + s * 0.8f, s * 0.18f, fillPaint)
            }
            Icon.TEXT -> {
                canvas.drawLine(cx - s * 0.8f, cy - s * 0.8f, cx + s * 0.8f, cy - s * 0.8f, paint)
                canvas.drawLine(cx, cy - s * 0.8f, cx, cy + s * 0.85f, paint)
            }
            Icon.PREV -> {
                val p = Path().apply {
                    moveTo(cx + s * 0.6f, cy - s * 0.7f); lineTo(cx + s * 0.6f, cy + s * 0.7f)
                    moveTo(cx + s * 0.5f, cy); lineTo(cx - s * 0.7f, cy - s * 0.7f); lineTo(cx - s * 0.7f, cy + s * 0.7f); close()
                }
                canvas.drawPath(p, fillPaint)
            }
            Icon.NEXT -> {
                val p = Path().apply {
                    moveTo(cx - s * 0.6f, cy - s * 0.7f); lineTo(cx - s * 0.6f, cy + s * 0.7f)
                    moveTo(cx - s * 0.5f, cy); lineTo(cx + s * 0.7f, cy - s * 0.7f); lineTo(cx + s * 0.7f, cy + s * 0.7f); close()
                }
                canvas.drawPath(p, fillPaint)
            }
            Icon.PLAY -> {
                val p = Path().apply {
                    moveTo(cx - s * 0.5f, cy - s * 0.8f); lineTo(cx + s * 0.8f, cy); lineTo(cx - s * 0.5f, cy + s * 0.8f); close()
                }
                canvas.drawPath(p, fillPaint)
            }
            Icon.PAUSE -> {
                canvas.drawRect(RectF(cx - s * 0.6f, cy - s * 0.75f, cx - s * 0.15f, cy + s * 0.75f), fillPaint)
                canvas.drawRect(RectF(cx + s * 0.15f, cy - s * 0.75f, cx + s * 0.6f, cy + s * 0.75f), fillPaint)
            }
            Icon.PLUS -> {
                canvas.drawLine(cx - s * 0.7f, cy, cx + s * 0.7f, cy, paint)
                canvas.drawLine(cx, cy - s * 0.7f, cx, cy + s * 0.7f, paint)
            }
            Icon.PLUS_CIRCLE -> {
                canvas.drawCircle(cx, cy, s * 0.8f, paint)
                canvas.drawLine(cx - s * 0.4f, cy, cx + s * 0.4f, cy, paint)
                canvas.drawLine(cx, cy - s * 0.4f, cx, cy + s * 0.4f, paint)
            }
            Icon.UNDO, Icon.REDO -> {
                val a = if (icon == Icon.UNDO) 180f else 0f
                canvas.save(); canvas.rotate(a, cx, cy)
                canvas.drawArc(RectF(cx - s, cy - s, cx + s, cy + s), 210f, 240f, false, paint)
                canvas.drawLine(cx - s * 0.8f, cy + s * 0.2f, cx - s * 0.2f, cy + s * 0.75f, paint)
                canvas.restore()
            }
            Icon.COPY -> {
                canvas.drawRect(RectF(cx - s * 0.8f, cy - s * 0.8f, cx + s * 0.2f, cy + s * 0.2f), paint)
                canvas.drawRect(RectF(cx - s * 0.2f, cy - s * 0.2f, cx + s * 0.8f, cy + s * 0.8f), paint)
            }
            Icon.PASTE -> {
                canvas.drawRect(RectF(cx - s * 0.7f, cy - s * 0.6f, cx + s * 0.7f, cy + s * 0.8f), paint)
                canvas.drawRect(RectF(cx - s * 0.35f, cy - s * 0.9f, cx + s * 0.35f, cy - s * 0.5f), paint)
            }
            Icon.IMAGE -> {
                canvas.drawRect(RectF(cx - s, cy - s * 0.8f, cx + s, cy + s * 0.8f), paint)
                canvas.drawCircle(cx - s * 0.4f, cy - s * 0.2f, s * 0.16f, fillPaint)
                canvas.drawLine(cx - s * 0.9f, cy + s * 0.7f, cx + s * 0.1f, cy - s * 0.2f, paint)
                canvas.drawLine(cx + s * 0.1f, cy - s * 0.2f, cx + s * 0.9f, cy + s * 0.7f, paint)
            }
            Icon.SELECT -> {
                val d = s * 0.7f
                canvas.drawLines(floatArrayOf(
                    cx - d, cy - d, cx - d * 0.3f, cy - d,
                    cx + d * 0.3f, cy - d, cx + d, cy - d,
                    cx - d, cy - d, cx - d, cy - d * 0.3f,
                    cx - d, cy + d * 0.3f, cx - d, cy + d,
                    cx + d, cy - d, cx + d, cy - d * 0.3f,
                    cx + d, cy + d * 0.3f, cx + d, cy + d,
                    cx - d, cy + d, cx - d * 0.3f, cy + d,
                    cx + d * 0.3f, cy + d, cx + d, cy + d
                ), paint)
            }
            Icon.SIZE -> canvas.drawCircle(cx, cy, s * 0.7f, paint)
            Icon.COLOR -> canvas.drawCircle(cx, cy, s * 0.75f, fillPaint)
            Icon.RULER -> {
                canvas.save(); canvas.rotate(-35f, cx, cy)
                canvas.drawRect(RectF(cx - s, cy - s * 0.45f, cx + s, cy + s * 0.45f), paint)
                for (i in -2..2) canvas.drawLine(cx + i * s * 0.35f, cy - s * 0.45f, cx + i * s * 0.35f, cy, paint)
                canvas.restore()
            }
            Icon.MOVE -> {
                canvas.drawLine(cx - s, cy, cx + s, cy, paint)
                canvas.drawLine(cx, cy - s, cx, cy + s, paint)
                canvas.drawLines(floatArrayOf(
                    cx + s, cy, cx + s * 0.5f, cy - s * 0.4f,
                    cx + s, cy, cx + s * 0.5f, cy + s * 0.4f
                ), paint)
            }
            Icon.DELETE -> {
                canvas.drawRect(RectF(cx - s * 0.7f, cy - s * 0.3f, cx + s * 0.7f, cy + s * 0.9f), paint)
                canvas.drawLine(cx - s * 0.9f, cy - s * 0.3f, cx + s * 0.9f, cy - s * 0.3f, paint)
                canvas.drawLine(cx - s * 0.3f, cy - s * 0.3f, cx - s * 0.3f, cy - s * 0.7f, paint)
                canvas.drawLine(cx + s * 0.3f, cy - s * 0.3f, cx + s * 0.3f, cy - s * 0.7f, paint)
            }
            Icon.FADE -> {
                canvas.drawCircle(cx, cy, s * 0.7f, paint)
                canvas.drawLine(cx - s, cy + s, cx + s, cy - s, paint)
            }
            Icon.ALPHA -> canvas.drawCircle(cx, cy, s * 0.7f, paint)
            Icon.THRESHOLD -> {
                canvas.drawArc(RectF(cx - s, cy - s, cx + s, cy + s), 200f, 140f, false, paint)
                canvas.drawLine(cx, cy, cx + s * 0.7f, cy - s * 0.5f, paint)
            }
            Icon.FONT -> {
                canvas.drawLine(cx - s * 0.8f, cy - s * 0.7f, cx + s * 0.8f, cy - s * 0.7f, paint)
                canvas.drawLine(cx, cy - s * 0.7f, cx, cy + s * 0.8f, paint)
                canvas.drawLine(cx - s * 0.4f, cy + s * 0.8f, cx + s * 0.4f, cy + s * 0.8f, paint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_UP -> { onClick?.invoke(); performClick(); return true }
        }
        return true
    }
}
