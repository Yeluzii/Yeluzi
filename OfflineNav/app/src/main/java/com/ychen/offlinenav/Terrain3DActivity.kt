package com.ychen.offlinenav

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** 3D 地形浏览：用下载好的 DEM 高程包渲染真实起伏的地形，可旋转/俯仰/缩放。 */
class Terrain3DActivity : AppCompatActivity() {

    private lateinit var terrainView: Terrain3DView
    private lateinit var titleView: TextView
    private lateinit var infoView: TextView
    private var shownId: String? = null
    private var meshInfo = ""
    private val handler = Handler(Looper.getMainLooper())

    private val density: Float get() = resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    private val ticker = object : Runnable {
        override fun run() {
            terrainView.invalidate()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        syncPack()
        handler.postDelayed(ticker, 1000L)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    override fun onDestroy() {
        super.onDestroy()
        terrainView.release()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF08111A.toInt())
            setPadding(dp(6), dp(6), dp(6), dp(6))
            fitsSystemWindows = true
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(button("← 返回") { finish() })
        titleView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            text = "3D 地形"
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(8), 0, dp(4), 0)
        }
        top.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(button("重置") { terrainView.resetCamera() })
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        infoView = TextView(this).apply {
            setTextColor(0xFF90A4AE.toInt())
            textSize = 11f
            setPadding(dp(4), dp(4), dp(4), dp(2))
        }
        root.addView(infoView)

        terrainView = Terrain3DView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            onInfo = { s ->
                meshInfo = s
                refreshInfo()
            }
        }
        root.addView(terrainView)

        val hint = TextView(this).apply {
            setTextColor(0xFF78909C.toInt())
            textSize = 10f
            text = "单指拖动：旋转 / 俯仰 · 双指捏合：缩放 · 双击：复位 · 白杆蓝点是当前定位（高程取自地形包）"
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        root.addView(hint)

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bottom.addView(button("起伏 −") { terrainView.exagDown() })
        bottom.addView(button("起伏 +") { terrainView.exagUp() })
        bottom.addView(button("定位") {
            terrainView.focusOnCurrent()
            terrainView.invalidate()
        })
        bottom.addView(button("地形包") { startActivity(Intent(this@Terrain3DActivity, MapsActivity::class.java)) })
        root.addView(bottom)

        setContentView(root)
    }

    private fun syncPack() {
        val list = TerrainStore.list(this)
        val active = TerrainStore.activeId(this)
        val p = list.firstOrNull { it.id == active } ?: list.firstOrNull()
        if (p == null) {
            shownId = null
            rangeText = ""
            titleView.text = "3D 地形（无数据）"
            meshInfo = "还没有 3D 地形包：请到「地图」页下载，或点右下角【地形包】"
            refreshInfo()
            terrainView.setPack(null)
            return
        }
        rangeText = if (p.minZoom == p.maxZoom) "z${p.maxZoom}" else "z${p.minZoom}–z${p.maxZoom}"
        titleView.text = "3D 地形 · ${p.id}"
        if (p.id != shownId) {
            shownId = p.id
            meshInfo = ""
            terrainView.setPack(p)
        }
        refreshInfo()
    }

    private var rangeText = ""

    private fun refreshInfo() {
        val parts = ArrayList<String>()
        if (rangeText.isNotEmpty()) parts.add("高程瓦片 $rangeText")
        if (meshInfo.isNotEmpty()) parts.add(meshInfo)
        infoView.text = parts.joinToString(" · ")
    }

    private fun button(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            backgroundTintList = ColorStateList.valueOf(0xFF37474F.toInt())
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
}
