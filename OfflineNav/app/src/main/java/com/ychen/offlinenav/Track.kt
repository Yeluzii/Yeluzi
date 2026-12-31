package com.ychen.offlinenav

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 轨迹采样点：t 是录制有效时间轴上的毫秒（暂停期间不增加），alt 无高程数据时为 NaN。 */
data class TrackPoint(
    val t: Long,
    val lat: Double,
    val lon: Double,
    val alt: Double,
    val speed: Float,   // m/s
    val bearing: Float  // 度，0 = 正北
)

/** 回放/导出时对轨迹按时间采样的结果。 */
data class TrackSample(
    val t: Long,
    val lat: Double,
    val lon: Double,
    val alt: Double,
    val speed: Float,     // m/s
    val bearing: Float,   // 度
    val distM: Double     // 已走距离（米）
)

data class Track(
    val id: String,
    val name: String,
    val startedAt: Long,
    val durationMs: Long,
    val distanceM: Double,
    val altGainM: Double,
    val points: List<TrackPoint>
) {
    /** 每个点对应的累计距离 */
    val cumulative: DoubleArray by lazy {
        val out = DoubleArray(points.size)
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            out[i] = out[i - 1] + Geo.distance(a.lat, a.lon, b.lat, b.lon)
        }
        out
    }

    val avgSpeedMps: Double
        get() = if (durationMs > 0) distanceM / (durationMs / 1000.0) else 0.0

    val maxSpeedMps: Float
        get() = points.maxOfOrNull { it.speed } ?: 0f

    val startTime: Long get() = startedAt
    val endTime: Long get() = startedAt + durationMs

    /** 轨迹覆盖的最小包围盒 [minLat, minLon, maxLat, maxLon]，无点为 null。 */
    fun bbox(): DoubleArray? {
        if (points.isEmpty()) return null
        var minLat = Double.MAX_VALUE
        var minLon = Double.MAX_VALUE
        var maxLat = -Double.MAX_VALUE
        var maxLon = -Double.MAX_VALUE
        for (p in points) {
            if (p.lat < minLat) minLat = p.lat
            if (p.lat > maxLat) maxLat = p.lat
            if (p.lon < minLon) minLon = p.lon
            if (p.lon > maxLon) maxLon = p.lon
        }
        return doubleArrayOf(minLat, minLon, maxLat, maxLon)
    }

    /** 包围盒对角线米数，用于估个合适的回放缩放级别。 */
    fun diagonalMeters(): Double {
        val b = bbox() ?: return 0.0
        return Geo.distance(b[0], b[1], b[2], b[3])
    }

    /** 按有效时间 tMs 线性插值出位置、速度、朝向、高程与已走距离。 */
    fun sample(tMs: Long): TrackSample? {
        val n = points.size
        if (n == 0) return null
        val first = points[0]
        if (n == 1 || tMs <= first.t) {
            return TrackSample(first.t, first.lat, first.lon, first.alt, first.speed, first.bearing, 0.0)
        }
        val last = points[n - 1]
        if (tMs >= last.t) {
            return TrackSample(last.t, last.lat, last.lon, last.alt, last.speed, last.bearing, cumulative[n - 1])
        }
        // 二分找到 i，使 points[i].t <= tMs < points[i+1].t
        var lo = 0
        var hi = n - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (points[mid].t <= tMs) lo = mid else hi = mid
        }
        val a = points[lo]
        val b = points[hi]
        val span = (b.t - a.t).coerceAtLeast(1L).toDouble()
        val f = ((tMs - a.t) / span).coerceIn(0.0, 1.0)
        val lat = a.lat + (b.lat - a.lat) * f
        val lon = a.lon + (b.lon - a.lon) * f
        val alt = when {
            a.alt.isNaN() && b.alt.isNaN() -> Double.NaN
            a.alt.isNaN() -> b.alt
            b.alt.isNaN() -> a.alt
            else -> a.alt + (b.alt - a.alt) * f
        }
        val segDist = Geo.distance(a.lat, a.lon, b.lat, b.lon)
        val segSpeed = if (span > 0) (segDist / (span / 1000.0)).toFloat() else 0f
        val speed = when {
            a.speed > 0f && b.speed > 0f -> a.speed + (b.speed - a.speed) * f.toFloat()
            segSpeed > 0f -> segSpeed
            else -> maxOf(a.speed, b.speed)
        }
        val bearing = if (segDist > 0.5) {
            Geo.bearing(a.lat, a.lon, b.lat, b.lon).toFloat()
        } else {
            val d = Geo.normalize(b.bearing - a.bearing.toDouble()).toFloat()
            (a.bearing + d * f.toFloat() + 360f) % 360f
        }
        val dist = cumulative[lo] + (cumulative[hi] - cumulative[lo]) * f
        return TrackSample(tMs, lat, lon, alt, speed, bearing, dist)
    }

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("name", name)
        o.put("startedAt", startedAt)
        o.put("durationMs", durationMs)
        o.put("distanceM", distanceM)
        o.put("altGainM", altGainM)
        val arr = JSONArray()
        for (p in points) {
            val a = JSONArray()
            a.put(p.t)
            a.put(p.lat)
            a.put(p.lon)
            a.put(if (p.alt.isNaN()) JSONObject.NULL else p.alt)
            a.put(p.speed.toDouble())
            a.put(p.bearing.toDouble())
            arr.put(a)
        }
        o.put("points", arr)
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): Track? {
            val id = o.optString("id", "")
            if (id.isEmpty()) return null
            val arr = o.optJSONArray("points") ?: JSONArray()
            val pts = ArrayList<TrackPoint>(arr.length())
            for (i in 0 until arr.length()) {
                val a = arr.optJSONArray(i) ?: continue
                if (a.length() < 6) continue
                val alt = if (a.isNull(3)) Double.NaN else a.optDouble(3, Double.NaN)
                pts.add(
                    TrackPoint(
                        t = a.optLong(0, 0L),
                        lat = a.optDouble(1, Double.NaN),
                        lon = a.optDouble(2, Double.NaN),
                        alt = alt,
                        speed = a.optDouble(4, 0.0).toFloat(),
                        bearing = a.optDouble(5, 0.0).toFloat()
                    )
                )
            }
            if (pts.any { it.lat.isNaN() || it.lon.isNaN() }) return null
            return Track(
                id = id,
                name = o.optString("name", id),
                startedAt = o.optLong("startedAt", 0L),
                durationMs = o.optLong("durationMs", pts.lastOrNull()?.t ?: 0L),
                distanceM = o.optDouble("distanceM", 0.0),
                altGainM = o.optDouble("altGainM", 0.0),
                points = pts
            )
        }
    }
}

