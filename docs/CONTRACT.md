# WhiteBear Emby · 工程契约（所有 teammate 必读）

> 本文件由 lead 维护，是并行开发的唯一事实来源。任何与本文冲突的实现都算缺陷。

## 1. 环境与命令（不要自己猜路径）

| 项 | 值 |
|---|---|
| 工程根目录 | `E:\WhiteBear Emby` |
| JDK | `C:\Program Files\Zulu\zulu-21`（JDK 21） |
| Android SDK | `E:\AndroidToolchain\sdk`（platform android-36/37、build-tools 36.1.0/37.0.0） |
| Gradle | `E:\AndroidToolchain\gradle-9.8.2\bin\gradle.bat`（AGP 9.4.1 内置 Kotlin，**不要**加 `kotlin-android` 插件） |
| GRADLE_USER_HOME | `E:\AndroidToolchain\gradle-home` |
| adb | `E:\REA\AfuseKtV\work\tools\platform-tools\adb.exe`（不在 PATH） |
| 设备序列号 | `2419TN832638`（Logitech G Cloud，Android 11 / SDK 30，1920×1080 横屏，无 leanback） |
| Mock Emby | `node tools/mock-emby/server.js` → 设备侧地址 `http://192.168.1.12:8096`（host 侧 `http://127.0.0.1:8096`）；token `mock-token-123`，用户 `u1`，密码 `123456` |

> ⚠️ 本机**没有 PowerShell 7**（`pwsh` 不在 PATH）。所有脚本用 Windows PowerShell 5.1 执行：
> `& "E:\WhiteBear Emby\tools\build.ps1"`（在工具自带的 Windows PowerShell 宿主里直接调用即可），或 `powershell -File ...`。

脚本（**只用这些，别自己拼命令行**）：
- 构建：`pwsh -File "E:\WhiteBear Emby\tools\build.ps1"`（可选 `-Variant release`）
- 安装+启动：`pwsh -File "...\tools\install.ps1"`
- 截图：`pwsh -File "...\tools\shot.ps1" -Name xxx` → `shots/xxx.png`
- 遥控器按键：`pwsh -File "...\tools\dpad.ps1" -Key down,down,ok -Repeat 1`（up/down/left/right/ok/back）
- 崩溃日志：`pwsh -File "...\tools\logcat.ps1" -Lines 200`

**设备坑（必看）**：屏幕会自动熄灭，熄灭时截图全黑。动手前先执行
`adb shell svc power stayon true` + `adb shell input keyevent KEYCODE_WAKEUP` + `adb shell wm dismiss-keyguard`。

## 2. 文件所有权（越界即违规）

| 所有者 | 路径 |
|---|---|
| **lead** | `build.gradle.kts`、`settings.gradle.kts`、`gradle/libs.versions.toml`、`app/build.gradle.kts`、`app/src/main/AndroidManifest.xml`、`app/src/main/res/**`、`MainActivity.kt`、`EmbyApp.kt`、`core/model/**`、`core/data/Contracts.kt`、`ui/theme/**`、`ui/nav/**`、`docs/**`、`tools/**`（mock-emby 归 mock-emby 成员） |
| **data-core** | `core/net/**`、`core/data/impl/**`、`core/play/**`、`app/src/test/**` |
| **ui-shell** | `ui/components/**`、`ui/screens/onboarding/**`、`ui/screens/home/**`、`ui/screens/library/**`、`ui/screens/search/**`、`ui/screens/settings/**` |
| **detail-player** | `ui/screens/detail/**`、`ui/screens/player/**` |

需要新依赖 → 告诉 lead，由 lead 改 `libs.versions.toml` + `app/build.gradle.kts`。
需要改路由/导航参数 → 告诉 lead。

## 2.5 编译纪律（血泪教训）

`app` 是**单模块**：任何人提交半个文件都会让其他人的构建挂掉。
- 改完立刻跑一次 `tools/build.ps1`，**必须 BUILD SUCCESSFUL 才算做完一小步**；不要把"缺 import"的中间态留在盘上超过几分钟。
- 长任务拆小步：先保证能编译，再补实现。

## 3. 已存在的公共 API（直接使用，不要重写）

### 模型 `com.whitebear.emby.core.model`（`EmbyModels.kt`）
`PublicSystemInfo`、`UserDto`、`AuthResult`、`UserData`、`ImageTags`、`PersonDto`、`MediaStreamDto`、`MediaSourceDto`、`PlaybackInfoResponse`、`ItemDto`、`ItemsResult`；
工具：`Long.ticksToMillis()`、`Long.ticksToSeconds()`、`millisToTicks(Long)`、`formatDuration(millis)`、`formatRunTime(ticks)`、`ItemDto.progressFraction`、`ItemDto.isPlayable`、`TICKS_PER_SECOND`。
所有 DTO 已用 `@SerialName` 映射 Emby 的 PascalCase 字段，**JSON 解析必须走这些 DTO**，不要另建平行模型。

### 数据契约 `com.whitebear.emby.core.data`（`Contracts.kt`）
`Session(serverUrl, apiBase, token, userId, userName, serverName, serverVersion, deviceId)`、`PlaybackPrefs(maxBitrateKbps, forceTranscode, autoPlayNext, preferredAudioLanguage, subtitlesEnabled)`、
`SessionStore`（`session: StateFlow<Session?>`、`save`、`clear`、`deviceId()`）、`PrefsStore`、`EmbyException(message, statusCode)`、`EmbyRepository`（见源码签名）、`ServiceLocator{repository, sessionStore, prefsStore}`。

