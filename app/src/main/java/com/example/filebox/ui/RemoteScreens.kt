package com.example.filebox.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.filebox.R
import com.example.filebox.remote.RemoteConn
import com.example.filebox.remote.RemoteEntry
import com.example.filebox.remote.RemotePath
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private val RemoteNavInset = 8.dp
private val RemoteBarHeight = 44.dp
private val RemoteCrumbHeight = 36.dp
private val RemoteGap = 6.dp

@Composable
private fun remoteBarTint(): Color =
    if (isSystemInDarkTheme()) Color(GlassSpec.TINT_ARGB_DARK) else Color(GlassSpec.TINT_ARGB_BAR)

/** 远程文件管理整屏页：连接列表 ⇄ 远程浏览，两层对话框/进度/多选 HUD 浮在捕获层之外。 */
@Composable
fun RemoteApp(controller: RemoteController) {
    val backdrop = rememberLayerBackdrop(onDraw = { drawContent() })
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val conn = controller.activeConn
    val wizard = controller.wizard

    Box(Modifier.fillMaxSize()) {
        ChromeBackground(Modifier.fillMaxSize())

        // 内容捕获层：列表/渐变画在这里，供上方玻璃条采样
        Box(
            Modifier
                .fillMaxSize()
                .layerBackdrop(backdrop)
                .background(
                    Brush.linearGradient(
                        colors = pageGradientColors(),
                        start = Offset.Zero,
                        end = PageGradientEnd
                    )
                )
        ) {
            if (wizard != null) {
                WizardContent(controller, wizard, statusTop, navBottom)
            } else if (conn == null) {
                ConnectionsContent(controller, statusTop, navBottom)
            } else {
                BrowseContent(controller, conn, statusTop, navBottom)
            }
        }

        // 顶栏（玻璃浮层，必须在捕获层之外）
        if (wizard != null) {
            WizardTopBar(controller, backdrop, statusTop)
        } else if (conn == null) {
            ConnectionsTopBar(controller, backdrop, statusTop)
        } else {
            BrowseTopBars(controller, conn, backdrop, statusTop)
        }

        // 底部多选 HUD
        if (wizard == null && conn != null && controller.selectedPaths.isNotEmpty()) {
            RemoteSelectionHud(
                controller = controller,
                backdrop = backdrop,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = navBottom + 16.dp)
            )
        }

        // 对话框 / 进度卡（最上层）
        RemoteDialogLayer(backdrop, controller.dialog, controller)
        RemoteProgressLayer(backdrop, controller.progress)
    }
}

// ───────────────────────── 连接列表 ─────────────────────────

@Composable
private fun ConnectionsTopBar(
    controller: RemoteController,
    backdrop: Backdrop?,
    statusTop: androidx.compose.ui.unit.Dp,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = RemoteNavInset, end = RemoteNavInset, top = statusTop + RemoteNavInset)
    ) {
        GlassBar(
            backdrop = backdrop,
            modifier = Modifier.height(RemoteBarHeight),
            tint = remoteBarTint(),
            horizontalPadding = 2.dp
        ) {
            GlassIconKey(
                iconRes = R.drawable.ic_back,
                onClick = { controller.handleBack() },
                backdrop = backdrop,
                contentDescription = "返回"
            )
            Text(
                "远程连接",
                modifier = Modifier.weight(1f).padding(start = 4.dp),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = GlassInk.Primary,
                maxLines = 1
            )
            Box(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { controller.startWizard() }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Text("＋ 添加", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = GlassInk.Blue)
            }
        }
    }
}

@Composable
private fun ConnectionsContent(
    controller: RemoteController,
    statusTop: androidx.compose.ui.unit.Dp,
    navBottom: androidx.compose.ui.unit.Dp,
) {
    val topPad = statusTop + RemoteNavInset + RemoteBarHeight + 12.dp
    val bottomPad = navBottom + 16.dp
    if (controller.conns.isEmpty()) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(start = 24.dp, end = 24.dp, top = topPad, bottom = bottomPad),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "还没有远程连接，点右上角 ＋ 添加",
                fontSize = 14.sp,
                color = GlassInk.Secondary,
                textAlign = TextAlign.Center
            )
        }
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = topPad, bottom = bottomPad),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        items(controller.conns, key = { it.id ?: it.hashCode().toString() }) { conn ->
            ConnectionRow(
                conn = conn,
                onOpen = { controller.openBrowse(conn) },
                onMenu = { controller.showConnMenu(conn) }
            )
        }
    }
}

