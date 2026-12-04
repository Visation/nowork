package com.qoder.tangping.domain

import com.qoder.tangping.data.StockMarket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 当日分时（v3.2）的解析与画法数学。
 *
 * fixture 全部按 2026-11-24 北京时间上午（A股 11:30 上午收盘后、12:00 前后）从
 * `web.ifzq.gtimg.cn/appstock/app/minute/query` 和 `.../usMinute/query` 取到的**真实返回**构造，
 * 沙箱没有模拟器、也跑不了 UI，所以「线画得对不对、数说的是不是真话」只能靠这里锁住。
 *
 * 实测形状（写死在下面每个 fixture 的注释里）：
 * · A股 `minute/query?code=sh600519` → 4 段 `"0930 1425.00 763 108727500.00"`，date `20261124`，121 笔（09:30–11:30）；
 * · 港股 `minute/query?code=hk00700` → 同样 4 段，date `20261124`，141 笔（09:30–11:50，港股中午才收到这里）；
 * · 美股 `usMinute/query?code=usAAPL.OQ` → **3 段** `"0930 347.56 1728919"`（没有成交额），date `20261123`，391 笔；
 * · 美股走 A股那个 `minute/query` → `code:0` + `data:["  0"]` + date 空，**一条都没有**；
 * · 小写 `usminute/query` → `{"code":11,"msg":"Can't load controller:UsminuteController"}`。
 */
class MinuteTest {

    // ===== fixture 构造 =====

    /** 把实测拿到的逐分钟行原样拼成一个分时返回（qt 只有大盘状态行 → 取不到昨收） */
    private fun payload(key: String, date: String, rows: String): String =
        """{"code":0,"msg":"","data":{"$key":{"data":{"date":"$date","data":[$rows]},""" +
                """"qt":{"market":["2026-11-24 11:49:43|SH_close_午间休市"]}}}}"""

    /** 逐分钟行 → JSON 数组正文（原样保留每一行的脏与净，交给 parseMinutes 去丢） */
    private fun rowsOf(vararg r: String): String = r.joinToString(",") { "\"$it\"" }

    /** 带真实 qt 节点的分时返回（昨收就藏在 qt 第 5 个字段） */
    private fun payloadWithQt(key: String, date: String, rows: String, qt: String): String =
        """{"code":0,"msg":"","data":{"$key":{"data":{"date":"$date","data":[$rows]},"qt":{$qt}}}}"""

    /** 接口给的是 HHMM，界面用 HH:mm；这里两种都收，方便按分钟造数据 */
    private fun mp(time: String, price: Double, cumVolume: Double, cumAmount: Double? = null): MinutePoint {
        val m = hhmmToMinute(time.replace(":", "")) ?: error("fixture 里的时间不合法: $time")
        return MinutePoint(clockOfMinute(m), m, price, cumVolume, cumAmount)
    }

    /** 连续时段的一笔笔：从第 [from] 分钟到第 [to] 分钟，价格 / 累计量由公式给 */
    private fun span(from: Int, to: Int, price: (Int) -> Double = { 10.0 }, cum: (Int) -> Double = { 0.0 }): List<MinutePoint> =
        (from..to).map { MinutePoint(clockOfMinute(it), it, price(it), cum(it), null) }

    private val today = LocalDate.of(2026, 11, 24)

    /** qt 节点里的一条行情数组（昨收在第 5 个字段） */
    private fun qtOf(key: String, vararg fields: String): String =
        "\"$key\":[" + fields.joinToString(",") { "\"$it\"" } + "]"

    /** 贵州茅台 2026-11-24 的真实头三笔 + 尾两笔（1439.00 是 qt 里的昨收） */
    private val maotaiRows = rowsOf(
        "0930 1425.00 763 108727500.00",
        "0931 1420.58 2477 352485381.00",
        "0932 1434.70 3369 479976084.90",
        "1129 1447.78 21286 3062289552.48",
        "1130 1446.29 21657 3115975104"
    )

    private val maotaiQt = qtOf("sh600519", "1", "贵州茅台", "600519", "1446.29", "1439.00", "1425.00", "21657") +
            ",\"v_ff_sh600519\":[],\"market\":[\"2026-11-24 11:49:43|SH_close_午间休市\"]"

    // ===== 1. parseMinutes：真实形状 =====

    @Test
    fun realAPayloadGivesDatePrevCloseAndPoints() {
        val text = payloadWithQt("sh600519", "20261124", maotaiRows, maotaiQt)
        val s = parseMinutes(text, "sh600519").getOrThrow()
        assertEquals("接口写 20261124，界面要 ISO", "2026-11-24", s.date)
        assertEquals("昨收取 qt 第 5 个字段", 1439.0, s.prevClose!!, 1e-9)
        assertEquals(5, s.points.size)
        assertEquals("09:30", s.points.first().time)
        assertEquals("HHMM 要变成 HH:mm", 570, s.points.first().minuteOfDay)
        assertEquals(1425.0, s.points.first().price, 1e-9)
        assertEquals(763.0, s.points.first().cumVolume, 1e-9)
        assertEquals(108727500.0, s.points.first().cumAmount!!, 1e-9)
        assertEquals("最后一笔就是「最新」", "11:30", s.last?.time)
        assertEquals(1446.29, s.last!!.price, 1e-9)
        assertEquals("末行成交额没有小数尾巴也照收", 3115975104.0, s.last!!.cumAmount!!, 1e-9)
    }

