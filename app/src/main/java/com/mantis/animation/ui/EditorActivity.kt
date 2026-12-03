package com.mantis.animation.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.mantis.animation.Paths
import com.mantis.animation.nativebridge.NativeEngine
import com.mantis.animation.storage.ProjectStore
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EditorActivity : Activity() {

    private lateinit var canvas: CanvasView
    private lateinit var frameRow: LinearLayout
    private lateinit var layerRow: LinearLayout
    private lateinit var audioRow: LinearLayout
    private lateinit var timeView: TextView
    private lateinit var playIcon: IconButton
    private var name: String = "Untitled"
    private var fps: Int = 12
    private var playing = false
    private val handler = Handler(Looper.getMainLooper())
    private val toolButtons = mutableMapOf<CanvasView.Tool, IconButton>()
    private val shapeButtons = mutableMapOf<CanvasView.Tool, IconButton>()
    private lateinit var shapeTray: HorizontalScrollView
    private lateinit var shapeAddButton: IconButton
    private var styleDialog: AlertDialog? = null
    // Which channel the palette writes to: 0 = fill, 1 = stroke.
    private var styleTarget = 0
    private var advancedSwatches = false
    private var clipHasStyle = false
    private var clipFill = Color.WHITE
    private var clipStroke = Color.BLACK
    private var clipWidth = 12f
    private var clipAutoFill = false
    private var clipAutoOutline = true
    private val brushNames = arrayOf(
        "Pen", "Pen (Soft)", "Pen (Choppy)", "Sketch", "Airbrush", "Crayon", "Pencil",
        "Pencil H", "Pencil HB", "Pencil B", "Brush", "Highlighter", "Ink", "Marker",
        "Spray", "Sprig", "Staple", "Grain", "Rough Pen", "Calligraphy", "Dry Pen",
        "Zigzag", "Splatter", "Dots", "Squares", "Static", "Sprinkles", "Dash", "Saw"
    )

    private val tick = object : Runnable {
        override fun run() {
            if (!playing) return
            if (NativeEngine.frameCount() > 0) {
                canvas.frameIndex = (canvas.frameIndex + 1) % NativeEngine.frameCount()
                NativeEngine.selectFrame(canvas.frameIndex)
                canvas.invalidate()
                renderTimeline(); renderTracks(); updateTime()
            }
            handler.postDelayed(this, (1000L / fps.coerceAtLeast(1)).coerceAtLeast(16L))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra("projectPath")
        if (path != null) {
            val data = ProjectStore.read(File(path))
            NativeEngine.loadProject(data)
            ProjectStore.meta(data)?.let { name = it.name; fps = it.fps }
        } else {
            NativeEngine.createProject("Untitled", 1280, 720, 12)
        }
        intent.getStringExtra("name")?.let { name = it }
        intent.getIntExtra("width", 0).let { if (it > 0) canvasAspect = it.toFloat() / intent.getIntExtra("height", 720).coerceAtLeast(1) }
        intent.getIntExtra("fps", 0).let { if (it > 0) fps = it.coerceIn(1, 30) }

        val root = Ui.column(this).apply { setBackgroundColor(Ui.background()) }

        canvas = CanvasView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            aspect = canvasAspect
            frameIndex = NativeEngine.currentFrame()
            onCommit = { renderTimeline(); renderTracks() }
        }

        // Draw toolbar: horizontal, icon-only, at least five tools per row.
        // Every row is weight-distributed, so the icons fill the width and there
        // is no empty strip on the right. Shape primitives stay inside the
        // Draw Shape tray and never appear on the main bar.
        val topBar = Ui.column(this).apply {
            setBackgroundColor(Color.parseColor("#FF1A1A1A"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        fun barRow(): LinearLayout = Ui.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@EditorActivity, 46))
            setPadding(Ui.dp(this@EditorActivity, 2), 0, Ui.dp(this@EditorActivity, 2), 0)
        }

        // Row 1: Close, Select Points, Transform Points, Add Point, Curvature, Options, More
        val row1 = barRow()
        row1.addView(barButton(IconButton.Icon.CLOSE) { finish() })
        listOf(
            CanvasView.Tool.SELECT_POINT to IconButton.Icon.POINT_SELECT,
            CanvasView.Tool.TRANSFORM_POINTS to IconButton.Icon.TRANSFORM,
            CanvasView.Tool.INSERT_POINT to IconButton.Icon.POINT_ADD,
            CanvasView.Tool.CURVATURE to IconButton.Icon.CURVATURE
        ).forEach { (tool, ic) ->
            val b = barButton(ic, tool == canvas.tool) { selectTool(tool) }
            toolButtons[tool] = b
            row1.addView(b)
        }
        row1.addView(barButton(IconButton.Icon.OPTIONS) { showToolOptions() })
        row1.addView(barButton(IconButton.Icon.MORE) { showMoreMenu() })
        topBar.addView(row1)

        // Row 2: Freehand, Draw Shape (expandable), Delete Edge, Magnet, Brush, Style
        val row2 = barRow()
        val freehandButton = barButton(IconButton.Icon.FREEHAND, canvas.tool == CanvasView.Tool.FREEHAND) {
            selectTool(CanvasView.Tool.FREEHAND)
        }
        toolButtons[CanvasView.Tool.FREEHAND] = freehandButton
        row2.addView(freehandButton)
        shapeAddButton = barButton(IconButton.Icon.SHAPE_ADD) { toggleShapeTray() }
        row2.addView(shapeAddButton)
        listOf(
            CanvasView.Tool.ERASE_EDGE to IconButton.Icon.ERASE_EDGE,
            CanvasView.Tool.MAGNET to IconButton.Icon.MAGNET,
            CanvasView.Tool.BRUSH to IconButton.Icon.BRUSH
        ).forEach { (tool, ic) ->
            val b = barButton(ic, tool == canvas.tool) { selectTool(tool) }
            toolButtons[tool] = b
            row2.addView(b)
        }
        row2.addView(barButton(IconButton.Icon.COLOR) { showStylePanel() })
        topBar.addView(row2)

        // Row 3: Blob Brush, Eraser, Point Reduction, Scatter Brush, Paint Bucket
        val row3 = barRow()
        listOf(
            CanvasView.Tool.BLOB_BRUSH to IconButton.Icon.BLOB,
            CanvasView.Tool.ERASER to IconButton.Icon.ERASER,
            CanvasView.Tool.POINT_REDUCTION to IconButton.Icon.POINT_REDUCTION,
            CanvasView.Tool.SCATTER_BRUSH to IconButton.Icon.SCATTER_BRUSH,
            CanvasView.Tool.PAINT_BUCKET to IconButton.Icon.PAINT_BUCKET
        ).forEach { (tool, ic) ->
            val b = barButton(ic, tool == canvas.tool) { selectTool(tool) }
            toolButtons[tool] = b
            row3.addView(b)
        }
        topBar.addView(row3)

        // Row 4: Perspective Points, Shear Points, Bend Points, Noise, Lasso
        val row4 = barRow()
        listOf(
            CanvasView.Tool.PERSPECTIVE_POINTS to IconButton.Icon.PERSPECTIVE_POINTS,
            CanvasView.Tool.SHEAR_POINTS to IconButton.Icon.SHEAR_POINTS,
            CanvasView.Tool.BEND_POINTS to IconButton.Icon.BEND_POINTS,
            CanvasView.Tool.NOISE to IconButton.Icon.NOISE,
            CanvasView.Tool.LASSO to IconButton.Icon.LASSO
        ).forEach { (tool, ic) ->
            val b = barButton(ic, tool == canvas.tool) { selectTool(tool) }
            toolButtons[tool] = b
            row4.addView(b)
        }
        topBar.addView(row4)

        root.addView(topBar)

        // Shape chooser tray — revealed by Draw Shape button. The primitives
        // live here only; they are not part of the main toolbar.
        shapeTray = HorizontalScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@EditorActivity, 52))
            setBackgroundColor(Color.parseColor("#FF1A1A1A"))
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            visibility = View.GONE
        }
        val shapeBar = Ui.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@EditorActivity, 52))
            setPadding(Ui.dp(this@EditorActivity, 6), 0, Ui.dp(this@EditorActivity, 6), 0)
        }
        listOf(
            CanvasView.Tool.VECTOR_LINE to IconButton.Icon.SHAPE_LINE,
            CanvasView.Tool.VECTOR_RECT to IconButton.Icon.SHAPE_RECT,
            CanvasView.Tool.VECTOR_ELLIPSE to IconButton.Icon.SHAPE_ELLIPSE,
            CanvasView.Tool.VECTOR_TRIANGLE to IconButton.Icon.SHAPE_TRIANGLE,
            CanvasView.Tool.VECTOR_DIAMOND to IconButton.Icon.SHAPE_DIAMOND
        ).forEach { (t, ic) ->
            val b = barButton(ic, t == canvas.tool) { selectTool(t) }
            shapeButtons[t] = b
            shapeBar.addView(b)
        }
        shapeTray.addView(shapeBar)
        root.addView(shapeTray)

        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(Color.parseColor("#FF212121"))
        }
        stage.addView(canvas)
        root.addView(stage)

        val playback = Ui.row(this).apply {
            background = Ui.rounded(this@EditorActivity, Color.parseColor("#FF2C2C2C"), 22)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this@EditorActivity, 46))
                .apply { gravity = Gravity.CENTER_HORIZONTAL; setMargins(Ui.dp(this@EditorActivity, 12), Ui.dp(this@EditorActivity, 4), 0, 0) }
            gravity = Gravity.CENTER_VERTICAL
        }
        playback.addView(icon(IconButton.Icon.PREV) { step(-1) })
        playIcon = icon(IconButton.Icon.PLAY) { togglePlay() }
        playback.addView(playIcon)
        playback.addView(icon(IconButton.Icon.NEXT) { step(1) })
        timeView = TextView(this).apply {
            text = "00:00.00"; textSize = 13f; setTextColor(Color.WHITE)
            setPadding(Ui.dp(this@EditorActivity, 8), 0, Ui.dp(this@EditorActivity, 8), 0)
        }
        playback.addView(timeView)
        root.addView(playback)

        frameRow = Ui.row(this).apply {
            setPadding(Ui.dp(this@EditorActivity, 6), Ui.dp(this@EditorActivity, 6), 0, 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        root.addView(HorizontalScrollView(this).apply { addView(frameRow) })

        layerRow = Ui.row(this).apply { setPadding(Ui.dp(this@EditorActivity, 6), Ui.dp(this@EditorActivity, 4), 0, 0) }
        root.addView(HorizontalScrollView(this).apply { addView(layerRow) })
        audioRow = Ui.row(this).apply { setPadding(Ui.dp(this@EditorActivity, 6), 0, 0, Ui.dp(this@EditorActivity, 4)) }
        root.addView(HorizontalScrollView(this).apply { addView(audioRow) })

        val actions = Ui.row(this).apply {
            setPadding(Ui.dp(this@EditorActivity, 4), Ui.dp(this@EditorActivity, 6), 0, 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        actions.addView(icon(IconButton.Icon.UNDO) { canvas.undo() })
        actions.addView(icon(IconButton.Icon.REDO) { toast("Redo is not implemented yet") })
        actions.addView(icon(IconButton.Icon.COPY) { canvas.copySelected(); toast("Copied") })
        actions.addView(icon(IconButton.Icon.PASTE) { canvas.pasteSelected() })
        actions.addView(icon(IconButton.Icon.IMAGE) { toast("Media import arrives in a later phase") })
        actions.addView(icon(IconButton.Icon.SELECT) { selectTool(CanvasView.Tool.LASSO) })
        root.addView(HorizontalScrollView(this).apply { addView(actions) })

        setContentView(root)
        selectTool(CanvasView.Tool.SELECT_POINT)
        renderTimeline(); renderTracks(); updateTime()
        handleDeepLink()
    }

    private var canvasAspect: Float = 16f / 9f

    private fun icon(type: IconButton.Icon, selected: Boolean = false, onClick: () -> Unit): IconButton =
        IconButton(this).apply {
            icon = type
            active = selected
            this.onClick = onClick
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@EditorActivity, 44), Ui.dp(this@EditorActivity, 44))
        }

    /** Toolbar button that shares the row width instead of leaving a gap on the right. */
    private fun barButton(type: IconButton.Icon, selected: Boolean = false, onClick: () -> Unit): IconButton =
        IconButton(this).apply {
            icon = type
            active = selected
            this.onClick = onClick
            layoutParams = LinearLayout.LayoutParams(0, Ui.dp(this@EditorActivity, 46), 1f)
        }

    private fun toolIcon(tool: CanvasView.Tool): IconButton.Icon = when (tool) {
        CanvasView.Tool.BRUSH -> IconButton.Icon.BRUSH
        CanvasView.Tool.ERASER -> IconButton.Icon.ERASER
        CanvasView.Tool.LASSO -> IconButton.Icon.LASSO
        CanvasView.Tool.FILL -> IconButton.Icon.FILL
        CanvasView.Tool.PAINT_BUCKET -> IconButton.Icon.PAINT_BUCKET
        CanvasView.Tool.TEXT -> IconButton.Icon.TEXT
        CanvasView.Tool.VECTOR_LINE -> IconButton.Icon.SHAPE_LINE
        CanvasView.Tool.VECTOR_RECT -> IconButton.Icon.SHAPE_RECT
        CanvasView.Tool.VECTOR_ELLIPSE -> IconButton.Icon.SHAPE_ELLIPSE
        CanvasView.Tool.VECTOR_TRIANGLE -> IconButton.Icon.SHAPE_TRIANGLE
        CanvasView.Tool.VECTOR_DIAMOND -> IconButton.Icon.SHAPE_DIAMOND
        CanvasView.Tool.FREEHAND -> IconButton.Icon.FREEHAND
        CanvasView.Tool.BLOB_BRUSH -> IconButton.Icon.BLOB
        CanvasView.Tool.INSERT_POINT -> IconButton.Icon.POINT_ADD
        CanvasView.Tool.CURVE -> IconButton.Icon.CURVE
        CanvasView.Tool.SELECT_POINT -> IconButton.Icon.POINT_SELECT
        CanvasView.Tool.TRANSFORM_POINTS -> IconButton.Icon.TRANSFORM
        CanvasView.Tool.CURVATURE -> IconButton.Icon.CURVATURE
        CanvasView.Tool.ERASE_EDGE -> IconButton.Icon.ERASE_EDGE
        CanvasView.Tool.MAGNET -> IconButton.Icon.MAGNET
        CanvasView.Tool.POINT_REDUCTION -> IconButton.Icon.POINT_REDUCTION
        CanvasView.Tool.SCATTER_BRUSH -> IconButton.Icon.SCATTER_BRUSH
        CanvasView.Tool.PERSPECTIVE_POINTS -> IconButton.Icon.PERSPECTIVE_POINTS
        CanvasView.Tool.SHEAR_POINTS -> IconButton.Icon.SHEAR_POINTS
        CanvasView.Tool.BEND_POINTS -> IconButton.Icon.BEND_POINTS
        CanvasView.Tool.NOISE -> IconButton.Icon.NOISE
        else -> IconButton.Icon.SELECT
    }

    private fun isShapeTool(tool: CanvasView.Tool): Boolean = tool == CanvasView.Tool.VECTOR_LINE ||
        tool == CanvasView.Tool.VECTOR_RECT || tool == CanvasView.Tool.VECTOR_ELLIPSE ||
        tool == CanvasView.Tool.VECTOR_TRIANGLE || tool == CanvasView.Tool.VECTOR_DIAMOND

    private fun toggleShapeTray() {
        val show = shapeTray.visibility != View.VISIBLE
        shapeTray.visibility = if (show) View.VISIBLE else View.GONE
        if (show || !isShapeTool(canvas.tool)) shapeAddButton.icon = IconButton.Icon.SHAPE_ADD
        else shapeAddButton.icon = toolIcon(canvas.tool)
        shapeAddButton.active = show || isShapeTool(canvas.tool)
        shapeAddButton.invalidate()
    }

    private fun selectTool(tool: CanvasView.Tool) {
        canvas.tool = tool
        // Repaint every button: setting `active` alone does not invalidate a
        // custom View, which is why only the initially selected tool glowed.
        toolButtons.forEach { (t, b) ->
            b.active = (t == tool)
            b.invalidate()
        }
        shapeButtons.forEach { (t, b) ->
            b.active = (t == tool)
            b.invalidate()
        }
        if (isShapeTool(tool)) {
            shapeAddButton.icon = toolIcon(tool)
            shapeAddButton.active = true
            shapeTray.visibility = View.GONE
        } else {
            shapeAddButton.icon = IconButton.Icon.SHAPE_ADD
            shapeAddButton.active = shapeTray.visibility == View.VISIBLE
        }
        shapeAddButton.invalidate()
    }

    private fun showToolOptions() {
        val options = ArrayList<Pair<String, () -> Unit>>()
        fun add(label: String, action: () -> Unit) { options.add(label to action) }

        add("Reset view") { canvas.resetView() }
        add("Style…") { showStylePanel() }
        when (canvas.tool) {
            CanvasView.Tool.BRUSH -> {
                add("Brush") { pickBrush() }
                add("Size") { seekDialog("Brush size", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
                add("Color") { colorDialog() }
                add("Ruler") { canvas.applyRuler(!canvas.ruler); toast("Ruler ${if (canvas.ruler) "on" else "off"}") }
            }
            CanvasView.Tool.ERASER -> {
                add("Brush") { pickBrush() }
                add("Size") { seekDialog("Eraser size", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
                add("Alpha") { seekDialog("Alpha", 0, 255, canvas.alpha) { canvas.alpha = it } }
                add("Ruler") { canvas.applyRuler(!canvas.ruler) }
            }
            CanvasView.Tool.LASSO -> {
                add("Select") { toast("Tap a shape to select, drag to move") }
                add("Move right") { canvas.moveSelected(0.02f, 0f) }
                add("Move left") { canvas.moveSelected(-0.02f, 0f) }
                add("Delete") { canvas.deleteSelected() }
            }
            CanvasView.Tool.FILL -> {
                add("Color") { colorDialog() }
                add("Fill") { toast("Fill applies on canvas tap") }
            }
            CanvasView.Tool.TEXT -> {
                add("Edit text") {
                    val edit = android.widget.EditText(this).apply { setText(canvas.textValue) }
                    AlertDialog.Builder(this).setTitle("Text").setView(edit)
                        .setPositiveButton("OK") { _, _ -> canvas.textValue = edit.text.toString() }.show()
                }
                add("Font") { pickFont() }
                add("Size") { seekDialog("Text size", 2, 30, (canvas.textSize * 100).toInt()) { canvas.textSize = it / 100f } }
                add("Color") { colorDialog() }
            }
            CanvasView.Tool.VECTOR_LINE, CanvasView.Tool.VECTOR_RECT,
            CanvasView.Tool.VECTOR_ELLIPSE, CanvasView.Tool.VECTOR_TRIANGLE,
            CanvasView.Tool.VECTOR_DIAMOND -> {
                add("Shape style…") { showStyleDialog() }
                add("Fill color") { colorDialog("Fill color") { canvas.fillColor = it } }
                add("Outline color") { colorDialog("Outline color") { canvas.strokeColor = it } }
                add("Line width") { seekDialog("Line width", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
                add("Fill on/off") { canvas.autoFill = !canvas.autoFill; toast("Fill ${if (canvas.autoFill) "on" else "off"}") }
                add("Outline on/off") { canvas.autoOutline = !canvas.autoOutline; toast("Outline ${if (canvas.autoOutline) "on" else "off"}") }
                add("Apply style") { canvas.applySelectedStyle(canvas.autoFill, canvas.autoOutline) }
                add("Show path") { canvas.showPathOverlay = !canvas.showPathOverlay; canvas.invalidate() }
            }
            CanvasView.Tool.FREEHAND, CanvasView.Tool.BLOB_BRUSH -> {
                add("Style…") { showStylePanel() }
                add("Pixel tolerance") { seekDialog("Minimum point spacing", 1, 40, canvas.freehandTolerance) { canvas.freehandTolerance = it } }
                add("Angle tolerance") { seekDialog("Point reduction", 0, 100, canvas.simplifyValue) { canvas.simplifyValue = it } }
                add("Sharp corners") { canvas.sharpCorners = !canvas.sharpCorners; toast("Sharp corners ${if (canvas.sharpCorners) "on" else "off"}") }
                add("Fill on/off") { canvas.autoFill = !canvas.autoFill; toast("Fill ${if (canvas.autoFill) "on" else "off"}") }
                add("Outline on/off") { canvas.autoOutline = !canvas.autoOutline; toast("Outline ${if (canvas.autoOutline) "on" else "off"}") }
                add("Fill color") { colorDialog("Fill color") { canvas.fillColor = it } }
                add("Outline color") { colorDialog("Outline color") { canvas.strokeColor = it } }
                add("Show path") { canvas.showPathOverlay = !canvas.showPathOverlay; canvas.invalidate() }
            }
            CanvasView.Tool.INSERT_POINT, CanvasView.Tool.CURVE -> {
                add("Peak") { canvas.vectorCurvature = 0; toast("Curvature: peak") }
                add("Smooth") { canvas.vectorCurvature = 1; toast("Curvature: smooth") }
                add("Finish") { canvas.finishVectorPath(false) }
                add("Close") { canvas.finishVectorPath(true) }
                add("Cancel") { canvas.cancelVectorPath() }
            }
            CanvasView.Tool.SELECT_POINT, CanvasView.Tool.TRANSFORM_POINTS -> {
                add("Show path") { canvas.showPathOverlay = !canvas.showPathOverlay; canvas.invalidate() }
                add("Show handles") { canvas.showHandles = !canvas.showHandles; canvas.invalidate() }
                add("Connect") { canvas.selectConnectedPoints() }
                add("Scale up") { NativeEngine.vectorScaleSelected(1.1f); canvas.invalidate() }
                add("Scale down") { NativeEngine.vectorScaleSelected(0.9f); canvas.invalidate() }
                add("Rotate") { NativeEngine.vectorRotateSelected(15f); canvas.invalidate() }
                add("Width") { seekDialog("Point width", 1, 100, canvas.brushSize.toInt()) { canvas.applySelectedPointWidth(it / 1000f) } }
                add("Color") { colorDialog { canvas.applySelectedPointColor(it) } }
                add("Hide") { canvas.hideSelectedPoints() }
                add("Show all") { canvas.showAllPoints() }
                add("Delete") { canvas.deleteSelectedPoints() }
                add("Split") { canvas.splitSelectedSegment() }
                add("Round") { seekDialog("Round radius", 1, 50, 8) { canvas.roundSelectedCorners(it / 1000f) } }
                add("Merge") { canvas.mergeSelectedPaths() }
                add("Clear selection") { NativeEngine.vectorClearSelection(); canvas.invalidate() }
            }
            CanvasView.Tool.CURVATURE -> {
                add("Show handles") { canvas.showHandles = !canvas.showHandles; canvas.invalidate() }
                add("Peak") { applyCurvature(0) }
                add("Smooth") { applyCurvature(1) }
                add("Correct") { applyCurvature(1) }
                add("Clear selection") { NativeEngine.vectorClearSelection(); canvas.invalidate() }
            }
            CanvasView.Tool.ERASE_EDGE -> {
                add("Radius") { seekDialog("Erase radius", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
            }
            CanvasView.Tool.PAINT_BUCKET -> {
                add("Mode: fill") { canvas.creationMode = 0; toast("Paint mode: fill") }
                add("Mode: stroke") { canvas.creationMode = 1; toast("Paint mode: stroke") }
                add("Mode: both") { canvas.creationMode = 2; toast("Paint mode: both") }
                add("Color") { colorDialog() }
            }
            else -> {
                add("Size") { seekDialog("Size", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
                add("Color") { colorDialog() }
            }
        }
        val labels = options.map { it.first }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Options").setItems(labels) { _, i ->
            handler.post { options[i].second() }
        }.show()
    }

    private fun togglePlay() {
        playing = !playing
        playIcon.icon = if (playing) IconButton.Icon.PAUSE else IconButton.Icon.PLAY
        playIcon.invalidate()
        if (playing) handler.post(tick) else handler.removeCallbacks(tick)
    }

    private fun pickBrush() {
        AlertDialog.Builder(this).setTitle("Brushes").setItems(brushNames) { _, i ->
            canvas.brushSize = if (i % 3 == 0) 8f else if (i % 3 == 1) 18f else 30f
            toast("Brush: ${brushNames[i]}")
        }.show()
    }

    private fun pickFont() {
        val fonts = arrayOf("Arial", "Serif", "Monospace", "Sans")
        AlertDialog.Builder(this).setTitle("Font").setItems(fonts) { _, i -> canvas.textFont = fonts[i] }.show()
    }

    private fun applyCurvature(value: Int) {
        val path = NativeEngine.vectorSelectedPath()
        val anchor = NativeEngine.vectorSelectedAnchor()
        if (path >= 0 && anchor >= 0) {
            NativeEngine.vectorSetCurvature(path, anchor, value)
            if (value == 1) NativeEngine.vectorCorrectHandles(path, anchor)
            canvas.invalidate()
        } else toast("Select a point first")
    }

    private fun colorDialog(title: String = "Color", onPick: ((Int) -> Unit)? = null) {
        val names = arrayOf("Black", "White", "Red", "Green", "Blue", "Pink", "Cyan", "Yellow",
            "Orange", "Purple", "Grey", "Brown")
        val colors = intArrayOf(Color.BLACK, Color.WHITE, Color.RED, Color.GREEN, Color.BLUE,
            Color.parseColor("#FFE91E63"), Color.CYAN, Color.YELLOW,
            Color.parseColor("#FFFF9800"), Color.parseColor("#FF9C27B0"),
            Color.parseColor("#FF9E9E9E"), Color.parseColor("#FF795548"))
        AlertDialog.Builder(this).setTitle(title).setItems(names) { _, i ->
            if (onPick != null) {
                onPick(colors[i])
            } else {
                canvas.color = colors[i]
                canvas.fillColor = colors[i]
                canvas.strokeColor = colors[i]
            }
        }.show()
    }

    /** Shape style: fill and outline are independent switches. */
    private fun showStyleDialog() {
        val items = arrayOf(
            "Fill: ${if (canvas.autoFill) "on" else "off"}",
            "Outline: ${if (canvas.autoOutline) "on" else "off"}",
            "Fill color",
            "Outline color",
            "Line width",
            "Apply to selected shape"
        )
        AlertDialog.Builder(this).setTitle("Shape style").setItems(items) { _, i ->
            when (i) {
                0 -> {
                    canvas.autoFill = !canvas.autoFill
                    toast("Fill ${if (canvas.autoFill) "on" else "off"}")
                    showStyleDialog()
                }
                1 -> {
                    canvas.autoOutline = !canvas.autoOutline
                    toast("Outline ${if (canvas.autoOutline) "on" else "off"}")
                    showStyleDialog()
                }
                2 -> colorDialog("Fill color") { canvas.fillColor = it }
                3 -> colorDialog("Outline color") { canvas.strokeColor = it }
                4 -> seekDialog("Line width", 1, 100, canvas.brushSize.toInt()) {
                    canvas.brushSize = it.toFloat()
                }
                5 -> {
                    canvas.applySelectedStyle(canvas.autoFill, canvas.autoOutline)
                    toast("Style applied to selected shape")
                }
            }
        }.show()
    }

    /**
     * Reference-style Style panel. Fill and stroke are independent, each with
     * its own colour, and the palette writes to whichever channel is active.
     * Copy/Paste/Reset and "Apply to selected" match the reference window.
     */
    private fun showStylePanel() {
        val pad = Ui.dp(this, 12)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, Ui.dp(this@EditorActivity, 8), pad, Ui.dp(this@EditorActivity, 8))
            setBackgroundColor(Color.parseColor("#FF2B2B2B"))
        }

        fun channelRow(label: String, isFill: Boolean): View {
            val target = if (isFill) 0 else 1
            val row = Ui.row(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(CheckBox(this).apply {
                text = label
                isChecked = if (isFill) canvas.autoFill else canvas.autoOutline
                setTextColor(Color.WHITE)
                setOnCheckedChangeListener { _, v ->
                    if (isFill) canvas.autoFill = v else canvas.autoOutline = v
                    canvas.invalidate()
                }
            })
            row.addView(View(this).apply {
                background = swatchDrawable(if (isFill) canvas.fillColor else canvas.strokeColor,
                    styleTarget == target)
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 46), Ui.dp(this@EditorActivity, 30))
                setOnClickListener {
                    styleTarget = target
                    reopenStylePanel()
                }
            })
            row.addView(Ui.chip(this, "Edit") {
                colorDialog(if (isFill) "Fill color" else "Stroke color") { c ->
                    if (isFill) canvas.fillColor = c else canvas.strokeColor = c
                    canvas.invalidate()
                    reopenStylePanel()
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 56), Ui.dp(this@EditorActivity, 30))
            })
            row.addView(Ui.chip(this, "Pick") { startEyedropper(target) }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 52), Ui.dp(this@EditorActivity, 30))
            })
            return row
        }
        panel.addView(channelRow("Fill", true))
        panel.addView(channelRow("Stroke", false))

        val widthLabel = TextView(this).apply {
            text = "Width ${"%.1f".format(canvas.brushSize)}"
            setTextColor(Color.WHITE)
            textSize = 13f
        }
        panel.addView(widthLabel)
        panel.addView(SeekBar(this).apply {
            max = 99
            progress = (canvas.brushSize.toInt() - 1).coerceIn(0, 99)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    canvas.brushSize = (p + 1).toFloat()
                    widthLabel.text = "Width ${"%.1f".format(canvas.brushSize)}"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        panel.addView(Ui.row(this).apply {
            addView(Ui.label(this@EditorActivity, "Effect", 13f))
            addView(Ui.chip(this@EditorActivity, "Brush…") { pickBrush() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this@EditorActivity, 30))
            })
        })

        panel.addView(Ui.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.label(this@EditorActivity, "Swatches", 13f))
            addView(Ui.chip(this@EditorActivity,
                if (advancedSwatches) "All colors" else "Basic colors") {
                advancedSwatches = !advancedSwatches
                reopenStylePanel()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this@EditorActivity, 30))
            })
            addView(Ui.label(this@EditorActivity,
                if (styleTarget == 0) "→ Fill" else "→ Stroke", 12f, true))
        })

        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val columns = ((widthDp - 32f) / 28f).toInt().coerceIn(6, 14)
        val grid = GridLayout(this).apply { columnCount = columns }
        for (c in paletteColors(advancedSwatches)) {
            grid.addView(View(this).apply {
                setBackgroundColor(c)
                layoutParams = GridLayout.LayoutParams().apply {
                    width = Ui.dp(this@EditorActivity, 26)
                    height = Ui.dp(this@EditorActivity, 24)
                    setMargins(Ui.dp(this@EditorActivity, 1), Ui.dp(this@EditorActivity, 1),
                        Ui.dp(this@EditorActivity, 1), Ui.dp(this@EditorActivity, 1))
                }
                setOnClickListener {
                    if (styleTarget == 0) canvas.fillColor = c else canvas.strokeColor = c
                    canvas.invalidate()
                    reopenStylePanel()
                }
            })
        }
        panel.addView(grid)

        panel.addView(Ui.row(this).apply {
            addView(Ui.chip(this@EditorActivity, "Copy") { copyStyle(); toast("Style copied") })
            addView(Ui.chip(this@EditorActivity, "Paste") { pasteStyle(); reopenStylePanel() })
            addView(Ui.chip(this@EditorActivity, "Reset") { resetStyle(); reopenStylePanel() })
        })

        panel.addView(CheckBox(this).apply {
            text = "Advanced"
            isChecked = advancedSwatches
            setTextColor(Color.WHITE)
            setOnCheckedChangeListener { _, v ->
                advancedSwatches = v
                reopenStylePanel()
            }
        })

        panel.addView(Ui.wideButton(this, "Apply style to selected shape") {
            canvas.applySelectedStyle(canvas.autoFill, canvas.autoOutline)
            toast("Style applied")
        })

        val scroll = ScrollView(this).apply { addView(panel) }
        styleDialog = AlertDialog.Builder(this)
            .setView(scroll)
            .setNegativeButton("Close", null)
            .create()
        styleDialog?.show()
    }

    private fun reopenStylePanel() {
        styleDialog?.dismiss()
        styleDialog = null
        showStylePanel()
    }

    private fun swatchDrawable(color: Int, active: Boolean): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            setStroke(Ui.dp(this@EditorActivity, if (active) 3 else 1),
                if (active) Color.parseColor("#FFE91E63") else Color.parseColor("#FF777777"))
            cornerRadius = Ui.dp(this@EditorActivity, 3).toFloat()
        }

    private fun paletteColors(extended: Boolean): IntArray {
        val out = ArrayList<Int>()
        for (i in 0 until 12) {
            val g = 255 - i * 23
            out.add(Color.rgb(g, g, g))
        }
        val hues = floatArrayOf(0f, 18f, 36f, 55f, 80f, 120f, 150f, 180f,
            200f, 220f, 260f, 300f)
        val rows = if (extended) 4 else 2
        for (r in 0 until rows) {
            val v = (1f - r * 0.20f).coerceIn(0.2f, 1f)
            val s = (0.55f + r * 0.15f).coerceIn(0f, 1f)
            for (h in hues) out.add(Color.HSVToColor(floatArrayOf(h, s, v)))
        }
        val warm = floatArrayOf(20f, 25f, 30f, 15f, 35f, 10f, 40f, 5f, 45f, 22f, 28f, 18f)
        for (h in warm) out.add(Color.HSVToColor(floatArrayOf(h, 0.45f, 0.92f)))
        return out.toIntArray()
    }

    private fun copyStyle() {
        clipFill = canvas.fillColor
        clipStroke = canvas.strokeColor
        clipWidth = canvas.brushSize
        clipAutoFill = canvas.autoFill
        clipAutoOutline = canvas.autoOutline
        clipHasStyle = true
    }

    private fun pasteStyle() {
        if (!clipHasStyle) { toast("Nothing copied"); return }
        canvas.fillColor = clipFill
        canvas.strokeColor = clipStroke
        canvas.brushSize = clipWidth
        canvas.autoFill = clipAutoFill
        canvas.autoOutline = clipAutoOutline
        canvas.invalidate()
    }

    private fun resetStyle() {
        canvas.fillColor = Color.WHITE
        canvas.strokeColor = Color.BLACK
        canvas.brushSize = 12f
        canvas.autoFill = false
        canvas.autoOutline = true
        canvas.invalidate()
    }

    private fun startEyedropper(target: Int) {
        styleTarget = target
        canvas.pickColorMode = true
        canvas.onColorPicked = { c ->
            if (target == 0) canvas.fillColor = c else canvas.strokeColor = c
            canvas.invalidate()
            toast(if (target == 0) "Fill color picked" else "Stroke color picked")
        }
        styleDialog?.dismiss()
        styleDialog = null
        toast("Tap the canvas to pick the ${if (target == 0) "fill" else "stroke"} color")
    }

    private fun seekDialog(title: String, min: Int, max: Int, start: Int, onchange: (Int) -> Unit) {
        val seek = SeekBar(this).apply { this.max = max - min; progress = (start - min).coerceIn(0, max - min) }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { onchange(p + min) }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        AlertDialog.Builder(this).setTitle(title).setView(seek).setPositiveButton("OK", null).show()
    }

    private fun showMoreMenu() {
        AlertDialog.Builder(this).setTitle("Studio")
            .setItems(arrayOf("Save project", "Addons & agents", "Export", "Style…", "Project settings")) { _, which ->
                when (which) {
                    0 -> toast("Saved ${saveProject().name}")
                    1 -> { saveProject(); startActivity(Intent(this, AddonsActivity::class.java)) }
                    2 -> showExportMenu()
                    3 -> showStylePanel()
                    4 -> toast("Canvas ${canvas.aspect}, $fps FPS")
                }
            }.show()
    }

    private fun saveProject(): File {
        val data = NativeEngine.serializeProject()
        return ProjectStore.save(this, data, name)
    }

    private fun step(delta: Int) {
        val count = NativeEngine.frameCount()
        if (count <= 0) return
        canvas.frameIndex = (canvas.frameIndex + delta + count) % count
        NativeEngine.selectFrame(canvas.frameIndex)
        canvas.invalidate(); renderTimeline(); renderTracks(); updateTime()
    }

    private fun addFrame() {
        NativeEngine.addFrame()
        canvas.frameIndex = NativeEngine.currentFrame()
        canvas.invalidate(); renderTimeline(); renderTracks(); updateTime()
    }

    private fun renderTimeline() {
        frameRow.removeAllViews()
        frameRow.addView(icon(IconButton.Icon.PLUS) { addFrame() })
        (0 until NativeEngine.frameCount()).forEach { frameRow.addView(frameChip(it)) }
    }

    private fun frameChip(index: Int): View {
        val selected = index == canvas.frameIndex
        val size = Ui.dp(this, 52)
        val bmp = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
        NativeEngine.render(bmp, index)
        return ImageView(this).apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = Ui.rounded(this@EditorActivity,
                if (selected) Color.parseColor("#FFE91E63") else Color.parseColor("#FF2C2C2C"), 8)
            layoutParams = LinearLayout.LayoutParams(size, size)
                .apply { setMargins(Ui.dp(this@EditorActivity, 4), 0, Ui.dp(this@EditorActivity, 4), 0) }
            setOnClickListener {
                canvas.frameIndex = index
                NativeEngine.selectFrame(index)
                canvas.invalidate(); renderTimeline(); renderTracks(); updateTime()
            }
        }
    }

    private fun renderTracks() {
        layerRow.removeAllViews()
        layerRow.addView(trackLabel("Layer"))
        (0 until NativeEngine.frameCount()).forEach { layerRow.addView(frameChip(it)) }
        audioRow.removeAllViews()
        audioRow.addView(trackLabel("Audio"))
        audioRow.addView(View(this).apply {
            background = Ui.rounded(this@EditorActivity, Color.parseColor("#FF2C2C2C"), 8)
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@EditorActivity, 52), Ui.dp(this@EditorActivity, 24))
        })
    }

    private fun trackLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 12f
        setTextColor(Color.parseColor("#FF212121"))
        background = Ui.rounded(this@EditorActivity, Color.WHITE, 14)
        setPadding(Ui.dp(this@EditorActivity, 12), Ui.dp(this@EditorActivity, 4),
            Ui.dp(this@EditorActivity, 12), Ui.dp(this@EditorActivity, 4))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(0, 0, Ui.dp(this@EditorActivity, 8), 0) }
    }

    private fun updateTime() {
        val seconds = (canvas.frameIndex * 1000L / fps.coerceAtLeast(1)) / 1000.0
        timeView.text = String.format("%02d:%05.2f", seconds.toLong() / 60, seconds % 60)
    }

    private fun showExportMenu() {
        val items = arrayOf("Save project", "Export SVG frames (ZIP)", "Export animated SVG", "Share last export")
        AlertDialog.Builder(this).setTitle("Export").setItems(items) { _, which ->
            when (which) {
                0 -> share(saveProject(), "application/octet-stream")
                1 -> {
                    val zip = File(Paths.exports(this), "mantis_frames_${System.currentTimeMillis()}.zip")
                    ZipOutputStream(FileOutputStream(zip)).use { out ->
                        for (i in 0 until NativeEngine.frameCount()) {
                            out.putNextEntry(ZipEntry(String.format("frame_%03d.svg", i)))
                            out.write(NativeEngine.frameSvg(i).toByteArray())
                            out.closeEntry()
                        }
                    }
                    share(zip, "application/zip")
                }
                2 -> {
                    val svg = File(Paths.exports(this), "mantis_animation_${System.currentTimeMillis()}.svg")
                    svg.writeText(NativeEngine.animatedSvg())
                    share(svg, "image/svg+xml")
                }
                3 -> {
                    val last = Paths.exports(this).listFiles()?.maxByOrNull { it.lastModified() }
                    if (last != null) share(last, "*/*") else toast("No export yet")
                }
            }
        }.show()
    }

    private fun share(file: File, mime: String) {
        val uri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share Mantis export"))
    }

    private fun handleDeepLink() {
        val uri = intent?.data ?: return
        if (uri.scheme != "mantis" || uri.host != "agent") return
        val prompt = uri.getQueryParameter("text").orEmpty()
        val target = uri.getQueryParameter("frames")?.toIntOrNull() ?: NativeEngine.frameCount()
        val newFps = uri.getQueryParameter("fps")?.toIntOrNull() ?: fps
        fps = newFps.coerceIn(1, 30)
        while (NativeEngine.frameCount() < target) NativeEngine.addFrame()
        renderTimeline(); renderTracks()
        startActivity(Intent(this, AddonsActivity::class.java).putExtra("prompt", prompt))
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
