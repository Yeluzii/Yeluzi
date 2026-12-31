package com.ychen.offlinenav

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.hypot
import kotlin.random.Random

/**
 * 开屏页：
 *  - 从 3 张海报里随机挑一张（不与上一次重复），Ken Burns 缓慢推近 + 水波纹涟漪动效
 *  - 配文「Yeluzi / 路子就野，不改了」淡入上浮
 *  - 底部进度条在后台做启动初始化（旧数据迁移、清理临时文件、预读离线包），走完自动进主页
 *  - 右上角「跳过」按钮可随时进入；有进度条时不再显示 3 秒倒计时数字
 */
class SplashActivity : AppCompatActivity() {

    private var progressAnim: ValueAnimator? = null
    private var ripple: SplashRippleView? = null
    private var hint: TextView? = null
    private var progressDone = false
    private var initDone = false
    private var entered = false

    private val density: Float get() = resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        goImmersive()

        // 随机选图：避免与上一次相同
        val prefs = getSharedPreferences("offline_nav", MODE_PRIVATE)
        val last = prefs.getInt("splash_last", -1)
        var idx = Random.nextInt(3)
        if (idx == last) idx = (last + 1 + Random.nextInt(2)) % 3
        prefs.edit().putInt("splash_last", idx).apply()
        val imgRes = when (idx) {
            0 -> R.drawable.splash_1
            1 -> R.drawable.splash_2
            else -> R.drawable.splash_3
        }

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF04060A.toInt()) }

        // 海报：FIT_CENTER 完整显示整张图（原图里的 FOREVER GOING / Some stories only happen in the path. 文案不能被裁掉）；
        // 动效只做很轻的推近（1.00→1.035，每边最多裁 1.7%，不会碰到左侧英文文案）
        val photo = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageResource(imgRes)
            alpha = 0f
        }
        root.addView(
            photo,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // 水波纹涟漪层
        val rv = SplashRippleView(this)
        ripple = rv
        root.addView(
            rv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        // 底部压暗遮罩，保证中文文案可读（从屏幕 45% 以下才渐暗，不遮上面的英文文案区域）
        val scrim = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xE6000000.toInt(), 0x8C000000.toInt(), 0x00000000)
            )
        }
        root.addView(
            scrim,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.55f).toInt(),
                Gravity.BOTTOM
            )
        )

        // 配文
        val copyBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            alpha = 0f
            translationY = dp(24).toFloat()
        }
        val title = TextView(this).apply {
            text = "Yeluzi"
            textSize = 46f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.06f
            setShadowLayer(14f, 0f, 4f, 0xCC000000.toInt())
            includeFontPadding = false
            setPadding(0, 0, 0, 0)
        }
        copyBox.addView(title)
        val line = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(2).toFloat()
                setColor(0xFF4DD0E1.toInt())
            }
        }
        copyBox.addView(
            line,
            LinearLayout.LayoutParams(dp(42), dp(3)).apply { topMargin = dp(14) }
        )
        val sub = TextView(this).apply {
            text = "路子就野，不改了"
            textSize = 19f
            setTextColor(0xF2FFFFFF.toInt())
            letterSpacing = 0.14f
            setShadowLayer(10f, 0f, 3f, 0xCC000000.toInt())
            includeFontPadding = false
            setPadding(0, 0, 0, 0)
        }
        copyBox.addView(
            sub,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(14) }
        )
        root.addView(
            copyBox,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START
            ).apply {
                leftMargin = dp(28)
                bottomMargin = dp(126)
            }
        )

        // 底部初始化进度区
        val bottomBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val hintView = TextView(this).apply {
            text = "正在初始化离线数据…"
            textSize = 11.5f
            setTextColor(0xB3FFFFFF.toInt())
            letterSpacing = 0.05f
            includeFontPadding = false
        }
        hint = hintView
        bottomBox.addView(hintView)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
            progressTintList = ColorStateList.valueOf(0xFF4DD0E1.toInt())
            progressBackgroundTintList = ColorStateList.valueOf(0x40FFFFFF)
        }
        bottomBox.addView(
            bar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3)
            ).apply { topMargin = dp(9) }
        )
        root.addView(
            bottomBox,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            ).apply {
                leftMargin = dp(32)
                rightMargin = dp(32)
                bottomMargin = dp(44)
            }
        )

        // 右上角「跳过」：进度条模式不显示倒计时数字
        val skip = TextView(this).apply {
            text = "跳过"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            letterSpacing = 0.08f
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(100).toFloat()
                setColor(0x66000000)
                setStroke(dp(1), 0x40FFFFFF)
            }
            setPadding(dp(18), dp(8), dp(18), dp(8))
            setOnClickListener { skipNow() }
        }
        root.addView(
            skip,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply {
                topMargin = dp(22)
                rightMargin = dp(16)
            }
        )

        setContentView(root)

        // 动效：海报淡入 + 推近
        photo.animate().alpha(1f).setDuration(320).start()
        photo.post {
            photo.animate()
                .scaleX(1.035f).scaleY(1.035f)
                .setDuration(4200)
                .setInterpolator(DecelerateInterpolator(1.1f))
                .start()
        }
        copyBox.postDelayed({
            if (!entered) {
                copyBox.animate()
                    .alpha(1f).translationY(0f)
                    .setDuration(650)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }, 240)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = skipNow()
        })

        // 进度条：3 秒匀速走完；若初始化还没结束则停在末端等它完成
        progressAnim = ValueAnimator.ofInt(0, 1000).apply {
            duration = 3000L
            interpolator = LinearInterpolator()
            addUpdateListener { bar.progress = it.animatedValue as Int }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (entered) return
                    progressDone = true
                    hint?.text = if (initDone) "准备就绪" else "正在完成初始化…"
                    maybeEnter()
                }
            })
            start()
        }

        runInit()
    }

    private fun goImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /** 后台做启动初始化：迁移旧数据、清理临时文件、预读各离线包（均为幂等操作，主页再调用一次也无妨） */
    private fun runInit() {
        val ctx = applicationContext
        val ui = Handler(Looper.getMainLooper())
        fun step(text: String) {
            ui.post { if (!entered) hint?.text = text }
        }
        Thread {
            try {
                step("正在检查离线地图…")
                MapStore.migrateLegacy(ctx)
                MapStore.list(ctx)
                MapStore.activeId(ctx)
                MapStore.activeFile(ctx)
                step("正在加载地图图层…")
                LayerStore.migrateLegacy(ctx)
                LayerStore.list(ctx)
                LayerStore.activeId(ctx)
                step("正在清理缓存…")
                MapStore.cleanupTemp(ctx)
                step("正在完成初始化…")
                TerrainStore.list(ctx)
                TerrainStore.activeId(ctx)
            } catch (_: Throwable) {
            }
            ui.post {
                initDone = true
                maybeEnter()
            }
        }.start()
    }

    private fun maybeEnter() {
        if (entered || isFinishing || isDestroyed) return
        if (!progressDone || !initDone) return
        entered = true
        enterMain()
    }

    private fun skipNow() {
        if (entered) return
        entered = true
        progressAnim?.cancel()
        enterMain()
    }

    private fun enterMain() {
        if (isFinishing || isDestroyed) return
        startActivity(Intent(this, MainActivity::class.java))
        @Suppress("DEPRECATION")
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    override fun onDestroy() {
        ripple?.stop()
        super.onDestroy()
    }

    /** 水波纹涟漪：3 个同心细环从画面中下部向外扩散并渐隐，带一层柔光晕 */
    private class SplashRippleView(context: Context) : View(context) {
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
        }
        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0xFFB3E5FC.toInt()
        }
        private val t0 = System.currentTimeMillis()
        private val periodMs = 2600L
        private var animating = true
        private val density = resources.displayMetrics.density

        fun stop() { animating = false }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (!animating || w <= 0f || h <= 0f) return
            val cx = w * 0.5f
            val cy = h * 0.58f
            val maxR = hypot(w, h) * 0.60f
            val t = ((System.currentTimeMillis() - t0) % periodMs).toFloat() / periodMs
            for (i in 0 until 3) {
                val p = (t + i / 3f) % 1f
                val r = maxR * p
                val fade = (1f - p) * (1f - p)
                ringPaint.strokeWidth = 1.3f * density
                ringPaint.alpha = (fade * 110f).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, r, ringPaint)
                haloPaint.strokeWidth = 9f * density
                haloPaint.alpha = (fade * 26f).toInt().coerceIn(0, 255)
                canvas.drawCircle(cx, cy, r, haloPaint)
            }
            postInvalidateOnAnimation()
        }
    }
}
