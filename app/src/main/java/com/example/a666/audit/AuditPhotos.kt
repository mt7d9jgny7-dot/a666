package com.example.a666.audit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import com.example.a666.ui.helper.WatermarkRenderer
import java.io.File

/**
 * 稽查取证图的落地与清理。**照片不保留本地**是硬约束：
 *
 *  - 图像只落在应用私有目录 `filesDir/audit_tmp/`；
 *  - 提交成功（含回查取号）立刻整组删除；失败只在重试窗口内保留，重试 3 次后同样删除；
 *  - 不写 MediaStore / Pictures，相册与文件管理器里看不到；
 *  - 每次进页面前清掉 24 小时以上的残留（防崩溃/杀进程留下的孤儿图）。
 */
object AuditPhotos {

    private const val DIR_NAME = "audit_tmp"
    private const val MAX_TOTAL_BYTES = 30L * 1024 * 1024
    private const val MAX_AGE_MS = 24L * 3600 * 1000

    fun dir(ctx: Context): File =
        File(ctx.filesDir, DIR_NAME).apply { if (!isDirectory) mkdirs() }

    /** 相机原始输出目标（FileProvider 已暴露 audit_tmp，系统相机可直接写） */
    fun rawPath(ctx: Context, cardNo: String, ts: Long): File =
        File(dir(ctx), "raw_${safe(cardNo)}_$ts.jpg")

    /** 加完水印后的成片 */
    fun sealedPath(ctx: Context, cardNo: String, ts: Long, index: Int): File =
        File(dir(ctx), "${safe(cardNo)}_${ts}_$index.jpg")

    /**
     * 读原图 → 长边缩到 1920 → 画水印 → 存成片 → 删原图。
     * 返回成片文件；解码失败抛 [IllegalStateException]（调用方转成提示）。
     */
    fun seal(ctx: Context, raw: File, cardNo: String, ts: Long, index: Int, stamp: WatermarkRenderer.Stamp): File {
        val src = decodeScaled(raw, 1920) ?: run {
            raw.delete()
            throw IllegalStateException("照片解码失败，请重拍")
        }
        val out = runCatching { WatermarkRenderer.stamp(src, stamp) }.getOrElse {
            src.recycle()
            raw.delete()
            throw it
        }
        val target = sealedPath(ctx, cardNo, ts, index)
        target.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        // EXIF 时间/坐标：让图本身也带一份，方便任何看图工具直接读
        runCatching {
            ExifInterface(target.absolutePath).apply {
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, WatermarkRenderer.exifTime(ts))
                setAttribute(ExifInterface.TAG_MAKE, "a666")
                setAttribute(ExifInterface.TAG_MODEL, "audit")
                if (stamp.lat != 0.0 || stamp.lon != 0.0) {
                    setAttribute(ExifInterface.TAG_GPS_LATITUDE, WatermarkRenderer.gpsRational(stamp.lat, true))
                    setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, if (stamp.lat >= 0) "N" else "S")
                    setAttribute(ExifInterface.TAG_GPS_LONGITUDE, WatermarkRenderer.gpsRational(stamp.lon, false))
                    setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, if (stamp.lon >= 0) "E" else "W")
                }
                saveAttributes()
            }
        }
        src.recycle()
        out.recycle()
        raw.delete()
        return target
    }

    fun decodeScaled(file: File, maxLongEdge: Int): Bitmap? {
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val longEdge = maxOf(bounds.outWidth, bounds.outHeight)
        if (longEdge <= 0) return null
        var sample = 1
        while (longEdge / (sample * 2) >= maxLongEdge) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    fun delete(paths: List<String>) {
        paths.forEach { p -> runCatching { File(p).takeIf { it.isFile }?.delete() } }
    }

    /** 24 小时以上或总量超 30MB 的残留一律清掉 */
    fun sweep(ctx: Context) {
        val files = dir(ctx).listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        val now = System.currentTimeMillis()
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (now - f.lastModified() > MAX_AGE_MS) {
                total -= f.length()
                f.delete()
            }
        }
        if (total <= MAX_TOTAL_BYTES) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_TOTAL_BYTES) break
            if (f.isFile) {
                total -= f.length()
                f.delete()
            }
        }
    }

    private fun safe(cardNo: String): String =
        cardNo.filter { it.isLetterOrDigit() }.ifBlank { "x" }
}
