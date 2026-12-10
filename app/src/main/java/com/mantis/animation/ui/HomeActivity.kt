package com.mantis.animation.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.mantis.animation.image.ImageCache
import com.mantis.animation.nativebridge.NativeEngine
import com.mantis.animation.storage.ProjectStore
import java.io.File

class HomeActivity : Activity() {

    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = Ui.column(this).apply { setBackgroundColor(Ui.background()) }

        val top = Ui.row(this)
        top.addView(Ui.button(this, "≡") { showMainMenu() })
        top.addView(Ui.label(this, "MANTIS", 22f, true))
        top.addView(Ui.button(this, "◆") { })
        root.addView(top)

        ProjectStore.ensureSamples(this)
        val tabs = Ui.row(this)
        tabs.addView(Ui.button(this, "PROJECTS") { render() })
        tabs.addView(Ui.button(this, "SAMPLES") {
            ProjectStore.ensureSamples(this, force = true)
            render()
        })
        tabs.addView(Ui.button(this, "MOVIES") {
            AlertDialog.Builder(this).setTitle("Movies")
                .setMessage("No rendered movies yet. Export from the Studio.").show()
        })
        root.addView(tabs)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        list = Ui.column(this)
        scroll.addView(list)
        root.addView(scroll)

        val nav = Ui.row(this)
        nav.addView(Ui.button(this, "HOME") { render() })
        nav.addView(Ui.button(this, "DISCOVER") { })
        nav.addView(Ui.button(this, "+") { startActivity(Intent(this, CreateProjectActivity::class.java)) })
        nav.addView(Ui.button(this, "WATCH") { })
        nav.addView(Ui.button(this, "SEARCH") { })
        root.addView(HorizontalScrollView(this).apply { addView(nav) })

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private var thumbGeneration = 0

    private fun render() {
        thumbGeneration++
        val gen = thumbGeneration
        list.removeAllViews()
        val files = ProjectStore.list(this)
        if (files.isEmpty()) {
            list.addView(Ui.label(this,
                "No projects yet. Tap + to create one, or SAMPLES for the bundled characters.", 18f))
            return
        }
        // Rows appear instantly from the file head; thumbnails render one
        // project per posted task so a long list (or a 5 MB sample) never
        // freezes the UI thread all at once.
        files.forEach { file ->
            val meta = ProjectStore.metaPrefix(file) ?: return@forEach
            val card = Ui.row(this).apply {
                setBackgroundColor(Color.parseColor("#FF2C2C2C"))
                setPadding(8, 8, 8, 8)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(8, 8, 8, 8) }
            }
            val thumb = ImageView(this).apply {
                setImageBitmap(Bitmap.createBitmap(180, 110, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(Color.parseColor("#FF424242"))
                })
                layoutParams = LinearLayout.LayoutParams(180, 110)
            }
            card.addView(thumb)
            val info = Ui.column(this)
            info.addView(Ui.label(this, meta.name, 20f, true))
            val framesLabel = Ui.label(this, "…", 14f)
            info.addView(framesLabel)
            card.addView(info)
            card.setOnClickListener { open(file) }
            card.setOnLongClickListener {
                projectMenu(file, ProjectStore.read(file), meta); true
            }
            list.addView(card)
            list.post {
                if (gen != thumbGeneration) return@post
                val data = ProjectStore.read(file)
                NativeEngine.loadProject(data)
                ImageCache.reload(this)
                val bmp = Bitmap.createBitmap(180, 110, Bitmap.Config.ARGB_8888)
                NativeEngine.render(bmp, 0)
                ImageCache.clear()
                FrameText.draw(Canvas(bmp), FrameText.parse(NativeEngine.frameTexts(0)), 0,
                    Matrix().apply { setScale(bmp.width.toFloat(), bmp.height.toFloat()) },
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        typeface = android.graphics.Typeface.DEFAULT
                    })
                if (gen != thumbGeneration) return@post
                thumb.setImageBitmap(bmp)
                framesLabel.text =
                    "${NativeEngine.frameCount()} frames · ${meta.fps} FPS · ${meta.width}x${meta.height}"
            }
        }
    }

    private fun open(file: File) {
        // Stop queued thumbnail tasks: they call loadProject on the shared
        // engine and must never run over the Editor's project.
        thumbGeneration++
        startActivity(Intent(this, EditorActivity::class.java).putExtra("projectPath", file.absolutePath))
    }

    override fun onPause() {
        thumbGeneration++
        super.onPause()
    }

    private fun projectMenu(file: File, data: String, meta: com.mantis.animation.storage.ProjectMeta) {
        AlertDialog.Builder(this).setTitle(meta.name)
            .setItems(arrayOf("Open", "Duplicate", "Rename", "Delete")) { _, which ->
                when (which) {
                    0 -> open(file)
                    1 -> {
                        NativeEngine.loadProject(data)
                        NativeEngine.setProjectName("${meta.name} copy")
                        ProjectStore.save(this, NativeEngine.serializeProject(), "${meta.name} copy")
                        render()
                    }
                    2 -> {
                        val edit = EditText(this).apply { setText(meta.name) }
                        AlertDialog.Builder(this).setTitle("Rename").setView(edit)
                            .setPositiveButton("OK") { _, _ ->
                                val newName = edit.text.toString().ifEmpty { "Untitled" }
                                NativeEngine.loadProject(data)
                                NativeEngine.setProjectName(newName)
                                ProjectStore.save(this, NativeEngine.serializeProject(), newName)
                                file.delete()
                                render()
                            }.show()
                    }
                    3 -> {
                        AlertDialog.Builder(this).setTitle("Delete ${meta.name}?")
                            .setPositiveButton("Delete") { _, _ -> file.delete(); render() }
                            .setNegativeButton("Cancel", null).show()
                    }
                }
            }.show()
    }

    private fun showMainMenu() {
        AlertDialog.Builder(this).setTitle("Mantis")
            .setItems(arrayOf("New project", "Addons & agents", "About")) { _, which ->
                when (which) {
                    0 -> startActivity(Intent(this, CreateProjectActivity::class.java))
                    1 -> startActivity(Intent(this, AddonsActivity::class.java))
                    2 -> AlertDialog.Builder(this)
                        .setMessage("Mantis Animation — vector engine in C++, thin Android host in Kotlin.").show()
                }
            }.show()
    }
}
