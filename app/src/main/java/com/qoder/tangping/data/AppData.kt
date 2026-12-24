package com.qoder.tangping.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Serializable
enum class Currency { CNY, USD, HKD }

/** 计息方式 */
@Serializable
enum class InterestMode { NONE, SIMPLE, COMPOUND }

@Serializable
enum class StockMarket { A_SHARE, HK_SHARE, US_SHARE }

/**
 * 买股票 / 理财时这笔钱从哪来（v2.3）。
 * NEW_MONEY 是默认值：旧版本 JSON 没有这个字段，读进来就是「其他新增」，
 * 和 v2.2 的行为完全一样（不动别的记录，总资产直接变多）。
 */
@Serializable
enum class FundSource { NEW_MONEY, CASH, SALARY }

/** 城市躺平金额预设（单位：元） */
@Serializable
data class CityTarget(val name: String, val amount: Double)

/**
 * 额外收支的发生周期（v3.0）。
 * 旧版本 JSON 里没有 `cycle` 这个键，读进来就是 MONTHLY —— 那时「每月金额」本来就按月发生，
 * 所以老数据的金额和口径一分不变（`legacyCashFlowKeepsTheMonthlyCycle` 锁住）。
 */
@Serializable
enum class FlowCycle {
    /** 每月一笔（monthlyAmount 就是每月的数额） */
    MONTHLY,

    /** 每季度一笔（一年 4 次） */
    QUARTERLY,

    /** 每年一笔（一年 1 次，如年缴保险、每年给父母的赡养费） */
    YEARLY,

    /** 只在指定那一年发生一次（如买车、装修、一笔大额医疗），绝不按月摊、也不年年重复 */
    ONCE;

    /** 周期的中文名（选择器、列表、说明文字都用它） */
    val label: String get() = when (this) {
        MONTHLY -> "每月"
        QUARTERLY -> "每季度"
        YEARLY -> "每年"
        ONCE -> "一次性"
    }
}

@Serializable
data class Child(val id: String = newId(), val name: String, val age: Int)

/**
 * 一笔加仓（v4.2）。理财 / 储蓄记「金额 + 起息日」，股票记「股数 + 购入价 + 买入日」。
 *
 * 加仓时这笔钱已经并进 [AssetEntry.amount]（股票还并进 [AssetEntry.shares]），
 * 这里留的是**分段计息的凭据**：每笔加仓从自己的 [date] 起计息 / 计收益，
 * 绝不把后存入的钱按最初本金的存入日倒算收益。原始本金 = amount − Σ 加仓金额，
 * 仍按条目自己的 startDate / createdAt 起算。
 *
 * 旧版本 JSON 没有 `lots` 这个键，读进来就是空表，一个数字都不会变（LegacyJsonTest 锁住）。
 */
@Serializable
data class AssetLot(
    val id: String = newId(),
    /** 起息 / 买入日期（`yyyy-MM-dd`）。加仓弹窗里必填，且不晚于当天 */
    val date: String,
    /** 这笔加仓的金额（原币）。股票 = 股数 × 购入价 */
    val amount: Double,
    /** 股票加仓的股数；理财 / 储蓄为 0 */
    val shares: Double = 0.0,
    /** 股票加仓的每股购入价；理财 / 储蓄为 0 */
    val price: Double = 0.0
)

@Serializable
data class Category(
    val id: String,
    val label: String,
    val builtin: Boolean = false
) {
    val isBank get() = id == Builtins.BANK
    val isStock get() = id == Builtins.STOCK
}

object Builtins {
    const val BANK = "bank"
    const val ALIPAY = "alipay"
    const val STOCK = "stock"
    const val PENSION = "pension"
    const val HOUSING = "housing"

    fun categories() = listOf(
        Category(BANK, "银行储蓄", true),
        Category(ALIPAY, "支付宝理财", true),
        Category(STOCK, "股票投资", true),
        Category(PENSION, "个人养老金", true),
        Category(HOUSING, "公积金", true)
    )
}

fun newId(): String = UUID.randomUUID().toString().take(12)

/** 今天的日期文本（`yyyy-MM-dd`）。只给 data 层盖章用，测算一律由调用方注入 today */
internal fun todayStamp(): String = LocalDate.now().toString()

/** 把没写创建时间的条目补上 [date]；已经有值的一律不动（导入的备份保留原值） */
fun AppData.withCreatedAtFilled(date: String): AppData =
    if (entries.none { it.createdAt.isBlank() }) this
    else copy(entries = entries.map { if (it.createdAt.isBlank()) it.copy(createdAt = date) else it })

