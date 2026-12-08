package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A2 的轨道记忆（字幕 + 音轨 + 版本）与它的键策略（剧集 = **同一季**共享 / 电影按条目）。
 *
 * 这一块的失败模式是静默的：编码串一旦解析歪了，用户下次进来发现"字幕/音轨/版本又变了"，但没有任何
 * 报错。所以损坏串、缺字段的旧串、超量条目、**只选过一半**、以及**旧键迁移**都在这里逐个钉住。
 */
class TrackMemoryTest {

    // ------------------------------------------------------------------ 键：同季共享

    @Test
    fun `episodes share the memory inside one season and movies are remembered per item`() {
        val keys = TrackMemoryKey.keysOf("ep1", seriesId = "abc", seasonId = "season1", type = "Episode")
        assertEquals("abc|season1", keys.current)
        // 同一季的另一集拿到的是同一个键 —— 这才是"同季共享"。
        assertEquals("abc|season1", TrackMemoryKey.of("ep2", seriesId = "abc", seasonId = "season1"))
        // 换季就换键：第二季的选择不该盖掉第一季的。
        assertTrue(TrackMemoryKey.of("ep9", seriesId = "abc", seasonId = "season2") != keys.current)
    }

    @Test
    fun `a missing season id degrades to parent id then season index then a stable fallback`() {
        // 只缺 seasonId：退 parentId（季条目的 id）。
        assertEquals("abc|parent-1", TrackMemoryKey.of("ep1", seriesId = "abc", parentId = "parent-1"))
        // 再缺 parentId：退 season_<季号>。
        assertEquals("abc|season_2", TrackMemoryKey.of("ep1", seriesId = "abc", parentIndexNumber = 2))
        // 三位都没有：整部剧一条（稳妥兜底，不会因为缺字段就不记）。
        assertEquals("abc|series", TrackMemoryKey.of("ep1", seriesId = "abc", type = "Episode"))
        // 季那一段的优先级是硬顺序：有 seasonId 就不看 parentId / 季号。
        assertEquals(
            "abc|season1",
            TrackMemoryKey.of("ep1", seriesId = "abc", seasonId = "season1", parentId = "parent-1", parentIndexNumber = 2),
        )
    }

    @Test
    fun `movies and other single items are remembered by item id`() {
        assertEquals("movie1", TrackMemoryKey.of("movie1", type = "Movie"))
        // type 缺省、也没有 seriesId：同样是条目级。
        assertEquals("movie1", TrackMemoryKey.of("movie1", type = null))
        // 脏数据：说是 Episode 却拿不到 seriesId —— 没有"季"可共享，退回条目级。
        assertEquals("ep2", TrackMemoryKey.of("ep2", seriesId = "", type = "Episode"))
        // 空白 id 不会造出一个空键。
        assertEquals("", TrackMemoryKey.of("   ", type = null))
    }

    @Test
    fun `the legacy keys are still readable and migrate to the season key exactly once`() {
        val keys = TrackMemoryKey.keysOf("ep1", seriesId = "abc", seasonId = "season1", type = "Episode")
        // 旧键：整部剧共享（series:<seriesId>）。
        assertEquals("series:abc", keys.legacy)
        val legacy = TrackMemoryCodec.put(null, "series:abc", TrackPick(audio = 1, source = "ep1-s2"))
        // 新键没有值 → 回落旧键，并给出一份迁移后的整串。
        val first = TrackMemoryLookup.read(legacy, keys)
        assertEquals(TrackPick(audio = 1, source = "ep1-s2"), first.pick)
        assertTrue(first.needsMigration)
        assertEquals("series:abc", first.migratedFrom)
        val migrated = first.migrated.orEmpty()
        assertTrue(migrated.contains("abc|season1|"))
        assertFalse(migrated.contains("series:abc|"))
        // 迁移后再读：命中新键、不再迁移（幂等，日志只打一次）。
        val second = TrackMemoryLookup.read(migrated, keys)
        assertEquals(TrackPick(audio = 1, source = "ep1-s2"), second.pick)
        assertFalse(second.needsMigration)
        // 迁移后的串就是"本来写在新键下"的串。
        assertEquals(migrated, TrackMemoryCodec.put(null, "abc|season1", TrackPick(audio = 1, source = "ep1-s2")))
    }

