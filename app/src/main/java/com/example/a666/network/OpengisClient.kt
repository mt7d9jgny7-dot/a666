package com.example.a666.network

import com.example.a666.BuildConfig
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.example.a666.data.SecretPrefs
import com.example.a666.logic.RoomTempImporter
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random

/**
 * 供热运营平台（opengis）在线取室内温度。
 *
 * 平台没有对外接口，取数要走「滑块验证码 → 账号密码登录 → 温度表分页」三步。
 * 账号密码由用户在「室温查询」页自己填（存 platform_account 表），
 * 本类只用传进来的账号，不保存任何账号密码常量。
 *
 * 接口（都挂在同一个 OpenGIS 站点上，地址由构建期注入）：
 *  - POST /opengis/sys/captcha/getCaptcha?type=SLIDER      拿滑块底图 + 拼图
 *  - POST /opengis/sys/captcha/checkCaptcha               上传滑动轨迹，过验返回凭证 JWT
 *  - POST /opengis/sys/verifyLogin                        账号 + 密码 + 凭证 → 用户 JWT（放 header `token`）
 *  - POST /opengis/dataManagement/temperature/getStationTree
 *        返回「运营部 → 小区」两级树，小区节点带 deviceNum（装了室温设备的户数）
 *  - POST /opengis/dataManagement/temperature/getRealRoomTempDeviceTable
 *        body 里 `subcom` = 运营部 id（必填），`stationId` = 小区 id（空 = 该运营部全量）。
 *        实测：单小区 3 秒左右；全量 546 户要 30~50 秒，所以按小区取更划算。
 *
 * 滑块识别：拼图（templateImage，带透明通道）与底图（backgroundImage）取边缘图后，
 * 在水平方向逐像素滑窗求「掩码内平均绝对差」，取最小者即缺口横坐标。
 * 平台校验直接用底图像素坐标（600 宽底图就传 0..600），不要按 400/600 缩放。
 */
object OpengisClient {

    private val BASE = BuildConfig.OI_BASE

    private const val PREFS = "opengis_session"

    /** 平台单页上限（一个小区不可能超过这个数） */
    private val PAGE_SIZE: Int get() = com.example.a666.dev.DevCfg.i("opengis.page_size", 1000).coerceIn(100, 5000)

    /** 分页保险上限 */
    private val MAX_PAGES: Int get() = com.example.a666.dev.DevCfg.i("opengis.max_pages", 20).coerceIn(1, 200)

    /** 凭证提前 5 分钟过期，避免用到临界票 */
    private const val TOKEN_SLACK_MS = 5 * 60 * 1000L

    /** 一次登录里最多重新取几次验证码（取验证码不提交密码，重试安全） */
    private val CAPTCHA_TRIES: Int get() = com.example.a666.dev.DevCfg.i("opengis.captcha_tries", 3).coerceIn(1, 10)

    /**
     * 登录失败后的冷却时长：平台对连续密码错误有保护（错几次就锁号），
     * 所以失败一次就先停一会儿，别让「开始查询」的连点把账号试锁。
     * 修改密码会立刻解除冷却。
     *
     * 这里只管**还没成功登录过的新账号**；已验证可用的老账号不受限（见 [isVerified]）。
     */
    private val FAIL_COOLDOWNS = longArrayOf(5 * 60_000L, 15 * 60_000L, 30 * 60_000L)

    /** 超过这个时间没有新的失败，之前的失败次数不再累计 */
    private const val FAIL_WINDOW_MS = 6 * 3600_000L

    /** 平台明确拒绝账号密码时抛这个：调用方不能再重试，否则就是帮平台凑失败次数 */
    class CredentialError(message: String) : Exception(message)

    /**
     * 树里取不到对应小区时的兜底运营部（抓包里这个部下有全公司 546 户的室温数据）。
     * 它只是一个组织 id，不是账号凭据。
     */
    private val FALLBACK_ORG = BuildConfig.OI_ORG_ID

    // ───────────────────────── 数据模型 ─────────────────────────

