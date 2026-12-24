package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.CashFlowItem
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.Settings
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow

/** 单个小孩被刨除出去的那几笔钱（现价合计） */
data class KidReserve(
    val name: String,
    val age: Int,
    val years: Int,
    val education: Double,
    val luckyMoney: Double,
    val pocketMoney: Double
) {
    val total get() = education + luckyMoney + pocketMoney
}

data class YearPoint(val age: Int, val free: Double, val kid: Double, val total: Double)

/** 躺平前积累曲线上的一个点 */
data class AccumPoint(val age: Int, val years: Int, val value: Double)

/**
 * 「如果 X 岁开始躺平」的体检结果：
 * assets 到那年总资产、kidReserve 那年教育池里还没花完的钱、drawable 那年可自由支取的本金、
 * monthlyFirst 那年首月能从本金取多少（v3.0 起这个数是**由同一段逐年推演认证的**：取到它就不会提前见底）、
 * netExtraFirst 那年本金还要直接垫付/收进的净现金流、
 * costAt 那年家庭月开销、depleteAge 提前见底的年龄（null = 能撑到规划年龄）、
 * targetLine 那年该摸到的躺平目标线、targetMet 手上的钱够不够上那条线。
 */
data class LieFlatCheck(
    val startAge: Int,
    val yearsFromNow: Int,
    val assets: Double,
    val emergency: Double,
    val kidReserve: Double,
    val drawable: Double,
    val monthlyFirst: Double,
    /**
     * 躺平后那一年仍在持续的净现金流（额外收入 − 额外支出，按各自周期折成那一年的月均额），已上浮到那一年。
     * **v3.0 起它只作说明，不再加进 [monthlyUsable]**：这些收支在推演里本来就直接走本金
     * （房贷从本金扣、房租进本金），再加一次等于同一笔钱扣两遍，见 [monthlyUsable]。
     */
    val netExtraFirst: Double,
    val costAt: Double,
    val depleteAge: Int?,
    val series: List<YearPoint> = emptyList(),
    /**
     * 那年该摸到的躺平目标线（v2.2 起是**固定金额**）。
     * 目标写的是「县城 200 万」，这条线就一直是 200 万，不随通胀上浮 ——
     * 通胀只作用在开销、支取额和现金流上（同样的日子越往后越贵，由「够不够花」那一关体现）。
     * <= 0 表示没设目标（既不选城市预设也没填自定义金额），这时目标线不参与判断。
     */
    val targetLine: Double = 0.0,
    /** 到那年手上的钱够不够上 [targetLine]；没设目标时恒为 true */
    val targetMet: Boolean = true,
    /**
     * 躺平后每一年里最紧的那个月的「本金支取 − 开销」（v2.1）。
     * 现金流带起止年龄时（房贷 55 岁还完、退休金 60 岁才开始），首月够花不代表年年够花。
     * 默认 0 = 不参与判断（手工构造的体检结果）。
     */
    val minSurplus: Double = 0.0
) {
    /**
     * 那年首月总共能花 = 当年从本金取出来付生活费的那笔（v3.0）。
     *
     * v2.9 及以前这里还额外加上 [netExtraFirst]，可同一笔额外支出**也已经从本金里扣过一遍**：
     * 本金按「整笔都拿来付生活费」解出年金，再被房贷扣一刀，年末必然翻负 →
     * depleteAge 落在规划年龄上 → costOk 唯一的过关途径只剩下把容差（0.1% 本金）撑到比这个洞还大，
     * 于是「每月还要再多存」被解到上百万。判据与本金口径在 v3.0 对齐到同一笔钱。
     */
    val monthlyUsable get() = monthlyFirst
    val monthlySurplus get() = monthlyUsable - costAt

    /** 只管钱够不够花：不提前见底、每一年都够本，且那年确实有本金可取或有净进账 */
    val costOk get() = depleteAge == null && minSurplus >= 0 && (drawable > 0.0 || netExtraFirst > 0.0)

    /** 差目标线还差多少（够上了或没设目标则 0） */
    val shortToTarget get() = if (targetMet) 0.0 else (targetLine - assets).coerceAtLeast(0.0)

    /** 两条都过关才算「这岁数真能躺」：够花，并且手上的钱够上躺平目标线 */
    val ok get() = costOk && targetMet
}

/** 首页的「每月可支取」和「躺平后资产走势」按哪一年起算 */
enum class DrawFrom {
    /** 目标线和现金流都过关的那一年 —— 也就是推荐躺平岁数 */
    BOTH_OK,

    /** 一直到规划年龄都过不了关，只能按今天（当前年龄）的资产直接支取 */
    TODAY
}

/**
 * 保守情景（v2.1）：年化收益比配置低 1 个百分点、其余输入不变时，同一套判据会给出什么结果。
 * 现实里收益不是固定的 3%，躺平后几十年遇上几年熊市很常见；这一行就是「收益不达标会怎样」的对照，
 * 不是预测，只是让人别把确定性模型当成保证。
 */
data class StressView(
    /** 保守情景用的年化收益（百分数） */
    val annualReturn: Double,
    val atToday: LieFlatCheck,
    val recommendedAge: Int?,
    /** 保守情景下首页口径的每月本金支取额 */
    val monthlyDraw: Double,
    val depleteAge: Int?
)

data class Plan(
    val totalNow: Double,
    val maturityTotal: Double,
    val target: Double,
    val targetSource: String,
    val progress: Double,
    val gapToTarget: Double,
    val emergency: Double,
    val kidReserves: List<KidReserve>,
    val kidTotal: Double,
    val drawable: Double,
    val yearsPlanned: Int,
    /** 首页支取口径下的每月本金支取额（= drawBase.monthlyFirst，见 drawFromAge） */
    val monthlyDraw: Double,
    /**
     * 今天（当前年龄）在发生的那笔额外收入的**月均运行率**（v3.0）：
     * 每月一笔照抄、每季度 ×4÷12、每年 ÷12；**一次性收付不计入运行率**（它只在指定的那一年走一笔），
     * 那种条目在「收支」页单独列一行，推演里按它自己那一年入账。
     */
    val extraIncome: Double,
    /** 同上，额外支出侧的月均运行率 */
    val extraExpense: Double,
    /**
     * 每月可花 = 本金支取（v3.0 起不再加额外净收支，那些钱本来就走本金），同样是 drawFromAge 那一年的口径
     */
    val safeMonthly: Double,
    val householdMonthlyCost: Double,
    /**
     * 首页那条曲线：先把攒钱段（${currentAge} → [drawFromAge]，不支取、每月自动新增照常滚入）画出来，
     * 再接上支取段（[drawFromAge] → planUntilAge 逐年取到花完）。起始年龄就是今天时只有支取段。
     */
    val series: List<YearPoint>,
    /** 支取段里提前见底的年龄（null = 能撑到 planUntilAge） */
    val depleteAge: Int?,
    /** 所有资产条目「每月自动新增」合计（人民币/月） */
    val monthlyAddTotal: Double,
    /** 按每月新增 + 年化收益，还要多少个月达到躺平金额；已达成为 0，永远到不了为 null */
    val monthsToTarget: Int?,
    val accumulation: List<AccumPoint>,
    val yearlyAddTotal: Double,
    /** 配置里「打算几岁开始躺平」，已按当前年龄与规划年龄夹紧 */
    val lieFlatAge: Int,
    /** 今天在两条判据（目标线 + 现金流）下的体检 */
    val atToday: LieFlatCheck,
    /** 配置的「打算 X 岁躺平」那一年的体检结果 */
    val atPlanAge: LieFlatCheck,
    /** 按目标线和现金流两条判据，最早可以开始躺平的那一年；到规划年龄前都不够则 null */
    val recommended: LieFlatCheck?,
    /**
     * 完全不看目标线、只管「够不够花又会不会提前见底」的最早一年（v1.x 的老判据）。
     * [recommended] 为 null 或明显更晚时，首页用它说明到底是哪一条卡住了。
     */
    val cashOnly: LieFlatCheck?,
    /** 首页支取与走势曲线的起算依据 */
    val drawFrom: DrawFrom,
    /** 首页支取与走势曲线的起始年龄（= drawBase.startAge） */
    val drawFromAge: Int,
    /** 首页支取与走势曲线用的那一年体检（推荐岁数 → 只看够花 → 今天） */
    val drawBase: LieFlatCheck,
    /** 支取段的月数：(planUntilAge − drawFromAge) × 12，首页那行「÷ N 个月」用 */
    val drawMonths: Int,
    /**
     * 想在计划岁数躺平，每月还得再多存多少（含够上目标线那部分）；已经够则 null。
     * v3.0：支取额改成由推演认证之后，这个数只剩「够上目标线 + 生活费」这两件正经事，
     * 不再是过去那种靠撑大容差解出来的上百万（见 [LieFlatCheck.monthlyUsable]）。
     */
    val requiredExtraMonthlyAdd: Double?,
    /** 应急金 + 教育金比全部资产还多出来的部分（> 0 时预留被压缩过，首页要提醒） */
    val reserveShortfall: Double = 0.0,
    /** 收益低 1 个百分点的保守对照；配置收益已经是 0 时为 null */
    val stress: StressView? = null
) {
    /** 起始那年每月可花 与 那年家庭月开销 的差额，正数=富余（同口径，见 drawBase） */
    val monthlySurplus get() = drawBase.monthlySurplus
    /** 现在（当前年龄）就能正式躺平：够花、不提前见底，且已经够上躺平目标线 */
    val canLieFlat get() = atToday.ok

    /** 只看够不够花的最早年龄（不管目标线）；连这个都推不出来则 null */
    val cashOnlyAge: Int? get() = cashOnly?.startAge

    /**
     * 有没有真的设过躺平目标线（v2.9）。
     * 「没设目标」时 [target] 是 0、[progress] 是 0、[gapToTarget] 也是 0 —— 三个 0 挤在一起，
     * 界面就会把「没这条线」渲染成「完成度 0%、还差 0 元、情绪低落」，读起来像「你一点都没攒」。
     * 所有展示完成度 / 还差多少钱的地方都要先看这个标志（SettingsScreen 一开始就是这么写的）。
     */
    val targetSet: Boolean get() = target > 0.0

    /** 推荐躺平岁数；到规划年龄前都不够则 null */
    val recommendedAge: Int? get() = recommended?.startAge

    /** 新增金额的年合计（用于首页与积累曲线说明） */
    val yearsToTargetText: String?
        get() = monthsToTarget?.let { m ->
            if (m == 0) "已达成" else "${m / 12} 年 ${m % 12} 个月"
        }
}

