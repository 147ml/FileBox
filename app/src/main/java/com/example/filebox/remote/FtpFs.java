package com.example.filebox.remote;

import com.example.filebox.remote.RemoteFs.ProgressListener;
import com.example.filebox.remote.RemoteFs.RemoteException;

import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.commons.net.ftp.FTPReply;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * FTP 实现（Commons Net FTPClient）。
 * 说明：Commons Net 3.11.1 中 MLSD 列表方法名是 {@code mlistDir(String)}（不是 mlsd）；不支持时回退 LIST。
 */
public final class FtpFs implements RemoteFs {
    private static final int TIMEOUT_MS = 8000;
    private static final int MAX_DEPTH = 64;
    private final FTPClient ftp;
    private volatile boolean closed;

    public FtpFs(RemoteConn conn) throws RemoteException {
        if (conn == null) throw RemoteErrors.of("连接信息为空");
        String host = conn.host == null ? "" : conn.host.trim();
        if (host.isEmpty()) throw RemoteErrors.of("无法连接服务器");
        int port = (conn.port > 0 && conn.port <= 65535)
                ? conn.port
                : RemoteConn.defaultPort(RemoteConn.PROTO_FTP, false);
        FTPClient client = new FTPClient();
        try {
            // 控制连接编码必须在 connect 之前设置，保证中文路径/文件名正常
            client.setControlEncoding("UTF-8");
            client.setConnectTimeout(TIMEOUT_MS);
            client.setDefaultTimeout(TIMEOUT_MS);
            client.connect(host, port);
            client.setSoTimeout(TIMEOUT_MS);
            client.setDataTimeout(Duration.ofMillis(TIMEOUT_MS));

            String user = conn.user == null ? "" : conn.user.trim();
            String pass = conn.password == null ? "" : conn.password;
            if (user.isEmpty()) {
                user = "anonymous";
                pass = "anonymous";
            }
            boolean loggedIn;
            try {
                loggedIn = client.login(user, pass);
            } catch (IOException e) {
                int code = client.getReplyCode();
                safeDisconnect(client);
                if (code == 530 || code == 532) throw RemoteErrors.of("认证失败", e);
                if (code == 421) throw RemoteErrors.of("无法连接服务器", e);
                throw RemoteErrors.of(RemoteErrors.connectMessage(e), e);
            }
            if (!loggedIn) {
                int code = client.getReplyCode();
                String reply = client.getReplyString();
                safeDisconnect(client);
                throw RemoteErrors.of(loginError(code, reply));
            }
            client.enterLocalPassiveMode();
            if (!client.setFileType(FTPClient.BINARY_FILE_TYPE)) {
                String msg = replyMessage(client.getReplyCode(), client.getReplyString(), "服务器错误");
                safeDisconnect(client);
                throw RemoteErrors.of(msg);
            }
            this.ftp = client;
        } catch (RemoteException e) {
            safeDisconnect(client);
            throw e;
        } catch (IOException e) {
            safeDisconnect(client);
            throw RemoteErrors.of(RemoteErrors.connectMessage(e), e);
        } catch (RuntimeException e) {
            safeDisconnect(client);
            throw RemoteErrors.of("无法连接服务器", e);
        }
    }

    @Override
    public List<RemoteEntry> list(String path) throws RemoteException {
        ensureOpen();
        String dir = RemotePath.normalize(path);
        try {
            FTPFile[] files = null;
            IOException mlsdError = null;
            try {
                // Commons Net 3.11.1：MLSD 的 FTPFile[] 接口是 mlistDir
                FTPFile[] m = ftp.mlistDir(dir);
                if (m != null && m.length > 0) {
                    files = m;
                } else if (FTPReply.isPositiveCompletion(ftp.getReplyCode())) {
                    // MLSD 成功且目录为空
                    return new ArrayList<>();
                }
            } catch (IOException e) {
                mlsdError = e;
            } catch (RuntimeException e) {
                mlsdError = new IOException(e);
            }
            if (files == null) {
                // MLSD 失败/不支持：回退 LIST
                try {
                    FTPFile[] l = ftp.listFiles(dir);
                    if (l != null && l.length > 0) {
                        files = l;
                    } else if (FTPReply.isPositiveCompletion(ftp.getReplyCode())) {
                        return new ArrayList<>();
                    } else {
                        throw RemoteErrors.of(replyMessage(ftp.getReplyCode(), ftp.getReplyString(), "找不到路径"));
                    }
                } catch (IOException e) {
                    if (mlsdError != null) e.addSuppressed(mlsdError);
                    throw RemoteErrors.of(RemoteErrors.ioMessage(e), e);
                } catch (RuntimeException e) {
                    throw RemoteErrors.of("服务器错误", e);
                }
            }
            return toEntries(files, dir);
        } catch (RemoteException e) {
            throw e;
        } catch (RuntimeException e) {
            throw RemoteErrors.of("服务器错误", e);
        }
    }

