package bao.omk.ui.theme

import android.graphics.Color as AndroidColor
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.min

/**
 * 关闭「壁纸取色」后，用种子色生成一套配色。
 *
 * 只替换强调色（primary / secondary / tertiary 及其容器），背景与正文仍沿用默认方案——
 * 自己重算整套色调容易把对比度做坏，换强调色已经足够让界面"变个颜色"。
 */
fun colorSchemeFromSeed(seed: Color, dark: Boolean): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()

    val hsv = FloatArray(3)
    AndroidColor.colorToHSV(seed.toArgb(), hsv)
    val hue = hsv[0]
    val sat = hsv[1]

    fun tone(value: Float, saturation: Float = sat): Color {
        val arr = floatArrayOf(hue, saturation.coerceIn(0f, 1f), value.coerceIn(0f, 1f))
        return Color(AndroidColor.HSVToColor(arr))
    }

    fun shift(degrees: Float, value: Float, saturation: Float = sat * 0.8f): Color {
        val arr = floatArrayOf(
            (hue + degrees + 360f) % 360f,
            saturation.coerceIn(0f, 1f),
            value.coerceIn(0f, 1f),
        )
        return Color(AndroidColor.HSVToColor(arr))
    }

    return if (dark) {
        base.copy(
            primary = tone(0.78f, min(sat, 0.45f)),
            onPrimary = Color(0xFF1A1B1F),
            primaryContainer = tone(0.28f, min(sat, 0.50f)),
            onPrimaryContainer = tone(0.92f, min(sat, 0.35f)),
            secondary = shift(-20f, 0.74f, 0.22f),
            secondaryContainer = shift(-20f, 0.26f, 0.30f),
            onSecondaryContainer = shift(-20f, 0.90f, 0.20f),
            tertiary = shift(48f, 0.76f, 0.26f),
            tertiaryContainer = shift(48f, 0.26f, 0.30f),
            onTertiaryContainer = shift(48f, 0.90f, 0.22f),
        )
    } else {
        base.copy(
            primary = tone(0.40f, min(sat, 0.85f)),
            onPrimary = Color.White,
            primaryContainer = tone(0.90f, min(sat, 0.60f)),
            onPrimaryContainer = tone(0.20f, min(sat, 0.70f)),
            secondary = shift(-20f, 0.36f, 0.38f),
            secondaryContainer = shift(-20f, 0.88f, 0.45f),
            onSecondaryContainer = shift(-20f, 0.20f, 0.45f),
            tertiary = shift(48f, 0.38f, 0.42f),
            tertiaryContainer = shift(48f, 0.88f, 0.50f),
            onTertiaryContainer = shift(48f, 0.20f, 0.50f),
        )
    }
}
