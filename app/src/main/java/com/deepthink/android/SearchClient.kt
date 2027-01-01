/*
 * 联网搜索提供方（官方 / 自定义 / AnySearch）。
 *
 * 官方：DeepSeek 服务端工具 deepseek_web_search（内容由 DeepSeek 返回，不在这里发搜索请求）。
 * 自定义：用户自己的搜索接口（POST JSON）。
 * AnySearch：可选第三方接口（非本应用推荐，写出来只是方便）。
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

/** 一条搜索结果 */
data class SearchHit(
    val title: String,
    val url: String,
    val snippet: String = "",
)

/** 搜索结果（给模型用的工具输出） */
data class SearchResult(
    val query: String,
    val hits: List<SearchHit>,
) {
    fun toToolText(): String {
        if (hits.isEmpty()) return "没有搜到相关结果：$query"
        val sb = StringBuilder()
        sb.append("关于「$query」的搜索结果：\n")
        hits.forEachIndexed { i, hit ->
            sb.append("${i + 1}. ${hit.title.ifBlank { "（无标题）" }}\n")
            if (hit.url.isNotBlank()) sb.append("   ${hit.url}\n")
            if (hit.snippet.isNotBlank()) sb.append("   ${hit.snippet.take(300)}\n")
        }
        return sb.toString().trim()
    }
}

