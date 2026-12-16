package com.dmalarm.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class AiProviderPreset(
    val id: String,
    val label: String,
    val baseUrl: String,
    val defaultModel: String,
    val modelHint: String
)

data class AiConfig(
    val presetId: String = "qwen",
    val baseUrl: String = "https://dashscope.aliyuncs.com/compatible-mode/v1",
    val apiKey: String = "",
    val model: String = "qwen-plus"
)

data class AiClassifyResult(
    val ok: Boolean,
    val classifications: Map<String, Pair<String, String>> = emptyMap(),
    val error: String = ""
)

data class AiCompleteResult(
    val ok: Boolean,
    val content: String = "",
    val error: String = ""
)

object AiConfigStorage {
    private const val KEY_AI_PRESET = "ai_preset_id"
    private const val KEY_AI_BASE_URL = "ai_base_url"
    private const val KEY_AI_API_KEY = "ai_api_key"
    private const val KEY_AI_MODEL = "ai_model"

    val PRESETS = listOf(
        AiProviderPreset(
            id = "qwen",
            label = "通义千问（阿里云百炼）",
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
            defaultModel = "qwen-plus",
            modelHint = "推荐 qwen-plus 或 qwen-turbo / qwen3-max"
        ),
        AiProviderPreset(
            id = "deepseek",
            label = "DeepSeek 深度求索",
            baseUrl = "https://api.deepseek.com/v1",
            defaultModel = "deepseek-chat",
            modelHint = "填 deepseek-chat"
        ),
        AiProviderPreset(
            id = "zhipu",
            label = "智谱清言 BigModel",
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
            defaultModel = "glm-4-flash",
            modelHint = "填 glm-4-flash / glm-4-plus"
        ),
        AiProviderPreset(
            id = "siliconflow",
            label = "硅基流动 SiliconFlow",
            baseUrl = "https://api.siliconflow.cn/v1",
            defaultModel = "Qwen/Qwen2.5-7B-Instruct",
            modelHint = "填 Qwen/Qwen2.5-7B-Instruct 等"
        ),
        AiProviderPreset(
            id = "custom",
            label = "自定义 OpenAI 兼容接口",
            baseUrl = "",
            defaultModel = "",
            modelHint = "填兼容 /v1/chat/completions 的接口地址和模型"
        )
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): AiConfig {
        val p = prefs(context)
        val preset = p.getString(KEY_AI_PRESET, "qwen") ?: "qwen"
        val def = PRESETS.firstOrNull { it.id == preset } ?: PRESETS.first()
        val baseUrl = p.getString(KEY_AI_BASE_URL, def.baseUrl)?.trim().orEmpty()
            .ifEmpty { def.baseUrl }
        val apiKey = p.getString(KEY_AI_API_KEY, "")?.trim().orEmpty()
        val model = p.getString(KEY_AI_MODEL, def.defaultModel)?.trim().orEmpty()
            .ifEmpty { def.defaultModel }
        return AiConfig(presetId = preset, baseUrl = baseUrl, apiKey = apiKey, model = model)
    }

    fun save(context: Context, config: AiConfig) {
        prefs(context).edit()
            .putString(KEY_AI_PRESET, config.presetId.trim().ifEmpty { "custom" })
            .putString(KEY_AI_BASE_URL, config.baseUrl.trim())
            .putString(KEY_AI_API_KEY, config.apiKey.trim())
            .putString(KEY_AI_MODEL, config.model.trim())
            .apply()
    }
}

object AiLogic {
    private val THINK_BLOCK_REGEX = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
    private val FENCE_OPEN_REGEX = Regex("""^```[a-zA-Z0-9_-]*\s*\n?""")
    private val FENCE_CLOSE_REGEX = Regex("""\n?```\s*$""")

    fun computeContentSignature(title: String, intro: String): String {
        val normTitle = title.trim().replace(Regex("""\s+"""), " ")
        val normIntro = intro.trim().replace(Regex("""\s+"""), " ").take(2500)
        val raw = "$normTitle|$normIntro"
        return "v2_${raw.hashCode()}_${normIntro.length}"
    }

    fun normalizeChatCompletionsUrl(rawBaseUrl: String): String {
        val trimmed = rawBaseUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        if (trimmed.endsWith("/chat/completions", ignoreCase = true)) {
            return trimmed
        }
        return "$trimmed/chat/completions"
    }

