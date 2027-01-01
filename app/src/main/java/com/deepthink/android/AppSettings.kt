/*
 * 思考方式的设置：deepthink（自己写答案）或 DeepSeek（调 API）。
 *
 * - 设置存在 SharedPreferences，Key 只留在本机
 * - 没有 Key 时 DeepSeek 不可用，默认回到 deepthink
 */
package com.deepthink.android

import android.content.Context
import android.content.SharedPreferences

/** 思考方式 */
object ThinkingMode {
    /** 自己思考：提问后生成任务，自己作答并计时（默认） */
    const val SELF = "deepthink"

    /** 调用 DeepSeek API，由 AI 回答 */
    const val DEEPSEEK = "deepseek"

    /** 公益版（演示）：不联网，用预设话术回复 */
    const val PUBLIC = "public"

    /** 自定义 Agent（彩蛋）：自己设定人设，SELF 模式里写下的答案会以「答案发送方」的名义回来 */
    const val CUSTOM = "custom"
}

/** 联网搜索提供方 */
object SearchProvider {
    /** 官方：DeepSeek 服务端工具 deepseek_web_search */
    const val OFFICIAL = "official"
    /** 第三方：用户自己的搜索接口 */
    const val CUSTOM = "custom"
    /** AnySearch（可选，非官方推荐，只是方便） */
    const val ANYSEARCH = "anysearch"

    fun label(value: String): String = when (value) {
        CUSTOM -> "自定义"
        ANYSEARCH -> "AnySearch"
        else -> "官方"
    }
}

/** 自定义渠道兼容协议 */
object ChannelProtocol {
    const val OPENAI = "openai"
    const val ANTHROPIC = "anthropic"
    const val RESPONSES = "responses"

    fun label(value: String): String = when (value) {
        ANTHROPIC -> "Anthropic"
        RESPONSES -> "Responses"
        else -> "OpenAI"
    }
}

/** 思考深度：对应 DeepSeek 的 reasoning_effort；"none" 表示关掉 thinking */
object ThinkingDepth {
    const val NONE = "none"
    const val LOW = "low"
    const val HIGH = "high"
    const val MAX = "max"

    fun label(depth: String): String = when (depth) {
        LOW -> "低"
        HIGH -> "高"
        MAX -> "最高"
        else -> "不思考"
    }

    /** 翻译成 DeepSeek API 的 reasoning_effort 参数（只接受 low/high/max）；不思考返回 null。 */
    fun toReasoningEffort(depth: String): String? = when (depth) {
        LOW -> "low"
        HIGH -> "high"
        MAX -> "max"
        else -> null
    }

    /** 不思考时要显式关掉 thinking（模型默认是开着的）。 */
    fun disabled(depth: String): Boolean = depth == NONE
}

/** DeepSeek 模型（名称以官方文档为准，见 api-docs.deepseek.com/quick_start/pricing） */
object DeepSeekModel {
    /** deepseek-flash = DeepSeek-V4.1-Flash-1017 */
    const val FLASH = "deepseek-flash"

    /** deepseek-v4-pro = DeepSeek-V4-Pro-0813 */
    const val PRO = "deepseek-v4-pro"

    /** 界面上的短名 */
    fun shortLabel(model: String): String = when (model) {
        PRO -> "V4 Pro"
        else -> "V4.1 Flash"
    }

    /** 副标题：API 模型名 + 特点 */
    fun subtitle(model: String): String = when (model) {
        PRO -> "deepseek-v4-pro · 更强推理"
        else -> "deepseek-flash · 更快"
    }

    /** 两个模型都支持思考模式（V4 起默认开启）。 */
    fun supportsReasoning(model: String): Boolean = true
}

class AppSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("deepthink", Context.MODE_PRIVATE)

    /** 当前思考方式 */
    var mode: String
        get() = prefs.getString(KEY_MODE, ThinkingMode.SELF) ?: ThinkingMode.SELF
        set(value) = prefs.edit().putString(KEY_MODE, value).apply()

    /** DeepSeek 的 API Key */
    var apiKey: String
        get() = prefs.getString(KEY_API_KEY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_API_KEY, value.trim()).apply()

    /** 选中的 DeepSeek 模型 */
    var model: String
        get() = prefs.getString(KEY_MODEL, DeepSeekModel.FLASH) ?: DeepSeekModel.FLASH
        set(value) = prefs.edit().putString(KEY_MODEL, value).apply()

    /** 思考深度 */
    /** 思考深度；默认「高」——V4 关掉思考后回答质量下降明显。 */
    var depth: String
        get() = prefs.getString(KEY_DEPTH, ThinkingDepth.HIGH) ?: ThinkingDepth.HIGH
        set(value) = prefs.edit().putString(KEY_DEPTH, value).apply()

    /** 是否允许 DeepSeek 联网搜索（服务端工具 deepseek_web_search）。 */
    var webSearch: Boolean
        get() = prefs.getBoolean(KEY_WEB_SEARCH, false)
        set(value) = prefs.edit().putBoolean(KEY_WEB_SEARCH, value).apply()

    /** 自定义 Agent（彩蛋）：名字 */
    var agentName: String
        get() = prefs.getString(KEY_AGENT_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_AGENT_NAME, value.trim()).apply()

    /** 自定义 Agent（彩蛋）：人设 / 提示词 */
    var agentPrompt: String
        get() = prefs.getString(KEY_AGENT_PROMPT, "") ?: ""
        set(value) = prefs.edit().putString(KEY_AGENT_PROMPT, value.trim()).apply()

    /** 自定义渠道（Agent）：名称 */
    var channelName: String
        get() = prefs.getString(KEY_CHANNEL_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CHANNEL_NAME, value.trim()).apply()

    /** 自定义渠道（Agent）：兼容协议 OpenAI / Anthropic / Responses */
    var channelProtocol: String
        get() = prefs.getString(KEY_CHANNEL_PROTOCOL, ChannelProtocol.OPENAI) ?: ChannelProtocol.OPENAI
        set(value) = prefs.edit().putString(KEY_CHANNEL_PROTOCOL, value).apply()

    /** 自定义渠道：Base URL */
    var channelBaseUrl: String
        get() = prefs.getString(KEY_CHANNEL_BASE_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CHANNEL_BASE_URL, value.trim()).apply()

    /** 自定义渠道：API Key */
    var channelApiKey: String
        get() = prefs.getString(KEY_CHANNEL_API_KEY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CHANNEL_API_KEY, value.trim()).apply()

    /** 自定义渠道：请求头（每行一个「Key: Value」，可选） */
    var channelHeaders: String
        get() = prefs.getString(KEY_CHANNEL_HEADERS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CHANNEL_HEADERS, value).apply()

    /** 自定义渠道：模型名 */
    var channelModel: String
        get() = prefs.getString(KEY_CHANNEL_MODEL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CHANNEL_MODEL, value.trim()).apply()

    /** 自定义渠道是否可用（选了它且有 Base URL + Key + 模型）。 */
    val channelReady: Boolean
        get() = channelBaseUrl.isNotBlank() && channelApiKey.isNotBlank() && channelModel.isNotBlank()

    /** 联网搜索提供方：official / custom / anysearch */
    var searchProvider: String
        get() = prefs.getString(KEY_SEARCH_PROVIDER, SearchProvider.OFFICIAL) ?: SearchProvider.OFFICIAL
        set(value) = prefs.edit().putString(KEY_SEARCH_PROVIDER, value).apply()

    /** 第三方自定义搜索：接口地址（POST JSON，见 SearchClient） */
    var customSearchUrl: String
        get() = prefs.getString(KEY_CUSTOM_SEARCH_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CUSTOM_SEARCH_URL, value.trim()).apply()

    /** 第三方自定义搜索：API Key（可选） */
    var customSearchKey: String
        get() = prefs.getString(KEY_CUSTOM_SEARCH_KEY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CUSTOM_SEARCH_KEY, value.trim()).apply()

    /** AnySearch API Key（可留空，匿名有额度） */
    var anysearchKey: String
        get() = prefs.getString(KEY_ANYSEARCH_KEY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_ANYSEARCH_KEY, value.trim()).apply()

    /** AnySearch 每次返回的结果数 */
    var anysearchMaxResults: Int
        get() = prefs.getInt(KEY_ANYSEARCH_MAX_RESULTS, 10)
        set(value) = prefs.edit().putInt(KEY_ANYSEARCH_MAX_RESULTS, value.coerceIn(1, 50)).apply()

    /** DeepSeek 是否可用（选了它且有 Key）。 */
    val deepseekReady: Boolean
        get() = apiKey.isNotBlank()

    companion object {
        private const val KEY_MODE = "thinking_mode"
        private const val KEY_API_KEY = "deepseek_api_key"
        private const val KEY_MODEL = "deepseek_model"
        private const val KEY_DEPTH = "thinking_depth"
        private const val KEY_WEB_SEARCH = "web_search"
        private const val KEY_AGENT_NAME = "custom_agent_name"
        private const val KEY_AGENT_PROMPT = "custom_agent_prompt"
        private const val KEY_CHANNEL_NAME = "channel_name"
        private const val KEY_CHANNEL_PROTOCOL = "channel_protocol"
        private const val KEY_CHANNEL_BASE_URL = "channel_base_url"
        private const val KEY_CHANNEL_API_KEY = "channel_api_key"
        private const val KEY_CHANNEL_HEADERS = "channel_headers"
        private const val KEY_CHANNEL_MODEL = "channel_model"
        private const val KEY_SEARCH_PROVIDER = "search_provider"
        private const val KEY_CUSTOM_SEARCH_URL = "custom_search_url"
        private const val KEY_CUSTOM_SEARCH_KEY = "custom_search_key"
        private const val KEY_ANYSEARCH_KEY = "anysearch_key"
        private const val KEY_ANYSEARCH_MAX_RESULTS = "anysearch_max_results"
    }
}
