package com.example.filebox.remote;

import android.util.Xml;

import com.example.filebox.remote.RemoteFs.ProgressListener;
import com.example.filebox.remote.RemoteFs.RemoteException;

import okhttp3.Credentials;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSink;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * WebDAV 实现（OkHttp 4.12 + 手写 PROPFIND/GET/PUT/MKCOL/DELETE/MOVE + XmlPullParser 解析 207）。
 * 所有路径逐段按 UTF-8 percent-encode，请求/响应均使用规范化后的 POSIX 路径。
 */
public final class WebdavFs implements RemoteFs {
    private static final int TIMEOUT_MS = 8000;
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final char[] HEX = "0123456789ABCDEF".toCharArray();
    private static final MediaType XML_TYPE = MediaType.get("application/xml; charset=utf-8");
    private static final MediaType OCTET_TYPE = MediaType.get("application/octet-stream");
    private static final DateTimeFormatter RFC1123_NO_WEEKDAY = new DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .parseLenient()
            .appendPattern("d MMM yyyy HH:mm:ss ")
            .appendOffset("+HHMM", "GMT")
            .toFormatter(Locale.ENGLISH);
    private static final String PROPFIND_XML = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
            + "<d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/><d:getcontentlength/>"
            + "<d:getlastmodified/></d:prop></d:propfind>";
    private static final byte[] PROPFIND_BYTES = PROPFIND_XML.getBytes(StandardCharsets.UTF_8);
    private static final RequestBody EMPTY_BODY = new RequestBody() {
        @Override
        public MediaType contentType() {
            return null;
        }

        @Override
        public long contentLength() {
            return 0L;
        }

        @Override
        public void writeTo(BufferedSink sink) {
        }
    };

    private final OkHttpClient client;
    private final String baseUrl;
    private final String authHeader;
    private volatile boolean closed;

    public WebdavFs(RemoteConn conn) throws RemoteException {
        if (conn == null) throw RemoteErrors.of("连接信息为空");
        String host = conn.host == null ? "" : conn.host.trim();
        if (host.isEmpty() || host.indexOf('/') >= 0 || host.indexOf('?') >= 0
                || host.indexOf('#') >= 0 || host.indexOf('@') >= 0 || containsWhitespace(host)) {
            throw RemoteErrors.of("无法连接服务器");
        }
        boolean https = conn.https;
        int port = (conn.port > 0 && conn.port <= 65535)
                ? conn.port
                : RemoteConn.defaultPort(RemoteConn.PROTO_WEBDAV, https);
        String scheme = https ? "https" : "http";
        String hostPart;
        if (host.startsWith("[")) {
            hostPart = host;
        } else if (host.indexOf(':') >= 0) {
            hostPart = "[" + host + "]";
        } else {
            hostPart = host;
        }
        String base = scheme + "://" + hostPart + ":" + port;
        try {
            HttpUrl parsed = HttpUrl.parse(base);
            if (parsed == null || !scheme.equalsIgnoreCase(parsed.scheme()) || parsed.port() != port) {
                throw new IllegalArgumentException("bad base url");
            }
        } catch (IllegalArgumentException e) {
            throw RemoteErrors.of("无法连接服务器", e);
        }
        this.baseUrl = base;
        String user = conn.user == null ? "" : conn.user;
        this.authHeader = user.isEmpty()
                ? null
                : Credentials.basic(user, conn.password == null ? "" : conn.password, StandardCharsets.UTF_8);
        this.client = new OkHttpClient.Builder()
                .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .writeTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .followRedirects(true)
                .followSslRedirects(false)
                .build();
    }

