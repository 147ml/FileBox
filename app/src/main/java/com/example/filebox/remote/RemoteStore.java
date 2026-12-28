package com.example.filebox.remote;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 远程连接配置持久化（SharedPreferences: FileBoxPrefs / remote_conns_json）。 */
public final class RemoteStore {
    public static final String PREFS_NAME = "FileBoxPrefs";
    public static final String KEY_REMOTE_CONNS = "remote_conns_json";

    private RemoteStore() {
    }

    /** 读取连接列表；坏 JSON 返回空列表，坏条目跳过，缺字段按默认值补齐，绝不抛出。 */
    public static List<RemoteConn> load(Context ctx) {
        List<RemoteConn> out = new ArrayList<>();
        if (ctx == null) return out;
        String json;
        try {
            SharedPreferences sp = prefs(ctx);
            if (sp == null) return out;
            json = sp.getString(KEY_REMOTE_CONNS, null);
        } catch (RuntimeException e) {
            return out;
        }
        if (json == null || json.trim().isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                RemoteConn c = parseConn(o, i);
                if (c != null) out.add(c);
            }
        } catch (Exception e) {
            // 非法 JSON：整表丢弃，返回空列表
        }
        return out;
    }

    /** 写回 JSONArray（apply 异步落盘）；任何序列化异常都吞掉，不崩 UI。 */
    public static void save(Context ctx, List<RemoteConn> conns) {
        if (ctx == null) return;
        try {
            JSONArray arr = toJsonArray(conns);
            SharedPreferences sp = prefs(ctx);
            if (sp == null) return;
            sp.edit().putString(KEY_REMOTE_CONNS, arr.toString()).apply();
        } catch (Exception e) {
            // 存储失败不影响界面
        }
    }

    /** 按 id 查找，找不到返回 null。 */
    public static RemoteConn find(Context ctx, String id) {
        if (id == null) return null;
        for (RemoteConn c : load(ctx)) {
            if (c != null && id.equals(c.id)) return c;
        }
        return null;
    }

    static JSONArray toJsonArray(List<RemoteConn> conns) throws JSONException {
        JSONArray arr = new JSONArray();
        if (conns == null) return arr;
        for (RemoteConn c : conns) {
            if (c == null) continue;
            JSONObject o = new JSONObject();
            String proto = normalizeProtocol(c.protocol);
            boolean https = c.https;
            int port = (c.port > 0 && c.port <= 65535) ? c.port : RemoteConn.defaultPort(proto, https);
            o.put("id", nz(c.id));
            o.put("name", nz(c.name));
            o.put("protocol", proto);
            o.put("host", nz(c.host));
            o.put("port", port);
            o.put("user", nz(c.user));
            o.put("password", nz(c.password));
            o.put("private_key", nz(c.privateKey));
            o.put("path", RemotePath.normalize(c.path));
            o.put("https", https);
            arr.put(o);
        }
        return arr;
    }

    static RemoteConn parseConn(JSONObject o, int index) {
        if (o == null) return null;
        try {
            String host = str(o, "host").trim();
            if (host.isEmpty()) return null;
            boolean https = o.optBoolean("https", false);
            String protocol = normalizeProtocol(str(o, "protocol"));
            String id = str(o, "id").trim();
            if (id.isEmpty()) id = "rc" + System.currentTimeMillis() + "_" + index;
            int port = o.optInt("port", 0);
            if (port <= 0 || port > 65535) port = RemoteConn.defaultPort(protocol, https);
            String name = str(o, "name").trim();
            if (name.isEmpty()) name = host;
            String user = str(o, "user");
            String password = str(o, "password");
            String privateKey = str(o, "private_key");
            String path = RemotePath.normalize(str(o, "path"));
            RemoteConn c = new RemoteConn();
            c.id = id;
            c.name = name;
            c.protocol = protocol;
            c.host = host;
            c.port = port;
            c.user = user;
            c.password = password;
            c.privateKey = privateKey;
            c.path = path;
            c.https = https;
            return c;
        } catch (Exception e) {
            return null;
        }
    }

    private static String normalizeProtocol(String protocol) {
        String p = protocol == null ? "" : protocol.trim().toLowerCase(Locale.ROOT);
        if (RemoteConn.PROTO_FTP.equals(p) || RemoteConn.PROTO_SFTP.equals(p)
                || RemoteConn.PROTO_WEBDAV.equals(p)) {
            return p;
        }
        return RemoteConn.PROTO_FTP;
    }

    private static String str(JSONObject o, String key) {
        try {
            if (o.isNull(key)) return "";
            String v = o.optString(key, "");
            return v == null ? "" : v;
        } catch (Exception e) {
            return "";
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static SharedPreferences prefs(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (app == null) app = ctx;
        return app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }
}