    @Test
    fun `movies migrate from the legacy item key and keep working`() {
        val keys = TrackMemoryKey.keysOf("movie1", type = "Movie")
        assertEquals("movie1", keys.current)
        assertEquals("item:movie1", keys.legacy)
        val legacy = TrackMemoryCodec.put(null, "item:movie1", TrackPick(subtitle = 1, source = "m-4k"))
        val lookup = TrackMemoryLookup.read(legacy, keys)
        assertEquals(TrackPick(subtitle = 1, source = "m-4k"), lookup.pick)
        assertTrue(lookup.needsMigration)
        // 迁移后旧键不再存在，新键拿到同一条。
        val migrated = lookup.migrated.orEmpty()
        assertNull(TrackMemoryCodec.get(migrated, "item:movie1"))
        assertEquals(TrackPick(subtitle = 1, source = "m-4k"), TrackMemoryCodec.get(migrated, "movie1"))
    }

    @Test
    fun `a migration log line names the old and the new key`() {
        assertEquals(
            "版本记忆：旧键迁移 key=series:abc → abc|season1（同季共享）",
            trackMemoryMigratedLog("series:abc", "abc|season1"),
        )
    }

    // ------------------------------------------------------------------ 编码

    @Test
    fun `a pick round trips through the persisted string`() {
        val raw = TrackMemoryCodec.put(null, "item:m1", TrackPick(subtitle = 2, audio = 1))
        val decoded = TrackMemoryCodec.get(raw, "item:m1")
        assertEquals(TrackPick(subtitle = 2, audio = 1), decoded)
        // 字幕关掉是独立的一个位，不能和"没选过"混在一起；音轨那一位此时仍在（用户没动过音轨）。
        val off = TrackMemoryCodec.put(raw, "item:m1", TrackPick(subtitle = -1, audio = 1, subtitlesOff = true))
        assertEquals(TrackPick(subtitle = -1, audio = 1, subtitlesOff = true), TrackMemoryCodec.get(off, "item:m1"))
        // 落盘的串里音轨那一位有名字：面板的音轨列表恢复后它重新参与记忆。
        assertTrue(off.contains("|a=1"))
    }

    @Test
    fun `an empty pick removes the entry`() {
        val raw = TrackMemoryCodec.put(null, "item:m1", TrackPick(subtitle = 3))
        assertEquals(TrackPick(subtitle = 3), TrackMemoryCodec.get(raw, "item:m1"))
        val cleared = TrackMemoryCodec.put(raw, "item:m1", TrackPick())
        assertNull(TrackMemoryCodec.get(cleared, "item:m1"))
    }

    @Test
    fun `a pick that only covers one track is not empty`() {
        // 只切过音轨（字幕一直没动）：这也是一条要记住的记忆，不能因为字幕位是 -1 被当成空。
        val audioOnly = TrackMemoryCodec.put(null, "item:m1", TrackPick(audio = 2))
        assertEquals(TrackPick(audio = 2), TrackMemoryCodec.get(audioOnly, "item:m1"))
        assertFalse(TrackPick(audio = 2).isEmpty)
        // 反过来，只切过字幕也一样。
        assertFalse(TrackPick(subtitle = 0).isEmpty)
        // 两位都没记过、也没关字幕 —— 这才是空（写入时把条目删掉）。
        assertTrue(TrackPick().isEmpty)
    }