@Composable
private fun ConnectionRow(
    conn: RemoteConn,
    onOpen: () -> Unit,
    onMenu: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val proto = conn.protocol ?: RemoteConn.PROTO_FTP
    val badgeText = when (proto) {
        RemoteConn.PROTO_SFTP -> "SFTP"
        RemoteConn.PROTO_WEBDAV -> "DAV"
        else -> "FTP"
    }
    val badgeFg = when (proto) {
        RemoteConn.PROTO_SFTP -> GlassInk.Orange
        RemoteConn.PROTO_WEBDAV -> adaptiveColor(Color(0xFF059669), Color(0xFF34D399))
        else -> GlassInk.Blue
    }
    val badgeBg = when (proto) {
        RemoteConn.PROTO_SFTP -> adaptiveColor(Color(0x14F59E0B), Color(0x26FBBF24))
        RemoteConn.PROTO_WEBDAV -> adaptiveColor(Color(0x14059669), Color(0x2634D399))
        else -> adaptiveColor(Color(0x141976D2), Color(0x2464B5F6))
    }
    Row(
        Modifier
            .fillMaxWidth()
            .glassLook(shape = shape)
            .padding(start = 12.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .width(46.dp)
                .height(26.dp)
                .background(badgeBg, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text(badgeText, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = badgeFg)
        }
        Spacer(Modifier.width(12.dp))
        Column(
            Modifier
                .weight(1f)
                .pointerInput(conn.id) {
                    detectTapGestures(
                        onTap = { onOpen() },
                        onLongPress = { onMenu() }
                    )
                }
                .padding(vertical = 2.dp)
        ) {
            Text(
                conn.displayName() ?: conn.host ?: "远程连接",
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = GlassInk.Primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "${conn.host}:${conn.port}",
                fontSize = 12.sp,
                color = GlassInk.Secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(4.dp))
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onMenu
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_more),
                contentDescription = "编辑或删除",
                tint = GlassInk.Secondary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

// ───────────────────────── 远程浏览 ─────────────────────────

@Composable
private fun BrowseTopBars(
    controller: RemoteController,
    conn: RemoteConn,
    backdrop: Backdrop?,
    statusTop: androidx.compose.ui.unit.Dp,
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) controller.uploadUris(uris)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = RemoteNavInset)
            .padding(top = statusTop + RemoteNavInset)
    ) {
        GlassBar(
            backdrop = backdrop,
            modifier = Modifier.height(RemoteBarHeight),
            tint = remoteBarTint(),
            horizontalPadding = 2.dp
        ) {
            GlassIconKey(
                iconRes = R.drawable.ic_back,
                onClick = { controller.closeBrowse() },
                backdrop = backdrop,
                contentDescription = "返回连接列表"
            )
            Text(
                conn.displayName() ?: conn.host ?: "远程",
                modifier = Modifier.weight(1f).padding(start = 4.dp, end = 4.dp),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = GlassInk.Primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            GlassIconKey(
                iconRes = R.drawable.ic_upload,
                onClick = { picker.launch(arrayOf("*/*")) },
                backdrop = backdrop,
                enabled = controller.progress == null,
                contentDescription = "上传"
            )
            GlassIconKey(
                iconRes = R.drawable.ic_new_folder,
                onClick = { controller.openNewFolder() },
                backdrop = backdrop,
                enabled = !controller.loading && controller.progress == null,
                contentDescription = "新建文件夹"
            )
            GlassIconKey(
                iconRes = R.drawable.ic_refresh,
                onClick = { controller.refresh() },
                backdrop = backdrop,
                enabled = !controller.loading && controller.progress == null,
                contentDescription = "刷新"
            )
        }
        Spacer(Modifier.height(RemoteGap))
        RemoteCrumbBar(controller, conn, backdrop)
    }
}

@Composable
private fun RemoteCrumbBar(
    controller: RemoteController,
    conn: RemoteConn,
    backdrop: Backdrop?,
) {
    val crumbs = remember(conn.path, conn.id, controller.currentPath) {
        buildRemoteCrumbs(conn, controller.currentPath)
    }
    val scroll = rememberScrollState()
    LaunchedEffect(crumbs, scroll.maxValue) {
        if (scroll.maxValue > 0) scroll.animateScrollTo(scroll.maxValue)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .height(RemoteCrumbHeight)
            .glassSurface(
                backdrop = backdrop,
                shape = RoundedCornerShape(14.dp),
                tint = remoteBarTint()
            )
            .swallowTaps()
            .padding(start = 6.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier.weight(1f).horizontalScroll(scroll),
            verticalAlignment = Alignment.CenterVertically
        ) {
            crumbs.forEachIndexed { index, crumb ->
                if (index > 0) {
                    Text(" › ", fontSize = 13.sp, color = GlassInk.Hint)
                }
                val current = index == crumbs.lastIndex
                Text(
                    text = crumb.label,
                    fontSize = 13.sp,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                    color = if (current) GlassInk.Blue else GlassInk.Secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = !current
                        ) { controller.crumbClick(crumb.path) }
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                )
            }
        }
        GlassIconKey(
            iconRes = R.drawable.ic_sort,
            onClick = { controller.openSort() },
            backdrop = backdrop,
            size = 32.dp,
            iconSize = 17.dp,
            tint = GlassInk.Blue,
            contentDescription = "排序"
        )
    }
}