@Serializable
data class AssetEntry(
    val id: String = newId(),
    val categoryId: String,
    val name: String,
    val bankName: String = "",
    val currency: Currency = Currency.CNY,
    /** 本金 / 持仓成本（v4.2 起含历次加仓的合计），币种见 currency；每笔加仓的起息日见 [lots] */
    val amount: Double = 0.0,
    /** 年利率 / 预期年化收益，百分数 */
    val annualRate: Double = 0.0,
    /** 期限（年） */
    val years: Double = 0.0,
    /**
     * 计息方式。默认单利：旧版本没写过这个字段、但填了年利率的条目，
     * 一直是按单利算到期本息的，默认值必须和那个口径一致，覆盖安装后数字才不会变。
     * 「不计息」现在是真的不计息（v2.1 之前它被当成单利）。
     */
    val interestMode: InterestMode = InterestMode.SIMPLE,
    /**
     * 存入 / 买入日期（v3.5，`yyyy-MM-dd`）。**空串 = 没填 = 完全沿用 v3.4 的行为**，
     * 旧文件里根本没有这个键，读进来就是空串，一个数字都不会变（`LegacyJsonTest` 锁住）。
     *
     * 填了之后管两件事，且只对**按利息计提**的类目（银行储蓄、支付宝理财、养老金、公积金…）生效：
     * · 区间收益不再按「整个区间已经过了几天」计息，而是按「本期真正持有几天」
     *   （`max(区间起点, 存入日) → 今天`）—— 昨天才买的理财，本月收益就只算昨天和今天这两天；
     * · 「每月自动新增」的期数从**到期日**倒推（`startDate + years`），而不是永远从今天起算 `years` 年。
     *
     * 股票类目也可以填这个日期，但它**不参与市值收益**：股票的今日 / 本周 / 本月 / 本年收益
     * 永远走「现价 vs 行情基准」（`gainsByMarketValue()`），存进去日期也一分不变，只作为一个记录备查的买入日。
     */
    val startDate: String = "",
    /**
     * 条目创建时间（v4.1，`yyyy-MM-dd`）。**空串 = 未记录**，旧文件里没有这个键，读进来就是空串。
     *
     * 只在没填 [startDate] 时管一件事：按月累加的**第一个累加日 = 创建次月的 1 号**。
     * 新增条目由 [Repo] 落盘时自动盖上当天日期；旧条目在首次读取时按 `data.json` 的最后修改时间
     * 补记一次并写回文件（[Store.load]），之后不再随后续保存漂移。
     * 展示值只算不写回 [amount]，所以这个字段不影响本金、盈亏、清仓回款与汇率折算。
     */
    val createdAt: String = "",
    val market: StockMarket = StockMarket.A_SHARE,
    /** 股票代码：600519 / 688111 / 00700 / AAPL，可带 sh/sz/hk/us 前缀 */
    val code: String = "",
    val shares: Double = 0.0,
    val pricePerShare: Double = 0.0,
    /** 昨收价（v2.4）：刷新现价时一起写进来，「今日收益」= (现价 − 昨收) × 股数 */
    val prevClose: Double = 0.0,
    /** 现价查询时间 */
    val priceTime: String = "",
    /** 每月自动新增（定投/工资划入），币种同 currency */
    val monthlyAdd: Double = 0.0,
    /**
     * 买入这笔股票 / 理财的钱从哪来（v2.3）。只在**新增**时选，选「0 利息活期」会从活期账户扣掉买入成本；
     * 其他类目（银行储蓄、养老金…）一律是 NEW_MONEY，不参与扣款。
     */
    val fundSource: FundSource = FundSource.NEW_MONEY,
    val note: String = "",
    /**
     * 加仓记录（v4.2）。空表 = 从没加过仓，所有口径与 v4.1.4 逐位相同。
     * 加仓的金额 / 股数**已经并进** [amount] / [shares]，这里只记每笔的起息日与单价，
     * 供分段计息（[com.qoder.tangping.domain.accruedValueRaw]）与分段收益使用。
     */
    val lots: List<AssetLot> = emptyList()
)

