package com.qoder.tangping.domain

import com.qoder.tangping.data.CashFlowItem
import com.qoder.tangping.data.FlowCycle
import com.qoder.tangping.data.monthsPhrase
import kotlin.math.abs

/**
 * 「起始时间 / 持续时长」的两种问法（v3.3）。
 * 界面上是两组 chip + 一个数字框，换算与校验全在这个文件里做纯函数，
 * 因为沙箱没有模拟器，Compose 那一层没法跑起来点。
 */
enum class FlowStart(val label: String) {
    /** 本月就开始（不启用月约束） */
    NOW("立即"),

    /** 从现在起 N 个月后 */
    AFTER_MONTHS("几个月后"),

    /** 从现在起 N 年后 */
    AFTER_YEARS("几年后"),

    /** 到某岁才开始（沿用 v2.1 的 startAge） */
    AT_AGE("指定岁数")
}

/** 持续时长的四种选法（v3.3） */
enum class FlowDuration(val label: String) {
    /** 一直持续到规划年龄（不启用月约束） */
    FOREVER("一直"),

    /** 持续 N 个月 */
    FOR_MONTHS("几个月"),

    /** 持续 N 年 */
    FOR_YEARS("几年"),

    /** 到某岁为止（沿用 v2.1 的 endAge） */
    UNTIL_AGE("到某岁")
}

/** 月数输入的上限：600 个月 = 50 年，再长对「几岁能躺」已经没有参考价值 */
const val FLOW_MAX_MONTHS = 600

/** 年数输入的上限 */
const val FLOW_MAX_YEARS = 50

/** 年龄输入的上限（和 v2.1 起界面上一直用的 0 ~ 120 岁一致） */
const val FLOW_MAX_AGE = 120

/**
 * 弹窗里两组选择换算 + 校验后的结果：四个字段直接写进 [CashFlowItem]。
 * [error] 非空就是不合法，界面必须拦住保存；[note] 是「可以做但要知道」的提醒，不拦。
 */
data class FlowWindowEdit(
    val startAfterMonths: Int,
    val durationMonths: Int,
    val startAge: Int,
    val endAge: Int,
    val error: String? = null,
    val note: String? = null
) {
    val valid: Boolean get() = error == null

    /** 把这四个字段写回一条已有的记录（其余字段原样保留） */
    fun applyTo(item: CashFlowItem): CashFlowItem = item.copy(
        startAfterMonths = startAfterMonths,
        durationMonths = durationMonths,
        startAge = startAge,
        endAge = endAge
    )

    /** 换算后真正会走账的年份说明，弹窗与列表都用它（口径全部来自模型本身） */
    fun describe(currentAge: Int): String = applyTo(
        CashFlowItem(id = "", name = "", monthlyAmount = 1.0, isIncome = true, cycle = FlowCycle.MONTHLY)
    ).ageRangeText(currentAge)
}

/** 空结果：四个字段全 0 = 一直发生（v3.2 的默认口径） */
private val noWindow = FlowWindowEdit(0, 0, 0, 0)

/**
 * 把界面上「起始 / 持续」两组选择换算成 [CashFlowItem] 的四个字段，并逐条校验。
 *
 * 规则（都是纯函数，可单测）：
 * · 每种模式只写自己那一个字段，另一个字段清 0 —— 所以从「60 岁起」改成「立即」会真的清掉年龄约束；
 * · 整数：月 / 年 / 岁都必须填整数，小数一律拦下（0.5 个月、45.7 岁没有意义）；
 * · 范围：月 1 ~ [FLOW_MAX_MONTHS]、年 1 ~ [FLOW_MAX_YEARS]、岁 1 ~ [FLOW_MAX_AGE]；
 * · 「指定岁数」填 0 拦下（0 在模型里是「不限」，想不限请选「立即」）；
 * · 起始年龄 ≥ 当前年龄才有效，比现在还小只是没有约束，给提醒不拦（旧数据也这么算）；
 * · 起始年龄已经超过规划年龄 → 拦下（这笔永远进不了推演，等于白记）；
 * · 两个纯年龄模式且填反了 → 自动交换（沿用 v2.1 的老行为）；
 * · 其它搭配下若窗口为空（结束早于开始）→ 拦下并说明；
 * · 窗口超出规划年龄 → 不拦，提醒「超出部分不进推演」（[CashFlowItem] 按月算时自然不算）。
 *
 * 注：[FlowCycle.ONCE] 不走这一式 —— 一次性只看 onceAge，界面对它另走一支（见 CashflowScreen）。
 */
