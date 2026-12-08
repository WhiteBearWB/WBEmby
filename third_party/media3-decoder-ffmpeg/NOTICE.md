# media3-decoder-ffmpeg (vendored build inputs)

These three files are verbatim copies of `androidx/media` tag **1.11.1**,
`libraries/decoder_ffmpeg/src/main/jni/` (Apache License 2.0, Copyright (C) The
Android Open Source Project). They are the exact sources that were compiled into
`app/src/main/jniLibs/armeabi-v7a/libffmpegJNI.so`. They are kept here so the
Apache-2.0 notice and the build recipe stay with the binary.

The FFmpeg libraries statically linked into that `.so` are **FFmpeg 6.1.2**
(`https://ffmpeg.org/releases/ffmpeg-6.1.2.tar.xz`), licensed
**LGPL v2.1 or later** — `configure` reported `License: LGPL version 2.1 or later`
(no `--enable-gpl`, no `--enable-nonfree`, no GPL/ND licence bits enabled).

Rebuild recipe: see `docs/MEDIA3-FFMPEG-EXTENSION.md`.