    @Test
    fun usRowsHaveThreeSegmentsAndNoAmount() {
        val rows = rowsOf("0930 347.56 1728919", "0931 347.56 3805389", "0932 348.70 4081559",
            "1559 349.25 37477390", "1600 349.08 58588703")
        val qt = qtOf("v_usDJI", "100", "道指", ".DJI", "49595.31", "48147.33") + "," +
                qtOf("usAAPL.OQ", "delay", "苹果", "AAPL.OQ", "349.08", "342.56") + ",\"market\":[\"x\"]"
        val s = parseMinutes(payloadWithQt("usAAPL.OQ", "20261123", rows, qt), "usAAPL.OQ").getOrThrow()
        assertEquals("美股那次返回的是上一个交易日", "2026-11-23", s.date)
        assertTrue("3 段的行没有成交额，必须按「没有」处理", s.points.all { it.cumAmount == null })
        assertEquals("昨收取本代码那条，不能拿道指那条", 342.56, s.prevClose!!, 1e-9)
        assertEquals("16:00 = 一天里的第 960 分钟", 960, s.points.last().minuteOfDay)
        assertEquals(58588703.0, s.points.last().cumVolume, 1e-9)
    }

    @Test
    fun extraColumnsAndJunkAtRowEndAreIgnored() {
        // 港股 / 除权日 occasionally 行尾多出公司行动说明列，逐行 runCatching 后仍要收到 4 段里的量额
        val rows = rowsOf("0930 352.000 1709026 595447236.980 回购124.00万股", "0931 347.600 2972164 1039048341.180")
        val s = parseMinutes(payload("hk00700", "20261124", rows), "hk00700").getOrThrow()
        assertEquals(2, s.points.size)
        assertEquals(595447236.98, s.points.first().cumAmount!!, 1e-9)
        assertEquals("港股价格 3 位有效", 352.0, s.points.first().price, 1e-9)
    }

    // ===== 2. parseMinutes：没有分时 / 坏数据 =====

    @Test
    fun usCodeOnAShareEndpointIsReportedAsNoMinuteData() {
        // 实测：美股走 minute/query → code 0，但 data 只有空壳 ["  0"]，date 是空串
        val text = """{"code":0,"msg":"","data":{"usAAPL.OQ":{"data":{"data":["  0"],"date":""},"qt":{"usAAPL.OQ":[]}}}}"""
        val r = parseMinutes(text, "usAAPL.OQ")
        assertTrue(r.isFailure)
        val e = r.exceptionOrNull()
        assertTrue("必须是「没有分时」那一态，界面才不会被当成网络失败去转圈", e is NoMinuteDataException)
        assertTrue(e!!.message!!.contains("空壳行"))
        assertTrue("原因里带上接口真给的那一行，排查时看得见", e.message!!.contains("0"))
    }

    @Test
    fun endpointCodeElevenIsNoMinuteDataNotParseError() {
        // 实测：大小写写成 usminute → HTTP 200 + code 11
        val text = """{"code":11,"data":"","msg":"Can't load controller:UsminuteController"}"""
        val e = parseMinutes(text, "usAAPL.OQ").exceptionOrNull()
        assertTrue(e is NoMinuteDataException)
        assertTrue(e!!.message!!.contains("UsminuteController"))
    }

    @Test
    fun missingNodesAndBrokenJsonFailWithChineseReasons() {
        assertTrue(parseMinutes("""{"code":0,"msg":""}""", "sh600519").exceptionOrNull() is NoMinuteDataException)
        assertTrue(parseMinutes("""{"code":0,"data":{}}""", "sh600519").exceptionOrNull() is NoMinuteDataException)
        assertTrue(parseMinutes("""{"code":0,"data":{"sh600519":{}}}""", "sh600519").exceptionOrNull() is NoMinuteDataException)
        val broken = parseMinutes("not json at all", "sh600519").exceptionOrNull()
        assertTrue("格式坏了是另一回事，不该被归到「没有分时」", broken is QuoteException && broken !is NoMinuteDataException)
        assertTrue(broken!!.message!!.contains("分时"))
    }

    @Test
    fun junkRowsAreDroppedAndTheRestSortedAndDeduped() {
        val rows = rowsOf(
            "1130 1446.29 21657 3115975104",     // 乱序
            "  0",                                // 美股空壳行
            "0930 0.00 763 108727500.00",         // 价 <= 0
            "0930 1425.00 763 108727500.00",      // 合法
            "2560 1426.00 800",                   // 时间不合法
            "0931 -1 10 10",                      // 价负
            "0931 1420.58 -5",                    // 累计量为负 → 整行丢
            "0932 1434.70 abc",                   // 量非数字
            "093x 1434.70 3369",                  // 时间脏
            "0932 1434.70 3369 479976084.90",     // 同一分钟的第二条
            "0931 1421.00 2500 352485381.00"      // 0931 又一条，排在后面 → 覆盖前一条
        )
        val s = parseMinutes(payload("sh600519", "20261124", rows), "sh600519").getOrThrow()
        assertEquals("只剩可信的三分钟", listOf("09:30", "09:31", "09:32", "11:30"), s.points.map { it.time })
        assertEquals("升序", listOf(570, 571, 572, 690), s.points.map { it.minuteOfDay })
        assertEquals("同一分钟留后一条（更接近最新快照）", 1421.0, s.points[1].price, 1e-9)
        assertTrue(s.points.none { it.price <= 0.0 })
        assertTrue("绝不出现负累计量", s.points.all { it.cumVolume >= 0.0 })
    }

    @Test
    fun everyRowJunkMeansNoMinuteData() {
        val allJunk = parseMinutes(payload("sh600519", "20261124", rowsOf("093x 1 1", "0930 -2 3")), "sh600519")
            .exceptionOrNull()
        assertTrue(allJunk is NoMinuteDataException)
        assertTrue("有行但全是垃圾时，把第一行原样写进原因里", allJunk!!.message!!.contains("空壳行"))

        val noRows = parseMinutes(payload("sh600519", "20261124", ""), "sh600519").exceptionOrNull()
        assertTrue(noRows is NoMinuteDataException)
        assertTrue(noRows!!.message!!.contains("一行逐分钟成交都没给"))
        assertTrue("非交易日 / 走错端点这句提示必须给用户", noRows.message!!.contains("非交易日"))
    }

