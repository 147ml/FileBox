package com.example.filebox.remote;

import com.example.filebox.remote.RemoteFs.ProgressListener;
import com.example.filebox.remote.RemoteFs.RemoteException;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpATTRS;
import com.jcraft.jsch.SftpException;
import com.jcraft.jsch.SftpProgressMonitor;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Vector;

/** SFTP 实现（com.github.mwiede:jsch，包名仍为 com.jcraft.jsch）。 */
public final class SftpFs implements RemoteFs {
    private static final int TIMEOUT_MS = 8000;
    private static final int MAX_DEPTH = 64;
    private final Session session;
    private final ChannelSftp channel;
    private volatile boolean closed;

    public SftpFs(RemoteConn conn) throws RemoteException {
        if (conn == null) throw RemoteErrors.of("连接信息为空");
        String host = conn.host == null ? "" : conn.host.trim();
        if (host.isEmpty()) throw RemoteErrors.of("无法连接服务器");
        int port = (conn.port > 0 && conn.port <= 65535)
                ? conn.port
                : RemoteConn.defaultPort(RemoteConn.PROTO_SFTP, false);
        Session s = null;
        ChannelSftp ch = null;
        try {
            JSch jsch = new JSch();
            String user = conn.user == null ? "" : conn.user.trim();
            try {
                s = jsch.getSession(user, host, port);
            } catch (JSchException e) {
                throw RemoteErrors.of(RemoteErrors.jschMessage(e, true), e);
            }
            s.setConfig("StrictHostKeyChecking", "no");
            String keyText = conn.privateKey == null ? "" : conn.privateKey.trim();
            boolean useKey = !keyText.isEmpty();
            if (useKey) {
                try {
                    // 内存私钥：支持 PEM 与 OpenSSH 私钥格式（mwiede jsch 0.2.21）
                    jsch.addIdentity("filebox-key",
                            keyText.getBytes(StandardCharsets.UTF_8), null, null);
                } catch (JSchException e) {
                    boolean looksPublic = keyText.startsWith("ssh-")
                            || keyText.startsWith("ecdsa-")
                            || keyText.startsWith("sk-");
                    throw RemoteErrors.of(
                            looksPublic
                                    ? "这是 SSH 公钥，请改用对应的私钥文本"
                                    : "私钥格式无效或已加密（暂不支持带口令的私钥）",
                            e);
                }
                s.setConfig("PreferredAuthentications", "publickey");
            } else {
                s.setPassword(conn.password == null ? "" : conn.password);
                s.setConfig("PreferredAuthentications", "password");
            }
            try {
                s.connect(TIMEOUT_MS);
            } catch (JSchException e) {
                throw RemoteErrors.of(RemoteErrors.jschMessage(e, true), e);
            }
            try {
                ch = (ChannelSftp) s.openChannel("sftp");
                ch.connect(TIMEOUT_MS);
            } catch (JSchException e) {
                throw RemoteErrors.of(RemoteErrors.jschMessage(e, true), e);
            } catch (ClassCastException e) {
                throw RemoteErrors.of("服务器错误", e);
            }
            this.session = s;
            this.channel = ch;
        } catch (RemoteException e) {
            disconnectQuietly(ch, s);
            throw e;
        } catch (RuntimeException e) {
            disconnectQuietly(ch, s);
            throw RemoteErrors.of("无法连接服务器", e);
        }
    }

