package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaStreamDto

/**
 * Subtitle families this screen has to tell apart.
 *
 * The distinction exists because the two engines are not equivalent: libmpv renders ASS/SSA through
 * libass (full layout, effects, embedded fonts), while Media3's `SsaParser` only turns the text plus
 * its basic styling into spans. PGS and VobSub are bitmap formats, so "styling" is not even a
 * question for them. The picker lists the family, which is as far as the screen goes: naming the engine
 * that would render it better is developer detail, so the log carries that instead.
 */
internal enum class SubtitleFormat(val tag: String) {
    ASS("ASS"),
    SRT("SRT"),
    VTT("VTT"),
    TTML("TTML"),
    PGS("PGS"),
    VOBSUB("VobSub"),
    UNKNOWN(""),
}

/**
 * Emby puts the real file extension on the delivery URL and also reports the codec, so both are
 * consulted (the URL wins: it is what the parser is actually handed).
 */
internal fun subtitleFormatOf(stream: MediaStreamDto): SubtitleFormat {
    val extension = stream.deliveryUrl.orEmpty().substringBefore('?').substringAfterLast('.', "").lowercase()
    val fromExtension = when (extension) {
        "ass", "ssa" -> SubtitleFormat.ASS
        "srt", "subrip" -> SubtitleFormat.SRT
        "vtt", "webvtt" -> SubtitleFormat.VTT
        "ttml", "dfxp" -> SubtitleFormat.TTML
        "sup" -> SubtitleFormat.PGS
        else -> SubtitleFormat.UNKNOWN
    }
    if (fromExtension != SubtitleFormat.UNKNOWN) return fromExtension
    return when (stream.codec?.lowercase()) {
        "ass", "ssa" -> SubtitleFormat.ASS
        "subrip", "srt" -> SubtitleFormat.SRT
        "webvtt", "vtt" -> SubtitleFormat.VTT
        "ttml" -> SubtitleFormat.TTML
        "pgs", "pgssub", "hdmv_pgs_subtitle" -> SubtitleFormat.PGS
        "dvdsub", "dvd_subtitle", "vobsub" -> SubtitleFormat.VOBSUB
        else -> SubtitleFormat.UNKNOWN
    }
}

/** Format tag for the picker; falls back to the raw codec name for anything unrecognised. */
internal fun subtitleFormatTag(stream: MediaStreamDto): String {
    val format = subtitleFormatOf(stream)
    return if (format == SubtitleFormat.UNKNOWN) stream.codec.orEmpty() else format.tag
}
