package com.example.a666.oa

import android.content.Context
import android.location.Address
import android.location.Geocoder
import com.example.a666.logic.FeatureDispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 围栏打卡地址（OA 的 sign_address）自动生成。
 *
 * OA 现有记录里的格式是「省 + 市 + 区 + 街道 + 小区」，
 * 例如：某省某市某区某街道某小区。
 *
 * 这里不依赖高德 Android SDK，也不把任何 Key 写进代码：
 *  - 高德网页逆地理接口给省/市/区，以及「在××小区附近」这类点位描述；
 *  - 系统 Geocoder 补街道（subLocality）和小区名。
 * 两个来源并发请求，谁先到都不影响另一个；失败就降级，不阻塞保存。
 */
object OaAddress {

    private const val PI = 3.141592653589793
    private const val A = 6378245.0
    private const val EE = 0.00669342162296594323

    private val ROAD_SUFFIXES = listOf("路", "街", "道", "巷", "胡同", "大道", "辅路", "高速", "桥", "立交", "隧道")
    private val ROAD_WORDS = listOf("辅路", "高速", "立交", "隧道", "大道")
    private val RESIDENTIAL_MARKERS = listOf(
        "小区", "花园", "家园", "苑", "府", "城", "园", "公寓", "社区",
        "大厦", "广场", "新村", "里", "院", "邸", "湾", "岛", "墅", "庭"
    )

    data class Result(
        val address: String,
        val source: String,
        val warning: String = ""
    )

    /** 高德网页接口返回的行政区和点位。 */
    private data class Amap(
        val province: String,
        val city: String,
        val district: String,
        val poi: String,
        val street: String
    )

    suspend fun resolve(ctx: Context, lat: Double, lon: Double, fallbackName: String = ""): Result = coroutineScope {
        // 围栏内部存 WGS-84；高德网页接口吃 GCJ-02，先换算一次。
        val amapPoint = wgs2gcj(lat, lon)
        val amapTask = async(FeatureDispatchers.oa) { runCatching { amap(amapPoint.first, amapPoint.second) }.getOrNull() }
        val geoTask = async(FeatureDispatchers.oa) { geocoder(ctx.applicationContext, lat, lon) }
        val amap = amapTask.await()
        val geo = geoTask.await()

        val admin = adminParts(amap, geo)
        val geoLine = cleanGeoLine(geo?.getAddressLine(0))
        if (geoLine.isNotBlank() &&
            admin.first.isNotBlank() && geoLine.contains(admin.first) &&
            (geoLine.contains("街道") || geoLine.contains("镇") || geoLine.contains("乡")) &&
            geoLine.contains(admin.third) &&
            !isRoadName(geoLine)
        ) {
            return@coroutineScope Result(
                address = if (geoLine.endsWith("城")) "${geoLine}小区" else geoLine,
                source = "系统地理编码",
                warning = if (amap == null) "高德行政区接口未返回，已用系统地址" else ""
            )
        }

        val street = streetOf(geo)
            .ifBlank { streetFromLine(geoLine) }
            .ifBlank { amap?.street.orEmpty() }
            .ifBlank { nearbyStreet(lat, lon) }
        // 高德 pos 是「离中心点最近的点位」，围栏中心靠近马路边时会返回
        // “在长江东路辅路附近”。这种情况不能直接拿来当小区名，
        // 否则会生成“省+市+区+街道+长江东路辅路”。
        val amapPoi = clean(amap?.poi)
        val geoPoi = clean(geo?.featureName)
        val geoRoad = clean(geo?.thoroughfare)
        val poi = pickPoi(
            amapPoi = amapPoi,
            geoPoi = geoPoi,
            geoRoad = geoRoad,
            fallback = fallbackName
        )

        val parts = listOf(admin.first, admin.second, admin.third, street, poi)
        val address = join(parts)
        val warn = when {
            address.isBlank() -> "自动获取失败，请手动填写或重试"
            street.isBlank() -> "已获取到省市区和小区，街道没解析到，可手动补全"
            poi.isBlank() -> "已获取到行政区，点位名没解析到，可手动补全"
            else -> ""
        }
        Result(address = address, source = "高德 + 系统地理编码", warning = warn)
    }

