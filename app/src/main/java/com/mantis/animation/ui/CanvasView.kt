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
        MAGNET, POINT_REDUCTION, SCATTER_BRUSH, PERSPECTIVE_POINTS, SHEAR_POINTS, BEND_POINTS, NOISE,
        LAYER_TRANSFORM, LAYER_ORIGIN, LAYER_ROTATE, LAYER_SHEAR, LAYER_Z,
        BONE_ADD, BONE_ROTATE, BONE_SCALE, BONE_MOVE, BIND_POINTS,
        LINE_WIDTH, STROKE_EXPOSURE, CAMERA_TRACK, CAMERA_ZOOM, CAMERA_ROTATE, CAMERA_PAN_TILT
    }

    companion object {
        // Tools that create artwork; refused on image/switch/group layers.
        private val CREATING_TOOLS = setOf(
            Tool.BRUSH, Tool.SMUDGE, Tool.BLUR, Tool.FREEHAND, Tool.BLOB_BRUSH,
            Tool.SCATTER_BRUSH, Tool.LINE, Tool.RECT, Tool.ELLIPSE,
            Tool.VECTOR_LINE, Tool.VECTOR_RECT, Tool.VECTOR_ELLIPSE,
            Tool.VECTOR_TRIANGLE, Tool.VECTOR_DIAMOND,
            Tool.CURVE, Tool.INSERT_POINT, Tool.TEXT, Tool.PAINT_BUCKET, Tool.FILL
        )
    }

    var frameIndex: Int = 0
    var aspect: Float = 16f / 9f
    var tool: Tool = Tool.BRUSH
    var color: Int = Color.BLACK
    // Raster brush size (pixels of the rendered stroke) and vector stroke
    // width are separate concepts. The Style panel edits strokeWidth, while
    // the brush/eraser options edit brushSize.
    var brushSize: Float = 12f
    var strokeWidth: Float = 2.67f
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
    // Freehand options, mirroring the reference Freehand tool: "Pixel
    // tolerance" is the minimum distance between captured points, and
    // "Angle tolerance" (simplifyValue) removes points that barely deviate.
    var simplifyValue: Int = 45
    var freehandTolerance: Int = 8
    var sharpCorners: Boolean = false
    var vectorCurvature: Int = 1 // 0 peak, 1 smooth
    var autoWeld: Boolean = true
    // When off (default), dragging one Bezier handle only bends its own side.
    var linkHandles: Boolean = false
    // Auto-key: layer edits create keys at the playhead. With it off, edits
    // change the rest pose unless the channel is already animated.
    var autoKey: Boolean = true
    // Editor aid; the native render tints neighbouring frames while it is on.
    var onionSkin: Boolean = false
    /** Draw the active layer's skeleton (the Bone tool page is open). */
    var showBoneOverlay: Boolean = false
    // Edit the stored mesh instead of the bone-deformed view.
    var editRestPose: Boolean = false
    var fillColor: Int = Color.WHITE
    var strokeColor: Int = Color.BLACK
    // Paint Bucket + creation mode: 0 fill, 1 stroke, 2 both.
    var creationMode: Int = 2
    // Editor overlay toggles. The vector workspace shows the editable
    // path/points; these control how much of that skeleton is visible.
    var showPathOverlay: Boolean = true
    // Rendered-artwork cache: renderViewport re-rasterises the whole frame
    // on every draw. When the frame/view are unchanged and no edit bumped
    // the cache, the previous bitmap is reused and only overlays redraw.
    private var artDirty = true
    private var artCacheKey: Long = 0L
    private var artCacheW = 0
    private var artCacheH = 0
    private val anchorDataCache = HashMap<Int, FloatArray>()
    private val samplePathCache = HashMap<Int, FloatArray>()
    fun bumpArtCache() { artDirty = true }
    var showHandles: Boolean = true
    // Eyedropper mode used by the Style panel: the next tap samples the paper.
    var pickColorMode: Boolean = false
    var onColorPicked: ((Int) -> Unit)? = null
    private var swallowGesture = false
    var onCommit: (() -> Unit)? = null
    var onSelectionChanged: ((Int) -> Unit)? = null

    private val canvasRect = RectF()
    private var paper: Bitmap? = null
    // Paper size on screen at the current view scale. The render target is the
    // viewport, not the paper: geometry is transformed into it, so the
    // workspace is unbounded and zooming never magnifies a raster.
    private var paperW = 0
    private var paperH = 0
    private var start = Pt(0f, 0f)
    private var last = Pt(0f, 0f)
    private var draft = mutableListOf<Pt>()
    // Layer transform drag state (Transform / Rotate / Shear / Origin tools).
    private var layerDragLayer = -1
    private var layerDragStart = Pt(0f, 0f)
    private var layerDragX = 0f
    private var layerDragY = 0f
    private var layerDragRot = 0f
    private var layerDragShear = 0f
    private var layerDragZ = 0f
    private var boneDragIndex = -1
    private var boneDragValue = 0f
    private var boneDragLastAngle = 0f
    private var boneScaleStart = 1f
    private var boneMoveStartX = 0f
    private var boneMoveStartY = 0f
    private var camDragX = 0f
    private var camDragY = 0f
    private var camDragZoom = 1f
    private var camDragRot = 0f
    private var camDragPan = 0f
    private var camDragTilt = 0f
    private var camDragAngle = 0f
    private var lineWidthPath = -1
    private var lineWidthAnchor = -1
    private var lineWidthStart = 0f
    private var lineWidthStartValue = 0f
    private var exposurePath = -1
    // Which end of the exposure range a drag edits; toggled in the options.
    var exposureEditStart: Boolean = false
    // Camera at the current frame, paper -> camera space (identity by default).
    private var cameraVals = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
    private var layerDragOX = 0.5f
    private var layerDragOY = 0.5f
    private var layerDragAngle = 0f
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
    // Space reserved on the left for the floating Tools palette. The paper is
    // centred in the remaining width instead of being covered by the panel.
    var leftInsetPx: Float = 0f
    private var gestureActive = false
    private var prevFocus = Pt(0f, 0f)
    private var prevSpan = 0f
    private var prevAngle = 0f
    // While pinching, the last rendered frame is reused and transformed
    // instead of re-rasterising the vector scene on every touch event.
    private val gestureStartMatrix = Matrix()
    private val gestureDelta = Matrix()
    private val gestureInverse = Matrix()
    // Select Points marquee, in normalised paper space.
    private var marqueeStart: Pt? = null
    private var marqueeEnd: Pt? = null
    private var marqueeAdd = false
    // Direct Bezier-handle drag (0 = in, 1 = out).
    private var handleDragWhich = -1
    // Transform Points bounding-box modes, like Moho's: 0 translate,
    // 1 scale (corner handle), 2 rotate (top handle).
    private var transformMode = 0
    private var transformCenter = Pt(0f, 0f)
    private var transformPrevDist = 1f
    private var transformPrevAngle = 0f
    private var handleDragPath = -1
    private var handleDragAnchor = -1
    private var handleAnchorPos = Pt(0f, 0f)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = android.graphics.Typeface.DEFAULT
    }

    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val boneFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val boneLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 9f * resources.displayMetrics.density
    }

    private val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFF6D00")
        style = Paint.Style.STROKE
        strokeWidth = 2f
        pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
    }
    private val pathOverlayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CC00E5FF")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val anchorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val handleLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B08BC34A")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#40000000")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#80FF6D00")
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
    }

    data class Pt(val x: Float, val y: Float)

    init {
        setWillNotDraw(false)
        isFocusable = true
    }

    private fun ink(): Int = (alpha.coerceIn(0, 255) shl 24) or (color and 0x00FFFFFF)
    private fun inkOf(value: Int): Int = (alpha.coerceIn(0, 255) shl 24) or (value and 0x00FFFFFF)
    // The width control is in pixels of the project canvas, so a line keeps
    // the same visual weight at any screen size or zoom.
    private fun widthNorm(): Float =
        (strokeWidth / NativeEngine.projectWidth().coerceAtLeast(1))
            .coerceIn(0.0003f, 0.2f)
    private fun tolerance(): Float =
        (brushSize / paperW.coerceAtLeast(1) * 3.0f).coerceIn(0.018f, 0.07f)

    /**
     * Writes one layer channel for the current edit. A key is written when
     * auto-key is on or the channel is already animated; otherwise the change
     * becomes the layer's rest value. Locked layers never change.
     */
    private fun writeLayerChannel(channel: Int, value: Float) {
        val layer = if (layerDragLayer >= 0) layerDragLayer else NativeEngine.activeLayer()
        val info = NativeEngine.layerInfo(layer).split("|")
        if ((info.getOrNull(4) ?: "0") == "1") return
        if (autoKey || NativeEngine.layerChannelHasKeys(layer, channel)) {
            NativeEngine.setLayerChannelKey(layer, channel, frameIndex, value)
        } else {
            NativeEngine.setLayerBaseValue(layer, channel, value)
        }
        invalidate()
    }

    /** Camera channels follow the same auto-key rule as layer channels. */
    private fun writeCameraChannel(channel: Int, value: Float) {
        if (autoKey || NativeEngine.cameraChannelHasKeys(channel))
            NativeEngine.setCameraKey(channel, frameIndex, value)
        else
            NativeEngine.setCameraBaseValue(channel, value)
        refreshCamera()
        invalidate()
    }

    /**
     * Moves the pivot to a point in layer space without moving the artwork:
     * the translation is compensated by (I - M)(oldOrigin - newOrigin).
     */
    private fun moveLayerOrigin(newOx: Float, newOy: Float) {
        val l = NativeEngine.activeLayer()
        val tx = NativeEngine.layerChannelValue(l, NativeEngine.CH_TX, frameIndex)
        val ty = NativeEngine.layerChannelValue(l, NativeEngine.CH_TY, frameIndex)
        val s = NativeEngine.layerChannelValue(l, NativeEngine.CH_SCALE, frameIndex)
        val rot = NativeEngine.layerChannelValue(l, NativeEngine.CH_ROT, frameIndex)
        val shear = NativeEngine.layerChannelValue(l, NativeEngine.CH_SHEAR, frameIndex)
        val ox = NativeEngine.layerChannelValue(l, NativeEngine.CH_ORIGIN_X, frameIndex)
        val oy = NativeEngine.layerChannelValue(l, NativeEngine.CH_ORIGIN_Y, frameIndex)
        val dx = ox - newOx
        val dy = oy - newOy
        val shx = dx + shear * dy
        val c = kotlin.math.cos(rot)
        val sn = kotlin.math.sin(rot)
        val mx = (shx * c - dy * sn) * s
        val my = (shx * sn + dy * c) * s
        writeLayerChannel(NativeEngine.CH_TX, tx + dx - mx)
        writeLayerChannel(NativeEngine.CH_TY, ty + dy - my)
        writeLayerChannel(NativeEngine.CH_ORIGIN_X, newOx)
        writeLayerChannel(NativeEngine.CH_ORIGIN_Y, newOy)
    }

    /** Paper point -> active layer's own coordinates (inverse world transform). */
    private fun activeLayerToLocal(px: Float, py: Float): Pt =
        layerToLocal(NativeEngine.activeLayer(), px, py)

    /** Paper point -> any layer's own coordinates (inverse world transform). */
    private fun layerToLocal(layerId: Int, px: Float, py: Float): Pt {
        val m = NativeEngine.layerWorldMatrix(layerId, frameIndex)
        if (m.size < 6) return Pt(px, py)
        val det = m[0] * m[3] - m[1] * m[2]
        if (kotlin.math.abs(det) < 1e-9f) return Pt(px, py)
        val x = px - m[4]
        val y = py - m[5]
        return Pt((m[3] * x - m[2] * y) / det, (-m[1] * x + m[0] * y) / det)
    }

    /** Layer-local point -> paper point (world transform, parents included). */
    private fun layerPoint(layerId: Int, px: Float, py: Float): Pt {
        if (layerId < 0) return Pt(px, py)
        return applyMatrix(NativeEngine.layerWorldMatrix(layerId, frameIndex), px, py)
    }

    private fun applyMatrix(m: FloatArray, px: Float, py: Float): Pt =
        if (m.size < 6) Pt(px, py)
        else Pt(m[0] * px + m[2] * py + m[4], m[1] * px + m[3] * py + m[5])

    private fun applyLinear(m: FloatArray, vx: Float, vy: Float): Pt =
        if (m.size < 6) Pt(vx, vy)
        else Pt(m[0] * vx + m[2] * vy, m[1] * vx + m[3] * vy)

    /**
     * Freehand "Pixel tolerance": ignore touch samples that are closer to the
     * previous point than the configured distance. This is what keeps a single
     * stroke from producing a point for every touch event.
     */
    private fun addDraftPoint(x: Float, y: Float) {
        val last = draft.lastOrNull()
        val minStep = (freehandTolerance.toFloat() / paperW.coerceAtLeast(1))
            .coerceIn(0.002f, 0.05f)
        if (last == null || hypot(x - last.x, y - last.y) >= minStep) {
            draft.add(Pt(x, y))
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    private fun updateRect(ratio: Float) {
        val density = resources.displayMetrics.density
        val padX = 16f * density
        val padY = 20f * density
        val left = leftInsetPx.coerceIn(0f, width.toFloat() * 0.72f)
        val availW = (width.toFloat() - left).coerceAtLeast(1f)
        var w = availW - padX * 2
        var h = w / ratio
        if (h > height - padY * 2) { h = height.toFloat() - padY * 2; w = h * ratio }
        if (w <= 0f || h <= 0f) { w = availW; h = height.toFloat() }
        val x = left + (availW - w) / 2f
        val y = (height - h) / 2f
        canvasRect.set(x, y, x + w, y + h)
        paperW = w.toInt().coerceAtLeast(1)
        paperH = h.toInt().coerceAtLeast(1)
        val iw = width.coerceAtLeast(1)
        val ih = height.coerceAtLeast(1)
        if (paper == null || paper?.width != iw || paper?.height != ih) {
            paper = Bitmap.createBitmap(iw, ih, Bitmap.Config.ARGB_8888)
        }
    }

    private val vectorTools = setOf(
        Tool.VECTOR_LINE, Tool.VECTOR_RECT, Tool.VECTOR_ELLIPSE, Tool.VECTOR_TRIANGLE,
        Tool.VECTOR_DIAMOND, Tool.FREEHAND, Tool.BLOB_BRUSH, Tool.INSERT_POINT,
        Tool.CURVE, Tool.SELECT_POINT, Tool.TRANSFORM_POINTS, Tool.CURVATURE,
        Tool.ERASE_EDGE, Tool.PAINT_BUCKET, Tool.MAGNET, Tool.POINT_REDUCTION,
        Tool.SCATTER_BRUSH, Tool.PERSPECTIVE_POINTS, Tool.SHEAR_POINTS,
        Tool.BEND_POINTS, Tool.NOISE, Tool.LINE_WIDTH, Tool.STROKE_EXPOSURE,
        Tool.BIND_POINTS
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        NativeEngine.vectorOverlay(false)
        canvas.drawColor(Color.WHITE)
        updateRect(aspect)
        rebuildViewMatrix()
        refreshCamera()
        val fc = NativeEngine.frameCount()
        if (fc > 0 && frameIndex >= fc) {
            frameIndex = NativeEngine.currentFrame().coerceIn(0, fc - 1)
        }
        paper?.let { bmp ->
            if (gestureActive) {
                // Cheap path: reuse the last render and just move/scale it.
                gestureInverse.set(gestureStartMatrix)
                gestureInverse.invert(gestureInverse)
                gestureDelta.set(gestureInverse)
                gestureDelta.postConcat(viewMatrix)
                canvas.drawBitmap(bmp, gestureDelta, null)
            } else {
                renderViewport(bmp)
                canvas.drawBitmap(bmp, 0f, 0f, null)
            }
        }
        // Draft/preview strokes, in view space.
        if (draft.size >= 2 || vectorDraftPreview().size >= 2) {
            previewPaint.color = ink()
            previewPaint.strokeWidth =
                (widthNorm() * paperW * viewScale).coerceAtLeast(1f)
            val points = if (draft.size >= 2) draft else vectorDraftPreview()
            for (i in 1 until points.size) {
                val p0 = viewPoint(points[i - 1].x, points[i - 1].y)
                val p1 = viewPoint(points[i].x, points[i].y)
                canvas.drawLine(p0.x, p0.y, p1.x, p1.y, previewPaint)
            }
        }
        drawViewportFrame(canvas)
        // Faint centre cross so the workspace origin is always visible.
        val centre = viewPoint(0.5f, 0.5f)
        val arm = 7f * resources.displayMetrics.density
        centerPaint.strokeWidth = 1.2f * resources.displayMetrics.density
        canvas.drawLine(centre.x - arm, centre.y, centre.x + arm, centre.y, centerPaint)
        canvas.drawLine(centre.x, centre.y - arm, centre.x, centre.y + arm, centerPaint)
        drawBoneOverlay(canvas)
        drawVectorEditorOverlay(canvas)
    }

    /**
     * Rasterise the frame through the current view transform into the
     * viewport bitmap. No scaling happens afterwards, so vector edges are
     * exact at any zoom level.
     */
    private fun renderViewport(bmp: Bitmap) {
        val v = FloatArray(9)
        viewMatrix.getValues(v)
        val pw = canvasRect.width()
        val ph = canvasRect.height()
        // view ∘ paperRect ∘ camera, expanded so the native renderer gets the
        // final paper -> pixel transform in one step.
        val ca = cameraVals[0]; val cb = cameraVals[1]
        val cc = cameraVals[2]; val cd = cameraVals[3]
        val ce = cameraVals[4]; val cf = cameraVals[5]
        val a = v[0] * pw * ca + v[1] * ph * cb
        val c = v[0] * pw * cc + v[1] * ph * cd
        val e = v[0] * (pw * ce + canvasRect.left) +
            v[1] * (ph * cf + canvasRect.top) + v[2]
        val b = v[3] * pw * ca + v[4] * ph * cb
        val d = v[3] * pw * cc + v[4] * ph * cd
        val f = v[3] * (pw * ce + canvasRect.left) +
            v[4] * (ph * cf + canvasRect.top) + v[5]
        val camZoom = kotlin.math.sqrt(
            kotlin.math.abs(ca * cd - cb * cc)).coerceIn(0.05f, 20f)
        val stroke = pw * viewScale * camZoom / bmp.width.coerceAtLeast(1)
        var cacheKey = frameIndex.toLong()
        for (v in floatArrayOf(a, b, c, d, e, f, stroke)) {
            cacheKey = cacheKey * 31 + v.toRawBits().toLong()
        }
        cacheKey = cacheKey * 31 + (if (onionSkin) 1L else 0L)
        cacheKey = cacheKey * 31 + (if (editRestPose) 1L else 0L)
        if (!artDirty && cacheKey == artCacheKey &&
            bmp.width == artCacheW && bmp.height == artCacheH) {
            return
        }
        NativeEngine.renderWorkspace(bmp, frameIndex, a, b, c, d, e, f, stroke)
        artCacheKey = cacheKey
        artCacheW = bmp.width
        artCacheH = bmp.height
        artDirty = false
        anchorDataCache.clear()
        samplePathCache.clear()
        // Text is painted by Android into the same bitmap with the same
        // matrix, so it lines up with the artwork and zooms crisply.
        val base = Matrix().apply {
            setValues(floatArrayOf(a, c, e, b, d, f, 0f, 0f, 1f))
        }
        FrameText.draw(Canvas(bmp), FrameText.parse(NativeEngine.frameTexts(frameIndex)),
            frameIndex, base, textPaint)
    }

    /**
     * Fixed viewport border, glued to the screen: the canvas moves inside it
     * when pinching or panning, the border itself never moves.
     */
    private fun drawViewportFrame(canvas: Canvas) {
        val density = resources.displayMetrics.density
        val inset = 1.5f * density
        framePaint.strokeWidth = 1.2f * density
        framePaint.pathEffect = DashPathEffect(floatArrayOf(8f * density, 6f * density), 0f)
        canvas.drawRect(inset, inset, width - inset, height - inset, framePaint)
    }

    /**
     * Vector workspace overlay: the editable path is a thin cyan line,
     * anchors are visible squares/dots, and selected points show their Bezier
     * handles. Drawn after the view matrix is restored so points stay the same
     * size at every zoom level.
     */
    private fun drawVectorEditorOverlay(canvas: Canvas) {
        if (tool !in vectorTools) return
        val density = resources.displayMetrics.density
        // Moho-like scale: points and path lines are much smaller/thinner
        // than the artwork stroke (hit tolerance is separate, so small
        // dots stay tappable). Anchor radius ~2dp at any zoom.
        val anchorOuter = 1.9f * density
        val anchorInner = 1.1f * density
        val handleRadius = 1.5f * density
        pathOverlayPaint.strokeWidth = 0.7f * density
        handleLinePaint.strokeWidth = 0.7f * density
        selectionPaint.strokeWidth = 0.9f * density
        selectionPaint.pathEffect = DashPathEffect(floatArrayOf(7f * density, 5f * density), 0f)

        val pathCount = NativeEngine.vectorPathCount()
        val activeLayer = NativeEngine.activeLayer()
        // Points/path lines only for the active layer's subtree: drawing
        // every layer at once buries the artwork under anchor dots.
        val overlayLayers = HashSet<Int>()
        overlayLayers.add(activeLayer)
        for (lid in 0 until NativeEngine.layerCount()) {
            var cur = NativeEngine.layerInfo(lid).split("|")
                .getOrNull(3)?.toIntOrNull() ?: -1
            var guard2 = 0
            while (cur >= 0 && guard2++ < NativeEngine.layerCount()) {
                if (cur == activeLayer) { overlayLayers.add(lid); break }
                cur = NativeEngine.layerInfo(cur).split("|")
                    .getOrNull(3)?.toIntOrNull() ?: -1
            }
        }
        for (pathId in 0 until pathCount) {
            val pathSelected = NativeEngine.vectorPathSelected(pathId)
            val layerId = NativeEngine.vectorPathLayer(pathId)
            // Only the active subtree's points are shown (see above), and
            // hidden switch alternatives are not drawn as art, so their
            // anchors must not pile up on the visible ones either. The
            // active layer itself is exempt in both rules.
            if (layerId >= 0 && layerId !in overlayLayers) continue
            if (layerId >= 0 && layerId != activeLayer &&
                !NativeEngine.layerVisibleAt(layerId, frameIndex)) continue
            val lm = if (layerId >= 0)
                NativeEngine.layerWorldMatrix(layerId, frameIndex) else FloatArray(0)
            val anchors = anchorDataCache.getOrPut(pathId) { NativeEngine.vectorAnchorData(pathId) }

            if (showPathOverlay) {
                val sample = samplePathCache.getOrPut(pathId) { NativeEngine.vectorSamplePath(pathId) }
                if (sample.size >= 4) {
                    val path = android.graphics.Path()
                    var first = true
                    var i = 0
                    while (i + 1 < sample.size) {
                        val lp = applyMatrix(lm, sample[i], sample[i + 1])
                        val v = viewPoint(lp.x, lp.y)
                        if (first) { path.moveTo(v.x, v.y); first = false }
                        else path.lineTo(v.x, v.y)
                        i += 2
                    }
                    pathOverlayPaint.color = if (pathSelected)
                        Color.parseColor("#FFFF6D00") else Color.parseColor("#CC00E5FF")
                    canvas.drawPath(path, pathOverlayPaint)
                }
            }

            // With the path overlay off only the art is shown: no anchors,
            // no handles, no bounds. The marquee below stays visible.
            if (showPathOverlay) {
            var i = 0
            while (i + 7 < anchors.size) {
                val ax = anchors[i]
                val ay = anchors[i + 1]
                val inX = anchors[i + 2]
                val inY = anchors[i + 3]
                val outX = anchors[i + 4]
                val outY = anchors[i + 5]
                val anchorSelected = anchors[i + 6] > 0.5f
                val hidden = anchors[i + 7] > 0.5f
                if (!hidden) {
                    val ap = applyMatrix(lm, ax, ay)
                    val inV = applyLinear(lm, inX, inY)
                    val outV = applyLinear(lm, outX, outY)
                    val p = viewPoint(ap.x, ap.y)
                    val inP = viewPoint(ap.x + inV.x, ap.y + inV.y)
                    val outP = viewPoint(ap.x + outV.x, ap.y + outV.y)
                    // Only the selected point shows its Bezier handles. Showing
                    // handles on every anchor makes a normal stroke look like it
                    // has twice as many points as it really does.
                    if (showHandles && anchorSelected) {
                        // Zero-length handles sit exactly on the anchor; drawing
                        // them puts phantom yellow dots on every peak point.
                        anchorFillPaint.color = Color.parseColor("#FFFFEB3B")
                        if (hypot(inX, inY) > 0.0012f) {
                            canvas.drawLine(p.x, p.y, inP.x, inP.y, handleLinePaint)
                            canvas.drawCircle(inP.x, inP.y, handleRadius, anchorFillPaint)
                        }
                        if (hypot(outX, outY) > 0.0012f) {
                            canvas.drawLine(p.x, p.y, outP.x, outP.y, handleLinePaint)
                            canvas.drawCircle(outP.x, outP.y, handleRadius, anchorFillPaint)
                        }
                    }
                    anchorFillPaint.color = Color.WHITE
                    canvas.drawCircle(p.x, p.y, anchorOuter, anchorFillPaint)
                    anchorFillPaint.color = when {
                        anchorSelected -> Color.parseColor("#FFFF6D00")
                        pathSelected -> Color.parseColor("#FFFF9800")
                        else -> Color.parseColor("#FF00E5FF")
                    }
                    canvas.drawCircle(p.x, p.y, anchorInner, anchorFillPaint)
                }
                i += 8
            }

            if (pathSelected && tool == Tool.TRANSFORM_POINTS) {
                val b = NativeEngine.vectorPathBounds(pathId)
                if (b.size == 4) {
                    val c0 = applyMatrix(lm, b[0], b[1])
                    val c1 = applyMatrix(lm, b[2], b[1])
                    val c2 = applyMatrix(lm, b[2], b[3])
                    val c3 = applyMatrix(lm, b[0], b[3])
                    val tl = viewPoint(c0.x, c0.y)
                    val tr = viewPoint(c1.x, c1.y)
                    val br = viewPoint(c2.x, c2.y)
                    val bl = viewPoint(c3.x, c3.y)
                    val box = android.graphics.Path()
                    box.moveTo(tl.x, tl.y)
                    box.lineTo(tr.x, tr.y)
                    box.lineTo(br.x, br.y)
                    box.lineTo(bl.x, bl.y)
                    box.close()
                    canvas.drawPath(box, selectionPaint)
                    if (tool == Tool.TRANSFORM_POINTS) {
                        val hs = 2.4f * density
                        anchorFillPaint.color = Color.WHITE
                        for (c in listOf(tl, tr, br, bl))
                            canvas.drawRect(c.x - hs, c.y - hs, c.x + hs, c.y + hs,
                                anchorFillPaint)
                        val topMid = Pt((tl.x + tr.x) / 2f, (tl.y + tr.y) / 2f)
                        val rot = Pt(topMid.x, topMid.y - 22f * density)
                        canvas.drawLine(topMid.x, topMid.y, rot.x, rot.y, selectionPaint)
                        canvas.drawCircle(rot.x, rot.y, hs + 1.5f * density,
                            anchorFillPaint)
                    }
                }
            }
            }
        }

        // Marquee rectangle while dragging with Select Points.
        val ms = marqueeStart
        val me = marqueeEnd
        if (ms != null && me != null) {
            val active = NativeEngine.activeLayer()
            val s0 = layerPoint(active, ms.x, ms.y)
            val e0 = layerPoint(active, me.x, me.y)
            val a = viewPoint(s0.x, s0.y)
            val b = viewPoint(e0.x, e0.y)
            canvas.drawRect(minOf(a.x, b.x), minOf(a.y, b.y),
                maxOf(a.x, b.x), maxOf(a.y, b.y), selectionPaint)
        }
    }

    /**
     * Bones of the active layer, drawn in view space: faint rest pose, solid
     * posed bone, a head circle and a tail triangle. The selected bone is
     * orange and shows its influence radius.
     */
    /** Bone under the finger (whole segment), or -1. */
    // boneInfo JNI strings are rebuilt per bone; the overlay used to split
    // one per bone per frame. Cache for a short TTL (settings edits are
    // picked up within a quarter second).
    private var boneInfoCacheLayer = -1
    private var boneInfoCacheAt = 0L
    private var boneInfoCache: List<List<String>> = emptyList()

    private fun boneInfosCached(layer: Int, count: Int): List<List<String>> {
        val now = System.currentTimeMillis()
        if (layer != boneInfoCacheLayer || boneInfoCache.size != count ||
            now - boneInfoCacheAt > 250) {
            boneInfoCache = (0 until count).map {
                NativeEngine.boneInfo(layer, it).split("|")
            }
            boneInfoCacheLayer = layer
            boneInfoCacheAt = now
        }
        return boneInfoCache
    }

    private fun warnIfNoBones(layer: Int): Boolean {
        if (NativeEngine.boneCount(layer) > 0) return false
        toast("No bones on this layer — use Add Bone first")
        return true
    }

    private fun nearestBone(x: Float, y: Float): Int {
        val layer = NativeEngine.activeLayer()
        val count = NativeEngine.boneCount(layer)
        val data = NativeEngine.boneData(layer, frameIndex)
        var best = -1
        var bestDist = Float.MAX_VALUE
        for (i in 0 until count) {
            val o = i * 12
            if (o + 8 >= data.size) break
            val info = boneInfosCached(layer, count).getOrNull(i)
                ?: NativeEngine.boneInfo(layer, i).split("|")
            if ((info.getOrNull(10) ?: "0") == "1") continue
            val d = segmentDistance(x, y, data[o + 5], data[o + 6], data[o + 7], data[o + 8])
            if (d < bestDist) { bestDist = d; best = i }
        }
        return if (best >= 0 && bestDist < tolerance() * 2.5f) best else -1
    }

    /**
     * Nearest bone on ANY bone layer, for bone tools: a rig's bones usually
     * live on a bone layer that is not the active artwork layer (in the
     * bundled samples the Head layer), and picking must find them anyway.
     * Coordinates arrive in active-layer space and are converted per layer.
     * Returns (layerId, boneIndex), boneIndex -1 when nothing is in reach.
     */
    private fun nearestBoneAny(x: Float, y: Float): Pair<Int, Int> {
        val paper = layerPoint(NativeEngine.activeLayer(), x, y)
        var bestLayer = -1
        var best = -1
        var bestDist = Float.MAX_VALUE
        for (lid in 0 until NativeEngine.layerCount()) {
            val count = NativeEngine.boneCount(lid)
            if (count == 0) continue
            val data = NativeEngine.boneData(lid, frameIndex)
            val lp = layerToLocal(lid, paper.x, paper.y)
            for (i in 0 until count) {
                val o = i * 12
                if (o + 8 >= data.size) break
                val info = boneInfosCached(lid, count).getOrNull(i)
                    ?: NativeEngine.boneInfo(lid, i).split("|")
                if ((info.getOrNull(10) ?: "0") == "1") continue
                val d = segmentDistance(lp.x, lp.y, data[o + 5], data[o + 6], data[o + 7], data[o + 8])
                if (d < bestDist) { bestDist = d; bestLayer = lid; best = i }
            }
        }
        return if (best >= 0 && bestDist < tolerance() * 2.5f) bestLayer to best else -1 to -1
    }

    /** Distance from a point to a segment, for bone picking. */
    private fun segmentDistance(px: Float, py: Float, ax: Float, ay: Float,
                                bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 > 1e-9f)
            (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f) else 0f
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    private fun drawBoneOverlay(canvas: Canvas) {
        // The Bone page shows the skeleton whatever the active tool, so bind
        // and weight work happens against a visible rig.
        if (!showBoneOverlay && tool != Tool.BONE_ADD && tool != Tool.BONE_ROTATE &&
            tool != Tool.BIND_POINTS) return
        // Every bone layer's skeleton is drawn (active layer full, others
        // faint): rigs keep bones on a dedicated Head layer while artwork
        // layers are active, and the bones must stay visible then too.
        val activeLayerId = NativeEngine.activeLayer()
        for (layer in 0 until NativeEngine.layerCount()) {
        val count = NativeEngine.boneCount(layer)
        if (count == 0) continue
        val data = NativeEngine.boneData(layer, frameIndex)
        val world = NativeEngine.layerWorldMatrix(layer, frameIndex)
        if (world.size < 6) continue
        fun toView(x: Float, y: Float): Pt {
            val px = world[0] * x + world[2] * y + world[4]
            val py = world[1] * x + world[3] * y + world[5]
            return viewPoint(px, py)
        }
        val density = resources.displayMetrics.density
        val selected = NativeEngine.selectedBone()
        // Bones outside the active Vitruvian set do not deform the art, so
        // they are drawn faintly instead of competing with the live rig.
        val activeSet = Math.round(NativeEngine.layerChannelValue(layer,
            NativeEngine.CH_BONE_SET, frameIndex)).toInt()
        for (i in 0 until count) {
            val o = i * 12
            if (o + 11 >= data.size) break
            val poseH = toView(data[o + 5], data[o + 6])
            val poseT = toView(data[o + 7], data[o + 8])
            val restH = toView(data[o + 1], data[o + 2])
            val restT = toView(data[o + 3], data[o + 4])
            val active = i == selected
            val isPin = data[o + 11] < 1e-5f
            val boneInfo = boneInfosCached(layer, count).getOrNull(i)
                ?: NativeEngine.boneInfo(layer, i).split("|")
            // Hidden bones still deform; shy bones are also out of the way of
            // picking, which is how rigs keep control bones from being grabbed.
            if ((boneInfo.getOrNull(9) ?: "0") == "1") continue
            if ((boneInfo.getOrNull(10) ?: "0") == "1") continue
            val boneSet = boneInfo.getOrNull(8)?.toIntOrNull() ?: 0
            val inSet = boneSet == activeSet
            val boneColor = boneInfo.getOrNull(11)?.toIntOrNull() ?: 0
            // Rest pose stays faint so a pose reads against it.
            bonePaint.color = Color.parseColor("#55FFFFFF")
            bonePaint.strokeWidth = 1f * density
            canvas.drawLine(restH.x, restH.y, restT.x, restT.y, bonePaint)
            var poseColor = when {
                !inSet -> Color.parseColor("#33FFFFFF")
                active -> Color.parseColor("#FFFF6D00")
                boneColor != 0 -> boneColor
                else -> Color.parseColor("#FF90A4AE")
            }
            if (layer != activeLayerId && inSet)
                poseColor = Color.argb(85, Color.red(poseColor),
                    Color.green(poseColor), Color.blue(poseColor))
            bonePaint.color = poseColor
            bonePaint.strokeWidth = 2f * density
            if (!inSet) {
                canvas.drawLine(poseH.x, poseH.y, poseT.x, poseT.y, bonePaint)
                continue
            }
            if (isPin) {
                // A pin has no direction: show it as a ring instead of a bone.
                canvas.drawCircle(poseH.x, poseH.y, 5f * density, bonePaint)
                canvas.drawLine(poseH.x - 7 * density, poseH.y,
                    poseH.x + 7 * density, poseH.y, bonePaint)
                canvas.drawLine(poseH.x, poseH.y - 7 * density,
                    poseH.x, poseH.y + 7 * density, bonePaint)
            } else {
                // Moho-style bone: a filled tapered shape, wide at the head
                // joint and narrowing to a point at the tail, with a dark
                // outline and joint circles -- recognisable at a glance
                // against the artwork, like Moho's bone layer display.
                val dx = poseT.x - poseH.x
                val dy = poseT.y - poseH.y
                val len = hypot(dx, dy)
                if (len > 1f) {
                    val ux = dx / len; val uy = dy / len
                    val px = -uy; val py = ux
                    val w0 = 4.2f * density
                    val w1 = 2.4f * density
                    val mx = poseH.x + ux * len * 0.32f
                    val my = poseH.y + uy * len * 0.32f
                    val shape = android.graphics.Path().apply {
                        moveTo(poseH.x + px * w0, poseH.y + py * w0)
                        lineTo(mx + px * w1, my + py * w1)
                        lineTo(poseT.x, poseT.y)
                        lineTo(mx - px * w1, my - py * w1)
                        lineTo(poseH.x - px * w0, poseH.y - py * w0)
                        close()
                    }
                    boneFillPaint.color = Color.argb(200,
                        Color.red(poseColor), Color.green(poseColor),
                        Color.blue(poseColor))
                    canvas.drawPath(shape, boneFillPaint)
                    bonePaint.color = Color.argb(170, 0, 0, 0)
                    bonePaint.strokeWidth = 1f * density
                    canvas.drawPath(shape, bonePaint)
                    boneFillPaint.color = poseColor
                    canvas.drawCircle(poseH.x, poseH.y, 3.6f * density, boneFillPaint)
                    bonePaint.color = Color.argb(220, 255, 255, 255)
                    canvas.drawCircle(poseH.x, poseH.y, 3.6f * density, bonePaint)
                    boneFillPaint.color = poseColor
                    canvas.drawCircle(poseT.x, poseT.y, 2.1f * density, boneFillPaint)
                }
            }
            // Label bones flagged to show their name, plus the selected one.
            if (layer == activeLayerId &&
                (active || (boneInfo.getOrNull(18) ?: "0") == "1")) {
                boneLabelPaint.color = Color.parseColor(
                    if (active) "#FFFFB74D" else "#E0FFFFFF")
                canvas.drawText(boneInfo.getOrNull(0) ?: "",
                    poseH.x + 6f * density, poseH.y - 6f * density, boneLabelPaint)
            }
            if (active && layer == activeLayerId) {
                // Influence radius: points inside it follow this bone.
                bonePaint.color = Color.parseColor("#33FF6D00")
                bonePaint.strokeWidth = 1f * density
                val r = data[o + 9]
                val edge = toView(data[o + 5] + r, data[o + 6])
                val radius = hypot(edge.x - poseH.x, edge.y - poseH.y)
                canvas.drawCircle(poseH.x, poseH.y, radius, bonePaint)
            }
        }
        } // bone layers loop
    }

    private fun refreshCamera() {
        val m = NativeEngine.cameraMatrix(frameIndex)
        if (m.size >= 6) cameraVals = m
    }

    private fun viewPoint(nx: Float, ny: Float): Pt {
        // Paper coordinates first pass through the camera, then the paper rect
        // inside the viewport, then the workspace view.
        val cx = cameraVals[0] * nx + cameraVals[2] * ny + cameraVals[4]
        val cy = cameraVals[1] * nx + cameraVals[3] * ny + cameraVals[5]
        val pts = floatArrayOf(
            canvasRect.left + cx * canvasRect.width(),
            canvasRect.top + cy * canvasRect.height()
        )
        viewMatrix.mapPoints(pts)
        return Pt(pts[0], pts[1])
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
        rebuildViewMatrix()
        gestureStartMatrix.set(viewMatrix)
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
        val factor = if (prevSpan > 1f) (d / prevSpan).coerceIn(0.5f, 2f) else 1f
        // Pinch only zooms and pans. Rotating here tilted the canvas by
        // accident; rotation belongs to the Camera controls.
        applyGesture(prevFocus, f, factor, 0f)
        prevFocus = f
        prevSpan = if (d > 1f) d else prevSpan
        prevAngle = a
        invalidate()
    }

    /** Zooms/pans around the pinch focus while keeping the touched point fixed. */
    private fun applyGesture(oldFocus: Pt, newFocus: Pt, factor: Float, dRot: Float) {
        val anchor = toBase(oldFocus.x, oldFocus.y)
        panX += newFocus.x - oldFocus.x
        panY += newFocus.y - oldFocus.y
        // Effectively infinite: wide bounds only guard the matrix from
        // degenerating to zero or infinity.
        viewScale = (viewScale * factor).coerceIn(0.0001f, 10000f)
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

    /** Zoom around the centre of the visible drawing area. */
    /**
     * Frame the selected path in the viewport (AE_ZoomSelection): the view
     * offset and zoom are set so the selection fills the screen with a small
     * margin. Falls back to the original view when nothing is selected.
     */
    fun zoomToSelection() {
        updateRect(aspect)
        val path = NativeEngine.vectorSelectedPath()
        val b = if (path >= 0) NativeEngine.vectorPathBounds(path) else FloatArray(0)
        if (b.size != 4) { resetView(); return }
        val wN = (b[2] - b[0]).coerceAtLeast(1e-4f) * 1.1f
        val hN = (b[3] - b[1]).coerceAtLeast(1e-4f) * 1.1f
        val scale = minOf(
            width / (wN * canvasRect.width().coerceAtLeast(1f)),
            height / (hN * canvasRect.height().coerceAtLeast(1f))
        ).coerceIn(0.0001f, 10000f)
        val centerX = canvasRect.left + (b[0] + b[2]) * 0.5f * canvasRect.width()
        val centerY = canvasRect.top + (b[1] + b[3]) * 0.5f * canvasRect.height()
        viewScale = scale
        viewRotation = 0f
        panX = -scale * (centerX - width / 2f)
        panY = -scale * (centerY - height / 2f)
        rebuildViewMatrix()
        invalidate()
    }

    fun zoomBy(factor: Float) {
        val cx = leftInsetPx + (width - leftInsetPx) / 2f
        val cy = height / 2f
        val anchor = toBase(cx, cy)
        viewScale = (viewScale * factor).coerceIn(0.0001f, 10000f)
        rebuildViewMatrix()
        val moved = floatArrayOf(anchor.x, anchor.y)
        viewMatrix.mapPoints(moved)
        panX += cx - moved[0]
        panY += cy - moved[1]
        rebuildViewMatrix()
        invalidate()
    }

    fun fitView() = resetView()

    /** Drop any in-progress stroke preview when switching tools. */
    fun clearPreview() {
        draft.clear()
        vectorPreviewEnd = null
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
        syncStyleFromSelection()
        onSelectionChanged?.invoke(selectedVectorPath)
    }

    /** Mirror the selected path's style into the editor's Fill/Stroke fields. */
    private fun syncStyleFromSelection() {
        val path = NativeEngine.vectorSelectedPath()
        if (path < 0) return
        val info = NativeEngine.vectorPathInfo(path)
        if (info.size < 12) return
        fillColor = Color.argb(
            info[3].toInt().coerceIn(0, 255), info[0].toInt().coerceIn(0, 255),
            info[1].toInt().coerceIn(0, 255), info[2].toInt().coerceIn(0, 255))
        strokeColor = Color.argb(
            info[7].toInt().coerceIn(0, 255), info[4].toInt().coerceIn(0, 255),
            info[5].toInt().coerceIn(0, 255), info[6].toInt().coerceIn(0, 255))
        strokeWidth = info[8].coerceIn(0.5f, 100f)
        autoFill = info[9] > 0.5f
        autoOutline = info[10] > 0.5f
    }

    private fun sampleColor(x: Float, y: Float): Int {
        val bmp = paper ?: return color
        renderViewport(bmp)
        val p = viewPoint(x, y)
        val px = p.x.toInt().coerceIn(0, bmp.width - 1)
        val py = p.y.toInt().coerceIn(0, bmp.height - 1)
        return bmp.getPixel(px, py)
    }

    private fun setPointHandles(pathId: Int, anchorId: Int, dx: Float, dy: Float) {
        if (pathId < 0 || anchorId < 0) return
        // Peak points have no handles by definition; dragging after placing
        // one must not grow a one-sided Bezier handle.
        if (vectorCurvature == 0) return
        if (vectorCurvature == 1)
            NativeEngine.vectorSetHandle(pathId, anchorId, 0, -dx, -dy, linkHandles)
        NativeEngine.vectorSetHandle(pathId, anchorId, 1, dx, dy, linkHandles)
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
            // AM_Paint_Bucket mode 4: pick stroke colour and create shape
            // (mode 6 is explicitly a no-op in the reference).
            4 -> { strokeColor = sampled; createShapeFromBucket() }
            5 -> createShapeFromBucket()
            else -> Unit
        }
    }

    private fun createShapeFromBucket() {
        val id = NativeEngine.vectorFloodSelect(last.x, last.y, false)
        if (id < 0) {
            toast("Tap inside a closed shape")
            return
        }
        val fill = creationMode == 0 || creationMode == 2
        val outline = creationMode == 1 || creationMode == 2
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

    /** True when the tap is close enough to one of the path's anchors. */
    private fun nearAnchor(pathId: Int, x: Float, y: Float, radius: Float): Boolean {
        val data = NativeEngine.vectorAnchorData(pathId)
        var i = 0
        while (i + 7 < data.size) {
            if (data[i + 7] < 0.5f && hypot(x - data[i], y - data[i + 1]) <= radius) return true
            i += 8
        }
        return false
    }

    /** True when the tap is inside the selected path's bounding box. */
    private fun insideSelectedBounds(pathId: Int, x: Float, y: Float, pad: Float): Boolean {
        val b = NativeEngine.vectorPathBounds(pathId)
        if (b.size != 4) return false
        return x >= b[0] - pad && x <= b[2] + pad &&
            y >= b[1] - pad && y <= b[3] + pad
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        updateRect(aspect)
        refreshCamera()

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

        // Swallow the rest of an eyedropper tap so it cannot also start a
        // stroke or create a zero-size shape on release.
        if (swallowGesture) {
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL) {
                swallowGesture = false
            }
            return true
        }

        val base = toBase(event.x, event.y)
        // No 0..1 clamp: the workspace extends around the paper, so drawing
        // outside the camera frame is allowed.
        var x = (base.x - canvasRect.left) / canvasRect.width().coerceAtLeast(1f)
        var y = (base.y - canvasRect.top) / canvasRect.height().coerceAtLeast(1f)

        // Tools edit the document, not the camera: undo the camera framing.
        // Camera tools act in camera space themselves.
        if (tool != Tool.CAMERA_TRACK && tool != Tool.CAMERA_ZOOM &&
            tool != Tool.CAMERA_ROTATE && tool != Tool.CAMERA_PAN_TILT) {
            val det = cameraVals[0] * cameraVals[3] - cameraVals[1] * cameraVals[2]
            if (kotlin.math.abs(det) > 1e-9f) {
                val dx = x - cameraVals[4]
                val dy = y - cameraVals[5]
                x = (cameraVals[3] * dx - cameraVals[2] * dy) / det
                y = (-cameraVals[1] * dx + cameraVals[0] * dy) / det
            }
        }

        // Style panel eyedropper: consume the next tap as a color sample.
        if (pickColorMode && event.actionMasked == MotionEvent.ACTION_DOWN) {
            val picked = sampleColor(x, y)
            pickColorMode = false
            swallowGesture = true
            onColorPicked?.invoke(picked)
            invalidate()
            return true
        }

        // Editing happens in layer space: a transformed layer draws and
        // hit-tests in its own coordinates, and the render applies the same
        // transform, so the stroke lands under the finger.
        if (tool != Tool.LAYER_TRANSFORM && tool != Tool.LAYER_ORIGIN &&
            tool != Tool.LAYER_ROTATE && tool != Tool.LAYER_SHEAR &&
            tool != Tool.LAYER_Z && tool != Tool.CAMERA_TRACK &&
            tool != Tool.CAMERA_ZOOM && tool != Tool.CAMERA_ROTATE &&
            tool != Tool.CAMERA_PAN_TILT) {
            val local = activeLayerToLocal(x, y)
            x = local.x
            y = local.y
        }

        // Layer-type rules, as in Moho: bitmap (image) layers and switch /
        // group layers hold no vector drawing. Drawing tools refuse with a
        // message instead of silently adding art to the wrong layer, while
        // transform/selection tools keep working on them.
        if (event.actionMasked == MotionEvent.ACTION_DOWN && tool in CREATING_TOOLS) {
            val layer = NativeEngine.activeLayer()
            val info = NativeEngine.layerInfo(layer).split("|")
            val isImage = (info.getOrNull(29) ?: "0") == "1"
            val isSwitch = (info.getOrNull(10) ?: "0") == "1"
            var blocked: String? = when {
                isImage -> "Image layer — draw on a vector layer instead"
                isSwitch -> "Switch layer — select a child layer to draw"
                else -> null
            }
            if (blocked == null && NativeEngine.boneCount(layer) == 0) {
                for (i in 0 until NativeEngine.layerCount()) {
                    if ((NativeEngine.layerInfo(i).split("|").getOrNull(3)
                            ?.toIntOrNull() ?: -1) == layer) {
                        blocked = "Group layer — select a child layer to draw"
                        break
                    }
                }
            }
            if (blocked != null) {
                toast(blocked)
                return true
            }
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (tool != Tool.SELECT_POINT && tool != Tool.BIND_POINTS) artDirty = true
                start = Pt(x, y); last = start
                // One undo step per gesture: snapshot before the tool changes
                // anything. Select Points only selects, so it is skipped.
                if (tool != Tool.SELECT_POINT && tool != Tool.BIND_POINTS)
                    NativeEngine.pushUndo()
                // Grab a Bezier handle of the selected point before the tool
                // gets the event, so handles can always be manipulated.
                if (tool in vectorTools && tool != Tool.BIND_POINTS && showHandles) {
                    val hp = NativeEngine.vectorSelectedPath()
                    val ha = NativeEngine.vectorSelectedAnchor()
                    if (hp >= 0 && ha >= 0) {
                        val d = NativeEngine.vectorAnchorData(hp)
                        val i = ha * 8
                        if (i + 7 < d.size) {
                            val ax = d[i]; val ay = d[i + 1]
                            val r = tolerance() * 1.2f
                            // A zero-length handle coincides with the anchor, so
                            // grabbing it would turn a point drag into a handle
                            // drag and grow phantom handles. Skip empty handles.
                            val inLen = hypot(d[i + 2], d[i + 3])
                            val outLen = hypot(d[i + 4], d[i + 5])
                            handleDragWhich = when {
                                inLen > 0.0012f &&
                                    hypot(x - (ax + d[i + 2]), y - (ay + d[i + 3])) <= r -> 0
                                outLen > 0.0012f &&
                                    hypot(x - (ax + d[i + 4]), y - (ay + d[i + 5])) <= r -> 1
                                else -> -1
                            }
                            if (handleDragWhich >= 0) {
                                if (tool == Tool.SELECT_POINT) NativeEngine.pushUndo()
                                handleDragPath = hp
                                handleDragAnchor = ha
                                handleAnchorPos = Pt(ax, ay)
                                invalidate()
                                return true
                            }
                        }
                    }
                }
                when (tool) {
                    // Layer transform tools: the drag edits layer channels,
                    // keyed at the playhead when auto-key is on.
                    Tool.LAYER_TRANSFORM, Tool.LAYER_ROTATE,
                    Tool.LAYER_SHEAR, Tool.LAYER_ORIGIN, Tool.LAYER_Z -> {
                        val l = NativeEngine.activeLayer()
                        layerDragLayer = l
                        layerDragStart = Pt(x, y)
                        layerDragX = NativeEngine.layerChannelValue(l, NativeEngine.CH_TX, frameIndex)
                        layerDragY = NativeEngine.layerChannelValue(l, NativeEngine.CH_TY, frameIndex)
                        layerDragRot = NativeEngine.layerChannelValue(l, NativeEngine.CH_ROT, frameIndex)
                        layerDragShear = NativeEngine.layerChannelValue(l, NativeEngine.CH_SHEAR, frameIndex)
                        layerDragOX = NativeEngine.layerChannelValue(l, NativeEngine.CH_ORIGIN_X, frameIndex)
                        layerDragOY = NativeEngine.layerChannelValue(l, NativeEngine.CH_ORIGIN_Y, frameIndex)
                        layerDragZ = NativeEngine.layerChannelValue(l, NativeEngine.CH_Z, frameIndex)
                        layerDragAngle = kotlin.math.atan2(
                            y - (layerDragOY + layerDragY), x - (layerDragOX + layerDragX))
                    }
                    Tool.STROKE_EXPOSURE -> {
                        // Pick the curve under the finger (edge or filled area).
                        NativeEngine.vectorSelectAt(x, y, tolerance(), false, false)
                        var path = NativeEngine.vectorSelectedPath()
                        if (path < 0) path = NativeEngine.vectorFloodSelect(x, y, false)
                        exposurePath = path
                        if (path >= 0) applyExposureAt(path, x, y)
                    }
                    Tool.LINE_WIDTH -> {
                        // Pick the point under the finger, then drag sideways to
                        // taper its stroke width (moho's Line Width tool).
                        NativeEngine.vectorSelectAt(x, y, tolerance(), false, false)
                        lineWidthPath = NativeEngine.vectorSelectedPath()
                        lineWidthAnchor = NativeEngine.vectorSelectedAnchor()
                        lineWidthStart = x
                        lineWidthStartValue = if (lineWidthPath >= 0 && lineWidthAnchor >= 0)
                            NativeEngine.vectorPointWidth(lineWidthPath, lineWidthAnchor) else 0f
                    }
                    Tool.CAMERA_TRACK, Tool.CAMERA_ZOOM, Tool.CAMERA_ROTATE,
                    Tool.CAMERA_PAN_TILT -> {
                        camDragX = NativeEngine.cameraValue(0, frameIndex)
                        camDragY = NativeEngine.cameraValue(1, frameIndex)
                        camDragZoom = NativeEngine.cameraValue(2, frameIndex)
                        camDragRot = NativeEngine.cameraValue(3, frameIndex)
                        camDragPan = NativeEngine.cameraValue(4, frameIndex)
                        camDragTilt = NativeEngine.cameraValue(5, frameIndex)
                        camDragAngle = atan2(y - 0.5f, x - 0.5f)
                    }
                    Tool.BONE_ROTATE -> {
                        val origLayer = NativeEngine.activeLayer()
                        var bestLayer = origLayer
                        var best = nearestBone(x, y)
                        if (best < 0) {
                            val pick = nearestBoneAny(x, y)
                            bestLayer = pick.first; best = pick.second
                        }
                        if (best >= 0) {
                            NativeEngine.selectBone(bestLayer, best)
                            val data = NativeEngine.boneData(bestLayer, frameIndex)
                            boneDragIndex = best
                            val lp = layerToLocal(bestLayer,
                                layerPoint(origLayer, x, y).x,
                                layerPoint(origLayer, x, y).y)
                            boneDragValue = NativeEngine.boneChannelValue(bestLayer, best, 0, frameIndex)
                            // Rotate from the previous sample, like Moho's
                            // transform bone tool: an absolute angle would
                            // snap a full turn whenever the finger crosses
                            // the -pi/pi seam around the bone head.
                            boneDragLastAngle =
                                atan2(lp.y - data[best * 12 + 6], lp.x - data[best * 12 + 5])
                        } else {
                            boneDragIndex = -1
                            NativeEngine.selectBone(origLayer, -1)
                        }
                    }
                    Tool.BONE_MOVE -> {
                        var layer = NativeEngine.activeLayer()
                        var bone = NativeEngine.selectedBone()
                        if (bone < 0 || bone >= NativeEngine.boneCount(layer)) {
                            val pick = nearestBoneAny(x, y)
                            layer = pick.first; bone = pick.second
                        }
                        if (bone >= 0 && layer >= 0) {
                            NativeEngine.selectBone(layer, bone)
                            boneMoveStartX = NativeEngine.boneChannelValue(layer, bone, 1, frameIndex)
                            boneMoveStartY = NativeEngine.boneChannelValue(layer, bone, 2, frameIndex)
                        }
                    }
                    Tool.BONE_SCALE -> {
                        var layer = NativeEngine.activeLayer()
                        var bone = NativeEngine.selectedBone()
                        if (bone < 0 || bone >= NativeEngine.boneCount(layer)) {
                            val pick = nearestBoneAny(x, y)
                            layer = pick.first; bone = pick.second
                        }
                        if (bone >= 0 && layer >= 0) {
                            NativeEngine.selectBone(layer, bone)
                            boneScaleStart = NativeEngine.boneChannelValue(layer, bone, 3, frameIndex)
                        }
                    }
                    Tool.BRUSH, Tool.SMUDGE, Tool.BLUR -> draft = mutableListOf(start)
                    Tool.ERASER -> {
                        // LM_Eraser: erase along the stroke; ctrl/cmd first
                        // selects the shape under the finger.
                        if (hasMeta(event, KeyEvent.META_CTRL_ON)) {
                            NativeEngine.vectorSelectAt(x, y, tolerance(), false, true)
                            refreshVectorSelection()
                            onSelectionChanged?.invoke(NativeEngine.vectorSelectedPath())
                        }
                        val erased = NativeEngine.vectorEraseAtMode(x, y, tolerance(), false)
                        if (erased < 0 && !hasMeta(event, KeyEvent.META_CTRL_ON)) {
                            // Legacy raster shapes still erase as a whole.
                            val hit = NativeEngine.hitTest(x, y)
                            if (hit >= 0) NativeEngine.deleteSelected()
                        }
                        refreshVectorSelection()
                    }
                    Tool.LASSO -> {
                        // Select the whole vector shape under the finger, and
                        // fall back to legacy shapes only when nothing is hit.
                        NativeEngine.vectorSelectAt(
                            x, y, tolerance(), hasMeta(event, KeyEvent.META_SHIFT_ON), true
                        )
                        selectedIndex = if (NativeEngine.vectorSelectedPath() >= 0) -1
                            else NativeEngine.hitTest(x, y)
                        refreshVectorSelection()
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
                        // SS_LM_AddPoint: ctrl reverses sharp corners; alt
                        // disables auto-weld. Tapping the first anchor welds
                        // the endpoint back and closes the shape.
                        val ctrl = hasMeta(event, KeyEvent.META_CTRL_ON)
                        val alt = hasMeta(event, KeyEvent.META_ALT_ON)
                        val path = if (activeVectorPath >= 0) activeVectorPath
                            else NativeEngine.vectorSelectedPath()
                        if (!alt && autoWeld && path >= 0) {
                            val data = NativeEngine.vectorAnchorData(path)
                            val count = data.size / 8
                            if (count >= 3 && hypot(x - data[0], y - data[1]) <= tolerance() * 1.8f) {
                                finishVectorPath(true)
                                return true
                            }
                        }
                        activeAnchor = NativeEngine.vectorInsertAnchor(
                            x, y, if (ctrl) 0 else vectorCurvature, !ctrl, tolerance()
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
                            // Tap the first anchor again to close the contour,
                            // matching the Add Point / Curve tool.
                            val data = NativeEngine.vectorAnchorData(activeVectorPath)
                            val count = data.size / 8
                            val closeHit = count >= 3 &&
                                hypot(x - data[0], y - data[1]) <= tolerance() * 1.8f
                            if (closeHit) {
                                finishVectorPath(true)
                                return true
                            }
                            activeAnchor = NativeEngine.vectorAppendPoint(x, y, 0f, 0f, 0f, 0f,
                                vectorCurvature, widthNorm())
                        }
                        refreshVectorSelection()
                    }
                    Tool.SELECT_POINT, Tool.BIND_POINTS -> {
                        // LK_SelectPoints: a drag is a marquee; a tap selects
                        // the point, curve or filled shape under the finger.
                        marqueeStart = start
                        marqueeEnd = start
                        marqueeAdd = hasMeta(event, KeyEvent.META_SHIFT_ON)
                    }
                    Tool.CURVATURE -> {
                        NativeEngine.vectorSelectAt(
                            x, y, tolerance(), hasMeta(event, KeyEvent.META_SHIFT_ON), false
                        )
                        refreshVectorSelection()
                    }
                    Tool.TRANSFORM_POINTS -> {
                        val selected = NativeEngine.vectorSelectedPath()
                        transformMode = 0
                        if (selected >= 0) {
                            val data = NativeEngine.vectorAnchorData(selected)
                            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
                            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
                            var i = 0
                            while (i + 1 < data.size) {
                                minX = minOf(minX, data[i]); maxX = maxOf(maxX, data[i])
                                minY = minOf(minY, data[i + 1]); maxY = maxOf(maxY, data[i + 1])
                                i += 8
                            }
                            if (minX <= maxX) {
                                transformCenter = Pt((minX + maxX) / 2f, (minY + maxY) / 2f)
                                val corners = listOf(
                                    Pt(minX, minY), Pt(maxX, minY),
                                    Pt(maxX, maxY), Pt(minX, maxY))
                                val hit = tolerance() * 1.6f
                                if (corners.any { hypot(x - it.x, y - it.y) <= hit }) {
                                    transformMode = 1
                                    transformPrevDist = hypot(x - transformCenter.x,
                                        y - transformCenter.y).coerceAtLeast(0.01f)
                                } else if (hypot(x - transformCenter.x,
                                        y - (minY - tolerance() * 1.6f)) <= hit) {
                                    transformMode = 2
                                    transformPrevAngle = atan2(y - transformCenter.y,
                                        x - transformCenter.x)
                                }
                            }
                        }
                        when {
                            selected >= 0 && nearAnchor(selected, x, y, tolerance()) ->
                                NativeEngine.vectorSelectAt(
                                    x, y, tolerance(), hasMeta(event, KeyEvent.META_SHIFT_ON), false)
                            selected >= 0 && insideSelectedBounds(selected, x, y, tolerance()) ->
                                Unit // keep the whole shape selected and drag it
                            else -> NativeEngine.vectorSelectAt(
                                x, y, tolerance(), hasMeta(event, KeyEvent.META_SHIFT_ON), false)
                        }
                        refreshVectorSelection()
                    }
                    Tool.MAGNET -> Unit // drawn in ACTION_MOVE as a falloff brush
                    Tool.PERSPECTIVE_POINTS, Tool.SHEAR_POINTS, Tool.BEND_POINTS -> {
                        NativeEngine.vectorSelectAt(x, y, tolerance(), false, true)
                        refreshVectorSelection()
                    }
                    Tool.ERASE_EDGE -> NativeEngine.vectorEraseAtMode(x, y, tolerance(), true)
                    Tool.PAINT_BUCKET -> paintBucket(x, y, event)
                    Tool.POINT_REDUCTION -> {
                        NativeEngine.vectorSelectAt(x, y, tolerance(), false, true)
                        val n = NativeEngine.vectorReduceSelected(tolerance())
                        refreshVectorSelection()
                        if (n > 0) { toast("Reduced $n points"); onCommit?.invoke() }
                        else toast("No collinear points to remove")
                    }
                    Tool.SCATTER_BRUSH -> draft = mutableListOf(start)
                    Tool.NOISE -> {
                        if (NativeEngine.vectorSelectedPath() < 0) {
                            NativeEngine.vectorSelectAt(x, y, tolerance(), false, true)
                            refreshVectorSelection()
                        }
                        if (NativeEngine.vectorSelectedPath() >= 0) {
                            NativeEngine.vectorTransformSelected(3, 0.012f)
                            onCommit?.invoke()
                        } else toast("Select a shape first")
                    }
                    else -> Unit
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (tool != Tool.SELECT_POINT && tool != Tool.BIND_POINTS) artDirty = true
                if (handleDragWhich >= 0) {
                    // Alt temporarily unlinks the opposite handle, like Moho's
                    // SetControlHandle(..., syncHandles).
                    NativeEngine.vectorSetHandle(handleDragPath, handleDragAnchor,
                        handleDragWhich, x - handleAnchorPos.x, y - handleAnchorPos.y,
                        linkHandles && !hasMeta(event, KeyEvent.META_ALT_ON))
                    invalidate()
                    return true
                }
                when (tool) {
                    Tool.LAYER_TRANSFORM -> {
                        writeLayerChannel(NativeEngine.CH_TX, layerDragX + (x - layerDragStart.x))
                        writeLayerChannel(NativeEngine.CH_TY, layerDragY + (y - layerDragStart.y))
                    }
                    Tool.LAYER_ROTATE -> {
                        val a = kotlin.math.atan2(
                            y - (layerDragOY + layerDragY), x - (layerDragOX + layerDragX))
                        writeLayerChannel(NativeEngine.CH_ROT, layerDragRot + (a - layerDragAngle))
                    }
                    Tool.LAYER_SHEAR ->
                        writeLayerChannel(NativeEngine.CH_SHEAR,
                            layerDragShear + (x - layerDragStart.x) * 2f)
                    // Dragging up pushes the layer away from the viewer, so the
                    // layer shrinks toward the paper centre; down brings it near.
                    Tool.LAYER_Z ->
                        writeLayerChannel(NativeEngine.CH_Z,
                            (layerDragZ - (y - layerDragStart.y) * 2f)
                                .coerceIn(-0.9f, 20f))
                    Tool.BONE_MOVE -> {
                        val layer = NativeEngine.activeLayer()
                        val bone = NativeEngine.selectedBone()
                        if (bone >= 0) {
                            val locked = NativeEngine.boneInfo(layer, bone)
                                .split("|").getOrNull(7) == "1"
                            if (!locked) {
                                val nx = boneMoveStartX + (x - start.x)
                                val ny = boneMoveStartY + (y - start.y)
                                for (pair in listOf(1 to nx, 2 to ny)) {
                                    val ch = pair.first
                                    if (frameIndex > 0) NativeEngine.setBoneChannelKey(
                                        layer, bone, ch, frameIndex, pair.second)
                                    else NativeEngine.setBoneBaseValue(
                                        layer, bone, ch, pair.second)
                                }
                                // Live IK: if this bone is another bone's
                                // target, re-solve that chain now so the limb
                                // follows the finger instead of only when the
                                // IK dialog is run afterwards.
                                for (i in 0 until NativeEngine.boneCount(layer)) {
                                    val target = NativeEngine.boneInfo(layer, i)
                                        .split("|").getOrNull(4)?.toIntOrNull() ?: -1
                                    if (target == bone)
                                        NativeEngine.solveIK(layer, i, 4, frameIndex)
                                }
                            }
                            invalidate()
                        }
                    }
                    Tool.BONE_SCALE -> {
                        val layer = NativeEngine.activeLayer()
                        val bone = NativeEngine.selectedBone()
                        if (bone >= 0) {
                            val locked = NativeEngine.boneInfo(layer, bone)
                                .split("|").getOrNull(7) == "1"
                            if (!locked) {
                                // Drag up to stretch, down to squash.
                                val value = (boneScaleStart *
                                    kotlin.math.exp(-(y - start.y) * 2f))
                                    .coerceIn(0.05f, 5f)
                                if (frameIndex > 0) NativeEngine.setBoneChannelKey(
                                    layer, bone, 3, frameIndex, value)
                                else NativeEngine.setBoneBaseValue(layer, bone, 3, value)
                            }
                            invalidate()
                        }
                    }
                    Tool.STROKE_EXPOSURE -> {
                        // Pick the curve under the finger (edge or filled area).
                        NativeEngine.vectorSelectAt(x, y, tolerance(), false, false)
                        var path = NativeEngine.vectorSelectedPath()
                        if (path < 0) path = NativeEngine.vectorFloodSelect(x, y, false)
                        exposurePath = path
                        if (path >= 0) applyExposureAt(path, x, y)
                    }
                    Tool.LINE_WIDTH -> {
                        if (lineWidthPath >= 0 && lineWidthAnchor >= 0) {
                            // 0 means "inherit": go slightly positive so a
                            // width is actually visible.
                            val value = (lineWidthStartValue + (x - lineWidthStart) * 0.05f)
                                .coerceIn(0.0002f, 0.2f)
                            // Width is an animatable point channel in Moho, so
                            // an auto-keyed or already animated point gets a
                            // key; otherwise the stored width is edited.
                            val layer = NativeEngine.vectorPathLayer(lineWidthPath)
                            val uid = NativeEngine.vectorAnchorUids(lineWidthPath)
                                .getOrNull(lineWidthAnchor) ?: -1
                            val keyed = uid > 0 &&
                                NativeEngine.pointChannelHasKeys(layer, uid, 2)
                            if (autoKey || keyed)
                                NativeEngine.vectorSetPointWidthKeyed(lineWidthPath,
                                    lineWidthAnchor, frameIndex, value)
                            else NativeEngine.vectorSetPointWidth(lineWidthPath,
                                lineWidthAnchor, value)
                            invalidate()
                        }
                    }
                    Tool.CAMERA_TRACK -> {
                        // The scene follows the finger, so the camera moves the
                        // opposite way; the paper centre is the pivot.
                        writeCameraChannel(0, camDragX - (x - start.x))
                        writeCameraChannel(1, camDragY - (y - start.y))
                    }
                    Tool.CAMERA_ZOOM ->
                        writeCameraChannel(2,
                            (camDragZoom * kotlin.math.exp(-(y - start.y) * 3f))
                                .coerceIn(0.1f, 8f))
                    Tool.CAMERA_ROTATE -> {
                        val a = atan2(y - 0.5f, x - 0.5f)
                        writeCameraChannel(3, camDragRot + (a - camDragAngle))
                    }
                    Tool.CAMERA_PAN_TILT -> {
                        // Deeper layers travel further, so dragging right
                        // turns the camera right and dragging down tilts it
                        // down; clamped well inside the projection's range.
                        writeCameraChannel(4,
                            (camDragPan + (x - start.x) * 1.5f).coerceIn(-1.2f, 1.2f))
                        writeCameraChannel(5,
                            (camDragTilt - (y - start.y) * 1.5f).coerceIn(-1.2f, 1.2f))
                    }
                    Tool.BONE_ROTATE -> {
                        if (boneDragIndex >= 0) {
                            val layer = NativeEngine.activeLayer()
                            val data = NativeEngine.boneData(layer, frameIndex)
                            val o = boneDragIndex * 12
                            if (o + 6 < data.size) {
                                val locked = NativeEngine.boneInfo(layer, boneDragIndex)
                                    .split("|").getOrNull(7) == "1"
                                if (!locked) {
                                    val info = NativeEngine.boneInfo(layer, boneDragIndex)
                                        .split("|")
                                    // Limits only apply while constraints are on.
                                    val constrained =
                                        (info.getOrNull(17) ?: "1") == "1"
                                    val minA = if (constrained)
                                        info.getOrNull(5)?.toFloatOrNull()
                                            ?: -3.1415927f
                                    else -3.1415927f * 8f
                                    val maxA = if (constrained)
                                        info.getOrNull(6)?.toFloatOrNull()
                                            ?: 3.1415927f
                                    else 3.1415927f * 8f
                                    val a = atan2(y - data[o + 6], x - data[o + 5])
                                    var d = a - boneDragLastAngle
                                    val pi = 3.1415927f
                                    if (d > pi) d -= 2f * pi
                                    if (d < -pi) d += 2f * pi
                                    boneDragLastAngle = a
                                    boneDragValue = (boneDragValue + d)
                                        .coerceIn(minA, maxA)
                                    // Moho's bone tools key the current frame
                                    // even with auto-key off; frame 0 edits the
                                    // base value instead (the setup pose).
                                    if (frameIndex > 0) NativeEngine.setBoneChannelKey(
                                        layer, boneDragIndex, 0, frameIndex, boneDragValue)
                                    else NativeEngine.setBoneBaseValue(
                                        layer, boneDragIndex, 0, boneDragValue)
                                }
                            }
                            invalidate()
                        }
                    }
                    Tool.LAYER_ORIGIN -> {
                        if (hypot(x - layerDragStart.x, y - layerDragStart.y) < tolerance()) {
                            val local = activeLayerToLocal(x, y)
                            moveLayerOrigin(local.x, local.y)
                        }
                    }
                    Tool.SELECT_POINT, Tool.BIND_POINTS -> {
                        val s = marqueeStart
                        if (s != null) {
                            marqueeEnd = Pt(x, y)
                            if (hypot(x - s.x, y - s.y) > 0.012f) invalidate()
                        }
                    }
                    Tool.LASSO -> {
                        if (NativeEngine.vectorSelectedPath() >= 0) {
                            NativeEngine.vectorMoveSelected(x - last.x, y - last.y)
                            NativeEngine.recordPointKeys(frameIndex, autoKey)
                        }
                        if (selectedIndex >= 0) NativeEngine.moveSelected(x - last.x, y - last.y)
                    }
                    Tool.VECTOR_LINE, Tool.VECTOR_RECT, Tool.VECTOR_ELLIPSE,
                    Tool.VECTOR_TRIANGLE, Tool.VECTOR_DIAMOND -> vectorPreviewEnd = Pt(x, y)
                    Tool.BRUSH, Tool.SMUDGE, Tool.BLUR -> draft.add(Pt(x, y))
                    Tool.FREEHAND, Tool.BLOB_BRUSH -> addDraftPoint(x, y)
                    Tool.INSERT_POINT, Tool.CURVE -> {
                        // Handles are pulled from the anchor itself, and only
                        // once the drag is deliberate: a tap or tiny jitter
                        // after inserting must not reshape the point.
                        if (activeVectorPath >= 0 && activeAnchor >= 0) {
                            val data = NativeEngine.vectorAnchorData(activeVectorPath)
                            val ai = activeAnchor * 8
                            if (ai + 1 < data.size) {
                                val ax = data[ai]; val ay = data[ai + 1]
                                if (hypot(x - ax, y - ay) > tolerance() * 0.6f)
                                    setPointHandles(activeVectorPath, activeAnchor,
                                        x - ax, y - ay)
                            }
                        }
                    }
                    // Select Points only selects. Transform Points and Magnet
                    // move the selected point(s); this is the LK_SelectPoints /
                    // AE_TransformPoints split in the Lua tools.
                    Tool.TRANSFORM_POINTS -> {
                        when (transformMode) {
                            1 -> {
                                // Corner handle: uniform scale about the centre.
                                val d = hypot(x - transformCenter.x,
                                    y - transformCenter.y).coerceAtLeast(0.01f)
                                NativeEngine.vectorScaleSelected(d / transformPrevDist)
                                transformPrevDist = d
                                NativeEngine.recordPointKeys(frameIndex, autoKey)
                                invalidate()
                            }
                            2 -> {
                                val a = atan2(y - transformCenter.y,
                                    x - transformCenter.x)
                                var da = a - transformPrevAngle
                                val pi = 3.1415927f
                                if (da > pi) da -= 2f * pi
                                if (da < -pi) da += 2f * pi
                                transformPrevAngle = a
                                NativeEngine.vectorRotateSelected(
                                    Math.toDegrees(da.toDouble()).toFloat())
                                NativeEngine.recordPointKeys(frameIndex, autoKey)
                                invalidate()
                            }
                            else -> {
                                var dx = x - last.x
                                var dy = y - last.y
                                // Shift constrains the move to one axis, as in the
                                // reference Translate Points tool.
                                if (hasMeta(event, KeyEvent.META_SHIFT_ON)) {
                                    if (kotlin.math.abs(dx) > kotlin.math.abs(dy)) dy = 0f else dx = 0f
                                }
                                NativeEngine.vectorMoveSelected(dx, dy)
                                // Auto-key (or an existing point track) turns the
                                // move into keys at this frame.
                                NativeEngine.recordPointKeys(frameIndex, autoKey)
                            }
                        }
                    }
                    Tool.MAGNET -> {
                        // Moho's magnet brush: nearby points follow the drag
                        // with a smooth falloff instead of a rigid selection.
                        val radius = (brushSize / paperW.coerceAtLeast(1) * 2.5f)
                            .coerceIn(0.006f, 0.08f)
                        NativeEngine.vectorMagnet(x, y, radius, x - last.x, y - last.y)
                    }
                    Tool.SHEAR_POINTS -> NativeEngine.vectorTransformSelected(0, (x - last.x) * 3f)
                    Tool.PERSPECTIVE_POINTS -> NativeEngine.vectorTransformSelected(1, (x - last.x) * 3f)
                    Tool.BEND_POINTS -> NativeEngine.vectorTransformSelected(2, (x - last.x) * 3f)
                    Tool.CURVATURE -> {
                        val p = NativeEngine.vectorSelectedPath()
                        val a = NativeEngine.vectorSelectedAnchor()
                        if (p >= 0 && a >= 0) {
                            NativeEngine.vectorAdjustCurvature(
                                p, a, x - start.x,
                                hasMeta(event, KeyEvent.META_ALT_ON),
                                hasMeta(event, KeyEvent.META_SHIFT_ON)
                            )
                        }
                    }
                    Tool.SCATTER_BRUSH -> {
                        val step = hypot(x - last.x, y - last.y)
                        if (step > 0.012f) {
                            val r = (brushSize / paperW.coerceAtLeast(1) * 2f).coerceIn(0.004f, 0.03f)
                            NativeEngine.vectorAddPrimitive(
                                2, x - r, y - r, x + r, y + r,
                                widthNorm() * 0.5f, true, false, ink(), ink()
                            )
                        }
                    }
                    Tool.ERASE_EDGE -> NativeEngine.vectorEraseAtMode(x, y, tolerance(), true)
                    Tool.ERASER -> NativeEngine.vectorEraseAtMode(x, y, tolerance(), false)
                    else -> Unit
                }
                last = Pt(x, y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (handleDragWhich >= 0) {
                    handleDragWhich = -1
                    onCommit?.invoke()
                    invalidate()
                    return true
                }
                when (tool) {
                    Tool.BONE_ADD -> {
                        if (hasMeta(event, KeyEvent.META_ALT_ON)) {
                            // SS_LM_AddBone: Alt taps select a bone instead of
                            // adding one.
                            val layer = NativeEngine.activeLayer()
                            val picked = nearestBone(x, y)
                            if (picked >= 0) NativeEngine.selectBone(layer, picked)
                        } else {
                            // A drag makes a bone; a tap drops a pin (zero
                            // length). Shift constrains to 45-degree steps.
                            var ex = x; var ey = y
                            if (hasMeta(event, KeyEvent.META_SHIFT_ON)) {
                                val len = hypot(x - start.x, y - start.y)
                                val step = Math.PI / 4.0
                                val ang = kotlin.math.round(
                                    atan2(y - start.y, x - start.x) / step) * step
                                ex = start.x + (kotlin.math.cos(ang) * len).toFloat()
                                ey = start.y + (kotlin.math.sin(ang) * len).toFloat()
                            }
                            NativeEngine.addBone(NativeEngine.activeLayer(),
                                start.x, start.y, ex, ey, NativeEngine.selectedBone())
                        }
                        invalidate()
                    }
                    Tool.BONE_ROTATE -> if (boneDragIndex >= 0) onCommit?.invoke()
                    Tool.BONE_SCALE -> onCommit?.invoke()
                    Tool.LINE_WIDTH -> onCommit?.invoke()
                    Tool.STROKE_EXPOSURE -> onCommit?.invoke()
                    Tool.BONE_MOVE -> onCommit?.invoke()
                    Tool.CAMERA_TRACK, Tool.CAMERA_ZOOM, Tool.CAMERA_ROTATE,
                    Tool.CAMERA_PAN_TILT -> onCommit?.invoke()
                    Tool.LAYER_TRANSFORM, Tool.LAYER_ROTATE,
                    Tool.LAYER_SHEAR, Tool.LAYER_ORIGIN, Tool.LAYER_Z -> onCommit?.invoke()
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
                        // HS_Shape: alt draws the shape outward from its centre.
                        val anchor = if (hasMeta(event, KeyEvent.META_ALT_ON))
                            Pt(start.x * 2f - end.x, start.y * 2f - end.y) else start
                        val kind = primitiveKind()
                        val fill = autoFill
                        val outline = autoOutline
                        NativeEngine.vectorAddPrimitive(kind, anchor.x, anchor.y, end.x, end.y,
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
                    Tool.SCATTER_BRUSH -> { draft.clear(); onCommit?.invoke() }
                    Tool.SELECT_POINT, Tool.BIND_POINTS -> {
                        val s = marqueeStart
                        if (s != null && event.actionMasked == MotionEvent.ACTION_UP) {
                            val end = marqueeEnd ?: Pt(x, y)
                            if (hypot(end.x - s.x, end.y - s.y) > 0.012f) {
                                NativeEngine.vectorSelectInRect(
                                    s.x, s.y, end.x, end.y, marqueeAdd)
                            } else {
                                NativeEngine.vectorSelectAt(
                                    x, y, tolerance(), marqueeAdd,
                                    hasMeta(event, KeyEvent.META_CTRL_ON))
                                // In Bind Points mode a tap that hits no point
                                // picks the bone under the finger instead, so
                                // the target bone can be changed without
                                // leaving the mode.
                                if (tool == Tool.BIND_POINTS &&
                                    NativeEngine.vectorSelectedAnchor() < 0) {
                                    var pick = nearestBone(x, y)
                                    var pickLayer = NativeEngine.activeLayer()
                                    if (pick < 0) {
                                        val any = nearestBoneAny(x, y)
                                        pickLayer = any.first; pick = any.second
                                    }
                                    if (pick >= 0 && pickLayer >= 0)
                                        NativeEngine.selectBone(pickLayer, pick)
                                }
                            }
                            refreshVectorSelection()
                        }
                        marqueeStart = null
                        marqueeEnd = null
                    }
                    Tool.TRANSFORM_POINTS, Tool.MAGNET, Tool.SHEAR_POINTS,
                    Tool.PERSPECTIVE_POINTS, Tool.BEND_POINTS, Tool.CURVATURE,
                    Tool.ERASE_EDGE, Tool.ERASER, Tool.LASSO -> {
                        transformMode = 0
                        onCommit?.invoke()
                    }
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
        if (path >= 0) {
            if (fill) NativeEngine.vectorSetClosed(path, true)
            applyStyleTo(path, fill, outline)
        }
        invalidate(); onCommit?.invoke()
    }

    fun hasActiveVectorPath(): Boolean = activeVectorPath >= 0

    /** Returns the selected path's 12-value style record, or null. */
    fun selectedStyleInfo(): FloatArray? {
        val path = NativeEngine.vectorSelectedPath()
        if (path < 0) return null
        val info = NativeEngine.vectorPathInfo(path)
        return if (info.size >= 12) info else null
    }

    private fun applyStyleTo(path: Int, fillOn: Boolean, strokeOn: Boolean) {
        NativeEngine.vectorSetStyle(
            path, inkOf(fillColor), inkOf(strokeColor), widthNorm(), fillOn, strokeOn
        )
    }

    /**
     * Create Shape semantics for the Fill section. Adding Fill also closes an
     * open path, because a filled shape needs a closed contour. Adding Stroke
     * leaves an open path open.
     */
    fun setFillEnabled(on: Boolean) {
        autoFill = on
        val path = NativeEngine.vectorSelectedPath()
        if (path >= 0) {
            val info = NativeEngine.vectorPathInfo(path)
            val strokeOn = info.size >= 12 && info[10] > 0.5f
            if (on && info.size >= 12 && info[11] < 0.5f) NativeEngine.vectorSetClosed(path, true)
            applyStyleTo(path, on, strokeOn)
        }
        invalidate(); onCommit?.invoke()
    }

    fun setStrokeEnabled(on: Boolean) {
        autoOutline = on
        val path = NativeEngine.vectorSelectedPath()
        if (path >= 0) {
            val info = NativeEngine.vectorPathInfo(path)
            val fillOn = info.size >= 12 && info[9] > 0.5f
            applyStyleTo(path, fillOn, on)
        }
        invalidate(); onCommit?.invoke()
    }

    fun setFillColorValue(value: Int) {
        fillColor = value
        val path = NativeEngine.vectorSelectedPath()
        if (path >= 0) {
            val info = NativeEngine.vectorPathInfo(path)
            if (info.size >= 12 && info[9] > 0.5f) applyStyleTo(path, true, info[10] > 0.5f)
        }
        invalidate(); onCommit?.invoke()
    }

    fun setStrokeColorValue(value: Int) {
        strokeColor = value
        val path = NativeEngine.vectorSelectedPath()
        if (path >= 0) {
            val info = NativeEngine.vectorPathInfo(path)
            if (info.size >= 12 && info[10] > 0.5f) applyStyleTo(path, info[9] > 0.5f, true)
        }
        invalidate(); onCommit?.invoke()
    }

    fun setStrokeWidthValue(value: Float, commit: Boolean = true) {
        strokeWidth = value.coerceIn(0.5f, 100f)
        val path = NativeEngine.vectorSelectedPath()
        if (path >= 0) {
            val info = NativeEngine.vectorPathInfo(path)
            if (info.size >= 12) applyStyleTo(path, info[9] > 0.5f, info[10] > 0.5f)
        }
        invalidate()
        if (commit) onCommit?.invoke()
    }

    fun addFill() {
        if (NativeEngine.vectorSelectedPath() < 0) { toast("Select a shape first"); return }
        setFillEnabled(true)
        toast("Fill added")
    }

    fun addStroke() {
        if (NativeEngine.vectorSelectedPath() < 0) { toast("Select a shape first"); return }
        setStrokeEnabled(true)
        toast("Stroke added")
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

    /**
     * Exposure is a fraction along the path, so the touch is projected onto
     * the sampled curve and the chosen end is set to that fraction.
     */
    private fun applyExposureAt(path: Int, x: Float, y: Float) {
        val sample = NativeEngine.vectorSamplePath(path)
        if (sample.size < 4) return
        var best = 0
        var bestDist = Float.MAX_VALUE
        var i = 0
        var index = 0
        while (i + 1 < sample.size) {
            val d = hypot(x - sample[i], y - sample[i + 1])
            if (d < bestDist) { bestDist = d; best = index }
            i += 2
            index++
        }
        val fraction = if (index > 1) best.toFloat() / (index - 1) else 0f
        val range = NativeEngine.vectorExposure(path)
        val start = range.getOrNull(0) ?: 0f
        val end = range.getOrNull(1) ?: 1f
        if (exposureEditStart) NativeEngine.setVectorExposure(path, fraction, end)
        else NativeEngine.setVectorExposure(path, start, fraction)
        invalidate()
    }

    /** Turns the selected points into a shape with the current fill/stroke. */
    fun createShapeFromSelection() {
        NativeEngine.vectorCreateShape(autoFill, autoOutline,
            inkOf(fillColor), inkOf(strokeColor), widthNorm())
        invalidate(); onCommit?.invoke()
    }

    /** Removes a shape's fill and outline but keeps its points. */
    fun deleteSelectedShape() {
        val path = NativeEngine.vectorSelectedPath()
        if (path < 0) return
        NativeEngine.vectorSetStyle(path, 0, 0, 0f, false, false)
        invalidate(); onCommit?.invoke()
    }

    /** Weld selected points, or the ends of the selected open path. */
    fun weldSelected(): Int {
        val n = NativeEngine.vectorWeldSelected()
        if (n > 0) {
            refreshVectorSelection()
            onCommit?.invoke()
            invalidate()
        }
        return n
    }

    /** Hide the edge picked by the last tap. */
    fun hideSelectedSegment(): Boolean {
        val ok = NativeEngine.vectorHideSelectedSegment()
        if (ok) {
            onCommit?.invoke()
            invalidate()
        }
        return ok
    }

    fun undo() { NativeEngine.undo(); invalidate(); onCommit?.invoke() }
    fun clear() { NativeEngine.clear(); invalidate(); onCommit?.invoke() }
    fun deleteSelected() { NativeEngine.deleteSelected(); invalidate(); onCommit?.invoke() }
    fun copySelected(): Int { NativeEngine.copySelected(); return 1 }
    fun pasteSelected() { NativeEngine.pasteSelected(); invalidate(); onCommit?.invoke() }
    fun moveSelected(dx: Float, dy: Float) { NativeEngine.moveSelected(dx, dy); invalidate(); onCommit?.invoke() }
    fun applyRuler(value: Boolean) { ruler = value; NativeEngine.setRuler(value); invalidate() }
    fun toggleRestPose() {
        editRestPose = !editRestPose
        NativeEngine.setEditRestPose(editRestPose)
        invalidate()
    }

    fun toggleOnionSkin() {
        onionSkin = !onionSkin
        NativeEngine.setOnionSkin(onionSkin)
        invalidate()
    }
}
