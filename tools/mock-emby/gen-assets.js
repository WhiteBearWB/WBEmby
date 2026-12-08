'use strict';
// 素材生成器（可重跑）：用本机 ffmpeg 生成全部图片、样片与 HLS 切片。
// 单独运行：node tools/mock-emby/gen-assets.js [--force]
// server.js 启动时会调用 ensureAssets()，仅在文件缺失时补生成。
const { spawn } = require('child_process');
const fs = require('fs');
const path = require('path');
const catalog = require('./lib/catalog');

const ROOT = __dirname;
const MEDIA = path.join(ROOT, 'media');
const HLS = path.join(MEDIA, 'hls');
const IMAGES = path.join(ROOT, 'images');
const FFMPEG = process.env.MOCK_EMBY_FFMPEG || 'F:\\FFmpegFreeUI ReadyToRun x64\\ffmpeg.exe';
const FONT_CJK = 'C\\:/Windows/Fonts/simhei.ttf';
const FONT_LATIN = 'C\\:/Windows/Fonts/arialbd.ttf';

function run(args) {
  return new Promise((resolve, reject) => {
    const child = spawn(FFMPEG, args, { windowsHide: true });
    let err = '';
    child.stderr.on('data', (d) => { err += d.toString(); });
    child.on('error', reject);
    child.on('close', (code) => {
      if (code === 0) resolve();
      else reject(new Error('ffmpeg exit ' + code + '\n' + err.slice(-1200)));
    });
  });
}

