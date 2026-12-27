package com.example.filebox.ui

import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SweepGradient
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.Shadow

/**
 * 液态玻璃统一口径（经实机验证）。
 *
 * 这些不是随手可调的样式参数：
 * - 顶栏/工具条：vibrancy + blur(2dp) + lens(12,24) + 近透明白膜（0x0A），无高光描边；
 * - 按压：苹果 InteractiveHighlight 口径（白光 0.08 / 径向光晕 0.15 / Duang 0.88）。
 *
 * 已知被否决的口径：lens(24,24) 苹果档实机过糊、重模糊+厚膜显脏——都不要走回去。
 */
/**
 * 边缘光统一口径（2026-11-08）：
 * 白色 + Plus 相加，0.15dp 芯 / 0.8dp 模糊 / alpha 1.0 / 光角 40° / falloff 1.5。
 *
 * 注意 Plus 是相加混合，只在下层有明暗内容的地方显形；纯白底（白卡片、白背景）上看不见，不是参数错。
 */
fun glassHighlight(): Highlight = Highlight(
    width = 0.15f.dp,
    blurRadius = 0.8f.dp,
    alpha = 1.0f,
    style = HighlightStyle.Default(
        color = Color.White,
        blendMode = BlendMode.Plus,
        angle = 40f,
        falloff = 1.5f
    )
)

object GlassSpec {
    /**
     * 背景模糊半径（dp）。
     *
     * 2026-11-07 由 10 → 2.5：10dp 把下方彩色图标糊成一片色斑，透出玻璃后显脏；
     * 实机验证口径（2~2.5dp），清透感靠 lens 折射给，
     * 需要磨砂的浮层（菜单/对话框）单独传 blurDp。
     */
    const val BLUR_DP = 2.5f
    const val LENS_REFRACTION_DP = 12f
    const val LENS_DEPTH_DP = 24f
    const val TINT_ARGB = 0x0AFFFFFF

    /**
     * 深色主膜：白 20%（0x33FFFFFF）。参考暗玻璃口径（Win7 Aero 磨砂感）；
     * 已否决黑膜 + 重模糊的路子（显脏）。只换膜色，blur / lens / 圆角一律不动。
     */
    const val TINT_ARGB_DARK = 0x33FFFFFF
    /**
     * 顶栏 / 剪贴板条 / 搜索胶囊 的白膜：0xA6（65% 白）。
     * 0x0A 膜太透、字发虚 → 顶栏两条用 0xA6（65% 白）膜，字更清晰；深色仍用 [TINT_ARGB_DARK]。
     */
    const val TINT_ARGB_BAR = 0xA6FFFFFF
    const val BAR_CORNER_DP = 16f

    const val PRESS_SPRING_DAMPING = 0.5f
    const val PRESS_SPRING_STIFFNESS = 300f

    /** Duang 缩放系数：v1.25.5 由 0.88 → 0.92（更克制，避免图标跟着跳）。 */
    const val DUANG_SCALE = 0.92f

    /**
     * 按压底的白色不透明度（叠一层纯白圆角底，随弹簧 p 平滑淡入）。
     * v1.25.5：替代原来的"按压玻璃补丁"——那层是第二层玻璃（显脏）+ layerBlock alpha
     * 不生效（按下瞬间全不透明、没有渐入）；白色底不是玻璃，alpha 能正常平滑过渡。
     */
    const val PRESS_FILL_ALPHA = 0.32f

    const val PRESS_LENS_DP = 10f
    const val PRESS_LENS_DEPTH_DP = 14f
    const val PRESS_INNER_SHADOW_DP = 8f
    const val PRESS_WHITE_ALPHA = 0.08f
    const val PRESS_GLOW_ALPHA = 0.15f
    const val PRESS_GLOW_RADIUS_FACTOR = 1.5f

    fun clampProgress(p: Float): Float = p.coerceIn(0f, 1f)

    /** 按压白底的当前不透明度（0 → [PRESS_FILL_ALPHA]）。 */
    fun pressFillAlpha(p: Float): Float = PRESS_FILL_ALPHA * clampProgress(p)

    fun pressLensDp(p: Float): Float = PRESS_LENS_DP * clampProgress(p)
    fun pressLensDepthDp(p: Float): Float = PRESS_LENS_DEPTH_DP * clampProgress(p)
    fun pressInnerShadowDp(p: Float): Float = PRESS_INNER_SHADOW_DP * clampProgress(p)
    fun pressWhiteAlpha(p: Float): Float = PRESS_WHITE_ALPHA * clampProgress(p)
    fun pressGlowAlpha(p: Float): Float = PRESS_GLOW_ALPHA * clampProgress(p)
}

