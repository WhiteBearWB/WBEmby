'use strict';
/**
 * Mock Emby 服务器 —— 零外部依赖（仅 Node 内置模块）
 *   node tools/mock-emby/server.js
 * 监听 0.0.0.0:8096，同时接受 /emby/xxx 与 /xxx 两种前缀。
 */
const http = require('http');
const fs = require('fs');
const os = require('os');
const path = require('path');
const crypto = require('crypto');
const { spawn } = require('child_process');
const catalog = require('./lib/catalog');
const { ensureAssets, FFMPEG, IMAGES, MEDIA, HLS } = require('./gen-assets');

const PORT = Number(process.env.MOCK_EMBY_PORT || 8096);
const HOST = process.env.MOCK_EMBY_HOST || '0.0.0.0';
const ROOT = __dirname;
const STATE_DIR = path.join(ROOT, 'state');
const SESSIONS_LOG = path.join(STATE_DIR, 'sessions.jsonl');
const CACHE_DIR = path.join(IMAGES, 'cache');
const SAMPLE_MP4 = path.join(MEDIA, 'sample.mp4');
const HLS_PLAYLIST = path.join(HLS, 'sample.m3u8');

const CORS = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Methods': 'GET, POST, DELETE, HEAD, OPTIONS',
  'Access-Control-Allow-Headers': 'Content-Type, X-Emby-Token, X-Emby-Authorization, Authorization, X-Emby-Device-Id, X-Emby-Device-Name, X-Emby-Client, X-Emby-Client-Version, Range',
  'Access-Control-Expose-Headers': 'Content-Range, Content-Length, Accept-Ranges, X-Emby-Session-Id'
};

// ---------------------------------------------------------------- 工具
function log() {
  console.log.apply(console, ['[mock-emby]'].concat(Array.from(arguments)));
}

function sendJson(res, status, obj, extraHeaders) {
  const body = Buffer.from(JSON.stringify(obj), 'utf8');
  res.writeHead(status, Object.assign({
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': body.length
  }, CORS, extraHeaders || {}));
  res.end(body);
}

function sendEmpty(res, status, extraHeaders) {
  res.writeHead(status, Object.assign({ 'Content-Length': 0 }, CORS, extraHeaders || {}));
  res.end();
}

function sendError(res, status, message, code) {
  sendJson(res, status, {
    error: code || (status === 401 ? 'Unauthorized' : 'NotFound'),
    message: message || '',
    statusCode: status
  });
}

function readBody(req) {
  return new Promise((resolve) => {
    const chunks = [];
    let size = 0;
    req.on('data', (d) => {
      size += d.length;
      if (size <= 2 * 1024 * 1024) chunks.push(d);
    });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', () => resolve(''));
  });
}

function parseJson(text) {
  if (!text) return {};
  try { return JSON.parse(text); } catch (e) { return {}; }
}

function splitCsv(v) {
  if (!v) return [];
  return String(v).split(',').map((s) => s.trim()).filter(Boolean);
}

function dto(item) {
  const out = {};
  for (const k of Object.keys(item)) {
    if (k.charCodeAt(0) === 95 /* _ */) continue;
    out[k] = item[k];
  }
  return out;
}

function copyUserData(item) {
  return Object.assign({}, item.UserData);
}

// ---------------------------------------------------------------- 鉴权
function extractToken(req, url) {
  const header = req.headers['x-emby-token'];
  if (header && String(header).trim()) return String(header).trim();
  const q = url.searchParams.get('api_key') || url.searchParams.get('ApiKey') || url.searchParams.get('apikey');
  if (q && q.trim()) return q.trim();
  const auth = req.headers['x-emby-authorization'] || req.headers['authorization'];
  if (auth) {
    const m = /Token\s*=\s*"([^"]*)"/i.exec(auth) || /Token\s*=\s*([^,;\s]+)/i.exec(auth);
    if (m) return m[1].trim();
  }
  return null;
}

function isAuthorized(req, url) {
  const token = extractToken(req, url);
  return !!token && token === catalog.TOKEN;
}

// ---------------------------------------------------------------- 查询与过滤
const LIBRARY_IDS = new Set(catalog.LIBRARIES.map((l) => l.Id));

function childrenOf(parentId) {
  return catalog.ITEMS.filter((i) => i.ParentId === parentId);
}

function subtreeOf(parentId) {
  const out = [];
  const stack = [parentId];
  const guard = new Set();
  while (stack.length) {
    const pid = stack.shift();
    if (guard.has(pid)) continue;
    guard.add(pid);
    for (const it of catalog.ITEMS) {
      if (it.ParentId === pid) {
        out.push(it);
        if (it.Type === 'Series' || it.Type === 'Season') stack.push(it.Id);
      }
    }
  }
  return out;
}

function topLevel() {
  return catalog.ITEMS.filter((i) => LIBRARY_IDS.has(i.ParentId));
}

function matchSearch(item, term) {
  if (!term) return true;
  const t = term.toLowerCase();
  const hay = [item.Name, item.SeriesName, item.Overview, (item.Genres || []).join(' '),
    item.ProductionYear ? String(item.ProductionYear) : ''].filter(Boolean).join(' ').toLowerCase();
  return hay.indexOf(t) >= 0;
}

