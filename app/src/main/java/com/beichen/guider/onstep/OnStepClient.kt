package com.beichen.guider.onstep

import com.beichen.guider.link.OnStepLink
import com.beichen.guider.diagnostics.ConnectionDiagnostics
import com.beichen.guider.diagnostics.ConnectionDiagnostics.IoResult
import com.beichen.guider.diagnostics.ConnectionDiagnostics.MountState
import com.beichen.guider.diagnostics.EquipmentUsage
import com.beichen.guider.diagnostics.EquipmentUsage.Stage
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * OnStep 命令客户端。
 *
 * 协议要点（对照 OnStep 4.24 Command.ino / OnStepX Goto.command.cpp）：
 *  - **查询类**应答以 '#' 收尾（Command.ino:4501 `if (!supress_frame) strcat(reply,"#")`）。
 *  - **数字应答（1=成功 / 0=失败 / :MS 的 0~9）反而不带 '#'**：
 *    Command.ino:4481-4489 里 boolReply 为真时写 "1"/"0" 并 `supress_frame=true`；
 *    :MS 在 2767-2775 同样 `supress_frame=true`；OnStepX 的 Goto.command.cpp 对 :MS
 *    也是 `*suppressFrame = true`。也就是说 :Sr / :Sd / :MS 的真实回包就是一个裸字符。
 *    旧版只按 '#' 断帧，这些回包会永远等不到结束符而超时（星图 GOTO 报「:Sr→无 :Sd→无」），
 *    而且裸字符滞留在缓冲区里，会把后续 :GR 之类的回包粘成 "1114:12:02" 这种脏数据。
 *  - 连续移动命令（:Mw# 等）不回应答，只能靠 :Qw# 之类的停止命令收尾。
 *  - 脉冲导星用大写 G 的 :MGd[n]# 才有 "1"/"0" 应答，小写 :Mg 是静默的。
 *
 * 因为命令是半双工的（一条命令、一条应答），这里用 Mutex 串行化，
 * 避免导星脉冲和状态轮询互相穿插。
 */
class OnStepClient {

    /** 一条正在等待应答的命令；bareNumeric = 这条命令的回包是不带 '#' 的裸数字 */
    private class Pending(
        val deferred: CompletableDeferred<String>,
        val bareNumeric: Boolean,
        val command: String,
    )

    /**
     * 会返回「裸 1/0」或「裸 0~9」的命令前缀（OnStep 4.24 / LX200 通用）。
     * 只列设置类与执行类，查询类（:G…/:A?/:CM/:D）一律不在其中，
     * 避免把 "22:00:00#" 这种以数字开头的正常回包错切成 "2"。
     */
    private val bareNumericPrefixes = arrayOf(
        ":Sr", ":Sd", ":Sa", ":Sz", ":MS", ":MA", ":MN", ":MP",
        ":St", ":Sg", ":SG", ":SL", ":SC", ":SS", ":Sh", ":So", ":SX",
        ":Te", ":Td", ":TQ", ":TL", ":TS", ":TK", ":To", ":Tr", ":Tn",
        ":T1", ":T2", ":T+", ":T-", ":TR",
        ":MG", ":AW", ":A+", ":hP", ":hQ", ":hR",
    )

    private fun expectsBareNumeric(command: String): Boolean {
        val c = command.trim()
        // :FS# 本身是经典固件的慢速档，带目标值才是绝对定位。
        if (c == ":Fp" || c == ":Fc" || (c.startsWith(":FS") && c.drop(3).toIntOrNull() != null)) return true
        if (bareNumericPrefixes.any { c.startsWith(it) }) return true
        // :A1# ~ :A9# 星对齐，同样是 1/0；:A? 回 "mno#" 不在此列
        return c.length == 3 && c[0] == ':' && c[1] == 'A' && c[2] in '1'..'9'
    }

    @Volatile
    private var link: OnStepLink? = null
    // 同一串口对象也可能重连，旧的长操作不能续发命令。
    @Volatile
    private var connectionMarker = Any()
    private val observedPointing = ObservedPointing()
    internal fun lastPointing() = if (isReady()) observedPointing.read(connectionMarker, demoMode) else null
    private val rx = StringBuilder()
    // 应答在 reader 线程上派发，等待者由命令线程写入：必须 volatile，否则 reader 可能读到旧的 null，
    // 把已经到达的应答当作「无等待者」丢掉，表现为「链路已建立但赤道仪没有应答」。
    @Volatile
    private var pending: Pending? = null
    // 没有等待者时到达的应答（例如上一条超时后才到的回包）先存这里，避免与下一次命令错配。
    private val orphan = ArrayList<String>()
    private val mutex = Mutex()

