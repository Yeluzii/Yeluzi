package com.ychen.offlinenav

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 地图与缓存：
 *  ① 底图包列表（已导入/已下载的 2D MBTiles），可切换、删除、从文件导入
 *  ② 在线下载 2D 底图（OSM 栅格瓦片 → MBTiles）
 *  ③ 在线下载 3D 地形数据（Terrarium 高程瓦片 → MBTiles），并可打开 3D 地形浏览
 */
class MapsActivity : AppCompatActivity() {

    private lateinit var statusView: TextView
    private lateinit var mapBox: LinearLayout
    private lateinit var terrainBox: LinearLayout
    private lateinit var btnOpenTerrain: Button

    // 2D 下载面板
    private lateinit var picker2: RegionPicker
    private lateinit var spinnerSource: Spinner
    private lateinit var spinnerZoom2: Spinner
    private lateinit var calc2: TextView
    private lateinit var btnDownload2: Button
    private lateinit var btnCancel2: Button
    private lateinit var progress2: ProgressBar
    private lateinit var text2: TextView

    // 3D 地形下载面板
    private lateinit var pickerT: RegionPicker
    private lateinit var spinnerZoomT: Spinner
    private lateinit var calcT: TextView
    private lateinit var btnDownloadT: Button
    private lateinit var btnCancelT: Button
    private lateinit var progressT: ProgressBar
    private lateinit var textT: TextView

    private val density: Float get() = resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private val night: Boolean get() = AppTheme.isNight(this)

    private val zoom2Options = listOf("12", "13", "14", "15", "16", "17")
    private val zoomTOptions = listOf("11", "12", "13")

    private var busy = false
    private var busyKind = ""
    private val cancelFlag = AtomicBoolean(false)
    private var taskToken = 0
    private var downloadThread: Thread? = null

    private val pickMap = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importMapFile(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        reload()
        updateCalc2D()
        updateCalcTerrain()
    }

    override fun onResume() {
        super.onResume()
        if (!busy) reload()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (busy) cancelFlag.set(true)
    }

