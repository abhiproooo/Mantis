package com.mantis.animation.vector

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.mantis.animation.model.Shape

object VectorRenderer {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    fun draw(canvas: Canvas, shapes: List<Shape>, w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        for (shape in shapes) drawOne(canvas, shape, w, h)
    }

    fun drawOne(canvas: Canvas, shape: Shape, w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        when (shape) {
            is Shape.Stroke -> {
                paint.style = Paint.Style.STROKE
                paint.color = shape.color
                paint.strokeWidth = (shape.width * w).coerceAtLeast(1f)
                val path = Path()
                shape.points.forEachIndexed { index, p ->
                    val x = p.x * w; val y = p.y * h
                    if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                canvas.drawPath(path, paint)
            }
            is Shape.Line -> {
                paint.style = Paint.Style.STROKE
                paint.color = shape.color
                paint.strokeWidth = (shape.width * w).coerceAtLeast(1f)
                canvas.drawLine(shape.a.x * w, shape.a.y * h, shape.b.x * w, shape.b.y * h, paint)
            }
            is Shape.Box -> {
                val r = RectF(
                    minOf(shape.x1, shape.x2) * w, minOf(shape.y1, shape.y2) * h,
                    maxOf(shape.x1, shape.x2) * w, maxOf(shape.y1, shape.y2) * h
                )
                paint.color = shape.color
                if (shape.fill) {
                    paint.style = Paint.Style.FILL
                } else {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = (shape.width * w).coerceAtLeast(1f)
                }
                canvas.drawRect(r, paint)
            }
            is Shape.Oval -> {
                val r = RectF(
                    minOf(shape.x1, shape.x2) * w, minOf(shape.y1, shape.y2) * h,
                    maxOf(shape.x1, shape.x2) * w, maxOf(shape.y1, shape.y2) * h
                )
                paint.color = shape.color
                if (shape.fill) {
                    paint.style = Paint.Style.FILL
                } else {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = (shape.width * w).coerceAtLeast(1f)
                }
                canvas.drawOval(r, paint)
            }
            is Shape.Text -> {
                paint.style = Paint.Style.FILL
                paint.color = shape.color
                paint.textSize = (shape.size * h).coerceAtLeast(10f)
                paint.typeface = android.graphics.Typeface.create(shape.font, android.graphics.Typeface.NORMAL)
                canvas.drawText(shape.text, shape.x * w, shape.y * h, paint)
                paint.typeface = android.graphics.Typeface.DEFAULT
            }
        }
    }
}
