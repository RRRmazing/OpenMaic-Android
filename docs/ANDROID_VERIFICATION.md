# OpenMAIC Android 第 1–3 期验收

首次验收为 2026-12-02，第三方复核为 2026-12-03。个人范围依据 [六期移植计划](OPENMAIC_ANDROID_ROADMAP.md) 的前半阶段，共 25 点。课程要求 PDF 将 OpenMAIC Android 列为独立选题，允许使用 Kotlin 和 Jetpack Compose，并单列 Repository 加分项。课程提交另需报告 PDF、运行录屏、APK 和源码包，报告应按 Word 模板写明各成员分工、开源组件用途及 AI 辅助范围。

第 1–3 期的生成与课程库、课堂播放与测验、多智能体讨论主流程已通过模拟器复核。在线复核连接工作区的 OpenMAIC 实例，使用确定性模型输出，保留后端生成、评分、讨论和存储流程。

## 第三方审查问题与修复

| 阶段 | 审查发现 | 已做调整 |
|---|---|---|
| 1 | 任意明文 HTTP 地址都可以收取访问码、会话 Cookie 和上传文件。刷新遇到权限拒绝时，旧任务仍可能出现。启动时课程库和上次任务并发恢复，首次匿名会话可能错配。 | 正式包使用 HTTPS。调试包仅允许本机或私有 IPv4 的 HTTP。先同步库，再恢复当前身份能读取的任务。按匿名访客保存课程缓存，授权失败清理显示状态，受影响课程在重新验证前停止使用缓存。 |
| 1 | 连接和生成操作的错误提示可能被对话框覆盖。联调时，服务端关闭闲置连接后，下一次请求可能失败。 | 在设置和任务对话框中持续显示对应错误。本地 HTTP 测试逐次建立连接。读取请求可恢复断开的连接，上传和写入请求体标记为仅发送一次。 |
| 1 | 文件批量选择超过服务端五份上限时会先上传全部资料，某一文件失败也会跳过后续文件。 | 提前限制数量，分别处理上传失败，保留成功附件并汇总反馈。 |
| 2 | 简答题标签误写为单选。旧提交判断同时接受文本和列表，切页或旋转还会取消正在进行的评分。 | 按题型检验答案，评分交由 ViewModel，答卷和结果随场景保存，结课卡随评分更新。无法自动评分时显示待自评。 |
| 2 | 互动页与静态课件复用 WebView 时可能残留状态。媒体地址在展示层和音频加载层的约束不一致。 | 按课程、服务和场景隔离 WebView，加固课件 CSP，互动只运行隔离的内嵌内容。音频和课件媒体使用同源资源路径。 |
| 3 | 停止讨论后界面恢复，底层阻塞读取仍可能占用连接。白板漏处理服务端代码行编辑，切换服务可能携带内置课程的旧讨论上下文。 | 停止时同步取消网络请求，按事件边界读取并限制大小。同步白板代码行编辑，保留用户手动关闭白板的选择。内置课程讨论历史按服务存放。 |
| 3 | 课堂讲解和回复朗读可能争用同一语音引擎，退到后台后仍可能继续。 | 串行播放讲解和回复，退到后台停止朗读。无系统语音时保留字幕。 |

## 环境与方法

- 工作区 OpenMaic 提交 `e205e05e`，Next.js 16.3.3，独立 PostgreSQL 17.11 测试库。OpenMAIC 的路由、生成流水线、Pi 导演和数据库均按本地源码运行。
- 首测使用 Android Studio JBR，复核使用 JDK 21。Gradle 为 9.5.0，编译 SDK 为 36，Pixel 9 Pro 模拟器系统镜像为 API 37.1。
- 在线联调使用只监听回环地址的确定性 OpenAI Chat Completions 测试供应商，输入输出可复现。真实商业模型的质量、响应速度、费用和各厂商媒体服务不在这次验证证据中。
- 通过 ADB 安装 APK，以应用正常入口操作。截图来自模拟器界面。

## 复现入口

`tools/verification/model_fixture.py` 提供测试模型，`tools/verification/server_smoke.py` 直接检查真实后端接口。 `tools/verification/android_smoke.py` 通过 ADB 检查 Android 界面。

