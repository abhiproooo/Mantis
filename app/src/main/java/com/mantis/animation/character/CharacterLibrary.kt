package com.mantis.animation.character

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.mantis.animation.nativebridge.NativeEngine
import org.json.JSONObject

/**
 * Loads a character folder picked with SAF.
 *
 * The manifest is the `character.json` described in the project workflow:
 * `{ id, name, views, parts: { front: [ { id, file, parent, pivot, z } ] } }`.
 * Every part SVG is authored in the view's shared coordinate space, so the
 * engine's viewBox fitting places all parts in register. A part's `pivot` is
 * normalised inside that part's own bounds and becomes the layer origin, which
 * is what the part rotates around when it is parented into the rig.
 *
 * Expressions and mouths are not created yet: the manifest example names slots
 * (`eyes_open`) without saying where their files live, so guessing a layout
 * would be worse than leaving it out.
 */
object CharacterLibrary {

    data class Part(
        val id: String,
        val file: String,
        val parent: String?,
        val pivotX: Float,
        val pivotY: Float,
        val z: Int
    )

    data class Manifest(
        val id: String,
        val name: String,
        val views: List<String>,
        val parts: Map<String, List<Part>>
    )

    data class PartSource(val part: Part, val svg: String)

    /** Reads character.json from the picked folder, or null when it is not there. */
    fun readManifest(context: Context, tree: Uri): Pair<DocumentFile, Manifest>? {
        val root = DocumentFile.fromTreeUri(context, tree) ?: return null
        val jsonFile = root.findFile("character.json") ?: return null
        val text = context.contentResolver.openInputStream(jsonFile.uri)
            ?.bufferedReader()?.use { it.readText() } ?: return null
        return try {
            root to parse(JSONObject(text))
        } catch (t: Throwable) {
            null
        }
    }

    fun parse(json: JSONObject): Manifest {
        val partsObj = json.optJSONObject("parts") ?: JSONObject()
        val views = partsObj.keys().asSequence().toList()
        val parts = HashMap<String, List<Part>>()
        for (view in views) {
            val array = partsObj.optJSONArray(view) ?: continue
            val list = ArrayList<Part>()
            for (i in 0 until array.length()) {
                val p = array.optJSONObject(i) ?: continue
                val pivot = p.optJSONArray("pivot")
                list.add(Part(
                    id = p.optString("id"),
                    file = p.optString("file"),
                    parent = if (p.isNull("parent")) null
                    else p.optString("parent").takeIf { it.isNotBlank() },
                    pivotX = pivot?.optDouble(0, 0.5)?.toFloat() ?: 0.5f,
                    pivotY = pivot?.optDouble(1, 0.5)?.toFloat() ?: 0.5f,
                    z = p.optInt("z", 0)
                ))
            }
            parts[view] = list
        }
        return Manifest(json.optString("id"), json.optString("name", json.optString("id")),
            views, parts)
    }

    /**
     * Reads the SVGs of one view. Missing files come back separately so the UI
     * can report them instead of silently dropping a limb.
     */
    fun readParts(context: Context, root: DocumentFile, manifest: Manifest,
                  view: String): Pair<List<PartSource>, List<String>> {
        val sources = ArrayList<PartSource>()
        val missing = ArrayList<String>()
        for (part in manifest.parts[view].orEmpty()) {
            val svg = resolve(root, part.file)?.let { file ->
                context.contentResolver.openInputStream(file.uri)
                    ?.bufferedReader()?.use { it.readText() }
            }
            if (svg == null) missing.add(part.file) else sources.add(PartSource(part, svg))
        }
        return sources to missing
    }

    private fun resolve(root: DocumentFile, path: String): DocumentFile? {
        var current: DocumentFile = root
        for (segment in path.split('/')) {
            if (segment.isBlank()) continue
            current = current.findFile(segment) ?: return null
        }
        return current
    }

    /**
     * Creates one layer per part, parents them, imports the artwork and sets
     * each origin to its pivot. Runs on the UI thread because it drives the
     * native engine. Returns how many parts were placed.
     */
    fun spawn(sources: List<PartSource>): Int {
        if (sources.isEmpty()) return 0
        // z ascending: a higher z ends up later in the layer list, on top.
        val ordered = sources.sortedBy { it.part.z }
        val ids = LinkedHashMap<String, Int>()
        for (source in ordered) {
            val id = NativeEngine.addLayer()
            NativeEngine.renameLayer(id, source.part.id.ifBlank { "part" })
            ids[source.part.id] = id
        }
        var placed = 0
        for (source in ordered) {
            val id = ids[source.part.id] ?: continue
            NativeEngine.setLayerParent(id, source.part.parent?.let { ids[it] } ?: -1)
            NativeEngine.selectLayer(id)
            val before = NativeEngine.vectorPathCount()
            NativeEngine.vectorImportSvg(source.svg)
            val after = NativeEngine.vectorPathCount()
            if (after <= before) continue
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            for (pi in before until after) {
                val b = NativeEngine.vectorPathBounds(pi)
                if (b.size < 4) continue
                minX = minOf(minX, b[0]); minY = minOf(minY, b[1])
                maxX = maxOf(maxX, b[2]); maxY = maxOf(maxY, b[3])
            }
            if (minX <= maxX && minY <= maxY) {
                NativeEngine.setLayerBaseValue(id, NativeEngine.CH_ORIGIN_X,
                    minX + source.part.pivotX * (maxX - minX))
                NativeEngine.setLayerBaseValue(id, NativeEngine.CH_ORIGIN_Y,
                    minY + source.part.pivotY * (maxY - minY))
            }
            placed++
        }
        if (ids.isNotEmpty()) NativeEngine.selectLayer(ids.values.last())
        return placed
    }
}
