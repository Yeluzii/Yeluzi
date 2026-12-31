package com.ychen.offlinenav

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * 自定义 MapView：只做一件事——识别「用户自己拖地图」的手势。
 * 一旦用户单指拖动，就通知上层退出居中锁定，避免地图被“吸”回去。
 * 双指缩放/旋转不算（那是缩放，不改变关注点）。
 */
class NavMapView(context: Context) : MapView(context) {

    var onUserDrag: (() -> Unit)? = null
    var onLongPress: (() -> Unit)? = null

    private val density = context.resources.displayMetrics.density
    private val dragSlop = 20f * density

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                onLongPress?.invoke()
            }
        }
    )

    private var downX = 0f
    private var downY = 0f
    private var fired = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        gestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                fired = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!fired && event.pointerCount == 1 &&
                    hypot(event.x - downX, event.y - downY) > dragSlop
                ) {
                    fired = true
                    onUserDrag?.invoke()
                }
            }
        }
        return super.onTouchEvent(event)
    }
}

/**
 * 「我的位置」蓝点 + 朝向箭头。heading 为 null 时只画圆点。
 * 箭头按 heading 顺时针旋转（0 = 正北向上）。
 *
 * showCompass 为 true 时，在蓝点外再画一圈方位罗盘（北/东/南/西 + 刻度），
 * compassAngle 传入 mapView.mapOrientation，整圈随地图旋转，保证「北」始终指向真北。
 */
class HeadingDotDrawable(context: Context) : Drawable() {

    var heading: Float? = null
        set(value) {
            if (field != value) {
                field = value
                invalidateSelf()
            }
        }