    // ===== 3. 端点选择（含美股大小写陷阱） =====

    @Test
    fun minuteUrlPerBoardAndUsIsCaseSensitive() {
        val us = minuteUrl("usAAPL.OQ", Board.US)
        assertEquals("https://web.ifzq.gtimg.cn/appstock/app/usMinute/query?code=usAAPL.OQ", us)
        assertTrue("实测只有驼峰 usMinute 能用", us.contains("usMinute/query"))
        assertFalse("小写 usminute 会拿到 code 11", us.contains("usminute"))

        listOf(
            Board.SH_A, Board.SZ_A, Board.STAR, Board.CHINEXT,
            Board.SH_FUND, Board.SZ_FUND, Board.SH_BOND, Board.SZ_BOND, Board.HK
        ).forEach { b ->
            assertEquals("其余板块共用 minute/query（$b）",
                "https://web.ifzq.gtimg.cn/appstock/app/minute/query?code=sh600519", minuteUrl("sh600519", b))
            assertFalse("$b 不该走美股端点", minuteUrl("sh600519", b).contains("usMinute"))
        }
    }

    @Test
    fun boardMarketMappingStillDrivesTheEndpointChoice() {
        // 分时端点跟着 Board 走，而 Board 又跟着市场走 —— 这条链断了美股就会拿到空壳
        assertEquals(StockMarket.US_SHARE, Board.US.market)
        assertEquals(StockMarket.HK_SHARE, Board.HK.market)
        assertEquals(Board.US, parseTicker("AAPL")!!.board)
        assertEquals(Board.STAR, parseTicker("688111")!!.board)
        assertEquals(Board.HK, parseTicker("00700", StockMarket.HK_SHARE)!!.board)
    }

    // ===== 4. 昨收 / 时间 / 日期 =====

    @Test
    fun prevCloseFromQtRow() {
        val aRow = listOf("1", "贵州茅台", "600519", "1446.29", "1439.00", "1425.00")
        assertEquals(1439.0, prevCloseOf(aRow)!!, 1e-9)
        assertEquals("港股 3 位", 344.0, prevCloseOf(listOf("100", "腾讯控股", "00700", "341.600", "344.000"))!!, 1e-9)
        assertNull(prevCloseOf(null))
        assertNull("字段不够长", prevCloseOf(listOf("1", "x", "y", "4")))
        assertNull("昨收是 0 不能当基线", prevCloseOf(listOf("1", "x", "y", "4", "0")))
        assertNull(prevCloseOf(listOf("1", "x", "y", "4", "")))
        assertNull(prevCloseOf(listOf("1", "x", "y", "4", "NaN")))
        assertNull(prevCloseOf(listOf("1", "x", "y", "4", "-3")))
    }

    @Test
    fun hhmmAndClockRoundTripAndRejectGarbage() {
        assertEquals(570, hhmmToMinute("0930"))
        assertEquals(570, hhmmToMinute(" 0930 "))
        assertEquals("09:30", clockOfMinute(570))
        assertEquals("16:00", clockOfMinute(960))
        assertEquals("23:59", clockOfMinute(1439))
        (0..23).forEach { h -> (0..59 step 7).forEach { m ->
            val raw = "%02d%02d".format(h, m)
            assertEquals("$raw → 第几分钟", h * 60 + m, hhmmToMinute(raw))
            assertEquals("$raw → HH:mm", "%02d:%02d".format(h, m), clockOfMinute(h * 60 + m))
        } }
        listOf("  0", "093", "09300", "2400", "0960", "abcd", "", "9 30").forEach {
            assertNull("$it 不该被当成时刻", hhmmToMinute(it))
        }
        assertEquals("越界分钟原样写出来，不夹个 09:30 冒充", "-1", clockOfMinute(-1))
    }

    @Test
    fun isoDateOfMinutes() {
        assertEquals("2026-11-24", isoDateOfMinutes("20261124"))
        assertEquals("2026-11-24", isoDateOfMinutes(" 20261124 "))
        assertEquals("2026-11-23", isoDateOfMinutes("2026-11-23"))
        assertNull(isoDateOfMinutes(""))
        assertNull(isoDateOfMinutes(null))
        assertNull(isoDateOfMinutes("2026-11-2"))
        assertNull("美股空壳那次 date 就是空串之外的脏值也不猜", isoDateOfMinutes("today"))
    }

    // ===== 5. 累计量 → 每分钟增量 =====

    @Test
    fun cumulativeVolumeBecomesPerMinuteDelta() {
        val s = parseMinutes(payloadWithQt("sh600519", "20261124", maotaiRows, maotaiQt), "sh600519").getOrThrow()
        assertEquals("首笔的增量就是它自己", listOf(763.0, 1714.0, 892.0, 17917.0, 371.0), minuteVolumes(s.points))
        assertEquals("增量之和 = 末笔累计", s.points.last().cumVolume, minuteVolumes(s.points).sum(), 1e-9)
        assertTrue(minuteVolumes(s.points).all { it >= 0.0 })
    }

    @Test
    fun volumeResetNeverProducesNegativeBars() {
        val pts = listOf(
            mp("0930", 10.0, 500.0, 5000.0),
            mp("0931", 10.1, 300.0, 3000.0),     // 累计倒退（换日 / 接口重置）
            mp("0932", 10.2, 350.0, 3500.0),     // 从新的累计值往下算
            mp("0933", 10.3, 350.0, 3500.0),     // 这一分钟没成交
            mp("0934", 10.4, Double.NaN, 0.0),   // 脏累计
            mp("0935", 10.5, -7.0, 0.0)          // 负累计
        )
        assertEquals(listOf(500.0, 0.0, 50.0, 0.0, 0.0, 0.0), minuteVolumes(pts))
        assertTrue("界面按 v/max 画柱高，绝不能出现负数", minuteVolumes(pts).all { it >= 0.0 })
        assertEquals("空列表不炸", emptyList<Double>(), minuteVolumes(emptyList()))
    }

