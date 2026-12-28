@file:Suppress("DEPRECATION")
package com.example.a666.dev.mock

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.Criteria
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.example.a666.script.ScriptEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.random.Random
import com.example.a666.geo.Geo

/** 一次注入出去的位置快照 */
data class MockPos(
    val lat: Double,
    val lon: Double,
    val acc: Float,
    val speed: Float,
    val bearing: Float,
    val at: Long = System.currentTimeMillis()
)

/** 巡航：从 A 匀速走到 B，可循环 */
data class Cruise(
    val fromLat: Double,
    val fromLon: Double,
    val toLat: Double,
    val toLon: Double,
    val speed: Double,
    val loop: Boolean
)

/** 自检一行 */
data class ProbeRow(
    val provider: String,
    val hasLocation: Boolean,
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val acc: Float = 0f,
    val isMock: Boolean = false,
    val note: String = ""
)

/**
 * 模拟位置引擎：同时往 `gps` / `network` / `fused` 三个 provider 灌位置。
 *
 * 只模拟一个经常不生效：老应用读 gps/network，Android 12+ 的融合定位认 fused。
 * 每秒推一次，精度/海拔/速度/方向带轻微抖动，避免出现「死值」特征。
 *
 * 前提：本应用必须被系统选为「模拟位置信息应用」（开发者选项里那一项），
 * 否则 setTestProviderLocation 会抛 SecurityException —— 这里全部 runCatching，
 * 出错写进 lastError，界面上的黄条会告诉用户去授权。
 */
@Suppress("DEPRECATION")
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
object MockEngine {

    val running = MutableStateFlow(false)
    val position = MutableStateFlow<MockPos?>(null)
    val activeProviders = MutableStateFlow<List<String>>(emptyList())
    val lastError = MutableStateFlow<String?>(null)

    /** 三个 provider 的类型：gps 不吃网络、network 吃网络、fused 是系统的融合 provider */
    private val PROVIDERS = listOf("gps", "network", "fused")

    private var job: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var app: Context? = null
    private val added = mutableSetOf<String>()

    private var baseLat = MockStore.DEFAULT_LAT
    private var baseLon = MockStore.DEFAULT_LON
    private var acc = 8f
    private var alt = 30.0
    private var cruise: Cruise? = null
    private var cruiseAt = 0L

