package com.ychen.offlinenav

import android.content.ContentValues
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.modules.OfflineTileProvider
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.tileprovider.util.SimpleRegisterReceiver
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** 轨迹回放页：沿轨迹按时间推进，支持暂停/拖动进度/倍速/3D 视角，并可导出轨迹视频（MP4）。 */
class PlaybackActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TRACK_ID = "track_id"
        const val EXTRA_AUTO_EXPORT = "auto_export"
        private val SPEEDS = floatArrayOf(1f, 2f, 4f, 8f)
    }

    private lateinit var mapView: MapView
    private lateinit var track: Track
    private lateinit var titleView: TextView
    private lateinit var statsView: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playBtn: Button
    private lateinit var speedBtn: Button
    private lateinit var exportBtn: Button
    private lateinit var btn3d: Button
    private lateinit var skyView: View
    private lateinit var fullLine: Polyline
    private lateinit var doneLine: Polyline
    private lateinit var marker: Marker
    private val dot by lazy { HeadingDotDrawable(this) }
    private val night: Boolean get() = AppTheme.isNight(this)

    private val travelPts = ArrayList<GeoPoint>()
    private var travelBase = 0
    private var hasSynthetic = false

    private var progressMs = 0L
    private var playing = false
    private var speedIdx = 0
    private var scrubbing = false
    private var mode3d = false
    private var exporting = false
    private var autoExport = false
    private var lastTickAt = 0L

    private val density: Float get() = resources.displayMetrics.density
    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val dt = (now - lastTickAt).coerceIn(0L, 200L)
            lastTickAt = now
            if (playing) {
                val dur = track.durationMs.coerceAtLeast(1L)
                progressMs = (progressMs + (dt * SPEEDS[speedIdx]).toLong()).coerceAtMost(dur)
                if (progressMs >= dur) {
                    playing = false
                    updatePlayButton()
                }
            }
            updatePlaybackUi()
            handler.postDelayed(this, 40L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val conf = Configuration.getInstance()
        conf.load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
        conf.userAgentValue = packageName
        val base = File(filesDir, "osmdroid").apply { mkdirs() }
        conf.osmdroidBasePath = base
        conf.osmdroidTileCache = File(base, "tiles").apply { mkdirs() }

        val id = intent.getStringExtra(EXTRA_TRACK_ID)
        autoExport = intent.getBooleanExtra(EXTRA_AUTO_EXPORT, false)
        val t = if (id != null) TrackStore.load(this, id) else null
        if (t == null || t.points.isEmpty()) {
            toast("找不到这条轨迹")
            finish()
            return
        }
        MapStore.migrateLegacy(this)
        track = t
        buildUi()
        initMap()
        progressMs = 0L
        updatePlayButton()
        updatePlaybackUi()
        if (autoExport) handler.postDelayed({ if (!isFinishing) startExport() }, 600L)
    }

    // ------------------------------------------------------------------ UI

    private fun dp(v: Int): Int = (v * density).toInt()

    private fun fixedButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 12f
            isAllCaps = false
            setTextColor(AppTheme.btnText(night))
            backgroundTintList = ColorStateList.valueOf(AppTheme.btnBg(night))
            minimumWidth = 0
            minWidth = 0
            minimumHeight = 0
            minHeight = 0
            setPadding(dp(10), 0, dp(10), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40))
            setOnClickListener { onClick() }
        }

    private fun barButton(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 12f
            isAllCaps = false
            setTextColor(AppTheme.btnText(night))
            backgroundTintList = ColorStateList.valueOf(AppTheme.btnBg(night))
            minimumWidth = 0
            minWidth = 0
            minimumHeight = 0
            minHeight = 0
            setPadding(dp(3), 0, dp(3), 0)
            layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            }
            setOnClickListener { onClick() }
        }

    private fun buildUi() {
        val root = FrameLayout(this)

        skyView = View(this).apply {
            background = GradientDrawable().apply {
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                setColors(
                    intArrayOf(
                        0xFF040C16.toInt(), 0xFF0B2136.toInt(), 0xFF1D4761.toInt(),
                        0xFF86B4D0.toInt(), 0xFF5E8DAC.toInt()
                    ),
                    floatArrayOf(0f, 0.20f, 0.30f, 0.37f, 0.60f)
                )
            }
            visibility = View.GONE
        }
        root.addView(
            skyView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        mapView = MapView(this)
        root.addView(
            mapView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(AppTheme.barBg(night))
            setPadding(dp(6), dp(6), dp(6), dp(6))
            gravity = Gravity.CENTER_VERTICAL
        }
        topBar.addView(fixedButton("← 返回") { finish() })
        titleView = TextView(this).apply {
            setTextColor(AppTheme.text(night))
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            text = track.name
            setPadding(dp(8), 0, dp(8), 0)
        }
        topBar.addView(
            titleView,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        btn3d = fixedButton("3D") { toggle3d() }
        topBar.addView(btn3d)
        root.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP
            )
        )

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(AppTheme.barBg(night))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        statsView = TextView(this).apply {
            setTextColor(AppTheme.cyanText(night))
            textSize = 13f
            setLineSpacing(dp(2).toFloat(), 1f)
            text = "用时 --   路程 --"
        }
        seekBar = SeekBar(this).apply { max = 1000 }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        playBtn = barButton("▶ 播放") { togglePlay() }
        speedBtn = barButton("1×") { cycleSpeed() }
        exportBtn = barButton("导出视频") { startExport() }
        row.addView(playBtn)
        row.addView(speedBtn)
        row.addView(exportBtn)
        bottom.addView(statsView)
        bottom.addView(seekBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)))
        bottom.addView(row)
        root.addView(
            bottom,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
            )
        )
        setContentView(root)

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    progressMs = track.durationMs.coerceAtLeast(1L) * progress / 1000L
                    lastTickAt = SystemClock.uptimeMillis()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                scrubbing = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                scrubbing = false
                lastTickAt = SystemClock.uptimeMillis()
            }
        })
    }

    // ------------------------------------------------------------------ 地图

    /** 回放地图同样跟随黑夜/白天滤镜（底图是卫星影像时夜间只压暗不反相） */
    private fun applyPlaybackFilter() {
        try {
            mapView.mapOverlay.setColorFilter(AppTheme.mapFilter(night, AppTheme.isDarkBase(this)))
            mapView.invalidate()
        } catch (_: Exception) {
        }
    }

    private fun initMap() {
        mapView.setMultiTouchControls(true)
        // 回放用当前「地图」页选中的底图（离线包或在线）
        MapStore.apply(this, mapView)
        applyPlaybackFilter()
        dot.dark = night || AppTheme.isDarkBase(this)

        val diag = track.diagonalMeters()
        val zoom = when {
            diag < 300 -> 17.2
            diag < 800 -> 16.4
            diag < 2000 -> 15.4
            diag < 5000 -> 14.4
            else -> 13.2
        }
        mapView.controller.setZoom(zoom)
        val s0 = track.sample(0)
        mapView.controller.setCenter(GeoPoint(s0?.lat ?: 32.06, s0?.lon ?: 118.79))

        fullLine = Polyline(mapView, true).apply {
            // 未走过的轨迹：夜间白色半透明，白天深灰半透明（浅色底图上看得清）
            outlinePaint.color = if (night) 0x66FFFFFF else 0x55263238
            outlinePaint.strokeWidth = 5f * density
            outlinePaint.strokeJoin = Paint.Join.ROUND
            outlinePaint.strokeCap = Paint.Cap.ROUND
        }
        doneLine = Polyline(mapView, true).apply {
            outlinePaint.color = 0xFFFF3D5A.toInt()
            outlinePaint.strokeWidth = 7f * density
            outlinePaint.strokeJoin = Paint.Join.ROUND
            outlinePaint.strokeCap = Paint.Cap.ROUND
        }
        fullLine.setPoints(downsample(track.points, 1200))
        mapView.overlays.add(fullLine)
        mapView.overlays.add(doneLine)

        dot.heading = 0f
        marker = Marker(mapView).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = dot
            setOnMarkerClickListener { _, _ -> false }
        }
        mapView.overlays.add(marker)

        mapView.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (mode3d && ((r - l) != (or - ol) || (b - t) != (ob - ot))) applyTiltParams()
        }
    }

    private fun downsample(pts: List<TrackPoint>, maxCount: Int): List<GeoPoint> {
        if (pts.size <= maxCount) return pts.map { GeoPoint(it.lat, it.lon) }
        val step = (pts.size - 1).toDouble() / (maxCount - 1)
        val out = ArrayList<GeoPoint>(maxCount)
        for (i in 0 until maxCount) {
            val p = pts[(i * step).roundToInt().coerceIn(0, pts.size - 1)]
            out.add(GeoPoint(p.lat, p.lon))
        }
        return out
    }

    // ------------------------------------------------------------------ 回放

    private fun togglePlay() {
        if (playing) {
            playing = false
        } else {
            if (progressMs >= track.durationMs) progressMs = 0L
            playing = true
            lastTickAt = SystemClock.uptimeMillis()
        }
        updatePlayButton()
    }

    private fun updatePlayButton() {
        playBtn.text = if (playing) "⏸ 暂停" else "▶ 播放"
    }

    private fun cycleSpeed() {
        speedIdx = (speedIdx + 1) % SPEEDS.size
        speedBtn.text = "${SPEEDS[speedIdx].toInt()}×"
    }

    private fun updateTraveled(sample: TrackSample) {
        val pts = track.points
        var k = 0
        while (k < pts.size && pts[k].t <= progressMs) k++
        if (hasSynthetic && travelPts.isNotEmpty()) {
            travelPts.removeAt(travelPts.size - 1)
            hasSynthetic = false
        }
        if (k < travelBase) {
            while (travelPts.size > k) travelPts.removeAt(travelPts.size - 1)
            travelBase = k
        }
        while (travelBase < k) {
            val p = pts[travelBase]
            travelPts.add(GeoPoint(p.lat, p.lon))
            travelBase++
        }
        travelPts.add(GeoPoint(sample.lat, sample.lon))
        hasSynthetic = true
        doneLine.setPoints(ArrayList(travelPts))
    }

    private fun updatePlaybackUi() {
        val sample = track.sample(progressMs) ?: return
        val cur = GeoPoint(sample.lat, sample.lon)
        marker.position = cur
        val hdg = sample.bearing
        if (mode3d && playing) {
            val curOri = mapView.mapOrientation
            val target = (360f - hdg + 360f) % 360f
            val delta = ((target - curOri + 540f) % 360f) - 180f
            if (abs(delta) > 0.5f) {
                mapView.setMapOrientation((curOri + delta.coerceIn(-18f, 18f) + 360f) % 360f)
            }
        }
        dot.heading = ((hdg + mapView.mapOrientation) % 360f + 360f) % 360f
        mapView.controller.setCenter(cur)
        updateTraveled(sample)
        if (!scrubbing) {
            val dur = track.durationMs.coerceAtLeast(1L)
            seekBar.progress = (progressMs * 1000.0 / dur).toInt().coerceIn(0, 1000)
        }
        statsView.text = String.format(
            Locale.US, "用时 %s / %s   路程 %s / %s\n速度 %s   高程 %s   爬升 %.0f m",
            Fmt.duration(progressMs), Fmt.duration(track.durationMs),
            Fmt.distance(sample.distM), Fmt.distance(track.distanceM),
            Fmt.speed(sample.speed), Fmt.altitude(sample.alt), track.altGainM
        )
    }

    // ------------------------------------------------------------------ 3D

    private fun toggle3d() {
        mode3d = !mode3d
        btn3d.text = if (mode3d) "3D●" else "3D"
        btn3d.backgroundTintList = ColorStateList.valueOf(
            if (mode3d) AppTheme.ACTIVE_BG else AppTheme.btnBg(night)
        )
        if (mode3d) {
            skyView.visibility = View.VISIBLE
            applyTiltParams()
            mapView.animate().rotationX(50f).setDuration(350).start()
        } else {
            mapView.animate().rotationX(0f).setDuration(300).withEndAction {
                if (!mode3d) skyView.visibility = View.GONE
            }.start()
            mapView.setMapOrientation(0f)
        }
    }

    private fun applyTiltParams() {
        val w = mapView.width
        val h = mapView.height
        if (w <= 0 || h <= 0) return
        mapView.pivotX = w / 2f
        mapView.pivotY = h * 0.82f
        mapView.cameraDistance = h * 3.4f
    }

    // ------------------------------------------------------------------ 导出视频

    private fun startExport() {
        if (exporting || isFinishing || isDestroyed) return
        if (track.points.size < 2) {
            toast("轨迹点太少，无法导出")
            return
        }
        exporting = true
        exportBtn.isEnabled = false
        exportBtn.alpha = 0.5f
        val dir = File(getExternalFilesDir(null) ?: filesDir, "videos").apply { mkdirs() }
        val outFile = File(dir, "track_${track.id}.mp4")

        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = false
        }
        val msg = TextView(this).apply {
            text = "正在渲染轨迹视频…"
            setTextColor(0xFF37474F.toInt())
            textSize = 14f
            setPadding(dp(24), dp(18), dp(24), dp(10))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        box.addView(msg)
        box.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)).apply {
            setMargins(dp(24), 0, dp(24), dp(8))
        })
        val dlg = AlertDialog.Builder(this)
            .setTitle("导出轨迹视频")
            .setView(box)
            .setCancelable(false)
            .create()
        dlg.show()

        Thread {
            var lastBucket = -1
            val ok = try {
                TrackVideoExporter.export(applicationContext, track, outFile) { p ->
                    val bucket = p / 5
                    if (bucket != lastBucket) {
                        lastBucket = bucket
                        handler.post {
                            bar.progress = p
                            msg.text = "正在渲染轨迹视频… $p%"
                        }
                    }
                }
            } catch (_: Exception) {
                false
            }
            handler.post {
                try {
                    dlg.dismiss()
                } catch (_: Exception) {
                }
                exporting = false
                exportBtn.isEnabled = true
                exportBtn.alpha = 1f
                if (isFinishing || isDestroyed) return@post
                if (ok && outFile.exists() && outFile.length() > 1024) {
                    val savedUri = saveToGallery(outFile)
                    showExportDoneDialog(outFile, savedUri)
                } else {
                    toast("视频导出失败（编码器不可用或轨迹无效）")
                }
            }
        }.start()
    }

    /** Android 10+ 把视频复制进系统相册（Movies/Yeluzi），无需存储权限。 */
    private fun saveToGallery(file: File): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        return try {
            val resolver = contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Yeluzi")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            } ?: return null
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (_: Exception) {
            null
        }
    }

    private fun showExportDoneDialog(file: File, galleryUri: Uri?) {
        val sb = StringBuilder()
        sb.append("文件：").append(file.absolutePath)
        sb.append("\n大小：").append(String.format(Locale.US, "%.1f MB", file.length() / 1048576.0))
        sb.append("\n封面图：").append(file.nameWithoutExtension + "_cover.jpg")
        if (galleryUri != null) sb.append("\n已同时保存到相册：Movies/Yeluzi")
        AlertDialog.Builder(this)
            .setTitle("视频已导出")
            .setMessage(sb.toString())
            .setPositiveButton("分享") { _, _ -> shareVideo(file) }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun shareVideo(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, "分享轨迹视频"))
        } catch (e: Exception) {
            toast("分享失败：${e.message}")
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        lastTickAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
        mapView.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }
}
