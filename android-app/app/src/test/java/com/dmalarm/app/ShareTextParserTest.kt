package com.dmalarm.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareTextParserTest {

    @Test
    fun extractShareUrlExtractsCleanUrl() {
        val raw = "用户分享了活动 https://apph5.5idream.net/share/activity?share=0BDDA12F7267AD65AA7E6758487AF594 点击查看"
        assertEquals(
            "https://apph5.5idream.net/share/activity?share=0BDDA12F7267AD65AA7E6758487AF594",
            ShareTextParser.extractShareUrl(raw)
        )
        assertEquals("", ShareTextParser.extractShareUrl("https://example.com"))
    }

    @Test
    fun parseRenderedShareTextExtractsActivityTimeLocationAndZeroAdvance() {
        val sample = """
            主持人大赛
            院系级 支持请假 才艺竞赛
            活动时间：2026.12.16 14:30-2026.12.16 17:30
            报名时间：2026.12.11 07:31-2026.12.16 12:00
            活动ID：17449263
            已报人数：458/不限 报名中
            参与范围：不限
            活动分类：文体活动/文体活动
            演艺大厅
            前沿材料学院团委组织部
            前沿材料学院，院系级，校院团委，团委部门
            活动介绍
            选拔主持人才，比拼语言表达、应变能力与舞台表现。
            报名活动
        """.trimIndent()

        val parsed = ShareTextParser.parseRenderedShareText(
            sample,
            "https://apph5.5idream.net/share/activity?share=0BDDA12F7267AD65AA7E6758487AF594"
        )
        assertEquals("主持人大赛", parsed.title)
        assertEquals("17449263", parsed.activityId)
        assertEquals("2026-12-11", parsed.dateStr)
        assertEquals("07:31", parsed.timeStr)
        assertEquals("演艺大厅", parsed.location)
        assertEquals(ShareTextParser.parseLocalDateTime("2026-12-16", "14:30"), parsed.activityStartMs)
        assertEquals(ShareTextParser.parseLocalDateTime("2026-12-16", "17:30"), parsed.activityEndMs)
        assertEquals(0, parsed.advanceMin)
        assertFalse(parsed.syncCalendar)
        assertTrue(parsed.intro.contains("选拔主持人才"))
    }

    @Test
    fun parseRenderedShareTextAvoidsMistakingOrganizerForLocationWhenLocationMissing() {
        val sample = """
            建筑工程学院星火研学第一期
            院系级 支持请假
            活动时间：2026.12.24 14:30-16:00
            报名时间：2026.12.20 14:30-2026.12.22 16:00
            活动ID：17454008
            已报人数：0/50 规划中
            参与范围：不限
            活动分类：思想成长/思想成长
            建筑工程学院团委
            建筑工程学院，院系级，校院学生会组织，学生会
            活动介绍
            组织青马班学员赴红色教育基地开展实地研学。！！活动已有明确名单，请无关人员切勿报名！！
            规划中
        """.trimIndent()

        val parsed = ShareTextParser.parseRenderedShareText(sample, "https://apph5.5idream.net/share/activity?share=ABC")
        assertEquals("", parsed.location)
        assertEquals(ShareTextParser.parseLocalDateTime("2026-12-24", "14:30"), parsed.activityStartMs)
        assertEquals(ShareTextParser.parseLocalDateTime("2026-12-24", "16:00"), parsed.activityEndMs)
        assertEquals(0, parsed.advanceMin)
        assertTrue(parsed.warnText.contains("限定名单"))
    }

    @Test
    fun weekdayAndSlotHeaderFormattingWorkCorrectly() {
        val wed = ShareTextParser.parseLocalDateTime("2026-12-16", "14:30")
        val wedEnd = ShareTextParser.parseLocalDateTime("2026-12-16", "17:30")
        assertEquals("周三", ShareTextParser.weekdayLabel(wed))
        val header = ShareTextParser.formatSlotHeader(wed, wedEnd, wed - 86_400_000L)
        assertTrue(header.contains("12月16日"))
        assertTrue(header.contains("周三"))
        assertTrue(header.contains("明天"))
        assertTrue(header.contains("14:30 - 17:30"))
    }

    @Test
    fun scheduleGroupsSortChronologicallyGroupIdenticalSlotsAndFlagOverlaps() {
        val tDec16Start = ShareTextParser.parseLocalDateTime("2026-12-16", "14:30")
        val tDec16End = ShareTextParser.parseLocalDateTime("2026-12-16", "17:30")
        val tDec16OverlapStart = ShareTextParser.parseLocalDateTime("2026-12-16", "16:00")
        val tDec16OverlapEnd = ShareTextParser.parseLocalDateTime("2026-12-16", "18:00")
        val tDec17Start = ShareTextParser.parseLocalDateTime("2026-12-17", "14:00")
        val tDec17End = ShareTextParser.parseLocalDateTime("2026-12-17", "16:00")

        val records = listOf(
            AlarmRecord("act_3", 3, 0L, "明日活动", "", "", "", "", false, "", tDec17Start, tDec17End, "教学楼"),
            AlarmRecord("act_1b", 2, 0L, "同时间活动B", "", "", "", "", false, "", tDec16Start, tDec16End, "食堂二楼", slotOrder = 0),
            AlarmRecord("act_1a", 1, 0L, "同时间活动A", "", "", "", "", false, "", tDec16Start, tDec16End, "演艺大厅", slotOrder = 1),
            AlarmRecord("act_2", 4, 0L, "重叠活动C", "", "", "", "", false, "", tDec16OverlapStart, tDec16OverlapEnd, "操场"),
            AlarmRecord("act_none", 5, 0L, "无时间活动", "", "", "", "", false, "", 0L, 0L, "")
        )

        val groups = ShareTextParser.buildScheduleGroups(records, tDec16Start - 3_600_000L)
        assertEquals(4, groups.size)

        // First slot is Dec 16 14:30-17:30 with 2 items ordered by slotOrder (B first, then A)
        assertEquals(2, groups[0].items.size)
        assertEquals("同时间活动B", groups[0].items[0].title)
        assertEquals("同时间活动A", groups[0].items[1].title)
        assertTrue(groups[0].overlapWarnings["act_1b"]?.contains("重叠活动C") == true)

        // Second slot is overlapping Dec 16 16:00-18:00
        assertEquals("重叠活动C", groups[1].items[0].title)
        assertTrue(groups[1].overlapWarnings["act_2"]?.isNotEmpty() == true)

        // Third slot is Dec 17
        assertEquals("明日活动", groups[2].items[0].title)

        // Last slot is missing activityStartAt
        assertEquals("NO_ACT_TIME", groups[3].slotKey)
    }

    @Test
    fun duplicateDetectionCatchesSameIdUrlAndTitlePlusTime() {
        val t1 = ShareTextParser.parseLocalDateTime("2026-12-20", "14:30")
        assertTrue(
            ShareTextParser.isDuplicateMatch(
                "act_17519958", "思辨青春，向阳生长", "2026-12-20 14:30", t1, "https://apph5.5idream.net/share/activity?share=A",
                "act_17519958", "思辨青春，向阳生长(改名)", "2026-12-20 14:30", t1, "https://apph5.5idream.net/share/activity?share=B"
            )
        )
        assertTrue(
            ShareTextParser.isDuplicateMatch(
                "dm_1", "  手工折纸活动 ", "2026-12-20 14:30", t1, "",
                "dm_2", "手工折纸活动", "2026-12-20 14:30", t1, ""
            )
        )
        assertFalse(
            ShareTextParser.isDuplicateMatch(
                "dm_1", "手工折纸活动", "2026-12-20 14:30", t1, "",
                "dm_2", "诗词分享会", "2026-12-20 14:30", t1, ""
            )
        )
    }

    @Test
    fun extractCreditsPrefersParticipantHoursOverStaffHours() {
        val sample9vs10 = """
            思辨青春，向阳生长
            活动时间：2026.12.24 14:30-2026.12.24 16:00
            报名时间：2026.12.20 14:30-2026.12.22 16:00
            活动分类：思想成长
            东区食堂一楼
            学分设置
            学时 9.00 名额 500
            学时 10.00 名额 50
            活动介绍
            欢迎大家参加。
        """.trimIndent()
        val p1 = ShareTextParser.parseRenderedShareText(sample9vs10)
        assertEquals(9.0, p1.credits, 0.001)
        assertEquals("9", ShareTextParser.formatCredits(p1.credits))

        val sample3vs4Intro = """
            校园迎新跑
            报名时间：2026.12.20 12:00-2026.12.21 12:00
            活动时间：2026.12.25 08:30-10:30
            活动介绍
            全程约3小时，完成打卡后参与者3学时，工作人员4学时。
        """.trimIndent()
        val p2 = ShareTextParser.parseRenderedShareText(sample3vs4Intro)
        assertEquals(3.0, p2.credits, 0.001)

        val sample2Intro = """
            环保志愿打卡
            报名时间：2026.12.20 12:00-2026.12.21 12:00
            活动时间：2026.12.26 09:00-11:00
            活动介绍
            线下服务2小时，完成后认定2个素拓学时。
        """.trimIndent()
        val p3 = ShareTextParser.parseRenderedShareText(sample2Intro)
        assertEquals(2.0, p3.credits, 0.001)
    }

    @Test
    fun parseBoundaryCasesUrlPunctuationStatusTitleAndOmittedYear() {
        val noisy = "转发给你：https://apph5.5idream.net/share/activity?share=0BDDA12F7267AD65AA7E6758487AF594）。快去抢"
        assertEquals(
            "https://apph5.5idream.net/share/activity?share=0BDDA12F7267AD65AA7E6758487AF594",
            ShareTextParser.extractShareUrl(noisy)
        )

        val sample = """
            1/3
            规划中
            冬季社会实践分享会
            活动时间：2026.12.24 14:30-12.25 16:00
            报名时间：2026.12.20 14:30-16:00
            参与范围：不限
            活动请假
            支持
            学分设置
            学时
            3.00
            活动介绍
            欢迎报名。
        """.trimIndent()
        val parsed = ShareTextParser.parseRenderedShareText(sample)
        assertEquals("冬季社会实践分享会", parsed.title)
        assertEquals("", parsed.location)
        assertEquals(3.0, parsed.credits, 0.001)
        assertEquals(ShareTextParser.parseLocalDateTime("2026-12-24", "14:30"), parsed.activityStartMs)
        assertEquals(ShareTextParser.parseLocalDateTime("2026-12-25", "16:00"), parsed.activityEndMs)
        assertEquals(ShareTextParser.parseLocalDateTime("2026-12-20", "14:30") + 3_600_000L, ShareTextParser.effectiveEndAt(ShareTextParser.parseLocalDateTime("2026-12-20", "14:30"), 0L))
    }

    @Test
    fun buildScheduleDayGroupsConsolidatesSameDayChronologically() {
        val tDec17MorningStart = ShareTextParser.parseLocalDateTime("2026-12-17", "09:30")
        val tDec17MorningEnd = ShareTextParser.parseLocalDateTime("2026-12-17", "11:00")
        val tDec17AfternoonStart = ShareTextParser.parseLocalDateTime("2026-12-17", "14:00")
        val tDec17AfternoonEnd = ShareTextParser.parseLocalDateTime("2026-12-17", "17:00")
        val tDec17OverlapStart = ShareTextParser.parseLocalDateTime("2026-12-17", "15:00")
        val tDec17OverlapEnd = ShareTextParser.parseLocalDateTime("2026-12-17", "16:30")
        val tDec18Start = ShareTextParser.parseLocalDateTime("2026-12-18", "10:00")
        val tDec18End = ShareTextParser.parseLocalDateTime("2026-12-18", "12:00")

        val records = listOf(
            AlarmRecord("act_dec18", 4, 0L, "周五活动", "", "", "", "", true, "", tDec18Start, tDec18End, "图书馆"),
            AlarmRecord("act_pm_b", 2, 0L, "下午B", "", "", "", "", true, "", tDec17AfternoonStart, tDec17AfternoonEnd, "操场", slotOrder = 1),
            AlarmRecord("act_pm_a", 1, 0L, "下午A", "", "", "", "", true, "", tDec17AfternoonStart, tDec17AfternoonEnd, "食堂", slotOrder = 0),
            AlarmRecord("act_overlap", 3, 0L, "下午交叉活动", "", "", "", "", true, "", tDec17OverlapStart, tDec17OverlapEnd, "礼堂"),
            AlarmRecord("act_am", 5, 0L, "上午早场", "", "", "", "", true, "", tDec17MorningStart, tDec17MorningEnd, "教学楼"),
            AlarmRecord("act_none", 6, 0L, "待补充时间活动", "", "", "", "", false, "", 0L, 0L, "")
        )

        val dayGroups = ShareTextParser.buildScheduleDayGroups(records, tDec17MorningStart - 86_400_000L)
        assertEquals(3, dayGroups.size)

        // All 4 Thursday Dec-17 items are consolidated into one single day card
        val dec17 = dayGroups[0]
        assertEquals("2026-12-17", dec17.dayKey)
        assertTrue(dec17.headerText.contains("12月17日"))
        assertTrue(dec17.headerText.contains("周四"))
        assertEquals(4, dec17.entries.size)

        // Ordered chronologically within Dec 17: 09:30 first, then 14:00 (A before B via slotOrder), then 15:00 overlap
        assertEquals("上午早场", dec17.entries[0].record.title)
        assertEquals("09:30 - 11:00", dec17.entries[0].timeRangeText)
        assertEquals("", dec17.entries[0].overlapWarning)

        assertEquals("下午A", dec17.entries[1].record.title)
        assertEquals("下午B", dec17.entries[2].record.title)
        assertEquals(2, dec17.entries[1].sameSlotIds.size)
        assertEquals(0, dec17.entries[1].sameSlotIndex)
        assertEquals(1, dec17.entries[2].sameSlotIndex)
        assertTrue(dec17.entries[1].overlapWarning.contains("下午交叉活动"))

        assertEquals("下午交叉活动", dec17.entries[3].record.title)
        assertEquals("15:00 - 16:30", dec17.entries[3].timeRangeText)

        // Second card is Dec 18
        assertEquals("2026-12-18", dayGroups[1].dayKey)
        assertEquals(1, dayGroups[1].entries.size)

        // Third card holds undated records
        assertEquals("NO_ACT_TIME", dayGroups[2].dayKey)
        assertEquals(1, dayGroups[2].entries.size)
    }

    @Test
    fun extractNumericActivityIdAndSchemeUrlWorkForAllSources() {
        assertEquals("17542996", AlarmHelper.extractNumericActivityId("act_17542996", "", ""))
        assertEquals(
            "17542996",
            AlarmHelper.extractNumericActivityId(
                "dm_999",
                "",
                "https://www.5idream.net/activity/activitydetail.html?activityid=17542996"
            )
        )
        assertEquals(
            "17449263",
            AlarmHelper.extractNumericActivityId(
                "dm_888",
                "dmkj://?id=17449263&type=v2_4",
                ""
            )
        )
        assertEquals(
            "",
            AlarmHelper.extractNumericActivityId(
                "dm_12345",
                "https://apph5.5idream.net/share/activity?share=0BDDA12F7267AD65AA7E6758487AF594",
                ""
            )
        )
        assertEquals("dmkj://?id=17542996&type=v2_4", AlarmHelper.buildDaomengSchemeUrl("17542996"))
    }

    @Test
    fun resolveActivityStatusAndLabelsCoverAllFiveStates() {
        val startMs = ShareTextParser.parseLocalDateTime("2026-12-17", "14:00")
        val endMs = ShareTextParser.parseLocalDateTime("2026-12-17", "16:00")
        val triggerMs = startMs - 86_400_000L

        val planning = AlarmRecord("act_1", 1, triggerMs, "规划活动", "", "", "", "", false, "", startMs, endMs, enrolled = false, activityStatus = "2")
        assertEquals("2", ShareTextParser.resolveActivityStatus(planning, triggerMs - 3_600_000L))
        assertEquals("规划中", ShareTextParser.statusLabel("2"))

        val enrolling = AlarmRecord("act_2", 2, triggerMs, "报名中活动", "", "", "", "", true, "", startMs, endMs, enrolled = true, activityStatus = "3")
        assertEquals("3", ShareTextParser.resolveActivityStatus(enrolling, startMs - 3_600_000L))
        assertEquals("报名中", ShareTextParser.statusLabel("3"))

        val waiting = AlarmRecord("act_3", 3, triggerMs, "等待中活动", "", "", "", "", true, "", startMs, endMs, enrolled = true, activityStatus = "4")
        assertEquals("4", ShareTextParser.resolveActivityStatus(waiting, startMs - 3_600_000L))
        assertEquals("等待中", ShareTextParser.statusLabel("4"))

        // During [startMs, endMs], transitions live to 进行中 ("5")
        assertEquals("5", ShareTextParser.resolveActivityStatus(waiting, startMs + 1_800_000L))
        assertEquals("进行中", ShareTextParser.statusLabel("5"))

        // Past endMs, transitions live to 已结束 ("6")
        assertEquals("6", ShareTextParser.resolveActivityStatus(waiting, endMs + 60_000L))
        assertEquals("已结束", ShareTextParser.statusLabel("6"))
    }

    @Test
    fun extractQqGroupsHandlesMultipleLabeledGroupsAndRejectsPhonesAndIds() {
        val sample = """
            【参与须知】
            请各位报名的同学务必加入1群：789123456（已满），或加入2群：987654321。
            通知群：556677889、667788990，如群满也可联系管理员。
            活动咨询电话：13800138000，活动ID：17540799，举办日期20261217，限额12000人，请加群123456。
            重复提及1群789123456不应重复输出。
        """.trimIndent()

        val groups = ShareTextParser.extractQqGroups(sample, excludeNumbers = setOf("17540799"))
        assertEquals(5, groups.size)
        assertEquals("1群", groups[0].label)
        assertEquals("789123456", groups[0].number)
        assertEquals("2群", groups[1].label)
        assertEquals("987654321", groups[1].number)
        assertEquals("通知群", groups[2].label)
        assertEquals("556677889", groups[2].number)
        assertEquals("通知群", groups[3].label)
        assertEquals("667788990", groups[3].number)
        assertEquals("", groups[4].label)
        assertEquals("123456", groups[4].number)

        val chineseNumGroups = ShareTextParser.extractQqGroups("一群112233445  二群223344556\nQQ: 998877665")
        assertEquals(3, chineseNumGroups.size)
        assertEquals("1群", chineseNumGroups[0].label)
        assertEquals("112233445", chineseNumGroups[0].number)
        assertEquals("2群", chineseNumGroups[1].label)
        assertEquals("223344556", chineseNumGroups[1].number)
        assertEquals("", chineseNumGroups[2].label)
        assertEquals("998877665", chineseNumGroups[2].number)
    }
}
