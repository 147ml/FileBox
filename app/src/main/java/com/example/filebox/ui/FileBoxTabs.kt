package com.example.filebox.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.filebox.R
import com.kyant.backdrop.Backdrop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 多标签页（v1.37.0）：浏览器式标签条 + 包围盒。
 *
 * 结构（自下而上）：
 *  1. [ChromeBackground]：外层底色（比页面渐变深一档），铺满全屏；
 *  2. [TabBoxShadowLayer]：包围盒 + 活动标签轮廓的柔和投影（画在盒子下面，内侧被盒内容盖住）；
 *  3. 包围盒（FileBoxApp 里裁圆角的容器，里面是现有玻璃界面，一帧没动）；
 *  4. [TabBoxFillLayer]：盒子描边 / 内白边 + 活动标签实底（压住它脚下那段盒沿）；
 *  5. [TabStrip]：标签文字 + 「＋」（普通 Compose 元素，颜色 / 透明度过渡随便用）；
 *  6. [TabBoxStrokeLayer]：活动标签的内外描边 + 非活动标签之间的分隔线；
 *  7. [TabCloseMenuLayer]：长按标签弹出的关闭菜单（同窗玻璃卡，压在一切之上）。
 *
 * 活动标签的实底**不是玻璃件**：它和盒内页面渐变共用同一坐标系（[pageGradientColors] +
 * 盒子左上角为起点），所以两者在盒沿处严丝合缝，标签看起来是「长」进盒子里的。
 * 玻璃件只在包围盒里面，采样层也在盒里——「玻璃不进采样层」的铁律不变。
 */
internal object TabBoxSpec {
    /** 状态栏下沿到标签顶（2026-12-27：8 → 4dp，标签更贴屏幕顶部）。 */
    val StripTopPad = 4.dp
    val TabHeight = 36.dp
    val TabRadius = 12.dp
    /** 活动标签落到盒沿的小内凹圆角。 */
    val TabFoot = 8.dp
    val TabGap = 3.dp
    /** 标签内容左右内边距（单侧）。 */
    val TabPadH = 8.dp
    /** 内容目标宽在「完整标题 + 内边距」之外再留的余量。 */
    val TabContentGuard = 2.dp
    /** 标签文字宽度淡入淡出区间（窄于 FadeFrom 全透明，宽于 FadeFrom+FadeSpan 全亮）。 */
    val TabFadeFrom = 24.dp
    val TabFadeSpan = 24.dp
    val BoxMargin = 4.dp
    /** 标签内容区左沿 = 盒子边距 + 左脚：活动标签的左脚正好落在盒沿左端。 */
    val TabsLeft = BoxMargin + TabFoot
    /** 标签内容区右沿到「＋」的间距。 */
    val TabsEndGap = 16.dp
    val PlusSize = 32.dp
    val PlusEndMargin = 4.dp
    /** 包围盒圆角（四角统一）：按窗口短边线性自适应，基准 22dp@384dp（22/384 ≈ 5.73%）。 */
    val BoxRadiusBase = 22.dp
    val BoxRadiusRef = 384.dp
    val BoxRadiusMin = 16.dp
    /** 上限 26dp：首标签实底填充在 R>25.66dp 开始压到顶栏玻璃 16dp 圆角，26dp 仅 0.2dp 级接触。 */
    val BoxRadiusMax = 26.dp
    /** 底部悬浮件 / 列表距导航栏 inset 的额外让位（盒底离屏幕底 BoxMargin，不再让出整条导航栏）。 */
    val BoxBottomGap = 8.dp
    /** 列表顶部避让（盒内坐标）：8 + 44 + 12（顶栏距盒顶 TopNavInset 8dp + 顶栏高 44dp + 间隙 12dp）。 */
    val BoxListTopPad = 64.dp
    /** 剪贴板条出现时列表再多让一行。 */
    val ClipboardBarExtra = 50.dp
    /** 列表底部额外余量：顶部再叠加导航栏 inset + BoxBottomGap，保持原有内容离手势条的距离。 */
    val BoxListBottomPad = 24.dp

    /** 标签内容区可用宽度（dp）。 */
    fun usableWidth(screenWidth: Dp): Dp =
        screenWidth - TabsLeft - TabsEndGap - PlusSize - PlusEndMargin

    /** 由内容区可用宽反推窗口宽（dp）：usableWidth 的逆运算。 */
    fun screenWidthOf(usable: Dp): Dp =
        usable + TabsLeft + TabsEndGap + PlusSize + PlusEndMargin

    /** 标签最小视觉宽：48dp 可达性下限，随屏宽 10% 放大（大屏保底可读）。 */
    fun tabMinWidth(screenWidth: Dp): Dp =
        maxOf(48.dp, screenWidth * 0.10f)

    /** 标签最大视觉宽：基准 384dp 上保持 168dp，随屏宽等比放大并封顶 240dp。 */
    fun tabMaxWidth(screenWidth: Dp): Dp =
        minOf(168.dp * (screenWidth / 384.dp), 240.dp)

    /** 包围盒圆角：按窗口短边线性自适应，clamp [16dp, 26dp]。 */
    fun boxRadiusFor(shortSide: Dp): Dp =
        (BoxRadiusBase * (shortSide / BoxRadiusRef)).coerceIn(BoxRadiusMin, BoxRadiusMax)
}

