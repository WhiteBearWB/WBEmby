# Mock Emby 验收证据脚本（curl.exe 逐条请求）
# 用法：先启动 node server.js，再执行本脚本
# 说明：JSON 请求体写入 UTF-8 临时文件后用 --data-binary @file 提交，
#       避免 Windows PowerShell 5.1 向原生程序传参时破坏参数里的双引号。
$ErrorActionPreference = 'Continue'
$Base = 'http://127.0.0.1:8096'
$Tok  = 'mock-token-123'
$tmp  = Join-Path $env:TEMP 'emby_body.bin'
$hdr  = Join-Path $env:TEMP 'emby_hdr.txt'
$reqFile = Join-Path $env:TEMP 'emby_req.json'
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path

function Trunc([string]$s, [int]$n) {
  $s = ($s -replace '\s+', ' ').Trim()
  if ($s.Length -gt $n) { return $s.Substring(0, $n) + '...' }
  return $s
}

function Show([string]$label, [string]$cmd, [string]$code) {
  Write-Output ""
  Write-Output ('$ ' + $cmd)
  Write-Output ('  --> ' + $label + ' : HTTP ' + $code)
}

function Body() {
  if (Test-Path $tmp) {
    $len = (Get-Item $tmp).Length
    if ($len -gt 0 -and $len -lt 200000) { Write-Output ('      ' + (Trunc ([System.IO.File]::ReadAllText($tmp)) 300)) }
  }
}

function GetCase([string]$label, [string]$path, [switch]$NoToken) {
  $h = @()
  if (-not $NoToken) { $h = @('-H', "X-Emby-Token: $Tok") }
  $code = & curl.exe -s -o $tmp -w '%{http_code}' @h ($Base + $path)
  $hs = ''
  if (-not $NoToken) { $hs = '-H "X-Emby-Token: ' + $Tok + '" ' }
  Show $label ('curl -s ' + $hs + $Base + $path) $code
  Body
}

function PostJson([string]$label, [string]$path, [string]$json) {
  [System.IO.File]::WriteAllText($reqFile, $json, (New-Object System.Text.UTF8Encoding($false)))
  $code = & curl.exe -s -X POST -H 'Content-Type: application/json' -H "X-Emby-Token: $Tok" --data-binary "@$reqFile" -o $tmp -w '%{http_code}' ($Base + $path)
  Show $label ('curl -s -X POST -H "X-Emby-Token: ' + $Tok + '" -H "Content-Type: application/json" --data-binary @req.json ' + $Base + $path) $code
  Body
}

function MethodCase([string]$label, [string]$method, [string]$path) {
  $code = & curl.exe -s -X $method -o $tmp -w '%{http_code}' -H "X-Emby-Token: $Tok" ($Base + $path)
  Show $label ('curl -s -X ' + $method + ' -H "X-Emby-Token: ' + $Tok + '" ' + $Base + $path) $code
  Body
}

function BinCase([string]$label, [string]$path) {
  $res = & curl.exe -s -o $tmp -w '%{http_code}|%{content_type}|%{size_download}' -H "X-Emby-Token: $Tok" ($Base + $path)
  Write-Output ""
  Write-Output ('$ curl -s -H "X-Emby-Token: ' + $Tok + '" ' + $Base + $path)
  Write-Output ('  --> ' + $label + ' : ' + $res + '  (http_code|content_type|size_download)')
}

Write-Output '===== A. 公共接口（免鉴权）====='
GetCase 'GET /System/Info/Public' '/System/Info/Public' -NoToken
GetCase 'GET /emby/System/Info/Public（/emby 前缀兼容）' '/emby/System/Info/Public' -NoToken

Write-Output ''
Write-Output '===== B. 登录 ====='
PostJson 'POST /Users/AuthenticateByName 正确密码' '/Users/AuthenticateByName' '{"Username":"真机联调","Pw":"123456"}'
PostJson 'POST /Users/AuthenticateByName 错误密码' '/Users/AuthenticateByName' '{"Username":"真机联调","Pw":"wrong"}'

Write-Output ''
Write-Output '===== C. 401 分支（无 token）====='
GetCase 'GET /Users/u1/Views 无 token' '/Users/u1/Views' -NoToken

Write-Output ''
Write-Output '===== D. 鉴权三通道 ====='
$c1 = & curl.exe -s -o NUL -w '%{http_code}' -H "X-Emby-Token: $Tok" "$Base/Users/u1/Views"
$c2 = & curl.exe -s -o NUL -w '%{http_code}' "$Base/Users/u1/Views?api_key=$Tok"
$c3 = & curl.exe -s -o NUL -w '%{http_code}' -H "X-Emby-Authorization: MediaBrowser Client=""mock"", Device=""pc"", DeviceId=""d1"", Version=""1.0.0"", Token=""$Tok""" "$Base/Users/u1/Views"
$c4 = & curl.exe -s -o NUL -w '%{http_code}' -H "X-Emby-Token: bad-token" "$Base/Users/u1/Views"
Write-Output ('X-Emby-Token -> ' + $c1 + '   ?api_key= -> ' + $c2 + '   X-Emby-Authorization Token="..." -> ' + $c3 + '   非法 token -> ' + $c4)

