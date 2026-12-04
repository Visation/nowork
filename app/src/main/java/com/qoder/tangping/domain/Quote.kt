package com.qoder.tangping.domain

import com.qoder.tangping.data.StockMarket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL

/** 板块：A股里再细分沪A / 深A / 科创板 / 创业板，加上港股、美股 */
enum class Board(val label: String, val market: StockMarket, val currencyCode: String) {
    SH_A("沪A", StockMarket.A_SHARE, "CNY"),
    SZ_A("深A", StockMarket.A_SHARE, "CNY"),
    STAR("科创板", StockMarket.A_SHARE, "CNY"),
    CHINEXT("创业板", StockMarket.A_SHARE, "CNY"),
    SH_FUND("沪ETF/LOF", StockMarket.A_SHARE, "CNY"),
    SZ_FUND("深ETF/LOF", StockMarket.A_SHARE, "CNY"),
    SH_BOND("沪可转债", StockMarket.A_SHARE, "CNY"),
    SZ_BOND("深可转债", StockMarket.A_SHARE, "CNY"),
    HK("港股", StockMarket.HK_SHARE, "HKD"),
    US("美股", StockMarket.US_SHARE, "USD")
}

/** 用户输入的代码解析结果 */
data class Ticker(val key: String, val display: String, val board: Board) {
    val market get() = board.market
}

/**
 * 支持这些写法：600519 / 000001 / 300750 / 688111 / 00700 / 700 / AAPL / TSLA
 * 以及带前缀或后缀：sh600519、SZ000001、hk00700、usAAPL、600519.SH、00700.HK、AAPL.US
 *
 * v2.6 起还认得中文输入法与粘贴带来的噪声：全角数字 `００７００`、`HK:00700`、`00700-HK`、
 * `腾讯控股(00700.HK)`、`$00700`、结尾的句号逗号等。
 *
 * @param market 这条持仓标的的市场（编辑弹窗里选的那个）。只用来消歧义：
 *   港股常被写成 6 位补零的 `000700`，光看代码会被当成深A「模塑科技」，
 *   已知标的是港股时按 `hk00700` 查。
 */
fun parseTicker(input: String, market: StockMarket? = null): Ticker? {
    val t = normalizeCode(input)
    if (t.isEmpty()) return null
    val token = codeToken(t, market) ?: return null
    return parseClean(token, market)
}

/**
 * 全角转半角 + 中文标点转空格 + 去空白 + 大写。
 * 中文输入法下敲出来的 `００７００` 和半角 `00700` 是同一只股票，不该查不到。
 */
fun normalizeCode(input: String): String {
    val sb = StringBuilder(input.length)
    input.forEach { ch ->
        val c = when {
            ch.code in 0xFF01..0xFF5E -> (ch.code - 0xFEE0).toChar()   // 全角 ASCII（含（），：）
            ch == '\u3000' || ch == '。' || ch == '、' || ch == '；' || ch == '　' -> ' '
            else -> ch
        }
        if (!c.isWhitespace()) sb.append(c)
    }
    return sb.toString().uppercase()
}

/** 从可能带名字 / 分隔符 / 货币符号的文本里抠出真正的代码 token */
private fun codeToken(t: String, market: StockMarket?): String? {
    // 本来就干净（ASCII 字母数字和点，含 BRK.B 这种）
    if (t.all { it.isCodeChar() }) return t

    // 市场标记在前：HK:00700 / hk.00700 / US-AAPL
    Regex("(SH|SZ|HK|US)[:.\\-]([0-9A-Z]{1,6}(?:\\.[A-Z]{1,2})?)(?![0-9A-Z])").find(t)?.let {
        return it.groupValues[1] + it.groupValues[2]
    }
    // 市场标记在后：00700-HK / 00700:HK / 腾讯控股 00700.HK
    Regex("(?<![0-9A-Z])([0-9A-Z]{1,6}(?:\\.[A-Z]{1,2})?)[:.\\-](SH|SS|SZ|HK|US)(?![A-Z])").find(t)?.let {
        val m = if (it.groupValues[2] == "SS") "SH" else it.groupValues[2]
        return m + it.groupValues[1]
    }
    // 粘贴了名字或符号：$00700 / 腾讯控股(00700) / 00700(腾讯)
    // 带噪声时只认「像代码」的片段：≥4 位数字，或 ≥2 位字母开头。
    // 否则「6****1」这种被打码的输入会被抠成「6」，静默查成 hk00006。
    val candidates = Regex("(?<![0-9A-Z])[0-9A-Z]{1,6}(?:\\.[A-Z]{1,2})?(?![0-9A-Z])")
        .findAll(t).map { it.value }
        .filter { it.length >= 4 || (it.length >= 2 && it[0] in 'A'..'Z') }
        .toList()
    if (candidates.isEmpty()) return null
    if (candidates.size == 1) return candidates.first()
    // 多段时取「能解析成代码、且和标的市场一致、最长」的那段
    val parsed = candidates.mapNotNull { c -> parseClean(c, market)?.let { c to it } }
    return (parsed.firstOrNull { market != null && it.second.market == market }
        ?: parsed.maxByOrNull { it.first.length })?.first
}