/** 标签条 + 包围盒在一帧布局里的几何（px，根坐标系）。 */
internal class TabBoxGeometry(
    val widthPx: Float,
    val stripTopPx: Float,
    val tabsLeftPx: Float,
    val tabsUsablePx: Float,
    val boxLeftPx: Float,
    val boxTopPx: Float,
    val boxRightPx: Float,
    val boxBottomPx: Float,
    val boxRadiusPx: Float,
    val tabRadiusPx: Float,
    val tabFootPx: Float,
    val tabGapPx: Float,
    /** 活动标签实底伸进盒内的深度（px）：够盖住盒沿描边即可。 */
    val fillDepthPx: Float,
) {
    val boxWidthPx: Float get() = boxRightPx - boxLeftPx
    val boxHeightPx: Float get() = boxBottomPx - boxTopPx

    fun boxPath(): Path = Path().apply {
        addRoundRect(RoundRect(Rect(boxLeftPx, boxTopPx, boxRightPx, boxBottomPx), CornerRadius(boxRadiusPx)))
    }

    private val cornerLeftCx: Float get() = boxLeftPx + boxRadiusPx
    private val cornerRightCx: Float get() = boxRightPx - boxRadiusPx
    private val cornerCy: Float get() = boxTopPx + boxRadiusPx

    private fun angleDeg(dx: Float, dy: Float): Float =
        (atan2(dy.toDouble(), dx.toDouble()) * 180.0 / PI).toFloat()

    private fun normalizeSweep(deg: Float): Float {
        var d = deg
        while (d > 180f) d -= 360f
        while (d < -180f) d += 360f
        return d
    }

    private fun inward(point: Offset, center: Offset, radius: Float, innerRadius: Float): Offset {
        if (radius <= 0f) return point
        val k = innerRadius / radius
        return Offset(center.x + (point.x - center.x) * k, center.y + (point.y - center.y) * k)
    }

    /**
     * 标签左侧的脚：落到盒顶轮廓上的 [TabFoot.base] 与落到标签左竖边上的切点 [TabFoot.tangent]。
     *
     * 盒左上角是自适应圆角（[TabBoxSpec.boxRadiusFor]，盒角弧半径 = [boxRadiusPx]），
     * 而第一个标签左脚原本假定盒沿是平的（y = boxTop），
     * 会悬在圆角外侧。这里分三种情况：
     *  - 脚完全在平顶上：仍是「二次曲线 + 盒沿」的原画法；
     *  - 脚跨进盒角圆弧：把脚做成与盒角弧外切、半径 = foot 的内凹圆角（脚起点 A 取在盒角弧上），
     *    二次控制点取「盒角弧在 A 处的切线」与标签竖边的交点，两端切线连续；
     *  - 标签被滚到盒左沿（x0 ≤ boxLeft）：脚并入左上角弧底，直接沿盒左沿向上。
     */
    private fun leftFoot(x0: Float, foot: Float): TabFoot {
        val top = boxTopPx
        val cx = cornerLeftCx
        val cy = cornerCy
        if (x0 < boxLeftPx) {
            // 标签被滚到盒左沿以外：可见部分从盒左沿开始，脚并入左上角弧底
            val base = Offset(boxLeftPx, cy)
            return TabFoot(base, base, base, false, Offset(cx, cy))
        }
        if (foot <= 0.2f) {
            val onCorner = x0 <= cx
            val baseY = if (onCorner) {
                val d = (cx - x0).coerceAtLeast(0f)
                cy - sqrt(max(0f, boxRadiusPx * boxRadiusPx - d * d))
            } else top
            val base = Offset(x0, baseY)
            return TabFoot(base, base, base, false, if (onCorner) Offset(cx, cy) else null)
        }
        if (x0 >= cx + foot) {
            return TabFoot(
                base = Offset(x0 - foot, top),
                tangent = Offset(x0, top - foot),
                control = Offset(x0, top),
                hasFoot = true,
                cornerCenter = null,
            )
        }
        val ox = x0 - foot
        val dx = cx - ox
        val dy = sqrt(max(0f, (boxRadiusPx + foot) * (boxRadiusPx + foot) - dx * dx))
        val oy = cy - dy
        val k = boxRadiusPx / (boxRadiusPx + foot)
        val base = Offset(cx + (ox - cx) * k, cy + (oy - cy) * k)
        val tangent = Offset(x0, oy)
        val rx = base.x - cx
        val ry = base.y - cy
        // 盒角弧在 base 处往顶边走的方向是 (-ry, rx)
        val tx = -ry
        val ty = rx
        val s = if (abs(tx) > 1e-3f) (x0 - base.x) / tx else 0f
        val control = Offset(x0, base.y + s * ty)
        return TabFoot(base, tangent, control, true, Offset(cx, cy))
    }

    /**
     * 右侧的脚（[leftFoot] 的镜像逻辑）。R≤40dp 时最右标签通常碰不到盒右上圆角；
     * 半径更大（或标签被滚到裁切边）时会落入角弧分支，公式与左脚本镜像、两端切线连续。
     */
    private fun rightFoot(x1: Float, foot: Float): TabFoot {
        val top = boxTopPx
        val cx = cornerRightCx
        val cy = cornerCy
        if (x1 > boxRightPx) {
            val base = Offset(boxRightPx, cy)
            return TabFoot(base, base, base, false, Offset(cx, cy))
        }
        if (foot <= 0.2f) {
            val onCorner = x1 >= cx
            val baseY = if (onCorner) {
                val d = (x1 - cx).coerceAtLeast(0f)
                cy - sqrt(max(0f, boxRadiusPx * boxRadiusPx - d * d))
            } else top
            val base = Offset(x1, baseY)
            return TabFoot(base, base, base, false, if (onCorner) Offset(cx, cy) else null)
        }
        if (x1 + foot <= cx) {
            return TabFoot(
                base = Offset(x1 + foot, top),
                tangent = Offset(x1, top - foot),
                control = Offset(x1, top),
                hasFoot = true,
                cornerCenter = null,
            )
        }
        val ox = x1 + foot
        val dx = ox - cx
        val dy = sqrt(max(0f, (boxRadiusPx + foot) * (boxRadiusPx + foot) - dx * dx))
        val oy = cy - dy
        val k = boxRadiusPx / (boxRadiusPx + foot)
        val base = Offset(cx + (ox - cx) * k, cy + (oy - cy) * k)
        val tangent = Offset(x1, oy)
        val rx = base.x - cx
        val ry = base.y - cy
        val tx = -ry
        val ty = rx
        val s = if (abs(tx) > 1e-3f) (x1 - base.x) / tx else 0f
        val control = Offset(x1, base.y + s * ty)
        return TabFoot(base, tangent, control, true, Offset(cx, cy))
    }

    /**
     * 标签轮廓：上圆角 12dp、两侧经小内凹圆角（脚）落到盒顶轮廓（平边或左上圆角弧）。
     * [intoBox] = true 时沿盒顶轮廓向内缩 [fillDepthPx] 闭合——实底用这一版，
     * 好盖住它脚下那段盒沿描边与内白边；内缩带跟随盒角圆弧走，不会压到盒内顶栏。
     */
    fun tabPath(x0: Float, x1: Float, intoBox: Boolean): Path {
        val w = x1 - x0
        val r = min(tabRadiusPx, w / 2f)
        val foot = min(tabFootPx, max(0f, w - 2f * r) / 2f)
        val top = stripTopPx
        val band = fillDepthPx
        val lf = leftFoot(x0, foot)
        val rf = rightFoot(x1, foot)
        val p = Path()
        p.moveTo(lf.base.x, lf.base.y)
        if (lf.hasFoot) p.quadraticTo(lf.control.x, lf.control.y, lf.tangent.x, lf.tangent.y)
        p.lineTo(x0, top + r)
        if (r > 0.5f) p.arcTo(Rect(x0, top, x0 + 2f * r, top + 2f * r), 180f, 90f, false)
        p.lineTo(x1 - r, top)
        if (r > 0.5f) p.arcTo(Rect(x1 - 2f * r, top, x1, top + 2f * r), 270f, 90f, false)
        p.lineTo(x1, rf.tangent.y)
        if (rf.hasFoot) p.quadraticTo(rf.control.x, rf.control.y, rf.base.x, rf.base.y)
        if (intoBox) {
            val innerR = max(0f, boxRadiusPx - band)
            // 右端：沿盒顶轮廓（平边或右上角弧）向内缩 band
            if (rf.cornerCenter != null) {
                val c = rf.cornerCenter
                val inner = inward(rf.base, c, boxRadiusPx, innerR)
                p.lineTo(inner.x, inner.y)
                val a0 = angleDeg(rf.base.x - c.x, rf.base.y - c.y)
                p.arcTo(
                    Rect(c.x - innerR, c.y - innerR, c.x + innerR, c.y + innerR),
                    a0,
                    normalizeSweep(-90f - a0),
                    false,
                )
            } else {
                p.lineTo(rf.base.x, boxTopPx + band)
            }
            // 左端：同样沿盒顶轮廓内缩，闭合回左脚起点
            if (lf.cornerCenter != null) {
                val c = lf.cornerCenter
                p.lineTo(c.x, boxTopPx + band)
                val a1 = angleDeg(lf.base.x - c.x, lf.base.y - c.y)
                p.arcTo(
                    Rect(c.x - innerR, c.y - innerR, c.x + innerR, c.y + innerR),
                    -90f,
                    normalizeSweep(a1 + 90f),
                    false,
                )
                p.close()
            } else {
                p.lineTo(lf.base.x, boxTopPx + band)
                p.close()
            }
        }
        return p
    }

    /**
     * 按压底色轮廓：与 [tabPath] 的标签外形同源（同样的上圆角与内凹脚），
     * 但底边只沿盒顶轮廓闭合（右脚 base → 盒顶/角弧 → 左脚 base），
     * **不**向盒内多伸 [fillDepthPx]——按压只是标签自身反馈，不该在盒沿下露出 3dp 亮带；
     * 活动/非活动标签共用这一形状，也不含标签右侧的 3dp 间距。
     */
    fun tabPressPath(x0: Float, x1: Float): Path {
        val w = x1 - x0
        val r = min(tabRadiusPx, w / 2f)
        val foot = min(tabFootPx, max(0f, w - 2f * r) / 2f)
        val top = stripTopPx
        val lf = leftFoot(x0, foot)
        val rf = rightFoot(x1, foot)
        val p = Path()
        p.moveTo(lf.base.x, lf.base.y)
        if (lf.hasFoot) p.quadraticTo(lf.control.x, lf.control.y, lf.tangent.x, lf.tangent.y)
        p.lineTo(x0, top + r)
        if (r > 0.5f) p.arcTo(Rect(x0, top, x0 + 2f * r, top + 2f * r), 180f, 90f, false)
        p.lineTo(x1 - r, top)
        if (r > 0.5f) p.arcTo(Rect(x1 - 2f * r, top, x1, top + 2f * r), 270f, 90f, false)
        p.lineTo(x1, rf.tangent.y)
        if (rf.hasFoot) p.quadraticTo(rf.control.x, rf.control.y, rf.base.x, rf.base.y)
        // 沿盒顶轮廓向左闭合；右脚若落在盒角弧上，先顺弧回到盒顶再走横线
        if (rf.cornerCenter != null) {
            val c = rf.cornerCenter
            val a0 = angleDeg(rf.base.x - c.x, rf.base.y - c.y)
            p.arcTo(
                Rect(c.x - boxRadiusPx, c.y - boxRadiusPx, c.x + boxRadiusPx, c.y + boxRadiusPx),
                a0,
                normalizeSweep(-90f - a0),
                false,
            )
        }
        // 左脚若落在盒角弧上，沿盒顶走到角弧顶（-90°）再顺弧落到左脚 base
        if (lf.cornerCenter != null) {
            val c = lf.cornerCenter
            p.lineTo(c.x, boxTopPx)
            val a1 = angleDeg(lf.base.x - c.x, lf.base.y - c.y)
            p.arcTo(
                Rect(c.x - boxRadiusPx, c.y - boxRadiusPx, c.x + boxRadiusPx, c.y + boxRadiusPx),
                -90f,
                normalizeSweep(a1 + 90f),
                false,
            )
        } else {
            p.lineTo(lf.base.x, lf.base.y)
        }
        p.close()
        return p
    }
}

