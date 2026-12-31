package com.ychen.offlinenav

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LayerInfo(
    val id: String,
    val name: String,
    val importedAt: Long,
    val features: List<GeoFeature>,
    val file: File
) {
    val pointCount: Int get() = features.count { it.type == "POINT" && it.points.isNotEmpty() }
    val lineCount: Int get() = features.count { it.type == "LINE" }
    val polyCount: Int get() = features.count { it.type == "POLYGON" }
}

/**
 * KML/KMZ 图层缓存：每次导入存成一个图层文件 filesDir/layers/<id>.json，
 * 当前使用的图层 id 记在 SharedPreferences 里，可在应用内随时切换。
 */
object LayerStore {
    private const val PREFS = "offline_nav"
    private const val KEY_ACTIVE = "active_layer_id"
    private const val LEGACY_ID = "legacy"
    private const val LEGACY_NAME = "默认图层（旧版导入）"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun dir(ctx: Context): File = File(ctx.filesDir, "layers").apply { mkdirs() }

    private fun fileOf(ctx: Context, id: String): File = File(dir(ctx), "$id.json")

    /** 旧版本只有 files/features.json：第一次升级时包装成「默认图层」并设为当前图层。 */
    fun migrateLegacy(ctx: Context) {
        val d = dir(ctx)
        val existing = d.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: emptyArray()
        if (existing.isNotEmpty()) return
        val legacy = File(ctx.filesDir, "features.json")
        if (!legacy.exists()) return
        try {
            val arr = JSONArray(legacy.readText())
            if (arr.length() == 0) return
            val o = JSONObject()
            o.put("id", LEGACY_ID)
            o.put("name", LEGACY_NAME)
            o.put("importedAt", legacy.lastModified())
            o.put("features", arr)
            fileOf(ctx, LEGACY_ID).writeText(o.toString())
            prefs(ctx).edit().putString(KEY_ACTIVE, LEGACY_ID).apply()
        } catch (_: Exception) {
        }
    }

    fun list(ctx: Context): List<LayerInfo> {
        val d = dir(ctx)
        val files = d.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        val out = ArrayList<LayerInfo>()
        for (f in files) {
            try {
                val o = JSONObject(f.readText())
                val id = o.optString("id", f.name.removeSuffix(".json"))
                val feats = FeatureStore.fromJsonArray(o.optJSONArray("features") ?: JSONArray())
                out.add(
                    LayerInfo(
                        id = id,
                        name = o.optString("name", id),
                        importedAt = o.optLong("importedAt", f.lastModified()),
                        features = feats,
                        file = f
                    )
                )
            } catch (_: Exception) {
            }
        }
        out.sortByDescending { it.importedAt }
        return out
    }

    fun load(ctx: Context, id: String): LayerInfo? {
        val f = fileOf(ctx, id)
        if (!f.exists()) return null
        return try {
            val o = JSONObject(f.readText())
            LayerInfo(
                id = id,
                name = o.optString("name", id),
                importedAt = o.optLong("importedAt", f.lastModified()),
                features = FeatureStore.fromJsonArray(o.optJSONArray("features") ?: JSONArray()),
                file = f
            )
        } catch (_: Exception) {
            null
        }
    }

    /** 当前激活图层；指向的文件不存在则返回 null（不自动改设置，避免覆盖用户选择）。 */
    fun activeId(ctx: Context): String? {
        val id = prefs(ctx).getString(KEY_ACTIVE, null)
        if (id.isNullOrEmpty()) return null
        if (!fileOf(ctx, id).exists()) return null
        return id
    }

    fun setActive(ctx: Context, id: String?) {
        prefs(ctx).edit().putString(KEY_ACTIVE, id ?: "").apply()
    }

    fun loadActive(ctx: Context): List<GeoFeature> {
        val id = activeId(ctx) ?: return emptyList()
        return load(ctx, id)?.features ?: emptyList()
    }

    /** 新增图层（导入 KML 时调用），自动成为当前图层。 */
    fun add(ctx: Context, name: String, features: List<GeoFeature>): LayerInfo {
        val now = System.currentTimeMillis()
        val base = "L" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
        var id = base
        var i = 2
        while (fileOf(ctx, id).exists()) {
            id = "${base}_${i}"
            i++
        }
        val info = LayerInfo(id, name.ifBlank { "图层" }, now, features, fileOf(ctx, id))
        write(ctx, info)
        prefs(ctx).edit().putString(KEY_ACTIVE, id).apply()
        return info
    }

    /** 回填图标路径等变更（不改变激活状态）。 */
    fun update(ctx: Context, id: String, features: List<GeoFeature>) {
        val old = load(ctx, id) ?: return
        write(ctx, old.copy(features = features))
    }

    private fun write(ctx: Context, info: LayerInfo) {
        try {
            val o = JSONObject()
            o.put("id", info.id)
            o.put("name", info.name)
            o.put("importedAt", info.importedAt)
            o.put("features", FeatureStore.toJsonArray(info.features))
            val tmp = File(info.file.parentFile, info.file.name + ".tmp")
            tmp.writeText(o.toString())
            if (info.file.exists()) info.file.delete()
            tmp.renameTo(info.file)
        } catch (_: Exception) {
        }
    }

    fun delete(ctx: Context, id: String) {
        val f = fileOf(ctx, id)
        if (f.exists()) f.delete()
        if (prefs(ctx).getString(KEY_ACTIVE, null) == id) {
            setActive(ctx, null)
        }
    }
}
