package com.example.filebox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * ProgressSink 单测：这是「进度条能不能动」的唯一数据源。
 *
 * <p>反证要点：这里断言的是「复制过程中会产生多个中间进度」。
 * 改造前实现只在顶层条目之间报一次（单文件 = 只有 0 和 100），
 * 用同样的数据喂给旧实现，{@link #byteProgressIsMonotonicAndEndsAtFull()} 之类的用例
 * 会因为「只有一次 0‰ 的初始 emit」而失败。
 */
public class ProgressSinkTest {

    /** 手动推进的假时钟（生产用 SystemClock::uptimeMillis）。 */
    private static final class FakeClock implements ProgressSink.Clock {
        private long now;

        @Override
        public long nowMs() {
            return now;
        }

        void advance(long ms) {
            now += ms;
        }
    }

    /** 记录每一次回调（含发生时刻，用来验证节流）。 */
    private static final class Recorder implements ProgressSink.Listener {
        final FakeClock clock;
        final List<Integer> permilles = new ArrayList<>();
        final List<Long> times = new ArrayList<>();
        final List<Boolean> indeterminates = new ArrayList<>();
        final List<String> messages = new ArrayList<>();

        Recorder(FakeClock clock) {
            this.clock = clock;
        }

        @Override
        public void onProgress(int permille, String message, boolean indeterminate) {
            permilles.add(permille);
            times.add(clock.nowMs());
            indeterminates.add(indeterminate);
            messages.add(message);
        }

        void reset() {
            permilles.clear();
            times.clear();
            indeterminates.clear();
            messages.clear();
        }

        int last() {
            return permilles.get(permilles.size() - 1);
        }
    }

    @Test
    public void byteProgressIsMonotonicAndEndsAtFull() {
        FakeClock clock = new FakeClock();
        Recorder rec = new Recorder(clock);
        ProgressSink sink = new ProgressSink("复制", clock, rec);

        sink.setTotalBytes(1000L);
        rec.reset();

        for (int i = 0; i < 1000; i++) {
            clock.advance(1);
            sink.addBytes(1);
        }
        sink.finish();

        assertFalse("一次中间进度都没有 = 进度条不会动", rec.permilles.isEmpty());
        assertTrue("中间进度太少，条子基本是假的: " + rec.permilles.size(), rec.permilles.size() >= 10);

        int prev = -1;
        for (int p : rec.permilles) {
            assertTrue("进度不允许倒退: " + p + " after " + prev, p >= prev);
            assertTrue("越界: " + p, p >= 0 && p <= ProgressSink.SCALE);
            prev = p;
        }
        assertEquals("收尾必须满格", ProgressSink.SCALE, rec.last());
    }

    @Test
    public void emitsAreThrottledByTimeOrDelta() {
        FakeClock clock = new FakeClock();
        Recorder rec = new Recorder(clock);
        ProgressSink sink = new ProgressSink("复制", clock, rec);

        long total = 1L << 30;                       // 1GB
        sink.setTotalBytes(total);
        rec.reset();

        // 1MB 块 + 每块 1ms → 总耗时约 1 秒
        long chunk = 1L << 20;
        for (long done = 0; done < total; done += chunk) {
            sink.addBytes(chunk);
            clock.advance(1);
        }
        int regularEmits = rec.permilles.size();
        sink.finish();   // finish 是无条件强制投递，不参与节流不变量检查

        // 1 秒最多 20 次（50ms 一次）；每 1% (10‰) 也会放行，故上限取 110
        assertTrue("节流失效，主线程会被进度消息打爆: " + regularEmits, regularEmits <= 110);
        for (int i = 1; i < regularEmits; i++) {
            long dt = rec.times.get(i) - rec.times.get(i - 1);
            int dp = rec.permilles.get(i) - rec.permilles.get(i - 1);
            assertTrue("emit 既没等够 50ms 也没涨够 1%: dt=" + dt + " dp=" + dp,
                    dt >= ProgressSink.MIN_EMIT_INTERVAL_MS || dp >= ProgressSink.MIN_EMIT_DELTA_PERMILLE);
        }
        assertEquals("收尾必须满格", ProgressSink.SCALE, rec.last());
    }

    @Test
    public void finishForcesFullEvenIfBytesDidNotReachTotal() {
        FakeClock clock = new FakeClock();
        Recorder rec = new Recorder(clock);
        ProgressSink sink = new ProgressSink("压缩", clock, rec);

        sink.setTotalBytes(1000L);       // 预留了 1000，实际只写了 10（压缩比高时很常见）
        rec.reset();
        sink.addBytes(10);
        assertTrue("还没到满格", rec.last() < ProgressSink.SCALE);

        sink.finish();
        assertEquals(ProgressSink.SCALE, rec.last());
    }

    @Test
    public void unknownTotalDegradesToIndeterminateInsteadOfFakeBar() {
        FakeClock clock = new FakeClock();
        Recorder rec = new Recorder(clock);
        ProgressSink sink = new ProgressSink("解压", clock, rec);

        assertTrue("总量未知时必须转圈", sink.isIndeterminate());
        sink.addBytes(5000);
        assertEquals("未知总量下不许给百分比", 0, sink.permille());
        assertTrue(rec.indeterminates.get(rec.indeterminates.size() - 1));

        // 拿到总量后立刻切成实心条
        sink.setTotalBytes(10000L);
        clock.advance(100);
        sink.addBytes(5000);
        assertFalse(rec.indeterminates.get(rec.indeterminates.size() - 1));
        assertEquals(1000, sink.permille());
    }

    @Test
    public void itemLevelDegradesWhenBytesAreUnknown() {
        FakeClock clock = new FakeClock();
        Recorder rec = new Recorder(clock);
        ProgressSink sink = new ProgressSink("删除", clock, rec);

        sink.setTotalItems(8);
        rec.reset();
        for (int i = 0; i < 8; i++) {
            clock.advance(100);
            sink.itemDone();
        }
        assertEquals("第 4 项完成时应为 500‰", 500, (int) rec.permilles.get(3));
        assertEquals(ProgressSink.SCALE, sink.permille());
        assertFalse("有条目总数就不该转圈", sink.isIndeterminate());
    }

    @Test
    public void hugeTotalsDoNotOverflow() {
        FakeClock clock = new FakeClock();
        Recorder rec = new Recorder(clock);
        ProgressSink sink = new ProgressSink("复制", clock, rec);

        long total = Long.MAX_VALUE / 2;
        sink.setTotalBytes(total);
        sink.addBytes(total);
        assertEquals(ProgressSink.SCALE, sink.permille());

        // 再超也不许越界 / 负数
        sink.addBytes(Long.MAX_VALUE / 4);
        assertEquals(ProgressSink.SCALE, sink.permille());
    }

    @Test
    public void messageCarriesBytesAndItemCounts() {
        FakeClock clock = new FakeClock();
        Recorder rec = new Recorder(clock);
        ProgressSink sink = new ProgressSink("复制", clock, rec);

        sink.setTotalItems(2);
        sink.setTotalBytes(2L * 1024 * 1024);
        clock.advance(100);
        sink.addBytes(1024 * 1024);
        String msg = rec.messages.get(rec.messages.size() - 1);

        assertTrue("文案要能看出走了多少: " + msg, msg.contains("1.0 MB"));
        assertTrue("文案要能看出总量: " + msg, msg.contains("2.0 MB"));
        assertTrue("文案要带条目数: " + msg, msg.contains("2 项"));
    }

    @Test
    public void formatBytesBoundaries() {
        assertEquals("0 B", ProgressSink.formatBytes(0));
        assertEquals("1023 B", ProgressSink.formatBytes(1023));
        assertEquals("1.0 KB", ProgressSink.formatBytes(1024));
        assertEquals("1.5 MB", ProgressSink.formatBytes((long) (1.5 * 1024 * 1024)));
        assertEquals("1.00 GB", ProgressSink.formatBytes(1024L * 1024 * 1024));
    }

    @Test
    public void sinkWithoutListenerIsHarmless() {
        // 覆盖「传 null sink」的调用路径（deleteRecursive 覆盖删目标时就是这么用的）
        ProgressSink sink = new ProgressSink("复制", new FakeClock(), null);
        sink.setTotalBytes(100);
        sink.addBytes(50);
        sink.itemDone();
        sink.finish();
        assertEquals(ProgressSink.SCALE, sink.permille());
    }
}