/** 标签单侧脚的几何：脚落在盒轮廓上的 [base]、落在标签竖边上的 [tangent] 与二次控制点 [control]。 */
private class TabFoot(
    val base: Offset,
    val tangent: Offset,
    val control: Offset,
    val hasFoot: Boolean,
    /** base 落在盒顶圆角弧上时对应的角圆心（闭合进盒时内侧弧用）；平边为 null。 */
    val cornerCenter: Offset?,
)

// ───────────────────────── 配色（深浅两套，取自效果图） ─────────────────────────

private val ChromeLight = listOf(Color(0xFFCFDAE8), Color(0xFFD8D3E2), Color(0xFFCCDBE9))
private val ChromeDark = listOf(Color(0xFF090A0D), Color(0xFF0E1014), Color(0xFF08090C))

/** 外层底色：标签条和盒子四周的「窗框」，比盒内页面渐变深一档。 */
@Composable
internal fun ChromeBackground(modifier: Modifier = Modifier) {
    val colors = if (isSystemInDarkTheme()) ChromeDark else ChromeLight
    Canvas(modifier) {
        drawRect(Brush.linearGradient(colors, start = Offset.Zero, end = Offset(size.width * 0.36f, size.height)))
    }
}

/** 外层底色的纯色近似：Compose 根还没画出来那一帧的窗口底色兜底。 */
@Composable
internal fun chromeFallback(): Color =
    if (isSystemInDarkTheme()) ChromeDark[1] else ChromeLight[1]

/**
 * 分层描边近似高斯投影（口径同 [AuroraGlassFab] 的光晕：不依赖 RenderEffect，minSdk 29 可用）。
 * 每层透明度相同、宽度递减，叠加后由外向内线性衰减；画在盒子下面，落到轮廓内侧的那一半被盒内容盖住。
 */
private fun DrawScope.drawLayeredShadow(path: Path, color: Color, alpha: Float, extent: Float, dy: Float, layers: Int) {
    if (alpha <= 0.002f) return
    val c = color.copy(alpha = alpha / layers)
    translate(top = dy) {
        for (i in layers downTo 1) {
            val w = extent * 2f * i / layers
            drawPath(path, c, style = Stroke(w, join = StrokeJoin.Round, cap = StrokeCap.Round))
        }
    }
}

/** 包围盒 + 活动标签轮廓的投影：画在盒子下面。 */
@Composable
internal fun TabBoxShadowLayer(g: TabBoxGeometry, strip: TabStripState, modifier: Modifier = Modifier) {
    val dark = isSystemInDarkTheme()
    val shadowColor = if (dark) Color.Black else Color(0xFF1E2D46)
    val contact = if (dark) 0.30f else 0.10f
    val ambient = if (dark) 0.45f else 0.14f
    Canvas(modifier) {
        val extent = 24.dp.toPx()
        // 盒子：接触阴影贴边一小圈 + 大范围柔影
        g.boxPath().let { box ->
            drawLayeredShadow(box, shadowColor, contact, 5.dp.toPx(), 1.dp.toPx(), 6)
            drawLayeredShadow(box, shadowColor, ambient, extent, 8.dp.toPx(), 14)
        }
        // 活动标签：按 activation 叠加同一套阴影；投影只画标签外侧（Difference 裁掉标签内部），
        // 否则实底半透明（activation < 1）时内半圈投影会透出来，把新/旧标签压得比背景还暗。
        strip.forEach(g.tabsLeftPx) { _, _, activation, x0, x1 ->
            if (activation > 0.004f) {
                val tab = g.tabPath(x0, x1, true)
                clipPath(tab, ClipOp.Difference) {
                    drawLayeredShadow(tab, shadowColor, contact * activation, 5.dp.toPx(), 1.dp.toPx(), 6)
                    drawLayeredShadow(tab, shadowColor, ambient * activation, extent, 8.dp.toPx(), 14)
                }
            }
        }
    }
}