@Composable
private fun BrowseContent(
    controller: RemoteController,
    conn: RemoteConn,
    statusTop: androidx.compose.ui.unit.Dp,
    navBottom: androidx.compose.ui.unit.Dp,
) {
    val topPad = statusTop + RemoteNavInset + RemoteBarHeight + RemoteGap + RemoteCrumbHeight + 12.dp
    val bottomPad = navBottom + 16.dp + if (controller.selectedPaths.isNotEmpty()) 56.dp else 0.dp
    val err = controller.loadError
    when {
        controller.loading && controller.entries.isEmpty() -> {
            LoadingState(
                Modifier
                    .fillMaxSize()
                    .padding(top = topPad, bottom = bottomPad)
            )
        }
        err != null && !controller.loading -> {
            ErrorState(
                message = err,
                onRetry = { controller.refresh() },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 24.dp, end = 24.dp, top = topPad, bottom = bottomPad)
            )
        }
        else -> {
            key(controller.currentPath) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        end = 12.dp,
                        top = topPad,
                        bottom = bottomPad
                    ),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (controller.entries.isEmpty()) {
                        item {
                            Box(
                                Modifier.fillMaxWidth().padding(top = 120.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("空文件夹", fontSize = 14.sp, color = GlassInk.Secondary)
                            }
                        }
                    } else {
                        items(controller.entries, key = { it.path }) { entry ->
                            RemoteEntryRow(
                                entry = entry,
                                selected = controller.selectedPaths.contains(entry.path),
                                onClick = { controller.onEntryTap(entry) },
                                onLongClick = { controller.onEntryLongPress(entry) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadingState(modifier: Modifier = Modifier) {
    Column(
        modifier,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(30.dp),
            color = GlassInk.Blue,
            strokeWidth = 3.dp,
            trackColor = adaptiveColor(Color(0x1A000000), Color(0x1AFFFFFF))
        )
        Spacer(Modifier.height(12.dp))
        Text("读取中…", fontSize = 13.sp, color = GlassInk.Secondary)
    }
}

@Composable
private fun ErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            message,
            fontSize = 14.sp,
            color = GlassInk.Red,
            textAlign = TextAlign.Center,
            lineHeight = 21.sp
        )
        Spacer(Modifier.height(16.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(GlassInk.Blue)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onRetry
                )
                .padding(horizontal = 22.dp, vertical = 10.dp)
        ) {
            Text(
                "重试",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = adaptiveColor(Color.White, Color(0xFF121212))
            )
        }
    }
}

@Composable
private fun RemoteEntryRow(
    entry: RemoteEntry,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val tint = if (selected) adaptiveColor(Color(0x1F1976D2), Color(0x3364B5F6)) else Color.Transparent
    val border = if (selected) adaptiveColor(Color(0x661976D2), Color(0x8064B5F6)) else null
    Row(
        Modifier
            .fillMaxWidth()
            .glassLook(shape = shape, borderColor = border)
            .background(tint, shape)
            .pointerInput(entry.path, selected) {
                detectTapGestures(
                    onTap = { onClick() },
                    onLongPress = { onLongClick() }
                )
            }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(if (entry.isDir) R.drawable.ic_folder else R.drawable.ic_file),
            contentDescription = null,
            modifier = Modifier.size(36.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                entry.name,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = GlassInk.Primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                entryInfo(entry),
                fontSize = 12.sp,
                color = GlassInk.Secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Icon(
                painter = painterResource(R.drawable.ic_check),
                contentDescription = "已选中",
                tint = GlassInk.Blue,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

private fun entryInfo(entry: RemoteEntry): String {
    if (entry.isDir) return "文件夹"
    val size = formatRemoteSize(entry.size)
    return if (entry.mtime > 0) "$size · ${formatRemoteDate(entry.mtime)}" else size
}

@Composable
private fun RemoteSelectionHud(
    controller: RemoteController,
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
) {
    val count = controller.selectedPaths.size
    if (count == 0) return
    Row(
        modifier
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
        Text("已选 ${count} 项", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = GlassInk.Primary)
        Spacer(Modifier.width(6.dp))
        GlassIconKey(
            iconRes = R.drawable.ic_download,
            onClick = { controller.downloadSelected() },
            backdrop = backdrop,
            tint = GlassInk.Blue,
            contentDescription = "下载"
        )
        if (count == 1) {
            GlassIconKey(
                iconRes = R.drawable.ic_ctx_rename,
                onClick = { controller.openRename() },
                backdrop = backdrop,
                tint = GlassInk.Blue,
                contentDescription = "重命名"
            )
        }
        GlassIconKey(
            iconRes = R.drawable.ic_ctx_delete,
            onClick = { controller.requestDeleteSelection() },
            backdrop = backdrop,
            tint = GlassInk.Red,
            contentDescription = "删除"
        )
        GlassIconKey(
            iconRes = R.drawable.ic_close,
            onClick = { controller.clearSelection() },
            backdrop = backdrop,
            tint = GlassInk.Hint,
            iconSize = 18.dp,
            contentDescription = "取消选择"
        )
    }
}

// ───────────────────────── 添加连接向导 ─────────────────────────

@Composable
private fun WizardTopBar(
    controller: RemoteController,
    backdrop: Backdrop?,
    statusTop: androidx.compose.ui.unit.Dp,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = RemoteNavInset, end = RemoteNavInset, top = statusTop + RemoteNavInset)
    ) {
        GlassBar(
            backdrop = backdrop,
            modifier = Modifier.height(RemoteBarHeight),
            tint = remoteBarTint(),
            horizontalPadding = 2.dp
        ) {
            GlassIconKey(
                iconRes = R.drawable.ic_back,
                onClick = { controller.wizardBack() },
                backdrop = backdrop,
                contentDescription = "返回"
            )
            Text(
                "添加连接",
                modifier = Modifier.weight(1f).padding(start = 4.dp),
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = GlassInk.Primary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun WizardContent(
    controller: RemoteController,
    wizard: WizardUi,
    statusTop: androidx.compose.ui.unit.Dp,
    navBottom: androidx.compose.ui.unit.Dp,
) {
    val topPad = statusTop + RemoteNavInset + RemoteBarHeight + 18.dp
    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = topPad, bottom = navBottom + 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        when (wizard) {
            is WizardUi.Input -> WizardInputStep(controller, wizard)
            is WizardUi.Login -> WizardLoginStep(controller, wizard)
        }
    }
}

@Composable
private fun WizardInputStep(controller: RemoteController, step: WizardUi.Input) {
    val err = step.error
    Spacer(Modifier.height(6.dp))
    Text(
        "连接远程服务器",
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        color = GlassInk.Primary,
        textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(6.dp))
    Text(
        "一个输入框就够了：IP、网址、链接、账号密码或 SSH 私钥",
        fontSize = 12.sp,
        color = GlassInk.Secondary,
        textAlign = TextAlign.Center,
        lineHeight = 17.sp
    )
    Spacer(Modifier.height(20.dp))
    Box(
        Modifier
            .fillMaxWidth()
            .glassLook(shape = RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        contentAlignment = Alignment.CenterStart   // 占位文字/输入内容垂直居中（原来贴顶）
    ) {
        if (step.text.isEmpty()) {
            Text("粘贴 IP / 网址 / 链接 / 私钥", fontSize = 16.sp, color = GlassInk.Hint)
        }
        BasicTextField(
            value = step.text,
            onValueChange = controller::wizardInputChanged,
            enabled = !step.busy,
            singleLine = false,
            maxLines = 6,
            textStyle = TextStyle(fontSize = 16.sp, color = GlassInk.Primary, lineHeight = 22.sp),
            cursorBrush = SolidColor(GlassInk.Blue),
            modifier = Modifier.fillMaxWidth()
        )
    }
    Spacer(Modifier.height(10.dp))
    Text(
        "例如 192.168.1.10 · ftp://… · sftp://user:pass@host:22/ · 或 -----BEGIN … PRIVATE KEY-----",
        fontSize = 12.sp,
        color = GlassInk.Hint,
        textAlign = TextAlign.Center,
        lineHeight = 17.sp
    )
    Spacer(Modifier.height(18.dp))
    WizardPrimaryButton(
        text = if (step.busy) "请稍候…" else "连接",
        enabled = !step.busy,
        onClick = { controller.submitWizardInput() }
    )
    if (step.busy) {
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = GlassInk.Blue,
                strokeWidth = 2.dp,
                trackColor = adaptiveColor(Color(0x1A000000), Color(0x1AFFFFFF))
            )
            Spacer(Modifier.width(8.dp))
            Text(
                step.status.ifEmpty { "正在识别服务器…" },
                fontSize = 13.sp,
                color = GlassInk.Secondary
            )
        }
    }
    if (!step.busy && err != null) {
        Spacer(Modifier.height(14.dp))
        Text(
            err,
            fontSize = 13.sp,
            color = GlassInk.Red,
            textAlign = TextAlign.Center,
            lineHeight = 19.sp
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            WizardSmallButton("重试", onClick = { controller.submitWizardInput() })
            Spacer(Modifier.width(10.dp))
            WizardLinkButton("手动设置 ›", onClick = { controller.openManualFromWizard() })
        }
    }
    Spacer(Modifier.height(24.dp))
    Text(
        "不知道怎么填？把别人给你的地址粘进来就行",
        fontSize = 12.sp,
        color = GlassInk.Secondary,
        textAlign = TextAlign.Center
    )
    if (step.busy || err == null) {
        Spacer(Modifier.height(4.dp))
        WizardLinkButton("手动设置 ›", onClick = { controller.openManualFromWizard() })
    }
}

@Composable
private fun WizardLoginStep(controller: RemoteController, step: WizardUi.Login) {
    val keyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.wizardLoadKeyFile(uri)
    }
    val proto = step.base.protocol ?: RemoteConn.PROTO_FTP
    val err = step.error
    Spacer(Modifier.height(4.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .glassLook(shape = RoundedCornerShape(20.dp))
            .padding(20.dp)
    ) {
        Text(
            step.summary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = GlassInk.Primary,
            lineHeight = 24.sp
        )
        Spacer(Modifier.height(14.dp))
        if (step.needAddress) {
            RemoteFormField(
                label = "服务器地址",
                value = step.address,
                onValueChange = controller::wizardLoginAddressChanged,
                placeholder = "例如 192.168.1.10 或 192.168.1.10:22"
            )
            Spacer(Modifier.height(10.dp))
        }
        RemoteFormField(
            label = if (proto == RemoteConn.PROTO_FTP) "用户名（可留空）" else "用户名",
            value = step.user,
            onValueChange = controller::wizardLoginUserChanged,
            placeholder = if (proto == RemoteConn.PROTO_FTP) "留空则匿名访问" else "用户名"
        )
        Spacer(Modifier.height(10.dp))
        if (proto == RemoteConn.PROTO_SFTP) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                WizardChip("密码登录", selected = !step.useKey) { controller.wizardLoginUseKey(false) }
                Spacer(Modifier.width(8.dp))
                WizardChip("用密钥登录", selected = step.useKey) { controller.wizardLoginUseKey(true) }
            }
            Spacer(Modifier.height(10.dp))
            if (step.useKey) {
                Text("私钥", fontSize = 12.sp, color = GlassInk.Secondary)
                Spacer(Modifier.height(4.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .remoteInputBox()
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                ) {
                    if (step.keyText.isEmpty()) {
                        Text(
                            "-----BEGIN OPENSSH PRIVATE KEY-----",
                            fontSize = 12.sp,
                            color = GlassInk.Hint
                        )
                    }
                    BasicTextField(
                        value = step.keyText,
                        onValueChange = controller::wizardLoginKeyChanged,
                        enabled = !step.busy,
                        singleLine = false,
                        maxLines = 6,
                        textStyle = TextStyle(
                            fontSize = 12.sp,
                            color = GlassInk.Primary,
                            lineHeight = 17.sp
                        ),
                        cursorBrush = SolidColor(GlassInk.Blue),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 70.dp)
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    WizardSmallButton(
                        "选择密钥文件",
                        onClick = { keyPicker.launch(arrayOf("*/*")) }
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("支持 PEM / OpenSSH 私钥文本", fontSize = 11.sp, color = GlassInk.Hint)
                }
            } else {
                RemoteFormField(
                    label = "密码",
                    value = step.password,
                    onValueChange = controller::wizardLoginPasswordChanged,
                    password = true,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                    onDone = { controller.submitWizardLogin() }
                )
            }
        } else {
            RemoteFormField(
                label = "密码",
                value = step.password,
                onValueChange = controller::wizardLoginPasswordChanged,
                password = true,
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
                onDone = { controller.submitWizardLogin() }
            )
            if (proto == RemoteConn.PROTO_FTP) {
                Spacer(Modifier.height(8.dp))
                Text("没密码可以留空，试试匿名访问", fontSize = 12.sp, color = GlassInk.Secondary)
            } else if (proto == RemoteConn.PROTO_WEBDAV) {
                Spacer(Modifier.height(8.dp))
                Text("没有账号可留空，尝试匿名访问", fontSize = 12.sp, color = GlassInk.Secondary)
            }
        }
        if (err != null) {
            Spacer(Modifier.height(12.dp))
            Text(err, fontSize = 13.sp, color = GlassInk.Red, lineHeight = 19.sp)
        }
        Spacer(Modifier.height(16.dp))
        WizardPrimaryButton(
            text = if (step.busy) "正在连接…" else "连接",
            enabled = !step.busy,
            onClick = { controller.submitWizardLogin() }
        )
        if (step.busy) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = GlassInk.Blue,
                    strokeWidth = 2.dp,
                    trackColor = adaptiveColor(Color(0x1A000000), Color(0x1AFFFFFF))
                )
                Spacer(Modifier.width(8.dp))
                Text("正在验证登录并打开目录…", fontSize = 13.sp, color = GlassInk.Secondary)
            }
        }
        Spacer(Modifier.height(10.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            WizardLinkButton("手动设置 ›", onClick = { controller.openManualFromWizard() })
        }
    }
}

@Composable
private fun WizardPrimaryButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(
                if (enabled) GlassInk.Blue
                else adaptiveColor(Color(0x331976D2), Color(0x3364B5F6)),
                shape
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            color = if (enabled) adaptiveColor(Color.White, Color(0xFF121212))
            else adaptiveColor(Color(0x99FFFFFF), Color(0x99FFFFFF))
        )
    }
}

@Composable
private fun WizardSmallButton(text: String, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(adaptiveColor(Color(0x141976D2), Color(0x2464B5F6)))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = GlassInk.Blue)
    }
}

