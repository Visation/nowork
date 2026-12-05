package com.qoder.tangping.ui

import com.qoder.tangping.data.CityTarget
import com.qoder.tangping.data.Settings
import com.qoder.tangping.data.StockMarket
import com.qoder.tangping.domain.Board
import com.qoder.tangping.domain.publicPrice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 金额 / 数字的**展示**格式回归。
 *
 * v4.0 口径（用户原话「数字部分四舍五入留三位小数」「计算的时候不省略，只是在展示的时候忽略单位，
 * 数字部分留小数三位」）：元 / 万 / 亿 / 原币全部走同一个「HALF_UP 固定三位小数」，
 * 末尾 0 保留；舍入只发生在这层，domain 里那些双精度数值一位都不许动。
 *
 * 之后按语义分档：金额仍是定长三位（A 档），百分比改两位（B 档），股数 / 年限 / 倍数 / 比率改成
 * 「至多 N 位去尾零」（C~F 档），单价委托 `publicPrice`（G 档）。成列的数字靠定长对齐小数点，
 * 散在句子里的数字定长只会多一截没人读的尾数。
 *
 * 历史教训照旧钉住：早期 wan() 用 `trimEnd('.', '0')` 把 650 万剪成 65 万、1000 万剪成「1,万」——
 * 金额档小数位是定长的，末尾 0 本来就要留着，那个坑从根上没了；而 C~F 档的去尾零**只**动小数部分，
 * 整数位不许碰，见 [trailingZeroTrimNeverEatsIntegerDigits]。
 */
class FormatTest {

    @After
    fun resetPrivacy() {
        Privacy.hideAmounts = false
    }

    // ===== 1. 万 / 亿两档：换算只换单位，不砍精度 =====

    @Test
    fun wanKeepsSignificantTrailingZeros() {
        assertEquals("650.000万", wan(6_500_000.0))
        assertEquals("1,000.000万", wan(10_000_000.0))
        assertEquals("6,500.000万", wan(65_000_000.0))
        assertEquals("65.000万", wan(650_000.0))
        assertEquals("1.000亿", wan(100_000_000.0))
        assertEquals("10.000亿", wan(1_000_000_000.0))
    }

    @Test
    fun wanStillDropsThePaddedDecimal() {
        assertEquals("523.400万", wan(5_234_000.0))
        assertEquals("1.235亿", wan(123_456_789.0))
        assertEquals("3,500.000元", wan(3_500.0))
        assertEquals("-650.000万", wan(-6_500_000.0))
        assertEquals("0.000元", wan(0.0))
    }

    /** 每个城市预设的躺平金额都是整万的，最容易被老的 trimEnd 吃掉一位 */
    @Test
    fun everyCityTargetRoundsToAFullNumberOfWan() {
        Settings.defaultCityTargets().forEach { ct: CityTarget ->
            val shown = wan(ct.amount)
            // v4.0 起小数位是定长三位，「去掉单位 + 去掉千分位逗号」剩下的就是完整的数，
            // 直接按数值比：显示必须和 amount / 1e4 对上，一位有效数字都不许被吃掉
            val digits = shown.dropLast(1).replace(",", "").toDouble()
            assertEquals("${ct.name} 显示被截短了", ct.amount / 10_000.0, digits, 0.001)
        }
    }

    // ===== 2. 百分比：默认档是两位，digits == 0 仍是整数百分比 =====

    @Test
    fun percentHelpers() {
        assertEquals("52.30%", pct(0.523))
        assertEquals("+30.00%", signedPct(30.0))
        assertEquals("-25.00%", signedPct(-25.0))
        // digits 参数语义没变：0 这一档照旧不带小数点
        assertEquals("52%", pct(0.523, digits = 0))
        assertEquals("100%", pct(1.0, digits = 0))
        // 传别的位数就按别的位数给，不是「非 0 一律一位」
        assertEquals("52.30%", pct(0.523, digits = 2))
        assertEquals("50%", pct(0.5, digits = 0))
        // 超出档位就夹到最宽那一档，不能崩也不能吐科学计数法
        assertEquals("1.00000000", displayNum(1.0, digits = 99))
        assertFalse(displayNum(1.0, digits = 99).contains("E"))
    }