/** 包围盒描边 / 内白边 + 活动标签实底。压在盒内容之上、标签文字之下。 */
@Composable
internal fun TabBoxFillLayer(g: TabBoxGeometry, strip: TabStripState, modifier: Modifier = Modifier) {
    val rimA = adaptiveColor(Color(0xF2FFFFFF), Color(0x57FFFFFF))
    val rimB = adaptiveColor(Color(0x61465A7D), Color(0x12FFFFFF))
    val innerRim = adaptiveColor(Color(0x57FFFFFF), Color(0x0DFFFFFF))
    // 单层按压底色：深色保持 10% 白；浅色原先 0x80（50% 白）会把标签洗成一块白雾、脚部台阶更明显，
    // 降到约 24% 白（0x3DFFFFFF），和深色 10% 白在各自底色上的视觉增量接近。
    val pressedFill = adaptiveColor(Color(0x3DFFFFFF), Color(0x1AFFFFFF))
    val pageColors = pageGradientColors()
    Canvas(modifier) {
        val one = 1.dp.toPx()
        val r = g.boxRadiusPx
        val rim = Brush.linearGradient(
            listOf(rimA, rimB),
            start = Offset(g.boxLeftPx, g.boxTopPx),
            end = Offset(g.boxRightPx, g.boxBottomPx),
        )
        // 外描边：压着盒沿画，左上亮、右下暗
        drawRoundRect(
            brush = rim,
            topLeft = Offset(g.boxLeftPx, g.boxTopPx),
            size = Size(g.boxWidthPx, g.boxHeightPx),
            cornerRadius = CornerRadius(r),
            style = Stroke(one),
        )
        // 内白边（距沿 1dp 的一圈细线）
        val inset = 1.5f * one
        drawRoundRect(
            color = innerRim,
            topLeft = Offset(g.boxLeftPx + inset, g.boxTopPx + inset),
            size = Size(g.boxWidthPx - 2f * inset, g.boxHeightPx - 2f * inset),
            cornerRadius = CornerRadius(r - inset),
            style = Stroke(one),
        )
        // 注：原「顶部高光」直横线已删除——它与距沿 1.5dp 的内白边顶段
        // 画在同一位置（boxTopPx + 1.5dp），叠加后把内白边顶段从 5% 白提亮到约 15% 白，与外描边形成两根紧贴平行线。
        // 活动标签实底：与盒内页面渐变同一起点、同一方向 → 盒沿处颜色严丝合缝
        val page = Brush.linearGradient(
            pageColors,
            start = Offset(g.boxLeftPx, g.boxTopPx),
            end = Offset(g.boxLeftPx + PageGradientEnd.x, g.boxTopPx + PageGradientEnd.y),
        )
        clipRect(
            left = g.boxLeftPx,
            top = 0f,
            right = g.tabsLeftPx + g.tabsUsablePx + g.tabFootPx + 1.dp.toPx(),
            bottom = g.boxTopPx + g.boxRadiusPx + 1.dp.toPx(),
        ) {
            strip.forEach(g.tabsLeftPx) { _, entry, activation, x0, x1 ->
                if (x1 - x0 > 0.5f) {
                    if (activation > 0.004f) {
                        drawPath(g.tabPath(x0, x1, true), page, alpha = activation)
                    }
                    // 按压只画这一层：所有标签共用 tabPressPath（含内凹脚、不伸进盒内 3dp、不含右侧 gap），
                    // 透明度只读 entry.press（Animatable 唯一数据源），不再乘入口的 activation——
                    // 否则非活动标签 activation=0 时按下去没有反馈；也不能再在 TabItem 的 Row 上叠方形底色。
                    val press = entry.press.value
                    if (press > 0.01f) {
                        drawPath(g.tabPressPath(x0, x1), pressedFill, alpha = press)
                    }
                }
            }
        }
    }
}

/** 活动标签的内侧高光 + 外描边，以及非活动标签之间的分隔线。压在标签文字之上。 */
@Composable
internal fun TabBoxStrokeLayer(g: TabBoxGeometry, strip: TabStripState, modifier: Modifier = Modifier) {
    val rimA = adaptiveColor(Color(0xF2FFFFFF), Color(0x57FFFFFF))
    val rimB = adaptiveColor(Color(0x61465A7D), Color(0x12FFFFFF))
    val rimInA = adaptiveColor(Color(0xF2FFFFFF), Color(0x38FFFFFF))
    val rimInB = adaptiveColor(Color(0x47FFFFFF), Color(0x0AFFFFFF))
    val separator = adaptiveColor(Color(0x29000000), Color(0x29FFFFFF))
    Canvas(modifier) {
        val one = 1.dp.toPx()
        val halfStroke = 0.5f * one
        val rim = Brush.linearGradient(
            listOf(rimA, rimB),
            start = Offset(g.boxLeftPx, g.boxTopPx),
            end = Offset(g.boxRightPx, g.boxBottomPx),
        )
        // 内侧高光只在标签这一小段高度里由亮到暗，并在脚弧（盒沿前 tabFoot）内淡到 0：
        // 原先 2dp rimIn 描边一直画到脚 base 才被 clipPath(fill) 切断，端点残留一小点亮斑；
        // 现在到盒沿处透明度归零，脚/接缝只剩与盒沿同宽的 1dp rim 外描边，过渡连续。
        val innerStart = g.stripTopPx
        val innerEnd = g.boxTopPx + g.tabFootPx
        val innerSpan = (innerEnd - innerStart).coerceAtLeast(1f)
        val holdStop = ((g.boxTopPx - g.tabFootPx - innerStart) / innerSpan).coerceIn(0f, 1f)
        val baseStop = ((g.boxTopPx - innerStart) / innerSpan).coerceIn(0f, 1f)
        val rimInHold = lerp(rimInA, rimInB, holdStop)
        val rimIn = Brush.verticalGradient(
            0f to rimInA,
            holdStop to rimInHold,
            baseStop to rimInHold.copy(alpha = 0f),
            1f to rimInHold.copy(alpha = 0f),
            startY = innerStart,
            endY = innerEnd,
        )
        /*
         * 包围盒外描边在 FillLayer 里画的是沿盒轮廓的 1dp Stroke，占宽 one 的环带（半径 ±0.5dp）。
         * 标签脚在 base 处与盒沿相切，标签外描边（同为 1dp rim）会先压进这条环带；
         * 两条半透明 rim 叠画使交点局部由单层约 34% 白变成双层约 56% 白——这就是脚落点处
         * 的「白色交界点 / 粗结」。下面构造这条环带，并在描标签外描边时把「环带内且不在标签实底内」
         * 的部分裁掉：交点处由原本就有的盒沿描边负责（单层、同刷色），标签实底内部仍由标签描边负责，
         * 两笔不重叠、线宽都保持 1dp，所以不再增亮，也不动盒沿其它三段描边。
        */
        val boxBand = Path().apply {
            // 外圈顺时针、内圈逆时针：NonZero 绕数下自然得到一条中空环带，
            // 不依赖路径运算是否保留 EvenOdd 填充规则。
            addRoundRect(
                RoundRect(
                    Rect(
                        g.boxLeftPx - halfStroke,
                        g.boxTopPx - halfStroke,
                        g.boxRightPx + halfStroke,
                        g.boxBottomPx + halfStroke,
                    ),
                    CornerRadius(g.boxRadiusPx + halfStroke),
                ),
                Path.Direction.Clockwise,
            )
            addRoundRect(
                RoundRect(
                    Rect(
                        g.boxLeftPx + halfStroke,
                        g.boxTopPx + halfStroke,
                        g.boxRightPx - halfStroke,
                        g.boxBottomPx - halfStroke,
                    ),
                    CornerRadius(max(0f, g.boxRadiusPx - halfStroke)),
                ),
                Path.Direction.CounterClockwise,
            )
        }
        val fadeFrom = TabBoxSpec.TabFadeFrom.toPx()
        val fadeSpan = TabBoxSpec.TabFadeSpan.toPx()
        clipRect(
            left = g.boxLeftPx,
            top = 0f,
            right = g.tabsLeftPx + g.tabsUsablePx + g.tabFootPx + 1.dp.toPx(),
            bottom = g.boxTopPx + g.boxRadiusPx + 1.dp.toPx(),
        ) {
            var prevActivation = 1f
            var prevLabel = 1f
            strip.forEach(g.tabsLeftPx) { _, _, activation, x0, x1 ->
                val w = x1 - x0
                val label = ((w - fadeFrom) / fadeSpan).coerceIn(0f, 1f)
                if (activation > 0.004f && w > 0.5f) {
                    val fill = g.tabPath(x0, x1, true)
                    val line = g.tabPath(x0, x1, false)
                    // 内高光：2dp 描边裁在实底内 = 沿内沿 1dp；必须同乘 activation，
                    // 否则淡入淡出期间新旧标签会同时顶着满亮白轮廓（空心白框）。
                    clipPath(fill) {
                        drawPath(line, rimIn, alpha = activation, style = Stroke(2f * one, join = StrokeJoin.Round))
                    }
                    // 外描边：裁掉「盒沿描边环带内、标签实底外」的重叠区，避免与 FillLayer 的盒沿描边双叠增亮
                    val overlap = Path().apply { op(boxBand, fill, PathOperation.Difference) }
                    clipPath(overlap, ClipOp.Difference) {
                        drawPath(
                            line,
                            rim,
                            alpha = activation,
                            style = Stroke(one, join = StrokeJoin.Round, cap = StrokeCap.Round),
                        )
                    }
                }
                // 分隔线只在相邻两个稳定非活动标签之间出现（Chrome 规则）：
                // 过渡期两边 activation 都在 (0,1) 时若按 (1-a)(1-prevA) 会闪出一条竖线，故要求两者都 < 0.01。
                val sepAlpha = if (activation < 0.01f && prevActivation < 0.01f) {
                    (1f - activation) * (1f - prevActivation) * label * prevLabel
                } else {
                    0f
                }
                if (sepAlpha > 0.01f) {
                    val x = x0 - g.tabGapPx / 2f
                    val cy = (g.stripTopPx + g.boxTopPx) / 2f
                    val half = 8.dp.toPx()
                    drawLine(
                        color = separator.copy(alpha = separator.alpha * sepAlpha),
                        start = Offset(x, cy - half),
                        end = Offset(x, cy + half),
                        strokeWidth = one,
                    )
                }
                prevActivation = activation
                prevLabel = label
            }
        }
    }
}