private fun toCny(raw: Double, currency: Currency, s: Settings): Double = when (currency) {
    Currency.USD -> raw * s.usdToCny
    Currency.HKD -> raw * s.hkdToCny
    Currency.CNY -> raw
}

/** 币种中文名 */
fun currencyLabel(c: Currency): String = when (c) {
    Currency.CNY -> "人民币"
    Currency.USD -> "美元"
    Currency.HKD -> "港元"
}

/** 市值（折算人民币）：股票按 股数 × 现价，其余按本金 */
fun AssetEntry.valueCny(s: Settings): Double =
    toCny(if (shares > 0 && pricePerShare > 0) shares * pricePerShare else amount, currency, s)

/**
 * **展示用当前值**（折算人民币，v4.1）：参与按月累加的条目走「已经补算到今天」的余额，
 * 其余条目（股票、没填每月新增的、连创建时间都没有的旧条目）与 [valueCny] 逐位相同。
 *
 * 总额、资产列表、类目合计、分享报表都走这一个出口，所以「总额 = 各条目展示值之和」恒成立。
 * 只算不写回 `amount`：本金、盈亏、清仓回款、汇率折算仍然读 [valueCny] / [costCny]。
 */
fun AssetEntry.currentValueCny(s: Settings, today: LocalDate): Double =
    if (accruesMonthly()) toCny(accruedValueRaw(today), currency, s) else valueCny(s)

/** 每月自动新增（折算人民币/月） */
fun AssetEntry.monthlyAddCny(s: Settings): Double = toCny(monthlyAdd, currency, s)

/** 本金 / 买入总成本（折算人民币）。股票用它算「买这笔花了多少钱」，不是市值 */
fun AssetEntry.costCny(s: Settings): Double = toCny(amount, currency, s)

/** 股票：每股买入成本（原币种）。没填股数或没填成本则 null */
fun AssetEntry.costPerShare(): Double? =
    if (shares > 0 && amount > 0) amount / shares else null

/** 股票：市值 − 买入总成本，单位是这条记录自己的币种。数据不全则 null */
fun AssetEntry.pnlAmount(): Double? =
    if (shares > 0 && pricePerShare > 0 && amount > 0) shares * pricePerShare - amount else null

/** 股票：盈亏百分数（正=赚，负=亏）。数据不全则 null */
fun AssetEntry.pnlPct(): Double? {
    if (shares <= 0 || pricePerShare <= 0 || amount <= 0) return null
    return (shares * pricePerShare - amount) / amount * 100.0
}

/**
 * 「买入成本」这一栏看起来填的不是总成本 —— 十有八九是把**每股买入价**填进了总成本栏，
 * 于是 市值 ÷ 成本 会出现几百倍的「收益率」，明明亏钱却显示成大幅上涨。
 * 判据：每股成本 ÷ 现价 落在 [0.2, 5] 之外（正常买入很少差 5 倍以上）。
 */
fun AssetEntry.costLooksLikePerShare(): Boolean {
    if (shares < 2 || amount <= 0 || pricePerShare <= 0) return false
    return amount / shares / pricePerShare !in 0.2..5.0
}

/**
 * 股票类目的整体账，三个口径分开算（v2.8 修掉了「市值漏掉没填成本的持仓」）：
 * - **本金**：所有填了买入成本的条目，折人民币；
 * - **市值**：只要股数 + 现价齐全就算，**不再要求成本也填了**（成本填没填不影响股票值多少钱）；
 * - **盈亏**：只统计股数 / 现价 / 成本都齐全的条目，分母是这些条目自己的成本，
 *   分子也只减这些条目自己的市值，免得把「没填成本那几笔的市值」算成浮盈。
 *
 * [unpricedCostCny] 是还没取到现价的那几笔按买入成本折算的金额 —— 类目大字（Σ[valueCny]）
 * 就是这么兜底的，界面要把它说清楚，免得大字和「当前市值」看着对不上。
 */
data class StockSummary(
    /** 类目里的条目总数 */
    val count: Int,
    /** 填了买入成本的笔数 */
    val costCount: Int,
    val costCny: Double,
    /** 股数 + 现价齐全 → 计入市值的笔数 */
    val pricedCount: Int,
    val marketCny: Double,
    /** 股数 + 现价 + 成本齐全 → 能算盈亏的笔数 */
    val valuedCount: Int,
    val valuedCostCny: Double,
    /** 能算盈亏那几笔自己的市值（盈亏分子只能用它） */
    val valuedMarketCny: Double,
    /** 还没取到现价的笔数按买入成本折算的金额 */
    val unpricedCostCny: Double
) {
    /** 能算盈亏的条目至少有一条、且有成本做分母 */
    val hasPnl get() = valuedCount > 0 && valuedCostCny > 0
    val pnlCny get() = valuedMarketCny - valuedCostCny
    val pnlPct get() = if (hasPnl) pnlCny / valuedCostCny * 100.0 else null
    /** 还没取到现价的笔数 */
    val unpricedCount get() = count - pricedCount
    /** 有现价但没填成本 → 市值算了、盈亏算不了的笔数 */
    val pricedWithoutCostCount get() = pricedCount - valuedCount
}

fun stockSummary(entries: List<AssetEntry>, s: Settings): StockSummary {
    var cost = 0.0
    var costCount = 0
    var market = 0.0
    var pricedCount = 0
    var valuedCost = 0.0
    var valuedMarket = 0.0
    var valuedCount = 0
    var unpricedCost = 0.0
    entries.forEach { e ->
        val c = toCny(e.amount, e.currency, s)
        if (e.amount > 0) {
            cost += c
            costCount++
        }
        if (e.shares > 0 && e.pricePerShare > 0) {
            val mv = toCny(e.shares * e.pricePerShare, e.currency, s)
            market += mv
            pricedCount++
            if (e.amount > 0) {
                valuedCost += c
                valuedMarket += mv
                valuedCount++
            }
        } else {
            unpricedCost += c
        }
    }
    return StockSummary(
        count = entries.size, costCount = costCount, costCny = cost,
        pricedCount = pricedCount, marketCny = market,
        valuedCount = valuedCount, valuedCostCny = valuedCost, valuedMarketCny = valuedMarket,
        unpricedCostCny = unpricedCost
    )
}

/**
 * **v3.4 兼容式**：期限结束时的本息合计（折算人民币），一律当作「从今天起再走满 `years` 年」。
 * 本金按计息方式（定期单利 / 理财复利），每月新增按月末存入、月利率复利滚入；没填期限就不做预测。
 *
 * v3.5 起**界面不再使用这个式子**（总账、卡片、弹窗全部走 [maturityCny] 的 `(s, today)` 重载），
 * 保留它只有两个用途：① 回归测试锁住「旧算法长什么样」；② 给没填存入日期的条目当等价写法
 * —— 那种情况下两者逐分相同，所以旧数据不会因为升级而变数。
 */
