package io.github.taverndroid

import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL

/** 管理 SillyTavern 的 Node.js 进程。每个 app 进程只有一个。 */
object ServerController {
    sealed interface State {
        data object Stopped : State
        data class Preparing(val message: String, val progress: Float?) : State
        data object Starting : State
        /** [run] changes on every server start, so pages from an earlier run (stale CSRF token) get reloaded. */
        data class Running(val url: String, val run: Int) : State
        data class Failed(val message: String) : State
    }

    private const val TAG = "Jiuguan"
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, t -> Log.e(TAG, "background task failed", t) }
    )
    private val _state = MutableStateFlow<State>(State.Stopped)
    val state: StateFlow<State> = _state.asStateFlow()

    val log = LogBuffer(4000)

    @Volatile private var process: Process? = null
    @Volatile private var stopRequested = false
    @Volatile private var pidFile: File? = null
    private var runCounter = 0
    private var job: Job? = null

    val isActive: Boolean get() = job?.isActive == true

    fun localUrl(context: Context) = "http://127.0.0.1:${Prefs(context).port}/"

    @Synchronized
    fun start(context: Context) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        stopRequested = false
        job = scope.launch { runServer(app) }
    }

    /** Sends SIGTERM (SillyTavern shuts down cleanly), then kills it if it lingers. */
    suspend fun stop() {
        stopRequested = true
        val p = process
        if (p != null) {
            withContext(Dispatchers.IO) {
                p.destroy()
                // Process.waitFor(timeout) needs API 26; poll instead.
                val deadline = System.currentTimeMillis() + 5000
                while (p.isRunning() && System.currentTimeMillis() < deadline) Thread.sleep(100)
                if (p.isRunning()) p.destroyForcibly()
            }
        }
        job?.join()
        _state.value = State.Stopped
    }

    fun stopAsync() {
        scope.launch { stop() }
    }

    /**
     * 立刻、同步地结束服务器（从最近任务里划掉 app 时用）：先 SIGTERM，最多等 [graceMs]，再强制结束。
     */
    fun shutdownNow(graceMs: Long = 2500) {
        stopRequested = true
        job?.cancel()
        val p = process
        if (p != null) {
            p.destroy()
            val deadline = System.currentTimeMillis() + graceMs
            while (p.isRunning() && System.currentTimeMillis() < deadline) Thread.sleep(50)
            if (p.isRunning()) p.destroyForcibly()
        }
        process = null
        pidFile?.delete() // 正常结束的，下次启动就不用再清理残留进程
        _state.value = State.Stopped
    }

    fun restart(context: Context) {
        val app = context.applicationContext
        scope.launch {
            stop()
            start(app)
        }
    }

    private suspend fun runServer(context: Context) {
        val paths = StPaths(context)
        val prefs = Prefs(context)
        pidFile = paths.pidFile
        try {
            _state.value = State.Preparing(tr("Checking SillyTavern's files…", "正在检查 SillyTavern 文件…"), null)
            Installer(context, paths).ensureInstalled { message, fraction ->
                _state.value = State.Preparing(message, fraction)
            }

            val port = prefs.port
            val lan = prefs.lanAccess
            // 上次没有正常退出，可能还留着服务器进程：先清理掉
            if (killStale(paths)) delay(800)
            if (!portAvailable(port, lan)) {
                _state.value = State.Failed(
                    tr("Another program is using port $port (SillyTavern in Termux, for example). Close it, or choose another port in the app's settings under System → Server.",
                        "端口 $port 被别的程序占用了（比如 Termux 里还开着 SillyTavern）。请先关掉它，或者在 App 设置 → 系统 → 服务器 里换一个端口。")
                )
                return
            }

            val crashes = ArrayDeque<Long>()
            while (true) {
                _state.value = State.Starting
                rotateLog(paths)
                // 不清空：导入、升级的过程和上次崩溃的输出都留着，只加一条分隔线
                log.add("———— ${tr("SillyTavern starts", "酒馆启动")} ${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())} ————")
                val startedAt = System.currentTimeMillis()
                // 准备阶段（解压等）用户已经要求停止的话，就不要再启动了
                if (stopRequested) {
                    _state.value = State.Stopped
                    return
                }
                val p = buildProcess(paths, prefs, port, lan).start()
                process = p
                if (stopRequested) p.destroy()
                val pumping = scope.launch { pumpOutput(p, paths.serverLog) }

                val url = "http://127.0.0.1:$port/"
                val login = LocalLogin.header(prefs.lanUser, prefs.lanPassword)
                while (p.isRunning()) {
                    if (probe(url, login)) {
                        _state.value = State.Running(url, ++runCounter)
                        break
                    }
                    delay(400)
                }
                val code = withContext(Dispatchers.IO) { p.waitFor() }
                pumping.join()
                process = null
                paths.pidFile.delete()
                if (stopRequested) {
                    _state.value = State.Stopped
                    return
                }

                // Unexpected exit. SIGKILL (137) is almost always Android's out-of-memory killer, e.g. when
                // large local models (captioning, embeddings) don't fit next to everything else. Restart a
                // few times so the user is not left on an error screen; give up if it keeps crashing.
                val now = System.currentTimeMillis()
                crashes.addLast(now)
                while (crashes.isNotEmpty() && now - crashes.first() > 10 * 60_000) crashes.removeFirst()
                val reason = if (code == 137) tr("ended by the system, most likely because the phone ran out of memory", "被系统结束，多半是手机内存不够了")
                else tr("exit code $code", "退出码 $code")
                if (now - startedAt >= 20_000 && crashes.size <= 3) {
                    log.add(tr("[app] SillyTavern stopped ($reason), restarting…", "[酒馆] SillyTavern 停止了（$reason），正在重启…"))
                    _state.value = State.Preparing(tr("SillyTavern stopped ($reason), restarting…", "SillyTavern 停止了（$reason），正在重启…"), null)
                    delay(1500)
                    if (stopRequested) {
                        _state.value = State.Stopped
                        return
                    }
                    continue
                }
                _state.value = State.Failed(tr("SillyTavern stopped unexpectedly ($reason). The log says more.", "SillyTavern 意外停止了（$reason）。详细原因请看日志。"))
                return
            }
        } catch (e: CancellationException) {
            process?.destroy()
            process = null
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "server failed", t)
            log.add("[app] ${t.javaClass.simpleName}: ${t.message}")
            process?.destroy()
            process = null
            _state.value = State.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    private fun buildProcess(paths: StPaths, prefs: Prefs, port: Int, lan: Boolean): ProcessBuilder {
        val command = mutableListOf(paths.node.absolutePath)
        // plugins/ 和 third-party/ 是指向共享目录的链接。不加这个的话 Node 会顺着链接找依赖，
        // 服务端插件里 import 'express' 之类 SillyTavern 自带的包就找不到了。
        command += "--preserve-symlinks"
        if (prefs.nodeHeapMb > 0) command += "--max-old-space-size=${prefs.nodeHeapMb}"
        command += listOf(
            "--require", paths.preload.absolutePath,
            "server.js",
            "--configPath", paths.config.absolutePath,
            "--dataRoot", paths.data.absolutePath,
            "--port", port.toString(),
            "--listen", lan.toString(),
            "--browserLaunchEnabled", "false",
            "--heartbeatInterval", "0",
        )
        if (lan) {
            // Other devices must authenticate; the in-app WebView answers the challenge itself.
            command += listOf("--whitelist", "false", "--basicAuthMode", "true")
        } else {
            // 只在本机 127.0.0.1 监听。从 Termux 导入的 config.yaml 里如果开了 SSL、
            // 基础认证或白名单，在 app 里会导致页面打不开，所以本机模式下统一关掉。
            // SillyTavern's basic auth only works with listen on, so the app's login is checked by
            // the preload instead (LocalLogin / android-preload.cjs).
            command += listOf("--whitelist", "false", "--basicAuthMode", "false")
        }
        command += listOf("--ssl", "false")

        val pb = ProcessBuilder(command).directory(paths.app).redirectErrorStream(true)
        val env = pb.environment()
        env["HOME"] = paths.home.absolutePath
        env["TMPDIR"] = paths.tmp.absolutePath
        env["LD_LIBRARY_PATH"] = paths.nativeDir.absolutePath
        env["PATH"] = "${paths.bin.absolutePath}:/system/bin:/system/xbin"
        env["OPENSSL_CONF"] = paths.opensslConf.absolutePath
        env["SSL_CERT_FILE"] = paths.certs.absolutePath
        env["CURL_CA_BUNDLE"] = paths.certs.absolutePath
        env["GIT_SSL_CAINFO"] = paths.certs.absolutePath
        env["GIT_EXEC_PATH"] = paths.gitCore.absolutePath
        env["GIT_TEMPLATE_DIR"] = paths.gitTemplates.absolutePath
        env["GIT_CONFIG_NOSYSTEM"] = "1"
        env["NODE_ENV"] = "production"
        env["FORCE_COLOR"] = "0"
        env["TAVERNDROID"] = "1"
        env["JIUGUAN_PID_FILE"] = paths.pidFile.absolutePath
        if (prefs.serverPlugins) env["SILLYTAVERN_ENABLESERVERPLUGINS"] = "true"
        if (prefs.clBrowser) env["JIUGUAN_WEBVIEW_CONTROL"] = paths.browserBridge.absolutePath
        // SillyTavern's port asks for a login in both modes (other apps can reach 127.0.0.1): the
        // app's, checked by the preload, in local mode; SillyTavern's own basic auth in LAN mode.
        env.putAll(LocalLogin.serverEnv(lan, port, prefs.lanUser, prefs.lanPassword))
        return pb
    }

    private fun pumpOutput(p: Process, logFile: File) {
        logFile.parentFile?.mkdirs()
        logFile.bufferedWriter().use { writer ->
            try {
                p.inputStream.bufferedReader().useLines { lines ->
                    for (raw in lines) {
                        val line = stripAnsi(raw)
                        log.add(line)
                        writer.write(line)
                        writer.newLine()
                        writer.flush()
                    }
                }
            } catch (_: IOException) {
                // Android closes the pipe when the process is destroyed; that just ends the log.
            }
        }
    }

    private fun rotateLog(paths: StPaths) {
        if (paths.serverLog.exists()) {
            paths.previousServerLog.delete()
            paths.serverLog.renameTo(paths.previousServerLog)
        }
    }

    /**
     * 结束上次留下的服务器进程（只认我们自己记下的进程号，而且命令行里要有 server.js）。
     * 真的结束了一个进程时返回 true。
     */
    fun killStale(paths: StPaths): Boolean {
        val pid = paths.pidFile.takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()
        paths.pidFile.delete()
        if (pid == null) return false
        val cmdline = runCatching { File("/proc/$pid/cmdline").readText() }.getOrNull()
        if (cmdline == null || !cmdline.contains("server.js")) return false
        log.add(tr("[app] Ending a server left over from last time ($pid)", "[酒馆] 清理上次残留的服务器进程 $pid"))
        return runCatching { Os.kill(pid, OsConstants.SIGKILL) }.isSuccess
    }

    private fun portAvailable(port: Int, lan: Boolean): Boolean = try {
        ServerSocket().use { socket ->
            socket.reuseAddress = true
            val address = if (lan) InetAddress.getByName("0.0.0.0") else InetAddress.getByName("127.0.0.1")
            socket.bind(InetSocketAddress(address, port))
        }
        true
    } catch (_: Exception) {
        false
    }

    /** Any HTTP response (even a 401) means the server is up. Sends the app's login like every app request. */
    private fun probe(url: String, login: String): Boolean = try {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 1000
        connection.readTimeout = 2000
        connection.requestMethod = "HEAD"
        connection.useCaches = false
        // With user accounts on, "/" redirects to the login page, which redirects back once its
        // auto-login cookie is set. This probe keeps no cookies, so following redirects loops until
        // HttpURLConnection gives up and the app waits forever. A redirect already proves the server is up.
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Connection", "close")
        connection.setRequestProperty("Authorization", login)
        val code = connection.responseCode
        connection.disconnect()
        code > 0
    } catch (_: Exception) {
        false
    }

    private fun Process.isRunning(): Boolean = try {
        exitValue()
        false
    } catch (_: IllegalThreadStateException) {
        true
    }

    // CSI sequences (colors), OSC sequences such as the terminal title (ended by BEL or ESC \), other escapes.
    private val ansi = Regex("\u001B(?:\\[[0-9;?]*[ -/]*[@-~]|\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)|[@-Z\\\\-_])")
    private fun stripAnsi(s: String) = ansi.replace(s, "")
}

/** Thread-safe ring buffer of recent server output, observable through [version]. */
class LogBuffer(private val capacity: Int) {
    private val lines = ArrayDeque<String>()
    val version = MutableStateFlow(0L)

    @Synchronized
    fun add(line: String) {
        if (lines.size == capacity) lines.removeFirst()
        lines.addLast(line)
        version.value++
    }

    @Synchronized
    fun clear() {
        lines.clear()
        version.value++
    }

    @Synchronized
    fun tail(n: Int): List<String> = lines.toList().takeLast(n)

    @Synchronized
    fun all(): List<String> = lines.toList()
}