// ───────────────────────── 标签条 ─────────────────────────

/** 单个标签的实测宽度指标（px）：内容目标宽与「图标+完整标题能否放下」的 thin 阈值。 */
internal data class TabMetric(
    val desiredWidthPx: Float,
    val thinAtPx: Float,
)

/** 标签页在标签条里的显示项：宽度和激活进度都由动画驱动。 */
internal class TabEntry(
    val id: Int,
    title: String,
    active: Boolean,
    initialWidth: Float,
    thinAtPx: Float,
) {
    var title by mutableStateOf(title)
    var active by mutableStateOf(active)
    /** 已从业务列表移除、正在播收起动画。 */
    var closing by mutableStateOf(false)
    /** 逐标签 thin 阈值（px，完整标题能放下的最小视觉宽）。 */
    var thinAtPx by mutableFloatStateOf(thinAtPx)
    /**
     * 终态是否 thin（13sp）：由 [TabStripState.sync] 按该 entry 的**最终目标宽**预先算好，
     * [TabItem] 读它，不再拿动画中的宽度与 [thinAtPx] 比较——标题变化 / 新建 / 挤压都不再中途跳字号。
     * closing entry 保留关闭前的值，不按目标 0 重算。
     */
    var thinTarget by mutableStateOf(false)
    /** 占位宽（pitch，px，视觉宽 + 右侧 gap）：新建从 0 长出，关闭收到 0 后才移除。 */
    val width = Animatable(initialWidth)
    /**
     * 单一激活进度 0..1：实底、内外描边、标签投影、文字颜色由它驱动（字重按 isActive 原子切换）。
     * 进入/退出用不同的 tween（交接式），避免对称交叉淡化中段两标签同时发灰。
     */
    val activation = Animatable(if (active) 1f else 0f)
    /**
     * 按压底 0..1：唯一数据源。由 TabItem 的 LaunchedEffect 直接动画（tween，无过冲），
     * TabBoxFillLayer 在绘制时直接读 `press.value`——不再经 SideEffect 转写，避免差帧/双层。
     */
    val press = Animatable(0f)
}

private val TabOpenSpring = spring<Float>(dampingRatio = 0.82f, stiffness = 420f)
private val TabCloseSpring = spring<Float>(dampingRatio = 1f, stiffness = 620f)
/** 激活进入：新标签立即快速亮起（150ms 强调型减速）；退出延迟 65ms 再退场，总时长 ~215ms。 */
private val TabActivationInSpec = tween<Float>(
    durationMillis = 150,
    delayMillis = 0,
    easing = GlassMotion.EmphasizedDecelerate,
)
private val TabActivationOutSpec = tween<Float>(
    durationMillis = 150,
    delayMillis = 65,
    easing = GlassMotion.Standard,
)
/** 标签按压：按下/松开都是约 160~180ms 的 tween（无过冲），替代原来 800 硬度的瞬冲弹簧。 */
private const val TabPressInMs = 160
private const val TabPressOutMs = 180

/**
 * 标签条的显示队列。自管一份「显示队列」：新增从宽度 0 弹簧展开，关闭先把业务列表的变化接住、
 * 等占位宽收到 0 才真正移除——连续快速新建 / 关闭时 [Animatable] 自带互斥取消，
 * 从当前值反向起跑，不会跳回起点重来。
 */
internal class TabStripState {
    val entries = mutableStateListOf<TabEntry>()
    val scroll = ScrollState(0)
    /** 标签内容区左沿（窗口坐标 px）：长按菜单按它定位。 */
    var windowLeftPx by mutableFloatStateOf(0f)
    var usablePx = 0f
    var gapPx = 0f
    /** 需要滚动时活动标签与视口边缘的边距（px），由 TabStrip 按密度写入。 */
    var marginPx = 0f
    private var initialized = false

    /**
     * 把内容目标宽（px）分配成每项的布局宽（整数 px，Row 实测宽）：
     *  - 放得下：内容宽，左对齐不拉伸；
     *  - 放不下但能挤：按超出量比例挤压，等长标题退化为平分，且总宽恰好占满可用宽（无 1px 残留滚动）；
     *  - 挤不下：全部保底宽 + 横向滚动。
     * 返回每项的目标 pitch（视觉宽 + gap），直接喂给 [TabEntry.width]。
     */
    private fun allocatePitchWidths(
        tabs: List<TabUi>,
        metrics: List<TabMetric>,
        minWidthPx: Float,
        maxWidthPx: Float,
        usable: Float,
        gap: Float,
    ): Map<Int, Float> {
        val n = tabs.size
        if (n <= 0) return emptyMap()
        val safeMin = minWidthPx.coerceAtLeast(1f)
        val safeMax = max(maxWidthPx, safeMin)
        val minL = IntArray(n)
        val desiredL = IntArray(n)
        for (i in 0 until n) {
            val trail = if (i == n - 1) 0f else gap
            val desiredVisual = (metrics.getOrNull(i)?.desiredWidthPx ?: safeMin).coerceIn(safeMin, safeMax)
            minL[i] = ceil(safeMin + trail).toInt().coerceAtLeast(0)
            desiredL[i] = max(minL[i], (desiredVisual + trail).roundToInt())
        }
        val totalMin = minL.sum()
        val totalDesired = desiredL.sum()
        val budget = usable.roundToInt().coerceAtLeast(0)
        val layout = IntArray(n)
        when {
            totalDesired <= budget -> {
                for (i in 0 until n) layout[i] = desiredL[i]
            }
            totalMin <= budget -> {
                val remaining = budget - totalMin
                val excess = IntArray(n) { desiredL[it] - minL[it] }
                val totalExcess = excess.sum()
                if (totalExcess <= 0) {
                    for (i in 0 until n) layout[i] = minL[i]
                } else {
                    val base = IntArray(n)
                    val frac = FloatArray(n)
                    var used = 0
                    for (i in 0 until n) {
                        val raw = remaining.toFloat() * excess[i] / totalExcess
                        base[i] = floor(raw).toInt()
                        frac[i] = raw - base[i]
                        used += base[i]
                    }
                    var need = remaining - used
                    val order = (0 until n)
                        .filter { excess[it] > 0 && base[it] < excess[it] }
                        .sortedWith(compareByDescending<Int> { frac[it] }.thenBy { it })
                    for (i in order) {
                        if (need <= 0) break
                        base[i]++
                        need--
                    }
                    var idx = 0
                    while (need > 0 && idx < n) {
                        if (base[idx] < excess[idx]) {
                            base[idx]++
                            need--
                        }
                        idx++
                    }
                    for (i in 0 until n) layout[i] = minL[i] + base[i]
                }
            }
            else -> {
                for (i in 0 until n) layout[i] = minL[i]
            }
        }
        val result = HashMap<Int, Float>(n)
        for (i in 0 until n) {
            // 非末项：Row 布局宽 = round(pitch) = layout[i]；末项：Row 布局宽 = round(pitch - gap) = layout[i]。
            val pitch = if (i == n - 1) layout[i] + gap else layout[i].toFloat()
            result[tabs[i].id] = pitch
        }
        return result
    }