@Serializable
data class CashFlowItem(
    val id: String = newId(),
    val name: String,
    /**
     * **每个周期一次**的金额（元）。字段名沿用 v1.0 的 `monthlyAmount` 不动，是为了让旧 JSON 的键照样读得到；
     * 真正的含义由 [cycle] 决定：MONTHLY = 每月一笔、QUARTERLY = 每季度一笔、YEARLY = 每年一笔、ONCE = 那一笔的总额。
     * 旧文件里没有 `cycle` 键 → 默认 MONTHLY，金额解释和 v2.9 完全一致（`legacyCashFlowKeepsTheMonthlyCycle`）。
     * 换算到模型里的年额见 [annualAmountIn]，界面上的「摊到每月」见 [monthlyRunRate]。
     */
    val monthlyAmount: Double,
    val isIncome: Boolean,
    val category: String = "其他",
    val note: String = "",
    /**
     * 从几岁起发生（0 = 不限，从现在一直算到规划年龄）。
     * 退休金 55 岁起领、孩子 30 岁前要给赡养费，都靠这两个字段说清楚；
     * 旧版本 JSON 没有这两个字段，读进来是 0，等于「一直发生」，和 v2.0 的行为一致。
     * [cycle] 为 ONCE 时这两个区间不再参与判断，起决定作用的是 [onceAge]。
     */
    val startAge: Int = 0,
    /** 到几岁（含）为止（0 = 不限）。房贷还到 60 岁就填 60，别让它扣到 80 岁 */
    val endAge: Int = 0,
    /** 这笔钱多久发生一次（v3.0）。缺省 = 每月，等价于 v2.0~v2.9 的行为 */
    val cycle: FlowCycle = FlowCycle.MONTHLY,
    /**
     * 一次性收付发生在几岁（v3.0，仅 [cycle] = ONCE 时有意义）。
     * 0 = 没填：这种条目按「不发生」处理并在界面上拦着，绝不能把它当成每月金额永续扣（那正是反推天文数字的另一半）。
     */
    val onceAge: Int = 0,
    /**
     * **从现在起**几个月之后开始发生（v3.3）。0 = 不启用这条约束，完全沿用 [startAge] 的行为。
     * 有了它就能说「半年后再开始交房贷」「3 个月后房租才到账」，不用自己换算成几岁。
     * 和 [startAge] 同时填时取**更晚**的那个 —— 两条约束是交集，不会互相抵消。
     */
    val startAfterMonths: Int = 0,
    /**
     * 从开始那个月起**持续**几个月（v3.3）。0 = 不启用这条约束，完全沿用 [endAge] / 一直发生的行为。
     * 6 = 只走账 6 个月，18 = 一年半。和 [endAge] 同时填时取**更早结束**的那个（同样是交集）。
     */
    val durationMonths: Int = 0,
    /**
     * 资金来源：这笔支出实际从哪条持仓扣（v4.4，存 [AssetEntry.id]）。
     * **空串 = 不真扣账，只进躺平推演**（旧文件没有这个键，读进来就是空串，账本一个数字不变）。
     * 只能挂到储蓄 / 理财这类不计市值的池子；挂上后按 [cycle] 从 [deductStart] 起逐期滚扣，
     * 每笔扣款当日把该池「本金 + 截至当天的利息」等比缩掉，剩下的钱继续按各自的起息日滚
     * （见 domain/ExpenseDeduction.kt）。
     */
    val sourceEntryId: String = "",
    /**
     * 扣款起始日（v4.4，`yyyy-MM-dd`）：循环支出从这一天起按周期滚扣已过去的期数；
     * 空串 = 保存当天起扣（不追溯历史）。一次性支出挂池时必填 —— 账本只认真实日期，不拿「几岁」猜。
     */
    val deductStart: String = ""
) {
    /** 这笔现金流在 age 岁那年是否发生 */
    fun activeAt(age: Int): Boolean = when (cycle) {
        // 一次性只落在它自己那一年，别的年份一律 0 —— 不会重复累计
        FlowCycle.ONCE -> onceAge > 0 && age == onceAge
        else -> (startAge <= 0 || age >= startAge) && (endAge <= 0 || age <= endAge)
    }

    // ===== v3.3：起始时间 / 持续时长（月、年）=====

    /**
     * 有没有启用「距今月数」这条约束。
     * 两个字段都是 0（= v3.2 及以前的 `data.json` 里根本没有这两个键）时，
     * [annualAmountIn]、[amountAtMonth]、[activeAtMonth] 全部退回 v3.2 的行为，一个数字都不变。
     */
    val hasMonthWindow: Boolean get() = startAfterMonths > 0 || durationMonths > 0

    /**
     * 窗口起点：相对今天的第几个月（0 = 本月），永远 ≥ 0。
     * 「N 个月后开始」与「X 岁起」取更晚的那个（交集）；年龄折成月按「X 岁那一年从头算起」，
     * 因为模型里的「X 岁那年」本来就是从那年第一个月数 12 个月。
     */
    fun firstMonthFromNow(currentAge: Int): Int {
        val byMonth = if (startAfterMonths > 0) startAfterMonths else 0
        val byAge = if (startAge > 0) (startAge - currentAge) * 12 else 0
        return maxOf(byMonth, byAge, 0)
    }

    /**
     * 窗口终点（**不含**）：相对今天的第几个月。
     * 「持续 M 个月」从窗口起点往后数 M 个月；「到 Y 岁为止」意味着 Y 岁那一整年都算，
     * 所以折成 (Y − 现在 + 1) 年；两条都没填 = 一直持续（哨兵值见 [NO_END_MONTH]）。
     */
    fun lastMonthFromNow(currentAge: Int): Long {
        val byDuration =
            if (durationMonths > 0) firstMonthFromNow(currentAge).toLong() + durationMonths else NO_END_MONTH
        val byAge = if (endAge > 0) (endAge - currentAge + 1L) * 12L else NO_END_MONTH
        return minOf(byDuration, byAge)
    }

    /**
     * 相对今天第 m 个月（0 = 本月）这笔收付走不走账。
     * 一次性**不看月窗口** —— 它的语义仍是「只落在 [onceAge] 那一年」，这里把那笔放在当年的最后一个月，
     * 和 `project()`「一年结一次账」是同一个时点。
     */
    fun activeAtMonth(m: Int, currentAge: Int): Boolean {
        if (m < 0) return false
        if (cycle == FlowCycle.ONCE) {
            val y = onceAge - currentAge
            return onceAge > 0 && y >= 0 && m.toLong() == y.toLong() * 12 + 11
        }
        if (!activeAt(currentAge + m / 12)) return false
        if (!hasMonthWindow) return true
        return m.toLong() >= firstMonthFromNow(currentAge) && m.toLong() < lastMonthFromNow(currentAge)
    }

    /**
     * age 岁那年**真正走账的月数**（0 ~ 12）：只数落在月窗口里的那几个月。
     * 这一步就是「年粒度模型也尊重月边界」：持续 6 个月的支出，那年只按 6 个月计费，不是整年 12 个月。
     * 没启用月窗口时只要那一年发生就是 12 个月（v3.2 口径）；一次性那年只走一个月（整笔落在那年的最后一个月）。
     */
    fun activeMonthsIn(age: Int, currentAge: Int): Int {
        // 一次性那年只有**一个月**走账（整笔落在那年最后一个月），别把它说成走了 12 个月
        if (cycle == FlowCycle.ONCE) return if (activeAt(age)) 1 else 0
        if (!activeAt(age)) return 0
        if (!hasMonthWindow) return 12
        val first = firstMonthFromNow(currentAge).toLong()
        val last = lastMonthFromNow(currentAge)
        val base = (age - currentAge).toLong() * 12
        var n = 0
        for (i in 0..11) {
            val m = base + i
            if (m >= first && m < last) n++
        }
        return n
    }

    /** 一个日历年里发生几次。一次性不算「循环」，它整辈子只有那一次，所以年额就是金额本身 */
    val occurrencesPerYear: Int get() = when (cycle) {
        FlowCycle.MONTHLY -> 12
        FlowCycle.QUARTERLY -> 4
        FlowCycle.YEARLY -> 1
        FlowCycle.ONCE -> 1
    }

    /** age 岁那年这笔收付走过的**名义年额**（元，未上通胀，方向不含正负）。没发生就是 0 */
    fun annualAmountIn(age: Int): Double =
        if (!activeAt(age)) 0.0 else monthlyAmount * occurrencesPerYear

    /**
     * 同上，但把「起始时间 / 持续时长」按月折算掉（v3.3，[annualAmountIn] 的带今天基准版本）。
     * 没启用月窗口时与老那一式**完全相等**，所以旧数据一个数字都不会变；
     * 启用后 = [monthlyRunRate] × 那年真正走账的月数，因此它和 [amountAtMonth] 全年求和永远对得上 ——
     * 逐年推演和逐月达标推演用的是同一笔钱，不会各算各的。
     */
    fun annualAmountIn(age: Int, currentAge: Int): Double = when {
        // 一次性：整笔落在那一年，不看月窗口（语义与 v3.0 一致）
        cycle == FlowCycle.ONCE -> if (activeAt(age)) monthlyAmount else 0.0
        !activeAt(age) -> 0.0
        !hasMonthWindow -> monthlyAmount * occurrencesPerYear
        else -> monthlyRunRate * activeMonthsIn(age, currentAge)
    }

    /**
     * 相对今天第 m 个月这笔收付走账的**名义金额**（元，不含方向，不发生就是 0）。
     * 循环型逐月走 [monthlyRunRate]（一年 12 个月合计正好等于 [annualAmountIn]）；
     * 一次性整笔落在那一年的最后一个月。
     */
    fun amountAtMonth(m: Int, currentAge: Int): Double = when {
        !activeAtMonth(m, currentAge) -> 0.0
        cycle == FlowCycle.ONCE -> monthlyAmount
        else -> monthlyRunRate
    }

    /**
     * 常态「摊到每月」的运行率（元/月，不含方向）：
     * 每月 ÷1、每季度 ×4÷12、每年 ÷12；**一次性不是运行率**，返回 0，只在 [onceAge] 那年按年额计入推演。
     */
    val monthlyRunRate: Double get() =
        if (cycle == FlowCycle.ONCE) 0.0 else monthlyAmount * occurrencesPerYear / 12.0

    /** 周期的中文名 */
    fun cycleLabel(): String = cycle.label

    /**
     * 金额输入栏的标题（v3.0）。周期直接写进标签里，不让用户猜「这个数到底是每月还是每年」——
     * v2.9 及以前标签是「每月金额」，年缴的保险只能自己除以 12 填进去。
     */
    fun amountLabel(): String = when (cycle) {
        FlowCycle.MONTHLY -> "每月金额（每月一笔）"
        FlowCycle.QUARTERLY -> "每季度金额（每季一笔）"
        FlowCycle.YEARLY -> "每年金额（一年一笔）"
        FlowCycle.ONCE -> "一次性金额（总共就这一笔）"
    }

    /** 金额栏 / 列表里跟在数字后面的单位 */
    fun amountUnit(): String = when (cycle) {
        FlowCycle.MONTHLY -> "元/月"
        FlowCycle.QUARTERLY -> "元/季"
        FlowCycle.YEARLY -> "元/年"
        FlowCycle.ONCE -> "元（一次）"
    }

    /** 年龄区间的中文说明，列表和弹窗都用它 */
    fun ageRangeText(): String = when {
        cycle == FlowCycle.ONCE ->
            if (onceAge > 0) "$onceAge 岁那一年一次" else "没填发生年龄（不计入推演）"
        startAge <= 0 && endAge <= 0 -> "一直发生"
        startAge <= 0 -> "到 $endAge 岁为止"
        endAge <= 0 -> "$startAge 岁起"
        else -> "$startAge ~ $endAge 岁"
    }

    /**
     * 同上，但把「N 个月后开始 / 持续 M 个月」换算成**真实年龄区间**一起写出来（v3.3）。
     * 没启用月窗口时直接退化成 [ageRangeText()]，老数据显示一个字都不变。
     */
    fun ageRangeText(currentAge: Int): String {
        if (cycle == FlowCycle.ONCE || !hasMonthWindow) return ageRangeText()
        val first = firstMonthFromNow(currentAge)
        val last = lastMonthFromNow(currentAge)
        val ageStart = currentAge + first / 12
        val head = when {
            startAfterMonths > 0 && startAge > 0 && first > startAfterMonths ->
                "$startAge 岁起（比「${monthsPhrase(startAfterMonths)}后」晚，按 $startAge 岁算）"
            startAfterMonths > 0 -> "${monthsPhrase(startAfterMonths)}后开始"
            else -> "$startAge 岁起"
        }
        val openEnded = last >= NO_END_MONTH
        val tail = when {
            openEnded -> "一直持续"
            durationMonths > 0 && endAge > 0 && last < first.toLong() + durationMonths ->
                "到 $endAge 岁为止（比「持续 ${monthsPhrase(durationMonths)}」早收）"
            durationMonths > 0 -> "持续 ${monthsPhrase(durationMonths)}"
            else -> "到 $endAge 岁为止"
        }
        val ageEnd = (currentAge + ((last - 1) / 12).toInt()).toString()
        return if (openEnded) "$head · $tail（约 $ageStart 岁起）" else "$head · $tail（约 $ageStart ~ $ageEnd 岁）"
    }
}