    @Override
    public List<RemoteEntry> list(String path) throws RemoteException {
        ensureOpen();
        String dir = RemotePath.normalize(path);
        try {
            Vector<ChannelSftp.LsEntry> entries = channel.ls(dir);
            List<RemoteEntry> out = new ArrayList<>();
            if (entries != null) {
                for (ChannelSftp.LsEntry entry : entries) {
                    if (entry == null) continue;
                    String name = entry.getFilename();
                    if (name == null) continue;
                    if (name.contains("/")) name = RemotePath.name(name);
                    if (name.isEmpty() || ".".equals(name) || "..".equals(name)) continue;
                    SftpATTRS attrs = entry.getAttrs();
                    if (attrs == null) continue;
                    String full = RemotePath.join(dir, name);
                    boolean isDir = attrs.isDir();
                    if (!isDir && attrs.isLink()) {
                        // 符号链接：能 stat 到目录就按目录处理，失败按文件处理，不崩溃
                        try {
                            SftpATTRS target = channel.stat(full);
                            if (target != null && target.isDir()) isDir = true;
                        } catch (SftpException ignored) {
                        }
                    }
                    long size = attrs.getSize();
                    if (size < 0) size = 0;
                    long mtime = attrs.getMTime() * 1000L;
                    if (mtime < 0) mtime = 0;
                    out.add(new RemoteEntry(name, full, isDir, size, mtime));
                }
            }
            return out;
        } catch (SftpException e) {
            throw RemoteErrors.of(RemoteErrors.sftpMessage(e, "找不到路径"), e);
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
            channel.mkdir(dir);
        } catch (SftpException e) {
            if (e.id == ChannelSftp.SSH_FX_FAILURE) {
                SftpATTRS attrs = lstatQuiet(dir);
                if (attrs != null) {
                    if (attrs.isDir()) throw RemoteErrors.of("同名文件夹已存在", e);
                    throw RemoteErrors.of("同名文件已存在", e);
                }
                String parent = RemotePath.parent(dir);
                if (!RemotePath.isRoot(parent) && lstatQuiet(parent) == null) {
                    throw RemoteErrors.of("找不到路径", e);
                }
            }
            throw RemoteErrors.of(RemoteErrors.sftpMessage(e, "操作失败"), e);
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
                SftpATTRS attrs;
                try {
                    attrs = channel.lstat(target);
                } catch (SftpException e) {
                    throw RemoteErrors.of(RemoteErrors.sftpMessage(e, "找不到路径"), e);
                }
                if (attrs.isLink() || !attrs.isDir()) {
                    // 符号链接（即使指向目录）或类型已变化：直接删链接/文件本身
                    channel.rm(target);
                } else {
                    deleteDirRecursive(target, 0);
                }
            } else {
                channel.rm(target);
            }
        } catch (SftpException e) {
            throw RemoteErrors.of(RemoteErrors.sftpMessage(e, "操作失败"), e);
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
            channel.rename(fromP, toP);
        } catch (SftpException e) {
            if (e.id == ChannelSftp.SSH_FX_FAILURE && lstatQuiet(toP) != null) {
                throw RemoteErrors.of("目标已存在", e);
            }
            throw RemoteErrors.of(RemoteErrors.sftpMessage(e, "操作失败"), e);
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
        long total = -1;
        try {
            SftpATTRS attrs = channel.stat(remote);
            if (attrs != null && !attrs.isDir() && attrs.getSize() >= 0) total = attrs.getSize();
        } catch (SftpException ignored) {
        }
        InputStream in;
        try {
            in = channel.get(remote);
        } catch (SftpException e) {
            throw RemoteErrors.of(RemoteErrors.sftpMessage(e, "下载失败"), e);
        } catch (RuntimeException e) {
            throw RemoteErrors.of("下载失败", e);
        }
        boolean opened = false;
        boolean success = false;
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
            success = true;
        } catch (IOException e) {
            throw RemoteErrors.of(RemoteErrors.ioMessage(e), e);
        } catch (RuntimeException e) {
            throw RemoteErrors.of("操作失败", e);
        } finally {
            if (!success) {
                try {
                    in.close();
                } catch (IOException ignored) {
                } catch (RuntimeException ignored) {
                }
                if (opened) deleteLocal(localOut);
            }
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
        ProgressMonitor monitor = new ProgressMonitor(total, listener);
        try (InputStream in = new FileInputStream(localIn)) {
            channel.put(in, remote, monitor, ChannelSftp.OVERWRITE);
        } catch (FileNotFoundException e) {
            throw RemoteErrors.of("找不到本地文件", e);
        } catch (SftpException e) {
            throw RemoteErrors.of(RemoteErrors.sftpMessage(e, "上传失败"), e);
        } catch (IOException e) {
            throw RemoteErrors.of("读取本地文件失败", e);
        } catch (RuntimeException e) {
            throw RemoteErrors.of("操作失败", e);
        }
        monitor.finish();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            if (channel != null && channel.isConnected()) channel.disconnect();
        } catch (Exception ignored) {
        }
        try {
            if (session != null && session.isConnected()) session.disconnect();
        } catch (Exception ignored) {
        }
    }

    private void ensureOpen() throws RemoteException {
        if (closed) throw RemoteErrors.of("连接已关闭");
        if (session == null || !session.isConnected() || channel == null || !channel.isConnected()) {
            throw RemoteErrors.of("连接已断开");
        }
    }

    private void deleteDirRecursive(String dir, int depth) throws SftpException, RemoteException {
        if (depth > MAX_DEPTH) throw RemoteErrors.of("目录层级过深");
        Vector<ChannelSftp.LsEntry> entries = channel.ls(dir);
        if (entries != null) {
            for (ChannelSftp.LsEntry entry : entries) {
                if (entry == null) continue;
                String name = entry.getFilename();
                if (name == null) continue;
                if (name.contains("/")) name = RemotePath.name(name);
                if (name.isEmpty() || ".".equals(name) || "..".equals(name)) continue;
                String full = RemotePath.join(dir, name);
                if (full.equals(dir)) continue;
                SftpATTRS attrs = entry.getAttrs();
                if (attrs == null || attrs.isLink() || !attrs.isDir()) {
                    channel.rm(full);
                } else {
                    deleteDirRecursive(full, depth + 1);
                }
            }
        }
        channel.rmdir(dir);
    }

    private SftpATTRS lstatQuiet(String path) {
        try {
            return channel.lstat(path);
        } catch (SftpException e) {
            return null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void deleteLocal(File f) {
        try {
            if (f != null && f.isFile()) f.delete();
        } catch (Exception ignored) {
        }
    }

    private static void disconnectQuietly(ChannelSftp ch, Session s) {
        try {
            if (ch != null && ch.isConnected()) ch.disconnect();
        } catch (Exception ignored) {
        }
        try {
            if (s != null && s.isConnected()) s.disconnect();
        } catch (Exception ignored) {
        }
    }

    /** SFTP 上传进度（JSch SftpProgressMonitor）。 */
    private static final class ProgressMonitor implements SftpProgressMonitor {
        private final ProgressListener listener;
        private final long total;
        private long done;
        private long lastReported;
        private boolean finished;

        ProgressMonitor(long total, ProgressListener listener) {
            this.total = total;
            this.listener = listener;
        }

        @Override
        public void init(int op, String src, String dest, long max) {
        }

        @Override
        public boolean count(long count) {
            if (count > 0) done += count;
            if (listener != null && (done - lastReported >= RemoteIo.BUFFER_SIZE
                    || (total > 0 && done >= total && done != lastReported))) {
                lastReported = done;
                listener.onProgress(done, total);
            }
            return true;
        }

        @Override
        public void end() {
        }

        void finish() {
            if (finished) return;
            finished = true;
            // 上传结束保证至少回调一次最终进度（空文件回调 (0, 0)）
            if (listener != null && (lastReported != done || done == 0)) {
                lastReported = done;
                listener.onProgress(done, total);
            }
        }
    }
}
