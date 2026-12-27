package com.example.a666.logic

import android.content.Context
import com.example.a666.data.TokenCipher
import com.example.a666.data.ViolationDatabase
import com.example.a666.data.entity.PlatformAccountEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 平台账号库的读写口（「设置 → 平台账号管理」录入，各页面按需取用）。
 *
 * 每个平台可以存多组账号，具体用哪一组由「选择的登录账号」决定：
 * 选择结果只记账号 id，存在 SharedPreferences（[PREFS] / `sel:<平台>`），
 * 账号本身与密码留在数据库 `platform_account` 表，密码用 [TokenCipher]（Keystore AES-GCM）
 * 加密，代码里不出现任何账号密码常量。
 */
object PlatformAccountStore {

    /** 供热运营平台（opengis），室温查询与「更新室温」用它 */
    const val ROOM = "室温"

    /** 全网类平台账号（先只做归档管理，业务侧用到时按同一套接口取） */
    const val ALL_NET = "全网"


    /** Keystore 不可用时的明文兜底前缀（解密时按前缀区分，正常情况永远走加密分支） */
    private const val PLAIN_PREFIX = "p:"

    private const val PREFS = "platform_account_sel"

    /** 一组明文账号 */
    data class Account(val id: Long, val username: String, val password: String, val platform: String)

    /** 下拉菜单用的一条（不带明文密码） */
    data class Item(val id: Long, val username: String, val updatedAt: Long)

    // ───────────────────────── 读 ─────────────────────────

    /** 某平台的全部账号，最近录入的在前 */
    suspend fun items(ctx: Context, platform: String): List<Item> = withContext(Dispatchers.IO) {
        runCatching { ViolationDatabase.get(ctx).platformAccountDao().list(platform) }.getOrDefault(emptyList())
            .map { Item(it.id, it.username, it.updatedAt) }
    }

    /** 某平台当前选中的登录账号（没选过 / 选中的被删了就退回最近录入的一组） */
    suspend fun selected(ctx: Context, platform: String = ROOM): Account? = withContext(Dispatchers.IO) {
        val row = currentRow(ctx, platform) ?: return@withContext null
        val pass = decode(row.password) ?: return@withContext null
        if (row.username.isBlank() || pass.isEmpty()) return@withContext null
        Account(row.id, row.username.trim(), pass, platform)
    }

    /**
     * 界面用：当前选中的那一条（只要能拿到账号名就返回，**不要求密码能解密**）。
     *
     * 之前界面拿的是 [selected]，密码解不开就整条返回 null，界面上就显示成「未选择账号」，
     * 看着像「不记忆正在使用的账号」。选择只和账号 id 有关，显示不该依赖密码。
     */
    suspend fun currentItem(ctx: Context, platform: String = ROOM): Item? = withContext(Dispatchers.IO) {
        currentRow(ctx, platform)?.let { Item(it.id, it.username.trim(), it.updatedAt) }
    }


    /**
     * 取「当前选择」的那一行：先按 prefs 里的 id 找，找不到（被删了 / 没存过）退回最近录入的一组，
     * 并把回落结果写回 prefs，下次读取更直接。
     */
    private suspend fun currentRow(ctx: Context, platform: String): PlatformAccountEntity? {
        val dao = runCatching { ViolationDatabase.get(ctx).platformAccountDao() }.getOrNull() ?: return null
        val wanted = prefs(ctx).getLong(key(platform), 0L)
        val picked = (if (wanted > 0L) runCatching { dao.byId(wanted) }.getOrNull() else null)
            ?.takeIf { it.platform == platform }
        val row = picked ?: dao.list(platform).firstOrNull() ?: return null
        if (row.id != wanted) prefs(ctx).edit().putLong(key(platform), row.id).commit()
        return row
    }

    // ───────────────────────── 写 ─────────────────────────

    /**
     * 录入一组账号：同平台下账号名已存在就更新密码，否则新增一行；写完顺手设为「登录账号」。
     * @return 成功返回账号 id（0 = 写失败）
     */
    suspend fun save(
        ctx: Context,
        platform: String,
        username: String,
        password: String
    ): Long = withContext(Dispatchers.IO) {
        val user = username.trim()
        if (user.isEmpty() || password.isEmpty()) return@withContext 0L
        val dao = runCatching { ViolationDatabase.get(ctx).platformAccountDao() }.getOrNull()
            ?: return@withContext 0L
        val enc = encode(password)
        val now = System.currentTimeMillis()
        val id = runCatching {
            val old = dao.findByUsername(platform, user)
            if (old == null) {
                dao.insert(PlatformAccountEntity(platform = platform, username = user, password = enc, updatedAt = now))
            } else {
                dao.update(old.copy(username = user, password = enc, updatedAt = now))
                old.id
            }
        }.getOrDefault(0L)
        if (id > 0L) select(ctx, platform, id)
        id
    }

    /** 修改某一组账号（改账号名或改密码），改完同样设为「登录账号」 */
    suspend fun update(
        ctx: Context,
        platform: String,
        id: Long,
        username: String,
        password: String
    ): Boolean = withContext(Dispatchers.IO) {
        val user = username.trim()
        if (id <= 0L || user.isEmpty() || password.isEmpty()) return@withContext false
        val dao = runCatching { ViolationDatabase.get(ctx).platformAccountDao() }.getOrNull()
            ?: return@withContext false
        val old = runCatching { dao.byId(id) }.getOrNull() ?: return@withContext false
        val ok = runCatching {
            dao.update(old.copy(username = user, password = encode(password), updatedAt = System.currentTimeMillis()))
        }.isSuccess
        if (ok) select(ctx, platform, id)
        ok
    }

    /** 删除一组账号；删掉的正好是当前选择的，就把选择清掉（读取时自动回落到最近一组） */
    suspend fun delete(ctx: Context, platform: String, id: Long) = withContext(Dispatchers.IO) {
        runCatching { ViolationDatabase.get(ctx).platformAccountDao().delete(id) }
        if (prefs(ctx).getLong(key(platform), 0L) == id) {
            prefs(ctx).edit().remove(key(platform)).commit()
        }
        Unit
    }

    /** 指定某组账号为当前登录账号 */
    suspend fun select(ctx: Context, platform: String, id: Long) = withContext(Dispatchers.IO) {
        // commit 而不是 apply：选完马上可能被别的页面读，别卡在异步落盘上
        prefs(ctx).edit().putLong(key(platform), id).commit()
    }

    /** 解密某组账号的密码（编辑时回填用；解不开返回空串） */
    suspend fun passwordOf(ctx: Context, id: Long): String = withContext(Dispatchers.IO) {
        runCatching { ViolationDatabase.get(ctx).platformAccountDao().byId(id) }.getOrNull()
            ?.let { decode(it.password) }.orEmpty()
    }

    // ───────────────────────── 内部 ─────────────────────────

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(platform: String) = "sel:$platform"

    /** 加密存储；个位数机型的 Keystore 不可用时退回明文前缀，至少能用 */
    private fun encode(password: String): String =
        TokenCipher.encrypt(password) ?: (PLAIN_PREFIX + password)

    /** 解密；识别明文兜底前缀 */
    private fun decode(stored: String): String? =
        if (stored.startsWith(PLAIN_PREFIX)) stored.removePrefix(PLAIN_PREFIX)
        else TokenCipher.decrypt(stored)
}