/**
 * 玻璃面前景色（浅色 = 亮玻璃上的深色档；深色 = 深色色板）。
 *
 * v1.26.0：全部改成 `@Composable get()`，按 `isSystemInDarkTheme()` 取两套。
 * 调用点写法不变（仍是 `GlassInk.Blue`），但只能在 Composable（含 Composable 默认参数）里读。
 * 浅色值必须与 1.25.5 逐项一致。
 */
object GlassInk {
    val Primary: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFFE6E6E6) else Color(0xFF2A2A2A)
    val Secondary: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFFA0A6B0) else Color(0xFF555555)
    val Hint: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFF8A8F98) else Color(0xFF7A7A7A)
    val Disabled: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFF5C5F66) else Color(0xFF9E9E9E)
    val Blue: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFF64B5F6) else Color(0xFF1565C0)
    val Orange: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFFFBBF24) else Color(0xFFC2410C)
    val Red: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFFEF5350) else Color(0xFFD32F2F)
}

/**
 * 深浅两套取值：浅色值必须与 1.25.5 逐像素一致，深色值按深色色板。
 * 只用于"膜色 / 底色 / 描边 / 分割线"这类需要换的色；文字与图标统一走 [GlassInk]。
 */
@Composable
fun adaptiveColor(light: Color, dark: Color): Color =
    if (isSystemInDarkTheme()) dark else light

/** 无捕获源（或应急关闭）时的回退底色：浅色与页面渐变底色接近，深色用深底。 */
val GlassFallback = Color(0xF2F7F9FC)
val GlassFallbackDark = Color(0xF216181C)

/**
 * 有 backdrop 时画真玻璃；没有时回退纯色。
 *
 * layerBlock：**玻璃元素做缩放/位移动画必须走这个通道**——库自带采样逆变换补偿，
 * 采样与背景 1:1 对齐；把变换放到外层 graphicsLayer 会让采样按布局矩形取整块，
 * 出现"弹出期间提前透出未盖住的内容"（库源码 TODO 已知缺陷，实测踩过）。
 *
 * 注意（2026-12 反编译核实）：这条通道**只支持 rotationZ / scaleX / scaleY** ——
 * 库把 layerBlock 最终交给 `InverseLayerScope.inverseTransform(...)`，那里只读这三个量做
 * 采样逆变换；`alpha` 设上去**没有任何地方读取**（静默忽略）。所以玻璃件**没有可用的
 * 透明度动画通道**：显隐只能靠"不渲染"，或接受外层 graphicsLayer alpha 的 Plus 高光白雾。
 */
@Composable
fun Modifier.glassSurface(
    backdrop: Backdrop?,
    shape: Shape = RoundedCornerShape(GlassSpec.BAR_CORNER_DP.dp),
    tint: Color? = null,
    /** 无捕获源时的回退底色：null = 按深浅模式自动取（浅 [GlassFallback] / 深 [GlassFallbackDark]）。 */
    fallback: Color? = null,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    tintBrush: Brush? = null,
    /** 背景模糊半径（dp）。对话框需要更强的磨砂感时单独调大，其余保持 2dp 口径 */
    blurDp: Float = GlassSpec.BLUR_DP,
    /**
     * 玻璃的外阴影。null = 沿用库默认（[Shadow.Default]：半径 24dp、下偏 4dp）。
     *
     * 2026-12-13 加：需要"裁剪玻璃但不裁阴影"或"关闭阴影"的场景用得上——
     * 顶栏挖洞裁剪时必须把裁剪框按阴影余量外扩，否则外阴影会被整圈裁掉，
     * 表现为开/关搜索的那一帧整片变亮/变暗（v1.25.3 实测）。
     * 传 `{ Shadow.Default.copy(radius = 0.dp, alpha = 0f) }` 可彻底关闭该件的阴影。
     */
    shadow: (() -> Shadow)? = null,
): Modifier {
    // 膜色/回退底色必须在组合期定好再捕获：drawBackdrop 的 onDrawSurface 是 DrawScope 回调，
    // 那里读不到 isSystemInDarkTheme()。
    val dark = isSystemInDarkTheme()
    val surfaceTint =
        tint ?: if (dark) Color(GlassSpec.TINT_ARGB_DARK) else Color(GlassSpec.TINT_ARGB)
    val surfaceFallback = fallback ?: if (dark) GlassFallbackDark else GlassFallback
    return if (backdrop != null) {
        this.drawBackdrop(
            backdrop = backdrop,
            shape = { shape },
            effects = {
                vibrancy()
                blur(blurDp.dp.toPx())
                lens(GlassSpec.LENS_REFRACTION_DP.dp.toPx(), GlassSpec.LENS_DEPTH_DP.dp.toPx())
            },
            highlight = { glassHighlight() },
            shadow = shadow ?: { Shadow.Default },
            onDrawSurface = { if (tintBrush != null) drawRect(tintBrush) else drawRect(surfaceTint) },
            layerBlock = layerBlock,
        )
    } else {
        val base = if (layerBlock != null) this.graphicsLayer(layerBlock) else this
        base.background(surfaceFallback, shape)
    }
}

