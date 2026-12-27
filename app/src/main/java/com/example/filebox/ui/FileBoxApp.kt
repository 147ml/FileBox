package com.example.filebox.ui

import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import android.graphics.Canvas
import android.view.View
import android.widget.EdgeEffect
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.shadow.Shadow
import com.example.filebox.R
import java.io.File

/** 页面渐变的终点（px，与 v1.25.5 逐值一致）：盒子背景与活动标签实底共用。 */
internal val PageGradientEnd = Offset(1400f, 2400f)

/**
 * 页面渐变底：给玻璃提供"可透的底料"，纯平色会让玻璃看起来像塑料。
 *
 * v1.26.0：两套底料。浅色与 1.25.5 完全一致；深色用深蓝黑渐变（#14161A → #1A1C22 → #131519），
 * 让深色下的白膜玻璃有明暗层次、不至于糊成一块灰。
 * v1.37.0 改成取色函数：盒内背景（起点 = 盒子左上角）和活动标签实底（同一坐标系）各建一次 Brush。
 */
@Composable
internal fun pageGradientColors(): List<Color> =
    if (isSystemInDarkTheme()) {
        listOf(
            Color(0xFF14161A),
            Color(0xFF1A1C22),
            Color(0xFF131519),
        )
    } else {
        listOf(
            Color(0xFFEAF1FA),
            Color(0xFFF6F1FA),
            Color(0xFFE8F2F8),
        )
    }

@Composable
private fun pageBackground(): Brush =
    Brush.linearGradient(colors = pageGradientColors(), start = Offset(0f, 0f), end = PageGradientEnd)

/**
 * 包围盒裁剪形状：四角自适应圆角（[TabBoxSpec.boxRadiusFor]，四角统一）；底边比容器底再内缩 [TabBoxSpec.BoxMargin]，
 * 使盒底与左右边距同为 4dp（小白条在盒内，盒底框露在小白条下面）。
 * 用内缩形状而不给容器加底 padding：盒内 bottomInset 锚点保持原绝对位置不动。
 * [radiusPx] 与 [TabBoxGeometry.boxRadiusPx] 必须同源（同一 px 值），否则裁剪与描边/投影会错位。
 */
private class TabBoxShape(private val radiusPx: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val bottomInset = with(density) { TabBoxSpec.BoxMargin.toPx() }
        return Outline.Rounded(
            RoundRect(
                Rect(0f, 0f, size.width, size.height - bottomInset),
                CornerRadius(radiusPx),
            )
        )
    }
}

/**
 * 文件盒子首页（液态玻璃版，v1.37.0 多标签页）。
 *
 * 结构（自下而上，几何口径见 [TabBoxSpec]；圆角按窗口短边自适应 22dp@384dp）：
 *  - 外层底色 → 包围盒投影 → **包围盒**（裁圆角、四周留 4dp）→ 活动标签实底 → 标签条
 *    → 标签描边 → 盒内浮层（菜单 / 对话框 / 进度）→ 标签长按菜单。
 *  - **包围盒里面就是原来的界面**，一帧没动：
 *    内容捕获层（渐变底 + RecyclerView）+ 玻璃浮层。AndroidView 的绘制不进 Compose
 *    的 GraphicsLayer 录制，所以用自定义 onDraw「drawContent() + 手动补画 RecyclerView」；
 *    列表先录进专属 rvLayer 再嵌入（系统拉伸回弹是 RenderNode.stretch 畸变，会落到
 *    「当前画布宿主的 RenderNode」上，录进 rvLayer 才不会连背景一起拉，玻璃得以同步拉伸）；
 *    滚动 / 数据变化 / 回弹动画都会触发采样重录（否则玻璃后面的画面会冻结）。
 *  - 全部玻璃浮层在捕获层**之外**（玻璃元素在采样层内 = 自指循环 = 必崩）。
 *  - 盒内浮层（上下文菜单 / 对话框 / 进度卡）仍按窗口坐标定位，只在绘制时裁到包围盒内：
 *    遮罩与卡片出不了盒子，标签条始终看得出是个「窗口边框」。
 */