    /**
     * 负值舍到 0 之后不能还留着负号：`-0.001` 舍成 `0.00`，写成 `-0.00%` 读着像跌了；
     * 走势页坐标轴那一格本来就是 `0.00%`，同一屏不该出现两种写法。
     */
    @Test
    fun signedPctNeverShowsNegativeZero() {
        // 舍入后才变成 0 的负数（不是 -0.0 本身）：两位定长下 |v| < 0.005 全落在这一格
        listOf(
            -0.0001, -0.0004, -0.0004999, -0.0005, -0.001, -0.004, -0.004999,
            -1e-9, -1e-300, -Double.MIN_VALUE
        ).forEach { assertEquals("signedPct($it)", "0.00%", signedPct(it)) }
        // 负零本身与正零同形，都不带符号
        assertEquals("0.00%", signedPct(-0.0))
        assertEquals("0.00%", signedPct(0.0))
        // 舍入后不是 0 的负数照常带负号，规整不能把符号吃掉（-0.005 刚好进位成 -0.01%）
        assertEquals("-0.01%", signedPct(-0.005))
        assertEquals("-0.01%", signedPct(-0.01))
        assertEquals("-1.25%", signedPct(-1.25))
        assertEquals("-1,234.50%", signedPct(-1234.5))
        // 正值照旧带 + 号
        assertEquals("+0.01%", signedPct(0.005))
        assertEquals("+30.00%", signedPct(30.0))
    }

    // ===== 3. v4.0 新增：金额档固定三位 =====

    @Test
    fun displayAlwaysCarriesThreeDecimals() {
        assertEquals("0.000", displayNum(0.0))
        assertEquals("100.000", displayNum(100.0))
        assertEquals("1.200", displayNum(1.2))
        assertEquals("1,234.000", displayNum(1234.0))
        assertEquals("1,234.568", displayNum(1234.5678))
        // 单位不影响保留几位（这就是「展示的时候忽略单位」）
        assertEquals("1.200万", wan(12_000.0))
        assertEquals("2.345亿", wan(234_500_000.0))
        assertEquals("1,234.000元", wan(1234.0))
        // 百分比另归 B 档（两位），见 percentHelpers
        assertEquals("2.345", amountNum(2.3452))
    }

    /** 浮点尾巴不能再露出来：0.1 + 0.2 这种数显示成 0.300，而不是 0.30000000000000004 */
    @Test
    fun floatTailIsNotShownToTheUser() {
        val v = 0.1 + 0.2
        assertNotEquals("前提：双精度本身确实带尾巴", "0.3", v.toString())
        assertEquals("0.300", displayNum(v))
        assertEquals("30.00%", pct(v))
    }

    // ===== 4. HALF_UP 边界（含负数与刚好进位） =====

    @Test
    fun halfUpBoundaries() {
        assertEquals("0.001", displayNum(0.0005))          // 刚好一半 → 进
        assertEquals("-0.001", displayNum(-0.0005))        // 负数按绝对值进，不是朝零截
        assertEquals("1.235", displayNum(1.2345))          // 二进制真值是 1.23449…，直接喂 DecimalFormat 会得 1.234
        assertEquals("-1.235", displayNum(-1.2345))
        assertEquals("10.000", displayNum(9.9995))         // 连续进位要一路进到整数位
        assertEquals("-10.000", displayNum(-9.9995))
        assertEquals("1,000.000", displayNum(999.9995))    // 进位把千分位档位也顶上去
        assertEquals("0.013", displayNum(0.0125))   // 十进制的 0.0125 在第三位之后正好是 5 → 进
        assertEquals("0.013", displayNum(0.01250001))
        assertEquals("0.012", displayNum(0.01249999))
        // 元档：以前是 `.toLong()` 截断，1234.5678 会掉成 1234
        assertEquals("1,234.568元", wan(1234.5678))
        assertEquals("1,234.568", yuan(1234.5678))
        assertEquals("0.500元", wan(0.5))
        assertEquals("-0.500元", wan(-0.5))
    }