/**
 * 静态玻璃质感（无捕获源可用时）：半透明白膜 + 细白边。
 *
 * 用于**捕获层内部**的元素（列表卡片）与独立 Window（Dialog）——
 * 捕获层内上真玻璃 = 自指循环 = 必崩；独立 Window 采不到页面 LayerBackdrop。
 *
 * v1.26.0：膜色/描边改成按深浅模式取（浅 0xCCFFFFFF/0x80FFFFFF，深 0xCC1E1E1E/0x33FFFFFF），
 * 参数默认 null；因此本函数改成 `@Composable`（调用点本来都在 Composable 里）。
 */
@Composable
fun Modifier.glassLook(
    shape: Shape = RoundedCornerShape(14.dp),
    tint: Color? = null,
    borderColor: Color? = null,
    borderWidth: Dp = 1.dp,
): Modifier {
    val dark = isSystemInDarkTheme()
    val fill = tint ?: if (dark) Color(0xCC1E1E1E) else Color(0xCCFFFFFF)
    val stroke = borderColor ?: if (dark) Color(0x33FFFFFF) else Color(0x80FFFFFF)
    return this
        .clip(shape)
        .background(fill, shape)
        .border(borderWidth, stroke, shape)
}

/**
 * 液态玻璃按压键（`LiquidPressKey`，苹果 InteractiveHighlight 口径）：
 * 静止态外观零变化；按下时**纯白圆角底**（[GlassSpec.pressFillAlpha] 随弹簧平滑淡入）
 * + Plus 白光 / 径向光晕 + Duang 0.92 轻回弹。
 *
 * v1.25.5：原来那层"按压玻璃补丁"（`drawBackdrop` + 内阴影 + 增强折射）已删除——
 * 它就是第二层玻璃，叠在顶栏玻璃上 = 一按下去出现一块浅灰圆角斑（显脏）；
 * 而且它的淡入走 `layerBlock` 的 `alpha`，库根本不读（只读 rotation/scale），
 * 表现就是"一按下就全不透明、没有渐入"。白底不是玻璃，`alpha` 可以正常平滑淡入。
 */
