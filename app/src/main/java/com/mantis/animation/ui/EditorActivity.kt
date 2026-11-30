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
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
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
    private lateinit var toolPanel: LinearLayout
    private lateinit var timeView: TextView
    private lateinit var titleView: TextView
    private lateinit var playButton: Button
    private var project = Project()
    private var clipboard: List<Shape> = emptyList()
    private var playing = false
    private val handler = Handler(Looper.getMainLooper())
    private val toolButtons = mutableMapOf<CanvasView.Tool, Button>()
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

        val top = Ui.row(this).apply {
            setBackgroundColor(Color.parseColor("#FF1A1A1A"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this@EditorActivity, 48)
            )
        }
        top.addView(Ui.chip(this, "✕") { finish() })
        top.addView(Ui.chip(this, "◆") { toast("Premium tools are not required in Mantis") })
        titleView = Ui.centeredLabel(this, "Studio · Classic", 15f)
        top.addView(titleView)
        top.addView(Ui.chip(this, "↗") { toast("Use Export to share your animation") })
        top.addView(Ui.chip(this, "⋮") { showMoreMenu() })
        root.addView(top)

        val palette = Ui.row(this).apply {
            setBackgroundColor(Color.parseColor("#FF1C1C1C"))
            setPadding(Ui.dp(this@EditorActivity, 4), Ui.dp(this@EditorActivity, 2),
                Ui.dp(this@EditorActivity, 4), Ui.dp(this@EditorActivity, 2))
        }
        palette.addView(Ui.chip(this, "⠿") { })
        addToolButton(palette, "Brush", CanvasView.Tool.BRUSH)
        addToolButton(palette, "Eraser", CanvasView.Tool.ERASER)
        addToolButton(palette, "Lasso", CanvasView.Tool.LASSO)
        addToolButton(palette, "Fill", CanvasView.Tool.FILL)
        addToolButton(palette, "Text", CanvasView.Tool.TEXT)
        palette.addView(Ui.chip(this, "···") { showMoreTools() })
        root.addView(HorizontalScrollView(this).apply { addView(palette) })

        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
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
            ).apply { setMargins(0, Ui.dp(this@EditorActivity, 8), Ui.dp(this@EditorActivity, 6), 0) }
            setBackgroundColor(Color.parseColor("#D91C1C1C"))
            setPadding(Ui.dp(this@EditorActivity, 3), Ui.dp(this@EditorActivity, 3),
                Ui.dp(this@EditorActivity, 3), Ui.dp(this@EditorActivity, 3))
        }
        stage.addView(toolPanel)
        root.addView(stage)

        val playback = Ui.row(this).apply { setBackgroundColor(Color.parseColor("#FF1A1A1A")) }
        playback.addView(Ui.chip(this, "|<") { step(-1) })
        playButton = Ui.chip(this, ">") { togglePlay() }
        playback.addView(playButton)
        playback.addView(Ui.chip(this, ">|") { step(1) })
        timeView = Ui.label(this, "00:00.00", 13f)
        playback.addView(timeView)
        root.addView(playback)

        frameRow = Ui.row(this).apply { setBackgroundColor(Color.parseColor("#FF242424")) }
        root.addView(HorizontalScrollView(this).apply { addView(frameRow) })

        val tracks = Ui.row(this)
        tracks.addView(Ui.actionButton(this, "+ Frame") { addFrame() })
        tracks.addView(Ui.actionButton(this, "Layer") { toast("Layers arrive in the next phase") })
        tracks.addView(Ui.actionButton(this, "Audio") { toast("Audio arrives in a later phase") })
        root.addView(HorizontalScrollView(this).apply { addView(tracks) })

        val actions = Ui.row(this)
        actions.addView(Ui.actionButton(this, "Undo") { canvas.undo() })
        actions.addView(Ui.actionButton(this, "Redo") { toast("Redo is not implemented yet") })
        actions.addView(Ui.actionButton(this, "Copy") { clipboard = canvas.copySelected(); toast("Copied ${clipboard.size} shape(s)") })
        actions.addView(Ui.actionButton(this, "Paste") { canvas.paste(clipboard) })
        actions.addView(Ui.actionButton(this, "Image/Video") { toast("Media import arrives in a later phase") })
        actions.addView(Ui.actionButton(this, "Add audio") { toast("Audio arrives in a later phase") })
        actions.addView(Ui.actionButton(this, "Select") { selectTool(CanvasView.Tool.LASSO) })
        root.addView(HorizontalScrollView(this).apply { addView(actions) })

        val bottom = Ui.row(this).apply { setBackgroundColor(Color.parseColor("#FF1A1A1A")) }
        bottom.addView(Ui.actionButton(this, "Save") { toast("Saved ${ProjectStore.save(this, project).name}") })
        bottom.addView(Ui.actionButton(this, "Addons") { ProjectStore.save(this, project); startActivity(Intent(this, AddonsActivity::class.java)) })
        bottom.addView(Ui.actionButton(this, "Export") { showExportMenu() })
        root.addView(bottom)

        setContentView(root)
        selectTool(CanvasView.Tool.BRUSH)
        renderTimeline()
        updateTime()
        handleDeepLink()
    }

    private fun addToolButton(parent: LinearLayout, label: String, tool: CanvasView.Tool) {
        val b = Ui.chip(this, label, tool == CanvasView.Tool.BRUSH) { selectTool(tool) }
        toolButtons[tool] = b
        parent.addView(b)
    }

    private fun selectTool(tool: CanvasView.Tool) {
        canvas.tool = tool
        toolButtons.forEach { (t, b) ->
            b.setBackgroundColor(if (t == tool) Color.parseColor("#FFE91E63") else Color.TRANSPARENT)
        }
        renderToolPanel()
    }

    private fun renderToolPanel() {
        toolPanel.removeAllViews()
        toolPanel.addView(Ui.drawerButton(this, "⠿") { })
        fun add(label: String, action: () -> Unit) =
            toolPanel.addView(Ui.drawerButton(this, label) { action() })
        when (canvas.tool) {
            CanvasView.Tool.BRUSH -> {
                add("Brush") { pickBrush() }
                add("Size") { seekDialog("Brush size", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
                add("Color") { colorDialog() }
                add("Ruler") { canvas.ruler = !canvas.ruler; canvas.invalidate(); toast("Ruler ${if (canvas.ruler) "on" else "off"}") }
            }
            CanvasView.Tool.ERASER -> {
                add("Brush") { pickBrush() }
                add("Size") { seekDialog("Eraser size", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
                add("Fade") { seekDialog("Fade", 1, 100, (canvas.fade * 100).toInt()) { canvas.fade = it / 100f } }
                add("Alpha") { seekDialog("Alpha", 0, 255, canvas.alpha) { canvas.alpha = it } }
                add("Ruler") { canvas.ruler = !canvas.ruler; canvas.invalidate() }
            }
            CanvasView.Tool.LASSO -> {
                add("Select") { toast("Drag on the canvas to select shapes") }
                add("Move +") { canvas.moveSelected(0.02f, 0f) }
                add("Move -") { canvas.moveSelected(-0.02f, 0f) }
                add("Delete") { canvas.deleteSelected() }
            }
            CanvasView.Tool.FILL -> {
                add("Thres...") { seekDialog("Threshold", 0, 100, canvas.threshold) { canvas.threshold = it } }
                add("Color") { colorDialog() }
                add("Auto Fill") { canvas.autoFill = !canvas.autoFill; toast("Auto fill ${if (canvas.autoFill) "on" else "off"}") }
                add("Fill Sel.") { canvas.fillSelection = !canvas.fillSelection; toast("Fill selection ${if (canvas.fillSelection) "on" else "off"}") }
            }
            CanvasView.Tool.TEXT -> {
                add("Add") {
                    val edit = android.widget.EditText(this).apply { setText(canvas.textValue) }
                    AlertDialog.Builder(this).setTitle("Text").setView(edit)
                        .setPositiveButton("OK") { _, _ -> canvas.textValue = edit.text.toString() }.show()
                }
                add("Font") { pickFont() }
                add("Size") { seekDialog("Text size", 2, 30, (canvas.textSize * 100).toInt()) { canvas.textSize = it / 100f } }
                add("Color") { colorDialog() }
            }
            else -> {
                add("Size") { seekDialog("Size", 1, 100, canvas.brushSize.toInt()) { canvas.brushSize = it.toFloat() } }
                add("Color") { colorDialog() }
            }
        }
    }

    private fun togglePlay() {
        playing = !playing
        playButton.text = if (playing) "II" else ">"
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
            .setItems(arrayOf("Save", "Addons & agents", "Export", "Project settings")) { _, which ->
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
        canvas.invalidate(); renderTimeline(); updateTime()
    }

    private fun addFrame() {
        project.frames.add(canvas.frameIndex + 1, Frame(durationMs = 1000L / project.fps.coerceAtLeast(1)))
        canvas.frameIndex += 1
        canvas.invalidate(); renderTimeline(); updateTime()
    }

    private fun renderTimeline() {
        frameRow.removeAllViews()
        frameRow.addView(Ui.chip(this, "+") { addFrame() })
        project.frames.forEachIndexed { index, _ ->
            val b = Ui.chip(this, (index + 1).toString(), index == canvas.frameIndex) {
                canvas.frameIndex = index
                canvas.invalidate(); renderTimeline(); updateTime()
            }
            frameRow.addView(b)
        }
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
        canvas.invalidate(); renderTimeline()
        startActivity(Intent(this, AddonsActivity::class.java).putExtra("prompt", prompt))
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
