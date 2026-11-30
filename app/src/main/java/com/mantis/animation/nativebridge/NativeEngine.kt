package com.mantis.animation.nativebridge

import android.graphics.Bitmap

/** Thin host bridge. The vector model, geometry, rasterizer and export live in C++. */
object NativeEngine {
    init {
        System.loadLibrary("mantis-vector")
    }

    external fun createProject(name: String, width: Int, height: Int, fps: Int)
    external fun loadProject(data: String)
    external fun serializeProject(): String
    external fun setProjectName(name: String)

    external fun frameCount(): Int
    external fun currentFrame(): Int
    external fun selectFrame(index: Int)
    external fun addFrame()
    external fun duplicateFrame()
    external fun deleteFrame()
    external fun clearFrames()
    external fun addFrameWithDuration(durationMs: Long)

    external fun addStroke(points: FloatArray, color: Int, width: Float)
    external fun addLine(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float)
    external fun addRect(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float, fill: Boolean)
    external fun addEllipse(x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float, fill: Boolean)
    external fun addText(text: String, x: Float, y: Float, size: Float, color: Int)
    external fun fill(color: Int)
    external fun undo()
    external fun clear()
    external fun setRuler(enabled: Boolean)

    external fun render(bitmap: Bitmap, frameIndex: Int)
    external fun hitTest(x: Float, y: Float): Int
    external fun moveSelected(dx: Float, dy: Float)
    external fun deleteSelected()
    external fun copySelected()
    external fun pasteSelected()

    external fun frameSvg(frameIndex: Int): String
    external fun animatedSvg(): String
    external fun framesEnvelope(): String
}