    fun stripCodeFences(raw: String): String {
        var s = THINK_BLOCK_REGEX.replace(raw, "").trim()
        s = FENCE_OPEN_REGEX.replace(s, "")
        s = FENCE_CLOSE_REGEX.replace(s, "")
        return s.trim()
    }

    fun extractChatCompletionContent(rawJson: String): Pair<String, String> {
        return try {
            val root = JSONObject(rawJson)
            root.optJSONObject("error")?.let { err ->
                val msg = err.optString("message", "").trim()
                val code = err.optString("code", "").trim()
                val combined = listOf(code, msg).filter { it.isNotEmpty() }.joinToString(": ")
                return "" to combined.ifEmpty { "模型接口返回错误" }
            }
            val choices = root.optJSONArray("choices") ?: return "" to "响应缺少 choices 字段"
            if (choices.length() == 0) return "" to "模型未返回内容"
            val msgObj = choices.optJSONObject(0)?.optJSONObject("message")
                ?: return "" to "响应缺少 message 字段"
            val rawContent = msgObj.opt("content")
            val text = when (rawContent) {
                is String -> rawContent
                is JSONArray -> buildString {
                    for (i in 0 until rawContent.length()) {
                        val part = rawContent.optJSONObject(i) ?: continue
                        if (part.optString("type") == "text" || part.has("text")) {
                            append(part.optString("text"))
                        }
                    }
                }
                else -> rawContent?.toString().orEmpty()
            }
            val clean = THINK_BLOCK_REGEX.replace(text, "").trim()
            clean to ""
        } catch (e: Exception) {
            "" to "解析模型响应失败：${e.message ?: "JSON 格式异常"}"
        }
    }