@Composable
fun FileBoxApp(
    state: FileBoxUiState,
    actions: FileBoxActions,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    // 普通 holder（不是 MutableState）：AndroidView.factory 在布局阶段执行，
    // 在里面写 snapshot state 会在组合期触发写入，改用普通引用 + LaunchedEffect 通知
    val recyclerRef = remember { RecyclerRef() }

    // ── 玻璃采样源：Compose 内容 + RecyclerView 画面 ──
    // RecyclerView 先录进专属离屏层 rvLayer，再整体嵌入捕获层。
    // 系统拉伸回弹（RenderNode.stretch 距离场畸变）由 EdgeEffect.draw 设到「当前画布
    // 宿主的 RenderNode」上：若直接 rv.draw(捕获层画布)，整个捕获层（含背景渐变）会被
    // 一起拉伸——旧版「回弹时玻璃错位」的根源。录进 rvLayer 后 stretch 只作用于列表内容，
    // 玻璃采样嵌套层时按其属性栅格化，玻璃与屏幕同步拉伸。
    val rvLayer = rememberGraphicsLayer()
    val backdropOnDraw: ContentDrawScope.() -> Unit = remember {
        {
            drawContent()
            recyclerRef.view?.let { rv ->
                if (rv.width > 0 && rv.height > 0) {
                    rvLayer.record(IntSize(rv.width, rv.height)) {
                        rv.draw(drawContext.canvas.nativeCanvas)
                    }
                    drawLayer(rvLayer)
                }
            }
        }
    }
    val backdrop = rememberLayerBackdrop(onDraw = backdropOnDraw)

    // ── 系统栏 inset：标签条贴在状态栏下面，盒底离屏幕底 BoxMargin 把小白条包在盒内 ──
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val stripState = remember { TabStripState() }
    var tabMenu by remember { mutableStateOf<TabMenuTarget?>(null) }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val boxTop = statusTop + TabBoxSpec.StripTopPad + TabBoxSpec.TabHeight
        // 盒底离屏幕底 BoxMargin（与左右同距 4dp）：小白条在盒内，盒底框露在小白条下面；
        // TabBoxShape 底边按同一距离内缩，盒内容裁剪与投影 / 描边几何完全对齐
        val boxBottomInset = TabBoxSpec.BoxMargin
        // 列表 / 底部悬浮件离手势条 inset 的让位（保持 1.37.0 之前相对屏幕底的绝对位置）
        val bottomInset = navBottom + TabBoxSpec.BoxBottomGap
        val usable = TabBoxSpec.usableWidth(maxWidth)
        // 圆角按窗口短边自适应（configuration 的屏幕宽高，不受 IME 缩窗影响）；
        // 盒内容裁剪与 TabBoxGeometry 共用同一个 px，避免裁剪/描边/投影错位。
        val configuration = LocalConfiguration.current
        val boxShortSide = minOf(
            configuration.screenWidthDp,
            configuration.screenHeightDp,
        ).dp
        val boxRadiusPx = with(density) { TabBoxSpec.boxRadiusFor(boxShortSide).toPx() }
        val boxShape = remember(boxRadiusPx) { TabBoxShape(boxRadiusPx) }
        val geometry = TabBoxGeometry(
            widthPx = with(density) { maxWidth.toPx() },
            stripTopPx = with(density) { (statusTop + TabBoxSpec.StripTopPad).toPx() },
            tabsLeftPx = with(density) { TabBoxSpec.TabsLeft.toPx() },
            tabsUsablePx = with(density) { usable.roundToPx().toFloat() },
            boxLeftPx = with(density) { TabBoxSpec.BoxMargin.toPx() },
            boxTopPx = with(density) { boxTop.toPx() },
            boxRightPx = with(density) { (maxWidth - TabBoxSpec.BoxMargin).toPx() },
            boxBottomPx = with(density) { (maxHeight - boxBottomInset).toPx() },
            boxRadiusPx = boxRadiusPx,
            tabRadiusPx = with(density) { TabBoxSpec.TabRadius.toPx() },
            tabFootPx = with(density) { TabBoxSpec.TabFoot.toPx() },
            tabGapPx = with(density) { TabBoxSpec.TabGap.toPx() },
            fillDepthPx = with(density) { 3.dp.toPx() },
        )
        // 列表顶部避让（盒内坐标）：玻璃区占位，剪贴板条出现时再让一行；
        // 底部避让：盒底离屏幕底 4dp，导航栏 inset + 原盒底让出的 8dp + 24dp 余量补进 padding
        val barsHeight = TabBoxSpec.BoxListTopPad +
            if (state.clipboardLabel != null) TabBoxSpec.ClipboardBarExtra else 0.dp
        val topPadPx = with(density) { barsHeight.roundToPx() }
        val bottomPadPx = with(density) {
            (bottomInset + TabBoxSpec.BoxListBottomPad).roundToPx()
        }
        // 长按标签菜单时只压暗盒内（标签条保持明亮）
        val tabMenuScrim = adaptiveColor(Color(0x1A0B1220), Color(0x29000000))
        val tabMenuScrimA by animateFloatAsState(
            if (tabMenu != null) 1f else 0f,
            tween(180),
            label = "tabMenuScrim"
        )

        Box(Modifier.fillMaxSize()) {
            // ── 外层底色 + 包围盒投影 ──
            ChromeBackground(Modifier.fillMaxSize())
            TabBoxShadowLayer(geometry, stripState, Modifier.fillMaxSize())

            // ── 包围盒：里面就是原来的界面 ──
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(
                        start = TabBoxSpec.BoxMargin,
                        end = TabBoxSpec.BoxMargin,
                        top = boxTop,
                    )
                    .clip(boxShape)
            ) {
                // ── 内容捕获层 ──
                // 纸面必须挂在本节点的 modifier 链上（layerBackdrop 之后）才进采样层：
                // 纸面只做子组件时采样区大面积透明 → 真身透出/重影/折射无对象（实锤）
                Box(
                    Modifier
                        .fillMaxSize()
                        .layerBackdrop(backdrop)
                        .background(pageBackground())
                        .drawWithContent {
                            state.scrollTick
                            drawContent()
                        }
                ) {
                    FileRecycler(
                        state = state,
                        actions = actions,
                        recyclerRef = recyclerRef,
                        topPadPx = topPadPx,
                        bottomPadPx = bottomPadPx,
                    )
                    EmptyState(state.listEmpty, state.searchEmpty, bottomInset)
                }

                // ── 玻璃浮层：顶部（顶栏 / 剪贴板）──
                Column(
                    Modifier
                        .align(Alignment.TopCenter)
                        // 条太贴盒沿会显得局促 → 四边留白统一 8dp（原 4dp）；宽度随之收窄 8dp
                        .padding(horizontal = TopNavInset)
                        .padding(top = TopNavInset)
                ) {
                    TopNavGlass(state, actions, backdrop)
                    Spacer(Modifier.height(6.dp))
                    state.clipboardLabel?.let { label ->
                        ClipboardGlass(label, backdrop, actions::onPaste, actions::onClearClipboard)
                        Spacer(Modifier.height(6.dp))
                    }
                }

                // ── 分享暂存：盒内右下角竖排，取消在保存的正上方（同一中轴线）──
                // 保存＝彩虹环玻璃钮；取消＝红色玻璃（纯红环 + 同色光晕，不转），语义上区别于主操作。
                // 外框比本体大 glowDp，边距/间距都按外框算：盒底离屏幕底 4dp 后，
                // 底部再让出 bottomInset（导航栏 inset + 8dp），保持原来离盒底 12dp 的视觉位置：
                // 本体离屏幕底 12dp + bottomInset，取消光晕 9 + 间距 4 + 保存光晕 12 = 25dp。
                if (state.shareLabel != null) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 4.dp, bottom = bottomInset + 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        AuroraGlassFab(
                            iconRes = R.drawable.ic_close,
                            onClick = actions::onDiscardShare,
                            backdrop = backdrop,
                            tint = GlassInk.Red,
                            size = 40.dp,
                            iconSize = 18.dp,
                            ringWidth = 1.5.dp,
                            glowDp = 9.dp,
                            glowStrength = 0.55f,
                            spinSeconds = 10,
                            ringColor = GlassInk.Red,
                            glassTint = Color(0x33D32F2F),
                            contentDescription = "取消分享"
                        )
                        AuroraGlassFab(
                            iconRes = R.drawable.ic_save,
                            onClick = actions::onSaveShare,
                            backdrop = backdrop,
                            tint = GlassInk.Orange,
                            size = 56.dp,
                            iconSize = 26.dp,
                            contentDescription = "保存到此处"
                        )
                    }
                }

                // ── 底部选中悬浮条 ──
                state.hud?.let { hud ->
                    SelectionHud(
                        hud = hud,
                        backdrop = backdrop,
                        onOpenMenu = actions::onHudOpenMenu,
                        onClear = actions::onHudClear,
                        onSelectAll = actions::onHudSelectAll,
                        onCopy = actions::onHudCopy,
                        onCut = actions::onHudCut,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = bottomInset + 16.dp)
                    )
                }

                // ── 长按标签菜单的浅遮罩：只盖盒内，纯色可以走透明度 ──
                if (tabMenuScrimA > 0.01f) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = tabMenuScrimA }
                            .background(tabMenuScrim)
                    )
                }
            }

            // ── 活动标签实底 + 包围盒描边（压住盒沿、托在标签文字下面）──
            TabBoxFillLayer(geometry, stripState, Modifier.fillMaxSize())

            // ── 标签条 ──
            TabStrip(
                tabs = state.tabs,
                strip = stripState,
                usable = usable,
                onTabClick = actions::onTabClick,
                onTabLongPress = { id, left ->
                    // 只剩 1 个标签时没有可关的东西：交给业务侧提示，不弹菜单
                    if (state.tabs.size > 1) {
                        tabMenu = TabMenuTarget(id, left)
                    } else {
                        actions.onTabClose(id)
                    }
                },
                onTabNew = actions::onTabNew,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(y = statusTop + TabBoxSpec.StripTopPad)
                    .fillMaxWidth()
                    .height(TabBoxSpec.TabHeight),
            )
            TabBoxStrokeLayer(geometry, stripState, Modifier.fillMaxSize())

            // ── 最上层：盒内浮层（菜单 / 对话框 / 进度，都必须在捕获层之外）──
            // 锚点仍是窗口坐标，只在绘制时裁到包围盒内
            Box(Modifier.fillMaxSize().clipToTabBox(geometry)) {
                // 菜单展开时不被遮罩压暗，悬浮条仍画在它下面但按钮照常可点（HUD 在盒内、菜单层在盒外之上）
                GlassMenuLayer(
                    backdrop = backdrop,
                    menu = state.menu,
                    onAction = actions::onMenuAction,
                    onDismiss = actions::onMenuDismissed,
                )
                GlassDialogLayer(
                    backdrop = backdrop,
                    dialog = state.dialog,
                    onConfirm = actions::onDialogConfirm,
                    onDismiss = actions::onDialogDismiss,
                    onSettingsToggle = actions::onToggleShowHidden,
                    onZipConfirm = actions::onZipConfirm,
                    onUnzipConfirm = actions::onUnzipConfirm,
                    onPickDir = actions::onPickDir,
                    onDirEnter = actions::onDirEnter,
                    onDirUp = actions::onDirUp,
                    onDirConfirm = actions::onDirConfirm,
                    onDirCancel = actions::onDirCancel,
                )
                GlassProgressLayer(backdrop = backdrop, progress = state.progress)
            }

            // ── 标签长按菜单：压在一切之上 ──
            TabCloseMenuLayer(
                backdrop = backdrop,
                target = tabMenu,
                topPx = geometry.boxTopPx + with(density) { 6.dp.toPx() },
                screenWidthPx = geometry.widthPx,
                onClose = { tabMenu = null },
                onAction = { closeOthers ->
                    val id = tabMenu?.id
                    tabMenu = null
                    if (id != null) {
                        if (closeOthers) actions.onTabCloseOthers(id) else actions.onTabClose(id)
                    }
                },
            )
        }
    }
}