@Composable
private fun WizardLinkButton(text: String, onClick: () -> Unit) {
    Text(
        text,
        fontSize = 14.sp,
        color = GlassInk.Blue,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 10.dp, vertical = 8.dp)
    )
}

@Composable
private fun WizardChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (selected) GlassInk.Blue
                else adaptiveColor(Color(0x0F000000), Color(0x14FFFFFF))
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Text(
            label,
            fontSize = 13.sp,
            color = if (selected) Color.White else GlassInk.Secondary,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
        )
    }
}

// ───────────────────────── 对话框 ─────────────────────────

@Composable
private fun Modifier.remoteInputBox(): Modifier {
    val shape = RoundedCornerShape(10.dp)
    return this
        .clip(shape)
        .background(adaptiveColor(Color(0x8CFFFFFF), Color(0x8C2A2A2A)), shape)
        .border(1.dp, adaptiveColor(Color(0x2E000000), Color(0x40FFFFFF)), shape)
}

@Composable
private fun RemoteDialogLayer(
    backdrop: Backdrop?,
    dialog: RemoteDialog?,
    controller: RemoteController,
) {
    var shown by remember { mutableStateOf<RemoteDialog?>(null) }
    val appearAlpha = remember { Animatable(0f) }
    val scale = remember { Animatable(0.96f) }

    LaunchedEffect(dialog) {
        if (dialog != null) {
            shown = dialog
            scale.snapTo(0.96f)
            coroutineScope {
                launch { appearAlpha.animateTo(1f, tween(180, easing = GlassMotion.EmphasizedDecelerate)) }
                launch { scale.animateTo(1f, tween(200, easing = GlassMotion.EmphasizedDecelerate)) }
            }
        } else if (shown != null) {
            appearAlpha.animateTo(0f, tween(140, easing = GlassMotion.EmphasizedAccelerate))
            shown = null
        }
    }

    val current = shown ?: return
    val layerBlock: GraphicsLayerScope.() -> Unit = {
        alpha = appearAlpha.value
        scaleX = scale.value
        scaleY = scale.value
    }
    // 手动设置（新建/编辑连接）是唯一的高表单：顶部锚定，避免输入法一弹整卡被顶上去
    val formAtTop = current is RemoteDialog.ConnForm
    Box(
        Modifier
            .fillMaxSize()
            .imePadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { controller.dismissDialog() }
            ),
        contentAlignment = if (formAtTop) Alignment.TopCenter else Alignment.Center
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = appearAlpha.value }
                .background(Color(GlassMotion.DIALOG_SCRIM_ARGB))
        )
        Box(
            Modifier
                .widthIn(min = 280.dp, max = 340.dp)
                .padding(horizontal = 20.dp)
                .then(if (formAtTop) Modifier.statusBarsPadding().padding(top = 4.dp) else Modifier)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}
                .glassSurface(
                    backdrop = backdrop,
                    shape = RoundedCornerShape(20.dp),
                    tint = adaptiveColor(Color(0xC0FFFFFF), Color(0xC01E1E1E)),
                    fallback = adaptiveColor(Color(0xF7FFFFFF), Color(0xF71E1E1E)),
                    layerBlock = layerBlock,
                    blurDp = 10f
                )
        ) {
            when (current) {
                is RemoteDialog.ConnForm -> ConnFormBody(current, controller)
                is RemoteDialog.ConnMenu -> ConnMenuBody(current, controller)
                is RemoteDialog.Input -> RemoteInputBody(current, controller)
                is RemoteDialog.Confirm -> RemoteConfirmBody(current, controller)
                is RemoteDialog.Sort -> RemoteSortBody(current, controller)
            }
        }
    }
}

