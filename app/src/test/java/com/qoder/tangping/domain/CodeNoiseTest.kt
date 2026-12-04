package com.qoder.tangping.domain

import com.qoder.tangping.data.StockMarket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v2.6：港股询价失败的真实成因回归。
 * 这里的每一条写法都是排查时在真接口上跑过、修复前确实失败（或查成另一只股票）的输入。
 */
class CodeNoiseTest {

    private fun key(input: String, market: StockMarket? = null) = parseTicker(input, market)?.key

    @Test
    fun fullWidthDigitsFromChineseImeAreTheSameStock() {
        // 修复前：key = hk００７００ →「没查到 ００７００」
        assertEquals("hk00700", key("００７００"))
        assertEquals("hk00700", key("００７００.HK"))
        assertEquals("sh600519", key("６００５１９"))
        assertEquals("usAAPL", key("ａａｐｌ"))
        assertEquals("00700", normalizeCode(" ００７００ "))
    }

    @Test
    fun marketTagWithColonDotOrDash() {
        assertEquals("hk00700", key("HK:00700"))
        assertEquals("hk00700", key("HK.00700"))
        assertEquals("hk00700", key("hk.00700"))
        assertEquals("hk00700", key("00700-HK"))
        assertEquals("hk00700", key("00700 HK"))
        assertEquals("hk00700", key("00700HK"))
        assertEquals("sh600519", key("600519 SH"))
        assertEquals("usAAPL", key("US:AAPL"))
    }

    @Test
    fun pastedNameAndSymbolsAreStripped() {
        assertEquals("hk00700", key("腾讯控股(00700)"))
        assertEquals("hk00700", key("腾讯控股 00700.HK"))
        assertEquals("hk00700", key("00700（腾讯）"))
        assertEquals("hk00700", key("\$00700"))
        assertEquals("hk00700", key("00700。"))
        assertEquals("hk00700", key("，00700"))
        assertEquals("hk00700", key("00700.HK("))
        assertEquals("hk00700", key("00700\t"))
    }

    @Test
    fun sixDigitZeroPaddedHkNeedsTheMarketHint() {
        // 没有上下文时 000700 确实是深A「模塑科技」，不能乱改
        assertEquals("sz000700", key("000700"))
        assertEquals(Board.SZ_A, parseTicker("000700")?.board)
        // 标的已经选了港股，就按港股查，而不是静默查成另一只股票
        assertEquals("hk00700", key("000700", StockMarket.HK_SHARE))
        assertEquals("hk09988", key("009988", StockMarket.HK_SHARE))
        assertEquals("hk00005", key("000005", StockMarket.HK_SHARE))
        // A股 / 美股上下文不影响 6 位 A 股代码
        assertEquals("sz000700", key("000700", StockMarket.A_SHARE))
        assertEquals("sh600519", key("600519", StockMarket.HK_SHARE))
    }

    @Test
    fun normalCodesKeepWorkingExactlyAsBefore() {
        assertEquals("sh600519", key("600519"))
        assertEquals("sh688111", key("688111"))
        assertEquals("sz300750", key("300750"))
        assertEquals("sh510300", key("510300"))
        assertEquals("sz159915", key("159915"))
        assertEquals("sh113050", key("113050"))
        assertEquals("hk00700", key("00700"))
        assertEquals("hk00700", key("700"))
        assertEquals("hk09988", key("9988.HK"))
        assertEquals("usAAPL", key("AAPL"))
        assertEquals("usBRK.B", key("BRK.B"))
        assertEquals("usAAPL", key("AAPL.US"))
        // 中文不是代码字符，纯名字不该被当成美股代码
        assertNull(parseTicker("腾讯控股"))
        assertNull(parseTicker(""))
        assertNull(parseTicker("   "))
    }

    @Test
    fun ambiguousPastedTextPrefersTheSelectedMarket() {
        // 「700 00700」两段都能解析时，优先和标的市场一致的那段
        assertEquals("hk00700", key("腾讯 00700 港股", StockMarket.HK_SHARE))
        assertEquals("sh600519", key("茅台 600519 沪A", StockMarket.A_SHARE))
    }

    @Test
    fun notFoundMessageSaysWhichKeyWasQueriedAndHowToWriteIt() {
        val hk = parseTicker("00700")!!
        val hkMsg = notFoundMessage(hk)
        assertTrue(hkMsg.contains("hk00700"))
        assertTrue(hkMsg.contains("5 位以内"))
        assertTrue(hkMsg.contains("000700"))
        val us = notFoundMessage(parseTicker("AAPL")!!)
        assertTrue(us.contains("usAAPL"))
        assertTrue(us.contains("BRK.B"))
        val a = notFoundMessage(parseTicker("600519")!!)
        assertTrue(a.contains("sh600519"))
    }

    @Test
    fun marketConflictBlocksOverwritingAHkHoldingWithAnASharePrice() {
        val asx = Quote(
            key = "sz000700", name = "模塑科技", code = "000700", price = 15.6, prevClose = 15.19,
            change = 0.4, changePct = 2.6, time = "2026-11-17 11:19", board = Board.SZ_A
        )
        val note = marketConflictNote(StockMarket.HK_SHARE, "腾讯控股", asx)
        assertNotNull("标的写着港股却查成深A，必须拦住", note)
        assertTrue(note!!.contains("腾讯控股"))
        assertTrue(note.contains("模塑科技"))
        assertTrue(note.contains("已跳过不覆盖"))

        val hk = Quote(
            key = "hk00700", name = "腾讯控股", code = "00700", price = 381.0, prevClose = 390.4,
            change = -9.4, changePct = -2.41, time = "2026-11-17 11:04", board = Board.HK
        )
        assertNull(marketConflictNote(StockMarket.HK_SHARE, "腾讯控股", hk))
        // 老数据市场没填对（默认 A股）时按代码纠正，不算冲突
        assertNull(marketConflictNote(StockMarket.A_SHARE, "腾讯控股", hk))
        // 美股持仓查成港股同样要拦
        assertNotNull(marketConflictNote(StockMarket.US_SHARE, "腾讯 ADR", hk))
    }
}