    /** 万 / 亿两档换算完仍然要三位，且换算本身不引入额外舍入误差 */
    @Test
    fun unitConversionKeepsThreeDecimals() {
        assertEquals("1.235万", wan(12_345.678))
        assertEquals("12.346万", wan(123_456.78))
        assertEquals("1.235亿", wan(123_456_789.0))
        assertEquals("12.346亿", wan(1_234_567_890.0))
        // 临界点：刚好 1 万 / 刚好 1 亿都换成大单位，不是留在小单位上写一长串
        assertEquals("1.000万", wan(10_000.0))
        assertEquals("1.000亿", wan(100_000_000.0))
        assertEquals("9,999.999元", wan(9_999.9994))
    }

    // ===== 5. 掩码口径一个字没动（v2.7） =====

    @Test
    fun maskingStillCoversAmountsOnly() {
        Privacy.hideAmounts = true
        assertEquals(Privacy.MASK, wan(6_500_000.0))
        assertEquals(Privacy.MASK, yuan(1234.5678))
        assertEquals(Privacy.MASK, amountNum(1234.5678))
        assertEquals(Privacy.MASK, wan(9.9995))
        // 百分比不受掩码影响，而且是两位
        assertEquals("52.30%", pct(0.523))
        assertEquals("+20.00%", signedPct(20.0))
        // 符号在外面自己加，金额那半边走 wan 的唯一出口
        assertEquals("+" + Privacy.MASK, signedWan(12_000.0))
        assertEquals("−" + Privacy.MASK, signedWan(-12_000.0))
        assertNotEquals("公开数字不该被掩", Privacy.MASK, displayNum(1234.5678))
    }

    @Test
    fun signedWanKeepsSignAndUnit() {
        Privacy.hideAmounts = false
        assertEquals("+1.200万", signedWan(12_000.0))
        assertEquals("−1.200万", signedWan(-12_000.0))
        assertEquals("+2.345亿", signedWan(234_500_000.0))
        assertEquals("+999.000元", signedWan(999.0))
    }

    // ===== 6. 输入回填与显示分开：numText 一个字节都没改 =====

    @Test
    fun numberFieldRoundTrip() {
        assertEquals("650", numText(650.0))
        assertEquals(650.0, parseNum(numText(650.0)), 0.0)
        assertEquals(0.0, parseNum(""), 0.0)
    }

    /**
     * 输入框回填必须保住用户填的精度：填 1234.56789 回填成「1234.568」等于偷偷改了人家的数，
     * 所以 numText 不套三位小数，只有展示走 displayNum。
     */
    @Test
    fun inputBackfillKeepsFullPrecisionWhileDisplayRounds() {
        val v = 1234.56789
        assertEquals("1234.56789", numText(v))
        assertEquals("1,234.568", displayNum(v))
        assertEquals(1234.56789, parseNum(numText(v)), 0.0)
        // 整数的话输入框不该冒出小数点
        assertEquals("100", numText(100.0))
        assertEquals("100.000", displayNum(100.0))
    }

    // ===== 7. 舍入只发生在展示这一层，计算一位都不丢 =====

