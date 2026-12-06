# OpenMAIC 功能盘点与 Android 移植计划

## 调研基线

以工作区的 OpenMAIC 提交 `e205e05e` 为准。中文 README 记录了 v1.5.0 工作台的开关和 v1.2.0 后的服务端优先架构。经典首页和工作台是两种入口，底层沿用同一套课程、生成任务和课堂数据。Android 优先实现完整的学习流程，并在后续补齐工作台的创作与服务管理能力。功能开关、供应商和后端部署决定可用的能力。［[README-zh](../../OpenMaic/README-zh.md)］［[应用入口](../../OpenMaic/app/page.tsx)］［[移动端验证记录](../../OpenMaic/docs/mobile-ui/2026-11-17-implementation/README.md)］

## 功能与服务清单

| 功能和服务 | OpenMAIC 源码依据 | Android 目标 |
|---|---|---|
| 经典首页、主题提示、入门课、课程库、文件夹、最近课程 | [经典首页](../../OpenMaic/app/classic-home.tsx)、[课程接口](../../OpenMaic/app/api/stages)、[文件夹](../../OpenMaic/app/api/folders)、[入门课](../../OpenMaic/public/guide-course) | 1 · 首页、课程卡片、启用服务、同步及管理；4 · 文件夹、搜索和工作台内课程标签 |
| 访问码、匿名访客和数据归属、宿主身份接入 | [访问码接口](../../OpenMaic/app/api/access-code)、[所有者解析](../../OpenMaic/lib/server/identity)、[持久化](../../OpenMaic/lib/persistence) | 1 · 接入支持访问码或匿名身份的部署；6 · 宿主身份与浏览器授权回跳 |
| 上传 PDF、Office、文本、图片、音视频等资料；解析名额和提取状态 | [上传](../../OpenMaic/app/api/materials/route.ts)、[格式能力](../../OpenMaic/app/api/generate-classroom/capabilities/route.ts)、[解析](../../OpenMaic/app/api/parse-pdf)、[转录](../../OpenMaic/app/api/transcription) | 1 · Android 文件选择器、生成时附件、服务端分析；5 · 服务端知识库中的复用、移动、提取详情 |
| 服务端生成、自动/手动审核大纲、继续生成、失败重试、逐页查看 | [任务接口](../../OpenMaic/app/api/generation-runs)、[任务状态](../../OpenMaic/lib/server/generation/run/types.ts)、[任务客户端](../../OpenMaic/lib/generation-run-client)、[生成 SDK](../../OpenMaic/packages/@openmaic/generation) | 1 · 主题和资料生成、互动选项、标题审核、进度、失败恢复、读取已生成页面；4 · 完整大纲编辑 |
| AI 老师和同学、生成角色、课堂逐页播放、翻页、快进、聚光灯、激光笔、字幕、语音 | [场景模型](../../OpenMaic/packages/@openmaic/dsl/src/stage.ts)、[动作模型](../../OpenMaic/packages/@openmaic/dsl/src/action.ts)、[回放引擎](../../OpenMaic/lib/playback)、[渲染器](../../OpenMaic/packages/@openmaic/renderer) | 2 · Compose 课堂外壳、课件、目录、播放、重置、语速和静音、结课及本机进度；6 · 课件媒体下载包和更多个性化语音设置 |
| 单选、多选、简答、参考答案、AI 评分、课程完成页 | [测验运行时](../../OpenMaic/lib/quiz)、[AI 评分](../../OpenMaic/app/api/quiz-grade/route.ts)、[结课规则](../../OpenMaic/lib/classroom/course-end.ts) | 2 · 本机交互、答题草稿和结果、AI 简答评阅、复习 |
| HTML 模拟、游戏、思维导图、3D 与编程演示，AI 控件讲解 | [HTML 场景协议](../../OpenMaic/packages/@openmaic/dsl/src/interactive.ts)、[互动宿主](../../OpenMaic/components/scene-renderers/InteractiveIframeHost.tsx)、[交互素材](../../OpenMaic/assets/interactive_mode) | 2 · 安全内嵌自包含 HTML 与控件事件；5 · 需额外运行时、在线编程或外部资源的场景与深度控件状态 |
| 实时问答、圆桌讨论、主动发言、被点名、共享白板 | [讨论流](../../OpenMaic/app/api/chat/pi/route.ts)、[Pi 多智能体](../../OpenMaic/lib/chat/pi)、[白板运行时](../../OpenMaic/lib/whiteboard/runtime)、[消息结构](../../OpenMaic/lib/types/chat.ts) | 3 · 课程上下文、流式对话、停止、轮次、共享白板和语音输入；5 · 源元素引用、互动状态证据和沙箱产物联动 |
| 笔记、沉浸、手机/平板布局、本地状态、暗色模式和多语言 | [移动课堂记录](../../OpenMaic/docs/mobile-ui/2026-11-17-implementation/README.md)、[课堂组件](../../OpenMaic/components)、[设置](../../OpenMaic/lib/store/settings.ts) | 2–3 · 进度、笔记、讨论记录、横竖屏、沉浸、深色；6 · Android 字符串资源国际化和跨端同步 |
| AI 工作台、持续会话、技能、按页编辑、版本和课程级撤销、共享发布 | [工作台](../../OpenMaic/app/workbench)、[会话接口](../../OpenMaic/app/api/agent/sessions)、[编辑逻辑](../../OpenMaic/lib/edit)、[发布接口](../../OpenMaic/app/api/stages) | 4 · 原生工作台、编辑和历史恢复、发布/共享；5 · 可复用技能、材料引用 |
| 知识库、资料文件夹、原件、@ 引用、课间复用 | [知识库接口](../../OpenMaic/app/api/materials/library)、[原件接口](../../OpenMaic/app/api/materials)、[工作台引用](../../OpenMaic/lib/workbench) | 5 · 原生知识库和编辑器资料选择 |
| PBL v2/v3、里程碑、导师、评价与报告、沙箱、文件和项目预览 | [PBL v3](../../OpenMaic/app/api/pbl/v3)、[沙箱 API](../../OpenMaic/app/api/sandbox)、[工作区](../../OpenMaic/app/project-workspace)、[PBL 样例](../../OpenMaic/examples/pbl) | 2 · 课程内项目介绍；5 · 任务、导师、成果、预览和受控的工作区 |
| PPTX、离线 HTML、课堂 ZIP 导入导出、MP4、讲稿 | [导出实现](../../OpenMaic/lib/export)、[渲染服务](../../OpenMaic/render-service)、[视频接口](../../OpenMaic/app/api/export-video)、[导入 SDK](../../OpenMaic/packages/@openmaic/importer) | 6 · 走 SAF 和系统分享，复用服务或适配离线导入导出 |
| LLM 路由、模型槽位、工具调用、图片/视频、TTS/ASR、音色克隆、文档 OCR、网络搜索和抓取 | [模型配置](../../OpenMaic/openmaic.example.yml)、[配置接口](../../OpenMaic/app/api/model-config)、[生成 API](../../OpenMaic/app/api/generate)、[配置文档](../../OpenMaic/packages/docs/content/docs) | 1–3 · 使用已配置的生成、讨论、评分和媒体服务；6 · 暴露支持的服务能力、切换与语音偏好 |
| 跨应用生成技能、编程 SDK、部署、浏览器迁移、键盘和编辑器扩展 | [技能](../../OpenMaic/skills)、[SDK](../../OpenMaic/packages/@openmaic)、[部署说明](../../OpenMaic/README-zh.md)、[旧版导入](../../OpenMaic/lib/legacy-browser-import) | Android 接收共享链接和文件。浏览器 IndexedDB 迁移、Web 扩展、网页键盘快捷键、网页架构和安装运维继续由服务端或 Web 端负责 |