依赖注入在 `EmbyApp.onCreate()` 里完成，页面内用 `ServiceLocator.repository` 取。

### 设计 token `com.whitebear.emby.ui.theme`
`WbColor`（Bg/Surface/Surface2/Surface3/Accent/AccentDim/Progress/TextPrimary/TextSecondary/TextTertiary/Divider/FocusRing/Danger）、`WbDimens`、`WbType`（Display/Title/Section/Body/BodySmall/Caption/Button）、`WhiteBearTheme{}`。

### 播放（data-core 已交付，可直接用）
```kotlin
com.whitebear.emby.core.play.PlaybackResolver.resolve(apiBase, token, itemId, playbackInfo: PlaybackInfoResponse, prefs: PlaybackPrefs): ResolvedPlayback
// ResolvedPlayback(url: String, isHls: Boolean, mediaSourceId: String?, playSessionId: String, playMethod: "DirectPlay"|"Transcode", audioStreams: List<MediaStreamDto>, subtitleStreams: List<MediaStreamDto>)

com.whitebear.emby.core.play.ProgressReporter(repository, externalScope: CoroutineScope? = null)
    .start(itemId, playSessionId, positionTicks, playMethod, mediaSourceId): Job
    .progress(itemId, playSessionId, positionTicks, isPaused, playMethod, mediaSourceId): Job
    .stop(itemId, playSessionId, positionTicks, playMethod, mediaSourceId): Job
    .cancel()
```
图片：`repository.imageUrl(itemId, "Primary"|"Backdrop"|"Thumb", tag, maxWidth, maxHeight)` 返回带 `api_key` 的绝对地址。

### 路由 `com.whitebear.emby.ui.nav.Routes`
`CONNECT`、`LOGIN`(带 address)、`HOME`、`LIBRARY`(libraryId,title,collectionType)、`DETAIL`(itemId)、`SEARCH`、`SETTINGS`、`PLAYER`(itemId,resumeTicks)。

## 4. 页面入口签名（签名不可改；内部实现归各自 owner）

```kotlin
ConnectScreen(onConnected: (String) -> Unit, onAlreadyLoggedIn: () -> Unit)
LoginScreen(address: String, onLoggedIn: () -> Unit, onBack: () -> Unit)
HomeScreen(onOpenDetail: (String) -> Unit, onOpenLibrary: (String, String, String?) -> Unit, onOpenSearch: () -> Unit, onOpenSettings: () -> Unit)
LibraryScreen(libraryId: String, title: String, collectionType: String, onOpenDetail: (String) -> Unit, onBack: () -> Unit)
DetailScreen(itemId: String, onPlay: (String, Long) -> Unit, onOpenDetail: (String) -> Unit, onBack: () -> Unit)
SearchScreen(onOpenDetail: (String) -> Unit, onBack: () -> Unit)
SettingsScreen(onBack: () -> Unit, onLoggedOut: () -> Unit)
PlayerScreen(itemId: String, resumeTicks: Long, onExit: () -> Unit)
```

## 5. 视觉规范（照做，不发挥）

- 色：底 `WbColor.Bg`、卡 `WbColor.Surface2`、主强调 `Accent`、进度 `Progress`。
- 字号：见 `WbType`；标题一律 `WbColor.TextPrimary`，次要信息 `TextSecondary`。
- 焦点：缩放 `1.045f`（spring dampingRatio 0.7 / stiffness 700）、2dp `FocusRing`(白 65% alpha) 描边、180ms 进出动画；**每个可聚焦元素必须自己画焦点态**，不允许出现"焦点看不见"。
- 卡片：海报 2:3、`WbDimens.PosterWidth` 宽、圆角 12dp；横向行间距 18dp，行间 28dp；屏幕左右内边距 48dp。
- 加载：骨架屏（`Surface2`→`Surface3` 1.2s 循环），不要大转圈；空态/错误态都要有可聚焦的"重试"。
- 禁止：`RenderEffect` 模糊、无限嵌套 Lazy、每帧分配对象。
- 中文优先，文案不要出现英文占位符、`null`、异常类名。

## 6. 设备验收（每个任务书都要给这些证据）

1. `tools/build.ps1` 成功（贴最后 5 行）。
2. `tools/install.ps1` 成功。
3. 至少 3 张 `shots/*.png` 截图（唤醒设备后拍），路径写进回报。
4. 用 `tools/dpad.ps1` 走一遍该页面的焦点路径，说明每一步焦点落在哪。
5. `tools/logcat.ps1` 无 `FATAL EXCEPTION`。

## 7. 与真实服务器的边界（重要）

自动化验证一律打 mock：设备侧 `http://192.168.1.12:8096`，host 侧 `http://127.0.0.1:8096`。
mock 的已知特性：条目元数据 45 分钟但样片只有 30 秒；`master.m3u8` 直接是 media playlist（无 `EXT-X-STREAM-INF`）；切片是相对路径；图片/视频免鉴权；"转码专用测试片" `SupportsDirectPlay=false`。
兼容目标仍是真实 Emby 4.x：路径前缀要 `/` 与 `/emby` 都能用；未知 JSON 字段必须忽略（`ignoreUnknownKeys = true`）。