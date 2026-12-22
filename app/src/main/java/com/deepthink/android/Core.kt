/*
 * 自己思考 (deepthink) —— 核心逻辑层，逐条移植自桌面版 deepthink/core.py。
 *
 * 这一层不依赖任何界面，只负责：
 *  - 会话状态机：提出问题 -> 挂起任务 -> 完成作答 -> 生成「已深度思考XX秒：」回复
 *  - 计时：从点「开始作答」到点「发送」的真实时长
 *  - 持久化：会话写到本地 JSON，关掉再打开还在
 *  - 导出：把会话导出成 Markdown 文本
 *
 * 规则的唯一来源就在这里：只要还有没完成的任务，就不会有任何「回答」进入对话。
 */
package com.deepthink.android

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

const val APP_NAME = "deepthink"
const val APP_SUBTITLE = "deepthink"
const val APP_TITLE = "$APP_NAME · $APP_SUBTITLE"
const val VERSION = "1.8.0"

/** 消息角色 */
const val ROLE_USER = "user"     // 用户提出的问题
const val ROLE_REPLY = "reply"   // 「AI」侧的回复（其实是你自己的思考）
const val ROLE_SYSTEM = "system" // 系统提示

/** 任务状态 */
const val TASK_PENDING = "pending"
const val TASK_DONE = "done"

const val THINKING_HEADER = "已深度思考%s秒："

/** DeepSeek V4 系列的上下文窗口（1M tokens）。 */
const val CONTEXT_WINDOW = 1_000_000
const val DEFAULT_HOLD_PROMPT = "我还不能回答你，请先完成当前任务。"

/**
 * 把秒数格式化成适合放进「已深度思考XX秒：」的字符串。
 * 不足 60 秒用一位小数（7.3 秒），整数秒不显示小数点（12 秒）；超过 60 秒用「1分05秒」。
 */
fun formatSeconds(seconds: Double): String {
    val s = seconds.coerceAtLeast(0.0)
    if (s < 60) {
        val rounded = Math.round(s * 10.0) / 10.0
        if (Math.abs(rounded - Math.round(rounded)) < 1e-9) {
            return Math.round(rounded).toString()
        }
        return String.format(Locale.US, "%.1f", rounded)
    }
    val total = Math.round(s)
    val minutes = total / 60
    val secs = total % 60
    return "${minutes}分${String.format(Locale.US, "%02d", secs)}秒"
}

/** 按产品规定的格式拼装回复：`已深度思考XX秒：` 换行，然后是用户的回答。 */
fun buildReply(elapsedSeconds: Double, answer: String): String =
    String.format(THINKING_HEADER, formatSeconds(elapsedSeconds)) + "\n" + answer.trim()

fun nowIso(): String =
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())

/** ISO 时间 -> 「21:00:07」 */
fun clockOfIso(iso: String): String {
    val idx = iso.indexOf('T')
    return if (idx >= 0 && iso.length >= idx + 9) iso.substring(idx + 1, idx + 9) else ""
}

/** ISO 时间 -> 「2026-09-11 21:00:07」 */
fun prettyOfIso(iso: String): String = iso.replace('T', ' ')

data class Message(
    val role: String,
    val text: String,
    val ts: String = nowIso(),
    val seconds: Double? = null,
    /** DeepSeek 的思考链（仅 AI 回复有，可展开查看） */
    val reasoning: String? = null,
    /** 回复来源：deepthink 自己作答 / DeepSeek / 公益版；用于判断哪些能作为上下文 */
    val source: String? = null,
    /** DeepSeek 本次请求的 token 用量（老消息没有） */
    val usage: TokenUsage? = null,
    /** 用户随问题附带的图片（应用私有目录里的文件名） */
    val images: List<String>? = null,
    /** 用户随问题附带的文件（应用私有目录里的文件名） */
    val files: List<String>? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("role", role)
        put("text", text)
        put("ts", ts)
        seconds?.let { put("seconds", it) }
        reasoning?.let { put("reasoning", it) }
        source?.let { put("source", it) }
        images?.takeIf { it.isNotEmpty() }?.let { list ->
            put("images", JSONArray().apply { list.forEach { put(it) } })
        }
        files?.takeIf { it.isNotEmpty() }?.let { list ->
            put("files", JSONArray().apply { list.forEach { put(it) } })
        }
        usage?.let {
            put(
                "usage",
                JSONObject()
                    .put("prompt", it.promptTokens)
                    .put("completion", it.completionTokens)
                    .put("total", it.totalTokens)
                    .put("cache_hit", it.cacheHitTokens)
                    .put("cache_miss", it.cacheMissTokens)
            )
        }
    }

    companion object {
        fun fromJson(data: JSONObject): Message = Message(
            role = data.optString("role", ROLE_SYSTEM),
            text = data.optString("text", ""),
            ts = data.optString("ts", nowIso()),
            seconds = if (data.has("seconds") && !data.isNull("seconds")) data.optDouble("seconds") else null,
            reasoning = if (data.has("reasoning") && !data.isNull("reasoning")) data.optString("reasoning") else null,
            source = if (data.has("source") && !data.isNull("source")) data.optString("source") else null,
            usage = data.optJSONObject("usage")?.let {
                TokenUsage(
                    promptTokens = it.optInt("prompt", 0),
                    completionTokens = it.optInt("completion", 0),
                    totalTokens = it.optInt("total", 0),
                    cacheHitTokens = it.optInt("cache_hit", 0),
                    cacheMissTokens = it.optInt("cache_miss", 0),
                )
            },
            images = stringListFrom(data.optJSONArray("images")),
            files = stringListFrom(data.optJSONArray("files")),
        )

        private fun stringListFrom(array: JSONArray?): List<String>? {
            if (array == null || array.length() == 0) return null
            val out = mutableListOf<String>()
            for (i in 0 until array.length()) {
                val value = array.optString(i, "")
                if (value.isNotBlank()) out.add(value)
            }
            return out.ifEmpty { null }
        }
    }
}