    /** 树里的一个小区（type=1） */
    data class Station(
        /** 接口里的 stationId */
        val id: String,
        val name: String,
        /** 所属运营部 id，接口的 subcom */
        val org: String,
        /** 该小区装了室温设备的户数 */
        val devices: Int
    )

    /** 一次取数的结果 */
    data class Fetch(
        val records: List<RoomTempImporter.TempRecord>,
        /** 实际拉了几页 */
        val pages: Int,
        /** 平台报的总条数 */
        val total: Int
    )

    /** 兜底运营部 id：本库小区在平台树里找不到对应节点时，用它拉全量再本地筛 */
    fun fallbackOrg(): String = FALLBACK_ORG

    // ───────────────────────── 登录 ─────────────────────────

    /**
     * 登录串行锁。
     *
     * 「室温查询」和「大楼查看 → 更新室温」可能同时用同一组账号取数：
     * 两边各自登录一次，平台会认后一次、把前一次的 token 顶掉，于是 401 → 重登 → 又顶掉，
     * 来回拉锯还平白多提交几次密码。这里把 [tokenOf] 整段锁起来，
     * 后进来的调用在锁内会先看到别人刚写好的缓存凭证，直接复用，不再重复登录。
     */
    private val LOGIN_LOCK = Any()

    /**
     * 拿一个可用的用户凭证（登录态按账号缓存在 SharedPreferences，过期前复用）。
     *
     * @param force 为 true 时忽略缓存强制重登（凭证被平台踢掉时用）
     */
    fun tokenOf(
        ctx: Context,
        username: String,
        password: String,
        onLog: (String) -> Unit,
        force: Boolean = false
    ): String = synchronized(LOGIN_LOCK) {
        val user = username.trim()
        require(user.isNotEmpty()) { "平台账号为空，请先在「室温查询」页填写账号密码" }
        require(password.isNotEmpty()) { "平台密码为空，请先在「室温查询」页填写账号密码" }

        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val keyToken = "token:$user"
        val keyExp = "exp:$user"
        if (!force) {
            val cached = SecretPrefs.get(sp, keyToken)
            val exp = sp.getLong(keyExp, 0L)
            if (!cached.isNullOrBlank() && exp - System.currentTimeMillis() > TOKEN_SLACK_MS) {
                onLog("沿用 $user 的登录凭证（还剩 ${(exp - System.currentTimeMillis()) / 60000} 分钟）")
                return@synchronized cached
            }
        }

        // 新账号（还没成功登录过）第一次出错就先停手：平台连错几次会锁号，不替用户去撞。
        // 老账号（这组账号密码已经登录成功过）不受限，查询时照旧一直用它登。
        val verified = isVerified(sp, user, password)
        val cooldown = if (verified) 0L else cooldownLeftMs(sp, user, password)
        if (cooldown > 0) {
            val minutes = (cooldown + 59_999) / 60_000
            throw CredentialError(
                "新账号首次登录失败，已暂停自动登录（约 $minutes 分钟后可再试）。" +
                    "请核对平台账号密码；修改密码后会立即解除限制"
            )
        }

        onLog("登录供热运营平台（$user）…")
        val token = login(sp, user, password, onLog)
        val expAt = jwtExpireAt(token) ?: (System.currentTimeMillis() + 6 * 3600_000L)
        // 凭证走 Keystore 加密再落盘（历史明文 token 读出来照样能用，下次登录覆盖成密文）
        SecretPrefs.put(sp, keyToken, token)
        sp.edit().putLong(keyExp, expAt).apply()
        onLog("登录成功（凭证有效至 ${clock(expAt)}）")
        token
    }

