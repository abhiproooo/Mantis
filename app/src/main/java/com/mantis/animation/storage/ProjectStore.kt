package com.mantis.animation.storage

import android.content.Context
import com.mantis.animation.Paths
import com.mantis.animation.model.JsonCodec
import com.mantis.animation.model.Project
import java.io.File

object ProjectStore {
    fun list(ctx: Context): List<File> =
        Paths.projects(ctx).listFiles { f -> f.isFile && f.name.endsWith(".json") }?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    fun save(ctx: Context, project: Project): File {
        val safe = project.name.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40).ifEmpty { "Untitled" }
        val file = File(Paths.projects(ctx), "${safe}_${System.currentTimeMillis()}.json")
        file.writeText(JsonCodec.projectToJson(project).toString())
        return file
    }

    fun load(file: File): Project = JsonCodec.projectFromJson(file.readText())

    fun latest(ctx: Context): Project? = list(ctx).firstOrNull()?.let { load(it) }
}
