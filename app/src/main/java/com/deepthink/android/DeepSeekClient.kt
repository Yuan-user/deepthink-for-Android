/*
 * DeepSeek API 客户端（OpenAI 兼容接口）。
 *
 * 只用系统自带的 HttpURLConnection，不引第三方库。
 * 在后台线程调用，结果通过回调送回主线程。
 */
package com.deepthink.android

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/** 账户余额 */
data class BalanceInfo(
    val available: Boolean,
    val total: String,
    val currency: String,
    val granted: String,
)

/** 一次请求的结果 */
data class DeepSeekReply(
    val content: String,
    val reasoning: String?,
    val elapsedSeconds: Double,
    /** 本次请求的 token 用量；老版本接口没返回时为 null */
    val usage: TokenUsage? = null,
)

/** DeepSeek 返回的 usage 字段 */
data class TokenUsage(
    val promptTokens: Int,
    val completionTokens: Int,
    val totalTokens: Int,
    val cacheHitTokens: Int,
    val cacheMissTokens: Int,
)

class DeepSeekClient(private val settings: AppSettings) {

    private val main = Handler(Looper.getMainLooper())

    /** 当前正在进行的请求连接，用于「停止」时中断。 */
    @Volatile
    private var activeConnection: HttpURLConnection? = null

    /** 当前请求是否已被用户取消（回调里据此丢弃结果）。 */
    @Volatile
    var cancelled: Boolean = false
        private set

    /** 中断正在进行的请求。 */
    fun cancel() {
        cancelled = true
        try {
            activeConnection?.disconnect()
        } catch (e: Exception) {
            // 已断开就忽略
        }
        activeConnection = null
    }

    /** 上下文改由会话记录提供；这里保留一个无操作的清理入口，供删除 Key 时调用。 */
    fun clearHistory() {
        // 会话记录里的历史不会因为换 Key 而删除，这里无需额外处理
    }

    /**
     * 向 DeepSeek 提问。
     * [onSuccess] / [onError] 都在主线程回调。
     * [userContent] 是这条 user 消息的 content：纯文本，或带 image_url 的数组（有图附件时）。
     */
    fun ask(
        question: String,
        historyPairs: List<Pair<String, String>>,
        userContent: Any = question,
        localSearchTool: Boolean = false,
        onSuccess: (DeepSeekReply) -> Unit,
        onError: (String) -> Unit,
    ) {
        val key = settings.apiKey
        if (key.isBlank()) {
            onError("还没填 API Key：去「思考方式」里填一下 DeepSeek 的 Key")
            return
        }
        val model = settings.model
        val depth = settings.depth
        cancelled = false
        Thread {
            val started = System.nanoTime()
            try {
                val reply = postWithLocalSearch(
                    key, model, depth, userContent, historyPairs,
                    localSearchTool && settings.webSearch, model
                )
                if (cancelled) return@Thread
                val elapsed = (System.nanoTime() - started) / 1_000_000_000.0
                main.post {
                    if (!cancelled) onSuccess(reply.copy(elapsedSeconds = elapsed))
                }
            } catch (e: Exception) {
                if (cancelled || e is CancelledException) return@Thread
                val message = when (e) {
                    is ApiException -> e.message ?: "请求失败"
                    is java.net.SocketTimeoutException -> "请求超时，检查网络后重试"
                    is java.net.UnknownHostException -> "连不上 api.deepseek.com，检查网络"
                    else -> "请求失败：${e.message ?: e.javaClass.simpleName}"
                }
                main.post { onError(message) }
            }
        }.start()
    }