function matchFilters(item, filters) {
  if (!filters.length) return true;
  for (const f of filters) {
    const ud = item.UserData || {};
    switch (f) {
      case 'IsPlayed': if (!ud.Played) return false; break;
      case 'IsUnplayed': if (ud.Played) return false; break;
      case 'IsFavorite': if (!ud.IsFavorite) return false; break;
      case 'IsResumable': if (!(ud.PlaybackPositionTicks > 0)) return false; break;
      case 'IsFolder': if (!item.IsFolder) return false; break;
      case 'IsNotFolder': if (item.IsFolder) return false; break;
      default: break;
    }
  }
  return true;
}

function sortItems(items, sortBy, sortOrder) {
  const field = (splitCsv(sortBy)[0] || 'SortName');
  const dir = String(sortOrder || 'Ascending').toLowerCase() === 'descending' ? -1 : 1;
  if (/^random$/i.test(field)) {
    const arr = items.slice();
    for (let i = arr.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1));
      const t = arr[i]; arr[i] = arr[j]; arr[j] = t;
    }
    return arr;
  }
  const keyOf = (it) => {
    switch (field) {
      case 'DateCreated':
      case 'PremiereDate': return it[field] || '';
      case 'ProductionYear': return it.ProductionYear || 0;
      case 'CommunityRating': return it.CommunityRating || 0;
      case 'CriticRating': return it.CriticRating || 0;
      case 'Runtime': return it.RunTimeTicks || 0;
      case 'PlayCount': return (it.UserData && it.UserData.PlayCount) || 0;
      case 'AirTime':
      case 'SortName':
      default: return it.SortName || it.Name || '';
    }
  };
  return items.slice().sort((a, b) => {
    const ka = keyOf(a);
    const kb = keyOf(b);
    let cmp;
    if (typeof ka === 'number' && typeof kb === 'number') cmp = ka - kb;
    else cmp = String(ka).localeCompare(String(kb), 'zh-Hans-CN');
    if (cmp === 0) cmp = String(a.Id).localeCompare(String(b.Id));
    return cmp * dir;
  });
}

function queryItems(params, forcedBase) {
  const recursive = String(params.Recursive || '').toLowerCase() === 'true';
  const parentId = params.ParentId || params.parentId || null;
  const includeTypes = splitCsv(params.IncludeItemTypes);
  const excludeTypes = splitCsv(params.ExcludeItemTypes);
  const filters = splitCsv(params.Filters);
  const searchTerm = (params.SearchTerm || params.searchTerm || '').trim();
  const ids = splitCsv(params.Ids);

  let base;
  if (ids.length) base = ids.map((id) => catalog.byId.get(id)).filter(Boolean);
  else if (forcedBase) base = forcedBase;
  else if (parentId) base = recursive ? subtreeOf(parentId) : childrenOf(parentId);
  else base = topLevel();

  let items = base.filter((it) => {
    if (includeTypes.length && includeTypes.indexOf(it.Type) < 0) return false;
    if (excludeTypes.length && excludeTypes.indexOf(it.Type) >= 0) return false;
    if (!matchSearch(it, searchTerm)) return false;
    if (!matchFilters(it, filters)) return false;
    if (params.IsMovie === 'true' && it.Type !== 'Movie') return false;
    if (params.IsSeries === 'true' && it.Type !== 'Series') return false;
    if (params.MinCommunityRating && Number(it.CommunityRating || 0) < Number(params.MinCommunityRating)) return false;
    if (params.Years) {
      const years = splitCsv(params.Years).map(Number);
      if (years.length && years.indexOf(Number(it.ProductionYear)) < 0) return false;
    }
    if (params.Genres) {
      const want = splitCsv(params.Genres);
      const have = it.Genres || [];
      if (want.length && !want.some((g) => have.indexOf(g) >= 0)) return false;
    }
    return true;
  });

  items = sortItems(items, params.SortBy, params.SortOrder);

  const total = items.length;
  const startIndex = Math.max(0, parseInt(params.StartIndex || '0', 10) || 0);
  const rawLimit = params.Limit === undefined ? NaN : parseInt(params.Limit, 10);
  const limit = Number.isFinite(rawLimit) && rawLimit > 0 ? rawLimit : total;
  const page = items.slice(startIndex, startIndex + limit);
  return { Items: page.map(dto), TotalRecordCount: total, StartIndex: startIndex };
}

// ---------------------------------------------------------------- 媒体源
function fileSizeOf(p) {
  try { return fs.statSync(p).size; } catch (e) { return 0; }
}