/** AnySearch / 自定义搜索的 HTTP 客户端（只用系统自带 HttpURLConnection）。 */
class SearchClient {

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
            // 忽略
        }
        activeConnection = null
    }

    /**
     * 发一次搜索。[provider] 是 SearchProvider 的值，这里只处理 custom / anysearch；
     * official 由 DeepSeek 服务端工具负责，调用方不该走到这里。
     */
    fun search(
        provider: String,
        query: String,
        settings: AppSettings,
        onSuccess: (SearchResult) -> Unit,
        onError: (String) -> Unit,
    ) {
        cancelled = false
        Thread {
            try {
                val result = when (provider) {
                    SearchProvider.ANYSEARCH -> searchAnySearch(query, settings)
                    else -> searchCustom(query, settings)
                }
                if (cancelled) return@Thread
                main.post { if (!cancelled) onSuccess(result) }
            } catch (e: Exception) {
                if (cancelled) return@Thread
                val message = when (e) {
                    is SearchException -> e.message ?: "搜索失败"
                    is java.net.SocketTimeoutException -> "搜索超时，检查网络后重试"
                    is java.net.UnknownHostException -> "搜索接口连不上，检查地址和网络"
                    else -> "搜索失败：${e.message ?: e.javaClass.simpleName}"
                }
                main.post { onError(message) }
            }
        }.start()
    }

    // ------------------------------------------------------------ AnySearch

    private fun searchAnySearch(query: String, settings: AppSettings): SearchResult {
        val body = JSONObject()
            .put("query", query)
            .put("max_results", settings.anysearchMaxResults.coerceIn(1, 50))
        val key = settings.anysearchKey
        val headers = mutableListOf(
            "Accept" to "application/json",
            "x-anysearch-client" to "deepthink-android",
        )
        if (key.isNotBlank()) headers.add("Authorization" to "Bearer $key")
        val text = postJson(ANYSEARCH_SEARCH_URL, body, headers)
        val json = JSONObject(text)
        val code = json.optInt("code", 0)
        if (code != 0) {
            val msg = json.optString("message", "AnySearch 返回错误 $code")
            throw SearchException(anySearchError(code, msg))
        }
        val data = json.optJSONObject("data")
        val arr = data?.optJSONArray("results") ?: JSONArray()
        val hits = mutableListOf<SearchHit>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url", "")
            if (url.isBlank()) continue
            hits.add(SearchHit(
                title = o.optString("title", ""),
                url = url,
                snippet = o.optString("snippet", "").ifBlank { o.optString("content", "") },
            ))
        }
        return SearchResult(query, hits)
    }

    private fun anySearchError(code: Int, message: String): String = when (code) {
        401, 403 -> "AnySearch API Key 不对或已失效（没填 Key 可免 Key 试用）"
        402 -> "AnySearch 免费额度用完了，需要配置 API Key 或稍后再试"
        429 -> "AnySearch 请求太频繁，稍后再试"
        else -> "AnySearch 搜索失败：$message"
    }

    // ------------------------------------------------------------ 自定义接口

    /**
     * 自定义搜索接口约定（最普遍的格式，尽量宽松地解析）：
     *   POST <url>  JSON { "query": "...", "max_results": 10 }
     *   可选请求头 Authorization: Bearer <key>
     * 返回任意一种：
     *   { "results": [ {"title","url","snippet"} ] }
     *   { "data": { "results": [...] } } / { "data": [...] }
     *   { "items": [...] } / 直接是数组
     */
    private fun searchCustom(query: String, settings: AppSettings): SearchResult {
        val url = settings.customSearchUrl
        if (url.isBlank()) throw SearchException("还没填自定义搜索接口地址")
        val body = JSONObject()
            .put("query", query)
            .put("q", query)
            .put("max_results", 10)
        val headers = mutableListOf("Accept" to "application/json")
        val key = settings.customSearchKey
        if (key.isNotBlank()) headers.add("Authorization" to "Bearer $key")
        val text = postJson(url, body, headers)
        return SearchResult(query, parseCustomResults(text))
    }

    /** 尽量宽松地解析各种常见搜索接口的返回结构。 */
    private fun parseCustomResults(text: String): List<SearchHit> {
        val trimmed = text.trim()
        val hits = mutableListOf<SearchHit>()
        fun addArray(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url", "").ifBlank { o.optString("link", "") }
                if (url.isBlank()) continue
                hits.add(SearchHit(
                    title = o.optString("title", "").ifBlank { o.optString("name", "") },
                    url = url,
                    snippet = o.optString("snippet", "").ifBlank { o.optString("description", "") }
                        .ifBlank { o.optString("content", "") },
                ))
            }
        }
        if (trimmed.startsWith("[")) {
            addArray(JSONArray(trimmed))
            return hits
        }
        val json = JSONObject(trimmed)
        addArray(json.optJSONArray("results"))
        if (hits.isNotEmpty()) return hits
        addArray(json.optJSONArray("items"))
        if (hits.isNotEmpty()) return hits
        val data = json.opt("data")
        if (data is JSONArray) addArray(data)
        if (data is JSONObject) {
            addArray(data.optJSONArray("results"))
            if (hits.isEmpty()) addArray(data.optJSONArray("items"))
            if (hits.isEmpty()) addArray(data.optJSONArray("hits"))
        }
        if (hits.isEmpty()) addArray(json.optJSONArray("hits"))
        return hits
    }

    // ------------------------------------------------------------ HTTP

    private fun postJson(urlText: String, body: JSONObject, headers: List<Pair<String, String>>): String {
        val connection = (URL(urlText).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 40_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            for ((name, value) in headers) setRequestProperty(name, value)
        }
        activeConnection = connection
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
            } ?: ""
            if (code !in 200..299) {
                val detail = try {
                    JSONObject(text).optString("message", "")
                        .ifBlank { JSONObject(text).optJSONObject("error")?.optString("message", "") ?: "" }
                } catch (e: Exception) {
                    ""
                }
                val prefix = when (code) {
                    401, 403 -> "API Key 不对或已失效"
                    404 -> "接口地址不对"
                    429 -> "请求太频繁，稍后再试"
                    else -> "搜索接口返回 HTTP $code"
                }
                throw SearchException(if (detail.isNotBlank()) "$prefix：$detail" else prefix)
            }
            return text
        } finally {
            connection.disconnect()
            if (activeConnection === connection) activeConnection = null
        }
    }

    class SearchException(message: String) : Exception(message)

    companion object {
        private const val ANYSEARCH_SEARCH_URL = "https://api.anysearch.com/v1/search"
    }
}