    /** 只取省、市、区三个行政段。 */
    private fun adminParts(amap: Amap?, geo: Address?): Triple<String, String, String> {
        var province = clean(amap?.province)
        var city = clean(amap?.city)
        var district = clean(amap?.district)

        if (province.isBlank()) province = clean(geo?.adminArea)
        if (city.isBlank()) city = clean(geo?.locality)
        if (district.isBlank()) district = clean(geo?.subAdminArea)

        // 少数系统把“市”放在 subAdminArea，把“区”放在 locality，按后缀纠正一次。
        if (city.isBlank() && district.endsWith("市")) {
            city = district
            district = clean(geo?.subAdminArea).takeIf { it.endsWith("区") || it.endsWith("县") }.orEmpty()
        }
        if (district.isBlank() && city.endsWith("区")) {
            district = city
            city = ""
        }
        return Triple(province, city, district)
    }

    /** 系统 Geocoder 的街道：subLocality 优先，其次 locality / subAdminArea 中带街道后缀的值。 */
    private fun streetOf(a: Address?): String {
        if (a == null) return ""
        val candidates = listOf(a.subLocality, a.locality, a.subAdminArea)
        for (raw in candidates) {
            val s = clean(raw)
            if (s.contains("街道") || s.endsWith("镇") || s.endsWith("乡")) {
                return streetInText(s).ifBlank { s }
            }
        }
        return ""
    }

    /**
     * 小区名优先：高德最近点位 > 系统 featureName > 围栏名称 > 系统道路名。
     * 道路名（路/街/大道/辅路…）分数最低，避免把“长江东路辅路”当小区。
     */
    private fun pickPoi(amapPoi: String, geoPoi: String, geoRoad: String, fallback: String): String {
        val candidates = listOf(amapPoi, geoPoi, clean(fallback), geoRoad)
            .filter { it.isNotBlank() }
        val best = candidates.maxByOrNull { poiScore(it) }.orEmpty()
        val normalized = normalizePoi(best)
        return normalized.ifBlank { clean(fallback) }
    }

    private fun poiScore(name: String): Int {
        var score = 0
        if (isRoadName(name)) score -= 50
        if (RESIDENTIAL_MARKERS.any { name.contains(it) }) score += 20
        if (name.endsWith("小区")) score += 10
        if (name.length in 2..12) score += 3
        return score
    }

    private fun isRoadName(name: String): Boolean {
        if (name.isBlank()) return false
        return ROAD_SUFFIXES.any { name.endsWith(it) } ||
            ROAD_WORDS.any { name.contains(it) }
    }

    /** “星月绿城”这类只有小区名、没有后缀的，补成 OA 记录里的“星月绿城小区”。 */
    private fun normalizePoi(name: String): String {
        var s = clean(name)
            .replace(Regex("(?:\\([^)]*\\)|（[^）]*）)"), "")
            .removeSuffix("附近")
            .removeSuffix("旁边")
            .trim()
        if (s.isBlank() || s.contains("小区") || isRoadName(s)) return s
        if (s.endsWith("城")) s = "${s}小区"
        return s
    }

    /** 从 Geocoder 的整行地址里抠出“××街道 / ××镇 / ××乡”。 */
    private fun streetFromLine(line: String): String {
        if (line.isBlank()) return ""
        return streetInText(line)
    }

    private fun streetInText(text: String): String {
        if (text.isBlank()) return ""
        val m = Regex("(?:在)?([\\u4e00-\\u9fa5]{2,6}(?:街道|镇|乡))").find(text) ?: return ""
        return m.groupValues[1]
    }

    /**
     * 系统 Geocoder 不可用时，用围栏点北侧约 500 米的点位描述补街道。
     * 高德 pos 在街道办/社区附近会写成“在丹阳街道办事处姬庄社区附近”，
     * 只取“丹阳街道”这一段，不猜具体社区。
     */
    private suspend fun nearbyStreet(lat: Double, lon: Double): String =
        withContext(FeatureDispatchers.oa) {
            val p = wgs2gcj(lat + 0.0048, lon)
            amap(p.first, p.second)?.street.orEmpty()
        }

