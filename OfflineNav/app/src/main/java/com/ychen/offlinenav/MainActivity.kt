package com.ychen.offlinenav

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration as ResConfiguration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.text.TextUtils
import android.util.Rational
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.modules.OfflineTileProvider
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.tileprovider.util.SimpleRegisterReceiver
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.FolderOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.gestures.RotationGestureOverlay
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var mapView: NavMapView
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var buttonRow: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var targetView: TextView
    private lateinit var guideView: TextView
    private lateinit var navButton: Button
    private lateinit var followButton: Button
    private lateinit var headingUpButton: Button
    private lateinit var compassBtn: CompassButton
    private lateinit var button3d: Button
    private lateinit var themeBtn: Button
    private val plainButtons = ArrayList<Button>()

    /** 当前是否夜间主题（默认夜间） */
    private val night: Boolean get() = AppTheme.isNight(this)
    private lateinit var skyView: View
    private lateinit var recPanel: LinearLayout
    private lateinit var recStatsView: TextView
    private lateinit var recStartBtn: Button
    private lateinit var recPauseBtn: Button
    private lateinit var recEndBtn: Button

    // 3D 透视视角 / 录制相关状态
    private var mode3d = false
    private var lastSavedTrack: Track? = null
    private var shownPts: List<GeoPoint> = emptyList()

    // 当前已加载的图层 / 地图包（用于 onResume 时感知「图层」「地图」页里的切换）
    private var loadedLayerId: String? = null
    private var appliedMapId: String? = null
    private var mapApplied = false

    private lateinit var featureLayer: FolderOverlay
    private lateinit var connectorLine: Polyline
    private lateinit var trackLine: Polyline
    private lateinit var connectorArrows: ArrowOverlay
    private lateinit var trackArrows: ArrowOverlay
    private lateinit var myMarker: Marker
    private val headingDot by lazy { HeadingDotDrawable(this) }

    private var features: List<GeoFeature> = emptyList()
    private var targets: List<GeoFeature> = emptyList()
    private var targetIndex = -1
    private var target: GeoFeature? = null

    private class PinEntry(
        val f: GeoFeature,
        val marker: Marker,
        val iconPath: String,
        val scale: Float
    )

    private val pinEntries = ArrayList<PinEntry>()
    private val iconBitmaps = HashMap<String, Bitmap?>()

    private var trackPoints = ArrayList<GeoPoint>()

    // 居中锁定：只有点【居中锁定】按钮才跟随；用户拖动地图会自动退出
    private var followMode = false
    // 向上锁定：我的位置居中 + 行进时地图跟随朝向旋转（航向朝上）；拖动/长按复位会退出
    private var headingUpMode = false
    // 侧边指南针开关：控制「我的位置」周围那圈东南西北是否显示
    private var compassOn = true
    private var pendingFocus = false
    private var lastFollowCenter: Pair<Double, Double>? = null

    private var lastHeading: Float? = null
    private var pipMode = false
    private var lastAutoEnter: Boolean? = null

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var lastSpoken = ""
    private var lastSpokenBucket = -1

    private var sensorManager: SensorManager? = null
    private var hasSensorHeading = false
    private var sensorHeading = 0f

    private val density: Float get() = resources.displayMetrics.density

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            updateUi()
            handler.postDelayed(this, 500L)
        }
    }

    private val pickKml = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importKml(uri)
    }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val fine = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        if (!fine) toast("未授予定位权限，无法导航")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val conf = Configuration.getInstance()
        conf.load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
        conf.userAgentValue = packageName
        val base = File(filesDir, "osmdroid").apply { mkdirs() }
        conf.osmdroidBasePath = base
        conf.osmdroidTileCache = File(base, "tiles").apply { mkdirs() }

        // 旧版单文件缓存（features.json / tiles/offline.mbtiles）迁移成图层与地图包
        MapStore.migrateLegacy(this)
        LayerStore.migrateLegacy(this)

        buildUi()
        initMap()
        initTts()
        initSensors()

        reloadActiveLayer(fit = true)

        requestPermissionsIfNeeded()
        handleIntent(intent)
    }

    // ------------------------------------------------------------------ UI

    private fun dp(v: Int): Int = (v * density).toInt()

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
            plainButtons.add(this)
        }

    private fun buildUi() {
        val root = FrameLayout(this)

        // 3D 模式时露出的「天空」背景，垫在地图下面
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
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        mapView = NavMapView(this)
        root.addView(
            mapView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // 顶栏两行：第一行导入/轨迹/清除，第二行定位/锁定/3D/小窗
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(AppTheme.barBg(night))
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(barButton("导入KML") { pickKml.launch(arrayOf("*/*")) })
        row1.addView(barButton("地图") { startActivity(Intent(this@MainActivity, MapsActivity::class.java)) })
        row1.addView(barButton("图层") { startActivity(Intent(this@MainActivity, LayersActivity::class.java)) })
        row1.addView(barButton("轨迹") { openTracks() })
        // 黑夜 / 白天切换（同时切换地图暗色/浅色与罗盘圈墨水颜色）
        themeBtn = barButton(if (night) "夜间" else "白天") { toggleTheme() }
        row1.addView(themeBtn)
        for (i in 0 until row1.childCount) (row1.getChildAt(i) as? Button)?.textSize = 11f

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        row2.addView(barButton("我的位置") { locateMe() })
        followButton = barButton("居中锁定") { toggleFollow() }
        row2.addView(followButton)
        headingUpButton = barButton("向上锁定") { toggleHeadingUp() }
        row2.addView(headingUpButton)
        button3d = barButton("3D") { toggle3d() }
        // 长按 3D：打开真正的 3D 地形（DEM 高程渲染）
        button3d.setOnLongClickListener {
            startActivity(Intent(this@MainActivity, Terrain3DActivity::class.java))
            true
        }
        row2.addView(button3d)
        row2.addView(barButton("小窗") { enterPip() })
        // 第二行有 5 个按钮，字号略小避免文字被截断
        for (i in 0 until row2.childCount) (row2.getChildAt(i) as? Button)?.textSize = 11f

        topBar.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        topBar.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP
            )
        )

        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(AppTheme.barBg(night))
            setPadding(dp(10), dp(6), dp(10), dp(8))
        }
        statusView = TextView(this).apply {
            setTextColor(AppTheme.subText(night))
            textSize = 11f
            text = "未定位"
        }
        targetView = TextView(this).apply {
            setTextColor(AppTheme.warm(night))
            textSize = 13f
            text = "目标：未选择"
        }
        guideView = TextView(this).apply {
            setTextColor(AppTheme.text(night))
            textSize = 21f
            text = "等待定位…"
        }

        // 轨迹录制面板：计时 / 速度 / 路程 / 高程 + 开始 / 暂停 / 长按结束
        recStatsView = TextView(this).apply {
            setTextColor(AppTheme.cyanText(night))
            textSize = 12f
            text = "轨迹录制：未开始（点【开始录制】）"
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        val recRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        recStartBtn = barButton("● 开始录制") { startRecording() }
        recPauseBtn = barButton("暂停") { togglePauseRecord() }
        recEndBtn = barButton("长按结束") { toast("长按【长按结束】按钮结束并保存轨迹") }
        recEndBtn.setOnLongClickListener {
            performEndRecording()
            true
        }
        recRow.addView(recStartBtn)
        recRow.addView(recPauseBtn)
        recRow.addView(recEndBtn)
        recPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        recPanel.addView(recStatsView)
        recPanel.addView(recRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        buttonRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttonRow.addView(barButton("◀ 上一个") { cycleTarget(-1) })
        navButton = barButton("开始导航") { toggleNav() }
        buttonRow.addView(navButton)
        buttonRow.addView(barButton("下一个 ▶") { cycleTarget(1) })

        bottomBar.addView(statusView)
        bottomBar.addView(targetView)
        bottomBar.addView(guideView)
        bottomBar.addView(recPanel)
        bottomBar.addView(buttonRow)

        root.addView(
            bottomBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM
            )
        )

        // 地图右侧的小型指南针按钮：点击开关「我的位置」周围的东南西北罗盘圈
        compassBtn = CompassButton(this).apply {
            active = compassOn
            contentDescription = "方位罗盘开关"
            setOnClickListener { toggleCompass() }
        }
        root.addView(
            compassBtn,
            FrameLayout.LayoutParams(dp(42), dp(42), Gravity.TOP or Gravity.END).apply {
                rightMargin = dp(6)
            }
        )
        // 按钮贴在顶栏下方，随顶栏实际高度（含状态栏/分辨率差异）自适应
        topBar.addOnLayoutChangeListener { _, _, _, _, b, _, _, _, ob ->
            if (b != ob) {
                val lp = compassBtn.layoutParams as FrameLayout.LayoutParams
                lp.topMargin = b + dp(8)
                compassBtn.layoutParams = lp
            }
        }

        setContentView(root)
        updateFollowButton()
        updateHeadingUpButton()
        updateRecUi()
        headingDot.showCompass = compassOn
    }

    private fun updateFollowButton() {
        followButton.text = if (followMode) "锁定中●" else "居中锁定"
        followButton.backgroundTintList = ColorStateList.valueOf(
            if (followMode) AppTheme.ACTIVE_BG else AppTheme.btnBg(night)
        )
    }

    private fun updateHeadingUpButton() {
        headingUpButton.text = if (headingUpMode) "向上●" else "向上锁定"
        headingUpButton.backgroundTintList = ColorStateList.valueOf(
            if (headingUpMode) AppTheme.ACTIVE_BG else AppTheme.btnBg(night)
        )
    }

    /** 当前最佳朝向：移动中用 GPS 航向，静止时有方向传感器用传感器，否则用最后已知朝向（与 updateUi 的优先级一致）。 */
    private fun currentHeading(): Float? = when {
        NavState.hasBearing && NavState.speed > 1.5f -> NavState.bearing
        hasSensorHeading -> sensorHeading
        NavState.hasBearing -> NavState.bearing
        else -> lastHeading
    }

    /**
     * 「向上锁定」：把「我的位置」居中并让地图随行进朝向旋转（航向始终朝上）。
     * 和「居中锁定」的区别：居中锁定只是平移跟随，地图保持当前朝向；
     * 向上锁定会额外在地图旋转（2D / 3D 都生效）。拖动地图或长按复位会退出。
     */
    private fun toggleHeadingUp() {
        if (headingUpMode) {
            headingUpMode = false
            updateHeadingUpButton()
            toast("已关闭向上锁定，地图不再随朝向旋转")
            return
        }
        if (!ensureGps()) return
        headingUpMode = true
        followMode = true
        lastFollowCenter = null
        updateFollowButton()
        updateHeadingUpButton()
        val lat = NavState.lat
        val lon = NavState.lon
        if (lat != null && lon != null) {
            val zoom = if (mapView.zoomLevelDouble < 15.0) 15.0 else mapView.zoomLevelDouble
            mapView.controller.animateTo(GeoPoint(lat, lon), zoom, 500L)
            lastFollowCenter = lat to lon
        } else {
            pendingFocus = true
        }
        // 立刻按当前已知朝向转过去（给出反馈）；之后行进中每次刷新继续跟随
        currentHeading()?.let { h -> mapView.setMapOrientation((360f - h + 360f) % 360f) }
        toast("已开启向上锁定：行走时地图随朝向旋转、我始终居中；拖动地图会退出")
    }

    /** 侧边指南针按钮：开关「我的位置」周围那圈会随地图旋转的东南西北罗盘。 */
    private fun toggleCompass() {
        compassOn = !compassOn
        headingDot.showCompass = compassOn
        compassBtn.active = compassOn
        mapView.invalidate()
        toast(if (compassOn) "已打开方位罗盘：我的位置外圈显示东/南/西/北，随地图旋转"
        else "已关闭方位罗盘")
    }

    // ------------------------------------------------------------------ 黑夜 / 白天主题

    /** 重新套用当前主题：界面配色 + 地图滤镜 + 罗盘圈 / 指南针墨水颜色（底图为卫星时白天也用亮色墨水） */
    private fun applyTheme() {
        val n = night
        topBar.setBackgroundColor(AppTheme.barBg(n))
        bottomBar.setBackgroundColor(AppTheme.barBg(n))
        for (b in plainButtons) {
            b.setTextColor(AppTheme.btnText(n))
            b.backgroundTintList = ColorStateList.valueOf(AppTheme.btnBg(n))
        }
        themeBtn.text = if (n) "夜间" else "白天"
        statusView.setTextColor(AppTheme.subText(n))
        targetView.setTextColor(AppTheme.warm(n))
        guideView.setTextColor(AppTheme.text(n))
        updateFollowButton()
        updateHeadingUpButton()
        update3dButton()
        updateRecUi()
        val lightInk = n || AppTheme.isDarkBase(this)
        headingDot.dark = lightInk
        compassBtn.dark = lightInk
        applyMapFilter()
    }

    private fun toggleTheme() {
        val n = AppTheme.toggle(this)
        applyTheme()
        toast(if (n) "已切换为夜间模式：地图变暗色" else "已切换为白天模式：地图恢复浅色")
    }

    /** 地图瓦片滤镜：夜间把浅色底图反相压暗、把卫星影像压暗降饱和；白天清除滤镜 */
    private fun applyMapFilter() {
        try {
            mapView.mapOverlay.setColorFilter(AppTheme.mapFilter(night, AppTheme.isDarkBase(this)))
            mapView.invalidate()
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------------ 3D 视角

    private fun update3dButton() {
        button3d.text = if (mode3d) "3D●" else "3D"
        button3d.backgroundTintList = ColorStateList.valueOf(
            if (mode3d) AppTheme.ACTIVE_BG else AppTheme.btnBg(night)
        )
    }

    /**
     * 伪 3D 视角：给 MapView 加绕 X 轴的透视倾斜（天空 + 近大远小），
     * 跟随开启时地图随行进方向旋转（航向朝上），我大致落在屏幕下三分之一。
     * 真正的三维地形需要 DEM + GL 渲染引擎，离线底图这套先做透视视角。
     */
    private fun toggle3d() {
        mode3d = !mode3d
        update3dButton()
        if (mode3d) {
            apply3d(true)
            if (!followMode) {
                val ok = ensureGps()
                followMode = true
                lastFollowCenter = null
                updateFollowButton()
                if (!ok) toast("3D 视角已开启；定位不可用，无法自动跟随")
            }
            if (mapView.zoomLevelDouble < 15.0) {
                val lat = NavState.lat
                val lon = NavState.lon
                if (lat != null && lon != null) {
                    mapView.controller.animateTo(GeoPoint(lat, lon), 15.5, 400L)
                } else {
                    mapView.controller.setZoom(15.0)
                }
            }
            toast("3D 视角：倾斜透视 + 航向朝上跟随；拖动地图会退出跟随，点【居中锁定】恢复")
        } else {
            apply3d(false)
            if (headingUpMode) {
                toast("已切回 2D 视角（向上锁定保持）")
            } else {
                mapView.setMapOrientation(0f)
                toast("已切回 2D 正北视角")
            }
        }
    }

    private fun apply3d(on: Boolean) {
        if (on) {
            skyView.visibility = View.VISIBLE
            updateTiltParameters()
            mapView.animate().rotationX(50f).setDuration(380).start()
        } else {
            mapView.animate().rotationX(0f).setDuration(320).withEndAction {
                if (!mode3d) skyView.visibility = View.GONE
            }.start()
        }
    }

    /** 倾斜的支点放在屏幕下方，让近处（我）留在画面里，远处压缩成地平线。 */
    private fun updateTiltParameters() {
        val w = mapView.width
        val h = mapView.height
        if (w <= 0 || h <= 0) return
        mapView.pivotX = w / 2f
        mapView.pivotY = h * 0.82f
        mapView.cameraDistance = h * 3.4f
    }

    /** 平滑把地图朝向转到 targetDeg（每次最多转 maxStep 度），避免航向变化时地图猛甩。 */
    private fun smoothOrientTo(targetDeg: Float, maxStep: Float) {
        val cur = mapView.mapOrientation
        val delta = ((targetDeg - cur + 540f) % 360f) - 180f
        if (abs(delta) < 0.5f) return
        val step = delta.coerceIn(-maxStep, maxStep)
        mapView.setMapOrientation((cur + step + 360f) % 360f)
    }

    // ------------------------------------------------------------------ 轨迹录制

    private fun openTracks() {
        startActivity(Intent(this, TracksActivity::class.java))
    }

    private fun startRecording() {
        if (TrackRecorder.isActive) return
        if (!ensureGps()) return
        TrackRecorder.start(this)
        trackPoints = ArrayList()
        lastSavedTrack = null
        updateRecUi()
        toast("开始录制轨迹；点【暂停】可暂停，长按【长按结束】保存")
    }

    private fun togglePauseRecord() {
        when (TrackRecorder.state) {
            TrackRecorder.State.RECORDING -> {
                TrackRecorder.pause()
                toast("已暂停录制，点【继续】恢复")
            }
            TrackRecorder.State.PAUSED -> {
                TrackRecorder.resume()
                toast("继续录制")
            }
            else -> return
        }
        updateRecUi()
    }

    private fun performEndRecording() {
        if (!TrackRecorder.isActive) return
        recEndBtn.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        TrackRecorder.stopAndSave(this) { track ->
            if (isFinishing || isDestroyed) return@stopAndSave
            if (track == null) {
                updateRecUi()
                toast("没有录到有效轨迹点，录制已结束")
                return@stopAndSave
            }
            lastSavedTrack = track
            trackPoints = ArrayList(TrackRecorder.pointsSnapshot())
            updateTrackOverlay(ArrayList(trackPoints))
            updateRecUi()
            showTrackSavedDialog(track)
        }
    }

    private fun showTrackSavedDialog(track: Track) {
        val msg = "用时 ${Fmt.duration(track.durationMs)}\n" +
            "路程 ${Fmt.distance(track.distanceM)}\n" +
            "均速 ${Fmt.speed(track.avgSpeedMps.toFloat())} · 最高 ${Fmt.speed(track.maxSpeedMps)}\n" +
            "累计爬升 ${String.format(Locale.US, "%.0f m", track.altGainM)}"
        AlertDialog.Builder(this)
            .setTitle("轨迹已保存：${track.name}")
            .setMessage(msg)
            .setPositiveButton("播放轨迹") { _, _ -> openPlayback(track.id, false) }
            .setNeutralButton("导出视频") { _, _ -> openPlayback(track.id, true) }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun openPlayback(id: String, autoExport: Boolean) {
        startActivity(
            Intent(this, PlaybackActivity::class.java)
                .putExtra(PlaybackActivity.EXTRA_TRACK_ID, id)
                .putExtra(PlaybackActivity.EXTRA_AUTO_EXPORT, autoExport)
        )
    }

    private fun updateRecUi() {
        val st = TrackRecorder.state
        when (st) {
            TrackRecorder.State.RECORDING, TrackRecorder.State.PAUSED -> {
                val head = if (st == TrackRecorder.State.PAUSED) "⏸ 已暂停" else "● 录制中"
                recStatsView.text = String.format(
                    Locale.US, "%s  %s   路程 %s\n速度 %s   高程 %s   爬升 %.0f m",
                    head, Fmt.duration(TrackRecorder.elapsedMs),
                    Fmt.distance(TrackRecorder.distance),
                    Fmt.speed(TrackRecorder.speedMps),
                    Fmt.altitude(TrackRecorder.altitude), TrackRecorder.altGain
                )
                recStatsView.setTextColor(if (st == TrackRecorder.State.PAUSED) AppTheme.warnText(night) else AppTheme.cyanText(night))
            }
            TrackRecorder.State.IDLE -> {
                val t = lastSavedTrack
                recStatsView.setTextColor(AppTheme.cyanText(night))
                recStatsView.text = if (t == null) {
                    "轨迹录制：未开始（点【开始录制】，历史轨迹在【轨迹】里）"
                } else {
                    "上次轨迹：用时 ${Fmt.duration(t.durationMs)} · ${Fmt.distance(t.distanceM)} · 爬升 ${String.format(Locale.US, "%.0f m", t.altGainM)}"
                }
            }
        }
        val idle = st == TrackRecorder.State.IDLE
        recStartBtn.isEnabled = idle
        recStartBtn.alpha = if (idle) 1f else 0.4f
        recPauseBtn.isEnabled = !idle
        recPauseBtn.alpha = if (!idle) 1f else 0.4f
        recPauseBtn.text = if (st == TrackRecorder.State.PAUSED) "继续" else "暂停"
        recEndBtn.isEnabled = !idle
        recEndBtn.alpha = if (!idle) 1f else 0.4f
    }

    /** 只在轨迹点真的变了时才重设折线，避免每 500ms 无谓地重建几千个点的 Polyline。 */
    private fun updateTrackOverlay(pts: List<GeoPoint>) {
        if (pts.size == shownPts.size && (pts.isEmpty() || pts.last() == shownPts.last())) return
        val copy = ArrayList(pts)
        shownPts = copy
        trackLine.setPoints(ArrayList(copy))
        trackArrows.lines = if (copy.size >= 2) listOf(ArrayList(copy)) else emptyList()
        mapView.invalidate()
    }

    // ------------------------------------------------------------------ 地图

    private fun initMap() {
        mapView.setMultiTouchControls(true)
        // 底图：优先当前选中的离线包，没有则用在线 OSM（tile.openstreetmap.de，WGS84 与 KML 无偏移）
        MapStore.apply(this, mapView)
        appliedMapId = MapStore.activeId(this)
        mapApplied = true
        mapView.controller.setZoom(10.0)
        mapView.controller.setCenter(GeoPoint(32.06, 118.79))

        // 用户单指拖地图 → 自动退出居中锁定/向上锁定，避免地图“吸”回原位
        mapView.onUserDrag = {
            if (followMode || headingUpMode) {
                val wasHeadingUp = headingUpMode
                followMode = false
                headingUpMode = false
                updateFollowButton()
                updateHeadingUpButton()
                toast(
                    if (wasHeadingUp) "已退出向上锁定，可自由拖动；要跟随再点【向上锁定】"
                    else "已退出居中锁定，可自由拖动；要跟随再点【居中锁定】"
                )
            }
        }
        // 长按地图 → 旋转复位为正北朝上（若开着向上锁定一并退出，否则会被立刻转回去）
        mapView.onLongPress = {
            val rotated = mapView.mapOrientation != 0f
            val hadHeadingUp = headingUpMode
            if (hadHeadingUp) {
                headingUpMode = false
                updateHeadingUpButton()
            }
            if (rotated) mapView.setMapOrientation(0f)
            when {
                hadHeadingUp -> toast("已退出向上锁定并恢复正北朝上")
                rotated -> toast("已恢复正北朝上")
            }
        }

        // 布局尺寸变化（首次测量 / 分屏）时同步 3D 倾斜的支点与透视距离
        mapView.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (mode3d && ((r - l) != (or - ol) || (b - t) != (ob - ot))) updateTiltParameters()
        }

        setupOverlays()
    }

    /** 读取当前激活图层并刷新地图上的要素。 */
    private fun reloadActiveLayer(fit: Boolean) {
        loadedLayerId = LayerStore.activeId(this)
        features = LayerStore.loadActive(this)
        refreshTargets()
        renderFeatures()
        updateTargetLabel()
        if (fit && features.isNotEmpty()) mapView.post { fitToFeatures() }
    }

    /** 从「地图」「图层」页返回时，检查当前选择是否变了 */
    private fun syncStores() {
        val mapId = MapStore.activeId(this)
        if (mapApplied && mapId != appliedMapId) {
            MapStore.apply(this, mapView)
            appliedMapId = mapId
            toast("已切换底图：${MapStore.nameOf(this)}")
        }
        val layerId = LayerStore.activeId(this)
        if (layerId != loadedLayerId) {
            reloadActiveLayer(fit = true)
            val name = if (layerId != null) LayerStore.load(this, layerId)?.name else null
            toast(if (name != null) "已切换图层：$name" else "当前没有激活的图层")
        }
    }

    private fun setupOverlays() {
        featureLayer = FolderOverlay()
        mapView.overlays.add(featureLayer)

        // 我 → 目标/最近台站 的虚线连接
        connectorLine = Polyline(mapView, true).apply {
            outlinePaint.color = 0xFF00E5FF.toInt()
            outlinePaint.strokeWidth = 4.5f * density
            outlinePaint.strokeCap = Paint.Cap.ROUND
            outlinePaint.pathEffect = DashPathEffect(floatArrayOf(15f * density, 12f * density), 0f)
        }
        mapView.overlays.add(connectorLine)

        trackLine = Polyline(mapView, true).apply {
            outlinePaint.color = 0xFFFF1744.toInt()
            outlinePaint.strokeWidth = 6.5f * density
            outlinePaint.strokeCap = Paint.Cap.ROUND
            outlinePaint.strokeJoin = Paint.Join.ROUND
        }
        mapView.overlays.add(trackLine)

        connectorArrows = ArrowOverlay(this).apply { color = 0xFF00E5FF.toInt() }
        mapView.overlays.add(connectorArrows)
        trackArrows = ArrowOverlay(this).apply { color = Color.WHITE }
        mapView.overlays.add(trackArrows)

        myMarker = Marker(mapView).apply {
            title = "我"
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            icon = headingDot
            setOnMarkerClickListener { _, _ -> false }
        }
        mapView.overlays.add(myMarker)

        // 双指旋转地图
        mapView.overlays.add(
            RotationGestureOverlay(mapView).apply {
                isEnabled = true
                setOptionsMenuEnabled(false)
            }
        )
    }

    private fun renderFeatures() {
        featureLayer.items.clear()
        pinEntries.clear()
        for (f in features) {
            when (f.type) {
                "POINT" -> {
                    val p = f.points.firstOrNull() ?: continue
                    val m = Marker(mapView)
                    m.position = GeoPoint(p[0], p[1])
                    m.title = f.name.ifBlank { "未命名" }
                    m.snippet = f.desc
                    m.setOnMarkerClickListener { _, _ ->
                        selectTarget(f)
                        true
                    }
                    val iconPath = if (f.icon.startsWith("http://", true) || f.icon.startsWith("https://", true)) "" else f.icon
                    pinEntries.add(PinEntry(f, m, iconPath, f.iconScale))
                    featureLayer.add(m)
                }
                "LINE" -> {
                    val pl = Polyline(mapView, true)
                    pl.setPoints(f.points.map { GeoPoint(it[0], it[1]) })
                    pl.outlinePaint.color = 0xFF00E5FF.toInt()
                    pl.outlinePaint.strokeWidth = 5f * density
                    pl.outlinePaint.strokeJoin = Paint.Join.ROUND
                    featureLayer.add(pl)
                }
                "POLYGON" -> {
                    val poly = Polygon(mapView)
                    poly.setPoints(f.points.map { GeoPoint(it[0], it[1]) })
                    poly.outlinePaint.color = 0xFFFFC400.toInt()
                    poly.outlinePaint.strokeWidth = 3f * density
                    poly.fillPaint.color = 0x44FFC400
                    featureLayer.add(poly)
                }
            }
        }
        updateTargetHighlight()
    }

    /** 按当前选中目标刷新台站标注：自定义图标按 KML 的图片显示，默认用图钉（选中橙色）。 */
    private fun updateTargetHighlight() {
        for (e in pinEntries) {
            val selected = e.f === target
            val custom = if (e.iconPath.isNotEmpty() && File(e.iconPath).exists()) {
                scaledIcon(e.iconPath, e.scale, if (selected) 1.2f else 1f)
            } else null
            if (custom != null) {
                e.marker.icon = custom
                e.marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            } else {
                e.marker.icon = PinDrawable(this, selected)
                e.marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            }
        }
        mapView.invalidate()
    }

    private fun bitmapFor(path: String): Bitmap? {
        if (iconBitmaps.containsKey(path)) return iconBitmaps[path]
        val bmp = try {
            BitmapFactory.decodeFile(path)
        } catch (_: Exception) {
            null
        }
        iconBitmaps[path] = bmp
        return bmp
    }

    /** 读本地图片并按 KML 的 scale 换算成 dp 尺寸（KML 图标像素近似当 dp 用，手机上才看得清）。 */
    private fun scaledIcon(path: String, scale: Float, extra: Float): Drawable? {
        val src = bitmapFor(path) ?: return null
        return try {
            val wDp = (src.width * scale.coerceIn(0.2f, 5f) * extra).coerceIn(18f, 120f)
            val w = (wDp * density).toInt().coerceAtLeast(1)
            val h = (w * src.height.toFloat() / src.width).toInt().coerceAtLeast(1)
            BitmapDrawable(resources, Bitmap.createScaledBitmap(src, w, h, true))
        } catch (_: Exception) {
            null
        }
    }

    private fun fitToFeatures() {
        if (mapView.width <= 0 || mapView.height <= 0) return
        val pts = features.flatMap { it.points }
        if (pts.isEmpty()) return
        val minLat = pts.minOf { it[0] }
        val maxLat = pts.maxOf { it[0] }
        val minLon = pts.minOf { it[1] }
        val maxLon = pts.maxOf { it[1] }
        val center = GeoPoint((minLat + maxLat) / 2, (minLon + maxLon) / 2)
        val spanLat = maxLat - minLat
        val spanLon = maxLon - minLon
        // 自己按经纬跨度估缩放级别；osmdroid 的 zoomToBoundingBox 在视图未测量/单点时会死循环
        val zLon = if (spanLon > 1e-9) Math.log(360.0 / spanLon) / Math.log(2.0) else 16.0
        val zLat = if (spanLat > 1e-9) Math.log(180.0 / spanLat) / Math.log(2.0) else 16.0
        val zoom = minOf(zLon, zLat, 16.0).coerceAtLeast(3.0) - 0.3
        mapView.controller.setZoom(zoom)
        mapView.controller.setCenter(center)
    }

    // ------------------------------------------------------------------ 导入

    private fun importKml(uri: Uri) {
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
            val layerName = displayNameOf(uri)
            val layer = LayerStore.add(this, layerName, list)
            loadedLayerId = layer.id
            features = list
            refreshTargets()
            renderFeatures()
            mapView.post { fitToFeatures() }
            updateTargetLabel()
            val withIcon = list.count { it.icon.isNotBlank() }
            var msg = "已导入到图层「${layer.name}」：${list.size} 个要素，台站点 ${targets.size} 个"
            if (withIcon > 0) msg += "，$withIcon 个带图片标注"
            if (remote.isNotEmpty()) msg += "（网络图标后台加载）"
            toast(msg)
            if (remote.isNotEmpty()) downloadRemoteIcons(remote)
        } catch (e: Exception) {
            toast("导入失败：${e.message}")
        }
    }

    /**
     * 处理 KML 里的图片引用：
     *  - KMZ 内嵌图片 → 存到 filesDir/icons，feature.icon 改成绝对路径
     *  - http(s) 地址 → 先记下，后台下载成功后再回填
     *  - 其它（找不到的相对路径）→ 清空，渲染时回退默认图钉
     */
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

    private fun downloadRemoteIcons(items: List<Pair<GeoFeature, String>>) {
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
                loadedLayerId?.let { LayerStore.update(this, it, features) }
                renderFeatures()
                toast("已加载 $ok 个网络图标")
            }
        }.start()
    }

    /** 取 SAF 选中的文件名（去掉扩展名），用作图层名 */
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

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            val uri = intent.data ?: return
            importKml(uri)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    // ------------------------------------------------------------------ 目标选择

    private fun refreshTargets() {
        targets = features.filter { it.type == "POINT" && it.points.isNotEmpty() }
        if (targets.isEmpty()) {
            targetIndex = -1
            target = null
        } else {
            if (targetIndex !in targets.indices) targetIndex = 0
            target = targets[targetIndex]
        }
    }

    private fun resetAnnounce() {
        lastSpoken = ""
        lastSpokenBucket = -1
    }

    private fun selectTarget(f: GeoFeature) {
        val i = targets.indexOf(f)
        if (i >= 0) {
            targetIndex = i
            target = f
        } else {
            target = f
        }
        resetAnnounce()
        updateTargetLabel()
        updateTargetHighlight()
    }

    private fun cycleTarget(delta: Int) {
        if (targets.isEmpty()) {
            toast("请先导入 KML")
            return
        }
        targetIndex = ((targetIndex + delta) % targets.size + targets.size) % targets.size
        target = targets[targetIndex]
        resetAnnounce()
        updateTargetLabel()
        updateTargetHighlight()
        target?.points?.firstOrNull()?.let { p ->
            mapView.controller.animateTo(GeoPoint(p[0], p[1]))
        }
    }

    private fun updateTargetLabel() {
        val t = target
        targetView.text = if (t == null) {
            "目标：未选择（点地图上的标记或【下一个】）"
        } else {
            "目标 [${targetIndex + 1}/${targets.size}]：${t.name.ifBlank { "未命名" }}"
        }
    }

    // ------------------------------------------------------------------ 定位 / 导航

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestPermissionsIfNeeded() {
        val need = ArrayList<String>()
        if (!hasLocationPermission()) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION)
            need.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.isNotEmpty()) permLauncher.launch(need.toTypedArray())
    }

    private fun gpsEnabled(): Boolean {
        val lm = getSystemService(LocationManager::class.java)
        return lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
    }

    private fun openLocationSettings() {
        try {
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        } catch (_: Exception) {
        }
    }

    /** 检查权限与 GPS 开关，必要时启动前台定位服务。 */
    private fun ensureGps(): Boolean {
        if (!hasLocationPermission()) {
            requestPermissionsIfNeeded()
            return false
        }
        if (!gpsEnabled()) {
            toast("请先打开系统的定位开关（GPS）")
            openLocationSettings()
            return false
        }
        if (!NavState.running) NavService.start(this)
        return true
    }

    /** 「我的位置」：只跳过去一次，不做持续跟随，之后可以随便拖地图。 */
    private fun locateMe() {
        if (!ensureGps()) return
        val lat = NavState.lat
        val lon = NavState.lon
        if (lat != null && lon != null) {
            val zoom = if (mapView.zoomLevelDouble < 15.0) 15.0 else mapView.zoomLevelDouble
            mapView.controller.animateTo(GeoPoint(lat, lon), zoom, 500L)
        } else {
            pendingFocus = true
            toast("正在搜星，定位成功后会自动跳到当前位置（仅跳一次）")
        }
    }

    /** 「居中锁定」：开关式跟随；拖动或双指旋转地图会自动退出。 */
    private fun toggleFollow() {
        if (followMode) {
            followMode = false
            if (headingUpMode) {
                headingUpMode = false
                updateHeadingUpButton()
            }
            updateFollowButton()
            toast("已取消居中锁定，可自由拖动地图")
            return
        }
        if (!ensureGps()) return
        followMode = true
        lastFollowCenter = null
        updateFollowButton()
        val lat = NavState.lat
        val lon = NavState.lon
        if (lat != null && lon != null) {
            val zoom = if (mapView.zoomLevelDouble < 15.0) 15.0 else mapView.zoomLevelDouble
            mapView.controller.animateTo(GeoPoint(lat, lon), zoom, 500L)
            lastFollowCenter = lat to lon
            toast("已开启居中锁定，地图跟随当前位置；拖动地图会解除")
        } else {
            pendingFocus = true
            toast("已开启居中锁定，定位成功后自动跟随")
        }
    }

    private fun toggleNav() {
        if (NavState.running) {
            NavService.stop(this)
            toast("已停止导航")
            return
        }
        if (!hasLocationPermission()) {
            requestPermissionsIfNeeded()
            return
        }
        if (!gpsEnabled()) {
            toast("请先打开系统的定位开关（GPS）")
            openLocationSettings()
            return
        }
        if (target == null) toast("提示：尚未选择目标，可点地图标记或【下一个】")
        if (!TrackRecorder.isActive) {
            trackPoints = ArrayList()
            shownPts = emptyList()
            trackLine.setPoints(ArrayList())
            trackArrows.lines = emptyList()
            lastSavedTrack = null
        }
        resetAnnounce()
        NavService.start(this)
    }

    // ------------------------------------------------------------------ 小窗（画中画）

    private fun enterPip() {
        if (pipMode) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            toast("本系统不支持画中画小窗，可用系统的小窗手势（需允许后台运行）")
            return
        }
        try {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            val ok = enterPictureInPictureMode(params)
            if (!ok) toast("系统未允许画中画，请在系统设置里为本应用开启「画中画」权限")
        } catch (e: Exception) {
            toast("进入小窗失败：${e.message}")
        }
    }

    private fun updatePipAutoEnter(running: Boolean) {
        if (Build.VERSION.SDK_INT < 31) return
        val want = running && !pipMode
        if (lastAutoEnter == want) return
        lastAutoEnter = want
        try {
            setPictureInPictureParams(
                PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .setAutoEnterEnabled(want)
                    .build()
            )
        } catch (_: Exception) {
        }
    }

    /** 小窗里只保留地图 + 一行引导文字，按钮全部隐藏。 */
    private fun applyPipUi(inPip: Boolean) {
        topBar.visibility = if (inPip) View.GONE else View.VISIBLE
        compassBtn.visibility = if (inPip) View.GONE else View.VISIBLE
        statusView.visibility = if (inPip) View.GONE else View.VISIBLE
        targetView.visibility = if (inPip) View.GONE else View.VISIBLE
        buttonRow.visibility = if (inPip) View.GONE else View.VISIBLE
        recPanel.visibility = if (inPip) View.GONE else View.VISIBLE
        guideView.textSize = if (inPip) 15f else 21f
        guideView.maxLines = if (inPip) 1 else 3
        guideView.ellipsize = if (inPip) TextUtils.TruncateAt.END else null
        bottomBar.setPadding(
            dp(if (inPip) 8 else 10), dp(if (inPip) 4 else 6),
            dp(if (inPip) 8 else 10), dp(if (inPip) 4 else 8)
        )
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: ResConfiguration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pipMode = isInPictureInPictureMode
        applyPipUi(pipMode)
        // 画中画里 Activity 处于 paused 但依然可见：手动保持地图刷新和引导更新
        mapView.onResume()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    // ------------------------------------------------------------------ 主循环

    private fun updateUi() {
        // 罗盘圈与侧边指南针指针都跟着地图朝向转
        val orient = mapView.mapOrientation
        headingDot.compassAngle = orient
        compassBtn.angle = orient

        val lat = NavState.lat
        val lon = NavState.lon
        val running = NavState.running

        navButton.text = if (running) "停止导航" else "开始导航"
        updatePipAutoEnter(running)
        // 录制面板的计时/状态和有没有定位无关，先刷新
        updateRecUi()

        if (lat == null || lon == null) {
            // 搜星中：能拿到系统的搜星状态就显示可见卫星数（含北斗），否则只提示等待
            val satFresh = NavState.satTotal > 0 && NavState.satStatusElapsed > 0L &&
                SystemClock.elapsedRealtime() - NavState.satStatusElapsed < 5000L
            val satTxt = if (satFresh) {
                val bd = if (NavState.satBeidouTotal > 0) "（北斗 ${NavState.satBeidouTotal} 颗）" else ""
                " · 可见 ${NavState.satTotal} 颗$bd"
            } else ""
            statusView.text = if (running) "北斗/GPS 搜星中$satTxt · 户外空旷处 10~60 秒"
            else "未定位 · 点【开始导航】或【我的位置】启动定位"
            guideView.text = if (running) "正在搜星…" else "等待定位…"
            clearConnector()
            mapView.invalidate()
            return
        }

        // 卫星定位成功后，状态栏附上参与定位的卫星构成（北斗 / GPS / 其他），
        // 方便直接看出「是不是北斗在定」；粗定位阶段（网络/WiFi）单独提示
        val satParts = ArrayList<String>(3)
        if (NavState.satBeidouUsed > 0) satParts.add("北斗${NavState.satBeidouUsed}")
        if (NavState.satGpsUsed > 0) satParts.add("GPS${NavState.satGpsUsed}")
        if (NavState.satOtherUsed > 0) satParts.add("其他${NavState.satOtherUsed}")
        val satTxt = if (satParts.isNotEmpty()) " · 星${NavState.satUsed}（${satParts.joinToString(" ")}）" else ""
        statusView.text = if (NavState.coarse) {
            String.format(Locale.US, "网络粗略定位 ±%.0fm · 继续搜星…", NavState.accuracy) + satTxt
        } else {
            String.format(Locale.US, "已定位 ±%.0fm · 速度 %.1fkm/h", NavState.accuracy, NavState.speed * 3.6f) + satTxt
        }

        val cur = GeoPoint(lat, lon)

        // 朝向：移动时用 GPS 航向，静止时用指南针（有的话）
        val hdg: Float? = when {
            NavState.hasBearing && NavState.speed > 1.5f -> NavState.bearing
            hasSensorHeading -> sensorHeading
            NavState.hasBearing -> NavState.bearing
            else -> lastHeading
        }

        // 向上锁定（或 3D 跟随）时：行进中地图跟随朝向旋转（航向朝上），静止时保持当前朝向不抖
        if (followMode && (headingUpMode || mode3d)) {
            val moving = maxOf(NavState.speed, TrackRecorder.speedMps) >= 0.8f
            if (hdg != null && moving) smoothOrientTo((360f - hdg) % 360f, 28f)
        }

        if (hdg != null) {
            lastHeading = hdg
            // 地图本身旋转后，朝向箭头要按屏幕角度画：bearing + mapOrientation
            headingDot.heading = ((hdg + mapView.mapOrientation) % 360f + 360f) % 360f
        }
        myMarker.position = cur

        // 轨迹显示优先级：正在录制 > 导航中的临时轨迹/已保存的最后一条轨迹
        if (TrackRecorder.isActive) {
            updateTrackOverlay(TrackRecorder.pointsSnapshot())
        } else if (running) {
            val last = trackPoints.lastOrNull()
            if (last == null || Geo.distance(last.latitude, last.longitude, lat, lon) > 5.0) {
                trackPoints.add(cur)
            }
            updateTrackOverlay(trackPoints)
        } else {
            updateTrackOverlay(trackPoints)
        }

        // 虚线连接到当前目标（未选目标时连最近的台站点），沿途画方向箭头
        val dest = connectorDestination()
        if (dest != null) {
            val dpt = GeoPoint(dest[0], dest[1])
            val pts = listOf(cur, dpt)
            connectorLine.setPoints(pts)
            connectorArrows.lines = listOf(pts)
        } else {
            clearConnector()
        }

        // 居中：只有 pendingFocus（一次跳转）或 followMode（居中锁定）才动地图
        if (pendingFocus) {
            pendingFocus = false
            val zoom = if (mapView.zoomLevelDouble < 15.0) 15.0 else mapView.zoomLevelDouble
            mapView.controller.animateTo(cur, zoom, 500L)
            lastFollowCenter = lat to lon
        } else if (followMode) {
            val last = lastFollowCenter
            if (last == null || Geo.distance(last.first, last.second, lat, lon) > 0.5) {
                mapView.controller.animateTo(cur, mapView.zoomLevelDouble, 350L)
                lastFollowCenter = lat to lon
            }
        }

        val t = target
        if (t == null || t.points.isEmpty()) {
            guideView.text = if (pipMode) "未选择目标" else "未选择目标\n导入 KML 后点标记选点"
            mapView.invalidate()
            return
        }

        val p = t.points.first()
        val d = Geo.distance(lat, lon, p[0], p[1])
        val brg = Geo.bearing(lat, lon, p[0], p[1])
        val distText = if (d >= 1000) String.format(Locale.US, "%.1f 公里", d / 1000)
        else "${d.roundToInt()} 米"
        val name = t.name.ifBlank { "目标" }

        if (d < 25.0) {
            guideView.text = "已到达 $name"
            if (running) speak("已到达$name")
        } else if (hdg == null) {
            guideView.text = if (pipMode) "$name  $distText"
            else "$name  $distText\n方位 ${brg.toInt()}°"
            if (running) announceByDistance(name, d, hdg, brg)
        } else {
            val (arrow, word) = dirOf(Geo.normalize(brg - hdg))
            guideView.text = if (pipMode) "$arrow $word $distText"
            else "$arrow $name  $distText\n$word"
            if (running) announceByDistance(name, d, hdg, brg)
        }
        mapView.invalidate()
    }

    private fun clearConnector() {
        connectorLine.setPoints(ArrayList())
        connectorArrows.lines = emptyList()
    }

    /** 虚线的终点：已选目标优先；没选目标就取离我最近的台站点。返回 [lat, lon]。 */
    private fun connectorDestination(): DoubleArray? {
        target?.points?.firstOrNull()?.let { return it }
        if (targets.isEmpty()) return null
        val lat = NavState.lat
        val lon = NavState.lon
        var best: DoubleArray? = null
        var bestD = Double.MAX_VALUE
        for (f in targets) {
            val p = f.points.firstOrNull() ?: continue
            val d = if (lat != null && lon != null) Geo.distance(lat, lon, p[0], p[1]) else 0.0
            if (d < bestD) {
                bestD = d
                best = p
            }
        }
        return best
    }

    private fun dirOf(rel: Double): Pair<String, String> = when {
        rel >= -25 && rel < 25 -> "↑" to "直行"
        rel >= 25 && rel < 75 -> "↗" to "右前方"
        rel >= 75 && rel < 125 -> "→" to "向右"
        rel >= 125 -> "↘" to "右后方"
        rel >= -125 && rel < -75 -> "←" to "向左"
        rel >= -75 && rel < -25 -> "↖" to "左前方"
        else -> "↙" to "左后方"
    }

    private fun announceByDistance(name: String, d: Double, hdg: Float?, brg: Double) {
        if (!ttsReady) return
        val bucket = (d / 50).toInt()
        if (bucket == lastSpokenBucket) return
        lastSpokenBucket = bucket
        val text = if (d < 50) {
            "即将到达$name"
        } else {
            val word = if (hdg == null) "方位${brg.toInt()}度" else dirOf(Geo.normalize(brg - hdg)).second
            "$word，${(d / 10).roundToInt() * 10}米"
        }
        speak(text)
    }

    private fun speak(text: String) {
        if (!ttsReady) return
        if (text == lastSpoken) return
        lastSpoken = text
        try {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "nav")
        } catch (_: Exception) {
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ 系统事件

    private fun initTts() {
        try {
            tts = TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val r = tts?.setLanguage(Locale.SIMPLIFIED_CHINESE)
                    ttsReady = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                }
            }
        } catch (_: Exception) {
            ttsReady = false
        }
    }

    private fun initSensors() {
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let { s ->
            sensorManager?.registerListener(this, s, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val rot = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(rot, event.values)
        val ori = FloatArray(3)
        SensorManager.getOrientation(rot, ori)
        sensorHeading = ((Math.toDegrees(ori[0].toDouble()) + 360.0) % 360.0).toFloat()
        hasSensorHeading = true
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onResume() {
        super.onResume()
        mapView.onResume()
        handler.removeCallbacks(tick)
        handler.post(tick)
        syncStores()
        // 从地图页/设置回来时，主题或底图可能变了：重新套用配色、滤镜与罗盘墨水
        applyTheme()
    }

    override fun onPause() {
        super.onPause()
        // 画中画里仍然是可见的，不能停刷新
        if (pipMode || isInPictureInPictureMode) return
        handler.removeCallbacks(tick)
        mapView.onPause()
    }

    override fun onDestroy() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}
