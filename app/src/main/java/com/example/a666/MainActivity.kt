package com.example.a666

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.example.a666.ui.ha.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.util.Log
import com.example.a666.data.DbRekey
import com.example.a666.excel.ExcelShare
import com.example.a666.excel.ExcelShareInbox
import com.example.a666.excel.FileKind
import com.example.a666.excel.ImportKindDetector
import com.example.a666.license.KeyShare
import com.example.a666.license.LicenseImporter
import com.example.a666.license.LicenseStore
import com.example.a666.license.AccessPolicy
import com.example.a666.license.LicenseFeature
import com.example.a666.logic.TokenFileImport
import com.example.a666.logic.TokenFileInbox
import com.example.a666.security.AppLock
import com.example.a666.security.Guard
import com.example.a666.ui.AppNavigation
import com.example.a666.ui.HeatingAppTheme
import com.example.a666.ui.lock.LockGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.a666.ui.lock.overlayAllowed

// 1.4.8 起：应用锁需要放到 Activity 里弹生物识别，所以基类从 ComponentActivity 换成 FragmentActivity
// （FragmentActivity 就是 ComponentActivity 的子类，Compose 的 setContent 不受影响）
class MainActivity : FragmentActivity() {

    /** 查询保活的前台服务需要在通知栏显示进度（Android 13+ 需要运行时授权，未授权也不影响查询） */
    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    @SuppressLint("DiscouragedApi")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 开发者模式里「允许系统截屏 / 录屏」任一开启 → 放开 FLAG_SECURE；
        // 否则正式包保持系统级禁止截屏 / 录屏（测试包 BLOCK_SCREEN_CAPTURE=false 本来就不设）
        applyScreenCaptureFlag()
        enableEdgeToEdge()
        applyHighestRefreshRate()
        askNotificationPermission()

        // 从微信 / QQ / 文件管理器「分享 / 其他应用打开」把 .key 或 .xls 递进来：
        // .key 自动走导入授权，表格转给设置页的导入流程
        handleIncomingFile(intent)

        // 违规记录早已在独立库 violation.db；主库里那张遗留表在四库拆分时已随 DbSplitMigrator 删除，
        // 这里不再需要做一次性搬迁。

        setContent {
            // 自检不通过（签名被改 / 调试器 / 注入框架）：只显示拦截页，不碰任何数据
            if (Guard.blocked) {
                BlockedScreen(Guard.reason)
                return@setContent
            }
            // 在 Compose 内部实例化，确保生命周期与 UI 绑定
            val prefsManager = remember { PrefsManager(this@MainActivity) }
            HeatingAppTheme {
                // 应用锁：没设密码先设；设了密码且锁着就停在解锁页，解锁后才挂业务界面
                LockGate(this@MainActivity) {
                    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    // 读取状态，设置改变后立刻重组刷新背景
                    val bgName = prefsManager.bgImageName
                    if (bgName.isNotBlank()) {
                        // 自动区分：自定义URI / 内置drawable资源
                        if (bgName.startsWith("content://")) {
                            // 自定义背景图：直接在 IO 线程解码，不再为这一张图拉进 Coil + OkHttp。
                            // 背景图不会频繁换，decode 一次记在 remember 里足够；选图后 bgName 变化会自动重解。
                            val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
                                initialValue = null, bgName
                            ) {
                                value = withContext(Dispatchers.IO) {
                                    runCatching {
                                        contentResolver.openInputStream(Uri.parse(bgName))?.use { input ->
                                            BitmapFactory.decodeStream(input)?.asImageBitmap()
                                        }
                                    }.getOrNull()
                                }
                            }
                            bitmap?.let {
                                Image(
                                    painter = androidx.compose.ui.graphics.painter.BitmapPainter(it),
                                    contentDescription = "背景图",
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .alpha(prefsManager.bgAlpha),
                                    contentScale = ContentScale.Crop
                                )
                            }
                        } else {
                            val resId = resources.getIdentifier(bgName, "drawable", packageName)
                            if (resId != 0) {
                                Image(
                                    painter = painterResource(id = resId),
                                    contentDescription = "背景图",
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .alpha(prefsManager.bgAlpha),
                                    contentScale = ContentScale.Crop
                                )
                            }
                        }
                    }
                    // 页面导航放在背景图上层
                    AppNavigation(prefsManager)
                    }
                    // 换钥失败被清空的库：提示重新导入初始内容并重新在线查询
                    RekeyLostDialog()
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        AppLock.onBackground()
        // 平台 AlertDialog 是独立窗口，锁屏压不住：锁上就把还开着的系统弹窗一起收掉
        if (AppLock.screenLocked) runCatching { systemDialog?.dismiss() }
        systemDialog = null
    }

    /** 当前还开着的系统（非 Compose）弹窗，锁屏时用来 dismiss */
    private var systemDialog: android.app.AlertDialog? = null

    /** 分享 / 打开进来的 .key 只处理一次（singleTask 下 onCreate 与 onNewIntent 可能都带同一个 Uri） */
    private var lastKeyUri: Uri? = null

