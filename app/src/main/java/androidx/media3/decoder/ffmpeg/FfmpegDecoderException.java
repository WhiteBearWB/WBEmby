/*
 * Copyright (C) 2016 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// ---- WBEmby provenance (added 2026-10-24) -----------------------------------
// Unmodified copy of androidx/media tag 1.11.1
//   libraries/decoder_ffmpeg/src/main/java/androidx/media3/decoder/ffmpeg/FfmpegDecoderException.java
// Vendored into this app because media3 1.11.1 is consumed as an AAR and does
// not ship this optional extension module. The natives it binds to are
// registered by our locally built jniLibs/armeabi-v7a/libffmpegJNI.so, which
// was compiled from the same tag's src/main/jni/ffmpeg_jni.cc against
// FFmpeg 6.1.2 (LGPL v2.1+, armeabi-v7a, NDK r27).
// Original code: Copyright (C) The Android Open Source Project,
// licensed under the Apache License, Version 2.0 (header above, kept intact).
// -----------------------------------------------------------------------------

package androidx.media3.decoder.ffmpeg;

import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.DecoderException;

/** Thrown when an FFmpeg decoder error occurs. */
@UnstableApi
public final class FfmpegDecoderException extends DecoderException {

  /* package */ FfmpegDecoderException(String message) {
    super(message);
  }

  /* package */ FfmpegDecoderException(String message, Throwable cause) {
    super(message, cause);
  }
}
