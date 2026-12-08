package com.whitebear.emby.ui.screens.player

import com.whitebear.emby.core.model.MediaStreamDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 面板第 N 条字幕 → mpv 轨 的映射回归。
 *
 * 真机症状是"点第 2 条换了第 3 轨"：Emby 的流下标与 mpv 的 track-list 顺序本来就不是一回事
 * （内嵌轨由 mpv 自己从容器里读出来，外挂轨按 sub-add 的投递顺序追加），所以映射必须按特征对，
 * 而不是拿下标当序号。这里钉住的就是那套优先级 + 回退。
 */
class SubtitleTrackMappingTest {

    private fun embedded(
        codec: String? = "subrip",
        lang: String? = null,
        title: String? = null,
    ) = MediaStreamDto(
        type = "Subtitle",
        codec = codec,
        language = lang,
        displayTitle = title,
    )

    private fun external(
        codec: String? = "subrip",
        lang: String? = null,
        title: String? = null,
    ) = MediaStreamDto(
        type = "Subtitle",
        codec = codec,
        language = lang,
        displayTitle = title,
        deliveryUrl = "/videos/1/1/Subtitles/2/0/Stream.srt",
    )

    private fun mpvTrack(
        id: Int,
        codec: String? = null,
        lang: String? = null,
        title: String? = null,
        external: Boolean = false,
    ) = MpvSubtitleTrack(id = id, codec = codec, lang = lang, title = title, external = external)

    // ------------------------------------------------------------ 序号

    @Test
    fun pick_counts_external_and_embedded_ordinals_separately() {
        val streams = listOf(
            embedded(lang = "eng"),             // 内嵌 #0
            external(lang = "chi"),             // 外挂 #0
            embedded(lang = "jpn"),             // 内嵌 #1
            external(lang = "kor"),             // 外挂 #1
        )
        // 序号 = 本支里排在我前面的条数；另一支那个数只在对应分支里用，混着用才是错位的根源。
        val embeddedPick = subtitlePickOf(streams, 2)!!
        assertEquals(false, embeddedPick.external)
        assertEquals(1, embeddedPick.embeddedOrdinal)
        assertEquals(1, embeddedPick.externalOrdinal)

        val externalPick = subtitlePickOf(streams, 3)!!
        assertEquals(true, externalPick.external)
        assertEquals(1, externalPick.externalOrdinal)
        assertEquals(2, externalPick.embeddedOrdinal) // 数到它为止已经过了两条内嵌轨

        assertNull("越界不猜", subtitlePickOf(streams, 4))
        assertNull(subtitlePickOf(streams, -1))
    }

    // ------------------------------------------------------------ 内嵌 3 + 外挂 2

    /**
     * 最要命的那种布局：mpv 的 track-list 里内嵌轨在前、外挂轨在后，而面板顺序是"内嵌/外挂交错"。
     * 直接拿下标当 id 会整体错位，按特征对就每一格都对得上。
     */
    @Test
    fun embedded_three_plus_external_two_maps_every_position() {
        val streams = listOf(
            embedded(lang = "eng", codec = "subrip"),
            embedded(lang = "chi", codec = "ass"),
            external(lang = "kor", codec = "subrip"),
            embedded(lang = "jpn", codec = "hdmv_pgs_subtitle"),
            external(lang = "tha", codec = "subrip"),
        )
        // mpv: 三条内嵌先出来，两条外挂后追加（id 由 mpv 自己给，与面板下标无关）。
        val tracks = listOf(
            mpvTrack(id = 2, codec = "subrip", lang = "eng"),
            mpvTrack(id = 3, codec = "ass", lang = "chi"),
            mpvTrack(id = 4, codec = "hdmv_pgs_subtitle", lang = "jpn"),
            mpvTrack(id = 5, codec = "subrip", lang = "kor", external = true),
            mpvTrack(id = 6, codec = "subrip", lang = "tha", external = true),
        )
        val expected = mapOf(0 to (2 to SUBTITLE_BASIS_CODEC), 1 to (3 to SUBTITLE_BASIS_CODEC))
        for ((position, want) in expected) {
            val pick = subtitlePickOf(streams, position)!!
            val mapping = mapSubtitleTrack(pick, tracks)!!
            assertEquals("position=" + position, want.first, mapping.mpvId)
            assertEquals("position=" + position, want.second, mapping.basis)
        }
        // 内嵌 jpn：codec 唯一 -> hdmv_pgs 那一条。
        val jpn = mapSubtitleTrack(subtitlePickOf(streams, 3)!!, tracks)!!
        assertEquals(4, jpn.mpvId)
        assertEquals(SUBTITLE_BASIS_CODEC, jpn.basis)
        // 外挂两条按投递顺序对：面板第 2 条（外挂 #0）-> mpv id=5，第 4 条（外挂 #1）-> id=6。
        val kor = mapSubtitleTrack(subtitlePickOf(streams, 2)!!, tracks)!!
        assertEquals(5, kor.mpvId)
        assertEquals(SUBTITLE_BASIS_EXTERNAL, kor.basis)
        val tha = mapSubtitleTrack(subtitlePickOf(streams, 4)!!, tracks)!!
        assertEquals(6, tha.mpvId)
        assertEquals(SUBTITLE_BASIS_EXTERNAL, tha.basis)
    }

