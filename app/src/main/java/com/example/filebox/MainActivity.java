package com.example.filebox;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.core.view.WindowCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.filebox.ui.Crumb;
import com.example.filebox.ui.DialogUi;
import com.example.filebox.ui.FileBoxActions;
import com.example.filebox.ui.FileBoxHost;
import com.example.filebox.ui.FileBoxUiState;
import com.example.filebox.ui.HudUi;
import com.example.filebox.ui.MenuItemUi;
import com.example.filebox.ui.MenuUi;
import com.example.filebox.ui.ProgressUi;
import com.example.filebox.ui.RemoteActivity;
import com.example.filebox.ui.RemoteChoice;
import com.example.filebox.ui.TabUi;
import com.example.filebox.remote.RemoteConn;
import com.example.filebox.remote.RemoteException;
import com.example.filebox.remote.RemoteFs;
import com.example.filebox.remote.RemoteFsFactory;
import com.example.filebox.remote.RemotePath;
import com.example.filebox.remote.RemoteStore;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.sevenz.SevenZMethod;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.compress.utils.MultiReadOnlySeekableByteChannel;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.SeekableByteChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 文件盒子主界面。
 *
 * 架构（v1.5 液态玻璃改造）：
 *  - UI 全部由 Compose 渲染（FileBoxHost → FileBoxApp），本类只保留**业务逻辑**：
 *    文件浏览 / 复制 / 移动 / 删除 / 压缩 / 分享 / 权限 / 持久化；
 *  - 与 UI 的契约是 FileBoxUiState（Compose 状态）+ FileBoxActions（回调），
 *    业务代码一行都不搬进 Compose，动画/玻璃也不会反过来影响文件操作；
 *  - RecyclerView 与 FileAdapter 保留原实现（入场动画、选中遮罩都是针对"抽搐闪现"调过的），
 *    由 Compose 通过 AndroidView 承载并做玻璃采样。
 */
public class MainActivity extends AppCompatActivity implements FileBoxActions {

    private static final String PREFS_NAME = "FileBoxPrefs";
    private static final String KEY_CURRENT_PATH = "current_path";
    private static final String KEY_SORT_MODE = "sort_mode";
    private static final String KEY_SHOW_HIDDEN = "show_hidden";
    /** 多标签持久化：tabs_json（[{"id":1,"path":"…"},…]]）+ active_tab_id。 */
    private static final String KEY_TABS_JSON = "tabs_json";
    private static final String KEY_ACTIVE_TAB_ID = "active_tab_id";
    /** 存储根目录的显示名：根目录 File.getName() 是 "0"，标签标题与面包屑根节点统一显示它。 */
    private static final String ROOT_LABEL = "内部存储";

    private FileAdapter adapter;
    private SharedPreferences prefs;
    /** 当前（= 活动标签的）目录，见 [tabs]。 */
    private File currentDir;
    /** 交给列表（RecyclerView）的最终列表 = 目录内容按搜索词过滤后的结果。 */
    private final List<File> fileList = new ArrayList<>();
    /**
     * 当前目录的完整可见列表（已按排序规则排好、未过搜索）。
     * 搜索只在这份快照上挑名字，不重新读盘——每敲一个字都 listFiles() 一次既慢，
     * 又会和磁盘状态打架（刚改名/刚删的文件会来回跳）。
     */
    private final List<File> allFiles = new ArrayList<>();
    /** 当前标签的选中集（直接引用活动标签自己的集合，切标签时换引用，见 [activateTab]）。 */
    private Set<File> selectedFiles = new HashSet<>();

    // ── 多标签页（v1.37.0）：每个标签独立记住目录 / 选中 / 滚动位置 ──

    /** 一个标签页：目录路径 + 它自己的选中集与列表滚动位置。 */
    private static final class Tab {
        final int id;
        String path;
        final HashSet<File> selected = new HashSet<>();
        /** 当前目录的列表滚动位置：LinearLayoutManager 首个可见项 + 相对顶部内边距的偏移。-1 = 顶部。 */
        int scrollPos = -1;
        int scrollOffset = 0;
        /**
         * 该标签到过的每个目录各自的滚动位置（键 = 目录绝对路径，值 = {scrollPos, scrollOffset}）。
         * 离开目录时记（rememberListScroll），再回到该目录时恢复——返回上级不再从顶部重来。
         * 只在内存里，不持久化（重启 App 仍是顶部，与原先一致）。
         */
        final HashMap<String, int[]> dirScroll = new HashMap<>();

        Tab(int id, String path) {
            this.id = id;
            this.path = path;
        }
    }

    /** 标签列表（至少一条）。id 自增分配，永不复用被关掉的 id。 */
    private final ArrayList<Tab> tabs = new ArrayList<>();
    private int activeTabId = -1;
    private int nextTabId = 1;

    private FileBoxUiState ui;
    private RecyclerView recyclerView;

    /** 最近一次长按的条目：同一锚点再次长按 = 收起菜单 */
    private File lastMenuAnchorFile;
    /** 最近一次菜单锚点（窗口坐标）：菜单收起后从悬浮条重新唤起时复用 */
    private Rect lastMenuAnchorRect;

    private List<Uri> pendingShareUris;
    /** 分享文件保存中：防重复触发（进度卡期间按钮已隐藏，这里再兜一道） */
    private boolean savingShare = false;

    // 剪贴板状态
    private List<File> clipboardFiles = new ArrayList<>();
    private boolean isCut = false;

    private int sortMode = 0;

    /** 是否显示隐藏文件（以“.”开头的文件与文件夹）；默认显示，升级前后内容一致 */
    private boolean showHidden = true;

    // ── 当前文件夹搜索（v1.25.0）──
    /**
     * 搜索词原文（UI 直接显示它）。空 = 不过滤。
     * 过滤规则见 {@link #applySearchFilter()}：只比文件名（含后缀）、忽略大小写、不递归。
     */
    private String searchQuery = "";

    // ── 对话框状态 ──
    private static final int DLG_NONE = 0;
    private static final int DLG_NEW_FOLDER = 1;
    private static final int DLG_RENAME = 2;
    private static final int DLG_SHARE_NAME = 3;
    /** 同名冲突：覆盖 / 保留两者。 */
    private static final int DLG_SHARE_CONFLICT = 4;
    /** 重命名时的同名冲突（同一套对话框，处理逻辑不同）。 */
    private static final int DLG_RENAME_CONFLICT = 5;
    private static final int DLG_ZIP = 6;
    private static final int DLG_UNZIP = 7;
    private static final int DLG_DIR_PICKER = 8;
    /** 粘贴时的同名冲突：覆盖 / 保留两者（整批一次询问）。 */
    private static final int DLG_PASTE_CONFLICT = 9;
    /** 解压时的同名冲突：覆盖 / 保留两者（目标已有同名文件或文件夹）。 */
    private static final int DLG_UNZIP_CONFLICT = 10;
    /** 待保存分享文件时点了已有文件：确认是否覆盖（确认后以该文件名保存）。 */
    private static final int DLG_SHARE_OVERWRITE = 11;
    /** 「压缩分享」压缩完成后：先重命名压缩包，确认后才走系统分享。 */
    private static final int DLG_ZIP_SHARE_RENAME = 12;
    /** 上传到远程但没有连接：确认去新建。 */
    private static final int DLG_REMOTE_GO_CREATE = 13;
    private int dialogKind = DLG_NONE;
    /**
     * 对话框「打开次数」计数：每次真正打开（新建/重命名/分享命名）自增一次，
     * 校验失败回填时不变。Compose 侧的输入框以它作为重建依据——
     * 重开回到默认名，报错则保住用户已经改过的字。
     */
    private int dialogNonce = 0;
    private File dialogTargetFile;
    private List<File> pendingDeleteTargets;
    /** 待决策的粘贴：来源快照 / 目标目录快照 / 是否移动。选完即清（onDialogDismiss 兜底）。 */
    private List<File> pendingPasteSources;
    private File pendingPasteTargetDir;
    private boolean pendingPasteMove;

    // ── 压缩 / 解压状态 ──
    /** 压缩/解压对话框切到目录选择器前的原对话框：取消时恢复，选中后回填目标目录。 */
    private DialogUi pendingDestDialog;
    /** 目录选择器当前浏览的目录。 */
    private File dirPickerCurrent;
    /** true = 目录选择器正在给解压选位置。 */
    private boolean dirPickerForUnzip;
    /** 待解压的压缩包（打开解压对话框时记住）。 */
    private File pendingArchive;
    /** 「压缩分享」刚压好的缓存包：等用户在重命名框里确认（或取消）后才分享。 */
    private File pendingShareZip;
    /** 待决策的解压冲突：压缩包 / 目标目录 / 解压对话框里填的名字。选完即清（onDialogDismiss 兜底）。 */
    private File pendingUnzipArchive;
    private File pendingUnzipDestDir;
    private String pendingUnzipName;

    // 分享保存前逐个确认文件名：取消只中止本次保存，pendingShareUris 保留
    private List<Uri> shareNameUris;
    private List<String> shareNameConfirmed;
    private int shareNameIndex;
    private File shareNameDir;
    private String shareNameCurrentTitle;
    private String shareNameCurrentDefault;
    /** 待处理同名冲突的候选名与来源（分享保存 / 重命名）。选完即清空。 */
    private String conflictName;
    private int conflictKind = DLG_NONE;

    // 上下文菜单动作 id
    private static final String ACT_RENAME = "rename";
    private static final String ACT_SHARE = "share";
    private static final String ACT_ZIP = "zip";           // 子菜单入口：只切子菜单，不直接执行
    private static final String ACT_ZIP_RUN = "zip_run";
    private static final String ACT_UNZIP = "unzip";
    private static final String ACT_ZIP_SHARE = "zip_share";
    private static final String ACT_DELETE = "delete";
    private static final String ACT_UPLOAD_REMOTE = "upload_remote";
    private static final String ACT_SORT_NAME = "sort_name";
    private static final String ACT_SORT_DATE = "sort_date";
    private static final String ACT_SORT_SIZE = "sort_size";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        sortMode = prefs.getInt(KEY_SORT_MODE, 0);
        showHidden = prefs.getBoolean(KEY_SHOW_HIDDEN, true);

        ui = new FileBoxUiState();
        ui.setSortMode(sortMode);
        // 先从 prefs 恢复多标签状态并同步给 UI（真正加载目录在下面）
        restoreTabsState();
        refreshTabsUi();

        setupEdgeToEdge();

        adapter = new FileAdapter(
                file -> onItemClick(file),
                (file, anchorView) -> onItemLongPressed(file, rectOf(anchorView))
        );

        // Compose UI（玻璃外壳 + RecyclerView 内容层）
        new FileBoxHost(this, ui, this).install();

        // Android 10+ 全盘访问权限
        if (Build.VERSION.SDK_INT >= 30) {
            if (!Environment.isExternalStorageManager()) {
                Toast.makeText(this, "请授予文件管理权限以正常使用", Toast.LENGTH_LONG).show();
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        }

        // 只在首次冷启动解析启动 Intent。重建时（savedInstanceState != null）
        // 重放同一个 SEND/VIEW Intent 会把已保存/取消的分享灌回来，保存按钮会莫名出现。
        if (savedInstanceState == null) {
            handleIntent(getIntent());
        }

        // 加载活动标签的目录（冷启动照旧播一次条目入场动画）。标签全部无效时
        // restoreTabsState 已回落到老的 KEY_CURRENT_PATH → 存储根（建 1 个标签）。
        Tab active = activeTab();
        if (active != null) {
            activateTab(active, true);
        }
    }

