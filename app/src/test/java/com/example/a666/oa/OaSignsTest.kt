package com.example.a666.oa

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class OaSignsTest {

    private val day = LocalDate.of(2026, 12, 28)

    @Test
    fun hardBoundCountsPunchesOutsideCustomWindow() {
        // 上午上班：硬边界 06:00–08:29，自定义 07:10–07:20。
        // 06:50:12 的考勤机/考勤服务器打卡（任意方式）在硬边界内，必须命中并跳过本次。
        val hard = OA_WINDOW_BOUNDS[0]
        val custom = OaWindow(0, "上午上班", 7, 10, 7, 20)
        val times = listOf(
            LocalTime.of(6, 50, 12),
            LocalTime.of(7, 11, 25),
            LocalTime.of(5, 59, 59),
            LocalTime.of(8, 29, 0),
            LocalTime.of(9, 0, 32)
        )
        // 只看自定义窗口会漏掉 06:50:12，只能看到落在窗口内的 07:11:25
        assertEquals(
            listOf("07:11:25"),
            OaSigns.hitsInWindow(times, day, OaTime.start(day, custom), OaTime.end(day, custom))
        )
        assertEquals(
            listOf("06:50:12", "07:11:25", "08:29:00"),
            OaSigns.hitsInWindow(times, day, OaTime.start(day, hard), OaTime.end(day, hard))
        )
    }

    @Test
    fun hardBoundSlotsAreIndependent() {
        val times = listOf(
            LocalTime.of(7, 58, 16),   // 上午上班边界内
            LocalTime.of(9, 0, 32),    // 不在任何时段硬边界
            LocalTime.of(12, 5, 44),   // 上午下班边界内
            LocalTime.of(13, 9, 0),    // 下午上班边界内
            LocalTime.of(21, 0, 0)     // 下午下班边界内
        )
        val expected = listOf(
            listOf("07:58:16"),
            listOf("12:05:44"),
            listOf("13:09:00"),
            listOf("21:00:00")
        )
        OA_WINDOW_BOUNDS.forEachIndexed { i, b ->
            assertEquals(
                expected[i],
                OaSigns.hitsInWindow(times, day, OaTime.start(day, b), OaTime.end(day, b))
            )
        }
    }
}