/** 一个「必须自己回答」的任务，问题就是用户自己提的那个问题。 */
data class Task(
    val question: String,
    val id: String = UUID.randomUUID().toString().replace("-", "").take(12),
    val createdAt: String = nowIso(),
    var finishedAt: String? = null,
    var answer: String? = null,
    var elapsed: Double? = null,
    var status: String = TASK_PENDING,
    val images: List<String> = emptyList(),
    val files: List<String> = emptyList(),
) {
    val isPending: Boolean get() = status == TASK_PENDING

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("question", question)
        put("created_at", createdAt)
        put("finished_at", finishedAt ?: JSONObject.NULL)
        put("answer", answer ?: JSONObject.NULL)
        elapsed?.let { put("elapsed", it) }
        put("status", status)
        if (images.isNotEmpty()) put("images", JSONArray().apply { images.forEach { put(it) } })
        if (files.isNotEmpty()) put("files", JSONArray().apply { files.forEach { put(it) } })
    }

    companion object {
        fun fromJson(data: JSONObject): Task = Task(
            question = data.optString("question", ""),
            id = data.optString("id", UUID.randomUUID().toString().take(12)),
            createdAt = data.optString("created_at", nowIso()),
            finishedAt = if (data.has("finished_at") && !data.isNull("finished_at")) data.optString("finished_at") else null,
            answer = if (data.has("answer") && !data.isNull("answer")) data.optString("answer") else null,
            elapsed = if (data.has("elapsed") && !data.isNull("elapsed")) data.optDouble("elapsed") else null,
            status = data.optString("status", TASK_DONE),
            images = arraysToList(data.optJSONArray("images")),
            files = arraysToList(data.optJSONArray("files")),
        )

        private fun arraysToList(array: JSONArray?): List<String> {
            if (array == null || array.length() == 0) return emptyList()
            val out = mutableListOf<String>()
            for (i in 0 until array.length()) {
                val value = array.optString(i, "")
                if (value.isNotBlank()) out.add(value)
            }
            return out
        }
    }
}

/** 试图跳过任务直接拿答案时抛出。 */
class RuleViolation(message: String) : RuntimeException(message)

/**
 * 一次会话的完整状态与规则实现。
 *
 * 不变式：`pending_tasks.size == 提问次数 - 作答次数`，且回复只能由 [submitAnswer] 产生。
 */
