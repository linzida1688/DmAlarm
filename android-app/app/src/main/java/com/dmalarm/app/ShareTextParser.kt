package com.dmalarm.app

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class RiskBadge(
    val level: String,
    val text: String
)

data class QqGroupInfo(
    val label: String,
    val number: String
)

data class ParsedActivity(
    var isManual: Boolean = false,
    var activityId: String = "",
    var title: String = "",
    var dateStr: String = "",
    var timeStr: String = "",
    var signupRangeStr: String = "",
    var activityTimeStr: String = "",
    var activityStartMs: Long = 0L,
    var activityEndMs: Long = 0L,
    var location: String = "",
    var quota: String = "",
    var scope: String = "",
    var intro: String = "",
    var credits: Double = 0.0,
    var shareUrl: String = "",
    var advanceMin: Int = 0,
    var syncCalendar: Boolean = false,
    var badges: List<RiskBadge> = emptyList(),
    var warnText: String = "",
    var imageUrls: List<String> = emptyList()
)

data class ScheduleSlotGroup(
    val slotKey: String,
    val headerText: String,
    val startMs: Long,
    val endMs: Long,
    val items: List<AlarmRecord>,
    val overlapWarnings: Map<String, String>
)

data class ScheduleDayEntry(
    val record: AlarmRecord,
    val timeRangeText: String,
    val sameSlotIds: List<String>,
    val sameSlotIndex: Int,
    val overlapWarning: String
)

data class ScheduleDayGroup(
    val dayKey: String,
    val headerText: String,
    val dayStartMs: Long,
    val entries: List<ScheduleDayEntry>
)

object ShareTextParser {
    private val SHARE_URL_REGEX = Regex(
        """https?://apph5\.5idream\.net/share/activity\?[A-Za-z0-9_=&%.\-/+#~]+""",
        RegexOption.IGNORE_CASE
    )

    private val SIGNUP_REGEX = Regex(
        """报名时间\s*[:：]\s*(\d{4}[.\-/]\d{1,2}[.\-/]\d{1,2}\s+\d{1,2}:\d{2})(?:\s*[-~至]\s*(?:(\d{4}[.\-/]\d{1,2}[.\-/]\d{1,2})\s+)?(\d{1,2}:\d{2}))?"""
    )

    private val ACTIVITY_TIME_REGEX = Regex(
        """活动时间\s*[:：]\s*(\d{4}[.\-/]\d{1,2}[.\-/]\d{1,2}\s+\d{1,2}:\d{2})(?:\s*[-~至]\s*(?:(\d{4}[.\-/]\d{1,2}[.\-/]\d{1,2}|\d{1,2}[.\-/]\d{1,2})\s+)?(\d{1,2}:\d{2}))?"""
    )

    private val ID_REGEX = Regex("""活动ID\s*[:：]\s*(\d+)""")
    private val QUOTA_REGEX = Regex("""已报人数\s*[:：]\s*([^\n]+)""")
    private val SCOPE_REGEX = Regex("""参与范围\s*[:：]\s*([^\n]+)""")
    private val EXPLICIT_LOC_REGEX = Regex("""(?:活动)?地点\s*[:：]\s*([^\n]+)""")
    private val DATE_PARTS_REGEX = Regex("""(\d{4})[.\-/](\d{1,2})[.\-/](\d{1,2})\s+(\d{1,2}):(\d{2})""")
    private val SKIP_TITLE_REGEX = Regex("""^(分享活动|加载中|报名时间|活动时间|院系级|校级|国家级|省级|支持请假|不支持请假|规划中|报名中|等待中|进行中|已结束|详情|信息|人员|地址|\d+/\d+)$""")
    private val TAG_LINE_REGEX = Regex("""^(院系级|校级|国家级|省级|支持请假|不支持请假)(\s+[\u4e00-\u9fa5]{2,8})+$""")
    private val NON_LOCATION_LINE_REGEX = Regex("""^(活动请假|支持请假|不支持请假|支持|不支持|学分设置|学时|报名人数|活动级别|参与范围|规划中|报名中|等待中|进行中|已结束|院系级|校级|国家级|省级|不限|\d+(?:\.\d+)?)$""")
    private val ORGANIZER_META_REGEX = Regex("""[，,]\s*(院系级|校级|省级|国家级|校院团委|团委部门|学生社团|学生会)""")
    private val STAFF_HINT_REGEX = Regex("""工作人员|组织者|管理员|负责人|策划|主办方""")

