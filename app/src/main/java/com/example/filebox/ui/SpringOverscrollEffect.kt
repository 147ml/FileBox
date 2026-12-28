package com.example.filebox.ui

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.min

/**
 * Compose 滚动容器的自写弹性回弹（替代 Android 12+ 的系统 overscroll 拉伸）。
 *
 * 为什么不用系统回弹：
 *  - Android 12+ 的 overscroll 拉伸由 EdgeEffect 在 RenderNode 层做（RenderNode.stretch），而液态玻璃
 *    （backdrop）的采样画面是另外录制的 GraphicsLayer，两条渲染路径不共享拉伸状态；
 *  - 结果是回弹期间玻璃采样不到拉伸，采样层里的画面与屏幕上的内容错位。
 *
 * 为什么这样写能「回弹与玻璃两全」：
 *  - OverscrollEffect.node 由滚动容器挂在自身，位于 layerBackdrop 捕获层内部；
 *  - 这里只做普通 Canvas 变换（位移 + 以越界边为锚的轻微拉伸），屏幕绘制与玻璃采样层录制的是
 *    同一份内容、同一份变换，玻璃里看到的回弹与屏幕严格同步；
 *  - 全程不碰 RenderNode.stretch，不会污染采样层；越界量用饱和橡皮筋阻尼，松手用解析弹簧回位；
 *  - 纵向与横向用同一套公式与参数：根部统一的 overscroll 工厂同样会覆盖横向滚动容器，
 *    横向同样保留跟手的阻尼回弹，不退化成「到边硬停」。
 */
class SpringOverscrollEffect : OverscrollEffect {

    /**
     * 原始越界量（px，带符号），与 Compose OverscrollEffect 的 delta 方向一致
     * （applyToScroll 的 delta 就是手指拖动方向）：
     * y 正 = 顶部下拉越界、负 = 底部上拉越界；x 正 = 左端右拉越界、负 = 右端左拉越界。
     */
    private var rawOverscrollX by mutableFloatStateOf(0f)
    private var rawOverscrollY by mutableFloatStateOf(0f)

    /** 回位动画的代次：手指重新接管或弹跳重置时自增，旧动画读到不匹配立即退出 */
    private var settleGeneration = 0

    private val effectNode = object : Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() {
            val rawX = rawOverscrollX
            val rawY = rawOverscrollY
            if (rawX == 0f && rawY == 0f) {
                drawContent()
                return
            }
            val canvas = drawContext.canvas
            canvas.save()
            if (rawY != 0f) {
                // 视觉位移上限：屏幕高度的 16% 与 64dp 取小，小屏不至于把整页拉飞，大屏保持克制的回弹量
                val maxVisualPx = min(size.height * 0.16f, ElasticSpring.MAX_OVERSCROLL_DP.dp.toPx())
                if (maxVisualPx > 0f) {
                    val visual = ElasticSpring.rubberBand(rawY, maxVisualPx)
                    val stretch = 1f + abs(visual) / size.height.coerceAtLeast(1f) * MAX_STRETCH_RATIO
                    // 顶部越界（visual > 0）内容下移、以顶边为缩放锚点；底部越界（visual < 0）内容上移、以底边为锚点
                    val pivotY = if (visual > 0f) 0f else size.height
                    // 先位移再缩放：矩阵为 T(visual) * S(pivot)，位移本身不会被缩放放大
                    drawContext.transform.translate(0f, visual)
                    drawContext.transform.scale(1f, stretch, Offset(0f, pivotY))
                }
            }
            if (rawX != 0f) {
                val maxVisualPx = min(size.width * 0.16f, ElasticSpring.MAX_OVERSCROLL_DP.dp.toPx())
                if (maxVisualPx > 0f) {
                    val visual = ElasticSpring.rubberBand(rawX, maxVisualPx)
                    val stretch = 1f + abs(visual) / size.width.coerceAtLeast(1f) * MAX_STRETCH_RATIO
                    // 左端越界（visual > 0）内容右移、以左边为锚点；右端越界（visual < 0）内容左移、以右边为锚点
                    val pivotX = if (visual > 0f) 0f else size.width
                    drawContext.transform.translate(visual, 0f)
                    drawContext.transform.scale(stretch, 1f, Offset(pivotX, 0f))
                }
            }
            drawContent()
            canvas.restore()
        }