    @Test
    fun `a legacy string without the audio slot keeps the subtitle memory`() {
        // 上一版落盘的串只有 s/o 两位：读的时候缺 a 就是"没记过音轨"，字幕照旧生效。
        val legacy = "item:m1|s=1|o=0"
        assertEquals(TrackPick(subtitle = 1), TrackMemoryCodec.get(legacy, "item:m1"))
        // 带 a 的串（更早那一版，以及恢复音轨列表之后的这一版）读回来音轨位也在。
        assertEquals(TrackPick(subtitle = 1, audio = 2), TrackMemoryCodec.get("item:m1|a=2|s=1|o=0", "item:m1"))
        // 只有音轨位的条目 = 只有音轨记忆。
        assertEquals(TrackPick(audio = 2), TrackMemoryCodec.get("item:m2|a=2|s=-1|o=0", "item:m2"))
    }

    @Test
    fun `a corrupted string degrades to no memory instead of throwing`() {
        assertEquals(emptyMap<String, TrackPick>(), TrackMemoryCodec.decode("这不是我们写的格式"))
        // 能认出来的那一段照旧生效（半坏不丢整份）。
        val mixed = "item:m1|a=2|s=1|o=0;垃圾;a=9"
        assertEquals(1, TrackMemoryCodec.decode(mixed).size)
        assertEquals(TrackPick(subtitle = 1, audio = 2), TrackMemoryCodec.get(mixed, "item:m1"))
        // 空串/空 key 都是"没有记忆"。
        assertEquals(emptyMap<String, TrackPick>(), TrackMemoryCodec.decode(""))
        assertEquals("", TrackMemoryCodec.put(null, "", TrackPick(subtitle = 1)))
    }

    @Test
    fun `the version slot travels with the track memory`() {
        // 版本（片源）id 与音轨/字幕共用一条记忆：同一季共享，所以"第二集也放 4K 那一版"。
        val raw = TrackMemoryCodec.put(null, "abc|season1", TrackPick(source = "src-4k"))
        assertEquals(TrackPick(source = "src-4k"), TrackMemoryCodec.get(raw, "abc|season1"))
        assertTrue(raw.contains("|v=src-4k"))
        // 只换音轨时版本那一位要留着（换轨不该把用户选的版本抹掉）。
        val both = TrackMemoryCodec.put(raw, "abc|season1", TrackPick(audio = 2, source = "src-4k"))
        assertEquals(TrackPick(audio = 2, source = "src-4k"), TrackMemoryCodec.get(both, "abc|season1"))
        // 只有版本这一位也算记忆，不能被当成空条目删掉。
        assertFalse(TrackPick(source = "src-4k").isEmpty)
        // 旧串（没有 v 段）读回来就是"没记过版本"，音轨字幕照旧。
        assertEquals(TrackPick(subtitle = 1), TrackMemoryCodec.get("item:m1|s=1|o=0", "item:m1"))
    }

    @Test
    fun `a source id cannot break the entry separators`() {
        // 服务器给的 id 理论上干净，但一条带分隔符的脏值会把整份记忆切歪：写入前剔掉。
        val raw = TrackMemoryCodec.put(null, "item:m1", TrackPick(source = "a;b|c"))
        assertEquals(TrackPick(source = "abc"), TrackMemoryCodec.get(raw, "item:m1"))
        assertEquals(1, TrackMemoryCodec.decode(raw).size)
    }