/**
 * 「一直持续」在月窗口里用的哨兵值（v3.3）：100 万个月 ≈ 8.3 万年，
 * 大到任何规划年龄都碰不到，又给「起点 + 时长」留足余量不会溢出。
 */
private const val NO_END_MONTH = 1_000_000L

/** 把月数说成中文：6 → 「6 个月」、18 → 「1 年 6 个月」、24 → 「2 年」、负数 → 「0 个月」 */
fun monthsPhrase(months: Int): String {
    val m = if (months < 0) 0 else months
    val y = m / 12
    val r = m % 12
    return when {
        y <= 0 -> "$r 个月"
        r == 0 -> "$y 年"
        else -> "$y 年 $r 个月"
    }
}


@Serializable
data class Settings(
    val currentAge: Int = 32,
    /** 打算几岁开始躺平（真正不上班的年龄），必须介于 currentAge 与 planUntilAge 之间 */
    val lieFlatAge: Int = 45,
    /** 规划到几岁（钱要撑到这个年龄） */
    val planUntilAge: Int = 80,
    val city: String = "成都",
    val cityTargets: List<CityTarget> = defaultCityTargets(),
    /** > 0 时优先于城市预设 */
    val customTarget: Double = 0.0,
    val householdSize: Int = 3,
    val children: List<Child> = emptyList(),
    /** 教育金：每个小孩每年 */
    val educationAnnual: Double = 30000.0,
    /** 压岁钱：每个小孩每年 */
    val luckyMoneyAnnual: Double = 2000.0,
    /** 零花钱：每个小孩每月 */
    val pocketMoneyMonthly: Double = 800.0,
    /** 上述三项计提到的年龄 */
    val kidFundUntilAge: Int = 18,
    /** 人均月开销 × 家庭人口数 = 家庭月基础开销 */
    val perCapitaMonthlyCost: Double = 3000.0,
    val emergencyMonths: Int = 6,
    /** > 0 时优先于 月数 × 家庭月开销 */
    val emergencyFund: Double = 0.0,
    val annualReturn: Double = 3.0,
    val inflation: Double = 2.5,
    val usdToCny: Double = 7.1,
    val hkdToCny: Double = 0.92,
    /**
     * 新手引导是否走完（走完或主动跳过都会置 true）。
     * 旧版本 JSON 里没有这个字段，读进来按 false 处理，但要不要弹引导还得看有没有记过账，
     * 见 domain.needsOnboarding()。
     */
    val onboarded: Boolean = false,
    /**
     * 金额隐藏（v2.7）：顶栏眼睛按钮的状态落盘在这里，旧 JSON 缺这个键按 false 处理。
     * 只影响显示与分享图片，不参与任何测算；百分比不受影响。
     */
    val hideAmounts: Boolean = false
) {
    companion object {
        fun defaultCityTargets() = listOf(
            CityTarget("北京", 10_000_000.0),
            CityTarget("上海", 10_000_000.0),
            CityTarget("深圳", 9_000_000.0),
            CityTarget("广州", 7_000_000.0),
            CityTarget("杭州", 6_500_000.0),
            CityTarget("南京", 6_000_000.0),
            CityTarget("苏州", 6_000_000.0),
            CityTarget("成都", 5_000_000.0),
            CityTarget("武汉", 4_500_000.0),
            CityTarget("重庆", 4_200_000.0),
            CityTarget("西安", 4_000_000.0),
            CityTarget("天津", 4_000_000.0),
            CityTarget("长沙", 3_800_000.0),
            CityTarget("郑州", 3_800_000.0),
            CityTarget("昆明", 3_500_000.0),
            CityTarget("三线城市", 3_000_000.0),
            CityTarget("县城", 2_000_000.0),
            CityTarget("乡镇", 1_500_000.0)
        )
    }
}

