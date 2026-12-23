package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.AssetLot
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.FundSource
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.Repo
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.setEntry
import kotlin.math.abs

/**
 * 清仓与买入资金来源（v2.3）。
 *
 * 现实里买股票 / 理财不是凭空多出一笔钱：要么从活期里划过去（总资产不变，只是换了个口袋），
 * 要么是这个月工资新投入的（总资产变多）。卖掉了也不是钱凭空消失，而是回到活期里。
 * 所以这里只做「口袋之间搬钱」，全部是纯函数，可单测。
 */

/** 清仓回款和买入扣款都走这条 0 利息活期记录 */
const val CASH_ACCOUNT_NAME = "活期存款（0 利息）"

/** 资金来源的中文说法，列表和弹窗共用 */
fun FundSource.label(): String = when (this) {
    FundSource.NEW_MONEY -> "其他新增"
    FundSource.CASH -> "0 利息活期"
    FundSource.SALARY -> "薪资所得"
}

fun FundSource.hint(): String = when (this) {
    FundSource.NEW_MONEY -> "外部新投入的钱，直接从总资产里加上去，不动其他记录"
    FundSource.CASH -> "从「$CASH_ACCOUNT_NAME」里划走买入成本，总资产不变（只是换了个口袋）"
    FundSource.SALARY -> "这个月工资 / 奖金新投入的，总资产变多，不从活期扣钱"
}

/**
 * 能不能清仓（v4.2 扩围）：股票照旧；**所有理财产品**（银行储蓄、支付宝理财、养老金、公积金、
 * 自定义类目）都能按当前本息赎回 —— 工单要求「每个理财产品增加加仓和清仓」。
 * 唯一例外是「0 利息活期」账户自己：清仓回款本来就进它，自己清给自己没有意义。
 */
fun AssetEntry.canLiquidate(): Boolean =
    categoryId == Builtins.STOCK || name != CASH_ACCOUNT_NAME

/**
 * 清仓能拿回多少人民币：股票按 股数 × 现价，理财按本金。
 * 股票没查到现价时返回 0（不能退回去按买入成本清仓 —— 那是把「买入价」当成了「卖出价」）。
 * v4.2 起界面对理财走带 today 的 [liquidationCny] 重载（按当前本息）；这一式保留给旧调用点与回归测试。
 */
fun AssetEntry.liquidationCny(s: Settings): Double =
    if (categoryId == Builtins.STOCK && (shares <= 0.0 || pricePerShare <= 0.0)) 0.0 else valueCny(s)

/**
 * 清仓能拿回多少人民币（v4.2，带今天）：股票与老口径一致；
 * **理财 / 储蓄按「当前本金 + 已计提收益」赎回**（[currentValueCny]），不再只退本金 ——
 * 卡片上显示的是含息余额，清仓却只退本金的话，利息就凭空消失了。
 */
fun AssetEntry.liquidationCny(s: Settings, today: java.time.LocalDate): Double =
    if (categoryId == Builtins.STOCK) liquidationCny(s) else currentValueCny(s, today)

// ===== v3.4：自定义清仓单价 =====

/**
 * 清仓单价的离谱上限（**条目自己的币种** / 股）。
 * 真实行情里最贵的股票（伯克希尔 A 类）也就几十万美元一股，10 亿这个数只会是填错：
 * 多半是把「总成交额」当成「每股价」填了。超过它就拦下来问一句，不拦着用户按正常价成交。
 */
const val LIQUIDATION_PRICE_MAX = 1_000_000_000.0

/** 单价偏离现价超过这个百分数时，弹窗给一句醒目提示（只是提示，不影响能不能确认清仓） */
const val LIQUIDATION_DEVIATION_WARN_PCT = 20.0

/**
 * 这条持仓的清仓单价能不能自己填（v3.4）。
 * 只有股票有「每股」这个概念；支付宝理财是按本金赎回的，给它编一个单价反而是在造假数字。
 */
fun AssetEntry.hasCustomLiquidationPrice(): Boolean = categoryId == Builtins.STOCK

/**
 * 按**用户填的成交单价**（条目原币种 / 股）清仓能拿回多少人民币。
 *
 * 和 [liquidationCny] 的差别只有一个：价由用户填，不再取快照现价。
 * 现实中成交价常常和那一瞬间的现价不一样（盘中在动、非交易时段拿回来的是昨收、港美股还隔着时区），
 * 所以「按现价清仓」只是默认值，不是事实。
 *
 * 换汇沿用 [AssetEntry.valueCny] 那条口径（原币金额 × 配置汇率），落账再按活期自己的币种折回去，
 * 不会再犯 v2.9 那个「把人民币数直接加进美元活期」的错。
 * 理财条目不看 price，一律回落到 [liquidationCny]（按本金）。
 * 股数 / 单价非法（≤0、NaN、∞、极端大数）或折出来不是有限正数，一律返回 0 = 不许清仓，
 * **绝不回退成按买入成本清仓**。
 */