    /**
     * 「先舍再加」和「先加再舍」结果不同 —— 本文件必须站在后者这一边。
     * 三笔 0.0005：domain 求和是 0.0015，展示才四舍五入成 0.002；
     * 要是让展示层提前舍到 0.001，再求和就成了 0.003，那就是把计算也改了。
     */
    @Test
    fun roundingHappensOnlyAtDisplayTime() {
        val each = 0.0005
        val sum = each + each + each
        assertEquals("0.002", displayNum(sum))
        assertEquals("先舍再加就变成 0.003，说明舍入没漏进计算层",
                0.0015, sum, 1e-12)
        // 格式化是个纯读操作，不会把传进去的数值改掉
        val before = 1234.5678
        wan(before); yuan(before); pct(before); amountNum(before); displayNum(before)
        assertEquals(1234.5678, before, 0.0)
        // 反复格式化同一个数不会累加误差
        val again = 1.2345
        repeat(5) { assertEquals("1.235", displayNum(again)) }
        assertEquals(1.2345, again, 0.0)
    }

    /**
     * 大数和小数都只能改显示，不能改数值本身。
     * 这里刻意用 1e8 / 1e4 换算前后各比一次：换算完再乘回来必须还是原来那个 double。
     */
    @Test
    fun bigAndSmallValuesSurviveDisplay() {
        val big = 123_456_789.1234
        assertEquals("1.235亿", wan(big))
        assertEquals(big, (big / 1e8) * 1e8, 1e-6)
        val tiny = 1e-9
        assertEquals("0.000元", wan(tiny))
        assertEquals("0.000", displayNum(tiny))
        // 展示把 tiny 舍成 0，但原数还是那个 tiny：舍入没写回任何状态
        assertEquals(1e-9, tiny, 0.0)
    }

    // ===== 8. 脏数不许崩，也不许编一个看起来很像的数出来 =====

    @Test
    fun nonFiniteNumbersDoNotCrash() {
        listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach { v ->
            assertEquals("NaN / 无穷都写占位符而不是假数字：$v", "—", wan(v))
            assertEquals("—", yuan(v))
            assertEquals("—", amountNum(v))
            assertEquals("—", displayNum(v))
            assertEquals("—", pct(v))
            assertEquals("—", signedPct(v))
            assertEquals("—", signedWan(v))
        }
        // 掩码优先：隐藏金额时非有限的金额一样是掩码，不能把「—」当成泄露
        Privacy.hideAmounts = true
        assertEquals(Privacy.MASK, wan(Double.NaN))
        assertEquals(Privacy.MASK, amountNum(Double.NaN))
        assertEquals("—", pct(Double.NaN))
    }

    /** 极大的数不许崩、也不许带着一堆没有意义的小数位冒充精度 */
    @Test
    fun hugeValuesDoNotCrash() {
        val huge = Double.MAX_VALUE
        val shown = displayNum(huge)
        assertTrue("该有千分位：$shown", shown.contains(","))
        assertTrue("不该短到把数吃掉", shown.length > 300)
        assertFalse("不该出现科学计数法", shown.contains("E"))
        // 亿档只是除以 1e8，位数照样是三位，不崩不出科学计数法
        assertEquals("10,000,000,000.000亿", wan(1e18))
        assertTrue(wan(Double.MAX_VALUE).endsWith("亿"))
        assertFalse(wan(Double.MAX_VALUE).contains("E"))
        // pct 要先乘 100，MAX_VALUE 会把它顶成 ∞ —— 那也得是占位符，不能是 "—%" 这种半截
        assertEquals("—", pct(Double.MAX_VALUE))
        // signedPct 不再乘 100，所以它只会得到一长串真实数字：不崩、不科学计数法、照样两位
        val sp = signedPct(Double.MAX_VALUE)
        assertTrue(sp.startsWith("+") && sp.endsWith("%") && !sp.contains("E"))
        assertTrue("小数位照样两位：$sp", sp.endsWith(".00%"))
    }

    /** 负的零不该写成 "-0.000" —— 页面上读着像欠了钱 */
    @Test
    fun negativeZeroIsPlainZero() {
        assertEquals("0.000", displayNum(-0.0))
        assertEquals("0.000元", wan(-0.0))
    }

    // ===== 9. C / D / E / F 档：至多 N 位去尾零 =====

