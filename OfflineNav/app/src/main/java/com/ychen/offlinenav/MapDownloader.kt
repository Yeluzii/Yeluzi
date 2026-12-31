package com.ychen.offlinenav

import android.content.Context
import android.database.sqlite.SQLiteStatement
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/**
 * 应用内在线下载 2D 底图：按区域 + 缩放级别抓取免费公共瓦片源，直接写成 MBTiles（与导入的离线包同格式），
 * 下载完成后登记到 MapStore，可在「地图」页一键切换。
 *
 * 所有瓦片源均为 WGS84 / Web Mercator（XYZ），与 GPS、KML 坐标一致，无 GCJ-02 / BD-09 偏移。
 * 注意：这些公共服务只适合个人小范围离线使用，请勿大面积或高频抓取（各家的使用条款不同）。
 */
object MapDownloader {
    data class Region(val name: String, val west: Double, val south: Double, val east: Double, val north: Double)

    /** 一个在线瓦片源；url 中用 {z}/{x}/{y} 占位（Esri 的接口顺序是 /{z}/{y}/{x}） */
    data class Source(
        val id: String,
        val label: String,
        val url: String,
        val maxZoom: Int,
        val format: String,
        val attribution: String
    )

    /** 免费公共瓦片源（国内可直连的优先；高德/百度等因 GCJ-02/BD-09 坐标偏移且未授权离线下载，不收录） */
    val sources = listOf(
        Source(
            "osm-de", "OSM 标准图（openstreetmap.de）",
            "https://tile.openstreetmap.de/{z}/{x}/{y}.png", 19, "png",
            "© OpenStreetMap contributors"
        ),
        Source(
            "osm-fr-hot", "OSM 人道主义图（HOT）",
            "https://a.tile.openstreetmap.fr/hot/{z}/{x}/{y}.png", 19, "png",
            "© OpenStreetMap contributors, Humanitarian OSM Team"
        ),
        Source(
            "esri-imagery", "Esri 卫星影像（World Imagery）",
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}", 19, "jpg",
            "Esri, Maxar, Earthstar Geographics, and the GIS User Community"
        ),
        Source(
            "esri-street", "Esri 街道图（World Street Map）",
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/{z}/{y}/{x}", 19, "jpg",
            "Esri, HERE, Garmin, © OpenStreetMap contributors"
        ),
        Source(
            "esri-topo", "Esri 地形图（World Topo Map）",
            "https://server.arcgisonline.com/ArcGIS/rest/services/World_Topo_Map/MapServer/tile/{z}/{y}/{x}", 19, "jpg",
            "Esri, HERE, Garmin, FAO, NOAA, USGS, © OpenStreetMap contributors"
        )
    )

    /** 预设区域（南京的保留在最前面） */
    val presets = listOf(
        Region("南京全市", 118.33, 31.23, 119.25, 32.62),
        Region("南京主城", 118.62, 31.88, 118.95, 32.20),
        Region("南京核心", 118.72, 31.98, 118.93, 32.15)
    )

    private const val UA = "YeLuZi/0.7 (Android; personal offline map download)"
    private const val WORKERS = 6
    private const val INFLIGHT = 24

    init {
        // 让 HttpURLConnection 的连接池能容纳更多 keep-alive 连接（默认约 5 条），并发下载时复用 TLS 连接
        try {
            System.setProperty("http.maxConnections", "32")
            System.setProperty("http.keepAlive", "true")
        } catch (_: Throwable) {
        }
    }

    data class Tile(val z: Int, val x: Int, val y: Int)

    fun deg2num(lat: Double, lon: Double, z: Int): Pair<Int, Int> {
        val n = 1 shl z
        val x = floor((lon + 180.0) / 360.0 * n).toInt()
        val latRad = Math.toRadians(lat)
        val y = floor((1.0 - ln(tan(latRad) + 1.0 / Math.cos(latRad)) / Math.PI) / 2.0 * n).toInt()
        return x to y
    }

    fun minZoomFor(maxZoom: Int): Int = (maxZoom - 4).coerceAtLeast(9)

    fun tileList(region: Region, minz: Int, maxz: Int): ArrayList<Tile> {
        val out = ArrayList<Tile>()
        for (z in minz..maxz) {
            val n = 1 shl z
            val (x0, y0) = deg2num(region.north, region.west, z)
            val (x1, y1) = deg2num(region.south, region.east, z)
            for (x in x0.coerceIn(0, n - 1)..x1.coerceIn(0, n - 1)) {
                for (y in y0.coerceIn(0, n - 1)..y1.coerceIn(0, n - 1)) {
                    out.add(Tile(z, x, y))
                }
            }
        }
        return out
    }

    fun tileCount(region: Region, minz: Int, maxz: Int): Int = tileList(region, minz, maxz).size

    fun estimateMb(tiles: Int, sourceId: String = ""): Double {
        // 位图瓦片平均体积：卫星影像最大，OSM 矢量栅格最小（仅作预估，实际随区域/级别浮动）
        val perTile = when (sourceId) {
            "esri-imagery" -> 35_000.0
            "esri-street", "esri-topo" -> 25_000.0
            else -> 15_000.0
        }
        return tiles * perTile / 1048576.0
    }

    private fun tileUrl(src: Source, t: Tile): String =
        src.url.replace("{z}", t.z.toString()).replace("{x}", t.x.toString()).replace("{y}", t.y.toString())

    private fun fetch(t: Tile, src: Source): ByteArray? {
        val url = tileUrl(src, t)
        for (attempt in 0..1) {
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("User-Agent", UA)
                conn.setRequestProperty("Accept", "image/*,*/*;q=0.8")
                // 注意：成功读完响应体后不调用 disconnect()，连接才能放回 keep-alive 池复用，
                // 省掉每张瓦片重新做 TLS 握手的时间（卫星源单张可快 2~3 倍）
                val code = conn.responseCode
                if (code == 200) {
                    val data = conn.inputStream.use { it.readBytes() }
                    if (data.isNotEmpty()) return data
                } else {
                    runCatching { conn.errorStream?.use { it.readBytes() } }
                    if (code == 404) return null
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
     * 下载并生成 MBTiles 包（阻塞，需在后台线程调用）。
     * @return 生成好的地图包信息；取消或一张都没下到返回 null。
     */
    fun download(
        ctx: Context,
        baseName: String,
        region: Region,
        minz: Int,
        maxz: Int,
        onProgress: (done: Int, total: Int) -> Unit,
        cancelled: () -> Boolean,
        source: Source = sources[0]
    ): MapPkg? {
        val tiles = tileList(region, minz, maxz)
        if (tiles.isEmpty()) return null
        val id = MapStore.uniqueId(ctx, baseName)
        val dst = File(MapStore.dir(ctx), "$id.mbtiles")
        val tmp = File(MapStore.dir(ctx), "$id.mbtiles.tmp")
        if (tmp.exists()) tmp.delete()

        var db: android.database.sqlite.SQLiteDatabase? = null
        // Esri 瓦片单张响应偏慢，提高并发（ArcGIS Online 单瓦片 0.2~0.4s）
        val esri = source.id.startsWith("esri")
        val workers = if (esri) 10 else WORKERS
        val inflightMax = if (esri) 40 else INFLIGHT
        val pool = Executors.newFixedThreadPool(workers)
        try {
            val d = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(tmp, null)
            db = d
            d.execSQL("CREATE TABLE metadata (name TEXT, value TEXT)")
            d.execSQL("CREATE TABLE tiles (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)")
            d.execSQL("CREATE UNIQUE INDEX tile_index ON tiles (zoom_level, tile_column, tile_row)")
            val meta = listOf(
                "name" to id,
                "format" to source.format,
                "type" to "baselayer",
                "version" to "1.1",
                "description" to "Downloaded in OfflineNav from ${source.label} (WGS84 raster)",
                "attribution" to source.attribution,
                "source_label" to source.label,
                "bounds" to "${region.west},${region.south},${region.east},${region.north}",
                "minzoom" to minz.toString(),
                "maxzoom" to maxz.toString()
            )
            for ((k, v) in meta) {
                d.execSQL("INSERT INTO metadata VALUES (?, ?)", arrayOf<Any>(k, v))
            }

            d.beginTransaction()
            val insert: SQLiteStatement = d.compileStatement("INSERT OR REPLACE INTO tiles VALUES (?,?,?,?)")
            val ecs = ExecutorCompletionService<Pair<Tile, ByteArray?>>(pool)
            var next = 0
            var inflight = 0
            var done = 0
            var ok = 0
            var lastReport = 0L

            fun submitMore() {
                while (inflight < inflightMax && next < tiles.size) {
                    val t = tiles[next++]
                    ecs.submit(Callable { t to fetch(t, source) })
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
                    // MBTiles 行号是 TMS（自下而上）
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
            return MapStore.read(ctx, id) ?: run {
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
