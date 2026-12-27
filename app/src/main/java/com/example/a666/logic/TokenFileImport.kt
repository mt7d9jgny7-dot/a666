package com.example.a666.logic

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.example.a666.data.TokenVaultStore
import com.example.a666.data.entity.TokenEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.ZipFile

/**
 * 「从抓包文件导入 Token」（开发者及以上级别）。
 *
 * 抓包产物格式各家不同（Charles / Fiddler 的 `.har`、HttpCanary 的 `.hcy`（zip）、
 * 脚本自己吐的 `.txt` / `.log` / `.json`），所以这里不做严格结构解析：
 * 一律当成「文本里找 32 位十六进制」——整份文件（zip 则逐条目）扫一遍，
 * 命中即候选，库里去重由 [TokenVaultStore] 负责。
 * 候选在界面上先预览，用户确认后才落库，避免把某些 32 位 MD5 之类误收进来。
 *
 * 时间：抓包文件里通常带 `startedDateTime` / `"time"` 之类的时间戳，
 * 取文件里最新的一条 ISO 时间当签发时间（[Parsed.signTime]），
 * 找不到才退回文件修改时间。
 */
object TokenFileImport {

    /** 写进 token_vault.source 的来源标签（历史数据里没有这个值，不影响列表渲染） */
    const val SOURCE_FILE = "在线查询 · 抓包文件"

    /** 认得出的抓包/日志扩展名。带 `.` 前缀，比对时统一小写 */
    private val EXTENSIONS = setOf(
        ".har", ".json", ".txt", ".log", ".hcy", ".zip", ".saz", ".cap"
    )

    /** 分享方给的 MIME 也可能直接是这几种（微信 / QQ 常常只给 application/octet-stream） */
    private val MIME_TYPES = setOf(
        "application/json",
        "text/plain",
        "application/har+json",
        "application/zip",
        "application/x-zip-compressed"
    )

    private const val MAX_FILE_BYTES = 64L * 1024 * 1024      // 超过 64MB 不读：抓包文件一般远小于这个
    private const val MAX_TEXT_BYTES = 40L * 1024 * 1024      // 扫描的文本总量上限
    private const val MAX_ENTRY_BYTES = 16L * 1024 * 1024     // zip 单条目上限
    private const val MAX_TOKENS = 512                        // 一次最多收这么多条，防误命中刷爆

    /** 32 位十六进制：前后不能再接十六进制字符，避免从 40 位 sha1 里截出半段 */
    private val HEX32 = Regex("(?<![0-9A-Fa-f])[0-9A-Fa-f]{32}(?![0-9A-Fa-f])")
    private val ISO_TIME = Regex("(20\\d{2}-[01]\\d-[0-3]\\d[T ][0-2]\\d:[0-5]\\d:[0-5]\\d)")

    data class Parsed(
        /** 文件名（展示用） */
        val name: String,
        /** 去重后的 32 位大写 token */
        val tokens: List<String>,
        /** 去重前的命中条数，用来说明「文件里另有一批重复」 */
        val rawCount: Int,
        /** 推断出的签发时间 */
        val signTime: Long,
        /** 签发时间的来源说明（「抓包文件时间」/「文件修改时间」/「读取时间」） */
        val timeSource: String,
        /** 识别到的形态（「HAR / 文本抓包」/「压缩包内文本」） */
        val format: String
    ) {
        val uniqueCount: Int get() = tokens.size
        val dupInFile: Int get() = (rawCount - tokens.size).coerceAtLeast(0)
    }

    data class Outcome(val added: Int, val duplicate: Int, val failed: Int)

    /**
     * 分享 / 「用其他应用打开」进来的是不是抓包文件。
     * 先认扩展名，再认 MIME；两者都不中就当不是（当作 `.key` 那条路处理）。
     */
    fun isTokenFile(ctx: Context, intent: Intent?): Boolean {
        val uri = incomingUri(intent) ?: return false
        val mime = runCatching {
            (intent?.type ?: ctx.contentResolver.getType(uri))
                ?.substringBefore(';')?.trim()?.lowercase()
        }.getOrNull()
        val name = (displayName(ctx, uri) ?: uri.lastPathSegment).orEmpty().lowercase()
        val byExt = EXTENSIONS.any { name.endsWith(it) }
        if (byExt) return true
        // 文件名认不出时才看类型：text/plain、application/json 这类几乎都是日志/抓包
        return mime != null && mime in MIME_TYPES
    }