@Serializable
data class AppData(
    val settings: Settings = Settings(),
    val categories: List<Category> = Builtins.categories(),
    val entries: List<AssetEntry> = emptyList(),
    val cashFlows: List<CashFlowItem> = emptyList(),
    /** 各只股票的周初 / 月初 / 年初基准价缓存（v2.4），旧 JSON 没有这个键就是空表 */
    val baselines: List<PriceBaseline> = emptyList(),
    /** 应急资金台账（v4.5）：每笔动用 / 回款都留痕，旧 JSON 没有这个键就是空表 */
    val emergencyLedger: List<EmergencyTxn> = emptyList()
)

/**
 * 一笔应急资金流水（v4.5）：动用（isExpense = true）或回款（false），
 * 必填原因，金额单位元（人民币）。台账只做记账与查询（统计目标 / 已用 / 已回 / 剩余），
 * 不自动改动资产条目或躺平推演 —— 要让资产数字真实变小，请在「收支」把这笔支出挂上资金池。
 */
@Serializable
data class EmergencyTxn(
    val id: String = newId(),
    /** true = 应急动用（支出），false = 回款（补回） */
    val isExpense: Boolean,
    /** 金额（元，正数） */
    val amount: Double,
    /** 原因（如「住院自费段」「家里漏水维修」「年终奖补回」） */
    val reason: String,
    /** 发生日期（yyyy-MM-dd） */
    val date: String,
    /** 备注（可选） */
    val note: String = ""
)

