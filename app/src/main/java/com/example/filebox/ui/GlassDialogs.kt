package com.example.filebox.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.filebox.R
import com.kyant.backdrop.Backdrop
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * 命名输入框底：半透明膜 + 可见细描边（浅色 18% 黑，深色 25% 白）。
 *
 * 原先走 [glassLook] 的默认白边，浅色模式下白边压在白膜上等于没有轮廓，
 * 输入框边界看不见。这里只补边线：圆角、底色、透明度与原来逐值一致，其余一概不动。
 */
@Composable
private fun Modifier.dialogInputBox(): Modifier {
    val shape = RoundedCornerShape(10.dp)
    return this
        .clip(shape)
        .background(adaptiveColor(Color(0x8CFFFFFF), Color(0x8C2A2A2A)), shape)
        .border(1.dp, adaptiveColor(Color(0x2E000000), Color(0x40FFFFFF)), shape)
}

/**
 * 玻璃对话框（新建文件夹 / 重命名 / 删除确认）。
 *
 * 用同窗浮层而不是 Dialog：Dialog 是独立 Window，采不到页面的 LayerBackdrop。
 * 打开时内容层会被 [FileBoxApp] 加一层 blur（Android 12+ 生效），
 * 于是玻璃卡背后是虚化的列表 = 磨砂玻璃窗的观感。
 */
@Composable
fun GlassDialogLayer(
    backdrop: Backdrop?,
    dialog: DialogUi?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    onSettingsToggle: (Boolean) -> Unit,
    onZipConfirm: (baseName: String, ext: String) -> Unit,
    onUnzipConfirm: (folderName: String) -> Unit,
    onPickDir: () -> Unit,
    onDirEnter: (String) -> Unit,
    onDirUp: () -> Unit,
    onDirConfirm: () -> Unit,
    onDirCancel: () -> Unit,
    onOpenRemote: () -> Unit,
    onRemotePick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var shown by remember { mutableStateOf<DialogUi?>(null) }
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

    val layerBlock: androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit = {
        alpha = appearAlpha.value
        scaleX = scale.value
        scaleY = scale.value
    }

    Box(
        modifier
            .fillMaxSize()
            .imePadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .fillMaxSize()
                // 遮罩跟着卡片一起淡入淡出（appearAlpha）。
                // 原来这层是静态的：打开一帧变暗，关闭时卡片淡出完 → 整层撤掉 → 整屏亮度一帧跳回（“闪一下”）。
                .graphicsLayer { alpha = appearAlpha.value }
                .background(Color(GlassMotion.DIALOG_SCRIM_ARGB))
        )

        Box(
            Modifier
                .widthIn(min = 280.dp, max = 340.dp)
                .padding(horizontal = 20.dp)
                // 卡片自身吞掉点击，点内部不会关闭
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}
                .glassSurface(
                    backdrop = backdrop,
                    shape = RoundedCornerShape(20.dp),
                    // 卡片自己做强模糊 + 高白膜：磨砂玻璃窗的观感必须来自玻璃采样本身
                    // （Modifier.blur 只作用于 Compose 图层，AndroidView 里的列表不受影响）
                    // 2026-11-07：模糊 20→10dp、白膜 0x66→0xC0、去掉白描边——
                    // 重模糊 + 描边是"脏"的来源，浅色磨砂靠膜厚压住底、不靠糊。
                    tint = adaptiveColor(Color(0xC0FFFFFF), Color(0xC01E1E1E)),
                    fallback = adaptiveColor(Color(0xF7FFFFFF), Color(0xF71E1E1E)),
                    layerBlock = layerBlock,
                    blurDp = 10f,
                )
        ) {
            when (current) {
                is DialogUi.Input -> InputDialogBody(current, onConfirm, onDismiss)
                is DialogUi.Rename -> RenameDialogBody(current, onConfirm, onDismiss)
                is DialogUi.Confirm -> ConfirmDialogBody(current, onConfirm, onDismiss)
                is DialogUi.Conflict -> ConflictDialogBody(current, onConfirm, onDismiss)
                is DialogUi.Settings -> SettingsDialogBody(current, onSettingsToggle, onOpenRemote, onDismiss)
                is DialogUi.Zip -> ZipDialogBody(current, onZipConfirm, onPickDir, onDismiss)
                is DialogUi.Unzip -> UnzipDialogBody(current, onUnzipConfirm, onPickDir, onDismiss)
                is DialogUi.DirPicker -> DirPickerDialogBody(
                    current, onDirEnter, onDirUp, onDirConfirm, onDirCancel
                )
                is DialogUi.RemoteChooser -> RemoteChooserDialogBody(current, onRemotePick, onDismiss)
            }
        }
    }
}