/** 把绘制裁到包围盒的圆角矩形内（事件分发不变）：盒内浮层的遮罩与卡片都出不了盒子。 */
private fun Modifier.clipToTabBox(g: TabBoxGeometry): Modifier = drawWithContent {
    clipPath(g.boxPath()) { this@drawWithContent.drawContent() }
}

@Composable
private fun FileRecycler(
    state: FileBoxUiState,
    actions: FileBoxActions,
    recyclerRef: RecyclerRef,
    topPadPx: Int,
    bottomPadPx: Int,
) {
    val hostView = LocalView.current
    AndroidView(
        factory = { ctx ->
            RecyclerView(ctx).apply {
                layoutManager = LinearLayoutManager(ctx)
                setHasFixedSize(true)
                itemAnimator = DefaultItemAnimator().apply {
                    // 全量 notifyDataSetChanged 会触发每条 change 渐变，中断时残留半透明；
                    // 与旧实现一致，关掉 change 动画
                    supportsChangeAnimations = false
                }
                clipToPadding = false
                setBackgroundColor(0)
                setPadding(0, topPadPx, 0, bottomPadPx)
                // 回弹用系统原装效果（Android 12+ 拉伸 / 旧版光晕），物理手感与原生完全一致。
                // 拉伸不产生滚动事件，onScrolled 监听不到 → 由 GlassSyncEdgeEffect 在效果
                // 动画期间驱动宿主整树重绘，采样端 rvLayer 同帧重录（玻璃同步拉伸）。
                // ⚠️ 2026-11-07 关掉过度滚动：屏幕上的列表走系统 RenderNode.stretch 拉伸，
                // 而玻璃采样是另画一份的，两条路径拉伸相位对不齐 —— 多拉一下玻璃里的画面
                // 就和外面的列表错位（实机观察）。关掉后列表到顶/底停住，玻璃永不错位。
                overScrollMode = View.OVER_SCROLL_NEVER
                edgeEffectFactory = object : RecyclerView.EdgeEffectFactory() {
                    override fun createEdgeEffect(view: RecyclerView, direction: Int): EdgeEffect =
                        GlassSyncEdgeEffect(view) { hostView.invalidate() }
                }
                // 滚动时直接重绘宿主（同帧）：走 Compose state 要等下一帧才生效，
                // 玻璃采样永远晚一帧——表现就是「玻璃里的图案比列表慢半拍」
                addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                        hostView.invalidate()
                    }
                })
            }.also { rv ->
                recyclerRef.view = rv
                // factory 在布局阶段执行：直接 setAdapter 会触发 requestLayout，
                // post 到消息队列既避开布局期，也不依赖 LaunchedEffect 的执行时机
                // （之前用 LaunchedEffect(Unit) 取 ref，若 effect 先于首次布局跑就会永久空列表）
                rv.post { actions.onRecyclerReady(rv) }
            }
        },
        update = { rv ->
            // 仅在 inset 真变化时改 padding：每次重组都设一次会触发无谓的 requestLayout
            if (rv.paddingTop != topPadPx || rv.paddingBottom != bottomPadPx) {
                rv.setPadding(0, topPadPx, 0, bottomPadPx)
            }
        },
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun EmptyState(listEmpty: Boolean, searchEmpty: Boolean, bottomInset: Dp = 0.dp) {
    val emptyAlpha by animateFloatAsState(if (listEmpty) 1f else 0f, tween(200), label = "emptyAlpha")
    if (emptyAlpha > 0.01f) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { this.alpha = emptyAlpha }
                // 顶部玻璃条会盖住列表顶端，空态文字相应下沉
                // 底部让出原盒底到屏幕底的距离，空态中心保持在原盒内容区中心
                .padding(top = TabBoxSpec.BoxListTopPad, bottom = bottomInset),
            contentAlignment = Alignment.Center
        ) {
            // 两种空态：搜索有词但一条没匹配上 →「没有匹配的文件」；
            // 平时的空文件夹（没在搜索 / 搜索词为空）→「此文件夹为空」。
            // 判据由业务侧给出（MainActivity.applySearchFilter → ui.searchEmpty），UI 不自己推断。
            Text(
                text = if (searchEmpty) "没有匹配的文件" else "此文件夹为空",
                color = GlassInk.Hint,
                fontSize = 16.sp
            )
        }
    }
}