    @Test
    fun sharesTierKeepsAtMostTwoDecimals() {
        assertEquals("1,000", sharesText(1000.0))
        assertEquals("100.5", sharesText(100.5))
        assertEquals("0.5", sharesText(0.5))
        assertEquals("1,234.57", sharesText(1234.5678))
        assertEquals("0", sharesText(0.0))
    }

    @Test
    fun yearsTierKeepsAtMostOneDecimal() {
        assertEquals("3", yearsText(3.0))
        assertEquals("0.5", yearsText(0.5))
        // 1.25 在一位上正好是一半 → HALF_UP 进位，不是银行家舍入的 1.2
        assertEquals("1.3", yearsText(1.25))
        assertEquals("0", yearsText(0.0))
    }

    @Test
    fun multipleTierKeepsAtMostTwoDecimals() {
        assertEquals("1.5", multipleText(1.5))
        assertEquals("2", multipleText(2.0))
        assertEquals("12.35", multipleText(12.3456))
    }

    @Test
    fun ratioTierKeepsAtMostTwoDecimals() {
        assertEquals("2.5", ratioText(2.5))
        assertEquals("2.55", ratioText(2.55))
        assertEquals("3", ratioText(3.0))
    }

    /**
     * 去尾零**只**许动小数部分。v2.7 的 wan() 就是拿 `trimEnd('.', '0')` 剪整串，
     * 把 650 万剪成 65 万、1000 万剪成「1,万」的 —— 整数位的 0 一个都不许少。
     */
    @Test
    fun trailingZeroTrimNeverEatsIntegerDigits() {
        assertEquals("650", sharesText(650.0))
        assertEquals("1,000", sharesText(1000.0))
        assertEquals("1,000,000", sharesText(1e6))
        assertEquals("10", yearsText(10.0))
        assertEquals("100", multipleText(100.0))
        // 全 0 的小数部分要连小数点一起收掉，不能留个孤零零的「1,000.」
        assertFalse(sharesText(1000.0).endsWith("."))
        assertFalse(yearsText(10.0).endsWith("."))
        // 极大的数不崩、不出科学计数法
        val huge = sharesText(Double.MAX_VALUE)
        assertTrue("不该短到把数吃掉：$huge", huge.length > 300)
        assertFalse("不该出现科学计数法：$huge", huge.contains("E"))
        assertFalse("不该出现科学计数法：$huge", huge.contains("e"))
        // 负数按绝对值进位
        assertEquals("-1.3", yearsText(-1.25))
    }

    /** C~F 档的脏数口径与金额档一致：非有限给占位符，负零写成 0 */
    @Test
    fun variableTiersHandleDirtyNumbers() {
        listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach { v ->
            assertEquals("—", sharesText(v))
            assertEquals("—", yearsText(v))
            assertEquals("—", multipleText(v))
            assertEquals("—", ratioText(v))
        }
        assertEquals("0", sharesText(-0.0))
        assertEquals("0", yearsText(-0.0))
    }

    // ===== 10. G 档：单价委托 publicPrice，与行情卡逐字一致 =====

    /**
     * 单价必须和行情卡（`Quote.publicPrice`）**逐字**一样，否则同一个现价就又多一种写法。
     * 这里对同一组 (v, board) 两边各算一次直接比 —— 委托实现的话这个断言是恒成立的。
     */
    @Test
    fun unitPriceTierMatchesPublicPrice() {
        val boards = listOf(
            Board.SH_A, Board.SZ_A, Board.STAR, Board.CHINEXT,
            Board.SH_FUND, Board.SZ_FUND, Board.SH_BOND, Board.SZ_BOND,
            Board.HK, Board.US
        )
        val values = listOf(1234.5, 2.675, 417.8, 0.5, 1000.0, 1e6, 12.3456, 0.0)
        boards.forEach { b ->
            values.forEach { v ->
                assertEquals("board=$b v=$v", publicPrice(v, b), unitPriceText(v, b))
            }
        }
    }

