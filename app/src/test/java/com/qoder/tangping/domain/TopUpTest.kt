package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.AssetLot
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.FundSource
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.PriceBaseline
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.pow

/**
 * v4.2：加仓分段计息 + 理财按当前本息清仓（工单：人民币理财显示最新本金+收益；理财加仓/清仓、股票加仓）。
 *
 * 全是纯函数 + 固定日期，today 一律显式注入。核心不变量：
 * **每笔加仓从自己的起息日 / 买入日起算收益，绝不按最初本金的存入日倒算**；
 * 复利在加仓时点把「本金 + 过往收益」一起滚成新基数（10010 + 10000 = 20010 再复利）。
 * 没有加仓的条目一个数字都不变（v4.1.4 原式，MonthlyAccrualTest 锁住）。
 */
class TopUpTest {

    private val s = Settings(usdToCny = 7.0, hkdToCny = 0.9)
    private val today = LocalDate.of(2026, 12, 16)

    private fun fund(
        amount: Double = 10_000.0,
        rate: Double = 3.0,
        mode: InterestMode = InterestMode.COMPOUND,
        start: String = "2026-01-01",
        years: Double = 0.0,
        monthlyAdd: Double = 0.0,
        currency: Currency = Currency.CNY,
        categoryId: String = Builtins.ALIPAY
    ) = AssetEntry(
        categoryId = categoryId, name = "理财", currency = currency, amount = amount,
        annualRate = rate, interestMode = mode, startDate = start, years = years, monthlyAdd = monthlyAdd
    )

    private fun stock(
        shares: Double = 1000.0,
        price: Double = 120.0,
        cost: Double = 100_000.0,
        prevClose: Double = 0.0
    ) = AssetEntry(
        categoryId = Builtins.STOCK, name = "贵州茅台", code = "600519",
        amount = cost, shares = shares, pricePerShare = price, prevClose = prevClose
    )

    private fun lot(amount: Double, date: String, shares: Double = 0.0, price: Double = 0.0) =
        AssetLot(date = date, amount = amount, shares = shares, price = price)

    // ===== 1. 复利：工单原例（10000 赚了利息后加仓 10000，从 20010 起复利） =====

    @Test
    fun compoundTopUpRollsPastInterestIntoTheNewBase() {
        val lotDate = LocalDate.of(2026, 7, 1)
        val e = fund(rate = 3.0)
        val daysToLot = ChronoUnit.DAYS.between(LocalDate.of(2026, 1, 1), lotDate).toInt()
        val daysAfter = ChronoUnit.DAYS.between(lotDate, today).toInt()
        val vAtLot = 10_000.0 * 1.03.pow(daysToLot / 365.0)

        assertEquals("加仓前：原始本金按日复合滚到加仓日", vAtLot, e.accruedValueRaw(lotDate), 1e-6)
        val topped = e.withTopUpLot(lot(10_000.0, "2026-07-01"))
        assertEquals("总本金并进加仓", 20_000.0, topped.amount, 0.0)
        assertEquals("原始本金拆得出来", 10_000.0, topped.basePrincipalRaw(), 0.0)
        assertEquals(1, topped.lots.size)
        assertEquals(
            "加仓当天：余额 = 旧本息 + 新本金（新钱当天还没产生收益）",
            vAtLot + 10_000.0, topped.accruedValueRaw(lotDate), 1e-6
        )
        assertEquals(
            "之后以「本金 + 过往收益 + 加仓」为新基数继续复利",
            (vAtLot + 10_000.0) * 1.03.pow(daysAfter / 365.0), topped.accruedValueRaw(today), 1e-6
        )
        val wrong = 20_000.0 * 1.03.pow(ChronoUnit.DAYS.between(LocalDate.of(2026, 1, 1), today).toInt() / 365.0)
        assertTrue(
            "绝不是把后存入的 10000 按最初存入日倒算",
            kotlin.math.abs(topped.accruedValueRaw(today) - wrong) > 1.0
        )
    }

