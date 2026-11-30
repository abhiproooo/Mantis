package com.mantis.animation.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.mantis.animation.nativebridge.NativeEngine

/** Thin input/display surface. All geometry and rendering are done in C++. */
class CanvasView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Tool { BRUSH, ERASER, LASSO, FILL, TEXT, SMUDGE, BLUR, LINE, RECT, ELLIPSE }

    var frameIndex: Int = 0
    var aspect: Float = 16f / 9f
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
    private var paper: Bitmap? = null
    private var paperW = 0
    private var paperH = 0
    private var start = Pt(0f, 0f)
    private var last = Pt(0f, 0f)
    private var draft = mutableListOf<Pt>()
    private var selectedIndex = -1

    private val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFE91E63")
        style = Paint.Style.STROKE
        strokeWidth = 2f
        pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
    }

    data class Pt(val x: Float, val y: Float)

    init {
        setWillNotDraw(false)
        isFocusable = true
    }

    private fun ink(): Int = (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)
    private fun widthNorm(): Float = (brushSize / 1000f).coerceIn(0.001f, 0.2f)

    private fun updateRect(ratio: Float) {
        val density = resources.displayMetrics.density
        val padX = 16f * density
        val padY = 20f * density
        var w = width.toFloat() - padX * 2
        var h = w / ratio
        if (h > height - padY * 2) { h = height.toFloat() - padY * 2; w = h * ratio }
        if (w <= 0f || h <= 0f) { w = width.toFloat(); h = height.toFloat() }
        canvasRect.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
        val iw = w.toInt().coerceAtLeast(1)
        val ih = h.toInt().coerceAtLeast(1)
        if (iw != paperW || ih != paperH || paper == null) {
            paperW = iw; paperH = ih
            paper = Bitmap.createBitmap(iw, ih, Bitmap.Config.ARGB_8888)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.parseColor("#FF212121"))
        updateRect(aspect)
        paper?.let { bmp ->
            NativeEngine.render(bmp, frameIndex)
            canvas.drawBitmap(bmp, canvasRect.left, canvasRect.top, null)
        }
        if (draft.size >= 2) {
            previewPaint.color = ink()
            previewPaint.strokeWidth = (widthNorm() * paperW).coerceAtLeast(1f)
            for (i in 1 until draft.size) {
                canvas.drawLine(
                    canvasRect.left + draft[i - 1].x * canvasRect.width(),
                    canvasRect.top + draft[i - 1].y * canvasRect.height(),
                    canvasRect.left + draft[i].x * canvasRect.width(),
                    canvasRect.top + draft[i].y * canvasRect.height(),
                    previewPaint
                )
            }
        }
        if (selectedIndex >= 0) {
            canvas.drawRect(canvasRect, selectionPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        updateRect(aspect)
        val x = ((event.x - canvasRect.left) / canvasRect.width().coerceAtLeast(1f)).coerceIn(0f, 1f)
        val y = ((event.y - canvasRect.top) / canvasRect.height().coerceAtLeast(1f)).coerceIn(0f, 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                start = Pt(x, y); last = start
                when (tool) {
                    Tool.BRUSH, Tool.SMUDGE, Tool.BLUR -> draft = mutableListOf(start)
                    Tool.ERASER -> {
                        selectedIndex = NativeEngine.hitTest(x, y)
                        if (selectedIndex >= 0) NativeEngine.deleteSelected()
                        onSelectionChanged?.invoke(selectedIndex)
                    }
                    Tool.LASSO -> {
                        selectedIndex = NativeEngine.hitTest(x, y)
                        onSelectionChanged?.invoke(selectedIndex)
                    }
                    Tool.FILL -> { NativeEngine.fill(color); onCommit?.invoke() }
                    Tool.TEXT -> { NativeEngine.addText(textValue, x, y, textSize, ink()); onCommit?.invoke() }
                    else -> Unit
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (tool == Tool.LASSO && selectedIndex >= 0) {
                    NativeEngine.moveSelected(x - last.x, y - last.y)
                } else if (draft.isNotEmpty()) {
                    draft.add(Pt(x, y))
                }
                last = Pt(x, y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                when (tool) {
                    Tool.BRUSH, Tool.SMUDGE, Tool.BLUR -> {
                        if (draft.isNotEmpty()) {
                            NativeEngine.addStroke(draft.flatMap { listOf(it.x, it.y) }.toFloatArray(),
                                ink(), widthNorm() * fade)
                            draft.clear()
                            onCommit?.invoke()
                        }
                    }
                    Tool.LINE -> NativeEngine.addLine(start.x, start.y, x, y, ink(), widthNorm())
                    Tool.RECT -> NativeEngine.addRect(start.x, start.y, x, y, ink(), widthNorm(), false)
                    Tool.ELLIPSE -> NativeEngine.addEllipse(start.x, start.y, x, y, ink(), widthNorm(), false)
                    else -> Unit
                }
                if (tool == Tool.LINE || tool == Tool.RECT || tool == Tool.ELLIPSE) onCommit?.invoke()
                selectedIndex = -1
                invalidate()
                return true
            }
        }
        return true
    }

    fun undo() { NativeEngine.undo(); invalidate(); onCommit?.invoke() }
    fun clear() { NativeEngine.clear(); invalidate(); onCommit?.invoke() }
    fun deleteSelected() { NativeEngine.deleteSelected(); invalidate(); onCommit?.invoke() }
    fun copySelected(): Int { NativeEngine.copySelected(); return 1 }
    fun pasteSelected() { NativeEngine.pasteSelected(); invalidate(); onCommit?.invoke() }
    fun moveSelected(dx: Float, dy: Float) { NativeEngine.moveSelected(dx, dy); invalidate(); onCommit?.invoke() }
    fun applyRuler(value: Boolean) { ruler = value; NativeEngine.setRuler(value); invalidate() }
}
