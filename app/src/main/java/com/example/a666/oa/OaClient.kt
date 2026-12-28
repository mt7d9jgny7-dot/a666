package com.example.a666.oa

import com.example.a666.BuildConfig
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * OA 原生登录 + 考勤接口。
 *
 * 登录走网页登录 `/seeyon/main.do?method=login`：
 *  - GET `/seeyon/index.jsp`，拿 `JSESSIONID` 和 `_SecuritySeed`；
 *  - 密码用 CryptoJS 兼容的 OpenSSL KDF + DES/CBC 加密；
 *  - POST 表单，服务端 302 到 `indexOpenWindow.jsp`，Set-Cookie 里是新的 `JSESSIONID`；
 *  - 后续 attApi 只用这个 JSESSIONID，不调用 device/bind，不占 M3 设备名额。
 *
 * OA 一个账号只保留一个有效会话：新登录会把旧会话挤掉（旧会话再请求就报「在别处登录」）。
 * 所以打卡与外出单共用 [OaSessionKeeper] 里的同一个会话，**不各登各的**；
 * 会话真失效时由 att/rest 自动原地换一次 cookie 再重试，调用端拿着旧对象也照样能用。
 */
object OaClient {

    val BASE = BuildConfig.OA_BASE
    private const val LOGIN_PAGE = "/seeyon/index.jsp"
    private const val LOGIN_POST = "/seeyon/main.do?method=login"
    private const val ATT_PATH = "/seeyon/rest/lexmisAtt/attCommon/attApi"

    /** 会话：cookie 可变，失效时由 [OaSessionKeeper] 原地换新，持有旧引用的调用端自动跟上。 */
    class Session(var cookie: String, val account: String = "", val password: String = "") {
        val canRelogin: Boolean get() = account.isNotBlank() && password.isNotBlank()
    }

    /** 服务端认为当前会话已失效（被别处登录挤掉 / 超时），需要换会话重试。 */
    class SessionDeadException(message: String) : Exception(message)

    suspend fun login(account: String, password: String): Session = withContext(Dispatchers.IO) {
        val get = open("$BASE$LOGIN_PAGE", "GET")
        val html = readAll(get)
        val firstCookie = jsession(getSetCookies(get)).ifBlank { error("登录页没有 JSESSIONID") }
        get.disconnect()
        val seed = Regex("var _SecuritySeed\\s*=\\s*'([^']*)'").find(html)?.groupValues?.get(1)
            ?: error("登录页没有 _SecuritySeed")

        val form = linkedMapOf(
            "login_username" to account,
            "login_password" to desEncrypt(password, seed),
            "login_validatePwdStrength" to "4",
            "authorization" to "",
            "login.timezone" to "Asia/Shanghai",
            // 属地两个字段是账号所在机构的属地，属于「指纹」，值由构建期注入
            "province" to BuildConfig.OA_PROVINCE,
            "city" to BuildConfig.OA_CITY,
            "rectangle" to "",
            "fontSize" to "12",
            "screenWidth" to "1080",
            "screenHeight" to "2376",
            "random" to "",
            "trustdo_type" to ""
        )
        val body = form.entries.joinToString("&") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
        }
        val post = open("$BASE$LOGIN_POST", "POST").apply {
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            setRequestProperty("Cookie", firstCookie)
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
        }
        post.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        val code = post.responseCode
        val location = post.getHeaderField("Location").orEmpty()
        val loginBody = runCatching { readAll(post) }.getOrDefault("")
        val nextCookie = jsession(getSetCookies(post))
        post.disconnect()