fun resolveFlowWindow(
    start: FlowStart,
    startValue: Double,
    duration: FlowDuration,
    durationValue: Double,
    currentAge: Int,
    planUntilAge: Int
): FlowWindowEdit {
    val notes = ArrayList<String>()
    var sMonths = 0
    var sAge = 0
    var err: String? = null
    when (start) {
        FlowStart.NOW -> Unit
        FlowStart.AT_AGE -> when (val v = whole(startValue)) {
            null -> err = "「从几岁起」要填整数岁数"
            !in 1..FLOW_MAX_AGE -> err = "「从几岁起」只能填 1 ~ $FLOW_MAX_AGE 岁；填 0 表示不限，请改选「立即」"
            else -> sAge = v
        }
        FlowStart.AFTER_MONTHS -> when (val v = whole(startValue)) {
            null -> err = "「几个月后开始」要填整数个月"
            !in 1..FLOW_MAX_MONTHS -> err = "「几个月后开始」只能填 1 ~ $FLOW_MAX_MONTHS 个月（${FLOW_MAX_MONTHS / 12} 年）；想现在就开始请选「立即」"
            else -> sMonths = v
        }
        FlowStart.AFTER_YEARS -> when (val v = whole(startValue)) {
            null -> err = "「几年后开始」要填整数年"
            !in 1..FLOW_MAX_YEARS -> err = "「几年后开始」只能填 1 ~ $FLOW_MAX_YEARS 年；想现在就开始请选「立即」"
            else -> sMonths = v * 12
        }
    }

    var dMonths = 0
    var eAge = 0
    when {
        err != null -> Unit
        duration == FlowDuration.FOREVER -> Unit
        duration == FlowDuration.UNTIL_AGE -> when (val v = whole(durationValue)) {
            null -> err = "「到几岁为止」要填整数岁数"
            !in 1..FLOW_MAX_AGE -> err = "「到几岁为止」只能填 1 ~ $FLOW_MAX_AGE 岁；填 0 表示不限，请改选「一直」"
            else -> eAge = v
        }
        duration == FlowDuration.FOR_MONTHS -> when (val v = whole(durationValue)) {
            null -> err = "「持续几个月」要填整数个月"
            !in 1..FLOW_MAX_MONTHS -> err = "「持续几个月」只能填 1 ~ $FLOW_MAX_MONTHS 个月"
            else -> dMonths = v
        }
        duration == FlowDuration.FOR_YEARS -> when (val v = whole(durationValue)) {
            null -> err = "「持续几年」要填整数年"
            !in 1..FLOW_MAX_YEARS -> err = "「持续几年」只能填 1 ~ $FLOW_MAX_YEARS 年"
            else -> dMonths = v * 12
        }
    }
    if (err != null) return noWindow.copy(error = err)

    // 两个都是纯年龄、而且填反了：交换（v2.1 起就是这个行为，不改）
    if (sAge > 0 && eAge > 0 && eAge < sAge) {
        val t = sAge
        sAge = eAge
        eAge = t
        notes += "起止年龄填反了，已自动换成 $sAge ~ $eAge 岁"
    }

    val item = CashFlowItem(
        id = "", name = "", monthlyAmount = 1.0, isIncome = true,
        startAge = sAge, endAge = eAge,
        startAfterMonths = sMonths, durationMonths = dMonths
    )
    val first = item.firstMonthFromNow(currentAge)
    val last = item.lastMonthFromNow(currentAge)
    val startAgeEff = currentAge + first / 12

    if (sAge > 0 && sAge < currentAge) notes += "$sAge 岁比现在（$currentAge 岁）还小，等于从今天就开始"
    if (startAgeEff > planUntilAge) {
        return noWindow.copy(
            error = "这笔要到 $startAgeEff 岁才开始，已经超过规划的 $planUntilAge 岁 —— " +
                    "推演里一年都碰不到它，等于没记。请把起始时间提前，或把「躺平到几岁」往后调。"
        )
    }
    if (last <= first.toLong()) {
        return noWindow.copy(
            error = "结束时间（${
                if (eAge > 0) "$eAge 岁" else monthsPhrase(dMonths)
            }）早于起始时间（$startAgeEff 岁起）—— 这笔一个月都不会发生，请先把它改对。"
        )
    }
    if (dMonths > 0 || eAge > 0) {
        val endAgeEff = currentAge + ((last - 1) / 12).toInt()
        if (endAgeEff > planUntilAge) {
            notes += "窗口一直到 $endAgeEff 岁，超出规划年龄（$planUntilAge 岁）的那几个月不进推演，模型会自动不算"
        }
    }
    if (sMonths > 0 && sAge > 0) notes += "同时有「${monthsPhrase(sMonths)}后」和「$sAge 岁起」两条起始约束，按更晚的那条算"
    if (dMonths > 0 && eAge > 0) notes += "同时有「持续 ${monthsPhrase(dMonths)}」和「到 $eAge 岁」两条结束约束，按更早结束的那条算"

    return FlowWindowEdit(
        startAfterMonths = sMonths,
        durationMonths = dMonths,
        startAge = sAge,
        endAge = eAge,
        note = notes.joinToString("；").ifBlank { null }
    )
}

/** 输入必须是整数（允许 45.0 这种浮点写法），否则返回 null；大到装不进 Int 的一律当非法 */
private fun whole(v: Double): Int? {
    if (!v.isFinite()) return null
    if (v < -2_000_000_000.0 || v > 2_000_000_000.0) return null
    val r = Math.round(v)
    return if (abs(v - r) > 1e-6) null else r.toInt()
}

/** 已有条目落在「起始」的哪种模式上（编辑弹窗回填用）；整年优先按年显示 */
fun flowStartModeOf(item: CashFlowItem): FlowStart = when {
    item.startAfterMonths > 0 && item.startAfterMonths % 12 == 0 -> FlowStart.AFTER_YEARS
    item.startAfterMonths > 0 -> FlowStart.AFTER_MONTHS
    item.startAge > 0 -> FlowStart.AT_AGE
    else -> FlowStart.NOW
}

/** 已有条目落在「持续」的哪种模式上（编辑弹窗回填用） */
fun flowDurationModeOf(item: CashFlowItem): FlowDuration = when {
    item.durationMonths > 0 && item.durationMonths % 12 == 0 -> FlowDuration.FOR_YEARS
    item.durationMonths > 0 -> FlowDuration.FOR_MONTHS
    item.endAge > 0 -> FlowDuration.UNTIL_AGE
    else -> FlowDuration.FOREVER
}