    @Volatile
    var connected: Boolean = false
        private set

    /**
     * 演示模式：命令不发给真实赤道仪，交给 DemoHarness 的模拟赤道仪处理。
     * 这样不接硬件也能把校准 / 导星整套流程点一遍（画面由 DemoHarness 合成）。
     */
    @Volatile
    var demoMode: Boolean = false
        set(value) {
            if (field != value) connectionMarker = Any()
            field = value
        }

    var onLog: ((String) -> Unit)? = null
    var onConnectionChanged: ((Boolean, String?) -> Unit)? = null

    /**
     * 原始收发通道日志（「工具 → 指令监视」用）：
     * 每一行都是真实的「发了什么 / 收到什么 / 往返多少毫秒」，
     * 没回包的超时也会单独标出来——这是判断「指令到底有没有送到赤道仪」的唯一凭据。
     */
    var onIo: ((String) -> Unit)? = null

    @Volatile
    var txCount: Long = 0
        private set
    @Volatile
    var rxCount: Long = 0
        private set
    @Volatile
    var timeoutCount: Long = 0
        private set
    @Volatile
    var lastRttMs: Long = -1
        private set

    val linkName: String
        get() = if (demoMode) "模拟赤道仪" else (link?.displayName ?: "未连接")

    internal val diagnosticTransport: String
        get() = if (demoMode) "DEMO" else ConnectionDiagnostics.transport(link)

    internal fun recordMountUsage(connection: OnStepLink, stage: Stage) {
        if (demoMode || link !== connection) return
        val transport = ConnectionDiagnostics.transport(connection)
        if (transport != "OTHER") EquipmentUsage.mount(transport, stage)
    }

    fun attach(newLink: OnStepLink) {
        detach()
        synchronized(rx) { rx.setLength(0) }
        synchronized(orphan) { orphan.clear() }
        pending = null
        link = newLink
        val attachedAt = System.nanoTime()
        ConnectionDiagnostics.mountLink(newLink, MountState.ATTACH)
        newLink.callback = object : OnStepLink.Callback {
            override fun onData(data: ByteArray) {
                if (link === newLink) handleBytes(data)
            }
            override fun onState(connected: Boolean, message: String?) {
                if (link !== newLink) return
                val changed = this@OnStepClient.connected != connected
                if (changed && !connected) connectionMarker = Any()
                this@OnStepClient.connected = connected
                // 首次连接失败由 open 抛出；主动断开已在 detach 中注销回调。
                if (changed) recordMountUsage(newLink, if (connected) Stage.CONNECTED else Stage.LOST)
                ConnectionDiagnostics.mountLink(newLink, if (connected) MountState.CONNECTED else MountState.DISCONNECTED, attachedAt)
                onConnectionChanged?.invoke(connected, message)
            }
        }
        connected = false
    }

    fun detach() {
        val l = link
        link = null
        connectionMarker = Any()
        connected = false
        if (l != null) ConnectionDiagnostics.mountLink(l, MountState.DETACH)
        try {
            l?.callback = null
            l?.close()
        } catch (_: Exception) {
        }
    }

    fun isReady(): Boolean = demoMode || (link != null && connected)

    /** 多条设置命令只允许在启动本次操作时的连接上执行，排队期间换机也要停止。 */
    internal inner class CommandSession {
        private val marker = connectionMarker
        private val original = link
        private val demo = demoMode
        fun ready() = isReady() && link === original && demoMode == demo && marker === connectionMarker
        suspend fun cmd(command: String, timeoutMs: Long) = exchange(command, timeoutMs, true, this)
        suspend fun quietCmd(command: String, timeoutMs: Long) = exchange(command, timeoutMs, false, this)
        suspend fun write(command: String) = fire(command, this)
    }

