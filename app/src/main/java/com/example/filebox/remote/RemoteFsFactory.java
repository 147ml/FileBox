package com.example.filebox.remote;

import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.SftpException;

import java.util.Locale;

/** RemoteFs 工厂 + 通用异常文案转换。 */
public final class RemoteFsFactory {
    private RemoteFsFactory() {
    }

    /** 按 protocol 分发打开连接；连接失败抛中文 RemoteException。 */
    public static RemoteFs open(RemoteConn conn) throws RemoteFs.RemoteException {
        if (conn == null) throw RemoteErrors.of("连接信息为空");
        String protocol = conn.protocol == null ? "" : conn.protocol.trim().toLowerCase(Locale.ROOT);
        if (protocol.isEmpty()) protocol = RemoteConn.PROTO_FTP;
        try {
            switch (protocol) {
                case RemoteConn.PROTO_FTP:
                    return new FtpFs(conn);
                case RemoteConn.PROTO_SFTP:
                    return new SftpFs(conn);
                case RemoteConn.PROTO_WEBDAV:
                    return new WebdavFs(conn);
                default:
                    throw RemoteErrors.of("不支持的协议");
            }
        } catch (RemoteFs.RemoteException e) {
            throw e;
        } catch (RuntimeException e) {
            throw RemoteErrors.of("无法连接服务器", e);
        }
    }

    /** 把任意异常转成用户可读中文（不泄露堆栈/英文原始消息）。 */
    public static String friendlyError(Throwable t) {
        if (t == null) return "操作失败";
        if (t instanceof com.example.filebox.remote.RemoteException) {
            String m = t.getMessage();
            return (m == null || m.trim().isEmpty()) ? "操作失败" : m;
        }
        if (t instanceof SftpException) {
            return RemoteErrors.sftpMessage((SftpException) t, "操作失败");
        }
        if (t instanceof JSchException) {
            return RemoteErrors.jschMessage(t, false);
        }
        if (t instanceof java.io.IOException) {
            return RemoteErrors.ioMessage(t);
        }
        return "操作失败";
    }
}