function mediaSourceFor(item, apiKey, playSessionId) {
  const id = item.Id;
  const supportsDirectPlay = item.SupportsDirectPlay !== false;
  const size = fileSizeOf(SAMPLE_MP4);
  const qs = 'api_key=' + encodeURIComponent(apiKey || catalog.TOKEN) + '&MediaSourceId=' + id +
    '&PlaySessionId=' + encodeURIComponent(playSessionId || '');
  return {
    Protocol: 'File',
    Id: id,
    Path: SAMPLE_MP4,
    Type: 'Default',
    Container: 'mp4',
    Size: size,
    Name: item.Name,
    IsRemote: false,
    ReadAtNativeFramerate: false,
    SupportsDirectPlay: supportsDirectPlay,
    SupportsDirectStream: true,
    SupportsTranscoding: true,
    SupportsProbing: false,
    RequiresOpening: false,
    RequiresClosing: false,
    RequiresLooping: false,
    IsInfiniteStream: false,
    RunTimeTicks: catalog.MEDIA_TICKS,
    ETag: catalog.md5(id + '-' + size),
    DirectStreamUrl: '/videos/' + id + '/stream?Static=true&' + qs,
    TranscodingUrl: '/videos/' + id + '/master.m3u8?' + qs +
      '&VideoCodec=h264&AudioCodec=aac&VideoBitrate=3500000&AudioBitrate=128000&MaxWidth=1920&MaxHeight=1080' +
      '&TranscodingContainer=ts&TranscodingProtocol=hls&SegmentContainer=ts',
    TranscodingSubProtocol: 'hls',
    TranscodingContainer: 'ts',
    DefaultAudioStreamIndex: 1,
    DefaultVideoStreamIndex: 0,
    MediaStreams: [
      {
        Type: 'Video', Codec: 'h264', Language: 'chi', IsInterlaced: false,
        BitRate: 3500000, Width: 1920, Height: 1080, AverageFrameRate: 30,
        RealFrameRate: 30, Profile: 'High', Level: 40, PixelFormat: 'yuv420p',
        IsDefault: true, Index: 0, IsExternal: false, DeliveryMethod: 'Encode',
        DeliveryUrl: '/videos/' + id + '/stream?Static=true&' + qs + '&MediaSourceId=' + id,
        IsTextSubtitleStream: false, SupportsExternalStream: true
      },
      {
        Type: 'Audio', Codec: 'aac', Language: 'chi', IsInterlaced: false,
        Channels: 2, SampleRate: 48000, BitRate: 128000, IsDefault: true,
        Index: 1, IsExternal: false, DeliveryMethod: 'Encode',
        DeliveryUrl: '/videos/' + id + '/stream?Static=true&' + qs,
        IsTextSubtitleStream: false, SupportsExternalStream: false
      }
    ]
  };
}

// ---------------------------------------------------------------- 图片
function readPngSize(file) {
  try {
    const fd = fs.openSync(file, 'r');
    const buf = Buffer.alloc(26);
    fs.readSync(fd, buf, 0, 26, 0);
    fs.closeSync(fd);
    if (buf[1] !== 0x50 || buf[2] !== 0x4e || buf[3] !== 0x47) return null;
    return { width: buf.readUInt32BE(16), height: buf.readUInt32BE(20) };
  } catch (e) { return null; }
}

function imageFileFor(item, type) {
  const t = String(type || 'Primary').toLowerCase();
  switch (t) {
    case 'primary':
    case 'poster':
      return item._imgPrimary || 'logo.png';
    case 'backdrop':
    case 'thumb':
    case 'background':
      return item._imgBackdrop || item._imgPrimary || 'logo.png';
    case 'logo':
      return 'logo.png';
    case 'banner':
      return item._imgPrimary || 'logo.png';
    case 'art':
      return item._imgBackdrop || 'logo.png';
    default:
      return item._imgPrimary || 'logo.png';
  }
}

const resizeCache = new Map();

function resizeTo(srcFile, maxWidth, maxHeight) {
  const src = readPngSize(srcFile);
  if (!src) return Promise.reject(new Error('not a png'));
  let w = src.width;
  let h = src.height;
  if (maxWidth > 0 && maxHeight > 0) {
    const scale = Math.min(maxWidth / src.width, maxHeight / src.height);
    w = Math.round(src.width * scale);
    h = Math.round(src.height * scale);
  } else if (maxWidth > 0) {
    w = maxWidth;
    h = Math.round(src.height * (maxWidth / src.width));
  } else if (maxHeight > 0) {
    h = maxHeight;
    w = Math.round(src.width * (maxHeight / src.height));
  }
  w = Math.max(2, Math.min(w, 4000));
  h = Math.max(2, Math.min(h, 4000));
  if (w === src.width && h === src.height) return Promise.resolve(srcFile);

  const out = path.join(CACHE_DIR, path.basename(srcFile, '.png') + '-' + w + 'x' + h + '.png');
  if (resizeCache.has(out)) return resizeCache.get(out);
  const p = new Promise((resolve, reject) => {
    fs.mkdirSync(CACHE_DIR, { recursive: true });
    const child = spawn(FFMPEG, ['-y', '-hide_banner', '-loglevel', 'error', '-i', srcFile,
      '-vf', 'scale=' + w + ':' + h, '-frames:v', '1', out], { windowsHide: true });
    let err = '';
    child.stderr.on('data', (d) => { err += d.toString(); });
    child.on('error', reject);
    child.on('close', (code) => {
      if (code === 0 && fs.existsSync(out)) resolve(out);
      else reject(new Error('ffmpeg resize failed: ' + err.slice(-400)));
    });
  }).catch((e) => {
    resizeCache.delete(out);
    throw e;
  });
  resizeCache.set(out, p);
  return p;
}

