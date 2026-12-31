package com.ychen.offlinenav

import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import java.io.Closeable
import java.io.File
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/**
 * 读取 Terrarium 高程瓦片包（MBTiles），按经纬度双线性插值取海拔（米）。
 * Terrarium 编码：elevation = R*256 + G + B/256 - 32768
 */
class DemSampler(val file: File, val zoom: Int) : Closeable {
    private val db: SQLiteDatabase = SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
    private val tilesPerSide = 1 shl zoom
    private val cache = object : LinkedHashMap<Long, FloatArray>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, FloatArray>?): Boolean = size > 64
    }

    /** 取一张瓦片的高程数组（256x256，行 0 在北）；没有返回 null；缺失记为长度 0 的数组 */
    private fun tile(tx: Int, ty: Int): FloatArray? {
        if (tx < 0 || ty < 0 || tx >= tilesPerSide || ty >= tilesPerSide) return null
        val key = (tx.toLong() shl 32) or (ty.toLong() and 0xFFFFFFFFL)
        cache[key]?.let { return if (it.isEmpty()) null else it }
        var out: FloatArray? = null
        try {
            val row = tilesPerSide - 1 - ty
            db.rawQuery(
                "SELECT tile_data FROM tiles WHERE zoom_level=? AND tile_column=? AND tile_row=?",
                arrayOf(zoom.toString(), tx.toString(), row.toString())
            ).use { c ->
                if (c.moveToFirst()) {
                    val data = c.getBlob(0)
                    if (data != null && data.isNotEmpty()) out = decode(data)
                }
            }
        } catch (_: Exception) {
            out = null
        }
        val v = out
        cache[key] = v ?: FloatArray(0)
        return v
    }

    private fun decode(data: ByteArray): FloatArray? {
        val bmp = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return null
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return null
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val f = FloatArray(256 * 256)
        for (i in 0 until 256 * 256) {
            val sx = (i % 256) * w / 256
            val sy = (i / 256) * h / 256
            val c = px[sy * w + sx]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            f[i] = (r * 256 + g + b / 256.0 - 32768.0).toFloat()
        }
        bmp.recycle()
        return f
    }

    /** 全局像素坐标（zoom 级别，256*2^z 像素见方，原点左上）→ 海拔，缺瓦片返回 NaN */
    private fun elevAtPixel(px: Double, py: Double): Float {
        val tx = floor(px / 256.0).toInt()
        val ty = floor(py / 256.0).toInt()
        val t = tile(tx, ty) ?: return Float.NaN
        val fx = (px - tx * 256.0).coerceIn(0.0, 255.999)
        val fy = (py - ty * 256.0).coerceIn(0.0, 255.999)
        val ix = fx.toInt()
        val iy = fy.toInt()
        val dx = (fx - ix).toFloat()
        val dy = (fy - iy).toFloat()
        val i00 = iy * 256 + ix
        val a = t[i00]
        val b = t[i00 + 1]
        val c = t[i00 + 256]
        val d = t[i00 + 257]
        return (a * (1 - dx) + b * dx) * (1 - dy) + (c * (1 - dx) + d * dx) * dy
    }

    /** 经纬度 → 海拔（米）；无数据返回 NaN */
    fun sample(lat: Double, lon: Double): Float {
        val n = tilesPerSide.toDouble()
        val px = (lon + 180.0) / 360.0 * n * 256.0
        val latRad = Math.toRadians(lat)
        val py = (1.0 - ln(tan(latRad) + 1.0 / kotlin.math.cos(latRad)) / Math.PI) / 2.0 * n * 256.0
        return elevAtPixel(px, py)
    }

    override fun close() {
        try {
            db.close()
        } catch (_: Exception) {
        }
        cache.clear()
    }
}