    /** 沉浸式：内容画到系统栏下方（玻璃条自己用 statusBarsPadding 避让，列表用 contentPadding 避让） */
    private void setupEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        // 系统栏图标明暗按当前深浅模式走（v1.26.0 自动夜间模式）
        SystemBars.apply(this);
    }

    /**
     * 深浅色切换：系统栏图标明暗跟着变。
     * 常见路径是 DayNight 主题重建 Activity（onCreate 会再调一次 SystemBars.apply）；
     * 这里兜住"不重建"的场景，避免深色页面配深色图标看不见。
     */
    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        SystemBars.apply(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Tab tab = activeTab();
        if (tab == null || currentDir == null || !currentDir.exists() || !currentDir.canRead()) {
            // 兜底恢复（活动标签的目录被删/不可用）：重新校验标签（丢弃失效路径、active 兜底），
            // 再加载活动标签目录，不播入场动画
            restoreTabsState();
            tab = activeTab();
            if (tab != null) {
                activateTab(tab, false);
            }
            refreshTabsUi();
        } else {
            // 切回前台：只刷新数据，不重放入场动画
            adapter.suppressAnimation = true;
            refreshFiles();
            adapter.suppressAnimation = false;
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // singleTask 复用 Activity 时，getIntent() 仍是旧的那个；先让当前 Intent
        // 成为 Activity 的 Intent，handleIntent 才能把这次新分享消费掉。
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onStop() {
        super.onStop();
        // 浮层在切后台时收起：不给"动画播到一半被冻结"留机会
        // 走完整关闭路径：顺带清 pendingDeleteTargets / dialogTargetFile，
        // 避免"切后台再回来、在残留卡片上误触一次未经确认的删除"
        onMenuDismissed();
        onDialogDismiss();
        // 进度不在这里清：复制/删除/压缩仍在后台跑，清掉会让用户回来时看不到进度
    }

    @Override
    public void onBackPressed() {
        // 进度卡不可取消（对齐原 ProgressDialog setCancelable(false)）：直接吞掉返回
        if (ui.getProgress() != null) {
            return;
        }
        // 优先级：对话框 → 菜单 → 搜索 → 退出选择 → 返回上级目录 → 交还系统
        if (ui.getDialog() != null) {
            onDialogDismiss();
            return;
        }
        if (ui.getMenu() != null) {
            onMenuDismissed();
            return;
        }
        // 搜索档插在"退出选择"之前：搜索胶囊展开时，返回键先把搜索收起来（顺便清空搜索词），
        // 而不是直接退出选择模式——否则一次返回同时改两件事，用户会丢掉搜索前的位置感
        if (ui.getSearchOpen()) {
            exitSearch();
            return;
        }
        if (!selectedFiles.isEmpty()) {
            exitSelectionMode();
            return;
        }
        if (tryGoUp()) {
            return;
        }
        super.onBackPressed();
    }

    // ═══════════════ FileBoxActions（Compose → 业务） ═══════════════

    @Override
    public void onRecyclerReady(RecyclerView rv) {
        recyclerView = rv;
        if (rv.getAdapter() != adapter) {
            rv.setAdapter(adapter);
        }
        // 幂等：Compose 重建时 onRecyclerReady 会再次调用，先清旧的监听，避免重复回调
        // 数据刷新（重命名/删除/排序）后玻璃采样要重录
        adapter.onListChanged = () -> ui.bumpScrollTick();
        rv.clearOnScrollListeners();
        rv.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(RecyclerView r, int newState) {
                // 菜单按窗口坐标定位，列表一滚就脱锚 → 立刻收起
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING && ui.getMenu() != null) {
                    // 走完整关闭路径：否则选中态会静默保留（HUD 不出现、点条目只切换选中）
                    onMenuDismissed();
                }
            }

            @Override
            public void onScrolled(RecyclerView r, int dx, int dy) {
                // 滚动位置随时记到活动标签上：切走再切回，列表停在原处
                rememberListScroll();
            }
        });
    }

    // ═══════════════ 多标签页（FileBoxActions → 业务） ═══════════════

    @Override
    public void onTabClick(int id) {
        if (id == activeTabId) return;
        Tab tab = findTab(id);
        if (tab == null) return;
        // 离开的标签：记住滚动位置；选中集本来就存在它自己身上，原样留着
        rememberListScroll();
        clearTransientTabState();
        activateTab(tab, false);
        saveTabs();
        refreshTabsUi();
    }

    @Override
    public void onTabNew() {
        File root = Environment.getExternalStorageDirectory();
        rememberListScroll();
        clearTransientTabState();
        Tab tab = new Tab(nextTabId++, root != null ? root.getAbsolutePath() : null);
        tabs.add(tab);
        // 新标签打开：列表播一次入场，和新建一个页面的方向感一致
        activateTab(tab, true);
        saveTabs();
        refreshTabsUi();
    }

    @Override
    public void onTabClose(int id) {
        // 只剩 1 个标签时没有可关的东西
        if (tabs.size() <= 1) {
            Toast.makeText(this, "至少保留一个标签页", Toast.LENGTH_SHORT).show();
            return;
        }
        int idx = indexOfTab(id);
        if (idx < 0) return;
        boolean wasActive = (id == activeTabId);
        tabs.remove(idx);
        if (wasActive) {
            // 优先切到右邻（删除后原下标位置就是右邻）；没有右邻取左邻
            clearTransientTabState();
            activateTab(tabs.get(Math.min(idx, tabs.size() - 1)), false);
        }
        saveTabs();
        refreshTabsUi();
    }

    @Override
    public void onTabCloseOthers(int id) {
        Tab keep = findTab(id);
        if (keep == null) return;
        if (tabs.size() > 1) {
            tabs.clear();
            tabs.add(keep);
        }
        if (activeTabId != id) {
            clearTransientTabState();
            activateTab(keep, false);
        }
        saveTabs();
        refreshTabsUi();
    }

    // ═══════════════ 多标签页（状态 / 持久化 / 启动恢复） ═══════════════

    private int indexOfTab(int id) {
        for (int i = 0; i < tabs.size(); i++) {
            if (tabs.get(i).id == id) return i;
        }
        return -1;
    }

    private Tab findTab(int id) {
        int idx = indexOfTab(id);
        return idx < 0 ? null : tabs.get(idx);
    }

    private Tab activeTab() {
        return findTab(activeTabId);
    }

    /** 标签路径是否仍可用：在存储根内、存在、是目录、可读。 */
    private boolean isValidTabDirectory(File dir) {
        // 不加 canExecute()：Android 的 FUSE 文件系统上外部存储目录的 execute 位
        // 并不稳定（可能为 false），一旦误判会把用户的标签全丢掉。
        return dir != null
                && isInsideStorageRoot(dir)
                && dir.exists()
                && dir.isDirectory()
                && dir.canRead();
    }

    /**
     * 标签标题 = 该标签当前目录的目录名；存储根与名字为空时用「内部存储」。
     * 与面包屑根节点同一口径（[ROOT_LABEL]）。
     */
    private String tabTitle(String path) {
        if (path == null) return ROOT_LABEL;
        File root = Environment.getExternalStorageDirectory();
        // 存储根本身的 getName() 是 "0"
        if (root != null && path.equals(root.getAbsolutePath())) return ROOT_LABEL;
        String name = new File(path).getName();
        return (name == null || name.isEmpty()) ? ROOT_LABEL : name;
    }

    /** 把当前标签列表 + active 同步给 Compose（列表 / 路径 / active 变化都要调）。 */
    private void refreshTabsUi() {
        if (ui == null) return;
        List<TabUi> list = new ArrayList<>(tabs.size());
        for (Tab t : tabs) {
            list.add(new TabUi(t.id, tabTitle(t.path), t.id == activeTabId));
        }
        ui.setTabs(list);
    }

    /**
     * 切到指定标签：当前目录 / 选中集换成它的，列表按它记住的滚动位置重排。
     * 目录在运行期被删 / 改名时回落到存储根并改写该标签路径，避免停在上一个目录。
     *
     * @param animate 是否播条目入场动画（新建标签 / 冷启动播，切换与关闭后落位不播）
     */
    private void activateTab(Tab tab, boolean animate) {
        activeTabId = tab.id;
        File dir = tab.path == null ? null : new File(tab.path);
        if (!isValidTabDirectory(dir)) {
            dir = Environment.getExternalStorageDirectory();
            tab.path = dir == null ? null : dir.getAbsolutePath();
        }
        currentDir = dir;
        selectedFiles = tab.selected;
        // 先把滚动位置排进布局的待处理项，再换数据：数据变化后的那一次布局直接从它起排，
        // 不会先按旧位置排一帧再跳
        restoreListScroll(tab);
        // 标签切换：面包屑换目录但不播滚动动画（直接定位）
        ui.setBreadcrumbAnimate(false);
        updateBreadcrumb();
        adapter.suppressAnimation = !animate;
        refreshFiles();
        adapter.suppressAnimation = false;
        adapter.setSelectedFiles(new HashSet<>(selectedFiles));
        syncSelectionUi();
    }

    /** 切标签前清掉临时状态：菜单收起、搜索退出。选中集留在各自的标签里。 */
    private void clearTransientTabState() {
        ui.setMenu(null);
        lastMenuAnchorFile = null;
        if (ui.getSearchOpen() || !searchQuery.isEmpty()) {
            clearSearchState();
        }
    }

    /** 把列表当前滚动位置记到活动标签上（当前目录 + 该目录自己的记录）。 */
    private void rememberListScroll() {
        Tab tab = activeTab();
        if (tab == null || recyclerView == null || currentDir == null) return;
        RecyclerView.LayoutManager lm = recyclerView.getLayoutManager();
        if (!(lm instanceof LinearLayoutManager)) return;
        LinearLayoutManager llm = (LinearLayoutManager) lm;
        int pos = llm.findFirstVisibleItemPosition();
        if (pos == RecyclerView.NO_POSITION) return;
        View child = llm.findViewByPosition(pos);
        tab.scrollPos = pos;
        // scrollToPositionWithOffset 的偏移相对顶部内边距，这里按同一定义记
        tab.scrollOffset = child == null ? 0 : child.getTop() - recyclerView.getPaddingTop();
        // 按目录路径再记一份：离开这个目录后再回来（返回上级 / 面包屑 / 重新进入）按它恢复
        tab.dirScroll.put(currentDir.getAbsolutePath(), new int[]{tab.scrollPos, tab.scrollOffset});
    }

    /**
     * 让活动标签记住的滚动位置在**下一次布局**生效（顶部 = 第 0 项）。
     * 必须在 adapter.submitList 之前调：待处理锚点会在换数据后的那次布局里被消费。
     */
    private void restoreListScroll(Tab tab) {
        if (recyclerView == null) return;
        RecyclerView.LayoutManager lm = recyclerView.getLayoutManager();
        if (!(lm instanceof LinearLayoutManager)) return;
        int pos = Math.max(0, tab.scrollPos);
        int offset = tab.scrollPos < 0 ? 0 : tab.scrollOffset;
        ((LinearLayoutManager) lm).scrollToPositionWithOffset(pos, offset);
    }

    /**
     * 持久化：tabs_json（[{"id":1,"path":"…"},…]）、active_tab_id（int），
     * 并照旧把 KEY_CURRENT_PATH 同步成活动标签路径（兼容单标签时代的老逻辑）。
     */
    private void saveTabs() {
        JSONArray arr = new JSONArray();
        for (Tab t : tabs) {
            try {
                JSONObject obj = new JSONObject();
                obj.put("id", t.id);
                if (t.path != null) obj.put("path", t.path);
                arr.put(obj);
            } catch (JSONException e) {
                // 键名固定非空，实际不会抛；真出错只跳过这一项，不影响其它标签
            }
        }
        SharedPreferences.Editor ed = prefs.edit();
        ed.putString(KEY_TABS_JSON, arr.toString());
        ed.putInt(KEY_ACTIVE_TAB_ID, activeTabId);
        Tab active = activeTab();
        if (active != null && active.path != null) {
            ed.putString(KEY_CURRENT_PATH, active.path);
        }
        ed.apply();
    }

    /**
     * 从 prefs 恢复标签列表（只恢复状态，不加载目录）：
     *  - 无效路径（不存在 / 不可读 / 不在存储根下）的标签丢弃；
     *  - 全部丢弃（或老版本只有 KEY_CURRENT_PATH 没有 tabs_json）→ 回落老逻辑：
     *    KEY_CURRENT_PATH 有效就用它，否则存储根，建 1 个 id=1 的标签；
     *  - active_tab_id 不在有效标签里 → 取第一个；
     *  - nextTabId = 已有最大 id + 1（且不低于运行期已分配过的值，单调递增不回退）。
     */
    private void restoreTabsState() {
        ArrayList<Tab> restored = new ArrayList<>();
        String json = prefs.getString(KEY_TABS_JSON, null);
        if (json != null && !json.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.optJSONObject(i);
                    if (obj == null) continue;
                    int id = obj.optInt("id", -1);
                    String path = obj.optString("path", null);
                    if (id <= 0 || path == null || containsTabId(restored, id)) continue;
                    File dir = new File(path);
                    if (!isValidTabDirectory(dir)) continue;
                    restored.add(new Tab(id, dir.getAbsolutePath()));
                }
            } catch (JSONException e) {
                // 损坏的 tabs_json：当作没有标签，走下面的老逻辑回落
                restored.clear();
            }
        }

        int active = prefs.getInt(KEY_ACTIVE_TAB_ID, -1);
        if (restored.isEmpty()) {
            File fallback = null;
            String savedPath = prefs.getString(KEY_CURRENT_PATH, null);
            if (savedPath != null && isValidTabDirectory(new File(savedPath))) {
                fallback = new File(savedPath);
            }
            if (fallback == null) fallback = Environment.getExternalStorageDirectory();
            if (fallback != null) {
                restored.add(new Tab(1, fallback.getAbsolutePath()));
                active = 1;
            }
        }

        int maxId = 0;
        for (Tab t : restored) maxId = Math.max(maxId, t.id);

        tabs.clear();
        tabs.addAll(restored);
        if (restored.isEmpty()) {
            activeTabId = -1;
        } else if (indexOfTab(active) < 0) {
            activeTabId = restored.get(0).id;
        } else {
            activeTabId = active;
        }
        nextTabId = Math.max(nextTabId, maxId + 1);
    }

    private static boolean containsTabId(ArrayList<Tab> list, int id) {
        for (Tab t : list) {
            if (t.id == id) return true;
        }
        return false;
    }

    @Override
    public void onItemClick(File file) {
        if (!selectedFiles.isEmpty()) {
            toggleSelection(file);
            return;
        }
        if (file.isDirectory()) {
            loadDirectory(file);
            return;
        }
        // 待保存分享文件（右下角有「保存到此处」）时，点已有文件不是打开查看，
        // 而是询问是否以这个文件名覆盖保存；非保存状态仍照旧打开。
        if (isShareSavePending() && file.exists()) {
            confirmShareOverwrite(file);
            return;
        }
        openFile(file);
    }

    @Override
    public void onItemLongClick(File file, Rect anchor) {
        // 长按只进入选择模式并唤出底部操作条，不再直接弹菜单
        // （菜单统一由 HUD 上的 ⋮ 打开）
        if (selectedFiles.add(file)) {
            adapter.setSelectedFiles(new HashSet<>(selectedFiles));
        }
        lastMenuAnchorFile = file;
        lastMenuAnchorRect = anchor;
        syncSelectionUi();
    }

    @Override
    public void onCrumbClick(File dir) {
        loadDirectory(dir, false);
    }

    @Override
    public void onGoUp() {
        tryGoUp();
    }

    /**
     * 返回上级目录。只能在存储根目录之内向上：之前不设限，一路返回会越过头目录进入
     * /storage、/ 等系统目录——面包屑只认根内路径，越界后整条变空白（曾出现
     * "返回超过限制"）。已在根时返回 false，系统返回键据此交还系统退出应用。
     */
    private boolean tryGoUp() {
        File parent = currentDir != null ? currentDir.getParentFile() : null;
        if (parent != null && isInsideStorageRoot(parent)) {
            loadDirectory(parent, false);
            return true;
        }
        return false;
    }

    /** dir 是否位于存储根目录之内（含根本身）。 */
    private boolean isInsideStorageRoot(File dir) {
        File root = Environment.getExternalStorageDirectory();
        if (root == null || dir == null) return false;
        String rootPath = root.getAbsolutePath();
        String path = dir.getAbsolutePath();
        return path.equals(rootPath) || path.startsWith(rootPath + File.separator);
    }

    @Override
    public void onNewFolder() {
        if (currentDir == null) return;
        dialogKind = DLG_NEW_FOLDER;
        dialogTargetFile = null;
        pendingDeleteTargets = null;
        dialogNonce++;
        ui.setDialog(new DialogUi.Input("新建文件夹", "新建文件夹", null, dialogNonce));
    }

    @Override
    public void onSortClick(Rect anchor) {
        // 已展开则收回（同一按钮 toggle）
        if (ui.getMenu() != null) {
            ui.setMenu(null);
            return;
        }
        List<MenuItemUi> items = new ArrayList<>();
        items.add(new MenuItemUi(ACT_SORT_NAME, "按名称排序", 0, false, false));
        items.add(new MenuItemUi(ACT_SORT_DATE, "按日期排序", 0, false, false));
        items.add(new MenuItemUi(ACT_SORT_SIZE, "按大小排序", 0, false, false));
        ui.setMenu(new MenuUi(anchor, "", 1, items));
    }

    @Override
    public void onSortPicked(int mode) {
        sortMode = mode;
        ui.setSortMode(mode);
        prefs.edit().putInt(KEY_SORT_MODE, mode).apply();
        refreshFiles();
    }

    @Override
    public void onSettingsClick() {
        // 面板每次打开都以当前设置项状态为初始值（面板内的切换只更新本地外观，不重建本对象）
        ui.setDialog(new DialogUi.Settings(showHidden));
    }

    @Override
    public void onOpenRemote() {
        ui.setDialog(null);
        startActivity(new Intent(this, RemoteActivity.class));
    }

    @Override
    public void onRemotePick(String id) {
        ui.setDialog(null);
        RemoteConn picked = null;
        for (RemoteConn c : RemoteStore.load(this)) {
            if (c.id != null && c.id.equals(id)) {
                picked = c;
                break;
            }
        }
        if (picked == null) {
            Toast.makeText(this, "连接不存在", Toast.LENGTH_SHORT).show();
            return;
        }
        List<File> files = new ArrayList<>(selectedFiles);
        if (files.isEmpty()) return;
        exitSelectionMode();
        startRemoteUploadTask(picked, files);
    }

    // ═══════════════ 当前文件夹搜索 ═══════════════

    @Override
    public void onSearchOpen() {
        // 已展开就不再处理（放大镜这时已被胶囊盖住，这里是防御）
        if (ui.getSearchOpen()) return;
        // 每次打开都从空词开始；此刻列表本来就是完整列表（收起搜索时已经恢复过）
        clearSearchState();
        ui.setSearchOpen(true);
    }

    @Override
    public void onSearchQueryChanged(String text) {
        String next = text == null ? "" : text;
        if (next.equals(searchQuery)) return;
        searchQuery = next;
        ui.setSearchQuery(next);
        // 即时过滤：只用内存快照重算可见列表，不读盘
        applySearchFilterQuietly();
    }

    @Override
    public void onSearchCancel() {
        // 「取消」按钮与系统返回键同一条路径
        exitSearch();
    }

    /** 只清搜索状态，不碰列表（列表紧接着会被 refreshFiles 整体重建时用）。 */
    private void clearSearchState() {
        searchQuery = "";
        ui.setSearchQuery("");
        ui.setSearchOpen(false);
    }

    /**
     * 收起搜索：清空搜索词 + 恢复完整列表。
     * 「取消」按钮、系统返回键、切换目录三条路径共用这里，保证行为一致。
     */
    private void exitSearch() {
        if (!ui.getSearchOpen() && searchQuery.isEmpty()) return;
        clearSearchState();
        applySearchFilterQuietly();
    }

    /**
     * 搜索引起的列表变化不播入场动画。
     *
     * 入场动画（FileAdapter.submitList 的 entrancePending）只属于"进入目录"这一件事：
     * 每敲一个字都让条目重演一次「从下方掉落」，即时过滤会变成一顿一顿的抖动。
     */
    private void applySearchFilterQuietly() {
        boolean prev = adapter.suppressAnimation;
        adapter.suppressAnimation = true;
        try {
            applySearchFilter();
        } finally {
            adapter.suppressAnimation = prev;
        }
    }

    @Override
    public void onToggleShowHidden(boolean show) {
        if (showHidden == show) return;
        showHidden = show;
        prefs.edit().putBoolean(KEY_SHOW_HIDDEN, show).apply();
        // 被过滤掉的条目若留在选中集里会形成“静默选择态”（看不见但仍在选中），切换时一并清空
        exitSelectionMode();
        refreshFiles();
    }

    @Override
    public void onPaste() {
        pasteClipboardFiles();
    }

    @Override
    public void onClearClipboard() {
        clearClipboard();
    }

    @Override
    public void onSaveShare() {
        savePendingFiles();
    }

    @Override
    public void onDiscardShare() {
        pendingShareUris = null;
        updateSaveButton();
    }

    @Override
    public void onMenuAction(String id) {
        ui.setMenu(null);
        lastMenuAnchorFile = null;
        if (ACT_SORT_NAME.equals(id)) {
            onSortPicked(0);
            return;
        }
        if (ACT_SORT_DATE.equals(id)) {
            onSortPicked(1);
            return;
        }
        if (ACT_SORT_SIZE.equals(id)) {
            onSortPicked(2);
            return;
        }
        File single = selectedFiles.size() == 1 ? selectedFiles.iterator().next() : null;
        handleContextAction(id, single);
        // 关菜单后若选中态仍在（如打开重命名/删除确认框），补一次 HUD 同步，
        // 否则界面无任何"仍在选择模式"的提示，点条目只会切换选中
        syncSelectionUi();
    }

    @Override
    public void onMenuDismissed() {
        ui.setMenu(null);
        lastMenuAnchorFile = null;
        syncSelectionUi();
    }

    @Override
    public void onHudOpenMenu(Rect anchor) {
        if (selectedFiles.isEmpty()) return;
        // 已展开则收回（HUD 在菜单层之上，点击能穿透，必须在这里 toggle）
        if (ui.getMenu() != null) {
            ui.setMenu(null);
            return;
        }
        if (anchor == null) {
            // 兜底：屏幕底部中央
            int w = getResources().getDisplayMetrics().widthPixels;
            int h = getResources().getDisplayMetrics().heightPixels;
            anchor = new Rect(w / 2 - 100, h - 220, w / 2 + 100, h - 168);
        }
        showContextMenu(anchor);
    }

    @Override
    public void onHudClear() {
        exitSelectionMode();
    }

    @Override
    public void onHudSelectAll() {
        selectAll();
    }

    @Override
    public void onHudCopy() {
        copySelected();
        exitSelectionMode();
    }

    @Override
    public void onHudCut() {
        cutSelected();
        exitSelectionMode();
    }

    @Override
    public void onDialogConfirm(String text) {
        DialogUi current = ui.getDialog();
        // 压缩/解压/目录选择器各有专用确认通道（onZipConfirm / onUnzipConfirm / onDirConfirm），
        // 走到这里说明是误触发，忽略即可，绝不能当「无效对话框」关掉（会丢用户输入）
        if (current instanceof DialogUi.Zip
                || current instanceof DialogUi.Unzip
                || current instanceof DialogUi.DirPicker) {
            return;
        }
        if (current instanceof DialogUi.Confirm) {
            // 删除确认 / 待保存分享文件时点已有文件的覆盖确认：必须是明确的 Confirm 才执行，
            // 不能用 "非 Input 即 Confirm" 判定——对话框已关闭时 current 为 null 会误删
            int kind = dialogKind;
            ui.setDialog(null);
            dialogKind = DLG_NONE;
            if (kind == DLG_SHARE_OVERWRITE) {
                File target = dialogTargetFile;
                dialogTargetFile = null;
                if (target != null) startShareOverwriteSave(target);
                return;
            }
            if (kind == DLG_REMOTE_GO_CREATE) {
                startActivity(new Intent(this, RemoteActivity.class));
                return;
            }
            if (pendingDeleteTargets != null) {
                deleteFiles(pendingDeleteTargets);
                pendingDeleteTargets = null;
            }
            return;
        }
        // 同名冲突：text 带回用户选的选项（覆盖 / 保留两者），必须是明确的 Conflict 类型
        if (current instanceof DialogUi.Conflict) {
            if (dialogKind == DLG_PASTE_CONFLICT) {
                resolvePasteConflict(text);
            } else if (dialogKind == DLG_UNZIP_CONFLICT) {
                resolveUnzipConflict(text);
            } else if (dialogKind == DLG_SHARE_CONFLICT || dialogKind == DLG_RENAME_CONFLICT) {
                resolveNameConflict(text);
            } else {
                ui.setDialog(null);
                dialogKind = DLG_NONE;
            }
            return;
        }
        // 重命名现已用 DialogUi.Rename（主名/后缀两个输入框）；守卫必须同时放行，
        // 否则确认时会被当成"无效对话框"直接关掉，改名永远不生效
        if (!(current instanceof DialogUi.Input) && !(current instanceof DialogUi.Rename)) {
            ui.setDialog(null);
            return;
        }
        // 只有 Input 分支（新建文件夹）读 initial；Rename 不读，不能强转
        DialogUi.Input input = current instanceof DialogUi.Input ? (DialogUi.Input) current : null;

        if (dialogKind == DLG_NEW_FOLDER) {
            String name = text == null ? "" : text.trim();
            if (name.isEmpty()) {
                ui.setDialog(new DialogUi.Input("新建文件夹", input.getInitial(), "请输入文件夹名称", dialogNonce));
                return;
            }
            if (name.contains("/")) {
                ui.setDialog(new DialogUi.Input("新建文件夹", input.getInitial(), "名称不能包含 /", dialogNonce));
                return;
            }
            if (new File(currentDir, name).exists()) {
                ui.setDialog(new DialogUi.Input("新建文件夹", input.getInitial(), "该名称已被使用", dialogNonce));
                return;
            }
            if (new File(currentDir, name).mkdirs()) {
                ui.setDialog(null);
                dialogKind = DLG_NONE;
                refreshFiles();
            } else {
                Toast.makeText(this, "创建文件夹失败", Toast.LENGTH_SHORT).show();
            }
            return;
        }

        if (dialogKind == DLG_SHARE_NAME) {
            String name = text == null ? "" : text.trim();
            File dir = shareNameDir;
            if (dir == null || shareNameUris == null) {
                resetShareNameState();
                return;
            }
            if (name.isEmpty()) {
                ui.setDialog(shareNameDialog(shareNameCurrentDefault, "请输入名称"));
                return;
            }
            if (name.contains("/")) {
                ui.setDialog(shareNameDialog(shareNameCurrentDefault, "名称不能包含 /"));
                return;
            }
            // 本批次里已经确认过的名字（含待保存状态下点已有文件选定的覆盖目标）
            // 必须排在 target.exists() 之前拦下：否则会再弹一次冲突选择，若又选「覆盖」，
            // 本批两个文件写向同一个目标，前一个就被后一个覆盖掉了（丢文件）。
            if (shareNameConfirmed != null && shareNameConfirmed.contains(name)) {
                ui.setDialog(shareNameDialog(shareNameCurrentDefault, "本批次已使用该名称"));
                return;
            }
            // 目标位置已有同名文件：弹选项让用户选「覆盖」或「保留两者（加序号）」
            File target = new File(dir, name);
            if (target.isDirectory()) {
                // 同名文件夹不能覆盖，仍按普通错误打回
                ui.setDialog(shareNameDialog(shareNameCurrentDefault, "该名称已被同名文件夹占用"));
                return;
            }
            if (target.exists()) {
                showShareNameConflict(name);
                return;
            }
            if (shareNameConfirmed == null) shareNameConfirmed = new ArrayList<>();
            shareNameConfirmed.add(name);
            advanceShareName();
            return;
        }

        if (dialogKind == DLG_RENAME) {
            File file = dialogTargetFile;
            String name = text == null ? "" : text.trim();
            if (file == null || currentDir == null) {
                ui.setDialog(null);
                return;
            }
            if (name.isEmpty()) {
                ui.setDialog(renameDialog(file, "请输入名称"));
                return;
            }
            if (name.contains("/")) {
                ui.setDialog(renameDialog(file, "名称不能包含 /"));
                return;
            }
            if (name.equals(file.getName())) {
                ui.setDialog(null);
                dialogKind = DLG_NONE;
                exitSelectionMode();
                return;
            }
            File target = new File(currentDir, name);
            if (target.isDirectory()) {
                ui.setDialog(renameDialog(file, "该名称已被同名文件夹占用"));
                return;
            }
            if (target.exists()) {
                // 重名：让用户选覆盖原文件或保留两者（自动加序号）
                showRenameConflict(file, name);
                return;
            }
            doRename(file, target);
        }

        if (dialogKind == DLG_ZIP_SHARE_RENAME) {
            File zip = pendingShareZip;
            String name = text == null ? "" : text.trim();
            if (zip == null || !zip.exists()) {
                pendingShareZip = null;
                dialogKind = DLG_NONE;
                ui.setDialog(null);
                Toast.makeText(this, "压缩包已不存在", Toast.LENGTH_SHORT).show();
                return;
            }
            if (name.isEmpty()) {
                ui.setDialog(zipShareRenameDialog(zip, "请输入名称"));
                return;
            }
            if (name.contains("/")) {
                ui.setDialog(zipShareRenameDialog(zip, "名称不能包含 /"));
                return;
            }
            File target = new File(zip.getParentFile(), name);
            if (!target.equals(zip)) {
                // 缓存目录里已有同名文件（上次分享的残留）：直接覆盖
                if (target.exists()) target.delete();
                if (!zip.renameTo(target)) {
                    ui.setDialog(zipShareRenameDialog(zip, "重命名失败"));
                    return;
                }
            }
            pendingShareZip = null;
            dialogKind = DLG_NONE;
            ui.setDialog(null);
            shareZip(target);
        }
    }

    @Override
    public void onDialogDismiss() {
        ui.setDialog(null);
        dialogKind = DLG_NONE;
        dialogTargetFile = null;
        pendingDeleteTargets = null;
        conflictName = null;
        conflictKind = DLG_NONE;
        pendingDestDialog = null;
        dirPickerCurrent = null;
        pendingArchive = null;
        // 取消压缩分享的重命名框：放弃本次分享（缓存包留着不管）
        pendingShareZip = null;
        // 取消解压冲突：放弃本次解压，新增快照一并清掉（不影响上面的 pendingArchive 既有语义）
        pendingUnzipArchive = null;
        pendingUnzipDestDir = null;
        pendingUnzipName = null;
        // 粘贴冲突被取消：不粘贴，剪贴板原样保留，用户可立刻重试或换目录
        pendingPasteSources = null;
        pendingPasteTargetDir = null;
        pendingPasteMove = false;
        // 取消对话框后选中态通常还在：补 HUD，避免"静默选择模式"
        syncSelectionUi();
    }

    // ═══════════════ 目录导航 ═══════════════

    private void updateBreadcrumb() {
        if (currentDir == null) {
            ui.setBreadcrumbs(new ArrayList<>());
            ui.setCanGoUp(false);
            return;
        }
        File root = Environment.getExternalStorageDirectory();
        File dir = currentDir;
        List<File> pathSegments = new ArrayList<>();
        while (dir != null && dir.getAbsolutePath().startsWith(root.getAbsolutePath())) {
            pathSegments.add(dir);
            dir = dir.getParentFile();
        }
        if (!pathSegments.isEmpty()
                && !pathSegments.get(pathSegments.size() - 1).equals(root)) {
            pathSegments.add(root);
        }
        Collections.reverse(pathSegments);

        List<Crumb> crumbs = new ArrayList<>();
        for (int i = 0; i < pathSegments.size(); i++) {
            File seg = pathSegments.get(i);
            boolean isLast = i == pathSegments.size() - 1;
            // 根目录的 getName() 是 "0"：显示名与标签标题统一用「内部存储」
            String label = seg.equals(root) ? ROOT_LABEL : seg.getName();
            crumbs.add(new Crumb(seg, label, isLast));
        }
        ui.setBreadcrumbs(crumbs);
        File parent = currentDir.getParentFile();
        ui.setCanGoUp(parent != null && isInsideStorageRoot(parent));
    }

    private void loadDirectory(File dir) {
        loadDirectory(dir, true);
    }

    /**
     * @param animate 是否播条目入场动画。进入子目录时播（有"进入"的方向感），
     *                返回上级 / 切回前台 / 恢复路径时**不播**——否则每次返回都会整屏重演，
     *                屏幕下半部的条目一片片掉下来（避免动画跳跃）。
     */
    private void loadDirectory(File dir, boolean animate) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return;
        // 兜底：任何路径都不允许越过存储根目录。旧版本返回越界会把 /storage、/ 之类的
        // 系统目录存进偏好，升级后启动会一直停在那种目录里（面包屑空白、无法导航），
        // 越界一律回落到存储根
        if (!isInsideStorageRoot(dir)) {
            dir = Environment.getExternalStorageDirectory();
            if (dir == null || !dir.isDirectory()) return;
        }
        // 切目录自动退出搜索：搜索只对"当前文件夹"有效，换目录必须把词收掉，
        // 否则上一个目录的过滤词会悄悄套到新目录上（返回上级 / 点面包屑 / 进子目录都走这里）。
        // onResume 的原地刷新（dir 没变）不在此列，搜索态切回前台仍然保留。
        if (ui.getSearchOpen() && !dir.equals(currentDir)) {
            clearSearchState();
        }
        boolean dirChanged = !dir.equals(currentDir);
        // 离开旧目录前先把它当前的滚动位置记下来（此时 currentDir 还是旧目录）：
        // 每个目录各记一份（Tab.dirScroll），返回上级 / 再进旧目录时恢复
        if (dirChanged) {
            rememberListScroll();
        }
        currentDir = dir;
        prefs.edit().putString(KEY_CURRENT_PATH, dir.getAbsolutePath()).apply();
        // 路径写回活动标签（标签标题跟着变）；换目录时恢复该目录上次的滚动位置
        // （没有记录就从顶部），并把滚动位置排进下一次布局
        Tab tab = activeTab();
        if (tab != null) {
            tab.path = dir.getAbsolutePath();
            if (dirChanged) {
                int[] saved = tab.dirScroll.get(dir.getAbsolutePath());
                tab.scrollPos = saved == null ? -1 : saved[0];
                tab.scrollOffset = saved == null ? 0 : saved[1];
                restoreListScroll(tab);
            }
        }
        // 同一标签内切目录：面包屑恢复平滑滚动
        ui.setBreadcrumbAnimate(true);
        updateBreadcrumb();
        refreshTabsUi();
        saveTabs();
        adapter.suppressAnimation = !animate;
        refreshFiles();
        adapter.suppressAnimation = false;
    }

    private void refreshFiles() {
        allFiles.clear();
        // listFiles() 失败（无权限/IO 错误/目录刚被删除）时按空目录处理，不早退
        if (currentDir != null) {
            File[] files = currentDir.listFiles();
            if (files != null) {
                List<File> visible = new ArrayList<>(files.length);
                for (File file : files) {
                    // 设置项关闭时过滤隐藏项（Android 上以“.”开头的即为隐藏）
                    if (!showHidden && file.isHidden()) continue;
                    visible.add(file);
                }
                Collections.sort(visible, getComparator());
                allFiles.addAll(visible);
            }
        }
        // 目录数据换了之后按当前搜索词重新挑一遍：搜索态下改名/删除/排序都不会把过滤结果冲掉
        applySearchFilter();
    }

    /**
     * 搜索过滤：把 [allFiles] 按 [searchQuery] 过成 [fileList] 交给列表。
     *
     * 规则：
     *  - 只比**文件名（含后缀）**，忽略大小写；
     *  - **不递归**：allFiles 本身就是当前目录的直接子项，过滤不会去翻子文件夹，
     *    所以天然满足「搜索只对当前文件夹有效」；
     *  - 词去掉首尾空白后为空 = 不过滤（回到完整列表）；
     *  - 结果为空时：有搜索词 → 空态「没有匹配的文件」；没搜索词 → 「此文件夹为空」。
     *
     * 不读盘：只在已排好序的内存快照上挑，每敲一个字都不会 listFiles()。
     */
    private void applySearchFilter() {
        String key = searchQuery == null ? "" : searchQuery.trim().toLowerCase(Locale.ROOT);
        fileList.clear();
        if (key.isEmpty()) {
            fileList.addAll(allFiles);
        } else {
            for (File file : allFiles) {
                if (file.getName().toLowerCase(Locale.ROOT).contains(key)) {
                    fileList.add(file);
                }
            }
        }
        adapter.submitList(new ArrayList<>(fileList));
        ui.setListEmpty(fileList.isEmpty());
        // 搜索态下的"空"要区别于平时的空目录，文案在 Compose 侧按这个标记切
        ui.setSearchEmpty(!key.isEmpty() && fileList.isEmpty());
        if (!key.isEmpty() && selectedFiles.retainAll(fileList)) {
            // 被过滤掉（屏幕上看不见）的条目立刻从选中集里摘掉：与 onToggleShowHidden 同一口径，
            // 不给"看不见但仍选中"留机会——否则底部 HUD 会显示"已选 N 项"，
            // 而删除 / 分享 / 压缩会作用在屏幕上一个都看不到的文件上。
            adapter.setSelectedFiles(new HashSet<>(selectedFiles));
            syncSelectionUi();
        }
    }

    private Comparator<File> getComparator() {
        Comparator<File> dirFirst = (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return 0;
        };
        Comparator<File> byMode;
        switch (sortMode) {
            case 1: byMode = (a, b) -> Long.compare(b.lastModified(), a.lastModified()); break;
            case 2: byMode = (a, b) -> Long.compare(b.length(), a.length()); break;
            default: byMode = (a, b) -> a.getName().compareToIgnoreCase(b.getName()); break;
        }
        return dirFirst.thenComparing(byMode);
    }

    private void openFile(File file) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            // 必须走 FileProvider：targetSdk≥24 向其他 app 暴露 file:// URI 会被系统判
            // FileUriExposedException（Android 7 起的限制），表现就是「点任何文件都打不开」。
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", file);
            intent.setDataAndType(uri, getMimeType(file.getAbsolutePath()));
            // 授予对方临时读权限，否则目标 app 打不开 content://
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
        } catch (android.content.ActivityNotFoundException e) {
            // 系统里没有能打开这类文件的应用（ACTION_VIEW 无匹配 Activity）
            Toast.makeText(this, "没有能打开这个文件的应用", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "无法打开文件", Toast.LENGTH_SHORT).show();
        }
    }

    private String getMimeType(String path) {
        String ext = path.contains(".") ? path.substring(path.lastIndexOf('.')).toLowerCase() : "";
        Map<String, String> map = new HashMap<>();
        map.put(".pdf", "application/pdf"); map.put(".jpg", "image/jpeg");
        map.put(".jpeg", "image/jpeg"); map.put(".png", "image/png");
        map.put(".gif", "image/gif"); map.put(".txt", "text/plain");
        map.put(".doc", "application/msword");
        map.put(".docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        map.put(".xls", "application/vnd.ms-excel");
        map.put(".xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        map.put(".mp4", "video/mp4"); map.put(".mp3", "audio/mpeg");
        map.put(".zip", "application/zip");
        map.put(".apk", "application/vnd.android.package-archive");
        return map.getOrDefault(ext, "*/*");
    }

    // ═══════════════ 选择模式 / 上下文菜单 ═══════════════

    private void onItemLongPressed(File file, Rect anchor) {
        onItemLongClick(file, anchor);
    }

    private void showContextMenu(Rect anchor) {
        if (selectedFiles.isEmpty()) return;
        int count = selectedFiles.size();
        String header = getString(R.string.ctx_selected_count, count);
        lastMenuAnchorRect = anchor;
        // HUD 常驻：菜单从 HUD 的 ⋮ 长出来，操作条保持可见可点
        ui.setMenu(new MenuUi(anchor, header, count, buildMenuItems()));
    }

    private List<MenuItemUi> buildMenuItems() {
        List<MenuItemUi> items = new ArrayList<>();
        // 全选 / 复制 / 剪切在底部悬浮胶囊上，不进菜单
        // 重命名仅对单文件/单文件夹有意义：多选时由菜单自动隐藏
        items.add(new MenuItemUi(ACT_RENAME, getString(R.string.ctx_action_rename),
                R.drawable.ic_ctx_rename, false, true));
        items.add(new MenuItemUi(ACT_SHARE, getString(R.string.ctx_action_share),
                R.drawable.ic_ctx_share, false, false));
        items.add(new MenuItemUi(ACT_UPLOAD_REMOTE, getString(R.string.ctx_action_upload_remote),
                R.drawable.ic_upload, false, false));
        // 「压缩」是子菜单入口（纯文字、不带箭头）：点开出现「压缩 / 解压缩 / 压缩分享」三项
        List<MenuItemUi> zipChildren = new ArrayList<>();
        zipChildren.add(new MenuItemUi(ACT_ZIP_RUN, getString(R.string.ctx_action_zip),
                R.drawable.ic_ctx_zip, false, false));
        zipChildren.add(new MenuItemUi(ACT_UNZIP, getString(R.string.ctx_action_unzip),
                R.drawable.ic_ctx_unzip, false, false));
        zipChildren.add(new MenuItemUi(ACT_ZIP_SHARE, getString(R.string.ctx_action_zip_share),
                R.drawable.ic_ctx_zip, false, false));
        items.add(new MenuItemUi(ACT_ZIP, getString(R.string.ctx_action_zip_group),
                R.drawable.ic_ctx_zip, false, false, zipChildren));
        items.add(new MenuItemUi(ACT_DELETE, getString(R.string.ctx_action_delete),
                R.drawable.ic_ctx_delete, true, false));
        return items;
    }

    private void handleContextAction(String actionId, File single) {
        if (actionId == null) return;
        switch (actionId) {
            case ACT_RENAME:
                renameSelected(single);
                break;
            case ACT_SHARE:
                shareSelected();
                break;
            case ACT_UPLOAD_REMOTE:
                startRemoteUpload();
                break;
            case ACT_ZIP:
            case ACT_ZIP_RUN:
                openZipDialog();
                break;
            case ACT_UNZIP:
                openUnzipDialog();
                break;
            case ACT_ZIP_SHARE:
                zipAndShareSelected();
                exitSelectionMode();
                break;
            case ACT_DELETE:
                confirmDeleteSelected();
                break;
            default:
                break;
        }
    }

    private void toggleSelection(File file) {
        if (selectedFiles.contains(file)) selectedFiles.remove(file);
        else selectedFiles.add(file);
        adapter.setSelectedFiles(new HashSet<>(selectedFiles));
        syncSelectionUi();
    }

    private void selectAll() {
        if (fileList.isEmpty()) return;
        selectedFiles.clear();
        selectedFiles.addAll(fileList);
        adapter.setSelectedFiles(new HashSet<>(selectedFiles));
        syncSelectionUi();
    }

    /** 退出选择模式：清空选中 + 收起菜单与悬浮条 */
    private void exitSelectionMode() {
        selectedFiles.clear();
        adapter.clearSelection();
        ui.setMenu(null);
        ui.setHud(null);
        lastMenuAnchorFile = null;
    }

    /**
     * 同步"选择态"UI：菜单展开时只刷新头部计数（保持展开，不重放动画）；
     * 菜单关闭时用底部悬浮条提示。
     */
    private void syncSelectionUi() {
        int count = selectedFiles.size();
        if (count == 0) {
            ui.setHud(null);
            return;
        }
        String header = getString(R.string.ctx_selected_count, count);
        MenuUi menu = ui.getMenu();
        if (menu != null) {
            ui.setMenu(new MenuUi(menu.getAnchor(), header, count, menu.getItems()));
        } else {
            ui.setHud(new HudUi(header));
        }
    }

    // ═══════════════ 复制 / 剪切 / 粘贴 ═══════════════

    private void copySelected() {
        if (selectedFiles.isEmpty()) return;
        clipboardFiles = new ArrayList<>(selectedFiles);
        isCut = false;
        updateClipboardBar();
        Toast.makeText(this, "已复制 " + clipboardFiles.size() + " 个文件", Toast.LENGTH_SHORT).show();
    }

    private void cutSelected() {
        if (selectedFiles.isEmpty()) return;
        clipboardFiles = new ArrayList<>(selectedFiles);
        isCut = true;
        updateClipboardBar();
        Toast.makeText(this, "已剪切 " + clipboardFiles.size() + " 个文件", Toast.LENGTH_SHORT).show();
    }

    /**
     * 粘贴入口：先扫描同名冲突，有冲突就让用户选「覆盖 / 保留两者」，没冲突直接粘。
     *
     * <p>改造前这里是一个从头跑到尾的 AsyncTask，里面「目标已存在 → 静默改名」是唯一的
     * 冲突处理点，用户完全没有选择权，事后只能看到列表里多出一个「报告(1).pdf」。
     * 决策必须发生在执行之前，所以把「扫描」和「执行」拆成两趟。
     */
    private void pasteClipboardFiles() {
        if (clipboardFiles.isEmpty() || currentDir == null) return;
        final boolean move = isCut;
        final List<File> sources = new ArrayList<>(clipboardFiles);
        final File targetDir = currentDir;

        // 只是 N 次 stat、不递归，几千项也是毫秒级 → 主线程直接扫，不必再开一个任务
        List<File> conflicts = PasteOps.findConflicts(targetDir, sources);
        if (conflicts.isEmpty()) {
            startPaste(sources, targetDir, move, false);   // 无冲突：与 1.27.0 行为完全一致，零打扰
            return;
        }

        pendingPasteSources = sources;
        pendingPasteTargetDir = targetDir;
        pendingPasteMove = move;
        dialogKind = DLG_PASTE_CONFLICT;
        ui.setDialog(pasteConflictDialog(conflicts));
    }

    /** 粘贴冲突汇总框：复用 DialogUi.Conflict（第三个「取消」按钮由 ConflictDialogBody 自带）。 */
    private DialogUi pasteConflictDialog(List<File> conflicts) {
        int n = conflicts.size();
        int dirCount = 0;
        for (File c : conflicts) if (c.isDirectory()) dirCount++;

        String head = (n == 1)
                ? "目标位置已存在名为「" + conflicts.get(0).getName() + "」的项目"
                : "目标位置已存在 " + n + " 个同名项目（首个为「" + conflicts.get(0).getName() + "」）";
        String tail = (dirCount > 0)
                ? "覆盖将替换同名项目（其中 " + dirCount + " 个为文件夹，其内部文件一并删除），此操作不可撤销。"
                : "覆盖将替换原有内容，此操作不可撤销。";

        return new DialogUi.Conflict(
                "存在同名文件",
                head + "，请选择处理方式。" + tail,
                n == 1 ? "覆盖原文件" : "全部覆盖",
                "全部保留");
    }

    /** 冲突选择落地：覆盖 = 先删同名项再写；保留两者 = 自动改名。 */
    private void resolvePasteConflict(String choice) {
        // 先取值再清字段：onStop()/返回键随时可能再进 onDialogDismiss
        List<File> sources = pendingPasteSources;
        File targetDir = pendingPasteTargetDir;
        boolean move = pendingPasteMove;
        pendingPasteSources = null;
        pendingPasteTargetDir = null;
        pendingPasteMove = false;
        dialogKind = DLG_NONE;
        ui.setDialog(null);
        if (sources == null || targetDir == null) return;
        startPaste(sources, targetDir, move, DialogUi.Conflict.CHOICE_OVERWRITE.equals(choice));
    }

    /**
     * 执行粘贴。sources / targetDir / move / overwrite 全部是 final 局部量：
     * 任务运行期间不读任何 Activity 字段（onStop 会清字段，读字段必踩空）。
     *
     * <p>进度按「字节」而不是「顶层条目」上报：复制 1 个 2GB 文件时，
     * 改造前只有一个 0/1 的假条，现在 8KB 一次地喂进 ProgressSink。
     */
    private void startPaste(final List<File> sources, final File targetDir,
                            final boolean move, final boolean overwrite) {
        final String title = move ? "正在移动…" : "正在复制…";
        final String verb = move ? "移动" : "复制";
        showSpinProgress(title, "正在统计大小…");

        new AsyncTask<Void, ProgressUi, int[]>() {
            @Override
            protected int[] doInBackground(Void... voids) {
                final ProgressSink sink = newSink(verb, title, snapshot -> publishProgress(snapshot));
                sink.setTotalItems(sources.size());
                sink.setTotalBytes(PasteOps.scanTotalBytes(sources, PasteOps.SCAN_BUDGET_MS,
                        SystemClock::uptimeMillis));

                int ok = 0, fail = 0;
                // 本批次已落盘的绝对路径：覆盖模式下「第二个同名来源」不能再覆盖掉第一个
                final Set<String> written = new HashSet<>();
                try {
                    for (File src : sources) {
                        try {
                            PasteOps.pasteOne(src, targetDir, move, overwrite, written, sink);
                            ok++;
                        } catch (Exception e) {
                            fail++;      // 单项失败不影响其它项
                        }
                        sink.itemDone();
                    }
                } catch (Throwable t) {
                    // 兜底：未捕获异常会让 onPostExecute 不执行 → 进度卡永久卡住
                    fail++;
                }
                sink.finish();
                return new int[]{ok, fail};
            }

            @Override
            protected void onProgressUpdate(ProgressUi... values) {
                ui.setProgress(values[0]);
            }

            @Override
            protected void onPostExecute(int[] result) {
                hideProgress();
                Toast.makeText(MainActivity.this,
                        (move ? "移动" : "复制") + "完成：成功" + result[0] + "，失败" + result[1],
                        Toast.LENGTH_SHORT).show();
                // 全部成功才清剪贴板：部分失败时保留，用户还能重试
                // （重试会再走一次冲突询问，不会闷声覆盖）
                if (move && result[1] == 0) clearClipboard();
                refreshFiles();
            }
        }.execute();
    }

    private void clearClipboard() {
        clipboardFiles.clear();
        isCut = false;
        updateClipboardBar();
    }

    private void updateClipboardBar() {
        // 剪切态在列表里的半透明提示：复制/清空/换目录都走这里同步，旧剪切态立刻消失
        adapter.setCutFiles(isCut ? new HashSet<>(clipboardFiles) : Collections.emptySet());
        if (clipboardFiles.isEmpty()) {
            ui.setClipboardLabel(null);
        } else {
            String label = (isCut ? "剪切" : "复制") + "：" + clipboardFiles.size() + " 个文件";
            ui.setClipboardLabel(label);
        }
    }

    // ═══════════════ 重命名 ═══════════════

    private void renameSelected(File file) {
        if (file == null || currentDir == null) return;
        if (!file.exists()) {
            Toast.makeText(this, "文件已不存在", Toast.LENGTH_SHORT).show();
            exitSelectionMode();
            return;
        }
        dialogKind = DLG_RENAME;
        dialogTargetFile = file;
        pendingDeleteTargets = null;
        dialogNonce++;
        ui.setDialog(renameDialog(file, null));
    }

    /**
     * 重命名对话框：把文件名拆成主名 + 扩展名（最后一个点分界；前导点如 .gitignore 视为无后缀）。
     * UI 拼回时也是"主名 + . + 后缀"，两边口径一致。
     */
    private DialogUi.Rename renameDialog(File file, String error) {
        String[] parts = splitFileName(file.getName());
        return new DialogUi.Rename(parts[0], parts[1], error, "重命名", dialogNonce);
    }

    /**
     * 文件名拆成 {主名, 扩展名}。扩展名不含点；`dot > 0` 才算有后缀，
     * 所以 `.gitignore` 这类前导点文件整体算主名。
     * 重命名与外部文件命名共用此口径（UI 侧拼回也按同样规则）。
     */
    private static String[] splitFileName(String name) {
        if (name == null) name = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            return new String[]{name.substring(0, dot), name.substring(dot + 1)};
        }
        return new String[]{name, ""};
    }

    // ═══════════════ 删除 ═══════════════

    private void confirmDeleteSelected() {
        final List<File> targets = new ArrayList<>(selectedFiles);
        if (targets.isEmpty()) return;

        int dirCount = 0;
        for (File f : targets) if (f.isDirectory()) dirCount++;

        StringBuilder msg = new StringBuilder("将删除 ").append(targets.size()).append(" 个项目");
        if (dirCount > 0) {
            msg.append("（含 ").append(dirCount).append(" 个文件夹及其全部内容）");
        }
        msg.append("，此操作不可撤销。");

        dialogKind = DLG_NONE;
        pendingDeleteTargets = targets;
        ui.setDialog(new DialogUi.Confirm("删除", msg.toString(), "删除"));
    }

    private void deleteFiles(final List<File> targets) {
        final String title = "正在删除…";
        showSpinProgress(title, "正在统计大小…");

        new AsyncTask<Void, ProgressUi, int[]>() {
            @Override
            protected int[] doInBackground(Void... voids) {
                final ProgressSink sink = newSink("删除", title, snapshot -> publishProgress(snapshot));
                sink.setTotalItems(targets.size());
                sink.setTotalBytes(PasteOps.scanTotalBytes(targets, PasteOps.SCAN_BUDGET_MS,
                        SystemClock::uptimeMillis));

                int ok = 0, fail = 0;
                try {
                    for (File target : targets) {
                        try {
                            if (PasteOps.deleteRecursive(target, sink)) ok++;
                            else fail++;
                        } catch (Exception e) {
                            fail++;
                        }
                        sink.itemDone();
                    }
                } catch (Throwable t) {
                    fail++;
                }
                sink.finish();
                return new int[]{ok, fail};
            }

            @Override
            protected void onProgressUpdate(ProgressUi... values) {
                ui.setProgress(values[0]);
            }

            @Override
            protected void onPostExecute(int[] result) {
                hideProgress();
                Toast.makeText(MainActivity.this,
                        "删除完成：成功" + result[0] + "，失败" + result[1], Toast.LENGTH_SHORT).show();
                exitSelectionMode();
                refreshFiles();
            }
        }.execute();
    }

    // ═══════════════ 分享 ═══════════════

    private void shareSelected() {
        if (selectedFiles.isEmpty()) return;

        ArrayList<Uri> uris = new ArrayList<>();
        for (File f : selectedFiles) {
            if (f.isDirectory()) continue;   // 目录走"压缩分享"
            try {
                uris.add(FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f));
            } catch (Exception ignored) {
                // 单个文件授权失败不影响其它文件
            }
        }
        if (uris.isEmpty()) {
            Toast.makeText(this, "文件夹请使用「压缩分享」", Toast.LENGTH_SHORT).show();
            return;
        }

        try {
            Intent intent = new Intent(uris.size() > 1 ? Intent.ACTION_SEND_MULTIPLE : Intent.ACTION_SEND);
            intent.setType("*/*");
            if (uris.size() > 1) {
                intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
            } else {
                intent.putExtra(Intent.EXTRA_STREAM, uris.get(0));
            }
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(intent, "分享文件"));
        } catch (Exception e) {
            Toast.makeText(this, "没有可用的分享目标", Toast.LENGTH_SHORT).show();
        }
        exitSelectionMode();
    }

    // ═══════════════ 压缩分享 ═══════════════

    // ═══════════════ 压缩 / 解压缩（2026-12-14） ═══════════════

    /** 上下文菜单「压缩」：打开压缩对话框（名称只填基础名，位置/格式可改）。 */
    private void openZipDialog() {
        if (selectedFiles.isEmpty() || currentDir == null) return;
        dialogKind = DLG_ZIP;
        dialogNonce++;
        ui.setDialog(new DialogUi.Zip(
                defaultArchiveName(),
                currentDir.getAbsolutePath(),
                "7z",
                selectedFiles.size(),
                null,
                dialogNonce));
        ui.setMenu(null);
    }

    /** 压缩包默认名：单选取其主名，多选取当前文件夹名。 */
    private String defaultArchiveName() {
        if (selectedFiles.size() == 1) {
            return mainNameOf(selectedFiles.iterator().next().getName());
        }
        String dirName = currentDir != null ? currentDir.getName() : "";
        return dirName.isEmpty() ? "压缩包" : dirName;
    }

    /** 去掉扩展名；前导点文件（.gitignore）整体算主名，与重命名同一口径。 */
    private static String mainNameOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    /** 上下文菜单「解压缩」：只支持单个 .7z / .zip。 */
    private void openUnzipDialog() {
        if (selectedFiles.size() != 1) {
            Toast.makeText(this, "请选择一个压缩文件", Toast.LENGTH_SHORT).show();
            return;
        }
        File archive = selectedFiles.iterator().next();
        if (archive.isDirectory() || !isArchive(archive.getName())) {
            Toast.makeText(this, "只支持 .7z 和 .zip", Toast.LENGTH_SHORT).show();
            return;
        }
        // 分卷（.7z.001 / .zip.001…）：不管点了哪一卷，都自动找到第一卷再从它解；先验证分卷齐全
        if (splitPrefixOf(archive.getName()) != null) {
            File[] parts = splitVolumes(archive);
            if (parts == null) {
                Toast.makeText(this, "分卷不完整：缺少从 .001 起的连续分卷", Toast.LENGTH_SHORT).show();
                return;
            }
            archive = parts[0];   // 统一用第一卷（对话框显示名字 / 解压都从它起）
        }
        if (currentDir == null) return;
        pendingArchive = archive;
        dialogKind = DLG_UNZIP;
        dialogNonce++;
        ui.setDialog(new DialogUi.Unzip(
                archive.getName(),
                archiveBaseName(archive.getName()),
                currentDir.getAbsolutePath(),
                null,
                dialogNonce));
        ui.setMenu(null);
    }

    private static boolean isArchive(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".7z") || lower.endsWith(".zip") || splitPrefixOf(name) != null;
    }

    /** 分卷归档（.7z.NNN 或 .zip.NNN）的前缀（含尾点，如 ".7z."）；非分卷返回 null。 */
    private static String splitPrefixOf(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        int i7 = lower.lastIndexOf(".7z.");
        if (i7 > 0 && isAllDigits(lower.substring(i7 + 4))) return ".7z.";
        int iz = lower.lastIndexOf(".zip.");
        if (iz > 0 && isAllDigits(lower.substring(iz + 5))) return ".zip.";
        return null;
    }

    private static boolean isAllDigits(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /** 分卷归档的卷号（1 起）；非分卷返回 -1。 */
    private static int splitPartNumber(String name) {
        String p = splitPrefixOf(name);
        if (p == null) return -1;
        try {
            return Integer.parseInt(name.substring(name.toLowerCase(Locale.ROOT).lastIndexOf(p) + p.length()));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 分卷归档的同组卷文件（按卷号升序）；要求从 001 起连续，缺卷/找不全返回 null。 */
    private static File[] splitVolumes(File archive) {
        String name = archive.getName();
        String p = splitPrefixOf(name);
        if (p == null) return null;
        int idx = name.toLowerCase(Locale.ROOT).lastIndexOf(p);
        if (idx <= 0) return null;
        String prefixLower = name.substring(0, idx + p.length()).toLowerCase(Locale.ROOT);
        File dir = archive.getParentFile();
        if (dir == null) return null;
        File[] all = dir.listFiles();
        if (all == null) return null;
        List<File> parts = new ArrayList<>();
        for (File f : all) {
            if (!f.isFile()) continue;
            String n = f.getName();
            if (n.length() <= prefixLower.length()) continue;
            if (!n.toLowerCase(Locale.ROOT).startsWith(prefixLower)) continue;
            if (splitPartNumber(n) < 0) continue;
            parts.add(f);
        }
        if (parts.isEmpty()) return null;
        Collections.sort(parts, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Integer.compare(splitPartNumber(a.getName()), splitPartNumber(b.getName()));
            }
        });
        for (int i = 0; i < parts.size(); i++) {
            if (splitPartNumber(parts.get(i).getName()) != i + 1) return null;
        }
        return parts.toArray(new File[0]);
    }

    /** 解压默认文件夹名：普通 .7z / .zip 去扩展名；分卷 .7z.001 / .zip.001 去掉整个「.7z.001」。 */
    private static String archiveBaseName(String name) {
        String p = splitPrefixOf(name);
        if (p != null) {
            int idx = name.toLowerCase(Locale.ROOT).lastIndexOf(p);
            return name.substring(0, idx);
        }
        return mainNameOf(name);
    }

    /** 分卷的拼接可寻址通道：把同组各卷首尾相接当成一个文件读（7-Zip 的 .7z.001 / .zip.001 都是纯字节分卷）。 */
    private static SeekableByteChannel openSplitChannel(File archive) throws IOException {
        File[] parts = splitVolumes(archive);
        if (parts == null) throw new IOException("分卷不完整");
        return MultiReadOnlySeekableByteChannel.forFiles(parts);
    }

    /** 打开 7z：普通 .7z 单文件；.7z.001 分卷把全部卷拼成一个可寻址通道再读。 */
    private static SevenZFile openSevenZFile(File archive) throws IOException {
        if (".7z.".equals(splitPrefixOf(archive.getName()))) {
            return SevenZFile.builder().setSeekableByteChannel(openSplitChannel(archive)).get();
        }
        return SevenZFile.builder().setFile(archive).get();
    }

    /** 打开分卷 zip（.zip.001…）：同样首尾相接后交给 commons-compress 的 ZipFile。 */
    private static org.apache.commons.compress.archivers.zip.ZipFile openZipSplitFile(File archive) throws IOException {
        return org.apache.commons.compress.archivers.zip.ZipFile.builder()
                .setSeekableByteChannel(openSplitChannel(archive)).get();
    }

    @Override
    public void onZipConfirm(String baseName, String ext) {
        DialogUi current = ui.getDialog();
        if (!(current instanceof DialogUi.Zip)) return;
        DialogUi.Zip z = (DialogUi.Zip) current;
        String name = baseName == null ? "" : baseName.trim();
        String realExt = "zip".equals(ext) ? "zip" : "7z";
        File destDir = new File(z.getDestDir());
        if (name.isEmpty()) {
            ui.setDialog(new DialogUi.Zip(z.getBaseName(), z.getDestDir(), realExt, z.getCount(), "请输入名称", z.getNonce()));
            return;
        }
        if (name.contains("/")) {
            ui.setDialog(new DialogUi.Zip(z.getBaseName(), z.getDestDir(), realExt, z.getCount(), "名称不能包含 /", z.getNonce()));
            return;
        }
        if (!destDir.isDirectory()) {
            ui.setDialog(new DialogUi.Zip(z.getBaseName(), z.getDestDir(), realExt, z.getCount(), "保存位置不可用", z.getNonce()));
            return;
        }
        File out = uniqueChildFile(destDir, name, realExt);
        ui.setDialog(null);
        dialogKind = DLG_NONE;
        startZip(out, new ArrayList<>(selectedFiles), realExt);
    }

    @Override
    public void onUnzipConfirm(String folderName) {
        DialogUi current = ui.getDialog();
        if (!(current instanceof DialogUi.Unzip)) return;
        DialogUi.Unzip u = (DialogUi.Unzip) current;
        String name = folderName == null ? "" : folderName.trim();
        File destDir = new File(u.getDestDir());
        if (name.isEmpty()) {
            ui.setDialog(new DialogUi.Unzip(u.getArchiveName(), u.getFolderName(), u.getDestDir(), "请输入名称", u.getNonce()));
            return;
        }
        if (name.contains("/")) {
            ui.setDialog(new DialogUi.Unzip(u.getArchiveName(), u.getFolderName(), u.getDestDir(), "名称不能包含 /", u.getNonce()));
            return;
        }
        // 「.」「..」不是可创建的文件夹名：它们指向当前/上级目录，若当成同名目标放行，
        // 「覆盖」的递归删除会删掉 destDir 或其父目录
        if (".".equals(name) || "..".equals(name)) {
            ui.setDialog(new DialogUi.Unzip(u.getArchiveName(), u.getFolderName(), u.getDestDir(), "名称无效", u.getNonce()));
            return;
        }
        if (!destDir.isDirectory()) {
            ui.setDialog(new DialogUi.Unzip(u.getArchiveName(), u.getFolderName(), u.getDestDir(), "解压位置不可用", u.getNonce()));
            return;
        }
        if (pendingArchive == null || !pendingArchive.isFile()) {
            ui.setDialog(null);
            dialogKind = DLG_NONE;
            Toast.makeText(this, "压缩包不存在", Toast.LENGTH_SHORT).show();
            return;
        }
        File archive = pendingArchive;
        File target = new File(destDir, name);
        if (target.exists()) {
            // 冲突提醒必须在主线程弹框等用户决策（后台任务弹不了框），也不能静默改名替用户决定；
            // 这里只记快照，pendingArchive 保留给取消路径统一清理
            pendingUnzipArchive = archive;
            pendingUnzipDestDir = destDir;
            pendingUnzipName = name;
            dialogKind = DLG_UNZIP_CONFLICT;
            ui.setDialog(unzipConflictDialog(target));
            return;
        }
        // 无冲突：目标就是同名文件夹，直接解压（不再提前 unique 化）
        pendingArchive = null;
        ui.setDialog(null);
        dialogKind = DLG_NONE;
        startUnzip(archive, target, false);
    }

    /** 解压同名冲突框：复用 DialogUi.Conflict（第三个「取消」按钮由 ConflictDialogBody 自带）。 */
    private DialogUi unzipConflictDialog(File existing) {
        String name = existing.getName();
        if (existing.isDirectory()) {
            return new DialogUi.Conflict(
                    "存在同名文件夹",
                    "目标位置已存在名为「" + name + "」的文件夹，请选择处理方式。覆盖将替换该文件夹（其内部文件一并删除），此操作不可撤销。",
                    "覆盖原文件夹",
                    "全部保留");
        }
        return new DialogUi.Conflict(
                "存在同名文件",
                "目标位置已存在名为「" + name + "」的文件，请选择处理方式。覆盖将替换原有内容，此操作不可撤销。",
                "覆盖原文件",
                "全部保留");
    }

    /** 解压冲突选择落地：覆盖 = 先删同名目标再解；保留两者 = 自动加序号命名。 */
    private void resolveUnzipConflict(String choice) {
        // 先取值再清字段：onStop()/返回键随时可能再进 onDialogDismiss
        File archive = pendingUnzipArchive;
        File destDir = pendingUnzipDestDir;
        String name = pendingUnzipName;
        pendingUnzipArchive = null;
        pendingUnzipDestDir = null;
        pendingUnzipName = null;
        pendingArchive = null;
        dialogKind = DLG_NONE;
        ui.setDialog(null);
        if (archive == null || destDir == null || name == null) return;
        if (DialogUi.Conflict.CHOICE_OVERWRITE.equals(choice)) {
            startUnzip(archive, new File(destDir, name), true);
        } else if (DialogUi.Conflict.CHOICE_KEEP_BOTH.equals(choice)) {
            startUnzip(archive, uniqueChildDir(destDir, name), false);
        }
    }

    /** 「名称.ext → 名称(1).ext …」找不重名的文件。 */
    private static File uniqueChildFile(File dir, String baseName, String ext) {
        File cand = new File(dir, baseName + "." + ext);
        int n = 1;
        while (cand.exists()) {
            cand = new File(dir, baseName + "(" + n + ")." + ext);
            n++;
        }
        return cand;
    }

    /** 「名称 → 名称(1) …」找不重名的文件夹。 */
    private static File uniqueChildDir(File dir, String name) {
        File cand = new File(dir, name);
        int n = 1;
        while (cand.exists()) {
            cand = new File(dir, name + "(" + n + ")");
            n++;
        }
        return cand;
    }

    // ── 目录选择器 ──

    @Override
    public void onPickDir() {
        DialogUi current = ui.getDialog();
        String start = null;
        boolean forUnzip;
        if (current instanceof DialogUi.Zip) {
            start = ((DialogUi.Zip) current).getDestDir();
            forUnzip = false;
        } else if (current instanceof DialogUi.Unzip) {
            start = ((DialogUi.Unzip) current).getDestDir();
            forUnzip = true;
        } else {
            return;
        }
        // 记住原对话框：取消时恢复、选中后回填位置
        pendingDestDialog = current;
        openDirPicker(start == null ? null : new File(start), forUnzip);
    }

    private void openDirPicker(File dir, boolean forUnzip) {
        File root = Environment.getExternalStorageDirectory();
        File cur = dir;
        if (cur == null || !cur.isDirectory()
                || !cur.getAbsolutePath().startsWith(root.getAbsolutePath())) {
            cur = root;
        }
        dirPickerForUnzip = forUnzip;
        dirPickerCurrent = cur;
        dialogKind = DLG_DIR_PICKER;
        dialogNonce++;
        ui.setDialog(buildDirPicker());
    }

    private DialogUi.DirPicker buildDirPicker() {
        List<String> dirs = new ArrayList<>();
        File[] children = dirPickerCurrent != null ? dirPickerCurrent.listFiles() : null;
        if (children != null) {
            for (File f : children) {
                if (f.isDirectory() && !f.getName().startsWith(".")) dirs.add(f.getName());
            }
        }
        Collections.sort(dirs, String.CASE_INSENSITIVE_ORDER);
        File root = Environment.getExternalStorageDirectory();
        boolean canGoUp = dirPickerCurrent != null
                && dirPickerCurrent.getParentFile() != null
                && dirPickerCurrent.getAbsolutePath().length() > root.getAbsolutePath().length();
        return new DialogUi.DirPicker(
                dirPickerCurrent != null ? dirPickerCurrent.getAbsolutePath() : "",
                dirs,
                canGoUp,
                dirPickerForUnzip,
                dialogNonce);
    }

    @Override
    public void onDirEnter(String name) {
        if (dialogKind != DLG_DIR_PICKER || dirPickerCurrent == null) return;
        File next = new File(dirPickerCurrent, name);
        if (next.isDirectory()) {
            dirPickerCurrent = next;
            ui.setDialog(buildDirPicker());
        }
    }

    @Override
    public void onDirUp() {
        if (dialogKind != DLG_DIR_PICKER || dirPickerCurrent == null) return;
        File root = Environment.getExternalStorageDirectory();
        File parent = dirPickerCurrent.getParentFile();
        if (parent != null && parent.getAbsolutePath().length() >= root.getAbsolutePath().length()) {
            dirPickerCurrent = parent;
            ui.setDialog(buildDirPicker());
        }
    }

    @Override
    public void onDirConfirm() {
        if (dialogKind != DLG_DIR_PICKER || dirPickerCurrent == null) return;
        String path = dirPickerCurrent.getAbsolutePath();
        DialogUi pending = pendingDestDialog;
        pendingDestDialog = null;
        if (pending instanceof DialogUi.Zip) {
            DialogUi.Zip z = (DialogUi.Zip) pending;
            dialogKind = DLG_ZIP;
            // nonce 不变：Compose 侧输入框保住用户已改的名字，只换位置
            ui.setDialog(new DialogUi.Zip(z.getBaseName(), path, z.getExt(), z.getCount(), null, z.getNonce()));
        } else if (pending instanceof DialogUi.Unzip) {
            DialogUi.Unzip u = (DialogUi.Unzip) pending;
            dialogKind = DLG_UNZIP;
            ui.setDialog(new DialogUi.Unzip(u.getArchiveName(), u.getFolderName(), path, null, u.getNonce()));
        } else {
            ui.setDialog(null);
            dialogKind = DLG_NONE;
        }
    }

    @Override
    public void onDirCancel() {
        DialogUi pending = pendingDestDialog;
        pendingDestDialog = null;
        if (pending == null) {
            ui.setDialog(null);
            dialogKind = DLG_NONE;
            return;
        }
        if (pending instanceof DialogUi.Zip) dialogKind = DLG_ZIP;
        else if (pending instanceof DialogUi.Unzip) dialogKind = DLG_UNZIP;
        ui.setDialog(pending);
    }

    // ── 后台压缩 / 解压任务 ──

    /** 压缩到 [out]：zip 走 JDK 的 ZipOutputStream，7z 走 commons-compress（LZMA2）。 */
    private void startZip(final File out, final List<File> files, final String ext) {
        final String title = "压缩中";
        // 改造前这里 showProgress + AsyncTask<Integer> 却一次 publishProgress 都没有 → 全程 0%
        showSpinProgress(title, "正在统计大小…");
        new AsyncTask<Void, ProgressUi, Boolean>() {
            @Override
            protected Boolean doInBackground(Void... voids) {
                final ProgressSink sink = newSink("压缩", title, snapshot -> publishProgress(snapshot));
                sink.setTotalItems(files.size());
                sink.setTotalBytes(PasteOps.scanTotalBytes(files, PasteOps.SCAN_BUDGET_MS,
                        SystemClock::uptimeMillis));
                try {
                    if ("zip".equals(ext)) {
                        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(out))) {
                            byte[] buf = new byte[65536];
                            for (File f : files) {
                                addToZip(zos, f, f.getName(), buf, sink);
                                sink.itemDone();
                            }
                        }
                    } else {
                        write7z(out, files, sink);
                    }
                    sink.finish();
                    return true;
                } catch (Throwable t) {
                    // 半成品删掉，避免用户以为压缩成功了
                    out.delete();
                    return false;
                }
            }

            @Override
            protected void onProgressUpdate(ProgressUi... values) {
                ui.setProgress(values[0]);
            }

            @Override
            protected void onPostExecute(Boolean ok) {
                hideProgress();
                if (ok) {
                    Toast.makeText(MainActivity.this, "已生成 " + out.getName(), Toast.LENGTH_SHORT).show();
                    refreshFiles();
                } else {
                    Toast.makeText(MainActivity.this, "压缩失败", Toast.LENGTH_SHORT).show();
                }
                exitSelectionMode();
            }
        }.execute();
    }

    private static void write7z(File out, List<File> files, ProgressSink sink) throws IOException {
        SevenZOutputFile sz = new SevenZOutputFile(out);
        try {
            // 7z 默认只存储不压缩，必须显式指定 LZMA2（需要 xz 库在 classpath）
            sz.setContentCompression(SevenZMethod.LZMA2);
            byte[] buf = new byte[65536];
            for (File f : files) {
                addTo7z(sz, f, f.getName(), buf, sink);
                if (sink != null) sink.itemDone();
            }
        } finally {
            sz.close();
        }
    }

    private static void addTo7z(SevenZOutputFile sz, File file, String entryName, byte[] buf,
                                ProgressSink sink) throws IOException {
        SevenZArchiveEntry entry = sz.createArchiveEntry(file, entryName);
        sz.putArchiveEntry(entry);
        if (file.isFile()) {
            try (FileInputStream fis = new FileInputStream(file)) {
                int len;
                while ((len = fis.read(buf)) > 0) {
                    sz.write(buf, 0, len);
                    if (sink != null) sink.addBytes(len);
                }
            }
        }
        sz.closeArchiveEntry();
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    addTo7z(sz, child, entryName + "/" + child.getName(), buf, sink);
                }
            }
        }
    }

    /** 解压 [archive] 到 [destRoot] 目录（自动创建）；[overwrite] 时先删掉已存在的同名目标。 */
    private void startUnzip(final File archive, final File destRoot, final boolean overwrite) {
        final String title = "解压中";
        // 改造前是 AsyncTask<Void, Void, Boolean> + showProgress(..., 0)：
        // 进度类型是 Void（onProgressUpdate 永远不可能被调用），max=0 又被 Math.max(1,0)
        // 变成 1 → 一根 0/1 的永久 0% 实心条，直到卡片消失。
        showSpinProgress(title, "正在读取压缩包信息…");
        new AsyncTask<Void, ProgressUi, Boolean>() {
            @Override
            protected Boolean doInBackground(Void... voids) {
                // 覆盖必须先删干净再解：目录合并会新旧混写；递归删除大目录也不能放 UI 线程，
                // 删不掉就按解压失败处理，不能带着旧内容继续解
                if (overwrite && !deleteOverwriteTarget(archive, destRoot)) return false;
                final ProgressSink sink = newSink("解压", title, snapshot -> publishProgress(snapshot));
                // 只读归档元数据（不解压数据），拿不到就退化成转圈
                sink.setTotalBytes(archiveTotalBytes(archive));
                try {
                    if (".zip.".equals(splitPrefixOf(archive.getName()))) {
                        unzipZipSplit(archive, destRoot, sink);
                    } else if (archive.getName().toLowerCase(Locale.ROOT).endsWith(".zip")) {
                        unzipZip(archive, destRoot, sink);
                    } else {
                        unzip7z(archive, destRoot, sink);
                    }
                    sink.finish();
                    return true;
                } catch (Throwable t) {
                    return false;
                }
            }

            @Override
            protected void onProgressUpdate(ProgressUi... values) {
                ui.setProgress(values[0]);
            }

            @Override
            protected void onPostExecute(Boolean ok) {
                hideProgress();
                if (ok) {
                    Toast.makeText(MainActivity.this, "已解压到 " + destRoot.getName(), Toast.LENGTH_SHORT).show();
                    refreshFiles();
                } else {
                    Toast.makeText(MainActivity.this, "解压失败", Toast.LENGTH_SHORT).show();
                }
                exitSelectionMode();
            }
        }.execute();
    }

    /**
     * 覆盖模式解压前清理同名目标（后台线程）。
     * <p>目标若包含压缩包自身（例如把 B 目录里的 a.zip 解压覆盖到 B），先删会把压缩包一起删掉，
     * 直接按失败处理，避免原目录被毁却什么也解不出来；删除抛异常同样按失败处理。</p>
     */
    private static boolean deleteOverwriteTarget(File archive, File destRoot) {
        try {
            String archivePath = archive.getCanonicalPath();
            String targetPath = destRoot.getCanonicalPath();
            if (archivePath.equals(targetPath) || archivePath.startsWith(targetPath + File.separator)) {
                return false;
            }
            return PasteOps.deleteRecursive(destRoot, null);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 归档解压后的总字节数（只遍历条目元数据，不读数据）。
     * 任一条目尺寸未知（返回 -1）就整体返回 0 → 调用方退化成转圈，绝不画假条。
     */
    private static long archiveTotalBytes(File archive) {
        try {
            long sum = 0;
            if (".zip.".equals(splitPrefixOf(archive.getName()))) {
                try (org.apache.commons.compress.archivers.zip.ZipFile zf = openZipSplitFile(archive)) {
                    Enumeration<org.apache.commons.compress.archivers.zip.ZipArchiveEntry> en = zf.getEntries();
                    while (en.hasMoreElements()) {
                        long s = en.nextElement().getSize();
                        if (s < 0) return 0;
                        sum += s;
                    }
                }
            } else if (archive.getName().toLowerCase(Locale.ROOT).endsWith(".zip")) {
                try (ZipFile zf = new ZipFile(archive)) {
                    Enumeration<? extends ZipEntry> en = zf.entries();
                    while (en.hasMoreElements()) {
                        long s = en.nextElement().getSize();
                        if (s < 0) return 0;
                        sum += s;
                    }
                }
            } else {
                try (SevenZFile sz = openSevenZFile(archive)) {
                    SevenZArchiveEntry entry;
                    while ((entry = sz.getNextEntry()) != null) {
                        long s = entry.getSize();
                        if (s < 0) return 0;
                        sum += s;
                    }
                }
            }
            return sum;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void unzip7z(File archive, File destRoot, ProgressSink sink) throws IOException {
        try (SevenZFile sz = openSevenZFile(archive)) {
            SevenZArchiveEntry entry;
            byte[] buf = new byte[65536];
            while ((entry = sz.getNextEntry()) != null) {
                File target = safeTarget(destRoot, entry.getName());
                if (target == null) continue;
                if (entry.isDirectory()) {
                    target.mkdirs();
                } else {
                    File parent = target.getParentFile();
                    if (parent != null) parent.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(target)) {
                        // SevenZFile 自带 read()，不是 InputStream，不能直接 IOUtils.copy
                        int len;
                        while ((len = sz.read(buf)) > 0) {
                            fos.write(buf, 0, len);
                            if (sink != null) sink.addBytes(len);
                        }
                    }
                }
            }
        }
    }

    private static void unzipZip(File archive, File destRoot, ProgressSink sink) throws IOException {
        try (ZipFile zf = new ZipFile(archive)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            byte[] buf = new byte[65536];
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                File target = safeTarget(destRoot, e.getName());
                if (target == null) continue;
                if (e.isDirectory()) {
                    target.mkdirs();
                } else {
                    File parent = target.getParentFile();
                    if (parent != null) parent.mkdirs();
                    try (InputStream in = zf.getInputStream(e);
                         FileOutputStream fos = new FileOutputStream(target)) {
                        int len;
                        while ((len = in.read(buf)) > 0) {
                            fos.write(buf, 0, len);
                            if (sink != null) sink.addBytes(len);
                        }
                    }
                }
            }
        }
    }

    /**
     * 分卷 zip（.zip.001…）解压：把同组各卷首尾相接后交给 commons-compress 的 ZipFile。
     * （7-Zip 的 .zip.001 是普通 zip 的纯字节分卷，拼起来就是完整 zip；与 WinZip 的 z01/z02 格式不同。）
     */
    private static void unzipZipSplit(File archive, File destRoot, ProgressSink sink) throws IOException {
        try (org.apache.commons.compress.archivers.zip.ZipFile zf = openZipSplitFile(archive)) {
            Enumeration<org.apache.commons.compress.archivers.zip.ZipArchiveEntry> en = zf.getEntries();
            byte[] buf = new byte[65536];
            while (en.hasMoreElements()) {
                org.apache.commons.compress.archivers.zip.ZipArchiveEntry e = en.nextElement();
                File target = safeTarget(destRoot, e.getName());
                if (target == null) continue;
                if (e.isDirectory()) {
                    target.mkdirs();
                } else {
                    File parent = target.getParentFile();
                    if (parent != null) parent.mkdirs();
                    try (InputStream in = zf.getInputStream(e);
                         FileOutputStream fos = new FileOutputStream(target)) {
                        int len;
                        while ((len = in.read(buf)) > 0) {
                            fos.write(buf, 0, len);
                            if (sink != null) sink.addBytes(len);
                        }
                    }
                }
            }
        }
    }

    /** 防 zip-slip：条目解析后必须落在 destRoot 之内，越界返回 null（跳过该条目）。 */
    private static File safeTarget(File destRoot, String entryName) throws IOException {
        File target = new File(destRoot, entryName);
        String rootPath = destRoot.getCanonicalPath();
        String targetPath = target.getCanonicalPath();
        if (!targetPath.equals(rootPath) && !targetPath.startsWith(rootPath + File.separator)) {
            return null;
        }
        return target;
    }

    private void zipAndShareSelected() {
        if (selectedFiles.isEmpty()) return;

        String dirName = currentDir != null ? currentDir.getName() : "files";
        if (dirName.isEmpty()) dirName = "files";

        File zipFile = new File(getCacheDir(), dirName + ".zip");
        int n = 1;
        while (zipFile.exists()) {
            zipFile = new File(getCacheDir(), dirName + "(" + n + ").zip");
            n++;
        }

        final File finalZip = zipFile;
        final List<File> toZip = new ArrayList<>(selectedFiles);

        showSpinProgress("压缩中", "正在统计大小…");

        new AsyncTask<Void, ProgressUi, File>() {
            @Override
            protected File doInBackground(Void... voids) {
                final ProgressSink sink = newSink("打包", "压缩中", snapshot -> publishProgress(snapshot));
                sink.setTotalItems(toZip.size());
                sink.setTotalBytes(PasteOps.scanTotalBytes(toZip, PasteOps.SCAN_BUDGET_MS,
                        SystemClock::uptimeMillis));
                try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(finalZip))) {
                    byte[] buf = new byte[8192];
                    for (File f : toZip) {
                        addToZip(zos, f, f.getName(), buf, sink);
                        sink.itemDone();
                    }
                } catch (IOException e) {
                    e.printStackTrace();
                    return null;
                } catch (Throwable t) {
                    // 同上：任何异常都要走到 onPostExecute 才能收起进度卡
                    return null;
                }
                sink.finish();
                return finalZip;
            }

            @Override
            protected void onProgressUpdate(ProgressUi... values) {
                ui.setProgress(values[0]);
            }

            @Override
            protected void onPostExecute(File result) {
                hideProgress();
                if (result != null && result.exists()) {
                    // 压缩完先弹重命名框，确认后才分享
                    promptZipShareRename(result);
                } else {
                    Toast.makeText(MainActivity.this, "压缩失败", Toast.LENGTH_SHORT).show();
                }
            }
        }.execute();
    }

    /**
     * 「压缩分享」压缩完成后：先弹重命名框（默认当前缓存包名），确认后才走系统分享。
     * 取消 = 放弃本次分享。
     */
    private void promptZipShareRename(File zip) {
        pendingShareZip = zip;
        dialogKind = DLG_ZIP_SHARE_RENAME;
        dialogNonce++;
        ui.setDialog(zipShareRenameDialog(zip, null));
    }

    /** 压缩分享的重命名框：主名/后缀两个输入框（与重命名同一套 DialogUi.Rename） */
    private DialogUi.Rename zipShareRenameDialog(File zip, String error) {
        String name = zip.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot + 1) : "";
        return new DialogUi.Rename(base, ext, error, "重命名压缩包", dialogNonce);
    }

    private void addToZip(ZipOutputStream zos, File file, String entryName, byte[] buf,
                          ProgressSink sink) throws IOException {
        if (file.isDirectory()) {
            if (!entryName.endsWith("/")) entryName += "/";
            zos.putNextEntry(new ZipEntry(entryName));
            zos.closeEntry();
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    addToZip(zos, child, entryName + child.getName(), buf, sink);
                }
            }
        } else {
            zos.putNextEntry(new ZipEntry(entryName));
            try (FileInputStream fis = new FileInputStream(file)) {
                int len;
                while ((len = fis.read(buf)) > 0) {
                    zos.write(buf, 0, len);
                    if (sink != null) sink.addBytes(len);
                }
            }
            zos.closeEntry();
        }
    }

    private void shareZip(File zipFile) {
        Uri uri;
        try {
            uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", zipFile);
        } catch (Exception e) {
            uri = Uri.fromFile(zipFile);
        }
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(intent, "分享压缩包"));
    }

    // ═══════════════ 分享 Intent（外部应用发来文件） ═══════════════

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        boolean isShare = false;
        if (Intent.ACTION_SEND.equals(action)) {
            Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (uri != null) {
                pendingShareUris = Collections.singletonList(uri);
                isShare = true;
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (uris != null) {
                pendingShareUris = new ArrayList<>(uris);
                isShare = true;
            }
        } else if (Intent.ACTION_VIEW.equals(action)) {
            // 「用其他应用打开」：文件 URI 在 data 里，按收到的文件处理
            Uri uri = intent.getData();
            String scheme = uri == null ? null : uri.getScheme();
            if (uri != null && !"http".equals(scheme) && !"https".equals(scheme)) {
                pendingShareUris = Collections.singletonList(uri);
                isShare = true;
            }
        }
        if (isShare) {
            // 这次分享已接收：立刻把 Activity 持有的 Intent 换成一个空 Intent，抹掉
            // SEND/VIEW 语义。否则同进程内 Activity 重建（转屏、切深色/字体）会重新
            // 解析同一个分享 Intent，把已保存或已取消的文件灌回 pendingShareUris，
            // 保存按钮就会莫名出现。URI 已提取到 pendingShareUris，原 Intent 不再需要；
            // 用替换引用而非改原对象内容，避免动到 task 里持久化的启动 Intent。
            setIntent(new Intent());
            // 收到分享不改变当前标签的目录：保存到哪个目录由用户在各标签间切换决定，
            // 活动标签的目录在 onCreate 里已经加载（onNewIntent 时它本来就显示着）
        }
        updateSaveButton();
    }

    private void updateSaveButton() {
        boolean show = isShareSavePending();
        ui.setShareLabel(show ? "收到 " + pendingShareUris.size() + " 个文件" : null);
    }

    /** 是否处于待保存分享文件状态（右下角「保存到此处」可见）。 */
    private boolean isShareSavePending() {
        return pendingShareUris != null && !pendingShareUris.isEmpty();
    }

    /**
     * 待保存状态下点击了列表里已有的文件：弹确认框询问是否覆盖。
     * 取消只关闭对话框，pendingShareUris 原样保留；确认后以该文件名覆盖保存。
     */
    private void confirmShareOverwrite(File target) {
        pendingDeleteTargets = null;
        dialogTargetFile = target;
        dialogKind = DLG_SHARE_OVERWRITE;
        ui.setDialog(new DialogUi.Confirm(
                "覆盖文件",
                "已存在「" + target.getName() + "」，是否覆盖？",
                "覆盖"
        ));
    }

    /**
     * 确认覆盖已有文件后的保存入口：
     *  - 第 1 个待保存文件直接使用被点已有文件的名字覆盖，不再弹命名/冲突确认；
     *  - 多文件分享的其余文件仍逐个走现有命名确认流程（名字与 URI 一一对应，不丢文件）；
     *  - 全部就绪后交给 saveShareFiles，沿用现有进度卡与完成 Toast。
     */
    private void startShareOverwriteSave(File target) {
        if (!isShareSavePending() || savingShare || target == null) return;
        if (currentDir == null || !currentDir.exists()) {
            Toast.makeText(this, "目录不存在", Toast.LENGTH_SHORT).show();
            return;
        }
        if (target.isDirectory()) {
            Toast.makeText(this, "同名位置是文件夹，无法覆盖", Toast.LENGTH_SHORT).show();
            return;
        }
        shareNameUris = new ArrayList<>(pendingShareUris);
        shareNameConfirmed = new ArrayList<>();
        shareNameDir = currentDir;
        // 第 1 个文件已由用户确认：名字固定为被点已有文件的名字
        shareNameConfirmed.add(target.getName());
        shareNameIndex = 1;
        ui.setDialog(null);
        dialogKind = DLG_NONE;
        if (shareNameIndex >= shareNameUris.size()) {
            // 单文件：与正常保存走同一出口
            List<Uri> uris = new ArrayList<>(shareNameUris);
            List<String> names = new ArrayList<>(shareNameConfirmed);
            File dir = shareNameDir;
            resetShareNameState();
            saveShareFiles(uris, names, dir);
        } else {
            // 多文件：第 2..N 个仍逐个弹现有命名确认框，标题序号从 2/N 开始
            showNextShareNameDialog();
        }
    }

    private void savePendingFiles() {
        if (pendingShareUris == null || pendingShareUris.isEmpty()) return;
        if (currentDir == null || !currentDir.exists()) {
            Toast.makeText(this, "目录不存在", Toast.LENGTH_SHORT).show();
            return;
        }
        if (savingShare) return;
        // 保存前逐个确认文件名：默认填来源文件名，用户可直接确定或改后再定
        startShareNameConfirmation();
    }

    /** 进入命名确认：对本次收到的文件逐个弹输入框（沿用新建文件夹/重命名那套玻璃对话框）。 */
    private void startShareNameConfirmation() {
        shareNameUris = new ArrayList<>(pendingShareUris);
        shareNameConfirmed = new ArrayList<>();
        shareNameIndex = 0;
        shareNameDir = currentDir;
        showNextShareNameDialog();
    }

    /** 弹当前这个文件的命名框：标题带序号，默认名取来源文件名（主名/后缀分两个框）。 */
    private void showNextShareNameDialog() {
        if (shareNameUris == null || shareNameIndex >= shareNameUris.size()) return;
        Uri uri = shareNameUris.get(shareNameIndex);
        String name = getFileName(uri);
        if (name == null || name.trim().isEmpty()) {
            name = "file_" + System.currentTimeMillis();
        }
        shareNameCurrentDefault = name;
        shareNameCurrentTitle = "文件命名（" + (shareNameIndex + 1) + "/" + shareNameUris.size() + "）";
        dialogKind = DLG_SHARE_NAME;
        pendingDeleteTargets = null;
        // 每个文件都是一次「新打开」：nonce 自增，输入框回到该文件的默认名
        // （否则同名标题 + 同名默认名会让上次改过的字残留）
        dialogNonce++;
        ui.setDialog(shareNameDialog(shareNameCurrentDefault, null));
    }

    /**
     * 外部文件命名对话框：与重命名同一套 DialogUi.Rename（主名/后缀两个输入框），
     * 默认名按 splitFileName 拆好填进去，标题用当前带序号的文件命名标题。
     * 校验失败回填时沿用当前 nonce（用户已改的字保留）。
     */
    private DialogUi.Rename shareNameDialog(String defaultName, String error) {
        String[] parts = splitFileName(defaultName);
        String heading = shareNameCurrentTitle != null ? shareNameCurrentTitle : "文件命名";
        return new DialogUi.Rename(parts[0], parts[1], error, heading, dialogNonce);
    }

    private void resetShareNameState() {
        shareNameUris = null;
        shareNameConfirmed = null;
        shareNameIndex = 0;
        shareNameDir = null;
        shareNameCurrentTitle = null;
        shareNameCurrentDefault = null;
    }

    /** 当前文件的名字已确定：推进到下一个文件，全部确认完就开始落盘保存。 */
    private void advanceShareName() {
        shareNameIndex++;
        if (shareNameUris != null && shareNameIndex < shareNameUris.size()) {
            showNextShareNameDialog();
        } else {
            List<Uri> uris = new ArrayList<>(shareNameUris);
            List<String> names = new ArrayList<>(shareNameConfirmed);
            File dir = shareNameDir;
            resetShareNameState();
            ui.setDialog(null);
            dialogKind = DLG_NONE;
            saveShareFiles(uris, names, dir);
        }
    }

    /**
     * 名称冲突：弹对话框让用户选择覆盖原文件，或保留两者（新文件自动加序号）。
     * 选项文字用书面通用表述。分享保存与重命名共用这一套对话框。
     */
    private void showNameConflict(int kind, String name) {
        conflictKind = kind;
        conflictName = name;
        dialogKind = kind;
        ui.setDialog(new DialogUi.Conflict(
                "名称已存在",
                "目标位置已存在名为「" + name + "」的文件，请选择处理方式。",
                "覆盖原文件",
                "全部保留"
        ));
    }

    /** 分享保存时的重名：进入冲突选择。 */
    private void showShareNameConflict(String name) {
        showNameConflict(DLG_SHARE_CONFLICT, name);
    }

    /** 重命名时的重名：进入冲突选择，记住原文件以便落刀。 */
    private void showRenameConflict(File file, String name) {
        dialogTargetFile = file;
        showNameConflict(DLG_RENAME_CONFLICT, name);
    }

    /**
     * 冲突选择结果落地。覆盖＝沿用原名（写入直接覆盖 / 先删旧文件再改名）；
     * 保留两者＝自动生成不重名的新名称。
     */
    private void resolveNameConflict(String choice) {
        String name = conflictName;
        int kind = conflictKind;
        conflictName = null;
        conflictKind = DLG_NONE;
        ui.setDialog(null);
        dialogKind = DLG_NONE;
        if (name == null) {
            if (kind == DLG_SHARE_CONFLICT) showNextShareNameDialog();
            return;
        }
        boolean overwrite = DialogUi.Conflict.CHOICE_OVERWRITE.equals(choice);

        if (kind == DLG_RENAME_CONFLICT) {
            File file = dialogTargetFile;
            dialogTargetFile = null;
            if (file == null || currentDir == null) {
                exitSelectionMode();
                return;
            }
            String finalName = overwrite ? name : makeUniqueName(name, currentDir);
            File target = new File(currentDir, finalName);
            if (overwrite && target.exists() && !target.delete()) {
                ui.setDialog(renameDialog(file, "无法覆盖原文件（不可写）"));
                dialogKind = DLG_RENAME;
                return;
            }
            doRename(file, target);
            return;
        }

        // 分享保存：把最终名称记进本批次清单，继续下一个文件
        String finalName = overwrite ? name : makeUniqueName(name, shareNameDir);
        if (shareNameConfirmed == null) shareNameConfirmed = new ArrayList<>();
        shareNameConfirmed.add(finalName);
        advanceShareName();
    }

    /**
     * 生成不冲突的名称：主名后加序号「(1)」「(2)」…，后缀保持在末尾。
     * 同时检查磁盘上的同名文件和本批次已确认的名字。
     */
    private String makeUniqueName(String name, File dir) {
        String[] parts = splitFileName(name);
        String base = parts[0];
        String ext = parts[1];
        int n = 1;
        while (true) {
            String candidate = base + "(" + n + ")" + (ext.isEmpty() ? "" : "." + ext);
            boolean clash = (dir != null && new File(dir, candidate).exists())
                    || (shareNameConfirmed != null && shareNameConfirmed.contains(candidate));
            if (!clash) return candidate;
            n++;
        }
    }

    /** 执行改名；失败时回到命名框提示（沿用 Rename 对话框，保住用户输入的名字）。 */
    private void doRename(File file, File target) {
        if (file.renameTo(target)) {
            ui.setDialog(null);
            dialogKind = DLG_NONE;
            dialogTargetFile = null;
            Toast.makeText(this, "已重命名", Toast.LENGTH_SHORT).show();
            exitSelectionMode();
            refreshFiles();
        } else {
            ui.setDialog(renameDialog(file, "重命名失败（目标不可写或跨分区）"));
            dialogKind = DLG_RENAME;
        }
    }

    /** 按用户确认过的名字保存（重名已在确认阶段拦下，不再自动改名）。 */
    private void saveShareFiles(final List<Uri> uris, final List<String> names, final File dir) {
        if (uris == null || uris.isEmpty() || dir == null) return;
        if (savingShare) return;
        savingShare = true;
        prefs.edit().putString(KEY_CURRENT_PATH, dir.getAbsolutePath()).apply();

        final int total = uris.size();
        pendingShareUris = null;
        updateSaveButton();
        final String title = "正在保存…";
        showSpinProgress(title, "共 " + total + " 个文件，请稍候…");

        // 改造前这段拷贝是在主线程同步跑的（只靠 200ms postDelayed 抢一帧把卡片画出来），
        // 大文件会把主线程占满，转圈直接停帧——用户看到的就是「卡住不动」。
        // 现在整体搬进 AsyncTask，进度按字节走。
        new AsyncTask<Void, ProgressUi, int[]>() {
            @Override
            protected int[] doInBackground(Void... voids) {
                final ProgressSink sink = newSink("保存", title, snapshot -> publishProgress(snapshot));
                sink.setTotalItems(total);
                long totalBytes = 0L;
                for (Uri u : uris) {
                    long n = sizeOfUri(u);
                    if (n < 0L) {
                        totalBytes = 0L;      // 任一未知 → 整体按未知处理（转圈）
                        break;
                    }
                    totalBytes += n;
                }
                sink.setTotalBytes(totalBytes);

                int ok = 0, fail = 0;
                try {
                    for (int i = 0; i < total; i++) {
                        try {
                            File target = new File(dir, names.get(i));
                            // 不能强转 FileInputStream：content:// 拿到的是 AutoCloseInputStream
                            try (InputStream in = getContentResolver().openInputStream(uris.get(i));
                                 FileOutputStream out = new FileOutputStream(target)) {
                                byte[] buf = new byte[8192];
                                int c;
                                while ((c = in.read(buf)) > 0) {
                                    out.write(buf, 0, c);
                                    sink.addBytes(c);
                                }
                            }
                            ok++;
                        } catch (Exception e) {
                            fail++;
                        }
                        sink.itemDone();
                    }
                } catch (Throwable t) {
                    // 兜底：未捕获异常会让进度卡永久停在屏幕上
                }
                sink.finish();
                return new int[]{ok, fail};
            }

            @Override
            protected void onProgressUpdate(ProgressUi... values) {
                ui.setProgress(values[0]);
            }

            @Override
            protected void onPostExecute(int[] result) {
                savingShare = false;
                hideProgress();
                Toast.makeText(MainActivity.this,
                        "保存完成：成功" + result[0] + "，失败" + result[1], Toast.LENGTH_SHORT).show();
                refreshFiles();
            }
        }.execute();
    }

    /** 查 content:// 的 SIZE；查不到返回 -1（调用方据此退化成转圈）。 */
    private long sizeOfUri(Uri uri) {
        try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx);
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

    private String getFileName(Uri uri) {
        // file:// 的 URI 查不了 ContentResolver，直接从路径取名
        if ("file".equals(uri.getScheme())) {
            String path = uri.getPath();
            if (path != null) {
                String name = new File(path).getName();
                if (!name.isEmpty()) return name;
            }
        }
        try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    // ═══════════════ 上传到远程（本地选中文件 → 远程连接起始目录） ═══════════════

    private static String protocolLabel(String protocol) {
        if (RemoteConn.PROTO_SFTP.equals(protocol)) return "SFTP";
        if (RemoteConn.PROTO_WEBDAV.equals(protocol)) return "WebDAV";
        return "FTP";
    }

    /** 本地上下文菜单「上传到远程…」：没连接提示去新建，否则列出连接供选择。 */
    private void startRemoteUpload() {
        final List<File> files = new ArrayList<>(selectedFiles);
        if (files.isEmpty()) return;
        for (File f : files) {
            if (f.isDirectory()) {
                Toast.makeText(this, "暂不支持上传文件夹，请选择文件", Toast.LENGTH_SHORT).show();
                return;
            }
        }
        List<RemoteConn> conns = RemoteStore.load(this);
        if (conns.isEmpty()) {
            dialogKind = DLG_REMOTE_GO_CREATE;
            ui.setDialog(new DialogUi.Confirm("上传到远程", "还没有远程连接，是否现在去新建？", "去新建"));
            return;
        }
        List<RemoteChoice> choices = new ArrayList<>();
        for (RemoteConn c : conns) {
            choices.add(new RemoteChoice(c.id, c.displayName(),
                    protocolLabel(c.protocol) + " · " + c.host + ":" + c.port));
        }
        ui.setDialog(new DialogUi.RemoteChooser(choices));
    }

    /** 串行上传选中的本地文件到连接的起始路径 conn.path；进度走现有进度卡，完成后 toast。 */
    private void startRemoteUploadTask(final RemoteConn conn, final List<File> files) {
        final String connName = conn.displayName();
        final int count = files.size();
        long totalBytes = 0;
        for (File f : files) totalBytes += Math.max(0L, f.length());
        final long grandTotal = totalBytes;
        final String title = "正在上传…";
        new AsyncTask<Void, ProgressUi, String[]>() {
            @Override
            protected void onPreExecute() {
                ui.setProgress(new ProgressUi(title, connName + " · 准备中…", 0, 1000, true));
            }

            private ProgressUi snap(String message, long done) {
                if (grandTotal <= 0) {
                    return new ProgressUi(title, message, 0, 1000, true);
                }
                int permille = (int) Math.max(0, Math.min(1000, done * 1000 / grandTotal));
                return new ProgressUi(title, message, permille, 1000, false);
            }

            @Override
            protected String[] doInBackground(Void... voids) {
                RemoteFs fs = null;
                long base = 0;
                try {
                    fs = RemoteFsFactory.open(conn);
                    for (int i = 0; i < count; i++) {
                        final File f = files.get(i);
                        final String name = f.getName();
                        final String message = connName + " · " + (i + 1) + "/" + count + "  " + name;
                        final long baseBytes = base;
                        final long fileSize = Math.max(0L, f.length());
                        publishProgress(snap(message, baseBytes));
                        final String remotePath = RemotePath.join(RemotePath.normalize(conn.path), name);
                        final long[] lastBytes = {-1};
                        fs.upload(f, remotePath, (done, total) -> {
                            long d = Math.max(0L, done);
                            if (lastBytes[0] < 0 || d - lastBytes[0] >= 32768 || d >= fileSize) {
                                lastBytes[0] = d;
                                publishProgress(snap(message, baseBytes + d));
                            }
                        });
                        base += fileSize;
                        publishProgress(snap(message, base));
                    }
                    return new String[]{null, String.valueOf(count)};
                } catch (RemoteException e) {
                    return new String[]{e.getMessage() == null ? "上传失败" : e.getMessage(), String.valueOf(count)};
                } catch (Throwable t) {
                    return new String[]{"上传失败", String.valueOf(count)};
                } finally {
                    if (fs != null) fs.close();
                }
            }

            @Override
            protected void onProgressUpdate(ProgressUi... values) {
                if (values != null && values.length > 0) ui.setProgress(values[0]);
            }

            @Override
            protected void onPostExecute(String[] result) {
                hideProgress();
                if (result != null && result[0] == null) {
                    Toast.makeText(MainActivity.this,
                            "已上传 " + result[1] + " 个文件到「" + connName + "」", Toast.LENGTH_SHORT).show();
                } else {
                    String msg = result != null && result[0] != null ? result[0] : "上传失败";
                    Toast.makeText(MainActivity.this, "上传失败：" + msg, Toast.LENGTH_LONG).show();
                }
            }
        }.execute();
    }

    // ═══════════════ 进度卡 ═══════════════

    /**
     * 建一个绑定到 AsyncTask 进度通道的进度源。
     *
     * <p>必须在 AsyncTask 子类的 doInBackground 里调用（{@code publishProgress} 是受保护的），
     * 节流在 ProgressSink 内部完成，这里不做二次判断。
     */
    private static ProgressSink newSink(String verb, String title,
                                        java.util.function.Consumer<ProgressUi> emitter) {
        return new ProgressSink(verb, SystemClock::uptimeMillis,
                (permille, message, indeterminate) -> emitter.accept(
                        new ProgressUi(title, message, permille, ProgressSink.SCALE, indeterminate)));
    }

    /**
     * 不确定进度（转圈）：总量还没算出来、或压根算不出来时用。
     *
     * <p>这是「宁可不给百分比，也不画一根永远 0% 的假条」的入口——
     * 改造前解压就是 showProgress(..., 0) 被 Math.max(1,0) 变成 0/1 的死条。
     */
    private void showSpinProgress(String title, String message) {
        ui.setProgress(new ProgressUi(title, message, 0, 1, true));
    }

    private void hideProgress() {
        ui.setProgress(null);
    }

    // ═══════════════ 工具 ═══════════════

    private Rect rectOf(View v) {
        int[] loc = new int[2];
        v.getLocationInWindow(loc);
        return new Rect(loc[0], loc[1], loc[0] + v.getWidth(), loc[1] + v.getHeight());
    }
}