// ---------------------------------------------------------------- 静态/Range
function serveFileRange(req, res, filePath, contentType, extraHeaders) {
  let stat;
  try { stat = fs.statSync(filePath); } catch (e) {
    return sendError(res, 404, 'media not found: ' + path.basename(filePath), 'NotFound');
  }
  const total = stat.size;
  const headers = Object.assign({
    'Content-Type': contentType,
    'Accept-Ranges': 'bytes',
    'Cache-Control': 'no-cache',
    'Last-Modified': stat.mtime.toUTCString()
  }, CORS, extraHeaders || {});
  const rangeHeader = req.headers.range;

  if (rangeHeader) {
    const m = /^bytes=\s*(\d*)\s*-\s*(\d*)\s*$/.exec(String(rangeHeader).trim());
    if (m && (m[1] !== '' || m[2] !== '')) {
      let start, end;
      if (m[1] === '') {
        const suffix = parseInt(m[2], 10);
        start = Math.max(0, total - suffix);
        end = total - 1;
      } else {
        start = parseInt(m[1], 10);
        end = m[2] === '' ? total - 1 : Math.min(parseInt(m[2], 10), total - 1);
      }
      if (!(start >= 0) || start >= total || start > end) {
        headers['Content-Range'] = 'bytes */' + total;
        headers['Content-Length'] = 0;
        res.writeHead(416, headers);
        return res.end();
      }
      headers['Content-Range'] = 'bytes ' + start + '-' + end + '/' + total;
      headers['Content-Length'] = end - start + 1;
      res.writeHead(206, headers);
      if (req.method === 'HEAD') return res.end();
      const stream = fs.createReadStream(filePath, { start, end });
      stream.on('error', () => res.destroy());
      return stream.pipe(res);
    }
  }

  headers['Content-Length'] = total;
  res.writeHead(200, headers);
  if (req.method === 'HEAD') return res.end();
  const stream = fs.createReadStream(filePath);
  stream.on('error', () => res.destroy());
  stream.pipe(res);
}

// ---------------------------------------------------------------- 会话上报落盘
function appendSession(route, body) {
  const record = {
    ts: new Date().toISOString(),
    route: route,
    SessionId: body.SessionId || body.PlaySessionId || null,
    PlaySessionId: body.PlaySessionId || null,
    UserId: body.UserId || null,
    ItemId: body.ItemId || null,
    ItemName: body.ItemName || (body.ItemId && catalog.byId.get(body.ItemId) ? catalog.byId.get(body.ItemId).Name : null),
    PositionTicks: body.PositionTicks === undefined ? null : body.PositionTicks,
    PlaybackPositionTicks: body.PositionTicks === undefined ? null : body.PositionTicks,
    IsPaused: body.IsPaused === undefined ? null : body.IsPaused,
    PlayMethod: body.PlayMethod || null,
    MediaSourceId: body.MediaSourceId || null,
    IsMuted: body.IsMuted === undefined ? undefined : body.IsMuted,
    VolumeLevel: body.VolumeLevel === undefined ? undefined : body.VolumeLevel,
    RepeatMode: body.RepeatMode || undefined,
    PlaylistIndex: body.PlaylistIndex === undefined ? undefined : body.PlaylistIndex,
    PlaylistLength: body.PlaylistLength === undefined ? undefined : body.PlaylistLength,
    Body: body
  };
  fs.mkdirSync(STATE_DIR, { recursive: true });
  fs.appendFileSync(SESSIONS_LOG, JSON.stringify(record) + '\n', 'utf8');
  return record;
}