    /** 港股 / 可转债报 3 位，其余 2 位 —— G 档跟着板块走 */
    @Test
    fun unitPriceTierFollowsBoardDigits() {
        assertEquals("417.8", unitPriceText(417.8, Board.HK))
        assertEquals("417.8", unitPriceText(417.8, Board.SH_A))
        // 刻意避开 x.xx5 这类正好压在舍入边界上的值：publicPrice 按 double 二进制真值舍入，
        // 那种值上「该进还是该舍」不该由本测试去断言（一致性由 unitPriceTierMatchesPublicPrice 钉住）
        assertEquals("1.235", unitPriceText(1.23456, Board.HK))
        assertEquals("1.23", unitPriceText(1.23456, Board.SH_A))
        assertEquals("1.235", unitPriceText(1.23456, Board.SZ_BOND))
    }

    /** G 档按 publicPrice 口径**不带千分位**（一致性优先于千分位） */
    @Test
    fun unitPriceTierHasNoThousandsSeparator() {
        assertEquals("1234.5", unitPriceText(1234.5, Board.SH_A))
        assertEquals("1000000", unitPriceText(1e6, Board.SH_A))
        assertFalse(unitPriceText(1234.5, Board.SH_A).contains(","))
    }

    /** 代码认不出来（board == null）时按市场兜底：港股 3 位，其余 2 位 */
    @Test
    fun unitPriceTierFallsBackByMarket() {
        assertEquals("1.235", unitPriceText(1.23456, null, StockMarket.HK_SHARE))
        assertEquals("1.23", unitPriceText(1.23456, null, StockMarket.US_SHARE))
        assertEquals("1.23", unitPriceText(1.23456, null, StockMarket.A_SHARE))
        // 连市场都没有（理论上不该发生）就按 2 位，不崩
        assertEquals("1.23", unitPriceText(1.23456, null))
    }

    /** 行情价是公开数据：单价不套金额掩码，隐藏金额时照常显示 */
    @Test
    fun unitPriceTierIsNotMasked() {
        Privacy.hideAmounts = true
        assertEquals("1234.5", unitPriceText(1234.5, Board.SH_A))
        assertEquals("417.8", unitPriceText(417.8, Board.HK))
    }

    /** G 档的脏数口径：publicPrice 自己就吐占位符 */
    @Test
    fun unitPriceTierHandlesDirtyNumbers() {
        listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach { v ->
            assertEquals("—", unitPriceText(v, Board.SH_A))
            assertEquals("—", unitPriceText(v, null, StockMarket.HK_SHARE))
        }
    }

    /**
     * 负零一律写成 0 —— publicPrice 对整串裁尾零，负值舍到 0 会留下 "-0"，
     * 而金额 / 股数 / 年限 / 倍数 / 比率各档都是写 0，同一屏不该出现两种写法。
     */
    @Test
    fun unitPriceTierNeverShowsNegativeZero() {
        // 舍入后才变成 0 的负数（不是 -0.0 本身）
        assertEquals("0", unitPriceText(-0.001, Board.SH_A))
        assertEquals("0", unitPriceText(-0.0004, Board.HK))
        // 负零本身，港股 3 位 / 兜底 3 位都要压成 0
        assertEquals("0", unitPriceText(-0.0, Board.HK))
        assertEquals("0", unitPriceText(-0.0, null, StockMarket.HK_SHARE))
        assertEquals("0", unitPriceText(-0.0, Board.SH_A))
        // 非零负数照常带负号，规整不能把符号吃掉
        assertEquals("-1.25", unitPriceText(-1.25, Board.SH_A))
        assertEquals("-0.01", unitPriceText(-0.01, Board.SH_A))
        // 正零仍是 0，没被误伤
        assertEquals("0", unitPriceText(0.0, Board.SH_A))
    }
}
