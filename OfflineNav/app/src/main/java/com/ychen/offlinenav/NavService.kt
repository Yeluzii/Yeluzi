package com.ychen.offlinenav

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/** 进程内的定位状态，Activity 与 Service 同进程，直接静态读写即可。 */
object NavState {
    @Volatile var lat: Double? = null
    @Volatile var lon: Double? = null
    @Volatile var accuracy: Float = 0f
    @Volatile var speed: Float = 0f
    @Volatile var bearing: Float = 0f
    @Volatile var hasBearing: Boolean = false
    @Volatile var altitude: Double = 0.0
    @Volatile var hasAltitude: Boolean = false
    @Volatile var running: Boolean = false
    @Volatile var lastFixElapsed: Long = 0L

    /** 当前坐标只是网络/WiFi 粗定位（几十~几百米），卫星定位还没到或已失联，界面据此提示 */
    @Volatile var coarse: Boolean = false

    /** 本次启动是否已拿到过卫星（GNSS，含北斗/GPS）定位；firstFixMs 为首次定上花的毫秒数 */
    @Volatile var satFixed: Boolean = false
    @Volatile var firstFixMs: Long = 0L
    @Volatile var serviceStartElapsed: Long = 0L

    // ---- 搜星状态（来自 GnssStatus；部分机型/模拟器可能不上报，保持 0 即可）----
    /** 可见卫星总数（所有星座） */
    @Volatile var satTotal: Int = 0
    /** 参与定位（用于解算）的卫星数 */
    @Volatile var satUsed: Int = 0
    @Volatile var satBeidouTotal: Int = 0
    @Volatile var satBeidouUsed: Int = 0
    @Volatile var satGpsTotal: Int = 0
    @Volatile var satGpsUsed: Int = 0
    /** GLONASS / Galileo / QZSS 等其他星座里参与定位的颗数 */
    @Volatile var satOtherUsed: Int = 0
    @Volatile var satStatusElapsed: Long = 0L

    fun reset() {
        lat = null
        lon = null
        accuracy = 0f
        speed = 0f
        bearing = 0f
        hasBearing = false
        altitude = 0.0
        hasAltitude = false
        running = false
        coarse = false
        satFixed = false
        firstFixMs = 0L
        satTotal = 0
        satUsed = 0
        satBeidouTotal = 0
        satBeidouUsed = 0
        satGpsTotal = 0
        satGpsUsed = 0
        satOtherUsed = 0
        satStatusElapsed = 0L
    }
}

/**
 * 前台定位服务：系统 LocationManager，不依赖 GMS，离线可用。
 *
 * 国内手机（vivo 等）的 GNSS 芯片是「北斗 + GPS + GLONASS + Galileo」多系统联合定位，
 * 系统 GPS provider 输出的就是联合解算结果（App 拿不到「哪颗星定的位」，但可以用
 * GnssStatus 看到各星座的可见/参与颗数，界面会显示北斗、GPS 各几颗）。
 *
 * 加速首定位：
 *  1) 同时订阅 GPS（卫星）与 NETWORK（WiFi/基站）两个 provider：网络粗定位通常 1~3 秒就有，
 *     先给个大概位置，卫星定位一到（`satFixed`）立即接管；
 *  2) 收到卫星定位后，12 秒内的网络粗定位不会再覆盖它（避免好位置被差位置顶掉）。
 */
class NavService : Service() {

    private var locationManager: LocationManager? = null
    // 上一次「卫星」定位（用于在系统/定位源没有给出速度、航向时，用位移和时间差补算）
    private var prevLat = Double.NaN
    private var prevLon = Double.NaN
    private var prevElapsed = 0L
    private var lastGpsElapsed = 0L
    private var gnssCallback: GnssStatus.Callback? = null

