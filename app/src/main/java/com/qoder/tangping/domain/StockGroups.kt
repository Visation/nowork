package com.qoder.tangping.domain

import com.qoder.tangping.data.AppData
import com.qoder.tangping.data.AssetEntry
import com.qoder.tangping.data.Currency
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.StockMarket
import java.time.LocalDate

/**
 * 股票按市场分账（v3.6）：A股 / 港股 / 美股各自一套数字。
 *
 * 以前股票类目只有一个总账（[stockSummary]）和一组「今日 / 本周 / 本月 / 本年」（[periodTotal]），
 * 人民币、港币、美元混在一个数里，看不出到底哪个市场在赚、哪个在亏。这一版把它们**拆开**，
 * 但**不另写一套算法**：
 *
 * - 折人民币那一份，调的就是 [stockSummary] / [periodTotal] 本身，口径一字未改（含 v2.8 的
 *   「有股数 + 现价就算市值、盈亏只取有成本那几笔」）；分组只是先把条目切成几份再分别喂给同一个函数；
 * - 分组是**一次划分**（每条记录恰好落在一个市场里），所以「各市场之和 == 全类目合计」是恒等的，
 *   测试用 1e-6 容差钉住它；
 * - 原币那一份走的还是**同一个函数**，只是把汇率换成 1.0（[identityFx]）再算一遍，
 *   出来的就是「这几笔自己币种」的本金 / 市值 / 盈亏，与人民币那份同源；
 *
 * 全部是纯函数：`today` 由调用方传进来，这一层不读时钟、不碰磁盘、不碰 Compose。
 */

/** 这个市场**通常**用什么币种记账。只用来判断「币种和市场对不对得上」，绝不参与折算 */
fun StockMarket.nativeCurrency(): Currency = when (this) {
    StockMarket.A_SHARE -> Currency.CNY
    StockMarket.HK_SHARE -> Currency.HKD
    StockMarket.US_SHARE -> Currency.USD
}

/** 市场名（界面与报表共用同一套叫法） */
fun StockMarket.marketLabel(): String = when (this) {
    StockMarket.A_SHARE -> "A股"
    StockMarket.HK_SHARE -> "港股"
    StockMarket.US_SHARE -> "美股"
}

/** 这条记录是按什么归进某个市场的 —— 说清楚是「代码说了算」还是「退回市场字段」 */
enum class MarketBasis {
    /** 代码解析得出来（600519 / 00700.HK / AAPL / 000700 且市场选了港股…），以代码为准 */
    FROM_CODE,

    /** 代码空着或认不出来，退回这条记录自己选的 [AssetEntry.market] */
    FROM_FIELD
}

/**
 * 这条股票持仓该算进哪个市场。
 *
 * **代码优先**：`parseTicker(code, market)` 解得出来就用它解析出的 [Board.market]，
 * 与 v2.6 的市场冲突守卫（[marketConflictNote]）同一套判据 —— 代码明确写着港股 / 美股时以代码为准，
 * 因为真正取到现价的正是那只标的，这笔钱也就属于那个市场；解不出来（没填代码、写坏了、
 * 北交所 4/8 开头这种接口不支持的）才退回这条记录自己选的 [AssetEntry.market]。
 *
 * 港股常被写成 6 位补零的 `000700`，`parseTicker` 需要 [AssetEntry.market] 才分得清它是港股还是深A，
 * 所以这里把 market 一起传进去（v2.6 就是这么消歧义的）：市场选了港股 → 归港股；选了 A股 → 归 A股（深A）。
 */
fun stockMarketOf(e: AssetEntry): StockMarket = stockMarketBasisOf(e).first

/** [stockMarketOf] 带上归属依据，界面要能说「这几笔是按代码归类的 / 有几笔没代码」 */
fun stockMarketBasisOf(e: AssetEntry): Pair<StockMarket, MarketBasis> {
    val byCode = parseTicker(e.code, e.market)
    return if (byCode != null) byCode.market to MarketBasis.FROM_CODE else e.market to MarketBasis.FROM_FIELD
}

/** 汇率取 1.0 的一份配置：让 [stockSummary] / [periodTotal] 直接算出「原币」的数字（v3.6） */
fun identityFx(s: Settings): Settings = s.copy(usdToCny = 1.0, hkdToCny = 1.0)

/**
 * 一个市场分组里、**按记录自己的币种**分开的原币账（v3.6）。
 *
 * 正常情况一个市场只有一条（港股那些笔都是 HKD）。出现第二条就是用户把币种填岔了
 * （比如美股那笔记成了人民币），这时 [matchesMarket] 为 false，界面必须把它说出来 ——
 * 折算永远走 `AssetEntry.currency`（[stockSummary] 本来就是这么算的），**不会**按市场硬套币种。
 */
data class NativeBook(
    val currency: Currency,
    /** 汇率取 1.0 跑 [stockSummary] 的结果，字段含义与类目总账那份完全一致，只是单位是原币 */
    val summary: StockSummary,
    /** 这个币种是不是该市场惯用的那个 */
    val matchesMarket: Boolean
) {
    val count get() = summary.count
}

