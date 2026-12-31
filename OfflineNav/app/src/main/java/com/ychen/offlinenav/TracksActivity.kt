package com.ychen.offlinenav

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/** 轨迹列表：查看已录制的轨迹，回放 / 导出视频 / 删除。 */
class TracksActivity : AppCompatActivity() {

    private lateinit var listBox: LinearLayout
    private lateinit var emptyView: TextView
    private lateinit var titleView: TextView

    private val density: Float get() = resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()
    private val night: Boolean get() = AppTheme.isNight(this)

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
            text = "轨迹记录"
            setPadding(dp(10), 0, 0, 0)
        }
        top.addView(titleView)
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(8)
            }
        }
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listBox)
        root.addView(scroll)

        emptyView = TextView(this).apply {
            setTextColor(AppTheme.muted(night))
            textSize = 14f
            gravity = Gravity.CENTER
            setLineSpacing(dp(4).toFloat(), 1f)
            text = "还没有轨迹记录\n\n回到地图页，点【● 开始录制】开始记录\n暂停后长按【长按结束】保存\n保存完可直接播放或导出轨迹视频"
            setPadding(dp(16), dp(48), dp(16), dp(16))
        }
        root.addView(emptyView)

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
        val tracks = TrackStore.list(this)
        titleView.text = "轨迹记录（${tracks.size}）"
        listBox.removeAllViews()
        if (tracks.isEmpty()) {
            emptyView.visibility = View.VISIBLE
            return
        }
        emptyView.visibility = View.GONE
        for (t in tracks) listBox.addView(card(t))
    }

    private fun card(t: Track): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(AppTheme.card(night))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), AppTheme.accentSoft(night))
            }
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        val title = TextView(this).apply {
            setTextColor(AppTheme.text(night))
            textSize = 15f
            text = t.name
        }
        val sub = TextView(this).apply {
            setTextColor(AppTheme.subText(night))
            textSize = 12f
            setLineSpacing(dp(2).toFloat(), 1f)
            text = String.format(
                Locale.US,
                "用时 %s · 路程 %s · 均速 %s\n最高 %s · 爬升 %.0f m · 采样 %d 点",
                Fmt.duration(t.durationMs), Fmt.distance(t.distanceM), Fmt.speed(t.avgSpeedMps.toFloat()),
                Fmt.speed(t.maxSpeedMps), t.altGainM, t.points.size
            )
            setPadding(0, dp(4), 0, dp(8))
        }
        box.addView(title)
        box.addView(sub)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button("回放") {
            startActivity(
                Intent(this, PlaybackActivity::class.java).putExtra(PlaybackActivity.EXTRA_TRACK_ID, t.id)
            )
        })
        row.addView(button("导出视频") {
            startActivity(
                Intent(this, PlaybackActivity::class.java)
                    .putExtra(PlaybackActivity.EXTRA_TRACK_ID, t.id)
                    .putExtra(PlaybackActivity.EXTRA_AUTO_EXPORT, true)
            )
        })
        row.addView(button("删除") { confirmDelete(t) })
        box.addView(row)

        // 点整张卡片也能进入回放
        box.setOnClickListener {
            startActivity(
                Intent(this, PlaybackActivity::class.java).putExtra(PlaybackActivity.EXTRA_TRACK_ID, t.id)
            )
        }
        return box
    }

    private fun confirmDelete(t: Track) {
        AlertDialog.Builder(this)
            .setTitle("删除轨迹")
            .setMessage("确定删除「${t.name}」？删除后无法恢复。")
            .setPositiveButton("删除") { _, _ ->
                TrackStore.delete(this, t.id)
                reload()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
