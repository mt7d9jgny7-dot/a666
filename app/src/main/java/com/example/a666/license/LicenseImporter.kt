package com.example.a666.license

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.example.a666.data.Sec
import com.example.a666.data.UsDatabase
import com.example.a666.data.UsKeyReqEntity
import com.example.a666.data.UsLicenseEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * 导入 `.key`（v4）。
 *
 * 严格一次性口径：
 *  - 本机有对应申请记录：必须是 `exported`（或导出中途留下的 `writing`），且当前时间不晚于申请到期；
 *    已经 `used` 且不是同一把 Key → 拒绝；同一把 Key 重复导入 → 幂等成功。
 *  - 本机没有申请记录（清数据 / 重装 / 旧版本留下）：直接拒绝，需重新导出申请并生成新 Key。
 *
 * v4 验链：
 *  1. 外层用内置 Key 生成端 ECDSA 公钥验签，且 keygenSignPub / keygenSignFp 必须等于内置值；
 *  2. licenseUnwrapFp 必须等于本机这次安装的 license-unwrap 公钥指纹；
 *  3. 用本机 Keystore RSA 私钥解封 AES key，再解正文；
 *  4. 正文里的 licenseUnwrapPub / 指纹、机器码、deviceHash、reqSha 必须全部对齐。
 */
object LicenseImporter {

    const val HEADER = LicenseKeys.KEY_HEADER
    const val MAX_FILE_BYTES = 256 * 1024

    data class Parsed(
        val rid: String,
        val machine: String,
        val name: String,
        val level: LicenseLevel,
        val issued: Long,
        val notAfter: Long,
        val digest: String,
        val request: UsKeyReqEntity,
        val downgrade: Boolean,
        val alreadySame: Boolean
    )

    sealed class Result {
        data class Ok(val parsed: Parsed) : Result()
        data class Err(val message: String) : Result()
    }

