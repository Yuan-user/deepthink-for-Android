/*
 * 自定义渠道（Agent）客户端：用户自己填 Base URL / API Key / 模型。
 * 只用系统自带 HttpURLConnection，在后台线程调用，回调回主线程。
 * 兼容协议：OpenAI / Anthropic / Responses；请求头可追加「Key: Value」。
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

class ChannelClient(private val settings: AppSettings) {

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var activeConnection: HttpURLConnection? = null

    @Volatile
    var cancelled: Boolean = false
        private set

    fun cancel() {
        cancelled = true
        try {
            activeConnection?.disconnect()
        } catch (e: Exception) {
            // 已断开就忽略
        }
        activeConnection = null
    }

    /**
     * 发问题。 [userContent] 按协议由调用方构造：纯文本，或对应协议的附件 content 数组。
     */
    fun ask(
        question: String,
        historyPairs: List<Pair<String, String>>,
        userContent: Any = question,
        localSearchTool: Boolean = false,
        onSuccess: (DeepSeekReply) -> Unit,
        onError: (String) -> Unit,
    ) {
        val baseUrl = settings.channelBaseUrl
        val key = settings.channelApiKey
        val model = settings.channelModel
        if (baseUrl.isBlank() || key.isBlank() || model.isBlank()) {
            onError("还没填好自定义渠道：Base URL / API Key / 模型都要填")
            return
        }
        cancelled = false
        Thread {
            val started = System.nanoTime()
            try {
                val reply = request(
                    baseUrl, key, model, settings.channelProtocol, settings.channelHeaders,
                    question, userContent, historyPairs, localSearchTool
                )
                if (cancelled) return@Thread
                val elapsed = (System.nanoTime() - started) / 1_000_000_000.0
                main.post { if (!cancelled) onSuccess(reply.copy(elapsedSeconds = elapsed)) }
            } catch (e: Exception) {
                if (cancelled) return@Thread
                val message = when (e) {
                    is ApiException -> e.message ?: "请求失败"
                    is java.net.SocketTimeoutException -> "请求超时，检查网络后重试"
                    is java.net.UnknownHostException -> "连不上服务器，检查 Base URL 和网络"
                    else -> "请求失败：${e.message ?: e.javaClass.simpleName}"
                }
                main.post { onError(message) }
            }
        }.start()
    }

    /** 获取模型列表（OpenAI 兼容的 GET /models）。 */
    fun fetchModels(onResult: (List<String>?, String?) -> Unit) {
        val baseUrl = settings.channelBaseUrl
        val key = settings.channelApiKey
        if (baseUrl.isBlank()) {
            onResult(null, "先填 Base URL")
            return
        }
        Thread {
            try {
                val url = URL(endpoint(baseUrl, "/models"))
                val connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 15_000
                connection.readTimeout = 30_000
                connection.setRequestProperty("Authorization", "Bearer $key")
                applyHeaders(connection, settings.channelHeaders)
                try {
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val text = stream?.let {
                        BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
                    } ?: ""
                    if (code !in 200..299) throw ApiException(httpErrorMessage(code, text))
                    val json = JSONObject(text)
                    val data = json.optJSONArray("data")
                    val models = mutableListOf<String>()
                    if (data != null) {
                        for (i in 0 until data.length()) {
                            data.optJSONObject(i)?.optString("id", "")?.takeIf { it.isNotBlank() }?.let { models.add(it) }
                        }
                    }
                    main.post { onResult(models.sorted(), null) }
                } finally {
                    connection.disconnect()
                }
            } catch (e: Exception) {
                main.post { onResult(null, e.message ?: e.javaClass.simpleName) }
            }
        }.start()
    }

    /** 本地搜索执行器（在后台线程里同步执行，由 MainActivity 注入）。 */
    var searchRunner: ((query: String) -> String)? = null

    private fun request(
        baseUrl: String,
        key: String,
        model: String,
        protocol: String,
        headers: String,
        question: String,
        userContent: Any,
        historyPairs: List<Pair<String, String>>,
        localSearchTool: Boolean = false,
    ): DeepSeekReply {
        val path = when (protocol) {
            ChannelProtocol.ANTHROPIC -> "/messages"
            ChannelProtocol.RESPONSES -> "/responses"
            else -> "/chat/completions"
        }
        val body = JSONObject()
        body.put("model", model)
        if (protocol == ChannelProtocol.RESPONSES) {
            val input = JSONArray()
            for ((q, a) in historyPairs.takeLast(6)) {
                input.put(JSONObject().put("role", "user").put("content", q))
                input.put(JSONObject().put("role", "assistant").put("content", a))
            }
            input.put(JSONObject().put("role", "user").put("content", userContent))
            body.put("input", input)
        } else {
            val messages = JSONArray()
            for ((q, a) in historyPairs.takeLast(6)) {
                messages.put(JSONObject().put("role", "user").put("content", q))
                messages.put(JSONObject().put("role", "assistant").put("content", a))
            }
            messages.put(JSONObject().put("role", "user").put("content", userContent))
            body.put("messages", messages)
        }
        if (localSearchTool) {
            // 从“多轮工具调用”里只取第一条用户消息作为问题，后面通过工具循环处理
            // 这里用最通用的 method：先按普通请求发，若返回 tool_calls 则继续循环
            return requestWithSearchTool(
                baseUrl, key, model, protocol, headers,
                body, userContent, historyPairs, path
            )
        }
        body.put("stream", false)
        if (protocol == ChannelProtocol.ANTHROPIC) {
            body.put("max_tokens", 4096)
        }

        val text = postChannelJson(baseUrl, key, protocol, headers, body, path)
        return parseResponse(protocol, text)
    }

    /** 带本地搜索工具的多轮请求：模型要求调用 web_search 时本地执行并回填。 */
    private fun requestWithSearchTool(
        baseUrl: String,
        key: String,
        model: String,
        protocol: String,
        headers: String,
        body: JSONObject,
        userContent: Any,
        historyPairs: List<Pair<String, String>>,
        path: String,
    ): DeepSeekReply {
        // 不支持工具协议的实现就直接普通请求
        val runner = searchRunner ?: return request(
            baseUrl, key, model, protocol, headers, "", userContent, historyPairs, false
        )
        val toolDef: JSONObject = when (protocol) {
            ChannelProtocol.ANTHROPIC -> JSONObject()
                .put("name", SEARCH_TOOL)
                .put("description", "搜索互联网获取最新信息，返回网页标题、链接和摘要。")
                .put(
                    "input_schema",
                    JSONObject()
                        .put("type", "object")
                        .put("properties", JSONObject().put(
                            "query", JSONObject().put("type", "string").put("description", "搜索关键词")
                        ))
                        .put("required", JSONArray().put("query"))
                )
            ChannelProtocol.RESPONSES -> JSONObject()
                .put("type", "function")
                .put("name", SEARCH_TOOL)
                .put("description", "搜索互联网获取最新信息，返回网页标题、链接和摘要。")
                .put(
                    "parameters",
                    JSONObject()
                        .put("type", "object")
                        .put("properties", JSONObject().put(
                            "query", JSONObject().put("type", "string").put("description", "搜索关键词")
                        ))
                        .put("required", JSONArray().put("query"))
                )
            else -> JSONObject()
                .put("type", "function")
                .put(
                    "function",
                    JSONObject()
                        .put("name", SEARCH_TOOL)
                        .put("description", "搜索互联网获取最新信息，返回网页标题、链接和摘要。")
                        .put(
                            "parameters",
                            JSONObject()
                                .put("type", "object")
                                .put("properties", JSONObject().put(
                                    "query", JSONObject().put("type", "string").put("description", "搜索关键词")
                                ))
                                .put("required", JSONArray().put("query"))
                        )
                )
        }

        var currentBody = body
        var toolOutcome: String? = null
        for (round in 0 until MAX_TOOL_ROUNDS) {
            val requestBody = JSONObject(currentBody.toString())
            requestBody.put("tools", JSONArray().put(toolDef))
            val text = postChannelJson(baseUrl, key, protocol, headers, requestBody, path)
            val json = JSONObject(text)
            val toolCall = extractToolCall(protocol, json)
            if (toolCall == null) {
                return parseResponse(protocol, text)
            }
            val (callId, query) = toolCall
            if (query.isBlank()) {
                toolOutcome = "搜索关键词为空"
            } else {
                toolOutcome = runner(query)
            }
            // 把模型消息 + 工具结果写回下一轮请求
            currentBody = appendToolResult(currentBody, protocol, json, callId, toolOutcome ?: "")
        }
        // 超过轮数限制：最后再问一次；仍要求模型调用工具时，把已拿到的结果整理成文字
        val finalBody = JSONObject(currentBody.toString())
        finalBody.put("tools", JSONArray().put(toolDef))
        val finalText = postChannelJson(baseUrl, key, protocol, headers, finalBody, path)
        if (extractToolCall(protocol, JSONObject(finalText)) == null) {
            return parseResponse(protocol, finalText)
        }
        if (toolOutcome.isNullOrBlank()) throw ApiException("模型一直要求调用搜索工具，没有得到最终回答")
        return DeepSeekReply(toolOutcome, null, 0.0, null)
    }

    /** 发一次 JSON 请求到渠道接口，返回响应文本。 */
    private fun postChannelJson(
        baseUrl: String, key: String, protocol: String, headers: String,
        body: JSONObject, path: String,
    ): String {
        val connection = (URL(endpoint(baseUrl, path)).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 180_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            if (protocol == ChannelProtocol.ANTHROPIC) {
                setRequestProperty("x-api-key", key)
                setRequestProperty("anthropic-version", "2023-06-01")
            } else {
                setRequestProperty("Authorization", "Bearer $key")
            }
            applyHeaders(this, headers)
        }
        activeConnection = connection
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (cancelled) throw CancelledException()
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() } ?: ""
            if (code !in 200..299) throw ApiException(httpErrorMessage(code, text))
            return text
        } finally {
            connection.disconnect()
            if (activeConnection === connection) activeConnection = null
        }
    }

    /** 从响应里取第一个工具调用（查询词），没有返回 null。 */
    private fun extractToolCall(protocol: String, json: JSONObject): Pair<String, String>? {
        when (protocol) {
            ChannelProtocol.ANTHROPIC -> {
                val blocks = json.optJSONArray("content") ?: return null
                for (i in 0 until blocks.length()) {
                    val b = blocks.optJSONObject(i) ?: continue
                    if (b.optString("type", "") == "tool_use") {
                        val input = b.optJSONObject("input")
                        return b.optString("id", "") to (input?.optString("query", "") ?: "")
                    }
                }
                return null
            }
            ChannelProtocol.RESPONSES -> {
                val output = json.optJSONArray("output") ?: return null
                for (i in 0 until output.length()) {
                    val item = output.optJSONObject(i) ?: continue
                    if (item.optString("type", "") == "function_call") {
                        val args = item.optString("arguments", "")
                        val q = try { JSONObject(args).optString("query", "") } catch (e: Exception) { "" }
                        return item.optString("call_id", item.optString("id", "")) to q
                    }
                }
                return null
            }
            else -> {
                val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: return null
                val message = choice.optJSONObject("message") ?: return null
                val calls = message.optJSONArray("tool_calls") ?: return null
                val call = calls.optJSONObject(0) ?: return null
                val q = try {
                    JSONObject(call.optJSONObject("function")?.optString("arguments", "") ?: "").optString("query", "")
                } catch (e: Exception) { "" }
                return call.optString("id", "") to q
            }
        }
    }

    /** 把「模型调用工具的回复 + 工具结果」追加到请求体里。 */
    private fun appendToolResult(
        body: JSONObject, protocol: String, response: JSONObject,
        callId: String, output: String,
    ): JSONObject {
        val next = JSONObject(body.toString())
        when (protocol) {
            ChannelProtocol.ANTHROPIC -> {
                val messages = next.optJSONArray("messages") ?: JSONArray()
                // 模型侧：把原 assistant 的 content 块（含 tool_use）原样保留，
                // 再在 user 消息里回传 tool_result
                val assistant = JSONArray()
                response.optJSONArray("content")?.let { blocks ->
                    for (i in 0 until blocks.length()) {
                        blocks.optJSONObject(i)?.let { assistant.put(it) }
                    }
                }
                messages.put(JSONObject().put("role", "assistant").put("content", assistant))
                messages.put(
                    JSONObject().put("role", "user").put(
                        "content", JSONArray().put(
                            JSONObject().put("type", "tool_result").put("tool_use_id", callId)
                                .put("content", output)
                        )
                    )
                )
                next.put("messages", messages)
            }
            ChannelProtocol.RESPONSES -> {
                val input = next.optJSONArray("input") ?: JSONArray()
                input.put(JSONObject().put("role", "user").put(
                    "content", JSONArray().put(
                        JSONObject().put("type", "function_call_output").put("call_id", callId)
                            .put("output", output)
                    )
                ))
                next.put("input", input)
            }
            else -> {
                val messages = next.optJSONArray("messages") ?: JSONArray()
                val choice = response.optJSONArray("choices")?.optJSONObject(0)
                val message = choice?.optJSONObject("message")
                if (message != null) messages.put(message)
                messages.put(
                    JSONObject().put("role", "tool").put("tool_call_id", callId).put("content", output)
                )
                next.put("messages", messages)
            }
        }
        return next
    }

    /** 解析三种协议的返回，统一成 DeepSeekReply。 */
    private fun parseResponse(protocol: String, text: String): DeepSeekReply {
        val json = JSONObject(text)
        if (protocol == ChannelProtocol.ANTHROPIC) {
            val blocks = json.optJSONArray("content") ?: JSONArray()
            val content = StringBuilder()
            val reasoning = StringBuilder()
            for (i in 0 until blocks.length()) {
                val block = blocks.optJSONObject(i) ?: continue
                when (block.optString("type", "")) {
                    "text" -> content.append(block.optString("text", ""))
                    "thinking" -> reasoning.append(block.optString("thinking", ""))
                }
            }
            val c = content.toString().trim()
            if (c.isEmpty()) throw ApiException("返回了空内容")
            val r = reasoning.toString().trim().ifEmpty { null }
            return DeepSeekReply(c, r, 0.0, parseUsage(json))
        }
        if (protocol == ChannelProtocol.RESPONSES) {
            val content = if (json.has("output_text")) {
                json.optString("output_text", "")
            } else {
                extractResponsesText(json.optJSONArray("output"))
            }
            if (content.isBlank()) throw ApiException("返回了空内容")
            return DeepSeekReply(content.trim(), null, 0.0, parseUsage(json))
        }
        // OpenAI 兼容
        val choice = json.optJSONArray("choices")?.optJSONObject(0)
            ?: throw ApiException("返回格式不对，没有 choices")
        val message = choice.optJSONObject("message")
            ?: throw ApiException("返回格式不对，没有 message")
        val content = message.optString("content", "").trim()
        if (content.isEmpty()) throw ApiException("返回了空内容")
        val reasoning = message.optString("reasoning_content", "").trim().ifEmpty { null }
        return DeepSeekReply(content, reasoning, 0.0, parseUsage(json))
    }

    private fun extractResponsesText(output: JSONArray?): String {
        val sb = StringBuilder()
        if (output == null) return ""
        for (i in 0 until output.length()) {
            val item = output.optJSONObject(i) ?: continue
            val content = item.optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val part = content.optJSONObject(j) ?: continue
                if (part.optString("type", "") == "output_text") {
                    sb.append(part.optString("text", ""))
                }
            }
        }
        return sb.toString()
    }

    private fun parseUsage(json: JSONObject): TokenUsage? {
        val usage = json.optJSONObject("usage") ?: return null
        val prompt = usage.optInt("input_tokens", usage.optInt("prompt_tokens", 0))
        val completion = usage.optInt("output_tokens", usage.optInt("completion_tokens", 0))
        val total = usage.optInt("total_tokens", prompt + completion)
        return TokenUsage(prompt, completion, total, 0, 0)
    }

    private fun applyHeaders(connection: HttpURLConnection, headers: String) {
        if (headers.isBlank()) return
        for (line in headers.lines()) {
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            val name = line.substring(0, idx).trim()
            val value = line.substring(idx + 1).trim()
            if (name.isNotEmpty()) connection.setRequestProperty(name, value)
        }
    }

    /** 把 Base URL 和路径拼起来：允许用户只填到 /v1 或整段地址。 */
    private fun endpoint(baseUrl: String, path: String): String {
        val base = baseUrl.trim().trimEnd('/')
        return if (base.endsWith(path)) base else base + path
    }

    private fun httpErrorMessage(code: Int, body: String): String {
        val detail = try {
            JSONObject(body).optJSONObject("error")?.optString("message") ?: ""
        } catch (e: Exception) {
            ""
        }
        val prefix = when (code) {
            401 -> "API Key 不对或已失效"
            403 -> "没有权限"
            404 -> "地址不对（检查 Base URL 和协议）"
            429 -> "请求太频繁，稍后再试"
            else -> "请求失败（HTTP $code）"
        }
        return if (detail.isNotBlank()) "$prefix：$detail" else prefix
    }

    class CancelledException : Exception("已取消")

    class ApiException(message: String) : Exception(message)

    companion object {
        private const val SEARCH_TOOL = "web_search"
        private const val MAX_TOOL_ROUNDS = 4
    }
}
