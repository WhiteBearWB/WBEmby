# Emby 接口实测笔记

两种验证环境：
- **Mock**：`tools/mock-emby`（自带真实 MP4/HLS 素材），用于自动化测试与离线开发
- **真实服务器**：Emby **4.8.11.0**（`https://media.example.com`，用户 `whitebear`）——本文所有"真实"结论均来自这台机器的实测响应

## 1. 地址与鉴权

| 项 | 结论 |
|---|---|
| API 前缀 | `/` 与 `/emby` **都存在**，两者都能返回 `System/Info/Public`；客户端先试根、再试 `/emby` 并缓存成功的那个 |
| 端口 | 不写 scheme 时按 `http` + `8096`；`https` 不带端口时**保持 443**（反代不会在 8096 上跑 https） |
| 鉴权头 | `X-Emby-Authorization: MediaBrowser Client="...", Device="...", DeviceId="...", Version="..."` + `X-Emby-Token: <token>` |
| 图片/流地址 | 走查询参数 `api_key=<token>`（Coil / ExoPlayer 无法带自定义头时靠它） |
| 登录 | `POST /Users/AuthenticateByName` body `{"Username","Pw"}` → `AccessToken` + `User.Id` |

## 2. 列表接口的真实形状（4.8.11 实测）

- **`/Users/{uid}/Items`**：服务器**固定投影**，忽略客户端的 `Fields` 参数。
  - 实测 60 条 ≈ **31.6 KB**（527 B/条，419 ms），`TotalRecordCount` 正常返回
  - 字段仅 `Id, Name, Type, ImageTags, BackdropImageTags, PrimaryImageAspectRatio, UserData, IsFolder, MediaType, ServerId`
  - 按 `ParentId` 查库时额外给 `Container, ProductionYear, RunTimeTicks`
  - **没有 `Overview` / `Genres` / `RunTimeTicks`（顶层查询）** → 卡片不要依赖这些字段，简介必须走详情接口
- **`/Users/{uid}/Items/Latest`**：返回**裸数组**（不是 `{Items:[]}`），且**会混入 Series** 条目 → 客户端按 `Type` 过滤
- **`/Users/{uid}/Items/Resume`**：含 `RunTimeTicks, SeriesId, SeasonId, UserData.PlaybackPositionTicks`，可放心画进度条
- **`/Shows/{id}/Seasons` / `/Shows/{id}/Episodes`**：正常（示例剧 1 季 13 集）
- **`/Shows/{id}/NextUp` 对真实剧集也返回 404** → "下一集"必须以"按季顺序的下一个未看集"为常态路径，404 不得冒泡到 UI
- **图片**：真实服务器返回 **`image/jpeg`**（mock 是 PNG），`Images/Primary?maxWidth=320&tag=<tag>&quality=90&api_key=...` 正常（实测 48 KB）

## 3. 播放链路（最重要的三条）

### 3.1 真实服务器的 `TranscodingUrl` 恒为空
示例条目「蠢蛋搞怪秀5」= **HEVC + DTS + PGS 字幕**，`bitrate=10211539`：
```
POST /Items/{id}/PlaybackInfo?UserId={uid}   body {} 或带 DeviceProfile
→ SupportsDirectPlay=true, SupportsDirectStream=true, SupportsTranscoding=true
→ DirectStreamUrl = /videos/892913/original.mkv?MediaSourceId=...&PlaySessionId=...&api_key=...   （相对路径！）
→ TranscodingUrl  = (空)
```
即使传 `EnableDirectPlay=false, EnableDirectStream=false, EnableTranscoding=true` 或换 DeviceProfile（含/不含 dts），`TranscodingUrl` 依旧是空。
**结论：客户端的"强制转码 / 码率上限"必须靠自己拼 HLS 地址**，不能依赖服务器返回。

### 3.2 客户端自拼的转码地址在真实服务器上可用
```
GET {apiBase}/videos/{itemId}/master.m3u8
    ?MediaSourceId={msId}&PlaySessionId={psId}&api_key={token}
    &VideoCodec=h264&AudioCodec=aac,mp3&TranscodingContainer=ts&TranscodingProtocol=hls&Static=true
    [&MaxStreamingBitrate={kbps*1000}]
→ 200 application/vnd.apple.mpegurl  432 B  343 ms
  #EXTM3U / #EXT-X-VERSION:3 / #EXT-X-INDEPENDENT-SEGMENTS
  #EXT-X-STREAM-INF:BANDWIDTH=18380770,AVERAGE-BANDWIDTH=15317308,VIDEO-RANGE=SDR,RESOLUTION=1920x1036,FRAME-RATE=23.976
  main.m3u8?MediaSourceId=...
```
注意：**真实 master.m3u8 是多码率 master**（内层 `main.m3u8`），而 **mock 的 master.m3u8 是 media playlist**。ExoPlayer 两种都要能吃 → 一律用 `MediaItem.fromUri()` 走 `HlsMediaSource`，不要自己解析。

### 3.3 设备能力与编码
- 真实片源普遍 HEVC + **DTS** 音轨 + **PGS 位图字幕**；ExoPlayer 无 PGS 渲染器 → 字幕面板需标注"设备不支持"，文本字幕（srt/ass/vtt）正常
- 因此 `DeviceProfile` 的 `AudioCodec` 故意不列 `dts/ac3/eac3/truehd`，并保留"强制转码"开关作为无声音时的兜底
- 转码首播较慢（服务器要拉起 ffmpeg 切片）：播放器必须准备好 `STATE_BUFFERING` 加载态

## 4. 进度上报

`POST /Sessions/Playing`、`/Sessions/Playing/Progress`、`/Sessions/Playing/Stopped`，body 关键字段：
```json
{"ItemId":"...","PlaySessionId":"...","PositionTicks":1200000000,"CanSeek":true,
 "IsPaused":false,"IsMuted":false,"PlayMethod":"DirectPlay|Transcode","MediaSourceId":"..."}
```
1 tick = 100 ns。Mock 会把每次上报追加到 `tools/mock-emby/state/sessions.jsonl`，是"进度真的发出去了"的验收证据。

## 5. 兼容性清单（客户端必须做的兜底）

| 场景 | 处理 |
|---|---|
| 列表无 `Overview/RunTimeTicks` | 卡片只显示名称/年份（有才显示），简介走详情 |
| `Latest` 混入 Series | 按 `Type` 过滤或分组 |
| `NextUp` 404 | 退化为"当前季下一个未看集" |
| `TranscodingUrl` 空 | 自拼 master.m3u8（§3.2） |
| 图片 MIME 不固定 | Coil 自动处理，不要假设 PNG |
| 未知 JSON 字段 | `ignoreUnknownKeys = true` |
| 大库（1.2 万条） | 严格分页 60/页 + 骨架屏 + 图片 `maxWidth` |
