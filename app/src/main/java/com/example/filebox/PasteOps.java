package com.example.filebox;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 纯 java.io 的文件操作集合：复制 / 递归删除 / 冲突扫描 / 唯一命名 / 单条粘贴。
 *
 * <p>为什么单独成类：这些逻辑原本散在 MainActivity 里且从不可测。抽出来后
 * 不依赖任何 Android API，可以直接跑 {@code :app:testDebugUnitTest}（见 PasteOpsTest），
 * 「覆盖 vs 保留两者」的语义才有回归网。
 *
 * <p>业务分层不变：这里只做文件系统动作，不碰 UI 状态；MainActivity 负责把结果翻译成
 * 对话框 / 进度卡 / Toast。
 */
public final class PasteOps {

    /** 预扫描预算：超时就承认「量级未知」，降级为条目进度 / 转圈，不为统计拖长启动。 */
    public static final long SCAN_BUDGET_MS = 750L;

    private PasteOps() {
    }

    /**
     * 粘贴冲突预扫描：返回目标目录下与来源同名的项（排除「来源自身」）。
     *
     * <p>口径刻意与执行侧一致（同样用 {@link File#exists()} 判定），大小写敏感性交给
     * 文件系统，避免自造规则在 FAT/exFAT 外置卡上误判。
     *
     * <p>排除来源自身是为了「原地粘贴」：把 /A/x.txt 粘到 /A 时目标就是源文件本身，
     * 不该拿它去问用户要不要「覆盖」——真按覆盖删掉，源文件就没了。
     */
    public static List<File> findConflicts(File targetDir, List<File> sources) {
        List<File> conflicts = new ArrayList<>();
        if (targetDir == null || sources == null) return conflicts;
        Set<String> seen = new HashSet<>();
        for (File src : sources) {
            if (src == null) continue;
            File dest = new File(targetDir, src.getName());
            if (!dest.exists()) continue;
            if (isSameEntry(src, dest)) continue;
            // 两个不同目录的同名来源只应让用户决策一次
            if (seen.add(dest.getAbsolutePath())) conflicts.add(dest);
        }
        return conflicts;
    }

    /** 两个 File 是否指向同一项（优先规范路径，失败退回绝对路径）。 */
    public static boolean isSameEntry(File a, File b) {
        if (a == null || b == null) return false;
        try {
            return a.getCanonicalPath().equals(b.getCanonicalPath());
        } catch (IOException e) {
            return a.getAbsolutePath().equals(b.getAbsolutePath());
        }
    }

    /**
     * 生成不冲突的名称：主名后加序号「(1)」「(2)」…，后缀保持在末尾。
     *
     * <p>目录不拆后缀：改造前 getUniqueFile 对目录名也按最后一个点切开，
     * 「my.dir」会变成「my(1).dir」，纯属误伤。
     */
    public static File uniqueFile(File dir, String name, boolean isDirectory) {
        File file = new File(dir, name);
        if (!file.exists()) return file;
        String baseName = name;
        String ext = "";
        if (!isDirectory) {
            int dotIdx = name.lastIndexOf('.');
            // 前导点（.gitignore）视为无后缀
            if (dotIdx > 0) {
                baseName = name.substring(0, dotIdx);
                ext = name.substring(dotIdx);
            }
        }
        int n = 1;
        while (file.exists()) {
            file = new File(dir, baseName + "(" + n + ")" + ext);
            n++;
        }
        return file;
    }

