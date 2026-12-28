package com.example.a666.oa

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class OaHolidayTest {

    @Test
    fun holidays2027() {
        assertTrue(OaHoliday.isHoliday(LocalDate.of(2027, 1, 1)))
        assertTrue(OaHoliday.isHoliday(LocalDate.of(2027, 2, 8)))
        assertTrue(OaHoliday.isHoliday(LocalDate.of(2027, 10, 7)))
        assertFalse(OaHoliday.isHoliday(LocalDate.of(2027, 1, 4)))
    }

    @Test
    fun makeupWorkdays2027() {
        assertTrue(OaHoliday.isMakeupWorkday(LocalDate.of(2027, 1, 31)))
        assertTrue(OaHoliday.isWorkday(LocalDate.of(2027, 2, 14)))
        assertTrue(OaHoliday.isWorkday(LocalDate.of(2027, 5, 8)))
        assertFalse(OaHoliday.isWorkday(LocalDate.of(2027, 1, 1)))
        assertFalse(OaHoliday.isWorkday(LocalDate.of(2027, 1, 2)))
        assertFalse(OaHoliday.isWorkday(LocalDate.of(2027, 1, 9))) // 普通周六
    }

    @Test
    fun holidays2026() {
        assertTrue(OaHoliday.isHoliday(LocalDate.of(2026, 2, 15)))
        assertTrue(OaHoliday.isHoliday(LocalDate.of(2026, 2, 23)))
        assertTrue(OaHoliday.isWorkday(LocalDate.of(2026, 1, 4)))
        assertFalse(OaHoliday.isWorkday(LocalDate.of(2026, 10, 1)))
        assertTrue(OaHoliday.isWorkday(LocalDate.of(2026, 10, 10)))
    }

    @Test
    fun templateSkipsHolidayAndFollowsMakeup() {
        val t = OaOutingTemplate(slot = 1)
        assertFalse(t.on(LocalDate.of(2027, 1, 1)))  // 元旦周五 → 跳过
        assertTrue(t.on(LocalDate.of(2027, 1, 4)))   // 普通周一
        assertTrue(t.on(LocalDate.of(2027, 1, 31)))  // 周日补班 → 执行
        assertFalse(t.on(LocalDate.of(2027, 1, 30))) // 普通周六 → 跳过
        val monOnly = OaOutingTemplate(slot = 1, weekdays = 0b00001)
        assertTrue(monOnly.on(LocalDate.of(2027, 1, 31)))  // 调休补班日按工作日执行
        assertFalse(monOnly.on(LocalDate.of(2027, 1, 5)))  // 周二未勾选
    }
}