    // ------------------------------------------------------------------ UI

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(AppTheme.bg(night))
            setPadding(dp(10), dp(8), dp(10), dp(6))
            fitsSystemWindows = true
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(button("← 返回", 0f) { finish() })
        top.addView(TextView(this).apply {
            setTextColor(AppTheme.text(night))
            textSize = 16f
            text = "地图与缓存"
            setPadding(dp(10), 0, 0, 0)
        })
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        statusView = TextView(this).apply {
            setTextColor(AppTheme.muted(night))
            textSize = 11f
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(2), dp(6), dp(2), dp(2))
        }
        root.addView(statusView)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isFillViewport = true
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        scroll.addView(content)
        root.addView(scroll)

        // ---------------- ① 底图包
        content.addView(sectionHeader("① 底图包 · 2D 栅格（MBTiles）"))
        mapBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(mapBox)
        val importRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        importRow.addView(button("从文件导入 .mbtiles", 1f) {
            try {
                pickMap.launch(arrayOf("*/*"))
            } catch (e: Exception) {
                toast("无法打开文件选择器：${e.message}")
            }
        })
        content.addView(importRow)

        // ---------------- ② 下载 2D
        content.addView(sectionHeader("② 在线下载 2D 底图（任意城市 · 免费公共瓦片）"))
        val panel2 = panel()
        picker2 = RegionPicker(panel2) { updateCalc2D() }
        panel2.addView(label("瓦片源（WGS84 无偏移，下载后可随时在 ① 里切换）"))
        spinnerSource = makeSpinner(MapDownloader.sources.map { it.label }.toMutableList())
        panel2.addView(spinnerSource, matchWrap())
        panel2.addView(label("最大缩放级别（最小级别自动取 最大−4，保证低级别也有底图）"))
        spinnerZoom2 = makeSpinner(zoom2Options.toMutableList())
        spinnerZoom2.setSelection(1) // 默认 13
        panel2.addView(spinnerZoom2, wrapWrap())
        calc2 = calcView()
        panel2.addView(calc2, matchWrap())
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnDownload2 = button("开始下载 2D 底图", 1f) { startDownload2D() }
        btnCancel2 = button("取消", 1f) { cancelDownload() }
        btnCancel2.visibility = View.GONE
        row2.addView(btnDownload2)
        row2.addView(btnCancel2)
        panel2.addView(row2)
        progress2 = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            layoutParams = matchWrap().apply { topMargin = dp(6) }
        }
        panel2.addView(progress2)
        text2 = progressText()
        panel2.addView(text2)
        panel2.addView(note("可搜索全球任意城市/地名（Photon / OSM 公共地名服务），或选「自定义范围」填 西,南,东,北。下载的是 2D 图片瓦片，存成 MBTiles 后完全离线可用。\n以上都是免费公共服务，只适合个人小范围使用，请勿大面积或高频抓取；大范围/商用请改用带 Key 的官方服务（天地图、MapTiler 等）。高德/百度瓦片使用 GCJ-02/BD-09 坐标，会与 GPS、KML 相差约 500 m，因此未收录。"))
        content.addView(panel2)

        // ---------------- ③ 3D 地形
        content.addView(sectionHeader("③ 3D 地形数据 · DEM 高程（Terrarium）"))
        content.addView(note("真正的 3D 需要海拔数据：2D 瓦片只提供“贴图”，这里下载的是高程（每张瓦片是 RGB 编码的海拔）。下载后可在「3D 地形」里查看真实起伏，也能在后续导航里叠加到 2D 底图上；主界面【3D】倾斜视角目前只倾斜当前 2D 底图。"))
        terrainBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(terrainBox)
        btnOpenTerrain = button("打开 3D 地形浏览", 1f) {
            startActivity(Intent(this@MapsActivity, Terrain3DActivity::class.java))
        }
        content.addView(btnOpenTerrain, matchWrap().apply { topMargin = dp(2) })

        val panelT = panel()
        panelT.layoutParams = matchWrap().apply { topMargin = dp(8) }
        pickerT = RegionPicker(panelT) { updateCalcTerrain() }
        panelT.addView(label("最大缩放级别（越高越精细、体积越大；最小级别自动取 最大−2）"))
        spinnerZoomT = makeSpinner(zoomTOptions.toMutableList())
        spinnerZoomT.setSelection(1) // 默认 z12
        panelT.addView(spinnerZoomT, wrapWrap())
        calcT = calcView()
        panelT.addView(calcT, matchWrap())
        val rowT = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnDownloadT = button("下载 3D 地形", 1f) { startDownloadTerrain() }
        btnCancelT = button("取消", 1f) { cancelDownload() }
        btnCancelT.visibility = View.GONE
        rowT.addView(btnDownloadT)
        rowT.addView(btnCancelT)
        panelT.addView(rowT)
        progressT = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            layoutParams = matchWrap().apply { topMargin = dp(6) }
        }
        panelT.addView(progressT)
        textT = progressText()
        panelT.addView(textT)
        panelT.addView(note("高程瓦片源：AWS Open Data · Terrain Tiles（Terrarium 编码，s3.amazonaws.com/elevation-tiles-prod），覆盖全球陆地，任意城市都能下载；约 30 m/像素（z12）。下载后自动设为当前地形包。"))
        content.addView(panelT)

        spinnerSource.onItemSelectedListener = simpleSelect { updateCalc2D() }
        spinnerZoom2.onItemSelectedListener = simpleSelect { updateCalc2D() }
        spinnerZoomT.onItemSelectedListener = simpleSelect { updateCalcTerrain() }

        setContentView(root)
    }

    private fun simpleSelect(cb: () -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = cb()
        override fun onNothingSelected(parent: AdapterView<*>?) {}
    }

    private fun sectionHeader(t: String): TextView = TextView(this).apply {
        setTextColor(AppTheme.accent(night))
        textSize = 13f
        text = t
        setPadding(dp(2), dp(12), dp(2), dp(6))
    }

    private fun panel(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(AppTheme.card(night))
            cornerRadius = dp(12).toFloat()
            setStroke(dp(1), AppTheme.accentSoft(night))
        }
        setPadding(dp(10), dp(8), dp(10), dp(10))
    }

    private fun label(t: String): TextView = TextView(this).apply {
        setTextColor(AppTheme.subText(night))
        textSize = 11f
        text = t
        setPadding(0, dp(6), 0, dp(2))
    }

    private fun note(t: String): TextView = TextView(this).apply {
        setTextColor(AppTheme.faint(night))
        textSize = 10.5f
        text = t
        setLineSpacing(dp(2).toFloat(), 1f)
        setPadding(dp(2), dp(6), dp(2), dp(4))
    }

    private fun calcView(): TextView = TextView(this).apply {
        setTextColor(AppTheme.calcText(night))
        textSize = 12f
        setPadding(0, dp(4), 0, dp(6))
    }

    private fun progressText(): TextView = TextView(this).apply {
        setTextColor(AppTheme.subText(night))
        textSize = 11f
        text = "准备下载…"
        visibility = View.GONE
        setPadding(0, dp(4), 0, 0)
    }

    private fun customEdit(hintText: String): EditText = EditText(this).apply {
        hint = hintText
        setHintTextColor(AppTheme.hint(night))
        setTextColor(AppTheme.text(night))
        textSize = 12f
        inputType = InputType.TYPE_CLASS_TEXT
        isSingleLine = true
        background = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(AppTheme.inputBg(night))
            setStroke(dp(1), AppTheme.accentSoft(night))
        }
        setPadding(dp(8), dp(8), dp(8), dp(8))
    }

    private fun makeSpinner(items: MutableList<String>): Spinner = Spinner(this).apply {
        adapter = spinnerAdapter(items)
        setPadding(0, 0, 0, 0)
    }

    private fun spinnerAdapter(items: MutableList<String>): ArrayAdapter<String> =
        object : ArrayAdapter<String>(this@MapsActivity, android.R.layout.simple_spinner_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(AppTheme.text(night))
                v.textSize = 13f
                v.setPadding(dp(8), dp(8), dp(8), dp(8))
                return v
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getDropDownView(position, convertView, parent) as TextView
                v.setTextColor(0xFF102027.toInt())
                v.textSize = 14f
                v.setPadding(dp(12), dp(10), dp(12), dp(10))
                return v
            }
        }

    private fun matchWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun wrapWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun button(text: String, weight: Float, onClick: () -> Unit): Button =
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
            layoutParams = if (weight > 0f) {
                LinearLayout.LayoutParams(0, dp(40), weight).apply { setMargins(dp(2), 0, dp(2), 0) }
            } else {
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40))
            }
            setOnClickListener { onClick() }
        }

    // ------------------------------------------------------------------ 列表

    private fun reload() {
        if (!busy) MapStore.cleanupTemp(this)
        statusView.text = "当前底图：${MapStore.nameOf(this)}\n当前 3D 地形：${TerrainStore.nameOf(this)}"

        // 底图包
        mapBox.removeAllViews()
        val activeMap = MapStore.activeId(this)
        mapBox.addView(onlineCard(activeMap == null))
        val maps = MapStore.list(this)
        for (m in maps) mapBox.addView(mapCard(m, m.id == activeMap))

        // 3D 地形包
        terrainBox.removeAllViews()
        val activeT = TerrainStore.activeId(this)
        val terrains = TerrainStore.list(this)
        if (terrains.isEmpty()) {
            terrainBox.addView(TextView(this).apply {
                setTextColor(AppTheme.muted(night))
                textSize = 12f
                text = "还没有 3D 地形包（用下面的面板在线下载）"
                setPadding(dp(4), dp(4), dp(4), dp(8))
            })
        }
        for (t in terrains) terrainBox.addView(terrainCard(t, t.id == activeT))
        btnOpenTerrain.isEnabled = terrains.isNotEmpty()
        btnOpenTerrain.alpha = if (terrains.isNotEmpty()) 1f else 0.45f
    }

    private fun cardBox(active: Boolean): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(if (active) AppTheme.cardActive(night) else AppTheme.card(night))
            cornerRadius = dp(12).toFloat()
            setStroke(dp(if (active) 2 else 1), if (active) AppTheme.accent(night) else AppTheme.accentSoft(night))
        }
        setPadding(dp(10), dp(8), dp(10), dp(8))
        layoutParams = matchWrap().apply { bottomMargin = dp(8) }
    }

    private fun onlineCard(active: Boolean): View {
        val box = cardBox(active)
        box.addView(TextView(this).apply {
            setTextColor(if (active) AppTheme.accent(night) else AppTheme.text(night))
            textSize = 14f
            text = if (active) "● 在线底图（OpenStreetMap）（当前）" else "在线底图（OpenStreetMap）"
        })
        box.addView(TextView(this).apply {
            setTextColor(AppTheme.muted(night))
            textSize = 11f
            text = "联网实时加载栅格瓦片，不占存储；没网时不可用。切换离线包后会自动关闭联网取瓦片。"
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(3), 0, dp(6))
        })
        if (!active) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(button("使用在线底图", 1f) {
                MapStore.setActive(this, null)
                toast("已切换为在线底图（返回地图页生效）")
                reload()
            })
            box.addView(row)
        }
        return box
    }

    private fun mapCard(m: MapPkg, active: Boolean): View {
        val box = cardBox(active)
        box.addView(TextView(this).apply {
            setTextColor(if (active) AppTheme.accent(night) else AppTheme.text(night))
            textSize = 14f
            text = if (active) "● ${m.id}（当前）" else m.id
        })
        val zoom = if (m.minZoom == m.maxZoom && m.minZoom == 0) "未知" else "z${m.minZoom}–z${m.maxZoom}"
        val srcLine = if (m.source.isNotBlank()) "\n来源 ${m.source}" else ""
        box.addView(TextView(this).apply {
            setTextColor(AppTheme.subText(night))
            textSize = 11f
            setLineSpacing(dp(2).toFloat(), 1f)
            text = "缩放 $zoom · ${fmtSize(m.sizeBytes)}$srcLine\n范围 ${m.bounds.ifBlank { "未知" }} · maps/${m.file.name}"
            setPadding(0, dp(3), 0, dp(6))
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button(if (active) "当前使用" else "使用此底图", 1f) {
            if (!active) {
                MapStore.setActive(this, m.id)
                toast("已切换底图：${m.id}（返回地图页生效）")
                reload()
            }
        })
        row.addView(button("删除", 1f) { confirmDeleteMap(m, active) })
        box.addView(row)
        return box
    }

    private fun terrainCard(t: TerrainPkg, active: Boolean): View {
        val box = cardBox(active)
        box.addView(TextView(this).apply {
            setTextColor(if (active) AppTheme.accent(night) else AppTheme.text(night))
            textSize = 14f
            text = if (active) "● 地形：${t.id}（当前）" else "地形：${t.id}"
        })
        val zoom = if (t.minZoom == t.maxZoom && t.minZoom == 0) "未知" else "z${t.minZoom}–z${t.maxZoom}"
        box.addView(TextView(this).apply {
            setTextColor(AppTheme.subText(night))
            textSize = 11f
            setLineSpacing(dp(2).toFloat(), 1f)
            text = "高程瓦片 $zoom · ${fmtSize(t.sizeBytes)}\n范围 ${t.bounds.ifBlank { "未知" }} · terrain/${t.file.name}"
            setPadding(0, dp(3), 0, dp(6))
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button(if (active) "查看 3D 地形" else "设为当前并查看", 1f) {
            TerrainStore.setActive(this, t.id)
            startActivity(Intent(this@MapsActivity, Terrain3DActivity::class.java))
        })
        row.addView(button("删除", 1f) { confirmDeleteTerrain(t, active) })
        box.addView(row)
        return box
    }

    private fun fmtSize(bytes: Long): String =
        if (bytes >= 1048576L) String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        else String.format(Locale.US, "%.0f KB", bytes / 1024.0)

    private fun confirmDeleteMap(m: MapPkg, active: Boolean) {
        AlertDialog.Builder(this)
            .setTitle("删除底图包")
            .setMessage("确定删除「${m.id}」？" + if (active) "\n这是当前底图，删除后会切回在线底图。" else "")
            .setPositiveButton("删除") { _, _ ->
                MapStore.delete(this, m.id)
                toast("已删除底图包：${m.id}")
                reload()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmDeleteTerrain(t: TerrainPkg, active: Boolean) {
        AlertDialog.Builder(this)
            .setTitle("删除 3D 地形包")
            .setMessage("确定删除「${t.id}」？" + if (active) "\n这是当前地形包。" else "")
            .setPositiveButton("删除") { _, _ ->
                TerrainStore.delete(this, t.id)
                toast("已删除地形包：${t.id}")
                reload()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ------------------------------------------------------------------ 导入 MBTiles

    private fun importMapFile(uri: Uri) {
        toast("正在读取并校验文件…")
        Thread {
            var pkg: MapPkg? = null
            var err: String? = null
            try {
                val tmp = File(cacheDir, "import_map.mbtiles")
                if (tmp.exists()) tmp.delete()
                contentResolver.openInputStream(uri)?.use { ins ->
                    tmp.outputStream().use { out -> ins.copyTo(out) }
                }
                if (tmp.exists() && tmp.length() > 512) {
                    val name = displayNameOf(uri).removeSuffix(".mbtiles").ifBlank { "导入的地图" }
                    pkg = MapStore.registerFile(applicationContext, tmp, name, move = false)
                }
                tmp.delete()
            } catch (e: Exception) {
                err = e.message
            }
            val result = pkg
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (result != null) {
                    MapStore.setActive(this, result.id)
                    toast("已导入并切换底图：${result.id}")
                    reload()
                } else {
                    toast("导入失败：不是有效的 MBTiles 文件" + (err?.let { "（$it）" } ?: ""))
                }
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
        return name.substringAfterLast('/').trim()
    }

    // ------------------------------------------------------------------ 区域 / 计算

    private fun parseCustom(raw: String): MapDownloader.Region? {
        val t = raw.replace('，', ',').replace(' ', ',')
        val p = t.split(",").filter { it.isNotBlank() }.mapNotNull { it.trim().toDoubleOrNull() }
        if (p.size != 4) return null
        val w = p[0]
        val s = p[1]
        val e = p[2]
        val n = p[3]
        if (w >= e || s >= n || w < -180 || e > 180 || s < -85 || n > 85) return null
        return MapDownloader.Region(String.format(Locale.US, "自定义-%.3f_%.3f", w, s), w, s, e, n)
    }

    private fun selectedSource(): MapDownloader.Source =
        MapDownloader.sources[spinnerSource.selectedItemPosition.coerceIn(0, MapDownloader.sources.size - 1)]

    /**
     * 区域选择器（2D 底图与 3D 地形共用）：
     * 搜索框（任意地名 / 纬度,经度）→ 下拉框（预设里南京的保留在前 + 搜索结果 + 自定义范围）
     */
    private inner class RegionPicker(private val panel: LinearLayout, private val onChange: () -> Unit) {
        private var found: MapDownloader.Region? = null
        private lateinit var spinner: Spinner
        private lateinit var custom: EditText
        private lateinit var searchEdit: EditText
        private lateinit var searchStatus: TextView
        private var searching = false

        init {
            panel.addView(label("区域（可搜任意城市/地名，或输入 纬度,经度）"))
            val row = LinearLayout(this@MapsActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            searchEdit = customEdit("例：杭州 / 西湖 / 30.25,120.15")
            row.addView(searchEdit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val searchBtn = button("搜索", 0f) { doSearch() }
            searchBtn.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply {
                setMargins(dp(4), 0, 0, 0)
            }
            row.addView(searchBtn)
            panel.addView(row, matchWrap())

            searchStatus = TextView(this@MapsActivity).apply {
                setTextColor(AppTheme.muted(night))
                textSize = 10.5f
                setLineSpacing(dp(2).toFloat(), 1f)
                setPadding(0, dp(3), 0, 0)
                visibility = View.GONE
            }
            panel.addView(searchStatus, matchWrap())

            spinner = makeSpinner(items())
            panel.addView(spinner, matchWrap())
            custom = customEdit("例：118.70,31.90,118.90,32.10（西,南,东,北）")
            custom.visibility = View.GONE
            custom.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) = onChange()
            })
            panel.addView(custom, matchWrap())

            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    custom.visibility = if (position == items().lastIndex) View.VISIBLE else View.GONE
                    onChange()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

        private fun items(): MutableList<String> {
            val list = ArrayList<String>()
            MapDownloader.presets.forEach { list.add(it.name) }
            found?.let { list.add("搜索结果：${it.name}") }
            list.add("自定义范围…")
            return list
        }

        private fun doSearch() {
            if (searching) return
            val q = searchEdit.text.toString().trim()
            if (q.isEmpty()) {
                toast("请输入城市、地名，或 纬度,经度")
                return
            }
            searching = true
            searchStatus.visibility = View.VISIBLE
            searchStatus.text = "正在搜索「$q」…"
            Thread {
                val r = PlaceSearch.search(q)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    searching = false
                    if (r == null) {
                        searchStatus.text = "没找到「$q」：请换个说法（如只填城市名），或选「自定义范围」填 西,南,东,北"
                    } else {
                        found = r.region
                        spinner.adapter = spinnerAdapter(items())
                        spinner.setSelection(MapDownloader.presets.size, false)
                        searchStatus.text = "已取景：${r.name}\n${r.detail}"
                        custom.visibility = View.GONE
                        onChange()
                    }
                }
            }.start()
        }

        /** 当前选中区域；自定义范围没填完整/不合法时返回 null（不弹提示） */
        fun peekRegion(): MapDownloader.Region? {
            val idx = spinner.selectedItemPosition
            if (idx in MapDownloader.presets.indices) return MapDownloader.presets[idx]
            val f = found
            if (f != null && idx == MapDownloader.presets.size) return f
            return parseCustom(custom.text.toString())
        }

        fun currentRegion(): MapDownloader.Region? {
            val r = peekRegion()
            if (r == null) toast("自定义范围格式：西,南,东,北（4 个经纬度数字，需 西<东、南<北）")
            return r
        }
    }

    private fun updateCalc2D() {
        if (!::spinnerZoom2.isInitialized || !::spinnerSource.isInitialized || !::picker2.isInitialized) return
        val src = selectedSource()
        val maxz = minOf(zoom2Options[spinnerZoom2.selectedItemPosition.coerceIn(0, zoom2Options.size - 1)].toInt(), src.maxZoom)
        val minz = MapDownloader.minZoomFor(maxz)
        val region = picker2.peekRegion()
        if (region == null) {
            calc2.text = "自定义范围：z$minz–z$maxz（填好 西,南,东,北 后自动计算瓦片数）"
            return
        }
        val tiles = MapDownloader.tileCount(region, minz, maxz)
        calc2.text = "${region.name} · ${src.label}\nz$minz–z$maxz · 约 $tiles 张瓦片 · 预计 ${String.format(Locale.US, "%.1f", MapDownloader.estimateMb(tiles, src.id))} MB"
    }

    private fun updateCalcTerrain() {
        if (!::spinnerZoomT.isInitialized || !::pickerT.isInitialized) return
        val maxz = zoomTOptions[spinnerZoomT.selectedItemPosition.coerceIn(0, zoomTOptions.size - 1)].toInt()
        val minz = TerrainDownloader.minZoomFor(maxz)
        val region = pickerT.peekRegion()
        if (region == null) {
            calcT.text = "自定义范围：z$minz–z$maxz（填好 西,南,东,北 后自动计算瓦片数）"
            return
        }
        val tiles = TerrainDownloader.tileCount(region, minz, maxz)
        calcT.text = "${region.name} · z$minz–z$maxz · 约 $tiles 张高程瓦片 · 预计 ${String.format(Locale.US, "%.1f", TerrainDownloader.estimateMb(tiles))} MB"
    }

    // ------------------------------------------------------------------ 下载

    private fun setBusy(kind: String?) {
        busy = kind != null
        busyKind = kind ?: ""
        val is2 = kind == "2d"
        val isT = kind == "terrain"
        btnDownload2.isEnabled = kind == null
        btnDownloadT.isEnabled = kind == null
        btnDownload2.alpha = if (kind == null) 1f else 0.45f
        btnDownloadT.alpha = if (kind == null) 1f else 0.45f
        btnCancel2.visibility = if (is2) View.VISIBLE else View.GONE
        btnCancelT.visibility = if (isT) View.VISIBLE else View.GONE
        if (!is2) {
            progress2.visibility = View.GONE
            text2.visibility = View.GONE
        }
        if (!isT) {
            progressT.visibility = View.GONE
            textT.visibility = View.GONE
        }
    }

    private fun cancelDownload() {
        if (busy) {
            cancelFlag.set(true)
            if (busyKind == "2d") text2.text = "正在取消…" else textT.text = "正在取消…"
        }
    }

    private fun startDownload2D() {
        if (busy) return
        val region = picker2.currentRegion() ?: return
        val src = selectedSource()
        val maxz = minOf(zoom2Options[spinnerZoom2.selectedItemPosition.coerceIn(0, zoom2Options.size - 1)].toInt(), src.maxZoom)
        val minz = MapDownloader.minZoomFor(maxz)
        val tiles = MapDownloader.tileCount(region, minz, maxz)
        if (tiles <= 0) {
            toast("该范围没有瓦片")
            return
        }
        if (tiles > 20000) {
            toast("范围太大（约 $tiles 张瓦片），请调低最大缩放级别或缩小范围")
            return
        }
        val name = "${region.name}-2D-z$maxz"
        val token = ++taskToken
        cancelFlag.set(false)
        setBusy("2d")
        progress2.progress = 0
        progress2.visibility = View.VISIBLE
        text2.visibility = View.VISIBLE
        text2.text = "准备下载 0 / $tiles 张…"
        downloadThread = Thread {
            val pkg = MapDownloader.download(
                applicationContext, name, region, minz, maxz,
                { done, total ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed || token != taskToken || !busy) return@runOnUiThread
                        val pct = if (total > 0) done * 100 / total else 0
                        progress2.progress = pct
                        text2.text = if (cancelFlag.get()) "正在取消…"
                        else String.format(Locale.US, "正在下载 2D 底图 %d / %d 张（%d%%）", done, total, pct)
                    }
                },
                { cancelFlag.get() },
                src
            )
            runOnUiThread {
                if (isFinishing || isDestroyed || token != taskToken) return@runOnUiThread
                setBusy(null)
                if (pkg != null) {
                    MapStore.setActive(this, pkg.id)
                    toast("2D 底图下载完成，已设为当前底图：${pkg.id}")
                    reload()
                } else {
                    toast(if (cancelFlag.get()) "已取消下载" else "下载失败：没有取到瓦片，请检查网络后重试")
                }
            }
        }.also { it.start() }
    }

    private fun startDownloadTerrain() {
        if (busy) return
        val region = pickerT.currentRegion() ?: return
        val maxz = zoomTOptions[spinnerZoomT.selectedItemPosition.coerceIn(0, zoomTOptions.size - 1)].toInt()
        val minz = TerrainDownloader.minZoomFor(maxz)
        val tiles = TerrainDownloader.tileCount(region, minz, maxz)
        if (tiles <= 0) {
            toast("该范围没有瓦片")
            return
        }
        if (tiles > 20000) {
            toast("范围太大（约 $tiles 张瓦片），请调低最大缩放级别")
            return
        }
        val name = "地形-${region.name}-z$maxz"
        val token = ++taskToken
        cancelFlag.set(false)
        setBusy("terrain")
        progressT.progress = 0
        progressT.visibility = View.VISIBLE
        textT.visibility = View.VISIBLE
        textT.text = "准备下载 0 / $tiles 张高程瓦片…"
        downloadThread = Thread {
            val pkg = TerrainDownloader.download(
                applicationContext, name, region, minz, maxz,
                { done, total ->
                    runOnUiThread {
                        if (isFinishing || isDestroyed || token != taskToken || !busy) return@runOnUiThread
                        val pct = if (total > 0) done * 100 / total else 0
                        progressT.progress = pct
                        textT.text = if (cancelFlag.get()) "正在取消…"
                        else String.format(Locale.US, "正在下载 3D 地形 %d / %d 张（%d%%）", done, total, pct)
                    }
                },
                { cancelFlag.get() }
            )
            runOnUiThread {
                if (isFinishing || isDestroyed || token != taskToken) return@runOnUiThread
                setBusy(null)
                if (pkg != null) {
                    TerrainStore.setActive(this, pkg.id)
                    toast("3D 地形下载完成：${pkg.id}（点【打开 3D 地形浏览】查看）")
                    reload()
                } else {
                    toast(if (cancelFlag.get()) "已取消下载" else "下载失败：没有取到高程瓦片，请检查网络后重试")
                }
            }
        }.also { it.start() }
    }

    private fun toast(msg: String) {
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()
    }
}
