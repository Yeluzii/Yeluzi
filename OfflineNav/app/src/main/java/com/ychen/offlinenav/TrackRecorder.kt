package com.ychen.offlinenav

import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.osmdroid.util.GeoPoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * 轨迹录制器（进程内单例）。定位回调由 NavService 在主线程转发过来，所以状态访问基本都在主线程。
 *
 * 时间轴口径：只统计「录制中」的时间，暂停期间不计入 elapsedMs，也不产生采样点。
 */
object TrackRecorder {
    enum class State { IDLE, RECORDING, PAUSED }

    @Volatile
    var state: State = State.IDLE
        private set

    private val points = ArrayList<TrackPoint>()
    private val main = Handler(Looper.getMainLooper())

    private var startedAtWall = 0L
    private var lastResumeElapsed = 0L
    private var accumulatedMs = 0L
    private var distanceM = 0.0
    private var altGainM = 0.0
    private var altRef = Double.NaN

    /** 当前速度（m/s）、当前高程（m，未知为 NaN）、本次最高速度 */
    @Volatile var speedMps: Float = 0f
        private set
    @Volatile var altitude: Double = Double.NaN
        private set
    @Volatile var maxSpeedMps: Float = 0f
        private set

    val isActive: Boolean get() = state != State.IDLE

    /** 有效录制时长（毫秒，不含暂停） */
    val elapsedMs: Long
        get() = when (state) {
            State.RECORDING -> accumulatedMs + (SystemClock.elapsedRealtime() - lastResumeElapsed)
            State.PAUSED -> accumulatedMs
            State.IDLE -> 0L
        }

    val distance: Double get() = distanceM
    val altGain: Double get() = altGainM
    val startedAt: Long get() = startedAtWall

    fun pointsSnapshot(): List<GeoPoint> {
        val out = ArrayList<GeoPoint>(points.size)
        for (p in points) out.add(GeoPoint(p.lat, p.lon))
        return out
    }

    fun pointCount(): Int = points.size

    fun lastPoint(): TrackPoint? = points.lastOrNull()

    fun start(ctx: Context) {
        points.clear()
        accumulatedMs = 0L
        distanceM = 0.0
        altGainM = 0.0
        altRef = Double.NaN
        speedMps = 0f
        maxSpeedMps = 0f
        altitude = Double.NaN
        startedAtWall = System.currentTimeMillis()
        lastResumeElapsed = SystemClock.elapsedRealtime()
        state = State.RECORDING
        seedFromNavState()
    }

    fun pause() {
        if (state != State.RECORDING) return
        accumulatedMs += SystemClock.elapsedRealtime() - lastResumeElapsed
        state = State.PAUSED
    }

    fun resume() {
        if (state != State.PAUSED) return
        lastResumeElapsed = SystemClock.elapsedRealtime()
        state = State.RECORDING
    }

    /**
     * 结束录制并保存为 Track 文件。回调在主线程；没有任何采样点时回调 null。
     * 保存后 points 仍保留（供界面继续显示最后一条轨迹），直到下次 start() 清空。
     */
    fun stopAndSave(ctx: Context, onDone: (Track?) -> Unit) {
        if (state == State.IDLE) {
            main.post { onDone(null) }
            return
        }
        if (state == State.RECORDING) {
            accumulatedMs += SystemClock.elapsedRealtime() - lastResumeElapsed
        }
        state = State.IDLE
        val pts = ArrayList(points)
        if (pts.isEmpty()) {
            main.post { onDone(null) }
            return
        }
        val duration = max(accumulatedMs, pts.last().t)
        val id = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(startedAtWall))
        val name = "轨迹 " + SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(startedAtWall))
        val track = Track(
            id = id,
            name = name,
            startedAt = startedAtWall,
            durationMs = duration,
            distanceM = distanceM,
            altGainM = altGainM,
            points = pts
        )
        val appCtx = ctx.applicationContext
        Thread {
            val saved = TrackStore.save(appCtx, track)
            main.post { onDone(if (saved) track else null) }
        }.start()
    }

    /** 服务定位回调（主线程）。 */
    fun onLocation(loc: Location) {
        val alt = if (loc.hasAltitude()) loc.altitude else altitude
        if (!alt.isNaN()) altitude = alt

        if (state != State.RECORDING) {
            // 暂停时也刷新一下当前速度/高程显示，但不再新增采样点
            if (loc.hasSpeed() && loc.speed >= 0f) speedMps = loc.speed
            return
        }

        val lat = loc.latitude
        val lon = loc.longitude
        val t = elapsedMs
        val last = points.lastOrNull()

        // 精度太差（> 80m）的点直接丢弃，避免轨迹乱飞
        val acc = if (loc.hasAccuracy()) loc.accuracy else 0f
        if (acc > 80f && last != null) return

        val d = if (last != null) Geo.distance(last.lat, last.lon, lat, lon) else 0.0

        // 原地不动：不新增点，只把速度更新为 0 / GPS 速度，防止静止时刷一堆重复点
        if (last != null && d < 0.8 && t - last.t < 4000) {
            speedMps = if (loc.hasSpeed() && loc.speed >= 0f) loc.speed else 0f
            return
        }

        val dt = if (last != null) max(0.001, (t - last.t) / 1000.0) else 0.0
        val sp = when {
            loc.hasSpeed() && loc.speed >= 0f -> loc.speed
            dt > 0 -> (d / dt).toFloat()
            else -> 0f
        }
        speedMps = sp
        if (sp > maxSpeedMps) maxSpeedMps = sp

        val brg = when {
            loc.hasBearing() -> loc.bearing
            last != null && d > 0.5 -> Geo.bearing(last.lat, last.lon, lat, lon).toFloat()
            last != null -> last.bearing
            else -> 0f
        }

        if (last != null) {
            distanceM += d
            // 累计爬升：只统计超过 1m 的有效上升，过滤高程抖动
            if (!alt.isNaN()) {
                if (altRef.isNaN()) altRef = alt
                if (alt > altRef + 1.0) {
                    altGainM += alt - altRef
                    altRef = alt
                } else if (alt < altRef - 1.0) {
                    altRef = alt
                }
            }
        } else if (!alt.isNaN()) {
            altRef = alt
        }

        points.add(TrackPoint(t, lat, lon, alt, sp, brg))
    }

    /** 开始录制时立刻把当前定位作为第 0 个点，避免开头缺一段。 */
    private fun seedFromNavState() {
        val lat = NavState.lat
        val lon = NavState.lon
        if (lat == null || lon == null) return
        // 只用 10 秒内的定位当起点，太旧的坐标会和之后的新定位连出一条几十公里的假轨迹
        if (SystemClock.elapsedRealtime() - NavState.lastFixElapsed > 10_000L) return
        altitude = if (NavState.hasAltitude) NavState.altitude else Double.NaN
        speedMps = NavState.speed
        val brg = if (NavState.hasBearing) NavState.bearing else 0f
        points.add(TrackPoint(0L, lat, lon, altitude, speedMps, brg))
        if (!altitude.isNaN()) altRef = altitude
    }
}
