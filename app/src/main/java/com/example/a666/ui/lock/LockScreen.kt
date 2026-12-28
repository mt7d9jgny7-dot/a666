package com.example.a666.ui.lock

import android.util.Log
import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.example.a666.ui.ha.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.a666.security.AppLock
import com.example.a666.security.BioAuth
import com.example.a666.security.BioKey
import com.example.a666.ui.Haptics
import com.example.a666.ui.isElderLayout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 应用锁入口：设了密码且锁着 → 解锁页；否则进入主界面。
 * 密码是可选开关（设置 → 设置密码），首次安装不再强制设置。
 * 解锁成功后才初始化数据层（见 [com.example.a666.A666App.startData]）。
 *
 * 关键点：**解锁过一次后业务界面一直留在组合里**，锁屏只是盖在它上面的一层。
 * 之前锁屏时把业务界面整个摘掉，解锁后 NavHost 重建，页面栈没了，只能回到主页；
 * 现在盖一层，解锁后仍停在锁屏前那一页。
 */
@Composable
fun LockGate(activity: FragmentActivity, content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { AppLock.bootstrap(ctx) }

    // 冷启动时业务界面不先挂载（数据层还没起来）；解锁过一次之后就一直挂着
    var contentMounted by remember { mutableStateOf(false) }
    val showLock = AppLock.ready && AppLock.hasPassword && AppLock.locked
    // 用副作用挂载，别在组合里直接写状态（组合期间写状态会推迟重组，
    // 解锁后界面可能"卡"在解锁页一两帧甚至一直不上去）
    LaunchedEffect(AppLock.ready, AppLock.hasPassword, AppLock.locked) {
        if (AppLock.ready && !(AppLock.hasPassword && AppLock.locked)) contentMounted = true
    }

    Box(Modifier.fillMaxSize()) {
        if (contentMounted) content()
        when {
            !AppLock.ready -> LoadingScreen()
            showLock -> Box(
                // 这层铺满并挂一个空的指针处理器：锁屏下面的那页是另一个同级节点，
                // 命中最上面这层就不会再传到它，既点不到也不会被误触。
                // 注意不能在这里 consume：Initial 阶段消费会把下面的解锁键盘一起吃掉。
                Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent()
                    }
                }
            ) {
                LockScreen(activity) { AppLock.unlock() }
            }
        }
    }

    // 3 次输错清库后：解锁之后再提示一次（锁屏时这层是独立窗口，会压在密码页上面）
    if (AppLock.wipedAt > 0L && overlayAllowed()) {
        AlertDialog(
            onDismissRequest = { /* 必须确认 */ },
            title = { Text("数据已清空", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "密码连续 3 次错误，已按安全策略清空全部业务数据（密码与密钥保留）。\n" +
                        "请重新导入初始内容并重新在线查询。",
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(onClick = { AppLock.clearWipeNotice(ctx) }) { Text("知道了") }
            }
        )
    }
}

@Composable
private fun LoadingScreen() {
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center
    ) { CircularProgressIndicator() }
}

// ───────────────────────── 解锁页 ─────────────────────────