    /** 测试连接：发一个最小的请求，验证 Key 和模型可用。 */
    /** 查询账户余额（GET /user/balance）。 */
    fun fetchBalance(onResult: (BalanceInfo?, String?) -> Unit) {
        val key = settings.apiKey
        if (key.isBlank()) {
            onResult(null, "还没填 API Key")
            return
        }
        Thread {
            try {
                val connection = (URL(BALANCE_ENDPOINT).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("Authorization", "Bearer $key")
                }
                try {
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val text = stream?.let {
                        BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
                    } ?: ""
                    if (code !in 200..299) throw ApiException(httpErrorMessage(code, text))
                    val json = JSONObject(text)
                    val available = json.optBoolean("is_available", false)
                    val infos = json.optJSONArray("balance_infos")
                    val first = if (infos != null && infos.length() > 0) infos.optJSONObject(0) else null
                    val info = BalanceInfo(
                        available = available,
                        total = first?.optString("total_balance", "0") ?: "0",
                        currency = first?.optString("currency", "CNY") ?: "CNY",
                        granted = first?.optString("granted_balance", "0") ?: "0",
                    )
                    main.post { onResult(info, null) }
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                val message = when (e) {
                    is ApiException -> e.message ?: "查询失败"
                    is java.net.SocketTimeoutException -> "查询超时，检查网络"
                    is java.net.UnknownHostException -> "连不上 api.deepseek.com，检查网络"
                    else -> "查询失败：${e.message ?: e.javaClass.simpleName}"
                }
                main.post { onResult(null, message) }
            }
        }.start()
    }

    fun testConnection(onResult: (Boolean, String) -> Unit) {
        val key = settings.apiKey
        if (key.isBlank()) {
            onResult(false, "还没填 API Key")
            return
        }
        Thread {
            try {
                post(key, settings.model, ThinkingDepth.NONE, "你好", emptyList(), maxTokens = 8)
                main.post { onResult(true, "连接成功：${settings.model} 可用") }
            } catch (e: Exception) {
                val message = when (e) {
                    is ApiException -> e.message ?: "连接失败"
                    else -> "连接失败：${e.message ?: e.javaClass.simpleName}"
                }
                main.post { onResult(false, message) }
            }
        }.start()
    }

    // ------------------------------------------------------------ 发请求

    private fun post(
        key: String,
        model: String,
        depth: String,
        userContent: Any,
        historyPairs: List<Pair<String, String>> = emptyList(),
        maxTokens: Int? = null,
        webSearch: Boolean = false,
    ): DeepSeekReply {
        val messages = JSONArray()
        // 上下文由调用方从会话记录里取出，保证 App 重启 / 切模式后仍然连续
        for ((q, a) in historyPairs.takeLast(6)) {
            messages.put(JSONObject().put("role", "user").put("content", q))
            messages.put(JSONObject().put("role", "assistant").put("content", a))
        }
        messages.put(JSONObject().put("role", "user").put("content", userContent))

        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("stream", false)
        // V4 起默认开 thinking；「不思考」要显式关掉，其余传 reasoning_effort（low/high/max）
        if (ThinkingDepth.disabled(depth)) {
            body.put("thinking", JSONObject().put("type", "disabled"))
        } else {
            ThinkingDepth.toReasoningEffort(depth)?.let { body.put("reasoning_effort", it) }
        }
        if (maxTokens != null) body.put("max_tokens", maxTokens)

        // 联网搜索：DeepSeek 服务端的 deepseek_web_search 工具（仅 deepseek-flash 支持）
        if (webSearch && model == DeepSeekModel.FLASH) {
            body.put(
                "tools",
                JSONArray().put(JSONObject().put("type", "deepseek_web_search"))
            )
        }

        val connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 180_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $key")
        }

        activeConnection = connection
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (cancelled) throw CancelledException()
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
            } ?: ""
            if (code !in 200..299) {
                throw ApiException(httpErrorMessage(code, text))
            }
            val json = JSONObject(text)
            val choice = json.optJSONArray("choices")?.optJSONObject(0)
                ?: throw ApiException("返回格式不对，没有 choices")
            val message = choice.optJSONObject("message")
                ?: throw ApiException("返回格式不对，没有 message")
            val content = message.optString("content", "").trim()
            if (content.isEmpty()) throw ApiException("返回了空内容")
            val reasoning = message.optString("reasoning_content", "").trim().ifEmpty { null }
            return DeepSeekReply(content, reasoning, 0.0, parseUsage(json))
        } finally {
            connection.disconnect()
            if (activeConnection === connection) activeConnection = null
        }
    }

    /**
     * 带本地搜索工具（function calling）的一轮提问：
     * 模型返回 tool_calls 时，由本地执行 search 回调（AnySearch / 自定义接口），
     * 把结果写回 tool 消息再继续请求，直到模型给出最终回答（最多 4 轮）。
     */
    private fun postWithLocalSearch(
        key: String,
        model: String,
        depth: String,
        userContent: Any,
        historyPairs: List<Pair<String, String>>,
        useTool: Boolean,
        modelName: String,
    ): DeepSeekReply {
        if (!useTool) {
            return post(key, model, depth, userContent, historyPairs, null, false)
        }
        val messages = JSONArray()
        for ((q, a) in historyPairs.takeLast(6)) {
            messages.put(JSONObject().put("role", "user").put("content", q))
            messages.put(JSONObject().put("role", "assistant").put("content", a))
        }
        messages.put(JSONObject().put("role", "user").put("content", userContent))

        var lastReasoning: String? = null
        var lastUsage: TokenUsage? = null
        for (round in 0 until MAX_TOOL_ROUNDS) {
            val body = JSONObject()
                .put("model", model)
                .put("messages", messages)
                .put("stream", false)
                .put(
                    "tools",
                    JSONArray().put(
                        JSONObject()
                            .put("type", "function")
                            .put(
                                "function",
                                JSONObject()
                                    .put("name", LOCAL_SEARCH_TOOL)
                                    .put(
                                        "description",
                                        "搜索互联网获取最新信息，返回网页标题、链接和摘要。需要实时信息时调用。"
                                    )
                                    .put(
                                        "parameters",
                                        JSONObject()
                                            .put("type", "object")
                                            .put(
                                                "properties",
                                                JSONObject().put(
                                                    "query",
                                                    JSONObject()
                                                        .put("type", "string")
                                                        .put("description", "搜索关键词")
                                                )
                                            )
                                            .put("required", JSONArray().put("query"))
                                    )
                            )
                    )
                )
            if (ThinkingDepth.disabled(depth)) {
                body.put("thinking", JSONObject().put("type", "disabled"))
            } else {
                ThinkingDepth.toReasoningEffort(depth)?.let { body.put("reasoning_effort", it) }
            }
            val json = requestJson(key, body)
            val choice = json.optJSONArray("choices")?.optJSONObject(0)
                ?: throw ApiException("返回格式不对，没有 choices")
            val message = choice.optJSONObject("message")
                ?: throw ApiException("返回格式不对，没有 message")
            parseUsage(json)?.let { lastUsage = it }
            message.optString("reasoning_content", "").trim().ifEmpty { null }?.let { lastReasoning = it }
            val toolCalls = message.optJSONArray("tool_calls")
            if (toolCalls == null || toolCalls.length() == 0) {
                val content = message.optString("content", "").trim()
                if (content.isEmpty()) throw ApiException("返回了空内容")
                return DeepSeekReply(content, lastReasoning, 0.0, lastUsage)
            }
            messages.put(message)
            for (i in 0 until toolCalls.length()) {
                val call = toolCalls.optJSONObject(i) ?: continue
                val id = call.optString("id", "")
                val function = call.optJSONObject("function")
                val name = function?.optString("name", "") ?: ""
                val args = function?.optString("arguments", "") ?: ""
                val query = try {
                    JSONObject(args).optString("query", "")
                } catch (e: Exception) {
                    ""
                }
                val output = if (name == LOCAL_SEARCH_TOOL && query.isNotBlank()) {
                    searchToolRunner?.invoke(query) ?: "搜索工具不可用"
                } else {
                    "未知工具：$name"
                }
                messages.put(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", id)
                        .put("content", output)
                )
            }
        }
        // 超过轮数上限还没给最终回答时，要求模型直接回答
        val finalBody = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("stream", false)
        val json = requestJson(key, finalBody)
        val message = json.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            ?: throw ApiException("返回格式不对，没有 message")
        val content = message.optString("content", "").trim()
        if (content.isEmpty()) throw ApiException("返回了空内容")
        return DeepSeekReply(content, message.optString("reasoning_content", "").trim().ifEmpty { null }, 0.0, parseUsage(json) ?: lastUsage)
    }

    /** 发一次请求并拿到 JSON（带连接复用与取消检查）。 */
    private fun requestJson(key: String, body: JSONObject): JSONObject {
        val connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 180_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $key")
        }
        activeConnection = connection
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (cancelled) throw CancelledException()
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
            } ?: ""
            if (code !in 200..299) throw ApiException(httpErrorMessage(code, text))
            return JSONObject(text)
        } finally {
            connection.disconnect()
            if (activeConnection === connection) activeConnection = null
        }
    }

    /** 同步执行一次搜索（在后台线程里调用，由 MainActivity 注入）。 */
    var searchToolRunner: ((query: String) -> String)? = null

    /** 用户取消请求时抛出。 */
    class CancelledException : Exception("已取消")

    /** 解析 usage；接口没返回或字段缺失时返回 null。 */
    private fun parseUsage(json: JSONObject): TokenUsage? {
        val usage = json.optJSONObject("usage") ?: return null
        return TokenUsage(
            promptTokens = usage.optInt("prompt_tokens", 0),
            completionTokens = usage.optInt("completion_tokens", 0),
            totalTokens = usage.optInt("total_tokens", 0),
            cacheHitTokens = usage.optInt("prompt_cache_hit_tokens", 0),
            cacheMissTokens = usage.optInt("prompt_cache_miss_tokens", 0),
        )
    }

    private fun httpErrorMessage(code: Int, body: String): String {
        val detail = try {
            JSONObject(body).optJSONObject("error")?.optString("message") ?: ""
        } catch (e: Exception) {
            ""
        }
        val prefix = when (code) {
            401 -> "API Key 不对或已失效"
            402 -> "DeepSeek 余额不足"
            429 -> "请求太频繁，稍后再试"
            500, 502, 503 -> "DeepSeek 服务暂时不可用"
            else -> "请求失败（HTTP $code）"
        }
        return if (detail.isNotBlank()) "$prefix：$detail" else prefix
    }

    class ApiException(message: String) : Exception(message)

    companion object {
        private const val LOCAL_SEARCH_TOOL = "web_search"
        private const val MAX_TOOL_ROUNDS = 4
        private const val ENDPOINT = "https://api.deepseek.com/chat/completions"
        private const val BALANCE_ENDPOINT = "https://api.deepseek.com/user/balance"
    }
}
