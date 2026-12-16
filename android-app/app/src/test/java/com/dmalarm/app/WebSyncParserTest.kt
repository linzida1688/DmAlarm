package com.dmalarm.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSyncParserTest {

    @Test
    fun parseSecurityIdAndRollPolingWorkForPendingExpiredAndSuccess() {
        val secJson = """{"result":{"qrType":"4","securityId":"44838683f6e542b4a1914df5473adf71","url":"https://www.5idream.net/scan_login/updateSecurityIdAndUid"},"code":"100","success":true}"""
        val challenge = WebSyncParser.parseSecurityIdResponse(secJson)
        assertNotNull(challenge)
        assertEquals("44838683f6e542b4a1914df5473adf71", challenge!!.securityId)
        assertTrue(challenge.qrContent.contains("https://www.5idream.net/scan_login/updateSecurityIdAndUid?securityId=44838683f6e542b4a1914df5473adf71"))
        assertTrue(challenge.qrContent.contains("\"qrType\":\"4\""))

        val jsonpPending = """dmcb_123({"code":"100","result":"dummy","success":true});"""
        assertTrue(WebSyncParser.parseRollPolingResponse(jsonpPending) is RollPolingResult.Pending)

        val jsonpExpired = """dmcb_123({"code":"90000017","result":"expired","success":false})"""
        assertTrue(WebSyncParser.parseRollPolingResponse(jsonpExpired) is RollPolingResult.Expired)

        val jsonpOk = """dmcb_123({"code":"100","result":"tk_abc_123456","success":true})"""
        val okRes = WebSyncParser.parseRollPolingResponse(jsonpOk)
        assertTrue(okRes is RollPolingResult.Success)
        assertEquals("tk_abc_123456", (okRes as RollPolingResult.Success).token)
    }

    @Test
    fun parseCheckTokenDetectsValidAndExpiredTokens() {
        val okJson = """{"code":"100","success":true,"result":{"id":998877,"name":"测试同学","schoolid":1234,"activatflag":"1"}}"""
        val user = WebSyncParser.parseCheckTokenResponse(okJson)
        assertNotNull(user)
        assertEquals("998877", user!!.userId)
        assertEquals("测试同学", user.name)
        assertEquals("1234", user.schoolId)

        val expiredJson = """{"code":"90000019","result":{"msg":"登录失效，请重新刷新扫码"},"success":false}"""
        assertNull(WebSyncParser.parseCheckTokenResponse(expiredJson))
        assertTrue(WebSyncParser.parseCheckTokenDetailed(expiredJson) is TokenCheckOutcome.ExplicitExpired)

        assertTrue(WebSyncParser.parseCheckTokenDetailed("<html>502 Bad Gateway</html>") is TokenCheckOutcome.TransientError)
        assertTrue(WebSyncParser.parseCheckTokenDetailed("""{"code":"500","success":false,"msg":"服务繁忙"}""") is TokenCheckOutcome.TransientError)
        val okRes = WebSyncParser.parseCheckTokenDetailed(okJson)
        assertTrue(okRes is TokenCheckOutcome.Valid)
    }

    @Test
    fun parseActivityListExtractsTimestampsAndDetectsAuthExpiry() {
        val focuseJson = """
            {
              "total": "2",
              "records": "12",
              "page": 1,
              "rows": [
                {
                  "id": 17542996,
                  "name": "影润心灵，悟伴成长",
                  "address": "东区饭堂一楼茶瀑布前",
                  "startdate": 1797489000000,
                  "enddate": 1797494400000,
                  "joinstartdate": 1797391260000,
                  "joinenddate": 1797488400000,
                  "status": "2"
                },
                {
                  "id": 17543001,
                  "name": "线上阅读打卡",
                  "address": "暂无",
                  "startdate": 1797575400000,
                  "enddate": 1797580800000,
                  "joinstartdate": 1797400000000,
                  "joinenddate": 1797570000000,
                  "status": "3"
                }
              ]
            }
        """.trimIndent()

        val page = WebSyncParser.parseActivityListResponse(focuseJson)
        assertFalse(page.authExpired)
        assertEquals(2, page.totalPages)
        assertEquals(12, page.totalRecords)
        assertEquals(2, page.rows.size)
        assertEquals("17542996", page.rows[0].activityId)
        assertEquals("东区饭堂一楼茶瀑布前", page.rows[0].address)
        assertEquals(1797391260000L, page.rows[0].signupStartMs)
        assertEquals("2", page.rows[0].status)
        assertEquals("", page.rows[1].address)

        val code400 = """{"code":"400","msg":"请重新登录"}"""
        assertTrue(WebSyncParser.parseActivityListResponse(code400).authExpired)

        val htmlRedirect = """<html><body>login</body></html>"""
        assertTrue(WebSyncParser.parseActivityListResponse(htmlRedirect).authExpired)
    }

    @Test
    fun parseActivityDetailPrefersParticipantListScoreOverStaffTier() {
        val detailJson = """
            {
              "code": "100",
              "success": true,
              "result": {
                "id": 17542996,
                "joinnum": 120,
                "joinmaxnum": 250,
                "joinrange": "不限 某某高校",
                "content": "<p>欢迎参与！<b>已有明确名单</b>的同学按时签到。</p>",
                "listScore": [
                  {"id": 1, "unitcount": 10.0, "maxprovidecount": 50, "name": "学时", "account_name": "学时"},
                  {"id": 2, "unitcount": 9.0, "maxprovidecount": 200, "name": "学时", "account_name": "学时"}
                ]
              }
            }
        """.trimIndent()

        val extras = WebSyncParser.parseActivityDetailResponse(detailJson)
        assertNotNull(extras)
        assertEquals(9.0, extras!!.credits, 0.001)
        assertEquals("120/250", extras.quota)
        assertTrue(extras.warnText.contains("限定名单"))
        assertTrue(extras.intro.contains("欢迎参与"))
    }

    @Test
    fun parseApph5ShareContentExtractsCreditsLocationAndDates() {
        val shareUrl = "https://apph5.5idream.net/share/activity?share=8F1033EF4C62466FAA7E6758487AF594"
        assertEquals("8F1033EF4C62466FAA7E6758487AF594", WebSyncParser.extractShareToken(shareUrl))

        val apiJson = """
            {
              "code": "100",
              "msg": "success",
              "data": {
                "activity": {
                  "activityId": 17540799,
                  "activityName": "手工折纸活动",
                  "address": "东区食堂二楼",
                  "joindate": "2026.12.20 12:00-2026.12.23 18:00",
                  "startdate": "2026.12.24 14:30-2026.12.24 16:00",
                  "joinNum": 42,
                  "joinmaxnum": 120,
                  "joinrangeText": "不限",
                  "content": "现场提供彩纸，欢迎大家准时参加！",
                  "joinTip": "",
                  "specialList": [
                    {"unitcount": "4.0", "maxprovidecount": 10},
                    {"unitcount": "3.0", "maxprovidecount": 110}
                  ]
                }
              }
            }
        """.trimIndent()

        val parsed = WebSyncParser.parseApph5ShareContentResponse(apiJson, shareUrl)
        assertNotNull(parsed)
        assertEquals("17540799", parsed!!.activityId)
        assertEquals("手工折纸活动", parsed.title)
        assertEquals("东区食堂二楼", parsed.location)
        assertEquals("2026-12-20", parsed.dateStr)
        assertEquals("12:00", parsed.timeStr)
        assertEquals(ShareTextParser.parseLocalDateTime("2026-12-24", "14:30"), parsed.activityStartMs)
        assertEquals(ShareTextParser.parseLocalDateTime("2026-12-24", "16:00"), parsed.activityEndMs)
        assertEquals(3.0, parsed.credits, 0.001)
        assertEquals("42/120", parsed.quota)
        assertEquals(shareUrl, parsed.shareUrl)
    }

    @Test
    fun parseActivityDetailPreservesLongCleanedIntroBeyond180Chars() {
        val tailMarker = "字数不少于800字并在右下角写清学号"
        val tipMarker = "通过线上二维码提交摄影作品"
        val longHtml = "<p>" + "请大家认真撰写青春成长主题心得感悟，".repeat(14) + tailMarker + "&lt;br/&gt;&lt;br/&gt;</p>"
        val rawTip = "务必加入QQ群，${tipMarker}<br/><br/>截止周五"
        val json = """{"code":"100","success":true,"result":{"id":1,"jointip":"$rawTip","content":"$longHtml","joinnum":1,"joinmaxnum":10,"joinrange":"不限","listScore":[]}}"""
        val extras = WebSyncParser.parseActivityDetailResponse(json)
        assertNotNull(extras)
        assertTrue(extras!!.intro.length > 250)
        assertTrue(extras.intro.startsWith("【参与须知】"))
        assertTrue(extras.intro.contains(tipMarker))
        assertTrue(extras.intro.contains(tailMarker))
        assertFalse(extras.intro.contains("<p>"))
        assertFalse(extras.intro.contains("<br"))
    }

    @Test
    fun extractImagesFromApph5AndActivityDetailDeduplicatesAndUpgradesResize() {
        val apph5Json = """
            {
              "code": "100",
              "data": {
                "activity": {
                  "activityId": 17549999,
                  "activityName": "摄影大赛",
                  "joindate": "2026.12.20 12:00-2026.12.23 18:00",
                  "startdate": "2026.12.25 14:00-2026.12.25 16:00",
                  "joinNum": 5,
                  "joinmaxnum": 100,
                  "activityImgSet": ["http://image.5idream.net/a/poster.jpg?x-oss-process=image/resize,w_300,h_0"],
                  "activityAttacheList": {"url": "https://image.5idream.net/b/qq_qr.png"},
                  "mainpic": "http://image.5idream.net/a/poster.jpg",
                  "joinTip": "请扫码进群：<img src=\"//image.5idream.net/c/group_qr.png\"/>",
                  "content": "<p>欢迎参与</p><img src='/static/images/zhanweifu.png'/>"
                }
              }
            }
        """.trimIndent()
        val parsed = WebSyncParser.parseApph5ShareContentResponse(apph5Json, "https://apph5.5idream.net/share/activity?share=TEST")
        assertNotNull(parsed)
        assertEquals(3, parsed!!.imageUrls.size)
        assertEquals("http://image.5idream.net/a/poster.jpg", parsed.imageUrls[0])
        assertEquals("https://image.5idream.net/b/qq_qr.png", parsed.imageUrls[1])
        assertEquals("https://image.5idream.net/c/group_qr.png", parsed.imageUrls[2])

        val detailJson = """
            {
              "code": "100",
              "result": {
                "listimg": [{"imgurl": "https://image.5idream.net/d/cover.jpg?x-oss-process=image/resize,w_300"}],
                "jointip": "加群扫码",
                "content": "<img src='https://image.5idream.net/e/inner_qr.jpg'>",
                "joinnum": 1,
                "joinmaxnum": 50,
                "listScore": []
              }
            }
        """.trimIndent()
        val extras = WebSyncParser.parseActivityDetailResponse(detailJson)
        assertNotNull(extras)
        assertEquals(listOf("https://image.5idream.net/d/cover.jpg", "https://image.5idream.net/e/inner_qr.jpg"), extras!!.imageUrls)
    }
}
