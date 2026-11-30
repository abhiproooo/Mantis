package com.mantis.animation.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.mantis.animation.model.Pt
import com.mantis.animation.model.Project
import com.mantis.animation.nativebridge.NativeVector
import com.mantis.animation.model.Shape
import com.mantis.animation.vector.VectorRenderer
import kotlin.math.abs

class CanvasView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Tool { BRUSH, ERASER, LASSO, FILL, TEXT, SMUDGE, BLUR, LINE, RECT, ELLIPSE }

    var project: Project? = null
    var frameIndex: Int = 0
    var tool: Tool = Tool.BRUSH
    var color: Int = Color.BLACK
    var brushSize: Float = 12f
    var alpha: Int = 255
    var fade: Float = 1f
    var threshold: Int = 50
    var ruler: Boolean = false
    var autoFill: Boolean = true
    var fillSelection: Boolean = false
    var textValue: String = "Text"
    var textSize: Float = 0.07f
    var textFont: String = "Arial"
    var onCommit: (() -> Unit)? = null
    var onSelectionChanged: ((Int) -> Unit)? = null

    private val canvasRect = RectF()
    private val paperPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private var draft: Shape? = null
    private var start = Pt(0f, 0f)
    private var selection: Pair<Pt, Pt>? = null
    private var selected = mutableListOf<Int>()
    private var lastPoint = Pt(0f, 0f)

    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#22000000")
        strokeWidth = 1f
    }
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFE91E63")
        style = Paint.Style.STROKE
        strokeWidth = 2f
        pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
    }

    init {
        setWillNotDraw(false)
        isFocusable = true
    }

    private fun ink(): Int = (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)
    private fun widthNorm(): Float = (brushSize / 1000f).coerceIn(0.001f, 0.2f)

    private fun updateRect() {
        val density = resources.displayMetrics.density
        val padX = 16f * density
        val padY = 20f * density
        val ratio = project?.let { it.width.toFloat() / it.height.coerceAtLeast(1) } ?: 1f
        var w = width.toFloat() - padX * 2
        var h = w / ratio
        if (h > height - padY * 2) {
            h = height.toFloat() - padY * 2
            w = h * ratio
        }
        if (w <= 0f || h <= 0f) { w = width.toFloat(); h = height.toFloat() }
        val left = (width - w) / 2f
        val top = (height - h) / 2f
        canvasRect.set(left, top, left + w, top + h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.parseColor("#FF212121"))
        updateRect()
        canvas.drawRect(canvasRect, paperPaint)
        canvas.save()
        canvas.translate(canvasRect.left, canvasRect.top)
        val w = canvasRect.width().toInt().coerceAtLeast(1)
        val h = canvasRect.height().toInt().coerceAtLeast(1)
        if (ruler) drawRuler(canvas, w, h)
        val p = project ?: return canvas.restore()
        val f = p.frames.getOrNull(frameIndex) ?: return canvas.restore()
        VectorRenderer.draw(canvas, f.shapes, w, h)
        draft?.let { VectorRenderer.draw(canvas, listOf(it), w, h) }
        selection?.let { (a, b) ->
            canvas.drawRect(a.x * w, a.y * h, b.x * w, b.y * h, selectionPaint)
        }
        selected.forEach { idx ->
            f.shapes.getOrNull(idx)?.let { bounds(it) }?.let { (a, b) ->
                canvas.drawRect(a.x * w, a.y * h, b.x * w, b.y * h, selectionPaint)
            }
        }
        canvas.restore()
    }

    private fun drawRuler(canvas: Canvas, w: Int, h: Int) {
        for (i in 1 until 10) {
            val x = w * i / 10f
            val y = h * i / 10f
            canvas.drawLine(x, 0f, x, h.toFloat(), guidePaint)
            canvas.drawLine(0f, y, w.toFloat(), y, guidePaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val p = project ?: return false
        updateRect()
        val x = ((event.x - canvasRect.left) / canvasRect.width().coerceAtLeast(1f)).coerceIn(0f, 1f)
        val y = ((event.y - canvasRect.top) / canvasRect.height().coerceAtLeast(1f)).coerceIn(0f, 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                start = Pt(x, y)
                lastPoint = Pt(x, y)
                when (tool) {
                    Tool.ERASER -> { eraseAt(x, y); onCommit?.invoke() }
                    Tool.LASSO -> { selection = Pt(x, y) to Pt(x, y); selected.clear(); onSelectionChanged?.invoke(0) }
                    Tool.FILL -> { addFill(); onCommit?.invoke() }
                    Tool.TEXT -> { addText(x, y); onCommit?.invoke() }
                    Tool.SMUDGE -> { moveNearby(x, y, 0f, 0f) }
                    else -> draft = newDraft(x, y)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                when (tool) {
                    Tool.ERASER -> eraseAt(x, y)
                    Tool.LASSO -> selection = start to Pt(x, y)
                    Tool.SMUDGE -> {
                        moveNearby(lastPoint.x, lastPoint.y, x - lastPoint.x, y - lastPoint.y)
                        lastPoint = Pt(x, y)
                    }
                    else -> draft = when (val d = draft) {
                        is Shape.Stroke -> Shape.Stroke(d.points + Pt(x, y), d.color, d.width)
                        is Shape.Line -> Shape.Line(d.a, Pt(x, y), d.color, d.width)
                        is Shape.Box -> Shape.Box(d.x1, d.y1, x, y, d.color, d.width, d.fill)
                        is Shape.Oval -> Shape.Oval(d.x1, d.y1, x, y, d.color, d.width, d.fill)
                        is Shape.Text -> null
                        null -> null
                    }
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (tool == Tool.LASSO) finalizeSelection()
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
        Tool.LINE -> Shape.Line(Pt(x, y), Pt(x, y), ink(), widthNorm())
        Tool.RECT -> Shape.Box(x, y, x, y, ink(), widthNorm(), false)
        Tool.ELLIPSE -> Shape.Oval(x, y, x, y, ink(), widthNorm(), false)
        Tool.BLUR -> Shape.Stroke(listOf(Pt(x, y)), ink() and 0x55FFFFFF, widthNorm() * 2f)
        else -> Shape.Stroke(listOf(Pt(x, y)), ink(), widthNorm() * fade)
    }

    private fun commit(shape: Shape) {
        val p = project ?: return
        val f = p.frames.getOrNull(frameIndex) ?: return
        val final = if (shape is Shape.Stroke && shape.points.size > 2) {
            val raw = FloatArray(shape.points.size * 2)
            shape.points.forEachIndexed { i, pt -> raw[i * 2] = pt.x; raw[i * 2 + 1] = pt.y }
            val simplified = NativeVector.simplify(raw)
            val pts = mutableListOf<Pt>()
            var i = 0
            while (i + 1 < simplified.size) {
                pts.add(Pt(simplified[i], simplified[i + 1]))
                i += 2
            }
            Shape.Stroke(pts, shape.color, shape.width)
        } else shape
        p.frames[frameIndex] = f.copy(shapes = f.shapes + final)
    }

    private fun addFill() {
        val p = project ?: return
        val f = p.frames.getOrNull(frameIndex) ?: return
        val a = (threshold.coerceIn(0, 100) shl 24) or (color and 0x00FFFFFF)
        val rect = Shape.Box(0f, 0f, 1f, 1f, a, 0f, true)
        p.frames[frameIndex] = f.copy(shapes = listOf(rect) + f.shapes)
    }

    private fun addText(x: Float, y: Float) {
        commit(Shape.Text(textValue, x, y, textSize, ink(), textFont))
    }

    fun undo() {
        val p = project ?: return
        val f = p.frames.getOrNull(frameIndex) ?: return
        if (f.shapes.isEmpty()) return
        p.frames[frameIndex] = f.copy(shapes = f.shapes.dropLast(1))
        invalidate(); onCommit?.invoke()
    }

    fun clear() {
        val p = project ?: return
        val f = p.frames.getOrNull(frameIndex) ?: return
        p.frames[frameIndex] = f.copy(shapes = emptyList())
        selected.clear()
        invalidate(); onCommit?.invoke()
    }

    fun deleteSelected() {
        val p = project ?: return
        val f = p.frames.getOrNull(frameIndex) ?: return
        if (selected.isEmpty()) return
        p.frames[frameIndex] = f.copy(shapes = f.shapes.filterIndexed { i, _ -> i !in selected })
        selected.clear()
        onSelectionChanged?.invoke(0)
        invalidate(); onCommit?.invoke()
    }

    fun copySelected(): List<Shape> {
        val f = project?.frames?.getOrNull(frameIndex) ?: return emptyList()
        return selected.mapNotNull { f.shapes.getOrNull(it) }
    }

    fun paste(shapes: List<Shape>) {
        shapes.forEach { commit(offset(it, 0.02f, 0.02f)) }
        invalidate(); onCommit?.invoke()
    }

    fun moveSelected(dx: Float, dy: Float) {
        val p = project ?: return
        val f = p.frames.getOrNull(frameIndex) ?: return
        if (selected.isEmpty()) return
        val next = f.shapes.toMutableList()
        selected.forEach { i -> next.getOrNull(i)?.let { next[i] = offset(it, dx, dy) } }
        p.frames[frameIndex] = f.copy(shapes = next)
        invalidate(); onCommit?.invoke()
    }

    private fun finalizeSelection() {
        val sel = selection ?: return
        val f = project?.frames?.getOrNull(frameIndex) ?: return
        val minX = minOf(sel.first.x, sel.second.x); val maxX = maxOf(sel.first.x, sel.second.x)
        val minY = minOf(sel.first.y, sel.second.y); val maxY = maxOf(sel.first.y, sel.second.y)
        selected.clear()
        f.shapes.forEachIndexed { i, s ->
            bounds(s)?.let { (a, b) ->
                if (b.x >= minX && a.x <= maxX && b.y >= minY && a.y <= maxY) selected.add(i)
            }
        }
        onSelectionChanged?.invoke(selected.size)
    }

    private fun bounds(s: Shape): Pair<Pt, Pt>? = when (s) {
        is Shape.Stroke -> {
            if (s.points.isEmpty()) null else {
                val raw = FloatArray(s.points.size * 2)
                s.points.forEachIndexed { i, pt -> raw[i * 2] = pt.x; raw[i * 2 + 1] = pt.y }
                val b = NativeVector.bounds(raw)
                Pt(b[0], b[1]) to Pt(b[2], b[3])
            }
        }
        is Shape.Line -> Pt(minOf(s.a.x, s.b.x), minOf(s.a.y, s.b.y)) to Pt(maxOf(s.a.x, s.b.x), maxOf(s.a.y, s.b.y))
        is Shape.Box -> Pt(minOf(s.x1, s.x2), minOf(s.y1, s.y2)) to Pt(maxOf(s.x1, s.x2), maxOf(s.y1, s.y2))
        is Shape.Oval -> Pt(minOf(s.x1, s.x2), minOf(s.y1, s.y2)) to Pt(maxOf(s.x1, s.x2), maxOf(s.y1, s.y2))
        is Shape.Text -> Pt(s.x, s.y - s.size) to Pt(s.x + s.text.length * s.size * 0.6f, s.y)
    }

    private fun offset(s: Shape, dx: Float, dy: Float): Shape = when (s) {
        is Shape.Stroke -> Shape.Stroke(s.points.map { Pt(it.x + dx, it.y + dy) }, s.color, s.width)
        is Shape.Line -> Shape.Line(Pt(s.a.x + dx, s.a.y + dy), Pt(s.b.x + dx, s.b.y + dy), s.color, s.width)
        is Shape.Box -> Shape.Box(s.x1 + dx, s.y1 + dy, s.x2 + dx, s.y2 + dy, s.color, s.width, s.fill)
        is Shape.Oval -> Shape.Oval(s.x1 + dx, s.y1 + dy, s.x2 + dx, s.y2 + dy, s.color, s.width, s.fill)
        is Shape.Text -> Shape.Text(s.text, s.x + dx, s.y + dy, s.size, s.color, s.font)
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
                is Shape.Text -> near(Pt(s.x, s.y))
            }
        }
        if (remaining.size != f.shapes.size) p.frames[frameIndex] = f.copy(shapes = remaining)
    }

    private fun moveNearby(x: Float, y: Float, dx: Float, dy: Float) {
        if (dx == 0f && dy == 0f) return
        val p = project ?: return
        val f = p.frames.getOrNull(frameIndex) ?: return
        val next = f.shapes.map { s ->
            bounds(s)?.let { (a, b) ->
                if (x in a.x..b.x && y in a.y..b.y) offset(s, dx, dy) else s
            } ?: s
        }
        p.frames[frameIndex] = f.copy(shapes = next)
    }
}