fun AssetEntry.liquidationCnyAt(price: Double?, s: Settings): Double {
    if (!hasCustomLiquidationPrice()) return liquidationCny(s)
    if (price == null || !price.isFinite() || price <= 0.0 || price > LIQUIDATION_PRICE_MAX) return 0.0
    if (shares <= 0.0 || !shares.isFinite()) return 0.0
    val cny = shares * price * fxOf(currency, s)
    return if (cny.isFinite() && cny > 0.0) cny else 0.0
}

/** v4.2：理财按当前本息赎回（带今天）；股票与 [liquidationCnyAt] 完全一致 */
fun AssetEntry.liquidationCnyAt(price: Double?, s: Settings, today: java.time.LocalDate): Double =
    if (hasCustomLiquidationPrice()) liquidationCnyAt(price, s) else liquidationCny(s, today)

/** 按指定单价清仓的盈亏金额（人民币，正 = 赚到）；没填买入成本时按 0 成本算，界面自己判要不要显示 */
fun AssetEntry.liquidationPnlCnyAt(price: Double?, s: Settings): Double =
    liquidationCnyAt(price, s) - costCny(s)

/** v4.2：理财按当前本息算已实现盈亏（收益部分也是赚到的钱） */
fun AssetEntry.liquidationPnlCnyAt(price: Double?, s: Settings, today: java.time.LocalDate): Double =
    liquidationCnyAt(price, s, today) - costCny(s)

/** 按指定单价清仓的盈亏百分数（相对买入总成本）。没成本 / 没回款做分子则 null，界面显示「—」 */
fun AssetEntry.liquidationPnlPctAt(price: Double?, s: Settings): Double? {
    val cost = costCny(s)
    if (cost <= 0.0 || !cost.isFinite() || liquidationCnyAt(price, s) <= 0.0) return null
    return (liquidationCnyAt(price, s) - cost) / cost * 100.0
}

/** v4.2：同 [liquidationPnlPctAt]，理财按当前本息 */
fun AssetEntry.liquidationPnlPctAt(price: Double?, s: Settings, today: java.time.LocalDate): Double? {
    val cost = costCny(s)
    val proceeds = liquidationCnyAt(price, s, today)
    if (cost <= 0.0 || !cost.isFinite() || proceeds <= 0.0) return null
    return (proceeds - cost) / cost * 100.0
}

/**
 * 成交单价相对参考价的偏离百分数（正 = 高于现价）。
 * 单价非法或**没有现价**时返回 null —— 没有参照物就别硬报一个百分比，那时连「偏离」都谈不上。
 */
fun liquidationDeviationPct(price: Double?, ref: Double?): Double? {
    if (price == null || !price.isFinite() || price <= 0.0) return null
    if (ref == null || !ref.isFinite() || ref <= 0.0) return null
    // 先乘 100 再除：写成 (price − ref) / ref × 100 时，正好 ±20% 这一档会浮出
    // 20.000000000000004，把「等于阈值不算超」这条判边判反。
    return (price - ref) * 100.0 / ref
}

/**
 * 偏离要不要提示。**严格大于** ±20 才提示：正好差 20% 算「没超过」（行情软件也是这样判边的）。
 * 没有现价可比时返回 false —— 弹窗这时已经另有一句话让用户必须填成交价。
 */
fun liquidationDeviationWarn(price: Double?, ref: Double?): Boolean {
    val d = liquidationDeviationPct(price, ref) ?: return false
    return abs(d) > LIQUIDATION_DEVIATION_WARN_PCT
}

/**
 * 按这个单价清仓行不行：行则 null，不行给一句中文原因（弹窗直接显示，同时把确认按钮置灰）。
 *
 * 判的顺序就是弹窗里要解释的顺序：先看这条记录能不能清 → 股票有没有股数 → 单价填没填、
 * 是不是数字、正不正、离不离谱 → 最后看折出来的人民币回款是不是一个正常的正数
 * （外币条目在汇率填 0 时也会走到最后这一条，那是没法折算，不是算错）。
 */
