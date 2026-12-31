package com.ychen.offlinenav

import android.content.Context
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter

/**
 * 全局黑夜 / 白天主题：
 *  - 默认夜间（沿用原来的深色界面），在主界面顶栏【夜间 / 白天】按钮切换并持久化到 SharedPreferences
 *  - 夜间：地图瓦片统一套夜间色彩滤镜（浅色底图反相 + 去饱和 + 压暗；卫星影像只压暗 + 降饱和变冷，不做反相）
 *  - 白天：地图不套滤镜，界面切到浅色
 *  - 指南针按钮 / 罗盘圈按「当前主题 + 底图深浅」选亮色墨水或深色墨水，保证在浅色和深色地图上都看得清
 */
object AppTheme {
    private const val PREFS = "offline_nav"
    private const val KEY_NIGHT = "night_mode"

    fun isNight(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_NIGHT, true)

    fun setNight(ctx: Context, night: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_NIGHT, night).apply()
    }

    fun toggle(ctx: Context): Boolean {
        val n = !isNight(ctx)
        setNight(ctx, n)
        return n
    }

    // ------------------------------------------------------------ 调色板

    /** 页面底色 */
    fun bg(n: Boolean) = if (n) 0xFF0F1A24.toInt() else 0xFFF2F5F8.toInt()

    /** 卡片底色 */
    fun card(n: Boolean) = if (n) 0xFF17242F.toInt() else 0xFFFFFFFF.toInt()

    /** 选中卡片底色 */
    fun cardActive(n: Boolean) = if (n) 0xFF123240.toInt() else 0xFFDFF2F5.toInt()

    fun text(n: Boolean) = if (n) Color.WHITE else 0xFF12212B.toInt()
    fun subText(n: Boolean) = if (n) 0xFFB0BEC5.toInt() else 0xFF475966.toInt()
    fun muted(n: Boolean) = if (n) 0xFF90A4AE.toInt() else 0xFF5F7280.toInt()
    fun faint(n: Boolean) = if (n) 0xFF78909C.toInt() else 0xFF66798A.toInt()

    /** 强调色（标签 / 选中标题 / 强调文字）。白天用深青色，在浅底上对比度足够 */
    fun accent(n: Boolean) = if (n) 0xFF4DD0E1.toInt() else 0xFF007C8E.toInt()
    fun accentSoft(n: Boolean) = if (n) 0x224DD0E1 else 0x33007C8E
    fun accentBg(n: Boolean) = if (n) 0x334DD0E1 else 0x22007C8E

    /** 计算结果 / 提示强调文字 */
    fun calcText(n: Boolean) = if (n) 0xFFE0F7FA.toInt() else 0xFF0A4A55.toInt()

    /** 主界面顶栏 / 底栏半透明底色 */
    fun barBg(n: Boolean) = if (n) 0xCC000000.toInt() else 0xE6F7F9FB.toInt()

    /** 普通按钮底色 / 文字色（选中态统一用 ACTIVE_BG + 白字） */
    fun btnBg(n: Boolean) = if (n) 0xFF37474F.toInt() else 0xFFE2E9EF.toInt()
    fun btnText(n: Boolean) = if (n) Color.WHITE else 0xFF14232E.toInt()
    const val ACTIVE_BG = 0xFF00897B.toInt()

    fun inputBg(n: Boolean) = if (n) 0xFF0F1A24.toInt() else 0xFFFFFFFF.toInt()
    fun hint(n: Boolean) = if (n) 0xFF546E7A.toInt() else 0xFF8496A3.toInt()

    /** 目标文字（黄） / 录制统计（浅青） / 暂停提示（橙），白天换成深色保证可读 */
    fun warm(n: Boolean) = if (n) 0xFFFFD54F.toInt() else 0xFF8A5A00.toInt()
    fun cyanText(n: Boolean) = if (n) 0xFFB2EBF2.toInt() else 0xFF0A6070.toInt()
    fun warnText(n: Boolean) = if (n) 0xFFFFCC80.toInt() else 0xFF9A5200.toInt()

    // ------------------------------------------------------------ 地图夜间滤镜

    /** 浅色底图（OSM / Esri 街道 / 地形）的夜间滤镜：反相 → 去饱和 → 压暗 + 稍偏冷 */
    private val nightLightBase: ColorMatrixColorFilter by lazy {
        val m = ColorMatrix(
            floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        m.postConcat(ColorMatrix().apply { setSaturation(0.22f) })
        m.postConcat(
            ColorMatrix(
                floatArrayOf(
                    0.86f, 0f, 0f, 0f, 0f,
                    0f, 0.93f, 0f, 0f, 0f,
                    0f, 0f, 1.02f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        ColorMatrixColorFilter(m)
    }

    /** 卫星影像（本身暗色）的夜间滤镜：不反相，只降饱和、压暗、偏冷 */
    private val nightImagery: ColorMatrixColorFilter by lazy {
        val m = ColorMatrix().apply { setSaturation(0.55f) }
        m.postConcat(
            ColorMatrix(
                floatArrayOf(
                    0.70f, 0f, 0f, 0f, 0f,
                    0f, 0.76f, 0f, 0f, 0f,
                    0f, 0f, 0.88f, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        ColorMatrixColorFilter(m)
    }

    /**
     * 地图瓦片滤镜：夜间按底图类型选择矩阵；白天返回 null（原始色彩）。
     * @param darkImagery 当前底图是不是本身偏暗的卫星影像
     */
    fun mapFilter(night: Boolean, darkImagery: Boolean): ColorFilter? = when {
        !night -> null
        darkImagery -> nightImagery
        else -> nightLightBase
    }

    /** 当前底图是不是暗色卫星影像（在线 OSM 默认视为浅色） */
    fun isDarkBase(ctx: Context): Boolean {
        val id = MapStore.activeId(ctx) ?: return false
        val pkg = try {
            MapStore.read(ctx, id)
        } catch (_: Exception) {
            null
        } ?: return false
        return pkg.source.contains("卫星") || pkg.source.contains("Imagery", ignoreCase = true) ||
            pkg.id.contains("卫星")
    }

    /** 当前地图上应该用「亮色墨水（白字）」还是「深色墨水」 */
    fun needLightInk(ctx: Context): Boolean = isNight(ctx) || isDarkBase(ctx)
}
