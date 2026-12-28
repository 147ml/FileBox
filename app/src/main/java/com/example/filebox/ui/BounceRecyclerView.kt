package com.example.filebox.ui

import android.content.Context
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.EdgeEffect
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 主文件列表的 RecyclerView：关掉系统 overscroll 拉伸的视觉，改由本类捕获越界量并驱动自写弹性回弹。
 *
 * 为什么不用系统回弹：
 *  - Android 12+ 的 overscroll 拉伸由 EdgeEffect 在 RenderNode 层做（RenderNode.stretch），而液态玻璃
 *    （backdrop）的采样画面是单独录制的 rvLayer：系统拉伸落在「当前画布宿主的 RenderNode」上，
 *    屏幕与玻璃采样两条渲染路径拿不到同一份拉伸，回弹时玻璃里的列表就和屏幕错位。
 *
 * 为什么这样写能「回弹与玻璃两全」：
 *  - overScrollMode 保留非 NEVER，让 RecyclerView 继续把拖动越界与惯性撞边交给 EdgeEffect 回调；
 *    但自定义 EdgeEffect 完全接管回调、不调用 super 的拉伸/光晕逻辑，draw() 恒返回 false，
 *    RenderNode.stretch 不会被启用；
 *  - 越界原始量在 EdgeEffect 回调里捕获，经与 Compose 滚动件同一份 ElasticSpring.rubberBand 阻尼、
 *    同一组弹簧参数（520 / 0.85 / 64dp）解析求解回位；
 *  - 视觉变换（位移 + 以越界边为锚的轻微纵向拉伸）写在 [draw] 里的普通 Canvas 变换上：
 *    屏幕路径由 View 的显示列表调用 draw，玻璃采样路径由 backdropOnDraw 的 rvLayer.record 调用
 *    同一个 draw，读的是同一份越界量与同一帧的同一套公式，所以屏幕与玻璃严格一致、无残留；
 *  - 每帧更新越界量后同时 invalidate 自身与宿主：前者让屏幕显示列表重录，后者驱动 Compose 宿主
 *    重绘、玻璃采样层同帧重录 rvLayer（与滚动时 hostView.invalidate() 同一条同步路径）。
 *  - 反向拖动时先把已拉出的回弹量按 1:1 收回、收完才交给列表滚动；被回弹吸收的位移不进入列表
 *    滚动与速度统计，避免回弹还没收回列表就开滚造成的猛蹿。
 */
