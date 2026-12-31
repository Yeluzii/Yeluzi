package com.ychen.offlinenav

import android.content.Context
import android.database.sqlite.SQLiteStatement
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors

/**
 * 应用内在线下载 3D 地形数据：按区域抓取 Terrarium 编码的高程瓦片（AWS Open Data 公开数据集），
 * 写成 MBTiles 存到 filesDir/terrain/<id>.mbtiles，供「3D 地形」页面渲染真实起伏。
 * 与 2D 栅格底图（MapDownloader）互不影响，可各自下载多个包并切换。
 */
object TerrainDownloader {
    private const val URL_TEMPLATE = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png"
    private const val UA = "OfflineNav/0.4 (Android; personal terrain data download)"
    private const val WORKERS = 6
    private const val INFLIGHT = 24

    /** 地形包只存到 maxZoom，最低级别取 maxZoom-2（够渲染整体地貌即可） */
    fun minZoomFor(maxZoom: Int): Int = (maxZoom - 2).coerceAtLeast(9)

    fun tileCount(region: MapDownloader.Region, minz: Int, maxz: Int): Int =
        MapDownloader.tileList(region, minz, maxz).size

    /** 粗估体积：Terrarium PNG 平均约 90 KB/张 */
    fun estimateMb(tiles: Int): Double = tiles * 90_000.0 / 1048576.0

    private fun fetch(t: MapDownloader.Tile): ByteArray? {
        val url = URL_TEMPLATE.replace("{z}", t.z.toString()).replace("{x}", t.x.toString()).replace("{y}", t.y.toString())
        for (attempt in 0..1) {
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 10000
                conn.setRequestProperty("User-Agent", UA)
                try {
                    if (conn.responseCode == 200) {
                        val data = conn.inputStream.use { it.readBytes() }
                        if (data.isNotEmpty()) return data
                    } else if (conn.responseCode == 404) {
                        return null
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (_: Exception) {
            }
            try {
                Thread.sleep(350)
            } catch (_: InterruptedException) {
                return null
            }
        }
        return null
    }

    /**
     * 下载并生成地形包（阻塞，需在后台线程调用）。
     * @return 生成好的地形包；取消或一张都没下到返回 null。
     */
    fun download(
        ctx: Context,
        baseName: String,
        region: MapDownloader.Region,
        minz: Int,
        maxz: Int,
        onProgress: (done: Int, total: Int) -> Unit,
        cancelled: () -> Boolean
    ): TerrainPkg? {
        val tiles = MapDownloader.tileList(region, minz, maxz)
        if (tiles.isEmpty()) return null
        val id = TerrainStore.uniqueId(ctx, baseName)
        val dst = File(TerrainStore.dir(ctx), "$id.mbtiles")
        val tmp = File(TerrainStore.dir(ctx), "$id.mbtiles.tmp")
        if (tmp.exists()) tmp.delete()

        var db: android.database.sqlite.SQLiteDatabase? = null
        val pool = Executors.newFixedThreadPool(WORKERS)
        try {
            val d = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(tmp, null)
            db = d
            d.execSQL("CREATE TABLE metadata (name TEXT, value TEXT)")
            d.execSQL("CREATE TABLE tiles (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)")
            d.execSQL("CREATE UNIQUE INDEX tile_index ON tiles (zoom_level, tile_column, tile_row)")
            val meta = listOf(
                "name" to id,
                "format" to "png",
                "encoding" to "terrarium",
                "type" to "baselayer",
                "version" to "1.1",
                "description" to "Terrain elevation (Terrarium RGB PNG) from AWS Open Data elevation-tiles-prod",
                "bounds" to "${region.west},${region.south},${region.east},${region.north}",
                "minzoom" to minz.toString(),
                "maxzoom" to maxz.toString()
            )
            for ((k, v) in meta) d.execSQL("INSERT INTO metadata VALUES (?, ?)", arrayOf<Any>(k, v))

            d.beginTransaction()
            val insert: SQLiteStatement = d.compileStatement("INSERT OR REPLACE INTO tiles VALUES (?,?,?,?)")
            val ecs = ExecutorCompletionService<Pair<MapDownloader.Tile, ByteArray?>>(pool)
            var next = 0
            var inflight = 0
            var done = 0
            var ok = 0
            var lastReport = 0L

            fun submitMore() {
                while (inflight < INFLIGHT && next < tiles.size) {
                    val t = tiles[next++]
                    ecs.submit(Callable { t to fetch(t) })
                    inflight++
                }
            }

            submitMore()
            while (inflight > 0) {
                if (cancelled()) {
                    pool.shutdownNow()
                    try {
                        d.endTransaction()
                        d.close()
                    } catch (_: Exception) {
                    }
                    tmp.delete()
                    return null
                }
                val fut = ecs.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                inflight--
                val (t, data) = fut.get()
                done++
                if (data != null) {
                    ok++
                    val row = (1 shl t.z) - 1 - t.y
                    insert.clearBindings()
                    insert.bindLong(1, t.z.toLong())
                    insert.bindLong(2, t.x.toLong())
                    insert.bindLong(3, row.toLong())
                    insert.bindBlob(4, data)
                    insert.executeInsert()
                    if (ok % 200 == 0) {
                        d.setTransactionSuccessful()
                        d.endTransaction()
                        d.beginTransaction()
                    }
                }
                submitMore()
                val now = System.currentTimeMillis()
                if (now - lastReport > 180 || done == tiles.size) {
                    lastReport = now
                    onProgress(done, tiles.size)
                }
            }
            insert.close()
            d.setTransactionSuccessful()
            d.endTransaction()
            d.close()
            db = null
            if (ok == 0 || tmp.length() <= 512) {
                tmp.delete()
                return null
            }
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) return null
            onProgress(tiles.size, tiles.size)
            return TerrainStore.read(ctx, id) ?: run {
                dst.delete()
                null
            }
        } catch (_: Exception) {
            try {
                db?.endTransaction()
            } catch (_: Exception) {
            }
            try {
                db?.close()
            } catch (_: Exception) {
            }
            try {
                tmp.delete()
            } catch (_: Exception) {
            }
            return null
        } finally {
            pool.shutdownNow()
        }
    }
}
