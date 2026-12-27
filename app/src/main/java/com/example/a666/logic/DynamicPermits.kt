package com.example.a666.logic

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 配额可动态调整的「并发名额」池（在线查询的「并发数」用）。
 *
 * 原来的做法：256 个 worker 每 30ms 轮询一次「在途数 >= 当前并发」，
 * 满负荷时每秒约 8500 次无意义唤醒 + 原子读，白白烧 CPU、还拖着日志刷新。
 * 这里改成挂起等待：拿不到名额就睡在 [wake] 上，零轮询。
 *
 * 1.9.39 重写：旧实现用「有界 Channel 装令牌」，`resize` 调小时只改上限、不清掉池里多余的
 * 空闲令牌，于是「32 → 调成 8 → 马上调回 32」会补出 24 个新令牌，池里实际有 56 个，
 * 并发可以冲到上限的两倍；`release` 在锁外 `trySend` 也和 `resize` 有同类竞态。
 *
 * 现在只有一个真相源：[lock] 保护的 [limit] / [inUse] 两个计数，[wake] 只负责「叫醒等的人」：
 *  - acquire：锁内判 `inUse < limit`，不够就挂在 [wake] 上，最多 200ms 醒一次复查（顺便看 [abort]）；
 *  - release：锁内 `inUse--`，然后叫醒一个等待者；
 *  - resize：锁内改 [limit]（调大调小都立刻是准确值），然后叫醒等待者。
 * 计数守恒由锁保证，不会出现「在途比配额多」；[wake] 是 CONFLATED 通道，丢信号也无害——
 * 等待者每 200ms 都会自己醒过来重新判一次条件，不像旧实现那样丢一个令牌就少一路。
 */
class DynamicPermits(initial: Int, maxLimit: Int = com.example.a666.dev.DevCfg.i("permits.max", 256).coerceIn(8, 512)) {

    private val cap = maxLimit.coerceAtLeast(1)
    private val lock = Any()

    /** 唤醒信号：CONFLATED 只留最新一次，仅用来结束等待，不代表名额本身 */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** 当前配额（在途 + 空闲的目标总数） */
    private var limit = initial.coerceIn(1, cap)

    /** 已发出未归还的名额数 */
    private var inUse = 0

    /** 当前在途请求数（排查「卡住不动」时用：在途很多但没有结果，就是网络/服务端慢） */
    val inFlight: Int
        get() = synchronized(lock) { inUse }

    /**
     * 拿一个名额；拿到返回 true，[abort] 为 true（暂停 / 停止）时返回 false。
     *
     * 正常等待是纯挂起，不消耗 CPU；200ms 只是为了让「暂停 / 停止」能及时收尾。
     */
    suspend fun acquire(abort: () -> Boolean): Boolean {
        while (true) {
            if (abort()) return false
            val got = synchronized(lock) {
                if (inUse < limit) {
                    inUse++
                    true
                } else false
            }
            if (got) {
                // 还有空余名额时顺手叫醒下一个等待者：CONFLATED 信号只留一个，
                // 不接力的话多路名额同时空出来时会有等待者一直睡到超时。
                val more = synchronized(lock) { inUse < limit }
                if (more) wake.trySend(Unit)
                return true
            }
            // 等 release / resize 叫醒；超时只是为了让 abort 能及时生效
            withTimeoutOrNull(200L) { wake.receive() }
        }
    }

    /** 归还名额；若当前在途数已超过新配额，多出来的名额不会被任何人拿到 */
    fun release() {
        val notify = synchronized(lock) {
            inUse = (inUse - 1).coerceAtLeast(0)
            inUse < limit
        }
        if (notify) wake.trySend(Unit)
    }

    /** 调整配额：调大 / 调小都立刻生效（只改上限，在途的请求跑完自然收敛到新配额） */
    fun resize(newLimit: Int) {
        synchronized(lock) {
            val target = newLimit.coerceIn(1, cap)
            if (target == limit) return
            limit = target
        }
        wake.trySend(Unit)
    }
}