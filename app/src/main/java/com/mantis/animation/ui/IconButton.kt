package com.mantis.animation.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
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
        SIZE, COLOR, RULER, MOVE, DELETE, PLUS_CIRCLE, FADE, ALPHA, THRESHOLD, FONT,
        SHAPE_ADD, SHAPE_LINE, SHAPE_RECT, SHAPE_ELLIPSE, SHAPE_TRIANGLE, SHAPE_DIAMOND,
        FREEHAND, BLOB, POINT_ADD, CURVE, POINT_SELECT, TRANSFORM, CURVATURE,
        ERASE_EDGE, PAINT_BUCKET, OPTIONS,
        MAGNET, POINT_REDUCTION, SCATTER_BRUSH, PERSPECTIVE_POINTS, SHEAR_POINTS, BEND_POINTS, NOISE,
        FILL_ADD, STROKE_ADD, ZOOM_IN, ZOOM_OUT, FIT_VIEW, RESET_VIEW, SAVE,
        PENCIL, EYEDROPPER, SHAPES, Z_AXIS, BONE, BONE_ROTATE,
        X_DELETE, LINE_W, EXPOSURE, COLOR_POINTS, ONION, STYLES,
        CAMERA_TRACK, CAMERA_ZOOM, CAMERA_ROTATE, CAMERA_TILT,
        BONE_SELECT, BONE_BIND, BONE_UNBIND, BONE_SCALE, BONE_REST
    }

    var icon: Icon = Icon.MORE
    var active: Boolean = false
    /** Smaller active halo for the compact floating tools palette. */
    var compact: Boolean = false
    // Pale teal-grey like Moho's toolbar glyphs; active stays white on orange.
    var tint: Int = Color.parseColor("#FFB5C8C8")
    var onClick: (() -> Unit)? = null
    private var pressed: Boolean = false

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FFFF6D00") }
    private val bgClear = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.TRANSPARENT }
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#33FFFFFF")
        style = Paint.Style.FILL
    }

    init {
        setWillNotDraw(false)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2; val cy = h / 2
        val s = minOf(w, h) * 0.34f
        // Thin outline strokes that scale with the cell, Moho-toolbar style.
        paint.strokeWidth = (s * 0.16f).coerceIn(1.2f, 4.5f)
        paint.color = if (active) Color.WHITE else tint
        fillPaint.color = if (active) Color.WHITE else tint
        if (pressed && !active) {
            val r = minOf(w, h) * 0.46f
            canvas.drawRoundRect(RectF(cx - r, cy - r, cx + r, cy + r),
                r * 0.35f, r * 0.35f, pressPaint)
        }
        if (active) {
            // Glow halo behind the active icon so selection is obvious. The
            // compact palette uses a smaller halo so neighbouring cells do not
            // overlap.
            val r = minOf(w, h) * (if (compact) 0.42f else 0.55f)
            val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#80FF6D00")
                style = Paint.Style.FILL
            }
            canvas.drawCircle(cx, cy, r, glow)
            canvas.drawRoundRect(RectF(w / 2 - r, h / 2 - r, w / 2 + r, h / 2 + r), r * 0.35f, r * 0.35f, bgPaint)
        }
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
                // Blobby selection with a cursor arrow, as in Moho's Fill row.
                val blob = Path().apply {
                    moveTo(cx - s * 0.85f, cy - s * 0.1f)
                    cubicTo(cx - s * 0.85f, cy - s * 0.85f,
                        cx - s * 0.1f, cy - s * 0.95f, cx + s * 0.3f, cy - s * 0.55f)
                    cubicTo(cx + s * 0.65f, cy - s * 0.2f,
                        cx + s * 0.35f, cy + s * 0.45f, cx - s * 0.15f, cy + s * 0.35f)
                    cubicTo(cx - s * 0.6f, cy + s * 0.25f,
                        cx - s * 0.85f, cy + s * 0.35f, cx - s * 0.85f, cy - s * 0.1f)
                    close()
                }
                canvas.drawPath(blob, paint)
                val cursor = Path().apply {
                    moveTo(cx + s * 0.1f, cy + s * 0.3f)
                    lineTo(cx + s * 0.95f, cy + s * 0.62f)
                    lineTo(cx + s * 0.48f, cy + s * 0.66f)
                    lineTo(cx + s * 0.62f, cy + s * 1.05f)
                    lineTo(cx + s * 0.38f, cy + s * 1.12f)
                    lineTo(cx + s * 0.24f, cy + s * 0.72f)
                    lineTo(cx + s * 0.1f, cy + s * 0.92f)
                    close()
                }
                canvas.drawPath(cursor, paint)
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
                // Serif capital T.
                canvas.drawLine(cx - s * 0.85f, cy - s * 0.85f, cx + s * 0.85f, cy - s * 0.85f, paint)
                canvas.drawLine(cx - s * 0.85f, cy - s * 0.85f, cx - s * 0.85f, cy - s * 0.45f, paint)
                canvas.drawLine(cx + s * 0.85f, cy - s * 0.85f, cx + s * 0.85f, cy - s * 0.45f, paint)
                canvas.drawLine(cx, cy - s * 0.85f, cx, cy + s * 0.85f, paint)
                canvas.drawLine(cx - s * 0.35f, cy + s * 0.85f, cx + s * 0.35f, cy + s * 0.85f, paint)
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
                // Circular arrow: sampled arc with a two-barb head aligned
                // to the tangent at its end (redo clockwise, undo mirrored).
                val redo = icon == Icon.REDO
                val dir = if (redo) 1.0 else -1.0
                val start = Math.toRadians(if (redo) 150.0 else 30.0)
                val sweep = dir * Math.toRadians(210.0)
                val arc = Path()
                val steps = 24
                for (i in 0..steps) {
                    val ang = start + sweep * i / steps
                    val px = cx + (kotlin.math.cos(ang) * s).toFloat()
                    val py = cy + (kotlin.math.sin(ang) * s).toFloat()
                    if (i == 0) arc.moveTo(px, py) else arc.lineTo(px, py)
                }
                canvas.drawPath(arc, paint)
                val endAng = start + sweep
                val ex = cx + (kotlin.math.cos(endAng) * s).toFloat()
                val ey = cy + (kotlin.math.sin(endAng) * s).toFloat()
                val tx = (-kotlin.math.sin(endAng) * dir).toFloat()
                val ty = (kotlin.math.cos(endAng) * dir).toFloat()
                val rx = kotlin.math.cos(endAng).toFloat()
                val ry = kotlin.math.sin(endAng).toFloat()
                val l = s * 0.52f
                canvas.drawLine(ex, ey, ex - tx * l + rx * l * 0.55f,
                    ey - ty * l + ry * l * 0.55f, paint)
                canvas.drawLine(ex, ey, ex - tx * l - rx * l * 0.55f,
                    ey - ty * l - ry * l * 0.55f, paint)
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
            Icon.PENCIL -> {
                val p = Path().apply {
                    moveTo(cx - s * 0.75f, cy + s * 0.75f)
                    lineTo(cx - s * 0.5f, cy + s * 0.2f)
                    lineTo(cx + s * 0.3f, cy - s * 0.7f)
                    lineTo(cx + s * 0.75f, cy - s * 0.25f)
                    lineTo(cx - s * 0.2f, cy + s * 0.55f)
                    close()
                }
                canvas.drawPath(p, paint)
                canvas.drawLine(cx - s * 0.6f, cy + s * 0.6f, cx - s * 0.3f, cy + s * 0.3f, paint)
            }
            Icon.EYEDROPPER -> {
                canvas.drawLine(cx - s * 0.75f, cy + s * 0.75f, cx - s * 0.1f, cy + s * 0.1f, paint)
                canvas.drawLine(cx + s * 0.05f, cy - s * 0.05f, cx + s * 0.4f, cy - s * 0.4f, paint)
                canvas.drawCircle(cx + s * 0.48f, cy - s * 0.48f, s * 0.3f, paint)
                canvas.drawCircle(cx - s * 0.8f, cy + s * 0.8f, s * 0.13f, fillPaint)
            }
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
            Icon.SHAPE_ADD -> {
                canvas.drawRect(RectF(cx - s, cy - s, cx + s * 0.35f, cy + s * 0.35f), paint)
                canvas.drawLine(cx + s * 0.5f, cy + s * 0.68f, cx + s, cy + s * 0.68f, paint)
                canvas.drawLine(cx + s * 0.75f, cy + s * 0.43f, cx + s * 0.75f, cy + s * 0.93f, paint)
            }
            Icon.SHAPE_LINE -> {
                canvas.drawLine(cx - s * 0.85f, cy + s * 0.85f, cx + s * 0.85f, cy - s * 0.85f, paint)
                canvas.drawCircle(cx - s * 0.85f, cy + s * 0.85f, s * 0.18f, fillPaint)
                canvas.drawCircle(cx + s * 0.85f, cy - s * 0.85f, s * 0.18f, fillPaint)
            }
            Icon.SHAPE_RECT -> {
                canvas.drawRect(RectF(cx - s, cy - s * 0.72f, cx + s, cy + s * 0.72f), paint)
            }
            Icon.SHAPE_ELLIPSE -> {
                canvas.drawOval(RectF(cx - s, cy - s * 0.72f, cx + s, cy + s * 0.72f), paint)
            }
            Icon.SHAPE_TRIANGLE -> {
                val p = Path().apply {
                    moveTo(cx, cy - s * 0.85f)
                    lineTo(cx + s * 0.85f, cy + s * 0.7f)
                    lineTo(cx - s * 0.85f, cy + s * 0.7f)
                    close()
                }
                canvas.drawPath(p, paint)
            }
            Icon.SHAPE_DIAMOND -> {
                val p = Path().apply {
                    moveTo(cx, cy - s)
                    lineTo(cx + s * 0.8f, cy)
                    lineTo(cx, cy + s)
                    lineTo(cx - s * 0.8f, cy)
                    close()
                }
                canvas.drawPath(p, paint)
            }
            Icon.SHAPES -> {
                // Draw-shape tool: square with a circle and a triangle inside.
                canvas.drawRect(RectF(cx - s, cy - s * 0.85f, cx + s, cy + s * 0.85f), paint)
                canvas.drawCircle(cx - s * 0.35f, cy - s * 0.1f, s * 0.28f, paint)
                val tri = Path().apply {
                    moveTo(cx + s * 0.45f, cy - s * 0.5f)
                    lineTo(cx + s * 0.85f, cy + s * 0.2f)
                    lineTo(cx + s * 0.05f, cy + s * 0.2f)
                    close()
                }
                canvas.drawPath(tri, paint)
            }
            Icon.FREEHAND -> {
                // Squiggly freehand stroke with a dot at the pen end.
                val p = Path().apply {
                    moveTo(cx - s * 0.95f, cy + s * 0.35f)
                    cubicTo(cx - s * 0.55f, cy - s * 0.75f,
                        cx - s * 0.15f, cy + s * 0.75f, cx + s * 0.2f, cy - s * 0.1f)
                    cubicTo(cx + s * 0.45f, cy - s * 0.7f,
                        cx + s * 0.7f, cy + s * 0.55f, cx + s * 0.95f, cy - s * 0.35f)
                }
                canvas.drawPath(p, paint)
                canvas.drawCircle(cx - s * 0.95f, cy + s * 0.35f, s * 0.12f, fillPaint)
            }
            Icon.BLOB -> {
                val p = Path().apply {
                    moveTo(cx, cy - s * 0.9f)
                    cubicTo(cx + s * 0.9f, cy - s * 0.8f, cx + s, cy + s * 0.4f, cx + s * 0.3f, cy + s * 0.85f)
                    cubicTo(cx - s * 0.4f, cy + s * 1.1f, cx - s, cy + s * 0.3f, cx - s * 0.75f, cy - s * 0.3f)
                    cubicTo(cx - s * 0.5f, cy - s * 0.95f, cx - s * 0.35f, cy - s * 0.95f, cx, cy - s * 0.9f)
                    close()
                }
                canvas.drawPath(p, fillPaint)
            }
            Icon.POINT_ADD -> {
                // A curve with a plus where the point lands.
                val p = Path().apply {
                    moveTo(cx - s * 0.9f, cy + s * 0.55f)
                    cubicTo(cx - s * 0.5f, cy - s * 0.95f,
                        cx + s * 0.45f, cy - s * 0.95f, cx + s * 0.85f, cy + s * 0.35f)
                }
                canvas.drawPath(p, paint)
                val px = cx + s * 0.1f; val py = cy - s * 0.62f; val q = s * 0.22f
                canvas.drawLine(px - q, py, px + q, py, paint)
                canvas.drawLine(px, py - q, px, py + q, paint)
            }
            Icon.CURVE -> {
                canvas.drawCircle(cx - s, cy + s * 0.6f, s * 0.13f, fillPaint)
                canvas.drawCircle(cx + s, cy - s * 0.6f, s * 0.13f, fillPaint)
                canvas.drawLine(cx - s, cy + s * 0.6f, cx - s * 0.2f, cy - s * 0.55f, paint)
                canvas.drawLine(cx + s, cy - s * 0.6f, cx + s * 0.2f, cy + s * 0.55f, paint)
                val p = Path().apply {
                    moveTo(cx - s, cy + s * 0.6f)
                    cubicTo(cx - s * 0.2f, cy - s * 0.55f, cx + s * 0.2f, cy + s * 0.55f, cx + s, cy - s * 0.6f)
                }
                canvas.drawPath(p, paint)
            }
            Icon.POINT_SELECT -> {
                // Dotted selection box, like the reference sketch.
                val l = cx - s; val t = cy - s * 0.7f
                val r = cx + s; val b = cy + s * 0.7f
                val dash = s * 0.3f
                var x = l
                while (x < r) {
                    val x2 = (x + dash).coerceAtMost(r)
                    canvas.drawLine(x, t, x2, t, paint)
                    canvas.drawLine(x, b, x2, b, paint)
                    x += dash * 1.9f
                }
                var y = t
                while (y < b) {
                    val y2 = (y + dash).coerceAtMost(b)
                    canvas.drawLine(l, y, l, y2, paint)
                    canvas.drawLine(r, y, r, y2, paint)
                    y += dash * 1.9f
                }
            }
            Icon.TRANSFORM -> {
                // Double-headed arrows forming a cross.
                canvas.drawLine(cx - s, cy, cx + s, cy, paint)
                canvas.drawLine(cx, cy - s, cx, cy + s, paint)
                canvas.drawLine(cx - s, cy, cx - s * 0.55f, cy - s * 0.3f, paint)
                canvas.drawLine(cx - s, cy, cx - s * 0.55f, cy + s * 0.3f, paint)
                canvas.drawLine(cx + s, cy, cx + s * 0.55f, cy - s * 0.3f, paint)
                canvas.drawLine(cx + s, cy, cx + s * 0.55f, cy + s * 0.3f, paint)
                canvas.drawLine(cx, cy - s, cx - s * 0.3f, cy - s * 0.55f, paint)
                canvas.drawLine(cx, cy - s, cx + s * 0.3f, cy - s * 0.55f, paint)
                canvas.drawLine(cx, cy + s, cx - s * 0.3f, cy + s * 0.55f, paint)
                canvas.drawLine(cx, cy + s, cx + s * 0.3f, cy + s * 0.55f, paint)
            }
            Icon.CURVATURE -> {
                // Bow with its curvature handles.
                val p = Path().apply {
                    moveTo(cx - s, cy + s * 0.6f)
                    cubicTo(cx - s * 0.45f, cy - s * 0.9f,
                        cx + s * 0.45f, cy - s * 0.9f, cx + s, cy + s * 0.6f)
                }
                canvas.drawPath(p, paint)
                canvas.drawLine(cx, cy - s * 0.55f, cx - s * 0.55f, cy - s * 0.85f, paint)
                canvas.drawLine(cx, cy - s * 0.55f, cx + s * 0.55f, cy - s * 0.85f, paint)
                canvas.drawCircle(cx - s * 0.55f, cy - s * 0.85f, s * 0.12f, fillPaint)
                canvas.drawCircle(cx + s * 0.55f, cy - s * 0.85f, s * 0.12f, fillPaint)
                canvas.drawCircle(cx, cy - s * 0.55f, s * 0.14f, fillPaint)
            }
            Icon.ERASE_EDGE -> {
                // Curved edge with an X where it is cut.
                val p = Path().apply {
                    moveTo(cx - s * 0.95f, cy + s * 0.55f)
                    cubicTo(cx - s * 0.45f, cy - s * 0.85f,
                        cx + s * 0.3f, cy - s * 0.85f, cx + s * 0.65f, cy + s * 0.15f)
                }
                canvas.drawPath(p, paint)
                canvas.drawLine(cx + s * 0.3f, cy - s * 0.35f, cx + s * 0.9f, cy + s * 0.25f, paint)
                canvas.drawLine(cx + s * 0.9f, cy - s * 0.35f, cx + s * 0.3f, cy + s * 0.25f, paint)
            }
            Icon.PAINT_BUCKET -> {
                // Diamond shape with a fill droplet, Moho Fill-row style.
                val p = Path().apply {
                    moveTo(cx - s * 0.15f, cy - s * 0.95f)
                    lineTo(cx + s * 0.65f, cy - s * 0.35f)
                    lineTo(cx - s * 0.15f, cy + s * 0.25f)
                    lineTo(cx - s * 0.95f, cy - s * 0.35f)
                    close()
                }
                canvas.drawPath(p, paint)
                val drop = Path().apply {
                    moveTo(cx + s * 0.55f, cy + s * 0.3f)
                    cubicTo(cx + s * 0.8f, cy + s * 0.55f,
                        cx + s * 0.85f, cy + s * 0.85f, cx + s * 0.55f, cy + s * 0.9f)
                    cubicTo(cx + s * 0.25f, cy + s * 0.85f,
                        cx + s * 0.3f, cy + s * 0.55f, cx + s * 0.55f, cy + s * 0.3f)
                    close()
                }
                canvas.drawPath(drop, fillPaint)
            }
            Icon.BONE -> {
                // A bone: shaft with knobs at both ends.
                canvas.drawLine(cx - s * 0.55f, cy + s * 0.55f,
                    cx + s * 0.55f, cy - s * 0.55f, paint)
                canvas.drawCircle(cx - s * 0.6f, cy + s * 0.6f, s * 0.22f, fillPaint)
                canvas.drawCircle(cx + s * 0.6f, cy - s * 0.6f, s * 0.22f, fillPaint)
            }
            Icon.BONE_ROTATE -> {
                // Bone with a rotation arc around its head.
                canvas.drawLine(cx - s * 0.35f, cy + s * 0.65f,
                    cx + s * 0.45f, cy - s * 0.25f, paint)
                canvas.drawCircle(cx - s * 0.42f, cy + s * 0.7f, s * 0.18f, fillPaint)
                canvas.drawCircle(cx + s * 0.5f, cy - s * 0.3f, s * 0.18f, fillPaint)
                val arc = android.graphics.RectF(cx - s * 0.85f, cy - s * 0.85f,
                    cx + s * 0.15f, cy + s * 0.15f)
                canvas.drawArc(arc, 200f, 125f, false, paint)
                canvas.drawLine(cx - s * 0.9f, cy - s * 0.35f,
                    cx - s * 0.65f, cy - s * 0.55f, paint)
                canvas.drawLine(cx - s * 0.9f, cy - s * 0.35f,
                    cx - s * 0.6f, cy - s * 0.2f, paint)
            }
            Icon.Z_AXIS -> {
                // Depth axis: a diagonal arrow running back into the screen,
                // with the Z label Moho uses on its translate-Z handle.
                canvas.drawLine(cx - s * 0.8f, cy + s * 0.8f,
                    cx + s * 0.6f, cy - s * 0.6f, paint)
                canvas.drawLine(cx + s * 0.6f, cy - s * 0.6f,
                    cx + s * 0.2f, cy - s * 0.55f, paint)
                canvas.drawLine(cx + s * 0.6f, cy - s * 0.6f,
                    cx + s * 0.55f, cy - s * 0.2f, paint)
                canvas.drawCircle(cx - s * 0.8f, cy + s * 0.8f, s * 0.16f, fillPaint)
                val small = Paint(paint).apply { textSize = s * 0.85f }
                small.textAlign = Paint.Align.CENTER
                canvas.drawText("Z", cx - s * 0.35f, cy + s * 0.45f, small)
            }
            Icon.OPTIONS -> {
                for (i in 0..2) {
                    val y = cy + (i - 1) * s * 0.62f
                    canvas.drawLine(cx - s, y, cx + s, y, paint)
                    val knob = if (i == 1) -s * 0.25f else s * 0.3f
                    canvas.drawCircle(cx + knob, y, s * 0.17f, fillPaint)
                }
            }
            Icon.MAGNET -> {
                // Horseshoe magnet.
                val p = Path().apply {
                    moveTo(cx - s * 0.75f, cy + s * 0.85f)
                    lineTo(cx - s * 0.75f, cy - s * 0.05f)
                    cubicTo(cx - s * 0.75f, cy - s * 1.05f,
                        cx + s * 0.75f, cy - s * 1.05f, cx + s * 0.75f, cy - s * 0.05f)
                    lineTo(cx + s * 0.75f, cy + s * 0.85f)
                }
                canvas.drawPath(p, paint)
                canvas.drawLine(cx - s * 0.98f, cy + s * 0.85f, cx - s * 0.52f, cy + s * 0.85f, paint)
                canvas.drawLine(cx + s * 0.52f, cy + s * 0.85f, cx + s * 0.98f, cy + s * 0.85f, paint)
            }
            Icon.POINT_REDUCTION -> {
                // Bow with points and arrows pulling inward.
                val p = Path().apply {
                    moveTo(cx - s * 0.9f, cy + s * 0.35f)
                    cubicTo(cx - s * 0.45f, cy - s * 0.9f,
                        cx + s * 0.45f, cy - s * 0.9f, cx + s * 0.9f, cy + s * 0.35f)
                }
                canvas.drawPath(p, paint)
                canvas.drawCircle(cx - s * 0.9f, cy + s * 0.35f, s * 0.13f, fillPaint)
                canvas.drawCircle(cx, cy - s * 0.55f, s * 0.13f, fillPaint)
                canvas.drawCircle(cx + s * 0.9f, cy + s * 0.35f, s * 0.13f, fillPaint)
                canvas.drawLine(cx - s * 0.65f, cy + s * 0.8f, cx - s * 0.25f, cy + s * 0.4f, paint)
                canvas.drawLine(cx + s * 0.65f, cy + s * 0.8f, cx + s * 0.25f, cy + s * 0.4f, paint)
                canvas.drawLine(cx - s * 0.25f, cy + s * 0.4f, cx - s * 0.45f, cy + s * 0.45f, paint)
                canvas.drawLine(cx - s * 0.25f, cy + s * 0.4f, cx - s * 0.3f, cy + s * 0.6f, paint)
                canvas.drawLine(cx + s * 0.25f, cy + s * 0.4f, cx + s * 0.45f, cy + s * 0.45f, paint)
                canvas.drawLine(cx + s * 0.25f, cy + s * 0.4f, cx + s * 0.3f, cy + s * 0.6f, paint)
            }
            Icon.SCATTER_BRUSH -> {
                canvas.drawLine(cx - s * 0.6f, cy + s * 0.6f, cx + s * 0.4f, cy - s * 0.4f, paint)
                canvas.drawCircle(cx - s * 0.65f, cy + s * 0.65f, s * 0.2f, fillPaint)
                canvas.drawCircle(cx + s * 0.1f, cy - s * 0.1f, s * 0.1f, fillPaint)
                canvas.drawCircle(cx + s * 0.5f, cy - s * 0.6f, s * 0.12f, fillPaint)
                canvas.drawCircle(cx - s * 0.2f, cy - s * 0.3f, s * 0.08f, fillPaint)
            }
            Icon.PERSPECTIVE_POINTS -> {
                // Isometric cube, as in Moho's Draw row.
                val tx = cx; val ty = cy - s * 0.95f
                val urx = cx + s * 0.85f; val ury = cy - s * 0.45f
                val lrx = cx + s * 0.85f; val lry = cy + s * 0.55f
                val bx = cx; val by = cy + s * 1.0f
                val llx = cx - s * 0.85f; val lly = cy + s * 0.55f
                val ulx = cx - s * 0.85f; val uly = cy - s * 0.45f
                val mx = cx; val my = cy - s * 0.05f
                val p = Path().apply {
                    moveTo(tx, ty); lineTo(urx, ury); lineTo(lrx, lry)
                    lineTo(bx, by); lineTo(llx, lly); lineTo(ulx, uly); close()
                }
                canvas.drawPath(p, paint)
                canvas.drawLines(floatArrayOf(
                    mx, my, tx, ty,
                    mx, my, llx, lly,
                    mx, my, lrx, lry
                ), paint)
            }
            Icon.SHEAR_POINTS -> {
                canvas.drawRect(RectF(cx - s * 0.7f, cy - s * 0.7f, cx + s * 0.3f, cy + s * 0.3f), paint)
                canvas.drawRect(RectF(cx - s * 0.3f, cy - s * 0.3f, cx + s * 0.7f, cy + s * 0.7f), paint)
                canvas.drawCircle(cx - s * 0.7f, cy - s * 0.7f, s * 0.12f, fillPaint)
                canvas.drawCircle(cx + s * 0.3f, cy - s * 0.7f, s * 0.12f, fillPaint)
                canvas.drawCircle(cx - s * 0.3f, cy + s * 0.3f, s * 0.12f, fillPaint)
                canvas.drawCircle(cx + s * 0.7f, cy + s * 0.7f, s * 0.12f, fillPaint)
            }
            Icon.BEND_POINTS -> {
                canvas.drawArc(RectF(cx - s * 0.8f, cy - s * 0.8f, cx + s * 0.8f, cy + s * 0.8f), 210f, 120f, false, paint)
                canvas.drawCircle(cx - s * 0.8f, cy, s * 0.14f, fillPaint)
                canvas.drawCircle(cx + s * 0.8f, cy, s * 0.14f, fillPaint)
                canvas.drawCircle(cx, cy - s * 0.8f, s * 0.14f, fillPaint)
            }
            Icon.NOISE -> {
                val random = java.util.Random(42)
                for (i in 0 until 12) {
                    val rx = cx + random.nextFloat() * s * 1.6f - s * 0.8f
                    val ry = cy + random.nextFloat() * s * 1.6f - s * 0.8f
                    val r = s * (0.08f + random.nextFloat() * 0.12f)
                    canvas.drawCircle(rx, ry, r, fillPaint)
                }
            }
            Icon.FILL_ADD -> {
                val box = RectF(cx - s * 0.95f, cy - s * 0.95f, cx + s * 0.15f, cy + s * 0.15f)
                canvas.drawRect(box, fillPaint)
                canvas.drawLine(cx + s * 0.45f, cy + s * 0.85f, cx + s * 1.0f, cy + s * 0.85f, paint)
                canvas.drawLine(cx + s * 0.72f, cy + s * 0.58f, cx + s * 0.72f, cy + s * 1.12f, paint)
            }
            Icon.STROKE_ADD -> {
                val box = RectF(cx - s * 0.95f, cy - s * 0.95f, cx + s * 0.15f, cy + s * 0.15f)
                canvas.drawRect(box, paint)
                canvas.drawLine(cx + s * 0.45f, cy + s * 0.85f, cx + s * 1.0f, cy + s * 0.85f, paint)
                canvas.drawLine(cx + s * 0.72f, cy + s * 0.58f, cx + s * 0.72f, cy + s * 1.12f, paint)
            }
            Icon.ZOOM_IN, Icon.ZOOM_OUT -> {
                canvas.drawCircle(cx - s * 0.15f, cy - s * 0.15f, s * 0.62f, paint)
                canvas.drawLine(cx + s * 0.35f, cy + s * 0.35f, cx + s * 0.95f, cy + s * 0.95f, paint)
                canvas.drawLine(cx - s * 0.45f, cy - s * 0.15f, cx + s * 0.15f, cy - s * 0.15f, paint)
                if (icon == Icon.ZOOM_IN)
                    canvas.drawLine(cx - s * 0.15f, cy - s * 0.45f, cx - s * 0.15f, cy + s * 0.15f, paint)
            }
            Icon.FIT_VIEW -> {
                val d = s * 0.95f
                canvas.drawLines(floatArrayOf(
                    cx - d, cy - d, cx - d * 0.45f, cy - d,
                    cx - d, cy - d, cx - d, cy - d * 0.45f,
                    cx + d, cy - d, cx + d * 0.45f, cy - d,
                    cx + d, cy - d, cx + d, cy - d * 0.45f,
                    cx - d, cy + d, cx - d * 0.45f, cy + d,
                    cx - d, cy + d, cx - d, cy + d * 0.45f,
                    cx + d, cy + d, cx + d * 0.45f, cy + d,
                    cx + d, cy + d, cx + d, cy + d * 0.45f
                ), paint)
            }
            Icon.RESET_VIEW -> {
                canvas.drawArc(RectF(cx - s * 0.85f, cy - s * 0.85f, cx + s * 0.85f, cy + s * 0.85f),
                    35f, 285f, false, paint)
                canvas.drawLine(cx + s * 0.55f, cy - s * 0.95f, cx + s * 0.9f, cy - s * 0.35f, paint)
                canvas.drawLine(cx + s * 0.9f, cy - s * 0.35f, cx + s * 0.25f, cy - s * 0.45f, paint)
            }
            Icon.SAVE -> {
                val box = RectF(cx - s * 0.85f, cy - s * 0.85f, cx + s * 0.85f, cy + s * 0.85f)
                canvas.drawRect(box, paint)
                canvas.drawRect(RectF(cx - s * 0.45f, cy - s * 0.85f, cx + s * 0.45f, cy - s * 0.25f), paint)
                canvas.drawRect(RectF(cx - s * 0.55f, cy + s * 0.15f, cx + s * 0.55f, cy + s * 0.85f), paint)
            }
            Icon.BONE_SELECT -> {
                // Bone with a cursor arrow at its head.
                canvas.drawLine(cx - s * 0.5f, cy + s * 0.6f,
                    cx + s * 0.55f, cy - s * 0.3f, paint)
                canvas.drawCircle(cx + s * 0.62f, cy - s * 0.38f, s * 0.2f, paint)
                val cursor = Path().apply {
                    moveTo(cx - s * 0.85f, cy + s * 0.25f)
                    lineTo(cx - s * 0.15f, cy + s * 0.5f)
                    lineTo(cx - s * 0.45f, cy + s * 0.55f)
                    lineTo(cx - s * 0.32f, cy + s * 0.92f)
                    lineTo(cx - s * 0.55f, cy + s * 1.0f)
                    lineTo(cx - s * 0.68f, cy + s * 0.62f)
                    lineTo(cx - s * 0.88f, cy + s * 0.82f)
                    close()
                }
                canvas.drawPath(cursor, paint)
            }
            Icon.BONE_BIND -> {
                // Points bound to a bone: dots converging on the bone knob.
                val knob = PointF(cx + s * 0.45f, cy + s * 0.05f)
                val dots = listOf(
                    PointF(cx - s * 0.85f, cy - s * 0.5f),
                    PointF(cx - s * 0.8f, cy + s * 0.1f),
                    PointF(cx - s * 0.55f, cy + s * 0.65f))
                for (d in dots) {
                    canvas.drawLine(d.x, d.y, knob.x, knob.y, paint)
                    canvas.drawCircle(d.x, d.y, s * 0.13f, fillPaint)
                }
                canvas.drawCircle(knob.x, knob.y, s * 0.24f, paint)
                canvas.drawLine(knob.x, knob.y, cx + s * 0.95f, cy - s * 0.45f, paint)
            }
            Icon.BONE_UNBIND -> {
                // Same dots, but the links are broken (short stubs + x).
                val mid = PointF(cx + s * 0.1f, cy + s * 0.05f)
                val dots = listOf(
                    PointF(cx - s * 0.85f, cy - s * 0.5f),
                    PointF(cx - s * 0.8f, cy + s * 0.1f),
                    PointF(cx - s * 0.55f, cy + s * 0.65f))
                for (d in dots) {
                    canvas.drawLine(d.x, d.y,
                        d.x + (mid.x - d.x) * 0.45f,
                        d.y + (mid.y - d.y) * 0.45f, paint)
                    canvas.drawCircle(d.x, d.y, s * 0.13f, fillPaint)
                }
                val q = s * 0.16f
                canvas.drawLine(mid.x - q, mid.y - q, mid.x + q, mid.y + q, paint)
                canvas.drawLine(mid.x + q, mid.y - q, mid.x - q, mid.y + q, paint)
                canvas.drawCircle(cx + s * 0.62f, cy - s * 0.3f, s * 0.2f, paint)
                canvas.drawLine(cx + s * 0.45f, cy - s * 0.12f,
                    cx + s * 0.2f, cy + s * 0.3f, paint)
            }
            Icon.BONE_SCALE -> {
                // Bone with a stretch double-arrow at its tail.
                canvas.drawLine(cx - s * 0.75f, cy + s * 0.55f,
                    cx + s * 0.35f, cy - s * 0.25f, paint)
                canvas.drawCircle(cx - s * 0.8f, cy + s * 0.6f, s * 0.19f, fillPaint)
                canvas.drawCircle(cx + s * 0.42f, cy - s * 0.3f, s * 0.19f, fillPaint)
                val x = cx + s * 0.72f
                canvas.drawLine(x, cy - s * 0.75f, x, cy + s * 0.55f, paint)
                canvas.drawLine(x, cy - s * 0.75f, x - s * 0.2f, cy - s * 0.45f, paint)
                canvas.drawLine(x, cy - s * 0.75f, x + s * 0.2f, cy - s * 0.45f, paint)
                canvas.drawLine(x, cy + s * 0.55f, x - s * 0.2f, cy + s * 0.25f, paint)
                canvas.drawLine(x, cy + s * 0.55f, x + s * 0.2f, cy + s * 0.25f, paint)
            }
            Icon.BONE_REST -> {
                // Dashed bone: the rest skeleton.
                val dash = android.graphics.DashPathEffect(
                    floatArrayOf(s * 0.28f, s * 0.18f), 0f)
                paint.pathEffect = dash
                canvas.drawLine(cx - s * 0.6f, cy + s * 0.6f,
                    cx + s * 0.6f, cy - s * 0.6f, paint)
                paint.pathEffect = null
                canvas.drawCircle(cx - s * 0.65f, cy + s * 0.65f, s * 0.2f, paint)
                canvas.drawCircle(cx + s * 0.65f, cy - s * 0.65f, s * 0.2f, paint)
            }
            Icon.X_DELETE -> {
                canvas.drawLine(cx - s * 0.85f, cy - s * 0.85f, cx + s * 0.85f, cy + s * 0.85f, paint)
                canvas.drawLine(cx + s * 0.85f, cy - s * 0.85f, cx - s * 0.85f, cy + s * 0.85f, paint)
            }
            Icon.LINE_W -> {
                // Arc whose stroke grows left to right: per-point width.
                val arc = Path().apply {
                    moveTo(cx - s * 0.9f, cy + s * 0.55f)
                    cubicTo(cx - s * 0.4f, cy - s * 0.75f,
                        cx + s * 0.4f, cy - s * 0.75f, cx + s * 0.9f, cy + s * 0.55f)
                }
                canvas.drawPath(arc, paint)
                canvas.drawCircle(cx - s * 0.9f, cy + s * 0.55f, s * 0.08f, fillPaint)
                canvas.drawCircle(cx, cy - s * 0.42f, s * 0.15f, fillPaint)
                canvas.drawCircle(cx + s * 0.9f, cy + s * 0.55f, s * 0.24f, fillPaint)
            }
            Icon.EXPOSURE -> {
                // U curve with a gap: only part of the stroke is drawn.
                val left = Path().apply {
                    moveTo(cx - s * 0.75f, cy - s * 0.85f)
                    cubicTo(cx - s * 0.75f, cy + s * 0.45f,
                        cx - s * 0.35f, cy + s * 0.85f, cx - s * 0.05f, cy + s * 0.85f)
                }
                canvas.drawPath(left, paint)
                val right = Path().apply {
                    moveTo(cx + s * 0.3f, cy + s * 0.8f)
                    cubicTo(cx + s * 0.7f, cy + s * 0.75f,
                        cx + s * 0.75f, cy + s * 0.45f, cx + s * 0.75f, cy - s * 0.85f)
                }
                canvas.drawPath(right, paint)
            }
            Icon.COLOR_POINTS -> {
                // Curve with coloured points along it.
                val arc = Path().apply {
                    moveTo(cx - s * 0.9f, cy + s * 0.6f)
                    cubicTo(cx - s * 0.45f, cy - s * 0.8f,
                        cx + s * 0.45f, cy - s * 0.8f, cx + s * 0.9f, cy + s * 0.6f)
                }
                canvas.drawPath(arc, paint)
                canvas.drawCircle(cx - s * 0.9f, cy + s * 0.6f, s * 0.13f, fillPaint)
                canvas.drawCircle(cx, cy - s * 0.5f, s * 0.13f, fillPaint)
                canvas.drawCircle(cx + s * 0.9f, cy + s * 0.6f, s * 0.13f, fillPaint)
            }
            Icon.ONION -> {
                // Two overlapping frames: onion-skin layers.
                canvas.drawRoundRect(RectF(cx - s * 0.95f, cy - s * 0.95f,
                    cx + s * 0.35f, cy + s * 0.35f), s * 0.18f, s * 0.18f, paint)
                canvas.drawRoundRect(RectF(cx - s * 0.35f, cy - s * 0.35f,
                    cx + s * 0.95f, cy + s * 0.95f), s * 0.18f, s * 0.18f, paint)
            }
            Icon.STYLES -> {
                // Rainbow arc over three colour dots, Moho Fill-row style.
                val arc = RectF(cx - s * 0.95f, cy - s * 0.7f, cx + s * 0.95f, cy + s * 0.9f)
                canvas.drawArc(arc, 180f, 180f, false, paint)
                val cols = intArrayOf(
                    Color.parseColor("#FFE53935"),
                    Color.parseColor("#FFFDD835"),
                    Color.parseColor("#FF1E88E5"))
                for (i in 0..2) {
                    val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cols[i] }
                    canvas.drawCircle(cx + (i - 1) * s * 0.5f, cy + s * 0.55f, s * 0.16f, dot)
                }
            }
            Icon.CAMERA_TRACK, Icon.CAMERA_ZOOM, Icon.CAMERA_ROTATE, Icon.CAMERA_TILT -> {
                // Camera body with the motion arrow Moho draws beside it.
                val body = RectF(cx - s * 1.0f, cy - s * 0.5f, cx + s * 0.45f, cy + s * 0.6f)
                canvas.drawRoundRect(body, s * 0.16f, s * 0.16f, paint)
                canvas.drawRect(RectF(cx - s * 0.45f, cy - s * 0.75f, cx - s * 0.05f, cy - s * 0.5f), paint)
                canvas.drawCircle(cx - s * 0.28f, cy + s * 0.05f, s * 0.3f, paint)
                canvas.drawCircle(cx - s * 0.28f, cy + s * 0.05f, s * 0.13f, fillPaint)
                when (icon) {
                    Icon.CAMERA_TRACK -> {
                        val y = cy - s * 0.15f
                        canvas.drawLine(cx + s * 0.55f, y, cx + s * 1.05f, y, paint)
                        canvas.drawLine(cx + s * 1.05f, y, cx + s * 0.8f, y - s * 0.22f, paint)
                        canvas.drawLine(cx + s * 1.05f, y, cx + s * 0.8f, y + s * 0.22f, paint)
                    }
                    Icon.CAMERA_ZOOM -> {
                        val x = cx + s * 0.75f
                        canvas.drawLine(x, cy - s * 0.55f, x, cy + s * 0.65f, paint)
                        canvas.drawLine(x, cy - s * 0.55f, x - s * 0.22f, cy - s * 0.3f, paint)
                        canvas.drawLine(x, cy - s * 0.55f, x + s * 0.22f, cy - s * 0.3f, paint)
                        canvas.drawLine(x, cy + s * 0.65f, x - s * 0.22f, cy + s * 0.4f, paint)
                        canvas.drawLine(x, cy + s * 0.65f, x + s * 0.22f, cy + s * 0.4f, paint)
                    }
                    Icon.CAMERA_ROTATE -> {
                        val arc = RectF(cx + s * 0.35f, cy - s * 0.95f, cx + s * 1.15f, cy - s * 0.15f)
                        canvas.drawArc(arc, -70f, 230f, false, paint)
                        canvas.drawLine(cx + s * 1.02f, cy - s * 0.82f, cx + s * 1.18f, cy - s * 0.5f, paint)
                        canvas.drawLine(cx + s * 1.02f, cy - s * 0.82f, cx + s * 0.72f, cy - s * 0.78f, paint)
                    }
                    else -> {
                        // Tilt: slanted plane with a sideways arrow.
                        canvas.drawLines(floatArrayOf(
                            cx + s * 0.55f, cy - s * 0.45f, cx + s * 1.05f, cy - s * 0.75f,
                            cx + s * 1.05f, cy - s * 0.75f, cx + s * 1.05f, cy + s * 0.15f,
                            cx + s * 1.05f, cy + s * 0.15f, cx + s * 0.55f, cy + s * 0.45f,
                            cx + s * 0.55f, cy + s * 0.45f, cx + s * 0.55f, cy - s * 0.45f
                        ), paint)
                    }
                }
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val inside = event.x >= 0f && event.y >= 0f &&
            event.x <= width.toFloat() && event.y <= height.toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = true
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressed != inside) {
                    pressed = inside
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val fire = pressed && inside
                pressed = false
                invalidate()
                if (fire) {
                    onClick?.invoke()
                    performClick()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