    /** 给定 pitch（px）与是否末项，按统一取整公式算 Row 布局宽（px）。 */
    private fun layoutWidthFor(pitch: Float, isLast: Boolean): Int {
        val p = pitch.coerceAtLeast(0f)
        val visual = (p - gapPx).coerceAtLeast(0f)
        return (if (isLast) visual else p).roundToInt().coerceAtLeast(0)
    }

    /** 给定 pitch（px）与是否末项，算视觉宽（px，不含 gap），与 Row 内 padding 后的内容区宽度一致。 */
    private fun visualWidthFor(pitch: Float, isLast: Boolean): Float {
        val layoutW = layoutWidthFor(pitch, isLast).toFloat()
        val trail = if (isLast) 0f else gapPx
        return (layoutW - trail).coerceAtLeast(0f)
    }

    /**
     * 第 [index] 项在 Row 里的整数布局宽（px），与 TabItem 的 tabEntryWidth 使用同一公式：
     * 非末项含右侧 gap（pitch）；末项扣掉尾部 gap（视觉宽）。
     */
    private fun layoutWidthOf(index: Int): Int =
        layoutWidthFor(entries[index].width.value, index == entries.lastIndex)

    /** 第 [index] 项的视觉宽（px，不含 gap），与 Row 内 padding 后的内容区宽度一致。 */
    private fun visualWidthOf(index: Int): Float =
        visualWidthFor(entries[index].width.value, index == entries.lastIndex)

    /** 业务列表 → 显示队列的差分同步。动画协程跑在独立的 [scope] 里，不被下一次变化打断。 */
    fun sync(
        tabs: List<TabUi>,
        scope: CoroutineScope,
        usable: Float,
        gap: Float,
        metrics: List<TabMetric>,
        minWidthPx: Float,
        maxWidthPx: Float,
    ) {
        usablePx = usable
        gapPx = gap
        val old = entries.toList()
        val newIds = tabs.mapTo(HashSet()) { it.id }
        old.forEach { if (it.id !in newIds) it.closing = true }

        // 启动恢复出的首批标签直接以展开态出现，不做二次展开跳动
        val first = !initialized && tabs.isNotEmpty()
        initialized = true
        val targets = allocatePitchWidths(tabs, metrics, minWidthPx, maxWidthPx, usable, gap)

        // 「纯标题更新」：同 id 集合/顺序不变、无 closing、非首次，且确有标题变化 → 所有存活 entry
        // 宽度直接 snapTo 目标（一帧到位，不走 TabOpenSpring，无滑动/过冲/字号中途跳）。
        // 仅切换活动标签等「同结构但无标题变化」的同步仍走原 animateTo：目标通常相同，
        // 且不会把刚新建、仍在从 0 展开的标签提前 snap 到终值。
        val structureSame = !first &&
            old.size == tabs.size &&
            old.indices.all { old[it].id == tabs[it].id } &&
            old.none { it.closing }
        val titleChangedIds = HashSet<Int>()
        if (!first) {
            val oldById = old.associateBy { it.id }
            for (t in tabs) {
                val prev = oldById[t.id] ?: continue
                if (!prev.closing && prev.title != t.title) titleChangedIds.add(t.id)
            }
        }
        val pureTitleUpdate = structureSame && titleChangedIds.isNotEmpty()

        val titles = HashMap<Int, String>(tabs.size)
        val thinAts = HashMap<Int, Float>(tabs.size)
        tabs.forEachIndexed { index, t ->
            titles[t.id] = t.title
            thinAts[t.id] = metrics.getOrNull(index)?.thinAtPx ?: 0f
        }

        val main = ArrayList<TabEntry>(tabs.size)
        tabs.forEachIndexed { index, t ->
            val existing = old.firstOrNull { it.id == t.id }
            val thinAtPx = thinAts[t.id] ?: 0f
            if (existing != null) {
                existing.active = t.active
                existing.closing = false
                // 走 snap 的 entry 延后到与 snapTo 同一协程里写 title/thinAtPx/thinTarget，
                // 保证同一快照帧生效，不出现「新标题 + 旧宽」的撕裂帧。
                val deferredSnap = pureTitleUpdate || t.id in titleChangedIds
                if (!deferredSnap) {
                    existing.title = t.title
                    existing.thinAtPx = thinAtPx
                }
                main.add(existing)
            } else {
                main.add(
                    TabEntry(
                        id = t.id,
                        title = t.title,
                        active = t.active,
                        initialWidth = if (first) targets[t.id] ?: 0f else 0f,
                        thinAtPx = thinAtPx,
                    )
                )
            }
        }

        // 正在收起的标签插回它原来的相对位置（按它前面存活标签的数量定位），
        // 多个连续关闭项用各自锚点偏移保持先后顺序，不会飞到末尾再消失
        val closing = old.filter { it.closing }
        val closingIds = closing.mapTo(HashSet()) { it.id }
        val anchorCounts = HashMap<Int, Int>()
        for (c in closing) {
            val idxInOld = old.indexOfFirst { it === c }.coerceAtLeast(0)
            val k = (0 until idxInOld).count { old[it].id !in closingIds }
            val already = anchorCounts[k] ?: 0
            main.add((k + already).coerceIn(0, main.size), c)
            anchorCounts[k] = already + 1
        }

        entries.clear()
        entries.addAll(main)
        entries.forEachIndexed { index, e ->
            if (e.closing) {
                // 关闭收尾顺序与动画保持原逻辑；closing 的 thinTarget 保留关闭前的值
                scope.launch {
                    e.width.animateTo(0f, TabCloseSpring)
                    if (e.width.value <= 0.5f) entries.removeAll { it === e }
                }
                return@forEachIndexed
            }
            val to = targets[e.id] ?: 0f
            val thinAtPx = thinAts[e.id] ?: e.thinAtPx
            // 终态 thin：按最终目标 pitch 走与渲染完全相同的取整 / 扣 gap 口径算 visualW
            val thinTarget = visualWidthFor(to, index == entries.lastIndex) < thinAtPx
            if (first) {
                e.thinTarget = thinTarget
                return@forEachIndexed
            }
            val snap = pureTitleUpdate || e.id in titleChangedIds
            if (snap) {
                val newTitle = titles[e.id] ?: e.title
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    e.width.snapTo(to)
                    e.title = newTitle
                    e.thinAtPx = thinAtPx
                    e.thinTarget = thinTarget
                }
            } else {
                e.thinTarget = thinTarget
                scope.launch {
                    e.width.animateTo(to, TabOpenSpring)
                }
            }
        }
    }

    /** 标签左沿在内容区坐标里的位置（不含滚动，与 Row 布局位置逐像素一致）。 */
    fun contentXOf(entry: TabEntry): Float {
        var x = 0f
        entries.forEachIndexed { index, e ->
            if (e === entry) return x
            x += layoutWidthOf(index)
        }
        return x
    }

    /** 标签左沿（窗口坐标 px）。 */
    fun windowLeftOf(entry: TabEntry): Float = windowLeftPx + contentXOf(entry) - scroll.value

    /**
     * 遍历显示队列，给出每一项的激活进度与根坐标 x0..x1（已含滚动偏移，与 Row 布局逐像素一致）。
     * [tabsLeft] = 标签内容区左沿在根坐标里的位置。
     */
    fun forEach(
        tabsLeft: Float,
        block: (index: Int, entry: TabEntry, activation: Float, x0: Float, x1: Float) -> Unit,
    ) {
        var x = tabsLeft - scroll.value
        entries.forEachIndexed { index, e ->
            val layoutW = layoutWidthOf(index)
            val vizW = (layoutW - (if (index == entries.lastIndex) 0f else gapPx)).coerceAtLeast(0f)
            block(index, e, e.activation.value, x, x + vizW)
            x += layoutW
        }
    }

    /** 活动标签超出可视区时平滑滚入视口；跟随展开 / 收拢动画逐帧对齐，动画落定后停。 */
    suspend fun followActive() {
        // 冷启动首帧若尚未测量（scroll.maxValue 仍为 0）且确有溢出，只需等一次布局；
        // 不再像旧实现那样无条件空等一帧。
        if (usablePx > 0f) {
            var total = 0
            for (i in entries.indices) total += layoutWidthOf(i)
            val needed = max(0, total - usablePx.roundToInt())
            if (needed > scroll.maxValue) withFrameNanos { }
        }
        var frames = 0
        while (frames < 60) {
            val a = entries.firstOrNull { it.active && !it.closing } ?: return
            val moved = ensureActiveVisible()
            val settled = abs(a.width.value - a.width.targetValue) < 0.5f
            if (!moved && settled) return
            withFrameNanos { }
            frames++
        }
    }

    private suspend fun ensureActiveVisible(): Boolean {
        val index = entries.indexOfFirst { it.active && !it.closing }
        if (index < 0) return false
        var total = 0
        for (i in entries.indices) total += layoutWidthOf(i)
        val viewport = usablePx.roundToInt().coerceAtLeast(1)
        val maxScroll = max(0, total - viewport)
        val l = contentXOf(entries[index])
        val r = l + visualWidthOf(index)
        var s = scroll.value.toFloat()
        // 已完整可见：不滚（首/末项都不强加 margin，避免 2 标签时被 margin 顶出 3dp 幽灵滚动）
        if (l >= s && r <= s + usablePx) return false
        val margin = marginPx
        val targetFloat = if (r - l >= usablePx) {
            // 标签本身比视口还宽：左对齐显示（能滚到的最左位置）
            l
        } else {
            var t = s
            if (r > s + usablePx) t = r - usablePx + margin
            if (l < s) t = l - margin
            // 边距不能破坏「完整可见」：必要时回退到贴边
            if (t + usablePx < r) t = r - usablePx
            if (t > l) t = l
            t
        }
        val target = targetFloat.roundToInt().coerceIn(0, maxScroll)
        if (target == scroll.value) return false
        scroll.animateScrollTo(target, tween(durationMillis = 180, easing = GlassMotion.Standard))
        return true
    }
}