class Session(
    val dataPath: File,
    private val clock: () -> Long = { SystemClock.elapsedRealtime() },
    var onHoldPromptChanged: (() -> Unit)? = null,
) {
    val messages = mutableListOf<Message>()
    val tasks = mutableListOf<Task>()

    /** 提问后「拒绝作答」时显示的提示文字，可在应用内修改（留空则恢复默认）。 */
    var holdPrompt: String = DEFAULT_HOLD_PROMPT
        set(value) {
            field = value.trim().ifEmpty { DEFAULT_HOLD_PROMPT }
        }

    /** 计时期间切走应用时暂存的草稿（不写进会话记录）。 */
    var draftAnswer: String = ""

    /** 提问输入框里已附加的图片 / 文件（应用私有目录里的文件名），发送后清空 */
    val draftImages = mutableListOf<String>()
    val draftFiles = mutableListOf<String>()

    /** 下一个答案的署名来源（自定义 Agent 彩蛋用；默认是 deepthink） */
    var pendingSource: String = ThinkingMode.SELF

    // 计时状态（不持久化）
    private var timerTaskId: String? = null
    private var timerStartedAtMs: Long? = null
    var persistenceOk: Boolean = true
        private set

    val pendingTasks: List<Task> get() = tasks.filter { it.isPending }

    /** 最需要处理的任务：优先返回正在计时的那一个，否则是最早挂起的。 */
    val currentTask: Task?
        get() {
            val id = timerTaskId
            if (id != null) {
                tasks.firstOrNull { it.id == id && it.isPending }?.let { return it }
            }
            return pendingTasks.firstOrNull()
        }

    val isTiming: Boolean get() = timerTaskId != null && timerStartedAtMs != null

    /** 是否处于「必须先完成任务」状态。 */
    val blocked: Boolean get() = pendingTasks.isNotEmpty()

    fun elapsedSeconds(): Double {
        if (!isTiming) return 0.0
        return ((clock() - timerStartedAtMs!!) / 1000.0).coerceAtLeast(0.0)
    }

    fun statusText(): String {
        val pending = pendingTasks.size
        if (isTiming) {
            return "计时中 · ${formatSeconds(elapsedSeconds())} 秒 · 写完后点“发送”"
        }
        if (pending > 0) {
            return "有待完成的任务 $pending 个 · 完成作答后才会收到回答"
        }
        if (messages.isEmpty()) {
            return "开始提问吧 —— 不过答案要你自己先想出来"
        }
        return "暂无待完成任务 · 提问后会生成新的思考任务"
    }

    fun taskIndex(taskId: String): Int = tasks.indexOfFirst { it.id == taskId }

    fun findTask(taskId: String?): Task? {
        if (taskId == null) return null
        val index = taskIndex(taskId)
        return if (index >= 0) tasks[index] else null
    }

    // ------------------------------------------------------------ 命令：提问

    /** 提出一个问题：记入对话，并生成一个待完成的任务。这一步不会产生任何回复。 */
    fun submitQuestion(text: String): Task {
        val question = text.trim()
        if (question.isEmpty()) throw IllegalArgumentException("问题不能为空")
        val images = draftImages.toList()
        val files = draftFiles.toList()
        val task = Task(question = question, images = images, files = files)
        tasks.add(task)
        messages.add(Message(role = ROLE_USER, text = question, images = images, files = files))
        messages.add(Message(role = ROLE_SYSTEM, text = holdPrompt))
        draftImages.clear()
        draftFiles.clear()
        save()
        return task
    }

    // ------------------------------------------------------------ 命令：计时

    /** 点击「开始作答」：开始为该任务计时。 */
    fun startTimer(taskId: String? = null): Task {
        val task = (if (taskId != null) findTask(taskId) else currentTask)
            ?: throw RuleViolation("没有待完成的任务")
        if (!task.isPending) throw RuleViolation("这个任务已经完成了")
        timerTaskId = task.id
        timerStartedAtMs = clock()
        return task
    }

    /** 放弃本次计时（不生成任何回复）。 */
    fun cancelTimer() {
        timerTaskId = null
        timerStartedAtMs = null
        draftAnswer = ""
    }

    // ------------------------------------------------------------ 命令：作答 / 发送

    /**
     * 点击「发送」：结束计时，把答案作为回复写回询问界面。
     * 这是唯一能产生回复的入口。
     */
    fun submitAnswer(answer: String, taskId: String? = null): Pair<Task, Message> {
        val task = (if (taskId != null) findTask(taskId) else currentTask)
            ?: throw RuleViolation("没有待完成的任务")
        if (!task.isPending) throw RuleViolation("这个任务已经完成了")

        val trimmed = answer.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("回答不能为空：先写下你的思考，再发送")

        val elapsed = elapsedSeconds()
        task.status = TASK_DONE
        task.answer = trimmed
        task.elapsed = elapsed
        task.finishedAt = nowIso()

        timerTaskId = null
        timerStartedAtMs = null
        draftAnswer = ""

        val reply = Message(
            role = ROLE_REPLY,
            text = buildReply(elapsed, trimmed),
            seconds = elapsed,
            source = pendingSource.also { pendingSource = ThinkingMode.SELF },
        )
        messages.add(reply)
        save()
        return task to reply
    }

    // ------------------------------------------------------------ AI 模式（DeepSeek / 公益版）

    /**
     * AI 模式下提问：只把问题记进会话，**不生成待完成的任务**，也不插入
     * 「我还不能回答你」提示 —— 这个提示是 deepthink 模式的规则，AI 模式直接回答。
     */
    /**
     * 修复历史数据：旧版本在 AI 模式下也会生成任务，切到 AI 模式时可以清掉这些残留的待完成任务。
     * 返回清理数量。
     */
    fun dropPendingTasks(): Int {
        val before = tasks.size
        tasks.removeAll { it.isPending }
        if (tasks.size != before) {
            cancelTimer()
            save()
        }
        return before - tasks.size
    }

    fun submitAiQuestion(text: String) {
        val question = text.trim()
        if (question.isEmpty()) throw IllegalArgumentException("问题不能为空")
        val images = draftImages.toList()
        val files = draftFiles.toList()
        messages.add(Message(role = ROLE_USER, text = question, images = images, files = files))
        draftImages.clear()
        draftFiles.clear()
        save()
    }

    /**
     * DeepSeek 模式的回答：不经过任务规则（那是 deepthink 模式的「必须自己作答」），
     * 直接用同样的「已深度思考X秒：」格式写回会话。
     */
    fun addAiReply(
        content: String,
        elapsedSeconds: Double,
        reasoning: String? = null,
        source: String = ThinkingMode.DEEPSEEK,
        usage: TokenUsage? = null,
    ) {
        messages.add(
            Message(
                role = ROLE_REPLY,
                text = buildReply(elapsedSeconds, content),
                seconds = elapsedSeconds,
                reasoning = reasoning?.trim()?.ifEmpty { null },
                source = source,
                usage = usage,
            )
        )
        save()
    }

    /** DeepSeek 出错时的提示，作为系统消息留在会话里。 */
    fun addPlainReply(text: String) {
        messages.add(Message(role = ROLE_SYSTEM, text = text))
        save()
    }

    /**
     * 用户取消了一次 AI 请求：问题留在会话里，后面补一条「已取消」标记。
     */
    fun markCancelled(question: String, source: String = ThinkingMode.DEEPSEEK) {
        messages.add(
            Message(
                role = ROLE_SYSTEM,
                text = "已取消：$question",
                source = source,
            )
        )
        save()
    }

    /** 撤回队列里还没发出去的提问（连同它在会话里的那条一起删掉）。 */
    fun withdrawQueuedQuestion(question: String): Boolean {
        val index = messages.indexOfLast { it.role == ROLE_USER && it.text == question }
        if (index < 0) return false
        messages.removeAt(index)
        save()
        return true
    }

    // ------------------------------------------------------------ 命令：其他

    fun clear() {
        messages.clear()
        tasks.clear()
        cancelTimer()
        save()
    }

    fun updateHoldPrompt(prompt: String) {
        holdPrompt = prompt
        save()
        onHoldPromptChanged?.invoke()
    }

    /** 上下文窗口上限：V4 系列为 1M tokens。 */
    val contextWindow: Int get() = CONTEXT_WINDOW

    fun transcriptMarkdown(): String {
        val lines = mutableListOf<String>()
        lines.add("# $APP_NAME 对话记录")
        lines.add("")
        lines.add("导出时间：${nowIso()}")
        lines.add("")
        for (message in messages) {
            when (message.role) {
                ROLE_USER -> lines.add("**我：** ${message.text}")
                ROLE_REPLY -> lines.add("**$APP_NAME：** ${message.text}")
                else -> lines.add("> ${message.text}")
            }
            lines.add("")
        }
        return lines.joinToString("\n").trimEnd() + "\n"
    }

    val hasExportable: Boolean get() = messages.isNotEmpty()

    // ------------------------------------------------------------ 持久化

    fun toJson(): JSONObject = JSONObject().apply {
        put("version", VERSION)
        put("saved_at", nowIso())
        put("hold_prompt", holdPrompt)
        put("messages", JSONArray().apply { messages.forEach { put(it.toJson()) } })
        put("tasks", JSONArray().apply { tasks.forEach { put(it.toJson()) } })
    }

    fun save(): Boolean {
        persistenceOk = safeWriteJson(dataPath, toJson())
        return persistenceOk
    }

    /** 读取历史会话。文件不存在或损坏时返回 false（并从空会话开始）。 */
    fun load(): Boolean {
        val raw = try {
            if (!dataPath.exists()) return false
            dataPath.readText(Charsets.UTF_8)
        } catch (e: Exception) {
            return false
        }
        val data = try {
            JSONObject(raw)
        } catch (e: Exception) {
            return false
        }
        holdPrompt = data.optString("hold_prompt", DEFAULT_HOLD_PROMPT)
            .takeIf { it.isNotBlank() } ?: DEFAULT_HOLD_PROMPT
        messages.clear()
        data.optJSONArray("messages")?.let { array ->
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { messages.add(Message.fromJson(it)) }
            }
        }
        tasks.clear()
        data.optJSONArray("tasks")?.let { array ->
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { tasks.add(Task.fromJson(it)) }
            }
        }
        return true
    }

    private fun safeWriteJson(path: File, payload: JSONObject): Boolean = try {
        path.parentFile?.mkdirs()
        val tmp = File(path.path + ".tmp")
        tmp.writeText(payload.toString(2), Charsets.UTF_8)
        if (!tmp.renameTo(path)) {
            path.writeText(payload.toString(2), Charsets.UTF_8)
            tmp.delete()
        }
        true
    } catch (e: Exception) {
        false
    }
}