| 入口 | 命令 |
|---|---|
| 构建及静态检查 | `gradlew.bat :app:assembleDebug :app:lintDebug :app:assembleRelease` |
| 启动确定性模型 | `python tools/verification/model_fixture.py` |
| 真实后端接口测试 | `python tools/verification/server_smoke.py --base http://127.0.0.1:3300 --model-fixture http://127.0.0.1:8766` |
| 内置课程 Android 验收 | `python tools/verification/android_smoke.py --serial emulator-5554 offline` |
| Android 联调 | `python tools/verification/android_smoke.py --serial emulator-5554 --server http://10.0.2.2:3300 --model-fixture http://127.0.0.1:8766 online` |
| 课堂控制验收 | `python tools/verification/android_smoke.py --serial emulator-5554 controls` |

ADB 程序和 ADB 服务端口可用 `--adb`、`--adb-port` 指定，OpenMAIC 地址用 `--server` 指定。联调请选专用模拟器和测试数据库，脚本会创建、重命名和删除测试课程。课堂控制用例放在在线用例之后，沿用已配置的服务。

1. 在 `OpenMaic-Android` 目录启动测试模型。进入同级的 `OpenMaic` 后安装上游依赖并启动专用 PostgreSQL。可以使用上游的 `pnpm install` 和 `pnpm db:up`，也可以使用本机独立数据库。
2. 把下列 YAML 保存为测试配置，用 `OPENMAIC_CONFIG` 指向它。在同一个服务进程配置 `DATABASE_URL` 和 `ALLOW_LOCAL_NETWORKS=true`。运行在线脚本时设置测试用 `ACCESS_CODE=openmaic-local-verification-2026`，本地 HTTP 测试可设置 `COOKIE_SECURE=0`。手动验证无访问码连接时，从测试进程移除 `ACCESS_CODE` 后重启服务，并在设置中留空。部署参数见 [OpenMAIC 配置文档](../../OpenMaic/packages/docs/content/docs/configuration.mdx)。
3. 在 `OpenMaic` 运行 `pnpm dev --hostname 127.0.0.1 --port 3300`。宿主机先检查 `http://127.0.0.1:3300/api/health`。安装调试包后，模拟器使用 `http://10.0.2.2:3300`。

通过 USB 调试或专用模拟器复核时，也可以运行 `adb -s emulator-5554 reverse tcp:3300 tcp:3300` 后在应用中填写 `http://127.0.0.1:3300`。运行在线脚本时，`--server` 使用同一地址。

```yaml
providers:
  openai:
    preset: openai
    baseUrl: http://127.0.0.1:8766/v1
    apiKey: synthetic-openmaic-fixture-key
    models: [gpt-4o-mini]
slots:
  llm: openai:gpt-4o-mini
```

## 现场验收顺序

完整的逐页操作、所有按钮及条件入口、预期结果和交接勾选表见 [现场验收](现场验收.md)。以下四步用于概览演示流程。

1. 打开调试包，从首页进入「5 分钟学会用 OpenMAIC」。在第 1 页播放并暂停讲解，在目录打开「上课怎么上」，点击课件里的「1x」，确认只改变该互动控件。写一条笔记，横屏查看双栏，再打开最后的「三道小题」。完成测验后返回课程库，重新打开同一课程核对保存的页码、成绩和笔记。
2. 启动测试后端。在「设置」填地址，先用错误访问码确认提示，再用正确访问码连接。选择一份短文本，输入「光合作用」，开启「确认大纲」和「互动实验」。等待大纲后改第一场景标题，确认生成并从课程库打开。需要验证故障恢复时使用在线脚本，脚本在测试模型中注入一次大纲失败。
3. 在生成的课上打开「讨论」，输入 `Please draw a board note` 并发送。确认老师回复、白板和点名选项出现，再到「理解检查」完成单选、多选及简答。确定性模型的简答得分为 8/10。用课程库的「管理」重命名并删除这门测试课。
4. 重新打开内置入门课并发起圆桌讨论，观察两名角色回复。随后发送 `Stop this stream`，在等待中点击「停止」，检查发送按钮恢复且延迟回复没有出现。有系统语音识别服务的设备可点「语音」，检查识别文本是否填入草稿。

## 构建与静态检查

