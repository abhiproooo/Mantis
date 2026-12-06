package com.mantis.animation.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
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
    private lateinit var toolsPanel: ToolsPanel
    private var styleDialog: AlertDialog? = null
    // Which channel the palette writes to: 0 = fill, 1 = stroke.
    private var styleTarget = 0
    private var advancedSwatches = false
    private var checkerSelection = false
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

        // Floating Tools palette, grouped like the reference workspace:
        // Draw / Fill / Layer / Camera / Workspace. It overlays the stage and
        // can collapse to a narrow tab, so the paper keeps most of the width.
        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(Color.parseColor("#FF212121"))
        }
        stage.addView(canvas)
        canvas.leftInsetPx = Ui.dp(this, 146).toFloat()

        toolsPanel = ToolsPanel(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                Ui.dp(this@EditorActivity, 146),
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.START or Gravity.TOP)
            onToolSelected = {
                selectTool(it)
                // Keep the canvas as large as possible while drawing: the
                // palette folds away after a tool is chosen and the tab
                // brings it back.
                collapse()
            }
            onAction = { handleToolAction(it) }
            onCollapsedChanged = { collapsed ->
                canvas.leftInsetPx = Ui.dp(
                    this@EditorActivity, if (collapsed) 42 else 146).toFloat()
                canvas.invalidate()
            }
        }
        stage.addView(toolsPanel)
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

    private fun selectTool(tool: CanvasView.Tool) {
        // Never leave an unfinished Curve path active when the user changes
        // tools; finish it quietly so its points are preserved.
        if (tool != CanvasView.Tool.CURVE && tool != CanvasView.Tool.INSERT_POINT) {
            if (canvas.hasActiveVectorPath()) canvas.finishVectorPath(false)
        }
        canvas.clearPreview()
        canvas.tool = tool
        toolsPanel.setSelected(tool)
    }

    private fun handleToolAction(action: ToolsPanel.Action) {
        when (action) {
            ToolsPanel.Action.ADD_FILL -> canvas.addFill()
            ToolsPanel.Action.ADD_STROKE -> canvas.addStroke()
            ToolsPanel.Action.STYLE -> showStylePanel()
            ToolsPanel.Action.TEXT -> selectTool(CanvasView.Tool.TEXT)
            ToolsPanel.Action.ADD_FRAME -> addFrame()
            ToolsPanel.Action.DUP_FRAME -> duplicateFrame()
            ToolsPanel.Action.DEL_FRAME -> deleteFrame()
            ToolsPanel.Action.RESET_VIEW -> canvas.resetView()
            ToolsPanel.Action.ZOOM_IN -> canvas.zoomBy(1.25f)
            ToolsPanel.Action.ZOOM_OUT -> canvas.zoomBy(0.8f)
            ToolsPanel.Action.FIT_VIEW -> canvas.fitView()
            ToolsPanel.Action.UNDO -> canvas.undo()
            ToolsPanel.Action.OPTIONS -> showToolOptions()
            ToolsPanel.Action.EXPORT -> showExportMenu()
            ToolsPanel.Action.MORE -> showMoreMenu()
        }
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
                add("Style…") { showStylePanel() }
                add("Fill color") { colorDialog("Fill color") { canvas.setFillColorValue(it) } }
                add("Outline color") { colorDialog("Outline color") { canvas.setStrokeColorValue(it) } }
                add("Line width") { seekDialog("Line width", 1, 100, canvas.strokeWidth.toInt()) { canvas.setStrokeWidthValue(it.toFloat()) } }
                add("Fill on/off") { canvas.setFillEnabled(!canvas.autoFill) }
                add("Outline on/off") { canvas.setStrokeEnabled(!canvas.autoOutline) }
                add("Apply style") { canvas.applySelectedStyle(canvas.autoFill, canvas.autoOutline) }
                add("Show path") { canvas.showPathOverlay = !canvas.showPathOverlay; canvas.invalidate() }
            }
            CanvasView.Tool.FREEHAND, CanvasView.Tool.BLOB_BRUSH -> {
                add("Style…") { showStylePanel() }
                add("Stroke width") { seekDialog("Stroke width", 1, 100, canvas.strokeWidth.toInt()) { canvas.setStrokeWidthValue(it.toFloat()) } }
                add("Pixel tolerance") { seekDialog("Minimum point spacing", 1, 40, canvas.freehandTolerance) { canvas.freehandTolerance = it } }
                add("Angle tolerance") { seekDialog("Point reduction", 0, 100, canvas.simplifyValue) { canvas.simplifyValue = it } }
                add("Sharp corners") { canvas.sharpCorners = !canvas.sharpCorners; toast("Sharp corners ${if (canvas.sharpCorners) "on" else "off"}") }
                add("Fill on/off") { canvas.setFillEnabled(!canvas.autoFill) }
                add("Outline on/off") { canvas.setStrokeEnabled(!canvas.autoOutline) }
                add("Fill color") { colorDialog("Fill color") { canvas.setFillColorValue(it) } }
                add("Outline color") { colorDialog("Outline color") { canvas.setStrokeColorValue(it) } }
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
                add("Width") { seekDialog("Point width", 1, 100, canvas.strokeWidth.toInt()) { canvas.applySelectedPointWidth(it / 1000f) } }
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

    /**
     * Style panel matching the reference Fill/Stroke window: independent
     * Fill and Stroke channels with swatches and eyedroppers, Width, Effect,
     * a Swatches palette, Copy/Paste/Reset and Advanced/Checker options.
     * Checkbox and width edits apply to the selected shape immediately; with
     * nothing selected they become the defaults for the next shape.
     */
    private fun showStylePanel() {
        val pad = Ui.dp(this, 12)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, Ui.dp(this@EditorActivity, 8), pad, Ui.dp(this@EditorActivity, 8))
            setBackgroundColor(Color.parseColor("#FF2B2B2B"))
        }

        var fillCheck: CheckBox? = null
        var strokeCheck: CheckBox? = null
        var fillSwatch: View? = null
        var strokeSwatch: View? = null
        var widthField: EditText? = null
        var widthSeek: SeekBar? = null
        var updating = false

        fun refreshUi() {
            updating = true
            val info = canvas.selectedStyleInfo()
            fillCheck?.isChecked = info?.get(9)?.let { it > 0.5f } ?: canvas.autoFill
            strokeCheck?.isChecked = info?.get(10)?.let { it > 0.5f } ?: canvas.autoOutline
            fillSwatch?.background = swatchDrawable(canvas.fillColor, styleTarget == 0)
            strokeSwatch?.background = swatchDrawable(canvas.strokeColor, styleTarget == 1)
            widthField?.setText("%.2f".format(canvas.strokeWidth))
            widthSeek?.progress = strokeToProgress(canvas.strokeWidth)
            updating = false
        }

        fun channelRow(label: String, isFill: Boolean): View {
            val target = if (isFill) 0 else 1
            val row = Ui.row(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, Ui.dp(this@EditorActivity, 2), 0, Ui.dp(this@EditorActivity, 2))
            }
            val check = CheckBox(this).apply {
                text = label
                isChecked = if (isFill) canvas.autoFill else canvas.autoOutline
                setTextColor(Color.WHITE)
                textSize = 13f
                setOnCheckedChangeListener { _, v ->
                    if (!updating) {
                        if (isFill) canvas.setFillEnabled(v) else canvas.setStrokeEnabled(v)
                        refreshUi()
                    }
                }
            }
            if (isFill) fillCheck = check else strokeCheck = check
            row.addView(check, LinearLayout.LayoutParams(
                Ui.dp(this@EditorActivity, 78), Ui.dp(this@EditorActivity, 34)))

            val swatch = View(this).apply {
                background = swatchDrawable(
                    if (isFill) canvas.fillColor else canvas.strokeColor,
                    styleTarget == target)
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 44), Ui.dp(this@EditorActivity, 28))
                setOnClickListener {
                    styleTarget = target
                    refreshUi()
                }
            }
            if (isFill) fillSwatch = swatch else strokeSwatch = swatch
            row.addView(swatch)

            row.addView(IconButton(this).apply {
                icon = IconButton.Icon.PENCIL
                compact = true
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 30), Ui.dp(this@EditorActivity, 30))
                onClick = {
                    colorDialog(if (isFill) "Fill color" else "Stroke color") { c ->
                        if (isFill) canvas.setFillColorValue(c) else canvas.setStrokeColorValue(c)
                        styleTarget = target
                        refreshUi()
                    }
                }
            })
            row.addView(IconButton(this).apply {
                icon = IconButton.Icon.EYEDROPPER
                compact = true
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 30), Ui.dp(this@EditorActivity, 30))
                onClick = { startEyedropper(target) }
            })
            if (!isFill) {
                row.addView(Ui.chip(this, "No Brush") {
                    canvas.setStrokeEnabled(false)
                    refreshUi()
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        Ui.dp(this@EditorActivity, 66), Ui.dp(this@EditorActivity, 28))
                })
            }
            return row
        }
        panel.addView(channelRow("Fill", true))
        panel.addView(channelRow("Stroke", false))

        // Width: numeric field like the reference, plus a slim slider for
        // live feedback on a touch screen.
        panel.addView(Ui.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.label(this@EditorActivity, "Width", 13f))
            val field = EditText(this@EditorActivity).apply {
                setText("%.2f".format(canvas.strokeWidth))
                setTextColor(Color.WHITE)
                textSize = 13f
                gravity = Gravity.CENTER
                setSingleLine(true)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                    android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#FF3A3A3A"))
                    setStroke(Ui.dp(this@EditorActivity, 1), Color.parseColor("#FF777777"))
                    cornerRadius = Ui.dp(this@EditorActivity, 3).toFloat()
                }
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        if (updating) return
                        val value = s?.toString()?.toFloatOrNull() ?: return
                        if (value <= 0f) return
                        canvas.setStrokeWidthValue(value, false)
                        widthSeek?.progress = strokeToProgress(value)
                    }
                })
                setOnFocusChangeListener { _, hasFocus ->
                    if (!hasFocus) canvas.setStrokeWidthValue(canvas.strokeWidth, true)
                }
                setOnEditorActionListener { _, _, _ ->
                    canvas.setStrokeWidthValue(canvas.strokeWidth, true)
                    true
                }
            }
            widthField = field
            addView(field, LinearLayout.LayoutParams(
                Ui.dp(this@EditorActivity, 64), Ui.dp(this@EditorActivity, 30)))
        })

        val seek = SeekBar(this).apply {
            max = 99
            progress = strokeToProgress(canvas.strokeWidth)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val width = progressToStroke(p)
                    updating = true
                    widthField?.setText("%.2f".format(width))
                    updating = false
                    canvas.setStrokeWidthValue(width, false)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    canvas.setStrokeWidthValue(canvas.strokeWidth, true)
                    refreshUi()
                }
            })
        }
        widthSeek = seek
        panel.addView(seek)

        // Effect: brush presets. The "-" button clears back to the default.
        val effectNames = arrayOf("None", "Pencil", "Brush", "Marker")
        val effectSizes = floatArrayOf(12f, 8f, 18f, 30f)
        var effectInitialized = false
        val effectSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_item, effectNames).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            layoutParams = LinearLayout.LayoutParams(0, Ui.dp(this@EditorActivity, 30), 1f)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?, view: View?, position: Int, id: Long
                ) {
                    // The first callback is the spinner's initial layout; only
                    // apply sizes after the user actually changes the effect.
                    if (!effectInitialized) {
                        effectInitialized = true
                        return
                    }
                    canvas.brushSize = effectSizes[position]
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        panel.addView(Ui.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.label(this@EditorActivity, "Effect", 13f))
            addView(effectSpinner)
            addView(Ui.chip(this@EditorActivity, "−") {
                effectSpinner.setSelection(0)
                canvas.brushSize = 12f
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 34), Ui.dp(this@EditorActivity, 30))
            })
        })

        panel.addView(Ui.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.label(this@EditorActivity, "Swatches", 13f))
            addView(Ui.chip(this@EditorActivity,
                if (advancedSwatches) "All colors ▼" else "Basic Colors… ▼") {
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
        if (checkerSelection) {
            grid.addView(View(this).apply {
                background = checkerDrawable(26)
                layoutParams = GridLayout.LayoutParams().apply {
                    width = Ui.dp(this@EditorActivity, 26)
                    height = Ui.dp(this@EditorActivity, 24)
                    setMargins(Ui.dp(this@EditorActivity, 1), Ui.dp(this@EditorActivity, 1),
                        Ui.dp(this@EditorActivity, 1), Ui.dp(this@EditorActivity, 1))
                }
                setOnClickListener {
                    if (styleTarget == 0) canvas.setFillColorValue(Color.TRANSPARENT)
                    else canvas.setStrokeColorValue(Color.TRANSPARENT)
                    refreshUi()
                }
            })
        }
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
                    if (styleTarget == 0) canvas.setFillColorValue(c)
                    else canvas.setStrokeColorValue(c)
                    refreshUi()
                }
            })
        }
        panel.addView(grid)

        panel.addView(Ui.row(this).apply {
            addView(Ui.chip(this@EditorActivity, "Copy") { copyStyle(); toast("Style copied") })
            addView(Ui.chip(this@EditorActivity, "Paste") { pasteStyle(); refreshUi() })
            addView(Ui.chip(this@EditorActivity, "Reset") { resetStyle(); refreshUi() })
        })

        panel.addView(Ui.row(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(CheckBox(this@EditorActivity).apply {
                text = "Advanced"
                isChecked = advancedSwatches
                setTextColor(Color.WHITE)
                textSize = 12f
                setOnCheckedChangeListener { _, v ->
                    if (v != advancedSwatches) {
                        advancedSwatches = v
                        reopenStylePanel()
                    }
                }
            })
            addView(CheckBox(this@EditorActivity).apply {
                text = "Checker selection"
                isChecked = checkerSelection
                setTextColor(Color.WHITE)
                textSize = 12f
                setOnCheckedChangeListener { _, v ->
                    if (v != checkerSelection) {
                        checkerSelection = v
                        reopenStylePanel()
                    }
                }
            })
        })

        refreshUi()

        val scroll = ScrollView(this).apply { addView(panel) }
        styleDialog = AlertDialog.Builder(this)
            .setTitle("Style")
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

    private fun strokeToProgress(width: Float): Int =
        (((width.coerceIn(0.5f, 100f) - 0.5f) / 99.5f) * 99f).toInt().coerceIn(0, 99)

    private fun progressToStroke(progress: Int): Float =
        0.5f + (progress.coerceIn(0, 99) / 99f) * 99.5f

    private fun swatchDrawable(color: Int, active: Boolean): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            setStroke(Ui.dp(this@EditorActivity, if (active) 3 else 1),
                if (active) Color.parseColor("#FFE91E63") else Color.parseColor("#FF777777"))
            cornerRadius = Ui.dp(this@EditorActivity, 3).toFloat()
        }

    /** Checkerboard tile used by "Checker selection" for transparency. */
    private fun checkerDrawable(sizeDp: Int): BitmapDrawable {
        val size = Ui.dp(this, sizeDp).coerceAtLeast(8)
        val cell = (size / 4).coerceAtLeast(2)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint()
        p.color = Color.WHITE
        c.drawRect(0f, 0f, size.toFloat(), size.toFloat(), p)
        p.color = Color.parseColor("#FFBDBDBD")
        var y = 0
        while (y < size) {
            var x = 0
            while (x < size) {
                if (((x / cell) + (y / cell)) % 2 == 1) {
                    c.drawRect(x.toFloat(), y.toFloat(),
                        (x + cell).toFloat(), (y + cell).toFloat(), p)
                }
                x += cell
            }
            y += cell
        }
        return BitmapDrawable(resources, bmp)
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
        clipWidth = canvas.strokeWidth
        clipAutoFill = canvas.autoFill
        clipAutoOutline = canvas.autoOutline
        clipHasStyle = true
    }

    private fun pasteStyle() {
        if (!clipHasStyle) { toast("Nothing copied"); return }
        canvas.setFillColorValue(clipFill)
        canvas.setStrokeColorValue(clipStroke)
        canvas.setStrokeWidthValue(clipWidth)
        canvas.setFillEnabled(clipAutoFill)
        canvas.setStrokeEnabled(clipAutoOutline)
        canvas.invalidate()
    }

    private fun resetStyle() {
        canvas.setFillColorValue(Color.WHITE)
        canvas.setStrokeColorValue(Color.BLACK)
        canvas.setStrokeWidthValue(2.67f)
        canvas.setFillEnabled(false)
        canvas.setStrokeEnabled(true)
        canvas.invalidate()
    }

    private fun startEyedropper(target: Int) {
        styleTarget = target
        canvas.pickColorMode = true
        canvas.onColorPicked = { c ->
            if (target == 0) canvas.setFillColorValue(c) else canvas.setStrokeColorValue(c)
            canvas.invalidate()
            toast(if (target == 0) "Fill color picked" else "Stroke color picked")
            // Bring the Style panel back after the sample so Fill/Stroke can
            // be adjusted without reopening the menu.
            showStylePanel()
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

    private fun duplicateFrame() {
        NativeEngine.duplicateFrame()
        canvas.frameIndex = NativeEngine.currentFrame()
        canvas.invalidate(); renderTimeline(); renderTracks(); updateTime()
    }

    private fun deleteFrame() {
        if (NativeEngine.frameCount() <= 1) {
            toast("Keep at least one frame")
            return
        }
        NativeEngine.deleteFrame()
        val count = NativeEngine.frameCount().coerceAtLeast(1)
        canvas.frameIndex = NativeEngine.currentFrame().coerceIn(0, count - 1)
        NativeEngine.selectFrame(canvas.frameIndex)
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
