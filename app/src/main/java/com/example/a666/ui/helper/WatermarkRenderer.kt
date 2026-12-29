package com.example.a666.ui.helper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 稽查取证水印（照参考图实测的版式，Canvas 自绘）。
 *
 * 版式：底部一张半透明深色圆角卡，左上角蓝色段写标题「稽查取证」，右上角白段时间，
 * 下面 5 行白字（带柔光投影）：
 *   1. 日期 + 时刻 + 星期
 *   2. 省市区街道·小区
 *   3. GPS 坐标（6 位小数）
 *   4. 备注：{楼 单元 房号}
 *   5. 认证行 + 8 位防伪码
 *
 * 所有尺寸按短边归一，任何分辨率的观感一致；信息行超宽先截断加「…」，不换行（保持 5 行结构）。
 */
object WatermarkRenderer {

    data class Stamp(
        val capturedAt: Long,
        /** 「省市区街道·小区」由调用方拼好 */
        val place: String,
        val lat: Double,
        val lon: Double,
        /** 卡片详细地址：`1# 1单元 11002` */
        val addrDetail: String,
        /** 8 位防伪码（[com.example.a666.audit.AuditCode] 产出） */
        val code: String = "",
        val title: String = "稽查取证"
    )

    private val BLUE = 0xFF19B3EF.toInt()
    private val TIME_TEXT = 0xFF131B2C.toInt()
    private val WHITE = Color.WHITE

    fun stamp(src: Bitmap, s: Stamp): Bitmap {
        val w = src.width
        val h = src.height
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)

        val base = minOf(w, h)
        val pad = base * 0.030f
        val txt = base * 0.030f
        val lineGap = txt * 1.45f
        val titleH = txt * 1.75f
        val cardLeft = pad
        val cardWidth = w - pad * 2
        val lineCount = 5
        val cardHeight = titleH + lineCount * lineGap + pad * 0.9f
        val cardTop = h - pad - cardHeight

        // 1) 底板：深色半透明圆角
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(115, 0, 0, 0) }
        val card = RectF(cardLeft, cardTop, cardLeft + cardWidth, cardTop + cardHeight)
        canvas.drawRoundRect(card, base * 0.018f, base * 0.018f, bg)

        // 2) 标题蓝段（只裁圆角卡的左上角，避免溢出）
        val titleText = s.title
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = WHITE
            textSize = txt * 1.12f
            typeface = Typeface.DEFAULT_BOLD
        }
        val titleW = titlePaint.measureText(titleText) + pad * 1.1f
        val blueRect = RectF(cardLeft, cardTop, cardLeft + titleW, cardTop + titleH)
        canvas.save()
        val clip = Path().apply {
            addRoundRect(card, base * 0.018f, base * 0.018f, Path.Direction.CW)
        }
        canvas.clipPath(clip)
        canvas.drawRect(blueRect, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BLUE })
        canvas.restore()

        // 标题文字（垂直居中：基线 = 段中心 - (ascent+descent)/2；ascent 是负值，取减号）
        val titleBaseline = cardTop + titleH / 2 - (titlePaint.descent() + titlePaint.ascent()) / 2
        canvas.drawText(titleText, cardLeft + pad * 0.55f, titleBaseline, titlePaint)

        // 3) 右上角白段时间（HH:mm）
        val timeText = SimpleDateFormat("HH:mm", Locale.US).format(Date(s.capturedAt))
        val timePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TIME_TEXT
            textSize = txt * 1.12f
            typeface = Typeface.DEFAULT_BOLD
        }
        val timeW = timePaint.measureText(timeText) + pad * 1.2f
        if (cardWidth - titleW > timeW) {
            val timeRect = RectF(cardLeft + cardWidth - timeW, cardTop, cardLeft + cardWidth, cardTop + titleH)
            canvas.drawRoundRect(timeRect, base * 0.018f, base * 0.018f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WHITE })
            val tb = cardTop + titleH / 2 - (timePaint.descent() + timePaint.ascent()) / 2
            canvas.drawText(timeText, timeRect.left + pad * 0.6f, tb, timePaint)
        }

        // 4) 五行信息
        val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = WHITE
            textSize = txt
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(txt * 0.45f, 0f, txt * 0.12f, Color.argb(140, 0, 0, 0))
        }
        val lines = listOf(
            SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.US).format(Date(s.capturedAt)) + " " + weekday(s.capturedAt),
            s.place.ifBlank { "定位不可用" },
            if (s.lat != 0.0 || s.lon != 0.0) gpsLine(s.lat, s.lon) else "定位不可用",
            "备注：" + s.addrDetail,
            "◉ 拍摄时间与定位由本机实时获取" + if (s.code.isNotBlank()) "  #${s.code}" else ""
        )
        val avail = cardWidth - pad * 1.1f
        lines.forEachIndexed { i, raw ->
            val text = TextUtils.ellipsize(raw, body, avail, TextUtils.TruncateAt.END).toString()
            val baseline = cardTop + titleH + lineGap * (i + 0.72f)
            canvas.drawText(text, cardLeft + pad * 0.55f, baseline, body)
        }

        // 5) 底边框一道细蓝线，收口更像参考图
        val spine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BLUE
            strokeWidth = base * 0.004f
        }
        canvas.drawLine(cardLeft, cardTop + cardHeight, cardLeft + cardWidth, cardTop + cardHeight, spine)
        return out
    }

    /** EXIF DateTimeOriginal 用的格式 */
    fun exifTime(ts: Long): String =
        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(ts))

    /** EXIF GPS 度分秒有理数字符串（`num/1,...`） */
    fun gpsRational(value: Double, latitude: Boolean): String {
        val abs = kotlin.math.abs(value)
        val deg = abs.toInt()
        val minFull = (abs - deg) * 60
        val min = minFull.toInt()
        val sec = ((minFull - min) * 60 * 10000).toInt()
        return "$deg/1,$min/1,$sec/10000"
    }

    private fun gpsLine(lat: Double, lon: Double): String {
        val ns = if (lat >= 0) "N" else "S"
        val ew = if (lon >= 0) "E" else "W"
        return String.format(Locale.US, "%.6f°%s,%.6f°%s", kotlin.math.abs(lat), ns, kotlin.math.abs(lon), ew)
    }

    private fun weekday(ts: Long): String {
        val names = arrayOf("星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六")
        val cal = java.util.Calendar.getInstance().apply { timeInMillis = ts }
        return names[cal.get(java.util.Calendar.DAY_OF_WEEK) - 1]
    }
}
