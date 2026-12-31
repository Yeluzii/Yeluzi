package com.ychen.offlinenav

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * 一个 KML 要素。points 里每个元素是 [lat, lon]（已把 KML 的 lon,lat 顺序纠正过来）。
 * icon 为空表示用默认图钉；否则可能是：KMZ 内条目名 / 本地图片路径 / http(s) 地址。
 */
data class GeoFeature(
    var type: String = "POINT", // POINT / LINE / POLYGON
    var name: String = "",
    var desc: String = "",
    val points: MutableList<DoubleArray> = ArrayList(),
    val ext: MutableMap<String, String> = LinkedHashMap(),
    var icon: String = "",
    var iconScale: Float = 1f
)

/** 解析结果：要素 + KMZ 内嵌图片（key 为压缩包内路径，例如 icons/station.png） */
class KmlParseResult(
    val features: List<GeoFeature>,
    val icons: Map<String, ByteArray>
)

object KmlParser {

    private class StyleDef(var iconHref: String? = null, var scale: Float? = null)

    /** 自动识别 KMZ（zip）与 KML（明文 XML）。KMZ 里的图标图片会一起解出来。 */
    fun parseAny(bytes: ByteArray): KmlParseResult {
        val isZip = bytes.size > 3 &&
            bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        if (!isZip) {
            return KmlParseResult(parse(ByteArrayInputStream(bytes)), emptyMap())
        }
        val icons = LinkedHashMap<String, ByteArray>()
        var kmlBytes: ByteArray? = null
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val path = entry.name.replace('\\', '/').trimStart('/')
                        val lower = path.lowercase(Locale.ROOT)
                        if (kmlBytes == null && lower.endsWith(".kml")) {
                            kmlBytes = zis.readBytes()
                        } else if (isImageName(lower) && icons.size < 400) {
                            val data = zis.readBytes()
                            if (data.size in 1..(2 * 1024 * 1024)) icons[path] = data
                        }
                    }
                    entry = zis.nextEntry
                }
            }
        } catch (_: Exception) {
            // 压缩包损坏时尽量用已读到的内容
        }
        val features = kmlBytes?.let { parse(ByteArrayInputStream(it)) } ?: emptyList()
        resolveEmbeddedIcons(features, icons)
        return KmlParseResult(features, icons)
    }

    /** Placemark 里的 href 与 KMZ 内条目名对不上时，再按文件名兜底匹配。 */
    private fun resolveEmbeddedIcons(features: List<GeoFeature>, icons: Map<String, ByteArray>) {
        if (icons.isEmpty()) return
        val byPath = HashMap<String, String>()
        val byBase = HashMap<String, String>()
        for (k in icons.keys) {
            val lk = k.lowercase(Locale.ROOT)
            byPath[lk] = k
            byBase.putIfAbsent(lk.substringAfterLast('/'), k)
        }
        for (f in features) {
            val raw = f.icon.trim()
            if (raw.isEmpty()) continue
            if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) continue
            val key = raw.replace('\\', '/').removePrefix("./").trimStart('/').lowercase(Locale.ROOT)
            val hit = byPath[key] ?: byBase[key.substringAfterLast('/')]
            if (hit != null) f.icon = hit
        }
    }

    private fun isImageName(lower: String): Boolean =
        lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
            lower.endsWith(".gif") || lower.endsWith(".webp") || lower.endsWith(".bmp")

    private fun parse(input: InputStream): List<GeoFeature> {
        val out = ArrayList<GeoFeature>()
        val styles = HashMap<String, StyleDef>()
        val styleMaps = HashMap<String, String>()
        // styleUrl 可能写在 Style 定义之前，先记下待回填的要素
        val pendingStyle = ArrayList<Pair<GeoFeature, String>>()

        val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }.newPullParser()
        parser.setInput(input, "UTF-8")

        var tag = ""
        var inPlacemark = false
        var inIconStyle = false
        var inStyleMap = false
        var curStyle: StyleDef? = null
        var mapId: String? = null
        var pairKey: String? = null
        val urlBuf = StringBuilder()
        val hrefBuf = StringBuilder()

        var geoms = ArrayList<Pair<String, List<DoubleArray>>>()
        var geoType: String? = null
        val geoPts = ArrayList<DoubleArray>()
        val nameBuf = StringBuilder()
        val descBuf = StringBuilder()
        var ext = LinkedHashMap<String, String>()
        var curKey: String? = null
        var pmStyleUrl: String? = null
        var pmIcon: String? = null
        var pmScale: Float? = null
        val coordBuf = StringBuilder()

        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    tag = parser.name.substringAfter(':')
                    when (tag) {
                        "Placemark" -> {
                            inPlacemark = true
                            geoms = ArrayList()
                            geoType = null
                            geoPts.clear()
                            nameBuf.setLength(0)
                            descBuf.setLength(0)
                            ext = LinkedHashMap()
                            curKey = null
                            pmStyleUrl = null
                            pmIcon = null
                            pmScale = null
                        }
                        "Style" -> {
                            val id = parser.getAttributeValue(null, "id")
                            if (id != null && !inPlacemark) {
                                curStyle = StyleDef().also { styles[id] = it }
                            } else {
                                curStyle = null
                            }
                        }
                        "StyleMap" -> {
                            inStyleMap = true
                            mapId = parser.getAttributeValue(null, "id")
                            pairKey = null
                        }
                        "Pair" -> pairKey = null
                        "IconStyle" -> inIconStyle = true
                        "href" -> hrefBuf.setLength(0)
                        "styleUrl" -> urlBuf.setLength(0)
                        "Point", "LineString", "Polygon" -> {
                            geoType = tag
                            geoPts.clear()
                        }
                        "coordinates" -> coordBuf.setLength(0)
                        "Data" -> curKey = parser.getAttributeValue(null, "name")
                    }
                }
                XmlPullParser.TEXT -> {
                    val text = parser.text ?: ""
                    when {
                        tag == "name" && inPlacemark -> nameBuf.append(text)
                        tag == "description" && inPlacemark -> descBuf.append(text)
                        tag == "value" && inPlacemark -> curKey?.let { ext[it] = text.trim() }
                        tag == "coordinates" -> coordBuf.append(text)
                        tag == "href" && inIconStyle -> hrefBuf.append(text)
                        tag == "scale" && inIconStyle -> {
                            text.trim().toFloatOrNull()?.let { v ->
                                val style = curStyle
                                if (style != null) style.scale = v
                                else if (inPlacemark) pmScale = v
                            }
                        }
                        tag == "styleUrl" -> urlBuf.append(text)
                        tag == "key" && inStyleMap -> pairKey = text.trim()
                    }
                }
                XmlPullParser.END_TAG -> {
                    val end = parser.name.substringAfter(':')
                    when (end) {
                        "coordinates" -> {
                            geoPts.addAll(parseCoords(coordBuf.toString()))
                            coordBuf.setLength(0)
                        }
                        "Point", "LineString", "Polygon" -> {
                            if (inPlacemark && geoPts.isNotEmpty()) {
                                geoms.add(normType(geoType ?: end) to ArrayList(geoPts))
                            }
                            geoPts.clear()
                            geoType = null
                        }
                        "href" -> {
                            if (inIconStyle) {
                                val h = hrefBuf.toString().trim()
                                hrefBuf.setLength(0)
                                if (h.isNotEmpty()) {
                                    val style = curStyle
                                    when {
                                        style != null -> style.iconHref = h
                                        inPlacemark -> pmIcon = h
                                    }
                                }
                            }
                        }
                        "IconStyle" -> inIconStyle = false
                        "Style" -> curStyle = null
                        "StyleMap" -> {
                            inStyleMap = false
                            mapId = null
                            pairKey = null
                        }
                        "Pair" -> pairKey = null
                        "styleUrl" -> {
                            val u = urlBuf.toString().trim()
                            urlBuf.setLength(0)
                            if (u.isEmpty()) {
                                // 忽略
                            } else if (inStyleMap) {
                                val id = mapId
                                if (id != null && pairKey == "normal") styleMaps[id] = u
                            } else if (inPlacemark) {
                                pmStyleUrl = u
                            }
                        }
                        "Placemark" -> {
                            val fname = nameBuf.toString().trim()
                            val fdesc = descBuf.toString().trim()
                            val scale = pmScale ?: -1f
                            for ((t, pts) in geoms) {
                                val f = GeoFeature(
                                    type = t,
                                    name = fname,
                                    desc = fdesc,
                                    points = ArrayList(pts),
                                    ext = LinkedHashMap(ext),
                                    icon = pmIcon ?: "",
                                    iconScale = scale
                                )
                                out.add(f)
                                val url = pmStyleUrl
                                if (url != null) pendingStyle.add(f to url)
                            }
                            inPlacemark = false
                            geoms = ArrayList()
                            geoPts.clear()
                            geoType = null
                            curKey = null
                            pmStyleUrl = null
                            pmIcon = null
                            pmScale = null
                        }
                        "Data" -> curKey = null
                    }
                    tag = ""
                }
            }
            ev = parser.next()
        }

        for ((f, url) in pendingStyle) {
            val s = resolveStyle(url, styles, styleMaps)
            if (f.icon.isBlank() && s?.iconHref != null) f.icon = s.iconHref!!
            if (f.iconScale <= 0f && s?.scale != null) f.iconScale = s.scale!!
        }
        for (f in out) {
            if (f.iconScale <= 0f || f.iconScale.isNaN()) f.iconScale = 1f
        }
        return out
    }

    private fun resolveStyle(
        url: String?,
        styles: Map<String, StyleDef>,
        maps: Map<String, String>
    ): StyleDef? {
        if (url.isNullOrBlank()) return null
        var id = url.trim().substringAfterLast('#')
        var def = styles[id]
        var guard = 0
        while (def == null && maps.containsKey(id) && guard < 4) {
            id = maps[id]!!.trim().substringAfterLast('#')
            def = styles[id]
            guard++
        }
        return def
    }

    /** KML 里的大小写标签名 → 内部统一的大写类型 */
    private fun normType(t: String): String = when (t) {
        "Point" -> "POINT"
        "LineString" -> "LINE"
        "Polygon" -> "POLYGON"
        else -> t.uppercase(Locale.ROOT)
    }

    /** KML 的坐标是 "经度,纬度[,高度]"，这里换回 [lat, lon]。 */
    private fun parseCoords(s: String): List<DoubleArray> {
        if (s.isBlank()) return emptyList()
        return s.trim().split(Regex("\\s+")).mapNotNull { item ->
            val p = item.split(',')
            if (p.size < 2) return@mapNotNull null
            try {
                doubleArrayOf(p[1].trim().toDouble(), p[0].trim().toDouble())
            } catch (e: NumberFormatException) {
                null
            }
        }
    }
}