// ───────────────────────── 顶栏（面包屑 + 新建 / 搜索 / 设置 / 排序） ─────────────────────────

/** 顶栏单行高度：常态顶栏条与搜索胶囊同高（展开时两者严格重合，不会跳高度）。 */
private val NavBarHeight = 44.dp

/**
 * 顶栏 / 剪贴板条 距包围盒边缘的留白（四边统一）。
 * 由 BoxMargin（4dp）放大到 8dp——条太贴盒沿会显得局促；宽度随之收窄 8dp。
 * [TabBoxSpec.BoxListTopPad] = 8 + 44 + 12 同步跟着改。
 */
private val TopNavInset = 8.dp

/**
 * 顶栏右侧 4 个动作键的宽度修正：`GlassIconKey` 默认是 40dp 方键，这里只把宽度收窄到 36dp、
 * 高度仍 40dp（Compose modifier 顺序：外层 `width(36.dp)` 收紧约束，内层 `size(40.dp)` 的 40
 * 被夹进 36 宽 → 实得 36×40）。图标间视觉空白 40−20=20dp → 36−20=16dp，4 键共让出 16dp 给面包屑。
 */
private val TopNavKeyModifier = Modifier.width(36.dp)

/**
 * 搜索胶囊完全收起时的宽度 = 顶栏搜索键的格子宽（[TopNavKeyModifier]：宽 36dp、高 40dp）。
 * 与放大镜热区同宽：p = 0 时胶囊正好压在图标格上，不会比图标格多出 4dp 而压到「设置」键。
 */
private val SearchCollapsedWidth = 36.dp

/** 搜索内容在进度 p 的 0.35 → 1 段淡入（窄胶囊时圆头会把文字切掉）。 */
private const val SearchContentFadeStart = 0.35f

/**
 * 顶栏 / 剪贴板条 / 搜索胶囊 共用的条膜色：浅色走 [GlassSpec.TINT_ARGB_BAR]（0xA6 白），
 * 深色仍走 [GlassSpec.TINT_ARGB_DARK]（20% 白）。
 * 0x0A 膜太透、字发虚 → 这两条改用 0xA6（65% 白）膜，字更清晰。
 */
@Composable
private fun barGlassTint(): Color =
    if (isSystemInDarkTheme()) Color(GlassSpec.TINT_ARGB_DARK) else Color(GlassSpec.TINT_ARGB_BAR)

/**
 * 胶囊整体的透明度窗口（进度 p）：
 * p ≥ [SearchCapsuleFadeTo]（0.08）全实，p ≤ [SearchCapsuleFadeFrom]（0.02）全透明，
 * 中间 0.06 的行程里溶掉。这一段胶囊宽约 43~63dp（384dp 屏：p=0.02 时约 43dp、p=0.08 时约 63dp），
 * 基本还压在放大镜格里，不会拖成"顶栏已经回来、右上角还有一块亮斑在慢慢化掉"的尾巴。
 */
private const val SearchCapsuleFadeFrom = 0.02f
private const val SearchCapsuleFadeTo = 0.08f

/** 顶栏与搜索胶囊共用的圆角：16dp（[GlassSpec.BAR_CORNER_DP]），两边同形、铺满时边缘完全重合。 */
private val NavBarCorner = GlassSpec.BAR_CORNER_DP.dp

/** 搜索胶囊形状：与顶栏条同圆角（v1.25.3 由半圆胶囊头改成 16dp，两边形状统一）。 */
private val SearchCapsuleShape = RoundedCornerShape(NavBarCorner)

/**
 * 搜索胶囊某一帧的几何与整体透明度（单位 px，相对顶栏容器左边界）。
 *
 * **顶栏挖洞与胶囊本体必须共用 [capsuleFrame] 这一份公式**：洞的矩形要和胶囊逐帧完全重合，
 * 两处各写一遍迟早走样，一走样就是半层玻璃的接缝。
 */
