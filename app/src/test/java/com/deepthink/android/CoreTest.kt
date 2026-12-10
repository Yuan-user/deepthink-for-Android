/*
 * 自己思考 (deepthink) —— 逻辑层测试，逐条移植自桌面版 tests/test_core.py（21 项）。
 *
 * 运行： ./gradlew test
 */
package com.deepthink.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 可手动推进的时钟，用来确定性地测试计时。 */
class FakeClock(private var value: Long = 1_000_000L) {
    fun now(): Long = value

    fun tick(seconds: Double) {
        value += (seconds * 1000.0).toLong()
    }
}

class FormatSecondsTests {
    @Test
    fun integerSecondsHaveNoDecimal() {
        assertEquals("0", formatSeconds(0.0))
        assertEquals("5", formatSeconds(5.0))
        assertEquals("12", formatSeconds(12.0))
    }

    @Test
    fun fractionalSecondsKeepOneDecimal() {
        assertEquals("7.3", formatSeconds(7.34))
        assertEquals("7.4", formatSeconds(7.36))
    }

    @Test
    fun overAMinute() {
        assertEquals("1分00秒", formatSeconds(60.0))
        assertEquals("2分05秒", formatSeconds(125.4))
    }

    @Test
    fun negativeIsClamped() {
        assertEquals("0", formatSeconds(-3.0))
    }
}

class BuildReplyTests {
    @Test
    fun requiredFormatHeaderNewlineAnswer() {
        val reply = buildReply(5.0, "因为三分之二的用户会在这里流失。")
        assertEquals("已深度思考5秒：\n因为三分之二的用户会在这里流失。", reply)
        assertEquals("已深度思考5秒：", reply.substringBefore('\n'))
    }

    @Test
    fun answerIsTrimmedAndMultilineKept() {
        val reply = buildReply(3.2, "  第一行\n第二行\n\n")
        assertEquals("已深度思考3.2秒：\n第一行\n第二行", reply)
    }
}

class FlowTests {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var session: Session
    private lateinit var clock: FakeClock

    @Before
    fun setUp() {
        clock = FakeClock()
        session = Session(File(folder.root, "session.json"), clock = { clock.now() })
    }

    @Test
    fun questionAloneNeverProducesAnAnswer() {
        session.submitQuestion("我们的产品为什么留不住用户？")
        assertEquals(listOf(ROLE_USER, ROLE_SYSTEM), session.messages.map { it.role })
        assertEquals(1, session.pendingTasks.size)
        assertTrue(session.blocked)
    }

    @Test
    fun questionBecomesTheTask() {
        val question = "我们的产品为什么留不住用户？"
        val task = session.submitQuestion(question)
        assertEquals(question, task.question)
        assertTrue(task.isPending)
        assertSame(task, session.currentTask)
    }

    @Test
    fun answerProducesReplyInRequiredFormat() {
        val task = session.submitQuestion("我们的产品为什么留不住用户？")
        session.startTimer(task.id)
        clock.tick(12.4)
        val reply = session.submitAnswer("因为新用户前三分钟没看到价值。").second

        assertEquals(ROLE_REPLY, reply.role)
        assertEquals("已深度思考12.4秒：\n因为新用户前三分钟没看到价值。", reply.text)
        assertEquals(12.4, reply.seconds ?: 0.0, 0.001)
        assertFalse(session.blocked)
        assertEquals(0, session.pendingTasks.size)
    }

    @Test
    fun timerOnlyCountsAfterStart() {
        val task = session.submitQuestion("问题")
        clock.tick(300.0) // 提问之后发呆 5 分钟
        session.startTimer(task.id)
        clock.tick(2.0)
        val reply = session.submitAnswer("答案").second
        assertEquals("已深度思考2秒：\n答案", reply.text)
    }

    @Test
    fun cannotAnswerWithoutStartingTimer() {
        val task = session.submitQuestion("问题")
        assertFalse(session.isTiming)
        // 没点「开始作答」就发送：按桌面版行为秒数为 0，但任务确实完成
        val reply = session.submitAnswer("答案").second
        assertEquals("已深度思考0秒：\n答案", reply.text)
        assertEquals(TASK_DONE, task.status)
    }

    @Test
    fun cannotAnswerTwice() {
        val task = session.submitQuestion("问题")
        session.startTimer(task.id)
        clock.tick(1.0)
        session.submitAnswer("答案")
        try {
            session.submitAnswer("再来一次")
            fail("应当抛出 RuleViolation")
        } catch (expected: RuleViolation) {
            // ok
        }
    }