        if (code !in 300..399 || (!location.contains("indexOpenWindow") && !location.contains("main.do"))) {
            error("登录失败：HTTP $code，Location=$location ${loginBody.take(160)}")
        }
        Session(nextCookie.ifBlank { firstCookie }, account, password)
    }

    suspend fun status(
        session: Session,
        lat: Double? = null,
        lon: Double? = null
    ): JSONObject = att(
        session, "attMobileManager", "getAppUserCheckIn",
        JSONObject().apply {
            put("member_id", "")
            put("wifi_ssid", "")
            put("wifi_mac", "")
            // OA 要靠坐标判断「在不在有效打卡范围内」；不传坐标会直接返回 check_in_able=0。
            if (lat != null && lon != null) {
                put("latitude", lat)
                put("longitude", lon)
            }
        }
    )

    /**
     * 打卡提交：**不允许自动重登后重发**（`retryOnDead=false`）。
     * 打一次卡是「写」操作，会话被判失效时如果自动换会话再提交一次，很可能服务端第一次其实已经记上了，
     * 结果同一分钟留下两条打卡记录。这里只提交一次，结果不确定时交给调用方先复查 status 再决定。
     */
    suspend fun checkIn(
        session: Session,
        memberId: String,
        deviceNo: String,
        signAddress: String,
        lat: Double,
        lon: Double,
        time: String
    ): JSONObject = att(
        session, "attMobileManager", "userCheckIn",
        JSONObject().apply {
            put("member_id", memberId)
            put("device", deviceNo)
            put("check_in_time", time)
            put("check_in_type", "addr")
            put("wifi_ssid", "")
            put("wifi_mac", "")
            put("imgs", JSONArray())
            put("comment", "")
            put("sign_address", signAddress)
            put("latitude", lat)
            put("longitude", lon)
        },
        retryOnDead = false
    )

    suspend fun att(
        session: Session,
        manager: String,
        method: String,
        params: JSONObject,
        /** 会话失效时是否自动换会话重发；写操作（打卡）传 false，避免重复提交 */
        retryOnDead: Boolean = true
    ): JSONObject {
        val call: suspend () -> JSONObject = { attRaw(session, manager, method, params) }
        return if (retryOnDead) withSession(session) { call() } else call()
    }

    private suspend fun attRaw(
        session: Session,
        manager: String,
        method: String,
        params: JSONObject
    ): JSONObject = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("managerName", manager)
            put("methodName", method)
            put("params", params)
        }.toString()
        val conn = open("$BASE$ATT_PATH", "POST").apply {
            doOutput = true
            connectTimeout = 20_000
            readTimeout = 45_000
            setRequestProperty("Cookie", session.cookie)
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", "seeyon-m3/5.0.9")
            setRequestProperty("accessm3-scheme", "http")
        }
        val bytes = body.toByteArray(Charsets.UTF_8)
        conn.setFixedLengthStreamingMode(bytes.size)
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        val text = runCatching { readAll(conn) }.getOrDefault("")
        conn.disconnect()
        if (code !in 200..299) {
            if (sessionDeadHttp(code, text)) throw SessionDeadException("HTTP $code（$manager.$method）")
            error("HTTP $code（$manager.$method）：${text.take(200)}")
        }
        val obj = parseJson(text)
        if (sessionDeadBody(obj)) throw SessionDeadException(sessionDeadText(obj))
        obj
    }

    fun memberId(status: JSONObject): String =
        status.optJSONObject("data")?.optString("member_id").orEmpty()

    fun errcode(obj: JSONObject): String = obj.optString("errcode", "-1")

    fun errmsg(obj: JSONObject): String =
        obj.optString("errmsg").ifBlank { obj.optString("message") }

    fun nowText(): String {
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        f.timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        return f.format(Date())
    }

    // ───────────────────── 通用 REST ─────────────────────

    /**
     * 通用 JSON POST。coll/new、cap4/form 系列、workflow 系列、dee 系列都用它：
     * 和 attApi 共用同一个 Cookie 与 UA，只是路径和载荷不同。
     * 每条都带 cmprnd 随机数 + option.n_a_s=1，与移动端抓包（OA外出.chlz）一致。
     *
     * [retryOnDead] 为 false 时不经过 [withSession]：会话失效也不自动换会话重发，
     * 用于写操作（coll/send）避免一张单被提交两次。
     */
    suspend fun postJson(
        session: Session,
        path: String,
        body: String,
        retryOnDead: Boolean = true
    ): JSONObject {
        val call: suspend () -> JSONObject = { restRaw(session, "POST", path, body) }
        return if (retryOnDead) withSession(session) { call() } else call()
    }

    suspend fun getJson(session: Session, path: String, query: String = ""): JSONObject =
        withSession(session) { restRaw(session, "GET", path, "", query) }

    private suspend fun restRaw(
        session: Session,
        method: String,
        path: String,
        body: String,
        query: String = ""
    ): JSONObject = withContext(Dispatchers.IO) {
        val q = buildString {
            if (query.isNotBlank()) append(query).append('&')
            append("cmprnd=").append((10_000_000..99_999_999).random())
            append("&option.n_a_s=1")
        }
        val url = if (path.contains('?')) "$BASE$path&$q" else "$BASE$path?$q"
        val conn = open(url, method).apply {
            doOutput = method == "POST"
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Cookie", session.cookie)
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", "seeyon-m3/5.0.9")
            setRequestProperty("accessm3-scheme", "http")
            setRequestProperty("cmp-plugins", "cmp/faceid/login_hashordes/zxgreadstate")
        }
        if (method == "POST") {
            val bytes = body.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
        }
        val code = conn.responseCode
        val text = runCatching { readAll(conn) }.getOrDefault("")
        conn.disconnect()
        if (code !in 200..299) {
            if (sessionDeadHttp(code, text)) throw SessionDeadException("HTTP $code（$path）")
            error("HTTP $code（$path）：${text.take(200)}")
        }
        val obj = parseJson(text)
        if (sessionDeadBody(obj)) throw SessionDeadException(sessionDeadText(obj))
        obj
    }

    // ───────────────────── 会话失效识别 / 自动换会话 ─────────────────────

    /**
     * 会话失效时换一次 cookie 再重试同一请求。
     * 换会话由 [OaSessionKeeper] 串行化：同时失效的两个调用只会登录一次，
     * 后到的直接拿到别人刚换好的 cookie，不会互相把对方挤下线。
     */
    private suspend fun withSession(
        session: Session,
        block: suspend () -> JSONObject
    ): JSONObject {
        try {
            return block()
        } catch (e: SessionDeadException) {
            if (!session.canRelogin) throw e
            OaSessionKeeper.refresh(session)
            return block()
        }
    }

    private fun sessionDeadHttp(code: Int, text: String): Boolean =
        code == 401 || code == 403 || SESSION_DEAD_HINTS.any { text.contains(it) }

    private fun sessionDeadBody(obj: JSONObject): Boolean {
        val code = errcode(obj)
        if (code == "401" || code == "403") return true
        return sessionDeadHttp(200, errmsg(obj))
    }

    private fun sessionDeadText(obj: JSONObject): String =
        "会话已失效：${errmsg(obj).ifBlank { "errcode=${errcode(obj)}" }}"

    private val SESSION_DEAD_HINTS = listOf(
        "在别处登录", "已在其他地方登录", "未登录", "请重新登录", "登录已失效", "会话失效", "session"
    )

    // ───────────────────── HTTP / 加密 ─────────────────────

    private fun open(url: String, method: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20_000
            readTimeout = 45_000
            useCaches = false
            instanceFollowRedirects = false
        }

    private fun readAll(conn: HttpURLConnection): String {
        val stream: InputStream = if (conn.responseCode in 200..299) {
            conn.inputStream
        } else {
            conn.errorStream ?: conn.inputStream
        }
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun getSetCookies(conn: HttpURLConnection): List<String> {
        val out = mutableListOf<String>()
        conn.headerFields?.forEach { (k, v) ->
            if (k != null && k.equals("Set-Cookie", true)) v?.forEach { out += it }
        }
        return out
    }

    private fun jsession(cookies: List<String>): String =
        cookies.asSequence()
            .map { it.substringBefore(';') }
            .firstOrNull { it.startsWith("JSESSIONID=") }
            .orEmpty()

    private fun parseJson(text: String): JSONObject {
        val clean = text.trim().removePrefix("\uFEFF")
        return JSONObject(clean)
    }

    /** CryptoJS.DES.encrypt(message, stringKey) 的等价实现：OpenSSL KDF + Salted__ + DES-CBC/PKCS7。 */
    private fun desEncrypt(message: String, password: String): String {
        val salt = ByteArray(8).also { SecureRandom().nextBytes(it) }
        val material = kdf(password, salt)
        val key = material.copyOfRange(0, 8)
        val iv = material.copyOfRange(8, 16)
        val cipher = Cipher.getInstance("DES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "DES"), IvParameterSpec(iv))
        val ct = cipher.doFinal(message.toByteArray(Charsets.UTF_8))
        val out = ByteArrayOutputStream()
        out.write("Salted__".toByteArray(Charsets.US_ASCII))
        out.write(salt)
        out.write(ct)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun kdf(password: String, salt: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var prev = ByteArray(0)
        while (out.size() < 16) {
            val md = MessageDigest.getInstance("MD5")
            md.update(prev)
            md.update(password.toByteArray(Charsets.UTF_8))
            md.update(salt)
            prev = md.digest()
            out.write(prev)
        }
        return out.toByteArray()
    }
}

/**
 * 进程内唯一的一份 OA 会话，打卡 / 外出单 / 页面手动测试**共用**。
 *
 * 为什么要共用：OA 一个账号只保留最新登录的会话，新登录会把旧会话挤掉，
 * 旧会话再请求就报「在别处登录」。两个自动化过去各登各的，时间一重叠必然互相踢；
 * 现在先取缓存，缓存没有或已失效才登录，而且登录动作被 Mutex 串行化——
 * 同时进来的两个任务只会产生一次登录，后到的那次直接用前一次的结果。
 */
object OaSessionKeeper {

    /** 缓存有效期：服务端空闲超时通常 30 分钟起，这里提前一点主动换，避免跑到一半被踢。 */
    private const val TTL_MS = 25 * 60_000L

    private val mutex = Mutex()
    private var cached: OaClient.Session? = null
    private var stamp = 0L

    /** 取当前可用会话；账号/密码变了或缓存过期就重新登录一次。 */
    suspend fun session(account: String, password: String): OaClient.Session = mutex.withLock {
        val c = cached
        if (c != null && c.account == account && c.password == password &&
            c.cookie.isNotBlank() && System.currentTimeMillis() - stamp < TTL_MS
        ) {
            return@withLock c
        }
        OaClient.login(account, password).also {
            cached = it
            stamp = System.currentTimeMillis()
        }
    }

    /**
     * 会话被服务端判失效时换新：原地更新同一个 [OaClient.Session] 的 cookie，
     * 正在用旧引用的另一端自动拿到新 cookie。
     * 如果别的任务刚换过（缓存已不是传入那个对象），直接复用，不重复登录。
     */
    suspend fun refresh(old: OaClient.Session): OaClient.Session = mutex.withLock {
        val c = cached
        if (c != null && c !== old && c.account == old.account && c.password == old.password &&
            c.cookie.isNotBlank() && System.currentTimeMillis() - stamp < TTL_MS
        ) {
            return@withLock c
        }
        val fresh = OaClient.login(old.account, old.password)
        if (c != null && c.account == old.account && c.password == old.password) {
            c.cookie = fresh.cookie
            stamp = System.currentTimeMillis()
            c
        } else {
            cached = fresh
            stamp = System.currentTimeMillis()
            fresh
        }
    }

    /** 账号/密码改动后手动丢弃缓存。 */
    fun clear() {
        cached = null
        stamp = 0L
    }
}