        override fun onDetach() {
            // 节点离开组合（例如列表被筛成空）时结束残留状态，避免旧回弹量在重新挂载时突然生效
            rawOverscrollX = 0f
            rawOverscrollY = 0f
            settleGeneration++
        }
    }

    override val node: DelegatableNode get() = effectNode

    override val isInProgress: Boolean get() = rawOverscrollX != 0f || rawOverscrollY != 0f

    override fun applyToScroll(
        delta: Offset,
        source: NestedScrollSource,
        performScroll: (Offset) -> Offset
    ): Offset {
        // 还挂在树上之前不产生回弹，原样透传滚动
        if ((delta.x == 0f && delta.y == 0f) || !effectNode.isAttached) return performScroll(delta)
        val isUserInput = source == NestedScrollSource.UserInput
        if (isUserInput) {
            // 手指重新接管：终止尚未结束的回位弹簧，避免弹簧与拖动同时改位移造成抖动
            settleGeneration++
        }

        var remainingX = delta.x
        var remainingY = delta.y
        var consumedByOverscrollX = 0f
        var consumedByOverscrollY = 0f
        // 反向滚动时先把已经拉出的回弹量沿原路收回去，收完才让列表正常滚动（跟手、不跳）；
        // 惯性滚动（SideEffect）用 4 倍速率快速回缩，避免反向 fling 期间整段回弹挂住不回收
        val unwindRate = if (isUserInput) 1f else DESTRETCH_MULTIPLIER

        val currentX = rawOverscrollX
        if (currentX > 0f && remainingX < 0f) {
            val unwind = min(-remainingX, currentX / unwindRate)
            setOverscrollX(currentX - unwind * unwindRate)
            remainingX += unwind
            consumedByOverscrollX -= unwind
        } else if (currentX < 0f && remainingX > 0f) {
            val unwind = min(remainingX, -currentX / unwindRate)
            setOverscrollX(currentX + unwind * unwindRate)
            remainingX -= unwind
            consumedByOverscrollX += unwind
        }

        val currentY = rawOverscrollY
        if (currentY > 0f && remainingY < 0f) {
            val unwind = min(-remainingY, currentY / unwindRate)
            setOverscrollY(currentY - unwind * unwindRate)
            remainingY += unwind
            consumedByOverscrollY -= unwind
        } else if (currentY < 0f && remainingY > 0f) {
            val unwind = min(remainingY, -currentY / unwindRate)
            setOverscrollY(currentY + unwind * unwindRate)
            remainingY -= unwind
            consumedByOverscrollY += unwind
        }
        if (remainingX == 0f && remainingY == 0f) {
            return Offset(consumedByOverscrollX, consumedByOverscrollY)
        }

        val consumedByScroll = performScroll(Offset(remainingX, remainingY))
        val leftoverX = remainingX - consumedByScroll.x
        val leftoverY = remainingY - consumedByScroll.y
        // 在边界继续往越界方向滚：拖动的剩余量全部转成回弹量（1:1）；
        // 惯性滚动（SideEffect）只吸收一小部分，避免撞边硬停
        val absorbFactor = if (isUserInput) 1f else FLING_OVERSCROLL_FACTOR
        if (leftoverX != 0f) setOverscrollX(rawOverscrollX + leftoverX * absorbFactor)
        if (leftoverY != 0f) setOverscrollY(rawOverscrollY + leftoverY * absorbFactor)
        return Offset(
            consumedByScroll.x + consumedByOverscrollX,
            consumedByScroll.y + consumedByOverscrollY
        )
    }

    override suspend fun applyToFling(
        velocity: Velocity,
        performFling: suspend (Velocity) -> Velocity
    ) {
        var flingVelocity = velocity
        var settleVelocityX = 0f
        var settleVelocityY = 0f
        val currentX = rawOverscrollX
        val currentY = rawOverscrollY
        // 松手时速度还朝当前越界方向（与 raw 同号）：把速度交给回位弹簧（先顺势再拉回），
        // 不再交给列表做无效 fling
        if (currentX > 0f && velocity.x > 0f) {
            settleVelocityX = velocity.x
            flingVelocity = Velocity(0f, flingVelocity.y)
        } else if (currentX < 0f && velocity.x < 0f) {
            settleVelocityX = velocity.x
            flingVelocity = Velocity(0f, flingVelocity.y)
        }
        if (currentY > 0f && velocity.y > 0f) {
            settleVelocityY = velocity.y
            flingVelocity = Velocity(flingVelocity.x, 0f)
        } else if (currentY < 0f && velocity.y < 0f) {
            settleVelocityY = velocity.y
            flingVelocity = Velocity(flingVelocity.x, 0f)
        }

        val consumedVelocity = try {
            performFling(flingVelocity)
        } catch (e: CancellationException) {
            // 新拖动会通过 applyToScroll 接管；若节点已经离开组合，清掉残留避免下次挂载带着旧位移
            if (!effectNode.isAttached) {
                rawOverscrollX = 0f
                rawOverscrollY = 0f
            }
            throw e
        }
        if (rawOverscrollX != 0f || rawOverscrollY != 0f) {
            // performFling 返回已消费速度，剩余速度 = 传入速度 - 已消费速度；
            // 惯性撞边留下的回弹量若还有同向剩余速度，一并并入弹簧初速
            val leftoverX = flingVelocity.x - consumedVelocity.x
            val leftoverY = flingVelocity.y - consumedVelocity.y
            val absorbX = when {
                settleVelocityX != 0f -> settleVelocityX
                (rawOverscrollX > 0f && leftoverX > 0f) || (rawOverscrollX < 0f && leftoverX < 0f) -> leftoverX
                else -> 0f
            }
            val absorbY = when {
                settleVelocityY != 0f -> settleVelocityY
                (rawOverscrollY > 0f && leftoverY > 0f) || (rawOverscrollY < 0f && leftoverY < 0f) -> leftoverY
                else -> 0f
            }
            animateToRest(absorbX, absorbY)
        }
    }

    /**
     * 用解析弹簧把原始越界量拉回 0；每帧通过 withFrameNanos 拿帧时间，
     * 写入后显式失效绘制节点，屏幕与玻璃采样层同帧更新。
     */
    private suspend fun animateToRest(initialVelocityX: Float, initialVelocityY: Float) {
        val generation = ++settleGeneration
        val startX = rawOverscrollX
        val startY = rawOverscrollY
        if (startX == 0f && startY == 0f && initialVelocityX == 0f && initialVelocityY == 0f) return
        var startNanos = 0L
        withFrameNanos { startNanos = it }
        while (true) {
            val frameNanos = withFrameNanos { it }
            if (generation != settleGeneration) return
            val elapsed = (frameNanos - startNanos) / 1_000_000_000f
            val stateX = ElasticSpring.evaluate(startX, initialVelocityX, elapsed)
            val stateY = ElasticSpring.evaluate(startY, initialVelocityY, elapsed)
            val restX = abs(stateX.position) < ElasticSpring.REST_POSITION_PX &&
                abs(stateX.velocity) < ElasticSpring.REST_VELOCITY_PX_PER_SEC
            val restY = abs(stateY.position) < ElasticSpring.REST_POSITION_PX &&
                abs(stateY.velocity) < ElasticSpring.REST_VELOCITY_PX_PER_SEC
            if (restX && restY) {
                setOverscroll(0f, 0f)
                return
            }
            setOverscroll(if (restX) 0f else stateX.position, if (restY) 0f else stateY.position)
        }
    }

    /**
     * 写入回弹量并显式请求绘制节点重绘（不依赖绘制期状态读取是否被快照观察捕获）。
     * 屏幕与玻璃采样层都挂在同一绘制节点下，重绘一次两边同帧拿到同一份位移。
     */
    private fun setOverscroll(valueX: Float, valueY: Float) {
        val normalizedX = if (abs(valueX) < 0.01f) 0f else valueX
        val normalizedY = if (abs(valueY) < 0.01f) 0f else valueY
        if (normalizedX == rawOverscrollX && normalizedY == rawOverscrollY) return
        rawOverscrollX = normalizedX
        rawOverscrollY = normalizedY
        if (effectNode.isAttached) effectNode.invalidateDraw()
    }

    private fun setOverscrollX(value: Float) = setOverscroll(value, rawOverscrollY)

    private fun setOverscrollY(value: Float) = setOverscroll(rawOverscrollX, value)

    private companion object {
        /** 拉伸比例：常规屏 64dp 封顶时拉长约 4~5%，矮屏按视口 16% 封顶时不超过 8%，有弹性但不夸张 */
        const val MAX_STRETCH_RATIO = 0.5f

        /** 惯性滑到边界时，把越界量的一小部分转成回弹（避免撞边硬停） */
        const val FLING_OVERSCROLL_FACTOR = 0.35f

        /** 惯性滚动反向时回弹量的回收倍率（与系统 stretch 的 fling destretch 口径一致） */
        const val DESTRETCH_MULTIPLIER = 4f
    }
}

/**
 * Compose 根部 LocalOverscrollFactory 用的工厂：每个滚动容器（LazyColumn / verticalScroll /
 * horizontalScroll 等）各创建一份独立的 [SpringOverscrollEffect]，回弹量互不串扰。
 * 相等按实例身份（与普通对象一致），根部固定提供 [Instance] 这一个单例，
 * 保证 rememberOverscrollEffect 在重组之间复用同一个效果实例。
 */
class SpringOverscrollFactory : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect = SpringOverscrollEffect()

    override fun hashCode(): Int = System.identityHashCode(this)

    override fun equals(other: Any?): Boolean = this === other

    companion object {
        val Instance: SpringOverscrollFactory = SpringOverscrollFactory()
    }
}