    /** 工单例子的整数版：10000 存到利息正好 10 块时加仓 10000 → 20010 起复利 */
    @Test
    fun compoundTopUpMatchesTheWorkedExample() {
        // 选一天让 (1+r)^(d/365) 好算：r 取 365 天正好 3% 的日化口径不现实，直接构造 10 块利息的时点
        val anchor = LocalDate.of(2026, 1, 1)
        val lotDate = LocalDate.of(2026, 7, 1)
        val d = ChronoUnit.DAYS.between(anchor, lotDate).toInt()
        // 反解年利率：10000 × (1+r)^(d/365) = 10010
        val r = (10010.0 / 10000.0).pow(365.0 / d) - 1.0
        val e = fund(rate = r * 100.0)
        assertEquals(10010.0, e.accruedValueRaw(lotDate), 1e-6)
        val topped = e.withTopUpLot(lot(10_000.0, lotDate.toString()))
        assertEquals("10010 + 10000 = 20010", 20010.0, topped.accruedValueRaw(lotDate), 1e-6)
        val after = ChronoUnit.DAYS.between(lotDate, today).toInt()
        assertEquals(
            "20010 从加仓日起复利",
            20010.0 * (1.0 + r).pow(after / 365.0), topped.accruedValueRaw(today), 1e-6
        )
    }

    // ===== 2. 单利：各笔按自己的持有天数计提，利息不滚入基数 =====

    @Test
    fun simpleTopUpAccruesEachPieceFromItsOwnDate() {
        // r = 3.65% → 每天万分之一，数字干净
        val e = fund(rate = 3.65, mode = InterestMode.SIMPLE)
        val topped = e.withTopUpLot(lot(10_000.0, "2026-07-01"))
        val d0 = ChronoUnit.DAYS.between(LocalDate.of(2026, 1, 1), today).toInt()   // 349
        val d1 = ChronoUnit.DAYS.between(LocalDate.of(2026, 7, 1), today).toInt()   // 168
        val interest = 0.0001 * (10_000.0 * d0 + 10_000.0 * d1)
        assertEquals(20_000.0 + interest, topped.accruedValueRaw(today), 1e-6)
        assertEquals(interest, topped.interestPortionRaw(today), 1e-6)
        assertEquals("当前值 = 本金 + 收益，折人民币同口径", 20_000.0 + interest, topped.currentValueCny(s, today), 1e-6)
    }

    @Test
    fun noInterestTopUpJustAddsPrincipal() {
        val e = fund(rate = 0.0, mode = InterestMode.NONE, monthlyAdd = 1_000.0)
        val topped = e.withTopUpLot(lot(5_000.0, "2026-07-01"))
        val n = topped.accrualPeriods(today)
        assertEquals(15_000.0 + n * 1_000.0, topped.accruedValueRaw(today), 1e-9)
        assertEquals(0.0, topped.interestPortionRaw(today), 0.0)
    }

    // ===== 3. 复利 + 每月新增 + 加仓：事件驱动逐日滚存 =====

    @Test
    fun compoundWithMonthlyAddAndLotMatchesDayByDaySimulation() {
        val e = fund(rate = 3.0, start = "2026-01-15", monthlyAdd = 1_000.0)
            .withTopUpLot(lot(5_000.0, "2026-03-10"))
        // 独立参照：逐日循环，事件日（累加日 / 加仓日）当天增长后加钱
        val anchor = LocalDate.of(2026, 1, 15)
        val events = HashMap<LocalDate, Double>()
        for (k in 1..e.accrualPeriods(today)) e.accrualDateAt(k)?.let { events[it] = (events[it] ?: 0.0) + 1_000.0 }
        events[LocalDate.of(2026, 3, 10)] = (events[LocalDate.of(2026, 3, 10)] ?: 0.0) + 5_000.0
        var v = 10_000.0
        var d = anchor.plusDays(1)
        while (!d.isAfter(today)) {
            v *= 1.03.pow(1.0 / 365.0)
            events[d]?.let { v += it }
            d = d.plusDays(1)
        }
        assertEquals(v, e.accruedValueRaw(today), 1e-6)
    }

    // ===== 4. 到期封顶 / 无锚点 / 负本金防御 =====