fun AssetEntry.maturityCny(s: Settings): Double {
    val rawBase = if (shares > 0 && pricePerShare > 0) shares * pricePerShare else amount
    if (years <= 0.0) return toCny(rawBase, currency, s)
    val r = annualRate / 100.0
    if (r <= 0.0 && monthlyAdd <= 0.0) return toCny(rawBase, currency, s)

    val principal = when {
        r <= 0.0 -> rawBase
        interestMode == InterestMode.COMPOUND -> rawBase * (1.0 + r).pow(years)
        // 「不计息」就是活期/现金/不计息借款：填了年利率也不该凭空长出利息来
        interestMode == InterestMode.NONE -> rawBase
        else -> rawBase * (1.0 + r * years)
    }
    val rm = if (interestMode == InterestMode.NONE) 0.0 else r / 12.0
    val months = years * 12.0
    val adds = when {
        monthlyAdd <= 0.0 -> 0.0
        rm > 0.0 -> monthlyAdd * ((1.0 + rm).pow(months) - 1.0) / rm
        else -> monthlyAdd * months
    }
    return toCny(principal + adds, currency, s)
}

// ===== v3.5：到期日按存入日推算 =====

/**
 * 到期日 = 存入日 + 期限（真实日历加法，`plusYears` / `plusMonths` 自己会把 2 月 29 日、
 * 1 月 31 日这种月末边界落到当月最后一天，2024-01-31 存 1 个月得到 2024-02-29）。
 * 没填存入日期、或没填期限 → null（= 还是 v3.4 那种「从现在起 years 年」的说法，没有确定的到期日）。
 */
fun AssetEntry.maturityDate(): LocalDate? {
    val start = startDateOrNull() ?: return null
    if (years <= 0.0) return null
    val whole = floor(years).toInt()
    // 期限允许写 2.5 这种小数：零头换成月（四舍五入到整月），凑满 12 个月进一位
    var extra = Math.round((years - whole) * 12.0).toInt()
    var y = whole
    if (extra >= 12) {
        y += extra / 12
        extra %= 12
    }
    return start.plusYears(y.toLong()).plusMonths(extra.toLong())
}

/**
 * 距到期还剩几天（负数 = 已经到期）。没填存入日期 / 没填期限 → null。
 */
fun AssetEntry.daysToMaturity(today: LocalDate): Long? {
    val due = maturityDate() ?: return null
    return due.toEpochDay() - today.toEpochDay()
}

fun AssetEntry.termAlreadyEnded(today: LocalDate): Boolean {
    val d = daysToMaturity(today) ?: return false
    return d <= 0L
}

/**
 * 「每月自动新增」还要滚几个月（v3.5）。
 *
 * · 没填存入日期 → `years × 12`，和 v3.4 一字不差；
 * · 填了 → 只算**从今天到到期日**还剩下的月份（零头按天数折算）。
 *   已经过掉的那几个月，定投早就打在余额里了，再算一遍就是把同一笔钱数两次。
 * · 已到期 → 0。
 */
fun AssetEntry.monthsToMaturity(today: LocalDate): Double {
    if (years <= 0.0) return 0.0
    val due = maturityDate() ?: return years * 12.0
    val left = due.toEpochDay() - today.toEpochDay()
    if (left <= 0L) return 0.0
    // 用「365 ÷ 12 ≈ 30.42 天/月」把剩余天数折成月数，跨年、闰月都落在同一个换算上
    return (left / 30.4375).coerceAtMost(years * 12.0)
}

/**
 * 从今天到到期日还剩几年（v3.5）= [monthsToMaturity] ÷ 12。
 * 没填存入日期 → 就是 `years`，与 v3.4 逐位相同。
 */
fun AssetEntry.yearsToMaturity(today: LocalDate): Double = monthsToMaturity(today) / 12.0

/**
 * 到期本息合计（v3.5 版）：**从今天起再走满剩下的那截期限**，不是永远从今天的 `years` 年。
 *
 * 本金与每月新增用同一个时钟：存了一年、期限三年的定期，账上这 10 万已经含了一年的利息，
 * 到期只该再滚两年，而不是又滚三年；定投那半截同样只滚剩下的月份。
 * 已到期 → 期限 0，本息就是当前这笔钱（不再往上画饼）。
 * 其余公式与 [maturityCny] 相同；没参与按月累加的条目没填存入日期时与
 * [maturityCny]（v3.4）逐分相同，所以旧数据的「到期本息预估」不会因升级而变。
 *
 * v4.1 起参与按月累加的条目（[accruesMonthly]）从**当前值**继续滚，不再从本金重滚整段：
 * 当前值里已经含了历史累加的每月新增与利息，再从本金滚一遍就把同一笔钱数了两遍。
 * v4.1.1 起预览与滚存模型**同一条链**；v4.1.3 起单利按日计提（r/365，与 [interestGrowth] 同口径）：
 * 预览 = 当前基数继续加未来累加日新增 + 已计提利息 + 未来按日利息（本金与每笔新增各自计天）；
 * 复利有每月新增的按月滚存闭式（需求 #1 口径），复利无每月新增的按 (1+r)^(剩余天数/365) 续滚；
 * 不计息 / 年利率 0 = 当前值 + 剩余月份 × 每月新增。
 * 没参与累加的条目（股票、无新增且无利息）一个数字都不变，仍走下面这段 v3.5 原式。
 */
fun AssetEntry.maturityCny(s: Settings, today: LocalDate): Double {
    if (!accruesMonthly()) return maturityCnyV35(s, today)
    return maturityRawFrom(accruedValueRaw(today), amount + accrualPeriods(today) * monthlyAdd, today)
        .let { toCny(it, currency, s) }
}

/**
 * 从给定基数滚「今天 → 到期日」的剩余期限（v4.4 抽出，供扣减后的池子复用同一条式子）：
 * [base] 是滚存基数（当前本息），[principal] 是其中的本金口径（单利的未来利息只对本金计）。
 */
fun AssetEntry.maturityRawFrom(base: Double, principal: Double, today: LocalDate): Double {
    val months = monthsToMaturity(today)
    val r = annualRate / 100.0
    val rm = if (interestMode == InterestMode.NONE) 0.0 else r / 12.0
    val a = monthlyAdd
    val due = maturityDate()
    val leftDays = if (due != null) (daysToMaturity(today) ?: 0L).coerceAtLeast(0L).toInt()
    else (years * 365.0).toInt()
    return when {
        months <= 0.0 -> base
        interestMode == InterestMode.COMPOUND && rm > 0.0 && a > 0.0 -> {
            // V_k = V_{k-1}×(1+rm) + A 的闭式：当前值滚剩余月数 + 每月新增年金
            val g = (1.0 + rm).pow(months)
            base * g + a * (g - 1.0) / rm
        }
        interestMode == InterestMode.COMPOUND && rm > 0.0 ->
            base * (1.0 + r).pow(leftDays / 365.0)
        interestMode == InterestMode.SIMPLE && rm > 0.0 -> {
            // 单利按日：基数不含累计利息；未来新增自其累加日起计天
            val n = accrualPeriods(today)
            val b0 = principal.coerceAtLeast(0.0)
            val i0 = (base - (amount + n * a)).coerceAtLeast(0.0)
            val horizon = today.plusDays(leftDays.toLong())
            var k = n + 1
            var cnt = 0
            var addDays = 0L
            while (true) {
                val d = accrualDateAt(k) ?: break
                if (d.isAfter(horizon)) break
                if (due != null && d.isAfter(due)) break
                cnt++
                addDays += leftDays - java.time.temporal.ChronoUnit.DAYS.between(today, d).toInt() + 1
                k++
            }
            val bEnd = b0 + cnt * a
            val iFuture = r / 365.0 * (b0 * leftDays + a * addDays)
            bEnd + i0 + iFuture
        }
        else -> base + a * months
    }
}