@Composable
private fun RemoteFormField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    password: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    onDone: (() -> Unit)? = null,
) {
    Column(modifier) {
        Text(label, fontSize = 12.sp, color = GlassInk.Secondary)
        Spacer(Modifier.height(4.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .remoteInputBox()
                .padding(horizontal = 12.dp, vertical = 9.dp)
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(fontSize = 15.sp, color = GlassInk.Primary),
                cursorBrush = SolidColor(GlassInk.Blue),
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
                keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty() && placeholder.isNotEmpty()) {
                            Text(placeholder, fontSize = 15.sp, color = GlassInk.Hint)
                        }
                        inner()
                    }
                }
            )
        }
    }
}

@Composable
private fun ConnFormBody(
    dialog: RemoteDialog.ConnForm,
    controller: RemoteController,
) {
    val nonce = dialog.nonce
    val editing = dialog.editing
    var name by remember(nonce) { mutableStateOf(editing?.name ?: "") }
    var protocol by remember(nonce) { mutableStateOf(editing?.protocol ?: RemoteConn.PROTO_FTP) }
    var https by remember(nonce) { mutableStateOf(editing?.https ?: true) }
    var host by remember(nonce) { mutableStateOf(editing?.host ?: "") }
    var port by remember(nonce) {
        val initialPort = editing?.port?.takeIf { it > 0 } ?: RemoteConn.defaultPort(protocol, https)
        mutableStateOf(initialPort.toString())
    }
    var user by remember(nonce) { mutableStateOf(editing?.user ?: "") }
    var password by remember(nonce) { mutableStateOf(editing?.password ?: "") }
    var path by remember(nonce) { mutableStateOf(editing?.path ?: "/") }
    var error by remember(nonce) { mutableStateOf<String?>(null) }

    fun submit() {
        val h = host.trim()
        if (h.isEmpty()) {
            error = "请输入主机地址"
            return
        }
        val p = port.trim().toIntOrNull()
        if (p == null || p < 1 || p > 65535) {
            error = "端口无效（1-65535）"
            return
        }
        val conn = RemoteConn()
        conn.id = editing?.id
        conn.name = name.trim().ifEmpty { h }
        conn.protocol = protocol
        conn.host = h
        conn.port = p
        conn.user = user.trim()
        conn.password = password
        conn.privateKey = editing?.privateKey ?: ""
        conn.path = RemotePath.normalize(path.trim().ifEmpty { "/" })
        conn.https = protocol == RemoteConn.PROTO_WEBDAV && https
        controller.saveConn(conn)
    }

    Column(
        Modifier
            .heightIn(max = 540.dp)
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
    ) {
        Text(
            if (editing?.id.isNullOrBlank()) "新建连接" else "编辑连接",
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = GlassInk.Primary
        )
        Spacer(Modifier.height(12.dp))
        RemoteFormField(
            label = "名称（可选）",
            value = name,
            onValueChange = { name = it },
            placeholder = "留空使用主机地址"
        )
        Spacer(Modifier.height(10.dp))
        Text("协议", fontSize = 12.sp, color = GlassInk.Secondary)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val protos = listOf(
                RemoteConn.PROTO_FTP to "FTP",
                RemoteConn.PROTO_SFTP to "SFTP",
                RemoteConn.PROTO_WEBDAV to "WebDAV"
            )
            protos.forEachIndexed { index, (p, label) ->
                if (index > 0) Spacer(Modifier.width(8.dp))
                val selected = protocol == p
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (selected) GlassInk.Blue
                            else adaptiveColor(Color(0x0F000000), Color(0x14FFFFFF))
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            if (!selected) {
                                val oldDefault = RemoteConn.defaultPort(protocol, https)
                                val cur = port.trim().toIntOrNull()
                                protocol = p
                                if (p == RemoteConn.PROTO_WEBDAV) https = true
                                val newHttps = if (p == RemoteConn.PROTO_WEBDAV) https else false
                                if (cur == null || cur <= 0 || cur == oldDefault) {
                                    port = RemoteConn.defaultPort(p, newHttps).toString()
                                }
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(
                        label,
                        fontSize = 13.sp,
                        color = if (selected) Color.White else GlassInk.Secondary,
                        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Top) {
            RemoteFormField(
                label = "主机",
                value = host,
                onValueChange = { host = it },
                modifier = Modifier.weight(1f),
                placeholder = "192.168.1.10"
            )
            Spacer(Modifier.width(8.dp))
            RemoteFormField(
                label = "端口",
                value = port,
                onValueChange = { v -> port = v.filter { it.isDigit() }.take(5) },
                modifier = Modifier.width(84.dp),
                keyboardType = KeyboardType.Number
            )
        }
        Spacer(Modifier.height(10.dp))
        RemoteFormField(
            label = "用户名（可选）",
            value = user,
            onValueChange = { user = it },
            placeholder = if (protocol == RemoteConn.PROTO_FTP) "留空则匿名登录" else ""
        )
        Spacer(Modifier.height(10.dp))
        RemoteFormField(
            label = "密码",
            value = password,
            onValueChange = { password = it },
            password = true,
            keyboardType = KeyboardType.Password
        )
        if (!editing?.privateKey.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                "此连接使用 SFTP 私钥登录（密钥保持不变；如需更换密钥请用添加向导）",
                fontSize = 11.sp,
                color = GlassInk.Secondary,
                lineHeight = 16.sp
            )
        }
        Spacer(Modifier.height(10.dp))
        RemoteFormField(
            label = "远程路径",
            value = path,
            onValueChange = { path = it },
            placeholder = "/",
            imeAction = ImeAction.Done,
            onDone = { submit() }
        )
        if (protocol == RemoteConn.PROTO_WEBDAV) {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        val oldDefault = RemoteConn.defaultPort(RemoteConn.PROTO_WEBDAV, https)
                        val cur = port.trim().toIntOrNull()
                        val next = !https
                        https = next
                        if (cur == null || cur <= 0 || cur == oldDefault) {
                            port = RemoteConn.defaultPort(RemoteConn.PROTO_WEBDAV, next).toString()
                        }
                    }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("使用 HTTPS", fontSize = 14.sp, color = GlassInk.Primary)
                    Text("关闭则按 HTTP 明文连接", fontSize = 11.sp, color = GlassInk.Secondary)
                }
                RemoteCheckbox(checked = https)
            }
        }
        Box(Modifier.fillMaxWidth().height(28.dp).padding(top = 6.dp)) {
            if (error != null) {
                Text(error!!, fontSize = 13.sp, color = GlassInk.Red)
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            RemoteTextButton("取消", primary = false, onClick = { controller.dismissDialog() })
            Spacer(Modifier.width(8.dp))
            RemoteTextButton("保存", primary = true, onClick = { submit() })
        }
    }
}

