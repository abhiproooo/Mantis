package com.mantis.animation.agent

import android.content.Context
import android.util.Base64
import com.mantis.animation.model.JsonCodec
import com.mantis.animation.model.Project
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

class GitHubPublisher(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("mantis_github", Context.MODE_PRIVATE)

    var owner: String
        get() = prefs.getString("owner", "").orEmpty()
        set(v) { prefs.edit().putString("owner", v).apply() }

    var repo: String
        get() = prefs.getString("repo", "").orEmpty()
        set(v) { prefs.edit().putString("repo", v).apply() }

    var branch: String
        get() = prefs.getString("branch", "main") ?: "main"
        set(v) { prefs.edit().putString("branch", v).apply() }

    var token: String
        get() = prefs.getString("token", "").orEmpty()
        set(v) { prefs.edit().putString("token", v).apply() }

    fun configured(): Boolean = owner.isNotBlank() && repo.isNotBlank() && token.isNotBlank()

    private fun request(method: String, path: String, body: String?): Pair<Int, String> {
        val conn = URL("https://api.github.com$path").openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 20000
        conn.readTimeout = 20000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        conn.setRequestProperty("User-Agent", "MantisPublisher/1.0")
        conn.setRequestProperty("Authorization", "Bearer $token")
        if (body != null) {
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
        conn.disconnect()
        return code to text
    }

    /** Commits generated frames and asks GitHub Actions to compile the APK. */
    fun publish(project: Project): String {
        if (!configured()) return "Not configured: set owner, repo and token in Addons."

        val path = "app/src/main/assets/generated/frames.json"
        val content = JsonCodec.framesEnvelope(project).toString()
        val encoded = Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        val existing = request("GET", "/repos/$owner/$repo/contents/$path?ref=$branch", null)
        var sha: String? = null
        if (existing.first == 200) {
            sha = runCatching { JSONObject(existing.second).optString("sha").ifEmpty { null } }.getOrNull()
        }

        val commit = JSONObject().apply {
            put("message", "Mantis agent: update generated frames")
            put("content", encoded)
            put("branch", branch)
            if (sha != null) put("sha", sha)
        }
        val put = request("PUT", "/repos/$owner/$repo/contents/$path", commit.toString())
        if (put.first !in 200..299) return "Commit failed (HTTP ${put.first}): ${put.second.take(200)}"

        val dispatch = JSONObject().apply {
            put("event_type", "agent-build")
            put("client_payload", JSONObject().apply {
                put("frames", path)
                put("frameCount", project.frames.size)
            })
        }
        val post = request("POST", "/repos/$owner/$repo/dispatches", dispatch.toString())
        return if (post.first in 200..299) {
            "Committed frames and triggered agent-build. Check the Actions tab."
        } else {
            "Frames committed, but dispatch failed (HTTP ${post.first}): ${post.second.take(200)}"
        }
    }
}