private class CapsuleFrame(
    /** 胶囊左边界（px）。 */
    val leftPx: Float,
    /** 胶囊宽度（px）。 */
    val widthPx: Float,
    /** 胶囊整体透明度（0..1，窗口见 [SearchCapsuleFadeFrom] / [SearchCapsuleFadeTo]）。 */
    val alpha: Float,
) {
    /** 洞宽 = 胶囊宽 × 整体透明度：胶囊淡出时洞同步收掉，不留"玻璃没了洞还在"的黑缝。 */
    val holeWidthPx: Float get() = widthPx * alpha

    /** 洞的水平中心 = 胶囊中心：收缩时洞不会往左/往右偏。 */
    val centerXPx: Float get() = leftPx + widthPx / 2f
}

/** 由进度 p 与几何基准算出胶囊当前帧的几何 / 透明度（px）。 */
private fun capsuleFrame(
    p: Float,
    iconLeftPx: Float,
    barWidthPx: Float,
    collapsedWidthPx: Float,
): CapsuleFrame {
    val left = iconLeftPx * (1f - p)
    val width = collapsedWidthPx + (barWidthPx - collapsedWidthPx) * p
    val alpha = ((p - SearchCapsuleFadeFrom) / (SearchCapsuleFadeTo - SearchCapsuleFadeFrom))
        .coerceIn(0f, 1f)
    return CapsuleFrame(left, width, alpha)
}

/**
 * 单行顶栏：面包屑在左，新建 / 搜索 / 设置 / 排序贴最右。
 * 一条玻璃胶囊装下全部动作；面包屑超宽时在中段横向滚动，两端按钮固定。
 *
 * 搜索（v1.25.0）：放大镜与其它顶栏键同款（[GlassIconKey]），与「设置」同一档排在它左边。
 * 点击后由 [SearchCapsule] 从该图标处向左右展开、铺满整条顶栏；
 * 胶囊与常态顶栏是**同级**浮层，都在 layerBackdrop 捕获层之外（铁律：玻璃件不进采样层）。
 */