    // ===== 6. 均价：真实口径 vs 估算口径 =====

    @Test
    fun aShareAverageConvertsLotsToShares() {
        val s = parseMinutes(payloadWithQt("sh600519", "20261124", maotaiRows, maotaiQt), "sh600519").getOrThrow()
        val avg = minuteAverage(s.points, Board.SH_A)
        assertFalse("有成交额就是真实均价，不带「估算」", avg.estimated)
        assertNull(avg.unavailable)
        assertEquals("累计额 /（累计量 × 100）", 1438.784274830309, avg.values.last()!!, 1e-6)
        assertEquals("均价(不含当日尾笔抖动)必须落在当日价格区间内",
            true, avg.values.filterNotNull().all { it in 1420.58..1447.78 })
        assertEquals("均价", avg.label)
    }

    @Test
    fun volumeUnitFactorsMatchLiveMeasurements() {
        // 2026-11-24 实测：只有取下面这些系数，累计额/(累计量×k) 才等于当时的价
        assertEquals(100.0, minuteVolumeSharesFactor(Board.SH_A), 1e-9)
        assertEquals(100.0, minuteVolumeSharesFactor(Board.SZ_A), 1e-9)
        assertEquals(100.0, minuteVolumeSharesFactor(Board.CHINEXT), 1e-9)
        assertEquals(100.0, minuteVolumeSharesFactor(Board.SH_FUND), 1e-9)
        assertEquals(1.0, minuteVolumeSharesFactor(Board.STAR), 1e-9)      // 科创板直接给股
        assertEquals(1.0, minuteVolumeSharesFactor(Board.HK), 1e-9)        // 港股给股
        assertEquals(10.0, minuteVolumeSharesFactor(Board.SH_BOND), 1e-9)  // 1 手 = 10 张
        assertEquals(10.0, minuteVolumeSharesFactor(Board.SZ_BOND), 1e-9)
        assertEquals("股", minuteVolumeUnit(Board.STAR))
        assertEquals("股", minuteVolumeUnit(Board.HK))
        assertEquals("手", minuteVolumeUnit(Board.SH_A))
        assertNotNull(minuteVolumeUnitNote(Board.SH_A))
        assertNotNull(minuteVolumeUnitNote(Board.SH_BOND))
        assertNull("美股那句口径写在估算分支里，这里不重复", minuteVolumeUnitNote(Board.US))
    }

    @Test
    fun starMarketAndBondAndHongKongUseTheirOwnUnits() {
        // sh688111 实测末笔：469742593 / 2108377 = 222.798，现价 222.06 → 系数必须是 1
        val star = listOf(mp("1130", 222.06, 2108377.0, 469742593.0))
        assertEquals(222.79819643261143, minuteAverage(star, Board.STAR).values.single()!!, 1e-6)
        assertTrue("落在当日价格区间里", minuteAverage(star, Board.STAR).values.single()!! < 222.06 * 1.06)

        // sz127045 可转债实测末笔：149694995 /（132160 × 10）= 113.268，现价 112.908
        val bond = listOf(mp("1130", 112.908, 132160.0, 149694995.0))
        assertEquals(113.2680046912833, minuteAverage(bond, Board.SZ_BOND).values.single()!!, 1e-6)

        // hk00700 实测 11:50：5779676975.38 / 16688055 = 346.336，现价 341.600
        val hk = listOf(mp("1150", 341.600, 16688055.0, 5779676975.380))
        assertEquals(346.3361653218425, minuteAverage(hk, Board.HK).values.single()!!, 1e-6)
    }

    @Test
    fun usAverageIsLabelledEstimate() {
        val rows = rowsOf("0930 347.56 1728919", "0931 347.56 3805389", "0932 348.70 4081559")
        val s = parseMinutes(payload("usAAPL.OQ", "20261123", rows), "usAAPL.OQ").getOrThrow()
        val avg = minuteAverage(s.points, Board.US)
        assertTrue("没有成交额就只能估", avg.estimated)
        assertEquals("均价（估算）", avg.label)
        assertEquals(347.56, avg.values[0]!!, 1e-9)
        assertEquals(347.63713567291325, avg.values[2]!!, 1e-9)
        assertFalse(avg.values.take(2).any { it == null })
    }

    @Test
    fun averageGivesUpInsteadOfLying() {
        // 实测 sh113050 那天只有 `0930 144.967 0 0`：量和额都是 0
        val flat = listOf(mp("0930", 144.967, 0.0, 0.0))
        val r = minuteAverage(flat, Board.SH_BOND)
        assertNotNull("算不出就要写明，而不是画一条 0 元均价线", r.unavailable)
        assertTrue(r.values.all { it == null })
        assertFalse(r.estimated)

        // 单位哪天被接口改了：均价会整条飘出价格区间 → 自检兜住
        val off = listOf(mp("0930", 10.0, 100.0, 100.0), mp("0931", 10.2, 200.0, 200.0))
        val bad = minuteAverage(off, Board.SH_A)
        assertNotNull(bad.unavailable)
        assertTrue("宁可不画也不留一条错的线", bad.values.all { it == null })
        assertTrue(bad.unavailable!!.contains("均价"))

        val empty = minuteAverage(emptyList(), Board.SH_A)
        assertNotNull(empty.unavailable)
        assertEquals(emptyList<Double?>(), empty.values)

        // 美股全天每笔累计量都是 0 → 连估算都加权不出来
        val usZero = listOf(mp("0930", 347.56, 0.0), mp("0931", 348.00, 0.0))
        val est = minuteAverage(usZero, Board.US)
        assertTrue(est.estimated)
        assertNotNull(est.unavailable)
        assertTrue(est.values.all { it == null })
    }

