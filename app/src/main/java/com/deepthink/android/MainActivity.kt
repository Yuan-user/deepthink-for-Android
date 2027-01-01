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
import android.text.SpannableStringBuilder
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Locale

/*
 * 全部界面配色都从当前主题读取（深色 / 浅色 / 自定义背景）。
 * 用顶层 getter 保持原来的 C_ 名称，界面代码不需要改。
 */
private val theme: Palette get() = ThemeHolder.current

private val C_BG_APP: Int get() = theme.bgApp
private val C_BG_SIDEBAR: Int get() = theme.bgSidebar
private val C_BG_CARD: Int get() = theme.bgCard
private val C_BG_INPUT: Int get() = theme.bgInput
private val C_BG_ELEVATED: Int get() = theme.bgElevated
private val C_BORDER: Int get() = theme.border
private val C_ACCENT: Int get() = theme.accent
private val C_ACCENT_DEEP: Int get() = theme.accentDeep
private val C_TEXT: Int get() = theme.text
private val C_TEXT_DIM: Int get() = theme.textDim
private val C_TEXT_FAINT: Int get() = theme.textFaint
private val C_OK: Int get() = theme.ok
private val C_WARN: Int get() = theme.warn
private val C_REPLY_BODY: Int get() = theme.replyBody
private val C_USER_LABEL: Int get() = theme.userLabel

/** 等待回复时最多排队几条问题。 */
private const val MAX_QUEUE = 3

/** 排队中问题的蓝色高亮（DS 经典蓝）。 */
private const val C_QUEUE_BLUE = 0xFF4D6BFE.toInt()
private const val C_QUEUE_BG = 0x1A4D6BFE
private val C_BANNER_BG: Int get() = theme.bannerBg
private val C_BANNER_FG: Int get() = theme.bannerFg

