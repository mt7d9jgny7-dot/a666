package com.example.a666.audit

import android.content.Context
import android.util.Base64
import com.example.a666.BuildConfig
import com.example.a666.logic.PlatformAccountStore
import com.example.a666.network.HeatAuditClient
import com.example.a666.network.Http
import com.example.a666.network.OpengisClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 稽查接口要用的 token。
 *
 * 抓包里的 token 是 `/opengisapp/api/login` 签发的，a666 平时用的是 `/opengis/sys/verifyLogin`
 * 签发的 JWT —— 两者同为 JWT + header `token`，但**是否同一密钥没验证过**。
 * 所以这里先探一次（拿现有 token 打 `summary`）：通了就全程复用，不通才退化到 App 端登录。
 *
 * 探测结果缓存在进程内（[mode]），避免每次提交都多打一次请求。
 * 退化登录的 token 只存在本机 SharedPreferences（不入库、不打日志），过期前 5 分钟自动重取。
 */
object AuditToken {

    private const val PREFS = "audit_session"
    private const val KEY_TOKEN = "token"
    private const val KEY_EXP = "exp"
    private const val SLACK_MS = 5 * 60 * 1000L

    private const val MODE_UNKNOWN = 0
    private const val MODE_OPENGIS = 1
    private const val MODE_OPENGISAPP = 2

    @Volatile private var mode = MODE_UNKNOWN

    /** 当前走的是哪条鉴权（界面上做一行小字提示用） */
    fun modeLabel(): String = when (mode) {
        MODE_OPENGIS -> "复用平台登录"
        MODE_OPENGISAPP -> "稽查端登录"
        else -> "未探测"
    }

    suspend fun get(ctx: Context, onLog: (String) -> Unit = {}): String = withContext(Dispatchers.IO) {
        val account = PlatformAccountStore.selected(ctx, PlatformAccountStore.ROOM)
            ?: throw HeatAuditClient.AuditError("平台账号为空：请先在「室温查询」页填写账号密码")
        if (mode == MODE_OPENGISAPP) return@withContext appToken(ctx, account.username, account.password, force = false)

        val token = OpengisClient.tokenOf(ctx, account.username, account.password, onLog)
        if (mode == MODE_OPENGIS) return@withContext token

        val probed = runCatching { HeatAuditClient.summary(token) }
        if (probed.isSuccess) {
            mode = MODE_OPENGIS
            onLog("稽查接口：复用平台登录凭证")
            return@withContext token
        }
        onLog("稽查接口不接受平台凭证，改走稽查端登录")
        mode = MODE_OPENGISAPP
        appToken(ctx, account.username, account.password, force = true)
    }

    /** 平台踢掉凭证 / 401 时强制重取 */
    suspend fun refresh(ctx: Context, onLog: (String) -> Unit = {}): String = withContext(Dispatchers.IO) {
        val account = PlatformAccountStore.selected(ctx, PlatformAccountStore.ROOM)
            ?: throw HeatAuditClient.AuditError("平台账号为空：请先在「室温查询」页填写账号密码")
        if (mode == MODE_OPENGIS) {
            val t = runCatching { OpengisClient.tokenOf(ctx, account.username, account.password, onLog, force = true) }
            if (t.isSuccess) return@withContext t.getOrThrow()
            mode = MODE_OPENGISAPP
        }
        appToken(ctx, account.username, account.password, force = true)
    }

    private fun appToken(ctx: Context, user: String, pwd: String, force: Boolean): String {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!force) {
            val cached = sp.getString(KEY_TOKEN, null)
            val exp = sp.getLong(KEY_EXP, 0L)
            if (!cached.isNullOrBlank() && exp - System.currentTimeMillis() > SLACK_MS) return cached
        }
        val url = BuildConfig.OI_BASE + "/opengisapp/api/login?userName=" +
            URLEncoder.encode(user, "UTF-8") + "&password=" + URLEncoder.encode(pwd, "UTF-8")
        val (http, text) = Http.call(url, "GET", 8_000, 30_000) { conn ->
            conn.setRequestProperty("accept", Http.ACCEPT)
            conn.setRequestProperty("User-Agent", Http.USER_AGENT)
        }
        if (http !in 200..299) throw HeatAuditClient.AuditError("稽查端登录失败（HTTP $http）", httpCode = http)
        val json = runCatching { JSONObject(text) }.getOrElse {
            throw HeatAuditClient.AuditError("稽查端登录返回非 JSON")
        }
        val code = json.optInt("code", 0)
        val token = json.optJSONObject("data")?.optString("token").orEmpty()
        if (code != 1000 || token.isBlank()) {
            throw HeatAuditClient.AuditError(
                "稽查端登录被拒：${json.optString("message").ifBlank { "账号或密码不对" }}",
                code = code, httpCode = http
            )
        }
        val exp = jwtExpireAt(token) ?: (System.currentTimeMillis() + 6 * 3600_000L)
        sp.edit().putString(KEY_TOKEN, token).putLong(KEY_EXP, exp).apply()
        return token
    }

    private fun jwtExpireAt(token: String): Long? = runCatching {
        val payload = token.split('.').getOrNull(1) ?: return null
        val json = String(Base64.decode(payload, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))
        JSONObject(json).optLong("exp").takeIf { it > 0 }?.times(1000)
    }.getOrNull()
}
