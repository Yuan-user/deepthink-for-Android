# 自己思考 · deepthink

> 一个"假装是 AI 对话软件"的 Windows 桌面程序。
> 它不替你思考 —— **AI 的答案就是你自己写下的答案。**

[![Python](https://img.shields.io/badge/Python-3.10%2B-3776AB?logo=python&logoColor=white)](https://www.python.org/)
[![Tkinter](https://img.shields.io/badge/GUI-tkinter-7C6CFF)](#)
[![Platform](https://img.shields.io/badge/Platform-Windows%2010%2F11-0078D4?logo=windows)](#)
[![Dependencies](https://img.shields.io/badge/dependencies-none-4ADE80)](#)
[![License](https://img.shields.io/badge/license-MIT-yellow)](#许可证)

你会看到一个熟悉的聊天输入框。提出问题后，它**不会回答你**，而是把这个问题变成
一个任务：你得切到「任务」界面，点「开始作答」，自己把答案写出来（全程计时），
点「发送」结束计时。然后你的答案才会以这样的格式回到「询问」界面：

```text
已深度思考XX秒：
<你自己写下的回答>
```

换言之：**这个软件的"AI 能力"就是你自己的思考能力。**

---

## 目录

- [界面截图](#界面截图)
- [它是怎么工作的](#它是怎么工作的)
- [快速开始](#快速开始)
- [界面说明](#界面说明)
- [设计要点](#设计要点)
- [项目结构](#项目结构)
- [开发与测试](#开发与测试)
- [打包成 exe](#打包成-exe)
- [常见问题](#常见问题)
- [许可证](#许可证)

## 界面截图

| 询问：提问后先完成任务 | 任务：自己作答并计时 |
| --- | --- |
| ![询问界面](docs/screenshots/02-chat-need-answer.png) | ![任务界面计时中](docs/screenshots/04-task-timing.png) |

| 任务：等待开始 | 询问：收到"深度思考"结果 |
| --- | --- |
| ![任务界面就绪](docs/screenshots/03-task-ready.png) | ![收到回答](docs/screenshots/05-chat-reply.png) |

## 它是怎么工作的

```text
询问界面                          任务界面
────────                          ────────
你：我们的产品为什么留不住新用户？
  ↓ 发送
提示：我还不能回答你，请先完成当前任务。   ─┐
  ↓ 点「去作答 →」（不会自动跳转）          │
                                  任务 #1：我们的产品为什么留不住新用户？
                                    ↓ 点「开始作答」→ 计时开始
                                  你的答案：因为新用户在前三分钟没看到价值……
                                    ↓ 点「发送」→ 计时结束
  ←──────────────────────────────────────────┘
已深度思考 12.4 秒：
因为新用户在前三分钟没看到价值……
```

## 快速开始

### 方式一：直接用打包好的 exe（推荐）

1. 下载 `自己思考.exe`（仓库的 `dist/`，或 Releases 里的附件）；
2. 双击运行。单文件、免安装、没有控制台窗口。

> 首次启动会稍慢（单文件包要先自解压），之后正常。
> 如果所在环境不允许往 `%TEMP%` 写文件，请改用文件夹版（见[常见问题](#常见问题)）。

### 方式二：从源码运行

需要 Python 3.10+（官方安装包自带 tkinter），**没有任何第三方依赖**。

```bat
git clone <你的仓库地址>
cd deepthink

:: 双击 deepthink.bat，或者：
python -m deepthink
```

> 只想改代码不想打包？直接 `python main.pyw` 也一样能跑。

## 界面说明

左侧边栏切换两个界面：

| 界面 | 作用 |
| --- | --- |
| 💬 询问 | 提问、查看历史回答。提出问题后只会收到"我还不能回答你，请先完成当前任务。" |
| 🧠 任务 | 显示待完成的思考任务，`开始作答` 开始计时，`发送` 结束计时并生成回答 |

侧边栏的「任务」上带角标，显示还有几个任务没完成。

## 功能

- **必须先作答**：提出问题只会生成一个任务，绝不会凭空产生回答。
  仍有未完成任务时，提问框会被锁成「先完成任务」。
- **真实计时**：点「开始作答」才开始计时，点「发送」结束。
  提问后先发呆 5 分钟再点开始，秒数只从点击那一刻算起。
- **不自动跳转**：提出问题是留在「询问」界面，什么时候去作答由你决定。
- **排队处理**：可以连续提多个问题，一次只处理最前面的任务。
- **随时放弃**：计时中按 `Esc` 放弃本次计时，不会生成任何回答。
- **自动保存**：会话与任务存在 `%APPDATA%\deepthink\session.json`，关掉再打开还在。
- **导出记录**：一键导出 Markdown 对话记录。
- **自定义图标**：`image/001.ico` / `image/001.jpg` 是应用图标源文件，
  重新生成资源即可换图标（见[设计要点](#设计要点)）。

快捷键：

| 按键 | 位置 | 作用 |
| --- | --- | --- |
| `Enter` | 提问框 | 发送问题 |
| `Ctrl+Enter` | 作答框 | 发送答案（结束计时） |
| `Esc` | 作答框 | 放弃本次计时 |

## 设计要点

- **规则只有一个来源**：`core.Session.submit_answer()` 是唯一能产生回复的方法，
  `submit_question()` 永远只产生"问题 + 任务 + 提示"。任何界面入口都绕不过去，
  所以"没作答就没有回答"这条规则不可能被 UI 漏洞破坏。
- **计时用 `time.monotonic()`**：不受系统时间调整影响；
  起点只在点击「开始作答」时记录，拖延时间不算"深度思考"。
- **秒数格式**：不足 60 秒保留一位小数（`7.3 秒`），整数秒不留小数点（`12 秒`），
  超过 60 秒显示 `1分05秒`。
- **零依赖**：只用标准库 tkinter；按钮、卡片、侧边栏都是自绘的 Flat 风格控件，
  不依赖 ttk 主题，避免不同 Windows 版本外观不一致。
- **图标生成**：`tools/make_icon.py` 把 `image/001.*` 处理成
  `assets/deepthink.ico`（16–256 七种尺寸，用于 exe 与窗口图标）和
  `assets/deepthink.png`（64×64 圆角，用于侧边栏 logo）。

## 项目结构

```text
deepthink/
├── deepthink/
│   ├── core.py            会话状态机、计时、格式拼装、持久化（不依赖 GUI）
│   ├── ui.py              tkinter 界面：侧边栏 + 询问 + 任务
│   ├── selftest.py        打包后的完整流程自检
│   ├── __main__.py        支持 python -m deepthink
│   └── __init__.py
├── tests/
│   └── test_core.py       21 项逻辑测试
├── tools/
│   ├── capture_app.py     跑完整流程并截图（GUI 冒烟验证）
│   ├── check_exe.py       验证打包后的 exe：窗口能开 + 流程正确
│   ├── debug_first_run.py 「发送」按钮四种操作顺序的回归测试
│   ├── make_icon.py       由 image/001.* 生成 assets/ 图标
│   └── build.py           一键打包
├── image/                 图标源文件（001.ico / 001.jpg）
├── assets/                生成好的图标资源
├── deepthink.spec         单文件版 PyInstaller 配置
├── deepthink-onedir.spec  文件夹版 PyInstaller 配置
├── main.pyw               双击启动入口
├── deepthink.bat          无控制台启动
└── build.bat              一键打包
```

## 开发与测试

```bat
:: 逻辑测试（21 项）
python -m unittest discover -s tests -v

:: GUI 冒烟：跑一遍完整流程并截图到 .scratch\shots\
python tools\capture_app.py

:: 回归：四种真实操作顺序下「发送」都要能按下去
python tools\debug_first_run.py

:: 验证打包结果（启动 exe + 打包后完整流程自检）
python tools\check_exe.py
```

## 打包成 exe

```bat
build.bat            :: 单文件版 dist\自己思考.exe
build.bat onedir     :: 文件夹版 dist\自己思考\自己思考.exe（启动更快，免解压）
build.bat all        :: 两个都打
```

或者手动：

```bat
python -m pip install pyinstaller
python tools\build.py onefile
python tools\build.py onedir
```

## 常见问题

**Q：为什么它总是"不回答我"？**
A：这是它的全部意义。去「任务」界面把答案写出来，你的答案才会成为它的答案。

**Q：秒数可以作弊吗？**
A：计时从点「开始作答」开始，只有点「发送」才结束，中间不能暂停；
没点开始作答直接发送会被拒绝。

**Q：记录存在哪？**
A：`%APPDATA%\deepthink\session.json`。用环境变量 `DEEPTHINK_HOME`
可以指定别的目录，例如 `set DEEPTHINK_HOME=D:\deepthink-data`。

**Q：单文件 exe 打不开 / 报"Failed to extract ..."？**
A：说明当前环境不允许往 `%TEMP%` 写文件（少数受限的机器或沙箱）。
改用文件夹版 `dist\自己思考\自己思考.exe`，它运行时不需解压。

**Q：想换图标？**
A：替换 `image/001.jpg` 与 `image/001.ico`，然后
`python tools/make_icon.py` 重新生成 `assets/`，再重新打包。

## 许可证

MIT
