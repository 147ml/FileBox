package com.example.filebox.ui

import com.example.filebox.remote.RemoteConn
import com.example.filebox.remote.RemotePath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/** 向导单框输入解析结果：地址（可能协议未知需探测）、SSH 私钥文本、或非法输入提示。 */
sealed interface RemoteParsedInput {
    data class Address(
        /** null = 未写协议（纯 host / host:port / user:pass@host），需要探测。 */
        val protocol: String?,
        val host: String,
        /** 协议默认端口或用户显式写的端口；纯 host 时为 null。 */
        val port: Int?,
        val path: String,
        val user: String,
        val password: String,
        /** 地址里明确带了 user:pass（跳过登录框直接连）。 */
        val hasCredentials: Boolean,
        val https: Boolean,
    ) : RemoteParsedInput

    data class PrivateKey(val keyText: String) : RemoteParsedInput

    data class Invalid(val message: String) : RemoteParsedInput
}

/**
 * 一个输入框解析：URL（ftp/sftp/ssh/webdav/webdavs/http/https）、user:pass@host、
 * host:port、纯 host，以及 SSH 私钥文本。
 */
object RemoteInputParser {
    private val schemeRegex = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://(.*)$", RegexOption.DOT_MATCHES_ALL)
    private val publicKeyLine = Regex(
        "^(ssh-(ed25519|rsa|dss)|ecdsa-sha2-[A-Za-z0-9-]+|sk-(ssh|ecdsa)-[A-Za-z0-9@.-]+)\\s+\\S+"
    )

    fun parse(raw: String): RemoteParsedInput {
        val text = raw.trim().removePrefix("\uFEFF").trim()
        if (text.isEmpty()) return RemoteParsedInput.Invalid("请输入服务器地址或私钥")
        if (isPrivateKeyText(text)) return RemoteParsedInput.PrivateKey(text)
        if (text.contains('\n') || text.contains('\r')) {
            return RemoteParsedInput.Invalid("地址格式不正确（请粘贴单行地址，或完整的私钥文本）")
        }
        val m = schemeRegex.matchEntire(text)
        if (m != null) {
            val scheme = m.groupValues[1].lowercase()
            val rest = m.groupValues[2].trim()
            val protocol: String
            val https: Boolean
            val defaultPort: Int
            when (scheme) {
                "ftp" -> {
                    protocol = RemoteConn.PROTO_FTP
                    https = false
                    defaultPort = 21
                }
                "sftp", "ssh" -> {
                    protocol = RemoteConn.PROTO_SFTP
                    https = false
                    defaultPort = 22
                }
                "webdav" -> {
                    protocol = RemoteConn.PROTO_WEBDAV
                    https = false
                    defaultPort = 80
                }
                "webdavs" -> {
                    protocol = RemoteConn.PROTO_WEBDAV
                    https = true
                    defaultPort = 443
                }
                "http" -> {
                    protocol = RemoteConn.PROTO_WEBDAV
                    https = false
                    defaultPort = 80
                }
                "https" -> {
                    protocol = RemoteConn.PROTO_WEBDAV
                    https = true
                    defaultPort = 443
                }
                else -> return RemoteParsedInput.Invalid("不支持的地址类型：$scheme")
            }
            if (rest.isEmpty()) return RemoteParsedInput.Invalid("地址缺少服务器名")
            val slash = rest.indexOf('/')
            val authority = if (slash >= 0) rest.substring(0, slash) else rest
            val rawPath = if (slash >= 0) rest.substring(slash) else "/"
            if (authority.isEmpty()) return RemoteParsedInput.Invalid("地址缺少服务器名")
            val at = authority.lastIndexOf('@')
            var user = ""
            var pass = ""
            var hasCreds = false
            var hostPort = authority
            if (at > 0) {
                val userinfo = authority.substring(0, at)
                hostPort = authority.substring(at + 1)
                val colon = userinfo.indexOf(':')
                if (colon >= 0) {
                    user = percentDecode(userinfo.substring(0, colon))
                    pass = percentDecode(userinfo.substring(colon + 1))
                    hasCreds = true
                } else {
                    user = percentDecode(userinfo)
                }
            } else if (at == 0) {
                return RemoteParsedInput.Invalid("地址格式不正确")
            }
            val parsedHost = parseHostPort(hostPort) ?: return RemoteParsedInput.Invalid("地址格式不正确")
            val host = parsedHost.first
            if (host.isEmpty() || host.any { it.isWhitespace() } || host.contains('/') || host.contains('@')) {
                return RemoteParsedInput.Invalid("地址格式不正确")
            }
            val port = parsedHost.second ?: defaultPort
            if (port < 1 || port > 65535) return RemoteParsedInput.Invalid("端口无效（1-65535）")
            val path = RemotePath.normalize(percentDecode(rawPath))
            return RemoteParsedInput.Address(
                protocol = protocol,
                host = host,
                port = port,
                path = path,
                user = user,
                password = pass,
                hasCredentials = hasCreds,
                https = https
            )
        }

        // 无协议：user:pass@host[:port][/path] 或 host[:port][/path] 或纯 host
        var user = ""
        var pass = ""
        var hasCreds = false
        var hostPart = text
        val at = text.lastIndexOf('@')
        if (at == 0) return RemoteParsedInput.Invalid("地址格式不正确")
        if (at > 0 && at < text.length - 1) {
            val userinfo = text.substring(0, at)
            if (userinfo.contains('/')) {
                return RemoteParsedInput.Invalid("地址格式不正确")
            }
            hostPart = text.substring(at + 1)
            val colon = userinfo.indexOf(':')
            if (colon >= 0) {
                user = percentDecode(userinfo.substring(0, colon))
                pass = percentDecode(userinfo.substring(colon + 1))
                hasCreds = true
            } else {
                user = percentDecode(userinfo)
            }
        }
        val slash = hostPart.indexOf('/')
        val hostPortRaw = if (slash >= 0) hostPart.substring(0, slash) else hostPart
        val rawPath = if (slash >= 0) hostPart.substring(slash) else "/"
        if (hostPortRaw.isEmpty()) return RemoteParsedInput.Invalid("地址格式不正确")
        val parsedHost = parseHostPort(hostPortRaw) ?: return RemoteParsedInput.Invalid("地址格式不正确")
        val host = parsedHost.first
        val port = parsedHost.second
        if (host.isEmpty() || host.any { it.isWhitespace() } || host.contains('/') || host.contains('@')) {
            return RemoteParsedInput.Invalid("地址格式不正确")
        }
        if (port != null && (port < 1 || port > 65535)) {
            return RemoteParsedInput.Invalid("端口无效（1-65535）")
        }
        val path = RemotePath.normalize(percentDecode(rawPath))
        return RemoteParsedInput.Address(
            protocol = null,
            host = host,
            port = port,
            path = path,
            user = user,
            password = pass,
            hasCredentials = hasCreds,
            https = false
        )
    }