/** 干净 token 的解析：后缀 → 前缀 → 纯数字 → 字母 */
private fun parseClean(t: String, market: StockMarket?): Ticker? {
    if (t.isEmpty()) return null

    // 0) 市场标记 + 点/横线 + 代码：HK.00700 / US-AAPL（长得像 BRK.B，要先认）
    Regex("^(SH|SZ|HK|US)[.\\-]([0-9A-Z]{1,6}(?:\\.[A-Z]{1,2})?)$").find(t)?.let {
        val head = it.groupValues[2]
        return when (it.groupValues[1]) {
            "HK" -> hkTicker(head)
            "US" -> usTicker(head)
            else -> aShareOrStar(head)
        }
    }

    // 1) 后缀形式：600519.SH / 00700.HK / AAPL.US
    val dot = t.lastIndexOf('.')
    if (dot > 0) {
        val head = t.substring(0, dot)
        when (t.substring(dot + 1)) {
            "SH", "SS" -> return aShareOrStar(head)
            "SZ" -> return aShareOrStar(head)
            "HK" -> return hkTicker(head)
            "US" -> return usTicker(head)
            else -> { /* 更像 BRK.B 这种带点的代码，按美股处理 */ }
        }
    }

    // 2) 前缀形式
    if (t.length > 2) {
        val p = t.substring(0, 2)
        val rest = t.substring(2)
        if ((p == "SH" || p == "SZ") && rest.isDigits() && rest.length == 6) return aShareOrStar(rest)
        if (p == "HK" && rest.isDigits()) return hkTicker(rest)
        if (p == "US" && rest.isNotEmpty() && rest[0].isLetter()) return usTicker(rest)
    }

    // 3) 数字 + 市场标记连写（去掉空格后的「00700 HK」）：00700HK / 600519SH
    Regex("^([0-9]{1,6})(SH|SS|SZ|HK|US)$").find(t)?.let {
        val head = it.groupValues[1]
        return when (it.groupValues[2]) {
            "HK" -> hkTicker(head)
            "US" -> usTicker(head)
            else -> aShareOrStar(head)
        }
    }

    // 4) 纯数字：6 位是 A 股，≤5 位是港股
    if (t.isDigits()) {
        // 港股被写成 6 位补零（000700 / 009988）：已知标的是港股就按港股查，
        // 否则会静默查成深A 的另一只股票（000700 = 模塑科技）
        if (t.length == 6 && market == StockMarket.HK_SHARE && t.startsWith("0")) {
            return hkTicker(t.trimStart('0'))
        }
        return when (t.length) {
            6 -> aShareOrStar(t)
            in 1..5 -> hkTicker(t)
            else -> null
        }
    }

    // 5) 字母为主：美股
    if (t[0] in 'A'..'Z' && t.all { it.isCodeChar() }) return usTicker(t)
    return null
}

private fun String.isDigits(): Boolean = isNotEmpty() && all { it in '0'..'9' }

/** 代码里只允许 ASCII 字母数字和点：中文也是 isLetterOrDigit()，不能当成代码字符 */
private fun Char.isCodeChar(): Boolean = this in 'A'..'Z' || this in '0'..'9' || this == '.'

private fun aShareOrStar(code: String): Ticker? {
    if (!code.isDigits() || code.length != 6) return null
    return when {
        code.startsWith("688") || code.startsWith("689") ->
            Ticker("sh$code", code, Board.STAR)
        code.startsWith("300") || code.startsWith("301") ->
            Ticker("sz$code", code, Board.CHINEXT)
        code.startsWith("6") -> Ticker("sh$code", code, Board.SH_A)
        // 场内基金和可转债也是能查行情的持仓，以前一律「代码格式没认出来」
        code.startsWith("5") -> Ticker("sh$code", code, Board.SH_FUND)
        code.startsWith("11") -> Ticker("sh$code", code, Board.SH_BOND)
        code.startsWith("15") || code.startsWith("16") -> Ticker("sz$code", code, Board.SZ_FUND)
        code.startsWith("12") -> Ticker("sz$code", code, Board.SZ_BOND)
        code.startsWith("0") -> Ticker("sz$code", code, Board.SZ_A)
        else -> null   // 4/8 开头的北交所代码接口不支持
    }
}

private fun hkTicker(code: String): Ticker? {
    if (!code.isDigits() || code.length > 5) return null
    val padded = code.padStart(5, '0')
    return Ticker("hk$padded", padded, Board.HK)
}

private fun usTicker(symbol: String): Ticker? {
    val s = symbol.uppercase().filter { it.isCodeChar() }
    if (s.isEmpty() || s[0] !in 'A'..'Z') return null
    return Ticker("us$s", s, Board.US)
}

/** 行情快照 */
data class Quote(
    val key: String,
    val name: String,
    val code: String,
    val price: Double,
    val prevClose: Double,
    val change: Double,
    val changePct: Double,
    val time: String,
    val board: Board
) {
    val up get() = change >= 0.0
    val priceText: String
        get() = publicPrice(price, board)
    val moneyUnit get() = if (board == Board.US) "\$" else if (board == Board.HK) "HK\$" else "¥"
}

/**
 * 价格小数位（v3.1 从 [Quote.priceText] 里抽出来，口径一字未改）：
 * 港股和可转债报 3 位，其余 2 位。走势页的价格刻度和读数共用它，
 * 免得「卡片上 417.8、走势页 417.80」这种同价两种写法。
 */
fun priceDigitsFor(board: Board): Int =
    if (board == Board.HK || board == Board.SH_BOND || board == Board.SZ_BOND) 3 else 2

/** 行情价格是**公开数据**，不套 [com.qoder.tangping.ui.Privacy] 的金额掩码，所以单独一个格式化入口 */
fun publicPrice(v: Double, board: Board): String = publicPrice(v, priceDigitsFor(board))

