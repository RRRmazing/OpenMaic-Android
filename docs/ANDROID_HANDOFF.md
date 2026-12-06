# OpenMAIC Android 开发交接

Android 学习端已完成六期计划的第 1–3 期，共 25 点。课程生成、课堂学习和讨论的主流程已于 2026-12-03 通过模拟器复核。接手从第 4 期的课程工作台与编辑继续，沿用现有的课程 ID、场景协议和访客会话。阶段清单和复测证据见 [六期路线图](OPENMAIC_ANDROID_ROADMAP.md) 与 [验收指引](ANDROID_VERIFICATION.md)。

## 已交付功能

| 阶段 | 可以从应用操作的功能 |
| --- | --- |
| 1 连接、生成、课程库 | 配置服务地址和可选访问码，通过系统文件选择器添加资料，每次最多五份。按主题生成课程，可选择互动实验和手动确认大纲。支持修改大纲中的场景标题、查看进度、重启后查回活动任务、重试暂停任务、取消尚未创建课程的任务，以及打开已生成内容。课程库支持刷新、打开、重命名和删除。 |
| 2 课堂、播放、测验 | 内置官方中文入门课，随包提供课件和讲解音频。可查看幻灯片和自包含 HTML 互动，使用目录、翻页、字幕、语速、静音、重置及结课页。支持单选、多选、简答、参考答案及本机答卷和成绩。手机竖屏可切换课堂分区，宽屏可显示双栏，并提供沉浸模式。课程内 PBL 场景提供项目介绍。 |
| 3 多智能体、随堂工具 | 支持流式问答、圆桌讨论、讲课触发讨论、点名及建议回复、停止回复和本机讨论记录。白板展示图文、表格、图表和代码，支持按服务端事件更新。提供系统语音输入、回复朗读、课堂笔记和深色模式。 |

## 安卓模块与后端服务

Android 工程在本地工作区的 `OpenMaic-Android/` 目录，并使用独立 Git 仓库，使用 Kotlin、Jetpack Compose、ViewModel 和 OkHttp。后端在同级的 `OpenMaic/` 目录，保留上游自己的 Git 仓库，本次联调基线为提交 `e205e05e`。Next.js 和 PostgreSQL 承担课程、生成任务和会话持久化，服务端配置模型、资料提取及媒体能力。Android 保存学习状态并负责交互和呈现，模型密钥由服务端管理。

| 入口 | 维护职责 |
| --- | --- |
| [MainActivity.kt](../app/src/main/java/org/openmaic/mobile/MainActivity.kt) | 首页、服务设置、生成和课程库入口。第 4 期的导航可从这里接入。 |
| [ClassroomViewModel.kt](../app/src/main/java/org/openmaic/mobile/ClassroomViewModel.kt) | 课程库同步、任务轮询、当前课堂、测验评分、讨论和白板状态。 |
| [CourseRepository.kt](../app/src/main/java/org/openmaic/mobile/CourseRepository.kt) | HTTP 与 SSE、访客 Cookie、缓存及本机学习数据。新增后端操作可复用这里的请求和会话处理。 |
| [Course.kt](../app/src/main/java/org/openmaic/mobile/Course.kt)、[ClassroomScreen.kt](../app/src/main/java/org/openmaic/mobile/ClassroomScreen.kt) | 课程和任务数据，以及课堂、笔记、测验和结课界面。 |
| [SceneContent.kt](../app/src/main/java/org/openmaic/mobile/SceneContent.kt)、[Narration.kt](../app/src/main/java/org/openmaic/mobile/Narration.kt) | 课件和白板渲染、隔离的互动课件、讲解音频与系统朗读。 |

- **连接、资料和生成**使用 `/api/access-code`、`/api/health`、`/api/materials` 和 `/api/generation-runs`。生成请求传主题和已上传的 `materialIds`。确认大纲传 `outlineRevision` 与 `commandId`，重试也有单独的 `commandId`。
- **课程、评分和讨论**使用 `/api/stages`、`/api/agents`、`/api/quiz-grade` 和 `/api/chat/pi`。单选、多选在端上判分，简答交给后端评分。Pi 返回流式文本、点名和课堂动作，白板还可通过 `/api/persistence/runtime` 读取服务端投影。