Write-Output ''
Write-Output '===== E. 媒体库与条目 ====='
$views = (& curl.exe -s -H "X-Emby-Token: $Tok" "$Base/Users/u1/Views") | ConvertFrom-Json
$moviesLib = ($views.Items | Where-Object { $_.CollectionType -eq 'movies' }).Id
$tvLib = ($views.Items | Where-Object { $_.CollectionType -eq 'tvshows' })[0].Id
Write-Output ('库： ' + (($views.Items | ForEach-Object { $_.Name + '/' + $_.CollectionType + '#' + $_.Id }) -join '  '))
GetCase 'GET /Users/u1/Views' '/Users/u1/Views'
GetCase 'GET /Users/u1/Items?ParentId=电影库&Recursive=true&IncludeItemTypes=Movie&StartIndex=0&Limit=3' ('/Users/u1/Items?ParentId=' + $moviesLib + '&Recursive=true&IncludeItemTypes=Movie&SortBy=SortName&SortOrder=Ascending&StartIndex=0&Limit=3')
GetCase 'GET /Users/u1/Items?...&StartIndex=3&Limit=3（真分页）' ('/Users/u1/Items?ParentId=' + $moviesLib + '&Recursive=true&IncludeItemTypes=Movie&SortBy=SortName&SortOrder=Ascending&StartIndex=3&Limit=3')
GetCase 'GET /Users/u1/Items?SearchTerm=星际（搜索）' '/Users/u1/Items?Recursive=true&SearchTerm=%E6%98%9F%E9%99%85'
GetCase 'GET /Users/u1/Items/Resume' '/Users/u1/Items/Resume'
GetCase 'GET /Users/u1/Items/Latest' '/Users/u1/Items/Latest'

$items = (& curl.exe -s -H "X-Emby-Token: $Tok" "$Base/Users/u1/Items?ParentId=$moviesLib&Recursive=true&IncludeItemTypes=Movie&SortBy=SortName&Limit=1") | ConvertFrom-Json
$movieId = $items.Items[0].Id
GetCase 'GET /Users/u1/Items/{id}（详情）' ('/Users/u1/Items/' + $movieId)

$tc = (& curl.exe -s -H "X-Emby-Token: $Tok" "$Base/Users/u1/Items?Recursive=true&SearchTerm=%E8%BD%AC%E7%A0%81") | ConvertFrom-Json
$tcId = $tc.Items[0].Id

Write-Output ''
Write-Output '===== F. 剧集 / 季 / 集 ====='
$series = (& curl.exe -s -H "X-Emby-Token: $Tok" "$Base/Users/u1/Items?ParentId=$tvLib&Recursive=true&IncludeItemTypes=Series") | ConvertFrom-Json
$seriesId = $series.Items[0].Id
GetCase 'GET /Shows/{seriesId}/Seasons?userId=u1' ('/Shows/' + $seriesId + '/Seasons?userId=u1')
$seasons = (& curl.exe -s -H "X-Emby-Token: $Tok" "$Base/Shows/$seriesId/Seasons?userId=u1") | ConvertFrom-Json
$seasonId = $seasons.Items[0].Id
GetCase 'GET /Shows/{seriesId}/Episodes?seasonId=&userId=u1' ('/Shows/' + $seriesId + '/Episodes?seasonId=' + $seasonId + '&userId=u1')

Write-Output ''
Write-Output '===== G. 图片（含 maxWidth / maxHeight）====='
BinCase 'GET /Items/{id}/Images/Primary' ('/Items/' + $movieId + '/Images/Primary')
BinCase 'GET /Items/{id}/Images/Primary?maxWidth=160&maxHeight=240' ('/Items/' + $movieId + '/Images/Primary?maxWidth=160&maxHeight=240')
BinCase 'GET /Items/{id}/Images/Backdrop' ('/Items/' + $movieId + '/Images/Backdrop')
BinCase 'GET /Items/{id}/Images/Backdrop?maxWidth=640' ('/Items/' + $movieId + '/Images/Backdrop?maxWidth=640')
BinCase 'GET /Items/{id}/Images/Thumb' ('/Items/' + $movieId + '/Images/Thumb')
BinCase 'GET /Items/{id}/Images/Logo' ('/Items/' + $movieId + '/Images/Logo')