/** v3.5 的原式：只滚「今天 → 到期日」剩下的那截期限，从本金起算 */
private fun AssetEntry.maturityCnyV35(s: Settings, today: LocalDate): Double {
    val rawBase = if (shares > 0 && pricePerShare > 0) shares * pricePerShare else amount
    if (years <= 0.0) return toCny(rawBase, currency, s)
    val r = annualRate / 100.0
    if (r <= 0.0 && monthlyAdd <= 0.0) return toCny(rawBase, currency, s)
    val term = yearsToMaturity(today)

    val principal = when {
        r <= 0.0 -> rawBase
        interestMode == InterestMode.COMPOUND -> rawBase * (1.0 + r).pow(term)
        interestMode == InterestMode.NONE -> rawBase
        else -> rawBase * (1.0 + r * term)
    }
    val rm = if (interestMode == InterestMode.NONE) 0.0 else r / 12.0
    val months = term * 12.0
    val adds = when {
        monthlyAdd <= 0.0 || months <= 0.0 -> 0.0
        rm > 0.0 -> monthlyAdd * ((1.0 + rm).pow(months) - 1.0) / rm
        else -> monthlyAdd * months
    }
    return toCny(principal + adds, currency, s)
}

fun monthlyInterestCny(e: AssetEntry, s: Settings): Double {
    val base = e.valueCny(s)
    return if (e.annualRate > 0 && e.interestMode != InterestMode.NONE) base * e.annualRate / 100.0 / 12.0 else 0.0
}

/** v4.2：预计月息按「当前本金 + 已计提收益」估（与卡片主值同口径），不再只按原始本金 */
fun monthlyInterestCny(e: AssetEntry, s: Settings, today: LocalDate): Double {
    val base = e.currentValueCny(s, today)
    return if (e.annualRate > 0 && e.interestMode != InterestMode.NONE) base * e.annualRate / 100.0 / 12.0 else 0.0
}

/**
 * 增长型年金**初值**：假设这几年里本金除了生活费不再进出别的钱，每月能取多少，
 * 按 `project()` 的支取口径正好在 years 年后取完。
 *
 * v2.9 起这一式和 `project()` 是**同一个模型**：那笔钱每年末取出 `12 × C × (1+通胀)^t`，
 * 年初按 `(1+年化收益)` 滚存，所以定 C 的条件是
 *
 * · pv = Σ(k=1…years) 12C(1+gi)^k ÷ (1+gr)^k = 12C × Σ q^k, q = (1+gi) ÷ (1+gr)
 *
 * 以前这里按「月利率 = 年化÷12、每月付一次」解（Plan.kt v1.x~v2.8），和逐年模拟并不等价：
 * 月复利累出来的有效年利率是 (1+gr/12)^12 > 1+gr，于是解出的支取额系统性偏高 0.1%~2.3%，
 * 年末余额被推成负数 —— 首页因此报「本金将在 N 岁（= 规划年龄）前后耗尽」，`costOk` 判 false，
 * 推荐岁数凭空往后推几年。240 组 (收益×通胀×年限) 参数扫描里 **80 组** 会这样误报。
 * 换成同模型后这些误判全部消失，月支取额只降 0.1%~2.3%（默认 3%/2.5%/45 年那一档差 0.001%）。
 *
 * v3.0 起它只是 [sustainableMonthlyDraw] 的起点猜测：本金在生活费之外还要付别的钱
 * （教育金扣穿、应急金补足、房贷、一次性大额），那年少的那一刀不在这一式里，
 * 光用它定支取额就会把本金取到负数 —— 这就是「每月再多存 173 万」的来源。
 */
private fun monthlyPayment(pv: Double, years: Int, annualReturn: Double, annualInflation: Double): Double {
    if (pv <= 0.0 || years <= 0) return 0.0
    val q = (1.0 + annualInflation) / (1.0 + annualReturn)
    // Σ(k=1…years) q^k，q≈1 时取极限值 years（通胀正好等于收益的那档配置）
    val sum = if (abs(q - 1.0) < 1e-9) years.toDouble() else q * (1.0 - q.pow(years)) / (1.0 - q)
    return if (sum > 0.0) pv / (12.0 * sum) else 0.0
}

/**
 * 那一年每月究竟能从本金取多少（v3.0）：**用 [project] 自己解**，取「不会提前见底」里最大的那一档。
 *
 * 为什么不能用解析式 [monthlyPayment] 一把梭：同一笔本金在推演里还要付别的钱 ——
 * 教育金扣穿了从可支取池补、收益跑不过通胀时每年补应急金、房贷 / 赡养 / 一次性大额直接从本金走。
 * 解析式当这些年少的一切都不存在，把整笔本金都摊成生活费，于是模拟到最后一年必然翻负，
 * 判据 `depleteAge == null` 就只剩一条出路：让容差（本金的 0.1% + 1 元）大过那个洞 ——
 * 反解「每月还要多存多少」时被解到上百万（现场：40 岁、本金 215 万、每月新增 2.7 万、
 * 收益 1% < 通胀 2.5%，缺口只有 5.8 万，却报「再多存 89 万/月」）。
 *
 * 现在改成在 [0, 解析值] 里夹逼（有净进账时先按倍往上探），可行条件是
 * `Projection.minFree >= 0` —— 可支取池在推演里**一次都没有被取成负数**（不带容差），
 * 所以返回的支取额天然满足 `depleteAge == null`，还留出安全边；首页的「每月可支取」
 * 和判据用的是同一个数。取多少和「撑不撑得住」是单调关系（每一年余额都随 draw 递减），夹逼成立。
 */
private fun sustainableMonthlyDraw(
    s: Settings,
    startAge: Int,
    yearsFromToday: Int,
    free0: Double,
    kid0: Double,
    emergency: Double,
    flows: List<CashFlowItem>,
    years: Int,
    emergencyTarget0: Double,
    poolIds: Set<String> = emptySet(),
    poolToday: LocalDate? = null
): Double {
    if (years <= 0 || free0 <= 0.0) return 0.0
    val gr = s.annualReturn / 100.0
    val gi = s.inflation / 100.0
    /** 取这么多，逐年模拟到规划年龄，可支取池会不会被取穿。取得越多越容易穿，单调，可以直接夹逼 */
    fun survives(draw: Double): Boolean = project(
        s = s, startAge = startAge, yearsFromToday = yearsFromToday,
        free0 = free0, kid0 = kid0, emergency = emergency,
        monthlyDraw = draw, flows = flows, years = years,
        withSeries = false, emergencyTarget0 = emergencyTarget0,
        poolIds = poolIds, poolToday = poolToday
    ).minFree >= 0.0

    val analytic = monthlyPayment(free0, years, gr, gi)
    if (!survives(analytic)) {
        if (analytic <= 0.0) return 0.0
        var lo = 0.0
        var hi = analytic
        repeat(BISECT_STEPS) {
            val mid = (lo + hi) / 2.0
            if (survives(mid)) lo = mid else hi = mid
        }
        return lo
    }
    // 解析值都撑得住，说明这些年少还有净进账（房租、退休金）垫着，本金能取更多 —— 往上探边界。
    // 没有进账型现金流时不做这趟探索，绝大多数配置就停在两次推演上。
    if (flows.none { it.isIncome }) return analytic
    var lo = analytic
    var hi = if (analytic > 0.0) analytic * 2.0 else 1.0
    var guard = 0
    while (survives(hi)) {
        if (hi > DRAW_SEARCH_CEILING || ++guard > 60) return hi.coerceAtMost(DRAW_SEARCH_CEILING)
        lo = hi
        hi *= 2.0
    }
    repeat(BISECT_STEPS) {
        val mid = (lo + hi) / 2.0
        if (survives(mid)) lo = mid else hi = mid
    }
    return lo
}

/** 夹逼步数：每步减半，30 步后区间宽度已经是初始宽度的 1e-9，够不到分的精度 */
private const val BISECT_STEPS = 30

/** 每月支取额的搜索上限（元/月）。再大的数在现实配置里没有意义，只是防止探索发散 */
private const val DRAW_SEARCH_CEILING = 100_000_000.0

/**
 * 额外收支在**第 y 个日历年**（y=0 是今年，对应年龄 currentAge + y）的名义年额合计（元，正 = 净进账）。
 *
 * 抽成一支公共函数只为一件事：逐年推演（[project]）和逐月攒钱推演（[savingsNetPerMonth]）
 * 必须共用同一笔钱。[CashFlowItem.amountAtMonth] 全年求和恒等于这里，所以两条口径在任何一年都对得上，
 * 测试也是按这条不变量断言的（`monthlyAndYearlyCalibersAgreeOnEveryYear`）。
 */
internal fun netFlowYear(
    flows: List<CashFlowItem>,
    currentAge: Int,
    y: Int,
    poolIds: Set<String> = emptySet(),
    today: LocalDate? = null
): Double {
    val age = currentAge + y
    var sum = 0.0
    flows.forEach { f ->
        // v4.4 去重：挂池支出的已扣期数已经真实减少了资产基数，推演只计还没发生的期数
        val a = if (today != null && f.id in poolIds)
            f.pendingOccurrences(y, today, currentAge) * f.monthlyAmount
        else f.annualAmountIn(age, currentAge)
        if (a != 0.0) sum += if (f.isIncome) a else -a
    }
    return sum
}

