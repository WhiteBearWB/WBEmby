'use strict';
// Mock Emby 自测脚本：node smoke.js  （需先启动 server.js）
// 覆盖验收标准 1-7 的全部接口，逐条打印 PASS/FAIL 与关键证据。
const http = require('http');
const fs = require('fs');
const path = require('path');

const HOST = process.env.SMOKE_HOST || '127.0.0.1';
const BASE = 'http://' + HOST + ':8096';
const TOKEN = 'mock-token-123';
const ROOT = __dirname;
const SESSIONS_LOG = path.join(ROOT, 'state', 'sessions.jsonl');

let pass = 0, fail = 0;
const failures = [];

function req(method, p, opts) {
  opts = opts || {};
  const url = p.startsWith('http') ? p : BASE + p;
  return new Promise((resolve, reject) => {
    const u = new URL(url);
    const r = http.request({
      hostname: u.hostname, port: u.port, path: u.pathname + u.search,
      method, headers: Object.assign({ 'X-Emby-Token': TOKEN }, opts.headers || {})
    }, (res) => {
      const chunks = [];
      res.on('data', (d) => chunks.push(d));
      res.on('end', () => {
        const body = Buffer.concat(chunks);
        resolve({ status: res.statusCode, headers: res.headers, body, text: body.toString('utf8') });
      });
    });
    r.on('error', reject);
    if (opts.body) r.write(typeof opts.body === 'string' ? opts.body : JSON.stringify(opts.body));
    r.end();
  });
}

function check(name, cond, detail) {
  if (cond) { pass++; console.log('PASS  ' + name.padEnd(58) + '  ' + (detail || '')); }
  else { fail++; failures.push(name + ' :: ' + (detail || '')); console.log('FAIL  ' + name.padEnd(58) + '  ' + (detail || '')); }
}

function pngSize(buf) {
  if (buf.length < 24) return null;
  return { width: buf.readUInt32BE(16), height: buf.readUInt32BE(20) };
}

function short(s, n) {
  n = n || 160;
  s = String(s).replace(/\s+/g, ' ');
  return s.length > n ? s.slice(0, n) + '...' : s;
}

