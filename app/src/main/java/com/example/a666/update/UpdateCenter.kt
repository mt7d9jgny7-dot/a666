package com.example.a666.update

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 更新任务中心：检查、下载都放在**应用级**作用域里跑，不跟随「检查更新」页面销毁。
 *
 * 之前下载挂在页面自己的 rememberCoroutineScope 上，退出页面就取消、再进来又起一份，
 * 两份同时写同一个 .part 文件 → 包被写坏（安装器报「安装包已损坏」），进度回调还会把主线程刷到卡死。
 * 现在同一时刻只允许一个任务，页面只是订阅状态。
 */
object UpdateCenter {

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data class Checked(val rel: Updater.Rel?, val error: String?) : State
        data class Downloading(val pct: Int, val label: String, val rel: Updater.Rel) : State
        data class Downloaded(val file: File, val rel: Updater.Rel) : State
        data class Failed(val message: String) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)

    /** 已经交给系统安装器一次的那个版本：页面反复进出、或从安装器返回后不再自动重弹安装页 */
    private val installClaimed = AtomicReference<String?>(null)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state = _state.asStateFlow()

    fun check() {
        if (!running.compareAndSet(false, true)) return
        _state.value = State.Checking
        scope.launch {
            val res = runCatching { Updater.fetchLatest() }
            _state.value = res.fold(
                onSuccess = { State.Checked(it, null) },
                onFailure = { State.Checked(null, it.message ?: it.javaClass.simpleName) }
            )
            running.set(false)
        }
    }

    fun download(app: Context, rel: Updater.Rel) {
        if (!running.compareAndSet(false, true)) return
        _state.value = State.Downloading(0, "准备下载", rel)
        scope.launch {
            try {
                var lastPosted = -1
                val file = Updater.download(app.applicationContext, rel) { pct, label ->
                    if (pct != lastPosted || pct == 0) {
                        lastPosted = pct
                        _state.value = State.Downloading(pct, label, rel)
                    }
                }
                _state.value = State.Downloaded(file, rel)
            } catch (e: Exception) {
                _state.value = State.Failed(e.message ?: e.javaClass.simpleName)
            } finally {
                running.set(false)
            }
        }
    }

    /** 第一次领取某版本的安装器唤起权返回 true，之后一律 false */
    fun claimInstall(rel: Updater.Rel): Boolean {
        val prev = installClaimed.get()
        if (prev == rel.version) return false
        return installClaimed.compareAndSet(prev, rel.version)
    }

    /**
     * 页面重新进入时收口状态：只清掉上一轮的报错，**不清掉已下好并通过校验的包**，
     * 否则用户点进来看一眼就得重新下一遍。
     */
    fun reset() {
        if (running.get()) return
        when (val s = _state.value) {
            is State.Failed -> _state.value = State.Idle
            is State.Checked -> if (s.error != null) _state.value = State.Idle
            is State.Downloaded -> if (!s.file.exists()) _state.value = State.Idle
            else -> Unit
        }
    }
}
