package com.mantis.animation.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.mantis.animation.Paths
import com.mantis.animation.nativebridge.NativeEngine
import com.mantis.animation.storage.ProjectStore
import java.io.File

class CreateProjectActivity : Activity() {

    private data class SizeInfo(val label: String, val w: Int, val h: Int)

    private val sizes = listOf(
        SizeInfo("YouTube (720p)", 1280, 720),
        SizeInfo("Square", 1080, 1080),
        SizeInfo("Vertical", 720, 1280),
        SizeInfo("HD", 1920, 1080)
    )
    private val presets = intArrayOf(
        Color.WHITE, Color.parseColor("#FFFFF8E1"),
        Color.parseColor("#FFE8F4FF"), Color.parseColor("#FF212121")
    )

    private lateinit var nameEdit: EditText
    private lateinit var preview: ImageView
    private lateinit var sizeButton: android.widget.Button
    private lateinit var fpsButton: android.widget.Button
    private lateinit var backgroundButton: android.widget.Button
    private var presetIndex = 0
    private var sizeIndex = 0
    private var fps = 25
    private var backgroundUri: Uri? = null
    private var cameraPhoto: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = Ui.column(this).apply { setBackgroundColor(Ui.background()) }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val box = Ui.column(this)
        scroll.addView(box)
        root.addView(scroll)

        val top = Ui.row(this)
        top.addView(Ui.button(this, "✕") { finish() })
        top.addView(Ui.label(this, "Name your animation", 24f, true))
        box.addView(top)

        box.addView(Ui.label(this, "Project name"))
        nameEdit = EditText(this).apply {
            hint = "Name your animation"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#FF999999"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        box.addView(nameEdit)

        box.addView(Ui.label(this, "Choose background"))
        preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(presets[0])
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 240)
                .apply { setMargins(8, 8, 8, 8) }
        }
        box.addView(preview)

        val bgRow = Ui.row(this)
        backgroundButton = Ui.button(this, "Preset") { cyclePreset() }
        bgRow.addView(backgroundButton)
        bgRow.addView(Ui.button(this, "Fill") { showColorDialog() })
        bgRow.addView(Ui.button(this, "Gallery") {
            startActivityForResult(Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI), 10)
        })
        bgRow.addView(Ui.button(this, "Camera") {
            // Delegate the shot to the camera app, writing into our cache so
            // the picture becomes the project background like a gallery pick.
            try {
                val photo = File(cacheDir, "bg_camera_${System.currentTimeMillis()}.jpg")
                cameraPhoto = photo
                val uri = FileProvider.getUriForFile(
                    this, "$packageName.fileprovider", photo)
                val intent = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
                    putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
                    addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
                startActivityForResult(intent, 12)
            } catch (t: Throwable) {
                Toast.makeText(this, "No camera app available", Toast.LENGTH_SHORT).show()
            }
        })
        box.addView(bgRow)

        box.addView(Ui.label(this, "Format"))
        sizeButton = Ui.wideButton(this, "") { cycleSize() }
        box.addView(sizeButton)
        fpsButton = Ui.wideButton(this, "") { openFps() }
        box.addView(fpsButton)
        box.addView(Ui.wideButton(this, "CREATE PROJECT") { createProject() })

        setContentView(root)
        updateLabels()
    }

    private fun cyclePreset() {
        presetIndex = (presetIndex + 1) % presets.size
        backgroundUri = null
        preview.setImageURI(null)
        preview.setBackgroundColor(presets[presetIndex])
        backgroundButton.text = "Preset ${presetIndex + 1}"
    }

    private fun showColorDialog() {
        val colors = arrayOf(
            "White" to Color.WHITE, "Cream" to Color.parseColor("#FFFFF8E1"),
            "Blue" to Color.parseColor("#FFE8F4FF"), "Dark" to Color.parseColor("#FF212121"),
            "Pink" to Color.parseColor("#FFFCE4EC")
        )
        AlertDialog.Builder(this).setTitle("Background color")
            .setItems(colors.map { it.first }.toTypedArray()) { _, i ->
                backgroundUri = null
                preview.setImageURI(null)
                preview.setBackgroundColor(colors[i].second)
            }.show()
    }

    private fun cycleSize() { sizeIndex = (sizeIndex + 1) % sizes.size; updateLabels() }
    private fun openFps() {
        startActivityForResult(Intent(this, FpsActivity::class.java).putExtra("fps", fps), 11)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 12) {
            // Camera results carry no data intent; the shot is in our file.
            val photo = cameraPhoto
            if (resultCode == RESULT_OK && photo != null && photo.exists() &&
                photo.length() > 0) {
                backgroundUri = Uri.fromFile(photo)
                preview.setImageURI(backgroundUri)
                backgroundButton.text = "Camera photo"
            }
            return
        }
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            10 -> { backgroundUri = data.data; preview.setImageURI(backgroundUri); backgroundButton.text = "Gallery image" }
            11 -> { fps = data.getIntExtra("fps", fps).coerceIn(1, 40); updateLabels() }
        }
    }

    private fun updateLabels() {
        val s = sizes[sizeIndex]
        sizeButton.text = "Choose canvas size: ${s.label} (${s.w}x${s.h})"
        fpsButton.text = "Choose frames per second: $fps FPS"
    }

    private fun createProject() {
        val s = sizes[sizeIndex]
        val name = nameEdit.text.toString().trim().ifEmpty { "Untitled" }
        NativeEngine.createProject(name, s.w, s.h, fps)
        // The chosen background is part of the project: a solid colour, or the
        // picked picture copied next to the project and referenced by name.
        NativeEngine.setBackground(presets[presetIndex])
        val picked = backgroundUri
        if (picked != null) {
            try {
                val dest = File(Paths.projects(this), "bg_${System.currentTimeMillis()}.img")
                contentResolver.openInputStream(picked)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                NativeEngine.setBackgroundImage(dest.name)
            } catch (t: Throwable) {
                Toast.makeText(this, "Could not read the background image",
                    Toast.LENGTH_LONG).show()
            }
        }
        val file = ProjectStore.save(this, NativeEngine.serializeProject(), name)
        startActivity(Intent(this, EditorActivity::class.java)
            .putExtra("projectPath", file.absolutePath)
            .putExtra("name", name).putExtra("width", s.w).putExtra("height", s.h).putExtra("fps", fps))
        finish()
    }
}
