package com.example.filebox.ui

import android.graphics.Rect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.recyclerview.widget.RecyclerView
import java.io.File

/**
 * 文件盒子 UI 状态。
 *
 * 设计原则：**业务逻辑留在 MainActivity（Java），UI 只读这里的状态**。
 * 所有字段都是 Compose 的 snapshot state，Java 侧直接 set 即可触发重组；
 * 状态只在主线程写（Activity 的回调与 AsyncTask 的 post 均在主线程）。
 */

/** 面包屑一段（dir 为空 = 不可点击的根前缀）。 */
data class Crumb(val dir: File, val label: String, val current: Boolean)

/**
 * 标签页一条（业务侧给）。[id] 由 MainActivity 分配、标签生命期内不变，UI 动画用它当 key；
 * [title] 是该标签当前目录的显示名；[active] 标记当前激活的那个。
 */
data class TabUi(val id: Int, val title: String, val active: Boolean)

/** 上下文菜单一行。 */
data class MenuItemUi @JvmOverloads constructor(
    val id: String,
    val label: String,
    val iconRes: Int,
    val danger: Boolean = false,
    val singleOnly: Boolean = false,
    /**
     * 非空 = 本项是子菜单入口：点击在原菜单旁展开二级卡片，再点一次收起。
     * 子项 id 由业务侧处理，与普通项一致。
     */
    val children: List<MenuItemUi> = emptyList(),
)

/** 上下文菜单整体：锚点（窗口坐标）+ 头部计数 + 菜单项。 */
data class MenuUi(
    val anchor: Rect,
    val header: String,
    val selectionCount: Int,
    val items: List<MenuItemUi>,
)

/** 底部选中悬浮条。 */
data class HudUi(val text: String)

/** 对话框（新建文件夹 / 重命名 / 删除确认 / 设置）。 */
sealed interface DialogUi {
    val title: String

    data class Input(
        override val title: String,
        val initial: String,
        val error: String? = null,
        /**
         * 每次真正打开对话框时自增；校验失败回填时保持不变。
         * 输入框以它作为重建依据：重开 = 回到默认名，报错 = 保住用户已改的字。
         */
        val nonce: Int = 0,
    ) : DialogUi

    data class Confirm(
        override val title: String,
        val message: String,
        val confirmLabel: String,
    ) : DialogUi

    /**
     * 同名冲突处理：保存外部文件时目标名称已被占用，
     * 让用户选择覆盖原文件，或保留两者（新文件自动在名称后加序号）。
     * 两个选项文字由业务侧提供，须为书面通用表述。
     */
    data class Conflict(
        override val title: String,
        val message: String,
        val overwriteLabel: String,
        val keepBothLabel: String,
    ) : DialogUi {
        companion object {
            /** 覆盖已有文件：确认结果里用这个值表示。 */
            const val CHOICE_OVERWRITE = "overwrite"
            /** 保留两者：确认结果里用这个值表示。 */
            const val CHOICE_KEEP_BOTH = "keep_both"
        }
    }

    /**
     * 重命名 / 外部文件命名：主名与扩展名分两个输入框（扩展名不带点）。
     * 确认时由 UI 拼成完整文件名回传，业务逻辑收到的仍是完整名。
     * [heading] 为标题，重命名用默认值，分享保存时传带序号的标题。
     */
    data class Rename(
        val baseName: String,
        val extension: String,
        val error: String? = null,
        val heading: String = "重命名",
        /** 语义同 Input.nonce：重开回到默认名，校验失败保住用户已改的字。 */
        val nonce: Int = 0,
    ) : DialogUi {
        override val title: String get() = heading
    }

    /**
     * 设置面板。选项为即时生效：勾选/取消当场写盘并刷新当前目录，
     * [showHidden] 只是打开面板时的初始状态（面板内部自行维护勾选外观）。
     */
    data class Settings(
        val showHidden: Boolean,
    ) : DialogUi {
        override val title: String = "设置"
    }