`assembleDebug`、`lintDebug` 与 `assembleRelease` 通过。Lint 错误为 0，保留两条 SDK 版本提示。调试包的最低 API 为 26，实际安装在 API 37.1 模拟器。已检查两个 APK 的最终 Manifest，正式包关闭明文流量且本次产物未签名。内置中文课程 JSON 与上游文件的 SHA-256 一致。

## 内置课程

| 核验项 | 观察结果 |
|---|---|
| 首页、课程卡片、幻灯片 | 从首页进入官方 7 场景课程。幻灯片内的中文文本、原图和布局均正常显示。 |
| 讲解 | 加载内置讲解，播放后可暂停，字幕、静音开关和 1.5× 选项可用。 |
| 互动课件 | 点击课件内部的 1x 按钮，界面更新为 1.5x，互动计数从 0/7 变为 1/7，并显示相应说明。 |
| 目录、笔记、讨论草稿 | 能通过目录跳到互动和测验。切换课堂分区后讨论草稿保留。横屏显示课堂与笔记双栏，可进入和退出沉浸。 |
| 测验及结课 | 官方三道题提交两道正确、一道人为答错的答案后，分项为 10、10、0，总分 20/30。最终 APK 在模拟器断开测试后端后仍显示结课成绩。强制退出并重开后，课程页码、已评测验和笔记恢复。 |

验收截图见 [首页](verification/01-home.png)、[幻灯片](verification/02-slide.png)、[讲解](verification/03-narration.png)、[互动控件](verification/05-interactive-changed.png)、[横屏笔记](verification/06-landscape.png)、[测验结果](verification/07-quiz.png) 和 [结课](verification/08-completed.png)。

## 真实后端接口

真实 OpenMAIC 已通过访问码、匿名所有者隔离、资料上传与提取、任务暂停重试、大纲标题修改、课件读取、简答评分、Pi 流式文本与白板动作、点名选项、重命名和删除。测试模型先对大纲请求返回故障，恢复模型后通过原有任务的 retry 接口重试，并完成生成。

## Android 直连真实后端

| 核验项 | 观察结果 |
|---|---|
| 连接与资料 | 调试包拒绝远程明文 HTTP 服务地址。错误访问码收到 HTTP 401，正确访问码连接成功。通过 Android 文件选择器上传 51 字节文本，真实后端返回 HTTP 201 并提取正文。 |
| 失败恢复和后台任务 | 注入大纲请求故障后显示「生成已暂停」；在应用中重试，恢复为「等待确认大纲」。强制退出再打开，已认证的课程库仍能读取同一任务。 |
| 确认大纲、课件、互动 | 修改第一场景标题并确认，生成三类场景。打开后能看到新标题和幻灯片；互动页点击「增加光照」后显示「强光」。 |
| 课堂讨论和白板 | Android 向 Pi 发送当前课堂信息，收到生成角色的流式回答、绘字动作和点名选项。白板显示「光能 → 化学能」。 |
| 多题型和课程管理 | 空多选时点击提交，评分保持未启动。选齐后，故意延迟简答评分 14 秒并切到目录，再回测验仍得到 28/30，其中简答 8/10。应用中重命名并删除测试课程，后端均返回 HTTP 200。 |

验收截图见 [暂停](verification/09a-paused.png)、[审核大纲](verification/09-outline.png)、[生成的课件](verification/10-generated.png)、[生成的互动](verification/10b-generated-widget.png)、[白板](verification/11-whiteboard.png)、[讨论](verification/12-discussion.png) 和 [本轮切页评分复核](verification/16-audit-mixed-quiz.png)。

深色设置在应用进程重启后仍生效。对官方入门课发起圆桌讨论，两名不同角色的答复均出现在会话中。对延迟回复点击「停止」后，发送按钮恢复可用，后端流式请求在模型的预设延迟结束前关闭，等待 15 秒也未出现该轮回复。参考 [深色设置](verification/14-dark-settings.png) 和 [圆桌讨论](verification/15-roundtable.png)。

真机麦克风、第三方商业模型、各厂商扩展文档解析及在线媒体仍待逐项实测。讲解从暂停点恢复时会从当前讲解段开头播放。涉及外部运行时的互动、完整项目工作区和导出的范围见 [六期移植计划](OPENMAIC_ANDROID_ROADMAP.md)。
