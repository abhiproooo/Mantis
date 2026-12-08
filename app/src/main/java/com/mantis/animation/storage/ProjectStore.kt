package com.mantis.animation.storage

import android.content.Context
import com.mantis.animation.Paths
import java.io.File

data class ProjectMeta(val name: String, val width: Int, val height: Int, val fps: Int)

/** Stores the C++ engine's serialized project string. No model logic in Kotlin. */
object ProjectStore {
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
