package com.mantis.animation.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.mantis.animation.nativebridge.NativeEngine
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Draws the text shapes stored by the C++ engine. Text keeps its position,
 * size, colour and layer in the native document, but it is painted here with
 * Android's own font renderer: that stays crisp at any zoom and exports with
 * the same quality as the screen. The layer's world transform is applied to
 * each item, so text follows its layer like any other artwork.
 */
object FrameText {

    data class Item(
        val layer: Int,
        val x: Float,
        val y: Float,
        val size: Float,
        val color: Int,
        val text: String
    )

    /** Parses the engine's `layer \t x \t y \t size \t color \t text` lines. */
    fun parse(raw: String): List<Item> = raw.split("\n").mapNotNull { line ->
        if (line.isEmpty()) return@mapNotNull null
        val p = line.split("\t")
        if (p.size < 6) return@mapNotNull null
        Item(
            layer = p[0].toIntOrNull() ?: -1,
            x = p[1].toFloatOrNull() ?: return@mapNotNull null,
            y = p[2].toFloatOrNull() ?: return@mapNotNull null,
            size = p[3].toFloatOrNull() ?: return@mapNotNull null,
            color = p[4].toIntOrNull() ?: Color.WHITE,
            text = p[5]
        )
    }

    /**
     * Draws [items] for [frame] through [base] (paper coordinates to target
     * pixels). Text is positioned and rotated by the composed matrix, while
     * its font size follows the vertical scale so glyphs stay proportional.
     */
    fun draw(canvas: Canvas, items: List<Item>, frame: Int, base: Matrix, paint: Paint) {
        val m = Matrix()
        val point = FloatArray(2)
        val down = FloatArray(2)
        val right = FloatArray(2)
        for (item in items) {
            m.set(base)
            val lm = NativeEngine.layerWorldMatrix(item.layer, frame)
            if (lm.size >= 6) {
                m.preConcat(Matrix().apply {
                    setValues(floatArrayOf(
                        lm[0], lm[2], lm[4],
                        lm[1], lm[3], lm[5],
                        0f, 0f, 1f
                    ))
                })
            }
            point[0] = item.x; point[1] = item.y
            down[0] = item.x; down[1] = item.y + item.size
            right[0] = item.x + 1f; right[1] = item.y
            m.mapPoints(point)
            m.mapPoints(down)
            m.mapPoints(right)
            val sizePx = hypot(down[0] - point[0], down[1] - point[1])
            if (sizePx < 1f) continue
            val angle = Math.toDegrees(
                atan2((right[1] - point[1]).toDouble(), (right[0] - point[0]).toDouble())
            ).toFloat()
            paint.color = item.color
            paint.textSize = sizePx
            canvas.save()
            canvas.rotate(angle, point[0], point[1])
            canvas.drawText(item.text, point[0], point[1], paint)
            canvas.restore()
        }
    }
}