    @Test
    fun emptyAnswerIsRejected() {
        val task = session.submitQuestion("问题")
        session.startTimer(task.id)
        try {
            session.submitAnswer("   \n  ")
            fail("应当抛出 IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(task.isPending)
            assertTrue(session.isTiming)
        }
    }

    @Test
    fun emptyQuestionIsRejected() {
        try {
            session.submitQuestion("   ")
            fail("应当抛出 IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertEquals(0, session.messages.size)
        }
    }

    @Test
    fun multipleQuestionsQueueUpInOrder() {
        val first = session.submitQuestion("第一个问题")
        session.submitQuestion("第二个问题")
        assertEquals(2, session.pendingTasks.size)
        assertSame(first, session.currentTask)

        session.startTimer(first.id)
        clock.tick(4.0)
        session.submitAnswer("第一个答案")
        assertEquals("第二个问题", session.pendingTasks[0].question)
    }

    @Test
    fun cancelTimerCreatesNoReply() {
        val task = session.submitQuestion("问题")
        session.startTimer(task.id)
        clock.tick(30.0)
        session.cancelTimer()
        assertFalse(session.isTiming)
        assertTrue(task.isPending)
        assertEquals(0.0, session.elapsedSeconds(), 0.0)
    }

    @Test
    fun statusTextReflectsState() {
        assertTrue(session.statusText().contains("开始提问"))
        val task = session.submitQuestion("问题")
        assertTrue(session.statusText().contains("待完成"))
        session.startTimer(task.id)
        assertTrue(session.statusText().contains("计时中"))
        clock.tick(3.0)
        session.submitAnswer("答案")
        assertTrue(session.statusText().contains("暂无待完成任务"))
    }
}

class PersistenceTests {
    @get:Rule
    val folder = TemporaryFolder()

    private fun newSession(file: File, clock: FakeClock = FakeClock()) =
        Session(file, clock = { clock.now() })

    @Test
    fun roundTripKeepsTranscriptAndPendingTasks() {
        val clock = FakeClock()
        val path = File(folder.root, "session.json")
        val session = newSession(path, clock)
        val done = session.submitQuestion("已完成的问题")
        session.startTimer(done.id)
        clock.tick(9.0)
        session.submitAnswer("已完成的答案")
        session.submitQuestion("还没回答的问题")

        val reopened = newSession(path)
        assertTrue(reopened.load())
        // 提问+提示、回复、提问+提示 = 5 条
        assertEquals(5, reopened.messages.size)
        assertEquals("已深度思考9秒：\n已完成的答案", reopened.messages[2].text)
        assertEquals(ROLE_REPLY, reopened.messages[2].role)
        assertEquals(1, reopened.pendingTasks.size)
        assertEquals("还没回答的问题", reopened.pendingTasks[0].question)
        assertFalse(reopened.isTiming)
    }

    @Test
    fun savedFileIsReadableJson() {
        val path = File(folder.root, "session.json")
        val session = newSession(path)
        session.submitQuestion("问题")
        assertTrue(path.exists())
        val data = org.json.JSONObject(path.readText(Charsets.UTF_8))
        assertEquals(ROLE_USER, data.getJSONArray("messages").getJSONObject(0).getString("role"))
        assertEquals(TASK_PENDING, data.getJSONArray("tasks").getJSONObject(0).getString("status"))
    }

    @Test
    fun missingOrBrokenFileStartsEmpty() {
        val missing = newSession(File(folder.root, "nope.json"))
        assertFalse(missing.load())
        assertEquals(0, missing.messages.size)

        val brokenPath = File(folder.root, "broken.json")
        brokenPath.writeText("{ not json")
        val broken = newSession(brokenPath)
        assertFalse(broken.load())
        assertEquals(0, broken.messages.size)
    }

    @Test
    fun markdownExportContainsBothSides() {
        val clock = FakeClock()
        val session = newSession(File(folder.root, "session.json"), clock)
        val task = session.submitQuestion("问题")
        session.startTimer(task.id)
        clock.tick(6.0)
        session.submitAnswer("答案")
        val markdown = session.transcriptMarkdown()
        assertTrue(markdown.contains("**我：** 问题"))
        assertTrue(markdown.contains("已深度思考6秒："))
        assertTrue(markdown.contains("答案"))
    }
}