fun AssetEntry.liquidationPriceProblem(price: Double?, s: Settings): String? = when {
    !canLiquidate() -> "「$CASH_ACCOUNT_NAME」是清仓回款的口袋，自己不能清给自己；其他理财产品都能按当前本息赎回"
    !hasCustomLiquidationPrice() -> null
    shares <= 0.0 || !shares.isFinite() -> "这笔股票还没有股数（或股数为 0），算不出能卖多少股，先进「编辑」补上股数"
    price == null -> "清仓单价还没填 —— 按你实际成交的那个价，填每股多少钱"
    !price.isFinite() -> "清仓单价不是正常数字（NaN / 无穷大），填每股实际成交价"
    price <= 0.0 -> if (price < 0.0) "清仓单价不能是负数，卖出只会收回钱，不会倒贴"
    else "清仓单价要大于 0 —— 按 0 元卖出等于把这笔持仓直接抹掉"
    price > LIQUIDATION_PRICE_MAX ->
        "清仓单价大得离谱（每股超过 10 亿），多半是把「总成交额」当成「每股价」填了"
    liquidationCnyAt(price, s) <= 0.0 -> "按这个单价折不出人民币金额，检查单价币种（外币持仓要在配置里填对应汇率）"
    else -> null
}

/**
 * 弹窗里「清仓单价」那一栏的解析结果（v3.4）。
 * 全部判断都留在这层纯函数里，Compose 只负责显示：[price] 是能用的单价（null = 现在还用不了），
 * [reason] 是用不了的中文原因，[unparsable] 区分「填了但不是个正常数字」和「压根没填」。
 */
data class LiquidationPriceInput(
    val price: Double?,
    val reason: String?,
    val unparsable: Boolean
) {
    /** 按钮能不能按 */
    val usable get() = price != null && reason == null
}

/**
 * 把输入框文本连同持仓、配置一起判一遍（v3.4）。
 * 空 / 非数字 / NaN / ∞ / 0 / 负数 / 每股超过 10 亿 / 折不出人民币，都会带上对应的中文原因返回。
 */
fun AssetEntry.parseLiquidationPrice(raw: String, s: Settings): LiquidationPriceInput {
    val t = raw.trim()
    if (t.isEmpty())
        return LiquidationPriceInput(null, "先填清仓单价：按实际成交价填每股多少钱", unparsable = false)
    val v = t.toDoubleOrNull()
        ?: return LiquidationPriceInput(null, "清仓单价要填数字（每股多少钱，用这条记录自己的币种）", unparsable = true)
    if (!v.isFinite())
        return LiquidationPriceInput(null, "清仓单价不是正常数字（NaN / 无穷大），填每股实际成交价", unparsable = true)
    val problem = liquidationPriceProblem(v, s) ?: return LiquidationPriceInput(v, null, unparsable = false)
    return LiquidationPriceInput(null, problem, unparsable = false)
}

fun AppData.cashAccount(): AssetEntry? =
    entries.firstOrNull { it.categoryId == Builtins.BANK && it.name == CASH_ACCOUNT_NAME }

private fun fxOf(c: Currency, s: Settings): Double = when (c) {
    Currency.USD -> s.usdToCny
    Currency.HKD -> s.hkdToCny
    Currency.CNY -> 1.0
}

/**
 * 活期里现在有多少钱，**折成人民币**（v2.9）。
 * 这条账户默认用人民币记，但「银行储蓄」的编辑弹窗里有币种选择，用户完全可能把它改成美元 / 港元。
 * 老写法直接取 `amount`，于是同一个口袋在三个地方是三种单位：
 * 总资产按 `valueCny` 折了汇率，活期余额按原币数字报，清仓回款又把人民币数加进美元余额里 ——
 * 实测一笔 22.4 万人民币的清仓款打进「1 万美元」的活期，总资产从 29.4 万变成 163.8 万（×5.6）。
 */
fun AppData.cashBalanceCny(s: Settings): Double = cashAccount()?.valueCny(s) ?: 0.0

/** 把一笔人民币金额换算成这条账户自己记账的币种数额（汇率填 0 时按原样入账，不炸） */
private fun AssetEntry.cnyToOwn(amountCny: Double, s: Settings): Double {
    val fx = fxOf(currency, s)
    return if (fx > 0.0) amountCny / fx else amountCny
}

private fun cashEntry(amount: Double): AssetEntry = AssetEntry(
    categoryId = Builtins.BANK,
    name = CASH_ACCOUNT_NAME,
    currency = Currency.CNY,
    amount = amount,
    annualRate = 0.0,
    years = 0.0,
    interestMode = InterestMode.NONE,
    note = "清仓回款进这里，买股票 / 理财选「0 利息活期」也从这里扣；不计息"
)

/**
 * 把回款并进活期账户；还没有这条账户就新建一条。
 * 传进来的是人民币，落账要换成这条账户自己记的币种数额（v2.9）——
 * 直接加人民币的话，美元账户的余额就变成「美元数字 + 人民币数字」，总资产被凭空放大。
 */