fun publicPrice(v: Double, digits: Int): String {
    if (!v.isFinite()) return "—"
    // 必须钉死 Locale：阿拉伯语等区域下 %f 会输出别的数字符号，价格就没法再被读回来
    var s = String.format(java.util.Locale.US, "%.${digits.coerceIn(0, 6)}f", v)
    while (s.endsWith("0")) s = s.dropLast(1)
    return if (s.endsWith(".")) s.dropLast(1) else s
}

/** 纯解析：腾讯的 `v_sh600519="1~名称~代码~现价~昨收~…~时间~涨跌~涨跌%"` 文本 */
fun parseQuote(text: String, ticker: Ticker): Result<Quote> {
    val m = Regex("v_" + Regex.escape(ticker.key) + "=\"([^\"]*)\"").find(text)
        ?: return Result.failure(QuoteException(notFoundMessage(ticker)))
    val f = m.groupValues[1].split('~')
    if (f.size < 33) return Result.failure(QuoteException("行情返回格式变了，请稍后手动填现价"))
    val price = f.getOrNull(3)?.toDoubleOrNull() ?: 0.0
    if (price <= 0.0) return Result.failure(QuoteException("${ticker.display} 没有返回有效价格（停牌或未上市）"))
    return Result.success(
        Quote(
            key = ticker.key,
            name = f.getOrNull(1)?.takeIf { it.isNotBlank() } ?: ticker.display,
            code = f.getOrNull(2)?.takeIf { it.isNotBlank() } ?: ticker.display,
            price = price,
            prevClose = f.getOrNull(4)?.toDoubleOrNull() ?: 0.0,
            change = f.getOrNull(31)?.toDoubleOrNull() ?: 0.0,
            changePct = f.getOrNull(32)?.toDoubleOrNull() ?: 0.0,
            time = prettyTime(f.getOrNull(30).orEmpty()),
            board = ticker.board
        )
    )
}

/** 查不到时说清楚「按哪个 key 查的」和这个市场该怎么写 */
fun notFoundMessage(ticker: Ticker): String = when (ticker.board) {
    Board.HK -> "没查到 ${ticker.display}（按港股 ${ticker.key} 查的）。港股填 5 位以内数字，如 00700 / 09988；" +
            "写成 000700 这种 6 位补零时，请先把上面的市场选成「港股」"
    Board.US -> "没查到 ${ticker.display}（按美股 ${ticker.key} 查的）。美股填字母代码，如 AAPL / TSLA / BRK.B"
    else -> "没查到 ${ticker.display}（按 ${ticker.board.label} ${ticker.key} 查的），可能代码写错了或该代码不在支持范围"
}

/**
 * 持仓标的市场与代码查出来的市场对不上时的说明；null 表示可以直接更新。
 * 老数据里市场可能没填对（默认 A股），代码明确是港股 / 美股时按代码纠正；
 * 反过来「标的写着港股，代码却查出一只深A」就必须拦住，不能拿另一只股票的价格覆盖它。
 */
fun marketConflictNote(entryMarket: StockMarket, entryName: String, q: Quote): String? {
    if (entryMarket == q.board.market || entryMarket == StockMarket.A_SHARE) return null
    val want = if (entryMarket == StockMarket.HK_SHARE) "港股" else "美股"
    return "「$entryName」标的是$want，但代码查出来是${q.board.label}的${q.name}（${q.code}），" +
            "已跳过不覆盖，请把代码改对（港股如 00700，美股如 AAPL）"
}

/** 20261110161453 / 2026-11-10 16:08:41 → 2026-11-10 16:14 */
fun prettyTime(raw: String): String {
    val t = raw.trim()
    if (t.length == 14 && t.isDigits()) {
        return "${t.substring(0, 4)}-${t.substring(4, 6)}-${t.substring(6, 8)} ${t.substring(8, 10)}:${t.substring(10, 12)}"
    }
    val slashFree = t.replace('/', '-')
    return if (slashFree.length >= 16) slashFree.substring(0, 16) else slashFree
}

class QuoteException(message: String) : Exception(message)

/** 一根日线：日期（yyyy-MM-dd）与收盘价 */
data class DailyBar(val date: String, val close: Double)

/**
 * 日 K 线的 key（v2.4）：A股 / 港股用行情 key 本身，
 * **美股必须带交易所后缀**（AAPL.OQ / BABA.N），后缀就在行情返回的代码字段里；
 * 不带后缀时接口只返回两根 K 线，算不出年初基准。
 */
fun klineKey(q: Quote): String =
    if (q.board == Board.US) "us" + q.code.trim().uppercase() else q.key

/**
 * 解析腾讯日 K 线 JSON：`{"data":{"sh600519":{"qfqday":[["2026-11-10","开","收","高","低","量"],…]}}}`。
 * 前复权字段叫 qfqday，港股 / 美股 / 可转债叫 day，两种都认。纯函数，可单测。
 */
fun parseKline(text: String, key: String): Result<List<DailyBar>> {
    return try {
        val root = kotlinx.serialization.json.Json.parseToJsonElement(text)
        val node = root.jsonObject["data"]?.jsonObject?.get(key)?.jsonObject
            ?: return Result.failure(QuoteException("没取到 $key 的历史价格"))
        val rows = (node["qfqday"] ?: node["day"])?.jsonArray
            ?: return Result.failure(QuoteException("$key 的历史价格格式变了"))
        val bars = rows.mapNotNull { row ->
            val f = row.jsonArray
            val date = f.getOrNull(0)?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val close = f.getOrNull(2)?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: return@mapNotNull null
            if (date.length < 10 || close <= 0.0) null else DailyBar(date.substring(0, 10), close)
        }.sortedBy { it.date }
        if (bars.isEmpty()) Result.failure(QuoteException("$key 没有可用的历史收盘价"))
        else Result.success(bars)
    } catch (e: Exception) {
        Result.failure(QuoteException("历史价格解析失败：${e.message}"))
    }
}