    fun buildBatchClassifyRequestBody(model: String, items: List<AlarmRecord>): String {
        val systemPrompt = """
你是大学第二课堂（到梦空间）活动分类助手。请逐条阅读我发来的已报名活动信息（包含标题、时间、地点、参与须知、活动介绍），将每个活动严格归入 "PRE" 或 "ONSITE" 两类之一。

【最核心判断标准：只看“完成活动核心成果”能不能自己提前搞定，不要因为“最后需要跑去交一下”就判成到场！】

1. "PRE"（可提前完成）—— 只要核心创作/答题/手工任务本身可以由你在宿舍、图书馆或线上提前自主完成，哪怕最后需要本人线下走一趟把纸质成品交上去/签个到就走（或进QQ群看提交地点、扫二维码线上提交），**一律算作 "PRE"**！典型包含：
   - 文字类：写感悟、观后感、心得体会、读书笔记、摘抄语录、写作文、写诗词、写字/书法、写寄语/三行情书等；
   - 提前制作再提交类：折纸写话（如“自己折好过来提交”“自备纸折好交稿”）、绘画、海报设计、手抄报、征文等；
   - 摄影/视频/线上提交类：校园摄影大赛、拍摄定格照片或录制视频、通过二维码/小程序/QQ群/邮箱提交作品、线上答题、线上问卷等；
   - 混合写法纠偏：凡出现“线上+线下”“在QQ群公布交稿地点”“折好/写好过来提交”“扫码提交作品”等，实质均属于提前做完再交付，全部判为 **"PRE"**，切勿误判成需要全程到场！

2. "ONSITE"（需要本人到场）—— 必须本人在规定时间亲临现场呆着完成整个体验过程（缺了本人到场参加就完不成）：
   - 线下看电影、观影会、听讲座/报告/宣讲/分享会；
   - 游园会、摊位集章/打卡游戏、现场制作（要求到场领取材料并当场做）、线下体育赛事/夜跑、志愿执勤、现场比赛/面试答辩；
   - （注意：游园会、现场打卡即使写着“非全程参与”“自由打卡”，因为必须本人去现场摊位互动集章、没有任何提前写好的成品可代劳，仍归为 "ONSITE"。）

请重点阅读【参与须知】中的提交方式（如二维码线上交、交纸质件还是现场签到听讲），再下结论！
请只输出纯 JSON 数组，不要有任何多余解释或代码块标记。数组每一项格式严格为：
{"id":"原样返回活动id","category":"PRE或ONSITE","tag":"2到6个汉字的任务标签，如折纸提交/摄影投稿/手写感悟/摘抄语录/线上答题/线下观影/讲座听会/游园打卡"}
        """.trim()

        val userPrompt = buildString {
            append("请分类以下 ${items.size} 个活动：\n\n")
            for ((idx, item) in items.withIndex()) {
                val cleanIntro = item.intro.trim().replace(Regex("""[ \t]+"""), " ").take(2000)
                append("【第${idx + 1}条】\n")
                append("id: ").append(item.id).append("\n")
                append("标题: ").append(item.title).append("\n")
                if (item.activityTime.isNotEmpty()) append("时间: ").append(item.activityTime).append("\n")
                if (item.location.isNotEmpty()) append("地点: ").append(item.location).append("\n")
                append("参与须知与活动介绍:\n").append(cleanIntro.ifEmpty { "（无文字正文，请结合标题、地点合理判断）" }).append("\n\n")
            }
        }

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", userPrompt)
            })
        }
        return JSONObject().apply {
            put("model", model.ifEmpty { "qwen-plus" })
            put("messages", messages)
            put("temperature", 0.1)
        }.toString()
    }

    fun parseBatchClassifyResponse(
        rawModelOutput: String,
        validIds: Set<String>
    ): Map<String, Pair<String, String>> {
        val cleaned = stripCodeFences(rawModelOutput)
        val out = LinkedHashMap<String, Pair<String, String>>()

        val arrText = when {
            cleaned.startsWith("[") -> cleaned
            cleaned.startsWith("{") -> {
                val obj = try { JSONObject(cleaned) } catch (_: Exception) { null }
                val nested = obj?.optJSONArray("items")
                    ?: obj?.optJSONArray("results")
                    ?: obj?.optJSONArray("list")
                    ?: obj?.optJSONArray("data")
                nested?.toString() ?: cleaned
            }
            else -> {
                val s = cleaned.indexOf('[')
                val e = cleaned.lastIndexOf(']')
                if (s >= 0 && e > s) cleaned.substring(s, e + 1) else cleaned
            }
        }

        val arr = try { JSONArray(arrText) } catch (_: Exception) { return out }
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").trim()
            if (id.isEmpty() || (validIds.isNotEmpty() && !validIds.contains(id))) continue
            val rawCat = obj.optString("category", "").trim().uppercase()
            val normCat = when {
                rawCat == "PRE" || rawCat.contains("提前") || rawCat.contains("线上") || rawCat.contains("手写") -> "PRE"
                rawCat == "ONSITE" || rawCat.contains("到场") || rawCat.contains("现场") || rawCat.contains("全程") -> "ONSITE"
                else -> continue
            }
            val rawTag = obj.optString("tag", "").trim()
                .replace(Regex("""[【】\[\]"'。，,]"""), "")
                .take(8)
            val fallbackTag = if (normCat == "PRE") "可提前写" else "需到场"
            out[id] = normCat to rawTag.ifEmpty { fallbackTag }
        }
        return out
    }

    fun buildCompleteActivityRequestBody(
        model: String,
        record: AlarmRecord,
        extraInstruction: String = ""
    ): String {
        val systemPrompt = """
你是高效实用的大学生第二课堂（到梦空间）任务辅助助手。请仔细阅读我发给你的活动详情，帮我直接按要求完成这个活动需要提交的内容（如感悟、心得、作文、语录摘抄、诗词创作、线上答题梳理或参与准备要点）。
请严格按以下两段格式输出（不要使用 Markdown 星号或井号，直接用纯文本排版方便手机浏览和手写抄写）：

【任务要求提炼】
1. 需要完成什么：...（例如手写观后感 / 抄写指定语录 / 线下到场听讲等）
2. 字数与格式：...（写明正文里提到的最低字数、纸张、落款学号姓名或提交方式；正文没写则写“正文未注明具体字数/格式”）
3. 重要提醒：...（截止时间、地点或限制条件）

【可直接参考/抄写文稿】
直接输出符合活动主题和规定字数的完整成稿。文风要自然真实、贴近普通大学生手写感悟的平实语气，不要假大空套话和 AI 腔；如果是语录/诗词/抄写类，直接按要求条理清晰地列出正文供我直接誊抄；如果正文信息不足以写出具体答案（比如纯线下活动或要求在海报图内），请先给出合理建议或通用草稿，并诚实说明原文缺少的细节。
        """.trim()

        val userPrompt = buildString {
            append("活动名称：").append(record.title).append("\n")
            if (record.activityTime.isNotEmpty()) append("活动时间：").append(record.activityTime).append("\n")
            if (record.location.isNotEmpty()) append("活动地点：").append(record.location).append("\n")
            if (record.credits > 0.0) append("学时参考：").append(ShareTextParser.formatCredits(record.credits)).append("学时\n")
            append("\n活动正文介绍与规则：\n")
            append(record.intro.trim().ifEmpty { "（未抓取到文字介绍正文，请根据活动标题与常规校园要求给出合理模板与提示）" })
            if (extraInstruction.isNotBlank()) {
                append("\n\n用户额外微调要求：").append(extraInstruction.trim())
            }
        }

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", userPrompt)
            })
        }
        return JSONObject().apply {
            put("model", model.ifEmpty { "qwen-plus" })
            put("messages", messages)
            put("temperature", 0.7)
        }.toString()
    }
}

