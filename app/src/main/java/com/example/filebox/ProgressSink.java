package com.example.filebox;

import java.util.Locale;

/**
 * 文件任务的统一进度模型：字节级 + 跨文件累计 + 节流。
 *
 * <p>为什么存在：改造前所有进度都只按「顶层条目」计数（复制 1 个 2GB 文件 = 0% 卡到结束），
 * 压缩/解压两条链路甚至一次进度回调都没有。这里把「已处理字节」变成唯一数据源，
 * 由叶子 IO 函数（{@link PasteOps#copyFile} 等）逐缓冲区喂进来。
 *
 * <p>为什么是千分比：{@code ProgressUi.progress / max} 都是 {@code int}
 * （见 ui/FileBoxUiState.kt:162-163），直接用字节数当分母会在 >2GB 时溢出。
 *
 * <p>为什么必须节流：1GB 文件 = 13 万次 8KB 读，每读取一次就 {@code publishProgress}
 * 会把主线程 MessageQueue 打爆，反而更卡。这里按「≥50ms 或 ≥1%」合并投递。
 *
 * <p>线程约定：{@code addBytes / itemDone / finish} 只在后台 IO 线程调用；
 * 跨线程投递由 {@link Listener} 的实现方负责（MainActivity 里转成 AsyncTask.publishProgress）。
 *
 * <p>零 Android 依赖（时钟可注入）→ 可直接 JVM 单测，见 ProgressSinkTest。
 */
public final class ProgressSink {

    /** 进度刻度：1000‰ = 100%。 */
    public static final int SCALE = 1000;

    /** 合并投递的最小时间间隔（毫秒）：≤ 20 次/秒。 */
    public static final long MIN_EMIT_INTERVAL_MS = 50L;

    /** 触发投递的最小进度增量（‰）：≥ 1%。 */
    public static final int MIN_EMIT_DELTA_PERMILLE = 10;

    /** 进度回调。实现方负责切线程。 */
    public interface Listener {
        void onProgress(int permille, String message, boolean indeterminate);
    }

    /** 注入时钟：生产用 SystemClock::uptimeMillis，单测可快进。 */
    public interface Clock {
        long nowMs();
    }

    private final String verb;      // "复制" / "移动" / "删除" / "压缩" / "解压" / "保存"
    private final Clock clock;
    private final Listener out;

    private long totalBytes;        // 0 = 未知
    private int totalItems;         // 0 = 未知
    private long doneBytes;
    private int doneItems;

    private long lastEmitAt = -1L;
    private int lastPermille = -1;
    private boolean lastIndeterminate;

    public ProgressSink(String verb, Clock clock, Listener out) {
        this.verb = verb == null ? "" : verb;
        this.clock = clock;
        this.out = out;
    }

    /** 总量扫描完成（或拿不到）后调用；传 0 表示未知，会自动降级。 */
    public void setTotalBytes(long total) {
        this.totalBytes = Math.max(0L, total);
        maybeEmit(false);
    }

    /** 条目总数；0 表示未知。 */
    public void setTotalItems(int total) {
        this.totalItems = Math.max(0, total);
        maybeEmit(false);
    }

    public long getTotalBytes() {
        return totalBytes;
    }

    public int getTotalItems() {
        return totalItems;
    }

    public long getDoneBytes() {
        return doneBytes;
    }

    public int getDoneItems() {
        return doneItems;
    }

    /** 每读/写一个缓冲区调一次；节流由这里负责。 */
    public void addBytes(long n) {
        if (n <= 0) return;
        doneBytes += n;
        maybeEmit(false);
    }

    /** 一个顶层条目完成（目录也算一个）。 */
    public void itemDone() {
        doneItems++;
        maybeEmit(false);
    }

    /** 任务正常结束：强制推到满格，保证收起卡片之前 UI 到过 100%。 */
    public void finish() {
        if (totalBytes > 0) doneBytes = Math.max(doneBytes, totalBytes);
        if (totalItems > 0) doneItems = Math.max(doneItems, totalItems);
        maybeEmit(true);
    }

    /**
     * 总量完全未知 → 画转圈。
     * 这是「宁可不给百分比，也不画一根永远 0% 的假条」的落点：
     * 改造前解压就是 {@code showProgress(..., 0)} 被 Math.max(1,0) 变成 0/1 的死条。
     */
    public boolean isIndeterminate() {
        return totalBytes <= 0 && totalItems <= 0;
    }

    /** 当前进度（‰）。 */
    public int permille() {
        // 注意：不能写成 doneBytes * SCALE / totalBytes —— 超大盘（Long 量级）会先溢出再除。
        // 用 double 算比例：53 位尾数对百分比来说绰绰有余。
        if (totalBytes > 0) {
            if (doneBytes >= totalBytes) return SCALE;
            return clamp((int) Math.round((double) doneBytes * SCALE / totalBytes));
        }
        if (totalItems > 0) {
            if (doneItems >= totalItems) return SCALE;
            return clamp((int) Math.round((double) doneItems * SCALE / totalItems));
        }
        return 0;
    }

    /** 当前文案，如「复制中 1.2 MB / 3.0 MB · 3/5 项」。 */
    public String message() {
        if (isIndeterminate()) return verb + "中…";
        if (totalBytes > 0) {
            String s = verb + "中 " + formatBytes(doneBytes) + " / " + formatBytes(totalBytes);
            if (totalItems > 0) {
                s += " · " + Math.min(doneItems, totalItems) + "/" + totalItems + " 项";
            }
            return s;
        }
        return verb + "中 " + Math.min(doneItems, totalItems) + "/" + totalItems + " 项";
    }

    private static int clamp(int p) {
        return Math.max(0, Math.min(SCALE, p));
    }

    /** 节流：force（收尾）或 距上次 ≥50ms 或 进度涨 ≥10‰ 才投递。 */
    private void maybeEmit(boolean force) {
        if (out == null) return;
        int p = permille();
        boolean ind = isIndeterminate();
        if (!force) {
            // 值没变就不必吵醒主线程（进度不变、形态也不变）
            if (p == lastPermille && ind == lastIndeterminate) return;
            long now = clock == null ? 0L : clock.nowMs();
            boolean byTime = lastEmitAt < 0 || now - lastEmitAt >= MIN_EMIT_INTERVAL_MS;
            boolean byDelta = p - lastPermille >= MIN_EMIT_DELTA_PERMILLE;
            if (!byTime && !byDelta) return;
        }
        lastPermille = p;
        lastIndeterminate = ind;
        lastEmitAt = clock == null ? 0L : clock.nowMs();
        out.onProgress(p, message(), ind);
    }

    /** 人类可读体积。 */
    public static String formatBytes(long b) {
        if (b < 1024L) return b + " B";
        if (b < 1048576L) return String.format(Locale.ROOT, "%.1f KB", b / 1024.0);
        if (b < 1073741824L) return String.format(Locale.ROOT, "%.1f MB", b / 1048576.0);
        return String.format(Locale.ROOT, "%.2f GB", b / 1073741824.0);
    }
}