    /**
     * 压缩对话框：名称只填基础名，后缀固定显示在框外（不进输入框）。
     * [destDir] 为保存位置，点位置行可换目录；[ext] 默认 7z，可切 zip。
     */
    data class Zip(
        val baseName: String,
        val destDir: String,
        val ext: String = "7z",
        /** 选中项数量：对话框里提示将打包多少个。 */
        val count: Int = 1,
        val error: String? = null,
        /** 语义同 Input.nonce：重开回到默认值，校验失败保住用户已改的字。 */
        val nonce: Int = 0,
    ) : DialogUi {
        override val title: String = "压缩"
    }

    /**
     * 解压对话框：解压到 [destDir] 下的 [folderName] 文件夹（名可改，位置可换）。
     */
    data class Unzip(
        val archiveName: String,
        val folderName: String,
        val destDir: String,
        val error: String? = null,
        val nonce: Int = 0,
    ) : DialogUi {
        override val title: String = "解压缩"
    }

    /**
     * 目录选择器：列出 [path] 下的子目录（不显示文件），确认后回填给压缩/解压对话框。
     */
    data class DirPicker(
        val path: String,
        val dirs: List<String>,
        val canGoUp: Boolean,
        /** true = 解压选目标目录；false = 压缩选保存位置（只影响标题文案）。 */
        val forUnzip: Boolean = false,
        val nonce: Int = 0,
    ) : DialogUi {
        override val title: String get() = if (forUnzip) "选择解压位置" else "选择保存位置"
    }

    /**
     * 本地选中文件后「上传到远程…」的连接选择框。
     * [choices] 由业务侧从 RemoteStore 读出的连接映射成纯字符串，UI 不直接碰存储。
     */
    data class RemoteChooser(
        val choices: List<RemoteChoice>,
    ) : DialogUi {
        override val title: String = "上传到远程"
    }
}

/** 远程连接选择框一行：id 回传业务侧，title = 连接显示名，subtitle = 协议 + 主机端口。 */
data class RemoteChoice(
    val id: String,
    val title: String,
    val subtitle: String,
)

/** 进度卡（复制 / 移动 / 删除 / 压缩 / 保存分享）。 */
data class ProgressUi(
    val title: String,
    val message: String,
    val progress: Int,
    val max: Int,
    /** true = 不确定进度，画转圈；false = 横向条形（progress/max）。 */
    val indeterminate: Boolean = false,
)

class FileBoxUiState {
    var breadcrumbs by mutableStateOf<List<Crumb>>(emptyList())
    /**
     * breadcrumbs 变化时是否播滚动动画：标签切换 → false（直接定位，不“滚出来”）；
     * 同一标签内切目录 → true（保持原来的平滑滚动）。
     */
    var breadcrumbAnimate by mutableStateOf(true)
    /** 是否还能返回上级（已到存储根 = false）：顶栏返回键据此置灰 */
    var canGoUp by mutableStateOf(false)
    /** 标签条数据（至少一条）。切换 / 新建 / 关闭后整表替换。 */
    var tabs by mutableStateOf<List<TabUi>>(emptyList())
    var listEmpty by mutableStateOf(false)

    /**
     * 当前文件夹搜索：true = 顶栏放大镜已展开成搜索胶囊。
     * 这里只表达「展开 / 收起」的意图，展开进度动画由 Compose 侧单条 spring 驱动
     * （FileBoxApp.SearchCapsule），业务侧不需要知道动画到哪一帧了。
     */
    var searchOpen by mutableStateOf(false)

    /**
     * 搜索词原文（UI 直接显示）。过滤规则不在这里——按架构分层，过滤在 MainActivity：
     * 它拿这个词重算当前目录的可见列表，再把结果交回 [listEmpty] / [searchEmpty]。
     */
    var searchQuery by mutableStateOf("")

    /**
     * 有搜索词且过滤后一条都不剩 → 空态文案用「没有匹配的文件」。
     * 平时的空目录（没有搜索词）仍走 [listEmpty] 的「此文件夹为空」。
     */
    var searchEmpty by mutableStateOf(false)
    var selectedCount by mutableStateOf(0)
    /** 剪贴板提示文案（null = 不显示），如「复制：3 个文件」 */
    var clipboardLabel by mutableStateOf<String?>(null)
    /** 待保存分享文件提示（null = 不显示），如「收到 2 个文件」 */
    var shareLabel by mutableStateOf<String?>(null)
    var sortMode by mutableStateOf(0)
    var menu by mutableStateOf<MenuUi?>(null)
    var hud by mutableStateOf<HudUi?>(null)
    var dialog by mutableStateOf<DialogUi?>(null)
    var progress by mutableStateOf<ProgressUi?>(null)

