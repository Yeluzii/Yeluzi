package com.ychen.offlinenav

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

/** 3D 地形数据包：MBTiles 容器，瓦片是 Terrarium 编码的高程 PNG（RGB 编码海拔）。 */
data class TerrainPkg(
    val id: String,
    val minZoom: Int,
    val maxZoom: Int,
    val bounds: String,   // "west,south,east,north"
    val file: File,
    val addedAt: Long
) {
    val sizeBytes: Long get() = file.length()

    /** 解析 bounds；解析失败返回 null */
    fun boundsArray(): DoubleArray? {
        val p = bounds.split(",").map { it.trim().toDoubleOrNull() }
        if (p.size != 4) return null
        val w = p[0] ?: return null
        val s = p[1] ?: return null
        val e = p[2] ?: return null
        val n = p[3] ?: return null
        if (e <= w || n <= s) return null
        return doubleArrayOf(w, s, e, n)
    }
}

/**
 * 3D 地形包缓存：filesDir/terrain/<id>.mbtiles。
 * 高程瓦片来自 AWS Open Data 的 Terrarium 数据集（s3.amazonaws.com/elevation-tiles-prod）。
 */
object TerrainStore {
    private const val PREFS = "offline_nav"
    private const val KEY_ACTIVE = "active_terrain_id"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun dir(ctx: Context): File = File(ctx.filesDir, "terrain").apply { mkdirs() }

    fun list(ctx: Context): List<TerrainPkg> {
        val files = dir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".mbtiles", true) } ?: return emptyList()
        val out = ArrayList<TerrainPkg>()
        for (f in files) out.add(readMeta(f))
        out.sortWith(compareByDescending<TerrainPkg> { it.addedAt }.thenBy { it.id })
        return out
    }

    private fun readMeta(f: File): TerrainPkg {
        var minz = 0
        var maxz = 0
        var bounds = ""
        try {
            SQLiteDatabase.openDatabase(f.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT name, value FROM metadata", null).use { c ->
                    while (c.moveToNext()) {
                        val k = c.getString(0)
                        val v = c.getString(1) ?: continue
                        when (k) {
                            "minzoom" -> minz = v.toIntOrNull() ?: minz
                            "maxzoom" -> maxz = v.toIntOrNull() ?: maxz
                            "bounds" -> bounds = v
                        }
                    }
                }
                if (bounds.split(",").size != 4 && minz > 0) {
                    bounds = boundsFromTiles(db, minz)
                }
            }
        } catch (_: Exception) {
        }
        return TerrainPkg(f.name.removeSuffix(".mbtiles"), minz, maxz, bounds, f, f.lastModified())
    }

    /** 没有 bounds 元数据时，按最小级别那一层的瓦片范围反推经纬度范围。 */
    private fun boundsFromTiles(db: SQLiteDatabase, zoom: Int): String {
        try {
            db.rawQuery(
                "SELECT MIN(tile_column), MAX(tile_column), MIN(tile_row), MAX(tile_row) FROM tiles WHERE zoom_level=?",
                arrayOf(zoom.toString())
            ).use { c ->
                if (c.moveToFirst() && !c.isNull(0)) {
                    val x0 = c.getInt(0)
                    val x1 = c.getInt(1)
                    val r0 = c.getInt(2)
                    val r1 = c.getInt(3)
                    val n = 1 shl zoom
                    val y0 = n - 1 - r1   // 北边（XYZ y 小）
                    val y1 = n - 1 - r0   // 南边
                    val west = x0.toDouble() / n * 360.0 - 180.0
                    val east = (x1 + 1).toDouble() / n * 360.0 - 180.0
                    val north = tileYToLat(y0.toDouble(), n)
                    val south = tileYToLat(y1 + 1.0, n)
                    return String.format(java.util.Locale.US, "%.6f,%.6f,%.6f,%.6f", west, south, east, north)
                }
            }
        } catch (_: Exception) {
        }
        return ""
    }

    private fun tileYToLat(y: Double, n: Int): Double =
        Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * y / n))))

    fun activeId(ctx: Context): String? {
        val id = prefs(ctx).getString(KEY_ACTIVE, null)
        if (id.isNullOrEmpty()) return null
        val f = File(dir(ctx), "$id.mbtiles")
        if (!f.exists() || f.length() <= 512) return null
        return id
    }

    fun setActive(ctx: Context, id: String?) {
        prefs(ctx).edit().putString(KEY_ACTIVE, id ?: "").apply()
    }

    fun nameOf(ctx: Context): String = activeId(ctx) ?: "未启用"

    fun uniqueId(ctx: Context, base: String): String {
        val d = dir(ctx)
        val clean = MapStore.sanitizeName(base).removeSuffix(".mbtiles")
        var id = clean
        var i = 2
        while (File(d, "$id.mbtiles").exists()) {
            id = "$clean ($i)"
            i++
        }
        return id
    }

    fun probe(f: File): Boolean = MapStore.probeMbtiles(f)

    fun read(ctx: Context, id: String): TerrainPkg? {
        val f = File(dir(ctx), "$id.mbtiles")
        if (!probe(f)) return null
        return readMeta(f)
    }

    fun delete(ctx: Context, id: String) {
        val f = File(dir(ctx), "$id.mbtiles")
        if (f.exists()) f.delete()
        if (prefs(ctx).getString(KEY_ACTIVE, null) == id) setActive(ctx, null)
    }
}
