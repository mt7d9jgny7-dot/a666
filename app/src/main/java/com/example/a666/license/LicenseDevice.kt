package com.example.a666.license

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * 本机设备档案：`.req` 里携带的全部机器码输入项。
 *
 * v3 起不再读取序列号、IMEI、MEID、WLAN MAC、蓝牙地址：
 *  - 这些字段在 Android 10+ 对普通应用本来就被系统限制，读了也是空值；
 *  - 保留读取代码只会增加权限面和“系统限制”误导。
 *
 * 机器码由稳定的 Build 字段 + ANDROID_ID + 首次启动生成的随机设备 UUID 计算。
 * 设备 UUID 由 [DeviceUuidStore] 用 Android Keystore 加密保存，是整个指纹里唯一保证
 * “一机一份”的部分；Build 型号字段只能区分机型，不能区分同一批次的单台设备。
 */
object LicenseDevice {

    const val ALG = "a666-machine-v3"
    private const val SALT = "a666-oa-2026-local-machine"
    private const val MACHINE_SALT = "a666-machine-v3"
    private const val DEVICE_SALT = "a666-device-v3"

    /** 参与机器码计算的字段，顺序固定；生成端必须使用同一顺序。 */
    val MACHINE_KEYS = listOf(
        "manufacturer", "brand", "model", "device", "product", "board", "hardware",
        "androidId", "deviceUuid"
    )

    /** 设备档案全部字段，顺序固定；生成端按这个顺序重算 deviceHash。 */
    val DEVICE_KEYS = listOf(
        "manufacturer", "brand", "model", "device", "product", "board", "hardware",
        "buildId", "display", "fingerprint", "bootloader", "buildType", "tags", "host",
        "user", "radio", "abis", "androidId", "deviceUuid", "sdk", "release",
        "securityPatch", "incremental", "baseOs", "codename", "screen"
    )

    data class Profile(
        val values: Map<String, String>,
        val unavailable: List<String>
    ) {
        fun machineInputsJson(): String {
            val o = JSONObject()
            MACHINE_KEYS.forEach { o.put(it, values[it].orEmpty()) }
            return o.toString()
        }

        fun deviceJson(): String {
            val o = JSONObject()
            DEVICE_KEYS.forEach { o.put(it, values[it].orEmpty()) }
            o.put("unavailable", JSONArray(unavailable))
            return o.toString()
        }

        /** 直接按内存字段计算，不再 JSON 序列化 → 反序列化绕一圈。 */
        fun machine(): String = machineDigest { key -> values[key].orEmpty() }

        fun deviceHash(): String = deviceDigest { key -> values[key].orEmpty() }
    }

    @Suppress("DEPRECATION")
    fun collect(ctx: Context): Profile {
        val screen = runCatching {
            val dm = ctx.resources.displayMetrics
            "${dm.widthPixels}x${dm.heightPixels}@${dm.densityDpi}"
        }.getOrDefault("")

        val raw = linkedMapOf(
            "manufacturer" to Build.MANUFACTURER,
            "brand" to Build.BRAND,
            "model" to Build.MODEL,
            "device" to Build.DEVICE,
            "product" to Build.PRODUCT,
            "board" to Build.BOARD,
            "hardware" to Build.HARDWARE,
            "buildId" to Build.ID,
            "display" to Build.DISPLAY,
            "fingerprint" to Build.FINGERPRINT,
            "bootloader" to Build.BOOTLOADER,
            "buildType" to Build.TYPE,
            "tags" to Build.TAGS,
            "host" to Build.HOST,
            "user" to Build.USER,
            "radio" to Build.RADIO,
            "abis" to Build.SUPPORTED_ABIS.joinToString(","),
            "androidId" to androidId(ctx),
            "deviceUuid" to DeviceUuidStore.get(ctx),
            "sdk" to Build.VERSION.SDK_INT.toString(),
            "release" to Build.VERSION.RELEASE,
            "securityPatch" to Build.VERSION.SECURITY_PATCH,
            "incremental" to Build.VERSION.INCREMENTAL,
            "baseOs" to Build.VERSION.BASE_OS,
            "codename" to Build.VERSION.CODENAME,
            "screen" to screen
        )

        val normalized = raw.mapValues { (_, v) -> v.orEmpty().trim() }
        val unavailable = normalized.filterValues { it.isBlank() }.keys.toList()
        return Profile(normalized, unavailable)
    }

    private fun machineDigest(read: (String) -> String): String {
        val canonical = machineCanonical(read)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((SALT + canonical).toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02X".format(it) }.take(16)
        return hex.chunked(4).joinToString("-")
    }

    private fun deviceDigest(read: (String) -> String): String =
        MessageDigest.getInstance("SHA-256")
            .digest((DEVICE_SALT + deviceCanonical(read)).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it) }

    /** 机器码明文规范化函数，Key 生成端 `MachineCode` 使用同一份拼法。 */
    private fun machineCanonical(read: (String) -> String): String = buildString {
        append(MACHINE_SALT).append('\n')
        MACHINE_KEYS.forEach { append(it).append('=').append(read(it)).append('\n') }
    }

    /** 设备档案规范化函数，Key 生成端 `MachineCode` 使用同一份拼法。 */
    private fun deviceCanonical(read: (String) -> String): String = buildString {
        append(DEVICE_SALT).append('\n')
        DEVICE_KEYS.forEach { append(it).append('=').append(read(it)).append('\n') }
    }

    @SuppressLint("HardwareIds")
    private fun androidId(ctx: Context): String =
        runCatching {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()
}