    fun extractShareUrl(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val matched = SHARE_URL_REGEX.find(raw)?.value?.trim().orEmpty()
        return matched.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '，', '。', '；', '：', '！', '？', '、', '）', '】', '」')
    }

    fun pad2(v: Int): String = v.toString().padStart(2, '0')

    fun parseLocalDateTime(dateStr: String, timeStr: String): Long {
        val dp = dateStr.split('-', '.', '/')
        val tp = timeStr.split(':')
        if (dp.size != 3 || tp.size < 2) return 0L
        val y = dp[0].toIntOrNull() ?: return 0L
        val m = dp[1].toIntOrNull() ?: return 0L
        val d = dp[2].toIntOrNull() ?: return 0L
        val hh = tp[0].toIntOrNull() ?: return 0L
        val mm = tp[1].toIntOrNull() ?: return 0L
        val cal = Calendar.getInstance().apply {
            isLenient = false
            set(Calendar.YEAR, y)
            set(Calendar.MONTH, m - 1)
            set(Calendar.DAY_OF_MONTH, d)
            set(Calendar.HOUR_OF_DAY, hh)
            set(Calendar.MINUTE, mm)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return try {
            cal.timeInMillis
        } catch (_: Exception) {
            0L
        }
    }

    fun parseDateTimeToken(raw: String): Pair<String, String>? {
        val dt = DATE_PARTS_REGEX.find(raw.trim()) ?: return null
        val y = dt.groupValues[1]
        val m = pad2(dt.groupValues[2].toIntOrNull() ?: return null)
        val d = pad2(dt.groupValues[3].toIntOrNull() ?: return null)
        val hh = pad2(dt.groupValues[4].toIntOrNull() ?: return null)
        val mm = dt.groupValues[5]
        return "$y-$m-$d" to "$hh:$mm"
    }

    fun formatDateTime(ms: Long): String {
        if (ms <= 0L) return ""
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
        return sdf.format(Date(ms))
    }

    fun weekdayLabel(ms: Long): String {
        if (ms <= 0L) return ""
        val cal = Calendar.getInstance().apply { timeInMillis = ms }
        return when (cal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.SUNDAY -> "周日"
            Calendar.MONDAY -> "周一"
            Calendar.TUESDAY -> "周二"
            Calendar.WEDNESDAY -> "周三"
            Calendar.THURSDAY -> "周四"
            Calendar.FRIDAY -> "周五"
            Calendar.SATURDAY -> "周六"
            else -> ""
        }
    }

    fun relativeDayHint(ms: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (ms <= 0L) return ""
        val calNow = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val calTarget = Calendar.getInstance().apply {
            timeInMillis = ms
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val diffDays = ((calTarget.timeInMillis - calNow.timeInMillis) / 86_400_000L).toInt()
        return when (diffDays) {
            0 -> "今天"
            1 -> "明天"
            2 -> "后天"
            else -> ""
        }
    }

    fun formatSlotHeader(startMs: Long, endMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (startMs <= 0L) return "未识别活动时间"
        val sdfDate = SimpleDateFormat("MM月dd日", Locale.CHINA)
        val sdfTime = SimpleDateFormat("HH:mm", Locale.CHINA)
        val sdfFull = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val startDate = sdfDate.format(Date(startMs))
        val startTime = sdfTime.format(Date(startMs))
        val week = weekdayLabel(startMs)
        val rel = relativeDayHint(startMs, nowMs)
        val relPart = if (rel.isNotEmpty()) " · $rel" else ""

        if (endMs <= startMs) {
            return "$startDate（$week$relPart）$startTime 开始"
        }

        val sameDay = sdfFull.format(Date(startMs)) == sdfFull.format(Date(endMs))
        val endPart = if (sameDay) {
            sdfTime.format(Date(endMs))
        } else {
            "${sdfDate.format(Date(endMs))} ${sdfTime.format(Date(endMs))}"
        }
        return "$startDate（$week$relPart）$startTime - $endPart"
    }

    fun formatDayHeader(startMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        if (startMs <= 0L) return "未识别活动时间"
        val sdfDate = SimpleDateFormat("MM月dd日", Locale.CHINA)
        val week = weekdayLabel(startMs)
        val rel = relativeDayHint(startMs, nowMs)
        val relPart = if (rel.isNotEmpty()) " · $rel" else ""
        return "${sdfDate.format(Date(startMs))}（$week$relPart）"
    }

    fun formatItemTimeRange(startMs: Long, endMs: Long): String {
        if (startMs <= 0L) return "未设时间"
        val sdfTime = SimpleDateFormat("HH:mm", Locale.CHINA)
        val sdfDateShort = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
        val sdfDay = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val startTime = sdfTime.format(Date(startMs))
        if (endMs <= startMs) return "$startTime 开始"
        return if (sdfDay.format(Date(startMs)) == sdfDay.format(Date(endMs))) {
            "$startTime - ${sdfTime.format(Date(endMs))}"
        } else {
            "$startTime - ${sdfDateShort.format(Date(endMs))}"
        }
    }

    fun formatCountdown(triggerAt: Long, fired: Boolean, nowMs: Long = System.currentTimeMillis()): String {
        if (fired) return "已触发"
        val diff = triggerAt - nowMs
        if (diff <= 0L) return "已到点"
        val totalMin = diff / 60_000L
        val days = totalMin / 1440L
        val hours = (totalMin % 1440L) / 60L
        val mins = totalMin % 60L
        return when {
            days > 0 -> "还有 ${days}天${hours}小时${mins}分"
            hours > 0 -> "还有 ${hours}小时${mins}分"
            totalMin > 0 -> "还有 ${totalMin}分${(diff % 60_000L) / 1000L}秒"
            else -> "还有 ${(diff % 60_000L) / 1000L}秒"
        }
    }

    data class WarningResult(
        val badges: List<RiskBadge>,
        val warnText: String,
        val totalQuota: Int
    )

    fun analyzeWarnings(intro: String, scope: String, quota: String): WarningResult {
        val badges = ArrayList<RiskBadge>()
        val warnParts = ArrayList<String>()
        val combined = "$intro $scope"

        if (Regex("明确名单|内定|指定人员|仅限.*名单").containsMatchIn(combined)) {
            badges.add(RiskBadge("red", "⚠️ 疑有指定名单限制"))
            warnParts.add("介绍中提及限定名单，请确认自己是否在名单内")
        }
        if (Regex("仅限|限本院|限.*学院|青马|学生会|特定").containsMatchIn(combined)) {
            badges.add(RiskBadge("orange", "ℹ️ 可能有范围限制"))
            warnParts.add("注意核对院系或组织参与限制")
        }
        if (Regex("面试|答辩|初赛|选拔").containsMatchIn(combined)) {
            badges.add(RiskBadge("orange", "ℹ️ 需选拔/比赛"))
        }
        if (Regex("线上|投稿|征文|摄影|打卡|便签").containsMatchIn(combined)) {
            badges.add(RiskBadge("green", "✨ 疑似线上低门槛"))
        }

        var totalQuota = 0
        val qMatch = Regex("""/\s*(\d+)""").find(quota)
        if (qMatch != null) {
            totalQuota = qMatch.groupValues[1].toIntOrNull() ?: 0
            if (totalQuota in 1..60) {
                badges.add(RiskBadge("red", "🔥 仅${totalQuota}个名额"))
            }
        }

        return WarningResult(
            badges = badges,
            warnText = warnParts.joinToString("；"),
            totalQuota = totalQuota
        )
    }

    fun effectiveEndAt(startMs: Long, endMs: Long): Long {
        if (startMs <= 0L) return 0L
        return if (endMs > startMs) endMs else startMs + 3_600_000L
    }

    fun formatCredits(value: Double): String {
        if (value <= 0.0) return ""
        val rounded = kotlin.math.round(value * 100.0) / 100.0
        val asInt = rounded.toInt()
        return if (kotlin.math.abs(rounded - asInt) < 0.001) {
            asInt.toString()
        } else {
            rounded.toString().trimEnd('0').trimEnd('.')
        }
    }

    private data class CreditCandidate(
        val value: Double,
        val quota: Int,
        val isParticipantExplicit: Boolean,
        val isStaffExplicit: Boolean
    )

    fun extractCredits(lines: List<String>, fullText: String, intro: String): Double {
        // Prefer participant hours (mostly 3 or 9, occasionally 2; avoid staff-only 4 or 10)
        val candidates = ArrayList<CreditCandidate>()

        val creditIdx = lines.indexOfFirst { it.startsWith("学分设置") }
        if (creditIdx >= 0) {
            val sectionEnd = ((creditIdx + 1) until lines.size).firstOrNull { idx ->
                val l = lines[idx]
                l.startsWith("活动介绍") || l == "主办方" || l == "报名活动" || l == "规划中" || l == "等待中" || l == "已结束"
            } ?: kotlin.math.min(lines.size, creditIdx + 14)

            val pairRegex = Regex("""学时\s*[:：]?\s*(\d{1,2}(?:\.\d{1,2})?)(?:[^\d\n]{0,8}(?:名额|人数)\s*[:：]?\s*(\d{1,5}))?""")
            val unitRegex = Regex("""(\d{1,2}(?:\.\d{1,2})?)\s*个?(?:素拓|第二课堂)?学时""")
            val numLineRegex = Regex("""^(\d{1,2}(?:\.\d{1,2})?)$""")

            for (i in (creditIdx + 1) until sectionEnd) {
                val line = lines[i]
                val isStaffLine = STAFF_HINT_REGEX.containsMatchIn(line)
                val isPartLine = line.contains("参与") || line.contains("普通") || line.contains("学生")

                var matchedLine = false
                for (m in pairRegex.findAll(line)) {
                    val v = m.groupValues[1].toDoubleOrNull() ?: continue
                    if (v in 0.5..30.0) {
                        val q = m.groupValues.getOrNull(2)?.toIntOrNull() ?: -1
                        candidates.add(CreditCandidate(v, q, isPartLine, isStaffLine))
                        matchedLine = true
                    }
                }
                if (!matchedLine) {
                    for (m in unitRegex.findAll(line)) {
                        val v = m.groupValues[1].toDoubleOrNull() ?: continue
                        if (v in 0.5..30.0) {
                            candidates.add(CreditCandidate(v, -1, isPartLine, isStaffLine))
                            matchedLine = true
                        }
                    }
                }
                if (!matchedLine && line == "学时") {
                    val nextNum = lines.getOrNull(i + 1)?.let { numLineRegex.find(it)?.groupValues?.getOrNull(1)?.toDoubleOrNull() }
                    if (nextNum != null && nextNum in 0.5..30.0) {
                        candidates.add(CreditCandidate(nextNum, -1, isPartLine, isStaffLine))
                    }
                }
            }
        }

        if (candidates.isEmpty()) {
            val partIntroRegex = Regex("""(?:参与者|参与人员|普通参与|学生参与)[^\d\n]{0,12}(\d{1,2}(?:\.\d{1,2})?)\s*个?(?:素拓|第二课堂)?学时?""")
            partIntroRegex.find(fullText)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { v ->
                if (v in 0.5..30.0) return v
            }

            val scopeText = if (intro.isNotEmpty()) intro else fullText
            val genRegex = Regex("""\+?(\d{1,2}(?:\.\d{1,2})?)\s*个?(?:素拓|第二课堂)?学时""")
            for (line in scopeText.split('\n')) {
                if (line.contains("学时设置")) continue
                val staffLine = STAFF_HINT_REGEX.containsMatchIn(line)
                for (m in genRegex.findAll(line)) {
                    val prefix = line.substring(0, m.range.first)
                    if (Regex("""(共需|已修|已获|第|至少|累计|总)\s*$""").containsMatchIn(prefix)) continue
                    val v = m.groupValues[1].toDoubleOrNull() ?: continue
                    if (v in 0.5..30.0) {
                        candidates.add(CreditCandidate(v, -1, prefix.contains("参与"), staffLine))
                    }
                }
            }
        }

        if (candidates.isEmpty()) return 0.0

        val nonStaff = candidates.filterNot { it.isStaffExplicit }.ifEmpty { candidates }
        nonStaff.firstOrNull { it.isParticipantExplicit }?.let { return it.value }

        fun isCommonParticipantHour(v: Double): Boolean {
            return kotlin.math.abs(v - 2.0) < 0.01 ||
                kotlin.math.abs(v - 3.0) < 0.01 ||
                kotlin.math.abs(v - 9.0) < 0.01
        }
        fun isTypicalStaffHour(v: Double): Boolean {
            return kotlin.math.abs(v - 4.0) < 0.01 ||
                kotlin.math.abs(v - 10.0) < 0.01
        }

        val best = nonStaff.sortedWith(
            compareByDescending<CreditCandidate> { isCommonParticipantHour(it.value) }
                .thenByDescending { !isTypicalStaffHour(it.value) }
                .thenByDescending { it.quota }
                .thenBy { it.value }
        ).first()
        return best.value
    }

    private fun extractLocation(lines: List<String>, fullText: String): String {
        val explicit = EXPLICIT_LOC_REGEX.find(fullText)?.groupValues?.getOrNull(1)?.trim()
        if (!explicit.isNullOrEmpty()) return explicit

        val anchorIdx = lines.indexOfFirst { it.startsWith("活动分类") }
            .takeIf { it >= 0 }
            ?: lines.indexOfFirst { it.startsWith("参与范围") }

        if (anchorIdx < 0) return ""

        for (i in (anchorIdx + 1) until lines.size) {
            val line = lines[i]
            if (line.startsWith("活动介绍") || line == "主办方" || line == "报名活动" || line == "规划中" || line.startsWith("学分设置")) {
                break
            }
            if (line.contains("：") || line.contains(":")) continue
            if (NON_LOCATION_LINE_REGEX.matches(line) || TAG_LINE_REGEX.matches(line)) continue
            if (ORGANIZER_META_REGEX.containsMatchIn(line)) break
            val nextLine = lines.getOrNull(i + 1).orEmpty()
            if (ORGANIZER_META_REGEX.containsMatchIn(nextLine)) {
                // This line is the organizer title followed by its category tags
                break
            }
            if (line.length in 1..40) {
                return line
            }
        }
        return ""
    }

    fun parseRenderedShareText(rawText: String, shareUrl: String = ""): ParsedActivity {
        val lines = rawText
            .replace("\r\n", "\n")
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val fullText = lines.joinToString("\n")

        var signupStartStr = ""
        var signupRangeStr = ""
        val signupMatch = SIGNUP_REGEX.find(fullText)
        if (signupMatch != null) {
            signupStartStr = signupMatch.groupValues[1]
            val end = signupMatch.groupValues.getOrNull(2).orEmpty()
            signupRangeStr = if (end.isNotEmpty()) "$signupStartStr - $end" else signupStartStr
        }

        var activityTimeStr = ""
        var activityStartMs = 0L
        var activityEndMs = 0L
        val actMatch = ACTIVITY_TIME_REGEX.find(fullText)
        if (actMatch != null) {
            val actStartRaw = actMatch.groupValues[1]
            val actEndDateRaw = actMatch.groupValues.getOrNull(2).orEmpty()
            val actEndTimeRaw = actMatch.groupValues.getOrNull(3).orEmpty()
            val startPair = parseDateTimeToken(actStartRaw)
            if (startPair != null) {
                activityStartMs = parseLocalDateTime(startPair.first, startPair.second)
                if (actEndTimeRaw.isNotEmpty()) {
                    val endDateNorm = if (actEndDateRaw.isNotEmpty()) {
                        val normalizedEndDate = if (Regex("""^\d{4}[.\-/]""").containsMatchIn(actEndDateRaw)) {
                            actEndDateRaw
                        } else {
                            "${startPair.first.substring(0, 4)}-$actEndDateRaw"
                        }
                        parseDateTimeToken("$normalizedEndDate $actEndTimeRaw")
                    } else {
                        parseDateTimeToken("${startPair.first} $actEndTimeRaw")
                    }
                    if (endDateNorm != null) {
                        activityEndMs = parseLocalDateTime(endDateNorm.first, endDateNorm.second)
                    }
                }
                activityTimeStr = if (actEndTimeRaw.isNotEmpty()) {
                    if (actEndDateRaw.isNotEmpty()) "$actStartRaw-$actEndDateRaw $actEndTimeRaw"
                    else "$actStartRaw-$actEndTimeRaw"
                } else {
                    actStartRaw
                }
            }
        }

        val activityId = ID_REGEX.find(fullText)?.groupValues?.getOrNull(1) ?: ""
        val quotaRaw = QUOTA_REGEX.find(fullText)?.groupValues?.getOrNull(1) ?: ""
        val quota = quotaRaw.replace(Regex("""\s*(报名中|规划中|等待中|进行中|已结束)\s*$"""), "").trim()
        val scope = SCOPE_REGEX.find(fullText)?.groupValues?.getOrNull(1)?.trim() ?: ""
        val location = extractLocation(lines, fullText)

        var intro = ""
        val introIdx = fullText.indexOf("活动介绍")
        if (introIdx != -1) {
            intro = fullText
                .substring(introIdx + 4)
                .replace(Regex("""^\s*[:：]?\s*"""), "")
                .replace(Regex("""\s*(报名活动|规划中|等待中|进行中|立即报名|已结束)\s*$"""), "")
                .trim()
                .take(3000)
        }

        var title = "到梦空间活动"
        for (line in lines) {
            if (line.startsWith("活动时间") || line.startsWith("报名时间")) break
            if (SKIP_TITLE_REGEX.matches(line)) continue
            if (TAG_LINE_REGEX.matches(line)) continue
            title = line
            break
        }

        var dateStr = ""
        var timeStr = ""
        if (signupStartStr.isNotEmpty()) {
            val pair = parseDateTimeToken(signupStartStr)
            if (pair != null) {
                dateStr = pair.first
                timeStr = pair.second
            }
        }

        val analysis = analyzeWarnings(intro, scope, quota)
        val credits = extractCredits(lines, fullText, intro)
        val defaultAdvance = 0

        return ParsedActivity(
            isManual = false,
            activityId = activityId,
            title = title,
            dateStr = dateStr,
            timeStr = timeStr,
            signupRangeStr = signupRangeStr,
            activityTimeStr = activityTimeStr,
            activityStartMs = activityStartMs,
            activityEndMs = activityEndMs,
            location = location,
            quota = quota,
            scope = scope,
            intro = intro,
            credits = credits,
            shareUrl = shareUrl,
            advanceMin = defaultAdvance,
            syncCalendar = false,
            badges = analysis.badges,
            warnText = analysis.warnText
        )
    }

    fun buildScheduleGroups(
        records: List<AlarmRecord>,
        nowMs: Long = System.currentTimeMillis()
    ): List<ScheduleSlotGroup> {
        val sorted = records.sortedWith(
            compareBy<AlarmRecord>(
                { if (it.activityStartAt > 0L) 0 else 1 },
                { it.activityStartAt },
                { it.activityEndAt },
                { it.slotOrder },
                { it.title }
            )
        )

        val overlapMap = HashMap<String, String>()
        val timed = sorted.filter { it.activityStartAt > 0L }
        for (i in timed.indices) {
            val a = timed[i]
            val aEnd = effectiveEndAt(a.activityStartAt, a.activityEndAt)
            val conflicts = ArrayList<String>()
            for (j in timed.indices) {
                if (i == j) continue
                val b = timed[j]
                if (a.activityStartAt == b.activityStartAt && a.activityEndAt == b.activityEndAt) continue
                val bEnd = effectiveEndAt(b.activityStartAt, b.activityEndAt)
                if (aEnd > b.activityStartAt && a.activityStartAt < bEnd) {
                    conflicts.add(b.title)
                }
            }
            if (conflicts.isNotEmpty()) {
                val suffix = if (conflicts.size > 1) "等" else ""
                overlapMap[a.id] = "⚡ 与《${conflicts.first()}》${suffix}时间重叠，注意赶场"
            }
        }

        val groupsMap = LinkedHashMap<String, MutableList<AlarmRecord>>()
        val groupTimes = HashMap<String, Pair<Long, Long>>()
        for (rec in sorted) {
            val key = if (rec.activityStartAt > 0L) {
                "${rec.activityStartAt}_${rec.activityEndAt}"
            } else {
                "NO_ACT_TIME"
            }
            groupsMap.getOrPut(key) { ArrayList() }.add(rec)
            if (!groupTimes.containsKey(key)) {
                groupTimes[key] = rec.activityStartAt to rec.activityEndAt
            }
        }

        return groupsMap.map { (key, list) ->
            val (s, e) = groupTimes[key] ?: (0L to 0L)
            val groupOverlaps = HashMap<String, String>()
            for (item in list) {
                overlapMap[item.id]?.let { groupOverlaps[item.id] = it }
            }
            ScheduleSlotGroup(
                slotKey = key,
                headerText = formatSlotHeader(s, e, nowMs),
                startMs = s,
                endMs = e,
                items = list.sortedWith(compareBy<AlarmRecord>({ it.slotOrder }, { it.title })),
                overlapWarnings = groupOverlaps
            )
        }
    }

    fun buildScheduleDayGroups(
        records: List<AlarmRecord>,
        nowMs: Long = System.currentTimeMillis()
    ): List<ScheduleDayGroup> {
        val sorted = records.sortedWith(
            compareBy<AlarmRecord>(
                { if (it.activityStartAt > 0L) 0 else 1 },
                { it.activityStartAt },
                { it.activityEndAt },
                { it.slotOrder },
                { it.title }
            )
        )

        val overlapMap = HashMap<String, String>()
        val timed = sorted.filter { it.activityStartAt > 0L }
        for (i in timed.indices) {
            val a = timed[i]
            val aEnd = effectiveEndAt(a.activityStartAt, a.activityEndAt)
            val conflicts = ArrayList<String>()
            for (j in timed.indices) {
                if (i == j) continue
                val b = timed[j]
                if (a.activityStartAt == b.activityStartAt && a.activityEndAt == b.activityEndAt) continue
                val bEnd = effectiveEndAt(b.activityStartAt, b.activityEndAt)
                if (aEnd > b.activityStartAt && a.activityStartAt < bEnd) {
                    conflicts.add(b.title)
                }
            }
            if (conflicts.isNotEmpty()) {
                val suffix = if (conflicts.size > 1) "等" else ""
                overlapMap[a.id] = "⚡ 与《${conflicts.first()}》${suffix}时间重叠"
            }
        }

        val slotIdsMap = HashMap<String, List<String>>()
        for (rec in sorted) {
            if (rec.activityStartAt <= 0L) continue
            val slotKey = "${rec.activityStartAt}_${rec.activityEndAt}"
            if (!slotIdsMap.containsKey(slotKey)) {
                val ids = sorted
                    .filter { it.activityStartAt == rec.activityStartAt && it.activityEndAt == rec.activityEndAt }
                    .map { it.id }
                slotIdsMap[slotKey] = ids
            }
        }

        val sdfDay = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val dayBuckets = LinkedHashMap<String, MutableList<AlarmRecord>>()
        for (rec in sorted) {
            val dayKey = if (rec.activityStartAt > 0L) {
                sdfDay.format(Date(rec.activityStartAt))
            } else {
                "NO_ACT_TIME"
            }
            dayBuckets.getOrPut(dayKey) { ArrayList() }.add(rec)
        }

        return dayBuckets.map { (dayKey, list) ->
            val firstStart = list.firstOrNull { it.activityStartAt > 0L }?.activityStartAt ?: 0L
            val entries = list.map { rec ->
                val slotKey = if (rec.activityStartAt > 0L) "${rec.activityStartAt}_${rec.activityEndAt}" else ""
                val sameIds = if (slotKey.isNotEmpty()) slotIdsMap[slotKey].orEmpty() else emptyList()
                val sameIdx = sameIds.indexOf(rec.id).coerceAtLeast(0)
                ScheduleDayEntry(
                    record = rec,
                    timeRangeText = formatItemTimeRange(rec.activityStartAt, rec.activityEndAt),
                    sameSlotIds = sameIds,
                    sameSlotIndex = sameIdx,
                    overlapWarning = overlapMap[rec.id].orEmpty()
                )
            }
            ScheduleDayGroup(
                dayKey = dayKey,
                headerText = formatDayHeader(firstStart, nowMs),
                dayStartMs = firstStart,
                entries = entries
            )
        }
    }

    fun normalizeTitle(raw: String): String {
        return raw.trim().replace(Regex("""\s+"""), " ").lowercase(Locale.CHINA)
    }

    fun isDuplicateMatch(
        existingId: String,
        existingTitle: String,
        existingSignupTime: String,
        existingTriggerAt: Long,
        existingShareUrl: String,
        newId: String,
        newTitle: String,
        newSignupTime: String,
        newTriggerAt: Long,
        newShareUrl: String
    ): Boolean {
        if (newId.isNotEmpty() && newId == existingId) return true
        if (newShareUrl.isNotEmpty() && existingShareUrl.isNotEmpty() && newShareUrl == existingShareUrl) {
            return true
        }
        val normNewTitle = normalizeTitle(newTitle)
        val normOldTitle = normalizeTitle(existingTitle)
        if (normNewTitle.isNotEmpty() && normNewTitle == normOldTitle) {
            if (newSignupTime.isNotEmpty() && existingSignupTime.isNotEmpty() && newSignupTime == existingSignupTime) {
                return true
            }
            if (newTriggerAt > 0L && existingTriggerAt > 0L && kotlin.math.abs(newTriggerAt - existingTriggerAt) < 60_000L) {
                return true
            }
        }
        return false
    }

    fun resolveActivityStatus(record: AlarmRecord, nowMs: Long = System.currentTimeMillis()): String {
        val raw = record.activityStatus.trim()
        val start = record.activityStartAt
        val end = record.activityEndAt
        if (raw == "6") return "6"
        if (end > 0L && nowMs > end) return "6"
        if (start > 0L && end <= 0L && nowMs > start + 3_600_000L && raw !in listOf("2", "3", "4", "5")) {
            return "6"
        }
        if (start > 0L && nowMs >= start && (end <= 0L || nowMs <= end)) return "5"
        if (raw in listOf("2", "3", "4", "5", "6")) {
            if (raw == "2" && record.triggerAt > 0L && nowMs >= record.triggerAt && start > nowMs) {
                return "3"
            }
            return raw
        }
        if (!record.enrolled && record.triggerAt > nowMs) return "2"
        return ""
    }

    fun statusLabel(status: String): String {
        return when (status) {
            "2" -> "规划中"
            "3" -> "报名中"
            "4" -> "等待中"
            "5" -> "进行中"
            "6" -> "已结束"
            else -> ""
        }
    }

    private val QQ_GROUP_ANCHOR_REGEX = Regex(
        """(?:QQ\s*群|Q\s*群|企鹅群|群号|加群|进群|入群|扫码进?群|通知群|交流群|活动群|咨询群|答疑群|报名群|参赛群|官方群|比赛群|竞赛群|志愿者群|工作群|主群|备用群|(?:QQ|Q)?\s*(?:[一二三四五六七八九十]|[1-9])\s*群|群\s*(?:[一二三四五六七八九十]|[1-9])|(?<![A-Za-z])QQ(?![A-Za-z]))""",
        RegexOption.IGNORE_CASE
    )
    private val QQ_GROUP_LABEL_REGEX = Regex(
        """(?:(?:QQ|Q)?\s*([一二三四五六七八九十]|[1-9])\s*群|群\s*([一二三四五六七八九十]|[1-9])|(通知群|交流群|活动群|咨询群|答疑群|报名群|参赛群|官方群|比赛群|竞赛群|志愿者群|工作群|主群|备用群|QQ群|Q群))""",
        RegexOption.IGNORE_CASE
    )
    private val QQ_NUMBER_CANDIDATE_REGEX = Regex("""(?<!\d)([1-9]\d{4,10})(?!\d)""")
    private val MOBILE_PHONE_REGEX = Regex("""^1[3-9]\d{9}$""")
    private val COMPACT_DATE_REGEX = Regex("""^(?:19|20)\d{6}$""")
    private val NON_QQ_PREFIX_REGEX = Regex("""(?:电话|手机|tel|vx|wx|微信|学号|工号|身份证|活动\s*id|activityid|密码|验证码)""", RegexOption.IGNORE_CASE)
    private val NON_QQ_SUFFIX_REGEX = Regex("""^\s*(?:年|月|日|人|名|元|块|次|分|秒|学时|学分)""")

    private fun normalizeQqGroupLabel(raw: String): String {
        val m = QQ_GROUP_LABEL_REGEX.findAll(raw).lastOrNull() ?: return ""
        val numBefore = m.groupValues[1]
        val numAfter = m.groupValues[2]
        val named = m.groupValues[3]
        val digitRaw = numBefore.ifEmpty { numAfter }
        if (digitRaw.isNotEmpty()) {
            val mapped = when (digitRaw) {
                "一" -> "1"; "二" -> "2"; "三" -> "3"; "四" -> "4"; "五" -> "5"
                "六" -> "6"; "七" -> "7"; "八" -> "8"; "九" -> "9"; "十" -> "10"
                else -> digitRaw
            }
            return "${mapped}群"
        }
        return when {
            named.equals("QQ群", ignoreCase = true) || named.equals("Q群", ignoreCase = true) -> ""
            else -> named
        }
    }

    fun extractQqGroups(text: String, excludeNumbers: Set<String> = emptySet()): List<QqGroupInfo> {
        if (text.isBlank()) return emptyList()
        val found = LinkedHashMap<String, String>()
        val cleanText = text.replace('：', ':').replace('，', ',')
        val matches = QQ_NUMBER_CANDIDATE_REGEX.findAll(cleanText).toList()
        var lastAcceptedEnd = -1
        var lastAcceptedLabel = ""

        for (m in matches) {
            val num = m.groupValues[1]
            val start = m.range.first
            val end = m.range.last + 1

            if (excludeNumbers.contains(num)) continue
            if (MOBILE_PHONE_REGEX.matches(num)) continue
            if (COMPACT_DATE_REGEX.matches(num)) continue

            val prevCh = if (start > 0) cleanText[start - 1] else ' '
            val nextCh = if (end < cleanText.length) cleanText[end] else ' '
            if (prevCh == '.' || nextCh == '.') continue

            val suffixWindow = cleanText.substring(end, minOf(cleanText.length, end + 6))
            if (NON_QQ_SUFFIX_REGEX.containsMatchIn(suffixWindow)) continue

            val sentenceStart = cleanText.lastIndexOfAny(charArrayOf('\n', '。', '；', ';', '！', '!', '？', '?'), (start - 1).coerceAtLeast(0))
                .let { if (it < 0) 0 else it + 1 }
            val lookbackStart = maxOf(sentenceStart, start - 36)
            val prefix = cleanText.substring(lookbackStart, start)

            val nonQqHit = NON_QQ_PREFIX_REGEX.findAll(prefix).lastOrNull()
            if (nonQqHit != null) {
                val afterNonQq = prefix.substring(nonQqHit.range.first)
                if (!QQ_GROUP_ANCHOR_REGEX.containsMatchIn(afterNonQq)) continue
            }

            val hasDirectAnchor = QQ_GROUP_ANCHOR_REGEX.containsMatchIn(prefix) ||
                Regex("""(?:^|[\s(,，:：【\[（])群\s*[:号]?\s*$""").containsMatchIn(prefix)

            val chainedGap = if (lastAcceptedEnd in 0..start) cleanText.substring(lastAcceptedEnd, start) else ""
            val isChainedFromPrev = lastAcceptedEnd in 0..start &&
                chainedGap.length <= 18 &&
                !chainedGap.contains('\n') &&
                Regex("""^[\s、,，/或&及|()（）【】\[\]:：A-Za-z\u4e00-\u9fa5]{0,18}$""").matches(chainedGap) &&
                (chainedGap.contains('、') || chainedGap.contains(',') || chainedGap.contains('/') ||
                    chainedGap.contains('或') || chainedGap.length <= 6 || QQ_GROUP_LABEL_REGEX.containsMatchIn(chainedGap))

            if (!hasDirectAnchor && !isChainedFromPrev) continue

            val labelWindowStart = maxOf(sentenceStart, start - 18)
            val labelSlice = cleanText.substring(labelWindowStart, start)
            var label = normalizeQqGroupLabel(labelSlice)
            if (label.isEmpty() && isChainedFromPrev &&
                !QQ_GROUP_LABEL_REGEX.containsMatchIn(chainedGap) &&
                lastAcceptedLabel.isNotEmpty()
            ) {
                label = lastAcceptedLabel
            }

            val existingLabel = found[num]
            if (existingLabel == null) {
                found[num] = label
            } else if (existingLabel.isEmpty() && label.isNotEmpty()) {
                found[num] = label
            }
            lastAcceptedEnd = end
            lastAcceptedLabel = label
        }

        return found.entries.map { QqGroupInfo(label = it.value, number = it.key) }
    }
}
