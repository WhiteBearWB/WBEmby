# Mock Emby（客户端联调用假服务器）

零外部依赖，只用 Node 内置模块（http / fs / crypto / child_process）。

## 启动

```powershell
node tools/mock-emby/server.js
```

- 监听 `0.0.0.0:8096`；同时兼容 `/emby/xxx` 与 `/xxx` 两种前缀。
- 启动时检查素材，缺失的自动用 ffmpeg 生成（已存在的跳过，不会每次重生成）。
- 控制台会打印 本机 / 局域网 两个入口地址；Ctrl+C 退出。
- 端口可用 `MOCK_EMBY_PORT`、ffmpeg 可用 `MOCK_EMBY_FFMPEG` 覆盖。

## 账号

| 项 | 值 |
| --- | --- |
| 用户名 | 任意（原样回填到 User.Name） |
| 密码 | `123456`（也接受 `123456` 的 md5 `e10adc3949ba59abbe56e057f20f883e`） |
| 用户 Id | `u1` |
| AccessToken | `mock-token-123` |
| ServerId | `7a94496336af4bf19731a7830b48eca0` |

鉴权接受三种写法：`X-Emby-Token`、`?api_key=`、`X-Emby-Authorization` 里的 `Token="..."`。

## 素材

| 文件 | 说明 |
| --- | --- |
| `media/sample.mp4` | 30s 1080p H.264 + AAC，带秒数跳动，所有条目共用 |
| `media/hls/sample.m3u8` + `sample0..14.ts` | 2s 切片 HLS，`master.m3u8` 接口返回它 |
| `images/*-primary.png` | 320×480 海报（不同渐变 + 片名） |
| `images/*-backdrop.png` | 1280×720 背景图 |
| `images/logo.png` | 480×160 共用 Logo |
| `images/cache/` | 按 `?maxWidth/?maxHeight` 现切并缓存的派生图 |

重跑生成：`node tools/mock-emby/gen-assets.js --force`

## 自测

```powershell
node tools/mock-emby/server.js            # 一个窗口
node tools/mock-emby/smoke.js             # 另一个窗口：48 条断言
tools/mock-emby/verify-curl.ps1           # curl.exe 逐条证据（输出到 state/evidence.txt）
```

## 目录

```
server.js           HTTP 服务与全部路由
lib/catalog.js      55 个条目的数据模型（电影/剧集/季/集）
gen-assets.js       ffmpeg 素材生成器（幂等）
smoke.js            自动化自测
verify-curl.ps1     curl 证据脚本
state/sessions.jsonl 播放进度上报落盘（追加写）
```