@Composable
private fun InputDialogBody(
    dialog: DialogUi.Input,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    // 以 nonce 为重建依据：每次真正打开对话框自增 → 回到默认名；
    // 校验失败回填时 nonce 不变 → 用户已改的字保住。
    var value by remember(dialog.nonce) {
        mutableStateOf(
            TextFieldValue(
                text = dialog.initial,
                selection = TextRange(0, dialog.initial.length)
            )
        )
    }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(dialog.nonce) {
        // 等一帧让输入框完成布局再请求焦点：入场动画期间请求可能落空（静默失败）
        kotlinx.coroutines.android.awaitFrame()
        runCatching { focusRequester.requestFocus() }
    }
    // 用户开始改字后先隐藏上一条错误（区域高度不变，只清文字）；新错误回来再显示
    var edited by remember(dialog.nonce) { mutableStateOf(false) }
    LaunchedEffect(dialog.error) {
        if (!dialog.error.isNullOrEmpty()) edited = false
    }

    Column(Modifier.padding(20.dp)) {
        Text(dialog.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = GlassInk.Primary)
        Spacer(Modifier.height(14.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .dialogInputBox()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            BasicTextField(
                value = value,
                onValueChange = { value = it; edited = true },
                singleLine = true,
                textStyle = TextStyle(fontSize = 16.sp, color = GlassInk.Primary),
                cursorBrush = SolidColor(GlassInk.Blue),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onConfirm(value.text) }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
            )
        }
        // 错误区固定高度：错误出现/消失不改变卡片高度，
        // 否则居中布局会整体位移（每次校验失败卡片都"跳一下"）
        Box(Modifier.fillMaxWidth().height(26.dp).padding(top = 6.dp)) {
            val shownError = if (edited) null else dialog.error
            if (shownError != null) {
                Text(shownError, fontSize = 13.sp, color = GlassInk.Red)
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            DialogTextButton("取消", primary = false, onClick = onDismiss)
            Spacer(Modifier.width(8.dp))
            DialogTextButton("确定", primary = true, onClick = { onConfirm(value.text) })
        }
    }
}

/**
 * 压缩对话框：名称只填基础名、后缀固定显示在框外（不进输入框）；
 * 格式 7z（默认）/ zip 可切；保存位置整行可点更换。
 */
@Composable
private fun ZipDialogBody(
    dialog: DialogUi.Zip,
    onConfirm: (baseName: String, ext: String) -> Unit,
    onPickDir: () -> Unit,
    onDismiss: () -> Unit,
) {
    // 以 nonce 为重建依据：重开回到默认名；校验失败 / 换目录回填时 nonce 不变 → 保住已改的字
    var base by remember(dialog.nonce) {
        mutableStateOf(
            TextFieldValue(
                text = dialog.baseName,
                selection = TextRange(0, dialog.baseName.length)
            )
        )
    }
    var ext by remember(dialog.nonce) { mutableStateOf(dialog.ext) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(dialog.nonce) {
        // 等一帧让输入框完成布局再请求焦点（入场动画期间请求可能落空）
        kotlinx.coroutines.android.awaitFrame()
        runCatching { focusRequester.requestFocus() }
    }
    var edited by remember(dialog.nonce) { mutableStateOf(false) }
    LaunchedEffect(dialog.error) {
        if (!dialog.error.isNullOrEmpty()) edited = false
    }
    Column(Modifier.padding(20.dp)) {
        Text(dialog.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = GlassInk.Primary)
        Spacer(Modifier.height(14.dp))
        // 名称行：基础名输入框 + 「.」 + 固定后缀文本
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .weight(1f)
                    .dialogInputBox()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                BasicTextField(
                    value = base,
                    onValueChange = { base = it; edited = true },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 16.sp, color = GlassInk.Primary),
                    cursorBrush = SolidColor(GlassInk.Blue),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onConfirm(base.text, ext) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(".", fontSize = 16.sp, color = GlassInk.Secondary)
            Spacer(Modifier.width(4.dp))
            Text(ext, fontSize = 16.sp, color = GlassInk.Secondary)
        }
        Spacer(Modifier.height(12.dp))
        // 格式切换：7z 默认；zip 给「对方打不开 7z」的场合用
        Row(verticalAlignment = Alignment.CenterVertically) {
            FormatChip("7z", selected = ext == "7z") { ext = "7z" }
            Spacer(Modifier.width(8.dp))
            FormatChip("zip", selected = ext == "zip") { ext = "zip" }
        }
        Spacer(Modifier.height(12.dp))
        // 保存位置：整行可点，换目录
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onPickDir)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_folder),
                contentDescription = null,
                tint = GlassInk.Blue,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                dialog.destDir,
                fontSize = 13.sp,
                color = GlassInk.Secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Text("更改", fontSize = 13.sp, color = GlassInk.Blue)
        }
        Text(
            "将打包 ${dialog.count} 个项目",
            fontSize = 12.sp,
            color = GlassInk.Secondary
        )
        // 错误区固定高度：出现/消失不改变卡片高度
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
            DialogTextButton("取消", primary = false, onClick = onDismiss)
            Spacer(Modifier.width(8.dp))
            DialogTextButton("确定", primary = true, onClick = { onConfirm(base.text, ext) })
        }
    }
}