    /**
     * 走「滑块 → 登录」拿用户凭证。
     *
     * 验证码识别失败可以重试（这一步不提交密码，不会累计失败）；
     * 账号密码提交**只做一次**，被平台拒了就抛 [CredentialError] 交给界面，绝不自动重投。
     */
    private fun login(
        sp: android.content.SharedPreferences,
        user: String,
        password: String,
        onLog: (String) -> Unit
    ): String {
        var lastError = "验证码未通过"
        repeat(CAPTCHA_TRIES) { attempt ->
            val captchaToken = try {
                passCaptcha(attempt, onLog)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                onLog("第 ${attempt + 1} 次验证码未通过：$lastError")
                return@repeat
            }
            val json = try {
                postJson(
                    "/opengis/sys/verifyLogin",
                    JSONObject().put("username", user).put("password", password).put("token", captchaToken),
                    captchaToken,
                    "登录"
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                // 验证码本身被判失效：不是密码错，换一张再试
                if (isCaptchaError(msg)) {
                    lastError = msg
                    onLog("验证码被平台判失效，换一张再试：$msg")
                    return@repeat
                }
                recordFail(sp, user, password)
                throw CredentialError("平台拒绝登录：$msg。已停止本次重试，避免连续错误把账号锁住")
            }
            val token = json.optJSONObject("data")?.optString("token").orEmpty()
            if (token.isBlank()) {
                recordFail(sp, user, password)
                throw CredentialError("平台拒绝登录：没有返回登录凭证。已停止本次重试，避免连续错误把账号锁住")
            }
            // 这组账号密码登录成功过 → 记为已验证，以后查询一直用它登，不再受冷却限制
            clearFail(sp, user)
            sp.edit().putString("ok:$user", sha256(password)).apply()
            return token
        }
        throw IllegalStateException("登录供热平台失败：$lastError")
    }

    /** 过一次滑块，返回验证码凭证 */
    private fun passCaptcha(attempt: Int, onLog: (String) -> Unit): String {
        val captcha = postJson(
            "/opengis/sys/captcha/getCaptcha?type=SLIDER", JSONObject(), null, "获取验证码"
        )
        val id = captcha.optString("id")
        val img = captcha.optJSONObject("captcha") ?: error("平台没返回验证码")
        val bg = decodeImage(img.optString("backgroundImage")) ?: error("验证码底图解码失败")
        val tp = decodeImage(img.optString("templateImage")) ?: error("验证码拼图解码失败")
        onLog("识别滑块位置…（第 ${attempt + 1} 次）")
        val distance = solveOffset(bg, tp)
        val (track, lastMs) = buildTrack(distance)
        val start = System.currentTimeMillis() + 1000
        val check = postJson(
            "/opengis/sys/captcha/checkCaptcha",
            JSONObject().put("id", id).put(
                "data", JSONObject()
                    .put("bgImageWidth", img.optInt("backgroundImageWidth", bg.width))
                    .put("bgImageHeight", img.optInt("backgroundImageHeight", bg.height))
                    .put("startTime", isoUtc(start))
                    .put("stopTime", isoUtc(start + lastMs))
                    .put("trackList", track)
            ),
            null,
            "验证码校验"
        )
        val token = check.optJSONObject("data")?.optString("token").orEmpty()
        if (token.isBlank()) error("没拿到验证凭证")
        return token
    }

    /** 验证码类错误（与密码无关，可以换一张重试） */
    private fun isCaptchaError(msg: String): Boolean =
        msg.contains("验证码") || msg.contains("校验") || msg.contains("滑块") ||
            msg.contains("captcha", true)

    // ───── 登录失败冷却：新账号第一次出错就暂停；已验证的老账号一直用 ─────

    /** 这组「账号 + 密码」是否已经成功登录过（老账号） */
    private fun isVerified(
        sp: android.content.SharedPreferences,
        user: String,
        password: String
    ): Boolean = sp.getString("ok:$user", null) == sha256(password)

    private fun cooldownLeftMs(
        sp: android.content.SharedPreferences,
        user: String,
        password: String
    ): Long {
        val at = sp.getLong("failAt:$user", 0L)
        if (at <= 0L) return 0L
        val now = System.currentTimeMillis()
        val samePwd = sp.getString("failPwd:$user", null) == sha256(password)
        // 密码改过 = 用户确认过了，立刻放行；太久以前的失败也不再记着
        if (!samePwd || now - at > FAIL_WINDOW_MS) {
            clearFail(sp, user)
            return 0L
        }
        val count = sp.getInt("failCount:$user", 1).coerceIn(1, FAIL_COOLDOWNS.size)
        val left = at + FAIL_COOLDOWNS[count - 1] - now
        return if (left > 0) left else 0L
    }

    private fun recordFail(sp: android.content.SharedPreferences, user: String, password: String) {
        val now = System.currentTimeMillis()
        val hash = sha256(password)
        val samePwd = sp.getString("failPwd:$user", null) == hash
        val recent = now - sp.getLong("failAt:$user", 0L) <= FAIL_WINDOW_MS
        val count = if (samePwd && recent) sp.getInt("failCount:$user", 0) + 1 else 1
        // 老账号连着错到第 3 次，说明这组密码可能已经被平台改了：撤掉「已验证」，重新按新账号保护
        val edit = sp.edit()
        if (count >= FAIL_COOLDOWNS.size) edit.remove("ok:$user")
        edit.putLong("failAt:$user", now)
            .putInt("failCount:$user", count)
            .putString("failPwd:$user", hash)
            .apply()
    }

    private fun clearFail(sp: android.content.SharedPreferences, user: String) {
        sp.edit().remove("failAt:$user").remove("failCount:$user").remove("failPwd:$user").apply()
    }

    private fun sha256(text: String): String = runCatching {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        md.digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }.getOrDefault("")


    /** 清掉某账号的缓存凭证（换密码 / 被踢时用） */
    fun clearToken(ctx: Context, username: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove("token:${username.trim()}").remove("exp:${username.trim()}").apply()
    }

    // ───────────────────────── 小区列表 ─────────────────────────

    /**
     * 拉「运营部 → 小区」树，摊平成小区列表。
     *
     * @param onlyWithDevices 为 true 时只保留有室温设备的（deviceNum > 0）；
     *   全网小区页给「8543 取不到的小区」兜底时传 false，设备为 0 的小区也要能认出来
     *   （认出来才知道这个小区在 5300 里登记过、只是没有室温表）。
     */
    fun stations(token: String, onlyWithDevices: Boolean = true): List<Station> {
        val json = postJson(
            "/opengis/dataManagement/temperature/getStationTree", JSONObject(), token, "小区列表"
        )
        val roots = json.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<Station>(300)
        for (i in 0 until roots.length()) {
            val org = roots.optJSONObject(i) ?: continue
            val orgId = org.optString("id")
            val children = org.optJSONArray("children") ?: continue
            for (j in 0 until children.length()) {
                val s = children.optJSONObject(j) ?: continue
                val devices = s.optInt("deviceNum", 0)
                if (onlyWithDevices && devices <= 0) continue
                val name = s.optString("name").trim()
                val id = s.optString("id")
                if (id.isBlank() || name.isBlank()) continue
                out.add(Station(id = id, name = name, org = orgId, devices = devices))
            }
        }
        return out
    }

    /**
     * 一个小区的室温汇总（`subcom` = 运营部 id，`stationId` = 小区 id）。
     *
     * 返回平台原样的 data：allDeviceCount / onlineDeviceCount / offlineDeviceCount /
     * superDeviceCount / lowerDeviceCount / bottomDeviceCount / temperature。
     * 小区没有室温表时这些多数是 0 或 null —— 调用方「有多少显示多少」。
     */
    fun summary(token: String, org: String, stationId: String): JSONObject? {
        val body = JSONObject().put("subcom", org).put("stationId", stationId)
        return postJson(
            "/opengis/dataManagement/temperature/getRealRoomTempSummary", body, token, "小区室温汇总"
        ).optJSONObject("data")
    }

    /**
     * 在小区列表里找和本 App 小区名对应的那个。
     *
     * 平台叫法与本库小区名多数一致，少数带「小区/（东区）」之类后缀，所以先全名相等，
     * 再退一步「互相包含」。都找不到返回 null，调用方改用全量兜底。
     */
    fun matchStation(list: List<Station>, community: String): Station? {
        val name = community.trim()
        if (name.isEmpty()) return null
        val plain = name.replace(" ", "")
        list.firstOrNull { it.name == name }?.let { return it }
        list.firstOrNull { it.name.replace(" ", "") == plain }?.let { return it }
        return list.firstOrNull { it.name.contains(name) || name.contains(it.name) }
    }

    // ───────────────────────── 机组 / 循环泵频率 ─────────────────────────

    /**
     * 「站名 → objid」里的一个站。
     * objid 属于 **objectCode** 空间（机组接口要的就是它），
     * 和小区树里的 stationId 不是一套 id，两者不能互换。
     */
    data class ObjStation(val name: String, val objid: String)

    /** 一个机组（换热站的图形套），[setName] 一般带「低区 / 高区」后缀，[setCode] 是 A / B */
    data class StationSet(val setId: String, val setCode: String, val setName: String, val artworkId: String)

    /**
     * 一次拿全部「站名 → objid」（GET，实测 66ms，几百条一次到手）。
     * 泵频率只能按机组逐套取，这是整条链路的第一跳。
     */
    fun objStations(token: String): List<ObjStation> {
        val json = callJson("GET", "/opengis/dataInput/station/queryStationNameAndObjid", null, token, "站名映射")
        val arr = json.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<ObjStation>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").trim()
            val objid = o.optString("objid").trim()
            if (name.isEmpty() || objid.isEmpty()) continue
            out.add(ObjStation(name, objid))
        }
        return out
    }