    private fun handleBytes(data: ByteArray) {
        synchronized(rx) {
            // 蓝牙/USB 串口常常夹带 CR/LF，OnStep 明确忽略它们；先剔掉，别把 "1\r\n" 当半截回包
            rx.append(String(data, Charsets.US_ASCII).filter { it != '\r' && it != '\n' })

            // 先逐帧剥离回显和空分隔符。一次读取可能同时收到 ":MS#0"。
            // 只把单独剩下的一位数字当作裸应答，不能从迟到的坐标中截取首位。
            val w = pending
            while (rx.isNotEmpty()) {
                val idx = rx.indexOf("#")
                if (idx < 0) {
                    if (w?.bareNumeric == true && !w.deferred.isCompleted && rx.length == 1 && rx[0] in '0'..'9') {
                        val digit = rx.toString()
                        rx.setLength(0)
                        w.deferred.complete(digit)
                    }
                    break
                }
                // OnStep / OnStepX 的 :D 是例外：单独的 '#' 表示 GOTO 结束。
                // 只承认实际收到的空帧；空白、超时、其它指令的可选尾 '#' 仍不能算应答。
                val token = if (idx == 0 && rx.length == 1 && w?.command == MountCmd.IS_MOVING && !w.deferred.isCompleted) {
                    "#"
                } else rx.substring(0, idx).trim()
                rx.delete(0, idx + 1)
                if (token.isEmpty()) continue
                // 部分蓝牙/串口模块会把刚发出去的命令原样回显，它不是应答，别拿去满足等待者
                if (w != null && token == w.command) continue
                if (w != null && !w.deferred.isCompleted) {
                    w.deferred.complete(token)
                } else {
                    synchronized(orphan) { orphan.add(token) }
                    onLog?.invoke("← $token（无等待者）")
                }
            }
        }
    }

    /** 发一条需要应答的命令（不带 '#'，内部补）。超时抛 IOException。 */
    suspend fun cmd(command: String, timeoutMs: Long = 2000): String = exchange(command, timeoutMs, true)

    /** 和 cmd 一样，但不在日志里刷屏（状态轮询用） */
    suspend fun quietCmd(command: String, timeoutMs: Long = 2000): String = exchange(command, timeoutMs, false)

    private suspend fun exchange(
        command: String, timeoutMs: Long, logIt: Boolean, session: CommandSession? = null,
    ): String = mutex.withLock {
        if (session != null && !session.ready()) throw IOException("赤道仪连接已变更")
        val marker = connectionMarker
        val trackPointing = command == OnStepCmd.RA || command == OnStepCmd.DEC
        if (demoMode) {
            val simulated = com.beichen.guider.demo.DemoHarness.handle(command)
            if (simulated != null) {
                if (logIt) onLog?.invoke("→ $command（模拟）")
                txCount++
                rxCount++
                lastRttMs = 0
                ConnectionDiagnostics.mountIo(this, null, command, IoResult.REPLY, simulated = true)
                if (command == OnStepCmd.STATUS) ConnectionDiagnostics.mountStatus(true) { OnStepCmd.parseStatus(simulated) }
                onIo?.invoke("→ $command\n← $simulated    （模拟赤道仪，0ms）")
                if (trackPointing) observedPointing.record(marker, true, command, simulated)
                return@withLock simulated
            }
        }
        val l = link ?: run {
            ConnectionDiagnostics.mountIo(this, null, command, IoResult.OFFLINE)
            throw IOException("未连接赤道仪")
        }
        // 丢弃上一条命令的迟到回包与半截字符，防止本条命令读到别人的答案
        synchronized(rx) { rx.setLength(0) }
        synchronized(orphan) { orphan.clear() }
        val d = CompletableDeferred<String>()
        val bare = expectsBareNumeric(command)
        pending = Pending(d, bare, command)
        if (logIt) onLog?.invoke("→ $command")
        val t0 = SystemClock.elapsedRealtime()
        txCount++
        onIo?.invoke("→ $command")
        var timedOut = false
        try {
            // 关键：socket 写入必须离开主线程，否则 Android 会抛 NetworkOnMainThreadException，
            // 表现为「链路已建立但赤道仪没有应答」——命令其实一条都没发出去。
            withContext(Dispatchers.IO) {
                if (session != null && (!session.ready() || link !== l)) throw IOException("赤道仪连接已变更")
                l.write((command + "#").toByteArray(Charsets.US_ASCII))
            }
            val r = withTimeoutOrNull(timeoutMs) { d.await() }
            if (r == null) {
                timeoutCount++
                timedOut = true
                // 超时时把半截回包清空：尤其是裸 "1"，留着会粘到下一条 :GR 前面
                synchronized(rx) { rx.setLength(0) }
                onIo?.invoke("✖ $command    ${timeoutMs}ms 内没有回包（已写出，但没有收到赤道仪的应答）")
                android.util.Log.i("OnStep", "超时未应答：$command（${timeoutMs}ms）")
                throw IOException("指令超时：$command")
            }
            val rtt = SystemClock.elapsedRealtime() - t0
            rxCount++
            lastRttMs = rtt
            ConnectionDiagnostics.mountIo(this, l, command, IoResult.REPLY, rtt, timeoutMs)
            if (command == OnStepCmd.STATUS) ConnectionDiagnostics.mountStatus(false) { OnStepCmd.parseStatus(r) }
            if (trackPointing) observedPointing.record(marker, false, command, r)
            val display = if (command == MountCmd.IS_MOVING) when (r) {
                "#" -> "#（GOTO 结束）"
                "\u007f" -> "0x7F#（GOTO 中）"
                else -> r
            } else r
            onIo?.invoke("← $display    （往返 ${rtt}ms）")
            r
        } catch (e: Exception) {
            val result = when {
                timedOut -> IoResult.TIMEOUT
                e is kotlinx.coroutines.CancellationException -> IoResult.CANCELLED
                else -> IoResult.FAILED
            }
            ConnectionDiagnostics.mountIo(this, l, command, result, SystemClock.elapsedRealtime() - t0, timeoutMs, e)
            throw e
        } finally {
            pending = null
        }
    }