/**
 * 浏览器标签条：非活动标签透明底 + 文字，活动标签的实底由 [TabBoxFillLayer] 在下层画
 * （它要越过条的高度「长」进盒沿，所以不能在这一层画）。「＋」固定在右端。
 */
@Composable
internal fun TabStrip(
    tabs: List<TabUi>,
    strip: TabStripState,
    usable: Dp,
    onTabClick: (Int) -> Unit,
    onTabLongPress: (id: Int, leftWindowPx: Float) -> Unit,
    onTabNew: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val usablePx = with(density) { usable.roundToPx().toFloat() }
    val gapPx = with(density) { TabBoxSpec.TabGap.toPx() }
    val screenWidth = TabBoxSpec.screenWidthOf(usable)
    val minWidthPx = with(density) { TabBoxSpec.tabMinWidth(screenWidth).toPx() }
    val maxWidthPx = with(density) { TabBoxSpec.tabMaxWidth(screenWidth).toPx() }.coerceAtLeast(minWidthPx)
    val titleStyle = remember { TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium) }
    // 每标签内容目标宽：TextMeasurer 实测标题（14sp Medium、吃 fontScale）+ 左右内边距 + guard
    // （标签不再带文件夹图标：本地文件夹标签都一样，图标无意义；
    //   以后加了 FTP 之类远程文件夹再按需加回来，届时这里要同步补图标宽）
    val metrics = remember(tabs, density, minWidthPx, maxWidthPx, textMeasurer) {
        val padTotalPx = with(density) { (TabBoxSpec.TabPadH * 2).toPx() }
        val guardPx = with(density) { TabBoxSpec.TabContentGuard.toPx() }
        tabs.map { tab ->
            val textWidthPx = textMeasurer.measure(
                text = AnnotatedString(tab.title),
                style = titleStyle,
                maxLines = 1,
                softWrap = false,
            ).size.width.toFloat()
            val thinAtPx = padTotalPx + textWidthPx
            val desiredPx = (thinAtPx + guardPx).coerceIn(minWidthPx, maxWidthPx)
            TabMetric(desiredWidthPx = desiredPx, thinAtPx = thinAtPx)
        }
    }
    // 几何口径按密度写进状态：绘制层与弹簧都在非组合环境里读
    strip.marginPx = with(density) { 6.dp.toPx() }
    val animScope = rememberCoroutineScope()
    val activeId = tabs.firstOrNull { it.active }?.id

    LaunchedEffect(tabs, usablePx, metrics) {
        strip.sync(tabs, animScope, usablePx, gapPx, metrics, minWidthPx, maxWidthPx)
    }
    LaunchedEffect(activeId, tabs, usablePx, metrics) { strip.followActive() }

    Box(modifier) {
        Row(
            Modifier
                .align(Alignment.TopStart)
                .offset(x = TabBoxSpec.TabsLeft)
                .width(usable)
                .fillMaxHeight()
                .horizontalScroll(strip.scroll)
                .onGloballyPositioned { coords ->
                    strip.windowLeftPx = coords.boundsInWindow().left
                },
            verticalAlignment = Alignment.Bottom,
        ) {
            strip.entries.forEachIndexed { index, entry ->
                key(entry.id) {
                    TabItem(
                        entry = entry,
                        isActive = entry.id == activeId,
                        gapPx = gapPx,
                        isLast = index == strip.entries.lastIndex,
                        onClick = { if (!entry.closing) onTabClick(entry.id) },
                        onLongClick = { if (!entry.closing) onTabLongPress(entry.id, strip.windowLeftOf(entry)) },
                    )
                }
            }
        }
        TabPlusButton(
            onClick = onTabNew,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = TabBoxSpec.PlusEndMargin),
        )
    }
}

/** 固定布局宽（px，已取整）；收 0 时占位严格为 0，左右邻居随之平滑靠拢。 */
private fun Modifier.tabEntryWidth(width: Int): Modifier = layout { measurable, constraints ->
    val w = width.coerceAtLeast(0)
    val placeable = measurable.measure(
        Constraints(
            minWidth = w,
            maxWidth = w,
            minHeight = constraints.minHeight,
            maxHeight = constraints.maxHeight,
        )
    )
    layout(w, placeable.height) { placeable.placeRelative(0, 0) }
}

/**
 * 单个标签：文件夹图标 + 目录名。窄到放不下时先收字号、再藏图标。
 * 标签上没有 ×——关闭走长按（见 [TabCloseMenuLayer]），多标签时 × 极易误触。
 */