private fun AppData.putIntoCash(amountCny: Double, s: Settings): AppData {
    val cash = cashAccount()
    return if (cash == null) copy(entries = entries + cashEntry(amountCny))
    else copy(entries = entries.map {
        if (it.id == cash.id)
            it.copy(amount = it.amount + it.cnyToOwn(amountCny, s), interestMode = InterestMode.NONE)
        else it
    })
}

data class Liquidation(
    val entry: AssetEntry,
    /** 卖出拿回的人民币 */
    val proceedsCny: Double,
    /** 当初的买入成本（人民币），用来算这笔已实现盈亏 */
    val costCny: Double,
    /**
     * 这次实际用的成交单价（条目原币种 / 股，v3.4）。
     * null = 这条记录不按单价算（理财按本金赎回）。只给界面回话用，不落盘 —— 持仓记录本身就删掉了。
     */
    val priceUsed: Double? = null
) {
    val pnlCny get() = proceedsCny - costCny
}

/**
 * 清仓：删掉这条持仓，把钱折人民币并进 0 利息活期。
 * 不能清仓 / 找不到 / 现价为 0 时返回 null（现价没查到就不许清，免得把持仓清成 0 元）。
 *
 * v3.4 起它等价于「成交价 = 快照现价」那一档，实际按用户填的价走的是 [withLiquidationAt]。
 * v4.2 起理财 / 储蓄按**当前本息**（[currentValueCny]）赎回，不再只退本金；
 * 股票与没参与累加的条目一个数字都不变。today 由调用方注入（默认当天）。
 */
fun AppData.withLiquidation(id: String, s: Settings, today: java.time.LocalDate = java.time.LocalDate.now()): Pair<AppData, Liquidation>? {
    val e = entries.firstOrNull { it.id == id } ?: return null
    if (!e.canLiquidate()) return null
    val proceeds = liquidationCnyFor(e, s, today)
    if (proceeds <= 0.0) return null
    return finishLiquidation(e, proceeds, s, priceUsed = if (e.hasCustomLiquidationPrice()) e.pricePerShare else null)
}

/**
 * 这条持仓现在清掉能拿回多少人民币（v4.4，带账本上下文）：
 * 股票与旧口径一致；理财 / 储蓄按**扣减后的当前本息**（真实花出去的钱不能再算回来）。
 * 没挂支出的池子与 v4.2 完全一致（走传入的 s，不另拿 data.settings）。
 */
fun AppData.liquidationCnyFor(e: AssetEntry, s: Settings, today: java.time.LocalDate): Double =
    if (e.gainsByMarketValue()) e.liquidationCny(s, today)
    else if (e.hasDeductionsOn(this, today, today)) e.currentValueCnyDeducted(this, today, today)
    else e.currentValueCny(s, today)

/**
 * 按**用户填的成交单价**清仓（v3.4）。单价用这条记录自己的币种（CNY / USD / HKD），
 * 折人民币、并进 0 利息活期的链路与 [withLiquidation] 完全相同。
 *
 * 任何一条不合法（不能清仓、没股数、单价 ≤0 / NaN / ∞ / 极端大数、折出来不是正数）都返回 null，
 * 什么都不改 —— 特别是**不会**退回去按买入成本清仓。
 * price 传 null 表示「没填」，股票条目直接拒绝；理财条目不看 price，v4.2 起按当前本息赎回。
 */
fun AppData.withLiquidationAt(id: String, price: Double?, s: Settings, today: java.time.LocalDate = java.time.LocalDate.now()): Pair<AppData, Liquidation>? {
    val e = entries.firstOrNull { it.id == id } ?: return null
    if (!e.canLiquidate()) return null
    if (e.liquidationPriceProblem(price, s) != null) return null
    val proceeds = if (e.hasCustomLiquidationPrice()) e.liquidationCnyAt(price, s) else liquidationCnyFor(e, s, today)
    if (proceeds <= 0.0 || !proceeds.isFinite()) return null
    return finishLiquidation(e, proceeds, s, priceUsed = if (e.hasCustomLiquidationPrice()) price else null)
}

private fun AppData.finishLiquidation(
    e: AssetEntry,
    proceeds: Double,
    s: Settings,
    priceUsed: Double?
): Pair<AppData, Liquidation> {
    val next = copy(entries = entries.filterNot { it.id == e.id }).putIntoCash(proceeds, s)
    return next to Liquidation(e, proceeds, e.costCny(s), priceUsed)
}