// ---------------------------------------------------------------- 路由
function buildRoutes() {
  const routes = [];
  const add = (method, re, opts, handler) => routes.push({ method, re, auth: opts.auth !== false, handler });

  // --- 公共 ---
  add('GET', /^\/health$/, { auth: false }, (ctx) => {
    sendJson(ctx.res, 200, {
      ok: true, server: 'mock-emby', items: catalog.ITEMS.length,
      images: fs.existsSync(IMAGES) ? fs.readdirSync(IMAGES).length : 0,
      sampleMp4: fileSizeOf(SAMPLE_MP4), time: new Date().toISOString()
    });
  });

  add('GET', /^\/system\/info\/public$/i, { auth: false }, (ctx) => {
    sendJson(ctx.res, 200, {
      ServerName: 'WhiteBear Mock Emby',
      Version: '4.8.0.0',
      ProductName: 'Emby Server',
      Id: catalog.SERVER_ID,
      StartupWizardCompleted: true,
      OperatingSystem: 'Windows',
      LocalAddress: 'http://' + (ctx.lanIp || '127.0.0.1') + ':' + PORT,
      OperatingSystemDisplayName: 'Windows',
      HasPendingRestart: false,
      IsShuttingDown: false,
      SupportsLibraryMonitor: true,
      WebSocketPortNumber: PORT,
      CanSelfRestart: false,
      CanLaunchWebBrowser: false,
      ProgramDataPath: ROOT,
      ItemsByNamePath: path.join(ROOT, 'images'),
      CachePath: path.join(ROOT, 'state'),
      LogPath: path.join(ROOT, 'state'),
      InternalMetadataPath: path.join(ROOT, 'state'),
      TranscodingTempPath: path.join(ROOT, 'state'),
      HasUpdateAvailable: false,
      EncoderLocationType: 'System',
      SystemUpdateLevel: 'Release',
      HttpServerPortNumber: PORT,
      HttpsPortNumber: PORT,
      SupportsHttps: false
    });
  });

  add('GET', /^\/system\/info$/i, { auth: false }, (ctx) => {
    sendJson(ctx.res, 200, {
      ServerName: 'WhiteBear Mock Emby',
      Version: '4.8.0.0',
      Id: catalog.SERVER_ID,
      OperatingSystem: 'Windows',
      OperatingSystemDisplayName: 'Windows',
      HttpServerPortNumber: PORT,
      StartupWizardCompleted: true,
      HasPendingRestart: false,
      IsShuttingDown: false,
      CanSelfRestart: false,
      CanLaunchWebBrowser: false,
      ProgramDataPath: ROOT,
      ItemsByNamePath: path.join(ROOT, 'images'),
      CachePath: path.join(ROOT, 'state'),
      LogPath: path.join(ROOT, 'state'),
      InternalMetadataPath: path.join(ROOT, 'state'),
      TranscodingTempPath: path.join(ROOT, 'state')
    });
  });

  add('POST', /^\/users\/authenticatebyname$/i, { auth: false }, (ctx) => {
    const b = ctx.body || {};
    const username = b.Username || b.username || '';
    const pw = b.Pw === undefined ? (b.Password === undefined ? '' : String(b.Password)) : String(b.Pw);
    const okPw = pw === catalog.PASSWORD || pw.toLowerCase() === catalog.PASSWORD_MD5 ||
      catalog.md5(pw).toLowerCase() === catalog.PASSWORD_MD5;
    if (!username || !okPw) {
      return sendError(ctx.res, 401, '用户名或密码错误（Mock 服务器密码固定为 123456）', 'Unauthorized');
    }
    const user = Object.assign({}, catalog.USER, { Name: username });
    sendJson(ctx.res, 200, {
      User: user,
      SessionInfo: {
        PlayState: { CanSeek: true, IsPaused: false, IsMuted: false, RepeatMode: 'RepeatNone', PlaybackRate: 1, VolumeLevel: 100, PositionTicks: 0 },
        AdditionalUsers: [],
        Capabilities: {
          PlayableMediaTypes: ['Audio', 'Video'],
          SupportedCommands: ['MoveUp', 'MoveDown', 'VolumeUp', 'VolumeDown', 'ToggleMute', 'SetVolume', 'SetAudioStreamIndex', 'SetSubtitleStreamIndex', 'PlayPause', 'Play', 'Pause', 'Stop', 'Seek'],
          SupportsMediaControl: true,
          SupportsPersistentIdentifier: true,
          SupportsSync: false
        },
        RemoteEndPoint: ctx.req.socket.remoteAddress || '0.0.0.0',
        Id: crypto.randomUUID(),
        UserId: user.Id,
        UserName: user.Name,
        DeviceId: (ctx.req.headers['x-emby-device-id'] || 'mock-device'),
        DeviceName: (ctx.req.headers['x-emby-device-name'] || 'Mock Device'),
        Client: (ctx.req.headers['x-emby-client'] || 'Mock Client'),
        ApplicationVersion: (ctx.req.headers['x-emby-client-version'] || '1.0.0'),
        LastActivityDate: new Date().toISOString(),
        ServerId: catalog.SERVER_ID
      },
      AccessToken: catalog.TOKEN,
      ServerId: catalog.SERVER_ID
    });
  });

  // --- 用户 ---
  add('GET', /^\/users\/(me|[^/]+)$/i, {}, (ctx) => {
    const uid = ctx.m[1];
    if (uid !== 'me' && uid !== catalog.USER.Id) return sendError(ctx.res, 404, '用户不存在');
    sendJson(ctx.res, 200, catalog.USER);
  });

  add('GET', /^\/users\/([^/]+)\/views$/i, {}, (ctx) => {
    const views = catalog.VIEWS.map(dto);
    sendJson(ctx.res, 200, { Items: views, TotalRecordCount: views.length, StartIndex: 0 });
  });

  add('GET', /^\/users\/([^/]+)\/items\/resume$/i, {}, (ctx) => {
    const limit = parseInt(ctx.url.searchParams.get('Limit') || '20', 10) || 20;
    const items = catalog.ITEMS
      .filter((it) => it.UserData && it.UserData.PlaybackPositionTicks > 0)
      .sort((a, b) => (b.UserData.PlaybackPositionTicks || 0) - (a.UserData.PlaybackPositionTicks || 0))
      .slice(0, limit)
      .map(dto);
    sendJson(ctx.res, 200, { Items: items, TotalRecordCount: items.length, StartIndex: 0 });
  });

  add('GET', /^\/users\/([^/]+)\/items\/latest$/i, {}, (ctx) => {
    const q = Object.fromEntries(ctx.url.searchParams.entries());
    const limit = q.Limit === undefined ? 20 : (parseInt(q.Limit, 10) || 20);
    const all = q.ParentId ? subtreeOf(q.ParentId) : catalog.ITEMS;
    const includeTypes = splitCsv(q.IncludeItemTypes);
    const items = all
      .filter((it) => it.Type === 'Movie' || it.Type === 'Episode' || it.Type === 'Series')
      .filter((it) => !includeTypes.length || includeTypes.indexOf(it.Type) >= 0)
      .slice()
      .sort((a, b) => String(b.DateCreated || '').localeCompare(String(a.DateCreated || '')))
      .slice(0, limit)
      .map(dto);
    sendJson(ctx.res, 200, items);
  });

  add('GET', /^\/users\/([^/]+)\/items\/([^/]+)$/i, {}, (ctx) => {
    const item = catalog.byId.get(ctx.m[2]);
    if (!item) return sendError(ctx.res, 404, '条目不存在: ' + ctx.m[2]);
    const out = dto(item);
    out.CanDelete = false;
    out.CanDownload = true;
    out.MediaSources = [mediaSourceFor(item, extractToken(ctx.req, ctx.url), crypto.randomUUID())];
    out.MediaSourceCount = 1;
    out.Chapters = [];
    if (item.Type === 'Series') out.Seasons = childrenOf(item.Id).sort((a, b) => a.IndexNumber - b.IndexNumber).map(dto);
    if (item.Type === 'Season') out.Episodes = childrenOf(item.Id).sort((a, b) => a.IndexNumber - b.IndexNumber).map(dto);
    sendJson(ctx.res, 200, out);
  });

  add('GET', /^\/users\/([^/]+)\/items$/i, {}, (ctx) => {
    const q = Object.fromEntries(ctx.url.searchParams.entries());
    sendJson(ctx.res, 200, queryItems(q, null));
  });

  // --- 剧集季/集 ---
  add('GET', /^\/shows\/([^/]+)\/seasons$/i, {}, (ctx) => {
    const series = catalog.byId.get(ctx.m[1]);
    if (!series) return sendError(ctx.res, 404, '剧集不存在');
    const seasons = childrenOf(series.Id)
      .filter((i) => i.Type === 'Season')
      .sort((a, b) => (a.IndexNumber || 0) - (b.IndexNumber || 0))
      .map(dto);
    sendJson(ctx.res, 200, { Items: seasons, TotalRecordCount: seasons.length, StartIndex: 0 });
  });

  add('GET', /^\/shows\/([^/]+)\/episodes$/i, {}, (ctx) => {
    const series = catalog.byId.get(ctx.m[1]);
    if (!series) return sendError(ctx.res, 404, '剧集不存在');
    const seasonId = ctx.url.searchParams.get('seasonId') || ctx.url.searchParams.get('SeasonId');
    const seasonIdx = ctx.url.searchParams.get('Season');
    let eps = subtreeOf(series.Id).filter((i) => i.Type === 'Episode');
    if (seasonId) eps = eps.filter((e) => e.SeasonId === seasonId || e.ParentId === seasonId);
    if (seasonIdx) eps = eps.filter((e) => String(e.ParentIndexNumber) === String(seasonIdx));
    eps = eps.sort((a, b) => (a.ParentIndexNumber - b.ParentIndexNumber) || (a.IndexNumber - b.IndexNumber));
    const startIndex = parseInt(ctx.url.searchParams.get('StartIndex') || '0', 10) || 0;
    const limit = parseInt(ctx.url.searchParams.get('Limit') || String(eps.length), 10) || eps.length;
    const page = eps.slice(startIndex, startIndex + limit).map(dto);
    sendJson(ctx.res, 200, { Items: page, TotalRecordCount: eps.length, StartIndex: startIndex });
  });

  // --- 播放信息 ---
  add('POST', /^\/items\/([^/]+)\/playbackinfo$/i, {}, (ctx) => {
    const item = catalog.byId.get(ctx.m[1]);
    if (!item) return sendError(ctx.res, 404, '条目不存在');
    const playSessionId = crypto.randomUUID().replace(/-/g, '');
    const apiKey = extractToken(ctx.req, ctx.url) || catalog.TOKEN;
    sendJson(ctx.res, 200, {
      MediaSources: [mediaSourceFor(item, apiKey, playSessionId)],
      PlaySessionId: playSessionId
    });
  });
  add('GET', /^\/items\/([^/]+)\/playbackinfo$/i, {}, (ctx) => {
    const item = catalog.byId.get(ctx.m[1]);
    if (!item) return sendError(ctx.res, 404, '条目不存在');
    const playSessionId = crypto.randomUUID().replace(/-/g, '');
    const apiKey = extractToken(ctx.req, ctx.url) || catalog.TOKEN;
    sendJson(ctx.res, 200, {
      MediaSources: [mediaSourceFor(item, apiKey, playSessionId)],
      PlaySessionId: playSessionId
    });
  });

  // --- 播放进度上报 ---
  const sessionRoute = (re) => add('POST', re, { auth: false }, (ctx) => {
    const body = ctx.body || {};
    const rec = appendSession(ctx.pathname, body);
    log('session report', ctx.pathname, 'ItemId=' + (rec.ItemId || '-'), 'Pos=' + (rec.PositionTicks === null ? '-' : rec.PositionTicks),
      'Paused=' + rec.IsPaused, 'PlayMethod=' + (rec.PlayMethod || '-'));
    sendEmpty(ctx.res, 200);
  });
  sessionRoute(/^\/sessions\/playing$/i);
  sessionRoute(/^\/sessions\/playing\/progress$/i);
  sessionRoute(/^\/sessions\/playing\/stopped$/i);
  add('GET', /^\/sessions$/i, {}, (ctx) => sendJson(ctx.res, 200, []));
  add('POST', /^\/sessions\/capabilities(\/full)?$/i, { auth: false }, (ctx) => sendEmpty(ctx.res, 204));

  // --- 已看 / 收藏 ---
  add('POST', /^\/users\/([^/]+)\/playeditems\/([^/]+)$/i, {}, (ctx) => {
    const item = catalog.byId.get(ctx.m[2]);
    if (!item) return sendError(ctx.res, 404, '条目不存在');
    item.UserData.Played = true;
    item.UserData.PlayCount = (item.UserData.PlayCount || 0) + 1;
    item.UserData.PlaybackPositionTicks = 0;
    item.UserData.LastPlayedDate = new Date().toISOString();
    sendJson(ctx.res, 200, copyUserData(item));
  });
  add('DELETE', /^\/users\/([^/]+)\/playeditems\/([^/]+)$/i, {}, (ctx) => {
    const item = catalog.byId.get(ctx.m[2]);
    if (!item) return sendError(ctx.res, 404, '条目不存在');
    item.UserData.Played = false;
    item.UserData.PlayCount = 0;
    item.UserData.LastPlayedDate = null;
    sendJson(ctx.res, 200, copyUserData(item));
  });
  add('POST', /^\/users\/([^/]+)\/favoriteitems\/([^/]+)$/i, {}, (ctx) => {
    const item = catalog.byId.get(ctx.m[2]);
    if (!item) return sendError(ctx.res, 404, '条目不存在');
    item.UserData.IsFavorite = true;
    sendJson(ctx.res, 200, copyUserData(item));
  });
  add('DELETE', /^\/users\/([^/]+)\/favoriteitems\/([^/]+)$/i, {}, (ctx) => {
    const item = catalog.byId.get(ctx.m[2]);
    if (!item) return sendError(ctx.res, 404, '条目不存在');
    item.UserData.IsFavorite = false;
    sendJson(ctx.res, 200, copyUserData(item));
  });

  // --- 图片（免鉴权，与真实 Emby 的图片缓存行为一致）---
  add('GET', /^\/items\/([^/]+)\/images\/([a-z]+)(?:\/(\d+))?(?:\/.*)?$/i, { auth: false }, async (ctx) => {
    const itemId = ctx.m[1];
    const type = ctx.m[2];
    const item = catalog.byId.get(itemId);
    let file = item ? path.join(IMAGES, imageFileFor(item, type)) : null;
    if (!file || !fs.existsSync(file)) {
      const lib = catalog.VIEWS.find((v) => v.Id === itemId);
      file = path.join(IMAGES, lib ? 'logo.png' : 'logo.png');
      if (!fs.existsSync(file)) return sendError(ctx.res, 404, '图片不存在');
    }
    const maxWidth = parseInt(ctx.url.searchParams.get('maxWidth') || '0', 10) || 0;
    const maxHeight = parseInt(ctx.url.searchParams.get('maxHeight') || '0', 10) || 0;
    let target = file;
    if (maxWidth > 0 || maxHeight > 0) {
      try { target = await resizeTo(file, maxWidth, maxHeight); } catch (e) { target = file; }
    }
    const stat = fs.statSync(target);
    ctx.res.writeHead(200, Object.assign({
      'Content-Type': 'image/png',
      'Content-Length': stat.size,
      'Cache-Control': 'public, max-age=3600'
    }, CORS));
    if (ctx.req.method === 'HEAD') return ctx.res.end();
    fs.createReadStream(target).pipe(ctx.res);
  });

  // --- 视频流 / HLS ---
  add('GET', /^\/videos\/([^/]+)\/stream(?:\.[a-z0-9]+)?$/i, { auth: false }, (ctx) => {
    serveFileRange(ctx.req, ctx.res, SAMPLE_MP4, 'video/mp4');
  });
  add('GET', /^\/videos\/([^/]+)\/original(?:\.[a-z0-9]+)?$/i, { auth: false }, (ctx) => {
    serveFileRange(ctx.req, ctx.res, SAMPLE_MP4, 'video/mp4');
  });
  add('GET', /^\/videos\/([^/]+)\/[^/]*\.m3u8$/i, { auth: false }, (ctx) => {
    serveFileRange(ctx.req, ctx.res, HLS_PLAYLIST, 'application/vnd.apple.mpegurl');
  });
  add('GET', /^\/videos\/([^/]+)\/(?:.*\/)?([^/]+\.ts)$/i, { auth: false }, (ctx) => {
    const seg = path.basename(ctx.m[2]);
    serveFileRange(ctx.req, ctx.res, path.join(HLS, seg), 'video/mp2t');
  });
  add('GET', /^\/videos\/([^/]+)\/[^/]*\.(?:jpg|jpeg|png)$/i, { auth: false }, (ctx) => {
    serveFileRange(ctx.req, ctx.res, path.join(IMAGES, 'logo.png'), 'image/png');
  });

  return routes;
}