/** 攒钱曲线最多画 60 年，逐月净额要备到那时候（达标时间本身仍然只算到规划年龄） */
private const val ACCUM_MAX_YEARS = 60

/**
 * 躺平前那段路**逐月**的净追加额（v3.3）：每月自动新增 + 那个月真在发生的额外收支。
 *
 * 通胀基准和 [project] 完全一致：第 m 个月落在距今年第 `m / 12` 个日历年，
 * 那一年在推演里乘的是 `(1+gi)^(年序+1)`，这里也乘同一个数；
 * 于是「某一年 12 个月加起来的额外收支」= `netFlowYear(...) × 那一年的通胀`，一分不差。
 * 没有任何额外收支时每个格子就是 `monthlyAdd` 本身，和 v3.2 的恒定月追加是同一个序列。
 *
 * `internal` 是给单测看的：测试要拿「某一年 12 个格子里的额外收支部分」和 [netFlowYear] 直接对账，
 * 这就是两条口径在同一年必须一致的那条不变量（见 `CashFlowProjectionTest`）。
 */
internal fun savingsNetPerMonth(
    s: Settings,
    monthlyAdd: Double,
    flows: List<CashFlowItem>,
    months: Int,
    poolIds: Set<String> = emptySet(),
    today: LocalDate? = null
): DoubleArray {
    val n = months.coerceAtLeast(0)
    val net = DoubleArray(n) { monthlyAdd }
    if (flows.isEmpty() || n <= 0) return net
    val gi = s.inflation / 100.0
    flows.forEach { f ->
        if (today != null && f.id in poolIds) {
            // v4.4 去重：只把「今天之后还没扣」的期数落进当月格子，账本扣过的不再重复
            f.pendingDates(today, s.currentAge, today.plusMonths(n.toLong()))
                .forEach { d ->
                    val m = monthOffset(d, today)
                    if (m in 0 until n)
                        net[m] -= f.monthlyAmount * (1.0 + gi).pow(m / 12 + 1)
                }
            return@forEach
        }
        for (m in 0 until n) {
            val a = f.amountAtMonth(m, s.currentAge)
            if (a != 0.0) net[m] += (if (f.isIncome) a else -a) * (1.0 + gi).pow(m / 12 + 1)
        }
    }
    return net
}

/**
 * 需要多少个月，本金 P 在月利率 rm 上滚动、每月追加额取 `net[m-1]`，才能攒到目标金额（固定值，不上通胀）。
 * v3.3 之前这里只有「一个恒定的 monthlyAdd」，额外收支根本进不来，所以房贷还到 60 岁、
 * 55 岁起领退休金都不会影响首页那句「预计 X 年后够上目标线」——现在会了。
 */
private fun monthsToReach(
    p: Double,
    monthlyRate: Double,
    net: DoubleArray,
    target: Double,
    maxMonths: Int
): Int? {
    if (target <= 0.0) return null
    if (p >= target) return 0
    // 一分钱不存、又完全没有收益，才真的永远攒不到（老代码在这里对「不存钱」一律返回 null）
    if (monthlyRate <= 0.0 && net.none { it > 0.0 }) return null
    val a = 1.0 + monthlyRate
    var v = p
    // 只算到规划年龄为止：78 年后才攒够，对「几岁能躺」没有任何参考价值
    val last = minOf(maxMonths, MAX_MONTHS, net.size)
    for (m in 1..last) {
        v = v * a + net[m - 1]
        if (v >= target) return m
    }
    return null
}

/** 达标时间最多算 100 年，再久就没有参考意义了 */
private const val MAX_MONTHS = 1200

/** 应急金目标额（元）：填了固定金额就用它，否则留 N 个月的家庭开销（v4.5 起公开给应急台账用） */
fun emergencyOf(s: Settings): Double =
    if (s.emergencyFund > 0) s.emergencyFund else s.perCapitaMonthlyCost * s.householdSize * s.emergencyMonths

/**
 * 三池逐年推演：可支取池 / 孩子预留池 / 应急基金（应急基金不动，只计入总资产）。
 * 曲线第 0 点是 startAge，距今 yearsFromToday 年。
 * 两种通胀基准要分清：
 * · monthlyDraw 是「第 0 点那一年的月支取额」，所以支取按投影自身年数 (1+gi)^t 上浮；
 * · 教育金和额外现金流是现实里发生的开销/进账，按「距今年」(1+gi)^(yearsFromToday+t) 上浮。
 * startAge = 当前年龄时两者重合，就是首页那条走势曲线；monthlyDraw = 0、yearlyAdd > 0 时是躺平前的攒钱阶段。
 */
private class Projection(
    val series: List<YearPoint>,
    val depleteAge: Int?,
    val freeEnd: Double,
    val kidEnd: Double,
    /** 期末应急金（它也在生息，跑不过通胀时从可支取池补足过） */
    val emergencyEnd: Double,
    /** 整个推演里最紧的那一年的「本金取出来付生活费的钱 − 每月开销」（额外收支走的是本金那条账，不再重复计入） */
    val minSurplus: Double,
    /**
     * 推演过程中可支取池的**最低期末余额**（v3.0）。
     * 「见底」那条判据用的是 `free < -(free0×0.1% + 1 元)` 这个容差 —— 它适合给人看
     * （计划本来就是设计到规划年龄花完的，差一点点不算崩），但不能拿来**定支取额**：
     * 夹逼会收敛到容差边上，报出来的「每月可取」其实已经是负余额那一档。
     * 这个字段不带容差，`minFree >= 0` 才是「这些年里本金一次都没被取穿过」。
     */
    val minFree: Double
)

private fun project(
    s: Settings,
    startAge: Int,
    yearsFromToday: Int,
    free0: Double,
    kid0: Double,
    emergency: Double,
    monthlyDraw: Double,
    flows: List<CashFlowItem>,
    years: Int,
    yearlyAdd: Double = 0.0,
    withSeries: Boolean = true,
    /** v4.4 去重：挂池支出的 id 与「今天」，推演只计还没扣的期数 */
    poolIds: Set<String> = emptySet(),
    poolToday: LocalDate? = null,
    /** 「N 个月开销」这个应急金标准在**今天**值多少钱；池子起点可能已经滚过几年，标准要按距今年上浮 */
    emergencyTarget0: Double = emergency
): Projection {
    val gi = s.inflation / 100.0
    val gr = s.annualReturn / 100.0
    var free = free0
    var kid = kid0
    var emg = emergency
    val series = ArrayList<YearPoint>(if (withSeries) years + 1 else 0)
    if (withSeries) series.add(YearPoint(startAge, free, kid, free + kid + emg))
    var depleteAge: Int? = null
    var minSurplus = Double.MAX_VALUE
    var minFree = free0
    val cost0 = s.perCapitaMonthlyCost * s.householdSize

    for (t in 1..years) {
        val infl = (1.0 + gi).pow(yearsFromToday + t)
        var kidCost = 0.0
        s.children.forEach { c ->
            if (c.age + yearsFromToday + t - 1 < s.kidFundUntilAge) {
                kidCost += (s.educationAnnual + s.luckyMoneyAnnual + s.pocketMoneyMonthly * 12) * infl
            }
        }
        val draw = monthlyDraw * 12 * (1.0 + gi).pow(t)
        // 房贷会还完、退休金要等到法定年龄才开始 —— 只算那一年真的在发生的收支。
        // v3.0：一笔钱按「每月 / 每季度 / 每年 / 一次性」发生，先折成**那一年的名义年额**再上通胀，
        // 一次性只在它自己那一年走一笔，不摊成月供、也不年年重复。
        // v3.3：年额再按「起始时间 / 持续时长」折算成真正走账的那几个月（annualAmountIn 带 currentAge 那一式），
        // 所以「半年后开始、还 6 个月」的支出只按 6 个月计费，不会算成整年 12 个月。
        val ageThisYear = startAge + t - 1
        val yearFlow = netFlowYear(flows, s.currentAge, ageThisYear - s.currentAge, poolIds, poolToday)
        val netExtra = yearFlow * infl
        // v3.0：yearFlow 已经在下面从本金走账了，这里只比「生活费那一刀取多少够不够」，
        // 再把 yearFlow 加一遍就是同一笔钱扣两次（v2.9 的反推天文数字的一半来源）。
        val surplus = monthlyDraw * (1.0 + gi).pow(t) - cost0 * infl
        if (surplus < minSurplus) minSurplus = surplus

        kid *= (1.0 + gr)
        val fromFree: Double
        if (kid >= kidCost) {
            kid -= kidCost
            fromFree = 0.0
        } else {
            fromFree = kidCost - kid
            kid = 0.0
        }
        free = free * (1.0 + gr) - draw - fromFree + netExtra + yearlyAdd

        // 应急金不是压在箱底的现金：它同样放在生息资产里，所以按收益滚；
        // 但「N 个月开销」这个标准会随通胀变高，收益跑不过通胀时每年从可支取池补足差额。
        emg *= (1.0 + gr)
        val emgWant = emergencyTarget0 * infl
        if (emg < emgWant) {
            free -= emgWant - emg
            emg = emgWant
        }

        // 计划本身就是设计成到 planUntilAge 花完，只有明显提前花光才算「耗尽」
        val epsilon = free0 * 0.001 + 1.0
        if (free < minFree) minFree = free
        if (free < -epsilon && depleteAge == null) depleteAge = startAge + t
        if (withSeries) series.add(YearPoint(startAge + t, free, kid, free + kid + emg))
    }
    return Projection(
        series, depleteAge, free, kid, emg,
        if (years <= 0) 0.0 else minSurplus,
        if (years <= 0) free0 else minFree
    )
}