/**
 * 解压对话框：压缩包名只作展示；文件夹名可改、解压位置可换。
 */
@Composable
private fun UnzipDialogBody(
    dialog: DialogUi.Unzip,
    onConfirm: (folderName: String) -> Unit,
    onPickDir: () -> Unit,
    onDismiss: () -> Unit,
) {
    var folder by remember(dialog.nonce) {
        mutableStateOf(
            TextFieldValue(
                text = dialog.folderName,
                selection = TextRange(0, dialog.folderName.length)
            )
        )
    }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(dialog.nonce) {
        kotlinx.coroutines.android.awaitFrame()
        runCatching { focusRequester.requestFocus() }
    }
    var edited by remember(dialog.nonce) { mutableStateOf(false) }
    LaunchedEffect(dialog.error) {
        if (!dialog.error.isNullOrEmpty()) edited = false
    }
    Column(Modifier.padding(20.dp)) {
        Text(dialog.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = GlassInk.Primary)
        Spacer(Modifier.height(6.dp))
        Text(
            dialog.archiveName,
            fontSize = 12.sp,
            color = GlassInk.Secondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .dialogInputBox()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            BasicTextField(
                value = folder,
                onValueChange = { folder = it; edited = true },
                singleLine = true,
                textStyle = TextStyle(fontSize = 16.sp, color = GlassInk.Primary),
                cursorBrush = SolidColor(GlassInk.Blue),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onConfirm(folder.text) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester)
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onPickDir)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_folder),
                contentDescription = null,
                tint = GlassInk.Blue,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                dialog.destDir,
                fontSize = 13.sp,
                color = GlassInk.Secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Text("更改", fontSize = 13.sp, color = GlassInk.Blue)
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
            DialogTextButton("取消", primary = false, onClick = onDismiss)
            Spacer(Modifier.width(8.dp))
            DialogTextButton("确定", primary = true, onClick = { onConfirm(folder.text) })
        }
    }
}

/**
 * 目录选择器：只列子文件夹；「上一级」返回父目录，「选择此处」把当前路径回填给压缩/解压对话框。
 */
@Composable
private fun DirPickerDialogBody(
    dialog: DialogUi.DirPicker,
    onEnter: (String) -> Unit,
    onUp: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(Modifier.padding(20.dp)) {
        Text(dialog.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = GlassInk.Primary)
        Spacer(Modifier.height(10.dp))
        Text(
            dialog.path,
            fontSize = 12.sp,
            color = GlassInk.Secondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(10.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp)
                .verticalScroll(rememberScrollState())
        ) {
            if (dialog.dirs.isEmpty()) {
                Text(
                    "无子文件夹",
                    fontSize = 13.sp,
                    color = GlassInk.Secondary,
                    modifier = Modifier.padding(vertical = 10.dp)
                )
            } else {
                dialog.dirs.forEach { name ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onEnter(name) }
                            .padding(vertical = 9.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_folder),
                            contentDescription = null,
                            tint = GlassInk.Blue,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            name,
                            fontSize = 15.sp,
                            color = GlassInk.Primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (dialog.canGoUp) {
                DialogTextButton("上一级", primary = false, onClick = onUp)
            }
            Spacer(Modifier.weight(1f))
            DialogTextButton("取消", primary = false, onClick = onCancel)
            Spacer(Modifier.width(8.dp))
            DialogTextButton("选择此处", primary = true, onClick = onConfirm)
        }
    }
}

/** 压缩格式小胶囊：选中填充主色，未选中浅底。 */
@Composable
private fun FormatChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (selected) GlassInk.Blue
                else adaptiveColor(Color(0x0F000000), Color(0x14FFFFFF))
            )
            .clickable(onClick = onClick)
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

