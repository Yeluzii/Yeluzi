package com.ychen.offlinenav

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 离线 MBTiles 读取器（只读 + LRU 缓存），给轨迹视频导出逐帧取底图用。
 * 没有离线地图包时可选回退到在线 OSM 瓦片（tile.openstreetmap.de，WGS84 无偏移）。
 */
class TileReader(context: Context, private val allowNetworkFallback: Boolean = false) {

    private var db: SQLiteDatabase? = null
    private val cache = object : LinkedHashMap<Long, Bitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Bitmap>?): Boolean = size > 96
    }
    private val missing = HashSet<Long>()

    init {
        // 优先用「地图」页里当前激活的离线包；找不到再回退旧版路径
        val f = MapStore.activeFile(context)
            ?: File(context.filesDir, "tiles/offline.mbtiles").takeIf { it.exists() && it.length() > 512 }
        if (f != null && f.exists() && f.length() > 512) {
            try {
                db = SQLiteDatabase.openDatabase(f.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            } catch (_: Exception) {
                db = null
            }
        }
    }

    fun hasOffline(): Boolean = db != null

    /** z/x/y 为 XYZ（y 自北向南）；内部转成 MBTiles 的 TMS 行号查询。 */
    fun get(z: Int, x: Int, y: Int): Bitmap? {
        if (z < 0 || z > 22) return null
        val n = 1 shl z
        if (x < 0 || y < 0 || x >= n || y >= n) return null
        val key = (z.toLong() shl 48) or (x.toLong() shl 24) or y.toLong()
        cache[key]?.let { return it }
        if (missing.contains(key)) return null

        var data: ByteArray? = null
        val d = db
        if (d != null) {
            try {
                val row = (1 shl z) - 1 - y
                d.rawQuery(
                    "SELECT tile_data FROM tiles WHERE zoom_level=? AND tile_column=? AND tile_row=?",
                    arrayOf(z.toString(), x.toString(), row.toString())
                ).use { c ->
                    if (c.moveToFirst()) data = c.getBlob(0)
                }
            } catch (_: Exception) {
            }
        } else if (allowNetworkFallback) {
            data = fetchOnline(z, x, y)
        }

        if (data == null || data.isEmpty()) {
            missing.add(key)
            return null
        }
        val bmp = try {
            BitmapFactory.decodeByteArray(data, 0, data.size)
        } catch (_: Exception) {
            null
        }
        if (bmp == null) {
            missing.add(key)
            return null
        }
        cache[key] = bmp
        return bmp
    }

    private fun fetchOnline(z: Int, x: Int, y: Int): ByteArray? {
        return try {
            val conn = URL("https://tile.openstreetmap.de/$z/$x/$y.png").openConnection() as HttpURLConnection
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            conn.setRequestProperty("User-Agent", "OfflineNavVideoExport/0.3 (personal use)")
            try {
                if (conn.responseCode in 200..299) conn.inputStream.use { it.readBytes() } else null
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    fun close() {
        try {
            db?.close()
        } catch (_: Exception) {
        }
        db = null
    }
}
