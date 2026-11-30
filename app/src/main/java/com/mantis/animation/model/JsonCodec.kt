package com.mantis.animation.model

import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

object JsonCodec {

    fun projectToJson(p: Project): JSONObject {
        val arr = JSONArray()
        p.frames.forEach { arr.put(frameToJson(it)) }
        return JSONObject().apply {
            put("format", "mantis-project")
            put("version", 1)
            put("name", p.name)
            put("width", p.width)
            put("height", p.height)
            put("fps", p.fps)
            put("backgroundUri", p.backgroundUri)
            put("frames", arr)
        }
    }

    fun projectFromJson(text: String): Project {
        val o = JSONObject(text)
        val p = Project(
            name = o.optString("name", "Untitled"),
            width = o.optInt("width", 1080),
            height = o.optInt("height", 1080),
            fps = o.optInt("fps", 12),
            backgroundUri = o.optString("backgroundUri", "")
        )
        val arr = o.optJSONArray("frames") ?: JSONArray()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { frameFromJson(it) }?.let { p.frames.add(it) }
        }
        if (p.frames.isEmpty()) p.frames.add(Frame())
        return p
    }

    fun frameToJson(f: Frame): JSONObject {
        val arr = JSONArray()
        f.shapes.forEach { arr.put(shapeToJson(it)) }
        return JSONObject().apply {
            put("id", f.id)
            put("durationMs", f.durationMs)
            put("shapes", arr)
        }
    }

    fun frameFromJson(o: JSONObject): Frame {
        val shapes = mutableListOf<Shape>()
        val arr = o.optJSONArray("shapes") ?: JSONArray()
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { shapeFromJson(it) }?.let { shapes.add(it) }
        }
        return Frame(
            id = o.optString("id", java.util.UUID.randomUUID().toString()),
            durationMs = o.optLong("durationMs", 83L),
            shapes = shapes
        )
    }

    fun shapeToJson(s: Shape): JSONObject = when (s) {
        is Shape.Stroke -> {
            val arr = JSONArray()
            s.points.forEach { p -> arr.put(JSONArray().put(p.x.toDouble()).put(p.y.toDouble())) }
            JSONObject().apply {
                put("type", "stroke")
                put("color", s.color)
                put("width", s.width.toDouble())
                put("points", arr)
            }
        }
        is Shape.Line -> JSONObject().apply {
            put("type", "line")
            put("color", s.color); put("width", s.width.toDouble())
            put("a", pt(s.a)); put("b", pt(s.b))
        }
        is Shape.Box -> JSONObject().apply {
            put("type", "box")
            put("color", s.color); put("width", s.width.toDouble()); put("fill", s.fill)
            put("x1", s.x1.toDouble()); put("y1", s.y1.toDouble())
            put("x2", s.x2.toDouble()); put("y2", s.y2.toDouble())
        }
        is Shape.Oval -> JSONObject().apply {
            put("type", "oval")
            put("color", s.color); put("width", s.width.toDouble()); put("fill", s.fill)
            put("x1", s.x1.toDouble()); put("y1", s.y1.toDouble())
            put("x2", s.x2.toDouble()); put("y2", s.y2.toDouble())
        }
        is Shape.Text -> JSONObject().apply {
            put("type", "text")
            put("text", s.text); put("font", s.font); put("color", s.color)
            put("size", s.size.toDouble())
            put("x", s.x.toDouble()); put("y", s.y.toDouble())
        }
    }

    private fun pt(p: Pt): JSONObject = JSONObject().apply {
        put("x", p.x.toDouble()); put("y", p.y.toDouble())
    }

    private fun readPt(o: JSONObject?, key: String): Pt? {
        val p = o ?: return null
        return Pt(p.optDouble("x", 0.0).toFloat(), p.optDouble("y", 0.0).toFloat())
    }

    fun shapeFromJson(o: JSONObject): Shape? {
        val color = o.optInt("color", Color.BLACK)
        val width = o.optDouble("width", 0.005).toFloat()
        return when (o.optString("type")) {
            "stroke" -> {
                val arr = o.optJSONArray("points") ?: JSONArray()
                val pts = mutableListOf<Pt>()
                for (i in 0 until arr.length()) {
                    val a = arr.optJSONArray(i) ?: continue
                    pts.add(Pt(a.optDouble(0, 0.0).toFloat(), a.optDouble(1, 0.0).toFloat()))
                }
                if (pts.isEmpty()) null else Shape.Stroke(pts, color, width)
            }
            "line" -> {
                val a = readPt(o.optJSONObject("a"), "a")
                val b = readPt(o.optJSONObject("b"), "b")
                if (a != null && b != null) Shape.Line(a, b, color, width) else null
            }
            "box" -> {
                val x1 = o.optDouble("x1", 0.0).toFloat(); val y1 = o.optDouble("y1", 0.0).toFloat()
                val x2 = o.optDouble("x2", 1.0).toFloat(); val y2 = o.optDouble("y2", 1.0).toFloat()
                Shape.Box(x1, y1, x2, y2, color, width, o.optBoolean("fill", false))
            }
            "oval" -> {
                val x1 = o.optDouble("x1", 0.0).toFloat(); val y1 = o.optDouble("y1", 0.0).toFloat()
                val x2 = o.optDouble("x2", 1.0).toFloat(); val y2 = o.optDouble("y2", 1.0).toFloat()
                Shape.Oval(x1, y1, x2, y2, color, width, o.optBoolean("fill", false))
            }
            "text" -> Shape.Text(
                text = o.optString("text", ""),
                x = o.optDouble("x", 0.0).toFloat(),
                y = o.optDouble("y", 0.0).toFloat(),
                size = o.optDouble("size", 0.06).toFloat(),
                color = color,
                font = o.optString("font", "Arial")
            )
            else -> null
        }
    }

    /** Envelope consumed by the GitHub agent-build workflow. */
    fun framesEnvelope(p: Project): JSONObject {
        val arr = JSONArray()
        p.frames.forEach { arr.put(frameToJson(it)) }
        return JSONObject().apply {
            put("generator", "mantis")
            put("name", p.name)
            put("fps", p.fps)
            put("canvas", JSONObject().apply { put("width", p.width); put("height", p.height) })
            put("frames", arr)
        }
    }
}