/** 主名输入框最多显示的行数：超过后框内滚动，不再长高。 */
private const val MAX_NAME_LINES = 5

/**
 * 输入框自适应高度：子级按「不限高」测量（拿到换行后的自然高度），向父级只报动画高度，
 * 内容一律从顶部往下铺 —— 框体是「向下长高」的，顶边不动、底边随动画下移。
 *
 * 外层 [dialogInputBox] 的圆角底与描边画在这个动画高度上，动画途中多出来的一截文字被圆角裁掉。
 * 动画值还没起步（首帧测量）时直接报自然高度，避免对话框刚弹出时闪一帧塌陷。
 */
private fun Modifier.animatedFieldHeight(
    animatedHeightPx: Int,
    onNaturalHeight: (Int) -> Unit,
): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(
        constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
    )
    onNaturalHeight(placeable.height)
    val height = (if (animatedHeightPx > 0) animatedHeightPx else placeable.height)
        .coerceIn(constraints.minHeight, constraints.maxHeight)
    layout(placeable.width, height) { placeable.place(0, 0) }
}

/**
 * 滤掉换行符：文件名里不能有换行（多行输入框的软键盘「换行」或粘贴会带进来）。
 * 光标 / 选区按被删掉的字符数前移，输入位置不跳动。
 */
private fun TextFieldValue.withoutNewlines(): TextFieldValue {
    if (!text.contains('\n') && !text.contains('\r')) return this
    fun keepBefore(index: Int): Int {
        var kept = 0
        for (i in 0 until index.coerceAtMost(text.length)) {
            val c = text[i]
            if (c != '\n' && c != '\r') kept++
        }
        return kept
    }
    return TextFieldValue(
        text = text.filter { it != '\n' && it != '\r' },
        selection = TextRange(keepBefore(selection.min), keepBefore(selection.max))
    )
}

/**
 * 重命名主名输入框：文件名超过框宽自动换行（最多 [MAX_NAME_LINES] 行）；
 * 换行后框体向下长高、卡片随之变高，高度变化走平滑动画。
 */
@Composable
private fun WrappingNameField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    onDone: () -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    // 换行后的自然高度（测量阶段回填）与当前显示高度（动画值）
    var naturalHeight by remember { mutableStateOf(0) }
    val heightAnim = remember { Animatable(0f) }
    LaunchedEffect(naturalHeight) {
        if (naturalHeight <= 0) return@LaunchedEffect
        if (heightAnim.value <= 0f) {
            // 首次测量：直接落到自然高度，不做动画（否则对话框一打开就「长」一下）
            heightAnim.snapTo(naturalHeight.toFloat())
        } else {
            heightAnim.animateTo(
                naturalHeight.toFloat(),
                tween(GlassMotion.FIELD_GROW_MS, easing = GlassMotion.EmphasizedDecelerate)
            )
        }
    }
    Box(
        modifier
            .dialogInputBox()
            .animatedFieldHeight(heightAnim.value.toInt()) { naturalHeight = it }
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            // 多行：超宽自动折行；超过 5 行后框内滚动，框高不再变
            singleLine = false,
            maxLines = MAX_NAME_LINES,
            textStyle = TextStyle(fontSize = 16.sp, color = GlassInk.Primary),
            cursorBrush = SolidColor(GlassInk.Blue),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
        )
    }
}

