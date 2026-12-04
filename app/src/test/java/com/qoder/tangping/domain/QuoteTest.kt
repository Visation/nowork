package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.StockMarket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 代码识别 + 行情解析。
 * fixture 的字段位置按 qt.gtimg.cn 的真实返回（2026-11-10 抓取）构造：
 * 1=名称 2=代码 3=现价 4=昨收 30=时间 31=涨跌 32=涨跌%
 */
class QuoteTest {

    private fun line(key: String, vararg overrides: Pair<Int, String>): String {
        val f = MutableList(40) { "0" }
        f[0] = "51"
        overrides.forEach { (i, v) -> f[i] = v }
        return "v_" + key + "=\"" + f.joinToString("~") + "\";"
    }

    private val sh = line(
        "sh600519",
        1 to "贵州茅台", 2 to "600519", 3 to "1439.00", 4 to "1444.99",
        30 to "20261110161453", 31 to "-5.99", 32 to "-0.41"
    )
    private val star = line(
        "sh688111",
        1 to "金山办公", 2 to "688111", 3 to "224.98", 4 to "225.60",
        30 to "20261110161449", 31 to "-0.62", 32 to "-0.27"
    )
    private val hk = line(
        "hk00700",
        1 to "腾讯控股", 2 to "00700", 3 to "417.800", 4 to "418.400",
        30 to "2026-11-10 16:08:41", 31 to "-0.600", 32 to "-0.14"
    )
    private val us = line(
        "usAAPL",
        1 to "苹果", 2 to "AAPL.OQ", 3 to "348.55", 4 to "350.69",
        30 to "2026-11-10 14:45:40", 31 to "-2.14", 32 to "-0.61"
    )
    private val fixture = sh + "\n" + star + "\n" + hk + "\n" + us

    private fun tk(input: String) = parseTicker(input)!!

    @Test
    fun tickerCoversAllBoards() {
        assertEquals(Board.SH_A, tk("600519").board)
        assertEquals("sh600519", tk("600519").key)
        assertEquals(Board.STAR, tk("688111").board)
        assertEquals(Board.STAR, tk("689009").board)
        assertEquals(Board.CHINEXT, tk("300750").board)
        assertEquals(Board.CHINEXT, tk("301257").board)
        assertEquals(Board.SZ_A, tk("000001").board)
        assertEquals("sz000001", tk("000001").key)

        // 港股：不足 5 位自动补零
        assertEquals("hk00700", tk("00700").key)
        assertEquals("hk00700", tk("700").key)
        assertEquals(Board.HK, tk("00700").board)

        // 美股
        assertEquals("usAAPL", tk("AAPL").key)
        assertEquals(Board.US, tk("AAPL").board)
        assertEquals("usBRK.B", tk("BRK.B").key)
    }

    @Test
    fun tickerAcceptsPrefixAndSuffix() {
        assertEquals("sh600519", tk("sh600519").key)
        assertEquals("sz000001", tk("SZ000001").key)
        assertEquals("hk00700", tk("hk00700").key)
        assertEquals("usAAPL", tk("usAAPL").key)
        assertEquals("sh600519", tk("600519.SH").key)
        assertEquals("sz000001", tk("000001.SZ").key)
        assertEquals("hk00700", tk("00700.HK").key)
        assertEquals("usAAPL", tk("aapl.us").key)
        assertEquals(StockMarket.A_SHARE, tk("688111").market)
        assertEquals(StockMarket.HK_SHARE, tk("00700").market)
        assertEquals(StockMarket.US_SHARE, tk("AAPL").market)
        assertEquals("sh600519", tk("  600519  ").key)
    }

    @Test
    fun tickerRejectsBadInput() {
        assertEquals(null, parseTicker(""))
        assertEquals(null, parseTicker("   "))
        assertEquals(null, parseTicker("1234567"))
        assertEquals(null, parseTicker("400001"))   // 北交所接口不支持
        assertEquals(null, parseTicker("6****1"))
        assertEquals(null, parseTicker("600519.XX"))
    }

    /** 躺平人群大量持有场内基金和可转债，这些代码同样能查行情 */
    @Test
    fun tickerRecognizesFundsAndConvertibleBonds() {
        assertEquals(Board.SH_FUND, tk("510300").board)
        assertEquals("sh510300", tk("510300").key)
        assertEquals(Board.SH_FUND, tk("588000").board)
        assertEquals(Board.SZ_FUND, tk("159915").board)
        assertEquals("sz159915", tk("159915").key)
        assertEquals(Board.SZ_FUND, tk("161725").board)
        assertEquals(Board.SH_BOND, tk("113050").board)
        assertEquals(Board.SZ_BOND, tk("123120").board)
        assertEquals(StockMarket.A_SHARE, tk("510300").market)
        assertEquals("CNY", tk("159915").board.currencyCode)
        assertEquals("sh510300", tk("510300.SH").key)
    }