object AiClient {
    private fun postChatCompletion(config: AiConfig, requestBody: String, readTimeoutMs: Int): Pair<String, String> {
        val endpoint = AiLogic.normalizeChatCompletionsUrl(config.baseUrl)
        if (endpoint.isEmpty()) return "" to "请先填写大模型接口地址（Base URL）"
        if (config.apiKey.isBlank()) return "" to "请先配置 API Key"

        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 12_000
            readTimeout = readTimeoutMs
            doInput = true
            doOutput = true
            setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            conn.outputStream.use { os ->
                os.write(requestBody.toByteArray(Charsets.UTF_8))
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else ""

            if (code !in 200..299) {
                val (_, errMsg) = AiLogic.extractChatCompletionContent(body)
                val friendly = when {
                    code == 401 -> "API Key 无效或已过期（HTTP 401）"
                    code == 404 -> "模型名「${config.model}」或接口地址有误（HTTP 404）"
                    code == 429 -> "请求过于频繁或余额/免费额度不足（HTTP 429）"
                    errMsg.isNotEmpty() -> "$errMsg（HTTP $code）"
                    else -> "接口调用失败（HTTP $code）"
                }
                return "" to friendly
            }
            AiLogic.extractChatCompletionContent(body)
        } catch (e: Exception) {
            "" to "请求 AI 接口失败：${e.message ?: "网络异常"}"
        } finally {
            conn.disconnect()
        }
    }

    fun classifyInBatches(
        config: AiConfig,
        records: List<AlarmRecord>,
        onBatchProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): AiClassifyResult {
        if (records.isEmpty()) return AiClassifyResult(ok = true)
        val merged = LinkedHashMap<String, Pair<String, String>>()
        val chunks = records.chunked(10)
        var done = 0
        for (chunk in chunks) {
            val reqBody = AiLogic.buildBatchClassifyRequestBody(config.model, chunk)
            val (content, err) = postChatCompletion(config, reqBody, 45_000)
            if (err.isNotEmpty()) {
                return AiClassifyResult(ok = false, classifications = merged, error = err)
            }
            val validIds = chunk.map { it.id }.toSet()
            val parsed = AiLogic.parseBatchClassifyResponse(content, validIds)
            merged.putAll(parsed)
            done += chunk.size
            onBatchProgress(done, records.size)
        }
        return AiClassifyResult(ok = true, classifications = merged)
    }

    fun completeActivity(
        config: AiConfig,
        record: AlarmRecord,
        extraInstruction: String = ""
    ): AiCompleteResult {
        val reqBody = AiLogic.buildCompleteActivityRequestBody(config.model, record, extraInstruction)
        val (content, err) = postChatCompletion(config, reqBody, 60_000)
        if (err.isNotEmpty()) {
            return AiCompleteResult(ok = false, error = err)
        }
        if (content.isBlank()) {
            return AiCompleteResult(ok = false, error = "AI 返回内容为空，请重试")
        }
        return AiCompleteResult(ok = true, content = content.trim())
    }
}