function esc(text) {
  return String(text).replace(/\\/g, '\\\\').replace(/'/g, "\\'").replace(/:/g, '\\:').replace(/%/g, '\\%');
}

function exists(p) { return fs.existsSync(p) && fs.statSync(p).size > 0; }

function fontSizeFor(text, maxWidth, base) {
  const len = Math.max(1, Array.from(String(text)).length);
  return Math.max(16, Math.min(base, Math.floor(maxWidth / len)));
}

async function genImage(job, force) {
  const out = path.join(IMAGES, job.file);
  if (!force && exists(out)) return false;
  const g = job.gradient || { c0: '1e3c72', c1: '9b59b6' };
  const fs1 = fontSizeFor(job.title, job.width - 40, job.width >= 1000 ? 84 : 34);
  const fs2 = job.width >= 1000 ? 34 : 16;
  const y2 = job.width >= 1000 ? 'h-140' : 'h-70';
  const vf = [
    "drawtext=fontfile='" + FONT_CJK + "':text='" + esc(job.title) + "':fontcolor=white:fontsize=" + fs1 +
      ':x=(w-text_w)/2:y=(h/2-text_h/2):borderw=3:bordercolor=black@0.7',
    "drawtext=fontfile='" + FONT_LATIN + "':text='" + esc(job.subtitle) + "':fontcolor=white@0.85:fontsize=" + fs2 +
      ':x=(w-text_w)/2:y=' + y2 + ':borderw=2:bordercolor=black@0.6'
  ].join(',');
  const src = 'gradients=s=' + job.width + 'x' + job.height + ':c0=0x' + g.c0 + ':c1=0x' + g.c1 +
    ':x0=0:y0=0:x1=' + job.width + ':y1=' + job.height + ':d=1';
  await run([
    '-y', '-hide_banner', '-loglevel', 'error',
    '-f', 'lavfi', '-i', src,
    '-vf', vf, '-frames:v', '1', '-pix_fmt', 'rgb24', out
  ]);
  return true;
}

async function genLogo(force) {
  const out = path.join(IMAGES, 'logo.png');
  if (!force && exists(out)) return false;
  const vf = "format=rgba,drawtext=fontfile='" + FONT_LATIN + "':text='Mock Emby':fontcolor=white:fontsize=64:x=(w-text_w)/2:y=(h-text_h)/2:borderw=2:bordercolor=black@0.4";
  await run([
    '-y', '-hide_banner', '-loglevel', 'error',
    '-f', 'lavfi', '-i', 'color=c=black@0.0:s=480x160:d=1',
    '-vf', vf, '-frames:v', '1', out
  ]);
  return true;
}

async function genSampleVideo(force) {
  const out = path.join(MEDIA, 'sample.mp4');
  if (!force && exists(out)) return false;
  const vf = [
    "drawtext=fontfile='" + FONT_LATIN + "':text='MOCK EMBY SAMPLE':fontcolor=white:fontsize=64:x=(w-text_w)/2:y=140:box=1:boxcolor=black@0.55:boxborderw=18",
    "drawtext=fontfile='" + FONT_LATIN + "':text='%{pts\\:hms}':fontcolor=yellow:fontsize=180:x=(w-text_w)/2:y=(h-text_h)/2:box=1:boxcolor=black@0.6:boxborderw=24",
    "drawtext=fontfile='" + FONT_LATIN + "':text='1080p H.264 + AAC':fontcolor=white:fontsize=48:x=(w-text_w)/2:y=h-160:box=1:boxcolor=black@0.55:boxborderw=14"
  ].join(',');
  await run([
    '-y', '-hide_banner', '-loglevel', 'error',
    '-f', 'lavfi', '-i', 'testsrc2=size=1920x1080:rate=30:duration=30',
    '-f', 'lavfi', '-i', 'sine=frequency=440:sample_rate=48000:duration=30',
    '-vf', vf,
    '-c:v', 'libx264', '-preset', 'veryfast', '-profile:v', 'high', '-level', '4.0',
    '-pix_fmt', 'yuv420p', '-g', '30', '-keyint_min', '30', '-sc_threshold', '0', '-b:v', '3500k',
    '-c:a', 'aac', '-b:a', '128k', '-ac', '2', '-ar', '48000',
    '-movflags', '+faststart', '-shortest', out
  ]);
  return true;
}

async function genHls(force) {
  const playlist = path.join(HLS, 'sample.m3u8');
  if (!force && exists(playlist)) return false;
  await run([
    '-y', '-hide_banner', '-loglevel', 'error',
    '-i', path.join(MEDIA, 'sample.mp4'),
    '-c', 'copy', '-f', 'hls',
    '-hls_time', '2', '-hls_list_size', '0', '-hls_playlist_type', 'vod',
    '-hls_segment_filename', path.join(HLS, 'sample%d.ts'),
    playlist
  ]);
  return true;
}

async function ensureAssets(opts) {
  const force = !!(opts && opts.force);
  const log = opts && opts.log ? opts.log : () => {};
  if (!fs.existsSync(FFMPEG)) {
    throw new Error('未找到 ffmpeg：' + FFMPEG + '（可用 MOCK_EMBY_FFMPEG 环境变量覆盖）');
  }
  for (const dir of [MEDIA, HLS, IMAGES, path.join(ROOT, 'state')]) {
    fs.mkdirSync(dir, { recursive: true });
  }

  let made = 0;
  if (await genLogo(force)) { made++; log('images/logo.png'); }
  for (const job of catalog.imageJobs()) {
    if (await genImage(job, force)) { made++; log('images/' + job.file); }
  }
  if (await genSampleVideo(force)) { made++; log('media/sample.mp4'); }
  if (await genHls(force)) { made++; log('media/hls/sample.m3u8 + segments'); }
  return { generated: made, images: catalog.imageJobs().length };
}

module.exports = { ensureAssets, FFMPEG, IMAGES, MEDIA, HLS };

if (require.main === module) {
  const force = process.argv.includes('--force');
  const t0 = Date.now();
  console.log('[gen-assets] ffmpeg =', FFMPEG);
  console.log('[gen-assets] target =', ROOT);
  ensureAssets({ force, log: (f) => console.log('  + ' + f) })
    .then((r) => {
      console.log('[gen-assets] done in ' + ((Date.now() - t0) / 1000).toFixed(1) + 's, generated ' + r.generated + ' asset(s), image set = ' + r.images);
    })
    .catch((e) => {
      console.error('[gen-assets] FAILED:', e.message);
      process.exit(1);
    });
}
