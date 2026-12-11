/*
 * 自己思考 (deepthink) —— Android 界面层。
 *
 * 手机上是单栏布局（桌面版是左侧边栏 + 双栏），但配色、文案、规则与桌面版一致：
 *  - 会话：像普通 AI 对话软件一样提问，但提出后只会收到「我还不能回答你，请先完成当前任务。」
 *  - 任务：对着问题自己作答，点「开始作答」开始计时，点「发送」结束计时，
 *          答案以「已深度思考XX秒：」+ 你的回答 的形式回到会话界面。
 *
 * 全部用系统控件 + 代码搭建，不依赖 AndroidX。
 */
package com.deepthink.android

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Locale

private const val C_BG_APP = 0xFF0B0D12.toInt()
private const val C_BG_SIDEBAR = 0xFF0F1218.toInt()
private const val C_BG_CARD = 0xFF141924.toInt()
private const val C_BG_INPUT = 0xFF12161F.toInt()
private const val C_BG_ELEVATED = 0xFF1B2130.toInt()
private const val C_BORDER = 0xFF232A38.toInt()
private const val C_ACCENT = 0xFF7C6CFF.toInt()
private const val C_ACCENT_DEEP = 0xFF5B4BE0.toInt()
private const val C_TEXT = 0xFFE8EBF2.toInt()
private const val C_TEXT_DIM = 0xFF9BA3B4.toInt()
private const val C_TEXT_FAINT = 0xFF5E6779.toInt()
private const val C_OK = 0xFF4ADE80.toInt()
private const val C_WARN = 0xFFFBBF24.toInt()
private const val C_DANGER_BG = 0xFF3A1D22.toInt()
private const val C_REPLY_BODY = 0xFFCDE9D8.toInt()
private const val C_USER_LABEL = 0xFFBDB4FF.toInt()
private const val C_BANNER_BG = 0xFF1A1730.toInt()
private const val C_BANNER_FG = 0xFFC9C2FF.toInt()

private const val PAGE_CHAT = 0
private const val PAGE_TASK = 1

private fun dp(context: Context, value: Float): Int =
    (value * context.resources.displayMetrics.density).toInt()


class MainActivity : Activity() {

    private lateinit var session: Session
    private val handler = Handler(Looper.getMainLooper())

    // 根布局
    private lateinit var root: FrameLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var chatPage: LinearLayout
    private lateinit var taskPage: LinearLayout

    // 会话页
    private lateinit var transcriptScroll: ScrollView
    private lateinit var transcript: LinearLayout
    private lateinit var banner: LinearLayout
    private lateinit var bannerLabel: TextView
    private lateinit var questionInput: EditText
    private lateinit var questionHint: TextView
    private lateinit var sendQuestionButton: TextView
    private var askingInline = false
    private var savedDraft = ""

    // 任务页
    private lateinit var taskMeta: TextView
    private lateinit var taskQuestion: TextView
    private lateinit var copyQuestionButton: TextView
    private lateinit var timerLabel: TextView
    private lateinit var answerInput: EditText
    private lateinit var taskHint: TextView
    private lateinit var startButton: TextView
    private lateinit var sendAnswerButton: TextView
    private lateinit var taskEmptyText: TextView

    // 底部切换栏
    private lateinit var navChat: TextView
    private lateinit var navTask: TextView

    // 底部状态条
    private lateinit var statusDot: TextView
    private lateinit var statusLabel: TextView

    private var page = PAGE_CHAT

    /** 计时器上次显示的文本，数字没变就不重设，避免无谓的界面刷新。 */
    private var lastTimerText = ""

    /**
     * 计时刷新：显示一位小数，每 100ms 检查一次，只有数字真的变了才更新文本。
     * 50ms 一轮能保证 0.1 秒的跳变不会漏掉，同时不做多余的界面操作。
     */
    private val ticker = object : Runnable {
        override fun run() {
            if (!session.isTiming) return
            refreshTimerViews()
            handler.postDelayed(this, 50)
        }
    }

