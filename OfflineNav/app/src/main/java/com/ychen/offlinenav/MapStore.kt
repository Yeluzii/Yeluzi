package com.ychen.offlinenav

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.osmdroid.tileprovider.MapTileProviderBasic
import org.osmdroid.tileprovider.modules.OfflineTileProvider
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.tileprovider.util.SimpleRegisterReceiver
import org.osmdroid.views.MapView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MapPkg(
    val id: String,          // = 去掉 .mbtiles 的文件名，也用作主键
    val minZoom: Int,
    val maxZoom: Int,
    val bounds: String,      // "west,south,east,north"
    val file: File,
    val addedAt: Long,
    val source: String = ""  // 下载来源名称（导入的包为空）
) {
    val sizeBytes: Long get() = file.length()
}

/**
 * 离线地图包缓存：filesDir/maps/<id>.mbtiles，可存多个包，当前使用哪个记录在 SharedPreferences。
 * 没有激活的离线包时使用在线 OSM 瓦片（tile.openstreetmap.de，WGS84 与 KML 一致无偏移）。
 */
object MapStore {
    private const val PREFS = "offline_nav"
    private const val KEY_ACTIVE = "active_map_id"
    const val ONLINE_ID = "__online__"

    fun tileSource(): XYTileSource =
        XYTileSource("osm-de", 0, 19, 256, ".png", arrayOf("https://tile.openstreetmap.de/"))

    fun dir(ctx: Context): File = File(ctx.filesDir, "maps").apply { mkdirs() }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 把旧版 files/tiles/offline.mbtiles 迁移成 maps/ 目录里的一个地图包（只做一次）。 */
    fun migrateLegacy(ctx: Context) {
        val d = dir(ctx)
        val existing = d.listFiles { f -> f.isFile && f.name.endsWith(".mbtiles", true) } ?: emptyArray()
        if (existing.isNotEmpty()) return
        val legacy = File(ctx.filesDir, "tiles/offline.mbtiles")
        if (!legacy.exists() || legacy.length() <= 512) return
        val dst = File(d, "南京离线地图.mbtiles")
        if (legacy.renameTo(dst)) {
            prefs(ctx).edit().putString(KEY_ACTIVE, "南京离线地图").apply()
        }
    }

    fun list(ctx: Context): List<MapPkg> {
        val d = dir(ctx)
        val files = d.listFiles { f -> f.isFile && f.name.endsWith(".mbtiles", true) } ?: return emptyList()
        val out = ArrayList<MapPkg>()
        for (f in files) out.add(readMeta(f))
        out.sortWith(compareByDescending<MapPkg> { it.addedAt }.thenBy { it.id })
        return out
    }

    private fun readMeta(f: File): MapPkg {
        var minz = 0
        var maxz = 0
        var bounds = ""
        var source = ""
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
                            "source_label" -> source = v
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return MapPkg(f.name.removeSuffix(".mbtiles"), minz, maxz, bounds, f, f.lastModified(), source)
    }

    /** 当前激活的离线包 id；没有（或指向的文件丢了）返回 null，表示用在线底图。 */
    fun activeId(ctx: Context): String? {
        val id = prefs(ctx).getString(KEY_ACTIVE, null)
        if (id.isNullOrEmpty() || id == ONLINE_ID) return null
        val f = File(dir(ctx), "$id.mbtiles")
        if (!f.exists() || f.length() <= 512) return null
        return id
    }

    fun setActive(ctx: Context, id: String?) {
        prefs(ctx).edit().putString(KEY_ACTIVE, id ?: ONLINE_ID).apply()
    }

    fun activeFile(ctx: Context): File? {
        val id = activeId(ctx) ?: return null
        return File(dir(ctx), "$id.mbtiles")
    }

    fun nameOf(ctx: Context): String = activeId(ctx) ?: "在线底图（OSM）"

    /** 把当前激活的地图包应用到 MapView；没有离线包就切回在线瓦片。 */
    fun apply(ctx: Context, mapView: MapView) {
        val ts = tileSource()
        val f = activeFile(ctx)
        if (f != null) {
            try {
                mapView.setTileSource(ts)
                mapView.setTileProvider(
                    OfflineTileProvider(SimpleRegisterReceiver(ctx.applicationContext), arrayOf(f))
                )
                mapView.setUseDataConnection(false)
                mapView.invalidate()
                return
            } catch (_: Exception) {
                // 坏包：退回到在线底图
            }
        }
        try {
            mapView.setTileSource(ts)
            mapView.setTileProvider(MapTileProviderBasic(ctx.applicationContext, ts))
            mapView.setUseDataConnection(true)
            mapView.invalidate()
        } catch (_: Exception) {
        }
    }

    fun sanitizeName(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").trim().take(60).ifEmpty { "地图" }

    fun uniqueId(ctx: Context, base: String): String {
        val d = dir(ctx)
        val clean = sanitizeName(base).removeSuffix(".mbtiles")
        var id = clean
        var i = 2
        while (File(d, "$id.mbtiles").exists()) {
            id = "$clean ($i)"
            i++
        }
        return id
    }

    /** 校验文件是不是带 tiles 表的 SQLite（MBTiles），成功返回读出的元数据。 */
    fun probeMbtiles(f: File): Boolean {
        if (!f.exists() || f.length() <= 512) return false
        val head = ByteArray(15)
        val n = try {
            f.inputStream().use { it.read(head) }
        } catch (_: Exception) {
            return false
        }
        if (n != 15 || String(head, Charsets.US_ASCII) != "SQLite format 3") return false
        return try {
            SQLiteDatabase.openDatabase(f.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT count(*) FROM tiles LIMIT 1", null).use { c -> c.moveToFirst() && c.getLong(0) >= 0 }
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 把一个本地文件（SOF 选中的或下载好的临时文件）登记为地图包：
     * 校验 → 二选一重命名/复制到 maps/<id>.mbtiles。成功返回新包，失败返回 null。
     */
    fun registerFile(ctx: Context, src: File, displayName: String, move: Boolean = true): MapPkg? {
        if (!probeMbtiles(src)) return null
        val id = uniqueId(ctx, displayName)
        val dst = File(dir(ctx), "$id.mbtiles")
        return try {
            if (move) {
                if (!src.renameTo(dst)) src.copyTo(dst, overwrite = true).also { src.delete() }
            } else {
                src.copyTo(dst, overwrite = true)
            }
            readMeta(dst)
        } catch (_: Exception) {
            null
        }
    }

    /** 按 id 读取已存在的本地包（不复制、不重命名） */
    fun read(ctx: Context, id: String): MapPkg? {
        val f = File(dir(ctx), "$id.mbtiles")
        if (!probeMbtiles(f)) return null
        return readMeta(f)
    }

    /** 清理下载被取消/中断后残留的临时库文件（*.mbtiles.tmp*） */
    fun cleanupTemp(ctx: Context) {
        try {
            dir(ctx).listFiles()?.forEach { f -> if (f.isFile && f.name.contains(".mbtiles.tmp")) f.delete() }
            TerrainStore.dir(ctx).listFiles()?.forEach { f -> if (f.isFile && f.name.contains(".mbtiles.tmp")) f.delete() }
        } catch (_: Exception) {
        }
    }

    fun delete(ctx: Context, id: String) {
        val f = File(dir(ctx), "$id.mbtiles")
        if (f.exists()) f.delete()
        if (activeId(ctx) == id) setActive(ctx, null)
    }

    fun timestampName(prefix: String): String =
        prefix + "-" + SimpleDateFormat("MMdd-HHmm", Locale.US).format(Date())
}