    /** 地图朝向（osmdroid mapOrientation，顺时针度数）；罗盘圈按它旋转 */
    var compassAngle: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                if (showCompass) invalidateSelf()
            }
        }

    /** 是否显示「我的位置」周围的东南西北罗盘圈（侧边指南针按钮控制） */
    var showCompass: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateSelf()
            }
        }

    /**
     * 墨水深浅：true = 深色地图 / 夜间，用亮色（白）墨水；false = 浅色地图（白天），用深色墨水。
     * 由主界面按「当前主题 + 底图深浅」设置，保证罗盘圈在任何底色上都看得清。
     */
    var dark: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidateSelf()
            }
        }

    private val density = context.resources.displayMetrics.density
    private val sizePx = (124 * density).toInt()
    private val dotRadius = 11f * density
    private val ringRadius = 38f * density
    private val labelRadius = 49f * density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1E88E5.toInt()
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
    }
    private val arrowEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
        strokeJoin = Paint.Join.ROUND
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    // 罗盘圈
    private val compassRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
    }
    private val compassInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDDFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 10.5f * density
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setShadowLayer(3f * density, 0f, 0f, 0xE6000000.toInt())
    }
    private val northPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF5252.toInt()
        textSize = 11.5f * density
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setShadowLayer(3f * density, 0f, 0f, 0xE6000000.toInt())
    }

    private val ringHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.4f * density
    }

    private val arrowPath = Path()

    override fun getIntrinsicWidth(): Int = sizePx

    override fun getIntrinsicHeight(): Int = sizePx

    override fun draw(canvas: Canvas) {
        val b = bounds
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()

        if (showCompass) {
            // 按底色选墨水：深色底用白色系 + 黑晕；浅色底用深色系 + 白晕
            val lightInk = dark
            compassRingPaint.color = if (lightInk) 0xE6FFFFFF.toInt() else 0xF0102630.toInt()
            compassInnerPaint.color = if (lightInk) 0x66FFFFFF else 0x40102630
            tickPaint.color = if (lightInk) 0xEEFFFFFF.toInt() else 0xEE102630.toInt()
            dotPaint.color = if (lightInk) 0xD9FFFFFF.toInt() else 0xD9102630.toInt()
            labelPaint.color = if (lightInk) Color.WHITE else 0xFF0A2230.toInt()
            labelPaint.setShadowLayer(3f * density, 0f, 0f, if (lightInk) 0xE6000000.toInt() else 0xE6FFFFFF.toInt())
            northPaint.color = if (lightInk) 0xFFFF5252.toInt() else 0xFFCC2B2B.toInt()
            northPaint.setShadowLayer(3f * density, 0f, 0f, if (lightInk) 0xE6000000.toInt() else 0xE6FFFFFF.toInt())
            ringHaloPaint.color = if (lightInk) 0x59000000 else 0xB3FFFFFF.toInt()

            canvas.save()
            canvas.rotate(compassAngle, cx, cy)

            // 外圈先垫一圈对比光晕，再画外圈 + 内细圈
            canvas.drawCircle(cx, cy, ringRadius, ringHaloPaint)
            canvas.drawCircle(cx, cy, ringRadius, compassRingPaint)
            canvas.drawCircle(cx, cy, dotRadius * 1.75f, compassInnerPaint)

            // 每 15° 一个刻度：整点（45° 的倍数）长一些
            for (i in 0 until 24) {
                val rad = Math.toRadians(i * 15.0)
                val sin = kotlin.math.sin(rad).toFloat()
                val cos = kotlin.math.cos(rad).toFloat()
                val r1 = ringRadius - (if (i % 3 == 0) 5.5f else 3f) * density
                canvas.drawLine(
                    cx + sin * r1, cy - cos * r1,
                    cx + sin * ringRadius, cy - cos * ringRadius,
                    tickPaint
                )
            }
            // 四个斜向（东北/东南/西南/西北）小圆点
            for (deg in intArrayOf(45, 135, 225, 315)) {
                val rad = Math.toRadians(deg.toDouble())
                val x = cx + kotlin.math.sin(rad).toFloat() * labelRadius
                val y = cy - kotlin.math.cos(rad).toFloat() * labelRadius
                canvas.drawCircle(x, y, 1.7f * density, dotPaint)
            }

            // 东南西北（字随圈转，北用红色突出）
            drawCenteredText(canvas, "北", cx, cy - labelRadius, northPaint)
            drawCenteredText(canvas, "东", cx + labelRadius, cy, labelPaint)
            drawCenteredText(canvas, "南", cx, cy + labelRadius, labelPaint)
            drawCenteredText(canvas, "西", cx - labelRadius, cy, labelPaint)

            canvas.restore()
        }

        // 蓝点外圈 / 朝向箭头描边：浅色底上换成深蓝边，避免白边融进浅色地图
        ringPaint.color = if (dark) Color.WHITE else 0xFF0B3D91.toInt()
        arrowEdgePaint.color = if (dark) Color.WHITE else 0xFF0B3D91.toInt()
        corePaint.color = Color.WHITE

        val h = heading
        if (h != null) {
            canvas.save()
            canvas.rotate(h, cx, cy)
            arrowPath.reset()
            // 楔形：从圆点向外指，尖端即当前朝向
            arrowPath.moveTo(cx, cy - dotRadius * 2.85f)
            arrowPath.lineTo(cx - dotRadius * 1.05f, cy + dotRadius * 0.35f)
            arrowPath.lineTo(cx + dotRadius * 1.05f, cy + dotRadius * 0.35f)
            arrowPath.close()
            canvas.drawPath(arrowPath, arrowEdgePaint)
            canvas.drawPath(arrowPath, fillPaint)
            canvas.restore()
        }
        canvas.drawCircle(cx, cy, dotRadius, ringPaint)
        canvas.drawCircle(cx, cy, dotRadius - 1.5f * density, fillPaint)
        canvas.drawCircle(cx, cy, dotRadius * 0.32f, corePaint)
    }

    private fun drawCenteredText(canvas: Canvas, text: String, x: Float, y: Float, paint: Paint) {
        val fm = paint.fontMetrics
        val baseline = y - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, x, baseline, paint)
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 地图侧边的小型指南针按钮：圆盘 + 红北白南的指针，指针随地图朝向旋转（红针始终指向真北）。
 * 点击由 MainActivity 绑定，用来开关「我的位置」周围的东南西北罗盘圈；active 时边框为青色。
 */
class CompassButton(context: Context) : View(context) {

    var angle: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var active: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** true = 深色底（夜间 / 暗色底图）用亮色系；false = 浅色底（白天）用深色系 */
    var dark: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC16232E.toInt()
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
    }
    private val northPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFF5252.toInt()
        style = Paint.Style.FILL
    }
    private val southPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFECEFF1.toInt()
        style = Paint.Style.FILL
    }
    private val hubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF16232E.toInt()
        style = Paint.Style.FILL
    }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f - 1.5f * density

        bgPaint.color = if (dark) 0xCC16232E.toInt() else 0xF2FFFFFF.toInt()
        ringPaint.color = if (dark) {
            if (active) 0xFF4DD0E1.toInt() else 0xFF607D8B.toInt()
        } else {
            if (active) 0xFF00879A.toInt() else 0xFF93A4B0.toInt()
        }
        northPaint.color = if (dark) 0xFFFF5252.toInt() else 0xFFE53935.toInt()
        southPaint.color = if (dark) 0xFFECEFF1.toInt() else 0xFF3A4A55.toInt()
        hubPaint.color = if (dark) 0xFF16232E.toInt() else 0xFFFFFFFF.toInt()
        canvas.drawCircle(cx, cy, r, bgPaint)
        canvas.drawCircle(cx, cy, r, ringPaint)

        canvas.save()
        canvas.rotate(angle, cx, cy)
        // 北针（红，朝上）
        path.reset()
        path.moveTo(cx, cy - r * 0.66f)
        path.lineTo(cx - r * 0.26f, cy)
        path.lineTo(cx + r * 0.26f, cy)
        path.close()
        canvas.drawPath(path, northPaint)
        // 南针（白，朝下）
        path.reset()
        path.moveTo(cx, cy + r * 0.66f)
        path.lineTo(cx - r * 0.26f, cy)
        path.lineTo(cx + r * 0.26f, cy)
        path.close()
        canvas.drawPath(path, southPaint)
        canvas.drawCircle(cx, cy, r * 0.14f, hubPaint)
        canvas.restore()
    }
}

