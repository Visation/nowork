package com.qoder.tangping.ui

import com.qoder.tangping.data.StockMarket
import com.qoder.tangping.domain.Board
import com.qoder.tangping.domain.publicPrice
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs

/**
 * 金额的**展示**格式，纯 Kotlin 逻辑（只读 [Privacy] 这一个快照状态），JVM 单测可直接调用。
 *
 * ## v4.0 口径：计算不舍入，展示统一三位小数
 *
 * 用户原话是「数字部分四舍五入留三位小数」+「计算的时候不省略，只是在展示的时候忽略单位，
 * 数字部分留小数三位」。拆成两条硬规则：
 *
 * 1. **舍入只发生在本文件这一层。** domain 里所有测算 / 汇总 / 收益 / 轴与几何都是双精度全精度，
 *    一旦为了显示提前舍入，误差会顺着「先舍再求和」「先舍再算比例」一路放大，
 *    最后连「各市场之和 == 类目合计」这种不变式都保不住。所以本文件只吃结果，不参与计算。
 * 2. **「忽略单位」= 单位不影响保留几位。** 元 / 万 / 亿 / 原币，数字部分一律
 *    HALF_UP 固定三位小数，单位只是后面那个后缀。
 *
 * 固定三位（末尾 0 保留，不是「最多三位」）是刻意的：同一列里每一行的小数点都落在同一列上，
 * 逐年表、报表长图、图表刻度这些成列的数字不用逐行找小数点就能比大小。
 *
 * ## 什么时候**不**用固定三位（分档）
 *
 * 成列才需要定长。散在句子里的数字（「1,000.000 股」「3.000 年后」「差了 1.500 倍」）定长只会
 * 多一截没人读的尾数，所以按语义分档，各自走各自的出口，全部仍在本文件里：
 *
 * | 档 | 类别 | 口径 | 出口 |
 * | --- | --- | --- | --- |
 * | A | 金额 | 定长 3 位 + 千分位 | [wan] / [yuan] / [amountNum] / [signedWan]（不变） |
 * | B | 百分比 | 定长 2 位 | [pct] / [signedPct] |
 * | C | 股数 | 至多 2 位去尾零 | [sharesText] |
 * | D | 年限 | 至多 1 位去尾零 | [yearsText] |
 * | E | 倍数 | 至多 2 位去尾零 | [multipleText] |
 * | F | 配置比率 | 至多 2 位去尾零 | [ratioText] |
 * | G | 单价 / 每股成本 / 现价 | 委托 [publicPrice]（板块位数 + 去尾零、无千分位） | [unitPriceText] |
 * | H | 行情价 | [publicPrice] | 不变 |
 * | I | 输入框回填 | 原精度 | [numText]（不变） |
 *
 * 位数只减不增 —— 每一档的字符串都比原来短或一样长，所以不会新增截断风险。
 * 同一个数在同一屏只允许一种写法：单价一律走 G 档，哪怕因此放弃千分位。
 *
 * ## 为什么走 BigDecimal 而不是直接 DecimalFormat.format(double)
 *
 * `1.2345` 这个 double 的二进制真值是 `1.2344999999999999307289…`，直接喂给 DecimalFormat，
 * HALF_UP 会去看**二进制真值**，于是 1.2345 → 1.234、9.9995 → 9.999 —— 用户读着就是「说好的
 * 四舍五入呢」。`BigDecimal.valueOf(v)` 走的是 `Double.toString`，拿到的正是「这个数写出来是
 * 什么」，再 HALF_UP 到三位，`1.2345 → 1.235`、`9.9995 → 10.000` 才对得上预期。
 * 顺带也治好了 `0.30000000000000004` 那种浮点尾巴。
 *
 * ## v2.7 口径不变
 *
 * 金额类函数在「隐藏金额」打开时统一返回掩码，**百分比函数不受影响**；
 * 金额文本只从 [Privacy.amount] 这一个出口走，别处不许自己拼。
 *
 * ## 历史教训（别再犯）
 *
 * 早期 wan() 用 `trimEnd('.', '0')` 去掉多余的 .0，结果把 650 万剪成 65 万、1000 万剪成「1,万」——
 * 只能去掉补出来的小数，不能把有效数字也吃掉。v4.0 起小数位是定长的、末尾 0 本来就要留着，
 * 这个坑从根上不存在了，`dropDotZero` 也随之删掉。
 * 另一个坑是 `DecimalFormat` 默认 HALF_EVEN（银行家舍入），必须显式设成 HALF_UP，
 * 否则「四舍五入」在 .5 那一档会朝偶数劈叉。
 */