    private fun cleanGeoLine(raw: String?): String =
        clean(raw)
            .removePrefix("中国")
            .replace(" ", "")
            .trim()

    /** WGS-84 → GCJ-02。围栏点从地图点选回来是 WGS，高德接口要 GCJ。 */
    private fun wgs2gcj(lat: Double, lon: Double): Pair<Double, Double> {
        if (outOfChina(lat, lon)) return lat to lon
        val dLat0 = tLat(lon - 105.0, lat - 35.0)
        val dLon0 = tLon(lon - 105.0, lat - 35.0)
        val radLat = lat / 180.0 * PI
        val magic = 1 - EE * sin(radLat) * sin(radLat)
        val sqrtMagic = sqrt(magic)
        val dLat = (dLat0 * 180.0) / ((A * (1 - EE)) / (magic * sqrtMagic) * PI)
        val dLon = (dLon0 * 180.0) / (A / sqrtMagic * cos(radLat) * PI)
        return (lat + dLat) to (lon + dLon)
    }

    private fun outOfChina(lat: Double, lon: Double): Boolean =
        lon < 72.004 || lon > 137.8347 || lat < 0.8293 || lat > 55.8271

    private fun tLat(x: Double, y: Double): Double {
        var r = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        r += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        r += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
        r += (160.0 * sin(y / 12.0 * PI) + 320.0 * sin(y * PI / 30.0)) * 2.0 / 3.0
        return r
    }

    private fun tLon(x: Double, y: Double): Double {
        var r = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        r += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        r += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
        r += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
        return r
    }

    private fun amap(lat: Double, lon: Double): Amap? {
        val url = URL(
            "https://ditu.amap.com/service/regeo?longitude=" +
                String.format(Locale.US, "%.6f", lon) +
                "&latitude=" +
                String.format(Locale.US, "%.6f", lat)
        )
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 4_000
            readTimeout = 6_000
            useCaches = false
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            setRequestProperty("Accept", "application/json, text/plain, */*")
            setRequestProperty("Referer", "https://ditu.amap.com/")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) return null
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val root = JSONObject(text)
            if (root.optString("status") != "1") return null
            val data = root.optJSONObject("data") ?: return null
            if (data.optString("code") != "1") return null

            val desc = clean(data.optString("desc"))
            val descParts = desc.split(',', '，').map { clean(it) }
            val pos = clean(data.optString("pos"))
            val first = pos.split(',', '，').firstOrNull().orEmpty()
            val poi = first
                .removePrefix("在")
                .removeSuffix("附近")
                .removeSuffix("旁边")
                .trim()

            Amap(
                province = clean(data.optString("province")).ifBlank { descParts.getOrNull(0).orEmpty() },
                city = clean(data.optString("city")).ifBlank { descParts.getOrNull(1).orEmpty() },
                district = clean(data.optString("district")).ifBlank { descParts.getOrNull(2).orEmpty() },
                poi = poi.takeIf { it.isNotBlank() && it != "附近" && it != "旁边" }.orEmpty(),
                street = streetInText(pos)
            )
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun geocoder(ctx: Context, lat: Double, lon: Double): Address? =
        withContext(FeatureDispatchers.oa) {
            withTimeoutOrNull(5_000) {
                runCatching {
                    val geocoder = Geocoder(ctx, Locale.CHINA)
                    if (!Geocoder.isPresent()) return@runCatching null
                    @Suppress("DEPRECATION")
                    geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
                }.getOrNull()
            }
        }

    private fun join(parts: List<String>): String {
        val out = StringBuilder()
        for (raw in parts) {
            val p = clean(raw)
            if (p.isBlank()) continue
            if (out.endsWith(p)) continue
            // 某些系统会把省和市连在一起返回，与省段重复，只保留更完整的一段。
            if (out.isNotEmpty() && p.startsWith(out.toString())) {
                out.setLength(0)
                out.append(p)
                continue
            }
            out.append(p)
        }
        return out.toString()
    }

    private fun clean(raw: String?): String =
        raw.orEmpty()
            .replace("\u00A0", " ")
            .replace("\u3000", " ")
            .trim()
            .trim(',', '，', ';', '；', ' ')
            .replace(Regex("\\s+"), "")
}