Android 复用现有 OpenMAIC 服务完成模型调度、资料分析、多智能体、存储和媒体生成。文件选择、播放控制、离线入门、学习进度、笔记、题目界面和系统分享使用 Android 机制。互动课件的 HTML 使用隔离容器，学习和管理界面由 Compose 构建。

## 六期实施与验收

工作量使用相对点数，按开发、接口联调和验证合计。难度 1–5 按状态复杂度、服务依赖和端侧适配估算。前半和后半各 **25 点**，每半各有一项难度 4、两项难度 5。

| 期 | 交付与验收 | 点数 | 难度 |
|---|---|---:|---:|
| **1 · 连接、生成与课程库** | 连接 OpenMAIC 和验证访问码；选择资料；提交主题和互动选项；审核标题、观察进度、恢复任务、丢弃未建课任务；课程同步、打开、重命名和删除。检查有无访问码、处理中重启、暂停重试和网络失败。 | 7 | 4 |
| **2 · 课堂播放器与测验** | 渲染上游课件、语音和视觉动作；互动 HTML 和控件动作；目录、进度和结课；单选、多选、简答和持久化成绩；窄屏、横屏和沉浸模式。检查逐页、回看、播放和同一份试卷重复进入。 | 9 | 5 |
| **3 · 多智能体与随堂工具** | 流式问答和讨论、讲课触发讨论、点名选项、停止与对话复看；白板投影和图示、语音输入、回复朗读、笔记、深色。检查实时断流、消息分片、不同课程状态和系统语音降级。 | 9 | 5 |
| **4 · 课程工作台与编辑** | 工作台持久会话、手工编辑幻灯片和测验、AI 按页修改、完整大纲编辑、撤销和发布，支持课程文件夹。检查会话恢复、并发编辑、版本冲突、撤销和发布边界。 | 9 | 5 |
| **5 · 知识库与动手项目** | 知识库、资料引用和技能；PBL v2/v3 导师、任务、评价和报告；后端沙箱、受控预览、外部资源型交互与互动状态证据。检查项目继续、权限、资料归档和可访问性。 | 9 | 5 |
| **6 · 导出、服务管理与交付** | PPTX/HTML/ZIP/MP4 等及 ZIP 迁移；模型与媒体能力设置、更多语音、宿主身份、国际化和跨端同步；课程媒体完整离线下载。检查导出保真度、服务降级、升级和发布包。 | 7 | 4 |

前三期的独立验收入口是官方内置入门课和可配置的兼容后端。后半阶段可使用相同的课程、生成运行和身份协议，扩展原有功能入口。课程作业规程允许从零开发 Kotlin/Compose，并对 Repository 分层有明确加分说明。
