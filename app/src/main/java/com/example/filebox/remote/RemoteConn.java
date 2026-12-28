package com.example.filebox.remote;

import java.io.Serializable;
import java.util.Locale;
import java.util.Objects;

/**
 * 远程连接配置（可序列化 POJO）。
 * 协议取值见 {@link #PROTO_FTP} / {@link #PROTO_SFTP} / {@link #PROTO_WEBDAV}。
 */
public class RemoteConn implements Serializable {
    private static final long serialVersionUID = 1L;

    public static final String PROTO_FTP = "ftp";
    public static final String PROTO_SFTP = "sftp";
    public static final String PROTO_WEBDAV = "webdav";

    public String id;
    public String name;
    public String protocol;
    public String host;
    public String user;
    public String password;
    /** SFTP 私钥文本（非空 = 用密钥登录；存私有 prefs，不显示、不写日志）。 */
    public String privateKey;
    public String path;
    public int port;
    public boolean https;

    public RemoteConn() {
        this.id = "";
        this.name = "";
        this.protocol = PROTO_FTP;
        this.host = "";
        this.user = "";
        this.password = "";
        this.privateKey = "";
        this.path = "/";
        this.port = 21;
        this.https = false;
    }

    /**
     * 全参构造（字段顺序：id, name, protocol, host, port, user, password, path, https）。
     */
    public RemoteConn(String id, String name, String protocol, String host, int port,
                      String user, String password, String path, boolean https) {
        this.id = nz(id);
        this.name = nz(name);
        this.protocol = normalizeProtocol(protocol);
        this.host = nz(host).trim();
        this.port = port;
        this.user = nz(user);
        this.password = nz(password);
        this.privateKey = "";
        this.path = RemotePath.normalize(path);
        this.https = https;
    }

    /**
     * 全参构造重载（按字段声明顺序：id, name, protocol, host, user, password, path, port, https）。
     */
    public RemoteConn(String id, String name, String protocol, String host,
                      String user, String password, String path, int port, boolean https) {
        this(id, name, protocol, host, port, user, password, path, https);
    }

    /** name 非空则返回 name，否则返回 host。 */
    public String displayName() {
        if (name != null && !name.trim().isEmpty()) return name;
        return host == null ? "" : host;
    }

    /** 深拷贝。 */
    public RemoteConn copy() {
        RemoteConn c = new RemoteConn();
        c.id = nz(id);
        c.name = nz(name);
        c.protocol = nz(protocol);
        c.host = nz(host);
        c.user = nz(user);
        c.password = nz(password);
        c.privateKey = nz(privateKey);
        c.path = RemotePath.normalize(path);
        c.port = port;
        c.https = https;
        return c;
    }

    /** 协议默认端口：ftp 21 / sftp 22 / webdav: https?443:80。未知协议按 ftp 处理。 */
    public static int defaultPort(String protocol, boolean https) {
        String p = protocol == null ? "" : protocol.trim().toLowerCase(Locale.ROOT);
        if (PROTO_SFTP.equals(p)) return 22;
        if (PROTO_WEBDAV.equals(p)) return https ? 443 : 80;
        return 21;
    }

    private static String normalizeProtocol(String protocol) {
        String p = protocol == null ? "" : protocol.trim().toLowerCase(Locale.ROOT);
        return p.isEmpty() ? PROTO_FTP : p;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof RemoteConn)) return false;
        RemoteConn that = (RemoteConn) o;
        return port == that.port
                && https == that.https
                && Objects.equals(id, that.id)
                && Objects.equals(name, that.name)
                && Objects.equals(protocol, that.protocol)
                && Objects.equals(host, that.host)
                && Objects.equals(user, that.user)
                && Objects.equals(password, that.password)
                && Objects.equals(privateKey, that.privateKey)
                && Objects.equals(path, that.path);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, name, protocol, host, user, password, privateKey, path, port, https);
    }
}
