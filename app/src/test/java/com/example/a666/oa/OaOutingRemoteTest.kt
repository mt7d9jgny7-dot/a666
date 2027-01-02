package com.example.a666.oa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「今日是否已填报外出单」判定逻辑单测。
 * 样例取自 oa1.chlz（2026-12-28 11:35 OA M3 抓包）的 coll/sentAffairs 已发列表：
 *  - 12-28 06:40 提交的外出单位于首位，nodeName=新建（已提交、审批中）；
 *  - 12-25 / 12-24 等历史外出单；
 *  - 草稿 / 撤销单只在待发列表，不会出现在已发列表。
 */
class OaOutingRemoteTest {
    private val tpl = "1538488712467925854"

    private fun item(
        submitted: String,
        subject: String,
        templateId: String = tpl,
        node: String = "新建"
    ) = OaOutingRemote.SentItem(templateId, subject, submitted, node)

    private fun outing(day: String, submit: String, templateId: String = tpl) =
        item("$day $submit", "测试人-处理用户反映问题-$day 06:40-$day 22:40", templateId = templateId)

    @Test
    fun hitsTodaySubmittedPending() {
        val items = listOf(
            outing("2026-12-28", "06:40"),
            outing("2026-12-25", "07:24"),
            outing("2026-12-24", "07:17")
        )
        val r = OaOutingRemote.decide(items, "2026-12-28", tpl)
        assertEquals(true, r.reported)
        assertEquals("06:40", r.submittedAt)
        assertEquals("06:40–22:40", r.period)
        assertEquals("新建", r.nodeName)
        assertEquals("已提交（06:40 · 外出 06:40–22:40 · 节点：新建）", r.describe())
    }

    @Test
    fun hitsAnotherDay() {
        val items = listOf(
            item("2026-12-25 07:24", "测试人-处理用户反映问题-2026-12-25 07:30-2026-12-25 22:30"),
            item("2026-12-24 07:17", "测试人-处理用户反映问题-2026-12-24 07:30-2026-12-24 22:30")
        )
        val r = OaOutingRemote.decide(items, "2026-12-25", tpl)
        assertEquals(true, r.reported)
        assertEquals("07:24", r.submittedAt)
        assertEquals("07:30–22:30", r.period)
    }

    @Test
    fun missWhenNoFormToday() {
        val items = listOf(outing("2026-12-25", "07:24"), outing("2026-12-24", "07:17"))
        val r = OaOutingRemote.decide(items, "2026-12-28", tpl)
        assertEquals(false, r.reported)
        assertEquals("未填报（已发事项中无今日外出单）", r.describe())
    }

    @Test
    fun ignoresOtherTemplate() {
        val items = listOf(outing("2026-12-28", "06:40", templateId = "945893057122224501"))
        val r = OaOutingRemote.decide(items, "2026-12-28", tpl)
        assertEquals(false, r.reported)
    }

    @Test
    fun crossDayPeriodHitsToday() {
        val items = listOf(
            item("2026-12-27 19:50", "测试人-处理用户反映问题-2026-12-27 20:00-2026-12-28 06:00")
        )
        val r = OaOutingRemote.decide(items, "2026-12-28", tpl)
        assertEquals(true, r.reported)
        assertEquals("12-27 19:50", r.submittedAt)
        assertEquals("12-27 20:00–12-28 06:00", r.period)
    }

    @Test
    fun fallbackToSubmitTimeWhenSubjectHasNoDate() {
        val hit = OaOutingRemote.decide(
            listOf(item("2026-12-28 08:05", "外出报告单（无日期）")), "2026-12-28", tpl
        )
        assertEquals(true, hit.reported)
        assertEquals("08:05", hit.submittedAt)

        val miss = OaOutingRemote.decide(
            listOf(item("2026-12-27 08:05", "外出报告单（无日期）")), "2026-12-28", tpl
        )
        assertFalse(miss.reported == true)
    }

    @Test
    fun futureOutingSubmittedTodayIsNotToday() {
        val items = listOf(
            item("2026-12-28 10:00", "测试人-处理用户反映问题-2026-12-29 06:40-2026-12-29 22:40")
        )
        val r = OaOutingRemote.decide(items, "2026-12-28", tpl)
        assertEquals(false, r.reported)
    }

    @Test
    fun describeFailureKeepsMessage() {
        val r = OaOutingRemote.Result(null, summary = "核对超时")
        assertTrue(r.describe() == "核对超时")
    }

    private fun at(day: String, hm: String): Long =
        java.time.LocalDateTime.parse("$day $hm", java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
            .atZone(OaTime.ZONE).toInstant().toEpochMilli()

    @Test
    fun todayReportBuildsCoveringWindow() {
        val r = OaOutingRemote.decide(listOf(outing("2026-12-28", "06:40")), "2026-12-28", tpl)
        assertEquals(1, r.windows.size)
        val w = r.windows.first()
        assertEquals("06:40–22:40", w.text)
        assertEquals(at("2026-12-28", "06:40"), w.startAt)
        assertEquals(at("2026-12-28", "22:40"), w.endAt)
        // 闭区间：起止都算覆盖，前后 1 分钟不算
        assertTrue(r.covering(at("2026-12-28", "06:40")) != null)
        assertTrue(r.covering(at("2026-12-28", "22:40")) != null)
        assertNull(r.covering(at("2026-12-28", "06:39")))
        assertNull(r.covering(at("2026-12-28", "22:41")))
    }

    @Test
    fun crossDayPeriodCoversEarlyMorning() {
        val r = OaOutingRemote.decide(
            listOf(item("2026-12-27 19:50", "测试人-处理用户反映问题-2026-12-27 20:00-2026-12-28 06:00")),
            "2026-12-28", tpl
        )
        assertEquals(true, r.reported)
        assertTrue(r.covering(at("2026-12-28", "05:59")) != null)
        assertNull(r.covering(at("2026-12-28", "06:01")))
    }

    @Test
    fun multipleTodayReportsAnyCoveringWindow() {
        val items = listOf(
            item("2026-12-28 06:30", "测试人-上午外出-2026-12-28 06:40-2026-12-28 08:00"),
            item("2026-12-28 12:50", "测试人-下午外出-2026-12-28 13:00-2026-12-28 17:30")
        )
        val r = OaOutingRemote.decide(items, "2026-12-28", tpl)
        assertEquals(true, r.reported)
        assertEquals(2, r.windows.size)
        assertEquals("13:00–17:30", r.covering(at("2026-12-28", "14:00"))?.text)
        assertNull(r.covering(at("2026-12-28", "09:00")))
    }

    @Test
    fun unparseablePeriodReportedButNoCoverage() {
        val single = OaOutingRemote.decide(
            listOf(item("2026-12-28 08:05", "测试人-外出-2026-12-28 08:05")), "2026-12-28", tpl
        )
        assertEquals(true, single.reported)
        assertTrue(single.windows.isEmpty())
        assertNull(single.covering(at("2026-12-28", "08:10")))

        val noDate = OaOutingRemote.decide(
            listOf(item("2026-12-28 08:05", "外出报告单（无日期）")), "2026-12-28", tpl
        )
        assertEquals(true, noDate.reported)
        assertTrue(noDate.windows.isEmpty())
    }
}