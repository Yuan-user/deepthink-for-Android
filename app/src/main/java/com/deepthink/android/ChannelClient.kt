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
                    question, userContent, historyPairs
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

    private fun request(
        baseUrl: String,
        key: String,
        model: String,
        protocol: String,
        headers: String,
        question: String,
        userContent: Any,
        historyPairs: List<Pair<String, String>>,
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
        body.put("stream", false)
        if (protocol == ChannelProtocol.ANTHROPIC) {
            body.put("max_tokens", 4096)
        }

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
            val text = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
            } ?: ""
            if (code !in 200..299) throw ApiException(httpErrorMessage(code, text))
            return parseResponse(protocol, text)
        } finally {
            connection.disconnect()
            if (activeConnection === connection) activeConnection = null
        }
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
}
