package com.whitebear.emby.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput
import com.whitebear.emby.core.net.WbLog

/**
 * DV Profile 7 → HEVC 基底层的**转发层**（media3 1.11.1 的 public 转发基类，不必自己抄那 30 行）。
 *
 * 三层转发，从外到内：
 *  1. [DvHevcExtractorsFactory]（[ForwardingExtractorsFactory]）：把 createExtractors() 的结果逐条包一层；
 *  2. [DvHevcExtractor]（[ForwardingExtractor]）：在 init() 里把 ExtractorOutput 包一层；
 *  3. [DvHevcExtractorOutput]（[ForwardingExtractorOutput]）+ [DvHevcTrackOutput]
 *     （[ForwardingTrackOutput]）：视频轨的 format() 就在这里被改写 —— 它是**最内层**，
 *     因为解封装器拿到的是这一层，改完再往下走 SampleQueue，后面的选择器/渲染器看到的已经是 HEVC。
 *
 * 与 ASS 那一层的关系：DV 这一层必须套在**最外面**。ASS 的 MkvExtractorsFactory 靠反射把
 * MatroskaExtractor 换成它自己的子类，一旦先被 ForwardingExtractor 包住，它就换不上（extractor
 * 不再是 MatroskaExtractor）。所以接线顺序是 media3 默认 → ASS → DV，见
 * [DvHevcFallback.factoryChainLog] 打在 buildExoPlayer 里的那一行。
 */
@OptIn(UnstableApi::class)
internal object DvHevcExtractors {

    private const val TAG = "Player"

    /** 包一层 DV 转发；[base] 是已经接过 ASS 的工厂（没接就是 DefaultExtractorsFactory）。 */
    fun wrap(base: ExtractorsFactory): ExtractorsFactory = DvHevcExtractorsFactory(base)

    /**
     * 视频轨的 format 改写点。非 DV 轨原样返回、不打日志（每部片都有一堆轨，刷屏没有意义）；
     * DV 轨**无论命中与否都留一行**，这样"为什么这台机器还是没画面"能直接从日志里分出来。
     */
    fun rewriteFormat(format: Format): Format {
        if (format.sampleMimeType != DvHevcFallback.DV_MIME) return format
        val codecs = format.codecs
        val hevcCodecs = DvHevcFallback.rewrite(format.sampleMimeType, codecs)
        if (hevcCodecs == null) {
            WbLog.warn(
                TAG,
                DvHevcFallback.missLog(codecs, if (DvHevcFallback.enabled) null else "开关=关"),
            )
            return format
        }
        WbLog.warn(TAG, DvHevcFallback.hitLog(codecs ?: ""))
        return format.buildUpon()
            .setSampleMimeType(DvHevcFallback.HEVC_MIME)
            .setCodecs(hevcCodecs)
            .build()
    }
}

@OptIn(UnstableApi::class)
private class DvHevcExtractorsFactory(base: ExtractorsFactory) : ForwardingExtractorsFactory(base) {

    override fun createExtractors(): Array<Extractor> =
        super.createExtractors().map { DvHevcExtractor.wrapOrSame(it) }.toTypedArray()

    override fun createExtractors(
        uri: android.net.Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> =
        super.createExtractors(uri, responseHeaders).map { DvHevcExtractor.wrapOrSame(it) }.toTypedArray()
}

@OptIn(UnstableApi::class)
private class DvHevcExtractor private constructor(extractor: Extractor) : ForwardingExtractor(extractor) {

    override fun init(output: ExtractorOutput) {
        super.init(DvHevcExtractorOutput(output))
    }

    companion object {
        /** 幂等：createExtractors(uri, headers) 的默认实现会再走一遍 createExtractors()，别套两层。 */
        fun wrapOrSame(extractor: Extractor): Extractor =
            if (extractor is DvHevcExtractor) extractor else DvHevcExtractor(extractor)
    }
}

@OptIn(UnstableApi::class)
private class DvHevcExtractorOutput(output: ExtractorOutput) : ForwardingExtractorOutput(output) {

    override fun track(id: Int, type: Int): TrackOutput {
        val inner = super.track(id, type)
        return if (type == C.TRACK_TYPE_VIDEO) DvHevcTrackOutput(inner) else inner
    }
}

@OptIn(UnstableApi::class)
private class DvHevcTrackOutput(output: TrackOutput) : ForwardingTrackOutput(output) {

    override fun format(format: Format) {
        super.format(DvHevcExtractors.rewriteFormat(format))
    }
}
