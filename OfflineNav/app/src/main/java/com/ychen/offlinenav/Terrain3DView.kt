package com.ychen.offlinenav

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 3D 地形视图：用下载好的 DEM 高程包（Terrarium）做软件渲染的高度场网格，
 * 支持单指拖动旋转/改俯仰、双指捏合缩放、双击复位。纯 Canvas 绘制，不依赖 OpenGL / 网络。
 */
class Terrain3DView @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null
) : View(ctx, attrs) {

    var onInfo: ((String) -> Unit)? = null

    private var pack: TerrainPkg? = null
    private var sampler: DemSampler? = null
    private var bounds: DoubleArray? = null

    private val gridN = 64
    private var elevs: FloatArray? = null
    private var cellColors: IntArray? = null
    private var sxArr = FloatArray(0)
    private var syArr = FloatArray(0)
    private var zcArr = FloatArray(0)
    private var orderArr = LongArray(0)

    private var minElev = 0f
    private var maxElev = 0f
    private var spanX = 1f
    private var spanY = 1f

    // 相机
    private var yaw = 24f
    private var pitch = 46f
    private var dist = 1000f
    private var minDist = 10f
    private var maxDist = 100000f
    private var targetZ = 0f
    private var exagMul = 1f
    private var autoExag = 1f
    private var pendingFit = true

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val skyPaint = Paint()
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFB0BEC5.toInt()
        textSize = 13f * resources.displayMetrics.density
        textAlign = Paint.Align.CENTER
    }
    private val path = Path()
    private var lastX = 0f
    private var lastY = 0f

    private val gestureDetector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onDoubleTap(e: MotionEvent): Boolean {
            resetCamera()
            return true
        }
    })

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            if (d.scaleFactor > 0f) {
                dist = (dist / d.scaleFactor).coerceIn(minDist, maxDist)
                invalidate()
            }
            return true
        }
    })

    /** 设置要显示的地形包；传 null 清空 */
    fun setPack(p: TerrainPkg?) {
        pack = p
        try {
            sampler?.close()
        } catch (_: Exception) {
        }
        sampler = null
        elevs = null
        cellColors = null
        if (p != null) {
            bounds = p.boundsArray()
            try {
                sampler = DemSampler(p.file, p.maxZoom.coerceAtLeast(9))
            } catch (_: Exception) {
                sampler = null
            }
        } else {
            bounds = null
        }
        buildMesh()
        pendingFit = true
        resetCamera()
        invalidate()
    }

    private fun exagTotal(): Float = (autoExag * exagMul).coerceIn(1.5f, 80f)

    private fun buildMesh() {
        val s = sampler
        val b = bounds
        if (s == null || b == null) {
            emitInfo("没有可用的 3D 地形包")
            return
        }
        val n = gridN
        val latC = (b[1] + b[3]) / 2.0
        val lonC = (b[0] + b[2]) / 2.0
        spanX = Geo.distance(latC, b[0], latC, b[2]).toFloat().coerceAtLeast(10f)
        spanY = Geo.distance(b[1], lonC, b[3], lonC).toFloat().coerceAtLeast(10f)

        val arr = FloatArray((n + 1) * (n + 1))
        for (j in 0..n) for (i in 0..n) {
            val lon = b[0] + (b[2] - b[0]) * i / n
            val lat = b[3] - (b[3] - b[1]) * j / n
            arr[j * (n + 1) + i] = s.sample(lat, lon)
        }
        var fb = Float.NaN
        for (v in arr) if (!v.isNaN()) {
            fb = v
            break
        }
        if (fb.isNaN()) fb = 0f
        var mn = Float.MAX_VALUE
        var mx = -Float.MAX_VALUE
        for (k in arr.indices) {
            var v = arr[k]
            if (v.isNaN()) {
                v = fb
                arr[k] = v
            }
            if (v < mn) mn = v
            if (v > mx) mx = v
        }
        elevs = arr
        minElev = mn
        maxElev = mx
        val relief = (mx - mn).coerceAtLeast(1f)
        // 自动起伏：让地形最大高差约为水平跨度的 7%，并限幅避免变成尖刺
        autoExag = ((0.07f * maxOf(spanX, spanY)) / relief).coerceIn(1.5f, 14f)
        targetZ = (mx - mn) * exagTotal() * 0.5f
        val vn = n + 1
        sxArr = FloatArray(vn * vn)
        syArr = FloatArray(vn * vn)
        zcArr = FloatArray(vn * vn)
        orderArr = LongArray(n * n)
        computeColors()
        emitInfo(String.format(java.util.Locale.US, "高程 %.0f–%.0f m · 起伏放大 ×%.1f", mn, mx, exagTotal()))
    }

    private fun emitInfo(s: String) {
        onInfo?.invoke(s)
    }

    private fun computeColors() {
        val e = elevs ?: return
        val n = gridN
        val cols = IntArray(n * n)
        val ex = exagTotal()
        val shadeK = ex.coerceIn(1f, 10f) * 0.55f
        val cellX = spanX / n
        val cellY = spanY / n
        val range = (maxElev - minElev).coerceAtLeast(1f)
        for (j in 0 until n) for (i in 0 until n) {
            val a = e[j * (n + 1) + i]
            val b = e[j * (n + 1) + i + 1]
            val c = e[(j + 1) * (n + 1) + i + 1]
            val d = e[(j + 1) * (n + 1) + i]
            val avg = (a + b + c + d) * 0.25f
            // 东向坡度、北向坡度（真实高差 / 水平距离）
            val gx = ((b + c) - (a + d)) * 0.5f / cellX
            val gy = ((a + b) - (d + c)) * 0.5f / cellY
            var nx = -gx * shadeK
            var ny = -gy * shadeK
            val len = sqrt(nx * nx + ny * ny + 1f)
            nx /= len
            ny /= len
            val nz = 1f / len
            // 光来自西北上方
            val shade = (nx * -0.55f + ny * 0.45f + nz * 0.70f).coerceIn(0f, 1f)
            val bright = 0.48f + 0.82f * shade
            cols[j * n + i] = if (avg <= 0.5f) {
                scaleRgb(38, 82, 128, 0.65f + 0.55f * shade)
            } else {
                tint(((avg - minElev) / range).coerceIn(0f, 1f), bright)
            }
        }
        cellColors = cols
    }

    private fun scaleRgb(r: Int, g: Int, b: Int, k: Float): Int =
        Color.rgb((r * k).toInt().coerceIn(0, 255), (g * k).toInt().coerceIn(0, 255), (b * k).toInt().coerceIn(0, 255))

    private fun tint(t: Float, bright: Float): Int {
        // 色带：低地绿 → 丘陵黄绿 → 山地黄褐 → 高山灰白
        val stops = floatArrayOf(0f, 0.30f, 0.55f, 0.80f, 1f)
        val rs = intArrayOf(58, 96, 168, 156, 232)
        val gs = intArrayOf(112, 140, 156, 128, 230)
        val bs = intArrayOf(72, 76, 102, 104, 222)
        var r = rs[0]
        var g = gs[0]
        var b = bs[0]
        for (i in 0 until stops.size - 1) {
            if (t >= stops[i] && (t <= stops[i + 1] || i == stops.size - 2)) {
                val k = ((t - stops[i]) / (stops[i + 1] - stops[i])).coerceIn(0f, 1f)
                r = (rs[i] + (rs[i + 1] - rs[i]) * k).toInt()
                g = (gs[i] + (gs[i + 1] - gs[i]) * k).toInt()
                b = (bs[i] + (bs[i + 1] - bs[i]) * k).toInt()
                break
            }
        }
        return scaleRgb(r, g, b, bright)
    }

    private fun focal(): Float = height * 0.5f / tan(Math.toRadians(FOV / 2.0)).toFloat()

    private fun fitDistance(): Float {
        val w = if (width > 0) width.toFloat() else 360f
        val h = if (height > 0) height.toFloat() else 480f
        val f = h * 0.5f / tan(Math.toRadians(FOV / 2.0)).toFloat()
        val pitchRad = Math.toRadians(pitch.toDouble())
        val yawRad = Math.toRadians(yaw.toDouble())
        val ac = abs(cos(yawRad)).toFloat()
        val asn = abs(sin(yawRad)).toFloat()
        // 旋转后包围盒在屏幕横向/纵深方向的投影
        val projW = spanX * ac + spanY * asn
        val projD = spanX * asn + spanY * ac
        val needW = projW * f / (0.86f * w)
        val projY = projD * sin(pitchRad).toFloat() + (maxElev - minElev) * exagTotal()
        val needH = projY * f / (0.78f * h)
        return maxOf(needW, needH, 10f)
    }

    fun resetCamera() {
        yaw = 24f
        pitch = 46f
        dist = fitDistance() * 0.96f
        minDist = dist * 0.28f
        maxDist = dist * 2.8f
        invalidate()
    }

    /** 屏幕点击「定位」：转到当前 GPS 方向并拉近一些 */
    fun focusOnCurrent() {
        val lat = NavState.lat
        val lon = NavState.lon
        val b = bounds
        val f = fitDistance()
        if (lat != null && lon != null && b != null &&
            lon in b[0]..b[2] && lat in b[1]..b[3]
        ) {
            if (NavState.hasBearing) yaw = NavState.bearing
            pitch = 44f
            dist = (f * 0.55f).coerceIn(minDist, maxDist)
        } else {
            dist = (f * 0.55f).coerceIn(minDist, maxDist)
        }
        invalidate()
    }

    fun exagUp() {
        exagMul = (exagMul * 1.6f).coerceAtMost(8f)
        rebuildExag()
    }

    fun exagDown() {
        exagMul = (exagMul / 1.6f).coerceAtLeast(0.25f)
        rebuildExag()
    }

    private fun rebuildExag() {
        targetZ = (maxElev - minElev) * exagTotal() * 0.5f
        computeColors()
        emitInfo(String.format(java.util.Locale.US, "高程 %.0f–%.1f m · 起伏放大 ×%.1f", minElev, maxElev, exagTotal()))
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        skyPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(0xFF050E17.toInt(), 0xFF0D2233.toInt(), 0xFF1B4259.toInt(), 0xFF3E6C83.toInt()),
            floatArrayOf(0f, 0.30f, 0.58f, 0.78f),
            Shader.TileMode.CLAMP
        )
        if (pendingFit && elevs != null) {
            pendingFit = false
            resetCamera()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, skyPaint)
        val e = elevs
        val cols = cellColors
        if (e == null || cols == null) {
            canvas.drawText("此地形包没有可用的高程数据", w * 0.5f, h * 0.5f, textPaint)
            return
        }
        val n = gridN
        val vn = n + 1
        val focal = focal()
        val cx = w * 0.5f
        val cy = h * 0.56f
        val yawR = Math.toRadians(yaw.toDouble())
        val pitchR = Math.toRadians(pitch.toDouble())
        val cp = cos(pitchR).toFloat()
        val sp = sin(pitchR).toFloat()
        val fx = cp * sin(yawR).toFloat()
        val fy = cp * cos(yawR).toFloat()
        val fz = -sp
        val rx = cos(yawR).toFloat()
        val ry = -sin(yawR).toFloat()
        val ux = ry * fz
        val uy = -rx * fz
        val uz = rx * fy - ry * fx
        val tz = targetZ
        val ex = exagTotal()
        val d = dist
        val sxA = sxArr
        val syA = syArr
        val zcA = zcArr

        for (j in 0..n) {
            val py = (0.5f - j.toFloat() / n) * spanY
            for (i in 0..n) {
                val k = j * vn + i
                val px = (i.toFloat() / n - 0.5f) * spanX
                val pz = (e[k] - minElev) * ex
                val dz = pz - tz
                val zc = px * fx + py * fy + dz * fz + d
                if (zc < 1f) {
                    zcA[k] = -1f
                    continue
                }
                zcA[k] = zc
                val xc = px * rx + py * ry
                val yc = px * ux + py * uy + dz * uz
                sxA[k] = cx + focal * xc / zc
                syA[k] = cy - focal * yc / zc
            }
        }

        // 画家算法：从远到近画四边形
        val ord = orderArr
        var idx = 0
        for (j in 0 until n) {
            val rowA = j * vn
            val rowB = rowA + vn
            for (i in 0 until n) {
                val za = zcA[rowA + i]
                val zb = zcA[rowA + i + 1]
                val zc = zcA[rowB + i + 1]
                val zd = zcA[rowB + i]
                val depth = if (za < 0f || zb < 0f || zc < 0f || zd < 0f) -1f else (za + zb + zc + zd) * 0.25f
                ord[idx] = (java.lang.Float.floatToRawIntBits(depth).toLong() shl 12) or idx.toLong()
                idx++
            }
        }
        Arrays.sort(ord)
        fillPaint.style = Paint.Style.FILL
        for (o in ord) {
            val depth = Float.fromBits((o ushr 12).toInt())
            if (depth <= 0f) continue
            val ci = (o and 0xFFF).toInt()
            val j = ci / n
            val i = ci % n
            val a = j * vn + i
            path.reset()
            path.moveTo(sxA[a], syA[a])
            path.lineTo(sxA[a + 1], syA[a + 1])
            path.lineTo(sxA[a + vn + 1], syA[a + vn + 1])
            path.lineTo(sxA[a + vn], syA[a + vn])
            path.close()
            fillPaint.color = cols[ci]
            canvas.drawPath(path, fillPaint)
        }

        drawMarker(canvas, cx, cy, focal, fx, fy, fz, rx, ry, ux, uy, uz, tz, ex, d)
    }

    /** 把经纬度 + 高程转成视图坐标；不可见返回 null */
    private fun projectWorld(
        wx: Float, wy: Float, wz: Float,
        cx: Float, cy: Float, focal: Float,
        fx: Float, fy: Float, fz: Float,
        rx: Float, ry: Float, ux: Float, uy: Float, uz: Float,
        tz: Float, d: Float
    ): FloatArray? {
        val dz = wz - tz
        val zc = wx * fx + wy * fy + dz * fz + d
        if (zc < 1f) return null
        val xc = wx * rx + wy * ry
        val yc = wx * ux + wy * uy + dz * uz
        return floatArrayOf(cx + focal * xc / zc, cy - focal * yc / zc)
    }

    private fun drawMarker(
        canvas: Canvas, cx: Float, cy: Float, focal: Float,
        fx: Float, fy: Float, fz: Float, rx: Float, ry: Float,
        ux: Float, uy: Float, uz: Float, tz: Float, ex: Float, d: Float
    ) {
        val lat = NavState.lat ?: return
        val lon = NavState.lon ?: return
        val b = bounds ?: return
        val s = sampler ?: return
        if (lon < b[0] || lon > b[2] || lat < b[1] || lat > b[3]) return
        val latC = (b[1] + b[3]) / 2.0
        val lonC = (b[0] + b[2]) / 2.0
        val wx = (Geo.distance(lat, lonC, lat, lon) * (if (lon >= lonC) 1 else -1)).toFloat()
        val wy = (Geo.distance(latC, lon, lat, lon) * (if (lat >= latC) 1 else -1)).toFloat()
        var elev = s.sample(lat, lon)
        if (elev.isNaN()) elev = minElev
        val base = (elev - minElev) * ex
        val pole = 0.06f * maxOf(spanX, spanY)
        val p0 = projectWorld(wx, wy, base, cx, cy, focal, fx, fy, fz, rx, ry, ux, uy, uz, tz, d) ?: return
        val p1 = projectWorld(wx, wy, base + pole, cx, cy, focal, fx, fy, fz, rx, ry, ux, uy, uz, tz, d) ?: return
        linePaint.color = 0xCCFFFFFF.toInt()
        linePaint.strokeWidth = 2.5f * resources.displayMetrics.density
        canvas.drawLine(p0[0], p0[1], p1[0], p1[1], linePaint)
        val r = 7f * resources.displayMetrics.density
        fillPaint.color = 0xFF4DD0E1.toInt()
        fillPaint.style = Paint.Style.FILL
        canvas.drawCircle(p1[0], p1[1], r, fillPaint)
        fillPaint.color = Color.WHITE
        canvas.drawCircle(p1[0], p1[1], r * 0.42f, fillPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        gestureDetector.onTouchEvent(event)
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val remain = if (event.actionIndex == 0) 1 else 0
                if (remain < event.pointerCount) {
                    lastX = event.getX(remain)
                    lastY = event.getY(remain)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount == 1 && !scaleDetector.isInProgress) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    if (abs(dx) + abs(dy) > 0.5f) {
                        yaw = (yaw + dx * 0.32f) % 360f
                        pitch = (pitch + dy * 0.22f).coerceIn(14f, 84f)
                        invalidate()
                    }
                    lastX = event.x
                    lastY = event.y
                }
            }
            MotionEvent.ACTION_UP -> performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    fun release() {
        try {
            sampler?.close()
        } catch (_: Exception) {
        }
        sampler = null
    }

    companion object {
        private const val FOV = 42f
    }
}
