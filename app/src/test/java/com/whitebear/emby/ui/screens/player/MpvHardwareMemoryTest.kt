package com.whitebear.emby.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「本机 mpv 硬件档不可用」那条记忆的回归：结论 + **版本戳**。
 *
 * 钉住这一版最要紧的四件事：
 *  1. **装新包不再重探**：戳里没有 versionCode（69 → 76 换了八个包，戳一个字都不变）；
 *  2. 真正决定探针结果的因子变了一定作废：阶梯版本、mpv 版本、设备型号；
 *  3. 旧戳（含 versionCode）读到一次 → **采纳结论并重写成新戳**（只重写不重探），此后按新戳走；
 *  4. 编码是容错的：坏串只让记忆失效，绝不当成"可用"，也绝不抛。
 */
class MpvHardwareMemoryTest {

    private val model = MpvHardwareMemoryTestModel.REDMI
    private val mpvVersion = "mpv 0.37.0"
    private val stamp = MpvHardwareMemory.stamp(VO_PLAN_TABLE_VERSION, mpvVersion, model)

    /** 旧格式的戳：上一版把它写成 `<versionCode>:<阶梯版本>:<mpv 版本>`。 */
    private fun legacyStamp(versionCode: Long, ladder: Int = VO_PLAN_TABLE_VERSION, mpv: String = mpvVersion) =
        versionCode.toString() + ":" + ladder + ":" + mpv

    private fun record(hardwareUnusable: Boolean = true, legacy: Boolean = false, value: String = stamp) =
        MpvHardwareMemory.encode(MpvHardwareMemory.Record(value, hardwareUnusable, legacy))

    @Test
    fun `the stamp is the ladder version the mpv version and the device model`() {
        assertEquals(VO_PLAN_TABLE_VERSION.toString() + ":mpv 0.37.0:" + model, stamp)
        // 三段，且**没有**版本码那一段（这就是"装新包不再重探"本身）。
        assertEquals(3, stamp.split(':').size)
    }

    @Test
    fun `the stamp does not change when only the build changes`() {
        // 上一版把 versionCode 写进戳，于是每装一次新包（69 → 76）结论作废一次、硬件档重探一次。
        // 新戳的输入里根本没有版本码：同一个设备 / 同一个 mpv / 同一个阶梯，戳恒等。
        val first = MpvHardwareMemory.stamp(VO_PLAN_TABLE_VERSION, mpvVersion, model)
        val afterUpgrade = MpvHardwareMemory.stamp(VO_PLAN_TABLE_VERSION, mpvVersion, model)
        assertEquals(first, afterUpgrade)
        assertEquals(stamp, MpvHardwareMemory.judge(record(), VO_PLAN_TABLE_VERSION, mpvVersion, model).recordedStamp)
    }

    @Test
    fun `a missing mpv version and model degrade to the unknown placeholder`() {
        assertEquals(VO_PLAN_TABLE_VERSION.toString() + ":?:?", MpvHardwareMemory.stamp(VO_PLAN_TABLE_VERSION, null, null))
        assertEquals(
            VO_PLAN_TABLE_VERSION.toString() + ":?:?",
            MpvHardwareMemory.stamp(VO_PLAN_TABLE_VERSION, "   ", ""),
        )
    }

    @Test
    fun `separator characters never split one stamp into the wrong fields`() {
        // mpv 版本 / 设备型号里混进 ':' 或 '|' 会把一段拆成两段，读回来就"不是同一个戳"，于是每场都重探。
        val odd = MpvHardwareMemory.stamp(VO_PLAN_TABLE_VERSION, "mpv 0.37:beta", "ACME|X 1")
        assertEquals(3, odd.split(':').size)
        assertFalse(odd.contains('|'))
        assertEquals(odd, MpvHardwareMemory.stamp(VO_PLAN_TABLE_VERSION, "mpv 0.37:beta", "ACME|X 1"))
    }

    @Test
    fun `encode and decode round trip`() {
        val record = MpvHardwareMemory.Record(stamp, hardwareUnusable = true)
        assertEquals(record, MpvHardwareMemory.decode(MpvHardwareMemory.encode(record)))
        assertFalse(MpvHardwareMemory.decode(MpvHardwareMemory.encode(record))!!.legacy)
    }

    @Test
    fun `a recorded verdict reads back as unusable under the same stamp`() {
        assertEquals(false, MpvHardwareMemory.judge(record(), VO_PLAN_TABLE_VERSION, mpvVersion, model).usable)
    }

