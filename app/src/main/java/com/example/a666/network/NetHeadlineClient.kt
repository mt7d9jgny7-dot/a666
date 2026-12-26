package com.example.a666.network

import com.example.a666.BuildConfig

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 标题下方滚动条的数据源（平衡平台）。
 *
 * 两个接口，一次刷新各打一次，拼出 9 个指标：
 *  1. GET  api/data/net/realdata?netName=…&pageModule=2&retDataFormat=3
 *     全网级：tagtemp 全网目标温度 / tagtempcal 计算值 / tagtempcaladj 修正值（单位 ℃ 或空）
 *  2. POST api/data/source/realdatabysystem?netName=…&pageModule=2&retDataFormat=3  body ["<热源号>"]
 *     热源级：shunshireliang 瞬时热量 / gongshuiwendu 供水温度 / huishuiwendu 回水温度
 *            gongshuishunshi 供水流量 / huishuishunshi 回水流量 / bushuishunshi 补水瞬时流量
 *
 * 两个接口的采样时刻各自独立（热源侧通常比全网目标温度晚 1~2 分钟），
 * 这里不强行对齐，滚动条末尾的「更新于」取全网级 dataTime。
 */
object NetHeadlineClient {

    /** 本公司换热站挂在同一个热网下；热源只有一路。名字与热源号都由构建期注入 */
    private val NET = BuildConfig.QW_NET_NAME
    private val SOURCE = BuildConfig.QW_SOURCE_ID

    data class Snapshot(
        val temp: String?,
        val tempCal: String?,
        val tempCalAdj: String?,
        val heat: String?,
        val supplyTemp: String?,
        val returnTemp: String?,
        val supplyFlow: String?,
        val returnFlow: String?,
        val makeupFlow: String?,
        val stamp: String?,
    )

    /**
     * 打两个接口并解析。
     * @throws com.example.a666.network.QuanwangClient.SessionExpired 凭证被顶掉时抛出，由上层换票重试
     */
    suspend fun read(token: String): Snapshot = coroutineScope {
        val query = "netName=" + URLEncoder.encode(NET, "UTF-8") +
            "&pageModule=2&retDataFormat=3"
        // 首页卡片和在线查询共用同一台平台服务器：两路并发 + 短超时，避免排队 90 秒看起来像“卡住”
        val netAsync = async(com.example.a666.logic.FeatureDispatchers.heat) {
            QuanwangClient.api(token, "api/data/net/realdata", query, null, 3_000, 5_000)
        }
        val sourceAsync = async(com.example.a666.logic.FeatureDispatchers.heat) {
            QuanwangClient.api(
                token, "api/data/source/realdatabysystem", query, "[\"$SOURCE\"]", 3_000, 5_000
            )
        }
        val net = netAsync.await()
        val source = sourceAsync.await()
        val nv = values(net)
        val sv = values(source)
        return@coroutineScope Snapshot(
            temp = nv["tagtemp"],
            tempCal = withUnit(nv["tagtempcal"], "℃"),
            tempCalAdj = nv["tagtempcaladj"],
            heat = sv["shunshireliang"],
            supplyTemp = sv["gongshuiwendu"],
            returnTemp = sv["huishuiwendu"],
            supplyFlow = sv["gongshuishunshi"],
            returnFlow = sv["huishuishunshi"],
            makeupFlow = sv["bushuishunshi"],
            stamp = timeOf(net) ?: timeOf(source),
        )
    }

    /** `values[]` → id 到「值 + 单位」，跳过没有 id 的点位；平台给 `--` 时原样保留 */
    private fun values(json: JSONObject): Map<String, String> {
        val out = HashMap<String, String>(32)
        val data = json.optJSONArray("data") ?: return out
        if (data.length() == 0) return out
        val vals = data.optJSONObject(0)?.optJSONArray("values") ?: return out
        for (i in 0 until vals.length()) {
            val v = vals.optJSONObject(i) ?: continue
            val id = v.optString("id")
            if (id.isEmpty()) continue
            val value = v.optString("value")
            val unit = v.optString("unit")
            out[id] = if (value == "--" || unit.isBlank()) value else value + unit
        }
        return out
    }

    /** 平台对计算值不给单位（只给 38.2），滚动条上补 ℃；缺失值保持 `--` */
    private fun withUnit(value: String?, unit: String): String? = when {
        value == null -> null
        value == "--" -> value
        value.endsWith(unit) -> value
        else -> value + unit
    }

    /** `2026-12-18 23:07:45` → `23:07:45`；取不到给 null */
    private fun timeOf(json: JSONObject): String? {
        val t = json.optJSONArray("data")?.optJSONObject(0)?.optString("dataTime").orEmpty()
        if (t.isBlank()) return null
        return t.substringAfter(' ', t)
    }
}