/** 买这笔要花多少人民币（股票按买入总成本，不是市值） */
fun AssetEntry.purchaseCostCny(s: Settings): Double = costCny(s)

/** 选「0 利息活期」时活期里还差多少（人民币）；<= 0 表示够付 */
fun AppData.purchaseShortfallCny(e: AssetEntry, s: Settings): Double =
    if (e.fundSource == FundSource.CASH) e.purchaseCostCny(s) - cashBalanceCny(s) else 0.0

/**
 * 新增一条股票 / 理财，并按资金来源搬钱：
 * 选活期就扣掉买入成本（钱不够返回 null，UI 会先拦住），薪资 / 其他新增不动别的记录。
 */
fun AppData.withPurchase(e: AssetEntry, s: Settings): AppData? {
    if (purchaseShortfallCny(e, s) > 0.0) return null
    val added = copy(entries = entries + e)
    if (e.fundSource != FundSource.CASH) return added
    val cost = e.purchaseCostCny(s)
    val cash = added.cashAccount() ?: return added
    return added.copy(entries = added.entries.map {
        if (it.id == cash.id) it.copy(amount = it.amount - it.cnyToOwn(cost, s)) else it
    })
}

/** 清仓落库；返回拿回的人民币，清不了返回 null */
fun Repo.liquidateEntry(id: String, s: Settings): Double? {
    val (next, liq) = data.withLiquidation(id, s) ?: return null
    data = next
    return liq.proceedsCny
}

/**
 * 按用户填的成交单价清仓落库（v3.4）。
 * 返回这次清仓的结果（回款人民币 + 实际用的单价，界面拿它回话）；不合法时返回 null，一条记录都不会改。
 */
fun Repo.liquidateEntryAt(id: String, price: Double?, s: Settings, today: java.time.LocalDate = java.time.LocalDate.now()): Liquidation? {
    val (next, liq) = data.withLiquidationAt(id, price, s, today) ?: return null
    data = next
    return liq
}

/** 按资金来源新增一条记录；活期不够付时返回 false，什么都不改 */
fun Repo.purchaseEntry(e: AssetEntry, s: Settings): Boolean {
    val next = data.withPurchase(e, s) ?: return false
    data = next
    return true
}

// ===== v4.2：加仓 =====

/**
 * 加仓输入合不合法（纯函数，弹窗直接显示返回的中文原因）：
 * · 理财 / 储蓄：金额必须是正的有限数；
 * · 股票：股数、每股购入价都必须是正的有限数（单价沿用清仓那个 10 亿上限，防把总额填成单价）；
 * · 起息 / 买入日期必须认得出来、且不晚于今天（可以补录过去的买入，不能预记未来的）。
 */
fun AssetEntry.topUpProblem(
    amount: Double,
    shares: Double,
    price: Double,
    date: String,
    today: java.time.LocalDate
): String? = when {
    gainsByMarketValue() && (shares <= 0.0 || !shares.isFinite()) ->
        "加仓股数要大于 0 —— 填这次实际买入的股数"
    gainsByMarketValue() && (price <= 0.0 || !price.isFinite()) ->
        "每股购入价要大于 0 —— 填这次实际成交的单价（${currencyLabel(currency)} / 股）"
    gainsByMarketValue() && price > LIQUIDATION_PRICE_MAX ->
        "每股购入价大得离谱（超过 10 亿），多半是把「总成交额」当成「每股价」填了"
    !gainsByMarketValue() && (amount <= 0.0 || !amount.isFinite()) ->
        "加仓金额要大于 0 —— 填这次实际存入的金额（${currencyLabel(currency)}）"
    parseStartDate(date) == null ->
        "起息日期没认出来，请用 2026-12-16 或 2026/12/16 这种写法"
    parseStartDate(date)!!.isAfter(today) ->
        "起息日期还在今天之后，这笔钱还没存进去，先改成实际日期"
    else -> null
}

/**
 * 把一笔加仓并进这条记录：金额（股票还有股数）加到总数上，同时留一条 [AssetLot] 凭据。
 * 之后 [accruedValueRaw] 会按这笔自己的起息日分段计息，不动原始本金的起算日。
 */
fun AssetEntry.withTopUpLot(lot: AssetLot): AssetEntry =
    if (gainsByMarketValue()) copy(
        shares = shares + lot.shares,
        amount = amount + lot.amount,
        lots = lots + lot
    ) else copy(amount = amount + lot.amount, lots = lots + lot)