    @Test
    fun `no record means never probed`() {
        assertNull(MpvHardwareMemory.judge(null, VO_PLAN_TABLE_VERSION, mpvVersion, model).usable)
        assertNull(MpvHardwareMemory.judge("", VO_PLAN_TABLE_VERSION, mpvVersion, model).usable)
        assertNull(MpvHardwareMemory.judge("垃圾串", VO_PLAN_TABLE_VERSION, mpvVersion, model).usable)
        assertNull(MpvHardwareMemory.decode(null))
    }

    @Test
    fun `a new vo plan table invalidates the verdict`() {
        val judgment = MpvHardwareMemory.judge(record(), VO_PLAN_TABLE_VERSION + 1, mpvVersion, model)
        assertNull(judgment.usable)
        assertNull(judgment.rewrite)
    }

    @Test
    fun `another mpv version invalidates the verdict`() {
        assertNull(MpvHardwareMemory.judge(record(), VO_PLAN_TABLE_VERSION, "mpv 0.38.0", model).usable)
    }

    @Test
    fun `another device invalidates the verdict`() {
        val judgment = MpvHardwareMemory.judge(record(), VO_PLAN_TABLE_VERSION, mpvVersion, "Pixel 7")
        assertNull(judgment.usable)
        assertNull("换设备不该顺手改写别人的结论", judgment.rewrite)
    }

    @Test
    fun `an unobserved mpv version or device model does not invalidate the verdict`() {
        // 这一轮还没起过 mpv（读不到版本）、或型号读不回来：不能把它当成"变了"，否则每场都要重探。
        assertEquals(false, MpvHardwareMemory.judge(record(), VO_PLAN_TABLE_VERSION, null, null).usable)
        assertEquals(false, MpvHardwareMemory.judge(record(), VO_PLAN_TABLE_VERSION, mpvVersion, null).usable)
        assertEquals(false, MpvHardwareMemory.judge(record(), VO_PLAN_TABLE_VERSION, null, model).usable)
    }

    @Test
    fun `a new format record never asks to be rewritten`() {
        assertNull(MpvHardwareMemory.judge(record(), VO_PLAN_TABLE_VERSION, mpvVersion, model).rewrite)
    }

    // ------------------------------------------------------------------ 旧戳（含 versionCode）

    @Test
    fun `a legacy stamp of an older build is adopted once and rewritten instead of re-probed`() {
        // 上一版写盘：versionCode=69 那一场量到"硬件档不可用"。现在装的是 76 号包，结论照样成立 ——
        // 应用升级不改变硬件解码可用性。判据里 versionCode 那一段**不参与比较**。
        val legacy = record(legacy = true, value = legacyStamp(69L))
        val judgment = MpvHardwareMemory.judge(legacy, VO_PLAN_TABLE_VERSION, mpvVersion, model)
        assertEquals(false, judgment.usable)
        assertEquals("迁移后的戳必须是新格式", stamp, judgment.rewrite)
        assertEquals(legacyStamp(69L), judgment.recordedStamp)
        // 迁移只发生一次：把新戳写回去之后，下一次读到的就是它，不再要求重写（也不需要重探）。
        val migrated = record(value = judgment.rewrite!!)
        val second = MpvHardwareMemory.judge(migrated, VO_PLAN_TABLE_VERSION, mpvVersion, model)
        assertEquals(false, second.usable)
        assertNull(second.rewrite)
        assertEquals(stamp, second.recordedStamp)
    }

    @Test
    fun `a legacy stamp is decoded as the legacy format`() {
        val decoded = MpvHardwareMemory.decode(record(legacy = true, value = legacyStamp(76L)))
        assertEquals(legacyStamp(76L), decoded?.stamp)
        assertEquals(true, decoded?.legacy)
    }

    @Test
    fun `a legacy stamp of another ladder still re-probes`() {
        val legacy = record(legacy = true, value = legacyStamp(76L, ladder = VO_PLAN_TABLE_VERSION - 1))
        val judgment = MpvHardwareMemory.judge(legacy, VO_PLAN_TABLE_VERSION, mpvVersion, model)
        assertNull(judgment.usable)
        assertNull(judgment.rewrite)
    }

    @Test
    fun `a legacy stamp of another mpv version still re-probes`() {
        val legacy = record(legacy = true, value = legacyStamp(76L, mpv = "mpv 0.36.0"))
        assertNull(MpvHardwareMemory.judge(legacy, VO_PLAN_TABLE_VERSION, mpvVersion, model).usable)
    }

