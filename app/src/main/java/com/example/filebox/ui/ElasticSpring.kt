package com.example.filebox.ui

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 自写弹性回弹共用的弹簧运动学与橡皮筋阻尼（Compose 滚动件与主文件列表 RecyclerView 共用同一份口径）。
 *
 * 为什么用解析解而不是逐帧积分：
 *  - 位移与速度只由经过时间决定，不受帧率/掉帧影响；屏幕与玻璃采样层在同一帧读到的位移严格一致，
 *    不会因为两边各推一次弹簧而越差越多；
 *  - 阻尼比 0.85 略欠阻尼（过冲不到 1%），松手后快速单调回位，肉眼看不到来回抖动；
 *  - 两条滚动线共用同一套弹簧参数与最大位移上限，不会一处硬一处软（滚动容器另按视口 16% 适配矮屏）。
 */
internal object ElasticSpring {
    /** 弹簧刚度（1/s²）：约 0.25~0.35 秒回到静止，跟手又不拖沓 */
    const val STIFFNESS = 520f

    /** 阻尼比：略欠阻尼，带一点弹性但不震荡 */
    const val DAMPING_RATIO = 0.85f

    /** 最大视觉回弹位移/拉伸量（dp，按 1x 基准，实际按屏幕密度换算为 px） */
    const val MAX_OVERSCROLL_DP = 64f

    /** 判定回位结束的阈值（px 与 px/s），避免无限逼近 0 的小数抖动 */
    const val REST_POSITION_PX = 0.5f
    const val REST_VELOCITY_PX_PER_SEC = 24f

    data class State(val position: Float, val velocity: Float)

    /**
     * 欠阻尼弹簧解析解：给定初始位移 [initial]（px）与初始速度 [initialVelocity]（px/s），
     * 返回经过 [seconds] 秒后的位移与速度。
     */
    fun evaluate(initial: Float, initialVelocity: Float, seconds: Float): State {
        val omega0 = sqrt(STIFFNESS)
        val zeta = DAMPING_RATIO
        val omegaD = omega0 * sqrt(1f - zeta * zeta)
        val lambda = zeta * omega0
        val decay = exp(-lambda * seconds)
        val a = initial
        val b = (initialVelocity + lambda * initial) / omegaD
        val angle = omegaD * seconds
        val cosAngle = cos(angle)
        val sinAngle = sin(angle)
        val position = decay * (a * cosAngle + b * sinAngle)
        val velocity = decay * ((-lambda * a + omegaD * b) * cosAngle - (lambda * b + omegaD * a) * sinAngle)
        return State(position, velocity)
    }

    /**
     * 橡皮筋阻尼：把手指拖动产生的原始越界量 [raw]（px，带符号）映射成上限为 [max] 的实际位移。
     * 原点斜率为 1（刚越界时完全跟手），越界越多阻力越大，最终平滑趋近 max 而不硬顶。
     */
    fun rubberBand(raw: Float, max: Float): Float {
        if (raw == 0f || max <= 0f) return 0f
        val magnitude = abs(raw)
        val damped = max * magnitude / (max + magnitude)
        return if (raw < 0f) -damped else damped
    }
}
