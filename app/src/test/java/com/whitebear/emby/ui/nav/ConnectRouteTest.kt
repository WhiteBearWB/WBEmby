package com.whitebear.emby.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「添加服务器」的路由回归：这条链路上曾经有一个致命细节——连接页自带"已有会话就直接进首页"的
 * 自动跳转，而「添加服务器」恰恰是在**已有会话**时点的，于是点下去立刻被弹回首页（用户读作
 * "点添加服务器直接进到了当前服务器"）。
 *
 * 修法是把"添加"意图编进路由（`add=true`），由 AppNav 在添加入口上关掉那次跳转。这里钉住两件事：
 *  1. 添加入口一定带 `add=true`；
 *  2. 目的地声明的参数名就叫 `add`，否则 AppNav 读出来的永远是默认 false。
 */
class ConnectRouteTest {

    @Test
    fun addServerRouteCarriesAddFlag() {
        assertEquals("connect?add=true", Routes.connect())
        assertEquals("connect?add=true", Routes.connect(adding = true))
    }

    @Test
    fun plainConnectRouteStaysBare() {
        // 不带参数的裸路径仍可导航：目的地的 add 有默认值 false（老行为：已登录就直接进首页）。
        assertEquals("connect", Routes.connect(adding = false))
    }

    @Test
    fun connectDestinationDeclaresAddArgument() {
        assertEquals("connect?add={add}", Routes.CONNECT)
        assertTrue(Routes.CONNECT.startsWith("connect?"))
        assertTrue(Routes.connect().startsWith("connect?"))
    }
}
