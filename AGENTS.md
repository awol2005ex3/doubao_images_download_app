# AGENTS.md

本文件是给后续在本仓库工作的开发者 / AI Agent 的规范与备忘。目标是让改动安全、可复现，避免重复踩已经踩过的坑。用户已验收主流程可用，改动以**不破坏现有链路**为前提。

## 1. 项目定位

Android App：内嵌 WebView 登录豆包 → 抓取会话列表 → 解析会话内 AI 生成图 → 提取无水印原图 → 打包 ZIP 下载。下载跑在前台服务中，可后台运行。

技术栈：Kotlin 1.9.22 / Jetpack Compose（Compiler 1.5.8, BOM 2024.12.01）/ AGP 8.2.2 / Gradle 8.5 / OkHttp 4.12.0 / org.json / kotlinx-coroutines 1.8.1 / security-crypto。JDK 17，compileSdk & targetSdk 35，minSdk 26。

## 2. 开发约定

- **单一流畅路径优先**：任何改动先保证「登录 → 选会话 → 下载 ZIP」主链路可用，再考虑增强。
- **不要引入手动输入 sessionid / Cookie 的方案**：用户明确拒绝过。登录必须走 WebView。
- **鉴权发完整 Cookie，不是只有 sessionid**：服务端疑似有额外风控；`SessionStore.cookieHeader()` 是权威来源。
- **接口解析一律用 `opt*`**：豆包未公开接口字段会变，禁止用 `getString`/`getJSONObject` 直接取值，缺字段就跳过，不要让整个解析崩掉。
- **不提交任何真实 Cookie / sessionid / 用户数据**：Cookie 只在运行时加密存本地。
- **错误提示面向用户**：`LoadState.Error` 的文案要能指导用户下一步（如「重新登录」），不要暴露原始堆栈。
- **新增下载相关状态走 DownloadBus**：服务与 UI 之间只通过 `DownloadBus` 传进度/结果，不要直接在 Service 里操作 Compose 状态。

## 3. 关键实现约束（改动前必读）

### 3.1 DoubaoApi 的两个致命细节

1. **Content-Type 必须是 `application/json; encoding=utf-8`**（非标准 `encoding` 参数）。
   - `charset=utf-8` 会返回 `712012002`「不支持编码类型」。
   - OkHttp 的 BridgeInterceptor 会用 `RequestBody.contentType()` 覆盖手写 header，而 `MediaType.parse` 会丢掉 `encoding` 参数。**所以必须用 `rawJsonBody()`（`contentType()` 返回 `null`）**，别改回 `toRequestBody()`。
2. **query 必须带 `samantha_web=1`**，否则 `content_block` 不返回，解析出 0 张图。
   - 消息体字段名官方拼错为 `pull_singe_chain_uplink_body`（不是 `single`），照抄。

错误码：`712012001` = 登录校验失败（引导重新登录）；`712012002` = 编码参数不支持。

### 3.2 图片提取

- 只看 `block_type == 2074` 的内容块。
- 路径：`content.creation_block.creations[].image`。
- 无水印原图：`image_ori_raw.url`；带水印：`image_ori.url`。用后者会破坏「无水印」卖点，不要切换。
- 去重按 image key（`key` 最后一段），按 `index_in_conv` 排序。
- `fetchImages` 支持 `anchor_index + direction` 分页，上限 `MAX_PAGES=40`；改分页逻辑注意终止条件，避免死循环。

### 3.3 登录 WebView（踩坑最多，谨慎改动）

- 用**桌面 UA** 打开 `https://www.doubao.com/`。
- `FIX_LAYOUT_JS` 必须保留并多次注入（`onPageStarted`、`onPageFinished`、延时 1500ms）：修复 PC 版 `body` 高度 0 导致的白屏，以及 `user-scalable=no` 导致的无法缩放。
- Cookie 轮询要合并 4 个来源：`www.doubao.com`、`doubao.com`、`accounts.doubao.com`、`www.doubao.com/chat/`（`SessionStore.mergeCookies`）。
- **不能检测到 Cookie 就自动关闭 WebView**：短信验证等多个步骤还没走完。检测到 `sessionid` 后只显示「确认登录完成」按钮，由用户点（`sessionStore.save` + `onLoggedIn`）。
- 顶部 `＋/－/刷新` 按钮 + 双指缩放都要保留（用户反馈过缩放按钮不生效的问题）。
- `MainActivity.AppRoot` 里曾因重组强制切回主界面导致登录按钮点了没反应——**不要**在 `loggedIn=false` 时强制导航。

