package com.example.a666.oa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** 「今日计划」卡最下方「明日填报计划」的判定与文案单测。 */
class OaOutingTomorrowTest {

    // 默认模板 reason 为空 → active=false；这里给一个已启用的模板（早 06:10–06:30 / 晚 17:50–18:00 两段）
    private val tpl = OaOutingTemplate(
        slot = 1,
        reason = "处理用户反映问题",
        fill1Start = "06:10", fill1End = "06:30", out1Start = "06:30", out1End = "22:30",
        out2Enabled = true,
        fill2Start = "17:50", fill2End = "18:00", out2Start = "18:00", out2End = "22:30"
    )

    @Test
    fun holidayShowsNoPlan() {
        val date = LocalDate.of(2027, 1, 1) // 元旦（周五）
        assertEquals("法定节假日", OaOutingTomorrow.skipReason(tpl, date))
        assertEquals(
            "明日填报计划（2027-01-01 周五）：无 · 法定节假日",
            OaOutingTomorrow.line(tpl, date, enabled = true, planned = emptyList())
        )
    }

    @Test
    fun workdayShowsPeriodsAndPlannedTimes() {
        val date = LocalDate.of(2027, 1, 4) // 普通周一
        assertNull(OaOutingTomorrow.skipReason(tpl, date))
        val planned = tpl.periods().map { p ->
            val h = p.fillStart.substring(0, 2).toInt()
            p to OaTime.at(date, h, 22)
        }
        assertEquals(
            "明日填报计划（2027-01-04 周一）：有 · 第1段 06:10–06:30 · 预计 06:22:00 · 第2段 17:50–18:00 · 预计 17:22:00",
            OaOutingTomorrow.line(tpl, date, enabled = true, planned = planned)
        )
    }

    @Test
    fun disabledShowsSwitchOff() {
        assertEquals(
            "明日填报计划（2027-01-04 周一）：无 · 自动报外出单未开启",
            OaOutingTomorrow.line(tpl, LocalDate.of(2027, 1, 4), enabled = false, planned = emptyList())
        )
    }

    @Test
    fun inactiveTemplateShowsNotEnabled() {
        val inactive = tpl.copy(reason = "")
        assertEquals("当前模板未启用", OaOutingTomorrow.skipReason(inactive, LocalDate.of(2027, 1, 4)))
    }

    @Test
    fun saturdayShowsWeekend() {
        val date = LocalDate.of(2027, 1, 9) // 普通周六
        assertEquals("周末", OaOutingTomorrow.skipReason(tpl, date))
    }

    @Test
    fun uncheckedWeekdayShowsWeekdayName() {
        val monOnly = tpl.copy(weekdays = 0b00001)
        assertEquals("模板未勾选周二", OaOutingTomorrow.skipReason(monOnly, LocalDate.of(2027, 1, 12)))
    }

    @Test
    fun makeupWorkdayRunsEvenOnSunday() {
        val date = LocalDate.of(2027, 1, 31) // 周日补班
        assertNull(OaOutingTomorrow.skipReason(tpl, date))
        assertNull(OaOutingTomorrow.skipReason(tpl.copy(weekdays = 0b00001), date))
    }
}
