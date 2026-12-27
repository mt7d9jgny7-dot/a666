package com.example.a666.oa

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * 「播放静音音频」保活。
 *
 * 素材不再是打包进 APK 的 MP3：公开仓库的提交闸门只收源码/配置/文档/图片/脚本，
 * 音频二进制进不去；与其为一个 120 KB 的空音频开例外，不如运行时生成——
 * 30 秒、8 kHz、单声道、8 bit 全零 PCM 包成 WAV 写进 cacheDir，约 240 KB，占的是存储不是安装包。
 * 播放时音量设 0、不申请音频焦点（不会打断用户正在听的歌）、循环。
 * 作用是让进程多一个「正在播放音频」的身份，部分 ROM 因此降低回收概率；
 * 不保证有效，也不该常开——耗电与「后台播放音频」提示都是真实代价。
 */
object SilentAudioKeeper {

    private const val TAG = "a666:keepalive-audio"

    /** 循环时长：30 秒 */
    private const val LOOP_SECONDS = 30

    /** 采样率压到 8 kHz 单声道 8 bit：30 秒也只有 240 KB，且对「占住音频通道」这个目的完全够用 */
    private const val RATE = 8000

    private var player: MediaPlayer? = null

    val running: Boolean
        get() = runCatching { player?.isPlaying == true }.getOrDefault(false)

    fun start(ctx: Context): Boolean {
        if (running) return true
        return runCatching {
            stop()
            val file = ensureFile(ctx) ?: return false
            val mp = MediaPlayer()
            mp.setDataSource(file.absolutePath)
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.isLooping = true
            mp.setVolume(0f, 0f)
            mp.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "播放出错 what=$what extra=$extra")
                true
            }
            mp.prepare()
            mp.start()
            player = mp
            true
        }.getOrElse {
            Log.w(TAG, "启动失败：${it.message}")
            stop()
            false
        }
    }

    fun stop() {
        runCatching { player?.let { if (it.isPlaying) it.stop(); it.release() } }
        player = null
    }

    /**
     * 生成 / 复用静音 WAV。
     *
     * 只在长度对不上时重写（升级、清缓存后第一次开开关才写一次），之后每次开关都是直接读文件。
     */
    private fun ensureFile(ctx: Context): File? = runCatching {
        val dir = File(ctx.cacheDir, "keepalive").apply { mkdirs() }
        val f = File(dir, "silent_loop.wav")
        val dataSize = LOOP_SECONDS * RATE
        val expect = 44L + dataSize
        if (f.exists() && f.length() == expect) return f

        val header = ByteArray(44)
        fun putAscii(off: Int, s: String) = s.toByteArray(Charsets.US_ASCII).copyInto(header, off)
        fun putInt(off: Int, v: Int) {
            header[off] = (v and 0xFF).toByte()
            header[off + 1] = ((v shr 8) and 0xFF).toByte()
            header[off + 2] = ((v shr 16) and 0xFF).toByte()
            header[off + 3] = ((v shr 24) and 0xFF).toByte()
        }
        fun putShort(off: Int, v: Int) {
            header[off] = (v and 0xFF).toByte()
            header[off + 1] = ((v shr 8) and 0xFF).toByte()
        }

        putAscii(0, "RIFF"); putInt(4, 36 + dataSize); putAscii(8, "WAVE")
        putAscii(12, "fmt "); putInt(16, 16)
        putShort(20, 1)          // PCM
        putShort(22, 1)          // 单声道
        putInt(24, RATE)         // 采样率
        putInt(28, RATE)         // 字节率 = 采样率 × 1ch × 1byte
        putShort(32, 1)          // 块对齐
        putShort(34, 8)          // 8 bit
        putAscii(36, "data"); putInt(40, dataSize)

        FileOutputStream(f).use { out ->
            out.write(header)
            // 全零即静音：分块写，别一次性 new 240 KB
            val zero = ByteArray(8192)
            var left = dataSize
            while (left > 0) {
                val n = minOf(left, zero.size)
                out.write(zero, 0, n)
                left -= n
            }
            out.flush()
        }
        f
    }.getOrElse {
        Log.w(TAG, "生成静音文件失败：${it.message}")
        null
    }
}
