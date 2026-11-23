package bao.omk.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 全局动画时长（毫秒），由「设置 → 应用设置 → 动画速度」决定。
 *
 * 约定：**所有手写动画都从这里取时长**，不要再写死 200/300 这类常数，
 * 也不要各自 define 一套 spec —— 否则改了设置项，仍会有一半动画不跟着变。
 */
val LocalMotionMillis = staticCompositionLocalOf { 240 }

/**
 * 统一缓动曲线：Material 标准的进出曲线。
 *
 * 用泛型是因为不同动画要求的 spec 类型不一样：
 * 位移要 `FiniteAnimationSpec<IntOffset>`、展开要 `<IntSize>`、淡入淡出要 `<Float>`。
 */
fun <T> motionTween(millis: Int): FiniteAnimationSpec<T> =
    tween(durationMillis = millis, easing = FastOutSlowInEasing)