### 3.4 下载链路（前台服务）

- 大图片列表**不能**直接塞进 Intent extras（URL 多、张数多会超 Binder 1MB 事务上限）。先 `DownloadPayload.writeToCache()` 序列化到 `cacheDir/download_jobs/`，Intent 只传路径。
- 服务启动用 `startForegroundService`（API 26+），`onStartCommand` 里**第一件事**就是 `startForeground()`（系统要求 5 秒内），带 `FOREGROUND_SERVICE_TYPE_DATA_SYNC`（API 29+）。
- Manifest 权限缺一不可：`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC`、`POST_NOTIFICATIONS`、`WAKE_LOCK`。
- WakeLock 上限 15 分钟防永久持有；`finish()` / `onDestroy()` 必须 release。
- `ImageDownloader` 循环里有 `ensureActive()` 响应取消；服务的协程 `runCatching` 会吞掉 `CancellationException`，靠 `isActive` 判断跳过结果写入，避免覆盖「已取消」状态。
- `DownloadBus` 单例在**同进程**共享；进程被杀后状态会丢，UI 重建时以服务通知为准。服务用 `START_REDELIVER_INTENT`，进程恢复后重投任务从头下载（临时目录按时间戳，安全）。
- `MainViewModel` 里订阅 `DownloadBus.state` 的 `init` 块必须放在所有 StateFlow 属性声明**之后**：`collect` 会同步发射当前值，放前面会访问未初始化属性崩溃。

## 4. 构建与调试

```bash
# 编译（--no-daemon 规避 Gradle 端口占用）
./gradlew --no-daemon assembleDebug

# 安装
adb -s <设备> install -r app/build/outputs/apk/debug/app-debug.apk

# 启动
adb -s <设备> shell monkey -p com.example.doubaodownloader -c android.intent.category.LAUNCHER 1

# 看服务前台状态
adb -s <设备> shell dumpsys activity services com.example.doubaodownloader

# 看权限授予情况
adb -s <设备> shell dumpsys package com.example.doubaodownloader | grep -iE "FOREGROUND|POST_NOTIFICATIONS|WAKE_LOCK"
```

Git Bash 环境注意：`adb shell` 里的 `/data/...` 路径会被 MSYS 转换，需要 `export MSYS_NO_PATHCONV=1`；`adb push` 的本地路径反而要用 `D:/...` 形式。截图用 `adb exec-out screencap -p > out.png`（直接重定向，绕开远程路径问题）。

## 5. 常见故障排查

| 现象 | 可能原因 / 处理 |
| --- | --- |
| 接口返回 `712012002` | Content-Type 被 OkHttp 重写；检查是否用了 `rawJsonBody()` |
| 解析出 0 张图 | query 缺 `samantha_web=1`，或 `content_block` 结构变化 |
| 解析出 0 张图且接口正常 | 字段拼写 `pull_singe_chain_uplink_body` 被改成 `single` |
| 登录页白屏 | PC 版布局问题；检查 `FIX_LAYOUT_JS` 注入时机与内容 |
| 登录按钮点了没反应 | 检查重组时是否又导航回主界面 |
| 登录窗口过早关闭 | 是否把「检测 Cookie 自动退出」加回来了 |
| 切后台下载中断 | 前台服务 / WakeLock / 权限是否被改动；看 `dumpsys activity services` 的 `startForegroundCount` |
| `BindException: Address already in use: bind` | 用 `--no-daemon` 编译 |
| 从 adb shell 启动服务报 `Requires permission not exported` | 服务 `exported=false`，shell uid 拉不起；属正常，用 UI 或应用内触发 |

## 6. 后续开发建议

- 若豆包改版导致接口失效，优先用 Chrome DevTools 抓 `www.doubao.com/chat/` 的网络请求，核对 path / cmd / 字段名 / query，再同步改 `DoubaoApi.kt`，并更新第 3.1 节的记录。
- 增加「多会话批量下载」时，复用 `DownloadPayload` + `DownloadBus`，在服务里做队列，不要为每个会话起一个 Service。
- 若要做「断点续传 / 进程重启恢复进度」，当前是整任务重跑；可在 `ImageDownloader` 里按 `fileName` 跳过已下载文件。
- 每次接口或登录链路调整后，用真机走一遍完整流程，并更新本文件对应章节。
