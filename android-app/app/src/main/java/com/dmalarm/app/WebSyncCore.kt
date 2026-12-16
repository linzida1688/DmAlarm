package com.dmalarm.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.EnumMap
import java.util.Locale
import java.util.concurrent.Executors

data class QrLoginChallenge(
    val url: String,
    val securityId: String,
    val qrType: String,
    val qrContent: String
)

sealed class RollPolingResult {
    object Pending : RollPolingResult()
    object Expired : RollPolingResult()
    data class Success(val token: String) : RollPolingResult()
    data class Error(val message: String) : RollPolingResult()
}

sealed class TokenCheckOutcome {
    data class Valid(val user: WebUserInfo) : TokenCheckOutcome()
    object ExplicitExpired : TokenCheckOutcome()
    data class TransientError(val message: String) : TokenCheckOutcome()
}

data class WebUserInfo(
    val userId: String,
    val name: String,
    val schoolId: String
)

data class WebActivityItem(
    val activityId: String,
    val title: String,
    val address: String,
    val activityStartMs: Long,
    val activityEndMs: Long,
    val signupStartMs: Long,
    val signupEndMs: Long,
    val status: String,
    val quota: String
)

data class WebActivityListPage(
    val rows: List<WebActivityItem>,
    val totalPages: Int,
    val totalRecords: Int,
    val authExpired: Boolean
)

data class WebDetailExtras(
    val credits: Double,
    val quota: String,
    val warnText: String,
    val intro: String,
    val imageUrls: List<String> = emptyList()
)

data class WebSyncOutcome(
    val ok: Boolean,
    val authExpired: Boolean = false,
    val notBound: Boolean = false,
    val enrolledSynced: Int = 0,
    val newAlarmsAdded: Int = 0,
    val newAlarmTitles: List<String> = emptyList(),
    val summary: String = "",
    val error: String = ""
)

object WebSyncParser {
    private val JSONP_REGEX = Regex("""^[a-zA-Z0-9_]+\(([\s\S]*)\)\s*;?\s*$""")
    private val STAFF_SCORE_REGEX = Regex("""工作人员|组织者|管理员|负责人|策划|主办""")
    private val HTML_TAG_REGEX = Regex("""<[^>]+>""")

    fun stripJsonp(raw: String): String {
        val trimmed = raw.trim()
        val m = JSONP_REGEX.matchEntire(trimmed)
        return if (m != null) m.groupValues[1].trim() else trimmed
    }

    fun isAuthExpiredCode(code: String): Boolean {
        val c = code.trim()
        return c == "400" || c == "401" || c == "90000019"
    }

    fun parseSecurityIdResponse(raw: String): QrLoginChallenge? {
        return try {
            val obj = JSONObject(stripJsonp(raw))
            if (!obj.optBoolean("success", false)) return null
            val res = obj.optJSONObject("result") ?: return null
            val url = res.optString("url").trim()
            val secId = res.optString("securityId").trim()
            val qrType = res.optString("qrType", "4").trim()
            if (url.isEmpty() || secId.isEmpty()) return null
            val sep = if (url.contains("?")) "&" else "?"
            val qrContent = JSONObject().apply {
                put("qrCode", "$url${sep}securityId=$secId")
                put("qrType", qrType)
            }.toString()
            QrLoginChallenge(url = url, securityId = secId, qrType = qrType, qrContent = qrContent)
        } catch (_: Exception) {
            null
        }
    }

    fun parseRollPolingResponse(raw: String): RollPolingResult {
        return try {
            val clean = stripJsonp(raw)
            if (!clean.startsWith("{")) return RollPolingResult.Error("响应格式异常")
            val obj = JSONObject(clean)
            val code = obj.optString("code", "")
            if (code == "500" || code == "90000017") {
                return RollPolingResult.Expired
            }
            val result = obj.optString("result", "").trim()
            if (result.isEmpty() || result == "dummy" || result == "null") {
                RollPolingResult.Pending
            } else {
                RollPolingResult.Success(result)
            }
        } catch (e: Exception) {
            RollPolingResult.Error(e.message ?: "解析失败")
        }
    }

    fun parseCheckTokenDetailed(raw: String): TokenCheckOutcome {
        return try {
            val clean = stripJsonp(raw)
            if (!clean.startsWith("{")) {
                return TokenCheckOutcome.TransientError("官网响应异常")
            }
            val obj = JSONObject(clean)
            val code = obj.optString("code", "").trim()
            if (isAuthExpiredCode(code)) {
                return TokenCheckOutcome.ExplicitExpired
            }
            if (!obj.optBoolean("success", false)) {
                val msg = obj.optJSONObject("result")?.optString("msg", "").orEmpty() +
                    obj.optString("msg", "")
                if (msg.contains("登录") || msg.contains("失效") || msg.contains("过期") || msg.contains("扫码")) {
                    return TokenCheckOutcome.ExplicitExpired
                }
                return TokenCheckOutcome.TransientError(msg.ifEmpty { "校验暂时失败" })
            }
            val res = obj.optJSONObject("result")
                ?: return TokenCheckOutcome.TransientError("响应缺少用户信息")
            val id = res.opt("id")?.toString()?.trim().orEmpty()
            if (id.isEmpty() || id == "null") {
                return TokenCheckOutcome.ExplicitExpired
            }
            val name = res.optString("name", "").trim()
            val schoolId = res.opt("schoolid")?.toString()?.trim()?.takeIf { it != "null" }.orEmpty()
            TokenCheckOutcome.Valid(WebUserInfo(userId = id, name = name, schoolId = schoolId))
        } catch (e: Exception) {
            TokenCheckOutcome.TransientError(e.message ?: "JSON 解析失败")
        }
    }

    fun parseCheckTokenResponse(raw: String): WebUserInfo? {
        return (parseCheckTokenDetailed(raw) as? TokenCheckOutcome.Valid)?.user
    }

    fun parseApiTimestamp(obj: JSONObject, key: String): Long {
        if (!obj.has(key) || obj.isNull(key)) return 0L
        val raw = obj.opt(key) ?: return 0L
        when (raw) {
            is Number -> {
                val v = raw.toLong()
                return when {
                    v >= 100_000_000_000L -> v
                    v >= 1_000_000_000L -> v * 1000L
                    else -> 0L
                }
            }
            else -> {
                val s = raw.toString().trim()
                if (s.isEmpty() || s == "null") return 0L
                s.toLongOrNull()?.let { n ->
                    return when {
                        n >= 100_000_000_000L -> n
                        n >= 1_000_000_000L -> n * 1000L
                        else -> 0L
                    }
                }
                val token = ShareTextParser.parseDateTimeToken(s)
                if (token != null) {
                    return ShareTextParser.parseLocalDateTime(token.first, token.second)
                }
                return 0L
            }
        }
    }