    /** 私钥 / SSH 密钥文本判定：PEM/OpenSSH 私钥块，或 ssh-ed25519 等公钥行（也会进密钥登录流程）。 */
    fun isPrivateKeyText(raw: String): Boolean {
        val text = raw.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (text.isEmpty()) return false
        val firstLine = text.lineSequence().firstOrNull()?.trim().orEmpty()
        if (firstLine.startsWith("-----BEGIN ") && firstLine.contains("PRIVATE KEY")) return true
        return publicKeyLine.containsMatchIn(firstLine)
    }

    /** host、host:port、[IPv6]:port、裸 IPv6；非法返回 null。 */
    private fun parseHostPort(s: String): Pair<String, Int?>? {
        val t = s.trim()
        if (t.isEmpty()) return null
        if (t.startsWith("[")) {
            val close = t.indexOf(']')
            if (close <= 1) return null
            val host = t.substring(1, close)
            val rest = t.substring(close + 1)
            if (rest.isEmpty()) return host to null
            if (!rest.startsWith(":")) return null
            val portStr = rest.substring(1)
            if (portStr.isEmpty() || !portStr.all { it.isDigit() }) return null
            val port = portStr.toIntOrNull() ?: return null
            return host to port
        }
        if (t.any { it.isWhitespace() } || t.contains('/')) return null
        val firstColon = t.indexOf(':')
        if (firstColon < 0) return t to null
        val lastColon = t.lastIndexOf(':')
        if (firstColon != lastColon) {
            // 多个冒号：按裸 IPv6 地址处理（不带端口）
            return t to null
        }
        val host = t.substring(0, firstColon)
        val portStr = t.substring(firstColon + 1)
        if (host.isEmpty() || portStr.isEmpty() || !portStr.all { it.isDigit() }) return null
        val port = portStr.toIntOrNull() ?: return null
        return host to port
    }
}

/** 远程探测结果：协议、端口、是否 HTTPS（WebDAV）、是否需要登录（WebDAV 207 可直接匿名进）。 */
data class ProbeOutcome(
    val protocol: String,
    val port: Int,
    val https: Boolean,
    val needsAuth: Boolean,
)

