# Media3 FFmpeg audio extension (armeabi-v7a)

Status: **built, packaged, verified in the debug APK** (2026-10-24).

Purpose: give ExoPlayer a software audio decoder for formats the GR0006
(atoll/SM7125) has no hardware decoder for — AC3, E-AC3, DTS (dca), TrueHD — so
video can stay on the hardware HEVC path while audio is decoded by FFmpeg.

This document covers **only** the library build and its wiring. Enabling the
renderer (`DefaultRenderersFactory.extensionRendererMode`) is a separate change.

## What was added to the repo

| Path | What |
| --- | --- |
| `app/src/main/jniLibs/armeabi-v7a/libffmpegJNI.so` | JNI + static FFmpeg 6.1.2, 5,629,308 bytes, SHA-256 `1748952054b5e0b8af8ceef03c55610de6e44ba024d8736cada3bd3733ede3ef` |
| `app/src/main/java/androidx/media3/decoder/ffmpeg/*.java` | `FfmpegLibrary`, `FfmpegAudioDecoder`, `FfmpegAudioRenderer`, `FfmpegDecoderException`, `package-info` — verbatim from androidx/media 1.11.1, AOSP headers kept, provenance block added |
| `app/build.gradle.kts` | one `compileOnly("org.checkerframework:checker-qual:3.43.0")` line (FfmpegLibrary uses `@MonotonicNonNull`) |
| `third_party/media3-decoder-ffmpeg/` | the exact JNI sources that were compiled + licence notice |

`jniLibs` is the AGP default source set; `app/build.gradle.kts` already restricts
`ndk.abiFilters` to `armeabi-v7a`, which matches the .so and the rest of the
natives this app ships (mpv / libass / ass-kt).

## Toolchain

* NDK **27.0.12077973** (r27) at `E:\AndroidToolchain\sdk\ndk\27.0.12077973`
  (installed with `sdkmanager --install "ndk;27.0.12077973"`).
* The FFmpeg build itself runs in WSL2 Ubuntu with the Linux NDK r27 package,
  because `configure` needs a POSIX shell; the Windows NDK cannot build it.
* FFmpeg **6.1.2** (last 6.1.x), matching the `Lavc60.3.x` generation the
  reference `libffmpegJNI.so` was built against. Our library reports
  `Lavc60.31.102` through `FfmpegLibrary.getVersion()`.

## FFmpeg configure (armeabi-v7a only)

```
./configure \
    --libdir=android-libs/armeabi-v7a \
    --arch=arm --cpu=armv7-a \
    --cross-prefix=${NDK}/toolchains/llvm/prebuilt/linux-x86_64/bin/armv7a-linux-androideabi26- \
    --nm=${TOOLCHAIN}/llvm-nm --ar=${TOOLCHAIN}/llvm-ar \
    --ranlib=${TOOLCHAIN}/llvm-ranlib --strip=${TOOLCHAIN}/llvm-strip \
    --extra-cflags="-march=armv7-a -mfloat-abi=softfp" \
    --extra-ldflags="-Wl,--fix-cortex-a8" \
    --target-os=android --enable-static --disable-shared --disable-doc \
    --disable-programs --disable-everything --disable-avdevice \
    --disable-avformat --disable-swscale --disable-postproc --disable-avfilter \
    --disable-symver --enable-swresample --extra-ldexeflags=-pie \
    --disable-v4l2-m2m --disable-vulkan \
    --enable-decoder=aac --enable-decoder=mp3 --enable-decoder=ac3 \
    --enable-decoder=eac3 --enable-decoder=truehd --enable-decoder=mlp \
    --enable-decoder=dca --enable-decoder=vorbis --enable-decoder=opus \
    --enable-decoder=amrnb --enable-decoder=amrwb --enable-decoder=flac \
    --enable-decoder=alac --enable-decoder=pcm_mulaw --enable-decoder=pcm_alaw
make -j$(nproc) && make install-libs
```

API level 26 = `minSdk`. `configure` enabled exactly the 15 requested decoders
(plus `aac_latm` as a dependency), parsers `ac3`/`mlp`, NEON on, and printed
`License: LGPL version 2.1 or later`.

## JNI library link line

```
${TOOLCHAIN}/armv7a-linux-androideabi26-clang++ -std=c++11 -O3 -fPIC -shared \
    -fvisibility=hidden -fvisibility-inlines-hidden -static-libstdc++ \
    -Iffmpeg-6.1.2 -Wl,--start-group libswresample.a libavcodec.a libavutil.a -Wl,--end-group \
    -Wl,--exclude-libs,ALL -Wl,--no-undefined -Wl,-z,max-page-size=16384 \
    -landroid -llog -lm -o libffmpegJNI.so ffmpeg_jni.cc
```

Two deliberate deviations from a plain build:

* `-static-libstdc++` — the library depends only on `libc/libm/libdl/liblog/libandroid`,
  no `libc++_shared.so`, so it cannot clash with the STL copy that mpv's AAR ships.
* `-Wl,--exclude-libs,ALL` — this app also loads **mpv's FFmpeg shared libraries**
  (`libavcodec.so`, `libavformat.so`, `libavutil.so`, ...). Without it our static
  FFmpeg symbols (`av_*`) would be exported and could interpose on mpv's.
  `JNI_OnLoad` is now the only exported symbol.

Page alignment is 16 KiB (`-z max-page-size=16384`), so the library stays loadable
on 16 KiB-page kernels.

## Licensing

* Java + JNI sources: **Apache-2.0**, AOSP copyright headers kept verbatim in every
  file; a provenance block states the source tag and the vendored binary.
* FFmpeg: **LGPL-2.1-or-later** (verified from `configure` output). It is statically
  linked, which LGPL allows provided the FFmpeg source and the build recipe are
  available — both are recorded here; `third_party/media3-decoder-ffmpeg/` holds the
  JNI side and this document holds the exact FFmpeg configure/link lines.
* Nothing GPL was enabled (`--enable-gpl`, `--enable-nonfree`, x264/x265/fdkaac are
  absent), so `libffmpegJNI.so` does not make the app GPL.

## Rebuilding

```
# in WSL2 Ubuntu
curl -LO https://ffmpeg.org/releases/ffmpeg-6.1.2.tar.xz && tar xf ffmpeg-6.1.2.tar.xz
# apply the configure line above inside ffmpeg-6.1.2/, then make && make install-libs
# then apply the link line to third_party/media3-decoder-ffmpeg/ffmpeg_jni.cc
cp libffmpegJNI.so "/mnt/e/WhiteBear Emby/app/src/main/jniLibs/armeabi-v7a/"
```
