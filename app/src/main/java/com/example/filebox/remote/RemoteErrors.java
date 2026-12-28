package com.example.filebox.remote;

import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.SftpException;

import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.PortUnreachableException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;

import javax.net.ssl.SSLException;

/** 包内错误文案映射工具：所有对外消息均为中文，绝不拼接原始堆栈。 */
final class RemoteErrors {
    private RemoteErrors() {
    }

    static RemoteFs.RemoteException of(String message) {
        return new RemoteFs.RemoteException(message);
    }

    static RemoteFs.RemoteException of(String message, Throwable cause) {
        return new RemoteFs.RemoteException(message, cause);
    }

    static boolean isTimeout(Throwable t) {
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth++ < 10) {
            if (cur instanceof SocketTimeoutException) return true;
            if (cur instanceof InterruptedIOException) return true;
            String m = cur.getMessage();
            if (m != null) {
                String l = m.toLowerCase(Locale.ROOT);
                if (l.contains("timed out") || l.contains("timeout")) return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    static boolean isConnectFailure(Throwable t) {
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth++ < 10) {
            if (cur instanceof UnknownHostException || cur instanceof ConnectException
                    || cur instanceof NoRouteToHostException || cur instanceof PortUnreachableException
                    || cur instanceof SSLException || cur instanceof SocketException) {
                return true;
            }
            String m = cur.getMessage();
            if (m != null) {
                String l = m.toLowerCase(Locale.ROOT);
                if (l.contains("unknownhost") || l.contains("connection refused")
                        || l.contains("no route to host") || l.contains("unreachable")
                        || l.contains("connectexception")) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    /** 操作阶段 IO 异常文案。 */
    static String ioMessage(Throwable t) {
        if (t == null) return "无法连接服务器";
        if (isTimeout(t)) return "连接超时";
        if (isConnectFailure(t)) return "无法连接服务器";
        if (t instanceof java.io.IOException) return "无法连接服务器";
        return "操作失败";
    }

    /** 建连阶段异常文案。 */
    static String connectMessage(Throwable t) {
        if (t != null && isTimeout(t)) return "连接超时";
        return "无法连接服务器";
    }

    /** JSch 建连/通道异常文案。 */
    static String jschMessage(Throwable t, boolean connecting) {
        if (t == null) return connecting ? "无法连接服务器" : "服务器错误";
        if (isTimeout(t)) return "连接超时";
        if (isConnectFailure(t)) return "无法连接服务器";
        String msg = t.getMessage() == null ? "" : t.getMessage().toLowerCase(Locale.ROOT);
        if (msg.contains("auth fail") || msg.contains("auth cancel") || msg.contains("userauth")
                || msg.contains("username is not given") || msg.contains("password")) {
            return "认证失败";
        }
        if (msg.contains("timeout") || msg.contains("timed out")) return "连接超时";
        if (msg.contains("connection") || msg.contains("connect failed") || msg.contains("channel is not opened")
                || msg.contains("session is down") || msg.contains("broken pipe")
                || msg.contains("end of io stream") || msg.contains("algorithm negotiation fail")
                || msg.contains("invalid server's version")) {
            return connecting ? "无法连接服务器" : "连接已断开";
        }
        return connecting ? "无法连接服务器" : "服务器错误";
    }

    /** SFTP 异常文案；fallback 为上下文兜底中文。 */
    static String sftpMessage(SftpException e, String fallback) {
        String fb = (fallback == null || fallback.trim().isEmpty()) ? "操作失败" : fallback;
        if (e == null) return fb;
        int id = e.id;
        String msg = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        if (id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return "找不到路径";
        if (id == ChannelSftp.SSH_FX_PERMISSION_DENIED) return "权限不足";
        if (id == ChannelSftp.SSH_FX_NO_CONNECTION || id == ChannelSftp.SSH_FX_CONNECTION_LOST) return "连接已断开";
        if (id == ChannelSftp.SSH_FX_OP_UNSUPPORTED) return "服务器不支持该操作";
        if (msg.contains("permission") || msg.contains("denied")) return "权限不足";
        if (msg.contains("no such") || msg.contains("not found") || msg.contains("does not exist")) return "找不到路径";
        if (msg.contains("already exist")) return "同名文件夹已存在";
        return fb;
    }
}