    @Test
    fun maturityStillCapsTheLotAwareAccrual() {
        val e = fund(rate = 3.0, years = 1.0).withTopUpLot(lot(10_000.0, "2026-07-01"))
        val due = e.maturityDate()!!
        assertEquals("到期后余额不再变化", e.accruedValueRaw(due), e.accruedValueRaw(today.plusYears(1)), 1e-9)
    }

    @Test
    fun lotAccruesFromItsOwnDateEvenWithoutEntryAnchor() {
        val e = fund(start = "").copy(createdAt = "")
            .withTopUpLot(lot(10_000.0, "2026-12-10"))
        // 原始本金没有锚点 → 不计息；加仓那笔从自己的起息日起算（6 天）
        val expected = 20_000.0 + 10_000.0 * (1.03.pow(6.0 / 365.0) - 1.0)
        assertEquals(expected, e.accruedValueRaw(today), 1e-6)
    }

    @Test
    fun basePrincipalNeverGoesNegative() {
        val e = fund().withTopUpLot(lot(10_000.0, "2026-07-01")).copy(amount = 5_000.0)
        assertEquals(0.0, e.basePrincipalRaw(), 0.0)
        assertTrue("编辑把总本金改小了也不出负余额", e.accruedValueRaw(today) >= 0.0)
    }

    // ===== 5. 股票加仓：总数、加权成本、盈亏 =====

    @Test
    fun stockTopUpMergesSharesAndCost() {
        val e = stock(shares = 1000.0, price = 120.0, cost = 100_000.0)
        val topped = e.withTopUpLot(lot(75_000.0, "2026-12-16", shares = 500.0, price = 150.0))
        assertEquals(1500.0, topped.shares, 0.0)
        assertEquals(175_000.0, topped.amount, 0.0)
        assertEquals(175_000.0 / 1500.0, topped.costPerShare()!!, 1e-9)
        assertEquals("市值 = 总股数 × 现价", 180_000.0, topped.valueCny(s), 0.5)
        assertEquals(5_000.0, topped.pnlAmount()!!, 0.5)
        assertEquals(1, topped.lots.size)
        // 撤销加仓回到原样
        val undone = topped.withoutLot(topped.lots[0].id)
        assertEquals(1000.0, undone.shares, 0.0)
        assertEquals(100_000.0, undone.amount, 0.0)
        assertTrue(undone.lots.isEmpty())
    }

    @Test
    fun stockTodayGainUsesLotPurchasePriceForSharesBoughtToday() {
        val e = stock(shares = 1000.0, price = 110.0, cost = 100_000.0, prevClose = 100.0)
            .withTopUpLot(lot(52_500.0, today.toString(), shares = 500.0, price = 105.0))
        val g = e.periodGain(GainPeriod.TODAY, AppData(settings = s), today)!!
        // 老股 1000 × (110−100) + 新股 500 × (110−105)，不是 1500 × 10
        assertEquals(12_500.0, g.amountCny, 0.5)
        val base = e.periodBaseCny(GainPeriod.TODAY, AppData(settings = s), today)!!
        assertEquals(1000.0 * 100.0 + 500.0 * 105.0, base, 0.5)
    }

    @Test
    fun stockMonthGainSplitsLotsBeforeAndInsideTheMonth() {
        val baseline = PriceBaseline(
            key = "sh600519", monthBase = 100.0, monthKey = monthKeyOf(today)
        )
        val data = AppData(settings = s, baselines = listOf(baseline))
        // 月初前就买的：整月按基准价算
        val before = stock(shares = 1000.0, price = 110.0, cost = 100_000.0)
            .withTopUpLot(lot(52_500.0, "2026-11-01", shares = 500.0, price = 105.0))
        assertEquals(15_000.0, before.periodGain(GainPeriod.MONTH, data, today)!!.amountCny, 0.5)
        // 月中买的：那笔按自己的购入价算
        val inside = stock(shares = 1000.0, price = 110.0, cost = 100_000.0)
            .withTopUpLot(lot(52_500.0, "2026-12-10", shares = 500.0, price = 105.0))
        assertEquals(12_500.0, inside.periodGain(GainPeriod.MONTH, data, today)!!.amountCny, 0.5)
    }