/**
 * 区间收益的基准价（v2.4）：都取「上一个区间最后一个交易日的收盘价」——
 * 本周基准 = 上周最后一个交易日收盘，本月 = 上月末，本年 = 去年年末（这就是行情软件的 YTD 口径）。
 * key 是行情代码（sh600519 / hk00700 / usAAPL.OQ），weekKey / monthKey / yearKey 记下这份基准属于哪个区间，
 * 跨周 / 跨月 / 跨年后旧基准自动失效，会重新取，不会拿上个月的基准算这个月的收益。
 */
@Serializable
data class PriceBaseline(
    val key: String,
    val weekBase: Double = 0.0,
    val weekKey: String = "",
    val monthBase: Double = 0.0,
    val monthKey: String = "",
    val yearBase: Double = 0.0,
    val yearKey: String = "",
    /** 取到基准的时间，界面上写出来 */
    val updatedAt: String = ""
)

/**
 * 本地存储：应用私有目录下的 JSON 文件（写入用「临时文件 + rename」保证原子性），
 * 每次保存同时在 Android/data/<包名>/files/backup/ 放一份镜像，方便用文件管理器直接拷走。
 * v1.0 存在 SharedPreferences 里的旧数据会在首次读取时迁移一次。
 *
 * 防「覆盖安装把数据吃掉」的三道保护：
 * 1. 本次进程第一次写盘前，先把磁盘上原有内容留档为 data.prev.json（相当于上个会话的快照）；
 * 2. 旧版本 JSON 字段缺失时按默认值补齐（kotlinx.serialization），新字段不会破坏旧数据；
 * 3. 文件读到了但解析不了，先复制成 data.corrupt-<时间戳>.json 再走默认值，绝不静默丢掉原始字节。
 */
class Store(context: Context) {
    private val app = context.applicationContext
    private val dir = File(app.filesDir, "tangping")
    private val main = File(dir, FILE)
    private val prev = File(dir, PREV)
    private val prefs = app.getSharedPreferences("tangping", Context.MODE_PRIVATE)
    private val mirrorDir: File? = app.getExternalFilesDir(null)?.let { File(it, "backup") }

