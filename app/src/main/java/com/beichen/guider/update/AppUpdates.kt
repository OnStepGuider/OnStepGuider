package com.beichen.guider.update

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.beichen.guider.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Activity-scoped. No background jobs, push notifications or automatic installer launches. */
internal class AppUpdates(
    private val host: ComponentActivity,
    private val observing: () -> Boolean,
) {
    enum class Work { CHECK, DOWNLOAD, VERIFY }

    private val store = UpdateStore(host.applicationContext)
    private val prefs = host.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
    val local = store.installed()
    private val defaultChannel = host.getString(R.string.update_channel)
    var channel by mutableStateOf(Channel.entries.firstOrNull {
        it.id == prefs.getString("channel", defaultChannel)
    } ?: Channel.STABLE)
        private set
    var auto by mutableStateOf(prefs.getBoolean("auto", local.id == APP_ID))
        private set

    // Never reuse a test build's last check or badge on a new installation or channel.
    private val scope get() = "${store.generation}/${channel.id}/${local.code}/${local.signer}"
    var notice by mutableStateOf(prefs.getBoolean("notice/$scope", false))
        private set
    var visible by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set
    var migration by mutableStateOf(false)
        private set
    var offer by mutableStateOf<Release?>(null)
        private set
    var work by mutableStateOf<Work?>(null)
        private set
    var percent by mutableIntStateOf(0)
        private set
    var needsPermission by mutableStateOf(false)
        private set

    private var ready by mutableStateOf<File?>(null)
    val downloaded get() = ready != null
    private var task: Job? = null
    private var automatic = false
    private val idle get() = host.lifecycle.currentState == Lifecycle.State.RESUMED && !observing()
    private val busyMessage = "观测任务进行中，请在导星、拍摄或转动结束后重试。"

    init {
        host.lifecycleScope.launch {
            host.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                try {
                    if (downloaded) refreshPermission()
                    delay(12_000)
                    while (isActive) {
                        if (!visible && work == null && UpdatePolicy.shouldCheck(auto, idle,
                                prefs.getLong("last/$scope", 0), System.currentTimeMillis())) {
                            check(manual = false)
                        }
                        delay(60_000)
                    }
                } finally {
                    cancel("已离开前台，更新任务已停止。")
                }
            }
        }
    }

    fun open() {
        visible = true
        if (notice && offer == null && !migration && work == null) check()
    }

    fun close() {
        visible = false
        cancel()
    }

    fun select(value: Channel) {
        if (value == channel) return
        cancel()
        ready?.delete()
        ready = null
        channel = value
        prefs.edit { putString("channel", value.id) }
        offer = null
        migration = false
        message = ""
        notice = prefs.getBoolean("notice/$scope", false)
        check()
    }

    fun setAutomatic(value: Boolean) {
        auto = value
        prefs.edit { putBoolean("auto", value) }
        if (!auto && automatic) cancel()
    }

    private fun mark(value: Boolean) {
        notice = value
        prefs.edit { putBoolean("notice/$scope", value) }
    }

    fun ignore() {
        val next = offer ?: return
        prefs.edit { putString("ignore/${channel.id}", next.key) }
        mark(false)
        offer = null
        message = "已忽略此版本。手动检查仍可查看。"
    }

    fun cancel(reason: String = "已取消。") {
        if (work == null) return
        task?.cancel()
        task = null
        work = null
        message = reason
    }

    private fun start(action: Work, background: Boolean = false, block: suspend () -> Unit) {
        if (work != null || (!visible && !background)) return
        if (!idle) {
            message = busyMessage
            return
        }
        work = action
        automatic = background
        message = ""
        task = host.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            val current = coroutineContext[Job]
            val monitor = launch {
                while (isActive) {
                    delay(300)
                    if (!idle) this@AppUpdates.cancel(reason = busyMessage)
                }
            }
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive) {
                    if (action == Work.VERIFY) {
                        ready?.delete()
                        ready = null
                    }
                    message = (e as? UpdateFailure)?.message ?: "更新失败，请检查网络和可用空间后重试。"
                }
            } finally {
                monitor.cancel()
                if (task === current) {
                    task = null
                    work = null
                }
            }
        }
        task?.start()
    }

    fun check(manual: Boolean = true) = start(Work.CHECK, !manual) {
        val selected = channel
        ready?.delete()
        ready = null
        offer = null
        migration = false
        // A disconnected mount Wi-Fi network must not cause a new automatic request every minute.
        if (!manual) prefs.edit { putLong("last/$scope", System.currentTimeMillis()) }
        val next = withContext(Dispatchers.IO) { store.latest(selected) }
        if (manual) prefs.edit { putLong("last/$scope", System.currentTimeMillis()) }
        // 独立预览包只展示渠道版本，不能按旧签名安装包引导用户卸载迁移。
        if (local.id != APP_ID && next != null) {
            mark(false)
            message = "${selected.title}当前为 V${next.name}。设计预览版独立安装，不通过此渠道更新。"
            return@start
        }
        val decision = UpdatePolicy.decide(local, store.generation, next)
        val show = next != null && UpdatePolicy.notify(next, prefs.getString("ignore/${selected.id}", null), manual)
        migration = decision == Decision.OLD_CODE || decision == Decision.SIGNATURE
        mark(show && (decision == Decision.UPDATE || decision == Decision.SIGNATURE ||
            (decision == Decision.OLD_CODE && next.generation > store.generation)))
        message = when (decision) {
            Decision.EMPTY -> "${selected.title}暂未发布，当前没有可用更新。"
            Decision.CURRENT -> "已是该渠道最新版本。"
            Decision.OLD_GENERATION -> "渠道清单属于旧发布序列，已停止更新。"
            Decision.SIGNATURE -> "当前安装签名与正式证书不一致，旧调试包无法直接覆盖。"
            Decision.OLD_CODE -> "渠道 V${next!!.name}（${next.code}）的版本代码未高于本机。可等待更高版本代码的更新。"
            Decision.UPDATE -> if (show) {
                offer = next
                "此包的版本代码更高，即使显示的版本名称较低，也可覆盖安装。"
            } else "已忽略此版本。手动检查仍可查看。"
        }
    }

    fun download() {
        val next = offer ?: return
        if (downloaded) return
        start(Work.DOWNLOAD) {
            percent = 0
            val current = task
            ready = withContext(Dispatchers.IO) {
                store.download(next) { value ->
                    host.runOnUiThread { if (task === current) percent = value }
                }
            }
            refreshPermission()
        }
    }

    private fun refreshPermission() {
        needsPermission = runCatching { store.needsPermission() }.getOrDefault(true)
        message = if (needsPermission) "校验通过。请允许本应用安装未知应用，返回后再点安装。"
            else "大小、SHA-256、包名、版本和签名均已验证。系统会再次询问是否安装。"
    }

    fun install() {
        val next = offer ?: return
        val apk = ready ?: return
        if (!idle || !visible || work != null) {
            message = busyMessage
            return
        }
        val requestedPermission = needsPermission
        refreshPermission()
        if (needsPermission) {
            try { host.startActivity(store.permissionIntent()) }
            catch (_: Exception) { message = "无法打开安装权限页面，请在系统设置中手动授权。" }
            return
        }
        if (requestedPermission) return // Only an explicit “安装更新” tap may launch the installer.
        start(Work.VERIFY) {
            withContext(Dispatchers.IO) { store.recheck(next, apk) }
            if (!idle || !visible) message = busyMessage
            else if (store.needsPermission()) refreshPermission()
            else {
                try {
                    host.startActivity(store.installer(apk))
                    ready = null // The installer may still be reading this URI after onPause.
                    message = "已交给系统安装器。若取消，可重新下载。"
                } catch (_: Exception) { message = "系统安装器不可用，未安装更新。" }
            }
        }
    }
}
