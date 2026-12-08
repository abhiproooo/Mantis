package com.mantis.animation.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.mantis.animation.Paths
import com.mantis.animation.nativebridge.NativeEngine
import java.io.File

/**
 * Re-uploads the images a project references into the engine's runtime cache.
 *
 * The document only stores file names, so after loading a project (or before
 * rendering a thumbnail) the pixels have to be read back from the projects
 * folder. One copy per image is kept by the engine; call [clear] when done.
 */
object ImageCache {

    fun reload(context: Context) {
        NativeEngine.clearImages()
        for (name in NativeEngine.imageNames().split(";")) {
            if (name.isBlank()) continue
            val file = File(Paths.projects(context), name)
            if (!file.exists()) continue
            val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: continue
            val argb = if (bmp.config == Bitmap.Config.ARGB_8888) bmp
            else bmp.copy(Bitmap.Config.ARGB_8888, false)
            if (argb != null) NativeEngine.uploadImage(name, argb)
            if (argb !== bmp) argb?.recycle()
            bmp.recycle()
        }
    }

    fun clear() = NativeEngine.clearImages()
}
