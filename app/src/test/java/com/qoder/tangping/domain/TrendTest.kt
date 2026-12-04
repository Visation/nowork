package com.qoder.tangping.domain

import com.qoder.tangping.data.StockMarket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/**
 * 走势页（v3.1）的全部纯逻辑：周期裁剪、均线、屏幕像素 ↔ 第几根、价格轴、涨跌判定、成交量文案、内存缓存。
 *
 * 沙箱没有模拟器也没有 /dev/kvm，Compose 画出来的东西没人眼看过，所以「按在第几个像素上是第几根」
 * 「不足窗口会不会编出均线」这类会让图说谎的事情只能在这里钉死，绘制层只负责把坐标连成线。
 */
class TrendTest {

    private companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 11, 24)
    }

    private fun bar(
        date: String,
        open: Double = 10.0,
        close: Double = 11.0,
        high: Double = 12.0,
        low: Double = 9.0,
        volume: Double = 100.0
    ) = Candle(date, open, close, high, low, volume)

    /** 连续日历日的序列，末日 = [last]，收 = 开 = 100 + i，高 = 收 + 1，低 = 收 - 1 */
    private fun daily(n: Int, last: LocalDate = TODAY): List<Candle> =
        (0 until n).map { i ->
            val d = last.minusDays((n - 1 - i).toLong())
            bar(d.toString(), 100.0 + i, 100.0 + i, 101.0 + i, 99.0 + i, 1000.0 + i)
        }

    // ===== 周期裁剪 =====

    @Test
    fun rangesClipByRealCalendarMonthsNotByBarCount() {
        val bars = daily(400) // 2025-10-21 ~ 2026-11-24
        assertSame("「全部」原样返回，不复制", bars, sliceCandles(bars, TrendRange.ALL, TODAY))

        TrendRange.values().filter { it.months > 0 }.forEach { r ->
            val cut = TODAY.minusMonths(r.months.toLong())
            val v = sliceCandles(bars, r, TODAY)
            assertEquals("${r.label} 第一根正好落在起算日", cut.toString(), v.first().date)
            assertEquals("${r.label} 最后一根是最新一根", TODAY.toString(), v.last().date)
            assertEquals(
                "${r.label} 覆盖这段日历天数（含首含尾）",
                ChronoUnit.DAYS.between(cut, TODAY) + 1,
                v.size.toLong()
            )
            assertTrue("${r.label} 该比全部短", v.size < bars.size)
        }
        // 手算过的一档，证明上面那条 ChronoUnit 断言不是自证
        assertEquals(32, sliceCandles(bars, TrendRange.ONE_MONTH, TODAY).size)
    }

    @Test
    fun clippingAnchorsOnTheNewestBarWhenTodayIsUnusable() {
        val bars = daily(60, last = TODAY)
        // 不传 today：周末 / 休市时「今天」根本没有 bar，锚点必须落在最新那根上
        assertEquals(32, sliceCandles(bars, TrendRange.ONE_MONTH, null).size)
        assertEquals(TODAY.toString(), sliceCandles(bars, TrendRange.ONE_MONTH, null).last().date)
        // 历史比周期短 → 有多少给多少，不假装凑满
        val short = daily(9)
        assertEquals(9, sliceCandles(short, TrendRange.ONE_YEAR, TODAY).size)
        assertTrue(sliceCandles(emptyList(), TrendRange.ONE_MONTH, TODAY).isEmpty())
    }

    @Test
    fun unparseableOrAncientDatesNeverCrashTheClip() {
        val junk = listOf(bar("不是日期", volume = 1.0), bar("2026-11-24 15:00"))
        // 拿不到锚点就原样返回，而不是抛异常或裁成空图
        assertEquals(junk, sliceCandles(junk, TrendRange.ONE_MONTH, null))
        // today 远到数据之外 → 空，界面走「这个周期里一根都没有」那条文案
        assertTrue(sliceCandles(daily(30), TrendRange.ONE_MONTH, TODAY.plusMonths(13)).isEmpty())
    }

    @Test
    fun rangeTextTellsTheTruthWhenHistoryIsShort() {
        val bars = daily(20)
        assertEquals("2026-11-05 ~ 2026-11-24 · 20 根", actualRangeText(bars, TrendRange.ALL, 20))

        val short = actualRangeText(bars, TrendRange.ONE_YEAR, 20)
        assertTrue(short.startsWith("2026-11-05 ~ 2026-11-24 · 20 根"))
        assertTrue("取不满就写明白接口一共给多少根", short.contains("近1年取不满") && short.contains("一共 20 根"))
        // 确实裁掉了东西 → 不该出现「取不满」
        assertFalse(actualRangeText(daily(20), TrendRange.ONE_MONTH, 400).contains("取不满"))
        assertEquals("没有可画的日线", actualRangeText(emptyList(), TrendRange.ONE_MONTH, 0))
    }

    // ===== 均线 =====

    @Test
    fun movingAverageNeverInventsValuesForShortWindows() {
        val closes = listOf(10.0, 20.0, 30.0, 40.0)
        val ma5 = movingAverage(closes, 5)
        assertEquals(4, ma5.size)
        assertTrue("不足 5 个点时一个 MA5 都不许编", ma5.all { it == null })

        assertEquals(closes, movingAverage(closes, 1))
        val ma3 = movingAverage(closes, 3)
        assertNull(ma3[0])
        assertNull(ma3[1])
        assertEquals(20.0, ma3[2]!!, 1e-9) // (10+20+30)/3
        assertEquals(30.0, ma3[3]!!, 1e-9) // (20+30+40)/3
        assertTrue(movingAverage(emptyList(), 5).isEmpty())
        assertTrue("窗口非法时全 null，让界面断开而不是画一条 0 线", movingAverage(closes, 0).all { it == null })
        assertTrue(movingAverage(closes, -3).all { it == null })
    }

    @Test
    fun maIsAlignedToTheVisibleWindowFromTheWholeHistory() {
        val bars = (1..10).mapIndexed { i, c ->
            bar(TODAY.minusDays((9 - i).toLong()).toString(), c.toDouble(), c.toDouble(), c.toDouble(), c.toDouble())
        }
        // MA3 落在每根的前一根价位上（收盘价 1..10）：第 i 根 = i，从第 3 根起才有值
        assertEquals(listOf(2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0), maSeries(bars, 3).filterNotNull())
        // 窗口只留最后 3 根，但均线用整段历史算完再对齐 —— 否则「近1月」的 MA20 头 19 天会整段空白
        assertEquals(listOf(6.0, 7.0, 8.0), maAligned(bars, 7, 5))
        assertEquals(listOf(8.0), maAligned(bars, 9, 5))
        val whole = maAligned(bars, 0, 5)
        assertEquals(10, whole.size)
        assertTrue("from=0 时前 4 个点仍然必须是 null", whole.take(4).all { it == null })
        assertTrue(maAligned(bars, 99, 5).isEmpty())
        assertTrue(maAligned(emptyList(), 0, 5).isEmpty())
    }

    // ===== 像素 ↔ 第几根（十字光标） =====

    @Test
    fun crosshairIndexRoundTripsForEveryBarOnEveryWidth() {
        listOf(360f, 320f, 412f, 10f, 1f, 1080f).forEach { w ->
            for (n in listOf(1, 2, 3, 5, 21, 64, 244, 800)) {
                for (i in 0 until n) {
                    assertEquals(
                        "w=$w n=$n 第 $i 根的中心按回去必须还是第 $i 根",
                        i, indexForX(slotCenterX(i, 0f, w, n), 0f, w, n)
                    )
                }
            }
        }
    }

    @Test
    fun crosshairIndexHandlesFirstLastAndOutOfRange() {
        val w = 360f
        val n = 60
        assertEquals("最左边算第一根", 0, indexForX(0f, 0f, w, n))
        assertEquals("最后一根的中心", n - 1, indexForX(slotCenterX(n - 1, 0f, w, n), 0f, w, n))
        assertEquals("最右那一像素仍是最后一根", n - 1, indexForX(w - 0.01f, 0f, w, n))
        assertEquals("拖出右边界夹到最后一根", n - 1, indexForX(w + 999f, 0f, w, n))
        assertEquals("拖出左边界夹到第一根", 0, indexForX(-999f, 0f, w, n))
        assertEquals("一根都没有时返回 -1，界面继续显示「最新一根」", -1, indexForX(10f, 0f, w, 0))
        assertEquals("负数根同等于没有，返回 -1", -1, indexForX(10f, 0f, w, -5))
        assertEquals("宽度塌成 0 也返回第 0 根而不是除零", 0, indexForX(10f, 100f, 100f, n))
        assertEquals(0, indexForX(Float.NaN, 0f, w, n))
        assertEquals(n - 1, indexForX(Float.POSITIVE_INFINITY, 0f, w, n))
        assertEquals(0, indexForX(Float.NEGATIVE_INFINITY, 0f, w, n))
        // 左边被价格刻度占掉一列时同样自洽
        for (i in 0 until n) {
            assertEquals(i, indexForX(slotCenterX(i, 40f, w, n), 40f, w, n))
        }
        // 每根里第一个像素和最后一个像素都落在同一根上
        val slot = slotWidth(0f, w, n)
        for (i in 0 until n) {
            assertEquals(i, indexForX(i * slot + 0.01f, 0f, w, n))
            assertEquals(i, indexForX((i + 1) * slot - 0.01f, 0f, w, n))
        }
    }

    @Test
    fun slotCentersStayInsideTheCanvasAndAreEvenlySpaced() {
        val w = 360f
        assertEquals("单根落在正中", 180f, slotCenterX(0, 0f, w, 1), 0.01f)
        assertEquals("没有 bar 时不瞎画", 0f, slotCenterX(0, 0f, w, 0), 0f)
        assertTrue(slotCenterX(0, 0f, w, 60) > 0f)
        assertTrue("末根中心不贴右边，不会被裁掉", slotCenterX(59, 0f, w, 60) < w)
        assertTrue("越界下标也夹在合法范围内", slotCenterX(999, 0f, w, 60) < w)
        var prev = -1f
        for (i in 0 until 60) {
            val x = slotCenterX(i, 0f, w, 60)
            assertTrue("x 必须单调递增", x > prev)
            assertTrue("坐标必须有限", x.isFinite())
            prev = x
        }
        assertEquals(6f, slotWidth(0f, w, 60), 1e-4f)
        assertEquals(0f, slotWidth(0f, w, 0), 0f)
        assertEquals("反向宽度不可能是正的", 0f, slotWidth(w, 0f, 60), 0f)
    }

    // ===== 价格轴 / 坐标换算：任何输入都不能画出 NaN 或颠倒的轴 =====

    @Test
    fun priceBoundsAlwaysYieldAFinitePositiveSpan() {
        assertEquals(0.0 to 1.0, priceBounds(emptyList()))
        assertEquals(0.0 to 1.0, priceBounds(listOf(Double.NaN, Double.POSITIVE_INFINITY)))

        val flat = priceBounds(listOf(100.0, 100.0, 100.0)) // 一字板
        assertTrue("最高=最低也要撑开，否则除零", flat.second > flat.first)
        assertTrue(flat.first < 100.0 && flat.second > 100.0)

        val zero = priceBounds(listOf(0.0, 0.0))
        assertTrue(zero.second > zero.first)
        assertTrue("股价轴不会出现负数", zero.first >= 0.0)

        val one = priceBounds(listOf(1445.98))
        assertTrue(one.second > one.first && one.first < 1445.98 && one.second > 1445.98)

        val wild = priceBounds(listOf(-5.0, 1e6, 20.0))
        assertTrue("负值被夹到 0", wild.first >= 0.0)
        assertTrue(wild.second > wild.first)
        assertTrue(wild.first.isFinite() && wild.second.isFinite())

        // 真实茅台这一段：轴必须把影线整段包住
        val real = priceBounds(listOf(1415.0, 1449.8, 1420.0, 1430.0))
        assertTrue(real.first < 1415.0 && real.second > 1449.8)
    }

    @Test
    fun valueToPixelIsClampedInsideThePlotArea() {
        val (lo, hi) = priceBounds(listOf(10.0, 20.0))
        assertEquals("轴顶端对应最高价", 20f, yFor(hi, 20f, 200f, lo, hi), 0.01f)
        assertEquals("轴底端对应最低价", 200f, yFor(lo, 20f, 200f, lo, hi), 0.01f)
        assertTrue("高于轴的极值夹在画布内", yFor(1e9, 20f, 200f, lo, hi) >= 20f)
        assertTrue(yFor(-1e9, 20f, 200f, lo, hi) <= 200f)
        assertEquals("脏值贴基线，绝不返回 NaN", 200f, yFor(Double.NaN, 20f, 200f, lo, hi), 0f)
        assertEquals("轴塌了也贴基线", 200f, yFor(15.0, 20f, 200f, 15.0, 15.0), 0f)
        assertEquals("画布高度塌了返回 bottom", 20f, yFor(15.0, 200f, 20f, lo, hi), 0f)
        for (v in listOf(0.0, 5.0, 12.5, 30.0, 1e12, -1e12, Double.NaN)) {
            val y = yFor(v, 20f, 200f, lo, hi)
            assertTrue("$v -> $y", y.isFinite() && y >= 20f && y <= 200f)
        }
    }

    @Test
    fun volumeFractionHandlesMissingVolume() {
        assertEquals(1f, volumeFraction(500.0, 500.0), 1e-6f)
        assertEquals(0.5f, volumeFraction(250.0, 500.0), 1e-6f)
        assertEquals("接口没给量 → 0，绘制层改说一句中文而不是画平线", 0f, volumeFraction(0.0, 500.0), 0f)
        assertEquals(0f, volumeFraction(-5.0, 500.0), 0f)
        assertEquals(0f, volumeFraction(100.0, 0.0), 0f)
        assertEquals(0f, volumeFraction(Double.NaN, 500.0), 0f)
        assertEquals("超量也夹到 1", 1f, volumeFraction(1e9, 500.0), 0f)
    }

    // ===== 涨跌判定与读数 =====

    @Test
    fun upIsRedAndDownIsGreenUsingTheSameRuleAsTheCards() {
        assertTrue("平盘算红（和 EntryCard 的 pnl >= 0 一个口径）", isRising(0.0))
        assertTrue(isRising(0.01))
        assertFalse(isRising(-0.01))
        assertFalse(isRising(-1445.98))
        assertFalse("NaN 不算涨", isRising(Double.NaN))

        assertTrue(candleIsRising(bar("2026-11-24", open = 1425.0, close = 1445.98)))
        assertFalse(candleIsRising(bar("2026-11-24", open = 1445.98, close = 1425.0)))
        assertTrue("开=收 的十字星画红", candleIsRising(bar("2026-11-24", open = 1440.0, close = 1440.0)))
    }

    @Test
    fun barChangeHasNoPreviousForTheFirstBar() {
        val bars = listOf(
            bar("2026-11-20", close = 10.0),
            bar("2026-11-23", close = 12.0),
            bar("2026-11-24", close = 6.0)
        )
        assertNull("第一根没有上一根，写「—」而不是 +0.00%", barChange(bars, 0).first)
        assertNull(barChange(bars, 0).second)
        assertEquals(2.0, barChange(bars, 1).first!!, 1e-9)
        assertEquals(20.0, barChange(bars, 1).second!!, 1e-9)
        assertEquals(-6.0, barChange(bars, 2).first!!, 1e-9)
        assertEquals(-50.0, barChange(bars, 2).second!!, 1e-9)
        assertNull(barChange(bars, 9).first)
        assertNull(barChange(bars, -1).first)
        assertNull(barChange(emptyList(), 0).second)
        val zeroPrev = listOf(bar("2026-11-20", close = 0.0), bar("2026-11-23", close = 12.0))
        assertNull("上一根是 0 时不做除法", barChange(zeroPrev, 1).second)
    }

    @Test
    fun rangeChangeNeedsTwoBarsAndAPositiveStart() {
        val two = listOf(bar("2026-11-20", close = 10.0), bar("2026-11-24", close = 12.0))
        assertEquals(20.0, rangeChangePct(two)!!, 1e-9)
        assertNull(rangeChangePct(listOf(bar("2026-11-24", close = 12.0))))
        assertNull(rangeChangePct(emptyList()))
        assertNull(
            "首根价为 0 不做除法",
            rangeChangePct(listOf(bar("2026-11-20", close = 0.0), bar("2026-11-24", close = 12.0)))
        )
    }

    @Test
    fun peaksComeFromClosesAndExtremesFromWicks() {
        val bars = listOf(
            bar("2026-11-20", close = 1.0, high = 50.0, low = 0.5),
            bar("2026-11-23", close = 5.0, high = 6.0, low = 4.0),
            bar("2026-11-24", close = 5.0, high = 99.0, low = 4.9)
        )
        assertEquals("并列取最后一次", 2 to 0, peakIndices(bars))
        assertEquals("含影线", 99.0 to 0.5, extremes(bars))
        assertEquals(-1 to -1, peakIndices(emptyList()))
        assertEquals(0.0 to 0.0, extremes(emptyList()))
        assertEquals(0 to 0, peakIndices(listOf(bars[0])))
    }

    // ===== 文案与单位 =====

    @Test
    fun volumeUnitsComeFromTheBoardNotFromGuesswork() {
        assertEquals("手", volumeUnit(Board.SH_A))
        assertEquals("手", volumeUnit(Board.SZ_A))
        assertEquals("手", volumeUnit(Board.STAR))
        assertEquals("手", volumeUnit(Board.CHINEXT))
        assertEquals("手", volumeUnit(Board.SH_FUND))
        assertEquals("手", volumeUnit(Board.SZ_FUND))
        assertEquals("手", volumeUnit(Board.SH_BOND))
        assertEquals("手", volumeUnit(Board.SZ_BOND))
        assertEquals("股", volumeUnit(Board.HK))
        assertEquals("股", volumeUnit(Board.US))
    }

    @Test
    fun volumeTextAbbreviatesWithoutInventingDigits() {
        assertEquals("0", volumeText(0.0))
        assertEquals("负数当作 0", "0", volumeText(-5.0))
        assertEquals("0", volumeText(Double.NaN))
        assertEquals("999", volumeText(999.0))
        assertEquals("1万", volumeText(10000.0))
        assertEquals("1.2万", volumeText(12345.0))
        assertEquals("1.5亿", volumeText(150000000.0))
        assertEquals("1亿", volumeText(1e8))
        assertEquals("实测腾讯 2026-11-24 那根", "1457.2万", volumeText(14572028.0))
        assertEquals("实测茅台 2026-11-24 那根（手）", "1.7万", volumeText(17403.0))
    }

    @Test
    fun axisAndReadoutCopyStayShortAndHonest() {
        assertEquals("11-24", shortDate("2026-11-24"))
        assertEquals("脏日期原样给出，不编一个", "2026-11-2", shortDate("2026-11-2"))

        val bars = daily(5)
        assertEquals(listOf("11-20", "11-22", "11-24"), axisDates(bars))
        assertEquals("一根就一个标签，不重复印", 1, axisDates(daily(1)).size)
        assertEquals(2, axisDates(daily(2)).size)
        assertTrue(axisDates(emptyList()).isEmpty())

        val cells = ohlcCells(bar("2026-11-24", 1425.0, 1445.98, 1449.80, 1420.0), Board.SH_A)
        assertEquals(listOf("开", "高", "低", "收"), cells.map { it.first })
        assertEquals(listOf("1425", "1449.8", "1420", "1445.98"), cells.map { it.second })
        assertEquals(
            "港股三位小数",
            listOf("352", "353", "341.4", "342.8"),
            ohlcCells(bar("2026-11-24", 352.0, 342.8, 353.0, 341.4), Board.HK).map { it.second }
        )
        assertEquals("价格格子不受金额掩码影响（本来就是公开数据）", 4, cells.size)
    }

    @Test
    fun modeAndRangeLabelsAreTheOnesShownOnScreen() {
        assertEquals("日曲线", TrendMode.LINE.label)
        assertEquals("K线", TrendMode.CANDLE.label)
        assertEquals(
            listOf("近1月", "近3月", "近6月", "近1年", "全部"),
            TrendRange.values().map { it.label }
        )
        assertEquals("最近 1 个月", TrendRange.ONE_MONTH.want)
        assertEquals("接口能给的全部", TrendRange.ALL.want)
        assertEquals(0, TrendRange.ALL.months)
    }

    @Test
    fun candleDateOnlyAcceptsIsoDates() {
        assertEquals(TODAY, candleDate(bar(TODAY.toString())))
        assertNull(candleDate(bar("2026-11-24 15:00")))
        assertNull(candleDate(bar("")))
    }

    // ===== 内存缓存：不落盘，60 秒就旧 =====

    @Before
    fun resetCache() {
        TrendCache.clear()
    }

    @Test
    fun trendCacheExpiresAndClearsOnRetry() {
        val key = "sh600519"
        val bars = daily(3)
        assertNull(TrendCache.get(key))
        TrendCache.put(key, bars, now = 1_000L)
        assertEquals(1, TrendCache.size())
        assertSame(bars, TrendCache.get(key, now = 1_000L))
        assertSame(
            "TTL 边缘内仍算新", bars,
            TrendCache.get(key, now = 1_000L + TrendCache.DefaultTtlMillis - 1)
        )
        assertNull(
            "超过 60 秒就当旧，重新联网取",
            TrendCache.get(key, now = 1_000L + TrendCache.DefaultTtlMillis + 1)
        )
        assertEquals("过期条目被顺手清掉", 0, TrendCache.size())

        TrendCache.put(key, bars, now = 5_000L)
        TrendCache.put("hk00700", bars, now = 5_000L)
        assertEquals(2, TrendCache.size())
        assertNull("时钟倒流不拿旧数据", TrendCache.get(key, now = 4_000L))
        TrendCache.clear()
        assertEquals("「↻ 重新取」先清缓存，保证真发一次请求", 0, TrendCache.size())
        assertNull(TrendCache.get(key, now = 5_000L))

        TrendCache.put("usAAPL.OQ", bars, now = 0L)
        assertNull("ttl<=0 表示不缓存", TrendCache.get("usAAPL.OQ", now = 0L, ttl = 0L))
        assertEquals(60_000L, TrendCache.DefaultTtlMillis)
    }

    @Test
    fun cacheKeysAreIsolatedPerTickerAndCapped() {
        TrendCache.put("sh600519", daily(2), now = 0L)
        TrendCache.put("hk00700", daily(4), now = 0L)
        assertEquals(2, TrendCache.size())
        assertEquals(4, TrendCache.get("hk00700", now = 0L)?.size)
        assertEquals(2, TrendCache.get("sh600519", now = 0L)?.size)
        assertNull("换标的不会串数据", TrendCache.get("usAAPL.OQ", now = 0L))
        // 装满就整表清掉：不做 LRU，行情宁可从网络重取也不要一份说不清的旧数据
        repeat(32) { TrendCache.put("k$it", daily(1), now = 0L) }
        assertTrue("条目数被封顶，不会跟着持仓无限涨", TrendCache.size() <= 32)
        assertNull("早先的茅台条目已经随表清掉了", TrendCache.get("sh600519", now = 0L))
    }

    // ===== 整条链路：真实形状的返回 → 页面要用的数 =====

    @Test
    fun endToEndFromParsedRowsToTheNumbersShownOnScreen() {
        // 三根取自 2026-11-24 真实返回的最后一行（1425.00 / 1445.98 / 1449.80 / 1420.00 / 17403）
        val text = """{"code":0,"data":{"sh600519":{"qfqday":[""" +
                """["2026-11-20","1420.000","1425.000","1430.000","1415.000","18000"],""" +
                """["2026-11-23","1425.000","1420.000","1428.000","1418.000","16000"],""" +
                """["2026-11-24","1425.00","1445.98","1449.80","1420.00","17403"]""" +
                """]}}}"""
        val all = parseCandles(text, "sh600519").getOrThrow()
        val visible = sliceCandles(all, TrendRange.ONE_MONTH, TODAY)
        assertEquals(3, visible.size)

        val (lo, hi) = priceBounds(visible.flatMap { listOf(it.high, it.low) })
        assertTrue("轴必须把影线整段包住", lo < 1415.0 && hi > 1449.80)
        assertEquals(1449.8 to 1415.0, extremes(visible))

        val (delta, pct) = barChange(visible, visible.lastIndex)
        assertEquals("较上一根 +25.98", 25.98, delta!!, 1e-9)
        assertEquals(1.8296, pct!!, 1e-4)
        assertTrue("红涨", isRising(delta))
        assertTrue("区间涨幅从首根收盘起算", abs(rangeChangePct(visible)!! - 1.4723) < 1e-3)
        assertEquals("1.7万", volumeText(visible.last().volume))
        assertEquals("手", volumeUnit(Board.SH_A))
        assertEquals("2026-11-20 ~ 2026-11-24 · 3 根", actualRangeText(visible, TrendRange.ONE_MONTH, 99))
        assertTrue(
            "一共就 3 根时页面写「取不满」",
            actualRangeText(visible, TrendRange.ONE_MONTH, all.size).contains("取不满")
        )
        assertTrue("窗口不够时 MA5 全 null —— 界面断开，不画假均线", maAligned(all, 0, 5).all { it == null })
        assertNull("第一根没有上一根", barChange(visible, 0).second)
        assertEquals("光标 index 与读数 index 同源", visible.lastIndex, indexForX(360f, 0f, 360f, visible.size))
    }

    @Test
    fun trendHelpersDoNotTouchTheAssetModules() {
        // 编译期保险：走势这套东西只吃 Candle，不碰资产 / 基线那两张表
        assertEquals(StockMarket.A_SHARE, Board.SH_A.market)
        assertEquals(StockMarket.HK_SHARE, Board.HK.market)
        assertEquals(StockMarket.US_SHARE, Board.US.market)
        assertEquals(1445.98, bar("2026-11-24", close = 1445.98).close, 1e-9)
    }
}