/** 撤销一笔加仓（编辑弹窗里用）：总数减回去，凭据删掉；减穿了夹到 0，绝不出负本金 / 负股数 */
fun AssetEntry.withoutLot(lotId: String): AssetEntry {
    val lot = lots.firstOrNull { it.id == lotId } ?: return this
    val rest = lots.filterNot { it.id == lotId }
    return if (gainsByMarketValue()) copy(
        shares = (shares - lot.shares).coerceAtLeast(0.0),
        amount = (amount - lot.amount).coerceAtLeast(0.0),
        lots = rest
    ) else copy(amount = (amount - lot.amount).coerceAtLeast(0.0), lots = rest)
}

/** 选「0 利息活期」时活期里还差多少（人民币）；<= 0 表示够付 */
fun AppData.topUpShortfallCny(id: String, lot: AssetLot, source: FundSource, s: Settings): Double {
    if (source != FundSource.CASH) return 0.0
    val e = entries.firstOrNull { it.id == id } ?: return 0.0
    return lot.amount * fxOf(e.currency, s) - cashBalanceCny(s)
}

/** 一次加仓的结果：更新后的条目 + 凭据 + 从活期划走的人民币（其他来源为 0） */
data class TopUpResult(val entry: AssetEntry, val lot: AssetLot, val paidFromCashCny: Double)

/**
 * 加仓落库（纯函数版）：找不到条目 / 活期不够付 → null，什么都不改。
 * 资金来源与新增买入同一条口径：选活期就从活期扣这笔加仓金额（总资产不变），
 * 薪资 / 其他新增不动别的记录（总资产变多）。
 */
fun AppData.withTopUp(id: String, lot: AssetLot, source: FundSource, s: Settings): Pair<AppData, TopUpResult>? {
    val e = entries.firstOrNull { it.id == id } ?: return null
    if (lot.amount <= 0.0 || !lot.amount.isFinite()) return null
    if (topUpShortfallCny(id, lot, source, s) > 0.0) return null
    val updated = e.withTopUpLot(lot)
    var next = copy(entries = entries.map { if (it.id == id) updated else it })
    var paid = 0.0
    if (source == FundSource.CASH) {
        val costCny = lot.amount * fxOf(e.currency, s)
        val cash = next.cashAccount()
        if (cash != null) {
            paid = costCny
            next = next.copy(entries = next.entries.map {
                if (it.id == cash.id) it.copy(amount = it.amount - it.cnyToOwn(costCny, s)) else it
            })
        }
    }
    return next to TopUpResult(updated, lot, paid)
}

/** 加仓落库；活期不够付 / 条目不存在时返回 null，一条记录都不会改 */
fun Repo.topUpEntry(id: String, lot: AssetLot, source: FundSource, s: Settings): TopUpResult? {
    val (next, res) = data.withTopUp(id, lot, source, s) ?: return null
    data = next
    return res
}

/** 撤销一条记录里的一笔加仓（把金额 / 股数减回去） */
fun Repo.removeLot(entryId: String, lotId: String) = setEntry(entryId) { it.withoutLot(lotId) }

// ===== v4.3：减仓（部分卖出）与全部清仓 =====

/**
 * 一次减仓 / 清仓的结果：
 * remaining null = 全部清仓（持仓整条删除）；部分减仓时剩余持仓**按比例缩减**，
 * 各笔加仓的起息日 / 单价原样保留，剩下的钱继续按自己的日期滚利息。
 */
data class Sale(
    val remaining: AssetEntry?,
    /** 这次拿回的人民币 */
    val proceedsCny: Double,
    /** 这次卖出对应的本金 / 买入成本（人民币），算已实现盈亏用 */
    val costCny: Double,
    /** 这次真正用的成交单价（股票，条目原币 / 股）；理财为 null */
    val priceUsed: Double? = null
) {
    val partial get() = remaining != null
    val pnlCny get() = proceedsCny - costCny
}

/**
 * 这条持仓当前可赎回的余额（原币，v4.3）：与清仓回款同一条链
 * （股票 = 股数 × 现价，累加条目 = 本金 + 已计提收益，其余 = 本金）；汇率没填算不出，给 0。
 */
fun AssetEntry.redeemableRaw(s: Settings, today: java.time.LocalDate): Double {
    val fx = fxOf(currency, s)
    if (fx <= 0.0) return 0.0
    return liquidationCny(s, today) / fx
}

/** v4.4：账本感知 —— 挂了支出池的条目要按**扣减后**的可赎回余额 */
fun AppData.redeemableRawFor(e: AssetEntry, s: Settings, today: java.time.LocalDate): Double {
    val fx = fxOf(e.currency, s)
    if (fx <= 0.0) return 0.0
    return liquidationCnyFor(e, s, today) / fx
}