@Composable
private fun RenameDialogBody(
    dialog: DialogUi.Rename,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    // 以 nonce 为重建依据：每次真正打开对话框自增 → 两个框回到默认名；
    // 校验失败回填时 nonce 不变 → 用户已改的字保住。
    var base by remember(dialog.nonce) {
        mutableStateOf(
            TextFieldValue(
                text = dialog.baseName,
                selection = TextRange(0, dialog.baseName.length)
            )
        )
    }
    // 后缀预填但不全选：初始光标收在末尾，避免出现整段蓝色选中态。
    var ext by remember(dialog.nonce) {
        mutableStateOf(
            TextFieldValue(
                text = dialog.extension,
                selection = TextRange(dialog.extension.length)
            )
        )
    }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(dialog.nonce) {
        // 只让主名框自动聚焦并全选（TextRange(0, length) 在 remember 里已设）；
        // 后缀框不请求焦点，避免弹出键盘后把光标错落到后缀上。
        // 等一帧让输入框完成布局再请求：入场动画期间请求可能落空（静默失败）。
        kotlinx.coroutines.android.awaitFrame()
        runCatching { focusRequester.requestFocus() }
    }
    var edited by remember(dialog.nonce) { mutableStateOf(false) }
    LaunchedEffect(dialog.error) {
        if (!dialog.error.isNullOrEmpty()) edited = false
    }
    // 主名 + 后缀拼回完整文件名；后缀为空时不带点（隐藏文件 .gitignore 主名含前导点、后缀为空）
    val fullName = base.text + if (ext.text.isEmpty()) "" else "." + ext.text

    Column(Modifier.padding(20.dp)) {
        Text(dialog.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = GlassInk.Primary)
        Spacer(Modifier.height(14.dp))
        // 顶对齐：主名框换行后向下长高，后缀框与点号留在第一行不动
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top
        ) {
            WrappingNameField(
                value = base,
                onValueChange = { base = it.withoutNewlines(); edited = true },
                onDone = { onConfirm(fullName) },
                focusRequester = focusRequester,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(6.dp))
            // 点号补 10dp 上内边距：与输入框里第一行文字对齐（输入框自带 10dp 上下内边距）
            Text(
                ".",
                fontSize = 16.sp,
                color = GlassInk.Secondary,
                modifier = Modifier.padding(top = 10.dp)
            )
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier
                    // 约 5 个字母宽：16sp 实测常见后缀（最宽 webm≈43.5dp）+ 左右内边距 20dp + 光标余量。
                    .width(68.dp)
                    .dialogInputBox()
                    .padding(horizontal = 10.dp, vertical = 10.dp)
            ) {
                BasicTextField(
                    value = ext,
                    onValueChange = { ext = it; edited = true },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 16.sp, color = GlassInk.Primary),
                    cursorBrush = SolidColor(GlassInk.Blue),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { onConfirm(fullName) }),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        // 错误区固定高度：错误出现/消失不改变卡片高度（沿用 InputDialogBody 的做法）
        Box(Modifier.fillMaxWidth().height(26.dp).padding(top = 6.dp)) {
            val shownError = if (edited) null else dialog.error
            if (shownError != null) {
                Text(shownError, fontSize = 13.sp, color = GlassInk.Red)
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            DialogTextButton("取消", primary = false, onClick = onDismiss)
            Spacer(Modifier.width(8.dp))
            DialogTextButton("确定", primary = true, onClick = { onConfirm(fullName) })
        }
    }
}

@Composable
private fun ConflictDialogBody(
    dialog: DialogUi.Conflict,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Column(Modifier.padding(20.dp)) {
        Text(dialog.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = GlassInk.Primary)
        Spacer(Modifier.height(10.dp))
        Text(dialog.message, fontSize = 14.sp, color = GlassInk.Secondary, lineHeight = 21.sp)
        Spacer(Modifier.height(20.dp))
        // 选项整行宽、竖向排列：文案能完整显示；覆盖不可逆，与保留两者拉开间距防误触
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DialogWideButton(
                label = dialog.keepBothLabel,
                primary = true,
                onClick = { onConfirm(DialogUi.Conflict.CHOICE_KEEP_BOTH) }
            )
            DialogWideButton(
                label = dialog.overwriteLabel,
                primary = false,
                danger = true,
                onClick = { onConfirm(DialogUi.Conflict.CHOICE_OVERWRITE) }
            )
            DialogWideButton(
                label = "取消",
                primary = false,
                onClick = onDismiss
            )
        }
    }
}

@Composable
private fun ConfirmDialogBody(
    dialog: DialogUi.Confirm,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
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
            DialogTextButton("取消", primary = false, onClick = onDismiss)
            Spacer(Modifier.width(8.dp))
            DialogTextButton(dialog.confirmLabel, primary = true, danger = true, onClick = { onConfirm("") })
        }
    }
}

