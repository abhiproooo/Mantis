package com.mantis.animation.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.content.FileProvider
import com.mantis.animation.Paths
import com.mantis.animation.model.Frame
import com.mantis.animation.model.Project
import com.mantis.animation.storage.ProjectStore
import com.mantis.animation.vector.SvgCodec
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EditorActivity : Activity() {

    private lateinit var canvas: CanvasView
    private lateinit var frameRow: LinearLayout
    private var project = Project()
    private var playing = false
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            if (!playing) return
            if (project.frames.isNotEmpty()) {
                canvas.frameIndex = (canvas.frameIndex + 1) % project.frames.size
                canvas.invalidate()
                renderTimeline()
            }
            handler.postDelayed(this, (1000L / project.fps.coerceAtLeast(1)).coerceAtLeast(16L))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val tools = row()
        val palette = intArrayOf(Color.BLACK, Color.RED, Color.GREEN, Color.BLUE, Color.MAGENTA, Color.CYAN)
        var colorIndex = 0
        tools.addView(button("Pen") { canvas.tool = CanvasView.Tool.PEN })
        tools.addView(button("Line") { canvas.tool = CanvasView.Tool.LINE })
        tools.addView(button("Rect") { canvas.tool = CanvasView.Tool.RECT })
        tools.addView(button("Ellipse") { canvas.tool = CanvasView.Tool.ELLIPSE })
        tools.addView(button("Erase") { canvas.tool = CanvasView.Tool.ERASE })
        tools.addView(button("Color") {
            colorIndex = (colorIndex + 1) % palette.size
            canvas.color = palette[colorIndex]
        })
        tools.addView(button("Undo") { canvas.undo() })
        tools.addView(button("Clear") { canvas.clear() })
        root.addView(HorizontalScrollView(this).apply { addView(tools) })

        canvas = CanvasView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            this.project = this@EditorActivity.project
            onCommit = { renderTimeline() }
        }
        root.addView(canvas)

        frameRow = row()
        root.addView(HorizontalScrollView(this).apply { addView(frameRow) })

        val actions = row()
        actions.addView(button("+ Frame") {
            project.frames.add(canvas.frameIndex + 1, Frame(durationMs = 1000L / project.fps.coerceAtLeast(1)))
            canvas.frameIndex += 1
            canvas.invalidate(); renderTimeline()
        })
        actions.addView(button("Duplicate") {
            val f = project.frames.getOrNull(canvas.frameIndex) ?: return@button
            project.frames.add(canvas.frameIndex + 1, f.copy(id = java.util.UUID.randomUUID().toString()))
            canvas.invalidate(); renderTimeline()
        })
        actions.addView(button("Delete") {
            if (project.frames.size <= 1) return@button
            project.frames.removeAt(canvas.frameIndex)
            canvas.frameIndex = canvas.frameIndex.coerceAtMost(project.frames.lastIndex)
            canvas.invalidate(); renderTimeline()
        })
        val playButton = button("Play") {
            playing = !playing
            (it as Button).text = if (playing) "Stop" else "Play"
            if (playing) handler.post(tick) else handler.removeCallbacks(tick)
        }
        actions.addView(playButton)
        val fpsButton = button("FPS: ${project.fps}") {
            val options = intArrayOf(6, 8, 12, 16, 24)
            val idx = options.indexOf(project.fps)
            project.fps = options[(idx + 1) % options.size]
            (it as Button).text = "FPS: ${project.fps}"
        }
        actions.addView(fpsButton)
        root.addView(HorizontalScrollView(this).apply { addView(actions) })

        val bottom = row()
        bottom.addView(button("Save") {
            val f = ProjectStore.save(this, project)
            toast("Saved ${f.name}")
        })
        bottom.addView(button("Addons") {
            ProjectStore.save(this, project)
            val i = Intent(this, AddonsActivity::class.java)
            startActivity(i)
        })
        bottom.addView(button("Export") { showExportMenu() })
        root.addView(HorizontalScrollView(this).apply { addView(bottom) })

        setContentView(root)
        renderTimeline()
        handleDeepLink()
    }

    private fun row(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun button(label: String, onClick: (android.view.View) -> Unit): Button =
        Button(this).apply {
            text = label
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener(onClick)
        }

    private fun renderTimeline() {
        frameRow.removeAllViews()
        project.frames.forEachIndexed { index, frame ->
            val b = button("F${index + 1}") {
                canvas.frameIndex = index
                canvas.invalidate()
                renderTimeline()
            }
            b.isSelected = index == canvas.frameIndex
            frameRow.addView(b)
        }
    }

    private fun showExportMenu() {
        val items = arrayOf("Save project JSON", "Export SVG frames (ZIP)", "Export animated SVG", "Share last export")
        AlertDialog.Builder(this).setTitle("Export").setItems(items) { _, which ->
            when (which) {
                0 -> {
                    val f = ProjectStore.save(this, project)
                    share(f, "application/json")
                }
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
        project.fps = fps.coerceIn(1, 60)
        while (project.frames.size < target) {
            project.frames.add(Frame(durationMs = 1000L / project.fps))
        }
        canvas.invalidate(); renderTimeline()
        startActivity(Intent(this, AddonsActivity::class.java).putExtra("prompt", prompt))
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