/**
 * 一根日 K 线（v3.1，走势页用）：日期（yyyy-MM-dd）+ 开 / 收 / 高 / 低 + 成交量。
 * 成交量是接口原样数值（实测：A股 / 可转债按「手」，港股 / 美股按「股」），缺字段就是 0，不编数。
 */
data class Candle(
    val date: String,
    val open: Double,
    val close: Double,
    val high: Double,
    val low: Double,
    val volume: Double
)

/**
 * 解析日 K 线的 OHLC + 量（v3.1）。行格式实测（2026-11-24 真实返回）：
 * `[日期, 开, 收, 高, 低, 量, (除权 / 回购说明对象)]`，前 6 位固定，第 7 位有没有都得认。
 * 字段名 A股 / 场内基金是 `qfqday`（前复权），港股 / 美股 / 可转债是 `day`，两种都认。
 *
 * 宽容但不出假数：收盘价（第 3 位）拿不到就丢掉整根（和 [parseKline] 一个底线）；
 * 开 / 高 / 低拿不到或不是正数时用收盘价兜底，并强制 `high >= max(开,收)`、`low <= min(开,收)`，
 * 免得画出一根上下颠倒的蜡烛；成交量缺失 / 非数字记 0（那根照样画，只是量柱为 0）。
 * 同一天的重复行留后面那条（更接近最新快照），最后按日期升序返回。纯函数，可单测。
 */
fun parseCandles(text: String, key: String): Result<List<Candle>> {
    return try {
        val root = kotlinx.serialization.json.Json.parseToJsonElement(text)
        val node = root.jsonObject["data"]?.jsonObject?.get(key)?.jsonObject
            ?: return Result.failure(QuoteException("没取到 $key 的日 K 线"))
        val rows = (node["qfqday"] ?: node["day"])?.jsonArray
            ?: return Result.failure(QuoteException("$key 的日 K 线格式变了（没有 qfqday / day 字段）"))
        val byDate = LinkedHashMap<String, Candle>()
        rows.forEach { el ->
            val c = runCatching { candleOf(el) }.getOrNull() ?: return@forEach
            // 同一天的重复行留后面那条：它更接近接口这次给的快照
            byDate[c.date] = c
        }
        if (byDate.isEmpty()) return Result.failure(
            QuoteException("$key 没有可画的日 K 线（新股 / 长期停牌 / 美股代码没带交易所后缀）")
        )
        Result.success(byDate.values.sortedBy { it.date })
    } catch (e: Exception) {
        Result.failure(QuoteException("日 K 线解析失败：${e.message}"))
    }
}

/** 单行 → 蜡烛；日期或收盘价不可信就返回 null（这根不要），其余字段缺失都有兜底 */
private fun candleOf(el: kotlinx.serialization.json.JsonElement): Candle? {
    val row = el as? kotlinx.serialization.json.JsonArray ?: return null
    val raw = row.getOrNull(0)?.jsonPrimitive?.contentOrNull ?: return null
    if (raw.length < 10) return null
    val close = positiveAt(row, 2) ?: return null
    val open = positiveAt(row, 1) ?: close
    val high = positiveAt(row, 3) ?: 0.0
    val low = positiveAt(row, 4) ?: 0.0
    val bottom = if (low > 0.0) minOf(low, open, close) else minOf(open, close)
    return Candle(
        date = raw.substring(0, 10),
        open = open,
        close = close,
        // 高 / 低缺失或被写成倒挂时，用开收推一个必然自洽的区间，不画颠倒的蜡烛
        high = maxOf(high, open, close),
        low = bottom,
        volume = row.getOrNull(5)?.jsonPrimitive?.contentOrNull
            ?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
    )
}

private fun positiveAt(row: kotlinx.serialization.json.JsonArray, i: Int): Double? =
    row.getOrNull(i)?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
        ?.takeIf { it.isFinite() && it > 0.0 }

// ===== 当日分时（v3.2）=====

/**
 * 一根分时点（v3.2）：那一分钟的**现价**，以及截至这一分钟的**累计**成交量 / **累计**成交额。
 * 接口给的是累计值，所以「这一分钟的量」要相邻两笔相减（见 [minuteVolumes]）。
 *
 * 实测（2026-11-24）A股 / 港股每行 4 段带成交额，美股 `usMinute` 只有 3 段**没有成交额**，
 * 所以 [cumAmount] 可空：没给就是没给，绝不填个 0 冒充「这一分钟零成交额」（那会把均价算成 0）。
 */
data class MinutePoint(
    val time: String,
    val minuteOfDay: Int,
    val price: Double,
    val cumVolume: Double,
    val cumAmount: Double?
)

/**
 * 一天的分时：接口给的交易日（yyyy-MM-dd，没给就是 null）、昨收（没给 null）、按时间升序的分时点。
 * [date] 必须带出来 —— 美股在我们实测的时刻（北京 11:49）返回的是 **20261123**，
 * 拿它当「今天的走势」画给用户就是撒谎。
 */
data class MinuteSeries(
    val date: String?,
    val prevClose: Double?,
    val points: List<MinutePoint>
) {
    val last get() = points.lastOrNull()
}