    // ------------------------------------------------------------ 收窄顺序

    @Test
    fun language_narrows_when_the_codec_is_shared() {
        val tracks = listOf(
            mpvTrack(id = 2, codec = "subrip", lang = "eng", title = "English"),
            mpvTrack(id = 3, codec = "subrip", lang = "chi", title = "简体"),
            mpvTrack(id = 4, codec = "subrip", lang = "jpn", title = "日本語"),
        )
        val mapping = mapSubtitleTrack(
            SubtitlePick(0, codec = "subrip", lang = "chi", title = null, external = false, externalOrdinal = 0, embeddedOrdinal = 0),
            tracks,
        )!!
        assertEquals(3, mapping.mpvId)
        assertEquals(SUBTITLE_BASIS_LANG, mapping.basis)
    }

    @Test
    fun title_narrows_when_codec_and_language_are_shared() {
        val tracks = listOf(
            mpvTrack(id = 7, codec = "subrip", lang = "chi", title = "简体"),
            mpvTrack(id = 8, codec = "subrip", lang = "chi", title = "繁體"),
        )
        val mapping = mapSubtitleTrack(
            SubtitlePick(0, codec = "subrip", lang = "chi", title = "繁體", external = false, externalOrdinal = 0, embeddedOrdinal = 0),
            tracks,
        )!!
        assertEquals(8, mapping.mpvId)
        assertEquals(SUBTITLE_BASIS_TITLE, mapping.basis)
    }

    // ------------------------------------------------------------ 回退

    /** 特征全同（只剩两条候选）：退到"内嵌轨里的第 n 条"，依据写明是内嵌序号。 */
    @Test
    fun falls_back_to_the_embedded_ordinal_when_no_feature_is_unique() {
        val tracks = listOf(
            mpvTrack(id = 2, codec = "subrip", lang = "chi", title = "简体"),
            mpvTrack(id = 3, codec = "subrip", lang = "chi", title = "简体"),
        )
        val second = mapSubtitleTrack(
            SubtitlePick(1, codec = "subrip", lang = "chi", title = "简体", external = false, externalOrdinal = 0, embeddedOrdinal = 1),
            tracks,
        )!!
        assertEquals(3, second.mpvId)
        assertEquals(SUBTITLE_BASIS_EMBEDDED, second.basis)
    }

    /** mpv 侧字幕轨比面板少：没有第 n 条就不猜，返回 null 让调用方按"不切换"处理。 */
    @Test
    fun missing_track_returns_null_instead_of_guessing() {
        val tracks = listOf(mpvTrack(id = 2, codec = "subrip"))
        val pick = SubtitlePick(3, codec = "ass", lang = "jpn", title = null, external = false, externalOrdinal = 0, embeddedOrdinal = 3)
        assertNull(mapSubtitleTrack(pick, tracks))
        assertNull("还没有 track-list 时压根不该算映射", mapSubtitleTrack(pick, emptyList()))
    }

    /** 外挂轨按序号取不到（sub-add 那条没建起来）时同样返回 null，不退到内嵌轨上乱换。 */
    @Test
    fun missing_external_track_does_not_fall_back_to_an_embedded_one() {
        val tracks = listOf(mpvTrack(id = 2, codec = "subrip", lang = "eng"))
        val pick = SubtitlePick(1, codec = "subrip", lang = "kor", title = null, external = true, externalOrdinal = 0, embeddedOrdinal = 0)
        assertNull(mapSubtitleTrack(pick, tracks))
    }
}
