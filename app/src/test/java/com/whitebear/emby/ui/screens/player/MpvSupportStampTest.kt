package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * mpv 支持结论（`mpvVideoSupported` / 固化的 `mpvVoPlan`）的版本戳。
 *
 * 这一版要去掉的就是 versionCode：装新包不再让"这台设备 mpv 出得了画面 / pinned 的是哪套 VO"作废
 * （否则升级后的第一场播放要把整条 VO 阶梯重试一遍，起播变慢）；同时**必须**在换阶梯 / 换 libmpv /
 * 换设备时作废，否则一个坏结论会永久生效。
 */
class MpvSupportStampTest {

    private val model = "Redmi K20 Pro"
    private val mpvVersion = "mpv 0.37.0"

    private fun stamp() = MpvSupportStamp.stamp(VO_PLAN_TABLE_VERSION, mpvVersion, model)

    /** 旧格式：`<versionCode>:<mpvVoPlan>:<阶梯版本>`。 */
    private fun legacyStamp(versionCode: Long, plan: String = "gpu-soft", ladder: Int = VO_PLAN_TABLE_VERSION) =
        versionCode.toString() + ":" + plan + ":" + ladder

    @Test
    fun `the new stamp is build agnostic and is the same shape as the hardware memory stamp`() {
        // 与硬件档记忆同一套口径：阶梯版本:mpv 版本:设备型号，一位构建号都没有。
        assertEquals(MpvHardwareMemory.stamp(VO_PLAN_TABLE_VERSION, mpvVersion, model), stamp())
        assertEquals(VO_PLAN_TABLE_VERSION.toString() + ":" + mpvVersion + ":" + model, stamp())
        assertFalse(stamp().contains("versionCode"))
        // 读不到的两段一律记 "?"（不参与判定，戳里也不会出现空段）。
        assertEquals(VO_PLAN_TABLE_VERSION.toString() + ":?:?", MpvSupportStamp.stamp(VO_PLAN_TABLE_VERSION, null, null))
    }

    @Test
    fun `a new build number keeps the verdict and rewrites the old stamp once`() {
        // 上一次安装（versionCode=69）量出的结论：读到的旧戳里带着 69。
        val judgment = MpvSupportStamp.judge(legacyStamp(69L), VO_PLAN_TABLE_VERSION, mpvVersion, model)
        assertEquals(true, judgment.adopt)
        assertEquals(legacyStamp(69L), judgment.recordedStamp)
        val rewritten = requireNotNull(judgment.rewrite)
        // 重写成新口径：versionCode 与 mpvVoPlan 都不在里面，mpv 版本那一位旧戳里没有 → "?"。
        assertFalse(rewritten.contains("69"))
        assertFalse(rewritten.contains("gpu-soft"))
        assertEquals(VO_PLAN_TABLE_VERSION.toString() + ":" + MpvHardwareMemory.UNKNOWN_VERSION + ":" + model, rewritten)
        // 只重写一次：再读新戳就只是"沿用"，不再给 rewrite。
        val second = MpvSupportStamp.judge(rewritten, VO_PLAN_TABLE_VERSION, mpvVersion, model)
        assertEquals(true, second.adopt)
        assertNull(second.rewrite)
    }

    @Test
    fun `a newer build number than the one that measured it also keeps the verdict`() {
        // 69 → 76：这一版要修的就是这件事（每装一次新包就作废一次）。
        val older = MpvSupportStamp.judge(legacyStamp(69L), VO_PLAN_TABLE_VERSION, null, model)
        val newer = MpvSupportStamp.judge(legacyStamp(76L), VO_PLAN_TABLE_VERSION, null, model)
        assertEquals(true, older.adopt)
        assertEquals(true, newer.adopt)
        assertEquals(older.rewrite, newer.rewrite)
    }

    @Test
    fun `a new ladder version voids the old verdict`() {
        // 旧格式：阶梯那一段就是最后一段。
        assertNull(MpvSupportStamp.judge(legacyStamp(76L, ladder = VO_PLAN_TABLE_VERSION + 1), VO_PLAN_TABLE_VERSION, mpvVersion, model).adopt)
        // 新格式：阶梯是第一段。
        assertNull(MpvSupportStamp.judge(stamp(), VO_PLAN_TABLE_VERSION + 1, mpvVersion, model).adopt)
    }

    @Test
    fun `a new libmpv version voids the verdict`() {
        assertNull(MpvSupportStamp.judge(stamp(), VO_PLAN_TABLE_VERSION, "mpv 0.38.0", model).adopt)
        // 这一轮还没起过 mpv（读不到版本）：不比较，免得"还没读到"被当成"版本变了"。
        assertEquals(true, MpvSupportStamp.judge(stamp(), VO_PLAN_TABLE_VERSION, null, model).adopt)
        // 戳里那一位是 "?"（旧戳迁移来的）：同样不参与判定。
        val migrated = requireNotNull(MpvSupportStamp.judge(legacyStamp(76L), VO_PLAN_TABLE_VERSION, null, model).rewrite)
        assertEquals(true, MpvSupportStamp.judge(migrated, VO_PLAN_TABLE_VERSION, "mpv 0.38.0", model).adopt)
    }

    @Test
    fun `a different device voids the verdict`() {
        assertNull(MpvSupportStamp.judge(stamp(), VO_PLAN_TABLE_VERSION, mpvVersion, "Pixel 7").adopt)
        // 读不到型号（null）不比较。
        assertEquals(true, MpvSupportStamp.judge(stamp(), VO_PLAN_TABLE_VERSION, mpvVersion, null).adopt)
    }

    @Test
    fun `an empty or unrecognizable stamp is no memory at all`() {
        assertNull(MpvSupportStamp.judge(null).recordedStamp)
        assertNull(MpvSupportStamp.judge("").recordedStamp)
        assertNull(MpvSupportStamp.judge("   ").recordedStamp)
        // 认得出来但比不上的：有记录戳（日志里要打出来），但不沿用。
        val garbage = MpvSupportStamp.judge("垃圾串", VO_PLAN_TABLE_VERSION, mpvVersion, model)
        assertNull(garbage.adopt)
        assertNull(garbage.rewrite)
        assertEquals("垃圾串", garbage.recordedStamp)
        assertNull(MpvSupportStamp.judge("2:?", VO_PLAN_TABLE_VERSION, mpvVersion, model).adopt)
    }

    @Test
    fun `the reuse line is the evidence that an upgrade did not re-probe`() {
        val line = MpvSupportStamp.reuseLine(stamp(), legacyStamp(69L))
        assertEquals(
            "mpv 支持结论：沿用（旧戳=69:gpu-soft:" + VO_PLAN_TABLE_VERSION + " 新戳=" + stamp() +
                " 原因=构建版本变化不影响结论）",
            line,
        )
        assertTrue(line.startsWith("mpv 支持结论：沿用（旧戳="))
        assertTrue(line.contains("原因=构建版本变化不影响结论"))
    }

    @Test
    fun `the stale line names both stamps`() {
        val line = MpvSupportStamp.staleLine("76:gpu-soft:1", stamp())
        assertTrue(line.startsWith("mpv 支持结论：旧结论作废（"))
        assertTrue(line.contains("记录戳=76:gpu-soft:1"))
        assertTrue(line.contains("当前戳=" + stamp()))
    }
}