/** 当前生效的配色，由 MainActivity 在启动 / 改设置时更新。 */
object ThemeHolder {
    @Volatile
    var current: Palette = Palettes.DARK
}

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

    // 提问附件（图片 / 文件）
    private lateinit var attachmentsRow: LinearLayout
    private lateinit var addAttachmentButton: TextView
    private lateinit var questionInputContainer: LinearLayout
    private val pendingImages = mutableListOf<String>()
    private val pendingFiles = mutableListOf<String>()

    // 任务页
    private lateinit var taskMeta: TextView
    private lateinit var taskQuestion: TextView
    private lateinit var taskAttachments: LinearLayout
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

    /** 当前字号倍率 */
    private var textScaleFactor = 1f

    /** 顶栏上的思考方式入口（点开面板）。 */
    private lateinit var modeChip: TextView

    /** 外观设置（主题 / 字号 / 背景） */
    private lateinit var appearance: Appearance

    /** DeepSeek 客户端与设置 */
    private lateinit var settings: AppSettings
    private lateinit var deepSeek: DeepSeekClient

    /** 自定义渠道（Agent）客户端 */
    private lateinit var channel: ChannelClient

    /** 搜索客户端（AnySearch / 自定义搜索接口） */
    private lateinit var searchClient: SearchClient

    /** DeepSeek 模式下正在等待回复 */
    private var waitingReply = false

    /** 等待时排队的问题（最多 MAX_QUEUE 条） */
    private val questionQueue = ArrayDeque<String>(MAX_QUEUE)

    /** 正在等回复的那条问题，取消时用来标记 */
    private var inFlightQuestion: String? = null

    /** 正在逐字显示的回复（打字机动画）：消息对象 + 已显示的字符数 */
    private var typingMessage: Message? = null
    private var typingShown = 0
    private var typingRunnable: Runnable? = null

    /** 打字机节奏：每个 tick 增加的字符数（中文 1~2 字比较自然） */
    private val typingStep = 2
    private val typingIntervalMs = 28L

    /** 「思考方式」面板里的 Key 掩码显示 */
    private lateinit var keyMaskView: TextView

    /** 「思考方式」面板里的余额卡片 */
    private lateinit var balanceAmount: TextView
    private lateinit var balanceDetail: TextView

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
        appearance = Appearance(this)
        applyAppearance()
        settings = AppSettings(this)
        deepSeek = DeepSeekClient(settings)
        channel = ChannelClient(settings)
        searchClient = SearchClient()
        // DeepSeek / 自定义渠道的 function calling：模型调用 web_search 时，按当前联网提供方本地执行
        deepSeek.searchToolRunner = { query -> querySearchSync(query) }
        channel.searchRunner = { query -> querySearchSync(query) }
        session = Session(File(filesDir, "session.json"))
        session.onHoldPromptChanged = { refreshSessionCopy() }
        session.load()
        // 上次退出时正在计时：计时作废，任务回到「待作答」（秒数不跨重启累计）
        session.cancelTimer()
        buildUi()
        val startPage = savedInstanceState?.getInt(STATE_PAGE) ?: PAGE_CHAT
        showPage(startPage)
        answerInput.setText(savedInstanceState?.getString(STATE_DRAFT) ?: "")
        savedInstanceState?.getStringArrayList(STATE_PENDING_IMAGES)?.let { pendingImages.addAll(it) }
        savedInstanceState?.getStringArrayList(STATE_PENDING_FILES)?.let { pendingFiles.addAll(it) }
        refreshAttachments()
        refreshAll()
        updateNav()
        applyModeToUi()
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

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (appearance.themeMode == ThemeMode.SYSTEM) {
            rebuildForAppearance()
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
        outState.putStringArrayList(STATE_PENDING_IMAGES, ArrayList(pendingImages))
        outState.putStringArrayList(STATE_PENDING_FILES, ArrayList(pendingFiles))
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

    // ------------------------------------------------------------ 外观

    /** 按当前设置解析配色，并同步状态栏 / 导航栏。 */
    private fun applyAppearance() {
        val systemDark = (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        ThemeHolder.current = Palettes.resolve(appearance.themeMode, systemDark)
        textScaleFactor = TextScale.factor(appearance.textScale)
        applySystemBars()
    }

    /**
     * 把用户选的图片铺到界面最底层，并按设置做模糊和透明度。
     * 返回是否真的画了背景图。
     */
    private fun applyBackgroundImage(): Boolean {
        val bitmap = BackgroundImage.load(this) ?: return false
        val imageView = ImageView(this)
        imageView.scaleType = ImageView.ScaleType.CENTER_CROP
        imageView.setImageBitmap(bitmap)
        imageView.alpha = appearance.backgroundAlpha / 100f
        // 模糊：Android 12+ 用 RenderEffect，低版本靠缩小再放大近似
        val radius = 1f + appearance.backgroundBlur / 100f * 24f
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            imageView.setRenderEffect(
                android.graphics.RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.CLAMP)
            )
        } else {
            imageView.scaleType = ImageView.ScaleType.FIT_CENTER
        }
        root.addView(imageView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        return true
    }

    /** 状态栏 / 导航栏跟随主题。 */
    private fun applySystemBars() {
        val dark = ThemeHolder.current.isDark
        window.statusBarColor = C_BG_APP
        window.navigationBarColor = C_BG_SIDEBAR
        val flags = window.decorView.systemUiVisibility
        val lightFlags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                (if (android.os.Build.VERSION.SDK_INT >= 27) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
        window.decorView.systemUiVisibility = if (dark) {
            flags and lightFlags.inv()
        } else {
            flags or lightFlags
        }
    }

    /**
     * 外观设置改完后重建 Activity，让背景 / 卡片 / 文字一起换。
     * （之前只 setContentView 一个新 View 会导致背景层没刷新，只有文字变了。）
     */
    /**
     * 外观设置改完后，在当前 Activity 里重建整棵视图树。
     *
     * 不用 recreate()：实测在部分设备上它根本不触发重建，表现就是「改设置没反应」。
     * 这里直接重新 setContentView + buildUi，所有颜色 / 字号 / 背景图都会重新画。
     */
    private fun rebuildForAppearance() {
        applyAppearance()
        // 清掉旧视图，避免两层叠加
        setContentView(FrameLayout(this))
        buildUi()
        applyModeToUi()
        showPage(page, animate = false)
        refreshAll()
        updateNav()
    }

    // ------------------------------------------------------------ 构建界面

    private fun buildUi() {
        root = FrameLayout(this)
        // 背景图铺在最底层；有图时根节点不再画纯色
        val hasBackground = applyBackgroundImage()
        root.setBackgroundColor(if (hasBackground) Color.TRANSPARENT else C_BG_APP)
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        root.addView(column)

        // 顶部标题栏
        column.addView(buildTopBar())

        // 页面区域
        val pages = FrameLayout(this)
        pages.setBackgroundColor(if (BackgroundImage.exists(this)) Color.TRANSPARENT else C_BG_APP)
        pages.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        column.addView(pages)

        chatPage = LinearLayout(this)
        chatPage.orientation = LinearLayout.VERTICAL
        chatPage.setBackgroundColor(if (BackgroundImage.exists(this)) Color.TRANSPARENT else C_BG_APP)
        pages.addView(chatPage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        buildChatPage()

        taskPage = LinearLayout(this)
        taskPage.orientation = LinearLayout.VERTICAL
        taskPage.setBackgroundColor(if (BackgroundImage.exists(this)) Color.TRANSPARENT else C_BG_APP)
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
        bar.setBackgroundColor(if (BackgroundImage.exists(this)) Color.TRANSPARENT else C_BG_APP)

        val logo = ImageView(this)
        logo.setImageResource(R.mipmap.ic_launcher)
        bar.addView(logo, LinearLayout.LayoutParams(dp(this, 30f), dp(this, 30f)))

        val title = text("deepthink", 17f, C_TEXT, bold = true)
        title.setPadding(dp(this, 10f), 0, 0, 0)
        bar.addView(title)

        // 思考方式入口：做成带底色的胶囊按钮，一眼能看出可点
        val chip = TextView(this)
        chip.textSize = 12f
        chip.typeface = Typeface.DEFAULT_BOLD
        chip.gravity = Gravity.CENTER
        chip.setPadding(dp(this, 12f), dp(this, 7f), dp(this, 12f), dp(this, 7f))
        chip.isClickable = true
        chip.isFocusable = true
        chip.setSingleLine(true)
        chip.ellipsize = TextUtils.TruncateAt.END
        chip.maxWidth = dp(this, 140f)
        chip.setOnClickListener { showModePicker() }
        modeChip = chip
        val chipParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        chipParams.marginStart = dp(this, 10f)
        bar.addView(chip, chipParams)

        val spacer = View(this)
        bar.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))

        // 会话页顶部显示「新建问题」，任务页不显示
        val newQuestion = actionButton("＋ 提问", primary = false, compact = true) { onNewQuestionButton() }
        newQuestion.id = View.generateViewId()
        topBarNewQuestion = newQuestion
        bar.addView(newQuestion)

        // 设置齿轮：外观 / 思考方式 / 提示语
        val gear = actionButton("⚙", primary = false, compact = true) { showSettings() }
        val gearParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        gearParams.marginStart = dp(this, 6f)
        bar.addView(gear, gearParams)

        // 更多：导出 / 清空 / 关于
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
        questionInputContainer = composer

        // 待发送的附件（图片缩略图 / 文件名，点 × 移除）
        attachmentsRow = LinearLayout(this)
        attachmentsRow.orientation = LinearLayout.HORIZONTAL
        attachmentsRow.gravity = Gravity.CENTER_VERTICAL
        attachmentsRow.visibility = View.GONE
        composer.addView(attachmentsRow)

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

        addAttachmentButton = actionButton("＋", primary = false, compact = true) { showAttachmentSheet() }
        // 和发送按钮同高、贴右侧，像普通聊天软件输入框的加号
        addAttachmentButton.gravity = Gravity.CENTER
        addAttachmentButton.setPadding(dp(this, 10f), dp(this, 6f), dp(this, 10f), dp(this, 6f))
        val addLp = LinearLayout.LayoutParams(dp(this, 36f), ViewGroup.LayoutParams.WRAP_CONTENT)
        addLp.marginEnd = dp(this, 6f)
        composerRow.addView(addAttachmentButton, addLp)

        sendQuestionButton = actionButton("发送", primary = true, compact = false) { onSendButtonTap() }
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

        taskAttachments = LinearLayout(this)
        taskAttachments.orientation = LinearLayout.HORIZONTAL
        card.addView(taskAttachments)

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
        view.textSize = sizeSp * textScaleFactor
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

    private fun showPage(target: Int, animate: Boolean = true) {
        val switching = animate && target != page
        // 没有任务时也可以进任务页，界面会提示为空
        page = target
        val incoming = if (page == PAGE_CHAT) chatPage else taskPage
        val outgoing = if (page == PAGE_CHAT) taskPage else chatPage

        if (switching) {
            // 过渡动画：新页淡入 + 轻微右移，旧页淡出
            val distance = dp(this, 16f).toFloat()
            incoming.visibility = View.VISIBLE
            incoming.alpha = 0f
            incoming.translationX = distance
            incoming.animate().alpha(1f).translationX(0f).setDuration(160L).start()

            outgoing.animate().alpha(0f).translationX(-distance).setDuration(120L)
                .withEndAction {
                    outgoing.visibility = View.GONE
                    outgoing.alpha = 1f
                    outgoing.translationX = 0f
                }
                .start()
        } else {
            incoming.visibility = View.VISIBLE
            incoming.alpha = 1f
            outgoing.visibility = View.GONE
            outgoing.alpha = 1f
            outgoing.translationX = 0f
        }

        if (page == PAGE_TASK) hideKeyboard()
        updateNav()
        refreshAll()
        if (page == PAGE_CHAT) scrollTranscriptToBottom()
        if (page == PAGE_TASK) stopTypewriter()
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

    /** 「必须先完成任务」只约束 deepthink 模式；AI 模式（DeepSeek / 公益版 / 自定义渠道）不受影响。 */
    private fun isSelfMode(): Boolean = settings.mode == ThinkingMode.SELF

    private fun refreshSessionCopy() {
        val blocked = session.blocked && isSelfMode()
        banner.visibility = if (blocked) View.VISIBLE else View.GONE
        bannerLabel.text = session.holdPrompt
        questionInput.isEnabled = !blocked
        if (blocked) {
            questionHint.text = "先完成任务再来提问"
            questionHint.setTextColor(C_WARN)
            questionInput.setText("")
            sendQuestionButton.text = "先完成任务"
        } else {
            questionHint.text = when (settings.mode) {
                ThinkingMode.DEEPSEEK -> if (webSearchEnabled()) {
                    "DeepSeek 会直接回答（已开联网搜索：${searchProviderLabel()}）"
                } else {
                    "DeepSeek 会直接回答（消耗余额）"
                }
                ThinkingMode.PUBLIC -> "公益版：不联网，用预设话术回复"
                ThinkingMode.CUSTOM -> if (webSearchEnabled()) {
                    "${customAgentName()}：自定义渠道直接回答（已开联网搜索：${searchProviderLabel()}）"
                } else {
                    "${customAgentName()}：自定义渠道直接回答"
                }
                else -> "提问后需要先完成思考任务"
            }
            questionHint.setTextColor(C_TEXT_FAINT)
            questionInput.isEnabled = true
            if (waitingReply) {
                questionHint.text = if (settings.mode == ThinkingMode.CUSTOM) {
                    "等待 ${customAgentName()} 回复中 · 可继续输入排队，或点「停止」中断"
                } else {
                    "等待回复中 · 可继续输入排队，或点「停止」中断"
                }
                sendQuestionButton.text = "停止"
            } else {
                sendQuestionButton.text = "发送"
            }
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
                    // 排队中的问题：蓝色高亮，点一下撤回
                    val queued = message.text in questionQueue
                    val stamp = clockOfIso(message.ts)
                    val label = if (queued) {
                        text("你 · $stamp · 排队中（点击撤回）", 12f, C_QUEUE_BLUE)
                    } else {
                        text("你 · $stamp", 12f, C_USER_LABEL)
                    }
                    label.gravity = Gravity.END
                    val lp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    lp.topMargin = dp(this, 12f)
                    transcript.addView(label, lp)

                    val bubble = LinearLayout(this)
                    bubble.orientation = LinearLayout.VERTICAL
                    bubble.background = if (queued) {
                        rounded(C_QUEUE_BG, 14f, C_QUEUE_BLUE)
                    } else {
                        rounded(C_BG_ELEVATED, 14f, C_BORDER)
                    }
                    bubble.setPadding(dp(this, 14f), dp(this, 10f), dp(this, 14f), dp(this, 10f))
                    val hasAttachments = !message.images.isNullOrEmpty() || !message.files.isNullOrEmpty()
                    if (!hasAttachments || message.text.isNotBlank()) {
                        val body = text(message.text, 15f, if (queued) C_QUEUE_BLUE else C_TEXT)
                        bubble.addView(body)
                    }
                    if (hasAttachments) {
                        val row = LinearLayout(this)
                        row.orientation = LinearLayout.HORIZONTAL
                        bubble.addView(row, LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(this@MainActivity, 4f) })
                        renderAttachmentThumbs(row, message.images.orEmpty(), message.files.orEmpty(), compact = true)
                    }
                    if (queued) {
                        bubble.isClickable = true
                        bubble.setOnClickListener { withdrawQueued(message.text) }
                        label.isClickable = true
                        label.setOnClickListener { withdrawQueued(message.text) }
                    }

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

                    val fullBody = message.text.substringAfter('\n', "")
                    val typingThis = typingMessage === message
                    val body = if (typingThis) fullBody.take(typingShown) else fullBody
                    val bodyView = text("", 15f, C_REPLY_BODY)
                    bodyView.setLineSpacing(dp(this, 3f).toFloat(), 1f)
                    bodyView.setPadding(dp(this, 2f), dp(this, 4f), dp(this, 8f), dp(this, 4f))
                    bodyView.text = SimpleMarkdown.render(body).let { rendered ->
                        if (typingThis) SpannableStringBuilder(rendered).append("▍") else rendered
                    }
                    transcript.addView(bodyView)
                    if (typingThis) {
                        // 光标：还在打字时在末尾闪一个「▍」
                        typingBodyView = bodyView
                    }

                    // 本次用量：只在有 usage 的 AI 回复上显示
                    message.usage?.let { usage ->
                        if (!typingThis) addUsageLine(transcript, usage)
                    }

                    // 思考链：有 reasoning 时给一个可展开/收起的块
                    val reasoning = message.reasoning
                    if (!reasoning.isNullOrBlank() && !typingThis) {
                        addReasoningBlock(transcript, reasoning, message.ts)
                    }

                    val speaker = if (message.source == ThinkingMode.CUSTOM) customAgentName() else "deepthink"
                    val stamp = text("$speaker · ${clockOfIso(message.ts)}", 12f, C_TEXT_FAINT)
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
        val hasAttachments = pendingImages.isNotEmpty() || pendingFiles.isNotEmpty()
        val enabled = (hasText || hasAttachments) && !session.blocked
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
            taskAttachments.removeAllViews()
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
        taskAttachments.removeAllViews()
        renderAttachmentThumbs(taskAttachments, task.images, task.files, compact = true)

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

    /** 本次请求的 token 用量 + 占上下文窗口的比例。 */
    private fun addUsageLine(container: LinearLayout, usage: TokenUsage) {
        val percent = usage.promptTokens.toDouble() / CONTEXT_WINDOW * 100
        val percentText = if (percent < 0.01) "<0.01" else String.format(Locale.US, "%.2f", percent)
        val line = text(
            "输入 ${formatTokens(usage.promptTokens)} · 输出 ${formatTokens(usage.completionTokens)}" +
                    " · 合计 ${formatTokens(usage.totalTokens)} · 上下文 ${percentText}%",
            11.5f, C_TEXT_FAINT
        )
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(this, 4f)
        container.addView(line, lp)
    }

    /** 1234 -> 1,234；超过 100 万用 1.2M */
    private fun formatTokens(value: Int): String = when {
        value >= 1_000_000 -> String.format(Locale.US, "%.1fM", value / 1_000_000.0)
        value >= 1_000 -> String.format(Locale.US, "%,d", value)
        else -> value.toString()
    }

    /** 思考链：默认收起的「思考过程」块，点标题展开/收起。 */
    private fun addReasoningBlock(container: LinearLayout, reasoning: String, ts: String) {
        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.background = rounded(C_BG_CARD, 10f, C_BORDER)
        wrap.setPadding(dp(this, 12f), dp(this, 8f), dp(this, 12f), dp(this, 8f))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(this, 6f)
        container.addView(wrap, lp)

        val head = text("▸ 思考过程", 13f, C_TEXT_DIM, bold = true)
        head.setPadding(0, dp(this, 2f), 0, dp(this, 2f))
        wrap.addView(head)

        val body = text("", 12.5f, C_TEXT_FAINT)
        body.setLineSpacing(dp(this, 2f).toFloat(), 1f)
        body.visibility = View.GONE
        body.text = SimpleMarkdown.render(reasoning)
        body.setPadding(0, dp(this, 6f), 0, dp(this, 2f))
        wrap.addView(body)

        var expanded = false
        val toggle = {
            expanded = !expanded
            body.visibility = if (expanded) View.VISIBLE else View.GONE
            head.text = if (expanded) "▾ 思考过程" else "▸ 思考过程"
            if (expanded) scrollTranscriptToBottom()
        }
        head.setOnClickListener { toggle() }
        wrap.setOnClickListener { toggle() }
    }

    // ------------------------------------------------------------ 打字机动画

    private var typingBodyView: TextView? = null

    /** 收到 AI 回复后，逐字把正文显示出来（和 dsh go 一样一句一句出）。 */
    private fun startTypewriter(message: Message) {
        stopTypewriter()
        typingMessage = message
        typingShown = 0
        renderTranscript()
        val fullLength = message.text.substringAfter('\n', "").length
        val runnable = object : Runnable {
            override fun run() {
                if (typingMessage !== message) return
                typingShown = (typingShown + typingStep).coerceAtMost(fullLength)
                val view = typingBodyView
                if (view != null) {
                    val full = message.text.substringAfter('\n', "")
                    val partial = full.take(typingShown)
                    val rendered = SimpleMarkdown.render(partial)
                    view.text = if (typingShown < fullLength) {
                        SpannableStringBuilder(rendered).append("▍")
                    } else {
                        rendered
                    }
                }
                if (typingShown < fullLength) {
                    handler.postDelayed(this, typingIntervalMs)
                } else {
                    endTypewriter()
                }
            }
        }
        typingRunnable = runnable
        handler.postDelayed(runnable, typingIntervalMs)
    }

    /** 打字结束：恢复完整渲染（去掉光标）。 */
    private fun endTypewriter() {
        typingRunnable?.let { handler.removeCallbacks(it) }
        typingRunnable = null
        typingBodyView = null
        if (typingMessage != null) {
            typingMessage = null
            renderTranscript()
        }
    }

    /** 打断打字（切换页面、发新消息等）：直接显示完整内容。 */
    private fun stopTypewriter() {
        if (typingMessage != null) endTypewriter()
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
        statusDot.setTextColor(if (session.blocked && isSelfMode()) C_WARN else C_OK)
        statusLabel.text = if (isSelfMode()) {
            session.statusText()
        } else if (waitingReply) {
            (if (settings.mode == ThinkingMode.CUSTOM) "正在等 ${customAgentName()} 回复……" else "正在等 DeepSeek 回复……") +
                    if (questionQueue.isNotEmpty()) " · 队列 ${questionQueue.size}/$MAX_QUEUE" else ""
        } else {
            "AI 模式 · 直接回答 · 任务队列 ${
                if (session.pendingTasks.isEmpty()) "空" else "还有 ${session.pendingTasks.size} 个（回 deepthink 处理）"
            }"
        }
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

    private fun onSendButtonTap() {
        if (waitingReply && (settings.mode == ThinkingMode.DEEPSEEK || settings.mode == ThinkingMode.CUSTOM)) {
            // 输入框为空时按「停止」才中断；有内容则发出去排队
            if (questionInput.text.toString().trim().isEmpty()) {
                stopCurrentReply()
            } else {
                sendQuestion()
            }
            return
        }
        sendQuestion()
    }

    private fun sendQuestion() {
        if (session.blocked && isSelfMode()) {
            setStatus("先完成当前任务再提问", C_WARN)
            showPage(PAGE_TASK)
            return
        }
        if (questionInput.text.toString().trim().isEmpty() &&
            pendingImages.isEmpty() && pendingFiles.isEmpty()) {
            setStatus("先写下一个问题或加个附件再发送", C_WARN)
            return
        }
        submitQuestion()
    }

    // ------------------------------------------------------------ 上传附件（相册 / 文件）

    /** 输入框左下角「＋」：选相册或文件。 */
    private fun showAttachmentSheet() {
        val items = arrayOf("从相册选图片", "从文件选文件")
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("上传附件")
            .setItems(items) { _, which ->
                if (which == 0) openImagePicker() else openFilePicker()
            }
            .show()
    }

    private fun openImagePicker() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try {
            startActivityForResult(Intent.createChooser(intent, "选择图片"), REQUEST_PICK_IMAGES)
        } catch (e: Exception) {
            Toast.makeText(this, "没有找到可用的图片选择器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openFilePicker() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        try {
            startActivityForResult(Intent.createChooser(intent, "选择文件"), REQUEST_PICK_FILES)
        } catch (e: Exception) {
            Toast.makeText(this, "没有找到可用的文件选择器", Toast.LENGTH_SHORT).show()
        }
    }

    /** 选完图片：后台复制进私有目录，然后加进待发送列表。 */
    private fun onPickedImages(data: Intent?) {
        val uris = collectUris(data)
        if (uris.isEmpty()) return
        setStatus("正在处理图片…", C_TEXT_DIM)
        Thread {
            val added = mutableListOf<String>()
            for (uri in uris) {
                Attachments.importImage(this, uri)?.let { added.add(it.storedName) }
            }
            runOnUiThread {
                if (added.isEmpty()) {
                    Toast.makeText(this, "图片读取失败，换一张试试", Toast.LENGTH_LONG).show()
                } else {
                    val room = MAX_IMAGES - pendingImages.size
                    val accepted = added.take(room)
                    pendingImages.addAll(accepted)
                    added.drop(accepted.size).forEach { Attachments.remove(this, it) }
                    refreshAttachments()
                    setStatus("已添加 ${accepted.size} 张图片", C_OK)
                }
            }
        }.start()
    }

    /** 选完文件：后台复制，然后加进待发送列表。 */
    private fun onPickedFiles(data: Intent?) {
        val uris = collectUris(data)
        if (uris.isEmpty()) return
        setStatus("正在处理文件…", C_TEXT_DIM)
        Thread {
            val added = mutableListOf<String>()
            for (uri in uris) {
                Attachments.importFile(this, uri)?.let { added.add(it.storedName) }
            }
            runOnUiThread {
                if (added.isEmpty()) {
                    Toast.makeText(this, "文件读取失败（可能超过 20MB）", Toast.LENGTH_LONG).show()
                } else {
                    val room = MAX_FILES - pendingFiles.size
                    val accepted = added.take(room)
                    pendingFiles.addAll(accepted)
                    added.drop(accepted.size).forEach { Attachments.remove(this, it) }
                    refreshAttachments()
                    setStatus("已添加 ${accepted.size} 个文件", C_OK)
                }
            }
        }.start()
    }

    private fun collectUris(data: Intent?): List<Uri> {
        val out = mutableListOf<Uri>()
        if (data == null) return out
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { out.add(it) }
            }
        } else {
            data.data?.let { out.add(it) }
        }
        return out.distinct()
    }

    /** 把待发送的图片 / 文件画成缩略图和文件名条。 */
    private fun refreshAttachments() {
        if (!::attachmentsRow.isInitialized) return
        attachmentsRow.removeAllViews()
        attachmentsRow.visibility = if (pendingImages.isEmpty() && pendingFiles.isEmpty()) View.GONE else View.VISIBLE

        for (name in pendingImages) {
            val box = FrameLayout(this)
            val image = ImageView(this)
            image.scaleType = ImageView.ScaleType.CENTER_CROP
            val bmp = Attachments.decodeImage(this, name, 256)
            if (bmp != null) image.setImageBitmap(bmp) else image.setBackgroundColor(C_BG_ELEVATED)
            box.addView(image, FrameLayout.LayoutParams(dp(this, 56f), dp(this, 56f)))
            val remove = TextView(this)
            remove.text = "×"
            remove.textSize = 12f
            remove.gravity = Gravity.CENTER
            remove.setTextColor(Color.WHITE)
            remove.background = rounded(0x99000000.toInt(), 12f, null)
            remove.isClickable = true
            remove.setOnClickListener {
                pendingImages.remove(name)
                refreshAttachments()
            }
            box.addView(remove, FrameLayout.LayoutParams(dp(this, 20f), dp(this, 20f), Gravity.END or Gravity.TOP))
            attachmentsRow.addView(box, LinearLayout.LayoutParams(dp(this, 56f), dp(this, 56f)).apply {
                marginEnd = dp(this@MainActivity, 8f)
                topMargin = dp(this@MainActivity, 6f)
            })
        }

        for (name in pendingFiles) {
            val chip = LinearLayout(this)
            chip.orientation = LinearLayout.HORIZONTAL
            chip.gravity = Gravity.CENTER_VERTICAL
            chip.background = rounded(C_BG_ELEVATED, 10f, C_BORDER)
            chip.setPadding(dp(this, 8f), dp(this, 6f), dp(this, 6f), dp(this, 6f))
            val label = text("📄 ${Attachments.displayName(name)}", 12f, C_TEXT)
            label.maxLines = 1
            label.ellipsize = TextUtils.TruncateAt.END
            label.maxWidth = dp(this, 130f)
            chip.addView(label)
            val remove = TextView(this)
            remove.text = "×"
            remove.textSize = 14f
            remove.gravity = Gravity.CENTER
            remove.setTextColor(C_TEXT_DIM)
            remove.setPadding(dp(this, 6f), 0, dp(this, 2f), 0)
            remove.isClickable = true
            remove.setOnClickListener {
                pendingFiles.remove(name)
                refreshAttachments()
            }
            chip.addView(remove)
            attachmentsRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(this@MainActivity, 8f)
                topMargin = dp(this@MainActivity, 6f)
            })
        }
    }

    /** 渲染一组附件缩略图 / 文件名（用于对话气泡和任务卡片）。 */
    private fun renderAttachmentThumbs(container: LinearLayout, images: List<String>, files: List<String>, compact: Boolean) {
        val edge = if (compact) 56f else 72f
        for (name in images.filter { Attachments.exists(this, it) }) {
            val image = ImageView(this)
            image.scaleType = ImageView.ScaleType.CENTER_CROP
            image.background = rounded(C_BG_ELEVATED, 8f, null)
            val bmp = Attachments.decodeImage(this, name, 256)
            if (bmp != null) image.setImageBitmap(bmp)
            container.addView(image, LinearLayout.LayoutParams(dp(this, edge), dp(this, edge)).apply {
                marginEnd = dp(this@MainActivity, 6f)
                topMargin = dp(this@MainActivity, 4f)
            })
        }
        for (name in files) {
            val chip = text("📄 ${Attachments.displayName(name)}", 12f, C_TEXT_DIM)
            chip.maxLines = 1
            chip.ellipsize = TextUtils.TruncateAt.END
            chip.setPadding(dp(this, 8f), dp(this, 5f), dp(this, 8f), dp(this, 5f))
            chip.background = rounded(C_BG_INPUT, 8f, C_BORDER)
            container.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(this@MainActivity, 6f)
                topMargin = dp(this@MainActivity, 4f)
            })
        }
    }

    /** 清空待发送附件（并删除私有目录里的文件）。 */
    private fun clearPendingAttachments() {
        for (name in pendingImages) Attachments.remove(this, name)
        for (name in pendingFiles) Attachments.remove(this, name)
        pendingImages.clear()
        pendingFiles.clear()
        refreshAttachments()
    }

    /** 把待发送附件同步进 Session，供提交时写入消息。 */
    private fun syncDraftAttachments() {
        session.draftImages.clear()
        session.draftImages.addAll(pendingImages)
        session.draftFiles.clear()
        session.draftFiles.addAll(pendingFiles)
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
        val rawText = questionInput.text.toString().trim()
        if (rawText.isEmpty() && pendingImages.isEmpty() && pendingFiles.isEmpty()) {
            setStatus("先写下一个问题或加个附件再发送", C_WARN)
            return
        }
        // 只发附件没问题：正文用占位说明
        val attachmentNote = listOf(
            if (pendingImages.isNotEmpty()) "${pendingImages.size} 张图片" else "",
            if (pendingFiles.isNotEmpty()) "${pendingFiles.size} 个文件" else "",
        ).filter { it.isNotEmpty() }.joinToString("、")
        val text = rawText.ifEmpty { "（发送了附件：$attachmentNote）" }
        syncDraftAttachments()
        if (settings.mode == ThinkingMode.DEEPSEEK) {
            submitToDeepSeek(text)
            return
        }
        if (settings.mode == ThinkingMode.PUBLIC) {
            submitToPublic(text)
            return
        }
        if (settings.mode == ThinkingMode.CUSTOM) {
            submitToChannel(text)
            return
        }
        try {
            session.submitQuestion(text)
        } catch (e: Exception) {
            setStatus(e.message ?: "提问失败", C_WARN)
            return
        }
        questionInput.setText("")
        clearPendingAttachments()
        cancelInlineQuestion(clear = false)
        renderTranscript()
        refreshTaskCard()
        refreshSessionCopy()
        refreshStatus()
        setStatus("问题已记下 —— 但回答得你自己写。去「任务」作答吧。", C_OK)
    }

    /** 公益版：不联网，用预设话术回复，回复里标注「公益版」。 */
    private fun submitToPublic(question: String) {
        syncDraftAttachments()
        try {
            session.submitAiQuestion(question)
        } catch (e: Exception) {
            setStatus(e.message ?: "提问失败", C_WARN)
            return
        }
        questionInput.setText("")
        clearPendingAttachments()
        cancelInlineQuestion(clear = false)
        renderTranscript()
        refreshSessionCopy()
        refreshStatus()
        // 模拟一点「思考时间」，并明确标注这是公益版
        val lastUser = session.messages.lastOrNull { it.role == ROLE_USER }
        val attachmentNote = listOfNotNull(
            lastUser?.images?.takeIf { it.isNotEmpty() }?.size?.let { "$it 张图片" },
            lastUser?.files?.takeIf { it.isNotEmpty() }?.size?.let { "$it 个文件" },
        ).joinToString("、")
        val seconds = 1.2 + (question.length % 7) * 0.3
        session.addAiReply(
            "（deepseek 公益版）" + PublicMode.nextLine() +
                    if (attachmentNote.isNotEmpty()) "（已收到附件：$attachmentNote，但公益版说了它看不懂）" else "",
            seconds,
            source = ThinkingMode.PUBLIC,
        )
        refreshSessionCopy()
        refreshTaskCard()
        refreshStatus()
        setStatus("公益版回复：算力有限，凑合看吧", C_OK)
        session.messages.lastOrNull()?.let { startTypewriter(it) }
    }

    /** 自定义渠道（Agent）的显示名，没填就用默认名。 */
    private fun customAgentName(): String =
        settings.channelName.ifBlank { PublicMode.CUSTOM_AGENT_NAME }

    /** 自定义渠道（Agent）：把问题发给用户自己的接口，收到后以「已深度思考X秒：」回复写回会话。 */
    private fun submitToChannel(question: String) {
        if (waitingReply) {
            enqueueQuestion(question)
            return
        }
        if (!settings.channelReady) {
            setStatus("还没填好自定义渠道，去「思考方式」里配一下", C_WARN)
            showChannelConfig()
            return
        }
        waitingReply = true
        inFlightQuestion = question
        questionInput.setText("")
        syncDraftAttachments()
        cancelInlineQuestion(clear = false)
        try {
            session.submitAiQuestion(question)
        } catch (e: Exception) {
            waitingReply = false
            setStatus(e.message ?: "提问失败", C_WARN)
            return
        }
        clearPendingAttachments()
        renderTranscript()
        refreshSessionCopy()
        refreshStatus()
        setStatus("正在等 ${customAgentName()} 回复……", C_TEXT_DIM)
        val lastUser = session.messages.lastOrNull { it.role == ROLE_USER }
        val content = buildChannelContent(question, lastUser)
        val localSearch = webSearchEnabled() && settings.searchProvider != SearchProvider.OFFICIAL
        channel.ask(
            question,
            aiHistoryPairs(),
            userContent = content,
            localSearchTool = localSearch,
            onSuccess = { reply ->
                waitingReply = false
                inFlightQuestion = null
                session.addAiReply(reply.content, reply.elapsedSeconds, reply.reasoning, source = ThinkingMode.CUSTOM, usage = reply.usage)
                refreshSessionCopy()
                refreshTaskCard()
                refreshStatus()
                setStatus("${customAgentName()} 已回复（用时 ${formatSeconds(reply.elapsedSeconds)} 秒）", C_OK)
                session.messages.lastOrNull()?.let { startTypewriter(it) }
                pumpQueue()
            },
            onError = { message ->
                waitingReply = false
                inFlightQuestion = null
                session.addPlainReply("⚠️ $message")
                renderTranscript()
                refreshStatus()
                setStatus(message, C_WARN)
                pumpQueue()
            },
        )
    }

    /**
     * 从会话记录里取出之前的问答对作为上下文。
     * 只取「AI 回复」之前那条用户提问，这样 App 重启后上下文也不会丢。
     */
    private fun aiHistoryPairs(): List<Pair<String, String>> {
        val pairs = mutableListOf<Pair<String, String>>()
        var pendingQuestion: String? = null
        for (message in session.messages) {
            when (message.role) {
                ROLE_USER -> pendingQuestion = Attachments.textWithAttachments(
                    this, message.text, message.images.orEmpty(), message.files.orEmpty()
                )
                ROLE_REPLY -> {
                    // 只有 DeepSeek 的真回答进入上下文；deepthink 自己写的答案和公益版话术不算
                    val q = pendingQuestion
                    if (q != null && (message.source == ThinkingMode.DEEPSEEK || message.source == ThinkingMode.CUSTOM)) {
                        pairs.add(q to message.text.substringAfter('\n', ""))
                    }
                    pendingQuestion = null
                }
                else -> Unit  // 系统提示不打断配对
            }
        }
        return pairs
    }

    /** 这一轮 user 消息要发给自定义渠道的内容（图片按协议转成对应格式）。 */
    private fun buildChannelContent(question: String, lastUser: Message?): Any {
        val images = lastUser?.images.orEmpty()
        val files = lastUser?.files.orEmpty()
        val text = Attachments.textWithAttachments(this, question, images, files)
        return when (settings.channelProtocol) {
            ChannelProtocol.ANTHROPIC -> Attachments.anthropicContent(this, text, images)
            ChannelProtocol.RESPONSES -> Attachments.responsesContent(this, text, images)
            else -> Attachments.openAiContent(this, text, images)
        }
    }

    /** 这一轮 user 消息要发给 DeepSeek 的内容：有图片时用带 image_url 的数组，文件转成文本。 */
    private fun buildDeepSeekContent(question: String, lastUser: Message?): Any {
        val images = lastUser?.images.orEmpty()
        val files = lastUser?.files.orEmpty()
        val text = Attachments.textWithAttachments(this, question, images, files)
        return Attachments.openAiContent(this, text, images)
    }

    /** DeepSeek 模式：把问题发给 API，收到后以「已深度思考X秒：」回复写回会话。 */
    private fun submitToDeepSeek(question: String) {
        if (waitingReply) {
            enqueueQuestion(question)
            return
        }
        if (!settings.deepseekReady) {
            setStatus("还没填 API Key，去「思考方式」里填一下", C_WARN)
            showModePicker()
            return
        }
        waitingReply = true
        inFlightQuestion = question
        questionInput.setText("")
        syncDraftAttachments()
        cancelInlineQuestion(clear = false)
        try {
            session.submitAiQuestion(question)
        } catch (e: Exception) {
            waitingReply = false
            setStatus(e.message ?: "提问失败", C_WARN)
            return
        }
        clearPendingAttachments()
        renderTranscript()
        refreshSessionCopy()
        refreshStatus()
        setStatus("正在等 DeepSeek 回复……", C_TEXT_DIM)
        val lastUser = session.messages.lastOrNull { it.role == ROLE_USER }
        val content = buildDeepSeekContent(question, lastUser)
        val localSearch = webSearchEnabled() && settings.searchProvider != SearchProvider.OFFICIAL
        deepSeek.ask(
            question,
            aiHistoryPairs(),
            userContent = content,
            localSearchTool = localSearch,
            onSuccess = { reply ->
                waitingReply = false
                inFlightQuestion = null
                // DeepSeek 的回答直接进会话（不走 submit_answer，避免和任务规则混淆）
                session.addAiReply(reply.content, reply.elapsedSeconds, reply.reasoning, usage = reply.usage)
                refreshSessionCopy()
                refreshTaskCard()
                refreshStatus()
                setStatus("DeepSeek 已回复（用时 ${formatSeconds(reply.elapsedSeconds)} 秒）", C_OK)
                session.messages.lastOrNull()?.let { startTypewriter(it) }
                pumpQueue()
            },
            onError = { message ->
                waitingReply = false
                inFlightQuestion = null
                session.addPlainReply("⚠️ $message")
                renderTranscript()
                refreshStatus()
                setStatus(message, C_WARN)
                pumpQueue()
            },
        )
    }

    /** 等待回复时把新问题排进队列（最多 3 条）。 */
    private fun enqueueQuestion(question: String) {
        if (questionQueue.size >= MAX_QUEUE) {
            setStatus("最多排 3 条，等当前回复完再发", C_WARN)
            return
        }
        questionQueue.addLast(question)
        questionInput.setText("")
        syncDraftAttachments()
        cancelInlineQuestion(clear = false)
        // 问题先记进会话，显示为「排队中」
        try {
            session.submitAiQuestion(question)
        } catch (e: Exception) {
            questionQueue.removeLast()
            setStatus(e.message ?: "提问失败", C_WARN)
            return
        }
        clearPendingAttachments()
        renderTranscript()
        refreshStatus()
        setStatus("已排队（${questionQueue.size}/$MAX_QUEUE），回复完自动发送", C_TEXT_DIM)
    }

    /** 当前回复结束后，自动发送队列里的下一条。 */
    private fun pumpQueue() {
        val next = questionQueue.removeFirstOrNull() ?: return
        when (settings.mode) {
            ThinkingMode.CUSTOM -> submitToChannel(next)
            else -> submitToDeepSeek(next)
        }
    }

    /** 撤回队列里的某条（点排队标记时调用）。 */
    private fun withdrawQueued(question: String) {
        if (!questionQueue.remove(question)) return
        session.withdrawQueuedQuestion(question)
        renderTranscript()
        refreshStatus()
        setStatus("已撤回排队中的问题", C_TEXT_FAINT)
    }

    /** 停止当前请求：问题留在会话里并标记「已取消」。 */
    private fun stopCurrentReply() {
        if (!waitingReply) return
        deepSeek.cancel()
        channel.cancel()
        searchClient.cancel()
        waitingReply = false
        val q = inFlightQuestion
        inFlightQuestion = null
        if (q != null) {
            if (settings.mode == ThinkingMode.CUSTOM) {
                session.markCancelled(q, source = ThinkingMode.CUSTOM)
            } else {
                session.markCancelled(q)
            }
        }
        renderTranscript()
        refreshSessionCopy()
        refreshTaskCard()
        refreshStatus()
        setStatus("已停止本次请求", C_TEXT_FAINT)
        // 队列继续
        pumpQueue()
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
            "清空会话",
            "关于",
            "🎁 免费领 token",
        )
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("更多")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> exportTranscript()
                    1 -> confirmClear()
                    2 -> showAbout()
                    else -> showNewYearEgg()
                }
            }
            .show()
    }

    /** 设置入口：外观、思考方式、提示语。 */
    private fun showSettings() {
        val items = arrayOf(
            "外观（主题 / 字号 / 背景图）",
            "思考方式（deepthink / DeepSeek）",
            "联网服务提供方",
            "自定义 Agent（渠道配置）",
            "修改提示语",
        )
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("设置")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showAppearancePicker()
                    1 -> showModePicker()
                    2 -> showSearchSettings()
                    3 -> showChannelConfig()
                    else -> editHoldPrompt()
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
        if (requestCode == REQUEST_PICK_IMAGES) {
            if (resultCode == RESULT_OK) onPickedImages(data) else setStatus("已取消选择图片", C_TEXT_FAINT)
            return
        }
        if (requestCode == REQUEST_PICK_FILES) {
            if (resultCode == RESULT_OK) onPickedFiles(data) else setStatus("已取消选择文件", C_TEXT_FAINT)
            return
        }
        if (requestCode == REQUEST_PICK_BACKGROUND) {
            if (resultCode != RESULT_OK || data?.data == null) return
            val uri = data.data!!
            // 复制图片可能要几百毫秒，放到后台线程
            Thread {
                val ok = BackgroundImage.importFrom(this, uri)
                runOnUiThread {
                    if (ok) {
                        rebuildForAppearance()
                    } else {
                        Toast.makeText(this, "图片读取失败，换一张试试", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
            return
        }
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
                clearPendingAttachments()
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

    /**
     * 新年小彩蛋：全屏展示年味背景图 + 一句祝福。
     * 点任意位置关闭；配乐（如果已放入 res/raw）会同时播放，关掉即停。
     */
    private fun showNewYearEgg() {
        val density = resources.displayMetrics.density
        val dp = { v: Int -> (v * density).toInt() }

        val root = FrameLayout(this)

        // 背景图铺满
        val bg = ImageView(this)
        bg.setImageResource(R.drawable.egg_newyear)
        bg.scaleType = ImageView.ScaleType.CENTER_CROP
        root.addView(bg, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // 底部渐变遮罩
        val shade = View(this)
        shade.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(0xE6000000.toInt(), 0x00000000)
        )
        root.addView(shade, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (resources.displayMetrics.heightPixels * 0.62f).toInt(),
            Gravity.BOTTOM
        ))

        // 内容：祝福 + 音乐控制
        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        content.setPadding(dp(24), 0, dp(24), dp(36))
        // 让点击穿透到具体按钮上
        content.isClickable = false
        content.isFocusable = false

        val title = TextView(this)
        title.text = "🧧 新年快乐"
        title.textSize = 26f
        title.typeface = Typeface.DEFAULT_BOLD
        title.setTextColor(Color.WHITE)
        title.gravity = Gravity.CENTER
        content.addView(title)

        val message = TextView(this)
        message.text = "不好意思，token 来的路上被我的鱼吃光了，\n不过来都来了，还是祝你新年快乐～"
        message.textSize = 15f
        message.setTextColor(0xFFF3E3C3.toInt())
        message.gravity = Gravity.CENTER
        message.setLineSpacing(dp(6).toFloat(), 1f)
        val msgParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        msgParams.topMargin = dp(14)
        content.addView(message, msgParams)

        // 音乐控制区
        val musicBox = LinearLayout(this)
        musicBox.orientation = LinearLayout.VERTICAL
        musicBox.isClickable = false
        musicBox.isFocusable = false
        // 控制区自己吃掉点击，避免点到背景直接把对话框关了
        musicBox.setOnClickListener { }
        musicBox.background = rounded(0x66000000, 14f, 0x33FFFFFF)
        musicBox.setPadding(dp(16), dp(12), dp(16), dp(12))
        val musicParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        musicParams.topMargin = dp(22)
        content.addView(musicBox, musicParams)

        // 上一首 / 歌名 / 下一首
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.isClickable = false
        row.isFocusable = false
        row.setOnClickListener { }
        musicBox.addView(row)

        val playPause = eggButton("⏸")
        row.addView(playPause, LinearLayout.LayoutParams(dp(40), dp(40)))

        val songLabel = TextView(this)
        songLabel.text = "♪"
        songLabel.textSize = 13f
        songLabel.setTextColor(Color.WHITE)
        songLabel.gravity = Gravity.CENTER
        row.addView(songLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val mute = eggButton("🔊")
        row.addView(mute, LinearLayout.LayoutParams(dp(40), dp(40)))

        // 进度条
        val seek = android.widget.SeekBar(this)
        seek.max = 1000
        val seekParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        seekParams.topMargin = dp(6)
        musicBox.addView(seek, seekParams)

        val timeRow = LinearLayout(this)
        timeRow.orientation = LinearLayout.HORIZONTAL
        musicBox.addView(timeRow)
        val curTime = eggSmallText("0:00")
        val totalTime = eggSmallText("0:00")
        timeRow.addView(curTime, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        timeRow.addView(totalTime)

        // 播放器
        val player = android.media.MediaPlayer()
        var dragging = false

        val ticker = object : Runnable {
            override fun run() {
                try {
                    if (player.isPlaying && !dragging) {
                        val dur = player.duration.coerceAtLeast(1)
                        val cur = player.currentPosition
                        seek.progress = cur * 1000 / dur
                        curTime.text = formatTime(cur / 1000)
                        totalTime.text = formatTime(dur / 1000)
                    }
                } catch (e: Exception) {
                    // 播放器尚未就绪时忽略
                }
                handler.postDelayed(this, 300)
            }
        }

        fun startMusic() {
            try {
                // raw 复制成缓存文件再播放，避免打开的文件句柄失效
                // 文件名带版本：换了彩蛋音乐后旧缓存不会继续生效
                val f = java.io.File(cacheDir, "egg_music_v181.m4a")
                if (!f.exists() || f.length() == 0L) {
                    resources.openRawResource(R.raw.egg_music).use { input ->
                        f.outputStream().use { out -> input.copyTo(out) }
                    }
                }
                player.reset()
                player.setDataSource(f.absolutePath)
                player.isLooping = true
                player.prepare()
                player.start()
                songLabel.text = "♪ China-E · 徐梦圆"
                totalTime.text = formatTime(player.duration / 1000)
            } catch (e: Exception) {
                songLabel.text = "♪ 音乐加载失败"
            }
        }

        // 播放 / 暂停
        playPause.setOnClickListener {
            try {
                if (player.isPlaying) {
                    player.pause()
                    playPause.text = "▶"
                } else {
                    player.start()
                    playPause.text = "⏸"
                }
            } catch (e: Exception) {
                Toast.makeText(this, "播放控制失败", Toast.LENGTH_SHORT).show()
            }
        }

        // 静音切换
        var muted = false
        mute.setOnClickListener {
            muted = !muted
            try {
                if (muted) {
                    player.setVolume(0f, 0f)
                    mute.text = "🔇"
                } else {
                    player.setVolume(1f, 1f)
                    mute.text = "🔊"
                }
            } catch (e: Exception) {
                Toast.makeText(this, "静音切换失败", Toast.LENGTH_SHORT).show()
            }
        }

        // 拖动进度
        seek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    curTime.text = formatTime(player.duration * progress / 1000 / 1000)
                }
            }

            override fun onStartTrackingTouch(bar: android.widget.SeekBar?) {
                dragging = true
            }

            override fun onStopTrackingTouch(bar: android.widget.SeekBar?) {
                dragging = false
                try {
                    val dur = player.duration.coerceAtLeast(1)
                    player.seekTo(dur * bar!!.progress / 1000)
                } catch (e: Exception) {
                    // 忽略
                }
            }
        })

        startMusic()
        handler.post(ticker)

        root.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        val dialog = android.app.Dialog(this, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(true)

        dialog.setOnDismissListener {
            handler.removeCallbacks(ticker)
            try {
                if (player.isPlaying) player.stop()
                player.release()
            } catch (e: Exception) {
                // 忽略
            }
        }
        // 点背景关掉（点控制区不关）
        bg.isClickable = true
        bg.setOnClickListener { dialog.dismiss() }
        shade.isClickable = true
        shade.setOnClickListener { dialog.dismiss() }

        dialog.show()
    }

    /** 小彩蛋里的圆形按钮 */
    private fun eggButton(label: String): TextView {
        val v = TextView(this)
        v.text = label
        v.textSize = 16f
        v.setTextColor(Color.WHITE)
        v.gravity = Gravity.CENTER
        v.background = rounded(0x33FFFFFF, 20f, 0x55FFFFFF)
        v.isClickable = true
        return v
    }

    private fun eggSmallText(t: String): TextView {
        val v = TextView(this)
        v.text = t
        v.textSize = 11f
        v.setTextColor(0xBBFFFFFF.toInt())
        return v
    }

    private fun formatTime(seconds: Int): String {
        val m = seconds / 60
        val s = seconds % 60
        return "%d:%02d".format(m, s)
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

    // ------------------------------------------------------------ 外观面板

    /** 「外观」面板：深色 / 浅色 / 跟随系统、文字大小、背景色。 */
    private fun showAppearancePicker() {
        val density = resources.displayMetrics.density
        val dpF = { v: Int -> (v * density).toInt() }

        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dpF(20), dpF(8), dpF(20), dpF(8))

        content.addView(text("外观", 18f, C_TEXT, bold = true))

        // 主题
        content.addView(sectionLabel("主题", dpF(16)))
        val themeRow = LinearLayout(this)
        themeRow.orientation = LinearLayout.HORIZONTAL
        themeRow.background = rounded(C_BG_INPUT, 12f, C_BORDER)
        themeRow.setPadding(dpF(4), dpF(4), dpF(4), dpF(4))
        content.addView(themeRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })

        var pendingTheme = appearance.themeMode
        val themeViews = mutableListOf<Pair<TextView, String>>()
        for (mode in listOf(ThemeMode.SYSTEM, ThemeMode.DARK, ThemeMode.LIGHT)) {
            val v = TextView(this)
            v.text = ThemeMode.label(mode)
            v.textSize = 13f * textScaleFactor
            v.gravity = Gravity.CENTER
            v.setPadding(0, dpF(9), 0, dpF(9))
            v.isClickable = true
            themeRow.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            themeViews.add(v to mode)
        }

        // 文字大小
        content.addView(sectionLabel("文字大小", dpF(16)))
        val scaleRow = LinearLayout(this)
        scaleRow.orientation = LinearLayout.HORIZONTAL
        scaleRow.background = rounded(C_BG_INPUT, 12f, C_BORDER)
        scaleRow.setPadding(dpF(4), dpF(4), dpF(4), dpF(4))
        content.addView(scaleRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })

        var pendingScale = appearance.textScale
        val scaleViews = mutableListOf<Pair<TextView, String>>()
        for (scale in listOf(TextScale.SMALL, TextScale.NORMAL, TextScale.LARGE, TextScale.XLARGE)) {
            val v = TextView(this)
            v.text = TextScale.label(scale)
            v.textSize = 13f * textScaleFactor
            v.gravity = Gravity.CENTER
            v.setPadding(0, dpF(9), 0, dpF(9))
            v.isClickable = true
            scaleRow.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            scaleViews.add(v to scale)
        }

        // 选中样式 + 点击绑定（1.6.0 漏掉了这段，导致点了没有任何反应）
        fun paintTheme() {
            for ((v, mode) in themeViews) {
                val on = mode == pendingTheme
                v.setTextColor(if (on) Color.WHITE else C_TEXT_DIM)
                v.background = if (on) rounded(C_ACCENT, 9f, null) else null
            }
        }
        fun paintScale() {
            for ((v, scale) in scaleViews) {
                val on = scale == pendingScale
                v.setTextColor(if (on) Color.WHITE else C_TEXT_DIM)
                v.background = if (on) rounded(C_ACCENT, 9f, null) else null
            }
        }
        for ((v, mode) in themeViews) {
            v.setOnClickListener {
                pendingTheme = mode
                paintTheme()
            }
        }
        for ((v, scale) in scaleViews) {
            v.setOnClickListener {
                pendingScale = scale
                paintScale()
            }
        }
        paintTheme()
        paintScale()

        // 背景图
        content.addView(sectionLabel("背景图", dpF(16)))
        val bgNote = text("选一张图片当背景；卡片会自动加半透明遮罩，保证文字看得清", 12f, C_TEXT_FAINT)
        bgNote.setPadding(dpF(2), dpF(4), 0, 0)
        content.addView(bgNote)

        val bgRow = LinearLayout(this)
        bgRow.orientation = LinearLayout.HORIZONTAL
        bgRow.gravity = Gravity.CENTER_VERTICAL
        content.addView(bgRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(8) })

        val hasImage = BackgroundImage.exists(this)
        val bgStatus = text(
            if (hasImage) "已设置背景图" else "未设置，使用主题纯色背景",
            12.5f, if (hasImage) C_OK else C_TEXT_FAINT
        )
        bgRow.addView(bgStatus, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val pickImage = actionButton("选择图片", primary = false, compact = true) {
            val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            try {
                startActivityForResult(Intent.createChooser(intent, "选择背景图"), REQUEST_PICK_BACKGROUND)
            } catch (e: Exception) {
                Toast.makeText(this, "没有找到可用的图片选择器", Toast.LENGTH_SHORT).show()
            }
        }
        bgRow.addView(pickImage)

        val removeImage = actionButton("移除", primary = false, compact = true) {
            AlertDialog.Builder(this)
                .setTitle("移除背景图")
                .setMessage("移除后恢复主题纯色背景。")
                .setPositiveButton("移除") { _, _ ->
                    BackgroundImage.remove(this)
                    rebuildForAppearance()
                }
                .setNegativeButton("取消", null)
                .show()
        }
        removeImage.isEnabled = hasImage
        removeImage.alpha = if (hasImage) 1f else 0.45f
        val removeLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        removeLp.marginStart = dpF(8)
        bgRow.addView(removeImage, removeLp)

        // 模糊度
        content.addView(sectionLabel("模糊度", dpF(14)))
        val blurValue = text("${appearance.backgroundBlur}%", 12f, C_TEXT_DIM)
        val blurRow = LinearLayout(this)
        blurRow.orientation = LinearLayout.HORIZONTAL
        blurRow.gravity = Gravity.CENTER_VERTICAL
        content.addView(blurRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(2) })
        val blurBar = android.widget.SeekBar(this)
        blurBar.max = 100
        blurBar.progress = appearance.backgroundBlur
        blurRow.addView(blurBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val blurLabelLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        blurLabelLp.marginStart = dpF(8)
        blurRow.addView(blurValue, blurLabelLp)
        blurBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                blurValue.text = "$progress%"
            }
            override fun onStartTrackingTouch(bar: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(bar: android.widget.SeekBar?) {}
        })

        // 背景图不透明度
        content.addView(sectionLabel("背景图不透明度", dpF(14)))
        val alphaValue = text("${appearance.backgroundAlpha}%", 12f, C_TEXT_DIM)
        val alphaRow = LinearLayout(this)
        alphaRow.orientation = LinearLayout.HORIZONTAL
        alphaRow.gravity = Gravity.CENTER_VERTICAL
        content.addView(alphaRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(2) })
        val alphaBar = android.widget.SeekBar(this)
        alphaBar.max = 100
        alphaBar.progress = appearance.backgroundAlpha
        alphaRow.addView(alphaBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val alphaLabelLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        alphaLabelLp.marginStart = dpF(8)
        alphaRow.addView(alphaValue, alphaLabelLp)
        alphaBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                alphaValue.text = "$progress%"
            }
            override fun onStartTrackingTouch(bar: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(bar: android.widget.SeekBar?) {}
        })

        AlertDialog.Builder(this)
            .setView(content)
            .setPositiveButton("保存") { _, _ ->
                val themeChanged = pendingTheme != appearance.themeMode
                val scaleChanged = pendingScale != appearance.textScale
                val blurChanged = blurBar.progress != appearance.backgroundBlur
                val alphaChanged = alphaBar.progress != appearance.backgroundAlpha
                appearance.themeMode = pendingTheme
                appearance.textScale = pendingScale
                appearance.backgroundBlur = blurBar.progress
                appearance.backgroundAlpha = alphaBar.progress
                // 不看 changed 标记，一律重建：判断逻辑出错时会表现为「保存了没反应」
                rebuildForAppearance()
                setStatus(
                    "外观已更新（主题=$pendingTheme，底色=${if (ThemeHolder.current.isDark) "深" else "浅"}）",
                    C_OK
                )
            }
            .setNegativeButton("取消", null)
            .create()
            .also { it.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE) }
            .show()
    }

    private fun sectionLabel(title: String, topMargin: Int): TextView {
        val v = text(title, 13f, C_TEXT_DIM)
        v.setPadding(0, topMargin, 0, 0)
        return v
    }

    // ------------------------------------------------------------ 自定义渠道配置

    /** 自定义 Agent（渠道）配置页：名称 / 协议 / Base URL / API Key / 请求头 / 模型。 */
    private fun showChannelConfig() {
        val density = resources.displayMetrics.density
        val dpF = { v: Int -> (v * density).toInt() }

        val scroll = ScrollView(this)
        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dpF(20), dpF(8), dpF(20), dpF(8))
        scroll.addView(content)

        content.addView(text("添加渠道", 20f, C_TEXT, bold = true))
        content.addView(text("自定义 Agent：填你自己的兼容接口，问题会直接发给它", 12f, C_TEXT_FAINT).apply {
            setPadding(dpF(2), dpF(6), dpF(2), dpF(4))
        })

        // 名称
        content.addView(text("名称", 13f, C_TEXT_DIM).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpF(14) }
        })
        val nameInput = EditText(this)
        nameInput.hint = "比如：我的网关"
        nameInput.setText(settings.channelName)
        nameInput.setSingleLine(true)
        nameInput.setTextColor(C_TEXT)
        nameInput.setHintTextColor(C_TEXT_FAINT)
        nameInput.textSize = 14f
        nameInput.background = rounded(C_BG_INPUT, 10f, C_BORDER)
        nameInput.setPadding(dpF(12), dpF(10), dpF(12), dpF(10))
        content.addView(nameInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })

        // 协议
        content.addView(text("兼容协议", 13f, C_TEXT_DIM).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpF(14) }
        })
        val protoRow = LinearLayout(this)
        protoRow.orientation = LinearLayout.HORIZONTAL
        protoRow.background = rounded(C_BG_INPUT, 12f, C_BORDER)
        protoRow.setPadding(dpF(4), dpF(4), dpF(4), dpF(4))
        content.addView(protoRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })
        var pendingProtocol = settings.channelProtocol
        val protoViews = mutableListOf<Pair<TextView, String>>()
        for (proto in listOf(ChannelProtocol.OPENAI, ChannelProtocol.ANTHROPIC, ChannelProtocol.RESPONSES)) {
            val v = TextView(this)
            v.text = ChannelProtocol.label(proto)
            v.textSize = 13f
            v.gravity = Gravity.CENTER
            v.setPadding(0, dpF(9), 0, dpF(9))
            v.isClickable = true
            protoRow.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            protoViews.add(v to proto)
        }
        fun paintProto() {
            for ((v, proto) in protoViews) {
                val on = proto == pendingProtocol
                v.setTextColor(if (on) Color.WHITE else C_TEXT_DIM)
                v.background = if (on) rounded(C_ACCENT, 9f, null) else null
            }
        }
        for ((v, proto) in protoViews) {
            v.setOnClickListener {
                pendingProtocol = proto
                paintProto()
            }
        }
        paintProto()

        // Base URL
        content.addView(text("Base URL", 13f, C_TEXT_DIM).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpF(14) }
        })
        val urlInput = EditText(this)
        urlInput.hint = "https://api.example.com/v1"
        urlInput.setText(settings.channelBaseUrl)
        urlInput.setSingleLine(true)
        urlInput.setTextColor(C_TEXT)
        urlInput.setHintTextColor(C_TEXT_FAINT)
        urlInput.textSize = 14f
        urlInput.background = rounded(C_BG_INPUT, 10f, C_BORDER)
        urlInput.setPadding(dpF(12), dpF(10), dpF(12), dpF(10))
        content.addView(urlInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })

        // API Key
        val keyTitleRow = LinearLayout(this)
        keyTitleRow.orientation = LinearLayout.HORIZONTAL
        keyTitleRow.gravity = Gravity.CENTER_VERTICAL
        content.addView(keyTitleRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(14) })
        keyTitleRow.addView(text("API Key", 13f, C_TEXT_DIM), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val pasteKey = text("粘贴", 13f, C_ACCENT, bold = true)
        pasteKey.setPadding(dpF(8), 0, 0, 0)
        pasteKey.isClickable = true
        keyTitleRow.addView(pasteKey)

        val keyRow = LinearLayout(this)
        keyRow.orientation = LinearLayout.HORIZONTAL
        keyRow.gravity = Gravity.CENTER_VERTICAL
        content.addView(keyRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })
        val keyInput = EditText(this)
        keyInput.hint = "sk-..."
        keyInput.setText(settings.channelApiKey)
        keyInput.setSingleLine(true)
        keyInput.setTextColor(C_TEXT)
        keyInput.setHintTextColor(C_TEXT_FAINT)
        keyInput.textSize = 14f
        keyInput.background = rounded(C_BG_INPUT, 10f, C_BORDER)
        keyInput.setPadding(dpF(12), dpF(10), dpF(12), dpF(10))
        keyInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        keyInput.typeface = Typeface.MONOSPACE
        keyRow.addView(keyInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        pasteKey.setOnClickListener {
            val clip = (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            val value = clip.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
            if (!value.isNullOrBlank()) keyInput.setText(value)
        }
        val eye = TextView(this)
        eye.text = "👁"
        eye.textSize = 16f
        eye.gravity = Gravity.CENTER
        eye.setPadding(dpF(10), dpF(10), dpF(4), dpF(10))
        eye.isClickable = true
        var keyVisible = false
        eye.setOnClickListener {
            keyVisible = !keyVisible
            keyInput.inputType = if (keyVisible) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            keyInput.typeface = if (keyVisible) Typeface.DEFAULT else Typeface.MONOSPACE
        }
        keyRow.addView(eye)

        // 请求头（可选）
        content.addView(text("请求头（可选）", 13f, C_TEXT_DIM).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpF(14) }
        })
        val headersInput = EditText(this)
        headersInput.hint = "每行一个请求头，例如：X-Title: deepthink"
        headersInput.setText(settings.channelHeaders)
        headersInput.setTextColor(C_TEXT)
        headersInput.setHintTextColor(C_TEXT_FAINT)
        headersInput.textSize = 13.5f
        headersInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        headersInput.minLines = 2
        headersInput.gravity = Gravity.TOP or Gravity.START
        headersInput.background = rounded(C_BG_INPUT, 10f, C_BORDER)
        headersInput.setPadding(dpF(12), dpF(10), dpF(12), dpF(10))
        content.addView(headersInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })

        // 模型
        content.addView(text("模型", 13f, C_TEXT_DIM).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpF(14) }
        })
        val fetchModels = text("☁ 获取模型", 13.5f, C_ACCENT, bold = true)
        fetchModels.gravity = Gravity.CENTER
        fetchModels.setPadding(0, dpF(10), 0, dpF(10))
        fetchModels.background = rounded(C_BG_INPUT, 10f, C_BORDER)
        fetchModels.isClickable = true
        content.addView(fetchModels, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })
        val modelInput = EditText(this)
        modelInput.hint = "模型名，例如：gpt-4o-mini"
        modelInput.setText(settings.channelModel)
        modelInput.setSingleLine(true)
        modelInput.setTextColor(C_TEXT)
        modelInput.setHintTextColor(C_TEXT_FAINT)
        modelInput.textSize = 14f
        modelInput.background = rounded(C_BG_INPUT, 10f, C_BORDER)
        modelInput.setPadding(dpF(12), dpF(10), dpF(12), dpF(10))
        content.addView(modelInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })
        fetchModels.setOnClickListener {
            settings.channelBaseUrl = urlInput.text.toString()
            settings.channelApiKey = keyInput.text.toString()
            fetchModels.text = "获取中…"
            channel.fetchModels { models, error ->
                fetchModels.text = "☁ 获取模型"
                if (models == null) {
                    setStatus("获取模型失败：${error ?: "未知错误"}", C_WARN)
                } else if (models.isEmpty()) {
                    setStatus("接口返回了空模型列表，请手动填写模型名", C_WARN)
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("选择模型")
                        .setItems(models.toTypedArray()) { _, which ->
                            modelInput.setText(models[which])
                        }
                        .show()
                }
            }
        }

        val dialog = AlertDialog.Builder(this)
            .setView(scroll)
            .setPositiveButton("保存") { _, _ ->
                settings.channelName = nameInput.text.toString()
                settings.channelProtocol = pendingProtocol
                settings.channelBaseUrl = urlInput.text.toString()
                settings.channelApiKey = keyInput.text.toString()
                settings.channelHeaders = headersInput.text.toString()
                settings.channelModel = modelInput.text.toString()
                settings.mode = ThinkingMode.CUSTOM
                applyModeToUi()
                refreshAll()
                setStatus("已保存渠道：${customAgentName()}", C_OK)
            }
            .setNegativeButton("取消", null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
    }

    /**
     * 同步执行一次搜索（在后台线程里调用）：给 DeepSeek function calling 和渠道搜索用。
     * official 走 DeepSeek 服务端工具，不会到这里；这里只处理 custom / anysearch。
     */
    private fun querySearchSync(query: String): String {
        return try {
            val url = if (settings.searchProvider == SearchProvider.ANYSEARCH) {
                "https://api.anysearch.com/v1/search"
            } else {
                settings.customSearchUrl
            }
            if (url.isBlank()) return "搜索失败：还没配置搜索接口地址"
            val body = org.json.JSONObject()
            if (settings.searchProvider == SearchProvider.ANYSEARCH) {
                body.put("query", query)
                body.put("max_results", settings.anysearchMaxResults.coerceIn(1, 50))
            } else {
                body.put("query", query)
                body.put("q", query)
                body.put("max_results", 10)
            }
            val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection)
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 15_000
                conn.readTimeout = 40_000
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Accept", "application/json")
                if (settings.searchProvider == SearchProvider.ANYSEARCH) {
                    conn.setRequestProperty("x-anysearch-client", "deepthink-android")
                    if (settings.anysearchKey.isNotBlank()) {
                        conn.setRequestProperty("Authorization", "Bearer ${settings.anysearchKey}")
                    }
                } else if (settings.customSearchKey.isNotBlank()) {
                    conn.setRequestProperty("Authorization", "Bearer ${settings.customSearchKey}")
                }
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                if (code !in 200..299) return "搜索失败（HTTP $code）：${text.take(200)}"
                val hits = parseSearchHits(text)
                if (hits.isEmpty()) return "没有搜到与「$query」相关的结果"
                buildString {
                    append("关于「$query」的搜索结果：\n")
                    hits.take(8).forEachIndexed { i, (title, link, snippet) ->
                        append("${i + 1}. $title\n   $link\n")
                        if (snippet.isNotBlank()) append("   ${snippet.take(300)}\n")
                    }
                }.trim()
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            "搜索失败：${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** 解析任意一种常见搜索接口返回（AnySearch / OpenAI 风格 / 直接数组）。 */
    private fun parseSearchHits(text: String): List<Triple<String, String, String>> {
        val hits = mutableListOf<Triple<String, String, String>>()
        fun addArray(arr: org.json.JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url", "").ifBlank { o.optString("link", "") }
                if (url.isBlank()) continue
                hits.add(Triple(
                    o.optString("title", "").ifBlank { o.optString("name", "") },
                    url,
                    o.optString("snippet", "").ifBlank { o.optString("description", "") }
                        .ifBlank { o.optString("content", "") }
                ))
            }
        }
        try {
            val t = text.trim()
            if (t.startsWith("[")) { addArray(org.json.JSONArray(t)); return hits }
            val json = org.json.JSONObject(t)
            val data = json.opt("data")
            if (data is org.json.JSONObject) {
                val code = json.optInt("code", 0)
                if (code != 0) return hits
                addArray(data.optJSONArray("results"))
                if (hits.isEmpty()) addArray(data.optJSONArray("items"))
            } else if (data is org.json.JSONArray) {
                addArray(data)
            }
            if (hits.isEmpty()) addArray(json.optJSONArray("results"))
            if (hits.isEmpty()) addArray(json.optJSONArray("items"))
            if (hits.isEmpty()) addArray(json.optJSONArray("hits"))
        } catch (e: Exception) {
            // 解析失败就返回空
        }
        return hits
    }

    // ------------------------------------------------------------ 联网服务提供方

    /** 顶栏/状态里显示的联网搜索提供方名称。 */
    private fun searchProviderLabel(): String = when (settings.searchProvider) {
        SearchProvider.CUSTOM -> "第三方（自定义）"
        SearchProvider.ANYSEARCH -> "AnySearch"
        else -> "官方（DeepSeek）"
    }

    /** 是否开启联网搜索（官方用服务端工具，自定义/AnySearch 用本地调接口）。 */
    private fun webSearchEnabled(): Boolean = settings.webSearch

    /** 「设置 → 联网服务提供方」：官方 / 第三方自定义 / AnySearch。 */
    private fun showSearchSettings() {
        val density = resources.displayMetrics.density
        val dpF = { v: Int -> (v * density).toInt() }

        val scroll = ScrollView(this)
        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dpF(20), dpF(8), dpF(20), dpF(8))
        scroll.addView(content)

        content.addView(text("联网服务提供方", 20f, C_TEXT, bold = true))
        content.addView(text("选择联网搜索用哪个提供方；官方用 DeepSeek 自带搜索。", 12f, C_TEXT_FAINT).apply {
            setPadding(dpF(2), dpF(6), dpF(2), dpF(4))
        })

        // 提供方三选一
        content.addView(text("网页搜索提供方", 13f, C_TEXT_DIM).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpF(14) }
        })
        val providerRow = LinearLayout(this)
        providerRow.orientation = LinearLayout.HORIZONTAL
        providerRow.background = rounded(C_BG_INPUT, 12f, C_BORDER)
        providerRow.setPadding(dpF(4), dpF(4), dpF(4), dpF(4))
        content.addView(providerRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })

        var pendingProvider = settings.searchProvider
        val providerViews = mutableListOf<Pair<TextView, String>>()
        for (p in listOf(SearchProvider.OFFICIAL, SearchProvider.CUSTOM, SearchProvider.ANYSEARCH)) {
            val v = TextView(this)
            v.text = when (p) {
                SearchProvider.CUSTOM -> "第三方"
                SearchProvider.ANYSEARCH -> "AnySearch"
                else -> "官方"
            }
            v.textSize = 13f
            v.gravity = Gravity.CENTER
            v.setPadding(0, dpF(9), 0, dpF(9))
            v.isClickable = true
            providerRow.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            providerViews.add(v to p)
        }

        val officialNote = text(
            "使用 DeepSeek 服务端工具 deepseek_web_search（仅 V4.1 Flash 支持），不额外收费，只消耗模型 token。",
            12f, C_TEXT_FAINT
        )
        officialNote.setPadding(dpF(2), dpF(10), dpF(2), 0)
        content.addView(officialNote)

        // 第三方自定义
        val customBox = LinearLayout(this)
        customBox.orientation = LinearLayout.VERTICAL
        content.addView(customBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(10) })
        customBox.addView(text("自定义搜索接口地址", 13f, C_TEXT_DIM))
        val urlInput = EditText(this)
        urlInput.hint = "https://example.com/search"
        urlInput.setText(settings.customSearchUrl)
        urlInput.setSingleLine(true)
        urlInput.setTextColor(C_TEXT)
        urlInput.setHintTextColor(C_TEXT_FAINT)
        urlInput.textSize = 14f
        urlInput.background = rounded(C_BG_INPUT, 10f, C_BORDER)
        urlInput.setPadding(dpF(12), dpF(10), dpF(12), dpF(10))
        customBox.addView(urlInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })
        customBox.addView(text("API Key（可选）", 13f, C_TEXT_DIM).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpF(10) }
        })
        val keyInput = EditText(this)
        keyInput.hint = "sk-..."
        keyInput.setText(settings.customSearchKey)
        keyInput.setSingleLine(true)
        keyInput.setTextColor(C_TEXT)
        keyInput.setHintTextColor(C_TEXT_FAINT)
        keyInput.textSize = 14f
        keyInput.background = rounded(C_BG_INPUT, 10f, C_BORDER)
        keyInput.setPadding(dpF(12), dpF(10), dpF(12), dpF(10))
        keyInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        customBox.addView(keyInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })
        customBox.addView(text(
            "接口约定：POST JSON {\"query\":\"…\",\"max_results\":10}，返回 {\"results\":[{\"title\",\"url\",\"snippet\"}]}；" +
                    "也兼容 data.results / items / 直接数组。带 Key 时会加 Authorization: Bearer <key>。",
            11.5f, C_TEXT_FAINT
        ).apply {
            setPadding(dpF(2), dpF(6), dpF(2), 0)
            setLineSpacing(dpF(2).toFloat(), 1f)
        })

        // AnySearch
        val anyBox = LinearLayout(this)
        anyBox.orientation = LinearLayout.VERTICAL
        content.addView(anyBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(10) })
        anyBox.addView(text("AnySearch API Key（可留空，匿名有试用额度）", 13f, C_TEXT_DIM))
        val anyKeyInput = EditText(this)
        anyKeyInput.hint = "as_sk_..."
        anyKeyInput.setText(settings.anysearchKey)
        anyKeyInput.setSingleLine(true)
        anyKeyInput.setTextColor(C_TEXT)
        anyKeyInput.setHintTextColor(C_TEXT_FAINT)
        anyKeyInput.textSize = 14f
        anyKeyInput.background = rounded(C_BG_INPUT, 10f, C_BORDER)
        anyKeyInput.setPadding(dpF(12), dpF(10), dpF(12), dpF(10))
        anyKeyInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        anyBox.addView(anyKeyInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })
        anyBox.addView(text("每次返回结果数（1–50，默认 10）", 13f, C_TEXT_DIM).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpF(10) }
        })
        val anyCountInput = EditText(this)
        anyCountInput.hint = "10"
        anyCountInput.setText(settings.anysearchMaxResults.toString())
        anyCountInput.setSingleLine(true)
        anyCountInput.inputType = InputType.TYPE_CLASS_NUMBER
        anyCountInput.setTextColor(C_TEXT)
        anyCountInput.setHintTextColor(C_TEXT_FAINT)
        anyCountInput.textSize = 14f
        anyCountInput.background = rounded(C_BG_INPUT, 10f, C_BORDER)
        anyCountInput.setPadding(dpF(12), dpF(10), dpF(12), dpF(10))
        anyBox.addView(anyCountInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })
        anyBox.addView(text(
            "AnySearch 是第三方搜索服务，这里的接入只作为可选项，不是官方推荐，也不是引流。\n" +
                    "匿名额度：不填 Key 也能先试用（免费、不用注册），具体次数以 AnySearch 为准；" +
                    "注册账号并配置 API Key 后每天有 1000 次免费搜索调用，额度用完会提示去控制台配置 Key。\n" +
                    "搜索接口：https://api.anysearch.com",
            11.5f, C_TEXT_FAINT
        ).apply {
            setPadding(dpF(2), dpF(6), dpF(2), 0)
            setLineSpacing(dpF(2).toFloat(), 1f)
        })
        val anyLink = text("AnySearch 官网：https://anysearch.com（点击打开）", 12.5f, C_ACCENT, bold = true)
        anyLink.setPadding(dpF(2), dpF(8), dpF(2), 0)
        anyLink.isClickable = true
        anyLink.setOnClickListener {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://anysearch.com")))
            } catch (e: Exception) {
                Toast.makeText(this, "没有可打开网址的浏览器", Toast.LENGTH_SHORT).show()
            }
        }
        anyBox.addView(anyLink)

        // 测试按钮
        val testRow = LinearLayout(this)
        testRow.orientation = LinearLayout.HORIZONTAL
        testRow.gravity = Gravity.CENTER_VERTICAL
        content.addView(testRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(14) })
        val testButton = actionButton("测试搜索", primary = false, compact = true) { }
        testRow.addView(testButton)
        fun runTest() {
            val provider = pendingProvider
            if (provider == SearchProvider.OFFICIAL) {
                Toast.makeText(this@MainActivity, "官方搜索在 V4.1 Flash 下直接用，无需测试", Toast.LENGTH_SHORT).show()
            } else {
                // 先把输入框写回设置，测试用的是刚填的内容
                settings.customSearchUrl = urlInput.text.toString()
                settings.customSearchKey = keyInput.text.toString()
                settings.anysearchKey = anyKeyInput.text.toString()
                settings.anysearchMaxResults = anyCountInput.text.toString().toIntOrNull() ?: 10
                testButton.isEnabled = false
                setStatus("正在测试搜索…", C_TEXT_DIM)
                searchClient.search(provider, "DeepSeek", settings,
                    onSuccess = { result ->
                        testButton.isEnabled = true
                        setStatus("连接成功，返回 ${result.hits.size} 条结果", C_OK)
                    },
                    onError = { message ->
                        testButton.isEnabled = true
                        setStatus("连接失败：$message", C_WARN)
                    },
                )
            }
        }
        testButton.setOnClickListener { runTest() }

        fun paintProviders() {
            for ((v, p) in providerViews) {
                val on = p == pendingProvider
                v.setTextColor(if (on) Color.WHITE else C_TEXT_DIM)
                v.background = if (on) rounded(C_ACCENT, 9f, null) else null
            }
            customBox.visibility = if (pendingProvider == SearchProvider.CUSTOM) View.VISIBLE else View.GONE
            anyBox.visibility = if (pendingProvider == SearchProvider.ANYSEARCH) View.VISIBLE else View.GONE
            officialNote.visibility = if (pendingProvider == SearchProvider.OFFICIAL) View.VISIBLE else View.GONE
        }
        for ((v, p) in providerViews) {
            v.setOnClickListener {
                pendingProvider = p
                paintProviders()
            }
        }
        paintProviders()

        val dialog = AlertDialog.Builder(this)
            .setView(scroll)
            .setPositiveButton("保存") { _, _ ->
                settings.searchProvider = pendingProvider
                settings.customSearchUrl = urlInput.text.toString()
                settings.customSearchKey = keyInput.text.toString()
                settings.anysearchKey = anyKeyInput.text.toString()
                settings.anysearchMaxResults = anyCountInput.text.toString().toIntOrNull() ?: 10
                applyModeToUi()
                refreshSessionCopy()
                setStatus("联网服务提供方：${searchProviderLabel()}", C_OK)
            }
            .setNegativeButton("取消", null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
    }

    // ------------------------------------------------------------ 思考方式面板

    /** 打开「选择思考方式」面板（样式对齐 dsh go 的模型选择）。 */
    private fun showModePicker() {
        val density = resources.displayMetrics.density
        val dpF = { v: Int -> (v * density).toInt() }

        var dlgRef: AlertDialog? = null
        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dpF(20), dpF(8), dpF(20), dpF(8))

        val title = text("选择思考方式", 18f, C_TEXT, bold = true)
        content.addView(title)

        // 分段切换：deepthink / DeepSeek
        val segmented = LinearLayout(this)
        segmented.orientation = LinearLayout.HORIZONTAL
        segmented.background = rounded(C_BG_INPUT, 12f, C_BORDER)
        segmented.setPadding(dpF(4), dpF(4), dpF(4), dpF(4))
        val segParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        segParams.topMargin = dpF(14)
        content.addView(segmented, segParams)

        val segSelf = TextView(this)
        val segDeepSeek = TextView(this)
        val segPublic = TextView(this)
        val segCustom = TextView(this)
        for (seg in listOf(segSelf, segDeepSeek, segPublic, segCustom)) {
            seg.gravity = Gravity.CENTER
            seg.textSize = 13f
            seg.typeface = Typeface.DEFAULT_BOLD
            seg.setPadding(0, dpF(9), 0, dpF(9))
            seg.isClickable = true
        }
        segSelf.text = "deepthink"
        segDeepSeek.text = "DeepSeek"
        segPublic.text = "公益版"
        segCustom.text = "自定义"
        segCustom.textSize = 13f
        for (seg in listOf(segSelf, segDeepSeek, segPublic, segCustom)) {
            segmented.addView(seg, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        // 介绍文案：deepthink / 公益版 各一句，DeepSeek 用 box 里的
        val selfDesc = text(DESC_SELF, 13f, C_TEXT_DIM)
        selfDesc.setPadding(dpF(2), dpF(12), dpF(2), dpF(4))
        content.addView(selfDesc)

        val publicDesc = text(DESC_PUBLIC, 13f, C_TEXT_DIM)
        publicDesc.setPadding(dpF(2), dpF(12), dpF(2), dpF(4))
        publicDesc.visibility = View.GONE
        content.addView(publicDesc)

        // DeepSeek 的详细设置（选中时才展开）
        val deepSeekBox = LinearLayout(this)
        deepSeekBox.orientation = LinearLayout.VERTICAL
        val boxParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        boxParams.topMargin = dpF(12)
        content.addView(deepSeekBox, boxParams)

        val publicBox = LinearLayout(this)
        publicBox.orientation = LinearLayout.VERTICAL
        content.addView(publicBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(4) })
        val publicCard = LinearLayout(this)
        publicCard.orientation = LinearLayout.VERTICAL
        publicCard.background = rounded(C_BG_CARD, 12f, C_BORDER)
        publicCard.setPadding(dpF(14), dpF(12), dpF(14), dpF(12))
        publicBox.addView(publicCard)
        publicCard.addView(text("deepseek 公益版（bushi）", 14f, C_TEXT, bold = true))
        publicCard.addView(text(
            "不联网、不调用任何 API，用预设话术应付提问。\n纯演示用，回复会标注「公益版」。",
            12f, C_TEXT_FAINT
        ))
        publicBox.visibility = View.GONE

        // 自定义渠道（Agent）面板（选中时才展开）：显示当前配置 + 打开完整配置页
        val customBox = LinearLayout(this)
        customBox.orientation = LinearLayout.VERTICAL
        content.addView(customBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(4) })
        val customCard = LinearLayout(this)
        customCard.orientation = LinearLayout.VERTICAL
        customCard.background = rounded(C_BG_CARD, 12f, C_BORDER)
        customCard.setPadding(dpF(14), dpF(12), dpF(14), dpF(12))
        customCard.isClickable = true
        customBox.addView(customCard)
        customCard.addView(text("自定义 Agent（自定义渠道）", 14f, C_TEXT, bold = true))
        val channelSummary = text(
            if (settings.channelReady) {
                "已配置：${settings.channelName.ifBlank { "未命名渠道" }} · ${ChannelProtocol.label(settings.channelProtocol)} · ${settings.channelModel}"
            } else {
                "还没配置：点这里填写名称、协议、Base URL、API Key 和模型"
            },
            12f, C_TEXT_FAINT
        )
        customCard.addView(channelSummary)
        customCard.setOnClickListener { showChannelConfig() }
        customBox.visibility = View.GONE

        var selectedModel = settings.model

        // 模型卡片
        deepSeekBox.addView(text("模型", 13f, C_TEXT_DIM))
        val modelRow = LinearLayout(this)
        modelRow.orientation = LinearLayout.HORIZONTAL
        deepSeekBox.addView(modelRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })

        fun makeModelCard(model: String): LinearLayout {
            val card = LinearLayout(this)
            card.orientation = LinearLayout.VERTICAL
            card.setPadding(dpF(14), dpF(12), dpF(14), dpF(12))
            card.isClickable = true
            // 大字用官网叫法（V4.1 Flash / V4 Pro），小字标真实 API 模型名
            card.addView(text(DeepSeekModel.shortLabel(model), 14f, C_TEXT, bold = true))
            card.addView(text(DeepSeekModel.subtitle(model), 12f, C_TEXT_FAINT))
            card.tag = model
            return card
        }
        val cardFlash = makeModelCard(DeepSeekModel.FLASH)
        val cardPro = makeModelCard(DeepSeekModel.PRO)
        modelRow.addView(cardFlash, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        modelRow.addView(cardPro, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dpF(8) })

        // 联网搜索：显示当前提供方，点开去设置
        val webRow = LinearLayout(this)
        webRow.orientation = LinearLayout.HORIZONTAL
        webRow.gravity = Gravity.CENTER_VERTICAL
        webRow.background = rounded(C_BG_INPUT, 10f, C_BORDER)
        webRow.setPadding(dpF(12), dpF(10), dpF(12), dpF(10))
        deepSeekBox.addView(webRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(14) })

        val webLabel = LinearLayout(this)
        webLabel.orientation = LinearLayout.VERTICAL
        webRow.addView(webLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        webLabel.addView(text("联网搜索", 13.5f, C_TEXT, bold = true))
        webLabel.addView(text("当前：${searchProviderLabel()}（去「设置 → 联网服务提供方」改）", 11.5f, C_TEXT_FAINT))

        val webSwitch = android.widget.Switch(this)
        webSwitch.isChecked = settings.webSearch
        webSwitch.setOnCheckedChangeListener { _, checked ->
            settings.webSearch = checked
            if (checked && selectedModel != DeepSeekModel.FLASH) {
                Toast.makeText(this, "联网搜索仅 V4.1 Flash 支持，切到 Flash 才能用", Toast.LENGTH_LONG).show()
            }
        }
        webRow.addView(webSwitch)
        webRow.setOnClickListener { dlgRef?.dismiss(); showSearchSettings() }

        // 思考深度
        val depthTitle = text("思考深度", 13f, C_TEXT_DIM)
        deepSeekBox.addView(depthTitle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(14) })
        val depthRow = LinearLayout(this)
        depthRow.orientation = LinearLayout.HORIZONTAL
        depthRow.background = rounded(C_BG_ELEVATED, 10f, C_BORDER)
        depthRow.setPadding(dpF(4), dpF(4), dpF(4), dpF(4))
        deepSeekBox.addView(depthRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })
        val depthViews = mutableListOf<TextView>()
        for (depth in listOf(ThinkingDepth.NONE, ThinkingDepth.LOW, ThinkingDepth.HIGH, ThinkingDepth.MAX)) {
            val v = TextView(this)
            v.text = ThinkingDepth.label(depth)
            v.textSize = 13f
            v.gravity = Gravity.CENTER
            v.setPadding(0, dpF(8), 0, dpF(8))
            v.isClickable = true
            v.tag = depth
            depthRow.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            depthViews.add(v)
        }

        // API Key
        val keyTitle = text("DeepSeek API Key", 13f, C_TEXT_DIM)
        deepSeekBox.addView(keyTitle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(14) })
        // Key 区：已保存的 Key 永远不显示明文，只显示掩码；要换就粘贴新的，要删就点「删除」
        val hasKey = settings.apiKey.isNotBlank()
        val keyRow = LinearLayout(this)
        keyRow.orientation = LinearLayout.HORIZONTAL
        keyRow.gravity = Gravity.CENTER_VERTICAL
        deepSeekBox.addView(keyRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })

        val keyInput = EditText(this)
        keyInput.hint = if (hasKey) "已保存，粘贴新 Key 可替换" else "sk-...（只存本机）"
        keyInput.setText("")
        keyInput.setSingleLine(true)
        keyInput.setTextColor(C_TEXT)
        keyInput.setHintTextColor(C_TEXT_FAINT)
        keyInput.textSize = 14f
        keyInput.background = rounded(C_BG_INPUT, 10f, C_BORDER)
        keyInput.setPadding(dpF(12), dpF(10), dpF(12), dpF(10))
        // 输入时也打码，避免旁人 / 录屏看到
        keyInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        keyInput.typeface = Typeface.MONOSPACE
        keyRow.addView(keyInput, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val deleteKey = actionButton("删除", primary = false, compact = true) {}
        deleteKey.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("删除 API Key")
                .setMessage("删除后 DeepSeek 模式将不可用，直到重新填入新的 Key。确定删除吗？")
                .setPositiveButton("删除") { _, _ ->
                    settings.apiKey = ""
                    deepSeek.clearHistory()
                    keyInput.setText("")
                    keyInput.hint = "sk-...（只存本机）"
                    deleteKey.isEnabled = false
                    deleteKey.alpha = 0.45f
                    setStatus("已删除本机保存的 API Key", C_OK)
                }
                .setNegativeButton("取消", null)
                .show()
        }
        deleteKey.isEnabled = hasKey
        deleteKey.alpha = if (hasKey) 1f else 0.45f
        val deleteParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        deleteParams.marginStart = dpF(8)
        keyRow.addView(deleteKey, deleteParams)

        // 已保存 Key 的掩码（如 sk-d5f5c****cfe1）
        keyMaskView = text(
            if (hasKey) "当前：${maskKey(settings.apiKey)}" else "当前：未设置",
            12f, if (hasKey) C_TEXT_FAINT else C_WARN
        )
        keyMaskView.setPadding(dpF(2), dpF(6), 0, 0)
        deepSeekBox.addView(keyMaskView)

        val testRow = LinearLayout(this)
        testRow.orientation = LinearLayout.HORIZONTAL
        testRow.gravity = Gravity.CENTER_VERTICAL
        deepSeekBox.addView(testRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(8) })
        val testButton = actionButton("测试连接", primary = false, compact = true) {}
        testButton.setOnClickListener {
            val pasted = keyInput.text.toString().trim()
            if (pasted.isNotEmpty()) settings.apiKey = pasted
            settings.model = selectedModel
            testButton.text = "测试中……"
            testButton.isEnabled = false
            deepSeek.testConnection { ok, message ->
                testButton.text = "测试连接"
                testButton.isEnabled = true
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
        testRow.addView(testButton)

        // 余额卡片（照 dsh go 的 ¥27.49 那个样子）
        val balanceCard = LinearLayout(this)
        balanceCard.orientation = LinearLayout.VERTICAL
        balanceCard.background = rounded(C_BG_CARD, 12f, C_BORDER)
        balanceCard.setPadding(dpF(14), dpF(12), dpF(14), dpF(12))
        deepSeekBox.addView(balanceCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(12) })

        val balanceHead = LinearLayout(this)
        balanceHead.orientation = LinearLayout.HORIZONTAL
        balanceHead.gravity = Gravity.CENTER_VERTICAL
        balanceCard.addView(balanceHead)
        balanceHead.addView(text("账户余额", 13f, C_TEXT_DIM), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val refreshBalance = actionButton("刷新", primary = false, compact = true) { loadBalance() }
        balanceHead.addView(refreshBalance)

        balanceAmount = text("—", 22f, C_TEXT, bold = true)
        balanceCard.addView(balanceAmount, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dpF(6) })
        balanceDetail = text("点「刷新」查询", 12f, C_TEXT_FAINT)
        balanceCard.addView(balanceDetail)

        fun paintModelCards() {
            for ((card, model) in listOf(cardFlash to DeepSeekModel.FLASH, cardPro to DeepSeekModel.PRO)) {
                val on = model == selectedModel
                card.background = if (on) rounded(C_ACCENT_DEEP, 12f, C_ACCENT)
                else rounded(C_BG_CARD, 12f, C_BORDER)
            }
            // 只有 reasoner 能调思考深度
            val canDepth = DeepSeekModel.supportsReasoning(selectedModel)
            depthRow.alpha = if (canDepth) 1f else 0.4f
            depthViews.forEach { it.isEnabled = canDepth }
        }

        fun paintDepth() {
            for (v in depthViews) {
                val on = (v.tag as String) == settings.depth
                v.setTextColor(if (on) Color.WHITE else C_TEXT_DIM)
                v.background = if (on) rounded(C_ACCENT, 9f, null) else null
            }
        }

        cardFlash.setOnClickListener { selectedModel = DeepSeekModel.FLASH; paintModelCards() }
        cardPro.setOnClickListener { selectedModel = DeepSeekModel.PRO; paintModelCards() }
        for (v in depthViews) {
            v.setOnClickListener {
                if (DeepSeekModel.supportsReasoning(selectedModel)) {
                    settings.depth = v.tag as String
                    paintDepth()
                }
            }
        }

        var pendingMode = settings.mode

        fun applyMode(mode: String) {
            pendingMode = mode
            for ((seg, value) in listOf(
                segSelf to ThinkingMode.SELF,
                segDeepSeek to ThinkingMode.DEEPSEEK,
                segPublic to ThinkingMode.PUBLIC,
                segCustom to ThinkingMode.CUSTOM,
            )) {
                val on = mode == value
                seg.setTextColor(if (on) C_TEXT else C_TEXT_DIM)
                seg.background = if (on) rounded(C_BG_ELEVATED, 9f, null) else null
            }
            deepSeekBox.visibility = if (mode == ThinkingMode.DEEPSEEK) View.VISIBLE else View.GONE
            publicBox.visibility = if (mode == ThinkingMode.PUBLIC) View.VISIBLE else View.GONE
            customBox.visibility = if (mode == ThinkingMode.CUSTOM) View.VISIBLE else View.GONE
            // 介绍文案跟随模式
            selfDesc.visibility = if (mode == ThinkingMode.SELF) View.VISIBLE else View.GONE
            publicDesc.visibility = if (mode == ThinkingMode.PUBLIC) View.VISIBLE else View.GONE
        }

        segSelf.setOnClickListener { applyMode(ThinkingMode.SELF) }
        segDeepSeek.setOnClickListener { applyMode(ThinkingMode.DEEPSEEK) }
        segPublic.setOnClickListener { applyMode(ThinkingMode.PUBLIC) }
        segCustom.setOnClickListener {
            applyMode(ThinkingMode.CUSTOM)
            dlgRef?.dismiss()
            showChannelConfig()
        }

        applyMode(settings.mode)
        paintModelCards()
        paintDepth()
        if (settings.deepseekReady) loadBalance()

        AlertDialog.Builder(this)
            .setView(content)
            .setPositiveButton("保存") { _, _ ->
                val chosen = pendingMode
                // AI 模式和自定义渠道都不保留「必须自己作答」的任务
                if (chosen != ThinkingMode.SELF) {
                    session.dropPendingTasks()
                    renderTranscript()
                }
                val pasted = keyInput.text.toString().trim()
                if (pasted.isNotEmpty()) settings.apiKey = pasted
                settings.model = selectedModel
                if (chosen != ThinkingMode.DEEPSEEK) {
                    // 切到非 DeepSeek：清空排队队列（正在等的那条会自然答完）
                    questionQueue.clear()
                }
                settings.mode = chosen
                applyModeToUi()
                setStatus(
                    when (chosen) {
                        ThinkingMode.DEEPSEEK -> "思考方式：DeepSeek"
                        ThinkingMode.PUBLIC -> "思考方式：公益版"
                        ThinkingMode.CUSTOM -> "思考方式：自定义 Agent（${customAgentName()}）"
                        else -> "思考方式：deepthink"
                    },
                    C_OK
                )
            }
            .setNegativeButton("取消", null)
            .create()
            .also { dlg ->
                dlgRef = dlg
                dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                dlg.show()
            }
    }

    /** Key 掩码：只露前 8 位和后 4 位，中间用 **** 盖住。 */
    private fun maskKey(key: String): String {
        if (key.length <= 12) return "****"
        return key.take(8) + "****" + key.takeLast(4)
    }

    /** 查询并显示 DeepSeek 账户余额。 */
    private fun loadBalance() {
        if (!::balanceAmount.isInitialized) return
        balanceAmount.text = "查询中…"
        balanceAmount.setTextColor(C_TEXT_DIM)
        balanceDetail.text = "正在读取账户余额"
        deepSeek.fetchBalance { info, error ->
            if (info == null) {
                balanceAmount.text = "查询失败"
                balanceAmount.setTextColor(C_WARN)
                balanceDetail.text = error ?: "未知错误"
                balanceDetail.setTextColor(C_WARN)
            } else {
                val symbol = if (info.currency == "CNY") "¥" else "${info.currency} "
                balanceAmount.text = "$symbol${info.total}"
                balanceAmount.setTextColor(if (info.available) C_OK else C_WARN)
                balanceDetail.text =
                    "账户" + (if (info.available) "可用" else "不可用（余额不足或已停用）") +
                            " · 赠送余额 $symbol${info.granted}"
                balanceDetail.setTextColor(C_TEXT_FAINT)
            }
        }
    }

    /** 把当前思考方式反映到顶栏和界面状态。 */
    private fun applyModeToUi() {
        if (::modeChip.isInitialized) {
            val mode = settings.mode
            modeChip.text = when (mode) {
                ThinkingMode.DEEPSEEK -> "DeepSeek ▾"
                ThinkingMode.PUBLIC -> "公益版 ▾"
                ThinkingMode.CUSTOM -> "${customAgentName()} ▾"
                else -> "deepthink ▾"
            }
            modeChip.setTextColor(if (mode == ThinkingMode.SELF) C_TEXT else Color.WHITE)
            modeChip.background = if (mode == ThinkingMode.SELF) {
                ripple(C_BG_ELEVATED)
            } else {
                ripple(C_ACCENT_DEEP)
            }
        }
        refreshSessionCopy()
        updateNav()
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
            "1. 本应用默认的 deepthink 模式不含任何人工智能、大模型或联网服务；" +
            "只有你在「思考方式」里主动切到 DeepSeek 并填入自己的 API Key 后，" +
            "才会联网调用 api.deepseek.com。\n" +
            "2. deepthink 模式下所有「AI 回复」都是你自己写下、并用思考秒数包装的答案；" +
            "思考时长仅在你主动点「开始作答」后才开始计时。" +
            "DeepSeek 模式下秒数表示这次请求等待 AI 回复的用时，不代表真实思考过程。\n" +
            "3. 它只负责逼你自己想清楚，不保证答案正确。" +
            "涉及医疗、法律、投资、安全等严肃事项时，请勿把这里的「思考」当作专业意见，" +
            "并自行核实或咨询专业人士。\n" +
            "4. 本应用与 OpenAI、DeepSeek、Anthropic 等任何公司或产品均无关联，" +
            "「深度思考」字样只是对 AI 产品的戏仿。\n" +
            "5. 「联网服务提供方」里的第三方接入（含 AnySearch）都只是可选项，与 AnySearch 无任何关联或合作，" +
            "也不是推荐或引流——只是因为它好用才顺手接进来，是否使用由你决定。\n" +
            "6. 对话与任务只保存在本机；卸载应用或「清空会话」会一并删除，" +
            "请自行用「导出记录」备份重要内容。\n" +
            "7. 本软件按 MIT 许可「按原样」提供，不附带任何明示或暗示的担保，" +
            "作者不对因使用本软件造成的任何后果承担责任。" +
            "如不同意以上条款，请停止使用并卸载。"

        private const val DESC_SELF = "嘿 bro 我突然发现大脑可以用来思考"
        private const val DESC_PUBLIC = "嘿 bro 我发现这玩意比大脑反应快多了"

        private const val REQUEST_EXPORT = 1001
        private const val REQUEST_PICK_BACKGROUND = 1002
        private const val REQUEST_PICK_IMAGES = 1003
        private const val REQUEST_PICK_FILES = 1004
        private const val STATE_PENDING_IMAGES = "pending_images"
        private const val STATE_PENDING_FILES = "pending_files"

        /** 一次提问最多带几张图 / 几个文件 */
        private const val MAX_IMAGES = 4
        private const val MAX_FILES = 4
        private const val STATE_PAGE = "page"
        private const val STATE_DRAFT = "draft"
    }
}