@Composable
private fun RemoteCheckbox(checked: Boolean) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier
            .size(22.dp)
            .background(
                if (checked) GlassInk.Blue else adaptiveColor(Color(0x0F000000), Color(0x1AFFFFFF)),
                shape
            )
            .border(
                1.dp,
                if (checked) GlassInk.Blue else adaptiveColor(Color(0x33000000), Color(0x33FFFFFF)),
                shape
            ),
        contentAlignment = Alignment.Center
    ) {
        if (checked) {
            Icon(
                painter = painterResource(R.drawable.ic_check),
                contentDescription = null,
                tint = adaptiveColor(Color.White, Color(0xFF121212)),
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@Composable
private fun ConnMenuBody(
    dialog: RemoteDialog.ConnMenu,
    controller: RemoteController,
) {
    val conn = dialog.conn
    Column(Modifier.padding(20.dp)) {
        Text(
            conn.displayName() ?: conn.host ?: "连接",
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = GlassInk.Primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "${protocolLabelOf(conn.protocol)} · ${conn.host}:${conn.port}",
            fontSize = 12.sp,
            color = GlassInk.Secondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(14.dp))
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RemoteWideButton("编辑", primary = true, onClick = { controller.editConn(conn) })
            RemoteWideButton("复制连接串", primary = false, onClick = { controller.copyConnString(conn) })
            RemoteWideButton("删除", primary = false, danger = true, onClick = { controller.askDeleteConn(conn) })
            RemoteWideButton("取消", primary = false, onClick = { controller.dismissDialog() })
        }
    }
}

private fun protocolLabelOf(protocol: String?): String {
    return when (protocol) {
        RemoteConn.PROTO_SFTP -> "SFTP"
        RemoteConn.PROTO_WEBDAV -> "WebDAV"
        else -> "FTP"
    }
}

@Composable
private fun RemoteInputBody(
    dialog: RemoteDialog.Input,
    controller: RemoteController,
) {
    var value by remember(dialog.nonce) {
        mutableStateOf(
            TextFieldValue(
                text = dialog.initial,
                selection = TextRange(0, dialog.initial.length)
            )
        )
    }
    val focusRequester = remember { FocusRequester() }
    var edited by remember(dialog.nonce) { mutableStateOf(false) }
    LaunchedEffect(dialog.nonce) {
        kotlinx.coroutines.android.awaitFrame()
        runCatching { focusRequester.requestFocus() }
    }
    LaunchedEffect(dialog.error) {
        if (!dialog.error.isNullOrEmpty()) edited = false
    }
    Column(Modifier.padding(20.dp)) {
        Text(dialog.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = GlassInk.Primary)
        Spacer(Modifier.height(14.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .remoteInputBox()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            BasicTextField(
                value = value,
                onValueChange = {
                    value = it
                    edited = true
                },
                singleLine = true,
                textStyle = TextStyle(fontSize = 16.sp, color = GlassInk.Primary),
                cursorBrush = SolidColor(GlassInk.Blue),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { controller.submitInput(value.text) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
            )
        }
        Box(Modifier.fillMaxWidth().height(26.dp).padding(top = 6.dp)) {
            val shownError = if (edited) null else dialog.error
            if (shownError != null) {
                Text(shownError, fontSize = 13.sp, color = GlassInk.Red)
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            RemoteTextButton("取消", primary = false, onClick = { controller.dismissDialog() })
            Spacer(Modifier.width(8.dp))
            RemoteTextButton("确定", primary = true, onClick = { controller.submitInput(value.text) })
        }
    }
}

@Composable
private fun RemoteConfirmBody(
    dialog: RemoteDialog.Confirm,
    controller: RemoteController,
) {
    Column(Modifier.padding(20.dp)) {
        Text(dialog.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = GlassInk.Primary)
        Spacer(Modifier.height(10.dp))
        Text(dialog.message, fontSize = 14.sp, color = GlassInk.Secondary, lineHeight = 21.sp)
        Spacer(Modifier.height(20.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            RemoteTextButton("取消", primary = false, onClick = { controller.dismissDialog() })
            Spacer(Modifier.width(8.dp))
            RemoteTextButton(
                dialog.confirmLabel,
                primary = true,
                danger = true,
                onClick = { controller.confirmDialog() }
            )
        }
    }
}

@Composable
private fun RemoteSortBody(
    dialog: RemoteDialog.Sort,
    controller: RemoteController,
) {
    Column(Modifier.padding(20.dp)) {
        Text("排序方式", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = GlassInk.Primary)
        Spacer(Modifier.height(12.dp))
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val options = listOf(
                0 to "按名称（文件夹在前）",
                1 to "按时间（最新在前）",
                2 to "按大小（最大在前）"
            )
            options.forEach { (mode, label) ->
                RemoteWideButton(
                    label = label,
                    primary = dialog.current == mode,
                    onClick = { controller.applySortMode(mode) }
                )
            }
            RemoteWideButton("取消", primary = false, onClick = { controller.dismissDialog() })
        }
    }
}

@Composable
private fun RemoteWideButton(
    label: String,
    primary: Boolean,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .let { m ->
                if (primary) {
                    m.background(if (danger) GlassInk.Red else GlassInk.Blue, shape)
                } else {
                    m.background(
                        if (danger) adaptiveColor(Color(0x14D32F2F), Color(0x26EF5350))
                        else adaptiveColor(Color(0x0F000000), Color(0x14FFFFFF)),
                        shape
                    )
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = when {
                primary -> adaptiveColor(Color.White, Color(0xFF121212))
                danger -> GlassInk.Red
                else -> GlassInk.Blue
            }
        )
    }
}

@Composable
private fun RemoteTextButton(
    label: String,
    primary: Boolean,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .height(40.dp)
            .let { m ->
                if (primary) {
                    m.background(if (danger) GlassInk.Red else GlassInk.Blue, shape)
                } else {
                    m.background(adaptiveColor(Color(0x0F000000), Color(0x14FFFFFF)), shape)
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = if (primary) adaptiveColor(Color.White, Color(0xFF121212)) else GlassInk.Blue
        )
    }
}

// ───────────────────────── 进度卡 ─────────────────────────

@Composable
private fun RemoteProgressLayer(
    backdrop: Backdrop?,
    progress: RemoteProgress?,
) {
    var shown by remember { mutableStateOf<RemoteProgress?>(null) }
    val scale = remember { Animatable(0.96f) }
    val appearAlpha = remember { Animatable(0f) }
    val fraction = remember { Animatable(0f) }

    LaunchedEffect(progress) {
        if (progress != null) {
            val first = shown == null
            shown = progress
            if (first) {
                scale.snapTo(0.96f)
                appearAlpha.snapTo(0f)
                fraction.snapTo(if (progress.max > 0) progress.progress / progress.max.toFloat() else 0f)
            }
            if (first || scale.value < 1f) {
                scale.animateTo(1f, tween(180, easing = GlassMotion.EmphasizedDecelerate))
            }
            if (first || appearAlpha.value < 1f) {
                appearAlpha.animateTo(1f, tween(160, easing = GlassMotion.EmphasizedDecelerate))
            }
        } else if (shown != null) {
            appearAlpha.animateTo(0f, tween(140, easing = GlassMotion.EmphasizedAccelerate))
            shown = null
        }
    }

    LaunchedEffect(progress?.progress, progress?.max, progress?.indeterminate) {
        val p = progress ?: return@LaunchedEffect
        if (p.indeterminate) return@LaunchedEffect
        val target = if (p.max > 0) p.progress / p.max.toFloat() else 0f
        if (target < fraction.value) {
            fraction.snapTo(target)
        } else {
            fraction.animateTo(target, tween(120, easing = LinearEasing))
        }
    }

    val current = shown ?: return
    val layerBlock: GraphicsLayerScope.() -> Unit = {
        alpha = appearAlpha.value
        scaleX = scale.value
        scaleY = scale.value
    }

    Box(
        Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = progress != null
            ) {},
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = appearAlpha.value }
                .background(Color(GlassMotion.DIALOG_SCRIM_ARGB))
        )
        Box(
            Modifier
                .widthIn(min = 260.dp, max = 320.dp)
                .padding(horizontal = 20.dp)
                .glassSurface(
                    backdrop = backdrop,
                    shape = RoundedCornerShape(20.dp),
                    tint = adaptiveColor(Color(0xC0FFFFFF), Color(0xC01E1E1E)),
                    fallback = adaptiveColor(Color(0xF7FFFFFF), Color(0xF71E1E1E)),
                    layerBlock = layerBlock,
                    blurDp = 10f
                )
        ) {
            Column(Modifier.padding(20.dp)) {
                Text(current.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = GlassInk.Primary)
                Spacer(Modifier.height(8.dp))
                Text(current.message, fontSize = 13.sp, color = GlassInk.Secondary)
                Spacer(Modifier.height(16.dp))
                if (current.indeterminate) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.CenterHorizontally).size(32.dp),
                        color = GlassInk.Blue,
                        strokeWidth = 3.dp,
                        trackColor = adaptiveColor(Color(0x1A000000), Color(0x1AFFFFFF))
                    )
                } else {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .background(
                                adaptiveColor(Color(0x1A000000), Color(0x1AFFFFFF)),
                                CircleShape
                            )
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(fraction.value.coerceIn(0f, 1f))
                                .fillMaxHeight()
                                .background(GlassInk.Blue, CircleShape)
                        )
                    }
                }
            }
        }
    }
}
