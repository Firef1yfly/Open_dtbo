package com.firefly.opendtbo

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.unit.IntOffset
import top.yukonga.miuix.kmp.anim.folmeSpring
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 页面切换动效，复刻 miuix 官方导航手感（miuix-nav `NavTransitions.MiuixDefault` + 官方示例
 * MainPager 的 `PagerNavigationSpringSpec`，参数均取自 miuix 源码）。
 *
 * 关键：进入页必须有不透明背景（各页外层 Box 用 surface 铺底），否则旧页会透过新页
 * 显示出来，看起来像两页重叠。因此这里不做淡入淡出，只做位移。
 *
 * 四种切换：
 * - [Kind.Push]：打开二级页——新页从尾侧整幅滑入，旧页向首侧视差退 1/4 宽（covered）；
 * - [Kind.Pop]：返回——旧页向尾侧整幅滑出，新页从 1/4 宽视差位置滑回原位；
 * - [Kind.PagerForward] / [Kind.PagerBackward]：底部 Tab 平级切换——两页整幅反向滑动。
 *
 * 弹簧与官方分页同一根：stiffness 322.2、临界阻尼（无回弹）。RTL 自动镜像。
 */
object PageTransitions {

    enum class Kind { Push, Pop, PagerForward, PagerBackward }

    /** 官方分页弹簧参数（miuix PagerGestureUtils.kt: PagerNavigationSpringSpec）。 */
    private const val RESPONSE = 0.35f // response 0.35 ↔ stiffness 322.2（官方弹簧等价换算）
    private val DAMPING_RATIO = 32.31f / (2f * sqrt(322.2f)) // 临界阻尼，无回弹

    /** 离开页视差位移比例（官方 MiuixDefault：covered 页滑 1/4 宽）。 */
    private const val COVER_PARALLAX = 0.25f

    /**
     * 页面切换弹簧：与官方分页同一根弹簧（folmeSpring 即 Miuix 官方弹簧工厂）。
     * 不同动画值类型（IntOffset 位移 / Float 透明度）的 spec 绝不能强转复用，
     * 否则运行时 spring.vectorize 阶段 ClassCastException 闪退。
     */
    private fun offsetSpring(): SpringSpec<IntOffset> =
        folmeSpring(
            damping = DAMPING_RATIO,
            response = RESPONSE,
            visibilityThreshold = IntOffset(1, 1),
        )

    /** 根据 (initial, target) 决定切换类型。 */
    fun <T> spec(
        kind: (initial: T, target: T) -> Kind,
    ): AnimatedContentTransitionScope<T>.() -> ContentTransform =
        {
            transformFor(kind(initialState, targetState))
        }

    private fun transformFor(kind: Kind): ContentTransform {
        val slide = offsetSpring()
        return when (kind) {
            Kind.Push -> slideInHorizontally(slide) { fullWidth -> fullWidth } togetherWith
                slideOutHorizontally(slide) { fullWidth ->
                    -(fullWidth * COVER_PARALLAX).roundToInt()
                }
            Kind.Pop -> slideInHorizontally(slide) { fullWidth ->
                -(fullWidth * COVER_PARALLAX).roundToInt()
            } togetherWith
                slideOutHorizontally(slide) { fullWidth -> fullWidth }
            Kind.PagerForward -> slideInHorizontally(slide) { fullWidth -> fullWidth } togetherWith
                slideOutHorizontally(slide) { fullWidth -> -fullWidth }
            Kind.PagerBackward -> slideInHorizontally(slide) { fullWidth -> -fullWidth } togetherWith
                slideOutHorizontally(slide) { fullWidth -> fullWidth }
        }
    }
}
