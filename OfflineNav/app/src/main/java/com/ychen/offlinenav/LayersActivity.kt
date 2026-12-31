package com.ychen.offlinenav

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * 图层缓存：每次导入的 KML/KMZ 都保存为一个图层，可在这里切换当前图层、删除、继续导入新图层。
 * 回到地图页会自动加载当前选中的图层。
 */
class LayersActivity : AppCompatActivity() {

    private lateinit var listBox: LinearLayout
    private lateinit var emptyView: TextView
    private lateinit var titleView: TextView

    private val density: Float get() = resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private val night: Boolean get() = AppTheme.isNight(this)

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFromUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(AppTheme.bg(night))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            fitsSystemWindows = true
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(button("← 返回") { finish() })
        titleView = TextView(this).apply {
            setTextColor(AppTheme.text(night))
            textSize = 16f
            text = "图层缓存"
            setPadding(dp(10), 0, 0, 0)
        }
        top.addView(titleView)
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val hint = TextView(this).apply {
            setTextColor(AppTheme.muted(night))
            textSize = 11f
            setLineSpacing(dp(3).toFloat(), 1f)
            text = "导入的 KML/KMZ 会保存为独立图层并缓存在本机，可随时切换；地图页点【导入KML】也会生成新图层。"
            setPadding(dp(2), dp(8), dp(2), dp(4))
        }
        root.addView(hint)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listBox)
        root.addView(scroll)

        emptyView = TextView(this).apply {
            setTextColor(AppTheme.muted(night))
            textSize = 14f
            gravity = Gravity.CENTER
            setLineSpacing(dp(4).toFloat(), 1f)
            text = "还没有缓存图层\n\n点下方【导入 KML / KMZ】选择文件\n也可以在地图页直接导入"
            setPadding(dp(16), dp(36), dp(16), dp(16))
        }
        root.addView(emptyView)

        val importBtn = button("导入 KML / KMZ") {
            try {
                picker.launch(arrayOf("*/*"))
            } catch (e: Exception) {
                toast("无法打开文件选择器：${e.message}")
            }
        }
        // 直接放在纵向根布局里：不能用横向按钮的 weight=1（否则宽度变 0 看不见）
        importBtn.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply {
            topMargin = dp(4)
        }
        root.addView(importBtn)

        setContentView(root)
    }

    private fun button(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 12f
            isAllCaps = false
            setTextColor(AppTheme.text(night))
            backgroundTintList = ColorStateList.valueOf(AppTheme.btnBg(night))
            minimumWidth = 0
            minWidth = 0
            minimumHeight = 0
            minHeight = 0
            setPadding(dp(10), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            }
            setOnClickListener { onClick() }
        }

    private fun reload() {
        val layers = LayerStore.list(this)
        val activeId = LayerStore.activeId(this)
        titleView.text = "图层缓存（${layers.size}）"
        listBox.removeAllViews()
        if (layers.isEmpty()) {
            emptyView.visibility = View.VISIBLE
            return
        }
        emptyView.visibility = View.GONE
        for (l in layers) listBox.addView(card(l, l.id == activeId))
    }

    private fun card(l: LayerInfo, active: Boolean): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(if (active) AppTheme.cardActive(night) else AppTheme.card(night))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(if (active) 2 else 1), if (active) AppTheme.accent(night) else AppTheme.accentSoft(night))
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        val title = TextView(this).apply {
            setTextColor(if (active) AppTheme.accent(night) else AppTheme.text(night))
            textSize = 15f
            text = if (active) "● ${l.name}（当前）" else l.name
        }
        val sub = TextView(this).apply {
            setTextColor(AppTheme.subText(night))
            textSize = 12f
            setLineSpacing(dp(2).toFloat(), 1f)
            text = String.format(
                Locale.US,
                "导入 %s · 点 %d · 线 %d · 面 %d · 共 %d 个要素\n缓存文件 %s（%.1f KB）",
                Fmt.dateTime(l.importedAt), l.pointCount, l.lineCount, l.polyCount, l.features.size,
                l.file.name, l.file.length() / 1024.0
            )
            setPadding(0, dp(4), 0, dp(8))
        }
        box.addView(title)
        box.addView(sub)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button(if (active) "当前使用" else "设为当前") {
            if (!active) {
                LayerStore.setActive(this, l.id)
                toast("已切换图层：${l.name}")
                reload()
            }
        })
        row.addView(button("删除") { confirmDelete(l, active) })
        box.addView(row)

        box.setOnClickListener {
            if (!active) {
                LayerStore.setActive(this, l.id)
                toast("已切换图层：${l.name}")
                reload()
            }
        }
        return box
    }

    private fun confirmDelete(l: LayerInfo, active: Boolean) {
        AlertDialog.Builder(this)
            .setTitle("删除图层")
            .setMessage("确定删除图层「${l.name}」？删除后无法恢复。" + if (active) "\n这是当前图层，删除后地图上不再显示任何要素。" else "")
            .setPositiveButton("删除") { _, _ ->
                LayerStore.delete(this, l.id)
                reload()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ------------------------------------------------------------------ 导入

    private fun importFromUri(uri: Uri) {
        try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes == null || bytes.isEmpty()) {
                toast("文件读取失败")
                return
            }
            val res = KmlParser.parseAny(bytes)
            val list = res.features
            if (list.isEmpty()) {
                toast("没有解析到 KML 要素")
                return
            }
            val remote = applyIcons(res)
            val layer = LayerStore.add(this, displayNameOf(uri), list)
            reload()
            var msg = "已导入图层「${layer.name}」：${list.size} 个要素"
            if (remote.isNotEmpty()) msg += "（${remote.size} 个网络图标后台加载）"
            toast(msg)
            if (remote.isNotEmpty()) downloadRemoteIcons(layer.id, remote, layer.features)
        } catch (e: Exception) {
            toast("导入失败：${e.message}")
        }
    }

    /** KMZ 内嵌图片写到 filesDir/icons，http 图标记下来后台下载。 */
    private fun applyIcons(res: KmlParseResult): List<Pair<GeoFeature, String>> {
        val dir = File(filesDir, "icons").apply { mkdirs() }
        val remote = ArrayList<Pair<GeoFeature, String>>()
        for (f in res.features) {
            val raw = f.icon.trim()
            if (raw.isEmpty()) continue
            if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
                if (remote.size < 24) remote.add(f to raw)
                f.icon = ""
                continue
            }
            val data = res.icons[raw]
            if (data == null) {
                f.icon = ""
                continue
            }
            val ext = raw.substringAfterLast('.', "").lowercase(Locale.ROOT)
                .let { if (it in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")) it else "png" }
            val file = File(dir, sha1(raw) + "." + ext)
            try {
                if (!file.exists() || file.length() != data.size.toLong()) file.writeBytes(data)
                f.icon = file.absolutePath
            } catch (_: Exception) {
                f.icon = ""
            }
        }
        return remote
    }

    private fun downloadRemoteIcons(layerId: String, items: List<Pair<GeoFeature, String>>, all: List<GeoFeature>) {
        Thread {
            val dir = File(filesDir, "icons").apply { mkdirs() }
            var ok = 0
            for ((f, urlStr) in items) {
                try {
                    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 3500
                        readTimeout = 3500
                        instanceFollowRedirects = true
                    }
                    try {
                        if (conn.responseCode !in 200..299) continue
                        val data = conn.inputStream.use { it.readBytes() }
                        if (data.isEmpty() || data.size > 2 * 1024 * 1024) continue
                        val ext = urlStr.substringBefore('?').substringAfterLast('.', "").lowercase(Locale.ROOT)
                            .let { if (it in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")) it else "png" }
                        val file = File(dir, sha1(urlStr) + "." + ext)
                        file.writeBytes(data)
                        f.icon = file.absolutePath
                        ok++
                    } finally {
                        conn.disconnect()
                    }
                } catch (_: Exception) {
                }
            }
            if (ok > 0) runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                LayerStore.update(this, layerId, all)
                reload()
                toast("已加载 $ok 个网络图标")
            }
        }.start()
    }

    private fun displayNameOf(uri: Uri): String {
        var name = ""
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: ""
            }
        } catch (_: Exception) {
        }
        if (name.isBlank()) name = uri.lastPathSegment ?: ""
        name = name.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        if (dot > 0) name = name.substring(0, dot)
        return name.trim().ifEmpty { "KML图层" }
    }

    private fun sha1(s: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        return md.digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun toast(msg: String) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
    }
}