    @Override
    public List<RemoteEntry> list(String path) throws RemoteException {
        ensureOpen();
        String dir = RemotePath.normalize(path);
        String url = urlFor(dir, true);
        Request req = req().url(url)
                .method("PROPFIND", new BytesRequestBody(PROPFIND_BYTES, XML_TYPE))
                .header("Depth", "1")
                .build();
        try (Response resp = execute(req)) {
            int code = resp.code();
            if (code == 207 || code == 200) {
                ResponseBody body = resp.body();
                if (body == null) return new ArrayList<>();
                try (InputStream in = body.byteStream()) {
                    XmlPullParser parser = Xml.newPullParser();
                    parser.setInput(in, "UTF-8");
                    return parseMultiStatus(parser, dir);
                } catch (XmlPullParserException e) {
                    throw RemoteErrors.of("服务器响应格式错误", e);
                } catch (IOException e) {
                    throw RemoteErrors.of(RemoteErrors.ioMessage(e), e);
                }
            }
            if (code >= 200 && code < 300) return new ArrayList<>();
            if (code == 401) throw RemoteErrors.of("认证失败");
            if (code == 403) throw RemoteErrors.of("权限不足");
            if (code == 404) throw RemoteErrors.of("找不到路径");
            if (code == 405) throw RemoteErrors.of("服务器不支持该操作");
            throw RemoteErrors.of(httpMessage(code, "操作失败"));
        }
    }

    @Override
    public void mkdir(String path) throws RemoteException {
        ensureOpen();
        String dir = RemotePath.normalize(path);
        if (RemotePath.isRoot(dir)) throw RemoteErrors.of("同名文件夹已存在");
        String url = urlFor(dir, true);
        Request req = req().url(url).method("MKCOL", EMPTY_BODY).build();
        try (Response resp = execute(req)) {
            int code = resp.code();
            if (code == 401) throw RemoteErrors.of("认证失败");
            if (code == 403) throw RemoteErrors.of("权限不足");
            if (code == 404) throw RemoteErrors.of("找不到路径");
            if (code == 409) throw RemoteErrors.of("找不到路径");
            if (code >= 500) throw RemoteErrors.of(httpMessage(code, "操作失败"));
            if (!isMethod(resp, "MKCOL")) throw RemoteErrors.of("操作失败");
            if (code >= 200 && code < 300) return;
            if (code == 405) throw RemoteErrors.of("同名文件夹已存在");
            throw RemoteErrors.of(httpMessage(code, "操作失败"));
        }
    }

    @Override
    public void delete(String path, boolean isDir) throws RemoteException {
        ensureOpen();
        String target = RemotePath.normalize(path);
        if (RemotePath.isRoot(target)) throw RemoteErrors.of("不能删除根目录");
        String url = urlFor(target, isDir);
        Request req = req().url(url).delete().build();
        try (Response resp = execute(req)) {
            int code = resp.code();
            if (code == 401) throw RemoteErrors.of("认证失败");
            if (code == 403) throw RemoteErrors.of("权限不足");
            if (code == 404) throw RemoteErrors.of("找不到路径");
            if (code >= 500) throw RemoteErrors.of(httpMessage(code, "操作失败"));
            if (!isMethod(resp, "DELETE")) throw RemoteErrors.of("操作失败");
            if (code >= 200 && code < 300) return;
            throw RemoteErrors.of(httpMessage(code, "操作失败"));
        }
    }

