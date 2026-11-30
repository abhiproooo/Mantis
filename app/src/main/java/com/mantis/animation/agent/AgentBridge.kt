package com.mantis.animation.agent

import android.content.Context
import com.mantis.animation.Paths
import com.mantis.animation.model.Frame
import com.mantis.animation.model.JsonCodec
import com.mantis.animation.model.Project
import com.mantis.animation.vector.SvgCodec
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

object AgentBridge {

    fun buildRequest(ctx: Context, project: Project, prompt: String, addonId: String): JSONObject =
        JSONObject().apply {
            val id = "req_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
            put("id", id)
            put("requestId", id)
            put("prompt", prompt)
            put("fps", project.fps)
            put("frameCount", project.frames.size)
            put("canvas", JSONObject().apply { put("width", project.width); put("height", project.height) })
            put("addonId", addonId)
        }

    fun writeInbox(ctx: Context, request: JSONObject): File {
        val file = File(Paths.agentInbox(ctx), "${request.getString("id")}.json")
        file.writeText(request.toString(2))
        return file
    }

    fun pollOutbox(ctx: Context, requestId: String): String? {
        val file = File(Paths.agentOutbox(ctx), "resp_${requestId}.json")
        return if (file.exists()) file.readText() else null
    }

    fun httpPost(urlString: String, token: String?, body: String, timeoutMs: Int = 30000): String {
        val conn = URL(urlString).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("User-Agent", "MantisAgent/1.0")
        if (!token.isNullOrBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
        conn.doOutput = true
        conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
        conn.disconnect()
        if (code !in 200..299) throw IllegalStateException("HTTP $code: ${text.take(300)}")
        return text
    }

    /** Accepts raw frames, chat-completion wrappers, or fenced JSON. */
    fun parseAgentResponse(text: String, width: Int, height: Int): List<Frame> {
        val root = JSONObject(extractJson(text))
        val framesObj = when {
            root.has("frames") -> root
            root.has("output") && root.opt("output") is JSONObject -> root.getJSONObject("output")
            root.has("choices") -> {
                val choices = root.getJSONArray("choices")
                val content = choices.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty()
                JSONObject(extractJson(content))
            }
            else -> root
        }
        val arr = framesObj.optJSONArray("frames") ?: return emptyList()
        val out = mutableListOf<Frame>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val shapes = when {
                o.has("svg") -> SvgCodec.parseSvg(o.optString("svg"), width, height)
                o.has("shapes") -> JsonCodec.frameFromJson(o).shapes
                else -> emptyList()
            }
            out.add(Frame(id = o.optString("id", UUID.randomUUID().toString()),
                durationMs = o.optLong("durationMs", 83L), shapes = shapes))
        }
        return out
    }

    private fun extractJson(text: String): String {
        val trimmed = text.trim()
        if (trimmed.startsWith("{")) return trimmed
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        return if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
    }
}