/** 纯 host / host:port 自动探测：SSH banner → SFTP、FTP 220 → FTP、PROPFIND 207/401 → WebDAV。 */
object RemoteProbe {
    private const val TIMEOUT_MS = 2500
    private const val TOTAL_TIMEOUT_MS = 3500L
    private const val PROBE_XML =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/></d:prop></d:propfind>"

    private enum class Kind { SSH, FTP, WEBDAV_HTTPS, WEBDAV_HTTP }

    private data class Candidate(val kind: Kind, val port: Int)

    private data class Hit(val candidate: Candidate, val needsAuth: Boolean)

    suspend fun detect(host: String, explicitPort: Int?): ProbeOutcome? {
        val candidates = buildCandidates(explicitPort)
        if (candidates.isEmpty()) return null
        // 独立 scope：首个命中即返回，不等待其它仍在超时里的探测线程
        val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val channel = Channel<Hit?>(Channel.UNLIMITED)
        for (c in candidates) {
            probeScope.launch {
                channel.trySend(tryProbe(host, c))
            }
        }
        val winner = try {
            withTimeoutOrNull(TOTAL_TIMEOUT_MS) {
                var found: Hit? = null
                var remaining = candidates.size
                while (remaining > 0 && found == null) {
                    val r = channel.receive()
                    remaining--
                    if (r != null) found = r
                }
                found
            }
        } finally {
            probeScope.cancel()
            channel.close()
        }
        val hit = winner ?: return null
        return when (hit.candidate.kind) {
            Kind.SSH -> ProbeOutcome(RemoteConn.PROTO_SFTP, hit.candidate.port, false, true)
            Kind.FTP -> ProbeOutcome(RemoteConn.PROTO_FTP, hit.candidate.port, false, true)
            Kind.WEBDAV_HTTPS -> ProbeOutcome(RemoteConn.PROTO_WEBDAV, hit.candidate.port, true, hit.needsAuth)
            Kind.WEBDAV_HTTP -> ProbeOutcome(RemoteConn.PROTO_WEBDAV, hit.candidate.port, false, hit.needsAuth)
        }
    }

    private fun buildCandidates(explicitPort: Int?): List<Candidate> {
        if (explicitPort != null) {
            return when (explicitPort) {
                22 -> listOf(Candidate(Kind.SSH, 22))
                21 -> listOf(Candidate(Kind.FTP, 21))
                80 -> listOf(Candidate(Kind.WEBDAV_HTTP, 80))
                443 -> listOf(Candidate(Kind.WEBDAV_HTTPS, 443))
                else -> listOf(
                    Candidate(Kind.SSH, explicitPort),
                    Candidate(Kind.FTP, explicitPort),
                    Candidate(Kind.WEBDAV_HTTPS, explicitPort),
                    Candidate(Kind.WEBDAV_HTTP, explicitPort),
                )
            }
        }
        return listOf(
            Candidate(Kind.SSH, 22),
            Candidate(Kind.FTP, 21),
            Candidate(Kind.WEBDAV_HTTPS, 443),
            Candidate(Kind.WEBDAV_HTTP, 80),
        )
    }

    private fun tryProbe(host: String, c: Candidate): Hit? {
        return try {
            when (c.kind) {
                Kind.SSH -> {
                    val line = readBanner(host, c.port)
                    if (line != null && line.startsWith("SSH-")) Hit(c, true) else null
                }
                Kind.FTP -> {
                    val line = readBanner(host, c.port)
                    if (line != null && line.startsWith("220")) Hit(c, true) else null
                }
                Kind.WEBDAV_HTTP -> {
                    val code = davProbe(host, c.port, false)
                    if (code == 207 || code == 401) Hit(c, code == 401) else null
                }
                Kind.WEBDAV_HTTPS -> {
                    val code = davProbe(host, c.port, true)
                    if (code == 207 || code == 401) Hit(c, code == 401) else null
                }
            }
        } catch (t: Throwable) {
            null
        }
    }

    private fun readBanner(host: String, port: Int): String? {
        Socket().use { s ->
            s.soTimeout = TIMEOUT_MS
            s.connect(InetSocketAddress(host, port), TIMEOUT_MS)
            s.soTimeout = TIMEOUT_MS
            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.US_ASCII))
            return reader.readLine()
        }
    }

    private fun davProbe(host: String, port: Int, https: Boolean): Int {
        val scheme = if (https) "https" else "http"
        val hostPart = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val client = OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        return try {
            val body = PROBE_XML.toRequestBody("application/xml; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("$scheme://$hostPart:$port/")
                .method("PROPFIND", body)
                .header("Depth", "1")
                .build()
            client.newCall(req).execute().use { resp -> resp.code }
        } catch (t: Throwable) {
            -1
        } finally {
            runCatching { client.dispatcher.executorService.shutdown() }
            runCatching { client.connectionPool.evictAll() }
        }
    }
}