/**
 * 「这个标的没有分时数据」——和网络失败**分开**：界面要写的是两句不同的话，
 * 前者给「换一天 / 手动填现价」的说明，后者才给「↻ 重新取」。
 * 实测三条都落到这里：美股走 A股那个 minute/query 返回空壳 `["  0"]` + date 空；
 * 不存在的代码（sh999999）同样 `["  0"]`；端点大小写写错返回 `{"code":11,…}`。
 */
class NoMinuteDataException(message: String) : Exception(message)

/**
 * 分时端点按板块选（v3.2，2026-11-24 实测）：
 * A股 / 港股 / 场内基金 / 可转债共用 `minute/query`；**美股必须走大小写敏感的 `usMinute/query`**——
 * 小写 m 的 `usminute` 返回 `{"code":11,"msg":"Can't load controller:UsminuteController"}`，
 * 美股走 A股那个端点返回空壳 `["  0"]`，一条都画不出来。
 */
private const val MINUTE_URL = "https://web.ifzq.gtimg.cn/appstock/app/minute/query?code="
private const val US_MINUTE_URL = "https://web.ifzq.gtimg.cn/appstock/app/usMinute/query?code="

fun minuteUrl(key: String, board: Board): String =
    if (board == Board.US) US_MINUTE_URL + key else MINUTE_URL + key

/** "0930" → 570。不是 4 位数字、或时 / 分越界一律 null——`"  0"` 这种垃圾行就是这么丢掉的 */
fun hhmmToMinute(raw: String): Int? {
    val t = raw.trim()
    if (t.length != 4 || !t.all { it in '0'..'9' }) return null
    val h = t.substring(0, 2).toInt()
    val m = t.substring(2, 4).toInt()
    if (h !in 0..23 || m !in 0..59) return null
    return h * 60 + m
}

/** 570 → "09:30"（[hhmmToMinute] 的逆）。越界的分钟数原样写出来，不夹一个 09:30 冒充开盘 */
fun clockOfMinute(minute: Int): String {
    if (minute < 0 || minute > 23 * 60 + 59) return minute.toString()
    return String.format(java.util.Locale.US, "%02d:%02d", minute / 60, minute % 60)
}

/**
 * 从 qt 那一条行情数组里取昨收（索引 4，和 [parseQuote] 取的是同一个字段）。
 * 实测三市的昨收都在第 5 个字段：A股 `["1","贵州茅台","600519","1446.29","1439.00",…]`、
 * 港股 `["100","腾讯控股","00700","341.600","344.000",…]`、美股 `["delay","苹果","AAPL.OQ","349.08","342.56",…]`。
 * 拿不到 / 非正数返回 null，界面就把基线退回首笔价并写明口径（见 [com.qoder.tangping.domain.minuteBaseline]）。
 */
fun prevCloseOf(qtRow: List<String>?): Double? =
    qtRow?.getOrNull(4)?.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }

/** 分时接口里 `data.<key>.qt` 的取数：先按请求的 key 精确找，再退到「不是大盘状态、不是指数」的那一条 */
private fun prevCloseFromQt(node: kotlinx.serialization.json.JsonObject, key: String): Double? {
    val qt = node["qt"] as? kotlinx.serialization.json.JsonObject ?: return null
    prevCloseOf((qt[key] as? kotlinx.serialization.json.JsonArray)?.map { it.jsonPrimitive.contentOrNull ?: "" })
        ?.let { return it }
    qt.forEach { (k, v) ->
        if (k == "market" || k.startsWith("v_")) return@forEach   // 大盘状态行、指数行情，都不是这只标的
        val row = (v as? kotlinx.serialization.json.JsonArray)?.map { it.jsonPrimitive.contentOrNull ?: "" }
        prevCloseOf(row)?.let { return it }
    }
    return null
}

/**
 * 解析分时返回（v3.2）。真实形状（2026-11-24）：
 * `{"code":0,"data":{"sh600519":{"data":{"date":"20261124","data":["0930 1425.00 763 108727500.00",…]},
 * "qt":{"sh600519":[…88 项…]}}}}`，美股是 `usMinute` + 每行 3 段（无成交额）。
 *
 * 宽容但不出假数：3 / 4 段都认，港股行尾多出来的公司行动列忽略；
 * 时间不是 HHMM、价格 <= 0、量不是非负数的行**整行丢掉**（画半条假线比不画更坏）；
 * 同一分钟重复出现留后面那条（更接近最新快照），最后按时间升序；
 * 一行都不剩 → [NoMinuteDataException] 带中文原因，界面走「没有分时数据」那一态。纯函数，可单测。
 */