/** 轨迹持久化：filesDir/tracks/<id>.json */
object TrackStore {
    private fun dir(ctx: Context): File = File(ctx.filesDir, "tracks").apply { mkdirs() }

    fun save(ctx: Context, track: Track): Boolean {
        return try {
            val d = dir(ctx)
            val tmp = File(d, track.id + ".json.tmp")
            tmp.writeText(track.toJson().toString())
            val dst = File(d, track.id + ".json")
            if (dst.exists()) dst.delete()
            tmp.renameTo(dst)
        } catch (_: Exception) {
            false
        }
    }

    fun list(ctx: Context): List<Track> {
        val d = dir(ctx)
        val files = d.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        val out = ArrayList<Track>()
        for (f in files) {
            try {
                val t = Track.fromJson(JSONObject(f.readText()))
                if (t != null) out.add(t)
            } catch (_: Exception) {
            }
        }
        out.sortByDescending { it.startedAt }
        return out
    }

    fun load(ctx: Context, id: String): Track? {
        val f = File(dir(ctx), id + ".json")
        if (!f.exists()) return null
        return try {
            Track.fromJson(JSONObject(f.readText()))
        } catch (_: Exception) {
            null
        }
    }

    fun delete(ctx: Context, id: String): Boolean {
        val f = File(dir(ctx), id + ".json")
        return f.exists() && f.delete()
    }
}

/** 格式化工具：时间、距离、速度、高程 */
object Fmt {
    fun duration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = total % 3600 / 60
        val s = total % 60
        return String.format(java.util.Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    fun distance(m: Double): String = when {
        m >= 1000 -> String.format(java.util.Locale.US, "%.2f km", m / 1000)
        else -> String.format(java.util.Locale.US, "%.0f m", m)
    }

    fun speed(mps: Float): String = String.format(java.util.Locale.US, "%.1f km/h", mps * 3.6f)

    fun altitude(m: Double): String = if (m.isNaN()) "--" else String.format(java.util.Locale.US, "%.0f m", m)

    fun clock(ms: Long): String =
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA).format(java.util.Date(ms))

    fun dateTime(ms: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(ms))

    fun shortDateTime(ms: Long): String =
        java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(ms))
}
