# OpenMAIC Android

Kotlin 和 Jetpack Compose 实现的 OpenMAIC 学习客户端，采用 ViewModel、Repository 和 OkHttp。Android 工程位于本目录，配套后端使用同级的 [OpenMaic](../OpenMaic/README-zh.md) 上游源码。

## 最新实现

第 4–6 期新增的课程编辑、工作台会话、学习同步、知识库、项目及导出功能见[扩展与验收](docs/ANDROID_EXTENSIONS.md)。

当前已完成六期计划的第 1–3 期，共 25 点，主流程于 2026-12-03 通过模拟器复核。

- 服务连接与课程库。支持服务地址和访问码、每次最多五份资料上传、主题生成、互动选项、大纲标题确认、进度查看、暂停重试和重启恢复，以及课程打开、重命名和删除。
- 课堂与测验。提供随包离线入门课、幻灯片、自包含 HTML 互动、讲解音频、字幕、语速、静音、目录、横屏双栏和沉浸模式。支持单选、多选、简答、本机答卷与成绩、结课和复习。
- 多智能体与随堂工具。支持流式问答、圆桌讨论、点名建议、回复取消、白板图文与代码更新、笔记、讨论记录、系统语音输入及朗读、深色模式。
- 审查修复覆盖访客缓存归属、权限失效处理、可取消网络请求、切页评分、白板事件兼容和互动沙箱。内置课复测为 20/30，在线混合测验为 28/30。在线复核使用真实后端和确定性测试模型。

## 我与队友的任务及 AI 分工

| 负责人 | 阶段 | 交付内容与当前状态 |
| --- | --- | --- |
| 我及当前 AI | 第 1–3 期，共 25 点 | 连接、生成和课程库，课堂播放器及测验，多智能体和随堂工具。已完成原生实现、代码复核、问题修复、模拟器验收和交接说明。 |
| 队友及队友 AI | 第 4–6 期，共 25 点 | 接手课程工作台与编辑、文件夹、知识库、PBL 和沙箱预览，以及导出、服务配置、身份接入、国际化、同步和媒体离线包。具体阶段验收沿用六期计划。 |
| 双方 | 联调与课程提交 | 合并后回归已有学习流程，补充真机与真实供应商验证，完成报告、运行录屏、签名 APK 和源码包，并在报告中说明各成员与 AI 的实际工作范围。 |

接手入口见 [开发交接](docs/ANDROID_HANDOFF.md)、[六期计划](docs/OPENMAIC_ANDROID_ROADMAP.md) 和 [验收记录](docs/ANDROID_VERIFICATION.md)。人工逐项操作使用 [现场验收清单](docs/现场验收.md)。第 4–6 期的已实现范围和限制见[扩展与验收](docs/ANDROID_EXTENSIONS.md)。真机语音、商业模型、扩展文档解析和在线媒体仍需对应环境实测。

## 运行

1. 在本地工作区运行 `git clone https://github.com/RRRmazing/OpenMaic-Android.git` 获取 Android 工程，再运行 `git clone https://github.com/THU-MAIC/OpenMAIC.git OpenMaic` 获取同级上游源码。两个目录各自使用独立 Git 仓库。
2. Android Studio 打开 `OpenMaic-Android`。使用 JDK 17 或更高版本与 SDK 36，最低支持 API 26。进入本目录运行 `gradlew.bat :app:assembleDebug :app:lintDebug`。
3. 调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。从首页进入「5 分钟学会用 OpenMAIC」可体验离线课。
4. 按同级上游部署说明配置 PostgreSQL 和服务端模型。在应用设置中连接服务。调试包允许本机或私有 IPv4 的 HTTP，例如模拟器使用 `http://10.0.2.2:3000`。正式包要求 HTTPS。
5. 测试模型和联调脚本保留在 `tools/verification`，运行方法见验收记录。测试会生成自己的临时输出。

内置课程、头像和标志来自 OpenMAIC，上游 MIT 授权文本保留在 `app/src/main/assets/openmaic-license.txt`。已缓存的在线课程仍需原服务提供在线媒体。正式包发布还需要签名配置。