    /**
     * 递归复制。目录是「合并」语义（目标目录已存在时往里写），
     * 因此「覆盖」一个同名目录必须先 {@link #deleteRecursive} 掉它，
     * 否则新内容会和旧文件混在一起 —— 这是加「覆盖」按钮最容易漏掉的一处。
     *
     * @param sink 可为 null（覆盖前删旧内容、移动收尾删除来源时都不该计入进度）
     */
    public static void copyFile(File src, File dest, ProgressSink sink) throws IOException {
        if (src.isDirectory()) {
            if (!dest.exists() && !dest.mkdirs() && !dest.isDirectory()) {
                throw new IOException("创建目录失败：" + dest.getAbsolutePath());
            }
            File[] children = src.listFiles();
            if (children != null) {
                for (File child : children) {
                    copyFile(child, new File(dest, child.getName()), sink);
                }
            }
            return;
        }
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[8192];
            int c;
            while ((c = in.read(buf)) > 0) {
                out.write(buf, 0, c);
                // ★ 进度能动的唯一数据源：改造前这里只有 write，一条进度都不会上报
                if (sink != null) sink.addBytes(c);
            }
        }
    }

    /**
     * 递归删除。任一子项失败即整体失败，避免「删了一半」却报成功。
     *
     * @param sink 可为 null（只关心数据、不关心进度时用）
     */
    public static boolean deleteRecursive(File f, ProgressSink sink) {
        if (f == null || !f.exists()) return true;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    if (!deleteRecursive(c, sink)) return false;
                }
            }
        }
        long len = f.isFile() ? f.length() : 0L;
        boolean ok = f.delete();
        if (ok && sink != null) sink.addBytes(len);
        return ok;
    }

    /**
     * 单条目字节数：文件直接 length()，目录递归求和。
     *
     * @param clock 可为 null（此时不做预算判断）；超过 deadline 返回 -1 表示「放弃统计」
     */
    public static long sizeOf(File f, long deadlineMs, ProgressSink.Clock clock) {
        if (f == null) return 0L;
        if (clock != null && clock.nowMs() > deadlineMs) return -1L;
        if (f.isFile()) return f.length();
        File[] children = f.listFiles();
        if (children == null) return 0L;   // 不可读目录：少算，不崩
        long sum = 0L;
        for (File c : children) {
            long n = sizeOf(c, deadlineMs, clock);
            if (n < 0L) return -1L;
            sum += n;
        }
        return sum;
    }

    /**
     * 预扫描总字节；超预算或遇到不可统计的项返回 0（= 未知 → 调用方降级为条目进度/转圈）。
     */
    public static long scanTotalBytes(List<File> roots, long budgetMs, ProgressSink.Clock clock) {
        if (roots == null || roots.isEmpty()) return 0L;
        long deadline = clock == null ? Long.MAX_VALUE : clock.nowMs() + budgetMs;
        long sum = 0L;
        for (File r : roots) {
            long n = sizeOf(r, deadline, clock);
            if (n < 0L) return 0L;
            sum += n;
        }
        return sum;
    }

    /**
     * 粘贴单个条目（复制或移动），返回最终落点。
     *
     * <p>三条防御都在这里，缺一条就是数据丢失：
     * <ol>
     *   <li>自粘贴（目标就是源本身）→ 覆盖无意义，强制降级为「保留两者」，否则会先删掉源再拷贝；</li>
     *   <li>批内重名（两个不同目录的同名来源落在同一目标）→ 覆盖会删掉刚写好的那份，同样降级；</li>
     *   <li>覆盖同名目录 → 必须递归删干净再写，否则就是新旧混写。</li>
     * </ol>
     *
     * @param written 本批次已落盘的绝对路径集合（可为 null）
     * @param sink    进度出口（可为 null）
     * @throws IOException 单项失败，由调用方计入 fail 并继续下一项
     */
    public static File pasteOne(File src, File targetDir, boolean move, boolean overwrite,
                                Set<String> written, ProgressSink sink) throws IOException {
        if (src == null || targetDir == null) throw new IOException("参数为空");
        if (!src.exists()) throw new IOException("来源不存在：" + src.getName());

        File dest = new File(targetDir, src.getName());
        if (dest.exists()) {
            boolean sameAsSource = isSameEntry(src, dest);
            boolean batchDup = written != null && written.contains(dest.getAbsolutePath());
            if (overwrite && !sameAsSource && !batchDup) {
                // 删旧内容不计入进度：分母只统计了源字节，分子再混进被删目标会让条子提前满格
                if (!deleteRecursive(dest, null)) {
                    throw new IOException("无法覆盖：" + dest.getName());
                }
            } else {
                dest = uniqueFile(targetDir, src.getName(), src.isDirectory());
            }
        }

        if (move) {
            if (src.renameTo(dest)) {
                // 同盘改名是元数据操作，一个字节都没「读过」，但进度得跟上
                if (sink != null) sink.addBytes(sizeOf(dest, Long.MAX_VALUE, null));
            } else {
                // 跨文件系统（EXDEV）：先复制再删源
                copyFile(src, dest, sink);
                if (!deleteRecursive(src, null)) {
                    throw new IOException("来源删除失败：" + src.getName());
                }
            }
        } else {
            copyFile(src, dest, sink);
        }

        if (written != null) written.add(dest.getAbsolutePath());
        return dest;
    }
}
