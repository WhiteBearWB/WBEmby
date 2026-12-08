package com.whitebear.emby.core.data.impl

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 设备 id 的 fail-closed 判定。
 *
 * 线上故障：DataStore 抖一下 → 旧实现 `getOrNull()` 拿到 null → 生成新 id 并**永久覆盖**存档，
 * 服务器上从此多一台设备（累积到上限就是"播放设备太多"的 423）。判定被抽成 [deviceIdPlan]，
 * 这里断言"读盘失败绝不等于没有存档"。
 */
class DeviceIdPlanTest {

    @Test
    fun readFailureNeverGeneratesANewId() {
        assertEquals(DeviceIdPlan.KEEP_UNPERSISTED, deviceIdPlan(readFailed = true, stored = null))
        // 读盘失败时即便"看起来没有值"也绝不能当成首次安装
        assertEquals(DeviceIdPlan.KEEP_UNPERSISTED, deviceIdPlan(readFailed = true, stored = ""))
        assertEquals(DeviceIdPlan.KEEP_UNPERSISTED, deviceIdPlan(readFailed = true, stored = "abc123"))
    }

    @Test
    fun onlyAConfirmedMissingArchiveGeneratesAndPersistsAnId() {
        assertEquals(DeviceIdPlan.GENERATE_AND_PERSIST, deviceIdPlan(readFailed = false, stored = null))
        assertEquals(DeviceIdPlan.GENERATE_AND_PERSIST, deviceIdPlan(readFailed = false, stored = "   "))
    }

    @Test
    fun aStoredIdIsAlwaysReused() {
        assertEquals(DeviceIdPlan.USE_STORED, deviceIdPlan(readFailed = false, stored = "abc123"))
    }

    @Test
    fun readFailureLogNeverClaimsANewId() {
        assertEquals("设备 id：读盘失败，本次沿用 未知（未重新生成）", deviceIdReadFailureLog(null))
        assertEquals("设备 id：读盘失败，本次沿用 未知（未重新生成）", deviceIdReadFailureLog("  "))
        assertEquals("设备 id：读盘失败，本次沿用 abc123（未重新生成）", deviceIdReadFailureLog("abc123"))
    }
}
