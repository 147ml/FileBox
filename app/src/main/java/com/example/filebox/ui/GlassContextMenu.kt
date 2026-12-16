package com.example.filebox.ui

import android.graphics.Rect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.example.filebox.R
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 上下文菜单 / 排序菜单的玻璃浮层（同窗浮层真玻璃）。
 *
 * 为什么不用 Dialog / Popup：它们是独立 Window，采不到页面内的 LayerBackdrop，
 * 玻璃永远是空的。这里做成根 Box 里的同窗浮层，直接采样列表内容。
 *
 * 动画走 M3 Expressive 弹簧物理（2026-10-24 改）：位置/缩放用 spatial 弹簧（damping 0.75，
 * 允许轻微过冲），透明度与遮罩用 effects 弹簧（临界阻尼，不越界）。用弹簧而非 tween 的
 * 理由是可被打断并保留速度——连点或换锚点时不会抽一下再重来。
 * **缩放与透明度必须走 drawBackdrop 的 layerBlock 通道**——放到外层 graphicsLayer
 * 会让采样按布局矩形取整块，弹出期间提前透出"落位后才该盖住"的内容（库已知缺陷）。
 */
@Composable
fun GlassMenuLayer(
    backdrop: Backdrop?,
    menu: MenuUi?,
    onAction: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var shown by remember { mutableStateOf<MenuUi?>(null) }
    var shownAnchor by remember { mutableStateOf<Rect?>(null) }
    val menuAlpha = remember { Animatable(0f) }
    /** 宽高分开形变：从按钮的扁条长成卡片（等比缩放没有方向感） */
    val growX = remember { Animatable(GlassMotion.MENU_SCALE_X_FROM) }
    val growY = remember { Animatable(GlassMotion.MENU_SCALE_Y_FROM) }
    val scrimAlpha = remember { Animatable(0f) }
    /** 0 = 还停在锚点方向的偏移位，1 = 已滑到终点；只用于入场位移 */
    val slide = remember { Animatable(0f) }

    var menuSize by remember { mutableStateOf(IntSize.Zero) }
    var layerSize by remember { mutableStateOf(IntSize.Zero) }
    var measured by remember { mutableStateOf(false) }
    /** 是否已落位：首次展开直接 snap，之后换锚点才平移 */
    var positioned by remember { mutableStateOf(false) }

    /**
     * 展开中的子菜单入口 id：null = 未展开。
     * 点父项切换（再点同一项 = 收起），菜单数据变化 / 关闭时一律复位。
     */
    var submenuId by remember { mutableStateOf<String?>(null) }

    // 内容同步 + 动画。注意两者放在同一个 effect 里：
    // - 首次出现：0.82 → 1 缩放（spatial 弹簧，过冲到 ~1.01 再回落）+ 淡入 + 12dp 位移
    // - 已展开换锚点（长按另一条）：alpha 不动，只做无过冲的轻微呼吸 + 平移
    // - 收起：缩到 0.86 + 淡出（ExitSpring），遮罩用略慢的 ScrimSpring 收
    LaunchedEffect(menu) {
        val next = menu
        // 菜单数据变化（换锚点 / 选择计数变化 / 关闭）时子菜单一律收起
        submenuId = null
        if (next != null) {
            // 冷启动判定不能只看 shown：快速"关→开"时退场被打断，shown 仍非空但画面已淡出，
            // 若按"换锚点"处理就会从旧位置平移过来（抽搐）。透明度见底就按首次入场重置。
            val coldOpen = shown == null || menuAlpha.value <= 0.01f
            shown = next
            shownAnchor = next.anchor
            if (coldOpen) {
                growX.snapTo(GlassMotion.MENU_SCALE_X_FROM)
                growY.snapTo(GlassMotion.MENU_SCALE_Y_FROM)
                menuAlpha.snapTo(0f)
                slide.snapTo(0f)
                positioned = false   // 复位落位标记：量到尺寸后直接 snap，不播位移动画
            }
            coroutineScope {
                launch { scrimAlpha.animateTo(1f, GlassMotion.ScrimSpring) }
                // coldOpen 之外还要补「alpha 没到 1」：入场过程中内容刷新会取消上一个协程，
                // 不补的话透明度会停在中间值（看起来像半透明残影）
                if (coldOpen || menuAlpha.value < 1f) {
                    launch { menuAlpha.animateTo(1f, GlassMotion.EffectsSpring) }
                }
                // 宽高各自走 MenuGrowSpring：落点干脆、只留一丝回弹
                launch {
                    growX.animateTo(
                        1f,
                        if (coldOpen) GlassMotion.MenuGrowSpring else GlassMotion.MoveSpring
                    )
                }
                launch {
                    growY.animateTo(
                        1f,
                        if (coldOpen) GlassMotion.MenuGrowSpring else GlassMotion.MoveSpring
                    )
                }
                // 位移：从锚点方向 12dp 处推到终点，与缩放共用同一条 spatial 弹簧
                launch { slide.animateTo(1f, GlassMotion.SpatialSpring) }
            }
        } else if (shown != null) {
            coroutineScope {
                launch { menuAlpha.animateTo(0f, GlassMotion.ExitSpring) }
                launch { growX.animateTo(GlassMotion.SCALE_OUT_TO, GlassMotion.ExitSpring) }
                launch { growY.animateTo(GlassMotion.SCALE_OUT_TO, GlassMotion.ExitSpring) }
                launch { scrimAlpha.animateTo(0f, GlassMotion.ScrimSpring) }
            }
            shown = null
            shownAnchor = null
            measured = false
            // 复位定位标记：下次首次展开要"直接落位"，不能从上次的位置平移动画过来
            positioned = false
        }
    }

    val current = shown ?: return
    val density = LocalDensity.current

    // 位置动画：首次量到尺寸后直接落位（不可见，不闪），之后换锚点 200ms 平移
    val targetOffset = remember(current.anchor, menuSize, layerSize) {
        computeMenuOffset(current.anchor, menuSize, layerSize, density)
    }
    val pos = remember { Animatable(IntOffset.Zero, IntOffset.VectorConverter) }
    val ready = measured && menuSize.width > 0 && layerSize.width > 0
    LaunchedEffect(targetOffset, ready) {
        if (!ready) return@LaunchedEffect
        if (!positioned) {
            pos.snapTo(targetOffset)
            positioned = true
        } else {
            pos.animateTo(
                targetOffset,
                tween(GlassMotion.MENU_MOVE_MS, easing = GlassMotion.EmphasizedDecelerate)
            )
        }
    }

    // 缩放中心锚点（换算到卡片坐标）：菜单观感上是"从条目里长出来"的
    val pivotInCardX = (current.anchor.left + current.anchor.right) / 2f - targetOffset.x
    val pivotInCardY = (current.anchor.top + current.anchor.bottom) / 2f - targetOffset.y

    // 入场位移方向：菜单落在锚点下方 → 从上方滑下来；落在上方 → 从下方升上来
    val slideDir = if (targetOffset.y >= current.anchor.bottom) 1f else -1f
    val slidePx = with(density) { GlassMotion.SLIDE_IN_DP.dp.toPx() }

    val layerBlock: GraphicsLayerScope.() -> Unit = {
        val sx = growX.value
        val sy = growY.value
        scaleX = sx
        scaleY = sy
        // 本版本 TransformOrigin 只暴露 packedValue 构造，改用等价手法：
        // 默认缩放中心是卡片中心 c，要让锚点 a 保持不动，补平移 t = (1-s)(a-c)，
        // 数学上等价于"以锚点为原点缩放"，且同样走 layerBlock（采样逆变换对齐）。
        // 宽高分开缩放时两轴各算各的，锚点仍然保持不动。
        translationX = (1f - sx) * (pivotInCardX - menuSize.width / 2f)
        translationY = (1f - sy) * (pivotInCardY - menuSize.height / 2f) -
            (1f - slide.value) * slideDir * slidePx
        alpha = if (ready) menuAlpha.value else 0f
    }

    Box(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { layerSize = it.size }
            // 点空白处关闭；点击事件不透传到下面的列表
            .pointerInput(Unit) { detectTapGestures { onDismiss() } }
    ) {
        // 遮罩：压暗背景并拦截触摸
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = scrimAlpha.value }
                .background(Color(GlassMotion.SCRIM_ARGB))
        )

        Box(
            Modifier
                .offset { pos.value }
                .widthIn(max = 320.dp)
                .onGloballyPositioned {
                    menuSize = it.size
                    measured = true
                }
                // 卡片自身吞掉空白区点击，防止点菜单内部误触发外点关闭
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}
                .glassSurface(
                    backdrop = backdrop,
                    shape = RoundedCornerShape(16.dp),
                    // 浅色磨砂：0xB8 白膜压住下方彩色列表，字才干净。
                    // 原来是 0x59（35% 白）——太透，彩色图标透上来跟文字互相干扰，看着脏。
                    // 深色：0xB8 的 #1E1E1E 膜（只换膜色，blur/圆角/无描边口径不动）。
                    tint = adaptiveColor(Color(0xB8FFFFFF), Color(0xB81E1E1E)),
                    fallback = adaptiveColor(Color(0xF7FFFFFF), Color(0xF71E1E1E)),
                    layerBlock = layerBlock,
                    blurDp = 8f,
                )
                // 不描边：玻璃件描边显脏（实机验证的统一玻璃规范）
        ) {
            // 宽度按文字自适应：IntrinsicSize.Max 让整卡取「最宽一行」
            // 的固有宽度，行本身仍 fillMaxWidth 保持点击区一致；上限 320dp 由外层 widthIn 兜住。
            Column(Modifier.width(IntrinsicSize.Max)) {
                // 标题只在有内容时显示；关闭键已去掉——点卡片外任意处就能关，
                // 空标题 + X 的头部白占一块高度（排序菜单就是空标题）
                if (current.header.isNotEmpty()) {
                    MenuHeader(current.header)
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = adaptiveColor(Color(0x14000000), Color(0x1FFFFFFF))
                    )
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    current.items.forEach { item ->
                        if (!item.singleOnly || current.selectionCount <= 1) {
                            MenuRow(item) {
                                if (item.children.isNotEmpty()) {
                                    // 子菜单入口：点一次展开、再点一次收起
                                    submenuId = if (submenuId == item.id) null else item.id
                                } else {
                                    submenuId = null
                                    onAction(item.id)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 二级菜单：与主菜单同屏、压住主菜单左缘一截（双卡片做法）。
        // 放在主卡片之后声明 → z 序更高，盖住重叠区。
        val subParent = current.items.firstOrNull { it.id == submenuId }
        if (subParent != null && subParent.children.isNotEmpty() && menuSize.width > 0) {
            SubMenuCard(
                items = subParent.children,
                parentOffset = pos.value,
                parentSize = menuSize,
                layerSize = layerSize,
                backdrop = backdrop,
                onAction = { id ->
                    submenuId = null
                    onAction(id)
                },
                density = density,
            )
        }
    }
}

/** 菜单标题行（只有带标题的菜单才渲染，如选中的文件名）。关闭键已移除，点卡片外关闭。 */
@Composable
private fun MenuHeader(header: String) {
    Text(
        text = header,
        fontSize = 12.sp,
        color = GlassInk.Secondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp)
    )
}

@Composable
private fun MenuRow(item: MenuItemUi, onClick: () -> Unit) {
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
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (item.iconRes != 0) {
            Icon(
                painter = painterResource(item.iconRes),
                contentDescription = null,
                tint = if (item.danger) GlassInk.Red else adaptiveColor(Color(0xFF5F6368), Color(0xFFA0A6B0)),
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(14.dp))
        }
        Text(
            text = item.label,
            fontSize = 15.sp,
            color = if (item.danger) GlassInk.Red else GlassInk.Primary,
            fontWeight = if (item.danger) FontWeight.Normal else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 二级菜单卡片：从主菜单旁滑出、压住主菜单一截（双卡片口径）。
 * 左侧空间不够时改到主菜单右侧；垂直底部对齐主菜单。
 * 玻璃件不能做透明度淡入（外层 alpha 会让 Plus 高光发白雾），入场只走缩放。
 */
@Composable
private fun SubMenuCard(
    items: List<MenuItemUi>,
    parentOffset: IntOffset,
    parentSize: IntSize,
    layerSize: IntSize,
    backdrop: Backdrop?,
    onAction: (String) -> Unit,
    density: androidx.compose.ui.unit.Density,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val grow = remember { Animatable(0.92f) }
    LaunchedEffect(Unit) {
        grow.animateTo(1f, GlassMotion.MenuGrowSpring)
    }
    val offset = remember(parentOffset, parentSize, size, layerSize) {
        computeSubmenuOffset(parentOffset, parentSize, size, layerSize, density)
    }
    Box(
        Modifier
            .offset { offset }
            .widthIn(max = 320.dp)
            .onGloballyPositioned { size = it.size }
            // 吞掉卡片空白区点击，避免误触外点关闭
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {}
            .glassSurface(
                backdrop = backdrop,
                shape = RoundedCornerShape(16.dp),
                tint = adaptiveColor(Color(0xB8FFFFFF), Color(0xB81E1E1E)),
                fallback = adaptiveColor(Color(0xF7FFFFFF), Color(0xF71E1E1E)),
                layerBlock = {
                    scaleX = grow.value
                    scaleY = grow.value
                },
                blurDp = 8f,
            )
    ) {
        Column(Modifier.width(IntrinsicSize.Max)) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                items.forEach { item ->
                    MenuRow(item) { onAction(item.id) }
                }
            }
        }
    }
}

/**
 * 子菜单位置：首选主菜单左侧（右缘压住主菜单左缘一截）；放不下改右侧；
 * 垂直底部对齐主菜单，最后夹紧到窗口边距内。
 */
private fun computeSubmenuOffset(
    parentOffset: IntOffset,
    parentSize: IntSize,
    subSize: IntSize,
    layer: IntSize,
    density: androidx.compose.ui.unit.Density,
): IntOffset {
    if (subSize.width <= 0 || layer.width <= 0) return IntOffset.Zero
    val edge = with(density) { 12.dp.roundToPx() }
    val overlap = with(density) { 10.dp.roundToPx() }
    var x = parentOffset.x + overlap - subSize.width
    if (x < edge) {
        // 左侧放不下 → 摆到主菜单右侧，同样压住一截
        x = parentOffset.x + parentSize.width - overlap
    }
    x = x.coerceIn(edge, max(edge, layer.width - edge - subSize.width))
    var y = parentOffset.y + parentSize.height - subSize.height
    y = y.coerceIn(edge, max(edge, layer.height - edge - subSize.height))
    return IntOffset(x, y)
}

/**
 * 菜单位置：优先放在锚点下方；下方不够且上方更宽裕时翻到上方；水平与条目左缘对齐并夹紧在窗口内。
 * 边距 12dp、与锚点间距 12dp（底部 dock 弹出的菜单要留呼吸空间，2026-10-24 由 6dp 调大）。
 */
private fun computeMenuOffset(
    anchor: Rect,
    menuSize: IntSize,
    layer: IntSize,
    density: androidx.compose.ui.unit.Density,
): IntOffset {
    if (menuSize.width <= 0 || layer.width <= 0) return IntOffset.Zero
    val edge = with(density) { 12.dp.roundToPx() }
    val gap = with(density) { 12.dp.roundToPx() }
    val w = min(menuSize.width, layer.width - edge * 2)
    val h = menuSize.height

    val spaceBelow = layer.height - edge - (anchor.bottom + gap)
    val spaceAbove = anchor.top - gap - edge
    val below = spaceBelow >= h || spaceBelow >= spaceAbove
    var y = if (below) anchor.bottom + gap else anchor.top - gap - h
    y = y.coerceIn(edge, max(edge, layer.height - edge - h))
    val x = anchor.left.coerceIn(edge, max(edge, layer.width - edge - w))
    return IntOffset(x, y)
}
