/*
 * 外观设置：主题（深色 / 浅色 / 跟随系统）、强调色、文字大小。
 *
 * 原来的颜色是写成常量的 C_BG_APP 等；改成 Theme 对象上的属性后，
 * 界面代码只需把 C_ 前缀换成 theme.，其余逻辑不动。
 */
package com.deepthink.android

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color

/** 主题模式 */
object ThemeMode {
    const val SYSTEM = "system"
    const val DARK = "dark"
    const val LIGHT = "light"

    fun label(mode: String): String = when (mode) {
        LIGHT -> "浅色"
        DARK -> "深色"
        else -> "跟随系统"
    }
}

/** 文字大小档位（相对默认字号的倍率） */
object TextScale {
    const val SMALL = "small"
    const val NORMAL = "normal"
    const val LARGE = "large"
    const val XLARGE = "xlarge"

    fun factor(scale: String): Float = when (scale) {
        SMALL -> 0.88f
        LARGE -> 1.12f
        XLARGE -> 1.26f
        else -> 1.0f
    }

    fun label(scale: String): String = when (scale) {
        SMALL -> "小"
        LARGE -> "大"
        XLARGE -> "特大"
        else -> "标准"
    }
}

/** 一组界面配色 */
data class Palette(
    val bgApp: Int,
    val bgSidebar: Int,
    val bgCard: Int,
    val bgInput: Int,
    val bgElevated: Int,
    val border: Int,
    val accent: Int,
    val accentDeep: Int,
    val text: Int,
    val textDim: Int,
    val textFaint: Int,
    val ok: Int,
    val warn: Int,
    val replyBody: Int,
    val userLabel: Int,
    val bannerBg: Int,
    val bannerFg: Int,
    val isDark: Boolean,
)

object Palettes {

    /** 深色（沿用桌面版配色） */
    val DARK = Palette(
        bgApp = 0xFF0B0D12.toInt(),
        bgSidebar = 0xFF0F1218.toInt(),
        bgCard = 0xFF141924.toInt(),
        bgInput = 0xFF12161F.toInt(),
        bgElevated = 0xFF1B2130.toInt(),
        border = 0xFF232A38.toInt(),
        accent = 0xFF7C6CFF.toInt(),
        accentDeep = 0xFF5B4BE0.toInt(),
        text = 0xFFE8EBF2.toInt(),
        textDim = 0xFF9BA3B4.toInt(),
        textFaint = 0xFF5E6779.toInt(),
        ok = 0xFF4ADE80.toInt(),
        warn = 0xFFFBBF24.toInt(),
        replyBody = 0xFFCDE9D8.toInt(),
        userLabel = 0xFFBDB4FF.toInt(),
        bannerBg = 0xFF1A1730.toInt(),
        bannerFg = 0xFFC9C2FF.toInt(),
        isDark = true,
    )

    /** 浅色：同一套紫强调色，换成浅底深字 */
    val LIGHT = Palette(
        bgApp = 0xFFF5F6FA.toInt(),
        bgSidebar = 0xFFFFFFFF.toInt(),
        bgCard = 0xFFFFFFFF.toInt(),
        bgInput = 0xFFF0F1F6.toInt(),
        bgElevated = 0xFFE9EAF2.toInt(),
        border = 0xFFD9DBE5.toInt(),
        accent = 0xFF5B4BE0.toInt(),
        accentDeep = 0xFF4A3BC7.toInt(),
        text = 0xFF1A1D26.toInt(),
        textDim = 0xFF5B6272.toInt(),
        textFaint = 0xFF9AA0AE.toInt(),
        ok = 0xFF16A34A.toInt(),
        warn = 0xFFB45309.toInt(),
        replyBody = 0xFF1F4D36.toInt(),
        userLabel = 0xFF5B4BE0.toInt(),
        bannerBg = 0xFFEEECFF.toInt(),
        bannerFg = 0xFF4A3BC7.toInt(),
        isDark = false,
    )

    /** 可选背景色（深色 / 浅色各一组），用户也可以自定义 */
    val DARK_BG_PRESETS = listOf(
        "0B0D12", "101014", "0D1117", "12100E", "0F1412", "141018",
    )
    val LIGHT_BG_PRESETS = listOf(
        "F5F6FA", "FFFFFF", "F6F3EE", "F0F6F3", "F4F1F8", "EEF2F7",
    )

    /** 根据模式与自定义背景色得到配色 */
    fun resolve(mode: String, systemDark: Boolean, customBg: String?): Palette {
        val useDark = when (mode) {
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
            else -> systemDark
        }
        val base = if (useDark) DARK else LIGHT
        if (customBg.isNullOrBlank()) return base
        val bg = try {
            Color.parseColor("#$customBg")
        } catch (e: Exception) {
            return base
        }
        return recolor(base, bg)
    }

    /** 用自定义背景色重新推导一套配色（保持对比度） */
    private fun recolor(base: Palette, bg: Int): Palette {
        fun isDark(c: Int) = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) < 128
        val darkBg = isDark(bg)
        if (darkBg == base.isDark && bg == base.bgApp) return base
        fun mix(a: Int, b: Int, t: Float): Int = Color.rgb(
            (Color.red(a) * (1 - t) + Color.red(b) * t).toInt(),
            (Color.green(a) * (1 - t) + Color.green(b) * t).toInt(),
            (Color.blue(a) * (1 - t) + Color.blue(b) * t).toInt(),
        )
        val toward = if (darkBg) Color.WHITE else Color.BLACK
        val panel = mix(bg, toward, if (darkBg) 0.04f else 0.0f)
        val card = mix(bg, toward, if (darkBg) 0.07f else 0.0f)
        val input = mix(bg, toward, if (darkBg) 0.05f else 0.03f)
        val elevated = mix(bg, toward, if (darkBg) 0.10f else 0.06f)
        val border = mix(bg, toward, if (darkBg) 0.16f else 0.12f)
        val theme = if (darkBg) DARK else LIGHT
        return base.copy(
            bgApp = bg,
            bgSidebar = panel,
            bgCard = card,
            bgInput = input,
            bgElevated = elevated,
            border = border,
            text = theme.text,
            textDim = theme.textDim,
            textFaint = theme.textFaint,
        )
    }
}

/** 外观相关的持久化设置 */
class Appearance(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("deepthink_appearance", Context.MODE_PRIVATE)

    var themeMode: String
        get() = prefs.getString(K_MODE, ThemeMode.SYSTEM) ?: ThemeMode.SYSTEM
        set(v) = prefs.edit().putString(K_MODE, v).apply()

    var textScale: String
        get() = prefs.getString(K_SCALE, TextScale.NORMAL) ?: TextScale.NORMAL
        set(v) = prefs.edit().putString(K_SCALE, v).apply()

    /** 背景图模糊度 0~100 */
    var backgroundBlur: Int
        get() = prefs.getInt(K_BLUR, 40)
        set(v) = prefs.edit().putInt(K_BLUR, v.coerceIn(0, 100)).apply()

    /** 背景图不透明度 0~100（0 = 不可见，100 = 原图） */
    var backgroundAlpha: Int
        get() = prefs.getInt(K_ALPHA, 70)
        set(v) = prefs.edit().putInt(K_ALPHA, v.coerceIn(0, 100)).apply()

    private companion object {
        const val K_MODE = "theme_mode"
        const val K_SCALE = "text_scale"
        const val K_BLUR = "bg_blur"
        const val K_ALPHA = "bg_alpha"
    }
}