// 固定用 1,000.000 这套分隔符：换语言的系统不会把显示格式带跑，单测也好断言
private val symbols = DecimalFormatSymbols(Locale.US)

/** 取不到数（NaN / 无穷）时的占位，沿用页面上「没有这笔数」一直用的那个破折号 */
private const val NO_NUMBER = "—"

/**
 * 0..8 位小数的千分位格式器，一次建好复用。
 * 图表每帧要格式化几十个刻度、报表长图要格式化上百行，每次调用现造 DecimalFormat 太浪费；
 * 全部显式 HALF_UP，不让默认的 HALF_EVEN 溜进来。
 */
private val formatters: Array<DecimalFormat> = Array(9) { d ->
    DecimalFormat(if (d == 0) "#,##0" else "#,##0." + "0".repeat(d), symbols)
        .apply { roundingMode = RoundingMode.HALF_UP }
}

/** 展示口径的那一档：固定三位 */
private const val DISPLAY_DIGITS = 3

/** 百分比那一档：定长两位。进度 / 占比 / 涨跌幅读两位就够，三位只是多一截没人看的尾数 */
private const val PCT_DIGITS = 2

/**
 * 展示用数字：HALF_UP 固定三位小数，不带单位、不带掩码（要不要掩码由调用方决定）。
 *
 * 金额类（[wan] / [yuan] / [amountNum] / [signedWan]）走它，成列的数字靠定长对齐小数点。
 * 股数 / 年限 / 倍数 / 比率 / 单价这些散在句子里的数字**别**再走它，各有各的档位出口。
 * **不要**拿它去回填输入框，那是 [numText] 的活：输入框里塞「100.000」既难改，
 * 又容易把用户自己填的四位以上精度当成显示值。
 */
fun displayNum(v: Double, digits: Int = DISPLAY_DIGITS): String {
    if (!v.isFinite()) return NO_NUMBER
    val d = digits.coerceIn(0, formatters.lastIndex)
    // 先在十进制上把该舍的舍掉，再交给 DecimalFormat 只做千分位（此时位数已经对上了）
    val scaled = BigDecimal.valueOf(v).setScale(d, RoundingMode.HALF_UP)
    return formatters[d].format(scaled)
}

/**
 * 「至多 N 位小数」：先 HALF_UP 舍到 N 位，再**只**去掉小数部分的尾随 0，整数不出现小数点。
 *
 * 顺序不能颠倒，也**不能**对整串无脑 `trimEnd('0')` —— v2.7 的 wan() 就是这么把 650 万剪成
 * 65 万、1000 万剪成「1,万」的。这里先确认串里真有小数点才动手，而 `formatters` 的 pattern
 * 带小数点时一定会输出它，所以整数位永远碰不到；千分位由 DecimalFormat 负责，不受影响。
 */
private fun atMostDigits(v: Double, digits: Int): String {
    if (!v.isFinite()) return NO_NUMBER
    val d = digits.coerceIn(0, formatters.lastIndex)
    val s = formatters[d].format(BigDecimal.valueOf(v).setScale(d, RoundingMode.HALF_UP))
    if (d == 0 || !s.contains('.')) return s
    return s.trimEnd('0').trimEnd('.')
}

/** C 档 · 股数：至多 2 位去尾零（`1,000.000 股` → `1,000 股`，`100.500 股` → `100.5 股`） */
fun sharesText(v: Double): String = atMostDigits(v, 2)

/** D 档 · 年限：至多 1 位去尾零（`3.000 年后` → `3 年后`，半年期 `0.5 年` 留着） */
fun yearsText(v: Double): String = atMostDigits(v, 1)

/** E 档 · 倍数：至多 2 位去尾零（`1.500 倍` → `1.5 倍`） */
fun multipleText(v: Double): String = atMostDigits(v, 2)

/** F 档 · 配置比率：至多 2 位去尾零（通胀率 `2.500%` → `2.5%`） */
fun ratioText(v: Double): String = atMostDigits(v, 2)