Write-Output ''
Write-Output '===== H. 播放信息 PlaybackInfo ====='
PostJson 'POST /Items/{普通条目}/PlaybackInfo?UserId=u1' ('/Items/' + $movieId + '/PlaybackInfo?UserId=u1') '{"UserId":"u1"}'
PostJson 'POST /Items/{转码专用条目}/PlaybackInfo?UserId=u1' ('/Items/' + $tcId + '/PlaybackInfo?UserId=u1') '{"UserId":"u1"}'

Write-Output ''
Write-Output '===== I. 视频流 Range（关键验收点）====='
Write-Output ('$ curl -r 0-1023 -D- -o NUL ' + $Base + '/Videos/' + $movieId + '/stream?Static=true&MediaSourceId=' + $movieId + '&api_key=' + $Tok)
& curl.exe -s -r 0-1023 -D $hdr -o NUL ("$Base/Videos/$movieId/stream?Static=true&MediaSourceId=$movieId&api_key=$Tok")
Get-Content $hdr | Where-Object { $_ -match 'HTTP/|Content-Range|Content-Length|Content-Type|Accept-Ranges' } | ForEach-Object { Write-Output ('      ' + $_.Trim()) }
$code = & curl.exe -s -o NUL -w '%{http_code}' -I "$Base/Videos/$movieId/stream?Static=true&api_key=$Tok"
Write-Output ''
Write-Output ('$ curl -I ' + $Base + '/Videos/{id}/stream  -->  HTTP ' + $code)
$full = & curl.exe -s -o NUL -w '%{http_code}|%{size_download}' "$Base/Videos/$movieId/stream?Static=true&api_key=$Tok"
Write-Output ('$ curl -s -o NUL -w "%{http_code}|%{size_download}" .../stream（无 Range，全量）  -->  ' + $full)

Write-Output ''
Write-Output '===== J. HLS 转码（关键验收点）====='
$m3u8Url = "$Base/Videos/$tcId/master.m3u8?MediaSourceId=$tcId&api_key=$Tok"
$code = & curl.exe -s -o $tmp -w '%{http_code}' $m3u8Url
$pl = [System.IO.File]::ReadAllText($tmp)
Write-Output ('$ curl -s ' + $m3u8Url)
Write-Output ('  --> master.m3u8 : HTTP ' + $code + '  len=' + $pl.Length)
Write-Output ('      ' + (Trunc $pl 200))
$firstSeg = ($pl -split "\r?\n" | Where-Object { $_ -and $_ -notmatch '^#' })[0].Trim()
$segUrl = "$Base/Videos/$tcId/$firstSeg"
$segRes = & curl.exe -s -o $tmp -w '%{http_code}|%{content_type}|%{size_download}' $segUrl
Write-Output ('$ curl -s ' + $segUrl)
Write-Output ('  --> 第一个切片 ' + $firstSeg + ' : ' + $segRes + '  (http_code|content_type|size_download)')

Write-Output ''
Write-Output '===== K. 播放进度上报 ====='
$psid = 'evidence-' + [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
$sessJson = '{"ItemId":"' + $movieId + '","PositionTicks":1200000000,"IsPaused":false,"PlayMethod":"DirectStream","PlaySessionId":"' + $psid + '","PlaylistIndex":0,"PlaylistLength":1,"VolumeLevel":80,"CanSeek":true}'
Write-Output ('请求体：' + $sessJson)
PostJson 'POST /Sessions/Playing' '/Sessions/Playing' $sessJson
PostJson 'POST /Sessions/Playing/Progress' '/Sessions/Playing/Progress' $sessJson
PostJson 'POST /Sessions/Playing/Stopped' '/Sessions/Playing/Stopped' $sessJson
Write-Output ''
Write-Output 'state/sessions.jsonl 最后一条：'
$last = Get-Content (Join-Path $Here 'state\sessions.jsonl') -Tail 1 -Encoding UTF8
Write-Output ('      ' + (Trunc $last 420))

Write-Output ''
Write-Output '===== L. 已看 / 收藏 ====='
MethodCase 'POST /Users/u1/PlayedItems/{id}' 'POST' ('/Users/u1/PlayedItems/' + $movieId)
MethodCase 'DELETE /Users/u1/PlayedItems/{id}' 'DELETE' ('/Users/u1/PlayedItems/' + $movieId)
MethodCase 'POST /Users/u1/FavoriteItems/{id}' 'POST' ('/Users/u1/FavoriteItems/' + $movieId)

Write-Output ''
Write-Output '===== M. 局域网地址（设备访问入口）====='
$code = & curl.exe -s -o $tmp -w '%{http_code}' 'http://192.168.1.12:8096/System/Info/Public'
Write-Output '$ curl -s http://192.168.1.12:8096/System/Info/Public'
Write-Output ('  --> HTTP ' + $code)
Body