    /** 上一次读取出的问题（null = 一切正常），配置页会提示 */
    var loadWarning: String? = null
        private set

    private var rotated = false

    fun load(): AppData {
        val raw = try {
            when {
                main.exists() -> main.readText()
                // 上次写盘写到一半进程被杀：main 可能还没 rename 过去，tmp 里躺着完整内容，别当没数据
                tmpFile().exists() -> tmpFile().readText()
                else -> null
            }
        } catch (e: Exception) {
            loadWarning = "数据文件读不出来（${e.message}），本次改动可能无法覆盖保存，建议先用「从文件恢复」找回备份。"
            null
        }
        if (raw != null) {
            decodeBackup(raw)?.let { return fillCreatedAt(it) }
            val kept = quarantine(raw)
            loadWarning = if (kept == null)
                "数据文件格式无法识别，而且没留档成功，本次改动会重写 $FILE。"
            else
                "数据文件不是本 App 认得的结构（可能是别的软件写的），原始内容已留档为 ${kept.name}，可用「从文件恢复」找回。"
        }
        val legacy = prefs.getString(LEGACY, null)
        if (legacy != null) {
            decode(legacy)?.let {
                val filled = it.withCreatedAtFilled(todayStamp())
                save(filled)
                prefs.edit().remove(LEGACY).apply()
                return filled
            }
        }
        return AppData()
    }

    /**
     * 旧条目没有创建时间（v4.1 之前写的文件、别的设备导出的备份）：
     * 按 `data.json` 的最后修改时间近似补记一次，并**立刻写回文件固定**。
     * 写回去之后条目里就有值了，之后每次保存都不会再改 —— 否则 mtime 每次保存都变，
     * 补记出来的日期会跟着文件一起漂，累加期数就永远算不准。
     */
    private fun fillCreatedAt(data: AppData): AppData {
        if (data.entries.none { it.createdAt.isBlank() }) return data
        // mtime 取不到（0）或比「现在」还晚（系统时钟被改过）时退回今天，绝不拿 1970 那种日期去算期数
        val ms = main.lastModified()
        val stamp = runCatching {
            Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
        }.getOrNull()?.takeIf { ms > 0L && !it.isAfter(LocalDate.now()) }?.toString() ?: todayStamp()
        val filled = data.withCreatedAtFilled(stamp)
        save(filled)
        return filled
    }

    /** 解析不了时保住原始字节，返回留档文件 */
    private fun quarantine(raw: String): File? = try {
        dir.mkdirs()
        val f = File(dir, "data.corrupt-${System.currentTimeMillis()}.json")
        f.writeText(raw)
        f
    } catch (e: Exception) {
        null
    }

    private fun tmpFile(): File = File(dir, "$FILE.tmp")

    fun save(data: AppData) {
        val text = encode(data)
        try {
            dir.mkdirs()
            if (!rotated) {
                rotated = true
                if (main.exists()) main.copyTo(prev, overwrite = true)
            }
            val tmp = File(dir, "$FILE.tmp")
            tmp.writeText(text)
            // rename 在 POSIX 上本身就是原子的、而且会覆盖目标文件。
            // 以前先 delete 再 rename，中间那一瞬 main 不存在，进程被杀就会丢掉整个 data.json。
            if (!tmp.renameTo(main)) {
                if (main.exists()) main.delete()
                if (!tmp.renameTo(main)) main.writeText(text)
            }
        } catch (e: Exception) {
            // 落盘失败不影响内存数据，下次改动会再试
        }
        try {
            mirrorDir?.let { d ->
                d.mkdirs()
                File(d, MIRROR).writeText(text)
            }
        } catch (e: Exception) {
            // 外部目录不可用时忽略
        }
    }

    fun clear() {
        // 「清空所有数据」以前连 data.prev.json 和镜像一起删，App 内两条自救路径同时消失。
        // 现在先把当前内容留档成 data.cleared-<时间戳>.json，再清掉工作文件。
        try {
            if (main.exists()) {
                dir.mkdirs()
                File(dir, "data.cleared-${System.currentTimeMillis()}.json").writeText(main.readText())
            }
        } catch (e: Exception) {
            // 留档失败不阻断清空
        }
        main.delete()
        prev.delete()
        tmpFile().delete()
        mirrorDir?.let { File(it, MIRROR).delete() }
        prefs.edit().remove(LEGACY).apply()
    }

    /** 备份文件建议存放位置（导出对话框的默认目录提示） */
    fun backupHint(): String = mirrorDir?.absolutePath ?: app.filesDir.absolutePath

    /** 覆盖导入前把当前内容单独留一份档，返回文件名；没内容或写失败则 null */
    fun archiveBeforeImport(): String? = try {
        if (!main.exists()) null else {
            dir.mkdirs()
            val f = File(dir, "data.before-import-${System.currentTimeMillis()}.json")
            f.writeText(main.readText())
            f.name
        }
    } catch (e: Exception) {
        null
    }

