package com.ychen.offlinenav

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 要素列表与 JSON 的互转（旧版单文件缓存 features.json 也走这里，便于迁移）。 */
object FeatureStore {
    fun toJsonArray(list: List<GeoFeature>): JSONArray {
        val arr = JSONArray()
        for (f in list) {
            val o = JSONObject()
            o.put("type", f.type)
            o.put("name", f.name)
            o.put("desc", f.desc)
            val pts = JSONArray()
            for (p in f.points) {
                pts.put(JSONArray().put(p[0]).put(p[1]))
            }
            o.put("points", pts)
            val e = JSONObject()
            for ((k, v) in f.ext) e.put(k, v)
            o.put("ext", e)
            o.put("icon", f.icon)
            o.put("iconScale", f.iconScale.toDouble())
            arr.put(o)
        }
        return arr
    }

    fun fromJsonArray(arr: JSONArray): List<GeoFeature> {
        val out = ArrayList<GeoFeature>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val f = GeoFeature(
                type = when (val t = o.optString("type", "POINT")) {
                    "Point" -> "POINT"
                    "LineString" -> "LINE"
                    "Polygon" -> "POLYGON"
                    else -> t
                },
                name = o.optString("name", ""),
                desc = o.optString("desc", ""),
                icon = o.optString("icon", ""),
                iconScale = o.optDouble("iconScale", 1.0).toFloat().let {
                    if (it.isNaN() || it <= 0f) 1f else it.coerceIn(0.2f, 5f)
                }
            )
            val pts = o.optJSONArray("points") ?: JSONArray()
            for (j in 0 until pts.length()) {
                val p = pts.getJSONArray(j)
                f.points.add(doubleArrayOf(p.getDouble(0), p.getDouble(1)))
            }
            val e = o.optJSONObject("ext")
            if (e != null) {
                val keys = e.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    f.ext[k] = e.optString(k, "")
                }
            }
            out.add(f)
        }
        return out
    }
}
