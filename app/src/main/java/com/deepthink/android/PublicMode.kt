/*
 * deepseek 公益版（bushi）：不联网，用预设话术应付提问。
 *
 * 纯演示 / 玩梗用。回复会在记录里标注「公益版」，和真正的 DeepSeek 区分开。
 */
package com.deepthink.android

object PublicMode {

    /** 预设话术（按顺序轮流使用，带点敷衍和装忙） */
    private val LINES = listOf(
        "这个问题问得很有深度。我的建议是：先别急，容我再想想。（公益版名额已用完，正在排队中）",
        "已收到你的问题。经过 3 秒认真思考，我宣布：这个问题的答案在你自己心里。（本期回答额度已发放完毕）",
        "服务器当前在排队中，前边还有 1024 位，预计 3 天后回复。要不你先自己推一下？",
        "你说得对，但是《公益版》是由赤石科技自主研发的一款……（后面内容需要充值后解锁）",
        "思考了很久，得出的结论是：这个问题我也想知道答案。",
        "抱歉，公益版算力有限，已将你的问题转接给隔壁的 deepthink 处理，请到「任务」页自己作答。",
        "感谢您的提问！公益版工作人员正在加急处理，请耐心等待……（其实根本没人处理）",
        "这个问题太复杂了，超出公益版的理解范围。建议升级到付费版，或者问问你妈。",
    )

    /** 自定义 Agent（彩蛋）的默认人设与默认发言方式 */
    const val CUSTOM_AGENT_NAME = "Custom Agent"
    const val CUSTOM_AGENT_PROMPT = "你是一个自定义 Agent。请用第一人称、带点自信地回应提问。"

    private var cursor = 0

    /** 取一句预设话术 */
    @Synchronized
    fun nextLine(): String {
        val line = LINES[cursor % LINES.size]
        cursor++
        return line
    }
}