    /** 分享 / 打开进来的表格同样只处理一次 */
    private var lastExcelUri: Uri? = null

    /** 分享进来的抓包文件（Token 导入）同样只处理一次 */
    private var lastCaptureUri: Uri? = null

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingFile(intent)
    }

    /**
     * 外部递进来的文件先分类型：
     *  - 表格（.xls / .xlsx）→ 拷成本地文件、判定是采暖用户信息表还是往年欠费表，
     *    再放进队列，由对应的导入页取走开扫（用户信息表 → 数据导入页，欠费表 → 往年欠费表页）；
     *  - 其余（.key）→ 走授权导入。
     * 表格不走 Key 那条路，否则会被当成坏 Key 直接报错。
     */
    private fun handleIncomingFile(intent: Intent?) {
        if (Guard.blocked) return
        if (ExcelShare.isExcel(this, intent)) {
            val uri = ExcelShare.incomingUri(intent) ?: return
            if (uri == lastExcelUri) return
            lastExcelUri = uri
            // 临时读权限随时可能被收回：收到即拷成本地文件，再把文件交给导入流程
            lifecycleScope.launch {
                val file = runCatching { ExcelShare.copyToCache(this@MainActivity, uri) }.getOrNull()
                val built = file
                if (built == null) {
                    // 对方没给临时读权限（部分旧应用只传路径不给授权）：无非静默导入，
                    // 排一个「改走文件选择器」的信号，用户在本页再点一次同一个文件即可
                    ExcelShareInbox.offerNeedPick()
                    if (!AppLock.screenLocked) toast("没有读取该文件的权限，请在弹出的文件选择里重新选它")
                    return@launch
                }
                // 类型判定放在 IO 线程：只读工作表名（快）；名字什么都没说时才多扫一遍表头
                val displayName = ExcelShare.displayNameOrNull(this@MainActivity, uri)
                    ?.takeIf { it.isNotBlank() } ?: built.name
                val kind = withContext(Dispatchers.IO) {
                    runCatching { ImportKindDetector.detect(built, displayName) }.getOrDefault(FileKind())
                }
                // 锁屏时先安静收下，解锁后由导入页接手再提示，避免提示条压在密码页上
                if (!AppLock.screenLocked) toast("已收到${kind.titleWithSeason}，正在准备导入…")
                ExcelShareInbox.offer(built, displayName, kind.kind, kind.basis)
            }
            return
        }
        // 抓包文件（Token 导入）优先于 .key：两者都可能带 application/octet-stream 类型
        if (handleIncomingCapture(intent)) return
        handleIncomingKey(intent)
    }

    /**
     * 微信 / QQ / 文件管理器把抓包文件（.har / .json / .txt / .log / .hcy / .zip）分享过来：
     * 拷到缓存后交给 [com.example.a666.logic.TokenFileInbox]，由抓包导入页预览确认。
     * 这是开发者及以上的功能，级别不够时对外只说「不支持的文件类型」（不暴露级别门槛，
     * 也不再落到 .key 那条路去报「不是有效 Key」）。
     *
     * @return true 表示这个 Intent 已经按抓包文件处理过（调用方不用再走 .key 分支）
     */
    private fun handleIncomingCapture(intent: Intent?): Boolean {
        if (!TokenFileImport.isTokenFile(this, intent)) return false
        val uri = TokenFileImport.incomingUri(intent) ?: return false
        if (uri == lastCaptureUri) return true
        val allowed = runCatching {
            AccessPolicy.allows(LicenseStore.currentLevel(), LicenseFeature.TOKEN_FILE_IMPORT)
        }.getOrDefault(false)
        if (!allowed) {
            // 不暴露「需要开发者级别」：按不支持的文件类型告知，且不记 lastCaptureUri，升级后可重试
            if (!AppLock.screenLocked) toast("不支持的文件类型")
            return true
        }
        lastCaptureUri = uri
        lifecycleScope.launch {
            val name = TokenFileImport.displayNameOrNull(this@MainActivity, uri)
            // 临时读权限随时可能被收回：收到即拷成本地文件，再交给导入页解析
            val file = runCatching {
                TokenFileImport.copyToCache(this@MainActivity, uri, name)
            }.getOrNull()
            if (file == null) {
                if (!AppLock.screenLocked) toast("没有读取该文件的权限，请到 Token 库 →「从抓包文件导入」重新选它")
                return@launch
            }
            // 锁屏时先安静收下，解锁后由导入页接手再提示
            if (!AppLock.screenLocked) toast("已收到抓包文件，正在解析…")
            // 缓存副本名带 `capture_时间戳_` 前缀，界面上要显示原名
            val shown = name?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: file.name.replace(Regex("^capture_\\d+_"), "")
            TokenFileInbox.offer(file, shown)
        }
        return true
    }

    /**
     * 微信 / QQ / 文件管理器把 `.key` 分享（或「用其他应用打开」）给本应用时，直接走导入：
     * 解析 → 降级二次确认 → 落库。失败只提示原因，不弹授权页。
     */
    private fun handleIncomingKey(intent: Intent?) {
        if (Guard.blocked) return
        val uri = KeyShare.incomingUri(intent) ?: return
        if (uri == lastKeyUri) return
        lastKeyUri = uri
        lifecycleScope.launch {
            when (val r = LicenseImporter.parse(this@MainActivity, uri)) {
                is LicenseImporter.Result.Ok -> {
                    val parsed = r.parsed
                    when {
                        parsed.alreadySame -> toast("这已经是当前 Key")
                        parsed.downgrade -> confirmDowngrade(parsed)
                        else -> commitKey(parsed)
                    }
                }
                is LicenseImporter.Result.Err -> toast(r.message)
            }
        }
    }

    private fun commitKey(parsed: LicenseImporter.Parsed) {
        lifecycleScope.launch {
            when (val r = LicenseImporter.commit(this@MainActivity, parsed)) {
                is LicenseImporter.Result.Ok -> toast("已导入 ${parsed.level.label} Key：${parsed.name}")
                is LicenseImporter.Result.Err -> toast(r.message)
            }
        }
    }

    /** 分享进来的 Key 也可能是降级：和设置页一样要二次确认 */
    private fun confirmDowngrade(parsed: LicenseImporter.Parsed) {
        // 锁着的时候不弹在密码页上面，等解锁后再处理
        if (AppLock.screenLocked) {
            toast("请先解锁应用，再确认这次降级")
            return
        }
        val cur = LicenseStore.current()
        systemDialog = android.app.AlertDialog.Builder(this)
            .setTitle("确认降级")
            .setMessage("当前是「${cur.level.label}」，新 Key 是「${parsed.level.label}」。确定降级吗？")
            .setPositiveButton("确认降级") { _, _ ->
                systemDialog = null
                commitKey(parsed)
            }
            .setNegativeButton("取消") { _, _ -> systemDialog = null }
            .setOnDismissListener { systemDialog = null }
            .show()
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    override fun onStart() {
        super.onStart()
        AppLock.onForeground()
        // 从开发者页改了截屏开关、重启后回到前台：这里再刷一次，避免沿用旧标记
        applyScreenCaptureFlag()
    }

    /** 正式包的截屏 / 录屏屏蔽，受开发者页那一个合并开关控制；改开关即时生效 */
    private fun applyScreenCaptureFlag() {
        com.example.a666.dev.applyScreenFlag(this)
    }

    /**
     * 请求用设备支持的最高刷新率（90/120/144Hz）。
     * 不少系统/ROM 会把普通应用限在 60Hz，这里显式指定最高刷新率的显示模式，
     * 配合矩阵页只做绘制平移，滑动与惯性动画就能跑满屏幕帧率。
     */
    @Suppress("DEPRECATION")
    private fun applyHighestRefreshRate() {
        runCatching {
            val display: Display? =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display
                else windowManager.defaultDisplay
            val best = display?.supportedModes?.maxByOrNull { it.refreshRate } ?: return
            // 60Hz 屏幕不用改
            if (best.refreshRate <= 61f) return
            window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        runCatching { requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
    }
}

/**
 * 自检未通过的拦截页：不初始化数据库、不显示任何业务数据，只说明原因。
 * 换过签名的「破解包」到这里就是一块白板。
 */
@androidx.compose.runtime.Composable
private fun BlockedScreen(reason: String) {
    Box(modifier = Modifier.fillMaxSize().background(Color(0xFFFDFDFD))) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
        ) {
            Text(
                text = "应用自检未通过",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFC62828)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = reason.ifBlank { "安装包可能已被修改" },
                fontSize = 15.sp,
                color = Color(0xFF444444),
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "请安装正式发布包；如需帮助请联系管理员。",
                fontSize = 14.sp,
                color = Color(0xFF777777),
                textAlign = TextAlign.Center
            )
        }
    }
}

/**
 * 「库被清空」提示框：换钥失败时 heating.db / 室温表 / 矩阵缓存会被整份删除
 * （violation.db 走备份回滚，不会走到这里）。
 * 必须点「知道了」才关闭，避免用户随手划掉后忘了重新导入。
 */
@androidx.compose.runtime.Composable
private fun RekeyLostDialog() {
    val lost by DbRekey.lost.collectAsState()
    if (lost.isEmpty()) return
    // 锁屏时先收起，解锁后再弹（AlertDialog 是独立窗口，会压在密码锁上面）
    if (!overlayAllowed()) return
    val ctx = LocalContext.current

    AlertDialog(
        onDismissRequest = { /* 强制确认 */ },
        title = { Text("数据库已重置", fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text("以下库无法迁移到本机密钥，内容已被清空：", fontSize = 15.sp)
                Spacer(Modifier.height(6.dp))
                lost.forEach { name ->
                    Text("· " + DbRekey.label(name), fontSize = 15.sp, color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.height(10.dp))
                Text("请重新导入初始内容，并重新在线查询", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        },
        confirmButton = {
            TextButton(onClick = { DbRekey.clearLost(ctx) }) { Text("知道了") }
        }
    )
}



