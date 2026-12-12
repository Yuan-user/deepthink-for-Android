# deepthink · Android 版

一个「假装是 AI 对话软件」的安卓应用，移植自
[Jia-HuaWu/deepthink](https://github.com/Jia-HuaWu/deepthink)（Windows 桌面版，MIT 许可）。

**它不替你思考 —— AI 的答案就是你自己写下的答案。**

提问后它不会回答你，而是把这个问题变成一个任务：去「任务」页点「开始作答」，
自己把答案写出来（全程计时），点「发送」结束计时。然后你的答案才会以这样的格式
回到「询问」页：

```
已深度思考12.4秒：
<你自己写下的回答>
```

## 三种思考方式

点顶栏的胶囊按钮（或「⋯」菜单 →「思考方式」）可以切换：

| 方式 | 说明 |
| --- | --- |
| **deepthink**（默认） | 嘿 bro 我突然发现大脑可以用来思考 —— 自己作答并计时，上面那套流程 |
| **DeepSeek** | 嘿 bro 我发现这玩意比大脑反应快多了 —— 填自己的 API Key，调 DeepSeek 真回答 |
| **公益版** | 不联网、不调 API，用预设话术应付提问。纯演示，回复会标注「公益版」 |

DeepSeek 模式的面板（样式对齐 dsh go 的模型选择）：

- **模型**：V4.1 Flash（`deepseek-flash`） / V4 Pro（`deepseek-v4-pro`）
- **思考深度**：不思考 / 低 / 高 / 最高 —— 对应 `thinking.disabled` 与 `reasoning_effort` 的 low/high/max
- **API Key**：只存本机（SharedPreferences），可「测试连接」
- **账户余额**：查 `GET /user/balance`，显示 ¥余额、是否可用、赠送余额

> 「必须先完成任务才能提问」只约束 deepthink 模式；DeepSeek 和公益版直接回答，不生成任务。
> API Key 不会进仓库，请自己去 DeepSeek 开放平台申请。

## 截图对应关系

| 桌面版 | 安卓版 |
| --- | --- |
| 左侧边栏切换「询问 / 任务」 | 底部切换栏「💬 询问 / 🧠 任务」（任务带未完成数量） |
| 询问页 + 顶部提示条「我还不能回答你…」 | 同样有提示条，右侧「去作答 →」按钮 |
| 任务页：任务卡片 + 作答框 + 计时器 | 同样，按钮改为「放弃计时 / 开始作答 / 发送」 |
| Esc 放弃计时 | 接外接键盘时作答框里按 Esc |
| 导出记录 / 清空会话 | 右上角「⋯」菜单（另有「思考方式」入口） |

## 功能（与桌面版一致）

- **必须先作答**：提问只会生成任务，绝不会凭空产生回答。有未完成任务时提问框被锁住。
- **真实计时**：点「开始作答」才开始计时，点「发送」结束。提问后先发呆再点开始，秒数只从点击那一刻算起。
- **不自动跳转**：提出问题是留在「询问」界面，什么时候去作答由你决定。
- **排队处理**：可以连续提多个问题，一次只处理最前面的任务。
- **随时放弃**：计时中「放弃计时」不会生成任何回答。
- **自动保存**：会话与任务存在应用私有目录 `files/session.json`，关掉再打开还在。
- **导出记录**：一键导出 Markdown 对话记录。
- **自定义提示**：菜单 →「修改提示语」，可以换掉那句「我还不能回答你…」。

DeepSeek / 公益版额外的小改进（安卓独有）：

- 切走应用 / 锁屏时计时**继续按真实时间走**，正在写的内容会保留。
- 计时中按「返回」退回会话页，不会丢计时；应用被杀掉后计时作废，任务回到「待作答」。
- 计时每 50ms 检查一次、数字真变了才刷新，秒数是 0.1、0.2、0.3 平滑递增。
- AI 回复逐字显示（打字机效果），末尾带光标。

## 秒数格式（与桌面版逐条一致）

- 不足 60 秒保留一位小数：`7.3 秒`；整数秒不留小数点：`12 秒`
- 超过 60 秒：`1分05秒`
- 计时用单调时钟（`elapsedRealtime`），不受系统时间调整影响

## 项目结构

```
app/src/main/java/com/deepthink/android/
├── Core.kt            会话状态机、计时、格式拼装、持久化（不依赖界面）
├── AppSettings.kt     思考方式 / 模型 / 思考深度 / API Key 的本机设置
├── DeepSeekClient.kt  DeepSeek API 客户端（对话 + 余额查询，HttpURLConnection）
├── PublicMode.kt      公益版的预设话术
├── MainActivity.kt    界面：会话页 + 任务页 + 底部切换栏 + 思考方式面板
app/src/test/java/
├── com/deepthink/android/CoreTest.kt   21 项逻辑测试（移植自桌面版）
└── org/json/JSONStub.kt                测试用的极简 org.json 实现
```

## 构建

需要 JDK 17 + Android SDK（platform 35、build-tools 35.0.0），`minSdk 24`：

```bash
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64
gradle assembleDebug        # 产物：app/build/outputs/apk/debug/app-debug.apk
gradle testDebugUnitTest    # 21 项逻辑测试
```

> 在 arm64 手机上直接构建时，AAPT2 只有 x86_64 版，需要
> `qemu-user-static` 把 aapt2 包一层，并用 `-Pandroid.aapt2FromMavenOverride=包装脚本` 指定。
> 正常电脑（x86_64）直接用 Android Studio 打开即可。

## 免责声明

首次启动会弹一次，之后可在「⋯」菜单 →「关于」→「免责声明」查看。要点：

1. deepthink 模式**不含任何 AI、大模型或联网服务**；只有主动切到 DeepSeek 并填入自己的 Key 才会联网
2. deepthink 模式的「AI 回复」都是你自己写的，秒数是真实计时；
   DeepSeek 模式的秒数表示等待 AI 回复的用时，不代表真实思考
3. 不保证答案正确，医疗 / 法律 / 投资等严肃事项请咨询专业人士
4. 与 OpenAI、DeepSeek、Anthropic 等公司无关联，「深度思考」是对 AI 产品的戏仿
5. 数据只保存在本机；卸载或「清空会话」会删除，请自行导出备份
6. MIT 许可，「按原样」提供，作者不承担使用后果

## 与原版的关系

- 规则与文案逐条对照桌面版 `core.py` / `ui.py`：`submit_question` 只产生「问题 + 任务 + 提示」，
  `submit_answer` 是唯一能产生回复的方法，任何界面入口都绕不过去。
- 配色沿用桌面版：底色 `#0B0D12`、卡片 `#141924`、强调紫 `#7C6CFF`、成功绿 `#4ADE80`、警示黄 `#FBBF24`。
- 应用图标沿用桌面版 `assets/deepthink.png` 的小兔子。
- 版本号历史：1.0.0 首版 → 1.1.0 计时平滑 → 1.2.0 思考方式与余额 →
  1.3.0 V4 模型 / 公益版 / 入口按钮 → 1.3.1 修复 AI 模式仍生成任务 + 打字机动画

## 许可证

MIT，与上游一致。
