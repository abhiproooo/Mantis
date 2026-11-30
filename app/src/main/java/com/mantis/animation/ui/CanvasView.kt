package com.mantis.animation.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.mantis.animation.model.Pt
import com.mantis.animation.model.Project
import com.mantis.animation.model.Shape
import com.mantis.animation.vector.VectorRenderer
import kotlin.math.abs

class CanvasView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Tool { PEN, LINE, RECT, ELLIPSE, ERASE }

    var project: Project? = null
    var frameIndex: Int = 0
    var tool: Tool = Tool.PEN
    var color: Int = Color.BLACK
    var strokeWidth: Float = 0.005f
    var onCommit: (() -> Unit)? = null

    private var draft: Shape? = null
    private var start = Pt(0f, 0f)

    init {
        setWillNotDraw(false)
        isFocusable = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.WHITE)
        val p = project ?: return
        val f = p.frames.getOrNull(frameIndex) ?: return
        VectorRenderer.draw(canvas, f.shapes, width, height)
        draft?.let { VectorRenderer.draw(canvas, listOf(it), width, height) }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val p = project ?: return false
        val x = (event.x / width.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        val y = (event.y / height.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                start = Pt(x, y)
                if (tool == Tool.ERASE) {
                    eraseAt(x, y)
                    onCommit?.invoke()
                } else {
                    draft = newDraft(x, y)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (tool == Tool.ERASE) {
                    eraseAt(x, y)
                } else {
                    draft = when (val d = draft) {
                        is Shape.Stroke -> Shape.Stroke(d.points + Pt(x, y), d.color, d.width)
                        is Shape.Line -> Shape.Line(d.a, Pt(x, y), d.color, d.width)
                        is Shape.Box -> Shape.Box(d.x1, d.y1, x, y, d.color, d.width, d.fill)
                        is Shape.Oval -> Shape.Oval(d.x1, d.y1, x, y, d.color, d.width, d.fill)
                        null -> null
                    }
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                draft?.let { commit(it) }
                draft = null
                onCommit?.invoke()
                invalidate()
                return true
            }
        }
        return true
    }

    private fun newDraft(x: Float, y: Float): Shape = when (tool) {
        Tool.PEN -> Shape.Stroke(listOf(Pt(x, y)), color, strokeWidth)
        Tool.LINE -> Shape.Line(Pt(x, y), Pt(x, y), color, strokeWidth)
        Tool.RECT -> Shape.Box(x, y, x, y, color, strokeWidth, false)
        Tool.ELLIPSE -> Shape.Oval(x, y, x, y, color, strokeWidth, false)
        Tool.ERASE -> Shape.Stroke(emptyList(), color, strokeWidth)
    }

    private fun commit(shape: Shape) {
        val p = project ?: return
        val f = p.frames.getOrNull(frameIndex) ?: return
        p.frames[frameIndex] = f.copy(shapes = f.shapes + shape)
    }

    fun undo() {
        val p = project ?: return
        val f = p.frames.getOrNull(frameIndex) ?: return
        if (f.shapes.isEmpty()) return
        p.frames[frameIndex] = f.copy(shapes = f.shapes.dropLast(1))
        invalidate()
        onCommit?.invoke()
    }

    fun clear() {
        val p = project ?: return
        val f = p.frames.getOrNull(frameIndex) ?: return
        p.frames[frameIndex] = f.copy(shapes = emptyList())
        invalidate()
        onCommit?.invoke()
    }

    private fun eraseAt(x: Float, y: Float) {
        val p = project ?: return
        val f = p.frames.getOrNull(frameIndex) ?: return
        fun near(a: Pt) = abs(a.x - x) < 0.06f && abs(a.y - y) < 0.06f
        val remaining = f.shapes.filterNot { s ->
            when (s) {
                is Shape.Stroke -> s.points.any { near(it) }
                is Shape.Line -> near(s.a) || near(s.b)
                is Shape.Box -> near(Pt(s.x1, s.y1)) || near(Pt(s.x2, s.y2))
                is Shape.Oval -> near(Pt(s.x1, s.y1)) || near(Pt(s.x2, s.y2))
            }
        }
        if (remaining.size != f.shapes.size) {
            p.frames[frameIndex] = f.copy(shapes = remaining)
        }
    }
}