    fun incomingUri(intent: Intent?): Uri? {
        if (intent == null) return null
        val action = intent.action
        if (action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            val stream = intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
            if (stream != null) return stream
            // 少数管理器（以及 adb am --eu 这类调试注入）只把 Uri 放在 clipData 或 data 上
            return intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri ?: intent.data
        }
        if (action == Intent.ACTION_VIEW) return intent.data
        if (action == Intent.ACTION_SEND_MULTIPLE) {
            @Suppress("DEPRECATION")
            val list = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            return list?.firstOrNull()
        }
        return null
    }

    fun displayNameOrNull(ctx: Context, uri: Uri): String? = displayName(ctx, uri)

    private fun displayName(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && c.columnCount > 0) c.getString(0) else null
        }
    }.getOrNull()

    /**
     * 文件选择器 / 分享给的临时读权限随时会失效：收到即拷一份到缓存再解析。
     * 名字里保留原名后缀，界面上能看出这是 `.har` 还是 `.hcy`。
     */
    suspend fun copyToCache(ctx: Context, uri: Uri, displayName: String?): File =
        withContext(Dispatchers.IO) {
            val raw = displayName?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: "capture.txt"
            val safe = raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").takeLast(48)
            val dst = File(ctx.cacheDir, "capture_${System.currentTimeMillis()}_$safe")
            val input = openSource(ctx, uri)
                ?: throw IllegalStateException("打不开这个文件（没有读取权限）")
            input.use { ins ->
                dst.outputStream().use { out -> ins.copyTo(out, 64 * 1024) }
            }
            if (dst.length() == 0L) throw IllegalStateException("这个文件是空的")
            if (dst.length() > MAX_FILE_BYTES) throw IllegalStateException("文件太大，超过 64MB，不适合当抓包文本读")
            dst
        }

    private fun openSource(ctx: Context, uri: Uri): java.io.InputStream? {
        if (uri.scheme == "file") {
            uri.path?.let { p -> File(p).takeIf { it.canRead() }?.let { return it.inputStream() } }
        }
        uri.path?.let { p -> File(p).takeIf { it.canRead() }?.let { return it.inputStream() } }
        return runCatching { ctx.contentResolver.openInputStream(uri) }.getOrNull()
    }

    /** 分享进来的文件走这里：拷到缓存后直接解析 */
    suspend fun parse(ctx: Context, uri: Uri, displayName: String?): Parsed {
        val file = copyToCache(ctx, uri, displayName)
        return parseFile(file, displayName ?: file.name)
    }

    fun parseFile(file: File, displayName: String): Parsed = runCatching {
        if (isZip(file)) parseZip(file, displayName) else parsePlain(file, displayName)
    }.getOrElse { e ->
        throw IllegalStateException(e.message ?: "这个文件读不出来")
    }

    private fun isZip(file: File): Boolean = runCatching {
        file.inputStream().use { ins ->
            val head = ByteArray(4)
            if (ins.read(head) < 4) return@use false
            head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
                head[2] == 0x03.toByte() && head[3] == 0x04.toByte()
        }
    }.getOrDefault(false)

    private fun parsePlain(file: File, displayName: String): Parsed {
        val text = file.readText(Charsets.UTF_8)
        val hits = HEX32.findAll(text).map { it.value }.toList()
        val format = when {
            displayName.lowercase().endsWith(".har") -> "HAR 抓包"
            text.trimStart().startsWith("{") || text.trimStart().startsWith("[") -> "JSON 抓包"
            else -> "文本日志"
        }
        return build(displayName, hits, text, format, file.lastModified())
    }

    private fun parseZip(file: File, displayName: String): Parsed {
        val hits = ArrayList<String>(64)
        val times = ArrayList<Long>(16)
        var scanned = 0L
        var anyText = false
        ZipFile(file).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (e.isDirectory || e.size > MAX_ENTRY_BYTES) continue
                if (scanned > MAX_TEXT_BYTES) break
                // 二进制条目（图片、证书）读成 String 也可能碰上随机 32 位 hex，只看文本类扩展名
                val lower = e.name.lowercase()
                val textLike = TEXT_LIKE.any { lower.endsWith(it) }
                if (!textLike) continue
                val body = runCatching {
                    zip.getInputStream(e).use { it.readBytes() }
                }.getOrNull() ?: continue
                if (body.isEmpty()) continue
                anyText = true
                scanned += body.size.toLong()
                val text = String(body, Charsets.UTF_8)
                HEX32.findAll(text).forEach { hits.add(it.value) }
                ISO_TIME.findAll(text).forEach { m ->
                    parseTime(m.groupValues[1])?.let { times.add(it) }
                }
            }
        }
        if (!anyText) throw IllegalStateException("压缩包里没有可读的文本条目")
        val newest = times.maxOrNull() ?: file.lastModified()
        val timeSource = if (times.isNotEmpty()) "抓包文件时间" else "文件修改时间"
        return build(displayName, hits, null, "压缩包内文本", newest, timeSource)
    }

    private val TEXT_LIKE = listOf(
        ".txt", ".log", ".json", ".har", ".xml", ".csv", ".html", ".htm",
        ".body", ".req", ".res", ".hcy"
    )

    /** 文本型文件没走 zip：ISO 时间在正文里扫一遍 */
    private fun build(
        displayName: String,
        hits: List<String>,
        text: String?,
        format: String,
        fallbackTime: Long,
        fallbackSource: String = "文件修改时间"
    ): Parsed {
        val unique = LinkedHashSet<String>(hits.size + 8)
        for (h in hits) {
            if (unique.size >= MAX_TOKENS) break
            unique.add(h.uppercase(Locale.US))
        }
        var signTime = fallbackTime
        var timeSource = fallbackSource
        if (text != null) {
            val newest = ISO_TIME.findAll(text).mapNotNull { parseTime(it.groupValues[1]) }.maxOrNull()
            if (newest != null) {
                signTime = newest
                timeSource = "抓包文件时间"
            }
        }
        if (signTime <= 0L || signTime > System.currentTimeMillis() + 60_000L) {
            signTime = System.currentTimeMillis()
            timeSource = "读取时间"
        }
        return Parsed(
            name = displayName,
            tokens = unique.toList(),
            rawCount = hits.size,
            signTime = signTime,
            timeSource = timeSource,
            format = format
        )
    }

    private fun parseTime(raw: String): Long? = runCatching {
        val normalized = raw.replace('T', ' ').let {
            if (it.firstOrNull() == ' ') it.trimStart() else it
        }
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        fmt.isLenient = false
        fmt.parse(normalized)?.time
    }.getOrNull()

    /**
     * 全部落库：先取一次明文索引（[TokenVaultStore.plainIndex]），
     * 之后每条只比内存集合，不再逐条全表解密。
     * 抓包导入不逐条验活（条数可能很多、接口也可能被刷），落库后统一标「未检测」，
     * 由列表里的「检测」或「巡检」再探。
     */
    suspend fun importAll(ctx: Context, parsed: Parsed): Outcome = withContext(Dispatchers.IO) {
        // plainIndex 的 keySet 是 HashMap 的只读视图，add 会抛 UnsupportedOperationException：
        // 必须拷成可写的集合再传给 add 去「边加边判重」
        val known = TokenVaultStore.plainIndex(ctx).keys.toMutableSet()
        var added = 0
        var dup = 0
        var failed = 0
        for (token in parsed.tokens) {
            when (TokenVaultStore.add(
                context = ctx,
                token = token,
                signTime = parsed.signTime,
                timeSource = parsed.timeSource,
                source = SOURCE_FILE,
                note = "",
                aliveStatus = TokenEntity.ALIVE_UNKNOWN,
                known = known
            )) {
                is TokenVaultStore.AddResult.Added -> added++
                TokenVaultStore.AddResult.Duplicate -> dup++
                TokenVaultStore.AddResult.EncryptFailed -> failed++
            }
        }
        Outcome(added = added, duplicate = dup, failed = failed)
    }

    /** 列表里的「前 4 + 后 4」掩码，预览用（不落库、不打印完整明文） */
    fun mask(token: String): String =
        if (token.length <= 8) token else token.take(4) + "*".repeat(8) + token.takeLast(4)
}

/**
 * 分享进来的抓包文件先在这里排队：Activity 收到就拷到缓存并放进队列，
 * 界面可能还没挂上（甚至还没解锁），等抓包导入页组合出来再取走。
 * 取一次即清，避免重复解析。
 */
object TokenFileInbox {

    data class Ready(val file: File, val name: String)

    private val flow = MutableStateFlow<Ready?>(null)

    val pending = flow.asStateFlow()

    fun offer(file: File, name: String) {
        flow.value = Ready(file, name)
    }

    fun peek(): Ready? = flow.value

    fun take(): Ready? {
        val v = flow.value
        if (v != null) flow.value = null
        return v
    }
}