    suspend fun parse(ctx: Context, uri: Uri): Result = withContext(Dispatchers.IO) {
        try {
            val raw = ctx.contentResolver.openInputStream(uri)?.use { readLimited(it) }
                ?: return@withContext Result.Err("无法读取所选文件")
            val text = String(raw, Charsets.UTF_8).trim()
            val lines = text.split('\n', limit = 2)
            if (lines.size != 2 || lines[0].trim() != HEADER) {
                return@withContext Result.Err("不是 a666 v4 授权 Key 文件（旧版 Key 已停用）")
            }
            val env = JSONObject(String(LicenseCrypto.unb64u(lines[1].trim()), Charsets.UTF_8))
            val v = env.optInt("v", 0)
            if (v != LicenseKeys.FILE_VERSION) {
                return@withContext Result.Err("Key 版本不支持：请让 a666 重新导出 v4 申请并重新生成")
            }
            val rid = env.optString("rid")
            val reqSha = env.optString("reqSha")
            val machineHash = env.optString("machineHash")
            val deviceHash = env.optString("deviceHash")
            val licenseUnwrapFp = env.optString("licenseUnwrapFp")
            val keygenSignPub = env.optString("keygenSignPub")
            val keygenSignFp = env.optString("keygenSignFp")
            val encKey = env.optString("encKey")
            val nonceText = env.optString("nonce")
            val cipherText = env.optString("cipher")
            if (reqSha.length != 64 || machineHash.length != 64 || deviceHash.length != 64 ||
                licenseUnwrapFp.length != 64 || keygenSignFp.length != 64
            ) {
                return@withContext Result.Err("Key 缺少绑定摘要，无法校验是否拼接")
            }
            if (keygenSignPub != LicenseKeys.keygenSignPubB64 ||
                keygenSignFp != LicenseKeys.keygenSignFingerprint
            ) {
                return@withContext Result.Err("这个 Key 不是本系统信任的 Key 生成端签发的")
            }
            val sig = LicenseCrypto.unb64u(env.optString("sig"))
            val canonical =
                "$HEADER\n$v\n$rid\n$reqSha\n$machineHash\n$deviceHash\n$licenseUnwrapFp\n$keygenSignPub\n$encKey\n$nonceText\n$cipherText"
            val ok = LicenseCrypto.verify(
                LicenseKeys.keygenSignPublic,
                canonical.toByteArray(Charsets.UTF_8),
                sig
            )
            if (!ok) return@withContext Result.Err("Key 签名校验失败，文件被修改或不是本系统生成")

            val localUnwrapFp = A666Keystore.unwrapFingerprint()
            val localUnwrapPub = A666Keystore.unwrapPublicB64()
            if (licenseUnwrapFp != localUnwrapFp) {
                return@withContext Result.Err("这个 Key 不是给本机这次安装的 a666 生成的")
            }

            val wrapped = LicenseCrypto.unb64u(encKey)
            val aesKey = A666Keystore.decryptWrappedKey(wrapped)
            if (aesKey.size != 32) return@withContext Result.Err("Key 的 AES 密钥长度不支持")
            val aad =
                "$HEADER|$v|$rid|$reqSha|$machineHash|$deviceHash|$licenseUnwrapFp"
            val plain = LicenseCrypto.aesGcmDecrypt(
                aesKey,
                LicenseCrypto.unb64u(nonceText),
                LicenseCrypto.unb64u(cipherText),
                aad.toByteArray(Charsets.UTF_8)
            )
            val obj = JSONObject(String(plain, Charsets.UTF_8))
            if (obj.optString("kind") != LicenseKeys.KEY_KIND) {
                return@withContext Result.Err("Key 内容格式不正确")
            }
            if (obj.optInt("v", 0) != LicenseKeys.FILE_VERSION) {
                return@withContext Result.Err("Key 内容版本不支持")
            }
            val payloadRid = obj.optString("rid")
            val payloadReqSha = obj.optString("reqSha")
            val machine = obj.optString("machine")
            val payloadMachineHash = obj.optString("machineHash")
            val payloadDeviceHash = obj.optString("deviceHash")
            val payloadUnwrapPub = obj.optString("licenseUnwrapPub")
            val payloadUnwrapFp = obj.optString("licenseUnwrapFp")
            val payloadKeygenSignFp = obj.optString("keygenSignFp")
            val payloadKeygenUnwrapFp = obj.optString("keygenUnwrapFp")
            if (payloadRid != rid) return@withContext Result.Err("Key 申请单号不一致")
            if (payloadReqSha != reqSha) return@withContext Result.Err("Key 申请摘要不一致")
            if (payloadDeviceHash != deviceHash) return@withContext Result.Err("Key 设备档案摘要不一致")
            if (payloadUnwrapPub != localUnwrapPub || payloadUnwrapFp != localUnwrapFp) {
                return@withContext Result.Err("Key 的授权解封公钥与本机不匹配")
            }
            if (payloadKeygenSignFp != LicenseKeys.keygenSignFingerprint ||
                payloadKeygenUnwrapFp != LicenseKeys.keygenUnwrapFingerprint
            ) {
                return@withContext Result.Err("Key 的生成端指纹与本系统不匹配")
            }
            if (obj.optString("machineAlg") != LicenseDevice.ALG) {
                return@withContext Result.Err("Key 机器码算法版本不匹配")
            }

            val currentMachine = LicenseMachine.code(ctx)
            val currentHash = LicenseCrypto.sha256Hex(currentMachine.toByteArray(Charsets.UTF_8))
            if (!LicenseCrypto.constantTimeEquals(
                    machine.toByteArray(Charsets.UTF_8),
                    currentMachine.toByteArray(Charsets.UTF_8)
                ) || payloadMachineHash != currentHash
            ) {
                return@withContext Result.Err("这个 Key 不是给本机生成的")
            }
            val level = LicenseLevel.of(obj.optString("level"))
                ?: return@withContext Result.Err("Key 里的使用者级别无效")
            val name = obj.optString("name").trim().take(40)
            if (name.isBlank()) return@withContext Result.Err("Key 里缺少使用者姓名")
            val issued = obj.optLong("issued", 0L)
            val notAfter = obj.optLong("notAfter", 0L)
            if (notAfter > 0L && System.currentTimeMillis() > notAfter) {
                return@withContext Result.Err("Key 已过期")
            }
            val digest = LicenseCrypto.sha256Hex(raw)

            val request = UsDatabase.get(ctx).keyReqDao().read(rid)
                ?: return@withContext Result.Err(
                    "本机没有这份申请的记录，无法校验一次性；请在 a666 重新导出加密申请后再生成 Key"
                )
            if (request.cReqDigest.isBlank()) {
                return@withContext Result.Err("这份申请没有记录摘要，请重新导出 v4 申请")
            }
            if (request.cReqDigest != reqSha) {
                return@withContext Result.Err("Key 与这份申请不配套，不能拼接使用")
            }
            if (request.cDeviceHash != deviceHash) {
                return@withContext Result.Err("Key 与这份申请的设备档案不配套")
            }
            if (request.machineAlg != LicenseDevice.ALG) {
                return@withContext Result.Err("申请记录的机器码算法版本不匹配")
            }
            if (request.machineHash != currentHash) {
                return@withContext Result.Err("申请记录不是本机的申请")
            }
            if (request.cKeyDigest.isNotBlank() && request.cKeyDigest != digest &&
                request.state == "used"
            ) {
                return@withContext Result.Err("这份申请已经生成过另一把 Key")
            }
            if (issued > request.expiresAt) {
                return@withContext Result.Err("申请已超过 1 小时有效期，请重新导出")
            }

            val cur = LicenseStore.current()
            val downgrade = cur.hasKey && level.rank < cur.level.rank
            val alreadySame = cur.hasKey && cur.digest == digest
            Result.Ok(
                Parsed(
                    rid = rid,
                    machine = machine,
                    name = name,
                    level = level,
                    issued = issued,
                    notAfter = notAfter,
                    digest = digest,
                    request = request,
                    downgrade = downgrade,
                    alreadySame = alreadySame
                )
            )
        } catch (e: Exception) {
            Result.Err("Key 解析失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    suspend fun commit(ctx: Context, parsed: Parsed): Result = withContext(Dispatchers.IO) {
        try {
            val now = System.currentTimeMillis()
            val db = UsDatabase.get(ctx)
            db.withTransaction {
                db.licenseDao().write(
                    UsLicenseEntity(
                        id = 1,
                        cLevel = Sec.enc(parsed.level.code),
                        cName = Sec.enc(parsed.name),
                        cMachine = Sec.enc(parsed.machine),
                        cKid = Sec.enc(parsed.rid),
                        cIssued = Sec.enc(parsed.issued.toString()),
                        cNotAfter = Sec.enc(parsed.notAfter.toString()),
                        cDigest = Sec.enc(parsed.digest),
                        cFileVersion = LicenseKeys.FILE_VERSION,
                        createdAt = now,
                        updatedAt = now
                    )
                )
                db.keyReqDao().write(
                    parsed.request.copy(
                        state = "used",
                        cKeyDigest = parsed.digest,
                        usedAt = now
                    )
                )
            }

            val newState = LicenseState(
                level = parsed.level,
                name = parsed.name,
                machine = parsed.machine,
                kid = parsed.rid,
                issued = parsed.issued,
                notAfter = parsed.notAfter,
                digest = parsed.digest,
                hasKey = true,
                fileVersion = LicenseKeys.FILE_VERSION
            )
            LicenseStore.applyState(ctx, newState)
            LicenseEnforcer.apply(ctx, parsed.level)
            Result.Ok(parsed)
        } catch (e: Exception) {
            Result.Err("Key 写入失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun readLimited(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > MAX_FILE_BYTES) error("Key 文件过大")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
