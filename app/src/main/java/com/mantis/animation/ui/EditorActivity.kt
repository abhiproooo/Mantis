package com.mantis.animation.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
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
    private lateinit var toolPanel: LinearLayout
    private lateinit var timeView: TextView
    private lateinit var playIcon: IconButton
    private var name: String = "Untitled"
    private var fps: Int = 12
    private var playing = false
    private val handler = Handler(Looper.getMainLooper())
    private val toolButtons = mutableMapOf<CanvasView.Tool, IconButton>()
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

        val top = Ui.row(this).apply {
            setBackgroundColor(Color.parseColor("#FF1A1A1A"))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@EditorActivity, 56))
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(icon(IconButton.Icon.CLOSE) { finish() })
        top.addView(icon(IconButton.Icon.DIAMOND) { toast("Premium tools are not required in Mantis") })
        val title = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        title.addView(icon(IconButton.Icon.CANVAS) {}, LinearLayout.LayoutParams(
            Ui.dp(this@EditorActivity, 28), Ui.dp(this@EditorActivity, 28)))
        title.addView(TextView(this).apply { text = "Classic"; textSize = 11f; setTextColor(Color.WHITE) })
        top.addView(title)
        top.addView(icon(IconButton.Icon.SHARE) { showExportMenu() })
        top.addView(icon(IconButton.Icon.MORE) { showMoreMenu() })
        root.addView(top)

        val palette = Ui.row(this).apply {
            background = Ui.rounded(this@EditorActivity, Color.parseColor("#FF2C2C2C"), 14)
            setPadding(Ui.dp(this@EditorActivity, 6), Ui.dp(this@EditorActivity, 4),
                Ui.dp(this@EditorActivity, 6), Ui.dp(this@EditorActivity, 4))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this@EditorActivity, 52))
                .apply { setMargins(Ui.dp(this@EditorActivity, 12), Ui.dp(this@EditorActivity, 8), 0, 0) }
            gravity = Gravity.CENTER_VERTICAL
        }
        palette.addView(icon(IconButton.Icon.HANDLE) {})
        addTool(palette, IconButton.Icon.BRUSH, CanvasView.Tool.BRUSH)
        addTool(palette, IconButton.Icon.ERASER, CanvasView.Tool.ERASER)
        addTool(palette, IconButton.Icon.LASSO, CanvasView.Tool.LASSO)
        addTool(palette, IconButton.Icon.FILL, CanvasView.Tool.FILL)
        addTool(palette, IconButton.Icon.TEXT, CanvasView.Tool.TEXT)
        palette.addView(icon(IconButton.Icon.MORE) { showMoreTools() })
        root.addView(HorizontalScrollView(this).apply { addView(palette) })

        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(Color.parseColor("#FF212121"))
        }
        canvas = CanvasView(this).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            aspect = canvasAspect
            frameIndex = NativeEngine.currentFrame()
            onCommit = { renderTimeline(); renderTracks() }
            onSelectionChanged = { renderToolPanel() }
        }
        stage.addView(canvas)
        toolPanel = Ui.column(this).apply {
            layoutParams = FrameLayout.LayoutParams(Ui.dp(this@EditorActivity, 76),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.TOP).apply {
                setMargins(0, Ui.dp(this@EditorActivity, 16), Ui.dp(this@EditorActivity, 10), 0)
            }
            background = Ui.rounded(this@EditorActivity, Color.parseColor("#E62C2C2C"), 14)
            setPadding(Ui.dp(this@EditorActivity, 4), Ui.dp(this@EditorActivity, 8),
                Ui.dp(this@EditorActivity, 4), Ui.dp(this@EditorActivity, 8))
        }
        stage.addView(toolPanel)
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
        actions.addView(iconLabel("Undo", IconButton.Icon.UNDO) { canvas.undo() })
        actions.addView(iconLabel("Redo", IconButton.Icon.REDO) { toast("Redo is not implemented yet") })
        actions.addView(iconLabel("Copy", IconButton.Icon.COPY) { canvas.copySelected(); toast("Copied") })
        actions.addView(iconLabel("Paste", IconButton.Icon.PASTE) { canvas.pasteSelected() })
        actions.addView(iconLabel("Image/Video", IconButton.Icon.IMAGE) { toast("Media import arrives in a later phase") })
        actions.addView(iconLabel("Select", IconButton.Icon.SELECT) { selectTool(CanvasView.Tool.LASSO) })
        root.addView(HorizontalScrollView(this).apply { addView(actions) })

        setContentView(root)
        selectTool(CanvasView.Tool.BRUSH)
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

    private fun addTool(parent: LinearLayout, iconType: IconButton.Icon, tool: CanvasView.Tool) {
        val b = icon(iconType, tool == CanvasView.Tool.BRUSH) { selectTool(tool) }
        toolButtons[tool] = b
        parent.addView(b)
    }

    private fun iconLabel(label: String, iconType: IconButton.Icon, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@EditorActivity, 68), ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(icon(iconType) { onClick() }, LinearLayout.LayoutParams(
                Ui.dp(this@EditorActivity, 40), Ui.dp(this@EditorActivity, 40)))
            addView(TextView(this@EditorActivity).apply {
                text = label; textSize = 10f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            })
        }

    private fun drawerItem(label: String, iconType: IconButton.Icon, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@EditorActivity, 68), Ui.dp(this@EditorActivity, 66))
            addView(icon(iconType) { onClick() }, LinearLayout.LayoutParams(
                Ui.dp(this@EditorActivity, 38), Ui.dp(this@EditorActivity, 38)))
            addView(TextView(this@EditorActivity).apply {
                text = label; textSize = 10f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            })
        }

    private fun selectTool(tool: CanvasView.Tool) {
        canvas.tool = tool
        toolButtons.forEach { (t, b) -> b.active = (t == tool) }
        renderToolPanel()
        toast("tool selected")
    }

    private fun renderToolPanel() {
        toolPanel.removeAllViews()
        toolPanel.addView(icon(IconButton.Icon.HANDLE) {}, LinearLayout.LayoutParams(
            Ui.dp(this@EditorActivity, 40), Ui.dp(this@EditorActivity, 30)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        fun add(label: String, type: IconButton.Icon, action: () -> Unit) =
            toolPanel.addView(drawerItem(label, type, action))
        when (canvas.tool) {
            CanvasView.Tool.BRUSH -> {
                add("Brush", IconButton.Icon.BRUSH) { pickBrush() }
                add("Size", IconButton.Icon.SIZE) { seekDialog("Brush size", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
                add("Color", IconButton.Icon.COLOR) { colorDialog() }
                add("Ruler", IconButton.Icon.RULER) { canvas.applyRuler(!canvas.ruler); toast("Ruler ${if (canvas.ruler) "on" else "off"}") }
            }
            CanvasView.Tool.ERASER -> {
                add("Brush", IconButton.Icon.BRUSH) { pickBrush() }
                add("Size", IconButton.Icon.SIZE) { seekDialog("Eraser size", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
                add("Alpha", IconButton.Icon.ALPHA) { seekDialog("Alpha", 0, 255, canvas.alpha) { canvas.alpha = it } }
                add("Ruler", IconButton.Icon.RULER) { canvas.applyRuler(!canvas.ruler) }
            }
            CanvasView.Tool.LASSO -> {
                add("Select", IconButton.Icon.SELECT) { toast("Tap a shape to select, drag to move") }
                add("Move +", IconButton.Icon.MOVE) { canvas.moveSelected(0.02f, 0f) }
                add("Move -", IconButton.Icon.MOVE) { canvas.moveSelected(-0.02f, 0f) }
                add("Delete", IconButton.Icon.DELETE) { canvas.deleteSelected() }
            }
            CanvasView.Tool.FILL -> {
                add("Color", IconButton.Icon.COLOR) { colorDialog() }
                add("Fill", IconButton.Icon.FILL) { toast("Fill applies on canvas tap") }
            }
            CanvasView.Tool.TEXT -> {
                add("Add", IconButton.Icon.PLUS_CIRCLE) {
                    val edit = android.widget.EditText(this).apply { setText(canvas.textValue) }
                    AlertDialog.Builder(this).setTitle("Text").setView(edit)
                        .setPositiveButton("OK") { _, _ -> canvas.textValue = edit.text.toString() }.show()
                }
                add("Font", IconButton.Icon.FONT) { pickFont() }
                add("Size", IconButton.Icon.SIZE) { seekDialog("Text size", 2, 30, (canvas.textSize * 100).toInt()) { canvas.textSize = it / 100f } }
                add("Color", IconButton.Icon.COLOR) { colorDialog() }
            }
            CanvasView.Tool.VECTOR_LINE, CanvasView.Tool.VECTOR_RECT,
            CanvasView.Tool.VECTOR_ELLIPSE, CanvasView.Tool.VECTOR_TRIANGLE,
            CanvasView.Tool.VECTOR_DIAMOND -> {
                add("Size", IconButton.Icon.SIZE) { seekDialog("Line width", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
                add("Fill", IconButton.Icon.FILL) { canvas.autoFill = !canvas.autoFill; toast("Auto fill ${if (canvas.autoFill) "on" else "off"}") }
                add("Stroke", IconButton.Icon.BRUSH) { canvas.autoOutline = !canvas.autoOutline; toast("Auto outline ${if (canvas.autoOutline) "on" else "off"}") }
                add("Color", IconButton.Icon.COLOR) { colorDialog() }
                add("To Fill", IconButton.Icon.FILL) { canvas.applySelectedStyle(true, false) }
                add("To Outline", IconButton.Icon.BRUSH) { canvas.applySelectedStyle(false, true) }
            }
            CanvasView.Tool.FREEHAND, CanvasView.Tool.BLOB_BRUSH -> {
                add("Simplify", IconButton.Icon.THRESHOLD) { seekDialog("Point reduction", 0, 100, canvas.simplifyValue) { canvas.simplifyValue = it } }
                add("Sharp", IconButton.Icon.HANDLE) { canvas.sharpCorners = !canvas.sharpCorners; toast("Sharp corners ${if (canvas.sharpCorners) "on" else "off"}") }
                add("Fill", IconButton.Icon.FILL) { canvas.autoFill = !canvas.autoFill; toast("Auto fill ${if (canvas.autoFill) "on" else "off"}") }
                add("Color", IconButton.Icon.COLOR) { colorDialog() }
            }
            CanvasView.Tool.INSERT_POINT, CanvasView.Tool.CURVE -> {
                add("Peak", IconButton.Icon.HANDLE) { canvas.vectorCurvature = 0; toast("Curvature: peak") }
                add("Smooth", IconButton.Icon.HANDLE) { canvas.vectorCurvature = 1; toast("Curvature: smooth") }
                add("Finish", IconButton.Icon.PLUS_CIRCLE) { canvas.finishVectorPath(false) }
                add("Close", IconButton.Icon.PLUS_CIRCLE) { canvas.finishVectorPath(true) }
                add("Cancel", IconButton.Icon.DELETE) { canvas.cancelVectorPath() }
            }
            CanvasView.Tool.SELECT_POINT, CanvasView.Tool.TRANSFORM_POINTS -> {
                add("Connect", IconButton.Icon.SELECT) { canvas.selectConnectedPoints() }
                add("Scale+", IconButton.Icon.SIZE) { NativeEngine.vectorScaleSelected(1.1f); canvas.invalidate() }
                add("Scale-", IconButton.Icon.SIZE) { NativeEngine.vectorScaleSelected(0.9f); canvas.invalidate() }
                add("Rotate", IconButton.Icon.MOVE) { NativeEngine.vectorRotateSelected(15f); canvas.invalidate() }
                add("Width", IconButton.Icon.SIZE) { seekDialog("Point width", 1, 100, canvas.brushSize.toInt()) { canvas.applySelectedPointWidth(it / 1000f) } }
                add("Color", IconButton.Icon.COLOR) { colorDialog { canvas.applySelectedPointColor(it) } }
                add("Hide", IconButton.Icon.HANDLE) { canvas.hideSelectedPoints() }
                add("Show", IconButton.Icon.HANDLE) { canvas.showAllPoints() }
                add("Delete", IconButton.Icon.DELETE) { canvas.deleteSelectedPoints() }
                add("Split", IconButton.Icon.HANDLE) { canvas.splitSelectedSegment() }
                add("Round", IconButton.Icon.HANDLE) { seekDialog("Round radius", 1, 50, 8) { canvas.roundSelectedCorners(it / 1000f) } }
                add("Merge", IconButton.Icon.PLUS_CIRCLE) { canvas.mergeSelectedPaths() }
                add("Clear", IconButton.Icon.DELETE) { NativeEngine.vectorClearSelection(); canvas.invalidate() }
            }
            CanvasView.Tool.CURVATURE -> {
                add("Peak", IconButton.Icon.HANDLE) { applyCurvature(0) }
                add("Smooth", IconButton.Icon.HANDLE) { applyCurvature(1) }
                add("Correct", IconButton.Icon.SELECT) { applyCurvature(1) }
                add("Clear", IconButton.Icon.DELETE) { NativeEngine.vectorClearSelection(); canvas.invalidate() }
            }
            CanvasView.Tool.ERASE_EDGE -> {
                add("Size", IconButton.Icon.SIZE) { seekDialog("Erase radius", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
            }
            CanvasView.Tool.PAINT_BUCKET -> {
                add("Fill", IconButton.Icon.FILL) { canvas.creationMode = 0; toast("Paint mode: fill") }
                add("Stroke", IconButton.Icon.BRUSH) { canvas.creationMode = 1; toast("Paint mode: stroke") }
                add("Both", IconButton.Icon.COLOR) { canvas.creationMode = 2; toast("Paint mode: both") }
                add("Color", IconButton.Icon.COLOR) { colorDialog() }
            }
            else -> {
                add("Size", IconButton.Icon.SIZE) { seekDialog("Size", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
                add("Color", IconButton.Icon.COLOR) { colorDialog() }
            }
        }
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

    private fun colorDialog(onPick: ((Int) -> Unit)? = null) {
        val names = arrayOf("Black", "White", "Red", "Green", "Blue", "Pink", "Cyan", "Yellow")
        val colors = intArrayOf(Color.BLACK, Color.WHITE, Color.RED, Color.GREEN, Color.BLUE,
            Color.parseColor("#FFE91E63"), Color.CYAN, Color.YELLOW)
        AlertDialog.Builder(this).setTitle("Color").setItems(names) { _, i ->
            canvas.color = colors[i]
            canvas.fillColor = colors[i]
            canvas.strokeColor = colors[i]
            onPick?.invoke(colors[i])
        }.show()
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

    private fun showMoreTools() {
        val labels = arrayOf(
            "Smudge", "Blur", "Legacy Line", "Legacy Rectangle", "Legacy Ellipse",
            "Vector Line", "Vector Rectangle", "Vector Ellipse", "Triangle", "Diamond",
            "Freehand", "Blob Brush", "Insert Point", "Curve", "Select Points",
            "Transform Points", "Curvature", "Erase Edge", "Paint Bucket +"
        )
        val tools = arrayOf(
            CanvasView.Tool.SMUDGE, CanvasView.Tool.BLUR, CanvasView.Tool.LINE,
            CanvasView.Tool.RECT, CanvasView.Tool.ELLIPSE,
            CanvasView.Tool.VECTOR_LINE, CanvasView.Tool.VECTOR_RECT,
            CanvasView.Tool.VECTOR_ELLIPSE, CanvasView.Tool.VECTOR_TRIANGLE,
            CanvasView.Tool.VECTOR_DIAMOND, CanvasView.Tool.FREEHAND,
            CanvasView.Tool.BLOB_BRUSH, CanvasView.Tool.INSERT_POINT,
            CanvasView.Tool.CURVE, CanvasView.Tool.SELECT_POINT,
            CanvasView.Tool.TRANSFORM_POINTS, CanvasView.Tool.CURVATURE,
            CanvasView.Tool.ERASE_EDGE, CanvasView.Tool.PAINT_BUCKET
        )
        AlertDialog.Builder(this).setTitle("More tools").setItems(labels) { _, which ->
            selectTool(tools[which])
        }.show()
    }

    private fun showMoreMenu() {
        AlertDialog.Builder(this).setTitle("Studio")
            .setItems(arrayOf("Save project", "Addons & agents", "Export", "Project settings")) { _, which ->
                when (which) {
                    0 -> toast("Saved ${saveProject().name}")
                    1 -> { saveProject(); startActivity(Intent(this, AddonsActivity::class.java)) }
                    2 -> showExportMenu()
                    3 -> toast("Canvas ${canvas.aspect}, $fps FPS")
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