internal class BounceRecyclerView(
    context: Context,
    private val onHostInvalidate: () -> Unit,
) : RecyclerView(context) {

    /** 原始越界量（px，带符号）：正 = 顶部下拉，负 = 底部上拉（与手指拖动方向同号）。 */
    private var rawOverscroll = 0f

    /** 回位弹簧状态（解析解，按绝对时间求值） */
    private var settling = false
    private var settleStartNanos = 0L
    private var settleFrom = 0f
    private var settleVelocity = 0f

    /** 松手瞬间把同向速度并入弹簧，不参与 RecyclerView 自身的 fling 判定 */
    private var velocityTracker: VelocityTracker? = null

    /**
     * 反向拖动收回回弹时，把被回弹吸收掉的位移从喂给 RecyclerView 的触摸事件里扣掉：
     * 事件整体平移 touchOffset 后，RecyclerView 算出的增量正好等于剩余位移。
     * 偏移在一次手势内保持（各帧偏移恒定 = 事件增量与手指一致），ACTION_DOWN/UP/CANCEL 归零。
     */
    private var touchOffset = 0f
    private var lastTouchY = 0f
    private var activePointerId = -1

    init {
        // 不能设 OVER_SCROLL_NEVER：该模式下 RecyclerView 完全不再回调 EdgeEffect，越界量就捕获不到。
        // 系统拉伸/光晕由下方自定义 EdgeEffect 屏蔽（draw 恒 false、不调用 super），不靠这个开关。
        overScrollMode = View.OVER_SCROLL_ALWAYS
        edgeEffectFactory = object : RecyclerView.EdgeEffectFactory() {
            override fun createEdgeEffect(view: RecyclerView, direction: Int): EdgeEffect =
                BounceEdgeEffect(direction)
        }
    }

    private fun maxOverscrollPx(): Float =
        // 视觉位移上限：视口高度的 16% 与 64dp 取小（与 Compose 侧同口径），矮窗口不至于把整块列表拉飞
        min(height.coerceAtLeast(0) * 0.16f, ElasticSpring.MAX_OVERSCROLL_DP * resources.displayMetrics.density)

    private fun visualOverscrollPx(): Float =
        ElasticSpring.rubberBand(rawOverscroll, maxOverscrollPx())

    private fun normalizeRaw(value: Float): Float = if (abs(value) < 0.01f) 0f else value

    /**
     * 回弹变换的唯一落点：屏幕显示列表录制与玻璃 rvLayer 录制都调用这里。
     * 与 Compose 侧同一份公式：先位移再以越界边为锚缩放（矩阵 T(visual) * S(pivot)，位移不被缩放放大）；
     * 顶部越界内容下移、锚顶边，底部越界内容上移、锚底边。
     */
    override fun draw(canvas: Canvas) {
        val visual = visualOverscrollPx()
        if (visual == 0f || height <= 0) {
            super.draw(canvas)
            return
        }
        val viewport = height.toFloat()
        val stretch = 1f + abs(visual) / viewport * MAX_STRETCH_RATIO
        val pivotY = if (visual > 0f) 0f else viewport
        val saveCount = canvas.save()
        canvas.translate(0f, visual)
        canvas.scale(1f, stretch, 0f, pivotY)
        super.draw(canvas)
        canvas.restoreToCount(saveCount)
    }

    /** 回弹量变化后同帧通知两条渲染路径：屏幕（自身显示列表）与玻璃（宿主重绘 → 采样重录 rvLayer）。 */
    private fun applyBounce() {
        invalidate()
        onHostInvalidate()
    }

    private fun updateOverscroll(value: Float) {
        val normalized = normalizeRaw(value)
        if (normalized == rawOverscroll) return
        rawOverscroll = normalized
        applyBounce()
    }

    private fun cancelSettle() {
        if (settling) {
            settling = false
            removeCallbacks(settleFrame)
        }
    }

    private fun startSettle(initialVelocityPxPerSec: Float) {
        if (rawOverscroll == 0f) {
            cancelSettle()
            return
        }
        settleFrom = rawOverscroll
        settleVelocity = initialVelocityPxPerSec
        settleStartNanos = System.nanoTime()
        settling = true
        removeCallbacks(settleFrame)
        postOnAnimation(settleFrame)
    }

    private val settleFrame = object : Runnable {
        override fun run() {
            if (!settling) return
            if (!isAttachedToWindow) {
                settling = false
                return
            }
            val elapsed = (System.nanoTime() - settleStartNanos) / 1_000_000_000f
            val state = ElasticSpring.evaluate(settleFrom, settleVelocity, elapsed)
            if (abs(state.position) < ElasticSpring.REST_POSITION_PX &&
                abs(state.velocity) < ElasticSpring.REST_VELOCITY_PX_PER_SEC
            ) {
                settling = false
                rawOverscroll = 0f
                applyBounce()
                return
            }
            rawOverscroll = state.position
            applyBounce()
            postOnAnimation(this)
        }
    }

    /**
     * 只负责捕获 RecyclerView 的越界拖动、松手与惯性撞边回调，不渲染任何系统光晕或拉伸。
     * 上下两个方向的 EdgeEffect 共用同一个 BounceRecyclerView 的越界量（一次只会有一端越界）。
     */
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private inner class BounceEdgeEffect(private val direction: Int) : EdgeEffect(this@BounceRecyclerView.context) {
        private val isTop = direction == RecyclerView.EdgeEffectFactory.DIRECTION_TOP
        private val isVertical = isTop || direction == RecyclerView.EdgeEffectFactory.DIRECTION_BOTTOM

        /** 把 RecyclerView 按视口高度归一化的拖动越界量还原成带符号像素，累加到回弹量。 */
        private fun pull(deltaDistance: Float) {
            if (!isVertical || deltaDistance == 0f || height <= 0) return
            val deltaPx = deltaDistance * height
            // 顶部越界向正方向累积、底部越界向负方向累积；反方向的 delta 只会把已有回弹往回收，不会翻到另一端
            val next = if (isTop) {
                if (rawOverscroll < 0f) return
                if (deltaPx < 0f && rawOverscroll == 0f) return
                (rawOverscroll + deltaPx).coerceAtLeast(0f)
            } else {
                if (rawOverscroll > 0f) return
                if (deltaPx < 0f && rawOverscroll == 0f) return
                (rawOverscroll - deltaPx).coerceAtMost(0f)
            }
            val normalized = normalizeRaw(next)
            if (normalized == rawOverscroll) return
            // 手指重新接管：终止尚未结束的回位弹簧，避免弹簧与拖动同时改位移造成抖动
            cancelSettle()
            updateOverscroll(normalized)
        }

        override fun onPull(deltaDistance: Float) = pull(deltaDistance)

        override fun onPull(deltaDistance: Float, displacement: Float) = pull(deltaDistance)

        override fun onPullDistance(deltaDistance: Float, displacement: Float): Float {
            pull(deltaDistance)
            return deltaDistance
        }

        override fun onRelease() {
            // 松手回位：触摸抬起、取消、反向滚动都会走到这里；已有弹簧在跑时不重启
            if (rawOverscroll != 0f && !settling) startSettle(0f)
        }

        override fun onAbsorb(velocity: Int) {
            if (!isVertical || velocity <= 0) return
            absorbFromFling(velocity.toFloat(), isTop)
        }

        /** 不画系统光晕/拉伸（返回 false 也不会让 RecyclerView 持续 postInvalidateOnAnimation）。 */
        override fun draw(canvas: Canvas): Boolean = false

        /**
         * 必须按边判断「这条边是否还在越界」：RecyclerView 在 [considerReleasingGlowsOnScroll]
         * 里也会拿这个值与滚动方向判断要不要松手回位；若两边共用全局状态，顶部越界时另一端的
         * EdgeEffect 会被误判为未结束，反向判定会把回位弹簧提前拉起来造成拖动中抖动。
         */
        override fun isFinished(): Boolean = when {
            !isVertical -> true
            isTop -> rawOverscroll <= 0f
            else -> rawOverscroll >= 0f
        }

        override fun finish() {
            cancelSettle()
            rawOverscroll = 0f
            applyBounce()
        }
    }

    /**
     * 惯性滑到边界：RecyclerView 在 fling 撞边时通过 EdgeEffect.onAbsorb 把剩余速度交过来。
     * 把剩余速度按单帧位移折算成一个有上限的初始越界量（避免撞边硬停），并把同向速度并入弹簧初速，
     * 之后由解析弹簧自然回位；换算口径与原生滚动容器自写弹性回弹一致。
     */
    private fun absorbFromFling(velocityPxPerSec: Float, top: Boolean) {
        if (velocityPxPerSec <= 0f || height <= 0) return
        val maxImpulsePx = height * MAX_FLING_IMPULSE_RATIO
        val impulsePx = (velocityPxPerSec * FLING_FRAME_SECONDS)
            .coerceAtMost(maxImpulsePx) * FLING_OVERSCROLL_FACTOR
        cancelSettle()
        // 极短列表上，一端回弹还没结束、惯性已经滑到另一端：清掉反向残留再从这一端起弹，避免两端叠加
        if (rawOverscroll != 0f && (rawOverscroll > 0f) != top) rawOverscroll = 0f
        rawOverscroll = normalizeRaw(if (top) rawOverscroll + impulsePx else rawOverscroll - impulsePx)
        startSettle(if (top) velocityPxPerSec else -velocityPxPerSec)
        applyBounce()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 手指按下立即接管回弹：停掉回位弹簧、保留当前位移，等待继续拖或松手再回位
                cancelSettle()
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
                touchOffset = 0f
                activePointerId = ev.getPointerId(0)
                lastTouchY = ev.y
                return super.dispatchTouchEvent(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker?.addMovement(ev)
                val pointerIndex = ev.findPointerIndex(activePointerId)
                val y = if (pointerIndex >= 0) ev.getY(pointerIndex) else ev.y
                val dy = lastTouchY - y // 与 RecyclerView 滚动增量同号：手指上移为正
                lastTouchY = y
                if (rawOverscroll != 0f) {
                    // 反向拖动先把已经拉出的回弹量按 1:1 收回，收完才把剩余位移交给列表滚动（跟手、不跳）
                    val absorbed = when {
                        rawOverscroll > 0f && dy > 0f -> min(dy, rawOverscroll)
                        rawOverscroll < 0f && dy < 0f -> max(dy, rawOverscroll)
                        else -> 0f
                    }
                    if (absorbed != 0f) {
                        cancelSettle()
                        touchOffset += absorbed
                        updateOverscroll(rawOverscroll - absorbed)
                    }
                }
                return dispatchShifted(ev)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                velocityTracker?.addMovement(ev)
                return dispatchShifted(ev)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                velocityTracker?.addMovement(ev)
                val upIndex = ev.actionIndex
                if (ev.getPointerId(upIndex) == activePointerId) {
                    // 主指针抬起：切到剩下的手指并以其当前位置为新基准，避免下一帧 dy 跳变误改回弹量
                    val newIndex = if (upIndex == 0) 1 else 0
                    if (newIndex < ev.pointerCount) {
                        activePointerId = ev.getPointerId(newIndex)
                        lastTouchY = ev.getY(newIndex)
                    }
                }
                return dispatchShifted(ev)
            }
            MotionEvent.ACTION_UP -> {
                velocityTracker?.addMovement(ev)
                val yVelocity = velocityTracker?.let { tracker ->
                    tracker.computeCurrentVelocity(1000)
                    if (activePointerId != -1) tracker.getYVelocity(activePointerId) else tracker.yVelocity
                } ?: 0f
                val handled = dispatchShifted(ev)
                // 松手时仍在越界：速度还朝越界方向推就并入弹簧初速（先顺势再拉回），反向速度交给列表正常 fling
                if (rawOverscroll != 0f) {
                    val sameDirection = (rawOverscroll > 0f && yVelocity > 0f) ||
                        (rawOverscroll < 0f && yVelocity < 0f)
                    if (sameDirection) startSettle(yVelocity)
                    else if (!settling) startSettle(0f)
                }
                touchOffset = 0f
                activePointerId = -1
                velocityTracker?.recycle()
                velocityTracker = null
                return handled
            }
            MotionEvent.ACTION_CANCEL -> {
                val handled = dispatchShifted(ev)
                if (rawOverscroll != 0f && !settling) startSettle(0f)
                touchOffset = 0f
                activePointerId = -1
                velocityTracker?.recycle()
                velocityTracker = null
                return handled
            }
            else -> return dispatchShifted(ev)
        }
    }

    /** 把当前触摸事件按 [touchOffset] 平移后再交给 RecyclerView（偏移为 0 时原样透传）。 */
    private fun dispatchShifted(ev: MotionEvent): Boolean {
        if (touchOffset == 0f) return super.dispatchTouchEvent(ev)
        val shifted = MotionEvent.obtain(ev)
        shifted.offsetLocation(0f, touchOffset)
        return try {
            super.dispatchTouchEvent(shifted)
        } finally {
            shifted.recycle()
        }
    }

    override fun onDetachedFromWindow() {
        cancelSettle()
        velocityTracker?.recycle()
        velocityTracker = null
        touchOffset = 0f
        activePointerId = -1
        if (rawOverscroll != 0f) {
            rawOverscroll = 0f
            applyBounce()
        }
        super.onDetachedFromWindow()
    }

    private companion object {
        /** 纵向拉伸比例（与 Compose 侧同一公式）：常规屏 64dp 封顶时约 4~5%，矮屏按 16% 高度封顶时不超过 8% */
        const val MAX_STRETCH_RATIO = 0.5f

        /** 惯性撞边时把剩余速度折算成越界量：按 60fps 单帧位移估算再乘吸收系数 */
        const val FLING_FRAME_SECONDS = 1f / 60f
        const val FLING_OVERSCROLL_FACTOR = 0.8f

        /** 单次惯性冲量上限占视口高度的比例，避免极快甩动把列表一下拉飞 */
        const val MAX_FLING_IMPULSE_RATIO = 0.30f
    }
}
