package com.qoder.tangping.ui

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
 * 2. **「忽略单位」= 单位不影响保留几位。** 元 / 万 / 亿 / 原币 / 百分比，数字部分一律
 *    HALF_UP 固定三位小数，单位只是后面那个后缀。
 *
 * 固定三位（末尾 0 保留，不是「最多三位」）是刻意的：同一列里每一行的小数点都落在同一列上，
 * 逐年表、报表长图、图表刻度这些成列的数字不用逐行找小数点就能比大小。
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

/**
 * 展示用数字：HALF_UP 固定三位小数，不带单位、不带掩码（要不要掩码由调用方决定）。
 *
 * 股数 / 年限 / 单价这类**非金额**数字也走它 —— 用户要的是「凡是展示出来的数字」同一个口径。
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
 * 比例（0.523 → 52.300%）。`digits` 参数保留原语义：`digits == 0` 仍然是整数百分比
 * （「完成度 100%」这种地方要的就是不带小数点的），其余档位照传入的位数走，默认三位。
 * 百分比不受「隐藏金额」影响（v2.7 口径）。
 */
fun pct(v: Double, digits: Int = DISPLAY_DIGITS): String {
    // 先乘 100 再判有限：v 接近 Double.MAX_VALUE 时 v * 100 会溢出成 ∞，
    // 这时候要出占位符，不能拼出「—%」这种半截占位
    val p = v * 100.0
    return if (p.isFinite()) displayNum(p, digits) + "%" else NO_NUMBER
}

/** 涨跌幅：v 已经是百分数（如 1.23 → +1.230%） */
fun signedPct(v: Double): String =
    if (!v.isFinite()) NO_NUMBER else (if (v >= 0) "+" else "-") + displayNum(abs(v)) + "%"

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
