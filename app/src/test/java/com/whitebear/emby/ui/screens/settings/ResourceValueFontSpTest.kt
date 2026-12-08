package com.whitebear.emby.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「服务器」子页资源块：数值字号按位数缩档。
 *
 * 这条阶梯是用户口径的直接翻译（≤3 位 26sp，4 位 ≈22、5 位 ≈19、6 位 ≈17、≥7 位 ≈15），
 * 六位数必须完整显示 —— 所以这里既钉死每一档的字号，也钉死"位数只增不减号"这条不变量：
 * 只要它还成立，块内可用宽度不变时六位数就比三位数更好放。
 */
class ResourceValueFontSpTest {

    @Test
    fun `up to three digits keep the title size`() {
        assertEquals(26, resourceValueFontSp(0))
        assertEquals(26, resourceValueFontSp(1))
        assertEquals(26, resourceValueFontSp(3))
    }

    @Test
    fun `four to six digits step down one size at a time`() {
        assertEquals(22, resourceValueFontSp(4))
        assertEquals(19, resourceValueFontSp(5))
        assertEquals(17, resourceValueFontSp(6))
    }

    @Test
    fun `seven digits and beyond stay at the floor`() {
        assertEquals(15, resourceValueFontSp(7))
        assertEquals(15, resourceValueFontSp(8))
        assertEquals(15, resourceValueFontSp(12))
    }

    @Test
    fun `more digits never mean a bigger font`() {
        var previous = resourceValueFontSp(0)
        for (digits in 1..12) {
            val current = resourceValueFontSp(digits)
            assertTrue("digits=$digits 的字号不能比位数更少时更大", current <= previous)
            previous = current
        }
    }

    @Test
    fun `a six digit number is smaller than a three digit one`() {
        // 六位数放得下，靠的就是"比三位数小"这一档，而不是靠省略号。
        assertTrue(resourceValueFontSp(6) < resourceValueFontSp(3))
    }

    @Test
    fun `thousands separators do not count as digits`() {
        assertEquals(6, resourceValueDigits("123,456"))
        assertEquals(4, resourceValueDigits("1,234"))
        assertEquals(9, resourceValueDigits("123,456,789"))
    }

    @Test
    fun `the dash placeholder counts as zero digits`() {
        assertEquals(0, resourceValueDigits("—"))
        assertEquals(26, resourceValueFontSp(resourceValueDigits("—")))
    }
}
