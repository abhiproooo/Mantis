package com.mantis.animation

import android.app.Application
import android.content.Context
import android.os.Environment
import java.io.File

class MantisApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Paths.ensureDirs(this)
    }
}

object Paths {
    fun root(ctx: Context): File = ctx.getExternalFilesDir(null) ?: ctx.filesDir

    fun addons(ctx: Context): File = File(root(ctx), "addons").apply { mkdirs() }
    fun projects(ctx: Context): File = File(root(ctx), "projects").apply { mkdirs() }
    fun exports(ctx: Context): File = File(root(ctx), "exports").apply { mkdirs() }
    fun generated(ctx: Context): File = File(root(ctx), "generated").apply { mkdirs() }

    fun downloadBase(): File = File(Environment.getExternalStorageDirectory(), "Download/Mantis")

    fun agentInbox(ctx: Context): File = File(downloadBase(), "agent/inbox").apply { mkdirs() }
    fun agentOutbox(ctx: Context): File = File(downloadBase(), "agent/outbox").apply { mkdirs() }
    fun sharedAddons(ctx: Context): File = File(downloadBase(), "addons").apply { mkdirs() }

    fun ensureDirs(ctx: Context) {
        addons(ctx); projects(ctx); exports(ctx); generated(ctx)
        agentInbox(ctx); agentOutbox(ctx); sharedAddons(ctx)
    }
}
