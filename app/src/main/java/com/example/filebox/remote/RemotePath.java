package com.example.filebox.remote;

import java.util.ArrayDeque;
import java.util.Deque;

/** 远程路径工具（POSIX 语义，统一使用 "/"）。 */
public final class RemotePath {
    private RemotePath() {
    }

    /**
     * 规范化路径：null/空 -> "/"；保证以 "/" 开头；合并重复 "/"；处理 "." / ".." 段；
     * 去掉末尾 "/"（根除外）；反斜杠按 "/" 处理。
     */
    public static String normalize(String path) {
        if (path == null) return "/";
        String p = path.replace('\\', '/');
        if (p.isEmpty()) return "/";
        Deque<String> stack = new ArrayDeque<>();
        int len = p.length();
        int i = 0;
        while (i < len) {
            while (i < len && p.charAt(i) == '/') i++;
            if (i >= len) break;
            int start = i;
            while (i < len && p.charAt(i) != '/') i++;
            String seg = p.substring(start, i);
            if (".".equals(seg)) continue;
            if ("..".equals(seg)) {
                if (!stack.isEmpty()) stack.removeLast();
                continue;
            }
            stack.addLast(seg);
        }
        if (stack.isEmpty()) return "/";
        StringBuilder sb = new StringBuilder(p.length() + 1);
        for (String seg : stack) {
            sb.append('/').append(seg);
        }
        return sb.toString();
    }

    /** 拼接目录与名称；name 为绝对路径时按绝对路径规范化。 */
    public static String join(String dir, String name) {
        String d = normalize(dir);
        if (name == null || name.isEmpty()) return d;
        String n = name.replace('\\', '/');
        if (n.startsWith("/")) return normalize(n);
        String combined = (d.equals("/") ? "" : d) + "/" + n;
        return normalize(combined);
    }

    /** 父目录："/a" -> "/"，"/" -> "/"。 */
    public static String parent(String path) {
        String p = normalize(path);
        if (p.equals("/")) return "/";
        int idx = p.lastIndexOf('/');
        if (idx <= 0) return "/";
        return p.substring(0, idx);
    }

    /** 路径最后一段名称："/a/b" -> "b"，"/" -> ""。 */
    public static String name(String path) {
        String p = normalize(path);
        if (p.equals("/")) return "";
        int idx = p.lastIndexOf('/');
        return p.substring(idx + 1);
    }

    /** 是否为根路径。 */
    public static boolean isRoot(String path) {
        return "/".equals(normalize(path));
    }
}