/**
 * 汇总一版计划。`today` 决定两件事：
 * · v3.5 的「到期本息总账」—— 填了存入日期的那些笔，总账里那份与持仓卡片走的是同一个 `maturityCny(s, today)`；
 * · v4.1 的按月累加 —— 总额与各判据用的是「补算到今天」的 [currentValueCny]。
 * 默认值写在签名里（调用点不填 = 取当天），函数体内不读时钟，测试一律显式注入 today。
 * 没填存入日期、也没有创建时间的条目（= 所有旧数据）与 `today` 无关，逐分等于 v3.4 / v4.0。
 */
fun computePlan(data: AppData, today: LocalDate = LocalDate.now()): Plan {
    val s = data.settings
    // 所有判据都走同一个 Ctx，省得「推荐岁数」和「攒钱策略」两套口径各算一遍基础量
    val cx = ctxOf(data, today)

    val totalNow = data.totalCnyDeducted(today)
    val maturityTotal = data.entries.sumOf { data.maturityCnyDeducted(it, today) }
    val target = cx.target
    val targetSource = targetSourceOf(s)
    val progress = if (target > 0) totalNow / target else 0.0

    val emergency = cx.emergency
    val kidReserves = s.children.map { c ->
        val y = (s.kidFundUntilAge - c.age).coerceAtLeast(0)
        KidReserve(
            name = c.name, age = c.age, years = y,
            education = s.educationAnnual * y,
            luckyMoney = s.luckyMoneyAnnual * y,
            pocketMoney = s.pocketMoneyMonthly * y * 12
        )
    }
    val kidTotal = cx.kidTotal
    val drawable = cx.drawable

    val yearsPlanned = (s.planUntilAge - s.currentAge).coerceAtLeast(1)
    val rm = s.annualReturn / 100.0 / 12.0

    val extraIncome = cx.extraIncome
    val extraExpense = cx.extraExpense
    val householdMonthlyCost = s.perCapitaMonthlyCost * s.householdSize

    // v3.3：达标时间和攒钱曲线都改用「逐月净额」这一支数组 —— 额外收支（含起始时间 / 持续时长）
    // 这才真正进了「几岁够上目标线」。数组备到攒钱曲线最多要画的 61 年，达标判定仍只到规划年龄。
    val savingsNet = savingsNetPerMonth(
        s, cx.monthlyAdd, cx.flows,
        maxOf(yearsPlanned, ACCUM_MAX_YEARS + 1) * 12,
        cx.poolIds, today
    )

    val monthsToTarget = monthsToReach(
        totalNow, rm, savingsNet, target,
        maxMonths = yearsPlanned * 12
    )

    // 积累曲线：到达标为止（最多 60 年），每年一个点；比的是那条固定的目标金额。
    // 曲线走的就是 monthsToReach 那条逐月循环（同一个 savingsNet、同一个 rm），
    // 所以「第 N 年画在多高」和「第几个月摸线」是同一笔钱滚出来的，不会各算各的。
    val accumulation = mutableListOf(AccumPoint(s.currentAge, 0, totalNow))
    if (target > 0 && totalNow < target) {
        val horizon = min(ACCUM_MAX_YEARS, yearsPlanned)
        val limit = monthsToTarget?.let { min(ACCUM_MAX_YEARS, ceil(it / 12.0).toInt() + 1) } ?: horizon
        var v = totalNow
        for (t in 1..limit) {
            for (i in 0 until 12) {
                val m = (t - 1) * 12 + i
                v = v * (1.0 + rm) + savingsNet[m]
            }
            accumulation.add(AccumPoint(s.currentAge + t, t, v))
            if (v >= target) break
        }
    }

    val lieFlatAge = s.lieFlatAge
        .coerceAtLeast(s.currentAge)
        .coerceAtMost((s.planUntilAge - 1).coerceAtLeast(s.currentAge))

    val atToday = check(cx, s.currentAge)
    // 推荐岁数与「计划岁数」的体检都要卡目标线，改躺平金额时首页四处数字会一起动
    val rec = recommendLieFlat(cx)
    val atPlanAge = check(cx, lieFlatAge)
    val requiredExtra = if (atPlanAge.ok) null else requiredExtraMonthlyAddFor(cx, lieFlatAge)
    // 对照：完全不管目标线、只看够不够花的最早一年（v1.x 的老判据），首页用它说清是哪一条卡住的
    val cashOnly = earliestAge(cx, ignoreTarget = true)?.let { check(cx, it, withSeries = false) }

    // 首页支取与走势的口径：从「目标线 + 现金流」都过关的那一年算；
    // 那一年都推不出来（多半是目标线够不着）就退回今天，曲线仍然画的是「今天硬要躺」的结果。
    val drawFrom = if (rec != null) DrawFrom.BOTH_OK else DrawFrom.TODAY
    val drawBase = rec ?: atToday
    val drawFromAge = drawBase.startAge

    // 保守情景：收益少 1 个百分点，其余输入不变，看判据会退到哪一年
    val stress = run {
        val lower = (s.annualReturn - 1.0).coerceAtLeast(0.0)
        if (lower >= s.annualReturn) null
        else {
            val scx = ctxOf(data.copy(settings = s.copy(annualReturn = lower)), today)
            val sRec = recommendLieFlat(scx)
            val sBase = sRec ?: check(scx, s.currentAge, withSeries = false)
            StressView(
                annualReturn = lower,
                atToday = check(scx, s.currentAge, withSeries = false),
                recommendedAge = sRec?.startAge,
                monthlyDraw = sBase.monthlyFirst,
                depleteAge = sBase.depleteAge
            )
        }
    }

    return Plan(
        totalNow = totalNow,
        maturityTotal = maturityTotal,
        target = target,
        targetSource = targetSource,
        progress = progress,
        gapToTarget = (target - totalNow).coerceAtLeast(0.0),
        emergency = emergency,
        kidReserves = kidReserves,
        kidTotal = kidTotal,
        drawable = drawable,
        yearsPlanned = yearsPlanned,
        monthlyDraw = drawBase.monthlyFirst,
        extraIncome = extraIncome,
        extraExpense = extraExpense,
        safeMonthly = drawBase.monthlyUsable,
        householdMonthlyCost = householdMonthlyCost,
        series = lifetimeSeries(cx, drawFromAge, drawBase),
        depleteAge = drawBase.depleteAge,
        monthlyAddTotal = cx.monthlyAdd,
        monthsToTarget = monthsToTarget,
        accumulation = accumulation,
        yearlyAddTotal = cx.monthlyAdd * 12,
        lieFlatAge = lieFlatAge,
        atToday = atToday,
        atPlanAge = atPlanAge,
        recommended = rec,
        cashOnly = cashOnly,
        drawFrom = drawFrom,
        drawFromAge = drawFromAge,
        drawBase = drawBase,
        drawMonths = (s.planUntilAge - drawFromAge).coerceAtLeast(1) * 12,
        requiredExtraMonthlyAdd = requiredExtra,
        reserveShortfall = cx.reserveShortfall,
        stress = stress
    )
}

/**
 * 「如果 startAge 岁开始躺平」会怎样：
 * 之前是攒钱阶段 —— 不支取，每月自动新增照常滚入，孩子的教育金照常在预留池里扣；
 * 到那年起不上班，本金每月取出 [sustainableMonthlyDraw] 解出来的那笔生活费，一直取到 planUntilAge；
 * 额外收支（按各自周期折成那年年额）、教育金超支、应急金补足都直接走本金，取完不剩也不透支。
 *
 * monthlyAddOverride 用于反解「还要再多存多少」，平时传 null。
 * extraYearly 是每年一次性多存（年终奖式），只加在攒钱阶段。
 *
 * v2.0 起 ok 里多了一条判据：那年手上的钱必须够上躺平目标线（v2.2 起是配置里那个**固定金额**），
 * 只看够不够花用 costOk。
 */
