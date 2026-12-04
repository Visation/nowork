package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Builtins
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.FundSource
import com.qoder.tangping.data.InterestMode
import com.qoder.tangping.data.Repo
import com.qoder.tangping.data.Settings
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

/** 只有股票和支付宝理财能清仓；银行储蓄、养老金、公积金本来就是钱，没有「仓位」可卖 */
fun AssetEntry.canLiquidate(): Boolean =
    categoryId == Builtins.STOCK || categoryId == Builtins.ALIPAY

/**
 * 清仓能拿回多少人民币：股票按 股数 × 现价，理财按本金。
 * 股票没查到现价时返回 0（不能退回去按买入成本清仓 —— 那是把「买入价」当成了「卖出价」）。
 */
fun AssetEntry.liquidationCny(s: Settings): Double =
    if (categoryId == Builtins.STOCK && (shares <= 0.0 || pricePerShare <= 0.0)) 0.0 else valueCny(s)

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

/** 按指定单价清仓的盈亏金额（人民币，正 = 赚到）；没填买入成本时按 0 成本算，界面自己判要不要显示 */
fun AssetEntry.liquidationPnlCnyAt(price: Double?, s: Settings): Double =
    liquidationCnyAt(price, s) - costCny(s)

/** 按指定单价清仓的盈亏百分数（相对买入总成本）。没成本 / 没回款做分子则 null，界面显示「—」 */
fun AssetEntry.liquidationPnlPctAt(price: Double?, s: Settings): Double? {
    val cost = costCny(s)
    if (cost <= 0.0 || !cost.isFinite() || liquidationCnyAt(price, s) <= 0.0) return null
    return (liquidationCnyAt(price, s) - cost) / cost * 100.0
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
    !canLiquidate() -> "只有股票和支付宝理财能清仓，这条记录没有可以卖出的仓位"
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
 * 清仓：删掉这条持仓，把钱按现价折人民币并进 0 利息活期。
 * 不能清仓 / 找不到 / 现价为 0 时返回 null（现价没查到就不许清，免得把持仓清成 0 元）。
 *
 * v3.4 起它等价于「成交价 = 快照现价」那一档，实际按用户填的价走的是 [withLiquidationAt]；
 * 老调用点的判据和金额一个数字都不变。
 */
fun AppData.withLiquidation(id: String, s: Settings): Pair<AppData, Liquidation>? {
    val e = entries.firstOrNull { it.id == id } ?: return null
    if (!e.canLiquidate()) return null
    val proceeds = e.liquidationCny(s)
    if (proceeds <= 0.0) return null
    return finishLiquidation(e, proceeds, s, priceUsed = if (e.hasCustomLiquidationPrice()) e.pricePerShare else null)
}

/**
 * 按**用户填的成交单价**清仓（v3.4）。单价用这条记录自己的币种（CNY / USD / HKD），
 * 折人民币、并进 0 利息活期的链路与 [withLiquidation] 完全相同。
 *
 * 任何一条不合法（不能清仓、没股数、单价 ≤0 / NaN / ∞ / 极端大数、折出来不是正数）都返回 null，
 * 什么都不改 —— 特别是**不会**退回去按买入成本清仓。
 * price 传 null 表示「没填」，股票条目直接拒绝；理财条目不看 price，仍按本金赎回。
 */
fun AppData.withLiquidationAt(id: String, price: Double?, s: Settings): Pair<AppData, Liquidation>? {
    val e = entries.firstOrNull { it.id == id } ?: return null
    if (!e.canLiquidate()) return null
    if (e.liquidationPriceProblem(price, s) != null) return null
    val proceeds = e.liquidationCnyAt(price, s)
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
fun Repo.liquidateEntryAt(id: String, price: Double?, s: Settings): Liquidation? {
    val (next, liq) = data.withLiquidationAt(id, price, s) ?: return null
    data = next
    return liq
}

/** 按资金来源新增一条记录；活期不够付时返回 false，什么都不改 */
fun Repo.purchaseEntry(e: AssetEntry, s: Settings): Boolean {
    val next = data.withPurchase(e, s) ?: return false
    data = next
    return true
}