## 扩展时要保留的行为

- **会话和缓存。** 以规范化后的服务根地址保存 `anonymous_id` 和 `openmaic_access`。先同步课程库，再恢复该身份的活动任务。课程文件缓存按服务及匿名访客归属读取。网络故障可回退到同一访客的缓存，授权拒绝时应隐藏受影响数据，重新验证后再开放。后续工作台和文件夹请求沿用同一会话。
- **写操作和任务恢复。** 通过已有的确认、重试及取消接口操作原任务。上传和写入请求体按一次性发送处理。扩展编辑或发布时保留上游版本检查，并让冲突、失效访问码和网络错误在当前操作界面可见。
- **课程和测验。** 按服务、课程和场景区分本机学习数据的适用范围。评分放在 ViewModel 中，切页和旋转时继续，结课页读取最新结果。缺少可用评分服务时保留答案并显示待自评。编辑测验时须考虑修改题目或场景后，已保存的答卷对应的是哪个版本。
- **互动和媒体。** 自包含互动使用沙箱 iframe、内容安全策略和隔离的 WebView。媒体经同源资源路径加载。需外部运行时的互动和项目预览走后续的受控预览入口。内置入门课随 APK 提供，已缓存的在线课程仍依赖原服务提供在线媒体。
- **讨论和语音。** 停止讨论要取消底层 HTTP 调用，并忽略此前轮次的迟到事件。白板需要同时处理实时动作和服务端投影，并保留用户手动关闭的选择。语音识别及缺少音频时的朗读依赖 Android 系统服务。退到后台时停止朗读，恢复讲解从当前讲解段开头播放。

## 接手后优先做什么

1. **第 4 期从课程文件夹或一门现有课程的编辑入口开始。** 复用当前课程库和服务会话，查看 [课程文件夹接口](../../OpenMaic/app/api/folders)、[工作台会话接口](../../OpenMaic/app/api/agent/sessions)、[课程及发布接口](../../OpenMaic/app/api/stages)。先做一条保存和重开可验证的路径，再接完整大纲编辑、按页修改、撤销和发布。回归检查生成中的课程、编辑冲突和课程可见性。
2. **第 5 期扩展资料与项目。** 优先核对 [资料库](../../OpenMaic/app/api/materials/library)、[PBL v3](../../OpenMaic/app/api/pbl/v3) 和 [沙箱接口](../../OpenMaic/app/api/sandbox) 的权限、能力开关与预览约束，再接资料引用、导师、任务、评价和产物预览。
3. **第 6 期完成导出与交付。** 按路线图实现导入导出、服务与语音配置、宿主身份、国际化、跨端同步和课程媒体离线包。导出可先从 [上游导出实现](../../OpenMaic/lib/export) 和 [视频导出接口](../../OpenMaic/app/api/export-video) 查入口。

## 跑通与复测

1. 用 JDK 17 或更高版本和 SDK 36 构建。Windows 从工程根目录执行 `gradlew.bat :app:assembleDebug :app:lintDebug`，安装生成的调试包，从首页打开内置课验证离线课堂。复核使用 JDK 21，应用最低支持 API 26。
2. 联调时使用专用 OpenMAIC 实例和 PostgreSQL 测试库。宿主机的服务端口若为 `3300`，模拟器调试包可填写 `http://10.0.2.2:3300`。使用 ADB 反向转发时填写 `http://127.0.0.1:3300`。正式包要求 HTTPS。测试模型、访问码、ADB 参数及离线和在线脚本见 [验收指引](ANDROID_VERIFICATION.md)。
3. 提交新改动前复查离线入门课、原生成任务暂停与重试、重启恢复、切页评分及讨论停止。已验证的结果包括内置课 **20/30**、在线混合测验 **28/30**，以及圆桌双角色和回复取消。在线复核使用接入真实 OpenMAIC 后端的确定性测试模型。真机语音、商业模型、扩展文档解析及在线媒体仍需在对应设备和供应商环境中实测。
