package com.example.a666.update

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile

/**
 * 在线更新：从公开的发布仓库（只放 APK，不放源码）读取 GitHub Releases。
 *
 * 设计要点：
 *  - 两条产品线共用一个仓库，用 tag 前缀区分：[TAG_PREFIX] 对应本客户端（`a666-v1.8.14`），
 *    生成端用 `keygen-v1.3.7`；互相不会把对方的包当成自己的新版本。
 *  - 只认正式发布（跳过 draft / prerelease），按 tag 里的版本号取最大值，不依赖发布时间。
 *  - 全程匿名访问：仓库公开，API 与 asset 下载都不需要 token，APK 里没有任何凭证。
 *  - 固件升级只需要「下载 + 交给系统安装器」，不做静默安装（系统不允许，也没有必要）。
 *  - 直连 GitHub 慢或被掐断时，自动改用国内加速镜像；下载完必须核对字节数与 ZIP 完整性，
 *    否则半截包交给安装器就会报「安装包已损坏」。
 */
object Updater {

    const val OWNER = "mt7d9jgny7-dot"
    const val REPO = "a666"

    /** 本客户端的 tag 前缀：`a666-v<versionName>` */
    const val TAG_PREFIX = "a666-v"

    private const val API = "https://api.github.com/repos/$OWNER/$REPO/releases?per_page=30"
    private const val UA = "a666-updater/1.0"

    /**
     * 国内加速镜像：把完整的 `https://github.com/...` 地址拼在镜像域名后面即可。
     * 只用公用的 GitHub 反向代理，不引入任何私有服务或凭证。
     * 顺序就是优先顺序（2026-12-24 实测：三条都能下到包、也能取到 Releases 接口，
     * 而本机直连 GitHub 下载完全不通），直连放最后兜底。
     */
    val MIRRORS = listOf(
        "https://gh-proxy.com/",
        "https://hk.gh-proxy.com/",
        "https://ghproxy.net/"
    )

    /** 一条可用发布：版本号来自 tag，APK 取该 release 下第一个 .apk 附件 */
    data class Rel(
        val tag: String,
        val version: String,
        val notes: String,
        val apkUrl: String,
        val apkName: String,
        val size: Long
    )

    class FetchException(message: String) : Exception(message)

    /**
     * 读取最新发布。网络/接口异常抛 [FetchException]；仓库里没有匹配 tag 的发布返回 null。
     * 接口请求同样先走国内镜像，被墙/超时时再直连。
     */
    fun fetchLatest(): Rel? {
        var last: Exception? = null
        var lastLabel = "GitHub 直连"
        for ((url, label) in apiSources()) {
            try {
                return fetchFrom(url)
            } catch (e: Exception) {
                last = e
                lastLabel = label
            }
        }
        throw FetchException("$lastLabel 取发布信息失败：${last?.message ?: "网络不可达"}")
    }

    /** 接口地址顺序：国内镜像在前，GitHub 直连最后 */
    private fun apiSources(): List<Pair<String, String>> {
        val list = MIRRORS.mapIndexed { i, m -> (m + API) to "国内镜像 ${i + 1}" }.toMutableList()
        list += API to "GitHub 直连"
        return list
    }