const ROUTES = buildRoutes();

function matchRoute(method, pathname) {
  const want = method === 'HEAD' ? 'GET' : method;
  for (const r of ROUTES) {
    if (r.method !== want) continue;
    const m = r.re.exec(pathname);
    if (m) return { route: r, m };
  }
  return null;
}

function lanAddress() {
  const nets = os.networkInterfaces();
  const out = [];
  for (const name of Object.keys(nets)) {
    for (const ni of nets[name] || []) {
      if (ni.family === 'IPv4' && !ni.internal) out.push(ni.address);
    }
  }
  return out;
}

async function handle(req, res) {
  let url;
  try {
    url = new URL(req.url, 'http://' + (req.headers.host || 'localhost'));
  } catch (e) {
    return sendError(res, 400, '非法 URL');
  }
  let pathname = url.pathname;
  const lower = pathname.toLowerCase();
  if (lower === '/emby') pathname = '/';
  else if (lower.startsWith('/emby/')) pathname = pathname.slice(5);
  if (pathname.length > 1 && pathname.endsWith('/')) pathname = pathname.replace(/\/+$/, '') || '/';

  if (req.method === 'OPTIONS') return sendEmpty(res, 204);

  const hit = matchRoute(req.method, pathname);
  if (!hit) {
    return sendError(res, 404, 'Mock Emby 未实现该路由: ' + req.method + ' ' + pathname, 'NotFound');
  }

  if (hit.route.auth && !isAuthorized(req, url)) {
    const token = extractToken(req, url);
    log('401', req.method, pathname, token ? '(token 非法)' : '(缺少 token)');
    return sendError(res, 401, token ? 'Access token is not valid' : '缺少访问令牌（X-Emby-Token / api_key / X-Emby-Authorization Token="..."）', 'Unauthorized');
  }

  const ctx = {
    req, res, url, pathname,
    method: req.method,
    m: hit.m,
    body: {},
    lanIp: lanAddress()[0]
  };
  if (req.method === 'POST' || req.method === 'PUT') {
    ctx.body = parseJson(await readBody(req));
  }
  try {
    await hit.route.handler(ctx);
  } catch (e) {
    log('handler error', pathname, e && e.stack ? e.stack : e);
    if (!res.headersSent) sendError(res, 500, String(e && e.message || e), 'ServerError');
    else res.destroy();
  }
}