    // ===== 7. 基线与涨跌幅轴 =====

    @Test
    fun baselinePrefersPrevCloseAndFallsBackToFirstPoint() {
        val pts = listOf(mp("0930", 10.0, 100.0), mp("0931", 11.0, 200.0))
        assertEquals(9.5 to false, minuteBaseline(pts, 9.5))
        assertEquals("取不到昨收 → 回首笔，并且必须标出来", 10.0 to true, minuteBaseline(pts, null))
        assertEquals(10.0 to true, minuteBaseline(pts, 0.0))
        assertEquals(10.0 to true, minuteBaseline(pts, Double.NaN))
        assertNull(minuteBaseline(emptyList(), null))
        assertNull("一笔都没有，昨收再好也不画（界面走「没有分时」那一态）",
            minuteBaseline(listOf(MinutePoint("09:30", 570, 0.0, 0.0, null)), null))
        assertEquals("昨收在时不受脏首笔影响", 9.5 to false,
            minuteBaseline(listOf(MinutePoint("09:30", 570, 0.0, 0.0, null)), 9.5))
        assertEquals("首笔是脏值时往后找第一笔可信的", 11.0 to true,
            minuteBaseline(listOf(MinutePoint("09:30", 570, 0.0, 0.0, null), mp("0931", 11.0, 1.0)), null))
    }

    @Test
    fun pctAxisIsSymmetricAroundBaseline() {
        val pts = (570..690 step 10).map { mp(clockOfMinute(it), 100.0 + (it - 570) * 0.05, 1000.0) }
        val a = minuteAxis(pts, 100.0)!!
        assertEquals("涨 3% 和跌 3% 一样高", -a.bottomPct, a.topPct, 1e-9)
        assertEquals(0.5, a.zeroRatio, 1e-9)
        assertEquals("基线正好在轴中央", (a.lo + a.hi) / 2.0, a.baseline, 1e-9)
        assertTrue("首尾价格都被框住", a.lo < pts.minOf { it.price } && a.hi > pts.maxOf { it.price })
        assertTrue(a.hi > a.lo)
    }

    @Test
    fun pctAxisHandlesFlatZeroAndSinglePoint() {
        val flat = listOf(mp("0930", 10.0, 100.0, 1000.0), mp("0931", 10.0, 200.0, 2000.0))
        val a = minuteAxis(flat, 10.0)!!
        assertTrue("全天一字板也得留出上下幅度，不然零宽除不出来", a.topPct > 0.0 && a.bottomPct < 0.0)
        assertEquals("默认至少 ±0.35%", 0.35, a.topPct, 0.02)
        assertEquals(0.5, a.zeroRatio, 1e-6)

        val one = minuteAxis(listOf(mp("0930", 10.0, 100.0)), 10.0)!!
        assertTrue(one.hi > one.lo)
        assertTrue("只有一笔时仍然对称", -one.bottomPct == one.topPct || one.zeroRatio in 0.0..1.0)

        val empty = minuteAxis(emptyList(), 10.0)!!
        assertTrue(empty.hi > empty.lo && empty.lo >= 0.0)

        assertNull("基线不可信就不给轴（界面那一列涨跌幅直接不画）", minuteAxis(flat, null))
        assertNull(minuteAxis(flat, 0.0))
        assertNull(minuteAxis(flat, -5.0))
        assertNull(minuteAxis(flat, Double.NaN))
        assertNull(minuteAxis(flat, Double.POSITIVE_INFINITY))
    }

    @Test
    fun pctAxisClampsLowerBoundOnExtremeDays() {
        val pts = listOf(mp("0930", 10.0, 100.0), mp("0931", 30.0, 200.0))   // +200%
        val a = minuteAxis(pts, 10.0)!!
        assertTrue("股价没有负数", a.lo >= 0.0)
        assertTrue(a.zeroRatio in 0.0..1.0)
        assertTrue("被夹过之后刻度仍然自洽", a.topPct > 0.0 && a.bottomPct >= -100.0001)

        val tiny = minuteAxis(listOf(mp("0930", 0.001, 100.0)), 0.001)!!
        assertTrue(tiny.lo >= 0.0 && tiny.hi > tiny.lo)
        assertTrue(tiny.zeroRatio in 0.0..1.0)
    }

    @Test
    fun pctTicksUseTheSameHeightsAsThePriceAxis() {
        val pts = (570..690).map { mp(clockOfMinute(it), 100.0 + (it - 570) * 0.1, 1000.0) }
        val a = minuteAxis(pts, 100.0)!!
        val ticks = minuteAxisPcts(a)
        assertEquals("左轴画了 5 条网格，右轴就得有 5 个数", 5, ticks.size)
        assertEquals(a.topPct, ticks.first(), 1e-9)
        assertEquals(a.bottomPct, ticks.last(), 1e-9)
        assertEquals("中间那条正好是 0%", 0.0, ticks[2], 1e-9)
        assertTrue("自上而下递减", ticks.zipWithNext().all { (x, y) -> x > y })
        assertEquals("ticks=1 时不除零", listOf(a.topPct), minuteAxisPcts(a, 1))
        assertEquals("ticks<=0 同样只给一个", listOf(a.topPct), minuteAxisPcts(a, 0))
    }

