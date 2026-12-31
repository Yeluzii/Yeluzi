package com.ychen.offlinenav

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 免费地名搜索（不需要 API Key）：
 *  - 主用 Photon（photon.komoot.io，基于 OSM 数据，支持中文，返回行政区/地点的范围包围盒）
 *  - 备用 Nominatim（nominatim.openstreetmap.org，OSM 官方，公共实例对高频有限制）
 * 还支持直接输入「纬度,经度」当作中心点取景。
 *
 * 两者都是公共免费服务，只适合偶尔查询；请勿在应用里做输入联想之类的连续请求。
 *
 * 速度优化：两个服务并行请求、谁先返回用谁；成功读完后保持连接复用（免去每次搜索的 TLS 握手）；
 * 结果做内存缓存，同一个地名重复搜索不再发请求。
 */
object PlaceSearch {
    data class Result(val name: String, val detail: String, val region: MapDownloader.Region)

    private const val UA = "OfflineNav/0.7 (Android; personal offline map download)"

    private val cache = object : LinkedHashMap<String, Result>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Result>?): Boolean = size > 24
    }
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "place-search").apply { isDaemon = true } }

    fun search(query: String): Result? {
        val q = query.trim()
        if (q.isEmpty()) return null
        parseCoord(q)?.let { return it }
        synchronized(cache) { cache[q]?.let { return it } }
        val r = searchParallel(q) ?: return null
        synchronized(cache) { cache[q] = r }
        return r
    }

    /** Photon 与 Nominatim 并行，先拿到结果者胜出；总等待上限 6 秒 */
    private fun searchParallel(q: String): Result? {
        val ecs = ExecutorCompletionService<Result?>(pool)
        ecs.submit(Callable { searchPhoton(q) })
        ecs.submit(Callable { searchNominatim(q) })
        val deadline = System.currentTimeMillis() + 6000
        repeat(2) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return null
            val f = try {
                ecs.poll(left, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                null
            } ?: return null
            val r = try {
                f.get()
            } catch (_: Exception) {
                null
            }
            if (r != null) return r
        }
        return null
    }

    /** 输入「纬度,经度」（也接受空格或中文逗号分隔）时，以该点为中心取约 20×18 km 的范围 */
    private fun parseCoord(q: String): Result? {
        val parts = q.replace('，', ',').replace(' ', ',').replace('　', ',')
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size != 2) return null
        val lat = parts[0].toDoubleOrNull() ?: return null
        val lon = parts[1].toDoubleOrNull() ?: return null
        if (lat !in -85.0..85.0 || lon !in -180.0..180.0) return null
        val region = buildRegion(String.format(Locale.US, "坐标 %.4f,%.4f", lat, lon), lat, lon, null)
        val detail = String.format(
            Locale.US, "中心 %.4f, %.4f · 范围 西%.3f 南%.3f 东%.3f 北%.3f",
            lat, lon, region.west, region.south, region.east, region.north
        )
        return Result(region.name, detail, region)
    }

    private fun searchPhoton(q: String): Result? {
        try {
            val url = "https://photon.komoot.io/api/?limit=1&q=" + URLEncoder.encode(q, "UTF-8")
            val body = httpGet(url) ?: return null
            val features = JSONObject(body).optJSONArray("features") ?: return null
            if (features.length() == 0) return null
            val f = features.getJSONObject(0)
            val p = f.optJSONObject("properties") ?: JSONObject()
            val coords = f.optJSONObject("geometry")?.optJSONArray("coordinates")
            val lon = coords?.optDouble(0) ?: Double.NaN
            val lat = coords?.optDouble(1) ?: Double.NaN
            if (lon.isNaN() || lat.isNaN()) return null

            val name = p.optString("name").ifBlank { q }
            val city = p.optString("city")
            val label = if (city.isNotBlank() && city != name) "$name · $city" else name
            val cleanName = clean(label, q)
            val region = buildRegion(cleanName, lat, lon, p.optJSONArray("extent"))
            val detail = String.format(
                Locale.US, "中心 %.4f, %.4f · 范围 西%.3f 南%.3f 东%.3f 北%.3f",
                lat, lon, region.west, region.south, region.east, region.north
            )
            return Result(region.name, detail, region)
        } catch (_: Exception) {
            return null
        }
    }

    private fun searchNominatim(q: String): Result? {
        try {
            val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&accept-language=zh-CN,zh;q=0.9&q=" +
                URLEncoder.encode(q, "UTF-8")
            val body = httpGet(url) ?: return null
            val arr = JSONArray(body)
            if (arr.length() == 0) return null
            val o = arr.getJSONObject(0)
            val disp = o.optString("display_name")
            val name = o.optString("name").ifBlank { disp.substringBefore(',') }.ifBlank { q }
            val lat = o.optString("lat").toDoubleOrNull() ?: return null
            val lon = o.optString("lon").toDoubleOrNull() ?: return null
            val bb = o.optJSONArray("boundingbox") // [south, north, west, east]
            var extent: JSONArray? = null
            if (bb != null && bb.length() == 4) {
                extent = JSONArray()
                extent.put(bb.optDouble(2)) // west
                extent.put(bb.optDouble(1)) // north
                extent.put(bb.optDouble(3)) // east
                extent.put(bb.optDouble(0)) // south
            }
            val region = buildRegion(clean(name, q), lat, lon, extent)
            val detail = String.format(
                Locale.US, "中心 %.4f, %.4f · 范围 西%.3f 南%.3f 东%.3f 北%.3f",
                lat, lon, region.west, region.south, region.east, region.north
            )
            return Result(region.name, detail, region)
        } catch (_: Exception) {
            return null
        }
    }

    /**
     * 由中心点 + 可选范围（[west, north, east, south]）构造下载区域：
     *  - 范围半宽限制在经度 0.02~0.6°、纬度 0.015~0.45°（避免「东京都」「上海」这类含远郊/水域的包围盒过大）
     *  - 太小的 POI（几十米）自动扩到约 6×5 km，否则下载不到几张图
     */
    private fun buildRegion(name: String, lat: Double, lon: Double, extent: JSONArray?): MapDownloader.Region {
        var halfLon = 0.10
        var halfLat = 0.08
        if (extent != null && extent.length() >= 4) {
            val a = extent.optDouble(0)
            val b = extent.optDouble(1)
            val c = extent.optDouble(2)
            val d = extent.optDouble(3)
            val vals = listOf(a, b, c, d)
            if (vals.none { it.isNaN() }) {
                val w = minOf(a, c)
                val e = maxOf(a, c)
                val s = minOf(b, d)
                val n = maxOf(b, d)
                halfLon = ((e - w) / 2.0).coerceIn(0.02, 0.6)
                halfLat = ((n - s) / 2.0).coerceIn(0.015, 0.45)
            }
        }
        val w = (lon - halfLon).coerceAtLeast(-180.0)
        val e = (lon + halfLon).coerceAtMost(180.0)
        val s = (lat - halfLat).coerceAtLeast(-85.0)
        val n = (lat + halfLat).coerceAtMost(85.0)
        return MapDownloader.Region(name, w, s, e, n)
    }

    private fun clean(name: String, fallback: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), " ").replace(Regex("\\s+"), " ").trim()
            .take(26).ifEmpty { fallback.take(26) }

    private fun httpGet(url: String): String? {
        var conn: HttpURLConnection? = null
        var ok = false
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 4000
            conn.readTimeout = 6000
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.6")
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            ok = true
            return body
        } catch (_: Exception) {
            return null
        } finally {
            // 读完的响应不 disconnect，连接回池复用；异常/非 200 才断开
            if (!ok) conn?.disconnect()
        }
    }
}
