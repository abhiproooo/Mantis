package com.mantis.animation.addons

import android.content.Context
import com.mantis.animation.Paths
import org.json.JSONObject

data class AddonManifest(
    val id: String,
    val name: String,
    val version: String,
    val type: String,
    val description: String,
    val promptTemplate: String,
    val endpoint: String,
    val enabledByDefault: Boolean,
    val source: String
)

object AddonManager {
    private const val PREFS = "mantis_addons"

    fun load(ctx: Context): List<AddonManifest> {
        val out = mutableListOf<AddonManifest>()
        (ctx.assets.list("addons") ?: emptyArray()).filter { it.endsWith(".json") }.forEach { name ->
            runCatching { ctx.assets.open("addons/$name").bufferedReader().use { it.readText() } }
                .mapCatching { parse(it, "assets/addons/$name") }
                .onSuccess { out.add(it) }
        }
        (Paths.addons(ctx).listFiles() ?: emptyArray()).filter { it.isFile && it.name.endsWith(".json") }.forEach { f ->
            runCatching { f.readText() }.mapCatching { parse(it, f.absolutePath) }.onSuccess { out.add(it) }
        }
        (Paths.sharedAddons(ctx).listFiles() ?: emptyArray()).filter { it.isFile && it.name.endsWith(".json") }.forEach { f ->
            runCatching { f.readText() }.mapCatching { parse(it, f.absolutePath) }.onSuccess { out.add(it) }
        }
        return out.distinctBy { it.id }
    }

    private fun parse(text: String, source: String): AddonManifest {
        val o = JSONObject(text)
        return AddonManifest(
            id = o.optString("id", source),
            name = o.optString("name", o.optString("id", "Unnamed addon")),
            version = o.optString("version", "1.0"),
            type = o.optString("type", "agent"),
            description = o.optString("description", ""),
            promptTemplate = o.optString("promptTemplate", "{prompt}"),
            endpoint = o.optString("endpoint", ""),
            enabledByDefault = o.optBoolean("enabledByDefault", true),
            source = source
        )
    }

    fun isEnabled(ctx: Context, addon: AddonManifest): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("enabled_${addon.id}", addon.enabledByDefault)

    fun setEnabled(ctx: Context, addon: AddonManifest, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled_${addon.id}", enabled).apply()
    }

    fun fillTemplate(template: String, prompt: String, frameCount: Int, fps: Int, width: Int, height: Int): String =
        template.replace("{prompt}", prompt)
            .replace("{frameCount}", frameCount.toString())
            .replace("{frames}", frameCount.toString())
            .replace("{fps}", fps.toString())
            .replace("{width}", width.toString())
            .replace("{height}", height.toString())
}
