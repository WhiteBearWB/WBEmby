package com.whitebear.emby.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 详情页路由要能带上"是哪一集"（见 Routes.DETAIL）。
 *
 * 两条同时钉住：带集时查询参数逐字出现；不带集时路径与改前**逐字节相同**（老调用点 / 老深链不失效）。
 */
class DetailRouteTest {

    @Test
    fun `detail with an episode carries the episode id`() {
        val path = Routes.detail("abc", "ep1")
        assertTrue(path, path.startsWith("detail/abc?"))
        assertTrue(path, path.contains("episodeId=ep1"))
    }

    @Test
    fun `detail without an episode stays the old path`() {
        assertEquals("detail/abc", Routes.detail("abc"))
        assertEquals("detail/abc", Routes.detail("abc", null))
        assertEquals("detail/abc", Routes.detail("abc", ""))
        assertFalse(Routes.detail("abc").contains("episodeId"))
    }

    @Test
    fun `the route pattern keeps the old prefix and the optional episode`() {
        assertTrue(Routes.DETAIL.startsWith("detail/{itemId}"))
        assertTrue(Routes.DETAIL.contains("episodeId={episodeId}"))
    }
}