/** 默认的台站标注：水滴形图钉，选中时橙色放大。 */
class PinDrawable(context: Context, private val selected: Boolean) : Drawable() {

    private val density = context.resources.displayMetrics.density
    private val w = (30 * density).toInt()
    private val h = (40 * density).toInt()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (selected) 0xFFFF6D00.toInt() else 0xFF00B0FF.toInt()
        style = Paint.Style.FILL
    }
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val headPath = Path()
    private val tailPath = Path()
    private val path = Path()

    override fun getIntrinsicWidth(): Int = w
    override fun getIntrinsicHeight(): Int = h

    override fun draw(canvas: Canvas) {
        val b = bounds
        val cx = b.exactCenterX()
        val r = w / 2f - 1.5f * density
        val headCy = b.top + r + 1.5f * density

        headPath.reset()
        headPath.addCircle(cx, headCy, r, Path.Direction.CW)

        tailPath.reset()
        tailPath.moveTo(cx - r * 0.74f, headCy + r * 0.55f)
        tailPath.lineTo(cx, b.bottom - 1f * density)
        tailPath.lineTo(cx + r * 0.74f, headCy + r * 0.55f)
        tailPath.close()

        path.reset()
        path.op(headPath, tailPath, Path.Op.UNION)

        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, edgePaint)
        canvas.drawCircle(cx, headCy, r * 0.36f, dotPaint)
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 沿折线按屏幕间距画方向箭头（V 形尖角，指向行进方向）。
 * 屏幕像素计算：地图旋转时投影坐标已带旋转，所以箭头方向自动跟着转。
 */
class ArrowOverlay(context: Context) : Overlay() {

    var lines: List<List<GeoPoint>> = emptyList()
    var color: Int = Color.WHITE

    private val density = context.resources.displayMetrics.density
    private val stepPx = 76f * density
    private val arrowLen = 8f * density
    private val arrowHalf = 6f * density
    private val pt = Point()
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        color = 0xCC000000.toInt()
    }

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow || lines.isEmpty()) return
        val proj = mapView.projection
        paint.color = color
        for (line in lines) {
            if (line.size < 2) continue
            // 第一个箭头离起点留半个间距，避免压在起点上
            var carry = stepPx * 0.55f
            var hasPrev = false
            var prevX = 0f
            var prevY = 0f
            for (gp in line) {
                proj.toPixels(gp, pt)
                val x = pt.x.toFloat()
                val y = pt.y.toFloat()
                if (hasPrev) {
                    val dx = x - prevX
                    val dy = y - prevY
                    val segLen = hypot(dx, dy)
                    if (segLen > 1f) {
                        var tx = prevX
                        var ty = prevY
                        var remaining = segLen
                        while (carry <= remaining) {
                            tx += dx / segLen * carry
                            ty += dy / segLen * carry
                            remaining -= carry
                            drawArrow(canvas, tx, ty, dx, dy)
                            carry = stepPx
                        }
                        carry -= remaining
                    }
                }
                prevX = x
                prevY = y
                hasPrev = true
            }
        }
    }

    private fun drawArrow(c: Canvas, x: Float, y: Float, dx: Float, dy: Float) {
        val ang = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        c.save()
        c.translate(x, y)
        c.rotate(ang)
        path.reset()
        path.moveTo(arrowLen, 0f)
        path.lineTo(-arrowLen * 0.9f, -arrowHalf)
        path.lineTo(-arrowLen * 0.35f, 0f)
        path.lineTo(-arrowLen * 0.9f, arrowHalf)
        path.close()
        c.drawPath(path, paint)
        c.drawPath(path, edge)
        c.restore()
    }
}
