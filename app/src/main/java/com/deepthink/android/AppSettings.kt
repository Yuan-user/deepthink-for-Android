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
}

/** 思考深度：对应 DeepSeek 的 reasoning_effort；"none" 表示不思考 */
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

    /** 翻译成 DeepSeek API 的 reasoning_effort 参数；不思考返回 null（不传）。 */
    fun toReasoningEffort(depth: String): String? = when (depth) {
        LOW -> "low"
        HIGH, MAX -> "high"
        else -> null
    }
}

/** DeepSeek 模型 */
object DeepSeekModel {
    const val CHAT = "deepseek-chat"
    const val REASONER = "deepseek-reasoner"

    fun label(model: String): String = when (model) {
        REASONER -> "deepseek-reasoner（带推理）"
        else -> "deepseek-chat（快速）"
    }

    /** 只有 reasoner 支持思考深度参数。 */
    fun supportsReasoning(model: String): Boolean = model == REASONER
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
        get() = prefs.getString(KEY_MODEL, DeepSeekModel.CHAT) ?: DeepSeekModel.CHAT
        set(value) = prefs.edit().putString(KEY_MODEL, value).apply()

    /** 思考深度 */
    var depth: String
        get() = prefs.getString(KEY_DEPTH, ThinkingDepth.NONE) ?: ThinkingDepth.NONE
        set(value) = prefs.edit().putString(KEY_DEPTH, value).apply()

    /** DeepSeek 是否可用（选了它且有 Key）。 */
    val deepseekReady: Boolean
        get() = apiKey.isNotBlank()

    companion object {
        private const val KEY_MODE = "thinking_mode"
        private const val KEY_API_KEY = "deepseek_api_key"
        private const val KEY_MODEL = "deepseek_model"
        private const val KEY_DEPTH = "thinking_depth"
    }
}