fun parseMinutes(text: String, key: String): Result<MinuteSeries> {
    val root = try {
        kotlinx.serialization.json.Json.parseToJsonElement(text)
    } catch (e: Exception) {
        return Result.failure(QuoteException("分时数据解析失败：${e.message}"))
    }
    val top = root as? kotlinx.serialization.json.JsonObject
        ?: return Result.failure(NoMinuteDataException("$key 的分时返回不是一个对象"))
    // 端点大小写写错时接口是 HTTP 200 + code 11，必须当成「没有分时」而不是「格式变了」
    val code = top["code"]?.jsonPrimitive?.contentOrNull
    if (code != null && code != "0") {
        val msg = top["msg"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        return Result.failure(
            NoMinuteDataException("分时接口没接受这次查询${msg?.let { "（$it）" } ?: "（code $code）"}，取不到 $key 的分时")
        )
    }
    val data = top["data"] as? kotlinx.serialization.json.JsonObject
        ?: return Result.failure(NoMinuteDataException("分时返回里没有 data 节点，取不到 $key 的分时"))
    val node = data[key] as? kotlinx.serialization.json.JsonObject
        ?: return Result.failure(
            NoMinuteDataException("分时返回里没有 $key 这一节（代码不在支持范围、已退市，或当天不是交易日）")
        )
    val inner = node["data"] as? kotlinx.serialization.json.JsonObject
        ?: return Result.failure(NoMinuteDataException("$key 的分时数据节点形状变了，读不出逐分钟成交"))

    val rawDate = inner["date"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    val rows = inner["data"] as? kotlinx.serialization.json.JsonArray
    val byMinute = LinkedHashMap<Int, MinutePoint>()
    rows?.forEach { el -> minutePointOf(el)?.let { byMinute[it.minuteOfDay] = it } }
    if (byMinute.isEmpty()) {
        val shell = rows?.firstOrNull()?.jsonPrimitive?.contentOrNull
        return Result.failure(
            NoMinuteDataException(
                "$key 这次没有分时数据" +
                        (if (shell != null && shell.isNotBlank()) "（接口只回了「${shell.take(12)}」这种空壳行）"
                        else "（接口一行逐分钟成交都没给）") +
                        "：非交易日、当天停牌，或美股代码走了 A股那个端点时会这样"
            )
        )
    }
    return Result.success(
        MinuteSeries(
            date = isoDateOfMinutes(rawDate),
            prevClose = prevCloseFromQt(node, key),
            points = byMinute.values.sortedBy { it.minuteOfDay }
        )
    )
}

/** 单行 → 分时点；任何一段不可信就整行丢弃（null），绝不用 0 兜出一个会画进图里的假点 */
private fun minutePointOf(el: kotlinx.serialization.json.JsonElement): MinutePoint? = runCatching {
    val cells = el.jsonPrimitive.contentOrNull?.split(' ')?.filter { it.isNotEmpty() } ?: return null
    if (cells.size < 3) return null
    val minute = hhmmToMinute(cells[0]) ?: return null
    val price = cells[1].toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val cumVolume = cells[2].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
    MinutePoint(
        time = clockOfMinute(minute),
        minuteOfDay = minute,
        price = price,
        cumVolume = cumVolume,
        // 美股没有成交额这一列；有但是脏值时也按「没有」处理，不冒充 0
        cumAmount = cells.getOrNull(3)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
    )
}.getOrNull()

/** `20261124` / `2026-11-24` → `2026-11-24`；认不出就 null，界面据此决定敢不敢说「今天」 */
fun isoDateOfMinutes(raw: String?): String? {
    val t = raw?.trim().orEmpty()
    if (t.length == 8 && t.all { it in '0'..'9' }) {
        return "${t.substring(0, 4)}-${t.substring(4, 6)}-${t.substring(6, 8)}"
    }
    if (t.length == 10 && t[4] == '-' && t[7] == '-' && t.filter { it in '0'..'9' }.length == 8) return t
    return null
}

/**
 * 累计成交量 → 每分钟增量（v3.2）。首笔的增量就是它自己（09:30 那行的累计 = 开盘那一分钟的量）。
 *
 * 累计值**倒退**时必须处理：换日、接口中途重置、脏数据都会让后一笔比前一笔小，
 * 差值就成了负数——量柱高度是 `v / max`，负数会把柱子画到基线以上去，甚至画出 NaN。
 * 所以倒退那分钟记 0（宁可少画一根，不编一个说不清的量），并把基准换成新的累计值往下算。
 */
fun minuteVolumes(points: List<MinutePoint>): List<Double> {
    if (points.isEmpty()) return emptyList()
    val out = ArrayList<Double>(points.size)
    var prev = 0.0
    points.forEach { p ->
        val cum = if (p.cumVolume.isFinite() && p.cumVolume > 0.0) p.cumVolume else 0.0
        out.add(if (cum >= prev) cum - prev else 0.0)
        prev = cum
    }
    return out
}

/**
 * 分时均价。[estimated] = true 说明这一列是**估出来的**（美股 `usMinute` 没有成交额），
 * 界面必须写「均价（估算）」，绝不能和 A股 / 港股那条真实均价混成一句话。
 * [unavailable] 非空表示这一列压根算不出来（无成交额、量额口径对不上），界面要写明原因而不是画一条错的线。
 */
data class MinuteAverage(
    val values: List<Double?>,
    val estimated: Boolean,
    val unavailable: String? = null
) {
    /** 读数用的一句话：到底是哪种口径 */
    val label get() = if (estimated) "均价（估算）" else "均价"
}

/**
 * 累计成交量那一列的**单位换算系数**：`累计成交量 × 这个数`才是和成交额同口径的成交量（股 / 张）。
 * 不乘回去，均价会差一到两个数量级——这是实测出来的，不是照抄文档：
 * 拿最后一天 `累计成交额 /（累计成交量 × k）` 和当时现价比，k 取下面的值时两者才对得上（2026-11-24）：
 * · sh600519 1438.78 vs 现价 1446.29、sz000001 1223.73 vs 12.28×100、sh510300 4.0637 vs 4.051 → 沪深主板 / 创业板 / ETF 的「手」= 100 股（份），k=100；
 * · sh688111 222.798 vs 222.06、sh688981 比值 0.9904 → 科创板直接给「股」，k=1；
 * · sh110099 比值 10.016、sz127045 10.03 → 可转债给「手」但 1 手 = 10 张，k=10；
 * · hk00700 比值 1.014、hk09988 1.023 → 港股给「股」，k=1；
 * · 美股 usMinute 没有成交额这一列，不参与换算（走估算分支）。
 */
fun minuteVolumeSharesFactor(board: Board): Double = when (board) {
    Board.STAR, Board.HK, Board.US -> 1.0
    Board.SH_BOND, Board.SZ_BOND -> 10.0
    else -> 100.0
}

/** 分时成交量副图 / 读数里那一格的短单位，跟着上面的实测口径走 */
fun minuteVolumeUnit(board: Board): String = when (board) {
    Board.STAR, Board.HK, Board.US -> "股"
    else -> "手"
}

/** 那一列短单位的完整说明（360dp 宽下另起一行写，不硬塞进单行标签里）；口径本身就是 1:1 时返回 null */
fun minuteVolumeUnitNote(board: Board): String? = when (board) {
    Board.STAR, Board.HK -> "接口这一列直接给的是「股」，和成交额同口径，均价没有再乘系数"
    Board.US -> null   // 美股走估算分支，额 / 量口径那句话单独写
    Board.SH_BOND, Board.SZ_BOND -> "接口给的是「手」，但可转债 1 手 = 10 张，算均价时按 10 换算回去"
    Board.SH_FUND, Board.SZ_FUND -> "接口给的是「手」，ETF / LOF 1 手 = 100 份，算均价时按 100 换算回去"
    else -> "接口给的是「手」，A股 1 手 = 100 股，算均价时按 100 换算回去"
}

/**
 * 均价口径（v3.2）：
 * · A股 / 港股返回里有累计成交额 → **均价 = 累计成交额 /（累计成交量 × [minuteVolumeSharesFactor]）**，
 *   就是行情软件那条均价线，真实；
 * · 美股 `usMinute` 只有 3 段（没有时间/价/量，没有额）→ 只能用「每分钟增量 × 该分钟现价」累计加权**估算**，
 *   界面必须带「（估算）」；
 * · 累计量为 0（刚开盘、全天停牌，实测 sh113050 就只有一行 `0930 144.967 0 0`）时给 null，
 *   界面断开或写「—」，绝不拿 0 除出一个 0 元均价；
 * · 单位换算万一哪天被接口改了，算出来的均价会整条飘出当日价格区间 → 加一道自检，
 *   离区间太远就整列作废并给出原因，宁可没有均价线也不画一条错的。
 */
fun minuteAverage(points: List<MinutePoint>, board: Board): MinuteAverage {
    if (points.isEmpty()) return MinuteAverage(emptyList(), false, "还没有分时数据，算不出均价")
    if (board == Board.US) return estimatedAverage(points)

    val factor = minuteVolumeSharesFactor(board)
    val raw = points.map { p ->
        val a = p.cumAmount ?: 0.0
        val v = p.cumVolume
        if (a > 0.0 && v > 0.0 && a.isFinite() && v.isFinite()) a / (v * factor) else null
    }
    if (raw.none { it != null }) {
        return MinuteAverage(
            points.map { null }, false,
            "接口这次没给成交额（成交量也全是 0），算不出真实均价——这里不拿估算值冒充"
        )
    }
    val prices = points.map { it.price }.filter { it.isFinite() && it > 0.0 }
    val lo = prices.minOrNull() ?: 0.0
    val hi = prices.maxOrNull() ?: 0.0
    val probe = raw.lastOrNull { it != null } ?: 0.0
    if (lo > 0.0 && (probe < lo * 0.5 || probe > hi * 2.0)) {
        return MinuteAverage(
            points.map { null }, false,
            "成交额 / 成交量算出来的均价落在当日价格区间外，接口这次的量、额口径对不上，宁可不画均价线"
        )
    }
    return MinuteAverage(raw, estimated = false)
}

/** 美股那种没有成交额的情况：只能按每分钟成交量加权估一条，明确标成估算 */
private fun estimatedAverage(points: List<MinutePoint>): MinuteAverage {
    val vols = minuteVolumes(points)
    var cumV = 0.0
    var cumPV = 0.0
    val out = ArrayList<Double?>(points.size)
    points.forEachIndexed { i, p ->
        val v = vols[i]
        if (v > 0.0 && p.price > 0.0 && p.price.isFinite()) {
            cumV += v
            cumPV += v * p.price
        }
        out.add(if (cumV > 0.0) cumPV / cumV else null)
    }
    val reason = if (out.none { it != null }) "全天每分钟成交量都是 0，连估算均价都加权不出来" else null
    return MinuteAverage(out, true, reason)
}

/** 行情查询：qt.gtimg.cn 一次可以带多个代码，返回 GBK 文本 */
object Quotes {
    private const val BASE = "https://qt.gtimg.cn/q="

    /** 日 K 线（前复权，320 根）：param=<key>,day,,,320,qfq */
    private const val KLINE =
        "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get?param=DAY_PARAM,day,,,320,qfq"

    /**
     * 走势页用的长序列（v3.1）：800 根 ≈ 三年多，「全部」这个周期才有意义。
     * 基准价那条链路仍然用 320 根的 [KLINE]，一个字都没改。
     * 实测（2026-11-24）：sh600519 → 801 行（2023-08-03 起）、usAAPL.OQ → 801 行（2023-09-15 起）。
     */
    private const val KLINE_LONG =
        "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get?param=DAY_PARAM,day,,,800,qfq"

    suspend fun fetch(input: String, market: StockMarket? = null): Result<Quote> =
        fetchAll(listOf(input), mapOf(input.trim() to market))[input.trim()]
            ?: Result.failure(QuoteException("没这个代码的行情"))

    /**
     * key = 去掉空格后的原始输入；value 成功，或带中文失败原因。
     * [markets] 是「代码 → 这条持仓标的的市场」，只用来消 6 位补零港股代码的歧义。
     */
    suspend fun fetchAll(
        inputs: List<String>,
        markets: Map<String, StockMarket?> = emptyMap()
    ): Map<String, Result<Quote>> =
        withContext(Dispatchers.IO) {
            val pairs = inputs.map { it.trim() to parseTicker(it, markets[it.trim()]) }
            val keys = pairs.mapNotNull { it.second?.key }.distinct()
            if (keys.isEmpty()) {
                return@withContext pairs.associate { (raw, _) ->
                    raw to Result.failure<Quote>(QuoteException("代码格式没认出来"))
                }
            }
            val body: String = try {
                request(keys)
            } catch (e: Exception) {
                val msg = if (e is java.io.IOException) "网络不通或行情服务超时，可以先手动填现价"
                else "查询失败：${e.message}"
                return@withContext pairs.associate { (raw, tk) ->
                    raw to Result.failure<Quote>(
                        if (tk == null) QuoteException("代码格式没认出来") else QuoteException(msg)
                    )
                }
            }
            pairs.associate { (raw, tk) ->
                raw to (tk?.let { parseQuote(body, it) }
                    ?: Result.failure<Quote>(QuoteException("代码格式没认出来")))
            }
        }

    private fun request(keys: List<String>): String {
        val conn = (URL(BASE + keys.joinToString(",")).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "Mozilla/5.0")
            setRequestProperty("Referer", "https://gu.qq.com/")
        }
        return try {
            val bytes = conn.inputStream.use { it.readBytes() }
            String(bytes, charset("GBK"))
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 取一批股票的日线（v2.4，用来算本周 / 本月 / 本年收益的基准价）。
     * 320 根日线足够回溯到去年年末；一次请求一只，失败的单独给原因，不影响其他持仓。
     */
    suspend fun fetchDailyBars(quotes: List<Quote>): Map<String, Result<List<DailyBar>>> =
        withContext(Dispatchers.IO) {
            val keys = quotes.map { klineKey(it) }.distinct()
            keys.associateWith { key ->
                try {
                    parseKline(requestKline(key), key)
                } catch (e: Exception) {
                    Result.failure(
                        QuoteException(
                            if (e is java.io.IOException) "网络不通或历史行情超时" else "取历史价格失败：${e.message}"
                        )
                    )
                }
            }
        }

    private fun requestKline(key: String, template: String = KLINE): String =
        getUrl(template.replace("DAY_PARAM", key))

    /** 同一个超时、同一组头、同样按 UTF-8 读（v3.2 起分时的 [requestMinute] 也走这里，不复制一份网络代码） */
    private fun getUrl(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 10000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "Mozilla/5.0")
            setRequestProperty("Referer", "https://gu.qq.com/")
        }
        return try {
            conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 取一只股票的日 K 线（v3.1，走势页用）：复用 [requestKline] 与 [klineKey]，
     * 所以美股同样带交易所后缀（后缀在行情快照的 code 字段里，不带后缀接口只回两根，画不出走势）。
     * 60 秒内重复打开同一只走 [TrendCache]（纯内存，不落盘），不重复发请求；
     * 失败给中文可操作原因，界面上「重试」即可，绝不画一条空曲线冒充数据。
     */
    suspend fun fetchCandles(q: Quote): Result<List<Candle>> = fetchCandles(klineKey(q))

    suspend fun fetchCandles(key: String): Result<List<Candle>> = withContext(Dispatchers.IO) {
        TrendCache.get(key)?.let { return@withContext Result.success(it) }
        try {
            val r = parseCandles(requestKline(key, KLINE_LONG), key)
            r.getOrNull()?.let { TrendCache.put(key, it) }
            r
        } catch (e: Exception) {
            Result.failure(
                QuoteException(
                    if (e is java.io.IOException)
                        "网络不通或历史行情超时，走势需要联网看；可以过一会儿点「↻ 重新取」，或先回资产页刷新现价"
                    else "取日 K 线失败：${e.message}"
                )
            )
        }
    }

    /**
     * 取一只股票的**当日分时**（v3.2，走势页默认落在这里）：
     * 端点按板块选（[minuteUrl]，美股必须走大小写敏感的 `usMinute`），
     * key 复用 [klineKey]，所以美股同样带交易所后缀（实测 `usAAPL.OQ` 与 `usAAPL` 都能取到 391 笔）。
     *
     * 缓存仍然只在内存（[MinuteCache]，30 秒），一个字节都不落盘；
     * 网络失败 / 确实没有分时数据是两种失败类型，界面分开写，两条都给「↻ 重新取」这条退路。
     */
    suspend fun fetchMinutes(q: Quote): Result<MinuteSeries> = fetchMinutes(klineKey(q), q.board)

    suspend fun fetchMinutes(key: String, board: Board): Result<MinuteSeries> = withContext(Dispatchers.IO) {
        MinuteCache.get(key)?.let { return@withContext Result.success(it) }
        try {
            val r = parseMinutes(getUrl(minuteUrl(key, board)), key)
            r.getOrNull()?.let { MinuteCache.put(key, it) }
            r
        } catch (e: Exception) {
            Result.failure(
                QuoteException(
                    if (e is java.io.IOException)
                        "网络不通或分时接口超时，当日走势需要联网看；点「↻ 重新取」再试一次"
                    else "取分时数据失败：${e.message}"
                )
            )
        }
    }
}