    @Test
    fun changeIsRelativeToBaselineAndDiesOnDirtyInput() {
        val p = mp("1000", 10.5, 100.0)
        val (d, pct) = minuteChange(p, 10.0)
        assertEquals(0.5, d!!, 1e-9)
        assertEquals(5.0, pct!!, 1e-9)
        assertEquals("跌", -0.5 to -5.0, minuteChange(mp("1000", 9.5, 100.0), 10.0))
        assertEquals(null to null, minuteChange(null, 10.0))
        assertEquals(null to null, minuteChange(p, null))
        assertEquals(null to null, minuteChange(p, 0.0))
        assertEquals(null to null, minuteChange(p, Double.NaN))
        assertEquals("这一笔自己就是脏值", null to null, minuteChange(MinutePoint("10:00", 600, 0.0, 1.0, null), 10.0))
    }

    @Test
    fun volumeBarColourFollowsRisesAgainstPreviousMinute() {
        val pts = listOf(mp("0930", 10.0, 100.0), mp("0931", 10.2, 200.0), mp("0932", 10.2, 300.0), mp("0933", 10.1, 400.0))
        assertTrue("第一笔和昨收比", minuteBarIsRising(pts, 0, 9.9))
        assertFalse(minuteBarIsRising(pts, 0, 10.1))
        assertTrue(minuteBarIsRising(pts, 1, 10.0))
        assertTrue("平盘算红（和卡片同一个 isRising 口径）", minuteBarIsRising(pts, 2, 10.0))
        assertFalse(minuteBarIsRising(pts, 3, 10.0))
        assertTrue("下标越界 / 基线缺失都不该抛异常", minuteBarIsRising(pts, 9, null))
    }

    // ===== 8. x 轴：真实时段、缺口、索引映射 =====

    @Test
    fun realSessionsPerMarket() {
        assertEquals("A股 09:30–11:30 + 13:00–15:00", listOf(570 to 690, 780 to 900),
            tradeSessions(Board.SH_A).map { it.start to it.end })
        assertEquals(listOf(570 to 690, 780 to 900), tradeSessions(Board.CHINEXT).map { it.start to it.end })
        assertEquals(listOf(570 to 690, 780 to 900), tradeSessions(Board.SH_BOND).map { it.start to it.end })
        assertEquals("港股 09:30–12:00 + 13:00–16:00", listOf(570 to 720, 780 to 960),
            tradeSessions(Board.HK).map { it.start to it.end })
        assertEquals("美股 09:30–16:00 无午休", listOf(570 to 960), tradeSessions(Board.US).map { it.start to it.end })
        assertEquals("A股全天 242 分钟，上午那半天实测 121 笔", 242,
            tradeSessions(Board.SH_A).sumOf { it.end - it.start + 1 })
        assertEquals(121, tradeSessions(Board.SH_A).first().end - tradeSessions(Board.SH_A).first().start + 1)
        assertEquals("美股 09:30–16:00 实测就是 391 笔", 391, tradeSessions(Board.US).sumOf { it.end - it.start + 1 })
        assertEquals("港股 09:30–12:00 + 13:00–16:00，两端都含 → 332 笔", 332,
            tradeSessions(Board.HK).sumOf { it.end - it.start + 1 })
        assertEquals("时段按交易所当地时间", sessionZoneNote(Board.US))
        assertNull(sessionZoneNote(Board.SH_A))
    }

    @Test
    fun indexClosestToHandlesEndsSingleAndOutOfRange() {
        val pts = listOf(mp("0930", 10.0, 1.0), mp("1000", 10.0, 2.0), mp("1100", 10.0, 3.0))
        assertEquals(0, indexClosestTo(pts, 0))
        assertEquals(0, indexClosestTo(pts, 570))
        assertEquals(1, indexClosestTo(pts, 600))
        assertEquals(2, indexClosestTo(pts, 9999))
        assertEquals("只有一笔时永远指那一笔", 0, indexClosestTo(listOf(mp("1000", 10.0, 1.0)), 570))
        assertEquals(-1, indexClosestTo(emptyList(), 570))
    }

    @Test
    fun axisLabelsOnlyForSessionsThatActuallyHappened() {
        val morning = span(570, 690)                       // A股上午收全
        assertEquals(listOf(0 to "09:30", 120 to "11:30"), minuteAxisLabels(Board.SH_A, morning))

        val fullDay = span(570, 690) + span(780, 900)
        assertEquals(listOf(0 to "09:30", 120 to "11:30", 121 to "13:00", 241 to "15:00"),
            minuteAxisLabels(Board.SH_A, fullDay))

        // 11:49 打开时下午还没开盘：绝不能凭空标出 13:00 / 15:00
        assertEquals(listOf(0 to "09:30", 30 to "10:00"), minuteAxisLabels(Board.SH_A, span(570, 600)))

        val hkMorning = span(570, 720)
        assertEquals(listOf(0 to "09:30", 150 to "12:00"), minuteAxisLabels(Board.HK, hkMorning))
        val usFull = span(570, 960)
        assertEquals(listOf(0 to "09:30", 390 to "16:00"), minuteAxisLabels(Board.US, usFull))

        assertEquals("一笔都画不出刻度", listOf(0 to "09:30"), minuteAxisLabels(Board.SH_A, listOf(mp("0930", 10.0, 1.0))))
        assertEquals(emptyList<Pair<Int, String>>(), minuteAxisLabels(Board.SH_A, emptyList()))

        // 09:35 才有的第一笔（那一刻没成交）：标签写它自己的时刻，不编 09:30
        val late = span(575, 600)
        val labels = minuteAxisLabels(Board.SH_A, late)
        assertEquals("09:35", labels.first().second)
        assertEquals(0, labels.first().first)
        assertTrue("下标必须严格递增且都在范围内", labels.map { it.first }.sorted() == labels.map { it.first })
        assertTrue(labels.all { it.first in late.indices })
    }

