package com.example.filebox;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * PasteOps 单测：粘贴同名冲突的处理语义。
 *
 * <p>这些用例是「覆盖 vs 保留两者」的唯一回归网——改造前该逻辑内联在
 * MainActivity 的 AsyncTask 里，无法测试，而且只有一条「静默改名」的路径。
 *
 * <p>关键反证：{@link #overwriteReplacesDirectoryInsteadOfMerging()}。
 * 旧实现（目标已存在就改名 + copyFile 的目录合并语义）会让 old.txt 留在原地，
 * 这个断言就会失败。
 */
public class PasteOpsTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    // ── 工具 ──

    private static File write(File dir, String name, String content) throws IOException {
        File f = new File(dir, name);
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) assertTrue("建目录失败", parent.mkdirs());
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
        return f;
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static List<String> listNames(File dir) {
        String[] names = dir.list();
        assertNotNull("目录不可读：" + dir, names);
        List<String> out = new ArrayList<>(Arrays.asList(names));
        java.util.Collections.sort(out);
        return out;
    }

    /** 每读一次时间就前进 step 的假时钟（用于验证预扫描预算）。 */
    private static final class StepClock implements ProgressSink.Clock {
        private long now;
        private final long step;

        StepClock(long step) {
            this.step = step;
        }

        @Override
        public long nowMs() {
            long t = now;
            now += step;
            return t;
        }
    }

    // ── findConflicts ──

    @Test
    public void noConflictInEmptyTarget() throws IOException {
        File target = tmp.newFolder("target");
        File src = write(tmp.newFolder("src"), "a.txt", "A");

        assertTrue(PasteOps.findConflicts(target, java.util.Collections.singletonList(src)).isEmpty());
    }

    @Test
    public void conflictWhenSameNameFileExists() throws IOException {
        File target = tmp.newFolder("target");
        write(target, "a.txt", "old");
        File src = write(tmp.newFolder("src"), "a.txt", "new");

        List<File> conflicts = PasteOps.findConflicts(target, java.util.Collections.singletonList(src));
        assertEquals(1, conflicts.size());
        assertEquals("a.txt", conflicts.get(0).getName());
        assertFalse(conflicts.get(0).isDirectory());
    }

    @Test
    public void conflictWhenSameNameDirectoryExists() throws IOException {
        File target = tmp.newFolder("target");
        assertTrue(new File(target, "d").mkdirs());
        File srcDir = tmp.newFolder("src");
        assertTrue(new File(srcDir, "d").mkdirs());

        List<File> conflicts = PasteOps.findConflicts(target,
                java.util.Collections.singletonList(new File(srcDir, "d")));
        assertEquals(1, conflicts.size());
        assertTrue("同名目录也要问用户（覆盖它等于删子树）", conflicts.get(0).isDirectory());
    }

    @Test
    public void selfPasteIsNotAConflict() throws IOException {
        // 原地粘贴：目标就是源本身，绝不能拿它去问「要不要覆盖」——按覆盖删掉源就没了
        File dir = tmp.newFolder("dir");
        File src = write(dir, "x.txt", "X");

        assertTrue(PasteOps.findConflicts(dir, java.util.Collections.singletonList(src)).isEmpty());
    }

    @Test
    public void batchDuplicateSourcesAskOnlyOnce() throws IOException {
        File target = tmp.newFolder("target");
        write(target, "a.txt", "old");
        File srcA = write(tmp.newFolder("srcA"), "a.txt", "A");
        File srcB = write(tmp.newFolder("srcB"), "a.txt", "B");

        List<File> conflicts = PasteOps.findConflicts(target, Arrays.asList(srcA, srcB));
        assertEquals("同名目标只应让用户决策一次", 1, conflicts.size());
    }

    // ── uniqueFile ──

    @Test
    public void uniqueFileAppendsCounterAndKeepsExtension() throws IOException {
        File dir = tmp.newFolder("dir");
        File existing = write(dir, "a.txt", "1");

        File candidate = PasteOps.uniqueFile(dir, "a.txt", false);
        assertEquals("a(1).txt", candidate.getName());
        assertFalse("必须挑一个还不存在的名字", candidate.exists());
        assertTrue(existing.exists());
    }

    @Test
    public void uniqueFileKeepsLeadingDotNameWhole() throws IOException {
        File dir = tmp.newFolder("dir");
        write(dir, ".gitignore", "x");

        assertEquals(".gitignore(1)", PasteOps.uniqueFile(dir, ".gitignore", false).getName());
    }

    @Test
    public void uniqueFileDoesNotSplitDirectoryName() throws IOException {
        File dir = tmp.newFolder("dir");
        assertTrue(new File(dir, "my.dir").mkdirs());

        // 旧实现对目录也按最后一个点拆后缀，会变成 my(1).dir
        assertEquals("my.dir(1)", PasteOps.uniqueFile(dir, "my.dir", true).getName());
    }

    // ── copyFile：合并语义（这是「覆盖」必须配 deleteRecursive 的原因） ──

    @Test
    public void copyFileMergesIntoExistingDirectory() throws IOException {
        File srcRoot = tmp.newFolder("src");
        File srcDir = new File(srcRoot, "d");
        write(srcDir, "new.txt", "new");

        File dstRoot = tmp.newFolder("dst");
        File dstDir = new File(dstRoot, "d");
        write(dstDir, "old.txt", "old");

        PasteOps.copyFile(srcDir, dstDir, null);

        assertEquals("合并语义：新旧文件会共存", Arrays.asList("new.txt", "old.txt"), listNames(dstDir));
    }

    @Test
    public void copyFileReportsBytesToSink() throws IOException {
        File src = write(tmp.newFolder("src"), "big.bin", "");
        byte[] payload = new byte[30000];
        Files.write(src.toPath(), payload);

        ProgressSink sink = new ProgressSink("复制", () -> 0L,
                (permille, message, indeterminate) -> { /* 只看累计字节，不关心投递 */ });
        File dst = new File(tmp.newFolder("dst"), "big.bin");
        PasteOps.copyFile(src, dst, sink);

        assertEquals("拷贝字节数要全部喂给进度源", 30000L, sink.getDoneBytes());
        assertEquals(payload.length, dst.length());
    }

    // ── pasteOne：保留两者 ──

    @Test
    public void keepBothLeavesOriginalUntouched() throws IOException {
        File target = tmp.newFolder("target");
        File original = write(target, "a.txt", "OLD");
        File src = write(tmp.newFolder("src"), "a.txt", "NEW");

        File dest = PasteOps.pasteOne(src, target, false, false, null, null);

        assertEquals("旧文件必须原样保留", "OLD", read(original));
        assertEquals("a(1).txt", dest.getName());
        assertEquals("NEW", read(dest));
        assertEquals(Arrays.asList("a(1).txt", "a.txt"), listNames(target));
    }

    // ── pasteOne：覆盖 ──

    @Test
    public void overwriteReplacesFileInPlace() throws IOException {
        File target = tmp.newFolder("target");
        write(target, "a.txt", "OLD");
        File src = write(tmp.newFolder("src"), "a.txt", "NEW");

        File dest = PasteOps.pasteOne(src, target, false, true, null, null);

        assertEquals("a.txt", dest.getName());
        assertEquals("内容必须被替换", "NEW", read(new File(target, "a.txt")));
        assertEquals("不应残留旧文件或生成副本", Arrays.asList("a.txt"), listNames(target));
    }

    @Test
    public void overwriteReplacesDirectoryInsteadOfMerging() throws IOException {
        File target = tmp.newFolder("target");
        File dstDir = new File(target, "d");
        write(dstDir, "old.txt", "old");
        File srcDir = new File(tmp.newFolder("src"), "d");
        write(srcDir, "new.txt", "new");

        PasteOps.pasteOne(srcDir, target, false, true, null, null);

        // 覆盖 = 替换。若沿用 copyFile 的合并语义，old.txt 会留下来（旧实现的行为）
        assertEquals("覆盖目录后只应剩新内容", Arrays.asList("new.txt"), listNames(dstDir));
    }

    @Test
    public void overwriteDirectoriesWithNestedChildren() throws IOException {
        File target = tmp.newFolder("target");
        File dstDir = new File(target, "d");
        write(dstDir, "sub/old.txt", "old");
        write(dstDir, "old2.txt", "old2");

        File srcDir = new File(tmp.newFolder("src"), "d");
        write(srcDir, "sub/new.txt", "new");

        PasteOps.pasteOne(srcDir, target, false, true, null, null);

        assertFalse("子目录里的旧文件也必须清掉", new File(dstDir, "sub/old.txt").exists());
        assertFalse(new File(dstDir, "old2.txt").exists());
        assertTrue(new File(dstDir, "sub/new.txt").exists());
    }

    @Test
    public void overwriteNeverDeletesTheSourceOnSelfPaste() throws IOException {
        File dir = tmp.newFolder("dir");
        File src = write(dir, "x.txt", "X");

        // 原地粘贴 + 用户选了覆盖：必须降级为「保留两者」，否则会先删源再拷
        File dest = PasteOps.pasteOne(src, dir, false, true, null, null);

        assertTrue("源文件必须还在", src.exists());
        assertEquals("X", read(src));
        assertEquals("x(1).txt", dest.getName());
        assertEquals("X", read(dest));
    }

    @Test
    public void overwriteKeepsBothWhenBatchHasDuplicateNames() throws IOException {
        File target = tmp.newFolder("target");
        File srcA = write(tmp.newFolder("srcA"), "x.txt", "A");
        File srcB = write(tmp.newFolder("srcB"), "x.txt", "B");
        Set<String> written = new HashSet<>();

        File first = PasteOps.pasteOne(srcA, target, false, true, written, null);
        File second = PasteOps.pasteOne(srcB, target, false, true, written, null);

        assertEquals("x.txt", first.getName());
        assertEquals("第二份同名来源不能被覆盖掉", "x(1).txt", second.getName());
        assertEquals(Arrays.asList("x(1).txt", "x.txt"), listNames(target));
        assertEquals("A", read(first));
        assertEquals("B", read(second));
    }

    // ── pasteOne：移动（剪切） ──

    @Test
    public void moveRemovesSource() throws IOException {
        File target = tmp.newFolder("target");
        File src = write(tmp.newFolder("src"), "m.txt", "M");

        File dest = PasteOps.pasteOne(src, target, true, false, null, null);

        assertFalse("剪切后来源必须消失", src.exists());
        assertEquals("m.txt", dest.getName());
        assertEquals("M", read(dest));
    }

    @Test
    public void moveOverwriteReplacesTargetAndRemovesSource() throws IOException {
        File target = tmp.newFolder("target");
        write(target, "m.txt", "OLD");
        File src = write(tmp.newFolder("src"), "m.txt", "NEW");

        PasteOps.pasteOne(src, target, true, true, null, null);

        assertFalse(src.exists());
        assertEquals("NEW", read(new File(target, "m.txt")));
        assertEquals(Arrays.asList("m.txt"), listNames(target));
    }

    @Test
    public void missingSourceThrows() throws IOException {
        File target = tmp.newFolder("target");
        File ghost = new File(tmp.newFolder("src"), "nope.txt");

        assertThrows(IOException.class,
                () -> PasteOps.pasteOne(ghost, target, false, true, null, null));
    }

    // ── deleteRecursive / scanTotalBytes ──

    @Test
    public void deleteRecursiveRemovesWholeTree() throws IOException {
        File dir = tmp.newFolder("tree");
        write(dir, "a/b/c.txt", "c");
        write(dir, "a/d.txt", "d");

        assertTrue(PasteOps.deleteRecursive(dir, null));
        assertFalse(dir.exists());
    }

    @Test
    public void deleteRecursiveIsNoOpForMissingTarget() {
        File ghost = new File(tmp.getRoot(), "ghost");
        assertTrue("目标不存在视为删成功（幂等）", PasteOps.deleteRecursive(ghost, null));
    }

    @Test
    public void scanTotalBytesSumsNestedFiles() throws IOException {
        File root = tmp.newFolder("scan");
        write(root, "a.txt", "12345");        // 5
        write(root, "sub/b.txt", "123");      // 3

        assertEquals(8L, PasteOps.scanTotalBytes(
                java.util.Collections.singletonList(root), 1000L, new StepClock(0)));
    }

    @Test
    public void scanTotalBytesGivesUpWhenBudgetExceeded() throws IOException {
        File root = tmp.newFolder("scan2");
        write(root, "a.txt", "12345");

        // 每次读时钟前进 1e6 ms：预算 750ms 立刻被击穿 → 返回 0（未知）→ 调用方转圈
        assertEquals(0L, PasteOps.scanTotalBytes(
                java.util.Collections.singletonList(root), 750L, new StepClock(1_000_000L)));
    }

    @Test
    public void scanTotalBytesIsZeroForEmptyInput() {
        assertEquals(0L, PasteOps.scanTotalBytes(null, 750L, new StepClock(0)));
        assertEquals(0L, PasteOps.scanTotalBytes(new ArrayList<>(), 750L, new StepClock(0)));
    }

    // ── isSameEntry ──

    @Test
    public void isSameEntryComparesCanonicalPaths() throws IOException {
        File dir = tmp.newFolder("same");
        File a = write(dir, "a.txt", "x");

        assertTrue(PasteOps.isSameEntry(a, new File(dir, "a.txt")));
        assertFalse(PasteOps.isSameEntry(a, write(dir, "b.txt", "y")));
        assertFalse(PasteOps.isSameEntry(a, null));
    }
}
