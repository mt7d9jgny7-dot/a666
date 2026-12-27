package com.example.a666.ui.onboard

import android.content.Context
import com.example.a666.data.AppDatabase
import com.example.a666.data.ViolationDatabase
import com.example.a666.license.LicenseStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 状态探测：只读真实存储。
 *
 * 两条硬约束（都踩过）：
 *  1. **库文件不存在就绝不打开**：`DbKey.forDatabase` 会 `DbRekey.awaitReKey` 阻塞等待换钥线程，
 *     全新安装第一次启动时那一步要几秒到几十秒，向导的「分流」若卡在这里就是一片空白加载圈。
 *     文件不存在时行数必然是 0，直接给 0 即可。
 *  2. 任何一条读失败都当 0/未授权，绝不让向导因为库异常而崩。
 */
object OnboardProbe {

    suspend fun probe(ctx: Context): OnboardSnapshot = withContext(Dispatchers.IO) {
        val hasKey = runCatching { LicenseStore.current().hasKey }.getOrDefault(false)
        val users = if (dbFileExists(ctx, AppDatabase.DB_NAME)) {
            runCatching { AppDatabase.get(ctx).userInfoDao().count() }.getOrDefault(0)
        } else 0
        val violationReady = dbFileExists(ctx, ViolationDatabase.DB_FILE_NAME)
        val platform = if (violationReady) {
            runCatching { ViolationDatabase.get(ctx).platformAccountDao().count() }.getOrDefault(0)
        } else 0
        val oa = if (violationReady) {
            runCatching { ViolationDatabase.get(ctx).oaUserDao().count() }.getOrDefault(0)
        } else 0
        OnboardSnapshot(hasKey = hasKey, users = users, platformAccounts = platform, oaAccounts = oa)
    }

    private fun dbFileExists(ctx: Context, name: String): Boolean = runCatching {
        File(ctx.getDatabasePath(name).absolutePath).let { it.exists() && it.length() > 0 }
    }.getOrDefault(false)
}