    @Test
    fun gapsAreDetectedByIndexNotByClock() {
        assertEquals("连续分钟没有缺口", emptyList<Int>(), minuteBreaks(span(570, 600)))
        assertEquals("午休那格就是新线段起点", listOf(121), minuteBreaks(span(570, 690) + span(780, 900)))
        // 三段：570–600（31 笔）+ 660–690（31 笔）+ 780–900 → 新线段起点分别在下标 31 和 62
        assertEquals(listOf(31, 62), minuteBreaks(span(570, 600) + span(660, 690) + span(780, 900)))
        assertEquals(emptyList<Int>(), minuteBreaks(listOf(mp("0930", 10.0, 1.0))))
        assertEquals(emptyList<Int>(), minuteBreaks(emptyList()))
    }

    @Test
    fun chartMathsStayAlignedWithTheVolumeSubchart() {
        // 主图折线和副图柱必须落在同一个 x 上：slotCenterX / indexForX / slotWidth 是共用公式
        val n = 242
        val left = 56f
        val right = 260f
        for (i in listOf(0, 1, 121, n - 2, n - 1)) {
            val cx = slotCenterX(i, left, right, n)
            assertEquals("第 $i 根按 x=$cx 反查回来还是 $i", i, indexForX(cx, left, right, n))
        }
        assertTrue("槽宽 > 0，否则柱宽除零", slotWidth(left, right, n) > 0f)
        assertEquals(0, indexForX(-1000f, left, right, n))
        assertEquals(n - 1, indexForX(9999f, left, right, n))
        assertEquals("只有一根时不除零", slotCenterX(0, left, right, 1), (left + right) / 2f, 0.01f)
        assertEquals("宽度塌成 0 也不该抛", slotCenterX(0, 100f, 100f, 5), 100f, 0.01f)
        assertEquals("没宽度时槽宽给 0，绘制层直接跳过", 0f, slotWidth(0f, 0f, 4), 1e-6f)
        assertEquals("n<=0 时不除零", 0f, slotWidth(left, right, 0), 1e-6f)
        assertEquals(-1, indexForX(10f, left, right, 0))
        assertEquals(0, indexForX(10f, left, right, 1))
    }

    @Test
    fun countTextSaysWhatWasActuallyReceived() {
        assertEquals("已收到 121 笔 · 最后更新 11:30", minuteCountText(span(570, 690)))
        assertTrue(minuteCountText(listOf(mp("0930", 10.0, 1.0))).contains("只有一笔"))
        assertEquals("一笔都没收到", minuteCountText(emptyList()))
        assertFalse("绝不写「全天 241 笔」这种猜出来的分母", minuteCountText(span(570, 600)).contains("241"))
    }

    // ===== 9. 这一天走完没有 =====

    @Test
    fun lunchBreakIsNeverReportedAsTheClose() {
        val morning = span(570, 690)
        val note = minuteSessionNote(Board.SH_A, morning, "2026-11-24", today, nowMinute = 709)!!
        assertTrue("写清 11:30 只是上午收", note.contains("11:30"))
        assertTrue(note.contains("下午 13:00 才开盘"))
        assertTrue(note.contains("还不是完整一天"))
        assertFalse("午休期间不该说「已收盘」", note.contains("已收盘"))
        assertFalse("午休本来就没有新数据，不该再补一句停牌", note.contains("没有新数据"))
    }

    @Test
    fun halfDayIntradayNoteNamesAllThreeClocks() {
        val note = minuteSessionNote(Board.SH_A, span(570, 600), "2026-11-24", today, nowMinute = 601)!!
        assertTrue(note.contains("上午时段还在走"))
        assertTrue(note.contains("11:30 午休、13:00 接着开，15:00 才收盘"))
        assertTrue(note.contains("现在还不是收盘"))
    }

    @Test
    fun fullDayAndPreOpenAndAfterCloseAreToldApart() {
        assertTrue(minuteSessionNote(Board.SH_A, span(570, 690) + span(780, 900), "2026-11-24", today)!!
            .contains("走完了一整天"))
        // 停牌到 11:30 收：末笔正好在上午收盘时刻，说的仍得是「这条线还不是完整一天」
        val half = minuteSessionNote(Board.SH_A, span(570, 600) + span(660, 690), "2026-11-24", today)!!
        assertTrue(half.contains("还不是完整一天"))
        assertFalse(half.contains("走完了一整天"))
        assertTrue(minuteSessionNote(Board.SH_A, span(560, 565), "2026-11-24", today)!!.contains("还没到开盘时段"))
        assertTrue(minuteSessionNote(Board.SH_A, span(570, 690) + span(780, 905), "2026-11-24", today)!!
            .contains("晚于 15:00 的收盘时刻"))
        assertTrue(minuteSessionNote(Board.HK, span(570, 720), "2026-11-24", today)!!.contains("12:00"))
    }

    @Test
    fun nonTodayDataAndUsTimezoneAreStatedPlainly() {
        val us = span(570, 960)
        val note = minuteSessionNote(Board.US, us, "2026-11-23", today, nowMinute = 709)!!
        assertTrue("美股那是上一交易日的分时，必须写明", note.contains("这是 11-23 的分时，不是今天"))
        assertTrue(note.contains("当地时间"))
        assertTrue(note.contains("走完了一整天"))
        assertFalse("美股时刻和北京时间不可比，不拿 nowMinute 说「没新数据」", note.contains("没有新数据"))

        assertTrue(minuteSessionNote(Board.SH_A, span(570, 600), null, today)!!.contains("接口没写这批分时属于哪一天"))
        assertEquals("没数据时不猜", null, minuteSessionNote(Board.SH_A, emptyList(), "2026-11-24", today))
    }

    @Test
    fun staleFeedIsReportedWithoutBlamingTheUser() {
        val note = minuteSessionNote(Board.SH_A, span(570, 600), "2026-11-24", today, nowMinute = 660)!!
        assertTrue(note.contains("已经 60 分钟没有新数据"))
        assertTrue(note.contains("停牌，或接口这次没给"))
    }