    /** 是否被系统选为模拟位置应用 */
    fun isMockApp(ctx: Context): Boolean = runCatching {
        val ops = ctx.getSystemService(AppOpsManager::class.java) ?: return false
        ops.checkOpNoThrow(
            AppOpsManager.OPSTR_MOCK_LOCATION,
            Process.myUid(),
            ctx.packageName
        ) == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    fun locationSwitchOn(ctx: Context): Boolean = runCatching {
        ctx.getSystemService(LocationManager::class.java)?.isLocationEnabled == true
    }.getOrDefault(false)

    /**
     * 脚本与位置模拟前台服务互斥：先开始的那个占住，另一个拒绝启动。
     * `fromScript` 是脚本自己调起来的那一路，属于脚本的一部分，不受这条限制。
     */
    fun occupiedByScript(): Boolean = runCatching { ScriptEngine.running.value }.getOrDefault(false)

    fun start(
        ctx: Context,
        lat: Double,
        lon: Double,
        cruisePlan: Cruise? = null,
        fromScript: Boolean = false
    ) {
        val c = ctx.applicationContext
        if (!fromScript && occupiedByScript()) {
            lastError.value = "自动化脚本正在运行，先停止脚本再开始位置模拟"
            MockStore.appendLog(ctx, "位置模拟未启动：自动化脚本正在占用")
            return
        }
        app = c
        hardStop(c)
        baseLat = lat
        baseLon = lon
        acc = MockStore.accuracy(c)
        alt = MockStore.altitude(c)
        cruise = cruisePlan
        cruiseAt = System.currentTimeMillis()
        lastError.value = null

        if (!isMockApp(c)) {
            lastError.value = "本应用还没被选为「模拟位置信息应用」，注入一定失败"
        }
        if (!locationSwitchOn(c)) {
            lastError.value = "系统定位总开关是关闭的，先打开定位"
        }

        val lm = c.getSystemService(LocationManager::class.java)
        if (lm == null) {
            lastError.value = "系统没有 LocationManager"
            return
        }
        PROVIDERS.forEach { name ->
            runCatching {
                lm.addTestProvider(
                    name, false, false, false, false, true, true, true,
                    Criteria.POWER_LOW, Criteria.ACCURACY_FINE
                )
            }
            runCatching { lm.setTestProviderEnabled(name, true) }
                .onFailure { lastError.value = "启用 $name 失败：${it.message}" }
            added += name
        }
        activeProviders.value = added.toList()
        running.value = true
        job = scope.launch { loop() }
    }

    /** 只改目标坐标（悬浮按钮 / 方向键 / 收藏切换都走这里），运行中立即生效 */
    fun retarget(ctx: Context, lat: Double, lon: Double) {
        baseLat = lat
        baseLon = lon
        cruise = null
        if (running.value) injectNow(ctx.applicationContext)
    }

    fun stop(ctx: Context) {
        hardStop(ctx.applicationContext)
        running.value = false
        position.value = null
        activeProviders.value = emptyList()
    }

    private fun hardStop(c: Context) {
        job?.cancel()
        job = null
        val lm = runCatching { c.getSystemService(LocationManager::class.java) }.getOrNull()
        if (lm != null) {
            added.forEach { name ->
                runCatching { lm.setTestProviderEnabled(name, false) }
                runCatching { lm.removeTestProvider(name) }
            }
        }
        added.clear()
    }

    private suspend fun loop() {
        while (running.value) {
            val c = app ?: break
            injectNow(c)
            delay(1000L)
        }
    }

    private fun injectNow(c: Context) {
        val lm = runCatching { c.getSystemService(LocationManager::class.java) }.getOrNull() ?: return
        val now = System.currentTimeMillis()
        val (lat, lon, spd, brg) = compute(now)
        val p = MockPos(lat, lon, acc, spd, brg, now)
        position.value = p
        PROVIDERS.forEach { name ->
            val loc = Location(name).apply {
                latitude = p.lat + jitterMeters() / 111320.0
                longitude = p.lon + jitterMeters() / (111320.0 * kotlin.math.cos(p.lat / 180.0 * kotlin.math.PI))
                accuracy = (p.acc + Random.nextDouble(-0.6, 0.6).toFloat()).coerceAtLeast(1f)
                altitude = alt + Random.nextDouble(-0.5, 0.5)
                speed = p.speed.coerceAtLeast(0f)
                bearing = p.bearing
                time = now
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            }
            runCatching { lm.setTestProviderLocation(name, loc) }
                .onFailure { e ->
                    lastError.value = "注入 $name 失败：${e.message ?: "SecurityException"}"
                }
        }
    }

    private fun jitterMeters(): Double = Random.nextDouble(-0.35, 0.35)

    private fun compute(now: Long): Quad {
        val cp = cruise
        if (cp == null) return Quad(baseLat, baseLon, 0f, 0f)
        val total = Geo.distance(cp.fromLat, cp.fromLon, cp.toLat, cp.toLon)
        if (total <= 0.5) return Quad(cp.fromLat, cp.fromLon, 0f, 0f)
        val traveled = cp.speed * ((now - cruiseAt) / 1000.0)
        val f = if (cp.loop) (traveled / total).mod(1.0) else (traveled / total).coerceIn(0.0, 1.0)
        val lat = cp.fromLat + (cp.toLat - cp.fromLat) * f
        val lon = cp.fromLon + (cp.toLon - cp.fromLon) * f
        val atEnd = !cp.loop && f >= 1.0
        return Quad(
            lat, lon,
            if (atEnd) 0f else cp.speed.toFloat(),
            Geo.bearing(cp.fromLat, cp.fromLon, cp.toLat, cp.toLon)
        )
    }

    private data class Quad(val lat: Double, val lon: Double, val speed: Float, val bearing: Float)

    /**
     * 自检：按普通应用的方式向系统要一次位置，看回来的是不是模拟坐标。
     *
     * 测试 provider 的坐标只会派发给「有活跃请求」的应用，`getLastKnownLocation`
     * 在没挂过监听时通常拿到 null —— 所以这里先补一帧注入，再挂一个一次性监听等回包，
     * 每个 provider 最多等 2.6 秒。
     */
    suspend fun probe(ctx: Context): List<ProbeRow> = withContext(Dispatchers.Main) {
        val lm = runCatching { ctx.getSystemService(LocationManager::class.java) }.getOrNull()
            ?: return@withContext PROVIDERS.map { ProbeRow(it, false, note = "没有 LocationManager") }
        if (!hasLocPerm(ctx)) {
            return@withContext PROVIDERS.map {
                ProbeRow(it, false, note = "本应用没有定位权限，先点「我的位置」授一次权限再来自检")
            }
        }
        if (running.value) runCatching { injectNow(ctx) }
        PROVIDERS.map { probeOne(lm, it) }
    }

    /** 自检读位置需要运行时定位权限（粗/精任一） */
    fun hasLocPerm(ctx: Context): Boolean = runCatching {
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun probeRow(name: String, loc: Location) = ProbeRow(
        name, true, loc.latitude, loc.longitude, loc.accuracy,
        runCatching { loc.isFromMockProvider }.getOrDefault(false)
    )

    private suspend fun probeOne(lm: LocationManager, name: String): ProbeRow {
        runCatching { lm.getLastKnownLocation(name) }.getOrNull()?.let { return probeRow(name, it) }
        var listener: LocationListener? = null
        return try {
            val loc = withTimeoutOrNull(2600L) {
                suspendCancellableCoroutine<Location?> { cont ->
                    val l = object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            if (cont.isActive) cont.resume(location) {}
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                        override fun onProviderEnabled(provider: String) {}
                        override fun onProviderDisabled(provider: String) {}
                    }
                    listener = l
                    runCatching { lm.requestLocationUpdates(name, 0L, 0f, l, Looper.getMainLooper()) }
                        .onFailure { if (cont.isActive) cont.resume(null) {} }
                }
            }
            if (loc == null) ProbeRow(name, false, note = "系统没有返回位置（还没注入，或该 provider 未生效）")
            else probeRow(name, loc)
        } finally {
            listener?.let { runCatching { lm.removeUpdates(it) } }
        }
    }

}
