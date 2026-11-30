package com.mantis.animation.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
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
import com.mantis.animation.model.Frame
import com.mantis.animation.model.Project
import com.mantis.animation.model.Shape
import com.mantis.animation.storage.ProjectStore
import com.mantis.animation.vector.SvgCodec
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
    private var project = Project()
    private var clipboard: List<Shape> = emptyList()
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
            if (project.frames.isNotEmpty()) {
                canvas.frameIndex = (canvas.frameIndex + 1) % project.frames.size
                canvas.invalidate()
                renderTimeline()
                updateTime()
            }
            handler.postDelayed(this, (1000L / project.fps.coerceAtLeast(1)).coerceAtLeast(16L))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        project = intent.getStringExtra("projectPath")?.let { runCatching { ProjectStore.load(File(it)) }.getOrNull() }
            ?: ProjectStore.latest(this) ?: Project()

        val root = Ui.column(this).apply { setBackgroundColor(Ui.background()) }

        // Top bar: icon-only, like the reference.
        val top = Ui.row(this).apply {
            setBackgroundColor(Color.parseColor("#FF1A1A1A"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@EditorActivity, 56)
            )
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
            Ui.dp(this@EditorActivity, 28), Ui.dp(this@EditorActivity, 28)
        ))
        val titleText = TextView(this).apply {
            text = "Classic"
            textSize = 11f
            setTextColor(Color.WHITE)
        }
        title.addView(titleText)
        top.addView(title)
        top.addView(icon(IconButton.Icon.SHARE) { showExportMenu() })
        top.addView(icon(IconButton.Icon.MORE) { showMoreMenu() })
        root.addView(top)

        // Floating tool palette: rounded dock with icons only.
        val palette = Ui.row(this).apply {
            background = Ui.rounded(this@EditorActivity, Color.parseColor("#FF2C2C2C"), 14)
            setPadding(Ui.dp(this@EditorActivity, 6), Ui.dp(this@EditorActivity, 4),
                Ui.dp(this@EditorActivity, 6), Ui.dp(this@EditorActivity, 4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this@EditorActivity, 52)
            ).apply { setMargins(Ui.dp(this@EditorActivity, 12), Ui.dp(this@EditorActivity, 8), 0, 0) }
            gravity = Gravity.CENTER_VERTICAL
        }
        palette.addView(icon(IconButton.Icon.HANDLE) {})
        addTool(palette, "Brush", IconButton.Icon.BRUSH, CanvasView.Tool.BRUSH)
        addTool(palette, "Eraser", IconButton.Icon.ERASER, CanvasView.Tool.ERASER)
        addTool(palette, "Lasso", IconButton.Icon.LASSO, CanvasView.Tool.LASSO)
        addTool(palette, "Fill", IconButton.Icon.FILL, CanvasView.Tool.FILL)
        addTool(palette, "Text", IconButton.Icon.TEXT, CanvasView.Tool.TEXT)
        palette.addView(icon(IconButton.Icon.MORE) { showMoreTools() })
        root.addView(HorizontalScrollView(this).apply { addView(palette) })

        // Stage with centered, margin-inset paper canvas and right docked drawer.
        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(Color.parseColor("#FF212121"))
        }
        canvas = CanvasView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            this.project = this@EditorActivity.project
            onCommit = { renderTimeline() }
            onSelectionChanged = { renderToolPanel() }
        }
        stage.addView(canvas)
        toolPanel = Ui.column(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                Ui.dp(this@EditorActivity, 76), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.TOP
            ).apply {
                setMargins(0, Ui.dp(this@EditorActivity, 16), Ui.dp(this@EditorActivity, 10), 0)
            }
            background = Ui.rounded(this@EditorActivity, Color.parseColor("#E62C2C2C"), 14)
            setPadding(Ui.dp(this@EditorActivity, 4), Ui.dp(this@EditorActivity, 8),
                Ui.dp(this@EditorActivity, 4), Ui.dp(this@EditorActivity, 8))
        }
        stage.addView(toolPanel)
        root.addView(stage)

        // Playback pill.
        val playback = Ui.row(this).apply {
            background = Ui.rounded(this@EditorActivity, Color.parseColor("#FF2C2C2C"), 22)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this@EditorActivity, 46)
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setMargins(Ui.dp(this@EditorActivity, 12), Ui.dp(this@EditorActivity, 4), 0, 0)
            }
            gravity = Gravity.CENTER_VERTICAL
        }
        playback.addView(icon(IconButton.Icon.PREV) { step(-1) })
        playIcon = icon(IconButton.Icon.PLAY) { togglePlay() }
        playback.addView(playIcon)
        playback.addView(icon(IconButton.Icon.NEXT) { step(1) })
        timeView = TextView(this).apply {
            text = "00:00.00"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(Ui.dp(this@EditorActivity, 8), 0, Ui.dp(this@EditorActivity, 8), 0)
        }
        playback.addView(timeView)
        root.addView(playback)

        // Frame timeline.
        frameRow = Ui.row(this).apply {
            setPadding(Ui.dp(this@EditorActivity, 6), Ui.dp(this@EditorActivity, 6), 0, 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        root.addView(HorizontalScrollView(this).apply { addView(frameRow) })

        // Layer / audio tracks.
        layerRow = Ui.row(this).apply {
            setPadding(Ui.dp(this@EditorActivity, 6), Ui.dp(this@EditorActivity, 4), 0, 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        root.addView(HorizontalScrollView(this).apply { addView(layerRow) })

        audioRow = Ui.row(this).apply {
            setPadding(Ui.dp(this@EditorActivity, 6), 0, 0, Ui.dp(this@EditorActivity, 4))
            gravity = Gravity.CENTER_VERTICAL
        }
        root.addView(HorizontalScrollView(this).apply { addView(audioRow) })

        // Action icons with labels underneath.
        val actions = Ui.row(this).apply {
            setPadding(Ui.dp(this@EditorActivity, 4), Ui.dp(this@EditorActivity, 6), 0, 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        actions.addView(iconLabel("Undo", IconButton.Icon.UNDO) { canvas.undo() })
        actions.addView(iconLabel("Redo", IconButton.Icon.REDO) { toast("Redo is not implemented yet") })
        actions.addView(iconLabel("Copy", IconButton.Icon.COPY) {
            clipboard = canvas.copySelected(); toast("Copied ${clipboard.size} shape(s)")
        })
        actions.addView(iconLabel("Paste", IconButton.Icon.PASTE) { canvas.paste(clipboard) })
        actions.addView(iconLabel("Image/Video", IconButton.Icon.IMAGE) { toast("Media import arrives in a later phase") })
        actions.addView(iconLabel("Select", IconButton.Icon.SELECT) { selectTool(CanvasView.Tool.LASSO) })
        root.addView(HorizontalScrollView(this).apply { addView(actions) })

        setContentView(root)
        selectTool(CanvasView.Tool.BRUSH)
        renderTimeline()
        renderTracks()
        updateTime()
        handleDeepLink()
    }

    private fun icon(type: IconButton.Icon, selected: Boolean = false, onClick: () -> Unit): IconButton =
        IconButton(this).apply {
            icon = type
            this.selected = selected
            this.onClick = onClick
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@EditorActivity, 44), Ui.dp(this@EditorActivity, 44))
        }

    private fun addTool(parent: LinearLayout, label: String, iconType: IconButton.Icon, tool: CanvasView.Tool) {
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
                Ui.dp(this@EditorActivity, 40), Ui.dp(this@EditorActivity, 40)
            ))
            addView(TextView(this@EditorActivity).apply {
                text = label
                textSize = 10f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
            })
        }

    private fun drawerItem(label: String, iconType: IconButton.Icon, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@EditorActivity, 68), Ui.dp(this@EditorActivity, 66))
            addView(icon(iconType) { onClick() }, LinearLayout.LayoutParams(
                Ui.dp(this@EditorActivity, 38), Ui.dp(this@EditorActivity, 38)
            ))
            addView(TextView(this@EditorActivity).apply {
                text = label
                textSize = 10f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
            })
        }

    private fun selectTool(tool: CanvasView.Tool) {
        canvas.tool = tool
        toolButtons.forEach { (t, b) -> b.selected = (t == tool) }
        renderToolPanel()
    }

    private fun renderToolPanel() {
        toolPanel.removeAllViews()
        toolPanel.addView(icon(IconButton.Icon.HANDLE) {}, LinearLayout.LayoutParams(
            Ui.dp(this@EditorActivity, 40), Ui.dp(this@EditorActivity, 30)
        ).apply { gravity = Gravity.CENTER_HORIZONTAL })
        fun add(label: String, iconType: IconButton.Icon, action: () -> Unit) =
            toolPanel.addView(drawerItem(label, iconType, action))
        when (canvas.tool) {
            CanvasView.Tool.BRUSH -> {
                add("Brush", IconButton.Icon.BRUSH) { pickBrush() }
                add("Size", IconButton.Icon.SIZE) { seekDialog("Brush size", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
                add("Color", IconButton.Icon.COLOR) { colorDialog() }
                add("Ruler", IconButton.Icon.RULER) { canvas.ruler = !canvas.ruler; canvas.invalidate(); toast("Ruler ${if (canvas.ruler) "on" else "off"}") }
            }
            CanvasView.Tool.ERASER -> {
                add("Brush", IconButton.Icon.BRUSH) { pickBrush() }
                add("Size", IconButton.Icon.SIZE) { seekDialog("Eraser size", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
                add("Fade", IconButton.Icon.FADE) { seekDialog("Fade", 1, 100, (canvas.fade * 100).toInt()) { canvas.fade = it / 100f } }
                add("Alpha", IconButton.Icon.ALPHA) { seekDialog("Alpha", 0, 255, canvas.alpha) { canvas.alpha = it } }
                add("Ruler", IconButton.Icon.RULER) { canvas.ruler = !canvas.ruler; canvas.invalidate() }
            }
            CanvasView.Tool.LASSO -> {
                add("Select", IconButton.Icon.SELECT) { toast("Drag on the canvas to select shapes") }
                add("Move +", IconButton.Icon.MOVE) { canvas.moveSelected(0.02f, 0f) }
                add("Move -", IconButton.Icon.MOVE) { canvas.moveSelected(-0.02f, 0f) }
                add("Delete", IconButton.Icon.DELETE) { canvas.deleteSelected() }
            }
            CanvasView.Tool.FILL -> {
                add("Thres...", IconButton.Icon.THRESHOLD) { seekDialog("Threshold", 0, 100, canvas.threshold) { canvas.threshold = it } }
                add("Color", IconButton.Icon.COLOR) { colorDialog() }
                add("Auto Fill", IconButton.Icon.PLUS_CIRCLE) { canvas.autoFill = !canvas.autoFill; toast("Auto fill ${if (canvas.autoFill) "on" else "off"}") }
                add("Fill Sel.", IconButton.Icon.SELECT) { canvas.fillSelection = !canvas.fillSelection; toast("Fill selection ${if (canvas.fillSelection) "on" else "off"}") }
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

    private fun colorDialog() {
        val names = arrayOf("Black", "White", "Red", "Green", "Blue", "Pink", "Cyan", "Yellow")
        val colors = intArrayOf(
            Color.BLACK, Color.WHITE, Color.RED, Color.GREEN, Color.BLUE,
            Color.parseColor("#FFE91E63"), Color.CYAN, Color.YELLOW
        )
        AlertDialog.Builder(this).setTitle("Color").setItems(names) { _, i -> canvas.color = colors[i] }.show()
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
        AlertDialog.Builder(this).setTitle("More tools")
            .setItems(arrayOf("Smudge", "Blur", "Line", "Rectangle", "Ellipse", "Pen tool")) { _, which ->
                when (which) {
                    0 -> selectTool(CanvasView.Tool.SMUDGE)
                    1 -> selectTool(CanvasView.Tool.BLUR)
                    2 -> selectTool(CanvasView.Tool.LINE)
                    3 -> selectTool(CanvasView.Tool.RECT)
                    4 -> selectTool(CanvasView.Tool.ELLIPSE)
                    5 -> selectTool(CanvasView.Tool.BRUSH)
                }
            }.show()
    }

    private fun showMoreMenu() {
        AlertDialog.Builder(this).setTitle("Studio")
            .setItems(arrayOf("Save project", "Addons & agents", "Export", "Project settings")) { _, which ->
                when (which) {
                    0 -> toast("Saved ${ProjectStore.save(this, project).name}")
                    1 -> startActivity(Intent(this, AddonsActivity::class.java))
                    2 -> showExportMenu()
                    3 -> toast("Canvas ${project.width}x${project.height}, ${project.fps} FPS")
                }
            }.show()
    }

    private fun step(delta: Int) {
        if (project.frames.isEmpty()) return
        canvas.frameIndex = (canvas.frameIndex + delta + project.frames.size) % project.frames.size
        canvas.invalidate(); renderTimeline(); renderTracks(); updateTime()
    }

    private fun addFrame() {
        project.frames.add(canvas.frameIndex + 1, Frame(durationMs = 1000L / project.fps.coerceAtLeast(1)))
        canvas.frameIndex += 1
        canvas.invalidate(); renderTimeline(); renderTracks(); updateTime()
    }

    private fun renderTimeline() {
        frameRow.removeAllViews()
        frameRow.addView(icon(IconButton.Icon.PLUS) { addFrame() })
        project.frames.indices.forEach { index -> frameRow.addView(frameChip(index)) }
    }

    private fun frameChip(index: Int): View {
        val selected = index == canvas.frameIndex
        val size = Ui.dp(this, 52)
        return ImageView(this).apply {
            setImageBitmap(Thumb.frameBitmap(project.frames[index], 120, 80))
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = Ui.rounded(
                this@EditorActivity,
                if (selected) Color.parseColor("#FFE91E63") else Color.parseColor("#FF2C2C2C"),
                8
            )
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                setMargins(Ui.dp(this@EditorActivity, 4), 0, Ui.dp(this@EditorActivity, 4), 0)
            }
            setOnClickListener {
                canvas.frameIndex = index
                canvas.invalidate(); renderTimeline(); renderTracks(); updateTime()
            }
        }
    }

    private fun renderTracks() {
        layerRow.removeAllViews()
        layerRow.addView(trackLabel("Layer"))
        project.frames.indices.forEach { index -> layerRow.addView(frameChip(index)) }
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
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 0, Ui.dp(this@EditorActivity, 8), 0) }
    }

    private fun updateTime() {
        val seconds = (canvas.frameIndex * 1000L / project.fps.coerceAtLeast(1)) / 1000.0
        timeView.text = String.format("%02d:%05.2f", seconds.toLong() / 60, seconds % 60)
    }

    private fun showExportMenu() {
        val items = arrayOf("Save project JSON", "Export SVG frames (ZIP)", "Export animated SVG", "Share last export")
        AlertDialog.Builder(this).setTitle("Export").setItems(items) { _, which ->
            when (which) {
                0 -> share(ProjectStore.save(this, project), "application/json")
                1 -> {
                    val zip = File(Paths.exports(this), "mantis_frames_${System.currentTimeMillis()}.zip")
                    ZipOutputStream(FileOutputStream(zip)).use { out ->
                        project.frames.forEachIndexed { i, frame ->
                            out.putNextEntry(ZipEntry(String.format("frame_%03d.svg", i)))
                            out.write(SvgCodec.frameToSvg(frame, project.width, project.height).toByteArray())
                            out.closeEntry()
                        }
                    }
                    share(zip, "application/zip")
                }
                2 -> {
                    val svg = File(Paths.exports(this), "mantis_animation_${System.currentTimeMillis()}.svg")
                    svg.writeText(SvgCodec.animatedSvg(project))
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
        val target = uri.getQueryParameter("frames")?.toIntOrNull() ?: project.frames.size
        val fps = uri.getQueryParameter("fps")?.toIntOrNull() ?: project.fps
        project.fps = fps.coerceIn(1, 30)
        while (project.frames.size < target) project.frames.add(Frame(durationMs = 1000L / project.fps))
        canvas.invalidate(); renderTimeline(); renderTracks()
        startActivity(Intent(this, AddonsActivity::class.java).putExtra("prompt", prompt))
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