    @Override
    public void mkdir(String path) throws RemoteException {
        ensureOpen();
        String dir = RemotePath.normalize(path);
        if (RemotePath.isRoot(dir)) throw RemoteErrors.of("同名文件夹已存在");
        try {
            if (ftp.makeDirectory(dir)) return;
            int code = ftp.getReplyCode();
            String reply = ftp.getReplyString();
            String lower = reply == null ? "" : reply.toLowerCase(Locale.ROOT);
            if (code == 530 || code == 532) throw RemoteErrors.of("认证失败");
            if (lower.contains("permission") || lower.contains("denied")
                    || lower.contains("not allowed") || lower.contains("forbidden")) {
                throw RemoteErrors.of("权限不足");
            }
            if (lower.contains("exist")) throw RemoteErrors.of("同名文件夹已存在");
            if (lower.contains("no such") || lower.contains("not found")
                    || lower.contains("not exist") || lower.contains("cannot find")) {
                throw RemoteErrors.of("找不到路径");
            }
            if (code == 553) throw RemoteErrors.of("权限不足");
            boolean exists = false;
            try {
                exists = dirExists(dir);
            } catch (IOException ignored) {
            }
            if (exists) throw RemoteErrors.of("同名文件夹已存在");
            String parent = RemotePath.parent(dir);
            if (!RemotePath.isRoot(parent)) {
                boolean parentExists = true;
                try {
                    parentExists = dirExists(parent);
                } catch (IOException ignored) {
                }
                if (!parentExists) throw RemoteErrors.of("找不到路径");
            }
            throw RemoteErrors.of(replyMessage(code, reply, "操作失败"));
        } catch (IOException e) {
            throw RemoteErrors.of(RemoteErrors.ioMessage(e), e);
        } catch (RuntimeException e) {
            throw RemoteErrors.of("操作失败", e);
        }
    }

    @Override
    public void delete(String path, boolean isDir) throws RemoteException {
        ensureOpen();
        String target = RemotePath.normalize(path);
        if (RemotePath.isRoot(target)) throw RemoteErrors.of("不能删除根目录");
        try {
            if (isDir) {
                deleteDirRecursive(target, 0);
            } else {
                deleteFileOrThrow(target);
            }
        } catch (IOException e) {
            throw RemoteErrors.of(RemoteErrors.ioMessage(e), e);
        } catch (RuntimeException e) {
            throw RemoteErrors.of("操作失败", e);
        }
    }

    @Override
    public void rename(String from, String to) throws RemoteException {
        ensureOpen();
        String fromP = RemotePath.normalize(from);
        String toP = RemotePath.normalize(to);
        if (fromP.equals(toP)) return;
        if (RemotePath.isRoot(fromP) || RemotePath.isRoot(toP)) throw RemoteErrors.of("操作失败");
        try {
            if (ftp.rename(fromP, toP)) return;
            int code = ftp.getReplyCode();
            String reply = ftp.getReplyString();
            String lower = reply == null ? "" : reply.toLowerCase(Locale.ROOT);
            if (code == 530 || code == 532) throw RemoteErrors.of("认证失败");
            if (lower.contains("permission") || lower.contains("denied")
                    || lower.contains("not allowed") || lower.contains("forbidden")) {
                throw RemoteErrors.of("权限不足");
            }
            if (lower.contains("exist")) throw RemoteErrors.of("目标已存在");
            if (lower.contains("no such") || lower.contains("not found")
                    || lower.contains("not exist") || lower.contains("cannot find")) {
                throw RemoteErrors.of("找不到路径");
            }
            if (code == 553) throw RemoteErrors.of("权限不足");
            throw RemoteErrors.of(replyMessage(code, reply, "操作失败"));
        } catch (IOException e) {
            throw RemoteErrors.of(RemoteErrors.ioMessage(e), e);
        } catch (RuntimeException e) {
            throw RemoteErrors.of("操作失败", e);
        }
    }

