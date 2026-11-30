package com.mantis.animation.ui

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.mantis.animation.agent.AgentBridge
import com.mantis.animation.agent.GitHubPublisher
import com.mantis.animation.addons.AddonManager
import com.mantis.animation.addons.AddonManifest
import com.mantis.animation.model.Frame
import com.mantis.animation.model.Shape
import com.mantis.animation.nativebridge.NativeEngine
import com.mantis.animation.storage.ProjectMeta
import com.mantis.animation.storage.ProjectStore
import org.json.JSONObject
import java.util.UUID

class AddonsActivity : Activity() {

    private lateinit var addons: List<AddonManifest>
    private lateinit var status: TextView
    private lateinit var promptEdit: EditText
    private lateinit var endpointEdit: EditText
    private lateinit var tokenEdit: EditText
    private lateinit var ownerEdit: EditText
    private lateinit var repoEdit: EditText
    private lateinit var branchEdit: EditText
    private lateinit var ghTokenEdit: EditText
    private lateinit var pollHandler: Handler
    private lateinit var meta: ProjectMeta

    private val settings by lazy { getSharedPreferences("mantis_settings", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Addons & Agents"
        val file = ProjectStore.list(this).firstOrNull()
        if (file != null) {
            val data = ProjectStore.read(file)
            NativeEngine.loadProject(data)
            meta = ProjectStore.meta(data) ?: ProjectMeta("Untitled", 1280, 720, 12)
        } else {
            NativeEngine.createProject("Untitled", 1280, 720, 12)
            meta = ProjectMeta("Untitled", 1280, 720, 12)
        }
        addons = AddonManager.load(this)
        pollHandler = Handler(Looper.getMainLooper())

        val root = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(box)

        box.addView(label("Addons"))
        addons.forEach { addon ->
            val cb = CheckBox(this).apply {
                text = "${addon.name} (${addon.type}) v${addon.version}"
                isChecked = AddonManager.isEnabled(this@AddonsActivity, addon)
                setOnCheckedChangeListener { _, checked -> AddonManager.setEnabled(this@AddonsActivity, addon, checked) }
            }
            box.addView(cb)
            box.addView(label("  ${addon.description}"))
            when (addon.type) {
                "agent" -> box.addView(button("Run ${addon.name}") { runHttp(addon) })
                "file-agent" -> box.addView(button("Run ${addon.name}") { runPhoneAgent(addon) })
                "publisher" -> box.addView(button("Publish + compile on GitHub") { publishToGitHub() })
            }
        }

        box.addView(label("Prompt"))
        promptEdit = EditText(this).apply {
            hint = "Describe a frame-by-frame vector animation"
            minLines = 3
            setText(intent?.getStringExtra("prompt").orEmpty())
        }
        box.addView(promptEdit)

        box.addView(label("HTTP agent endpoint"))
        endpointEdit = EditText(this).apply {
            hint = "https://your-agent.example.com/vector"
            setText(settings.getString("endpoint", "").orEmpty())
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        box.addView(endpointEdit)

        box.addView(label("Agent API token (device only)"))
        tokenEdit = EditText(this).apply {
            hint = "Optional Bearer token"
            setText(settings.getString("agentToken", "").orEmpty())
            inputType = InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(tokenEdit)

        box.addView(label("GitHub repository"))
        ownerEdit = EditText(this).apply { hint = "owner"; setText(settings.getString("owner", "").orEmpty()) }
        repoEdit = EditText(this).apply { hint = "repo"; setText(settings.getString("repo", "Mantis").orEmpty()) }
        branchEdit = EditText(this).apply { hint = "branch"; setText(settings.getString("branch", "main").orEmpty()) }
        ghTokenEdit = EditText(this).apply {
            hint = "fine-grained PAT with Contents + Actions write"
            setText(settings.getString("githubToken", "").orEmpty())
            inputType = InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(ownerEdit); box.addView(repoEdit); box.addView(branchEdit); box.addView(ghTokenEdit)

        box.addView(button("Save settings") { saveSettings() })
        status = TextView(this).apply { text = "Ready." }
        box.addView(status)

        setContentView(root)
        saveSettings()
    }

    private fun label(text: String): TextView = TextView(this).apply {
        this.text = text
        setPadding(0, 16, 0, 8)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun button(text: String, onClick: () -> Unit): Button = Button(this).apply {
        this.text = text
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        setOnClickListener { onClick() }
    }

    private fun saveSettings() {
        settings.edit()
            .putString("endpoint", endpointEdit.text.toString().trim())
            .putString("agentToken", tokenEdit.text.toString())
            .putString("owner", ownerEdit.text.toString().trim())
            .putString("repo", repoEdit.text.toString().trim())
            .putString("branch", branchEdit.text.toString().trim())
            .putString("githubToken", ghTokenEdit.text.toString())
            .apply()
    }

    private fun buildRequest(addon: AddonManifest): JSONObject {
        val filled = AddonManager.fillTemplate(
            addon.promptTemplate, promptEdit.text.toString(),
            NativeEngine.frameCount(), meta.fps, meta.width, meta.height
        )
        val id = "req_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        return JSONObject().apply {
            put("id", id)
            put("requestId", id)
            put("prompt", filled)
            put("fps", meta.fps)
            put("frameCount", NativeEngine.frameCount())
            put("canvas", JSONObject().apply { put("width", meta.width); put("height", meta.height) })
            put("addonId", addon.id)
        }
    }

    private fun importFrames(frames: List<Frame>) {
        NativeEngine.clearFrames()
        frames.forEachIndexed { index, frame ->
            if (index > 0) NativeEngine.addFrameWithDuration(frame.durationMs)
            NativeEngine.selectFrame(index)
            frame.shapes.forEach { shape ->
                when (shape) {
                    is Shape.Stroke -> NativeEngine.addStroke(
                        shape.points.flatMap { listOf(it.x, it.y) }.toFloatArray(), shape.color, shape.width)
                    is Shape.Line -> NativeEngine.addLine(shape.a.x, shape.a.y, shape.b.x, shape.b.y, shape.color, shape.width)
                    is Shape.Box -> NativeEngine.addRect(shape.x1, shape.y1, shape.x2, shape.y2, shape.color, shape.width, shape.fill)
                    is Shape.Oval -> NativeEngine.addEllipse(shape.x1, shape.y1, shape.x2, shape.y2, shape.color, shape.width, shape.fill)
                    is Shape.Text -> NativeEngine.addText(shape.text, shape.x, shape.y, shape.size, shape.color)
                }
            }
        }
        ProjectStore.save(this, NativeEngine.serializeProject(), meta.name)
    }

    private fun runHttp(addon: AddonManifest) {
        saveSettings()
        val endpoint = endpointEdit.text.toString().trim()
        if (endpoint.isBlank()) { status.text = "Set an HTTP endpoint first."; return }
        val request = buildRequest(addon)
        status.text = "Calling agent..."
        Thread {
            try {
                val response = AgentBridge.httpPost(endpoint, tokenEdit.text.toString().ifBlank { null }, request.toString())
                val frames = AgentBridge.parseAgentResponse(response, meta.width, meta.height)
                runOnUiThread {
                    if (frames.isEmpty()) status.text = "Agent returned no usable frames."
                    else { importFrames(frames); status.text = "Imported ${frames.size} frame(s)." }
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Agent error: ${e.message}" }
            }
        }.start()
    }

    private fun runPhoneAgent(addon: AddonManifest) {
        val request = buildRequest(addon)
        val id = request.getString("id")
        val file = AgentBridge.writeInbox(this, request)
        status.text = "Task written to ${file.absolutePath}. Waiting for response..."
        var tries = 0
        val poll = object : Runnable {
            override fun run() {
                val response = AgentBridge.pollOutbox(this@AddonsActivity, id)
                if (response != null) {
                    try {
                        val frames = AgentBridge.parseAgentResponse(response, meta.width, meta.height)
                        if (frames.isEmpty()) status.text = "Agent response had no frames."
                        else { importFrames(frames); status.text = "Imported ${frames.size} frame(s) from the phone agent." }
                    } catch (e: Exception) {
                        status.text = "Bad response: ${e.message}"
                    }
                    return
                }
                if (tries++ < 60) pollHandler.postDelayed(this, 1500L)
                else status.text = "Timed out waiting for the phone agent."
            }
        }
        pollHandler.post(poll)
    }

    private fun publishToGitHub() {
        saveSettings()
        val publisher = GitHubPublisher(this)
        publisher.owner = ownerEdit.text.toString().trim()
        publisher.repo = repoEdit.text.toString().trim()
        publisher.branch = branchEdit.text.toString().trim().ifEmpty { "main" }
        publisher.token = ghTokenEdit.text.toString()
        val envelope = NativeEngine.framesEnvelope()
        status.text = "Publishing frames..."
        Thread {
            val message = publisher.publish(envelope)
            runOnUiThread { status.text = message }
        }.start()
    }
}