    @Test
    fun `the version memory carries id, quality, resolution, stable index and label`() {
        // 五位一起描述"上次选的是哪一版"（对齐 ChaiChai 的 VideoVersionMemory）。
        val pick = TrackPick(source = "ep1-s2", sourceOrdinal = 1, sourceLabel = "1080p")
            .withSourceMemory(
                SourceMemory(id = "ep1-s2", ordinal = 1, label = "1080p", quality = SOURCE_QUALITY_HDR, resolution = 1080, stableIndex = 2),
            )
        val raw = TrackMemoryCodec.put(null, "abc|season1", pick)
        assertEquals(pick, TrackMemoryCodec.get(raw, "abc|season1"))
        assertTrue(raw.contains("|v=ep1-s2"))
        assertTrue(raw.contains("|n=1"))
        assertTrue(raw.contains("|l=1080p"))
        assertTrue(raw.contains("|q=HDR"))
        assertTrue(raw.contains("|r=1080"))
        assertTrue(raw.contains("|i=2"))
        assertEquals(
            SourceMemory(id = "ep1-s2", ordinal = 1, label = "1080p", quality = "HDR", resolution = 1080, stableIndex = 2),
            pick.sourceMemory,
        )
        // 只有画质/分辨率也算记忆（服务器没给 id 的部署里，这两项就是跨集的键）。
        assertFalse(TrackPick(sourceQuality = SOURCE_QUALITY_DOVI).isEmpty)
        assertFalse(TrackPick(sourceResolution = 2160).isEmpty)
        // 五位都没有才是空。
        assertTrue(TrackPick().isEmpty)
    }

    @Test
    fun `a version memory from the previous build keeps working without the new slots`() {
        // 上一版只写过 v=（再上一版多写了 n= / l=）：读回来画质/分辨率/稳定序号都是"没记过"，
        // 音轨字幕与 id/序号/标签都不丢，命中链会退化到标签那一档（见 PlaybackSourcePickTest）。
        val legacy = "series:abc|a=1|s=2|o=0|v=ep1-s2|n=1|l=1080p"
        val pick = requireNotNull(TrackMemoryCodec.get(legacy, "series:abc"))
        assertEquals(
            TrackPick(subtitle = 2, audio = 1, source = "ep1-s2", sourceOrdinal = 1, sourceLabel = "1080p"),
            TrackMemoryCodec.get(legacy, "series:abc"),
        )
        assertEquals(SourceMemory(id = "ep1-s2", ordinal = 1, label = "1080p"), pick.sourceMemory)
        // 缺的三位一律是"没记过"，不是垃圾值。
        assertEquals("", pick.sourceQuality)
        assertEquals(0, pick.sourceResolution)
        assertEquals(-1, pick.sourceStableIndex)
        // 再写一次（换成别的版本）时，缺少的那几位也不会被写成垃圾值。
        val rewritten = TrackMemoryCodec.put(legacy, "series:abc", TrackPick(source = "ep2-s2"))
        assertEquals(TrackPick(source = "ep2-s2"), TrackMemoryCodec.get(rewritten, "series:abc"))
        assertFalse(rewritten.contains("|n="))
        assertFalse(rewritten.contains("|l="))
        assertFalse(rewritten.contains("|q="))
        assertFalse(rewritten.contains("|r="))
        assertFalse(rewritten.contains("|i="))
    }

    @Test
    fun `a label cannot break the entry separators either`() {
        // 版本名是服务器给的自由文本：分隔符必须剔掉，否则一条脏标签会把整份记忆切歪。
        val raw = TrackMemoryCodec.put(
            null,
            "abc|season1",
            TrackPick(source = "ep1-s2", sourceOrdinal = 1, sourceLabel = "1080p;4K|HDR"),
        )
        assertEquals(1, TrackMemoryCodec.decode(raw).size)
        assertEquals("1080p4KHDR", TrackMemoryCodec.get(raw, "abc|season1")?.sourceLabel)
    }

    @Test
    fun `only the newest entries are kept`() {
        var raw = ""
        val total = TrackMemoryCodec.MAX_ENTRIES + 5
        repeat(total) { index ->
            raw = TrackMemoryCodec.put(raw, "item:m" + index, TrackPick(subtitle = index))
        }
        val decoded = TrackMemoryCodec.decode(raw)
        assertEquals(TrackMemoryCodec.MAX_ENTRIES, decoded.size)
        // 最早的几条被挤掉，最新的那条一定还在。
        assertNull(decoded["item:m0"])
        assertTrue(decoded.containsKey("item:m" + (total - 1)))
    }
}
