package com.example.filebox.ui

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import com.example.filebox.SystemBars
import com.example.filebox.remote.RemoteConn
import com.example.filebox.remote.RemoteEntry
import com.example.filebox.remote.RemoteException
import com.example.filebox.remote.RemoteFs
import com.example.filebox.remote.RemoteFsFactory
import com.example.filebox.remote.RemotePath
import com.example.filebox.remote.RemoteStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** 远程连接管理 / 远程浏览：独立 Activity 承载整屏 Compose。 */
class RemoteActivity : ComponentActivity() {
    private lateinit var controller: RemoteController

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        SystemBars.apply(this)
        controller = RemoteController(applicationContext) { finish() }
        setContent {
            // Compose 根部统一替换 overscroll 工厂：本页 LazyColumn / verticalScroll /
            // horizontalScroll 默认都从 LocalOverscrollFactory 取效果，改用自写弹性回弹
            // （普通绘制变换，屏幕与玻璃采样同一份），不再走系统 stretch
            CompositionLocalProvider(LocalOverscrollFactory provides SpringOverscrollFactory.Instance) {
                BackHandler { controller.handleBack() }
                RemoteApp(controller)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        SystemBars.apply(this)
    }

    override fun onDestroy() {
        controller.destroy()
        super.onDestroy()
    }
}

enum class RemoteInputPurpose { NEW_FOLDER, RENAME }

sealed interface RemoteDialog {
    data class ConnForm(
        val editing: RemoteConn?,
        val nonce: Int,
        /** true = 从向导页「手动设置」打开；保存后关闭向导回到连接列表。 */
        val fromWizard: Boolean = false,
    ) : RemoteDialog
    data class ConnMenu(val conn: RemoteConn) : RemoteDialog
    data class Input(
        val purpose: RemoteInputPurpose,
        val title: String,
        val initial: String,
        val error: String? = null,
        val nonce: Int,
    ) : RemoteDialog
    data class Confirm(
        val title: String,
        val message: String,
        val confirmLabel: String,
    ) : RemoteDialog
    data class Sort(val current: Int) : RemoteDialog
}

/** 添加连接向导的两步：单框输入 → （需要登录时）登录页（含 SFTP 密钥）。 */
sealed interface WizardUi {
    data class Input(
        val text: String = "",
        val busy: Boolean = false,
        val status: String = "",
        val error: String? = null,
    ) : WizardUi

    data class Login(
        val base: RemoteConn,
        val summary: String,
        /** true = 首页输入的是私钥：登录页先问服务器地址 + 用户名。 */
        val needAddress: Boolean,
        val backText: String,
        val address: String = "",
        val useKey: Boolean = false,
        val user: String = "",
        val password: String = "",
        val keyText: String = "",
        val error: String? = null,
        val busy: Boolean = false,
    ) : WizardUi
}

/** 进度卡数据（与本地 ProgressUi 字段一致，独立包一层避免业务状态互相影响）。 */
data class RemoteProgress(
    val title: String,
    val message: String,
    val progress: Int,
    val max: Int,
    val indeterminate: Boolean = false,
)

/**
 * 远程页状态 + 业务逻辑。所有 RemoteFs 调用都在 IO 调度器里、经 [mutex] 串行执行；
 * 状态只在主线程写（scope 是 Main.immediate）。
 */
class RemoteController(
    private val context: Context,
    private val onExit: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private var fs: RemoteFs? = null
    private var fsConnId: String? = null
    private var loadGen = 0
    private var opToken = 0
    private var dialogNonce = 0
    private var wizardGen = 0
    private var renameTargetPath: String? = null
    private var pendingConfirm: (() -> Unit)? = null

    var conns by mutableStateOf(loadConns())
        private set
    var activeConn by mutableStateOf<RemoteConn?>(null)
        private set
    var currentPath by mutableStateOf("/")
        private set
    var entries by mutableStateOf<List<RemoteEntry>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set
    var sortMode by mutableStateOf(0)
        private set
    var selectedPaths by mutableStateOf<Set<String>>(emptySet())
        private set
    var dialog by mutableStateOf<RemoteDialog?>(null)
        private set
    var wizard by mutableStateOf<WizardUi?>(null)
        private set
    var progress by mutableStateOf<RemoteProgress?>(null)
        private set

    private fun loadConns(): List<RemoteConn> {
        val loaded = RemoteStore.load(context)
        return if (loaded == null) emptyList() else ArrayList(loaded)
    }

    private fun toast(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    private fun friendly(t: Throwable): String {
        val msg = t.message
        return if (msg.isNullOrBlank()) "操作失败" else msg
    }

    private fun duplicate(conn: RemoteConn): RemoteConn {
        val c = RemoteConn()
        c.id = conn.id
        c.name = conn.name
        c.protocol = conn.protocol
        c.host = conn.host
        c.port = conn.port
        c.user = conn.user
        c.password = conn.password
        c.privateKey = conn.privateKey
        c.path = conn.path
        c.https = conn.https
        return c
    }

    // ───────────────────────── 连接管理 ─────────────────────────

    fun startNewConn() {
        dialogNonce++
        dialog = RemoteDialog.ConnForm(null, dialogNonce)
    }

    fun editConn(conn: RemoteConn) {
        dialogNonce++
        dialog = RemoteDialog.ConnForm(duplicate(conn), dialogNonce)
    }

    fun showConnMenu(conn: RemoteConn) {
        dialog = RemoteDialog.ConnMenu(conn)
    }

    fun saveConn(conn: RemoteConn) {
        val dlg = dialog
        val c = duplicate(conn)
        c.host = (c.host ?: "").trim()
        if (c.name.isNullOrBlank()) c.name = c.host
        c.protocol = normalizeProtocol(c.protocol)
        if (c.port <= 0) c.port = RemoteConn.defaultPort(c.protocol, c.https)
        c.path = RemotePath.normalize(c.path)
        if (c.user == null) c.user = ""
        if (c.password == null) c.password = ""
        if (c.privateKey == null) c.privateKey = ""
        if (c.protocol != RemoteConn.PROTO_SFTP) c.privateKey = ""
        c.https = c.https && c.protocol == RemoteConn.PROTO_WEBDAV

        val saved = upsertConn(c)
        if (dlg is RemoteDialog.ConnForm && dlg.fromWizard) wizard = null
        dialog = null
        verifyConn(saved)
    }

    /** 写入列表（同 id 覆盖，空 id 生成新 id），返回写入后的对象；不触碰对话框/浏览状态。 */
    private fun upsertConn(c: RemoteConn): RemoteConn {
        val list = ArrayList(loadConns())
        if (c.id.isNullOrBlank()) {
            var id = "rc" + System.currentTimeMillis()
            var n = 1
            while (list.any { it.id == id }) {
                id = "rc" + System.currentTimeMillis() + "_" + n
                n++
            }
            c.id = id
        }
        val idx = list.indexOfFirst { it.id == c.id }
        if (idx >= 0) list[idx] = c else list.add(c)
        RemoteStore.save(context, list)
        conns = loadConns()
        return c
    }

    private fun normalizeProtocol(p: String?): String {
        return when (p) {
            RemoteConn.PROTO_SFTP, RemoteConn.PROTO_WEBDAV, RemoteConn.PROTO_FTP -> p
            else -> RemoteConn.PROTO_FTP
        }
    }

    /** 保存后后台连一次验证：失败只 toast 提示，不阻止保存、不影响列表。 */
    private fun verifyConn(conn: RemoteConn) {
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                try {
                    val probe = RemoteFsFactory.open(conn)
                    runCatching { probe.close() }
                    null
                } catch (e: RemoteException) {
                    friendly(e)
                } catch (t: Throwable) {
                    friendly(t)
                }
            }
            if (err == null) toast("已保存，连接验证成功")
            else toast("已保存；连接失败：$err")
        }
    }