@Composable
private fun TabItem(
    entry: TabEntry,
    isActive: Boolean,
    gapPx: Float,
    isLast: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // 长按菜单弹出时主动撤掉按压；抬手后复位，下一次正常按下重新有反馈（只看本标签手势，不读菜单状态）
    var suppressPress by remember { mutableStateOf(false) }
    LaunchedEffect(pressed) {
        if (!pressed) suppressPress = false
    }
    LaunchedEffect(pressed, suppressPress) {
        val target = if (pressed && !suppressPress) 1f else 0f
        entry.press.animateTo(
            targetValue = target,
            animationSpec = tween(
                durationMillis = if (target > 0f) TabPressInMs else TabPressOutMs,
                easing = GlassMotion.Standard,
            ),
        )
    }
    val live = isActive && !entry.closing
    LaunchedEffect(live) {
        entry.activation.animateTo(
            targetValue = if (live) 1f else 0f,
            animationSpec = if (live) TabActivationInSpec else TabActivationOutSpec,
        )
    }
    // activation 驱动文字颜色 / 实底 / 描边 / 投影（同源同帧）；
    // 字重改由 live（isActive && !closing）原子切换，不再按 activation ≥ 0.5 门控（消除切换标签中途字重翻转）
    val activation = entry.activation.value.coerceIn(0f, 1f)
    val textColor = lerp(GlassInk.Secondary, GlassInk.Primary, activation)

    // 与 TabStripState.layoutWidthOf / visualWidthOf 使用同一取整公式，保证 Row 与 Canvas 逐像素一致
    val pitch = entry.width.value.coerceAtLeast(0f)
    val visualRaw = (pitch - gapPx).coerceAtLeast(0f)
    val layoutW = (if (isLast) visualRaw else pitch).roundToInt().coerceAtLeast(0)
    val trailingGapPx = if (isLast) 0f else gapPx
    val trailingGapDp = with(density) { trailingGapPx.toDp() }
    val visualW = (layoutW - trailingGapPx).coerceAtLeast(0f)
    // thin 读终态预判值（sync 按最终目标宽算好），不再拿动画中的 visualW 与 thinAtPx 比较
    val thin = entry.thinTarget
    val fadeFrom = with(density) { TabBoxSpec.TabFadeFrom.toPx() }
    val fadeSpan = with(density) { TabBoxSpec.TabFadeSpan.toPx() }
    val label = ((visualW - fadeFrom) / fadeSpan).coerceIn(0f, 1f)

    // 注意：这里不再画任何按压底。按压统一由 TabBoxFillLayer 用 tabPressPath 画单层——
    // 原先 Row 上的 background(topShape) 是个含右侧 gap 的方底矩形，与 FillLayer 的带脚按压层形状不同，
    // 叠出主体/脚/盒沿下的亮度台阶；不要为了「加回一点手感」再在这里叠第二层。
    Row(
        Modifier
            .tabEntryWidth(layoutW)
            .fillMaxHeight()
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    suppressPress = true
                    onLongClick()
                },
            )
            // 非末项把右侧 gap 包进本项 padding（内容仍在视觉宽里居中，且 gap 计入本项点击区）；
            // 末项扣掉尾部 gap（布局宽 = 视觉宽），Σ 不含尾部 gap。
            .padding(start = TabBoxSpec.TabPadH, end = TabBoxSpec.TabPadH + trailingGapDp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 标签不带文件夹图标：所有标签都是本地文件夹，图标无意义
        Text(
            text = entry.title,
            fontSize = if (thin) 13.sp else 14.sp,
            fontWeight = if (live) FontWeight.Medium else FontWeight.Normal,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.graphicsLayer { alpha = label },
        )
    }
}

/** 「＋」新建标签：固定在标签条右端，标签再多也点得到。 */
@Composable
private fun TabPlusButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 420f),
        label = "tabPlusScale",
    )
    val pressBg = adaptiveColor(Color(0x1A000000), Color(0x26FFFFFF))
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier
            .padding(start = 4.dp)
            .size(TabBoxSpec.PlusSize)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(if (pressed) pressBg else Color.Transparent, shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = "新建标签页",
            tint = GlassInk.Primary,
            modifier = Modifier.size(22.dp),
        )
    }
}

// ───────────────────────── 长按标签的关闭菜单 ─────────────────────────

/** 长按菜单的目标：哪个标签 + 它的左沿（窗口坐标 px）。 */
internal class TabMenuTarget(val id: Int, val anchorLeftPx: Float)

/**
 * 长按标签弹出的「关闭」菜单：同窗玻璃卡，浮在标签条下方、压在包围盒之上。
 * 两项：关闭标签 / 关闭其他标签；点外面任意处或按返回键收起。
 * 入场走 MenuGrowSpring（缩放 0.9 → 1，以左上角为轴）——玻璃件没有透明度通道，只做缩放。
 * 盒内的浅遮罩由 FileBoxApp 画在包围盒里（菜单本身不遮标签条）。
 */
@Composable
internal fun TabCloseMenuLayer(
    backdrop: Backdrop?,
    target: TabMenuTarget?,
    topPx: Float,
    screenWidthPx: Float,
    onClose: () -> Unit,
    onAction: (closeOthers: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = target != null, onBack = onClose)
    val current = target ?: return
    val density = LocalDensity.current
    val grow = remember(current.id) { Animatable(0.9f) }
    LaunchedEffect(current.id) { grow.animateTo(1f, GlassMotion.MenuGrowSpring) }
    var cardSize by remember { mutableStateOf(IntSize.Zero) }
    var layerLeft by remember { mutableFloatStateOf(0f) }
    val edge = with(density) { 8.dp.roundToPx() }
    val foot = with(density) { TabBoxSpec.TabFoot.roundToPx() }
    val x = (current.anchorLeftPx - foot - layerLeft)
        .roundToInt()
        .coerceIn(edge, max(edge, screenWidthPx.roundToInt() - edge - cardSize.width))

    Box(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { layerLeft = it.boundsInWindow().left }
            .pointerInput(Unit) { detectTapGestures { onClose() } }
    ) {
        Column(
            Modifier
                .offset { IntOffset(x, topPx.roundToInt()) }
                .onGloballyPositioned { cardSize = it.size }
                .width(IntrinsicSize.Max)
                .glassSurface(
                    backdrop = backdrop,
                    shape = RoundedCornerShape(16.dp),
                    // 与上下文菜单同一口径：浅色磨砂白膜 / 深色 #1E1E1E 膜，blur 8dp，不描边
                    tint = adaptiveColor(Color(0xB8FFFFFF), Color(0xB81E1E1E)),
                    fallback = adaptiveColor(Color(0xF7FFFFFF), Color(0xF71E1E1E)),
                    layerBlock = {
                        val s = grow.value
                        scaleX = s
                        scaleY = s
                        // 默认缩放中心是卡片中心 c；要让左上角 a 保持不动，补平移 t = (1-s)(a-c)
                        translationX = -(1f - s) * cardSize.width / 2f
                        translationY = -(1f - s) * cardSize.height / 2f
                    },
                    blurDp = 8f,
                )
                // 卡片自身吞掉空白区点击，防止点菜单内部误触发外点关闭
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}
                .padding(vertical = 4.dp)
        ) {
            TabMenuRow(R.drawable.ic_close, "关闭标签") { onAction(false) }
            TabMenuRow(R.drawable.ic_tabs, "关闭其他标签") { onAction(true) }
        }
    }
}

@Composable
private fun TabMenuRow(iconRes: Int, label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(start = 16.dp, end = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = adaptiveColor(Color(0xFF5F6368), Color(0xFFA0A6B0)),
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            fontSize = 14.sp,
            color = GlassInk.Primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