@Composable
private fun TopNavGlass(
    state: FileBoxUiState,
    actions: FileBoxActions,
    backdrop: com.kyant.backdrop.Backdrop?,
) {
    val scroll = rememberScrollState()
    LaunchedEffect(state.breadcrumbs) {
        // 平滑滚到末尾，保证当前目录可见（smoothScrollTo 会自动钳制到最大位置）
        scroll.animateScrollTo(scroll.maxValue)
    }
    // 排序菜单锚点 = 排序键自身在窗口中的矩形：菜单从按钮处长出来
    var sortAnchorRect by remember { mutableStateOf(android.graphics.Rect()) }

    // ── 搜索胶囊的几何基准 ──
    // 顶栏容器（= 玻璃条）的左边界 / 宽度，以及放大镜按钮的左边界，都在**窗口坐标系**里量。
    // 放大镜的 onGloballyPositioned 先于父容器触发（布局自下而上），所以这里都存绝对坐标、
    // 相对值到用的时候再相减——否则首次布局会把状态栏与左边距的偏差算进展开起点。
    var barLeftPx by remember { mutableFloatStateOf(0f) }
    var barWidthPx by remember { mutableIntStateOf(0) }
    var searchIconLeftPx by remember { mutableFloatStateOf(0f) }

    // 单一进度 p：0 = 常态顶栏，1 = 胶囊铺满整条顶栏。
    // 展开与收起共用同一条 spring（反向由 targetValue 切换自动完成），天然对称、没有第二套参数。
    // 复用菜单几何口径的 MenuGrowSpring（0.82/380，落点干脆只留一丝回弹）；
    // 用前 clamp 到 0..1：过冲会把胶囊顶出顶栏宽度，两条玻璃的边就不齐了。
    val rawProgress by animateFloatAsState(
        targetValue = if (state.searchOpen) 1f else 0f,
        animationSpec = GlassMotion.MenuGrowSpring,
        label = "searchProgress"
    )
    val p = rawProgress.coerceIn(0f, 1f)

    // 挖洞用的 Path 只建一次，每帧 reset 后重建（避免每帧分配）
    val holePath = remember { Path() }

    Box(
        // fillMaxWidth：顶栏按胶囊区域被裁空时，容器宽度必须由外部撑住而不是靠子节点，
        // 否则 barWidthPx 会塌成胶囊宽度，胶囊的几何公式（左边界 / 宽度）随之失真
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                val r = coords.boundsInWindow()
                barLeftPx = r.left
                barWidthPx = coords.size.width
            }
    ) {
        // ── 常态顶栏 ──
        // 触摸：搜索态（以及收起动画期间）这一整条都要吞掉点击。胶囊是后画的兄弟节点，
        // 但它自己只有输入框 /「取消」两个可点区，空白区（左端图标、内边距）没有任何 pointerInput；
        // 不在这里兜住，点下去就会穿透玻璃打到下面滚动上来的列表条目。
        //
        // 显隐（v1.25.3「挖洞」）：玻璃是透传压暗滤镜，两层叠一起会多压暗约 3%（实测），
        // 而玻璃件没有可用的透明度通道（库的 layerBlock 只吃 rotation/scale，alpha 静默忽略；
        // 外层 graphicsLayer alpha 又会把 Plus 高光叠成白雾）。所以顶栏**永远渲染**，
        // 但按胶囊当前占据的区域把顶栏裁掉（玻璃 + 按钮/面包屑一起裁）：
        // 任何时刻每个像素只有一层玻璃，展开/收起全程没有叠层阶跃。
        Box(
            Modifier
                // 容器恒为整条顶栏的尺寸：挖洞期间不能塌成胶囊宽度，
                // 否则 onGloballyPositioned 量到的 barWidthPx 会随动画变化、胶囊几何公式失真
                .fillMaxWidth()
                .height(NavBarHeight)
                // 差集裁剪：整条矩形 − 胶囊当前矩形（EvenOdd 让交集成为洞）。
                // 几何与透明度都来自 capsuleFrame()，与 [SearchCapsule] 逐帧完全一致。
                .drawWithContent {
                    val frame = capsuleFrame(
                        p = p,
                        iconLeftPx = searchIconLeftPx - barLeftPx,
                        barWidthPx = barWidthPx.toFloat(),
                        collapsedWidthPx = SearchCollapsedWidth.toPx(),
                    )
                    val holeWidth = frame.holeWidthPx
                    val corner = CornerRadius(NavBarCorner.toPx())
                    // 裁剪框必须按玻璃外阴影的余量外扩（库 Shadow.Default 半径 24dp、下偏 4dp，
                    // 阴影画在 44dp 布局矩形之外）。裁剪框若正好贴着栏矩形，会把整圈外阴影
                    // 一起裁掉——开/关搜索的那一帧阴影消失/补回就是"顶部栏闪一下"的根因
                    // （v1.25.3 实测：变化全落在栏外 ±24dp 带、栏内仅 0.5 灰阶）。
                    val shadowPad = 32.dp.toPx()
                    // Path 复用：每帧 reset 后重建，不产生垃圾
                    holePath.reset()
                    holePath.fillType = PathFillType.EvenOdd
                    holePath.addRect(
                        Rect(-shadowPad, -shadowPad, size.width + shadowPad, size.height + shadowPad)
                    )
                    if (holeWidth > 0.5.dp.toPx()) {
                        // 洞：与胶囊同几何、左右各外扩 1px（p=1 时盖满整条，否则留 1px 角缝）。
                        // 洞宽归零时只剩上面那个外框，EvenOdd 下等价不裁剪，放大镜不会被切毛边。
                        holePath.addRoundRect(
                            RoundRect(
                                frame.centerXPx - holeWidth / 2f - 1f,
                                0f,
                                frame.centerXPx + holeWidth / 2f + 1f,
                                size.height,
                                corner, corner, corner, corner
                            )
                        )
                    }
                    clipPath(holePath) { this@drawWithContent.drawContent() }
                }
                .blockTouches(state.searchOpen || p > 0.01f)
                // 搜索态顶栏被整条挖空：语义树里也一起清空，
                // 否则 TalkBack 仍会把这块看不见的按钮读出来
                .then(if (state.searchOpen) Modifier.clearAndSetSemantics { } else Modifier)
        ) {
            GlassBar(
                backdrop = backdrop,
                modifier = Modifier.height(NavBarHeight),
                tint = barGlassTint(),
                horizontalPadding = 2.dp
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .horizontalScroll(scroll),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    state.breadcrumbs.forEachIndexed { index, crumb ->
                        if (index > 0) {
                            Text(" › ", fontSize = 14.sp, color = GlassInk.Hint)
                        }
                        Text(
                            text = if (crumb.current) "📂 ${crumb.label}" else crumb.label,
                            fontSize = 14.sp,
                            fontWeight = if (crumb.current) FontWeight.Bold else FontWeight.Normal,
                            color = if (crumb.current) GlassInk.Blue else GlassInk.Secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    enabled = !crumb.current,
                                    onClick = { actions.onCrumbClick(crumb.dir) }
                                )
                                .padding(horizontal = 4.dp, vertical = 6.dp)
                        )
                    }
                }
                GlassIconKey(
                    iconRes = R.drawable.ic_new_folder,
                    onClick = actions::onNewFolder,
                    backdrop = backdrop,
                    modifier = TopNavKeyModifier,
                    contentDescription = "新建文件夹"
                )
                // 放大镜：位于「设置」左边。节点自身位置 = 胶囊展开的起点
                Box(
                    Modifier.onGloballyPositioned { coords ->
                        searchIconLeftPx = coords.boundsInWindow().left
                    }
                ) {
                    // 图标用官方图标库：material-icons-core 的 Icons.Filled.Search，不自绘 pathData
                    GlassIconKey(
                        imageVector = Icons.Filled.Search,
                        onClick = actions::onSearchOpen,
                        backdrop = backdrop,
                        modifier = TopNavKeyModifier,
                        contentDescription = "搜索当前文件夹"
                    )
                }
                GlassIconKey(
                    iconRes = R.drawable.ic_settings,
                    onClick = actions::onSettingsClick,
                    backdrop = backdrop,
                    modifier = TopNavKeyModifier,
                    contentDescription = "设置"
                )
                Box(
                    Modifier.onGloballyPositioned { coords ->
                        val r = coords.boundsInWindow()
                        sortAnchorRect = android.graphics.Rect(
                            r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt()
                        )
                    }
                ) {
                    GlassIconKey(
                        iconRes = R.drawable.ic_more,
                        onClick = { actions.onSortClick(sortAnchorRect) },
                        backdrop = backdrop,
                        modifier = TopNavKeyModifier,
                        contentDescription = "排序"
                    )
                }
            }
        }

        // ── 搜索胶囊：与常态顶栏同一位置、同一高度，几何完全由 p 驱动 ──
        // 首次布局拿到容器宽度前不画（否则会按 0 宽度算出一根负宽度的条）
        if (barWidthPx > 0) {
            SearchCapsule(
                state = state,
                actions = actions,
                backdrop = backdrop,
                progress = p,
                iconLeftPx = searchIconLeftPx - barLeftPx,
                barWidthPx = barWidthPx,
            )
        }
    }
}

/**
 * 搜索胶囊（玻璃件，与顶栏条同级，绝不进采样层）。
 *
 * 几何：单一进度 p 驱动，两端同时向外扩——
 *   左边界 x(p) = 放大镜左边界 × (1 − p)
 *   宽度   w(p) = 36dp + (顶栏宽 − 36dp) × p
 * p = 1 时正好铺满整条顶栏；收起是同一个函数的反向，没有第二套参数。
 * **几何与整体透明度统一由 [capsuleFrame] 算**：顶栏「挖洞」用的是同一份结果，
 * 洞的矩形必须和这里逐帧重合（v1.25.3）。
 *
 * 形状（v1.25.3）：与顶栏条同圆角 16dp（[GlassSpec.BAR_CORNER_DP]），不再是半圆胶囊头；
 * 铺满时两者边缘完全重合，不会再有角缝，也不需要"顶栏不渲染"来遮。
 *
 * 闪烁修复的其余口径：
 *  - 玻璃件**没有可用的透明度通道**（库的 layerBlock 只吃 rotation/scale，alpha 静默忽略），
 *    胶囊的淡出只能走外层 `graphicsLayer { alpha }`：白雾在这个尺度先接受——
 *    它只在 p ∈ [0.02, 0.08] 的约 4 帧里出现、区域只有 43~63dp、且压在放大镜键上；
 *    真机若仍显眼，再改成"宽度收尾缩到 0"取代淡出；
 *  - 内容节点到 p ≈ 0 才拆、键盘在关闭瞬间主动收，关闭动画中段不再有
 *    "销毁输入框 → 焦点丢失 → 键盘收起 → 重排" 的一次性事件。
 *
 * 内容（左端放大镜 + 输入框 + 右端「取消」）在 p 的 0.35 → 1 段淡入；节点只在
 * p > 0.06 时存在（那时早已全透明），所以拆掉它不会有任何视觉突变。
 */
