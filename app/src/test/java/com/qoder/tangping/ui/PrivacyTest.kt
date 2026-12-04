package com.qoder.tangping.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * v2.7 隐藏金额：金额一律变掩码，**百分比必须照常显示**（用户就是要把百分比给别人看）。
 * Privacy 是全局快照状态，每个用例跑完都要复位，免得污染别的测试。
 * v4.0 只动了显示精度：这些期望值里的数字全变成四舍五入固定三位（`52.300%`、`650.000万`），
 * 掩码口径一个字没动，`digits = 0` 那一档也照旧给整数百分比。
 */
class PrivacyTest {

    @After
    fun reset() {
        Privacy.hideAmounts = false
    }

    @Test
    fun amountsAreMaskedWhenHidden() {
        Privacy.hideAmounts = true
        assertEquals(Privacy.MASK, wan(6_500_000.0))
        assertEquals(Privacy.MASK, wan(3_500.0))
        assertEquals(Privacy.MASK, wan(0.0))
        assertEquals(Privacy.MASK, wan(-1_200.0))
        assertEquals(Privacy.MASK, yuan(123_456.0))
        assertEquals(Privacy.MASK, amountNum(1438.55))
    }

    @Test
    fun percentagesSurviveHiding() {
        Privacy.hideAmounts = true
        assertEquals("52.300%", pct(0.523))
        assertEquals("100%", pct(1.0, digits = 0))
        assertEquals("+30.000%", signedPct(30.0))
        assertEquals("-25.000%", signedPct(-25.0))
    }

    @Test
    fun shownAgainAfterTogglingBack() {
        Privacy.hideAmounts = true
        assertEquals(Privacy.MASK, wan(6_500_000.0))
        Privacy.hideAmounts = false
        assertEquals("650.000万", wan(6_500_000.0))
        assertEquals("123,456.000", yuan(123_456.0))
        assertEquals("1,438.550", amountNum(1438.55))
    }

    /** 编辑弹窗里的股数 / 年限 / 现价走 numText，不受隐藏影响，否则没法改数 */
    @Test
    fun editingNumbersStayReadable() {
        Privacy.hideAmounts = true
        assertEquals("100", numText(100.0))
        assertEquals("1438.55", numText(1438.55))
        assertNotEquals(Privacy.MASK, numText(6_500_000.0))
    }
}