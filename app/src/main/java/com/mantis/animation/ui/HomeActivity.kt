package com.mantis.animation.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.mantis.animation.model.Project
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

        val tabs = Ui.row(this)
        tabs.addView(Ui.button(this, "PROJECTS") { })
        tabs.addView(Ui.button(this, "MOVIES") {
            AlertDialog.Builder(this).setTitle("Movies").setMessage("No rendered movies yet. Export from the Studio.").show()
        })
        root.addView(tabs)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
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

    private fun render() {
        list.removeAllViews()
        val files = ProjectStore.list(this)
        if (files.isEmpty()) {
            list.addView(Ui.label(this, "No projects yet. Tap + to create one.", 18f))
            return
        }
        files.forEach { file ->
            val p = try { ProjectStore.load(file) } catch (_: Exception) { return@forEach }
            val card = Ui.row(this).apply {
                setBackgroundColor(Color.parseColor("#FF2C2C2C"))
                setPadding(8, 8, 8, 8)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(8, 8, 8, 8) }
            }
            val thumb = ImageView(this).apply {
                setImageBitmap(Thumb.bitmap(p))
                layoutParams = LinearLayout.LayoutParams(180, 110)
            }
            card.addView(thumb)
            val info = Ui.column(this)
            info.addView(Ui.label(this, p.name, 20f, true))
            info.addView(Ui.label(this, "${p.frames.size} frames · ${p.fps} FPS · ${p.width}x${p.height}", 14f))
            card.addView(info)
            card.setOnClickListener { open(file) }
            card.setOnLongClickListener { projectMenu(file, p); true }
            list.addView(card)
        }
    }

    private fun open(file: File) {
        startActivity(Intent(this, EditorActivity::class.java).putExtra("projectPath", file.absolutePath))
    }

    private fun projectMenu(file: File, p: Project) {
        AlertDialog.Builder(this).setTitle(p.name)
            .setItems(arrayOf("Open", "Duplicate", "Rename", "Delete")) { _, which ->
                when (which) {
                    0 -> open(file)
                    1 -> {
                        val copy = p.copy(name = "${p.name} copy", frames = p.frames.toMutableList())
                        ProjectStore.save(this, copy)
                        render()
                    }
                    2 -> {
                        val edit = android.widget.EditText(this).apply { setText(p.name) }
                        AlertDialog.Builder(this).setTitle("Rename").setView(edit)
                            .setPositiveButton("OK") { _, _ ->
                                p.name = edit.text.toString().ifEmpty { "Untitled" }
                                ProjectStore.save(this, p); render()
                            }.show()
                    }
                    3 -> {
                        AlertDialog.Builder(this).setTitle("Delete ${p.name}?")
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
                    2 -> AlertDialog.Builder(this).setMessage("Mantis Animation — clean-room vector animation studio.").show()
                }
            }.show()
    }
}