    @Test
    fun parseQuoteFromRealFieldLayout() {
        val a = parseQuote(fixture, tk("600519")).getOrThrow()
        assertEquals("贵州茅台", a.name)
        assertEquals(1439.0, a.price, 0.001)
        assertEquals(1444.99, a.prevClose, 0.001)
        assertEquals(-5.99, a.change, 0.001)
        assertEquals(-0.41, a.changePct, 0.001)
        assertEquals("2026-11-10 16:14", a.time)
        assertEquals(false, a.up)
        assertEquals("1439", a.priceText)

        val k = parseQuote(fixture, tk("688111")).getOrThrow()
        assertEquals("金山办公", k.name)
        assertEquals("科创板", k.board.label)

        val h = parseQuote(fixture, tk("700")).getOrThrow()
        assertEquals("腾讯控股", h.name)
        assertEquals(417.8, h.price, 0.001)
        assertEquals("HK\$", h.moneyUnit)
        assertEquals("HKD", h.board.currencyCode)
        assertEquals("417.8", h.priceText)
        assertEquals(-0.14, h.changePct, 0.001)

        val u = parseQuote(fixture, tk("AAPL")).getOrThrow()
        assertEquals("苹果", u.name)
        assertEquals(348.55, u.price, 0.001)
        assertEquals("\$", u.moneyUnit)
        assertEquals("2026-11-10 14:45", u.time)
    }

    @Test
    fun parseQuoteFailsGracefully() {
        val missing = parseQuote(fixture, tk("000002"))
        assertTrue(missing.isFailure)
        assertTrue(missing.exceptionOrNull()!!.message!!.contains("没查到"))

        val noPrice = parseQuote(line("sz000001", 1 to "平安银行", 3 to "0.00"), tk("000001"))
        assertTrue(noPrice.isFailure)
        assertTrue(noPrice.exceptionOrNull()!!.message!!.contains("没有返回有效价格"))

        val short = parseQuote("v_sz000001=\"51~平安银行~000001~11.86~11.89\";", tk("000001"))
        assertTrue(short.isFailure)
        assertTrue(short.exceptionOrNull()!!.message!!.contains("格式变了"))
    }

    @Test
    fun prettyTimeHandlesBothFormats() {
        assertEquals("2026-11-10 16:14", prettyTime("20261110161453"))
        assertEquals("2026-11-10 16:08", prettyTime("2026-11-10 16:08:41"))
        assertEquals("2026-11-10 16:08", prettyTime("2026/11/10 16:08:41"))
        assertEquals("", prettyTime(""))
    }

    // ---------- 港元折算 ----------

    private fun hkdData() = AppData(
        settings = Settings(hkdToCny = 0.92, usdToCny = 7.1),
        entries = listOf(
            AssetEntry(
                categoryId = Builtins.STOCK, name = "腾讯", market = StockMarket.HK_SHARE,
                currency = Currency.HKD, code = "00700", shares = 1000.0, pricePerShare = 417.8
            ),
            AssetEntry(
                categoryId = Builtins.BANK, name = "港元存款", currency = Currency.HKD,
                amount = 100_000.0
            )
        )
    )

    @Test
    fun hkdPositionsConvertToCny() {
        val d = hkdData()
        val plan = computePlan(d)
        assertEquals(1000.0 * 417.8 * 0.92 + 100_000.0 * 0.92, plan.totalNow, 1.0)
        assertEquals(384_376.0, d.entries[0].valueCny(d.settings), 1.0)
        assertEquals("港元", currencyLabel(Currency.HKD))
    }

    @Test
    fun hkdMonthlyAddIsConverted() {
        val d = hkdData().let { x ->
            x.copy(entries = x.entries.map { it.copy(monthlyAdd = 1000.0) })
        }
        assertEquals(2000.0 * 0.92, computePlan(d).monthlyAddTotal, 1.0)
    }

    @Test
    fun quoteFieldsSurviveJsonRoundTrip() {
        val d = hkdData()
        val back = com.qoder.tangping.data.Store.decode(com.qoder.tangping.data.Store.encode(d))!!
        assertEquals("00700", back.entries[0].code)
        assertEquals(0.92, back.settings.hkdToCny, 1e-6)
        assertEquals(computePlan(d).totalNow, computePlan(back).totalNow, 1.0)
    }
}