/**
 * G 档 · 单价 / 每股成本 / 现价：**委托** [publicPrice]，不自己重写舍入与格式化。
 *
 * 为什么不自己写：`displayNum` 走 `BigDecimal.valueOf`（十进制字面量 HALF_UP、**带千分位**），
 * `publicPrice` 走 `String.format`（double 二进制真值 HALF_UP、**无千分位**）。自己重写的话
 * `1234.5` 会变成 `1,234.5`，和行情卡上那个 `1234.5` 对不上，同一个现价就又多了种写法；
 * `x.xx5` 这类值上两边还可能差一位。委托过去就天然逐字一致。
 * 行情价是**公开数据**，本来也不套金额掩码，所以这里不加掩码。
 *
 * @param board 这条持仓解析出来的板块；解析不出（代码为空或认不出来）时传 null
 * @param market `board == null` 时的兜底：港股报 3 位，其余 2 位（与 `priceDigitsFor` 同口径）
 */
fun unitPriceText(v: Double, board: Board?, market: StockMarket? = null): String {
    val s = if (board != null) publicPrice(v, board)
    else publicPrice(v, if (market == StockMarket.HK_SHARE) 3 else 2)
    // publicPrice 是对**整串**裁尾零，负值舍到 0 时会留下 "-0.00" → "-0." → "-0"，
    // 而 A~F 档走 BigDecimal 都是写 0；G 档这一处不规整，同一屏就出现 "-0" 和 "0" 两种写法
    return if (s == "-0") "0" else s
}

/** 金额（元）：v4.0 起是四舍五入三位小数。这里以前是 `.toLong()`，1234.5678 会被截成 1234 */
fun yuan(v: Double): String = Privacy.amount(displayNum(v))

/**
 * 自适应 万 / 亿。换算只是「除 1e4 / 1e8 再贴个单位」，除完照样保留三位小数，
 * 不会因为换了单位就把精度砍成一位 —— 这就是「展示的时候忽略单位」。
 */
fun wan(v: Double): String {
    if (Privacy.hideAmounts) return Privacy.MASK
    if (!v.isFinite()) return NO_NUMBER
    val a = abs(v)
    return when {
        a >= 1e8 -> displayNum(v / 1e8) + "亿"
        a >= 1e4 -> displayNum(v / 1e4) + "万"
        else -> displayNum(v) + "元"
    }
}

/**
 * 比例（0.523 → 52.30%）。`digits` 参数保留原语义：`digits == 0` 仍然是整数百分比
 * （「完成度 100%」这种地方要的就是不带小数点的），其余档位照传入的位数走，默认两位。
 * 百分比不受「隐藏金额」影响（v2.7 口径）。
 */
fun pct(v: Double, digits: Int = PCT_DIGITS): String {
    // 先乘 100 再判有限：v 接近 Double.MAX_VALUE 时 v * 100 会溢出成 ∞，
    // 这时候要出占位符，不能拼出「—%」这种半截占位
    val p = v * 100.0
    return if (p.isFinite()) displayNum(p, digits) + "%" else NO_NUMBER
}

/** 涨跌幅：v 已经是百分数（如 1.23 → +1.23%）。没有 `digits` 参数，调用点一律吃两位定长 */
fun signedPct(v: Double): String {
    if (!v.isFinite()) return NO_NUMBER
    val s = displayNum(abs(v), PCT_DIGITS)
    // 符号按**舍入后**的数值判定：-0.001 舍成 0.00 之后不能还留着负号（"-0.00%" 读着像跌了），
    // 舍成 0 就是没涨跌，不带符号 —— 与走势页坐标轴上那一格 "0.00%" 同一写法
    return if (s.none { it in '1'..'9' }) s + "%" else (if (v >= 0) "+" else "-") + s + "%"
}

/**
 * 带正负号的「万/亿」，图表上直接标在柱子旁边的盈亏数字用。
 * 符号在这里加、金额仍只经 [wan] 一个口子出掩码 —— 隐藏金额时得到 `+••••`，
 * 但配套的百分比走 [signedPct] 不受影响（v2.7 口径）。
 */
fun signedWan(v: Double): String =
    if (!v.isFinite()) NO_NUMBER else (if (v >= 0) "+" else "−") + wan(abs(v))

/** 不带单位的金额数字（原币金额、股数 × 现价那种）：掩码只经 [Privacy.amount] 这一个出口 */
fun amountNum(v: Double): String = Privacy.amount(displayNum(v))

/**
 * **输入框回填专用**，保持原精度：整数不给小数点，小数原样吐出来。
 * 这里刻意**不**套三位小数 —— 用户在 [Common.kt] 的 NumField 里填 1234.56789，
 * 回填成「1234.568」就等于偷偷改了他的数；显示出来的地方一律走 [displayNum] / [amountNum]。
 */
fun numText(v: Double): String =
    if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()

fun parseNum(s: String): Double = s.toDoubleOrNull() ?: 0.0