@Composable
private fun SearchCapsule(
    state: FileBoxUiState,
    actions: FileBoxActions,
    backdrop: com.kyant.backdrop.Backdrop?,
    progress: Float,
    iconLeftPx: Float,
    barWidthPx: Int,
) {
    val density = LocalDensity.current
    // 几何 + 整体透明度：与顶栏挖洞共用 capsuleFrame()，一处算两处用
    val frame = capsuleFrame(
        p = progress,
        iconLeftPx = iconLeftPx,
        barWidthPx = barWidthPx.toFloat(),
        collapsedWidthPx = with(density) { SearchCollapsedWidth.toPx() },
    )
    val left = with(density) { frame.leftPx.toDp() }
    val width = with(density) { frame.widthPx.toDp() }
    val capsuleAlpha = frame.alpha
    val contentAlpha =
        ((progress - SearchContentFadeStart) / (1f - SearchContentFadeStart)).coerceIn(0f, 1f)

    val keyboard = LocalSoftwareKeyboardController.current
    // 关闭搜索的瞬间就主动收键盘：此时胶囊还满铺在整条顶栏上，
    // 任何 inset / 窗口重排都被它挡住；不再靠"输入框被销毁 → 焦点丢失 → 键盘自动收起"
    // 这条链在动画中段（p 跨 0.35）触发一次可见的重排。
    LaunchedEffect(state.searchOpen) {
        if (!state.searchOpen) keyboard?.hide()
    }

    Row(
        Modifier
            // offset（布局位移）而不是 graphicsLayer.translation：胶囊就是"长"在那里的实体，
            // 玻璃采样按布局位置取，跟旁边的顶栏条永远对得上
            .offset(x = left)
            .width(width)
            .height(NavBarHeight)
            // 胶囊玻璃的淡出只能走外层 graphicsLayer：库的 layerBlock 不读 alpha（静默忽略），
            // 而玻璃件没有任何其它透明度通道。白雾代价在这个尺度先接受：
            // 窗口只有约 4 帧、区域 40~64dp、且压在放大镜键上（见 KDoc）。
            .graphicsLayer { alpha = capsuleAlpha }
            // 玻璃参数沿用项目口径：blur 2.5dp / lens(12,24)，不加描边；膜色同顶栏 barGlassTint()（0xA6）
            // 胶囊关掉自己的外阴影：它与顶栏玻璃的外阴影位置重叠，两层叠出双层暗晕；
            // 顶栏那层已按阴影余量保留（见 TopNavGlass 的 drawWithContent 注释）
            .glassSurface(
                backdrop = backdrop,
                shape = SearchCapsuleShape,
                tint = barGlassTint(),
                shadow = { Shadow.Default.copy(radius = 0.dp, alpha = 0f) },
            )
            // 裁掉窄胶囊时溢出的文字（玻璃由 drawBackdrop 按 shape 画，不受这个 clip 影响）
            .clip(SearchCapsuleShape)
            .padding(start = 12.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 内容节点留到 p ≈ 0 才拆：p ≤ 0.35 时 contentAlpha 已经是 0（看不见），
        // 但节点还在——关闭动画中段就不会销毁输入框，也就没有焦点/输入法/重排的一次性事件。
        if (progress > 0.06f) {
            val focusRequester = remember { FocusRequester() }
            // 展开即输入：内容出现的那一帧把输入框排进布局，
            // 再等一帧（此时输入框已挂到窗口上）抢焦点并弹键盘。
            // 直接 requestFocus 会因节点还没 attach 抛 IllegalStateException。
            LaunchedEffect(Unit) {
                withFrameNanos { }
                try {
                    focusRequester.requestFocus()
                } catch (e: IllegalStateException) {
                    // 收起动画没走完就再次展开时可能抢不到焦点：让用户点一下输入框即可，不中断
                }
                // 只在搜索态弹键盘：内容节点到 p ≤ 0.06 才拆，收起途中若被重建也不要再把键盘叫回来
                if (state.searchOpen) keyboard?.show()
            }
            Row(
                Modifier
                    .weight(1f)
                    .graphicsLayer { alpha = contentAlpha },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    tint = GlassInk.Hint,
                    modifier = Modifier.size(18.dp)
                )
                // 输入框自己装饰（BasicTextField），不用 Material 的 TextField/OutlinedTextField
                BasicTextField(
                    value = state.searchQuery,
                    onValueChange = actions::onSearchQueryChanged,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                        .focusRequester(focusRequester),
                    singleLine = true,
                    textStyle = TextStyle(color = GlassInk.Primary, fontSize = 14.sp),
                    cursorBrush = SolidColor(GlassInk.Blue),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    // 软键盘的「搜索」键只收键盘：过滤是即时的，没有第二个动作要提交
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    decorationBox = { innerTextField ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (state.searchQuery.isEmpty()) {
                                Text(
                                    text = "搜索文件名",
                                    fontSize = 14.sp,
                                    color = GlassInk.Hint,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            innerTextField()
                        }
                    }
                )
                Text(
                    text = "取消",
                    fontSize = 14.sp,
                    color = GlassInk.Blue,
                    maxLines = 1,
                    modifier = Modifier
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = actions::onSearchCancel
                        )
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }
        }
    }
}

/**
 * 整棵子树吞掉触摸（[blocked] = true 时生效）。
 *
 * 在 **Initial** 阶段消费事件：子节点（图标键 / 面包屑）在随后的 Main 阶段才拿到事件，
 * 此时已经被标记 consumed，点击不会触发 —— 等价于"整块区域暂时失效"。
 * 用于：搜索胶囊展开时罩住常态顶栏，保证被盖住的按钮（以及动画刚起步时压在按钮上的手）
 * 都不会误触。注意与 [swallowTaps] 的区别：那个是玻璃条吞掉落在自己身上的点击，
 * 这个是把整棵子树的手势一起掐掉。
 */
private fun Modifier.blockTouches(blocked: Boolean): Modifier = if (!blocked) this else
    this.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        }
    }