fun checkLieFlatAt(
    data: AppData,
    startAge: Int,
    monthlyAddOverride: Double? = null,
    extraYearly: Double = 0.0,
    today: LocalDate = LocalDate.now()
): LieFlatCheck = check(ctxOf(data, today), startAge, monthlyAddOverride, extraYearly)

/** 一次算好、反复要用的一组基础量（推荐岁数要逐年试几十次，别每次重算资产合计） */
private class Ctx(
    val s: Settings,
    val monthlyAdd: Double,
    val extraIncome: Double,
    val extraExpense: Double,
    /** 全部额外收支（含起止年龄），逐年推演时按那一年的年龄筛 */
    val flows: List<CashFlowItem>,
    /** 挂池真实滚扣中的支出 id（v4.4 去重）+ 账本的「今天」基准 */
    val poolIds: Set<String> = emptySet(),
    val today: LocalDate? = null,
    val emergency: Double,
    val kidTotal: Double,
    val drawable: Double,
    /** 躺平目标金额（现价，未上通胀）；<= 0 = 没设目标 */
    val target: Double,
    /** 应急金 + 教育金比手上全部资产还多出来的那部分（> 0 说明预留已经被压缩过） */
    val reserveShortfall: Double
)

/** 躺平目标金额：自定义金额优先，其次所选城市的预设，都没填则 0（等于不设目标线） */
private fun targetAmountOf(s: Settings): Double =
    if (s.customTarget > 0) s.customTarget
    else s.cityTargets.firstOrNull { it.name == s.city }?.amount ?: 0.0

/** 目标金额的出处说明，首页和引导页都显示它，让用户知道是哪个来源在起作用 */
private fun targetSourceOf(s: Settings): String = when {
    s.customTarget > 0 -> "自定义金额"
    // 城市预设被删掉之后不能再假装「城市预设 · 某城」，那会让人以为硬判据还在生效
    s.cityTargets.any { it.name == s.city } -> "城市预设 · ${s.city}"
    else -> "未设目标（${s.city} 没有预设金额）"
}

/** 今天要从可支取池里刨出去的孩子预留（教育金 + 压岁钱 + 零花钱），口径同 KidReserve.total */
private fun kidTotalNow(s: Settings): Double {
    val annual = s.educationAnnual + s.luckyMoneyAnnual + s.pocketMoneyMonthly * 12
    return s.children.sumOf { c -> annual * (s.kidFundUntilAge - c.age).coerceAtLeast(0) }
}

private fun ctxOf(data: AppData, today: LocalDate): Ctx {
    val s = data.settings
    val totalNow = data.totalCnyDeducted(today)
    val emergencyWant = emergencyOf(s)
    val kidWant = kidTotalNow(s)
    // 预留不能超过手上真有的钱：先保应急金，再保教育金，剩下的才是可支取本金。
    // 以前直接把「要留的」当成「已经留了的」，资产不够时三池相加会凭空多出几十万，
    // 于是只有 1 万块的人也可能被判成「够上 200 万目标线」。
    val emergency = min(emergencyWant, totalNow).coerceAtLeast(0.0)
    val kidTotal = min(kidWant, (totalNow - emergency).coerceAtLeast(0.0))
    return Ctx(
        s = s,
        monthlyAdd = data.entries.sumOf { it.monthlyAddCny(s) },
        // v3.0：按周期折成「每个月的运行率」，仍然只算当前年龄真的在发生的那些笔。
        // 一次性收付没有运行率（monthlyRunRate = 0），它只在 onceAge 那一年整笔进出本金，
        // 由 project() 按年额算，绝不摊成月供永续扣。
        // v3.3：判定从「按年龄」收紧成「按**本月**」——半年后才开始的房贷，这个月的额外支出里不该有它。
        // 没启用月窗口时 activeAtMonth(0, 当前年龄) 与 activeAt(当前年龄) 完全等价（一次性两边都是 0），旧数字不变。
        extraIncome = data.cashFlows.filter { it.isIncome && it.activeAtMonth(0, s.currentAge) }.sumOf { it.monthlyRunRate },
        extraExpense = data.cashFlows.filter { !it.isIncome && it.activeAtMonth(0, s.currentAge) }.sumOf { it.monthlyRunRate },
        flows = data.cashFlows,
        poolIds = data.poolDeductedFlowIds(),
        today = today,
        emergency = emergency,
        kidTotal = kidTotal,
        drawable = (totalNow - emergency - kidTotal).coerceAtLeast(0.0),
        target = targetAmountOf(s),
        reserveShortfall = (emergencyWant + kidWant - totalNow).coerceAtLeast(0.0)
    )
}

private fun check(
    cx: Ctx,
    startAge: Int,
    monthlyAddOverride: Double? = null,
    extraYearly: Double = 0.0,
    withSeries: Boolean = true
): LieFlatCheck {
    val s = cx.s
    val age = maxOf(startAge, s.currentAge)
    val o = age - s.currentAge
    val years = (s.planUntilAge - age).coerceAtLeast(1)

    // 年化收益只在 sustainableMonthlyDraw 里用到（它自己按配置的 gr 折算），这里只留通胀基准
    val gi = s.inflation / 100.0
    val monthlyAdd = monthlyAddOverride ?: cx.monthlyAdd
    // 额外收支（房租、赡养、房贷…）上班期间同样在发生，所以攒钱阶段也要算进去；
    // 但只在它自己的起止年龄内算，退休金不会 40 岁就到账，房贷也不会还一辈子。
    // v3.0：金额按各自周期折成那一年的年额再摊回月均（一次性只在发生那年有数），只作说明用 ——
    // 这些钱在下面已经按年额走过本金账了，不能再加到「可花」上。
    val netExtraAtStart = netFlowYear(cx.flows, s.currentAge, age - s.currentAge, cx.poolIds, cx.today) / 12.0

    // 攒钱阶段：把同样的三池模型往前推到 startAge，那年手上到底有多少钱就是多少
    val pre = if (o > 0) project(
        s = s, startAge = s.currentAge, yearsFromToday = 0,
        free0 = cx.drawable, kid0 = cx.kidTotal, emergency = cx.emergency,
        monthlyDraw = 0.0, flows = cx.flows, years = o,
        yearlyAdd = monthlyAdd * 12 + extraYearly, withSeries = false,
        poolIds = cx.poolIds, poolToday = cx.today
    ) else null

    val freeAtStart = (pre?.freeEnd ?: cx.drawable).coerceAtLeast(0.0)
    val kidAtStart = (pre?.kidEnd ?: cx.kidTotal).coerceAtLeast(0.0)
    val emergencyAtStart = pre?.emergencyEnd ?: cx.emergency
    // v3.0：支取额由下面这段推演自己解，取「一路取到规划年龄也不会提前见底」里最大的那一档，
    // 所以首页报的「每月可支取」和 costOk 判的是同一个数，不会再出现「按 A 取会见底、却拿 A 当可花」。
    val monthlyFirst = sustainableMonthlyDraw(
        s = s, startAge = age, yearsFromToday = o,
        free0 = freeAtStart, kid0 = kidAtStart, emergency = emergencyAtStart,
        flows = cx.flows, years = years, emergencyTarget0 = cx.emergency,
        poolIds = cx.poolIds, poolToday = cx.today
    )

    val infl = (1.0 + gi).pow(o)
    val costAt = s.perCapitaMonthlyCost * s.householdSize * infl
    val assets = freeAtStart + kidAtStart + emergencyAtStart

    // 目标线是固定金额：写「县城 200 万」就一直是 200 万，不随通胀上浮（v2.2）。
    // 通胀体现在开销、支取额和现金流上 —— 越往后躺，同样的日子越贵，那一关自然会更难过。
    val targetLine = cx.target
    // 留 0.1% 的余量当容差，免得刚好卡在目标线上的那一年因为浮点误差反复横跳
    val targetMet = targetLine <= 0.0 || assets >= targetLine - (targetLine * 0.001 + 1.0)

    val proj = project(
        s = s,
        startAge = age,
        yearsFromToday = o,
        free0 = freeAtStart,
        kid0 = kidAtStart,
        emergency = emergencyAtStart,
        monthlyDraw = monthlyFirst,
        flows = cx.flows,
        years = years,
        withSeries = withSeries,
        emergencyTarget0 = cx.emergency,
        poolIds = cx.poolIds, poolToday = cx.today
    )
    return LieFlatCheck(
        startAge = age, yearsFromNow = o, assets = assets,
        emergency = emergencyAtStart, kidReserve = kidAtStart, drawable = freeAtStart,
        monthlyFirst = monthlyFirst, netExtraFirst = netExtraAtStart * infl, costAt = costAt,
        depleteAge = proj.depleteAge, series = proj.series,
        targetLine = targetLine, targetMet = targetMet, minSurplus = proj.minSurplus
    )
}