@Composable
private fun LockScreen(activity: FragmentActivity, onUnlocked: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    // 锁屏盖在业务页上面：吞掉返回键，否则会把下面那页（甚至整个栈）退掉
    BackHandler(enabled = true) { }
    var pin by remember { mutableStateOf("") }
    var hint by remember {
        mutableStateOf(
            if (AppLock.bioBound && AppLock.bioLocked) "生物识别已暂停，请输入密码"
            else "输入 6 位密码"
        )
    }
    var busy by remember { mutableStateOf(false) }
    var wiping by remember { mutableStateOf(false) }
    // 正在显示生物识别弹窗（防止回到前台时重复弹、也防止用户手点「识别」叠加弹窗）
    var prompting by remember { mutableStateOf(false) }
    // 生物识别这段时间不可用（没绑凭证 / 密钥失效 / 硬件不支持）：只提示，不再自动弹
    var bioBroken by remember { mutableStateOf(false) }
    // 每次回到前台 +1，驱动自动弹一次
    var autoTick by remember { mutableIntStateOf(0) }

    fun submit() {
        if (busy) return
        busy = true
        hint = "正在解锁…"
        scope.launch {
            when (val r = AppLock.verify(ctx, pin)) {
                is AppLock.VerifyResult.Ok -> {
                    Haptics.confirm(view)
                    AppLock.clearBioLock(ctx)
                    pin = ""
                    busy = false
                    onUnlocked()
                }
                is AppLock.VerifyResult.Wrong -> {
                    Haptics.reject(view)
                    pin = ""
                    hint = "密码错误，还可尝试 ${r.remaining} 次"
                    busy = false
                }
                AppLock.VerifyResult.Wiped -> {
                    Haptics.heavy(view)
                    wiping = true
                    delay(1500)
                    AppLock.killProcess()
                }
                AppLock.VerifyResult.Error -> {
                    Haptics.reject(view)
                    pin = ""
                    hint = "密码库不可用，请重启应用"
                    busy = false
                }
            }
        }
    }

    /**
     * 弹一次生物识别。返回 true = 弹窗确实弹出来了（后续交给回调）。
     * 失败原因会写进 [hint]，并且**不自动解绑**：密钥被系统作废时解绑会丢掉绑定，
     * 交给用户在设置页重新绑定。
     */
    suspend fun dispatchBio(): Boolean {
        if (busy || wiping || prompting || AppLock.bioLocked) return false
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
        // 窗口没焦点时系统会直接拒绝弹窗（表现就是「没弹」），交给外面重试
        if (!activity.window.decorView.hasWindowFocus()) {
            Log.w("LockScreen", "生物识别：窗口还没有焦点，稍后重试")
            return false
        }
        if (!BioKey.canUseBiometric(ctx)) {
            Log.w("LockScreen", "生物识别：本机当前不可用（未录入或硬件不支持强生物识别）")
            bioBroken = true
            hint = "本机生物识别不可用，请用密码"
            return false
        }
        val proof = AppLock.bioProof(ctx)
        if (proof.isNullOrBlank()) {
            // 库还没读完（查询跑着时打开 us.db 可能要很久）：这不是「没绑定」，继续重试
            if (!AppLock.credentialReady()) {
                Log.w("LockScreen", "生物识别：密码库还没就绪，稍后重试")
                return false
            }
            Log.w("LockScreen", "生物识别：凭证为空（读取失败或未绑定）")
            bioBroken = true
            hint = "生物识别凭证读取失败，请用密码"
            return false
        }
        val cipher = BioKey.decryptCipher(proof)
        if (cipher == null) {
            Log.w("LockScreen", "生物识别：密钥解不开（指纹/面容变动导致作废）")
            bioBroken = true
            hint = "生物识别已失效（指纹/面容有变动），请用密码后重新绑定"
            return false
        }
        prompting = true
        val dispatched = BioAuth.prompt(
            activity, cipher, "解锁「缴费查询」", "验证指纹或面容",
            onSuccess = { c ->
                prompting = false
                scope.launch {
                    if (BioKey.openProof(proof, c)) {
                        Haptics.confirm(view)
                        AppLock.clearBioLock(ctx)
                        onUnlocked()
                    } else {
                        Haptics.reject(view)
                        hint = "生物识别校验失败，请用密码"
                    }
                }
            },
            onAttemptFailed = {
                scope.launch {
                    val n = AppLock.noteBioFailure(ctx)
                    hint = if (AppLock.bioLocked) "生物识别已暂停，请用密码解锁"
                    else "指纹/面容不匹配（$n/3）"
                    // 已经连错 3 次、被临时停用：给最重一档，提示「只能用密码了」
                    if (AppLock.bioLocked) Haptics.heavy(view) else Haptics.reject(view)
                }
            },
            onAbort = { code, msg ->
                prompting = false
                // 1 硬件不可用 / 2 处理失败 / 3 超时：属于临时性，下次回前台还会自动弹
                val transient = code == 1 || code == 2 || code == 3
                hint = when {
                    msg.isNullOrBlank() -> "请用密码解锁"
                    msg.contains("取消") -> "已取消，请用密码"
                    transient -> "生物识别暂时不可用，请用密码或点「识别」重试"
                    else -> "请用密码解锁"
                }
            }
        )
        if (!dispatched) prompting = false
        return dispatched
    }

    // 绑定了生物识别：每次「回到锁屏前台」都自动弹（冷启动、从桌面/别的应用切回来都算）。
    // 刚回前台窗口还没拿到焦点时系统会直接拒绝弹窗，所以这里重试；在线查询跑着、
    // 机器很忙时，密码库的凭证可能十几秒后才可用，所以重试窗口放到 20 秒以上，
    // 一旦指纹弹出来或用户开始输密码就停。
    LaunchedEffect(autoTick, bioBroken) {
        if (autoTick == 0 || bioBroken) return@LaunchedEffect
        if (!AppLock.bioBound || AppLock.bioLocked) return@LaunchedEffect
        val waits = listOf(350L, 700L, 1200L, 2000L, 3000L, 4000L, 5000L, 6000L)
        for (w in waits) {
            delay(w)
            if (pin.isNotEmpty() || wiping) return@LaunchedEffect
            if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
            if (prompting) return@LaunchedEffect
            if (dispatchBio()) return@LaunchedEffect
        }
    }

    // 弹窗一直没回调（某些机型被系统静默吞掉）时兜底解锁输入，避免「点了没反应」
    LaunchedEffect(prompting) {
        if (!prompting) return@LaunchedEffect
        delay(45_000)
        if (prompting) {
            prompting = false
            hint = "生物识别超时，请用密码或点「识别」重试"
        }
    }

    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> autoTick += 1
                // 退到后台时弹窗会被系统收起，标记复位，回来才能再弹
                Lifecycle.Event.ON_STOP -> prompting = false
                else -> Unit
            }
        }
        activity.lifecycle.addObserver(observer)
        // 注册时如果已经是 RESUMED，就不会再收到 ON_RESUME，这里补一次
        if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) autoTick += 1
        onDispose { activity.lifecycle.removeObserver(observer) }
    }

    val elder = isElderLayout()
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize()
                .then(if (elder) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 32.dp, vertical = if (elder) 24.dp else 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("缴费查询", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(8.dp))
            Text(
                if (wiping) "正在清空数据…" else hint,
                fontSize = 13.sp,
                color = if (wiping) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(if (elder) 16.dp else 36.dp))
            PinDots(pin.length, enabled = !wiping)
            Spacer(Modifier.height(if (elder) 18.dp else 40.dp))
            PinPad(
                enabled = !busy && !wiping,
                onDigit = { d ->
                    if (pin.length < 6) {
                        pin += d
                        if (pin.length == 6) submit()
                    }
                },
                onBackspace = { pin = pin.dropLast(1) },
                onBiometric = if (AppLock.bioBound && !AppLock.bioLocked) ({ scope.launch { dispatchBio() }; Unit }) else null,
                biometricEnabled = AppLock.bioBound && !AppLock.bioLocked
            )
            Spacer(Modifier.height(20.dp))
            if (AppLock.bioBound && AppLock.bioLocked) {
                Text(
                    "生物识别连续失败 3 次，已临时停用；输入正确密码后自动恢复",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.Center
                )
            } else if (AppLock.bioBound) {
                Text(
                    "已绑定生物识别，进入锁屏会自动弹出；也可点「识别」重试",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.Center
                )
            }
        }
    }
}