@Composable
fun LiquidPressKey(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp? = 40.dp,
    shape: Shape = CircleShape,
    backdrop: Backdrop? = null,
    tint: Color = Color(GlassSpec.TINT_ARGB),
    /**
     * 随按压一起缩放的装饰层（画在按钮内容之上），参数 = 当前 Duang 缩放系数。
     * 用在这个位置而不是外层 graphicsLayer：装饰要跟玻璃/图标的按压缩放完全同步，
     * 且 DrawScope 绘制可以溢出按钮边界（光晕需要），外层 graphicsLayer 会按布局矩形收边。
     */
    overlay: (@Composable BoxScope.(Float) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val active = pressed && enabled
    val p by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = spring(
            dampingRatio = GlassSpec.PRESS_SPRING_DAMPING,
            stiffness = GlassSpec.PRESS_SPRING_STIFFNESS
        ),
        label = "press"
    )
    val scale by animateFloatAsState(
        targetValue = if (active) GlassSpec.DUANG_SCALE else 1f,
        animationSpec = spring(dampingRatio = 0.4f, stiffness = Spring.StiffnessMediumLow),
        label = "duang"
    )
    Box(
        modifier
            .let { m -> if (size != null) m.size(size) else m }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        // 按压底：纯白圆角底（不是玻璃，alpha 能随 p 平滑淡入）。
        // 原来这里是第二层模糊玻璃补丁：叠在顶栏玻璃上显脏（一按就是一块浅灰圆角斑），
        // 而且 layerBlock 的 alpha 不生效（库只读 rotation/scale）——按下瞬间就全不透明、无渐入。
        if (p > 0f) {
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    .background(Color.White.copy(alpha = GlassSpec.pressFillAlpha(p)), shape)
            )
        }
        if (p > 0f) {
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
                    // 白光与径向光晕也必须按按钮形状裁剪：否则 drawRect 会画满整个方形布局，
                    // 在圆角亮底外多出一圈直角矩形亮区（深色模式下 Plus 叠加最明显）。
                    .clip(shape)
                    .drawBehind {
                    drawRect(
                        Color.White.copy(alpha = GlassSpec.pressWhiteAlpha(p)),
                        blendMode = BlendMode.Plus
                    )
                    drawRect(
                        Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = GlassSpec.pressGlowAlpha(p)),
                                Color.Transparent
                            ),
                            center = Offset(this.size.width / 2f, this.size.height / 2f),
                            radius = this.size.minDimension * GlassSpec.PRESS_GLOW_RADIUS_FACTOR
                        ),
                        blendMode = BlendMode.Plus
                    )
                }
            )
        }
        Box(
            Modifier.graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
        ) {
            content()
        }
        // 装饰层（彩虹环 / 光晕）：跟随同一条 press 缩放曲线，绘制可溢出按钮边界
        overlay?.let { decoration ->
            Box(Modifier.matchParentSize()) { decoration(scale) }
        }
    }
}

/**
 * 玻璃工具条容器：一条横向玻璃胶囊。
 * 内容必须放在里面（玻璃自己画背景，形状由外层裁切）。
 *
 * [layerBlock] 透传给 [glassSurface]，**只支持 rotationZ / scaleX / scaleY**：
 * 库只拿这三个量做采样逆变换，`alpha` 即使设上去也没有任何地方读取（静默忽略）。
 * 也就是**玻璃条没有透明度动画通道**：显隐要么"不渲染"，要么接受外层
 * `Modifier.graphicsLayer { alpha }` 把玻璃内部已画好的 `BlendMode.Plus` 白色高光
 * 二次叠加成白雾（透明度越低越明显）。参数本身保留——将来玻璃条要做缩放/位移动画仍走这里。
 */
@Composable
fun GlassBar(
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(GlassSpec.BAR_CORNER_DP.dp),
    /** 膜色：null = 按深浅模式自动取（浅 4% 白 / 深 20% 白），见 [glassSurface]。 */
    tint: Color? = null,
    horizontalPadding: Dp = 6.dp,
    verticalPadding: Dp = 0.dp,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .glassSurface(backdrop = backdrop, shape = shape, tint = tint, layerBlock = layerBlock)
            // 玻璃条是浮层：吞掉落在条上的点击，避免"点玻璃却打开了下面的文件"
            .swallowTaps()
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/**
 * 独立玻璃胶囊图标按钮（原文字胶囊的图标版）。
 *
 * 结构：外面一层胶囊玻璃（常驻），里面是 LiquidPressKey——按下时在胶囊上浮现
 * 瞬时玻璃补丁 + Plus 白光/径向光晕 + Duang 缩放，顶栏按钮同一套按压口径。
 */
@Composable
fun GlassIconPill(
    iconRes: Int,
    onClick: () -> Unit,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    tint: Color = GlassInk.Blue,
    height: Dp = 44.dp,
    iconSize: Dp = 22.dp,
    contentDescription: String? = null,
) {
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier
            .height(height)
            .glassSurface(backdrop = backdrop, shape = shape)
            .swallowTaps(),
        contentAlignment = Alignment.Center
    ) {
        LiquidPressKey(
            onClick = onClick,
            modifier = Modifier.matchParentSize(),
            size = null,
            shape = shape,
            backdrop = backdrop,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(iconSize)
            )
        }
    }
}

/**
 * 玻璃条上的图标键（无底、纯按压反馈），用于条内动作。
 *
 * 图标二选一：
 *  - [iconRes]：项目原有的自绘 vector（`R.drawable.ic_*`）；
 *  - [imageVector]：官方图标库（`androidx.compose.material:material-icons-core`，
 *    如 `Icons.Filled.Search`），非 null 时优先。
 * 两者都不给属于调用方错误：这里直接 require 报出来，而不是等到绘制时
 * 撞 `painterResource(0)` 的 Resources.NotFoundException。
 */