/**
 * 按当前资产、每月新增和开销，最早几岁可以开始躺平（首月够花、且不会提前见底）。
 * 从当前年龄逐年往后试；到 planUntilAge 前一年还不满足则 null。
 */
fun recommendLieFlat(data: AppData, today: LocalDate = LocalDate.now()): LieFlatCheck? =
    recommendLieFlat(ctxOf(data, today))

private fun recommendLieFlat(cx: Ctx): LieFlatCheck? {
    val age = earliestAge(cx) ?: return null
    return check(cx, age)
}

/**
 * 只找岁数、不做逐年明细，供策略表反复调用。
 * extraMonthly / extraYearly 是「在现有每月自动新增之外再多攒」的量，只加在攒钱阶段。
 * ignoreTarget = true 时回到 v1.x 的老判据（只看够不够花、不管躺平目标线），用来做对照说明。
 */
private fun earliestAge(
    cx: Ctx,
    extraMonthly: Double = 0.0,
    extraYearly: Double = 0.0,
    ignoreTarget: Boolean = false
): Int? {
    val add = cx.monthlyAdd + extraMonthly
    var age = cx.s.currentAge
    while (age <= cx.s.planUntilAge - 1) {
        val c = check(cx, age, add, extraYearly, withSeries = false)
        if (if (ignoreTarget) c.costOk else c.ok) return age
        age++
    }
    return null
}

/**
 * 首页那条走势曲线：先画攒钱段（currentAge → startAge，不支取，每月自动新增照常滚入），
 * 再接上支取段（startAge → planUntilAge，逐年取到花完）。
 * 攒钱段的算法和 check() 内部往前推的那一段完全一样，所以两段在 startAge 那一年能接上。
 * startAge 就是今天时没有攒钱段，直接返回支取段（等价于 v1.x 的老曲线）。
 */
private fun lifetimeSeries(cx: Ctx, startAge: Int, draw: LieFlatCheck): List<YearPoint> {
    val o = startAge - cx.s.currentAge
    if (o <= 0) return draw.series
    val pre = project(
        s = cx.s, startAge = cx.s.currentAge, yearsFromToday = 0,
        free0 = cx.drawable, kid0 = cx.kidTotal, emergency = cx.emergency,
        monthlyDraw = 0.0, flows = cx.flows, years = o,
        yearlyAdd = cx.monthlyAdd * 12, withSeries = true,
        poolIds = cx.poolIds, poolToday = cx.today
    )
    // 攒钱段最后一年和支取段第一年是同一个点，留后者
    return pre.series.dropLast(1) + draw.series
}

/** 如果从现在起每月再多攒 extraMonthly 元（或每年多攒 extraYearly 元），最早几岁能躺 */
fun earliestLieFlatAge(
    data: AppData,
    extraMonthly: Double = 0.0,
    extraYearly: Double = 0.0,
    today: LocalDate = LocalDate.now()
): Int? = earliestAge(ctxOf(data, today), extraMonthly, extraYearly)

/**
 * 想在 age 岁躺平，每月还得在现有基础上再多存多少（元/月，二分出来的近似值）。
 * 已经够花、或者今年就躺（多存已来不及）则返回 null。
 */
fun requiredExtraMonthlyAddFor(data: AppData, age: Int, today: LocalDate = LocalDate.now()): Double? =
    requiredExtraMonthlyAddFor(ctxOf(data, today), age)

private fun requiredExtraMonthlyAddFor(cx: Ctx, age: Int): Double? {
    if (age <= cx.s.currentAge) return null
    if (check(cx, age, cx.monthlyAdd, withSeries = false).ok) return null
    return solve { extra -> check(cx, age, cx.monthlyAdd + extra, withSeries = false).ok }
}

/** 同上，但按「每年一次性多存一笔」（年终奖、分红、卖资产）反解 */
fun requiredExtraYearlyAddFor(data: AppData, age: Int, today: LocalDate = LocalDate.now()): Double? =
    requiredExtraYearlyAddFor(ctxOf(data, today), age)

private fun requiredExtraYearlyAddFor(cx: Ctx, age: Int): Double? {
    if (age <= cx.s.currentAge) return null
    if (check(cx, age, extraYearly = 0.0, withSeries = false).ok) return null
    return solve { extra -> check(cx, age, extraYearly = extra, withSeries = false).ok }
}

/**
 * 判据随增量单调变好：调用方已经确认「不加钱不行」，所以 lo 从 0（不可行）起步，
 * 倍增找到第一个可行的 hi，再二分 30 次收到约 0.002 元精度。
 * 老写法把 lo 硬设成 hi/2，真实答案小于 1000 时会返回 500 这种假数字。
 */
private fun solve(feasible: (Double) -> Boolean): Double? {
    var lo = 0.0
    var hi = 1000.0
    var guard = 0
    while (!feasible(hi)) {
        if (hi > 2_000_000.0 || ++guard > 40) return null
        lo = hi
        hi *= 2.0
    }
    repeat(30) {
        val mid = (lo + hi) / 2.0
        if (feasible(mid)) hi = mid else lo = mid
    }
    return hi
}

/** 一个目标躺平岁数对应的「还要多攒多少」 */
data class StrategyRow(
    val targetAge: Int,
    val yearsToGo: Int,
    val monthlyExtra: Double?,
    val yearlyExtra: Double?,
    /**
     * 按现在的节奏（不加钱）这个岁数就能躺 —— 用来把「不用补」和「补也够不着」区分开，
     * 否则两列都是 null，界面上只能显示同一个「—」。
     */
    val alreadyEnough: Boolean
) {
    /** 攒不够 / 今年来不及 → 没有可行方案 */
    val feasible get() = monthlyExtra != null || yearlyExtra != null
}

/** 每月固定多攒这么多，最早能躺的岁数（null = 多攒这些也试不出来） */
data class SpeedRow(val monthlyExtra: Double, val age: Int?)

/** 躺平攒钱策略总表 */
data class LieFlatStrategy(
    val currentAge: Int,
    val planAge: Int,
    /** 一分不加时最早能躺的岁数 */
    val baseAge: Int?,
    val rows: List<StrategyRow>,
    val speeds: List<SpeedRow>
)

/**
 * 「要多攒多少钱才躺得平」：
 * 目标岁数取「配置里的计划岁数」+「比推算结果再早 1/3/5 年」，每个都给每月、每年两种补法；
 * 另外反向给一张「每月固定多攒 500/1000/2000/5000，能提前到几岁」的表。
 */
fun lieFlatStrategy(data: AppData, today: LocalDate = LocalDate.now()): LieFlatStrategy {
    val cx = ctxOf(data, today)
    val s = cx.s
    val base = earliestAge(cx)
    val targets = buildList {
        if (s.lieFlatAge > s.currentAge && s.lieFlatAge < s.planUntilAge) add(s.lieFlatAge)
        base?.let { b ->
            intArrayOf(1, 3, 5).forEach { k ->
                val t = b - k
                if (t > s.currentAge && t < s.planUntilAge) add(t)
            }
        }
    }.distinct().sorted()
    return LieFlatStrategy(
        currentAge = s.currentAge,
        planAge = s.lieFlatAge,
        baseAge = base,
        rows = targets.map { t ->
            StrategyRow(
                targetAge = t,
                yearsToGo = t - s.currentAge,
                monthlyExtra = requiredExtraMonthlyAddFor(cx, t),
                yearlyExtra = requiredExtraYearlyAddFor(cx, t),
                alreadyEnough = check(cx, t, withSeries = false).ok
            )
        },
        speeds = listOf(500.0, 1000.0, 2000.0, 5000.0).map { e ->
            SpeedRow(e, earliestAge(cx, extraMonthly = e))
        }
    )
}

/** 每个分类的合计（人民币），按插入顺序。口径与总额一致：参与累加的条目走展示用当前值 */
fun categoryTotals(data: AppData, today: LocalDate = LocalDate.now()): List<Pair<String, Double>> =
    data.categories.map { cat ->
        cat.label to data.entries.filter { it.categoryId == cat.id }
            .sumOf { it.currentValueCnyDeducted(data, today, today) }
    }


