package com.mantis.animation.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.mantis.animation.model.Project
import com.mantis.animation.vector.VectorRenderer

object Thumb {
    fun bitmap(project: Project, w: Int = 180, h: Int = 110): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        project.frames.firstOrNull()?.shapes?.let { VectorRenderer.draw(canvas, it, w, h) }
        return bmp
    }
}