/** 协议显示名：FTP / SFTP / WebDAV。 */
fun protocolDisplayName(protocol: String?): String {
    return when (protocol) {
        RemoteConn.PROTO_SFTP -> "SFTP"
        RemoteConn.PROTO_WEBDAV -> "WebDAV"
        else -> "FTP"
    }
}

/** 私钥文本统一换行（Linux \n）+ 去首尾空白，避免 Windows 粘贴的 \r\n 影响 JSch 解析。 */
internal fun normalizeKeyText(raw: String): String {
    return raw.replace("\r\n", "\n").replace('\r', '\n').trim()
}

/**
 * 生成可分享/可粘贴回向导的连接串：
 * `ftp://user:pass@host:21/path`、`sftp://user:pass@host:22/path`、
 * `webdavs://user:pass@host:443/path`（HTTP WebDAV 用 `webdav://`）。
 * 有密码就带；用户名/密码/路径逐段 UTF-8 percent-encode（空格 %20）。
 */
fun buildConnectionString(conn: RemoteConn): String {
    val protocol = when (conn.protocol) {
        RemoteConn.PROTO_SFTP -> RemoteConn.PROTO_SFTP
        RemoteConn.PROTO_WEBDAV -> RemoteConn.PROTO_WEBDAV
        else -> RemoteConn.PROTO_FTP
    }
    val scheme = when (protocol) {
        RemoteConn.PROTO_SFTP -> "sftp"
        RemoteConn.PROTO_WEBDAV -> if (conn.https) "webdavs" else "webdav"
        else -> "ftp"
    }
    val hostRaw = (conn.host ?: "").trim()
    val host = if (hostRaw.contains(':') && !hostRaw.startsWith("[") && !hostRaw.endsWith("]")) {
        "[$hostRaw]"
    } else {
        hostRaw
    }
    val port = if (conn.port > 0) conn.port else RemoteConn.defaultPort(protocol, conn.https)
    val sb = StringBuilder()
    sb.append(scheme).append("://")
    val user = conn.user ?: ""
    val pass = conn.password ?: ""
    if (user.isNotEmpty()) {
        sb.append(percentEncode(user, allowSlash = false))
        if (pass.isNotEmpty()) {
            sb.append(':').append(percentEncode(pass, allowSlash = false))
        }
        sb.append('@')
    }
    sb.append(host).append(':').append(port)
    sb.append(percentEncode(RemotePath.normalize(conn.path), allowSlash = true))
    return sb.toString()
}

internal fun percentEncode(s: String, allowSlash: Boolean): String {
    val bytes = s.toByteArray(Charsets.UTF_8)
    val hex = "0123456789ABCDEF"
    val sb = StringBuilder(bytes.size + 16)
    for (b in bytes) {
        val c = b.toInt() and 0xFF
        val unreserved = (c in 'A'.code..'Z'.code) || (c in 'a'.code..'z'.code) ||
            (c in '0'.code..'9'.code) || c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
        if (unreserved || (allowSlash && c == '/'.code)) {
            sb.append(c.toChar())
        } else {
            sb.append('%')
            sb.append(hex[c shr 4])
            sb.append(hex[c and 0x0F])
        }
    }
    return sb.toString()
}

internal fun percentDecode(s: String): String {
    if (s.indexOf('%') < 0) return s
    val raw = s.toByteArray(Charsets.UTF_8)
    val out = ByteArrayOutputStream(raw.size)
    var i = 0
    while (i < raw.size) {
        val b = raw[i].toInt() and 0xFF
        if (b == '%'.code && i + 2 < raw.size) {
            val hi = hexVal(raw[i + 1].toInt() and 0xFF)
            val lo = hexVal(raw[i + 2].toInt() and 0xFF)
            if (hi >= 0 && lo >= 0) {
                out.write((hi shl 4) or lo)
                i += 3
                continue
            }
        }
        out.write(b)
        i++
    }
    return String(out.toByteArray(), Charsets.UTF_8)
}

private fun hexVal(c: Int): Int {
    if (c >= '0'.code && c <= '9'.code) return c - '0'.code
    if (c >= 'a'.code && c <= 'f'.code) return c - 'a'.code + 10
    if (c >= 'A'.code && c <= 'F'.code) return c - 'A'.code + 10
    return -1
}
