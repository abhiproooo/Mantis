package com.mantis.animation.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.mantis.animation.model.Frame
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

    fun frameBitmap(frame: Frame, w: Int = 120, h: Int = 80): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        VectorRenderer.draw(canvas, frame.shapes, w, h)
        return bmp
    }
}