    /**
     * 发一条不回应答的命令（连续移动 / 停止 / 设置类），只做写入。
     * 没连接、或者写到一半断了，都只记日志不抛异常——这条命令本来就是「发了就算」，
     * 抛出去会把后台协程直接炸掉（之前 stop_capture 就是这么崩的）。
     */
    suspend fun fire(command: String): Boolean = fire(command, null)

    private suspend fun fire(command: String, session: CommandSession?): Boolean {
        if (session != null && !session.ready()) return false
        if (demoMode) {
            com.beichen.guider.demo.DemoHarness.handle(command)
            onLog?.invoke("→ $command（模拟）")
            txCount++
            ConnectionDiagnostics.mountIo(this, null, command, IoResult.WRITTEN, simulated = true)
            onIo?.invoke("→ $command    （模拟赤道仪，这类命令本来就不回应答）")
            return true
        }
        val l = link
        if (l == null || !connected) {
            ConnectionDiagnostics.mountIo(this, l, command, IoResult.OFFLINE)
            onLog?.invoke("! 未连接赤道仪，忽略 $command")
            onIo?.invoke("✖ $command    未连接，没发出去")
            return false
        }
        // 排队、切换 IO 线程或写入途中都可能断开。部分链路只通过 onState 报错。
        fun ensureConnected() {
            if (link !== l || !connected || demoMode || session?.ready() == false) throw IOException("赤道仪已断开或连接已变更")
        }
        return mutex.withLock {
            onLog?.invoke("→ $command")
            txCount++
            onIo?.invoke("→ $command    （不期待应答，只看有没有写成功）")
            val t0 = System.nanoTime()
            try {
                withContext(Dispatchers.IO) {
                    ensureConnected()
                    l.write((command + "#").toByteArray(Charsets.US_ASCII))
                }
                ensureConnected()
                onIo?.invoke("✔ $command    已写出到链路（这类命令固件不回应答）")
                ConnectionDiagnostics.mountIo(this, l, command, IoResult.WRITTEN, (System.nanoTime() - t0) / 1_000_000)
                true
            } catch (e: Exception) {
                val result = if (e is kotlinx.coroutines.CancellationException) IoResult.CANCELLED else IoResult.FAILED
                ConnectionDiagnostics.mountIo(this, l, command, result, (System.nanoTime() - t0) / 1_000_000, error = e)
                onLog?.invoke("! ${e.message}")
                onIo?.invoke("✖ $command 写失败：${e.message}")
                false
            }
        }
    }

    suspend fun safeCmd(command: String, timeoutMs: Long = 2000): String? =
        try {
            cmd(command, timeoutMs)
        } catch (e: Exception) {
            onLog?.invoke("! ${e.message}")
            null
        }

    /**
     * 读取当前脉冲导星速率（倍恒星时），一律走 :GX90# 实读，不猜也不下发 :Rn#。
     * 设备不回或答的不是数字时返回 null，调用方保留上次的值。
     */
    suspend fun queryPulseRateX(): Double? {
        val raw = safeCmd(OnStepCmd.PULSE_RATE) ?: return null
        return OnStepCmd.parsePulseRateX(raw)
    }
}