    @Override
    public void rename(String from, String to) throws RemoteException {
        ensureOpen();
        String fromP = RemotePath.normalize(from);
        String toP = RemotePath.normalize(to);
        if (fromP.equals(toP)) return;
        if (RemotePath.isRoot(fromP) || RemotePath.isRoot(toP)) throw RemoteErrors.of("操作失败");
        int code = moveOnce(fromP, toP, false);
        if (code == -1 || (code >= 300 && code < 400)) {
            // 部分服务器要求集合 URI 以 "/" 结尾（重定向被转成 GET 或未跟随）：用带斜杠的 URI 再试一次
            code = moveOnce(fromP, toP, true);
        }
        if (code == 401) throw RemoteErrors.of("认证失败");
        if (code == 403) throw RemoteErrors.of("权限不足");
        if (code == 404) throw RemoteErrors.of("找不到路径");
        if (code >= 500) throw RemoteErrors.of(httpMessage(code, "操作失败"));
        if (code >= 200 && code < 300) return;
        if (code == 412) throw RemoteErrors.of("目标已存在");
        if (code == 409) throw RemoteErrors.of("找不到路径");
        throw RemoteErrors.of(httpMessage(code, "操作失败"));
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
        String url = urlFor(remote, false);
        Request req = req().url(url).get().build();
        boolean opened = false;
        boolean success = false;
        try (Response resp = execute(req)) {
            int code = resp.code();
            if (code != 200) throw RemoteErrors.of(httpMessage(code, "下载失败"));
            ResponseBody body = resp.body();
            if (body == null) throw RemoteErrors.of("下载失败");
            long total = body.contentLength();
            if (total <= 0) total = -1;
            FileOutputStream fos;
            try {
                fos = new FileOutputStream(localOut);
                opened = true;
            } catch (FileNotFoundException e) {
                throw RemoteErrors.of("保存文件失败", e);
            }
            try (InputStream in = body.byteStream(); OutputStream out = fos) {
                RemoteIo.copy(in, out, total, listener);
                out.flush();
            } catch (IOException e) {
                throw RemoteErrors.of(RemoteErrors.ioMessage(e), e);
            } catch (RuntimeException e) {
                throw RemoteErrors.of("操作失败", e);
            }
            success = true;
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
        String url = urlFor(remote, false);
        FileRequestBody body = new FileRequestBody(localIn, OCTET_TYPE, localIn.length(), listener);
        Request req = req().url(url).put(body).build();
        try (Response resp = execute(req)) {
            int code = resp.code();
            if (code == 401) throw RemoteErrors.of("认证失败");
            if (code == 403) throw RemoteErrors.of("权限不足");
            if (code == 404) throw RemoteErrors.of("找不到路径");
            if (code == 409) throw RemoteErrors.of("找不到路径");
            if (code >= 500) throw RemoteErrors.of(httpMessage(code, "上传失败"));
            if (!isMethod(resp, "PUT")) throw RemoteErrors.of("操作失败");
            if (code >= 200 && code < 300) return;
            throw RemoteErrors.of(httpMessage(code, "上传失败"));
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        try {
            client.dispatcher().cancelAll();
        } catch (Exception ignored) {
        }
        try {
            client.dispatcher().executorService().shutdown();
        } catch (Exception ignored) {
        }
        try {
            client.connectionPool().evictAll();
        } catch (Exception ignored) {
        }
    }

    private void ensureOpen() throws RemoteException {
        if (closed) throw RemoteErrors.of("连接已关闭");
    }

    private Request.Builder req() {
        Request.Builder b = new Request.Builder();
        if (authHeader != null) b.header("Authorization", authHeader);
        return b;
    }

    private Response execute(Request req) throws RemoteException {
        if (closed) throw RemoteErrors.of("连接已关闭");
        try {
            return client.newCall(req).execute();
        } catch (IOException e) {
            throw RemoteErrors.of(RemoteErrors.ioMessage(e), e);
        } catch (IllegalArgumentException e) {
            throw RemoteErrors.of("无法连接服务器", e);
        } catch (RuntimeException e) {
            throw RemoteErrors.of("操作失败", e);
        }
    }

    private int moveOnce(String fromP, String toP, boolean collection) throws RemoteException {
        String fromUrl = urlFor(fromP, collection);
        String destUrl = urlFor(toP, collection);
        Request req = req().url(fromUrl)
                .method("MOVE", EMPTY_BODY)
                .header("Destination", destUrl)
                .header("Overwrite", "F")
                .build();
        try (Response resp = execute(req)) {
            if (!isMethod(resp, "MOVE")) {
                // 重定向被 OkHttp 转成了 GET（说明带斜杠/不带斜杠的 URI 触发跳转）
                return -1;
            }
            return resp.code();
        }
    }

    private String urlFor(String path, boolean collection) {
        String p = RemotePath.normalize(path);
        String encoded = encodePath(p);
        if (collection && !encoded.endsWith("/")) encoded = encoded + "/";
        return baseUrl + encoded;
    }

    private static boolean isMethod(Response resp, String method) {
        return resp != null && resp.request() != null && method.equals(resp.request().method());
    }

    private static boolean containsWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) return true;
        }
        return false;
    }

    private static void deleteLocal(File f) {
        try {
            if (f != null && f.isFile()) f.delete();
        } catch (Exception ignored) {
        }
    }

    private static String httpMessage(int code, String fallback) {
        if (code == 401) return "认证失败";
        if (code == 403) return "权限不足";
        if (code == 404) return "找不到路径";
        if (code == 412) return "目标已存在";
        if (code == 423) return "文件被锁定";
        if (code == 507) return "存储空间不足";
        if (code == 501) return "服务器不支持该操作";
        if (code >= 500) return "服务器错误";
        return (fallback == null || fallback.trim().isEmpty()) ? "操作失败" : fallback;
    }

    /** 逐字节 percent-encode UTF-8 路径；保留 "/" 与 unreserved 字符，空格编码为 %20（不用 "+"）。 */
    static String encodePath(String path) {
        String p = RemotePath.normalize(path);
        byte[] bytes = p.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length + 16);
        for (byte b : bytes) {
            int c = b & 0xFF;
            if (c == '/') {
                sb.append('/');
            } else if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == '~') {
                sb.append((char) c);
            } else {
                sb.append('%');
                sb.append(HEX[c >> 4]);
                sb.append(HEX[c & 0x0F]);
            }
        }
        return sb.toString();
    }

    /** percent-decode（UTF-8）；"+" 保持为加号，不转空格。 */
    static String percentDecode(String s) {
        if (s == null) return "";
        if (s.indexOf('%') < 0) return s;
        byte[] raw = s.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length);
        for (int i = 0; i < raw.length; i++) {
            int b = raw[i] & 0xFF;
            if (b == '%' && i + 2 < raw.length) {
                int hi = hexVal(raw[i + 1] & 0xFF);
                int lo = hexVal(raw[i + 2] & 0xFF);
                if (hi >= 0 && lo >= 0) {
                    out.write((hi << 4) | lo);
                    i += 2;
                    continue;
                }
            }
            out.write(b);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static int hexVal(int c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    /**
     * 把 PROPFIND 207 响应解析为条目。
     * 兼容绝对 URL / 绝对路径 / 相对路径 href，兼容带前缀或不带前缀的 XML 标签，
     * 只采信 2xx propstat 中的 resourcetype / getcontentlength / getlastmodified。
     */
    static List<RemoteEntry> parseMultiStatus(XmlPullParser parser, String requestPath)
            throws IOException, XmlPullParserException {
        List<RemoteEntry> out = new ArrayList<>();
        String reqPath = RemotePath.normalize(requestPath);
        boolean inResponse = false;
        boolean inPropstat = false;
        String href = "";
        int propstatStatus = 0;
        boolean blockCollection = false;
        long blockSize = 0;
        boolean hasBlockSize = false;
        long blockMtime = 0;
        boolean hasBlockMtime = false;
        boolean committedCollection = false;
        long committedSize = 0;
        long committedMtime = 0;
        boolean directStatusSeen = false;
        int directStatus = 0;
        String textTag = null;
        StringBuilder text = new StringBuilder();
        int event = parser.getEventType();
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                String tag = localName(parser.getName());
                if ("response".equals(tag)) {
                    inResponse = true;
                    inPropstat = false;
                    href = "";
                    propstatStatus = 0;
                    blockCollection = false;
                    blockSize = 0;
                    hasBlockSize = false;
                    blockMtime = 0;
                    hasBlockMtime = false;
                    committedCollection = false;
                    committedSize = 0;
                    committedMtime = 0;
                    directStatusSeen = false;
                    directStatus = 0;
                    textTag = null;
                    text.setLength(0);
                } else if (inResponse) {
                    if ("href".equals(tag)) {
                        textTag = "href";
                        text.setLength(0);
                    } else if ("propstat".equals(tag)) {
                        inPropstat = true;
                        propstatStatus = 0;
                        blockCollection = false;
                        blockSize = 0;
                        hasBlockSize = false;
                        blockMtime = 0;
                        hasBlockMtime = false;
                    } else if (inPropstat) {
                        if ("status".equals(tag) || "getcontentlength".equals(tag)
                                || "getlastmodified".equals(tag)) {
                            textTag = tag;
                            text.setLength(0);
                        } else if ("collection".equals(tag)) {
                            blockCollection = true;
                        }
                    } else if ("status".equals(tag)) {
                        textTag = "directStatus";
                        text.setLength(0);
                    }
                }
            } else if (event == XmlPullParser.TEXT || event == XmlPullParser.CDSECT) {
                if (textTag != null) text.append(parser.getText());
            } else if (event == XmlPullParser.END_TAG) {
                String tag = localName(parser.getName());
                if ("href".equals(tag) && "href".equals(textTag)) {
                    href = text.toString().trim();
                    textTag = null;
                } else if ("status".equals(tag) && ("status".equals(textTag) || "directStatus".equals(textTag))) {
                    int sc = parseStatusCode(text.toString());
                    if (inPropstat) {
                        propstatStatus = sc;
                    } else if (inResponse) {
                        directStatus = sc;
                        directStatusSeen = true;
                    }
                    textTag = null;
                } else if ("getcontentlength".equals(tag) && "getcontentlength".equals(textTag)) {
                    long v = parseLongSafe(text.toString());
                    if (v >= 0) {
                        blockSize = v;
                        hasBlockSize = true;
                    }
                    textTag = null;
                } else if ("getlastmodified".equals(tag) && "getlastmodified".equals(textTag)) {
                    long v = parseHttpDate(text.toString());
                    if (v > 0) {
                        blockMtime = v;
                        hasBlockMtime = true;
                    }
                    textTag = null;
                } else if ("propstat".equals(tag) && inPropstat) {
                    inPropstat = false;
                    if (propstatStatus == 0 || (propstatStatus >= 200 && propstatStatus < 300)) {
                        if (blockCollection) committedCollection = true;
                        if (hasBlockSize) committedSize = blockSize;
                        if (hasBlockMtime) committedMtime = blockMtime;
                    }
                } else if ("response".equals(tag) && inResponse) {
                    inResponse = false;
                    textTag = null;
                    if (directStatusSeen && (directStatus < 200 || directStatus >= 300)) continue;
                    String decoded = parseHrefPath(href, reqPath);
                    if (decoded != null && !decoded.isEmpty()) {
                        String norm = RemotePath.normalize(decoded);
                        if (!norm.equals(reqPath)) {
                            String name = RemotePath.name(norm);
                            if (!name.isEmpty()) {
                                out.add(new RemoteEntry(name, RemotePath.join(reqPath, name),
                                        committedCollection, committedSize, committedMtime));
                            }
                        }
                    }
                }
            }
            event = parser.next();
        }
        return out;
    }

    static String parseHrefPath(String href, String requestPath) {
        if (href == null) return null;
        String h = href.trim();
        if (h.isEmpty()) return null;
        String reqPath = RemotePath.normalize(requestPath);
        String lower = h.toLowerCase(Locale.ROOT);
        String pathPart;
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            int schemeEnd = h.indexOf("://") + 3;
            int end = h.length();
            int q = h.indexOf('?', schemeEnd);
            if (q >= 0) end = Math.min(end, q);
            int f = h.indexOf('#', schemeEnd);
            if (f >= 0) end = Math.min(end, f);
            int slash = h.indexOf('/', schemeEnd);
            if (slash >= 0 && slash < end) {
                pathPart = h.substring(slash, end);
            } else {
                pathPart = "/";
            }
            return percentDecode(pathPart);
        }
        if (h.startsWith("//")) {
            int end = h.length();
            int q = h.indexOf('?', 2);
            if (q >= 0) end = Math.min(end, q);
            int f = h.indexOf('#', 2);
            if (f >= 0) end = Math.min(end, f);
            int slash = h.indexOf('/', 2);
            if (slash >= 0 && slash < end) {
                pathPart = h.substring(slash, end);
            } else {
                pathPart = "/";
            }
            return percentDecode(pathPart);
        }
        int cut = h.length();
        int q = h.indexOf('?');
        if (q >= 0) cut = Math.min(cut, q);
        int f = h.indexOf('#');
        if (f >= 0) cut = Math.min(cut, f);
        pathPart = h.substring(0, cut);
        if (pathPart.startsWith("/")) return percentDecode(pathPart);
        String decoded = percentDecode(pathPart);
        if (decoded.isEmpty()) return reqPath;
        return RemotePath.join(reqPath, decoded);
    }

    static int parseStatusCode(String s) {
        if (s == null) return 0;
        String t = s.trim();
        for (int i = 0; i + 2 < t.length(); i++) {
            char c0 = t.charAt(i);
            char c1 = t.charAt(i + 1);
            char c2 = t.charAt(i + 2);
            boolean digits = c0 >= '0' && c0 <= '9' && c1 >= '0' && c1 <= '9' && c2 >= '0' && c2 <= '9';
            if (digits && (i == 0 || t.charAt(i - 1) == ' ' || t.charAt(i - 1) == '\t')) {
                return (c0 - '0') * 100 + (c1 - '0') * 10 + (c2 - '0');
            }
        }
        return 0;
    }

    static long parseLongSafe(String s) {
        if (s == null) return -1;
        String t = s.trim();
        if (t.isEmpty()) return -1;
        try {
            long v = Long.parseLong(t);
            return v >= 0 ? v : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static long parseHttpDate(String s) {
        if (s == null) return 0;
        String t = s.trim();
        if (t.isEmpty()) return 0;
        try {
            return ZonedDateTime.parse(t, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
        } catch (Exception ignored) {
        }
        // 容错：部分服务器星期几写错或日期只有一位；忽略星期几后按 RFC1123 语法解析
        try {
            int comma = t.indexOf(',');
            if (comma >= 0 && comma < t.length() - 1) {
                String rest = t.substring(comma + 1).trim();
                return ZonedDateTime.parse(rest, RFC1123_NO_WEEKDAY).toInstant().toEpochMilli();
            }
        } catch (Exception ignored) {
        }
        try {
            return OffsetDateTime.parse(t, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli();
        } catch (Exception ignored) {
        }
        try {
            return Instant.parse(t).toEpochMilli();
        } catch (Exception ignored) {
        }
        try {
            return ZonedDateTime.parse(t, DateTimeFormatter.ISO_ZONED_DATE_TIME).toInstant().toEpochMilli();
        } catch (Exception ignored) {
        }
        try {
            return LocalDateTime.parse(t, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                    .toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (Exception ignored) {
        }
        return 0;
    }

    private static String localName(String qName) {
        if (qName == null) return null;
        int idx = qName.indexOf(':');
        return idx >= 0 ? qName.substring(idx + 1) : qName;
    }

    private static final class BytesRequestBody extends RequestBody {
        private final byte[] bytes;
        private final MediaType type;

        BytesRequestBody(byte[] bytes, MediaType type) {
            this.bytes = bytes;
            this.type = type;
        }

        @Override
        public MediaType contentType() {
            return type;
        }

        @Override
        public long contentLength() {
            return bytes.length;
        }

        @Override
        public void writeTo(BufferedSink sink) throws IOException {
            sink.write(bytes);
        }
    }

    private static final class FileRequestBody extends RequestBody {
        private final File file;
        private final MediaType type;
        private final long length;
        private final ProgressListener listener;

        FileRequestBody(File file, MediaType type, long length, ProgressListener listener) {
            this.file = file;
            this.type = type;
            this.length = length;
            this.listener = listener;
        }

        @Override
        public MediaType contentType() {
            return type;
        }

        @Override
        public long contentLength() {
            return length;
        }

        @Override
        public void writeTo(BufferedSink sink) throws IOException {
            byte[] buf = new byte[BUFFER_SIZE];
            long done = 0;
            long last = 0;
            try (InputStream in = new FileInputStream(file)) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (n == 0) continue;
                    sink.write(buf, 0, n);
                    done += n;
                    if (listener != null && done - last >= BUFFER_SIZE) {
                        last = done;
                        listener.onProgress(done, length);
                    }
                }
            }
            if (listener != null && (last != done || done == 0)) {
                listener.onProgress(done, length);
            }
            sink.flush();
        }
    }
}
