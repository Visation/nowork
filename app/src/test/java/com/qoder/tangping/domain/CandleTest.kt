package com.qoder.tangping.domain

import com.qoder.tangping.data.StockMarket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 走势页（v3.1）的日 K 线解析。
 *
 * fixture 按 2026-11-24 从 web.ifzq.gtimg.cn/appstock/app/fqkline/get 取到的**真实返回**构造：
 * 行格式 `[日期, 开, 收, 高, 低, 量, (除权/回购说明对象)]`，A股 / 场内基金在 `qfqday` 里，
 * 港股 / 美股 / 可转债在 `day` 里，宽 6 或 7 都有可能。
 * 沙箱没有模拟器，走势页能不能画出真东西，全靠这里锁住。
 */
class CandleTest {

    private fun payload(key: String, field: String, rows: String): String =
        """{"code":0,"msg":"","data":{"$key":{"$field":[$rows],"qt":{"$field":[["2026-11-24","1","2","3","4","5"]]}}}}"""

    /** 贵州茅台 2023-08-03 首行 + 2026-11-24 末行（真实数值，末行只有 6 位） */
    private val maotai = payload(
        "sh600519", "qfqday",
        """["2026-11-24","1425.00","1445.98","1449.80","1420.00","17403"],""" +
                """["2023-08-03","1716.555","1725.025","1736.555","1697.055","21543.000"]"""
    )

    @Test
    fun qfqDayRowsBecomeFullCandlesSortedByDate() {
        val bars = parseCandles(maotai, "sh600519").getOrThrow()
        assertEquals(2, bars.size)
        assertEquals("升序：老的那根在前", "2023-08-03", bars[0].date)
        assertEquals(1716.555, bars[0].open, 1e-9)
        assertEquals(1725.025, bars[0].close, 1e-9)
        assertEquals(1736.555, bars[0].high, 1e-9)
        assertEquals(1697.055, bars[0].low, 1e-9)
        assertEquals("A股成交量按手", 21543.0, bars[0].volume, 1e-9)
        assertEquals(17403.0, bars[1].volume, 1e-9)
        assertEquals("2026-11-24", bars[1].date)
    }

    @Test
    fun plainDayFieldWorksForHongKongUsAndConvertibleBonds() {
        // 腾讯：实测走 day 字段，而且第一行带第 7 位的「回购」对象
        val hk = payload(
            "hk00700", "day",
            """["2023-08-24","321.000","325.200","328.000","321.000","22340826.000",{"cqr":"2023-08-24","HGcontent":"回购124.00万股，均价324.399港元"}],""" +
                    """["2026-11-24","352.000","342.800","353.000","341.400","14572028.0"]"""
        )
        val bars = parseCandles(hk, "hk00700").getOrThrow()
        assertEquals("第 7 位是对象也不能把整行挤掉", 2, bars.size)
        assertEquals(342.8, bars[1].close, 1e-9)
        assertEquals("港股按股", 14572028.0, bars[1].volume, 1e-9)
        assertTrue("qfqday 优先，但只有 day 时也得认", bars.none { it.high < it.low })

        // 美股（带交易所后缀）
        val us = payload(
            "usAAPL.OQ", "day",
            """["2026-11-23","347.87","349.08","352.60","345.44","58588703"]"""
        )
        val apple = parseCandles(us, "usAAPL.OQ").getOrThrow()
        assertEquals(347.87, apple[0].open, 1e-9)
        assertEquals(352.60, apple[0].high, 1e-9)
        assertEquals(345.44, apple[0].low, 1e-9)

        // 可转债：实测也是 day 字段
        val bond = payload(
            "sh113050", "day",
            """["2025-07-14","144.000","144.967","146.600","143.751","178604.000"]"""
        )
        assertEquals(144.967, parseCandles(bond, "sh113050").getOrThrow()[0].close, 1e-9)
    }

    @Test
    fun qfqdayWinsWhenBothFieldsArePresent() {
        val both = """{"data":{"sh600519":{"qfqday":[["2026-11-24","1.0","2.0","3.0","0.5","10"]],""" +
                """"day":[["2026-11-24","9.0","9.9","9.9","9.0","99"]]}}}"""
        val c = parseCandles(both, "sh600519").getOrThrow().single()
        assertEquals("前复权口径优先，和既有 parseKline 一致", 2.0, c.close, 1e-9)
    }

