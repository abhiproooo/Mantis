package com.mantis.animation.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import com.mantis.animation.nativebridge.NativeEngine
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.sin

/** Thin input/display surface. All geometry and rendering are done in C++. */
class CanvasView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Tool {
        BRUSH, ERASER, LASSO, FILL, TEXT, SMUDGE, BLUR, LINE, RECT, ELLIPSE,
        VECTOR_LINE, VECTOR_RECT, VECTOR_ELLIPSE, VECTOR_TRIANGLE, VECTOR_DIAMOND,
        FREEHAND, BLOB_BRUSH, INSERT_POINT, CURVE, SELECT_POINT, TRANSFORM_POINTS,
        CURVATURE, ERASE_EDGE, PAINT_BUCKET,
        MAGNET, POINT_REDUCTION, SCATTER_BRUSH, PERSPECTIVE_POINTS, SHEAR_POINTS, BEND_POINTS, NOISE
    }

    var frameIndex: Int = 0
    var aspect: Float = 16f / 9f
    var tool: Tool = Tool.BRUSH
    var color: Int = Color.BLACK
    var brushSize: Float = 12f
    var alpha: Int = 255
    var fade: Float = 1f
    var threshold: Int = 50
    var ruler: Boolean = false
    var autoFill: Boolean = false
    var autoOutline: Boolean = true
    var fillSelection: Boolean = false
    var textValue: String = "Text"
    var textSize: Float = 0.07f
    var textFont: String = "Arial"
    var simplifyValue: Int = 35
    var sharpCorners: Boolean = false
    var vectorCurvature: Int = 1 // 0 peak, 1 smooth
    var creationMode: Int = 0 // Paint Bucket+: 0 fill, 1 stroke, 2 both
    var fillColor: Int = Color.BLACK
    var strokeColor: Int = Color.BLACK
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
    private var activeVectorPath = -1
    private var activeAnchor = -1
    private var selectedVectorPath = -1

    // Two-finger viewport: pinch zoom, rotate and pan. The paper is always drawn
    // in normalised project space; this matrix only changes how it is presented.
    private val viewMatrix = Matrix()
    private val inverseMatrix = Matrix()
    private var viewScale = 1f
    private var viewRotation = 0f
    private var panX = 0f
    private var panY = 0f
    private var gestureActive = false
    private var prevFocus = Pt(0f, 0f)
    private var prevSpan = 0f
    private var prevAngle = 0f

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
    private fun inkOf(value: Int): Int = (alpha.coerceIn(0, 255) shl 24) or (value and 0x00FFFFFF)
    private fun widthNorm(): Float = (brushSize / 1000f).coerceIn(0.001f, 0.2f)
    private fun tolerance(): Float = (brushSize / paperW.coerceAtLeast(1) * 1.5f).coerceIn(0.008f, 0.05f)

    private fun toast(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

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

    private val vectorTools = setOf(
        Tool.VECTOR_LINE, Tool.VECTOR_RECT, Tool.VECTOR_ELLIPSE, Tool.VECTOR_TRIANGLE,
        Tool.VECTOR_DIAMOND, Tool.FREEHAND, Tool.BLOB_BRUSH, Tool.INSERT_POINT,
        Tool.CURVE, Tool.SELECT_POINT, Tool.TRANSFORM_POINTS, Tool.CURVATURE,
        Tool.ERASE_EDGE, Tool.PAINT_BUCKET
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        NativeEngine.vectorOverlay(tool in vectorTools)
        canvas.drawColor(Color.parseColor("#FF212121"))
        updateRect(aspect)
        rebuildViewMatrix()
        canvas.save()
        canvas.concat(viewMatrix)
        paper?.let { bmp ->
            NativeEngine.render(bmp, frameIndex)
            canvas.drawBitmap(bmp, canvasRect.left, canvasRect.top, null)
        }
        if (draft.size >= 2 || vectorDraftPreview().size >= 2) {
            previewPaint.color = ink()
            previewPaint.strokeWidth = (widthNorm() * paperW).coerceAtLeast(1f)
            val points = if (draft.size >= 2) draft else vectorDraftPreview()
            for (i in 1 until points.size) {
                canvas.drawLine(
                    canvasRect.left + points[i - 1].x * canvasRect.width(),
                    canvasRect.top + points[i - 1].y * canvasRect.height(),
                    canvasRect.left + points[i].x * canvasRect.width(),
                    canvasRect.top + points[i].y * canvasRect.height(),
                    previewPaint
                )
            }
        }
        if (selectedIndex >= 0 || selectedVectorPath >= 0) {
            canvas.drawRect(canvasRect, selectionPaint)
        }
        canvas.restore()
    }

    private fun rebuildViewMatrix() {
        val cx = width / 2f
        val cy = height / 2f
        viewMatrix.reset()
        viewMatrix.postTranslate(-cx, -cy)
        viewMatrix.postScale(viewScale, viewScale)
        viewMatrix.postRotate(viewRotation)
        viewMatrix.postTranslate(cx + panX, cy + panY)
    }

    /** Maps a raw view-space point back into the untransformed (pre-gesture) space. */
    private fun toBase(x: Float, y: Float): Pt {
        rebuildViewMatrix()
        inverseMatrix.set(viewMatrix)
        inverseMatrix.invert(inverseMatrix)
        val pts = floatArrayOf(x, y)
        inverseMatrix.mapPoints(pts)
        return Pt(pts[0], pts[1])
    }

    private fun focus(event: MotionEvent): Pt {
        val x0 = event.getX(0); val y0 = event.getY(0)
        val x1 = event.getX(1); val y1 = event.getY(1)
        return Pt((x0 + x1) / 2f, (y0 + y1) / 2f)
    }

    private fun span(event: MotionEvent): Float =
        hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0))

    private fun angle(event: MotionEvent): Float =
        Math.toDegrees(atan2((event.getY(1) - event.getY(0)).toDouble(),
            (event.getX(1) - event.getX(0)).toDouble())).toFloat()

    private fun beginGesture(event: MotionEvent) {
        gestureActive = true
        draft.clear()
        vectorPreviewEnd = null
        prevFocus = focus(event)
        prevSpan = span(event).coerceAtLeast(1f)
        prevAngle = angle(event)
        invalidate()
    }

    private fun handleGesture(event: MotionEvent) {
        if (event.pointerCount < 2) return
        val f = focus(event)
        val d = span(event)
        val a = angle(event)
        var dRot = a - prevAngle
        while (dRot > 180f) dRot -= 360f
        while (dRot < -180f) dRot += 360f
        val factor = if (prevSpan > 1f) (d / prevSpan).coerceIn(0.5f, 2f) else 1f
        applyGesture(prevFocus, f, factor, dRot)
        prevFocus = f
        prevSpan = if (d > 1f) d else prevSpan
        prevAngle = a
        invalidate()
    }

    /** Zooms/rotates around the pinch focus while keeping the touched point fixed. */
    private fun applyGesture(oldFocus: Pt, newFocus: Pt, factor: Float, dRot: Float) {
        val anchor = toBase(oldFocus.x, oldFocus.y)
        panX += newFocus.x - oldFocus.x
        panY += newFocus.y - oldFocus.y
        viewScale = (viewScale * factor).coerceIn(0.2f, 8f)
        viewRotation = (viewRotation + dRot) % 360f
        rebuildViewMatrix()
        val moved = floatArrayOf(anchor.x, anchor.y)
        viewMatrix.mapPoints(moved)
        panX += newFocus.x - moved[0]
        panY += newFocus.y - moved[1]
        rebuildViewMatrix()
    }

    fun resetView() {
        viewScale = 1f
        viewRotation = 0f
        panX = 0f
        panY = 0f
        rebuildViewMatrix()
        invalidate()
    }

    private var vectorPreviewEnd: Pt? = null
    private fun vectorDraftPreview(): List<Pt> {
        if (tool !in setOf(Tool.VECTOR_LINE, Tool.VECTOR_RECT, Tool.VECTOR_ELLIPSE,
                Tool.VECTOR_TRIANGLE, Tool.VECTOR_DIAMOND)) return emptyList()
        val end = vectorPreviewEnd ?: return emptyList()
        return listOf(start, constrain(start, end, false))
    }

    private fun constrain(a: Pt, b: Pt, shift: Boolean): Pt {
        if (!shift) return b
        if (tool == Tool.VECTOR_LINE || tool == Tool.LINE) {
            val dx = b.x - a.x
            val dy = b.y - a.y
            val len = hypot(dx, dy)
            if (len < 1e-5f) return b
            val quarter = (Math.PI / 4).toFloat()
            val angle = round(atan2(dy, dx) / quarter) * quarter
            return Pt(a.x + cos(angle) * len, a.y + sin(angle) * len)
        }
        val dx = b.x - a.x
        val dy = b.y - a.y
        val side = maxOf(abs(dx), abs(dy))
        return Pt(a.x + if (dx < 0) -side else side, a.y + if (dy < 0) -side else side)
    }

    private fun refreshVectorSelection() {
        selectedVectorPath = NativeEngine.vectorSelectedPath()
        onSelectionChanged?.invoke(selectedVectorPath)
    }

    private fun sampleColor(x: Float, y: Float): Int {
        val bmp = paper ?: return color
        NativeEngine.render(bmp, frameIndex)
        val px = (x * paperW).toInt().coerceIn(0, paperW - 1)
        val py = (y * paperH).toInt().coerceIn(0, paperH - 1)
        return bmp.getPixel(px, py)
    }

    private fun setPointHandles(pathId: Int, anchorId: Int, dx: Float, dy: Float) {
        if (pathId < 0 || anchorId < 0) return
        if (vectorCurvature == 1) NativeEngine.vectorSetHandle(pathId, anchorId, 0, -dx, -dy)
        NativeEngine.vectorSetHandle(pathId, anchorId, 1, dx, dy)
    }

    private fun hasMeta(event: MotionEvent, mask: Int) = (event.metaState and mask) == mask

    private fun paintBucket(x: Float, y: Float, event: MotionEvent) {
        val ctrl = hasMeta(event, KeyEvent.META_CTRL_ON)
        val alt = hasMeta(event, KeyEvent.META_ALT_ON)
        val shift = hasMeta(event, KeyEvent.META_SHIFT_ON)
        val mode = when {
            ctrl && !alt && !shift -> 0
            alt && !ctrl && !shift -> 1
            shift && !ctrl && !alt -> 2
            ctrl && alt && !shift -> 3
            ctrl && shift && !alt -> 4
            alt && shift && !ctrl -> 6
            else -> 5
        }
        val sampled = sampleColor(x, y)
        when (mode) {
            0 -> { fillColor = sampled; strokeColor = sampled }
            1 -> fillColor = sampled
            2 -> strokeColor = sampled
            3 -> { fillColor = sampled; createShapeFromBucket() }
            5 -> createShapeFromBucket()
            else -> Unit
        }
    }

    private fun createShapeFromBucket() {
        val fill = creationMode == 0 || creationMode == 2
        val outline = creationMode == 1 || creationMode == 2
        NativeEngine.vectorFloodSelect(last.x, last.y, false)
        NativeEngine.vectorCreateShape(fill, outline, inkOf(fillColor), inkOf(strokeColor), widthNorm())
        refreshVectorSelection()
        onCommit?.invoke()
    }

    private fun primitiveKind(): Int = when (tool) {
        Tool.VECTOR_LINE -> 0
        Tool.VECTOR_RECT -> 1
        Tool.VECTOR_ELLIPSE -> 2
        Tool.VECTOR_TRIANGLE -> 3
        Tool.VECTOR_DIAMOND -> 4
        else -> -1
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        updateRect(aspect)

        // Two fingers always drive the viewport. Starting a gesture cancels any
        // in-progress stroke so a pinch never leaves a stray mark on the paper.
        if (event.pointerCount >= 2) {
            when (event.actionMasked) {
                MotionEvent.ACTION_POINTER_DOWN -> { beginGesture(event); return true }
                MotionEvent.ACTION_MOVE -> {
                    if (!gestureActive) beginGesture(event)
                    handleGesture(event)
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> { gestureActive = true; return true }
                else -> return true
            }
        }
        if (gestureActive) {
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL) {
                gestureActive = false
                invalidate()
            }
            return true
        }

        val base = toBase(event.x, event.y)
        val x = ((base.x - canvasRect.left) / canvasRect.width().coerceAtLeast(1f)).coerceIn(0f, 1f)
        val y = ((base.y - canvasRect.top) / canvasRect.height().coerceAtLeast(1f)).coerceIn(0f, 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                start = Pt(x, y); last = start
                when (tool) {
                    Tool.BRUSH, Tool.SMUDGE, Tool.BLUR -> draft = mutableListOf(start)
                    Tool.ERASER -> {
                        selectedIndex = NativeEngine.hitTest(x, y)
                        if (selectedIndex >= 0) NativeEngine.deleteSelected()
                        else NativeEngine.vectorEraseAtMode(x, y, tolerance(), false)
                        refreshVectorSelection()
                        onSelectionChanged?.invoke(selectedIndex)
                    }
                    Tool.LASSO -> {
                        selectedIndex = NativeEngine.hitTest(x, y)
                        onSelectionChanged?.invoke(selectedIndex)
                    }
                    Tool.FILL -> { NativeEngine.fill(ink()); onCommit?.invoke() }
                    Tool.TEXT -> { NativeEngine.addText(textValue, x, y, textSize, ink()); onCommit?.invoke() }
                    Tool.VECTOR_LINE, Tool.VECTOR_RECT, Tool.VECTOR_ELLIPSE,
                    Tool.VECTOR_TRIANGLE, Tool.VECTOR_DIAMOND -> {
                        vectorPreviewEnd = start
                    }
                    Tool.FREEHAND, Tool.BLOB_BRUSH -> draft = mutableListOf(start)
                    Tool.INSERT_POINT -> {
                        activeAnchor = NativeEngine.vectorInsertAnchor(
                            x, y, vectorCurvature, true, tolerance()
                        )
                        activeVectorPath = NativeEngine.vectorSelectedPath()
                        refreshVectorSelection()
                    }
                    Tool.CURVE -> {
                        if (activeVectorPath < 0) {
                            activeVectorPath = NativeEngine.vectorBeginPath(x, y, vectorCurvature,
                                widthNorm(), autoFill, autoOutline, inkOf(fillColor), inkOf(strokeColor))
                            activeAnchor = 0
                        } else {
                            activeAnchor = NativeEngine.vectorAppendPoint(x, y, 0f, 0f, 0f, 0f,
                                vectorCurvature, widthNorm())
                        }
                        refreshVectorSelection()
                    }
                    Tool.SELECT_POINT, Tool.TRANSFORM_POINTS, Tool.CURVATURE -> {
                        NativeEngine.vectorSelectAt(
                            x, y, tolerance(), hasMeta(event, KeyEvent.META_SHIFT_ON),
                            hasMeta(event, KeyEvent.META_CTRL_ON)
                        )
                        refreshVectorSelection()
                    }
                    Tool.ERASE_EDGE -> NativeEngine.vectorEraseAtMode(x, y, tolerance(), true)
                    Tool.PAINT_BUCKET -> paintBucket(x, y, event)
                    Tool.MAGNET -> toast("Magnet: tap points to pull")
                    Tool.POINT_REDUCTION -> toast("Point Reduction: tap to simplify")
                    Tool.SCATTER_BRUSH -> toast("Scatter Brush: drag to stamp")
                    Tool.PERSPECTIVE_POINTS -> toast("Perspective Points: drag corner")
                    Tool.SHEAR_POINTS -> toast("Shear Points: drag to slant")
                    Tool.BEND_POINTS -> toast("Bend Points: drag to curve")
                    Tool.NOISE -> toast("Noise: tap to jitter")
                    else -> Unit
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                when (tool) {
                    Tool.LASSO -> if (selectedIndex >= 0) NativeEngine.moveSelected(x - last.x, y - last.y)
                    Tool.VECTOR_LINE, Tool.VECTOR_RECT, Tool.VECTOR_ELLIPSE,
                    Tool.VECTOR_TRIANGLE, Tool.VECTOR_DIAMOND -> vectorPreviewEnd = Pt(x, y)
                    Tool.BRUSH, Tool.SMUDGE, Tool.BLUR, Tool.FREEHAND, Tool.BLOB_BRUSH -> draft.add(Pt(x, y))
                    Tool.INSERT_POINT, Tool.CURVE -> setPointHandles(activeVectorPath, activeAnchor,
                        x - start.x, y - start.y)
                    Tool.SELECT_POINT, Tool.TRANSFORM_POINTS -> NativeEngine.vectorMoveSelected(x - last.x, y - last.y)
                    Tool.CURVATURE -> if (NativeEngine.vectorSelectedAnchor() >= 0)
                        setPointHandles(NativeEngine.vectorSelectedPath(), NativeEngine.vectorSelectedAnchor(),
                            x - start.x, y - start.y)
                    Tool.ERASE_EDGE -> NativeEngine.vectorEraseAtMode(x, y, tolerance(), true)
                    else -> Unit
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
                    Tool.LINE -> NativeEngine.vectorAddPrimitive(0, start.x, start.y, x, y, widthNorm(), true, true, inkOf(fillColor), inkOf(strokeColor))
                    Tool.RECT -> NativeEngine.vectorAddPrimitive(1, start.x, start.y, x, y, widthNorm(), true, true, inkOf(fillColor), inkOf(strokeColor))
                    Tool.ELLIPSE -> NativeEngine.vectorAddPrimitive(2, start.x, start.y, x, y, widthNorm(), true, true, inkOf(fillColor), inkOf(strokeColor))
                    Tool.VECTOR_LINE, Tool.VECTOR_RECT, Tool.VECTOR_ELLIPSE,
                    Tool.VECTOR_TRIANGLE, Tool.VECTOR_DIAMOND -> {
                        val end = constrain(start, vectorPreviewEnd ?: Pt(x, y),
                            hasMeta(event, KeyEvent.META_SHIFT_ON))
                        val kind = primitiveKind()
                        val fill = autoFill || creationMode == 0 || creationMode == 2
                        val outline = autoOutline || creationMode == 1 || creationMode == 2
                        NativeEngine.vectorAddPrimitive(kind, start.x, start.y, end.x, end.y,
                            widthNorm(), fill, outline, inkOf(fillColor), inkOf(strokeColor))
                        vectorPreviewEnd = null
                        refreshVectorSelection()
                        onCommit?.invoke()
                    }
                    Tool.FREEHAND -> {
                        if (draft.size >= 2) {
                            NativeEngine.vectorAddFreehand(draft.flatMap { listOf(it.x, it.y) }.toFloatArray(),
                                simplifyValue, sharpCorners, autoFill, autoOutline,
                                inkOf(fillColor), inkOf(strokeColor), widthNorm())
                            draft.clear()
                            refreshVectorSelection()
                            onCommit?.invoke()
                        }
                    }
                    Tool.BLOB_BRUSH -> {
                        if (draft.size >= 2) {
                            NativeEngine.vectorAddFreehand(draft.flatMap { listOf(it.x, it.y) }.toFloatArray(),
                                simplifyValue, sharpCorners, true, false, ink(), ink(),
                                widthNorm() * 6f)
                            draft.clear()
                            refreshVectorSelection()
                            onCommit?.invoke()
                        }
                    }
                    Tool.INSERT_POINT -> { activeAnchor = -1; refreshVectorSelection() }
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

    fun finishVectorPath(closed: Boolean = false) {
        if (activeVectorPath >= 0) NativeEngine.vectorFinishPath(closed)
        activeVectorPath = -1
        activeAnchor = -1
        refreshVectorSelection()
        onCommit?.invoke()
        invalidate()
    }

    fun cancelVectorPath() {
        if (activeVectorPath >= 0) NativeEngine.vectorCancelPath()
        activeVectorPath = -1
        activeAnchor = -1
        refreshVectorSelection()
        invalidate()
    }

    fun selectConnectedPoints() {
        NativeEngine.vectorSelectConnected()
        refreshVectorSelection(); invalidate()
    }

    fun hideSelectedPoints() {
        NativeEngine.vectorHideSelected()
        refreshVectorSelection(); invalidate()
    }

    fun showAllPoints() {
        NativeEngine.vectorShowAll()
        invalidate()
    }

    fun deleteSelectedPoints() {
        NativeEngine.vectorDeleteSelectedAnchors()
        refreshVectorSelection(); invalidate(); onCommit?.invoke()
    }

    fun splitSelectedSegment() {
        val path = NativeEngine.vectorSelectedPath()
        val segment = NativeEngine.vectorSelectedSegment()
        if (path >= 0 && segment >= 0) NativeEngine.vectorSplitSegment(path, segment, 0.5f)
        refreshVectorSelection(); invalidate(); onCommit?.invoke()
    }

    fun roundSelectedCorners(radius: Float) {
        val path = NativeEngine.vectorSelectedPath()
        if (path >= 0) NativeEngine.vectorRoundCorners(path, radius)
        invalidate(); onCommit?.invoke()
    }

    fun mergeSelectedPaths() {
        NativeEngine.vectorMergeSelected()
        refreshVectorSelection(); invalidate(); onCommit?.invoke()
    }

    fun applySelectedStyle(fill: Boolean, outline: Boolean) {
        val path = NativeEngine.vectorSelectedPath()
        if (path >= 0) NativeEngine.vectorSetStyle(
            path, inkOf(fillColor), inkOf(strokeColor), widthNorm(), fill, outline
        )
        invalidate(); onCommit?.invoke()
    }

    fun applySelectedPointWidth(width: Float) {
        val path = NativeEngine.vectorSelectedPath()
        val anchor = NativeEngine.vectorSelectedAnchor()
        if (path >= 0 && anchor >= 0) NativeEngine.vectorSetPointWidth(path, anchor, width)
        invalidate(); onCommit?.invoke()
    }

    fun applySelectedPointColor(value: Int) {
        val path = NativeEngine.vectorSelectedPath()
        val anchor = NativeEngine.vectorSelectedAnchor()
        if (path >= 0 && anchor >= 0) NativeEngine.vectorSetPointColor(path, anchor, inkOf(value))
        invalidate(); onCommit?.invoke()
    }

    fun undo() { NativeEngine.undo(); invalidate(); onCommit?.invoke() }
    fun clear() { NativeEngine.clear(); invalidate(); onCommit?.invoke() }
    fun deleteSelected() { NativeEngine.deleteSelected(); invalidate(); onCommit?.invoke() }
    fun copySelected(): Int { NativeEngine.copySelected(); return 1 }
    fun pasteSelected() { NativeEngine.pasteSelected(); invalidate(); onCommit?.invoke() }
    fun moveSelected(dx: Float, dy: Float) { NativeEngine.moveSelected(dx, dy); invalidate(); onCommit?.invoke() }
    fun applyRuler(value: Boolean) { ruler = value; NativeEngine.setRuler(value); invalidate() }
}