    @Test
    fun `a legacy stamp survives an unread mpv version and keeps the recorded one`() {
        // 这一场还没起过 mpv：戳里照抄当初量出结论的那个 mpv 版本，而不是降级成 '?'（那会让下一次读音变）。
        val legacy = record(legacy = true, value = legacyStamp(76L))
        val judgment = MpvHardwareMemory.judge(legacy, VO_PLAN_TABLE_VERSION, null, model)
        assertEquals(false, judgment.usable)
        assertEquals(stamp, judgment.rewrite)
    }

    @Test
    fun `a garbled legacy stamp is ignored instead of trusted`() {
        val garbled = record(legacy = true, value = "76")
        assertNull(MpvHardwareMemory.decode(garbled)?.let {
            MpvHardwareMemory.judge(garbled, VO_PLAN_TABLE_VERSION, mpvVersion, model).usable
        })
    }

    // ------------------------------------------------------------------ 解析边界

    @Test
    fun `a record without a usable flag is ignored`() {
        assertNull(MpvHardwareMemory.decode("stamp2=" + stamp))
        assertNull(MpvHardwareMemory.decode("u=1"))
        assertNull(MpvHardwareMemory.decode(null))
    }

    @Test
    fun `an unparsable stamp invalidates the verdict`() {
        assertFalse(MpvHardwareMemory.matches("abc:2:?", VO_PLAN_TABLE_VERSION))
        assertFalse(MpvHardwareMemory.matches("2", VO_PLAN_TABLE_VERSION))
        assertFalse(MpvHardwareMemory.matches("", VO_PLAN_TABLE_VERSION))
    }

    @Test
    fun `verdict only ever denies the hardware plans`() {
        // 记的是"不可用"→ false；记的是"可用"→ true（自愈那条路直接 clear，不写 true，但语义要一致）。
        assertEquals(true, MpvHardwareMemory.judge(record(hardwareUnusable = false), VO_PLAN_TABLE_VERSION, mpvVersion, model).usable)
    }

    // ------------------------------------------------------------------ 日志行

    @Test
    fun `the skip line is the one the device log greps for`() {
        val line = MpvHardwareMemory.skipLine(stamp)
        assertEquals("mpv 硬件档：本机已判不可用（版本戳=" + stamp + "）→ 直接软件档", line)
        assertTrue(line.contains("mpv 硬件档：本机已判不可用"))
    }

    @Test
    fun `the decision line does not claim the soft plan when the engine already switched`() {
        val line = MpvHardwareMemory.skipDecisionLine(stamp)
        assertEquals(
            "mpv 硬件档：本机已判不可用（版本戳=" + stamp + "）→ 本次跳过硬件探测",
            line,
        )
        assertTrue(line.startsWith("mpv 硬件档：本机已判不可用"))
    }

    @Test
    fun `the record line says the next playback will skip hardware`() {
        val line = MpvHardwareMemory.recordLine(stamp)
        assertTrue(line.contains("mpv 硬件档：本机已判不可用"))
        assertTrue(line.contains("跳过硬件探测"))
    }

    @Test
    fun `the cleared line names the reason`() {
        assertTrue(MpvHardwareMemory.clearedLine("硬件档本次出过画面").contains("硬件档本次出过画面"))
    }

    @Test
    fun `the reuse line says a build change does not affect the probe`() {
        // 真机上 grep 这一行就能确认"这次没有重探"：旧戳里带着上一次安装的 versionCode。
        val old = legacyStamp(69L)
        val line = MpvHardwareMemory.reuseLine(stamp, old)
        assertEquals("mpv 硬件档：结论沿用（戳=" + stamp + " 旧戳=" + old + " 原因=构建版本变化不影响探针结果）", line)
        assertTrue(line.contains("原因=构建版本变化不影响探针结果"))
        // 戳没变（同一场第二次问）时不重复报旧戳。
        assertEquals("mpv 硬件档：结论沿用（戳=" + stamp + " 原因=构建版本变化不影响探针结果）", MpvHardwareMemory.reuseLine(stamp, stamp))
    }

    @Test
    fun `a stale record explains why this round re-probes`() {
        val line = MpvHardwareMemory.staleLine(legacyStamp(70L), VO_PLAN_TABLE_VERSION, "mpv 0.38.0", model)
        assertTrue(line.contains("旧结论作废"))
        assertTrue(line.contains("重新探测"))
        // 作废的理由里只剩"真正决定探针结果"的三项，版本码不该再出现。
        assertTrue(line.contains("当前戳=" + VO_PLAN_TABLE_VERSION + ":mpv 0.38.0:" + model))
        assertFalse(line.contains("当前构建="))
    }
}

/** 型号只在本测试里出现一次；写成常量避免"SM-G991B"散落在十几处断言里改一次漏一处。 */
private object MpvHardwareMemoryTestModel {
    const val REDMI = "Redmi K60 Pro"
}
