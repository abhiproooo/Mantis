package com.mantis.animation.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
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
import com.mantis.animation.audio.AudioEnvelope
import com.mantis.animation.image.ImageCache
import com.mantis.animation.mcp.McpHost
import com.mantis.animation.character.CharacterLibrary
import com.mantis.animation.VideoExporter
import com.mantis.animation.nativebridge.NativeEngine
import com.mantis.animation.storage.ProjectStore
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EditorActivity : Activity() {

    private companion object {
        const val REQ_CHARACTER = 41
        const val REQ_AUDIO = 42
        const val REQ_IMAGE = 43
        const val REQ_BG_IMAGE = 44
    }

    private lateinit var canvas: CanvasView
    private lateinit var frameRow: LinearLayout
    private lateinit var layerRow: LinearLayout
    private lateinit var timeView: TextView
    private lateinit var playIcon: IconButton
    private var name: String = "Untitled"
    private var fps: Int = 25
    private var playing = false
    private var previewMode = false
    // Path outline, anchors and handles; off shows the art alone.
    private var guidesVisible = true
    private lateinit var guidesIcon: IconButton
    // Editing chrome hidden while reviewing the animation.
    private val chromeViews = ArrayList<View>()
    private var audioPlayer: MediaPlayer? = null
    private var audioFile: File? = null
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
                canvas.invalidate(); canvas.bumpArtCache()
                updatePlayhead(); updateTime()
            }
            handler.postDelayed(this, (1000L / fps.coerceAtLeast(1)).coerceAtLeast(16L))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Tablets get Moho's wide arrangement: tools on the left, canvas and
        // timeline in the middle, layers on the right. Phones stay stacked.
        val isTablet = resources.configuration.smallestScreenWidthDp >= 600
        val path = intent.getStringExtra("projectPath")
        if (path != null) {
            val data = ProjectStore.read(File(path))
            NativeEngine.loadProject(data)
            ProjectStore.meta(data)?.let { name = it.name; fps = it.fps }
        } else {
            NativeEngine.createProject("Untitled", 1280, 720, 25)
        }
        intent.getStringExtra("name")?.let { name = it }
        intent.getIntExtra("width", 0).let { if (it > 0) canvasAspect = it.toFloat() / intent.getIntExtra("height", 720).coerceAtLeast(1) }
        intent.getIntExtra("fps", 0).let { if (it > 0) fps = it.coerceIn(1, 40) }

        val root = Ui.column(this).apply { setBackgroundColor(Ui.background()) }

        canvas = CanvasView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            aspect = canvasAspect
            frameIndex = NativeEngine.currentFrame()
            onCommit = { renderTimeline(); renderTracks() }
            onSelectionChanged = { updateToolOptions(canvas.tool) }
        }

        // Top Tools toolbar, matching the sketch: a blank header line, the
        // Draw tools six per row, then the Fill/Stroke bar. The canvas keeps
        // the middle and the timeline stays below.
        toolsPanel = ToolsPanel(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = Ui.dp(this@EditorActivity, 14) }
            onToolSelected = { selectTool(it) }
            onAction = { handleToolAction(it) }
            onPageChanged = { canvas.showBoneOverlay = it == ToolsPanel.Page.BONE }
        }
        if (isTablet) toolsPanel.columns = 4
        if (!isTablet) {
            root.addView(toolsPanel)
            chromeViews.add(toolsPanel)
        }
        refreshStyleBar()

        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(Color.parseColor("#FF212121"))
        }
        stage.addView(canvas)
        if (!isTablet) root.addView(stage)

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
            setOnClickListener { seekFrameDialog() }
        }
        playback.addView(timeView)
        if (!isTablet) root.addView(playback)

        // Lower area: Timeline on the left, Layers dock on the right (Moho).
        val lower = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@EditorActivity, 128))
        }
        val layersBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.4f)
            setPadding(Ui.dp(this@EditorActivity, 6), Ui.dp(this@EditorActivity, 2),
                Ui.dp(this@EditorActivity, 2), 0)
        }
        layersBox.addView(TextView(this).apply {
            text = "Layers (hold-drag layer onto another to group)"
            setTextColor(Color.WHITE)
            textSize = 11f
        })
        layerRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        layersBox.addView(ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isVerticalScrollBarEnabled = false
            addView(layerRow)
        })

        val timelineBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.6f)
            setPadding(Ui.dp(this@EditorActivity, 2), Ui.dp(this@EditorActivity, 2), 0, 0)
        }
        timelineBox.addView(TextView(this).apply {
            text = "Timeline"
            setTextColor(Color.WHITE)
            textSize = 11f
        })
        frameRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, Ui.dp(this@EditorActivity, 4), 0, 0)
        }
        timelineBox.addView(HorizontalScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isHorizontalScrollBarEnabled = false
            addView(frameRow)
        })
        if (!isTablet) {
            lower.addView(timelineBox)
            lower.addView(layersBox)
            root.addView(lower)
            chromeViews.add(lower)
        } else {
            // Wide layout: the tools become a left column (scrollable), the
            // timeline sits under the canvas, and the Layers dock keeps the
            // right edge, as in Moho on a big display.
            val mainRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            }
            mainRow.addView(ScrollView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 300), ViewGroup.LayoutParams.MATCH_PARENT)
                isVerticalScrollBarEnabled = false
                addView(toolsPanel)
            })
            val center = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }
            center.addView(stage)
            center.addView(playback)
            center.addView(timelineBox, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@EditorActivity, 220)))
            mainRow.addView(center)
            mainRow.addView(layersBox, LinearLayout.LayoutParams(
                Ui.dp(this@EditorActivity, 260), ViewGroup.LayoutParams.MATCH_PARENT))
            root.addView(mainRow)
            chromeViews.add(mainRow)
        }

        val actions = Ui.row(this).apply {
            setPadding(Ui.dp(this@EditorActivity, 4), Ui.dp(this@EditorActivity, 6), 0, 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        actions.addView(icon(IconButton.Icon.UNDO) { undo() })
        actions.addView(icon(IconButton.Icon.REDO) { redo() })
        actions.addView(icon(IconButton.Icon.COPY) { canvas.copySelected(); toast("Copied") })
        actions.addView(icon(IconButton.Icon.PASTE) { NativeEngine.pushUndo(); canvas.pasteSelected() })
        actions.addView(icon(IconButton.Icon.IMAGE) { pickImage() })
        actions.addView(icon(IconButton.Icon.SELECT) { selectTool(CanvasView.Tool.LASSO) })
        // These lived in the old side palette; keep them reachable now that
        // the top toolbar is Draw-only.
        actions.addView(icon(IconButton.Icon.TEXT) { selectTool(CanvasView.Tool.TEXT) })
        actions.addView(icon(IconButton.Icon.OPTIONS) { showToolOptions() })
        // Back to the original viewport size after panning/zooming.
        actions.addView(icon(IconButton.Icon.FIT_VIEW) { canvas.fitView() })
        actions.addView(icon(IconButton.Icon.ONION) { canvas.toggleOnionSkin() })
        guidesIcon = icon(IconButton.Icon.HANDLE, true) { toggleGuides() }
        actions.addView(guidesIcon)
        actions.addView(icon(IconButton.Icon.MORE) { showMoreMenu() })
        val actionScroll = HorizontalScrollView(this).apply { addView(actions) }
        root.addView(actionScroll)
        chromeViews.add(actionScroll)

        setContentView(root)
        selectTool(CanvasView.Tool.SELECT_POINT)
        renderTimeline(); renderTracks(); updateTime()
        prepareAudio()
        reloadImages()
        handleDeepLink()
    }

    private var canvasAspect: Float = 16f / 9f
    // Timeline cells kept so playback can move the playhead without rebuilding
    // every row: (frame, view, isRuler).
    private val playheadCells = ArrayList<Triple<Int, View, Boolean>>()
    // Timeline body: 0 channels/tracks, 1 motion graph.
    private var timelineMode = 0
    private var graphView: GraphView? = null

    private fun icon(type: IconButton.Icon, selected: Boolean = false, onClick: () -> Unit): IconButton =
        IconButton(this).apply {
            icon = type
            active = selected
            // Name every bottom-bar icon for accessibility and clarity.
            contentDescription = when (type) {
                IconButton.Icon.UNDO -> "Undo"
                IconButton.Icon.REDO -> "Redo"
                IconButton.Icon.COPY -> "Copy"
                IconButton.Icon.PASTE -> "Paste"
                IconButton.Icon.IMAGE -> "Import image"
                IconButton.Icon.SELECT -> "Lasso select"
                IconButton.Icon.TEXT -> "Text tool"
                IconButton.Icon.OPTIONS -> "Tool options"
                IconButton.Icon.FIT_VIEW -> "Fit view"
                IconButton.Icon.ONION -> "Onion skin"
                IconButton.Icon.HANDLE -> "Guides"
                IconButton.Icon.MORE -> "More"
                else -> type.name.lowercase().replace('_', ' ')
                    .replaceFirstChar { it.titlecase() }
            }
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

    private fun toolDisplayName(tool: CanvasView.Tool): String = when (tool) {
        CanvasView.Tool.BRUSH -> "Brush"
        CanvasView.Tool.ERASER -> "Eraser"
        CanvasView.Tool.LASSO -> "Lasso"
        CanvasView.Tool.FILL -> "Fill"
        CanvasView.Tool.TEXT -> "Text"
        CanvasView.Tool.SMUDGE -> "Smudge"
        CanvasView.Tool.BLUR -> "Blur"
        CanvasView.Tool.LINE -> "Line"
        CanvasView.Tool.RECT -> "Rectangle"
        CanvasView.Tool.ELLIPSE -> "Ellipse"
        CanvasView.Tool.VECTOR_LINE -> "Line"
        CanvasView.Tool.VECTOR_RECT -> "Rectangle"
        CanvasView.Tool.VECTOR_ELLIPSE -> "Ellipse"
        CanvasView.Tool.VECTOR_TRIANGLE -> "Triangle"
        CanvasView.Tool.VECTOR_DIAMOND -> "Diamond"
        CanvasView.Tool.FREEHAND -> "Freehand"
        CanvasView.Tool.BLOB_BRUSH -> "Blob Brush"
        CanvasView.Tool.INSERT_POINT -> "Add Point"
        CanvasView.Tool.CURVE -> "Curve"
        CanvasView.Tool.SELECT_POINT -> "Select Points"
        CanvasView.Tool.TRANSFORM_POINTS -> "Transform Points"
        CanvasView.Tool.CURVATURE -> "Curvature"
        CanvasView.Tool.ERASE_EDGE -> "Erase Edge"
        CanvasView.Tool.PAINT_BUCKET -> "Paint Bucket"
        CanvasView.Tool.MAGNET -> "Magnet"
        CanvasView.Tool.POINT_REDUCTION -> "Point Reduction"
        CanvasView.Tool.SCATTER_BRUSH -> "Scatter Brush"
        CanvasView.Tool.PERSPECTIVE_POINTS -> "Perspective Points"
        CanvasView.Tool.SHEAR_POINTS -> "Shear Points"
        CanvasView.Tool.BEND_POINTS -> "Bend Points"
        CanvasView.Tool.NOISE -> "Noise"
        CanvasView.Tool.LAYER_TRANSFORM -> "Transform Layer"
        CanvasView.Tool.LAYER_ORIGIN -> "Set Origin"
        CanvasView.Tool.LAYER_ROTATE -> "Rotate Layer"
        CanvasView.Tool.LAYER_SHEAR -> "Shear Layer"
        CanvasView.Tool.LAYER_Z -> "Translate Z"
        CanvasView.Tool.BONE_ADD -> "Add Bone"
        CanvasView.Tool.BONE_ROTATE -> "Rotate Bone"
        CanvasView.Tool.BONE_SCALE -> "Scale Bone"
        CanvasView.Tool.BONE_MOVE -> "Move Bone"
        CanvasView.Tool.BIND_POINTS -> "Bind Points"
        CanvasView.Tool.LINE_WIDTH -> "Line Width"
        CanvasView.Tool.STROKE_EXPOSURE -> "Stroke Exposure"
        CanvasView.Tool.CAMERA_TRACK -> "Camera Track"
        CanvasView.Tool.CAMERA_ZOOM -> "Camera Zoom"
        CanvasView.Tool.CAMERA_ROTATE -> "Camera Rotate"
        CanvasView.Tool.CAMERA_PAN_TILT -> "Camera Pan/Tilt"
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
        CanvasView.Tool.LAYER_TRANSFORM -> IconButton.Icon.TRANSFORM
        CanvasView.Tool.LAYER_ORIGIN -> IconButton.Icon.MOVE
        CanvasView.Tool.LAYER_ROTATE -> IconButton.Icon.CURVE
        CanvasView.Tool.LAYER_SHEAR -> IconButton.Icon.SHEAR_POINTS
        CanvasView.Tool.LAYER_Z -> IconButton.Icon.Z_AXIS
        CanvasView.Tool.BONE_ADD -> IconButton.Icon.BONE
        CanvasView.Tool.BONE_ROTATE -> IconButton.Icon.BONE_ROTATE
        CanvasView.Tool.BONE_SCALE -> IconButton.Icon.SIZE
        CanvasView.Tool.BONE_MOVE -> IconButton.Icon.MOVE
        CanvasView.Tool.LINE_WIDTH -> IconButton.Icon.SIZE
        CanvasView.Tool.STROKE_EXPOSURE -> IconButton.Icon.CURVE
        CanvasView.Tool.CAMERA_TRACK -> IconButton.Icon.CAMERA_TRACK
        CanvasView.Tool.CAMERA_ZOOM -> IconButton.Icon.CAMERA_ZOOM
        CanvasView.Tool.CAMERA_ROTATE -> IconButton.Icon.CAMERA_ROTATE
        CanvasView.Tool.CAMERA_PAN_TILT -> IconButton.Icon.CAMERA_TILT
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
        updateToolOptions(tool)
    }

    /** Contextual options line above the toolbar, like Moho's tool options. */
    private fun updateToolOptions(tool: CanvasView.Tool) {
        if (!::toolsPanel.isInitialized) return
        toolsPanel.setToolOptions(toolOptions(tool))
    }

    private fun optionChip(
        label: String, active: Boolean = false, onClick: (() -> Unit)? = null
    ): TextView = TextView(this).apply {
        text = label
        textSize = 9f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(Ui.dp(this@EditorActivity, 6), 0, Ui.dp(this@EditorActivity, 6), 0)
        background = GradientDrawable().apply {
            setColor(if (active) Color.parseColor("#FFFF6D00")
                else Color.parseColor("#33FFFFFF"))
            cornerRadius = Ui.dp(this@EditorActivity, 4).toFloat()
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this@EditorActivity, 20)
        ).apply { setMargins(Ui.dp(this@EditorActivity, 2), 0, Ui.dp(this@EditorActivity, 2), 0) }
        if (onClick != null) setOnClickListener { onClick() }
    }

    private fun toolOptions(tool: CanvasView.Tool): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun chip(label: String, active: Boolean = false, action: (() -> Unit)? = null) {
            row.addView(optionChip(label, active, action))
        }
        fun refresh() { updateToolOptions(canvas.tool) }
        // Always announce the active tool so a tap on an icon tool (Add Bone
        // and friends) does not look like nothing happened.
        chip("${toolDisplayName(tool)} tool selected", active = true)
        when (tool) {
            CanvasView.Tool.BIND_POINTS -> {
                chip("Tap points / marquee to select")
                chip("Tap a bone to retarget")
                chip("Bind selected") {
                    bindSelectedPoints(); refresh()
                }
                chip("Done") { selectTool(CanvasView.Tool.BONE_ROTATE) }
            }
            CanvasView.Tool.SELECT_POINT -> {
                chip("Marquee")
                chip("Shift adds")
                chip("Weld") {
                    val n = canvas.weldSelected()
                    if (n > 0) { toast("Welded"); refresh() }
                    else toast("Select points to weld")
                }
                if (NativeEngine.vectorSelectedSegment() >= 0) {
                    chip("Hide edge") {
                        if (canvas.hideSelectedSegment()) { toast("Edge hidden"); refresh() }
                        else toast("Select an edge first")
                    }
                }
                chip("Show all") {
                    NativeEngine.vectorShowAll(); canvas.invalidate(); canvas.bumpArtCache(); refresh()
                }
                chip("Link handles", canvas.linkHandles) {
                    canvas.linkHandles = !canvas.linkHandles; refresh()
                }
                chip("Zoom sel.") { canvas.zoomToSelection() }
            }
            CanvasView.Tool.TRANSFORM_POINTS -> {
                chip("Shift constrains")
                chip("Alt centre")
            }
            CanvasView.Tool.INSERT_POINT -> {
                chip("Smooth", canvas.vectorCurvature == 1) {
                    canvas.vectorCurvature = 1; refresh()
                }
                chip("Peak", canvas.vectorCurvature == 0) {
                    canvas.vectorCurvature = 0; refresh()
                }
                chip("Auto-weld", canvas.autoWeld) {
                    canvas.autoWeld = !canvas.autoWeld; refresh()
                }
            }
            CanvasView.Tool.CURVATURE -> {
                chip("Peak") { applyCurvature(0) }
                chip("Smooth") { applyCurvature(1) }
                chip("Link handles", canvas.linkHandles) {
                    canvas.linkHandles = !canvas.linkHandles; refresh()
                }
                chip("Shift constrains")
            }
            CanvasView.Tool.FREEHAND -> {
                chip("Sharp", canvas.sharpCorners) {
                    canvas.sharpCorners = !canvas.sharpCorners; refresh()
                }
                chip("Fill", canvas.autoFill) {
                    canvas.setFillEnabled(!canvas.autoFill); refresh()
                }
                chip("Outline", canvas.autoOutline) {
                    canvas.setStrokeEnabled(!canvas.autoOutline); refresh()
                }
                chip("Tolerance") {
                    seekDialog("Minimum point spacing", 1, 40, canvas.freehandTolerance) {
                        canvas.freehandTolerance = it
                    }
                }
                chip("Weld") {
                    val n = canvas.weldSelected()
                    if (n > 0) { toast("Welded"); refresh() } else toast("Nothing to weld")
                }
            }
            CanvasView.Tool.MAGNET -> {
                chip("Radius") {
                    seekDialog("Magnet radius", 1, 100, canvas.brushSize.toInt()) {
                        canvas.brushSize = it.toFloat()
                    }
                }
                chip("Falloff")
            }
            CanvasView.Tool.ERASER -> {
                chip("Erase")
                chip("Ctrl selects")
            }
            CanvasView.Tool.ERASE_EDGE -> {
                chip("Hides edge")
                chip("Show all") {
                    NativeEngine.vectorShowAll(); canvas.invalidate(); canvas.bumpArtCache()
                }
            }
            CanvasView.Tool.PERSPECTIVE_POINTS -> chip("Horizontal")
            CanvasView.Tool.POINT_REDUCTION -> chip("Tolerance") {
                seekDialog("Reduction tolerance", 1, 100, canvas.brushSize.toInt()) {
                    canvas.brushSize = it.toFloat()
                }
            }
            CanvasView.Tool.VECTOR_LINE, CanvasView.Tool.VECTOR_RECT,
            CanvasView.Tool.VECTOR_ELLIPSE, CanvasView.Tool.VECTOR_TRIANGLE,
            CanvasView.Tool.VECTOR_DIAMOND -> {
                chip("Line", tool == CanvasView.Tool.VECTOR_LINE) {
                    selectTool(CanvasView.Tool.VECTOR_LINE)
                }
                chip("Rect", tool == CanvasView.Tool.VECTOR_RECT) {
                    selectTool(CanvasView.Tool.VECTOR_RECT)
                }
                chip("Oval", tool == CanvasView.Tool.VECTOR_ELLIPSE) {
                    selectTool(CanvasView.Tool.VECTOR_ELLIPSE)
                }
                chip("Tri", tool == CanvasView.Tool.VECTOR_TRIANGLE) {
                    selectTool(CanvasView.Tool.VECTOR_TRIANGLE)
                }
                chip("Diamond", tool == CanvasView.Tool.VECTOR_DIAMOND) {
                    selectTool(CanvasView.Tool.VECTOR_DIAMOND)
                }
                chip("Shift constrains")
            }
            CanvasView.Tool.LAYER_TRANSFORM, CanvasView.Tool.LAYER_ORIGIN,
            CanvasView.Tool.LAYER_ROTATE, CanvasView.Tool.LAYER_SHEAR -> {
                chip("Auto-key", canvas.autoKey) {
                    canvas.autoKey = !canvas.autoKey; refresh()
                }
                chip("Set key") { keyActiveLayer(); refresh() }
                chip("Clear keys") {
                    NativeEngine.clearLayerKeys(NativeEngine.activeLayer())
                    renderTimeline(); renderTracks(); canvas.invalidate(); canvas.bumpArtCache(); refresh()
                }
                chip("Reset") {
                    val layer = NativeEngine.activeLayer()
                    val defaults = listOf(
                        NativeEngine.CH_TX to 0f, NativeEngine.CH_TY to 0f,
                        NativeEngine.CH_SCALE to 1f, NativeEngine.CH_ROT to 0f,
                        NativeEngine.CH_SHEAR to 0f, NativeEngine.CH_ORIGIN_X to 0.5f,
                        NativeEngine.CH_ORIGIN_Y to 0.5f)
                    for ((ch, v) in defaults) {
                        if (NativeEngine.layerChannelHasKeys(layer, ch))
                            NativeEngine.setLayerChannelKey(layer, ch, canvas.frameIndex, v)
                        else NativeEngine.setLayerBaseValue(layer, ch, v)
                    }
                    canvas.invalidate(); canvas.bumpArtCache(); renderTimeline(); renderTracks()
                }
            }
            else -> chip(tool.name.lowercase().replace('_', ' '))
        }
        return row
    }

    private fun handleToolAction(action: ToolsPanel.Action) {
        when (action) {
            ToolsPanel.Action.SHAPES -> showShapePicker()
            ToolsPanel.Action.TEXT -> selectTool(CanvasView.Tool.TEXT)
            ToolsPanel.Action.EYEDROPPER -> startEyedropper(styleTarget)
            ToolsPanel.Action.TRANSFORM_LAYER -> selectTool(CanvasView.Tool.LAYER_TRANSFORM)
            ToolsPanel.Action.SET_ORIGIN -> selectTool(CanvasView.Tool.LAYER_ORIGIN)
            ToolsPanel.Action.ROTATE_LAYER -> selectTool(CanvasView.Tool.LAYER_ROTATE)
            ToolsPanel.Action.SHEAR_LAYER -> selectTool(CanvasView.Tool.LAYER_SHEAR)
            ToolsPanel.Action.TRANSLATE_Z -> selectTool(CanvasView.Tool.LAYER_Z)
            ToolsPanel.Action.ADD_BONE -> selectTool(CanvasView.Tool.BONE_ADD)
            ToolsPanel.Action.ROTATE_BONE -> selectTool(CanvasView.Tool.BONE_ROTATE)
            ToolsPanel.Action.SCALE_BONE -> selectTool(CanvasView.Tool.BONE_SCALE)
            ToolsPanel.Action.MOVE_BONE -> selectTool(CanvasView.Tool.BONE_MOVE)
            ToolsPanel.Action.SELECT_BONE -> pickBone(NativeEngine.activeLayer())
            ToolsPanel.Action.BONE_STRENGTH -> boneStrengthDialog()
            ToolsPanel.Action.SMART_BONE -> boneSmartActionDialog()
            ToolsPanel.Action.DELETE_BONE -> deleteSelectedBone()
            ToolsPanel.Action.CLEAR_BONE_KEYS -> clearSelectedBoneKeys()
            ToolsPanel.Action.BIND_POINTS -> selectTool(CanvasView.Tool.BIND_POINTS)
            ToolsPanel.Action.ADD_WEIGHT -> bindModeAction("weight")
            ToolsPanel.Action.UNBIND_POINTS -> bindModeAction("unbind")
            ToolsPanel.Action.BONE_SETTINGS -> showBoneSettings()
            ToolsPanel.Action.REST_POSE -> {
                canvas.toggleRestPose()
                toast(if (canvas.editRestPose) "Editing the rest pose"
                    else "Showing the bone pose")
            }
            ToolsPanel.Action.DESELECT_BONE -> {
                NativeEngine.selectBone(NativeEngine.activeLayer(), -1)
                canvas.invalidate(); canvas.bumpArtCache()
            }
            ToolsPanel.Action.CREATE_SHAPE -> canvas.createShapeFromSelection()
            ToolsPanel.Action.DELETE_SHAPE -> {
                if (NativeEngine.vectorSelectedPath() < 0) toast("Select a shape first")
                else {
                    NativeEngine.pushUndo()
                    canvas.deleteSelectedShape()
                }
            }
            ToolsPanel.Action.COLOR_POINTS -> colorDialog { canvas.applySelectedPointColor(it) }
            ToolsPanel.Action.STYLES -> showStylesDialog()
            ToolsPanel.Action.WORKSPACE_FIT -> canvas.fitView()
            ToolsPanel.Action.WORKSPACE_RESET -> canvas.resetView()
            ToolsPanel.Action.WORKSPACE_ZOOM_IN -> canvas.zoomBy(1.25f)
            ToolsPanel.Action.WORKSPACE_ZOOM_OUT -> canvas.zoomBy(0.8f)
            ToolsPanel.Action.WORKSPACE_ONION -> canvas.toggleOnionSkin()
            ToolsPanel.Action.WORKSPACE_GUIDES -> toggleGuides()
            ToolsPanel.Action.CAMERA_TRACK -> selectTool(CanvasView.Tool.CAMERA_TRACK)
            ToolsPanel.Action.CAMERA_ZOOM -> selectTool(CanvasView.Tool.CAMERA_ZOOM)
            ToolsPanel.Action.CAMERA_ROTATE -> selectTool(CanvasView.Tool.CAMERA_ROTATE)
            ToolsPanel.Action.CAMERA_PAN_TILT -> selectTool(CanvasView.Tool.CAMERA_PAN_TILT)
            ToolsPanel.Action.CAMERA_RESET -> resetCamera()
            ToolsPanel.Action.FOLLOW_CURVE -> showFollowCurveDialog(NativeEngine.activeLayer())
        }
    }

    /** "Draw shape" opens the primitive picker from the sketch. */
    private fun showShapePicker() {
        val names = arrayOf("Line", "Rectangle", "Ellipse", "Triangle", "Diamond")
        val tools = arrayOf(CanvasView.Tool.VECTOR_LINE, CanvasView.Tool.VECTOR_RECT,
            CanvasView.Tool.VECTOR_ELLIPSE, CanvasView.Tool.VECTOR_TRIANGLE,
            CanvasView.Tool.VECTOR_DIAMOND)
        AlertDialog.Builder(this).setTitle("Draw shape")
            .setItems(names) { _, i -> selectTool(tools[i]) }.show()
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
                add("Move right") { NativeEngine.pushUndo(); canvas.moveSelected(0.02f, 0f) }
                add("Move left") { NativeEngine.pushUndo(); canvas.moveSelected(-0.02f, 0f) }
                add("Delete") { NativeEngine.pushUndo(); canvas.deleteSelected() }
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
                add("Apply style") { NativeEngine.pushUndo(); canvas.applySelectedStyle(canvas.autoFill, canvas.autoOutline) }
                add("Show path") { canvas.showPathOverlay = !canvas.showPathOverlay; canvas.invalidate(); canvas.bumpArtCache() }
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
                add("Show path") { canvas.showPathOverlay = !canvas.showPathOverlay; canvas.invalidate(); canvas.bumpArtCache() }
            }
            CanvasView.Tool.INSERT_POINT, CanvasView.Tool.CURVE -> {
                add("Peak") { canvas.vectorCurvature = 0; toast("Curvature: peak") }
                add("Smooth") { canvas.vectorCurvature = 1; toast("Curvature: smooth") }
                add("Finish") { canvas.finishVectorPath(false) }
                add("Close") { canvas.finishVectorPath(true) }
                add("Cancel") { canvas.cancelVectorPath() }
            }
            CanvasView.Tool.SELECT_POINT, CanvasView.Tool.TRANSFORM_POINTS -> {
                add("Show path") { canvas.showPathOverlay = !canvas.showPathOverlay; canvas.invalidate(); canvas.bumpArtCache() }
                add("Show handles") { canvas.showHandles = !canvas.showHandles; canvas.invalidate(); canvas.bumpArtCache() }
                add("Connect") { canvas.selectConnectedPoints() }
                add("Scale up") {
                    NativeEngine.pushUndo(); NativeEngine.vectorScaleSelected(1.1f)
                    NativeEngine.recordPointKeys(canvas.frameIndex, canvas.autoKey)
                    canvas.invalidate(); canvas.bumpArtCache()
                }
                add("Scale down") {
                    NativeEngine.pushUndo(); NativeEngine.vectorScaleSelected(0.9f)
                    NativeEngine.recordPointKeys(canvas.frameIndex, canvas.autoKey)
                    canvas.invalidate(); canvas.bumpArtCache()
                }
                add("Rotate") {
                    NativeEngine.pushUndo(); NativeEngine.vectorRotateSelected(15f)
                    NativeEngine.recordPointKeys(canvas.frameIndex, canvas.autoKey)
                    canvas.invalidate(); canvas.bumpArtCache()
                }
                add("Width (px)") {
                    NativeEngine.pushUndo()
                    val pth = NativeEngine.vectorSelectedPath()
                    val anch = NativeEngine.vectorSelectedAnchor()
                    val stored = if (pth >= 0 && anch >= 0)
                        NativeEngine.vectorPointWidth(pth, anch) else 0f
                    val curPx = if (stored > 0f)
                        (stored * NativeEngine.projectWidth()).toInt()
                        .coerceIn(1, 200) else canvas.strokeWidth.toInt()
                    seekDialog("Point width (px)", 1, 200, curPx) {
                        canvas.applySelectedPointWidth(
                            it.toFloat() / NativeEngine.projectWidth().coerceAtLeast(1))
                    }
                }
                add("Color") { NativeEngine.pushUndo(); colorDialog { canvas.applySelectedPointColor(it) } }
                add("Hide") { NativeEngine.pushUndo(); canvas.hideSelectedPoints() }
                add("Show all") { NativeEngine.pushUndo(); canvas.showAllPoints() }
                add("Delete") { NativeEngine.pushUndo(); canvas.deleteSelectedPoints() }
                add("Split") { NativeEngine.pushUndo(); canvas.splitSelectedSegment() }
                add("Round (px)") {
                    NativeEngine.pushUndo()
                    seekDialog("Round radius (px)", 1, 100, 8) {
                        canvas.roundSelectedCorners(
                            it.toFloat() / NativeEngine.projectWidth().coerceAtLeast(1))
                    }
                }
                add("Merge") { NativeEngine.pushUndo(); canvas.mergeSelectedPaths() }
                add("Clear selection") { NativeEngine.vectorClearSelection(); canvas.invalidate(); canvas.bumpArtCache() }
            }
            CanvasView.Tool.CURVATURE -> {
                add("Show handles") { canvas.showHandles = !canvas.showHandles; canvas.invalidate(); canvas.bumpArtCache() }
                add("Peak") { NativeEngine.pushUndo(); applyCurvature(0) }
                add("Smooth") { NativeEngine.pushUndo(); applyCurvature(1) }
                add("Correct") { NativeEngine.pushUndo(); applyCurvature(1) }
                add("Clear selection") { NativeEngine.vectorClearSelection(); canvas.invalidate(); canvas.bumpArtCache() }
            }
            CanvasView.Tool.ERASE_EDGE -> {
                add("Radius") { seekDialog("Erase radius", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
            }
            CanvasView.Tool.BONE_ADD, CanvasView.Tool.BONE_ROTATE,
            CanvasView.Tool.BONE_SCALE, CanvasView.Tool.BONE_MOVE -> {
                val layer = NativeEngine.activeLayer()
                val bone = NativeEngine.selectedBone()
                add("Select bone\u2026") { pickBone(layer) }
                if (bone >= 0) {
                    add("Influence\u2026") { boneStrengthDialog() }
                    add("Smart bone action\u2026") { boneSmartActionDialog() }
                    val target = NativeEngine.boneInfo(layer, bone).split("|")
                        .getOrNull(4)?.toIntOrNull() ?: -1
                    if (target >= 0) add("Solve IK\u2026") { ikChainDialog(layer, bone) }
                    add("Bake bone dynamics\u2026") { boneDynamicsDialog() }
                    add("Delete bone") { deleteSelectedBone() }
                    add("Clear bone keys at frame") { clearSelectedBoneKeys() }
                }
            }
            CanvasView.Tool.STROKE_EXPOSURE -> {
                // This is the Options dialog, not the chip row.
                add("Edit ${if (canvas.exposureEditStart) "start" else "end"}") {
                    canvas.exposureEditStart = !canvas.exposureEditStart
                }
                add("Reset exposure") {
                    val path = NativeEngine.vectorSelectedPath()
                    if (path < 0) toast("Select a curve first")
                    else {
                        NativeEngine.pushUndo()
                        NativeEngine.setVectorExposure(path, 0f, 1f)
                        canvas.invalidate(); canvas.bumpArtCache()
                    }
                }
            }
            CanvasView.Tool.CAMERA_TRACK, CanvasView.Tool.CAMERA_ZOOM,
            CanvasView.Tool.CAMERA_ROTATE, CanvasView.Tool.CAMERA_PAN_TILT -> {
                add("Key camera at frame") {
                    NativeEngine.pushUndo()
                    for (ch in 0 until 6)
                        NativeEngine.setCameraKey(ch, canvas.frameIndex,
                            NativeEngine.cameraValue(ch, canvas.frameIndex))
                    canvas.invalidate(); canvas.bumpArtCache(); renderTimeline()
                }
                add("Clear camera keys at frame") {
                    NativeEngine.pushUndo()
                    NativeEngine.removeCameraKeysAt(canvas.frameIndex)
                    canvas.invalidate(); canvas.bumpArtCache(); renderTimeline()
                }
                add("Reset camera") { resetCamera() }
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
        if (playing) {
            handler.post(tick)
            startAudio()
        } else {
            handler.removeCallbacks(tick)
            pauseAudio()
        }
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
        if (path < 0) { toast("Select a shape or point first"); return }
        val anchor = NativeEngine.vectorSelectedAnchor()
        if (anchor >= 0) {
            NativeEngine.vectorSetCurvature(path, anchor, value)
        } else {
            // A whole shape is selected: apply to every point.
            val count = NativeEngine.vectorAnchorData(path).size / 8
            for (i in 0 until count) NativeEngine.vectorSetCurvature(path, i, value)
        }
        canvas.invalidate(); canvas.bumpArtCache()
        toast(if (value == 0) "Peaked" else "Smooth")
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

    /** Rebuild the compact Fill/Stroke bar under the Draw tools. */
    private fun refreshStyleBar() {
        if (!::toolsPanel.isInitialized) return
        toolsPanel.setStyleBar(buildStyleBar())
    }

    /**
     * Compact Fill/Stroke bar: both channels with swatch + pencil, Width,
     * Effect, a Swatches entry and a split fill/stroke preview. The palette
     * grid and advanced options stay in the full Style window.
     */
    private fun buildStyleBar(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@EditorActivity, 2), 0, Ui.dp(this@EditorActivity, 2),
                Ui.dp(this@EditorActivity, 2))
            setBackgroundColor(Color.parseColor("#FF262626"))
        }

        fun label(value: String, widthDp: Int): TextView {
            val v = TextView(this)
            v.text = value
            v.setTextColor(Color.WHITE)
            v.textSize = 10f
            v.gravity = Gravity.CENTER_VERTICAL
            v.layoutParams = LinearLayout.LayoutParams(
                Ui.dp(this, widthDp), Ui.dp(this, 24))
            return v
        }

        fun channel(isFill: Boolean): View {
            val target = if (isFill) 0 else 1
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(CheckBox(this).apply {
                text = if (isFill) "Fill" else "Stroke"
                isChecked = if (isFill) canvas.autoFill else canvas.autoOutline
                setTextColor(Color.WHITE)
                textSize = 10f
                setPadding(0, 0, 0, 0)
                setOnCheckedChangeListener { _, v ->
                    if (isFill) canvas.setFillEnabled(v) else canvas.setStrokeEnabled(v)
                    refreshStyleBar()
                }
            }, LinearLayout.LayoutParams(
                Ui.dp(this@EditorActivity, if (isFill) 52 else 68),
                Ui.dp(this@EditorActivity, 24)))
            row.addView(View(this).apply {
                background = swatchDrawable(
                    if (isFill) canvas.fillColor else canvas.strokeColor,
                    styleTarget == target)
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 30), Ui.dp(this@EditorActivity, 20))
                setOnClickListener {
                    styleTarget = target
                    showStylePanel()
                }
            })
            row.addView(IconButton(this).apply {
                icon = IconButton.Icon.PENCIL
                compact = true
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 22), Ui.dp(this@EditorActivity, 22))
                onClick = {
                    colorDialog(if (isFill) "Fill color" else "Stroke color") { c ->
                        if (isFill) canvas.setFillColorValue(c) else canvas.setStrokeColorValue(c)
                        styleTarget = target
                        refreshStyleBar()
                    }
                }
            })
            return row
        }
        bar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(channel(true))
            addView(channel(false))
            addView(View(this@EditorActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            })
        })

        bar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label("Width px", 48))
            val field = EditText(this@EditorActivity).apply {
                setText("%.2f".format(canvas.strokeWidth))
                setTextColor(Color.WHITE)
                textSize = 10f
                gravity = Gravity.CENTER
                setSingleLine(true)
                setPadding(Ui.dp(this@EditorActivity, 2), 0, Ui.dp(this@EditorActivity, 2), 0)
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
                        val value = s?.toString()?.toFloatOrNull() ?: return
                        if (value > 0f) canvas.setStrokeWidthValue(value, false)
                    }
                })
                setOnEditorActionListener { _, _, _ ->
                    canvas.setStrokeWidthValue(canvas.strokeWidth, true)
                    true
                }
                setOnFocusChangeListener { _, hasFocus ->
                    if (!hasFocus) canvas.setStrokeWidthValue(canvas.strokeWidth, true)
                }
            }
            addView(field, LinearLayout.LayoutParams(
                Ui.dp(this@EditorActivity, 48), Ui.dp(this@EditorActivity, 24)))
            addView(label("Effect", 38))
            val effectNames = arrayOf("None", "Pencil", "Brush", "Marker")
            val effectSizes = floatArrayOf(12f, 8f, 18f, 30f)
            val effectLabel = TextView(this@EditorActivity).apply {
                text = "None ▾"
                setTextColor(Color.WHITE)
                textSize = 10f
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener {
                    AlertDialog.Builder(this@EditorActivity).setTitle("Effect")
                        .setItems(effectNames) { _, i ->
                            canvas.brushSize = effectSizes[i]
                            text = "${effectNames[i]} ▾"
                        }.show()
                }
            }
            addView(effectLabel, LinearLayout.LayoutParams(0, Ui.dp(this@EditorActivity, 24), 1f))
            addView(Ui.chip(this@EditorActivity, "−") {
                canvas.brushSize = 12f
                effectLabel.text = "None ▾"
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 26), Ui.dp(this@EditorActivity, 24))
            })
        })

        bar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label("Swatches", 56))
            addView(TextView(this@EditorActivity).apply {
                text = if (advancedSwatches) "All colors ▾" else "Basic Colors… ▾"
                setTextColor(Color.WHITE)
                textSize = 10f
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { showStylePanel() }
            }, LinearLayout.LayoutParams(0, Ui.dp(this@EditorActivity, 24), 1f))
            addView(LinearLayout(this@EditorActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 48), Ui.dp(this@EditorActivity, 20))
                addView(View(this@EditorActivity).apply {
                    setBackgroundColor(canvas.fillColor)
                    layoutParams = LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                })
                addView(View(this@EditorActivity).apply {
                    setBackgroundColor(canvas.strokeColor)
                    layoutParams = LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                })
                setOnClickListener { showStylePanel() }
            })
        })
        return bar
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
        val dialog = AlertDialog.Builder(this)
            .setTitle("Style")
            .setView(scroll)
            .setNegativeButton("Close", null)
            .create()
        dialog.setOnDismissListener { refreshStyleBar() }
        styleDialog = dialog
        dialog.show()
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
                if (active) Color.parseColor("#FFFF6D00") else Color.parseColor("#FF777777"))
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
        canvas.invalidate(); canvas.bumpArtCache()
    }

    private fun resetStyle() {
        canvas.setFillColorValue(Color.WHITE)
        canvas.setStrokeColorValue(Color.BLACK)
        canvas.setStrokeWidthValue(2.67f)
        canvas.setFillEnabled(false)
        canvas.setStrokeEnabled(true)
        canvas.invalidate(); canvas.bumpArtCache()
    }

    private fun startEyedropper(target: Int) {
        styleTarget = target
        canvas.pickColorMode = true
        canvas.onColorPicked = { c ->
            if (target == 0) canvas.setFillColorValue(c) else canvas.setStrokeColorValue(c)
            canvas.invalidate(); canvas.bumpArtCache()
            toast(if (target == 0) "Fill color picked" else "Stroke color picked")
            // Bring the Style panel back after the sample so Fill/Stroke can
            // be adjusted without reopening the menu.
            showStylePanel()
        }
        styleDialog?.dismiss()
        styleDialog = null
        toast("Tap the canvas to pick the ${if (target == 0) "fill" else "stroke"} color")
    }

    /**
     * Moho-style value editor: a compact slider with a synced numeric box,
     * instead of a bare full-width slider. Applies live as before.
     */
    private fun seekDialog(title: String, min: Int, max: Int, start: Int, onchange: (Int) -> Unit) {
        var syncing = false
        val field = EditText(this).apply {
            setText("$start")
            textSize = 12f
            gravity = Gravity.CENTER
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            layoutParams = LinearLayout.LayoutParams(
                Ui.dp(this@EditorActivity, 62), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val seek = SeekBar(this).apply {
            this.max = max - min
            progress = (start - min).coerceIn(0, max - min)
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                onchange(p + min)
                if (!syncing && field.text.toString().toIntOrNull() != p + min) {
                    syncing = true
                    field.setText("${p + min}")
                    field.setSelection(field.text.length)
                    syncing = false
                }
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (syncing) return
                val v = s?.toString()?.toIntOrNull() ?: return
                if (v in min..max && seek.progress != v - min) {
                    syncing = true
                    seek.progress = v - min
                    syncing = false
                }
            }
        })
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(this@EditorActivity, 12), 0,
                Ui.dp(this@EditorActivity, 12), 0)
            addView(seek)
            addView(field)
        }
        AlertDialog.Builder(this).setTitle(title).setView(row)
            .setPositiveButton("OK", null).show()
    }

    private fun showMoreMenu() {
        val items = arrayListOf("Save project", "Addons & agents", "Export", "Style…",
            "Fit view", "Duplicate frame", "Delete frame", "Project settings",
            "Import character…", "Actions…", "Layer comps…", "Repair project…",
            "Import audio…",
            "Import image…", if (previewMode) "Exit preview" else "Preview",
            "Set background image…")
        if (NativeEngine.backgroundImage().isNotBlank()) items.add("Remove background image")
        if (NativeEngine.audioName().isNotBlank()) items.add("Remove audio")
        AlertDialog.Builder(this).setTitle("Studio")
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    "Save project" -> toast("Saved ${saveProject().name}")
                    "Addons & agents" -> {
                        saveProject()
                        startActivity(Intent(this, AddonsActivity::class.java))
                    }
                    "Export" -> showExportMenu()
                    "Style…" -> showStylePanel()
                    "Fit view" -> canvas.fitView()
                    "Duplicate frame" -> duplicateFrame()
                    "Delete frame" -> deleteFrame()
                    "Project settings" -> showProjectSettings()
                    "Import character…" -> pickCharacterFolder()
                    "Actions…" -> showActionsDialog()
                    "Layer comps…" -> showLayerCompsDialog()
                    "Repair project…" -> repairProject()
                    "Import audio…" -> pickAudio()
                    "Import image…" -> pickImage()
                    "Set background image…" -> pickBackgroundImage()
                    "Remove background image" -> removeBackgroundImage()
                    "Preview", "Exit preview" -> togglePreview()
                    "Remove audio" -> removeAudio()
                }
            }.show()
    }

    /**
     * Layer comps: named snapshots of layer visibility/opacity (front view,
     * side view, clean-up pass) applied by layer name.
     */
    private fun showLayerCompsDialog() {
        val labels = ArrayList<String>()
        labels.add("Capture current layers as comp…")
        for (i in 0 until NativeEngine.layerCompCount()) {
            val info = NativeEngine.layerCompInfo(i).split("|")
            val name = info.getOrNull(0) ?: "Comp ${i + 1}"
            val entries = info.getOrNull(1) ?: "0"
            labels.add("$name ($entries layers)")
        }
        AlertDialog.Builder(this).setTitle("Layer comps")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == 0) {
                    val input = EditText(this).apply {
                        hint = "Comp name"
                        setText("Comp ${NativeEngine.layerCompCount() + 1}")
                    }
                    AlertDialog.Builder(this).setTitle("Capture layer comp")
                        .setView(input)
                        .setPositiveButton("Capture") { _, _ ->
                            NativeEngine.pushUndo()
                            NativeEngine.captureLayerComp(
                                input.text.toString().ifBlank { "Comp" })
                            canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                            toast("Layer comp captured")
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    val index = which - 1
                    val info = NativeEngine.layerCompInfo(index).split("|")
                    val name = info.getOrNull(0) ?: "Comp ${index + 1}"
                    AlertDialog.Builder(this).setTitle(name)
                        .setItems(arrayOf("Apply comp", "Delete comp")) { _, pick ->
                            NativeEngine.pushUndo()
                            if (pick == 0) {
                                val applied = NativeEngine.applyLayerComp(index)
                                canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                                toast("Applied to $applied layer(s)")
                            } else {
                                NativeEngine.removeLayerComp(index)
                                toast("Layer comp deleted")
                            }
                        }
                        .show()
                }
            }
            .show()
    }

    /**
     * Reusable actions, the Moho building block for walk cycles, blinks and
     * lip sync: capture the keys of a frame range, then stamp them anywhere.
     */
    private fun showActionsDialog() {
        val count = NativeEngine.actionCount()
        val labels = ArrayList<String>()
        labels.add("Capture action from range…")
        for (i in 0 until count) {
            val info = NativeEngine.actionInfo(i).split("|")
            val name = info.getOrNull(0) ?: "Action ${i + 1}"
            labels.add("Apply \u201C$name\u201D at playhead")
            labels.add("Loop \u201C$name\u201D across frames\u2026")
            labels.add("Overwrite \u201C$name\u201D from playhead")
            labels.add("Rename \u201C$name\u201D\u2026")
            labels.add("Delete \u201C$name\u201D")
        }
        AlertDialog.Builder(this).setTitle("Actions")
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    which == 0 -> captureActionDialog()
                    (which - 1) % 5 == 0 -> {
                        NativeEngine.pushUndo()
                        NativeEngine.applyAction((which - 1) / 5, canvas.frameIndex)
                        canvas.invalidate(); canvas.bumpArtCache(); renderLayers(); renderTimeline()
                        toast("Action applied")
                    }
                    (which - 1) % 5 == 1 -> loopActionDialog((which - 1) / 5)
                    (which - 1) % 5 == 2 -> {
                        // In-place edit: stamp, tweak, overwrite. The
                        // action keeps its slot, so smart bones keep driving
                        // the new pose immediately.
                        val index = (which - 1) / 5
                        val length = NativeEngine.actionInfo(index).split("|")
                            .getOrNull(1)?.toIntOrNull() ?: 0
                        val start = canvas.frameIndex
                        NativeEngine.pushUndo()
                        NativeEngine.applyAction(index, start)
                        NativeEngine.replaceAction(index, start, start + length)
                        canvas.invalidate(); canvas.bumpArtCache(); renderLayers(); renderTimeline()
                        toast("Action updated in place")
                    }
                    (which - 1) % 5 == 3 -> renameActionDialog((which - 1) / 5)
                    else -> {
                        NativeEngine.pushUndo()
                        NativeEngine.deleteAction((which - 1) / 5)
                        toast("Action deleted")
                    }
                }
            }.show()
    }

    private fun renameActionDialog(index: Int) {
        val current = NativeEngine.actionInfo(index).split("|").getOrNull(0) ?: ""
        val input = EditText(this).apply {
            hint = "Action name"
            setText(current)
            setSelection(text.length)
        }
        AlertDialog.Builder(this).setTitle("Rename action")
            .setView(input)
            .setPositiveButton("Rename") { _, _ ->
                val name = input.text.toString().ifBlank { current }
                NativeEngine.pushUndo()
                NativeEngine.renameAction(index, name)
                showActionsDialog()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Repeats an action across a frame range, which is how a walk cycle or a
     * blink loop is built from one captured stride.
     */
    private fun loopActionDialog(index: Int) {
        val info = NativeEngine.actionInfo(index).split("|")
        val name = info.getOrNull(0) ?: "Action ${index + 1}"
        val length = info.getOrNull(1)?.toIntOrNull() ?: 0
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@EditorActivity, 16), 0,
                Ui.dp(this@EditorActivity, 16), 0)
        }
        val start = EditText(this).apply {
            hint = "First frame"
            setText("${canvas.frameIndex}")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val end = EditText(this).apply {
            hint = "Last frame"
            setText("${(NativeEngine.frameCount() - 1).coerceAtLeast(canvas.frameIndex)}")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val spacing = EditText(this).apply {
            hint = "Frames between repeats"
            setText("${(length + 1).coerceAtLeast(1)}")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        box.addView(start); box.addView(end); box.addView(spacing)
        AlertDialog.Builder(this).setTitle("Loop \u201C$name\u201D")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Loop") { _, _ ->
                val first = start.text.toString().toIntOrNull() ?: canvas.frameIndex
                val last = end.text.toString().toIntOrNull()
                    ?: (NativeEngine.frameCount() - 1)
                val step = (spacing.text.toString().toIntOrNull() ?: (length + 1))
                    .coerceAtLeast(1)
                if (last < first) { toast("Last frame is before the first"); return@setPositiveButton }
                NativeEngine.pushUndo()
                var frame = first
                var repeats = 0
                while (frame <= last && repeats < 1000) {
                    NativeEngine.applyAction(index, frame)
                    frame += step
                    repeats++
                }
                canvas.invalidate(); canvas.bumpArtCache(); renderLayers(); renderTimeline()
                toast("Looped $repeats times")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun captureActionDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@EditorActivity, 16), 0,
                Ui.dp(this@EditorActivity, 16), 0)
        }
        val name = EditText(this).apply {
            hint = "Action name"
            setText("Action ${NativeEngine.actionCount() + 1}")
        }
        val start = EditText(this).apply {
            hint = "Start frame"
            setText("0")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val end = EditText(this).apply {
            hint = "End frame"
            setText("${NativeEngine.frameCount() - 1}")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        box.addView(name); box.addView(start); box.addView(end)
        AlertDialog.Builder(this).setTitle("Capture action")
            .setView(box)
            .setPositiveButton("Capture") { _, _ ->
                val s = start.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 0
                val e = end.text.toString().toIntOrNull()?.coerceAtLeast(s) ?: s
                NativeEngine.pushUndo()
                NativeEngine.captureAction(name.text.toString().ifBlank { "Action" }, s, e)
                toast("Action captured")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Character import: pick a folder with SAF, read its character.json, let
     * the user choose a view, then spawn the parts as parented layers.
     */
    private fun pickCharacterFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQ_CHARACTER)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK && requestCode == REQ_AUDIO) {
            data?.data?.let { importAudio(it) }
            return
        }
        if (resultCode == RESULT_OK && requestCode == REQ_IMAGE) {
            data?.data?.let { importImage(it) }
            return
        }
        if (resultCode == RESULT_OK && requestCode == REQ_BG_IMAGE) {
            data?.data?.let { importBackgroundImage(it) }
            return
        }
        if (requestCode != REQ_CHARACTER || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (t: Throwable) {
            // Some providers hand out a transient grant only; reading still works.
        }
        Thread {
            val read = CharacterLibrary.readManifest(this, uri)
            runOnUiThread {
                if (read == null) {
                    toast("No character.json in that folder")
                } else {
                    val (root, manifest) = read
                    if (manifest.views.isEmpty()) {
                        toast("This character has no parts")
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle("Spawn ${manifest.name.ifBlank { "character" }}")
                            .setItems(manifest.views.toTypedArray()) { _, which ->
                                val view = manifest.views[which]
                                Thread {
                                    val (sources, missing) =
                                        CharacterLibrary.readParts(this, root, manifest, view)
                                    runOnUiThread {
                                        if (sources.isEmpty()) {
                                            toast("No part SVGs found for $view")
                                        } else {
                                            val placed = CharacterLibrary.spawn(sources)
                                            canvas.invalidate(); canvas.bumpArtCache()
                                            renderLayers(); renderTimeline()
                                            toast("Spawned $placed part(s)" +
                                                if (missing.isNotEmpty())
                                                    " (${missing.size} missing)" else "")
                                        }
                                    }
                                }.start()
                            }.show()
                    }
                }
            }
        }.start()
    }

    private fun saveProject(): File {
        val data = NativeEngine.serializeProject()
        return ProjectStore.save(this, data, name)
    }

    /** Exact frame jump, for long timelines where tapping cells is slow. */
    private fun seekFrameDialog() {
        val input = EditText(this).apply {
            setText("${canvas.frameIndex}")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(this).setTitle("Go to frame").setView(input)
            .setPositiveButton("Go") { _, _ ->
                val frame = input.text.toString().toIntOrNull() ?: return@setPositiveButton
                goToFrame(frame.coerceIn(0, 2000))
                renderTimeline()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun step(delta: Int) {
        val count = NativeEngine.frameCount()
        if (count <= 0) return
        canvas.frameIndex = (canvas.frameIndex + delta + count) % count
        NativeEngine.selectFrame(canvas.frameIndex)
        canvas.invalidate(); canvas.bumpArtCache(); renderTimeline(); renderTracks(); updateTime()
        seekAudio()
    }

    private fun addFrame() {
        NativeEngine.pushUndo()
        NativeEngine.addFrame()
        canvas.frameIndex = NativeEngine.currentFrame()
        canvas.invalidate(); canvas.bumpArtCache(); renderTimeline(); renderTracks(); updateTime()
    }

    private fun duplicateFrame() {
        NativeEngine.pushUndo()
        NativeEngine.duplicateFrame()
        canvas.frameIndex = NativeEngine.currentFrame()
        canvas.invalidate(); canvas.bumpArtCache(); renderTimeline(); renderTracks(); updateTime()
    }

    private fun deleteFrame() {
        if (NativeEngine.frameCount() <= 1) {
            toast("Keep at least one frame")
            return
        }
        NativeEngine.pushUndo()
        NativeEngine.deleteFrame()
        val count = NativeEngine.frameCount().coerceAtLeast(1)
        canvas.frameIndex = NativeEngine.currentFrame().coerceIn(0, count - 1)
        NativeEngine.selectFrame(canvas.frameIndex)
        canvas.invalidate(); canvas.bumpArtCache(); renderTimeline(); renderTracks(); updateTime()
    }

    /** Moho-style timeline: channel tabs, frame ruler, playhead, keyed tracks. */
    private fun renderTimeline() {
        frameRow.removeAllViews()
        playheadCells.clear()
        graphView = null
        val nameW = Ui.dp(this, 54)
        frameRow.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(View(this@EditorActivity), LinearLayout.LayoutParams(nameW, 1))
            addView(timelineTab("Channels", timelineMode == 0) {
                timelineMode = 0
                renderTimeline()
            })
            addView(timelineTab("Sequencer", timelineMode == 2) {
                timelineMode = 2
                renderTimeline()
            })
            addView(timelineTab("Graph", timelineMode == 1) {
                timelineMode = 1
                renderTimeline()
            })
            addView(timelineTab("\u25C6+", false) { keyActiveLayer() })
            addView(timelineTab("\u25C6-", false) { clearKeysAtPlayhead() })
            addView(timelineTab("+", false) { addFrame() }.apply {
                setOnLongClickListener { addFramesDialog(); true }
            })
        })
        val count = NativeEngine.frameCount().coerceAtLeast(1)
        // Always show room ahead of the content: tapping a frame past the end
        // extends the timeline, instead of one + tap per new frame.
        val displayCount = maxOf(count, 48)
        val cell = Ui.dp(this, 13)
        frameRow.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(View(this@EditorActivity), LinearLayout.LayoutParams(nameW, 1))
            // The ruler scrubs by dragging, like Moho or CapCut: the touch is
            // owned here so the horizontal scroll does not fight the playhead.
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        val fr = ((event.x - nameW) / cell).toInt()
                            .coerceIn(0, displayCount - 1)
                        if (fr != canvas.frameIndex) goToFrame(fr)
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                        true
                    }
                    else -> false
                }
            }
            for (fi in 0 until displayCount) {
                addView(TextView(this@EditorActivity).apply {
                    text = if (fi % 5 == 0) "$fi" else ""
                    textSize = 7f
                    gravity = Gravity.CENTER
                    setTextColor(if (fi == canvas.frameIndex) Color.WHITE
                        else Color.parseColor("#FF9E9E9E"))
                    setBackgroundColor(if (fi == canvas.frameIndex)
                        Color.parseColor("#FFFF6D00") else Color.TRANSPARENT)
                    layoutParams = LinearLayout.LayoutParams(cell, Ui.dp(this@EditorActivity, 14))
                    setOnClickListener { goToFrame(fi) }
                    // Long-press the ruler to drop a named marker, as Moho's
                    // timeline markers do.
                    setOnLongClickListener { markerDialog(fi); true }
                    playheadCells.add(Triple(fi, this, true))
                })
            }
        })

        // Timeline markers: one row of flags shared by the whole document.
        val markers = HashMap<Int, Pair<Int, String>>()
        for (mi in 0 until NativeEngine.markerCount()) {
            val parts = NativeEngine.markerInfo(mi).split("|")
            val fr = parts.getOrNull(0)?.toIntOrNull() ?: continue
            markers[fr] = Pair(mi, parts.getOrNull(1) ?: "Marker")
        }
        if (markers.isNotEmpty()) {
            frameRow.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@EditorActivity).apply {
                    text = "\u2691 marks"
                    textSize = 9f
                    maxLines = 1
                    setTextColor(Color.parseColor("#FFCE93D8"))
                    layoutParams = LinearLayout.LayoutParams(nameW, Ui.dp(this@EditorActivity, 18))
                })
                for (fi in 0 until displayCount) {
                    val mark = markers[fi]
                    addView(TextView(this@EditorActivity).apply {
                        text = if (mark != null) "\u2691" else ""
                        textSize = 8f
                        gravity = Gravity.CENTER
                        setTextColor(Color.parseColor("#FFCE93D8"))
                        setBackgroundColor(if (fi == canvas.frameIndex)
                            Color.parseColor("#33FF6D00") else Color.TRANSPARENT)
                        layoutParams = LinearLayout.LayoutParams(
                            cell, Ui.dp(this@EditorActivity, 18))
                        playheadCells.add(Triple(fi, this, false))
                        setOnClickListener { goToFrame(fi) }
                        if (mark != null) setOnLongClickListener {
                            markerDialog(fi)
                            true
                        }
                    })
                }
            })
        }
        if (timelineMode == 1) {
            renderGraphRows()
            return
        }
        if (timelineMode == 2) {
            renderSequencerRows()
            return
        }

        // Camera track: one row for all camera channels.
        val camModes = HashMap<Int, Int>()
        for (token in NativeEngine.cameraKeyString().split(";")) {
            if (token.isBlank()) continue
            val parts = token.split(",")
            val fr = parts.getOrNull(1)?.toIntOrNull() ?: continue
            val mode = parts.getOrNull(2)?.toIntOrNull() ?: 0
            camModes[fr] = maxOf(camModes[fr] ?: 0, mode)
        }
        frameRow.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@EditorActivity).apply {
                text = "Camera"
                textSize = 9f
                setTextColor(Color.parseColor("#FF80CBC4"))
                layoutParams = LinearLayout.LayoutParams(nameW, Ui.dp(this@EditorActivity, 18))
            })
            for (fi in 0 until displayCount) {
                val mode = camModes[fi]
                addView(TextView(this@EditorActivity).apply {
                    text = when (mode) {
                        null -> ""
                        2 -> "\u25AE"
                        1 -> "\u25C7"
                        else -> "\u25C6"
                    }
                    textSize = 8f
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#FF80CBC4"))
                    setBackgroundColor(if (fi == canvas.frameIndex)
                        Color.parseColor("#33FF6D00") else Color.TRANSPARENT)
                    layoutParams = LinearLayout.LayoutParams(cell, Ui.dp(this@EditorActivity, 18))
                    playheadCells.add(Triple(fi, this, false))
                    setOnClickListener { goToFrame(fi) }
                    if (mode != null) {
                        setOnLongClickListener { showCameraKeyMenu(fi); true }
                    }
                })
            }
        })
        // Soundtrack row: the stored amplitude envelope drawn across the
        // timeline, one bar per frame. Long-press removes the audio.
        val audioName = NativeEngine.audioName()
        if (audioName.isNotBlank()) {
            val envelope = NativeEngine.audioEnvelope()
            val audioDuration = NativeEngine.audioDurationMs()
            val bars = charArrayOf('\u2581', '\u2582', '\u2583', '\u2584',
                '\u2585', '\u2586', '\u2587', '\u2588')
            frameRow.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@EditorActivity).apply {
                    text = "\u266A audio"
                    textSize = 9f
                    maxLines = 1
                    setTextColor(Color.parseColor("#FF81C784"))
                    layoutParams = LinearLayout.LayoutParams(nameW, Ui.dp(this@EditorActivity, 18))
                })
                for (fi in 0 until displayCount) {
                    val level = if (envelope.isEmpty()) 0 else {
                        val timeMs = fi * 1000L / fps.coerceAtLeast(1)
                        val idx = if (audioDuration > 0)
                            (timeMs * envelope.length / audioDuration).toInt()
                                .coerceIn(0, envelope.length - 1)
                        else (fi * envelope.length / count).coerceIn(0, envelope.length - 1)
                        envelope[idx].digitToIntOrNull() ?: 0
                    }
                    addView(TextView(this@EditorActivity).apply {
                        text = if (envelope.isEmpty()) ""
                        else bars[(level * (bars.size - 1) / 9)
                            .coerceIn(0, bars.size - 1)].toString()
                        textSize = 8f
                        gravity = Gravity.CENTER
                        setTextColor(Color.parseColor("#FF81C784"))
                        setBackgroundColor(if (fi == canvas.frameIndex)
                            Color.parseColor("#33FF6D00") else Color.TRANSPARENT)
                        layoutParams = LinearLayout.LayoutParams(
                            cell, Ui.dp(this@EditorActivity, 18))
                        playheadCells.add(Triple(fi, this, false))
                        setOnClickListener { goToFrame(fi) }
                        setOnLongClickListener { removeAudio(); true }
                    })
                }
            })
        }
        val activeLayer = NativeEngine.activeLayer()
        for (li in 0 until NativeEngine.layerCount()) {
            // frame -> channel bitmask and strongest easing, parsed once.
            val keyFrames = HashMap<Int, Int>()
            val keyModes = HashMap<Int, Int>()
            for (token in NativeEngine.layerKeyString(li).split(";")) {
                if (token.isBlank()) continue
                val parts = token.split(",")
                val ch = parts.getOrNull(0)?.toIntOrNull() ?: continue
                val fr = parts.getOrNull(1)?.toIntOrNull() ?: continue
                val mode = parts.getOrNull(2)?.toIntOrNull() ?: 0
                keyFrames[fr] = (keyFrames[fr] ?: 0) or (1 shl ch)
                keyModes[fr] = maxOf(keyModes[fr] ?: 0, mode)
            }
            val name = NativeEngine.layerInfo(li).split("|")
                .getOrNull(0)?.takeIf { it.isNotBlank() } ?: "Layer ${li + 1}"
            frameRow.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@EditorActivity).apply {
                    text = (if (li == activeLayer) "\u25B8 " else "") + name
                    textSize = 9f
                    maxLines = 1
                    setTextColor(if (li == activeLayer) Color.parseColor("#FFFFB74D")
                        else Color.parseColor("#FFBDBDBD"))
                    layoutParams = LinearLayout.LayoutParams(nameW, Ui.dp(this@EditorActivity, 18))
                })
                for (fi in 0 until displayCount) {
                    val mask = keyFrames[fi] ?: 0
                    // Empty cells are plain Views: a TextView per cell times
                    // hundreds of layers was a major timeline rebuild cost.
                    val cellView: View = if (mask == 0) {
                        View(this@EditorActivity)
                    } else {
                        TextView(this@EditorActivity).apply {
                            text = when (keyModes[fi]) {
                                2 -> "\u25AE"
                                1 -> "\u25C7"
                                else -> "\u25C6"
                            }
                            textSize = 8f
                            gravity = Gravity.CENTER
                            setTextColor(Color.parseColor("#FFFFB74D"))
                        }
                    }
                    cellView.apply {
                        setBackgroundColor(if (fi == canvas.frameIndex)
                            Color.parseColor("#33FF6D00") else Color.TRANSPARENT)
                        layoutParams = LinearLayout.LayoutParams(
                            cell, Ui.dp(this@EditorActivity, 18))
                        playheadCells.add(Triple(fi, this, false))
                        setOnClickListener {
                            NativeEngine.selectLayer(li)
                            renderLayers(); renderTimeline()
                            goToFrame(fi)
                        }
                        setOnLongClickListener {
                            NativeEngine.selectLayer(li)
                            renderLayers()
                            goToFrame(fi)
                            showKeyMenu(li, fi)
                            true
                        }
                    }
                    addView(cellView)
                }
            })
        }

        // Moho's Channels list: the selected layer's individual channels with
        // their own keys, so one channel can be retimed or deleted on its own.
        val channelNames = arrayOf(
            "Translate X", "Translate Y", "Scale", "Rotate", "Shear",
            "Opacity", "Visibility", "Origin X", "Origin Y", "Z", "Switch", "Bone set"
        )
        val perChannel = HashMap<Int, HashMap<Int, Int>>()
        for (token in NativeEngine.layerKeyString(activeLayer).split(";")) {
            if (token.isBlank()) continue
            val parts = token.split(",")
            val ch = parts.getOrNull(0)?.toIntOrNull() ?: continue
            val fr = parts.getOrNull(1)?.toIntOrNull() ?: continue
            val mode = parts.getOrNull(2)?.toIntOrNull() ?: 0
            perChannel.getOrPut(ch) { HashMap() }[fr] = mode
        }
        for (ch in perChannel.keys.sorted()) {
            val keys = perChannel[ch] ?: continue
            frameRow.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@EditorActivity).apply {
                    text = "  " + (channelNames.getOrNull(ch) ?: "Channel $ch")
                    textSize = 8f
                    maxLines = 1
                    setTextColor(Color.parseColor("#FF9CCC65"))
                    layoutParams = LinearLayout.LayoutParams(nameW, Ui.dp(this@EditorActivity, 14))
                })
                for (fi in 0 until displayCount) {
                    val mode = keys[fi]
                    addView(TextView(this@EditorActivity).apply {
                        text = when (mode) {
                            null -> ""
                            2 -> "\u25AE"
                            1 -> "\u25C7"
                            else -> "\u25C6"
                        }
                        textSize = 7f
                        gravity = Gravity.CENTER
                        setTextColor(Color.parseColor("#FF9CCC65"))
                        layoutParams = LinearLayout.LayoutParams(
                            cell, Ui.dp(this@EditorActivity, 14))
                        playheadCells.add(Triple(fi, this, false))
                        setOnClickListener { goToFrame(fi) }
                        if (mode != null) {
                            setOnLongClickListener {
                                showChannelKeyMenu(activeLayer, ch, fi)
                                true
                            }
                        }
                    })
                }
            })
        }

        // Bone keys of the selected layer, one row per animated bone channel.
        val perBone = HashMap<Pair<Int, Int>, HashMap<Int, Int>>()
        for (token in NativeEngine.boneKeyString(activeLayer).split(";")) {
            if (token.isBlank()) continue
            val parts = token.split(",")
            val bi = parts.getOrNull(0)?.toIntOrNull() ?: continue
            val ch = parts.getOrNull(1)?.toIntOrNull() ?: continue
            val fr = parts.getOrNull(2)?.toIntOrNull() ?: continue
            val mode = parts.getOrNull(3)?.toIntOrNull() ?: 0
            perBone.getOrPut(Pair(bi, ch)) { HashMap() }[fr] = mode
        }
        val boneChannelNames = arrayOf("Angle", "X", "Y")
        for ((boneChannel, keys) in perBone.entries.sortedBy { it.key.first * 10 + it.key.second }) {
            val (bi, ch) = boneChannel
            val boneName = NativeEngine.boneInfo(activeLayer, bi).split("|").getOrNull(0)
                ?: "Bone ${bi + 1}"
            frameRow.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@EditorActivity).apply {
                    text = "  $boneName ${boneChannelNames.getOrNull(ch) ?: ch}"
                    textSize = 8f
                    maxLines = 1
                    setTextColor(Color.parseColor("#FF80CBC4"))
                    layoutParams = LinearLayout.LayoutParams(nameW, Ui.dp(this@EditorActivity, 14))
                })
                for (fi in 0 until displayCount) {
                    val mode = keys[fi]
                    addView(TextView(this@EditorActivity).apply {
                        text = when (mode) {
                            null -> ""
                            2 -> "\u25AE"
                            1 -> "\u25C7"
                            else -> "\u25C6"
                        }
                        textSize = 7f
                        gravity = Gravity.CENTER
                        setTextColor(Color.parseColor("#FF80CBC4"))
                        layoutParams = LinearLayout.LayoutParams(
                            cell, Ui.dp(this@EditorActivity, 14))
                        playheadCells.add(Triple(fi, this, false))
                        setOnClickListener { goToFrame(fi) }
                        if (mode != null) {
                            setOnLongClickListener {
                                showBoneKeyMenu(activeLayer, bi, ch, fi)
                                true
                            }
                        }
                    })
                }
            })
        }

        // Point animation keys of the selected layer, one row aggregated per
        // frame so hundreds of anchors do not explode the timeline.
        val pointModes = HashMap<Int, Int>()
        for (token in NativeEngine.pointKeyString(activeLayer).split(";")) {
            if (token.isBlank()) continue
            val parts = token.split(",")
            val fr = parts.getOrNull(2)?.toIntOrNull() ?: continue
            val mode = parts.getOrNull(3)?.toIntOrNull() ?: 0
            pointModes[fr] = maxOf(pointModes[fr] ?: 0, mode)
        }
        if (pointModes.isNotEmpty()) {
            frameRow.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@EditorActivity).apply {
                    text = "  Points"
                    textSize = 8f
                    setTextColor(Color.parseColor("#FFF48FB1"))
                    layoutParams = LinearLayout.LayoutParams(nameW, Ui.dp(this@EditorActivity, 14))
                })
                for (fi in 0 until displayCount) {
                    val mode = pointModes[fi]
                    addView(TextView(this@EditorActivity).apply {
                        text = when (mode) {
                            null -> ""
                            2 -> "\u25AE"
                            1 -> "\u25C7"
                            else -> "\u25C6"
                        }
                        textSize = 7f
                        gravity = Gravity.CENTER
                        setTextColor(Color.parseColor("#FFF48FB1"))
                        layoutParams = LinearLayout.LayoutParams(
                            cell, Ui.dp(this@EditorActivity, 14))
                        playheadCells.add(Triple(fi, this, false))
                        setOnClickListener { goToFrame(fi) }
                        if (mode != null) {
                            setOnLongClickListener { showPointKeyMenu(activeLayer, fi); true }
                        }
                    })
                }
            })
        }
    }

    /**
     * Motion graph body: one chip per keyed channel and a draggable curve for
     * the chosen one. Dragging a key writes its value back at that frame.
     */
    private data class GraphSource(val kind: Int, val a: Int, val b: Int)

    private var graphSource = GraphSource(0, 0, 0)

    /** Every animated channel of the layer: layer, bone and point tracks. */
    private fun graphChips(layer: Int): List<Pair<GraphSource, String>> {
        val chips = ArrayList<Pair<GraphSource, String>>()
        val layerNames = arrayOf("TX", "TY", "Scale", "Rotate", "Shear", "Opacity",
            "Visible", "Origin X", "Origin Y", "Z", "Switch", "Bone set")
        val layerChans = LinkedHashSet<Int>()
        for (token in NativeEngine.layerKeyString(layer).split(";"))
            token.split(",").getOrNull(0)?.toIntOrNull()?.let { layerChans.add(it) }
        for (ch in layerChans)
            chips.add(GraphSource(0, ch, 0) to (layerNames.getOrNull(ch) ?: "Ch$ch"))

        val boneChans = LinkedHashSet<Pair<Int, Int>>()
        for (token in NativeEngine.boneKeyString(layer).split(";")) {
            val parts = token.split(",")
            val bi = parts.getOrNull(0)?.toIntOrNull() ?: continue
            val ch = parts.getOrNull(1)?.toIntOrNull() ?: continue
            boneChans.add(Pair(bi, ch))
        }
        val boneNames = arrayOf("Angle", "X", "Y", "Scale")
        for ((bi, ch) in boneChans) {
            val name = NativeEngine.boneInfo(layer, bi).split("|").getOrNull(0)
                ?: "Bone ${bi + 1}"
            chips.add(GraphSource(1, bi, ch) to "$name ${boneNames.getOrNull(ch) ?: ch}")
        }

        val pointChans = LinkedHashSet<Pair<Int, Int>>()
        for (token in NativeEngine.pointKeyString(layer).split(";")) {
            val parts = token.split(",")
            val uid = parts.getOrNull(0)?.toIntOrNull() ?: continue
            val ch = parts.getOrNull(1)?.toIntOrNull() ?: continue
            pointChans.add(Pair(uid, ch))
        }
        for ((uid, ch) in pointChans)
            chips.add(GraphSource(2, uid, ch) to
                "Pt $uid ${arrayOf("X", "Y", "Width").getOrNull(ch) ?: ch}")
        return chips.take(40)
    }

    /**
     * Motion graph body: one chip per animated channel (layer, bone or point)
     * and a draggable curve for the chosen one.
     */
    private fun renderGraphRows() {
        val layer = NativeEngine.activeLayer()
        val chips = graphChips(layer)
        if (chips.isEmpty()) {
            frameRow.addView(TextView(this).apply {
                text = "  No keys on this layer"
                setTextColor(Color.parseColor("#FF9E9E9E"))
                textSize = 10f
            })
            return
        }
        if (chips.none { it.first == graphSource }) graphSource = chips.first().first
        frameRow.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            for ((source, label) in chips) {
                addView(TextView(this@EditorActivity).apply {
                    text = label
                    textSize = 9f
                    gravity = Gravity.CENTER
                    setPadding(Ui.dp(this@EditorActivity, 8), 0,
                        Ui.dp(this@EditorActivity, 8), 0)
                    setTextColor(if (source == graphSource) Color.BLACK else Color.WHITE)
                    setBackgroundColor(if (source == graphSource)
                        Color.parseColor("#FFFF6D00") else Color.TRANSPARENT)
                    setOnClickListener {
                        graphSource = source
                        renderTimeline()
                    }
                })
            }
        })

        val keys = ArrayList<Triple<Int, Float, Int>>()
        when (graphSource.kind) {
            0 -> for (token in NativeEngine.layerKeyString(layer).split(";")) {
                val parts = token.split(",")
                val ch = parts.getOrNull(0)?.toIntOrNull() ?: continue
                if (ch != graphSource.a) continue
                val fr = parts.getOrNull(1)?.toIntOrNull() ?: continue
                keys.add(Triple(fr, NativeEngine.layerChannelValue(layer, ch, fr),
                    parts.getOrNull(2)?.toIntOrNull() ?: 0))
            }
            1 -> for (token in NativeEngine.boneKeyString(layer).split(";")) {
                val parts = token.split(",")
                val bi = parts.getOrNull(0)?.toIntOrNull() ?: continue
                val ch = parts.getOrNull(1)?.toIntOrNull() ?: continue
                if (bi != graphSource.a || ch != graphSource.b) continue
                val fr = parts.getOrNull(2)?.toIntOrNull() ?: continue
                keys.add(Triple(fr, NativeEngine.boneChannelValue(layer, bi, ch, fr),
                    parts.getOrNull(3)?.toIntOrNull() ?: 0))
            }
            else -> for (token in NativeEngine.pointKeyString(layer).split(";")) {
                val parts = token.split(",")
                val uid = parts.getOrNull(0)?.toIntOrNull() ?: continue
                val ch = parts.getOrNull(1)?.toIntOrNull() ?: continue
                if (uid != graphSource.a || ch != graphSource.b) continue
                val fr = parts.getOrNull(2)?.toIntOrNull() ?: continue
                keys.add(Triple(fr, NativeEngine.pointChannelValue(layer, uid, ch, fr),
                    parts.getOrNull(3)?.toIntOrNull() ?: 0))
            }
        }

        val count = NativeEngine.frameCount().coerceAtLeast(1)
        val cell = Ui.dp(this, 13)
        val nameW = Ui.dp(this, 54)
        val source = graphSource
        val view = GraphView(this).apply {
            frameCount = count
            playhead = canvas.frameIndex
            this.keys = keys
            layoutParams = LinearLayout.LayoutParams(
                nameW + count * cell, Ui.dp(this@EditorActivity, 150))
            onDragStart = { NativeEngine.pushUndo() }
            onKeyMoved = { frame, value ->
                when (source.kind) {
                    0 -> NativeEngine.setLayerChannelKey(layer, source.a, frame, value)
                    1 -> NativeEngine.setBoneChannelKey(layer, source.a, source.b, frame, value)
                    else -> NativeEngine.setPointChannelKey(layer, source.a, source.b, frame, value)
                }
                canvas.invalidate(); canvas.bumpArtCache()
            }
            onDragEnd = {
                // Rebuilding the row from inside its own touch handler is not
                // safe, so refresh on the next loop.
                frameRow.post { renderTimeline() }
            }
        }
        graphView = view
        frameRow.addView(view)
    }

    /**
     * Sequencer: one strip per layer spanning its first to last key (layer,
     * bone or point). Tapping a strip retimes the whole part by a frame offset.
     */
    private fun renderSequencerRows() {
        val count = NativeEngine.frameCount().coerceAtLeast(1)
        val cell = Ui.dp(this, 13)
        val nameW = Ui.dp(this, 54)
        for (li in 0 until NativeEngine.layerCount()) {
            var first = Int.MAX_VALUE
            var last = -1
            fun mark(fr: Int) {
                if (fr < 0) return
                first = minOf(first, fr); last = maxOf(last, fr)
            }
            for (token in NativeEngine.layerKeyString(li).split(";"))
                mark(token.split(",").getOrNull(1)?.toIntOrNull() ?: -1)
            for (token in NativeEngine.boneKeyString(li).split(";"))
                mark(token.split(",").getOrNull(2)?.toIntOrNull() ?: -1)
            for (token in NativeEngine.pointKeyString(li).split(";"))
                mark(token.split(",").getOrNull(2)?.toIntOrNull() ?: -1)
            val name = NativeEngine.layerInfo(li).split("|").getOrNull(0)
                ?.takeIf { it.isNotBlank() } ?: "Layer ${li + 1}"
            val hasKeys = last >= 0
            frameRow.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@EditorActivity).apply {
                    text = name
                    textSize = 8f
                    maxLines = 1
                    setTextColor(if (li == NativeEngine.activeLayer())
                        Color.parseColor("#FFFFB74D") else Color.parseColor("#FFBDBDBD"))
                    layoutParams = LinearLayout.LayoutParams(nameW, Ui.dp(this@EditorActivity, 16))
                })
                for (fi in 0 until count) {
                    val inside = hasKeys && fi in first..last
                    addView(TextView(this@EditorActivity).apply {
                        text = if (inside) "\u2588" else ""
                        textSize = 7f
                        gravity = Gravity.CENTER
                        setTextColor(Color.parseColor("#FF80CBC4"))
                        layoutParams = LinearLayout.LayoutParams(
                            cell, Ui.dp(this@EditorActivity, 16))
                        playheadCells.add(Triple(fi, this, false))
                        setOnClickListener { goToFrame(fi) }
                        if (inside) {
                            setOnLongClickListener {
                                shiftLayerKeysDialog(li, first, last)
                                true
                            }
                        }
                    })
                }
            })
        }
    }

    private fun shiftLayerKeysDialog(layer: Int, first: Int, last: Int) {
        val name = NativeEngine.layerInfo(layer).split("|").getOrNull(0) ?: "Layer"
        val input = EditText(this).apply {
            hint = "Frames (+/-)"
            setText("0")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
        }
        AlertDialog.Builder(this)
            .setTitle("Shift $name keys (${first}\u2013${last})")
            .setView(input)
            .setPositiveButton("Shift") { _, _ ->
                val delta = input.text.toString().toIntOrNull() ?: return@setPositiveButton
                if (delta == 0) return@setPositiveButton
                NativeEngine.pushUndo()
                NativeEngine.shiftLayerKeys(layer, delta)
                canvas.invalidate(); canvas.bumpArtCache(); renderTimeline(); renderTracks()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Delete or ease every point key at one frame. */
    private fun showPointKeyMenu(layer: Int, frame: Int) {
        val items = arrayOf(
            "Delete point keys",
            "Interpolation: Smooth", "Interpolation: Linear", "Interpolation: Hold"
        )
        AlertDialog.Builder(this).setTitle("Points \u00B7 frame $frame").setItems(items) { _, which ->
            NativeEngine.pushUndo()
            if (which == 0) {
                NativeEngine.removePointKeysAt(layer, frame)
            } else {
                for (token in NativeEngine.pointKeyString(layer).split(";")) {
                    val parts = token.split(",")
                    val uid = parts.getOrNull(0)?.toIntOrNull() ?: continue
                    val ch = parts.getOrNull(1)?.toIntOrNull() ?: continue
                    val fr = parts.getOrNull(2)?.toIntOrNull() ?: continue
                    if (fr == frame) NativeEngine.setPointKeyInterp(layer, uid, ch, frame, which - 1)
                }
            }
            canvas.invalidate(); canvas.bumpArtCache(); renderTimeline()
        }.show()
    }

    /** Delete, retime or ease one bone key. */
    private fun showBoneKeyMenu(layer: Int, bone: Int, channel: Int, frame: Int) {
        val names = arrayOf("Angle", "X", "Y")
        val boneName = NativeEngine.boneInfo(layer, bone).split("|").getOrNull(0) ?: "Bone"
        val items = arrayOf(
            "Delete key", "Move key to\u2026",
            "Interpolation: Smooth", "Interpolation: Linear", "Interpolation: Hold"
        )
        AlertDialog.Builder(this)
            .setTitle("$boneName \u00B7 ${names.getOrNull(channel) ?: channel} \u00B7 frame $frame")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        NativeEngine.pushUndo()
                        NativeEngine.removeBoneChannelKey(layer, bone, channel, frame)
                    }
                    1 -> moveBoneKeyDialog(layer, bone, channel, frame)
                    else -> {
                        NativeEngine.pushUndo()
                        NativeEngine.setBoneKeyInterp(layer, bone, channel, frame, which - 2)
                    }
                }
                canvas.invalidate(); canvas.bumpArtCache(); renderTimeline()
            }.show()
    }

    /** Delete, retime or ease the camera keys of one frame. */
    private fun showCameraKeyMenu(frame: Int) {
        val items = arrayOf(
            "Delete camera keys", "Move keys to\u2026",
            "Interpolation: Smooth", "Interpolation: Linear", "Interpolation: Hold"
        )
        AlertDialog.Builder(this).setTitle("Camera \u00B7 frame $frame").setItems(items) { _, which ->
            when (which) {
                0 -> {
                    NativeEngine.pushUndo()
                    NativeEngine.removeCameraKeysAt(frame)
                }
                1 -> moveCameraKeysDialog(frame)
                else -> {
                    NativeEngine.pushUndo()
                    for (ch in 0 until 6)
                        NativeEngine.setCameraKeyInterp(ch, frame, which - 2)
                }
            }
            canvas.invalidate(); canvas.bumpArtCache(); renderTimeline()
        }.show()
    }

    private fun moveCameraKeysDialog(from: Int) {
        val input = EditText(this).apply {
            setText("$from")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(this)
            .setTitle("Move camera keys from frame $from")
            .setView(input)
            .setPositiveButton("Move") { _, _ ->
                val to = input.text.toString().toIntOrNull()?.coerceAtLeast(0)
                    ?: return@setPositiveButton
                if (to == from) return@setPositiveButton
                val keys = ArrayList<Triple<Int, Float, Int>>()
                for (token in NativeEngine.cameraKeyString().split(";")) {
                    val parts = token.split(",")
                    val ch = parts.getOrNull(0)?.toIntOrNull() ?: continue
                    val fr = parts.getOrNull(1)?.toIntOrNull() ?: continue
                    if (fr != from) continue
                    keys.add(Triple(ch, NativeEngine.cameraValue(ch, from),
                        parts.getOrNull(2)?.toIntOrNull() ?: 0))
                }
                NativeEngine.pushUndo()
                for ((ch, value, interp) in keys) {
                    NativeEngine.removeCameraChannelKey(ch, from)
                    NativeEngine.setCameraKey(ch, to, value)
                    NativeEngine.setCameraKeyInterp(ch, to, interp)
                }
                canvas.invalidate(); canvas.bumpArtCache(); renderTimeline()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun moveBoneKeyDialog(layer: Int, bone: Int, channel: Int, frame: Int) {
        val value = NativeEngine.boneChannelValue(layer, bone, channel, frame)
        val input = EditText(this).apply {
            setText("$frame")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(this)
            .setTitle("Move bone key from frame $frame")
            .setView(input)
            .setPositiveButton("Move") { _, _ ->
                val to = input.text.toString().toIntOrNull()?.coerceAtLeast(0)
                    ?: return@setPositiveButton
                if (to == frame) return@setPositiveButton
                NativeEngine.pushUndo()
                NativeEngine.removeBoneChannelKey(layer, bone, channel, frame)
                NativeEngine.setBoneChannelKey(layer, bone, channel, to, value)
                canvas.invalidate(); canvas.bumpArtCache(); renderTimeline()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Key menu for one channel at one frame. */
    private fun showChannelKeyMenu(layer: Int, channel: Int, frame: Int) {
        val names = arrayOf(
            "Translate X", "Translate Y", "Scale", "Rotate", "Shear",
            "Opacity", "Visibility", "Origin X", "Origin Y", "Z", "Switch", "Bone set"
        )
        val label = names.getOrNull(channel) ?: "Channel $channel"
        val items = arrayOf(
            "Delete key", "Move key to…",
            "Interpolation: Smooth", "Interpolation: Linear", "Interpolation: Hold"
        )
        AlertDialog.Builder(this).setTitle("$label \u00B7 frame $frame")
            .setItems(items) { _, which ->
                if (which != 1) NativeEngine.pushUndo()
                when (which) {
                    0 -> NativeEngine.removeLayerChannelKey(layer, channel, frame)
                    1 -> moveKeysDialog(layer, frame, channel)
                    else -> NativeEngine.setLayerKeyInterp(layer, channel, frame, which - 2)
                }
                renderTimeline(); renderTracks(); canvas.invalidate(); canvas.bumpArtCache()
            }.show()
    }

    /**
     * Retimes keys: moves every key at [from] (or just [channel]) to another
     * frame, keeping each value and its easing. An existing key at the target
     * is replaced, the way dropping a key onto another one behaves.
     */
    private fun moveKeysDialog(layer: Int, from: Int, channel: Int?) {
        val input = EditText(this).apply {
            setText("$from")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(this)
            .setTitle(if (channel == null) "Move keys from frame $from"
                else "Move key from frame $from")
            .setView(input)
            .setPositiveButton("Move") { _, _ ->
                val to = input.text.toString().toIntOrNull()?.coerceAtLeast(0)
                    ?: return@setPositiveButton
                if (to == from) return@setPositiveButton
                NativeEngine.pushUndo()
                // Snapshot first: the string is the only key list we get.
                val moves = ArrayList<Triple<Int, Float, Int>>()
                for (token in NativeEngine.layerKeyString(layer).split(";")) {
                    val parts = token.split(",")
                    val ch = parts.getOrNull(0)?.toIntOrNull() ?: continue
                    val fr = parts.getOrNull(1)?.toIntOrNull() ?: continue
                    if (fr != from) continue
                    if (channel != null && ch != channel) continue
                    val interp = parts.getOrNull(2)?.toIntOrNull() ?: 0
                    moves.add(Triple(ch, NativeEngine.layerChannelValue(layer, ch, from), interp))
                }
                for ((ch, value, interp) in moves) {
                    NativeEngine.removeLayerChannelKey(layer, ch, from)
                    NativeEngine.setLayerChannelKey(layer, ch, to, value)
                    NativeEngine.setLayerKeyInterp(layer, ch, to, interp)
                }
                renderTimeline(); renderTracks(); canvas.invalidate(); canvas.bumpArtCache()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun addFramesDialog() {
        val input = android.widget.EditText(this).apply {
            setText("12")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        AlertDialog.Builder(this).setTitle("Add frames")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                val n = input.text.toString().toIntOrNull()?.coerceIn(1, 240) ?: 12
                NativeEngine.pushUndo()
                repeat(n) { NativeEngine.addFrame() }
                canvas.frameIndex = NativeEngine.currentFrame()
                canvas.invalidate(); canvas.bumpArtCache(); renderTimeline(); renderTracks(); updateTime()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Adds transform keys for the active layer at the playhead. */
    private fun keyActiveLayer() {
        NativeEngine.pushUndo()
        val layer = NativeEngine.activeLayer()
        val frame = canvas.frameIndex
        val channels = mutableListOf(NativeEngine.CH_TX, NativeEngine.CH_TY,
            NativeEngine.CH_SCALE, NativeEngine.CH_ROT, NativeEngine.CH_SHEAR, NativeEngine.CH_Z,
            NativeEngine.CH_ORIGIN_X, NativeEngine.CH_ORIGIN_Y)
        if ((NativeEngine.layerInfo(layer).split("|").getOrNull(10) ?: "0") == "1")
            channels.add(NativeEngine.CH_SWITCH)
        for (ch in channels) {
            NativeEngine.setLayerChannelKey(layer, ch, frame,
                NativeEngine.layerChannelValue(layer, ch, frame))
        }
        renderTimeline(); renderTracks()
        toast("Key set at frame $frame")
    }

    private fun clearKeysAtPlayhead() {
        NativeEngine.pushUndo()
        NativeEngine.removeLayerKeysAt(NativeEngine.activeLayer(), canvas.frameIndex)
        renderTimeline(); renderTracks(); canvas.invalidate(); canvas.bumpArtCache()
        toast("Keys removed at frame ${canvas.frameIndex}")
    }

    /**
     * Opacity and visibility follow the same rule as the canvas transform
     * tools: key at the playhead when auto-key is on or the channel is already
     * animated, otherwise change the layer's rest value.
     */
    private fun setLayerOpacity(layer: Int, value: Float) {
        NativeEngine.pushUndo()
        NativeEngine.setLayerOpacity(layer, value)
        if (canvas.autoKey || NativeEngine.layerChannelHasKeys(layer, NativeEngine.CH_OPACITY))
            NativeEngine.setLayerChannelKey(layer, NativeEngine.CH_OPACITY,
                canvas.frameIndex, value)
    }

    private fun setLayerVisible(layer: Int, visible: Boolean) {
        NativeEngine.pushUndo()
        NativeEngine.setLayerVisible(layer, visible)
        if (canvas.autoKey || NativeEngine.layerChannelHasKeys(layer, NativeEngine.CH_VISIBLE))
            NativeEngine.setLayerChannelKey(layer, NativeEngine.CH_VISIBLE,
                canvas.frameIndex, if (visible) 1f else 0f)
    }

    private fun showKeyMenu(layer: Int, frame: Int) {
        val items = arrayOf(
            "Set key", "Delete key", "Clear all keys on layer", "Move all keys to…",
            "Interpolation: Smooth", "Interpolation: Linear", "Interpolation: Hold"
        )
        AlertDialog.Builder(this).setTitle("Frame $frame").setItems(items) { _, which ->
            if (which != 3) NativeEngine.pushUndo()
            when (which) {
                0 -> {
                    val channels = mutableListOf(NativeEngine.CH_TX, NativeEngine.CH_TY,
                        NativeEngine.CH_SCALE, NativeEngine.CH_ROT, NativeEngine.CH_SHEAR,
                        NativeEngine.CH_Z, NativeEngine.CH_ORIGIN_X, NativeEngine.CH_ORIGIN_Y)
                    if ((NativeEngine.layerInfo(layer).split("|").getOrNull(10) ?: "0") == "1")
                        channels.add(NativeEngine.CH_SWITCH)
                    for (ch in channels) {
                        NativeEngine.setLayerChannelKey(layer, ch, frame,
                            NativeEngine.layerChannelValue(layer, ch, frame))
                    }
                }
                1 -> NativeEngine.removeLayerKeysAt(layer, frame)
                2 -> NativeEngine.clearLayerKeys(layer)
                3 -> moveKeysDialog(layer, frame, null)
                // Interpolation applies to every channel keyed at this frame,
                // like selecting a timeline key and changing its easing.
                4, 5, 6 -> {
                    val mode = which - 4
                    for (token in NativeEngine.layerKeyString(layer).split(";")) {
                        val parts = token.split(",")
                        if (parts.size < 2) continue
                        val ch = parts[0].toIntOrNull() ?: continue
                        val fr = parts[1].toIntOrNull() ?: continue
                        if (fr == frame) NativeEngine.setLayerKeyInterp(layer, ch, frame, mode)
                    }
                }
            }
            renderTimeline(); renderTracks(); canvas.invalidate(); canvas.bumpArtCache()
        }.show()
    }

    private fun timelineTab(name: String, active: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = name
            textSize = 9f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(if (active) Color.parseColor("#FFFF6D00") else Color.TRANSPARENT)
            setPadding(Ui.dp(this@EditorActivity, 6), 0, Ui.dp(this@EditorActivity, 6), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this@EditorActivity, 20))
            setOnClickListener { onClick() }
        }

    /**
     * Adds a marker on [frame], or edits the one already there: rename, delete
     * or seek to it.
     */
    private fun markerDialog(frame: Int) {
        var index = -1
        var current = ""
        for (mi in 0 until NativeEngine.markerCount()) {
            val parts = NativeEngine.markerInfo(mi).split("|")
            if (parts.getOrNull(0)?.toIntOrNull() == frame) {
                index = mi
                current = parts.getOrNull(1) ?: ""
                break
            }
        }
        val input = EditText(this).apply {
            hint = "Marker name"
            setText(current)
            setSelection(text.length)
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Marker at frame $frame")
            .setView(ScrollView(this).apply { addView(input) })
            .setPositiveButton(if (index < 0) "Add" else "Rename") { _, _ ->
                val name = input.text.toString().ifBlank { "Marker" }
                NativeEngine.pushUndo()
                if (index < 0) NativeEngine.addMarker(frame, name)
                else NativeEngine.setMarkerName(index, name)
                renderTimeline()
            }
            .setNegativeButton("Cancel", null)
        if (index >= 0) builder.setNeutralButton("Delete") { _, _ ->
            NativeEngine.pushUndo()
            NativeEngine.removeMarker(index)
            renderTimeline()
        }
        builder.show()
    }

    private fun goToFrame(index: Int) {
        // Scrubbing past the end grows the timeline (the last pose repeats).
        if (index >= NativeEngine.frameCount()) NativeEngine.setFrameCount(index + 1)
        canvas.frameIndex = index
        NativeEngine.selectFrame(index)
        canvas.invalidate(); canvas.bumpArtCache(); updatePlayhead(); updateTime()
        seekAudio()
    }

    /** Moves just the playhead highlight; used by playback and scrubbing. */
    private fun updatePlayhead() {
        graphView?.let {
            it.playhead = canvas.frameIndex
            it.invalidate()
        }
        for ((fi, view, isRuler) in playheadCells) {
            val current = fi == canvas.frameIndex
            view.setBackgroundColor(when {
                isRuler && current -> Color.parseColor("#FFFF6D00")
                !isRuler && current -> Color.parseColor("#33FF6D00")
                else -> Color.TRANSPARENT
            })
        }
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
                if (selected) Color.parseColor("#FFFF6D00") else Color.parseColor("#FF2C2C2C"), 8)
            layoutParams = LinearLayout.LayoutParams(size, size)
                .apply { setMargins(Ui.dp(this@EditorActivity, 4), 0, Ui.dp(this@EditorActivity, 4), 0) }
            setOnClickListener {
                canvas.frameIndex = index
                NativeEngine.selectFrame(index)
                canvas.invalidate(); canvas.bumpArtCache(); renderTimeline(); renderTracks(); updateTime()
            }
        }
    }

    private fun renderTracks() {
        renderLayers()
    }

    // Multi-selected layers for group creation (long-press a layer row).
    private var layerMultiMode = false
    private val multiSelectedLayers = mutableSetOf<Int>()

    private fun toggleLayerMulti(i: Int) {
        if (i in multiSelectedLayers) multiSelectedLayers.remove(i)
        else multiSelectedLayers.add(i)
        renderLayers()
    }

    /** Groups the multi-selected layers under a new group layer. */
    private fun groupSelectedLayers() {
        val selected = multiSelectedLayers.filter {
            it in 0 until NativeEngine.layerCount()
        }.sorted()
        if (selected.isEmpty()) return
        NativeEngine.pushUndo()
        val group = NativeEngine.addLayer()
        NativeEngine.renameLayer(group, "Group ${group + 1}")
        // Only roots of the selection move to the group; layers whose parent
        // is also selected keep their internal hierarchy.
        for (i in selected) {
            val parent = NativeEngine.layerInfo(i).split("|")
                .getOrNull(3)?.toIntOrNull() ?: -1
            if (parent !in selected)
                NativeEngine.setLayerParent(i, group)
        }
        NativeEngine.selectLayer(group)
        multiSelectedLayers.clear()
        layerMultiMode = false
        canvas.invalidate(); canvas.bumpArtCache(); renderLayers(); renderTimeline()
        toast("Grouped ${selected.size} layers")
    }

    // Hold-and-drag grouping: hold a layer row, drag it over another layer
    // and release. Dropping on a group moves the layer into it, dropping on
    // a switch layer adds it as a switch shape, dropping on a plain layer
    // creates a new group holding both -- the Photoshop/Procreate gesture.
    // Holding still (no move) keeps the old long-press multi-select.
    private val dragHandler = Handler(Looper.getMainLooper())
    private val layerRowViews = mutableListOf<Pair<Int, View>>()
    private var dragLayer = -1
    private var dragRow: View? = null
    private var dragArmed = false
    private var dragMoved = false
    private var dragTarget = -1
    private var dragDownY = 0f
    private var dragArmRunnable: Runnable? = null
    private var dragSavedBg: android.graphics.drawable.Drawable? = null
    private var dragSavedTargetRow: View? = null

    private fun isAncestorOf(maybeAncestor: Int, layer: Int): Boolean {
        var cur = NativeEngine.layerInfo(layer).split("|")
            .getOrNull(3)?.toIntOrNull() ?: -1
        var guard = 0
        while (cur >= 0 && guard++ < NativeEngine.layerCount()) {
            if (cur == maybeAncestor) return true
            cur = NativeEngine.layerInfo(cur).split("|")
                .getOrNull(3)?.toIntOrNull() ?: -1
        }
        return false
    }

    private fun updateDragTarget(rawY: Float) {
        var found = -1
        var foundRow: View? = null
        val loc = IntArray(2)
        for ((lid, rowView) in layerRowViews) {
            if (lid == dragLayer) continue  // the dragged row follows the finger
            rowView.getLocationOnScreen(loc)
            if (rawY >= loc[1] && rawY < loc[1] + rowView.height) {
                found = lid; foundRow = rowView
            }
        }
        if (found == dragTarget) return
        dragSavedTargetRow?.background = dragSavedBg
        dragTarget = found
        dragSavedTargetRow = foundRow
        if (foundRow != null && found != dragLayer && !isAncestorOf(dragLayer, found)) {
            dragSavedBg = foundRow.background
            foundRow.background = Ui.rounded(this, Color.parseColor("#FF5E35"), 6)
        } else {
            dragSavedBg = null
            dragSavedTargetRow = null
        }
    }

    private fun resetDragVisuals() {
        dragArmRunnable?.let { dragHandler.removeCallbacks(it) }
        dragArmRunnable = null
        dragRow?.let { it.translationY = 0f; it.alpha = 1f }
        dragRow = null
        dragSavedTargetRow?.background = dragSavedBg
        dragSavedTargetRow = null
        dragSavedBg = null
        dragArmed = false
        dragMoved = false
        dragTarget = -1
        dragLayer = -1
    }

    /** Drop [dragged] onto [target]: group, move into a group, or switch-add. */
    private fun groupByDrop(dragged: Int, target: Int) {
        fun layerName(i: Int) = NativeEngine.layerInfo(i).split("|")
            .getOrNull(0)?.takeIf { it.isNotBlank() } ?: "Layer ${i + 1}"
        val targetInfo = NativeEngine.layerInfo(target).split("|")
        val targetIsSwitch = (targetInfo.getOrNull(10) ?: "0") == "1"
        val draggedParent = NativeEngine.layerInfo(dragged).split("|")
            .getOrNull(3)?.toIntOrNull() ?: -1
        if (draggedParent == target && !targetIsSwitch) {
            toast("${layerName(dragged)} is already in ${layerName(target)}")
            return
        }
        NativeEngine.pushUndo()
        when {
            targetIsSwitch -> {
                NativeEngine.setLayerParent(dragged, target)
                toast("Added ${layerName(dragged)} as a switch shape on ${layerName(target)}")
            }
            layerHasChildren(target) -> {
                NativeEngine.setLayerParent(dragged, target)
                toast("Moved ${layerName(dragged)} into ${layerName(target)}")
            }
            else -> {
                val group = NativeEngine.addLayer()
                NativeEngine.renameLayer(group, "Group ${group + 1}")
                NativeEngine.setLayerParent(target, group)
                NativeEngine.setLayerParent(dragged, group)
                NativeEngine.selectLayer(group)
                toast("Grouped ${layerName(dragged)} + ${layerName(target)}")
            }
        }
        canvas.invalidate(); canvas.bumpArtCache(); renderLayers(); renderTimeline()
    }

    private fun onLayerNameTouch(ev: MotionEvent, layer: Int, row: View): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetDragVisuals()
                dragLayer = layer; dragRow = row; dragDownY = ev.rawY
                val arm = Runnable {
                    dragArmed = true
                    row.parent?.requestDisallowInterceptTouchEvent(true)
                    row.alpha = 0.55f
                    row.performHapticFeedback(
                        android.view.HapticFeedbackConstants.LONG_PRESS)
                }
                dragArmRunnable = arm
                dragHandler.postDelayed(arm, 350)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragArmed && dragLayer == layer) {
                    val dy = ev.rawY - dragDownY
                    dragMoved = kotlin.math.abs(dy) > Ui.dp(this, 6)
                    row.translationY = dy
                    updateDragTarget(ev.rawY)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val armed = dragArmed
                val moved = dragMoved
                val target = dragTarget
                resetDragVisuals()
                when {
                    armed && moved -> {
                        if (target >= 0 && target != layer &&
                            !isAncestorOf(layer, target)) {
                            groupByDrop(layer, target)
                        } else {
                            if (target >= 0 && isAncestorOf(layer, target))
                                toast("Can't group a layer into its own child")
                            renderLayers()
                        }
                    }
                    armed -> {
                        // Hold without moving: the existing multi-select entry.
                        if (layerMultiMode) toggleLayerMulti(layer) else {
                            layerMultiMode = true
                            multiSelectedLayers.add(layer)
                            renderLayers()
                            toast("Multi-select: tap layers, then Group")
                        }
                    }
                    layerMultiMode -> toggleLayerMulti(layer)
                    else -> {
                        NativeEngine.selectLayer(layer)
                        renderLayers(); renderTimeline()
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                resetDragVisuals()
                renderLayers()
                return true
            }
        }
        return false
    }

    /** Vertical Layers dock, like Moho: eye, lock, colour, name, kind. */
    private fun renderLayers() {
        layerRow.removeAllViews()
        layerRowViews.clear()
        multiSelectedLayers.retainAll { it in 0 until NativeEngine.layerCount() }
        if (layerMultiMode) {
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(this@EditorActivity, 2), 0,
                    Ui.dp(this@EditorActivity, 2), Ui.dp(this@EditorActivity, 4))
            }
            bar.addView(optionChip(
                "Group (${multiSelectedLayers.size})", multiSelectedLayers.isNotEmpty()) {
                groupSelectedLayers()
            })
            bar.addView(optionChip("Cancel") {
                multiSelectedLayers.clear()
                layerMultiMode = false
                renderLayers()
            })
            bar.addView(TextView(this).apply {
                text = "Tap layers to multi-select"
                textSize = 9f
                setTextColor(Color.parseColor("#FFB0BEC5"))
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            layerRow.addView(bar)
        }
        val active = NativeEngine.activeLayer()
        for (i in 0 until NativeEngine.layerCount()) {
            val info = NativeEngine.layerInfo(i).split("|")
            val name = info.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "Layer ${i + 1}"
            val visible = (info.getOrNull(1) ?: "1") == "1"
            val opacity = info.getOrNull(2)?.toFloatOrNull() ?: 1f
            val locked = (info.getOrNull(4) ?: "0") == "1"
            val color = info.getOrNull(5)?.toIntOrNull() ?: Color.GREEN
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(this@EditorActivity, 2), 0, Ui.dp(this@EditorActivity, 2), 0)
                background = Ui.rounded(this@EditorActivity,
                    when {
                        i == active -> Color.parseColor("#FFFF6D00")
                        i in multiSelectedLayers -> Color.parseColor("#FF00695C")
                        else -> Color.parseColor("#FF2C2C2C")
                    }, 6)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@EditorActivity, 26))
                    .apply { setMargins(0, 0, 0, Ui.dp(this@EditorActivity, 2)) }
                setOnClickListener {
                    if (layerMultiMode) toggleLayerMulti(i)
                    else {
                        NativeEngine.selectLayer(i)
                        renderLayers(); renderTimeline()
                    }
                }
                setOnLongClickListener {
                    if (layerMultiMode) {
                        toggleLayerMulti(i)
                    } else {
                        // Long-press starts multi-selection for grouping; the
                        // layer dashboard stays on the dock's ⋮ button.
                        layerMultiMode = true
                        multiSelectedLayers.add(i)
                        renderLayers()
                        toast("Multi-select: tap layers, then Group")
                    }
                    true
                }
            }
            if (layerMultiMode) {
                row.addView(layerCell(if (i in multiSelectedLayers) "☑" else "☐") {
                    toggleLayerMulti(i)
                })
            }
            row.addView(layerCell(if (visible) "◉" else "○") {
                setLayerVisible(i, !visible)
                canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
            })
            row.addView(layerCell(if (locked) "▣" else "□") {
                NativeEngine.setLayerLocked(i, !locked); renderLayers()
            })
            row.addView(View(this).apply {
                setBackgroundColor(color)
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 8), Ui.dp(this@EditorActivity, 14))
            })
            val type = when {
                (info.getOrNull(10) ?: "0") == "1" -> "S"
                (info.getOrNull(29) ?: "0") == "1" -> "I"
                (info.getOrNull(11)?.toIntOrNull() ?: 0) > 0 -> "B"
                layerHasChildren(i) -> "G"
                else -> "V"
            }
            row.addView(TextView(this).apply {
                text = type
                textSize = 8f
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor("#FFB0BEC5"))
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 11), ViewGroup.LayoutParams.MATCH_PARENT)
            })
            val nameView = TextView(this).apply {
                val depth = layerDepth(i)
                val isSwitchLayer = (info.getOrNull(10) ?: "0") == "1"
                val shownShape = if (isSwitchLayer) {
                    val child = switchChildNames(i).getOrNull(
                        NativeEngine.layerChannelValue(i, NativeEngine.CH_SWITCH,
                            canvas.frameIndex).toInt())
                    if (child != null) " \u25B8 $child" else " \u25B8 S"
                } else ""
                val maskMode = info.getOrNull(6)?.toIntOrNull() ?: 0
                val suffix = when (maskMode) {
                    1 -> " \u2295"
                    2 -> " \u2296"
                    else -> ""
                }
                text = "  ".repeat(depth) + (if (depth > 0) "\u21B3 " else "") +
                    (if (opacity < 0.999f) "$name ${(opacity * 100).toInt()}%" else name) +
                    shownShape + suffix
                textSize = 11f
                setTextColor(Color.WHITE)
                maxLines = 1
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }
            nameView.setOnTouchListener { _, ev -> onLayerNameTouch(ev, i, row) }
            row.addView(nameView)
            row.addView(TextView(this).apply {
                val keyed = NativeEngine.layerKeyString(i).isNotBlank()
                text = if (keyed) "\u25C6" else "V"
                textSize = 9f
                setTextColor(if (keyed) Color.parseColor("#FFFFB74D")
                    else Color.parseColor("#FFBDBDBD"))
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 14), ViewGroup.LayoutParams.MATCH_PARENT)
            })
            layerRowViews.add(i to row)
            layerRow.addView(row)
        }
        layerRow.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(IconButton(this@EditorActivity).apply {
                icon = IconButton.Icon.PLUS
                compact = true
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 28), Ui.dp(this@EditorActivity, 28))
                onClick = { NativeEngine.pushUndo(); NativeEngine.addLayer(); renderLayers() }
                setOnLongClickListener { showAddLayerMenu(); true }
            })
            addView(IconButton(this@EditorActivity).apply {
                icon = IconButton.Icon.MORE
                compact = true
                layoutParams = LinearLayout.LayoutParams(
                    Ui.dp(this@EditorActivity, 28), Ui.dp(this@EditorActivity, 28))
                onClick = { showLayerSettings(NativeEngine.activeLayer()) }
            })
        })
    }

    private fun layerCell(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(
            Ui.dp(this@EditorActivity, 22), ViewGroup.LayoutParams.MATCH_PARENT)
        setOnClickListener { onClick() }
    }

    /** Long-press dashboard for a layer. */
    private fun showLayerDashboard(index: Int) {
        val info = NativeEngine.layerInfo(index).split("|")
        val name = info.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "Layer ${index + 1}"
        val visible = (info.getOrNull(1) ?: "1") == "1"
        val opacity = info.getOrNull(2)?.toFloatOrNull() ?: 1f
        val mode = info.getOrNull(6)?.toIntOrNull() ?: 0
        val maskBase = info.getOrNull(9)?.toIntOrNull() ?: -1
        val maskRole = when (mode) {
            1 -> "add"
            2 -> "subtract"
            else -> "off"
        }
        val groupRole = when (maskBase) {
            0 -> "reveal all"
            1 -> "hide all"
            else -> "off"
        }
        val masking = "Masking\u2026 (as mask: $maskRole, group: $groupRole)"
        val isSwitch = (info.getOrNull(10) ?: "0") == "1"
        val flips = (info.getOrNull(12) ?: "0,0").split(",")
        val flipH = flips.getOrNull(0) == "1"
        val flipV = flips.getOrNull(1) == "1"
        val blendMode = info.getOrNull(15)?.toIntOrNull() ?: 0
        val dofImmune = (info.getOrNull(17) ?: "0") == "1"
        val frameByFrame = (info.getOrNull(18) ?: "0") == "1"
        val isParticle = (info.getOrNull(19) ?: "0") == "1"
        val outlineWidth = info.getOrNull(21)?.toFloatOrNull() ?: 0f
        val depthSort = (info.getOrNull(23) ?: "0") == "1"
        val shading = (info.getOrNull(25) ?: "5.497787,0,0.066667,0").split(",")
        val activeShape = switchChildNames(index)
            .getOrNull(NativeEngine.layerChannelValue(index, NativeEngine.CH_SWITCH,
                canvas.frameIndex).toInt())
            ?: "none"
        val items = arrayOf(
            if (visible) "Hide layer" else "Show layer",
            "Rename layer…",
            "Opacity ${(opacity * 100).toInt()}%…",
            "Move layer forward",
            "Move layer backward",
            "Parent to…",
            masking,
            if (isSwitch) "Switch layer: on (shape: $activeShape)" else "Switch layer: off",
            if (flipH) "Flip horizontal: on" else "Flip horizontal: off",
            if (flipV) "Flip vertical: on" else "Flip vertical: off",
            "Blend mode: ${blendNames[blendMode.coerceIn(0, blendNames.size - 1)]}\u2026",
            if (dofImmune) "Depth-of-field immune: on" else "Depth-of-field immune: off",
            if (frameByFrame) "Frame by frame: on" else "Frame by frame: off",
            if (isParticle) "Particles… (emitting)" else "Particles… (off)",
            if (outlineWidth > 0f) "Outline… (${(outlineWidth * 1000).toInt()}/1000)"
            else "Outline… (off)",
            if (depthSort) "Sort children by depth: on" else "Sort children by depth: off",
            if ((shading.getOrNull(1)?.toFloatOrNull() ?: 0f) > 0f)
                "Shading… (on)" else "Shading… (off)",
            if ((info.getOrNull(34)?.toFloatOrNull() ?: 0f) > 0f)
                "Line boil… (on)" else "Line boil… (off)",
            if ((info.getOrNull(37)?.toIntOrNull() ?: -1) >= 0)
                "Follow / rigid bone… (rigid on)" else "Follow / rigid bone…",
            "Delete layer"
        )
        AlertDialog.Builder(this).setTitle(name).setItems(items) { _, which ->
            when (which) {
                0 -> setLayerVisible(index, !visible)
                1 -> renameLayerDialog(index, name)
                2 -> seekDialog("Layer opacity", 0, 100, (opacity * 100).toInt()) {
                    setLayerOpacity(index, it / 100f)
                    canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                }
                3 -> { NativeEngine.pushUndo(); NativeEngine.moveLayer(index, 1) }
                4 -> { NativeEngine.pushUndo(); NativeEngine.moveLayer(index, -1) }
                5 -> showParentPicker(index)
                6 -> showMaskDialog(index)
                7 -> toggleSwitchLayer(index, !isSwitch)
                8 -> { NativeEngine.pushUndo(); NativeEngine.setLayerFlip(index, !flipH, flipV) }
                9 -> { NativeEngine.pushUndo(); NativeEngine.setLayerFlip(index, flipH, !flipV) }
                10 -> showBlendPicker(index)
                11 -> {
                    NativeEngine.pushUndo()
                    NativeEngine.setLayerDofImmune(index, !dofImmune)
                }
                12 -> {
                    NativeEngine.pushUndo()
                    NativeEngine.setLayerFrameByFrame(index, !frameByFrame)
                }
                13 -> showParticleDialog(index)
                14 -> showOutlineDialog(index)
                15 -> {
                    NativeEngine.pushUndo()
                    NativeEngine.setLayerDepthSort(index, !depthSort,
                        (info.getOrNull(24) ?: "0") == "1")
                }
                16 -> showShadingDialog(index)
                17 -> showLineBoilDialog(index)
                18 -> showFollowCurveDialog(index)
                19 -> { NativeEngine.pushUndo(); NativeEngine.deleteLayer(index) }
            }
            canvas.invalidate(); canvas.bumpArtCache()
            renderLayers()
        }.show()
    }

    /**
     * Particle emitter settings. Particles are a deterministic function of
     * frame time (spawn index hashed against the layer seed), so the same
     * frames render in the editor, onion skin and export with no simulation.
     */
    private fun showParticleDialog(index: Int) {
        val info = NativeEngine.layerInfo(index).split("|")
        val vals = (info.getOrNull(20) ?: "20,2,0.2,-1.5708,0.6,0.2,0.01,-4378654,1234567")
            .split(",").mapNotNull { it.toFloatOrNull() }
        fun valueAt(i: Int, fallback: Float): Float =
            vals.getOrNull(i) ?: fallback
        var color = valueAt(7, 0xFF424242.toFloat()).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@EditorActivity, 16), 0,
                Ui.dp(this@EditorActivity, 16), Ui.dp(this@EditorActivity, 8))
        }
        val enabledBox = CheckBox(this).apply {
            text = "Emit particles"
            isChecked = (info.getOrNull(19) ?: "0") == "1"
        }
        box.addView(enabledBox)
        val seeks = ArrayList<Pair<SeekBar, (Int) -> Float>>()
        fun slider(label: String, min: Int, max: Int, initial: Int,
                   convert: (Int) -> Float, fmt: (Float) -> String) {
            val text = TextView(this).apply {
                this.text = "$label ${fmt(convert(initial))}"
            }
            val seek = SeekBar(this).apply {
                this.max = max - min
                progress = (initial - min).coerceIn(0, max - min)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, v: Int, fromUser: Boolean) {
                        text.text = "$label ${fmt(convert(min + v))}"
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            seeks.add(Pair(seek) { convert(min + it) })
            box.addView(text); box.addView(seek)
        }
        // rate, lifetime, speed, angle(deg), spread(deg), gravity, size
        slider("Rate /s", 1, 200, valueAt(0, 20f).toInt().coerceIn(1, 200),
            { it.toFloat() }) { "${it.toInt()}" }
        slider("Lifetime s", 1, 100, (valueAt(1, 2f) * 10).toInt().coerceIn(1, 100),
            { it / 10f }) { "%.1f".format(it) }
        slider("Speed", 0, 100, (valueAt(2, 0.2f) * 50).toInt().coerceIn(0, 100),
            { it / 50f }) { "%.2f".format(it) }
        slider("Angle°", -180, 180,
            Math.toDegrees(valueAt(3, -1.5708f).toDouble()).toInt().coerceIn(-180, 180),
            { Math.toRadians(it.toDouble()).toFloat() }) {
            "${Math.toDegrees(it.toDouble()).toInt()}"
        }
        slider("Spread°", 0, 360,
            Math.toDegrees(valueAt(4, 0.6f).toDouble()).toInt().coerceIn(0, 360),
            { Math.toRadians(it.toDouble()).toFloat() }) {
            "${Math.toDegrees(it.toDouble()).toInt()}"
        }
        slider("Gravity", -100, 100, (valueAt(5, 0.2f) * 50).toInt().coerceIn(-100, 100),
            { it / 50f }) { "%.2f".format(it) }
        slider("Size", 1, 100, (valueAt(6, 0.01f) * 1000).toInt().coerceIn(1, 100),
            { it / 1000f }) { "%.3f".format(it) }
        val colorButton = Button(this).apply {
            text = "Particle colour"
            setOnClickListener {
                colorDialog("Particle colour") { picked -> color = picked }
            }
        }
        box.addView(colorButton)
        AlertDialog.Builder(this).setTitle("Particles")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Apply") { _, _ ->
                NativeEngine.pushUndo()
                NativeEngine.setParticleLayer(index, enabledBox.isChecked)
                val v = seeks.map { it.second(it.first.progress) }
                NativeEngine.setParticleSettings(index,
                    v.getOrElse(0) { 20f }, v.getOrElse(1) { 2f },
                    v.getOrElse(2) { 0.2f }, v.getOrElse(3) { -1.5708f },
                    v.getOrElse(4) { 0.6f }, v.getOrElse(5) { 0.2f },
                    v.getOrElse(6) { 0.01f }, color)
                canvas.invalidate(); canvas.bumpArtCache()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Layer outline effect: width and colour of the silhouette stroke. */
    private fun showOutlineDialog(index: Int) {
        val info = NativeEngine.layerInfo(index).split("|")
        val width = info.getOrNull(21)?.toFloatOrNull() ?: 0f
        val color = info.getOrNull(22)?.toIntOrNull() ?: Color.BLACK
        AlertDialog.Builder(this).setTitle("Layer outline")
            .setItems(arrayOf("Width…", "Colour…", "Off")) { _, which ->
                when (which) {
                    0 -> seekDialog("Outline width", 0, 50,
                        (width * 1000).toInt().coerceIn(0, 50)) {
                        NativeEngine.pushUndo()
                        NativeEngine.setLayerOutline(index, it / 1000f, color)
                        canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                    }
                    1 -> colorDialog("Outline colour") { picked ->
                        NativeEngine.pushUndo()
                        NativeEngine.setLayerOutline(index,
                            if (width > 0f) width else 0.004f, picked)
                        canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                    }
                    else -> {
                        NativeEngine.pushUndo()
                        NativeEngine.setLayerOutline(index, 0f, color)
                        canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                    }
                }
            }
            .show()
    }

    /** Layer shading (inner shadow): angle, offset, blur and colour. */
    private fun showShadingDialog(index: Int) {
        val info = NativeEngine.layerInfo(index).split("|")
        val vals = (info.getOrNull(25) ?: "5.497787,0,0.066667,0")
            .split(",").mapNotNull { it.toFloatOrNull() }
        fun at(i: Int, fallback: Float): Float = vals.getOrNull(i) ?: fallback
        val color = at(3, 0f).toInt()
        AlertDialog.Builder(this).setTitle("Layer shading")
            .setItems(arrayOf("Angle…", "Offset…", "Blur…", "Colour…", "Off")) { _, which ->
                when (which) {
                    0 -> seekDialog("Shading angle", 0, 360,
                        ((Math.toDegrees(at(0, 5.497787f).toDouble()) + 360) % 360)
                            .toInt()) {
                        NativeEngine.pushUndo()
                        NativeEngine.setLayerShading(index,
                            Math.toRadians(it.toDouble()).toFloat(),
                            at(1, 0.033f), at(2, 0.0667f), color)
                        canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                    }
                    1 -> seekDialog("Shading offset", 0, 50,
                        (at(1, 0.033f) * 1000).toInt().coerceIn(0, 50)) {
                        NativeEngine.pushUndo()
                        NativeEngine.setLayerShading(index, at(0, 5.497787f),
                            it / 1000f, at(2, 0.0667f), color)
                        canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                    }
                    2 -> seekDialog("Shading blur", 0, 100,
                        (at(2, 0.0667f) * 1000).toInt().coerceIn(0, 100)) {
                        NativeEngine.pushUndo()
                        NativeEngine.setLayerShading(index, at(0, 5.497787f),
                            if (at(1, 0f) > 0f) at(1, 0.033f) else 0.033f,
                            it / 1000f, color)
                        canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                    }
                    3 -> colorDialog("Shading colour") { picked ->
                        NativeEngine.pushUndo()
                        NativeEngine.setLayerShading(index, at(0, 5.497787f),
                            if (at(1, 0f) > 0f) at(1, 0.033f) else 0.033f,
                            at(2, 0.0667f), picked)
                        canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                    }
                    else -> {
                        NativeEngine.pushUndo()
                        NativeEngine.setLayerShading(index, at(0, 5.497787f),
                            0f, at(2, 0.0667f), color)
                        canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                    }
                }
            }
            .show()
    }

    /**
     * Follow-curve constraint: pin this layer's pivot to a point along
     * another layer's first path, optionally aligned to its tangent.
     */
    private fun showFollowCurveDialog(index: Int) {
        val info = NativeEngine.layerInfo(index).split("|")
        val current = info.getOrNull(26)?.toIntOrNull() ?: -1
        val names = ArrayList<String>()
        val ids = ArrayList<Int>()
        names.add("None (unconstrained)"); ids.add(-1)
        for (i in 0 until NativeEngine.layerCount()) {
            if (i == index) continue
            names.add(NativeEngine.layerInfo(i).split("|").getOrNull(0)
                ?: "Layer ${i + 1}")
            ids.add(i)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@EditorActivity, 16), 0,
                Ui.dp(this@EditorActivity, 16), 0)
        }
        box.addView(TextView(this).apply { text = "Follow path of layer" })
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item, names)
            setSelection(ids.indexOf(current).coerceAtLeast(0))
        }
        box.addView(spinner)
        val uEdit = EditText(this).apply {
            hint = "Position along path (0-100%)"
            setText("${((info.getOrNull(27)?.toFloatOrNull() ?: 0.5f) * 100).toInt()}")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        box.addView(uEdit)
        val rotateBox = CheckBox(this).apply {
            text = "Rotate to follow tangent"
            isChecked = (info.getOrNull(28) ?: "0") == "1"
        }
        box.addView(rotateBox)
        // Follow-bone mode (Moho's fly/shadow rigs): pin to a bone's head.
        val lockYBox = CheckBox(this).apply {
            text = "Keep own Y (ground shadow: follow X only)"
            isChecked = (info.getOrNull(33) ?: "0") == "1"
        }
        box.addView(lockYBox)
        val lockXbox = CheckBox(this).apply {
            text = "Keep own X (follow Y only)"
            isChecked = (info.getOrNull(32) ?: "0") == "1"
        }
        box.addView(lockXbox)
        val boneBox = CheckBox(this).apply {
            text = "Follow a bone instead of the path"
            isChecked = (info.getOrNull(31)?.toIntOrNull() ?: -1) >= 0
        }
        box.addView(boneBox)
        val rigidBox = CheckBox(this).apply {
            text = "Rigidly attach to that bone instead (props/hats, 100% weight)"
            isChecked = (info.getOrNull(37)?.toIntOrNull() ?: -1) >= 0
        }
        box.addView(rigidBox)
        box.addView(TextView(this).apply { text = "Bone on the follow layer" })
        val boneSpinner = Spinner(this)
        fun refreshBones() {
            val lid = ids[spinner.selectedItemPosition]
            val bnames = ArrayList<String>()
            val bids = ArrayList<Int>()
            if (lid >= 0) {
                for (bi in 0 until NativeEngine.boneCount(lid)) {
                    bnames.add(NativeEngine.boneInfo(lid, bi).split("|")
                        .getOrNull(0) ?: "Bone ${bi + 1}")
                    bids.add(bi)
                }
            }
            if (bnames.isEmpty()) bnames.add("(no bones on that layer)")
            boneSpinner.adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item, bnames)
            boneSpinner.tag = bids
            val rigidBoneL = info.getOrNull(36)?.toIntOrNull() ?: -1
            val curBone = if (rigidBoneL >= 0)
                info.getOrNull(37)?.toIntOrNull() ?: -1
            else info.getOrNull(31)?.toIntOrNull() ?: -1
            val curLayer = if (rigidBoneL >= 0) rigidBoneL
            else info.getOrNull(30)?.toIntOrNull() ?: -1
            if (curLayer == lid && curBone >= 0)
                boneSpinner.setSelection(bids.indexOf(curBone).coerceAtLeast(0))
        }
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?,
                                        position: Int, id: Long) = refreshBones()
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        refreshBones()
        box.addView(boneSpinner)
        AlertDialog.Builder(this).setTitle("Follow curve")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Apply") { _, _ ->
                NativeEngine.pushUndo()
                val lid = ids[spinner.selectedItemPosition]
                if (rigidBox.isChecked && lid >= 0) {
                    val bids = boneSpinner.tag as? List<Int> ?: emptyList()
                    val bone = bids.getOrNull(boneSpinner.selectedItemPosition) ?: -1
                    if (bone >= 0) {
                        NativeEngine.setLayerRigidBone(index, lid, bone)
                    } else {
                        toast("That layer has no bones to attach to")
                        NativeEngine.setLayerRigidBone(index, -1, -1)
                    }
                } else if (boneBox.isChecked && lid >= 0) {
                    val bids = boneSpinner.tag as? List<Int> ?: emptyList()
                    val bone = bids.getOrNull(boneSpinner.selectedItemPosition) ?: -1
                    if (bone >= 0) {
                        NativeEngine.setLayerFollowBone(index, lid, bone,
                            rotateBox.isChecked)
                    } else {
                        toast("That layer has no bones to follow")
                        NativeEngine.setLayerFollow(index, lid,
                            (uEdit.text.toString().toFloatOrNull() ?: 50f)
                                .coerceIn(0f, 100f) / 100f, rotateBox.isChecked)
                    }
                } else {
                    NativeEngine.setLayerFollow(index, lid,
                        (uEdit.text.toString().toFloatOrNull() ?: 50f)
                            .coerceIn(0f, 100f) / 100f, rotateBox.isChecked)
                }
                NativeEngine.setLayerFollowLocks(index,
                    lockXbox.isChecked, lockYBox.isChecked)
                canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Line boil (Moho noisy lines): jitter amplitude and refresh interval. */
    private fun showLineBoilDialog(index: Int) {
        val info = NativeEngine.layerInfo(index).split("|")
        val ampPx = ((info.getOrNull(34)?.toFloatOrNull() ?: 0f) *
            NativeEngine.projectWidth()).toInt().coerceIn(0, 60)
        val interval = info.getOrNull(35)?.toIntOrNull() ?: 1
        AlertDialog.Builder(this).setTitle("Line boil")
            .setItems(arrayOf("Amplitude (px)…", "Every N frames…", "Off")) { _, which ->
                when (which) {
                    0 -> seekDialog("Line boil amplitude (px)", 0, 60, ampPx) {
                        NativeEngine.pushUndo()
                        NativeEngine.setLayerNoise(index,
                            it.toFloat() / NativeEngine.projectWidth()
                                .coerceAtLeast(1), interval)
                        canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                    }
                    1 -> seekDialog("Refresh every N frames", 1, 12, interval) {
                        NativeEngine.pushUndo()
                        NativeEngine.setLayerNoise(index,
                            (info.getOrNull(34)?.toFloatOrNull() ?: 0f), it)
                        canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                    }
                    else -> {
                        NativeEngine.pushUndo()
                        NativeEngine.setLayerNoise(index, 0f, interval)
                        canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
                    }
                }
            }
            .show()
    }

    // Same order as the engine's blend modes.
    private val blendNames = arrayOf("Normal", "Multiply", "Screen", "Add", "Overlay",
        "Darken", "Lighten", "Difference", "Exclusion", "Color Dodge", "Color Burn",
        "Hard Light", "Soft Light")

    /**
     * Named styles, Moho's shared fill/stroke presets. Styles are stored in the
     * document, so editing one restyles every shape that follows it.
     */
    private fun showStylesDialog() {
        val names = ArrayList<String>()
        names.add("New style\u2026")
        for (i in 0 until NativeEngine.styleCount()) {
            val info = NativeEngine.styleInfo(i).split("|")
            names.add(info.getOrNull(0)?.ifBlank { "Style ${i + 1}" } ?: "Style ${i + 1}")
        }
        AlertDialog.Builder(this).setTitle("Styles").setItems(names.toTypedArray()) { _, which ->
            if (which == 0) {
                NativeEngine.pushUndo()
                NativeEngine.addStyle("Style ${NativeEngine.styleCount() + 1}")
                canvas.invalidate(); canvas.bumpArtCache()
                showStylesDialog()
            } else {
                showStyleActions(which - 1)
            }
        }.show()
    }

    private fun showStyleActions(index: Int) {
        val info = NativeEngine.styleInfo(index).split("|")
        val name = info.getOrNull(0) ?: "Style ${index + 1}"
        val items = arrayOf(
            "Apply to selected shape",
            "Detach selected shape",
            "Fill colour\u2026",
            "Stroke colour\u2026",
            "Line width\u2026",
            "What it defines\u2026",
            "Delete style"
        )
        AlertDialog.Builder(this).setTitle(name).setItems(items) { _, which ->
            val path = NativeEngine.vectorSelectedPath()
            when (which) {
                0 -> {
                    if (path < 0) { toast("Select a shape first"); return@setItems }
                    NativeEngine.pushUndo()
                    NativeEngine.setPathStyle(path, index)
                    canvas.invalidate(); canvas.bumpArtCache()
                }
                1 -> {
                    if (path < 0) { toast("Select a shape first"); return@setItems }
                    NativeEngine.pushUndo()
                    NativeEngine.setPathStyle(path, -1)
                    canvas.invalidate(); canvas.bumpArtCache()
                }
                2 -> colorDialog("Fill colour") { picked ->
                    NativeEngine.pushUndo()
                    NativeEngine.setStyle(index, picked,
                        info.getOrNull(2)?.toIntOrNull() ?: Color.BLACK,
                        info.getOrNull(3)?.toFloatOrNull() ?: 0.002f,
                        true, (info.getOrNull(5) ?: "1") == "1")
                    canvas.invalidate(); canvas.bumpArtCache()
                }
                3 -> colorDialog("Stroke colour") { picked ->
                    NativeEngine.pushUndo()
                    NativeEngine.setStyle(index,
                        info.getOrNull(1)?.toIntOrNull() ?: Color.BLACK, picked,
                        info.getOrNull(3)?.toFloatOrNull() ?: 0.002f,
                        (info.getOrNull(4) ?: "0") == "1", true)
                    canvas.invalidate(); canvas.bumpArtCache()
                }
                4 -> seekDialog("Line width (px)", 1, 200,
                    ((info.getOrNull(3)?.toFloatOrNull() ?: 0.002f) *
                        NativeEngine.projectWidth()).toInt().coerceIn(1, 200)) {
                    NativeEngine.pushUndo()
                    NativeEngine.setStyle(index,
                        info.getOrNull(1)?.toIntOrNull() ?: Color.BLACK,
                        info.getOrNull(2)?.toIntOrNull() ?: Color.BLACK,
                        it.toFloat() / NativeEngine.projectWidth().coerceAtLeast(1),
                        (info.getOrNull(4) ?: "0") == "1",
                        (info.getOrNull(5) ?: "1") == "1")
                    canvas.invalidate(); canvas.bumpArtCache()
                }
                5 -> {
                    val fillBox = CheckBox(this).apply {
                        text = "Fill colour"
                        isChecked = (info.getOrNull(6) ?: "1") == "1"
                    }
                    val strokeBox = CheckBox(this).apply {
                        text = "Stroke colour"
                        isChecked = (info.getOrNull(7) ?: "1") == "1"
                    }
                    val widthBox = CheckBox(this).apply {
                        text = "Line width"
                        isChecked = (info.getOrNull(8) ?: "1") == "1"
                    }
                    val box = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(Ui.dp(this@EditorActivity, 16), 0,
                            Ui.dp(this@EditorActivity, 16), 0)
                        addView(fillBox); addView(strokeBox); addView(widthBox)
                    }
                    AlertDialog.Builder(this).setTitle("Style defines")
                        .setView(box)
                        .setPositiveButton("Apply") { _, _ ->
                            NativeEngine.pushUndo()
                            NativeEngine.setStyleDefines(index, fillBox.isChecked,
                                strokeBox.isChecked, widthBox.isChecked)
                            canvas.invalidate(); canvas.bumpArtCache()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
                6 -> {
                    NativeEngine.pushUndo()
                    NativeEngine.removeStyle(index)
                    canvas.invalidate(); canvas.bumpArtCache()
                }
            }
        }.show()
    }

    private fun showBlendPicker(index: Int) {
        val info = NativeEngine.layerInfo(index).split("|")
        val current = info.getOrNull(15)?.toIntOrNull() ?: 0
        AlertDialog.Builder(this)
            .setTitle("Blend mode")
            .setSingleChoiceItems(blendNames, current.coerceIn(0, blendNames.size - 1)) {
                    dialog, which ->
                NativeEngine.pushUndo()
                NativeEngine.setLayerBlend(index, which)
                dialog.dismiss()
                canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Smart bone: pick the action this bone drives. The action must contain
     * angle keys for the bone, otherwise there is nothing to map the angle to,
     * and the picker says so instead of failing silently.
     */
    private fun pickSmartAction(layer: Int, bone: Int) {
        val names = ArrayList<String>()
        val ids = ArrayList<Int>()
        names.add("None (turn off)")
        ids.add(-1)
        for (i in 0 until NativeEngine.actionCount()) {
            val info = NativeEngine.actionInfo(i).split("|")
            val name = info.getOrNull(0) ?: "Action ${i + 1}"
            val angleKeys = NativeEngine.actionBoneKeyCount(i, layer, bone)
            names.add(if (angleKeys == 0) "$name (no angle keys for this bone)" else name)
            ids.add(i)
        }
        if (ids.size == 1) {
            toast("Capture an action with this bone animated first")
            return
        }
        AlertDialog.Builder(this).setTitle("Smart bone action")
            .setItems(names.toTypedArray()) { _, which ->
                NativeEngine.pushUndo()
                NativeEngine.setBoneSmartAction(layer, bone, ids[which])
                canvas.invalidate(); canvas.bumpArtCache()
                if (ids[which] >= 0 && NativeEngine.actionBoneKeyCount(ids[which], layer, bone) == 0)
                    toast("This action has no angle keys for the bone")
            }.show()
    }

    /**
     * Runs the shape repair pass and shows exactly what changed, so a repaired
     * project is reviewed rather than silently rewritten.
     */
    private fun repairProject() {
        NativeEngine.pushUndo()
        val report = NativeEngine.repairProject()
        canvas.frameIndex = NativeEngine.currentFrame()
        canvas.invalidate(); canvas.bumpArtCache(); renderTimeline(); renderTracks()
        AlertDialog.Builder(this)
            .setTitle("Repair project")
            .setMessage(report)
            .setPositiveButton("OK", null)
            .show()
    }

    /**
     * Project settings: name and timeline length. The length is a first-class
     * value, like Moho's, so a workflow can lay out a timeline before drawing.
     */
    private fun showProjectSettings() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@EditorActivity, 16), 0,
                Ui.dp(this@EditorActivity, 16), 0)
        }
        val name = EditText(this).apply {
            hint = "Project name"
            setText(NativeEngine.projectName())
        }
        val frames = EditText(this).apply {
            hint = "Timeline length (frames)"
            setText("${NativeEngine.frameCount()}")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        box.addView(name)
        box.addView(frames)
        // Depth of field: one document setting, per-layer immunity.
        val dof = NativeEngine.depthOfFieldInfo().split("|")
        val dofBox = CheckBox(this).apply {
            text = "Depth of field"
            isChecked = (dof.getOrNull(0) ?: "0") == "1"
        }
        box.addView(dofBox)
        fun decimal(hint: String, value: String): EditText = EditText(this).apply {
            this.hint = hint
            setText(value)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val focusDepth = decimal("Focus depth (layer Z)",
            dof.getOrNull(1) ?: "0")
        val focusRange = decimal("Focus range", dof.getOrNull(2) ?: "1")
        val focusBlur = decimal("Focus blur (paper units)",
            dof.getOrNull(3) ?: "0.03")
        val shake = decimal("Camera shake (0 = off)",
            "${NativeEngine.cameraShake()}")
        box.addView(focusDepth); box.addView(focusRange); box.addView(focusBlur)
        box.addView(shake)
        box.addView(TextView(this).apply {
            text = "Canvas ${NativeEngine.projectWidth()}\u00D7${NativeEngine.projectHeight()}" +
                " \u00B7 ${NativeEngine.projectFps()} FPS"
            textSize = 11f
            setPadding(0, Ui.dp(this@EditorActivity, 8), 0, 0)
        })
        AlertDialog.Builder(this).setTitle("Project settings")
            .setView(box)
            .setPositiveButton("Apply") { _, _ ->
                NativeEngine.pushUndo()
                NativeEngine.setProjectName(name.text.toString().ifBlank { "Untitled" })
                frames.text.toString().toIntOrNull()?.let {
                    NativeEngine.setFrameCount(it.coerceIn(1, 2000))
                }
                NativeEngine.setCameraShake(
                    shake.text.toString().toFloatOrNull() ?: 0f)
                NativeEngine.setDepthOfField(dofBox.isChecked,
                    focusDepth.text.toString().toFloatOrNull() ?: 0f,
                    focusRange.text.toString().toFloatOrNull() ?: 1f,
                    focusBlur.text.toString().toFloatOrNull() ?: 0.03f)
                canvas.frameIndex = NativeEngine.currentFrame()
                canvas.invalidate(); canvas.bumpArtCache(); renderTimeline(); renderTracks(); updateTime()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Hides the vector path outline, anchors and Bezier handles so the drawn
     * art can be judged on its own, the way Moho's display toggles work.
     */
    private fun toggleGuides() {
        guidesVisible = !guidesVisible
        canvas.showPathOverlay = guidesVisible
        canvas.showHandles = guidesVisible
        canvas.invalidate(); canvas.bumpArtCache()
        guidesIcon.active = guidesVisible
        guidesIcon.invalidate()
    }

    /**
     * Review mode: the tools, timeline, layers and actions disappear and the
     * canvas fills the screen with the transport still available. Nothing is
     * edited in this mode, so it is safe to leave running while judging a shot.
     */
    private fun togglePreview() {
        previewMode = !previewMode
        for (view in chromeViews)
            view.visibility = if (previewMode) View.GONE else View.VISIBLE
        toast(if (previewMode) "Preview mode: transport below, Studio menu to exit"
            else "Back to editing")
    }

    // --- Soundtrack -------------------------------------------------------

    /** Resolves the project's audio file and drops any stale player. */
    private fun prepareAudio() {
        releaseAudio()
        val name = NativeEngine.audioName()
        audioFile = if (name.isBlank()) null else File(Paths.projects(this), name)
    }

    private fun releaseAudio() {
        runCatching { audioPlayer?.release() }
        audioPlayer = null
    }

    private fun ensureAudioPlayer(): MediaPlayer? {
        audioPlayer?.let { return it }
        val file = audioFile ?: return null
        if (!file.exists()) return null
        return try {
            MediaPlayer().apply {
                setDataSource(file.absolutePath)
                prepare()
            }.also { audioPlayer = it }
        } catch (t: Throwable) {
            releaseAudio()
            null
        }
    }

    private fun audioTimeMs(): Int = canvas.frameIndex * 1000 / fps.coerceAtLeast(1)

    private fun startAudio() {
        val player = ensureAudioPlayer() ?: return
        runCatching {
            player.seekTo(audioTimeMs())
            player.start()
        }
    }

    private fun pauseAudio() {
        runCatching { audioPlayer?.let { if (it.isPlaying) it.pause() } }
    }

    /** Keeps the soundtrack on the playhead while scrubbing or playing. */
    private fun seekAudio() {
        val player = audioPlayer ?: return
        runCatching { if (player.isPlaying) player.seekTo(audioTimeMs()) }
    }

    /**
     * Uploads every image the document references from the projects folder.
     * The pixel cache is runtime-only, so this runs once per project open;
     * undo snapshots only carry the names.
     */
    private fun reloadImages() = ImageCache.reload(this)

    private fun pickBackgroundImage() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        startActivityForResult(intent, REQ_BG_IMAGE)
    }

    /** Same storage and cache path as image layers, but project-wide. */
    private fun importBackgroundImage(uri: Uri) {
        Thread {
            try {
                val display = queryDisplayName(uri) ?: "background.png"
                val ext = display.substringAfterLast('.', "png").take(6)
                val dest = File(Paths.projects(this), "bg_${System.currentTimeMillis()}.$ext")
                contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("cannot read the image")
                val bmp = android.graphics.BitmapFactory.decodeFile(dest.absolutePath)
                    ?: throw IllegalStateException("cannot decode the image")
                val argb = if (bmp.config == Bitmap.Config.ARGB_8888) bmp
                else bmp.copy(Bitmap.Config.ARGB_8888, false)
                    ?: throw IllegalStateException("cannot convert the image")
                runOnUiThread {
                    NativeEngine.pushUndo()
                    NativeEngine.uploadImage(dest.name, argb)
                    NativeEngine.setBackgroundImage(dest.name)
                    if (argb !== bmp) argb.recycle()
                    bmp.recycle()
                    canvas.invalidate(); canvas.bumpArtCache()
                    toast("Background set")
                }
            } catch (t: Throwable) {
                runOnUiThread { toast("Background import failed: ${t.message}") }
            }
        }.start()
    }

    private fun removeBackgroundImage() {
        NativeEngine.pushUndo()
        NativeEngine.setBackgroundImage("")
        canvas.invalidate(); canvas.bumpArtCache()
    }

    private fun pickImage() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        startActivityForResult(intent, REQ_IMAGE)
    }

    /** Copies the picture next to the projects, caches it and places it centred. */
    private fun importImage(uri: Uri) {
        Thread {
            try {
                val display = queryDisplayName(uri) ?: "image.png"
                val ext = display.substringAfterLast('.', "png").take(6)
                val dest = File(Paths.projects(this), "img_${System.currentTimeMillis()}.$ext")
                contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("cannot read the image")
                val bmp = android.graphics.BitmapFactory.decodeFile(dest.absolutePath)
                    ?: throw IllegalStateException("cannot decode the image")
                val argb = if (bmp.config == Bitmap.Config.ARGB_8888) bmp
                else bmp.copy(Bitmap.Config.ARGB_8888, false)
                    ?: throw IllegalStateException("cannot convert the image")
                runOnUiThread {
                    NativeEngine.pushUndo()
                    // Moho puts an imported PNG on its own new bitmap layer,
                    // never into the layer being drawn on.
                    val id = NativeEngine.addLayer()
                    NativeEngine.setLayerImage(id, true)
                    NativeEngine.renameLayer(id,
                        display.substringBeforeLast('.').ifBlank { "Image" })
                    NativeEngine.selectLayer(id)
                    NativeEngine.uploadImage(dest.name, argb)
                    // Keep the aspect, fit inside 90% of the canvas, centred.
                    var h = 0.5f
                    var w = h * bmp.width / bmp.height.coerceAtLeast(1)
                    if (w > 0.9f) { w = 0.9f; h = w * bmp.height / bmp.width.coerceAtLeast(1) }
                    NativeEngine.addImage(dest.name, 0.5f - w / 2f, 0.5f - h / 2f, w, h)
                    if (argb !== bmp) argb.recycle()
                    bmp.recycle()
                    canvas.invalidate(); canvas.bumpArtCache(); renderLayers(); renderTimeline()
                    toast("Imported $display")
                }
            } catch (t: Throwable) {
                runOnUiThread { toast("Image import failed: ${t.message}") }
            }
        }.start()
    }

    private fun pickAudio() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
        }
        startActivityForResult(intent, REQ_AUDIO)
    }

    /**
     * Copies the picked audio next to the projects and decodes its envelope once
     * on a worker thread; playback later reads the file with MediaPlayer.
     */
    private fun importAudio(uri: Uri) {
        Thread {
            try {
                val display = queryDisplayName(uri) ?: "audio"
                val ext = display.substringAfterLast('.', "dat").take(6)
                val dest = File(Paths.projects(this), "audio_${System.currentTimeMillis()}.$ext")
                contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("cannot read the audio file")
                val envelope = AudioEnvelope.decode(dest)
                runOnUiThread {
                    NativeEngine.pushUndo()
                    NativeEngine.setAudio(dest.name, envelope.durationMs, envelope.envelope)
                    prepareAudio()
                    renderTimeline()
                    toast("Imported $display")
                }
            } catch (t: Throwable) {
                runOnUiThread { toast("Audio import failed: ${t.message}") }
            }
        }.start()
    }

    private fun removeAudio() {
        NativeEngine.pushUndo()
        NativeEngine.setAudio("", 0, "")
        prepareAudio()
        renderTimeline()
    }

    private fun queryDisplayName(uri: Uri): String? =
        contentResolver.query(uri,
            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    /**
     * Puts the camera back to its default framing without destroying a camera
     * move: when the channels are animated it keys the defaults at the
     * playhead, otherwise it changes their rest values.
     */
    private fun resetCamera() {
        NativeEngine.pushUndo()
        val defaults = floatArrayOf(0f, 0f, 1f, 0f, 0f, 0f)
        for (ch in 0 until 6) {
            if (canvas.autoKey || NativeEngine.cameraChannelHasKeys(ch))
                NativeEngine.setCameraKey(ch, canvas.frameIndex, defaults[ch])
            else
                NativeEngine.setCameraBaseValue(ch, defaults[ch])
        }
        canvas.invalidate(); canvas.bumpArtCache()
        renderTimeline()
    }

    /**
     * +Weight / Unbind from the Bone panel: if points cannot be selected in
     * the current tool, enter Bind Points mode first instead of silently
     * doing nothing -- select points there, then tap the action again.
     */
    private fun bindModeAction(op: String) {
        if (canvas.tool != CanvasView.Tool.BIND_POINTS) {
            selectTool(CanvasView.Tool.BIND_POINTS)
            toast("Bind mode: tap points or marquee to select, then tap again")
            return
        }
        when (op) {
            "weight" -> addSelectedWeight()
            else -> unbindSelectedPoints()
        }
    }

    /** Rigid bind: the selected points follow the selected bone exactly. */
    private fun bindSelectedPoints() {
        val bone = NativeEngine.selectedBone()
        if (bone < 0) { toast("Select a bone first"); return }
        NativeEngine.pushUndo()
        NativeEngine.bindSelectedPoints(bone)
        canvas.invalidate(); canvas.bumpArtCache()
        toast("Bound selected points to the bone")
    }

    /** Flexi-bind: adds a second (or further) bone influence to the points. */
    private fun addSelectedWeight() {
        val bone = NativeEngine.selectedBone()
        if (bone < 0) { toast("Select a bone first"); return }
        NativeEngine.pushUndo()
        NativeEngine.addSelectedWeight(bone)
        canvas.invalidate(); canvas.bumpArtCache()
        toast("Added this bone's weight to the selected points")
    }

    private fun unbindSelectedPoints() {
        NativeEngine.pushUndo()
        NativeEngine.unbindSelectedPoints()
        canvas.invalidate(); canvas.bumpArtCache()
        toast("Automatic weights restored")
    }

    /**
     * Bone constraints panel: influence, target bone, angle limits and lock.
     * These are the parts of Moho's Bone Constraints dialog that work without
     * an IK solver; IK, stretch and dynamics still need the solver itself.
     */
    private fun showBoneSettings() {
        val layer = NativeEngine.activeLayer()
        val bone = NativeEngine.selectedBone()
        if (bone < 0 || bone >= NativeEngine.boneCount(layer)) {
            toast("Select a bone first")
            return
        }
        val info = NativeEngine.boneInfo(layer, bone).split("|")
        val name = info.getOrNull(0) ?: "Bone ${bone + 1}"
        val strength = info.getOrNull(2)?.toFloatOrNull() ?: 0.2f
        val target = info.getOrNull(4)?.toIntOrNull() ?: -1
        val minDeg = Math.toDegrees(
            (info.getOrNull(5)?.toFloatOrNull() ?: -3.14159265f).toDouble()).toInt()
        val maxDeg = Math.toDegrees(
            (info.getOrNull(6)?.toFloatOrNull() ?: 3.14159265f).toDouble()).toInt()
        val locked = (info.getOrNull(7) ?: "0") == "1"
        val boneSet = info.getOrNull(8)?.toIntOrNull() ?: 0
        val activeSet = Math.round(NativeEngine.layerChannelValue(layer,
            NativeEngine.CH_BONE_SET, canvas.frameIndex)).toInt()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@EditorActivity, 16), 0,
                Ui.dp(this@EditorActivity, 16), Ui.dp(this@EditorActivity, 8))
        }
        val strengthLabel = TextView(this).apply { text = "Influence ${(strength * 100).toInt()}" }
        box.addView(strengthLabel)
        val strengthSeek = SeekBar(this).apply {
            max = 100
            progress = (strength * 100).toInt().coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                    strengthLabel.text = "Influence $value"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        box.addView(strengthSeek)
        val controlBox = CheckBox(this).apply {
            text = "Control bone (no deformation)"
            isChecked = strength <= 0.001f
        }
        box.addView(controlBox)

        box.addView(TextView(this).apply { text = "Target bone (aim constraint)" })
        val targetNames = ArrayList<String>()
        val targetIds = ArrayList<Int>()
        targetNames.add("None"); targetIds.add(-1)
        for (i in 0 until NativeEngine.boneCount(layer)) {
            if (i == bone) continue
            targetNames.add(NativeEngine.boneInfo(layer, i).split("|").getOrNull(0)
                ?: "Bone ${i + 1}")
            targetIds.add(i)
        }
        val targetSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item, targetNames)
            setSelection(targetIds.indexOf(target).coerceAtLeast(0))
        }
        box.addView(targetSpinner)

        box.addView(TextView(this).apply { text = "Angle limits (degrees)" })
        val limits = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val minEdit = EditText(this).apply {
            setText("$minDeg")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            hint = "min"
        }
        val maxEdit = EditText(this).apply {
            setText("$maxDeg")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            hint = "max"
        }
        limits.addView(minEdit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        limits.addView(maxEdit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(limits)
        val labelBox = CheckBox(this).apply {
            text = "Show bone name in overlay"
            isChecked = (info.getOrNull(18) ?: "0") == "1"
        }
        box.addView(labelBox)
        val constraintsBox = CheckBox(this).apply {
            text = "Angle constraints enabled"
            isChecked = (info.getOrNull(17) ?: "1") == "1"
        }
        box.addView(constraintsBox)
        val lockBox = CheckBox(this).apply { text = "Lock bone"; isChecked = locked }
        box.addView(lockBox)
        val hidden = (info.getOrNull(9) ?: "0") == "1"
        val shy = (info.getOrNull(10) ?: "0") == "1"
        val color = info.getOrNull(11)?.toIntOrNull() ?: 0
        val hiddenBox = CheckBox(this).apply {
            text = "Hide bone (still deforms)"; isChecked = hidden
        }
        box.addView(hiddenBox)
        val shyBox = CheckBox(this).apply {
            text = "Shy bone (hidden and not pickable)"; isChecked = shy
        }
        box.addView(shyBox)
        var boneColor = color
        val colorButton = Button(this).apply {
            text = if (color == 0) "Bone colour: default" else "Bone colour"
            setOnClickListener {
                colorDialog("Bone colour") { picked ->
                    boneColor = picked
                    text = "Bone colour: set"
                }
            }
        }
        box.addView(colorButton)
        val ignoredBox = CheckBox(this).apply {
            text = "Ignore in IK (passed through, never keyed by IK)"
            isChecked = (info.getOrNull(12) ?: "0") == "1"
        }
        box.addView(ignoredBox)
        val fixedBox = CheckBox(this).apply {
            text = "Fixed angle (keeps rest world direction)"
            isChecked = (info.getOrNull(13) ?: "0") == "1"
        }
        box.addView(fixedBox)

        box.addView(TextView(this).apply { text = "Parent bone" })
        val parentBoneNames = ArrayList<String>()
        val parentBoneIds = ArrayList<Int>()
        parentBoneNames.add("None (root)"); parentBoneIds.add(-1)
        for (i in 0 until NativeEngine.boneCount(layer)) {
            if (i == bone) continue
            parentBoneNames.add(NativeEngine.boneInfo(layer, i).split("|")
                .getOrNull(0) ?: "Bone ${i + 1}")
            parentBoneIds.add(i)
        }
        val currentParentBone = info.getOrNull(1)?.toIntOrNull() ?: -1
        val parentBoneSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item, parentBoneNames)
            setSelection(parentBoneIds.indexOf(currentParentBone).coerceAtLeast(0))
        }
        box.addView(parentBoneSpinner)

        // Angle control: follow another bone's rotation, as Moho's joint
        // helper does (half the child angle, through an ignored helper bone).
        box.addView(TextView(this).apply { text = "Angle control bone" })
        val controlNames = ArrayList<String>()
        val controlIds = ArrayList<Int>()
        controlNames.add("None"); controlIds.add(-1)
        for (i in 0 until NativeEngine.boneCount(layer)) {
            if (i == bone) continue
            controlNames.add(NativeEngine.boneInfo(layer, i).split("|")
                .getOrNull(0) ?: "Bone ${i + 1}")
            controlIds.add(i)
        }
        val currentControl = info.getOrNull(14)?.toIntOrNull() ?: -1
        val controlSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item, controlNames)
            setSelection(controlIds.indexOf(currentControl).coerceAtLeast(0))
        }
        box.addView(controlSpinner)
        val controlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val controlScaleEdit = EditText(this).apply {
            hint = "scale (0.5, -1, ...)"
            setText("${info.getOrNull(15)?.toFloatOrNull() ?: 1.0f}")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val controlDelayEdit = EditText(this).apply {
            hint = "delay frames"
            setText("${info.getOrNull(16)?.toIntOrNull() ?: 0}")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        controlRow.addView(controlScaleEdit,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        controlRow.addView(controlDelayEdit,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(controlRow)

        // Position control: gain another bone's X/Y offsets (delay above).
        box.addView(TextView(this).apply { text = "Position control bone" })
        val posControlSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item, controlNames)
            setSelection(controlIds.indexOf(
                info.getOrNull(19)?.toIntOrNull() ?: -1).coerceAtLeast(0))
        }
        box.addView(posControlSpinner)
        val posScaleEdit = EditText(this).apply {
            hint = "pos scale"
            setText("${info.getOrNull(20)?.toFloatOrNull() ?: 1.0f}")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        box.addView(posScaleEdit)

        // Scale control: multiplied by another bone's scale change.
        box.addView(TextView(this).apply { text = "Scale control bone" })
        val scaleControlSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item, controlNames)
            setSelection(controlIds.indexOf(
                info.getOrNull(21)?.toIntOrNull() ?: -1).coerceAtLeast(0))
        }
        box.addView(scaleControlSpinner)
        val scaleScaleEdit = EditText(this).apply {
            hint = "scale scale"
            setText("${info.getOrNull(22)?.toFloatOrNull() ?: 1.0f}")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        box.addView(scaleScaleEdit)
        box.addView(TextView(this).apply {
            text = "Squash X/Y (turn-around: X 1 front -> 0.15 profile)"
        })
        val squashXEdit = EditText(this).apply {
            hint = "squash X"
            setText("${info.getOrNull(23)?.toFloatOrNull() ?: 1.0f}")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        box.addView(squashXEdit)
        val squashYEdit = EditText(this).apply {
            hint = "squash Y"
            setText("${info.getOrNull(24)?.toFloatOrNull() ?: 1.0f}")
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        box.addView(squashYEdit)

        box.addView(TextView(this).apply { text = "Vitruvian set of this bone" })
        val setNames = (0 until 8).map { "Set $it" }.toTypedArray()
        val setSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item, setNames)
            setSelection(boneSet.coerceIn(0, 7))
        }
        box.addView(setSpinner)
        box.addView(TextView(this).apply { text = "Active set of the layer" })
        val activeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item, setNames)
            setSelection(activeSet.coerceIn(0, 7))
        }
        box.addView(activeSpinner)

        AlertDialog.Builder(this).setTitle(name)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Apply") { _, _ ->
                NativeEngine.pushUndo()
                NativeEngine.setBoneStrength(layer, bone,
                    if (controlBox.isChecked) 0f else strengthSeek.progress / 100f)
                NativeEngine.setBoneTarget(layer, bone,
                    targetIds[targetSpinner.selectedItemPosition])
                val minA = Math.toRadians(
                    minEdit.text.toString().toFloatOrNull()?.toDouble() ?: -180.0).toFloat()
                val maxA = Math.toRadians(
                    maxEdit.text.toString().toFloatOrNull()?.toDouble() ?: 180.0).toFloat()
                NativeEngine.setBoneLimits(layer, bone, minA, maxA)
                NativeEngine.setBoneConstraints(layer, bone, constraintsBox.isChecked)
                NativeEngine.setBoneShowLabel(layer, bone, labelBox.isChecked)
                NativeEngine.setBoneLocked(layer, bone, lockBox.isChecked)
                NativeEngine.setBoneHidden(layer, bone, hiddenBox.isChecked)
                NativeEngine.setBoneShy(layer, bone, shyBox.isChecked)
                NativeEngine.setBoneColor(layer, bone, boneColor)
                NativeEngine.setBoneIgnoredByIk(layer, bone, ignoredBox.isChecked)
                NativeEngine.setBoneFixedAngle(layer, bone, fixedBox.isChecked)
                NativeEngine.setBoneAngleControl(layer, bone,
                    controlIds[controlSpinner.selectedItemPosition],
                    controlScaleEdit.text.toString().toFloatOrNull() ?: 1.0f,
                    controlDelayEdit.text.toString().toIntOrNull() ?: 0)
                NativeEngine.setBonePosScaleControl(layer, bone,
                    controlIds[posControlSpinner.selectedItemPosition],
                    posScaleEdit.text.toString().toFloatOrNull() ?: 1.0f,
                    controlIds[scaleControlSpinner.selectedItemPosition],
                    scaleScaleEdit.text.toString().toFloatOrNull() ?: 1.0f)
                val squashX = squashXEdit.text.toString().toFloatOrNull() ?: 1.0f
                val squashY = squashYEdit.text.toString().toFloatOrNull() ?: 1.0f
                NativeEngine.setBoneBaseValue(layer, bone, 4, squashX)
                NativeEngine.setBoneBaseValue(layer, bone, 5, squashY)
                if (canvas.autoKey) {
                    NativeEngine.setBoneChannelKey(layer, bone, 4, canvas.frameIndex, squashX)
                    NativeEngine.setBoneChannelKey(layer, bone, 5, canvas.frameIndex, squashY)
                }
                NativeEngine.setBoneSet(layer, bone, setSpinner.selectedItemPosition)
                NativeEngine.setBoneParent(layer, bone,
                    parentBoneIds[parentBoneSpinner.selectedItemPosition])
                val setValue = activeSpinner.selectedItemPosition.toFloat()
                if (canvas.autoKey ||
                    NativeEngine.layerChannelHasKeys(layer, NativeEngine.CH_BONE_SET)
                ) {
                    NativeEngine.setLayerChannelKey(layer, NativeEngine.CH_BONE_SET,
                        canvas.frameIndex, setValue)
                } else {
                    NativeEngine.setLayerBaseValue(layer, NativeEngine.CH_BONE_SET, setValue)
                }
                canvas.invalidate(); canvas.bumpArtCache()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun boneStrengthDialog() {
        val layer = NativeEngine.activeLayer()
        val bone = NativeEngine.selectedBone()
        if (bone < 0) { toast("Select a bone first"); return }
        val strength = NativeEngine.boneInfo(layer, bone).split("|")
            .getOrNull(2)?.toFloatOrNull() ?: 0.2f
        seekDialog("Bone influence", 0, 100, (strength * 100).toInt()) {
            NativeEngine.pushUndo()
            NativeEngine.setBoneStrength(layer, bone, it / 100f)
            canvas.invalidate(); canvas.bumpArtCache()
        }
    }

    /**
     * Spring parameters for secondary motion (hair, cloth, dangling parts).
     * The result is baked into angle keys, so nothing simulates during playback.
     */
    private fun boneDynamicsDialog() {
        val layer = NativeEngine.activeLayer()
        val bone = NativeEngine.selectedBone()
        if (bone < 0) { toast("Select a bone first"); return }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@EditorActivity, 16), 0,
                Ui.dp(this@EditorActivity, 16), Ui.dp(this@EditorActivity, 8))
        }
        val stiffLabel = TextView(this).apply { text = "Stiffness 30" }
        val stiffSeek = SeekBar(this).apply {
            max = 100; progress = 30
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                    stiffLabel.text = "Stiffness $value"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        val dampLabel = TextView(this).apply { text = "Damping 30" }
        val dampSeek = SeekBar(this).apply {
            max = 100; progress = 30
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                    dampLabel.text = "Damping $value"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        // Moho simulates angle, position and scale separately; each is baked
        // into its own channel so the others keep their hand-made keys.
        val channelNames = arrayOf("Angle", "Position X", "Position Y", "Scale")
        val channelSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item, channelNames)
        }
        box.addView(channelSpinner)
        box.addView(stiffLabel); box.addView(stiffSeek)
        box.addView(dampLabel); box.addView(dampSeek)
        AlertDialog.Builder(this).setTitle("Bone dynamics")
            .setView(box)
            .setPositiveButton("Bake") { _, _ ->
                NativeEngine.pushUndo()
                val count = NativeEngine.bakeBoneDynamicsChannel(layer, bone,
                    channelSpinner.selectedItemPosition,
                    stiffSeek.progress / 100f * 0.5f, dampSeek.progress)
                canvas.invalidate(); canvas.bumpArtCache(); renderTimeline()
                toast("Baked $count frames")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Picks how many bones the IK chain may use, then bakes the solution. */
    private fun ikChainDialog(layer: Int, bone: Int) {
        val labels = (1..6).map { "$it bone(s)" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("IK chain length")
            .setItems(labels) { _, which ->
                NativeEngine.pushUndo()
                val keyed = NativeEngine.solveIK(layer, bone, which + 1, canvas.frameIndex)
                canvas.invalidate(); canvas.bumpArtCache(); renderTimeline()
                toast(if (keyed > 0) "IK solved: $keyed bone(s) keyed"
                    else "IK could not improve this pose")
            }.show()
    }

    private fun boneSmartActionDialog() {
        val bone = NativeEngine.selectedBone()
        if (bone < 0) { toast("Select a bone first"); return }
        pickSmartAction(NativeEngine.activeLayer(), bone)
    }

    private fun deleteSelectedBone() {
        val layer = NativeEngine.activeLayer()
        val bone = NativeEngine.selectedBone()
        if (bone < 0) { toast("Select a bone first"); return }
        NativeEngine.pushUndo()
        NativeEngine.deleteBone(layer, bone)
        canvas.invalidate(); canvas.bumpArtCache(); renderLayers()
    }

    private fun clearSelectedBoneKeys() {
        val layer = NativeEngine.activeLayer()
        val bone = NativeEngine.selectedBone()
        if (bone < 0) { toast("Select a bone first"); return }
        NativeEngine.pushUndo()
        NativeEngine.removeBoneKeysAt(layer, bone, canvas.frameIndex)
        canvas.invalidate(); canvas.bumpArtCache()
    }

    private fun pickBone(layer: Int) {
        val count = NativeEngine.boneCount(layer)
        if (count == 0) {
            toast("Draw a bone with the Add Bone tool first")
            return
        }
        val names = (0 until count).map { i ->
            val info = NativeEngine.boneInfo(layer, i).split("|")
            (info.getOrNull(0) ?: "Bone ${i + 1}") +
                (if (info.getOrNull(1)?.toIntOrNull()?.let { it >= 0 } == true) " (child)" else "")
        }
        AlertDialog.Builder(this).setTitle("Select bone")
            .setItems(names.toTypedArray()) { _, which ->
                NativeEngine.selectBone(layer, which)
                canvas.invalidate(); canvas.bumpArtCache()
            }.show()
    }

    private fun switchChildNames(index: Int): List<String> {
        val names = ArrayList<String>()
        for (i in 0 until NativeEngine.layerCount()) {
            val info = NativeEngine.layerInfo(i).split("|")
            if ((info.getOrNull(3)?.toIntOrNull() ?: -1) != index) continue
            names.add(info.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "Layer ${i + 1}")
        }
        return names
    }

    /**
     * Turns a layer into a switch (Moho LT_SWITCH) or back. When it is a
     * switch, the dashboard offers a picker for the visible child; the choice
     * is keyed at the playhead when auto-key is on, exactly like a mouth swap.
     */
    private fun toggleSwitchLayer(index: Int, enabled: Boolean) {
        NativeEngine.pushUndo()
        NativeEngine.setSwitchLayer(index, enabled)
        canvas.invalidate(); canvas.bumpArtCache(); renderLayers(); renderTimeline()
        if (enabled) pickSwitchChild(index)
    }

    private fun pickSwitchChild(index: Int) {
        val names = switchChildNames(index)
        if (names.isEmpty()) {
            toast("Parent some layers under this switch first")
            return
        }
        AlertDialog.Builder(this).setTitle("Visible shape")
            .setItems(names.toTypedArray()) { _, which ->
                NativeEngine.pushUndo()
                if (canvas.autoKey ||
                    NativeEngine.layerChannelHasKeys(index, NativeEngine.CH_SWITCH)
                ) {
                    NativeEngine.setLayerChannelKey(index, NativeEngine.CH_SWITCH,
                        canvas.frameIndex, which.toFloat())
                } else {
                    NativeEngine.setLayerBaseValue(index, NativeEngine.CH_SWITCH, which.toFloat())
                }
                canvas.invalidate(); canvas.bumpArtCache(); renderLayers(); renderTimeline()
            }.show()
    }

    /**
     * Masking, in Moho's terms: a layer inside a group can be used as a mask
     * (add or subtract alpha), it can be invisible, and the group picks whether
     * its base alpha starts empty ("reveal all") or full ("hide all").
     */
    private fun showMaskDialog(index: Int) {
        val info = NativeEngine.layerInfo(index).split("|")
        val name = info.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "Layer ${index + 1}"
        val mode = info.getOrNull(6)?.toIntOrNull() ?: 0
        val invisible = (info.getOrNull(7) ?: "0") == "1"
        val expand = (info.getOrNull(8) ?: "0") == "1"
        val base = info.getOrNull(9)?.toIntOrNull() ?: -1
        val modeName = arrayOf("off", "add to mask", "subtract from mask")[mode.coerceIn(0, 2)]
        val baseName = arrayOf("off", "reveal all", "hide all")[(base + 1).coerceIn(0, 2)]
        val items = arrayOf(
            "Use as mask: $modeName",
            "Invisible mask: ${if (invisible) "on" else "off"}",
            "Expand by a pixel: ${if (expand) "on" else "off"}",
            "Group base alpha: $baseName"
        )
        AlertDialog.Builder(this).setTitle("Masking \u00B7 $name").setItems(items) { _, which ->
            NativeEngine.pushUndo()
            when (which) {
                0 -> NativeEngine.setLayerMask(index, (mode + 1) % 3)
                1 -> NativeEngine.setLayerMaskOptions(index, !invisible, expand)
                2 -> NativeEngine.setLayerMaskOptions(index, invisible, !expand)
                3 -> {
                    val next = if (base >= 1) -1 else base + 1
                    NativeEngine.setGroupMaskBase(index, next)
                }
            }
            canvas.invalidate(); canvas.bumpArtCache(); renderLayers(); showMaskDialog(index)
        }.show()
    }

    /**
     * Full layer settings, the equivalent of Moho's Layer Settings dialog:
     * general properties, transform, masking and switch options in one panel,
     * applied together (one undo step) instead of a chain of menus.
     */
    private fun showLayerSettings(index: Int) {
        if (index < 0 || index >= NativeEngine.layerCount()) return
        val info = NativeEngine.layerInfo(index).split("|")
        val name = info.getOrNull(0)?.takeIf { it.isNotBlank() } ?: "Layer ${index + 1}"
        val visible = (info.getOrNull(1) ?: "1") == "1"
        val parent = info.getOrNull(3)?.toIntOrNull() ?: -1
        val locked = (info.getOrNull(4) ?: "0") == "1"
        val opacity = ((info.getOrNull(2)?.toFloatOrNull() ?: 1f) * 100).toInt()
        val maskMode = info.getOrNull(6)?.toIntOrNull() ?: 0
        val maskInvisible = (info.getOrNull(7) ?: "0") == "1"
        val maskExpand = (info.getOrNull(8) ?: "0") == "1"
        val maskBase = info.getOrNull(9)?.toIntOrNull() ?: -1
        val isSwitch = (info.getOrNull(10) ?: "0") == "1"
        val boneCount = info.getOrNull(11)?.toIntOrNull() ?: 0
        val flips = (info.getOrNull(12) ?: "0,0").split(",")
        val blur = ((info.getOrNull(13)?.toFloatOrNull() ?: 0f) * 1000).toInt()
        val smear = info.getOrNull(14)?.toIntOrNull() ?: 0
        val shadow = (info.getOrNull(16) ?: "0,0,0").split(",")
        val shadowX = shadow.getOrNull(0)?.toFloatOrNull() ?: 0f
        val shadowY = shadow.getOrNull(1)?.toFloatOrNull() ?: 0f
        val shadowOpacity = shadow.getOrNull(2)?.toFloatOrNull() ?: 0f
        val children = switchChildNames(index)

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@EditorActivity, 16), 0,
                Ui.dp(this@EditorActivity, 16), Ui.dp(this@EditorActivity, 8))
        }
        fun header(text: String) {
            box.addView(TextView(this).apply {
                this.text = text
                textSize = 10f
                setTextColor(Color.parseColor("#FFFF6D00"))
                setPadding(0, Ui.dp(this@EditorActivity, 12), 0,
                    Ui.dp(this@EditorActivity, 2))
            })
        }
        fun slider(text: (Int) -> String, maxValue: Int, startValue: Int): SeekBar {
            val label = TextView(this).apply { this.text = text(startValue) }
            box.addView(label)
            return SeekBar(this).apply {
                max = maxValue
                progress = startValue.coerceIn(0, maxValue)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                        label.text = text(value)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }.also { box.addView(it) }
        }

        fun check(text: String, checked: Boolean): CheckBox =
            CheckBox(this).apply {
                this.text = text
                isChecked = checked
                textSize = 12f
                box.addView(this)
            }

        header("General")
        val nameEdit = EditText(this).apply {
            hint = "Layer name"
            setText(name)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        box.addView(nameEdit)
        val visibleBox = check("Visible", visible)
        val lockedBox = check("Locked", locked)

        val parentNames = ArrayList<String>()
        val parentIds = ArrayList<Int>()
        parentNames.add("None (root)"); parentIds.add(-1)
        for (i in 0 until NativeEngine.layerCount()) {
            if (i == index) continue
            parentNames.add(NativeEngine.layerInfo(i).split("|").getOrNull(0)
                ?.takeIf { it.isNotBlank() } ?: "Layer ${i + 1}")
            parentIds.add(i)
        }
        box.addView(TextView(this).apply { text = "Parent" })
        val parentSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item, parentNames)
            setSelection(parentIds.indexOf(parent).coerceAtLeast(0))
        }
        box.addView(parentSpinner)

        header("Transform")
        val opacityLabel = TextView(this).apply { text = "Opacity $opacity%" }
        box.addView(opacityLabel)
        val opacitySeek = SeekBar(this).apply {
            max = 100
            progress = opacity
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                    opacityLabel.text = "Opacity $value%"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        box.addView(opacitySeek)
        val flipHBox = check("Flip horizontal", flips.getOrNull(0) == "1")
        val flipVBox = check("Flip vertical", flips.getOrNull(1) == "1")
        val squashXSeek = slider({ "Squash X ${(it - 100) / 100f}" }, 200,
            (NativeEngine.layerChannelValue(index, NativeEngine.CH_SCALE_X,
                canvas.frameIndex) * 100).toInt())
        val squashYSeek = slider({ "Squash Y ${(it - 100) / 100f}" }, 200,
            (NativeEngine.layerChannelValue(index, NativeEngine.CH_SCALE_Y,
                canvas.frameIndex) * 100).toInt())

        header("Effects")
        val blurLabel = TextView(this).apply { text = "Blur $blur" }
        box.addView(blurLabel)
        val blurSeek = SeekBar(this).apply {
            max = 100
            progress = blur.coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                    blurLabel.text = "Blur $value"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        box.addView(blurSeek)
        val smearLabel = TextView(this).apply { text = "Motion smear: $smear frame(s)" }
        box.addView(smearLabel)
        val smearSeek = SeekBar(this).apply {
            max = 12
            progress = smear.coerceIn(0, 12)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                    smearLabel.text = "Motion smear: $value frame(s)"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        box.addView(smearSeek)
        val shadowOpacitySeek = slider({ "Shadow opacity $it%" }, 100,
            (shadowOpacity * 100).toInt())
        val shadowXSeek = slider({ "Shadow X ${(it - 50) / 1000f}" }, 100,
            (shadowX * 1000f + 50f).toInt())
        val shadowYSeek = slider({ "Shadow Y ${(it - 50) / 1000f}" }, 100,
            (shadowY * 1000f + 50f).toInt())

        header("Masking")
        box.addView(TextView(this).apply { text = "Use this layer as a mask" })
        val maskSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Off", "Add to mask", "Subtract from mask"))
            setSelection(maskMode.coerceIn(0, 2))
        }
        box.addView(maskSpinner)
        val maskInvisibleBox = check("Invisible mask", maskInvisible)
        val maskExpandBox = check("Expand by a pixel", maskExpand)
        box.addView(TextView(this).apply { text = "Group base alpha" })
        val maskBaseSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Off", "Reveal all", "Hide all"))
            setSelection((maskBase + 1).coerceIn(0, 2))
        }
        box.addView(maskBaseSpinner)

        header("Switch")
        val switchBox = check("Switch layer", isSwitch)
        val shapeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@EditorActivity,
                android.R.layout.simple_spinner_dropdown_item,
                if (children.isEmpty()) arrayOf("No children") else children.toTypedArray())
            val active = NativeEngine.layerChannelValue(index,
                NativeEngine.CH_SWITCH, canvas.frameIndex).toInt()
            setSelection(active.coerceIn(0, (children.size - 1).coerceAtLeast(0)))
            isEnabled = children.isNotEmpty()
        }
        box.addView(shapeSpinner)

        header("Bones")
        box.addView(TextView(this).apply {
            text = if (boneCount == 0) "No bones. Use the Bone page to add them."
            else "$boneCount bone(s). Use the Bone page to pose, bind or key them."
            textSize = 12f
        })

        AlertDialog.Builder(this)
            .setTitle(name)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Apply") { _, _ ->
                NativeEngine.pushUndo()
                NativeEngine.renameLayer(index,
                    nameEdit.text.toString().ifBlank { "Layer ${index + 1}" })
                NativeEngine.setLayerVisible(index, visibleBox.isChecked)
                NativeEngine.setLayerLocked(index, lockedBox.isChecked)
                NativeEngine.setLayerOpacity(index, opacitySeek.progress / 100f)
                NativeEngine.setLayerParent(index, parentIds[parentSpinner.selectedItemPosition])
                NativeEngine.setLayerFlip(index, flipHBox.isChecked, flipVBox.isChecked)
                NativeEngine.setLayerBlur(index, blurSeek.progress / 1000f)
                NativeEngine.setLayerSmear(index, smearSeek.progress)
                NativeEngine.setLayerShadow(index,
                    (shadowXSeek.progress - 50) / 1000f,
                    (shadowYSeek.progress - 50) / 1000f,
                    shadowOpacitySeek.progress / 100f)
                NativeEngine.setLayerMask(index, maskSpinner.selectedItemPosition)
                NativeEngine.setLayerMaskOptions(index, maskInvisibleBox.isChecked,
                    maskExpandBox.isChecked)
                NativeEngine.setGroupMaskBase(index, maskBaseSpinner.selectedItemPosition - 1)
                NativeEngine.setSwitchLayer(index, switchBox.isChecked)
                val squashX = (squashXSeek.progress - 100) / 100f
                val squashY = (squashYSeek.progress - 100) / 100f
                if (canvas.autoKey ||
                    NativeEngine.layerChannelHasKeys(index, NativeEngine.CH_SCALE_X)) {
                    NativeEngine.setLayerChannelKey(index, NativeEngine.CH_SCALE_X,
                        canvas.frameIndex, squashX)
                } else {
                    NativeEngine.setLayerBaseValue(index, NativeEngine.CH_SCALE_X, squashX)
                }
                if (canvas.autoKey ||
                    NativeEngine.layerChannelHasKeys(index, NativeEngine.CH_SCALE_Y)) {
                    NativeEngine.setLayerChannelKey(index, NativeEngine.CH_SCALE_Y,
                        canvas.frameIndex, squashY)
                } else {
                    NativeEngine.setLayerBaseValue(index, NativeEngine.CH_SCALE_Y, squashY)
                }
                if (switchBox.isChecked && children.isNotEmpty()) {
                    val shape = shapeSpinner.selectedItemPosition.toFloat()
                    if (canvas.autoKey ||
                        NativeEngine.layerChannelHasKeys(index, NativeEngine.CH_SWITCH)
                    ) {
                        NativeEngine.setLayerChannelKey(index, NativeEngine.CH_SWITCH,
                            canvas.frameIndex, shape)
                    } else {
                        NativeEngine.setLayerBaseValue(index, NativeEngine.CH_SWITCH, shape)
                    }
                }
                canvas.invalidate(); canvas.bumpArtCache()
                renderLayers(); renderTimeline(); renderTracks()
            }
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Delete") { _, _ ->
                NativeEngine.pushUndo()
                NativeEngine.deleteLayer(index)
                canvas.invalidate(); canvas.bumpArtCache(); renderLayers(); renderTimeline()
            }
            .show()
    }

    /** Choose a parent layer; transforms and opacity then inherit from it. */
    private fun showParentPicker(index: Int) {
        val names = ArrayList<String>()
        val ids = ArrayList<Int>()
        names.add("None (root)")
        ids.add(-1)
        for (i in 0 until NativeEngine.layerCount()) {
            if (i == index) continue
            val n = NativeEngine.layerInfo(i).split("|").getOrNull(0)
                ?.takeIf { it.isNotBlank() } ?: "Layer ${i + 1}"
            names.add(n)
            ids.add(i)
        }
        AlertDialog.Builder(this).setTitle("Parent layer")
            .setItems(names.toTypedArray()) { _, which ->
                NativeEngine.pushUndo()
                NativeEngine.setLayerParent(index, ids[which])
                canvas.invalidate(); canvas.bumpArtCache(); renderLayers(); renderTimeline()
            }
            .show()
    }

    private fun layerHasChildren(id: Int): Boolean {
        for (i in 0 until NativeEngine.layerCount()) {
            val parent = NativeEngine.layerInfo(i).split("|").getOrNull(3)?.toIntOrNull() ?: -1
            if (parent == id) return true
        }
        return false
    }

    /**
     * The kinds Moho offers when creating a layer. Our layers are one struct
     * whose behaviour comes from what you put in them (children, bones, switch
     * flag), so this menu sets up the intended kind instead of hiding it.
     */
    private fun showAddLayerMenu() {
        val items = arrayOf("Vector layer", "Group", "Switch layer", "Bone layer",
            "Particle layer")
        AlertDialog.Builder(this).setTitle("New layer").setItems(items) { _, which ->
            NativeEngine.pushUndo()
            val id = NativeEngine.addLayer()
            when (which) {
                1 -> NativeEngine.renameLayer(id, "Group ${id + 1}")
                2 -> {
                    NativeEngine.renameLayer(id, "Switch ${id + 1}")
                    NativeEngine.setSwitchLayer(id, true)
                }
                3 -> {
                    NativeEngine.renameLayer(id, "Bone ${id + 1}")
                    // A bone layer is useful only with bones, so go straight to
                    // the Add Bone tool.
                    selectTool(CanvasView.Tool.BONE_ADD)
                }
                4 -> {
                    NativeEngine.renameLayer(id, "Particles ${id + 1}")
                    NativeEngine.setParticleLayer(id, true)
                }
                else -> NativeEngine.renameLayer(id, "Layer ${id + 1}")
            }
            canvas.invalidate(); canvas.bumpArtCache(); renderLayers(); renderTimeline()
        }.show()
    }

    /** Nesting depth from parent links, for indenting the Layers dock. */
    private fun layerDepth(id: Int): Int {
        var depth = 0
        var cur = NativeEngine.layerInfo(id).split("|").getOrNull(3)?.toIntOrNull() ?: -1
        var guard = 0
        while (cur >= 0 && guard++ < NativeEngine.layerCount()) {
            depth++
            cur = NativeEngine.layerInfo(cur).split("|").getOrNull(3)?.toIntOrNull() ?: -1
        }
        return depth
    }

    private fun renameLayerDialog(index: Int, current: String) {
        val edit = EditText(this).apply { setText(current) }
        AlertDialog.Builder(this).setTitle("Rename layer")
            .setView(edit)
            .setPositiveButton("OK") { _, _ ->
                NativeEngine.pushUndo()
                NativeEngine.renameLayer(index, edit.text.toString())
                renderLayers()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Undo/redo restore the whole document, so every view has to refresh. */
    private fun undo() {
        NativeEngine.undo()
        afterHistory()
    }

    private fun redo() {
        NativeEngine.redo()
        afterHistory()
    }

    private fun afterHistory() {
        canvas.frameIndex = NativeEngine.currentFrame()
        // Path ids may have shifted with the restored document, so drop any
        // selection that points into the old state.
        NativeEngine.vectorClearSelection()
        canvas.invalidate(); canvas.bumpArtCache()
        renderLayers(); renderTimeline(); renderTracks(); updateTime()
    }

    private fun updateTime() {
        val seconds = (canvas.frameIndex * 1000L / fps.coerceAtLeast(1)) / 1000.0
        timeView.text = String.format("%02d:%05.2f", seconds.toLong() / 60, seconds % 60)
    }

    private fun showExportMenu() {
        val items = arrayOf(
            "Save project",
            "Export MP4 video (H.264)",
            "Export PNG frames (ZIP)",
            "Export SVG frames (ZIP)",
            "Export animated SVG",
            "Share last export"
        )
        AlertDialog.Builder(this).setTitle("Export").setItems(items) { _, which ->
            when (which) {
                0 -> share(saveProject(), "application/octet-stream")
                1 -> chooseVideoSize()
                2 -> exportPngFrames()
                3 -> {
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
                4 -> {
                    val svg = File(Paths.exports(this), "mantis_animation_${System.currentTimeMillis()}.svg")
                    svg.writeText(NativeEngine.animatedSvg())
                    share(svg, "image/svg+xml")
                }
                5 -> {
                    val last = Paths.exports(this).listFiles()?.maxByOrNull { it.lastModified() }
                    if (last != null) share(last, "*/*") else toast("No export yet")
                }
            }
        }.show()
    }

    /**
     * Lossless frame export: renders every frame at project resolution (text
     * included) and zips the PNGs. The native render runs on the UI thread;
     * the PNG encoding happens on this thread, one frame at a time so only one
     * bitmap is alive at once.
     */
    private fun exportPngFrames() {
        val count = NativeEngine.frameCount()
        if (count <= 0) { toast("Nothing to export"); return }
        val pw = NativeEngine.projectWidth()
        val ph = NativeEngine.projectHeight()
        val out = File(Paths.exports(this), "mantis_png_${System.currentTimeMillis()}.zip")
        val dialog = AlertDialog.Builder(this)
            .setTitle("Rendering PNG frames")
            .setMessage("0 / $count")
            .setCancelable(false)
            .create()
        dialog.show()
        Thread {
            try {
                ZipOutputStream(FileOutputStream(out)).use { zip ->
                    for (i in 0 until count) {
                        val bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
                        val latch = java.util.concurrent.CountDownLatch(1)
                        runOnUiThread {
                            try {
                                NativeEngine.renderClean(bmp, i)
                                FrameText.draw(Canvas(bmp),
                                    FrameText.parse(NativeEngine.frameTexts(i)), i,
                                    Matrix().apply { setScale(pw.toFloat(), ph.toFloat()) },
                                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                        style = Paint.Style.FILL
                                        typeface = android.graphics.Typeface.DEFAULT
                                    })
                            } finally {
                                latch.countDown()
                            }
                        }
                        latch.await()
                        zip.putNextEntry(ZipEntry(String.format("frame_%03d.png", i)))
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, zip)
                        zip.closeEntry()
                        bmp.recycle()
                        val done = i + 1
                        runOnUiThread { dialog.setMessage("$done / $count") }
                    }
                }
                runOnUiThread {
                    dialog.dismiss()
                    share(out, "application/zip")
                }
            } catch (t: Throwable) {
                out.delete()
                runOnUiThread {
                    dialog.dismiss()
                    toast("PNG export failed: ${t.message}")
                }
            }
        }.start()
    }

    /** Video size options; the project's own canvas is always the first choice. */
    private fun chooseVideoSize() {
        val pw = NativeEngine.projectWidth()
        val ph = NativeEngine.projectHeight()
        val labels = arrayOf(
            "Project size (${pw}\u00D7${ph})",
            "720p (1280\u00D7720)",
            "1080p (1920\u00D71080)",
            "Square 720 (720\u00D7720)"
        )
        AlertDialog.Builder(this).setTitle("Export MP4").setItems(labels) { _, which ->
            val size = when (which) {
                0 -> pw to ph
                1 -> 1280 to 720
                2 -> 1920 to 1080
                else -> 720 to 720
            }
            exportVideo(size.first, size.second)
        }.show()
    }

    /**
     * Renders every frame off the UI thread and muxes them into an MP4, then
     * offers it to the share sheet. Playback is stopped first so the frame the
     * encoder asks for is the frame the engine draws.
     */
    private fun exportVideo(width: Int, height: Int) {
        val count = NativeEngine.frameCount()
        if (count <= 0) {
            toast("Nothing to export")
            return
        }
        if (playing) togglePlay()
        // Resolve the soundtrack path before encoding so the muxer can add it.
        prepareAudio()
        val out = File(Paths.exports(this), "mantis_${System.currentTimeMillis()}.mp4")
        val dialog = AlertDialog.Builder(this)
            .setTitle("Rendering video")
            .setMessage("0 / $count frames")
            .setCancelable(false)
            .create()
        dialog.show()
        val rate = fps
        // One paint for the whole export; FrameText only changes its colour
        // and size per text item.
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            typeface = android.graphics.Typeface.DEFAULT
        }
        Thread {
            val result = VideoExporter.export(
                out, width, height, rate, count,
                frameRenderer = { bmp, index ->
                    NativeEngine.renderClean(bmp, index)
                    // Text is drawn by Android on top of the native frame so
                    // the exported video matches the canvas.
                    val base = Matrix().apply {
                        setScale(bmp.width.toFloat(), bmp.height.toFloat())
                    }
                    FrameText.draw(Canvas(bmp), FrameText.parse(NativeEngine.frameTexts(index)),
                        index, base, textPaint)
                },
                onProgress = { done ->
                    runOnUiThread { dialog.setMessage("$done / $count frames") }
                },
                // Include the imported soundtrack when there is one, like
                // Moho's "include audio" export.
                audioFile = audioFile
            )
            runOnUiThread {
                dialog.dismiss()
                if (result.ok) {
                    toast("Saved ${out.name}")
                    share(out, "video/mp4")
                } else {
                    // Never leave a truncated MP4 behind pretending to be an export.
                    out.delete()
                    toast("Video export failed: ${result.message}")
                }
            }
        }.start()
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
        fps = newFps.coerceIn(1, 40)
        while (NativeEngine.frameCount() < target) NativeEngine.addFrame()
        renderTimeline(); renderTracks()
        startActivity(Intent(this, AddonsActivity::class.java).putExtra("prompt", prompt))
    }

    override fun onResume() {
        super.onResume()
        if (!::canvas.isInitialized) return
        // MCP clients can edit the document while the editor is in the back
        // stack, and the engine is the truth: re-read the playhead and views.
        McpHost.editorRefresh = { syncFromEngine() }
        syncFromEngine()
    }

    override fun onPause() {
        super.onPause()
        McpHost.editorRefresh = null
    }

    /** Pulls the playhead back from the engine and repaints every panel. */
    private fun syncFromEngine() {
        val count = NativeEngine.frameCount().coerceAtLeast(1)
        canvas.frameIndex = NativeEngine.currentFrame().coerceIn(0, count - 1)
        NativeEngine.selectFrame(canvas.frameIndex)
        canvas.invalidate(); canvas.bumpArtCache()
        renderLayers(); renderTimeline(); renderTracks(); updateTime()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        releaseAudio()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