@Composable
private fun SettingsDialogBody(
    dialog: DialogUi.Settings,
    onToggleShowHidden: (Boolean) -> Unit,
    onOpenRemote: () -> Unit,
    onDismiss: () -> Unit,
) {
    // 勾选即时生效：勾选外观由本地面板状态维护，外层 dialog 对象不重建
    // （重建会让 GlassDialogLayer 的 LaunchedEffect(dialog) 重放入场动画）
    var showHidden by remember(dialog) { mutableStateOf(dialog.showHidden) }
    Column(Modifier.padding(20.dp)) {
        Text(dialog.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = GlassInk.Primary)
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    showHidden = !showHidden
                    onToggleShowHidden(showHidden)
                }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("显示隐藏文件", fontSize = 15.sp, color = GlassInk.Primary)
                Spacer(Modifier.height(4.dp))
                Text(
                    "开启后，以“.”开头的文件与文件夹将一并列出。",
                    fontSize = 12.sp,
                    color = GlassInk.Secondary,
                    lineHeight = 17.sp
                )
            }
            Spacer(Modifier.width(12.dp))
            GlassCheckbox(checked = showHidden)
        }
        Spacer(Modifier.height(4.dp))
        // 远程文件管理入口：独立一行，点开即关闭设置面板并进入远程连接列表
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    onDismiss()
                    onOpenRemote()
                }
                .padding(vertical = 9.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("远程连接", fontSize = 15.sp, color = GlassInk.Primary)
                Spacer(Modifier.height(4.dp))
                Text(
                    "管理 FTP / SFTP / WebDAV 连接，浏览并传输远程文件。",
                    fontSize = 12.sp,
                    color = GlassInk.Secondary,
                    lineHeight = 17.sp
                )
            }
            Spacer(Modifier.width(12.dp))
            Text("进入", fontSize = 13.sp, color = GlassInk.Blue)
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            DialogTextButton("关闭", primary = true, onClick = onDismiss)
        }
    }
}

/**
 * 上传到远程的连接选择框：列出已有连接（名称 + 协议/主机），点一行即用该连接开始上传。
 */