/**
 * 减仓输入合不合法（v4.3，纯函数，弹窗直接显示中文原因）：
 * qty = 股票这次卖出的股数 / 理财这次赎回的金额（原币，含收益口径）；
 * price 只有股票看（沿用清仓单价那套校验）。qty ≥ 现有总量 = 全部清仓，必须给得出全额回款。
 */
fun AssetEntry.saleQtyProblem(
    qty: Double,
    price: Double?,
    s: Settings,
    today: java.time.LocalDate
): String? = saleQtyCheck(qty, price, s, redeemableRaw(s, today))

/** v4.4：账本感知版 —— 赎回上限按扣减后的当前本息 */
fun AppData.saleQtyProblemFor(
    e: AssetEntry,
    qty: Double,
    price: Double?,
    s: Settings,
    today: java.time.LocalDate
): String? = e.saleQtyCheck(qty, price, s, redeemableRawFor(e, s, today))

/** 减仓输入的共用判定；value = 该池当前可赎回余额（原币，口径由调用方决定） */
private fun AssetEntry.saleQtyCheck(
    qty: Double,
    price: Double?,
    s: Settings,
    value: Double
): String? {
    if (!canLiquidate()) return "「$CASH_ACCOUNT_NAME」是回款的口袋，自己不能减仓；股票和理财产品都可以"
    if (qty <= 0.0 || !qty.isFinite())
        return if (gainsByMarketValue()) "卖出股数要大于 0 —— 全部卖出就填总股数（或直接点「全部清仓」）"
        else "赎回金额要大于 0 —— 全部赎回就按当前本息填（或直接点「全部清仓」）"
    if (gainsByMarketValue()) {
        if (shares <= 0.0) return "这笔股票还没有股数，算不出能卖多少股，先进「编辑」补上"
        if (qty > shares * 1.000001) return "卖出股数（${qtyFmt(qty)}）超过持仓的 ${qtyFmt(shares)} 股 —— 最多全部卖出"
        return liquidationPriceProblem(price, s)
    }
    if (fxOf(currency, s) <= 0.0) return "外币持仓的汇率还没填（配置里补上），折不出人民币回款"
    if (value <= 0.0) return "这笔${currencyLabel(currency)}理财当前本息是 0，先补全本金 / 日期再赎回"
    if (qty > value * 1.000001)
        return "赎回金额（${qtyFmt(qty)}）超过当前本息 ${qtyFmt(value)}（${currencyLabel(currency)}）—— 最多全额赎回"
    return null
}

/** 校验文案里的数字：至多 2 位去尾零，不引展示层依赖（domain 纯函数自带一个轻量写法） */
private fun qtyFmt(v: Double): String =
    if (v == v.toLong().toDouble()) v.toLong().toString() else "%.2f".format(v)

/**
 * 部分减仓之后的那条持仓（v4.3，等比缩减，供落库与预览共用同一个数）：
 * 股票按加权平均成本拆成本次卖出的成本，本金 / 股数 / 各笔加仓按剩余比例缩；
 * 理财把本金、每月新增与各笔加仓一起按「剩余价值 ÷ 当前本息」缩，
 * 起息日与单价原样保留 —— 剩下的钱继续按自己的日期滚，绝不重算历史。
 */
fun AssetEntry.afterPartialSale(qty: Double, s: Settings, today: java.time.LocalDate): AssetEntry =
    afterPartialSaleRaw(qty, redeemableRaw(s, today))

/** v4.4：账本感知版 —— 理财的缩减比例按扣减后的当前本息算 */
fun AppData.afterPartialSaleFor(e: AssetEntry, qty: Double, s: Settings, today: java.time.LocalDate): AssetEntry =
    e.afterPartialSaleRaw(qty, redeemableRawFor(e, s, today))

private fun AssetEntry.afterPartialSaleRaw(qty: Double, value: Double): AssetEntry {
    if (gainsByMarketValue()) {
        if (shares <= 0.0) return this
        val avgCost = amount / shares
        val keep = (shares - qty) / shares
        return copy(
            shares = shares - qty,
            amount = (amount - qty * avgCost).coerceAtLeast(0.0),
            lots = lots.map { it.copy(shares = it.shares * keep, amount = it.amount * keep) }
        )
    }
    if (value <= 0.0) return this
    val keep = (value - qty) / value
    return copy(
        amount = (amount * keep).coerceAtLeast(0.0),
        monthlyAdd = monthlyAdd * keep,
        lots = lots.map { it.copy(amount = it.amount * keep) }
    )
}

/** 一次减仓 / 清仓的实时预览（弹窗用它显示回款、剩余、盈亏；与 [withSale] 同一条算式） */
data class SalePreview(
    val partial: Boolean,
    val proceedsCny: Double,
    /** 这次卖出对应的本金 / 成本（人民币） */
    val costCny: Double,
    /** null = 全部清仓 */
    val remaining: AssetEntry?,
    val priceUsed: Double?
) {
    val pnlCny get() = proceedsCny - costCny
}