    fun askDeleteConn(conn: RemoteConn) {
        dialog = RemoteDialog.Confirm("删除连接", "确定删除远程连接「${conn.displayName()}」？", "删除")
        pendingConfirm = { deleteConn(conn) }
    }

    private fun deleteConn(conn: RemoteConn) {
        val list = loadConns().filter { it.id != conn.id }
        RemoteStore.save(context, list)
        conns = loadConns()
        toast("已删除连接")
    }

    /** 连接列表行 ⋮「复制连接串」：生成可分享的连接链接并写入剪贴板。 */
    fun copyConnString(conn: RemoteConn) {
        val text = buildConnectionString(conn)
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("远程连接", text))
            toast("已复制连接串")
        } catch (t: Throwable) {
            toast("复制失败")
        }
        dialog = null
        pendingConfirm = null
    }

    // ───────────────────────── 添加连接向导（一个输入框） ─────────────────────────

    fun startWizard() {
        wizardGen++
        dialog = null
        pendingConfirm = null
        selectedPaths = emptySet()
        wizard = WizardUi.Input()
    }

    fun wizardInputChanged(text: String) {
        val w = wizard as? WizardUi.Input ?: return
        if (w.busy) return
        wizard = w.copy(text = text, error = null)
    }

    fun wizardBack() {
        val w = wizard ?: return
        when (w) {
            is WizardUi.Input -> {
                if (w.busy) return
                wizardGen++
                wizard = null
            }
            is WizardUi.Login -> {
                if (w.busy) return
                wizardGen++
                wizard = WizardUi.Input(text = w.backText)
            }
        }
    }

    fun openManualFromWizard() {
        val w = wizard ?: return
        if (w is WizardUi.Input && w.busy) return
        if (w is WizardUi.Login && w.busy) return
        val prefill = prefillFromWizard(w)
        dialogNonce++
        dialog = RemoteDialog.ConnForm(prefill, dialogNonce, fromWizard = true)
    }

    private fun prefillFromWizard(w: WizardUi): RemoteConn {
        val c = RemoteConn()
        c.id = ""
        when (w) {
            is WizardUi.Input -> {
                val text = w.text.trim()
                if (text.isEmpty()) return c
                when (val parsed = RemoteInputParser.parse(text)) {
                    is RemoteParsedInput.Address -> {
                        c.host = parsed.host
                        c.protocol = parsed.protocol ?: RemoteConn.PROTO_FTP
                        c.port = parsed.port ?: RemoteConn.defaultPort(c.protocol, parsed.https)
                        c.path = parsed.path
                        c.user = parsed.user
                        c.password = parsed.password
                        c.https = parsed.https && parsed.protocol == RemoteConn.PROTO_WEBDAV
                    }
                    is RemoteParsedInput.PrivateKey -> {
                        c.protocol = RemoteConn.PROTO_SFTP
                        c.port = 22
                        c.path = "/"
                        c.privateKey = normalizeKeyText(parsed.keyText)
                    }
                    is RemoteParsedInput.Invalid -> {
                        // 输入不完整时不预填，用户自己填
                    }
                }
            }
            is WizardUi.Login -> {
                c.protocol = w.base.protocol
                c.host = w.base.host
                c.port = w.base.port
                c.path = w.base.path
                c.https = w.base.https
                c.user = w.base.user
                c.password = w.base.password
                c.privateKey = w.base.privateKey
                if (w.needAddress && w.address.isNotBlank()) {
                    val parsed = RemoteInputParser.parse(w.address)
                    if (parsed is RemoteParsedInput.Address) {
                        c.host = parsed.host
                        if (parsed.port != null) c.port = parsed.port!!
                        c.path = parsed.path
                    }
                }
                if (w.user.trim().isNotEmpty()) c.user = w.user.trim()
                if (w.useKey) {
                    c.protocol = RemoteConn.PROTO_SFTP
                    c.privateKey = normalizeKeyText(w.keyText)
                    c.password = ""
                } else {
                    c.password = w.password
                    c.privateKey = ""
                }
            }
        }
        if (c.port <= 0) c.port = RemoteConn.defaultPort(c.protocol, c.https)
        return c
    }

    /** 向导首页「连接」：解析 → 直连 / 登录页 / 探测。 */
    fun submitWizardInput() {
        val step = wizard as? WizardUi.Input ?: return
        if (step.busy) return
        val text = step.text.trim()
        if (text.isEmpty()) {
            wizard = step.copy(error = "请输入服务器地址或私钥")
            return
        }
        when (val parsed = RemoteInputParser.parse(text)) {
            is RemoteParsedInput.Invalid -> {
                wizard = step.copy(error = parsed.message)
            }
            is RemoteParsedInput.PrivateKey -> {
                val base = RemoteConn()
                base.protocol = RemoteConn.PROTO_SFTP
                base.port = 22
                base.path = "/"
                val key = normalizeKeyText(parsed.keyText)
                base.privateKey = key
                wizard = WizardUi.Login(
                    base = base,
                    summary = "已识别到 SSH 私钥，请填写服务器地址和用户名",
                    needAddress = true,
                    backText = step.text,
                    useKey = true,
                    keyText = key,
                )
            }
            is RemoteParsedInput.Address -> {
                val proto = parsed.protocol
                if (proto != null) {
                    val base = connFromAddress(parsed, proto)
                    if (parsed.hasCredentials) {
                        val gen = ++wizardGen
                        wizard = step.copy(busy = true, status = "正在连接…", error = null)
                        startWizardConnect(base, backText = step.text, gen = gen)
                    } else if (proto == RemoteConn.PROTO_WEBDAV) {
                        // WebDAV 可能免登录：先空凭据试一次，401 才回到登录页
                        val gen = ++wizardGen
                        wizard = step.copy(busy = true, status = "正在连接…", error = null)
                        startWizardConnect(base, backText = step.text, gen = gen)
                    } else {
                        wizard = WizardUi.Login(
                            base = base,
                            summary = loginSummary(base),
                            needAddress = false,
                            backText = step.text,
                            user = parsed.user,
                            password = parsed.password,
                        )
                    }
                } else {
                    val gen = ++wizardGen
                    wizard = step.copy(busy = true, status = "正在识别服务器…", error = null)
                    scope.launch {
                        val outcome = withContext(Dispatchers.IO) {
                            RemoteProbe.detect(parsed.host, parsed.port)
                        }
                        if (gen != wizardGen) return@launch
                        val cur = wizard as? WizardUi.Input ?: return@launch
                        if (outcome == null) {
                            wizard = cur.copy(
                                busy = false,
                                status = "",
                                error = "这个地址上没有找到文件服务。确认你和它在同一个 Wi-Fi / 服务已开启；也可点「手动设置」选类型。"
                            )
                            return@launch
                        }
                        val base = RemoteConn()
                        base.protocol = outcome.protocol
                        base.host = parsed.host
                        base.port = outcome.port
                        base.path = parsed.path
                        base.https = outcome.https
                        base.user = parsed.user
                        base.password = parsed.password
                        if (parsed.hasCredentials || !outcome.needsAuth) {
                            wizard = cur.copy(busy = true, status = "正在连接…", error = null)
                            startWizardConnect(base, backText = step.text, gen = gen)
                        } else {
                            wizard = WizardUi.Login(
                                base = base,
                                summary = loginSummary(base),
                                needAddress = false,
                                backText = step.text,
                                user = parsed.user,
                                password = parsed.password,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun connFromAddress(a: RemoteParsedInput.Address, protocol: String): RemoteConn {
        val c = RemoteConn()
        c.protocol = protocol
        c.host = a.host
        c.port = a.port ?: RemoteConn.defaultPort(protocol, a.https)
        c.path = a.path
        c.user = a.user
        c.password = a.password
        c.https = a.https && protocol == RemoteConn.PROTO_WEBDAV
        return c
    }

    private fun loginSummary(conn: RemoteConn): String {
        val host = conn.host ?: ""
        return "$host 是 ${protocolDisplayName(conn.protocol)} 服务器，需要登录"
    }

    private fun isAuthMessage(msg: String): Boolean {
        return msg.contains("认证失败") || msg.contains("认证") || msg.contains("Auth", ignoreCase = true)
    }

    fun wizardLoginAddressChanged(v: String) {
        val w = wizard as? WizardUi.Login ?: return
        if (!w.busy) wizard = w.copy(address = v, error = null)
    }

    fun wizardLoginUserChanged(v: String) {
        val w = wizard as? WizardUi.Login ?: return
        if (!w.busy) wizard = w.copy(user = v, error = null)
    }

    fun wizardLoginPasswordChanged(v: String) {
        val w = wizard as? WizardUi.Login ?: return
        if (!w.busy) wizard = w.copy(password = v, error = null)
    }

    fun wizardLoginKeyChanged(v: String) {
        val w = wizard as? WizardUi.Login ?: return
        if (!w.busy) wizard = w.copy(keyText = v, error = null)
    }

    fun wizardLoginUseKey(useKey: Boolean) {
        val w = wizard as? WizardUi.Login ?: return
        if (!w.busy) wizard = w.copy(useKey = useKey, error = null)
    }

    fun wizardLoadKeyFile(uri: Uri) {
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    context.contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(Charsets.UTF_8)
                    }
                } catch (t: Throwable) {
                    null
                }
            }
            val cur = wizard as? WizardUi.Login ?: return@launch
            if (text.isNullOrBlank()) {
                toast("读取密钥文件失败")
            } else {
                wizard = cur.copy(keyText = text, useKey = true, error = null)
            }
        }
    }

    /** 登录页「连接」：SFTP 支持密码 / 密钥（或密钥首页补地址），校验通过后自动保存并进入浏览。 */
    fun submitWizardLogin() {
        val step = wizard as? WizardUi.Login ?: return
        if (step.busy) return
        val conn = duplicate(step.base)
        var user = step.user.trim()
        var pass = step.password
        if (step.needAddress) {
            val rawAddr = step.address.trim()
            if (rawAddr.isEmpty()) {
                wizard = step.copy(error = "请输入服务器地址")
                return
            }
            when (val p = RemoteInputParser.parse(rawAddr)) {
                is RemoteParsedInput.Invalid -> {
                    wizard = step.copy(error = p.message)
                    return
                }
                is RemoteParsedInput.PrivateKey -> {
                    wizard = step.copy(error = "这里请填服务器地址，私钥填在下方")
                    return
                }
                is RemoteParsedInput.Address -> {
                    if (p.protocol != null && p.protocol != RemoteConn.PROTO_SFTP) {
                        wizard = step.copy(error = "密钥登录仅支持 SFTP 地址")
                        return
                    }
                    conn.host = p.host
                    conn.protocol = RemoteConn.PROTO_SFTP
                    conn.port = p.port ?: 22
                    conn.path = p.path
                    conn.https = false
                    if (user.isEmpty() && p.user.isNotEmpty()) user = p.user
                    if (pass.isEmpty() && p.password.isNotEmpty()) pass = p.password
                }
            }
        }
        conn.host = (conn.host ?: "").trim()
        if (conn.host.isEmpty()) {
            wizard = step.copy(error = "请输入服务器地址")
            return
        }
        conn.protocol = normalizeProtocol(conn.protocol)
        if (conn.port <= 0) conn.port = RemoteConn.defaultPort(conn.protocol, conn.https)
        conn.path = RemotePath.normalize(conn.path)
        conn.https = conn.https && conn.protocol == RemoteConn.PROTO_WEBDAV
        conn.name = ""
        if (conn.protocol == RemoteConn.PROTO_SFTP) {
            if (user.isEmpty()) {
                wizard = step.copy(user = user, error = "请输入用户名")
                return
            }
            if (step.useKey) {
                val key = normalizeKeyText(step.keyText)
                if (key.isEmpty()) {
                    wizard = step.copy(error = "请粘贴私钥文本或选择密钥文件")
                    return
                }
                conn.privateKey = key
                conn.password = ""
            } else {
                conn.privateKey = ""
                conn.password = pass
            }
            conn.user = user
        } else {
            conn.privateKey = ""
            conn.user = user
            conn.password = pass
        }
        val gen = ++wizardGen
        wizard = step.copy(busy = true, error = null)
        startWizardConnect(conn, backText = step.backText, gen = gen)
    }

    /** 后台校验（打开 + 列一次起始目录 + 关闭）：成功自动保存并直接进入该连接浏览页。 */
    private fun startWizardConnect(conn: RemoteConn, backText: String, gen: Int) {
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                var probe: RemoteFs? = null
                try {
                    probe = RemoteFsFactory.open(conn)
                    probe.list(RemotePath.normalize(conn.path))
                    null
                } catch (e: RemoteException) {
                    android.util.Log.w("RemoteWizard", "connect failed: " + e.message, e)
                    friendly(e)
                } catch (t: Throwable) {
                    android.util.Log.w("RemoteWizard", "connect failed (throwable)", t)
                    friendly(t)
                } finally {
                    if (probe != null) runCatching { probe.close() }
                }
            }
            if (gen != wizardGen) return@launch
            if (err == null) {
                finishWizardConnect(conn)
                return@launch
            }
            val cur = wizard
            val auth = isAuthMessage(err)
            if (cur is WizardUi.Login) {
                val msg = when {
                    auth && cur.useKey -> "用户名或私钥不正确，请检查后重试"
                    auth -> "用户名或密码不对，请检查后重试"
                    else -> err
                }
                wizard = cur.copy(busy = false, error = msg)
                return@launch
            }
            if (auth) {
                val base = duplicate(conn)
                val useKey = !base.privateKey.isNullOrBlank()
                val anonymous = (base.user ?: "").isEmpty() && (base.password ?: "").isEmpty() && !useKey
                wizard = WizardUi.Login(
                    base = base,
                    summary = loginSummary(base),
                    needAddress = false,
                    backText = backText,
                    user = base.user ?: "",
                    password = if (useKey) "" else (base.password ?: ""),
                    useKey = useKey,
                    keyText = normalizeKeyText(base.privateKey ?: ""),
                    error = when {
                        useKey -> "用户名或私钥不正确，请检查后重试"
                        anonymous -> "该服务器需要登录，请输入用户名和密码"
                        else -> "用户名或密码不对，请检查后重试"
                    }
                )
            } else {
                wizard = WizardUi.Input(text = backText, busy = false, status = "", error = "连接失败：$err")
            }
        }
    }

    /** 向导连接成功：默认名「host (协议)」→ 自动保存进连接列表 → 直接进入该连接的浏览页。 */
    private fun finishWizardConnect(conn: RemoteConn) {
        wizardGen++
        val c = duplicate(conn)
        c.id = ""
        c.host = (c.host ?: "").trim()
        c.protocol = normalizeProtocol(c.protocol)
        if (c.port <= 0) c.port = RemoteConn.defaultPort(c.protocol, c.https)
        c.path = RemotePath.normalize(c.path)
        if (c.user == null) c.user = ""
        if (c.password == null) c.password = ""
        if (c.privateKey == null) c.privateKey = ""
        c.https = c.https && c.protocol == RemoteConn.PROTO_WEBDAV
        if (c.protocol != RemoteConn.PROTO_SFTP || c.privateKey.isNullOrBlank()) c.privateKey = ""
        // 已有同一连接（同协议/主机/端口/用户/路径/HTTPS）就复用，别向导每连一次就多一条重复
        val existing = loadConns().firstOrNull {
            it.protocol == c.protocol && it.host == c.host && it.port == c.port &&
                (it.user ?: "") == (c.user ?: "") &&
                RemotePath.normalize(it.path) == c.path && it.https == c.https
        }
        if (existing != null) c.id = existing.id
        if (c.name.isNullOrBlank()) {
            c.name = existing?.name?.takeIf { it.isNotBlank() }
                ?: "${c.host} (${protocolDisplayName(c.protocol)})"
        }
        val saved = upsertConn(c)
        wizard = null
        dialog = null
        toast("已连接并保存")
        openBrowse(saved)
    }

    // ───────────────────────── 浏览 ─────────────────────────

    fun openBrowse(conn: RemoteConn) {
        loadGen++
        wizard = null
        activeConn = conn
        sortMode = 0
        currentPath = RemotePath.normalize(conn.path)
        entries = emptyList()
        selectedPaths = emptySet()
        loadError = null
        loading = false
        dialog = null
        pendingConfirm = null
        loadDir(currentPath)
    }

    fun closeBrowse() {
        loadGen++
        activeConn = null
        entries = emptyList()
        loading = false
        loadError = null
        selectedPaths = emptySet()
        dialog = null
        pendingConfirm = null
        conns = loadConns()
        scope.launch {
            mutex.withLock {
                val old = fs
                fs = null
                fsConnId = null
                if (old != null) {
                    withContext(Dispatchers.IO) { runCatching { old.close() } }
                }
            }
        }
    }

    fun refresh() {
        if (activeConn == null || loading) return
        loadDir(currentPath)
    }

    fun loadDir(path: String) {
        val conn = activeConn ?: return
        val gen = ++loadGen
        val target = RemotePath.normalize(path)
        val sameDir = target == currentPath
        currentPath = target
        if (!sameDir) entries = emptyList()
        selectedPaths = emptySet()
        loading = true
        loadError = null
        scope.launch {
            val result = runFs(conn) { it.list(target) }
            if (gen != loadGen || activeConn?.id != conn.id) return@launch
            loading = false
            result.onSuccess { list ->
                entries = sortEntries(list ?: emptyList(), sortMode)
                loadError = null
            }.onFailure { e ->
                entries = emptyList()
                loadError = "连接失败：" + friendly(e)
            }
        }
    }

    fun enterDir(entry: RemoteEntry) {
        if (entry.isDir) loadDir(entry.path)
    }

    fun crumbClick(path: String) {
        if (path != currentPath) loadDir(path)
    }

    fun goUp() {
        val conn = activeConn ?: return
        val start = RemotePath.normalize(conn.path)
        if (currentPath == start) return
        val parent = RemotePath.parent(currentPath)
        loadDir(if (parent == currentPath) start else parent)
    }

    fun onEntryTap(entry: RemoteEntry) {
        if (progress != null) return
        if (selectedPaths.isNotEmpty()) {
            toggleSelect(entry)
            return
        }
        if (entry.isDir) {
            enterDir(entry)
        } else {
            downloadEntries(listOf(entry))
        }
    }

    fun onEntryLongPress(entry: RemoteEntry) {
        if (progress != null) return
        if (!selectedPaths.contains(entry.path)) {
            selectedPaths = selectedPaths + entry.path
        }
    }

    fun toggleSelect(entry: RemoteEntry) {
        selectedPaths = if (selectedPaths.contains(entry.path)) {
            selectedPaths - entry.path
        } else {
            selectedPaths + entry.path
        }
    }

    fun clearSelection() {
        selectedPaths = emptySet()
    }

    fun selectedEntries(): List<RemoteEntry> = entries.filter { selectedPaths.contains(it.path) }

    fun openSort() {
        dialog = RemoteDialog.Sort(sortMode)
    }

    fun applySortMode(mode: Int) {
        sortMode = mode
        entries = sortEntries(entries, mode)
        dialog = null
    }

    private fun sortEntries(list: List<RemoteEntry>, mode: Int): List<RemoteEntry> {
        val cmp = Comparator<RemoteEntry> { a, b ->
            if (a.isDir != b.isDir) return@Comparator if (a.isDir) -1 else 1
            when (mode) {
                1 -> b.mtime.compareTo(a.mtime)
                2 -> b.size.compareTo(a.size)
                else -> a.name.compareTo(b.name, ignoreCase = true)
            }
        }
        return list.sortedWith(cmp)
    }

    // ───────────────────────── 目录内操作 ─────────────────────────

    fun openNewFolder() {
        if (progress != null || loading) return
        renameTargetPath = null
        dialogNonce++
        dialog = RemoteDialog.Input(
            RemoteInputPurpose.NEW_FOLDER, "新建文件夹", "新建文件夹", null, dialogNonce
        )
    }

    fun openRename() {
        if (progress != null || loading) return
        val sel = selectedEntries()
        if (sel.size != 1) return
        renameTargetPath = sel[0].path
        dialogNonce++
        dialog = RemoteDialog.Input(
            RemoteInputPurpose.RENAME, "重命名", sel[0].name, null, dialogNonce
        )
    }

    fun submitInput(text: String?) {
        val d = dialog as? RemoteDialog.Input ?: return
        val name = (text ?: "").trim()
        val invalid = when {
            name.isEmpty() -> "请输入名称"
            name == "." || name == ".." -> "名称无效"
            name.contains("/") || name.contains("\\") -> "名称不能包含 /"
            else -> null
        }
        if (invalid != null) {
            dialog = d.copy(error = invalid)
            return
        }
        when (d.purpose) {
            RemoteInputPurpose.RENAME -> {
                val targetPath = renameTargetPath
                val old = entries.firstOrNull { it.path == targetPath }
                if (old != null && name == old.name) {
                    dialog = null
                    renameTargetPath = null
                    return
                }
                if (entries.any { it.name == name && it.path != targetPath }) {
                    dialog = d.copy(error = "该名称已存在")
                    return
                }
                dialog = null
                renameTargetPath = null
                if (targetPath != null) renameEntry(old?.name ?: RemotePath.name(targetPath), targetPath, name)
            }
            RemoteInputPurpose.NEW_FOLDER -> {
                if (entries.any { it.name == name }) {
                    dialog = d.copy(error = "该名称已存在")
                    return
                }
                dialog = null
                createFolder(name)
            }
        }
    }

    private fun createFolder(name: String) {
        val conn = activeConn ?: return
        val dir = currentPath
        val token = ++opToken
        progress = RemoteProgress("正在新建…", name, 0, 0, true)
        scope.launch {
            val result = runFs(conn) { it.mkdir(RemotePath.join(dir, name)) }
            if (token != opToken) return@launch
            progress = null
            result.onSuccess {
                toast("已新建文件夹")
                loadDir(dir)
            }.onFailure {
                toast("新建失败：" + friendly(it))
            }
        }
    }

    private fun renameEntry(oldName: String, fromPath: String, newName: String) {
        val conn = activeConn ?: return
        val dir = currentPath
        val token = ++opToken
        progress = RemoteProgress("正在重命名…", oldName, 0, 0, true)
        scope.launch {
            val result = runFs(conn) { it.rename(fromPath, RemotePath.join(dir, newName)) }
            if (token != opToken) return@launch
            progress = null
            result.onSuccess {
                selectedPaths = emptySet()
                toast("已重命名")
                loadDir(dir)
            }.onFailure {
                toast("重命名失败：" + friendly(it))
            }
        }
    }

    fun requestDeleteSelection() {
        if (progress != null) return
        val sel = selectedEntries()
        if (sel.isEmpty()) return
        dialog = RemoteDialog.Confirm(
            "删除",
            "确定删除选中的 ${sel.size} 项？此操作不可撤销。",
            "删除"
        )
        pendingConfirm = { deleteEntries(sel) }
    }

    private fun deleteEntries(list: List<RemoteEntry>) {
        if (progress != null) return
        val conn = activeConn ?: return
        val dir = currentPath
        val token = ++opToken
        progress = RemoteProgress("正在删除…", list.firstOrNull()?.name ?: "", 0, 0, true)
        scope.launch {
            var failure: String? = null
            var done = 0
            try {
                for (e in list) {
                    if (token == opToken) {
                        progress = RemoteProgress("正在删除…", e.name, 0, 0, true)
                    }
                    val result = runFs(conn) { f -> f.delete(e.path, e.isDir) }
                    val err = result.exceptionOrNull()
                    if (err != null) throw err
                    done++
                }
            } catch (t: Throwable) {
                failure = friendly(t)
            }
            if (token != opToken) return@launch
            progress = null
            selectedPaths = emptySet()
            if (failure != null) toast("删除失败：$failure") else toast("已删除 $done 项")
            loadDir(dir)
        }
    }

    // ───────────────────────── 下载 ─────────────────────────

    fun downloadSelected() {
        val sel = selectedEntries()
        if (sel.isEmpty()) return
        downloadEntries(sel)
    }

    fun downloadEntries(list: List<RemoteEntry>) {
        if (progress != null) return
        val conn = activeConn ?: return
        val fromDir = currentPath
        val files = list.filter { !it.isDir }
        if (files.isEmpty()) {
            toast("暂不支持下载文件夹")
            return
        }
        if (files.size < list.size) toast("文件夹已跳过，仅下载文件")
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            toast("请先授予文件管理权限")
            return
        }

        val token = ++opToken
        val baseName = safeDirName(conn.displayName())
        val relDir = relativeDir(conn, fromDir)
        val root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "FileBoxRemote")
        val destRoot = if (relDir.isEmpty()) File(root, baseName) else File(File(root, baseName), relDir)
        val totalBytes = files.sumOf { if (it.size > 0) it.size else 0L }
        val knownTotal = totalBytes > 0
        val title = "正在下载…"
        progress = RemoteProgress(title, files[0].name, 0, 1000, !knownTotal)

        scope.launch {
            var failure: String? = null
            var lastOut: File? = null
            var baseDone = 0L
            try {
                for ((idx, e) in files.withIndex()) {
                    val msg = if (files.size > 1) "${idx + 1}/${files.size}  ${e.name}" else e.name
                    if (token == opToken) {
                        val permille = if (knownTotal) ((baseDone * 1000) / totalBytes).toInt().coerceIn(0, 1000) else 0
                        progress = RemoteProgress(title, msg, permille, 1000, !knownTotal)
                    }
                    if (!destRoot.exists()) destRoot.mkdirs()
                    val out = File(destRoot, e.name)
                    val part = File(destRoot, e.name + ".part")
                    if (part.exists()) part.delete()
                    val baseBytes = baseDone
                    val result = runFs(conn) { f ->
                        f.download(e.path, part) { done, _ ->
                            val overall = baseBytes + Math.max(0L, done)
                            val permille = if (knownTotal) ((overall * 1000) / totalBytes).toInt().coerceIn(0, 1000) else 0
                            scope.launch {
                                if (token == opToken && progress != null) {
                                    progress = RemoteProgress(title, msg, permille, 1000, !knownTotal)
                                }
                            }
                        }
                    }
                    val err = result.exceptionOrNull()
                    if (err != null) {
                        runCatching { part.delete() }
                        throw err
                    }
                    if (out.exists()) out.delete()
                    if (!part.renameTo(out)) {
                        part.copyTo(out, overwrite = true)
                        part.delete()
                    }
                    if (e.mtime > 0) out.setLastModified(e.mtime)
                    lastOut = out
                    baseDone += if (e.size > 0) e.size else out.length()
                }
            } catch (t: Throwable) {
                failure = friendly(t)
            }
            if (token != opToken) return@launch
            progress = null
            if (failure != null) {
                toast("下载失败：$failure")
            } else {
                selectedPaths = emptySet()
                if (files.size == 1 && lastOut != null) {
                    toast("已下载：" + displayPath(lastOut))
                } else {
                    val rel = if (relDir.isEmpty()) baseName else "$baseName/$relDir"
                    toast("已下载 ${files.size} 个文件到 Download/FileBoxRemote/$rel")
                }
            }
        }
    }

    private fun relativeDir(conn: RemoteConn, dir: String): String {
        val base = RemotePath.normalize(conn.path)
        val p = RemotePath.normalize(dir)
        return when {
            p == base -> ""
            base == "/" -> p.trimStart('/')
            p.startsWith("$base/") -> p.substring(base.length + 1)
            else -> p.trimStart('/')
        }
    }

    private fun safeDirName(name: String?): String {
        val s = (name ?: "").replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        return if (s.isEmpty() || s == "." || s == "..") "remote" else s
    }

    private fun displayPath(file: File): String {
        val root = Environment.getExternalStorageDirectory()?.absolutePath ?: return file.absolutePath
        val abs = file.absolutePath
        return if (abs.startsWith("$root/")) abs.substring(root.length + 1) else abs
    }

    // ───────────────────────── 上传（从远程页选本地文件） ─────────────────────────

    fun uploadUris(uris: List<Uri>) {
        if (uris.isEmpty() || progress != null) return
        val conn = activeConn ?: return
        val dir = currentPath
        val token = ++opToken
        val title = "正在上传…"
        progress = RemoteProgress(title, "准备中…", 0, 0, true)

        scope.launch {
            var failure: String? = null
            var uploaded = 0
            val temps = ArrayList<File>()
            val cacheDir = File(context.cacheDir, "remote_upload")
            try {
                val items = withContext(Dispatchers.IO) {
                    val out = ArrayList<Pair<File, String>>()
                    cacheDir.mkdirs()
                    for ((i, uri) in uris.withIndex()) {
                        val resolved = resolveDisplayName(uri)
                        val name = (resolved ?: ("upload_" + System.currentTimeMillis() + "_" + i))
                            .replace('/', '_')
                            .replace('\\', '_')
                            .ifEmpty { "upload_$i" }
                        val tmp = File(cacheDir, "${System.currentTimeMillis()}_${i}_$name")
                        val input = context.contentResolver.openInputStream(uri)
                            ?: throw java.io.IOException("无法读取所选文件")
                        input.use { src ->
                            tmp.outputStream().use { dst -> src.copyTo(dst) }
                        }
                        temps.add(tmp)
                        out.add(tmp to name)
                    }
                    out
                }
                val totalBytes = items.sumOf { it.first.length() }
                val knownTotal = totalBytes > 0
                var base = 0L
                for ((idx, item) in items.withIndex()) {
                    val tmp = item.first
                    val name = item.second
                    val msg = "${idx + 1}/${items.size}  $name"
                    if (token == opToken) {
                        val permille = if (knownTotal) ((base * 1000) / totalBytes).toInt().coerceIn(0, 1000) else 0
                        progress = RemoteProgress(title, msg, permille, 1000, !knownTotal)
                    }
                    val baseBytes = base
                    val fsize = tmp.length()
                    val remote = RemotePath.join(dir, name)
                    val result = runFs(conn) { f ->
                        f.upload(tmp, remote) { done, _ ->
                            val overall = baseBytes + Math.max(0L, done)
                            val permille = if (knownTotal) ((overall * 1000) / totalBytes).toInt().coerceIn(0, 1000) else 0
                            scope.launch {
                                if (token == opToken && progress != null) {
                                    progress = RemoteProgress(title, msg, permille, 1000, !knownTotal)
                                }
                            }
                        }
                    }
                    val err = result.exceptionOrNull()
                    if (err != null) throw err
                    base += fsize
                    uploaded++
                }
            } catch (t: Throwable) {
                failure = friendly(t)
            } finally {
                withContext(Dispatchers.IO) {
                    for (f in temps) runCatching { f.delete() }
                }
            }
            if (token != opToken) return@launch
            progress = null
            if (failure != null) {
                toast("上传失败：$failure")
            } else {
                toast("已上传 $uploaded 个文件")
            }
            if (uploaded > 0) loadDir(dir)
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val v = c.getString(idx)
                        if (!v.isNullOrBlank()) return v
                    }
                }
            }
        } catch (_: Exception) {
        }
        val last = uri.lastPathSegment
        return if (last.isNullOrBlank()) null else last.substringAfterLast('/')
    }

    // ───────────────────────── 对话框 / 返回 / 生命周期 ─────────────────────────

    fun dismissDialog() {
        dialog = null
        pendingConfirm = null
        renameTargetPath = null
    }

    fun confirmDialog() {
        val d = dialog
        if (d is RemoteDialog.Confirm) {
            val action = pendingConfirm
            dialog = null
            pendingConfirm = null
            action?.invoke()
        }
    }

    fun handleBack() {
        if (progress != null) return
        if (dialog != null) {
            dismissDialog()
            return
        }
        if (wizard != null) {
            wizardBack()
            return
        }
        if (selectedPaths.isNotEmpty()) {
            clearSelection()
            return
        }
        val conn = activeConn
        if (conn != null) {
            val start = RemotePath.normalize(conn.path)
            if (currentPath != start) {
                goUp()
            } else {
                closeBrowse()
            }
            return
        }
        onExit()
    }

    fun destroy() {
        loadGen++
        wizardGen++
        val old = fs
        fs = null
        fsConnId = null
        scope.cancel()
        if (old != null) {
            Thread { runCatching { old.close() } }.start()
        }
    }

    // ───────────────────────── FS 串行通道 ─────────────────────────

    private fun ensureFs(conn: RemoteConn): RemoteFs {
        val id = conn.id ?: ""
        val cur = fs
        if (cur != null && fsConnId == id) return cur
        if (cur != null) runCatching { cur.close() }
        fs = null
        fsConnId = null
        val opened = RemoteFsFactory.open(conn)
        fs = opened
        fsConnId = id
        return opened
    }

    private suspend fun <T> runFs(conn: RemoteConn, block: (RemoteFs) -> T): Result<T> =
        withContext(Dispatchers.IO) {
            try {
                mutex.withLock {
                    val f = ensureFs(conn)
                    Result.success(block(f))
                }
            } catch (e: RemoteException) {
                Result.failure(e)
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
}

/** 面包屑一段：label 显示名，path 跳转目标远端绝对路径。 */
data class RemoteCrumb(val label: String, val path: String)

/** 连接起始路径为根，当前路径拆成可点的面包屑列表。 */
fun buildRemoteCrumbs(conn: RemoteConn, currentPath: String): List<RemoteCrumb> {
    val start = RemotePath.normalize(conn.path)
    val current = RemotePath.normalize(currentPath)
    val list = ArrayList<RemoteCrumb>()
    list.add(RemoteCrumb(conn.displayName() ?: conn.host ?: "远程", start))
    if (current == start) return list
    val rel = when {
        start == "/" -> current.trimStart('/')
        current.startsWith("$start/") -> current.substring(start.length + 1)
        else -> ""
    }
    if (rel.isEmpty()) return list
    var acc = start
    for (seg in rel.split('/')) {
        if (seg.isEmpty()) continue
        acc = RemotePath.join(acc, seg)
        list.add(RemoteCrumb(seg, acc))
    }
    return list
}

/** 与本地相同的格式：1.2 MB / 0.0 B。 */
fun formatRemoteSize(bytes: Long): String {
    val units = arrayOf("B", "KB", "MB", "GB")
    var i = 0
    var s = bytes.toDouble()
    while (s >= 1024 && i < units.size - 1) {
        s /= 1024.0
        i++
    }
    return String.format(Locale.getDefault(), "%.1f %s", s, units[i])
}

/** 与本地相同的时间格式：yyyy-MM-dd HH:mm。 */
fun formatRemoteDate(ms: Long): String {
    return java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(java.util.Date(ms))
}
