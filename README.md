# 豆包图片下载助手（Android）

一个用于**批量下载豆包（doubao.com）单个会话内全部 AI 生成原图**的 Android App。解决网页版在手机上批量下载图片经常失败的问题：登录后自动拉取会话列表与消息，提取无水印原图，打包成 ZIP 保存到 `Download/DoubaoDownloader`。

> 本 App 使用豆包 Web 端未公开的内部接口，接口字段可能随官方版本变更而失效；请仅用于下载自己账号下生成的内容，遵守平台服务条款。

## 功能特性

- **内嵌 WebView 登录**：桌面 UA 打开豆包，支持短信验证码登录；登录流程走完后由用户点「确认登录完成」退出，避免过早关闭。
- **会话列表**：拉取最近会话，选择其一。
- **无水印原图**：解析消息中的 `content_block`，取 `image_ori_raw.url`（无水印原图），按会话内出现顺序编号。
- **完整 Cookie 鉴权**：API 请求发送登录后的完整 Cookie（含 `sessionid` 等），而非只发 `sessionid`。
- **后台稳定下载**：下载运行在**前台服务**中，配常驻通知 + WakeLock，切到后台/锁屏都不会被系统回收；通知栏实时显示进度，可随时取消。
- **ZIP 打包**：全部图片下载完成后打包为 ZIP，通过 MediaStore 写入公共下载目录，无需存储权限。
- **登录态持久化**：Cookie 经 `EncryptedSharedPreferences` 加密保存，下次打开免登录。

## 环境要求

- JDK 17
- Android SDK Platform 35（compileSdk / targetSdk 35），minSdk 26（Android 8.0）
- Android Gradle Plugin 8.2.2 / Kotlin 1.9.22 / Gradle Wrapper 8.5
- 真机或模拟器，能访问 `www.doubao.com`

依赖仓库已配置阿里云镜像（`settings.gradle.kts`），国内网络可直接构建。

## 构建与安装

```bash
# 编译 debug 包
./gradlew --no-daemon assembleDebug

# 产物
app/build/outputs/apk/debug/app-debug.apk

# 安装到已连接的设备
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> **提示**：如果 `./gradlew assembleDebug` 报 `java.net.BindException: Address already in use: bind`（Gradle 守护进程端口冲突），加 `--no-daemon` 即可，见上方命令。

## 使用流程

1. 打开 App，点「登录豆包」。
2. 在 WebView 里用手机号 + 短信验证码完成登录。
   - 页面是 PC 版，若被弹窗遮挡可自行关闭；顶部有 `＋ / － / 刷新` 按钮，也支持双指缩放。
   - 登录成功后底部出现「已检测到登录状态」条，**点「确认登录完成」**返回主界面。
3. 在会话列表点选目标会话，等待扫描出图片。
4. 在底部面板点「下载全部并打包 ZIP」。
5. 下载在后台进行，可以切到其他应用；进度见通知栏。完成后到 `Download/DoubaoDownloader` 取 ZIP。

首次下载会申请「通知」权限（Android 13+），用于显示后台进度；拒绝也不影响下载本身，只是看不到通知栏进度。

## 技术实现要点

| 主题 | 说明 |
| --- | --- |
| 会话列表接口 | `POST /im/chain/recent_conv`，`cmd=3200` |
| 消息链接口 | `POST /im/chain/single`，`cmd=3100`；字段名官方拼写为 `pull_singe_chain_uplink_body` |
| 必需 query | `aid=497858&device_platform=web&version_code=20800&samantha_web=1`（拉消息体必须带 `samantha_web=1`，否则无 `content_block`） |
| 鉴权 | 请求头 `Cookie` 发送完整登录 Cookie |
| Content-Type | 必须是非标准的 `application/json; encoding=utf-8`；用 `charset=utf-8` 会返回 `712012002`「不支持编码类型」。OkHttp 会重写该头，因此用 `contentType()=null` 的自定义 RequestBody 绕过 |
| 图片结构 | `content_block[].block_type == 2074` → `content.creation_block.creations[].image`；无水印取 `image_ori_raw.url`，带水印为 `image_ori.url` |
| 原图下载 | 原图直链无需 Cookie，OkHttp 直接下载；带 `Referer: https://www.doubao.com/` |
| 错误处理 | 接口解析全部使用 `opt*` 容错；`712012001` 表示登录校验失败 |

## 项目结构

```
app/src/main/java/com/example/doubaodownloader/
├── MainActivity.kt              # Compose 入口、登录/主界面切换、通知权限申请
├── DownloadService.kt           # 前台下载服务（进度通知、取消、WakeLock）
├── data/
│   ├── Models.kt                # Conversation / GeneratedImage / DownloadProgress / LoadState
│   ├── DoubaoApi.kt             # 会话列表、消息链、图片解析
│   ├── SessionStore.kt          # 加密保存 Cookie、合并多域名 Cookie
│   ├── ImageDownloader.kt       # 下载原图、ZIP 打包、MediaStore 落盘
│   ├── DownloadPayload.kt       # 任务序列化到缓存文件（绕过 Binder 大小限制）
│   └── DownloadBus.kt           # 服务与 UI 共享的进度/结果 StateFlow
└── ui/
    ├── MainViewModel.kt         # 登录/会话/图片/下载状态协调
    └── LoginScreen.kt           # WebView 登录页与布局修复注入脚本
```

## 常见问题

- **WebView 白屏**：登录页注入了修复脚本（`FIX_LAYOUT_JS`），处理 PC 版 `body` 高度为 0 与禁止缩放的问题。若官方改版导致白屏重现，检查该脚本。
- **提示「登录态缺失 sessionid」**：重新登录，确保短信验证全部完成再点「确认登录完成」。
- **下载中断**：下载已放入前台服务，正常情况下切后台/锁屏不受影响；若被系统强行杀进程，服务会在进程恢复后依据缓存的任务文件重跑（从头下载，写新临时目录，安全）。
- **找不到 ZIP**：路径为 `Download/DoubaoDownloader/`，文件名取会话名（非法字符替换为 `_`，最长 60 字符）。
