package com.mantis.animation.storage

import android.content.Context
import com.mantis.animation.Paths
import java.io.File

data class ProjectMeta(val name: String, val width: Int, val height: Int, val fps: Int)

/** Stores the C++ engine's serialized project string. No model logic in Kotlin. */
object ProjectStore {
    // Bundled starter projects, shipped in assets/samples/. They are copied
    // into the projects folder once (marker below), so they show up in this
    // list on first install like any project the user created -- and the
    // Samples button on Home can restore them after a delete.
    private val SAMPLE_FILES = listOf(
        "human-character.mvector" to "samples/human-character.mvector",
        "tutorial-character.mvector" to "samples/tutorial-character.mvector",
        "head-turn-360.mvector" to "samples/head-turn-360.mvector"
    )

    fun ensureSamples(ctx: Context, force: Boolean = false) {
        val prefs = ctx.getSharedPreferences("mantis_samples", Context.MODE_PRIVATE)
        if (!force && prefs.getBoolean("seeded_v7", false)) return
        val dir = Paths.projects(ctx)
        for ((destName, assetPath) in SAMPLE_FILES) {
            try {
                ctx.assets.open(assetPath).use { input ->
                    File(dir, destName).outputStream().use { input.copyTo(it) }
                }
            } catch (e: Exception) {
                android.util.Log.w("ProjectStore", "sample $assetPath missing: $e")
            }
        }
        prefs.edit().putBoolean("seeded_v7", true).apply()
    }

    fun list(ctx: Context): List<File> =
        Paths.projects(ctx).listFiles { f -> f.isFile && f.name.endsWith(".mvector") }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun save(ctx: Context, data: String, name: String): File {
        val safe = name.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40).ifEmpty { "Untitled" }
        val file = File(Paths.projects(ctx), "${safe}_${System.currentTimeMillis()}.mvector")
        file.writeText(data)
        return file
    }

    fun read(file: File): String = file.readText()

    /** Metadata from just the file head (name/size/fps are field 1-4). */
    fun metaPrefix(file: File): ProjectMeta? {
        val head = try {
            file.inputStream().use { input ->
                val buf = ByteArray(1024)
                val n = input.read(buf)
                if (n <= 0) return null
                String(buf, 0, n, Charsets.UTF_8)
            }
        } catch (_: Exception) {
            return null
        }
        return meta(head)
    }

    fun meta(data: String): ProjectMeta? {
        val p = data.split(';')
        if (p.size < 5 || (p[0] != "MANTIS1" && p[0] != "MANTIS2")) return null
        return ProjectMeta(
            p[1],
            p[2].toIntOrNull() ?: 1280,
            p[3].toIntOrNull() ?: 720,
            p[4].toIntOrNull() ?: 25
        )
    }
}