    @Override
    public void download(String path, File localOut, ProgressListener listener) throws RemoteException {
        ensureOpen();
        if (localOut == null) throw RemoteErrors.of("保存文件失败");
        String remote = RemotePath.normalize(path);
        File parent = localOut.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
            throw RemoteErrors.of("保存文件失败");
        }
        boolean pending = false;
        boolean opened = false;
        boolean success = false;
        try {
            ensureBinary();
            long total = -1;
            try {
                String sizeStr = ftp.getSize(remote);
                if (sizeStr != null) {
                    long s = Long.parseLong(sizeStr.trim());
                    if (s >= 0) total = s;
                }
            } catch (NumberFormatException | IOException ignored) {
            }
            InputStream in = ftp.retrieveFileStream(remote);
            if (in == null) {
                throw RemoteErrors.of(replyMessage(ftp.getReplyCode(), ftp.getReplyString(), "找不到路径"));
            }
            pending = true;
            try {
                FileOutputStream fos;
                try {
                    fos = new FileOutputStream(localOut);
                    opened = true;
                } catch (FileNotFoundException e) {
                    throw RemoteErrors.of("保存文件失败", e);
                }
                try (InputStream input = in; OutputStream out = fos) {
                    RemoteIo.copy(input, out, total, listener);
                    out.flush();
                }
                pending = false;
                if (!ftp.completePendingCommand()) {
                    throw RemoteErrors.of(replyMessage(ftp.getReplyCode(), ftp.getReplyString(), "下载失败"));
                }
                success = true;
            } catch (RemoteException e) {
                if (pending) {
                    pending = false;
                    try { ftp.completePendingCommand(); } catch (IOException ignored) {
                    }
                    try { in.close(); } catch (IOException ignored) {
                    }
                }
                throw e;
            } catch (IOException e) {
                if (pending) {
                    pending = false;
                    try { ftp.completePendingCommand(); } catch (IOException ignored) {
                    }
                }
                throw RemoteErrors.of(RemoteErrors.ioMessage(e), e);
            } catch (RuntimeException e) {
                if (pending) {
                    pending = false;
                    try { ftp.completePendingCommand(); } catch (IOException ignored) {
                    }
                    try { in.close(); } catch (IOException ignored) {
                    }
                }
                throw RemoteErrors.of("操作失败", e);
            }
        } catch (IOException e) {
            throw RemoteErrors.of(RemoteErrors.ioMessage(e), e);
        } catch (RuntimeException e) {
            throw RemoteErrors.of("操作失败", e);
        } finally {
            if (!success && opened) deleteLocal(localOut);
        }
    }

    @Override
    public void upload(File localIn, String path, ProgressListener listener) throws RemoteException {
        ensureOpen();
        if (localIn == null || !localIn.isFile() || !localIn.canRead()) {
            throw RemoteErrors.of("找不到本地文件");
        }
        String remote = RemotePath.normalize(path);
        if (RemotePath.isRoot(remote)) throw RemoteErrors.of("操作失败");
        long total = localIn.length();
        try {
            ensureBinary();
            OutputStream out = ftp.storeFileStream(remote);
            if (out == null) {
                throw RemoteErrors.of(replyMessage(ftp.getReplyCode(), ftp.getReplyString(), "上传失败"));
            }
            boolean pending = true;
            try {
                try (InputStream in = new FileInputStream(localIn); OutputStream output = out) {
                    RemoteIo.copy(in, output, total, listener);
                    output.flush();
                } catch (FileNotFoundException e) {
                    throw RemoteErrors.of("找不到本地文件", e);
                }
                pending = false;
                if (!ftp.completePendingCommand()) {
                    throw RemoteErrors.of(replyMessage(ftp.getReplyCode(), ftp.getReplyString(), "上传失败"));
                }
            } catch (RemoteException e) {
                if (pending) {
                    try { ftp.completePendingCommand(); } catch (IOException ignored) {
                    }
                }
                deleteRemoteQuietly(remote);
                throw e;
            } catch (IOException e) {
                if (pending) {
                    try { ftp.completePendingCommand(); } catch (IOException ignored) {
                    }
                }
                deleteRemoteQuietly(remote);
                throw RemoteErrors.of(RemoteErrors.ioMessage(e), e);
            } catch (RuntimeException e) {
                if (pending) {
                    try { ftp.completePendingCommand(); } catch (IOException ignored) {
                    }
                }
                deleteRemoteQuietly(remote);
                throw RemoteErrors.of("操作失败", e);
            }
        } catch (IOException e) {
            throw RemoteErrors.of(RemoteErrors.ioMessage(e), e);
        } catch (RuntimeException e) {
            throw RemoteErrors.of("操作失败", e);
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        safeDisconnect(ftp);
    }

    private void ensureOpen() throws RemoteException {
        if (closed) throw RemoteErrors.of("连接已关闭");
        if (ftp == null || !ftp.isConnected()) throw RemoteErrors.of("连接已断开");
    }

    private void ensureBinary() throws IOException, RemoteException {
        if (!ftp.setFileType(FTPClient.BINARY_FILE_TYPE)) {
            throw RemoteErrors.of(replyMessage(ftp.getReplyCode(), ftp.getReplyString(), "服务器错误"));
        }
    }

    private boolean dirExists(String dir) throws IOException {
        try {
            ftp.mlistDir(dir);
            if (FTPReply.isPositiveCompletion(ftp.getReplyCode())) return true;
        } catch (IOException ignored) {
        }
        try {
            ftp.listFiles(dir);
            if (FTPReply.isPositiveCompletion(ftp.getReplyCode())) return true;
        } catch (IOException ignored) {
        }
        return false;
    }

    private void deleteFileOrThrow(String path) throws IOException, RemoteException {
        if (!ftp.deleteFile(path)) {
            throw RemoteErrors.of(replyMessage(ftp.getReplyCode(), ftp.getReplyString(), "操作失败"));
        }
    }

    private void deleteDirRecursive(String dir, int depth) throws IOException, RemoteException {
        if (depth > MAX_DEPTH) throw RemoteErrors.of("目录层级过深");
        List<RemoteEntry> children = list(dir);
        for (RemoteEntry e : children) {
            if (e.path.equals(dir)) continue; // 防止个别服务器把目录自身也列出来
            if (e.isDir) {
                deleteDirRecursive(e.path, depth + 1);
            } else {
                deleteFileOrThrow(e.path);
            }
        }
        if (!ftp.removeDirectory(dir)) {
            throw RemoteErrors.of(replyMessage(ftp.getReplyCode(), ftp.getReplyString(), "操作失败"));
        }
    }

    private List<RemoteEntry> toEntries(FTPFile[] files, String dir) {
        List<RemoteEntry> out = new ArrayList<>(files.length);
        for (FTPFile f : files) {
            if (f == null) continue;
            String name = f.getName();
            if (name == null) continue;
            if (name.contains("/")) name = RemotePath.name(name);
            if (name.isEmpty() || ".".equals(name) || "..".equals(name)) continue;
            boolean isDir = f.isDirectory();
            long size = f.getSize();
            if (size < 0) size = 0;
            long mtime = 0;
            Calendar ts = f.getTimestamp();
            if (ts != null) mtime = ts.getTimeInMillis();
            out.add(new RemoteEntry(name, RemotePath.join(dir, name), isDir, size, mtime));
        }
        return out;
    }

    private void deleteRemoteQuietly(String remote) {
        try {
            if (!closed && ftp != null && ftp.isConnected()) ftp.deleteFile(remote);
        } catch (Exception ignored) {
        }
    }

    private static void deleteLocal(File f) {
        try {
            if (f != null && f.isFile()) f.delete();
        } catch (Exception ignored) {
        }
    }

    private static void safeDisconnect(FTPClient c) {
        if (c == null) return;
        try {
            if (c.isConnected()) c.logout();
        } catch (Exception ignored) {
        }
        try {
            if (c.isConnected()) c.disconnect();
        } catch (Exception ignored) {
        }
    }

    private static String loginError(int code, String reply) {
        String r = reply == null ? "" : reply.toLowerCase(Locale.ROOT);
        if (code == 421) return "无法连接服务器";
        if (code == 530 || code == 532 || code == 331 || code == 430
                || r.contains("login") || r.contains("password") || r.contains("auth") || r.contains("user")) {
            return "认证失败";
        }
        if (code >= 500) return "服务器错误";
        return "认证失败";
    }

    /** 把 FTP 回复码/回复文本转为中文文案。 */
    private static String replyMessage(int code, String reply, String fallback550) {
        String r = reply == null ? "" : reply.toLowerCase(Locale.ROOT);
        if (code == 530 || code == 532) return "认证失败";
        if (code == 550 || code == 551 || code == 552 || code == 553 || code == 450) {
            if (r.contains("permission") || r.contains("denied") || r.contains("not allowed")
                    || r.contains("forbidden")) {
                return "权限不足";
            }
            if (r.contains("no such") || r.contains("not found") || r.contains("not exist")
                    || r.contains("cannot find") || r.contains("does not exist")) {
                return "找不到路径";
            }
            if (r.contains("no space") || r.contains("quota") || r.contains("disk full")) {
                return "存储空间不足";
            }
            if (code == 553) return "权限不足";
            if (code == 552) return "存储空间不足";
            return (fallback550 == null || fallback550.trim().isEmpty()) ? "操作失败" : fallback550;
        }
        if (code == 421) return "无法连接服务器";
        if (code == 425 || code == 426) return "网络错误";
        if (code >= 500) return "服务器错误";
        return "操作失败";
    }
}