(async function main() {
  console.log('== Mock Emby 自测 @ ' + BASE + ' ==\n');

  // 1. System/Info/Public（免鉴权）
  let r = await req('GET', '/System/Info/Public', { headers: { 'X-Emby-Token': '' } });
  let info = {};
  try { info = JSON.parse(r.text); } catch (e) {}
  check('1  GET /System/Info/Public (无 token)', r.status === 200 && info.ServerName && info.Version && info.Id && info.StartupWizardCompleted === true,
    'status=' + r.status + ' ' + short(r.text, 150));

  r = await req('GET', '/emby/System/Info/Public', { headers: { 'X-Emby-Token': '' } });
  check('1b GET /emby/System/Info/Public (前缀兼容)', r.status === 200 && JSON.parse(r.text).ServerName,
    'status=' + r.status);

  // 2. 登录
  r = await req('POST', '/Users/AuthenticateByName', { headers: { 'X-Emby-Token': '' }, body: { Username: 'tester', Pw: '123456' } });
  const auth = JSON.parse(r.text || '{}');
  check('2  POST /Users/AuthenticateByName (正确密码)', r.status === 200 && auth.AccessToken === TOKEN && auth.User && auth.User.Id === 'u1' && auth.User.HasPassword === true,
    'status=' + r.status + ' token=' + auth.AccessToken + ' ' + short(r.text, 120));

  r = await req('POST', '/Users/AuthenticateByName', { headers: { 'X-Emby-Token': '' }, body: { Username: 'tester', Pw: 'wrong-password' } });
  check('2b POST /Users/AuthenticateByName (错误密码 → 401)', r.status === 401, 'status=' + r.status + ' ' + short(r.text, 120));

  // 3. 鉴权三种方式
  r = await req('GET', '/Users/u1/Views', { headers: { 'X-Emby-Token': '' } });
  check('3a GET /Users/u1/Views (无 token → 401)', r.status === 401, 'status=' + r.status + ' ' + short(r.text, 120));

  r = await req('GET', '/Users/u1/Views', { headers: { 'X-Emby-Token': TOKEN } });
  const views = JSON.parse(r.text || '{}');
  check('3b GET /Users/u1/Views (X-Emby-Token)', r.status === 200 && views.Items && views.Items.length === 3 && views.TotalRecordCount === 3,
    'status=' + r.status + ' libs=' + (views.Items || []).map((v) => v.Name + '/' + v.CollectionType).join(',') + ' total=' + views.TotalRecordCount);
  check('3c Views 形状 (Type=CollectionFolder)', (views.Items || []).every((v) => v.Type === 'CollectionFolder' && v.Id && v.Id.length === 32),
    short(JSON.stringify(views.Items[0] || {}), 160));

  r = await req('GET', '/Users/u1/Views?api_key=' + TOKEN, { headers: { 'X-Emby-Token': '' } });
  check('3d GET /Users/u1/Views?api_key=', r.status === 200, 'status=' + r.status);

  r = await req('GET', '/Users/u1/Views', { headers: { 'X-Emby-Token': '', 'X-Emby-Authorization': 'MediaBrowser Client="test", Device="pc", DeviceId="d1", Version="1.0", Token="' + TOKEN + '"' } });
  check('3e GET /Users/u1/Views (X-Emby-Authorization Token="")', r.status === 200, 'status=' + r.status);

  r = await req('GET', '/Users/u1/Views', { headers: { 'X-Emby-Token': 'bad-token' } });
  check('3f GET /Users/u1/Views (错误 token → 401)', r.status === 401, 'status=' + r.status);

  // 4. Items 分页 / 过滤 / 搜索 / 排序
  const moviesLib = views.Items.find((v) => v.Name === '电影');
  const tvLib = views.Items.find((v) => v.Name === '剧集');
  const animeLib = views.Items.find((v) => v.Name === '动漫');
  check('4a 三个媒体库存在 (电影/剧集/动漫)', !!moviesLib && !!tvLib && !!animeLib,
    (moviesLib && moviesLib.Id) + ' ' + (tvLib && tvLib.Id) + ' ' + (animeLib && animeLib.Id));

  r = await req('GET', '/Users/u1/Items?ParentId=' + moviesLib.Id + '&Recursive=true&IncludeItemTypes=Movie&SortBy=SortName&SortOrder=Ascending&StartIndex=0&Limit=5');
  const page1 = JSON.parse(r.text || '{}');
  check('4b GET /Users/u1/Items (电影库, Limit=5)', r.status === 200 && page1.TotalRecordCount === 25 && page1.Items.length === 5,
    'status=' + r.status + ' total=' + page1.TotalRecordCount + ' page=' + page1.Items.length + ' first=' + (page1.Items[0] || {}).Name);

  r = await req('GET', '/Users/u1/Items?ParentId=' + moviesLib.Id + '&Recursive=true&IncludeItemTypes=Movie&SortBy=SortName&SortOrder=Ascending&StartIndex=5&Limit=5');
  const page2 = JSON.parse(r.text || '{}');
  const ids1 = page1.Items.map((i) => i.Id).join(',');
  const ids2 = page2.Items.map((i) => i.Id).join(',');
  check('4c 真分页：StartIndex=5 返回不同条目', r.status === 200 && page2.Items.length === 5 && ids1 !== ids2,
    'p1=' + page1.Items.length + ' p2=' + page2.Items.length + ' p2first=' + (page2.Items[0] || {}).Name + ' total=' + page2.TotalRecordCount);

  r = await req('GET', '/Users/u1/Items?Recursive=true&SearchTerm=' + encodeURIComponent('星际'));
  const search = JSON.parse(r.text || '{}');
  check('4d GET /Users/u1/Items?SearchTerm=星际', r.status === 200 && search.TotalRecordCount >= 1 && search.Items.some((i) => i.Name.indexOf('星际') >= 0),
    'status=' + r.status + ' total=' + search.TotalRecordCount + ' hit=' + (search.Items[0] || {}).Name);

  r = await req('GET', '/Users/u1/Items?ParentId=' + moviesLib.Id + '&Recursive=true&IncludeItemTypes=Movie&SortBy=CommunityRating&SortOrder=Descending&Limit=3');
  const byRating = JSON.parse(r.text || '{}').Items.map((i) => i.Name + '(' + i.CommunityRating + ')');
  check('4e SortBy=CommunityRating 降序', r.status === 200 && byRating.length === 3, byRating.join(' > '));

  r = await req('GET', '/Users/u1/Items?ParentId=' + moviesLib.Id + '&Recursive=true&Filters=IsResumable&IncludeItemTypes=Movie');
  const resumables = JSON.parse(r.text || '{}');
  check('4f Filters=IsResumable', r.status === 200 && resumables.TotalRecordCount >= 1, 'total=' + resumables.TotalRecordCount);

  // 5. Resume / Latest
  r = await req('GET', '/Users/u1/Items/Resume');
  const resume = JSON.parse(r.text || '{}');
  const allPos = (resume.Items || []).every((i) => i.UserData.PlaybackPositionTicks > 0);
  check('5a GET /Users/u1/Items/Resume (≥4 条且都有进度)', r.status === 200 && resume.Items.length >= 4 && allPos,
    'status=' + r.status + ' count=' + resume.Items.length + ' ticks=' + resume.Items.slice(0, 3).map((i) => i.UserData.PlaybackPositionTicks).join(','));

  r = await req('GET', '/Users/u1/Items/Latest');
  const latest = JSON.parse(r.text || '[]');
  check('5b GET /Users/u1/Items/Latest (≥12 条)', r.status === 200 && Array.isArray(latest) && latest.length >= 12,
    'status=' + r.status + ' count=' + latest.length + ' first=' + (latest[0] || {}).Name);

  // 6. 详情
  const movieId = page1.Items[0].Id;
  r = await req('GET', '/Users/u1/Items/' + movieId);
  const detail = JSON.parse(r.text || '{}');
  check('6  GET /Users/u1/Items/{id} 详情', r.status === 200 && detail.Id === movieId && detail.Overview && detail.Overview.length > 20 && detail.People && detail.People.length > 0 && detail.RunTimeTicks > 0,
    'status=' + r.status + ' name=' + detail.Name + ' ticks=' + detail.RunTimeTicks + ' people=' + (detail.People || []).length + ' overview=' + short(detail.Overview, 60));

  r = await req('GET', '/Users/u1/Items/' + 'ffffffffffffffffffffffffffffffff');
  check('6b 不存在的 id → 404', r.status === 404, 'status=' + r.status);

  // 7. 剧集季 / 集
  r = await req('GET', '/Users/u1/Items?ParentId=' + tvLib.Id + '&Recursive=true&IncludeItemTypes=Series');
  const seriesList = JSON.parse(r.text || '{}').Items;
  const series = seriesList[0];
  check('7a 剧集库包含 Series', r.status === 200 && series && series.Type === 'Series', 'series=' + (series || {}).Name + ' id=' + (series || {}).Id);

  r = await req('GET', '/Shows/' + series.Id + '/Seasons?userId=u1');
  const seasons = JSON.parse(r.text || '{}');
  check('7b GET /Shows/{id}/Seasons (2 季)', r.status === 200 && seasons.Items.length === 2 && seasons.Items[0].Type === 'Season',
    'status=' + r.status + ' seasons=' + seasons.Items.map((s) => s.Name).join(','));

  const season1 = seasons.Items[0];
  r = await req('GET', '/Shows/' + series.Id + '/Episodes?seasonId=' + season1.Id + '&userId=u1');
  const eps = JSON.parse(r.text || '{}');
  const epOk = (eps.Items || []).every((e) => e.IndexNumber > 0 && e.ParentIndexNumber > 0 && e.UserData && e.SeriesName);
  check('7c GET /Shows/{id}/Episodes?seasonId= (6 集)', r.status === 200 && eps.Items.length === 6 && epOk,
    'status=' + r.status + ' count=' + eps.Items.length + ' ' + eps.Items.slice(0, 2).map((e) => 'S' + e.ParentIndexNumber + 'E' + e.IndexNumber + ' ' + e.Name).join(' | '));

  r = await req('GET', '/Shows/' + series.Id + '/Episodes?userId=u1');
  check('7d GET /Shows/{id}/Episodes (不传 seasonId → 12 集)', r.status === 200 && JSON.parse(r.text).Items.length === 12,
    'total=' + JSON.parse(r.text).TotalRecordCount);

  // 8. 图片
  r = await req('GET', '/Items/' + movieId + '/Images/Primary', { headers: { 'X-Emby-Token': '' } });
  const ps = pngSize(r.body);
  check('8a GET /Items/{id}/Images/Primary (PNG 320x480)', r.status === 200 && /image\/png/.test(r.headers['content-type']) && ps && ps.width === 320 && ps.height === 480,
    'status=' + r.status + ' ' + r.headers['content-type'] + ' ' + (ps ? ps.width + 'x' + ps.height : '?') + ' ' + r.body.length + 'B');

  r = await req('GET', '/Items/' + movieId + '/Images/Primary?maxWidth=160&maxHeight=240', { headers: { 'X-Emby-Token': '' } });
  const ps2 = pngSize(r.body);
  check('8b Primary?maxWidth=160&maxHeight=240 → 160x240', r.status === 200 && ps2 && ps2.width === 160 && ps2.height === 240,
    'status=' + r.status + ' ' + (ps2 ? ps2.width + 'x' + ps2.height : '?') + ' ' + r.body.length + 'B');

  r = await req('GET', '/Items/' + movieId + '/Images/Backdrop?maxHeight=200', { headers: { 'X-Emby-Token': '' } });
  const ps3 = pngSize(r.body);
  check('8c Backdrop?maxHeight=200 → 356x200', r.status === 200 && ps3 && ps3.width === 356 && ps3.height === 200,
    'status=' + r.status + ' ' + (ps3 ? ps3.width + 'x' + ps3.height : '?'));

  r = await req('GET', '/Items/' + movieId + '/Images/Backdrop/0/1280/720', { headers: { 'X-Emby-Token': '' } });
  check('8d Backdrop 带 index/宽高路径段', r.status === 200 && /image\/png/.test(r.headers['content-type']), 'status=' + r.status + ' ' + r.headers['content-type']);

  r = await req('GET', '/Items/' + movieId + '/Images/Thumb', { headers: { 'X-Emby-Token': '' } });
  check('8e /Images/Thumb', r.status === 200 && /image\/png/.test(r.headers['content-type']), 'status=' + r.status);

  r = await req('GET', '/Items/' + movieId + '/Images/Logo', { headers: { 'X-Emby-Token': '' } });
  check('8f /Images/Logo', r.status === 200 && /image\/png/.test(r.headers['content-type']), 'status=' + r.status + ' bytes=' + r.body.length);

  // 9. PlaybackInfo
  r = await req('POST', '/Items/' + movieId + '/PlaybackInfo?UserId=u1', { body: { UserId: 'u1' } });
  const pi = JSON.parse(r.text || '{}');
  const ms = (pi.MediaSources || [])[0] || {};
  check('9a POST /Items/{id}/PlaybackInfo (普通条目可直连)', r.status === 200 && ms.SupportsDirectPlay === true && ms.DirectStreamUrl && ms.RunTimeTicks > 0 && ms.MediaStreams.length === 2 && pi.PlaySessionId,
    'status=' + r.status + ' PlaySessionId=' + pi.PlaySessionId + ' direct=' + ms.SupportsDirectPlay + ' streams=' + ms.MediaStreams.length);

  r = await req('GET', '/Users/u1/Items?Recursive=true&SearchTerm=' + encodeURIComponent('转码'));
  const tcItem = JSON.parse(r.text || '{}').Items[0];
  r = await req('POST', '/Items/' + tcItem.Id + '/PlaybackInfo?UserId=u1', { body: {} });
  const tpi = JSON.parse(r.text || '{}');
  const tms = (tpi.MediaSources || [])[0] || {};
  check('9b 转码专用条目 SupportsDirectPlay=false + TranscodingUrl 指向 HLS', r.status === 200 && tms.SupportsDirectPlay === false && /master\.m3u8/.test(tms.TranscodingUrl || ''),
    'name=' + tcItem.Name + ' directplay=' + tms.SupportsDirectPlay + ' url=' + short(tms.TranscodingUrl, 120));

  // 10. 视频流 Range
  r = await req('HEAD', '/Videos/' + movieId + '/stream?Static=true&MediaSourceId=' + movieId + '&api_key=' + TOKEN, { headers: { 'X-Emby-Token': '' } });
  check('10a HEAD /Videos/{id}/stream', r.status === 200 && /bytes/.test(r.headers['accept-ranges'] || '') && Number(r.headers['content-length']) > 0,
    'status=' + r.status + ' len=' + r.headers['content-length'] + ' accept-ranges=' + r.headers['accept-ranges'] + ' type=' + r.headers['content-type']);

  r = await req('GET', '/Videos/' + movieId + '/stream?Static=true', { headers: { 'X-Emby-Token': '', Range: 'bytes=0-1023' } });
  check('10b GET stream Range bytes=0-1023 → 206', r.status === 206 && /^bytes 0-1023\/\d+$/.test(r.headers['content-range'] || '') && r.body.length === 1024,
    'status=' + r.status + ' Content-Range=' + r.headers['content-range'] + ' got=' + r.body.length + 'B');

  const sizeFull = Number((await req('HEAD', '/Videos/' + movieId + '/stream?Static=true', { headers: { 'X-Emby-Token': '' } })).headers['content-length']);
  r = await req('GET', '/Videos/' + movieId + '/stream?Static=true&MediaSourceId=' + movieId + '&api_key=' + TOKEN, { headers: { 'X-Emby-Token': '', Range: 'bytes=1024-' } });
  check('10c GET stream Range bytes=1024- （开区间到末尾）', r.status === 206 && r.body.length === sizeFull - 1024,
    'status=' + r.status + ' Content-Range=' + r.headers['content-range'] + ' got=' + r.body.length);

  r = await req('GET', '/Videos/' + movieId + '/stream?Static=true', { headers: { 'X-Emby-Token': '', Range: 'bytes=' + sizeFull + '-' } });
  check('10d 越界 Range → 416', r.status === 416, 'status=' + r.status + ' Content-Range=' + r.headers['content-range']);

  // 11. HLS
  r = await req('GET', '/Videos/' + movieId + '/master.m3u8?MediaSourceId=' + movieId + '&api_key=' + TOKEN, { headers: { 'X-Emby-Token': '' } });
  const pl = r.text;
  const segs = pl.split('\n').map((l) => l.trim()).filter((l) => l && !l.startsWith('#'));
  check('11a GET /Videos/{id}/master.m3u8', r.status === 200 && /#EXTM3U/.test(pl) && segs.length > 0,
    'status=' + r.status + ' type=' + r.headers['content-type'] + ' segments=' + segs.length + ' first=' + segs[0]);

  r = await req('GET', '/Videos/' + movieId + '/' + segs[0], { headers: { 'X-Emby-Token': '' } });
  check('11b GET 第一个 .ts 切片', r.status === 200 && r.body.length > 0 && /mp2t/.test(r.headers['content-type']),
    'status=' + r.status + ' seg=' + segs[0] + ' bytes=' + r.body.length + ' type=' + r.headers['content-type']);

  // 12. 播放进度上报
  const before = fs.existsSync(SESSIONS_LOG) ? fs.readFileSync(SESSIONS_LOG, 'utf8').trim().split('\n').filter(Boolean).length : 0;
  const reportId = tcItem.Id;
  r = await req('POST', '/Sessions/Playing', { body: { ItemId: reportId, PositionTicks: 1200000000, IsPaused: false, PlayMethod: 'DirectStream', PlaySessionId: 'smoke-' + Date.now(), CanSeek: true, VolumeLevel: 80, PlaylistIndex: 0, PlaylistLength: 1 } });
  check('12a POST /Sessions/Playing → 200 空体', r.status === 200 && r.body.length === 0, 'status=' + r.status + ' bodyLen=' + r.body.length);

  r = await req('POST', '/Sessions/Playing/Progress', { body: { ItemId: reportId, PositionTicks: 1260000000, IsPaused: true, PlayMethod: 'DirectStream', PlaySessionId: 'smoke-1' } });
  check('12b POST /Sessions/Playing/Progress → 200', r.status === 200, 'status=' + r.status);

  r = await req('POST', '/Sessions/Playing/Stopped', { body: { ItemId: reportId, PositionTicks: 1300000000, PlayMethod: 'DirectStream', PlaySessionId: 'smoke-1' } });
  check('12c POST /Sessions/Playing/Stopped → 200', r.status === 200, 'status=' + r.status);

  const lines = fs.existsSync(SESSIONS_LOG) ? fs.readFileSync(SESSIONS_LOG, 'utf8').trim().split('\n').filter(Boolean) : [];
  const last = lines.length ? JSON.parse(lines[lines.length - 1]) : {};
  const rec = lines.map((l) => JSON.parse(l)).reverse().find((x) => x.ItemId === reportId && x.PositionTicks === 1200000000);
  check('12d state/sessions.jsonl 追加了上报记录', lines.length >= before + 3 && !!rec && rec.IsPaused === false && rec.PlayMethod === 'DirectStream',
    'lines ' + before + '→' + lines.length + ' last=' + short(JSON.stringify(last), 200));

  // 13. 已看 / 收藏
  r = await req('POST', '/Users/u1/PlayedItems/' + movieId);
  check('13a POST /Users/u1/PlayedItems/{id}', r.status === 200 && JSON.parse(r.text).Played === true, 'status=' + r.status + ' ' + short(r.text, 120));

  r = await req('DELETE', '/Users/u1/PlayedItems/' + movieId);
  check('13b DELETE /Users/u1/PlayedItems/{id}', r.status === 200 && JSON.parse(r.text).Played === false, 'status=' + r.status + ' ' + short(r.text, 120));

  r = await req('POST', '/Users/u1/FavoriteItems/' + movieId);
  check('13c POST /Users/u1/FavoriteItems/{id}', r.status === 200 && JSON.parse(r.text).IsFavorite === true, 'status=' + r.status + ' ' + short(r.text, 120));

  r = await req('GET', '/Users/u1/Items/' + movieId);
  check('13d 收藏状态已持久（读回详情）', JSON.parse(r.text).UserData.IsFavorite === true, 'IsFavorite=true');

  // 14. 局域网可达
  try {
    r = await req('GET', 'http://192.168.1.12:8096/System/Info/Public', { headers: { 'X-Emby-Token': '' } });
    check('14 GET http://192.168.1.12:8096/System/Info/Public (局域网)', r.status === 200 && JSON.parse(r.text).ServerName,
      'status=' + r.status + ' ' + short(r.text, 100));
  } catch (e) {
    check('14 GET http://192.168.1.12:8096/System/Info/Public (局域网)', false, e.message);
  }

  // 15. 未实现路由
  r = await req('GET', '/NoSuchRoute');
  check('15 未实现路由 → 404 + JSON', r.status === 404 && JSON.parse(r.text).statusCode === 404, 'status=' + r.status + ' ' + short(r.text, 100));

  console.log('\n== ' + pass + ' passed, ' + fail + ' failed ==');
  if (fail) {
    console.log('\n失败项：');
    for (const f of failures) console.log('  - ' + f);
    process.exit(1);
  }
})().catch((e) => {
  console.error('自测脚本异常：', e);
  process.exit(1);
});