    fun dataFilePath(): String = main.absolutePath

    /** 上个会话的数据快照（本次进程第一次写盘之前的内容），覆盖安装出问题时可以拿回来 */
    fun prevFilePath(): String? = if (prev.exists()) prev.absolutePath else null

    companion object {
        private const val FILE = "data.json"
        private const val PREV = "data.prev.json"
        private const val MIRROR = "tangping-latest.json"
        private const val LEGACY = "app_data_v1"

        private val json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun encode(data: AppData): String = json.encodeToString(AppData.serializer(), data)

        fun decode(text: String): AppData? = try {
            json.decodeFromString<AppData>(text)
        } catch (e: Exception) {
            null
        }

        /**
         * 只认「长得像本 App 写出来的」JSON：必须带 settings 和 entries 两个键。
         * 因为所有字段都有默认值，宽松解析会让任意 JSON 都成功，
         * 那样随手选一个别的文件当备份，就会把数据清空。
         */
        fun decodeBackup(text: String): AppData? {
            // Windows 记事本 / 某些导出工具会在开头写 UTF-8 BOM，去掉它再判断，否则自家备份也恢复不了
            val t = text.trimStart('\uFEFF').trimStart()
            if (!t.startsWith("{") || !t.contains("\"settings\"") || !t.contains("\"entries\"")) return null
            return decode(t)
        }
    }
}

/** 持有 AppData 并自动落盘；包在 Compose State 里，UI 可直接观察 */
class Repo(private val store: Store) {
    private val state = mutableStateOf(store.load())

    var data: AppData
        get() = state.value
        set(value) {
            // 新增条目（资产页、引导页、清仓回款…）都在这里落盘：没写创建时间的按当天盖一个。
            // 导入的备份同理 —— 文件里已经带了的原样保留，为空的按导入时刻补记。
            val stamped = value.withCreatedAtFilled(todayStamp())
            state.value = stamped
            store.save(stamped)
        }

    fun edit(f: (AppData) -> AppData) {
        data = f(data)
    }

    fun reset() {
        store.clear()
        data = AppData()
    }

    /** 用备份覆盖当前数据；返回覆盖前的留档文件名（没有则 null） */
    fun importData(loaded: AppData): String? {
        val kept = store.archiveBeforeImport()
        // v4.1.1：备份缺创建时间（如 v4.0 导出的旧备份）时，保留本机同 id 条目已有的
        // 创建时间，避免导入把累加历史清零（补记成导入当天会丢掉已过月份）。
        val old = data.entries.associateBy { it.id }
        val merged = loaded.copy(entries = loaded.entries.map { e ->
            if (e.createdAt.isBlank()) {
                val keep = old[e.id]?.createdAt?.takeIf { it.isNotBlank() }
                if (keep != null) e.copy(createdAt = keep) else e
            } else e
        })
        data = merged
        return kept
    }

    fun dataFilePath(): String = store.dataFilePath()

    fun backupDirHint(): String = store.backupHint()

    /** 上个会话的数据快照路径（本次进程第一次写盘之前的内容） */
    fun prevFilePath(): String? = store.prevFilePath()

    /** 读取本地数据时发现的问题，配置页会顶出来提示 */
    val loadWarning: String? get() = store.loadWarning
}

fun Repo.setSettings(f: (Settings) -> Settings) = edit { it.copy(settings = f(it.settings)) }

fun Repo.setEntry(id: String, f: (AssetEntry) -> AssetEntry) =
    edit { d -> d.copy(entries = d.entries.map { if (it.id == id) f(it) else it }) }

fun Repo.addEntry(e: AssetEntry) = edit { it.copy(entries = it.entries + e) }

fun Repo.removeEntry(id: String) = edit { d -> d.copy(entries = d.entries.filterNot { it.id == id }) }

fun Repo.addCategory(label: String) =
    edit { it.copy(categories = it.categories + Category(newId(), label, false)) }

fun Repo.removeCategory(id: String) = edit { d ->
    val cat = d.categories.firstOrNull { it.id == id } ?: return@edit d
    if (cat.builtin) d else d.copy(
        categories = d.categories.filterNot { it.id == id },
        entries = d.entries.filterNot { it.categoryId == id }
    )
}

fun Repo.addCashFlow(c: CashFlowItem) = edit { it.copy(cashFlows = it.cashFlows + c) }

fun Repo.removeCashFlow(id: String) = edit { d -> d.copy(cashFlows = d.cashFlows.filterNot { it.id == id }) }

/** 写入 / 更新一批区间基准价（按行情代码去重），v2.4 */
fun Repo.putBaselines(list: List<PriceBaseline>) = edit { d ->
    if (list.isEmpty()) return@edit d
    val byKey = list.associateBy { it.key }
    d.copy(baselines = d.baselines.filterNot { byKey.containsKey(it.key) } + list)
}

fun Repo.setChildren(list: List<Child>) = setSettings { it.copy(children = list) }