fun AssetEntry.salePreview(
    qty: Double,
    price: Double?,
    s: Settings,
    today: java.time.LocalDate
): SalePreview? = salePreviewImpl(qty, price, s, redeemableRaw(s, today))

/** v4.4：账本感知预览 —— 上限与剩余都按扣减后的余额 */
fun AppData.salePreviewFor(
    e: AssetEntry,
    qty: Double,
    price: Double?,
    s: Settings,
    today: java.time.LocalDate
): SalePreview? {
    if (saleQtyProblemFor(e, qty, price, s, today) != null) return null
    return e.salePreviewImpl(qty, price, s, redeemableRawFor(e, s, today))
}

private fun AssetEntry.salePreviewImpl(
    qty: Double,
    price: Double?,
    s: Settings,
    value: Double
): SalePreview? {
    if (saleQtyCheck(qty, price, s, value) != null) return null
    val fx = fxOf(currency, s)
    if (gainsByMarketValue()) {
        val p = price ?: return null
        val full = qty >= shares - shares * 1e-6
        val avgCost = if (shares > 0.0) amount / shares else 0.0
        val take = if (full) shares else qty
        val proceeds = take * p * fx
        val cost = if (full) amount * fx else take * avgCost * fx
        return SalePreview(!full, proceeds, cost, if (full) null else afterPartialSaleRaw(take, value), p)
    }
    val full = qty >= value - value * 1e-6
    return if (full) {
        SalePreview(false, value * fx, amount * fx, null, null)
    } else {
        val keep = (value - qty) / value
        SalePreview(true, qty * fx, amount * (1.0 - keep) * fx, afterPartialSaleRaw(qty, value), null)
    }
}

/**
 * 减仓 / 全部清仓落库（v4.3，纯函数版）。
 *
 * · qty ≥ 总股数 / 赎回金额 ≥ 当前本息 → **全部清仓**：走既有链路（股票按成交价、理财按当前本息），
 *   持仓整条删除，钱全额进 0 利息活期；
 * · 部分减仓 → 持仓保留，走 [afterPartialSale] 等比缩减，回款进活期，剩下的钱继续按各自的起息日滚；
 * · 任何一条不合法都返回 null，什么都不改。
 */
fun AppData.withSale(
    id: String,
    qty: Double,
    price: Double?,
    s: Settings,
    today: java.time.LocalDate = java.time.LocalDate.now()
): Pair<AppData, Sale>? {
    val e = entries.firstOrNull { it.id == id } ?: return null
    if (saleQtyProblemFor(e, qty, price, s, today) != null) return null
    val fx = fxOf(e.currency, s)

    if (e.gainsByMarketValue()) {
        if (qty >= e.shares - e.shares * 1e-6) {
            val (next, liq) = withLiquidationAt(id, price, s, today) ?: return null
            return next to Sale(null, liq.proceedsCny, liq.costCny, liq.priceUsed)
        }
        val p = price ?: return null
        val avgCost = if (e.shares > 0.0) e.amount / e.shares else 0.0
        val updated = afterPartialSaleFor(e, qty, s, today)
        val proceeds = qty * p * fx
        val cost = qty * avgCost * fx
        if (proceeds <= 0.0 || !proceeds.isFinite()) return null
        val next = copy(entries = entries.map { if (it.id == id) updated else it }).putIntoCash(proceeds, s)
        return next to Sale(updated, proceeds, cost, p)
    }

    val value = redeemableRawFor(e, s, today)
    if (qty >= value - value * 1e-6) {
        val (next, liq) = withLiquidationAt(id, null, s, today) ?: return null
        return next to Sale(null, liq.proceedsCny, liq.costCny, null)
    }
    val updated = afterPartialSaleFor(e, qty, s, today)
    val keep = (value - qty) / value
    val proceeds = qty * fx
    val cost = e.amount * (1.0 - keep) * fx
    val next = copy(entries = entries.map { if (it.id == id) updated else it }).putIntoCash(proceeds, s)
    return next to Sale(updated, proceeds, cost, null)
}

/** 减仓 / 清仓落库；输入不合法返回 null，一条记录都不会改 */
fun Repo.sellEntry(
    id: String,
    qty: Double,
    price: Double?,
    s: Settings,
    today: java.time.LocalDate = java.time.LocalDate.now()
): Sale? {
    val (next, sale) = data.withSale(id, qty, price, s, today) ?: return null
    data = next
    return sale
}