    /** 一个站下挂的机组（A / B 套，实测 25ms） */
    fun stationSets(token: String, objectCode: String): List<StationSet> {
        val body = JSONObject().put("objectCode", objectCode)
        val json = callJson(
            "POST", "/opengis/scheduling/stationManage/getStationSetList", body, token, "机组列表"
        )
        val arr = json.optJSONObject("data")?.optJSONArray("detailList") ?: return emptyList()
        val out = ArrayList<StationSet>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val setId = o.optString("setId").trim()
            if (setId.isEmpty()) continue
            out.add(
                StationSet(
                    setId = setId,
                    setCode = o.optString("setCode"),
                    setName = o.optString("setName").trim(),
                    artworkId = o.optString("artworkId").ifBlank { "2" }
                )
            )
        }
        return out
    }

    /**
     * 一个机组的组态点位：paramName → 值（实测 620ms，23 个点位）。
     *
     * 循环泵频率在这几个 key 上：
     *   p221_v 1#循环泵频率反馈 / p221_m 1#给定 / p222_v 2#循环泵频率反馈
     *   pw221_v、pw222_v 补水泵频率反馈
     * 平台 `dataUnit` 写的是 `ZT`（单位没配），数值本身就是 Hz。
     */
    fun setParams(token: String, setId: String, artworkId: String): Map<String, String> {
        val body = JSONObject().put("setId", setId).put("artworkId", artworkId)
        val json = callJson(
            "POST", "/opengis/scheduling/stationManage/getStationParamsList", body, token, "机组参数"
        )
        val arr = json.optJSONArray("data") ?: return emptyMap()
        val out = HashMap<String, String>(arr.length() * 2)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val key = o.optString("paramName")
            if (key.isNotEmpty()) out[key] = o.optString("dataValue")
        }
        return out
    }

    // ───────────────────────── 温度表 ─────────────────────────

    /**
     * 拉一个小区（stationId 为空 = 整个运营部）的室温记录。
     *
     * 凭证中途失效时会自动清缓存、重登一次再重试本页。
     */
    fun records(
        ctx: Context,
        username: String,
        password: String,
        org: String,
        stationId: String,
        onLog: (String) -> Unit
    ): Fetch {
        var token = tokenOf(ctx, username, password, onLog)
        val out = ArrayList<RoomTempImporter.TempRecord>(400)
        var page = 1
        var got = 0
        var total = 0
        var pages = 0

        while (page <= MAX_PAGES) {
            val body = JSONObject()
                .put("pageIndex", page).put("pageSize", PAGE_SIZE).put("total", 0)
                .put("payStatus", "").put("onLineStatus", "").put("userCode", "")
                .put("subcom", org).put("stationId", stationId)

            val data = try {
                postJson(
                    "/opengis/dataManagement/temperature/getRealRoomTempDeviceTable",
                    body, token, "拉取室温"
                ).optJSONObject("data")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isAuthError(e.message)) throw e
                onLog("登录状态已失效，重新登录…")
                clearToken(ctx, username)
                token = tokenOf(ctx, username, password, onLog, force = true)
                postJson(
                    "/opengis/dataManagement/temperature/getRealRoomTempDeviceTable",
                    body, token, "拉取室温"
                ).optJSONObject("data")
            } ?: break

            total = data.optInt("total", 0)
            val rows = data.optJSONArray("records") ?: break
            for (i in 0 until rows.length()) {
                val o = rows.optJSONObject(i) ?: continue
                RoomTempImporter.recordOf(o)?.let { out.add(it) }
            }
            got += rows.length()
            pages = page
            if (rows.length() < PAGE_SIZE || got >= total) break
            page++
        }
        return Fetch(out, pages, total)
    }

    // ───────────────────────── 滑块 ─────────────────────────

    private fun jwtExpireAt(token: String): Long? = runCatching {
        val payload = token.split('.').getOrNull(1) ?: return null
        val json = String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))
        JSONObject(json).optLong("exp") * 1000L
    }.getOrNull()

    private fun clock(ms: Long): String =
        SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(ms))

    private fun decodeImage(dataUrl: String): Bitmap? = runCatching {
        val base64 = dataUrl.substringAfter(',', dataUrl)
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()

    /**
     * 求拼图在底图里的横坐标。
     *
     * 黑白边缘图 + 透明通道掩码的滑窗匹配：底图与拼图都先转灰度再取
     * `|左右差| + |上下差|` 作为边缘强度，只在拼图不透明的像素上求平均绝对差。
     */
    internal fun solveOffset(bg: Bitmap, template: Bitmap): Int {
        val bgW = bg.width
        val bgH = bg.height
        val tpW = template.width
        val tpH = template.height

        val bgPix = IntArray(bgW * bgH)
        bg.getPixels(bgPix, 0, bgW, 0, 0, bgW, bgH)
        val tpPix = IntArray(tpW * tpH)
        template.getPixels(tpPix, 0, tpW, 0, 0, tpW, tpH)

        val bgGray = gray(bgPix)
        val tpGray = gray(tpPix)
        val bgEdge = edges(bgGray, bgW, bgH)
        val tpEdge = edges(tpGray, tpW, tpH)

        // 拼图的不透明区域（alpha > 200），顺带取包围盒缩小滑窗范围
        var minX = tpW
        var maxX = -1
        var minY = tpH
        var maxY = -1
        for (y in 0 until tpH) {
            for (x in 0 until tpW) {
                if ((tpPix[y * tpW + x] ushr 24) > 200) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < 0) return 0

        val pieceW = maxX - minX + 1
        val pieceH = maxY - minY + 1
        val mask = BooleanArray(pieceW * pieceH)
        for (y in 0 until pieceH) {
            for (x in 0 until pieceW) {
                val px = tpPix[(y + minY) * tpW + (x + minX)]
                mask[y * pieceW + x] = (px ushr 24) > 200
            }
        }

        val last = bgW - pieceW - minX
        if (last <= 0) return 0

        var bestOffset = 0
        var bestScore = Long.MAX_VALUE
        for (offset in 0..last) {
            var sum = 0L
            var count = 0
            for (y in 0 until pieceH) {
                val bgRow = (y + minY) * bgW + minX + offset
                val tpRow = (y + minY) * tpW + minX
                for (x in 0 until pieceW) {
                    if (!mask[y * pieceW + x]) continue
                    val d = bgEdge[bgRow + x] - tpEdge[tpRow + x]
                    sum += if (d >= 0) d else -d
                    count++
                }
            }
            if (count > 0) {
                val score = sum * 1000 / count
                if (score < bestScore) {
                    bestScore = score
                    bestOffset = offset
                }
            }
        }
        return bestOffset
    }

    private fun gray(pixels: IntArray): IntArray {
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            out[i] = (r * 299 + g * 587 + b * 114) / 1000
        }
        return out
    }

    /** 简单梯度幅值（水平 + 垂直），边缘图对 JPEG 压缩与亮度差都不敏感 */
    private fun edges(gray: IntArray, w: Int, h: Int): IntArray {
        val out = IntArray(gray.size)
        for (y in 1 until h - 1) {
            val row = y * w
            val up = row - w
            val down = row + w
            for (x in 1 until w - 1) {
                val i = row + x
                val gx = gray[i + 1] - gray[i - 1]
                val gy = gray[down + x] - gray[up + x]
                out[i] = (if (gx >= 0) gx else -gx) + (if (gy >= 0) gy else -gy)
            }
        }
        return out
    }

    /**
     * 造一条像人手的滑动轨迹：先慢后快再收尾，y 带轻微抖动。
     * @return 轨迹 JSON 与总时长（毫秒）
     */
    private fun buildTrack(distance: Int): Pair<JSONArray, Long> {
        val list = JSONArray()
        var t = 800L
        list.put(JSONObject().put("x", 0).put("y", 0).put("type", "down").put("t", t))
        var x = 0
        while (x < distance) {
            x = minOf(distance, x + Random.nextInt(2, 6))
            t += Random.nextInt(20, 46)
            list.put(
                JSONObject().put("x", x)
                    .put("y", if (Random.nextInt(4) == 0) Random.nextInt(-1, 2) else 0)
                    .put("type", "move").put("t", t)
            )
        }
        t += 200
        list.put(JSONObject().put("x", distance).put("y", 0).put("type", "up").put("t", t))
        return list to t
    }

    // ───────────────────────── HTTP ─────────────────────────

    /** 判断错误是否是「凭证没了」——需要重新登录 */
    private fun isAuthError(msg: String?): Boolean {
        val m = msg ?: return false
        return m.contains("登录") || m.contains("TOKEN", true) ||
            m.contains("凭证") || m.contains("401")
    }

    /**
     * POST 一个 JSON 并解析返回。
     *
     * 平台的返回体有两种风格：多数接口带 `success`，验证码接口只回 `{id, captcha}`，
     * 因此只有明确出现失败标记时才判失败。
     *
     * @param label 出错时拼在消息前的步骤名，方便日志一眼看出卡在哪一步
     */
    private fun postJson(
        path: String,
        body: JSONObject,
        token: String? = null,
        label: String? = null
    ): JSONObject = callJson("POST", path, body, token, label)

    /** GET 一个接口并解析返回（只有站名映射这类查询接口用得到） */
    private fun getJson(path: String, token: String?, label: String? = null): JSONObject =
        callJson("GET", path, null, token, label)

    private fun callJson(
        method: String,
        path: String,
        body: JSONObject?,
        token: String? = null,
        label: String? = null
    ): JSONObject {
        fun tagged(msg: String) = if (label == null) msg else "$label：$msg"

        val (code, text) = Http.call(BASE + path, method, 15_000, 90_000) { conn ->
            conn.setRequestProperty("Content-Type", "application/json;charset=UTF-8")
            conn.setRequestProperty("Accept", "application/json, text/plain, */*")
            if (token != null) conn.setRequestProperty("token", token)
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
        }
        val json = runCatching { JSONObject(text) }.getOrElse {
            throw IllegalStateException(tagged("平台返回异常（HTTP $code）"))
        }
        val ok = when {
            json.has("success") -> json.optBoolean("success")
            json.has("code") -> json.optInt("code") == 0 || json.optInt("code") == 200
            else -> code in 200..299
        }
        if (!ok) {
            val msg = json.optString("message")
                .ifBlank { json.optString("msg") }
                .ifBlank { "HTTP $code" }
            throw IllegalStateException(tagged(msg))
        }
        return json
    }

    private fun isoUtc(ms: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(ms))
    }
}