    // ===== 6. 理财区间收益：期内加仓只算起息日之后的天数 =====

    @Test
    fun interestMonthGainCountsOnlyDaysAfterTheLotDate() {
        val e = fund(rate = 3.65, mode = InterestMode.SIMPLE)
            .withTopUpLot(lot(10_000.0, "2026-12-10"))
        val g = e.periodGain(GainPeriod.MONTH, AppData(settings = s), today)!!
        // 原始本金本月 16 天 + 加仓 6 天（12-10 → 12-16），每天万分之一
        assertEquals(0.0001 * (10_000.0 * 16 + 10_000.0 * 6), g.amountCny, 1e-6)
    }

    // ===== 7. 清仓：理财按当前本息赎回 =====

    @Test
    fun liquidatingFundPaysPrincipalPlusAccruedInterest() {
        val e = fund(rate = 3.65, mode = InterestMode.SIMPLE)
        val d = AppData(settings = s, entries = listOf(e))
        val (next, liq) = d.withLiquidationAt(e.id, null, s, today)!!
        val interest = 0.0001 * 10_000.0 * ChronoUnit.DAYS.between(LocalDate.of(2026, 1, 1), today).toInt()
        assertEquals(10_000.0 + interest, liq.proceedsCny, 1e-6)
        assertEquals("收益也是赚到的钱", interest, liq.pnlCny, 1e-6)
        assertEquals(10_000.0 + interest, next.cashBalanceCny(s), 1e-6)
        assertNull("持仓整条消失", next.entries.firstOrNull { it.id == e.id })
    }

    @Test
    fun liquidatingForeignFundConvertsTheAccruedBalance() {
        val e = fund(amount = 1_000.0, rate = 3.65, mode = InterestMode.SIMPLE, currency = Currency.USD)
        val d = AppData(settings = s, entries = listOf(e))
        val (_, liq) = d.withLiquidationAt(e.id, null, s, today)!!
        val interest = 0.0001 * 1_000.0 * ChronoUnit.DAYS.between(LocalDate.of(2026, 1, 1), today).toInt()
        assertEquals((1_000.0 + interest) * 7.0, liq.proceedsCny, 1e-6)
    }

    @Test
    fun liquidatingToppedUpFundPaysEveryPiece() {
        val e = fund(rate = 3.65, mode = InterestMode.SIMPLE)
            .withTopUpLot(lot(10_000.0, "2026-07-01"))
        val d = AppData(settings = s, entries = listOf(e))
        val (_, liq) = d.withLiquidationAt(e.id, null, s, today)!!
        assertEquals(e.currentValueCny(s, today), liq.proceedsCny, 1e-6)
        assertEquals(20_000.0, liq.costCny, 0.0)
    }

    // ===== 8. 加仓资金来源：活期扣款 / 不够付拦住 =====

    @Test
    fun topUpFromCashMovesMoneyBetweenPockets() {
        val cash = AssetEntry(
            categoryId = Builtins.BANK, name = CASH_ACCOUNT_NAME, amount = 50_000.0,
            interestMode = InterestMode.NONE
        )
        val e = fund()
        val d = AppData(settings = s, entries = listOf(cash, e))
        val before = d.entries.sumOf { it.valueCny(s) }
        val (next, res) = d.withTopUp(e.id, lot(20_000.0, "2026-12-16"), FundSource.CASH, s)!!
        assertEquals(30_000.0, next.cashBalanceCny(s), 0.5)
        assertEquals(30_000.0, next.entries.first { it.id == e.id }.amount, 0.5)
        assertEquals(20_000.0, res.paidFromCashCny, 0.5)
        assertEquals("只是换口袋，总资产不变", before, next.entries.sumOf { it.valueCny(s) }, 0.5)
    }