@Composable
fun GlassIconKey(
    iconRes: Int = 0,
    onClick: () -> Unit,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = GlassInk.Blue,
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp,
    contentDescription: String? = null,
    imageVector: ImageVector? = null,
) {
    require(iconRes != 0 || imageVector != null) {
        "GlassIconKey 需要 iconRes 或 imageVector 之一"
    }
    LiquidPressKey(
        onClick = onClick,
        modifier = modifier.size(size),
        enabled = enabled,
        size = null,
        shape = RoundedCornerShape(12.dp),
        backdrop = backdrop,
    ) {
        if (imageVector != null) {
            // 官方图标（material-icons-core）：颜色照样由 Compose 的 tint 给，与自绘 vector 一致
            Icon(
                imageVector = imageVector,
                contentDescription = contentDescription,
                tint = if (enabled) tint else GlassInk.Disabled,
                modifier = Modifier.size(iconSize)
            )
        } else {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                tint = if (enabled) tint else GlassInk.Disabled,
                modifier = Modifier.size(iconSize)
            )
        }
    }
}

/** 圆形玻璃悬浮按钮（右下角 FAB 用）。 */
@Composable
fun GlassFab(
    iconRes: Int,
    onClick: () -> Unit,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    tint: Color = GlassInk.Blue,
    size: Dp = 56.dp,
    iconSize: Dp = 24.dp,
    contentDescription: String? = null,
) {
    Box(
        modifier
            .size(size)
            .glassSurface(backdrop = backdrop, shape = CircleShape, tint = Color(0x33FFFFFF))
            .border(1.dp, Color(0x80FFFFFF), CircleShape)
            .swallowTaps(),
        contentAlignment = Alignment.Center
    ) {
        LiquidPressKey(
            onClick = onClick,
            modifier = Modifier.matchParentSize(),
            size = null,
            shape = CircleShape,
            backdrop = backdrop,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(iconSize)
            )
        }
    }
}
/**
 * 玻璃浮层吞掉自身区域内的点击。
 * 玻璃条浮在列表上方，若不拦截，点在条上的空白处会穿透到下面的条目（触发打开/进入目录）。
 * 子节点（按钮）在事件分发中先于父节点收到并消费，因此按钮不受影响。
 */
fun Modifier.swallowTaps(): Modifier = this.pointerInput(Unit) {
    detectTapGestures { }
}

// ───────────────────────── 彩虹光晕玻璃钮 ─────────────────────────

/**
 * 环带取色：沿圆周首尾同色闭合，色序与 Gemini Thinking 示意一致
 * （左上黄绿 → 上缘青蓝 → 右侧紫 → 下缘品红/橙）。
 */
private val AuroraRingColors = intArrayOf(
    0xFFFF5FA2.toInt(), // 品红
    0xFFFF8A3D.toInt(), // 橙
    0xFFF7C948.toInt(), // 琥珀黄
    0xFF8BE04E.toInt(), // 黄绿
    0xFF35D6C5.toInt(), // 青绿
    0xFF3B9BFF.toInt(), // 蓝
    0xFF8B5CF6.toInt(), // 紫
    0xFFFF5FA2.toInt(), // 回到品红（闭合，避免接缝）
)

private val AuroraRingStops = floatArrayOf(
    0f, 1f / 7f, 2f / 7f, 3f / 7f, 4f / 7f, 5f / 7f, 6f / 7f, 1f
)

/**
 * 彩虹环 + 外光晕的液态玻璃圆钮（效果同 Gemini 的 Thinking 按钮）。
 *
 * 三层叠加，缺一层就不是这个观感：
 *  1. 底层：真玻璃（[glassSurface]，采样页面背景）——玻璃化不能丢；
 *  2. 中层：按钮边缘的锥形渐变环（conic/sweep），每帧按 [spinSeconds] 绕圆心旋转；
 *  3. 外层：同色光晕，由外向内叠多层低透明度描边近似高斯衰减，
 *     不依赖 RenderEffect（API 31+ 才有，本 App minSdk 29）。
 *
 * 环与光晕都画在 [LiquidPressKey] 的 overlay 通道里，按压时跟玻璃一起 Duang 缩放。
 * 组件外框比按钮大 [glowDp]*2，留给光晕；调用方按「外框」算边距即可。
 */