    // 显式实现全部回调，避免老系统上 SAM 默认方法缺失
    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) = onGpsLocation(loc)

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}

        override fun onProviderEnabled(provider: String) {}

        override fun onProviderDisabled(provider: String) {}
    }

    private val netListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) = onNetworkLocation(loc)

        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}

        override fun onProviderEnabled(provider: String) {}

        override fun onProviderDisabled(provider: String) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "导航定位", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("Yeluzi 运行中")
            .setContentText("正在使用北斗/GPS 卫星定位（无需网络）")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()

        try {
            ServiceCompat.startForeground(
                this, NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }

        NavState.running = true
        NavState.coarse = false
        NavState.satFixed = false
        NavState.firstFixMs = 0L
        NavState.satTotal = 0
        NavState.satUsed = 0
        NavState.satBeidouTotal = 0
        NavState.satBeidouUsed = 0
        NavState.satGpsTotal = 0
        NavState.satGpsUsed = 0
        NavState.satOtherUsed = 0
        NavState.satStatusElapsed = 0L
        NavState.serviceStartElapsed = SystemClock.elapsedRealtime()
        prevLat = Double.NaN
        prevLon = Double.NaN
        lastGpsElapsed = 0L

        val lm = getSystemService(LocationManager::class.java)
        locationManager = lm
        try {
            // 卫星定位：Android 的 GPS_PROVIDER 实际是 GNSS 融合（北斗/GPS/GLONASS/Galileo），
            // 国内机型在中国区域以北斗为主；最小距离设 0，静止时也能连续收到 1Hz 更新（速度/航向更稳）
            lm.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, 1000L, 0f, gpsListener, Looper.getMainLooper()
            )
        } catch (e: SecurityException) {
            // 没有定位权限
            stopSelf()
            return START_NOT_STICKY
        } catch (_: Exception) {
        }

        // 网络（WiFi/基站）粗定位：先给个大概位置，卫星定位到了立即接管；不支持或没开就跳过
        try {
            if (lm.allProviders.contains(LocationManager.NETWORK_PROVIDER) &&
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            ) {
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER, 2000L, 0f, netListener, Looper.getMainLooper()
                )
            }
        } catch (_: Exception) {
        }

        registerGnss(lm)
        return START_STICKY
    }

    /** 听系统搜星状态：可见/参与定位的卫星数，以及北斗、GPS 各多少颗 */
    private fun registerGnss(lm: LocationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        try {
            val cb = object : GnssStatus.Callback() {
                override fun onSatelliteStatusChanged(status: GnssStatus) = onGnssStatus(status)
            }
            gnssCallback = cb
            lm.registerGnssStatusCallback(cb, Handler(Looper.getMainLooper()))
        } catch (_: Exception) {
            gnssCallback = null
        }
    }

    private fun onGnssStatus(s: GnssStatus) {
        var total = 0
        var used = 0
        var bdT = 0
        var bdU = 0
        var gT = 0
        var gU = 0
        var otherU = 0
        val n = s.satelliteCount
        for (i in 0 until n) {
            val type = s.getConstellationType(i)
            val u = s.usedInFix(i)
            total++
            if (u) used++
            when (type) {
                GnssStatus.CONSTELLATION_BEIDOU -> {
                    bdT++
                    if (u) bdU++
                }
                GnssStatus.CONSTELLATION_GPS -> {
                    gT++
                    if (u) gU++
                }
                else -> if (u) otherU++
            }
        }
        NavState.satTotal = total
        NavState.satUsed = used
        NavState.satBeidouTotal = bdT
        NavState.satBeidouUsed = bdU
        NavState.satGpsTotal = gT
        NavState.satGpsUsed = gU
        NavState.satOtherUsed = otherU
        NavState.satStatusElapsed = SystemClock.elapsedRealtime()
    }

    private fun onGpsLocation(loc: Location) {
        val lat = loc.latitude
        val lon = loc.longitude
        if (lat.isNaN() || lon.isNaN()) return
        val nowElapsed = SystemClock.elapsedRealtime()
        lastGpsElapsed = nowElapsed
        if (!NavState.satFixed) {
            NavState.satFixed = true
            val start = NavState.serviceStartElapsed
            NavState.firstFixMs = if (start > 0L) nowElapsed - start else 0L
        }
        NavState.coarse = false
        onLocation(loc, true)
    }

    /** 网络/WiFi 粗定位：只在还没拿到卫星定位、或卫星定位已 12 秒没更新时才采用 */
    private fun onNetworkLocation(loc: Location) {
        val lat = loc.latitude
        val lon = loc.longitude
        if (lat.isNaN() || lon.isNaN()) return
        val nowElapsed = SystemClock.elapsedRealtime()
        if (lastGpsElapsed > 0L && nowElapsed - lastGpsElapsed < 12_000L) return
        NavState.coarse = true
        onLocation(loc, false)
    }

    private fun onLocation(loc: Location, fromGps: Boolean) {
        val lat = loc.latitude
        val lon = loc.longitude
        val nowElapsed = SystemClock.elapsedRealtime()

        var speed = 0f
        var hasBearing = false
        var bearing = 0f

        if (fromGps) {
            speed = if (loc.hasSpeed()) loc.speed else 0f
            hasBearing = loc.hasBearing()
            bearing = if (hasBearing) loc.bearing else 0f

            // 有些定位源（或模拟定位）不给速度/航向：用两次卫星定位的位移差补算
            if (!prevLat.isNaN()) {
                val dt = (nowElapsed - prevElapsed) / 1000.0
                if (dt in 0.25..10.0) {
                    val d = Geo.distance(prevLat, prevLon, lat, lon)
                    if (!loc.hasSpeed()) {
                        val v = d / dt
                        // 小于 0.5 m/s 当作静止，避免定位漂移被当成在走路
                        speed = if (v >= 0.5) v.toFloat() else 0f
                    }
                    if (!hasBearing && d >= 0.8) {
                        bearing = Geo.bearing(prevLat, prevLon, lat, lon).toFloat()
                        hasBearing = true
                    }
                }
            }
            prevLat = lat
            prevLon = lon
            prevElapsed = nowElapsed
        }

        NavState.lat = lat
        NavState.lon = lon
        NavState.accuracy = loc.accuracy
        NavState.speed = speed
        NavState.hasBearing = hasBearing
        if (hasBearing) NavState.bearing = bearing
        if (fromGps) {
            NavState.hasAltitude = loc.hasAltitude()
            if (loc.hasAltitude()) NavState.altitude = loc.altitude
        }
        NavState.lastFixElapsed = nowElapsed
        if (fromGps) {
            try {
                TrackRecorder.onLocation(loc)
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        NavState.running = false
        try {
            locationManager?.removeUpdates(gpsListener)
            locationManager?.removeUpdates(netListener)
        } catch (_: Exception) {
        }
        try {
            gnssCallback?.let { locationManager?.unregisterGnssStatusCallback(it) }
        } catch (_: Exception) {
        }
        gnssCallback = null
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "nav"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.ychen.offlinenav.STOP"

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, NavService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, NavService::class.java).setAction(ACTION_STOP))
        }
    }
}