/** 某个市场分组的完整账（v3.6） */
data class StockMarketGroup(
    val market: StockMarket,
    val entries: List<AssetEntry>,
    /** **折人民币**的账：就是 [stockSummary] 在这几条上跑出来的，与类目总账同一个口径 */
    val cny: StockSummary,
    /** **原币**的账，一条一个币种，市场惯用的那个排在最前 */
    val native: List<NativeBook>
) {
    val label get() = market.marketLabel()
    val count get() = cny.count

    /** 币种和所属市场对不上的笔数（用户填岔了，界面要提示，不能静默按市场换算） */
    val mismatchCount get() = native.filter { !it.matchesMarket }.sumOf { it.count }

    /** 市场惯用那个币种的原币账；这个市场里的笔**全都**没按惯用币种记时为 null */
    val nativeBook: NativeBook? get() = native.firstOrNull { it.matchesMarket }

    /** 代码解不出来、纯靠市场字段归进来的笔数（说清分组依据，免得用户以为是按名字分的） */
    val fieldFallbackCount get() = entries.count { stockMarketBasisOf(it).second == MarketBasis.FROM_FIELD }

    /**
     * 这个市场要用到的汇率里，有没有填成 0 / 非有限值。
     * 有的话「¥」那一份会被折算成 0（`toCny` 一直如此），界面必须说明，别让人以为市值归零了；
     * 原币那一份走 [identityFx]，不受影响。
     */
    fun fxBroken(s: Settings): Boolean = entries.any {
        val f = fxToCny(it.currency, s)
        f <= 0.0 || !f.isFinite()
    }

    /** 区间收益：人民币一份 + 各原币一份（同一个 [periodTotal]，汇率取 1.0 的那份就是原币） */
    fun gains(data: AppData, today: LocalDate): List<MarketGain> = GainPeriod.values().map { p ->
        val raw = data.copy(settings = identityFx(data.settings))
        MarketGain(
            period = p,
            cny = periodTotal(entries, p, data, today),
            native = native.map { nb ->
                NativeGain(nb.currency, periodTotal(entries.filter { it.currency == nb.currency }, p, raw, today))
            }
        )
    }
}

/** 一个市场分组在某个区间的收益：人民币那份 + 每个原币那份 */
data class MarketGain(
    val period: GainPeriod,
    val cny: PeriodTotal,
    val native: List<NativeGain>
)

/** 原币口径的区间收益（单位就是 [currency]） */
data class NativeGain(val currency: Currency, val total: PeriodTotal)

/**
 * 按市场分组。先按 [gainsByMarketValue] 筛出股票那些笔（与类目页、报表同一判定），
 * 再只返回**真有持仓**的市场（空市场不占位），顺序固定 A股 → 港股 → 美股。
 *
 * [s] 只用来算折人民币那一份；原币那份走 [identityFx]，所以汇率填成 0 也照样出得了原币数字。
 */
fun stockMarketGroups(entries: List<AssetEntry>, s: Settings): List<StockMarketGroup> {
    val stocks = entries.filter { it.gainsByMarketValue() }
    if (stocks.isEmpty()) return emptyList()
    val byMarket = stocks.groupBy { stockMarketOf(it) }
    val fx = identityFx(s)
    return StockMarket.values().mapNotNull { m ->
        val list = byMarket[m] ?: return@mapNotNull null
        StockMarketGroup(
            market = m,
            entries = list,
            cny = stockSummary(list, s),
            native = list.groupBy { it.currency }
                .map { (cur, es) -> NativeBook(cur, stockSummary(es, fx), cur == m.nativeCurrency()) }
                .sortedWith(compareBy({ it.currency != m.nativeCurrency() }, { it.currency.ordinal }))
        )
    }
}

/** 只要「市场 → 折人民币账」这一层映射（报表用；口径与 [stockMarketGroups] 同一个函数） */
fun stockSummaryByMarket(entries: List<AssetEntry>, s: Settings): Map<StockMarket, StockSummary> =
    stockMarketGroups(entries, s).associate { it.market to it.cny }

/**
 * 市场切换按钮的固定顺序（v3.6）：**三个市场永远都列出来**，不管这个月有没有持仓 ——
 * 只列出有持仓的那几个会让按钮条随着刷新跳来跳去，切过去的目标还可能突然消失。
 * 账块本身仍然只渲染真有持仓的市场（[stockMarketGroups] 已经把空的滤掉了）。
 */
fun marketFilterOrder(): List<StockMarket> = StockMarket.values().toList()

/**
 * 各市场「折人民币」那一份账逐项相加（v3.6）。
 *
 * 分组是一次划分，所以这个和**必须**等于 [stockSummary] 在整份股票列表上跑出来的结果 ——
 * 界面把它单独列成一行做自检，测试用 1e-6 容差钉住它。
 */
fun stockMarketSumTotal(groups: List<StockMarketGroup>): StockSummary = groups.fold(
    StockSummary(0, 0, 0.0, 0, 0.0, 0, 0.0, 0.0, 0.0)
) { acc, g ->
    val s = g.cny
    StockSummary(
        acc.count + s.count,
        acc.costCount + s.costCount,
        acc.costCny + s.costCny,
        acc.pricedCount + s.pricedCount,
        acc.marketCny + s.marketCny,
        acc.valuedCount + s.valuedCount,
        acc.valuedCostCny + s.valuedCostCny,
        acc.valuedMarketCny + s.valuedMarketCny,
        acc.unpricedCostCny + s.unpricedCostCny
    )
}