    // ===== 10. 读数格子 =====

    @Test
    fun readoutCellsCarryTimePriceAverageAndVolume() {
        val p = mp("1000", 10.5, 1000.0, 10500.0)
        val a = minuteCells(p, 10.4, false, 12.0, Board.SH_A).toMap()
        assertEquals(4, a.size)
        assertEquals("10:00", a["时间"])
        assertEquals("10.5", a["现价"])
        assertEquals("10.4", a["均价"])
        assertEquals("12", a["当分钟量"])

        val hk = minuteCells(mp("1000", 341.6, 1000.0), 346.336, false, 0.0, Board.HK).toMap()
        assertEquals("港股写 3 位", "341.6", hk["现价"])
        assertEquals("346.336", hk["均价"])

        val est = minuteCells(p, 10.4, true, 12.0, Board.US).toMap()
        assertTrue("美股那一格必须带「估算」", est.containsKey("均价(估算)"))
        assertEquals("349.08", minuteCells(mp("1000", 349.08, 1.0), 349.08, true, 1.0, Board.US).toMap()["均价(估算)"])

        assertEquals("均价取不到时写「—」，不写 0", "—", minuteCells(p, null, false, 12.0, Board.SH_A).toMap()["均价"])
    }

    // ===== 11. 内存缓存 =====

    @Test
    fun minuteCacheIsShortLivedAndInMemoryOnly() {
        MinuteCache.clear()
        val s = MinuteSeries("2026-11-24", 1439.0, span(570, 600))
        MinuteCache.put("sh600519", s, now = 1000L)
        assertEquals(s, MinuteCache.get("sh600519", now = 1000L))
        assertEquals("30 秒就过期：分时一分钟才一笔", 30_000L, MinuteCache.DefaultTtlMillis)
        assertNull(MinuteCache.get("sh600519", now = 1000L + 30_001L))
        assertNull("别的代码不许串", MinuteCache.get("sh600000", now = 1000L))
        MinuteCache.put("sh600519", s, now = 5000L)
        assertNotNull(MinuteCache.get("sh600519", now = 5000L))
        assertTrue(MinuteCache.size() >= 1)
        MinuteCache.clear()
        assertEquals(0, MinuteCache.size())
        assertNull("清完必须真的重新发请求", MinuteCache.get("sh600519", now = 5000L))
    }

    // ===== 12. 模式与整体串联 =====

    @Test
    fun minuteModeIsTheDefaultAndKeepsItsLabel() {
        assertEquals("分时", TrendMode.MINUTE.label)
        assertEquals("默认落在分时（首个 chip）", TrendMode.MINUTE, TrendMode.values().first())
        assertEquals(listOf("分时", "日曲线", "K线"), TrendMode.values().map { it.label })
    }

    @Test
    fun realMorningSessionEndToEnd() {
        val s = parseMinutes(payloadWithQt("sh600519", "20261124", maotaiRows, maotaiQt), "sh600519").getOrThrow()
        val base = minuteBaseline(s.points, s.prevClose)!!
        assertFalse(base.second)
        val axis = minuteAxis(s.points, base.first)!!

        // 昨收 1439.00，当日区间 1420.58 ~ 1447.78 → 上下对称轴必须把两端都框住
        assertTrue(axis.lo <= 1420.58 && axis.hi >= 1447.78)
        assertEquals(-axis.bottomPct, axis.topPct, 1e-9)
        assertEquals(1439.0, axis.baseline, 1e-9)

        val vols = minuteVolumes(s.points)
        assertEquals(21657.0, vols.sum(), 1e-9)
        assertEquals("最后更新就是末笔那一刻", "已收到 5 笔 · 最后更新 11:30", minuteCountText(s.points))
        assertEquals("11:49 打开：只可能是上午收，不是全天收",
            true, minuteSessionNote(Board.SH_A, s.points, s.date, today, 709)!!.contains("下午 13:00 才开盘"))
        assertTrue("缺口在 09:32 → 11:29 那一步", minuteBreaks(s.points).contains(3))
        assertEquals(listOf(0 to "09:30", 4 to "11:30"), minuteAxisLabels(Board.SH_A, s.points))

        val avg = minuteAverage(s.points, Board.SH_A)
        assertNull(avg.unavailable)
        assertEquals("均价线要贴着价格走，不能差 100 倍", true,
            avg.values.filterNotNull().all { kotlin.math.abs(it - 1440.0) < 60.0 })
    }

    @Test
    fun singlePointDayStillDrawsSomethingHonest() {
        // 实测 sh110074（已摘牌转债）：只有一行 `0930 222.810 0 0`
        val s = parseMinutes(
            payloadWithQt("sh110074", "20261124", rowsOf("0930 222.810 0 0"),
                qtOf("sh110074", "1", "XX转债", "110074", "222.810", "222.810")),
            "sh110074"
        ).getOrThrow()
        assertEquals(1, s.points.size)
        assertEquals(222.810, s.prevClose!!, 1e-9)
        assertTrue("一笔也能出一根线段的轴，但读数要写明只有一笔",
            minuteCountText(s.points).contains("只有一笔，画不出线"))
        assertEquals(emptyList<Int>(), minuteBreaks(s.points))
        assertEquals(listOf(0 to "09:30"), minuteAxisLabels(Board.SH_BOND, s.points))
        assertNotNull("累计量是 0 → 均价不给", minuteAverage(s.points, Board.SH_BOND).unavailable)
        assertEquals(0.0, minuteVolumes(s.points).single(), 1e-9)
        assertTrue(minuteSessionNote(Board.SH_BOND, s.points, s.date, today, 709)!!.contains("13:00 接着开"))
    }
}