@Composable
fun AuroraGlassFab(
    iconRes: Int,
    onClick: () -> Unit,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    tint: Color = GlassInk.Orange,
    size: Dp = 56.dp,
    iconSize: Dp = 26.dp,
    ringWidth: Dp = 2.dp,
    glowDp: Dp = 12.dp,
    glowStrength: Float = 1f,
    spinSeconds: Int = 7,
    /** 非 null 时环与光晕都用这个纯色（不旋转）；null = 原来的彩虹环。 */
    ringColor: Color? = null,
    /** 玻璃底膜色（叠在采样背景之上）。普通白玻璃 0x33FFFFFF；做色玻璃传同色系半透明。 */
    glassTint: Color = Color(0x33FFFFFF),
    contentDescription: String? = null,
) {
    val density = LocalDensity.current
    val radiusPx = with(density) { (size / 2).toPx() }
    val ringPx = with(density) { ringWidth.toPx() }
    val glowPx = with(density) { glowDp.toPx() }

    // shader 只建一次：每帧重建会产生原生对象垃圾；旋转靠 setLocalMatrix 而不是重建渐变
    val shader = remember(radiusPx) {
        SweepGradient(radiusPx, radiusPx, AuroraRingColors, AuroraRingStops)
    }
    val shaderMatrix = remember { Matrix() }
    val ringPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE } }

    // 纯色环不需要旋转（转了看不出差别），省掉每帧重绘
    val angle: Float = if (ringColor == null) {
        val a by rememberInfiniteTransition(label = "aurora").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(spinSeconds * 1000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "auroraAngle"
        )
        a
    } else {
        0f
    }

    Box(modifier.size(size + glowDp * 2), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(size)
                .glassSurface(
                    backdrop = backdrop,
                    shape = CircleShape,
                    // 与 GlassFab 同口径：圆形钮需要更实的底才不显空
                    tint = glassTint
                )
                .swallowTaps(),
            contentAlignment = Alignment.Center
        ) {
            LiquidPressKey(
                onClick = onClick,
                modifier = Modifier.matchParentSize(),
                size = null,
                shape = CircleShape,
                backdrop = backdrop,
                overlay = { pressScale ->
                    Canvas(Modifier.matchParentSize()) {
                        // this.size 是画布像素尺寸，别写成外层 Dp 参数
                        val center = Offset(this.size.width / 2f, this.size.height / 2f)
                        // 与玻璃/图标同一条 Duang 曲线（不然按压时环会脱开按钮边缘）
                        scale(pressScale, pressScale, center) {
                            if (ringColor == null) {
                                shaderMatrix.setRotate(angle, center.x, center.y)
                                shader.setLocalMatrix(shaderMatrix)
                                ringPaint.shader = shader
                            } else {
                                // 纯色：光晕与主环同色，只靠 alpha 做衰减
                                ringPaint.shader = null
                                ringPaint.color = ringColor.toArgb()
                            }
                            drawIntoCanvas { canvas ->
                                val native = canvas.nativeCanvas
                                // 光晕：由外向内叠若干层半透明描边，平方衰减贴近高斯；
                                // 层数要够密（20 层 / 每层约 1.3dp 宽），否则会看出同心环带
                                val steps = 20
                                val layerWidth = glowPx / steps * 2.2f
                                for (i in steps downTo 1) {
                                    val t = i / steps.toFloat()          // 1 = 最外圈
                                    val falloff = (1f - t) * (1f - t)
                                    ringPaint.alpha =
                                        (255f * 0.34f * glowStrength * falloff).toInt().coerceIn(0, 255)
                                    ringPaint.strokeWidth = layerWidth
                                    native.drawCircle(
                                        center.x,
                                        center.y,
                                        radiusPx + glowPx * t - ringPx / 2f,
                                        ringPaint
                                    )
                                }
                                // 主环：贴着按钮边缘，环宽全在圆内
                                ringPaint.alpha = 255
                                ringPaint.strokeWidth = ringPx
                                native.drawCircle(
                                    center.x,
                                    center.y,
                                    radiusPx - ringPx / 2f,
                                    ringPaint
                                )
                            }
                        }
                    }
                }
            ) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = contentDescription,
                    tint = tint,
                    modifier = Modifier.size(iconSize)
                )
            }
        }
    }
}
