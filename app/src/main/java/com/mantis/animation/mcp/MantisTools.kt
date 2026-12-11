package com.mantis.animation.mcp

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.mantis.animation.Paths
import com.mantis.animation.character.CharacterLibrary
import com.mantis.animation.VideoExporter
import com.mantis.animation.nativebridge.NativeEngine
import com.mantis.animation.storage.ProjectStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The MCP tools Mantis exposes.
 *
 * Every tool runs on the UI thread, the only thread that touches the native
 * engine, and every mutation pushes an undo step first, so an AI edit can be
 * undone exactly like a human one. Channel names are the same ones the
 * timeline uses.
 */
class MantisTools(private val context: Context) {

    private val main = Handler(Looper.getMainLooper())

    private fun <T> onUi(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var value: T? = null
        var failure: Throwable? = null
        val latch = CountDownLatch(1)
        main.post {
            try {
                value = block()
            } catch (t: Throwable) {
                failure = t
            } finally {
                latch.countDown()
            }
        }
        if (!latch.await(15, TimeUnit.SECONDS)) throw IllegalStateException("engine busy")
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    private val channels = mapOf(
        "tx" to NativeEngine.CH_TX, "translateX" to NativeEngine.CH_TX,
        "ty" to NativeEngine.CH_TY, "translateY" to NativeEngine.CH_TY,
        "scale" to NativeEngine.CH_SCALE,
        "rot" to NativeEngine.CH_ROT, "rotation" to NativeEngine.CH_ROT,
        "shear" to NativeEngine.CH_SHEAR,
        "opacity" to NativeEngine.CH_OPACITY,
        "visible" to NativeEngine.CH_VISIBLE, "visibility" to NativeEngine.CH_VISIBLE,
        "originX" to NativeEngine.CH_ORIGIN_X, "originY" to NativeEngine.CH_ORIGIN_Y,
        "z" to NativeEngine.CH_Z,
        "switch" to NativeEngine.CH_SWITCH
    )

    private fun channelOf(raw: Any?): Int {
        if (raw is Number) {
            val ch = raw.toInt()
            require(ch in 0..NativeEngine.CH_SWITCH) { "channel $ch out of range" }
            return ch
        }
        val name = raw?.toString() ?: ""
        return channels[name] ?: throw IllegalArgumentException(
            "unknown channel '$name' (use tx, ty, scale, rot, shear, opacity, visible, originX, originY, z, switch)")
    }

    private fun layerField(layer: Int, index: Int): String? =
        NativeEngine.layerInfo(layer).split("|").getOrNull(index)

    private fun layerName(layer: Int): String =
        layerField(layer, 0)?.takeIf { it.isNotBlank() } ?: "Layer ${layer + 1}"

    private fun layerJson(i: Int): JSONObject {
        val info = NativeEngine.layerInfo(i).split("|")
        return JSONObject()
            .put("id", i)
            .put("name", info.getOrNull(0) ?: "")
            .put("visible", (info.getOrNull(1) ?: "1") == "1")
            .put("opacity", info.getOrNull(2)?.toFloatOrNull() ?: 1f)
            .put("parent", info.getOrNull(3)?.toIntOrNull() ?: -1)
            .put("locked", (info.getOrNull(4) ?: "0") == "1")
            .put("switch", (info.getOrNull(10) ?: "0") == "1")
            .put("bones", info.getOrNull(11)?.toIntOrNull() ?: 0)
            .put("blend", info.getOrNull(15)?.toIntOrNull() ?: 0)
            .put("dofImmune", (info.getOrNull(17) ?: "0") == "1")
            .put("frameByFrame", (info.getOrNull(18) ?: "0") == "1")
            .put("particles", (info.getOrNull(19) ?: "0") == "1")
            .put("particleSettings", info.getOrNull(20) ?: "")
            .put("outlineWidth", info.getOrNull(21)?.toFloatOrNull() ?: 0f)
            .put("outlineColor", info.getOrNull(22)?.toIntOrNull() ?: 0)
            .put("depthSort", (info.getOrNull(23) ?: "0") == "1")
            .put("distanceSort", (info.getOrNull(24) ?: "0") == "1")
            .put("shading", info.getOrNull(25) ?: "")
            .put("followLayer", info.getOrNull(26)?.toIntOrNull() ?: -1)
            .put("followU", info.getOrNull(27)?.toFloatOrNull() ?: 0.5f)
            .put("followRotate", (info.getOrNull(28) ?: "0") == "1")
            .put("image", (info.getOrNull(29) ?: "0") == "1")
            .put("followBoneLayer", info.getOrNull(30)?.toIntOrNull() ?: -1)
            .put("followBone", info.getOrNull(31)?.toIntOrNull() ?: -1)
            .put("followLockX", (info.getOrNull(32) ?: "0") == "1")
            .put("followLockY", (info.getOrNull(33) ?: "0") == "1")
            .put("noiseAmp", info.getOrNull(34)?.toFloatOrNull() ?: 0f)
            .put("noiseInterval", info.getOrNull(35)?.toIntOrNull() ?: 1)
            .put("rigidBoneLayer", info.getOrNull(36)?.toIntOrNull() ?: -1)
            .put("rigidBone", info.getOrNull(37)?.toIntOrNull() ?: -1)
    }

    private fun requireLayer(args: JSONObject): Int {
        val id = args.optInt("layer", -1)
        require(id in 0 until NativeEngine.layerCount()) { "layer $id does not exist" }
        return id
    }

    // --- schemas ---------------------------------------------------------

    private fun prop(type: String, description: String): JSONObject =
        JSONObject().put("type", type).put("description", description)

    private fun schema(
        properties: Map<String, JSONObject>,
        required: List<String> = emptyList()
    ): JSONObject {
        val props = JSONObject()
        for ((k, v) in properties) props.put(k, v)
        return JSONObject()
            .put("type", "object")
            .put("properties", props)
            .put("required", JSONArray(required))
            .put("additionalProperties", false)
    }

    /** Schema for a viseme sequence: items of {shape, frames}. */
    private fun visemeSequenceSchema(): JSONObject {
        val props = JSONObject()
            .put("shape", prop("string", "Child index or child layer name"))
            .put("frames", prop("integer", "Frames to hold, default 1"))
        val items = JSONObject()
            .put("type", "object")
            .put("properties", props)
        return JSONObject()
            .put("type", "array")
            .put("description", "Visemes in order, each held for frames")
            .put("items", items)
    }

    private data class Tool(
        val name: String,
        val description: String,
        val schema: JSONObject,
        val run: (JSONObject) -> Any
    )

    // --- tools -----------------------------------------------------------

    private val toolList: List<Tool> = listOf(
        Tool("project.info", "Project name, canvas size, fps, frames and layers.", schema(emptyMap())) {
            onUi {
                JSONObject()
                    .put("name", NativeEngine.projectName())
                    .put("width", NativeEngine.projectWidth())
                    .put("height", NativeEngine.projectHeight())
                    .put("fps", NativeEngine.projectFps())
                    .put("frames", NativeEngine.frameCount())
                    .put("currentFrame", NativeEngine.currentFrame())
                    .put("layers", NativeEngine.layerCount())
                    .put("depthOfField",
                        NativeEngine.depthOfFieldInfo().split("|")
                            .getOrNull(0) == "1")
            }
        },
        Tool("layer.list", "All layers with parent, visibility, opacity, switch and bone count.",
            schema(emptyMap())) {
            onUi {
                val arr = JSONArray()
                for (i in 0 until NativeEngine.layerCount()) arr.put(layerJson(i))
                JSONObject().put("active", NativeEngine.activeLayer()).put("layers", arr)
            }
        },
        Tool("layer.add", "Add a layer, optionally named and parented to another layer.",
            schema(mapOf(
                "name" to prop("string", "Layer name"),
                "parent" to prop("integer", "Parent layer id, -1 for none")
            ))) { args ->
            onUi {
                NativeEngine.pushUndo()
                val id = NativeEngine.addLayer()
                if (args.has("name")) NativeEngine.renameLayer(id, args.optString("name"))
                if (args.has("parent")) NativeEngine.setLayerParent(id, args.optInt("parent", -1))
                if (args.has("blur"))
                    NativeEngine.setLayerBlur(id, args.getDouble("blur").toFloat())
                if (args.has("smear"))
                    NativeEngine.setLayerSmear(id, args.getInt("smear"))
                if (args.has("shadowX") || args.has("shadowY") || args.has("shadowOpacity")) {
                    val cur = (NativeEngine.layerInfo(id).split("|").getOrNull(16)
                        ?: "0,0,0").split(",")
                    NativeEngine.setLayerShadow(id,
                        if (args.has("shadowX")) args.getDouble("shadowX").toFloat()
                        else cur.getOrNull(0)?.toFloatOrNull() ?: 0f,
                        if (args.has("shadowY")) args.getDouble("shadowY").toFloat()
                        else cur.getOrNull(1)?.toFloatOrNull() ?: 0f,
                        if (args.has("shadowOpacity")) args.getDouble("shadowOpacity").toFloat()
                        else cur.getOrNull(2)?.toFloatOrNull() ?: 0f)
                }
                layerJson(id)
            }
        },
        Tool("layer.update", "Change a layer's name, visibility, opacity, lock or parent.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "name" to prop("string", "New name"),
                "visible" to prop("boolean", "Show or hide"),
                "opacity" to prop("number", "0..1"),
                "locked" to prop("boolean", "Lock editing"),
                "parent" to prop("integer", "Parent layer id, -1 for none"),
                "blur" to prop("number", "Blur radius in paper units, 0 to 0.1"),
                "smear" to prop("integer", "Motion smear length in frames, 0 to 12"),
                "shadowX" to prop("number", "Shadow x offset in paper units"),
                "shadowY" to prop("number", "Shadow y offset in paper units"),
                "shadowOpacity" to prop("number", "Shadow opacity 0..1"),
                "dofImmune" to prop("boolean", "Stay sharp when depth of field is on"),
                "depthSort" to prop("boolean",
                    "Sort this layer's children far-to-near by Z"),
                "distanceSort" to prop("boolean",
                    "Sort this layer's children by camera distance"),
                "image" to prop("boolean", "Bitmap/image layer (no vector drawing)"),
                "followLockX" to prop("boolean", "Follow constraints keep own X"),
                "followLockY" to prop("boolean",
                    "Follow constraints keep own Y (ground shadows)"),
                "noiseAmp" to prop("number", "Line boil jitter in paper units, 0 off"),
                "noiseInterval" to prop("integer", "Line boil refresh every N frames"),
                "rigidBoneLayer" to prop("integer",
                    "Layer whose bone this layer rigidly tracks at 100%, -1 none/off"),
                "rigidBone" to prop("integer", "Bone index for the rigid attachment"),
                "followBoneLayer" to prop("integer",
                    "Layer whose bone this layer follows, -1 none"),
                "followBone" to prop("integer", "Bone index to follow"),
                "followLayer" to prop("integer",
                    "Layer whose first path this layer follows, -1 none"),
                "followU" to prop("number", "Position along the path, 0..1"),
                "followRotate" to prop("boolean", "Align to the path tangent"),
                "shadingAngle" to prop("number", "Inner shading angle in radians"),
                "shadingOffset" to prop("number",
                    "Inner shading inset in paper units, 0 off"),
                "shadingBlur" to prop("number", "Inner shading blur in paper units"),
                "shadingColor" to prop("integer", "Inner shading ARGB colour"),
                "outlineWidth" to prop("number",
                    "Outline silhouette width in paper units, 0 off"),
                "outlineColor" to prop("integer", "Outline ARGB colour"),
                "frameByFrame" to prop("boolean",
                    "New frames start blank on this layer"),
                "blend" to prop("integer",
                    "Blend mode 0 normal, 1 multiply, 2 screen, 3 add, 4 overlay, " +
                        "5 darken, 6 lighten, 7 difference, 8 exclusion, 9 color dodge, " +
                        "10 color burn, 11 hard light, 12 soft light")
            ), listOf("layer"))) { args ->
            onUi {
                val id = requireLayer(args)
                NativeEngine.pushUndo()
                if (args.has("name")) NativeEngine.renameLayer(id, args.optString("name"))
                if (args.has("visible")) NativeEngine.setLayerVisible(id, args.optBoolean("visible"))
                if (args.has("opacity"))
                    NativeEngine.setLayerOpacity(id, args.optDouble("opacity").toFloat())
                if (args.has("locked")) NativeEngine.setLayerLocked(id, args.optBoolean("locked"))
                if (args.has("parent")) NativeEngine.setLayerParent(id, args.optInt("parent", -1))
                if (args.has("blur"))
                    NativeEngine.setLayerBlur(id, args.getDouble("blur").toFloat())
                if (args.has("smear"))
                    NativeEngine.setLayerSmear(id, args.getInt("smear"))
                if (args.has("blend")) NativeEngine.setLayerBlend(id, args.getInt("blend"))
                if (args.has("dofImmune"))
                    NativeEngine.setLayerDofImmune(id, args.getBoolean("dofImmune"))
                if (args.has("depthSort") || args.has("distanceSort")) {
                    val info = NativeEngine.layerInfo(id).split("|")
                    NativeEngine.setLayerDepthSort(id,
                        args.optBoolean("depthSort", (info.getOrNull(23) ?: "0") == "1"),
                        args.optBoolean("distanceSort", (info.getOrNull(24) ?: "0") == "1"))
                }
                if (args.has("image"))
                    NativeEngine.setLayerImage(id, args.getBoolean("image"))
                if (args.has("followLockX") || args.has("followLockY")) {
                    val info = NativeEngine.layerInfo(id).split("|")
                    NativeEngine.setLayerFollowLocks(id,
                        args.optBoolean("followLockX",
                            (info.getOrNull(32) ?: "0") == "1"),
                        args.optBoolean("followLockY",
                            (info.getOrNull(33) ?: "0") == "1"))
                }
                if (args.has("noiseAmp") || args.has("noiseInterval")) {
                    val info = NativeEngine.layerInfo(id).split("|")
                    NativeEngine.setLayerNoise(id,
                        args.optDouble("noiseAmp",
                            info.getOrNull(34)?.toFloatOrNull()?.toDouble() ?: 0.0).toFloat(),
                        args.optInt("noiseInterval",
                            info.getOrNull(35)?.toIntOrNull() ?: 1))
                }
                if (args.has("rigidBoneLayer") || args.has("rigidBone")) {
                    val info = NativeEngine.layerInfo(id).split("|")
                    NativeEngine.setLayerRigidBone(id,
                        args.optInt("rigidBoneLayer",
                            info.getOrNull(36)?.toIntOrNull() ?: -1),
                        args.optInt("rigidBone",
                            info.getOrNull(37)?.toIntOrNull() ?: -1))
                }
                if (args.has("followBoneLayer") || args.has("followBone")) {
                    val info = NativeEngine.layerInfo(id).split("|")
                    NativeEngine.setLayerFollowBone(id,
                        args.optInt("followBoneLayer",
                            info.getOrNull(30)?.toIntOrNull() ?: -1),
                        args.optInt("followBone",
                            info.getOrNull(31)?.toIntOrNull() ?: -1),
                        args.optBoolean("followRotate",
                            (info.getOrNull(28) ?: "0") == "1"))
                }
                if (args.has("followLayer") || args.has("followU") ||
                    args.has("followRotate")) {
                    val info = NativeEngine.layerInfo(id).split("|")
                    NativeEngine.setLayerFollow(id,
                        args.optInt("followLayer",
                            info.getOrNull(26)?.toIntOrNull() ?: -1),
                        args.optDouble("followU",
                            info.getOrNull(27)?.toFloatOrNull()?.toDouble() ?: 0.5).toFloat(),
                        args.optBoolean("followRotate",
                            (info.getOrNull(28) ?: "0") == "1"))
                }
                if (args.has("shadingAngle") || args.has("shadingOffset") ||
                    args.has("shadingBlur") || args.has("shadingColor")) {
                    val cur = (NativeEngine.layerInfo(id).split("|").getOrNull(25)
                        ?: "5.497787,0,0.066667,0").split(",")
                        .mapNotNull { it.toFloatOrNull() }
                    fun curAt(i: Int, fallback: Float): Float =
                        cur.getOrNull(i) ?: fallback
                    NativeEngine.setLayerShading(id,
                        args.optDouble("shadingAngle",
                            curAt(0, 5.497787f).toDouble()).toFloat(),
                        args.optDouble("shadingOffset",
                            curAt(1, 0f).toDouble()).toFloat(),
                        args.optDouble("shadingBlur",
                            curAt(2, 0.066667f).toDouble()).toFloat(),
                        args.optInt("shadingColor", curAt(3, 0f).toInt()))
                }
                if (args.has("outlineWidth") || args.has("outlineColor")) {
                    val info = NativeEngine.layerInfo(id).split("|")
                    NativeEngine.setLayerOutline(id,
                        args.optDouble("outlineWidth",
                            info.getOrNull(21)?.toFloatOrNull()?.toDouble() ?: 0.0).toFloat(),
                        args.optInt("outlineColor",
                            info.getOrNull(22)?.toIntOrNull() ?: 0xFF000000.toInt()))
                }
                if (args.has("frameByFrame"))
                    NativeEngine.setLayerFrameByFrame(id, args.getBoolean("frameByFrame"))
                if (args.has("shadowX") || args.has("shadowY") || args.has("shadowOpacity")) {
                    val cur = (NativeEngine.layerInfo(id).split("|").getOrNull(16)
                        ?: "0,0,0").split(",")
                    NativeEngine.setLayerShadow(id,
                        if (args.has("shadowX")) args.getDouble("shadowX").toFloat()
                        else cur.getOrNull(0)?.toFloatOrNull() ?: 0f,
                        if (args.has("shadowY")) args.getDouble("shadowY").toFloat()
                        else cur.getOrNull(1)?.toFloatOrNull() ?: 0f,
                        if (args.has("shadowOpacity")) args.getDouble("shadowOpacity").toFloat()
                        else cur.getOrNull(2)?.toFloatOrNull() ?: 0f)
                }
                layerJson(id)
            }
        },
        Tool("layer.group", "Group several layers under a new group layer.",
            schema(mapOf(
                "layers" to JSONObject()
                    .put("type", "array")
                    .put("description", "Layer ids to group")
                    .put("items", prop("integer", "Layer id")),
                "name" to prop("string", "Group name, default 'Group N'")
            ), listOf("layers"))) { args ->
            onUi {
                val arr = args.getJSONArray("layers")
                require(arr.length() > 0) { "no layers given" }
                val selected = ArrayList<Int>()
                for (i in 0 until arr.length()) {
                    val id = arr.getInt(i)
                    require(id in 0 until NativeEngine.layerCount()) {
                        "layer $id does not exist"
                    }
                    if (id !in selected) selected.add(id)
                }
                NativeEngine.pushUndo()
                val group = NativeEngine.addLayer()
                NativeEngine.renameLayer(group,
                    args.optString("name", "Group ${group + 1}"))
                for (id in selected) {
                    val parent = NativeEngine.layerInfo(id).split("|")
                        .getOrNull(3)?.toIntOrNull() ?: -1
                    if (parent !in selected) NativeEngine.setLayerParent(id, group)
                }
                NativeEngine.selectLayer(group)
                JSONObject().put("group", group).put("layers", selected)
            }
        },
        Tool("keyframe.batch", "Set several layer channel keys on one frame at once.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "frame" to prop("integer", "Frame number"),
                "keys" to JSONObject()
                    .put("type", "array")
                    .put("description", "Keys to set")
                    .put("items", JSONObject()
                        .put("type", "object")
                        .put("properties", JSONObject()
                            .put("channel", prop("string", "Channel name or index"))
                            .put("value", prop("number", "Value")))
                        .put("required", JSONArray().put("channel").put("value")))
            ), listOf("layer", "frame", "keys"))) { args ->
            onUi {
                val id = requireLayer(args)
                val frame = args.getInt("frame")
                val keys = args.getJSONArray("keys")
                NativeEngine.pushUndo()
                for (i in 0 until keys.length()) {
                    val key = keys.getJSONObject(i)
                    NativeEngine.setLayerChannelKey(id, channelOf(key.get("channel")),
                        frame, key.getDouble("value").toFloat())
                }
                JSONObject().put("layer", id).put("frame", frame).put("keys", keys.length())
            }
        },
        Tool("keyframe.shift", "Move every key at one frame by a frame offset.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "from" to prop("integer", "Frame whose keys move"),
                "delta" to prop("integer", "Frame offset, may be negative")
            ), listOf("layer", "from", "delta"))) { args ->
            onUi {
                val layer = requireLayer(args)
                val from = args.getInt("from")
                val delta = args.getInt("delta")
                NativeEngine.pushUndo()
                NativeEngine.shiftLayerKeysAt(layer, from, delta)
                JSONObject().put("layer", layer).put("from", from).put("delta", delta)
            }
        },
        Tool("keyframe.list", "Every key on a layer as channel,frame,easing tokens.",
            schema(mapOf("layer" to prop("integer", "Layer id")), listOf("layer"))) { args ->
            onUi {
                val id = requireLayer(args)
                JSONObject().put("layer", id).put("keys", NativeEngine.layerKeyString(id))
            }
        },
        Tool("frame.add", "Insert frames after the current one, keeping the pose.",
            schema(mapOf("count" to prop("integer", "How many, default 1")))) { args ->
            onUi {
                val n = args.optInt("count", 1).coerceIn(1, 240)
                NativeEngine.pushUndo()
                repeat(n) { NativeEngine.addFrame() }
                JSONObject().put("frames", NativeEngine.frameCount())
                    .put("currentFrame", NativeEngine.currentFrame())
            }
        },
        Tool("frame.setCount", "Set the timeline length in frames.",
            schema(mapOf("count" to prop("integer", "Number of frames")), listOf("count"))) { args ->
            onUi {
                NativeEngine.pushUndo()
                NativeEngine.setFrameCount(args.getInt("count").coerceIn(1, 2000))
                JSONObject().put("frames", NativeEngine.frameCount())
                    .put("currentFrame", NativeEngine.currentFrame())
            }
        },
        Tool("frame.duplicate", "Duplicate the current frame.", schema(emptyMap())) {
            onUi {
                NativeEngine.pushUndo()
                NativeEngine.duplicateFrame()
                JSONObject().put("frames", NativeEngine.frameCount())
                    .put("currentFrame", NativeEngine.currentFrame())
            }
        },
        Tool("frame.delete", "Delete the current frame.", schema(emptyMap())) {
            onUi {
                NativeEngine.pushUndo()
                NativeEngine.deleteFrame()
                JSONObject().put("frames", NativeEngine.frameCount())
                    .put("currentFrame", NativeEngine.currentFrame())
            }
        },
        Tool("frame.select", "Move the playhead to a frame.",
            schema(mapOf("frame" to prop("integer", "Frame number")), listOf("frame"))) { args ->
            onUi {
                val frame = args.getInt("frame").coerceIn(0, NativeEngine.frameCount() - 1)
                NativeEngine.selectFrame(frame)
                JSONObject().put("currentFrame", NativeEngine.currentFrame())
            }
        },
        Tool("marker.list", "Timeline markers of the document.", schema(emptyMap())) {
            onUi {
                val arr = JSONArray()
                for (i in 0 until NativeEngine.markerCount()) {
                    val parts = NativeEngine.markerInfo(i).split("|")
                    arr.put(JSONObject()
                        .put("index", i)
                        .put("frame", parts.getOrNull(0)?.toIntOrNull() ?: 0)
                        .put("name", parts.getOrNull(1) ?: "Marker"))
                }
                JSONObject().put("markers", arr)
            }
        },
        Tool("marker.add", "Add a named marker, or rename the one on that frame.",
            schema(mapOf(
                "frame" to prop("integer", "Frame number"),
                "name" to prop("string", "Marker name")
            ), listOf("frame"))) { args ->
            onUi {
                NativeEngine.pushUndo()
                val frame = args.getInt("frame")
                    .coerceIn(0, NativeEngine.frameCount() - 1)
                val index = NativeEngine.addMarker(frame, args.optString("name", "Marker"))
                JSONObject().put("index", index).put("frame", frame)
            }
        },
        Tool("marker.remove", "Delete a timeline marker by index.",
            schema(mapOf("index" to prop("integer", "Marker index")), listOf("index"))) { args ->
            onUi {
                NativeEngine.pushUndo()
                NativeEngine.removeMarker(args.getInt("index"))
                JSONObject().put("markers", NativeEngine.markerCount())
            }
        },
        Tool("bone.list", "Bones of a layer with rest and posed positions.",
            schema(mapOf("layer" to prop("integer", "Layer id")), listOf("layer"))) { args ->
            onUi {
                val id = requireLayer(args)
                val frame = NativeEngine.currentFrame()
                val data = NativeEngine.boneData(id, frame)
                val arr = JSONArray()
                for (i in 0 until NativeEngine.boneCount(id)) {
                    val o = i * 12
                    if (o + 11 >= data.size) break
                    val info = NativeEngine.boneInfo(id, i).split("|")
                    arr.put(JSONObject()
                        .put("id", i)
                        .put("name", info.getOrNull(0) ?: "Bone ${i + 1}")
                        .put("parent", data[o].toInt())
                        .put("strength", data[o + 9])
                        .put("angle", data[o + 10])
                        .put("length", data[o + 11])
                        .put("poseHead", JSONArray().put(data[o + 5]).put(data[o + 6]))
                        .put("poseTail", JSONArray().put(data[o + 7]).put(data[o + 8]))
                        .put("ignoredByIk", (info.getOrNull(12) ?: "0") == "1")
                        .put("fixedAngle", (info.getOrNull(13) ?: "0") == "1")
                        .put("angleControlParent", info.getOrNull(14)?.toIntOrNull() ?: -1)
                        .put("angleControlScale", info.getOrNull(15)?.toFloatOrNull() ?: 1f)
                        .put("angleControlDelay", info.getOrNull(16)?.toIntOrNull() ?: 0)
                        .put("constraints", (info.getOrNull(17) ?: "1") == "1")
                        .put("showLabel", (info.getOrNull(18) ?: "0") == "1")
                        .put("posControlParent", info.getOrNull(19)?.toIntOrNull() ?: -1)
                        .put("posControlScale", info.getOrNull(20)?.toFloatOrNull() ?: 1f)
                        .put("scaleControlParent", info.getOrNull(21)?.toIntOrNull() ?: -1)
                        .put("scaleControlScale", info.getOrNull(22)?.toFloatOrNull() ?: 1f)
                        .put("baseScaleX", info.getOrNull(23)?.toFloatOrNull() ?: 1f)
                        .put("baseScaleY", info.getOrNull(24)?.toFloatOrNull() ?: 1f))
                }
                JSONObject().put("layer", id)
                    .put("keys", NativeEngine.boneKeyString(id))
                    .put("bones", arr)
            }
        },
        Tool("bone.pose", "Key a bone angle (radians) and/or scale at a frame.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "bone" to prop("integer", "Bone index"),
                "angle" to prop("number", "Angle offset in radians"),
                "scale" to prop("number", "Scale, 1 is the rest size"),
                "scaleX" to prop("number", "Squash along the bone (turn-around: 1 front -> 0.15 profile)"),
                "scaleY" to prop("number", "Squash across the bone, default 1"),
                "x" to prop("number", "X offset"),
                "y" to prop("number", "Y offset"),
                "frame" to prop("integer", "Frame, default the playhead")
            ), listOf("layer", "bone"))) { args ->
            onUi {
                val id = requireLayer(args)
                val bone = args.getInt("bone")
                require(bone in 0 until NativeEngine.boneCount(id)) { "bone $bone does not exist" }
                require(args.has("angle") || args.has("scale") || args.has("x") || args.has("y") ||
                    args.has("scaleX") || args.has("scaleY")) {
                    "pass angle, scale, scaleX, scaleY, x and/or y"
                }
                val frame = args.optInt("frame", NativeEngine.currentFrame())
                NativeEngine.pushUndo()
                if (args.has("angle"))
                    NativeEngine.setBoneChannelKey(id, bone, 0, frame,
                        args.getDouble("angle").toFloat())
                if (args.has("scale"))
                    NativeEngine.setBoneChannelKey(id, bone, 3, frame,
                        args.getDouble("scale").toFloat())
                if (args.has("scaleX"))
                    NativeEngine.setBoneChannelKey(id, bone, 4, frame,
                        args.getDouble("scaleX").toFloat())
                if (args.has("scaleY"))
                    NativeEngine.setBoneChannelKey(id, bone, 5, frame,
                        args.getDouble("scaleY").toFloat())
                if (args.has("x"))
                    NativeEngine.setBoneChannelKey(id, bone, 1, frame,
                        args.getDouble("x").toFloat())
                if (args.has("y"))
                    NativeEngine.setBoneChannelKey(id, bone, 2, frame,
                        args.getDouble("y").toFloat())
                JSONObject().put("layer", id).put("bone", bone).put("frame", frame)
            }
        },
        Tool("switch.set", "Show one child of a switch layer, by index or name, and key it.",
            schema(mapOf(
                "layer" to prop("integer", "Switch layer id"),
                "shape" to JSONObject().put("type", "string")
                    .put("description", "Child index or child layer name"),
                "frame" to prop("integer", "Frame, default the playhead")
            ), listOf("layer", "shape"))) { args ->
            onUi {
                val id = requireLayer(args)
                val children = (0 until NativeEngine.layerCount())
                    .filter { (layerField(it, 3)?.toIntOrNull() ?: -1) == id }
                require(children.isNotEmpty()) { "layer $id has no children" }
                val raw = args.get("shape")
                val index = when (raw) {
                    is Number -> raw.toInt()
                    else -> {
                        val name = raw.toString()
                        val byName = children.indexOfFirst { layerName(it) == name }
                        if (byName >= 0) byName else name.toIntOrNull() ?: -1
                    }
                }
                require(index in children.indices) {
                    "shape must be 0..${children.size - 1} or a child name"
                }
                val frame = args.optInt("frame", NativeEngine.currentFrame())
                NativeEngine.pushUndo()
                NativeEngine.setLayerChannelKey(id, NativeEngine.CH_SWITCH,
                    frame, index.toFloat())
                JSONObject().put("layer", id).put("frame", frame)
                    .put("shape", layerName(children[index]))
            }
        },
        Tool("preset.blink", "Key an eye switch blinking across the timeline.",
            schema(mapOf(
                "layer" to prop("integer", "Eye switch layer id, default the first 'eye' switch"),
                "open" to prop("integer", "Open-eye child index, default 0"),
                "closed" to prop("integer", "Closed-eye child index, default 1"),
                "start" to prop("integer", "First blink frame, default the playhead"),
                "interval" to prop("integer", "Frames between blinks, default 72"),
                "duration" to prop("integer", "Closed frames per blink, default 2"),
                "count" to prop("integer", "Number of blinks, default until timeline end")
            ))) { args ->
            onUi {
                val id = if (args.has("layer")) requireLayer(args) else {
                    var found = -1
                    for (i in 0 until NativeEngine.layerCount()) {
                        if ((layerField(i, 10) ?: "0") == "1" &&
                            layerName(i).contains("eye", ignoreCase = true)) {
                            found = i
                            break
                        }
                    }
                    require(found >= 0) { "no eye switch layer; pass layer" }
                    found
                }
                val children = NativeEngine.layerCount().let { count ->
                    (0 until count).count { (layerField(it, 3)?.toIntOrNull() ?: -1) == id }
                }
                require(children >= 2) { "layer $id needs at least two children" }
                val open = args.optInt("open", 0)
                val closed = args.optInt("closed", 1)
                require(open in 0 until children && closed in 0 until children) {
                    "open/closed must be within 0..${children - 1}"
                }
                val start = args.optInt("start", NativeEngine.currentFrame())
                val duration = args.optInt("duration", 2).coerceAtLeast(1)
                val interval = args.optInt("interval", 72)
                    .coerceAtLeast(duration + 1)
                val limit = if (args.has("count")) args.getInt("count")
                    else Int.MAX_VALUE
                val last = NativeEngine.frameCount() - 1
                NativeEngine.pushUndo()
                var frame = start
                var blinks = 0
                while (frame + duration <= last && blinks < limit && blinks < 1000) {
                    NativeEngine.setLayerChannelKey(id, NativeEngine.CH_SWITCH,
                        frame, open.toFloat())
                    NativeEngine.setLayerChannelKey(id, NativeEngine.CH_SWITCH,
                        frame + 1, closed.toFloat())
                    NativeEngine.setLayerChannelKey(id, NativeEngine.CH_SWITCH,
                        frame + duration, open.toFloat())
                    frame += interval
                    blinks++
                }
                JSONObject().put("layer", id).put("blinks", blinks)
                    .put("start", start).put("interval", interval)
            }
        },
        Tool("preset.lipsync", "Key a mouth switch through a viseme sequence.",
            schema(mapOf(
                "layer" to prop("integer", "Mouth switch layer id"),
                "start" to prop("integer", "First frame, default the playhead"),
                "sequence" to visemeSequenceSchema()
            ), listOf("layer", "sequence"))) { args ->
            onUi {
                val id = requireLayer(args)
                val children = (0 until NativeEngine.layerCount())
                    .filter { (layerField(it, 3)?.toIntOrNull() ?: -1) == id }
                require(children.isNotEmpty()) { "layer $id has no children" }
                val sequence = args.getJSONArray("sequence")
                require(sequence.length() > 0) { "sequence is empty" }
                var frame = args.optInt("start", NativeEngine.currentFrame())
                NativeEngine.pushUndo()
                var keys = 0
                for (i in 0 until sequence.length()) {
                    val item = sequence.getJSONObject(i)
                    val raw = item.get("shape")
                    val index = when (raw) {
                        is Number -> raw.toInt()
                        else -> {
                            val name = raw.toString()
                            val byName = children.indexOfFirst { layerName(it) == name }
                            if (byName >= 0) byName else name.toIntOrNull() ?: -1
                        }
                    }
                    require(index in children.indices) {
                        "viseme $i shape must be 0..${children.size - 1} or a child name"
                    }
                    val hold = item.optInt("frames", 1).coerceAtLeast(1)
                    NativeEngine.setLayerChannelKey(id, NativeEngine.CH_SWITCH,
                        frame, index.toFloat())
                    // Hold explicitly so long vowels survive step easing.
                    NativeEngine.setLayerChannelKey(id, NativeEngine.CH_SWITCH,
                        frame + hold - 1, index.toFloat())
                    frame += hold
                    keys += 2
                }
                JSONObject().put("layer", id).put("keys", keys)
                    .put("endFrame", frame - 1)
            }
        },
        Tool("vector.importSvg", "Import SVG artwork into a layer; new paths are appended.",
            schema(mapOf(
                "svg" to prop("string", "SVG document text"),
                "layer" to prop("integer", "Layer id, default the active layer")
            ), listOf("svg"))) { args ->
            onUi {
                val layer = if (args.has("layer")) requireLayer(args) else NativeEngine.activeLayer()
                NativeEngine.selectLayer(layer)
                val before = NativeEngine.vectorPathCount()
                NativeEngine.pushUndo()
                val imported = NativeEngine.vectorImportSvg(args.getString("svg"))
                JSONObject().put("layer", layer).put("imported", imported)
                    .put("firstPath", before)
                    .put("paths", NativeEngine.vectorPathCount() - before)
            }
        },
        Tool("layer.origin", "Move a layer's pivot (origin) in layer coordinates.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "x" to prop("number", "Origin x"),
                "y" to prop("number", "Origin y")
            ), listOf("layer", "x", "y"))) { args ->
            onUi {
                val id = requireLayer(args)
                NativeEngine.pushUndo()
                NativeEngine.setLayerBaseValue(id, NativeEngine.CH_ORIGIN_X,
                    args.getDouble("x").toFloat())
                NativeEngine.setLayerBaseValue(id, NativeEngine.CH_ORIGIN_Y,
                    args.getDouble("y").toFloat())
                layerJson(id)
            }
        },
        Tool("bone.add", "Add a bone from head to tail in layer space; parent nests it.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "x0" to prop("number", "Head x"),
                "y0" to prop("number", "Head y"),
                "x1" to prop("number", "Tail x"),
                "y1" to prop("number", "Tail y"),
                "parent" to prop("integer", "Parent bone index, -1 for root")
            ), listOf("layer", "x0", "y0", "x1", "y1"))) { args ->
            onUi {
                val id = requireLayer(args)
                NativeEngine.pushUndo()
                val bone = NativeEngine.addBone(id,
                    args.getDouble("x0").toFloat(), args.getDouble("y0").toFloat(),
                    args.getDouble("x1").toFloat(), args.getDouble("y1").toFloat(),
                    args.optInt("parent", -1))
                JSONObject().put("layer", id).put("bone", bone)
            }
        },
        Tool("bone.update", "Change a bone's strength, target, limits, lock or rig behaviour.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "bone" to prop("integer", "Bone index"),
                "strength" to prop("number", "Influence radius"),
                "target" to prop("integer", "Target bone index, -1 to clear"),
                "minAngle" to prop("number", "Minimum angle in radians"),
                "maxAngle" to prop("number", "Maximum angle in radians"),
                "locked" to prop("boolean", "Refuse edits to this bone"),
                "parent" to prop("integer", "Parent bone index, -1 for root"),
                "ignoredByIk" to prop("boolean", "IK solver passes through this bone"),
                "fixedAngle" to prop("boolean", "Keep rest world direction"),
                "angleControlParent" to prop("integer", "Bone whose angle this follows, -1 none"),
                "angleControlScale" to prop("number", "Angle control scale, default 1"),
                "angleControlDelay" to prop("integer", "Angle control delay in frames, default 0"),
                "posControlParent" to prop("integer",
                    "Bone whose X/Y offsets this bone gains, -1 none"),
                "posControlScale" to prop("number", "Position control scale, default 1"),
                "scaleControlParent" to prop("integer",
                    "Bone whose scale change multiplies this bone, -1 none"),
                "scaleControlScale" to prop("number", "Scale control scale, default 1"),
                "constraints" to prop("boolean", "Enable the angle limits"),
                "showLabel" to prop("boolean", "Show the bone name in the overlay")
            ), listOf("layer", "bone"))) { args ->
            onUi {
                val id = requireLayer(args)
                val bone = args.getInt("bone")
                require(bone in 0 until NativeEngine.boneCount(id)) { "bone $bone does not exist" }
                NativeEngine.pushUndo()
                if (args.has("strength"))
                    NativeEngine.setBoneStrength(id, bone, args.getDouble("strength").toFloat())
                if (args.has("target"))
                    NativeEngine.setBoneTarget(id, bone, args.getInt("target"))
                if (args.has("minAngle") || args.has("maxAngle")) {
                    val info = NativeEngine.boneInfo(id, bone).split("|")
                    val minA = if (args.has("minAngle")) args.getDouble("minAngle").toFloat()
                    else info.getOrNull(5)?.toFloatOrNull() ?: -3.14159265f
                    val maxA = if (args.has("maxAngle")) args.getDouble("maxAngle").toFloat()
                    else info.getOrNull(6)?.toFloatOrNull() ?: 3.14159265f
                    NativeEngine.setBoneLimits(id, bone, minA, maxA)
                }
                if (args.has("locked"))
                    NativeEngine.setBoneLocked(id, bone, args.getBoolean("locked"))
                if (args.has("parent"))
                    NativeEngine.setBoneParent(id, bone, args.getInt("parent"))
                if (args.has("showLabel"))
                    NativeEngine.setBoneShowLabel(id, bone, args.getBoolean("showLabel"))
                if (args.has("constraints"))
                    NativeEngine.setBoneConstraints(id, bone, args.getBoolean("constraints"))
                if (args.has("ignoredByIk"))
                    NativeEngine.setBoneIgnoredByIk(id, bone, args.getBoolean("ignoredByIk"))
                if (args.has("fixedAngle"))
                    NativeEngine.setBoneFixedAngle(id, bone, args.getBoolean("fixedAngle"))
                if (args.has("posControlParent") || args.has("posControlScale") ||
                    args.has("scaleControlParent") || args.has("scaleControlScale")) {
                    val info = NativeEngine.boneInfo(id, bone).split("|")
                    NativeEngine.setBonePosScaleControl(id, bone,
                        args.optInt("posControlParent",
                            info.getOrNull(19)?.toIntOrNull() ?: -1),
                        args.optDouble("posControlScale",
                            info.getOrNull(20)?.toFloatOrNull()?.toDouble() ?: 1.0).toFloat(),
                        args.optInt("scaleControlParent",
                            info.getOrNull(21)?.toIntOrNull() ?: -1),
                        args.optDouble("scaleControlScale",
                            info.getOrNull(22)?.toFloatOrNull()?.toDouble() ?: 1.0).toFloat())
                }
                if (args.has("angleControlParent") || args.has("angleControlScale") ||
                    args.has("angleControlDelay")) {
                    val info = NativeEngine.boneInfo(id, bone).split("|")
                    NativeEngine.setBoneAngleControl(id, bone,
                        args.optInt("angleControlParent",
                            info.getOrNull(14)?.toIntOrNull() ?: -1),
                        args.optDouble("angleControlScale",
                            info.getOrNull(15)?.toFloatOrNull()?.toDouble() ?: 1.0).toFloat(),
                        args.optInt("angleControlDelay",
                            info.getOrNull(16)?.toIntOrNull() ?: 0))
                }
                JSONObject().put("layer", id).put("bone", bone)
            }
        },
        Tool("bone.solveIK", "Solve a bone chain towards its target bone and key it.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "bone" to prop("integer", "End bone index (must have a target)"),
                "chain" to prop("integer", "Bones in the chain, default 2"),
                "frame" to prop("integer", "Frame, default the playhead")
            ), listOf("layer", "bone"))) { args ->
            onUi {
                val id = requireLayer(args)
                val bone = args.getInt("bone")
                require(bone in 0 until NativeEngine.boneCount(id)) { "bone $bone does not exist" }
                val frame = args.optInt("frame", NativeEngine.currentFrame())
                NativeEngine.pushUndo()
                val keyed = NativeEngine.solveIK(id, bone,
                    args.optInt("chain", 2).coerceIn(1, 8), frame)
                JSONObject().put("layer", id).put("bone", bone)
                    .put("frame", frame).put("keyed", keyed)
            }
        },
        Tool("bone.solveIKRange", "Bake IK solutions over a whole frame range (foot controls).",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "bone" to prop("integer", "End bone index (must have a target)"),
                "chain" to prop("integer", "Bones in the chain, default 2"),
                "start" to prop("integer", "First frame, default the playhead"),
                "end" to prop("integer", "Last frame, default the timeline end")
            ), listOf("layer", "bone"))) { args ->
            onUi {
                val id = requireLayer(args)
                val bone = args.getInt("bone")
                require(bone in 0 until NativeEngine.boneCount(id)) { "bone $bone does not exist" }
                val chain = args.optInt("chain", 2)
                val start = args.optInt("start", NativeEngine.currentFrame())
                val end = args.optInt("end", NativeEngine.frameCount() - 1)
                require(end >= start) { "end frame is before the start frame" }
                NativeEngine.pushUndo()
                var solved = 0
                var frame = start
                while (frame <= end && solved < 2000) {
                    if (NativeEngine.solveIK(id, bone, chain, frame) > 0) solved++
                    frame++
                }
                JSONObject().put("layer", id).put("bone", bone)
                    .put("start", start).put("end", end).put("solved", solved)
            }
        },
        Tool("bone.dynamics", "Bake spring dynamics into a bone channel.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "bone" to prop("integer", "Bone index"),
                "channel" to prop("integer",
                    "0 angle (default), 1 position x, 2 position y, 3 scale"),
                "stiffness" to prop("number", "0..1 spring stiffness, default 0.15"),
                "damping" to prop("integer", "0..100 damping, default 30")
            ), listOf("layer", "bone"))) { args ->
            onUi {
                val id = requireLayer(args)
                val bone = args.getInt("bone")
                require(bone in 0 until NativeEngine.boneCount(id)) { "bone $bone does not exist" }
                val channel = args.optInt("channel", 0).coerceIn(0, 3)
                NativeEngine.pushUndo()
                val frames = NativeEngine.bakeBoneDynamicsChannel(id, bone, channel,
                    args.optDouble("stiffness", 0.15).toFloat(),
                    args.optInt("damping", 30))
                JSONObject().put("layer", id).put("bone", bone)
                    .put("channel", channel).put("frames", frames)
            }
        },
        Tool("bone.delete", "Delete a bone; its children inherit its parent.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "bone" to prop("integer", "Bone index")
            ), listOf("layer", "bone"))) { args ->
            onUi {
                val id = requireLayer(args)
                NativeEngine.pushUndo()
                NativeEngine.deleteBone(id, args.getInt("bone"))
                JSONObject().put("layer", id).put("bones", NativeEngine.boneCount(id))
            }
        },
        Tool("bone.influence", "Set how far a bone pulls points (paper units).",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "bone" to prop("integer", "Bone index"),
                "strength" to prop("number", "Influence radius")
            ), listOf("layer", "bone", "strength"))) { args ->
            onUi {
                val id = requireLayer(args)
                NativeEngine.pushUndo()
                NativeEngine.setBoneStrength(id, args.getInt("bone"),
                    args.getDouble("strength").toFloat())
                JSONObject().put("layer", id).put("bone", args.getInt("bone"))
            }
        },
        Tool("particle.configure", "Turn a layer into a particle emitter or change its settings.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "enabled" to prop("boolean", "Emit particles"),
                "rate" to prop("number", "Particles per second"),
                "lifetime" to prop("number", "Seconds alive"),
                "speed" to prop("number", "Paper units per second"),
                "angle" to prop("number", "Emission angle in radians"),
                "spread" to prop("number", "Cone spread in radians"),
                "gravity" to prop("number", "Paper units/s^2 downward"),
                "size" to prop("number", "Particle radius in paper units"),
                "color" to prop("integer", "Particle ARGB colour")
            ), listOf("layer"))) { args ->
            onUi {
                val id = requireLayer(args)
                val cur = (NativeEngine.layerInfo(id).split("|").getOrNull(20)
                    ?: "20,2,0.2,-1.5708,0.6,0.2,0.01,-4378654,1").split(",")
                    .mapNotNull { it.toFloatOrNull() }
                fun curAt(i: Int, fallback: Float): Float = cur.getOrNull(i) ?: fallback
                NativeEngine.pushUndo()
                if (args.has("enabled"))
                    NativeEngine.setParticleLayer(id, args.getBoolean("enabled"))
                if (args.has("rate") || args.has("lifetime") || args.has("speed") ||
                    args.has("angle") || args.has("spread") || args.has("gravity") ||
                    args.has("size") || args.has("color")) {
                    NativeEngine.setParticleSettings(id,
                        args.optDouble("rate", curAt(0, 20f).toDouble()).toFloat(),
                        args.optDouble("lifetime", curAt(1, 2f).toDouble()).toFloat(),
                        args.optDouble("speed", curAt(2, 0.2f).toDouble()).toFloat(),
                        args.optDouble("angle", curAt(3, -1.5708f).toDouble()).toFloat(),
                        args.optDouble("spread", curAt(4, 0.6f).toDouble()).toFloat(),
                        args.optDouble("gravity", curAt(5, 0.2f).toDouble()).toFloat(),
                        args.optDouble("size", curAt(6, 0.01f).toDouble()).toFloat(),
                        args.optInt("color", curAt(7, 0xFF424242.toFloat()).toInt()))
                }
                JSONObject().put("layer", id)
                    .put("particles", (NativeEngine.layerInfo(id).split("|")
                        .getOrNull(19) ?: "0") == "1")
            }
        },
        Tool("layercomp.list", "Layer comps (visibility/opacity snapshots).",
            schema(emptyMap())) {
            onUi {
                val arr = JSONArray()
                for (i in 0 until NativeEngine.layerCompCount()) {
                    val info = NativeEngine.layerCompInfo(i).split("|")
                    arr.put(JSONObject()
                        .put("index", i)
                        .put("name", info.getOrNull(0) ?: "")
                        .put("entries", info.getOrNull(1)?.toIntOrNull() ?: 0))
                }
                JSONObject().put("comps", arr)
            }
        },
        Tool("layercomp.capture", "Capture current layer visibility/opacity as a comp.",
            schema(mapOf("name" to prop("string", "Comp name")))) { args ->
            onUi {
                NativeEngine.pushUndo()
                val index = NativeEngine.captureLayerComp(
                    args.optString("name", "Comp ${NativeEngine.layerCompCount() + 1}"))
                JSONObject().put("index", index)
            }
        },
        Tool("layercomp.apply", "Apply a layer comp by layer name.",
            schema(mapOf("index" to prop("integer", "Comp index")), listOf("index"))) { args ->
            onUi {
                val index = args.getInt("index")
                require(index in 0 until NativeEngine.layerCompCount())
                    { "comp $index does not exist" }
                NativeEngine.pushUndo()
                val applied = NativeEngine.applyLayerComp(index)
                JSONObject().put("index", index).put("applied", applied)
            }
        },
        Tool("layercomp.remove", "Delete a layer comp.",
            schema(mapOf("index" to prop("integer", "Comp index")), listOf("index"))) { args ->
            onUi {
                NativeEngine.pushUndo()
                NativeEngine.removeLayerComp(args.getInt("index"))
                JSONObject().put("comps", NativeEngine.layerCompCount())
            }
        },
        Tool("style.list", "Named fill/stroke styles shared by shapes.", schema(emptyMap())) {
            onUi {
                val arr = JSONArray()
                for (i in 0 until NativeEngine.styleCount()) {
                    val info = NativeEngine.styleInfo(i).split("|")
                    arr.put(JSONObject()
                        .put("index", i)
                        .put("name", info.getOrNull(0) ?: "")
                        .put("fill", info.getOrNull(1)?.toIntOrNull() ?: 0)
                        .put("stroke", info.getOrNull(2)?.toIntOrNull() ?: 0)
                        .put("width", info.getOrNull(3)?.toFloatOrNull() ?: 0f)
                        .put("hasFill", (info.getOrNull(4) ?: "0") == "1")
                        .put("hasOutline", (info.getOrNull(5) ?: "1") == "1")
                        .put("defineFill", (info.getOrNull(6) ?: "1") == "1")
                        .put("defineStroke", (info.getOrNull(7) ?: "1") == "1")
                        .put("defineWidth", (info.getOrNull(8) ?: "1") == "1"))
                }
                JSONObject().put("styles", arr)
            }
        },
        Tool("style.add", "Create a named style; returns its index.",
            schema(mapOf(
                "name" to prop("string", "Style name"),
                "fill" to prop("integer", "Fill ARGB colour"),
                "stroke" to prop("integer", "Stroke ARGB colour"),
                "width" to prop("number", "Stroke width in paper units"),
                "hasFill" to prop("boolean", "Fill the shape"),
                "hasOutline" to prop("boolean", "Draw the outline")
            ), listOf("name"))) { args ->
            onUi {
                NativeEngine.pushUndo()
                val index = NativeEngine.addStyle(args.getString("name"))
                if (args.has("fill") || args.has("stroke") || args.has("width") ||
                    args.has("hasFill") || args.has("hasOutline")) {
                    val cur = NativeEngine.styleInfo(index).split("|")
                    NativeEngine.setStyle(index,
                        args.optInt("fill", cur.getOrNull(1)?.toIntOrNull() ?: 0xFF000000.toInt()),
                        args.optInt("stroke", cur.getOrNull(2)?.toIntOrNull() ?: 0xFF000000.toInt()),
                        args.optDouble("width", cur.getOrNull(3)?.toFloatOrNull()?.toDouble()
                            ?: 0.002).toFloat(),
                        args.optBoolean("hasFill", (cur.getOrNull(4) ?: "0") == "1"),
                        args.optBoolean("hasOutline", (cur.getOrNull(5) ?: "1") == "1"))
                }
                JSONObject().put("index", index)
            }
        },
        Tool("style.update", "Change a style; every shape using it restyles.",
            schema(mapOf(
                "index" to prop("integer", "Style index"),
                "fill" to prop("integer", "Fill ARGB colour"),
                "stroke" to prop("integer", "Stroke ARGB colour"),
                "width" to prop("number", "Stroke width in paper units"),
                "hasFill" to prop("boolean", "Fill the shape"),
                "hasOutline" to prop("boolean", "Draw the outline"),
                "defineFill" to prop("boolean", "Style overrides the fill colour"),
                "defineStroke" to prop("boolean", "Style overrides the stroke colour"),
                "defineWidth" to prop("boolean", "Style overrides the line width")
            ), listOf("index"))) { args ->
            onUi {
                val index = args.getInt("index")
                require(index in 0 until NativeEngine.styleCount()) { "style $index does not exist" }
                val cur = NativeEngine.styleInfo(index).split("|")
                NativeEngine.pushUndo()
                NativeEngine.setStyle(index,
                    args.optInt("fill", cur.getOrNull(1)?.toIntOrNull() ?: 0xFF000000.toInt()),
                    args.optInt("stroke", cur.getOrNull(2)?.toIntOrNull() ?: 0xFF000000.toInt()),
                    args.optDouble("width", cur.getOrNull(3)?.toFloatOrNull()?.toDouble()
                        ?: 0.002).toFloat(),
                    args.optBoolean("hasFill", (cur.getOrNull(4) ?: "0") == "1"),
                    args.optBoolean("hasOutline", (cur.getOrNull(5) ?: "1") == "1"))
                if (args.has("defineFill") || args.has("defineStroke") || args.has("defineWidth"))
                    NativeEngine.setStyleDefines(index,
                        args.optBoolean("defineFill", (cur.getOrNull(6) ?: "1") == "1"),
                        args.optBoolean("defineStroke", (cur.getOrNull(7) ?: "1") == "1"),
                        args.optBoolean("defineWidth", (cur.getOrNull(8) ?: "1") == "1"))
                JSONObject().put("index", index)
            }
        },
        Tool("style.remove", "Delete a style; shapes using it keep their last look.",
            schema(mapOf("index" to prop("integer", "Style index")), listOf("index"))) { args ->
            onUi {
                NativeEngine.pushUndo()
                NativeEngine.removeStyle(args.getInt("index"))
                JSONObject().put("styles", NativeEngine.styleCount())
            }
        },
        Tool("style.apply", "Attach a style to the selected shape, or -1 to detach.",
            schema(mapOf(
                "style" to prop("integer", "Style index, -1 to detach"),
                "path" to prop("integer", "Path id, default the selected shape")
            ), listOf("style"))) { args ->
            onUi {
                val path = if (args.has("path")) args.getInt("path")
                    else NativeEngine.vectorSelectedPath()
                require(path >= 0) { "select a shape first" }
                NativeEngine.pushUndo()
                NativeEngine.setPathStyle(path, args.getInt("style"))
                JSONObject().put("path", path).put("style", NativeEngine.pathStyle(path))
            }
        },
        Tool("point.list", "Anchors of a layer's paths with their stable ids and positions.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id, default the active layer")
            ))) { args ->
            onUi {
                val layer = if (args.has("layer")) requireLayer(args) else NativeEngine.activeLayer()
                val paths = JSONArray()
                for (pi in 0 until NativeEngine.vectorPathCount()) {
                    if (NativeEngine.vectorPathLayer(pi) != layer) continue
                    val data = NativeEngine.vectorAnchorData(pi)
                    val uids = NativeEngine.vectorAnchorUids(pi)
                    val anchors = JSONArray()
                    for (i in uids.indices) {
                        val o = i * 8
                        if (o + 1 >= data.size) break
                        anchors.put(JSONObject().put("uid", uids[i])
                            .put("x", data[o]).put("y", data[o + 1])
                            .put("width", NativeEngine.vectorPointWidth(pi, i)))
                    }
                    paths.put(JSONObject().put("path", pi).put("anchors", anchors))
                }
                JSONObject().put("layer", layer).put("paths", paths)
            }
        },
        Tool("point.key", "Key anchor position channels at a frame.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "frame" to prop("integer", "Frame, default the playhead"),
                "points" to JSONObject()
                    .put("type", "array")
                    .put("description", "Anchor keys to set")
                    .put("items", JSONObject()
                        .put("type", "object")
                        .put("properties", JSONObject()
                            .put("uid", prop("integer", "Anchor uid from point.list"))
                            .put("x", prop("number", "X position"))
                            .put("y", prop("number", "Y position"))
                            .put("width", prop("number",
                                "Stroke width; 0 inherits the path width")))
                        .put("required", JSONArray().put("uid")))
            ), listOf("layer", "points"))) { args ->
            onUi {
                val layer = requireLayer(args)
                val frame = args.optInt("frame", NativeEngine.currentFrame())
                val points = args.getJSONArray("points")
                NativeEngine.pushUndo()
                var count = 0
                for (i in 0 until points.length()) {
                    val point = points.getJSONObject(i)
                    val uid = point.getInt("uid")
                    if (point.has("x")) {
                        NativeEngine.setPointChannelKey(layer, uid, 0, frame,
                            point.getDouble("x").toFloat())
                        count++
                    }
                    if (point.has("y")) {
                        NativeEngine.setPointChannelKey(layer, uid, 1, frame,
                            point.getDouble("y").toFloat())
                        count++
                    }
                    if (point.has("width")) {
                        NativeEngine.setPointChannelKey(layer, uid, 2, frame,
                            point.getDouble("width").toFloat())
                        count++
                    }
                }
                NativeEngine.selectFrame(NativeEngine.currentFrame())
                JSONObject().put("layer", layer).put("frame", frame).put("keys", count)
            }
        },
        Tool("point.bind", "Rigid-bind anchors to a bone, or -1 for automatic weights.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "bone" to prop("integer", "Bone index of the layer's skeleton, -1 to unbind"),
                "uids" to JSONObject().put("type", "array")
                    .put("description", "Anchor uids from point.list")
                    .put("items", JSONObject().put("type", "integer"))
            ), listOf("layer", "uids"))) { args ->
            onUi {
                val layer = requireLayer(args)
                val bone = args.optInt("bone", -1)
                val uids = args.getJSONArray("uids")
                NativeEngine.pushUndo()
                for (i in 0 until uids.length())
                    NativeEngine.setPointBinding(layer, uids.getInt(i), bone)
                JSONObject().put("layer", layer).put("bone", bone)
                    .put("points", uids.length())
            }
        },
        Tool("point.weight", "Set one bone's weight on an anchor; 0 removes it.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "uid" to prop("integer", "Anchor uid from point.list"),
                "bone" to prop("integer", "Bone index"),
                "weight" to prop("number", "Weight; weights are normalised per point")
            ), listOf("layer", "uid", "bone", "weight"))) { args ->
            onUi {
                val layer = requireLayer(args)
                val uid = args.getInt("uid")
                NativeEngine.pushUndo()
                NativeEngine.setPointWeight(layer, uid, args.getInt("bone"),
                    args.getDouble("weight").toFloat())
                JSONObject().put("layer", layer).put("uid", uid)
                    .put("bone", args.getInt("bone"))
            }
        },
        Tool("point.clear", "Delete every point key at a frame.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "frame" to prop("integer", "Frame, default the playhead")
            ), listOf("layer"))) { args ->
            onUi {
                val layer = requireLayer(args)
                val frame = args.optInt("frame", NativeEngine.currentFrame())
                NativeEngine.pushUndo()
                NativeEngine.removePointKeysAt(layer, frame)
                NativeEngine.selectFrame(NativeEngine.currentFrame())
                JSONObject().put("layer", layer).put("frame", frame)
            }
        },
        Tool("camera.info", "Camera pan, zoom, rotation and keys.",
            schema(mapOf("frame" to prop("integer", "Frame, default the playhead")))) { args ->
            onUi {
                val frame = args.optInt("frame", NativeEngine.currentFrame())
                JSONObject()
                    .put("x", NativeEngine.cameraValue(0, frame))
                    .put("y", NativeEngine.cameraValue(1, frame))
                    .put("zoom", NativeEngine.cameraValue(2, frame))
                    .put("rotation", NativeEngine.cameraValue(3, frame))
                    .put("pan", NativeEngine.cameraValue(4, frame))
                    .put("tilt", NativeEngine.cameraValue(5, frame))
                    .put("shake", NativeEngine.cameraShake())
                    .put("keys", NativeEngine.cameraKeyString())
            }
        },
        Tool("camera.key", "Key camera pan, zoom or rotation at a frame.",
            schema(mapOf(
                "frame" to prop("integer", "Frame, default the playhead"),
                "x" to prop("number", "Pan x"),
                "y" to prop("number", "Pan y"),
                "zoom" to prop("number", "Zoom"),
                "rotation" to prop("number", "Rotation in radians"),
                "pan" to prop("number", "Pan angle in radians (depth parallax)"),
                "tilt" to prop("number", "Tilt angle in radians (depth parallax)")
            ))) { args ->
            onUi {
                val frame = args.optInt("frame", NativeEngine.currentFrame())
                val channels = listOf("x" to 0, "y" to 1, "zoom" to 2, "rotation" to 3,
                    "pan" to 4, "tilt" to 5)
                NativeEngine.pushUndo()
                var count = 0
                for ((name, ch) in channels) {
                    if (!args.has(name)) continue
                    NativeEngine.setCameraKey(ch, frame, args.getDouble(name).toFloat())
                    count++
                }
                JSONObject().put("frame", frame).put("channels", count)
            }
        },
        Tool("action.list", "Named actions and their length.", schema(emptyMap())) {
            onUi {
                val arr = JSONArray()
                for (i in 0 until NativeEngine.actionCount()) {
                    val info = NativeEngine.actionInfo(i).split("|")
                    arr.put(JSONObject().put("id", i)
                        .put("name", info.getOrNull(0) ?: "")
                        .put("length", info.getOrNull(1)?.toIntOrNull() ?: 0)
                        .put("keys", info.getOrNull(2)?.toIntOrNull() ?: 0))
                }
                JSONObject().put("actions", arr)
            }
        },
        Tool("action.capture", "Capture the keys of a frame range as a named action.",
            schema(mapOf(
                "name" to prop("string", "Action name"),
                "start" to prop("integer", "First frame"),
                "end" to prop("integer", "Last frame")
            ), listOf("start", "end"))) { args ->
            onUi {
                NativeEngine.pushUndo()
                val id = NativeEngine.captureAction(args.optString("name", "Action"),
                    args.getInt("start"), args.getInt("end"))
                JSONObject().put("action", id)
            }
        },
        Tool("action.apply", "Stamp an action's keys at a frame.",
            schema(mapOf(
                "action" to prop("integer", "Action id"),
                "frame" to prop("integer", "Target frame, default the playhead")
            ), listOf("action"))) { args ->
            onUi {
                val id = args.getInt("action")
                require(id in 0 until NativeEngine.actionCount()) { "action $id does not exist" }
                val frame = args.optInt("frame", NativeEngine.currentFrame())
                NativeEngine.pushUndo()
                NativeEngine.applyAction(id, frame)
                JSONObject().put("action", id).put("frame", frame)
            }
        },
        Tool("action.cycle", "Repeat an action across a frame range (walk/blink loops).",
            schema(mapOf(
                "action" to prop("integer", "Action id"),
                "start" to prop("integer", "First frame, default the playhead"),
                "end" to prop("integer", "Last frame, default the timeline end"),
                "spacing" to prop("integer",
                    "Frames between repeats, default the action length plus one")
            ), listOf("action"))) { args ->
            onUi {
                val id = args.getInt("action")
                require(id in 0 until NativeEngine.actionCount()) { "action $id does not exist" }
                val info = NativeEngine.actionInfo(id).split("|")
                val length = info.getOrNull(1)?.toIntOrNull() ?: 0
                val first = args.optInt("start", NativeEngine.currentFrame())
                val last = args.optInt("end", NativeEngine.frameCount() - 1)
                val step = args.optInt("spacing", length + 1).coerceAtLeast(1)
                require(last >= first) { "end frame is before the start frame" }
                NativeEngine.pushUndo()
                var frame = first
                var repeats = 0
                while (frame <= last && repeats < 1000) {
                    NativeEngine.applyAction(id, frame)
                    frame += step
                    repeats++
                }
                JSONObject().put("action", id).put("start", first)
                    .put("end", last).put("spacing", step).put("repeats", repeats)
            }
        },
        Tool("action.replace", "Recapture a frame range over an existing action.",
            schema(mapOf(
                "action" to prop("integer", "Action id"),
                "start" to prop("integer", "First frame, default the playhead"),
                "end" to prop("integer",
                    "Last frame, default start plus the action length")
            ), listOf("action"))) { args ->
            onUi {
                val id = args.getInt("action")
                require(id in 0 until NativeEngine.actionCount()) { "action $id does not exist" }
                val length = NativeEngine.actionInfo(id).split("|")
                    .getOrNull(1)?.toIntOrNull() ?: 0
                val start = args.optInt("start", NativeEngine.currentFrame())
                val end = args.optInt("end", start + length)
                NativeEngine.pushUndo()
                NativeEngine.replaceAction(id, start, end)
                JSONObject().put("action", id).put("start", start).put("end", end)
            }
        },
        Tool("action.rename", "Rename an action.",
            schema(mapOf(
                "action" to prop("integer", "Action id"),
                "name" to prop("string", "New name")
            ), listOf("action", "name"))) { args ->
            onUi {
                val id = args.getInt("action")
                require(id in 0 until NativeEngine.actionCount()) { "action $id does not exist" }
                NativeEngine.pushUndo()
                NativeEngine.renameAction(id, args.getString("name"))
                JSONObject().put("action", id).put("name", args.getString("name"))
            }
        },
        Tool("action.delete", "Delete an action.",
            schema(mapOf("action" to prop("integer", "Action id")), listOf("action"))) { args ->
            onUi {
                val id = args.getInt("action")
                require(id in 0 until NativeEngine.actionCount()) { "action $id does not exist" }
                NativeEngine.pushUndo()
                NativeEngine.deleteAction(id)
                JSONObject().put("actions", NativeEngine.actionCount())
            }
        },
        Tool("bone.smartAction",
            "Bind a bone angle to an action (smart bone); -1 turns it off.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "bone" to prop("integer", "Bone index"),
                "action" to prop("integer", "Action id, -1 to turn off")
            ), listOf("layer", "bone", "action"))) { args ->
            onUi {
                val layer = requireLayer(args)
                val bone = args.getInt("bone")
                require(bone in 0 until NativeEngine.boneCount(layer)) { "bone $bone does not exist" }
                val action = args.getInt("action")
                require(action < 0 || action < NativeEngine.actionCount()) { "action $action does not exist" }
                NativeEngine.pushUndo()
                NativeEngine.setBoneSmartAction(layer, bone, action)
                JSONObject().put("layer", layer).put("bone", bone).put("action", action)
            }
        },
        Tool("bone.actionConstraint",
            "Add a Blender-style Action constraint: driver channel (0 angle, 1 X, 2 Y, " +
                "3 scale, 4 scaleX, 5 scaleY) over [min,max] plays the action over " +
                "[start,end] frames. Stack several (e.g. X drives the head turn, Y the up/down).",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "bone" to prop("integer", "Bone index (the driver bone)"),
                "action" to prop("integer", "Action id"),
                "channel" to prop("integer", "Driver channel 0-5, default 1 (X location)"),
                "min" to prop("number", "Driver range minimum, e.g. -1"),
                "max" to prop("number", "Driver range maximum, e.g. 1"),
                "start" to prop("integer", "Action frame start, e.g. 0"),
                "end" to prop("integer", "Action frame end, e.g. 40"),
                "influence" to prop("number", "Blend influence 0..1, default 1")
            ), listOf("layer", "bone", "action"))) { args ->
            onUi {
                val layer = requireLayer(args)
                val bone = args.getInt("bone")
                require(bone in 0 until NativeEngine.boneCount(layer)) { "bone $bone does not exist" }
                val action = args.getInt("action")
                require(action in 0 until NativeEngine.actionCount()) { "action $action does not exist" }
                NativeEngine.pushUndo()
                NativeEngine.addBoneActionConstraint(
                    layer, bone, action,
                    args.optInt("channel", 1),
                    args.optDouble("min", -1.0).toFloat(),
                    args.optDouble("max", 1.0).toFloat(),
                    args.optInt("start", 0),
                    args.optInt("end", 40),
                    args.optDouble("influence", 1.0).toFloat()
                )
                JSONObject().put("layer", layer).put("bone", bone).put("action", action)
                    .put("constraints", NativeEngine.boneActionConstraintCount(layer, bone))
            }
        },
        Tool("bone.removeActionConstraint",
            "Remove an Action constraint from a bone by index.",
            schema(mapOf(
                "layer" to prop("integer", "Layer id"),
                "bone" to prop("integer", "Bone index"),
                "index" to prop("integer", "Constraint index")
            ), listOf("layer", "bone", "index"))) { args ->
            onUi {
                val layer = requireLayer(args)
                val bone = args.getInt("bone")
                require(bone in 0 until NativeEngine.boneCount(layer)) { "bone $bone does not exist" }
                NativeEngine.pushUndo()
                val left = NativeEngine.removeBoneActionConstraint(layer, bone, args.getInt("index"))
                JSONObject().put("layer", layer).put("bone", bone).put("remaining", left)
            }
        },
        Tool("character.spawn",
            "Create a rigged character: one layer per part with SVG artwork, parenting, pivots and z order.",
            schema(mapOf(
                "parts" to JSONObject()
                    .put("type", "array")
                    .put("description", "Parts to create, back to front")
                    .put("items", JSONObject()
                        .put("type", "object")
                        .put("properties", JSONObject()
                            .put("id", prop("string", "Part id, also the layer name"))
                            .put("svg", prop("string", "SVG document text for this part"))
                            .put("parent", prop("string", "Parent part id"))
                            .put("pivot", JSONObject().put("type", "array")
                                .put("description", "Pivot inside the part bounds, default [0.5,0.5]"))
                            .put("z", prop("integer", "Stacking order, higher is on top")))
                        .put("required", JSONArray().put("id").put("svg")))
            ), listOf("parts"))) { args ->
            onUi {
                val array = args.getJSONArray("parts")
                val sources = ArrayList<CharacterLibrary.PartSource>()
                for (i in 0 until array.length()) {
                    val part = array.getJSONObject(i)
                    val pivot = part.optJSONArray("pivot")
                    sources.add(CharacterLibrary.PartSource(
                        CharacterLibrary.Part(
                            id = part.optString("id", "part${i + 1}"),
                            file = "",
                            parent = if (part.isNull("parent")) null
                            else part.optString("parent").takeIf { it.isNotBlank() },
                            pivotX = pivot?.optDouble(0, 0.5)?.toFloat() ?: 0.5f,
                            pivotY = pivot?.optDouble(1, 0.5)?.toFloat() ?: 0.5f,
                            z = part.optInt("z", i)
                        ),
                        part.getString("svg")))
                }
                NativeEngine.pushUndo()
                val placed = CharacterLibrary.spawn(sources)
                JSONObject().put("parts", placed).put("layers", NativeEngine.layerCount())
            }
        },
        Tool("render.export", "Render the whole project to an MP4 and return its path.",
            schema(mapOf(
                "width" to prop("integer", "Video width, default the project width"),
                "height" to prop("integer", "Video height, default the project height"),
                "fps" to prop("integer", "Frames per second, default the project fps")
            ))) { args ->
            val (frames, w, h, rate) = onUi {
                listOf(NativeEngine.frameCount(),
                    args.optInt("width", NativeEngine.projectWidth()),
                    args.optInt("height", NativeEngine.projectHeight()),
                    args.optInt("fps", NativeEngine.projectFps()))
            }
            require(frames > 0) { "the project has no frames" }
            val out = File(Paths.exports(context), "mcp_${System.currentTimeMillis()}.mp4")
            // Encoding runs here on the MCP thread; only the native frame draw
            // is posted to the UI thread, one short call per frame.
            val result = VideoExporter.export(out, w, h, rate, frames,
                frameRenderer = { bmp, index -> onUi { NativeEngine.renderClean(bmp, index) } })
            if (!result.ok) {
                out.delete()
                throw IllegalStateException("video export failed: ${result.message}")
            }
            JSONObject().put("path", out.absolutePath).put("frames", frames)
                .put("fps", rate).put("width", w).put("height", h)
        },
        Tool("project.repair", "Weld, close and clean up shapes; returns what changed.",
            schema(emptyMap())) {
            onUi {
                NativeEngine.pushUndo()
                JSONObject().put("report", NativeEngine.repairProject())
            }
        },
        Tool("project.save", "Save the project and return the file path.",
            schema(mapOf("name" to prop("string", "Project name")))) { args ->
            onUi {
                val name = args.optString("name", NativeEngine.projectName())
                val file = ProjectStore.save(context, NativeEngine.serializeProject(), name)
                JSONObject().put("path", file.absolutePath)
            }
        }
    )

    fun names(): JSONArray {
        val arr = JSONArray()
        for (tool in toolList) arr.put(tool.name)
        return arr
    }

    /** Tool descriptors for `tools/list`. */
    fun describe(): JSONArray {
        val arr = JSONArray()
        for (tool in toolList) {
            arr.put(JSONObject()
                .put("name", tool.name)
                .put("description", tool.description)
                .put("inputSchema", tool.schema))
        }
        return arr
    }

    /** Runs one tool; the result is JSON text (or a plain string). */
    fun call(name: String, args: JSONObject): String {
        val tool = toolList.firstOrNull { it.name == name }
            ?: throw IllegalArgumentException("unknown tool '$name'")
        val value = tool.run(args)
        // The call runs on the server thread; the editor refresh must run on
        // the UI thread, and only if an editor is visible.
        main.post { McpHost.editorRefresh?.invoke() }
        return if (value is String) value else value.toString()
    }
}