    // ------------------------------------------------------------ 生命周期

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = Session(File(filesDir, "session.json"))
        session.onHoldPromptChanged = { refreshSessionCopy() }
        session.load()
        // 上次退出时正在计时：计时作废，任务回到「待作答」（秒数不跨重启累计）
        session.cancelTimer()
        buildUi()
        val startPage = savedInstanceState?.getInt(STATE_PAGE) ?: PAGE_CHAT
        showPage(startPage)
        answerInput.setText(savedInstanceState?.getString(STATE_DRAFT) ?: "")
        refreshAll()
        updateNav()
        maybeShowDisclaimer()
    }

    override fun onPause() {
        super.onPause()
        // 计时期间离开应用：把正在写的内容存下来（计时器按真实时间继续走）
        if (session.isTiming) {
            session.draftAnswer = answerInput.text.toString()
            session.save()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 作答框被别的窗口打断（切走、锁屏）时恢复计时
        if (hasFocus && session.isTiming) startTicker()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_PAGE, page)
        outState.putString(STATE_DRAFT, if (showingPlaceholder()) "" else answerInput.text.toString())
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (askingInline && page == PAGE_CHAT) {
            cancelInlineQuestion()
            return
        }
        if (page != PAGE_CHAT) {
            showPage(PAGE_CHAT)
            return
        }
        super.onBackPressed()
    }

    // ------------------------------------------------------------ 构建界面

    private fun buildUi() {
        root = FrameLayout(this)
        root.setBackgroundColor(C_BG_APP)

        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        root.addView(column)

        // 顶部标题栏
        column.addView(buildTopBar())

        // 页面区域
        val pages = FrameLayout(this)
        pages.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        column.addView(pages)

        chatPage = LinearLayout(this)
        chatPage.orientation = LinearLayout.VERTICAL
        pages.addView(chatPage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        buildChatPage()

        taskPage = LinearLayout(this)
        taskPage.orientation = LinearLayout.VERTICAL
        taskPage.visibility = View.GONE
        pages.addView(taskPage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        buildTaskPage()

        // 底部切换栏 + 状态条
        bottomBar = LinearLayout(this)
        bottomBar.orientation = LinearLayout.VERTICAL
        bottomBar.setBackgroundColor(C_BG_SIDEBAR)
        column.addView(bottomBar)
        bottomBar.addView(buildNavRow())
        bottomBar.addView(buildStatusRow())

        setContentView(root)
    }

    private fun buildTopBar(): View {
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(this, 18f), dp(this, 12f), dp(this, 8f), dp(this, 12f))
        bar.setBackgroundColor(C_BG_APP)

        val logo = ImageView(this)
        logo.setImageResource(R.mipmap.ic_launcher)
        bar.addView(logo, LinearLayout.LayoutParams(dp(this, 30f), dp(this, 30f)))

        val title = text("自己思考", 17f, C_TEXT, bold = true)
        title.setPadding(dp(this, 10f), 0, 0, 0)
        bar.addView(title)

        val sub = text(" · deepthink", 12f, C_TEXT_FAINT)
        bar.addView(sub)

        val spacer = View(this)
        bar.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))

        // 会话页顶部显示「新建问题」，任务页不显示
        val newQuestion = actionButton("＋ 提问", primary = false, compact = true) { onNewQuestionButton() }
        newQuestion.id = View.generateViewId()
        topBarNewQuestion = newQuestion
        bar.addView(newQuestion)

        val menu = actionButton("⋯", primary = false, compact = true) { showMenu() }
        val menuParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        menuParams.marginStart = dp(this, 6f)
        bar.addView(menu, menuParams)

        return bar
    }

    private lateinit var topBarNewQuestion: TextView

    private fun buildChatPage() {
        // 顶部提示条：有未完成任务时出现
        banner = LinearLayout(this)
        banner.orientation = LinearLayout.HORIZONTAL
        banner.gravity = Gravity.CENTER_VERTICAL
        banner.setPadding(dp(this, 14f), dp(this, 8f), dp(this, 8f), dp(this, 8f))
        banner.background = rounded(C_BANNER_BG, 12f, C_ACCENT_DEEP)
        val bannerParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        bannerParams.setMargins(dp(this, 16f), dp(this, 0f), dp(this, 16f), dp(this, 10f))
        chatPage.addView(banner, bannerParams)

        bannerLabel = text(DEFAULT_HOLD_PROMPT, 13f, C_BANNER_FG)
        bannerLabel.maxLines = 2
        banner.addView(bannerLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val goAnswer = actionButton("去作答 →", primary = true, compact = true) { showPage(PAGE_TASK) }
        banner.addView(goAnswer)

        // 对话记录
        transcriptScroll = ScrollView(this)
        transcriptScroll.isFillViewport = true
        transcriptScroll.clipToPadding = false
        transcriptScroll.setPadding(dp(this, 16f), 0, dp(this, 16f), 0)
        transcriptScroll.isVerticalScrollBarEnabled = false
        val transcriptParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        transcriptParams.setMargins(0, dp(this, 4f), 0, 0)
        chatPage.addView(transcriptScroll, transcriptParams)

        transcript = LinearLayout(this)
        transcript.orientation = LinearLayout.VERTICAL
        // 少量内容时贴底显示，像聊天软件一样
        transcriptScroll.addView(transcript, ViewGroup.MarginLayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // 提问输入区
        val composer = LinearLayout(this)
        composer.orientation = LinearLayout.VERTICAL
        composer.background = rounded(C_BG_INPUT, 16f, C_BORDER)
        composer.setPadding(dp(this, 4f), dp(this, 6f), dp(this, 4f), dp(this, 6f))
        val composerParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        composerParams.setMargins(dp(this, 12f), dp(this, 8f), dp(this, 12f), dp(this, 12f))
        chatPage.addView(composer, composerParams)

        questionInput = EditText(this)
        questionInput.background = null
        questionInput.hint = "问点什么……（答案得你自己想）"
        questionInput.setHintTextColor(C_TEXT_FAINT)
        questionInput.setTextColor(C_TEXT)
        questionInput.textSize = 15f
        questionInput.minLines = 1
        questionInput.maxLines = 4
        questionInput.inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        questionInput.imeOptions = EditorInfo.IME_ACTION_SEND
        questionInput.setSingleLine(false)
        questionInput.setOnEditorActionListener { _, actionId, event ->
            val enter = actionId == EditorInfo.IME_ACTION_SEND ||
                    (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER &&
                            event.action == KeyEvent.ACTION_DOWN)
            if (enter) {
                if (session.blocked) {
                    if (askingInline) cancelInlineQuestion() else sendQuestion()
                } else {
                    sendQuestion()
                }
                true
            } else false
        }
        questionInput.setPadding(dp(this, 12f), dp(this, 4f), dp(this, 12f), dp(this, 4f))
        composer.addView(questionInput)
        questionInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                refreshSendState()
            }
        })

        val composerRow = LinearLayout(this)
        composerRow.orientation = LinearLayout.HORIZONTAL
        composerRow.gravity = Gravity.CENTER_VERTICAL
        composerRow.setPadding(dp(this, 10f), 0, dp(this, 4f), dp(this, 2f))
        composer.addView(composerRow)

        questionHint = text("提问后需要先完成思考任务", 12f, C_TEXT_FAINT)
        questionHint.maxLines = 1
        questionHint.ellipsize = TextUtils.TruncateAt.END
        composerRow.addView(questionHint, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        sendQuestionButton = actionButton("发送", primary = true, compact = false) { sendQuestion() }
        composerRow.addView(sendQuestionButton)
    }

    private fun buildTaskPage() {
        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        scroll.isVerticalScrollBarEnabled = false
        scroll.setPadding(dp(this, 16f), dp(this, 4f), dp(this, 16f), dp(this, 8f))
        taskPage.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        scroll.addView(content)

        // 任务卡片
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.background = rounded(C_BG_CARD, 16f, C_BORDER)
        card.setPadding(dp(this, 16f), dp(this, 12f), dp(this, 12f), dp(this, 14f))
        content.addView(card)

        val cardHead = LinearLayout(this)
        cardHead.orientation = LinearLayout.HORIZONTAL
        cardHead.gravity = Gravity.CENTER_VERTICAL
        card.addView(cardHead)

        taskMeta = text("暂无任务", 12f, C_ACCENT)
        cardHead.addView(taskMeta, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        copyQuestionButton = actionButton("复制问题", primary = false, compact = true) {
            val task = session.currentTask ?: return@actionButton
            copyToClipboard(task.question)
            setStatus("已复制到剪贴板", C_OK)
        }
        cardHead.addView(copyQuestionButton)

        taskQuestion = text("", 17f, C_TEXT, bold = true)
        val qParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        qParams.topMargin = dp(this, 8f)
        qParams.bottomMargin = dp(this, 6f)
        card.addView(taskQuestion, qParams)

        taskEmptyText = text("\uD83C\uDF89 所有任务都完成了，去会话里提问吧。", 13f, C_TEXT_DIM)
        taskEmptyText.visibility = View.GONE
        content.addView(taskEmptyText)

        // 你的答案 + 计时
        val editorHead = LinearLayout(this)
        editorHead.orientation = LinearLayout.HORIZONTAL
        editorHead.gravity = Gravity.CENTER_VERTICAL
        val headParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        headParams.setMargins(dp(this, 2f), dp(this, 16f), dp(this, 2f), 0)
        content.addView(editorHead, headParams)

        val answerTitle = text("你的答案", 15f, C_TEXT, bold = true)
        editorHead.addView(answerTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        timerLabel = text("", 20f, C_OK, mono = true, bold = true)
        editorHead.addView(timerLabel)

        answerInput = EditText(this)
        answerInput.background = rounded(C_BG_INPUT, 14f, C_BORDER)
        answerInput.setHintTextColor(C_TEXT_FAINT)
        answerInput.setTextColor(C_TEXT)
        answerInput.textSize = 15f
        answerInput.gravity = Gravity.TOP or Gravity.START
        answerInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        answerInput.minLines = 6
        answerInput.setPadding(dp(this, 14f), dp(this, 12f), dp(this, 14f), dp(this, 12f))
        answerInput.isVerticalScrollBarEnabled = true
        // 外接键盘：Esc 放弃本次计时（对齐桌面版快捷键）
        answerInput.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_ESCAPE && event.action == KeyEvent.ACTION_UP) {
                cancelTimer()
                true
            } else false
        }
        val answerParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        answerParams.topMargin = dp(this, 10f)
        content.addView(answerInput, answerParams)
        answerInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                refreshSendAnswerState()
            }
        })

        taskHint = text("", 13f, C_TEXT_DIM)
        val hintParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        hintParams.topMargin = dp(this, 12f)
        content.addView(taskHint, hintParams)

        // 操作按钮
        val actions = LinearLayout(this)
        actions.orientation = LinearLayout.HORIZONTAL
        actions.gravity = Gravity.END
        val actionParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        actionParams.topMargin = dp(this, 10f)
        content.addView(actions, actionParams)

        val cancel = actionButton("放弃计时", primary = false, compact = false) { cancelTimer() }
        actions.addView(cancel)

        val spacer = View(this)
        actions.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))

        startButton = actionButton("开始作答", primary = true, compact = false) { startTimer() }
        val startParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        startParams.marginStart = dp(this, 8f)
        actions.addView(startButton, startParams)

        sendAnswerButton = actionButton("发送", primary = true, compact = false) { sendAnswer() }
        val sendParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        sendParams.marginStart = dp(this, 8f)
        actions.addView(sendAnswerButton, sendParams)

        // 已写但没开始计时时的提醒
        setPlaceholder()
    }

    private fun buildNavRow(): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(dp(this, 10f), dp(this, 6f), dp(this, 10f), 0)
        row.setBackgroundColor(C_BG_SIDEBAR)

        navChat = navItem("💬  询问")
        navChat.setOnClickListener { showPage(PAGE_CHAT) }
        row.addView(navChat, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        navTask = navItem("🧠  任务")
        navTask.setOnClickListener { showPage(PAGE_TASK) }
        val taskParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        taskParams.marginStart = dp(this, 8f)
        row.addView(navTask, taskParams)

        return row
    }

    private fun buildStatusRow(): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(this, 20f), dp(this, 6f), dp(this, 20f), dp(this, 8f))
        row.setBackgroundColor(C_BG_SIDEBAR)

        statusDot = text("●", 10f, C_OK)
        row.addView(statusDot)

        statusLabel = text("", 12f, C_TEXT_DIM)
        statusLabel.maxLines = 2
        val labelParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        labelParams.marginStart = dp(this, 6f)
        row.addView(statusLabel, labelParams)

        return row
    }

    // ------------------------------------------------------------ 小控件工厂

    private fun text(
        value: String,
        sizeSp: Float,
        color: Int,
        bold: Boolean = false,
        mono: Boolean = false,
    ): TextView {
        val view = TextView(this)
        view.text = value
        view.textSize = sizeSp
        view.setTextColor(color)
        view.typeface = when {
            mono && bold -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            mono -> Typeface.MONOSPACE
            bold -> Typeface.DEFAULT_BOLD
            else -> Typeface.DEFAULT
        }
        return view
    }

    private fun rounded(fill: Int, radiusDp: Float, stroke: Int? = null): GradientDrawable {
        val drawable = GradientDrawable()
        drawable.shape = GradientDrawable.RECTANGLE
        drawable.cornerRadius = dp(this, radiusDp).toFloat()
        drawable.setColor(fill)
        if (stroke != null) drawable.setStroke(dp(this, 1f), stroke)
        return drawable
    }

    private fun ripple(fill: Int): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(0x33FFFFFF.toInt()), rounded(fill, 10f), null)

    private fun actionButton(
        label: String,
        primary: Boolean,
        compact: Boolean,
        onClick: () -> Unit,
    ): TextView {
        val view = TextView(this)
        view.text = label
        view.textSize = if (compact) 12.5f else 14.5f
        view.typeface = Typeface.DEFAULT_BOLD
        view.gravity = Gravity.CENTER
        view.isClickable = true
        view.isFocusable = true
        val fill = if (primary) C_ACCENT else C_BG_ELEVATED
        view.setTextColor(if (primary) Color.WHITE else C_TEXT)
        view.background = ripple(fill)
        val h = if (compact) 6 else 9
        val v = if (compact) 14 else 20
        view.setPadding(dp(this, v.toFloat()), dp(this, h.toFloat()), dp(this, v.toFloat()), dp(this, h.toFloat()))
        view.setOnClickListener { onClick() }
        return view
    }

    private fun navItem(label: String): TextView {
        val view = TextView(this)
        view.text = label
        view.textSize = 14f
        view.typeface = Typeface.DEFAULT_BOLD
        view.gravity = Gravity.CENTER
        view.setPadding(0, dp(this, 10f), 0, dp(this, 10f))
        view.isClickable = true
        return view
    }

    // ------------------------------------------------------------ 页面切换

    private fun showPage(target: Int) {
        // 没有任务时也可以进任务页，界面会提示为空
        page = target
        chatPage.visibility = if (page == PAGE_CHAT) View.VISIBLE else View.GONE
        taskPage.visibility = if (page == PAGE_TASK) View.VISIBLE else View.GONE
        if (page == PAGE_TASK) hideKeyboard()
        updateNav()
        refreshAll()
        if (page == PAGE_CHAT) scrollTranscriptToBottom()
    }

    private fun updateNav() {
        styleNav(navChat, page == PAGE_CHAT)
        val pending = session.pendingTasks.size
        val label = if (pending > 0) "🧠  任务  $pending" else "🧠  任务"
        navTask.text = label
        styleNav(navTask, page == PAGE_TASK)
        topBarNewQuestion.visibility = if (page == PAGE_CHAT) View.GONE else View.VISIBLE
        topBarNewQuestion.text = if (askingInline && page == PAGE_CHAT) "取消" else "＋ 提问"
    }

    private fun styleNav(view: TextView, selected: Boolean) {
        view.setTextColor(if (selected) C_TEXT else C_TEXT_DIM)
        view.background = if (selected) rounded(C_BG_ELEVATED, 10f, C_BORDER) else ripple(C_BG_SIDEBAR)
    }

    // ------------------------------------------------------------ 渲染：会话

    private fun refreshAll() {
        renderTranscript()
        refreshSessionCopy()
        refreshTaskCard()
        refreshStatus()
        updateNav()
    }

    private fun refreshSessionCopy() {
        val blocked = session.blocked
        banner.visibility = if (blocked) View.VISIBLE else View.GONE
        bannerLabel.text = session.holdPrompt
        questionInput.isEnabled = !blocked
        if (blocked) {
            questionHint.text = "先完成任务再来提问"
            questionHint.setTextColor(C_WARN)
            questionInput.setText("")
            sendQuestionButton.text = "先完成任务"
        } else {
            questionHint.text = "提问后需要先完成思考任务"
            questionHint.setTextColor(C_TEXT_FAINT)
            questionInput.isEnabled = true
            sendQuestionButton.text = "发送"
        }
        refreshSendState()
    }

    private fun renderTranscript() {
        transcript.removeAllViews()
        if (session.messages.isEmpty()) {
            val emptyTitle = text("开始第一次深度思考", 15f, C_TEXT, bold = true)
            emptyTitle.setPadding(0, dp(this, 18f), 0, dp(this, 6f))
            transcript.addView(emptyTitle)

            val emptyBody = text(
                "在下面提问，然后去「任务」把答案自己想出来 ——\n" +
                        "「AI 的回答」就是你自己写下的答案。",
                13f, C_TEXT_DIM
            )
            emptyBody.setLineSpacing(dp(this, 3f).toFloat(), 1f)
            emptyBody.setPadding(0, 0, 0, dp(this, 16f))
            transcript.addView(emptyBody)
            return
        }

        for (message in session.messages) {
            when (message.role) {
                ROLE_USER -> {
                    val stamp = clockOfIso(message.ts)
                    val label = text("你 · $stamp", 12f, C_USER_LABEL)
                    label.gravity = Gravity.END
                    val lp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    lp.topMargin = dp(this, 12f)
                    transcript.addView(label, lp)

                    val bubble = LinearLayout(this)
                    bubble.orientation = LinearLayout.VERTICAL
                    bubble.background = rounded(C_BG_ELEVATED, 14f, C_BORDER)
                    bubble.setPadding(dp(this, 14f), dp(this, 10f), dp(this, 14f), dp(this, 10f))
                    val body = text(message.text, 15f, C_TEXT)
                    bubble.addView(body)

                    val wrap = LinearLayout(this)
                    wrap.gravity = Gravity.END
                    val wrapLp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    wrapLp.topMargin = dp(this, 4f)
                    wrap.addView(bubble, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = dp(this@MainActivity, 28f) })
                    transcript.addView(wrap, wrapLp)
                }

                ROLE_REPLY -> {
                    val header = text("已深度思考${formatSeconds(message.seconds ?: 0.0)}秒：", 15f, C_OK, bold = true)
                    val headerLp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    headerLp.topMargin = dp(this, 14f)
                    transcript.addView(header, headerLp)

                    val body = message.text.substringAfter('\n', "")
                    val bodyView = text(body, 15f, C_REPLY_BODY)
                    bodyView.setLineSpacing(dp(this, 3f).toFloat(), 1f)
                    bodyView.setPadding(dp(this, 2f), dp(this, 4f), dp(this, 8f), dp(this, 4f))
                    transcript.addView(bodyView)

                    val stamp = text("自己思考 · ${clockOfIso(message.ts)}", 12f, C_TEXT_FAINT)
                    val stampLp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    stampLp.topMargin = dp(this, 8f)
                    stampLp.bottomMargin = dp(this, 4f)
                    transcript.addView(stamp, stampLp)
                }

                else -> {
                    val hint = text("提示：${message.text}", 12.5f, C_WARN)
                    hint.setLineSpacing(dp(this, 2f).toFloat(), 1f)
                    val lp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    lp.topMargin = dp(this, 8f)
                    lp.bottomMargin = dp(this, 4f)
                    transcript.addView(hint, lp)
                }
            }
        }
        scrollTranscriptToBottom()
    }

    private fun scrollTranscriptToBottom() {
        transcriptScroll.post {
            transcriptScroll.fullScroll(View.FOCUS_DOWN)
        }
    }

    private fun refreshSendState() {
        val hasText = questionInput.text.toString().trim().isNotEmpty()
        val enabled = hasText && !session.blocked
        setButtonEnabled(sendQuestionButton, enabled, primary = true)
    }

    // ------------------------------------------------------------ 渲染：任务

    private fun refreshTaskCard() {
        val task = session.currentTask
        val timing = session.isTiming

        if (task == null) {
            taskMeta.text = "暂无待完成任务"
            taskMeta.setTextColor(C_OK)
            copyQuestionButton.visibility = View.GONE
            taskQuestion.text = ""
            taskQuestion.visibility = View.GONE
            taskEmptyText.visibility = View.VISIBLE
            timerLabel.text = ""
            taskHint.text = "去「询问」提问后，这里会生成一个需要你自己回答的任务。"
            taskHint.setTextColor(C_TEXT_DIM)
            setAnswerEnabled(false)
            answerInput.setText("")
            startButton.visibility = View.GONE
            sendAnswerButton.visibility = View.GONE
            return
        }

        taskQuestion.visibility = View.VISIBLE
        taskEmptyText.visibility = View.GONE
        copyQuestionButton.visibility = View.VISIBLE
        val index = session.taskIndex(task.id) + 1
        taskMeta.text = "任务 #$index · ${prettyOfIso(task.createdAt)} · 状态：" +
                if (timing) "计时中" else "待作答"
        taskMeta.setTextColor(C_ACCENT)
        taskQuestion.text = task.question

        if (timing) {
            timerLabel.setTextColor(C_OK)
            taskHint.text = "计时进行中：写完你的思考后点「发送」，计时会同时结束。" +
                    if (session.pendingTasks.size > 1) "\n还有 ${session.pendingTasks.size - 1} 个任务在排队。" else ""
            taskHint.setTextColor(C_TEXT_DIM)
            startButton.visibility = View.GONE
            sendAnswerButton.visibility = View.VISIBLE
            setAnswerEnabled(true)
            if (answerInput.text.toString().isEmpty() && session.draftAnswer.isNotEmpty()) {
                answerInput.setText(session.draftAnswer)
                answerInput.setSelection(answerInput.text.length)
            }
            refreshTimerViews()
        } else {
            timerLabel.text = ""
            taskHint.text = if (realAnswer().isBlank())
                "点「开始作答」开始计时并解锁输入框。作弊没用：秒数会写进回答里。"
            else
                "点「开始作答」开始计时（已经写好的内容会保留）。"
            taskHint.setTextColor(C_TEXT_DIM)
            startButton.visibility = View.VISIBLE
            startButton.text = "开始作答"
            sendAnswerButton.visibility = View.GONE
            setAnswerEnabled(false)
        }
        updateNav()
        refreshStatus()
    }

    private fun refreshTimerViews() {
        val text = String.format(Locale.US, "%.1f 秒", session.elapsedSeconds())
        if (text != lastTimerText) {
            lastTimerText = text
            timerLabel.text = text
        }
    }

    private fun refreshSendAnswerState() {
        // 发送按钮在计时期间始终可点，空答案由 sendAnswer() 拦下并提示
    }

    // ------------------------------------------------------------ 状态条与按钮

    private fun setButtonEnabled(view: TextView, enabled: Boolean, primary: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.45f
        val fill = when {
            !enabled -> C_BG_ELEVATED
            primary -> C_ACCENT
            else -> C_BG_CARD
        }
        view.background = ripple(fill)
        view.setTextColor(
            when {
                !enabled -> C_TEXT_FAINT
                primary -> Color.WHITE
                else -> C_TEXT
            }
        )
    }

    private fun refreshStatus() {
        statusDot.setTextColor(if (session.blocked) C_WARN else C_OK)
        statusLabel.text = session.statusText()
    }

    private fun setStatus(message: String, color: Int) {
        statusLabel.text = message
        statusLabel.setTextColor(color)
        handler.removeCallbacks(refreshStatusLater)
        handler.postDelayed(refreshStatusLater, 4000)
    }

    private val refreshStatusLater = Runnable { refreshStatus() }

    /** 作答框里没内容时的灰色占位提示。 */
    private val PLACEHOLDER = "在这里写下你的思考……（点「开始作答」后计时开始，写完后点「发送」）"

    /** 作答框当前显示的是否是灰色占位提示（还没开始计时、也没写过内容）。 */
    private fun showingPlaceholder(): Boolean = !session.isTiming && answerInput.text.toString() == PLACEHOLDER

    /** 把作答框恢复成「锁住 + 占位提示」的样子。 */
    private fun setPlaceholder() {
        answerInput.setText(PLACEHOLDER)
        answerInput.setTextColor(C_TEXT_FAINT)
    }

    /** 读取用户真正写下的答案（占位提示不算）。 */
    private fun realAnswer(): String {
        val now = answerInput.text.toString()
        return if (now == PLACEHOLDER) "" else now
    }

    private fun setAnswerEnabled(enabled: Boolean) {
        answerInput.isEnabled = enabled
        if (enabled) {
            if (!session.isTiming && answerInput.text.toString() == PLACEHOLDER) {
                answerInput.setText("")
            }
            answerInput.setTextColor(C_TEXT)
        }
    }

    // ------------------------------------------------------------ 动作：提问

    private fun onNewQuestionButton() {
        if (askingInline && page == PAGE_CHAT) {
            cancelInlineQuestion()
        } else {
            startInlineQuestion()
        }
    }

    private fun sendQuestion() {
        if (session.blocked) {
            setStatus("先完成当前任务再提问", C_WARN)
            showPage(PAGE_TASK)
            return
        }
        if (questionInput.text.toString().trim().isEmpty()) {
            setStatus("先写下一个问题再发送", C_WARN)
            return
        }
        submitQuestion()
    }

    /** 从任务页点「＋ 提问」：回到会话页、聚焦输入框，写完后原地提交。 */
    private fun startInlineQuestion() {
        if (session.blocked) {
            Toast.makeText(this, "先完成当前任务再提问", Toast.LENGTH_SHORT).show()
            showPage(PAGE_TASK)
            return
        }
        if (!askingInline) savedDraft = questionInput.text.toString()
        askingInline = true
        showPage(PAGE_CHAT)
        topBarNewQuestion.text = "取消"
        topBarNewQuestion.visibility = View.VISIBLE
        questionInput.requestFocus()
        showKeyboard(questionInput)
        setStatus("写一个新问题，然后点「发送」", C_TEXT_DIM)
        refreshSendState()
    }

    private fun submitQuestion() {
        val text = questionInput.text.toString().trim()
        try {
            session.submitQuestion(text)
        } catch (e: Exception) {
            setStatus(e.message ?: "提问失败", C_WARN)
            return
        }
        questionInput.setText("")
        cancelInlineQuestion(clear = false)
        renderTranscript()
        refreshTaskCard()
        refreshSessionCopy()
        refreshStatus()
        setStatus("问题已记下 —— 但回答得你自己写。去「任务」作答吧。", C_OK)
    }

    private fun cancelInlineQuestion(clear: Boolean = true) {
        if (!askingInline) return
        askingInline = false
        questionInput.setText(if (clear) savedDraft else "")
        savedDraft = ""
        hideKeyboard()
        updateNav()
        refreshSessionCopy()
        refreshTaskCard()
        refreshStatus()
    }

    // ------------------------------------------------------------ 动作：计时 / 作答

    private fun startTimer() {
        session.draftAnswer = ""
        try {
            session.startTimer()
        } catch (e: RuleViolation) {
            setStatus(e.message ?: "不能开始计时", C_WARN)
            return
        }
        // 占位提示清掉，解锁输入框
        if (answerInput.text.toString() == PLACEHOLDER) {
            answerInput.setText("")
        }
        answerInput.setTextColor(C_TEXT)
        answerInput.requestFocus()
        showKeyboard(answerInput)
        setStatus("计时开始 —— 想清楚了再发送", C_OK)
        refreshTaskCard()
        startTicker()
    }

    private fun startTicker() {
        handler.removeCallbacks(ticker)
        lastTimerText = ""
        handler.post(ticker)
    }

    private fun cancelTimer() {
        if (!session.isTiming) {
            setStatus("当前没有在计时", C_TEXT_FAINT)
            return
        }
        session.cancelTimer()
        session.draftAnswer = ""
        handler.removeCallbacks(ticker)
        answerInput.setText("")
        setPlaceholder()
        refreshTaskCard()
        setStatus("已放弃本次计时（没有生成任何回答）", C_TEXT_FAINT)
    }

    private fun sendAnswer() {
        if (!session.isTiming) {
            setStatus("先点「开始作答」再写答案，秒数才算数", C_WARN)
            return
        }
        val answer = realAnswer()
        if (answer.trim().isEmpty()) {
            setStatus("回答不能为空：先写下你的思考，再发送", C_WARN)
            return
        }
        val reply = try {
            session.submitAnswer(answer).second
        } catch (e: Exception) {
            setStatus(e.message ?: "发送失败", C_WARN)
            return
        }
        session.draftAnswer = ""
        session.save()
        handler.removeCallbacks(ticker)
        hideKeyboard()
        answerInput.setText("")
        setPlaceholder()
        renderTranscript()
        refreshTaskCard()
        refreshSessionCopy()
        updateNav()
        setStatus(
            "任务完成：已深度思考 ${formatSeconds(reply.seconds ?: 0.0)} 秒，回答已写入询问界面",
            C_OK
        )
        showPage(PAGE_CHAT)
    }

    // ------------------------------------------------------------ 菜单

    private fun showMenu() {
        val items = arrayOf(
            "导出记录（Markdown）",
            "修改提示语",
            "清空会话",
            "关于",
        )
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(APP_TITLE)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> exportTranscript()
                    1 -> editHoldPrompt()
                    2 -> confirmClear()
                    else -> showAbout()
                }
            }
            .show()
    }

    private fun exportTranscript() {
        if (!session.hasExportable) {
            setStatus("还没有可导出的对话", C_WARN)
            return
        }
        val markdown = session.transcriptMarkdown()
        val name = "deepthink-对话记录-${nowIso().take(19).replace(':', '-')}.md"
        try {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/markdown"
                putExtra(Intent.EXTRA_TITLE, name)
            }
            startActivityForResult(intent, REQUEST_EXPORT)
        } catch (e: Exception) {
            copyToClipboard(markdown)
            setStatus("系统没有文件选择器，已把记录复制到剪贴板", C_WARN)
        }
    }

    @Deprecated("旧式 onActivityResult，为了不引入 AndroidX 保留")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_EXPORT) return
        if (resultCode != RESULT_OK || data?.data == null) {
            setStatus("已取消导出", C_TEXT_FAINT)
            return
        }
        val uri: Uri = data.data!!
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(session.transcriptMarkdown().toByteArray(Charsets.UTF_8))
            } ?: throw IllegalStateException("无法写入")
            setStatus("已导出对话记录", C_OK)
        } catch (e: Exception) {
            setStatus("导出失败：${e.message}", C_WARN)
        }
    }

    private fun editHoldPrompt() {
        val input = EditText(this)
        input.setText(session.holdPrompt)
        input.setSelection(input.text.length)
        input.setTextColor(C_TEXT)
        input.setPadding(dp(this, 20f), dp(this, 12f), dp(this, 20f), dp(this, 12f))
        val box = FrameLayout(this)
        box.addView(input)
        AlertDialog.Builder(this)
            .setTitle("提问后显示的提示语")
            .setMessage("提问后，AI 会用这句话拒绝你。留空则恢复默认。")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                session.updateHoldPrompt(input.text.toString())
                refreshTaskCard()
                setStatus("提示语已更新", C_OK)
            }
            .setNegativeButton("取消", null)
            .setNeutralButton("恢复默认") { _, _ ->
                session.updateHoldPrompt(DEFAULT_HOLD_PROMPT)
                refreshSessionCopy()
                setStatus("已恢复默认提示语", C_OK)
            }
            .show()
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle(APP_NAME)
            .setMessage("确定清空所有对话与任务记录吗？此操作不可撤销。")
            .setPositiveButton("清空") { _, _ ->
                session.clear()
                questionInput.setText("")
                answerInput.setText("")
                setPlaceholder()
                askingInline = false
                savedDraft = ""
                renderTranscript()
                refreshSessionCopy()
                refreshTaskCard()
                updateNav()
                setStatus("已清空，重新开始", C_TEXT_FAINT)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle(APP_TITLE)
            .setMessage(ABOUT_TEXT)
            .setPositiveButton("知道了", null)
            .setNeutralButton("免责声明") { _, _ -> showDisclaimer() }
            .show()
    }

    /** 免责声明：说清楚它没有 AI、不会替你思考，也不是任何大模型的官方应用。 */
    private fun showDisclaimer() {
        AlertDialog.Builder(this)
            .setTitle("免责声明")
            .setMessage(DISCLAIMER_TEXT)
            .setPositiveButton("我明白了", null)
            .show()
    }

    /** 首次启动时展示一次免责声明，之后可在「关于 → 免责声明」里再看。 */
    private fun maybeShowDisclaimer() {
        val prefs = getSharedPreferences("deepthink", MODE_PRIVATE)
        if (prefs.getBoolean(KEY_DISCLAIMER_ACCEPTED, false)) return
        val dialog = AlertDialog.Builder(this)
            .setTitle("免责声明")
            .setMessage(DISCLAIMER_TEXT)
            .setPositiveButton("我明白了") { _, _ ->
                prefs.edit().putBoolean(KEY_DISCLAIMER_ACCEPTED, true).apply()
            }
            .setCancelable(false)
            .create()
        dialog.setOnShowListener {
            // 必须在弹出时把屏幕撑开，否则长文会被挤成一屏
            dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        dialog.show()
    }

    // ------------------------------------------------------------ 工具

    private fun copyToClipboard(value: String) {
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText(APP_NAME, value))
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(root.windowToken, 0)
        root.clearFocus()
    }

    private fun showKeyboard(target: View) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        target.post {
            imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    companion object {
        private const val KEY_DISCLAIMER_ACCEPTED = "disclaimer_accepted_v1"

        private const val ABOUT_TEXT =
            "一个「假装是 AI 对话软件」的应用。\n" +
            "它不替你思考 —— AI 的答案就是你自己写下的答案。\n\n" +
            "Android 版移植自 Windows 桌面版 deepthink（MIT 许可）。\n" +
            "数据文件：应用私有目录 files/session.json（导出走系统文件选择器）\n\n" +
            "快捷键：作答框里 Esc 放弃计时（接外接键盘时可用）"

        private const val DISCLAIMER_TEXT =
            "1. 本应用不含任何人工智能、大模型或联网服务，也不调用任何 API。\n" +
            "2. 所有「AI 回复」都是你自己写下、并用思考秒数包装的答案；" +
            "思考时长仅在你主动点「开始作答」后才开始计时。\n" +
            "3. 它只负责逼你自己想清楚，不保证答案正确。" +
            "涉及医疗、法律、投资、安全等严肃事项时，请勿把这里的「思考」当作专业意见，" +
            "并自行核实或咨询专业人士。\n" +
            "4. 本应用与 OpenAI、DeepSeek、Anthropic 等任何公司或产品均无关联，" +
            "「深度思考」字样只是对 AI 产品的戏仿。\n" +
            "5. 对话与任务只保存在本机；卸载应用或「清空会话」会一并删除，" +
            "请自行用「导出记录」备份重要内容。\n" +
            "6. 本软件按 MIT 许可「按原样」提供，不附带任何明示或暗示的担保，" +
            "作者不对因使用本软件造成的任何后果承担责任。" +
            "如不同意以上条款，请停止使用并卸载。"

        private const val REQUEST_EXPORT = 1001
        private const val STATE_PAGE = "page"
        private const val STATE_DRAFT = "draft"
    }
}