@Composable
private fun RemoteChooserDialogBody(
    dialog: DialogUi.RemoteChooser,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Column(Modifier.padding(20.dp)) {
        Text(dialog.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = GlassInk.Primary)
        Spacer(Modifier.height(6.dp))
        Text(
            "选择要上传到的远程连接，文件将上传到该连接的起始目录。",
            fontSize = 12.sp,
            color = GlassInk.Secondary,
            lineHeight = 17.sp
        )
        Spacer(Modifier.height(10.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 240.dp)
                .verticalScroll(rememberScrollState())
        ) {
            dialog.choices.forEach { choice ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onPick(choice.id) }
                        .padding(vertical = 8.dp, horizontal = 4.dp)
                ) {
                    Text(
                        choice.title,
                        fontSize = 15.sp,
                        color = GlassInk.Primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        choice.subtitle,
                        fontSize = 12.sp,
                        color = GlassInk.Secondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            DialogTextButton("取消", primary = false, onClick = onDismiss)
        }
    }
}

/** 玻璃面板用勾选框：圆角方框，选中时填充主色并显示白色对勾。 */
@Composable
private fun GlassCheckbox(checked: Boolean) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier
            .size(22.dp)
            .background(if (checked) GlassInk.Blue else adaptiveColor(Color(0x0F000000), Color(0x1AFFFFFF)), shape)
            .border(1.dp, if (checked) GlassInk.Blue else adaptiveColor(Color(0x33000000), Color(0x33FFFFFF)), shape),
        contentAlignment = Alignment.Center
    ) {
        if (checked) {
            Icon(
                painter = painterResource(R.drawable.ic_check),
                contentDescription = null,
                // 对勾：浅色蓝底用白勾，深色浅蓝底用深色勾（对比度）
                tint = adaptiveColor(Color.White, Color(0xFF121212)),
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

/**
 * 整行宽按钮：冲突选择这类「多个并列决策」的对话框用，
 * 选项文字能完整显示不被挤压。宽度由父容器给定。
 */
@Composable
private fun DialogWideButton(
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
                    m.background(if (danger) adaptiveColor(Color(0x14D32F2F), Color(0x26EF5350)) else adaptiveColor(Color(0x0F000000), Color(0x14FFFFFF)), shape)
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
private fun DialogTextButton(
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
                    m.background(
                        if (danger) GlassInk.Red else GlassInk.Blue,
                        shape
                    )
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

/** 进度卡（复制 / 移动 / 删除 / 压缩）。原 ProgressDialog 的替代：不可取消、无按钮。 */
@Composable
fun GlassProgressLayer(
    backdrop: Backdrop?,
    progress: ProgressUi?,
    modifier: Modifier = Modifier,
) {
    var shown by remember { mutableStateOf<ProgressUi?>(null) }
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
            // 进度更新会重启 effect 并取消入场协程，补「未到 1 继续跑」避免停在中间值
            if (first || scale.value < 1f) {
                scale.animateTo(1f, tween(180, easing = GlassMotion.EmphasizedDecelerate))
            }
            if (first || appearAlpha.value < 1f) {
                appearAlpha.animateTo(1f, tween(160, easing = GlassMotion.EmphasizedDecelerate))
            }
        } else if (shown != null) {
            // 淡出后收起（原来立即撤掉 → 黑遮罩一帧消失 = 闪）。
            // 退场这 140ms 里 clickable 已关掉（见下面 enabled = progress != null），不会挡住紧接着的对话框。
            appearAlpha.animateTo(0f, tween(140, easing = GlassMotion.EmphasizedAccelerate))
            shown = null
        }
    }

    // 进度推进与文案更新：平滑补间，避免每个 onProgressUpdate 跳一下
    LaunchedEffect(progress?.progress, progress?.max, progress?.indeterminate) {
        val p = progress ?: return@LaunchedEffect
        // 转圈分支不碰条子：否则转圈期间 fraction 会被写成 0，切回实心条时先倒着跳一下
        if (p.indeterminate) return@LaunchedEffect
        val target = if (p.max > 0) p.progress / p.max.toFloat() else 0f
        if (target < fraction.value) {
            // 新任务从头开始：绝不让条子倒着走（连续两个任务时旧值还留在 fraction 上）
            fraction.snapTo(target)
        } else {
            // 线性缓动：tween 默认的 FastOutSlowIn 每段末尾都会减速停住，
            // 字节级高频更新时观感就是「卡一下、走一下」
            fraction.animateTo(target, tween(120, easing = LinearEasing))
        }
    }

    val current = shown ?: return
    // 2026-12-27：alpha 也走 layerBlock（对话框卡片的 appearAlpha 淡出实测生效——录屏里卡片亮度连续下降）。
    // （此前“layerBlock 只认 rotation/scale、alpha 被忽略”的旧结论与实测不符，已按实测更正。）
    val layerBlock: androidx.compose.ui.graphics.GraphicsLayerScope.() -> Unit = {
        alpha = appearAlpha.value
        scaleX = scale.value
        scaleY = scale.value
    }

    Box(
        modifier.fillMaxSize().clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            enabled = progress != null   // 退场淡出的 140ms 不吞触摸，免得挡住紧接着的对话框
        ) { /* 吞掉触摸：进度中不可交互 */ },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.fillMaxSize()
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
                    // 卡片自己做强模糊 + 高白膜：磨砂玻璃窗的观感必须来自玻璃采样本身
                    // （Modifier.blur 只作用于 Compose 图层，AndroidView 里的列表不受影响）
                    tint = adaptiveColor(Color(0xC0FFFFFF), Color(0xC01E1E1E)),
                    fallback = adaptiveColor(Color(0xF7FFFFFF), Color(0xF71E1E1E)),
                    layerBlock = layerBlock,
                    blurDp = 10f,
                )
        ) {
            Column(Modifier.padding(20.dp)) {
                Text(current.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = GlassInk.Primary)
                Spacer(Modifier.height(8.dp))
                Text(current.message, fontSize = 13.sp, color = GlassInk.Secondary)
                Spacer(Modifier.height(16.dp))
                if (current.indeterminate) {
                    // 不确定进度（保存分享等）：转圈替代横条，圈心与卡片中轴对齐
                    CircularProgressIndicator(
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .size(32.dp),
                        color = GlassInk.Blue,
                        strokeWidth = 3.dp,
                        trackColor = adaptiveColor(Color(0x1A000000), Color(0x1AFFFFFF)),
                    )
                } else {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .background(adaptiveColor(Color(0x1A000000), Color(0x1AFFFFFF)), CircleShape)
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
