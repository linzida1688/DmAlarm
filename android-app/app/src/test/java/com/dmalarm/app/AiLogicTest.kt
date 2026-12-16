package com.dmalarm.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AiLogicTest {

    @Test
    fun normalizeChatCompletionsUrlHandlesBaseAndFullPaths() {
        assertEquals(
            "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
            AiLogic.normalizeChatCompletionsUrl("https://dashscope.aliyuncs.com/compatible-mode/v1")
        )
        assertEquals(
            "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
            AiLogic.normalizeChatCompletionsUrl("https://dashscope.aliyuncs.com/compatible-mode/v1/")
        )
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            AiLogic.normalizeChatCompletionsUrl("https://api.example.com/v1/chat/completions")
        )
        assertEquals("", AiLogic.normalizeChatCompletionsUrl("   "))
    }

    @Test
    fun extractChatCompletionContentStripsThinkAndCapturesErrors() {
        val okJson = """
            {
              "choices": [
                {
                  "message": {
                    "role": "assistant",
                    "content": "<think>分析一下活动是否需到场</think>\n[{\"id\":\"act_1\",\"category\":\"PRE\",\"tag\":\"手写感悟\"}]"
                  }
                }
              ]
            }
        """.trimIndent()
        val (text, err) = AiLogic.extractChatCompletionContent(okJson)
        assertEquals("", err)
        assertTrue(text.startsWith("[{\"id\":\"act_1\""))

        val errJson = """{"error":{"code":"InvalidApiKey","message":"Incorrect API key provided"}}"""
        val (errText, errMsg) = AiLogic.extractChatCompletionContent(errJson)
        assertEquals("", errText)
        assertTrue(errMsg.contains("Incorrect API key"))
    }

    @Test
    fun parseBatchClassifyResponseHandlesFencesWrapperAndUnknownIds() {
        val valid = setOf("act_101", "act_102")
        val fenced = """
            ```json
            [
              {"id":"act_101","category":"PRE","tag":"手写感悟"},
              {"id":"act_102","category":"ONSITE","tag":"游园打卡"},
              {"id":"act_unknown","category":"PRE","tag":"忽略"}
            ]
            ```
        """.trimIndent()
        val res1 = AiLogic.parseBatchClassifyResponse(fenced, valid)
        assertEquals(2, res1.size)
        assertEquals("PRE" to "手写感悟", res1["act_101"])
        assertEquals("ONSITE" to "游园打卡", res1["act_102"])

        val wrapped = """{"items":[{"id":"act_101","category":"pre","tag":"诗词【创作】"},{"id":"act_102","category":"需本人到场","tag":"线下观影"}]}"""
        val res2 = AiLogic.parseBatchClassifyResponse(wrapped, valid)
        assertEquals("PRE" to "诗词创作", res2["act_101"])
        assertEquals("ONSITE" to "线下观影", res2["act_102"])
    }

    @Test
    fun buildRequestBodiesAndContentSignatureWorkCorrectly() {
        val rec = AlarmRecord(
            id = "act_99",
            reqCode = 1099,
            triggerAt = 0L,
            title = "红色经典读书心得征集",
            signupTime = "",
            quota = "20/100",
            shareUrl = "",
            warnText = "",
            fired = false,
            activityTime = "12月20日 14:30",
            location = "图书馆一楼收稿处",
            enrolled = true,
            intro = "请自行阅读红色书籍并手写一篇不少于600字的读书心得，用方格纸抄写并在左上角写清学院学号姓名后送至图书馆一楼。"
        )
        val batchJson = JSONObject(AiLogic.buildBatchClassifyRequestBody("qwen-plus", listOf(rec)))
        assertEquals("qwen-plus", batchJson.getString("model"))
        val batchUserMsg = batchJson.getJSONArray("messages").getJSONObject(1).getString("content")
        assertTrue(batchUserMsg.contains("act_99"))
        assertTrue(batchUserMsg.contains("600字"))

        val compJson = JSONObject(AiLogic.buildCompleteActivityRequestBody("qwen-plus", rec, "口吻自然一些"))
        val compUserMsg = compJson.getJSONArray("messages").getJSONObject(1).getString("content")
        assertTrue(compUserMsg.contains("口吻自然一些"))
        assertTrue(compUserMsg.contains("图书馆一楼收稿处"))

        val sEmpty = AiLogic.computeContentSignature(rec.title, "")
        val sFull1 = AiLogic.computeContentSignature(rec.title, rec.intro)
        val sFull2 = AiLogic.computeContentSignature(rec.title, rec.intro)
        assertTrue(sFull1.startsWith("v2_"))
        assertNotEquals(sEmpty, sFull1)
        assertEquals(sFull1, sFull2)

        val longRec = rec.copy(
            id = "act_100",
            intro = "【参与须知】\n通过线上二维码提交照片。\n\n【活动介绍】\n" + "风景记忆".repeat(260) + "末尾关键提交说明"
        )
        val longBatchJson = JSONObject(AiLogic.buildBatchClassifyRequestBody("qwen-plus", listOf(longRec)))
        val sysMsg = longBatchJson.getJSONArray("messages").getJSONObject(0).getString("content")
        val usrMsg = longBatchJson.getJSONArray("messages").getJSONObject(1).getString("content")
        assertTrue(sysMsg.contains("折好"))
        assertTrue(usrMsg.contains("通过线上二维码提交照片"))
        assertTrue(usrMsg.contains("末尾关键提交说明"))
    }
}