    @Test
    fun topUpShortfallBlocksAndChangesNothing() {
        val cash = AssetEntry(
            categoryId = Builtins.BANK, name = CASH_ACCOUNT_NAME, amount = 5_000.0,
            interestMode = InterestMode.NONE
        )
        val e = fund()
        val d = AppData(settings = s, entries = listOf(cash, e))
        assertTrue(d.topUpShortfallCny(e.id, lot(20_000.0, "2026-12-16"), FundSource.CASH, s) > 0.0)
        assertNull(d.withTopUp(e.id, lot(20_000.0, "2026-12-16"), FundSource.CASH, s))
        assertEquals(d, d.withTopUp(e.id, lot(20_000.0, "2026-12-16"), FundSource.CASH, s) ?: d)
        // 其他新增不动活期
        val (next, res) = d.withTopUp(e.id, lot(20_000.0, "2026-12-16"), FundSource.NEW_MONEY, s)!!
        assertEquals(5_000.0, next.cashBalanceCny(s), 0.0)
        assertEquals(0.0, res.paidFromCashCny, 0.0)
    }

    // ===== 9. 输入校验 =====

    @Test
    fun topUpValidationSpeaksChinese() {
        val f = fund()
        assertNotNull(f.topUpProblem(0.0, 0.0, 0.0, today.toString(), today))
        assertNotNull(f.topUpProblem(-5.0, 0.0, 0.0, today.toString(), today))
        assertNotNull(f.topUpProblem(100.0, 0.0, 0.0, "2026-13-40", today))
        assertNotNull("未来起息日拦住", f.topUpProblem(100.0, 0.0, 0.0, today.plusDays(1).toString(), today))
        assertNull(f.topUpProblem(100.0, 0.0, 0.0, "2026/12/10", today))
        assertNull("过去的起息日可以补录", f.topUpProblem(100.0, 0.0, 0.0, "2026-01-05", today))

        val st = stock()
        assertNotNull(st.topUpProblem(0.0, 0.0, 100.0, today.toString(), today))
        assertNotNull(st.topUpProblem(0.0, 100.0, 0.0, today.toString(), today))
        assertNotNull(st.topUpProblem(0.0, 100.0, 2e9, today.toString(), today))
        assertNull(st.topUpProblem(0.0, 100.0, 105.0, today.toString(), today))
    }

    // ===== 10. 旧数据兼容 / 序列化 =====

    @Test
    fun legacyJsonWithoutLotsLoadsUnchanged() {
        val legacy = """
            {"settings":{"currentAge":32},"entries":[
              {"id":"a1","categoryId":"alipay","name":"余额宝","amount":10000.0,"annualRate":2.0}
            ]}
        """.trimIndent()
        val d = Store.decode(legacy)!!
        assertTrue(d.entries[0].lots.isEmpty())
        assertEquals(10_000.0, d.entries[0].amount, 0.0)
        // 没加仓 → 与 v4.1.4 原式逐位相同
        val e = d.entries[0].copy(startDate = "2026-01-01", interestMode = InterestMode.SIMPLE)
        val days = ChronoUnit.DAYS.between(LocalDate.of(2026, 1, 1), today).toInt()
        assertEquals(10_000.0 * (1.0 + 0.02 * days / 365.0), e.accruedValueRaw(today), 1e-6)
    }

    @Test
    fun lotsSurviveJsonRoundTrip() {
        val e = fund().withTopUpLot(lot(10_000.0, "2026-07-01"))
        val d = AppData(settings = s, entries = listOf(e))
        val back = Store.decode(Store.encode(d))!!
        assertEquals(d, back)
        assertEquals(1, back.entries[0].lots.size)
        assertEquals("2026-07-01", back.entries[0].lots[0].date)
    }

    // ===== 11. 总额同源 =====

    @Test
    fun planTotalUsesTheLotAwareCurrentValue() {
        val e = fund(rate = 3.65, mode = InterestMode.SIMPLE)
            .withTopUpLot(lot(10_000.0, "2026-07-01"))
        val st = stock().withTopUpLot(lot(75_000.0, today.toString(), shares = 500.0, price = 150.0))
        val d = AppData(settings = s, entries = listOf(e, st))
        val plan = computePlan(d, today)
        assertEquals(
            e.currentValueCny(s, today) + st.currentValueCny(s, today),
            plan.totalNow, 1e-6
        )
    }
}