async function main() {
  fs.mkdirSync(STATE_DIR, { recursive: true });
  log('工作目录：' + ROOT);
  log('ffmpeg：' + FFMPEG);
  log('检查素材（缺失时自动生成，已存在则跳过）...');
  const t0 = Date.now();
  const r = await ensureAssets({ log: (f) => log('  + 生成 ' + f) });
  if (r.generated) log('素材已就绪，新生成 ' + r.generated + ' 个文件，用时 ' + ((Date.now() - t0) / 1000).toFixed(1) + 's');
  else log('素材已全部存在，跳过生成');
  if (!fs.existsSync(SESSIONS_LOG)) fs.writeFileSync(SESSIONS_LOG, '', 'utf8');

  const server = http.createServer(handle);
  server.on('clientError', (err, socket) => {
    try { socket.destroy(); } catch (e) { /* ignore */ }
  });
  server.listen(PORT, HOST, () => {
    const ips = lanAddress();
    log('Mock Emby 已启动');
    log('  条目数：' + catalog.ITEMS.length + '（电影 ' +
      catalog.ITEMS.filter((i) => i.Type === 'Movie').length + ' / 剧集 ' +
      catalog.ITEMS.filter((i) => i.Type === 'Series').length + ' / 季 ' +
      catalog.ITEMS.filter((i) => i.Type === 'Season').length + ' / 集 ' +
      catalog.ITEMS.filter((i) => i.Type === 'Episode').length + '）');
    log('  本机：      http://127.0.0.1:' + PORT + '/System/Info/Public');
    for (const ip of ips) log('  局域网：    http://' + ip + ':' + PORT + '/emby/System/Info/Public');
    log('  访问令牌：  ' + catalog.TOKEN + '（密码 ' + catalog.PASSWORD + '）');
    log('  进度日志：  ' + SESSIONS_LOG);
    log('按 Ctrl+C 退出');
  });
  server.on('error', (e) => {
    console.error('[mock-emby] 监听失败：' + e.message);
    process.exit(1);
  });
  for (const sig of ['SIGINT', 'SIGTERM']) {
    process.on(sig, () => {
      log('收到 ' + sig + '，正在关闭 ...');
      server.close(() => process.exit(0));
      setTimeout(() => process.exit(0), 800).unref();
    });
  }
}

main().catch((e) => {
  console.error('[mock-emby] 启动失败：' + (e && e.stack ? e.stack : e));
  process.exit(1);
});
