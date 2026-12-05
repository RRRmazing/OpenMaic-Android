# OpenMAIC Android

基于 Kotlin、Jetpack Compose 和 ViewModel / Repository 的 Android 学习客户端，配合工作区内的 OpenMAIC 后端使用。

- [功能盘点与六期移植计划](docs/OPENMAIC_ANDROID_ROADMAP.md)
- [第 1–3 期验收指引和复核记录](docs/ANDROID_VERIFICATION.md)
- [Android 开发交接与第 4–6 期入口](docs/ANDROID_HANDOFF.md)

## 运行

从 Git 克隆项目后，可运行 `git submodule update --init` 获取联调使用的 OpenMAIC 后端源码。

1. 用 Android Studio 打开本目录。选择 JDK 17 或更高版本，安装 Android SDK 36。应用最低支持 Android 8.0（API 26）。
2. 运行 `gradlew.bat :app:assembleDebug`。生成的 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。
3. 打开应用，点击「5 分钟学会用 OpenMAIC」体验随安装包提供的中文入门课。
4. 使用服务端功能时，按 [OpenMAIC 本地部署说明](OpenMAIC/README-zh.md#-快速开始) 配置 PostgreSQL 和模型。调试包上的 Android 模拟器可用 `http://10.0.2.2:3000` 连接宿主机。真机可以使用可访问的 HTTPS 地址，也可以用调试包连接局域网内的私有 IPv4 开发地址。正式包要求 HTTPS。
5. 在「设置」填写服务根地址和可选访问码，点击「连接」。本地 HTTP 测试服务可使用 `COOKIE_SECURE=0`。HTTPS 部署沿用服务端的 Secure Cookie 配置，模型密钥留在服务端。确定性联调可按 [第 1–3 期验收指引](docs/ANDROID_VERIFICATION.md) 启动测试模型。

课堂里的语音识别和没有现成音频时的朗读使用系统语音服务。附带音频的官方入门课可以离线播放。服务暂不可达时可尝试打开已缓存的同一访客课程，在线媒体资源需要原服务可达。服务拒绝访问后，重新验证前会隐藏受影响的缓存。

## 工程结构

| 位置 | 职责 |
|---|---|
| `ClassroomViewModel.kt` | 生成任务、课程和课堂会话状态 |
| `CourseRepository.kt` | 通过 OkHttp 访问 OpenMAIC HTTP/SSE，管理会话 Cookie、课程缓存与学习状态 |
| `MainActivity.kt`、`ClassroomScreen.kt` | Compose 首页、生成与课堂交互 |
| `SceneContent.kt`、`Narration.kt` | 课件、隔离的 HTML 互动、动作和讲解音频 |
| `OpenMAIC/` | 课程数据、接口、前端样式与服务实现的上游源码 |

内置课程、角色头像和标志图来自工作区的 [OpenMAIC 原项目](OpenMAIC/README-zh.md)，授权文本随应用资源提供。Android 界面基于上游的紫色强调、浅灰/深色背景、圆角卡片和课堂分区设计重新排布。