    fun parseActivityListResponse(raw: String): WebActivityListPage {
        val clean = stripJsonp(raw)
        if (!clean.startsWith("{")) {
            return WebActivityListPage(emptyList(), 0, 0, authExpired = true)
        }
        return try {
            val obj = JSONObject(clean)
            val code = obj.optString("code", "")
            if (isAuthExpiredCode(code)) {
                return WebActivityListPage(emptyList(), 0, 0, authExpired = true)
            }
            if (obj.has("success") && !obj.optBoolean("success", true)) {
                val msg = obj.optString("msg", "") + obj.optString("result", "")
                if (msg.contains("登录")) {
                    return WebActivityListPage(emptyList(), 0, 0, authExpired = true)
                }
            }
            val arr = obj.optJSONArray("rows") ?: JSONArray()
            val list = ArrayList<WebActivityItem>(arr.length())
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                val id = r.opt("id")?.toString()?.trim().orEmpty()
                val title = r.optString("name", "").trim()
                if (id.isEmpty() || id == "null" || title.isEmpty()) continue
                val addrRaw = r.optString("address", "").trim()
                val addr = if (addrRaw == "暂无" || addrRaw == "null") "" else addrRaw
                val joinNum = if (r.has("joinnum") && !r.isNull("joinnum")) r.optInt("joinnum", -1) else -1
                val maxNum = if (r.has("joinmaxnum") && !r.isNull("joinmaxnum")) r.optInt("joinmaxnum", -1) else -1
                val quota = if (joinNum >= 0) {
                    if (maxNum > 0) "$joinNum/$maxNum" else "$joinNum/不限"
                } else ""
                list.add(
                    WebActivityItem(
                        activityId = id,
                        title = title,
                        address = addr,
                        activityStartMs = parseApiTimestamp(r, "startdate"),
                        activityEndMs = parseApiTimestamp(r, "enddate"),
                        signupStartMs = parseApiTimestamp(r, "joinstartdate"),
                        signupEndMs = parseApiTimestamp(r, "joinenddate"),
                        status = r.opt("status")?.toString()?.trim().orEmpty(),
                        quota = quota
                    )
                )
            }
            val totalPages = obj.opt("total")?.toString()?.toIntOrNull() ?: 1
            val totalRecords = obj.opt("records")?.toString()?.toIntOrNull() ?: list.size
            WebActivityListPage(
                rows = list,
                totalPages = totalPages.coerceAtLeast(1),
                totalRecords = totalRecords,
                authExpired = false
            )
        } catch (_: Exception) {
            WebActivityListPage(emptyList(), 0, 0, authExpired = false)
        }
    }

    private data class ScoreCandidate(
        val value: Double,
        val quota: Int,
        val isParticipant: Boolean,
        val isStaff: Boolean
    )

    fun extractCreditsFromScoreArray(arr: JSONArray?): Double {
        if (arr == null || arr.length() == 0) return 0.0
        val candidates = ArrayList<ScoreCandidate>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val value = item.opt("unitcount")?.toString()?.trim()?.toDoubleOrNull() ?: 0.0
            if (value !in 0.5..30.0) continue
            val unit = item.optString("unit", "")
            val name = item.optString("name", "")
            val acc = item.optString("account_name", "")
            val typeName = item.optString("accountTypeName", "")
            val desc = "$name $acc $typeName $unit"
            val quota = item.opt("maxprovidecount")?.toString()?.trim()?.toIntOrNull() ?: -1
            val isStaff = STAFF_SCORE_REGEX.containsMatchIn(desc)
            val isPart = desc.contains("参与") || desc.contains("普通") || desc.contains("学生")
            candidates.add(ScoreCandidate(value, quota, isPart, isStaff))
        }
        if (candidates.isEmpty()) return 0.0

        val nonStaff = candidates.filterNot { it.isStaff }.ifEmpty { candidates }
        nonStaff.firstOrNull { it.isParticipant }?.let { return it.value }

        fun isCommonParticipant(v: Double): Boolean {
            return kotlin.math.abs(v - 2.0) < 0.01 ||
                kotlin.math.abs(v - 3.0) < 0.01 ||
                kotlin.math.abs(v - 9.0) < 0.01
        }
        fun isTypicalStaff(v: Double): Boolean {
            return kotlin.math.abs(v - 4.0) < 0.01 ||
                kotlin.math.abs(v - 10.0) < 0.01
        }

        return nonStaff.sortedWith(
            compareByDescending<ScoreCandidate> { isCommonParticipant(it.value) }
                .thenByDescending { !isTypicalStaff(it.value) }
                .thenByDescending { it.quota }
                .thenBy { it.value }
        ).first().value
    }

    fun parseActivityDetailResponse(raw: String): WebDetailExtras? {
        val clean = stripJsonp(raw)
        if (!clean.startsWith("{")) return null
        return try {
            val obj = JSONObject(clean)
            if (isAuthExpiredCode(obj.optString("code", ""))) return null
            val res = obj.optJSONObject("result") ?: return null
            val tipRaw = res.optString("jointip", "").ifEmpty { res.optString("joinTip", "") }
            val rawContent = res.optString("content", "")
            val tipClean = cleanHtmlIntro(tipRaw)
            val contentClean = cleanHtmlIntro(rawContent)
            val introClean = when {
                tipClean.isNotEmpty() && contentClean.isNotEmpty() ->
                    "【参与须知】\n$tipClean\n\n【活动介绍】\n$contentClean"
                tipClean.isNotEmpty() -> "【参与须知】\n$tipClean"
                else -> contentClean
            }.take(3000)
            val range = res.optString("joinrange", "")
            val joinMax = if (res.has("joinmaxnum") && !res.isNull("joinmaxnum")) res.optInt("joinmaxnum", -1) else -1
            val joinNum = if (res.has("joinnum") && !res.isNull("joinnum")) res.optInt("joinnum", -1) else -1
            val quota = if (joinNum >= 0) {
                if (joinMax > 0) "$joinNum/$joinMax" else "$joinNum/不限"
            } else if (joinMax > 0) {
                "限$joinMax"
            } else ""

            val scoreCredits = extractCreditsFromScoreArray(
                res.optJSONArray("listScore") ?: res.optJSONArray("listAchievement")
            )
            val fallbackCredits = if (scoreCredits > 0.0) scoreCredits else {
                ShareTextParser.extractCredits(introClean.split("。"), introClean, introClean)
            }
            val warn = ShareTextParser.analyzeWarnings(introClean, range, quota)
            val imageSet = LinkedHashSet<String>()
            collectImageUrlsFromAny(res.opt("listimg"), imageSet)
            collectImageUrlsFromAny(res.opt("activitypic"), imageSet)
            collectImageUrlsFromAny(res.opt("mainpic"), imageSet)
            collectImageUrlsFromAny(res.opt("imageUrl"), imageSet)
            collectImageUrlsFromAny(res.opt("imgurl"), imageSet)
            collectImageUrlsFromAny(res.opt("img"), imageSet)
            extractHtmlImgUrls(tipRaw, imageSet)
            extractHtmlImgUrls(rawContent, imageSet)
            WebDetailExtras(
                credits = fallbackCredits,
                quota = quota,
                warnText = warn.warnText,
                intro = introClean,
                imageUrls = imageSet.take(12)
            )
        } catch (_: Exception) {
            null
        }
    }

    private val HTML_IMG_SRC_REGEX = Regex("""<img[^>]+src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    private fun normalizeActivityImageUrl(rawUrl: String): String {
        var u = rawUrl.trim().trim('"', '\'').replace("\\/", "/")
        if (u.isEmpty() || u.equals("null", ignoreCase = true) || u.startsWith("data:", ignoreCase = true)) {
            return ""
        }
        if (u.startsWith("//")) u = "https:$u"
        else if (u.startsWith("/")) u = "https://www.5idream.net$u"
        if (!u.startsWith("http://", ignoreCase = true) && !u.startsWith("https://", ignoreCase = true)) {
            return ""
        }
        val lower = u.lowercase(Locale.US)
        if (lower.contains("zhanweifu.png") || lower.contains("uploading-icon.png")) {
            return ""
        }
        // Strip unsigned OSS thumbnail resize queries so QR codes render at original resolution
        val qIdx = u.indexOf('?')
        if (qIdx > 0) {
            val query = u.substring(qIdx + 1)
            val hasAuthSig = query.contains("Signature=", ignoreCase = true) ||
                query.contains("Expires=", ignoreCase = true) ||
                query.contains("OSSAccessKeyId=", ignoreCase = true)
            if (!hasAuthSig && query.contains("x-oss-process=", ignoreCase = true)) {
                u = u.substring(0, qIdx)
            }
        }
        return u
    }

    private fun extractHtmlImgUrls(rawHtml: String, out: LinkedHashSet<String>) {
        if (rawHtml.isBlank()) return
        for (m in HTML_IMG_SRC_REGEX.findAll(rawHtml)) {
            val norm = normalizeActivityImageUrl(m.groupValues[1])
            if (norm.isNotEmpty()) out.add(norm)
        }
    }

    private fun collectImageUrlsFromAny(value: Any?, out: LinkedHashSet<String>) {
        when (value) {
            null, JSONObject.NULL -> Unit
            is String -> {
                val trimmed = value.trim()
                if (trimmed.startsWith("[")) {
                    try {
                        collectImageUrlsFromAny(JSONArray(trimmed), out)
                        return
                    } catch (_: Exception) {
                    }
                } else if (trimmed.startsWith("{")) {
                    try {
                        collectImageUrlsFromAny(JSONObject(trimmed), out)
                        return
                    } catch (_: Exception) {
                    }
                }
                val norm = normalizeActivityImageUrl(trimmed)
                if (norm.isNotEmpty()) out.add(norm)
            }
            is JSONArray -> {
                for (i in 0 until value.length()) {
                    collectImageUrlsFromAny(value.opt(i), out)
                }
            }
            is JSONObject -> {
                for (key in listOf("url", "imgurl", "imgUrl", "imageUrl", "imageurl", "src", "path", "pic", "mainpic")) {
                    val v = value.optString(key, "").trim()
                    if (v.isNotEmpty() && v != "null") {
                        val norm = normalizeActivityImageUrl(v)
                        if (norm.isNotEmpty()) out.add(norm)
                    }
                }
            }
        }
    }

    private fun cleanHtmlIntro(rawHtml: String): String {
        if (rawHtml.isBlank()) return ""
        val decoded = rawHtml
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
        val withBreaks = decoded
            .replace(Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""</(?:p|div|li|tr|h[1-6])>""", RegexOption.IGNORE_CASE), "\n")
        return HTML_TAG_REGEX.replace(withBreaks, "")
            .replace(Regex("""[ \t]+"""), " ")
            .replace(Regex(""" *\n *"""), "\n")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    fun extractShareToken(url: String): String {
        return Regex("""[?&]share=([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
            .find(url)?.groupValues?.getOrNull(1).orEmpty()
    }

    fun parseApph5ShareContentResponse(raw: String, shareUrl: String = ""): ParsedActivity? {
        val clean = stripJsonp(raw)
        if (!clean.startsWith("{")) return null
        return try {
            val root = JSONObject(clean)
            if (root.optString("code") != "100") return null
            val data = root.optJSONObject("data") ?: return null
            val act = data.optJSONObject("activity") ?: return null

            val activityId = act.opt("activityId")?.toString()?.trim().orEmpty()
            val title = act.optString("activityName", "到梦空间活动").trim().ifEmpty { "到梦空间活动" }
            val address = act.optString("address", "").trim().let { if (it == "null" || it == "暂无") "" else it }
            val joinDateRaw = act.optString("joindate", "").trim()
            val startDateRaw = act.optString("startdate", "").trim()
            val contentRaw = act.optString("content", "")
            val joinTip = act.optString("joinTip", "")
            val range = act.optString("joinrangeText", "")
            val joinNum = if (act.has("joinNum") && !act.isNull("joinNum")) act.optInt("joinNum", 0) else 0
            val maxNumStr = act.opt("joinmaxnum")?.toString()?.trim().orEmpty().let { if (it == "null") "不限" else it }
            val quota = if (maxNumStr.isNotEmpty()) "$joinNum/$maxNumStr" else "$joinNum/不限"

            // Parse joindate & startdate cleanly via ShareTextParser synthetic lines
            val synthetic = buildString {
                append(title).append("\n")
                if (startDateRaw.isNotEmpty()) append("活动时间：").append(startDateRaw).append("\n")
                if (joinDateRaw.isNotEmpty()) append("报名时间：").append(joinDateRaw).append("\n")
                if (activityId.isNotEmpty()) append("活动ID：").append(activityId).append("\n")
                append("已报人数：").append(quota).append("\n")
                if (range.isNotEmpty()) append("参与范围：").append(range).append("\n")
                if (address.isNotEmpty()) append("活动地点：").append(address).append("\n")
                val cleanTip = cleanHtmlIntro(joinTip)
                val cleanBody = cleanHtmlIntro(contentRaw)
                append("活动介绍\n")
                if (cleanTip.isNotEmpty()) {
                    append("【参与须知】\n").append(cleanTip)
                    if (cleanBody.isNotEmpty()) append("\n\n【活动介绍】\n").append(cleanBody)
                } else {
                    append(cleanBody)
                }
            }
            val parsed = ShareTextParser.parseRenderedShareText(synthetic, shareUrl)
            val specialCredits = extractCreditsFromScoreArray(
                act.optJSONArray("specialList") ?: act.optJSONArray("listScore")
            )
            if (specialCredits > 0.0) {
                parsed.credits = specialCredits
            }
            val imageSet = LinkedHashSet<String>()
            collectImageUrlsFromAny(act.opt("activityImgSet"), imageSet)
            collectImageUrlsFromAny(act.opt("activityAttacheList"), imageSet)
            collectImageUrlsFromAny(act.opt("mainpic"), imageSet)
            collectImageUrlsFromAny(act.opt("imageUrl"), imageSet)
            extractHtmlImgUrls(joinTip, imageSet)
            extractHtmlImgUrls(contentRaw, imageSet)
            parsed.imageUrls = imageSet.take(12)
            parsed
        } catch (_: Exception) {
            null
        }
    }
}

class WebPortalHttp(
    initialToken: String = "",
    initialSchoolId: String = "",
    initialCookies: Map<String, String> = emptyMap()
) {
    private val cookies = LinkedHashMap<String, String>()

    init {
        for ((k, v) in initialCookies) {
            if (k.isNotBlank() && v.isNotBlank()) cookies[k] = v
        }
        if (initialToken.isNotBlank()) cookies["dmkj_web_token"] = initialToken.trim()
        if (initialSchoolId.isNotBlank()) cookies["schoolId"] = initialSchoolId.trim()
    }

    fun exportCookies(): Map<String, String> = LinkedHashMap(cookies)

    private fun cookieHeader(): String {
        return cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun captureCookies(conn: HttpURLConnection) {
        val headers = conn.headerFields ?: return
        for ((k, values) in headers) {
            if (k != null && k.equals("Set-Cookie", ignoreCase = true) && values != null) {
                for (raw in values) {
                    val firstPart = raw.substringBefore(';').trim()
                    val eqIdx = firstPart.indexOf('=')
                    if (eqIdx > 0) {
                        val cName = firstPart.substring(0, eqIdx).trim()
                        val cVal = firstPart.substring(eqIdx + 1).trim()
                        if (cVal.isNotEmpty() && !cVal.equals("deleted", ignoreCase = true)) {
                            cookies[cName] = cVal
                        }
                    }
                }
            }
        }
    }

    data class HttpResp(
        val code: Int,
        val body: String,
        val redirected: Boolean
    )

    private fun request(
        urlStr: String,
        method: String = "GET",
        form: Map<String, String>? = null
    ): HttpResp {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 12_000
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
            )
            setRequestProperty("Accept", "application/json, text/javascript, */*; q=0.01")
            setRequestProperty("Referer", "https://www.5idream.net/activity/myactivity.html")
            setRequestProperty("Origin", "https://www.5idream.net")
            setRequestProperty("X-Requested-With", "XMLHttpRequest")
            val ch = cookieHeader()
            if (ch.isNotEmpty()) setRequestProperty("Cookie", ch)
        }
        try {
            if (method == "POST") {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                val payload = form.orEmpty().entries.joinToString("&") {
                    "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
                }
                conn.outputStream.use { os ->
                    os.write(payload.toByteArray(Charsets.UTF_8))
                }
            }
            val code = conn.responseCode
            captureCookies(conn)
            if (code in 300..399) {
                return HttpResp(code, "", redirected = true)
            }
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else ""
            return HttpResp(code, body, redirected = false)
        } finally {
            conn.disconnect()
        }
    }

    fun fetchQrChallenge(): QrLoginChallenge? {
        val resp = request("https://www.5idream.net/scan_login/getSecurityId", "GET")
        if (resp.redirected || resp.code !in 200..299) return null
        return WebSyncParser.parseSecurityIdResponse(resp.body)
    }

    fun pollQrLogin(securityId: String): RollPolingResult {
        val cb = "dmcb_${System.currentTimeMillis()}"
        val url = "https://www.5idream.net/scan_login/rollPoling?securityId=${URLEncoder.encode(securityId, "UTF-8")}&callback=$cb"
        val resp = request(url, "POST")
        if (resp.code !in 200..299 || resp.redirected) {
            return RollPolingResult.Error("HTTP ${resp.code}")
        }
        return WebSyncParser.parseRollPolingResponse(resp.body)
    }

    fun verifyTokenDetailed(token: String): TokenCheckOutcome {
        cookies["dmkj_web_token"] = token.trim()
        val url = "https://www.5idream.net/token/checkToken?token=${URLEncoder.encode(token.trim(), "UTF-8")}"
        val resp = try {
            request(url, "GET")
        } catch (e: Exception) {
            return TokenCheckOutcome.TransientError(e.message ?: "网络连接超时")
        }
        if (resp.code == 401 || resp.code == 403) {
            return TokenCheckOutcome.ExplicitExpired
        }
        if (resp.redirected || resp.code !in 200..299) {
            return TokenCheckOutcome.TransientError("HTTP ${resp.code}")
        }
        val outcome = WebSyncParser.parseCheckTokenDetailed(resp.body)
        if (outcome is TokenCheckOutcome.Valid && outcome.user.schoolId.isNotEmpty()) {
            cookies["schoolId"] = outcome.user.schoolId
        }
        return outcome
    }

    fun verifyToken(token: String): WebUserInfo? {
        return (verifyTokenDetailed(token) as? TokenCheckOutcome.Valid)?.user
    }

    fun fetchActivityPage(path: String, userId: String, page: Int, rows: Int = 30): WebActivityListPage {
        val url = "https://www.5idream.net/$path"
        val resp = request(
            url,
            "POST",
            mapOf(
                "userid" to userId,
                "page" to page.toString(),
                "rows" to rows.toString()
            )
        )
        if (resp.redirected || resp.code == 401 || resp.code == 403) {
            return WebActivityListPage(emptyList(), 0, 0, authExpired = true)
        }
        if (resp.code !in 200..299) {
            return WebActivityListPage(emptyList(), 0, 0, authExpired = false)
        }
        return WebSyncParser.parseActivityListResponse(resp.body)
    }

    fun fetchActivityDetail(activityId: String): WebDetailExtras? {
        val resp = request(
            "https://www.5idream.net/activity/activity/activityrepublish",
            "POST",
            mapOf("activityId" to activityId)
        )
        if (resp.redirected || resp.code !in 200..299) return null
        return WebSyncParser.parseActivityDetailResponse(resp.body)
    }

    fun fetchApph5ShareContent(shareUrl: String): ParsedActivity? {
        val token = WebSyncParser.extractShareToken(shareUrl)
        if (token.isEmpty()) return null
        val resp = request(
            "https://apph5.5idream.net/apih5/share/content",
            "POST",
            mapOf("share" to token)
        )
        if (resp.redirected || resp.code !in 200..299) return null
        return WebSyncParser.parseApph5ShareContentResponse(resp.body, shareUrl)
    }
}

object QrBitmapHelper {
    fun generateQrBitmap(content: String, sizePx: Int = 640): Bitmap? {
        return try {
            val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
                put(EncodeHintType.CHARACTER_SET, "UTF-8")
                put(EncodeHintType.MARGIN, 3)
            }
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val w = matrix.width
            val h = matrix.height
            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                val offset = y * w
                for (x in 0 until w) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, w, 0, 0, w, h)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun saveQrToGallery(context: Context, bitmap: Bitmap): Uri? {
        return saveBitmapToGallery(
            context = context,
            bitmap = bitmap,
            filename = "dmkj_login_qr.png",
            description = "到梦空间扫码登录二维码",
            replacePrefix = "dmkj_login_%"
        )
    }

    fun saveBitmapToGallery(
        context: Context,
        bitmap: Bitmap,
        filename: String,
        description: String = "到梦抢号助手图片",
        replacePrefix: String? = null
    ): Uri? {
        return try {
            val resolver = context.contentResolver
            val lowerName = filename.lowercase(Locale.US)
            val isJpg = lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg")
            val mimeType = if (isJpg) "image/jpeg" else "image/png"
            val compressFormat = if (isJpg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
            if (Build.VERSION.SDK_INT >= 29) {
                if (!replacePrefix.isNullOrBlank()) {
                    try {
                        resolver.delete(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Images.Media.DISPLAY_NAME} LIKE ?",
                            arrayOf("%DmAlarm%", replacePrefix)
                        )
                    } catch (_: Exception) {
                    }
                }
                val cv = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/DmAlarm")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
                resolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(compressFormat, 95, out)
                }
                cv.clear()
                cv.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, cv, null, null)
                uri
            } else {
                @Suppress("DEPRECATION")
                val url = MediaStore.Images.Media.insertImage(resolver, bitmap, filename, description)
                if (url != null) Uri.parse(url) else null
            }
        } catch (_: Exception) {
            null
        }
    }
}

object WebSyncStorage {
    private const val KEY_TOKEN = "web_token"
    private const val KEY_USER_ID = "web_user_id"
    private const val KEY_USER_NAME = "web_user_name"
    private const val KEY_SCHOOL_ID = "web_school_id"
    private const val KEY_EXPIRED = "web_auth_expired"
    private const val KEY_NOTIFIED_EXPIRED = "web_auth_notified_expired"
    private const val KEY_AUTO_SYNC = "web_auto_sync"
    private const val KEY_LAST_SYNC_AT = "web_last_sync_at"
    private const val KEY_LAST_SYNC_MSG = "web_last_sync_msg"
    private const val KEY_COOKIES_JSON = "web_cookies_json"
    private const val KEY_LAST_KEEPALIVE_AT = "web_last_keepalive_at"
    private const val KEY_NOTIFY_EXPIRED = "web_notify_expired"

    private fun prefs(context: Context) =
        context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)

    fun getToken(context: Context): String = prefs(context).getString(KEY_TOKEN, "") ?: ""
    fun getUserId(context: Context): String = prefs(context).getString(KEY_USER_ID, "") ?: ""
    fun getUserName(context: Context): String = prefs(context).getString(KEY_USER_NAME, "") ?: ""
    fun getSchoolId(context: Context): String = prefs(context).getString(KEY_SCHOOL_ID, "") ?: ""
    fun isExpired(context: Context): Boolean = prefs(context).getBoolean(KEY_EXPIRED, false)
    fun hasNotifiedExpired(context: Context): Boolean = prefs(context).getBoolean(KEY_NOTIFIED_EXPIRED, false)
    fun isAutoSyncEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_SYNC, true)
    fun getLastSyncAt(context: Context): Long = prefs(context).getLong(KEY_LAST_SYNC_AT, 0L)
    fun getLastSyncMsg(context: Context): String = prefs(context).getString(KEY_LAST_SYNC_MSG, "") ?: ""
    fun getLastKeepAliveAt(context: Context): Long = prefs(context).getLong(KEY_LAST_KEEPALIVE_AT, 0L)
    fun isNotifyOnExpiredEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_NOTIFY_EXPIRED, true)

    fun setNotifyOnExpiredEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_NOTIFY_EXPIRED, enabled).apply()
    }

    fun getCookiesMap(context: Context): Map<String, String> {
        val raw = prefs(context).getString(KEY_COOKIES_JSON, "{}") ?: "{}"
        val out = LinkedHashMap<String, String>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "")
                if (k.isNotBlank() && v.isNotBlank()) out[k] = v
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun updateCookiesFromClient(context: Context, cookies: Map<String, String>) {
        if (cookies.isEmpty()) return
        val obj = JSONObject()
        for ((k, v) in cookies) {
            if (k.isNotBlank() && v.isNotBlank()) obj.put(k, v)
        }
        val editor = prefs(context).edit().putString(KEY_COOKIES_JSON, obj.toString())
        val rotatedToken = cookies["dmkj_web_token"]?.trim().orEmpty()
        if (rotatedToken.isNotEmpty()) {
            editor.putString(KEY_TOKEN, rotatedToken)
        }
        editor.apply()
    }

    fun saveKeepAliveAt(context: Context, atMs: Long) {
        prefs(context).edit().putLong(KEY_LAST_KEEPALIVE_AT, atMs).apply()
    }

    fun setAutoSyncEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_SYNC, enabled).apply()
        if (enabled && getToken(context).isNotEmpty()) {
            WebSyncScheduler.ensureScheduled(context)
        } else if (!enabled) {
            WebSyncScheduler.cancel(context)
        }
    }

    fun saveSession(
        context: Context,
        token: String,
        user: WebUserInfo,
        cookies: Map<String, String> = emptyMap()
    ) {
        val mergedCookies = LinkedHashMap<String, String>(getCookiesMap(context))
        for ((k, v) in cookies) {
            if (k.isNotBlank() && v.isNotBlank()) mergedCookies[k] = v
        }
        mergedCookies["dmkj_web_token"] = token.trim()
        if (user.schoolId.isNotBlank()) mergedCookies["schoolId"] = user.schoolId
        val cookieObj = JSONObject()
        for ((k, v) in mergedCookies) {
            cookieObj.put(k, v)
        }
        prefs(context).edit()
            .putString(KEY_TOKEN, token.trim())
            .putString(KEY_USER_ID, user.userId)
            .putString(KEY_USER_NAME, user.name)
            .putString(KEY_SCHOOL_ID, user.schoolId)
            .putString(KEY_COOKIES_JSON, cookieObj.toString())
            .putBoolean(KEY_EXPIRED, false)
            .putBoolean(KEY_NOTIFIED_EXPIRED, false)
            .apply()
        if (isAutoSyncEnabled(context)) {
            WebSyncScheduler.ensureScheduled(context)
        }
    }

    fun markExpired(context: Context, notified: Boolean) {
        prefs(context).edit()
            .putBoolean(KEY_EXPIRED, true)
            .putBoolean(KEY_NOTIFIED_EXPIRED, notified)
            .putString(KEY_LAST_SYNC_MSG, "登录已到期，本地已存活动与闹钟保留不变")
            .apply()
        WebSyncScheduler.cancelKeepAliveAlarm(context)
    }

    fun saveSyncResult(context: Context, atMs: Long, msg: String) {
        prefs(context).edit()
            .putBoolean(KEY_EXPIRED, false)
            .putBoolean(KEY_NOTIFIED_EXPIRED, false)
            .putLong(KEY_LAST_SYNC_AT, atMs)
            .putLong(KEY_LAST_KEEPALIVE_AT, atMs)
            .putString(KEY_LAST_SYNC_MSG, msg)
            .apply()
    }

    fun clearSession(context: Context) {
        prefs(context).edit()
            .remove(KEY_TOKEN)
            .remove(KEY_USER_ID)
            .remove(KEY_USER_NAME)
            .remove(KEY_SCHOOL_ID)
            .remove(KEY_COOKIES_JSON)
            .putBoolean(KEY_EXPIRED, false)
            .putBoolean(KEY_NOTIFIED_EXPIRED, false)
            .putLong(KEY_LAST_SYNC_AT, 0L)
            .putLong(KEY_LAST_KEEPALIVE_AT, 0L)
            .putString(KEY_LAST_SYNC_MSG, "")
            .apply()
        WebSyncScheduler.cancel(context)
    }

    fun formatTimeShort(ms: Long): String {
        if (ms <= 0L) return "未同步"
        return SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(ms))
    }
}

object WebSyncEngine {
    private val syncLock = Any()
    private val bgExecutor = Executors.newSingleThreadExecutor()

    fun syncAsync(context: Context, isBackground: Boolean, onDone: (WebSyncOutcome) -> Unit) {
        val appCtx = context.applicationContext
        bgExecutor.execute {
            val outcome = syncNow(appCtx, isBackground)
            onDone(outcome)
        }
    }

    fun runKeepAliveOrSyncAsync(context: Context, onDone: () -> Unit) {
        val appCtx = context.applicationContext
        bgExecutor.execute {
            try {
                val now = System.currentTimeMillis()
                val lastSync = WebSyncStorage.getLastSyncAt(appCtx)
                if (now - lastSync >= 25 * 60_000L || lastSync <= 0L) {
                    syncNow(appCtx, isBackground = true)
                } else {
                    keepAlivePingNow(appCtx)
                }
            } catch (_: Exception) {
            } finally {
                onDone()
            }
        }
    }

    private fun keepAlivePingNow(context: Context) {
        synchronized(syncLock) {
            val token = WebSyncStorage.getToken(context)
            if (token.isEmpty() || WebSyncStorage.isExpired(context)) return
            val client = WebPortalHttp(
                token,
                WebSyncStorage.getSchoolId(context),
                WebSyncStorage.getCookiesMap(context)
            )
            when (val res = client.verifyTokenDetailed(token)) {
                is TokenCheckOutcome.Valid -> {
                    // Touch an authenticated controller endpoint with 1 row to refresh sliding server session if supported
                    val pingPage = try {
                        client.fetchActivityPage("activity/activity/myjoin", res.user.userId, 1, 1)
                    } catch (_: Exception) {
                        null
                    }
                    if (pingPage?.authExpired == true) {
                        handleAuthExpired(context)
                    } else {
                        val latestCookies = client.exportCookies()
                        val latestTok = latestCookies["dmkj_web_token"]?.ifBlank { token } ?: token
                        WebSyncStorage.saveSession(context, latestTok, res.user, latestCookies)
                        WebSyncStorage.saveKeepAliveAt(context, System.currentTimeMillis())
                    }
                }
                is TokenCheckOutcome.ExplicitExpired -> {
                    handleAuthExpired(context)
                }
                is TokenCheckOutcome.TransientError -> {
                    // Network hiccup: preserve login state and existing synced items untouched
                }
            }
        }
    }

    fun syncNow(context: Context, isBackground: Boolean): WebSyncOutcome {
        synchronized(syncLock) {
            val token = WebSyncStorage.getToken(context)
            if (token.isEmpty()) {
                return WebSyncOutcome(ok = false, notBound = true, error = "尚未绑定到梦网页账号")
            }

            return try {
                val client = WebPortalHttp(
                    token,
                    WebSyncStorage.getSchoolId(context),
                    WebSyncStorage.getCookiesMap(context)
                )
                val checkRes = when (val first = client.verifyTokenDetailed(token)) {
                    is TokenCheckOutcome.TransientError -> client.verifyTokenDetailed(token)
                    else -> first
                }
                val user = when (checkRes) {
                    is TokenCheckOutcome.Valid -> checkRes.user
                    is TokenCheckOutcome.ExplicitExpired -> {
                        handleAuthExpired(context)
                        return WebSyncOutcome(
                            ok = false,
                            authExpired = true,
                            error = "到梦网页登录已到期，已有本地活动与闹钟不受影响，请重新扫码续期"
                        )
                    }
                    is TokenCheckOutcome.TransientError -> {
                        return WebSyncOutcome(
                            ok = false,
                            authExpired = false,
                            error = "网络波动暂未连上到梦官网（${checkRes.message}），本地活动保持不变"
                        )
                    }
                }

                WebSyncStorage.saveSession(context, token, user, client.exportCookies())
                val now = System.currentTimeMillis()
                val localRecords = AlarmStorage.listRecords(context)
                val existingById = localRecords.associateBy { it.id }

                var detailQuotaRemaining = 20
                var enrolledSynced = 0
                val newlyAlarmed = ArrayList<String>()

                // 1. Sync "我报名的" (myjoin) directly into schedule with enrolled = true
                val enrolledIdSet = HashSet<String>()
                var joinPage = 1
                while (joinPage <= 4) {
                    val pageData = client.fetchActivityPage("activity/activity/myjoin", user.userId, joinPage, 30)
                    if (pageData.authExpired) {
                        handleAuthExpired(context)
                        return WebSyncOutcome(ok = false, authExpired = true, error = "到梦网页登录已过期，请重新扫码续期")
                    }
                    if (pageData.rows.isEmpty()) break

                    var recentOrActiveInPage = false
                    for (row in pageData.rows) {
                        val isEnded = row.status == "6" ||
                            (row.activityStartMs > 0L &&
                                ShareTextParser.effectiveEndAt(row.activityStartMs, row.activityEndMs) < now - 2L * 3_600_000L &&
                                row.signupStartMs <= now)
                        if (!isEnded) recentOrActiveInPage = true
                        if (isEnded) continue

                        val canonicalId = resolveTargetId(context, row)
                        enrolledIdSet.add(canonicalId)
                        if (AlarmStorage.isDismissedWebItem(context, canonicalId)) {
                            continue
                        }
                        val oldRec = existingById[canonicalId]

                        var extras: WebDetailExtras? = null
                        val needDetail = oldRec == null || oldRec.credits <= 0.0 || oldRec.intro.isBlank() || !oldRec.imagesFetched
                        if (needDetail && detailQuotaRemaining > 0) {
                            detailQuotaRemaining--
                            extras = client.fetchActivityDetail(row.activityId)
                        }

                        val actStr = if (row.activityStartMs > 0L) {
                            ShareTextParser.formatSlotHeader(row.activityStartMs, row.activityEndMs, now)
                        } else ""
                        val signupStr = if (row.signupStartMs > 0L) ShareTextParser.formatDateTime(row.signupStartMs) else ""
                        val webDetailUrl = "https://www.5idream.net/activity/activitydetail.html?activityid=${row.activityId}"

                        AlarmStorage.mergeSyncedActivity(
                            context = context,
                            id = canonicalId,
                            title = row.title,
                            activityTime = actStr,
                            activityStartAt = row.activityStartMs,
                            activityEndAt = row.activityEndMs,
                            location = row.address,
                            signupTime = signupStr,
                            quota = extras?.quota?.ifEmpty { row.quota } ?: row.quota,
                            credits = extras?.credits ?: 0.0,
                            warnText = extras?.warnText ?: "",
                            webUrl = webDetailUrl,
                            enrolled = true,
                            checkedIn = null,
                            source = "web_join",
                            activityStatus = row.status,
                            intro = extras?.intro.orEmpty(),
                            imageUrls = extras?.imageUrls.orEmpty(),
                            imagesFetched = extras != null
                        )
                        if (oldRec != null && oldRec.source == "web_focuse" && oldRec.hasAlarm && !oldRec.fired && oldRec.triggerAt > now) {
                            AlarmHelper.cancelSignupAlarmOnly(context, canonicalId)
                        }
                        enrolledSynced++

                        val updated = AlarmStorage.getRaw(context, canonicalId)
                        if (updated != null &&
                            row.activityStartMs - AlarmConstants.PRE_ACTIVITY_OFFSET_MS > now &&
                            !updated.optBoolean("checkinReminderIgnored", false) &&
                            !updated.optBoolean("checkinReminderEnabled", false)
                        ) {
                            val actEnd = ShareTextParser.effectiveEndAt(row.activityStartMs, row.activityEndMs)
                            val hasSlotPreConflict = AlarmStorage.listRecords(context).any { other ->
                                other.id != canonicalId && other.id != "test_alarm_once" &&
                                    other.checkinReminderEnabled && other.activityStartAt > 0L &&
                                    ShareTextParser.effectiveEndAt(other.activityStartAt, other.activityEndAt) > row.activityStartMs &&
                                    other.activityStartAt < actEnd
                            }
                            if (!hasSlotPreConflict) {
                                AlarmHelper.schedulePreActivityReminder(context, canonicalId)
                            }
                        }
                    }

                    if (!recentOrActiveInPage || joinPage >= pageData.totalPages) break
                    joinPage++
                }

                // 2. Sync "我关注的" (myfocuse): status == "2" (规划中) or upcoming signupStartMs > now -> auto schedule alarm
                //    Also track all currently favorited IDs so unfavorited items cancel their stale alarms cleanly.
                val focusedIdSet = HashSet<String>()
                var focuseCompletedCleanly = false
                var focusePage = 1
                while (focusePage <= 6) {
                    val pageData = client.fetchActivityPage("activity/activity/myfocuse", user.userId, focusePage, 30)
                    if (pageData.authExpired) {
                        handleAuthExpired(context)
                        return WebSyncOutcome(ok = false, authExpired = true, error = "到梦网页登录已过期，请重新扫码续期")
                    }
                    if (pageData.rows.isEmpty()) {
                        focuseCompletedCleanly = true
                        break
                    }

                    for (row in pageData.rows) {
                        val canonicalId = resolveTargetId(context, row)
                        focusedIdSet.add(canonicalId)
                        val isPlanningOrUpcoming = (row.status == "2" || row.signupStartMs > now) && row.signupStartMs > now
                        if (!isPlanningOrUpcoming) continue

                        val oldRec = AlarmStorage.listRecords(context).firstOrNull { it.id == canonicalId }
                        if (oldRec?.enrolled == true || enrolledIdSet.contains(canonicalId)) {
                            continue
                        }
                        if (AlarmStorage.isDismissedWebItem(context, canonicalId) ||
                            AlarmStorage.isDismissedWebAlarm(context, canonicalId, row.signupStartMs)
                        ) {
                            continue
                        }

                        var extras: WebDetailExtras? = null
                        if ((oldRec == null || oldRec.credits <= 0.0 || oldRec.intro.isBlank() || !oldRec.imagesFetched) && detailQuotaRemaining > 0) {
                            detailQuotaRemaining--
                            extras = client.fetchActivityDetail(row.activityId)
                        }

                        val actStr = if (row.activityStartMs > 0L) {
                            ShareTextParser.formatSlotHeader(row.activityStartMs, row.activityEndMs, now)
                        } else ""
                        val signupStr = ShareTextParser.formatDateTime(row.signupStartMs)
                        val webDetailUrl = "https://www.5idream.net/activity/activitydetail.html?activityid=${row.activityId}"

                        val alreadyHasSameAlarm = oldRec != null && oldRec.hasAlarm && !oldRec.fired &&
                            kotlin.math.abs(oldRec.triggerAt - row.signupStartMs) < 60_000L

                        if (alreadyHasSameAlarm) {
                            AlarmStorage.mergeSyncedActivity(
                                context = context,
                                id = canonicalId,
                                title = row.title,
                                activityTime = actStr,
                                activityStartAt = row.activityStartMs,
                                activityEndAt = row.activityEndMs,
                                location = row.address,
                                signupTime = signupStr,
                                quota = extras?.quota?.ifEmpty { row.quota } ?: row.quota,
                                credits = extras?.credits ?: 0.0,
                                warnText = extras?.warnText ?: "",
                                webUrl = webDetailUrl,
                                enrolled = null,
                                checkedIn = null,
                                source = "web_focuse",
                                activityStatus = row.status,
                                intro = extras?.intro.orEmpty(),
                                imageUrls = extras?.imageUrls.orEmpty(),
                                imagesFetched = extras != null
                            )
                        } else {
                            val schRes = AlarmHelper.scheduleAlarm(
                                context = context,
                                id = canonicalId,
                                triggerAt = row.signupStartMs,
                                title = row.title,
                                signupTime = signupStr,
                                quota = extras?.quota?.ifEmpty { row.quota } ?: row.quota,
                                shareUrl = oldRec?.shareUrl.orEmpty(),
                                warnText = extras?.warnText.orEmpty(),
                                activityTime = actStr,
                                activityStartAt = row.activityStartMs,
                                activityEndAt = row.activityEndMs,
                                location = row.address,
                                enrolled = false,
                                credits = extras?.credits ?: (oldRec?.credits ?: 0.0),
                                webUrl = webDetailUrl,
                                source = "web_focuse",
                                activityStatus = row.status,
                                intro = extras?.intro.orEmpty(),
                                imageUrls = extras?.imageUrls ?: oldRec?.imageUrls.orEmpty(),
                                imagesFetched = (extras != null) || (oldRec?.imagesFetched == true)
                            )
                            if (schRes.ok) {
                                newlyAlarmed.add(row.title)
                                if (AlarmStorage.isCalendarSyncEnabled(context) &&
                                    context.checkSelfPermission("android.permission.WRITE_CALENDAR") == PackageManager.PERMISSION_GRANTED
                                ) {
                                    AlarmHelper.addCalendarReminder(
                                        context = context,
                                        title = "【抢到梦】${row.title}",
                                        desc = "报名时间：$signupStr\n活动时间：$actStr\n地点：${row.address.ifEmpty { "见详情" }}",
                                        triggerAt = row.signupStartMs,
                                        allowIntentFallback = false
                                    )
                                }
                            }
                        }
                    }

                    if (focusePage >= pageData.totalPages) {
                        focuseCompletedCleanly = true
                        break
                    }
                    focusePage++
                }

                var unfavoritedCancelled = 0
                if (focuseCompletedCleanly) {
                    for (rec in AlarmStorage.listRecords(context)) {
                        if (rec.id == "test_alarm_once") continue
                        if (rec.source == "web_focuse" &&
                            !rec.enrolled &&
                            !enrolledIdSet.contains(rec.id) &&
                            !focusedIdSet.contains(rec.id)
                        ) {
                            if (AlarmHelper.cancelUnfavoritedWebAlarm(context, rec.id)) {
                                unfavoritedCancelled++
                            }
                        }
                    }
                }

                // 3. Sync "我签到的" (mycheckin):
                // - 等待中(4)/进行中(5) 同样确保收入活动规划（且不提前误标“已签到”）
                // - 已结束(6) 或实际开始后已确认记录再标记 checkedIn = true
                var checkinPageNum = 1
                while (checkinPageNum <= 2) {
                    val checkinPage = client.fetchActivityPage("activity/activity/mycheckin", user.userId, checkinPageNum, 30)
                    if (checkinPage.authExpired || checkinPage.rows.isEmpty()) break

                    val existingMap = AlarmStorage.listRecords(context).associateBy { it.id }
                    for (row in checkinPage.rows) {
                        val isEnded = row.status == "6" ||
                            (row.activityStartMs > 0L &&
                                ShareTextParser.effectiveEndAt(row.activityStartMs, row.activityEndMs) < now - 2L * 3_600_000L &&
                                row.signupStartMs <= now)
                        if (isEnded) continue

                        val cid = resolveTargetId(context, row)
                        if (AlarmStorage.isDismissedWebItem(context, cid)) continue

                        val oldRec = existingMap[cid]
                        if (row.status == "4" || row.status == "5") {
                            var extras: WebDetailExtras? = null
                            if ((oldRec == null || oldRec.intro.isBlank() || oldRec.credits <= 0.0 || !oldRec.imagesFetched) && detailQuotaRemaining > 0) {
                                detailQuotaRemaining--
                                extras = client.fetchActivityDetail(row.activityId)
                            }
                            val actStr = if (row.activityStartMs > 0L) {
                                ShareTextParser.formatSlotHeader(row.activityStartMs, row.activityEndMs, now)
                            } else ""
                            val signupStr = if (row.signupStartMs > 0L) ShareTextParser.formatDateTime(row.signupStartMs) else ""
                            val webDetailUrl = "https://www.5idream.net/activity/activitydetail.html?activityid=${row.activityId}"
                            AlarmStorage.mergeSyncedActivity(
                                context = context,
                                id = cid,
                                title = row.title,
                                activityTime = actStr,
                                activityStartAt = row.activityStartMs,
                                activityEndAt = row.activityEndMs,
                                location = row.address,
                                signupTime = signupStr,
                                quota = extras?.quota?.ifEmpty { row.quota } ?: row.quota,
                                credits = extras?.credits ?: 0.0,
                                warnText = extras?.warnText ?: "",
                                webUrl = webDetailUrl,
                                enrolled = true,
                                checkedIn = null,
                                source = "web_checkin",
                                activityStatus = row.status,
                                intro = extras?.intro.orEmpty(),
                                imageUrls = extras?.imageUrls.orEmpty(),
                                imagesFetched = extras != null
                            )
                            val updated = AlarmStorage.getRaw(context, cid)
                            if (updated != null &&
                                row.activityStartMs - AlarmConstants.PRE_ACTIVITY_OFFSET_MS > now &&
                                !updated.optBoolean("checkinReminderIgnored", false) &&
                                !updated.optBoolean("checkinReminderEnabled", false)
                            ) {
                                val actEnd = ShareTextParser.effectiveEndAt(row.activityStartMs, row.activityEndMs)
                                val hasSlotPreConflict = AlarmStorage.listRecords(context).any { other ->
                                    other.id != cid && other.id != "test_alarm_once" &&
                                        other.checkinReminderEnabled && other.activityStartAt > 0L &&
                                        ShareTextParser.effectiveEndAt(other.activityStartAt, other.activityEndAt) > row.activityStartMs &&
                                        other.activityStartAt < actEnd
                                }
                                if (!hasSlotPreConflict) {
                                    AlarmHelper.schedulePreActivityReminder(context, cid)
                                }
                            }
                        }
                    }
                    if (checkinPageNum >= checkinPage.totalPages) break
                    checkinPageNum++
                }

                val prunedEnded = AlarmStorage.pruneEndedRecords(context, now)
                val cancelPart = if (unfavoritedCancelled > 0) " · 同步取消 $unfavoritedCancelled 个退藏闹钟" else ""
                val prunePart = if (prunedEnded > 0) " · 自动清理 $prunedEnded 项已结束活动" else ""
                val msg = if (newlyAlarmed.isNotEmpty()) {
                    "同步成功 · 已报名 $enrolledSynced 项，新增 ${newlyAlarmed.size} 个收藏闹钟$cancelPart$prunePart"
                } else {
                    "同步成功 · 已报名 $enrolledSynced 项，收藏待抢均已监控$cancelPart$prunePart"
                }
                WebSyncStorage.updateCookiesFromClient(context, client.exportCookies())
                WebSyncStorage.saveSyncResult(context, now, msg)

                if (isBackground && newlyAlarmed.isNotEmpty()) {
                    sendSyncNotification(
                        context = context,
                        notifId = 9602,
                        title = "已为 ${newlyAlarmed.size} 个新收藏活动定好闹钟",
                        body = newlyAlarmed.take(3).joinToString("、") + if (newlyAlarmed.size > 3) " 等" else "",
                        openWebLogin = false
                    )
                }

                WebSyncOutcome(
                    ok = true,
                    enrolledSynced = enrolledSynced,
                    newAlarmsAdded = newlyAlarmed.size,
                    newAlarmTitles = newlyAlarmed,
                    summary = msg
                )
            } catch (e: Exception) {
                val err = "同步失败：${e.message ?: "网络异常"}"
                WebSyncOutcome(ok = false, error = err)
            }
        }
    }

    private fun resolveTargetId(context: Context, row: WebActivityItem): String {
        val canonical = "act_${row.activityId}"
        if (AlarmStorage.getRaw(context, canonical) != null) return canonical
        val signupStr = if (row.signupStartMs > 0L) ShareTextParser.formatDateTime(row.signupStartMs) else ""
        val dup = AlarmStorage.findDuplicate(
            context = context,
            id = canonical,
            title = row.title,
            signupTime = signupStr,
            triggerAt = row.signupStartMs,
            shareUrl = ""
        )
        return if (dup != null && dup.id.startsWith("dm_")) dup.id else canonical
    }

    private fun handleAuthExpired(context: Context) {
        val alreadyNotified = WebSyncStorage.hasNotifiedExpired(context)
        WebSyncStorage.markExpired(context, notified = true)
        if (!alreadyNotified && WebSyncStorage.isNotifyOnExpiredEnabled(context)) {
            sendSyncNotification(
                context = context,
                notifId = 9601,
                title = "到梦网页授权已到期",
                body = "已定闹钟和行程均正常生效，如需同步新收藏请点此扫码续期",
                openWebLogin = true
            )
        }
    }

    private fun sendSyncNotification(
        context: Context,
        notifId: Int,
        title: String,
        body: String,
        openWebLogin: Boolean
    ) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= 26) {
                val ch = NotificationChannel(
                    AlarmConstants.SYNC_CHANNEL_ID,
                    AlarmConstants.SYNC_CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "后台同步到梦收藏与登录过期预警"
                }
                nm.createNotificationChannel(ch)
            }
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                if (openWebLogin) putExtra(AlarmConstants.EXTRA_OPEN_WEB_LOGIN, true)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pi = PendingIntent.getActivity(context, notifId, intent, flags)

            @Suppress("DEPRECATION")
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(context, AlarmConstants.SYNC_CHANNEL_ID)
            } else {
                Notification.Builder(context)
            }
            builder
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(pi)
                .setAutoCancel(true)
            nm.notify(notifId, builder.build())
        } catch (_: Exception) {
        }
    }
}

object WebSyncScheduler {
    private const val JOB_ID = 9530
    private const val KEEPALIVE_REQ_CODE = 9531
    private const val KEEPALIVE_INTERVAL_MS = 12 * 60_000L

    private fun keepAlivePending(context: Context, create: Boolean): PendingIntent? {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmConstants.ACTION_WEB_KEEPALIVE
        }
        val baseFlags = if (create) PendingIntent.FLAG_UPDATE_CURRENT else PendingIntent.FLAG_NO_CREATE
        val flags = baseFlags or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(context, KEEPALIVE_REQ_CODE, intent, flags)
    }

    fun scheduleNextKeepAliveAlarm(context: Context) {
        if (WebSyncStorage.getToken(context).isEmpty() ||
            !WebSyncStorage.isAutoSyncEnabled(context) ||
            WebSyncStorage.isExpired(context)
        ) {
            cancelKeepAliveAlarm(context)
            return
        }
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pi = keepAlivePending(context, create = true) ?: return
            val triggerAt = System.currentTimeMillis() + KEEPALIVE_INTERVAL_MS
            val canExact = if (Build.VERSION.SDK_INT >= 31) {
                try {
                    am.canScheduleExactAlarms()
                } catch (_: Exception) {
                    false
                }
            } else {
                true
            }
            if (canExact) {
                if (Build.VERSION.SDK_INT >= 23) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                } else {
                    am.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            } else {
                if (Build.VERSION.SDK_INT >= 23) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                } else {
                    am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            }
        } catch (_: Exception) {
        }
    }

    fun cancelKeepAliveAlarm(context: Context) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val pi = keepAlivePending(context, create = false)
            if (pi != null) {
                am?.cancel(pi)
                pi.cancel()
            }
        } catch (_: Exception) {
        }
    }

    fun ensureScheduled(context: Context) {
        if (WebSyncStorage.getToken(context).isEmpty() ||
            !WebSyncStorage.isAutoSyncEnabled(context) ||
            WebSyncStorage.isExpired(context)
        ) {
            return
        }
        if (keepAlivePending(context, create = false) == null) {
            scheduleNextKeepAliveAlarm(context)
        }
        try {
            val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            val existing = js.allPendingJobs.any { it.id == JOB_ID }
            if (existing) return

            val job = JobInfo.Builder(JOB_ID, ComponentName(context, WebSyncJobService::class.java))
                .setPeriodic(15 * 60_000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
            js.schedule(job)
        } catch (_: Exception) {
        }
    }

    fun cancel(context: Context) {
        cancelKeepAliveAlarm(context)
        try {
            val js = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            js.cancel(JOB_ID)
        } catch (_: Exception) {
        }
    }
}

class WebSyncJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        if (WebSyncStorage.getToken(this).isEmpty() || !WebSyncStorage.isAutoSyncEnabled(this)) {
            return false
        }
        WebSyncEngine.syncAsync(this, isBackground = true) {
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        return false
    }
}
