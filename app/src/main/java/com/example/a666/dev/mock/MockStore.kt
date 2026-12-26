package com.example.a666.dev.mock

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class FavPlace(val name: String, val lat: Double, val lon: Double)

/**
 * 位置模拟的全部本地状态：目标坐标、精度/海拔、步长、巡航参数、收藏、悬浮按钮位置、运行日志。
 *
 * 单独一个 prefs 文件（dev_mock），不写业务库，也不在数据库查看器的 8 个库里出现。
 */
object MockStore {

    private const val FILE = "dev_mock"
    private const val K_LAT = "target_lat"
    private const val K_LON = "target_lon"
    private const val K_ACC = "accuracy"
    private const val K_ALT = "altitude"
    private const val K_STEP = "step_meters"
    private const val K_SPEED = "cruise_speed"
    private const val K_LOOP = "cruise_loop"
    private const val K_FROM = "cruise_from"
    private const val K_TO = "cruise_to"
    private const val K_FAV = "favorites"
    private const val K_OV = "overlay_on"
    private const val K_OV_X = "overlay_x"
    private const val K_OV_Y = "overlay_y"
    private const val K_LOG = "run_log"

    /** 默认坐标：与业务城市无关的占位点，进入模拟后可随时在地图上改 */
    const val DEFAULT_LAT = 39.9087
    const val DEFAULT_LON = 116.3975

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    val log = MutableStateFlow<List<String>>(emptyList())
    val favorites = MutableStateFlow<List<FavPlace>>(emptyList())

    fun load(ctx: Context) {
        log.value = sp(ctx).getString(K_LOG, "").orEmpty().lines().filter { it.isNotBlank() }
        favorites.value = parseFav(sp(ctx).getString(K_FAV, "").orEmpty())
    }

    fun lat(ctx: Context): Double = sp(ctx).getFloat(K_LAT, DEFAULT_LAT.toFloat()).toDouble()
    fun lon(ctx: Context): Double = sp(ctx).getFloat(K_LON, DEFAULT_LON.toFloat()).toDouble()
    fun accuracy(ctx: Context): Float = sp(ctx).getFloat(K_ACC, 8f)
    fun altitude(ctx: Context): Double = sp(ctx).getFloat(K_ALT, 30f).toDouble()
    fun step(ctx: Context): Int = sp(ctx).getInt(K_STEP, 10)
    fun speed(ctx: Context): Double = sp(ctx).getFloat(K_SPEED, 1.5f).toDouble()
    fun loop(ctx: Context): Boolean = sp(ctx).getBoolean(K_LOOP, true)

    fun setTarget(ctx: Context, lat: Double, lon: Double) {
        sp(ctx).edit().putFloat(K_LAT, lat.toFloat()).putFloat(K_LON, lon.toFloat()).apply()
    }

    fun setAccuracy(ctx: Context, v: Float) = sp(ctx).edit().putFloat(K_ACC, v).apply()
    fun setAltitude(ctx: Context, v: Double) = sp(ctx).edit().putFloat(K_ALT, v.toFloat()).apply()
    fun setStep(ctx: Context, v: Int) = sp(ctx).edit().putInt(K_STEP, v).apply()
    fun setSpeed(ctx: Context, v: Double) = sp(ctx).edit().putFloat(K_SPEED, v.toFloat()).apply()
    fun setLoop(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean(K_LOOP, v).apply()

    /** 巡航起终点；null = 还没设 */
    fun cruiseFrom(ctx: Context): Pair<Double, Double>? = pairOrNull(sp(ctx).getString(K_FROM, "").orEmpty())
    fun cruiseTo(ctx: Context): Pair<Double, Double>? = pairOrNull(sp(ctx).getString(K_TO, "").orEmpty())

    fun setCruiseFrom(ctx: Context, lat: Double, lon: Double) =
        sp(ctx).edit().putString(K_FROM, "$lat,$lon").apply()

    fun setCruiseTo(ctx: Context, lat: Double, lon: Double) =
        sp(ctx).edit().putString(K_TO, "$lat,$lon").apply()

    fun overlayCache(ctx: Context): Boolean = sp(ctx).getBoolean(K_OV, false)
    fun setOverlayCache(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_OV, on).apply()
    fun overlayPos(ctx: Context): Pair<Int, Int> =
        sp(ctx).getInt(K_OV_X, 12) to sp(ctx).getInt(K_OV_Y, 240)
    fun setOverlayPos(ctx: Context, x: Int, y: Int) = sp(ctx).edit().putInt(K_OV_X, x).putInt(K_OV_Y, y).apply()

    fun addFav(ctx: Context, name: String, lat: Double, lon: Double) {
        val list = favorites.value.filterNot { it.name == name } + FavPlace(name, lat, lon)
        favorites.value = list
        sp(ctx).edit().putString(K_FAV, encodeFav(list)).apply()
    }

    fun removeFav(ctx: Context, name: String) {
        val list = favorites.value.filterNot { it.name == name }
        favorites.value = list
        sp(ctx).edit().putString(K_FAV, encodeFav(list)).apply()
    }

    fun appendLog(ctx: Context, line: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        val next = (log.value + "[$stamp] $line").takeLast(200)
        log.value = next
        sp(ctx).edit().putString(K_LOG, next.joinToString("\n")).apply()
    }

    fun clearLog(ctx: Context) {
        log.value = emptyList()
        sp(ctx).edit().remove(K_LOG).apply()
    }

    private fun pairOrNull(s: String): Pair<Double, Double>? {
        val p = s.split(',')
        if (p.size != 2) return null
        val a = p[0].toDoubleOrNull() ?: return null
        val b = p[1].toDoubleOrNull() ?: return null
        return a to b
    }

    private fun encodeFav(list: List<FavPlace>): String {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("n", it.name).put("la", it.lat).put("lo", it.lon))
        }
        return arr.toString()
    }

    private fun parseFav(s: String): List<FavPlace> = runCatching {
        val arr = JSONArray(s)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            FavPlace(o.optString("n"), o.optDouble("la"), o.optDouble("lo"))
        }
    }.getOrDefault(emptyList())
}