    /**
     * 列表滚动计数。RecyclerView 是 AndroidView，滚动不会让 Compose 重绘本节点，
     * 玻璃采样层就会冻结在上一次录制；滚动时自增它触发内容层重绘 → 采样重录。
     */
    var scrollTick by mutableIntStateOf(0)
        private set

    fun bumpScrollTick() {
        scrollTick++
    }
}

/**
 * Compose 层向 Activity 发起的全部动作。
 * Activity 实现它，业务逻辑一行都不用搬进 Compose。
 */
interface FileBoxActions {
    /** RecyclerView 首次创建完成（Activity 在此挂 adapter / 滚动监听 / 内边距）。 */
    fun onRecyclerReady(recyclerView: RecyclerView)

    // ── 多标签页 ──

    /** 点标签：切到该标签（各自记住目录 / 滚动 / 选中）。 */
    fun onTabClick(id: Int)

    /** 新建标签：默认打开存储根目录并切换过去。 */
    fun onTabNew()

    /** 关闭标签；只剩一个时不动作（业务侧提示）。 */
    fun onTabClose(id: Int)

    /** 关闭除该标签之外的所有标签（保留它并切到它）。 */
    fun onTabCloseOthers(id: Int)

    fun onItemClick(file: File)
    fun onItemLongClick(file: File, anchor: Rect)
    fun onCrumbClick(dir: File)

    fun onGoUp()
    fun onNewFolder()
    fun onSortClick(anchor: Rect)
    fun onSortPicked(mode: Int)

    /** 打开设置面板。 */
    fun onSettingsClick()

    // ── 当前文件夹搜索（只作用于当前目录，不递归）──

    /** 顶栏放大镜：展开搜索胶囊（同时清空上一次的搜索词）。 */
    fun onSearchOpen()

    /** 搜索词变化：业务侧即时过滤当前目录的列表（不读盘、不动其它状态）。 */
    fun onSearchQueryChanged(text: String)

    /** 取消搜索（「取消」按钮 / 返回键）：收起胶囊、清空搜索词、恢复完整列表。 */
    fun onSearchCancel()

    /** 设置项「显示隐藏文件」切换（即时生效）。 */
    fun onToggleShowHidden(showHidden: Boolean)

    /** 设置面板里的「远程连接」入口：关掉设置并打开远程连接列表。 */
    fun onOpenRemote()

    /** 上传到远程的连接选择框里选了某个连接（id）。 */
    fun onRemotePick(id: String)

    fun onPaste()
    fun onClearClipboard()
    fun onSaveShare()
    fun onDiscardShare()

    fun onMenuAction(id: String)
    fun onMenuDismissed()
    fun onHudOpenMenu(anchor: Rect)
    fun onHudClear()

    /** 悬浮胶囊上的「全选」。 */
    fun onHudSelectAll()

    /** 悬浮胶囊上的「复制」：复制选中项后退出选择模式。 */
    fun onHudCopy()

    /** 悬浮胶囊上的「剪切」：剪切选中项后退出选择模式。 */
    fun onHudCut()

    /** 对话框确认；输入类对话框带回输入文本，确认类传空串。 */
    fun onDialogConfirm(text: String)
    fun onDialogDismiss()

    // ── 压缩 / 解压 ──

    /** 压缩对话框确认：基础名 + 格式（7z/zip）；目标目录由业务侧持有的对话框状态给出。 */
    fun onZipConfirm(baseName: String, ext: String)

    /** 解压对话框确认：解压出的文件夹名；目标目录同上。 */
    fun onUnzipConfirm(folderName: String)

    /** 压缩/解压对话框点「更改位置」：打开目录选择器。 */
    fun onPickDir()

    /** 目录选择器：进入子目录。 */
    fun onDirEnter(name: String)

    /** 目录选择器：返回上一级。 */
    fun onDirUp()

    /** 目录选择器：选定当前目录，回填给压缩/解压对话框。 */
    fun onDirConfirm()

    /** 目录选择器：取消，回到原来的压缩/解压对话框。 */
    fun onDirCancel()
}