    @Test
    fun volumeMissingOrGarbageKeepsTheBarAndReadsZero() {
        val text = payload(
            "sh600519", "qfqday",
            """["2026-11-20","10","11","12","9"],""" +          // 压根没有第 6 位
                    """["2026-11-21","10","11","12","9","-"],""" +  // 占位符
                    """["2026-11-22","10","11","12","9","abc"],""" + // 非数字
                    """["2026-11-23","10","11","12","9","-5"],""" +  // 负数
                    """["2026-11-24","10","11","12","9","0"]"""
        )
        val bars = parseCandles(text, "sh600519").getOrThrow()
        assertEquals("量再脏也不能把整根丢掉（那是真实存在的一天）", 5, bars.size)
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0, 0.0), bars.map { it.volume })
    }

    /** 缺开 / 高 / 低时按收盘兜底，并且必须保证 high >= max(开,收) >= min(开,收) >= low */
    private fun assertOhlcSane(c: Candle) {
        assertTrue("${c.date} high 低于开盘", c.high >= c.open)
        assertTrue("${c.date} high 低于收盘", c.high >= c.close)
        assertTrue("${c.date} low 高于开盘", c.low <= c.open)
        assertTrue("${c.date} low 高于收盘", c.low <= c.close)
        assertTrue("${c.date} high 低于 low", c.high >= c.low)
    }

    @Test
    fun missingOhlcFallsBackToClose() {
        val text = payload(
            "sh600519", "qfqday",
            // 开=0（无效）→ 兜到收盘；高 / 低缺失
            """["2026-11-24","0.000","1445.98"]"""
        )
        val c = parseCandles(text, "sh600519").getOrThrow().single()
        assertEquals(1445.98, c.open, 1e-9)
        assertEquals(1445.98, c.close, 1e-9)
        assertEquals("高缺失 → 取开 / 收的大者", 1445.98, c.high, 1e-9)
        assertEquals("低缺失 → 取开 / 收的小者", 1445.98, c.low, 1e-9)
        assertOhlcSane(c)
    }

    @Test
    fun invertedOrPartialOhlcIsRepairedNotDrawnUpsideDown() {
        val text = payload(
            "sh600519", "qfqday",
            """["2026-11-20","1450.0","1445.98","1000.0","2000.0","100"],""" +   // 高低写反
                    """["2026-11-21","1430.0","1445.98","1432.0","1420.0","100"],""" + // 高 < 收
                    """["2026-11-22","1440.0","1435.0","1442.0","1436.0","100"],""" + // 低 > 收
                    """["2026-11-23","-","1435.0","-","-","100"]"""                  // 开 / 高 / 低全是占位
        )
        val bars = parseCandles(text, "sh600519").getOrThrow()
        assertEquals(4, bars.size)
        bars.forEach(::assertOhlcSane)
        assertEquals("倒挂的高 / 低被开收顶回来", 1450.0, bars[0].high, 1e-9)
        assertEquals(1445.98, bars[0].low, 1e-9)
        assertEquals(1445.98, bars[1].high, 1e-9)
        assertEquals(1435.0, bars[2].low, 1e-9)
        assertEquals("开缺失 → 收盘", 1435.0, bars[3].open, 1e-9)
    }

    @Test
    fun garbageRowsAreDroppedAndValidOnesSurvive() {
        val text = """{"data":{"sh600519":{"qfqday":[""" +
                """"just a string",""" +                                   // 不是数组
                    """["2026-11-24","1425.00","1445.98","1449.80","1420.00","17403"],""" +
                    """["2026-11-23","1425.00","abc"],""" +                // 收盘非数字
                    """["2026-11-22","1425.00","0"],""" +                  // 收盘 0：等于没价
                    """["2026-11-2","1425.00","1445.98"],""" +             // 日期不够长
                    """["2026-11-21"],""" +                                // 空壳
                    """[null,"1","2"],""" +                                // 日期是 null
                    """{"a":1},""" +                                       // 第 7 位那种对象直接当行
                    """["2026-11-20","1425.00","1445.98","1449.80","1420.00","17403"]]}}}"""
        val bars = parseCandles(text, "sh600519").getOrThrow()
        assertEquals("只剩两根真数据", 2, bars.size)
        assertEquals(listOf("2026-11-20", "2026-11-24"), bars.map { it.date })
    }

    @Test
    fun duplicateDatesCollapseAndDatesAreTruncatedToTenChars() {
        val text = payload(
            "sh600519", "qfqday",
            """["2026-11-24 15:00","1420.0","1440.0","1450.0","1410.0","100"],""" +
                    """["2026-11-24","1425.00","1445.98","1449.80","1420.00","17403"],""" +
                    """["2026-11-23","1430.0","1435.0","1436.0","1425.0","90"]"""
        )
        val bars = parseCandles(text, "sh600519").getOrThrow()
        assertEquals("同一天只留一条（后到的那条更接近最新快照）", 2, bars.size)
        assertEquals("2026-11-23", bars[0].date)
        assertEquals("2026-11-24", bars[1].date)
        assertEquals(1445.98, bars[1].close, 1e-9)
        bars.forEach { assertTrue(it.date.length == 10) }
    }

    @Test
    fun noDataFailsWithAChineseReasonInsteadOfAnEmptyChart() {
        fun fail(text: String, key: String = "sh600519"): String {
            val r = parseCandles(text, key)
            assertTrue("本该失败却成功了：$text", r.isFailure)
            val msg = r.exceptionOrNull()!!.message!!
            assertTrue("错误文案必须是中文：$msg", msg.any { it.code in 0x4E00..0x9FFF })
            return msg
        }
        assertTrue(fail(payload("sh600519", "qfqday", "")).contains("没有可画的日 K 线"))
        assertTrue(fail("""{"code":0,"data":{}}""").contains("没取到"))
        assertTrue(fail("""{"code":0,"data":{"sh600519":{}}}""").contains("qfqday"))
        assertTrue(fail("""{"code":0,"data":{"sh600519":{"qfqday":[{"x":1}]}}}""").contains("没有可画"))
        assertTrue("带上是哪只标的，用户才知道去哪改", fail("""{"data":{}}""", "usAAPL").contains("usAAPL"))
        assertTrue(fail("不是 JSON").contains("解析失败"))
        assertTrue(fail("").contains("解析失败"))
        assertTrue("空数组也不能画", fail("""{"data":{"sh600519":{"day":[]}}}""").contains("没有可画"))
        assertTrue(parseCandles(maotai, "hk00700").isFailure)
    }

    @Test
    fun trendKeyForUsCarriesExchangeSuffixLikeTheBaselineChainDoes() {
        // fetchCandles(quote) 用的是 klineKey，美股不带后缀时接口只给 2 根（实测），走势页就没东西可画
        val us = Quote(
            key = "usAAPL", name = "苹果", code = "AAPL.OQ", price = 349.08, prevClose = 347.87,
            change = 1.21, changePct = 0.35, time = "2026-11-23 16:00", board = Board.US
        )
        assertEquals("usAAPL.OQ", klineKey(us))
        assertEquals("sh600519", klineKey(us.copy(key = "sh600519", code = "600519", board = Board.SH_A)))
        assertEquals("hk00700", klineKey(us.copy(key = "hk00700", code = "00700", board = Board.HK)))
        assertEquals(
            "港股持仓填 00700 也能对上 key",
            "hk00700", klineKey(us.copy(key = "hk00700", code = "00700", board = Board.HK))
        )
        assertNull(parseTicker("", StockMarket.A_SHARE))
    }

    /** 既有链路（320 根 / 基线 / PriceBaseline）必须一字不变 —— 这里钉住它不被 v3.1 改坏 */
    @Test
    fun dailyBarAndParseKlineBehaviorIsUntouched() {
        val qfq = payload(
            "sh600519", "qfqday",
            """["2026-11-13","1420.0","1421.0","1430.0","1410.0","100"],""" +
                    """["2026-11-16","1430.0","1438.55","1440.0","1425.0","200"]"""
        )
        val bars = parseKline(qfq, "sh600519").getOrThrow()
        assertEquals(2, bars.size)
        assertEquals("2026-11-13", bars[0].date)
        assertEquals(1421.0, bars[0].close, 0.001)
        // DailyBar 还是「日期 + 收盘」两个字段，基线那套 (Gains / PriceBaseline) 拿不到新字段
        val onlyTwo = DailyBar("2026-11-13", 1421.0)
        assertEquals("2026-11-13", onlyTwo.date)
        assertEquals(1421.0, onlyTwo.close, 1e-9)
        assertTrue(parseKline("不是 JSON", "sh600519").isFailure)
        assertTrue(parseKline("""{"data":{}}""", "sh600519").isFailure)
        assertTrue(parseKline("""{"data":{"sh600519":{"qfqday":[]}}}""", "sh600519").isFailure)
    }

    @Test
    fun priceFormattingIsSharedAndUnchanged() {
        // 从 Quote.priceText 抽出来的口径：港股 / 可转债 3 位，其余 2 位，尾随 0 去掉
        assertEquals("1445.98", publicPrice(1445.98, Board.SH_A))
        assertEquals("342.8", publicPrice(342.8, Board.HK))
        assertEquals("144.967", publicPrice(144.967, Board.SH_BOND))
        assertEquals("349.08", publicPrice(349.08, Board.US))
        assertEquals("整价不带小数点", "10", publicPrice(10.0, Board.SH_A))
        assertEquals("非有限值写破折号而不是 NaN", "—", publicPrice(Double.NaN, Board.SH_A))
        assertEquals("—", publicPrice(Double.POSITIVE_INFINITY, Board.HK))
        val q = Quote(
            "sh600519", "贵州茅台", "600519", 1445.98, 1425.0, 20.98, 1.47,
            "20261124150001", Board.SH_A
        )
        assertEquals("卡片上的写法没变", "1445.98", q.priceText)
        assertEquals("¥", q.moneyUnit)
        assertEquals("HK\$", q.copy(board = Board.HK).moneyUnit)
        assertEquals("\$", q.copy(board = Board.US).moneyUnit)
    }
}