// ───────────────────────── 剪贴板条 / 分享悬浮钮 ─────────────────────────

@Composable
private fun ClipboardGlass(
    label: String,
    backdrop: com.kyant.backdrop.Backdrop?,
    onPaste: () -> Unit,
    onClear: () -> Unit,
) {
    GlassBar(
        backdrop = backdrop,
        modifier = Modifier.height(44.dp),
        tint = barGlassTint(),   // 与顶栏同膜色（0xA6 白，字更清晰）
    ) {
        Text(
            label,
            fontSize = 13.sp,
            color = GlassInk.Blue,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 10.dp)
        )
        GlassIconKey(
            iconRes = R.drawable.ic_paste,
            onClick = onPaste,
            backdrop = backdrop,
            tint = GlassInk.Blue,
            contentDescription = "粘贴"
        )
        GlassIconKey(
            iconRes = R.drawable.ic_close,
            onClick = onClear,
            backdrop = backdrop,
            tint = GlassInk.Hint,
            iconSize = 18.dp,
            contentDescription = "取消"
        )
    }
}

// ───────────────────────── 选中悬浮条 ─────────────────────────

@Composable
private fun SelectionHud(
    hud: HudUi,
    backdrop: com.kyant.backdrop.Backdrop?,
    onOpenMenu: (android.graphics.Rect) -> Unit,
    onClear: () -> Unit,
    onSelectAll: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 菜单锚点 = ⋮ 按钮自身在窗口中的矩形：菜单从按钮处长出来、收回按钮处
    var menuAnchorRect by remember { mutableStateOf(android.graphics.Rect()) }
    Row(
        modifier
            // 浅色磨砂：0x8C 白膜（原来 0x59 太透，HUD 下面的列表内容透上来字发虚）；不描边。
            // 深色换成 0x8C 的 #2A2A2A 膜（HUD 膜口径）。
            .glassSurface(
                backdrop = backdrop,
                shape = RoundedCornerShape(24.dp),
                tint = adaptiveColor(Color(0x8CFFFFFF), Color(0x8C2A2A2A))
            )
            .swallowTaps()
            .height(48.dp)
            .padding(start = 18.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(hud.text, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = GlassInk.Primary)
        Spacer(Modifier.width(6.dp))
        // 三个图标的图元占比不同（全选 18/24、复制 19×22、剪切 20/20），按占比调 iconSize
        // 让三者视觉高度一致：全选 20dp、复制 16.5dp、剪切 18dp
        GlassIconKey(
            iconRes = R.drawable.ic_ctx_select_all,
            onClick = onSelectAll,
            backdrop = backdrop,
            tint = GlassInk.Blue,
            contentDescription = "全选"
        )
        GlassIconKey(
            iconRes = R.drawable.ic_ctx_copy,
            onClick = onCopy,
            backdrop = backdrop,
            tint = GlassInk.Blue,
            iconSize = 16.5.dp,
            contentDescription = "复制"
        )
        GlassIconKey(
            iconRes = R.drawable.ic_ctx_cut,
            onClick = onCut,
            backdrop = backdrop,
            tint = GlassInk.Blue,
            iconSize = 18.dp,
            contentDescription = "剪切"
        )
        Box(
            Modifier.onGloballyPositioned { coords ->
                val r = coords.boundsInWindow()
                menuAnchorRect = android.graphics.Rect(
                    r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt()
                )
            }
        ) {
            GlassIconKey(
                iconRes = R.drawable.ic_more,
                onClick = { onOpenMenu(menuAnchorRect) },
                backdrop = backdrop,
                tint = GlassInk.Blue,
                contentDescription = "操作"
            )
        }
        GlassIconKey(
            iconRes = R.drawable.ic_close,
            onClick = onClear,
            backdrop = backdrop,
            tint = GlassInk.Hint,
            iconSize = 18.dp,
            contentDescription = "取消选择"
        )
    }
}

// ───────────────────────── 宿主入口 ─────────────────────────

/**
 * Java 侧入口：`new FileBoxHost(this, state, this).install()`。
 * Java 调不了 Compose 的 Composable 函数，这里包一层普通方法。
 */
class FileBoxHost(
    private val activity: ComponentActivity,
    private val state: FileBoxUiState,
    private val actions: FileBoxActions,
) {
    fun install() {
        activity.setContent {
            FileBoxApp(state, actions)
        }
    }
}

/**
 * 平台 EdgeEffect 薄包装：全部行为委托 super，系统拉伸/光晕完全原装、零改动。
 * 唯一职责——效果仍在动画中（draw 返回 true）时驱动宿主整树重绘：
 * 系统拉伸不触发 onScrolled，滚动监听对它鞭长莫及，必须在这里补上同帧刷新，
 * 否则玻璃采样层冻结在拉伸前的画面（表现即「玻璃错位」）。
 *
 * draw() 每帧会被调两处：屏幕路径（落在 RecyclerView 自己的 RenderNode）与
 * 采样路径（落在 rvLayer）——两条路径读的是同一份弹簧状态（按绝对时间推进，
 * 幂等），屏幕与玻璃天然一致。效果静止后 RecyclerView 不再调 draw，重绘链自然停止。
 */
private class GlassSyncEdgeEffect(
    host: RecyclerView,
    private val invalidateHost: () -> Unit,
) : EdgeEffect(host.context) {

    override fun draw(canvas: Canvas): Boolean {
        val keepDrawing = super.draw(canvas)
        if (keepDrawing) invalidateHost()
        return keepDrawing
    }
}

/** RecyclerView 引用容器（非 compose state，避免在 AndroidView.factory 里写快照状态）。 */
class RecyclerRef {
    var view: RecyclerView? = null
}
