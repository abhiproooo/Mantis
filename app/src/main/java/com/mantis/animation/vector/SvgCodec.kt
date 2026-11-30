package com.mantis.animation.vector

import android.graphics.Color
import com.mantis.animation.model.Frame
import com.mantis.animation.model.Pt
import com.mantis.animation.model.Project
import com.mantis.animation.model.Shape

object SvgCodec {

    fun frameToSvg(f: Frame, w: Int, h: Int): String {
        val sb = StringBuilder()
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $w $h\" width=\"$w\" height=\"$h\">\n")
        sb.append("<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>\n")
        f.shapes.forEach { sb.append(shapeToSvg(it, w, h)).append('\n') }
        sb.append("</svg>")
        return sb.toString()
    }

    private fun hex(color: Int): String = String.format("#%06X", 0xFFFFFF and color)
    private fun num(v: Float): String = String.format("%.2f", v)

    private fun shapeToSvg(s: Shape, w: Int, h: Int): String = when (s) {
        is Shape.Stroke -> {
            val d = s.points.joinToString(" ") { p ->
                "${if (p === s.points.first()) "M" else "L"} ${num(p.x * w)} ${num(p.y * h)}"
            }
            "<path d=\"$d\" fill=\"none\" stroke=\"${hex(s.color)}\" stroke-width=\"${num(s.width * w)}\" stroke-linecap=\"round\"/>"
        }
        is Shape.Line ->
            "<line x1=\"${num(s.a.x * w)}\" y1=\"${num(s.a.y * h)}\" x2=\"${num(s.b.x * w)}\" y2=\"${num(s.b.y * h)}\" stroke=\"${hex(s.color)}\" stroke-width=\"${num(s.width * w)}\" stroke-linecap=\"round\"/>"
        is Shape.Box -> {
            val x = num(minOf(s.x1, s.x2) * w); val y = num(minOf(s.y1, s.y2) * h)
            val ww = num(kotlin.math.abs(s.x2 - s.x1) * w); val hh = num(kotlin.math.abs(s.y2 - s.y1) * h)
            val fill = if (s.fill) hex(s.color) else "none"
            val stroke = if (s.fill) "none" else hex(s.color)
            "<rect x=\"$x\" y=\"$y\" width=\"$ww\" height=\"$hh\" fill=\"$fill\" stroke=\"$stroke\" stroke-width=\"${num(s.width * w)}\"/>"
        }
        is Shape.Oval -> {
            val cx = num((s.x1 + s.x2) * 0.5f * w); val cy = num((s.y1 + s.y2) * 0.5f * h)
            val rx = num(kotlin.math.abs(s.x2 - s.x1) * 0.5f * w)
            val ry = num(kotlin.math.abs(s.y2 - s.y1) * 0.5f * h)
            val fill = if (s.fill) hex(s.color) else "none"
            val stroke = if (s.fill) "none" else hex(s.color)
            "<ellipse cx=\"$cx\" cy=\"$cy\" rx=\"$rx\" ry=\"$ry\" fill=\"$fill\" stroke=\"$stroke\" stroke-width=\"${num(s.width * w)}\"/>"
        }
        is Shape.Text ->
            "<text x=\"${num(s.x * w)}\" y=\"${num(s.y * h)}\" font-family=\"${s.font}\" font-size=\"${num(s.size * h)}\" fill=\"${hex(s.color)}\">${escapeXml(s.text)}</text>"
    }

    private fun escapeXml(text: String): String = text
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    /** Animated SVG using discrete SMIL opacity keyframes. */
    fun animatedSvg(p: Project): String {
        val total = p.frames.sumOf { it.durationMs.toDouble() }.coerceAtLeast(1.0)
        val sb = StringBuilder()
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ${p.width} ${p.height}\" width=\"${p.width}\" height=\"${p.height}\">\n")
        sb.append("<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>\n")
        var cursor = 0.0
        p.frames.forEachIndexed { i, frame ->
            val start = cursor / total
            cursor += frame.durationMs.toDouble()
            val end = cursor / total
            val times: String
            val values: String
            if (start <= 0.0001) {
                times = "0;${num2(end)};1"
                values = "1;0;0"
            } else {
                times = "0;${num2(start)};${num2(end)};1"
                values = "0;1;0;0"
            }
            sb.append("<g opacity=\"${if (i == 0) 1 else 0}\">\n")
            frame.shapes.forEach { sb.append(shapeToSvg(it, p.width, p.height)).append('\n') }
            sb.append("<animate attributeName=\"opacity\" values=\"$values\" keyTimes=\"$times\" calcMode=\"discrete\" dur=\"${total.toLong()}ms\" repeatCount=\"indefinite\"/>\n")
            sb.append("</g>\n")
        }
        sb.append("</svg>")
        return sb.toString()
    }

    private fun num2(v: Double): String = String.format("%.5f", v.coerceIn(0.0, 1.0))

    private fun attr(tag: String, name: String): String? =
        Regex("\\b$name\\s*=\\s*['\"]([^'\"]*)['\"]", RegexOption.IGNORE_CASE)
            .find(tag)?.groupValues?.get(1)

    private fun colorOf(value: String?, fallback: Int): Int {
        val s = value?.trim().orEmpty()
        if (s.isEmpty() || s.equals("none", true) || s.equals("transparent", true)) return fallback
        try {
            if (s.startsWith("#")) {
                var h = s.removePrefix("#")
                if (h.length == 3) h = h.map { "$it$it" }.joinToString("")
                return Color.parseColor("#$h")
            }
            if (s.startsWith("rgb", true)) {
                val n = Regex("[0-9]+").findAll(s).map { it.value.toInt() }.toList()
                if (n.size >= 3) return Color.rgb(n[0], n[1], n[2])
            }
            return when (s.lowercase()) {
                "black" -> Color.BLACK
                "white" -> Color.WHITE
                "red" -> Color.RED
                "green" -> Color.GREEN
                "blue" -> Color.BLUE
                else -> fallback
            }
        } catch (_: Exception) {
            return fallback
        }
    }

    private fun widthOf(value: String?, viewWidth: Float): Float {
        val raw = value?.toFloatOrNull() ?: 4f
        return (raw / viewWidth.coerceAtLeast(1f)).coerceIn(0.0005f, 0.05f)
    }

    private fun parsePath(d: String): List<Pair<Float, Float>> {
        val tokens = Regex("[MmLlHhVvZz]|[-+]?(?:\\d*\\.\\d+|\\d+\\.?\\d*)(?:[eE][-+]?\\d+)?")
            .findAll(d).map { it.value }.toList()
        val pts = mutableListOf<Pair<Float, Float>>()
        var i = 0
        var cmd = ' '
        var x = 0f; var y = 0f; var sx = 0f; var sy = 0f
        fun next(): Float? = if (i < tokens.size) tokens[i++].toFloatOrNull() else null
        while (i < tokens.size) {
            val t = tokens[i]
            if (t.length == 1 && t[0].isLetter()) { cmd = t[0]; i++ }
            val upper = cmd.uppercaseChar()
            val rel = cmd.isLowerCase()
            when (upper) {
                'M' -> {
                    val nx = next() ?: return pts; val ny = next() ?: return pts
                    x = if (rel) x + nx else nx; y = if (rel) y + ny else ny
                    sx = x; sy = y; pts.add(x to y)
                    cmd = if (rel) 'l' else 'L'
                }
                'L' -> {
                    val nx = next() ?: return pts; val ny = next() ?: return pts
                    x = if (rel) x + nx else nx; y = if (rel) y + ny else ny
                    pts.add(x to y)
                }
                'H' -> { val nx = next() ?: return pts; x = if (rel) x + nx else nx; pts.add(x to y) }
                'V' -> { val ny = next() ?: return pts; y = if (rel) y + ny else ny; pts.add(x to y) }
                'Z' -> { pts.add(sx to sy); cmd = ' ' }
                else -> i++
            }
        }
        return pts
    }

    /** Best-effort SVG reader for agent output. Unsupported elements are ignored. */
    fun parseSvg(svg: String, fallbackW: Int, fallbackH: Int): List<Shape> {
        var vw = fallbackW.toFloat()
        var vh = fallbackH.toFloat()
        Regex("viewBox\\s*=\\s*['\"]([^'\"]+)['\"]").find(svg)?.groupValues?.get(1)?.let { vb ->
            val parts = vb.trim().split(Regex("[\\s,]+"))
            if (parts.size >= 4) {
                parts[2].toFloatOrNull()?.let { vw = it }
                parts[3].toFloatOrNull()?.let { vh = it }
            }
        }
        val out = mutableListOf<Shape>()
        val norm = { v: Float -> v / vw.coerceAtLeast(1f) }
        val normY = { v: Float -> v / vh.coerceAtLeast(1f) }

        for (m in Regex("<path\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(svg)) {
            val tag = m.value
            val d = attr(tag, "d") ?: continue
            val pts = parsePath(d)
            if (pts.size >= 2) {
                out.add(Shape.Stroke(
                    pts.map { Pt(norm(it.first), normY(it.second)) },
                    colorOf(attr(tag, "stroke"), Color.BLACK),
                    widthOf(attr(tag, "stroke-width"), vw)
                ))
            }
        }
        for (m in Regex("<line\\b[^>]*/?>", RegexOption.IGNORE_CASE).findAll(svg)) {
            val t = m.value
            val x1 = attr(t, "x1")?.toFloatOrNull() ?: continue
            val y1 = attr(t, "y1")?.toFloatOrNull() ?: continue
            val x2 = attr(t, "x2")?.toFloatOrNull() ?: continue
            val y2 = attr(t, "y2")?.toFloatOrNull() ?: continue
            out.add(Shape.Line(
                Pt(norm(x1), normY(y1)), Pt(norm(x2), normY(y2)),
                colorOf(attr(t, "stroke"), Color.BLACK), widthOf(attr(t, "stroke-width"), vw)
            ))
        }
        for (m in Regex("<rect\\b[^>]*/?>", RegexOption.IGNORE_CASE).findAll(svg)) {
            val t = m.value
            val x = attr(t, "x")?.toFloatOrNull() ?: 0f
            val y = attr(t, "y")?.toFloatOrNull() ?: 0f
            val w = attr(t, "width")?.toFloatOrNull() ?: continue
            val h = attr(t, "height")?.toFloatOrNull() ?: continue
            val fillAttr = attr(t, "fill")
            val filled = fillAttr != null && !fillAttr.equals("none", true)
            out.add(Shape.Box(
                norm(x), normY(y), norm(x + w), normY(y + h),
                colorOf(if (filled) fillAttr else attr(t, "stroke"), Color.BLACK),
                widthOf(attr(t, "stroke-width"), vw), filled
            ))
        }
        for (m in Regex("<ellipse\\b[^>]*/?>", RegexOption.IGNORE_CASE).findAll(svg)) {
            val t = m.value
            val cx = attr(t, "cx")?.toFloatOrNull() ?: continue
            val cy = attr(t, "cy")?.toFloatOrNull() ?: continue
            val rx = attr(t, "rx")?.toFloatOrNull() ?: continue
            val ry = attr(t, "ry")?.toFloatOrNull() ?: continue
            val fillAttr = attr(t, "fill")
            val filled = fillAttr != null && !fillAttr.equals("none", true)
            out.add(Shape.Oval(
                norm(cx - rx), normY(cy - ry), norm(cx + rx), normY(cy + ry),
                colorOf(if (filled) fillAttr else attr(t, "stroke"), Color.BLACK),
                widthOf(attr(t, "stroke-width"), vw), filled
            ))
        }
        for (m in Regex("<circle\\b[^>]*/?>", RegexOption.IGNORE_CASE).findAll(svg)) {
            val t = m.value
            val cx = attr(t, "cx")?.toFloatOrNull() ?: continue
            val cy = attr(t, "cy")?.toFloatOrNull() ?: continue
            val r = attr(t, "r")?.toFloatOrNull() ?: continue
            val fillAttr = attr(t, "fill")
            val filled = fillAttr != null && !fillAttr.equals("none", true)
            out.add(Shape.Oval(
                norm(cx - r), normY(cy - r), norm(cx + r), normY(cy + r),
                colorOf(if (filled) fillAttr else attr(t, "stroke"), Color.BLACK),
                widthOf(attr(t, "stroke-width"), vw), filled
            ))
        }
        for (m in Regex("<polyline\\b[^>]*/?>", RegexOption.IGNORE_CASE).findAll(svg)) {
            val t = m.value
            val raw = attr(t, "points") ?: continue
            val nums = Regex("[-+]?(?:\\d*\\.\\d+|\\d+\\.?\\d*)").findAll(raw).map { it.value.toFloatOrNull() }.toList()
            val pts = mutableListOf<Pt>()
            var i = 0
            while (i + 1 < nums.size) {
                val x = nums[i++] ?: continue; val y = nums[i++] ?: continue
                pts.add(Pt(norm(x), normY(y)))
            }
            if (pts.size >= 2) out.add(Shape.Stroke(pts, colorOf(attr(t, "stroke"), Color.BLACK), widthOf(attr(t, "stroke-width"), vw)))
        }
        return out
    }
}