    private fun fetchFrom(url: String): Rel? {
        val isMirror = !url.startsWith("https://api.github.com/")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            // 镜像可能不通，超时给短一点；直连多等一会儿
            connectTimeout = if (isMirror) 6000 else 8000
            readTimeout = if (isMirror) 12000 else 15000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", UA)
        }
        try {
            val code = conn.responseCode
            if (code != 200) throw FetchException("GitHub 返回 HTTP $code（仓库不可达或无权限）")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            return pick(JSONArray(body))
        } finally {
            conn.disconnect()
        }
    }

    /** 从 Releases 列表里挑出 tag 前缀匹配、版本号最大的那一条 */
    private fun pick(arr: JSONArray): Rel? {
        var best: Rel? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optBoolean("draft") || o.optBoolean("prerelease")) continue
            val tag = o.optString("tag_name")
            if (!tag.startsWith(TAG_PREFIX)) continue
            val version = tag.removePrefix(TAG_PREFIX).trim()
            if (version.isEmpty()) continue
            val assets = o.optJSONArray("assets") ?: continue
            var apk: JSONObject? = null
            for (j in 0 until assets.length()) {
                val a = assets.optJSONObject(j) ?: continue
                if (a.optString("name").endsWith(".apk")) {
                    apk = a
                    break
                }
            }
            val asset = apk ?: continue
            val rel = Rel(
                tag = tag,
                version = version,
                notes = o.optString("body").trim(),
                apkUrl = asset.optString("browser_download_url"),
                apkName = asset.optString("name"),
                size = asset.optLong("size")
            )
            if (best == null || compare(rel.version, best.version) > 0) best = rel
        }
        return best
    }

    /** 逐段数字比较：1 表示 a 更新，-1 表示 a 更旧，0 相同 */
    fun compare(a: String, b: String): Int {
        val pa = a.split('.')
        val pb = b.split('.')
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrNull(i)?.trim()?.toIntOrNull() ?: 0
            val y = pb.getOrNull(i)?.trim()?.toIntOrNull() ?: 0
            if (x != y) return if (x > y) 1 else -1
        }
        return 0
    }

    fun isNewer(remote: String, local: String): Boolean = compare(remote, local) > 0

    /** 一个发布对应的下载地址顺序：先逐个国内镜像（快），全部失败再直连 GitHub 兜底 */
    fun sources(rel: Rel): List<Pair<String, String>> {
        val list = MIRRORS.mapIndexed { i, m -> (m + rel.apkUrl) to "国内镜像 ${i + 1}" }.toMutableList()
        list += rel.apkUrl to "GitHub 直连"
        return list
    }


    /**
     * 下载 APK 到 cacheDir/update。边下边回调百分比（0–100），失败或校验不通过抛异常并清理半截文件。
     *
     * 校验两道：
     *  1. 落盘字节数必须等于发布里记录的 size（或响应 Content-Length）；
     *  2. 文件必须是结构完整的 ZIP（APK 就是 ZIP），半截包会在这一步抛 ZipException。
     */
    fun download(ctx: Context, rel: Rel, onProgress: (Int, String) -> Unit): File {
        var last: Exception? = null
        for ((url, label) in sources(rel)) {
            try {
                return downloadOne(ctx, rel, url, label, onProgress)
            } catch (e: Exception) {
                last = e
                onProgress(0, label)
            }
        }
        throw FetchException(last?.message ?: "下载失败")
    }

    private fun downloadOne(
        ctx: Context,
        rel: Rel,
        url: String,
        label: String,
        onProgress: (Int, String) -> Unit
    ): File {
        require(url.startsWith("https://")) { "更新地址不是 https" }
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        val target = File(dir, "a666-${rel.version}.apk")
        if (target.exists() && target.length() > 0 && verify(target, rel.size)) return target
        target.delete()
        val tmp = File(dir, target.name + ".part")
        tmp.delete()

        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 20000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/octet-stream")
            setRequestProperty("User-Agent", UA)
        }
        try {
            val code = conn.responseCode
            if (code != 200) throw FetchException("$label 下载失败 HTTP $code")
            val expected = conn.contentLengthLong.takeIf { it > 0 } ?: rel.size
            var lastPct = -1
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(16 * 1024)
                    var read = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        read += n
                        if (expected > 0) {
                            val pct = ((read * 100) / expected).toInt().coerceIn(0, 100)
                            if (pct != lastPct) { lastPct = pct; onProgress(pct, label) }
                        }
                    }
                    out.flush()
                }
            }
            val written = tmp.length()
            if (expected > 0 && written != expected) {
                tmp.delete()
                throw FetchException("$label 只下到 $written / $expected 字节，连接被提前断开")
            }
            if (!verify(tmp, rel.size)) {
                tmp.delete()
                throw FetchException("$label 下载的安装包不完整（ZIP 结构损坏）")
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        } finally {
            conn.disconnect()
        }
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw FetchException("下载文件落盘失败")
        }
        return target
    }

    /** 完整性核对：字节数对得上 + 能当 ZIP 打开且里面有 AndroidManifest */
    fun verify(file: File, expected: Long): Boolean {
        if (!file.exists() || file.length() <= 0L) return false
        if (expected > 0 && file.length() != expected) return false
        return runCatching {
            ZipFile(file).use { zip ->
                zip.getEntry("AndroidManifest.xml") != null ||
                    zip.entries().asSequence().any { it.name == "AndroidManifest.xml" }
            }
        }.getOrDefault(false)
    }

}
